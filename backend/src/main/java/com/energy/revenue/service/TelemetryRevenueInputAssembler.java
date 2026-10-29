package com.energy.revenue.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import com.energy.revenue.calc.TelemetryRevenueInput;
import com.energy.tariff.entity.TariffScheme;
import com.energy.tariff.entity.TariffTouPeriod;
import com.energy.tariff.mapper.TariffTouPeriodMapper;
import com.energy.tariff.service.TariffQueryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 收益输入遥测装配器：从 device_telemetry / tariff 表聚合收益计算的真实输入。
 *
 * <p>取数模式与计费 {@code TelemetryTariffComputeServiceImpl} 一致（产品 category 筛 SN、
 * 时间窗聚合、参数序对齐占位符）。指标口径（待业务签字确认，与 V4 演示种子一致）：</p>
 * <ul>
 *   <li>PCS 套利电量：chargeKwh / dischargeKwh 逐小时增量（V4 种子每小时一拍），
 *       按站点全部 PCS 求和；V2 物模型暂未声明这两个指标，真实接入前以 V4 演示链路为准；</li>
 *   <li>充电量：充电桩 chargingPower 小时功率求和（kW × 1h ≈ kWh）；</li>
 *   <li>价差：tariff 生效方案（site 无方案回退 site_id=0）峰/谷段电价，
 *       与计费同一方案口径；</li>
 *   <li>需量节省：遥测无「基线需量」口径，恒按 0 计（防虚报，与 V4 回填口径一致），
 *       待业务定基线（合同需量 / 上月最大需量）后接入；</li>
 *   <li>任一输入缺失回退 0（宁可少计不可多计），并打 log.warn。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TelemetryRevenueInputAssembler {

    private final JdbcTemplate jdbcTemplate;
    private final DeviceInstanceMapper deviceInstanceMapper;
    private final ProductTemplateMapper productTemplateMapper;
    private final TariffQueryService tariffQueryService;
    private final TariffTouPeriodMapper periodMapper;

    /**
     * 装配站点某日的收益计算输入。
     *
     * @param siteId 站点ID
     * @param date   日期
     * @return 遥测输入（任何缺失项均为 0）
     */
    public TelemetryRevenueInput assemble(Long siteId, LocalDate date) {
        LocalDateTime dayStart = date.atStartOfDay();
        LocalDateTime dayEnd = date.plusDays(1).atStartOfDay();

        // 1. 套利电量：站点 PCS 的 chargeKwh / dischargeKwh 逐时增量求和
        List<String> pcsSns = findSnsByCategory(siteId, "pcs");
        PcsEnergy pcs = pcsSns.isEmpty()
                ? new PcsEnergy(0, 0) : queryPcsEnergy(pcsSns, dayStart, dayEnd);
        if (pcsSns.isEmpty()) {
            log.warn("收益装配：站点无 PCS 设备，套利电量按 0 计 siteId={} date={}", siteId, date);
        }

        // 2. 充电量：站点充电桩 chargingPower 小时功率求和
        List<String> chargerSns = findSnsByCategory(siteId, "charger");
        double chargeKwh = chargerSns.isEmpty() ? 0 : queryChargeKwh(chargerSns, dayStart, dayEnd);
        if (chargerSns.isEmpty()) {
            log.warn("收益装配：站点无充电桩设备，充电量按 0 计 siteId={} date={}", siteId, date);
        }

        // 3. 价差：站点生效方案的峰/谷电价（无方案回退 0，套利按 0 计）
        TariffScheme scheme = tariffQueryService.findEffectiveScheme(siteId);
        PricePair price = scheme == null
                ? new PricePair(BigDecimal.ZERO, BigDecimal.ZERO)
                : queryPeakValleyPrice(scheme.getId());
        if (scheme == null) {
            log.warn("收益装配：站点无生效费率方案，峰谷价差按 0 计 siteId={} date={}", siteId, date);
        }

        log.info("收益装配 siteId={} date={} pcs={} charger={} valleyCharge={} peakDischarge={} chargeKwh={} peak={} valley={}",
                siteId, date, pcsSns.size(), chargerSns.size(),
                pcs.chargeKwh(), pcs.dischargeKwh(), chargeKwh, price.peak(), price.valley());

        return new TelemetryRevenueInput(pcs.chargeKwh(), pcs.dischargeKwh(),
                price.valley(), price.peak(), chargeKwh);
    }

    /**
     * 站点下某类产品设备的 SN（product category 过滤，同计费 findMeterSns）。
     */
    private List<String> findSnsByCategory(Long siteId, String category) {
        List<ProductTemplate> products = productTemplateMapper.selectList(
                new LambdaQueryWrapper<ProductTemplate>().eq(ProductTemplate::getCategory, category));
        if (products.isEmpty()) {
            return List.of();
        }
        List<Long> productIds = products.stream().map(ProductTemplate::getId).toList();
        return deviceInstanceMapper.selectList(new LambdaQueryWrapper<DeviceInstance>()
                        .eq(DeviceInstance::getSiteId, siteId)
                        .in(DeviceInstance::getProductId, productIds))
                .stream().map(DeviceInstance::getSn).toList();
    }

    /**
     * PCS 当日充/放电量：chargeKwh / dischargeKwh 逐时增量按 SN 求和。
     */
    private PcsEnergy queryPcsEnergy(List<String> sns, LocalDateTime start, LocalDateTime end) {
        String placeholders = String.join(",", sns.stream().map(s -> "?").toList());
        // 参数序与 SQL 占位符一致：IN(sns...) -> time >= start -> time < end
        Object[] params = new Object[sns.size() + 2];
        System.arraycopy(sns.toArray(), 0, params, 0, sns.size());
        params[sns.size()] = start;
        params[sns.size() + 1] = end;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT metric, COALESCE(SUM(value), 0) AS total FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric IN ('chargeKwh', 'dischargeKwh') "
                        + "AND time >= ? AND time < ? GROUP BY metric",
                params);
        double charge = 0;
        double discharge = 0;
        for (Map<String, Object> row : rows) {
            double v = ((Number) row.get("total")).doubleValue();
            if ("chargeKwh".equals(row.get("metric"))) {
                charge = Math.max(0, v);
            } else if ("dischargeKwh".equals(row.get("metric"))) {
                discharge = Math.max(0, v);
            }
        }
        return new PcsEnergy(charge, discharge);
    }

    /**
     * 充电桩当日充电量：chargingPower 小时功率求和（kW × 1h ≈ kWh），负值不计。
     */
    private double queryChargeKwh(List<String> sns, LocalDateTime start, LocalDateTime end) {
        String placeholders = String.join(",", sns.stream().map(s -> "?").toList());
        // 参数序与 SQL 占位符一致：IN(sns...) -> time >= start -> time < end
        Object[] params = new Object[sns.size() + 2];
        System.arraycopy(sns.toArray(), 0, params, 0, sns.size());
        params[sns.size()] = start;
        params[sns.size() + 1] = end;
        Double sum = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(GREATEST(value, 0)), 0) FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = 'chargingPower' "
                        + "AND time >= ? AND time < ?",
                Double.class, params);
        return sum == null ? 0 : sum;
    }

    /**
     * 方案峰/谷电价：同型多段取首段，缺失回退 0 并打 warn。
     */
    private PricePair queryPeakValleyPrice(Long schemeId) {
        List<TariffTouPeriod> periods = periodMapper.selectList(
                new LambdaQueryWrapper<TariffTouPeriod>()
                        .eq(TariffTouPeriod::getSchemeId, schemeId)
                        .orderByAsc(TariffTouPeriod::getId));
        BigDecimal peak = null;
        BigDecimal valley = null;
        for (TariffTouPeriod p : periods) {
            if ("peak".equals(p.getPeriodType()) && peak == null) {
                peak = p.getPrice();
            } else if ("valley".equals(p.getPeriodType()) && valley == null) {
                valley = p.getPrice();
            }
        }
        if (peak == null) {
            log.warn("收益装配：方案 {} 缺峰段价格，峰放收入按 0 计（口径待业务签字）", schemeId);
            peak = BigDecimal.ZERO;
        }
        if (valley == null) {
            log.warn("收益装配：方案 {} 缺谷段价格，谷充成本按 0 计（口径待业务签字）", schemeId);
            valley = BigDecimal.ZERO;
        }
        return new PricePair(peak, valley);
    }

    /**
     * PCS 充放电量（值对象）。
     */
    private record PcsEnergy(double chargeKwh, double dischargeKwh) {
    }

    /**
     * 峰谷电价对（值对象）。
     */
    private record PricePair(BigDecimal peak, BigDecimal valley) {
    }
}
