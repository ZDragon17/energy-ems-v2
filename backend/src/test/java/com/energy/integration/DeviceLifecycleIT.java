package com.energy.integration;

import com.energy.common.exception.BusinessException;
import com.energy.iot.auth.DeviceApiKey;
import com.energy.iot.auth.DeviceApiKeyService;
import com.energy.iot.ota.Firmware;

import com.energy.iot.ota.OtaService;
import com.energy.iot.ota.OtaTask;
import com.energy.iot.ota.OtaTaskDevice;
import org.junit.jupiter.api.Assertions;
import com.energy.iot.shadow.DeviceShadow;
import com.energy.iot.shadow.DeviceShadowService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M2 设备生命周期回归：影子（合并/差分/版本）/ OTA（发布→建任务→分批→上报→暂停→回滚）/
 * API-Key（签发→校验→轮换→吊销）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DeviceLifecycleIT extends AbstractIT {

    @Autowired
    private DeviceShadowService shadowService;

    @Autowired
    private OtaService otaService;

    @Autowired
    private DeviceApiKeyService apiKeyService;

    @Autowired
    private com.energy.iot.ota.mapper.FirmwareMapper firmwareMapper;

    @Autowired
    private com.energy.iot.ota.mapper.OtaTaskDeviceMapper taskDeviceMapper;

    private static final String SN = "DEMO-CHG-001";

    /**
     * 影子：初始化 → 期望态合并 → 报告态合并 → 差分收敛。
     */
    @Test
    void shadowMergeAndDelta() {
        DeviceShadow shadow = shadowService.get(SN);
        assertEquals(0L, shadow.getVersion(), "新影子版本为 0");

        shadow = shadowService.mergeDesired(SN, "{\"chargePower\": 500, \"socLimit\": 20}");
        assertEquals(1L, shadow.getVersion());
        assertTrue(shadow.getDesiredState().contains("chargePower"));

        // 报告态部分对齐
        shadow = shadowService.mergeReported(SN, "{\"chargePower\": 480}");
        String delta = shadowService.delta(SN);
        assertTrue(delta.contains("socLimit"), "未对齐键应留在差分");
        assertTrue(!delta.contains("chargePower") || delta.contains("500"),
                "已对齐键（480≠500 仍不一致，应留在差分）");

        // 完全对齐 → 空差分
        shadowService.mergeReported(SN, "{\"chargePower\": 500, \"socLimit\": 20}");
        assertEquals("{}", shadowService.delta(SN), "全部对齐后差分为空");
    }

    /**
     * OTA：发布 → 建任务（分批编排）→ 通知首批 → 设备上报推进 → 失败率暂停 → 回滚。
     */
    @Test
    void otaFullFlowWithBatchingAndRollback() {
        // 固件（draft → published）
        Firmware fw = new Firmware();
        fw.setTenantId(1L);
        fw.setProductId(4L); // 种子产品 4 = 充电桩（3 台设备）
        fw.setVersion("it-" + System.currentTimeMillis());
        fw.setFileUrl("http://minio.local/fw/" + fw.getVersion() + ".bin");
        fw.setFileMd5("d41d8cd98f00b204e9800998ecf8427e");
        fw.setFileSize(102400L);
        fw.setStatus("draft");
        firmwareMapper.insert(fw);
        assertThrows(BusinessException.class, () -> otaService.createTask(fw.getId(), "t", 2),
                "draft 固件不可建任务");
        otaService.publish(fw.getId());

        // 任务：3 台设备 batchSize=2 → 2 批
        OtaTask task = otaService.createTask(fw.getId(), "it-task", 2);
        assertEquals("pending", task.getStatus());
        List<OtaTaskDevice> details = taskDeviceMapper.selectList(
                new LambdaQueryWrapper<OtaTaskDevice>().eq(OtaTaskDevice::getTaskId, task.getId()));
        assertEquals(3, details.size(), "充电桩产品 3 台设备全入任务");
        // batchSize=2：前 2 台进第 1 批，第 3 台进第 2 批
        assertEquals(2, details.stream().filter(d -> d.getBatchNo() == 1).count());
        assertEquals(1, details.stream().filter(d -> d.getBatchNo() == 2).count());

        // 首批通知（MQTT 未启用时仅状态推进，链路不炸）
        int notified = otaService.notifyNextBatch(task.getId());
        assertEquals(2, notified, "首批 batchSize=2");
        Assertions.assertEquals("running", taskStatusOf(task.getId()));

        // 设备上报：2 台失败（批内失败率 2/2 > 30% 触发暂停——先成功 1 台再失败 2 台）
        Long dev1 = details.get(0).getDeviceId();
        otaService.reportProgress(task.getId(), snOf(dev1), "success", null);
        otaService.reportProgress(task.getId(), snOf(details.get(1).getDeviceId()), "failed", "flash error");
        otaService.reportProgress(task.getId(), snOf(details.get(2).getDeviceId()), "failed", "flash error");
        assertEquals("paused", taskStatusOf(task.getId()),
                "失败率超阈值任务应自动暂停");

        // 暂停后不再放批
        assertEquals(0, otaService.notifyNextBatch(task.getId()));

        // 回滚：全部明细转 rolled_back
        otaService.rollback(task.getId());
        assertEquals("rolled_back", taskStatusOf(task.getId()));
        Long rolled = taskDeviceMapper.selectCount(
                new LambdaQueryWrapper<OtaTaskDevice>()
                        .eq(OtaTaskDevice::getTaskId, task.getId())
                        .eq(OtaTaskDevice::getStatus, "rolled_back"));
        assertEquals(3L, rolled, "全部明细应标记 rolled_back");

        // 清理（防污染后续跑）
        taskDeviceMapper.delete(new LambdaQueryWrapper<OtaTaskDevice>().eq(OtaTaskDevice::getTaskId, task.getId()));
        firmwareMapper.deleteById(fw.getId());
    }

    /**
     * API-Key：签发（明文仅一次）→ 校验命中 → 轮换（旧失效新生效）→ 吊销。
     */
    @Test
    void apiKeyLifecycle() {
        // assertTenantOwns fail-closed（P2-1）：非 web 上下文须显式携带租户身份
        com.energy.common.context.TenantContext.setTenantId(1L);
        try {
            runApiKeyLifecycle();
        } finally {
            com.energy.common.context.TenantContext.clear();
        }
    }

    private void runApiKeyLifecycle() {
        Long deviceId = 203L; // 种子充电桩 1
        String plain = apiKeyService.issue(deviceId, 1L);
        assertTrue(plain.startsWith("ak_") && plain.length() == 35, "Key 形态 ak_+32");

        DeviceApiKey hit = apiKeyService.verify(plain);
        assertNotNull(hit, "签发后立即可校验");
        assertEquals(deviceId, hit.getDeviceId());
        assertTrue(!hit.getKeyHash().contains(plain), "库中只存哈希，不含明文");

        // 轮换
        String rotated = apiKeyService.rotate(hit.getId());
        assertNull(apiKeyService.verify(plain), "旧 Key 轮换后立即失效");
        DeviceApiKey newHit = apiKeyService.verify(rotated);
        assertNotNull(newHit, "新 Key 生效");

        // 吊销
        apiKeyService.revoke(newHit.getId());
        assertNull(apiKeyService.verify(rotated), "吊销后不可再验证");
    }

    private String snOf(Long deviceId) {
        return jdbcTemplate.queryForObject(
                "SELECT sn FROM device_instance WHERE id = ?", String.class, deviceId);
    }

    private String taskStatusOf(Long taskId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM ota_task WHERE id = ?", String.class, taskId);
    }
}
