package com.energy.billing.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.billing.service.ITariffComputeService;
import com.energy.billing.service.TouComputeResult;
import com.energy.common.exception.BusinessException;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import com.energy.tariff.engine.IntervalEnergy;
import com.energy.tariff.engine.IntervalEnergyAllocator;
import com.energy.tariff.engine.TariffPeriod;
import com.energy.tariff.engine.TouBillResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 真实计费实现：从 device_telemetry 读取计费电表累计读数，按相邻区间线性分配到
 * TOU 时段边界后，交 tariff 模块按 DB 费率方案计算电度电费。
 *
 * <p>口径（2026-11-06 业务确认，F1/F4）：</p>
 * <ul>
 *   <li>电量：站点下「电表类产品」设备的 importKwh 累计读数，<b>分设备</b>各自差分
 *       （禁止跨电表读数互相差分）；相邻读数 {@code (t0,r0)->(t1,r1)} 的增量按重叠
 *       时长比例分配到 {@code [t0,t1)} 与 TOU 边界（含非整点）、午夜切开的小段，
 *       各段守恒不重不漏；只分配落在账日 {@code [D 00:00, D+1 00:00)} 内的部分；</li>
 *   <li>读数窗口：只读当天数据 + 必要左右边界样本（各不超过最大间隔），不读全月/全史；</li>
 *   <li>正式账单前置条件：站点有计量表；日初有基线读数、日末有封口读数；相邻读数间隔
 *       不超过 {@code energy.billing.metering.max-interval-minutes}（默认 60 分钟）；
 *       读数不回退（回退=换表/回零，留人工计量处理）；同刻冲突拒绝、同刻同值去重。
 *       任一不满足 → 422 拒绝正式日账单，不静默补量、不外推；</li>
 *   <li>需量：日单不再计需量费（F1）。activePower 当日最大读数仅作<b>观测值</b>
 *       写入结果与明细，正式需量费由月账单按进线 15 分钟平均需量单独结算；</li>
 *   <li>费率：tariff 模块按账期日生效方案计算（快照优先）；</li>
 *   <li>需量电价：快照与费率表均缺时 log.warn 并回退默认 38 元/kW 仅为兼容字段，
 *       不作为任何正式需量结算价（月单另有严格校验）。</li>
 * </ul>
 */
@Slf4j
@Primary
@Service
@RequiredArgsConstructor
public class TelemetryTariffComputeServiceImpl implements ITariffComputeService {

    private final JdbcTemplate jdbcTemplate;
    private final DeviceInstanceMapper deviceInstanceMapper;
    private final ProductTemplateMapper productTemplateMapper;
    private final com.energy.tariff.service.ITariffComputeService tariffComputeService;
    private final com.energy.tariff.service.TariffQueryService tariffQueryService;
    private final org.springframework.beans.factory.ObjectProvider<com.energy.tariff.service.TariffSnapshotProvider> snapshotProvider;

    /** F4：相邻累计读数最大间隔分钟；超过即视为缺数，拒绝正式日账单 */
    @Value("${energy.billing.metering.max-interval-minutes:60}")
    private long maxIntervalMinutes = 60;

    @Override
    public TouComputeResult compute(Long siteId, LocalDate date) {
        LocalDateTime dayStart = date.atStartOfDay();
        LocalDateTime dayEnd = dayStart.plusDays(1);

        // 1. 站点电表 SN 列表（product category = meter）
        List<String> meterSns = findMeterSns(siteId);
        if (meterSns.isEmpty()) {
            // 无计量表 = 电量未知；正式日账单不得以 0 代替未知
            throw new BusinessException(422, "站点 " + siteId + " 无可用计量表(category=meter)，"
                    + "拒绝出具正式日账单；如站点确实无计量条件，请先核对设备档案");
        }

        // 2. 账期日 TOU 时段边界（快照优先，与计费同源）
        List<TariffPeriod> periods = tariffQueryService.touPeriods(siteId, date);
        Duration maxGap = Duration.ofMinutes(maxIntervalMinutes);

        // 3. 分表区间分配（各表先差分，再按批准计量范围求和）
        List<IntervalEnergy> intervals = new ArrayList<>();
        for (String sn : meterSns) {
            IntervalEnergyAllocator.DaySplit split = splitDay(sn, dayStart, maxGap, periods);
            if (!split.complete()) {
                throw new BusinessException(422, "站点 " + siteId + " 电表 " + sn
                        + " 当日计量不完整，拒绝出具正式日账单: " + split.rejectReason());
            }
            for (IntervalEnergyAllocator.Segment seg : split.segments()) {
                intervals.add(new IntervalEnergy(seg.start(), seg.kwh().doubleValue()));
            }
        }

        // 4. tariff 模块按 DB 费率方案计算峰平谷与电度电费
        TouBillResult bill = tariffComputeService.calculateTou(siteId, date, intervals);
        BigDecimal demandPrice = queryDemandPrice(siteId, date);

        // 5. 当日最大功率仅作观测（日单不计需量费，F1）
        double maxDemand = queryMaxMetric(meterSns, "activePower", dayStart, dayEnd);

        log.info("real tariff compute siteId={} date={} meters={} segments={} peak={} flat={} valley={} fee={} maxPowerObserved={}",
                siteId, date, meterSns.size(), intervals.size(), bill.peakKwh(), bill.flatKwh(), bill.valleyKwh(),
                bill.energyFee(), maxDemand);

        return new TouComputeResult(
                round2(bill.peakKwh()),
                round2(bill.flatKwh()),
                round2(bill.valleyKwh()),
                bill.energyFee(),
                round2(maxDemand),
                demandPrice);
    }

    /**
     * 需量电价（仅兼容字段/观测）：优先快照，无快照回退 tariff_demand 活表 max 类型价；
     * 均缺时 log.warn 并回退默认 38 元/kW。正式月需量结算不走本回退（见 MonthlyDemandService）。
     */
    private BigDecimal queryDemandPrice(Long siteId, LocalDate date) {
        var snap = snapshotProvider.stream().findFirst()
                .map(p -> p.findForDate(siteId, date)).orElse(null);
        if (snap != null && snap.demandPricePerKw() != null) {
            return snap.demandPricePerKw();
        }
        var scheme = tariffQueryService.findEffectiveScheme(siteId, date);
        if (scheme == null) {
            log.warn("需量电价快照与费率方案均缺, 回退默认 {} 元/kW: siteId={} date={}",
                    TouComputeResult.DEFAULT_DEMAND_PRICE, siteId, date);
            return TouComputeResult.DEFAULT_DEMAND_PRICE;
        }
        var demand = jdbcTemplate.query(
                "SELECT price_per_kw FROM tariff_demand WHERE scheme_id = ? AND demand_type = 'max' LIMIT 1",
                (rs, i) -> rs.getBigDecimal("price_per_kw"), scheme.getId());
        if (demand.isEmpty()) {
            log.warn("费率方案无需量配置, 回退默认 {} 元/kW: siteId={} date={} schemeId={}",
                    TouComputeResult.DEFAULT_DEMAND_PRICE, siteId, date, scheme.getId());
            return TouComputeResult.DEFAULT_DEMAND_PRICE;
        }
        return demand.get(0);
    }

    /**
     * 站点下电表类设备 SN。
     */
    private List<String> findMeterSns(Long siteId) {
        List<ProductTemplate> meterProducts = productTemplateMapper.selectList(
                new LambdaQueryWrapper<ProductTemplate>().eq(ProductTemplate::getCategory, "meter"));
        if (meterProducts.isEmpty()) {
            return List.of();
        }
        List<Long> productIds = meterProducts.stream().map(ProductTemplate::getId).toList();
        return deviceInstanceMapper.selectList(new LambdaQueryWrapper<DeviceInstance>()
                        .eq(DeviceInstance::getSiteId, siteId)
                        .in(DeviceInstance::getProductId, productIds))
                .stream().map(DeviceInstance::getSn).toList();
    }

    /**
     * 单表当日读数 + 必要左右边界封口样本 → 区间分配。
     *
     * <p>查询窗口 {@code [dayStart−maxGap, dayEnd+maxGap]} 有界：只取当天及必要边界样本，
     * 不把全月/全部历史无界读取。窗口外的增量由相邻账日各自分配，两日不重复计。</p>
     */
    private IntervalEnergyAllocator.DaySplit splitDay(String sn, LocalDateTime dayStart,
                                                      Duration maxGap, List<TariffPeriod> periods) {
        LocalDateTime from = dayStart.minus(maxGap);
        LocalDateTime to = dayStart.plusDays(1).plus(maxGap);
        List<IntervalEnergyAllocator.Reading> readings = jdbcTemplate.query(
                "SELECT time, value FROM device_telemetry WHERE device_sn = ? AND metric = 'importKwh' "
                        + "AND time >= ? AND time <= ? ORDER BY time",
                (rs, i) -> new IntervalEnergyAllocator.Reading(
                        rs.getTimestamp("time").toLocalDateTime(), rs.getBigDecimal("value")),
                sn, java.sql.Timestamp.valueOf(from), java.sql.Timestamp.valueOf(to));
        return IntervalEnergyAllocator.split(readings, dayStart, maxGap, periods);
    }

    /**
     * 当日某指标最大读数（需量观测口径），无数据返回 0。
     */
    private double queryMaxMetric(List<String> sns, String metric, LocalDateTime start, LocalDateTime end) {
        if (sns.isEmpty()) {
            return 0;
        }
        String placeholders = String.join(",", sns.stream().map(s -> "?").toList());
        // 参数序与 SQL 占位符一致：IN(sns...) -> metric -> time >= start -> time < end
        Object[] params = new Object[sns.size() + 3];
        System.arraycopy(sns.toArray(), 0, params, 0, sns.size());
        params[sns.size()] = metric;
        params[sns.size() + 1] = start;
        params[sns.size() + 2] = end;
        Double max = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(value), 0) FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = ? AND time >= ? AND time < ?",
                Double.class, params);
        return max == null ? 0 : max;
    }

    private static double round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
