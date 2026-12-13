-- V64: 大屏设计器划归租户侧（所见即所得——用户报告：平台管理员不该有大屏设计器）
--
-- 语义重排（口径与 R56 三分法对齐）：
--   大屏配置（dashboard_config）本就是租户私有数据（服务层按租户过滤），
--   设计器编辑的是「当前租户」的大屏——它是 bigscreen 订阅租户的管理页，
--   不是平台管理面。平台超管不再在侧栏持有设计器入口（支持场景走深链，
--   canAccess 超管旁路 + 模块门 bigscreen 均保留）。
--
-- 变更：
--   1) 菜单 72「大屏设计器」：路径 /admin/dashboard-designer → /bigscreen/designer，
--      目录 系统管理(5) → 首页(1)——首页组属 COMMON 区（前端 COMMON_GROUPS），
--      多场景租户任何场景下都可见，不再随场景增删；
--   2) sys_role_menu：解绑 SUPER_ADMIN(role 1)，绑到「订阅 bigscreen 且未过期」
--      的租户 admin 角色（现状订阅者=租户 1）；未来客户开通 bigscreen 后，
--      其 admin 角色无角色菜单分配（继承模块全量）即自动可见，无需再迁移。
--
-- 影响范围：UPDATE sys_menu 1 行 + DELETE/INSERT sys_role_menu；不改业务表、不改代码表。
-- 回滚：
--   DELETE FROM sys_role_menu WHERE menu_id=72 AND role_id IN
--     (SELECT id FROM sys_role WHERE code='admin' AND scope='TENANT');
--   INSERT INTO sys_role_menu (role_id, menu_id) VALUES (1, 72);
--   UPDATE sys_menu SET path='/admin/dashboard-designer', parent_id=5, sort=12 WHERE id=72;

UPDATE sys_menu SET path = '/bigscreen/designer', parent_id = 1, sort = 2 WHERE id = 72;

DELETE FROM sys_role_menu WHERE role_id = 1 AND menu_id = 72;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, 72
FROM sys_role r
WHERE r.code = 'admin' AND r.scope = 'TENANT' AND r.deleted = 0
  AND EXISTS (SELECT 1 FROM tenant_module tm
              WHERE tm.tenant_id = r.tenant_id
                AND tm.module_code = 'bigscreen'
                AND tm.enabled = 1
                AND (tm.expires_at IS NULL OR tm.expires_at > now()))
ON CONFLICT DO NOTHING;
