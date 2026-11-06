-- V36: 演示站点报表模板种子（开箱可见的「运行日报」）
-- 行=账单同源电量与平均功率；列=完整自然日（ReportService 口径）
-- 幂等：ON CONFLICT DO NOTHING（V34 已将唯一约束改为部分索引 WHERE deleted=0，不带目标列）
-- 影响范围：新增 3 行 report_template，不改既有数据。
-- 回滚：DELETE FROM report_template WHERE name = '运行日报' AND site_id IN (200, 201, 202);

INSERT INTO report_template (tenant_id, site_id, name, granularity, rows_json) VALUES
(1, 200, '运行日报', 'day',
 '[{"ref":"importKwh","label":"购入电量","agg":"SUM"},{"ref":"dischargeKwh","label":"储能放电量","agg":"SUM"},{"ref":"activePower","label":"平均负荷","agg":"AVG"}]'),
(1, 201, '运行日报', 'day',
 '[{"ref":"importKwh","label":"购入电量","agg":"SUM"},{"ref":"dischargeKwh","label":"储能放电量","agg":"SUM"},{"ref":"activePower","label":"平均负荷","agg":"AVG"}]'),
(1, 202, '运行日报', 'day',
 '[{"ref":"importKwh","label":"购入电量","agg":"SUM"},{"ref":"dischargeKwh","label":"储能放电量","agg":"SUM"},{"ref":"pvPower","label":"平均光伏出力","agg":"AVG"}]')
ON CONFLICT DO NOTHING;
