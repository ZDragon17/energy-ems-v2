-- V68: 系统默认配置兜底（幂等）——默认电价方案(site_id=0)、需量电价、碳排因子、设备类型字典
--
-- 背景（0→1 走查 R64）：新建站点不会自动挂电价方案，计费靠「站点方案缺失时回退 site_id=0
-- 默认方案」兜底；该默认方案与碳排因子原本只由 V2/V32 在建库时写入一次，库被清理后
-- 没有任何途径恢复，导致新站点无法出日账单。本迁移全部用「缺失才补」写法，
-- 对已有完整数据的库是空操作，对被清理过的库则恢复系统默认。
--
-- 影响范围：缺失时补 1 条默认方案 + 6 条分时时段 + 1 条需量电价 + 1 条碳排因子 + 4 条设备类型；
--          已存在则不改动任何行。
-- 回滚：DELETE FROM tariff_demand WHERE scheme_id = 1;
--      DELETE FROM tariff_tou_period WHERE scheme_id = 1;
--      DELETE FROM tariff_scheme WHERE id = 1 AND site_id = 0;
--      DELETE FROM emission_factor WHERE tenant_id = 1 AND region = '全国' AND year = 2022;

INSERT INTO tariff_scheme (id, site_id, name, mode, effective_date)
SELECT 1, 0, '深圳工业分时电价(默认)', 'tou', DATE '2026-01-01'
WHERE NOT EXISTS (SELECT 1 FROM tariff_scheme WHERE id = 1 OR site_id = 0);

INSERT INTO tariff_tou_period (scheme_id, period_type, start_time, end_time, price)
SELECT 1, v.period_type, v.start_time::time, v.end_time::time, v.price
FROM (VALUES
    ('peak',   '09:00', '12:00', 1.0500),
    ('peak',   '14:00', '19:00', 1.0500),
    ('flat',   '08:00', '09:00', 0.6500),
    ('flat',   '12:00', '14:00', 0.6500),
    ('flat',   '19:00', '24:00', 0.6500),
    ('valley', '00:00', '08:00', 0.3000)
) AS v(period_type, start_time, end_time, price)
WHERE EXISTS (SELECT 1 FROM tariff_scheme WHERE id = 1 AND site_id = 0)
  AND NOT EXISTS (SELECT 1 FROM tariff_tou_period WHERE scheme_id = 1);

INSERT INTO tariff_demand (scheme_id, price_per_kw, demand_type)
SELECT 1, 38.0000, 'max'
WHERE EXISTS (SELECT 1 FROM tariff_scheme WHERE id = 1 AND site_id = 0)
  AND NOT EXISTS (SELECT 1 FROM tariff_demand WHERE scheme_id = 1);

-- 不用 ON CONFLICT：后续迁移调整过该表约束，按业务键判存在更稳妥
INSERT INTO emission_factor (tenant_id, region, year, media, factor, source)
SELECT 1, '全国', 2022, 'electricity', 0.536600,
       '生态环境部 2024 年公告：2022 年全国电力平均二氧化碳排放因子（kgCO₂/kWh）'
WHERE NOT EXISTS (SELECT 1 FROM emission_factor
                  WHERE tenant_id = 1 AND region = '全国' AND year = 2022 AND media = 'electricity');

INSERT INTO device_type (code, name, sort)
SELECT v.code, v.name, v.sort
FROM (VALUES
    ('pcs',      '储能变流器', 10),
    ('inverter', '光伏逆变器', 20),
    ('meter',    '电表',      30),
    ('charger',  '充电桩',    40)
) AS v(code, name, sort)
WHERE NOT EXISTS (SELECT 1 FROM device_type d WHERE d.code = v.code);
