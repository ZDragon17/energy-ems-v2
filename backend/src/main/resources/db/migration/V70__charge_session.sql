-- V70: 充电会话（charge_session）——参考 orise-charge-cloud 的「充电订单」建模
--
-- 背景（对照 orise-charge-cloud 走查）：充电桩此前只有遥测数据流（chargingPower/chargeKwh），
-- 「一次充电从插枪到拔枪」在业务上没有任何记录——桩监控页只有瞬时功率，收益里的充电量
-- 没有可对账的会话明细。orise 把一次充电建模为一等业务对象（充电订单：状态机 启动中→充电中→
-- 停止中→已结束、实时数据、分时段明细、结算汇总），本迁移引入其中最有价值的部分：
-- 以「会话」为单位记录每一次充电的全生命周期，由充电桩遥测驱动状态转移。
--
-- 会话判定（遥测驱动，与 orise 的协议层启动命令不同——我们是遥测推断口径）：
--   chargingPower > 0 → 充电中（无 open 会话则开一个）；
--   chargingPower 回 0 且持续 → 结束（结算：电量取 chargeKwh 当日累计差，费用取 evcs_pricing 单价）。
--
-- 影响范围：新增 1 表 + 2 索引，不改既有表/数据。
-- 回滚：DROP TABLE IF EXISTS charge_session;

CREATE TABLE IF NOT EXISTS charge_session (
    id           BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT       NOT NULL,
    site_id      BIGINT       NOT NULL,
    device_id    BIGINT       NOT NULL,
    device_sn    VARCHAR(64)  NOT NULL,
    -- 状态机：charging 充电中 / finished 已结束（含正常拔枪与故障停机）
    status       VARCHAR(16)  NOT NULL DEFAULT 'charging',
    start_time   TIMESTAMP    NOT NULL,
    end_time     TIMESTAMP,
    -- 开始/结束时的 chargeKwh 当日累计读数（跨日清零口径：end < start 时按 end 计）
    start_kwh    NUMERIC(12,2),
    end_kwh      NUMERIC(12,2),
    -- 会话电量（kWh）与费用（元）：结算时按 evcs_pricing 当日生效单价计
    energy_kwh   NUMERIC(12,2),
    elec_fee     NUMERIC(12,2),
    service_fee  NUMERIC(12,2),
    total_fee    NUMERIC(12,2),
    -- 停止原因：normal 正常结束 / offline 设备离线超时 / manual 人工关闭
    stop_reason  VARCHAR(16),
    create_time  TIMESTAMP    NOT NULL DEFAULT now(),
    update_time  TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_charge_session_site_time ON charge_session (site_id, start_time DESC);
CREATE INDEX IF NOT EXISTS idx_charge_session_device_open ON charge_session (device_id, status);
COMMENT ON TABLE charge_session IS '充电会话：一次充电的全生命周期（遥测驱动状态机，参考 orise 充电订单建模）';
