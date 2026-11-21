package com.energy.system.service;

import com.energy.common.exception.BusinessException;
import com.energy.common.support.CacheGeneration;
import com.energy.common.support.ClusterSignals;
import com.energy.system.entity.SysTenant;
import com.energy.system.mapper.SysTenantMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 租户可用状态门（登录 + 每请求）：只有 {@code status=1 && deleted=0} 的租户可用。
 *
 * <p>为什么缓存而不是每请求查表：租户停用极少发生，但用户请求高频；
 * 短 TTL（默认 5 秒）加提交后失效，兼顾停用及时生效与查询负载。
 * 多实例启用集群通知后，其他副本收到事件即失效，通知丢失由 TTL 兜底。
 * 数据库异常不写缓存。</p>
 *
 * <p>空 id / 不存在 / 已删除一律拒绝；不把未知租户当默认 1。</p>
 */
@Service
public class TenantAccessService {

    /** 缓存条目上限（租户数量级小，防御异常输入撑爆内存） */
    static final int CACHE_MAX = 1024;

    private record Entry(boolean active, long expireAt) {
    }

    private final SysTenantMapper tenantMapper;
    private final long ttlMillis;
    private final Map<Long, Entry> cache = new ConcurrentHashMap<>();
    private final CacheGeneration generation = new CacheGeneration();

    public TenantAccessService(SysTenantMapper tenantMapper,
                               @Value("${energy.tenant-status.cache-ttl-seconds:5}") long ttlSeconds) {
        this.tenantMapper = tenantMapper;
        this.ttlMillis = Math.max(1_000L, ttlSeconds * 1000L);
    }

    /**
     * 要求租户当前可用；不可用抛 403（登录与每请求门共用）。
     *
     * @param tenantId 租户ID（可为 null：直接拒绝）
     */
    public void requireActive(Long tenantId) {
        if (tenantId == null || !isActive(tenantId)) {
            throw new BusinessException(403, "租户不存在或已停用");
        }
    }

    /**
     * 租户是否可用（正负结果均使用短 TTL）。
     *
     * @param tenantId 租户ID
     * @return true=status=1 且未删除
     */
    public boolean isActive(Long tenantId) {
        if (tenantId == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        Entry hit = cache.get(tenantId);
        if (hit != null && hit.expireAt() > now) {
            return hit.active();
        }
        long snapshot = generation.snapshot();
        // 在缓存锁外查库，提交后失效不等待在途查询。数据库异常直接向调用方传播。
        Entry fresh = load(tenantId, now);
        generation.storeIfCurrent(snapshot, () -> {
            if (cache.size() >= CACHE_MAX) {
                purgeExpired(now);
            }
            if (cache.size() < CACHE_MAX || cache.containsKey(tenantId)) {
                cache.put(tenantId, fresh);
            }
        });
        return fresh.active();
    }

    @EventListener
    public void onClusterEviction(ClusterSignals.Eviction eviction) {
        if (eviction.cache() == ClusterSignals.Cache.TENANT_STATUS) {
            invalidate(Long.valueOf(eviction.key()));
        }
    }

    /** 清除本实例缓存。业务写入通过提交后通知触发。 */
    public void invalidate(Long tenantId) {
        if (tenantId != null) {
            generation.evict(() -> cache.remove(tenantId));
        }
    }

    private Entry load(Long tenantId, long now) {
        SysTenant tenant = tenantMapper.selectById(tenantId);
        boolean active = tenant != null
                && tenant.getStatus() != null && tenant.getStatus() == 1
                && (tenant.getDeleted() == null || tenant.getDeleted() == 0);
        return new Entry(active, now + ttlMillis);
    }

    private void purgeExpired(long now) {
        cache.entrySet().removeIf(e -> e.getValue().expireAt() <= now);
    }
}
