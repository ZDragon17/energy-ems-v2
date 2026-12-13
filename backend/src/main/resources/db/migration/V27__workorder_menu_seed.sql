-- V27: 运维工单菜单种子（挂在「工商储」组下，紧邻告警中心）
-- 幂等：固定 ID 段（70）+ ON CONFLICT DO NOTHING；末尾补 SUPER_ADMIN（role_id=1）绑定。
-- 影响范围：新增 1 行 sys_menu + 1 行 sys_role_menu，不改既有行。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id = 70;
--      DELETE FROM sys_menu WHERE id = 70;

INSERT INTO sys_menu (id, parent_id, name, type, path, sort) VALUES
    (70, 2, '运维工单', 'C', '/workorders', 5)
ON CONFLICT (id) DO NOTHING;

-- SUPER_ADMIN 全量补绑（V20 语义延续：仅超管自动跟随种子；普通角色由管理员分配）
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, m.id FROM sys_menu m WHERE m.id = 70
ON CONFLICT DO NOTHING;
