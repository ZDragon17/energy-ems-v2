package com.energy.common.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * TimescaleDB 连续聚合启动初始化器。
 *
 * <p>背景（云主机冷部署实证）：TimescaleDB 2.19 起移除了 create_continuous_aggregate()
 * 函数，正确语法为 CREATE MATERIALIZED VIEW ... WITH (timescaledb.continuous)；
 * 而该语句不允许在事务块内执行（"cannot run inside a transaction block"），
 * Flyway 又无法对单个迁移脚本做"条件化事务外顶层语句"。因此连续聚合由本初始化器在
 * 应用启动后创建：JdbcTemplate 默认自动提交（事务外）+ 运行时探测扩展（条件化）+
 * 先清理后重建（幂等，可安全重跑）。</p>
 *
 * <p>兜底路径不受影响：无 timescaledb 扩展时本初始化器直接跳过，聚合层由 V5 迁移的
 * PG 原生物化视图承担，对上层查询暴露同名 hourly_telemetry_agg / daily_telemetry_agg。</p>
 *
 * <p>重建门控（P1 修复）：此前每次启动无条件 DROP + 重建 + 全量物化（NULL→NULL），
 * 千万级原表下每次重启/发版都是分钟级 DB CPU/IO，DROP→CREATE 窗口内聚合层查询报错。
 * 现以 {@code timescale_agg_meta} 单行版本标记守卫：标记与代码定义版本一致且两视图存在
 * → 完全跳过；仅定义升级/首次/视图缺失时才重建。需要强制重建时改
 * {@link #AGG_DEFINITION_VERSION} 或删标记行即可。</p>
 */
@Component
public class TimescaleContinuousAggInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(TimescaleContinuousAggInitializer.class);

    /** 聚合定义版本：视图 DDL / 刷新策略变更时递增（触发一次重建） */
    static final String AGG_DEFINITION_VERSION = "v2";

    private final JdbcTemplate jdbc;

    public TimescaleContinuousAggInitializer(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        Boolean hasTs = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'timescaledb')", Boolean.class);
        if (!Boolean.TRUE.equals(hasTs)) {
            log.info("TimescaleContinuousAgg: timescaledb 扩展未安装，连续聚合由 PG 原生物化视图兜底，跳过创建");
            return;
        }

        ensureMetaTable();

        if (definitionUpToDate()) {
            log.info("TimescaleContinuousAgg: 定义版本 {} 与标记一致且视图在位，跳过重建", AGG_DEFINITION_VERSION);
            return;
        }

        // 幂等前置：清旧策略与旧同名连续聚合（重跑/版本升级安全）。
        // 注意：remove_continuous_aggregate_policy 的 if_exists 只能容忍"策略不存在"，
        // 视图本身不存在时函数内部仍会报 relation does not exist（云主机实测），
        // 故先探测视图存在性再清理。
        if (viewExists("hourly_telemetry_agg")) {
            jdbc.execute("SELECT remove_continuous_aggregate_policy('hourly_telemetry_agg', if_exists => TRUE)");
        }
        if (viewExists("daily_telemetry_agg")) {
            jdbc.execute("SELECT remove_continuous_aggregate_policy('daily_telemetry_agg', if_exists => TRUE)");
        }
        jdbc.execute("DROP MATERIALIZED VIEW IF EXISTS daily_telemetry_agg");
        jdbc.execute("DROP MATERIALIZED VIEW IF EXISTS hourly_telemetry_agg");

        // 连续聚合：小时级（AVG 覆盖瞬时类、SUM 覆盖增量类指标）；创建即物化已有种子数据
        jdbc.execute("""
                CREATE MATERIALIZED VIEW hourly_telemetry_agg
                WITH (timescaledb.continuous) AS
                SELECT
                    time_bucket(INTERVAL '1 hour', time) AS bucket,
                    device_sn,
                    metric,
                    avg(value)  AS avg_value,
                    max(value)  AS max_value,
                    min(value)  AS min_value,
                    sum(value)  AS sum_value,
                    count(value) AS sample_count
                FROM device_telemetry
                GROUP BY 1, 2, 3
                """);

        // 连续聚合：天级（基于小时聚合再聚合，避免全表扫）
        jdbc.execute("""
                CREATE MATERIALIZED VIEW daily_telemetry_agg
                WITH (timescaledb.continuous) AS
                SELECT
                    time_bucket(INTERVAL '1 day', bucket) AS day,
                    device_sn,
                    metric,
                    avg(avg_value)  AS avg_value,
                    max(max_value)  AS max_value,
                    min(min_value)  AS min_value,
                    sum(sum_value)  AS sum_value,
                    sum(sample_count) AS sample_count
                FROM hourly_telemetry_agg
                GROUP BY 1, 2, 3
                """);

        // 刷新策略（与原 create_continuous_aggregate 的 start/end/schedule 语义一致）
        jdbc.execute("SELECT add_continuous_aggregate_policy('hourly_telemetry_agg', "
                + "start_offset => INTERVAL '3 days', end_offset => INTERVAL '1 hour', "
                + "schedule_interval => INTERVAL '5 minutes')");
        jdbc.execute("SELECT add_continuous_aggregate_policy('daily_telemetry_agg', "
                + "start_offset => INTERVAL '7 days', end_offset => INTERVAL '1 day', "
                + "schedule_interval => INTERVAL '30 minutes')");

        // 初始物化：让聚合层立即可用（种子窗口内的数据被灌入连续聚合）。
        // TimescaleDB 2.19 中 refresh_continuous_aggregate 为 PROCEDURE（非函数），
        // 须用 CALL 调用；且 pgjdbc 的 Statement.execute("CALL ...") 会把 CALL 当
        // 函数转义改写成 SELECT（云主机实测 Position:8 报 is a procedure），
        // 因此必须走 JDBC 标准 {call ...} 转义（CallableStatement）绕开该路径。
        refreshContinuousAggregate("hourly_telemetry_agg");
        refreshContinuousAggregate("daily_telemetry_agg");

        markApplied();

        log.info("TimescaleContinuousAgg: 已创建 hourly_telemetry_agg / daily_telemetry_agg 连续聚合与刷新策略（定义版本 {}）",
                AGG_DEFINITION_VERSION);
    }

    /** 元数据标记表（幂等建表；不经 Flyway 是因为它属于运行时探测的扩展面，非业务 schema） */
    private void ensureMetaTable() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS timescale_agg_meta ("
                + "id INT PRIMARY KEY, definition_version TEXT NOT NULL, applied_at TIMESTAMP NOT NULL DEFAULT now())");
    }

    /** 定义是否已是最新：标记行版本一致且两个聚合视图都在位 */
    private boolean definitionUpToDate() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT definition_version FROM timescale_agg_meta WHERE id = 1");
            if (rows.isEmpty()) {
                return false;
            }
            String version = String.valueOf(rows.get(0).get("definition_version"));
            return AGG_DEFINITION_VERSION.equals(version)
                    && viewExists("hourly_telemetry_agg")
                    && viewExists("daily_telemetry_agg");
        } catch (Exception e) {
            // 表刚建/权限异常等：按需重建（写入路径会再失败则暴露）
            log.warn("TimescaleContinuousAgg: 读取定义标记失败，按需重建", e);
            return false;
        }
    }

    private void markApplied() {
        jdbc.update("INSERT INTO timescale_agg_meta (id, definition_version) VALUES (1, ?) "
                + "ON CONFLICT (id) DO UPDATE SET definition_version = EXCLUDED.definition_version, "
                + "applied_at = now()", AGG_DEFINITION_VERSION);
    }

    private void refreshContinuousAggregate(String viewName) {
        // pgjdbc 会把 Statement.execute("CALL ...") 与 {call ...} 转义都改写成
        // SELECT（云主机实测报 is a procedure），因此用原生 Statement 并显式关闭
        // escape 处理，让 "CALL ..." 原样发往 PG（simple query，psql 实测可执行）。
        jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) conn -> {
            try (java.sql.Statement st = conn.createStatement()) {
                st.setEscapeProcessing(false);
                st.execute("CALL refresh_continuous_aggregate('" + viewName + "', NULL, NULL)");
                return null;
            }
        });
    }

    private boolean viewExists(String viewName) {
        Boolean exists = jdbc.queryForObject(
                "SELECT to_regclass('public." + viewName + "') IS NOT NULL", Boolean.class);
        return Boolean.TRUE.equals(exists);
    }
}
