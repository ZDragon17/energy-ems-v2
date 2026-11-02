package com.energy.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.spi.TenantModuleProvider;
import com.energy.system.entity.TenantModule;
import com.energy.system.mapper.TenantModuleMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 租户开通模块查询，带进程内短 TTL 缓存。
 *
 * <p>为什么缓存：模块拦截器每个受控请求都要查一次，tenant_module 变更极少；
 * 为什么是短 TTL 而非登录时写会话：运营停用某模块后应在 TTL 内对已登录用户生效，不必等重新登录。
 * 单体单实例部署，进程内缓存足够；多实例时各实例最多滞后一个 TTL。</p>
 */
@Service
public class TenantModuleProviderImpl implements TenantModuleProvider {

    private record Entry(Set<String> modules, long expireAt) {
    }

    private final TenantModuleMapper tenantModuleMapper;
    private final long ttlMillis;
    private final Map<Long, Entry> cache = new ConcurrentHashMap<>();

    public TenantModuleProviderImpl(TenantModuleMapper tenantModuleMapper,
                                    @Value("${energy.tenant-module.cache-ttl-seconds:60}") long ttlSeconds) {
        this.tenantModuleMapper = tenantModuleMapper;
        this.ttlMillis = ttlSeconds * 1000;
    }

    @Override
    public Set<String> enabledModules(Long tenantId) {
        long now = System.currentTimeMillis();
        Entry hit = cache.get(tenantId);
        if (hit != null && hit.expireAt() > now) {
            return hit.modules();
        }
        LambdaQueryWrapper<TenantModule> qw = new LambdaQueryWrapper<>();
        qw.select(TenantModule::getModuleCode)
                .eq(TenantModule::getTenantId, tenantId)
                .eq(TenantModule::getEnabled, 1);
        Set<String> modules = tenantModuleMapper.selectList(qw).stream()
                .map(TenantModule::getModuleCode)
                .collect(Collectors.toUnmodifiableSet());
        cache.put(tenantId, new Entry(modules, now + ttlMillis));
        return modules;
    }
}
