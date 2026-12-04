-- Run only against a disposable database after the application has applied its migrations.
\set ON_ERROR_STOP on
CREATE EXTENSION IF NOT EXISTS pg_stat_statements;
SET TIME ZONE 'Asia/Shanghai';
BEGIN;
UPDATE sys_user SET password_changed = true WHERE username = 'admin';
INSERT INTO sys_tenant(id, name) VALUES (930001, 'Probe tenant'), (930002, 'Probe hidden tenant');
INSERT INTO site(id, tenant_id, name, type, transformer_kva)
SELECT 931000 + i, CASE WHEN i <= 10 THEN 930001 ELSE 930002 END, 'Probe site ' || i, 'factory', 250
FROM generate_series(1, 18) AS s(i);
INSERT INTO sys_user(id, tenant_id, username, password, password_changed)
SELECT 930001, 930001, 'probe-scoped', password, true FROM sys_user WHERE username = 'admin';
INSERT INTO sys_role(id, tenant_id, code, name, scope)
VALUES (930001, 930001, 'viewer', 'Probe viewer', 'TENANT');
INSERT INTO sys_user_role(user_id, role_id) VALUES (930001, 930001);
INSERT INTO user_site(user_id, site_id) VALUES (930001, 931001);
INSERT INTO tenant_module(tenant_id, module_code, module_name, enabled, expires_at, sort)
VALUES (930001, 'revenue', 'Probe revenue', 1, NULL, 1),
       (930001, 'dashboard', 'Probe dashboard', 1, NULL, 2),
       (930002, 'dashboard', 'Probe expiring', 1, '2026-01-01', 1),
       (930003, 'asset', 'Probe orphan license', 1, '2026-01-02', 1);
INSERT INTO sys_user(id, tenant_id, username, password, deleted)
VALUES (930002, 930004, 'probe-orphan-user', 'disabled-probe', 0);
INSERT INTO device_instance(id, tenant_id, site_id, product_id, sn, name, status)
SELECT 940000 + i, 930001, 931001, CASE WHEN i = 1 THEN 3 ELSE 2 END, 'PROBE-IN-' || i, 'Probe ingest ' || i, 'offline'
FROM generate_series(1, :ingest_devices) AS g(i);
INSERT INTO device_instance(tenant_id, site_id, product_id, sn, name, status)
SELECT 930002, 931011, 3, 'PROBE-LOAD-' || i, 'Probe load ' || i, CASE WHEN i % 2 = 0 THEN 'online' ELSE 'offline' END
FROM generate_series(1, :background_devices) AS g(i);
INSERT INTO device_instance(tenant_id, site_id, product_id, sn, name, status)
SELECT 930001, 931000 + i, 3, 'PROBE-BILL-' || i || '-' || m, 'Probe bill ' || i || '-' || m, 'online'
FROM generate_series(2, 10) AS g(i) CROSS JOIN generate_series(1, 2) AS meter(m);
INSERT INTO bill_daily(tenant_id, site_id, bill_date, kwh, energy_fee, total_fee, meter_scope)
SELECT 930001, 931000 + i, d, 100, 10, 10, '["PROBE-BILL-' || i || '-1","PROBE-BILL-' || i || '-2"]'
FROM generate_series(2, 8) AS g(i)
CROSS JOIN generate_series(timestamp '2026-10-01', timestamp '2026-10-31', interval '1 day') AS dates(d);
INSERT INTO bill_monthly(tenant_id, site_id, bill_month, kwh, energy_fee, demand_fee, total_fee)
VALUES (930001, 931001, '2026-09', 100, 10, 0, 10),
       (930001, 931002, '2026-09', 100, 10, 0, 10),
       (930002, 931011, '2026-09', 100, 10, 0, 10);
INSERT INTO device_telemetry(time, device_sn, metric, value, site_id)
SELECT ts, 'PROBE-BILL-' || i || '-' || m, 'activePower',
       CASE WHEN i <= 6 THEN 50
            WHEN (m = 1 AND ts BETWEEN timestamp '2026-10-02 10:00' AND timestamp '2026-10-02 10:15')
              OR (m = 2 AND ts BETWEEN timestamp '2026-10-03 10:00' AND timestamp '2026-10-03 10:15')
            THEN 100 ELSE 50 END, 931000 + i
FROM generate_series(2, 10) AS g(i)
CROSS JOIN generate_series(1, 2) AS meter(m)
CROSS JOIN generate_series(timestamp '2026-10-01', timestamp '2026-11-01', (:sample_seconds || ' seconds')::interval) AS t(ts)
WHERE i <= 6 OR (i = 7 AND m = 1) OR i = 8;
INSERT INTO alert_record(tenant_id, site_id, level, message, status, occur_time)
SELECT 930002, 931011, 'important', 'Probe alert ' || i,
       CASE WHEN i % 2 = 0 THEN 'active' ELSE 'recovered' END, timestamp '2026-10-01' + i * interval '1 second'
FROM generate_series(1, :background_devices) AS g(i);
COMMIT;
ANALYZE;
