-- =====================================================================
-- OCPP 计费桥接幂等列（V92）
--
-- 只给 ocpp_transaction 加一列 charge_session_id：T04 的 OcppBillingBridge
-- 在事务 Ended 时生成 charge_session 后回填本列，作为"已桥接"的幂等标志。
-- 本阶段只建列与索引，不写任何桥接逻辑。
-- =====================================================================

ALTER TABLE ocpp_transaction ADD COLUMN IF NOT EXISTS charge_session_id BIGINT;

CREATE INDEX IF NOT EXISTS idx_ocpp_tx_bridge
    ON ocpp_transaction (tenant_id, charge_session_id)
    WHERE charge_session_id IS NOT NULL;

COMMENT ON COLUMN ocpp_transaction.charge_session_id IS 'OCPP 事务桥接生成的 charge_session 主键（T04 幂等回填）';
