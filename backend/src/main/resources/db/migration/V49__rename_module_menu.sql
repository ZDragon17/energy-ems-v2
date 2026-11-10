-- V49: 菜单文案随「积木 → 功能模块」更名
-- 背景：积木授权页改名「模块授权」，侧栏菜单名来自 sys_menu 种子（旧文案），需同步。
-- 仅命中 path=/admin/licenses 且 name=积木授权 的行（白标设置菜单已由 V48 删除）。
UPDATE sys_menu SET name = '模块授权' WHERE path = '/admin/licenses' AND name = '积木授权';

-- 回滚：UPDATE sys_menu SET name = '积木授权' WHERE path = '/admin/licenses' AND name = '模块授权';
