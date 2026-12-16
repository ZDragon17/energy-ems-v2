package com.energy.enterprise.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.enterprise.dto.DomainCapabilityRequests;
import com.energy.enterprise.engine.DataQualityEngine;
import com.energy.enterprise.entity.DataQualityFinding;
import com.energy.enterprise.mapper.DataQualityFindingMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

/**
 * 数据质量服务：把引擎检测结果落成发现项，并支持处置闭环。
 *
 * <p>同一（租户、站点、指标、类型、整小时窗口）只保留一条发现项；
 * 加行锁避免并发覆盖，且对已处置（handled/ignored）的发现项保留处置态。</p>
 */
@Service
@RequiredArgsConstructor
public class DataQualityService {

    private final DataQualityFindingMapper findingMapper;
    private final DomainCapabilitySupport support;
    private final ObjectMapper objectMapper;

    /** 执行检测并落库。 */
    @Transactional
    public DataQualityFinding detect(DomainCapabilityRequests.DataQualityDetect request) {
        if (request == null || request.getMetric() == null || request.getMetric().isBlank()) {
            throw new BusinessException("检测指标不能为空");
        }
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(request.getSiteId());
        Long siteId = st.siteId();
        String kind = request.getKind() == null ? "anomaly" : request.getKind();
        // 窗口按整小时截断：同一小时内的重复检测落到同一窗口，
        // 否则每次调用的窗口都不同，唯一键形同虚设、发现项会重复堆积。
        LocalDateTime windowEnd = LocalDateTime.now().truncatedTo(ChronoUnit.HOURS);
        LocalDateTime windowStart = windowEnd.minusHours(24);

        BigDecimal observed = null;
        BigDecimal expected = null;
        BigDecimal score = null;
        String severity = "info";
        Map<String, Object> detail = Map.of();
        switch (kind) {
            case "anomaly" -> {
                DataQualityEngine.AnomalyResult result =
                        DataQualityEngine.detectAnomaly(request.getHistory(), request.getThreshold());
                observed = request.getHistory() == null || request.getHistory().isEmpty()
                        ? null : request.getHistory().get(request.getHistory().size() - 1);
                expected = result.median();
                score = result.score();
                severity = result.detected() ? "warn" : "info";
                detail = Map.of("reason", result.reason(), "mad", String.valueOf(result.mad()));
            }
            case "drift" -> {
                DataQualityEngine.DriftResult result = DataQualityEngine.detectDrift(
                        request.getBaselineMean(), request.getCurrentMean(), request.getTolerancePct());
                observed = result.currentMean();
                expected = result.baselineMean();
                score = result.driftPct();
                severity = result.drifted() ? "warn" : "info";
                detail = Map.of("reason", result.reason());
            }
            case "completeness" -> {
                int expectedCount = request.getHistory() == null ? 0 : request.getHistory().size();
                int actualCount = 0;
                if (request.getHistory() != null) {
                    for (BigDecimal value : request.getHistory()) {
                        if (value != null) {
                            actualCount++;
                        }
                    }
                }
                DataQualityEngine.Completeness result =
                        DataQualityEngine.completeness(Math.max(expectedCount, 1), actualCount);
                score = result.percent();
                severity = result.percent().compareTo(new BigDecimal("95")) < 0 ? "warn" : "info";
                detail = Map.of("expectedCount", result.expectedCount(),
                        "actualCount", result.actualCount());
            }
            case "interpolation" -> {
                List<BigDecimal> history = request.getHistory();
                BigDecimal previous = history == null || history.isEmpty()
                        ? null : history.get(history.size() - 1);
                BigDecimal next = history != null && history.size() > 1
                        ? history.get(history.size() - 2) : null;
                DataQualityEngine.InterpolationResult result =
                        DataQualityEngine.interpolate("linear", previous, next);
                observed = result.value();
                severity = result.interpolated() ? "info" : "warn";
                detail = Map.of("reason", result.reason(), "strategy", result.strategy());
            }
            default -> throw new BusinessException("未知检测类型: " + kind);
        }

        DataQualityFinding entity = findingMapper.lockByIdentity(
                st.tenantId(), siteId, request.getMetric(), kind, windowStart, windowEnd);
        boolean insert = entity == null;
        if (insert) {
            entity = new DataQualityFinding();
            entity.setTenantId(st.tenantId());
            entity.setSiteId(siteId);
            entity.setDeviceId(request.getDeviceId());
            entity.setMetric(request.getMetric());
            entity.setKind(kind);
            entity.setWindowStart(windowStart);
            entity.setWindowEnd(windowEnd);
            entity.setStatus("open");
            entity.setCreateTime(LocalDateTime.now());
        }
        entity.setObservedValue(observed);
        entity.setExpectedValue(expected);
        entity.setDeviationScore(score);
        entity.setSeverity(severity);
        entity.setDetail(toJson(detail));
        entity.setAlgorithmVersion(DataQualityEngine.ALGORITHM_VERSION);
        entity.setUpdateTime(LocalDateTime.now());
        try {
            if (insert) {
                findingMapper.insert(entity);
            } else {
                findingMapper.updateById(entity);
            }
        } catch (DuplicateKeyException e) {
            throw new BusinessException(409, "该窗口已存在同类发现项");
        }
        return entity;
    }

    /** 处置发现项（handled / ignored）。 */
    @Transactional
    public DataQualityFinding resolve(Long id, String status, String resolution) {
        if (id == null) {
            throw new BusinessException("必须指定发现项");
        }
        DataQualityFinding entity = findingMapper.selectById(id);
        if (entity == null || !support.canReadTenant(entity.getTenantId())) {
            throw new BusinessException(404, "发现项不存在");
        }
        support.requireSiteOwned(entity.getSiteId());
        entity = findingMapper.lockById(id, entity.getTenantId());
        if (entity == null) {
            throw new BusinessException(404, "发现项不存在");
        }
        String next = status == null ? "handled" : status;
        if (!"handled".equals(next) && !"ignored".equals(next)) {
            throw new BusinessException("处置状态必须是 handled 或 ignored");
        }
        entity.setStatus(next);
        entity.setResolution(resolution);
        entity.setUpdateTime(LocalDateTime.now());
        findingMapper.updateById(entity);
        return entity;
    }

    /** 查询未处置发现项。 */
    public List<DataQualityFinding> listOpen(Long siteId) {
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(siteId);
        return findingMapper.selectList(new LambdaQueryWrapper<DataQualityFinding>()
                .eq(DataQualityFinding::getTenantId, st.tenantId())
                .eq(DataQualityFinding::getSiteId, st.siteId())
                .eq(DataQualityFinding::getStatus, "open")
                .orderByDesc(DataQualityFinding::getId));
    }

    private String toJson(Map<String, Object> detail) {
        try {
            return objectMapper.writeValueAsString(detail);
        } catch (JsonProcessingException e) {
            throw new BusinessException(500, "发现项明细序列化失败");
        }
    }
}
