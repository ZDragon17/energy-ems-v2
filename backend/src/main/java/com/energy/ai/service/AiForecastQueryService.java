package com.energy.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.ai.strategy.DispatchStrategy;
import com.energy.ai.strategy.mapper.DispatchStrategyMapper;
import com.energy.common.exception.BusinessException;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import com.energy.site.entity.Site;
import com.energy.site.mapper.SiteMapper;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 预测/调度的真实输入装配：从 device_telemetry / tariff / site / dispatch_strategy
 * 聚合，替代原 500/125/800/350 写死值。
 *
 * <p>口径（待业务签字确认）：</p>
 * <ul>
 *   <li>负荷/光伏历史：device_telemetry 按「日 × 小时」先取各设备该小时均值、再跨设备求和
 *       （站点总负荷=各电表 activePower 之和，站点光伏=各逆变器 pvPower 之和，不做跨表平均），
 *       由 LoadForecaster/PvForecaster 做日型筛选与近期加权；负荷无数据报错而非返回 mock；</li>
 *   <li>光伏预测容量：site.pv_capacity_kw（空=站点未配置光伏容量，报错）；</li>
 *   <li>储能功率：site.storage_power_kw（空=站点未配置储能额定功率，报错）；</li>
 *   <li>充放电时段/价差：tariff 生效方案 TOU 时段推导（谷=最低价、峰=最高价，
 *       支持多段谷）；无方案报错；</li>
 *   <li>充/放电功率比例：默认 80%/70%，可被站点 active 策略的 params_json
 *       （chargePct/dischargePct）覆盖。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AiForecastQueryService {

    private final JdbcTemplate jdbcTemplate;
    private final SiteMapper siteMapper;
    private final DeviceInstanceMapper deviceInstanceMapper;
    private final ProductTemplateMapper productTemplateMapper;
    private final TariffQueryService tariffQueryService;
    private final TariffTouPeriodMapper periodMapper;
    private final DispatchStrategyMapper strategyMapper;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;


    /** 站点必须存在（预测都挂在站点维度上）。 */
    public Site mustGetSite(Long siteId) {
        Site site = siteMapper.selectById(siteId);
        if (site == null) {
            throw new BusinessException(404, "站点不存在: " + siteId);
        }
        return site;
    }

    /**
     * 电表负荷逐日逐小时站点总功率（日 → 小时 → kW），窗口 [from, toExclusive)。
     *
     * <p>站点总负荷 = 各电表 activePower 求和（多表计站点即站点总负荷），不是跨表平均值。</p>
     *
     * @throws BusinessException 422：站点无电表或窗口内无负荷遥测
     */
    public Map<LocalDate, Map<Integer, BigDecimal>> loadDailyHourly(Long siteId, LocalDate from, LocalDate toExclusive) {
        // 站点存在性前置（R135 走查）：assertSiteVisible 对超管全放行，不存在的站点
        // 会落到下方「没有接入电表设备」的误导性 422——404 才是正确语义
        mustGetSite(siteId);
        List<String> sns = findSnsByCategory(siteId, "meter");
        if (sns.isEmpty()) {
            throw new BusinessException(422, "该站点还没有接入电表设备");
        }
        Map<LocalDate, Map<Integer, BigDecimal>> daily = dailyHourlySiteSum(sns, from, toExclusive,
                "activePower");
        if (daily.isEmpty()) {
            throw new BusinessException(422, "该站点近期没有负荷上报数据，暂无法预测");
        }
        return daily;
    }

    /**
     * 光伏逆变器出力逐日逐小时站点总功率（各逆变器 pvPower 求和）；站点无逆变器或无数据返回空 Map
     * （调用方退回理论曲线）。
     */
    public Map<LocalDate, Map<Integer, BigDecimal>> pvDailyHourly(Long siteId, LocalDate from, LocalDate toExclusive) {
        List<String> sns = findSnsByCategory(siteId, "inverter");
        return sns.isEmpty() ? Map.of()
                : dailyHourlySiteSum(sns, from, toExclusive, "pvPower");
    }

    /**
     * 站点级功率按 (日, 小时) 分桶：子查询先按设备求该小时均值（同一设备小时内多点采样取均值），
     * 外层再按分桶对设备求和 —— 多表计/多逆变器站点得到的是站点总量，而非"各表平均值"。
     *
     * <p>参数序与占位符一致：IN(sns...) → time >= → time < → metric。</p>
     */
    private Map<LocalDate, Map<Integer, BigDecimal>> dailyHourlySiteSum(List<String> sns, LocalDate from,
                                                                        LocalDate toExclusive, String metric) {
        String placeholders = String.join(",", sns.stream().map(s -> "?").toList());
        Object[] params = new Object[sns.size() + 3];
        System.arraycopy(sns.toArray(), 0, params, 0, sns.size());
        params[sns.size()] = from.atStartOfDay();
        params[sns.size() + 1] = toExclusive.atStartOfDay();
        params[sns.size() + 2] = metric;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT dd, hh, SUM(dev_avg) AS site_power FROM ("
                        + "SELECT device_sn, CAST(time AS DATE) AS dd, EXTRACT(HOUR FROM time) AS hh, AVG(value) AS dev_avg "
                        + "FROM device_telemetry WHERE device_sn IN (" + placeholders + ") "
                        + "AND time >= ? AND time < ? AND metric = ? "
                        + "GROUP BY device_sn, CAST(time AS DATE), EXTRACT(HOUR FROM time)"
                        + ") t GROUP BY dd, hh",
                params);
        Map<LocalDate, Map<Integer, BigDecimal>> daily = new HashMap<>();
        for (Map<String, Object> row : rows) {
            LocalDate d = ((java.sql.Date) row.get("dd")).toLocalDate();
            int h = ((Number) row.get("hh")).intValue();
            daily.computeIfAbsent(d, k -> new HashMap<>())
                    .put(h, BigDecimal.valueOf(((Number) row.get("site_power")).doubleValue()));
        }
        return daily;
    }

    /**
     * 站点光伏装机容量（site.pv_capacity_kw）。
     *
     * @throws BusinessException 未配置
     */
    public BigDecimal pvCapacityKw(Site site) {
        if (site.getPvCapacityKw() == null) {
            throw new BusinessException(422, "请先在站点台账中填写光伏装机容量");
        }
        return site.getPvCapacityKw();
    }

    /**
     * 站点储能额定功率（site.storage_power_kw）。
     *
     * @throws BusinessException 未配置
     */
    public BigDecimal storagePowerKw(Site site) {
        if (site.getStoragePowerKw() == null) {
            throw new BusinessException(422, "请先在站点台账中填写储能额定功率");
        }
        return site.getStoragePowerKw();
    }

    /**
     * 生效方案 TOU 谷/峰窗口（谷=最低价多段、峰=最高价）；无方案/无时段报错。
     */
    public DispatchOptimizer.TouWindow touWindow(Long siteId) {
        return DispatchOptimizer.resolveWindow(effectiveTouPeriods(siteId));
    }

    /**
     * 生效方案的 TOU 时段原始列表（谷峰窗口与逐小时电价都由它推导，一次读取保证两者同源）。
     *
     * @throws BusinessException 422：站点未配置生效费率方案
     */
    public List<TariffTouPeriod> effectiveTouPeriods(Long siteId) {
        TariffScheme scheme = tariffQueryService.findEffectiveScheme(siteId);
        if (scheme == null) {
            throw new BusinessException(422, "请先为该站点绑定生效中的电价方案");
        }
        return periodMapper.selectList(
                new LambdaQueryWrapper<TariffTouPeriod>()
                        .eq(TariffTouPeriod::getSchemeId, scheme.getId()));
    }

    /**
     * 充/放电功率比例：站点 active 策略 params_json 覆盖（缺省 80%/70%）。
     *
     * <p>解析失败/缺字段按默认值兜底（与 StrategyExecuteService.readParams 同模式）。</p>
     */
    public int[] chargeDischargePct(Long siteId) {
        int chargePct = DispatchOptimizer.DEFAULT_CHARGE_PCT;
        int dischargePct = DispatchOptimizer.DEFAULT_DISCHARGE_PCT;
        DispatchStrategy strategy = strategyMapper.selectOne(new LambdaQueryWrapper<DispatchStrategy>()
                .eq(DispatchStrategy::getSiteId, siteId)
                .eq(DispatchStrategy::getStatus, "active")
                .orderByDesc(DispatchStrategy::getVersionNo)
                .last("LIMIT 1"));
        if (strategy == null || strategy.getParamsJson() == null || strategy.getParamsJson().isBlank()) {
            return new int[]{chargePct, dischargePct};
        }
        try {
            Map<String, Object> params = objectMapper.readValue(strategy.getParamsJson(),
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                    });
            chargePct = intParam(params, "chargePct", chargePct);
            dischargePct = intParam(params, "dischargePct", dischargePct);
        } catch (Exception e) {
            log.warn("策略 params_json 解析失败, 充放比例按默认值: siteId={}, {}", siteId, e.getMessage());
        }
        return new int[]{chargePct, dischargePct};
    }

    private static int intParam(Map<String, Object> params, String key, int defaultVal) {
        Object v = params.get(key);
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return v == null ? defaultVal : Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }

    /** 站点下某类产品设备的 SN（同计费 findMeterSns 口径） */
    private List<String> findSnsByCategory(Long siteId, String category) {
        List<ProductTemplate> products = productTemplateMapper.selectList(
                new LambdaQueryWrapper<ProductTemplate>().eq(ProductTemplate::getCategory, category));
        if (products.isEmpty()) {
            return List.of();
        }
        return deviceInstanceMapper.selectList(new LambdaQueryWrapper<DeviceInstance>()
                        .eq(DeviceInstance::getSiteId, siteId)
                        .in(DeviceInstance::getProductId, products.stream().map(ProductTemplate::getId).toList()))
                .stream().map(DeviceInstance::getSn).toList();
    }
}
