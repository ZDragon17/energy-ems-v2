package com.energy.ocpp.handler;

import com.energy.common.exception.BusinessException;
import com.energy.ocpp.OcppBillingBridge;
import com.energy.ocpp.OcppContext;
import com.energy.ocpp.OcppLogSanitizer;
import com.energy.ocpp.OcppMeteringMapper;
import com.energy.ocpp.OcppRequestHandler;
import com.energy.ocpp.mapper.OcppTransactionMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.concurrent.ConcurrentHashMap;

/**
 * TransactionEvent（✅ 完整）：Started 建行 / Updated 推进读数 / Ended 落终态。
 *
 * <p>seqNo 倒退只记告警不回滚；V92 仅新增 charge_session_id 列，
 * 持久化 seqNo 属后续扩展，本阶段用实例内单调表做即时守卫。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TransactionEventHandler implements OcppRequestHandler {

    private static final String DEFAULT_MEASURAND = "Energy.Active.Import.Register";

    private final OcppTransactionMapper transactionMapper;
    private final OcppMeteringMapper meteringMapper;
    private final OcppBillingBridge billingBridge;
    private final ObjectMapper objectMapper;

    /** key = tenant|cp|transactionId，value = 已见最大 seqNo。 */
    private final ConcurrentHashMap<String, Integer> lastSeqNo = new ConcurrentHashMap<>();

    @Override
    public String action() {
        return "TransactionEvent";
    }

    @Override
    public JsonNode handle(OcppContext ctx, JsonNode payload) {
        String eventType = OcppRequestHandler.text(payload, "eventType");
        JsonNode transactionInfo = payload.path("transactionInfo");
        String transactionId = OcppRequestHandler.text(transactionInfo, "transactionId");
        if (transactionId == null || transactionId.isBlank()) {
            throw new BusinessException(400, "transactionInfo.transactionId 缺失");
        }
        int connectorId = OcppRequestHandler.intValue(payload.path("evse"), "connectorId", 1);
        int seqNo = OcppRequestHandler.intValue(payload, "seqNo", 0);
        guardSeqNo(ctx, transactionId, seqNo);

        LocalDateTime eventTime = OcppRequestHandler.time(payload, "timestamp");
        String idToken = OcppRequestHandler.text(payload.path("idToken"), "idToken");
        BigDecimal meterKwh = energyKwh(payload.path("meterValue"));
        Long siteId = ctx.siteIds() == null || ctx.siteIds().isEmpty()
                ? null : ctx.siteIds().iterator().next();

        switch (eventType) {
            case "Started" -> transactionMapper.upsertStarted(ctx.tenantId(), siteId, ctx.deviceId(),
                    ctx.chargePointId(), connectorId, transactionId, idToken, eventTime, meterKwh);
            case "Updated" -> {
                BigDecimal delta = deltaKwh(ctx.chargePointId(), transactionId, meterKwh);
                transactionMapper.updateUpdated(ctx.chargePointId(), transactionId, meterKwh, delta);
            }
            case "Ended" -> {
                BigDecimal delta = deltaKwh(ctx.chargePointId(), transactionId, meterKwh);
                transactionMapper.updateEnded(ctx.chargePointId(), transactionId, eventTime,
                        meterKwh, delta, OcppRequestHandler.text(transactionInfo, "stoppedReason"));

                // 唯一计费出口：账期锁与 charge_session_id 幂等在 bridge 内收敛。
                // 入账失败不阻断 OCPP 应答——事务已记 Ended，重放由 receipt/幂等标志兜底。
                try {
                    billingBridge.settle(ctx, transactionId, meterKwh,
                            OcppRequestHandler.text(transactionInfo, "stoppedReason"), eventTime);
                } catch (RuntimeException e) {
                    log.error("event=ocpp.billing.failed cp={} tx={} cause={}",
                            OcppLogSanitizer.cpId(ctx.chargePointId()), transactionId,
                            e.getClass().getSimpleName(), e);
                }
            }
            default -> throw new BusinessException(400, "不支持的 eventType: " + eventType);
        }

        log.info("event=ocpp.transaction cp={} tx={} event={} seq={} kwh={}",
                OcppLogSanitizer.cpId(ctx.chargePointId()),
                OcppLogSanitizer.excerpt(transactionId, 36), eventType, seqNo, meterKwh);

        ObjectNode info = objectMapper.createObjectNode();
        info.put("status", "Accepted");
        ObjectNode response = objectMapper.createObjectNode();
        response.set("idTokenInfo", info);
        return response;
    }

    /** seqNo 倒退记告警、不回滚数据。 */
    private void guardSeqNo(OcppContext ctx, String transactionId, int seqNo) {
        String key = ctx.tenantId() + "|" + ctx.chargePointId() + "|" + transactionId;
        Integer previous = lastSeqNo.put(key, seqNo);
        if (previous != null && seqNo < previous) {
            log.warn("event=ocpp.transaction.seq.regression cp={} tx={} prev={} now={}",
                    OcppLogSanitizer.cpId(ctx.chargePointId()),
                    OcppLogSanitizer.excerpt(transactionId, 36), previous, seqNo);
        }
    }

    /** 本次会话电量 = 结束累计读数 - 起始累计读数；缺起始读数时回落到累计读数本身。 */
    private BigDecimal deltaKwh(String chargePointId, String transactionId, BigDecimal endKwh) {
        if (endKwh == null) {
            return null;
        }
        BigDecimal startKwh = transactionMapper.selectStartKwh(chargePointId, transactionId);
        return startKwh == null ? endKwh : endKwh.subtract(startKwh);
    }

    /** 从 meterValue 中提取 Energy.Active.Import.Register 累计读数（kWh）。 */
    private BigDecimal energyKwh(JsonNode meterValueArray) {
        if (meterValueArray == null || !meterValueArray.isArray()) {
            return null;
        }
        BigDecimal latest = null;
        for (JsonNode meterValue : meterValueArray) {
            JsonNode samples = meterValue.path("sampledValue");
            if (!samples.isArray()) {
                continue;
            }
            for (JsonNode sampled : samples) {
                String measurand = OcppRequestHandler.text(sampled, "measurand");
                if (measurand == null || measurand.isBlank()) {
                    measurand = DEFAULT_MEASURAND;
                }
                if (!DEFAULT_MEASURAND.equals(measurand)) {
                    continue;
                }
                BigDecimal value = OcppRequestHandler.decimalValue(sampled, "value");
                if (value == null) {
                    continue;
                }
                String unit = OcppRequestHandler.text(sampled.path("unitOfMeasure"), "unit");
                if (unit == null || unit.isBlank()) {
                    unit = "Wh";
                }
                int multiplier = OcppRequestHandler.intValue(sampled.path("unitOfMeasure"), "multiplier", 0);
                BigDecimal kwh = meteringMapper.normalize(value, unit, multiplier);
                if (kwh != null) {
                    latest = kwh;
                }
            }
        }
        return latest;
    }
}
