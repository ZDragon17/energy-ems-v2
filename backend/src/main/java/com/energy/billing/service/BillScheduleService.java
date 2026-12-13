package com.energy.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.site.entity.Site;
import com.energy.site.mapper.SiteMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import com.energy.common.observability.LogContext;

/**
 * 账单定时任务：每日生成前一日日账单，每月 1 日汇总上月月账单。
 *
 * <p>调度线程无登录上下文，{@link TenantContext} 的可见站点集合为 null（等价超管），
 * 因此这里逐站点显式设置租户 ID 再调 generate，保证账单行落对 tenant_id。</p>
 *
 * <p>可靠性：单站点失败只记 error 不中断，保证其余站点账单照常生成。
 * 执行入口统一走 {@link com.energy.billing.engine.BillingJobService} 幂等引擎：
 * 同 site+period+version 重复触发复用不重跑、并发恰执行一次、失败可重试。</p>
 *
 * <p>历史保护（2026-11-06）：例行调度只做<b>首次生成</b>；目标账期已有账单时跳过并汇总
 * 日志，不自动修订历史（现状是重算会 supersede/替换旧单）。修订只能由管理员显式触发
 * generate，且仍受账期锁与完整性检查约束。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BillScheduleService {

    /** 每日 00:30 生成前一日日账单（避开日报表等 0 点密集任务） */
    public static final String CRON_DAILY = "0 30 0 * * ?";

    /** 每月 1 日 01:00 汇总上月月账单（日账单 00:30 已全部生成完） */
    public static final String CRON_MONTHLY = "0 0 1 1 * ?";

    /** 每日 00:40 写入前一日日收益（日账单 00:30 之后、月汇总之前，收益构成接口当日有数） */
    public static final String CRON_DAILY_REVENUE = "0 40 0 * * ?";

    private final SiteMapper siteMapper;
    private final com.energy.billing.engine.BillingJobService billingJobService;
    private final BillDailyService billDailyService;
    private final BillMonthlyService billMonthlyService;

    /** 定时开关：测试/压测环境置 false 防误触发 */
    @Value("${energy.billing.schedule-enabled:true}")
    private boolean scheduleEnabled;

    /**
     * 每日 00:30：遍历全部启用站点生成前一日日账单。
     */
    @Scheduled(cron = CRON_DAILY)
    public void generateDailyBills() {
        if (!scheduleEnabled) {
            return;
        }
        // 口径：00:30 跑的是"昨天"一整天的账单（日账单按自然日结算）；
        // 固定 version=1 为例行生成，费率变更补算走 API 递增版本
        LocalDate yesterday = LocalDate.now().minusDays(1);
        int[] skipped = {0};
        runForAllSites("日账单", yesterday.toString(), site -> {
            if (billDailyService.hasActiveBill(site.getId(), yesterday)) {
                // 已有有效日账单：例行调度不修订历史
                skipped[0]++;
                log.info("BillSchedule[日账单 {}]: 站点 {} 已有有效日账单，跳过（不自动修订历史）",
                        yesterday, site.getId());
                return;
            }
            billingJobService.runDailyBill(site.getId(), yesterday, 1);
        }, skipped);
    }

    /**
     * 每月 1 日 01:00：遍历全部启用站点汇总上月月账单。
     *
     * <p>口径：汇总的是刚结束的完整自然月（now().minusMonths(1)）——
     * 若汇总"当月"，1 日凌晨只会聚合到 1 天数据且月内不再重跑。</p>
     */
    @Scheduled(cron = CRON_MONTHLY)
    public void generateMonthlyBills() {
        if (!scheduleEnabled) {
            return;
        }
        String lastMonth = YearMonth.now().minusMonths(1).toString();
        int[] skipped = {0};
        runForAllSites("月账单", lastMonth, site -> {
            if (billMonthlyService.hasMonthlyBill(site.getId(), lastMonth)) {
                // 已有月账单：例行调度不自动重汇总/替换（月单变更须走更正流程）
                skipped[0]++;
                log.info("BillSchedule[月账单 {}]: 站点 {} 已有月账单，跳过（不自动修订历史）",
                        lastMonth, site.getId());
                return;
            }
            billingJobService.runMonthlyBill(site.getId(), lastMonth, 1);
        }, skipped);
    }

    /**
     * 每日 00:40：遍历全部启用站点写入前一日日收益（revenue_daily）。
     *
     * <p>幂等：统一走 {@link BillingJobService#runDailyRevenue}（billing_job 表
     * daily_revenue 类型同 site+date+version 唯一，成功任务复用不重跑），
     * RevenueService.calculateDaily 内部另有先删后建兜底。</p>
     */
    @Scheduled(cron = CRON_DAILY_REVENUE)
    public void generateDailyRevenues() {
        if (!scheduleEnabled) {
            return;
        }
        // 口径：00:40 跑的是"昨天"一整天的收益（与日账单同一自然日切分）
        LocalDate yesterday = LocalDate.now().minusDays(1);
        runForAllSites("日收益", yesterday.toString(),
                site -> billingJobService.runDailyRevenue(site.getId(), yesterday, 1));
    }

    /** 逐站点执行账单生成的公共骨架：筛选站点、隔离异常、汇总结果。 */
    private void runForAllSites(String billType, String period, SiteBillGenerator generator) {
        runForAllSites(billType, period, generator, new int[]{0});
    }

    private void runForAllSites(String billType, String period, SiteBillGenerator generator, int[] skipped) {
        try (LogContext ignored = LogContext.task("billing.schedule")) {
            TenantContext.clear();
            List<Site> sites;
            try {
                sites = siteMapper.selectList(new LambdaQueryWrapper<Site>()
                        .eq(Site::getDeleted, 0).eq(Site::getStatus, 1));
            } catch (Exception e) {
                log.error("event=billing.schedule.query.failed billType={} period={}", billType, period, e);
                return;
            }
            int processed = 0;
            int failed = 0;
            for (Site site : sites) {
                try {
                    TenantContext.setTenantId(site.getTenantId());
                    if (site.getTenantId() != null) {
                        MDC.put("tenantId", site.getTenantId().toString());
                    }
                    generator.generate(site);
                    processed++;
                } catch (Exception e) {
                    failed++;
                    log.error("event=billing.schedule.site.failed billType={} period={} siteId={}",
                            billType, period, site.getId(), e);
                } finally {
                    TenantContext.clear();
                    MDC.remove("tenantId");
                }
            }
            log.info("event=billing.schedule.completed billType={} period={} success={} skipped={} failed={} total={}",
                    billType, period, processed - skipped[0], skipped[0], failed, sites.size());
        } finally {
            TenantContext.clear();
        }
    }

    /** 单站点账单生成动作的函数式抽象 */
    @FunctionalInterface
    private interface SiteBillGenerator {
        void generate(Site site);
    }
}
