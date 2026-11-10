-- V60: 设备命令 ACK 闭环（G2-A 批准契约：CONTRACT-CHANGES-PROPOSAL-2026-11-06.md）
--
-- device_command_log 增量加列（全部可空，旧行保持 NULL，不伪造历史值）：
--   request_id    服务端生成的命令请求ID（小写hex 16..32）；旧日志 NULL。
--                 非 NULL 唯一索引：同请求ID不可重复落库。
--   target_sn     实际下发 topic 的 SN 快照；ACK 按此快照 + topicSN 匹配回执，
--                 防止「发后改 SN」改变回执归属；旧行 NULL 不参与 ACK 匹配。
--   sent_time     MQTT 发布确认时刻（发布成功才写；旧行 NULL）。
--   deadline_time 创建时间 + timeoutMs；超时扫描的判定依据；旧行 NULL 不参与
--                 自动超时/批量改状态（历史 pending 结果未知，只展示）。
--   ack_time      设备 ACK 服务器接收时刻；仅设备回执到达时写。
--   error_code    失败细因（VARCHAR 64）：PUBLISH_FAILED/ACK_TIMEOUT/GATEWAY_UNAVAILABLE
--                 为平台保留码，设备回执不可伪造；设备侧缺省 DEVICE_ERROR。
--   error_message 失败诊断文本（VARCHAR 256），不参与状态判断。
--
-- 影响范围：ADD COLUMN 均为无默认值可空列（PG 只改元数据，不重写表）；
-- 两个索引：唯一部分索引 + 扫描部分索引（仅 pending 且 request_id 非空的少数行）。
-- 回滚：见 docs/audit/repair-ack-result-2026-11-06.md（本迁移生产未执行，
-- 本地业务库不执行，仅隔离测试用 Zonky 临时 PG 执行）。

ALTER TABLE device_command_log
    ADD COLUMN request_id    VARCHAR(32),
    ADD COLUMN target_sn     VARCHAR(128),
    ADD COLUMN sent_time     TIMESTAMPTZ,
    ADD COLUMN deadline_time TIMESTAMPTZ,
    ADD COLUMN ack_time      TIMESTAMPTZ,
    ADD COLUMN error_code    VARCHAR(64),
    ADD COLUMN error_message VARCHAR(256);

-- 命令请求ID唯一（历史 NULL 行不受约束）
CREATE UNIQUE INDEX IF NOT EXISTS uq_command_log_request_id
    ON device_command_log (request_id) WHERE request_id IS NOT NULL;

-- 超时扫描热路径：pending 且带请求ID的行极少（在途命令），部分索引避免全表扫
CREATE INDEX IF NOT EXISTS idx_command_log_pending_scan
    ON device_command_log (result, deadline_time)
    WHERE result = 'pending' AND request_id IS NOT NULL;
