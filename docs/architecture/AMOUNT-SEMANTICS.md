# 金额与电量口径表（单一真相源）

> 十维度走查 Phase 3.2：同一个"电量/金额"在项目里有 5 种算法，各有"不可比"声明散落在注释、账本、页脚。
> 本文集中声明，避免新工程师困惑"为什么这些字段加起来不等"。任何口径变更须同步本表。

## 总原则

**金额正确性是因果链的终点，建立在计量溯源之上：物理帧 → 已落库遥测 → 日账 → 月账 → 收益/VPP。**
链路最前端采用有界缓冲。队列满时保留已入队帧，HTTP 回 507 由发送方重试，MQTT 直连和 Kafka 保留待入队帧重试。HTTP 拒收按站点计日留存（`telemetry_drop_log`），当月有拒收记录的账期**拒绝封账**。
所以本文所有口径的前提都是"该时段无丢弃帧"。

## 五种口径

| 口径 | 所在模块 | 输入 | 算法 | 守卫/红线 | 与其他口径的关系 |
|---|---|---|---|---|---|
| **账单电费** | billing / tariff | `device_telemetry` 的 `importKwh` 逐时增量 | 逐时增量 × 费率快照（tou/stepped/demand），日初/日末读数封口，相邻间隔 ≤60min | 计量不完整/无生效费率/账期锁定 → 422；缺日/重复/零电量拒出月账 | **权威口径**，其他口径都对照它 |
| **峰谷套利收益** | revenue | 快照 TOU 时段内的充放电增量 | 谷充成本、峰放收入，**只认窗口内增量**（峰段充电不计谷价成本） | "宁可少计"：多表站点未配置进线表时基线=实际，节省=0 | 与账单取价同源（TariffQueryService.touPeriods），但按窗口过滤而非全天套价 |
| **需量节省** | revenue / demand | 15 分钟窗口的逐表最大需量 | 逐表求和（不加山同桶混池平均），与月需量计费同口径 | 多表未配置进线表时恒 0（宁少计） | 对照 `bill_monthly.demand_fee`（正式月需量费） |
| **VPP 结算** | vpp | 签约容量/电量单价 + 调度记录 | 容量×单价 + 电量结算，指纹更正幂等（requestId + inputFingerprint），版本链 current/superseded | 409 当月未完守卫；解约拒绝未来预约 | **与套利/需量可能对同一物理放电各记一次**（X-04，无边界声明）；不得简单相加 |
| **报表/看板电量** | report / dashboard | 小时桶近似 或 全表 MAX−MIN | 小时桶差分（报表）、全表差分求和（看板 energyRanking） | 页脚声明"与账单不可比" | **结构性不等于账单**：换表/分表/断数场景必不一致；看板用全部 meter，账单只认 meter_scope 进线表 |

## 常见误用

1. ❌ 把 `bill_daily.demand_fee` 当正式需量费——日账单 F1 口径该字段恒 0；正式值在 `bill_monthly`。
2. ❌ 把 VPP 补偿 + 套利 + 需量节省直接相加得"总收益"——三者可能对同一物理放电重复记账。
3. ❌ 用看板 `energyRanking` 的电量核对账单——它用全部电表 MAX−MIN，账单用进线表严格区间分配。
4. ❌ 用报表 DELTA 列对账——小时桶近似与账单严格区间分配结构性不等。

## 幂等与封账红线（Phase 1 新增）

- 遥测落库唯一键：`uk_telemetry_frame(device_sn, metric, time, value)`（V86）。
  含 value 是因为同刻同指标允许多条不同读数（如峰段追加充电）；完全相同的重发帧才去重。
- 丢弃事件：`telemetry_drop_log(site_id, drop_date, dropped)`（V87），按站点计日 UPSERT。
- 封账：`BillingPeriodService.lockMonth` 查当月丢弃数，>0 抛 409。
- 反证测试：`TelemetryIngestIntegrityIT`（幂等 + 封账守卫）、`MeteringInvariantGuardTest`（源码级不变量）。
