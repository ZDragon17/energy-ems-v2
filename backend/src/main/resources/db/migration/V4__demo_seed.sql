-- =============================================================
-- V4：演示种子数据（3 站点 / 12 设备 / 近 7 天遥测与账单收益闭环）
--
-- 为什么需要本迁移：全新环境只有 V2 的账号与物模型，前端大屏/报表
-- 打开全是空数据，无法演示。本迁移构造一套"能自圆其说"的演示数据：
-- 遥测曲线 → 日账单 / 日收益直接从遥测表聚合而来（与后端
-- TelemetryTariffComputeServiceImpl 的真实计费口径一致），保证金额与
-- 曲线对得上，不会出现"图表一套数、报表另一套数"的穿帮。
--
-- ID 段约定：V1-V3 低位段（1-99），测试用 9xxx 段，本迁移固定 200+。
--
-- 幂等策略：
--   1. 有自然唯一键的表 → ON CONFLICT DO NOTHING（site/device 的 id、sn，
--      bill_daily 的 (site_id, bill_date)，user_site 的 (user_id, site_id)）；
--   2. 无唯一键的表（bill_item / vpp_settlement）→ WHERE NOT EXISTS 守卫；
--   3. 遥测表无主键（TimescaleDB 超表）→ DO 块内先探测 DEMO- 前缀数据，
--      已存在整体跳过（Flyway 迁移在单事务中执行，部分失败会整体回滚，
--      不会留下半套遥测）；
--   4. 显式指定 id 的表在末尾 setval 校正序列，避免后续应用自增主键冲突
--      （V2 显式插入 sys_user id=1 未校正序列，本迁移顺带补上）。
--
-- 时间口径：V3 已将时间列统一为 timestamp without time zone（Asia/Shanghai）。
-- 遥测/账单日期相对 current_date 生成（近 7 天），任何时候初始化新库，
-- 演示数据都"新鲜"；告警心跳等用 LOCALTIMESTAMP，避免 timestamptz 隐式转换歧义。
--
-- 与 V2 物模型 metric 的对应关系：
--   电表   ：importKwh / activePower          —— 与 V2 一致（计费引擎消费）
--   PCS    ：soc / activePower / temperature  —— 与 V2 一致；
--            chargeKwh / dischargeKwh 为任务指定的套利扩展指标
--            （与 revenue 模块 ArbitrageCalculator 的入参同名）
--   逆变器 ：pvPower / dailyYield             —— dailyYield 与 V2 一致；
--            pvPower 为移动端 home.ts 概览字段，V2 模型中的 activePower
--            与 PCS 重名易混，演示数据统一用 pvPower 表达光伏出力
--   充电桩 ：chargingPower / chargeKwh        —— 任务指定口径（V2 模型的
--            power/sessionKwh 为单枪瞬时语义，不适合做站点日维度聚合）
-- =============================================================

-- ---------- 1. 站点（tenant_id=1） ----------
INSERT INTO site (id, tenant_id, name, type, address, capacity_kw, transformer_kva, status)
VALUES
(200, 1, '宝安智造产业园储能站', 'factory', '深圳市宝安区新桥街道智造产业园 A 区', 500.00, 1250.00, 1),
(201, 1, '东莞精密制造基地储能站', 'factory', '东莞市长安镇精密制造产业园 3 号厂区', 250.00, 800.00, 1),
(202, 1, '龙岗光储充一体化示范站', 'evcs', '深圳市龙岗区坂田光储充示范站', 400.00, 1000.00, 1)
ON CONFLICT (id) DO NOTHING;

-- ---------- 2. 设备实例（每站点 PCS / 光伏逆变器 / 电表 / 充电桩各 1 台） ----------
-- product_id 引用 V2 物模型：1=PCS 2=逆变器 3=电表 4=充电桩
-- status=online 且心跳给近期时间：演示环境不再依赖真实上报才显示在线
INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name, protocol, status, last_heartbeat)
VALUES
-- 宝安产业园（站点 200）
(200, 1, 200, 1, 'DEMO-PCS-001', '1号储能变流器PCS', 'modbus', 'online', LOCALTIMESTAMP - INTERVAL '1 minute'),
(201, 1, 200, 2, 'DEMO-PV-001',  '1号光伏逆变器',     'mqtt',   'online', LOCALTIMESTAMP - INTERVAL '1 minute'),
(202, 1, 200, 3, 'DEMO-MTR-001', '1号关口电表',       'modbus', 'online', LOCALTIMESTAMP - INTERVAL '1 minute'),
(203, 1, 200, 4, 'DEMO-CHG-001', '1号直流充电桩',     'mqtt',   'online', LOCALTIMESTAMP - INTERVAL '2 minute'),
-- 东莞基地（站点 201）
(204, 1, 201, 1, 'DEMO-PCS-002', '2号储能变流器PCS', 'modbus', 'online', LOCALTIMESTAMP - INTERVAL '1 minute'),
(205, 1, 201, 2, 'DEMO-PV-002',  '2号光伏逆变器',     'mqtt',   'online', LOCALTIMESTAMP - INTERVAL '1 minute'),
(206, 1, 201, 3, 'DEMO-MTR-002', '2号关口电表',       'modbus', 'online', LOCALTIMESTAMP - INTERVAL '1 minute'),
(207, 1, 201, 4, 'DEMO-CHG-002', '2号直流充电桩',     'mqtt',   'online', LOCALTIMESTAMP - INTERVAL '3 minute'),
-- 龙岗光储充（站点 202）
(208, 1, 202, 1, 'DEMO-PCS-003', '3号储能变流器PCS', 'modbus', 'online', LOCALTIMESTAMP - INTERVAL '1 minute'),
(209, 1, 202, 2, 'DEMO-PV-003',  '3号光伏逆变器',     'mqtt',   'online', LOCALTIMESTAMP - INTERVAL '1 minute'),
(210, 1, 202, 3, 'DEMO-MTR-003', '3号关口电表',       'modbus', 'online', LOCALTIMESTAMP - INTERVAL '1 minute'),
(211, 1, 202, 4, 'DEMO-CHG-003', '3号直流充电桩',     'mqtt',   'online', LOCALTIMESTAMP - INTERVAL '2 minute')
ON CONFLICT (sn) DO NOTHING;

-- ---------- 3. 遥测数据（近 7 天 × 24 小时，共 5547 行） ----------
-- 曲线设计（与费率方案 1 的峰平谷时段对齐）：
--   电表 importKwh：累计读数逐小时差分即日负荷曲线，谷段 12kW / 平段 16-18kW /
--                   峰段 24-26kW，日用电量约 430kWh（±6% 日间波动），
--                   覆盖到第 8 天 00:00 读数 —— 计费引擎 hour23 增量需要 f(24)。
--   PCS：谷时 55kW 充电（0-8 时）、峰时 50kW 放电（9-12、14-19 时），
--        chargeKwh/dischargeKwh 为该小时增量电量；soc 随充放爬升回落；
--        activePower 约定放电为正、充电为负。
--   逆变器：pvPower 白天钟形曲线（6-18 时，峰值 90kW）× 天气系数（0.6-1.0）。
--   充电桩：午/晚高峰若干充电时段 45-60kW，chargeKwh 为当日累计。
-- 各设备曲线独立生成、未做母线功率平衡 —— 演示目的是图表形态真实，
-- 强行耦合会让 SQL 复杂度翻倍且仍非物理仿真，得不偿失。
DO $seed$
DECLARE
    ts_start TIMESTAMP := (current_date - 7)::TIMESTAMP;  -- 第 1 天 00:00
BEGIN
    -- 幂等守卫：演示遥测已存在则整体跳过
    IF EXISTS (SELECT 1 FROM device_telemetry WHERE device_sn LIKE 'DEMO-%') THEN
        RAISE NOTICE 'V4 demo telemetry already exists, skip seeding';
        RETURN;
    END IF;

    -- ---- 3.1 电表 importKwh（累计读数，169 个整点：D0 00:00 ~ D7 00:00） ----
    -- 每小时电量（kWh）= 该小时平均功率（kW）× 1h；日间波动系数 ±6%
    -- 整点读数 = 截至该整点的累计电量（不含当前小时），首点 COALESCE 归零；底码 12500
    INSERT INTO device_telemetry (time, device_sn, metric, value)
    WITH hrs AS (
        SELECT generate_series(ts_start, ts_start + INTERVAL '168 hours', INTERVAL '1 hour') AS ts
    ),
    dh AS (
        SELECT ts,
               extract(hour FROM ts)::int AS h,
               floor(extract(epoch FROM ts - ts_start) / 86400)::int AS d
        FROM hrs
    ),
    rate AS (
        SELECT ts,
               CASE WHEN h < 8  THEN 12.0
                    WHEN h = 8  THEN 16.0
                    WHEN h < 12 THEN 24.0
                    WHEN h < 14 THEN 18.0
                    WHEN h < 19 THEN 26.0
                    ELSE 16.0
               END * (1 + (((d * 37) % 9) - 4) * 0.015) AS hourly_kwh
        FROM dh
    ),
    cum AS (
        SELECT ts, hourly_kwh,
               COALESCE(SUM(hourly_kwh) OVER (ORDER BY ts
                   ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) AS cum_kwh
        FROM rate
    )
    SELECT c.ts, m.sn, 'importKwh', ROUND(12500 + c.cum_kwh, 2)
    FROM cum c
    CROSS JOIN (VALUES ('DEMO-MTR-001'), ('DEMO-MTR-002'), ('DEMO-MTR-003')) AS m(sn)
    ORDER BY m.sn, c.ts;

    -- ---- 3.2 电表 activePower（瞬时功率，168 个整点） ----
    INSERT INTO device_telemetry (time, device_sn, metric, value)
    WITH hrs AS (
        SELECT generate_series(ts_start, ts_start + INTERVAL '167 hours', INTERVAL '1 hour') AS ts
    ),
    dh AS (
        SELECT ts,
               extract(hour FROM ts)::int AS h,
               floor(extract(epoch FROM ts - ts_start) / 86400)::int AS d
        FROM hrs
    )
    SELECT ts, m.sn, 'activePower',
           ROUND(CASE WHEN h < 8  THEN 12.0
                      WHEN h = 8  THEN 16.0
                      WHEN h < 12 THEN 24.0
                      WHEN h < 14 THEN 18.0
                      WHEN h < 19 THEN 26.0
                      ELSE 16.0
                 END * (1 + (((d * 37) % 9) - 4) * 0.015)
                 -- 小时内抖动 ±8%，让需量（当日最大值）有自然起伏
                 * (0.92 + ((h * 7 + d * 3) % 5) * 0.04), 2)
    FROM dh
    CROSS JOIN (VALUES ('DEMO-MTR-001'), ('DEMO-MTR-002'), ('DEMO-MTR-003')) AS m(sn);

    -- ---- 3.3 PCS 五指标（谷充峰放套利曲线） ----
    -- 每个指标一个 UNION 分支（VALUES 列表内不能引用外层列 h/d，故不用行转列写法）
    INSERT INTO device_telemetry (time, device_sn, metric, value)
    WITH hrs AS (
        SELECT generate_series(ts_start, ts_start + INTERVAL '167 hours', INTERVAL '1 hour') AS ts
    ),
    dh AS (
        SELECT ts,
               extract(hour FROM ts)::int AS h,
               floor(extract(epoch FROM ts - ts_start) / 86400)::int AS d
        FROM hrs
    ),
    sns AS (
        SELECT unnest(ARRAY['DEMO-PCS-001', 'DEMO-PCS-002', 'DEMO-PCS-003']) AS sn
    )
    SELECT ts, sn, 'chargeKwh'::varchar(64),
           CASE WHEN h < 8 THEN 55.0 ELSE 0 END
    FROM dh CROSS JOIN sns
    UNION ALL
    -- 峰段每小时放电 50kWh（往返效率约 91%）
    SELECT ts, sn, 'dischargeKwh',
           CASE WHEN h IN (9, 10, 11, 14, 15, 16, 17, 18) THEN 50.0 ELSE 0 END
    FROM dh CROSS JOIN sns
    UNION ALL
    -- 放电为正、充电为负（与多数 EMS 厂家约定一致）
    SELECT ts, sn, 'activePower',
           CASE WHEN h < 8 THEN -55.0
                WHEN h IN (9, 10, 11, 14, 15, 16, 17, 18) THEN 50.0
                ELSE 0 END
    FROM dh CROSS JOIN sns
    UNION ALL
    -- SOC 随充放爬升回落（演示近似：600kWh 电池、20%-93% 区间运行）
    SELECT ts, sn, 'soc',
           ROUND(CASE WHEN h <= 8  THEN 20 + h * 9.1
                      WHEN h <= 12 THEN 92.8 - (h - 8) * 8.3
                      WHEN h <= 14 THEN 59.6
                      WHEN h <= 19 THEN 59.6 - (h - 14) * 8.3
                      ELSE 18.1 END, 1)
    FROM dh CROSS JOIN sns
    UNION ALL
    -- 电芯温度 26.5-33.5℃：低于告警阈值 45℃，不会误触 urgent 告警
    SELECT ts, sn, 'temperature',
           26 + ((h * 3 + d * 5) % 8) + 0.5
    FROM dh CROSS JOIN sns;

    -- ---- 3.4 逆变器 pvPower + dailyYield（白天钟形曲线 × 天气系数） ----
    INSERT INTO device_telemetry (time, device_sn, metric, value)
    WITH hrs AS (
        SELECT generate_series(ts_start, ts_start + INTERVAL '167 hours', INTERVAL '1 hour') AS ts
    ),
    dh AS (
        SELECT ts,
               extract(hour FROM ts)::int AS h,
               floor(extract(epoch FROM ts - ts_start) / 86400)::int AS d
        FROM hrs
    ),
    pv AS (
        SELECT ts, d,
               -- 钟形曲线：6 时出力归零、12 时达峰 90kW、18 时归零；
               -- 天气系数 0.6-1.0 制造阴晴天差异
               -- ::numeric：sin() 返回 double precision，PG 无 round(double, int) 重载
               ROUND((GREATEST(0, 90 * sin(pi() * (h - 6) / 12.0))
                     * (0.6 + ((d * 29) % 5) * 0.1))::numeric, 2) AS p
        FROM dh
    ),
    sns AS (
        SELECT unnest(ARRAY['DEMO-PV-001', 'DEMO-PV-002', 'DEMO-PV-003']) AS sn
    )
    SELECT ts, sn, 'pvPower'::varchar(64), p
    FROM pv CROSS JOIN sns
    UNION ALL
    -- 日发电量 = 当日 pvPower 滚动累计（每日清零，符合"日发电量"语义）
    SELECT ts, sn, 'dailyYield',
           ROUND((SUM(p) OVER (PARTITION BY sn, d ORDER BY ts))::numeric, 2)
    FROM pv CROSS JOIN sns;

    -- ---- 3.5 充电桩 chargingPower + chargeKwh（午/晚充电时段） ----
    INSERT INTO device_telemetry (time, device_sn, metric, value)
    WITH hrs AS (
        SELECT generate_series(ts_start, ts_start + INTERVAL '167 hours', INTERVAL '1 hour') AS ts
    ),
    dh AS (
        SELECT ts,
               extract(hour FROM ts)::int AS h,
               floor(extract(epoch FROM ts - ts_start) / 86400)::int AS d
        FROM hrs
    ),
    pw AS (
        SELECT ts, d,
               -- 充电时段 10/11/16/17/20/21 时，功率 45-60kW 有起伏
               CASE WHEN h IN (10, 11, 16, 17, 20, 21)
                    THEN 45.0 + ((h * 11 + d * 7) % 4) * 5.0
                    ELSE 0 END AS p
        FROM dh
    ),
    sns AS (
        SELECT unnest(ARRAY['DEMO-CHG-001', 'DEMO-CHG-002', 'DEMO-CHG-003']) AS sn
    )
    SELECT ts, sn, 'chargingPower'::varchar(64), p
    FROM pw CROSS JOIN sns
    UNION ALL
    -- 当日累计充电量（每日清零）
    SELECT ts, sn, 'chargeKwh',
           ROUND((SUM(p) OVER (PARTITION BY sn, d ORDER BY ts))::numeric, 2)
    FROM pw CROSS JOIN sns;
END
$seed$;

-- ---------- 4. 日账单（bill_daily + bill_item，直接从遥测聚合） ----------
-- 口径与 TelemetryTariffComputeServiceImpl 完全一致：
--   电量 = importKwh 累计读数逐小时差分（LEAD 差分等价于引擎的 f(h+1)-f(h)）；
--   峰平谷 = 差分电量按 tariff_tou_period 时段归属拆分；
--   需量 = 当日电表 activePower 最大读数，需量电费 = 需量 × 38 元/kW（V2 tariff_demand）。
INSERT INTO bill_daily (tenant_id, site_id, bill_date, kwh, peak_kwh, flat_kwh, valley_kwh,
                        energy_fee, demand_fee, total_fee)
WITH rd AS (
    SELECT di.site_id, t.device_sn, t.time AS ts,
           LEAD(t.value) OVER (PARTITION BY t.device_sn ORDER BY t.time) - t.value AS delta_kwh
    FROM device_telemetry t
    JOIN device_instance di ON di.sn = t.device_sn AND di.product_id = 3 AND di.deleted = 0
    WHERE t.metric = 'importKwh' AND t.device_sn LIKE 'DEMO-%'
),
energy AS (
    SELECT r.site_id, r.ts::date AS bill_date,
           SUM(r.delta_kwh) AS kwh,
           SUM(r.delta_kwh) FILTER (WHERE tp.period_type = 'peak')   AS peak_kwh,
           SUM(r.delta_kwh) FILTER (WHERE tp.period_type = 'flat')   AS flat_kwh,
           SUM(r.delta_kwh) FILTER (WHERE tp.period_type = 'valley') AS valley_kwh,
           ROUND(SUM(r.delta_kwh * tp.price), 2) AS energy_fee
    FROM rd r
    JOIN tariff_tou_period tp ON tp.scheme_id = 1
         AND r.ts::time >= tp.start_time AND r.ts::time < tp.end_time
    WHERE r.delta_kwh IS NOT NULL AND r.delta_kwh >= 0
    GROUP BY 1, 2
),
demand AS (
    SELECT di.site_id, t.time::date AS bill_date, MAX(t.value) AS max_kw
    FROM device_telemetry t
    JOIN device_instance di ON di.sn = t.device_sn AND di.product_id = 3
    WHERE t.metric = 'activePower' AND t.device_sn LIKE 'DEMO-%'
    GROUP BY 1, 2
)
SELECT 1, e.site_id, e.bill_date, e.kwh, e.peak_kwh, e.flat_kwh, e.valley_kwh,
       e.energy_fee,
       ROUND(dm.max_kw * td.price_per_kw, 2),
       e.energy_fee + ROUND(dm.max_kw * td.price_per_kw, 2)
FROM energy e
JOIN demand dm ON dm.site_id = e.site_id AND dm.bill_date = e.bill_date
JOIN tariff_demand td ON td.scheme_id = 1 AND td.demand_type = 'max'
ON CONFLICT (site_id, bill_date) DO NOTHING;

-- 账单明细：电度电费 + 需量电费两项（bill_item 无唯一键，NOT EXISTS 守卫）
INSERT INTO bill_item (bill_id, bill_type, item_type, item_name, amount, detail_json)
SELECT b.id, 'daily', 'energy', '电度电费', b.energy_fee,
       jsonb_build_object('peakKwh', b.peak_kwh, 'flatKwh', b.flat_kwh, 'valleyKwh', b.valley_kwh)
FROM bill_daily b
WHERE b.site_id BETWEEN 200 AND 202
  AND b.bill_date >= current_date - 7
  AND NOT EXISTS (SELECT 1 FROM bill_item i
                  WHERE i.bill_id = b.id AND i.bill_type = 'daily' AND i.item_type = 'energy');

INSERT INTO bill_item (bill_id, bill_type, item_type, item_name, amount, detail_json)
SELECT b.id, 'daily', 'demand', '需量电费', b.demand_fee, NULL
FROM bill_daily b
WHERE b.site_id BETWEEN 200 AND 202
  AND b.bill_date >= current_date - 7
  AND NOT EXISTS (SELECT 1 FROM bill_item i
                  WHERE i.bill_id = b.id AND i.bill_type = 'daily' AND i.item_type = 'demand');

-- ---------- 5. 日收益（从遥测聚合，与遥测口径自洽） ----------
-- 套利：放电量 × 峰价 1.05 − 充电量 × 谷价 0.30。PCS 曲线保证放电全落在峰段、
-- 充电全落在谷段，故无需逐时匹配费率时段。
-- 充电收益：充电量 × 电费 0.80 + 充电量 × 服务费 0.60（与 RevenueService 演示费率一致）。
INSERT INTO revenue_daily (tenant_id, site_id, revenue_date, arbitrage_fee, demand_save_fee,
                           charge_fee, service_fee, total)
WITH pcs AS (
    SELECT di.site_id, t.time::date AS d,
           SUM(t.value) FILTER (WHERE t.metric = 'dischargeKwh') AS discharge_kwh,
           SUM(t.value) FILTER (WHERE t.metric = 'chargeKwh')    AS charge_kwh
    FROM device_telemetry t
    JOIN device_instance di ON di.sn = t.device_sn AND di.product_id = 1
    WHERE t.device_sn LIKE 'DEMO-%'
    GROUP BY 1, 2
),
arb AS (
    SELECT site_id, d, discharge_kwh * 1.05 - charge_kwh * 0.30 AS fee
    FROM pcs
    WHERE discharge_kwh IS NOT NULL AND charge_kwh IS NOT NULL
),
chg AS (
    SELECT di.site_id, t.time::date AS d, SUM(t.value) AS charge_kwh
    FROM device_telemetry t
    JOIN device_instance di ON di.sn = t.device_sn AND di.product_id = 4
    WHERE t.metric = 'chargingPower' AND t.device_sn LIKE 'DEMO-%'
    GROUP BY 1, 2
)
SELECT 1,
       COALESCE(a.site_id, c.site_id),
       COALESCE(a.d, c.d),
       ROUND(COALESCE(a.fee, 0), 2),
       0,  -- 需量节省需"基线需量"口径，演示数据无基线依据，置 0 防虚报
       ROUND(COALESCE(c.charge_kwh, 0) * 0.80, 2),
       ROUND(COALESCE(c.charge_kwh, 0) * 0.60, 2),
       ROUND(COALESCE(a.fee, 0) + COALESCE(c.charge_kwh, 0) * 1.40, 2)
FROM arb a
FULL JOIN chg c ON c.site_id = a.site_id AND c.d = a.d
ON CONFLICT (site_id, revenue_date) DO NOTHING;

-- ---------- 6. 告警规则与记录（三级告警齐全） ----------
-- 规则 metric 与遥测指标对应，阈值取值避开正常曲线区间，演示环境不会持续误报
INSERT INTO alert_rule (id, tenant_id, site_id, device_id, metric, op, threshold, level, message_tpl, enabled)
VALUES
(200, 1, 200, 200, 'soc',         'lt', 15,  'important', '电池SOC过低：{metric}={value}',  1),
(201, 1, 200, 200, 'temperature', 'gt', 45,  'urgent',    '电芯温度过高：{metric}={value}', 1),
(202, 1, 202, 210, 'activePower', 'gt', 90,  'info',      '负载功率偏高：{metric}={value}', 1)
ON CONFLICT (id) DO NOTHING;

-- 记录覆盖 urgent/important/info 三级 + active/ack/recovered 三种状态
-- （时间相对 now 生成，保证演示时"近期"有告警；状态与 ack/recover 时间自洽）
INSERT INTO alert_record (id, tenant_id, site_id, device_id, rule_id, level, metric, value,
                          message, status, occur_time, ack_time, recover_time)
VALUES
(200, 1, 200, 200, 200,    'important', 'soc',         12.50, '电池SOC过低：soc=12.5',          'recovered', LOCALTIMESTAMP - INTERVAL '5 days', LOCALTIMESTAMP - INTERVAL '5 days' + INTERVAL '2 hours', LOCALTIMESTAMP - INTERVAL '5 days' + INTERVAL '5 hours'),
(201, 1, 200, 200, 201,    'urgent',    'temperature', 52.30, '电芯温度过高：temperature=52.3', 'recovered', LOCALTIMESTAMP - INTERVAL '4 days', LOCALTIMESTAMP - INTERVAL '4 days' + INTERVAL '30 minutes', LOCALTIMESTAMP - INTERVAL '4 days' + INTERVAL '3 hours'),
(202, 1, 200, 203, NULL,   'info',      'voltage',     245.20, '充电桩输出电压瞬时偏高',         'recovered', LOCALTIMESTAMP - INTERVAL '3 days', LOCALTIMESTAMP - INTERVAL '3 days' + INTERVAL '1 hour', LOCALTIMESTAMP - INTERVAL '3 days' + INTERVAL '2 hours'),
(203, 1, 201, 204, NULL,   'important', 'soc',         14.20, '电池SOC过低：soc=14.2',          'active',    LOCALTIMESTAMP - INTERVAL '1 day', NULL, NULL),
(204, 1, 201, 205, NULL,   'info',      'dailyYield',  0.00,  '光伏日发电量异常偏低，请检查组件','active',    LOCALTIMESTAMP - INTERVAL '2 days', NULL, NULL),
(205, 1, 202, 208, NULL,   'urgent',    'temperature', 48.70, '电芯温度过高：temperature=48.7', 'ack',       LOCALTIMESTAMP - INTERVAL '6 hours', LOCALTIMESTAMP - INTERVAL '5 hours', NULL),
(206, 1, 202, 210, 202,    'important', 'activePower', 96.20, '负载功率偏高：activePower=96.2', 'active',    LOCALTIMESTAMP - INTERVAL '3 hours', NULL, NULL),
(207, 1, 202, 211, NULL,   'info',      'sessionKwh',  0.00,  '充电桩长时间空闲，利用率偏低',    'recovered', LOCALTIMESTAMP - INTERVAL '6 days', LOCALTIMESTAMP - INTERVAL '6 days' + INTERVAL '4 hours', LOCALTIMESTAMP - INTERVAL '6 days' + INTERVAL '8 hours')
ON CONFLICT (id) DO NOTHING;

-- ---------- 7. 演示用户（普通用户，站点级数据隔离） ----------
-- 密码复用 V2 admin 的 BCrypt 密文（同一演示口令），仅演示环境使用
INSERT INTO sys_user (id, tenant_id, username, password, nickname, phone, email, status)
VALUES
(201, 1, 'demo_ops',  '$2b$10$VSELFqwAl8TfXuJLfmhnmewqQiBVth0zAlaZjtOWznYoiTb0RJv3a', '演示-运营专员', NULL, 'demo-ops@example.com',  1),
(202, 1, 'demo_view', '$2b$10$VSELFqwAl8TfXuJLfmhnmewqQiBVth0zAlaZjtOWznYoiTb0RJv3a', '演示-只读用户', NULL, 'demo-view@example.com', 1)
ON CONFLICT (username) DO NOTHING;

-- 站点绑定：每人只绑一个站点，用于演示用户级数据隔离（demo_ops 看工厂站、demo_view 看光储充站）
INSERT INTO user_site (user_id, site_id)
VALUES (201, 200), (202, 202)
ON CONFLICT (user_id, site_id) DO NOTHING;

-- ---------- 8. VPP 签约 / 调度 / 结算 ----------
INSERT INTO vpp_signing (id, tenant_id, site_id, adjustable_kw, start_date, end_date, status)
VALUES
(200, 1, 200, 200.00, DATE '2026-01-01', DATE '2026-12-31', 'signed'),
(201, 1, 201, 100.00, DATE '2026-01-01', DATE '2026-12-31', 'signed'),
(202, 1, 202, 150.00, DATE '2026-03-01', DATE '2026-12-31', 'signed')
ON CONFLICT (id) DO NOTHING;

-- 调度记录散布在近 7 天内（削峰响应 2 小时场景）
INSERT INTO vpp_dispatch (id, signing_id, dispatch_date, reduction_kw, hours, remark)
VALUES
(200, 200, current_date - 2, 180.00, 2.00, '晚高峰削峰响应'),
(201, 200, current_date - 4, 150.00, 2.00, '晚高峰削峰响应'),
(202, 200, current_date - 6, 200.00, 2.00, '电网紧急调度'),
(203, 201, current_date - 3, 80.00,  2.00, '晚高峰削峰响应'),
(204, 201, current_date - 5, 100.00, 1.50, '午间高峰响应'),
(205, 202, current_date - 1, 120.00, 2.00, '晚高峰削峰响应'),
(206, 202, current_date - 4, 150.00, 2.00, '电网紧急调度')
ON CONFLICT (id) DO NOTHING;

-- 结算：容量补偿 = 可调容量 × 12 元/kW·月；电量补偿 = Σ(削峰功率 × 时长 × 2 元/kWh)
-- 结算期取当前月，与相对日期生成的调度记录保持同月
INSERT INTO vpp_settlement (signing_id, period, capacity_compensation, energy_compensation, total)
SELECT s.id,
       to_char(current_date, 'YYYY-MM'),
       ROUND(s.adjustable_kw * 12, 2),
       ROUND(COALESCE(SUM(d.reduction_kw * d.hours * 2), 0), 2),
       ROUND(s.adjustable_kw * 12 + COALESCE(SUM(d.reduction_kw * d.hours * 2), 0), 2)
FROM vpp_signing s
LEFT JOIN vpp_dispatch d ON d.signing_id = s.id
WHERE s.id IN (200, 201, 202)
  AND NOT EXISTS (SELECT 1 FROM vpp_settlement x
                  WHERE x.signing_id = s.id AND x.period = to_char(current_date, 'YYYY-MM'))
GROUP BY s.id, s.adjustable_kw;

-- ---------- 9. 序列校正 ----------
-- 显式插入过 id 的表必须把序列推到最大值之后，否则应用后续自增插入会撞主键
SELECT setval(pg_get_serial_sequence('sys_user', 'id'),         (SELECT GREATEST(MAX(id), 1) FROM sys_user));
SELECT setval(pg_get_serial_sequence('site', 'id'),             (SELECT GREATEST(MAX(id), 1) FROM site));
SELECT setval(pg_get_serial_sequence('device_instance', 'id'),  (SELECT GREATEST(MAX(id), 1) FROM device_instance));
SELECT setval(pg_get_serial_sequence('alert_rule', 'id'),       (SELECT GREATEST(MAX(id), 1) FROM alert_rule));
SELECT setval(pg_get_serial_sequence('alert_record', 'id'),     (SELECT GREATEST(MAX(id), 1) FROM alert_record));
SELECT setval(pg_get_serial_sequence('vpp_signing', 'id'),      (SELECT GREATEST(MAX(id), 1) FROM vpp_signing));
SELECT setval(pg_get_serial_sequence('vpp_dispatch', 'id'),     (SELECT GREATEST(MAX(id), 1) FROM vpp_dispatch));
