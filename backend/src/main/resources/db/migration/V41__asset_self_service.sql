-- V41: 资产自助划界（双角色后台分离的归属修正）
-- 站点/设备是客户租户自有资产（用户定界：平台仅代管演示）——自助维护从平台管理面
-- 拆出为 FREE 积木 asset；告警规则是客户告警配置，随告警中心归 alert。
-- 菜单 URL 同步改路径（/admin/* → /asset/*，/system/alert-rules → /alert/rules）并挪入工商储组；
-- 系统管理组剩余（用户/角色/物模型/电价/白标/操作日志/授权/大屏设计器）保持平台管理面。
--
-- 影响范围：UPDATE sys_menu 4 行；INSERT tenant_module 1 行（租户 1 开通 asset）。
-- 回滚：UPDATE sys_menu SET path='/admin/sites',     parent_id=5 WHERE id=51;
--       UPDATE sys_menu SET path='/admin/devices',   parent_id=5 WHERE id=52;
--       UPDATE sys_menu SET path='/wizard/device',   parent_id=5 WHERE id=54;
--       UPDATE sys_menu SET path='/system/alert-rules', parent_id=5 WHERE id=58;
--       DELETE FROM tenant_module WHERE tenant_id=1 AND module_code='asset';

UPDATE sys_menu SET path = '/asset/sites', parent_id = 2, sort = 90 WHERE id = 51;
UPDATE sys_menu SET path = '/asset/devices', parent_id = 2, sort = 91 WHERE id = 52;
UPDATE sys_menu SET path = '/asset/wizard', parent_id = 2, sort = 92 WHERE id = 54;
UPDATE sys_menu SET path = '/alert/rules', parent_id = 2, sort = 93 WHERE id = 58;

INSERT INTO tenant_module (tenant_id, module_code, module_name, enabled, sort) VALUES
    (1, 'asset', '资产自助', 1, 3)
ON CONFLICT (tenant_id, module_code) DO NOTHING;
