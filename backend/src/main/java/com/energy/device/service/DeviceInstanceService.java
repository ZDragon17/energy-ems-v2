package com.energy.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.context.TenantContextHolder;
import com.energy.common.exception.BusinessException;
import com.energy.common.support.ClusterSignals;
import com.energy.device.dto.DeviceInstanceRequest;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 设备实例业务服务。
 *
 * <p><b>站点是设备租户归属的事实源（权限闭环 A2）</b>：创建/编辑一律先按目标站点
 * DB 行（存在、未删除、调用者可见）校验，设备 tenantId 恒等于站点 tenantId
 * （超管为客户站点代建同理）。跨租户迁站与已有历史遥测的同租户迁站一律拒绝
 * （409）——device_telemetry 只有 SN，历史账单/收益按「当前」device_instance.site_id
 * 归属（TelemetryRevenueInputAssembler），普通编辑里搬站会让历史归属漂移；
 * 正式迁移需另行走数据迁移设计。站点查询用参数化 JdbcTemplate，避免新增
 * device→site 模块依赖边。</p>
 */
@Service
@RequiredArgsConstructor
public class DeviceInstanceService {

    private final DeviceInstanceMapper deviceInstanceMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final com.energy.device.lifecycle.mapper.DeviceLifecycleEventMapper lifecycleEventMapper;
    private final JdbcTemplate jdbcTemplate;
    private final ClusterSignals clusterSignals;

    /** Redis 实时状态 key 前缀 */
    public static final String STATE_KEY_PREFIX = "device:state:";

    /**
     * 站点归属行（DB 事实源快照）。
     *
     * @param tenantId 站点租户
     * @param deleted  逻辑删除标记
     */
    private record SiteRow(Long tenantId, Integer deleted) {
    }

    /**
     * 多条件查询设备。
     *
     * @param siteId    站点ID（可选）
     * @param productId 产品ID（可选）
     * @param status    在线状态（可选）
     * @return 列表
     */
    public List<DeviceInstance> list(Long siteId, Long productId, String status) {
        TenantContext.assertSiteVisible(siteId);
        LambdaQueryWrapper<DeviceInstance> qw = new LambdaQueryWrapper<>();
        // 非超管按当前会话租户隔离（管理员豁免绑定限制后仍不可跨租户）
        if (!TenantContextHolder.isSuperAdmin()) {
            qw.eq(DeviceInstance::getTenantId, TenantContext.getTenantId());
        }
        if (siteId != null) {
            qw.eq(DeviceInstance::getSiteId, siteId);
        } else {
            // 未指定站点时按可见集合过滤（null=超管不过滤）
            java.util.Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                qw.in(DeviceInstance::getSiteId, visible.isEmpty() ? java.util.Set.of(-1L) : visible);
            }
        }
        if (productId != null) {
            qw.eq(DeviceInstance::getProductId, productId);
        }
        if (status != null && !status.isBlank()) {
            qw.eq(DeviceInstance::getStatus, status);
        }
        qw.orderByDesc(DeviceInstance::getId);
        return deviceInstanceMapper.selectList(qw);
    }

    /**
     * 按主键查询（多租户收口：设备必属某站点，跨站点读取直接拒绝；
     * 非超管另断言设备租户与当前租户一致，历史脏数据在此拒绝而非自动修复）。
     *
     * @param id 主键
     * @return 实体
     */
    public DeviceInstance getById(Long id) {
        DeviceInstance entity = deviceInstanceMapper.selectById(id);
        if (entity == null) {
            throw new BusinessException(404, "设备不存在: " + id);
        }
        TenantContext.assertSiteVisible(entity.getSiteId());
        Long currentTenant = TenantContext.getTenantId();
        if (!TenantContextHolder.isSuperAdmin() && currentTenant != null
                && !currentTenant.equals(entity.getTenantId())) {
            // 设备行 tenantId 与其站点租户不一致的历史脏数据：拒绝而非在 GET 里修数据
            throw new BusinessException(403, "设备不属于当前租户");
        }
        return entity;
    }

    /**
     * 按 SN 查询。
     *
     * @param sn 序列号
     * @return 实体或 null
     */
    public DeviceInstance getBySn(String sn) {
        return deviceInstanceMapper.selectOne(
                new LambdaQueryWrapper<DeviceInstance>().eq(DeviceInstance::getSn, sn));
    }

    /**
     * 创建设备，校验 SN 唯一；设备租户取目标站点租户（DB 为事实源）。
     *
     * @param req 请求
     * @return 新实体
     */
    public DeviceInstance create(DeviceInstanceRequest req) {
        SiteRow site = requireWritableSite(req.getSiteId());
        assertSnUsable(req.getSn());
        Long cnt = deviceInstanceMapper.selectCount(
                new LambdaQueryWrapper<DeviceInstance>().eq(DeviceInstance::getSn, req.getSn()));
        if (cnt != null && cnt > 0) {
            throw new BusinessException(409, "SN 已存在: " + req.getSn());
        }
        DeviceInstance entity = new DeviceInstance();
        BeanUtils.copyProperties(req, entity);
        if (entity.getProtocol() == null) {
            entity.setProtocol("mqtt");
        }
        // 归属以目标站点 DB 租户为准：超管代建到客户站点即归该客户；
        // 不再沿用「操作者会话租户/null 兜底 1」，避免设备与站点租户不一致
        entity.setTenantId(site.tenantId());
        entity.setStatus("offline");
        entity.setLastHeartbeat(LocalDateTime.now());
        try {
            deviceInstanceMapper.insert(entity);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // check-then-insert 竞态兜底（R25 并发实测）：预检查通过后并发方抢先插入，
            // sn 唯一索引拒绝——转业务 409 而非裸 500（与 VPP 结算/工单 CAS 同口径）
            throw new BusinessException(409, "SN 已存在（并发注册冲突）: " + req.getSn());
        }
        clusterSignals.evictAfterCommit(ClusterSignals.Cache.DEVICE, entity.getSn());
        // 生命周期留痕（M2.5）：注册即审计；留痕失败不阻断注册主流程
        try {
            com.energy.device.lifecycle.DeviceLifecycleEvent event =
                    new com.energy.device.lifecycle.DeviceLifecycleEvent();
            event.setTenantId(entity.getTenantId() == null ? 1L : entity.getTenantId());
            event.setDeviceId(entity.getId());
            event.setEventType(com.energy.device.lifecycle.DeviceLifecycleEvent.REGISTER);
            event.setDetail("sn=" + entity.getSn() + " protocol=" + entity.getProtocol());
            event.setCreateTime(LocalDateTime.now());
            lifecycleEventMapper.insert(event);
        } catch (Exception e) {
            // 审计留痕是旁路：注册主流程已成功，不因审计失败回滚
        }
        return entity;
    }

    /**
     * 更新设备。
     *
     * <p>先按旧站点/旧租户确认有权编辑（{@link #getById}），再独立校验请求的目标站点：
     * 跨租户迁站一律拒绝（含超管）；同租户迁站仅在设备无历史遥测时允许，
     * 否则 409 保留旧归属，避免历史账单按新站点漂移。</p>
     *
     * @param id  主键
     * @param req 请求
     * @return 实体
     */
    public DeviceInstance update(Long id, DeviceInstanceRequest req) {
        DeviceInstance entity = getById(id);
        String oldSn = entity.getSn();
        if (!oldSn.equals(req.getSn())) {
            assertSnUsable(req.getSn());
            Long cnt = deviceInstanceMapper.selectCount(
                    new LambdaQueryWrapper<DeviceInstance>().eq(DeviceInstance::getSn, req.getSn()));
            if (cnt != null && cnt > 0) {
                throw new BusinessException(409, "SN 已存在: " + req.getSn());
            }
        }
        if (!Objects.equals(req.getSiteId(), entity.getSiteId())) {
            SiteRow target = requireWritableSite(req.getSiteId());
            if (!Objects.equals(target.tenantId(), entity.getTenantId())) {
                // 跨租户迁移牵涉历史遥测/账单/密钥/策略归属，普通编辑入口一律拒绝（含超管）
                throw new BusinessException(409, "禁止跨租户迁移设备（需数据迁移流程）");
            }
            boolean snChanged = !entity.getSn().equals(req.getSn());
            if (hasTelemetryHistory(entity.getSn())
                    || (snChanged && hasTelemetryHistory(req.getSn()))) {
                throw new BusinessException(409, "设备已有历史遥测，禁止迁站（避免历史账单归属漂移）");
            }
        }
        BeanUtils.copyProperties(req, entity);
        entity.setId(id);
        boolean updated;
        try {
            updated = deviceInstanceMapper.updateById(entity) > 0;
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 复审 CC-05③：改 SN 并发穿过查重由 V57 部分唯一索引兜底（create 同款 catch，口径对齐）
            throw new BusinessException(409, "设备 SN 已存在（并发提交）: " + req.getSn());
        }
        if (updated) {
            clusterSignals.evictAfterCommit(ClusterSignals.Cache.DEVICE, oldSn);
            if (!oldSn.equals(entity.getSn())) {
                clusterSignals.evictAfterCommit(ClusterSignals.Cache.DEVICE, entity.getSn());
            }
        }
        return entity;
    }

    /**
     * 逻辑删除（多租户收口：先经 getById 站点守卫，防跨站点删设备）。
     *
     * @param id 主键
     */
    public void delete(Long id) {
        DeviceInstance entity = getById(id);
        if (deviceInstanceMapper.deleteById(id) > 0) {
            clusterSignals.evictAfterCommit(ClusterSignals.Cache.DEVICE, entity.getSn());
        }
    }

    /**
     * 读取 Redis 中的实时状态。
     *
     * @param id 设备ID
     * @return 指标 → 值 的 map
     */
    public Map<Object, Object> readRealtimeState(Long id) {
        DeviceInstance device = getById(id);
        return stringRedisTemplate.opsForHash().entries(STATE_KEY_PREFIX + device.getSn());
    }

    /**
     * 目标站点校验：存在、未删除、调用者可见；非超管（有会话租户时）还须与当前租户一致。
     * 该站点行即写入时的租户事实源。
     */
    private SiteRow requireWritableSite(Long siteId) {
        if (siteId == null) {
            throw new BusinessException(400, "siteId 不能为空");
        }
        SiteRow site = jdbcTemplate.query(
                "SELECT tenant_id, deleted FROM site WHERE id = ?",
                rs -> rs.next()
                        ? new SiteRow(rs.getLong("tenant_id"), rs.getInt("deleted"))
                        : null,
                siteId);
        if (site == null || (site.deleted() != null && site.deleted() != 0)) {
            throw new BusinessException(404, "站点不存在: " + siteId);
        }
        // 站点可见性（非超管按会话可见集合；不可见抛 403）
        TenantContext.assertSiteVisible(siteId);
        Long currentTenant = TenantContext.getTenantId();
        if (!TenantContextHolder.isSuperAdmin() && currentTenant != null
                && !currentTenant.equals(site.tenantId())) {
            throw new BusinessException(403, "站点不属于当前租户");
        }
        return site;
    }

    /** 设备 SN 是否已有历史遥测（历史账单/收益按 SN + 当前 site_id 归属，迁站会改变历史口径）。 */
    private boolean hasTelemetryHistory(String sn) {
        if (sn == null || sn.isBlank()) {
            return false;
        }
        Long cnt = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM device_telemetry WHERE device_sn = ?", Long.class, sn);
        return cnt != null && cnt > 0;
    }

    /**
     * SN 占用检查含软删行：device_telemetry/bill 明细只有 SN 没有租户列，
     * 软删设备的 SN 一旦被他人复用，新设备会按 SN 读到旧设备的全部历史
     * （uq_device_instance_sn 只约束未删行，MyBatis-Plus 逻辑删查询拦不住）。
     */
    private void assertSnUsable(String sn) {
        Long cnt = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM device_instance WHERE sn = ?", Long.class, sn);
        if (cnt != null && cnt > 0) {
            throw new BusinessException(409, "SN 已被使用（含已删除设备，遥测历史不允许 SN 复用）: " + sn);
        }
    }
}
