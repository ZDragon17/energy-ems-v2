DO $$
DECLARE
    r RECORD;
BEGIN
    FOR r IN 
        SELECT table_name, column_name 
        FROM information_schema.columns 
        WHERE table_schema = 'public' 
        AND data_type = 'timestamp with time zone'
        AND column_name IN ('create_time', 'update_time', 'last_heartbeat')
    LOOP
        EXECUTE format('ALTER TABLE %I ALTER COLUMN %I TYPE TIMESTAMP WITHOUT TIME ZONE USING %I AT TIME ZONE ''Asia/Shanghai''', r.table_name, r.column_name, r.column_name);
    END LOOP;
END
$$;
