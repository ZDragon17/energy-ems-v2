package com.energy.device.lifecycle;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.spi.DeviceKeyAdmin;
import com.energy.common.support.ClusterSignals;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.lifecycle.mapper.DeviceAssetRecordMapper;
import com.energy.device.lifecycle.mapper.DeviceLifecycleEventMapper;
import com.energy.device.mapper.DeviceInstanceMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 设备全生命周期服务（M2.5）：业务状态机（active→scrapped 终态）+
 * 资产档案留痕 + 生命周期事件审计。
 *
 * <p>业务态与运行态分离：运行态（online/offline）由心跳驱动（TelemetryBuffer/
 * OfflineScanService），本服务只管资产生命周期——报废即终态（status=scrapped
 * + 逻辑删，行保留审计），不可逆操作要求显式确认。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DeviceLifecycleService {

    /** 合法资产记录类型 */
    private static final Set<String> RECORD_TYPES = Set.of(
            DeviceAssetRecord.PROCURE, DeviceAssetRecord.INSTALL, DeviceAssetRecord.MAINTAIN,
            DeviceAssetRecord.INSPECT, DeviceAssetRecord.REPLACE, DeviceAssetRecord.SCRAP);

    /** 合法生命周期事件类型 */
    private static final Set<String> EVENT_TYPES = Set.of(
            DeviceLifecycleEvent.REGISTER, DeviceLifecycleEvent.ACTIVATE, DeviceLifecycleEvent.BIND,
            DeviceLifecycleEvent.UNBIND, DeviceLifecycleEvent.OFFLINE, DeviceLifecycleEvent.SCRAP);

    private final DeviceInstanceMapper deviceMapper;
    private final DeviceAssetRecordMapper assetRecordMapper;
    private final DeviceLifecycleEventMapper eventMapper;
    /** 密钥吊销走 common.spi（iot.auth 实现），避免 device→iot 模块环 */
    private final DeviceKeyAdmin deviceKeyAdmin;
    private final ClusterSignals clusterSignals;

    /**
     * 报废设备（终态，不可逆）：status→scrapped + 逻辑删 + 双留痕 + 吊销密钥。
     *
     * @param deviceId 设备ID
     * @param reason   报废原因（必填，入档案与事件）
     * @param operator 经办人
     */
    @Transactional
    public void scrap(Long deviceId, String reason, String operator) {
        DeviceInstance device = mustGet(deviceId);
        // 租户归属校验：仅本租户可操作
        TenantContext.assertSiteVisible(device.getSiteId());
        if ("scrapped".equals(device.getStatus())) {
            throw new BusinessException(409, "设备已报废, 不可重复操作: " + deviceId);
        }
        // 复审 CC-08：并发双报废 CAS——条件 UPDATE（status<>'scrapped'）行数=0 即已被
        // 并发置 scrapped，409 拒绝；原 check-then-act 会双双通过判重产生双份资产档案
        // 与生命周期事件（asset_record/lifecycle_event 无唯一约束）
        device.setStatus("scrapped");
        device.setUpdateTime(LocalDateTime.now());
        int cas = deviceMapper.update(device,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<DeviceInstance>()
                        .eq(DeviceInstance::getId, deviceId)
                        .ne(DeviceInstance::getStatus, "scrapped"));
        if (cas == 0) {
            throw new BusinessException(409, "设备已报废, 不可重复操作: " + deviceId);
        }
        // 吊销该设备所有 active Key（防止报废后仍可通过 EMQX 验证）
        revokeDeviceKeys(deviceId);
        // 先留痕后逻辑删：留痕入口 mustGet 校验设备可见性，删除后即不可再登记
        addAssetRecord(deviceId, DeviceAssetRecord.SCRAP, reason, operator);
        addEvent(deviceId, DeviceLifecycleEvent.SCRAP, "报废: " + reason);
        deviceMapper.deleteById(deviceId);
        clusterSignals.evictAfterCommit(ClusterSignals.Cache.DEVICE, device.getSn());
        log.info("device scrapped: id={} sn={} reason={}", deviceId, device.getSn(), reason);
    }

    /**
     * 吊销设备全部 active API-Key（报废时自动调用）。
     * 走 common.spi.DeviceKeyAdmin（iot.auth 实现），避免 device→iot 模块环。
     */
    private void revokeDeviceKeys(Long deviceId) {
        int revoked = deviceKeyAdmin.revokeActiveKeysForDevice(deviceId);
        if (revoked > 0) {
            log.info("revoked {} active keys for scrapped device {}", revoked, deviceId);
        }
    }

    /**
     * 登记资产档案记录。
     *
     * @param deviceId  设备ID
     * @param recordType 记录类型（procure/install/maintain/inspect/replace/scrap）
     * @param content   正文
     * @param operator  经办人（可空）
     * @return 落库记录
     */
    @Transactional
    public DeviceAssetRecord addAssetRecord(Long deviceId, String recordType, String content, String operator) {
        DeviceInstance device = mustGet(deviceId);
        TenantContext.assertSiteVisible(device.getSiteId());
        if (!RECORD_TYPES.contains(recordType)) {
            throw new BusinessException("非法记录类型: " + recordType);
        }
        if (content == null || content.isBlank()) {
            throw new BusinessException("档案正文不能为空");
        }
        DeviceAssetRecord record = new DeviceAssetRecord();
        record.setTenantId(TenantContext.getTenantId() != null ? TenantContext.getTenantId() : 1L);
        record.setDeviceId(deviceId);
        record.setRecordType(recordType);
        record.setContent(content);
        record.setOperator(operator);
        record.setRecordTime(LocalDateTime.now());
        record.setCreateTime(LocalDateTime.now());
        assetRecordMapper.insert(record);
        return record;
    }

    /**
     * 登记生命周期事件（内部状态迁移统一入口，防绕过留痕）。
     */
    @Transactional
    public DeviceLifecycleEvent addEvent(Long deviceId, String eventType, String detail) {
        DeviceInstance device = mustGet(deviceId);
        TenantContext.assertSiteVisible(device.getSiteId());
        if (!EVENT_TYPES.contains(eventType)) {
            throw new BusinessException("非法事件类型: " + eventType);
        }
        DeviceLifecycleEvent event = new DeviceLifecycleEvent();
        event.setTenantId(TenantContext.getTenantId() != null ? TenantContext.getTenantId() : 1L);
        event.setDeviceId(deviceId);
        event.setEventType(eventType);
        event.setDetail(detail);
        event.setCreateTime(LocalDateTime.now());
        eventMapper.insert(event);
        return event;
    }

    /** 设备档案时间线（档案+事件合并，新→旧） */
    public List<DeviceAssetRecord> assetRecords(Long deviceId) {
        TenantContext.assertSiteVisible(getSiteId(deviceId));
        return assetRecordMapper.selectList(new LambdaQueryWrapper<DeviceAssetRecord>()
                .eq(DeviceAssetRecord::getDeviceId, deviceId)
                .orderByDesc(DeviceAssetRecord::getRecordTime));
    }

    /** 设备生命周期事件列表（新→旧） */
    public List<DeviceLifecycleEvent> events(Long deviceId) {
        TenantContext.assertSiteVisible(getSiteId(deviceId));
        return eventMapper.selectList(new LambdaQueryWrapper<DeviceLifecycleEvent>()
                .eq(DeviceLifecycleEvent::getDeviceId, deviceId)
                .orderByDesc(DeviceLifecycleEvent::getCreateTime));
    }

    private DeviceInstance mustGet(Long deviceId) {
        DeviceInstance device = deviceMapper.selectById(deviceId);
        if (device == null) {
            throw new BusinessException(404, "设备不存在: " + deviceId);
        }
        return device;
    }

    private Long getSiteId(Long deviceId) {
        Long siteId = deviceMapper.selectSiteIdIncludingDeleted(deviceId);
        if (siteId == null) {
            throw new BusinessException(404, "设备不存在: " + deviceId);
        }
        return siteId;
    }
}
