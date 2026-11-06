# 12 前后端 API 契约矩阵

> 阶段 2 横切核查：frontend（Vue3 + Pinia + axios）↔ backend（Spring Boot 3.3.5）API 契约一致性。
> 基础数据：`docs/audit/backend-endpoints.tsv`（198 行）、`docs/audit/frontend-api-paths.txt`；
> 重点切片：05-billing-tariff、06-revenue-carbon、07-vpp-demand、08-evcs（资金与结算相关页面）。
> 核查日期：2026-11-05/06。

## 1. 核查范围与方法

**前端**（全部实读）：
- `frontend/src/api/` 37 个文件逐文件提取（35 个运行时模块 + request/realtime 两份 spec 测试）；
- views/stores/components 直连调用：`request.get/post` 直连 12 处（Users.vue、OperationLogs.vue、BigScreen.vue:278,299、Analysis.vue:74、ChargerMonitor.vue:97、EvcsDashboard.vue:50、EvcsRevenue.vue:70,112、StorageMgmt.vue:48、RuntimeView.vue:123,134、Report.vue:76、DeviceWizard.vue:188）+ 2 处 fetch（`components/StrategyPanel.vue:199`、`api/realtime.ts:168`）。

**后端**（全部实读）：
- 重扫全部 controller 映射注解（236 行 = 198 方法级端点 + 38 类级 `@RequestMapping` 前缀），以重扫结果为权威；
- `Result`（common/result/Result.java）、`GlobalExceptionHandler`（common/exception/GlobalExceptionHandler.java）、`BusinessException`（全库 code 分布：400×74、404×40、409×15、403×14、422×6、503×5、401×4、429×1、500×1）；
- `SaTokenConfigure` ANON 白名单、`application.yml` sa-token/jackson 配置；
- 资金相关 DTO/实体（VppSettlement、VppSigning、BillMonthly、BillDaily、RevenueDaily、EvcsPricing、Site、TariffTouPeriod/Step/Demand、EmissionFactor）与 Map 型载荷逐键比对（DemandService、CarbonService、DashboardQueryService、BillingController.composition）。

**方法**：方法级端点双向差集（前端调用全集 vs 后端 198）→ 参数名/分页形态/枚举全集/money 类型/日期格式/错误信封/blob 逐项核对 → 与切片 05/06/07/08 的契约结论对读裁定。

## 2. 逐项结论

### C1 基线数据质量（backend-endpoints.tsv）
TSV 198 行 = 160 个方法级端点 + 38 行 `REQUEST` 噪声：噪声行实为 controller 类级前缀（如 `REQUEST /api/alert/records/api/alert/records`，对应 `AlertRecordController.java:22` 类注解），生成时把"空路径方法"拼成了前缀重复行。**38 个集合端点在 TSV 中缺方法行**（GET/POST /api/alert/records、GET/POST /api/system/users、GET/POST /api/sites、GET/POST /api/devices、GET /api/operation-logs、GET /api/evcs/pricing、GET/POST /api/vpp/* 三组、GET/POST /api/work-orders、GET/POST /api/oneline、GET/POST /api/dashboards、GET/POST /api/computed-points、GET/POST /api/tariff 之外等）。重扫权威结果：**方法级端点共 198 个**。

### C2 双向比对（前端调用全集 ↔ 后端 198 端点）
- **前端调用但后端不存在：0 个**。35 个 api 模块 + views 直连 + 2 处 fetch 共约 190 个调用点全部命中后端真实端点（方法与路径逐一核对，含 `PUT /devices/strategy`↔`DeviceStrategyController.java:40`、`PUT /evcs/pricing`↔`EvcsPricingController.java:53`、`POST /vpp/settlements/{signingId}?period`↔`VppSettlementController.java:36-40`、`PUT /org|system/users/{id}/menus`↔`SystemUserController.java:110`/`OrgUserController.java:72` 等）。
- **后端存在但前端从未调用：7 个**：
  | 端点 | 判定 |
  |---|---|
  | POST /api/devices/telemetry | 故意：设备 HTTP 直连遥测（ANON 白名单 `SaTokenConfigure.java:28`，凭 API-Key） |
  | POST /api/device-auth/emqx/authn、/authz | 故意：EMQX broker 回调（ANON `SaTokenConfigure.java:24`） |
  | GET /api/billing/manual-meter、POST /api/billing/manual-meter | 故意暂缓：后端 javadoc 自述"人工抄表仅台账留存，接线与否待 Wave C"（`BillingController.java:154-161`） |
  | GET /api/devices/products/{productId}/thing-model/latest | 疑似死代码：前端用 versions/register-map，无任何调用方（认证端点，设备也无法调用） |
  | GET /api/devices/{deviceId}/strategy/evaluations | 疑似预留：AI 闭环收益评估，无前端调用方 |

### C3 分页结构比对
两种参数风格并存但两侧各自对齐，无错位：
- `page/size` 风格（默认 1/20）：`/billing/daily`（BillingController.java:71-79）、`/revenue/daily`（RevenueController.java:57-66）、`/alert/records`（AlertRecordController.java:40-49）、`/operation-logs`（OperationLogController）、`/billing/manual-meter` ↔ 前端 `billingAdmin.ts:54-63`、`dailyRevenue.ts:27-35`、`alert.ts:36-44`、`OperationLogs.vue:29-33`；
- `pageNum/pageSize` 风格（默认 1/10）：`/sites`（SiteController.java:52-58）、`/system/users`（SystemUserController.java:51-58）、`/org|system/roles`（OrgRoleController.java:40-44） ↔ `site.ts:63-65`、`Users.vue:188-196`、`role.ts:39-41`。
- 响应形态：MyBatis-Plus `Page` 序列化含 records/total/size/current/pages；前端 `PageResult<T>{records?,list?,total?}`（request.ts:40-44、site.ts:42-47）为其子集 ✓；裸数组接口（vpp 三组、devices、work-orders 等）前端类型一致 ✓。

### C4 资金字段（money）类型比对 —— 05/06/07/08 重点
- 后端全部 `BigDecimal`（VppSettlement.java:24-46、BillMonthly/BillDaily、RevenueDaily、SiteSaveReq.java:35-50、EvcsPricing、AlertRuleRequest.threshold、TariffTouPeriod.price），Jackson 默认序列化为 **JSON number**；前端全部 `number`/`number|null`（vpp.ts:22-30、billingAdmin.ts、dailyRevenue.ts、site.ts、tariffScheme.ts、carbon.ts）——**无 string/number 不匹配**。金额展示统一走 `fmtMoney`（utils/format.ts:4-10，null/undefined 安全）。
- Map 型资金载荷逐键对齐：`/billing/composition`（BillingController.java:119-159 输出 code/name/value/month）↔ `billing.ts:4-14`；`/demand/series|summary`（DemandService.java:52-70）↔ `demand.ts:3-19`；`/carbon/monthly`（CarbonService.java:124-139）↔ `carbon.ts:17-27`；`/revenue/overview`（todayRevenue/transformerLoadPct/transformerStale/soc/socStale/todayChargeKwh/dataDate）与 `/revenue/power-curve`（hours/load/pv/grid）↔ `revenue.ts:5-27`；EVCS 四端点键全对齐（见 C8 后补注）。
- `spring.jackson.default-property-inclusion: non_null`（application.yml:19）→ **null 字段整体缺键**：`VppSettlement.capacityPriceUsed/energyPriceUsed/priceSource`、`BillMonthly.status` 等前端 `| null` 字段实际到达时是 undefined；`Result.data=null` 的端点（GET /evcs/pricing、GET /tariff/sites/{id}/scheme、GET /dashboards/default、GET /devices/{id}/strategy）`data` 字段整体缺失 → 前端拿到 undefined 而非 null。已核全部调用点均为 falsy/可选链写法（Sites.vue:176 `if (p)`、TariffSchemes.vue:406-408 `r?.id`、StrategyPanel.vue:214-218、dashboardConfig.ts parseLayout `config?.`）→ **运行时安全**（07 切片结论获得实证并扩大影响面清单）。

### C5 日期时间格式
`application.yml:16-17` `date-format: yyyy-MM-dd HH:mm:ss` **仅作用于 java.util.Date，而后端 0 处使用 Date**（grep 证实）——全部实体为 LocalDate/LocalDateTime，Jackson 默认输出 ISO `yyyy-MM-ddTHH:mm:ss`（毫秒/微秒可能带小数）。前端 `fmtTime` 用 `new Date(iso)` 解析（utils/format.ts:38-41）并留 NaN 兜底 → 兼容 ✓。该 yml 配置项对 REST 契约是误导性死配置。LocalDate 字段（billDate/billMonth/dispatchDate/kwhDate/date）为 `yyyy-MM-dd` 字符串 ✓ 前端一致。

### C6 枚举值全集比对（全部一致）
| 枚举 | 后端 | 前端 |
|---|---|---|
| 告警级别 | urgent/important/info（AlertRecordVO.java:41-50 switch） | alert.ts:4-5 ✓ |
| 告警状态 | active/ack/recovered（AlertRecordService.java:71,85） | alert.ts:8 ✓ |
| 工单状态/动作 | open/processing/resolved/closed；start/resolve/close（WorkOrderService.java:138-175） | workorder.ts:14-19 ✓ |
| 工单优先级 | urgent/high/normal/low 白名单，缺省 normal（WorkOrderService.java:244-247） | workorder.ts:17 ✓ |
| 策略模式 | STANDARD_ARBITRAGE/DEMAND_PROTECTION/BACKUP_POWER/CHARGE_FIRST（V14__chain_closure_config.sql:23-31） | device.ts:20 ✓ |
| 结算单价来源 | signing/fallback（VppSettlement.java:55） | vpp.ts:28 ✓ |
| 充电桩状态 | charging/idle/offline（DashboardQueryService.java:843-860） | ChargerMonitor.vue ✓ |
| 资产档案类型 | procure/install/maintain/inspect/replace | deviceLifecycle.ts:27-34 ✓ |
| 静默时长 | (0, 10080] 分钟（AlertSilenceService.java:43-52） | 前端 30/120/480/1440 ⊂ 后端 ✓ |
| 站点类型 | factory/evcs/home（SiteController.java:53 javadoc） | site.ts:8 ✓ |
| 告警比较符 | gt/lt/eq（AlertRuleService 校验） | alertRule.ts:12 注释 ✓ |
| 需量类型 | max/forecast | tariffScheme.ts:38 注释 ✓ |

### C7 错误信封与拦截器比对（401/403/422/409/500/blob）
- 后端：`Result{code:0 成功}`（Result.java:39-49）；`GlobalExceptionHandler` 10 个 handler 全部返回 `Result.fail(...)` 且**不设 HTTP 状态码**（无 @ResponseStatus、无 setStatus，grep 证实）→ **401/403/400/404/409/422/429/500/503 全部以 HTTP 200 + 业务码下发**。
- 前端 request.ts:120-145 与之精确匹配：code 0/200 解包；401 清 token 跳登录；403 toast"无权限"；其余（含 409/422/404/429/503）toast 后端 message ✓（工单 409"处理完毕须填写处理说明"等直达用户）。
- **HTTP 状态分支为防御性死代码**：error 拦截器 401/403 分支（request.ts:154-166）实际不可达——后端永不返回非 2xx 的 401/403；代码注释自认"防御分支"（:162）✓ 可接受。网络错误/超时/未知路径 404（BasicErrorController 默认 JSON）走通用 `请求失败(status)` 分支 ✓。
- 422：仅 AI 域产生（AiForecastQueryService.java:76,81,132,144,164、LoadForecaster.java:58）→ HTTP 200 code=422；前端 `ai.ts:60-70` transformResponse 将 422 信封改写为无 code 标记对象绕过全局 toast，就地抛 `AiBusinessError` 做卡片引导 ✓ 与后端特判语义一致。**口径瑕疵**：AI 域还有 `BusinessException(404,"设备不存在")`（StrategyService.java:65）未走特判 → 用户看到全局 toast 而非卡片引导（P3-6）。
- blob：`GET /billing/export/monthly`（BillingController.java:192-226）与 `GET /reports/{id}/export`（ReportController.java:77+）失败时异常被兜底处理器转成 **HTTP 200 + JSON 信封**（未开始写响应时）；前端 `request.ts:92-118` 检测 `blob.type` 含 application/json 后解包 code/message，401 跳登录、其余 toast ✓ 与后端行为一致，不会把错误 JSON 存成 .xlsx。残余缺口：响应已部分写出（isCommitted）时后端放弃写入（GlobalExceptionHandler:153-158）→ 前端收到截断 xlsx 且 blob.type 仍是 excel → 当成功保存损坏文件（P3-7，后端既有局限）。
- SSE：`GET /api/realtime/stream`（RealtimeController.java:31）事件 connected/alert.fired/telemetry.tick/workorder.changed + `:ping` 30s 心跳 ↔ `realtime.ts:8-24` 事件全集、帧解析、90s 看门狗 ✓；token 均走 `Authorization: Bearer`（yml sa-token:35-36 ↔ request.ts:52-55、realtime.ts:168、StrategyPanel.vue:200）✓；ANON 白名单覆盖 /auth/login、/white-label/public（SaTokenConfigure.java:18-34）↔ 登录页/白标预登录调用 ✓。

### C8 EVCS/大屏 Map 载荷键比对（08 切片重点复核）
- evcs-overview：todayRevenue/todayChargeKwh/chargerUtilPct/storageSoc/storageSocStale/hours/chargePower/items（DashboardQueryService.java:685-698）↔ EvcsDashboard.vue:37-47 ✓（前端 `dataDate?` 后端未下发，前端已按可选容错 ✓）。
- evcs-revenue：list[{date,kwh,elecFee,serviceFee,total}]/dayLabels/dayValues/dayUnit/dayDesc/dataDate/stale/monthLabels/monthValues（:730-760）↔ EvcsRevenue.vue:50-64 ✓。
- evcs-storage：soc/socStale/plan[{period,chargeKw,dischargeKw}]（:881-905）↔ StorageMgmt.vue:40-45 ✓。
- chargers：[{id,name,status,powerKw,todayKwh,kwhDate,lastReportMinAgo}]（:835-878）↔ ChargerMonitor.vue:77-87 ✓（含"undefined=旧后端缺字段"的增量字段容错注释）。
- dashboard/site-revenue-ranking：`{name,value}`（:594-608）↔ BigScreen.vue:299 ✓；revenue-monthly：`{month,value}`（:612-624）↔ Report.vue:76 ✓；energy-ranking `{name,value}` ↔ Analysis.vue:74 ✓。

### C9 认证与个人中心契约
login→`LoginVO{token,user,permissions,roles,modules}`（LoginVO.java）↔ auth.ts:24-33 ✓；`GET /auth/me`→CurrentUserVO 含 roles/modules 回填（CurrentUserVO.java:37-40、AuthController.java:66-68）↔ auth.ts:37-40 ✓；password→`{oldPassword,newPassword}`（ChangePasswordReq）↔ auth.ts:46-48 ✓；profile PUT→`{nickname,phone,email}`（ProfileUpdateReq）↔ auth.ts:51-53 ✓。auth.ts:35 注释"GET /auth/profile 路径不存在"已过时但行为正确（实际调 /auth/me）。

### C10 写请求防重与契约交互
request.ts:27-68 对 POST/PUT/DELETE/PATCH 做 1s 在途/完成后去重（GET 不去重、FormData 不去重、重复以 `__dedup` 静默拒绝）→ 与后端幂等引擎（账单 billVersion、结算同签约同月 409）语义叠加不冲突；结算 `createSettlement` 以 null body + query period 调 POST ✓（axios 不发 body，后端仅读 @RequestParam）。

### C11 views/stores 直连调用核查
12 处 `request.*` 直连 + 2 处 fetch 全部命中后端真实端点（清单见 §1）；`StrategyPanel.vue:199-218` fetch 自带"信封/裸响应"双兼容与 404→"未下发"分支：后端无策略时 `currentForDevice` 返回 null → non_null 缺 data 字段 → data=undefined → 正确显示"未下发" ✓；但 code=404（设备不存在）同样归入"未下发"而非"读取失败"（P3-5）。

### C12 frontend-api-paths.txt 质量
32 行中 5 行（/dedup、/inflight、/poll、/order、/x）来自测试/工具文件（request.spec.ts:38-60 的 `/x` 假路径、轮询/去重工具），非运行时调用。该粗扫文件不可作为契约依据，仅可作线索。

## 3. 问题清单

**P0：0 个。P1：0 个。**

P2：
1. **审计基线 TSV 结构性失真**：38 行 `REQUEST` 噪声、缺 38 个集合端点方法行（证据 §C1）。产品无影响，但后续任何依赖该 TSV 的核查/覆盖率脚本都会得出错误差集；建议用本次重扫脚本重新生成。
2. **4 个疑似死/预留端点无任何调用方**：GET thing-model/latest、GET strategy/evaluations、GET/POST billing/manual-meter（后端自述待 Wave C）——建议在基线中标注"设备回调/暂缓/预留"，否则每次"后端有前端未调"比对都是噪音（证据 §C2）。

P3：
1. SSE 过期 token 无限重连：`realtime.ts:113-117` 的 `resp.status === 401` 分支不可达（后端未登录返回 HTTP 200 JSON 信封，GlobalExceptionHandler:49-52），流读完 JSON 后按退避 1s→30s 永久重连；实际危害有界（任一页面 API 调用会 401 业务码跳登录并整页刷新），但空闲 BigScreen 标签页会持续重连刷日志。建议按首帧 content-type=application/json 判定停连。
2. `| null` 类型与 non_null 序列化的系统性漂移：5 个端点 `data=null` 实为缺字段（§C4）；前端类型应为 `| undefined` 或后端为 Result.data 白名单豁免 non_null。当前所有调用点已容错，仅类型契约不精确。
3. `application.yml:16-17` date-format 对全 LocalDateTime/LocalDate 契约无效，属误导性死配置；建议删除或改注册 JavaTimeModule 格式化器（如确需 `yyyy-MM-dd HH:mm:ss`）。
4. `AlertRuleRequest.name` javadoc 称"创建平台模板时必填"但 `validate()`（AlertRuleService.java:292-296）只查 metric/threshold——后端文档与实现不符；且前端 `AlertRule` 接口（alertRule.ts:7-19）缺 `name` 字段（AlertRuleTemplates.vue:50,141 表单有 name 且本地必填校验，运行时靠 Jackson 直传正常）。类型层补齐即可。
5. AI 域 404（设备不存在，StrategyService.java:65）未纳入 `AiBusinessError` 特判（ai.ts:60-70 仅 422）→ 应显示卡片引导却弹全局 toast。
6. blob 导出响应半途失败（isCommitted）时前端把截断文件当成功保存（§C7；后端既有行为，前端可加 xlsx 魔数校验）。
7. StrategyPanel 将 code=404（设备不存在）与"无策略"同归"未下发"（§C11），语义混淆。
8. frontend-api-paths.txt 含 5 行测试/工具假路径（§C12），且已过时（缺 30+ 真实调用点）。

## 4. 与切片报告冲突裁定
- **无硬冲突（0 处更正）**。05 切片契约项 1-6（yyyyMM 字段名、records/total 分页、copy query siteId、TariffScheme 缺 isTemplate 类型漂移）逐条复核**全部成立**；
- 07 切片"non_null 下 null 字段不下发、前端 `?: number | null` 实为缺字段"**成立**，本次补充实证影响面：不止 VPP 三端点，含 evcs/pricing、tariff/sites/{id}/scheme、dashboards/default、devices/{id}/strategy 的 `data=null` 整体缺键，且已核全部调用点容错安全；
- 08 切片 EVCS 四端点载荷键清单与本次逐键比对**一致**；
- 06 切片对拦截器/blob 错误信封的描述与 request.ts 实现一致；"HTTP 401 分支为防御"在 request.ts:162 注释自认，非切片臆测。

## 5. 未核查项说明
- 移动端 `mobile/`（uni-app）不在本切片范围。
- TenantModuleInterceptor 的模块-API 掩码（ModuleCatalog.apiPatterns）与前端菜单可见性的一致性属模块门禁维度，未逐模式复核（阶段 2 其他切片范围）。
- 未发起真实 HTTP 联调（契约核查静态实读 + 双向比对；禁止构建/启动服务），运行期序列化（如 BigDecimal 小数位、LocalDateTime 纳秒精度）基于 Jackson 默认行为推断，已标注。
