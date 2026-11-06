# 切片8：EVCS 充电桩（光储充）

> 范围：`backend/src/main/java/com/energy/evcs/**`、EVCS 相关 dashboard 端点（`DashboardController` / `DashboardQueryService` 的 `/dashboard/evcs-*` 与 `/dashboard/chargers`）、收益衔接（`revenue.calc.ChargeRevenueCalculator`、`TelemetryRevenueInputAssembler`、`RevenueService`、`BillingJobService`/`BillScheduleService`）、前端 `frontend/src/views/evcs/**`、`frontend/src/api/evcs.ts`、`frontend/src/views/admin/Sites.vue`（充电定价入口）、Flyway `V1/V2/V4/V14/V15/V20`。
> 结论概览：**EVCS 后端只有一个"站点充电定价"子模块（2 个端点、1 张表）；充电桩/充电量/充电收益全部由设备遥测（`chargingPower`/`chargeKwh`）+ `revenue_daily` 聚合实现，不存在充电站/桩/端口实体、不存在充电会话生命周期与订单结算。** 用户视角的"充电桩监控/营收/储能"三页数据均来自 `com.energy.dashboard` 的共享聚合服务。

---

## 1. 功能清单（用户视角）

| # | 功能 | 入口页面 | 后端支撑 | 说明 |
|---|---|---|---|---|
| F1 | 光储充概览 4 指标：今日营收 / 今日充电量 / 桩利用率 / 储能 SOC | `/evcs/dashboard` | `GET /api/dashboard/evcs-overview` | "今日"=最近数据日，非严格自然日 |
| F2 | 近 24 小时充电功率曲线（kW，单条线） | `/evcs/dashboard` | 同上（`hours`+`chargePower`） | 取"最近数据日"自然日 00:00–23:00 |
| F3 | 收入构成饼图（电费 / 服务费） | `/evcs/dashboard` | 同上（`items`） | 取自 `revenue_daily` 最近账单日 |
| F4 | 充电桩监控卡片：状态、当前功率、数据日充电量、最后上报距今 | `/evcs/chargers` | `GET /api/dashboard/chargers` | 30s 轮询 + SSE `telemetry.tick` 触发重拉 |
| F5 | 充电桩状态汇总（总数/充电中/空闲/离线）与实时总功率 | `/evcs/chargers` | 同上（前端派生） | 后端无 `fault` 状态，前端不展示"故障 0" |
| F6 | 光储充营收：日/月趋势图 + 明细表（日期/充电量/电费/服务费/合计） | `/evcs/revenue` | `GET /api/dashboard/evcs-revenue?mode=day\|month` | 日维度图是**功率**不是金额；明细来自 `revenue_daily` ∪ 遥测日 |
| F7 | 储能管理：SOC 仪表 + 今日充放电计划条形图（谷充/峰放，由电价时段推导） | `/evcs/storage` | `GET /api/dashboard/evcs-storage` | 无 `siteId` 参数 → 全部可见站点聚合 + 全局默认方案 |
| F8 | 储能策略下发（标准套利/需量保护/备用电源/充电优先） | `/evcs/storage` | `StrategyPanel` → `/api/devices/{id}/strategy`、`PUT /api/devices/{id}/strategy` | 与"储能"模块共用组件，非 EVCS 自有实现 |
| F9 | 站点充电定价查询（列表内联展示"电费/服务费 + 生效日期"） | `/admin/sites` | `GET /api/evcs/pricing` | 逐站点一次请求（N+1） |
| F10 | 站点充电定价设置（改价=失效旧行+插入新行，保留历史） | `/admin/sites` → 充电定价抽屉 | `PUT /api/evcs/pricing` | 仅 `SUPER_ADMIN`/`admin` |

**本切片范围内缺失的功能（无代码实现）**：充电站/充电桩/枪口档案管理；充电会话（启动→计费→停止→结算）；启动/停止充电指令下发（物模型声明了 `startCharge`/`stopCharge` 但无任何后端调用方，见 §5-C1）；异常会话（掉线/未结算/补结算）；分时电价对充电单价的联动（充电单价是站点级固定两段价，不随 TOU 时段变化）。

---

## 2. 端点清单

> 全站登录拦截：`backend/src/main/java/com/energy/common/config/SaTokenConfigure.java:55-57`（`new SaInterceptor(handler -> StpUtil.checkLogin()).addPathPatterns("/api/**")`），因此未标 `@SaCheckLogin` 的端点也强制登录。
> 租户模块校验：`backend/src/main/java/com/energy/common/config/ModuleAccessRules.java:67-69`
> ```
> any("/api/dashboard/evcs-*", "evcs"),
> any("/api/dashboard/chargers", "evcs"),
> any("/api/evcs/**", "evcs", "admin"),
> ```
> 模块目录登记：`backend/src/main/java/com/energy/system/service/ModuleCatalog.java:101-104`（`evcs`，Tier.PREMIUM）。

### E1 `GET /api/evcs/pricing?siteId=`
- 控制器：`backend/src/main/java/com/energy/evcs/controller/EvcsPricingController.java:39-43`
- 权限：全局登录（SaTokenConfigure:55）+ 模块 `evcs|admin`（ModuleAccessRules:69）+ 站点可见性 `TenantContext.assertSiteVisible(siteId)`（EvcsPricingController.java:41）；**无 `@SaCheckRole`、无 `@SaCheckPermission`**。
- 入参：`siteId: Long`，`@RequestParam` 必填，无校验注解（缺失即 Spring 400）。
- 返回：`Result<EvcsPricingVO>`，`EvcsPricingVO{siteId, energyPrice(BigDecimal), servicePrice(BigDecimal), effectiveDate(LocalDate)}`（`EvcsPricingVO.java:19-29`）；未配置时 `data=null`。
- 调用链：`EvcsPricingController.get` → `EvcsPricingService.getActive`（`EvcsPricingService.java:38-42`）→ `EvcsPricingMapper.selectOne`（BaseMapper，`EvcsPricingMapper.java:12-15`）→ `SELECT * FROM evcs_pricing WHERE site_id=? AND enabled=1`。

### E2 `PUT /api/evcs/pricing`
- 控制器：`EvcsPricingController.java:51-58`；`@OpLog(module="站点管理", action="设置充电定价")`（:51）、`@SaCheckRole({"SUPER_ADMIN","admin"}, OR)`（:52）。
- 入参 `EvcsPricingRequest`（`EvcsPricingRequest.java:19-41`）：
  | 字段 | 类型 | 校验 |
  |---|---|---|
  | siteId | Long | `@NotNull` |
  | energyPrice | BigDecimal | `@NotNull` `@DecimalMin("0")` `@DecimalMax("100")` `@Digits(integer=3, fraction=4)` |
  | servicePrice | BigDecimal | 同上 |
- 返回：`Result<EvcsPricingVO>`（保存后的当前生效行；同价重复提交返回原行）。
- 调用链：`assertSiteVisible`（:55）→ `EvcsPricingService.setPrice`（`EvcsPricingService.java:55-88`）→ ① `siteMapper.selectById` 校验站点存在（:58）→ ② `getActive`（:61）→ ③ 同价直接返回（:62-66）→ ④ `UPDATE evcs_pricing SET enabled=0, update_time=now() WHERE site_id=? AND enabled=1`（:67-73）→ ⑤ `INSERT`（:74-82）→ ⑥ `DuplicateKeyException` → `BusinessException(409)`（:83-86）。
- 事务：`@Transactional(rollbackFor = Exception.class)`（:55）。

### E3 `GET /api/dashboard/evcs-overview`
- 控制器：`backend/src/main/java/com/energy/dashboard/controller/DashboardController.java:69-72`（无 `@SaCheck*`，仅全局登录 + 模块 `evcs`）。
- 入参：无（**不接受 siteId/tenantId**）。
- 返回 `Map`：`todayRevenue, todayChargeKwh, chargerUtilPct, storageSoc(number|null), storageSocStale(bool), hours[24], chargePower[24], items[{name,value}]`（`DashboardQueryService.java:685-697`）。
- 调用链：`DashboardQueryService.evcsOverview`（:662-698）→ `revenue_daily` 最近日聚合（:665-674）→ `latestTelemetryDay("chargingPower")` + `hourlyAvg`（:676-684）→ `latestDayChargeKwh(null)`（:687 → :189-206）→ `chargerUtilPct()`（:688 → :706-723）→ `latestSoc(null)`（:689 → :159-181）。

### E4 `GET /api/dashboard/evcs-revenue?mode=day|month`
- 控制器：`DashboardController.java:83-86`；`mode` 默认 `"day"`，**非 `"month"` 的任何值都按 day 处理**，无枚举校验。
- 返回 `Map`：`list[{date,kwh,elecFee,serviceFee,total}]`、`dayLabels[24]`、`dayValues[24]`、`dayUnit("kW")`、`dayDesc`、`monthLabels[12]`、`monthValues[12]`、`dataDate`、`stale`（`DashboardQueryService.java:782-795`）。
- 调用链：`evcsRevenue`（:730-796）→ 遥测日充电量（:735-753，`chargeKwh` 按 (日,桩) `MAX` 再求和）→ `revenue_daily` 日聚合（:756-765）→ 明细并集（:767-780）→ `trailingWindow()`+`dayChargePower`/`dayLabels`（:785-787）→ `monthlyChargeRevenue`/`monthLabels`（:788-789）。

### E5 `GET /api/dashboard/evcs-storage?siteId=`
- 控制器：`DashboardController.java:94-97`；`siteId` 可选。
- 入参：`siteId: Long`（可选；前端从不传）。
- 返回：`{soc(number|null), socStale(bool), plan:[{period,chargeKw,dischargeKw}]}`（`DashboardQueryService.java:898-903`）。
- 调用链：`evcsStorage`（:881-904）→ `assertSiteVisible`（:882，null 直接放行）→ `latestTelemetryDay("chargeKwh")` + `snsByCategory("pcs", siteId)` + `hourlySum`（:884-887）→ `tariffQueryService.findEffectiveScheme(siteId==null?0L:siteId)`（:890）→ `tariff_tou_period` 查询（:892-895）→ `mergePeriods`→`appendPlanRow`→`avgRange`（:910-955）。

### E6 `GET /api/dashboard/chargers`
- 控制器：`DashboardController.java:105-108`；无入参、无分页。
- 返回 `List`：`[{id, name, status("charging"|"idle"|"offline"), powerKw(number|null), todayKwh(number|null), kwhDate("YYYY-MM-DD"), lastReportMinAgo(number|null)}]`（`DashboardQueryService.java:846-870`）。
- 调用链：`chargerList`（:808-873）→ `devicesByCategory("charger", null)`（:809 → :1047-1069，含可见站点过滤）→ `DISTINCT ON (device_sn) ... metric='chargingPower' ORDER BY device_sn, time DESC`（:817-822）→ `latestTelemetryDay("chargeKwh")` + `MAX(value) GROUP BY device_sn`（:825-841）→ 逐桩状态机（:849-857）。

---

## 3. 核心业务逻辑

### 3.1 充电定价版本化（唯一真正属于 EVCS 的写入逻辑）
1. `setPrice` 在**同一事务**内：校验站点存在 → 读当前启用行 → 若与现值完全相同则直接返回（避免历史膨胀）→ 否则把旧启用行置 `enabled=0`（`update_time=now()`）→ 插入新行（`effective_date=LocalDate.now()`、`enabled=1`）。
2. 不变式由**部分唯一索引**保证：`CREATE UNIQUE INDEX idx_evcs_pricing_site_active ON evcs_pricing(site_id) WHERE enabled = 1`（`V14__chain_closure_config.sql:59`）。并发改价时后者插入触发唯一冲突 → 捕获 `DuplicateKeyException` 转 `409` 提示重试（`EvcsPricingService.java:83-86`）。
3. 读侧两种口径并存：
   - 定价管理页/接口：按 `enabled=1` 取"当前价"（`EvcsPricingService.java:38-42`）；
   - 收益装配：按 `effective_date <= 账期日 ORDER BY effective_date DESC, id DESC LIMIT 1`（**不看 enabled**），保证补算历史日不拿今天的新价改写历史（`TelemetryRevenueInputAssembler.java:178-192`）。
4. 表结构（`V14:48-60`）：`tenant_id/site_id/energy_price NUMERIC(10,4)/service_price NUMERIC(10,4)/effective_date DATE/enabled SMALLINT/create_time/update_time`；V15 把两个时间列从 `TIMESTAMPTZ` 改回 `TIMESTAMP`（`V15__align_v14_timestamp_types.sql:11-14`）。

### 3.2 充电收入计算（收益侧状态机/算法）
1. 每日 00:40 定时任务 `BillScheduleService.generateDailyRevenues`（`BillScheduleService.java:89-99`）对**全部启用站点**跑"昨天"的日收益，经 `BillingJobService.runDailyRevenue`（`BillingJobService.java:228-233`，`billing_job` 幂等 + `lock_version` 抢占）。
2. `RevenueService.calculateDaily`（`RevenueService.java:51-84`）：`@Transactional`；先 `telemetryAssembler.assemble(siteId, date)` → `telemetryCalc.calculate(input)` → `selectOne(siteId+revenue_date)` 命中则 `deleteById` → `insert`（先删后建兜底）。
3. 装配器取数（`TelemetryRevenueInputAssembler.java:62-99`）：
   - PCS 套利电量：`chargeKwh`/`dischargeKwh` **逐拍增量** `SUM(value)`（:116-139）；
   - 充电量：充电桩 `chargingPower` **逐小时 `AVG(GREATEST(value,0))` 再求和**（等价 Σ AVG×1h，修正"30s 采样 SUM 放大 120 倍"，:148-165）；
   - 充电单价：`evcs_pricing` 按账期日取最新生效行；无行 → 电费/服务费均 0 + `log.warn`（:178-192）；
   - 峰谷价：`tariffQueryService.findEffectiveScheme` → 首个 peak/valley 段价格，缺失回退 0（:197-220）。
4. 金额：`ChargeRevenueCalculator.calculate(kwh, energyPrice, servicePrice)`（`ChargeRevenueCalculator.java:22-29`）——电费 = 单价 × kWh、服务费同理，均 `setScale(2, HALF_UP)`；合计 = 两者相加（分别取整后再加，与"合计后取整"可能差 1 分）。`RevenueBreakdown.total()` = 套利 + 需量节省(恒 0) + 电费 + 服务费（`TelemetryRevenueCalculator.java:54-57`）。

### 3.3 充电桩状态机（无会话概念，仅"读数新鲜度 + 功率符号"）
- `chargerList`（`DashboardQueryService.java:808-873`）：每桩取**最新一条** `chargingPower`；
  - 无读数，或读数时间不在 `FRESH_WINDOW = 2h`（:53, :963-966）内 → `status="offline"`、`powerKw=null`；
  - 新鲜且 `power > 0` → `charging`；`power == 0` → `idle`（:849-857）。
- 无 `fault`/`gunError`/会话态；"最后上报"= 距最新 `chargingPower` 的分钟数（:864-869），负值钳 0。
- 明细/汇总的"当日充电量"= 该桩在**最近 `chargeKwh` 数据日**的 `MAX(value)`（:825-841, :184-206），语义依赖设备"每日子夜清零"。

### 3.4 桩利用率
`chargerUtilPct` = 最近数据日内 `HAVING avg(chargingPower) > 0` 的 (桩, 小时) 组合数 ÷ (桩数 × 24) × 100（`DashboardQueryService.java:706-723`）。分母恒为 24 小时满额，分子只统计有数据的小时。

### 3.5 储能充放电计划（由电价时段推导）
`evcsStorage`：取最近 `chargeKwh` 数据日 PCS 的 `chargeKwh`/`dischargeKwh` 逐小时序列（`hourlySum`），再按生效方案的 `tariff_tou_period` 依 `start_time` 排序合并**连续同类型**时段（`mergePeriods`，:910-930）；谷段行填该时段 `chargeKwh` 小时均值、峰段行填 `dischargeKwh` 小时均值、平段行 0（:935-945）。`'24:00'` 经 pgjdbc 读为 `23:59:59.999999999` 时按 nano≠0 还原成 24 点（:917-919）。

### 3.6 事务边界小结
| 操作 | 事务 | 幂等 |
|---|---|---|
| `PUT /api/evcs/pricing` | `@Transactional(rollbackFor=Exception)`（EvcsPricingService:55） | 同价短路 + 部分唯一索引兜底（409） |
| `calculateDaily` | `@Transactional`（RevenueService:51） | **先删后插**，无并发保护（见 P2-3） |
| 定时日收益 | 由 `BillingJobService.executeIdempotent` 包裹（billing_job 唯一键 + lock_version） | 有 |
| dashboard 只读端点 | 无事务（单条 SQL/JdbcTemplate） | 天然只读 |

---

## 4. 数据流

### 4.1 前端页面 → api 文件 → controller → service → SQL → 表

| 页面 | api | 端点 | service | SQL / 表 |
|---|---|---|---|---|
| `views/evcs/EvcsDashboard.vue:49-51` | `@/api/request` 直连（**未走 `api/evcs.ts`**） | E3 `/dashboard/evcs-overview` | `DashboardQueryService.evcsOverview` | `revenue_daily`(MAX(revenue_date)+SUM(charge_fee/service_fee))、`device_telemetry`(chargingPower 逐时 AVG / chargeKwh 日 MAX)、`device_instance`+`product_template`(category='charger'/'pcs')、`hourly_telemetry_agg`(物化视图/TS 连续聚合) |
| `views/evcs/ChargerMonitor.vue:97` | 同上 + `@/api/realtime` | E6 `/dashboard/chargers` | `DashboardQueryService.chargerList` | `device_instance`、`product_template`、`device_telemetry`(chargingPower 最新值 / chargeKwh 日 MAX) |
| `views/evcs/EvcsRevenue.vue:69-71,111-114` | 同上 | E4 `/dashboard/evcs-revenue` | `DashboardQueryService.evcsRevenue` | `device_telemetry`(chargeKwh/chargingPower)、`revenue_daily`、`hourly_telemetry_agg` |
| `views/evcs/StorageMgmt.vue:47-49` | 同上 | E5 `/dashboard/evcs-storage` | `DashboardQueryService.evcsStorage` | `device_telemetry`(PCS chargeKwh/dischargeKwh/soc)、`device_instance`、`product_template`、`tariff_scheme`、`tariff_tou_period`、`hourly_telemetry_agg` |
| `views/evcs/StorageMgmt.vue:21` → `components/StrategyPanel.vue` | `@/api/device`、`@/api/product` + 原生 fetch | `GET/PUT /api/devices/{id}/strategy`、`/api/devices/products` | `ai.strategy.DeviceStrategyService` 等 | `dispatch_strategy`、`device_instance`、`product_template` |
| `views/admin/Sites.vue:175,245,277` | `api/evcs.ts:22-24` `getEvcsPricing` | E1 | `EvcsPricingService.getActive` | `evcs_pricing` |
| `views/admin/Sites.vue:297-301` | `api/evcs.ts:26-28` `setEvcsPricing` | E2 | `EvcsPricingService.setPrice` | `evcs_pricing`（UPDATE 旧行 + INSERT 新行） |
| 无前端入口（定时/接口） | — | `POST /api/revenue/daily/calculate`、每日 00:40 定时 | `RevenueService.calculateDaily` | 读 `device_telemetry`、`tariff_scheme`、`tariff_tou_period`、`evcs_pricing`；写 `revenue_daily`、`billing_job` |

补充：`revenue_daily` 另被 `DashboardQueryService.monthlyChargeRevenue`（:1012-1031，月营收）、`latestRevenueSum`（:80-92，首页今日收益）复用，因此**充电收益口径会同时出现在首页、大屏、光储充概览三处**。

### 4.2 实时/消息通道
- **MQTT（入）**：`energy/{sn}/telemetry`（`TelemetryInboundHandler.java:134-140`）→ 帧发布到 **Kafka `energy.telemetry.raw`**（`TelemetryBusConfig.java:22`、`TelemetryBusPublisher.java:38-80`）→ `TelemetryBusConsumer` → `TelemetryBuffer` 批量写 `device_telemetry`（`time` 取 `LocalDateTime.now()`，`TelemetryBuffer.java:163-166`）→ 冲刷后发布 SSE 事件 `telemetry.tick`（节流 ≥1s，`TelemetryBuffer.java:214`、`RealtimePushService.java:120`）。
- **MQTT（出）**：`energy/{sn}/command`（`MqttOutboundGateway.java:82`）——充电桩的 `startCharge`/`stopCharge` 理论上走这条通道，但**无任何后端服务调用它**（`DeviceInstanceController.java:85-86` 只是通用 `/{id}/command` 透传）。
- **SSE**：`GET /api/realtime/stream`（`RealtimeController.java:31`），事件 `connected` / `alert.fired` / `telemetry.tick` / `workorder.changed`；前端 `api/realtime.ts` 单例 + 指数退避重连。EVCS 仅 `ChargerMonitor.vue:120-122` 订阅 `telemetry.tick`。
- **Kafka**：仅 `energy.telemetry.raw` 与 EVCS 相关（遥测入湖）；无充电订单/会话 topic。

### 4.3 涉及数据库对象（本切片 1 写 + 8 读）
`evcs_pricing`（自有，写）；`device_telemetry`、`hourly_telemetry_agg`（TS 连续聚合 / PG 物化视图，`V5__timescale_or_partition.sql:69-83`）、`device_instance`、`product_template`、`site`、`revenue_daily`、`tariff_scheme`、`tariff_tou_period`（读）；`billing_job`（收益任务幂等，间接）。

---

## 5. 问题清单

### A. 结构与功能缺口

**P1-A1 充电会话/订单模型完全缺失，EVCS 只有"定价"** — `backend/src/main/java/com/energy/evcs/` 全网只有 6 个文件（controller/dto/entity/mapper/service 各一 + VO），迁移中无 `charge_session`/`charge_order`/`connector` 表（全库 grep `session|订单` 仅命中物模型属性与一条演示告警记录：`V2__seed_data.sql:69`、`V4__demo_seed.sql:378`）。
- 影响：任务预期的"启动→计费→停止→结算"生命周期、端口（枪）模型、异常会话（掉线/未结算/补结算）、每会话电表读数处理**均无实现**；收入只能由功率遥测反推，无法对账到具体订单。
- 建议：若要承接真实运营，需新增 `charge_station`/`charge_connector`/`charge_session`（含 `start_soc/end_soc/meter_start/meter_end/kwh/amount/status`）与启停服务、掉线超时结算定时任务；否则应在文档中明确"EVCS 为聚合看板，不做交易"。

**P1-A2 物模型声明 `startCharge`/`stopCharge`/`gunStatus`/`sessionKwh`，后端零消费**
- 证据：`V2__seed_data.sql:63-77`（charger 物模型：`power`/`sessionKwh`/`gunStatus` + `startCharge`/`stopCharge` + 事件 `gunError`）；`V14__chain_closure_config.sql:79-84` 追加 `chargingPower`/`chargeKwh`；全库仅 `frontend/src/utils/thingModel.ts:284-297` 引用这些名字。
- 影响：同一产品同时存在两套语义重叠的属性（`power` vs `chargingPower`、`sessionKwh` vs `chargeKwh`），`gunStatus`/`gunError` 无任何消费方 → 枪状态与故障事件永远不上屏；启停能力是"死声明"。
- 建议：删除未消费属性或补齐消费；启停需接 `MqttOutboundGateway` 并有会话记录，否则从物模型移除以免误导接入方。

**P2-A3 前端兜底物模型与数据库版本不一致**
- 证据：`frontend/src/utils/thingModel.ts:284-297`（仅 `power`/`sessionKwh`/`gunStatus`）vs `V14:79-84`（追加 `chargingPower`/`chargeKwh`）。
- 影响：接口为空/失败时展示的模型缺失实际被消费的两个指标，运维按兜底模型排查会找不到 `chargingPower`。
- 建议：兜底模型与迁移收敛到同一份定义。

### B. 数据口径 / 金额 / 一致性

**P1-B1 演示与生产首启：`evcs_pricing` 无种子数据，每日 00:40 定时任务会把充电收益写成 0，覆盖 `revenue_daily` 中的演示充电收益**
- 证据：`V14__chain_closure_config.sql:48-60` 仅建表、全库无 `INSERT INTO evcs_pricing`；`V4__demo_seed.sql:318-353` 却按写死的 0.80/0.60 回填了 `charge_fee`/`service_fee`；`TelemetryRevenueInputAssembler.java:186-190` 无定价行时电费/服务费归 0；`BillScheduleService.java:89-99` 每日对**全部启用站点**重算昨日。
- 影响：部署次日，"光储充概览 今日营收"、"光储充营收 明细"、首页营收中的充电部分整体归 0，且与演示脚本期望值（0.80/0.60）不一致；历史日与重算日口径割裂。
- 建议：`V14` 后补一条种子（各演示站点 0.80/0.60，`effective_date = '2026-01-01'`），或在装配器对"从未配置"的站点回退到默认价并显式标注。

**P1-B2 充电量口径依赖"设备每日子夜清零"，真桩（累计表码）会被严重高估**
- 证据：消费方 `DashboardQueryService.java:184-206`（`MAX(value)` 当"当日累计"）、`:744-752`（按 (日,桩) `MAX`）；生产方 `SimulatorCurveEngine.java:89-94`（跨日把 `chargeKwh` 清 0）与 `V4__demo_seed.sql:225-252`（种子按日累加）；而物模型该属性名为"**累计**充电量"（`V14:82`）。
- 影响：真桩上报生命周期累计值时，`MAX(当日)` ≈ 至今累计，充电量与充电收益按天线性膨胀；口径仅对模拟器成立。
- 建议：明确 `chargeKwh` 语义为"日累计"，在接入/物模型校验处强制；或改用差分口径（当日末值 − 当日首值，参照 `DashboardQueryService.dailySiteSeries` 的 `DELTA` 实现，:465-487）。

**P2-B3 同一"充电量"存在两条互不相同的取数口径**
- 证据：Dashboard 用 `chargeKwh` 日 `MAX` 求和（`DashboardQueryService.java:184-206, 744-752, 832-841`）；收益装配用 `chargingPower` 逐时 `AVG` 求和（`TelemetryRevenueInputAssembler.java:148-165`）。
- 影响：设备若只上报其中一个指标，会出现"有充电量无收益"或反之；两口径在采样中断的整点内会偏移（AVG×1h 高估，MAX 受复位影响低估）。明细表把二者并列展示（`kwh` 来自遥测、`elecFee` 来自 `revenue_daily`），用户按"电费/充电量"反算单价会对不上。
- 建议：收敛为单一电量来源（建议 `chargeKwh` 差分），收益计算复用同一 SQL/聚合层。

**P2-B4 `evcsOverview` 的"今日营收"与"今日充电量"取的是不同的"今日"**
- 证据：营收取 `revenue_daily` 的 `MAX(revenue_date)`（`DashboardQueryService.java:665-668`，定时任务写的是**昨天**）；充电量取 `latestTelemetryDay("chargeKwh")`（:687）。
- 影响：同一张卡片两个指标可能分属两天，KPI 组合无意义；用户无法从界面判断差异（E3 未返回 `dataDate`）。
- 建议：统一按 `latestTelemetryDay` 或统一按"最近账单日"，并把数据日期透出（前端 `EvcsDashboard.vue:45-46` 已预留 `dataDate?` 字段但后端从未返回）。

**P2-B5 `evcs-revenue` 的 `dataDate` 在 23:00–23:59 会显示成"明天"**
- 证据：`trailingWindow()` 的 `end = 今天当前整点 + 1h`（`DashboardQueryService.java:256-258`），`evcsRevenue` 用 `window.end().toLocalDate()` 作为 `dataDate`（:793）。
- 影响：23 点后前端提示"数据日期 次日"，且 `stale` 为 false 时也会如此；`EvcsRevenue.vue:101-108`（staleTip）与 `:55-61`（字段注释）都按该值展示/说明。
- 建议：`dataDate` 用 `window.end().minusSeconds(1).toLocalDate()` 或直接用遥测最大时间。

**P2-B6 营收明细包含"今天"这条不完整记录**
- 证据：`start = today.minusDays(6)`、`end = today.plusDays(1)`（`DashboardQueryService.java:732-733`），遥测部分会带出今天已产生的 `chargeKwh`，而 `revenue_daily` 今天的行要等次日 00:40 才有。
- 影响：明细最后一行"充电量 > 0 但电费/服务费 = 0、合计 = 0"，看起来像漏计。
- 建议：日模式把"今天"标为进行中或截到昨天；或对该行补 `partial=true`。

**P3-B7 金额的 2 位取整顺序**：`ChargeRevenueCalculator.java:23-27` 对电费与服务费各自 `setScale(2)` 后再相加，与"合计后取整"最多差 0.01 元；`calculate(double kwh, ...)` 以 `double` 传入电量（`BigDecimal.valueOf` 由二进制浮点构造），累计日级误差可忽略但不可审计。建议电量链路整体用 `BigDecimal`/`NUMERIC`。

**P3-B8 时区**：`effective_date = LocalDate.now()`（JVM 时钟，`EvcsPricingService.java:79`）而 `create_time/update_time = now()`（DB 时钟，`V14:56-57`、`EvcsPricingService.java:72`）；`application.yml:18` 仅统一了 Jackson 时区，JDBC URL 未显式设置 `TimeZone`（`application-dev.yml:12`）。跨 0 点改价时"生效日"与"创建时间"可能相差一天。

### C. 权限 / 安全

**P2-C1 充电定价权限点 `evcs:pricing` 已种入菜单，但后端不用它**
- 证据：`V20__menu_seed.sql:56` 定义功能权限 `evcs:pricing`（挂在菜单 32 充电桩监控下）；`EvcsPricingController.java:52` 用的是 `@SaCheckRole({"SUPER_ADMIN","admin"})`；权限数据源已具备（`system/config/StpInterfaceImpl.java:42-66` 从 `sys_role_menu → sys_menu.perm` 取权限码），但**整个后端无任何 `@SaCheckPermission` 使用点**（全库 grep 仅命中 StpInterfaceImpl 的注释）。
- 影响：细粒度授权形同虚设——任何 `admin` 角色用户无论是否被授予该权限点都可改价（改价直接影响收入）；前端也未按权限点隐藏按钮（`Sites.vue:61` 恒显示"充电定价"）。菜单里维护的 `evcs:pricing` 权限点是死配置。
- 建议：`PUT` 增加 `@SaCheckPermission("evcs:pricing")`（`admin`/`SUPER_ADMIN` 已有 `*` 通配，不受影响），前端按 `evcs:pricing` 控显隐；同时补一条全站规范，避免继续只种权限点不用。

**P3-C2 定价接口不校验站点类型**：`EvcsPricingService.setPrice` 只校验站点存在（:58），可为 `factory`/`home` 站点写入充电定价；`site.type` 在后端无任何业务消费（全库 grep `'evcs'` 仅命中 `ModuleCatalog`/`ModuleAccessRules` 的模块名）。建议对非充电站给出提示或直接拒绝。

**P3-C3 站点删除不清理定价**：`SiteServiceImpl.java:153-157` 仅 `deleteById`（软删），`evcs_pricing` 仍留有 `enabled=1` 行；站点表无外键约束。影响轻微（新站点 id 不复用），但历史定价会误导"按站点统计"的人工核查。

### D. 性能

**P1-D1 充电桩监控页被 SSE 驱动成约 1 次/秒的全量请求**
- 证据：`ChargerMonitor.vue:118-122` —— `usePolling(reload, 30_000)` **同时** 订阅 `telemetry.tick` 并在未隐藏时立即 `reload()`；`TelemetryBuffer.java:214` 注释明确"节流到 ≥1s 一次"。
- 影响：页面打开期间每用户每秒 1 次 `GET /dashboard/chargers`，后端每次执行 `DISTINCT ON` 全充电桩最新读数 + 全日 `MAX(chargeKwh)` 分组（`DashboardQueryService.java:817-841`），无缓存。10 个并发运维账号 ≈ 10 QPS 打在遥测大表上。
- 建议：SSE 触发加前端节流（≥5s）或对 `chargerList` 结果做 2–5s 服务端缓存；把两段 SQL 合成一段。

**P2-D2 定价查询 N+1（前端）**
- 证据：`Sites.vue:172-186` 对当前页每一行站点发一次 `getEvcsPricing`（`Promise.all`）。默认 20 行 = 21 个请求，且每次翻页/搜索重来。
- 影响：站点多时首屏放大 20 倍请求；任一请求失败仅该行显示"查询失败"。建议新增批量端点 `GET /api/evcs/pricing?siteIds=1,2,3` 或随站点列表一并返回。

**P2-D3 收益装配按原始表整日全扫**
- 证据：`TelemetryRevenueInputAssembler.java:156-163` 直接用 `device_telemetry` 逐时 AVG，未走 `hourly_telemetry_agg`（对照 `DashboardQueryService.hourlyAgg` 已路由聚合层，:313-350）。
- 影响：日收益补算按"站点 × 天"执行，31 天回补 = 31 次全表按充电桩 SN 过滤扫描。建议改查聚合层 + 最近 2 小时原表覆盖（复用 `hourlyAgg` 同款逻辑）。

**P3-D4 `GET /dashboard/chargers` / `evcs-revenue` 无分页**：`chargerList`（:808）返回全部充电桩；`evcsRevenue.list`（:767-780）最多 31 行（可接受）。桩数上千时 `IN (...)` 占位符与响应体都会膨胀。

**P3-D5 `addVisibleSiteParams` 把 Long 站点 ID 转成 `BigDecimal` 绑定**（`DashboardQueryService.java:1100-1106`），与 `site_id BIGINT` 比较依赖隐式 numeric 转换，索引仍可命中但类型不匹配；同文件 `devicesByCategory` 用的是 Long。建议统一为 Long。

### E. 事务 / 幂等

**P2-E1 `calculateDaily` 的"先删后插"无并发保护**
- 证据：`RevenueService.java:66-71` `selectOne` → `deleteById` → `insert`；表上有 `UNIQUE (site_id, revenue_date)`（`V1__init_schema.sql:285`），但并发两个执行者会双双 `exist=null` → 后插入者抛 `DuplicateKeyException`，未被捕获 → 500。`BillScheduleService` 走的 `billing_job` 幂等能挡定时任务，`POST /api/revenue/daily/calculate`（`RevenueController.java:41-45`）与定时任务并发时挡不住。
- 建议：改 `INSERT ... ON CONFLICT (site_id, revenue_date) DO UPDATE`，或对 `(site_id, date)` 加分布式锁/`SELECT ... FOR UPDATE`。

**P3-E2 定价 409 分支的异常处理**：`EvcsPricingService.java:81-86` 在 PG 事务已 aborted 的语句后捕获 `DuplicateKeyException` 并转 `BusinessException`——因为随后立即抛出、整体回滚，行为正确；但若将来在此分支后再执行任何 SQL 会全部失败（事务已作废），建议注释固化这一约束。

### F. 前端错误路径 / 契约

**P2-F1 契约：`evcs-overview` 未返回前端已声明的 `dataDate`**
- 证据：`EvcsDashboard.vue:37-47`（`dataDate?: string`，用于副标注）vs `DashboardQueryService.java:685-697`（无该键）。当前靠可选降级显示"按最新数据日统计"，不报错但失去精确日期；同页 `storageSocStale` 后端有返回、前端未消费（`EvcsDashboard.vue:41` 类型里也没有）。

**P2-F2 契约：`evcs-revenue` 的"日营收走势"实际是功率**
- 证据：`EvcsRevenue.vue:5` 图表标题 `日营收走势`，`:88-91` 日模式数据来自 `dayValues`（kW），`:95-99` 副标题用后端 `dayDesc` 自曝是 kW。标题与内容矛盾，用户会把功率误读为营收。

**P2-F3 `EvcsRevenue.loadDetails` 每次翻页都重拉整份营收数据**
- 证据：`EvcsRevenue.vue:111-118` 在 loader 里重新 `GET /dashboard/evcs-revenue` 后自行 `slice` 分页，与 `usePageData` 的同名请求（:69-71）并行重复。
- 影响：一次切页 2 个请求、数据量大时浪费；且两者竞态时表格与图表可能来自不同时刻。建议明细改由后端分页或复用同一份缓存。

**P3-F4 `onSavePricing` 只有 `try/finally` 没有 `catch`**（`Sites.vue:290-309`）：接口失败时由 axios 拦截器统一 toast，但组件自身无失败态，`FormDrawer` 的 loading 复位后抽屉仍开、用户看不到"未保存"的明确提示；`onSave`（:229-240）同样问题。建议显式 `catch` 并保持抽屉打开。

**P3-F5 储能管理页无轮询且过期文案与实现不一致**
- `StorageMgmt.vue:47-49` 只有 `usePageData` 首载 + 手动 retry，无 `usePolling`，页面标题却是"SOC 监视"；`StorageMgmt.vue:9-11` 提示"当前展示 0% 非真实 SOC"，而 `:85` 的 formatter 在 stale 时显示"数据过旧"、进度弧透明——用户看到的是"数据过旧"，文案描述的"0%"并不存在。

**P3-F6 充电桩状态判定窗口 2h 与 30s 上报频率不匹配**（`DashboardQueryService.java:53, 963-966`）：桩停止上报后最长 2 小时仍显示 `charging` 并展示陈旧功率（`ChargerMonitor.vue:42-44` 用"当前功率"标签）。建议对 charger 用更短窗口（如 5 分钟）或按 `chargingPower` 采样周期 × N 计算。

**P3-F7 桩利用率分母固定 24h**（`DashboardQueryService.java:716-722`）：最近数据日若只有部分小时有遥测（如 10:00 起才有数据），利用率上限被压到 10/24；`sns.size()` 含当日无任何数据的桩，同样稀释分子。建议分母用"有数据的桩小时数"，或界面注明口径。

**P3-F8 `evcs-storage` 站点作用域混用**：`snsByCategory("pcs", siteId)` 传 null 时聚合**全部可见站点**（`DashboardQueryService.java:885`），而方案取 `findEffectiveScheme(0L)` 即全局默认方案（:890）；前端从不传 `siteId`（`StorageMgmt.vue:47-49`）。多站租户会看到"多站 PCS 实测功率"套进"单套默认电价时段"，计划图不代表任一站点。`mergePeriods` 也假定时段已按 `start_time` 升序且不重叠（:915-928），重叠/错序时段会产生重复或负长度行（`avgRange` `to<=from` 返回 0，不出错但静默失真）。

---

## 附：前后端契约核对表（本切片）

| 端点 | 前端声明 | 后端实际 | 结论 |
|---|---|---|---|
| `GET /evcs/pricing` | `EvcsPricing{siteId,energyPrice,servicePrice,effectiveDate}`（`api/evcs.ts:4-12`） | `EvcsPricingVO` 同 4 字段（`EvcsPricingVO.java:19-29`） | 一致；`null` 已按"未配置"处理 |
| `PUT /evcs/pricing` | `EvcsPricingForm{siteId,energyPrice,servicePrice}`（`api/evcs.ts:15-19`） | `EvcsPricingRequest` 同 3 字段 + 校验 | 一致（前端 `:precision="4"`/`:max="100"` 与后端 `@Digits(3,4)`/`@DecimalMax(100)` 对齐） |
| `/dashboard/evcs-overview` | `{todayRevenue,todayChargeKwh,chargerUtilPct,storageSoc,hours,chargePower,items,dataDate?}`（`EvcsDashboard.vue:37-47`） | 多 `storageSocStale`，少 `dataDate` | 不一致（P2-F1，均降级可用） |
| `/dashboard/evcs-revenue` | `{list,dayLabels,dayValues,dayUnit?,dayDesc?,dataDate?,stale?,monthLabels,monthValues}`（`EvcsRevenue.vue:50-64`） | 全字段返回 | 一致；但 `date` 为字符串、`kwh/elecFee/serviceFee/total` 为 double（前端 `fmtMoney/fmtNum` 兼容） |
| `/dashboard/evcs-storage` | `{soc,socStale?,plan[{period,chargeKw,dischargeKw}]}`（`StorageMgmt.vue:40-45`） | 同 | 一致 |
| `/dashboard/chargers` | `{id,name,status,powerKw,todayKwh?,kwhDate?,lastReportMinAgo?}`（`ChargerMonitor.vue:77-87`） | 同（`kwhDate` 恒有值，即使当日无数据） | 一致；`status` 后端只出 `charging/idle/offline`，前端已按此不展示 `fault`（`ChargerMonitor.vue:132-136`） |

---

## 建议优先修复顺序

1. **P1-B1**（补 `evcs_pricing` 种子 + 无价回退策略）——否则部署次日演示数据整体归 0。
2. **P1-D1**（SSE 触发节流 + 服务端短缓存）——上线即放大到遥测大表。
3. **P1-B2**（`chargeKwh` 语义定死为日累计或改差分）——决定充电收益是否正确。
4. **P1-A1/A2**（会话与启停：补实现或明确不承诺）。
5. **P2-C1**（`evcs:pricing` 权限点落地）。
6. 其余 P2/P3 按 §5 分项处理。
