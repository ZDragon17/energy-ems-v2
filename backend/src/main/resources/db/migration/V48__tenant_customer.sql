-- V48: 租户主表 + 客户管理菜单（积木→功能模块第二阶段：客户开通全流程）
-- 背景：历史版本无租户主表——租户仅由 sys_user.tenant_id / tenant_module.tenant_id 隐式派生，
--       无开通入口、无租户级信息（平台概览的租户名是从 sys_user 聚合的）。
--       本迁移补齐 sys_tenant 主表并迁移既有租户；系统管理组新增「客户管理」，
--       移除「白标设置」（白标迁入客户开通子功能，平台自身品牌保留为默认）。
-- 影响范围：新建 1 张表 + 迁移既有租户 + 菜单 1 增 1 删，不改既有行语义。
-- 回滚：DELETE FROM sys_menu WHERE id = 62;
--       DELETE FROM sys_role_menu WHERE menu_id = 62;
--       INSERT INTO sys_menu (id, parent_id, name, type, path, sort) VALUES (60, 5, '白标设置', 'C', '/system/white-label', 10);
--       DROP TABLE IF EXISTS sys_tenant;

-- ---------- 租户主表 ----------
CREATE TABLE IF NOT EXISTS sys_tenant (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(128) NOT NULL,
    contact     VARCHAR(64),
    phone       VARCHAR(32),
    status      SMALLINT     NOT NULL DEFAULT 1,
    deleted     SMALLINT     NOT NULL DEFAULT 0,
    create_time TIMESTAMP    NOT NULL DEFAULT now(),
    update_time TIMESTAMP    NOT NULL DEFAULT now()
);
COMMENT ON TABLE sys_tenant IS '租户主表（客户实体）：客户开通/客户管理的锚点，id 与各业务表 tenant_id 同口径';
COMMENT ON COLUMN sys_tenant.name IS '客户名称';

-- 迁移既有租户（从 sys_user 聚合命名；租户 1 = 平台自身/演示客户）
INSERT INTO sys_tenant (id, name)
SELECT tenant_id, MIN(COALESCE(NULLIF(nickname, ''), username))
FROM sys_user WHERE deleted = 0 GROUP BY tenant_id
ON CONFLICT (id) DO NOTHING;

-- 校准序列（种子手工指定 id，须推进 BIGSERIAL 序列；第三参 true=下一个 nextval 取 MAX+1，
--   false 会让下一个 nextval 返回 MAX 本身，撞主键）
SELECT setval(pg_get_serial_sequence('sys_tenant', 'id'), GREATEST((SELECT MAX(id) FROM sys_tenant), 1), true);

-- ---------- 菜单：系统管理组新增「客户管理」，移除「白标设置」 ----------
INSERT INTO sys_menu (id, parent_id, name, type, path, sort) VALUES
    (62, 5, '客户管理', 'C', '/platform/tenants', 1)
ON CONFLICT (id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, 62 FROM sys_menu WHERE id = 62
ON CONFLICT DO NOTHING;

-- 白标配置入口移入客户开通子功能（平台自身品牌保留为默认，无需独立菜单）
DELETE FROM sys_role_menu WHERE menu_id = 60;
DELETE FROM sys_menu WHERE id = 60;
