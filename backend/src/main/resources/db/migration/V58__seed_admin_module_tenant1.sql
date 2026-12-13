-- V58: 租户 1 补种 admin 模块（修复超管平台面菜单被模块天花板误滤）
--
-- 背景：ModuleCatalog 对 admin 模块的声明是「FREE，随租户种子预置」，但 V3/V38/V41
-- 从未给租户 1 插入该行 → visibleMenuPaths 的模块天花板把 /system/*、/admin/*、/platform
-- 整块滤掉（moduleOf 前缀 /system → admin），超管 /system/users/me/menus 扁平路径丢失
-- 系统管理与平台概览入口（ClientMenuScopeIT 首次抓出）。API 侧超管有拦截器豁免所以
-- 直调 200，但前端路由守卫按 menuPaths 放行 → 页面不可达。
--
-- 影响范围：仅租户 1（平台自有租户）新增一行 enabled=1 的 admin 模块；
-- 平台概览「已开通 X/N」计数 +1，属如实反映（平台面本就开通）。
-- 回滚：DELETE FROM tenant_module WHERE tenant_id=1 AND module_code='admin';

INSERT INTO tenant_module (tenant_id, module_code, module_name, enabled, sort)
VALUES (1, 'admin', '平台管理', 1, 18)
ON CONFLICT (tenant_id, module_code) DO NOTHING;
