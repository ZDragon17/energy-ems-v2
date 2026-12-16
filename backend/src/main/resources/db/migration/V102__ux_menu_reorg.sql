-- UX 重构（docs/reviews/UX-OVERHAUL.md）：菜单按「用户要完成的任务」重组，
-- 取代按产品线分组（旧「工商储」目录一锅端 16 个页面，站点/告警/收益/报表混在一起）。
-- 纯数据迁移：不改表结构；页面路径（C 节点 path）全部不变，只调整目录归属、顺序与命名。
-- 新分组：站点与设备 / 运行监控 / 收益与账单 / 分析与报表 / 策略与工具 / 客户与授权

-- 1) 新增任务分组（icon = Element Plus 图标组件名，侧栏优先取用）
INSERT INTO sys_menu (id, parent_id, name, type, path, icon, sort) VALUES
    (200, 0, '站点与设备', 'M', '/asset',    'OfficeBuilding', 2),
    (201, 0, '运行监控',   'M', '/monitor',  'Bell',           3),
    (202, 0, '收益与账单', 'M', '/finance',  'Wallet',         4),
    (203, 0, '分析与报表', 'M', '/analysis', 'TrendCharts',    5),
    (204, 0, '策略与工具', 'M', '/strategy', 'Operation',      6),
    (205, 0, '客户与授权', 'M', '/customers', 'School',        9)
ON CONFLICT (id) DO NOTHING;

-- 2) 新增页面：账单与月结（原「收益报表」第 4 个页签，月结/回款流程单独成页）
INSERT INTO sys_menu (id, parent_id, name, type, path, sort)
VALUES (210, 202, '账单与月结', 'C', '/billing/monthly', 2)
ON CONFLICT (id) DO NOTHING;

-- 3) 既有页面归位（组内顺序即用户处理顺序）
UPDATE sys_menu SET parent_id = 1,   sort = 1 WHERE id = 78;  -- 平台概览
UPDATE sys_menu SET parent_id = 1,   sort = 2 WHERE id = 11;  -- 首页概览
UPDATE sys_menu SET parent_id = 200, sort = 1 WHERE id = 51;  -- 站点管理
UPDATE sys_menu SET parent_id = 200, name = '设备管理', sort = 2 WHERE id = 52;
UPDATE sys_menu SET parent_id = 200, sort = 3 WHERE id = 54;  -- 设备接入向导
UPDATE sys_menu SET parent_id = 200, sort = 4 WHERE id = 53;  -- 产品物模型
UPDATE sys_menu SET parent_id = 200, sort = 5 WHERE id = 166; -- 设备类型
UPDATE sys_menu SET parent_id = 200, sort = 6 WHERE id = 167; -- 厂商品牌
UPDATE sys_menu SET parent_id = 201, sort = 1 WHERE id = 24;  -- 告警中心
UPDATE sys_menu SET parent_id = 201, sort = 2 WHERE id = 70;  -- 运维工单
UPDATE sys_menu SET parent_id = 201, sort = 3 WHERE id = 58;  -- 告警规则
UPDATE sys_menu SET parent_id = 201, sort = 4 WHERE id = 76;  -- 一次图运行
UPDATE sys_menu SET parent_id = 202, sort = 1 WHERE id = 23;  -- 收益报表
UPDATE sys_menu SET parent_id = 202, sort = 3 WHERE id = 59;  -- 电价方案
UPDATE sys_menu SET parent_id = 203, sort = 1 WHERE id = 22;  -- 能耗分析
UPDATE sys_menu SET parent_id = 203, sort = 2 WHERE id = 74;  -- 需量分析
UPDATE sys_menu SET parent_id = 203, sort = 3 WHERE id = 73;  -- 能碳报表
UPDATE sys_menu SET parent_id = 203, sort = 4 WHERE id = 71;  -- 报表中心
UPDATE sys_menu SET parent_id = 204, sort = 1 WHERE id = 21;  -- 储能策略
UPDATE sys_menu SET parent_id = 204, sort = 2 WHERE id = 85;  -- 虚拟电表
UPDATE sys_menu SET parent_id = 204, sort = 3 WHERE id = 75;  -- 一次图设计器
UPDATE sys_menu SET parent_id = 204, sort = 4 WHERE id = 72;  -- 大屏设计器
UPDATE sys_menu SET parent_id = 205, sort = 1 WHERE id = 62;  -- 客户管理
UPDATE sys_menu SET parent_id = 205, sort = 2 WHERE id = 77;  -- 模块授权
UPDATE sys_menu SET name = '充电桩管理' WHERE id = 168;

-- 4) 一级目录顺序：首页 → 业务任务组 → 产品线 → 客户/组织/系统管理
UPDATE sys_menu SET sort = 1  WHERE id = 1;
UPDATE sys_menu SET sort = 7  WHERE id = 3;
UPDATE sys_menu SET sort = 8  WHERE id = 4;
UPDATE sys_menu SET sort = 10 WHERE id = 82;
UPDATE sys_menu SET sort = 11 WHERE id = 5;

-- 5) 角色绑定：新目录随其下页面的既有绑定补齐；新页面「账单与月结」继承「收益报表」的分配
INSERT INTO sys_role_menu (id, role_id, menu_id)
SELECT nextval('sys_role_menu_id_seq'), x.role_id, x.menu_id
FROM (
    SELECT DISTINCT rm.role_id, d.id AS menu_id
    FROM sys_role_menu rm
    JOIN sys_menu c ON c.id = rm.menu_id AND c.type = 'C'
    JOIN sys_menu d ON d.id = c.parent_id AND d.id BETWEEN 200 AND 205
    WHERE NOT EXISTS (SELECT 1 FROM sys_role_menu x WHERE x.role_id = rm.role_id AND x.menu_id = d.id)
) x;

INSERT INTO sys_role_menu (id, role_id, menu_id)
SELECT nextval('sys_role_menu_id_seq'), rm.role_id, 210
FROM sys_role_menu rm
WHERE rm.menu_id = 23
  AND NOT EXISTS (SELECT 1 FROM sys_role_menu x WHERE x.role_id = rm.role_id AND x.menu_id = 210);

-- 6) 旧目录「工商储」在页面全部归位后删除（仍有子节点时不删，留待人工处理）
DELETE FROM sys_role_menu WHERE menu_id = 2;
DELETE FROM sys_menu WHERE id = 2 AND NOT EXISTS (SELECT 1 FROM sys_menu c WHERE c.parent_id = 2);

-- 7) 序列越过高水位，避免后续新建菜单撞 id
SELECT setval('sys_menu_id_seq', GREATEST((SELECT last_value FROM sys_menu_id_seq), 210));
