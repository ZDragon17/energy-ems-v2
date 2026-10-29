-- =============================================================
-- V3：结构与现网对齐（收敛根目录手工补丁 SQL）
--
-- 背景：
--  1. fix_timestamps.sql：V1 的 TIMESTAMPTZ 列与实体 LocalDateTime/pgjdbc 不兼容
--     （pgjdbc 不支持 timestamptz -> LocalDateTime 读取），现网已手工 ALTER 为
--     无时区 timestamp（应用层统一 GMT+8，见 application.yml jackson time-zone）。
--  2. tenant_module.sql：租户模块裁剪表此前只在根目录补丁中存在，未进迁移链，
--     新库登录即报 relation "tenant_module" does not exist。
-- 本迁移使全新环境 Flyway 建库后与现网结构一致。
-- =============================================================

-- ---------- 1. 时间列对齐：timestamptz -> timestamp（幂等，重复执行无副作用） ----------
DO $$
DECLARE
    r RECORD;
BEGIN
    FOR r IN
        SELECT table_name, column_name
        FROM information_schema.columns
        WHERE table_schema = 'public'
          AND data_type = 'timestamp with time zone'
          AND column_name IN ('create_time', 'update_time', 'last_heartbeat',
                              'occur_time', 'ack_time', 'recover_time', 'time')
    LOOP
        EXECUTE format('ALTER TABLE %I ALTER COLUMN %I TYPE TIMESTAMP WITHOUT TIME ZONE USING %I AT TIME ZONE ''Asia/Shanghai''',
                       r.table_name, r.column_name, r.column_name);
    END LOOP;
END
$$;

-- ---------- 2. 租户功能模块表（白标裁剪） ----------
CREATE TABLE IF NOT EXISTS tenant_module (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT      NOT NULL,
    module_code VARCHAR(64) NOT NULL,  -- 模块编码：storage/evcs/vpp/bigscreen/admin
    module_name VARCHAR(64) NOT NULL,  -- 模块名称
    enabled     SMALLINT    NOT NULL DEFAULT 1,  -- 1启用 0停用
    sort        INT         NOT NULL DEFAULT 0,  -- 菜单排序
    create_time TIMESTAMP   NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, module_code)
);

COMMENT ON TABLE tenant_module IS '租户功能模块（白标裁剪）';

-- 预置默认数据：租户1（admin默认租户）开通所有模块
INSERT INTO tenant_module (tenant_id, module_code, module_name, enabled, sort) VALUES
(1, 'dashboard',   '首页概览',     1, 1),
(1, 'storage',     '储能管理',     1, 2),
(1, 'energy',      '能耗分析',     1, 3),
(1, 'revenue',     '收益报表',     1, 4),
(1, 'alert',       '告警中心',     1, 5),
(1, 'evcs',        '光储充运营',   1, 6),
(1, 'vpp',         '虚拟电厂',     1, 7),
(1, 'admin',       '后台管理',     1, 8),
(1, 'bigscreen',   '数据大屏',     1, 9)
ON CONFLICT DO NOTHING;
