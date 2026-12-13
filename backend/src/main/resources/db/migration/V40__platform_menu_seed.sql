-- V40: 平台运营概览菜单（首页组最前）
-- 影响范围：新增 1 行 sys_menu + 1 行 sys_role_menu。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id = 78;
--      DELETE FROM sys_menu WHERE id = 78;

INSERT INTO sys_menu (id, parent_id, name, type, path, sort) VALUES
    (78, 1, '平台概览', 'C', '/platform', 0)
ON CONFLICT (id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, m.id FROM sys_menu m WHERE m.id = 78
ON CONFLICT DO NOTHING;
