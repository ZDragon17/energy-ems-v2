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
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AI 平台服务：特征版本、训练状态机、实验分流与模型漂移。
 *
 * <p>复用 V96 的领域对象与事件承载 AI 域主数据：
 * 特征集/训练任务落 domain_object，训练状态流转与分流结果落 domain_event。</p>
 */
@Service
@RequiredArgsConstructor
public class AiPlatformService {

    private final DomainObjectMapper objectMapper;
    private final DomainEventMapper eventMapper;
    private final DomainCapabilitySupport support;
    private final ObjectMapper objectMapperJson;

    /** 计算下一个特征集版本。 */
    public Map<String, Object> nextFeatureVersion(Long siteId, String featureCode) {
        support.requireSiteOwned(siteId);
        if (featureCode == null || featureCode.isBlank()) {
            throw new BusinessException("特征集编码不能为空");
        }
        DomainObject existing = findFeatureSet(siteId, featureCode);
        String current = existing == null ? null : attribute(existing.getAttributes(), "version");
        String next = AiPlatformEngine.nextFeatureVersion(current);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("featureCode", featureCode);
        result.put("currentVersion", current);
        result.put("nextVersion", next);
        result.put("algorithmVersion", AiPlatformEngine.ALGORITHM_VERSION);
        return result;
    }

    /** 推进训练任务状态。 */
    @Transactional
    public Map<String, Object> transitionTraining(DomainCapabilityRequests.AiTrainingTransition request) {
        if (request == null || request.getFeatureCode() == null || request.getFeatureCode().isBlank()) {
            throw new BusinessException("训练任务缺少特征集编码");
        }
        Long siteId = support.requireSiteOwned(request.getSiteId());
        AiPlatformEngine.TrainingTransition transition =
                AiPlatformEngine.transition(request.getCurrentState(), request.getEvent());
        if (!transition.allowed()) {
            throw new BusinessException(409, transition.reason());
        }
        DomainObject run = findTrainingRun(siteId, request.getFeatureCode());
        if (run == null) {
            run = newRun(siteId, request.getFeatureCode(), transition.to());
        } else {
            Map<String, Object> attributes = new LinkedHashMap<>(readAttributes(run.getAttributes()));
            attributes.put("status", transition.to());
            run.setAttributes(toJson(attributes));
            run.setUpdateTime(LocalDateTime.now());
        }
        objectMapper.insertOrUpdate(run);
        String eventKey = "ai-training-" + run.getId() + "-" + transition.to();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("from", transition.from());
        payload.put("to", transition.to());
        recordEvent(siteId, "training_run", run.getId(), eventKey, payload);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", run.getCode());
        result.put("from", transition.from());
        result.put("to", transition.to());
        result.put("algorithmVersion", AiPlatformEngine.ALGORITHM_VERSION);
        return result;
    }

    /** 实验分流（确定性，同一主体结果稳定）。 */
    @Transactional
    public Map<String, Object> assignExperiment(DomainCapabilityRequests.AiExperiment request) {
        if (request == null) {
            throw new BusinessException("实验请求不能为空");
        }
        Long siteId = support.requireSiteOwned(request.getSiteId());
        int buckets = request.getBucketCount() == null ? 1000 : request.getBucketCount();
        AiPlatformEngine.Assignment assignment =
                AiPlatformEngine.assign(request.getSubjectId(), request.getVariants(), buckets);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("experiment", request.getExperimentCode());
        payload.put("variant", assignment.variant());
        payload.put("bucket", assignment.bucket());
        String eventKey = "experiment-" + request.getExperimentCode() + "-" + request.getSubjectId();
        recordEvent(siteId, "experiment", null, eventKey, payload);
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
        Long siteId = support.requireSiteOwned(request.getSiteId());
        AiPlatformEngine.DriftMonitorResult result = AiPlatformEngine.monitorDrift(
                request.getExpected(), request.getActual(), request.getThreshold());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("modelVersion", request.getModelVersion());
        payload.put("psi", result.psi());
        payload.put("drifted", result.drifted());
        String eventKey = "drift-" + request.getModelVersion() + "-" + System.currentTimeMillis();
        recordEvent(siteId, "model_monitor", null, eventKey, payload);
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("modelVersion", request.getModelVersion());
        output.put("psi", result.psi());
        output.put("drifted", result.drifted());
        output.put("reason", result.reason());
        return output;
    }

    private DomainObject findFeatureSet(Long siteId, String featureCode) {
        return objectMapper.selectOne(new LambdaQueryWrapper<DomainObject>()
                .eq(DomainObject::getSiteId, siteId)
                .eq(DomainObject::getDomain, "ai")
                .eq(DomainObject::getObjectType, "feature_set")
                .eq(DomainObject::getCode, featureCode));
    }

    private DomainObject findTrainingRun(Long siteId, String featureCode) {
        return objectMapper.selectOne(new LambdaQueryWrapper<DomainObject>()
                .eq(DomainObject::getSiteId, siteId)
                .eq(DomainObject::getDomain, "ai")
                .eq(DomainObject::getObjectType, "training_run")
                .eq(DomainObject::getCode, featureCode));
    }

    private DomainObject newRun(Long siteId, String featureCode, String state) {
        DomainObject run = new DomainObject();
        run.setTenantId(support.currentTenantId());
        run.setSiteId(siteId);
        run.setDomain("ai");
        run.setObjectType("training_run");
        run.setCode(featureCode);
        run.setName(featureCode);
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("status", state);
        run.setAttributes(toJson(attributes));
        run.setStatus("active");
        run.setVersion(1);
        run.setCreateTime(LocalDateTime.now());
        return run;
    }

    private void recordEvent(Long siteId, String eventType, Long objectId, String eventKey,
                             Map<String, Object> payload) {
        DomainEvent event = new DomainEvent();
        event.setTenantId(support.currentTenantId());
        event.setSiteId(siteId);
        event.setDomain("ai");
        event.setEventType(eventType);
        event.setObjectId(objectId);
        event.setEventKey(eventKey);
        event.setPayload(toJson(payload));
        event.setOutcome("recorded");
        event.setCreateTime(LocalDateTime.now());
        eventMapper.insert(event);
    }

    private Map<String, Object> readAttributes(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapperJson.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String attribute(String json, String key) {
        Object value = readAttributes(json).get(key);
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
