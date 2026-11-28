package com.energy.ocpp;

import com.energy.common.context.TenantContext;
import com.energy.ocpp.config.OcppProperties;
import com.energy.ocpp.mapper.OcppTransactionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OCPP 计费漏单补偿（复审 B-01）：定时扫描 {@code status='Ended' AND charge_session_id IS NULL}
 * 的事务，按原上下文重放 {@link OcppBillingBridge#settle}（同一事务、账期锁、行锁、幂等 CAS）。
 *
 * <p>扫描阶段无 TenantContext（行级过滤器旁路=跨租户统一领取，与 WorkOrderOutboxRelay 同惯例）；
 * 处理阶段逐条恢复该事务行的租户/站点上下文，保证 selectForUpdate 精确按租户定位。</p>
 *
 * <p>有 LIMIT、单条失败不吞掉后续记录、可重复执行（结算本身幂等）；日志统一
 * {@code event=ocpp.billing.compensation.*} 前缀，绝不打印 {@code ak_} 密钥
 * （重放链路不接触握手密钥，cpId 也走脱敏展示）。</p>
 *
 * <p>billing_attempts 达到 {@code MAX_BILLING_ATTEMPTS} 的记录视为终态，需人工排查
 * 账期/站点数据，不再自动重试（避免账期锁定等被跳过的记录占满扫描配额、饿死后续事务）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OcppBillingCompensationJob {

    /** 单轮扫描上限：避免一轮占用过多连接/事务，剩余记录下一轮继续。 */
    private static final int SCAN_LIMIT = 100;

    /** 单条补偿最大尝试次数：账期锁定等终态记录达到后不再自动扫描，避免饿死后续事务。 */
    private static final int MAX_BILLING_ATTEMPTS = 5;

    private final OcppTransactionMapper transactionMapper;
    private final OcppBillingBridge billingBridge;
    private final OcppProperties properties;

    /** 自动调度入口：开关关闭时仅 @Scheduled 空转，补偿逻辑不被触发。 */
    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    public void scheduled() {
        if (!properties.isCompensationEnabled()) {
            return;
        }
        compensate();
    }

    /**
     * 纯补偿逻辑：public、无参、不判任何开关，供 QA 用
     * {@code @SpringBootTest(properties="energy.ocpp.compensation-enabled=false")} 关闭自动调度后手动调用触发。
     */
    public void compensate() {
        TenantContext.clear(); // 无上下文：跨租户扫描（拦截器 bypass）
        final List<Map<String, Object>> rows;
        try {
            rows = transactionMapper.selectPendingBilling(SCAN_LIMIT, MAX_BILLING_ATTEMPTS);
        } catch (RuntimeException e) {
            log.warn("event=ocpp.billing.compensation.scan.failed cause={}", e.getClass().getSimpleName());
            return;
        }
        if (rows == null || rows.isEmpty()) {
            return;
        }
        for (Map<String, Object> row : rows) {
            Long id = number(row.get("id"));
            Long tenantId = number(row.get("tenant_id"));
            try {
                compensateOne(row);
            } catch (RuntimeException e) {
                // 单条失败不吞掉后续记录
                log.warn("event=ocpp.billing.compensation.failed tx={} cause={}",
                        row.get("transaction_id"), e.getClass().getSimpleName());
            } finally {
                TenantContext.clear();
                // 每条处理后递增尝试次数（无论重放成功、被 bridge 跳过还是异常）：成功记录已由
                // markBridged 回填，下一轮被 charge_session_id IS NULL 过滤，+1 无害；被跳过记录
                // 递增到阈值后不再被扫描，避免账期锁定等终态记录占满配额、饿死后续事务。
                // 调度线程已 clear 上下文，increment 的 SQL 自带 tenant_id 精确条件；自身失败
                // try/catch + warn，不影响主流程或后续记录。
                try {
                    transactionMapper.incrementBillingAttempts(id, tenantId);
                } catch (RuntimeException e) {
                    log.warn("event=ocpp.billing.compensation.attempt.increment.failed id={} cause={}",
                            id, e.getClass().getSimpleName());
                }
            }
        }
        log.info("event=ocpp.billing.compensation.round rows={}", rows.size());
    }

    /** 逐条恢复原上下文重放；账期锁定/无站点/事务缺失只记告警不回填，成功才由 markBridged 回填。 */
    private void compensateOne(Map<String, Object> row) {
        Long tenantId = number(row.get("tenant_id"));
        Long siteId = number(row.get("site_id"));
        Long deviceId = number(row.get("device_id"));
        String cpId = str(row.get("charge_point_id"));
        String txId = str(row.get("transaction_id"));
        // sn 用于 charge_session.device_sn（NOT NULL）；绑定设备已删除时回落到桩编号
        String sn = row.get("device_sn") == null ? cpId : str(row.get("device_sn"));
        // 传 end_kwh（累计读数，对应原 handler 的 meterKwh）；settleFromOcpp 内部再算 end-start
        BigDecimal endKwh = decimal(row.get("end_kwh"));
        String stopReason = row.get("stop_reason") == null ? null : str(row.get("stop_reason"));
        LocalDateTime endedAt = time(row.get("ended_at"));
        Set<Long> siteIds = siteId == null ? Set.of() : Set.of(siteId);

        // 恢复该事务行的原租户上下文：selectForUpdate 由行级过滤器追加 tenant_id，
        // 精确定位本租户事务行；站点可见集合供 BillingPeriodService 站点行锁守卫。
        TenantContext.clear();
        TenantContext.setTenantId(tenantId);
        TenantContext.setUserId(null);
        TenantContext.setCrossTenant(false);
        TenantContext.setVisibleSiteIds(siteIds);
        OcppContext ctx = new OcppContext(cpId, deviceId, tenantId, siteIds, sn, null);

        billingBridge.settle(ctx, txId, endKwh, stopReason, endedAt);
        log.info("event=ocpp.billing.compensation.replayed cp={} tx={}",
                OcppLogSanitizer.cpId(cpId), txId);
    }

    private static Long number(Object o) {
        return o instanceof Number n ? n.longValue() : null;
    }

    private static BigDecimal decimal(Object o) {
        return o instanceof BigDecimal b ? b
                : o instanceof Number n ? BigDecimal.valueOf(n.doubleValue()) : null;
    }

    private static LocalDateTime time(Object o) {
        return o instanceof Timestamp t ? t.toLocalDateTime()
                : o instanceof LocalDateTime l ? l : null;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
