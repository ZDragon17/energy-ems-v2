-- V28: work_order / work_order_event 时间列类型对齐（TIMESTAMPTZ → TIMESTAMP）
-- 背景：dev 库在 V25/V26 改号期间误以 TIMESTAMPTZ 建了 work_order 两表（00:43 旧构建残留，
--      V26 的 CREATE TABLE IF NOT EXISTS 未改变既有列型），实体 LocalDateTime 读取即报错。
--      与 V25（computed_point 对齐）同因同修：项目约定映射 LocalDateTime 的列用 TIMESTAMP。
-- 影响范围：仅两表 5 列类型；now() 写入的本地时间经会话时区转换，值不变，无数据丢失。
-- 回滚：相应列 ALTER 回 timestamptz（会复现读取报错，勿回滚）。

ALTER TABLE work_order
    ALTER COLUMN deadline TYPE TIMESTAMP,
    ALTER COLUMN create_time TYPE TIMESTAMP,
    ALTER COLUMN update_time TYPE TIMESTAMP,
    ALTER COLUMN finish_time TYPE TIMESTAMP;

ALTER TABLE work_order_event
    ALTER COLUMN create_time TYPE TIMESTAMP;
