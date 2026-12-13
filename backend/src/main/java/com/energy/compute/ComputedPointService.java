package com.energy.compute;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.compute.mapper.ComputedPointMapper;
import com.energy.dashboard.service.DashboardQueryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * 虚拟点位服务：站点级派生指标（虚拟电表）的 CRUD 与取数求值。
 *
 * <p>公式在保存时预解析（语法非法直接拒绝，存储的表达式必然可解析）；取数时按引用的
 * metric 从 {@link DashboardQueryService#hourlySiteSeries} 拉站点级小时序列，逐桶求值：
 * 引用缺数 → 该桶 null（不补 0——0 是一个值，补 0 会伪造数据）；除零 → 该桶 null。</p>
 *
 * <p>粒度：hour=逐桶输出；day=先逐小时求值、再按自然日 SUM 折叠（先求值后折叠，
 * 保证 D=a+b 在 a、b 缺数日如实为 null 而不是被当 0 相加）。日粒度均值需按样本数加权，
 * 未实现——day+AVG 在创建时直接拒绝，比静默给出错误口径更诚实。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ComputedPointService {

    private static final Set<String> PERIODS = Set.of("hour", "day");
    private static final Set<String> AGGREGATIONS = Set.of("SUM", "AVG");

    private final ComputedPointMapper mapper;
    private final DashboardQueryService dashboardQuery;

    /** 站点虚拟点位列表（管理 + 选择器共用）。 */
    public List<ComputedPoint> listBySite(Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        return mapper.selectList(new LambdaQueryWrapper<ComputedPoint>()
                .eq(ComputedPoint::getSiteId, siteId)
                .eq(ComputedPoint::getTenantId, currentTenantId())
                .orderByAsc(ComputedPoint::getCode));
    }

    /** 新建（表达式预解析；code 站点内唯一）。 */
    @Transactional
    public ComputedPoint create(ComputedPoint req) {
        validate(req);
        TenantContext.assertSiteVisible(req.getSiteId());
        FormulaParser.Parsed parsed = parseOrBadRequest(req.getExpression());
        req.setId(null);
        req.setTenantId(currentTenantId());
        if (req.getEnabled() == null) {
            req.setEnabled(1);
        }
        try {
            mapper.insert(req);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException(409, "点位编码已存在: " + req.getCode());
        }
        log.info("虚拟点位创建: siteId={}, code={}, refs={}", req.getSiteId(), req.getCode(), parsed.codes());
        return req;
    }

    /** 更新（全量替换语义；跨租户点位按 404 处理）。 */
    @Transactional
    public ComputedPoint update(Long id, ComputedPoint req) {
        ComputedPoint existing = mustGetOwned(id);
        validate(req);
        parseOrBadRequest(req.getExpression());
        existing.setCode(req.getCode());
        existing.setName(req.getName());
        existing.setExpression(req.getExpression());
        existing.setUnit(req.getUnit());
        existing.setPeriod(req.getPeriod());
        existing.setAggregation(req.getAggregation());
        if (req.getEnabled() != null) {
            existing.setEnabled(req.getEnabled());
        }
        existing.setUpdateTime(LocalDateTime.now());
        try {
            mapper.updateById(existing);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException(409, "点位编码已存在: " + req.getCode());
        }
        return existing;
    }

    /** 删除（逻辑删）。 */
    @Transactional
    public void delete(Long id) {
        mustGetOwned(id);
        mapper.deleteById(id);
    }

    /**
     * 点位取数求值：窗口内逐桶（hour）或逐日（day）的（时间, 值）序列。
     *
     * @param start 起始（含，null=默认 end 前 24h）
     * @param end   结束（不含，null=默认下一整点）
     */
    public List<Map<String, Object>> values(Long siteId, String code,
                                            LocalDateTime start, LocalDateTime end) {
        TenantContext.assertSiteVisible(siteId);
        ComputedPoint point = mapper.selectOne(new LambdaQueryWrapper<ComputedPoint>()
                .eq(ComputedPoint::getSiteId, siteId)
                .eq(ComputedPoint::getTenantId, currentTenantId())
                .eq(ComputedPoint::getCode, code)
                .eq(ComputedPoint::getEnabled, 1));
        if (point == null) {
            throw new BusinessException(404, "虚拟点位不存在或未启用: " + code);
        }
        LocalDateTime endAt = end != null ? end
                : LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.HOURS).plusHours(1);
        LocalDateTime startAt = start != null ? start : endAt.minusHours(24);
        // day 粒度：窗口对齐到完整自然日（截掉两端的部分日）——部分日之和不是日电量，
        // 静默输出会与真实日账单对不上（异构复审 P1-5）
        if ("day".equals(point.getPeriod())) {
            startAt = startAt.toLocalDate().atStartOfDay();
            endAt = endAt.toLocalDate().atStartOfDay();
            if (!endAt.isAfter(startAt)) {
                return List.of(); // 窗口不足一个完整自然日
            }
        }
        // 窗口上限（与 carbon/report 同源口径，异构复审 P1-4：巨量窗口逐桶全范围扫描
        // 每个引用 metric 两次 hourly_telemetry_agg）——day ≤366 天 / hour ≤744 小时（31 天）
        java.time.Duration window = java.time.Duration.between(startAt, endAt);
        long capHours = "day".equals(point.getPeriod()) ? 366L * 24 : 744;
        if (window.toHours() > capHours) {
            throw new BusinessException(400, "取数窗口过长（day 粒度 ≤366 天 / hour 粒度 ≤31 天）");
        }

        FormulaParser.Parsed parsed = FormulaParser.parse(point.getExpression());
        String agg = point.getAggregation();

        // 逐 metric 拉站点级小时序列，union 时间键（TreeMap 升序）
        Map<String, TreeMap<LocalDateTime, BigDecimal>> series = new HashMap<>();
        TreeMap<LocalDateTime, BigDecimal> union = new TreeMap<>();
        for (String ref : parsed.codes()) {
            TreeMap<LocalDateTime, BigDecimal> s =
                    dashboardQuery.hourlySiteSeries(ref, siteId, startAt, endAt, agg);
            series.put(ref, s);
            union.putAll(s);
        }

        // 逐小时求值（缺数/除零 → null）
        LinkedHashMap<LocalDateTime, BigDecimal> hourly = new LinkedHashMap<>();
        for (LocalDateTime t : union.keySet()) {
            Map<String, BigDecimal> vars = new HashMap<>();
            for (Map.Entry<String, TreeMap<LocalDateTime, BigDecimal>> s : series.entrySet()) {
                vars.put(s.getKey(), s.getValue().get(t));
            }
            hourly.put(t, FormulaParser.eval(parsed.root(), vars));
        }

        if ("day".equals(point.getPeriod())) {
            return foldByDay(hourly, union, startAt, endAt, point.getUnit());
        }
        List<Map<String, Object>> result = new ArrayList<>();
        hourly.forEach((t, v) -> result.add(valuePoint(t, v, point.getUnit())));
        return result;
    }

    /**
     * 日粒度折叠：仅输出窗口内<b>完整</b>自然日；完整日内 24 小时任一缺数/除零 → 该日 null
     * （小时不在 union = 该小时引用序列完全无数据，同为缺数，不静默当部分和）。
     */
    private List<Map<String, Object>> foldByDay(LinkedHashMap<LocalDateTime, BigDecimal> hourly,
                                                TreeMap<LocalDateTime, BigDecimal> union,
                                                LocalDateTime startAt, LocalDateTime endAt, String unit) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (LocalDate day = startAt.toLocalDate(); day.isBefore(endAt.toLocalDate()); day = day.plusDays(1)) {
            BigDecimal total = BigDecimal.ZERO;
            for (int h = 0; h < 24; h++) {
                BigDecimal v = union.containsKey(day.atTime(h, 0)) ? hourly.get(day.atTime(h, 0)) : null;
                if (v == null) {
                    total = null;
                    break;
                }
                total = total.add(v);
            }
            result.add(valuePoint(day.atStartOfDay(), total, unit));
        }
        return result;
    }

    private Map<String, Object> valuePoint(LocalDateTime time, BigDecimal value, String unit) {
        Map<String, Object> point = new LinkedHashMap<>();
        point.put("time", time);
        point.put("value", value == null ? null : value.setScale(2, RoundingMode.HALF_UP));
        point.put("unit", unit);
        return point;
    }

    private void validate(ComputedPoint req) {
        if (req.getSiteId() == null) {
            throw new BusinessException("站点不能为空");
        }
        if (req.getCode() == null || req.getCode().isBlank()
                || !req.getCode().matches("[a-zA-Z0-9_.]{1,64}")) {
            throw new BusinessException("点位编码须为 1-64 位字母/数字/下划线/点");
        }
        if (req.getName() == null || req.getName().isBlank()) {
            throw new BusinessException("名称不能为空");
        }
        String period = req.getPeriod() == null ? "hour" : req.getPeriod();
        String aggregation = req.getAggregation() == null ? "SUM" : req.getAggregation();
        if (!PERIODS.contains(period)) {
            throw new BusinessException("period 仅支持 hour/day");
        }
        if (!AGGREGATIONS.contains(aggregation)) {
            throw new BusinessException("aggregation 仅支持 SUM/AVG");
        }
        if ("day".equals(period) && !"SUM".equals(aggregation)) {
            throw new BusinessException("day 粒度仅支持 SUM 聚合（日均值需按样本数加权，暂不提供）");
        }
        req.setPeriod(period);
        req.setAggregation(aggregation);
    }

    /** 语法错误转业务错误（400），避免裸 ParseException 变 500 */
    private FormulaParser.Parsed parseOrBadRequest(String expression) {
        try {
            return FormulaParser.parse(expression);
        } catch (FormulaParser.ParseException e) {
            throw new BusinessException(400, "公式语法错误: " + e.getMessage());
        }
    }

    /** 归属校验：他租户点位按 404 处理（不泄露存在性，与 AlertRuleService 同口径） */
    private ComputedPoint mustGetOwned(Long id) {
        ComputedPoint point = mapper.selectById(id);
        if (point == null || !Objects.equals(point.getTenantId(), currentTenantId())) {
            throw new BusinessException(404, "虚拟点位不存在");
        }
        TenantContext.assertSiteVisible(point.getSiteId());
        return point;
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
