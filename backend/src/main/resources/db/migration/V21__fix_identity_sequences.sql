-- V21: 修复种子表序列滞后（存量 Bug）
-- 根因：V2/V4 等种子迁移用显式 ID 插入（sys_user id=1/200/201、sys_role id=1 等），
-- BIGSERIAL 序列仍停在 1。任何经 API 的新建（角色/用户/站点…）都会撞
-- duplicate key violates unique constraint "xxx_pkey"（Key (id)=(1)）。
-- V20 已对 sys_menu 单独 setval；此处对全库所有 identity/serial 表统一校准：
--   last_value = max(id)（存在数据时），否则保持 1。
-- 幂等：重复执行结果一致。

DO $$
DECLARE
    r RECORD;
    max_id BIGINT;
BEGIN
    FOR r IN
        SELECT
            n.nspname AS schema_name,
            c.relname AS table_name,
            a.attname AS col_name,
            pg_get_serial_sequence(format('%I.%I', n.nspname, c.relname), a.attname) AS seq_name
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        JOIN pg_attribute a ON a.attrelid = c.oid AND a.attidentity IN ('a', 'd')
        WHERE c.relkind = 'r' AND n.nspname = 'public'
    LOOP
        EXECUTE format('SELECT COALESCE(MAX(%I), 0) FROM %I.%I', r.col_name, r.schema_name, r.table_name) INTO max_id;
        IF max_id > 0 THEN
            EXECUTE format('SELECT setval(%L, %s, true)', r.seq_name, max_id);
        END IF;
    END LOOP;
END $$;
