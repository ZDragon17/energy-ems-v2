package com.energy.carbon;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.dashboard.service.DashboardQueryService;
import com.energy.carbon.mapper.EmissionFactorMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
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

/**
 * 能碳服务（v1，口径经用户确认 2026-11-04）：
 *
 * <ul>
 *   <li><b>范围</b>：仅 Scope 2 外购电力间接排放（站点遥测只有电力介质；Scope 1 直接排
 *       放无数据源，不做也不虚报）；</li>
 *   <li><b>购电量</b> = bill_daily 日增量电量（peak+flat+valley，与电费账单同源同口径）
 *       − 光伏日发电量（逆变器 dailyYield 当日最大值；v1 无上网计量，全部视为自用）；</li>
 *   <li><b>光伏自发自用 = 零碳</b>，不计入排放；负值（光伏&gt;购电的异常日）按 0 封顶；</li>
 *   <li><b>因子</b>：emission_factor 生效行（kgCO₂/kWh），缺省回退内置 0.5366
 *       （2022 全国平均，生态环境部 2024 公告）。</li>
 * </ul>
 *
 * <p>非财务结算、非碳核查口径：无绿证/CCER 抵扣、无 Scope 3；结果用于能碳看板展示。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CarbonService {

    /** 内置兜底因子（kgCO₂/kWh）：2022 全国电力平均排放因子 */
    static final BigDecimal DEFAULT_FACTOR = new BigDecimal("0.5366");
    /** 碳排窗口上限（天） */
    public static final int MAX_WINDOW_DAYS = 366;
    /** v1 因子口径：仅全国单一有效因子（用户确认 0.5366 全国平均；区域因子待 site 有区域字段后开放） */
    public static final String FACTOR_REGION_V1 = "全国";

    private final JdbcTemplate jdbcTemplate;
    private final DashboardQueryService dashboardQuery;
    private final EmissionFactorMapper factorMapper;

    /** 生效因子：全国最新年份的启用行（v1 仅全国口径，复审 P2-6：否则任意区域因子会让数值漂移）。 */
    public EmissionFactor effectiveFactor() {
        List<EmissionFactor> factors = factorMapper.selectList(new LambdaQueryWrapper<EmissionFactor>()
                .eq(EmissionFactor::getTenantId, currentTenantId())
                .eq(EmissionFactor::getRegion, FACTOR_REGION_V1)
                .eq(EmissionFactor::getMedia, "electricity")
                .eq(EmissionFactor::getEnabled, 1)
                .orderByDesc(EmissionFactor::getYear)
                .last("LIMIT 1"));
        if (!factors.isEmpty()) {
            return factors.get(0);
        }
        EmissionFactor fallback = new EmissionFactor();
        fallback.setRegion("全国");
        fallback.setYear(2022);
        fallback.setMedia("electricity");
        fallback.setFactor(DEFAULT_FACTOR);
        fallback.setSource("内置默认：2022 年全国电力平均排放因子");
        return fallback;
    }

    /**
     * 日粒度碳排序列。
     *
     * @return {days:[{date,purchaseKwh,pvKwh,emissionKg}], totalPurchaseKwh, totalPvKwh,
     *         totalEmissionKg, factor, factorSource, note}
     */
    public Map<String, Object> monthly(Long siteId, LocalDate start, LocalDate end) {
        TenantContext.assertSiteVisible(siteId);
        // 窗口上限（异构复审 P1-4：巨量窗口生成百万级 days 列表）
        if (start.plusDays(MAX_WINDOW_DAYS).isBefore(end)) {
            throw new BusinessException(400, "碳排窗口最长 " + MAX_WINDOW_DAYS + " 天");
        }
        EmissionFactor factor = effectiveFactor();
        // 购电（账单同源）：bill_date ∈ [start, end)
        Map<LocalDate, BigDecimal> purchase = new HashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT bill_date, COALESCE(SUM(peak_kwh + flat_kwh + valley_kwh), 0) AS kwh "
                        + "FROM bill_daily WHERE site_id = ? AND status = 'active' "
                        + "AND bill_date >= ? AND bill_date < ? GROUP BY bill_date",
                siteId, start, end)) {
            purchase.put(((java.sql.Date) row.get("bill_date")).toLocalDate(),
                    (BigDecimal) row.get("kwh"));
        }
        // 光伏日发电量（当日 dailyYield 最大值；无逆变器/无数据 = 0）
        Map<LocalDate, BigDecimal> pv = new HashMap<>();
        for (Map.Entry<LocalDate, BigDecimal> e : dashboardQuery
                .dailySiteSeries("dailyYield", siteId, start.atStartOfDay(), end.atStartOfDay(), "MAX")
                .entrySet()) {
            if (e.getValue() != null) {
                pv.put(e.getKey(), e.getValue());
            }
        }

        List<Map<String, Object>> days = new ArrayList<>();
        BigDecimal totalPurchase = BigDecimal.ZERO;
        BigDecimal totalPv = BigDecimal.ZERO;
        BigDecimal totalEmission = BigDecimal.ZERO;
        for (LocalDate day = start; day.isBefore(end); day = day.plusDays(1)) {
            BigDecimal grid = purchase.getOrDefault(day, BigDecimal.ZERO);
            BigDecimal pvKwh = pv.getOrDefault(day, BigDecimal.ZERO).max(BigDecimal.ZERO);
            // 购电 = 账单电量 − 光伏自用；异常负值（数据毛刺）按 0 封顶
            BigDecimal purchased = grid.subtract(pvKwh).max(BigDecimal.ZERO);
            BigDecimal emission = purchased.multiply(factor.getFactor());
            totalPurchase = totalPurchase.add(purchased);
            totalPv = totalPv.add(pvKwh);
            totalEmission = totalEmission.add(emission);
            Map<String, Object> dayRow = new LinkedHashMap<>();
            dayRow.put("date", day.toString());
            dayRow.put("gridKwh", scale(grid));
            dayRow.put("pvKwh", scale(pvKwh));
            dayRow.put("purchaseKwh", scale(purchased));
            dayRow.put("emissionKg", scale(emission));
            days.add(dayRow);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", days);
        out.put("totalPurchaseKwh", scale(totalPurchase));
        out.put("totalPvKwh", scale(totalPv));
        out.put("totalEmissionKg", scale(totalEmission));
        // 空态语义区分：窗口内无任何日账单行（用户还没生成账单）vs 有账单但电量为 0（全光伏覆盖）。
        // 前端据此给出不同引导文案，避免「配了因子却全是 0」的困惑（五轮交互实测发现 #2）
        out.put("hasBillData", !purchase.isEmpty());
        out.put("totalEmissionTon", totalEmission.divide(BigDecimal.valueOf(1000), 4, RoundingMode.HALF_UP));
        out.put("factor", factor.getFactor());
        out.put("factorSource", factor.getSource());
        out.put("note", "Scope 2 外购电力；购电=账单电量−光伏自用（光伏零碳）；无绿证/CCER 抵扣；非碳核查口径。"
                + "注意：光伏当日无读数时按 0 处理，与真实零发电不可区分，该日排放会被抬高（复审 P3 声明）");
        return out;
    }

    /** 因子列表（admin 维护用）。 */
    public List<EmissionFactor> factors() {
        return factorMapper.selectList(new LambdaQueryWrapper<EmissionFactor>()
                .eq(EmissionFactor::getTenantId, currentTenantId())
                .orderByDesc(EmissionFactor::getYear));
    }

    @Transactional
    public EmissionFactor createFactor(EmissionFactor req) {
        if (req.getYear() == null || req.getYear() < 2000 || req.getYear() > 2100) {
            throw new BusinessException("因子年份非法");
        }
        if (req.getFactor() == null || req.getFactor().signum() <= 0
                || req.getFactor().compareTo(new BigDecimal("10")) >= 0) {
            throw new BusinessException("因子须在 (0, 10) kgCO₂/kWh");
        }
        req.setId(null);
        req.setTenantId(currentTenantId());
        if (req.getRegion() == null || req.getRegion().isBlank()) {
            req.setRegion("全国");
        }
        // v1 仅全国单一有效因子（复审 P2-6）：区域因子待 site 有区域字段后开放
        if (!FACTOR_REGION_V1.equals(req.getRegion())) {
            throw new BusinessException(400, "v1 仅支持全国因子（区域因子待站点区域字段开放）");
        }
        if (req.getMedia() == null || req.getMedia().isBlank()) {
            req.setMedia("electricity");
        }
        if (req.getEnabled() == null) {
            req.setEnabled(1);
        }
        try {
            factorMapper.insert(req);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException(409, "同区域/年份/介质的因子已存在");
        }
        return req;
    }

    @Transactional
    public EmissionFactor updateFactor(Long id, EmissionFactor req) {
        EmissionFactor existing = mustGetOwned(id);
        if (req.getFactor() == null || req.getFactor().signum() <= 0
                || req.getFactor().compareTo(new BigDecimal("10")) >= 0) {
            throw new BusinessException("因子须在 (0, 10) kgCO₂/kWh");
        }
        existing.setFactor(req.getFactor());
        existing.setSource(req.getSource());
        if (req.getEnabled() != null) {
            existing.setEnabled(req.getEnabled());
        }
        existing.setUpdateTime(LocalDateTime.now());
        factorMapper.updateById(existing);
        return existing;
    }

    @Transactional
    public void deleteFactor(Long id) {
        mustGetOwned(id);
        // 全局 logic-delete：deleteById 自动转 UPDATE SET deleted=1（手写 updateById 会静默失效）
        factorMapper.deleteById(id);
    }

    private EmissionFactor mustGetOwned(Long id) {
        EmissionFactor f = factorMapper.selectById(id);
        if (f == null || !Objects.equals(f.getTenantId(), currentTenantId())) {
            throw new BusinessException(404, "排放因子不存在");
        }
        return f;
    }

    private static BigDecimal scale(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
