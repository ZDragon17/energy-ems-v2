-- V42: 电价方案下放客户自助（资产自助划界的收尾，用户拍板"你自己决定"）
-- 电价方案绑定站点、是客户自己的计费配置（服务层 assertSiteVisible 5 处守卫齐备，
-- 配错只影响自身结算）——从平台管理面下放 asset 积木，菜单挪工商储组。
-- 用户/角色管理保留平台面：sys_role 全局表无租户隔离，客户自助存在自我授权成
-- SUPER_ADMIN 的越权面，真做多租户自助需先做角色租户隔离（ROADMAP backlog）。
--
-- 影响范围：UPDATE sys_menu 1 行。
-- 回滚：UPDATE sys_menu SET path='/system/tariff-schemes', parent_id=5 WHERE path='/asset/tariff';

UPDATE sys_menu SET path = '/asset/tariff', parent_id = 2, sort = 94
WHERE path = '/system/tariff-schemes';
