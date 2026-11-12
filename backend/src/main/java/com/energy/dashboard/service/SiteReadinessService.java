package com.energy.dashboard.service;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
 * <p>只读聚合：仅用 SQL 读取各表（与 DashboardQueryService 同口径），不依赖其它模块的类。</p>
 */
@Service
@RequiredArgsConstructor
public class SiteReadinessService {

    private final JdbcTemplate jdbc;

    public Map<String, Object> check(Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        List<Map<String, Object>> sites = jdbc.queryForList(
                "SELECT name, tenant_id, pv_capacity_kw, storage_power_kw FROM site WHERE id = ? AND deleted = 0",
                siteId);
        if (sites.isEmpty()) {
            throw new BusinessException(404, "站点不存在");
        }
        Map<String, Object> site = sites.get(0);
        Long tenantId = ((Number) site.get("tenant_id")).longValue();
        double pvKw = num(site.get("pv_capacity_kw"));
        double storageKw = num(site.get("storage_power_kw"));

        // 设备：按产品品类统计总数/在线数
        Map<String, int[]> devices = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT p.category AS cat, COUNT(*) AS total, "
                        + "COUNT(*) FILTER (WHERE d.status = 'online') AS online "
                        + "FROM device_instance d JOIN product_template p ON p.id = d.product_id "
                        + "WHERE d.site_id = ? AND d.deleted = 0 GROUP BY p.category", siteId)) {
            devices.put(String.valueOf(r.get("cat")),
                    new int[]{((Number) r.get("total")).intValue(), ((Number) r.get("online")).intValue()});
        }

        List<Map<String, Object>> items = new ArrayList<>();

        // 1 电表（计费电量唯一来源）
        int[] meter = devices.getOrDefault("meter", new int[]{0, 0});
        if (meter[0] > 0) {
            items.add(item("meter", "计量电表", "ok", meter[0] + " 台电表（" + meter[1] + " 台在线）", null));
        } else {
            items.add(item("meter", "计量电表", "todo",
                    "站点没有电表：日账单的电量取自电表累计读数，无法出账", "wizard"));
        }

        // 2 电价方案（站点专属优先，回退系统默认 site_id=0）
        Map<String, Object> own = firstScheme(siteId);
        Map<String, Object> fallback = own == null ? firstScheme(0L) : null;
        Map<String, Object> scheme = own != null ? own : fallback;
        if (own != null) {
            items.add(item("tariff", "电价方案", "ok", "站点方案：" + own.get("name"), null));
        } else if (fallback != null) {
            items.add(item("tariff", "电价方案", "warn",
                    "当前使用系统默认方案「" + fallback.get("name") + "」，建议按本站实际电价配置专属方案", "tariff"));
        } else {
            items.add(item("tariff", "电价方案", "todo", "没有任何生效的电价方案，无法出具日账单", "tariff"));
        }

        // 3 分时时段（tou 方案必须有时段，否则分时电量与储能策略无法计算）
        if (scheme == null) {
            items.add(item("tou", "分时电价时段", "todo", "需先有电价方案", "tariff"));
        } else if (!"tou".equals(scheme.get("mode"))) {
            items.add(item("tou", "分时电价时段", "ok", "方案为非分时模式，无需配置时段", null));
        } else {
            Long periods = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM tariff_tou_period WHERE scheme_id = ?", Long.class,
                    ((Number) scheme.get("id")).longValue());
            items.add(periods != null && periods > 0
                    ? item("tou", "分时电价时段", "ok", periods + " 个分时时段", null)
                    : item("tou", "分时电价时段", "todo",
                            "方案没有分时时段：峰平谷电量、储能充放电建议无法计算", "tariff"));
        }

        // 4 储能：站点登记了储能功率就应有 PCS
        if (storageKw > 0) {
            int[] pcs = devices.getOrDefault("pcs", new int[]{0, 0});
            items.add(pcs[0] > 0
                    ? item("pcs", "储能变流器", "ok", pcs[0] + " 台 PCS（" + pcs[1] + " 台在线）", null)
                    : item("pcs", "储能变流器", "warn",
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
            Long pricing = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM evcs_pricing WHERE site_id = ? AND enabled = 1", Long.class, siteId);
            items.add(pricing != null && pricing > 0
                    ? item("evcsPricing", "充电定价", "ok", "已配置充电电费/服务费单价", null)
                    : item("evcsPricing", "充电定价", "warn",
                            charger[0] + " 台充电桩未配置充电定价：充电收入与服务费将按 0 计，请在站点列表「充电定价」配置",
                            null));
        }

        // 7 数据：近 24 小时是否收到过遥测
        Boolean telemetry = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM device_telemetry WHERE site_id = ? AND time > LOCALTIMESTAMP - INTERVAL '1 day')",
                Boolean.class, siteId);
        items.add(Boolean.TRUE.equals(telemetry)
                ? item("telemetry", "遥测数据", "ok", "近 24 小时有数据上报", null)
                : item("telemetry", "遥测数据", "warn",
                        "近 24 小时没有收到任何遥测：请检查设备的接入密钥、协议与网络", "devices"));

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
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("siteId", siteId);
        result.put("siteName", site.get("name"));
        result.put("ready", todo == 0);
        result.put("todoCount", todo);
        result.put("warnCount", warn);
        result.put("items", items);
        return result;
    }

    /** 站点（或 site_id=0 系统默认）当前生效的非模板方案：effective_date 不晚于今天的最新一条。 */
    private Map<String, Object> firstScheme(Long siteId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, name, mode FROM tariff_scheme WHERE site_id = ? AND is_template = 0 AND deleted = 0 "
                        + "AND effective_date <= CURRENT_DATE ORDER BY effective_date DESC, id DESC LIMIT 1", siteId);
        return rows.isEmpty() ? null : rows.get(0);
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
