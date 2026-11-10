-- =====================================================================
-- M3 计费引擎底座：幂等补算任务 / 费率版本快照 / 多账期
-- 全部为新增表，不动既有结构与数据。
-- =====================================================================

-- ---------- 计费任务（M3.1：幂等补算框架） ----------
CREATE TABLE billing_job (
    id            BIGSERIAL PRIMARY KEY,
    job_id        VARCHAR(128) NOT NULL UNIQUE,        -- 幂等键: {type}:{siteId}:{period}:{version}
    tenant_id     BIGINT      NOT NULL DEFAULT 1,
    job_type      VARCHAR(32) NOT NULL,                -- daily_bill / monthly_bill / daily_revenue
    site_id       BIGINT      NOT NULL,
    period        VARCHAR(32) NOT NULL,                -- 日期或月份
    bill_version  INT         NOT NULL DEFAULT 1,      -- 补算轮次（费率变更后重算=新轮次）
    status        VARCHAR(16) NOT NULL DEFAULT 'pending', -- pending/running/success/failed
    result_snippet TEXT,                               -- 结果摘要（金额合计等）
    error_msg     TEXT,
    retry_count   INT         NOT NULL DEFAULT 0,
    lock_version  INT         NOT NULL DEFAULT 0,      -- 乐观锁（抢占 running）
    operator_id   BIGINT,                              -- 触发人（定时任务为 null）
    create_time   TIMESTAMP   NOT NULL DEFAULT now(),
    update_time   TIMESTAMP   NOT NULL DEFAULT now()
);
CREATE INDEX idx_billing_job_site_period ON billing_job(job_type, site_id, period);

-- ---------- 费率版本快照（M3.2：版本化费率） ----------
CREATE TABLE tariff_version_snapshot (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT       NOT NULL DEFAULT 1,
    site_id       BIGINT       NOT NULL,
    scheme_id     BIGINT       NOT NULL,
    version_no    INT          NOT NULL,               -- 站点内单调递增
    scheme_code   VARCHAR(64),
    snapshot_json TEXT         NOT NULL,               -- TOU 时段+单价/阶梯/需量完整序列化
    effective_date DATE        NOT NULL,
    create_time   TIMESTAMP    NOT NULL DEFAULT now(),
    UNIQUE (site_id, version_no)
);
CREATE INDEX idx_tariff_snapshot_lookup ON tariff_version_snapshot(site_id, effective_date);

-- ---------- 账期（M3.2：多账期并行） ----------
CREATE TABLE billing_period (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT       NOT NULL DEFAULT 1,
    site_id       BIGINT       NOT NULL,
    period_type   VARCHAR(16)  NOT NULL,               -- natural_month / billing_month / settlement_month
    period_start  DATE         NOT NULL,
    period_end    DATE         NOT NULL,
    status        VARCHAR(16)  NOT NULL DEFAULT 'draft', -- draft/reviewing/confirmed/locked/reversed
    create_time   TIMESTAMP    NOT NULL DEFAULT now(),
    update_time   TIMESTAMP    NOT NULL DEFAULT now(),
    UNIQUE (site_id, period_type, period_start)
);

-- ---------- 审计扩展（M3.4：冲正/红冲标记） ----------
-- bill_daily / revenue_daily 增补冲正标记（可空列，旧数据 null=未冲正）
ALTER TABLE bill_daily ADD COLUMN IF NOT EXISTS reversed_of BIGINT;
ALTER TABLE bill_daily ADD COLUMN IF NOT EXISTS reversal_reason VARCHAR(255);
ALTER TABLE revenue_daily ADD COLUMN IF NOT EXISTS reversed_of BIGINT;
ALTER TABLE revenue_daily ADD COLUMN IF NOT EXISTS reversal_reason VARCHAR(255);
