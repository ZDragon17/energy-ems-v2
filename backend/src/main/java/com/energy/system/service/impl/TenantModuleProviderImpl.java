package com.energy.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.spi.TenantModuleProvider;
import com.energy.common.support.CacheGeneration;
import com.energy.common.support.ClusterSignals;
import com.energy.system.entity.TenantModule;
import com.energy.system.mapper.TenantModuleMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 租户开通模块查询，带进程内短 TTL 缓存。
 *
 * <p>为什么缓存：模块拦截器每个受控请求都要查一次，tenant_module 变更极少；
 * 为什么是短 TTL 而非登录时写会话：运营停用某模块后应在 TTL 内对已登录用户生效，不必等重新登录。
 * 启用集群通知时各实例收到变更即失效。通知丢失由 TTL 兜底。</p>
 *
 * <p><b>有效期语义（积木分层，2026-11-04）</b>：付费积木（premium）带 expires_at，
 * {@link #enabledModules} 只返回「enabled=1 且未过期」的模块——过期自动降级为未开通；
 * {@link #expiredModules} 返回「曾开通但已过期」的集合，供拦截器区分 403 文案（未开通 vs 请续费）。
 * expires_at=NULL 视为永久（免费积木/永久授权）。</p>
 */
@Service
public class TenantModuleProviderImpl implements TenantModuleProvider {

    private record Entry(Set<String> modules, Set<String> expired, long expireAt) {
    }

    private final TenantModuleMapper tenantModuleMapper;
    private final long ttlMillis;
    private final Map<Long, Entry> cache = new ConcurrentHashMap<>();
    private final CacheGeneration generation = new CacheGeneration();

    public TenantModuleProviderImpl(TenantModuleMapper tenantModuleMapper,
                                    @Value("${energy.tenant-module.cache-ttl-seconds:60}") long ttlSeconds) {
        this.tenantModuleMapper = tenantModuleMapper;
        this.ttlMillis = ttlSeconds * 1000;
    }

    @Override
    public Set<String> enabledModules(Long tenantId) {
        return entry(tenantId).modules();
    }

    @Override
    public Set<String> expiredModules(Long tenantId) {
        return entry(tenantId).expired();
    }

    @EventListener
    public void onClusterEviction(ClusterSignals.Eviction eviction) {
        if (eviction.cache() == ClusterSignals.Cache.TENANT_MODULE) {
            invalidate(Long.valueOf(eviction.key()));
        }
    }

    @Override
    public void invalidate(Long tenantId) {
        generation.evict(() -> cache.remove(tenantId));
    }

    /** 查库并缓存：有效集合（enabled=1 且未过期）+ 过期集合（enabled=1 但已过期） */
    private Entry entry(Long tenantId) {
        long now = System.currentTimeMillis();
        Entry hit = cache.get(tenantId);
        if (hit != null && hit.expireAt() > now) {
            return hit;
        }
        long snapshot = generation.snapshot();
        LocalDateTime nowTs = LocalDateTime.now();
        LambdaQueryWrapper<TenantModule> qw = new LambdaQueryWrapper<>();
        // 取全部 enabled 行，到期与否在下方按 expiresAt 分入 modules / expired
        qw.eq(TenantModule::getTenantId, tenantId)
                .eq(TenantModule::getEnabled, 1);
        Set<String> modules = new HashSet<>();
        Set<String> expired = new HashSet<>();
        for (TenantModule m : tenantModuleMapper.selectList(qw)) {
            boolean expiredRow = m.getExpiresAt() != null && !m.getExpiresAt().isAfter(nowTs);
            (expiredRow ? expired : modules).add(m.getModuleCode());
        }
        Entry entry = new Entry(Set.copyOf(modules), Set.copyOf(expired), now + ttlMillis);
        generation.storeIfCurrent(snapshot, () -> cache.put(tenantId, entry));
        return entry;
    }
}
