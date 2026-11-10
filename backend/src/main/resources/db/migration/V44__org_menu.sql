-- V44: 组织管理菜单（客户侧用户/角色自助入口）
-- 双角色各自管理：租户管理员经「组织管理」组管理本租户用户与私有角色（/org/users、/org/roles，
-- API /api/org/** 服务层按会话租户分流+越权防线）；平台侧全视角仍走 /admin/users、/system/roles。
-- /org 前缀非平台管理面，客户用户按「无角色绑定继承业务侧全量」逻辑自动可见。
--
-- 影响范围：INSERT sys_menu 3 行 + sys_role_menu 3 行（SUPER_ADMIN 全量绑定）。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id IN (82, 83, 84);
--      DELETE FROM sys_menu WHERE id IN (82, 83, 84);

INSERT INTO sys_menu (id, parent_id, name, type, path, sort) VALUES
    (82, 0, '组织管理', 'M', '/org-group', 60)
ON CONFLICT (id) DO NOTHING;

INSERT INTO sys_menu (id, parent_id, name, type, path, sort) VALUES
    (83, 82, '用户管理', 'C', '/org/users', 1),
    (84, 82, '角色管理', 'C', '/org/roles', 2)
ON CONFLICT (id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, m.id FROM sys_menu m WHERE m.id IN (82, 83, 84)
ON CONFLICT DO NOTHING;
