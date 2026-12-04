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
        out.putAll(jdbcTemplate.queryForMap("""
                SELECT (SELECT COUNT(*) FROM sys_tenant WHERE deleted = 0) AS "tenantCount",
                       (SELECT COUNT(*) FROM site WHERE deleted = 0) AS "siteCount",
                       COUNT(*) AS "deviceCount",
                       COUNT(*) FILTER (WHERE status = 'online') AS "deviceOnline",
                       (SELECT COUNT(*) FROM alert_record WHERE status = 'active') AS "alertActive"
                FROM device_instance WHERE deleted = 0
                """));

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

        // 主表名称优先，其次使用孤儿用户代表名；只有授权的租户仍须显示。
        Map<Long, Map<String, Object>> tenants = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("""
                WITH names AS (
                    SELECT id AS tenant_id, name AS tenant_name FROM sys_tenant WHERE deleted = 0
                    UNION ALL
                    SELECT u.tenant_id, MIN(COALESCE(NULLIF(u.nickname, ''), u.username))
                    FROM sys_user u
                    WHERE u.deleted = 0 AND NOT EXISTS (
                        SELECT 1 FROM sys_tenant t WHERE t.id = u.tenant_id AND t.deleted = 0
                    ) GROUP BY u.tenant_id
                ), tenants AS (
                    SELECT tenant_id FROM names UNION SELECT tenant_id FROM tenant_module WHERE enabled = 1
                ), sites AS (
                    SELECT tenant_id, COUNT(*) AS site_count FROM site WHERE deleted = 0 GROUP BY tenant_id
                )
                SELECT t.tenant_id, COALESCE(n.tenant_name, '租户 ' || t.tenant_id) AS tenant_name,
                       COALESCE(s.site_count, 0) AS site_count
                FROM tenants t LEFT JOIN names n USING (tenant_id) LEFT JOIN sites s USING (tenant_id)
                ORDER BY t.tenant_id
                """)) {
            tenants.put(((Number) row.get("tenant_id")).longValue(), row);
        }
        Map<Long, List<Map<String, Object>>> modules = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT tenant_id, module_code, module_name, expires_at FROM tenant_module "
                        + "WHERE enabled = 1 ORDER BY tenant_id, sort")) {
            Long tid = ((Number) r.get("tenant_id")).longValue();
            modules.computeIfAbsent(tid, k -> new ArrayList<>()).add(r);
        }
        tenants.forEach((id, row) -> row.put("modules", modules.getOrDefault(id, List.of())));
        out.put("tenants", List.copyOf(tenants.values()));

        // 平台告警（最近 10 条未恢复，全租户）
        out.put("recentAlerts", jdbcTemplate.queryForList(
                "SELECT tenant_id, site_id, level, message, occur_time FROM alert_record "
                        + "WHERE status = 'active' ORDER BY occur_time DESC LIMIT 10"));
        return Result.success(out);
    }
}
