package com.energy.enterprise.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.enterprise.dto.DomainCapabilityRequests;
import com.energy.enterprise.engine.AiPlatformEngine;
import com.energy.enterprise.entity.DomainEvent;
import com.energy.enterprise.entity.DomainObject;
import com.energy.enterprise.mapper.DomainEventMapper;
import com.energy.enterprise.mapper.DomainObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AI 平台服务：特征版本、训练状态机、实验分流与模型漂移。
 *
 * <p>复用 V96 的领域对象与事件承载 AI 域主数据：
 * 所有读写显式按站点所属租户（{@code st.tenantId()}）隔离；
 * 实验分流写入幂等（{@code ON CONFLICT DO NOTHING}），重复分流稳定返回 200。</p>
 */
@Service
@RequiredArgsConstructor
public class AiPlatformService {

    private static final AtomicLong EVENT_SEQ = new AtomicLong(0);

    private final DomainObjectMapper objectMapper;
    private final DomainEventMapper eventMapper;
    private final DomainCapabilitySupport support;
    private final ObjectMapper objectMapperJson;

    /** 计算下一个特征集版本。 */
    public Map<String, Object> nextFeatureVersion(Long siteId, String featureCode) {
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(siteId);
        if (featureCode == null || featureCode.isBlank()) {
            throw new BusinessException("特征集编码不能为空");
        }
        DomainObject existing = findFeatureSet(st.tenantId(), st.siteId(), featureCode);
        String current = existing == null ? null : attribute(existing.getAttributes(), "version");
        String next = AiPlatformEngine.nextFeatureVersion(current);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("featureCode", featureCode);
        result.put("currentVersion", current);
        result.put("nextVersion", next);
        result.put("algorithmVersion", AiPlatformEngine.ALGORITHM_VERSION);
        return result;
    }

    /** 推进训练任务状态（基于已持久化状态 + CAS 版本保护）。 */
    @Transactional
    public Map<String, Object> transitionTraining(DomainCapabilityRequests.AiTrainingTransition request) {
        if (request == null || request.getFeatureCode() == null || request.getFeatureCode().isBlank()) {
            throw new BusinessException("训练任务缺少特征集编码");
        }
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(request.getSiteId());
        Long siteId = st.siteId();
        Long tenantId = st.tenantId();
        DomainObject run = findTrainingRun(tenantId, siteId, request.getFeatureCode());
        String persistedState = run == null ? null : attribute(run.getAttributes(), "status");
        if (persistedState != null && request.getCurrentState() != null
                && !persistedState.equals(request.getCurrentState())) {
            throw new BusinessException(409,
                    "训练任务当前状态为 " + persistedState + "，与请求状态 " + request.getCurrentState() + " 不一致");
        }
        String effectiveCurrent = persistedState != null ? persistedState : request.getCurrentState();
        AiPlatformEngine.TrainingTransition transition =
                AiPlatformEngine.transition(effectiveCurrent, request.getEvent());
        if (!transition.allowed()) {
            throw new BusinessException(409, transition.reason());
        }
        if (run == null) {
            run = newRun(tenantId, siteId, request.getFeatureCode(), transition.to());
            try {
                objectMapper.insert(run);
            } catch (DuplicateKeyException e) {
                throw new BusinessException(409, "训练任务并发冲突，请重试");
            }
        } else {
            Map<String, Object> attributes = new LinkedHashMap<>(run.getAttributes());
            attributes.put("status", transition.to());
            run.setAttributes(attributes);
            int expectedVersion = run.getVersion() == null ? 1 : run.getVersion();
            int updated = objectMapper.updateWithVersion(run, tenantId, expectedVersion);
            if (updated == 0) {
                throw new BusinessException(409, "训练任务状态已变化，请重试");
            }
            run.setVersion(expectedVersion + 1);
        }
        String eventKey = "ai-training-" + run.getId() + "-" + transition.from() + "-to-"
                + transition.to() + "-" + System.nanoTime() + "-" + EVENT_SEQ.incrementAndGet();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("from", transition.from());
        payload.put("to", transition.to());
        recordEventIgnoreConflict(tenantId, siteId, "training_run", run.getId(), eventKey, payload);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", run.getCode());
        result.put("from", transition.from());
        result.put("to", transition.to());
        result.put("algorithmVersion", AiPlatformEngine.ALGORITHM_VERSION);
        return result;
    }

    /** 实验分流（确定性 + 幂等，同一主体多次请求稳定返回）。 */
    @Transactional
    public Map<String, Object> assignExperiment(DomainCapabilityRequests.AiExperiment request) {
        if (request == null) {
            throw new BusinessException("实验请求不能为空");
        }
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(request.getSiteId());
        int buckets = request.getBucketCount() == null ? 1000 : request.getBucketCount();
        AiPlatformEngine.Assignment assignment =
                AiPlatformEngine.assign(request.getSubjectId(), request.getVariants(), buckets);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("experiment", request.getExperimentCode());
        payload.put("variant", assignment.variant());
        payload.put("bucket", assignment.bucket());
        String eventKey = "experiment-" + request.getExperimentCode() + "-" + request.getSubjectId();
        recordEventIgnoreConflict(st.tenantId(), st.siteId(), "experiment", null, eventKey, payload);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("experimentCode", request.getExperimentCode());
        result.put("subjectId", request.getSubjectId());
        result.put("variant", assignment.variant());
        result.put("bucket", assignment.bucket());
        result.put("bucketCount", assignment.bucketCount());
        return result;
    }

    /** 模型漂移监控。 */
    @Transactional
    public Map<String, Object> monitorDrift(DomainCapabilityRequests.AiDrift request) {
        if (request == null) {
            throw new BusinessException("漂移监控请求不能为空");
        }
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(request.getSiteId());
        AiPlatformEngine.DriftMonitorResult result = AiPlatformEngine.monitorDrift(
                request.getExpected(), request.getActual(), request.getThreshold());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("modelVersion", request.getModelVersion());
        payload.put("psi", result.psi());
        payload.put("drifted", result.drifted());
        String eventKey = "drift-" + request.getModelVersion() + "-" + System.nanoTime()
                + "-" + EVENT_SEQ.incrementAndGet();
        recordEventIgnoreConflict(st.tenantId(), st.siteId(), "model_monitor", null, eventKey, payload);
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("modelVersion", request.getModelVersion());
        output.put("psi", result.psi());
        output.put("drifted", result.drifted());
        output.put("reason", result.reason());
        return output;
    }

    private DomainObject findFeatureSet(Long tenantId, Long siteId, String featureCode) {
        return objectMapper.selectOne(new LambdaQueryWrapper<DomainObject>()
                .eq(DomainObject::getTenantId, tenantId)
                .eq(DomainObject::getSiteId, siteId)
                .eq(DomainObject::getDomain, "ai")
                .eq(DomainObject::getObjectType, "feature_set")
                .eq(DomainObject::getCode, featureCode));
    }

    private DomainObject findTrainingRun(Long tenantId, Long siteId, String featureCode) {
        return objectMapper.selectOne(new LambdaQueryWrapper<DomainObject>()
                .eq(DomainObject::getTenantId, tenantId)
                .eq(DomainObject::getSiteId, siteId)
                .eq(DomainObject::getDomain, "ai")
                .eq(DomainObject::getObjectType, "training_run")
                .eq(DomainObject::getCode, featureCode));
    }

    private DomainObject newRun(Long tenantId, Long siteId, String featureCode, String state) {
        DomainObject run = new DomainObject();
        run.setTenantId(tenantId);
        run.setSiteId(siteId);
        run.setDomain("ai");
        run.setObjectType("training_run");
        run.setCode(featureCode);
        run.setName(featureCode);
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("status", state);
        run.setAttributes(attributes);
        run.setStatus("active");
        run.setVersion(1);
        run.setCreateTime(LocalDateTime.now());
        return run;
    }

    private void recordEventIgnoreConflict(Long tenantId, Long siteId, String eventType, Long objectId,
                                           String eventKey, Map<String, Object> payload) {
        DomainEvent event = new DomainEvent();
        event.setTenantId(tenantId);
        event.setSiteId(siteId);
        event.setDomain("ai");
        event.setEventType(eventType);
        event.setObjectId(objectId);
        event.setEventKey(eventKey);
        event.setPayload(toJson(payload));
        event.setOutcome("recorded");
        event.setCreateTime(LocalDateTime.now());
        eventMapper.insertIgnore(event);
    }

    private String attribute(Map<String, Object> attributes, String key) {
        Object value = attributes == null ? null : attributes.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapperJson.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new BusinessException(500, "AI 域数据序列化失败");
        }
    }
}
