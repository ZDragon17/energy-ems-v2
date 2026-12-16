-- V86: 遥测摄入幂等前提（Phase 1，十维度走查维度 1/4）
--
-- 背景：TelemetryBuffer 在队列满时会丢弃帧；Phase 1 把丢弃语义改为对上游返回
-- 507 并触发重发。重发会带来"同一帧被写入两次"的风险，而 device_telemetry
-- 此前只有普通索引（V13），无唯一约束——重复帧会使日账单按增量聚合双倍计费。
--
-- 唯一键选择 (device_sn, metric, time, value)：
--   * time 是 TimescaleDB hypertable 的分区键，唯一索引必须包含它（PG/TS 硬约束）；
--   * 必须含 value：同设备同指标同时间戳允许多条"不同读数"——RevenueReconciliationIT
--     should_ignoreChargeOutsideValleyWindow 在 10:00 既有 chargeKwh=0 基础上追加
--     chargeKwh=100（峰段充电），若唯一键不含 value 会误杀该合法场景（全量 IT 实证）。
--     完全相同的 (sn, metric, time, value) 才是同一物理帧的重投，去重语义正确。
--
-- 存量去重前摇（参照 V84 教训）：历史若有完全重复行会导致建索引失败、启动不可用。
-- 先按唯一键保留一行、删除其余（用 ctid 区分），再建唯一索引。
--
-- TimescaleDB 兼容（2026-12-08 补，模拟闭环验收问题 1）：
--   compose/k8s 默认镜像 timescale/timescaledb:2.17.2-pg16 上，本迁移建唯一索引会报
--   "operation not supported on hypertables that have compression enabled"（平台退出码 1，
--   一个表都写不进）。根因：TimescaleDB 2.17 的 src/process_utility.c 在
--   TS_HYPERTABLE_HAS_COMPRESSION_ENABLED（超表开了 timescaledb.compress）时禁止
--   unique/primary 索引；而 V5/V71 已给 device_telemetry 开了压缩。
--   修复：先直接建（新版本 TimescaleDB 已放开该限制）；被拒则走
--   「解压已压缩块 → 关压缩 → 建唯一索引 → 恢复压缩设置与压缩/保留策略」。
--   关压缩会删除 segmentby/orderby 设置（tsl/src/compression/create.c:disable_compression），
--   故按 V71 的口径原样恢复；已压缩块必须先解压，否则关压缩直接报错
--   "cannot disable compression on hypertable with compressed chunks"。
--
-- 迁移加固（2026-12-08 独立复审后补，复审记录见 docs/reviews/INDEPENDENT-REVIEW-20261208-billing-v86.md）：
--   1) 异常可诊断：首次被拒的 SQLSTATE 与原文保留下来，普通路径再次失败时一并打印
--      （权限、并发 DDL 锁、重复数据都能从日志直接看出，不用猜）；原始错误仍原样抛出，
--      迁移失败时不会留下「索引没建但平台照常起」的状态。
--   2) 只有「确实是超表且确实开了压缩」才走关压缩窗口；普通 PG / 非超表 / 未开压缩
--      走普通路径重试，不再把无关的 0A000 也拖进解压大表的重量级路径。
--   3) 关压缩窗口前先暂停 device_telemetry 的后台压缩作业，避免迁移期间作业压入新块
--      导致关压缩报 "cannot disable compression on hypertable with compressed chunks"
--      而整体回滚；迁移结束（或整体回滚）时恢复原调度状态（同事务，失败即还原）。
--
-- 迁移校验和：本迁移在 2026-12-08 修改过内容（TimescaleDB 兼容 + 上述加固）。
--   已应用过旧版 V86 的库（分支自建的开发/演练库）启动会报 checksum mismatch，
--   需执行 `flyway repair` 后再启动；未应用过 V86 的库（生产基线 main 最高 V59）无影响。
--
-- 影响范围：device_telemetry 表（时序数据）；不动业务表。
-- 回滚：DROP INDEX IF EXISTS uk_telemetry_frame;（去重已删的行不可恢复，需从上游重放）

-- 1) 存量去重：完全相同的四元组只保留一行（ctid 最大）
DELETE FROM device_telemetry a
USING device_telemetry b
WHERE a.device_sn = b.device_sn
  AND a.metric = b.metric
  AND a."time" = b."time"
  AND a.value IS NOT DISTINCT FROM b.value
  AND a.ctid < b.ctid;

-- 2) 建唯一索引（Timescale hypertable 唯一索引必须含分区键 time；含 value 保留同刻多读数）
--    TimescaleDB 旧版禁止在压缩超表上建唯一索引，走「关压缩窗口」兜底。
DO $telemetry_frame_uk$
DECLARE
    has_ts BOOLEAN;
    is_hypertable BOOLEAN;
    comp_enabled BOOLEAN;
    need_direct BOOLEAN := false;
    orig_state TEXT := '';
    orig_msg TEXT := '';
    cur_state TEXT;
    cur_msg TEXT;
    v_job_id INT;
    v_sched BOOLEAN;
    v_idx INT;
    paused_jobs INT[] := ARRAY[]::INT[];
    paused_state BOOLEAN[] := ARRAY[]::BOOLEAN[];
    compressed_chunks BIGINT;
BEGIN
    -- 2a) 先直接建：TimescaleDB 新版本（本地实证 2.32）与普通 PG 走这里
    BEGIN
        CREATE UNIQUE INDEX IF NOT EXISTS uk_telemetry_frame
            ON device_telemetry(device_sn, metric, "time", value);
        RAISE NOTICE 'V86: uk_telemetry_frame 直接创建成功';
        RETURN;
    EXCEPTION WHEN feature_not_supported THEN
        GET STACKED DIAGNOSTICS cur_state = RETURNED_SQLSTATE, cur_msg = MESSAGE_TEXT;
        orig_state := cur_state;
        orig_msg := cur_msg;
        RAISE NOTICE 'V86: 直接建唯一索引被拒（SQLSTATE %，%），转入兼容分支',
            cur_state, cur_msg;
    END;

    -- 2b) 只有「确实是超表且确实开了压缩」才需要关压缩窗口；其余走普通路径重试。
    --     时段库信息只在该分支里查（普通 PG 没有 timescaledb_information）。
    SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'timescaledb') INTO has_ts;
    IF has_ts THEN
        SELECT EXISTS (SELECT 1 FROM timescaledb_information.hypertables
                       WHERE hypertable_schema = 'public' AND hypertable_name = 'device_telemetry')
        INTO is_hypertable;
        IF is_hypertable THEN
            SELECT compression_enabled INTO comp_enabled
            FROM timescaledb_information.hypertables
            WHERE hypertable_schema = 'public' AND hypertable_name = 'device_telemetry';
            need_direct := NOT COALESCE(comp_enabled, false);
        ELSE
            need_direct := true;
        END IF;
    ELSE
        need_direct := true;
    END IF;

    IF need_direct THEN
        -- 普通路径：重试一次建索引。失败则带上下文重新抛出（原始错误不被吞掉）
        BEGIN
            CREATE UNIQUE INDEX IF NOT EXISTS uk_telemetry_frame
                ON device_telemetry(device_sn, metric, "time", value);
            RAISE NOTICE 'V86: uk_telemetry_frame 在普通路径创建成功（非压缩超表）';
            RETURN;
        EXCEPTION WHEN OTHERS THEN
            GET STACKED DIAGNOSTICS cur_state = RETURNED_SQLSTATE, cur_msg = MESSAGE_TEXT;
            RAISE NOTICE 'V86: 建唯一索引失败（SQLSTATE %，%）；首次被拒为（SQLSTATE %，%）。'
                '请核对权限、并发 DDL 锁、目标库迁移历史与重复数据，修复后重跑迁移',
                cur_state, cur_msg, orig_state, orig_msg;
            RAISE;
        END;
    END IF;

    -- 2c) 压缩超表：先暂停后台压缩作业，避免迁移期间作业压入新块导致关压缩失败。
    --     暂停/恢复都在同一事务内：迁移失败回滚时作业调度状态一并还原。
    BEGIN
        FOR v_job_id, v_sched IN
            SELECT j.job_id, j.scheduled
            FROM timescaledb_information.jobs j
            WHERE j.hypertable_schema = 'public'
              AND j.hypertable_name = 'device_telemetry'
              AND j.proc_name = 'policy_compression'
        LOOP
            BEGIN
                -- alter_job 是一个带全可选参数的函数（2.17.2 实测：job_id, schedule_interval,
                -- ..., scheduled boolean, ...），scheduled 必须用命名参数传。
                PERFORM alter_job(v_job_id, scheduled => false);
                paused_jobs := paused_jobs || v_job_id;
                paused_state := paused_state || COALESCE(v_sched, true);
                RAISE NOTICE 'V86: 已暂停压缩作业 %（原 scheduled=%）', v_job_id, v_sched;
            EXCEPTION WHEN OTHERS THEN
                RAISE NOTICE 'V86: 暂停压缩作业 % 失败（不阻断迁移）: %', v_job_id, SQLERRM;
            END;
        END LOOP;
    EXCEPTION WHEN OTHERS THEN
        RAISE NOTICE 'V86: 枚举/暂停压缩作业失败（不阻断迁移）: %', SQLERRM;
    END;

    -- 解压已压缩块（关压缩要求无压缩块）
    PERFORM decompress_chunk(format('%I.%I', ch.chunk_schema, ch.chunk_name)::regclass)
    FROM timescaledb_information.chunks ch
    WHERE ch.hypertable_schema = 'public'
      AND ch.hypertable_name = 'device_telemetry'
      AND ch.is_compressed;

    ALTER TABLE device_telemetry SET (timescaledb.compress = false);

    CREATE UNIQUE INDEX IF NOT EXISTS uk_telemetry_frame
        ON device_telemetry(device_sn, metric, "time", value);

    -- 恢复压缩设置（关压缩会删掉 segmentby/orderby）与压缩/保留策略。
    -- 口径逐项对齐 V71__telemetry_lifecycle.sql:44-46（compress / segmentby / orderby）、
    -- :53（压缩策略 7 天）、:61（保留策略 90 天）。
    ALTER TABLE device_telemetry SET (
        timescaledb.compress,
        timescaledb.compress_segmentby = 'device_sn, metric',
        timescaledb.compress_orderby = 'time DESC'
    );
    BEGIN
        PERFORM add_compression_policy('device_telemetry', INTERVAL '7 days');
    EXCEPTION WHEN duplicate_object THEN
        RAISE NOTICE 'V86: 压缩策略已存在，跳过';
    END;
    BEGIN
        PERFORM add_retention_policy('device_telemetry', INTERVAL '90 days');
    EXCEPTION WHEN duplicate_object THEN
        RAISE NOTICE 'V86: 保留策略已存在，跳过';
    END;

    -- 恢复压缩作业的调度状态（与本迁移同事务：整体回滚时调度状态一并还原）
    FOR v_idx IN 1 .. COALESCE(array_length(paused_jobs, 1), 0) LOOP
        BEGIN
            PERFORM alter_job(paused_jobs[v_idx], scheduled => paused_state[v_idx]);
            RAISE NOTICE 'V86: 已恢复压缩作业 % 的调度状态', paused_jobs[v_idx];
        EXCEPTION WHEN OTHERS THEN
            RAISE NOTICE 'V86: 恢复压缩作业 % 调度状态失败: %', paused_jobs[v_idx], SQLERRM;
        END;
    END LOOP;

    SELECT count(*) INTO compressed_chunks
    FROM timescaledb_information.chunks ch
    WHERE ch.hypertable_schema = 'public'
      AND ch.hypertable_name = 'device_telemetry'
      AND ch.is_compressed;

    RAISE NOTICE 'V86: uk_telemetry_frame 已在关压缩窗口内创建，压缩设置与策略已恢复（当前压缩块 %）',
        compressed_chunks;
END
$telemetry_frame_uk$;
