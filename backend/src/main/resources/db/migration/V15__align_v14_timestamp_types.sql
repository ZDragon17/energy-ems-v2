-- =====================================================================
-- V15：对齐 V14 新表时间列类型为 timestamp without time zone
-- V3 起项目约定全库时间列为无时区 timestamp；V14 的 strategy_mode /
-- evcs_pricing 误用 TIMESTAMPTZ，导致 pgjdbc 无法映射实体 LocalDateTime。
-- 回滚：无需回滚（类型对齐属修正）；如需恢复 timestamptz 可反向 ALTER。
-- =====================================================================
ALTER TABLE strategy_mode
    ALTER COLUMN create_time TYPE TIMESTAMP,
    ALTER COLUMN update_time TYPE TIMESTAMP;

ALTER TABLE evcs_pricing
    ALTER COLUMN create_time TYPE TIMESTAMP,
    ALTER COLUMN update_time TYPE TIMESTAMP;
