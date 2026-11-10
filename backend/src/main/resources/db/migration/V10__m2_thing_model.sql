-- =====================================================================
-- M2.2 物模型动态注册与版本化（纯新增表，不动既有结构与数据）
--
-- thing_model_version：产品物模型发布即快照（properties/functions/events 全量 JSON），
--   版本号产品内单调递增，历史版本可回看（设备侧兼容性由快照锁定）。
-- thing_register_map：物模型指标 → Modbus 寄存器映射，替换 ModbusRtuCodec
--   内置占位映射；无映射的产品回落占位（老设备零影响）。
-- =====================================================================

-- ---------- 物模型版本快照 ----------
CREATE TABLE thing_model_version (
    id           BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT       NOT NULL DEFAULT 1,
    product_id   BIGINT       NOT NULL,
    version_no   INT          NOT NULL,              -- 产品内单调递增，发布 +1
    model_json   TEXT         NOT NULL,              -- {properties:[], functions:[], events:[]} 全量快照
    compat_note  VARCHAR(255),                       -- 与上一版的兼容性结论（记录不兼容项）
    create_time  TIMESTAMP    NOT NULL DEFAULT now(),
    UNIQUE (product_id, version_no)
);
CREATE INDEX idx_thing_model_product ON thing_model_version(product_id, version_no DESC);

-- ---------- Modbus 寄存器映射 ----------
CREATE TABLE thing_register_map (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT      NOT NULL DEFAULT 1,
    product_id    BIGINT      NOT NULL,
    metric        VARCHAR(64) NOT NULL,              -- 指标名（与物模型 property 的 metric 对齐）
    register_addr INT         NOT NULL,              -- 起始寄存器地址（如 40001，每指标占 2 寄存器）
    register_type VARCHAR(16) NOT NULL DEFAULT 'holding', -- holding/input
    scale         INT         NOT NULL DEFAULT 2,    -- 协议值 × 10^-scale = 业务值
    create_time   TIMESTAMP   NOT NULL DEFAULT now(),
    UNIQUE (product_id, metric)
);
CREATE INDEX idx_register_map_addr ON thing_register_map(product_id, register_addr);
