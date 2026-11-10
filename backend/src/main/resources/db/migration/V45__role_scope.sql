-- V45: 角色平台/租户作用域标志（用户/角色各自管理的真正锚点）
-- 单租户部署（v1 演示）里所有数据 tenant_id=1，tenant_id 过滤无区分度——
-- SUPER_ADMIN（tenant 1）会混进客户角色列表。scope 才是语义：
-- PLATFORM=平台全局角色（SUPER_ADMIN 等，仅平台侧可见/维护/可绑定）；
-- TENANT=租户私有角色（客户管理员自助创建与管理）。
--
-- 影响范围：ALTER sys_role 加列 + UPDATE 1 行 + 序列校准 3 张表。
-- 回滚：ALTER TABLE sys_role DROP COLUMN IF EXISTS scope;

ALTER TABLE sys_role ADD COLUMN IF NOT EXISTS scope VARCHAR(16) NOT NULL DEFAULT 'TENANT';
UPDATE sys_role SET scope = 'PLATFORM' WHERE code = 'SUPER_ADMIN';
COMMENT ON COLUMN sys_role.scope IS 'PLATFORM=平台全局角色（仅平台侧）；TENANT=租户私有角色（客户管理员自助）';

-- 序列校准：V2/V4/V20 等种子手工指定 id，未推进 BIGSERIAL 序列——首次自动分配
-- 即撞主键（OrgAccessIT 首个建角色请求 500 复现）。对存量部署同样是必要修复。
SELECT setval('sys_role_id_seq', GREATEST((SELECT MAX(id) FROM sys_role), 1));
SELECT setval('sys_user_id_seq', GREATEST((SELECT MAX(id) FROM sys_user), 1));
SELECT setval('sys_menu_id_seq',  GREATEST((SELECT MAX(id) FROM sys_menu), 1));
