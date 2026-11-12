-- V66: 产品目录上游维度管理面菜单（R58）
--
-- 背景：V65 建立设备类型/厂商品牌两字典 + /api/devices/catalog/** 接口；
-- 前端管理页 /admin/device-types、/admin/manufacturers 已注册路由，
-- 但 sys_menu 无对应 C 节点 → 菜单树不含 → 路由守卫按 menuPaths 判
-- 「该页面未开通或已过期」（实机复现）。本迁移补两个 C 节点并绑超管角色
--（共享目录维护面，与 V51 平台运营菜单同口径）。
--
-- 影响范围：INSERT sys_menu 2 行 + sys_role_menu 2 行（role 1=SUPER_ADMIN）。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id IN
--         ((SELECT id FROM sys_menu WHERE path='/admin/device-types'),
--          (SELECT id FROM sys_menu WHERE path='/admin/manufacturers'));
--      DELETE FROM sys_menu WHERE path IN ('/admin/device-types', '/admin/manufacturers');

INSERT INTO sys_menu (name, type, parent_id, path, component, perm, icon, sort) VALUES
  ('设备类型', 'C', 5, '/admin/device-types', NULL, NULL, NULL, 13),
  ('厂商品牌', 'C', 5, '/admin/manufacturers', NULL, NULL, NULL, 14);

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, m.id FROM sys_menu m
WHERE m.path IN ('/admin/device-types', '/admin/manufacturers') AND m.type = 'C'
ON CONFLICT DO NOTHING;
