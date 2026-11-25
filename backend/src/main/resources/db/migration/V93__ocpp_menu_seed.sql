-- V93: OCPP 充电桩管理页菜单（前端路由 admin/ocpp 已注册，sys_menu 缺 C 节点）
-- 背景：路由守卫 canAccess() 在 menuPathsReady 后要求 routePath ∈ menuPaths；
--       sys_menu 无 /admin/ocpp → 登录后菜单树与 menuPaths 均不含该路径 → 页面被裁掉。
-- 对标：V20 系统管理（parent_id=5）、V66 同类补菜单（不写死 id + 绑 SUPER_ADMIN）。
--
-- 影响范围：INSERT sys_menu 1 行 + sys_role_menu 1 行（role 1=SUPER_ADMIN）。
-- 幂等：sys_menu.path 无唯一索引，采用 WHERE NOT EXISTS 守卫；重复执行不产生重复节点。
--
-- 回滚：
-- DELETE FROM sys_role_menu WHERE menu_id IN (SELECT id FROM sys_menu WHERE path='/admin/ocpp');
-- DELETE FROM sys_menu WHERE path='/admin/ocpp' AND type='C';

INSERT INTO sys_menu (name, type, parent_id, path, component, perm, icon, sort)
SELECT '充电桩(OCPP)', 'C', 5, '/admin/ocpp', NULL, NULL, 'ChargingStation', 15
WHERE NOT EXISTS (
  SELECT 1 FROM sys_menu WHERE path = '/admin/ocpp' AND type = 'C'
);

-- SUPER_ADMIN（role_id=1）绑定，与 V20/V66 同口径；租户 admin 由「角色管理→分配菜单」自行分配。
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, m.id FROM sys_menu m
WHERE m.path = '/admin/ocpp' AND m.type = 'C'
ON CONFLICT DO NOTHING;
