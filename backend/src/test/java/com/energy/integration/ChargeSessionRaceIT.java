package com.energy.integration;

import com.energy.evcs.mapper.ChargeSessionMapper;
import com.energy.evcs.service.ChargeSessionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V75 充电会话并发语义（HORIZONTAL-SCALE-PLAN §8）：
 * 屏障确定性交错验证「开单恰一条 / 结算证据复验 / 跟踪列单调」。
 * 双线程各自持独立事务（TransactionTemplate 直用，模拟双实例扫描器）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false",
        "energy.telemetry.flush-interval-ms=3600000"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ChargeSessionRaceIT extends AbstractIT {

    @Autowired private ChargeSessionService sessions;
    @Autowired private ChargeSessionMapper sessionMapper;

    private static final long TENANT = 1L;

    private Long siteId;
    private Long productId;
    private Long deviceId;
    private Long pricingId;
    private String sn;

    @BeforeEach
    void seed() {
        sn = "IT-RACE-" + UUID.randomUUID().toString().substring(0, 12);
        siteId = jdbcTemplate.queryForObject(
                "INSERT INTO site(tenant_id,name,type) VALUES (?,?,'evcs') RETURNING id",
                Long.class, TENANT, sn);
        productId = jdbcTemplate.queryForObject(
                "INSERT INTO product_template(tenant_id,category,name) VALUES (?,'charger',?) RETURNING id",
                Long.class, TENANT, "race-charger-" + sn);
        deviceId = jdbcTemplate.queryForObject(
                "INSERT INTO device_instance(tenant_id,site_id,product_id,sn,name,protocol) "
                        + "VALUES (?,?,?,?,?,'mqtt') RETURNING id",
                Long.class, TENANT, siteId, productId, sn, sn);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM gl_entry WHERE site_id = ?", siteId);
        jdbcTemplate.update("DELETE FROM gl_accounting_period WHERE site_id = ?", siteId);
        jdbcTemplate.update("DELETE FROM charge_session WHERE device_id = ?", deviceId);
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", sn);
        jdbcTemplate.update("DELETE FROM device_instance WHERE id = ?", deviceId);
        jdbcTemplate.update("DELETE FROM product_template WHERE id = ?", productId);
        if (pricingId != null) {
            jdbcTemplate.update("DELETE FROM evcs_pricing WHERE id = ?", pricingId);
        }
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", siteId);
    }

    private void report(String metric, double value, LocalDateTime at) {
        jdbcTemplate.update("INSERT INTO device_telemetry(time,device_sn,metric,value) VALUES (?,?,?,?)",
                Timestamp.valueOf(at), sn, metric, value);
    }

    private int chargingCount() {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM charge_session WHERE device_id = ? AND status = 'charging'",
                Integer.class, deviceId);
    }

    /** 场景①：双扫描并发开单 → 恰一条 charging（ON CONFLICT + V75 部分唯一索引兜底）。 */
    @Test
    void concurrentOpenCreatesExactlyOneSession() throws Exception {
        report("chargingPower", 7.0, LocalDateTime.now().minusMinutes(1));
        report("chargeKwh", 0.5, LocalDateTime.now().minusMinutes(1));
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> a = pool.submit(() -> {
                await(barrier);
                sessions.scan();
                return null;
            });
            Future<?> b = pool.submit(() -> {
                await(barrier);
                sessions.scan();
                return null;
            });
            a.get(60, TimeUnit.SECONDS);
            b.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, chargingCount(), "双扫描并发开单必须恰一条（V75 唯一索引兜底）");
    }

    /** 场景②：A 判定无活动后、结算 UPDATE 前 B 写入新正功率帧 → A 0 行，会话保持 charging。 */
    @Test
    void finishSkippedWhenPositiveFrameArrivesDuringSettlement() throws Exception {
        LocalDateTime t = LocalDateTime.now().minusSeconds(60);
        report("chargingPower", 7.0, t);
        report("chargeKwh", 2.0, t);
        sessions.scan(); // 开单
        assertEquals(1, chargingCount());

        jdbcTemplate.update("UPDATE device_telemetry SET time = now() - interval '3 minutes' "
                + "WHERE device_sn = ? AND metric = 'chargingPower'", sn);
        assertFalse(jdbcTemplate.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM device_telemetry WHERE device_sn = ? AND metric = 'chargingPower'
                               AND value > 0 AND time >= now() - interval '2 minutes')
                """, Boolean.class, sn));
        Long sessionId = jdbcTemplate.queryForObject(
                "SELECT id FROM charge_session WHERE device_id = ? AND status = 'charging'", Long.class, deviceId);
        report("chargingPower", 9.0, LocalDateTime.now()); // 在结算语句开始前提交的新帧
        int updated = sessionMapper.finishAtomic(sessionId, sn, LocalDateTime.now(),
                BigDecimal.valueOf(3.0), BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE,
                BigDecimal.valueOf(2.0), "normal");
        assertEquals(0, updated, "结算 UPDATE 在新正功率帧提交后必须 0 行（证据复验）");
        assertEquals(1, chargingCount(), "会话必须保持 charging 由下轮扫描继续跟踪");
    }

    /** 场景③：已结算会话再次结算 → 0 行（status CAS）。 */
    @Test
    void doubleFinishIsRejectedByStatusCas() throws Exception {
        LocalDateTime t = LocalDateTime.now().minusSeconds(60);
        report("chargingPower", 7.0, t);
        report("chargeKwh", 1.0, t);
        sessions.scan();
        Long sessionId = jdbcTemplate.queryForObject(
                "SELECT id FROM charge_session WHERE device_id = ? AND status = 'charging'", Long.class, deviceId);
        // 清掉全部正功率 → 窗口空，下一轮结算
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ? AND metric = 'chargingPower'", sn);
        sessions.scan();
        assertEquals(0, chargingCount(), "零确认后应已结算");
        int again = sessionMapper.finishAtomic(sessionId, sn, LocalDateTime.now(),
                BigDecimal.valueOf(2.0), BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE,
                BigDecimal.valueOf(1.0), "normal");
        assertEquals(0, again, "已 finished 会话再结算必须 0 行");
    }

    /** 场景④：跟踪列单调——回落的累计读数不得覆盖更大的 end_kwh。 */
    @Test
    void trackingColumnIsMonotonic() {
        LocalDateTime t = LocalDateTime.now().minusSeconds(60);
        report("chargingPower", 7.0, t);
        report("chargeKwh", 5.0, t); // 电量与功率同刻——chargeKwhAt 起点读数才存在
        sessions.scan(); // 开单
        Long sessionId = jdbcTemplate.queryForObject(
                "SELECT id FROM charge_session WHERE device_id = ? AND status = 'charging'", Long.class, deviceId);
        assertEquals(1, sessionMapper.bumpEndKwhIfGreater(sessionId, BigDecimal.valueOf(6.0)));
        assertEquals(0, sessionMapper.bumpEndKwhIfGreater(sessionId, BigDecimal.valueOf(5.5)), "回读不得回落");
        BigDecimal end = jdbcTemplate.queryForObject(
                "SELECT end_kwh FROM charge_session WHERE id = ?", BigDecimal.class, sessionId);
        assertEquals(0, end.compareTo(BigDecimal.valueOf(6.0)), "end_kwh 必须保持最大读数");
    }

    /** 场景⑤：跨日清零结算——end < start 时按 end 计（宁可少计），费用四列与定价一致。 */
    @Test
    void settlementWritesFeeColumnsAndCrossDayReset() {
        // 独立站点使用自己的定价。生效日期早于本次读数，避免午夜附近的时区差异。
        pricingId = jdbcTemplate.queryForObject("""
                INSERT INTO evcs_pricing(tenant_id, site_id, energy_price, service_price, effective_date, enabled)
                VALUES (?, ?, 1.0, 0.5, CURRENT_DATE - 1, 1) RETURNING id
                """, Long.class, TENANT, siteId);
        LocalDateTime t = LocalDateTime.now().minusSeconds(60);
        report("chargingPower", 7.0, t);
        report("chargeKwh", 20.0, t);
        report("chargeKwh", 3.0, t.plusSeconds(30)); // 模拟累计表码清零
        sessions.scan();
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ? AND metric = 'chargingPower'", sn);
        sessions.scan();
        assertEquals(0, chargingCount());
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT id, start_kwh, end_kwh, energy_kwh, elec_fee, service_fee, total_fee, stop_reason "
                        + "FROM charge_session WHERE device_id = ? AND status = 'finished'", deviceId);
        assertDecimal("20", row.get("start_kwh"));
        assertDecimal("3", row.get("end_kwh"));
        assertDecimal("3", row.get("energy_kwh"));
        assertDecimal("3", row.get("elec_fee"));
        assertDecimal("1.5", row.get("service_fee"));
        assertDecimal("4.5", row.get("total_fee"));
        assertEquals("normal", row.get("stop_reason"));
        sessions.scan();
        assertEquals(2, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM gl_entry WHERE tenant_id = ? AND site_id = ?
                    AND source_type = 'ems_charge_session' AND source_id = ? AND amount = 4.50
                """, Integer.class, TENANT, siteId, row.get("id").toString()));
    }

    private static void assertDecimal(String expected, Object value) {
        assertInstanceOf(BigDecimal.class, value);
        assertEquals(0, new BigDecimal(expected).compareTo((BigDecimal) value),
                () -> "expected " + expected + ", got " + value);
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
