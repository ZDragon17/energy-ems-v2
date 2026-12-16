package com.energy.enterprise.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.enterprise.dto.DomainCapabilityRequests;
import com.energy.enterprise.engine.OtaDownloadEngine;
import com.energy.enterprise.entity.OtaDownloadSession;
import com.energy.enterprise.mapper.OtaDownloadSessionMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * OTA 下载服务：计划、分片、断点续传、校验与自动回滚。
 *
 * <p>会话以（租户、SN、固件编码、版本）唯一；分片、校验、完成与回滚均先加行锁串行化，
 * 校验失败时持久化 {@code failed} 状态并返回 409。</p>
 */
@Service
@RequiredArgsConstructor
public class OtaDownloadService {

    private final OtaDownloadSessionMapper sessionMapper;
    private final DomainCapabilitySupport support;
    private final ObjectMapper objectMapper;

    /** 建立下载计划。 */
    public OtaDownloadSession plan(DomainCapabilityRequests.OtaPlan request) {
        if (request == null) {
            throw new BusinessException("下载计划请求不能为空");
        }
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(request.getSiteId());
        Long siteId = st.siteId();
        OtaDownloadEngine.DownloadSession planned = OtaDownloadEngine.plan(0L, request.getSn(),
                request.getFirmwareCode(), request.getVersion(), request.getTotalSize(),
                request.getChunkSize(), request.getChecksumSha256(), request.getSignature());
        OtaDownloadSession entity = new OtaDownloadSession();
        entity.setTenantId(st.tenantId());
        entity.setSiteId(siteId);
        entity.setDeviceId(request.getDeviceId());
        entity.setSn(request.getSn());
        entity.setFirmwareCode(request.getFirmwareCode());
        entity.setVersion(request.getVersion());
        entity.setTotalSize(request.getTotalSize());
        entity.setChunkSize(request.getChunkSize());
        entity.setTransferredBytes(0L);
        entity.setResumeOffset(0L);
        entity.setChecksumSha256(planned.checksumSha256());
        entity.setSignature(request.getSignature());
        entity.setStatus("planned");
        entity.setHealthSnapshot("{}");
        entity.setAlgorithmVersion(OtaDownloadEngine.ALGORITHM_VERSION);
        entity.setCreateTime(LocalDateTime.now());
        try {
            sessionMapper.insert(entity);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(409, "该固件版本已有下载会话");
        }
        return entity;
    }

    /** 接收分片并推进续传位置（行锁串行化）。 */
    @Transactional
    public OtaDownloadSession acceptChunk(DomainCapabilityRequests.OtaChunk request) {
        if (request == null) {
            throw new BusinessException("分片请求不能为空");
        }
        OtaDownloadSession entity = lockSession(request.getSessionId());
        OtaDownloadEngine.DownloadSession current = toEngineSession(entity);
        OtaDownloadEngine.ChunkResult result =
                OtaDownloadEngine.acceptChunk(current, request.getOffset(), request.getLength());
        if (!result.accepted()) {
            throw new BusinessException(409, result.reason());
        }
        OtaDownloadEngine.DownloadSession updated = result.session();
        entity.setTransferredBytes(updated.transferredBytes());
        entity.setResumeOffset(updated.resumeOffset());
        entity.setStatus(updated.status());
        entity.setFailureReason(null);
        entity.setUpdateTime(LocalDateTime.now());
        sessionMapper.updateById(entity);
        return entity;
    }

    /** 校验下载完整性；完整下载首次校验失败时记录失败，不改写已校验或已结束状态。 */
    @Transactional(noRollbackFor = BusinessException.class)
    public OtaDownloadSession verify(DomainCapabilityRequests.OtaVerify request) {
        if (request == null) {
            throw new BusinessException("校验请求不能为空");
        }
        OtaDownloadSession entity = lockSession(request.getSessionId());
        if ("completed".equals(entity.getStatus()) || "rolled_back".equals(entity.getStatus())) {
            throw new BusinessException(409, "会话已结束，不能重新校验");
        }
        OtaDownloadEngine.DownloadSession session = toEngineSession(entity);
        OtaDownloadEngine.VerifyResult result = OtaDownloadEngine.verify(session, request.getComputedSha256());
        if ("verified".equals(entity.getStatus())) {
            if (!result.verified()) {
                throw new BusinessException(409, result.reason());
            }
            return entity;
        }
        if (!result.verified()) {
            if (session.transferredBytes() != session.totalSize()) {
                throw new BusinessException(409, result.reason());
            }
            entity.setStatus("failed");
            entity.setFailureReason(result.reason());
            entity.setUpdateTime(LocalDateTime.now());
            sessionMapper.updateById(entity);
            throw new BusinessException(409, result.reason());
        }
        entity.setStatus("verified");
        entity.setFailureReason(null);
        entity.setUpdateTime(LocalDateTime.now());
        sessionMapper.updateById(entity);
        return entity;
    }

    /** 标记下载完成（行锁保护状态机）。 */
    @Transactional
    public OtaDownloadSession complete(Long sessionId) {
        OtaDownloadSession entity = lockSession(sessionId);
        if (!"verified".equals(entity.getStatus())) {
            throw new BusinessException(409, "未通过校验的会话不能标记完成");
        }
        entity.setStatus("completed");
        entity.setCompletedTime(LocalDateTime.now());
        entity.setUpdateTime(LocalDateTime.now());
        sessionMapper.updateById(entity);
        return entity;
    }

    /** 自动回滚判定并落状态（行锁保护状态机）。 */
    @Transactional
    public OtaDownloadSession decideRollback(DomainCapabilityRequests.OtaRollback request) {
        if (request == null) {
            throw new BusinessException("回滚判定请求不能为空");
        }
        OtaDownloadSession entity = lockSession(request.getSessionId());
        OtaDownloadEngine.RollbackDecision decision = OtaDownloadEngine.autoRollback(
                request.getSuccessRate(), request.getLatencyPenaltyMs(),
                request.getMinSuccessRate(), request.getMaxLatencyPenaltyMs());
        if (!decision.rollback() && !"verified".equals(entity.getStatus())) {
            throw new BusinessException(409, "会话未通过校验，不能标记完成（当前状态 "
                    + entity.getStatus() + "）");
        }
        Map<String, Object> health = Map.of(
                "successRate", request.getSuccessRate() == null ? BigDecimal.ZERO : request.getSuccessRate(),
                "latencyPenaltyMs", request.getLatencyPenaltyMs(),
                "decision", decision.reason());
        try {
            entity.setHealthSnapshot(objectMapper.writeValueAsString(health));
        } catch (JsonProcessingException e) {
            throw new BusinessException(500, "健康快照序列化失败");
        }
        entity.setStatus(decision.rollback() ? "rolled_back" : "completed");
        entity.setFailureReason(decision.rollback() ? decision.reason() : null);
        if (!decision.rollback()) {
            entity.setCompletedTime(LocalDateTime.now());
        }
        entity.setUpdateTime(LocalDateTime.now());
        sessionMapper.updateById(entity);
        return entity;
    }

    /** 查询某设备的下载会话。 */
    public List<OtaDownloadSession> listByDevice(Long siteId, String sn) {
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(siteId);
        return sessionMapper.selectList(new LambdaQueryWrapper<OtaDownloadSession>()
                .eq(OtaDownloadSession::getTenantId, st.tenantId())
                .eq(OtaDownloadSession::getSiteId, st.siteId())
                .eq(OtaDownloadSession::getSn, sn)
                .orderByDesc(OtaDownloadSession::getId));
    }

    /** 断点续传位置。 */
    public long resumeOffset(Long sessionId) {
        return OtaDownloadEngine.resumeOffset(toEngineSession(requireSession(sessionId)));
    }

    private OtaDownloadSession requireSession(Long sessionId) {
        if (sessionId == null) {
            throw new BusinessException("必须指定下载会话");
        }
        OtaDownloadSession entity = sessionMapper.selectById(sessionId);
        return checkSessionAccess(entity);
    }

    private OtaDownloadSession lockSession(Long sessionId) {
        if (sessionId == null) {
            throw new BusinessException("必须指定下载会话");
        }
        OtaDownloadSession entity = sessionMapper.lockById(sessionId);
        return checkSessionAccess(entity);
    }

    private OtaDownloadSession checkSessionAccess(OtaDownloadSession entity) {
        if (entity == null || !support.canReadTenant(entity.getTenantId())) {
            throw new BusinessException(404, "下载会话不存在");
        }
        support.requireSiteOwned(entity.getSiteId());
        return entity;
    }

    private static OtaDownloadEngine.DownloadSession toEngineSession(OtaDownloadSession entity) {
        return new OtaDownloadEngine.DownloadSession(entity.getId(), entity.getSn(),
                entity.getFirmwareCode(), entity.getVersion(), entity.getTotalSize(),
                entity.getChunkSize(), entity.getTransferredBytes(), entity.getResumeOffset(),
                entity.getChecksumSha256(), entity.getSignature(), entity.getStatus(),
                entity.getFailureReason());
    }
}
