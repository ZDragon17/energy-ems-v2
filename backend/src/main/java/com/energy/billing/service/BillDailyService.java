package com.energy.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.billing.engine.TariffSnapshotService;
import com.energy.billing.entity.BillDaily;
import com.energy.billing.entity.BillItem;
import com.energy.billing.mapper.BillDailyMapper;
import com.energy.billing.mapper.BillItemMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.engine.DemandCalculator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Set;

/**
 * 日账单服务。
 */
@Service
@RequiredArgsConstructor
public class BillDailyService {

    private final BillDailyMapper billDailyMapper;
    private final BillItemMapper billItemMapper;
    private final ITariffComputeService tariffComputeService;
    private final DemandCalculator demandCalculator;
    private final TariffSnapshotService tariffSnapshotService;

    /**
     * 生成某站点某日的日账单。
     *
     * @param siteId 站点ID
     * @param date   账单日期
     * @return 生成的日账单
     */
    @Transactional
    public BillDaily generate(Long siteId, LocalDate date) {
        if (siteId == null || date == null) {
            throw new BusinessException("siteId 与 date 不能为空");
        }
        TenantContext.assertSiteVisible(siteId);
        // 快照接线：账单生成即锁定当日费率快照（幂等），后续费率变更不影响历史复算口径
        tariffSnapshotService.resolveSnapshot(siteId, date);
        // 幂等：已存在则先删后建
        BillDaily exist = billDailyMapper.selectOne(new LambdaQueryWrapper<BillDaily>()
                .eq(BillDaily::getSiteId, siteId)
                .eq(BillDaily::getBillDate, date));
        if (exist != null) {
            // 先删明细再删头：bill_item 无外键级联，只删头会残留孤儿明细，
            // 补算/重跑多次后按明细统计会双算（复审 P1-3）
            billItemMapper.delete(new LambdaQueryWrapper<BillItem>()
                    .eq(BillItem::getBillType, "daily")
                    .eq(BillItem::getBillId, exist.getId()));
            billDailyMapper.deleteById(exist.getId());
        }

        TouComputeResult r = tariffComputeService.compute(siteId, date);

        BigDecimal kwh = bd(r.peakKwh()).add(bd(r.flatKwh())).add(bd(r.valleyKwh()));
        BigDecimal demandPrice = r.demandPricePerKw() == null
                ? TouComputeResult.DEFAULT_DEMAND_PRICE : r.demandPricePerKw();
        BigDecimal demandFee = demandCalculator.calculate(r.maxDemandKw(), demandPrice.doubleValue());
        BigDecimal energyFee = r.energyFee() == null ? BigDecimal.ZERO : r.energyFee().setScale(2, RoundingMode.HALF_UP);
        BigDecimal total = energyFee.add(demandFee).setScale(2, RoundingMode.HALF_UP);

        BillDaily d = new BillDaily();
        d.setTenantId(currentTenantId());
        d.setSiteId(siteId);
        d.setBillDate(date);
        d.setKwh(kwh);
        d.setPeakKwh(bd(r.peakKwh()));
        d.setFlatKwh(bd(r.flatKwh()));
        d.setValleyKwh(bd(r.valleyKwh()));
        d.setEnergyFee(energyFee);
        d.setDemandFee(demandFee);
        d.setTotalFee(total);
        billDailyMapper.insert(d);

        // 写明细
        saveItem(d.getId(), "daily", "energy", "电度电费", energyFee, null);
        saveItem(d.getId(), "daily", "demand", "需量电费", demandFee,
                String.format("{\"maxDemandKw\":%s,\"pricePerKw\":%s}", r.maxDemandKw(),
                        demandPrice));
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
        LambdaQueryWrapper<BillDaily> q = new LambdaQueryWrapper<>();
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

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
