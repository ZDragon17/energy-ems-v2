-- =====================================================================
-- 日账单溯源（docs/plan-bill-traceability.md，2026-11-02 用户确认）
--   1. bill_daily 记录费率快照 / 计费任务 / 轮次 / 触发人 / 生成时间
--   2. 重算不再物理删除旧账单：旧行置 superseded，唯一性只约束 active 行
--   3. 校正 tariff_scheme 序列（V2 种子显式插 id=1 未 setval，首次新建方案主键冲突）
-- 存量行：snapshot_id / job_id / generated_* 为 NULL，表示迁移前生成、不可溯源，不回填。
-- 生产执行：唯一索引改 CREATE UNIQUE INDEX CONCURRENTLY（须拆出事务，见 platform-ops）。
-- 回滚脚本见 docs/plan-bill-traceability.md 第 3 节。
-- =====================================================================

ALTER TABLE bill_daily
    ADD COLUMN snapshot_id  BIGINT,
    ADD COLUMN job_id       VARCHAR(128),
    ADD COLUMN bill_version INT         NOT NULL DEFAULT 1,
    ADD COLUMN status       VARCHAR(16) NOT NULL DEFAULT 'active',  -- active / superseded
    ADD COLUMN generated_by BIGINT,                                 -- 定时任务为 NULL
    ADD COLUMN generated_at TIMESTAMP;

ALTER TABLE bill_daily DROP CONSTRAINT IF EXISTS bill_daily_site_id_bill_date_key;
CREATE UNIQUE INDEX uk_bill_daily_active ON bill_daily (site_id, bill_date) WHERE status = 'active';

SELECT setval(pg_get_serial_sequence('tariff_scheme', 'id'), (SELECT GREATEST(MAX(id), 1) FROM tariff_scheme));
