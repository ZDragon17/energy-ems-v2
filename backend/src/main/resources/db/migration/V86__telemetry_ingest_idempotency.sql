-- V86: 遥测摄入幂等前提（Phase 1，十维度走查维度 1/4）
--
-- 背景：TelemetryBuffer 在队列满时会丢弃帧；Phase 1 把丢弃语义改为对上游返回
-- 507 并触发重发。重发会带来"同一帧被写入两次"的风险，而 device_telemetry
-- 此前只有普通索引（V13），无唯一约束——重复帧会使日账单按增量聚合双倍计费。
--
-- 唯一键选择 (device_sn, metric, time, value)：
--   * time 是 TimescaleDB hypertable 的分区键，唯一索引必须包含它（PG/TS 硬约束）；
--   * 必须含 value：同设备同指标同时间戳允许多条"不同读数"——RevenueReconciliationIT
--     should_ignoreChargeOutsideValleyWindow 在 10:00 既有 chargeKwh=0 基础上追加
--     chargeKwh=100（峰段充电），若唯一键不含 value 会误杀该合法场景（全量 IT 实证）。
--     完全相同的 (sn, metric, time, value) 才是同一物理帧的重投，去重语义正确。
--
-- 存量去重前摇（参照 V84 教训）：历史若有完全重复行会导致建索引失败、启动不可用。
-- 先按唯一键保留一行、删除其余（用 ctid 区分），再建唯一索引。
--
-- 影响范围：device_telemetry 表（时序数据）；不动业务表。
-- 回滚：DROP INDEX IF EXISTS uk_telemetry_frame;（去重已删的行不可恢复，需从上游重放）

-- 1) 存量去重：完全相同的四元组只保留一行（ctid 最大）
DELETE FROM device_telemetry a
USING device_telemetry b
WHERE a.device_sn = b.device_sn
  AND a.metric = b.metric
  AND a."time" = b."time"
  AND a.value IS NOT DISTINCT FROM b.value
  AND a.ctid < b.ctid;

-- 2) 建唯一索引（Timescale hypertable 唯一索引必须含分区键 time；含 value 保留同刻多读数）
CREATE UNIQUE INDEX IF NOT EXISTS uk_telemetry_frame
    ON device_telemetry(device_sn, metric, "time", value);
