-- V20: sys_menu 菜单树种子 + SUPER_ADMIN 全量绑定
-- 背景：分配菜单功能上线时 sys_menu 无任何数据（树恒空，功能不可用）。
-- 菜单与前端路由/权限注解强耦合，属代码级配置，随迁移下发而非运行时 CRUD；
-- 普通角色的差异分配由管理员在「角色管理 → 分配菜单」完成。
-- 幂等：固定 ID 段 1~99 + ON CONFLICT DO NOTHING；末尾 setval 把序列推到 1000，
--      后续手工/程序插入不会与种子 ID 冲突。

-- ============ M 目录（与前端 BasicLayout 菜单 IA 同构） ============
INSERT INTO sys_menu (id, parent_id, name, type, path, sort) VALUES
    (1, 0, '首页',     'M', '/dashboard', 1),
    (2, 0, '工商储',   'M', '/storage-group', 2),
    (3, 0, '光储充',   'M', '/evcs', 3),
    (4, 0, '虚拟电厂', 'M', '/vpp', 4),
    (5, 0, '系统管理', 'M', '/system', 5)
ON CONFLICT (id) DO NOTHING;

-- ============ C 菜单页（path 对齐前端路由） ============
INSERT INTO sys_menu (id, parent_id, name, type, path, sort) VALUES
    -- 首页
    (11, 1, '首页概览', 'C', '/dashboard', 1),
    -- 工商储
    (21, 2, '储能策略', 'C', '/strategy/energy-storage', 1),
    (22, 2, '能耗分析', 'C', '/energy/analysis', 2),
    (23, 2, '收益报表', 'C', '/revenue/report', 3),
    (24, 2, '告警中心', 'C', '/alert/center', 4),
    -- 光储充
    (31, 3, '光储充概览', 'C', '/evcs/dashboard', 1),
    (32, 3, '充电桩监控', 'C', '/evcs/chargers', 2),
    (33, 3, '储能管理',   'C', '/evcs/storage', 3),
    (34, 3, '光储充营收', 'C', '/evcs/revenue', 4),
    -- 虚拟电厂
    (41, 4, '签约管理', 'C', '/vpp/signing', 1),
    (42, 4, '调度记录', 'C', '/vpp/dispatch', 2),
    (43, 4, '收益结算', 'C', '/vpp/settlement', 3),
    -- 系统管理
    (51, 5, '站点管理',     'C', '/admin/sites', 1),
    (52, 5, '设备列表',     'C', '/admin/devices', 2),
    (53, 5, '产品物模型',   'C', '/admin/products', 3),
    (54, 5, '设备接入向导', 'C', '/wizard/device', 4),
    (55, 5, '用户管理',     'C', '/admin/users', 5),
    (56, 5, '角色管理',     'C', '/system/roles', 6),
    (57, 5, '用户站点绑定', 'C', '/system/user-sites', 7),
    (58, 5, '告警规则',     'C', '/system/alert-rules', 8),
    (59, 5, '电价方案',     'C', '/system/tariff-schemes', 9),
    (60, 5, '白标设置',     'C', '/system/white-label', 10),
    (61, 5, '操作日志',     'C', '/admin/operation-logs', 11)
ON CONFLICT (id) DO NOTHING;

-- ============ F 按钮权限点（高危/关键操作；供后续 @SaCheckPermission 接入） ============
INSERT INTO sys_menu (id, parent_id, name, type, perm, sort) VALUES
    (121, 21, '策略下发',         'F', 'strategy:dispatch', 1),
    (122, 23, '账单导出',         'F', 'billing:export', 1),
    (123, 23, '日收益重算',       'F', 'billing:recalc', 2),
    (124, 24, '告警确认',         'F', 'alert:ack', 1),
    (125, 24, '告警恢复',         'F', 'alert:recover', 2),
    (131, 32, '充电定价维护',     'F', 'evcs:pricing', 1),
    (141, 41, '签约维护',         'F', 'vpp:signing:write', 1),
    (142, 42, '调度创建',         'F', 'vpp:dispatch:create', 1),
    (143, 43, '结算生成',         'F', 'vpp:settle', 1),
    (151, 51, '站点维护',         'F', 'site:write', 1),
    (152, 51, '站点删除',         'F', 'site:delete', 2),
    (153, 52, '设备维护',         'F', 'device:write', 1),
    (154, 52, '设备删除',         'F', 'device:delete', 2),
    (155, 53, '物模型发布',       'F', 'thing-model:publish', 1),
    (156, 55, '用户管理',         'F', 'user:manage', 1),
    (157, 56, '角色管理',         'F', 'role:manage', 1),
    (158, 58, '告警规则维护',     'F', 'alert-rule:write', 1),
    (159, 59, '电价方案维护',     'F', 'tariff:write', 1)
ON CONFLICT (id) DO NOTHING;

-- ============ SUPER_ADMIN（role_id=1）全量绑定 ============
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, m.id FROM sys_menu m
ON CONFLICT DO NOTHING;

-- 序列推到 1000：手工/程序新插菜单从 1001 起，不与种子段冲突
SELECT setval(pg_get_serial_sequence('sys_menu', 'id'), 1000, false);
