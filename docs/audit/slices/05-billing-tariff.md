# 切片5：电价模板/计费引擎 全量走查报告

> 审计范围：backend `com/energy/tariff/**`、`com/energy/billing/**`、`com/energy/demand`（需量展示部分）、计费真实实现 `com/energy/device/service/TelemetryTariffComputeServiceImpl`（billing 端口的 @Primary 实现，不可避开）；前端 `TariffTemplates.vue`、`TariffSchemes.vue`、`api/tariffScheme.ts`、`api/billing.ts`、`api/billingAdmin.ts`；Flyway V7/V11/V13/V14/V15/V18/V19/V42/V43 及 V1/V2 中相关 DDL/种子。
> 所有证据均实际读取源码/迁移/前端文件；行号基于当前工作区。反编译结论（pgjdbc 42.7.14 `TimestampUtils.toLocalTime`）经 javap 字节码确认。
> 本切片为资金链路，按逐行口径审计；无 MQTT/Kafka/WebSocket 通道参与。

## 1. 功能清单（用户视角）

1. 平台电价模板管理：平台侧（SUPER_ADMIN）新建/编辑/删除不绑站点的标准电价模板（tou/stepped/demand 三模式）。
2. 模板一键引用：客户（SUPER_ADMIN/admin）将平台模板复制为绑定自己站点的费率方案（连同时段/阶梯/需量档复制）。
3. 站点费率方案 CRUD：按站点维护费率方案（名称/模式/生效日期），删除方案后站点回退全局默认费率。
4. TOU 时段维护：分时方案下增删峰/平/谷时段（HH:mm:ss，同日内 [start,end)）与单价。
5. 阶梯档维护：阶梯方案下增删改档位（stepIndex/lowerKwh/upperKwh 可空=上不封顶/单价）。
6. 需量电价维护：demand 方案下增删改需量价（max/forecast，元/kW·月）。
7. 站点当前生效方案查询：按 effective_date ≤ 今日取最近一条；无站点方案时展示/计费回退 site=0 全局默认。
8. 日账单生成：手动（管理员，幂等引擎按 site+date+version）与定时（每日 00:30 生成前一日）；基于遥测逐小时差分电量 × 生效费率（快照优先）+ 需量电费。
9. 月账单生成：手动与定时（每月 1 日 01:00 汇总上月）；自动补跑缺失日账单并做日账单连续性完整性校验。
10. 账单查询：日账单分页（站点/日期过滤）、月账单列表（站点/年份过滤）。
11. 月账单 Excel 导出（easyexcel，站点/年份过滤，文件名 RFC5987 编码）。
12. 手工抄表台账：录入/分页查询（当前不参与计费，仅留存）。
13. 需量分析：日粒度电费/需量费/合计序列 + 月度汇总（读 bill_daily，纯展示）。
14. 收益构成卡片：最新月账单所在月的电度/需量电费（可见站点聚合）+ 同月服务费收入。

## 2. 端点清单

登录校验由全局 `SaInterceptor`（`common/config/SaTokenConfigure.java:55-57`）对 `/api/**` 强制 checkLogin；下表"权限"列出方法级注解。统一返回 `Result<T>` 信封。

### 2.1 tariff 模块 `TariffSchemeController`（/api/tariff）

| 方法+路径 | 权限 | 入参 | 返回 | service 调用链 |
|---|---|---|---|---|
| GET /api/tariff/sites/{siteId}/schemes | 登录 | path: siteId | List\<TariffScheme\> | listBySite → assertSiteVisible + schemeMapper.selectList(effectiveDate desc) |
| GET /api/tariff/sites/{siteId}/scheme | 登录 | path: siteId | TariffScheme（无生效 404） | currentScheme → assertSiteVisible + TariffQueryService.findEffectiveScheme |
| GET /api/tariff/schemes/{id} | 登录 | path: id | TariffScheme（模板公共可读；站点方案过站点守卫） | getById |
| GET /api/tariff/templates | 登录 | - | List\<TariffScheme\> | listTemplates（is_template=1 全表） |
| POST /api/tariff/templates | @SaCheckRole("SUPER_ADMIN") | body TariffSchemeRequest{name @NotBlank, mode @NotBlank, siteId?, effectiveDate?} | TariffScheme | createTemplate（siteId=null, tenantId=1, isTemplate=1） |
| PUT /api/tariff/templates/{id} | @SaCheckRole("SUPER_ADMIN") | path id + 同上 | TariffScheme | updateTemplate（BeanUtils.copyProperties + updateById） |
| DELETE /api/tariff/templates/{id} | @SaCheckRole("SUPER_ADMIN") | path id | void | deleteTemplate @Transactional（时段/阶梯/需量+方案连删） |
| POST /api/tariff/templates/{templateId}/copy?siteId= | @SaCheckRole({"SUPER_ADMIN","admin"}, OR) | path templateId, query siteId | TariffScheme | copyFromTemplate @Transactional（模板完整性校验→复制时段/阶梯/需量） |
| POST /api/tariff/schemes | @SaCheckRole({"SUPER_ADMIN","admin"}, OR) | body TariffSchemeRequest（siteId 必填，服务层校验） | TariffScheme | create（assertSiteVisible, isTemplate=0） |
| PUT /api/tariff/schemes/{id} | 同上 | path id + body | TariffScheme | update（站点/模式/生效日变更时 assertPricingEditable：已快照 409） |
| DELETE /api/tariff/schemes/{id} | 同上 | path id | void | delete @Transactional（assertPricingEditable；只删时段，见 P2-7） |
| GET /api/tariff/schemes/{id}/periods | 登录 | path id | List\<TariffTouPeriod\> | listPeriods |
| POST /api/tariff/schemes/{id}/periods | admin 双角色 OR | body TouPeriodRequest{periodType @NotBlank, startTime @NotNull, endTime @NotNull, price @NotNull} | TariffTouPeriod | addPeriod（assertMutableScheme + assertPricingEditable；**无 price 符号/periodType 白名单/重叠校验**） |
| DELETE /api/tariff/schemes/{id}/periods/{periodId} | admin 双角色 OR | path | void | deletePeriod |
| GET /api/tariff/schemes/{id}/steps | 登录 | path id | List\<TariffStep\>（stepIndex asc） | listSteps |
| POST /api/tariff/schemes/{id}/steps | admin 双角色 OR | body TariffStepRequest{stepIndex @NotNull, lowerKwh @NotNull, upperKwh?, price @NotNull} | TariffStep | addStep（validateStep：price/lowerKwh 非负、upper>lower） |
| PUT /api/tariff/schemes/{id}/steps/{stepId} | admin 双角色 OR | path+body | TariffStep | updateStep（mustStep 归属校验 + validateStep） |
| DELETE /api/tariff/schemes/{id}/steps/{stepId} | admin 双角色 OR | path | void | deleteStep |
| GET /api/tariff/schemes/{id}/demands | 登录 | path id | List\<TariffDemand\> | listDemands |
| POST /api/tariff/schemes/{id}/demands | admin 双角色 OR | body TariffDemandRequest{pricePerKw @NotNull, demandType @NotBlank} | TariffDemand | addDemand（validateDemand：价非负 + demandType∈{max,forecast}） |
| PUT /api/tariff/schemes/{id}/demands/{demandId} | admin 双角色 OR | path+body | TariffDemand | updateDemand |
| DELETE /api/tariff/schemes/{id}/demands/{demandId} | admin 双角色 OR | path | void | deleteDemand |

### 2.2 billing 模块 `BillingController`（/api/billing）

| 方法+路径 | 权限 | 入参 | 返回 | service 调用链 |
|---|---|---|---|---|
| POST /api/billing/daily/generate | admin 双角色 OR | body DailyBillRequest{siteId?, date?, billVersion?}（**无校验注解、controller 无 @Valid**） | BillingJobRecord | BillingJobService.runDailyBill（账期锁检查→幂等引擎→BillDailyService.generate） |
| GET /api/billing/daily | 登录 | query siteId?/start?/end?/page/size | Page\<BillDaily\> | BillDailyService.page（assertSiteVisible / 可见站点 in 过滤） |
| POST /api/billing/monthly/generate | admin 双角色 OR | body MonthlyBillRequest{siteId?, yyyyMM?, billVersion?} | BillingJobRecord | runMonthlyBill（**不查账期锁**→BillMonthlyService.generate） |
| GET /api/billing/monthly | 登录 | query siteId?/year? | List\<BillMonthly\> | BillMonthlyService.list |
| GET /api/billing/composition | 登录 | query siteId? | List\<{code,name,value,month}\> | billMonthlyService.list + RevenueService.monthServiceFee |
| POST /api/billing/manual-meter | admin 双角色 OR | body ManualMeterRequest{siteId?, recordDate?, kwh?, remark?} | ManualMeter | ManualMeterService.create（**无站点守卫**） |
| GET /api/billing/manual-meter | 登录 | query 同 /daily | Page\<ManualMeter\> | ManualMeterService.page |
| GET /api/billing/export/monthly | 登录（**无角色注解**） | query siteId?/year? | xlsx 流 | BillMonthlyService.excelRows + EasyExcel |

### 2.3 demand 模块 `DemandController`（/api/demand）

| 方法+路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|
| GET /api/demand/series | 登录 | query siteId, start, end（ISO 日期） | List\<Map\>（date/demandFee/energyFee/totalFee/kwh） | DemandService.series（assertSiteVisible + JdbcTemplate 查 bill_daily，参数化 SQL） |
| GET /api/demand/summary | 登录 | 同上 | Map（demandFee/energyFee/totalFee/billDays） | monthlySummary（复用 loadRows 求和） |

## 3. 核心业务逻辑逐步说明

### 3.1 费率快照与计价口径（防历史漂移）
1. 计算链入口 `TariffQueryService.calculateTou(siteId, onDate, intervals)`（`TariffQueryService.java:50-92`）：先经 `TariffSnapshotProvider.findForDate` 取账期日不可变快照（由 billing 模块 `TariffSnapshotService` 实现），有快照走 `computeFromSnapshot`；无快照回退活表（按 `effective_date ≤ onDate` 取最近方案）。
2. `resolveSnapshot(siteId, onDate)`（`TariffSnapshotService.java:79-86`）：先按活表定「账期日生效方案」（站点方案优先，回退 siteId=0 默认，`findEffectiveIncludingDefault:179-197`），该方案无快照则现场序列化建快照（mode+tou[]+steps[]+demand 序列化，`serialize:200-245`），幂等（同 site+scheme 只建一次）。版本号取该站点 max+1（`:120-123`），DB `UNIQUE(site_id, version_no)`（V7:36）兜底并发。
3. 方案一旦被任一站点快照，`assertPricingEditable`（`TariffSchemeService.java:60-66`）禁止改站点/模式/生效日、增删时段/阶梯/需量、删除方案（409）→ 改价必须新建方案设生效日。快照缺失时活表即计价依据。
4. 快照 JSON 解析 `parseSnapshot:151-176` 与序列化一一对应；解析失败抛 BusinessException（任务失败可重试）。

### 3.2 TOU 电度电费计算
1. `TouTariffEngine.calculate`（`TouTariffEngine.java:27-55`）：对每个小时区间电量，按区间起点时刻 `TariffPeriod.contains`（`TariffPeriod.java:25-35`，[start,end) 同日；end≤start 视为跨天段）命中时段；电费累加 `BigDecimal price × double kwh`（`multiply(BigDecimal.valueOf(kwh))`）；峰/平/谷电量按 double 累加（switch default 归平段）。
2. 未命中时段（时段表缺口）区间计 0 元，仅 `log.warn` 留痕（`TouTariffEngine.java:50-53`）；`warnCoverageGaps`（`TariffQueryService.java:162-170`）按分钟求和 <1440 告警，不阻断计费。
3. `match` 返回列表中第一个命中（`TouTariffEngine.java:64-72`）；活表路径 selectList **无 ORDER BY**（`TariffQueryService.java:63-68`），时段重叠时命中顺序不确定。
4. 阶梯模式：全部电量记平段，`SteppedTariffEngine.calculate`（`SteppedTariffEngine.java:23-51`）按 upperKwh 升序（null 末档）分段累计，BigDecimal 单价 × double 档内电量，HALF_UP 保留 2 位；无阶梯配置时 warn 后按 0 元（`steppedResult:114-119`）。
5. demand 模式：`calculateTou` 直接抛异常（`TariffQueryService.java:88-89, 107-108`），需量电费在 billing 侧独立计算（见 3.4），电度部分无口径。

### 3.3 电量差分（真实计费实现，device 模块）
`TelemetryTariffComputeServiceImpl.compute`（`TelemetryTariffComputeServiceImpl.java:61-89`，@Primary）：
1. 电表 SN：`product_template.category='meter'` 关联 `device_instance.site_id`（`:122-133`）。
2. 逐小时增量（`buildHourlyIntervals:139-182`）：`device_telemetry metric='importKwh'` 窗口 `[dayStart, dayStart+24h]` 闭区间（含次日 00:00 读数），按 device_sn 分组各自差分（禁止跨表差分），增量归属读数所在小时桶；当日首读数为基线不产增量。
3. 尾段处理（`diffPerMeter:199-252`）：有次日 00:00 读数则差值记 hour23；否则按平均小时增量×剩余小时数估算全记入末桶（单桶无法估算按 0，「宁可少计」）；负增量钳 0；`lastBucket > firstBucket` 保护避免除零。
4. 需量：当日站点电表 `activePower` **最大瞬时读数**（`queryMaxMetric:261-277`，`time >= start AND time < end`）。
5. 需量电价：快照 demand.pricePerKw 优先 → 活表 `tariff_demand demand_type='max'` LIMIT 1 → 均缺 warn 后回退固定 38 元/kW（`queryDemandPrice:96-117`、`TouComputeResult.DEFAULT_DEMAND_PRICE:23`）。

### 3.4 日账单生成与冲正链
`BillDailyService.generate(siteId, date, trace)`（`BillDailyService.java:59-115`，@Transactional）：
1. assertSiteVisible → `resolveSnapshot` 锁定当日费率快照 → 查 active 旧单：有则置 superseded（唯一索引只约束 active 行，V19:20），新单 `reversed_of` 指向旧单、`reversal_reason` 记录轮次。
2. 计算：kwh=峰+平+谷（各 round2 后 BigDecimal 相加）；demandFee=DemandCalculator（需量×单价，HALF_UP 2 位，`DemandCalculator.java:26-33`）；total=energyFee+demandFee。
3. 落库 bill_daily（tenantId 取当前会话，兜底 1）+ 2 条 bill_item（energy/demand，需量明细 JSON 含 maxDemandKw/pricePerKw，`saveItem:117-126`）。
4. 并发双保险：billing_job 幂等键唯一（V7:11）+ `uk_bill_daily_active`（V19:20）部分唯一索引；并发重算极端情况下后插入方 DuplicateKey 失败重试。

### 3.5 幂等补算引擎（BillingJobService）
`executeIdempotent`（`BillingJobService.java:82-128`）：
1. 短事务1 `claim`（`:133-218`）：job_id=`{type}:{siteId}:{period}:{version}` 唯一；success→幂等复用返回 null；running 且 update_time<15min→「任务执行中」拒绝，超时→乐观锁（lock_version CAS）接管；failed→retry_count+1 且 CAS 置 running（并发触发只有一方成功）；新建 insert 撞唯一键→判并发冲突。
2. 事务外执行实际计费（避免长事务/自调用注解失效）；短事务2 终态 CAS 落库（status=running + lock_version 匹配才写，0 行=被接管丢弃结果并抛错）。
3. `runDailyBill` 执行前查 `periodService.isLocked`（`:59-62`）；`runMonthlyBill` 不查（`:246-251`）；`runDailyRevenue` 不查。
4. `latestVersion`（`:261-270`）供「费率变更重算递增版本」参考，但**无 HTTP 端点暴露**。

### 3.6 月账单汇总
`BillMonthlyService.generate`（`BillMonthlyService.java:44-109`，@Transactional）：
1. parse yyyyMM → 取 active 日账单 → `backfillMissingDailies`（`:119-145`）逐日直调 `BillDailyService.generate` 补齐（覆盖终点：整月已过完=月末；当月=昨天）→ `assertDailyCoverage`（`:154-191`）要求历史月从 1 号起逐日连续到月末（当月到昨天），缺口/重复直接拒绝汇总。
2. 汇总 BigDecimal 累加（nz 兜底），零电量日 warn 留痕（`:86-89`）。
3. 旧月单**物理删除**后插入新单（`:91-96`；bill_monthly `UNIQUE(site_id,bill_month)` V1:216-217，无 deleted 列无 @TableLogic）——月账单无 superseded/冲正链。

### 3.7 定时任务
`BillScheduleService`（`BillScheduleService.java:33-131`）：00:30 日账单（前一日，version=1）、每月 1 日 01:00 月账单（上月）、00:40 日收益；`energy.billing.schedule-enabled` 开关；逐站点异常隔离，逐站点 `TenantContext.setTenantId(site.getTenantId())` 并 finally clear 防串租户。

### 3.8 账期状态机（billing_period）
`BillingPeriodService`（`BillingPeriodService.java:23-111`）：draft→reviewing→confirmed→locked→reversed 单向流转表 + `isLocked`（locked 账期内日期禁止日账单补算）。**全仓无任何 controller/定时任务调用 create/transition**——locked 状态只能手工改库触达。

### 3.9 时区/日切口径
日切为自然日：`LocalDate.now()`（JVM 默认时区）+ `date.atStartOfDay()`；`device_telemetry.time` 为 TIMESTAMPTZ（V1:150）而查询参数为 LocalDateTime（无时区），依赖 JVM与会话时区一致；无任何全局 TZ 配置（application*.yml 无 timezone 项）。跨月/跨年由 `YearMonth`/`LocalDate` 自然处理，无特殊边界代码。

## 4. 数据流

### 4.1 电价模板 → 站点方案
`TariffTemplates.vue / TariffSchemes.vue` → `api/tariffScheme.ts` → `/api/tariff/templates*`、`/api/tariff/schemes*` → `TariffSchemeController` → `TariffSchemeService` → `TariffSchemeMapper/TariffTouPeriodMapper/TariffStepMapper/TariffDemandMapper`（均 BaseMapper，无自定义 SQL）→ 表 `tariff_scheme`(deleted 逻辑删)、`tariff_tou_period`、`tariff_step`、`tariff_demand`。引用复制 `copyFromTemplate` 逐行 insert。

### 4.2 日账单
`BillAdminTab.vue` → `api/billingAdmin.generateDailyBill` → `POST /api/billing/daily/generate` → `BillingJobService.runDailyBill` → `BillDailyService.generate` → `TelemetryTariffComputeServiceImpl.compute`（JdbcTemplate 读 `device_telemetry`；`device_instance`/`product_template` 经 MP mapper）→ `TariffQueryService.calculateTou`（快照 `tariff_version_snapshot` 或活表 tariff_*）→ `DemandCalculator` → 写 `bill_daily` + `bill_item`；任务流水写 `billing_job`。
定时入口 `BillScheduleService`（SiteMapper 读 site）→ 同链路。

### 4.3 月账单
`BillAdminTab.vue` → `generateMonthlyBill` → `POST /api/billing/monthly/generate` → `runMonthlyBill` → `BillMonthlyService.generate` → 读 `bill_daily`（可回补写）→ 物理删+insert `bill_monthly`；`GET /api/billing/monthly` 列表；`GET /api/billing/export/monthly`（`billing.ts exportMonthly`，blob）→ EasyExcel `BillMonthlyExcelRow`。

### 4.4 查询/展示
需量分析 `views/demand/Analysis.vue`（路由 `router/index.ts:217-220`）→ `/api/demand/series|summary` → JdbcTemplate 读 `bill_daily`。收益构成 `views/revenue/Report.vue:78` → `getRevenueComposition` → `GET /api/billing/composition` → 读 `bill_monthly` + `revenue_daily`。

### 4.5 涉及数据库表（本切片直接读写 11 张）
`tariff_scheme`、`tariff_tou_period`、`tariff_step`、`tariff_demand`、`bill_daily`、`bill_monthly`、`bill_item`、`manual_meter`、`billing_job`、`tariff_version_snapshot`、`billing_period`；只读引用：`device_telemetry`、`device_instance`、`product_template`、`site`、`revenue_daily`。无 MQTT/Kafka/WebSocket/SSE 通道。

### 4.6 相关迁移
V1（tariff_*/bill_*/manual_meter DDL，含 `bill_daily/bill_monthly` 旧全行 UNIQUE）、V2（site=0 深圳分时默认方案种子，`end_time='24:00'`）、V7（billing_job/tariff_version_snapshot/billing_period + 冲正列）、V11（bill_item.detail_json JSONB→TEXT，修复 MP String 插入失败）、V13（vpp_settlement 幂等唯一索引 + `idx_telemetry_sn_metric_time` 计费取数索引）、V14/V15（配置载体与时间列类型对齐，含 vpp_signing 单价列——VPP 结算属他切片）、V18（vpp_settlement 单价溯源 3 列，他切片）、V19（bill_daily 溯源 6 列 + `uk_bill_daily_active` 部分唯一 + tariff_scheme 序列修复）、V42/V43（电价自助菜单、is_template + site_id 可空）。

## 5. 问题清单

### P0（致命）
无。核心金额路径均为 BigDecimal 计算+HALF_UP 2 位，幂等/快照/冲正骨架完整，未发现直接资损级缺陷。

### P1（严重）

1. **[P1] 租户 admin 可篡改/删除 site=0 全局默认费率，跨租户影响计费**。`TenantContext.java:94-97` 将 siteId=0 视为「所有租户可见」；`TariffSchemeController.java:101-115` 允许（SUPER_ADMIN|admin）PUT/DELETE `/tariff/schemes/{id}`；`TariffSchemeService.update:236-256`/`delete:263-271`/`addPeriod:292` 对 site=0 方案仅靠 assertPricingEditable（快照后）拦截——首次计费前的部署窗口内，任一租户 admin 可改全局默认单价/删方案（`findEffectiveScheme` 回退该方案 `TariffQueryService.java:139-146`），影响所有无方案站点的账单金额。建议：site=0 行写操作收紧为 SUPER_ADMIN。
2. **[P1] TOU 时段单价可为负数**：`TouPeriodRequest.java:29-30` 仅有 @NotNull；`TariffSchemeService.addPeriod:292-303` 无 signum 校验（对照阶梯 `validateStep:452`、需量 `validateDemand:468` 均有非负校验）。负电价直接入库并按 `price×kwh` 计出负电费（`TouTariffEngine.java:43`），资金链路可产生倒贴账单。前端 `:min=0` 仅是 UX。建议：服务层校验 `price.signum() >= 0`。
3. **[P1] demand 模式方案无法产出任何日账单**：前端提供「需量（按最大需量）」模式（`TariffSchemes.vue:100`、`TariffTemplates.vue:47`），但计费链 `TariffQueryService.java:88-89,107-108` 对 mode=demand 直接抛 BusinessException → `BillDailyService.generate` 失败 → 日/月账单任务全部 failed。选了该模式的站点计费全链路死路且无前置提示。建议：demand 模式至少产出 0 电度费账单或创建时拦截。
4. **[P1] 月账单补跑绕过账期锁**：`runMonthlyBill`（`BillingJobService.java:246-251`）不查 `isLocked`（注释自认「月任务不再重复校验日锁」），`BillMonthlyService.backfillMissingDailies:129-135` 直调 `billDailyService.generate` 覆盖 locked 账期内的日账单（旧单置 superseded 重建），违背「locked 账期内日账单不可再被补算覆盖」的锁定语义（`BillingPeriodService.java:18-19`）。建议：generate 补跑前逐日查锁或月任务整体锁校验。
5. **[P1] 账期锁定状态机无任何入口，锁定机制实际不可用**：`BillingPeriodService.create/transition`（`BillingPeriodService.java:44-85`）全仓无 controller/定时调用（grep 仅 `isLocked` 被 `BillingJobService.java:48,60` 消费）→ billing_period 永远不会有 locked 行，`isLocked` 恒 false，「账期锁定」仅存在于代码。且 `create:58` tenantId 硬编码 1L（多租户错挂）。建议：补确认/锁定端点或删除该死功能。
6. **[P1] 手工抄表录入缺站点守卫（跨租户写）**：`ManualMeterService.create:30-42` 未调 `TenantContext.assertSiteVisible`（对照同文件 `page:55` 有），`BillingController.createMeter:160-164` 仅角色校验——租户 A admin 可向租户 B 站点插手工抄表行（污染台账，若未来接线计费则为跨租户计费操纵面）。建议：create 补 assertSiteVisible。
7. **[P1] 无方案站点静默按 site=0「深圳工业分时电价」计费**：`TariffQueryService.findEffectiveScheme:139-146` 与 `TariffSnapshotService.findEffectiveIncludingDefault:179-197` 对任何站点回退 site 0 种子方案（V2:79-95，含需量 38 元/kW），账单无任何字段标注「使用了兜底价」，仅计算日志可见；用户以为按自己谈定电价结算，实际被默认价计费。建议：兜底时在 bill_daily/bill_item 留 price_source 标记（参照 V18 对 vpp 的做法）或直接拒绝出账。
8. **[P1] TOU 时段重叠后端零校验，命中顺序不确定**：`TariffSchemeService.addPeriod:292-303` 不校验与既有时段重叠（前端自注「后端未做，前端兜底」`TariffSchemes.vue:515-517`，但 API 直调可绕过）；计费 `TariffQueryService.java:63-68` selectList 无 ORDER BY，`TouTariffEngine.match:64-72` 取「第一个」命中 → 重叠区间计价结果随数据库返回顺序漂移（同一份数据两天的账单可能不同）。建议：addPeriod 做重叠校验 + 计价前按 start_time 排序。

### P2（一般）

1. **[P2] periodType 无白名单，非法值静默归入平段**：`TouPeriodRequest.java:17-18` 无白名单；引擎 `TouTariffEngine.java:44-48` `default -> flat`。录入 "sharp"/"尖"/大小写变体时金额仍按 price 计算，但峰平谷电量归类错 → bill_daily.peak/flat/valley_kwh 及依赖其的报表失真。也不支持国内常见的「尖」时段类型。
2. **[P2] 时段 24h 覆盖缺口仅 log.warn 后按 0 元计费，用户无感知**：`TariffQueryService.warnCoverageGaps:162-170`、`TouTariffEngine.java:50-53`。缺口时段电量漏计电费只留日志，账单照常出。建议：账单生成时把缺口写入 bill_item 或告警。
3. **[P2] 需量口径=瞬时 activePower 最大读数，非 15min 滑差平均需量**：`TelemetryTariffComputeServiceImpl.java:76`（`queryMaxMetric` MAX(value)）。与国内两部制需量计费惯例（15 分钟平均需量、超过变压器容量惩罚等）不符，瞬时尖峰会导致需量电费偏高；类注释已声明口径，但资金上对客户不利。
4. **[P2] 需量电价缺配置时静默回退固定 38 元/kW 计费**：`TouComputeResult.java:23` + `TelemetryTariffComputeServiceImpl.java:104-114` 仅 warn。站点未配需量价却按 38 元出需量电费，账面无标记（对照 V18 为 vpp 加了 price_source）。建议落 price_source 字段。
5. **[P2] 种子数据 end_time='24:00' 经 pgjdbc 映射为 LocalTime.MAX，产生 1 分钟覆盖缺口与恒定误报**：V2:89 `(1,'flat','19:00','24:00',...)`；pgjdbc 42.7.14 `TimestampUtils.toLocalTime` 对字符串 "24:00:00" 特判返回 `LocalTime.MAX`（javap 确认）；`warnCoverageGaps` 按 `Duration.toMinutes()` 计算该段为 299 分钟而非 300 → 默认方案合计 1439<1440，**每次计费恒报「未覆盖 24h」误警**；若未来出现非整点区间（如 23:59:59 后），该尾段电量按 0 计。前端注释与 `fmtClock`（`format.ts:31-34`）三处口径（DB 24:00 / Java LocalTime.MAX / 前端 ≥'23:59:59'）拼凑。建议种子改 '23:59:59' 并统一约定。
6. **[P2] 时区处理依赖 JVM 默认值**：`TelemetryTariffComputeServiceImpl.java:62-63` 用 LocalDateTime 桶切分；`device_telemetry.time` 为 TIMESTAMPTZ（V1:150），比较依赖会话时区；仓库无任何 TZ 配置（application*.yml 无 timezone、deploy 无 TZ）。跨时区部署/夏令时地区站点日切边界（00:00）会整体漂移，账单归属错日。
7. **[P2] 删除站点方案遗留孤儿阶梯/需量行**：`TariffSchemeService.delete:263-271` 只删 tariff_tou_period + tariff_scheme（对照 `deleteTemplate:144-157` 三表齐删）。tariff_step/tariff_demand 无 FK 级联，孤儿行累积；`assertPricingEditable` 挡住快照方案，但未快照方案删除后脏数据留存。
8. **[P2] 月账单重算物理删旧单，无 superseded/冲正链**：`BillMonthlyService.java:91-96` deleteById 物理删（bill_monthly 无 deleted 列，V1:211-218），与日账单的「superseded 保留 + reversed_of」溯源设计（V19）不对齐——月账单金额一旦重算，历史口径不可追溯。
9. **[P2] mode 无白名单校验**：`TariffSchemeRequest.java:22-24` 仅 @NotBlank；写入任意 mode 后活表/快照路径均在计费时抛「未知计费模式」（`TariffQueryService.java:90,109`）→ 方案保存成功、计费必失败，错误暴露滞后到账单任务。
10. **[P2] copyFromTemplate 只校验模板有 TOU 时段，stepped/demand 模板可为空引用**：`TariffSchemeService.java:175-179` 仅 periods.isEmpty 拦截（tou 专用）；stepped 模板无阶梯、demand 模板无需量价都能复制成功，下游计 0 元电费（仅引擎 warn）。
11. **[P2] 月账单导出无角色注解 + 无分页全量导出**：`BillingController.exportMonthly:192-195` 仅登录即可；`BillMonthlyService.excelRows:226-241` year=null 时导出全部可见站点全部月份。只读角色可拉走全部账单金额数据（有租户过滤，无越权，但最小权限缺失）。
12. **[P2] billVersion 全靠用户手输，重复版本号静默复用旧账单**：重算入口 `BillAdminTab.vue:20-23` 用户手输版本号；后端 `latestVersion`（`BillingJobService.java:261-270`）无 HTTP 端点；幂等命中返回旧 success 记录（`executeIdempotent:89-93`），前端展示「success+旧金额」，用户以为重算成功实际未执行。建议：暴露 latestVersion 或「自动 +1」参数。

### P3（轻微）

1. `DailyBillRequest`/`MonthlyBillRequest` 零校验注解且 controller 无 @Valid（`BillingController.java:56,88`）：siteId/date null → `billing_job.period` NOT NULL 插入失败变 500（`BillingJobService.claim:177-197`），留垃圾报错路径。
2. `ManualMeterRequest.kwh` 无非负校验（`ManualMeterService.create:31-33` 只查 null），可录负读数。
3. 阶梯档两个 null upperKwh（双「上不封顶」）排序不稳定（`SteppedTariffEngine.java:27-30` nullsLast），末档取价不确定。
4. stepIndex 无唯一约束（V1:179-186）且引擎完全忽略 stepIndex（按 upperKwh 排序），界面显示档位号与实际计费档序可不一致。
5. 快照版本号 max+1 并发竞态（`TariffSnapshotService.java:120-133`），靠 `UNIQUE(site_id,version_no)`（V7:36）兜底失败重试，无预检。
6. `runDailyBill` 账期锁检查与执行之间存在 TOCTOU 窗口（`BillingJobService.java:60-62`）。
7. 日账单生成失败只能等月汇总 backfill 补齐（次日 00:30 只跑新一天，`BillScheduleService.java:61-63`），缺口最长潜伏一个月。
8. `bill_item.bill_type` 注释含 monthly 但无写入方（`BillDailyService.saveItem:110-125` 仅 daily；月账单不落明细）。
9. `TariffSnapshotService.snapshotCurrent:61-64` 无调用方（死代码），且其 LocalDate.now() 口径若被误用于历史补算会锁错费率。
10. `TariffSchemeRequest.effectiveDate` 可空 → 方案永不生效（`findEffectiveScheme` le 比较 null 恒 false，`TariffQueryService.java:128-135`），前端仅显示 '--'，用户难自查。
11. 快照 demand 只取第一条 max 型（`TariffSnapshotService.java:231-240` get(0)），多行 max 配置时取价任意（活表 LIMIT 1 无 ORDER BY 同样任意，`TelemetryTariffComputeServiceImpl.java:108-110`）。
12. `queryMaxMetric` 窗口右开（`time < dayEnd`，`TelemetryTariffComputeServiceImpl.java:271-275`），恰在 24:00 的需量读数不入当日，与电量差分口径（闭区间）不一致。
13. 定时任务逐站点串行，站点多时 00:30 批次耗时长，压缩 00:40 收益任务的可用前置时间（无并发，仅架构提示）。

### 前后端契约不一致（专项）

1. **时段结束时刻三端口径不一**：DB 种子 `24:00`（V2:89）↔ 后端 LocalTime `23:59:59.999999999`（pgjdbc 特判）↔ 前端约定上限 `23:59:59`（`tariffScheme.ts:25`）并用 `fmtClock ≥'23:59:59'` 显示回 24:00（`format.ts:31-34`）。当前小时桶计费恰好不踩雷，但属隐性耦合（见 P2-5）。
2. **跨零点时段能力不一致**：后端引擎支持跨天时段（`TariffPeriod.java:26-34` end≤start 跨天判定），前端禁止录入跨零点（`TariffSchemes.vue:526-528`「不支持跨零点」）→ 国内典型「谷 23:00-次日07:00」只能拆两段维护；若模板/种子含跨天段，客户侧无法维护同构数据。
3. `api/tariffScheme.ts` `TariffScheme` 接口缺 `isTemplate` 字段（后端实体返回该字段），前端在页面用本地 `isTemplate` 表单变量模拟模板/方案分流（`TariffSchemes.vue:429,451,474`）——功能正常但类型契约不完整。
4. `api/billingAdmin.ts` `BillDaily` 接口缺 `snapshotId/jobId/billVersion/status/generatedBy`（V19 新列）——账单列表不展示快照溯源，用户无法从页面核对「本单用了哪版费率」（后端已落库却无出口）。
5. `composition` 端点项 name「套利收益/需量管理收益」（`BillingController.java:146-147`）与 bill 字段 energyFee/demandFee（电度电费/需量电费）语义存在包装差异，前端按 code 匹配不受影响（`billing.ts:3-10` 一致）。
6. 其余核对一致：`generateMonthlyBill` 字段名 `yyyyMM`（前端已注释对齐 `billingAdmin.ts:72-74`）；月账单/日账单分页结构 `records/total` 对齐 `Page` 序列化；`copyTariffTemplate` query 参数 `siteId` 与后端 @RequestParam 一致。

## 6. 审计小结

计费骨架（快照锁定、幂等引擎、日账单冲正链、日账单连续性校验、BigDecimal+HALF_UP 金额计算）质量高于平均水平，P0 级资损缺陷未发现。资金链路的主要风险集中在**配置面校验缺口**（负单价、时段重叠、mode 白名单）与**兜底计费的静默性**（site 0 回退、38 元/kW 兜底、24h 缺口计 0），以及**账期锁定闭环缺失**（状态机无入口 + 月汇总绕锁）。建议优先修复 P1-1/2/8（计费口径篡改面）与 P1-3（demand 死路），并为兜底计费补 price_source 类溯源标记。
