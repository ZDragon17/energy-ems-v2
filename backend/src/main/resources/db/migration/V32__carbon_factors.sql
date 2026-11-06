-- V32: 能碳 v1——排放因子表 + 种子（因子基准经用户确认：0.5366 kgCO₂/kWh，2022 全国平均；
--      光伏自发自用视为零碳，碳排只算外购电力）
-- 影响范围：新增 1 表 + 1 行因子种子 + 2 行菜单 + 绑定，不改既有表/数据。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id IN (73, 74);
--      DELETE FROM sys_menu WHERE id IN (73, 74);
--      DROP TABLE IF EXISTS emission_factor;

CREATE TABLE IF NOT EXISTS emission_factor (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT       NOT NULL DEFAULT 1,
    region      VARCHAR(32)  NOT NULL DEFAULT '全国',
    year        INT          NOT NULL,
    media       VARCHAR(16)  NOT NULL DEFAULT 'electricity',
    factor      NUMERIC(10,6) NOT NULL,             -- kgCO₂/kWh
    source      VARCHAR(255),
    enabled     SMALLINT     NOT NULL DEFAULT 1,
    deleted     SMALLINT     NOT NULL DEFAULT 0,
    create_time TIMESTAMP    NOT NULL DEFAULT now(),
    update_time TIMESTAMP    NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, region, year, media)
);

INSERT INTO emission_factor (id, tenant_id, region, year, media, factor, source) VALUES
    (1, 1, '全国', 2022, 'electricity', 0.536600,
     '生态环境部 2024 年公告：2022 年全国电力平均二氧化碳排放因子（kgCO₂/kWh）')
ON CONFLICT (id) DO NOTHING;

-- 序列推到 1000
SELECT setval(pg_get_serial_sequence('emission_factor', 'id'), 100, false);

-- 菜单：能碳报表 / 需量分析（工商储组）
INSERT INTO sys_menu (id, parent_id, name, type, path, sort) VALUES
    (73, 2, '能碳报表', 'C', '/carbon', 7),
    (74, 2, '需量分析', 'C', '/demand', 8)
ON CONFLICT (id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, m.id FROM sys_menu m WHERE m.id IN (73, 74)
ON CONFLICT DO NOTHING;
