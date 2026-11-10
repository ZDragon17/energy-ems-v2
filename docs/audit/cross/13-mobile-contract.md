# 13 移动端 ↔ 后端契约与功能完整性

> 核查日期：2026-11-05。方法：实读 `mobile/src` 全部 30 个源文件（约 2500 行）提取每个 HTTP 请求，与后端 Controller 源码签名逐条比对（backend-endpoints.tsv 因提取脚本漏掉无路径变量的 `@GetMapping`，以 Controller 实读为准），并横切核对登录链路、模块门、路由与 Web 端口径。

## 1. 核查范围与方法

- 范围：`mobile/src/**`——7 页面（login/home/device list+detail/revenue report/alert list/user profile）、8 api 文件（request/auth/home/device/alert/revenue/strategy + 引用 alert 的 PageResult）、1 store（user）、2 utils、2 组件、`pages.json`、`manifest.json`、`vite.config.ts`、`package.json`、`README.md`。
- 请求总量：18 个请求封装函数（auth 3、home 2、device 5、alert 3、revenue 3、strategy 2），去重后 17 个唯一「方法+路径」，其中 `GET /devices/{id}/lifecycle-events` 为无调用方死代码（见 §6）。
- 后端比对基准：`AuthController`、`RevenueController`、`DeviceInstanceController`、`ProductTemplateController`、`AlertRecordController`、`SiteController`、`BillingController`、`DeviceStrategyController`、`WorkOrderController`、`DeviceLifecycleController` 实读 + `application.yml:34-40`（sa-token）+ `ModuleAccessRules.java`（模块门）+ `GlobalExceptionHandler.java:43-46`（401 信封）。
- 命令复现：`grep -n "Mapping" backend/src/main/java/com/energy/{system,revenue,device,alert,site,billing,workorder}/.../*Controller.java`；`grep -rn "url:" mobile/src/api/`。

## 2. 请求契约逐条比对（18/18）

结论先行：**17 个唯一端点全部真实存在，方法、路径、参数名、返回结构与移动端声明逐字段一致；未发现"指向不存在接口"的调用**。TECH-DEBT 所述「移动端部分 API 指向不存在接口」在当前代码中**不成立**（历史状态，PLAN-AI-APP.md §C:49 记录的"接口改到后端真实存在"与本次全量验证一致）。

| # | 移动端调用（mobile/src/api/*.ts） | 后端实际签名 | 比对结论 |
|---|---|---|---|
| 1 | POST `/auth/login`（auth.ts:29-36，`auth:false`，body `{username,password}`） | `AuthController.java:44` `login(@RequestBody LoginReq)`，LoginReq 仅 `username/password`（system/dto/LoginReq.java:20-26）；返回 LoginVO `{token,user,permissions,roles,modules}`（LoginVO.java:22-42） | 一致。移动端 LoginResult 六字段全部实存 |
| 2 | GET `/auth/me`（auth.ts:39-41） | `AuthController.java:66` → `AuthServiceImpl.me():129-141` 返回 CurrentUserVO，**且回填 roles/modules**（:138-139） | 路径/字段一致；移动端 UserInfo 未声明 roles/modules（子集，不报错），但 store 注释错误，见 P3-2 |
| 3 | POST `/auth/logout`（auth.ts:44-46） | `AuthController.java:55` | 一致 |
| 4 | GET `/revenue/overview`（home.ts:27-29） | `RevenueController.java:85` → `DashboardQueryService.overview():60-72` 返回 `{todayRevenue,transformerLoadPct,transformerStale,soc,socStale,todayChargeKwh}` | 一致。HomeOverview（home.ts:8-15）逐字段吻合，null 缺省已用 fmtNum 兜底（utils/format.ts） |
| 5 | GET `/revenue/power-curve`（home.ts:31-33） | `RevenueController.java:96` → `powerCurve():217-243` 返回 `{hours,load,pv,grid,dataDate,stale}`，grid=load+charge-pv-discharge 负值=上网（:232-233） | 一致，含"grid 为负表示上网"注释语义 |
| 6 | GET `/revenue/daily?siteId&page&size`（revenue.ts:39-41，size=31） | `RevenueController.java:57-69` `page(siteId,start,end,page,size)` 返回 MP `Page<RevenueDaily>`；RevenueDaily 字段（revenue/entity/RevenueDaily.java:63-97）与移动端声明（revenue.ts:5-16）逐字段一致 | 一致。start/end 移动端不传=可选；size 无上限（切片 06 P3-7 已报） |
| 7 | GET `/billing/monthly?siteId`（revenue.ts:49-51，不传 year） | `BillingController.java:100-104` `monthlyList(siteId,year)`，year 可选返回 `List<BillMonthly>`；BillMonthly 字段（billing/entity/BillMonthly.java:19-43）与移动端 BillMonthly（revenue.ts:19-28）一致 | 一致 |
| 8 | GET `/sites?pageNum=1&pageSize=100`（revenue.ts:54-56） | `SiteController.java:52` `page(pageNum,pageSize,name,type)`，参数名确为 pageNum/pageSize；返回 `Page<SiteVO>`，SiteVO 含 id/name/type/address（site/dto/SiteVO.java:20-29） | 一致。pageSize=100 硬顶（切片 06 P3-3 已报，复检属实） |
| 9 | GET `/devices`（device.ts:23-25） | `DeviceInstanceController.java:41-47` `list(siteId,productId,status)` 全量无分页 | 一致。移动端不传过滤=全量可见设备（切片 02 P2-5 的弱网风险复检属实） |
| 10 | GET `/devices/{id}`（device.ts:28-30） | `DeviceInstanceController.java:49-53` | 一致 |
| 11 | GET `/devices/{id}/state`（device.ts:33-35） | `DeviceInstanceController.java:78-80` 返回 `Map<Object,Object>`（Redis 物模型键值） | 一致。页面按 `Object.entries` 逐项渲染（detail.vue:61-66），键名开放，无固定字段假设 |
| 12 | GET `/devices/products`（device.ts:38-40） | `ProductTemplateController.java:31-34` `list()`；ProductTemplate 含 id/name/category | 一致。**backend-endpoints.tsv 漏收此端点**（提取脚本只抓带路径变量的行），TSV 需补录 GET /api/devices/products 与 GET /api/devices 两条 |
| 13 | GET `/devices/{id}/lifecycle-events`（device.ts:43-45） | `DeviceLifecycleController.java:58` `@GetMapping("/lifecycle-events")` | 端点存在但**移动端无任何页面调用**（grep `mobile/src --include=*.vue` 无命中）→ 死代码（P3-1） |
| 14 | GET `/alert/records?{page:1,size:20}`（alert.ts:29-31） | `AlertRecordController.java:40-49` `page(siteId,level,status,tenantId,page,size)` 返回 `Page<AlertRecordVO>`；AlertRecordVO=AlertRecord(id,siteId,deviceId,level,metric,value,message,status,occurTime,ackTime,recoverTime)+levelLabel（alert/entity/AlertRecord.java:20-56、alert/dto/AlertRecordVO.java:15），与移动端 AlertItem（alert.ts:4-17）子集一致；MP Page 序列化 records/total/size/current/pages 与 PageResult 声明一致 | 一致。移动端只固定 page=1/size=20，无筛选无翻页（切片 04 P2-10 复检属实） |
| 15 | POST `/alert/records/{id}/ack`（alert.ts:34-36） | `AlertRecordController.java:61-64` 返回 AlertRecord | 一致 |
| 16 | POST `/work-orders/from-alert/{id}` body=`{}`（alert.ts:39-41） | `WorkOrderController.java:50-56` `createFromAlert(@PathVariable, @RequestBody(required=false) Map)`，body 空对象→title 取告警摘要 | 一致 |
| 17 | GET `/devices/{id}/strategy`（strategy.ts:27-29） | `DeviceStrategyController.java:51-63` 返回 `{mode,modeName,versionNo,status,canaryPct,updateTime}` 或 null（StrategyService.currentForDevice:313-338） | 一致，含"站点从未下发时 data 为 null"语义 |
| 18 | PUT `/devices/strategy` body=`{deviceId,mode}`（strategy.ts:32-34） | `DeviceStrategyController.java:40-48` `dispatch(@RequestBody StrategyDispatchRequest)`，字段确为 deviceId/mode（ai/strategy/StrategyDispatchRequest.java:18,21）；`@SaCheckRole(SUPER_ADMIN/admin)` | 一致。非管理员被后端拒绝，前端按 message 弹窗（StrategySwitch.vue:89-91） |

信封与错误码：`Result{code,message,data}`（common/result/Result.java，0=成功）；移动端 `SUCCESS_CODES=[0,200]`（request.ts:19）兼容式超集，无害。后端业务错误 HTTP 200 + code≠0，移动端 reject(Error(message))（request.ts:104-109），页面据此展示错误态——语义闭环。

## 3. 登录流程核对

| 检查项 | 移动端实现 | 后端约定 | 结论 |
|---|---|---|---|
| token 存放 | `uni.setStorageSync('access_token')`（request.ts:36,49-51；stores/user.ts:22） | Sa-Token `token-name: Authorization`、`token-prefix: Bearer`（application.yml:35-36） | 一致，Web 端同为 `localStorage ems_token` + Bearer（frontend/src/api/request.ts:16,44-47） |
| 请求头 | `Authorization: Bearer ${token}`（request.ts:75-80） | 同上 | 一致，Sa-Token 直接识别该头，无需 cookie |
| 401 处理 | HTTP 401 或信封 code 401 → 清 token/roles → toast → `reLaunch('/pages/login/login')`（request.ts:57-64,92-95） | NotLoginException → HTTP **200** + code 401（GlobalExceptionHandler.java:43-46） | 双通道覆盖（statusCode 与信封码都判断）✓ |
| 登录页跳转 | 成功 `switchTab` 到 home（login.vue:72）；密码前端校验 ≥6 位（login.vue:59） | LoginReq 仅 @NotBlank，无长度限制 | 前端比后端严：短口令账号在移动端无法登录（P3-5） |
| 登录守卫 | **无全局守卫**：App.vue onLaunch 为空（App.vue:4-6），tabBar 页直接可进，靠请求层 401 兜底跳登录 | — | 功能闭环但并发 401 会重复 toast/reLaunch（P3-6） |
| 角色持久化 | roles 存 `user_roles`，仅用于 isAdmin 界面提示（stores/user.ts:15,17）；注释称"/auth/me 不带角色" | /auth/me 实际返回 roles+modules（AuthServiceImpl:138-139） | 注释错误（P3-2），不影响运行 |
| 限流 | 登录失败原样透出 message（login.vue:74-75） | LoginRateLimiter.checkBlocked（AuthServiceImpl:74） | 一致 |

## 4. 路由、权限、刷新/分页、错误态

- pages.json 与实际页面：7 个页面全部注册且路径与文件一致；tabBar 5 项全部指向已注册页面；`enablePullDownRefresh` 仅 home 开启（pages.json:13）。**report.vue:159-162 写了 onPullDownRefresh 处理器但 pages.json:29-33 未开 enablePullDownRefresh → 下拉刷新在收益页永远不触发（死代码，P3-3）**；alert/device 两页则完全没有刷新入口。
- 分页：告警固定首页 20 条无加载更多；收益日账单固定 size=31 当页合计；站点 pageSize=100 硬顶。三处均为"取一页后不再翻页"，移动端无任何 onReachBottom/onLoad-more（grep 全量确认）。
- 权限/菜单可见性：移动端 tabBar 硬编码 5 页，**无服务端菜单驱动、无 modules 裁剪**（对比 Web 端 sys_menu menuTree 驱动）。模块门（ModuleAccessRules.java）对移动端调用面的归类：auth=sessão pub（:57-63）、revenue/overview|power-curve=dashboard/energy/revenue/bigscreen any（:75-76）、revenue/** 与 billing/**=revenue（:78-79）、devices 读=pub（:116-117）、devices/strategy 及 */strategy/**=storage|evcs（:88-89）、alert records 读=alert|dashboard|bigscreen（:105）、work-orders=workorder 付费模块（:126）、sites 读=pub（:163）。**全部有归类，无未登记端点**；但租户未开通对应模块时，移动端对应卡片/按钮只会显示后端 403 文案，无"模块未开通"引导，转工单按钮对未开通租户仍渲染（P3-7/P3-8）。
- 错误态/离线态：每页均有独立 error 展示与空态（home.vue:11,36,57；device/list.vue:26-29；alert/list.vue:34-36；report.vue:12,44）；网络层 fail 统一"网络异常：…"（request.ts:115-117）；overview/power-curve/PCS 三路并行互不拖垮（home.vue:200-208）。无重试按钮（体验项，不计缺陷）。
- 上次切片所报"mobile 无实时通道"（03 切片 I-31）：复检属实——detail.vue:79 仅进页调用一次 getDeviceState，无轮询无 SSE；页面用"刷新于 {本地时间}"标注缓解（detail.vue:34）。

## 5. 与 Web 端同功能调用对比（双套口径判定）

| 功能 | Web 端 | 移动端 | 判定 |
|---|---|---|---|
| 登录/登出/me | POST/GET `/auth/login|logout|me`（frontend api/auth.ts:38-45） | 同 | 完全同口径 |
| 首页概览/功率曲线 | `/revenue/overview|power-curve`（api/revenue.ts:29-35） | 同 | 同端点同字段；Web 类型多声明 dataDate（revenue.ts:14），后端确实返回（DashboardQueryService:241），移动端也消费（home.vue:34）——无冲突 |
| 策略模式切换 | `PUT /devices/strategy` + 4 模式编码（api/device.ts:36；StrategyPanel.vue:128-131） | 同端点同参数；STRATEGY_MODES 4 编码与 Web 逐字一致（strategy.ts:9-12 vs StrategyPanel.vue:128-131） | **同口径**。但 4 模式常量在两端各维护一份（后端 strategy_mode 表为准），存在漂移风险（P3-9） |
| 告警 | `/alert/records`（page+size+筛选）+ ack + **recover**（api/alert.ts:31-47；Center.vue:96-116） | 同端点 ack，**无 recover、无筛选**（alert.ts:29-36） | 功能子集，非口径冲突：恢复有 AlertTimeoutRecoveryJob 5min 自动兜底，移动端省略属产品裁剪 |
| 收益/账单 | `/revenue/daily`（start/end/page/size 可变分页，api/revenue.ts:66-73）、`/billing/monthly` | 同端点，参数硬编码 size=31/不传 year | 同口径，移动端无分页交互 |
| 设备控制 | Web 保留 `POST /devices/{id}/command`（管理员物理控制面） | 刻意不接（mobile/README.md「口径说明」） | 设计决策，无双口径；策略下发为唯一控制面且两端一致 |

**结论：不存在双套后端口径。移动端调用面是 Web 端的严格子集（同端点同参数名），差异仅为参数固定值与功能裁剪。**

## 6. 功能完整性结论

- **可用（真实数据、契约完整）**：login、home（KPI/功率曲线/PCS 模式切换，单接口失败不拖垮整页）、device/list、device/detail、alert/list、revenue/report。这 6 页全部打到真实后端端点，字段全部实存，null 均有兜底，**未发现任何会运行时报错的字段绑定**（模板绑定字段与后端返回逐一对照：AlertRecordVO/DeviceInstance/SiteVO/BillMonthly/RevenueDaily/overview/power-curve/strategy Map）。
- **半壳**：user/profile——用户信息、退出登录真实；「推送通知」「告警声音」两个开关是**假功能**（后端无推送通道，README 已如实声明）：notify_enabled 存本地（profile.vue:47-50,70），sound 连本地都不存、每次进页重置 false（profile.vue:45,52-54）（P3-4）。
- **死代码**：`getLifecycleEvents`（device.ts:43-45）无调用方（P3-1）；report.vue 下拉刷新处理器不生效（P3-3）。
- **不可用部署项**：mp-weixin `appid` 为空（manifest.json:31），小程序构建产物无法在微信平台使用，须填 appid 才可发布（P3-10）；H5 端 vite 代理 `/api→8081`（vite.config.ts:16-21）与非 H5 默认 `http://localhost:8081/api`（request.ts:15）可用。

## 7. 问题清单

新增（本轮横切发现，此前切片未报）：

- **P0/P1：无。** 移动端契约层面无断链、无越权、无资金类风险；所有端点/字段/方法实存且匹配。
- **[P3-1] 死代码 getLifecycleEvents**：`mobile/src/api/device.ts:43-45` 全项目无调用方。建议删除或接入设备详情履历。
- **[P3-2] store 注释与后端不符**：`mobile/src/stores/user.ts:14`「角色只在登录响应里返回（/auth/me 不带）」错误——后端 /auth/me 回填 roles+modules（AuthServiceImpl.java:138-139，Web 端 api/auth.ts:33-35 已如实声明）。移动端 fetchProfile 未利用回填，异常场景（ROLES_KEY 被清而 token 有效）下 isAdmin 提示失效。
- **[P3-3] 收益页下拉刷新死代码**：`mobile/src/pages/revenue/report.vue:159-162` 注册 onPullDownRefresh，但 `pages.json:29-33` 未开 enablePullDownRefresh，处理器永不触发。
- **[P3-4] profile 声音开关不持久化**：`profile.vue:45,52-54` sound 仅内存 ref；且两开关均无后端通道（半壳，README 已声明）。
- **[P3-5] 登录前端校验严于后端**：`login.vue:59` 强制密码 ≥6 位，后端 LoginReq 仅 @NotBlank（LoginReq.java:22-26）；短口令真实账号在移动端无法登录。
- **[P3-6] 并发 401 无去重**：`request.ts:57-64` handleUnauthorized 每次都 toast+reLaunch；首页并发 3-4 个请求同时 401 时重复弹窗/跳转。建议加"已跳转"标记。
- **[P3-7] 转工单按钮无模块门感知**：`alert/list.vue:29` 按钮无条件渲染，租户未开通 workorder 模块（ModuleAccessRules.java:126）点击即 403 文案，无引导。
- **[P3-8] 无 modules 裁剪**：tabBar/页面固定，租户未开 revenue/storage 等模块时首页/收益页/策略卡直接报后端 403 message（ModuleAccessRules.java:75-79,88-89），无"模块未开通"态（对比 Web 菜单树天然隐藏）。
- **[P3-9] 策略模式常量双份维护**：4 模式编码在 `mobile/src/api/strategy.ts:9-12` 与 `frontend/src/components/StrategyPanel.vue:128-131` 各一份，靠人工同步；漂移时后端按 strategy_mode 表拒绝并回显 message（可运行，但建议后端提供模式列表端点或前端共享常量）。
- **[P3-10] mp-weixin appid 空**：`manifest.json:31`，小程序端发布阻塞项（部署配置，非代码缺陷）。

复检确认切片已报问题属实（不计新发现）：告警移动端仅 20 条（04 切片 P2-10）、设备列表全量无分页弱网风险（02 切片 P2-5）、站点下拉 100 硬顶（06 切片 P3-3）、收益页固定第一站点且"区间合计"实为当页 31 天合计（06 切片 P3-8）、alert.ts:13 status 注释漏 'ack'（04 切片 P3-5）、移动端无实时通道（03 切片 I-31）。

## 8. 与切片报告/既有文档冲突裁定

1. **06-revenue-carbon.md P3-6（:221）依据部分错误，结论保留**：切片称"后端已给 dataDate/stale 字段但移动端未展示"。实读：dataDate/stale 是 **power-curve** 的返回（DashboardQueryService.java:241-242），移动端已展示（home.vue:34「（历史）」）；overview 返回**没有**收益日期字段（DashboardQueryService.java:60-72 仅 todayRevenue/transformerLoadPct/transformerStale/soc/socStale/todayChargeKwh），后端无从展示。裁定：切片对"移动端未展示"的举证不成立；但「今日收益」标签歧义本身真实（实为最近账单日合计，home.vue:129），修复需后端 overview 增补 dataDate/stale 后两端同改。
2. **ROADMAP-yunpower-adopt.md:336,350「13 端点全部在模块门归属内」数字过时**：当前移动端实际唯一端点 17 个（含后加的策略 GET/PUT 与转工单），逐条核对仍全部有模块门归类，"零改动"结论维持；数字应以本报告 §2 为准。
3. **TECH-DEBT「移动端部分 API 指向不存在接口」裁定为已不成立**：docs 内未找到该条显式登记文本（grep "不存在接口/部分 API" 无移动端命中）；PLAN-CHAIN-CLOSURE.md:45「mobile 空壳」为 Wave E 时期历史状态，PLAN-AI-APP.md §C:49 记录重写后接口已对齐真实端点，本次 18/18 独立复核证实。汇总报告应将该项闭环为"已修复/复核通过"，唯一残留是 backend-endpoints.tsv 漏收 2 个无路径变量的 GET 端点（GET /api/devices、GET /api/devices/products），建议补录。
4. **03-iot-access.md C2/I-31、04-alert §4.2、06 P3-8 与实读一致，维持原判**；无其余切片冲突。

## 9. 未核查项

- 未实际运行 H5/小程序构建与真机请求（契约允许禁止构建/启动），字段渲染正确性基于源码静态比对；`vue-tsc`/`build:h5` 状态引用 PLAN-AI-APP.md 记录，未复跑。
- WebSocket/推送类通道移动端不存在，无需核对；EMQX/设备侧链路属 03 切片范围未重复。
- `uni.request` 在微信小程序真机上对 GET data 序列化行为按官方文档采信，未真机验证。
- mobile/package-lock.json 依赖版本漏洞扫描不在本切片（安全横切由其他任务负责）。
