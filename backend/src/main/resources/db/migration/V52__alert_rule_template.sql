-- V52: 告警规则模板化（复用 alert_rule 表）
-- 与电价模板（V43 tariff_scheme.is_template）同构：is_template=1 的平台行
-- （tenant_id=1、site_id/device_id 置空）由平台维护，客户在告警规则页参考并一键引用
-- （复制为 is_template=0、tenant_id=当前租户的规则）。
-- 注意：本迁移由脚本手动应用（运行时 flyway.target=47 不会自动执行 >47 的迁移）。
-- 回滚：ALTER TABLE alert_rule DROP COLUMN IF EXISTS is_template;
--       ALTER TABLE alert_rule DROP COLUMN IF EXISTS name;

ALTER TABLE alert_rule ADD COLUMN IF NOT EXISTS is_template INT NOT NULL DEFAULT 0;
ALTER TABLE alert_rule ADD COLUMN IF NOT EXISTS name VARCHAR(100);
COMMENT ON COLUMN alert_rule.is_template IS '1=平台告警规则模板（tenant_id=1、site/device 为空，仅平台维护）；0=租户规则';
COMMENT ON COLUMN alert_rule.name IS '名称（平台模板必填；租户规则可空）';
