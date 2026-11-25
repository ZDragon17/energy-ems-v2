-- 收口双实例竞态：策略评估指纹唯一性（TECH-DEBT 横向扩展批次残余 372 行）。
-- 根因：应用层"查最近一次 → 判断指纹 → 插入"非原子，双实例首次评估各落一条重复行。
-- 修复：独立列 input_fingerprint + 唯一索引，让 DB 成为最后防线；
--       应用层插入改 ON CONFLICT DO NOTHING，冲突即视为"另一实例已评估"。
--
-- 非破坏性：不删除任何历史评估行。历史 detail_json 里的指纹回填到新列；
--           若历史恰有同 (strategy_id, fingerprint) 重复（双实例旧代码所致），
--           部分唯一索引无法在重复上建立——用 DISTINCT ON 只让最新一行带指纹，
--           较早重复行的 input_fingerprint 置 NULL（不进部分索引、数据本身仍在）。
ALTER TABLE strategy_evaluation ADD COLUMN IF NOT EXISTS input_fingerprint VARCHAR(64);

-- 回填：从 detail_json 提取 inputFingerprint（旧口径行无该字段或非法 JSON → NULL）
UPDATE strategy_evaluation
SET input_fingerprint = NULLIF((detail_json::json) ->> 'inputFingerprint', '')
WHERE input_fingerprint IS NULL AND detail_json IS NOT NULL
  AND detail_json ~ '^\s*\{';  -- 仅对形如 JSON 对象的明细尝试转换

-- 去重：同 (strategy_id, input_fingerprint) 只保留最新一行带指纹，
--       其余置 NULL（仅清指纹标记，评估数据与明细完整保留）。
UPDATE strategy_evaluation e
SET input_fingerprint = NULL
WHERE e.input_fingerprint IS NOT NULL
  AND e.id NOT IN (
    SELECT DISTINCT ON (strategy_id, input_fingerprint) id
    FROM strategy_evaluation
    WHERE input_fingerprint IS NOT NULL
    ORDER BY strategy_id, input_fingerprint, create_time DESC, id DESC
  );

-- 部分唯一索引：NULL 指纹（无指纹历史行）不受约束，新写入的指纹行物理去重。
CREATE UNIQUE INDEX IF NOT EXISTS uk_strategy_eval_fingerprint
    ON strategy_evaluation (strategy_id, input_fingerprint)
    WHERE input_fingerprint IS NOT NULL;

COMMENT ON COLUMN strategy_evaluation.input_fingerprint IS
    '评估输入指纹(SHA-256)，与 strategy_id 组成部分唯一索引，防双实例重复评估';
