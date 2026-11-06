package com.energy.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.billing.engine.TariffSnapshotService;
import com.energy.billing.engine.TariffVersionSnapshot;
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
import java.time.LocalDateTime;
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
        TenantContext.assertSiteVisible(siteId);
        // 快照接线：账单生成即锁定当日费率快照（幂等），后续费率变更不影响历史复算口径
        TariffVersionSnapshot snapshot = tariffSnapshotService.resolveSnapshot(siteId, date);
        // 重算保留历史：旧有效单置 superseded（明细随旧单保留），唯一索引只约束 active 行
        BillDaily exist = billDailyMapper.selectOne(new LambdaQueryWrapper<BillDaily>()
                .eq(BillDaily::getSiteId, siteId)
                .eq(BillDaily::getBillDate, date)
                .eq(BillDaily::getStatus, BillDaily.STATUS_ACTIVE));
        if (exist != null) {
            billDailyMapper.update(null, new LambdaUpdateWrapper<BillDaily>()
                    .eq(BillDaily::getId, exist.getId())
                    .set(BillDaily::getStatus, BillDaily.STATUS_SUPERSEDED));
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

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
