-- V72: 告警通知渠道同租户重名唯一约束（R132 走查）
-- 系统口径：命名资源同域重名一律 409（一次图同站重名 / 报表模板同站重名同款）。
-- 渠道名在通知规则选择器与渠道列表中作为标识展示，重名会产生选择歧义。
-- 现存数据无重名（R132 实证），直接建唯一索引。
CREATE UNIQUE INDEX IF NOT EXISTS uk_alert_channel_tenant_name
    ON alert_channel (tenant_id, name);
