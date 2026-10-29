-- 租户功能模块表：记录每个租户开通了哪些模块
CREATE TABLE IF NOT EXISTS tenant_module (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT      NOT NULL,
    module_code VARCHAR(64) NOT NULL,  -- 模块编码：storage/evcs/vpp/bigscreen/admin
    module_name VARCHAR(64) NOT NULL,  -- 模块名称
    enabled     SMALLINT    NOT NULL DEFAULT 1,  -- 1启用 0停用
    sort        INT         NOT NULL DEFAULT 0,  -- 菜单排序
    create_time TIMESTAMP   NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, module_code)
);

COMMENT ON TABLE tenant_module IS '租户功能模块（白标裁剪）';

-- 预置默认数据：租户1（admin默认租户）开通所有模块
INSERT INTO tenant_module (tenant_id, module_code, module_name, enabled, sort) VALUES
(1, 'dashboard',   '首页概览',     1, 1),
(1, 'storage',     '储能管理',     1, 2),
(1, 'energy',      '能耗分析',     1, 3),
(1, 'revenue',     '收益报表',     1, 4),
(1, 'alert',       '告警中心',     1, 5),
(1, 'evcs',        '光储充运营',   1, 6),
(1, 'vpp',         '虚拟电厂',     1, 7),
(1, 'admin',       '后台管理',     1, 8),
(1, 'bigscreen',   '数据大屏',     1, 9)
ON CONFLICT DO NOTHING;
