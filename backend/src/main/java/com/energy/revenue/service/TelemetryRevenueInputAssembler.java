package com.energy.revenue.service;

import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import com.energy.revenue.calc.TelemetryRevenueInput;
import com.energy.tariff.engine.TariffPeriod;
import com.energy.tariff.service.TariffQueryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

/**
 * 收益输入遥测装配器：从 device_telemetry / tariff 表聚合收益计算的真实输入。
 *
 * <p>取数模式与计费 {@code TelemetryTariffComputeServiceImpl} 一致（产品 category 筛 SN、
 * 时间窗聚合、参数序对齐占位符）。指标口径（待业务签字确认，与 V4 演示种子一致）：</p>
 * <ul>
 *   <li>PCS 套利电量：chargeKwh / dischargeKwh 逐拍增量（物模型口径：逐拍增量为瞬时增量），
 *       <b>仅统计落在对应 TOU 窗口内的电量</b>——谷充取谷段窗口内的充电增量、峰放取峰段窗口内
 *       的放电增量（复审 B-1 修正：原口径把全天电量整套谷/峰价，白天充电场景收益虚高）；
 *       窗口外电量按 0 计（与计费引擎「未覆盖时段漏计」同口径，宁可少计）；
 *       TOU 时段表经 {@link TariffQueryService#touPeriods} 快照优先解析，与计费链同源
 *       （复审 B-7 对齐：收益不再读电价活表，历史重算不被改价影响）；</li>
 *   <li>充电量：充电桩 chargingPower 逐小时 AVG × 1h 求和（时间加权近似，kW·h≈kWh）——
 *       真实采样率 30s 下 SUM(value)×1h 会把电量放大 120 倍，已修正；</li>
 *   <li>充电单价：evcs_pricing 中账期日当天生效的行（effective_date &lt;= 账期日的最新一行，
 *       改价只影响生效日起，不回溯历史）；当日无生效定价则电费/服务费均按 0 计并 log.warn
 *       （口径：宁可少计不可多计）；</li>
 *   <li>峰/谷单价：TOU 时段表同型多段取首段（与历史口径一致）；缺失回退 0 并打 warn；</li>
 *   <li>需量节省：储能削峰抵减的需量电费 =（基线最大需量 − 实际最大需量）× 需量单价；
 *       基线需量 = 实际需量 + 储能净出力贡献（放电抬高基线、充电压低基线），
 *       需量按 15 分钟窗口平均的最大值取（与月需量计费同口径）；需量单价同样快照优先
 *       （{@link TariffQueryService#demandPriceForDate}）；
 *       无电表/无需求价/窗口数据不足时按 0 计（宁可少计不可多计）。</li>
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

        // 1. TOU 时段表（快照优先，与计费同源）：窗口过滤与峰谷价都从这里取
        List<TariffPeriod> periods = tariffQueryService.touPeriods(siteId, date);
        List<TariffPeriod> valleyWindows = periodsOf(periods, "valley");
        List<TariffPeriod> peakWindows = periodsOf(periods, "peak");
        if (periods.isEmpty()) {
            log.warn("收益装配：站点无 TOU 时段表（无生效方案/非 tou 模式/无快照），套利按 0 计 "
                    + "siteId={} date={}", siteId, date);
        }
        PricePair price = pricesOf(siteId, periods);

        // 2. 套利电量：站点 PCS 的 chargeKwh / dischargeKwh 逐拍增量，仅统计谷/峰窗口内的电量
        List<String> pcsSns = findSnsByCategory(siteId, "pcs");
        PcsEnergy pcs = (pcsSns.isEmpty() || periods.isEmpty())
                ? new PcsEnergy(0, 0)
                : queryPcsEnergyWindowed(pcsSns, dayStart, dayEnd, valleyWindows, peakWindows);
        if (pcsSns.isEmpty()) {
            log.warn("收益装配：站点无 PCS 设备，套利电量按 0 计 siteId={} date={}", siteId, date);
        }

        // 3. 充电量：站点充电桩 chargingPower 逐小时 AVG × 1h（时间加权，防 30s 采样放大 120 倍）
        List<String> chargerSns = findSnsByCategory(siteId, "charger");
        double chargeKwh = chargerSns.isEmpty() ? 0 : queryChargeKwh(chargerSns, dayStart, dayEnd);
        if (chargerSns.isEmpty()) {
            log.warn("收益装配：站点无充电桩设备，充电量按 0 计 siteId={} date={}", siteId, date);
        }

        // 4. 充电单价：账期日当天生效的 evcs_pricing 行（改价不回溯历史）；无则按 0 计（宁可少计不可多计）
        BigDecimal[] chargePrice = queryChargePricing(siteId, date);

        // 5. 需量节省：储能削峰量 × 需量单价（无电表/无需求价时为 0）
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
        // 需量单价：快照优先，回退 tariff_demand 活表（与计费/月需量同源）；无则不做节省测算
        BigDecimal price = tariffQueryService.demandPriceForDate(siteId, date);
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
        // 实际需量：逐表「15 分钟窗口平均的当日最大值」求和（复审 X-02：原 SQL 把多表
        // 同桶读数混池平均，与月需量计费 MonthlyDemandService 的逐表求和口径矛盾，
        // 双表站点需量差 N 倍）。多表时储能出力归属不可知，基线按实际计（宁少计）
        Double actual = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(pm.kw), 0) FROM ("
                        + "SELECT device_sn, MAX(b.kw) AS kw FROM ("
                        + "SELECT device_sn, (extract(epoch FROM time)::int / 900) * 900 AS bucket, "
                        + "AVG(GREATEST(value, 0)) AS kw "
                        + "FROM device_telemetry WHERE device_sn IN (" + meterPh + ") "
                        + "AND metric = 'activePower' AND time >= ? AND time < ? "
                        + "GROUP BY device_sn, bucket) b GROUP BY device_sn) pm",
                Double.class, params);
        if (actual == null || actual <= 0) {
            return null;
        }
        List<String> pcsSns = findSnsByCategory(siteId, "pcs");
        if (pcsSns.isEmpty()) {
            return new DemandWindow(actual, actual);
        }
        if (meterSns.size() > 1) {
            // 复审 X-02：多表站点无法把储能出力归属到具体电表（收益链未接进线表配置），
            // 基线=实际（节省按 0，宁少计）——含已配置进线表的多表站点，收益链接配置
            // 后由月需量口径接管（见 TECH-DEBT 第四轮遗留批 X-03）
            log.warn("需量节省测算：站点 {} 有 {} 块电表且未配置进线表，储能出力归属不可知，"
                    + "节省按 0 计（宁少计）", siteId, meterSns.size());
            return new DemandWindow(actual, actual);
        }
        // 基线需量（单表）：逐桶把储能出力加回电表负荷后取最大（单表下逐表=池化，口径一致）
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

    /** 筛出指定类型的时段（peak / valley / flat）。 */
    private List<TariffPeriod> periodsOf(List<TariffPeriod> periods, String type) {
        return periods.stream().filter(p -> type.equals(p.periodType())).toList();
    }

    /**
     * 方案峰/谷电价：同型多段取首段，缺失回退 0 并打 warn。
     */
    private PricePair pricesOf(Long siteId, List<TariffPeriod> periods) {
        BigDecimal peak = firstPrice(periods, "peak");
        BigDecimal valley = firstPrice(periods, "valley");
        if (peak == null) {
            log.warn("收益装配：站点 {} 的 TOU 时段表缺峰段价格，峰放收入按 0 计（口径待业务签字）", siteId);
            peak = BigDecimal.ZERO;
        }
        if (valley == null) {
            log.warn("收益装配：站点 {} 的 TOU 时段表缺谷段价格，谷充成本按 0 计（口径待业务签字）", siteId);
            valley = BigDecimal.ZERO;
        }
        return new PricePair(peak, valley);
    }

    private BigDecimal firstPrice(List<TariffPeriod> periods, String type) {
        return periods.stream()
                .filter(p -> type.equals(p.periodType()))
                .map(TariffPeriod::price)
                .findFirst()
                .orElse(null);
    }

    /** 某时刻是否落在任一时段窗口内（跨天时段由 {@link TariffPeriod#contains} 兜住）。 */
    private boolean inAny(List<TariffPeriod> periods, LocalTime time) {
        for (TariffPeriod p : periods) {
            if (p.contains(time)) {
                return true;
            }
        }
        return false;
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
     * PCS 当日充/放电量（TOU 窗口过滤）：chargeKwh / dischargeKwh 逐拍增量按 SN 求和，
     * 充电增量仅统计谷段窗口、放电增量仅统计峰段窗口（复审 B-1）。
     *
     * <p>逐拍过滤在 Java 侧完成：TOU 时段支持跨天（如 22:00-06:00），SQL 端表达跨天窗口
     * 需逐段拼 OR 条件且易错；时段表一天至多十来段、逐帧判断走
     * {@link TariffPeriod#contains}（与计费引擎同一份窗口判定逻辑）。</p>
     */
    private PcsEnergy queryPcsEnergyWindowed(List<String> sns, LocalDateTime start, LocalDateTime end,
                                             List<TariffPeriod> valleyWindows, List<TariffPeriod> peakWindows) {
        String placeholders = String.join(",", sns.stream().map(s -> "?").toList());
        // 参数序与 SQL 占位符一致：IN(sns...) -> time >= start -> time < end
        Object[] params = new Object[sns.size() + 2];
        System.arraycopy(sns.toArray(), 0, params, 0, sns.size());
        params[sns.size()] = start;
        params[sns.size() + 1] = end;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT time, metric, value FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric IN ('chargeKwh', 'dischargeKwh') "
                        + "AND time >= ? AND time < ?",
                params);
        double charge = 0;
        double discharge = 0;
        for (Map<String, Object> row : rows) {
            double v = ((Number) row.get("value")).doubleValue();
            if (v <= 0) {
                continue;
            }
            LocalTime t = ((Timestamp) row.get("time")).toLocalDateTime().toLocalTime();
            String metric = (String) row.get("metric");
            if ("chargeKwh".equals(metric)) {
                if (inAny(valleyWindows, t)) {
                    charge += v;
                }
            } else if ("dischargeKwh".equals(metric) && inAny(peakWindows, t)) {
                discharge += v;
            }
        }
        return new PcsEnergy(Math.max(0, charge), Math.max(0, discharge));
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
    private BigDecimal[] queryChargePricing(Long siteId, LocalDate date) {
        List<BigDecimal[]> row = jdbcTemplate.query(
                "SELECT energy_price, service_price FROM evcs_pricing "
                        + "WHERE site_id = ? AND effective_date <= ? "
                        + "ORDER BY effective_date DESC, id DESC LIMIT 1",
                (rs, i) -> new BigDecimal[]{
                        rs.getBigDecimal("energy_price"), rs.getBigDecimal("service_price")},
                siteId, java.sql.Date.valueOf(date));
        if (row.isEmpty()) {
            log.warn("收益装配：站点在 {} 当日无生效的 evcs_pricing 定价，充电电费/服务费按 0 计 siteId={}",
                    date, siteId);
            return new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO};
        }
        return row.get(0);
    }

    /**
     * PCS 充放电量（值对象）：谷段窗口内充电量 / 峰段窗口内放电量。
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
