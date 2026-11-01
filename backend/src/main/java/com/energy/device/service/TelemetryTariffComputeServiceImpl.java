package com.energy.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.billing.service.ITariffComputeService;
import com.energy.billing.service.TouComputeResult;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import com.energy.tariff.engine.IntervalEnergy;
import com.energy.tariff.engine.TouBillResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 真实计费实现：从 device_telemetry 聚合站点日电表电量，交 tariff 模块按 DB 费率方案计算。
 *
 * <p>口径（对账确认后生效）：</p>
 * <ul>
 *   <li>电量：站点下「电表类产品」设备 importKwh 累计读数，逐小时取「小时末 - 小时初」增量；</li>
 *   <li>需量：当日站点设备 activePower 最大读数（kW）；</li>
 *   <li>费率：tariff 模块按 siteId 生效方案计算，无站点方案回退 siteId=0 默认方案。</li>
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

    @Override
    public TouComputeResult compute(Long siteId, LocalDate date) {
        LocalDateTime dayStart = date.atStartOfDay();
        LocalDateTime dayEnd = date.plusDays(1).atStartOfDay();

        // 1. 站点电表 SN 列表（product category = meter）
        List<String> meterSns = findMeterSns(siteId);

        // 2. 逐小时 importKwh 增量 → 区间电量
        List<IntervalEnergy> intervals = buildHourlyIntervals(meterSns, dayStart);

        // 3. tariff 模块按 DB 费率方案计算峰平谷与电度电费 + 需量电价（账期日口径）
        TouBillResult bill = tariffComputeService.calculateTou(siteId, date, intervals);
        BigDecimal demandPrice = queryDemandPrice(siteId, date);

        // 4. 当日最大需量：activePower 峰值
        double maxDemand = queryMaxMetric(meterSns, "activePower", dayStart, dayEnd);

        log.info("real tariff compute siteId={} date={} meterSns={} peak={} flat={} valley={} fee={} maxDemand={}",
                siteId, date, meterSns.size(), bill.peakKwh(), bill.flatKwh(), bill.valleyKwh(),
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
     * 需量电价：优先快照（与电度电费同快照，口径一致），无快照回退
     * tariff_demand 活表 max 类型价；均无则回退默认 38 元/kW。
     */
    private BigDecimal queryDemandPrice(Long siteId, LocalDate date) {
        var snap = snapshotProvider.stream().findFirst()
                .map(p -> p.findForDate(siteId, date)).orElse(null);
        if (snap != null && snap.demandPricePerKw() != null) {
            return snap.demandPricePerKw();
        }
        var scheme = tariffQueryService.findEffectiveScheme(siteId, date);
        if (scheme == null) {
            return TouComputeResult.DEFAULT_DEMAND_PRICE;
        }
        var demand = jdbcTemplate.query(
                "SELECT price_per_kw FROM tariff_demand WHERE scheme_id = ? AND demand_type = 'max' LIMIT 1",
                (rs, i) -> rs.getBigDecimal("price_per_kw"), scheme.getId());
        return demand.isEmpty() ? TouComputeResult.DEFAULT_DEMAND_PRICE : demand.get(0);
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
     * 累计读数逐小时差分：每小时取窗口内首末读数差，无读数小时记 0。
     */
    private List<IntervalEnergy> buildHourlyIntervals(List<String> sns, LocalDateTime dayStart) {
        List<IntervalEnergy> intervals = new ArrayList<>(24);
        if (sns.isEmpty()) {
            return intervals;
        }
        String placeholders = String.join(",", sns.stream().map(s -> "?").toList());
        // 参数序与 SQL 占位符一致：IN(sns...) -> time >= start -> time < end
        Object[] params = new Object[sns.size() + 2];
        System.arraycopy(sns.toArray(), 0, params, 0, sns.size());
        params[sns.size()] = dayStart;
        params[sns.size() + 1] = dayStart.plusDays(1);  // <= 闭区间（24:00 读数参与 hour23 增量）

        // 含 24:00 读数（闭区间）：hour 23 的增量需要 f(24) - f(23)
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT time, value FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = 'importKwh' "
                        + "AND time >= ? AND time <= ? ORDER BY time",
                params);

        // f(h) = 截至当日 h:00 的最新累计读数（h = 0..24）
        BigDecimal[] cumulative = new BigDecimal[25];
        java.util.Arrays.fill(cumulative, null);
        for (Map<String, Object> row : rows) {
            LocalDateTime t = ((java.sql.Timestamp) row.get("time")).toLocalDateTime();
            Object v = row.get("value");
            if (!(v instanceof BigDecimal bd)) {
                continue;
            }
            long seconds = java.time.Duration.between(dayStart, t).getSeconds();
            int h = (int) (seconds / 3600);
            if (h < 0 || h > 24) {
                continue;
            }
            // ORDER BY time 升序：同一小时取最新读数
            cumulative[h] = bd;
        }

        // 逐时增量 = f(h+1) - f(h)；任一侧缺读数记 0（宁可少计不可多计）
        for (int h = 0; h < 24; h++) {
            double delta = 0;
            if (cumulative[h] != null && cumulative[h + 1] != null) {
                delta = cumulative[h + 1].subtract(cumulative[h]).doubleValue();
            }
            // 负增量视为电表换表/清零，按 0 处理
            if (delta < 0) {
                delta = 0;
            }
            intervals.add(new IntervalEnergy(LocalDateTime.of(dayStart.toLocalDate(), LocalTime.of(h, 0)), delta));
        }
        return intervals;
    }

    /**
     * 当日某指标最大读数（需量口径），无数据返回 0。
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
