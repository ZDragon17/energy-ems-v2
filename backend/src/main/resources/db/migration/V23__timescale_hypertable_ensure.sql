-- =====================================================================
-- M6 部署实证修复：device_telemetry 的 hypertable 化固化
--
-- 背景（云主机真实部署试出）：V5 双路径在无 timescaledb 扩展时回退建普通表
-- + 物化视图；若生产先在普通表上跑起来、数据持续增长后才安装扩展，
-- "时序库名不副实"。DEPLOY-REPORT 中已手动 create_hypertable(migrate_data=>TRUE)
-- 无损实证，现固化进迁移链，冷部署新库同样自动得到 hypertable。
--
-- 幂等语义：
--   1. timescaledb 扩展未安装      -> 保持 PG 原生分区兜底路径，跳过（RAISE NOTICE）
--   2. device_telemetry 表不存在   -> 跳过
--   3. 已是 hypertable            -> 跳过
--   4. 否则                        -> create_hypertable(migrate_data => TRUE) 无损转换
--
-- 依赖：TimescaleDB 2.x（事务内 DDL 支持 create_hypertable）。
-- =====================================================================
DO $ts_ensure$
DECLARE
    has_ts BOOLEAN;
    tbl_exists BOOLEAN;
    is_hypertable BOOLEAN;
BEGIN
    SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'timescaledb') INTO has_ts;
    IF NOT has_ts THEN
        RAISE NOTICE 'V23: timescaledb 扩展未安装，保持 PG 原生分区兜底路径';
        RETURN;
    END IF;

    SELECT EXISTS (SELECT 1 FROM information_schema.tables
                   WHERE table_schema = 'public' AND table_name = 'device_telemetry') INTO tbl_exists;
    IF NOT tbl_exists THEN
        RAISE NOTICE 'V23: device_telemetry 表不存在，跳过';
        RETURN;
    END IF;

    SELECT EXISTS (SELECT 1 FROM timescaledb_information.hypertables
                   WHERE hypertable_schema = 'public' AND hypertable_name = 'device_telemetry') INTO is_hypertable;
    IF is_hypertable THEN
        RAISE NOTICE 'V23: device_telemetry 已是 hypertable，跳过';
        RETURN;
    END IF;

    RAISE NOTICE 'V23: 将 device_telemetry 无损转换为 hypertable（migrate_data => TRUE）';
    PERFORM create_hypertable('public.device_telemetry', 'time',
        chunk_time_interval => INTERVAL '1 day', migrate_data => TRUE);
END
$ts_ensure$;
