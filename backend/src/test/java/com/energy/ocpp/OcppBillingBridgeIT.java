package com.energy.ocpp;

import com.energy.billing.engine.BillingPeriodService;
import com.energy.common.context.TenantContext;
import com.energy.evcs.service.ChargeSessionService;
import com.energy.integration.AbstractIT;
import com.energy.ocpp.mapper.OcppTransactionMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OCPP 计费桥接集成测试（T04 验收点 4 / 设计 §8.4，防双计费核心）。
 *
 * <p>用 Zonky 进程内真实 PostgreSQL 验证：
 * ① 重复 Ended 帧 + 并发桥接只生成 1 条 charge_session，且
 *    ocpp_transaction.charge_session_id 一致回填；
 * ② locked 账期事务仍记 Ended 但不入账；
 * ③ ChargeSessionService.scan() 的 {@code AND d.protocol <> 'ocpp'} 对
 *    现有 modbus/mqtt 设备零影响（回归保护）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15",
        "energy.simulator.enabled=false",
        "energy.bus.enabled=false",
        "mqtt.enabled=false",
        "energy.billing.schedule-enabled=false",
        "energy.telemetry.flush-interval-ms=3600000",
        // 关闭 B-01 补偿 / M-01 purge 自动调度：本类会预置 Ended 事务，避免后台 Job 并发入账污染断言
        "energy.ocpp.compensation-enabled=false",
        "energy.ocpp.receipt-purge-enabled=false",
        "energy.tenant-module.cache-ttl-seconds=0"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class OcppBillingBridgeIT extends AbstractIT {

    private static final long TENANT = 1L;

    @Autowired private OcppBillingBridge bridge;
    @Autowired private ChargeSessionService chargeSessionService;
    @Autowired private BillingPeriodService periodService;
    @Autowired private TransactionTemplate txTemplate;
    @Autowired private OcppTransactionMapper transactionMapper;

    private Long siteId;
    private Long productId;
    private Long deviceId;
    private Long mqttDeviceId;
    private Long pricingId;
    private String sn;
    private String mqttSn;
    private String cpId;
    private String txId;
    private LocalDateTime endedAt;
    private OcppContext ctx;

    @BeforeEach
    void seed() {
        TenantContext.clear();
        TenantContext.setTenantId(TENANT);
        String suffix = UUID.randomUUID().toString().substring(0, 10);
        sn = "IT-OCPP-" + suffix;
        cpId = "CP-" + suffix;
        txId = "tx-" + suffix;

        siteId = jdbcTemplate.queryForObject(
                "INSERT INTO site(tenant_id,name,type) VALUES (?,?,'evcs') RETURNING id",
                Long.class, TENANT, sn);
        productId = jdbcTemplate.queryForObject(
                "INSERT INTO product_template(tenant_id,category,name) VALUES (?,'charger',?) RETURNING id",
                Long.class, TENANT, "charger-" + sn);
        deviceId = jdbcTemplate.queryForObject(
                "INSERT INTO device_instance(tenant_id,site_id,product_id,sn,name,protocol) "
                        + "VALUES (?,?,?,?,?,'ocpp') RETURNING id",
                Long.class, TENANT, siteId, productId, sn, sn);
        pricingId = jdbcTemplate.queryForObject("""
                INSERT INTO evcs_pricing(tenant_id, site_id, energy_price, service_price, effective_date, enabled)
                VALUES (?, ?, 1.0, 0.5, CURRENT_DATE - 1, 1) RETURNING id
                """, Long.class, TENANT, siteId);
        jdbcTemplate.update(
                "INSERT INTO ocpp_charge_point(tenant_id,site_id,device_id,charge_point_id) VALUES (?,?,?,?)",
                TENANT, siteId, deviceId, cpId);

        endedAt = LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1);
        LocalDateTime startedAt = endedAt.minusHours(1);
        jdbcTemplate.update("""
                INSERT INTO ocpp_transaction(tenant_id, site_id, device_id, charge_point_id, connector_id,
                    transaction_id, id_token, status, started_at, start_kwh, create_time, update_time)
                VALUES (?,?,?,?,1,?,'Rfid','Started',?,10,now(),now())
                """, TENANT, siteId, deviceId, cpId, txId, Timestamp.valueOf(startedAt));

        TenantContext.setVisibleSiteIds(Set.of(siteId));
        ctx = new OcppContext(cpId, deviceId, TENANT, Set.of(siteId), sn, null);
    }

    @AfterEach
    void clean() {
        try {
            jdbcTemplate.update("DELETE FROM billing_period WHERE site_id = ?", siteId);
            jdbcTemplate.update("DELETE FROM gl_entry WHERE site_id = ?", siteId);
            jdbcTemplate.update("DELETE FROM gl_accounting_period WHERE site_id = ?", siteId);
            jdbcTemplate.update("DELETE FROM charge_session WHERE device_id = ?", deviceId);
            if (mqttDeviceId != null) {
                jdbcTemplate.update("DELETE FROM charge_session WHERE device_id = ?", mqttDeviceId);
            }
            jdbcTemplate.update("DELETE FROM ocpp_transaction WHERE charge_point_id = ?", cpId);
            jdbcTemplate.update("DELETE FROM ocpp_message_receipt WHERE charge_point_id = ?", cpId);
            jdbcTemplate.update("DELETE FROM ocpp_charge_point WHERE charge_point_id = ?", cpId);
            if (mqttSn != null) {
                jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", mqttSn);
            }
            jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", sn);
            jdbcTemplate.update("DELETE FROM device_instance WHERE id = ?", deviceId);
            if (mqttDeviceId != null) {
                jdbcTemplate.update("DELETE FROM device_instance WHERE id = ?", mqttDeviceId);
            }
            jdbcTemplate.update("DELETE FROM evcs_pricing WHERE id = ?", pricingId);
            jdbcTemplate.update("DELETE FROM product_template WHERE id = ?", productId);
            jdbcTemplate.update("DELETE FROM site WHERE id = ?", siteId);
        } finally {
            TenantContext.clear();
        }
    }

    private int sessionCount() {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM charge_session WHERE device_id = ?", Integer.class, deviceId);
        return n == null ? 0 : n;
    }

    private int sessionCount(Long device) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM charge_session WHERE device_id = ?", Integer.class, device);
        return n == null ? 0 : n;
    }

    private Long bridgedSessionId() {
        return jdbcTemplate.queryForObject(
                "SELECT charge_session_id FROM ocpp_transaction WHERE charge_point_id = ? AND transaction_id = ?",
                Long.class, cpId, txId);
    }

    private static void assertDecimal(String expected, Object value) {
        assertInstanceOf(BigDecimal.class, value);
        assertEquals(0, new BigDecimal(expected).compareTo((BigDecimal) value),
                () -> "expected " + expected + ", got " + value);
    }

    // ---------------- 桥接基本语义 ----------------

    @Test
    @DisplayName("Ended 桥接：生成 1 条 finished 会话，按 evcs_pricing 计价并回填 charge_session_id")
    void settleCreatesOneSessionWithPricingAndMarksTransaction() {
        // Arrange: 事务 start_kwh=10，Ended 累计读数 15 → 本次会话 5 kWh（电费 5，服务费 2.5）
        // Act
        bridge.settle(ctx, txId, BigDecimal.valueOf(15), "EVSEThatStopped", endedAt);

        // Assert
        assertEquals(1, sessionCount());
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT status, energy_kwh, elec_fee, service_fee, total_fee, stop_reason "
                        + "FROM charge_session WHERE device_id = ?", deviceId);
        assertEquals("finished", row.get("status"));
        assertDecimal("5", row.get("energy_kwh"));
        assertDecimal("5", row.get("elec_fee"));
        assertDecimal("2.5", row.get("service_fee"));
        assertDecimal("7.5", row.get("total_fee"));
        assertEquals("EVSEThatStopped", row.get("stop_reason"));

        Long sessionId = jdbcTemplate.queryForObject(
                "SELECT id FROM charge_session WHERE device_id = ?", Long.class, deviceId);
        assertNotNull(sessionId);
        assertEquals(sessionId, bridgedSessionId(), "ocpp_transaction.charge_session_id 必须指向该会话");
        bridge.settle(ctx, txId, BigDecimal.valueOf(15), "EVSEThatStopped", endedAt);
        assertEquals(2, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM gl_entry WHERE site_id = ? AND source_type = 'ems_charge_session'
                  AND source_id = ? AND amount = 7.50
                """, Integer.class, siteId, sessionId.toString()));
        // 复审 M-02：charge_session.ocpp_transaction_id 必须回填 ocpp_transaction.id（数字主键），
        // 供 V94 唯一部分索引做防双计费 DB 兜底；撤销该回填（或错填协议层字符串 id）即断言失败。
        Long txPk = jdbcTemplate.queryForObject(
                "SELECT id FROM ocpp_transaction WHERE charge_point_id = ? AND transaction_id = ?",
                Long.class, cpId, txId);
        Long sessionOcppTxId = jdbcTemplate.queryForObject(
                "SELECT ocpp_transaction_id FROM charge_session WHERE device_id = ?", Long.class, deviceId);
        assertEquals(txPk, sessionOcppTxId,
                "charge_session.ocpp_transaction_id 必须等于 ocpp_transaction.id（V94 防双计费 DB 兜底）");
        assertEquals("Started", jdbcTemplate.queryForObject(
                "SELECT status FROM ocpp_transaction WHERE charge_point_id = ? AND transaction_id = ?",
                String.class, cpId, txId), "桥接本身不改事务状态（由 TransactionEventHandler 落 Ended）");
    }

    @Test
    @DisplayName("重复 Ended 帧：连续两次 settle 只生成 1 条 charge_session（charge_session_id 幂等）")
    void repeatedEndedFrameIsIdempotent() {
        bridge.settle(ctx, txId, BigDecimal.valueOf(15), "normal", endedAt);
        Long firstSessionId = bridgedSessionId();

        bridge.settle(ctx, txId, BigDecimal.valueOf(15), "normal", endedAt);

        assertEquals(1, sessionCount(), "重复帧绝不允许重复入账");
        assertEquals(firstSessionId, bridgedSessionId(), "幂等标志不得被覆盖");
    }

    @Test
    void missingOrRegressedCounterWaitsForCompleteMetering() {
        jdbcTemplate.update("UPDATE ocpp_transaction SET start_kwh = NULL WHERE transaction_id = ?", txId);
        bridge.settle(ctx, txId, BigDecimal.valueOf(15), "normal", endedAt);
        assertEquals(0, sessionCount(), "不能用累计表码代替本次充电量");
        assertNull(bridgedSessionId());

        jdbcTemplate.update("UPDATE ocpp_transaction SET start_kwh = 20 WHERE transaction_id = ?", txId);
        bridge.settle(ctx, txId, BigDecimal.valueOf(15), "normal", endedAt);
        assertEquals(0, sessionCount(), "表码倒退须先核对计量");
        assertNull(bridgedSessionId());
    }

    @Test
    void terminalTransactionPreservesFirstEndAcrossLateEvents() {
        BigDecimal firstEnd = BigDecimal.valueOf(15);
        assertEquals(1, transactionMapper.updateEnded(cpId, txId, endedAt, firstEnd, BigDecimal.valueOf(5), "normal"));
        transactionMapper.upsertStarted(TENANT, siteId, deviceId, cpId, 1, txId, null,
                endedAt.minusHours(2), BigDecimal.ONE);
        assertEquals(0, transactionMapper.updateUpdated(cpId, txId, BigDecimal.valueOf(99), BigDecimal.valueOf(89)));
        transactionMapper.updateEnded(cpId, txId, endedAt.plusHours(1), BigDecimal.valueOf(30), BigDecimal.valueOf(20), "other");
        bridge.settle(ctx, txId, null, "normal", endedAt);

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT status,end_kwh FROM ocpp_transaction WHERE charge_point_id = ? AND transaction_id = ?", cpId, txId);
        assertEquals("Ended", row.get("status"));
        assertDecimal("15", row.get("end_kwh"));
        assertDecimal("5", jdbcTemplate.queryForObject(
                "SELECT energy_kwh FROM charge_session WHERE device_id = ?", BigDecimal.class, deviceId));
    }

    @Test
    void monthBoundaryUsesBillingTimezoneForLockedPeriodsAndPricing() {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            LocalDate boundary = LocalDate.of(2026, 6, 1);
            LocalDateTime endUtc = boundary.minusDays(1).atTime(16, 15);
            jdbcTemplate.update("UPDATE ocpp_transaction SET started_at = ? WHERE transaction_id = ?",
                    Timestamp.valueOf(endUtc.minusHours(1)), txId);
            jdbcTemplate.update("UPDATE evcs_pricing SET effective_date = ? WHERE id = ?", Date.valueOf(boundary), pricingId);
            txTemplate.executeWithoutResult(status -> periodService.lockMonth(siteId, YearMonth.from(boundary.minusDays(1))));

            bridge.settle(ctx, txId, BigDecimal.valueOf(15), "normal", endUtc);

            assertDecimal("7.5", jdbcTemplate.queryForObject(
                    "SELECT total_fee FROM charge_session WHERE device_id = ?", BigDecimal.class, deviceId));
            assertEquals(boundary.atTime(0, 15), jdbcTemplate.queryForObject(
                    "SELECT end_time FROM charge_session WHERE device_id = ?", LocalDateTime.class, deviceId));
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    @DisplayName("并发桥接（两个独立事务）：只生成 1 条 charge_session —— 防双计费核心断言")
    void concurrentSettleCreatesExactlyOneSession() throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Callable<Void> task = () -> {
            TenantContext.clear();
            TenantContext.setTenantId(TENANT);
            TenantContext.setVisibleSiteIds(Set.of(siteId));
            try {
                barrier.await(30, TimeUnit.SECONDS);
                bridge.settle(ctx, txId, BigDecimal.valueOf(15), "normal", endedAt);
            } finally {
                TenantContext.clear();
            }
            return null;
        };
        List<Future<?>> futures = new ArrayList<>();
        try {
            futures.add(pool.submit(task));
            futures.add(pool.submit(task));
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
            TenantContext.clear();
            TenantContext.setTenantId(TENANT);
            TenantContext.setVisibleSiteIds(Set.of(siteId));
        }

        assertEquals(1, sessionCount(), "并发桥接必须只入账一次（行锁 + charge_session_id 双保险）");
        Long sessionId = jdbcTemplate.queryForObject(
                "SELECT id FROM charge_session WHERE device_id = ?", Long.class, deviceId);
        assertEquals(sessionId, bridgedSessionId(), "回填的会话号与实际唯一会话一致");
    }

    // ---------------- 账期锁 ----------------

    @Test
    @DisplayName("locked 账期：事务仍记 Ended，但不生成 charge_session、不回填幂等标志")
    void lockedPeriodSkipsBillingButKeepsEndedStatus() {
        LocalDate endedDate = endedAt.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.systemDefault()).toLocalDate();
        jdbcTemplate.update("UPDATE ocpp_transaction SET status = 'Ended', ended_at = ? "
                        + "WHERE charge_point_id = ? AND transaction_id = ?",
                Timestamp.valueOf(endedAt), cpId, txId);
        jdbcTemplate.update("""
                INSERT INTO billing_period(tenant_id, site_id, period_type, period_start, period_end, status)
                VALUES (?,?,'settlement_month',?,?,'locked')
                """, TENANT, siteId, Date.valueOf(endedDate.minusDays(1)), Date.valueOf(endedDate.plusDays(1)));
        assertTrue(periodService.isLocked(siteId, endedDate));

        bridge.settle(ctx, txId, BigDecimal.valueOf(15), "normal", endedAt);

        assertEquals(0, sessionCount(), "账期锁定不得补算入账");
        assertNull(bridgedSessionId());
        assertEquals("Ended", jdbcTemplate.queryForObject(
                "SELECT status FROM ocpp_transaction WHERE charge_point_id = ? AND transaction_id = ?",
                String.class, cpId, txId), "locked 只拒绝入账，不改变事务终态");
    }

    @Test
    @DisplayName("封账与 Ended 并发反证：站点行 FOR UPDATE 串行化，绝不把金额写进已锁定账期")
    void concurrentLockAndSettleNeverWriteIntoLockedPeriod() throws Exception {
        LocalDate endedDate = endedAt.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.systemDefault()).toLocalDate();
        jdbcTemplate.update("UPDATE ocpp_transaction SET status = 'Ended', ended_at = ? "
                        + "WHERE charge_point_id = ? AND transaction_id = ?",
                Timestamp.valueOf(endedAt), cpId, txId);

        CountDownLatch lockApplied = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        // daemon 线程：断言失败等异常路径下也不会悬挂 JVM（finally 中仍会主动放行/回收）
        ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        });

        // T1：手动控制的事务里执行真实封账。lockMonth 的 create/transition→lockSite 取到的
        // 站点行 FOR UPDATE 锁会一直持有到本事务提交（故意不提交），把封账停在「已落锁、
        // 未提交」窗口，制造与 Ended 入账的确定性并发（真并发、真 DB 行锁，非 mock）。
        Callable<Void> lockTask = () -> {
            TenantContext.clear();
            TenantContext.setTenantId(TENANT);
            TenantContext.setVisibleSiteIds(Set.of(siteId));
            txTemplate.executeWithoutResult(status -> {
                periodService.lockMonth(siteId, YearMonth.from(endedDate));
                lockApplied.countDown();
                try {
                    if (!releaseLock.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("等待 releaseLock 超时");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("封账事务等待被中断", e);
                }
            });
            return null;
        };
        Future<?> lockFuture = pool.submit(lockTask);

        assertTrue(lockApplied.await(30, TimeUnit.SECONDS), "封账应已进入并持有站点行锁");

        // T2：真实 Ended 入账。修复生效时，settle 首步 isLockedForBilling→lockSite
        // 会阻塞在 T1 持有的同一把站点行 FOR UPDATE 锁上，无法执行 insert。
        Callable<Void> settleTask = () -> {
            TenantContext.clear();
            TenantContext.setTenantId(TENANT);
            TenantContext.setVisibleSiteIds(Set.of(siteId));
            bridge.settle(ctx, txId, BigDecimal.valueOf(15), "normal", endedAt);
            return null;
        };
        Future<?> settleFuture = pool.submit(settleTask);

        // 给 T2 明确运行窗口：修复下它被行锁阻塞，既不完成、也不写入任何 charge_session；
        // 若撤销「isLockedForBilling 取站点行 FOR UPDATE」修复，T2 会快照读到「未锁」并立刻入账。
        boolean wroteSession = false;
        boolean settleDone;
        try {
            for (int i = 0; i < 40 && !wroteSession; i++) {
                wroteSession = sessionCount() > 0;
                if (!wroteSession) {
                    Thread.sleep(50);
                }
            }
            // 必须在「放行封账事务」之前采样：此刻 T1 仍持站点行锁，修复下 T2 必被阻塞
            settleDone = settleFuture.isDone();
        } finally {
            // 无论断言成功/失败都放行 T1 并回收线程，杜绝悬挂事务/线程
            releaseLock.countDown();
            try {
                lockFuture.get(30, TimeUnit.SECONDS);
                settleFuture.get(30, TimeUnit.SECONDS);
            } finally {
                pool.shutdownNow();
                TenantContext.clear();
                TenantContext.setTenantId(TENANT);
                TenantContext.setVisibleSiteIds(Set.of(siteId));
            }
        }

        assertFalse(wroteSession,
                "封账持锁期间 Ended 入账绝不能写入 charge_session（撤销站点行锁修复即失败）");
        assertFalse(settleDone,
                "isLockedForBilling 必须被封账的站点行锁阻塞；撤销修复后 settle 会提前完成并入账");
        assertTrue(periodService.isLocked(siteId, endedDate), "封账最终应提交为 locked 账期");
        assertEquals(0, sessionCount(), "已锁定账期绝不能被写入金额（不会把金额写进已锁定账期）");
        assertNull(bridgedSessionId(), "账期锁定不得回填 charge_session_id 幂等标志");
    }

    // ---------------- scan() 回归：OCPP 排除、非 OCPP 零影响 ----------------

    @Test
    @DisplayName("scan() 回归：跳过 ocpp 设备（防双计费），mqtt 设备行为零变化")
    void scanSkipsOcppDeviceButStillHandlesMqttDevice() {
        mqttSn = "IT-MQTT-" + UUID.randomUUID().toString().substring(0, 10);
        mqttDeviceId = jdbcTemplate.queryForObject(
                "INSERT INTO device_instance(tenant_id,site_id,product_id,sn,name,protocol) "
                        + "VALUES (?,?,?,?,?,'mqtt') RETURNING id",
                Long.class, TENANT, siteId, productId, mqttSn, mqttSn);
        LocalDateTime frameTime = LocalDateTime.now().minusSeconds(30);
        report(sn, frameTime);
        report(mqttSn, frameTime);

        chargeSessionService.scan();

        assertEquals(0, sessionCount(deviceId), "OCPP 桩由 ocpp_transaction 权威结算，scan 不得遥测推断开会话");
        assertEquals(1, sessionCount(mqttDeviceId), "mqtt 设备必须仍由 scan 开会话（协议排除零影响）");
        assertFalse(jdbcTemplate.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM charge_session WHERE device_id = ? AND status = 'charging')",
                Boolean.class, deviceId));
    }

    private void report(String deviceSn, LocalDateTime time) {
        jdbcTemplate.update(
                "INSERT INTO device_telemetry(time,device_sn,metric,value) VALUES (?,?,?,?)",
                Timestamp.valueOf(time), deviceSn, "chargingPower", 7.0);
        jdbcTemplate.update(
                "INSERT INTO device_telemetry(time,device_sn,metric,value) VALUES (?,?,?,?)",
                Timestamp.valueOf(time), deviceSn, "chargeKwh", 0.5);
    }
}
