-- V69: 告警站外通知渠道（租户级 webhook）
--
-- 背景：此前站外通知只有一个全局 webhook（环境变量 ALERT_WEBHOOK_URL），租户无法自配接收人，
-- 告警离开告警中心页就无人知晓。本表让租户管理员自配多个渠道（企业微信/钉钉/飞书机器人或运维网关），
-- 每个渠道可设最低推送级别；全局 webhook 保留作平台运维兜底。
--
-- 影响范围：新增 1 表，不改既有表/数据。
-- 回滚：DROP TABLE IF EXISTS alert_channel;

CREATE TABLE IF NOT EXISTS alert_channel (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT        NOT NULL,
    name        VARCHAR(64)   NOT NULL,
    url         VARCHAR(512)  NOT NULL,
    secret      VARCHAR(128),
    min_level   VARCHAR(16)   NOT NULL DEFAULT 'important',
    enabled     SMALLINT      NOT NULL DEFAULT 1,
    create_time TIMESTAMP     NOT NULL DEFAULT now(),
    update_time TIMESTAMP     NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_alert_channel_tenant ON alert_channel (tenant_id, enabled);
COMMENT ON TABLE alert_channel IS '告警站外通知渠道（租户级 webhook）';
COMMENT ON COLUMN alert_channel.min_level IS '最低推送级别：info=全部 / important=重要及以上 / urgent=仅紧急';
COMMENT ON COLUMN alert_channel.secret IS '随请求头 X-Webhook-Secret 发送；接口不回显';
