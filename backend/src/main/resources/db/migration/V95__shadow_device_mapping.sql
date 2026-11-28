-- 影子结算：外部计量系统 ↔ 平台设备的映射层。
--
-- 影子结算验收（SHADOW-SETTLEMENT-ACCEPTANCE）要求平台电量与外部电表/结算系统
-- 数据可逐设备对账：本表把外部系统的设备编号映射到平台 device_instance，
-- 是对账证据归集（shadow-settlement-export.sql / enterprise-acceptance.py）的
-- 设备维度主数据。
--
-- 一条 active 映射 = (租户, 外部系统, 外部设备编号, 数据口径) 唯一，
-- 由部分唯一索引强制；停用（retired）后允许同编号重新建映射。
CREATE TABLE IF NOT EXISTS shadow_device_mapping (
    id                 BIGSERIAL    PRIMARY KEY,
    tenant_id          BIGINT       NOT NULL,
    site_id            BIGINT       NOT NULL,
    device_id          BIGINT       NOT NULL,
    source_system      VARCHAR(64)  NOT NULL,
    external_device_id VARCHAR(128) NOT NULL,
    external_serial    VARCHAR(128),
    -- 数据口径：energy 电量 / demand 需量 / revenue 收入 / ocpp 充电订单
    data_scope         VARCHAR(32)  NOT NULL DEFAULT 'energy',
    -- active 生效 / retired 停用（保留历史，不物理删）
    status             VARCHAR(16)  NOT NULL DEFAULT 'active',
    effective_from     DATE,
    effective_to       DATE,
    note               TEXT,
    create_time        TIMESTAMP    NOT NULL DEFAULT now(),
    update_time        TIMESTAMP
);

-- active 唯一性全部走部分唯一索引（只约束 active 行；停用行保留历史、允许重建）：
-- 外部编号侧：同一外部系统下同编号同口径只允许一条生效映射
CREATE UNIQUE INDEX IF NOT EXISTS uk_shadow_mapping_active_external
    ON shadow_device_mapping (tenant_id, source_system, external_device_id, data_scope)
    WHERE status = 'active';

-- 设备侧：同一设备同一外部系统同一口径只允许指向一个外部编号
CREATE UNIQUE INDEX IF NOT EXISTS uk_shadow_mapping_active_device
    ON shadow_device_mapping (tenant_id, device_id, source_system, data_scope)
    WHERE status = 'active';

CREATE INDEX IF NOT EXISTS idx_shadow_mapping_site
    ON shadow_device_mapping (site_id);

COMMENT ON TABLE shadow_device_mapping IS
    '影子结算的外部设备映射：外部系统设备编号 → 平台 device_instance，按数据口径隔离';
COMMENT ON COLUMN shadow_device_mapping.data_scope IS
    '数据口径：energy 电量 / demand 需量 / revenue 收入 / ocpp 充电订单';
