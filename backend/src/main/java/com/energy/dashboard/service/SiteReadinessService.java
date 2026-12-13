package com.energy.dashboard.service;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 站点就绪度：一眼看清「这个站点还差什么才能正常出账、告警、出收益」。
 *
 * <p>背景（0→1 走查）：新建站点后需要配齐电表、电价方案、分时时段、充电单价、告警规则等，
 * 缺哪一项要等到日账单/储能策略等下游环节才以报错形式暴露，且报错对运营人员不可读。
 * 本服务把这些前置条件集中成一份清单，每项给出状态、原因和去哪里补。</p>
 *
 * <p>状态：{@code ok} 已就绪；{@code todo} 缺失且会导致功能不可用（计费链路必需项）；
 * {@code warn} 建议项（缺失不阻断，但影响体验或收益准确性）。</p>
 *
 * <p>就绪度读取配置和遥测，签认将检查时使用的配置摘要与人工证据写入历史记录。</p>
 */
@Service
@RequiredArgsConstructor
public class SiteReadinessService {

    private final JdbcTemplate jdbc;

    private static final Set<String> MODES = Set.of("simulation", "field");
    private static final Set<String> PCS_SEMANTICS = Set.of("notApplicable", "incremental", "cumulative", "unknown");

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> check(Long siteId) {
        return inspect(siteId, visibleSite(siteId));
    }

    private Map<String, Object> visibleSite(Long siteId) {
        if (siteId == null || siteId <= 0) {
            throw new BusinessException(404, "站点不存在");
        }
        TenantContext.assertSiteVisible(siteId);
        List<Map<String, Object>> sites = jdbc.queryForList("""
                SELECT name, tenant_id, status, pv_capacity_kw, storage_power_kw
                  FROM site WHERE id = ? AND deleted = 0 AND (tenant_id = ? OR ?)
                """, siteId, TenantContext.getTenantId(), TenantContext.isCrossTenant());
        if (sites.isEmpty()) {
            throw new BusinessException(404, "站点不存在");
        }
        return sites.getFirst();
    }

    private Map<String, Object> inspect(Long siteId, Map<String, Object> site) {
        Long tenantId = ((Number) site.get("tenant_id")).longValue();
        double pvKw = num(site.get("pv_capacity_kw"));
        double storageKw = num(site.get("storage_power_kw"));
        boolean active = ((Number) site.get("status")).intValue() == 1;

        // 设备：按产品品类统计总数/在线数
        Map<String, int[]> devices = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT p.category AS cat, COUNT(*) AS total, "
                        + "COUNT(*) FILTER (WHERE d.status = 'online') AS online "
                        + "FROM device_instance d JOIN product_template p ON p.id = d.product_id "
                        + "WHERE d.site_id = ? AND d.tenant_id = ? AND d.deleted = 0 AND p.deleted = 0 GROUP BY p.category",
                siteId, tenantId)) {
            devices.put(String.valueOf(r.get("cat")),
                    new int[]{((Number) r.get("total")).intValue(), ((Number) r.get("online")).intValue()});
        }

        List<Map<String, Object>> items = new ArrayList<>();
        if (!active) {
            items.add(item("activeSite", "站点状态", "todo", "启用站点后才可签认", null));
        }

        // 1 电表（计费电量唯一来源）
        int[] meter = devices.getOrDefault("meter", new int[]{0, 0});
        if (meter[0] > 0) {
            items.add(item("meter", "计量电表", "ok", meter[0] + " 台电表（" + meter[1] + " 台在线）", null));
        } else {
            items.add(item("meter", "计量电表", "todo",
                    "站点没有电表：日账单的电量取自电表累计读数，无法出账", "wizard"));
        }

        // 2 电价方案（站点专属优先，回退系统默认 site_id=0）
        Map<String, Object> own = firstScheme(siteId, tenantId);
        Map<String, Object> fallback = own == null ? firstScheme(0L, tenantId) : null;
        Map<String, Object> scheme = own != null ? own : fallback;
        if (own != null) {
            items.add(item("tariff", "电价方案", "ok", "站点方案：" + own.get("name"), null));
        } else if (fallback != null) {
            items.add(item("tariff", "电价方案", "warn",
                    "当前使用系统默认方案「" + fallback.get("name") + "」，建议按本站实际电价配置专属方案", "tariff"));
        } else {
            items.add(item("tariff", "电价方案", "todo", "没有任何生效的电价方案，无法出具日账单", "tariff"));
        }

        items.add(checkEnergyPricing(scheme));

        // 4 储能：站点登记了储能功率就应有 PCS
        if (storageKw > 0 || devices.containsKey("pcs")) {
            int[] pcs = devices.getOrDefault("pcs", new int[]{0, 0});
            items.add(pcs[0] > 0
                    ? item("pcs", "储能变流器", "ok", pcs[0] + " 台 PCS（" + pcs[1] + " 台在线）", null)
                    : item("pcs", "储能变流器", "todo",
                            "站点登记了储能功率 " + storageKw + " kW，但没有接入 PCS 设备", "wizard"));
        }

        // 5 光伏：站点登记了光伏容量就应有逆变器
        if (pvKw > 0) {
            int[] inv = devices.getOrDefault("inverter", new int[]{0, 0});
            items.add(inv[0] > 0
                    ? item("inverter", "光伏逆变器", "ok", inv[0] + " 台逆变器（" + inv[1] + " 台在线）", null)
                    : item("inverter", "光伏逆变器", "warn",
                            "站点登记了光伏容量 " + pvKw + " kW，但没有接入逆变器", "wizard"));
        }

        // 6 充电桩：有桩就应配充电定价，否则服务费收入按 0 计
        int[] charger = devices.getOrDefault("charger", new int[]{0, 0});
        if (charger[0] > 0) {
            Long pricing = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM evcs_pricing
                     WHERE site_id = ? AND tenant_id = ? AND enabled = 1 AND effective_date <= CURRENT_DATE
                    """, Long.class, siteId, tenantId);
            items.add(pricing != null && pricing > 0
                    ? item("evcsPricing", "充电定价", "ok", "已配置充电电费/服务费单价", null)
                    : item("evcsPricing", "充电定价", "warn",
                            charger[0] + " 台充电桩未配置充电定价：充电收入与服务费将按 0 计，请在站点列表「充电定价」配置",
                            null));
        }

        // 与计费设备集合一致，每台电表均须有窗口内的累计购电读数。
        MeterEvidence evidence = meterEvidence(siteId, tenantId);
        boolean fresh = meter[0] > 0 && evidence.freshCount() == meter[0];
        items.add(item("telemetry", "计量遥测", fresh ? "ok" : "todo",
                evidence.freshCount() + " / " + meter[0] + " 台电表近 24 小时上报了有效 importKwh",
                fresh ? null : "devices"));

        // 8 告警规则：本站专属或全站通用规则至少一条已启用
        Long rules = jdbc.queryForObject(
                "SELECT COUNT(*) FROM alert_rule WHERE tenant_id = ? AND enabled = 1 AND is_template = 0 "
                        + "AND (site_id = ? OR site_id IS NULL)", Long.class, tenantId, siteId);
        items.add(rules != null && rules > 0
                ? item("alertRule", "告警规则", "ok", rules + " 条规则生效", null)
                : item("alertRule", "告警规则", "warn", "没有生效的告警规则：设备异常不会触发告警", "alertRules"));

        // 9 站外通知：只在系统内弹窗，离开页面就收不到
        Long channels = jdbc.queryForObject(
                "SELECT COUNT(*) FROM alert_channel WHERE tenant_id = ? AND enabled = 1", Long.class, tenantId);
        items.add(channels != null && channels > 0
                ? item("channel", "站外通知", "ok", channels + " 个通知渠道", null)
                : item("channel", "站外通知", "warn",
                        "未配置站外通知渠道：告警只在系统内展示，请在「告警规则 → 通知渠道」配置", null));

        long todo = items.stream().filter(i -> "todo".equals(i.get("status"))).count();
        long warn = items.stream().filter(i -> "warn".equals(i.get("status"))).count();
        Long schemeId = scheme == null ? null : ((Number) scheme.get("id")).longValue();
        String fingerprint = fingerprint(siteId, tenantId, schemeId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("siteId", siteId);
        result.put("siteName", site.get("name"));
        result.put("ready", todo == 0);
        result.put("todoCount", todo);
        result.put("warnCount", warn);
        result.put("items", items);
        result.put("meterSampleAt", evidence.oldestNewestSampleAt());
        result.put("pcsInScope", storageKw > 0 || devices.containsKey("pcs"));
        result.put("configFingerprint", fingerprint);
        result.put("simulation", latest(siteId, tenantId, "simulation", fingerprint));
        result.put("field", latest(siteId, tenantId, "field", fingerprint));
        return result;
    }

    /** 用一致的配置和计量快照签认。再次读取时按当前配置摘要标记历史记录。 */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> signOff(Long siteId, SiteCommissioningRequest req) {
        Long user = TenantContext.getUserId();
        if (user == null) {
            throw new BusinessException(403, "签认需要登录用户");
        }
        Map<String, Object> site = visibleSite(siteId);
        if (req == null || req.mode() == null || !MODES.contains(req.mode())) {
            throw new BusinessException(400, "签认类型须为模拟演练或现场验收");
        }
        String semantics = req.pcsSemantics();
        if (semantics == null || !PCS_SEMANTICS.contains(semantics)) {
            throw new BusinessException(400, "请选择 PCS 计量口径");
        }
        String points = requiredRef(req.pointsRef(), "点表");
        String metering = requiredRef(req.meteringRef(), "计量及倍率");
        String notice = requiredRef(req.notificationRef(), "通知");
        Map<String, Object> inspection = inspect(siteId, site);
        if (!Boolean.TRUE.equals(inspection.get("ready"))) {
            throw new BusinessException(409, "请先补齐站点配置及计量遥测");
        }
        String fingerprint = (String) inspection.get("configFingerprint");
        if (!fingerprint.equals(req.configFingerprint())) {
            throw new BusinessException(409, "验收依据已变更，请刷新后重新核对配置");
        }
        boolean pcsInScope = Boolean.TRUE.equals(inspection.get("pcsInScope"));
        if (pcsInScope == "notApplicable".equals(semantics)) {
            throw new BusinessException(400, pcsInScope ? "本站有储能或 PCS，请选择实际计量口径" : "本站无 PCS，请选不适用");
        }
        if ("field".equals(req.mode()) && pcsInScope && !"incremental".equals(semantics)) {
            throw new BusinessException(409, "现场验收要求核实 PCS 为逐次增量口径，当前收益按增量求和");
        }
        Long tenantId = ((Number) site.get("tenant_id")).longValue();
        return jdbc.queryForMap("""
                INSERT INTO site_commissioning(tenant_id, site_id, mode, config_fingerprint,
                    points_ref, metering_ref, notification_ref, pcs_semantics, meter_sample_at, signed_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING id, signed_at
                """, tenantId, siteId, req.mode(), fingerprint, points, metering, notice, semantics,
                inspection.get("meterSampleAt"), user);
    }

    private static String requiredRef(String ref, String name) {
        if (ref == null || ref.isBlank() || ref.strip().length() > 200) {
            throw new BusinessException(400, name + "证据编号或说明须为 1–200 字");
        }
        return ref.strip();
    }

    private Map<String, Object> latest(Long siteId, Long tenantId, String mode, String fingerprint) {
        return jdbc.query("""
                SELECT id, points_ref, metering_ref, notification_ref, pcs_semantics, meter_sample_at,
                       signed_by, signed_at, config_fingerprint = ? AS matches_config
                  FROM site_commissioning WHERE tenant_id = ? AND site_id = ? AND mode = ?
                 ORDER BY id DESC LIMIT 1
                """, rs -> {
            if (!rs.next()) return null;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getLong("id"));
            row.put("pointsRef", rs.getString("points_ref"));
            row.put("meteringRef", rs.getString("metering_ref"));
            row.put("notificationRef", rs.getString("notification_ref"));
            row.put("pcsSemantics", rs.getString("pcs_semantics"));
            row.put("meterSampleAt", rs.getObject("meter_sample_at", OffsetDateTime.class));
            row.put("signedBy", rs.getLong("signed_by"));
            row.put("signedAt", rs.getObject("signed_at", OffsetDateTime.class));
            row.put("matchesConfig", rs.getBoolean("matches_config"));
            return row;
        }, fingerprint, tenantId, siteId, mode);
    }

    private Map<String, Object> checkEnergyPricing(Map<String, Object> scheme) {
        if (scheme == null) {
            return item("tou", "电度计价配置", "todo", "需先有电价方案", "tariff");
        }
        long id = ((Number) scheme.get("id")).longValue();
        return switch ((String) scheme.get("mode")) {
            case "tou" -> completeTou(id)
                    ? item("tou", "分时电价时段", "ok", "时段连续且互不重叠", null)
                    : item("tou", "分时电价时段", "todo", "请补齐全天时段并检查单价和时段重叠", "tariff");
            case "stepped" -> completeSteps(id)
                    ? item("tou", "阶梯电价", "ok", "从零起算，末档上不封顶", null)
                    : item("tou", "阶梯电价", "todo", "请配置从零起算的连续阶梯，末档上限留空", "tariff");
            default -> item("tou", "电度计价配置", "todo", "电度计费需要分时或阶梯方案", "tariff");
        };
    }

    private boolean completeTou(long schemeId) {
        // 拆开跨午夜的时段，最后一段兼容费率表单使用的 23:59:59 收口。
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                WITH periods AS (
                    SELECT extract(epoch FROM start_time) AS starts, extract(epoch FROM end_time) AS ends,
                           period_type, price FROM tariff_tou_period WHERE scheme_id = ?
                ), spans AS (
                    SELECT starts, CASE WHEN ends < starts THEN 86400 ELSE ends END AS ends FROM periods
                    UNION ALL SELECT 0, ends FROM periods WHERE ends < starts AND ends > 0
                ), ordered AS (
                    SELECT starts, ends, lag(ends, 1, 0::numeric) OVER (ORDER BY starts, ends) AS previous_end
                      FROM spans
                )
                SELECT COALESCE(bool_and(starts = previous_end AND starts < ends) AND max(ends) >= 86399, false)
                   AND NOT EXISTS (SELECT FROM periods WHERE price < 0 OR price = 'NaN'::numeric
                                    OR period_type NOT IN ('peak', 'flat', 'valley')) FROM ordered
                """, Boolean.class, schemeId));
    }

    private boolean completeSteps(long schemeId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                WITH ordered AS (
                    SELECT lower_kwh, upper_kwh, price,
                           lag(upper_kwh, 1, 0::numeric) OVER (ORDER BY upper_kwh NULLS LAST, id) AS previous_upper
                      FROM tariff_step WHERE scheme_id = ?
                )
                SELECT count(*) FILTER (WHERE upper_kwh IS NULL) = 1
                   AND bool_and(lower_kwh = previous_upper AND (upper_kwh IS NULL OR upper_kwh > lower_kwh)
                                AND upper_kwh IS DISTINCT FROM 'NaN'::numeric AND price >= 0 AND price <> 'NaN'::numeric)
                  FROM ordered
                """, Boolean.class, schemeId));
    }

    private record MeterEvidence(int freshCount, OffsetDateTime oldestNewestSampleAt) {}

    private MeterEvidence meterEvidence(Long siteId, Long tenantId) {
        return jdbc.queryForObject("""
                SELECT count(t.time) AS fresh, min(t.time) AS oldest
                  FROM device_instance d JOIN product_template p ON p.id = d.product_id
                  LEFT JOIN LATERAL (
                    SELECT time, count(value) = count(*) AND min(value) = max(value)
                                 AND min(value) >= 0 AND min(value) <> 'NaN'::numeric AS valid
                      FROM device_telemetry
                     WHERE device_sn = d.sn AND site_id = d.site_id AND metric = 'importKwh'
                       AND time BETWEEN now() - INTERVAL '24 hours' AND now()
                     GROUP BY time ORDER BY time DESC LIMIT 1
                  ) t ON t.valid
                 WHERE d.site_id = ? AND d.tenant_id = ? AND d.deleted = 0 AND p.deleted = 0 AND p.category = 'meter'
                """, (rs, n) -> new MeterEvidence(rs.getInt("fresh"), rs.getObject("oldest", OffsetDateTime.class)),
                siteId, tenantId);
    }

    /** 稳定顺序，仅纳入配置字段。渠道的配置变更用更新时间识别。 */
    private String fingerprint(Long siteId, Long tenantId, Long schemeId) {
        return jdbc.queryForObject("""
                WITH target AS (SELECT ?::bigint AS site_id, ?::bigint AS tenant_id, ?::bigint AS tariff_id),
                     devices AS (SELECT d.id, d.sn, d.protocol, d.product_id FROM device_instance d, target a
                                 WHERE d.site_id = a.site_id AND d.tenant_id = a.tenant_id AND d.deleted = 0),
                     products AS (SELECT id, category, thing_model_json, status, deleted FROM product_template
                                  WHERE id IN (SELECT product_id FROM devices))
                SELECT encode(sha256(convert_to(jsonb_build_array(
                    (SELECT jsonb_build_array(id, type, status, capacity_kw, transformer_kva, pv_capacity_kw, storage_power_kw)
                       FROM site WHERE id = a.site_id),
                    (SELECT jsonb_agg(to_jsonb(d) ORDER BY d.id) FROM devices d),
                    (SELECT jsonb_agg(to_jsonb(p) ORDER BY p.id) FROM products p),
                    (SELECT jsonb_agg(to_jsonb(m) ORDER BY m.id) FROM thing_register_map m
                      WHERE m.product_id IN (SELECT id FROM products)),
                    (SELECT to_jsonb(s) FROM tariff_scheme s WHERE s.id = a.tariff_id),
                    (SELECT jsonb_agg(to_jsonb(p) ORDER BY p.id) FROM tariff_tou_period p WHERE p.scheme_id = a.tariff_id),
                    (SELECT jsonb_agg(to_jsonb(t) ORDER BY t.id) FROM tariff_step t WHERE t.scheme_id = a.tariff_id),
                    (SELECT jsonb_agg(to_jsonb(t) ORDER BY t.id) FROM tariff_demand t WHERE t.scheme_id = a.tariff_id),
                    (SELECT jsonb_agg(to_jsonb(r) ORDER BY r.id) FROM alert_rule r
                      WHERE r.tenant_id = a.tenant_id AND (r.site_id = a.site_id OR r.site_id IS NULL) AND r.is_template = 0),
                    (SELECT jsonb_agg(jsonb_build_array(c.id, c.type, c.enabled, c.min_level, c.update_time) ORDER BY c.id)
                       FROM alert_channel c WHERE c.tenant_id = a.tenant_id),
                    (SELECT jsonb_agg(to_jsonb(p) ORDER BY p.id) FROM evcs_pricing p
                      WHERE p.tenant_id = a.tenant_id AND p.site_id = a.site_id AND p.enabled = 1)
                )::text, 'UTF8')), 'hex') FROM target a
                """, String.class, siteId, tenantId, schemeId);
    }

    /** 站点（或 site_id=0 系统默认）当前生效的非模板方案：effective_date 不晚于今天的最新一条。 */
    private Map<String, Object> firstScheme(Long siteId, Long tenantId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT id, name, mode FROM tariff_scheme
                 WHERE site_id = ? AND is_template = 0 AND deleted = 0 AND effective_date <= CURRENT_DATE
                   AND (tenant_id = ? OR (site_id = 0 AND tenant_id = 1))
                 ORDER BY (tenant_id = ?) DESC, effective_date DESC, id DESC LIMIT 1
                """, siteId, tenantId, tenantId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static Map<String, Object> item(String key, String label, String status, String detail, String action) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("status", status);
        m.put("detail", detail);
        m.put("action", action);
        return m;
    }

    private static double num(Object o) {
        if (o instanceof BigDecimal b) {
            return b.doubleValue();
        }
        return o instanceof Number n ? n.doubleValue() : 0;
    }
}
