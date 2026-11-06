-- ============================================================================
-- V50: 用户/角色/站点绑定收敛到租户自服务
-- 背景：平台菜单只留纯平台职能。用户管理(/admin/users)、角色管理(/system/roles)、
--       用户站点绑定(/system/user-sites) 三入口从平台侧摘除；
--       租户侧组织管理(org-group)已含用户/角色入口，补充「用户站点绑定」。
-- 说明：org 域 API(/api/org/**)与绑定接口(/api/users/*/sites)已按会话租户分流，
--       服务层校验本租户用户/站点，平台超管全视角不受影响（URL 直达仍可用）。
-- ============================================================================

-- 1) 摘除平台侧三入口（先清角色-菜单关联，再删菜单行）
DELETE FROM sys_role_menu
 WHERE menu_id IN (SELECT id FROM sys_menu WHERE path IN ('/admin/users', '/system/roles', '/system/user-sites'));

DELETE FROM sys_menu
 WHERE path IN ('/admin/users', '/system/roles', '/system/user-sites');

-- 2) 租户自服务补充「用户站点绑定」（挂 org-group 目录下，随 asset 模块下放）
INSERT INTO sys_menu (parent_id, name, type, path, component, perm, icon, sort)
SELECT id, '用户站点绑定', 'C', '/org/user-sites', NULL, NULL, 'Connection', 3
  FROM sys_menu
 WHERE path = '/org-group';
