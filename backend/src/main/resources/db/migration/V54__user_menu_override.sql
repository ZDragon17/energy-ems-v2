-- V54__user_menu_override.sql
-- 用户级菜单覆盖：用户可自定义可见菜单（覆盖其角色菜单并集），与模块授权联动——
-- 空值(NULL)表示继承角色菜单；非空时以用户自定义菜单为准，且仍受租户已开通模块过滤。
ALTER TABLE sys_user ADD COLUMN menu_ids VARCHAR(500) NULL;
COMMENT ON COLUMN sys_user.menu_ids IS '用户级菜单覆盖：逗号分隔菜单ID；NULL/空=继承角色菜单';
