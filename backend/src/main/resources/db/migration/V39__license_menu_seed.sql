-- V39: 积木授权菜单种子（系统管理组）
-- 幂等：固定 ID + ON CONFLICT DO NOTHING；SUPER_ADMIN 全量绑定。
-- 影响范围：新增 1 行 sys_menu + 1 行 sys_role_menu。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id = 77;
--      DELETE FROM sys_menu WHERE id = 77;

INSERT INTO sys_menu (id, parent_id, name, type, path, sort) VALUES
    (77, 5, '积木授权', 'C', '/admin/licenses', 6)
ON CONFLICT (id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, m.id FROM sys_menu m WHERE m.id = 77
ON CONFLICT DO NOTHING;
