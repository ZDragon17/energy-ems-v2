# 切片6：收益/结算/碳排 走查报告

> 范围：`backend com/energy/revenue/**`、`com/energy/carbon/**`；前端 `views/revenue/**`、`views/carbon/**`、`views/energy/**`、收益相关 `views/admin/**`、`api/revenue.ts`、`api/dailyRevenue.ts`、`api/investment.ts`、`api/carbon.ts`；Flyway V18、V32 及相关迁移；移动端收益页。资金链路（收益计算→落库→聚合→导出→投资回收）逐行审。

---

## 1) 功能清单（用户视角）

| # | 功能 | 说明 |
|---|------|------|
| 1 | 收益总览（月收益走势） | revenue_daily 按年逐月 SUM(total) 柱状图 |
| 2 | 收益构成分解 | /billing/composition：最新月账单期电度电费/需量电费+当期服务费 饼图+明细卡 |
| 3 | 导出月度报表 | /billing/export/monthly EasyExcel 导出月账单 xlsx |
| 4 | 投资回收分析 | 逐站点：初始投资（site.initial_investment）、月均收益（revenue_daily 均值×当月天数）、回本月数 |
| 5 | 日收益明细 | 分页查询 revenue_daily（站点/日期过滤），冲正标记展示 |
| 6 | 管理员重算某日收益 | 先删后写该站点该日 revenue_daily（SUPER_ADMIN/admin） |
| 7 | 账单管理（admin） | 日/月账单手工生成（billing_job 幂等引擎，衔接 billing 切片） |
| 8 | 首页概览 | 今日收益（最近账单日合计）、变压器负荷率、SOC、今日充电量（带 stale 标记） |
| 9 | 近24h功率曲线 | 负荷/光伏/电网逐时曲线（滚动窗，历史水位回退） |
| 10 | 峰平谷电量构成 | 最近有电量账单日 bill_daily 峰平谷合计 |
| 11 | 能耗分析页 | 站点用电排名（近7/30天）、峰平谷构成、功率曲线（复用 8/9/10 接口） |
| 12 | 移动端收益页 | 日收益列表/月账单列表、区间合计、最近一日构成（固定第一个可见站点） |
| 13 | 能碳报表 | Scope 2 日碳排序列（购电=账单电量−光伏自用，光伏零碳）、tCO₂ 汇总、因子来源声明 |
| 14 | 排放因子维护 | 列表/新增/编辑（区域+年份+介质唯一，v1 仅全国）；**无删除入口** |
| 15 | 站点收益台账配置 | admin/Sites.vue 维护 initial_investment（投资回收测算基数） |

未实现/恒 0（功能缺口）：需量节省收益恒 0（无基线口径）；辅助服务收益无任何代码；revenue_daily 冲正无写入路径。

---

## 2) 端点清单

全局鉴权：`SaTokenConfigure.java:55-57` 对 `/api/**` 强制 `StpUtil.checkLogin()`（匿名白名单不含本切片）；`TenantModuleInterceptor.java:29-65` + `ModuleAccessRules.java` 做模块级裁剪（启动期 `ModuleCoverageValidator` fail-fast 覆盖校验）。下表"模块"即 ModuleAccessRules 命中规则。

### Revenue（`RevenueController.java:26-110`，基路径 `/api/revenue`）

| 方法+路径 | 权限 | 入参 | 返回 | Service 链 |
|---|---|---|---|---|
| POST `/api/revenue/daily/calculate` | 登录+revenue 模块+`@SaCheckRole({"SUPER_ADMIN","admin"},OR)`（:41） | Body `RevenueCalculateRequest{siteId, date}`（**无校验注解**，`RevenueCalculateRequest.java:11-18`） | `Result<RevenueDaily>` | `RevenueService.calculateDaily` → `TelemetryRevenueInputAssembler.assemble` → `TelemetryRevenueCalculator.calculate`（内含 `ArbitrageCalculator`/`ChargeRevenueCalculator`）→ 先删后插 `revenue_daily` |
| GET `/api/revenue/daily` | 登录+revenue 模块 | query：siteId?、start?、end?、page=1、size=20 | `Result<Page<RevenueDaily>>` | `RevenueService.page`（可见站点集合过滤） |
| GET `/api/revenue/investment` | 登录+revenue 模块 | query：siteId（必填） | `Result<InvestmentResponse{siteId, monthlyAverage, initialInvestment, message?, paybackMonths?}>` | `RevenueService.investment` → `InvestmentCalculator.paybackMonths` |
| GET `/api/revenue/overview` | 登录+模块 anyOf(dashboard/energy/revenue/bigscreen)（`ModuleAccessRules.java:75`） | query：tenantId?（超管下钻） | `Result<Map>`：todayRevenue、transformerLoadPct(+Stale)、soc(+Stale)、todayChargeKwh | `SiteScopeSupport.withTenantSiteScope` → `DashboardQueryService.overview`（:60-72） |
| GET `/api/revenue/power-curve` | 同上（:76） | tenantId? | hours[24]/load/pv/grid + dataDate/stale | 同上 → `powerCurve`（:217-244） |
| GET `/api/revenue/energy-composition` | 同上（:77） | tenantId? | `[{name:峰/平/谷, value}]` | 同上 → `energyComposition`（:572-587，bill_daily） |

### Carbon（`CarbonController.java:25-61`，基路径 `/api/carbon`，模块 carbon：`ModuleAccessRules.java:120`）

| 方法+路径 | 权限 | 入参 | 返回 | Service 链 |
|---|---|---|---|---|
| GET `/api/carbon/monthly` | 登录+carbon 模块（**无角色注解**） | siteId 必填；start/end ISO 日期必填（`@DateTimeFormat`） | days[{date,gridKwh,pvKwh,purchaseKwh,emissionKg}]、totalPurchaseKwh/totalPvKwh/totalEmissionKg/totalEmissionTon、factor、factorSource、note | `CarbonService.monthly`（:83-142）→ `effectiveFactor` → `DashboardQueryService.dailySiteSeries(dailyYield,MAX)` |
| GET `/api/carbon/factors` | 登录+carbon 模块 | 无 | `List<EmissionFactor>` | `CarbonService.factors`（:145-149，按租户过滤） |
| POST `/api/carbon/factors` | 登录+carbon 模块（**无角色校验**） | Body EmissionFactor{region?,year,media?,factor,source?,enabled?}（**无校验注解**，服务层手工校验 year∈[2000,2100]、factor∈(0,10)） | `Result<EmissionFactor>`；重复键 409 | `CarbonService.createFactor`（:151-181） |
| PUT `/api/carbon/factors/{id}` | 登录+carbon 模块（**无角色校验**） | path id；Body{factor,source,enabled}（year/region 不可改） | `Result<EmissionFactor>` | `CarbonService.updateFactor`（:183-198）→ `mustGetOwned`（租户归属校验 :207-213） |
| DELETE `/api/carbon/factors/{id}` | 登录+carbon 模块（**无角色校验**） | path id | `Result<Void>` | `CarbonService.deleteFactor`（:200-205，logic-delete 软删） |

### 衔接端点（收益页调用，详细审计归 billing/dashboard 切片）

| 方法+路径 | 权限 | 说明 |
|---|---|---|
| GET `/api/dashboard/revenue-monthly` | 登录+revenue 模块（`ModuleAccessRules.java:72`） | `DashboardQueryService.revenueMonthly(year)`（:612-621），year 参数未校验 |
| GET `/api/billing/composition` | 登录+revenue 模块（:79） | `BillingController.composition`（:119-150）：bill_monthly 最新账期 energy/demand + `RevenueService.monthServiceFee` |
| GET `/api/billing/export/monthly` | 登录+revenue 模块 | `BillingController.exportMonthly`（:192-210）EasyExcel |
| GET `/api/dashboard/energy-ranking` | 登录+energy 模块（:71） | `DashboardQueryService.energyRanking`（:628-655，days∈[1,90]） |

### 定时任务（收益写入主路径）

- `BillScheduleService.generateDailyRevenues`（:89-98，cron `0 40 0 * * ?`）：遍历启用站点（deleted=0,status=1，:102-104），逐站点设 TenantContext（:116）调 `BillingJobService.runDailyRevenue(siteId, 昨天, 1)`（:228-233）→ `executeIdempotent("daily_revenue",...)`（billing_job 唯一约束幂等）→ `RevenueService.calculateDaily`。单站失败隔离不中断（:119-123），finally 清 TenantContext 防串租户（:125-129）。

---

## 3) 核心业务逻辑逐步说明

### 3.1 日收益计算（资金链路核心）

入口：定时任务（主）/管理员 API（辅）。`RevenueService.calculateDaily`（`RevenueService.java:51-84`，`@Transactional`）：

1. 校验 siteId/date 非空（:53-55）；`TenantContext.assertSiteVisible(siteId)`（:56）站点级租户隔离。
2. `TelemetryRevenueInputAssembler.assemble`（`TelemetryRevenueInputAssembler.java:62-99`）装配真实输入，任何缺失项回退 0 并 log.warn（"宁可少计不可多计"）：
   - **套利电量**：`findSnsByCategory(siteId,"pcs")`（JOIN product_template 按 category，:105-111）；`queryPcsEnergy`（:116-139）对 `device_telemetry` 中 metric ∈ {chargeKwh, dischargeKwh} 全天 `SUM(value)`（:123-127），负值钳 0。**假设逐拍为增量**（类注释 :30-31）。
   - **充电量**：charger 的 `chargingPower` 按 `date_trunc('hour')` 取 AVG(GREATEST(value,0)) 逐时求和（:148-165）——时间加权近似 kWh（修正旧口径 30s 采样 SUM 放大 120 倍）。
   - **充电单价**：`queryChargePricing`（:178-192）取 `evcs_pricing` 中 `effective_date <= 账期日` 的最新行（ORDER BY effective_date DESC, id DESC），不看 enabled——重算历史不拿新价改写旧账（溯源口径正确）；无行按 0。
   - **峰谷价差**：`TariffQueryService.findEffectiveScheme(siteId, date)`（`TariffQueryService.java:128-147`，effective_date≤账期日最新，site 无方案回退 site_id=0 全局默认）；`queryPeakValleyPrice`（:197-220）按 id 升序取**首个** peak/首谷段价格，缺失回退 0+warn。
3. `TelemetryRevenueCalculator.calculate`（`TelemetryRevenueCalculator.java:31-40`）：
   - 套利 = `ArbitrageCalculator`（`ArbitrageCalculator.java:24-33`）：peakPrice×dischargeKwh − valleyPrice×chargeKwh，BigDecimal；**净额为负时钳 0**（不记亏损）。
   - 需量节省 = 恒 0（:36，无基线口径）。
   - 充电收入 = `ChargeRevenueCalculator`（`ChargeRevenueCalculator.java:22-29`）：kwh×电费单价、kwh×服务费单价，各 setScale(2, HALF_UP)。
   - `total()` = 四项相加 setScale(2)（:54-57）。全程 BigDecimal，无 double 金额运算（电量用 double，金额用 BigDecimal，乘法入口 `BigDecimal.valueOf(double)`）。
4. 持久化（:66-82）：先查 (siteId,revenue_date) 旧记录，有则 `deleteById`（RevenueDaily 无 deleted 字段→物理删），再 insert 新行（tenantId 取当前上下文，调度线程已按站点设置）。DB 层 `UNIQUE(site_id, revenue_date)`（`V1__init_schema.sql:285`）。
5. 幂等：调度路径由 billing_job 幂等引擎保证（`BillingJobService.java:133-233`：claim→乐观锁/失败重试→DuplicateKey 判并发冲突 :190-196）；API 直调路径无幂等，仅事务。

### 3.2 投资回收（`RevenueService.investment` :123-164）

1. `assertSiteVisible`；全量拉取该站点全部 revenue_daily（无时间上限，按站点行数量级=天数，可接受）。
2. `monthlyAverage` = SUM(total)/天数 × 当月天数（`YearMonth.now().lengthOfMonth()`），scale(4)→setScale(2)（:136-140）。**分母含 0 收益天数**（未产生收益的历史日期拉低均值）。
3. 初始投资取 `site.initial_investment`（V14:39 新增列）；未配置返回 null+message，不造假数（:150-153）。
4. `InvestmentCalculator.paybackMonths`（`InvestmentCalculator.java:21-28`）：investment/monthlyRevenue，`Math.ceil` 向上取整整月；月均≤0 抛 BusinessException，调用方 catch 后置 null（:156-161）。

### 3.3 服务费月度合计（`RevenueService.monthServiceFee` :176-193）

站点（或可见集合）某自然月 revenue_daily.service_fee 逐行累加（内存求和，非 SQL SUM），setScale(2)。被 `/billing/composition` 使用（`BillingController.java:141`）。

### 3.4 碳排计算（`CarbonService.monthly` :83-142，口径经用户确认 2026-11-04）

1. `assertSiteVisible`；窗口校验 `start+366 < end` 拒绝（:86-88），无 start>end 校验。
2. 生效因子 `effectiveFactor`（:57-75）：本租户+region=全国+media=electricity+enabled=1 按 year DESC LIMIT 1；无则内置兜底 0.5366（2022 全国平均，`DEFAULT_FACTOR` :46）。DB 种子 `V32__carbon_factors.sql:23-26`。
3. 购电量：`bill_daily` WHERE site_id=? AND status='active' AND bill_date∈[start,end) SUM(peak_kwh+flat_kwh+valley_kwh) 按日 GROUP（:91-99）——与电费账单同源同口径；冲正行（superseded）不计。
4. 光伏日发电量：`DashboardQueryService.dailySiteSeries("dailyYield", siteId, ..., "MAX")`（:102-107）——dailyYield 当日最大值；当日无读数=null→按 0（note 中声明会抬高该日排放，:139-140）。
5. 逐日循环（:114-130）：purchase = max(0, grid − pv)（光伏自发自用零碳、异常负值钳 0）；emission = purchase × factor（BigDecimal，NUMERIC(10,6) 因子）。日值 setScale(2)，tCO₂ = kg/1000 scale(4)（:136）。
6. 因子维护（:151-205）：create 校验 year∈[2000,2100]、factor∈(0,10)、v1 仅 region=全国（:166-168），DuplicateKey→409（同租户+区域+年份+介质唯一，`V32:20`）；update 仅改 factor/source/enabled，year/region/media 不可变；delete 为全局 logic-delete（`application.yml:28-31` 全局 logic-delete-field=deleted）。

### 3.5 定时任务与事件流

- 收益落库链路：MQTT/HTTP 遥测（其他切片）→ `device_telemetry` → 每日 00:30 日账单 → 00:40 日收益（`BillScheduleService.java:36-42` 三个 cron 错峰）→ 每月 1 日 01:00 月账单汇总。
- 本切片无 MQTT/Kafka/WebSocket 直接消费；全部数据经表间同步查询，无实时推送（前端 `usePageData` 手动/进页拉取）。

### 3.6 前端页面逻辑

- `views/revenue/Report.vue`：4 个 Tab（总览/投资回收/日收益明细/账单管理 admin 可见 :45）；导出按钮 blob 下载（:110-123，`exportMonthly` responseType=blob）；构成明细按稳定 code 匹配 energyFee/demandFee/serviceFee（:97-99）。
- `components/report/DailyRevenueTab.vue`：ProTable 分页（loadRevenue :107-115）；管理员"重算某日收益"抽屉，两级 ElMessageBox.confirm 明示"删除+重写不可逆"（:125-145），提交走 POST calculate（1s 防重 dedup，`request.ts:27-30`）。
- `components/report/InvestmentPayback.vue`：`Promise.allSettled` 逐站点请求（:79），单站失败行级 error 不影响他站；月数格式化 X 年 Y 个月（:64-73）。
- `views/carbon/Report.vue`：站点下拉+daterange（end=明天为"不含"语义 :118-122）；因子对话框（列表+编辑）+ FormDrawer 新增/编辑；保存成功后 `carbon.reload()` 刷新碳排（:188-204）。
- `views/energy/Analysis.vue`：ranking days 7/30 切换（:10-14）；三个图表均复用 revenue 命名空间接口；AI 预测卡（PvForecast/LoadForecast/Accuracy）属 ai 切片。
- 移动端 `pages/revenue/report.vue`：日/月分段切换（:5-9）；站点**固定取第一个可见站点**（:128-132）；合计为**当页**求和（日收益 size=31，`mobile/src/api/revenue.ts:39-41`）。
- 错误路径：axios 拦截器统一处理业务码 401（清 token 跳登录）/403/其余 toast（`request.ts:120-171`）；blob 错误信封解析（:92-118）防止把 JSON 错误存成 xlsx；页面级 catch 均存在（如 carbon Report listSites .catch(()=>{}) :139）。

---

## 4) 数据流

### 4.1 日收益（重算）
`DailyRevenueTab.vue:138` → `api/dailyRevenue.ts:38-40` POST `/revenue/daily/calculate` → `RevenueController:42-45` → `RevenueService.calculateDaily` → `TelemetryRevenueInputAssembler`：
- `device_instance` JOIN `product_template`（category=pcs/charger，`TelemetryRevenueInputAssembler.java:106-110`）
- `device_telemetry`（chargeKwh/dischargeKwh/chargingPower，JdbcTemplate :123-127/:156-163）
- `evcs_pricing`（:179-185）
- `tariff_scheme`/`tariff_tou_period`（经 `TariffQueryService`/`TariffTouPeriodMapper`）
→ 写 `revenue_daily`（`RevenueDailyMapper`，MyBatis-Plus BaseMapper，无自定义 SQL）。

### 4.2 日收益（定时）
`@Scheduled 00:40` → `site`（启用站点）→ billing_job 幂等 → 同上装配与写库；`tenant_id` 由调度线程按站点设置（`BillScheduleService.java:116`）。

### 4.3 收益报表页
- 月走势：`Report.vue:76` GET `/dashboard/revenue-monthly` → `DashboardQueryService.revenueMonthly` → SQL SUM(total) GROUP BY month ← `revenue_daily`。
- 构成分解：`api/billing.ts:12-14` GET `/billing/composition` → `BillingController.composition` → `bill_monthly`（energy_fee/demand_fee）+ `RevenueService.monthServiceFee` ← `revenue_daily.service_fee`。
- 投资回收：`api/investment.ts:12-14` GET `/revenue/investment` → `revenue_daily` + `site.initial_investment`。
- 日明细：`api/dailyRevenue.ts:27-35` GET `/revenue/daily` → `revenue_daily` 分页。
- 导出：`api/billing.ts:16-18` GET `/billing/export/monthly`（blob）→ `bill_monthly` → EasyExcel。

### 4.4 碳排
`carbon/Report.vue:145` GET `/carbon/monthly` → `CarbonService.monthly`：
- `bill_daily`（JdbcTemplate :92-96）→ 购电；
- `DashboardQueryService.dailySiteSeries` → `device_telemetry`（inverter dailyYield）→ 光伏；
- `emission_factor`（`EmissionFactorMapper` :58-64）→ 因子；
- 前端因子维护：`api/carbon.ts:37-51` GET/POST/PUT（DELETE 已封装**未被任何页面调用**）→ `emission_factor`。

### 4.5 概览/曲线/构成（/api/revenue/overview|power-curve|energy-composition）
`DashboardQueryService`：`device_telemetry`（activePower/soc/chargeKwh/pvPower/chargingPower）+ `site.transformer_kva` + `revenue_daily`（latestRevenueSum）+ `bill_daily`（energyComposition）；移动端 `home.vue:128-132` 与 `api/home.ts:27-33` 消费 overview/power-curve。

### 4.6 数据库表清单
写表：`revenue_daily`（V1:275-286 + V7:59-60 冲正列）、`emission_factor`（V32:8-21）。
读表：`device_telemetry`、`device_instance`、`product_template`、`tariff_scheme`、`tariff_tou_period`、`evcs_pricing`（V14:48-60）、`bill_daily`（V19 溯源列）、`bill_monthly`、`site`（initial_investment V14:39、transformer_kva）、`billing_job`（幂等，衔接）。
迁移涉及：V1（revenue_daily 建表）、V4（演示收益种子）、V7（冲正列）、V14（evcs_pricing+site 台账列）、V18（vpp_settlement 单价溯源 3 列，属 VPP 切片、本切片仅确认无收益模块耦合）、V19（bill_daily 溯源/active 唯一部分索引）、V32（emission_factor+菜单 73/74）。

---

## 5) 问题清单

### P0（致命）

- **[P0-1] 套利电量按"逐拍增量 SUM"，与物模型"累计表码"定义冲突——真设备下收益金额荒谬放大**
  证据：装配器对 chargeKwh/dischargeKwh 全天 `SUM(value)`（`backend/src/main/java/com/energy/revenue/service/TelemetryRevenueInputAssembler.java:123-127`，注释假设逐拍增量 :30-31）；而物模型声明 `chargeKwh=累计充电量、dischargeKwh=累计放电量`（`backend/src/main/resources/db/migration/V14__chain_closure_config.sql:69-70`）；同类错误已在报表模板修正并留证："SUM 会把 24 小时表码加总（实测日值 4700 万 kWh 级，荒谬）"（`V37__report_template_delta.sql:2-3`）。V4 演示种子按小时增量写入（`V4__demo_seed.sql:73-74`），掩盖了该问题。同一 SUM 口径还进入 `/revenue/power-curve` 电网分量（`DashboardQueryService.java:221-222` hourlySum）。
  影响：真实 PCS 按 30s/1min 上报累计表码时，日套利收益放大 2~3 个数量级，直接写进 `revenue_daily.total`，污染月走势/月账单衔接/移动端合计——资金数字错误。
  建议：改用 DELTA 口径（当日 MAX−MIN，参照 `DashboardQueryService.dailySiteSeries` DELTA 分支 :467-486 或报表模板 V37 修正方式）；同时统一 charger `chargeKwh`（当日累计清零，MAX 口径，`DashboardQueryService.java:200-204`）与 PCS 口径的命名以绝后患。

### P1（严重）

- **[P1-1] 排放因子写接口无角色校验，任意租户普通用户可篡改全租户碳排数字**
  证据：`CarbonController.java:47-61` 三个写端点均无 `@SaCheckRole/@SaCheckPermission`；`ModuleAccessRules.java:120` 仅模块级 `any("/api/carbon/**","carbon")`；而注释两处声称"因子维护另加 admin 角色"（`ModuleAccessRules.java:119`）、前端声称"admin，后端模块规则拦截写"（`frontend/src/views/carbon/Report.vue:55`）——均未兑现。对比同文件收益重算有 `@SaCheckRole`（`RevenueController.java:41`），证明项目有该约定。
  影响：普通用户 POST/PUT/DELETE `/api/carbon/factors` 即可改因子→当月碳排口径全租户漂移（`effectiveFactor` 按 year DESC 取最新启用行，`CarbonService.java:57-75`）。前端按钮也无 admin 隐藏（`Report.vue:23`）。
  建议：三个写端点补 `@SaCheckRole(value={"SUPER_ADMIN","admin"}, mode=OR)`；前端因子入口按 `userStore.isAdmin` 显隐。

- **[P1-2] 套利金额口径系统性偏高：全天充电量按谷价计成本、全天放电量按峰价计收入，不按 TOU 时段切分**
  证据：`TelemetryRevenueInputAssembler.java:97-98` 将全天 chargeKwh→`valleyChargeKwh`、全天 dischargeKwh→`peakDischargeKwh`（`TelemetryRevenueInput.java:20-23` 字段语义即谷充/峰放）；`queryPeakValleyPrice` 多段取首段、忽略尖峰(tip)段（:197-220）。遥测本身含逐时数据（device_telemetry.time），具备按 TOU 窗口切分的条件（计费引擎 `TelemetryTariffComputeServiceImpl` 已按小时×TOU 计费）。
  影响：白天峰段充电（成本真实为峰价）被按谷价计→套利虚高；谷时放电被按峰价计收入→再度虚高。方向性偏差=多计收益，与代码自称"宁可少计不可多计"原则相反。虽注释"口径待业务签字"，但无任何卡点/开关，定时任务已每日写库。
  建议：按小时对齐 tariff_tou_period 计算分时成本/收入（与计费同口径），或在业务签字前把 arbitrage 恒 0 落库。

### P2（一般）

- **[P2-1] `calculateDaily` 先删后建并发竞态：直调 API 与定时任务并发触发 UNIQUE 冲突 500**
  证据：`RevenueService.java:66-71` select→deleteById→:82 insert；幂等引擎只覆盖调度路径（`BillingJobService.java:228-233`），API 路径无锁无幂等；READ COMMITTED 下并发事务都可见旧行，后者 insert 撞 `UNIQUE(site_id,revenue_date)`（`V1__init_schema.sql:285`）→ DuplicateKeyException 未捕获。
  影响：管理员重算与 00:40 定时任务撞车时前端收到 500、可能留下被删除但未重写的空窗（另一事务回滚则无空窗，但冲突报错确定发生）。
  建议：改为 `INSERT ... ON CONFLICT (site_id,revenue_date) DO UPDATE`，或 API 路径复用 `executeIdempotent`。

- **[P2-2] 投资回收月均收益含"代收"充电电费，回本月数被低估**
  证据：`RevenueService.java:132-140` 用 `total`（含 chargeFee）求月均；`chargeFee` 语义为代收电费（`RevenueDaily.java:37-38` 注释"充电电费（代收）"），运营方真实收益=套利+需量+服务费。前端投资回收页直接展示（`InvestmentPayback.vue:87-89`）。
  建议：月均改用 `arbitrage+demandSave+serviceFee`，或 UI 明示含代收口径。

- **[P2-3] 碳排页默认窗口用 `toISOString()`（UTC），UTC+8 每天 0-8 点整体错一日**
  证据：`frontend/src/views/carbon/Report.vue:119-122` `fmt = d => d.toISOString().slice(0,10)`；本地时区 00:00-07:59 期间 start/end 都前移一天，窗口与用户感知"最近30天"错位。
  建议：用本地日期格式化（如 `d.getFullYear()-d.getMonth()-d.getDate()` 拼接或 dayjs）。

- **[P2-4] 收益总览两图数据源不同源，合计可对不上（前端口径混拼）**
  证据：月走势 SUM(revenue_daily.total)（`DashboardQueryService.java:612-621`）；构成分解 energy/demand 取 `bill_monthly`（`BillingController.java:130-138`）+serviceFee 取 revenue_daily（:141）。两套引擎（日收益模块 vs 月账单引擎）数值天然不同（后者按 tariff 快照计费、前者按装配器口径），饼图三项之和≠柱状图当月值。
  影响：同一页两个"收益"数字矛盾，客户对账质疑。
  建议：构成卡上标注"账单口径"，或统一改读同一来源；至少在 note 中声明。

- **[P2-5] 同名指标 chargeKwh 三种口径并存（数据治理）**
  证据：PCS=逐拍增量假设（`TelemetryRevenueInputAssembler.java:123-127`）；charger=当日累计清零取 MAX（`DashboardQueryService.java:200-204`）；powerCurve PCS 再按逐时 SUM（`DashboardQueryService.java:221-222`）；物模型统一定义为"累计充电量"（`V14:69-70,82-83`）。overview 的"今日充电量"因此与收益装配器的"充电量"不可互相验证。
  建议：物模型拆分为 `chargePowerDelta`（增量）与 `chargeKwhTotal`（表码），或在取数处按设备类型固定口径并写入注释。

- **[P2-6] `/api/dashboard/revenue-monthly` year 参数未校验**
  证据：`DashboardController.java:44-48` 直接把任意 int 传 `revenueMonthly`，`LocalDate.of(year+1,...)`（`DashboardQueryService.java:617-618`）对超大/极小值抛 DateTimeException→500。
  建议：year∈[2000,2100] 校验。

### P3（轻微）

- **[P3-1] 因子删除功能前后端断链**：`DELETE /api/carbon/factors/{id}` 后端存在（`CarbonController.java:57-61`）、前端已封装（`frontend/src/api/carbon.ts:49-51`）但无任何页面调用（grep 仅 api 定义），UI 无删除入口；因子写错只能"停用"。
- **[P3-2] 投资回收 N 站点 N 次串行请求**：`InvestmentPayback.vue:79` allSettled 逐站 GET，无并发上限/无批量端点；站点多时首屏慢。
- **[P3-3] 站点下拉 pageSize=100 硬顶**：`useSiteOptions.ts:17`、`carbon/Report.vue:133`、`mobile/src/api/revenue.ts:55`——>100 站点租户下拉丢站、投资回收只算前 100 站。
- **[P3-4] revenue_daily 冲正字段无写入路径**：`reversedOf/reversalReason`（`RevenueDaily.java:46-50`，V7:59-60）仅 bill_daily 有冲正逻辑（`BillDailyService.java:103-106`），前端冲正列恒 "--"（`DailyRevenueTab.vue:56-63`）、移动端注释"冲正行与原行同日相抵"（`report.vue:14`）为死逻辑。
- **[P3-5] 过期注释误导**：`TelemetryRevenueCalculator.java:17` 与 `TelemetryRevenueInput.java:16` 仍称充电单价取"evcs_pricing 站点启用行"，实际已改为按 effective_date 取行（`TelemetryRevenueInputAssembler.java:178-192`）；`V4__demo_seed.sql:321` "与 RevenueService 演示费率一致"已过时（现读 evcs_pricing）。
- **[P3-6] overview "今日收益"实为最近账单日合计**：`DashboardQueryService.java:80-92` 取 MAX(revenue_date)；移动端首页标签"今日收益"（`mobile/src/pages/home/home.vue:129-130`）歧义（后端已给 dataDate/stale 字段但移动端未展示）。
- **[P3-7] `/api/revenue/daily` size 无上限**：`RevenueController.java:61-62` 默认 20 但 size 可传任意值（MP 分页 溢出行为依赖配置），建议 size≤200 钳制；`calculateDaily` 不拒绝未来日期（`RevenueService.java:52-56`），会写入全 0 收益行。
- **[P3-8] 移动端收益页无站点切换且注释不符**：`mobile/src/pages/revenue/report.vue:3` 注释"站点选择 + 日/月切换"，实际仅日/月切换，站点固定取第一个可见站点（:128-132）；"区间收益合计"实为最近 31 天当页合计（size=31，`mobile/src/api/revenue.ts:39-41`）。
- **[P3-9] `CarbonService.monthly` start>end 不报错返回空序列**（循环不执行，`CarbonService.java:114`），前端会渲染空图而非提示参数错误。
- **[P3-10] `DemandSavingCalculator` 为无调用死代码**（`DemandSavingCalculator.java:12`，grep 全仓无调用方），需量节省在计算器内恒 0（`TelemetryRevenueCalculator.java:36`）——保留待接基线可，但应删或标 @Deprecated 防误用。
- **[P3-11] 套利负值钳 0 只增不减**：`ArbitrageCalculator.java:29-31`，价差倒挂日不记亏损，累计口径下收益虚高（已声明业务约定，无 note 落库提示）。

### 前后端契约核查结论

- 已核对一致：`/revenue/daily|daily/calculate|investment|overview|power-curve|energy-composition`、`/carbon/monthly|factors`（GET/POST/PUT）字段与 TS 类型逐字段一致（`api/dailyRevenue.ts:4-20`↔`RevenueDaily.java`；`api/investment.ts:4-10`↔`InvestmentResponse.java`；`api/carbon.ts:14-31`↔`CarbonService.monthly` 返回键）；构成项 code `energyFee/demandFee/serviceFee` 前后端一致（`api/billing.ts:4`↔`BillingController.java:145-148`）；`/dashboard/revenue-monthly` 存在且返回 {month,value}。
- 不一致/断链：仅 P3-1（DELETE 因子前端未用）与 P3-8（移动端注释声称的站点选择不存在）；无"前端调用后端不存在的路径/字段"。

### 无问题项（已逐行核，未发现缺陷）

- 金额计算全程 BigDecimal（`ArbitrageCalculator`/`ChargeRevenueCalculator`/`TelemetryRevenueCalculator.total`），电量 double 仅作乘数入口，无 double 链式金额运算；`InvestmentCalculator` 内部 double 仅用于整月取整展示。
- SQL 注入：本切片动态 SQL 仅占位符拼接 `?`（IN 列表 :117-122、:149-154）与受控常量列名（`latestRevenueSum(column)` 私有固定调用 "total"，`DashboardQueryService.java:80-92`）；无 `${}` 用户输入拼接。
- 租户/站点隔离：revenue/carbon 全部入口过 `assertSiteVisible` 或可见集合过滤（`RevenueService.java:56,97,127,178-185`；`CarbonService.java:84`）；因子维护校验租户归属（`mustGetOwned` :207-213）；调度线程逐站点设租户+finally 清理（`BillScheduleService.java:116,127`）；超管下钻 fail-closed（`SiteScopeSupport.java:34-36`）。
- 定时幂等/并发：billing_job 唯一约束+乐观锁+失败重试（`BillingJobService.java:190-216`）；日账单重算不物理删、旧行置 superseded+active 部分唯一索引（`V19:11-20`）——收益侧"先删后建"与之形成双保险（P2-1 为残留窗口）。
- 碳排窗口上限 366 天防百万级 days 列表（`CarbonService.java:48,86-88`）；因子查询 LIMIT 1；`energyRanking` 90 天上限（`DashboardQueryService.java:633-635`）。
- 异常处理：装配器缺失输入回退 0 且全部 log.warn 可对账（:71,78,88,187,212,216）；前端统一错误拦截+blob 错误信封解析（`request.ts:92-118`）；无 catch 后静默吞异常的收益/碳排路径。
