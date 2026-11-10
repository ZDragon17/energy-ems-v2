-- V25: computed_point 时间列类型对齐（TIMESTAMPTZ → TIMESTAMP）
-- 背景：V24 误用 TIMESTAMPTZ——pgjdbc 不支持 TIMESTAMPTZ → LocalDateTime 直转
--      （selectById 报 "Cannot convert the column of type timestamptz to requested type
--      java.time.LocalDateTime"）。项目既有约定：映射 LocalDateTime 实体的列用
--      TIMESTAMP（不带时区），V3 曾做过同类对齐（V24 在本仓库之外尚未发布，仍按
--      「不改已应用迁移」纪律新增对齐迁移而非就地修改）。
-- 影响范围：仅 computed_point 两列类型；now() 默认值写入的本地时间经会话时区转换，
--          值不变；无数据丢失。
-- 回滚：ALTER TABLE computed_point ALTER COLUMN create_time TYPE timestamptz,
--      ALTER COLUMN update_time TYPE timestamptz;（会复现读取报错，勿回滚）

ALTER TABLE computed_point
    ALTER COLUMN create_time TYPE TIMESTAMP,
    ALTER COLUMN update_time TYPE TIMESTAMP;
