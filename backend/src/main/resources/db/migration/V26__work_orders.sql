-- V26: 运维工单（告警 → 工单 → 处理闭环）
-- 影响范围：仅新增两张表，不改任何既有表/数据；对既有功能零影响。
-- 回滚：DROP TABLE IF EXISTS work_order_event; DROP TABLE IF EXISTS work_order;
--      （回滚后工单页 404；alert_record 不受影响——工单只引用其 id，不回写）

CREATE TABLE IF NOT EXISTS work_order (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT      NOT NULL DEFAULT 1,
    site_id         BIGINT      NOT NULL,
    alert_record_id BIGINT,                         -- 来源告警（手工建单为空）
    title           VARCHAR(128) NOT NULL,
    description     VARCHAR(512),
    assignee_id     BIGINT,                         -- 处理人 sys_user.id（可空=未派单）
    status          VARCHAR(16)  NOT NULL DEFAULT 'open',   -- open/processing/resolved/closed
    priority        VARCHAR(8)   NOT NULL DEFAULT 'normal', -- urgent/high/normal/low
    deadline        TIMESTAMP,
    resolve_note    VARCHAR(512),
    create_by       BIGINT,
    create_time     TIMESTAMP    NOT NULL DEFAULT now(),
    update_time     TIMESTAMP    NOT NULL DEFAULT now(),
    finish_time     TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_work_order_site ON work_order(site_id, status);

CREATE TABLE IF NOT EXISTS work_order_event (
    id          BIGSERIAL PRIMARY KEY,
    order_id    BIGINT      NOT NULL,
    action      VARCHAR(16) NOT NULL,               -- create/assign/start/resolve/close
    from_status VARCHAR(16),
    to_status   VARCHAR(16),
    operator_id BIGINT,
    note        VARCHAR(512),
    create_time TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_work_order_event ON work_order_event(order_id);

COMMENT ON TABLE work_order IS '运维工单：告警一键转单或手工建单，状态机 open→processing→resolved→closed';
COMMENT ON TABLE work_order_event IS '工单流转留痕（动作/前后状态/操作人/备注）';
