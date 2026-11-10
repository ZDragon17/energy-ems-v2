-- V51: 平台侧运营管理回归（平台自己的 用户/角色/菜单 管理）
-- 背景：V50 将租户侧的 用户/角色/站点绑定 收敛到 org 域自服务（平台菜单只留纯平台职能）。
-- 但平台运营方同样需要管理平台侧的 用户/角色/菜单，故在 系统管理 下恢复三个运营入口；
-- 用户站点绑定保持租户专属（平台不绑用户站点），不在此列。
-- 注意：本迁移由脚本手动应用（运行时 flyway.target=47 不会自动执行 >47 的迁移）。

INSERT INTO sys_menu (name, type, parent_id, path, component, perm, icon, sort) VALUES
  ('用户管理', 'C', 5, '/admin/users', NULL, NULL, NULL, 2),
  ('角色管理', 'C', 5, '/admin/roles', NULL, NULL, NULL, 4),
  ('菜单管理', 'C', 5, '/admin/menus', NULL, NULL, NULL, 5);

-- V50 删除 C 菜单 55/56 后遗留的孤儿按钮（156 用户管理F、157 角色管理F）挂回新菜单
UPDATE sys_menu SET parent_id = (SELECT id FROM sys_menu WHERE path = '/admin/users') WHERE id = 156 AND parent_id = 55;
UPDATE sys_menu SET parent_id = (SELECT id FROM sys_menu WHERE path = '/admin/roles') WHERE id = 157 AND parent_id = 56;
