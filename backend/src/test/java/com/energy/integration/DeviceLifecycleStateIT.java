package com.energy.integration;

import com.energy.common.exception.BusinessException;
import com.energy.device.lifecycle.DeviceAssetRecord;
import com.energy.device.lifecycle.DeviceLifecycleService;
import com.energy.device.dto.DeviceInstanceRequest;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.service.DeviceInstanceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M2.5 生命周期回归：注册即事件留痕 / 档案登记与时间线 / 报废终态不可逆。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DeviceLifecycleStateIT extends AbstractIT {

    @Autowired
    private DeviceLifecycleService lifecycleService;

    @Autowired
    private DeviceInstanceService deviceService;

    /**
     * 注册 → 事件留痕；档案登记 → 时间线倒序；报废 → 终态 + 逻辑删 + 双留痕。
     */
    @Test
    void fullLifecycleTrail() {
        DeviceInstanceRequest req = new DeviceInstanceRequest();
        req.setSiteId(firstSiteId());
        req.setProductId(anyProductId());
        req.setSn("IT-LC-" + System.currentTimeMillis());
        req.setName("生命周期IT设备");
        req.setProtocol("mqtt");
        DeviceInstance created = deviceService.create(req);

        // 注册事件已留痕
        assertEquals(1, lifecycleService.events(created.getId()).size(),
                "create 应产生 register 事件");
        assertEquals("register", lifecycleService.events(created.getId()).get(0).getEventType());

        // 显式区分档案时间，避免同一时钟刻度内写入导致倒序断言不确定。
        DeviceAssetRecord installed = lifecycleService.addAssetRecord(created.getId(), DeviceAssetRecord.INSTALL,
                "3 号站 2 排安装", "张工");
        DeviceAssetRecord inspected = lifecycleService.addAssetRecord(created.getId(), DeviceAssetRecord.INSPECT,
                "首次巡检正常", "李工");
        jdbcTemplate.update("UPDATE device_asset_record SET record_time=TIMESTAMP '2025-01-01 00:00:00' WHERE id=?",
                installed.getId());
        jdbcTemplate.update("UPDATE device_asset_record SET record_time=TIMESTAMP '2025-01-02 00:00:00' WHERE id=?",
                inspected.getId());
        assertEquals(2, lifecycleService.assetRecords(created.getId()).size());
        assertEquals(DeviceAssetRecord.INSPECT,
                lifecycleService.assetRecords(created.getId()).get(0).getRecordType(),
                "时间线应新→旧");

        // 非法类型拒绝
        assertThrows(BusinessException.class,
                () -> lifecycleService.addAssetRecord(created.getId(), "hack", "x", null));

        // 报废：终态
        lifecycleService.scrap(created.getId(), "达到设计寿命", "王工");
        assertThrows(BusinessException.class, () -> deviceService.getById(created.getId()),
                "报废即逻辑删，常规查询不可见（本服务 getById 不见即抛）");
        assertTrue(lifecycleService.assetRecords(created.getId()).stream()
                .anyMatch(r -> DeviceAssetRecord.SCRAP.equals(r.getRecordType())),
                "报废应产生 scrap 档案");
        assertTrue(lifecycleService.events(created.getId()).stream()
                .anyMatch(e -> "scrap".equals(e.getEventType())),
                "报废应产生 scrap 事件");

        // 重复报废拒绝；报废后再登记档案拒绝（设备已不可见）
        jdbcTemplate.update("UPDATE device_instance SET deleted=0 WHERE id=?", created.getId());
        assertThrows(BusinessException.class,
                () -> lifecycleService.scrap(created.getId(), "again", null),
                "已报废设备不可重复报废");
        jdbcTemplate.update("DELETE FROM device_instance WHERE id=?", created.getId());
    }

    /**
     * 报废必须给原因：空原因拒绝。
     */
    @Test
    void scrapRequiresReason() {
        DeviceInstanceRequest req = new DeviceInstanceRequest();
        req.setSiteId(firstSiteId());
        req.setProductId(anyProductId());
        req.setSn("IT-LC2-" + System.currentTimeMillis());
        req.setName("报废校验设备");
        req.setProtocol("mqtt");
        DeviceInstance created = deviceService.create(req);
        try {
            assertThrows(BusinessException.class,
                    () -> lifecycleService.scrap(created.getId(), " ", null),
                    "空原因应拒绝");
        } finally {
            jdbcTemplate.update("DELETE FROM device_lifecycle_event WHERE device_id=?", created.getId());
            jdbcTemplate.update("DELETE FROM device_instance WHERE id=?", created.getId());
        }
    }

    private Long firstSiteId() {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM site WHERE deleted=0 AND status=1 ORDER BY id LIMIT 1", Long.class);
    }

    private Long anyProductId() {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM product_template ORDER BY id LIMIT 1", Long.class);
    }
}
