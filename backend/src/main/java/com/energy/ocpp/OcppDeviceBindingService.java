package com.energy.ocpp;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.iot.auth.DeviceApiKey;
import com.energy.ocpp.entity.OcppChargePoint;
import com.energy.ocpp.mapper.OcppChargePointMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 桩 ↔ 设备绑定服务：握手期绑定校验与管理端绑定/解绑/分页。
 *
 * <p>采用预注册模式（禁止首个 Boot 自动绑定）：握手时 Key 的租户/设备必须与
 * {@code ocpp_charge_point} 绑定行一致，失败一律 403 固定原因码。</p>
 */
@Service
@RequiredArgsConstructor
public class OcppDeviceBindingService {

    /** 绑定失败固定原因码：未预注册。 */
    public static final String REASON_UNBOUND = "unbound-charge-point";
    /** 绑定失败固定原因码：Key 与设备不一致。 */
    public static final String REASON_MISMATCH = "device-key-mismatch";

    private final OcppChargePointMapper chargePointMapper;
    private final DeviceInstanceMapper deviceInstanceMapper;

    /**
     * 握手期解析绑定：先恢复租户上下文再查 ocpp_* 表（否则行级过滤器旁路）。
     *
     * <p>调用方（握手拦截器）负责在 finally 中 clear；失败路径本方法也清理，
     * 保证不会带着未校验的身份继续查库。</p>
     *
     * @param cpId 桩编号
     * @param key  已通过 {@code DeviceApiKeyService.verify} 的 Key 实体
     * @return 握手会话上下文（socket 为 null，连接建立后由 endpoint 补全）
     */
    public OcppContext resolveForHandshake(String cpId, DeviceApiKey key) {
        if (cpId == null || cpId.isBlank() || key == null) {
            TenantContext.clear();
            throw new BusinessException(403, REASON_UNBOUND);
        }
        TenantContext.clear();
        TenantContext.setTenantId(key.getTenantId());
        TenantContext.setUserId(null);
        TenantContext.setCrossTenant(false);
        try {
            OcppChargePoint cp = chargePointMapper.selectOne(
                    new LambdaQueryWrapper<OcppChargePoint>()
                            .eq(OcppChargePoint::getChargePointId, cpId));
            if (cp == null) {
                throw new BusinessException(403, REASON_UNBOUND);
            }
            if (!Objects.equals(cp.getDeviceId(), key.getDeviceId())) {
                throw new BusinessException(403, REASON_MISMATCH);
            }
            DeviceInstance device = deviceInstanceMapper.selectById(cp.getDeviceId());
            if (device == null || !Objects.equals(device.getTenantId(), key.getTenantId())
                    || !"ocpp".equalsIgnoreCase(String.valueOf(device.getProtocol()))) {
                throw new BusinessException(403, REASON_MISMATCH);
            }
            Long siteId = cp.getSiteId() != null ? cp.getSiteId() : device.getSiteId();
            Set<Long> siteIds = siteId == null ? Set.of() : Set.of(siteId);
            TenantContext.setVisibleSiteIds(siteIds);
            return new OcppContext(cpId, cp.getDeviceId(), key.getTenantId(),
                    siteIds, device.getSn(), null);
        } catch (BusinessException e) {
            TenantContext.clear();
            throw e;
        } catch (RuntimeException e) {
            TenantContext.clear();
            throw new BusinessException(403, REASON_MISMATCH);
        }
    }

    /**
     * 管理端绑定：设备必须属于当前租户且站点可见。
     *
     * @param cpId     桩编号
     * @param deviceId 设备ID
     */
    public void bind(String cpId, Long deviceId) {
        if (cpId == null || !cpId.matches("[A-Za-z0-9_.\\-]{1,64}")) {
            throw new BusinessException(400, "chargePointId 非法");
        }
        DeviceInstance device = deviceInstanceMapper.selectById(deviceId);
        if (device == null) {
            throw new BusinessException(404, "设备不存在");
        }
        // 复审 3.3：currentTenant==null 时 fail-closed（缺少租户上下文不允许绑定）；
        // 原逻辑 null 即跳过跨租户校验，可能在无上下文调度/异常链下越权绑定。
        Long currentTenant = TenantContext.getTenantId();
        if (currentTenant == null || !currentTenant.equals(device.getTenantId())) {
            throw new BusinessException(403, "跨租户绑定被拒绝");
        }
        TenantContext.requireSiteVisible(device.getSiteId());
        if (!"ocpp".equalsIgnoreCase(String.valueOf(device.getProtocol()))) {
            throw new BusinessException(400, "设备协议不是 ocpp");
        }
        chargePointMapper.upsertBinding(device.getTenantId(), device.getSiteId(), deviceId, cpId);
    }

    /**
     * 管理端解绑（租户条件由行级过滤器追加）。
     *
     * @param cpId 桩编号
     */
    public void unbind(String cpId) {
        if (cpId == null || cpId.isBlank()) {
            throw new BusinessException(400, "chargePointId 非法");
        }
        chargePointMapper.delete(new LambdaQueryWrapper<OcppChargePoint>()
                .eq(OcppChargePoint::getChargePointId, cpId));
    }

    /**
     * 桩总数（管理列表分页用，与 page 的 keyword 口径一致）。
     *
     * @param keyword 桩编号模糊关键字，可为空
     * @return 记录数
     */
    public long count(String keyword) {
        LambdaQueryWrapper<OcppChargePoint> query = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            query.like(OcppChargePoint::getChargePointId, keyword);
        }
        Long total = chargePointMapper.selectCount(query);
        return total == null ? 0L : total;
    }

    /**
     * 桩列表分页（T04 管理 API 与运维排障共用）。
     *
     * @param pageNum  页码，从 1 开始
     * @param pageSize 每页条数，硬上限 500
     * @param keyword  桩编号模糊关键字，可为空
     * @return 当前页记录
     */
    public List<OcppChargePoint> page(int pageNum, int pageSize, String keyword) {
        int safePage = Math.max(1, pageNum);
        int safeSize = Math.min(500, Math.max(1, pageSize));
        Page<OcppChargePoint> page = new Page<>(safePage, safeSize);
        LambdaQueryWrapper<OcppChargePoint> query = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            query.like(OcppChargePoint::getChargePointId, keyword);
        }
        query.orderByDesc(OcppChargePoint::getUpdateTime);
        return chargePointMapper.selectPage(page, query).getRecords();
    }
}
