package com.energy.system.service;

import com.energy.common.exception.BusinessException;
import com.energy.system.entity.SysTenant;
import com.energy.system.mapper.SysTenantMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 租户可用状态门（登录 + 每请求）：只有 {@code status=1 && deleted=0} 的租户可用。
 *
 * <p>为什么缓存而不是每请求查表：租户停用极少发生，但用户请求高频；
 * 短 TTL（默认 5 秒）+ 本实例停用提交后主动失效，兼顾「停用立即生效（单实例）」与
 * 「不逐请求 SELECT」。多实例时各实例最多滞后一个 TTL——刻意不做长期缓存，
 * 避免停用租户长期有效。数据库异常不写缓存（不得把故障解释成「启用」）。</p>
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
     * 租户是否可用（正负结果均短 TTL 缓存；并发 miss 由 ConcurrentHashMap.compute
     * 的同 key 串行化合并为一次查询）。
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
        Entry fresh = cache.compute(tenantId, (id, old) -> {
            long ts = System.currentTimeMillis();
            if (old != null && old.expireAt() > ts) {
                return old;
            }
            // 查库异常直接抛出：不写「启用」缓存，调用方按失败处理（fail-closed）
            return load(id, ts);
        });
        if (cache.size() > CACHE_MAX) {
            purgeExpired(now);
        }
        return fresh.active();
    }

    /**
     * 租户状态变更提交后主动失效缓存（调用方保证在事务提交后调用；
     * 事务内调用会先失效再被旧值回填，效果被 TTL 抹平）。
     *
     * @param tenantId 租户ID
     */
    public void invalidate(Long tenantId) {
        if (tenantId != null) {
            cache.remove(tenantId);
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
