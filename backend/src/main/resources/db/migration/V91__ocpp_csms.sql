-- =====================================================================
-- OCPP 2.0.1 CSMS 底座（V91）
--
-- 充电桩作为 device_instance(protocol='ocpp', category='charger') 接入，
-- 本迁移只补 OCPP 协议特有的三层：桩状态 / 枪口 connector / 事务 transaction，
-- 以及 CALL messageId 幂等表。遥测、告警、计费仍走项目现有链路。
-- 租户态表均带 tenant_id，站点态带 site_id，全部唯一键含 tenant_id 防跨租户串数据。
-- =====================================================================

CREATE TABLE IF NOT EXISTS ocpp_charge_point (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT      NOT NULL DEFAULT 1,
    site_id         BIGINT,
    device_id       BIGINT      NOT NULL,
    charge_point_id VARCHAR(64) NOT NULL,
    vendor          VARCHAR(128),
    model           VARCHAR(128),
    serial_number   VARCHAR(128),
    firmware_version VARCHAR(64),
    -- BootNotification 状态：Accepted / Pending / Rejected
    boot_status     VARCHAR(16) NOT NULL DEFAULT 'Pending',
    heartbeat_at    TIMESTAMP,
    last_boot_at    TIMESTAMP,
    create_time     TIMESTAMP   NOT NULL DEFAULT now(),
    update_time     TIMESTAMP   NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, charge_point_id)
);
CREATE INDEX IF NOT EXISTS idx_ocpp_cp_device ON ocpp_charge_point (device_id);

CREATE TABLE IF NOT EXISTS ocpp_connector (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT      NOT NULL DEFAULT 1,
    charge_point_id VARCHAR(64) NOT NULL,
    connector_id    INT         NOT NULL,
    -- StatusNotification 状态（OCPP 2.0.1 ConnectorStatusEnum）
    status          VARCHAR(32) NOT NULL DEFAULT 'Unavailable',
    error_code      VARCHAR(64) NOT NULL DEFAULT 'NoError',
    current_transaction_id VARCHAR(64),
    update_time     TIMESTAMP   NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, charge_point_id, connector_id)
);

CREATE TABLE IF NOT EXISTS ocpp_transaction (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT      NOT NULL DEFAULT 1,
    site_id         BIGINT,
    device_id       BIGINT      NOT NULL,
    charge_point_id VARCHAR(64) NOT NULL,
    connector_id    INT         NOT NULL,
    transaction_id  VARCHAR(64) NOT NULL,
    id_token        VARCHAR(64),
    -- Started / Updated / Ended
    status          VARCHAR(16) NOT NULL,
    started_at      TIMESTAMP,
    ended_at        TIMESTAMP,
    start_kwh       NUMERIC(18, 4),
    end_kwh         NUMERIC(18, 4),
    energy_kwh      NUMERIC(18, 4),
    stop_reason     VARCHAR(32),
    create_time     TIMESTAMP   NOT NULL DEFAULT now(),
    update_time     TIMESTAMP   NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, charge_point_id, transaction_id)
);
CREATE INDEX IF NOT EXISTS idx_ocpp_tx_site_time ON ocpp_transaction (site_id, started_at DESC);
CREATE INDEX IF NOT EXISTS idx_ocpp_tx_cp_active
    ON ocpp_transaction (tenant_id, charge_point_id, status)
    WHERE status IN ('Started', 'Updated');

-- OCPP 要求 CSMS 对同一 (chargePointId, messageId) 的重复 CALL 幂等回执。
-- 只记入站 CALL；CALLRESULT 由服务端内存 pending 表按 messageId 配对。
CREATE TABLE IF NOT EXISTS ocpp_message_receipt (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT      NOT NULL DEFAULT 1,
    charge_point_id VARCHAR(64) NOT NULL,
    message_id      VARCHAR(64) NOT NULL,
    action          VARCHAR(64) NOT NULL,
    response_json   TEXT,
    create_time     TIMESTAMP   NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, charge_point_id, message_id)
);
CREATE INDEX IF NOT EXISTS idx_ocpp_receipt_expiry
    ON ocpp_message_receipt (create_time);

COMMENT ON TABLE ocpp_charge_point IS 'OCPP 2.0.1 充电桩状态（device_instance 的协议扩展）';
COMMENT ON TABLE ocpp_connector IS '充电桩枪口状态；connector 是设备下一对多维度';
COMMENT ON TABLE ocpp_transaction IS 'OCPP 事务状态机；与遥测驱动的 charge_session 并存';
COMMENT ON TABLE ocpp_message_receipt IS 'CALL messageId 幂等回执，防重连重放导致重复计费';
