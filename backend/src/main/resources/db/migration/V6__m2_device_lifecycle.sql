-- =====================================================================
-- M2 设备生命周期底座：设备影子 / OTA 固件管理 / 设备 API-Key
-- 全部为新增表，不动既有结构与数据。
-- =====================================================================

-- ---------- 设备影子（M2.1：期望态/报告态/版本） ----------
CREATE TABLE device_shadow (
    id             BIGSERIAL PRIMARY KEY,
    device_sn      VARCHAR(128) NOT NULL UNIQUE,
    tenant_id      BIGINT       NOT NULL DEFAULT 1,
    desired_state  TEXT         NOT NULL DEFAULT '{}',  -- 平台期望态（下发目标）
    reported_state TEXT         NOT NULL DEFAULT '{}',  -- 设备报告态（实际上报）
    version        BIGINT       NOT NULL DEFAULT 0,     -- 乐观锁版本，每次更新+1
    last_report_at TIMESTAMP,
    create_time    TIMESTAMP  NOT NULL DEFAULT now(),
    update_time    TIMESTAMP  NOT NULL DEFAULT now()
);
CREATE INDEX idx_shadow_tenant ON device_shadow(tenant_id);

-- ---------- OTA 固件档案（M2.3） ----------
CREATE TABLE firmware (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT       NOT NULL DEFAULT 1,
    product_id      BIGINT       NOT NULL,              -- 适用产品模板
    version         VARCHAR(64)  NOT NULL,              -- 如 1.2.3
    file_url        VARCHAR(512) NOT NULL,              -- 固件包地址（MinIO/本地）
    file_md5        VARCHAR(64)  NOT NULL,              -- 完整性校验
    file_size       BIGINT       NOT NULL DEFAULT 0,
    release_notes   TEXT,
    status          VARCHAR(16)  NOT NULL DEFAULT 'draft', -- draft/published/revoked
    create_time     TIMESTAMP  NOT NULL DEFAULT now(),
    update_time     TIMESTAMP  NOT NULL DEFAULT now(),
    UNIQUE (product_id, version)
);

-- ---------- OTA 任务（M2.3：分批/进度/回滚） ----------
CREATE TABLE ota_task (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT       NOT NULL DEFAULT 1,
    firmware_id   BIGINT       NOT NULL,
    name          VARCHAR(128) NOT NULL,
    batch_size    INT          NOT NULL DEFAULT 10,     -- 每批并发设备数
    batch_interval_seconds INT NOT NULL DEFAULT 60,     -- 批间隔
    status        VARCHAR(16)  NOT NULL DEFAULT 'pending', -- pending/running/paused/completed/failed/rolled_back
    create_time   TIMESTAMP  NOT NULL DEFAULT now(),
    update_time   TIMESTAMP  NOT NULL DEFAULT now()
);

CREATE TABLE ota_task_device (
    id           BIGSERIAL PRIMARY KEY,
    task_id      BIGINT      NOT NULL,
    device_id    BIGINT      NOT NULL,
    status       VARCHAR(16) NOT NULL DEFAULT 'pending', -- pending/notified/downloading/verified/success/failed/rolled_back
    error_msg    TEXT,
    batch_no     INT         NOT NULL DEFAULT 1,
    update_time  TIMESTAMP NOT NULL DEFAULT now(),
    UNIQUE (task_id, device_id)
);
CREATE INDEX idx_ota_task_device ON ota_task_device(task_id, status);

-- ---------- 设备 API-Key（M2.4：HTTP/EMQX 认证用） ----------
CREATE TABLE device_api_key (
    id           BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT      NOT NULL DEFAULT 1,
    device_id    BIGINT      NOT NULL,
    key_hash     VARCHAR(128) NOT NULL UNIQUE,          -- SHA-256(ak_xxx)，明文只在签发时返回一次
    key_suffix   VARCHAR(16) NOT NULL,                  -- 展示用尾 4 位
    status       VARCHAR(16) NOT NULL DEFAULT 'active', -- active/revoked
    expire_at    TIMESTAMP,
    last_used_at TIMESTAMP,
    create_time  TIMESTAMP NOT NULL DEFAULT now(),
    update_time  TIMESTAMP NOT NULL DEFAULT now()
);
CREATE INDEX idx_api_key_device ON device_api_key(device_id, status);
