package com.energy.integration;

import com.energy.billing.service.BillScheduleService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M3 补强回归：定时计费统一走 BillingJobService 幂等引擎——
 * 调度触发在 billing_job 留痕、同账期重跑复用不重复执行。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class BillingScheduleIT extends AbstractIT {

    @Autowired
    private BillScheduleService scheduleService;

    /**
     * 日账单调度：仅首次生成，已有账单不自动修订。
     * 先清空昨日账单模拟“未生成”→ 调度触发建 success 任务并生成账单；
     * 再次触发时已有有效账单 → 跳过（不新增任务、不 supersede 旧单）。
     */
    @Test
    void dailyScheduleGeneratesOnceThenSkipsExisting() {
        Long siteId = firstEnabledSiteId();
        LocalDate yesterday = LocalDate.now().minusDays(1);
        // 种子里含昨日演示账单：先清空以验证首次生成路径
        jdbcTemplate.update("DELETE FROM bill_daily WHERE bill_date = ?", yesterday);

        scheduleService.generateDailyBills();

        String status = jdbcTemplate.queryForObject(
                "SELECT status FROM billing_job WHERE job_type='daily_bill' AND site_id=? AND period=?",
                String.class, siteId, yesterday.toString());
        assertEquals("success", status, "调度触发应产出 success 幂等任务");
        Integer billsAfterFirst = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bill_daily WHERE bill_date=?", Integer.class, yesterday);
        assertTrue(billsAfterFirst != null && billsAfterFirst >= 1, "账单应已生成");

        // 已有账单：再次触发跳过，不新增任务、不再生成新版本（含 superseded 行）
        scheduleService.generateDailyBills();
        Integer jobs = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM billing_job WHERE job_type='daily_bill' AND site_id=? AND period=?",
                Integer.class, siteId, yesterday.toString());
        assertEquals(1, jobs, "已有账单时调度不得新增任务");
        Integer billsAfterSecond = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bill_daily WHERE bill_date=?", Integer.class, yesterday);
        assertEquals(billsAfterFirst, billsAfterSecond, "已有账单时调度不得自动修订历史（不得生成新版本）");
    }

    /**
     * 月账单调度：上月全站点汇总，任务逐站点 success。
     *
     * <p>月账单完整性校验（assertDailyCoverage）要求整月已过的账期逐日连续覆盖，
     * 先为每个启用站点造上月全月日账单（仅维度列，金额走列默认 0）。</p>
     */
    @Test
    void monthlyScheduleAggregatesLastMonth() {
        String lastMonth = java.time.YearMonth.now().minusMonths(1).toString();
        java.time.LocalDate start = java.time.YearMonth.parse(lastMonth).atDay(1);
        int days = java.time.YearMonth.parse(lastMonth).lengthOfMonth();
        java.util.List<Long> siteIds = jdbcTemplate.queryForList(
                "SELECT id FROM site WHERE deleted=0 AND status=1", Long.class);
        for (Long siteId : siteIds) {
            for (int i = 0; i < days; i++) {
                jdbcTemplate.update(
                        "INSERT INTO bill_daily (site_id, bill_date) VALUES (?, ?) "
                                + "ON CONFLICT (site_id, bill_date) WHERE status = 'active' DO NOTHING",
                        siteId, start.plusDays(i));
            }
        }

        scheduleService.generateMonthlyBills();

        Integer successJobs = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM billing_job WHERE job_type='monthly_bill' AND period=? AND status='success'",
                Integer.class, lastMonth);
        assertNotNull(successJobs);
        assertEquals(siteIds.size(), successJobs, "每个启用站点应恰一个月账单任务");
    }

    private Long firstEnabledSiteId() {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM site WHERE deleted=0 AND status=1 ORDER BY id LIMIT 1", Long.class);
    }
}
