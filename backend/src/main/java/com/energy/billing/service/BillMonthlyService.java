package com.energy.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.billing.entity.BillDaily;
import com.energy.billing.entity.BillMonthly;
import com.energy.billing.export.BillMonthlyExcelRow;
import com.energy.billing.mapper.BillDailyMapper;
import com.energy.billing.mapper.BillMonthlyMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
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

/**
 * 月账单服务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BillMonthlyService {

    private final BillDailyMapper billDailyMapper;
    private final BillMonthlyMapper billMonthlyMapper;
    private final BillDailyService billDailyService;

    /**
     * 汇总某站点某月的日账单生成月账单。
     *
     * @param siteId  站点ID
     * @param yyyyMM  月份 yyyy-MM
     * @return 月账单
     */
    @Transactional
    public BillMonthly generate(Long siteId, String yyyyMM) {
        if (siteId == null || yyyyMM == null || yyyyMM.isBlank()) {
            throw new BusinessException("siteId 与 yyyyMM 不能为空");
        }
        TenantContext.assertSiteVisible(siteId);
        YearMonth ym;
        try {
            ym = YearMonth.parse(yyyyMM);
        } catch (DateTimeParseException e) {
            throw new BusinessException("yyyyMM 格式应为 yyyy-MM");
        }
        LocalDate start = ym.atDay(1);
        LocalDate end = ym.atEndOfMonth();

        List<BillDaily> list = billDailyMapper.selectList(new LambdaQueryWrapper<BillDaily>()
                .eq(BillDaily::getSiteId, siteId)
                .eq(BillDaily::getStatus, BillDaily.STATUS_ACTIVE)
                .ge(BillDaily::getBillDate, start)
                .le(BillDaily::getBillDate, end));

        // 缺日自动补跑：消除「漏一天永久失败」——生成前先把覆盖范围内缺失的日账单补齐
        // （BillDailyService.generate 先删后建，幂等）。覆盖终点与完整性检查一致：
        // 整月已过完补到月末，当月补到昨天。
        list = backfillMissingDailies(siteId, ym, list);

        assertDailyCoverage(siteId, ym, list);

        BigDecimal kwh = BigDecimal.ZERO;
        BigDecimal energy = BigDecimal.ZERO;
        BigDecimal demand = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        List<LocalDate> zeroTelemetryDays = new ArrayList<>();
        for (BillDaily d : list) {
            kwh = kwh.add(nz(d.getKwh()));
            energy = energy.add(nz(d.getEnergyFee()));
            demand = demand.add(nz(d.getDemandFee()));
            total = total.add(nz(d.getTotalFee()));
            // 无遥测日会产出零账单（计费实现无数据按 0 计），汇总留痕供对账甄别
            if (nz(d.getKwh()).compareTo(BigDecimal.ZERO) == 0) {
                zeroTelemetryDays.add(d.getBillDate());
            }
        }
        if (!zeroTelemetryDays.isEmpty()) {
            log.warn("月账单汇总含零电量日（疑似无遥测，按 0 计入）: siteId={} {} 共 {} 天 {}",
                    siteId, yyyyMM, zeroTelemetryDays.size(), zeroTelemetryDays);
        }

        BillMonthly exist = billMonthlyMapper.selectOne(new LambdaQueryWrapper<BillMonthly>()
                .eq(BillMonthly::getSiteId, siteId)
                .eq(BillMonthly::getBillMonth, yyyyMM));
        if (exist != null) {
            billMonthlyMapper.deleteById(exist.getId());
        }

        BillMonthly m = new BillMonthly();
        m.setTenantId(currentTenantId());
        m.setSiteId(siteId);
        m.setBillMonth(yyyyMM);
        m.setKwh(kwh.setScale(2, RoundingMode.HALF_UP));
        m.setEnergyFee(energy.setScale(2, RoundingMode.HALF_UP));
        m.setDemandFee(demand.setScale(2, RoundingMode.HALF_UP));
        m.setTotalFee(total.setScale(2, RoundingMode.HALF_UP));
        m.setStatus("generated");
        billMonthlyMapper.insert(m);
        return m;
    }

    /**
     * 缺日账单自动补跑（幂等）：覆盖范围内没有日账单的日期逐日生成。
     *
     * <p>覆盖终点与 {@link #assertDailyCoverage} 的 requiredEnd 口径一致：
     * 整月已过完 → 月末；当月 → 昨天。补跑直接调 {@link BillDailyService#generate}
     * （先删后建，同日重复触发零副作用）；单日失败整体回滚（@Transactional），
     * 避免半补齐状态。</p>
     */
    private List<BillDaily> backfillMissingDailies(Long siteId, YearMonth ym, List<BillDaily> existing) {
        LocalDate monthStart = ym.atDay(1);
        LocalDate requiredEnd = ym.isBefore(YearMonth.from(java.time.LocalDate.now()))
                ? ym.atEndOfMonth() : java.time.LocalDate.now().minusDays(1);
        if (monthStart.isAfter(requiredEnd)) {
            return existing;
        }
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
     * 月账单完整性检查：日账单缺口直接拒绝汇总。
     *
     * <p>口径：整月已过完（账期月 &lt; 当前月）要求首张日账单为 1 号且逐日连续到月末；
     * 当月或历史缺首日时，从首张日账单起要求连续覆盖到月末（或到今天）。
     * 缺口中间日意味着部分电量没进账单，汇总出的月金额会静默偏小。</p>
     */
    private void assertDailyCoverage(Long siteId, YearMonth ym, List<BillDaily> dailies) {
        if (dailies.isEmpty()) {
            throw new BusinessException("月账单汇总拒绝: 站点 " + siteId + " 在 " + ym + " 无任何日账单");
        }
        LocalDate monthStart = ym.atDay(1);
        LocalDate monthEnd = ym.atEndOfMonth();
        LocalDate today = LocalDate.now();

        // 排序取首末日
        List<LocalDate> dates = dailies.stream().map(BillDaily::getBillDate).sorted().toList();
        LocalDate first = dates.get(0);
        LocalDate last = dates.get(dates.size() - 1);

        // 完整月判定：账期月已整月过去时，必须从 1 号开始
        boolean monthFullyPast = ym.isBefore(YearMonth.from(today));
        if (monthFullyPast && first.isAfter(monthStart)) {
            throw new BusinessException("月账单汇总拒绝: " + ym + " 缺 " + monthStart
                    + " 起的日账单（首张为 " + first + "），请先补齐日账单");
        }
        // 逐日连续性检查（含重复检测）
        LocalDate expect = first;
        for (LocalDate d : dates) {
            if (d.isBefore(expect)) {
                throw new BusinessException("月账单汇总拒绝: " + ym + " 存在重复日账单 " + d);
            }
            if (d.isAfter(expect)) {
                throw new BusinessException("月账单汇总拒绝: " + ym + " 日账单存在缺口（" + expect
                        + " 缺失，发现 " + d + "），请先补齐日账单");
            }
            expect = d.plusDays(1);
        }
        // 覆盖到月末（或当月覆盖到今天之前一天即视为可汇总）
        LocalDate requiredEnd = monthFullyPast ? monthEnd : today.minusDays(1);
        if (last.isBefore(requiredEnd)) {
            throw new BusinessException("月账单汇总拒绝: " + ym + " 日账单只到 " + last
                    + "，未覆盖到 " + requiredEnd);
        }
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
     * @param year   年份
     * @return 行列表
     */
    public List<BillMonthlyExcelRow> excelRows(Long siteId, Integer year) {
        List<BillMonthly> list = list(siteId, year);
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
            rows.add(row);
        }
        return rows;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
