-- V18: VPP 结算记录落库所用单价与来源，使每笔结算可追溯当时的计价口径
--
-- 背景：Wave C 起结算读签约行级单价（vpp_signing.capacity_price_per_kw/energy_price_per_kwh），
-- 签约无单价时回退历史固定价 15/0.5。结算金额的“单价来源”此前只写日志、不入库，
-- 事后对账（金额卡点）无法从数据本身还原当时用的是签约价还是兜底价。
--
-- 影响范围：vpp_settlement 仅新增 3 个可空列（元数据操作，不重写存量行、不锁表重建）；
--   存量行三列为 NULL，页面继续显示 "--"，此后新结算才有值。
-- 回滚：ALTER TABLE vpp_settlement DROP COLUMN capacity_price_used, DROP COLUMN energy_price_used,
--   DROP COLUMN price_source;（无其他对象依赖这三列）

ALTER TABLE vpp_settlement ADD COLUMN IF NOT EXISTS capacity_price_used NUMERIC(12,4);
ALTER TABLE vpp_settlement ADD COLUMN IF NOT EXISTS energy_price_used   NUMERIC(12,4);
ALTER TABLE vpp_settlement ADD COLUMN IF NOT EXISTS price_source        VARCHAR(16);

COMMENT ON COLUMN vpp_settlement.capacity_price_used IS '本次结算所用容量单价 元/kW·月（空=迁移前的历史结算，口径不可追溯）';
COMMENT ON COLUMN vpp_settlement.energy_price_used   IS '本次结算所用电量单价 元/kWh（空=迁移前的历史结算）';
COMMENT ON COLUMN vpp_settlement.price_source        IS '单价来源：signing=签约行级单价 / fallback=签约无单价回退历史固定价 15/0.5';
