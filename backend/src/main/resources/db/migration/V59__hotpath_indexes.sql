-- V59: alert_record 热路径部分索引（性能走查 P2）
--
-- 背景：三处热点查询打不中仅有的 idx_alert_site(site_id,status)：
--   1) DedupNode 去重（每个阈值命中帧执行）：rule_id + device_id + status='active'
--   2) selectTimeoutActive（每 5 分钟）：status IN ('active','ack') AND recover_time IS NULL
--   3) 平台概览 COUNT：status='active'
--   （另惠及告警中心分页 tenant_id + occur_time DESC 排序）
-- alert_record 只增不减，活动集通常仅数十行——部分索引把热路径从全表扫描变为微索引命中。
--
-- 影响范围：新增 3 个部分索引（写路径每行多 3 个索引项维护，告警写入频次低可忽略）。
-- 回滚：DROP INDEX 同名即可。

CREATE INDEX IF NOT EXISTS idx_alert_rule_active
    ON alert_record (rule_id, status) WHERE status IN ('active', 'ack');

CREATE INDEX IF NOT EXISTS idx_alert_open_recover
    ON alert_record (status, occur_time) WHERE recover_time IS NULL;

CREATE INDEX IF NOT EXISTS idx_alert_tenant_occur
    ON alert_record (tenant_id, occur_time DESC);

-- bill_monthly：(site_id, bill_month) 组合索引（composition 最新账期查询/月列表排序；
-- 此前除主键外无任何索引）
CREATE INDEX IF NOT EXISTS idx_bill_monthly_site_month
    ON bill_monthly (site_id, bill_month DESC);
