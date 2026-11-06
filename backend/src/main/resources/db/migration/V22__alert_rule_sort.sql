-- V22: alert_rule 增加排序字段（画板拖拽排序持久化）
-- 纯增量字段：存量行 sort=0，列表按 sort, id 稳定排序；新规则默认排到末尾。

ALTER TABLE alert_rule ADD COLUMN IF NOT EXISTS sort INT NOT NULL DEFAULT 0;
CREATE INDEX IF NOT EXISTS idx_alert_rule_sort ON alert_rule (tenant_id, sort);
