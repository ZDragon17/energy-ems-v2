-- V98: 领域能力引擎的两处数据层纠错 + 事件类型登记补齐。
--
-- 1) gl_entry 唯一键过粗：V97 的 uk_gl_entry_identity 取
--    (tenant_id, site_id, entry_no, account_code, direction)，一张凭证里若同一科目
--    同方向出现两行（例如借方拆两个明细行），第二条会撞唯一键被误判为"凭证号重复"，
--    合法分录被拒是口径缺陷，改为凭证内行号唯一。
--
-- 2) 事件类型登记补齐：ai 域与 market 域的事件类型此前只在代码里使用，
--    未登记进 domain_type_catalog，与 domain_model 的"类型必须先登记"纪律不一致。
--
-- 幂等：ADD COLUMN IF NOT EXISTS / DROP INDEX IF EXISTS / CREATE INDEX IF NOT EXISTS；
--       回填按凭证内物理顺序编号，重复执行结果一致。

ALTER TABLE gl_entry
    ADD COLUMN IF NOT EXISTS line_no INT NOT NULL DEFAULT 0;

WITH numbered AS (
    SELECT id,
           ROW_NUMBER() OVER (
               PARTITION BY tenant_id, site_id, entry_no ORDER BY id
           ) AS row_index
      FROM gl_entry
)
UPDATE gl_entry g
   SET line_no = numbered.row_index
  FROM numbered
 WHERE g.id = numbered.id
   AND g.line_no = 0;

DROP INDEX IF EXISTS uk_gl_entry_identity;

CREATE UNIQUE INDEX IF NOT EXISTS uk_gl_entry_identity
    ON gl_entry (tenant_id, site_id, entry_no, line_no);

COMMENT ON COLUMN gl_entry.line_no IS
    '凭证内行号（从 1 起）；唯一键按 (租户, 站点, 凭证号, 行号)，允许同科目同方向多行';

INSERT INTO domain_type_catalog (domain, kind, type_code, description) VALUES
    ('ai', 'event', 'training_run', '训练任务状态流转留痕'),
    ('ai', 'event', 'experiment', '实验分流结果留痕'),
    ('ai', 'event', 'model_monitor', '模型漂移监控结果留痕'),
    ('market', 'event', 'market_clearing', '市场清算结果与历史快照留痕')
ON CONFLICT (domain, kind, type_code) DO NOTHING;
