package com.energy.platform;

import cn.dev33.satoken.annotation.SaCheckRole;
import com.energy.common.result.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 平台运营概览——平台方专属（复审 P1-1）。
 *
 * <p>SQL 为全平台聚合且 licenseExpiring 返回其他租户的 tenant_id/授权明细，
 * 仅靠模块门（admin=FREE 恒过）不足，必须类级限定 SUPER_ADMIN 角色。</p>
 */
@RestController
@RequestMapping("/api/platform")
@SaCheckRole("SUPER_ADMIN")
@RequiredArgsConstructor
public class PlatformOverviewController {

    private final JdbcTemplate jdbcTemplate;

    @GetMapping("/overview")
    public Result<Map<String, Object>> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tenantCount", count("SELECT COUNT(*) FROM sys_tenant WHERE deleted = 0"));
        out.put("siteCount", count("SELECT COUNT(*) FROM site WHERE deleted = 0"));
        out.put("deviceCount", count("SELECT COUNT(*) FROM device_instance WHERE deleted = 0"));
        out.put("deviceOnline", count(
                "SELECT COUNT(*) FROM device_instance WHERE deleted = 0 AND status = 'online'"));
        out.put("alertActive", count(
                "SELECT COUNT(*) FROM alert_record WHERE status = 'active'"));

        // 授权到期提醒（30 天内到期 + 已过期未续的 premium 积木——复审 P3-11：
        // 已过期恰是最需要续费的租户，不能漏出提醒表）
        List<Map<String, Object>> expiring = jdbcTemplate.queryForList(
                "SELECT tm.tenant_id, tm.module_code, tm.module_name, tm.expires_at, "
                        + "(tm.expires_at < now()) AS expired "
                        + "FROM tenant_module tm "
                        + "WHERE tm.enabled = 1 AND tm.expires_at IS NOT NULL "
                        + "AND tm.expires_at < now() + interval '30 days' "
                        + "ORDER BY tm.expires_at LIMIT 100");
        out.put("licenseExpiring", expiring);

        // 租户开通全景：每租户代表名 + 站点数 + 开通模块明细（含到期）——平台运营方"各自是什么系统、何时到期"
        Map<Long, String> tenantName = new LinkedHashMap<>();
        // 主表 sys_tenant 为准（客户名）；V48 迁移后既有租户均已有主表行
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT t.id, t.name FROM sys_tenant t WHERE t.deleted = 0 ORDER BY t.id")) {
            tenantName.put(((Number) r.get("id")).longValue(), (String) r.get("name"));
        }
        // 兜底：仍有 sys_user 但无主表行的孤儿租户，从用户聚合补代表名
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT tenant_id, MIN(COALESCE(NULLIF(nickname,''), username)) AS tenant_name "
                        + "FROM sys_user WHERE deleted = 0 GROUP BY tenant_id ORDER BY tenant_id")) {
            tenantName.putIfAbsent(((Number) r.get("tenant_id")).longValue(), (String) r.get("tenant_name"));
        }
        Map<Long, Long> siteCount = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT tenant_id, COUNT(*) AS c FROM site WHERE deleted = 0 GROUP BY tenant_id")) {
            siteCount.put(((Number) r.get("tenant_id")).longValue(), ((Number) r.get("c")).longValue());
        }
        Map<Long, List<Map<String, Object>>> tenantModules = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT tenant_id, module_code, module_name, expires_at FROM tenant_module "
                        + "WHERE enabled = 1 ORDER BY tenant_id, sort")) {
            Long tid = ((Number) r.get("tenant_id")).longValue();
            tenantModules.computeIfAbsent(tid, k -> new ArrayList<>()).add(r);
        }
        Set<Long> allTenants = new TreeSet<>(tenantName.keySet());
        allTenants.addAll(tenantModules.keySet());
        List<Map<String, Object>> tenants = new ArrayList<>();
        for (Long tid : allTenants) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tenant_id", tid);
            row.put("tenant_name", tenantName.getOrDefault(tid, "租户 " + tid));
            row.put("site_count", siteCount.getOrDefault(tid, 0L));
            row.put("modules", tenantModules.getOrDefault(tid, List.of()));
            tenants.add(row);
        }
        out.put("tenants", tenants);

        // 平台告警（最近 10 条未恢复，全租户）
        out.put("recentAlerts", jdbcTemplate.queryForList(
                "SELECT tenant_id, site_id, level, message, occur_time FROM alert_record "
                        + "WHERE status = 'active' ORDER BY occur_time DESC LIMIT 10"));
        return Result.success(out);
    }

    private long count(String sql) {
        Long v = jdbcTemplate.queryForObject(sql, Long.class);
        return v == null ? 0 : v;
    }
}
