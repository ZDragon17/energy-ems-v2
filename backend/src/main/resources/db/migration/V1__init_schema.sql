-- =============================================================
-- 工商业 EMS 基线表结构（PostgreSQL 16 / TimescaleDB）
-- 所有业务表预留 tenant_id；逻辑删除 deleted；审计字段 create_time/update_time
-- =============================================================

-- ---------- system 模块 ----------
CREATE TABLE sys_user (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT       NOT NULL DEFAULT 1,
    username    VARCHAR(64)  NOT NULL UNIQUE,
    password    VARCHAR(128) NOT NULL,
    nickname    VARCHAR(64),
    phone       VARCHAR(20),
    email       VARCHAR(128),
    status      SMALLINT     NOT NULL DEFAULT 1,   -- 1启用 0停用
    deleted     SMALLINT     NOT NULL DEFAULT 0,
    create_time TIMESTAMPTZ  NOT NULL DEFAULT now(),
    update_time TIMESTAMPTZ  NOT NULL DEFAULT now()
);
COMMENT ON TABLE sys_user IS '系统用户';

CREATE TABLE sys_role (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT      NOT NULL DEFAULT 1,
    code        VARCHAR(64) NOT NULL,
    name        VARCHAR(64) NOT NULL,
    remark      VARCHAR(255),
    deleted     SMALLINT    NOT NULL DEFAULT 0,
    create_time TIMESTAMPTZ NOT NULL DEFAULT now(),
    update_time TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE sys_user_role (
    id      BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    UNIQUE (user_id, role_id)
);

CREATE TABLE sys_menu (
    id        BIGSERIAL PRIMARY KEY,
    parent_id BIGINT      NOT NULL DEFAULT 0,
    name      VARCHAR(64) NOT NULL,
    type      VARCHAR(8)  NOT NULL,            -- M目录 C菜单 F按钮
    path      VARCHAR(128),
    component VARCHAR(128),
    perm      VARCHAR(128),
    icon      VARCHAR(64),
    sort      INT         NOT NULL DEFAULT 0
);

CREATE TABLE sys_role_menu (
    id      BIGSERIAL PRIMARY KEY,
    role_id BIGINT NOT NULL,
    menu_id BIGINT NOT NULL,
    UNIQUE (role_id, menu_id)
);

CREATE TABLE sys_operation_log (
    id         BIGSERIAL PRIMARY KEY,
    tenant_id  BIGINT      NOT NULL DEFAULT 1,
    user_id    BIGINT,
    username   VARCHAR(64),
    module     VARCHAR(64),
    action     VARCHAR(128),
    method     VARCHAR(255),
    params     TEXT,
    ip         VARCHAR(64),
    cost_ms    BIGINT,
    create_time TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE sys_white_label (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT      NOT NULL DEFAULT 1,
    system_name   VARCHAR(128) NOT NULL DEFAULT '工商业能源管理系统',
    logo_url      VARCHAR(512),
    login_bg_url  VARCHAR(512),
    favicon_url   VARCHAR(512)
);

-- ---------- site 模块 ----------
CREATE TABLE site (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT      NOT NULL DEFAULT 1,
    name            VARCHAR(128) NOT NULL,
    type            VARCHAR(16) NOT NULL,        -- factory / evcs / home
    address         VARCHAR(255),
    capacity_kw     NUMERIC(12,2),
    transformer_kva NUMERIC(12,2),
    status          SMALLINT    NOT NULL DEFAULT 1,
    deleted         SMALLINT    NOT NULL DEFAULT 0,
    create_time     TIMESTAMPTZ NOT NULL DEFAULT now(),
    update_time     TIMESTAMPTZ NOT NULL DEFAULT now()
);
COMMENT ON TABLE site IS '站点（数据隔离单元）';

CREATE TABLE user_site (
    id      BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    site_id BIGINT NOT NULL,
    UNIQUE (user_id, site_id)
);

-- ---------- device 模块 ----------
CREATE TABLE product_template (
    id               BIGSERIAL PRIMARY KEY,
    tenant_id        BIGINT      NOT NULL DEFAULT 1,
    category         VARCHAR(32) NOT NULL,     -- pcs / inverter / meter / charger
    name             VARCHAR(128) NOT NULL,
    manufacturer     VARCHAR(128),
    model            VARCHAR(128),
    thing_model_json JSONB,                    -- 属性/功能/事件物模型
    status           SMALLINT    NOT NULL DEFAULT 1,
    deleted          SMALLINT    NOT NULL DEFAULT 0,
    create_time      TIMESTAMPTZ NOT NULL DEFAULT now(),
    update_time      TIMESTAMPTZ NOT NULL DEFAULT now()
);
COMMENT ON TABLE product_template IS '产品模板（物模型）';

CREATE TABLE device_instance (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT      NOT NULL DEFAULT 1,
    site_id       BIGINT      NOT NULL,
    product_id    BIGINT      NOT NULL,
    sn            VARCHAR(128) NOT NULL UNIQUE,
    name          VARCHAR(128) NOT NULL,
    protocol      VARCHAR(32) NOT NULL DEFAULT 'mqtt',  -- modbus / mqtt
    status        VARCHAR(16) NOT NULL DEFAULT 'offline', -- online/offline/fault
    last_heartbeat TIMESTAMPTZ,
    deleted       SMALLINT    NOT NULL DEFAULT 0,
    create_time   TIMESTAMPTZ NOT NULL DEFAULT now(),
    update_time   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_device_site ON device_instance(site_id);

CREATE TABLE device_command_log (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT      NOT NULL DEFAULT 1,
    device_id   BIGINT      NOT NULL,
    function_code VARCHAR(64),
    params      TEXT,
    result      VARCHAR(32),
    operator_id BIGINT,
    create_time TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 时序数据（TimescaleDB hypertable；扩展由部署脚本创建）
CREATE TABLE device_telemetry (
    time        TIMESTAMPTZ NOT NULL,
    device_sn   VARCHAR(128) NOT NULL,
    metric      VARCHAR(64)  NOT NULL,
    value       NUMERIC(18,4)
);
-- 创建超表：SELECT create_hypertable('device_telemetry','time', if_not_exists => TRUE);

-- ---------- tariff 模块 ----------
CREATE TABLE tariff_scheme (
    id           BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT      NOT NULL DEFAULT 1,
    site_id      BIGINT      NOT NULL,
    name         VARCHAR(128) NOT NULL,
    mode         VARCHAR(16) NOT NULL,       -- tou / stepped / demand
    effective_date DATE,
    deleted      SMALLINT    NOT NULL DEFAULT 0,
    create_time  TIMESTAMPTZ NOT NULL DEFAULT now(),
    update_time  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE tariff_tou_period (
    id           BIGSERIAL PRIMARY KEY,
    scheme_id    BIGINT NOT NULL,
    period_type  VARCHAR(16) NOT NULL,      -- peak / flat / valley
    start_time   TIME NOT NULL,
    end_time     TIME NOT NULL,
    price        NUMERIC(10,4) NOT NULL
);

CREATE TABLE tariff_step (
    id         BIGSERIAL PRIMARY KEY,
    scheme_id  BIGINT NOT NULL,
    step_index INT NOT NULL,
    lower_kwh  NUMERIC(14,2) NOT NULL,
    upper_kwh  NUMERIC(14,2),
    price      NUMERIC(10,4) NOT NULL
);

CREATE TABLE tariff_demand (
    id              BIGSERIAL PRIMARY KEY,
    scheme_id       BIGINT NOT NULL,
    price_per_kw    NUMERIC(10,4) NOT NULL,
    demand_type     VARCHAR(16) NOT NULL DEFAULT 'max'
);

-- ---------- billing 模块 ----------
CREATE TABLE bill_daily (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT NOT NULL DEFAULT 1,
    site_id       BIGINT NOT NULL,
    bill_date     DATE NOT NULL,
    kwh           NUMERIC(14,2) NOT NULL DEFAULT 0,
    peak_kwh      NUMERIC(14,2) NOT NULL DEFAULT 0,
    flat_kwh      NUMERIC(14,2) NOT NULL DEFAULT 0,
    valley_kwh    NUMERIC(14,2) NOT NULL DEFAULT 0,
    energy_fee    NUMERIC(14,2) NOT NULL DEFAULT 0,
    demand_fee    NUMERIC(14,2) NOT NULL DEFAULT 0,
    total_fee     NUMERIC(14,2) NOT NULL DEFAULT 0,
    UNIQUE (site_id, bill_date)
);

CREATE TABLE bill_monthly (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT NOT NULL DEFAULT 1,
    site_id     BIGINT NOT NULL,
    bill_month  VARCHAR(7) NOT NULL,        -- yyyy-MM
    kwh         NUMERIC(14,2) NOT NULL DEFAULT 0,
    energy_fee  NUMERIC(14,2) NOT NULL DEFAULT 0,
    demand_fee  NUMERIC(14,2) NOT NULL DEFAULT 0,
    total_fee   NUMERIC(14,2) NOT NULL DEFAULT 0,
    status      VARCHAR(16) NOT NULL DEFAULT 'generated',
    UNIQUE (site_id, bill_month)
);

CREATE TABLE bill_item (
    id         BIGSERIAL PRIMARY KEY,
    bill_id    BIGINT NOT NULL,
    bill_type  VARCHAR(8) NOT NULL,          -- daily/monthly
    item_type  VARCHAR(32) NOT NULL,
    item_name  VARCHAR(128),
    amount     NUMERIC(14,2) NOT NULL DEFAULT 0,
    detail_json JSONB
);

CREATE TABLE manual_meter (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT NOT NULL DEFAULT 1,
    site_id     BIGINT NOT NULL,
    record_date DATE NOT NULL,
    kwh         NUMERIC(14,2) NOT NULL,
    remark      VARCHAR(255)
);

-- ---------- alert 模块 ----------
CREATE TABLE alert_rule (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT NOT NULL DEFAULT 1,
    site_id     BIGINT,
    device_id   BIGINT,
    metric      VARCHAR(64) NOT NULL,
    op          VARCHAR(8)  NOT NULL,        -- gt / lt / eq
    threshold   NUMERIC(18,4) NOT NULL,
    level       VARCHAR(16) NOT NULL,        -- urgent / important / info
    message_tpl VARCHAR(255),
    enabled     SMALLINT NOT NULL DEFAULT 1
);

CREATE TABLE alert_record (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT NOT NULL DEFAULT 1,
    site_id     BIGINT,
    device_id   BIGINT,
    rule_id     BIGINT,
    level       VARCHAR(16) NOT NULL,
    metric      VARCHAR(64),
    value       NUMERIC(18,4),
    message     VARCHAR(255),
    status      VARCHAR(16) NOT NULL DEFAULT 'active', -- active/ack/recovered
    occur_time  TIMESTAMPTZ NOT NULL DEFAULT now(),
    ack_time    TIMESTAMPTZ,
    recover_time TIMESTAMPTZ
);
CREATE INDEX idx_alert_site ON alert_record(site_id, status);

-- ---------- revenue 模块 ----------
CREATE TABLE revenue_daily (
    id               BIGSERIAL PRIMARY KEY,
    tenant_id        BIGINT NOT NULL DEFAULT 1,
    site_id          BIGINT NOT NULL,
    revenue_date     DATE NOT NULL,
    arbitrage_fee    NUMERIC(14,2) NOT NULL DEFAULT 0,
    demand_save_fee  NUMERIC(14,2) NOT NULL DEFAULT 0,
    charge_fee       NUMERIC(14,2) NOT NULL DEFAULT 0,
    service_fee      NUMERIC(14,2) NOT NULL DEFAULT 0,
    total            NUMERIC(14,2) NOT NULL DEFAULT 0,
    UNIQUE (site_id, revenue_date)
);

-- ---------- vpp 模块 ----------
CREATE TABLE vpp_signing (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT NOT NULL DEFAULT 1,
    site_id             BIGINT NOT NULL,
    adjustable_kw       NUMERIC(12,2) NOT NULL,
    start_date          DATE,
    end_date            DATE,
    status              VARCHAR(16) NOT NULL DEFAULT 'signed'
);

CREATE TABLE vpp_dispatch (
    id             BIGSERIAL PRIMARY KEY,
    signing_id     BIGINT NOT NULL,
    dispatch_date  DATE NOT NULL,
    reduction_kw   NUMERIC(12,2) NOT NULL,
    hours          NUMERIC(6,2) NOT NULL,
    remark         VARCHAR(255)
);

CREATE TABLE vpp_settlement (
    id                    BIGSERIAL PRIMARY KEY,
    signing_id            BIGINT NOT NULL,
    period                VARCHAR(16) NOT NULL,
    capacity_compensation NUMERIC(14,2) NOT NULL DEFAULT 0,
    energy_compensation   NUMERIC(14,2) NOT NULL DEFAULT 0,
    total                 NUMERIC(14,2) NOT NULL DEFAULT 0
);
