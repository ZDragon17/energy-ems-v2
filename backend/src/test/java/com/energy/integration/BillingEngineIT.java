package com.energy.integration;

import com.energy.billing.engine.BillingJobRecord;
import com.energy.billing.engine.BillingJobService;
import com.energy.billing.engine.BillingPeriod;
import com.energy.billing.engine.BillingPeriodService;
import com.energy.billing.engine.TariffSnapshotService;
import com.energy.billing.engine.TariffVersionSnapshot;
import com.energy.common.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M3 计费引擎回归：幂等补算（重复/并发零重复）/ 费率版本快照 /
 * 多账期状态机 + 锁定禁改。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class BillingEngineIT extends AbstractIT {

    @Autowired
    private BillingJobService jobService;

    @Autowired
    private TariffSnapshotService snapshotService;

    @Autowired
    private BillingPeriodService periodService;

    private static final Long SITE_ID = 200L;
    private static final LocalDate BILL_DATE = LocalDate.now().minusDays(1);

    /**
     * 幂等：同 siteId+period+version 重复执行零重复（计费动作只跑一次）。
     */
    @Test
    void idempotentReexecutionRunsExecutorOnce() {
        List<String> calls = new ArrayList<>();
        BillingJobRecord first = jobService.executeIdempotent(
                "daily_revenue", SITE_ID, "2099-01-15", 1,
                () -> {
                    calls.add("run");
                    return "total=42.00";
                });
        assertEquals("success", first.getStatus());
        assertEquals(1, calls.size());

        // 重复触发：直接复用，不再执行
        BillingJobRecord second = jobService.executeIdempotent(
                "daily_revenue", SITE_ID, "2099-01-15", 1,
                () -> {
                    calls.add("run-again");
                    return "total=99.00";
                });
        assertEquals(first.getId(), second.getId(), "幂等命中应返回同一任务");
        assertEquals(1, calls.size(), "执行动作只跑一次");
        assertEquals("total=42.00", second.getResultSnippet(), "结果摘要保留首次值");

        // 新版本（费率变更补算）：新 job_id，重新执行
        BillingJobRecord v2 = jobService.executeIdempotent(
                "daily_revenue", SITE_ID, "2099-01-15", 2,
                () -> {
                    calls.add("run-v2");
                    return "total=50.00";
                });
        assertNotEquals(first.getId(), v2.getId(), "新版本应生成新任务");
        assertEquals(2, calls.size(), "幂等命中不执行 + v2 执行一次 = 2 次调用");
        assertEquals(2, jobService.latestVersion("daily_revenue", SITE_ID, "2099-01-15"));
    }

    /**
     * 并发触发：多线程同时进同一 job_id，执行动作恰一次。
     */
    @Test
    void concurrentTriggerExecutesExactlyOnce() throws Exception {
        List<String> calls = java.util.Collections.synchronizedList(new ArrayList<>());
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<BillingJobRecord>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit((Callable<BillingJobRecord>) () -> jobService.executeIdempotent(
                    "daily_bill", SITE_ID, "2099-02-20", 1,
                    () -> {
                        calls.add("run");
                        return "ok";
                    })));
        }
        int success = 0;
        int rejected = 0;
        for (Future<BillingJobRecord> f : futures) {
            try {
                BillingJobRecord r = f.get();
                if ("success".equals(r.getStatus())) {
                    success++;
                }
            } catch (Exception e) {
                rejected++; // 「并发触发，任务已被其他执行者占用」属预期
            }
        }
        pool.shutdown();
        assertEquals(1, calls.size(), "并发下执行动作必须恰好一次, 实际 " + calls.size());
        assertTrue(success >= 1, "至少一个成功");
    }

    /**
     * 费率快照：锁定全量方案 → 费率改动后历史快照不变。
     */
    @Test
    void tariffSnapshotLocksHistoricalRates() throws Exception {
        TariffVersionSnapshot snap = snapshotService.snapshotCurrent(SITE_ID);
        assertNotNull(snap, "站点 200 有种子费率方案, 应可快照");
        assertTrue(snap.getVersionNo() >= 1);

        // 快照内容完整可解析
        JsonNode json = new ObjectMapper().readTree(snap.getSnapshotJson());
        assertTrue(json.has("tou"), "TOU 时段表在快照内");
        assertTrue(json.get("tou").size() >= 3, "峰平谷时段齐全");

        // 幂等：同方案重复快照不新增版本
        TariffVersionSnapshot again = snapshotService.snapshotCurrent(SITE_ID);
        assertEquals(snap.getId(), again.getId(), "同方案重复快照应幂等");

        // 按账期日查快照（历史口径）：findForDate 现为计费链消费入口，返回费率视图
        com.energy.tariff.service.TariffSnapshotView forDate = snapshotService.findForDate(SITE_ID, LocalDate.now());
        assertNotNull(forDate, "今日账单应命中快照");
        assertTrue(!forDate.periods().isEmpty(), "快照视图应含 TOU 时段");
    }

    /**
     * 账期状态机：draft→confirmed→locked 后补算被拒，reversed 终态。
     */
    @Test
    void periodStateMachineAndLock() {
        LocalDate start = BILL_DATE.withDayOfMonth(1);
        LocalDate end = start.plusMonths(1);
        BillingPeriod p = periodService.create(SITE_ID, "natural_month", start, end);
        assertEquals("draft", p.getStatus());

        // 非法流转拒绝
        assertThrows(BusinessException.class, () -> periodService.transition(p.getId(), "locked"),
                "draft 不可直接 locked");
        assertThrows(BusinessException.class, () -> periodService.transition(p.getId(), "reversed"));

        // 合法流转到 locked
        periodService.transition(p.getId(), "confirmed");
        BillingPeriod locked = periodService.transition(p.getId(), "locked");
        assertEquals("locked", locked.getStatus());

        // 锁定账期内的日期禁止补算
        assertThrows(BusinessException.class,
                () -> jobService.runDailyBill(SITE_ID, BILL_DATE, 1),
                "locked 账期应拒绝补算");

        // 冲正解锁
        periodService.transition(p.getId(), "reversed");
        assertTrue(!periodService.isLocked(SITE_ID, BILL_DATE), "冲正后不再锁定");

        // 清理（不污染其他用例）
        jdbcTemplate.update("DELETE FROM billing_period WHERE id = ?", p.getId());
    }

    /**
     * 月账单指纹幂等（P1 修复回归）：裸 version=1 幂等会让「提前生成的月账单」永久挡住
     * 调度——日账单集合变化（费率重算/补日）后月账单静默缺失。现按日账单指纹判定：
     * 指纹未变 → 幂等复用；变了 → 自动 version+1 重汇总。
     */
    @Test
    void monthlyBillFingerprintIdempotency() {
        Long site = 200L;
        String month = "2099-01"; // 未来月：覆盖断言放行单行种子，且无其他用例写此窗口
        cleanupMonthlyFingerprintFixture(site, month);
        try {
            seedDaily(site, "2099-01-15", "10.00", 1);

            // 1) 首次：v1 执行，摘要带 fp=
            BillingJobRecord first = jobService.runMonthlyBill(site, month, 1);
            assertEquals("success", first.getStatus());
            assertEquals(1, first.getBillVersion());
            assertTrue(first.getResultSnippet().startsWith("fp="), "摘要应含指纹: " + first.getResultSnippet());
            assertEquals(0, new java.math.BigDecimal("10.00")
                    .compareTo(monthlyTotal(site, month)));

            // 2) 日账单未变：幂等复用 v1，不重算（月账单仍只有一行）
            BillingJobRecord second = jobService.runMonthlyBill(site, month, 1);
            assertEquals(first.getId(), second.getId(), "指纹未变应幂等命中同一任务");
            assertEquals(1, second.getBillVersion());
            assertEquals(1, monthlyRowCount(site, month), "指纹未变不得重复生成月账单");

            // 3) 日账单集合变化（补一日）：指纹变 → 自动 version+1 重汇总
            seedDaily(site, "2099-01-16", "5.00", 1);
            BillingJobRecord third = jobService.runMonthlyBill(site, month, 1);
            assertEquals(2, third.getBillVersion(), "指纹变化应自动升版重算");
            assertNotEquals(first.getId(), third.getId());
            assertEquals(0, new java.math.BigDecimal("15.00")
                    .compareTo(monthlyTotal(site, month)), "重算后月账单应含新增日账单金额");

            // 4) 再次调用：新指纹稳定 → 复用 v2
            BillingJobRecord fourth = jobService.runMonthlyBill(site, month, 1);
            assertEquals(third.getId(), fourth.getId(), "新指纹未变应复用 v2");
            assertEquals(1, monthlyRowCount(site, month));
        } finally {
            cleanupMonthlyFingerprintFixture(site, month);
        }
    }

    private void seedDaily(Long siteId, String date, String totalFee, int version) {
        jdbcTemplate.update(
                "INSERT INTO bill_daily (tenant_id, site_id, bill_date, kwh, total_fee, bill_version, status, generated_at) "
                        + "VALUES (1, ?, ?, 1.00, ?, ?, 'active', now())",
                siteId, java.sql.Date.valueOf(date), new java.math.BigDecimal(totalFee), version);
    }

    private java.math.BigDecimal monthlyTotal(Long siteId, String month) {
        return jdbcTemplate.queryForObject(
                "SELECT total_fee FROM bill_monthly WHERE site_id = ? AND bill_month = ?",
                java.math.BigDecimal.class, siteId, month);
    }

    private int monthlyRowCount(Long siteId, String month) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bill_monthly WHERE site_id = ? AND bill_month = ?",
                Integer.class, siteId, month);
        return n == null ? 0 : n;
    }

    private void cleanupMonthlyFingerprintFixture(Long siteId, String month) {
        jdbcTemplate.update("DELETE FROM bill_monthly WHERE site_id = ? AND bill_month = ?", siteId, month);
        jdbcTemplate.update("DELETE FROM billing_job WHERE job_type = 'monthly_bill' AND site_id = ? AND period = ?",
                siteId, month);
        jdbcTemplate.update("DELETE FROM bill_daily WHERE site_id = ? AND bill_date >= ? AND bill_date <= ?",
                siteId, java.sql.Date.valueOf("2099-01-01"), java.sql.Date.valueOf("2099-01-31"));
    }
}
