-- V80: VPP 结算基线来源标注（接口预留）
--
-- 背景：结算当前按 vpp_dispatch 填报行计算容量/电量补偿（reported 口径）。
-- 电网侧真实考核要求实测基线（metered 口径），但无电网侧数据源可接入。
-- 本迁移只加来源标注列，metered 算法将来接入时实现，当前恒写 'reported'，零行为变化。
--
-- 影响范围：vpp_settlement 加 1 列，带默认值，存量行回填 reported。
-- 回滚：ALTER TABLE vpp_settlement DROP COLUMN IF EXISTS baseline_source;

ALTER TABLE vpp_settlement ADD COLUMN IF NOT EXISTS baseline_source VARCHAR(16) NOT NULL DEFAULT 'reported';

ALTER TABLE vpp_settlement
    ADD CONSTRAINT ck_vpp_settlement_baseline CHECK (baseline_source IN ('reported', 'metered'));

COMMENT ON COLUMN vpp_settlement.baseline_source IS '结算基线口径：reported=按调度填报（现状）/ metered=按实测基线（预留，未实现）';
