-- 站点投运签认留痕。演练和现场按类型独立查询，历史行随站点保留。
CREATE TABLE site_commissioning (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL,
    site_id             BIGINT NOT NULL,
    mode                VARCHAR(16) NOT NULL CHECK (mode IN ('simulation', 'field')),
    config_fingerprint  VARCHAR(64) NOT NULL CHECK (length(config_fingerprint) = 64),
    points_ref          VARCHAR(200) NOT NULL,
    metering_ref        VARCHAR(200) NOT NULL,
    notification_ref    VARCHAR(200) NOT NULL,
    pcs_semantics       VARCHAR(16) NOT NULL CHECK (pcs_semantics IN ('notApplicable', 'incremental', 'cumulative', 'unknown')),
    meter_sample_at     TIMESTAMPTZ NOT NULL,
    signed_by           BIGINT NOT NULL,
    signed_at           TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_site_commissioning_latest ON site_commissioning(tenant_id, site_id, mode, id DESC);
