-- =====================================================================
-- V94: 2026-11-26 正式复审架构性 DDL 补强
--      （M-02 防双计费 DB 兜底 + V90 遗留旧唯一约束的精确清理）
--
-- 基线：HEAD 39864e1 / Flyway 现最高 V93。本迁移只做 DDL 与注释，不写任何
--       业务数据 UPDATE/INSERT/DELETE，不改动 V1~V93 任何已入库迁移。
-- 幂等：全部语句可重复执行——ADD COLUMN IF NOT EXISTS、CREATE UNIQUE INDEX
--       IF NOT EXISTS、DO 块仅在「约束确实存在」时 DROP，重复执行无副作用。
--
-- 【命名约定 · 与并行 Java/XML 实现严格对齐，勿改】
--   charge_session 新列：ocpp_transaction_id BIGINT（可空）
--   列语义：存的是 ocpp_transaction.id（V91__ocpp_csms.sql:44 的 BIGSERIAL 数字
--            主键，Java 侧 Long），不是协议层字符串 transaction_id（V91:50
--            VARCHAR(64)）；后者不进该列。实现层须由 settle 取 tx.getId() 回填，
--            不得填 transactionInfo.id / tx.getTransactionId()，否则 BIGINT 列会类型错误。
--   唯一部分索引：uk_charge_session_ocpp_tx
--   索引定义：UNIQUE (tenant_id, ocpp_transaction_id)
--             WHERE ocpp_transaction_id IS NOT NULL
--   实现工程师按此写实体字段 ocppTransactionId（Long）及 Mapper XML 的 ON CONFLICT；
--   命名不一致会导致编译或运行时失败。
--   历史会话（MQTT/遥测驱动、非 OCPP 桥接）该列为 NULL，部分索引谓词不覆盖，
--   故加列不与既有数据冲突、不重建既有会话。
-- =====================================================================

-- ---------------------------------------------------------------------
-- 1) charge_session 记账来源：ocpp_transaction 数字主键（防双计费 DB 层兜底）
--    列语义：ocpp_transaction_id 存 ocpp_transaction.id（V91:44 BIGSERIAL 数字
--    主键 / Long），与协议层 transaction_id（V91:50 VARCHAR(64)）无关，后者不进该列。
--    现状：V92 只在 ocpp_transaction 侧记 charge_session_id 幂等标志；V75 的
--    唯一部分索引 idx_charge_session_device_charging 仅约束 status='charging'，
--    不覆盖 OCPP 结算写入的 STATUS_FINISHED（ChargeSessionService.java:305,317
--    直接 insert）。补 (tenant_id, ocpp_transaction_id) 唯一键后，当应用层
--    charge_session_id 标志丢失/未回填、或数据修复删除 charge_session 行而保留
--    ocpp_transaction 行时，同一数字主键的重复桥接会在索引层被拒。
--    边界：桩换协议 transactionId 重发会生成新的 ocpp_transaction 行（新数字主键），
--    本索引不拦这类协议层重复交易——那由 V91:62 的
--    UNIQUE (tenant_id, charge_point_id, transaction_id) 与应用层幂等处理。
-- ---------------------------------------------------------------------
ALTER TABLE charge_session
    ADD COLUMN IF NOT EXISTS ocpp_transaction_id BIGINT;

COMMENT ON COLUMN charge_session.ocpp_transaction_id IS
    '来源 ocpp_transaction.id（BIGSERIAL 数字主键 / Long，非协议层 transaction_id VARCHAR）；可空，非空时与 tenant_id 组成唯一键，防双计费 DB 兜底（V94）';

-- 名称/列名/约束名严格按并行实现约定，不得改动。
CREATE UNIQUE INDEX IF NOT EXISTS uk_charge_session_ocpp_tx
    ON charge_session (tenant_id, ocpp_transaction_id)
    WHERE ocpp_transaction_id IS NOT NULL;

-- ---------------------------------------------------------------------
-- 2) 精确清理 V90 遗留的旧唯一约束
--
-- V90__thing_model_versioned_points.sql:20-41 用启发式 conname LIKE 删旧约束：
--   thing_register_map : conname LIKE '%product_id%metric%'
--   sunspec_point_map  : conname LIKE '%product_id%model_id%point_name%'
-- 风险：PG 自动生成的 inline UNIQUE 约束名可能因命名截断 / 历史改名而 LIKE
--   失配 → 旧 (product_id, metric)（V10__m2_thing_model.sql:33）/
--   (product_id, model_id, point_name)（V89__sunspec_point_map.sql:22）
--   唯一约束残留，破坏「同 product 不同 version_no 可复用同一 metric / 点位」
--   的版本化语义（V90 已把唯一键升级为含 version_no）。
--
-- 本段改用 pg_constraint.conkey（约束列 attnum 数组）JOIN pg_attribute 解析出
-- 真实列名集合，按列而非按名字定位：
--   · 命中条件：列集合「包含」V90 要删的旧键列
--     （thing_register_map 含 product_id + metric；
--      sunspec_point_map 含 product_id + model_id + point_name）；
--   · 排除条件：列集合「不含 version_no」——带 version_no 的新唯一约束 /
--     唯一索引一律不动（V90 新建的是 CREATE UNIQUE INDEX，不进 pg_constraint，
--     天然不会被本段选中；此条件是双保险，确保不误删新约束）。
--   · 仅在约束确实存在时 DROP（FOR 结果为空则不执行），重复执行无副作用。
-- ---------------------------------------------------------------------
DO $$
DECLARE
    t    RECORD;
    c    RECORD;
    cols TEXT[];
BEGIN
    -- (目标表, 旧唯一键必须包含的列集合)
    FOR t IN
        SELECT * FROM (VALUES
            ('thing_register_map'::regclass, ARRAY['product_id','metric']::text[]),
            ('sunspec_point_map'::regclass,  ARRAY['product_id','model_id','point_name']::text[])
        ) AS v(relid, legacy_cols)
    LOOP
        -- 把每个唯一约束的 conkey 还原成列名数组：按列定位，不依赖 conname
        FOR c IN
            SELECT con.oid, con.conname, con.conrelid,
                   array_agg(att.attname::text ORDER BY att.attnum) AS col_names
              FROM pg_constraint con
              CROSS JOIN LATERAL unnest(con.conkey) AS k(attnum)
              JOIN pg_attribute att
                ON att.attrelid = con.conrelid AND att.attnum = k.attnum
             WHERE con.conrelid = t.relid::oid
               AND con.contype = 'u'
             GROUP BY con.oid, con.conname, con.conrelid
        LOOP
            cols := c.col_names;
            -- 仅删「含旧键列 且 不含 version_no」的唯一约束；含 version_no 的新约束不误删
            IF cols @> t.legacy_cols AND NOT ('version_no' = ANY(cols)) THEN
                EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I',
                                c.conrelid::regclass::text, c.conname);
            END IF;
        END LOOP;
    END LOOP;
END $$;

-- ---------------------------------------------------------------------
-- 3) 计费补偿有限次退避（架构复核：补偿 Job 饿死收口）
--
-- 现状：selectPendingBilling 按 id 升序 LIMIT 扫描 Ended 且 charge_session_id IS NULL，
-- 而账期锁定 / 无站点 / 事务缺失等终态记录被 bridge 跳过且绝不回填，永远留在待办集合、
-- id 最小；累计 >= 每轮配额后占满扫描窗口，后续正常 Ended 记录永远扫不到（饿死），
-- 且每分钟刷告警。本列记录补偿尝试次数：Job 每条处理后 +1，达到阈值后由
-- WHERE billing_attempts < :maxAttempts 过滤、不再自动扫描，需人工排查账期/站点数据；
-- 新记录 attempts=0 永远优先（ORDER BY billing_attempts ASC, id ASC）。
-- 幂等：ADD COLUMN IF NOT EXISTS；COMMENT ON COLUMN 可重复执行无副作用。
-- ---------------------------------------------------------------------
ALTER TABLE ocpp_transaction ADD COLUMN IF NOT EXISTS billing_attempts INT NOT NULL DEFAULT 0;

COMMENT ON COLUMN ocpp_transaction.billing_attempts IS
    'OCPP 计费补偿尝试次数；达到阈值后不再自动扫描，避免账期锁定等终态记录饿死后续事务（V94）';
