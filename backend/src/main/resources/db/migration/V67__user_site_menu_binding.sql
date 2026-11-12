-- V67: 补 /org/user-sites 角色绑定（R59 菜单绑定一致性走查）
--
-- 背景：V50 建「用户站点绑定」C 节点时未绑任何角色（对比 V44 同组
-- /org/users、/org/roles 均绑 SUPER_ADMIN）。影响面：租户侧「无角色绑定
-- 继承模块全量」的用户不受影响；但角色被显式分配过菜单的角色
--（hasAssignment=true 按 assigned 交集裁剪）会丢失该入口——
-- 平台管理员经角色管理页分配菜单时，未绑定节点根本不出现在候选树
-- （MenuManage 树数据源是 sys_menu 全量？否——分配树同样走可见集），
-- 形成不可自助修复的死角。本迁移补齐与 V44 同口径的超管绑定，
-- 并同步给「订阅 asset 模块的租户 admin 角色」补绑（站点绑定属资产
-- 自助域，租户管理员是该域的操作者；显式分配场景不再丢入口）。
--
-- 影响范围：INSERT sys_role_menu（SUPER_ADMIN + 订阅 asset 的租户 admin 角色）。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id =
--         (SELECT id FROM sys_menu WHERE path='/org/user-sites');

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id
FROM sys_menu m
JOIN sys_role r ON (
    -- 平台超管全量锚点（与 V44 同口径）
    (r.id = 1)
    OR
    -- 订阅 asset 模块（站点绑定所在域）且未过期的租户 admin 角色
    (r.code = 'admin' AND r.scope = 'TENANT' AND r.deleted = 0
     AND EXISTS (SELECT 1 FROM tenant_module tm
                 WHERE tm.tenant_id = r.tenant_id
                   AND tm.module_code = 'asset'
                   AND tm.enabled = 1))
)
WHERE m.path = '/org/user-sites' AND m.type = 'C'
ON CONFLICT DO NOTHING;
