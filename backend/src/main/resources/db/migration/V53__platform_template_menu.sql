-- V53: 平台侧模板库入口（系统管理下：告警规则模板 / 电价方案模板）
-- 背景：平台维护权威 告警规则模板 / 电价方案模板（复用业务表 is_template=1 平台行），
-- 客户在各自页面参考并一键引用；平台侧需要入口来 新建/编辑/删除 模板。
-- 路径已登记 ModuleCatalog.admin.menuPaths（/admin/alert-templates、/admin/tariff-templates）。
-- 注意：本迁移由脚本手动应用（运行时 flyway.target=47 不会自动执行 >47 的迁移）。

INSERT INTO sys_menu (name, type, parent_id, path, component, perm, icon, sort) VALUES
  ('告警规则模板', 'C', 5, '/admin/alert-templates', NULL, NULL, NULL, 6),
  ('电价方案模板', 'C', 5, '/admin/tariff-templates', NULL, NULL, NULL, 7);
