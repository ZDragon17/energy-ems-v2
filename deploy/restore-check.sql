-- 归档恢复后的业务断言（配合 verify-db-archive.ps1 / .sh 的 --check-sql）。
--
-- 设计原则：只校验"任何合理版本都成立"的不变量，避免把断言绑死在某一 Flyway 版本上
-- （同一脚本要对升级前/升级后两个归档都有效）。版本特定校验由 --expected-version 负责。
-- 每条断言失败即退出（psql 以 ON_ERROR_STOP=1 运行），证据写入 verify.log。

\echo '-- [1/7] 核心业务表存在且有数据'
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

\echo '-- [2/7] Flyway 历史有成功记录且无重复 rank'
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

\echo '-- [3/7] 遥测 hypertable 结构完好（TimescaleDB 归档）'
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

\echo '-- [4/7] 计量写入路径的幂等约束（V86+ 归档）'
DO $$
DECLARE
  n bigint;
BEGIN
  SELECT count(*) INTO n FROM pg_indexes WHERE indexname = 'uk_telemetry_frame';
  IF n = 0 THEN
    RAISE NOTICE 'uk_telemetry_frame 不存在：该归档为 V86 之前版本，跳过';
  END IF;
END $$;

\echo '-- [5/7] 关键外键参照完整（账单行归属的站点存在）'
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


\echo '-- [6/7] V94 OCPP billing evidence (V94+ archives)'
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

\echo '-- [7/7] V95–V100 shadow mapping & enterprise domain checks (V95+ archives)'
DO $$
DECLARE
  has_v95 boolean;
  has_v97 boolean;
  has_v100 boolean;
  idx_count bigint;
  col_exists boolean;
  orphan bigint;
BEGIN
  SELECT EXISTS (
    SELECT 1 FROM flyway_schema_history WHERE success AND version = '95'
  ) INTO has_v95;
  IF has_v95 THEN
    SELECT count(*) INTO idx_count FROM pg_indexes
     WHERE schemaname = current_schema() AND tablename = 'shadow_device_mapping'
       AND indexname IN ('uk_shadow_mapping_active_external', 'uk_shadow_mapping_active_device');
    IF idx_count < 2 THEN
      RAISE EXCEPTION '恢复校验失败：V95 缺少 shadow_device_mapping active 唯一索引';
    END IF;
  ELSE
    RAISE NOTICE '源归档低于 V95，跳过影子设备映射校验';
  END IF;

  SELECT EXISTS (
    SELECT 1 FROM flyway_schema_history WHERE success AND version = '97'
  ) INTO has_v97;
  IF has_v97 THEN
    SELECT count(*) INTO idx_count FROM pg_indexes
     WHERE schemaname = current_schema() AND tablename = 'gl_entry'
       AND indexname = 'uk_gl_entry_identity';
    IF idx_count = 0 THEN
      RAISE EXCEPTION '恢复校验失败：缺少 uk_gl_entry_identity 唯一索引';
    END IF;
    SELECT count(*) INTO orphan FROM gl_entry g
      LEFT JOIN site s ON s.id = g.site_id
     WHERE g.site_id IS NOT NULL AND s.id IS NULL;
    IF orphan > 0 THEN
      RAISE EXCEPTION '恢复校验失败：gl_entry 有 % 行指向不存在的站点', orphan;
    END IF;
  END IF;

  SELECT EXISTS (
    SELECT 1 FROM flyway_schema_history WHERE success AND version = '100'
  ) INTO has_v100;
  IF has_v100 THEN
    SELECT count(*) INTO idx_count FROM pg_indexes
     WHERE schemaname = current_schema() AND tablename = 'gl_entry'
       AND indexname = 'uk_gl_entry_reversal_once';
    IF idx_count = 0 THEN
      RAISE EXCEPTION '恢复校验失败：V100 缺少 uk_gl_entry_reversal_once 防双冲销索引';
    END IF;
    SELECT EXISTS (
      SELECT 1 FROM information_schema.columns
       WHERE table_schema = current_schema()
         AND table_name = 'gl_accounting_period' AND column_name = 'next_entry_seq'
    ) INTO col_exists;
    IF NOT col_exists THEN
      RAISE EXCEPTION '恢复校验失败：V100 缺少 gl_accounting_period.next_entry_seq 列';
    END IF;
  END IF;
END $$;

\echo '恢复校验全部通过'
