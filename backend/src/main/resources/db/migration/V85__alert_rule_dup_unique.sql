-- 复审 CC-02：告警规则查重为 check-then-act（create 无事务注解），并发创建同条件
-- 启用规则会双双穿过 assertNoDuplicate 落两条重复规则（V74 按 rule_id 去重管不住
-- 不同 rule_id）。部分唯一索引兜底（软删/停用/模板行不占位）：
-- 函数唯一索引用 COALESCE 把 NULL 站点/设备归一为 0 参与比较。
CREATE UNIQUE INDEX IF NOT EXISTS uk_alert_rule_dup
    ON alert_rule (tenant_id, metric, op, threshold, COALESCE(site_id, 0), COALESCE(device_id, 0))
    WHERE enabled = 1 AND is_template = 0;
