-- V97: 领域能力引擎的持久化结构。
--
-- V96 只提供了对象/关系/规则/事件四张通用表，能"登记"概念但算不出业务结果。
-- 本迁移为六类需要关系结构的领域能力建专表：市场清算、总账、OTA 下载、
-- 数据质量、外部系统同步。AI 域复用 V96 的 domain_object/domain_event
-- （特征集/训练任务/推理服务/实验都是类型化对象，回流与监控是事件）。
--
-- 幂等：CREATE TABLE IF NOT EXISTS / CREATE UNIQUE INDEX IF NOT EXISTS，无破坏性 DDL。

-- ---------------------------------------------------------------------
-- 1) 市场清算：基线、偏差考核与容量市场义务结算
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS market_clearing_result (
    id                    BIGSERIAL    PRIMARY KEY,
    tenant_id             BIGINT       NOT NULL,
    site_id               BIGINT       NOT NULL,
    period                VARCHAR(16)  NOT NULL,          -- yyyy-MM
    market                VARCHAR(32)  NOT NULL,          -- 市场主体/机构
    product               VARCHAR(32)  NOT NULL,          -- 品种：frequency/reserve/ramp/capacity
    baseline_method       VARCHAR(32)  NOT NULL,          -- simple_average / high_x_of_x
    baseline_kwh          NUMERIC(18,4) NOT NULL DEFAULT 0,
    scheduled_kwh         NUMERIC(18,4) NOT NULL DEFAULT 0,
    measured_kwh          NUMERIC(18,4) NOT NULL DEFAULT 0,
    deviation_kwh         NUMERIC(18,4) NOT NULL DEFAULT 0,
    deviation_rate        NUMERIC(9,6)  NOT NULL DEFAULT 0,
    deadband_kwh          NUMERIC(18,4) NOT NULL DEFAULT 0,
    assessment_kwh        NUMERIC(18,4) NOT NULL DEFAULT 0,
    penalty_amount        NUMERIC(18,4) NOT NULL DEFAULT 0,
    penalty_coefficient   NUMERIC(12,6) NOT NULL DEFAULT 0,
    capacity_obligation_kw NUMERIC(18,4) NOT NULL DEFAULT 0,
    capacity_price_per_kw NUMERIC(12,6) NOT NULL DEFAULT 0,
    capacity_payment      NUMERIC(18,4) NOT NULL DEFAULT 0,
    currency              VARCHAR(3)   NOT NULL DEFAULT 'CNY',
    algorithm_version     VARCHAR(32)  NOT NULL,
    input_snapshot        JSONB        NOT NULL DEFAULT '{}'::jsonb,
    status                VARCHAR(16)  NOT NULL DEFAULT 'cleared',
    create_time           TIMESTAMP    NOT NULL DEFAULT now(),
    update_time           TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_market_clearing_identity
    ON market_clearing_result (tenant_id, site_id, period, market, product);
CREATE INDEX IF NOT EXISTS idx_market_clearing_site
    ON market_clearing_result (tenant_id, site_id, period);

COMMENT ON TABLE market_clearing_result IS
    '电力市场清算结果：基线、偏差考核与容量市场义务结算（V97）';
COMMENT ON COLUMN market_clearing_result.deviation_rate IS
    '偏差率 = deviation_kwh / baseline_kwh，基线为 0 时记 0';
COMMENT ON COLUMN market_clearing_result.assessment_kwh IS
    '考核电量 = 超出死区的偏差绝对值，未超死区为 0';

-- ---------------------------------------------------------------------
-- 2) 总账：科目、会计账期与复式记账分录
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS gl_account (
    id            BIGSERIAL    PRIMARY KEY,
    tenant_id     BIGINT       NOT NULL,
    code          VARCHAR(64)  NOT NULL,
    name          VARCHAR(128) NOT NULL,
    account_type  VARCHAR(16)  NOT NULL,   -- asset/liability/equity/revenue/expense
    normal_balance VARCHAR(8) NOT NULL DEFAULT 'debit', -- debit/credit
    currency      VARCHAR(3)   NOT NULL DEFAULT 'CNY',
    enabled       BOOLEAN      NOT NULL DEFAULT true,
    create_time   TIMESTAMP    NOT NULL DEFAULT now(),
    update_time   TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_gl_account_code
    ON gl_account (tenant_id, code);

COMMENT ON TABLE gl_account IS '总账科目（V97）';

CREATE TABLE IF NOT EXISTS gl_accounting_period (
    id           BIGSERIAL    PRIMARY KEY,
    tenant_id    BIGINT       NOT NULL,
    site_id      BIGINT       NOT NULL,
    period       VARCHAR(16)  NOT NULL,     -- yyyy-MM
    status       VARCHAR(16)  NOT NULL DEFAULT 'open',  -- open/closed/posted
    close_time   TIMESTAMP,
    posted_time  TIMESTAMP,
    create_time  TIMESTAMP    NOT NULL DEFAULT now(),
    update_time  TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_gl_period_identity
    ON gl_accounting_period (tenant_id, site_id, period);

COMMENT ON TABLE gl_accounting_period IS '会计账期与封账/过账状态（V97）';

CREATE TABLE IF NOT EXISTS gl_entry (
    id                BIGSERIAL    PRIMARY KEY,
    tenant_id         BIGINT       NOT NULL,
    site_id           BIGINT       NOT NULL,
    period            VARCHAR(16)  NOT NULL,
    entry_no          VARCHAR(32)  NOT NULL,
    entry_date        DATE         NOT NULL,
    source_type       VARCHAR(32)  NOT NULL,   -- receivable/payable/bill/ota/settlement/manual
    source_id         VARCHAR(64),
    description       VARCHAR(255),
    account_code      VARCHAR(64)  NOT NULL,
    direction         VARCHAR(8)   NOT NULL,   -- debit/credit
    amount            NUMERIC(18,4) NOT NULL,
    tax_amount        NUMERIC(18,4) NOT NULL DEFAULT 0,
    currency          VARCHAR(3)   NOT NULL DEFAULT 'CNY',
    fx_rate           NUMERIC(18,8) NOT NULL DEFAULT 1,
    base_amount       NUMERIC(18,4) NOT NULL,   -- amount * fx_rate（本位币）
    reversal_of       BIGINT,                    -- 红字：指向被冲销分录
    status            VARCHAR(16)  NOT NULL DEFAULT 'posted', -- posted/reversed
    algorithm_version VARCHAR(32)  NOT NULL,
    create_time       TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_gl_entry_identity
    ON gl_entry (tenant_id, site_id, entry_no, account_code, direction);
CREATE INDEX IF NOT EXISTS idx_gl_entry_period
    ON gl_entry (tenant_id, site_id, period, account_code);
CREATE INDEX IF NOT EXISTS idx_gl_entry_reversal
    ON gl_entry (tenant_id, reversal_of);

COMMENT ON TABLE gl_entry IS '总账分录（V97）：借贷必平，红字以 reversal_of 关联原分录';
COMMENT ON COLUMN gl_entry.base_amount IS '本位币金额 = amount * fx_rate';

-- ---------------------------------------------------------------------
-- 3) OTA 设备侧下载协议会话（断点续传、签名校验、自动回滚）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS ota_download_session (
    id               BIGSERIAL    PRIMARY KEY,
    tenant_id        BIGINT       NOT NULL,
    site_id          BIGINT       NOT NULL,
    device_id        BIGINT,
    sn               VARCHAR(64)  NOT NULL,
    firmware_code    VARCHAR(64)  NOT NULL,
    version          VARCHAR(32)  NOT NULL,
    total_size       BIGINT       NOT NULL,
    chunk_size       BIGINT       NOT NULL,
    transferred_bytes BIGINT      NOT NULL DEFAULT 0,
    resume_offset    BIGINT       NOT NULL DEFAULT 0,
    checksum_sha256  VARCHAR(64)  NOT NULL,
    signature        TEXT,
    status           VARCHAR(16)  NOT NULL DEFAULT 'planned', -- planned/downloading/verified/completed/failed/rolled_back
    failure_reason   VARCHAR(256),
    health_snapshot  JSONB        NOT NULL DEFAULT '{}'::jsonb,
    algorithm_version VARCHAR(32) NOT NULL,
    create_time      TIMESTAMP    NOT NULL DEFAULT now(),
    update_time      TIMESTAMP,
    completed_time   TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_ota_session_identity
    ON ota_download_session (tenant_id, sn, firmware_code, version);
CREATE INDEX IF NOT EXISTS idx_ota_session_device
    ON ota_download_session (tenant_id, site_id, status);

COMMENT ON TABLE ota_download_session IS
    'OTA 设备侧下载会话：分片偏移、续传位置、校验与回滚（V97）';

-- ---------------------------------------------------------------------
-- 4) 数据质量发现项（完整度、异常、漂移、插值）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS data_quality_finding (
    id              BIGSERIAL    PRIMARY KEY,
    tenant_id       BIGINT       NOT NULL,
    site_id         BIGINT       NOT NULL,
    device_id       BIGINT,
    metric          VARCHAR(128) NOT NULL,
    kind            VARCHAR(24)  NOT NULL,  -- completeness/anomaly/drift/interpolation
    window_start    TIMESTAMP    NOT NULL,
    window_end      TIMESTAMP    NOT NULL,
    observed_value  NUMERIC(18,6),
    expected_value  NUMERIC(18,6),
    deviation_score NUMERIC(18,6),
    severity        VARCHAR(16)  NOT NULL DEFAULT 'info',
    status          VARCHAR(16)  NOT NULL DEFAULT 'open', -- open/handled/ignored
    resolution      VARCHAR(256),
    detail          JSONB        NOT NULL DEFAULT '{}'::jsonb,
    algorithm_version VARCHAR(32) NOT NULL,
    create_time     TIMESTAMP    NOT NULL DEFAULT now(),
    update_time     TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_data_quality_finding_identity
    ON data_quality_finding (tenant_id, site_id, metric, kind, window_start, window_end);
CREATE INDEX IF NOT EXISTS idx_data_quality_finding_open
    ON data_quality_finding (tenant_id, site_id, status, kind);

COMMENT ON TABLE data_quality_finding IS
    '数据质量发现项：完整度、异常检测、传感器漂移与插值（V97）';

-- ---------------------------------------------------------------------
-- 5) 外部系统同步作业（同步策略、重试、退避与回调留痕）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS integration_sync_job (
    id               BIGSERIAL    PRIMARY KEY,
    tenant_id        BIGINT       NOT NULL,
    site_id          BIGINT,
    system_code      VARCHAR(64)  NOT NULL,
    direction        VARCHAR(16)  NOT NULL DEFAULT 'outbound', -- inbound/outbound
    resource         VARCHAR(128) NOT NULL,
    idempotency_key  VARCHAR(128) NOT NULL,
    status           VARCHAR(16)  NOT NULL DEFAULT 'pending', -- pending/running/succeeded/failed
    attempts         INT          NOT NULL DEFAULT 0,
    next_retry_at    TIMESTAMP,
    last_error       VARCHAR(512),
    request_digest   VARCHAR(64),
    response_digest  VARCHAR(64),
    policy_snapshot  JSONB        NOT NULL DEFAULT '{}'::jsonb,
    create_time      TIMESTAMP    NOT NULL DEFAULT now(),
    update_time      TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_integration_sync_identity
    ON integration_sync_job (tenant_id, system_code, idempotency_key);
CREATE INDEX IF NOT EXISTS idx_integration_sync_retry
    ON integration_sync_job (tenant_id, status, next_retry_at);

COMMENT ON TABLE integration_sync_job IS
    '外部系统同步作业：幂等键、重试退避与失败隔离（V97）';

-- 平台侧菜单与角色绑定：外部系统接入与域能力运维归平台管理
INSERT INTO sys_menu (id, parent_id, name, type, path, sort)
VALUES (97, 5, '领域能力引擎', 'C', '/admin/domain-capabilities', 13)
ON CONFLICT (id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, 97
ON CONFLICT DO NOTHING;
