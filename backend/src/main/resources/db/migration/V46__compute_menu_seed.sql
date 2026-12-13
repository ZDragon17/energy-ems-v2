-- V46: 虚拟电表管理菜单（compute 积木，PREMIUM）
-- 虚拟点位（虚拟电表）管理页入口：站点选择 + 点位 CRUD + 曲线预览。
-- 归属「工商储」组（parent_id=2，与 运维工单/报表中心/能碳报表 同组）。
-- 影响范围：INSERT sys_menu 1 行（C 节点）+ sys_role_menu 1 行（SUPER_ADMIN 绑定）。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id = 85;
--      DELETE FROM sys_menu WHERE id = 85;

INSERT INTO sys_menu (id, parent_id, name, type, path, sort) VALUES
    (85, 2, '虚拟电表', 'C', '/compute/points', 11)
ON CONFLICT (id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, m.id FROM sys_menu m WHERE m.id = 85
ON CONFLICT DO NOTHING;
