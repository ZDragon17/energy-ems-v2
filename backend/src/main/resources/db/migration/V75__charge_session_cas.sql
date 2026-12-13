-- V75: 充电会话结算 CAS（横向扩展批次 §1）
-- idx_charge_session_device_open(device_id, status) 普通索引 → 部分唯一索引
-- 开单走 INSERT ... ON CONFLICT (device_id) WHERE status='charging'
-- 结算走单条 UPDATE 内联活动证据原子复验（应用层）

-- 部分唯一索引：每设备至多一条 charging 会话
-- DROP idx_alert 同理（F4）：先清同名 INVALID 残留再建，防 IF NOT EXISTS 静默跳过
DROP INDEX IF EXISTS idx_charge_session_device_open;
DROP INDEX IF EXISTS idx_charge_session_device_charging;
CREATE UNIQUE INDEX IF NOT EXISTS idx_charge_session_device_charging
    ON charge_session (device_id)
    WHERE status = 'charging';
