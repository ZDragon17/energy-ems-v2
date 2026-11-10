-- =====================================================================
-- M4.4 AI 策略服务底座：版本化策略 + 灰度 + 离线评估记录
-- 全部为新增表，不动既有结构与数据。
-- =====================================================================

CREATE TABLE dispatch_strategy (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT       NOT NULL DEFAULT 1,
    site_id       BIGINT       NOT NULL,
    name          VARCHAR(128) NOT NULL,
    version_no    INT          NOT NULL,               -- 站点内单调递增
    strategy_type VARCHAR(32)  NOT NULL DEFAULT 'rule', -- rule(规则) / rl(强化学习,预留)
    params_json   TEXT         NOT NULL DEFAULT '{}',   -- 参数（rule: 谷充峰放时段/功率比; rl: 模型引用）
    status        VARCHAR(16)  NOT NULL DEFAULT 'draft', -- draft / canary / active / retired
    canary_pct    INT          NOT NULL DEFAULT 0,      -- 灰度流量百分比
    created_by    BIGINT,
    create_time   TIMESTAMP    NOT NULL DEFAULT now(),
    update_time   TIMESTAMP    NOT NULL DEFAULT now(),
    UNIQUE (site_id, version_no)
);
CREATE INDEX idx_strategy_site_active ON dispatch_strategy(site_id, status);

CREATE TABLE strategy_evaluation (
    id            BIGSERIAL PRIMARY KEY,
    strategy_id   BIGINT      NOT NULL,
    eval_window_start DATE    NOT NULL,
    eval_window_end   DATE    NOT NULL,
    baseline_arbitrage  NUMERIC(14,2) NOT NULL,   -- 基线(现行策略)套利
    strategy_arbitrage  NUMERIC(14,2) NOT NULL,   -- 评估策略套利
    improvement_pct     NUMERIC(8,4),             -- 提升比例
    sample_days        INT       NOT NULL,
    detail_json   TEXT,
    create_time   TIMESTAMP   NOT NULL DEFAULT now()
);
