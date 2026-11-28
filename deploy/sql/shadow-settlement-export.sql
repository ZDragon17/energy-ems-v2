-- Shadow settlement evidence export (run with psql variables).
--
-- Usage:
--   psql -X -v ON_ERROR_STOP=1 \
--     -v site_id=201 \
--     -v period_start=2026-06-01 \
--     -v period_end=2026-06-30 \
--     -v bill_month=2026-06 \
--     -f deploy/sql/shadow-settlement-export.sql
--
-- Output is a single JSON document. Save it into the drill evidence directory and
-- use scripts/enterprise-acceptance.py shadow-template/shadow-reconcile for the
-- approved external-side comparison.

WITH daily AS (
  SELECT to_jsonb(b.*) AS row
  FROM bill_daily b
  WHERE b.site_id = :'site_id'
    AND b.bill_date BETWEEN :'period_start'::date AND :'period_end'::date
), monthly AS (
  SELECT to_jsonb(m.*) AS row
  FROM bill_monthly m
  WHERE m.site_id = :'site_id'
    AND m.bill_month = :'bill_month'
), revenue AS (
  SELECT to_jsonb(r.*) AS row
  FROM revenue_daily r
  WHERE r.site_id = :'site_id'
    AND r.revenue_date BETWEEN :'period_start'::date AND :'period_end'::date
), charge_sessions AS (
  SELECT to_jsonb(c.*) AS row
  FROM charge_session c
  WHERE c.site_id = :'site_id'
    AND c.start_time::date <= :'period_end'::date
    AND COALESCE(c.end_time::date, c.start_time::date) >= :'period_start'::date
), ocpp_transactions AS (
  SELECT to_jsonb(t.*) AS row
  FROM ocpp_transaction t
  WHERE t.site_id = :'site_id'
    AND COALESCE(t.started_at::date, t.create_time::date) <= :'period_end'::date
    AND COALESCE(t.ended_at::date, t.update_time::date) >= :'period_start'::date
)
SELECT jsonb_pretty(jsonb_build_object(
  'schemaBaseline', (SELECT max(version) FROM flyway_schema_history WHERE success),
  'siteId', :'site_id',
  'periodStart', :'period_start',
  'periodEnd', :'period_end',
  'billMonth', :'bill_month',
  'generatedAt', now(),
  'dailyBills', (SELECT coalesce(jsonb_agg(row ORDER BY row->>'billDate'), '[]'::jsonb) FROM daily),
  'monthlyBill', (SELECT coalesce(jsonb_agg(row), '[]'::jsonb) FROM monthly),
  'revenueDaily', (SELECT coalesce(jsonb_agg(row ORDER BY row->>'revenueDate'), '[]'::jsonb) FROM revenue),
  'chargeSessions', (SELECT coalesce(jsonb_agg(row ORDER BY row->>'startTime'), '[]'::jsonb) FROM charge_sessions),
  'ocppTransactions', (SELECT coalesce(jsonb_agg(row ORDER BY row->>'startedAt'), '[]'::jsonb) FROM ocpp_transactions)
)) AS evidence;
