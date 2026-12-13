-- V24: 虚拟点位（虚拟电表 / 公式计算）
-- 影响范围：仅新增表，不改任何既有表/数据；对既有功能零影响。
-- 回滚：DROP TABLE IF EXISTS computed_point;
--      （回滚后前端虚拟点位页报 404，主流程不受影响；公式仅派生展示，无下游消费）

CREATE TABLE IF NOT EXISTS computed_point (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT       NOT NULL DEFAULT 1,
    site_id     BIGINT       NOT NULL,
    code        VARCHAR(64)  NOT NULL,              -- 站点内唯一；表达式里用 {code} 引用原始 metric
    name        VARCHAR(128) NOT NULL,
    expression  VARCHAR(512) NOT NULL,              -- 受限公式（语法见 compute/FormulaParser）
    unit        VARCHAR(16),
    period      VARCHAR(8)   NOT NULL DEFAULT 'hour',  -- hour | day（day 仅支持 SUM 聚合）
    aggregation VARCHAR(8)   NOT NULL DEFAULT 'SUM',   -- SUM（电量类）| AVG（功率类，仅 hour）
    enabled     SMALLINT     NOT NULL DEFAULT 1,
    deleted     SMALLINT     NOT NULL DEFAULT 0,
    create_time TIMESTAMPTZ  NOT NULL DEFAULT now(),
    update_time TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (site_id, code)
);
COMMENT ON TABLE computed_point IS '虚拟点位：受限公式对站点遥测指标的派生计算（D=d1+d2+d3 类场景）';
