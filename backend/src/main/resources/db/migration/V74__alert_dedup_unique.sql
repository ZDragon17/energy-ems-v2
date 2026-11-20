-- V74: 告警去重数据库兜底（横向扩展批次 §1）
-- 1) alert_record 增 recover_reason 列（停报/人工/自动恢复的机器可读原因）
-- 2) (rule_id, device_id) 活跃窗口部分唯一索引：同一规则+设备至多一条 active/ack
--    配合 NotifyNode 的 INSERT ... ON CONFLICT DO NOTHING 使用
-- 3) 存量去重：按保留规则 (status='ack') DESC, ack_time NULLS LAST, id ASC 取第一条，
--    其余置 recovered（dedup-merge）；不合并字段、零物理删除——引用不悬空，保留行不动

-- 1. 新列
ALTER TABLE alert_record ADD COLUMN IF NOT EXISTS recover_reason VARCHAR(64);
COMMENT ON COLUMN alert_record.recover_reason IS '恢复原因：timeout=停报超时 / manual=人工 / value=值回落 / dedup-merge=存量去重合并';

-- 2. 存量去重：同 (rule_id, device_id) 在窗口内多条时，保留优先级最高的一条，其余置 recovered
WITH ranked AS (
    SELECT id,
           ROW_NUMBER() OVER (
               PARTITION BY rule_id, device_id
               ORDER BY (status = 'ack') DESC, ack_time NULLS LAST, id ASC
           ) AS rn
    FROM alert_record
    WHERE status IN ('active', 'ack')
      AND rule_id IS NOT NULL
      AND device_id IS NOT NULL
)
UPDATE alert_record r
SET status = 'recovered',
    recover_time = now(),
    recover_reason = 'dedup-merge'
FROM ranked
WHERE ranked.id = r.id
  AND ranked.rn > 1;

-- 3. 部分唯一索引（dev/测试走事务内；生产手册另见 docs/HORIZONTAL-SCALE-PLAN.md §9）
--    谓词必须与 NotifyNode 的 ON CONFLICT (rule_id, device_id) WHERE status IN ('active','ack')
--    完全一致（含 NOT NULL 冗余项会导致 PG 拒绝唯一性推断）；rule_id/device_id 上的
--    NOT NULL 语义由列可空性+插入路径保证（两键 null 时索引行不参与去重，见 §4 口径）。
--    先 DROP 同名索引（F4）：清退生产环境曾按旧手册手工 CONCURRENTLY 建过但失败的
--    INVALID 残留——IF NOT EXISTS 会把 INVALID 残留当作已存在静默跳过，导致
--    insertOnConflictSkip 的 ON CONFLICT 推断目标缺失而每次插入报错。
DROP INDEX IF EXISTS idx_alert_active_dedup;
CREATE UNIQUE INDEX IF NOT EXISTS idx_alert_active_dedup
    ON alert_record (rule_id, device_id)
    WHERE status IN ('active', 'ack');
