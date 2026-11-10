# 切片10：看板/报表/大屏 走查报告

审计范围：`backend com/energy/dashboard/**`、`com/energy/report/**`、`frontend/src/views/dashboard|bigscreen|report/**`、`api/dashboardConfig.ts`、`api/report.ts`、Flyway V23/V30/V31 及相关迁移（V5/V13/V34/V36/V37）、聚合底座（V5 + TimescaleContinuousAggInitializer + TelemetryAggRefreshService）。所有证据均实读源码。

## 1) 功能清单（用户视角）

| # | 功能 | 入口 | 说明 |
|---|------|------|------|
| 1 | 首页概览 | views/dashboard/Index.vue | 今日收益/变压器负荷/储能SOC/今日充电量 4 KPI + 近24h功率曲线（负荷/光伏/电网）+ 峰平谷电量构成 + 活动告警列表，60s 轮询，支持超管带 tenantId 下钻 |
| 2 | 数据大屏 | views/bigscreen/BigScreen.vue（/bigscreen） | 1920×1080 等比缩放；按发布布局渲染 7 类卡片（power-curve/composition/ranking/soc/load/kpi/alerts）+ 任意多张 cptrend 虚拟点位卡；无配置回退内置布局；60s 轮询 + SSE `telemetry.tick` 即时重拉；白标标题 |
| 3 | 大屏设计器 | views/dashboard/Designer.vue（/admin/dashboard-designer） | Pointer 拖拽移动/缩放卡片、属性编辑（cptrend 选站点+点位）、草稿保存/发布两态，发布后大屏生效 |
| 4 | 可配置看板 API | /api/dashboards | 列表/默认看板/新建/存草稿/发布；布局 JSON 服务端校验（类型白名单、单实例去重、画布越界、cptrend 必带 code） |
| 5 | 报表中心 | views/report/Custom.vue（/reports） | 站点报表模板 CRUD（行=指标 ref+agg，列=完整自然日）、JSON 预览（缺数格显示 —）、EasyExcel 导出 |
| 6 | 充电站看板数据源 | /api/dashboard/evcs-* | 光储充总览/营收/储能充放电计划/桩监控 4 端点（页面在 evcs 切片） |
| 7 | 排行/走势数据源 | /api/dashboard/site-revenue-ranking、revenue-monthly、energy-ranking | 大屏站点收益排行、月收益走势、近 N 天站点用电量排名 |
| 8 | 遥测聚合底座 | V5 + TimescaleContinuousAggInitializer + TelemetryAggRefreshService | TimescaleDB 连续聚合（hourly 3 天窗口/5min、daily 7 天窗口/30min）；无 TS 时 PG 物化视图 + 每 5 分钟 REFRESH；`hourly_telemetry_agg`/`daily_telemetry_agg` 双路径同名 |

## 2) 端点清单

登录鉴权：无方法级 @SaCheckLogin；`SaTokenConfigure.addInterceptors`（common/config/SaTokenConfigure.java:55-57）对 `/api/**` 全量 `StpUtil.checkLogin()`，ANON 白名单不含本切片路径。模块门：`TenantModuleInterceptor` + `ModuleAccessRules`（引用行号见 R 列）。站点隔离在 Service 层 `TenantContext.assertSiteVisible` / `visibleSitesClause()`。

### DashboardController（/api/dashboard，controller/DashboardController.java）

| 方法 | 路径 | 权限注解/模块 | 入参 | 返回 | Service 调用 |
|------|------|--------------|------|------|--------------|
| GET | /api/dashboard/site-revenue-ranking | 模块 bigscreen（ModuleAccessRules.java:73） | `days:int` 默认7，无上限 | `Result<List<{name,value}>>` | siteRevenueRanking(days) |
| GET | /api/dashboard/revenue-monthly | 模块 revenue（:72） | `year:int` 可空（默认当年） | `Result<List<{month,value}>>` | revenueMonthly(year) |
| GET | /api/dashboard/energy-ranking | 模块 energy（:71） | `days:int` 默认7，钳位 [1,90] | `Result<List<{name,value}>>` | energyRanking(days) |
| GET | /api/dashboard/evcs-overview | 模块 evcs（:67） | 无 | `Result<Map>`：todayRevenue/todayChargeKwh/chargerUtilPct/storageSoc(+Stale)/hours/chargePower/items | evcsOverview() |
| GET | /api/dashboard/evcs-revenue | 模块 evcs（:67） | `mode:"day"|"month"` 默认day | `Result<Map>`：list/date/kwh/elecFee/serviceFee/total、dayLabels/dayValues/dayUnit/dayDesc、monthLabels/monthValues、dataDate/stale | evcsRevenue(mode) |
| GET | /api/dashboard/evcs-storage | 模块 evcs（:67） | `siteId:Long` 可空 | `Result<Map>`：soc/socStale/plan[{period,chargeKw,dischargeKw}] | evcsStorage(siteId)，assertSiteVisible |
| GET | /api/dashboard/chargers | 模块 evcs（:68） | 无 | `Result<List<{id,name,status,powerKw,todayKwh,kwhDate,lastReportMinAgo}>>` | chargerList() |

### DashboardConfigController（/api/dashboards，DashboardConfigController.java）

| 方法 | 路径 | 权限注解/模块 | 入参 | 返回 | Service 调用 |
|------|------|--------------|------|------|--------------|
| GET | /api/dashboards | 模块 bigscreen（ModuleAccessRules.java:126） | 无 | `Result<List<DashboardConfig>>` | list()：tenant 过滤（DashboardConfigService.java:47-51） |
| GET | /api/dashboards/default | 同上 | 无 | `Result<DashboardConfig|null>`（id 最小一条，:62-65） | defaultBoard() |
| POST | /api/dashboards | 同上 | body Map：name（1-128字）、draftJson | `Result<DashboardConfig>`；同名 409 | create()，@Transactional，validateLayout |
| PUT | /api/dashboards/{id}/draft | 同上 | body Map：draftJson | `Result<DashboardConfig>` | saveDraft()：mustGetOwned（租户不符 404） |
| POST | /api/dashboards/{id}/publish | 同上 | 无 | `Result<DashboardConfig>`；draft→published 原子复制 | publish()，@Transactional |

### ReportController（/api/reports，ReportController.java）

| 方法 | 路径 | 权限注解/模块 | 入参 | 返回 | Service 调用 |
|------|------|--------------|------|------|--------------|
| GET | /api/reports/templates | 模块 reports（ModuleAccessRules.java:124） | `siteId:Long` 必填（assertSiteVisible） | `Result<List<ReportTemplate>>` | listBySite()：site+tenant 过滤，逻辑删自动过滤 |
| POST | /api/reports/templates | 同上（**无角色注解，见 P1-1**） | body ReportTemplate：siteId/name(1-128)/rowsJson(≤4096字、≤50行、ref 正则 `[a-zA-Z0-9_.]{1,64}`、agg∈SUM/AVG/DELTA) | `Result<ReportTemplate>`；同名 409 | create()，validate+parseRows+assertSiteVisible |
| PUT | /api/reports/templates/{id} | 同上 | 同上（siteId 必填但不生效，模板绑定站点不可换） | `Result<ReportTemplate>` | update() |
| DELETE | /api/reports/templates/{id} | 同上 | path id | `Result<Void>` | delete()：逻辑删（全局 logic-delete-field: deleted，application.yml:29） |
| GET | /api/reports/{id}/preview | 同上 | `siteId`、`start:LocalDate`（含）、`end:LocalDate`（不含） | `Result<{columns:[日期],rows:[{label,ref,agg,values}],note}>` | generate()：窗口≤366天 |
| GET | /api/reports/{id}/export | 同上 | 同上 | xlsx blob（EasyExcel 动态表头：首列日期+行指标列；Content-Disposition RFC5987） | generate() + mustGetOwnedForExport() |

### 经 RevenueController 暴露（数据源在 DashboardQueryService，revenue/controller/RevenueController.java:85-110）

- GET /api/revenue/overview（模块 dashboard/energy/revenue/bigscreen 任一，ModuleAccessRules.java:75）→ overview()
- GET /api/revenue/power-curve（:76）→ powerCurve()
- GET /api/revenue/energy-composition（:77）→ energyComposition()
- 三者均带 `tenantId` 可选参数：非空时 `SiteScopeSupport.withTenantSiteScope` 校验 SUPER_ADMIN 后临时切换租户站点上下文（SiteScopeSupport.java:30-56，fail-closed）。

## 3) 核心业务逻辑逐步说明

### 3.1 聚合口径（DashboardQueryService.java，JdbcTemplate 直查）

1. **可见站点过滤**：`visibleSitesClause()`（:1086-1095）——null=超管不过滤；空集合 fail-closed `AND 1=0`；非空 `AND site_id IN (…)`，参数经 `addVisibleSiteParams`（:1100-1106，BigDecimal 传参）按拼接顺序追加。"最近账单日"类查询子查询与外层各带一份过滤（:81-86、:664-671），避免受限用户在全局最新日无自家数据时静默 0。
2. **设备口径**：`devicesByCategory`（:1047-1069）按 product_template.category 找设备并叠加可见站点过滤（V2 物模型 P0 越权修复注释 :1058-1060）；`latestSoc`/`transformerLoadPct`/`chargerList` 用 `DISTINCT ON (device_sn) … ORDER BY device_sn, time DESC` 取每设备最新读数。
3. **新鲜度**：`FRESH_WINDOW=2h`（:53）。离线/读数过旧不静默 0：SOC/负荷率/桩功率返回 null 并带 `*Stale=true`（:65-69、:850-852）；`isFresh`（:963-966）要求 DB 时间戳晚于 now-2h（约定 DB 与 JVM 同区 GMT+8，V3 迁移统一无时区 timestamp）。
4. **"今日"口径**：种子/演示数据只到昨天 → 全部"今日"类指标取「最近一个有数据的自然日」：`latestTelemetryDay`（:975-982）限定近 14 天窗口防全表扫；充电量 chargeKwh 是当日累计值，取每桩当日 MAX 再 SUM（:189-206）。
5. **滚动窗口与水位回退**：`trailingWindow`（:255-269）= 当前整点+1h 往前 24h；窗内 activePower 无数据（水位 >30 天前或无）时回退「最近水位」重建窗口并 `stale=true`，前端据 dataDate/stale 提示非实时。水位锚定 activePower 防散点指标（anonProbe）带偏。
6. **hourlyAgg 双层查询**（:313-350）：主路径查 `hourly_telemetry_agg`（TS 连续聚合 / PG 物化视图，列 avg/max/min/sum_value，bucket=小时）；对「最近两小时桶」（`end > now.truncated(hour)-1h`，对应 TS end_offset=1h / 兜底 5min 刷新）再查原表覆盖，保证尾部实时性。AVG 语义=各设备小时均值**跨设备求和**（站点总功率，:276-277），SUM=各设备小时增量求和（:290-292）。
7. **曲线合成**：powerCurve（:217-244）grid = 负荷 + 储能充电 − 光伏 − 储能放电（chargeKwh/dischargeKwh 为小时增量 kWh，1h 桶内数值等于平均 kW）。
8. **峰平谷构成**：energyComposition（:572-587）取 bill_daily 最近「有电量」账单日（子查询过滤三段之和>0，跳过零电量账单）。
9. **桩利用率**：chargerUtilPct（:706-723）= 最近数据日各桩「小时均值功率>0」的桩小时数 ÷（桩数×24）。
10. **储能计划推导**：evcsStorage（:881-904）由生效费率方案 TariffTouPeriod 峰平谷时段合并连续同类段（mergePeriods :910-930）；'24:00' 经 pgjdbc 读为 23:59:59.999999999 或 LocalTime.MIN，均还原为 24 点；谷段功率=时段内实测充电均值、峰段=放电均值、平段 0（appendPlanRow :935-945）。
11. **报表序列**：`hourlySiteSeries`（:391-435）站点全部设备按桶 GROUP BY（SUM=sum_value/AVG=avg(avg_value)/MAX/MIN），null 保留为"无数据"不补 0（:412）；盲区同口径原表覆盖。`dailySiteSeries`（:455-527）只输出完整自然日：SUM=24 桶求和、AVG=日内小时均值简单平均（未按样本加权，页脚声明）、MAX=当日最大（表码累计值，任一小时有值即可）、DELTA=日内 MAX 序列最大值 − MIN 序列最小值（表码日增量；V37 实证 SUM 表码会得 4700 万 kWh 荒谬值）。
12. **金额精度**：SQL 内 `round(x.v,2)` 或 Java `round2`（BigDecimal.valueOf(double) 中转，:1118-1120）；SUM 金额经 `queryForObject(Double.class)`（:90）double 承载（见 P2-6）。

### 3.2 看板草稿/发布流（DashboardConfigService.java）

1. 布局 JSON `{cards:[{id,type,title,x,y,w,h,opts}]}`，画布 1920×1080（:41-42）。
2. `validateLayout`（:110-152）：JSON 合法性→cards 数组→卡片 id 非空/≤64/去重→标题≤64→type 白名单（:35-36，8 类）→单实例类型去重（:38-39）→坐标越界（**long 运算防 int 溢出旁路**，:142-147）→cptrend 必带 opts.code（:148-150）。
3. `create`（:67-83）：name 校验→validateLayout→insert（DuplicateKeyException→409 同名）。tenantId 取 `currentTenantId()`（null 兜底 1L，:154-157）。
4. `saveDraft`（:86-94）：mustGetOwned（:53-59，租户不符 404）→validateLayout→全量替换 draft_json。
5. `publish`（:97-107）：mustGetOwned→validateLayout(draft)→published_json=draft_json+publish_time，单行 update 原子完成；已发布看板保存新草稿不影响线上布局（两态分离，前端 parseLayout 读 published / parseDraft 读 draft，dashboardConfig.ts:77-98）。
6. 默认看板=list() 第一个（id 升序，:62-65）；大屏与设计器共用该条。

### 3.3 报表生成/导出（ReportService.java / ReportController.java）

1. generate（:101-146）：mustGetOwned（租户 404 + assertSiteVisible）→siteId 必须等于模板绑定站点（:105-107）→窗口校验（end>start 跨至少一个自然日、≤MAX_WINDOW_DAYS=366，:112-118）→列=完整自然日序列→每行指标调 `dailySiteSeries`（DELTA 行=MAX+MIN 两次 hourlySiteSeries）→值 setScale(2,HALF_UP)，缺数 null→note 声明口径（:142-145）。
2. 行定义校验 parseRows（:171-200）：rowsJson≤4096 字、1-50 行（MAX_ROWS）、ref 正则白名单（防注入/防任意 metric 扫描）、agg 枚举。
3. 导出（ReportController.java:77-116）：复用 generate 结果→动态表头（日期 + 各行 label，AVG 行加"(均值)"后缀 :118-122）→EasyExcel 流式写响应流；文件名 URLEncoder + RFC5987（:107-111）。前端 blob 响应里 JSON 错误信封会被 request.ts:96-117 解析并按业务错误抛出（不会把错误存成 .xlsx）。
4. 模板 update 不改 siteId（绑定站点不可换），但 validate 仍要求 body.siteId 非空（:203-205）——前端编辑时透传原值。

### 3.4 定时任务 / 启动任务 / 事件流

| 任务 | 触发 | 内容 |
|------|------|------|
| TelemetryAggRefreshService.refreshAggs | @Scheduled fixedRate 5min，delay 60s（TelemetryAggRefreshService.java:26） | `SELECT refresh_telemetry_aggs()`：无 TS 时 REFRESH MATERIALIZED VIEW CONCURRENTLY hourly/daily（V5:112-124）；TS 时函数内探测为空操作。失败仅 warn 不中断 |
| TimescaleContinuousAggInitializer | ApplicationRunner（TimescaleContinuousAggInitializer.java:35） | 有 TS：清旧策略/同名视图→建 hourly 连续聚合（time_bucket 1h，avg/max/min/sum/count，:57-71）与 daily（基于 hourly 再聚合，:74-88）→add_continuous_aggregate_policy：hourly start_offset 3d/end_offset 1h/5min（:91-93），daily 7d/1d/30min（:94-96）→CALL 初始物化（{call} 转义绕 pgjdbc CALL 改写坑，:99-104） |
| 大屏刷新 | 前端 usePolling 60s（BigScreen.vue:360）+ SSE | `subscribeRealtime('telemetry.tick')` → loadData() 重拉 overview/power-curve/composition/ranking+告警（:362-364）；页面隐藏轮询暂停（usePageData.ts:48-51） |

事务边界：DashboardConfigService/ReportService 写方法均 @Transactional（单表单语句，粒度合理）；DashboardQueryService 只读无事务。MQTT/Kafka：本切片无直接消费/生产。

## 4) 数据流

```
[首页] Index.vue ─api/revenue.ts(getOverview/getPowerCurve/getEnergyComposition)
      → RevenueController(/api/revenue/*, SiteScopeSupport 超管下钻)
      → DashboardQueryService → JdbcTemplate → revenue_daily / bill_daily /
        device_telemetry / hourly_telemetry_agg / site / device_instance / product_template
      ─api/alert.ts(listAlerts, page/size 映射 :41-42) → AlertRecordController(另一切片)

[大屏] BigScreen.vue ─api/revenue.ts 同上
      ─request 直调 GET /api/dashboard/site-revenue-ranking?days=7
      ─request GET /api/alert/records?status=active&page=1&size=10
      ─api/dashboardConfig.ts(getDefaultDashboard) → DashboardConfigController.defaultBoard
      ─api/realtime(subscribeRealtime) → SSE /api/realtime/stream(pub, ModuleAccessRules.java:133)
      ─api/site(getPublicWhiteLabel 匿名公开读)
      └ cptrend 卡 → components/CptTrendCard.vue → api/computedPoint(compute 模块接口)

[设计器] Designer.vue ─api/dashboardConfig.ts(saveDashboardDraft/publishDashboard)
      → DashboardConfigController → DashboardConfigService → dashboard_config 表
      ─api/site(listSites)/api/computedPoint(listComputedPoints, cptrend 点位下拉)

[报表] Custom.vue ─api/report.ts → ReportController(/api/reports/*)
      → ReportService(mapper: report_template) + DashboardQueryService.dailySiteSeries
      → hourly_telemetry_agg / device_telemetry；导出走 EasyExcel→HTTP blob
```

数据库对象：`dashboard_config`（V30:21-31，UNIQUE(tenant_id,name)，种子 V31）、`report_template`（V30:6-18，唯一索引改部分索引 WHERE deleted=0，V34:10-11）、`revenue_daily`/`bill_daily`（V1:275-286/196-209）、`device_telemetry`（V1:149-154，TIMESTAMPTZ→V3 统一转 TIMESTAMP Asia/Shanghai；索引 (device_sn,metric,time) V13:36-37 + (device_sn,time DESC) V5:127-128）、聚合层 `hourly_telemetry_agg`/`daily_telemetry_agg`（TS 连续聚合或 PG 物化视图，双路径同名，V5:66-108）、`site.transformer_kva`（V1:90）、`device_instance.site_id NOT NULL`（V1:124）、tariff_scheme/tariff_tou_period（计划推导）。菜单种子：报表中心(71)/大屏设计器(72)（V31:7-14）。

## 5) 问题清单

### P1（严重）

1. **[P1] 报表模板与看板配置的写端点缺少角色校验，与权限声明不符**
   - 证据：`ReportController.java:46-60`（POST/PUT/DELETE 模板）与 `DashboardConfigController.java:40-55`（create/saveDraft/publish）均无 `@SaCheckRole`；而全仓写端点惯例是 `@SaCheckRole({"SUPER_ADMIN","admin"}, OR)`（如 DeviceInstanceController.java:55、ComputedPointController.java:42-57）。三处注释明示写操作应限管理员：`ModuleAccessRules.java:114`（"写端点另加 @SaCheckRole(admin) 控制角色"，:124 "模板写另加 admin 角色"）、`ReportController.java:31`（"写归后台"）、`DashboardConfigController.java:19`（"读写归 bigscreen/admin"）。ModuleAccessRules 仅按 HTTP 方法区分读写（read/write 规则），本切片两条规则用的是 `any()`（不分读写）。
   - 影响：开通 reports/bigscreen 模块的租户内**任意普通用户**可直接调 API 创建/篡改/删除报表模板、改写并发布大屏布局（前端路由 roles:['admin']（router/index.ts:238）只是 UX 不构成安全边界——TenantContext.java:86 自证）。
   - 建议：两个 Controller 的写方法补 `@SaCheckRole(value={"SUPER_ADMIN","admin"}, mode=SaMode.OR)`。

### P2（一般）

2. **[P2] /revenue/overview 缺 dataDate 字段，前端契约落空**
   - 证据：`DashboardQueryService.java:60-72`（overview 返回键不含 dataDate）；前端 `api/revenue.ts:14`（`dataDate?: string`）与 `views/dashboard/Index.vue:133-136`（dateExtra 副标注）依赖它。
   - 影响：首页"数据日期"副标注永不渲染（静默失效）。
   - 建议：overview() 补 `dataDate`（复用 latestTelemetryDay 口径）或删前端展示位。
3. **[P2] site-revenue-ranking 的 days 无上限，慢查询/DoS 面**
   - 证据：`DashboardController.java:34` 仅 `defaultValue="7"`；`DashboardQueryService.java:594-597` 只钳下限（<1→7），无上限。同文件 energyRanking 有 90 天上限（:632-635）。
   - 影响：`days=999999` 使 revenue_daily 全表聚合；大屏公开度低但租户内可被滥用。
   - 建议：与 energyRanking 同口径加上限。
4. **[P2] 24h 曲线盲区覆盖口径与聚合层不一致（AVG 语义突变）**
   - 证据：聚合层 AVG=各设备小时均值、由 `hourlyAvg` 跨设备**求和**（`DashboardQueryService.java:276-277,284-287`）；盲区回退 `recentFromRaw` 对同桶做**全局 avg(value)**（:368-373 GROUP BY 1）后 `fresh.put` 直接覆盖整桶（:341-344）。SUM 路径两口径一致，AVG（负荷/光伏/充电功率曲线）在盲区桶（最近 1-2 小时）数值从"站点合计"突变为"站点平均"。
   - 影响：多电表站点曲线尾段功率骤降一个数量级（N 台表时 ≈ ÷N），大屏/首页曲线尾部失真。
   - 建议：recentFromRaw 按 (bucket, device_sn) GROUP BY 后在 Java 侧跨设备求和，或 SQL 用 `SUM(avg)` 子查询对齐。
5. **[P2] TS 连续聚合 start_offset 窗口造成停机空洞不可回补**
   - 证据：`TimescaleContinuousAggInitializer.java:91-96`：hourly start_offset=3 天、daily=7 天。策略只刷新滚动窗口，无重试更老区间的机制（初始 CALL 仅首次全量）。
   - 影响：应用/采集停摆超过 3 天（hourly）/7 天（daily）后，停摆区间桶永不物化；报表（最长 366 天）与曲线在这些日期永久空白，重启也无法补。
   - 建议：启动时对 [watermark, now] 显式 CALL refresh_continuous_aggregate 补洞，或调大 start_offset 并接受刷新成本。
6. **[P2] 兜底 PG 物化视图全量重算的慢查询风险**
   - 证据：V5__timescale_or_partition.sql:69-80：物化视图定义无时间界（全表 GROUP BY bucket,sn,metric）；`TelemetryAggRefreshService.java:26-29` 每 5 分钟 `REFRESH MATERIALIZED VIEW CONCURRENTLY` ×2；`refresh_telemetry_aggs` 失败仅 warn（:30-33）。
   - 影响：无 timescaledb 的部署下，遥测过亿行后每 5 分钟两次全表聚合，CPU/IO 尖峰、刷新滞后使看板数据陈旧；失败只留 warn 日志无告警。
   - 建议：物化视图按近期窗口过滤（如 WHERE time >= now()-interval '7 days'）+ 老数据由 daily 层补；刷新失败接入告警。
7. **[P2] 金额聚合以 double 承载**
   - 证据：`DashboardQueryService.java:90`（queryForObject Double.class）、:673-674、:775-779、:1023-1024（NUMERIC→double 中转再累加/round2）；DB 列 NUMERIC(14,2)（V1:280-284）。
   - 影响：展示场景误差在分位以内可接受，但"今日收益/营收排行"为金额口径，double 累加有精度漂移；报表/结算链路若复用该口径会放大。
   - 建议：金额路径换 BigDecimal（queryForMap 取 BigDecimal，SQL 端已 round 的场景可保留）。
8. **[P2] 大屏 SSE 驱动的重查询风暴**
   - 证据：`BigScreen.vue:362-364`：每次 `telemetry.tick`（注释自述 ≥1s 一次）→ loadData() 并行 4 个接口（overview/power-curve/composition/ranking，:295-300），其中 overview/power-curve 含 DISTINCT ON 全表最近读数扫描与聚合层查询；loadData 无在途去重，与 60s 轮询叠加。
   - 影响：多块大屏 + 秒级遥测时后端聚合查询 QPS = 4×N，DB 压力线性放大。
   - 建议：前端节流（如 ≥10s 才重拉）或后端将 tick 事件降频；loadData 加在途标志。
9. **[P2] 报表默认窗口计算用 UTC（toISOString）**
   - 证据：`Custom.vue:119-121`：`d.toISOString().slice(0,10)` 生成 start/end；GMT+8 下每天 00:00-08:00 UTC 日期比本地早一天。
   - 影响：默认窗口在凌晨比预期偏移一天（因后端仅出完整自然日，当日列恒为 —，实际数据无差但列集与用户预期漂移，8 点前后行为不一致）；同类写法易被复制到有实质影响的场景。
   - 建议：用本地日期格式化（如 `d.toLocaleDateString('sv')` 或手写 yyyy-MM-dd）。

### P3（轻微）

10. **[P3] revenueMonthly 的 year 无界**：`DashboardController.java:45-47` 直接 `LocalDate.of(year,1,1)`，year 越界（负数/超大）抛 DateTimeException → 500。建议钳位 1970-2100。
11. **[P3] mergePeriods 不支持跨午夜费率时段**：`DashboardQueryService.java:916-919` s=起始小时、e=结束小时；若时段 22:00-06:00（e<s），appendPlanRow→avgRange `to<=from` 返回 0（:950-955），period 文案仍显示 "22:00-06:00" 但功率恒 0。依赖 tariff 模块禁止跨午夜配置，未在本层防御。
12. **[P3] transformerLoadPct 全站容量无过滤载入**：`DashboardQueryService.java:120-121` `SELECT id, transformer_kva FROM site WHERE transformer_kva>0` 不带租户/可见站点过滤（结果仅用于查容量数值，不泄露站名，站点量大时浪费内存）。
13. **[P3] 列表类接口无分页**：chargerList（:808-873）、dashboards list（DashboardConfigService.java:47-51）、report templates list（ReportService.java:44-50）。当前量级可接受，桩/看板数量增长后需补分页。
14. **[P3] 多看板能力前后端断裂**：后端支持 create/list（DashboardConfigController.java:40-43），前端 `createDashboard/listDashboards`（dashboardConfig.ts:57-67）零调用方；设计器只会加载"默认看板"（Designer.vue:242-253），非 tenant 1 租户无种子行时提示"无看板配置（种子缺失）"（:267-270）设计器不可用。默认看板=id 最小（DashboardConfigService.java:62-65），删除后默认漂移无提示。
15. **[P3] report_template.enabled 字段无实效**：listBySite 不按 enabled 过滤（ReportService.java:46-49），generate 不检查（:101-146），前端只在新建时硬编码 1、无展示/开关（Custom.vue:220，全文无其它引用）。
16. **[P3] V31 序列注释与实现不符**：`V31__report_dashboard_seed.sql:41-42` 注释"序列推到 2000"，实际 `setval(..., 1000, false)`（下次 nextval=1001）。无功能影响，注释误导。
17. **[P3] Index.vue 未消费 stale 标记、composition/alerts 不轮询**：`Index.vue:138-168` metricCards 只显示值，`transformerStale/socStale`（后端 DashboardQueryService.java:67-69）被丢弃，离线仅显示 '--' 无"设备离线"文案；usePolling 仅 overview+curve（:119-122），构成/告警 60s 不更新。
18. **[P3] 前端若干 Promise 无 catch**：`Designer.vue:262-297`（onSaveDraft/onPublish，拦截器已 toast，异常继续冒泡为 unhandled rejection）、`Custom.vue:251-256`（onDelete，ElMessageBox 取消即 reject）、`Designer.vue:147-155`/`Custom.vue:136-142` listSites 失败静默吞掉。
19. **[P3] 大屏布局仅启动时加载**：`BigScreen.vue:342-349` cards 只在 onMounted 拉一次，发布新布局后挂墙大屏需手动刷新才生效（数据仍自动刷新）。
20. **[P3] cptrend 卡依赖 compute 模块**：`CptTrendCard.vue:8` 调 /api/computed-points（ModuleAccessRules.java:116 归 compute）；租户开通 bigscreen 未开通 compute 时卡内请求 403，catch 后留白无提示（:59-61）。设计器也不校验模块组合。
21. **[P3] hourlySiteSeries IN(站点全部设备) 无上限**：`DashboardQueryService.java:400` 占位符数=站点设备数，数千设备站点 SQL 巨大；报表 50 行×(1-2 次)×2 段 SQL 单请求最多 ~200 条聚合查询（N+1 模式，有 MAX_ROWS=50 兜底）。
22. **[P3] 保存草稿无版本/乐观锁**：`DashboardConfigService.java:86-94` 全量替换，双管理员并发编辑互相覆盖（最后写入胜）。

### 前后端契约核查结论

- 路径级：全部对上（/dashboards、/reports、/dashboard/*、/revenue/*、/alert/records page/size 映射 alert.ts:41-42、blob 导出错误信封处理 request.ts:96-117）。无 404 级断裂。
- 字段级不一致 1 处：P2-2（overview 缺 dataDate）；语义级 2 处：P2-4（盲区 AVG 口径）、P2-9（UTC 窗口）。
- 死代码：`createDashboard/listDashboards`（P3-14）、`DashboardQueryService.hourlyAvg` 的 fn 参数与 recentFromRaw 语义差异（P2-4 相关）。

### 时区/精度专项结论

- 全库时间列无时区 timestamp（V3:13-28 Asia/Shanghai 转换），应用 GMT+8（application.yml:18），`isFresh`/水位/桶对齐均以 JVM 本地时间运算，口径自洽；`toLocalDateTime` 支持 Timestamp/LocalDateTime/OffsetDateTime 三态（DashboardQueryService.java:557-565）。唯一 UTC 违例是前端 defaultRange（P2-9）。
