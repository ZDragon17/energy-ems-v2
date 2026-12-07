-- V100: 企业领域能力引擎并发与事务安全加固。
--
-- 1) gl_accounting_period 增加单调凭证序号列 next_entry_seq，替代无锁 COUNT(*)+1，
--    在锁账期行后原子递增，消除并发过账撞凭证号与按行计数偏差。
-- 2) gl_entry 增加红字冲销部分唯一索引 uk_gl_entry_reversal_once，
--    从数据库层兜底同一原凭证行不可被并发二次冲销。
--
-- 回填按账期取原凭证号的最大数字后缀，只抬升序号。旧版按已有分录行数取号，
-- 多行凭证会留下空号，例如 000001 / 000003 / 000005，凭证数量并非最大编号。

ALTER TABLE gl_accounting_period
    ADD COLUMN IF NOT EXISTS next_entry_seq BIGINT NOT NULL DEFAULT 0;

-- 在回填取快照前锁住分录写入，并持锁到唯一索引建成。
LOCK TABLE gl_entry IN SHARE ROW EXCLUSIVE MODE;

WITH max_seq AS (
    SELECT tenant_id,
           site_id,
           period,
           MAX(SUBSTRING(entry_no FROM '[0-9]+$')::bigint) AS max_seq
      FROM gl_entry
     WHERE reversal_of IS NULL
       AND entry_no ~ '[0-9]+$'
     GROUP BY tenant_id, site_id, period
)
UPDATE gl_accounting_period p
   SET next_entry_seq = max_seq.max_seq
  FROM max_seq
 WHERE p.tenant_id = max_seq.tenant_id
   AND p.site_id = max_seq.site_id
   AND p.period = max_seq.period
   AND p.next_entry_seq < max_seq.max_seq;

DO $$
DECLARE
    duplicate_key RECORD;
BEGIN
    SELECT tenant_id, site_id, reversal_of, line_no, COUNT(*) AS copies
      INTO duplicate_key
      FROM gl_entry
     WHERE reversal_of IS NOT NULL
     GROUP BY tenant_id, site_id, reversal_of, line_no
    HAVING COUNT(*) > 1
     ORDER BY tenant_id, site_id, reversal_of, line_no
     LIMIT 1;
    IF FOUND THEN
        RAISE EXCEPTION USING
            ERRCODE = '23514',
            MESSAGE = format('V100 preflight: duplicate ledger reversals (tenant_id=%s, site_id=%s, reversal_of=%s, line_no=%s, copies=%s)',
                duplicate_key.tenant_id, duplicate_key.site_id, duplicate_key.reversal_of,
                duplicate_key.line_no, duplicate_key.copies),
            HINT = 'Reconcile the duplicate reversal vouchers with Finance before retrying V100. No rows were removed.';
    END IF;
END;
$$;

CREATE UNIQUE INDEX IF NOT EXISTS uk_gl_entry_reversal_once
    ON gl_entry (tenant_id, site_id, reversal_of, line_no)
    WHERE reversal_of IS NOT NULL;

COMMENT ON COLUMN gl_accounting_period.next_entry_seq IS
    '账期内凭证单调序号（V100）：FOR UPDATE 锁账期行后递增生成 GL-yyyy-MM-NNNNNN';
