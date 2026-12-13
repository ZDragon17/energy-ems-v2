-- V63: V60/V62 时间列类型对齐（timestamptz → timestamp）
--
-- 背景：项目自 V15 起约定全库时间列为无时区 timestamp（实体统一 LocalDateTime）。
-- V60/V62 新增列误用 TIMESTAMPTZ，与实体 LocalDateTime 映射冲突：
-- pgjdbc 读取 timestamptz 列到 LocalDateTime 抛
-- 「Cannot convert the column of type TIMESTAMPTZ to requested type
-- java.time.LocalDateTime」，导致相关查询整批失败（走查实测）。
--
-- 影响范围：仅列类型（TZ 语义弃用）；存量值按会话时区换算后落地，
-- 本项目时间语义均为本地墙钟（Asia/Shanghai 部署），无 UTC 存储需求。
-- 回滚：ALTER TABLE ... 同型转回 TIMESTAMPTZ（无数据损失，类型可逆）。

ALTER TABLE device_command_log
    ALTER COLUMN sent_time TYPE TIMESTAMP,
    ALTER COLUMN deadline_time TYPE TIMESTAMP,
    ALTER COLUMN ack_time TYPE TIMESTAMP;

ALTER TABLE vpp_settlement
    ALTER COLUMN created_at TYPE TIMESTAMP;
