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
-- TimescaleDB 兼容（2026-12-08 补，模拟闭环验收问题 1）：
--   compose/k8s 默认镜像 timescale/timescaledb:2.17.2-pg16 上，本迁移建唯一索引会报
--   "operation not supported on hypertables that have compression enabled"（平台退出码 1，
--   一个表都写不进）。根因：TimescaleDB 2.17 的 src/process_utility.c 在
--   TS_HYPERTABLE_HAS_COMPRESSION_ENABLED（超表开了 timescaledb.compress）时禁止
--   unique/primary 索引；而 V5/V71 已给 device_telemetry 开了压缩。
--   修复：先直接建（新版本 TimescaleDB 已放开该限制）；被拒则走
--   「解压已压缩块 → 关压缩 → 建唯一索引 → 恢复压缩设置与压缩/保留策略」。
--   关压缩会删除 segmentby/orderby 设置（tsl/src/compression/create.c:disable_compression），
--   故按 V71 的口径原样恢复；已压缩块必须先解压，否则关压缩直接报错
--   "cannot disable compression on hypertable with compressed chunks"。
--
-- 迁移校验和：本迁移在 2026-12-08 修改过内容（TimescaleDB 兼容）。
--   已应用过旧版 V86 的库（分支自建的开发/演练库）启动会报 checksum mismatch，
--   需执行 `flyway repair` 后再启动；未应用过 V86 的库（生产基线 main 最高 V59）无影响。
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
--    TimescaleDB 旧版禁止在压缩超表上建唯一索引，走「关压缩窗口」兜底。
DO $telemetry_frame_uk$
DECLARE
    has_ts BOOLEAN;
    is_hypertable BOOLEAN;
    comp_enabled BOOLEAN;
BEGIN
    -- 2a) 先直接建：TimescaleDB 新版本（本地实证 2.32）与普通 PG 走这里
    BEGIN
        CREATE UNIQUE INDEX IF NOT EXISTS uk_telemetry_frame
            ON device_telemetry(device_sn, metric, "time", value);
        RAISE NOTICE 'V86: uk_telemetry_frame 直接创建成功';
        RETURN;
    EXCEPTION WHEN feature_not_supported THEN
        RAISE NOTICE 'V86: 压缩超表禁止唯一索引（TimescaleDB 旧版），改走关压缩窗口';
    END;

    -- 2b) 非 TimescaleDB（PG 原生分区路径）：上面本应成功，真失败就让原始错误暴露
    SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'timescaledb') INTO has_ts;
    IF NOT has_ts THEN
        CREATE UNIQUE INDEX IF NOT EXISTS uk_telemetry_frame
            ON device_telemetry(device_sn, metric, "time", value);
        RETURN;
    END IF;

    SELECT EXISTS (SELECT 1 FROM timescaledb_information.hypertables
                   WHERE hypertable_schema = 'public' AND hypertable_name = 'device_telemetry')
    INTO is_hypertable;
    IF NOT is_hypertable THEN
        CREATE UNIQUE INDEX IF NOT EXISTS uk_telemetry_frame
            ON device_telemetry(device_sn, metric, "time", value);
        RETURN;
    END IF;

    SELECT compression_enabled INTO comp_enabled
    FROM timescaledb_information.hypertables
    WHERE hypertable_schema = 'public' AND hypertable_name = 'device_telemetry';
    IF NOT comp_enabled THEN
        CREATE UNIQUE INDEX IF NOT EXISTS uk_telemetry_frame
            ON device_telemetry(device_sn, metric, "time", value);
        RETURN;
    END IF;

    -- 2c) 压缩超表：先解压已压缩块（关压缩要求无压缩块），再关压缩建索引，最后恢复压缩
    PERFORM decompress_chunk(format('%I.%I', ch.chunk_schema, ch.chunk_name)::regclass)
    FROM timescaledb_information.chunks ch
    WHERE ch.hypertable_schema = 'public'
      AND ch.hypertable_name = 'device_telemetry'
      AND ch.is_compressed;

    ALTER TABLE device_telemetry SET (timescaledb.compress = false);

    CREATE UNIQUE INDEX IF NOT EXISTS uk_telemetry_frame
        ON device_telemetry(device_sn, metric, "time", value);

    -- 恢复压缩设置（关压缩会删掉 segmentby/orderby）与压缩/保留策略（口径同 V71）
    ALTER TABLE device_telemetry SET (
        timescaledb.compress,
        timescaledb.compress_segmentby = 'device_sn, metric',
        timescaledb.compress_orderby = 'time DESC'
    );
    BEGIN
        PERFORM add_compression_policy('device_telemetry', INTERVAL '7 days');
    EXCEPTION WHEN duplicate_object THEN
        RAISE NOTICE 'V86: 压缩策略已存在，跳过';
    END;
    BEGIN
        PERFORM add_retention_policy('device_telemetry', INTERVAL '90 days');
    EXCEPTION WHEN duplicate_object THEN
        RAISE NOTICE 'V86: 保留策略已存在，跳过';
    END;
    RAISE NOTICE 'V86: uk_telemetry_frame 已在关压缩窗口内创建，压缩设置与策略已恢复';
END
$telemetry_frame_uk$;
