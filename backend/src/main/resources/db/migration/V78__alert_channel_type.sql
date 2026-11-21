-- V78: 告警通知渠道多类型化
--
-- 背景：alert_channel 此前只有通用 webhook 一种语义（自定 payload + X-Webhook-Secret），
-- 客户无接收端时告警触达不到人。本迁移加 type 列区分平台协议：
--   webhook      通用 webhook（现状，url + X-Webhook-Secret 自定 payload）
--   wechat_work  企业微信群机器人（markdown 消息）
--   dingtalk     钉钉群机器人（markdown + secret 列复用为加签密钥）
--   feishu       飞书群机器人（text 消息；仅支持无签名机器人——开启签名校验的飞书机器人会被拒，secret 被忽略）
--   email        邮件（config 存收件人列表；SMTP 发送器接口预留，默认日志实现）
-- url/secret 列对 webhook 系协议继续使用；email 无 HTTP 目标，url 列由服务层存占位 "-"（见文件尾注）。
--
-- 影响范围：加 1 列 + 1 JSONB 列 + CHECK 白名单；存量行回填 'webhook'（行为零变化）。
-- 回滚：ALTER TABLE alert_channel DROP COLUMN IF EXISTS type; ALTER TABLE alert_channel DROP COLUMN IF EXISTS config;

ALTER TABLE alert_channel ADD COLUMN IF NOT EXISTS type VARCHAR(16);
UPDATE alert_channel SET type = 'webhook' WHERE type IS NULL;
ALTER TABLE alert_channel
    ALTER COLUMN type SET NOT NULL,
    ALTER COLUMN type SET DEFAULT 'webhook',
    ADD CONSTRAINT ck_alert_channel_type CHECK (type IN ('webhook', 'wechat_work', 'dingtalk', 'feishu', 'email')),
    ADD COLUMN IF NOT EXISTS config JSONB NOT NULL DEFAULT '{}'::jsonb;

COMMENT ON COLUMN alert_channel.type IS '渠道类型：webhook=通用 / wechat_work=企业微信机器人 / dingtalk=钉钉机器人(加签) / feishu=飞书机器人 / email=邮件';
COMMENT ON COLUMN alert_channel.config IS '类型扩展配置：email 存 {"recipients":[...]}; 其余类型预留';
-- email 渠道不需要 url，其余必须有：由服务层校验（url 列已有 NOT NULL，email 渠道存占位 "-" 由服务层转换为 null 目标）
