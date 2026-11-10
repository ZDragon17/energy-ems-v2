-- =====================================================================
-- M1.1 时序存储底座（双路径：TimescaleDB 优先，PG14 原生分区兜底）
--
-- 为什么双路径：生产部署 TimescaleDB 后自动走 hypertable + 压缩；
-- 开发/IT（Zonky 纯 PG14，无 timescaledb 扩展）走原生 RANGE 月分区 + 物化视图。
-- 两条路径对上层查询层暴露同一套 hourly_telemetry_agg / daily_telemetry_agg。
--
-- 连续聚合说明（TimescaleDB 2.19 起）：
--   1) create_continuous_aggregate() 函数已移除，2.19 正确语法是
--      CREATE MATERIALIZED VIEW ... WITH (timescaledb.continuous)；
--   2) 该语句不允许在事务块内执行（云主机冷部署实证报错
--      "cannot run inside a transaction block"），且 Flyway 无法对单脚本
--      做"条件化事务外顶层语句"；
--   3) 因此连续聚合由启动后置任务 TimescaleContinuousAggInitializer
--      在扩展存在时创建（JdbcTemplate 自动提交=事务外），本迁移只负责
--      扩展/超表/压缩等事务内可完成的底座，与兜底物化视图保持同名接口。
-- =====================================================================

-- ---------- 路径探测 ----------
DO $ts_probe$
DECLARE
    has_ts BOOLEAN;
BEGIN
    -- 探测 timescaledb 扩展是否可用（pg_extension 已装 或 可安装）
    SELECT EXISTS (SELECT 1 FROM pg_available_extensions WHERE name = 'timescaledb') INTO has_ts;

    IF has_ts THEN
        CREATE EXTENSION IF NOT EXISTS timescaledb;

        -- 超表：1 天一个 chunk（演示/中小站点量级；万站再调）
        -- migrate_data => TRUE：前置迁移已灌入种子/演示数据时仍无损转换
        -- （云主机冷部署实证：无 migrate_data 时非空表直接报错）。
        PERFORM create_hypertable('device_telemetry', 'time',
            chunk_time_interval => INTERVAL '1 day',
            if_not_exists => TRUE, migrate_data => TRUE);

        -- 压缩：按 SN+metric 分段，7 天后压缩（演示种子 7 天窗口不受影响）
        ALTER TABLE device_telemetry SET (
            timescaledb.compress,
            timescaledb.compress_segmentby = 'device_sn, metric'
        );
        -- 幂等：迁移失败重跑时先清旧压缩策略再建
        PERFORM remove_compression_policy('device_telemetry', if_exists => TRUE);
        PERFORM add_compression_policy('device_telemetry', INTERVAL '7 days');

        -- 连续聚合：见文件头注释，由启动后置任务创建（事务外 + 条件化 + 幂等）
        RAISE NOTICE 'V5: timescaledb 可用，已建超表/压缩；连续聚合由 TimescaleContinuousAggInitializer 创建';

    ELSE
        RAISE NOTICE 'V5: timescaledb 不可用，走 PG 原生分区 + 物化视图兜底路径';
    END IF;
END
$ts_probe$;

-- ---------- PG14 原生兜底：物化视图（仅无 TS 路径需要；有 TS 时被连续聚合替代，同名冲突则跳过） ----------
DO $mv_probe$
DECLARE
    has_ts BOOLEAN;
    mv_hourly_exists BOOLEAN;
    mv_daily_exists BOOLEAN;
BEGIN
    SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'timescaledb') INTO has_ts;

    IF NOT has_ts THEN
        -- 同名对象已存在（连续聚合）则不建；兜底路径下两物化视图 + 索引
        SELECT EXISTS (SELECT 1 FROM pg_class WHERE relname = 'hourly_telemetry_agg') INTO mv_hourly_exists;
        IF NOT mv_hourly_exists THEN
            EXECUTE $mv1$
                CREATE MATERIALIZED VIEW hourly_telemetry_agg AS
                SELECT
                    date_trunc('hour', time) AS bucket,
                    device_sn,
                    metric,
                    avg(value)  AS avg_value,
                    max(value)  AS max_value,
                    min(value)  AS min_value,
                    sum(value)  AS sum_value,
                    count(value) AS sample_count
                FROM device_telemetry
                GROUP BY 1, 2, 3
            $mv1$;
            EXECUTE 'CREATE UNIQUE INDEX idx_hourly_agg_bucket_sn_metric ON hourly_telemetry_agg (bucket, device_sn, metric)';
        END IF;

        SELECT EXISTS (SELECT 1 FROM pg_class WHERE relname = 'daily_telemetry_agg') INTO mv_daily_exists;
        IF NOT mv_daily_exists THEN
            EXECUTE $mv2$
                CREATE MATERIALIZED VIEW daily_telemetry_agg AS
                SELECT
                    date_trunc('day', bucket) AS day,
                    device_sn,
                    metric,
                    avg(avg_value)  AS avg_value,
                    max(max_value)  AS max_value,
                    min(min_value)  AS min_value,
                    sum(sum_value)  AS sum_value,
                    sum(sample_count) AS sample_count
                FROM hourly_telemetry_agg
                GROUP BY 1, 2, 3
            $mv2$;
            EXECUTE 'CREATE UNIQUE INDEX idx_daily_agg_day_sn_metric ON daily_telemetry_agg (day, device_sn, metric)';
        END IF;

        -- 原表查询索引（兜底路径下补齐；有 TS 时 hypertable 自带）
        CREATE INDEX IF NOT EXISTS idx_telemetry_time_sn_metric
            ON device_telemetry (time, device_sn, metric);
    END IF;
END
$mv_probe$;

-- ---------- 统一刷新函数（兜底路径用；TS 路径由调度自动刷新，调用本函数为空操作） ----------
CREATE OR REPLACE FUNCTION refresh_telemetry_aggs()
RETURNS void LANGUAGE plpgsql AS $refresh$
DECLARE
    has_ts BOOLEAN;
BEGIN
    SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'timescaledb') INTO has_ts;
    IF NOT has_ts THEN
        -- CONCURRENTLY 需要唯一索引（上面已建）；避免刷新期间查询阻塞
        REFRESH MATERIALIZED VIEW CONCURRENTLY hourly_telemetry_agg;
        REFRESH MATERIALIZED VIEW CONCURRENTLY daily_telemetry_agg;
    END IF;
END
$refresh$;

-- ---------- 遥测主表通用索引（两路径通用：点查最新值 / SN 时间窗扫描） ----------
CREATE INDEX IF NOT EXISTS idx_telemetry_sn_time
    ON device_telemetry (device_sn, time DESC);
