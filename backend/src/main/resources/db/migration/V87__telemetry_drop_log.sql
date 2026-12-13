-- V87: 遥测丢弃事件持久化（Phase 1.3，十维度走查维度 1/4）
--
-- 背景：遥测摄入在队列满时会丢弃帧。原实现只把丢弃数记在进程内存指标里
-- （重启归零、多实例不准），封账时无从得知被计量的时段是否发生过丢弃——
-- 于是"系统声称金额可溯源，但源数据可能悄悄缺帧"的断裂无法被检测。
--
-- 本表按 (site_id, 日期) 聚合记录丢弃帧数，UPSERT 累加：
--   * 跨进程/跨重启可靠（不同于内存计数）；
--   * 带站点维度，封账可按站点+月份查询；
--   * 只记计数不记帧内容，开销低。
--
-- 封账守卫：BillingPeriodService.lockMonth 查该表，当月该站点丢弃数 > 0 时
-- 拒绝封账并提示先处理计量缺口（与现有"计量不完整拒单"同口径）。
--
-- 回滚：DROP TABLE IF EXISTS telemetry_drop_log;

CREATE TABLE IF NOT EXISTS telemetry_drop_log (
    site_id    BIGINT      NOT NULL,
    drop_date  DATE        NOT NULL,
    dropped    BIGINT      NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (site_id, drop_date)
);

COMMENT ON TABLE telemetry_drop_log IS '遥测丢弃事件按站点按日聚合；封账完整性守卫读取';
