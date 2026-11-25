-- =====================================================================
-- 物模型点位映射版本化 + 模板派生（V90）
--
-- 背景：thing_model_version 已有版本快照，但两套点位映射（Modbus 绝对地址 /
-- SunSpec 模型点位）不带版本，发布新物模型后历史口径无法复现；同一类设备
-- 接入也要从零手填映射。本迁移：
--   1) 两套映射加 version_no，唯一键升级为 (product, version, 点位)
--   2) product_template 加 parent_id / source_version_no，支持从同类产品派生
-- 兼容：存量行 version_no 默认 1，读路径取 MAX(version_no)，行为与改造前一致。
-- =====================================================================

ALTER TABLE thing_register_map
    ADD COLUMN IF NOT EXISTS version_no INT NOT NULL DEFAULT 1;

ALTER TABLE sunspec_point_map
    ADD COLUMN IF NOT EXISTS version_no INT NOT NULL DEFAULT 1;

-- V10 / V89 的 inline UNIQUE 约束名由 PostgreSQL 自动生成，按列特征定位后删除；
-- 改成带版本的唯一索引，保证同一版本内 metric / 点位仍唯一。
DO $$
DECLARE
    c TEXT;
BEGIN
    FOR c IN
        SELECT conname FROM pg_constraint
         WHERE conrelid = 'thing_register_map'::regclass
           AND contype = 'u'
           AND conname LIKE '%product_id%metric%'
    LOOP
        EXECUTE 'ALTER TABLE thing_register_map DROP CONSTRAINT ' || quote_ident(c);
    END LOOP;

    FOR c IN
        SELECT conname FROM pg_constraint
         WHERE conrelid = 'sunspec_point_map'::regclass
           AND contype = 'u'
           AND conname LIKE '%product_id%model_id%point_name%'
    LOOP
        EXECUTE 'ALTER TABLE sunspec_point_map DROP CONSTRAINT ' || quote_ident(c);
    END LOOP;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS uk_thing_register_map_version_metric
    ON thing_register_map (product_id, version_no, metric);
CREATE INDEX IF NOT EXISTS idx_thing_register_map_product_version
    ON thing_register_map (product_id, version_no DESC);

CREATE UNIQUE INDEX IF NOT EXISTS uk_sunspec_point_map_version_point
    ON sunspec_point_map (product_id, version_no, model_id, point_name);
CREATE INDEX IF NOT EXISTS idx_sunspec_point_map_product_version
    ON sunspec_point_map (product_id, version_no DESC);

ALTER TABLE product_template
    ADD COLUMN IF NOT EXISTS parent_id BIGINT,
    ADD COLUMN IF NOT EXISTS source_version_no INT;

CREATE INDEX IF NOT EXISTS idx_product_template_parent
    ON product_template (parent_id) WHERE parent_id IS NOT NULL;

COMMENT ON COLUMN thing_register_map.version_no IS
    '点位映射版本，与 thing_model_version.version_no 对齐；MAX(version_no) 为当前生效版本';
COMMENT ON COLUMN sunspec_point_map.version_no IS
    '点位映射版本，与 thing_model_version.version_no 对齐；MAX(version_no) 为当前生效版本';
COMMENT ON COLUMN product_template.parent_id IS
    '派生来源产品模板ID；同类设备接入从父模板继承物模型与点位映射';
COMMENT ON COLUMN product_template.source_version_no IS
    '派生来源的物模型版本号，锁定继承口径';
