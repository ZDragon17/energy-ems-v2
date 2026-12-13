-- V77: 工单事件 outbox（横向扩展批次 §1）
-- 状态机 pending | parked + 认领租约 claimed_until/claim_token + 退避 next_attempt_at
-- 中继（单实例）：SKIP LOCKED 认领 → 发送 → 令牌 CAS 写回；清扫到顶置 parked

CREATE TABLE IF NOT EXISTS work_order_event_outbox (
    id              BIGSERIAL PRIMARY KEY,
    order_id        BIGINT       NOT NULL,
    tenant_id       BIGINT       NOT NULL,
    site_id         BIGINT,
    action          VARCHAR(32)  NOT NULL,
    payload         VARCHAR(4000) NOT NULL,
    publish_state   VARCHAR(16)  NOT NULL DEFAULT 'pending',
    publish_attempts INT         NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ,
    claimed_until   TIMESTAMPTZ,
    claim_token     UUID,
    published_at    TIMESTAMPTZ,
    create_time     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_outbox_state CHECK (publish_state IN ('pending', 'parked'))
);

CREATE INDEX IF NOT EXISTS idx_outbox_claim
    ON work_order_event_outbox (publish_state, next_attempt_at, claimed_until)
    WHERE published_at IS NULL;
