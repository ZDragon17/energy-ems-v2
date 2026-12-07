package com.energy.enterprise.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.enterprise.dto.DomainCapabilityRequests;
import com.energy.enterprise.engine.IntegrationSyncEngine;
import com.energy.enterprise.entity.IntegrationSyncJob;
import com.energy.enterprise.mapper.IntegrationSyncJobMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 外部系统同步服务：幂等作业、重试退避与回调验签。
 *
 * <p>同一（租户、外部系统、幂等键）只允许一条作业，重复提交直接复用；
 * 单行创建不包大事务，避免唯一冲突导致 PostgreSQL 事务进入 25P02 aborted 状态；
 * 作业进入 succeeded/failed 终态后拒绝重复回写。</p>
 */
@Service
@RequiredArgsConstructor
public class IntegrationSyncService {

    private final IntegrationSyncJobMapper jobMapper;
    private final DomainCapabilitySupport support;
    private final ObjectMapper objectMapper;

    /** 创建同步作业（幂等，显式按目标租户隔离）。 */
    public IntegrationSyncJob createJob(DomainCapabilityRequests.IntegrationSync request) {
        if (request == null || request.getSystemCode() == null || request.getSystemCode().isBlank()) {
            throw new BusinessException("外部系统标识不能为空");
        }
        if (request.getIdempotencyKey() == null || request.getIdempotencyKey().isBlank()) {
            throw new BusinessException("幂等键不能为空");
        }
        Long siteId = null;
        Long targetTenantId;
        if (request.getSiteId() != null) {
            DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(request.getSiteId());
            siteId = st.siteId();
            targetTenantId = st.tenantId();
        } else {
            targetTenantId = support.currentTenantId();
        }
        IntegrationSyncJob existing = findJob(targetTenantId, request.getSystemCode(), request.getIdempotencyKey());
        if (existing != null) {
            return existing;
        }
        Instant now = Instant.now();
        IntegrationSyncEngine.ScheduleResult schedule = IntegrationSyncEngine.schedule(
                request.getIntervalSeconds(), 0, now, now);
        IntegrationSyncJob job = new IntegrationSyncJob();
        job.setTenantId(targetTenantId);
        job.setSiteId(siteId);
        job.setSystemCode(request.getSystemCode());
        job.setDirection(request.getDirection() == null ? "outbound" : request.getDirection());
        job.setResource(request.getResource() == null ? request.getSystemCode() : request.getResource());
        job.setIdempotencyKey(request.getIdempotencyKey());
        job.setStatus("pending");
        job.setAttempts(0);
        job.setNextRetryAt(toLocalDateTime(schedule.nextRunAt()));
        job.setRequestDigest(IntegrationSyncEngine.digest(request.getPayload()));
        job.setPolicySnapshot(policy(request));
        job.setCreateTime(LocalDateTime.now());
        try {
            jobMapper.insert(job);
            return job;
        } catch (DuplicateKeyException e) {
            IntegrationSyncJob concurrent = findJob(
                    targetTenantId, request.getSystemCode(), request.getIdempotencyKey());
            if (concurrent != null) {
                return concurrent;
            }
            throw new BusinessException(409, "同步作业创建冲突");
        }
    }

    /**
     * 完成一次同步尝试（行锁 + 终态守卫）。
     *
     * @param jobId 作业ID
     * @param success 是否成功
     * @param responsePayload 响应体（留痕摘要）
     * @param httpStatus HTTP 状态码
     * @param networkError 是否为网络类异常
     */
    @Transactional
    public IntegrationSyncJob completeJob(Long jobId, boolean success,
            String responsePayload, int httpStatus, boolean networkError) {
        IntegrationSyncJob job = lockJob(jobId);
        if ("succeeded".equals(job.getStatus()) || "failed".equals(job.getStatus())) {
            throw new BusinessException(409, "同步作业已进入终态(" + job.getStatus() + ")，不可重复回写");
        }
        if (success) {
            job.setStatus("succeeded");
            job.setResponseDigest(IntegrationSyncEngine.digest(responsePayload));
            job.setLastError(null);
            job.setNextRetryAt(null);
        } else {
            job.setAttempts(nextAttempts(job));
            job.setLastError(truncate("同步失败: HTTP " + httpStatus));
            IntegrationSyncEngine.FailureKind kind =
                    IntegrationSyncEngine.classifyFailure(httpStatus, networkError);
            if (kind == IntegrationSyncEngine.FailureKind.PERMANENT) {
                job.setStatus("failed");
                job.setNextRetryAt(null);
            } else {
                job.setStatus("pending");
                long backoff = IntegrationSyncEngine.backoffSeconds(job.getAttempts());
                job.setNextRetryAt(LocalDateTime.now().plusSeconds(backoff));
            }
        }
        job.setUpdateTime(LocalDateTime.now());
        jobMapper.updateById(job);
        return job;
    }

    /** 回调验签。 */
    public Map<String, Object> verifyCallback(DomainCapabilityRequests.IntegrationCallback request) {
        if (request == null) {
            throw new BusinessException("回调请求不能为空");
        }
        long now = Instant.now().getEpochSecond();
        IntegrationSyncEngine.CallbackVerification verification =
                IntegrationSyncEngine.verifyCallback(request.getSecret(), request.getTimestamp(),
                        request.getPayload(), request.getSignature(), now);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("valid", verification.valid());
        result.put("reason", verification.reason());
        result.put("algorithmVersion", IntegrationSyncEngine.ALGORITHM_VERSION);
        return result;
    }

    /** 查询站点下的同步作业。 */
    public List<IntegrationSyncJob> listJobs(Long siteId, String systemCode) {
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(siteId);
        LambdaQueryWrapper<IntegrationSyncJob> query = new LambdaQueryWrapper<IntegrationSyncJob>()
                .eq(IntegrationSyncJob::getTenantId, st.tenantId())
                .eq(IntegrationSyncJob::getSiteId, st.siteId())
                .orderByDesc(IntegrationSyncJob::getId);
        if (systemCode != null && !systemCode.isBlank()) {
            query.eq(IntegrationSyncJob::getSystemCode, systemCode);
        }
        return jobMapper.selectList(query);
    }

    private static int nextAttempts(IntegrationSyncJob job) {
        return (job.getAttempts() == null ? 0 : job.getAttempts()) + 1;
    }

    private IntegrationSyncJob findJob(Long tenantId, String systemCode, String idempotencyKey) {
        return jobMapper.selectOne(new LambdaQueryWrapper<IntegrationSyncJob>()
                .eq(IntegrationSyncJob::getTenantId, tenantId)
                .eq(IntegrationSyncJob::getSystemCode, systemCode)
                .eq(IntegrationSyncJob::getIdempotencyKey, idempotencyKey));
    }

    private IntegrationSyncJob lockJob(Long jobId) {
        if (jobId == null) {
            throw new BusinessException("必须指定同步作业");
        }
        IntegrationSyncJob job = jobMapper.lockById(jobId);
        if (job == null || !support.canReadTenant(job.getTenantId())) {
            throw new BusinessException(404, "同步作业不存在");
        }
        if (job.getSiteId() != null) {
            support.requireSiteOwned(job.getSiteId());
        }
        return job;
    }

    private String policy(DomainCapabilityRequests.IntegrationSync request) {
        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("intervalSeconds", request.getIntervalSeconds());
        policy.put("maxAttempts", IntegrationSyncEngine.maxAttempts(maxAttempts(request)));
        try {
            return objectMapper.writeValueAsString(policy);
        } catch (JsonProcessingException e) {
            throw new BusinessException(500, "同步策略序列化失败");
        }
    }

    private static BigDecimal maxAttempts(DomainCapabilityRequests.IntegrationSync request) {
        return request.getMaxAttempts() == null
                ? null : BigDecimal.valueOf(request.getMaxAttempts());
    }

    private static LocalDateTime toLocalDateTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneId.systemDefault());
    }

    private static String truncate(String value) {
        return value.length() <= 512 ? value : value.substring(0, 512);
    }
}
