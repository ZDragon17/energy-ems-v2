-- V82: 收款登记幂等（request_key）与删除改撤销（revoked_at）
--
-- 背景（first-site 交付闭环）：前端收款登记对话框在网络重试/双击下会对同一笔
-- 收款发出多次请求。HTTP 层幂等不够——登记是写操作且改变账单状态（confirmed→
-- paid），重试必须收敛为同一行，而不是登记两笔。
--
-- 设计：
--   1) bill_payment 增加 request_key（客户端生成的稳定 UUID，前端同一对话框会话
--      重试时复用同一 key）。部分唯一索引约束所有非空 key（含已撤销行）：
--      (bill_monthly_id, request_key) WHERE request_key IS NOT NULL。
--      撤销是永久意图标记：撤销行继续占用该 key，DB 与服务层语义一致
--      （服务层 replayHit 对已撤销 key 显式 409，见 BillPaymentService）。
--   2) DELETE 接口改为撤销（revoked_at = now）：行保留，request_key 随行存活并
--      继续占用唯一索引，幂等重试落在已撤销行上仍能命中并正确 409；
--      撤销行不参与合计/列表。（物理删除会使 key 消失，重试会再插一行——违背
--      幂等承诺。）
--   3) 既有 reference 部分唯一索引（V79 uq_bill_payment_ref）保持不变：
--      撤销行仍占用 reference——外部流水号是不可复用的业务凭据，撤销后重用同号
--      视为可疑操作，显式 409 拒绝。
--
-- 服务端幂等语义（BillPaymentService.register）：
--   行锁内、状态门之前先查 (bill_monthly_id, request_key)：
--     - 命中未撤销行且 payload 相同 → 直接返回既有行（200，不重复登记）；
--     - 命中且 payload 不同 → 409（key 冲突，禁止复用）；
--     - 命中已撤销行 → 409（该 key 已被撤销登记占用，须换新 key）；
--   paid 账单上的同 key 重放同样命中返回——幂等检查先于状态门。
--
-- 回滚：DROP INDEX IF EXISTS uq_bill_payment_request_key;
--       ALTER TABLE bill_payment DROP COLUMN IF EXISTS revoked_at, DROP COLUMN IF EXISTS request_key;

ALTER TABLE bill_payment ADD COLUMN IF NOT EXISTS request_key VARCHAR(36);
ALTER TABLE bill_payment ADD COLUMN IF NOT EXISTS revoked_at TIMESTAMPTZ;

CREATE UNIQUE INDEX IF NOT EXISTS uq_bill_payment_request_key
    ON bill_payment (bill_monthly_id, request_key)
    WHERE request_key IS NOT NULL;

COMMENT ON COLUMN bill_payment.request_key IS '客户端幂等键（UUID，可选）：同 key 同 payload 重放返回既有行；含撤销行在内全量唯一（撤销行永久占用 key）';
COMMENT ON COLUMN bill_payment.revoked_at IS '撤销时间（非空=已撤销）：撤销行不参与合计/列表，但继续占用 request_key 唯一索引（撤销是永久意图标记），行保留供幂等重放与审计';
