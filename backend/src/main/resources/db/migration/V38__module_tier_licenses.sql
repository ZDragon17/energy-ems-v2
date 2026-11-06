-- V38: 积木分层（free/premium）+ 付费授权有效期
-- 背景：商业模型确立——基础功能免费，高阶功能付费，每个功能是一块积木（ModuleCatalog 注册表）。
--      premium 积木需授权且在有效期内；过期自动降级（登录 modules / 菜单树 / API 拦截三层消失）。
-- 影响范围：tenant_module 加 1 列 + 租户 1 补 6 个新积木种子，不改既有行语义
--          （既有行 expires_at=NULL=永久开通，免费/已购均不受影响）。
-- 回滚：UPDATE tenant_module SET expires_at = NULL;
--      ALTER TABLE tenant_module DROP COLUMN IF EXISTS expires_at;
--      DELETE FROM tenant_module WHERE module_code IN
--        ('reports','carbon','demand','oneline','workorder','compute');

ALTER TABLE tenant_module ADD COLUMN IF NOT EXISTS expires_at TIMESTAMP NULL;
COMMENT ON COLUMN tenant_module.expires_at IS '付费积木授权有效期（NULL=免费/永久）；过期视为未开通';

-- 租户 1（演示）补齐后期新增积木，全部永久开通（演示环境全功能可用）
INSERT INTO tenant_module (tenant_id, module_code, module_name, enabled, sort) VALUES
    (1, 'compute',   '虚拟电表',   1, 12),
    (1, 'reports',   '报表中心',   1, 13),
    (1, 'carbon',    '能碳报表',   1, 14),
    (1, 'demand',    '需量分析',   1, 15),
    (1, 'oneline',   '一次图',     1, 16),
    (1, 'workorder', '运维工单',   1, 17)
ON CONFLICT (tenant_id, module_code) DO NOTHING;
