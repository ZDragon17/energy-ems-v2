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
@Service
@RequiredArgsConstructor
public class BillMonthlyService {

    private final BillDailyMapper billDailyMapper;
    private final BillMonthlyMapper billMonthlyMapper;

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
                .ge(BillDaily::getBillDate, start)
                .le(BillDaily::getBillDate, end));

        BigDecimal kwh = BigDecimal.ZERO;
        BigDecimal energy = BigDecimal.ZERO;
        BigDecimal demand = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        for (BillDaily d : list) {
            kwh = kwh.add(nz(d.getKwh()));
            energy = energy.add(nz(d.getEnergyFee()));
            demand = demand.add(nz(d.getDemandFee()));
            total = total.add(nz(d.getTotalFee()));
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
