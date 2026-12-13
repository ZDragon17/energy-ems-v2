-- V79: 账单确认与收款登记
--
-- 背景：bill_monthly 止于 generated（账单生成），客户确认/收款/发票全在系统外，
-- 「交付闭环」到「商业闭环」断链。本迁移：
--   1) bill_monthly.status 状态机扩为 generated → confirmed → paid（generated/confirmed 语义不变，
--      generated 为初始默认，confirmed 由既有代码写出的值复用为「客户已确认」）；
--   2) 新表 bill_payment 收款流水（多次部分收款、发票号登记）。
--
-- 与 billing_period 表的 draft/reviewing/confirmed/locked 状态机（账期控制）无关，勿混。
--
-- 影响范围：bill_monthly 不改列（status VARCHAR(16) 已足够）；新增 1 表。
-- 回滚：DROP TABLE IF EXISTS bill_payment;（status 值无需回滚，paid 行回到 confirmed 即可）

CREATE TABLE IF NOT EXISTS bill_payment (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT        NOT NULL,
    site_id         BIGINT        NOT NULL,
    bill_monthly_id BIGINT        NOT NULL,
    amount          DECIMAL(12,2) NOT NULL CHECK (amount > 0),
    paid_at         TIMESTAMPTZ   NOT NULL,
    method          VARCHAR(16)   NOT NULL,
    reference       VARCHAR(64),
    invoice_no      VARCHAR(64),
    invoice_at      TIMESTAMPTZ,
    note            VARCHAR(255),
    create_by       BIGINT,
    create_time     TIMESTAMP     NOT NULL DEFAULT now(),
    update_time     TIMESTAMP     NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_bill_payment_bill ON bill_payment (bill_monthly_id, create_time);
CREATE UNIQUE INDEX IF NOT EXISTS uq_bill_payment_ref ON bill_payment (bill_monthly_id, reference)
    WHERE reference IS NOT NULL;

COMMENT ON TABLE bill_payment IS '月账单收款流水：确认后的多次部分收款与发票号登记';
COMMENT ON COLUMN bill_payment.method IS '收款方式：bank/alipay/wechat/offline/other';
COMMENT ON COLUMN bill_payment.reference IS '外部流水号（可选，非空时同账单内唯一）';
COMMENT ON COLUMN bill_payment.invoice_no IS '发票号（可选）';
