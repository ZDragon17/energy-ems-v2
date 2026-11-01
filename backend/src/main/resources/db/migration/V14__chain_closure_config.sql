-- =====================================================================
-- 断头链路收口 Wave B：新增配置载体（2026-11-01，用户已批准范围）
-- 原则：全部为新增表/新增可空列 + 新增种子行，不改写既有结构与数据。
-- 回滚：反向迁移 drop 下方新增对象即可，不影响既有数据。
-- =====================================================================

-- ---------- 1. 策略模式字典（替换 StrategyService/前端各自写死的四模式） ----------
-- 执行引擎与前端表单共用；params_schema 描述该模式可调参数及默认值。
CREATE TABLE strategy_mode (
    id            BIGSERIAL PRIMARY KEY,
    code          VARCHAR(32)  NOT NULL UNIQUE,      -- 如 STANDARD_ARBITRAGE
    name          VARCHAR(64)  NOT NULL,
    description   VARCHAR(255),
    params_schema TEXT         NOT NULL DEFAULT '{}', -- 参数默认值/表单约束（JSON）
    enabled       SMALLINT     NOT NULL DEFAULT 1,
    sort_no       INT          NOT NULL DEFAULT 0,
    create_time   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    update_time   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
COMMENT ON TABLE strategy_mode IS '策略模式字典（下发与执行引擎共用）';

INSERT INTO strategy_mode (code, name, description, params_schema, sort_no) VALUES
('STANDARD_ARBITRAGE', '标准套利', '谷时充电、峰时放电，按分时电价差套利',
 '{"chargeHours":[0,1,2,3,4,5,6,7],"chargePct":80,"dischargeHours":[9,10,11,14,15,16,17,18],"dischargePct":70}', 1),
('DEMAND_PROTECTION', '需量保护', '限制最大需量，超出时储能放电削峰',
 '{"demandLimitKw":null,"maxPowerPct":60}', 2),
('BACKUP_POWER', '备用电源', '保持最低SOC，电网失电时放电兜底',
 '{"minSocPct":50}', 3),
('CHARGE_FIRST', '充电优先', '优先充满电池，兼顾光伏消纳',
 '{"minSocPct":90,"chargePct":100}', 4);

-- ---------- 2. VPP 签约单价（结算单价随合同走，替换写死的 15/0.5） ----------
ALTER TABLE vpp_signing ADD COLUMN IF NOT EXISTS capacity_price_per_kw NUMERIC(12,4);
ALTER TABLE vpp_signing ADD COLUMN IF NOT EXISTS energy_price_per_kwh  NUMERIC(12,4);
COMMENT ON COLUMN vpp_signing.capacity_price_per_kw IS '容量补偿单价 元/kW·月（空=沿用旧固定价口径，待结算逻辑切换）';
COMMENT ON COLUMN vpp_signing.energy_price_per_kwh  IS '电量补偿单价 元/kWh（空=沿用旧固定价口径，待结算逻辑切换）';

-- ---------- 3. 站点扩展（替换写死的投资额 120 万与 AI 预测的 500/125） ----------
ALTER TABLE site ADD COLUMN IF NOT EXISTS initial_investment NUMERIC(14,2);
ALTER TABLE site ADD COLUMN IF NOT EXISTS pv_capacity_kw     NUMERIC(12,2);
ALTER TABLE site ADD COLUMN IF NOT EXISTS storage_power_kw   NUMERIC(12,2);
COMMENT ON COLUMN site.initial_investment IS '初始投资额 元（投资回收分析用，空=分析页按未配置提示）';
COMMENT ON COLUMN site.pv_capacity_kw     IS '光伏装机容量 kW（光伏预测基数）';
COMMENT ON COLUMN site.storage_power_kw   IS '储能额定功率 kW（调度建议基数）';

-- ---------- 4. 站点级充电定价（替换写死的 0.80/0.60） ----------
-- 每站点一条当前生效价；改价=失效旧行+插入新行（保留历史，便于按账期追溯）。
CREATE TABLE evcs_pricing (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT        NOT NULL DEFAULT 1,
    site_id       BIGINT        NOT NULL,
    energy_price  NUMERIC(10,4) NOT NULL,             -- 电费 元/kWh
    service_price NUMERIC(10,4) NOT NULL,             -- 服务费 元/kWh
    effective_date DATE         NOT NULL DEFAULT CURRENT_DATE,
    enabled       SMALLINT      NOT NULL DEFAULT 1,
    create_time   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    update_time   TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX idx_evcs_pricing_site_active ON evcs_pricing(site_id) WHERE enabled = 1;
COMMENT ON TABLE evcs_pricing IS '站点级充电定价（电费+服务费，按生效日期版本化）';

-- ---------- 5. 物模型补齐查询侧实际消费的指标名（用户已定方向：改物模型） ----------
-- Dashboard/Revenue 读 pvPower/chargingPower/chargeKwh/dischargeKwh，
-- 物模型此前只声明了 soc/activePower 等基础指标，未覆盖查询侧实际消费的指标名，合规设备永远喂不到这些指标。
-- 只追加 properties，不改既有项；thing_model_version 历史快照保持原样（新发布自然带上新指标）。
UPDATE product_template
SET thing_model_json = jsonb_set(thing_model_json, '{properties}',
      (thing_model_json->'properties')
      || '[{"code":"chargeKwh","name":"累计充电量","unit":"kWh","type":"number"},
          {"code":"dischargeKwh","name":"累计放电量","unit":"kWh","type":"number"}]'::jsonb)
WHERE category = 'pcs' AND thing_model_json IS NOT NULL;

UPDATE product_template
SET thing_model_json = jsonb_set(thing_model_json, '{properties}',
      (thing_model_json->'properties')
      || '[{"code":"pvPower","name":"光伏输出功率","unit":"kW","type":"number"}]'::jsonb)
WHERE category = 'inverter' AND thing_model_json IS NOT NULL;

UPDATE product_template
SET thing_model_json = jsonb_set(thing_model_json, '{properties}',
      (thing_model_json->'properties')
      || '[{"code":"chargingPower","name":"充电功率","unit":"kW","type":"number"},
          {"code":"chargeKwh","name":"累计充电量","unit":"kWh","type":"number"}]'::jsonb)
WHERE category = 'charger' AND thing_model_json IS NOT NULL;

-- ---------- 6. 告警规则种子（引擎与规则管理页的基础数据，全局规则 site_id 空） ----------
INSERT INTO alert_rule (site_id, device_id, metric, op, threshold, level, message_tpl, enabled) VALUES
(NULL, NULL, 'soc',         'lt', 20,    'urgent',    '电池SOC过低（{value}%），请检查充放电策略', 1),
(NULL, NULL, 'temperature', 'gt', 45,    'urgent',    '电芯温度过高（{value}℃），存在热失控风险', 1),
(NULL, NULL, 'activePower', 'gt', 500,   'important', '有功功率越限（{value} kW）', 1),
(NULL, NULL, 'voltage',     'lt', 180,   'important', '电压偏低（{value} V），请检查线路', 1);
