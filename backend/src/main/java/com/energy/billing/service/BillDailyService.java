package com.energy.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.billing.engine.BillingPeriodService;
import com.energy.billing.engine.TariffSnapshotService;
import com.energy.billing.engine.TariffVersionSnapshot;
import com.energy.billing.entity.BillDaily;
import com.energy.billing.entity.BillItem;
import com.energy.billing.entity.BillMonthly;
import com.energy.billing.mapper.BillDailyMapper;
import com.energy.billing.mapper.BillItemMapper;
import com.energy.billing.mapper.BillMonthlyMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;

/**
 * 日账单服务。
 *
 * <p>口径（2026-11-06 业务确认）：F1 日单只收电度费，{@code demandFee=0}、
 * {@code totalFee=energyFee}，当日最大功率仅作为观测值写入明细；月需量费由月账单
 * 按站点进线 15 分钟平均需量月最大值单独结算。F3 先完成计算与全部输入/金额校验，
 * 成功后才把旧有效单置 superseded 并插入新单；计算失败时旧单保持 active。</p>
 */
@Service
@RequiredArgsConstructor
public class BillDailyService {

    private final BillDailyMapper billDailyMapper;
    private final BillItemMapper billItemMapper;
    private final ITariffComputeService tariffComputeService;
    private final TariffSnapshotService tariffSnapshotService;
    private final BillingPeriodService periodService;
    private final BillMonthlyMapper billMonthlyMapper;

    /**
     * 生成某站点某日的日账单。
     *
     * @param siteId 站点ID
     * @param date   账单日期
     * @return 生成的日账单
     */
    @Transactional
    public BillDaily generate(Long siteId, LocalDate date) {
        return generate(siteId, date, BillTrace.direct());
    }

    /**
     * 生成日账单并记录溯源信息；已有有效账单时旧单置 superseded 保留，新单经 reversed_of 指向旧单。
     *
     * @param siteId 站点ID
     * @param date   账单日期
     * @param trace  溯源上下文（任务、轮次、触发人）
     * @return 生成的日账单
     */
    @Transactional
    public BillDaily generate(Long siteId, LocalDate date, BillTrace trace) {
        if (siteId == null || date == null) {
            throw new BusinessException("siteId 与 date 不能为空");
        }
        Long tenant = periodService.lockSite(siteId);
        if (periodService.isLocked(siteId, date)) {
            throw new BusinessException(409, "账期已封账，禁止重算日账单: " + date);
        }
        if (billMonthlyMapper.exists(new LambdaQueryWrapper<BillMonthly>()
                .eq(BillMonthly::getSiteId, siteId)
                .eq(BillMonthly::getBillMonth, YearMonth.from(date).toString()))) {
            throw new BusinessException(409, "本月已有月账单，禁止改写汇总所用的日账单: " + date);
        }
        // 快照接线：账单生成即锁定当日费率快照（幂等），后续费率变更不影响历史复算口径
        TariffVersionSnapshot snapshot = tariffSnapshotService.resolveSnapshot(siteId, date);
        // 已存在有效单：用于 reversed_of 链与并发条件更新（此时仍保持 active，供 compute 守卫读取）
        BillDaily exist = billDailyMapper.selectOne(new LambdaQueryWrapper<BillDaily>()
                .eq(BillDaily::getSiteId, siteId)
                .eq(BillDaily::getBillDate, date)
                .eq(BillDaily::getStatus, BillDaily.STATUS_ACTIVE));

        // F3：先完成计算与全部输入/金额校验；失败不触碰旧单（旧单保持 active、明细不变）
        TouComputeResult r = tariffComputeService.compute(siteId, date);

        BigDecimal kwh = bd(r.peakKwh()).add(bd(r.flatKwh())).add(bd(r.valleyKwh()));
        BigDecimal energyFee = r.energyFee() == null ? BigDecimal.ZERO : r.energyFee().setScale(2, RoundingMode.HALF_UP);
        // F1：日单只收电度费；需量费按月经进线 15 分钟需量单独结算，日单 demandFee 恒 0
        BigDecimal demandFee = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal total = energyFee;

        // F3：计算成功后才替换旧单；条件更新（仅当仍为 active）防并发重算互相覆盖
        if (exist != null) {
            int superseded = billDailyMapper.update(null, new LambdaUpdateWrapper<BillDaily>()
                    .eq(BillDaily::getId, exist.getId())
                    .eq(BillDaily::getStatus, BillDaily.STATUS_ACTIVE)
                    .set(BillDaily::getStatus, BillDaily.STATUS_SUPERSEDED));
            if (superseded == 0) {
                throw new BusinessException(409, "并发重算冲突: 站点 " + siteId + " " + date
                        + " 的有效日账单已被其他任务替换, 本轮放弃");
            }
        }

        BillDaily d = new BillDaily();
        d.setTenantId(tenant);
        d.setMeterScope(r.meterScope());
        d.setSiteId(siteId);
        d.setBillDate(date);
        d.setKwh(kwh);
        d.setPeakKwh(bd(r.peakKwh()));
        d.setFlatKwh(bd(r.flatKwh()));
        d.setValleyKwh(bd(r.valleyKwh()));
        d.setEnergyFee(energyFee);
        d.setDemandFee(demandFee);
        d.setTotalFee(total);
        d.setSnapshotId(snapshot == null ? null : snapshot.getId());
        d.setJobId(trace.jobId());
        d.setBillVersion(trace.billVersion());
        d.setStatus(BillDaily.STATUS_ACTIVE);
        d.setGeneratedBy(trace.operatorId());
        d.setGeneratedAt(LocalDateTime.now());
        if (exist != null) {
            d.setReversedOf(exist.getId());
            d.setReversalReason("重算 v" + trace.billVersion() + " 替代原单 " + exist.getId());
        }
        billDailyMapper.insert(d);

        // 明细：需量项只留观测值（金额 0），并提示按月单独结算，不新增 DB 列
        saveItem(d.getId(), "daily", "energy", "电度电费", energyFee, null);
        saveItem(d.getId(), "daily", "demand", "需量电费(日单不计/观测)", demandFee,
                String.format("{\"maxDemandKw\":%s,\"pricePerKw\":%s,\"billing\":\"observation-only\","
                                + "\"note\":\"需量费按月单独结算: 站点进线15分钟平均需量月最大值×月需量价\"}",
                        r.maxDemandKw(),
                        r.demandPricePerKw() == null ? TouComputeResult.DEFAULT_DEMAND_PRICE : r.demandPricePerKw()));
        return d;
    }

    private void saveItem(Long billId, String billType, String itemType, String name, BigDecimal amount, String detailJson) {
        BillItem it = new BillItem();
        it.setBillId(billId);
        it.setBillType(billType);
        it.setItemType(itemType);
        it.setItemName(name);
        it.setAmount(amount == null ? BigDecimal.ZERO : amount);
        it.setDetailJson(detailJson);
        billItemMapper.insert(it);
    }

    /**
     * 查询站点在 [start, end]（均含）内的全部活跃日账单（月账单指纹/对账用，非分页）。
     *
     * @param siteId 站点ID
     * @param start  起始日期（含）
     * @param end    结束日期（含）
     * @return 活跃日账单列表（按账期日升序）
     */
    public java.util.List<BillDaily> listActiveBetween(Long siteId, LocalDate start, LocalDate end) {
        return billDailyMapper.selectList(new LambdaQueryWrapper<BillDaily>()
                .eq(BillDaily::getSiteId, siteId)
                .eq(BillDaily::getStatus, BillDaily.STATUS_ACTIVE)
                .ge(BillDaily::getBillDate, start)
                .le(BillDaily::getBillDate, end)
                .orderByAsc(BillDaily::getBillDate));
    }

    /**
     * 站点某日是否已有有效日账单（定时调度防“历史修订”前置判定：已有账单不自动重算）。
     *
     * @param siteId 站点ID
     * @param date   账单日期
     * @return true = 已存在有效日账单
     */
    public boolean hasActiveBill(Long siteId, LocalDate date) {
        Long cnt = billDailyMapper.selectCount(new LambdaQueryWrapper<BillDaily>()
                .eq(BillDaily::getSiteId, siteId)
                .eq(BillDaily::getBillDate, date)
                .eq(BillDaily::getStatus, BillDaily.STATUS_ACTIVE));
        return cnt != null && cnt > 0;
    }

    /**
     * 分页查询日账单。
     *
     * @param siteId 站点ID
     * @param start  起始日期（含）
     * @param end    结束日期（含）
     * @param page   页码
     * @param size   每页大小
     * @return 分页结果
     */
    public Page<BillDaily> page(Long siteId, LocalDate start, LocalDate end, long page, long size) {
        TenantContext.assertSiteVisible(siteId);
        LambdaQueryWrapper<BillDaily> q = new LambdaQueryWrapper<BillDaily>()
                .eq(BillDaily::getStatus, BillDaily.STATUS_ACTIVE);
        if (siteId != null) {
            q.eq(BillDaily::getSiteId, siteId);
        } else {
            // 未指定站点时按可见集合过滤（null=超管不过滤）
            Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                q.in(BillDaily::getSiteId, visible.isEmpty() ? Set.of(-1L) : visible);
            }
        }
        if (start != null) {
            q.ge(BillDaily::getBillDate, start);
        }
        if (end != null) {
            q.le(BillDaily::getBillDate, end);
        }
        q.orderByDesc(BillDaily::getBillDate);
        return billDailyMapper.selectPage(new Page<>(page, size), q);
    }

    private static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
    }

}
