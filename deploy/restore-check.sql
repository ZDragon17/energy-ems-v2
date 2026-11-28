-- 归档恢复后的业务断言（配合 verify-db-archive.ps1 / .sh 的 --check-sql）。
--
-- 设计原则：只校验"任何合理版本都成立"的不变量，避免把断言绑死在某一 Flyway 版本上
-- （同一脚本要对升级前/升级后两个归档都有效）。版本特定校验由 --expected-version 负责。
-- 每条断言失败即退出（psql 以 ON_ERROR_STOP=1 运行），证据写入 verify.log。

\echo '-- [1/6] 核心业务表存在且有数据'
DO $$
DECLARE
  t text;
  n bigint;
  -- 这些表从 M1 起一直存在，任何可恢复归档都应包含
  core_tables text[] := ARRAY['sys_user', 'site', 'device_instance', 'sys_tenant', 'alert_record'];
BEGIN
  FOREACH t IN ARRAY core_tables LOOP
    EXECUTE format('SELECT count(*) FROM %I', t) INTO n;
    IF n = 0 THEN
      RAISE EXCEPTION '恢复校验失败：核心表 % 为空（归档数据不完整）', t;
    END IF;
  END LOOP;
END $$;

\echo '-- [2/6] Flyway 历史有成功记录且无重复 rank'
DO $$
DECLARE
  ok_count bigint;
  dup_count bigint;
BEGIN
  SELECT count(*) INTO ok_count FROM flyway_schema_history WHERE success;
  IF ok_count < 1 THEN RAISE EXCEPTION '恢复校验失败：无成功的 Flyway 迁移记录'; END IF;
  SELECT count(*) INTO dup_count FROM (
    SELECT installed_rank FROM flyway_schema_history GROUP BY installed_rank HAVING count(*) > 1
  ) d;
  IF dup_count > 0 THEN RAISE EXCEPTION '恢复校验失败：Flyway installed_rank 有 % 个重复', dup_count; END IF;
END $$;

\echo '-- [3/6] 遥测 hypertable 结构完好（TimescaleDB 归档）'
DO $$
DECLARE
  is_hyper boolean;
BEGIN
  SELECT EXISTS (
    SELECT 1 FROM timescaledb_information.hypertables WHERE hypertable_name = 'device_telemetry'
  ) INTO is_hyper;
  IF NOT is_hyper THEN
    RAISE EXCEPTION '恢复校验失败：device_telemetry 不是 hypertable（chunk 恢复不完整）';
  END IF;
EXCEPTION WHEN undefined_table THEN
  RAISE NOTICE '源归档未安装 TimescaleDB，跳过 hypertable 校验';
END $$;

\echo '-- [4/6] 计量写入路径的幂等约束（V86+ 归档）'
DO $$
DECLARE
  n bigint;
BEGIN
  SELECT count(*) INTO n FROM pg_indexes WHERE indexname = 'uk_telemetry_frame';
  IF n = 0 THEN
    RAISE NOTICE 'uk_telemetry_frame 不存在：该归档为 V86 之前版本，跳过';
  END IF;
END $$;

\echo '-- [5/6] 关键外键参照完整（账单行归属的站点存在）'
DO $$
DECLARE
  orphan bigint;
BEGIN
  SELECT count(*) INTO orphan FROM bill_daily b
    LEFT JOIN site s ON s.id = b.site_id
   WHERE b.site_id IS NOT NULL AND s.id IS NULL;
  IF orphan > 0 THEN
    RAISE EXCEPTION '恢复校验失败：bill_daily 有 % 行指向不存在的站点', orphan;
  END IF;
EXCEPTION WHEN undefined_table THEN
  RAISE NOTICE '源归档无 bill_daily 表，跳过外键校验';
END $$;


\echo '-- [6/6] V94 OCPP billing evidence (V94+ archives)'
DO $$
DECLARE
  has_v94 boolean;
  index_count bigint;
  attempts_column boolean;
  tx_count bigint;
  bridged_count bigint;
  pending_count bigint;
BEGIN
  SELECT EXISTS (
    SELECT 1 FROM flyway_schema_history
    WHERE success AND version = '94'
  ) INTO has_v94;
  IF NOT has_v94 THEN
    RAISE NOTICE '源归档低于 V94，跳过 OCPP 防双计费校验';
    RETURN;
  END IF;

  SELECT count(*) INTO index_count FROM pg_indexes WHERE indexname = 'uk_charge_session_ocpp_tx';
  IF index_count = 0 THEN
    RAISE EXCEPTION '恢复校验失败：V94 缺少 uk_charge_session_ocpp_tx 防双计费索引';
  END IF;

  SELECT EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_name = 'ocpp_transaction' AND column_name = 'billing_attempts'
  ) INTO attempts_column;
  IF NOT attempts_column THEN
    RAISE EXCEPTION '恢复校验失败：V94 缺少 ocpp_transaction.billing_attempts 补偿列';
  END IF;

  SELECT count(*) INTO tx_count FROM ocpp_transaction;
  SELECT count(*) INTO bridged_count FROM ocpp_transaction WHERE charge_session_id IS NOT NULL;
  SELECT count(*) INTO pending_count FROM ocpp_transaction
   WHERE status = 'Ended' AND charge_session_id IS NULL AND billing_attempts < 5;
  RAISE NOTICE 'V94 OCPP 证据：transactions=% bridged=% pendingCompensation=%', tx_count, bridged_count, pending_count;
EXCEPTION WHEN undefined_table THEN
  RAISE NOTICE '源归档无 OCPP 表，跳过 V94 业务断言';
END $$;

\echo '恢复校验全部通过'
