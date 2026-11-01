-- =====================================================================
-- V13 计费正确性加固：VPP 结算幂等唯一索引 + 遥测聚合复合索引
--
-- 已知风险声明（人工卡点2 已批准，dev 库执行）：
--   1. 唯一索引建立前先做重复数据检查（对账口径：同 signing+period 保留首条）；
--      若 dev 库存在重复，迁移会失败并回滚，需人工清理后重跑。
--   2. device_telemetry 索引创建为在线操作（CREATE INDEX 非 CONCURRENTLY，
--      事务内执行；dev 数据量小无锁表风险，生产执行应改用 CONCURRENTLY）。
--
-- 回滚方案：
--   DROP INDEX IF EXISTS idx_telemetry_sn_metric_time;
--   DROP INDEX IF EXISTS uk_vpp_settlement_signing_period;
-- =====================================================================

-- ---------- 1. VPP 结算幂等：同签约同周期唯一（应用层先查 + DB 唯一约束兜底并发） ----------
-- 预检查：存在重复则中断迁移（fail-fast，不允许静默吞掉重复结算）
DO $$
DECLARE
    dup_count INT;
BEGIN
    SELECT COUNT(*) INTO dup_count FROM (
        SELECT signing_id, period FROM vpp_settlement
        GROUP BY signing_id, period HAVING COUNT(*) > 1
    ) d;
    IF dup_count > 0 THEN
        RAISE EXCEPTION 'vpp_settlement 存在 % 组重复(signing_id, period)，请先人工对账清理再执行迁移', dup_count;
    END IF;
END $$;

CREATE UNIQUE INDEX uk_vpp_settlement_signing_period
    ON vpp_settlement(signing_id, period);

-- ---------- 2. 遥测聚合复合索引：计费逐时增量 / 收益装配按 SN+metric+time 窗口取数 ----------
-- V5 的 TimescaleDB 分支有 hypertable 自带索引，PG 普通表分支无任何二级索引，
-- 全表扫描是日账单生成的主要瓶颈（V5 分支下本索引与其不冲突）。
CREATE INDEX idx_telemetry_sn_metric_time
    ON device_telemetry(device_sn, metric, "time");
