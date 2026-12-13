-- V37: 报表种子模板改用 DELTA（表码日增量）
-- 背景：importKwh / dischargeKwh 是累计表码（单调递增），SUM 会把 24 小时表码加总
--      （实测日值 4700 万 kWh 级，荒谬）。日电量正确口径 = 当日最大 − 当日最小（DELTA）。
-- 影响范围：仅更新 3 行种子模板的 rows_json，不动其他数据。
-- 回滚：UPDATE report_template SET rows_json = 原值 WHERE name='运行日报'（见 V36 内容）。

UPDATE report_template
SET rows_json = '[{"ref":"importKwh","label":"购入电量","agg":"DELTA"},{"ref":"dischargeKwh","label":"储能放电量","agg":"DELTA"},{"ref":"activePower","label":"平均负荷","agg":"AVG"}]'
WHERE name = '运行日报' AND site_id IN (200, 201);

UPDATE report_template
SET rows_json = '[{"ref":"importKwh","label":"购入电量","agg":"DELTA"},{"ref":"dischargeKwh","label":"储能放电量","agg":"DELTA"},{"ref":"pvPower","label":"平均光伏出力","agg":"AVG"}]'
WHERE name = '运行日报' AND site_id = 202;
