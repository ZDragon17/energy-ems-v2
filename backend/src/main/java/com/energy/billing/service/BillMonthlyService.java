package com.energy.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.energy.billing.engine.BillingPeriodService;
import com.energy.billing.entity.BillDaily;
import com.energy.billing.entity.BillMonthly;
import com.energy.billing.export.BillMonthlyExcelRow;
import com.energy.billing.mapper.BillDailyMapper;
import com.energy.billing.mapper.BillMonthlyMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.engine.DemandCalculator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 月账单服务。
 *
 * <p>口径（2026-11-06 业务确认 F1）：</p>
 * <ul>
 *   <li>{@code energyFee = 当月有效日单电度费之和}；{@code demandFee = 一次合格月需量
 *       （站点进线 15 分钟平均需量月最大值）× 该月明确需量价}；{@code totalFee = 两者之和}。
 *       不再 SUM 日单需量费/总额（旧日单需量不参与）。</li>
 *   <li>只对已整月过去的自然月出正式月单；未完月 422 拒绝。</li>
 *   <li>历史保护：已有正式月单禁止静默删除替换（返 409，变更须走更正流程；
 *       月单版本链/审批属待确认契约 G2）。</li>
 *   <li>缺日补跑保持账期锁检查；严格计量下无数据日会整体失败，不静默产出未知量 0 日单。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BillMonthlyService {

    private final BillDailyMapper billDailyMapper;
    private final BillMonthlyMapper billMonthlyMapper;
    private final BillDailyService billDailyService;
    private final BillingPeriodService periodService;
    private final MonthlyDemandService monthlyDemandService;
    private final DemandCalculator demandCalculator;
    private final BillingMeterScope billingMeterScope;

    /**
     * 汇总某站点某月的日账单生成月账单。
     *
     * @param siteId 站点ID
     * @param yyyyMM 账期月 yyyy-MM
     * @return 月账单
     */
    @Transactional
    public BillMonthly generate(Long siteId, String yyyyMM) {
        if (siteId == null || yyyyMM == null || yyyyMM.isBlank()) {
            throw new BusinessException("siteId 与 yyyyMM 不能为空");
        }
        Long tenant = periodService.lockSite(siteId);
        YearMonth ym;
        try {
            ym = YearMonth.parse(yyyyMM);
        } catch (DateTimeParseException e) {
            throw new BusinessException("yyyyMM 格式应为 yyyy-MM");
        }
        // F1：正式月单只出已整月过去的自然月
        if (!ym.isBefore(YearMonth.from(LocalDate.now()))) {
            throw new BusinessException(422, "月账单汇总拒绝: " + yyyyMM
                    + " 尚未整月结束（当前 " + YearMonth.from(LocalDate.now()) + "），不出正式月单");
        }
        // 历史保护：已有正式月单禁止静默删除替换（版本链/更正流程待 G2 契约确认）
        BillMonthly exist = billMonthlyMapper.selectOne(new LambdaQueryWrapper<BillMonthly>()
                .eq(BillMonthly::getSiteId, siteId)
                .eq(BillMonthly::getBillMonth, yyyyMM));
        if (exist != null) {
            throw new BusinessException(409, "站点 " + siteId + " " + yyyyMM
                    + " 已有正式月账单 id=" + exist.getId() + "，禁止静默删除替换；"
                    + "变更须走更正流程（月单版本链/差异审批待契约确认）");
        }

        LocalDate start = ym.atDay(1);
        LocalDate end = ym.atEndOfMonth();
        if (periodService.isLocked(siteId, start, end)) {
            throw new BusinessException(409, "账期已封账，禁止生成月账单: " + ym);
        }

        List<BillDaily> list = billDailyMapper.selectList(new LambdaQueryWrapper<BillDaily>()
                .eq(BillDaily::getSiteId, siteId)
                .eq(BillDaily::getStatus, BillDaily.STATUS_ACTIVE)
                .ge(BillDaily::getBillDate, start)
                .le(BillDaily::getBillDate, end));

        // 缺日补跑：补齐完整月缺失日账单（保持账期锁检查；严格计量下无数据日整体失败）
        list = backfillMissingDailies(siteId, ym, list);

        assertDailyCoverage(siteId, ym, list);
        String meterScope = reconcileMeterScope(siteId, list, null);

        BigDecimal kwh = BigDecimal.ZERO;
        BigDecimal energy = BigDecimal.ZERO;
        List<LocalDate> zeroTelemetryDays = new ArrayList<>();
        for (BillDaily d : list) {
            kwh = kwh.add(nz(d.getKwh()));
            energy = energy.add(nz(d.getEnergyFee()));
            // 零电量日仍计入（真实零用电），留痕供对账甄别
            if (nz(d.getKwh()).signum() == 0) {
                zeroTelemetryDays.add(d.getBillDate());
            }
        }
        if (!zeroTelemetryDays.isEmpty()) {
            log.warn("月账单汇总含零电量日（请核对遥测/计量）: siteId={} {} 共 {} 天 {}",
                    siteId, yyyyMM, zeroTelemetryDays.size(), zeroTelemetryDays);
        }

        // F1：月需量只按一次合格月需量 × 明确月价计；不 SUM 日单需量，不把未知量当 0 当完整
        MonthlyDemandService.FormalDemand formal = monthlyDemandService.formalMonthlyDemand(siteId, ym);
        BigDecimal demandFee;
        if (formal == null) {
            demandFee = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            log.warn("月账单不出正式需量账（站点未配置已确认进线表）: siteId={} month={}", siteId, yyyyMM);
        } else {
            demandFee = demandCalculator.calculate(formal.maxDemandKw().doubleValue(),
                    formal.pricePerKw().doubleValue());
            log.info("月需量正式结算: siteId={} month={} maxDemandKw={} pricePerKw={} demandFee={}",
                    siteId, yyyyMM, formal.maxDemandKw(), formal.pricePerKw(), demandFee);
        }

        BigDecimal total = energy.add(demandFee).setScale(2, RoundingMode.HALF_UP);

        BillMonthly m = new BillMonthly();
        m.setTenantId(tenant);
        m.setSiteId(siteId);
        m.setBillMonth(yyyyMM);
        m.setMeterScope(meterScope);
        m.setKwh(kwh.setScale(2, RoundingMode.HALF_UP));
        m.setEnergyFee(energy.setScale(2, RoundingMode.HALF_UP));
        m.setDemandFee(demandFee);
        m.setTotalFee(total);
        m.setStatus("generated");
        billMonthlyMapper.insert(m);
        return m;
    }

    @Transactional
    public BillMonthly close(Long billId) {
        BillMonthly bill = requireOwnedBill(billMonthlyMapper.selectById(billId));
        periodService.lockSite(bill.getSiteId());
        bill = requireOwnedBill(billMonthlyMapper.lockById(billId));
        if (bill.getBillingPeriodId() != null) {
            return bill;
        }
        if (!"confirmed".equals(bill.getStatus()) && !"paid".equals(bill.getStatus())) {
            throw new BusinessException(409, "请先确认月账单，再封账");
        }
        YearMonth month = YearMonth.parse(bill.getBillMonth());
        if (!month.isBefore(YearMonth.now())) {
            throw new BusinessException(409, "只能封账已结束的自然月");
        }
        List<BillDaily> days = billDailyService.listActiveBetween(bill.getSiteId(), month.atDay(1), month.atEndOfMonth());
        assertDailyCoverage(bill.getSiteId(), month, days);
        reconcileMeterScope(bill.getSiteId(), days, bill.getMeterScope());
        BigDecimal kwh = days.stream().map(BillDaily::getKwh).map(BillMonthlyService::nz)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal energyFee = days.stream().map(BillDaily::getEnergyFee).map(BillMonthlyService::nz)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (kwh.compareTo(nz(bill.getKwh())) != 0 || energyFee.compareTo(nz(bill.getEnergyFee())) != 0
                || energyFee.add(nz(bill.getDemandFee())).compareTo(nz(bill.getTotalFee())) != 0) {
            throw new BusinessException(409, "月账单与有效日账单对账不一致，禁止封账");
        }
        Long periodId = periodService.lockMonth(bill.getSiteId(), month).getId();
        int changed = billMonthlyMapper.update(null, new LambdaUpdateWrapper<BillMonthly>()
                .eq(BillMonthly::getId, billId)
                .isNull(BillMonthly::getBillingPeriodId)
                .set(BillMonthly::getBillingPeriodId, periodId));
        if (changed != 1) {
            throw new BusinessException(409, "月账单已变化，请刷新后重试");
        }
        return requireOwnedBill(billMonthlyMapper.selectById(billId));
    }

    private BillMonthly requireOwnedBill(BillMonthly bill) {
        if (bill == null || (!TenantContext.isCrossTenant()
                && !Objects.equals(TenantContext.getTenantId(), bill.getTenantId()))) {
            throw new BusinessException(404, "月账单不存在");
        }
        TenantContext.assertSiteVisible(bill.getSiteId());
        return bill;
    }

    private String reconcileMeterScope(Long siteId, List<BillDaily> days, String recordedScope) {
        BillingMeterScope.Scope current = recordedScope == null ? billingMeterScope.resolve(siteId) : null;
        String expected = current == null ? recordedScope : current.snapshot();
        boolean allRecorded = true;
        for (BillDaily day : days) {
            String scope = day.getMeterScope();
            allRecorded &= scope != null;
            boolean valid = scope == null ? current != null && current.legacyUnambiguous() : expected.equals(scope);
            if (!valid) {
                throw new BusinessException(422, "日账单 " + day.getBillDate()
                        + " 的计量范围未确认或与月账单口径不一致：站点存在多块活跃电表且未配置进线表"
                        + "（energy.billing.metering.meters-by-site）。如需对历史月份出账，"
                        + "请先配置进线表后对该月日账单重算（billVersion+1）以确认计量范围");
            }
        }
        return allRecorded ? expected : null;
    }

    /**
     * 缺日账单自动补跑（幂等）：完整月内没有日账单的日期逐日生成。
     *
     * <p>整月已在站点事务锁内检查账期。单日失败整体回滚，避免半补齐状态。</p>
     */
    private List<BillDaily> backfillMissingDailies(Long siteId, YearMonth ym, List<BillDaily> existing) {
        LocalDate monthStart = ym.atDay(1);
        LocalDate requiredEnd = ym.atEndOfMonth();
        java.util.Set<LocalDate> have = existing.stream().map(BillDaily::getBillDate)
                .collect(java.util.stream.Collectors.toSet());
        int backfilled = 0;
        for (LocalDate d = monthStart; !d.isAfter(requiredEnd); d = d.plusDays(1)) {
            if (have.contains(d)) {
                continue;
            }
            billDailyService.generate(siteId, d);
            backfilled++;
        }
        if (backfilled > 0) {
            log.info("月账单汇总前自动补跑缺失日账单: siteId={} {} 补 {} 天", siteId, ym, backfilled);
            return billDailyMapper.selectList(new LambdaQueryWrapper<BillDaily>()
                    .eq(BillDaily::getSiteId, siteId)
                    .eq(BillDaily::getStatus, BillDaily.STATUS_ACTIVE)
                    .ge(BillDaily::getBillDate, monthStart)
                    .le(BillDaily::getBillDate, ym.atEndOfMonth()));
        }
        return existing;
    }

    /**
     * 月账单完整性检查：完整自然月必须逐日连续覆盖（缺日/重复直接拒绝汇总）。
     */
    private void assertDailyCoverage(Long siteId, YearMonth ym, List<BillDaily> dailies) {
        if (dailies.isEmpty()) {
            throw new BusinessException(409, "月账单汇总拒绝: 站点 " + siteId + " 在 " + ym + " 无任何日账单");
        }
        LocalDate monthStart = ym.atDay(1);
        LocalDate monthEnd = ym.atEndOfMonth();

        List<LocalDate> dates = dailies.stream().map(BillDaily::getBillDate).sorted().toList();
        LocalDate first = dates.get(0);
        LocalDate last = dates.get(dates.size() - 1);

        if (first.isAfter(monthStart)) {
            throw new BusinessException(409, "月账单汇总拒绝: " + ym + " 缺 " + monthStart
                    + " 起的日账单（首张为 " + first + "），请先补齐日账单");
        }
        // 逐日连续性检查（含重复检测）
        LocalDate expect = first;
        for (LocalDate d : dates) {
            if (d.isBefore(expect)) {
                throw new BusinessException(409, "月账单汇总拒绝: " + ym + " 存在重复日账单 " + d);
            }
            if (d.isAfter(expect)) {
                throw new BusinessException(409, "月账单汇总拒绝: " + ym + " 日账单存在缺口（" + expect
                        + " 缺失，发现 " + d + "），请先补齐日账单");
            }
            expect = d.plusDays(1);
        }
        if (last.isBefore(monthEnd)) {
            throw new BusinessException(409, "月账单汇总拒绝: " + ym + " 日账单只到 " + last
                    + "，未覆盖到 " + monthEnd);
        }
    }

    /**
     * 站点某月是否已有月账单（定时调度防“历史修订”前置判定）。
     *
     * @param siteId 站点ID
     * @param yyyyMM 账期月
     * @return true = 已存在月账单
     */
    public boolean hasMonthlyBill(Long siteId, String yyyyMM) {
        Long cnt = billMonthlyMapper.selectCount(new LambdaQueryWrapper<BillMonthly>()
                .eq(BillMonthly::getSiteId, siteId)
                .eq(BillMonthly::getBillMonth, yyyyMM));
        return cnt != null && cnt > 0;
    }

    /**
     * 查询某站点某年的月账单列表。
     *
     * @param siteId 站点ID
     * @param year   年份（yyyy）
     * @return 月账单列表
     */
    public List<BillMonthly> list(Long siteId, Integer year) {
        TenantContext.assertSiteVisible(siteId);
        LambdaQueryWrapper<BillMonthly> q = new LambdaQueryWrapper<>();
        if (siteId != null) {
            q.eq(BillMonthly::getSiteId, siteId);
        } else {
            // 未指定站点时按可见集合过滤（null=超管不过滤）
            java.util.Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                q.in(BillMonthly::getSiteId, visible.isEmpty() ? java.util.Set.of(-1L) : visible);
            }
        }
        if (year != null) {
            q.likeRight(BillMonthly::getBillMonth, String.format("%04d-", year));
        }
        q.orderByDesc(BillMonthly::getBillMonth);
        return billMonthlyMapper.selectList(q);
    }

    /**
     * 只取<b>最新账期</b>的月账单行（可见性口径与 {@link #list} 完全一致）。
     *
     * <p>收益构成卡片只用最新账期：此前拉全史后内存过滤，月账单随年累积线性无界
     * （站点数 × 12 行/年）。两段查询：先取最新账期一行，再按该账期取同口径全部行。</p>
     *
     * @param siteId 站点ID（可空=全部可见站点）
     * @return 最新账期的月账单行（无账单返回空列表）
     */
    public List<BillMonthly> latestMonthRows(Long siteId) {
        LambdaQueryWrapper<BillMonthly> top = new LambdaQueryWrapper<>();
        applySiteScope(top, siteId);
        top.orderByDesc(BillMonthly::getBillMonth).last("LIMIT 1");
        BillMonthly first = billMonthlyMapper.selectOne(top);
        if (first == null) {
            return List.of();
        }
        LambdaQueryWrapper<BillMonthly> q2 = new LambdaQueryWrapper<>();
        applySiteScope(q2, siteId);
        q2.eq(BillMonthly::getBillMonth, first.getBillMonth());
        return billMonthlyMapper.selectList(q2);
    }

    /** 站点范围口径（与 list 一致）：指定站点精确过滤；未指定按可见集合，超管不过滤 */
    private void applySiteScope(LambdaQueryWrapper<BillMonthly> q, Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        if (siteId != null) {
            q.eq(BillMonthly::getSiteId, siteId);
            return;
        }
        java.util.Set<Long> visible = TenantContext.getVisibleSiteIds();
        if (visible != null) {
            q.in(BillMonthly::getSiteId, visible.isEmpty() ? java.util.Set.of(-1L) : visible);
        }
    }

    /**
     * 构造 EasyExcel 行模型。
     *
     * @param siteId 站点ID
     * @param year   年份（可空）
     * @return 行列表
     */
    public List<BillMonthlyExcelRow> excelRows(Long siteId, Integer year) {
        return excelRows(siteId, year, null);
    }

    /**
     * 构造 EasyExcel 行模型（支持精确账期导出）。
     *
     * <p>{@code yyyyMM} 给定时按 {@code billMonth} 精确匹配导出单月；与 {@code year}
     * 同给时两者必须一致（如 year=2026 + yyyyMM=2026-05），冲突 400 拒绝——
     * 避免「导 2026 年却只有 5 月」的口径歧义。格式须为 yyyy-MM。</p>
     *
     * @param siteId 站点ID（可空=全部可见站点）
     * @param year   年份（可空）
     * @param yyyyMM 精确账期（可空；yyyy-MM）
     * @return 行列表
     */
    public List<BillMonthlyExcelRow> excelRows(Long siteId, Integer year, String yyyyMM) {
        LambdaQueryWrapper<BillMonthly> q = new LambdaQueryWrapper<>();
        TenantContext.assertSiteVisible(siteId);
        if (siteId != null) {
            q.eq(BillMonthly::getSiteId, siteId);
        } else {
            java.util.Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                q.in(BillMonthly::getSiteId, visible.isEmpty() ? java.util.Set.of(-1L) : visible);
            }
        }
        if (yyyyMM != null && !yyyyMM.isBlank()) {
            YearMonth ym;
            try {
                ym = YearMonth.parse(yyyyMM.trim());
            } catch (DateTimeParseException e) {
                throw new BusinessException(400, "账期格式应为 yyyy-MM: " + yyyyMM);
            }
            if (year != null && year != ym.getYear()) {
                throw new BusinessException(400, "year=" + year + " 与账期 " + ym.getYear()
                        + " 不一致，请只传其一或保持一致");
            }
            q.eq(BillMonthly::getBillMonth, yyyyMM.trim());
        } else if (year != null) {
            q.likeRight(BillMonthly::getBillMonth, String.format("%04d-", year));
        }
        q.orderByDesc(BillMonthly::getBillMonth);
        List<BillMonthly> list = billMonthlyMapper.selectList(q);
        List<BillMonthlyExcelRow> rows = new ArrayList<>(list.size());
        for (BillMonthly m : list) {
            BillMonthlyExcelRow row = new BillMonthlyExcelRow();
            row.setSiteId(m.getSiteId());
            row.setBillMonth(m.getBillMonth());
            row.setKwh(m.getKwh());
            row.setEnergyFee(m.getEnergyFee());
            row.setDemandFee(m.getDemandFee());
            row.setTotalFee(m.getTotalFee());
            row.setStatus(m.getStatus());
            // 复审 W4-09：离线财务对账需要结算电表口径（页面已展示，导出补齐）
            row.setMeterScope(m.getMeterScope());
            rows.add(row);
        }
        return rows;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

}
