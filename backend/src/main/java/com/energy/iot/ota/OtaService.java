package com.energy.iot.ota;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.iot.mqtt.MqttOutboundGateway;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * OTA 升级服务（M2.3）：固件发布 → 任务创建（分批编排）→ 逐批通知 →
 * 设备端 ota/report 上报推进状态 → 失败率超阈值暂停 → 支持整任务回滚标记。
 *
 * <p>设备端协议（MQTT topic）：
 * 下行 ota/{sn}/notify（版本/URL/MD5），上行 ota/{sn}/report（进度/状态）。</p>
 *
 * <p>真实验证口径：本服务做编排与状态机，真实设备模拟由 IT 扮演——
 * IT 调 notify 接口后伪造 ota/{sn}/report 上报，断言状态机推进。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OtaService {

    /** 单批失败率超过该比例自动暂停任务（防批量变砖） */
    private static final double FAIL_PAUSE_RATIO = 0.3;

    private final com.energy.iot.ota.mapper.FirmwareMapper firmwareMapper;
    private final com.energy.iot.ota.mapper.OtaTaskMapper taskMapper;
    private final com.energy.iot.ota.mapper.OtaTaskDeviceMapper taskDeviceMapper;
    private final DeviceInstanceMapper deviceInstanceMapper;
    private final com.energy.iot.protocol.ProtocolRegistry protocolRegistry;

    @Autowired(required = false)
    private MqttOutboundGateway mqttOutboundGateway;

    /**
     * 发布固件（draft → published）。
     *
     * @param firmwareId 固件ID
     * @return 更新后的固件
     */
    public Firmware publish(Long firmwareId) {
        Firmware fw = firmwareMapper.selectById(firmwareId);
        if (fw == null) {
            throw new BusinessException("固件不存在: " + firmwareId);
        }
        if (!"draft".equals(fw.getStatus())) {
            throw new BusinessException("仅 draft 状态可发布, 当前: " + fw.getStatus());
        }
        fw.setStatus("published");
        fw.setUpdateTime(LocalDateTime.now());
        firmwareMapper.updateById(fw);
        return fw;
    }

    /**
     * 创建 OTA 任务：按产品圈设备、分批编排（batchSize/批间隔）、落明细。
     *
     * @param firmwareId 固件ID（须 published）
     * @param name       任务名
     * @param batchSize  每批设备数
     * @return 任务
     */
    @Transactional
    public OtaTask createTask(Long firmwareId, String name, int batchSize) {
        Firmware fw = firmwareMapper.selectById(firmwareId);
        if (fw == null || !"published".equals(fw.getStatus())) {
            throw new BusinessException("固件不存在或未发布: " + firmwareId);
        }
        if (batchSize < 1) {
            batchSize = 10;
        }
        List<DeviceInstance> targets = deviceInstanceMapper.selectList(
                new LambdaQueryWrapper<DeviceInstance>()
                        .eq(DeviceInstance::getProductId, fw.getProductId())
                        .eq(DeviceInstance::getDeleted, 0));
        if (targets.isEmpty()) {
            throw new BusinessException("该产品下无目标设备");
        }

        OtaTask task = new OtaTask();
        task.setFirmwareId(firmwareId);
        task.setName(name);
        task.setBatchSize(batchSize);
        task.setBatchIntervalSeconds(60);
        task.setStatus("pending");
        taskMapper.insert(task);

        int batchNo = 1;
        int inBatch = 0;
        for (DeviceInstance device : targets) {
            OtaTaskDevice td = new OtaTaskDevice();
            td.setTaskId(task.getId());
            td.setDeviceId(device.getId());
            td.setStatus("pending");
            td.setBatchNo(batchNo);
            td.setUpdateTime(LocalDateTime.now());
            taskDeviceMapper.insert(td);
            if (++inBatch >= batchSize) {
                inBatch = 0;
                batchNo++;
            }
        }
        return task;
    }

    /**
     * 推进一批：通知该批全部 pending 设备（MQTT ota/{sn}/notify），任务转 running。
     * 由调度器按批间隔调用；IT 直接调用模拟。
     *
     * @param taskId 任务ID
     * @return 本批通知的设备数；0 表示无待推进批次
     */
    @Transactional
    public int notifyNextBatch(Long taskId) {
        OtaTask task = mustGetTask(taskId);
        if ("paused".equals(task.getStatus()) || "completed".equals(task.getStatus())
                || "rolled_back".equals(task.getStatus())) {
            return 0;
        }
        Integer currentBatch = taskDeviceMapper.selectList(
                        new LambdaQueryWrapper<OtaTaskDevice>()
                                .eq(OtaTaskDevice::getTaskId, taskId)
                                .eq(OtaTaskDevice::getStatus, "pending")
                                .orderByAsc(OtaTaskDevice::getBatchNo)
                                .last("LIMIT 1"))
                .stream().findFirst().map(OtaTaskDevice::getBatchNo).orElse(null);
        if (currentBatch == null) {
            finishIfAllDone(task);
            return 0;
        }
        List<OtaTaskDevice> batch = taskDeviceMapper.selectList(
                new LambdaQueryWrapper<OtaTaskDevice>()
                        .eq(OtaTaskDevice::getTaskId, taskId)
                        .eq(OtaTaskDevice::getBatchNo, currentBatch));
        Firmware fw = firmwareMapper.selectById(task.getFirmwareId());
        for (OtaTaskDevice td : batch) {
            notifyDevice(fw, td);
        }
        if (!"running".equals(task.getStatus())) {
            task.setStatus("running");
            task.setUpdateTime(LocalDateTime.now());
            taskMapper.updateById(task);
        }
        return batch.size();
    }

    /**
     * 设备上报 OTA 进度（ota/{sn}/report 消费入口）。
     *
     * @param taskId  任务ID
     * @param sn      设备SN
     * @param status  设备侧状态：downloading/verified/success/failed
     * @param errorMsg 失败原因（可空）
     */
    @Transactional
    public void reportProgress(Long taskId, String sn, String status, String errorMsg) {
        DeviceInstance device = deviceInstanceMapper.selectOne(
                new LambdaQueryWrapper<DeviceInstance>().eq(DeviceInstance::getSn, sn));
        if (device == null) {
            throw new BusinessException("设备不存在: " + sn);
        }
        OtaTaskDevice td = taskDeviceMapper.selectOne(
                new LambdaQueryWrapper<OtaTaskDevice>()
                        .eq(OtaTaskDevice::getTaskId, taskId)
                        .eq(OtaTaskDevice::getDeviceId, device.getId()));
        if (td == null) {
            throw new BusinessException("设备不在任务 " + taskId + " 中: " + sn);
        }
        td.setStatus(status);
        td.setErrorMsg(errorMsg);
        td.setUpdateTime(LocalDateTime.now());
        taskDeviceMapper.updateById(td);
        checkFailRatio(taskId);
    }

    /**
     * 整任务回滚标记：全部明细转 rolled_back（真实回滚动作=再次下发旧固件任务，
     * 由运维决定；本接口完成标记与状态收敛）。
     *
     * @param taskId 任务ID
     */
    @Transactional
    public void rollback(Long taskId) {
        OtaTask task = mustGetTask(taskId);
        taskDeviceMapper.update(null, new LambdaUpdateWrapper<OtaTaskDevice>()
                .eq(OtaTaskDevice::getTaskId, taskId)
                .set(OtaTaskDevice::getStatus, "rolled_back")
                .set(OtaTaskDevice::getUpdateTime, LocalDateTime.now()));
        task.setStatus("rolled_back");
        task.setUpdateTime(LocalDateTime.now());
        taskMapper.updateById(task);
    }

    private void notifyDevice(Firmware fw, OtaTaskDevice td) {
        td.setUpdateTime(LocalDateTime.now());
        if (mqttOutboundGateway == null) {
            log.info("mqtt unavailable, ota notify logged only, taskId={} deviceId={}", td.getTaskId(), td.getDeviceId());
            td.setStatus("notified");
            taskDeviceMapper.updateById(td);
            return;
        }
        DeviceInstance device = deviceInstanceMapper.selectById(td.getDeviceId());
        if (device == null) {
            log.warn("ota notify skip: device missing, taskId={} deviceId={}", td.getTaskId(), td.getDeviceId());
            return;
        }
        // 统一下行链路：报文经协议层编码（MQTT 设备即 JSON，含 requestId 关联上报）
        Map<String, Object> params = new HashMap<>();
        params.put("taskId", td.getTaskId());
        params.put("version", fw.getVersion());
        params.put("url", fw.getFileUrl());
        params.put("md5", fw.getFileMd5());
        try {
            byte[] payload = protocolRegistry.mustGet(device.getProtocol()).encode(
                    new com.energy.iot.protocol.CommandFrame(device.getSn(), "otaNotify", params,
                            "ota-" + td.getTaskId() + "-" + td.getDeviceId(), device.getProductId()));
            mqttOutboundGateway.sendEncoded(device.getSn(), payload);
        } catch (Exception e) {
            // 发布失败即时置 failed：先标 notified 会让任务干等一个永不到来的设备回执
            log.error("ota notify publish failed, taskId={} deviceId={}", td.getTaskId(), td.getDeviceId(), e);
            td.setStatus("failed");
            td.setErrorMsg("publish failed: " + e.getMessage());
            td.setUpdateTime(LocalDateTime.now());
            taskDeviceMapper.updateById(td);
            return;
        }
        td.setStatus("notified");
        taskDeviceMapper.updateById(td);
    }

    private void checkFailRatio(Long taskId) {
        List<OtaTaskDevice> all = taskDeviceMapper.selectList(
                new LambdaQueryWrapper<OtaTaskDevice>().eq(OtaTaskDevice::getTaskId, taskId));
        long finished = all.stream().filter(t -> "success".equals(t.getStatus()) || "failed".equals(t.getStatus())).count();
        long failed = all.stream().filter(t -> "failed".equals(t.getStatus())).count();
        if (finished >= 3 && (double) failed / finished > FAIL_PAUSE_RATIO) {
            OtaTask task = mustGetTask(taskId);
            if ("running".equals(task.getStatus())) {
                task.setStatus("paused");
                task.setUpdateTime(LocalDateTime.now());
                taskMapper.updateById(task);
                log.warn("ota task {} paused: fail ratio {}/{} > {}",
                        taskId, failed, finished, FAIL_PAUSE_RATIO);
            }
        }
        finishIfAllDone(mustGetTask(taskId));
    }

    private void finishIfAllDone(OtaTask task) {
        Long pending = taskDeviceMapper.selectCount(
                new LambdaQueryWrapper<OtaTaskDevice>()
                        .eq(OtaTaskDevice::getTaskId, task.getId())
                        .in(OtaTaskDevice::getStatus, "pending", "notified", "downloading", "verified"));
        if (pending != null && pending == 0 && "running".equals(task.getStatus())) {
            task.setStatus("completed");
            task.setUpdateTime(LocalDateTime.now());
            taskMapper.updateById(task);
        }
    }

    private OtaTask mustGetTask(Long taskId) {
        OtaTask task = taskMapper.selectById(taskId);
        if (task == null) {
            throw new BusinessException("OTA 任务不存在: " + taskId);
        }
        return task;
    }
}
