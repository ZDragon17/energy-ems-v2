-- V56: 全库 serial 序列校准（修复 V21 空转 + 全新环境主键冲突）
--
-- 背景：V21 的游标条件 attidentity IN ('a','d') 只命中 IDENTITY 列，而全库建表
-- 全部用 BIGSERIAL（serial 列 attidentity=''），循环体一次都不执行——序列校准从未生效。
-- 后果（全新环境按序执行 V1..V55 后）：V2 等迁移显式插入固定 id 的种子行
-- （如 product_template id=1..4、sys_white_label id=1）后序列仍停在 1，
-- 首次经 API 自增插入即 duplicate key。已部署环境因历史写入顺序未踩中或已自愈，
-- 但全新环境必现。
--
-- 影响范围：全部带 serial 序列的表的 nextval 起点（只影响后续自增，不改任何数据行）。
-- 回滚：无需回滚；setval 幂等可重跑。
--
-- 口径：max(id)=0（空表）→ setval(seq, 1, false)（下一值 1）；
--       max(id)>0          → setval(seq, max, true)（下一值 max+1）。
-- 大表（如 device_telemetry）的 max(id) 走主键索引极值扫描，一次性迁移可接受。

DO $$
DECLARE
    r RECORD;
    max_id BIGINT;
BEGIN
    FOR r IN
        SELECT DISTINCT
            tn.nspname  AS table_schema,
            tbl.relname AS table_name,
            attr.attname AS id_column,
            sn.nspname  AS seq_schema,
            seq.relname AS seq_name
        FROM pg_class seq
        JOIN pg_namespace sn ON sn.oid = seq.relnamespace
        JOIN pg_depend dep ON dep.objid = seq.oid AND dep.deptype = 'a'
        JOIN pg_class tbl ON tbl.oid = dep.refobjid
        JOIN pg_namespace tn ON tn.oid = tbl.relnamespace
        JOIN pg_attribute attr ON attr.attrelid = tbl.oid AND attr.attnum = dep.refobjsubid
        WHERE seq.relkind = 'S'
    LOOP
        EXECUTE format('SELECT COALESCE(max(%I), 0) FROM %I.%I',
                       r.id_column, r.table_schema, r.table_name) INTO max_id;
        IF max_id = 0 THEN
            EXECUTE format('SELECT setval(%L, 1, false)',
                           r.seq_schema || '.' || r.seq_name);
        ELSE
            EXECUTE format('SELECT setval(%L, %s, true)',
                           r.seq_schema || '.' || r.seq_name, max_id);
        END IF;
    END LOOP;
END $$;
