-- =====================================================================================
-- Wave C 金额口径变更对账差异表（人工卡点1 签字件配套，可重复执行、只读）
-- 库：dev（energy_ems）  生成：2026-11-02  运行方式：psql -f docs/reconciliation-wave-c.sql
--
-- 各段口径说明：
--   A) 电费（近 7 个有账单日）：
--        旧口径 = bill_daily 已落库值（跨表桶末差分：f(h)=截至 h:00 最新累计读数，
--                 hour_h 增量 = f(h+1)-f(h)，归属 [h:00,h+1:00) 桶——旧实现）。
--        新口径 = 本脚本 CTE 重算（分电表独立差分；桶 h 增量 = last(h)-last(h-1)，
--                 last(h) 为时间落在 [h:00,(h+1):00) 的最新读数，增量归属读数时间所在桶；
--                 当日首读数为基线不产增量；尾段：次日 00:00 读数增量记 hour 23，
--                 无次日 00:00 读数时按平均小时增量×剩余小时估算、记入末桶——
--                 与 Java 实现 TelemetryTariffComputeServiceImpl.diffPerMeter 同口径
--                 （复审 P1-2 修正，两分支归属不同）；
--                 SQL 无法复现的只有「负增量钳 0 后的尾段估算」细节差异，本库无换表数据不受影响）。
--        总电量两口径相等（都=末读数-首读数），差异来自 TOU 归属小时平移（旧口径按
--        「读数区间起点」计桶、新口径按「读数时间」计桶，整点读数形态下恰好平移 1 小时）。
--   B) 充电收益（近 7 天逐日）：
--        旧口径 = chargingPower 每拍 SUM×1h（30s 采样下放大 120 倍）× 写死 0.80/0.60。
--        新口径 = 逐小时 AVG×1h（时间加权）× evcs_pricing 站点启用行单价；
--                 dev 库 evcs_pricing 无配置行 → 单价按 0（宁可少计，log.warn 已在代码标注）。
--   C) VPP 结算（近 3 月）：
--        旧口径 = 固定价 15 元/kW·月 + 0.5 元/kWh（已落库的 vpp_settlement 即旧价结果）。
--        新口径 = vpp_signing.capacity_price_per_kw / energy_price_per_kwh；
--                 dev 种子签约单价全 NULL → 回退旧固定价并 log.warn（行为兼容）→ 差异 0。
--   D) 投资回收：旧口径写死 120 万 vs site.initial_investment（dev 种子全 NULL → 未配置提示）。
--   E) 月均收益折算：×30 vs YearMonth.lengthOfMonth()（差异 = 月均 × (天数-30)）。
-- =====================================================================================

-- ============================= A) 电费：旧口径 vs 新口径 =============================
WITH days AS (
    SELECT generate_series(current_date - 7, current_date - 1, interval '1 day')::date AS d
),
meters AS (
    SELECT i.site_id, i.sn
    FROM device_instance i
    JOIN product_template p ON p.id = i.product_id
    WHERE p.category = 'meter' AND i.deleted = 0
),
readings AS (
    SELECT m.site_id, g.d, t.device_sn, t.time, t.value
    FROM days g
    CROSS JOIN meters m
    JOIN device_telemetry t
      ON t.device_sn = m.sn AND t.metric = 'importKwh'
     AND t.time >= g.d AND t.time <= g.d + interval '1 day'
),
-- 每表每桶末读数；24:00 读数单独标记（end reading）
per_bucket AS (
    SELECT site_id, d, device_sn,
           CASE WHEN time = d + interval '1 day' THEN 24
                ELSE extract(hour FROM time)::int END AS hh,
           (array_agg(value ORDER BY time DESC))[1] AS val
    FROM readings
    GROUP BY site_id, d, device_sn, 4
),
grp AS (
    SELECT site_id, d, device_sn,
           bool_or(hh = 24)                                          AS has_end,
           max(CASE WHEN hh = 24 THEN val END)                       AS end_val,
           min(hh) FILTER (WHERE hh < 24)                            AS first_hh,
           max(hh) FILTER (WHERE hh < 24)                            AS last_hh,
           count(*) FILTER (WHERE hh < 24)                           AS n_buckets,
           (array_agg(val ORDER BY hh) FILTER (WHERE hh < 24))[1]     AS first_val,
           (array_agg(val ORDER BY hh DESC) FILTER (WHERE hh < 24))[1] AS last_val
    FROM per_bucket
    GROUP BY site_id, d, device_sn
),
delta AS (
    SELECT b.site_id, b.d, b.device_sn, b.hh,
           CASE WHEN lag(b.val) OVER w IS NULL THEN 0
                ELSE greatest(b.val - lag(b.val) OVER w, 0) END AS kwh
    FROM per_bucket b
    WHERE b.hh < 24
    WINDOW w AS (PARTITION BY b.site_id, b.d, b.device_sn ORDER BY b.hh)
),
delta_tail AS (
    SELECT dt.site_id, dt.d, dt.device_sn, dt.hh, dt.kwh AS kwh_final
    FROM delta dt
),
tail_rows AS (
    -- 尾段（与 Java diffPerMeter 同口径，复审 P1-2 修正），两个分支归属不同：
    --   有次日 00:00 读数 → (end_val - last_val) 记 hour 23（末桶 own diff 仍保留，
    --     last_hh=23 时两者合计 = end - last(22)，与 Java out[23] += 一致）；
    --   无次日 00:00 读数 → 平均小时增量 × (24 - 末桶小时) 记末桶（Java out[lastBucket] +=）
    SELECT g.site_id, g.d, g.device_sn,
           CASE WHEN g.has_end THEN 23 ELSE g.last_hh END AS hh,
           CASE
               WHEN g.has_end
                   THEN greatest(coalesce(g.end_val, g.last_val) - g.last_val, 0)
               WHEN g.last_hh > g.first_hh
                   THEN greatest(g.last_val - g.first_val, 0)
                        / (g.last_hh - g.first_hh) * (24 - g.last_hh)
               ELSE 0 END AS kwh_final
    FROM grp g
),
-- 账期日生效方案：站点自有方案优先，无则回退 site_id=0 默认方案（同 findEffectiveScheme）
eff_scheme AS (
    SELECT DISTINCT ON (m.site_id, g.d)
           m.site_id, g.d, s.id AS scheme_id
    FROM days g
    CROSS JOIN (SELECT DISTINCT site_id FROM meters) m
    JOIN tariff_scheme s ON s.site_id IN (m.site_id, 0) AND s.effective_date <= g.d
    ORDER BY m.site_id, g.d, s.site_id DESC, s.effective_date DESC
),
hour_price AS (
    -- 复审 P1-3 修正：一小时命中多个 TOU 时段时与计费引擎同序取首个（DISTINCT ON），
    -- 避免 JOIN 展开导致电量与电费双计
    SELECT DISTINCT ON (es.site_id, es.d, h.hh)
           es.site_id, es.d, h.hh, p.period_type, p.price
    FROM eff_scheme es
    CROSS JOIN generate_series(0, 23) AS h(hh)
    JOIN tariff_tou_period p ON p.scheme_id = es.scheme_id
     AND ((p.end_time > p.start_time
             AND p.start_time <= make_time(h.hh, 0, 0) AND make_time(h.hh, 0, 0) < p.end_time)
       OR (p.end_time <= p.start_time
             AND (make_time(h.hh, 0, 0) >= p.start_time OR make_time(h.hh, 0, 0) < p.end_time)))
    ORDER BY es.site_id, es.d, h.hh, p.start_time, p.id
),
new_daily AS (
    SELECT dt.site_id, dt.d,
           round(sum(CASE WHEN hp.period_type = 'peak'   THEN dt.kwh_final END)::numeric, 2) AS peak_kwh,
           round(sum(CASE WHEN hp.period_type = 'flat'   THEN dt.kwh_final END)::numeric, 2) AS flat_kwh,
           round(sum(CASE WHEN hp.period_type = 'valley' THEN dt.kwh_final END)::numeric, 2) AS valley_kwh,
           round(sum(dt.kwh_final)::numeric, 2)          AS total_kwh,
           round(sum(dt.kwh_final * hp.price)::numeric, 2) AS energy_fee_new
    FROM (
        SELECT site_id, d, device_sn, hh, kwh_final FROM delta_tail
        UNION ALL
        SELECT site_id, d, device_sn, hh, kwh_final FROM tail_rows
    ) dt
    JOIN hour_price hp ON hp.site_id = dt.site_id AND hp.d = dt.d AND hp.hh = dt.hh
    GROUP BY dt.site_id, dt.d
)
SELECT b.site_id,
       b.bill_date                                        AS 日期,
       b.peak_kwh                                         AS 峰_旧,
       n.peak_kwh                                         AS 峰_新,
       b.flat_kwh                                         AS 平_旧,
       n.flat_kwh                                         AS 平_新,
       b.valley_kwh                                       AS 谷_旧,
       n.valley_kwh                                       AS 谷_新,
       b.energy_fee                                       AS 电费_旧,
       n.energy_fee_new                                   AS 电费_新,
       round(n.energy_fee_new - b.energy_fee, 2)          AS 电费_差异
FROM bill_daily b
LEFT JOIN new_daily n ON n.site_id = b.site_id AND n.d = b.bill_date
WHERE b.bill_date >= current_date - 7
ORDER BY b.bill_date, b.site_id;

-- ============================= B) 充电收益：旧口径 vs 新口径 =============================
WITH days AS (
    SELECT generate_series(current_date - 7, current_date - 1, interval '1 day')::date AS d
),
chargers AS (
    SELECT i.site_id, i.sn
    FROM device_instance i
    JOIN product_template p ON p.id = i.product_id
    WHERE p.category = 'charger' AND i.deleted = 0
),
-- 旧口径电量：每拍 SUM（30s 采样放大 120 倍）
old_kwh AS (
    SELECT c.site_id, g.d, round(sum(greatest(t.value, 0))::numeric, 2) AS kwh
    FROM days g CROSS JOIN chargers c
    LEFT JOIN device_telemetry t
      ON t.device_sn = c.sn AND t.metric = 'chargingPower'
     AND t.time >= g.d AND t.time < g.d + interval '1 day'
    GROUP BY c.site_id, g.d
),
-- 新口径电量：逐小时 AVG × 1h
new_kwh AS (
    SELECT site_id, d, round(sum(avg_power)::numeric, 2) AS kwh
    FROM (
        SELECT c.site_id, g.d, date_trunc('hour', t.time) AS hr, avg(greatest(t.value, 0)) AS avg_power
        FROM days g CROSS JOIN chargers c
        JOIN device_telemetry t
          ON t.device_sn = c.sn AND t.metric = 'chargingPower'
         AND t.time >= g.d AND t.time < g.d + interval '1 day'
        GROUP BY c.site_id, g.d, date_trunc('hour', t.time)
    ) h
    GROUP BY site_id, d
),
-- 新口径单价：evcs_pricing 启用行；无配置行按 0
pricing AS (
    SELECT site_id, energy_price, service_price
    FROM evcs_pricing WHERE enabled = 1
)
SELECT o.site_id                                       AS 站点,
       o.d                                             AS 日期,
       o.kwh                                           AS 电量_旧SUM,
       round(o.kwh * 0.80, 2)                          AS 电费_旧,
       round(o.kwh * 0.60, 2)                          AS 服务费_旧,
       n.kwh                                           AS 电量_新AVG,
       round(n.kwh * coalesce(p.energy_price, 0), 2)   AS 电费_新,
       round(n.kwh * coalesce(p.service_price, 0), 2)  AS 服务费_新,
       CASE WHEN p.energy_price IS NULL THEN 'evcs_pricing无配置行→按0(少计)' ELSE '行级单价' END AS 定价来源
FROM old_kwh o
LEFT JOIN new_kwh n ON n.site_id = o.site_id AND n.d = o.d
LEFT JOIN pricing p ON p.site_id = o.site_id
ORDER BY o.d, o.site_id;

-- ============================= C) VPP 结算：固定价 vs 签约单价 =============================
SELECT s.signing_id                                        AS 签约,
       s.period                                            AS 周期,
       g.adjustable_kw                                     AS 可调容量,
       s.capacity_compensation                             AS 容量补偿_旧15,
       round(g.adjustable_kw * coalesce(g.capacity_price_per_kw, 15), 2) AS 容量补偿_新,
       s.energy_compensation                               AS 电量补偿_旧05,
       round(g.energy_price_per_kwh, 4)                    AS 签约电量价,
       CASE WHEN g.capacity_price_per_kw IS NULL OR g.energy_price_per_kwh IS NULL
            THEN '签约无单价→回退15/0.5(log.warn)' ELSE '签约行级单价' END AS 口径
FROM vpp_settlement s
JOIN vpp_signing g ON g.id = s.signing_id
WHERE s.period >= to_char(current_date - interval '3 month', 'YYYY-MM')
ORDER BY s.signing_id, s.period;

-- ============================= D) 投资回收：120万 vs 台账 =============================
SELECT id        AS 站点,
       name      AS 名称,
       1200000   AS 投资额_旧写死,
       initial_investment AS 投资额_新台账,
       CASE WHEN initial_investment IS NULL
            THEN '未配置→/investment 返回 null+提示语'
            ELSE '已配置' END AS 口径
FROM site WHERE deleted = 0 ORDER BY id;

-- ============================= E) 月均收益折算：×30 vs lengthOfMonth =============================
WITH rev AS (
    SELECT site_id, date_trunc('month', revenue_date)::date AS m,
           sum(total) AS month_total, count(*) AS days_with_data
    FROM revenue_daily
    WHERE revenue_date >= date_trunc('month', current_date) - interval '3 month'
    GROUP BY site_id, date_trunc('month', revenue_date)::date
),
daily_avg AS (
    SELECT site_id, m, month_total / days_with_data AS avg_per_day FROM rev
)
SELECT site_id  AS 站点,
       to_char(m, 'YYYY-MM') AS 月,
       round(avg_per_day * 30, 2)                AS 月均_乘30,
       round(avg_per_day * extract(day FROM (m + interval '1 month - 1 day')), 2) AS 月均_实际天数,
       round(avg_per_day * (extract(day FROM (m + interval '1 month - 1 day')) - 30), 2) AS 差异
FROM daily_avg ORDER BY site_id, m;
