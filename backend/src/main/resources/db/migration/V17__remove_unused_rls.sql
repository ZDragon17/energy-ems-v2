-- =====================================================================
-- V17：移除从未生效的 device_telemetry RLS 策略（消除虚假安全感）
-- （原拟 V16，因并行的 V16__drop_dead_tables 已占用版本号改排 V17）
--
-- 背景：V8 为 device_telemetry 启用 RLS，策略依赖会话变量 app.current_site_id，
-- 但应用层（连接池 / 事务模板）从未有任何代码路径设置该变量（全库 grep 零命中），
-- 所有会话都命中策略的 IS NULL 分支 → 策略从未过滤过任何一行。
-- 多租户/站点隔离实际由应用层 TenantContext（fail-closed，未登录即不可见）承担。
--
-- 为什么选「摘除」而不是「补会话变量」：
--   连接池下会话变量需与事务绑定（SET LOCAL + 事务同步器），且 TenantContext
--   的可见性是「站点集合」而 RLS 策略只支持单值，超管全可见/多站点集合都要
--   另造变量协议——实现代价与风险不成比例，而收益为零（策略从未生效过）。
--
-- 风险评估：策略从未过滤过任何应用流量，移除后行为无变化；
-- site_id 冗余列、反填触发器（trg_fill_telemetry_site）与索引保留，
-- 供查询裁剪与审计使用。回归测试同步由 RlsIsolationIT 收敛为
-- TelemetrySiteFillIT（保留触发器反填断言）。
-- 回滚：重放 V8 的 ENABLE / FORCE / CREATE POLICY 三段即可。
--
-- 兼容说明：TimescaleDB 2.19 对已启用压缩的超表不支持任何 RLS 相关操作
-- （operation not supported on hypertables that have compression enabled，
--   云主机冷部署实证）；压缩超表场景下 V8 本就跳过 RLS（策略从未创建），
--   此处同样跳过清理；非压缩路径保持原清理行为不变。
-- =====================================================================

DO $rls_cleanup$
DECLARE
    has_ts BOOLEAN;
    comp   BOOLEAN;
BEGIN
    SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'timescaledb') INTO has_ts;
    IF has_ts THEN
        SELECT compression_enabled INTO comp
        FROM timescaledb_information.hypertables
        WHERE hypertable_name = 'device_telemetry';
        IF comp THEN
            RAISE NOTICE 'device_telemetry 为压缩超表，RLS 从未启用，跳过清理';
            RETURN;
        END IF;
    END IF;

    DROP POLICY IF EXISTS site_isolation ON device_telemetry;
    ALTER TABLE device_telemetry NO FORCE ROW LEVEL SECURITY;
    ALTER TABLE device_telemetry DISABLE ROW LEVEL SECURITY;
END
$rls_cleanup$;
