package com.energy.enterprise.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.enterprise.dto.DomainCapabilityRequests;
import com.energy.enterprise.engine.MarketClearingEngine;
import com.energy.enterprise.entity.DomainEvent;
import com.energy.enterprise.entity.MarketClearingResult;
import com.energy.enterprise.mapper.DomainEventMapper;
import com.energy.enterprise.mapper.MarketClearingResultMapper;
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
 * 市场清算服务：调用清算引擎并落库清算结果。
 *
 * <p>同（站点、周期、市场、品种）只保留一条清算结果，重复清算覆盖同一行，
 * 不产生重复结算记录；历史口径由 algorithm_version 与 input_snapshot 留痕。</p>
 */
@Service
@RequiredArgsConstructor
public class MarketClearingService {

    private final MarketClearingResultMapper resultMapper;
    private final DomainEventMapper eventMapper;
    private final DomainCapabilitySupport support;
    private final ObjectMapper objectMapper;

    /** 执行清算并落库。 */
    @Transactional
    public MarketClearingResult clear(DomainCapabilityRequests.MarketClearing request) {
        if (request == null || request.getPeriod() == null || request.getPeriod().isBlank()) {
            throw new BusinessException("清算周期不能为空");
        }
        Long siteId = support.requireSiteOwned(request.getSiteId());
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(siteId);
        String market = request.getMarket() == null ? "ISO" : request.getMarket();
        String product = request.getProduct() == null ? "energy" : request.getProduct();

        MarketClearingEngine.ClearingInput input = new MarketClearingEngine.ClearingInput(
                request.getBaselineMethod() == null
                        ? MarketClearingEngine.BASELINE_SIMPLE_AVERAGE : request.getBaselineMethod(),
                request.getBaselineSamples(), request.getHighX(),
                request.getScheduledKwh(), request.getMeasuredKwh(),
                request.getDeadbandKwh(), request.getPenaltyCoefficient(),
                request.getCapacityObligationKw(), request.getCapacityPricePerKw());
        MarketClearingEngine.ClearingResult result = MarketClearingEngine.clear(input);

        MarketClearingResult entity = resultMapper.selectOne(new LambdaQueryWrapper<MarketClearingResult>()
                .eq(MarketClearingResult::getSiteId, siteId)
                .eq(MarketClearingResult::getPeriod, request.getPeriod())
                .eq(MarketClearingResult::getMarket, market)
                .eq(MarketClearingResult::getProduct, product));
        boolean insert = entity == null;
        if (insert) {
            entity = new MarketClearingResult();
            entity.setTenantId(st.tenantId());
            entity.setSiteId(siteId);
            entity.setPeriod(request.getPeriod());
            entity.setMarket(market);
            entity.setProduct(product);
            entity.setCreateTime(LocalDateTime.now());
        }
        entity.setBaselineMethod(input.baselineMethod());
        entity.setBaselineKwh(result.baselineKwh());
        entity.setScheduledKwh(zero(request.getScheduledKwh()));
        entity.setMeasuredKwh(zero(request.getMeasuredKwh()));
        entity.setDeviationKwh(result.deviationKwh());
        entity.setDeviationRate(result.deviationRate());
        entity.setDeadbandKwh(zero(request.getDeadbandKwh()));
        entity.setAssessmentKwh(result.assessmentKwh());
        entity.setPenaltyAmount(result.penaltyAmount());
        entity.setPenaltyCoefficient(zero(request.getPenaltyCoefficient()));
        entity.setCapacityObligationKw(zero(request.getCapacityObligationKw()));
        entity.setCapacityPricePerKw(zero(request.getCapacityPricePerKw()));
        entity.setCapacityPayment(result.capacityPayment());
        entity.setCurrency(request.getCurrency() == null ? "CNY" : request.getCurrency());
        entity.setAlgorithmVersion(result.algorithmVersion());
        entity.setInputSnapshot(snapshot(input));
        entity.setStatus("cleared");
        entity.setUpdateTime(LocalDateTime.now());
        if (!insert) {
            // 覆盖写会销毁上一版快照：先把被覆盖的旧口径留痕到领域事件，
            // 否则"历史口径由 input_snapshot 留痕"的说法不成立。
            recordSuperseded(entity);
        }
        try {
            if (insert) {
                resultMapper.insert(entity);
            } else {
                resultMapper.updateById(entity);
            }
        } catch (DuplicateKeyException e) {
            throw new BusinessException(409, "该周期该品种的清算结果已存在");
        }
        return entity;
    }

    /** 把被覆盖的清算口径登记为领域事件（event_key 唯一，重复清算不重复留痕）。 */
    private void recordSuperseded(MarketClearingResult superseded) {
        DomainEvent event = new DomainEvent();
        event.setTenantId(support.currentTenantId());
        event.setSiteId(superseded.getSiteId());
        event.setDomain("market");
        event.setEventType("market_clearing");
        event.setEventKey("market-clearing-" + superseded.getSiteId() + "-"
                + superseded.getPeriod() + "-" + superseded.getMarket() + "-"
                + superseded.getProduct() + "-" + superseded.getId());
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("baselineKwh", superseded.getBaselineKwh());
        payload.put("deviationKwh", superseded.getDeviationKwh());
        payload.put("assessmentKwh", superseded.getAssessmentKwh());
        payload.put("penaltyAmount", superseded.getPenaltyAmount());
        payload.put("algorithmVersion", superseded.getAlgorithmVersion());
        payload.put("inputSnapshot", superseded.getInputSnapshot());
        event.setPayload(toJson(payload));
        event.setOutcome("superseded");
        event.setCreateTime(LocalDateTime.now());
        try {
            eventMapper.insert(event);
        } catch (DuplicateKeyException ignored) {
            // 同一清算行的历史快照只留一份
        }
    }

    /** 查询清算结果列表。 */
    public List<MarketClearingResult> list(Long siteId, String period) {
        support.requireSiteOwned(siteId);
        LambdaQueryWrapper<MarketClearingResult> query = new LambdaQueryWrapper<MarketClearingResult>()
                .eq(MarketClearingResult::getSiteId, siteId)
                .eq(MarketClearingResult::getPeriod, period)
                .orderByDesc(MarketClearingResult::getId);
        return resultMapper.selectList(query);
    }

    private String snapshot(MarketClearingEngine.ClearingInput input) {
        Map<String, Object> data = Map.of(
                "baselineMethod", input.baselineMethod(),
                "sampleCount", input.baselineSamples() == null ? 0 : input.baselineSamples().size(),
                "highX", input.highX() == null ? 0 : input.highX(),
                "scheduledKwh", zero(input.scheduledKwh()),
                "measuredKwh", zero(input.measuredKwh()),
                "deadbandKwh", zero(input.deadbandKwh()),
                "penaltyCoefficient", zero(input.penaltyCoefficient()));
        try {
            return objectMapper.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            throw new BusinessException(500, "清算快照序列化失败");
        }
    }

    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new BusinessException(500, "清算快照序列化失败");
        }
    }

    private static BigDecimal zero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
