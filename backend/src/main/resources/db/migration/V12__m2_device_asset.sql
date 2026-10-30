-- =====================================================================
-- M2.5 设备全生命周期：资产档案 + 生命周期事件留痕（纯新增表）
--
-- 运行态（online/offline）仍由心跳驱动；本批补齐的是「资产业务态」：
-- 采购/安装/维保/巡检/更换档案记录 + 注册/报废等生命周期事件审计，
-- 报废为终态（status=scrapped + 逻辑删，行保留供审计）。
-- =====================================================================

-- ---------- 设备资产档案 ----------
CREATE TABLE device_asset_record (
    id           BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT       NOT NULL DEFAULT 1,
    device_id    BIGINT       NOT NULL,
    record_type  VARCHAR(16)  NOT NULL,              -- procure/install/maintain/inspect/replace/scrap
    content      TEXT         NOT NULL,              -- 记录正文（供应商/工单/巡检结论等）
    operator     VARCHAR(64),                        -- 经办人
    record_time  TIMESTAMP    NOT NULL DEFAULT now(),
    create_time  TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX idx_asset_record_device ON device_asset_record(device_id, record_time DESC);

-- ---------- 生命周期事件 ----------
CREATE TABLE device_lifecycle_event (
    id           BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT       NOT NULL DEFAULT 1,
    device_id    BIGINT       NOT NULL,
    event_type   VARCHAR(16)  NOT NULL,              -- register/activate/bind/unbind/offline/scrap
    detail       VARCHAR(255),                       -- 事件说明（离线原因/操作人等）
    create_time  TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX idx_lifecycle_event_device ON device_lifecycle_event(device_id, create_time DESC);
