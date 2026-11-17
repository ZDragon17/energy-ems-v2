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
import java.sql.Timestamp;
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
 *   <li>PCS 套利电量：chargeKwh / dischargeKwh 逐拍增量求和（物模型口径：逐拍增量为瞬时增量，
 *       直接 SUM 即当日电量），按站点全部 PCS 求和；</li>
 *   <li>充电量：充电桩 chargingPower 逐小时 AVG × 1h 求和（时间加权近似，kW·h≈kWh）——
 *       真实采样率 30s 下 SUM(value)×1h 会把电量放大 120 倍，已修正；</li>
 *   <li>充电单价：evcs_pricing 中账期日当天生效的行（effective_date &lt;= 账期日的最新一行，
 *       改价只影响生效日起，不回溯历史）；当日无生效定价则电费/服务费均按 0 计并 log.warn
 *       （口径：宁可少计不可多计）；</li>
 *   <li>价差：tariff 生效方案（site 无方案回退 site_id=0）峰/谷段电价，
 *       与计费同一方案口径；</li>
 *   <li>需量节省：储能削峰抵减的需量电费 =（基线最大需量 − 实际最大需量）× 需量单价；
 *       基线需量 = 实际需量 + 储能净出力贡献（放电抬高基线、充电压低基线），
 *       需量按 15 分钟窗口平均的最大值取（与月需量计费同口径）；
 *       无电表/无需求价/窗口数据不足时按 0 计（宁可少计不可多计）。</li>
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

        // 2. 充电量：站点充电桩 chargingPower 逐小时 AVG × 1h（时间加权，防 30s 采样放大 120 倍）
        List<String> chargerSns = findSnsByCategory(siteId, "charger");
        double chargeKwh = chargerSns.isEmpty() ? 0 : queryChargeKwh(chargerSns, dayStart, dayEnd);
        if (chargerSns.isEmpty()) {
            log.warn("收益装配：站点无充电桩设备，充电量按 0 计 siteId={} date={}", siteId, date);
        }

        // 3. 充电单价：账期日当天生效的 evcs_pricing 行（改价不回溯历史）；无则按 0 计（宁可少计不可多计）
        java.math.BigDecimal[] chargePrice = queryChargePricing(siteId, date);
        TariffScheme scheme = tariffQueryService.findEffectiveScheme(siteId, date);
        PricePair price = scheme == null
                ? new PricePair(BigDecimal.ZERO, BigDecimal.ZERO)
                : queryPeakValleyPrice(scheme.getId());
        if (scheme == null) {
            log.warn("收益装配：站点无生效费率方案，峰谷价差按 0 计 siteId={} date={}", siteId, date);
        }

        // 4. 需量节省：储能削峰量 × 需量单价（无电表/无需求价时为 0）
        DemandSave demandSave = demandSave(siteId, date, dayStart, dayEnd);

        log.info("收益装配 siteId={} date={} pcs={} charger={} valleyCharge={} peakDischarge={} chargeKwh={} "
                        + "peak={} valley={} chargeEnergyPrice={} chargeServicePrice={} demandSaveKw={} demandPrice={}",
                siteId, date, pcsSns.size(), chargerSns.size(),
                pcs.chargeKwh(), pcs.dischargeKwh(), chargeKwh, price.peak(), price.valley(),
                chargePrice[0], chargePrice[1], demandSave.demandSaveKw(), demandSave.pricePerKw());

        return new TelemetryRevenueInput(pcs.chargeKwh(), pcs.dischargeKwh(),
                price.valley(), price.peak(), chargeKwh, chargePrice[0], chargePrice[1],
                demandSave.demandSaveKw(), demandSave.pricePerKw());
    }

    /**
     * 需量节省（储能削峰）：基线最大需量 − 实际最大需量，再乘需量单价。
     *
     * <p><b>口径</b>（与月需量计费同源：15 分钟窗口平均）：</p>
     * <ul>
     *   <li>实际最大需量：站点电表 activePower 的当日 15 分钟窗口平均值的最大值（kW）——</li>
     *   <li>基线最大需量：实际需量 + 储能净出力对需量峰值的贡献（放电抬高基线、充电压低基线），
     *       即「没有储能时」该站点本会达到的需量；</li>
     *   <li>削峰量 = 基线 − 实际（kW），乘当日需量单价得需量节省（元）。</li>
     * </ul>
     * <p><b>缺数据即按 0</b>：无电表、无需量价、窗口数据不足时返回 0（宁可少计不可多计），
     * 与其余输入项同一口径。</p>
     */
    private DemandSave demandSave(Long siteId, LocalDate date, LocalDateTime dayStart, LocalDateTime dayEnd) {
        // 需量单价：账期日生效方案的 tariff_demand（max 类型）；无则不做节省测算
        TariffScheme scheme = tariffQueryService.findEffectiveScheme(siteId, date);
        if (scheme == null) {
            return new DemandSave(0, BigDecimal.ZERO);
        }
        BigDecimal price = demandPrice(scheme.getId());
        if (price == null || price.signum() <= 0) {
            return new DemandSave(0, BigDecimal.ZERO);
        }
        List<String> meterSns = findSnsByCategory(siteId, "meter");
        if (meterSns.isEmpty()) {
            return new DemandSave(0, BigDecimal.ZERO);
        }
        // 实际最大需量与基线最大需量（15 分钟窗口，与月需量计费同口径）
        DemandWindow dw = demandWindow(siteId, meterSns, dayStart, dayEnd);
        if (dw == null) {
            // 窗口数据不完整：不猜测，按 0 计（宁可少计）
            return new DemandSave(0, BigDecimal.ZERO);
        }
        // 削峰量 = 基线需量 − 实际需量（基线 = 无储能时的负荷水平：实际 + 放电 − 充电）
        double savedKw = dw.baselineKw() - dw.actualKw();
        if (savedKw <= 0) {
            return new DemandSave(0, BigDecimal.ZERO);
        }
        return new DemandSave(savedKw, price);
    }

    /**
     * 15 分钟窗口需量对比（实际 vs 基线）。
     *
     * <p>实际需量：电表 activePower 的窗口平均最大值；基线需量：逐 15 分钟桶把储能出力加回电表读数
     * （放电加、充电减）后取最大，即「没有储能时」的负荷水平。储能出力取自 PCS 的
     * dischargeKwh/chargeKwh 逐拍增量（桶内电量 ÷ 0.25h），不读 PCS activePower——该指标的
     * 正负号约定各处不一致（模拟器充正放负，演示种子相反），电量指标无此歧义。
     * 电表与 PCS 按同一 15 分钟桶对齐。电表按「站点进线计量表」理解，
     * 若电表读的是未扣储能的总负荷则基线与实际相等，节省为 0。</p>
     *
     * @return 实际/基线最大需量（kW）；数据不足返回 null
     */
    private DemandWindow demandWindow(Long siteId, List<String> meterSns,
                                      LocalDateTime dayStart, LocalDateTime dayEnd) {
        String meterPh = String.join(",", java.util.Collections.nCopies(meterSns.size(), "?"));
        Object[] params = new Object[meterSns.size() + 2];
        System.arraycopy(meterSns.toArray(), 0, params, 0, meterSns.size());
        params[meterSns.size()] = Timestamp.valueOf(dayStart);
        params[meterSns.size() + 1] = Timestamp.valueOf(dayEnd);
        // 实际需量：各电表窗口平均最大值之和（多表进线按需量口径相加）
        Double actual = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(b.kw), 0) FROM ("
                        + "SELECT (extract(epoch FROM time)::int / 900) * 900 AS bucket, "
                        + "AVG(GREATEST(value, 0)) AS kw "
                        + "FROM device_telemetry WHERE device_sn IN (" + meterPh + ") "
                        + "AND metric = 'activePower' AND time >= ? AND time < ? "
                        + "GROUP BY 1) b",
                Double.class, params);
        if (actual == null || actual <= 0) {
            return null;
        }
        // 基线需量：逐桶把储能出力加回电表负荷后取最大
        List<String> pcsSns = findSnsByCategory(siteId, "pcs");
        if (pcsSns.isEmpty()) {
            return new DemandWindow(actual, actual);
        }
        String pcsPh = String.join(",", java.util.Collections.nCopies(pcsSns.size(), "?"));
        Object[] pparams = new Object[pcsSns.size() + 2];
        System.arraycopy(pcsSns.toArray(), 0, pparams, 0, pcsSns.size());
        pparams[pcsSns.size()] = Timestamp.valueOf(dayStart);
        pparams[pcsSns.size() + 1] = Timestamp.valueOf(dayEnd);
        // 储能出力取 dischargeKwh/chargeKwh 逐拍增量（与套利电量同源、无功率正负号歧义）：
        // 桶内电量 ÷ 0.25h = 该 15 分钟的平均出力（kW）；桶内缺拍只会少算（宁可少计）。
        Double baseline = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(b.kw + COALESCE(p.dis, 0) - COALESCE(p.chg, 0)), 0) FROM ("
                        + "SELECT (extract(epoch FROM time)::int / 900) * 900 AS bucket, "
                        + "AVG(GREATEST(value, 0)) AS kw FROM device_telemetry "
                        + "WHERE device_sn IN (" + meterPh + ") AND metric = 'activePower' "
                        + "AND time >= ? AND time < ? GROUP BY 1) b "
                        + "LEFT JOIN (SELECT (extract(epoch FROM time)::int / 900) * 900 AS bucket, "
                        + "SUM(CASE WHEN metric = 'dischargeKwh' THEN value ELSE 0 END) * 4 AS dis, "
                        + "SUM(CASE WHEN metric = 'chargeKwh' THEN value ELSE 0 END) * 4 AS chg "
                        + "FROM device_telemetry WHERE device_sn IN (" + pcsPh + ") "
                        + "AND metric IN ('dischargeKwh', 'chargeKwh') "
                        + "AND time >= ? AND time < ? GROUP BY 1) p ON p.bucket = b.bucket",
                Double.class, concat(params, pparams));
        if (baseline == null || baseline <= 0) {
            return new DemandWindow(actual, actual);
        }
        return new DemandWindow(actual, baseline);
    }

    private Object[] concat(Object[] a, Object[] b) {
        Object[] out = new Object[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    /** 方案的需量单价（tariff_demand 的 max 类型）；无配置返回 null（不用缺省价兜底）。 */
    private BigDecimal demandPrice(Long schemeId) {
        List<BigDecimal> rows = jdbcTemplate.query(
                "SELECT price_per_kw FROM tariff_demand WHERE scheme_id = ? AND demand_type = 'max' LIMIT 1",
                (rs, i) -> rs.getBigDecimal("price_per_kw"), schemeId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 站点下某类产品设备的 SN（product category 过滤，同计费 findMeterSns）。
     * 单 SQL：JOIN product_template 避免 N+1 两步查询。
     */
    private List<String> findSnsByCategory(Long siteId, String category) {
        return jdbcTemplate.queryForList(
                "SELECT d.sn FROM device_instance d "
                        + "JOIN product_template p ON p.id = d.product_id "
                        + "WHERE p.category = ? AND d.site_id = ? AND d.deleted = 0",
                String.class, category, siteId);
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
     * 充电桩当日充电量：chargingPower 逐小时 AVG × 1h 求和（时间加权近似）。
     *
     * <p>口径：真实采样率 30s，旧口径 SUM(power)×1h 把瞬时功率当逐时电量，
     * 电量放大 120 倍；改为每小时 AVG(power)（时间加权）× 1h 后逐时求和，
     * 负值不计（与旧口径一致）。</p>
     */
    private double queryChargeKwh(List<String> sns, LocalDateTime start, LocalDateTime end) {
        String placeholders = String.join(",", sns.stream().map(s -> "?").toList());
        // 参数序与 SQL 占位符一致：IN(sns...) -> time >= start -> time < end
        Object[] params = new Object[sns.size() + 2];
        System.arraycopy(sns.toArray(), 0, params, 0, sns.size());
        params[sns.size()] = start;
        params[sns.size() + 1] = end;
        // 分桩求和（P2 修复）：先按 (device_sn, hour) 求 AVG 再 SUM——原 GROUP BY 仅按小时
        // 会把 N 桩该小时的均值混池平均（2 桩各 60kW 整点 → AVG=60 → 全日 60kWh，实际 120，
        // 收益少计一半）。多桩站点按桩数 N 倍缩水。
        Double sum = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(h.avg_power), 0) FROM ("
                        + "SELECT device_sn, date_trunc('hour', time) AS hr, AVG(GREATEST(value, 0)) AS avg_power "
                        + "FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = 'chargingPower' "
                        + "AND time >= ? AND time < ? GROUP BY device_sn, date_trunc('hour', time)"
                        + ") h",
                Double.class, params);
        return sum == null ? 0 : sum;
    }

    /**
     * 站点充电定价：取<b>账期日当天生效</b>的定价行，而非“当前启用行”。
     *
     * <p>为什么按日期取：改价会失效旧行（enabled=0）并插入新行，历史行仍保留。
     * 若按 enabled=1 取价，重算/补算历史日期时会拿今天的新价去算过去的充电收益，
     * 改写历史计费。这里取 effective_date &lt;= 账期日 的最新一行（不看 enabled），
     * 同日多次改价以后设者为准（id 降序）。</p>
     *
     * <p>账期日早于该站点首个定价生效日、或从未配置时，电费/服务费均按 0 计并 log.warn
     * （口径：宁可少计不可多计——当时确实没有配置过价格）。</p>
     */
    private java.math.BigDecimal[] queryChargePricing(Long siteId, LocalDate date) {
        java.util.List<java.math.BigDecimal[]> row = jdbcTemplate.query(
                "SELECT energy_price, service_price FROM evcs_pricing "
                        + "WHERE site_id = ? AND effective_date <= ? "
                        + "ORDER BY effective_date DESC, id DESC LIMIT 1",
                (java.sql.ResultSet rs, int i) -> new java.math.BigDecimal[]{
                        rs.getBigDecimal("energy_price"), rs.getBigDecimal("service_price")},
                siteId, java.sql.Date.valueOf(date));
        if (row.isEmpty()) {
            log.warn("收益装配：站点在 {} 当日无生效的 evcs_pricing 定价，充电电费/服务费按 0 计 siteId={}",
                    date, siteId);
            return new java.math.BigDecimal[]{java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO};
        }
        return row.get(0);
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

    /**
     * 需量节省测算结果（值对象）：削峰量（kW）与需量单价（元/kW）。
     */
    private record DemandSave(double demandSaveKw, BigDecimal pricePerKw) {
    }

    /**
     * 需量窗口对比（值对象）：实际最大需量与基线最大需量（kW）。
     */
    private record DemandWindow(double actualKw, double baselineKw) {
    }
}
