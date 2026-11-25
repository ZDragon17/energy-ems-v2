package com.energy.ocpp;

import com.energy.billing.engine.BillingPeriodService;
import com.energy.common.context.TenantContext;
import com.energy.evcs.service.ChargeSessionService;
import com.energy.integration.AbstractIT;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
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
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false",
        "energy.telemetry.flush-interval-ms=3600000"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class OcppBillingBridgeIT extends AbstractIT {

    private static final long TENANT = 1L;

    @Autowired private OcppBillingBridge bridge;
    @Autowired private ChargeSessionService chargeSessionService;
    @Autowired private BillingPeriodService periodService;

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
        LocalDate endedDate = endedAt.toLocalDate();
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
