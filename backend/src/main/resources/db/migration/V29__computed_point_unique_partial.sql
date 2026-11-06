-- V29: computed_point 唯一约束改为部分索引（排除软删行）
-- 背景：逻辑删除后 (site_id, code) 仍被已删行占用，同编码无法重建。
-- 影响范围：仅 computed_point 的唯一约束形态；对正常数据语义不变（deleted=0 行仍全站唯一）。
-- 回滚：DROP INDEX IF EXISTS uq_computed_point_site_code;
--      ALTER TABLE computed_point ADD CONSTRAINT computed_point_site_id_code_key UNIQUE (site_id, code);

ALTER TABLE computed_point DROP CONSTRAINT IF EXISTS computed_point_site_id_code_key;
CREATE UNIQUE INDEX IF NOT EXISTS uq_computed_point_site_code
    ON computed_point (site_id, code) WHERE deleted = 0;
