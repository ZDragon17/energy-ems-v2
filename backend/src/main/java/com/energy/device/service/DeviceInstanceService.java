package com.energy.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.device.dto.DeviceInstanceRequest;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 设备实例业务服务。
 */
@Service
@RequiredArgsConstructor
public class DeviceInstanceService {

    private final DeviceInstanceMapper deviceInstanceMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final com.energy.device.lifecycle.mapper.DeviceLifecycleEventMapper lifecycleEventMapper;

    /** Redis 实时状态 key 前缀 */
    public static final String STATE_KEY_PREFIX = "device:state:";

    /**
     * 多条件查询设备。
     *
     * @param siteId   站点ID（可选）
     * @param productId 产品ID（可选）
     * @param status   在线状态（可选）
     * @return 列表
     */
    public List<DeviceInstance> list(Long siteId, Long productId, String status) {
        TenantContext.assertSiteVisible(siteId);
        LambdaQueryWrapper<DeviceInstance> qw = new LambdaQueryWrapper<>();
        // 非超管按当前会话租户隔离（管理员豁免绑定限制后仍不可跨租户）
        if (!com.energy.common.context.TenantContextHolder.isSuperAdmin()) {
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
     * 按主键查询（多租户收口：设备必属某站点，跨站点读取直接拒绝）。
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
     * 创建设备，校验 SN 唯一。
     *
     * @param req 请求
     * @return 新实体
     */
    public DeviceInstance create(DeviceInstanceRequest req) {
        TenantContext.assertSiteVisible(req.getSiteId());
        Long cnt = deviceInstanceMapper.selectCount(
                new LambdaQueryWrapper<DeviceInstance>().eq(DeviceInstance::getSn, req.getSn()));
        if (cnt != null && cnt > 0) {
            throw new BusinessException("SN 已存在: " + req.getSn());
        }
        DeviceInstance entity = new DeviceInstance();
        BeanUtils.copyProperties(req, entity);
        if (entity.getProtocol() == null) {
            entity.setProtocol("mqtt");
        }
        // 新增归属当前会话租户（null 兜底 1，与全仓 currentTenantId 约定一致）
        Long tid = TenantContext.getTenantId();
        entity.setTenantId(tid == null ? 1L : tid);
        entity.setStatus("offline");
        entity.setLastHeartbeat(LocalDateTime.now());
        deviceInstanceMapper.insert(entity);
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
     * @param id  主键
     * @param req 请求
     * @return 实体
     */
    public DeviceInstance update(Long id, DeviceInstanceRequest req) {
        DeviceInstance entity = getById(id);
        if (!entity.getSn().equals(req.getSn())) {
            Long cnt = deviceInstanceMapper.selectCount(
                    new LambdaQueryWrapper<DeviceInstance>().eq(DeviceInstance::getSn, req.getSn()));
            if (cnt != null && cnt > 0) {
                throw new BusinessException("SN 已存在: " + req.getSn());
            }
        }
        BeanUtils.copyProperties(req, entity);
        entity.setId(id);
        deviceInstanceMapper.updateById(entity);
        return entity;
    }

    /**
     * 逻辑删除（多租户收口：先经 getById 站点守卫，防跨站点删设备）。
     *
     * @param id 主键
     */
    public void delete(Long id) {
        getById(id);
        deviceInstanceMapper.deleteById(id);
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
}
