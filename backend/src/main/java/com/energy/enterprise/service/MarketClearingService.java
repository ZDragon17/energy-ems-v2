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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 市场清算服务：调用清算引擎并落库清算结果。
 *
 * <p>同（站点、周期、市场、品种）只保留一条当前清算结果，重复清算时
 * 先行加锁并把被覆盖的旧口径完整快照写入领域事件，再覆写当前结果。</p>
 */
@Service
@RequiredArgsConstructor
public class MarketClearingService {

    private static final AtomicLong SUPERSEDED_SEQ = new AtomicLong(0);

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
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(request.getSiteId());
        Long siteId = st.siteId();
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

        MarketClearingResult entity = resultMapper.lockByIdentity(
                st.tenantId(), siteId, request.getPeriod(), market, product);
        boolean insert = entity == null;
        if (insert) {
            entity = new MarketClearingResult();
            entity.setTenantId(st.tenantId());
            entity.setSiteId(siteId);
            entity.setPeriod(request.getPeriod());
            entity.setMarket(market);
            entity.setProduct(product);
            entity.setCreateTime(LocalDateTime.now());
        } else {
            // 必须在覆写 entity 字段之前留痕被覆盖的旧快照，否则审计事件记录的是新值而非历史值
            recordSuperseded(entity);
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

    /** 把被覆盖的旧清算口径登记为领域事件（按站点所属租户归属，支持多次覆盖逐次留痕）。 */
    private void recordSuperseded(MarketClearingResult superseded) {
        DomainEvent event = new DomainEvent();
        event.setTenantId(superseded.getTenantId());
        event.setSiteId(superseded.getSiteId());
        event.setDomain("market");
        event.setEventType("market_clearing");
        event.setEventKey("market-clearing-" + superseded.getSiteId() + "-"
                + superseded.getPeriod() + "-" + superseded.getMarket() + "-"
                + superseded.getProduct() + "-" + superseded.getId() + "-"
                + System.nanoTime() + "-" + SUPERSEDED_SEQ.incrementAndGet());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("measuredKwh", superseded.getMeasuredKwh());
        payload.put("baselineKwh", superseded.getBaselineKwh());
        payload.put("deviationKwh", superseded.getDeviationKwh());
        payload.put("assessmentKwh", superseded.getAssessmentKwh());
        payload.put("penaltyAmount", superseded.getPenaltyAmount());
        payload.put("capacityPayment", superseded.getCapacityPayment());
        payload.put("algorithmVersion", superseded.getAlgorithmVersion());
        payload.put("inputSnapshot", superseded.getInputSnapshot());
        event.setPayload(toJson(payload));
        event.setOutcome("superseded");
        event.setCreateTime(LocalDateTime.now());
        eventMapper.insertIgnore(event);
    }

    /** 查询清算结果列表。 */
    public List<MarketClearingResult> list(Long siteId, String period) {
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(siteId);
        LambdaQueryWrapper<MarketClearingResult> query = new LambdaQueryWrapper<MarketClearingResult>()
                .eq(MarketClearingResult::getTenantId, st.tenantId())
                .eq(MarketClearingResult::getSiteId, st.siteId())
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
