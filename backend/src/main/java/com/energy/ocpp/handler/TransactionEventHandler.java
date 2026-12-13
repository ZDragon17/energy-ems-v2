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
                int updated = transactionMapper.updateEnded(ctx.chargePointId(), transactionId, eventTime,
                        meterKwh, delta, OcppRequestHandler.text(transactionInfo, "stoppedReason"));
                if (updated == 0) {
                    throw new BusinessException(409, "OCPP 交易尚无 Started 记录，请重试结束事件");
                }

                // 唯一计费出口：账期锁与 charge_session_id 幂等在 bridge 内收敛。
                // 复审 B-01：计费失败绝不能吞掉后仍回 Accepted——异常向上传播，端点据此回
                // CALLERROR、清幂等占位，桩可用同一 messageId 重放；事务已落 Ended 且
                // charge_session_id 仍为 NULL，由 OcppBillingCompensationJob 定时扫描补偿重放。
                try {
                    billingBridge.settle(ctx, transactionId, null,
                            OcppRequestHandler.text(transactionInfo, "stoppedReason"), eventTime);
                } catch (RuntimeException e) {
                    log.error("event=ocpp.billing.failed cp={} tx={} cause={}",
                            OcppLogSanitizer.cpId(ctx.chargePointId()), transactionId,
                            e.getClass().getSimpleName(), e);
                    throw e;
                }
                // 事务结束即清理 seqNo 守卫，避免实例内 Map 无界增长
                lastSeqNo.remove(seqKey(ctx, transactionId));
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

    /** seqNo 倒退记告警、只维护已见最大值，不回滚数据。 */
    private void guardSeqNo(OcppContext ctx, String transactionId, int seqNo) {
        String key = seqKey(ctx, transactionId);
        Integer previous = lastSeqNo.get(key);
        if (previous != null && seqNo < previous) {
            log.warn("event=ocpp.transaction.seq.regression cp={} tx={} prev={} now={}",
                    OcppLogSanitizer.cpId(ctx.chargePointId()),
                    OcppLogSanitizer.excerpt(transactionId, 36), previous, seqNo);
        }
        // put 会把已见最大值拉低，导致后续倒退不再告警；merge(Math::max) 只升不降
        lastSeqNo.merge(key, seqNo, Math::max);
    }

    private String seqKey(OcppContext ctx, String transactionId) {
        return ctx.tenantId() + "|" + ctx.chargePointId() + "|" + transactionId;
    }

    /** 只有两端完整且累计表码未倒退时才有可用的差值。 */
    private BigDecimal deltaKwh(String chargePointId, String transactionId, BigDecimal endKwh) {
        if (endKwh == null) {
            return null;
        }
        BigDecimal startKwh = transactionMapper.selectStartKwh(chargePointId, transactionId);
        return startKwh == null || startKwh.signum() < 0 || endKwh.compareTo(startKwh) < 0
                ? null : endKwh.subtract(startKwh);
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
