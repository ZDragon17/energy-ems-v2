-- =====================================================================
-- V62 VPP 结算历史版本 + 签约解约生效日（G2-C 已批准契约）
--
-- 仅新增可空列 / 元数据默认值 / 唯一索引替换；不重写存量行、不重算金额、
-- 不自动冲正、不回填历史快照或解约日期。
--   1. 存量 vpp_settlement 行获得 bill_version=1 / lifecycle='current'，
--      仅表达“现存一行的版本身份”，不代表历史输入已被审核。
--   2. created_at / operator_id / input_snapshot / input_fingerprint /
--      correction_reason / reversed_of 保持 NULL（证据不足不补造）。
--   3. vpp_signing.termination_effective_date 保持 NULL（旧 terminated 未知日期
--      显示“待核实”，不猜测今天/endDate）。
--
-- 唯一约束替换（V13 的 uk_vpp_settlement_signing_period 批准后替换）：
--   (signing_id, period, bill_version) 唯一 + 同签约同周期仅一个 current。
--   V13 已保证 (signing_id, period) 无重复，替换后不会冲突。
--
-- 影响范围：三张 VPP 表仅加法变更；索引替换对存量数据无冲突（先决条件同上）。
-- 回滚：不能退回“无 lifecycle 过滤”的旧应用包（会重复计费/展示历史版本）；
--   仅可回退应用代码到保留 current 过滤的兼容版本。结构回退需独立归档对账后
--   再次批准：DROP INDEX uk_vpp_settlement_signing_period_version,
--   uk_vpp_settlement_current_per_period, uk_vpp_settlement_request_id;
--   新增列默认保留（DROP COLUMN 会丢失修订证据）。
-- =====================================================================

-- ---------- 1. 签约解约生效日：自该日 00:00 起无效，最后有效日为其前一天 ----------
ALTER TABLE vpp_signing ADD COLUMN IF NOT EXISTS termination_effective_date DATE;
COMMENT ON COLUMN vpp_signing.termination_effective_date IS
    '解约生效日：自该日 00:00 起无效（最后有效日=该日前一天）；NULL=未登记或历史终止日待核实';

-- ---------- 2. 结算历史版本与修订追溯字段 ----------
ALTER TABLE vpp_settlement ADD COLUMN IF NOT EXISTS bill_version INT NOT NULL DEFAULT 1;
ALTER TABLE vpp_settlement ADD COLUMN IF NOT EXISTS lifecycle VARCHAR(16) NOT NULL DEFAULT 'current';
ALTER TABLE vpp_settlement ADD COLUMN IF NOT EXISTS reversed_of BIGINT;
ALTER TABLE vpp_settlement ADD COLUMN IF NOT EXISTS request_id UUID;
ALTER TABLE vpp_settlement ADD COLUMN IF NOT EXISTS input_snapshot JSONB;
ALTER TABLE vpp_settlement ADD COLUMN IF NOT EXISTS input_fingerprint CHAR(64);
ALTER TABLE vpp_settlement ADD COLUMN IF NOT EXISTS correction_reason VARCHAR(255);
ALTER TABLE vpp_settlement ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ;
ALTER TABLE vpp_settlement ADD COLUMN IF NOT EXISTS operator_id BIGINT;

COMMENT ON COLUMN vpp_settlement.bill_version IS '同签约同周期版本号，从 1 起递增';
COMMENT ON COLUMN vpp_settlement.lifecycle IS 'current=当前有效版本 / superseded=历史版本（永久可查）';
COMMENT ON COLUMN vpp_settlement.reversed_of IS '本版本修订/替代的原结算ID（同签约同周期）';
COMMENT ON COLUMN vpp_settlement.request_id IS '客户端 UUID 幂等键（修订请求），非 NULL 唯一';
COMMENT ON COLUMN vpp_settlement.input_snapshot IS '首结/修订输入快照：签约容量、有效区间、单价来源、参与调度ID与值、算法标识；NULL=迁移前历史单';
COMMENT ON COLUMN vpp_settlement.input_fingerprint IS '修订输入 SHA-256（64 位小写 hex）';
COMMENT ON COLUMN vpp_settlement.correction_reason IS '修订原因（1..255 字符）';
COMMENT ON COLUMN vpp_settlement.created_at IS '版本创建时间；NULL=迁移前历史单（不以迁移时刻回填）';
COMMENT ON COLUMN vpp_settlement.operator_id IS '版本创建操作者；NULL=迁移前历史单';

-- 版本身份约束：lifecycle 仅 current/superseded，版本号从 1 起
ALTER TABLE vpp_settlement
    ADD CONSTRAINT ck_vpp_settlement_lifecycle CHECK (lifecycle IN ('current', 'superseded'));
ALTER TABLE vpp_settlement
    ADD CONSTRAINT ck_vpp_settlement_bill_version CHECK (bill_version >= 1);

-- ---------- 3. 调度冲销标记：更正撤销保留原行，不物理删除 ----------
ALTER TABLE vpp_dispatch ADD COLUMN IF NOT EXISTS voided BOOLEAN NOT NULL DEFAULT FALSE;
COMMENT ON COLUMN vpp_dispatch.voided IS '更正冲销标记：TRUE=已通过修订撤销；原行保留可追溯，不物理删除';

-- ---------- 4. 唯一索引替换：(signing_id, period) → (signing_id, period, bill_version) ----------
DROP INDEX IF EXISTS uk_vpp_settlement_signing_period;

CREATE UNIQUE INDEX uk_vpp_settlement_signing_period_version
    ON vpp_settlement(signing_id, period, bill_version);

-- 同签约同周期最多一个 current（部分唯一索引是并发下不漏算的最终兜底）
CREATE UNIQUE INDEX uk_vpp_settlement_current_per_period
    ON vpp_settlement(signing_id, period)
    WHERE lifecycle = 'current';

-- request_id 幂等键：PostgreSQL 唯一索引允许多个 NULL
CREATE UNIQUE INDEX uk_vpp_settlement_request_id
    ON vpp_settlement(request_id);
