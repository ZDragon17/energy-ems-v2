# 16 资金链路第二遍（独立复算）

> 范围：billing / tariff / revenue / vpp settlement / evcs pricing / dashboard·report 金额聚合 / carbon 因子。
> 方法：先读切片 05/06/07/08 提取待验结论，再逐行重读计算代码独立复算（非照抄）；所有结论带 `path:line` 证据。
> 与切片 05/06/07/08 冲突处的裁定见 §8。

## 1. 核查范围与方法

- 实读文件：`TariffQueryService`、`TouTariffEngine`、`TariffPeriod`、`SteppedTariffEngine`、`DemandCalculator`、`TelemetryTariffComputeServiceImpl`（billing 端 @Primary 计费实现）、`BillDailyService`、`BillMonthlyService`、`TariffSnapshotService`、`BillingJobService`、`BillScheduleService`、`ManualMeterService`、`TelemetryRevenueInputAssembler`、`TelemetryRevenueCalculator`/`ArbitrageCalculator`/`ChargeRevenueCalculator`、`RevenueService`、`VppSigningService`、`VppDispatchService`、`VppSettlementService`、`CarbonService`、`DemandService`、`DashboardQueryService`（金额相关分支）、`BillingController.composition`、物模型迁移 V2/V14/V37、`V14` evcs_pricing DDL。
- 未实读（引用切片证据）：`TenantContext` 可见性实现、前端 `fmtMoney`、Flyway V7/V19 索引细节、SimulatorCurveEngine 清零逻辑。

## 2. 逐项复算（公式 vs 代码）

### 2.1 电价时段切分（TOU）
| 公式/口径 | 代码 | 一致？ |
|---|---|---|
| 时段 [start,end) 同日；end≤start 判跨天 | `TariffPeriod.java:25-35`（`end.isAfter(start)` 分三支；零长不含） | ✅ |
| 区间电量按**区间起点时刻**命中时段 | `TouTariffEngine.java:36,64-72` + `TelemetryTariffComputeServiceImpl.java:178-179`（桶 h 标 `LocalTime.of(h,0)`） | ✅，但见 §2.2 归属延迟 |
| 电费 = Σ price×kwh（BigDecimal），末端单次 HALF_UP 2 位 | `TouTariffEngine.java:43,54` | ✅ 无逐桶重复取整 |
| 未命中时段计 0 仅 warn | `TouTariffEngine.java:50-53`、`TariffQueryService.java:162-170` | ✅ |
| 种子 `end_time='24:00'`（TIME 列）| V1:175 + V2:90；pgjdbc 特判读为 LocalTime.MAX（dashboard `DashboardQueryService.java:917-919` 注释实证 nano≠0 还原 24 点） | ⚠️ `warnCoverageGaps` 该段 Duration=299min → 合计 1439<1440，**每次计费恒发误警**（`TariffQueryService.java:163-168`，切片 05 P2-5 成立）；实际电价缺口仅 1ns，金额影响≈0 |
| 跨零点时段 | 引擎支持（`TariffPeriod.java:33-34`），种子/前端不支持录入 | ✅（切片 05 契约项 2） |

### 2.2 电量聚合
| 口径 | 代码 | 一致/问题 |
|---|---|---|
| 电表 importKwh 累计表码、分设备逐小时差分，首读为基线 | `TelemetryTariffComputeServiceImpl.java:139-182,199-252` | ✅ 基线法自洽；负增量钳 0（:228） |
| **增量归属 = 读数所在桶 h（本桶末−上桶末）** | :222-234 | ⚠️ **系统性约 1h 迟归**：[h−1,h) 消耗记入桶 h，TOU 边界小时（08→09、12→14、19 点）按错误电价计费，见 §7 新 P1-2 |
| 次日 00:00 读数（闭区间 `time <= dayStart+1`，:149）差值记 hour23 | :240-242 | ✅ 但**末读距 24:00 远时，中间整段全归 hour23 单一桶**（TOU 归集失真，新 P2） |
| 无次日 00:00 读数：(末读−首读)/桶跨度×剩余小时 估算，全记末桶 | :243-249 | ⚠️ 跨度内**中间无读数**时按整段平均外推（估算偏低→漏计，方向少计），可接受但需注明 |
| 需量 = 当日 MAX(activePower) 瞬时 | `queryMaxMetric:261-277`（`time>=start AND time<end` 右开，与电量闭区间不一致，切片 05 P3-12 成立） | ⚠️ 非 15min 滑差（切片 05 P2-3 成立） |
| PCS chargeKwh/dischargeKwh 全天 **SUM(逐拍)** | `TelemetryRevenueInputAssembler.java:123-127` | ❌ 物模型为**累计表码**（V14:69-70 "累计充电量/累计放电量"；V37:1-4 报表已改 DELTA 留证）→ 切片 06 P0-1 **成立**，见 §5 |
| 充电桩 chargeKwh 日 MAX（"当日累计清零"假设） | `DashboardQueryService.java:189-206,744-752,832-841` | ⚠️ 真桩生命周期累计表码时日 MAX≈至今累计，逐日线性膨胀（切片 08 P1-B2 成立） |
| 充电量 = chargingPower 逐时 AVG×1h | `TelemetryRevenueInputAssembler.java:148-165` | ✅ kW→kWh 量纲正确（30s 采样时间加权），与上条 MAX 口径**并存**（切片 08 P2-B3 成立） |
| 报表/排行 DELTA = 窗口 MAX−MIN（GREATEST(…,0)） | `DashboardQueryService.java:646-654,467-486`；V37 | ✅ 单调表码下与计费差分等价（计费另钳负/估算尾段，窗口口径略异） |

### 2.3 需量电费（★ 本轮新发现，公式与实现不一致）
- 文档公式（`DemandCalculator.java:11`）："需量电费 = **当月最大需量**(kW) × 需量单价(**元/kW·月**)"。
- 实际实现：`BillDailyService.java:82` 每日 `demandFee = 当日max(activePower) × demandPrice`，`demandPrice` 取快照/`tariff_demand`（月价 38，V2:95）或兜底 38（`TelemetryTariffComputeServiceImpl.java:104-114`）；`BillMonthlyService.java:79` 月账单 = **逐日 demandFee 求和**。
- 即月需量费 ≈ Σ_日(日最大需量×38) ≈ **30 × 月最大需量 × 38**。公式（月计一次）与实现（日计 30 次）不一致 → **P0 级 30 倍多计**（切片 05 漏报，见 §8）。
- 且 demandFee 与计费模式无关（tou/stepped 方案也计；无 `tariff_demand` 配置静默回退 38，切片 05 P2-4 成立并叠加放大）。

### 2.4 容量/服务费（VPP 结算）
- 容量补偿 = adjustableKw × 单价（HALF_UP 2，`VppSettlementService.java:94-96`）：**整月全额，不校验 period 与签约期交集**（:58-67 仅格式校验）→ 切片 07 P1-2 成立；签约期 3 天也按整月计。
- 电量补偿 = Σ(reductionKw×hours)×单价（:100-112）：`hours` 无正/上限校验（`VppDispatchService.java:65`、`DispatchRequest.java:34` 仅 @NotNull）→ 切片 07 P1-4 成立（hours=−2 反向冲减、0 静默零补偿）。
- `adjustableKw` 无正校验（`SigningRequest.java:18` 无注解、`VppSigningService.java:30-32` 仅判空）→ 切片 07 P1-3 成立（负容量→负结算）。
- 单价兜底 15/0.5（:29-33,77-92）带 priceSource 落库（V18）✅；唯一索引锁死错误结算无冲正路径 ✅（切片 07 P1-2）。
- 结算与 revenue/billing 零衔接（grep 双向为空，切片 07 P2-10 成立，本轮未逐行重验 grep，采信）。

### 2.5 结算单价（evcs pricing）
- 写：失效旧行(enabled=0)+插新行，部分唯一索引 `WHERE enabled=1` 兜底 409（`EvcsPricingService.java:55-88`、V14:59）✅。
- 读（收益）：`effective_date<=账期日 ORDER BY effective_date DESC,id DESC LIMIT 1` **不看 enabled**（`TelemetryRevenueInputAssembler.java:178-192`）→ 历史补算口径正确 ✅；无行=电费/服务费 0（:186-190）→ 切片 08 P1-B1（无种子→部署次日 00:40 把充电收益覆写为 0）成立（grep 全库无 `INSERT INTO evcs_pricing`，本轮确认）。
- 峰谷价取**首个** peak/valley 段（:197-220，id 升序）→ 多峰/谷段时忽略后续段，与计费"逐桶命中"口径不同（套利系统性偏高，切片 06 P1-2 成立）。

### 2.6 碳排因子
- 生效因子 = 本租户+全国+electricity+enabled，year DESC LIMIT 1，缺省兜底 0.5366（`CarbonService.java:57-75`，V32 种子）✅。
- 购电 = bill_daily(peak+flat+valley, active)（:91-99）− 光伏 dailyYield MAX（:100-108）→ `purchase=max(0, grid−pv)`，emission=purchase×factor，日 setScale(2)、tCO₂=kg/1000 scale4（:114-136）✅ 量纲正确（kg 级、吨 4 位）。
- ⚠️ **光伏扣减依赖计量点假设**：若 importKwh 表在并网点（PCC），其读数已扣除光伏自用，再减 PV 为**双重扣减**→排放系统性偏低（方向：少报）；物模型/代码均未声明计量点。本轮新发现（P2，见 §7）。
- 因子写端点（POST/PUT/DELETE `/factors`）无角色注解（`CarbonController.java:47-61`）→ 切片 06 P1-1 成立。
- 窗口 366 天上限（:86-88）✅；start>end 不报错返回空（:114 循环不执行）✅（切片 06 P3-9）。

### 2.7 收益构成与聚合
- `composition`（`BillingController.java:119-150`）= 最新月账单账期 bill_monthly(energyFee+demandFee) + 同月 revenue_daily.serviceFee。三项来自**两套引擎**（账单 vs 收益），合计与月走势 `revenueMonthly`（`DashboardQueryService.java:612-621`，Σrevenue_daily.total）对不上 → 切片 06 P2-4 成立。
- 命名包装：bill_monthly.energyFee（客户电度电费）被标为"套利收益"（:146）→ 语义错配（切片 05 契约 5、P3）。
- `overview.todayRevenue` = MAX(revenue_date) 的 Σtotal（:80-92）→ 受 2.2/§5 PCS SUM 缺陷污染（首页/移动端同源）。
- 投资回收月均 = Σtotal/天数×当月天数（`RevenueService.java:130-140`）含代收 chargeFee → 回本月数被低估（切片 06 P2-2 成立）；`YearMonth.now().lengthOfMonth()` 对历史均值用当月天数（2/30/31 月误差 ≤3%）。
- `evcsOverview.todayRevenue` 只含 charge_fee+service_fee（:665-687），与 overview.todayRevenue（含套利）不同口径 ✅（切片 08 已述）。

## 3. 单位与量纲审计

| 量 | 公式期望 | 代码实际 | 判定 |
|---|---|---|---|
| 电度电费 | Σ(元/kWh × kWh) | BigDecimal 全链路、末端 2 位 HALF_UP | ✅ |
| 需量电费 | 月计一次(元/kW·月×kW) | **日计 30 次**（§2.3） | ❌ P0 |
| 充电电费/服务费 | 元/kWh×kWh，各 2 位 | 分项 setScale 后相加（`ChargeRevenueCalculator.java:23-27`），与"合计先取整"≤0.01 差 | ⚠️ P3（切片 08 P3-B7 成立） |
| 套利 | 价差×电量 | 正负钳 0（`ArbitrageCalculator.java:29-31`），只增不减 | ⚠️ P3（切片 06 P3-11 成立） |
| 充电量 kW→kWh | AVG(power)×1h | `AVG(GREATEST(value,0))` 逐时求和 | ✅（负值不计声明在 :144-146） |
| 小时桶 | 整点对齐 | `date_trunc('hour')` / `LocalTime.of(h,0)` | ✅ |
| 日窗口 | [00:00,24:00] | 电量含次日 00:00 闭区间（:149）；需量右开（:271-274）；收益装配 `[start,end)`（:63-64） | ⚠️ 三处不一致（跨 24:00 整点的需量读数不入当日、电量入当日） |
| 月窗口 | 自然月 | `YearMonth` 起止（`BillMonthlyService.java:55-56`）✅；VPP period=YearMonth 缺省 JVM 当月（切片 07 P2-11 成立） |
| 碳排 | kgCO₂ = kWh×kgCO₂/kWh | NUMERIC(10,6) 因子×BigDecimal，日 2 位/总吨 4 位 | ✅ |
| 取整模式 | — | 全 HALF_UP；仅 `InvestmentCalculator.paybackMonths` 内部 double+Math.ceil（展示层） | ✅ |
| 时区 | 显式 | JVM 默认（无 application*.yml timezone；TIMESTAMPTZ 列 vs LocalDateTime 参数） | ⚠️ P2（切片 05 P2-6 成立，影响金额归属日） |

## 4. 跨模块同一量对比（口径差异与金额方向）

| 量 | 口径 A | 口径 B | 差异/影响方向 |
|---|---|---|---|
| 日充电量 | 收益：chargingPower AVG×1h（assembler:148-165） | 看板/桩卡：charger chargeKwh 日 MAX（:189-206,:832-841）；evcs-revenue 明细同 B（:744-752） | 同一日两数不可互验；明细 kwh 与 elecFee 分属 A/B 两源，反推单价对不上（切片 08 P2-B3） |
| PCS 充/放电量 | 收益：逐拍 SUM（P0 缺陷，§2.2） | 曲线：逐时 SUM（"小时增量"注释，:291-293） | 真设备下 B 也偏大（小时累计求和），且 B 只进曲线不进金额；A 进金额 |
| "今日收益" | overview：Σtotal@MAX(revenue_date)（:80-92） | evcs 概览：charge_fee+service_fee（:665-687） | 两者差 arbitrage+demandSave；同屏不同义（evcs 概览今日又取遥测日，与收益日可差 1 天，切片 08 P2-B4） |
| "月度收益" | 月走势 Σrevenue_daily.total（:612-621） | composition：bill_monthly(energy+demand)+serviceFee | 两套引擎，饼≠柱（切片 06 P2-4）；demand 项还含 §2.3 的 30× 放大 |
| 购电 | carbon：bill_daily kwh−PV（:91-108） | billing：importKwh 差分 | 若表在 PCC，carbon 双重扣 PV 偏低（§2.6） |
| VPP 补偿 | vpp_settlement 独立 | revenue_daily 无 vpp 列（V1:275-286） | 统计孤岛，收益总表漏计 VPP 收入（方向：少报 VPP 收入） |
| 需量 kW | 账单：MAX 瞬时（queryMaxMetric） | demand 页：只有费用无 kW 列（`DemandService.java:59-74`） | 展示/计费脱节（切片 07 §3.4 一致） |

## 5. 切片 P0/P1 复核结论（读原始行号）

| 切片条目 | 复核 | 依据 |
|---|---|---|
| 06 P0-1 PCS 累计表码 SUM 放大套利 | **成立（维持 P0）** | assembler:123-127 `SUM(value)`；V14:69-70 "累计充电量"；V37:2-3 自证已修报表同病 |
| 06 P1-1 因子写无角色 | 成立 | `CarbonController.java:47-61` 无注解 |
| 06 P1-2 套利全天谷充峰放、不切 TOU | 成立 | assembler:97-98 全天→valley/peak 字段；:197-220 取首段 |
| 07 P1-1 E6/E8 IDOR | 成立 | `VppDispatchService.java:80-81`、`VppSettlementService.java:149-150` signingId 非空分支无 assertSiteVisible |
| 07 P1-2 结算期间不受签约期约束+整月全额+不可撤销 | 成立 | `VppSettlementService.java:58-67,94-96` + V13 唯一索引、无冲正端点 |
| 07 P1-3 adjustableKw 负值→负结算 | 成立 | `SigningRequest.java:18`、`VppSigningService.java:30-32` 无正校验 |
| 07 P1-4 hours 无范围校验 | 成立 | `VppDispatchService.java:65`、`DispatchRequest.java:34` |
| 05 P1-1~8（site=0 篡改、负 TOU 价、demand 死路、月账单绕锁、账期锁无入口、手工抄表无守卫、静默兜底价、时段重叠无校验） | 除 P1-1/P1-5 未逐行重验外**成立**；P1-2 本轮实读确认（`TouPeriodRequest.java:29-30` 仅 @NotNull）；P1-4 确认（`BillingJobService.java:246-251` runMonthlyBill 无 isLocked；`BillMonthlyService.java:133` 直调 generate）；P1-5 确认（grep 全仓仅 `BillingJobService:60` 消费 isLocked，create/transition 无调用方） | — |
| 05 P0"无" | **推翻** | 见 §7 新 P0-1（需量 30× 量纲错） |
| 08 P1-B1 evcs_pricing 无种子 | 成立 | 本轮 grep 全迁移目录无 `INSERT INTO evcs_pricing` |
| 08 P1-B2 chargeKwh 日 MAX 依赖"每日子夜清零" | 成立 | :184-206 注释自述"chargeKwh 为当日累计"；物模型 V14:82 "累计充电量" |
| 08 P1-D1 SSE≈1QPS | 成立（性能，非金额） | ChargerMonitor.vue:118-122 + TelemetryBuffer 节流≥1s（未重读前端，采信） |

## 6. 若上生产：哪些数字会错、错多少量级

1. **需量电费 30× 放大**（P0）：500kW 稳定负载站点，正确月需量费=500×38=19,000 元；现实现 30×19,000=**570,000 元/月**（3 个数量级内 30 倍）。未配 tariff_demand 的站点同样每天按 38 元兜底计，方向**多收客户**；月账单/构成卡/需量分析页同步放大。
2. **PCS 累计表码 → 套利虚高 2~4 个数量级**：30s 上报、日累计约 500kWh 的真 PCS，逐拍 SUM≈数千~数万次读数×累计值≈10^4~10^5 kWh/日 → 套利 10^4~10^5 元/日 vs 实际百~千元/日；污染 `revenue_daily.total`→首页今日收益、月走势、移动端合计、投资回本月数（回本被**低估**）。
3. **TOU 边界 1h 迟归**：深圳种子 09:00 平→峰边界，300kW 负荷：300kWh×(1.05−0.65)=**120 元/天 ≈ 3,600 元/月** 误计费（边界小时方向 ±，峰/谷边界叠加更多）。
4. **时区漂移（JVM=UTC 部署）**：日切整体偏移 8h，09:00 峰段消耗记到 01:00 谷桶：单价 1.05→0.30，**该小时电费低估约 71%**；跨天账全错。
5. **VPP**：hours=−2 的调度→电量补偿为负冲减容量费（单签约 −100 元级）；adjustableKw=−100→容量补偿 −1,500 元/月（负结算，方向**倒贴**）；签约期 3 天按整月计容量补偿（多付 ~30 倍月内差）。
6. **负 TOU 单价**（可录入）：price×kwh 出负电费，账单 total 可为负，方向**倒贴**（数量级=全额电量×|价|）。
7. **evcs_pricing 无种子**：部署次日 00:40 起充电电费/服务费恒 0（正确应为 kWh×0.80/0.60 级），方向**少计**；历史日（演示种子回填 0.80/0.60）与重算日口径割裂。
8. **碳排（PCC 计量时）**：购电双重扣 PV，排放偏低最高 ≈ PV/(购电+PV)（光伏占比 40% 时偏低 40%），方向**少报**。

## 7. 问题清单

### P0
1. **[新] 需量电费"月价日计"量纲错，月账单需求侧放大 ~30 倍**：公式声明月计（`DemandCalculator.java:11`），实现每日 `日MAX(activePower)×38元/kW·月`（`BillDailyService.java:77-84`），月单求和（`BillMonthlyService.java:76-84`）。无 `tariff_demand` 配置时 38 兜底静默叠加（`TelemetryTariffComputeServiceImpl.java:104-114`），**所有按 site=0 默认方案计费站点自动多计 30×**。方向：多收客户。修复：需量费月计一次（月账单按当月 MAX 需量），或日单按 单价/当月天数 分摊；并加 price_source。
2. **[维持 06 P0-1] PCS 套利电量按累计表码逐拍 SUM，真设备放大 2~4 个数量级**（`TelemetryRevenueInputAssembler.java:123-127` vs V14:69-70 物模型），污染 revenue_daily 全链路。修复：改 DELTA（当日 MAX−MIN，参照 :467-486 与 V37）。

### P1
1. **[维持 05 P1-1/2/4/5/6/8]** site=0 全局价可被租户 admin 篡改、TOU 负单价、月账单补跑绕账期锁、账期锁状态机无入口、手工抄表无站点守卫、时段重叠无校验+命中顺序不确定（本轮实读 TouPeriodRequest:29-30、BillingJobService:246-251、ManualMeterService:30-42 再确认）。
2. **[新] TOU 增量 1h 迟归：[h−1,h) 消耗按桶 h 电价计费**（`TelemetryTariffComputeServiceImpl.java:222-234` 注释"归属读数时间所在桶"），边界小时系统性误计费（§6.3 量化 3,600 元/月 级）。属已声明口径，但声明口径本身与"消耗实际所属时段"不符，且类注释"已修正一小时偏移"仅修了末桶恒 0。修复：按消耗中点时刻命中时段，或声明接受该口径并出对账。
3. **[维持 06 P1-2] 套利不按 TOU 切分、全天谷充峰放 + 首段取价**（assembler:97-98,197-220），方向**多计收益**。
4. **[维持 07 P1-2/3/4] VPP 结算期间不校验签约期 + 整月全额容量 + 不可撤销；adjustableKw/hours 无正校验**（`VppSettlementService.java:58-67,94-96`、`VppSigningService.java:30-32`、`VppDispatchService.java:65`），负值可产生负金额/冲减。
5. **[维持 07 P1-1] E6/E8 按 signingId 越站/越租户读**（`VppDispatchService.java:80-81`、`VppSettlementService.java:149-150`）。
6. **[维持 06 P1-1] 碳排因子写接口无角色，任意登录用户改全租户碳排**。
7. **[维持 08 P1-B2] 充电量 chargeKwh 日 MAX 依赖"每日子夜清零"，真桩生命周期累计表码时逐日线性膨胀**（:184-206）。

### P2
1. 尾段电量全归 hour23/末桶：endReading 与末读差距远时（:240-242）、外推估算（:243-249）→ TOU 归集失真、估算偏低少计。
2. 时区依赖 JVM 默认（TIMESTAMPTZ 列 + LocalDateTime 参数，无全局 TZ），§6.4。
3. 碳排购电−PV 双重扣减风险（计量点未声明，§6.8）。
4. 时段缺口/无阶梯/无价 38 兜底等静默 0/漏计仅 log（`TariffQueryService.java:162-170`、`steppedResult:114-119`、assembler :186-190），账单无 price_source 标记。
5. 收益构成三引擎混拼（composition：账单×2 项+收益×1 项，§2.7）；命名"套利收益"实为电度电费（`BillingController.java:146`）。
6. 同名 chargeKwh 三套口径（逐拍 SUM/逐时 SUM/日 MAX，§4 表）；revenue_monthly 与 composition 不可互验。
7. 投资回收月均含代收 chargeFee（`RevenueService.java:130-140`），回本月数低估。
8. demand 模式方案计费死路（`TariffQueryService.java:88-89,107-108`，维持 05 P1-3——本轮定级：选该模式后全部账单任务 failed，维持 P1 亦可，归并 P1 列）。
9. `warnCoverageGaps` 对 24:00 种子恒误警（`TariffQueryService.java:163-168`，维持 05 P2-5）。
10. 月账单物理删旧单无冲正链（`BillMonthlyService.java:91-96`，维持 05 P2-8）；runMonthlyBill 补跑绕账期锁（并入 P1）。
11. `revenue-monthly` year 无校验（`DashboardController.java:44-48`，维持 06 P2-6）。

### P3
1. 充电电费/服务费分项取整后相加（`ChargeRevenueCalculator.java:23-27`）与合计先取整 ≤0.01 元差。
2. 套利负值钳 0 只增不减（`ArbitrageCalculator.java:29-31`）。
3. `mergePeriods` 对任何 nano≠0 的 end_time 一律还原 24 点（`DashboardQueryService.java:918`）：录入 23:59:30 类末端会被错当 24:00（仅计划图，非金额）。
4. 需量窗口右开 vs 电量闭区间不一致（`TelemetryTariffComputeServiceImpl.java:149,271-274`，维持 05 P3-12）。
5. 手工抄表 kwh 无符号校验（`ManualMeterService.java:31-33`）；periodType/mode 无白名单（维持 05 P2-1/P2-9）。
6. 多 max 型需量价取 `get(0)`/`LIMIT 1` 无 ORDER BY（`TariffSnapshotService.java:235-236`、`TelemetryTariffComputeServiceImpl.java:108-110`，维持 05 P3-11）。

## 8. 与切片报告冲突处的裁定

| 冲突 | 裁定 | 依据 |
|---|---|---|
| 05 称"P0 无、需量问题仅 P2" vs 本轮 P0-1 | **本轮对**：需量月价日计是量纲级错误，月单 30× 放大，P2 定级过低 | `DemandCalculator.java:11` 公式 vs `BillDailyService.java:82` 实现；`BillMonthlyService.java:79` 求和 |
| 06 P0-1 定级 | **维持 P0 成立** | V14:69-70 物模型 + V37 留证 |
| 05 P1-3 demand 死路 vs 本轮 §7-P2-8 | 归并：维持 **P1**（整链路 failed 级） | `TariffQueryService.java:88-89` |
| 08 P2-B3 两口径"可容忍" vs 本轮 | 本轮升**P1**（真桩下 MAX 口径使充电收益随天数线性膨胀，已入 §7 P1-7） | 物模型"累计充电量"+:184-206 |
| 07 结算"无冲正" vs V18 三列溯源 | 不冲突：溯源列≠冲正路径；唯一索引锁死仍成立 | `VppSettlementService.java:69-75` + V13 |

## 9. 未核查项说明

- 前端 `fmtMoney`/移动端求和、SSE 节流实现（性能类）未逐行重读，采信切片 08 证据。
- `TenantContext.assertSiteVisible` 实现细节、Flyway V7/V13/V19 索引定义未重读（切片 05 已带行号，本轮仅复核消费侧）。
- `SimulatorCurveEngine` 日清零逻辑未重读（P1-B2 的"仅对模拟器成立"依据，采信切片 08）。
- 金额聚合 SQL 的索引/性能（除切片 08 P1-D1/P2-D3）不在金额正确性范围，未覆盖。
