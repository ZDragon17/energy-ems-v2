package com.energy.integration;

import com.energy.billing.service.BillScheduleService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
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
        seedCompleteDailyReadings(siteId, yesterday);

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

    /**
     * 例行日账单调度测试必须自带计量边界，不能依赖演示种子的日期与真实当天相交。
     * 对目标站点全部有效电表写入日界前、整点和日界后的累计读数。
     */
    private void seedCompleteDailyReadings(Long siteId, LocalDate date) {
        List<String> meters = jdbcTemplate.queryForList("""
                SELECT di.sn FROM device_instance di
                JOIN product_template pt ON pt.id = di.product_id
                WHERE di.site_id = ? AND di.deleted = 0 AND pt.deleted = 0 AND pt.category = 'meter'
                ORDER BY di.sn
                """, String.class, siteId);
        if (meters.isEmpty()) {
            throw new IllegalStateException("调度测试站点没有有效电表: " + siteId);
        }
        LocalDateTime firstBoundary = date.minusDays(1).atStartOfDay();
        LocalDateTime nextDayStart = date.plusDays(1).atStartOfDay();
        // 复审：静态共享 PG 上其他走查夹具可能给同一演示电表写过同刻读数——
        // 先清本窗口再插网格，否则「同刻读数冲突」422 会污染调度断言
        jdbcTemplate.update(
                "DELETE FROM device_telemetry WHERE device_sn IN (SELECT sn FROM (" + """
                SELECT di.sn FROM device_instance di JOIN product_template pt ON pt.id = di.product_id
                WHERE di.site_id = ? AND di.deleted = 0 AND pt.deleted = 0 AND pt.category = 'meter'
                """ + ") m) AND time >= ? AND time <= ?",
                siteId, Timestamp.valueOf(firstBoundary), Timestamp.valueOf(nextDayStart));
        List<Object[]> rows = new ArrayList<>();
        for (String serial : meters) {
            long reading = 1000;
            for (LocalDateTime time = firstBoundary; !time.isAfter(nextDayStart); time = time.plusHours(1)) {
                if (!time.equals(firstBoundary)) {
                    reading += 10;
                }
                rows.add(new Object[]{Timestamp.valueOf(time), serial, "importKwh", BigDecimal.valueOf(reading)});
                rows.add(new Object[]{Timestamp.valueOf(time), serial, "activePower", new BigDecimal("42.5")});
            }
        }
        jdbcTemplate.batchUpdate(
                "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, ?, ?)", rows);
    }
}
