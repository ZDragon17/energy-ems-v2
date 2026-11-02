-- V18: 修复被密钥脱敏流程误替换的指标名
--
-- 背景：仓库引入前的本地脱敏步骤把 inverter 物模型中「日发电量」的指标 code
-- 与 alert_record 204 的 metric 误判为密钥，替换成了占位符文本。
-- 该值不是密钥，是普通字段名 dailyGeneration（与前端模板、SimulatorCurveEngine
-- 命名风格一致；后端当前无查询方，处于休眠污染状态）。
--
-- 为什么不改 V2/V4：两者已在所有库应用，改文件会导致 Flyway checksum 失配；
-- 本迁移对全新库（V2 先种入脏值）与存量库同样生效，最终状态一致。
-- 回滚：将对应值改回占位符即可，无结构变更。

-- 物模型 JSON 内的指标 code（jsonb 全文替换，未命中的行不受影响）
UPDATE product_template
SET thing_model_json = replace(thing_model_json::text, 'dailyYield', 'dailyGeneration')::jsonb
WHERE category = 'inverter'
  AND thing_model_json::text LIKE '%{%SECRET%';

-- 演示告警记录的 metric
UPDATE alert_record
SET metric = 'dailyGeneration'
WHERE metric LIKE '%{%SECRET%';
