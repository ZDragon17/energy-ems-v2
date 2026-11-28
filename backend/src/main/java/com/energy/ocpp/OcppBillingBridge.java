package com.energy.ocpp;

import com.energy.billing.engine.BillingPeriodService;
import com.energy.evcs.service.ChargeSessionService;
import com.energy.ocpp.entity.OcppTransaction;
import com.energy.ocpp.mapper.OcppTransactionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;

/**
 * OCPP 事务 → charge_session 的唯一桥接出口（防双计费收敛点，§8.4）。
 *
 * <p>账期锁定只记告警不入账；行锁 + charge_session_id 双保险保证并发/重放只生成一条
 * charge_session。事务状态在桥接前已由 TransactionEventHandler 落为 Ended。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OcppBillingBridge {

    private final OcppTransactionMapper transactionMapper;
    private final BillingPeriodService billingPeriodService;
    private final ChargeSessionService chargeSessionService;

    /**
     * 设计文档签名的简化重载：结束时间取当前 UTC。
     *
     * <p>复审 R-07：本重载必须自带事务——否则外部调用经 {@code this.settle(5参)} 自调用绕过代理，
     * 5 参版的 {@code @Transactional} 不生效，insert + markBridged 失去原子性。加注解后
     * 4/5 参在同一事务内执行，外部无论走哪个重载都安全。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public void settle(OcppContext ctx, String transactionId, BigDecimal energyKwh, String stopReason) {
        settle(ctx, transactionId, energyKwh, stopReason, LocalDateTime.now(ZoneOffset.UTC));
    }

    /**
     * 事务 Ended 时入账（幂等）。
     *
     * @param ctx           握手恢复的会话上下文
     * @param transactionId OCPP transactionId
     * @param endKwh        结束累计读数（kWh，可空则取事务表）
     * @param stopReason    停止原因
     * @param endAt         结束时间（UTC）
     */
    @Transactional(rollbackFor = Exception.class)
    public void settle(OcppContext ctx, String transactionId, BigDecimal endKwh,
                       String stopReason, LocalDateTime endAt) {
        if (ctx == null || transactionId == null || transactionId.isBlank()) {
            log.warn("event=ocpp.billing.skip reason=missing-context-or-transaction");
            return;
        }
        Set<Long> siteIds = ctx.siteIds();
        Long siteId = siteIds == null || siteIds.isEmpty() ? null : siteIds.iterator().next();
        LocalDateTime endedAt = endAt == null ? LocalDateTime.now(ZoneOffset.UTC) : endAt;
        if (siteId == null) {
            // 无站点的桩不允许入账：宁可不计费，也不把钱记到错误站点
            log.warn("event=ocpp.billing.skip cp={} tx={} reason=no-site",
                    OcppLogSanitizer.cpId(ctx.chargePointId()), transactionId);
            return;
        }
        // 复审 M-02：先取与 lockMonth/transition 共用的站点行 FOR UPDATE 互斥域，再判账期锁，
        // 消除「检查未锁 → 封账方随后落锁」的 TOCTOU 窗口（isLocked 本身是无锁快照读）。
        billingPeriodService.lockSite(siteId);
        OcppTransaction tx = transactionMapper.selectForUpdate(ctx.chargePointId(), transactionId);
        if (tx == null) {
            log.warn("event=ocpp.billing.skip cp={} tx={} reason=transaction-missing",
                    OcppLogSanitizer.cpId(ctx.chargePointId()), transactionId);
            return;
        }
        if (tx.getChargeSessionId() != null) {
            log.info("event=ocpp.billing.idempotent cp={} tx={} session={}",
                    OcppLogSanitizer.cpId(ctx.chargePointId()), transactionId, tx.getChargeSessionId());
            return;
        }

        ZoneId billingZone = ZoneId.systemDefault();
        LocalDateTime settledEnd = toBillingTime(tx.getEndedAt() == null ? endedAt : tx.getEndedAt(), billingZone);
        if (billingPeriodService.isLocked(siteId, settledEnd.toLocalDate())) {
            log.warn("event=ocpp.billing.locked cp={} tx={} site={} date={}",
                    OcppLogSanitizer.cpId(ctx.chargePointId()), transactionId, siteId, settledEnd.toLocalDate());
            return;
        }
        LocalDateTime settledStart = tx.getStartedAt() == null ? settledEnd : toBillingTime(tx.getStartedAt(), billingZone);
        BigDecimal endReading = tx.getEndKwh() == null ? endKwh : tx.getEndKwh();
        // 复审 M-02：传事务表主键作为 charge_session.ocpp_transaction_id（V94 唯一部分索引 DB 兜底）
        Long sessionId = chargeSessionService.settleFromOcpp(ctx.tenantId(), siteId, ctx.deviceId(), ctx.sn(),
                settledStart, settledEnd, tx.getStartKwh(), endReading, stopReason, tx.getId());
        if (sessionId == null) {
            log.warn("event=ocpp.billing.skip cp={} tx={} reason=incomplete-meter-readings",
                    OcppLogSanitizer.cpId(ctx.chargePointId()), transactionId);
            return;
        }
        transactionMapper.markBridged(tx.getId(), sessionId);
        log.info("event=ocpp.billing.bridged cp={} tx={} session={}",
                OcppLogSanitizer.cpId(ctx.chargePointId()), transactionId, sessionId);
    }

    private LocalDateTime toBillingTime(LocalDateTime utc, ZoneId billingZone) {
        return utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(billingZone).toLocalDateTime();
    }
}
