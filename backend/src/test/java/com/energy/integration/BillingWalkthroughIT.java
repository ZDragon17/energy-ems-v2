package com.energy.integration;

import cn.dev33.satoken.stp.StpUtil;
import com.energy.billing.config.BillingDemandProperties;
import com.energy.billing.config.BillingMeteringProperties;
import com.energy.common.context.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第 5 站走查：遥测累计读数 → 日账单 / 月账单（独立租户、站点、电表，真实 HTTP 触发）。
 *
 * <p>电表 importKwh 每小时 +10 kWh。方案 A：谷 00-08 @0.20、峰 08-12 @1.00、平 12-24 @0.50，
 * 单日 谷80/峰40/平120 = 240 kWh，电度电费 = 16 + 40 + 60 = 116.00。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class BillingWalkthroughIT extends AbstractIT {

    private static final LocalDate DAY = LocalDate.of(2026, 6, 10);
    private static final String PASSWORD = "walkthrough-pass";

    private Long tenantId, siteId, roleId, adminId, productId;
    private final List<Long> schemeIds = new ArrayList<>();
    private String suffix, sn, adminToken;

    @Autowired
    private BillingMeteringProperties metering;

    @Autowired
    private BillingDemandProperties demand;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        suffix = UUID.randomUUID().toString();
        sn = "IT-BILL-" + suffix;
        tenantId = jdbcTemplate.queryForObject("INSERT INTO sys_tenant(name) VALUES (?) RETURNING id", Long.class, sn);
        siteId = jdbcTemplate.queryForObject("INSERT INTO site(tenant_id,name,type) VALUES (?,?,'factory') RETURNING id",
                Long.class, tenantId, sn);
        roleId = jdbcTemplate.queryForObject("INSERT INTO sys_role(tenant_id,code,name,scope) VALUES (?,'admin',?,'TENANT') RETURNING id",
                Long.class, tenantId, sn);
        for (String module : List.of("revenue", "asset", "dashboard")) {
            jdbcTemplate.update("INSERT INTO tenant_module(tenant_id,module_code,module_name,enabled) VALUES (?,?,?,1)",
                    tenantId, module, module);
        }
        adminId = jdbcTemplate.queryForObject("INSERT INTO sys_user(tenant_id,username,password,password_changed) VALUES (?,?,?,true) RETURNING id",
                Long.class, tenantId, "admin-" + suffix, new BCryptPasswordEncoder().encode(PASSWORD));
        jdbcTemplate.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)", adminId, roleId);
        jdbcTemplate.update("INSERT INTO user_site(user_id,site_id) VALUES (?,?)", adminId, siteId);
        productId = jdbcTemplate.queryForObject("SELECT id FROM product_template WHERE category = 'meter' AND deleted = 0 ORDER BY id LIMIT 1", Long.class);
        jdbcTemplate.update("INSERT INTO device_instance (tenant_id, site_id, product_id, sn, name, protocol, status, deleted) "
                + "VALUES (?, ?, ?, ?, ?, 'mqtt', 'online', 0)", tenantId, siteId, productId, sn, sn);
        adminToken = login();
    }

    @AfterEach
    void cleanUp() {
        TenantContext.clear();
        try {
            StpUtil.logout(adminId);
            jdbcTemplate.update("DELETE FROM bill_item WHERE bill_type = 'daily' AND bill_id IN (SELECT id FROM bill_daily WHERE site_id = ?)", siteId);
            jdbcTemplate.update("DELETE FROM bill_item WHERE bill_type = 'monthly' AND bill_id IN (SELECT id FROM bill_monthly WHERE site_id = ?)", siteId);
            jdbcTemplate.update("DELETE FROM bill_daily WHERE site_id = ?", siteId);
            jdbcTemplate.update("DELETE FROM bill_monthly WHERE site_id = ?", siteId);
            jdbcTemplate.update("DELETE FROM billing_period WHERE site_id = ?", siteId);
            jdbcTemplate.update("DELETE FROM billing_job WHERE site_id = ?", siteId);
            jdbcTemplate.update("DELETE FROM tariff_version_snapshot WHERE site_id = ?", siteId);
            for (Long id : schemeIds) {
                jdbcTemplate.update("DELETE FROM tariff_tou_period WHERE scheme_id = ?", id);
                jdbcTemplate.update("DELETE FROM tariff_demand WHERE scheme_id = ?", id);
                jdbcTemplate.update("DELETE FROM tariff_scheme WHERE id = ?", id);
            }
            metering.getMetersBySite().remove(siteId.toString());
            demand.getMetersBySite().remove(siteId.toString());
            jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn IN (?, ?)", sn, sn + "-SUB");
            jdbcTemplate.update("DELETE FROM device_instance WHERE site_id = ?", siteId);
            jdbcTemplate.update("DELETE FROM sys_operation_log WHERE user_id = ?", adminId);
            jdbcTemplate.update("DELETE FROM user_site WHERE user_id = ?", adminId);
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", adminId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", adminId);
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", roleId);
            jdbcTemplate.update("DELETE FROM site WHERE id = ?", siteId);
            jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", tenantId);
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void completeMeteringProducesReconciledDailyBill() {
        Long schemeA = touSchemeA(LocalDate.of(2026, 1, 1));
        seedReadings(DAY.atStartOfDay(), DAY.plusDays(1).atStartOfDay(), Set.of());

        JsonNode job = data(generateDaily(DAY, null), 200);
        assertEquals(1, activeDailyCount(DAY));

        Map<String, Object> bill = jdbcTemplate.queryForMap(
                "SELECT kwh, peak_kwh, flat_kwh, valley_kwh, energy_fee, demand_fee, total_fee, snapshot_id, bill_version, job_id "
                        + "FROM bill_daily WHERE site_id = ? AND bill_date = ? AND status = 'active'", siteId, DAY);
        assertMoney("240", bill.get("kwh"));
        assertMoney("40", bill.get("peak_kwh"));
        assertMoney("120", bill.get("flat_kwh"));
        assertMoney("80", bill.get("valley_kwh"));
        assertMoney("116.00", bill.get("energy_fee"));
        assertMoney("0", bill.get("demand_fee"));
        assertMoney("116.00", bill.get("total_fee"));
        assertEquals(1, ((Number) bill.get("bill_version")).intValue());
        assertEquals("daily_bill:" + siteId + ":" + DAY + ":1", bill.get("job_id"));
        assertEquals(schemeA, jdbcTemplate.queryForObject(
                "SELECT scheme_id FROM tariff_version_snapshot WHERE id = ?", Long.class, bill.get("snapshot_id")));
        assertEquals("success", jdbcTemplate.queryForObject(
                "SELECT status FROM billing_job WHERE site_id = ? AND job_type = 'daily_bill'", String.class, siteId));
        assertTrue(job.isObject());

        JsonNode page = data(request(HttpMethod.GET, "/api/billing/daily?siteId=" + siteId + "&start=" + DAY + "&end=" + DAY, null, adminToken), 200);
        assertEquals(1, page.path("records").size());
        assertEquals(0, new BigDecimal("116.00").compareTo(page.path("records").get(0).path("totalFee").decimalValue()));
    }

    @Test
    void incompleteMeteringIsRejectedAndKeepsPreviousActiveBill() {
        touSchemeA(LocalDate.of(2026, 1, 1));
        seedReadings(DAY.atStartOfDay(), DAY.plusDays(1).atStartOfDay(), Set.of());
        data(generateDaily(DAY, null), 200);
        Long firstBillId = activeBillId(DAY);

        // 封口读数（次日 00:00）丢失 → 重算轮次 2 必须失败，旧单保持 active
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ? AND metric = 'importKwh' AND time = ?",
                sn, Timestamp.valueOf(DAY.plusDays(1).atStartOfDay()));
        data(generateDaily(DAY, 2), 422);
        assertEquals(firstBillId, activeBillId(DAY));
        assertEquals(1, activeDailyCount(DAY));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bill_daily WHERE site_id = ? AND status = 'superseded'", Integer.class, siteId));

        // 另一天：中段缺 3 小时（08:00→11:00 间隔 180 分钟 > 60），整日拒绝，不插值
        LocalDate gapDay = DAY.plusDays(5);
        Set<LocalDateTime> missing = Set.of(gapDay.atTime(9, 0), gapDay.atTime(10, 0));
        seedReadings(gapDay.atStartOfDay(), gapDay.plusDays(1).atStartOfDay(), missing);
        data(generateDaily(gapDay, null), 422);
        assertEquals(0, activeDailyCount(gapDay));

        // 再一天：日初无基线（读数从 00:30 起）→ 拒绝
        LocalDate noBaseline = DAY.plusDays(10);
        seedReadings(noBaseline.atTime(0, 30), noBaseline.plusDays(1).atStartOfDay(), Set.of());
        data(generateDaily(noBaseline, null), 422);
        assertEquals(0, activeDailyCount(noBaseline));
    }

    @Test
    void priceChangeSwitchesSnapshotWithoutRewritingHistory() {
        Long schemeA = touSchemeA(LocalDate.of(2026, 1, 1));
        LocalDate switchDay = DAY.plusDays(1);
        Long schemeB = scheme("B", switchDay, Collections.singletonList(new Object[]{"flat", "00:00", "24:00", "0.8000"}));
        seedReadings(DAY.atStartOfDay(), DAY.plusDays(2).atStartOfDay(), Set.of());

        data(generateDaily(DAY, null), 200);
        data(generateDaily(switchDay, null), 200);

        assertMoney("116.00", dailyTotal(DAY));
        assertMoney("192.00", dailyTotal(switchDay));
        List<Long> snapshotSchemes = jdbcTemplate.queryForList(
                "SELECT s.scheme_id FROM bill_daily b JOIN tariff_version_snapshot s ON s.id = b.snapshot_id "
                        + "WHERE b.site_id = ? AND b.status = 'active' ORDER BY b.bill_date", Long.class, siteId);
        assertEquals(List.of(schemeA, schemeB), snapshotSchemes);

        // 方案 B 已有快照后，重算 6-10 仍应使用生效日当天的方案 A
        data(generateDaily(DAY, 2), 200);
        assertMoney("116.00", dailyTotal(DAY));
        assertEquals(1, activeDailyCount(DAY));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bill_daily WHERE site_id = ? AND bill_date = ? AND status = 'superseded'",
                Integer.class, siteId, DAY));
    }

    @Test
    void concurrentTriggersExecuteOnce() throws Exception {
        touSchemeA(LocalDate.of(2026, 1, 1));
        seedReadings(DAY.atStartOfDay(), DAY.plusDays(1).atStartOfDay(), Set.of());

        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return generateDaily(DAY, null).getStatusCode().value();
            }));
        }
        ready.await();
        go.countDown();
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> f : futures) statuses.add(f.get(60, TimeUnit.SECONDS));
        pool.shutdown();

        assertTrue(statuses.contains(200), "至少一个请求成功: " + statuses);
        assertTrue(statuses.stream().allMatch(s -> s == 200 || s == 409), "只允许 200/409: " + statuses);
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM billing_job WHERE site_id = ? AND job_type = 'daily_bill'", Integer.class, siteId));
        assertEquals(1, activeDailyCount(DAY));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bill_daily WHERE site_id = ? AND bill_date = ?", Integer.class, siteId, DAY),
                "并发触发不得产生被取代的重复账单行");
        assertMoney("116.00", dailyTotal(DAY));
    }

    @Test
    void monthlyBillReconcilesTheMainMeterAndClosesOnce() throws Exception {
        touSchemeA(LocalDate.of(2026, 1, 1));
        LocalDate first = LocalDate.of(2026, 5, 1);
        LocalDate nextMonth = first.plusMonths(1);
        String subMeter = addSecondMeter();
        metering.getMetersBySite().put(siteId.toString(), List.of(sn));
        seedReadings(first.atStartOfDay(), nextMonth.plusDays(1).atStartOfDay(), Set.of());
        seedReadings(subMeter, 5, first.atStartOfDay(), nextMonth.atStartOfDay(), Set.of());

        data(generateDaily(first, 1), 200);
        jdbcTemplate.update("UPDATE bill_daily SET meter_scope = NULL WHERE site_id = ? AND bill_date = ?", siteId, first);
        jdbcTemplate.update("UPDATE device_instance SET deleted = 1 WHERE sn = ?", subMeter);
        data(generateMonthly("2026-05"), 422);
        assertEquals(0, activeDailyCount(first.plusDays(1)), "拒绝旧范围时，本轮补跑的日单应回滚");
        jdbcTemplate.update("UPDATE device_instance SET deleted = 0 WHERE sn = ?", subMeter);
        data(generateDaily(first, 2), 200);

        data(generateMonthly("2026-05"), 200);

        Map<String, Object> month = jdbcTemplate.queryForMap(
                "SELECT id, kwh, energy_fee, demand_fee, total_fee, meter_scope FROM bill_monthly "
                        + "WHERE site_id = ? AND bill_month = '2026-05'", siteId);
        assertMoney("7440", month.get("kwh"));
        assertMoney("3596.00", month.get("energy_fee"));
        assertMoney("0", month.get("demand_fee"));
        assertMoney("3596.00", month.get("total_fee"));
        assertEquals("[\"" + sn + "\"]", month.get("meter_scope"));
        assertEquals(31, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bill_daily WHERE site_id = ? AND status = 'active'", Integer.class, siteId),
                "缺日由月账单补跑生成");

        // 日账单未变 → 再次触发幂等复用，不新增月账单、不新增任务轮次
        data(generateMonthly("2026-05"), 200);
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bill_monthly WHERE site_id = ?", Integer.class, siteId));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM billing_job WHERE site_id = ? AND job_type = 'monthly_bill'", Integer.class, siteId));

        String billApi = "/api/billing/monthly/" + month.get("id");
        data(request(HttpMethod.POST, billApi + "/close", null, adminToken), 409);
        data(generateDaily(first, 3), 409);
        data(request(HttpMethod.POST, billApi + "/confirm", null, adminToken), 200);

        jdbcTemplate.update("UPDATE bill_daily SET energy_fee = 117 WHERE site_id = ? AND bill_date = ?", siteId, first);
        data(request(HttpMethod.POST, billApi + "/close", null, adminToken), 409);
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM billing_period WHERE site_id = ?", Integer.class, siteId));
        jdbcTemplate.update("UPDATE bill_daily SET energy_fee = 116 WHERE site_id = ? AND bill_date = ?", siteId, first);

        long periodId;
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            var closeOne = pool.submit(() -> request(HttpMethod.POST, billApi + "/close", null, adminToken));
            var closeTwo = pool.submit(() -> request(HttpMethod.POST, billApi + "/close", null, adminToken));
            periodId = data(closeOne.get(10, TimeUnit.SECONDS), 200).path("billingPeriodId").asLong();
            assertTrue(periodId > 0);
            assertEquals(periodId, data(closeTwo.get(10, TimeUnit.SECONDS), 200).path("billingPeriodId").asLong());
        }
        assertEquals("locked", jdbcTemplate.queryForObject("SELECT status FROM billing_period WHERE id = ?", String.class, periodId));
        assertEquals(nextMonth.minusDays(1), jdbcTemplate.queryForObject(
                "SELECT period_end FROM billing_period WHERE id = ?", LocalDate.class, periodId));
        data(generateDaily(nextMonth.minusDays(1), 2), 409);
        data(generateDaily(nextMonth, 1), 200);
    }

    @Test
    void twoPartTariffAddsDemandChargeToTheMonthlyEnergyCharge() {
        touSchemeA(LocalDate.of(2026, 1, 1));
        LocalDateTime from = LocalDate.of(2026, 5, 1).atStartOfDay();
        LocalDateTime end = from.plusMonths(1);
        demand.getMetersBySite().put(siteId.toString(), List.of(sn));
        seedReadings(from, end, Set.of());
        List<Object[]> readings = new ArrayList<>();
        for (LocalDateTime time = from.plusMinutes(5); time.isBefore(end); time = time.plusMinutes(5)) {
            if (time.getMinute() != 0) {
                readings.add(new Object[]{Timestamp.valueOf(time), sn, "activePower", new BigDecimal("42.5")});
            }
        }
        jdbcTemplate.batchUpdate("INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, ?, ?)", readings);

        data(generateMonthly("2026-05"), 200);

        Map<String, Object> bill = jdbcTemplate.queryForMap(
                "SELECT energy_fee, demand_fee, total_fee FROM bill_monthly WHERE site_id = ? AND bill_month = '2026-05'", siteId);
        assertMoney("3596.00", bill.get("energy_fee"));
        assertMoney("1615.00", bill.get("demand_fee"));
        assertMoney("5211.00", bill.get("total_fee"));
    }

    @Test
    void multipleMetersRequireAnExplicitNonDuplicatedSetOfSiteMeters() {
        touSchemeA(LocalDate.of(2026, 1, 1));
        String secondMeter = addSecondMeter();
        seedReadings(DAY.atStartOfDay(), DAY.plusDays(1).atStartOfDay(), Set.of());
        seedReadings(secondMeter, 5, DAY.atStartOfDay(), DAY.plusDays(1).atStartOfDay(), Set.of());

        data(generateDaily(DAY, 1), 422);
        metering.getMetersBySite().put(siteId.toString(), List.of(sn, sn));
        data(generateDaily(DAY, 1), 422);
        metering.getMetersBySite().put(siteId.toString(), List.of("DEMO-MTR-001"));
        data(generateDaily(DAY, 1), 422);
        assertEquals(0, activeDailyCount(DAY));

        // 本场景的两只表代表独立进线，按各自增量相加。
        metering.getMetersBySite().put(siteId.toString(), List.of(secondMeter, sn));
        data(generateDaily(DAY, 1), 200);
        assertMoney("174.00", dailyTotal(DAY));
    }

    @Test
    void monthlyBillRollsBackEverythingWhenAnyDayCannotBeMetered() {
        touSchemeA(LocalDate.of(2026, 1, 1));
        LocalDate first = LocalDate.of(2026, 5, 1);
        // 只有 5 月 1 日一天的完整读数；5 月 2 日起无基线
        seedReadings(first.atStartOfDay(), first.plusDays(1).atStartOfDay(), Set.of());

        data(generateMonthly("2026-05"), 422);

        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bill_monthly WHERE site_id = ?", Integer.class, siteId));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bill_daily WHERE site_id = ?", Integer.class, siteId),
                "补跑出的 5 月 1 日日账单必须随月账单事务一起回滚");
    }

    private Long touSchemeA(LocalDate effective) {
        return scheme("A", effective, List.of(
                new Object[]{"valley", "00:00", "08:00", "0.2000"},
                new Object[]{"peak", "08:00", "12:00", "1.0000"},
                new Object[]{"flat", "12:00", "24:00", "0.5000"}));
    }

    private Long scheme(String name, LocalDate effective, List<Object[]> periods) {
        Long id = jdbcTemplate.queryForObject(
                "INSERT INTO tariff_scheme (tenant_id, site_id, name, mode, effective_date) VALUES (?, ?, ?, 'tou', ?) RETURNING id",
                Long.class, tenantId, siteId, "IT-BILL-" + name + "-" + suffix, effective);
        schemeIds.add(id);
        for (Object[] p : periods) {
            jdbcTemplate.update("INSERT INTO tariff_tou_period (scheme_id, period_type, start_time, end_time, price) "
                    + "VALUES (?, ?, ?::time, ?::time, ?)", id, p[0], p[1], p[2], new BigDecimal((String) p[3]));
        }
        jdbcTemplate.update("INSERT INTO tariff_demand (scheme_id, price_per_kw, demand_type) VALUES (?, 38, 'max')", id);
        return id;
    }

    /** 整点（或起点对齐）读数：importKwh 每小时 +10，值以起点为 100 起算；excluded 中的时刻不写。 */
    private void seedReadings(LocalDateTime from, LocalDateTime toInclusive, Set<LocalDateTime> excluded) {
        seedReadings(sn, 10, from, toInclusive, excluded);
    }

    private void seedReadings(String serial, int hourlyKwh, LocalDateTime from,
                              LocalDateTime toInclusive, Set<LocalDateTime> excluded) {
        List<Object[]> rows = new ArrayList<>();
        for (LocalDateTime t = from; !t.isAfter(toInclusive); t = t.plusHours(1)) {
            if (excluded.contains(t)) continue;
            long hours = ChronoUnit.HOURS.between(from, t);
            rows.add(new Object[]{Timestamp.valueOf(t), serial, "importKwh", new BigDecimal(100L + hourlyKwh * hours)});
            rows.add(new Object[]{Timestamp.valueOf(t), serial, "activePower", new BigDecimal("42.5")});
        }
        jdbcTemplate.batchUpdate("INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, ?, ?)", rows);
    }

    private String addSecondMeter() {
        String second = sn + "-SUB";
        jdbcTemplate.update("""
                INSERT INTO device_instance (tenant_id, site_id, product_id, sn, name, protocol, status)
                VALUES (?, ?, ?, ?, ?, 'mqtt', 'online')
                """, tenantId, siteId, productId, second, second);
        return second;
    }

    private int activeDailyCount(LocalDate day) {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bill_daily WHERE site_id = ? AND bill_date = ? AND status = 'active'",
                Integer.class, siteId, day);
    }

    private Long activeBillId(LocalDate day) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM bill_daily WHERE site_id = ? AND bill_date = ? AND status = 'active'", Long.class, siteId, day);
    }

    private Object dailyTotal(LocalDate day) {
        return jdbcTemplate.queryForObject(
                "SELECT total_fee FROM bill_daily WHERE site_id = ? AND bill_date = ? AND status = 'active'",
                BigDecimal.class, siteId, day);
    }

    private ResponseEntity<JsonNode> generateDaily(LocalDate day, Integer version) {
        Map<String, Object> body = new HashMap<>();
        body.put("siteId", siteId);
        body.put("date", day.toString());
        if (version != null) body.put("billVersion", version);
        return request(HttpMethod.POST, "/api/billing/daily/generate", body, adminToken);
    }

    private ResponseEntity<JsonNode> generateMonthly(String month) {
        return request(HttpMethod.POST, "/api/billing/monthly/generate", Map.of("siteId", siteId, "yyyyMM", month), adminToken);
    }

    private String login() {
        JsonNode loggedIn = data(request(HttpMethod.POST, "/api/auth/login",
                Map.of("username", "admin-" + suffix, "password", PASSWORD), null), 200);
        assertTrue(loggedIn.path("token").isTextual(), "Login must return a user credential");
        return loggedIn.path("token").asText();
    }

    private ResponseEntity<JsonNode> request(HttpMethod method, String path, Object body, String credential) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (credential != null) headers.setBearerAuth(credential);
        return restTemplate.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private JsonNode data(ResponseEntity<JsonNode> response, int expectedStatus) {
        assertEquals(expectedStatus, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertNotNull(response.getBody());
        assertEquals(expectedStatus == 200 ? 0 : expectedStatus, response.getBody().path("code").asInt());
        return response.getBody().path("data");
    }

    private static void assertMoney(String expected, Object actual) {
        assertNotNull(actual);
        BigDecimal value = actual instanceof BigDecimal b ? b : new BigDecimal(actual.toString());
        assertEquals(0, new BigDecimal(expected).compareTo(value), "expected " + expected + " but was " + value);
    }
}
