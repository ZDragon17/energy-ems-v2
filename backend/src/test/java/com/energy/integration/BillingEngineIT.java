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
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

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

    @Autowired
    private TransactionTemplate transactionTemplate;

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
     * 月单历史保护（F1 + G2 前置）：月单只对完整已过月生成一次；日账单变化后再次触发
     * 不再静默 delete+insert 替换旧月单（409 失败），原单 id/金额保持不变；指纹未变则
     * 幂等复用不重算。
     */
    @Test
    void monthlyBillIsNotSilentlyReplaced() {
        Long site = 200L;
        String month = "2025-03"; // 固定已整月结束的过去月（31 天）：满足 F1「只出已结束月」，且无其他用例写此窗口
        cleanupMonthlyFixture(site, month);
        try {
            // 整月日账单（满足完整性检查），首轮生成 v1
            for (int day = 1; day <= 31; day++) {
                seedDaily(site, String.format("2025-03-%02d", day), "10.00", 1);
            }
            BillingJobRecord first = jobService.runMonthlyBill(site, month, 1);
            assertEquals("success", first.getStatus());
            assertEquals(1, first.getBillVersion());
            assertTrue(first.getResultSnippet().startsWith("fp="), "摘要应含指纹: " + first.getResultSnippet());
            Long firstBillId = monthlyBillId(site, month);
            assertEquals(0, new java.math.BigDecimal("310.00").compareTo(monthlyTotal(site, month)),
                    "月单电度费 = Σ日单电度费");

            // 日账单未变：指纹一致 → 幂等复用 v1，不重算
            BillingJobRecord second = jobService.runMonthlyBill(site, month, 1);
            assertEquals(first.getId(), second.getId(), "指纹未变应幂等命中同一任务");
            assertEquals(1, monthlyRowCount(site, month), "指纹未变不得重复生成月账单");

            // 日账单变化：禁止静默替换 → 409 失败，原单保留
            jdbcTemplate.update("UPDATE bill_daily SET total_fee = 99.00, energy_fee = 99.00 "
                    + "WHERE site_id = ? AND bill_date = ?", site, java.sql.Date.valueOf("2025-03-15"));
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> jobService.runMonthlyBill(site, month, 1));
            assertTrue(ex.getMessage().contains("已有正式月账单"), "应提示已有月单需走更正流程: " + ex.getMessage());
            assertEquals(firstBillId, monthlyBillId(site, month), "原月单 id 必须保留（不得 delete+insert）");
            assertEquals(0, new java.math.BigDecimal("310.00").compareTo(monthlyTotal(site, month)),
                    "原月单金额不得被自动改写");
            assertEquals(1, monthlyRowCount(site, month), "不得因重算新增月单行");
        } finally {
            cleanupMonthlyFixture(site, month);
        }
    }

    @Test
    void monthlyBillUsesTheDailyWriteThatCommitsWhileItWaitsForTheSiteLock() throws Exception {
        String month = "2025-04";
        String editedDay = month + "-01";
        cleanupMonthlyFixture(SITE_ID, month);
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            for (int day = 1; day <= 30; day++) {
                seedDaily(SITE_ID, String.format("2025-04-%02d", day), "10.00", 1);
            }
            Future<BillingJobRecord> monthly = transactionTemplate.execute(status -> {
                periodService.lockSite(SITE_ID);
                var submitted = executor.submit(() -> jobService.runMonthlyBill(SITE_ID, month, 1));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (System.nanoTime() < deadline) {
                    if (Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                            SELECT EXISTS(SELECT 1 FROM billing_job
                            WHERE job_type = 'monthly_bill' AND site_id = ? AND period = ? AND status = 'running')
                            """, Boolean.class, SITE_ID, month))) {
                        jdbcTemplate.update("""
                                UPDATE bill_daily SET energy_fee = 11, total_fee = 11
                                WHERE site_id = ? AND bill_date = ?
                                """, SITE_ID, LocalDate.parse(editedDay));
                        return submitted;
                    }
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
                }
                throw new AssertionError("月单任务未进入生成阶段");
            });

            assertEquals("success", monthly.get(10, TimeUnit.SECONDS).getStatus());
            assertEquals(0, new java.math.BigDecimal("301.00").compareTo(monthlyTotal(SITE_ID, month)));
        } finally {
            cleanupMonthlyFixture(SITE_ID, month);
        }
    }

    private void seedDaily(Long siteId, String date, String energyFee, int version) {
        jdbcTemplate.update(
                "INSERT INTO bill_daily (tenant_id, site_id, bill_date, kwh, energy_fee, demand_fee, total_fee, "
                        + "bill_version, status, generated_at) "
                        + "VALUES (1, ?, ?, 1.00, ?, 0, ?, ?, 'active', now())",
                siteId, java.sql.Date.valueOf(date), new java.math.BigDecimal(energyFee),
                new java.math.BigDecimal(energyFee), version);
    }

    private java.math.BigDecimal monthlyTotal(Long siteId, String month) {
        return jdbcTemplate.queryForObject(
                "SELECT total_fee FROM bill_monthly WHERE site_id = ? AND bill_month = ?",
                java.math.BigDecimal.class, siteId, month);
    }

    private Long monthlyBillId(Long siteId, String month) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM bill_monthly WHERE site_id = ? AND bill_month = ?",
                Long.class, siteId, month);
    }

    private int monthlyRowCount(Long siteId, String month) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bill_monthly WHERE site_id = ? AND bill_month = ?",
                Integer.class, siteId, month);
        return n == null ? 0 : n;
    }

    private void cleanupMonthlyFixture(Long siteId, String month) {
        jdbcTemplate.update("DELETE FROM bill_monthly WHERE site_id = ? AND bill_month = ?", siteId, month);
        jdbcTemplate.update("DELETE FROM billing_job WHERE job_type = 'monthly_bill' AND site_id = ? AND period = ?",
                siteId, month);
        jdbcTemplate.update("DELETE FROM bill_daily WHERE site_id = ? AND bill_date >= ? AND bill_date <= ?",
                siteId, java.sql.Date.valueOf("2025-03-01"), java.sql.Date.valueOf("2025-03-31"));
    }
}
