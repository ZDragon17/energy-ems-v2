-- V71: 遥测数据生命周期（TimescaleDB 压缩 + 保留策略）
--
-- 背景（架构走查）：device_telemetry 只建了 hypertable（V23），无压缩、无保留——
-- 40 万行 / 90 天实测增长 ~6000 行/天/桩，生产多站点多桩下无限增长会拖慢查询与备份。
-- 本迁移给 hypertable 加：
--   1) 压缩设置（按 device_sn+metric 分段，time 排序）+ 7 天后自动压缩；
--   2) 保留策略：90 天前的原始块自动删除（演示/运维口径，生产可调）。
--
-- 防御语义（与 V23 同款）：timescaledb 扩展未安装 / 非 hypertable / 已有压缩或保留策略
-- 时跳过对应步骤，普通 PG 兜底路径零影响。策略参数用 add_*_policy 的幂等性
-- （重复调用报 duplicate policy 时捕获跳过）。
--
-- 影响范围：device_telemetry 的 TimescaleDB 策略元数据；不动表结构与数据行。
-- 回滚：SELECT remove_compression_policy('device_telemetry');
--      SELECT remove_retention_policy('device_telemetry');
--      ALTER TABLE device_telemetry SET (timescaledb.compress = false);

DO $telemetry_lifecycle$
DECLARE
    has_ts BOOLEAN;
    is_hypertable BOOLEAN;
    comp_enabled BOOLEAN;
BEGIN
    SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'timescaledb') INTO has_ts;
    IF NOT has_ts THEN
        RAISE NOTICE 'V71: timescaledb 未安装，跳过遥测生命周期策略';
        RETURN;
    END IF;

    SELECT EXISTS (SELECT 1 FROM timescaledb_information.hypertables
                   WHERE hypertable_schema = 'public' AND hypertable_name = 'device_telemetry')
    INTO is_hypertable;
    IF NOT is_hypertable THEN
        RAISE NOTICE 'V71: device_telemetry 非 hypertable，跳过';
        RETURN;
    END IF;

    SELECT compression_enabled INTO comp_enabled
    FROM timescaledb_information.hypertables
    WHERE hypertable_schema = 'public' AND hypertable_name = 'device_telemetry';

    IF NOT comp_enabled THEN
        ALTER TABLE device_telemetry SET (
            timescaledb.compress,
            timescaledb.compress_segmentby = 'device_sn, metric',
            timescaledb.compress_orderby = 'time DESC'
        );
        RAISE NOTICE 'V71: 压缩设置已启用';
    END IF;

    -- 压缩策略：7 天前的块自动压缩（重复添加会抛 duplicate policy，捕获跳过）
    BEGIN
        PERFORM add_compression_policy('device_telemetry', INTERVAL '7 days');
        RAISE NOTICE 'V71: 压缩策略已添加（7 天）';
    EXCEPTION WHEN duplicate_object THEN
        RAISE NOTICE 'V71: 压缩策略已存在，跳过';
    END;

    -- 保留策略：90 天前的块自动删除（重复添加捕获跳过）
    BEGIN
        PERFORM add_retention_policy('device_telemetry', INTERVAL '90 days');
        RAISE NOTICE 'V71: 保留策略已添加（90 天）';
    EXCEPTION WHEN duplicate_object THEN
        RAISE NOTICE 'V71: 保留策略已存在，跳过';
    END;
END
$telemetry_lifecycle$;
