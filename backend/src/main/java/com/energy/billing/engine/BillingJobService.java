package com.energy.billing.engine;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.energy.billing.engine.mapper.BillingJobMapper;
import com.energy.billing.service.BillDailyService;
import com.energy.billing.service.BillMonthlyService;
import com.energy.common.exception.BusinessException;
import com.energy.revenue.service.RevenueService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.function.Supplier;

/**
 * 幂等补算框架（M3.1）：同 siteId+period+version 重复触发零重复执行。
 *
 * <p>并发安全靠 billing_job 的唯一 job_id + 乐观锁抢占：
 * 首个事务 INSERT 成功并 CAS 到 running；并发触发者看到已存在记录
 * 直接短路返回（不等待、不重复执行）。失败可 retry（retry_count+1），
 * 费率变更补算显式递增 billVersion 生成新 job_id。</p>
 *
 * <p>事务语义：job 记录状态迁移走短事务（TransactionTemplate），实际计费动作
 * 在事务外执行——原 @Transactional 整包包裹下，同类自调用使注解失效且
 * executor 内的长事务会扩大锁窗口。</p>
 *
 * <p>Seata/分布式锁不引入：单体部署下 DB 唯一约束 + 乐观锁即足够，
 * Redisson 在无多实例场景是纯负担（YAGNI，PLAN 风险表的红线是
 * 「补算零重复」，本实现以约束保证）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BillingJobService {

    /** running 状态超过该分钟数视为执行者崩溃残留，可被抢占接管 */
    private static final int STALE_RUNNING_MINUTES = 15;

    private final BillingJobMapper jobMapper;
    private final BillDailyService billDailyService;
    private final BillMonthlyService billMonthlyService;
    private final RevenueService revenueService;
    private final BillingPeriodService periodService;
    private final TransactionTemplate transactionTemplate;
    private final com.energy.common.observability.BusinessMetrics metrics;

    /**
     * 日账单任务（带账期锁校验：locked 账期禁止补算）。
     *
     * @param siteId 站点
     * @param date   账单日
     * @param billVersion 补算轮次
     * @return 任务记录
     */
    public BillingJobRecord runDailyBill(Long siteId, LocalDate date, int billVersion) {
        // 站点授权前置（复核 R12）：幂等复用路径（已 success 任务直接返回金额摘要）
        // 不经过 executor 内的权限检查，必须在入口统一收口
        com.energy.common.context.TenantContext.assertSiteVisible(siteId);
        if (periodService.isLocked(siteId, date)) {
            throw new BusinessException(409, "账期已锁定, 禁止补算: site=" + siteId + " date=" + date);
        }
        String jobId = "daily_bill:" + siteId + ":" + date + ":" + billVersion;
        var trace = new com.energy.billing.service.BillTrace(jobId, billVersion,
                com.energy.common.context.TenantContext.getUserId());
        return executeIdempotent("daily_bill", siteId, date.toString(), billVersion, () -> {
            var bill = billDailyService.generate(siteId, date, trace);
            return "total=" + bill.getTotalFee();
        });
    }

    /**
     * 执行（或复用已完成的）计费任务。
     *
     * @param jobType     daily_bill / monthly_bill / daily_revenue
     * @param siteId      站点
     * @param period      日期或月份字符串
     * @param billVersion 补算轮次（正常=1，费率变更重算递增）
     * @param executor    实际计费动作，返回结果摘要
     * @return 任务记录（含结果）
     */
    public BillingJobRecord executeIdempotent(String jobType, Long siteId, String period,
                                              int billVersion, Supplier<String> executor) {
        String jobId = jobType + ":" + siteId + ":" + period + ":" + billVersion;

        // 短事务阶段1：占用判定（成功任务复用返回 null 标记）
        BillingJobRecord claimed = transactionTemplate.execute(tx ->
                claim(jobId, jobType, siteId, period, billVersion));
        if (claimed == null) {
            // 幂等命中：已完成任务直接复用（R07 监控：复用也是一次任务执行，
            // 此前该路径无任何指标——复用逻辑异常（如永远命中旧结果而不重算）
            // 在监控侧完全无信号；单列 idempotent-hit 标签供告警区分）
            metrics.billingJob(jobType, "idempotent-hit");
            return jobMapper.selectOne(
                    new LambdaQueryWrapper<BillingJobRecord>().eq(BillingJobRecord::getJobId, jobId));
        }

        // 事务外执行实际计费（BillDailyService.generate 等自带事务）
        try {
            String snippet = executor.get();
            claimed.setStatus("success");
            claimed.setResultSnippet(snippet);
            claimed.setErrorMsg(null);
            metrics.billingJob(jobType, "success");
        } catch (Exception e) {
            claimed.setStatus("failed");
            claimed.setErrorMsg(e.getMessage());
            // 失败计数（R07 监控告警输入）：此前计费失败仅落日志，Prometheus 侧无信号
            metrics.billingJob(jobType, "failed");
            log.error("billing job failed: {}", jobId, e);
        }

        // 短事务阶段2：终态落库（CAS 护栏：仅当仍持有本轮认领即 lock_version 未被
        // stale 接管推进时才写终态；0 行更新 = 已被其他执行者接管，丢弃结果，
        // 防止长任务执行者的过期终态覆盖接管者的记录）
        Integer updated = transactionTemplate.execute(tx -> jobMapper.update(null,
                new LambdaUpdateWrapper<BillingJobRecord>()
                        .eq(BillingJobRecord::getId, claimed.getId())
                        .eq(BillingJobRecord::getLockVersion, claimed.getLockVersion())
                        .eq(BillingJobRecord::getStatus, "running")
                        .set(BillingJobRecord::getStatus, claimed.getStatus())
                        .set(BillingJobRecord::getResultSnippet, claimed.getResultSnippet())
                        .set(BillingJobRecord::getErrorMsg, claimed.getErrorMsg())
                        .set(BillingJobRecord::getLockVersion, claimed.getLockVersion() + 1)
                        .set(BillingJobRecord::getUpdateTime, LocalDateTime.now())));
        if (updated == null || updated == 0) {
            log.warn("billing job result discarded (已被 stale 接管): {}", jobId);
            throw new BusinessException(409, "任务已被其他执行者接管, 本轮结果丢弃: " + jobId);
        }
        if ("failed".equals(claimed.getStatus())) {
            // 422（可预期的业务拒绝）：无生效费率方案、计量不完整等是数据/配置状态问题，
            // 不是系统故障——500 会让前端按「系统内部错误」提示，掩盖真正原因。
            // 文案把原始拒绝原因放在前面（运营人员看的是缺什么，不是 jobId）。
            String reason = claimed.getErrorMsg() == null ? "" : claimed.getErrorMsg();
            throw new BusinessException(422, "计费未完成：" + reason + "（任务 " + jobId + "）");
        }
        return claimed;
    }

    /**
     * 任务占用：成功任务复用（返回 null）；failed/新建/接管 running → 标记 running 并返回记录。
     */
    private BillingJobRecord claim(String jobId, String jobType, Long siteId,
                                   String period, int billVersion) {
        BillingJobRecord existing = jobMapper.selectOne(
                new LambdaQueryWrapper<BillingJobRecord>().eq(BillingJobRecord::getJobId, jobId));
        if (existing != null) {
            if ("success".equals(existing.getStatus())) {
                return null; // 幂等命中
            }
            if ("running".equals(existing.getStatus())) {
                boolean stale = existing.getUpdateTime() == null
                        || existing.getUpdateTime().isBefore(LocalDateTime.now().minusMinutes(STALE_RUNNING_MINUTES));
                if (!stale) {
                    throw new BusinessException(409, "任务执行中: " + jobId);
                }
                // 崩溃残留（>15min 未更新）→ 乐观锁抢占接管：直接置 running 并刷新
                // updateTime（复审 P1-1：不落 pending——中间态会绕过 running 防重入闸，
                // 并发触发者见 pending 落进重试路径造成双执行）
                boolean took = jobMapper.update(null, new LambdaUpdateWrapper<BillingJobRecord>()
                        .eq(BillingJobRecord::getId, existing.getId())
                        .eq(BillingJobRecord::getLockVersion, existing.getLockVersion())
                        .eq(BillingJobRecord::getStatus, "running")
                        .set(BillingJobRecord::getStatus, "running")
                        .set(BillingJobRecord::getUpdateTime, LocalDateTime.now())
                        .set(BillingJobRecord::getLockVersion, existing.getLockVersion() + 1)) > 0;
                if (!took) {
                    throw new BusinessException(409, "任务执行中: " + jobId);
                }
                existing.setStatus("running");
                existing.setUpdateTime(LocalDateTime.now());
                existing.setLockVersion(existing.getLockVersion() + 1);
                return existing;
            }
            // failed → 重试：清错误，走新执行路径
        }

        // failed 复用重试必须 CAS 抢占（与 stale 接管同款）：并发触发者同读 failed 行时
        // 只允许一方置 running 执行，另一方报「任务执行中」（复审验证轮 P2）
        boolean reusingFailed = existing != null;

        BillingJobRecord job = existing != null ? existing : new BillingJobRecord();
        if (existing != null) {
            // failed 复用行重试也要累计次数（此前只在新建分支累计，审计失真）
            job.setRetryCount(job.getRetryCount() == null ? 1 : job.getRetryCount() + 1);
        }
        if (job.getId() == null) {
            job.setJobId(jobId);
            job.setJobType(jobType);
            job.setSiteId(siteId);
            job.setPeriod(period);
            job.setBillVersion(billVersion);
            job.setTenantId(currentTenantId());
            // 触发人留痕：定时任务无登录上下文为 null
            job.setOperatorId(com.energy.common.context.TenantContext.getUserId());
            job.setRetryCount(existing == null ? 0
                    : (existing.getRetryCount() == null ? 0 : existing.getRetryCount() + 1));
            job.setLockVersion(existing == null || existing.getLockVersion() == null ? 0 : existing.getLockVersion());
            job.setCreateTime(LocalDateTime.now());
            try {
                jobMapper.insert(job);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                // 并发插入竞争：PG 约束冲突后本事务已 aborted，无法再读，
                // 直接判并发冲突；对方完成后重试会走幂等命中路径
                throw new BusinessException(409, "并发触发，任务已被其他执行者占用: " + jobId);
            }
        }

        job.setStatus("running");
        job.setLockVersion(job.getLockVersion() + 1);
        job.setUpdateTime(LocalDateTime.now());
        if (reusingFailed) {
            boolean took = jobMapper.update(null, new LambdaUpdateWrapper<BillingJobRecord>()
                    .eq(BillingJobRecord::getId, job.getId())
                    .eq(BillingJobRecord::getLockVersion, job.getLockVersion() - 1)
                    .eq(BillingJobRecord::getStatus, "failed")
                    .set(BillingJobRecord::getStatus, "running")
                    .set(BillingJobRecord::getUpdateTime, job.getUpdateTime())
                    .set(BillingJobRecord::getLockVersion, job.getLockVersion())
                    .set(BillingJobRecord::getRetryCount, job.getRetryCount())) > 0;
            if (!took) {
                throw new BusinessException(409, "任务执行中: " + jobId);
            }
        } else {
            jobMapper.updateById(job);
        }
        return job;
    }

    /**
     * 日收益任务（标准封装）。
     *
     * @param siteId 站点
     * @param date   收益日
     * @param billVersion 补算轮次
     * @return 任务记录
     */
    public BillingJobRecord runDailyRevenue(Long siteId, LocalDate date, int billVersion) {
        return executeIdempotent("daily_revenue", siteId, date.toString(), billVersion, () -> {
            var r = revenueService.calculateDaily(siteId, date);
            return "total=" + r.getTotal();
        });
    }

    /**
     * 月账单任务（定时调度与手动补算共用入口）。
     *
     * <p>月账期锁按日粒度兜底：月汇总前该月各日账期若已锁定，
     * 汇总数据本身不再变化，故月任务不再重复校验日锁。</p>
     *
     * <p>幂等口径（P1 修复）：billVersion=1 的裸幂等会让「提前生成的月账单」永久
     * 挡住后续调度——11-15 手动生成 11 月账单（只含 1-14 日），12-01 定时跑同
     * site+month+version=1 幂等命中直接复用，15-30 日金额静默缺失；日账单费率重算
     * 升版后月账单也复用旧金额。现按「日账单指纹」判定：指纹（活跃日账单集合的
     * 日期+轮次+金额）未变 → 幂等复用；变了/历史记录无指纹 → 自动 version+1 重汇总，
     * 结果摘要记 fp= 供下轮比对。</p>
     *
     * @param siteId 站点
     * @param month  账单月（yyyy-MM）
     * @param billVersion 补算轮次（传 1 = 自动判定；显式传 &gt;1 = 强制重算）
     * @return 任务记录
     */
    public BillingJobRecord runMonthlyBill(Long siteId, String month, int billVersion) {
        // 月份合法性前置（R130 实证）：DTO @Pattern 只验形态不验范围，"2026-13" 会穿过
        // resolveMonthlyVersion → monthlyDailyFingerprint 的裸 YearMonth.parse 炸 500
        try {
            java.time.YearMonth.parse(month);
        } catch (Exception e) {
            throw new BusinessException(400, "账期月非法（须 yyyy-MM 且月份 01-12）: " + month);
        }
        // 站点授权前置（复核 R12）：同 runDailyBill，幂等复用不经过 executor 内权限检查
        com.energy.common.context.TenantContext.assertSiteVisible(siteId);
        // 有界重试（P1 竞态修复）：月汇总与日账单重算/补日交错时，generate 读到的日账单
        // 状态与执行后的真实状态可能不一致——旧实现只记执行后 fp，会把「旧金额 + 新指纹」
        // 幂等锁死永不自愈。现比对 pre/post 指纹：不一致即日账单在汇总期间变化，自动
        // version+1 重跑（≤3 次；重跑期间日账单稳定后必然收敛）。
        BillingJobRecord last = null;
        int maxAttempts = billVersion > 1 ? 1 : 3;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            int effective;
            if (billVersion > 1) {
                effective = billVersion;
            } else if (attempt == 1) {
                effective = resolveMonthlyVersion(siteId, month, 1);
            } else {
                // 重试轮强制「最新成功版本 + 1」：resolveMonthlyVersion 会把 fp 一致的错误账单
                // 判为可复用（幂等命中），重试必须绕过幂等真正重算
                effective = latestVersion("monthly_bill", siteId, month) + 1;
            }
            String preFp = monthlyDailyFingerprint(siteId, month);
            // 月内日账单不齐时 generate 会先补跑缺日，执行前后指纹必然不同——这不是竞态，
            // 不能据此重试（重试轮会撞上第 1 轮刚落库的月账单而 422）；此时只比对 摘要指纹 vs 当前指纹
            boolean dailiesComplete = billDailyService.listActiveBetween(siteId,
                    YearMonth.parse(month).atDay(1), YearMonth.parse(month).atEndOfMonth()).size()
                    >= YearMonth.parse(month).lengthOfMonth();
            last = executeIdempotent("monthly_bill", siteId, month, effective, () -> {
                var bill = billMonthlyService.generate(siteId, month);
                // 指纹取执行后状态（月账单实际依据的日账单集合）：generate 内部的缺日补跑
                // 会改变日账单集合，取执行前状态会让首次与二次指纹必然不同、永不幂等
                return "fp=" + monthlyDailyFingerprint(siteId, month) + ";total=" + bill.getTotalFee();
            });
            String nowFp = monthlyDailyFingerprint(siteId, month);
            String storedFp = extractFp(last.getResultSnippet());
            if ((!dailiesComplete || nowFp.equals(preFp)) && nowFp.equals(storedFp)) {
                // 执行前后日账单稳定且与摘要一致 → 月账单与日账单明细对齐
                return last;
            }
            if (attempt < maxAttempts) {
                log.warn("monthly bill raced with daily changes, auto version+1 retry: "
                                + "site={} month={} attempt={} preFp={} postFp={} storedFp={}",
                        siteId, month, attempt, preFp, nowFp, storedFp);
            }
        }
        // 重试耗尽（日账单高频变化）：落库的 fp 与摘要不一致，下次触发 resolveMonthlyVersion
        // 会判不匹配自动升版自愈；此处不再抛错以免调度失败告警噪音
        log.warn("monthly bill fingerprint unsettled after {} attempts, next trigger will self-heal: site={} month={}",
                maxAttempts, siteId, month);
        return last;
    }

    /** 从结果摘要提取 fp= 段（历史记录无指纹返回 null，判不匹配走升级重算） */
    private static String extractFp(String resultSnippet) {
        if (resultSnippet == null || !resultSnippet.startsWith("fp=")) {
            return null;
        }
        int end = resultSnippet.indexOf(';');
        return end < 0 ? resultSnippet.substring(3) : resultSnippet.substring(3, end);
    }

    /**
     * 解析本次月账单应使用的轮次：最新成功记录的指纹与当前日账单状态一致则复用其轮次
     * （幂等），不一致（含历史记录无指纹）则递增。
     *
     * @param siteId      站点
     * @param month       账单月
     * @param defaultVersion 基准轮次（通常 1）
     * @return 实际执行轮次
     */
    private int resolveMonthlyVersion(Long siteId, String month, int defaultVersion) {
        BillingJobRecord top = jobMapper.selectOne(
                new LambdaQueryWrapper<BillingJobRecord>()
                        .eq(BillingJobRecord::getJobType, "monthly_bill")
                        .eq(BillingJobRecord::getSiteId, siteId)
                        .eq(BillingJobRecord::getPeriod, month)
                        .eq(BillingJobRecord::getStatus, "success")
                        .orderByDesc(BillingJobRecord::getBillVersion)
                        .last("LIMIT 1"));
        if (top == null) {
            return defaultVersion;
        }
        String currentFp = monthlyDailyFingerprint(siteId, month);
        String storedFp = extractFp(top.getResultSnippet());
        // 指纹一致 → 复用（后续 executeIdempotent 幂等命中）；不一致/无指纹（历史记录）→ 轮次+1 重汇总
        return currentFp.equals(storedFp) ? top.getBillVersion() : top.getBillVersion() + 1;
    }

    /**
     * 月内活跃日账单的汇总指纹（日期+轮次+金额，排序后哈希）。
     *
     * @param siteId 站点
     * @param month  账单月 yyyy-MM
     * @return 16 位十六进制指纹
     */
    private String monthlyDailyFingerprint(Long siteId, String month) {
        YearMonth ym = YearMonth.parse(month);
        List<com.energy.billing.entity.BillDaily> bills = billDailyService.listActiveBetween(
                siteId, ym.atDay(1), ym.atEndOfMonth());
        StringBuilder sb = new StringBuilder();
        bills.stream()
                .sorted(java.util.Comparator.comparing(com.energy.billing.entity.BillDaily::getBillDate))
                .forEach(d -> sb.append(d.getBillDate()).append(':')
                        .append(d.getBillVersion()).append(':')
                        .append(d.getTotalFee()).append('|'));
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", hash[i]));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            return String.valueOf(sb.hashCode());
        }
    }

    /**
     * 当前最大轮次（费率变更补算从这之上递增）。
     *
     * @param jobType 任务类型
     * @param siteId  站点
     * @param period  账期
     * @return 最大 billVersion；无记录 0
     */
    public int latestVersion(String jobType, Long siteId, String period) {
        BillingJobRecord top = jobMapper.selectOne(
                new LambdaQueryWrapper<BillingJobRecord>()
                        .eq(BillingJobRecord::getJobType, jobType)
                        .eq(BillingJobRecord::getSiteId, siteId)
                        .eq(BillingJobRecord::getPeriod, period)
                        .orderByDesc(BillingJobRecord::getBillVersion)
                        .last("LIMIT 1"));
        return top == null ? 0 : top.getBillVersion();
    }

    /** 金额格式化辅助（结果摘要用） */
    public static String money(BigDecimal v) {
        return v == null ? "0.00" : v.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    /** 当前租户（定时调度等无登录上下文时兜底默认租户，与 ManualMeterService 等同口径） */
    private static Long currentTenantId() {
        Long t = com.energy.common.context.TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
