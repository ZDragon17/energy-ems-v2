# 源枢能源平台界面与流程全量重构

## 基线与环境

- 工作区：`D:/orcaworkspaces/energy-ems-v2/engineering-overhaul`，分支 `engineering-overhaul`。
- 起点：`a4f5a70` 上残留上一轮工程重构的未提交改动。先把这些改动原样提交为本地提交 `e007ddd chore(overhaul): snapshot previous engineering-overhaul round before UX rework`，再做本次 UX 重构；没有推送、没有 PR，也没有改动原工作区或 Hermes 演示。
- 本地复现：`PostgreSQL 127.0.0.1:25483 / ems_ux`（合成数据，`V1`~`V102` 已迁移）、`Redis 127.0.0.1:26389 / db5`、后端 `127.0.0.1:8081`、前端 Vite `127.0.0.1:5173`、移动端 H5 `127.0.0.1:5174`。
- 三个实测账号：平台超管 `admin`、租户管理员 `tenant_admin`、站点用户 `demo_ops`（绑定站点 200）。

## 1. 问题清单

严重度：P0 阻断主流程；P1 明显增加操作成本或造成错误认知；P2 局部一致性问题。

| 编号 | 定位（页面 / 路由 / 组件） | 现象 | 根因 | 影响角色 | 严重度 |
| --- | --- | --- | --- | --- | --- |
| U1 | `frontend/src/layouts/BasicLayout.vue`、`frontend/src/constants/scenes.ts`、`/scene`、`sys_menu` | 同时存在前端“场景”与后端菜单树两套导航模型；多场景用户先进场景选择页，超管侧栏长期只剩“平台概览 / 系统管理”，站点、设备、告警等页面只能靠 URL 或平台概览下钻进入 | 场景分组硬编码在前端，菜单树又来自 `sys_menu`；`SysMenuServiceImpl` 用固定 menu id keep-set 裁超管菜单，页面迁移后整组丢失 | 三种角色 | P0 |
| U2 | `/asset/sites`、`/asset/devices`、`/devices/:id`、`frontend/src/views/admin/Sites.vue`、`frontend/src/views/device/DeviceDetail.vue` | 站点列表没有进入站点的入口、没有设备数；设备详情“所属站点”是纯文本，返回列表丢失站点上下文；站点不存在可汇聚运行、告警、账单的详情页 | 缺少 `GET /sites/{id}` 与站点枢纽页；页面各自按数据表展示，没有把“租户 → 站点 → 设备 → 数据”做成可点击层级 | 三种角色 | P0 |
| U3 | `/alert/center`、`frontend/src/views/alert/Center.vue` | 告警列表没有站点列，设备名不可点；只能逐条转工单；“全部/活动/已确认/已恢复”状态筛选与批量操作分散；告警正文暴露 `activePower=96.2` | 列表只展示告警记录字段，未接入站点/设备跳转和批量转单链路 | 租户管理员、站点用户 | P1 |
| U4 | `/workorders`、`frontend/src/views/workorder/List.vue` | 空态只有“暂无数据”，没有下一步；租户管理员进入时处理人字典请求 `/system/users` 返回 403 | 角色接口选择硬编码；空态未区分“没有数据”和“可以立即做什么” | 租户管理员、站点用户 | P1 |
| U5 | `/revenue/report`、`frontend/src/components/report/BillAdminTab.vue` | 账单与月结被藏在第 4 个页签“账单管理”里；没有站点筛选；非管理员仍看到账单生成入口；加载失败静默变成空表 | 把“按期完成月结任务”建模成收益报表的附属页签；组件没有站点作用域和错误态 | 三种角色 | P1 |
| U6 | `router.beforeEach`、`/login` | 已登录用户访问 `/login` 固定跳 `/platform`，非超管被守卫再弹回首页；超管登录后却没有租户业务菜单入口 | 登录落地页与角色首页分离，旧代码分别硬编码 `/platform`、`/scene`、场景记忆 | 三种角色 | P1 |
| U7 | `frontend/src/router/index.ts`、`/admin/users` 与 `/org/users`、`/admin/roles` 与 `/org/roles`、菜单名称与 e2e 页面标题 | 同一功能多套叫法：“设备列表 / 设备管理 / 设备台账”“客户管理 / 租户管理”“告警规则模板 / 告警模板”；同一组件挂两个路径；e2e 期望标题与菜单名不一致 | 名称来自路由 meta、菜单表、组件标题、测试 fixture 四个来源，没有统一事实源 | 三种角色 | P2 |
| U8 | `/asset/sites`、`/alert/center`、`/devices/:id`、`frontend/src/views/dashboard/Index.vue` | 1440px 下站点表横向溢出；详情标题只是“设备详情”；“实时状态 (Redis)”和原始字段名 `temperature` 直接暴露；首页 KPI 卡片不可下钻，页面没有明确下一步 | 展示层沿用后端字段名和技术名词；页面按记录展示而非按任务组织 | 三种角色 | P1 |
| U9 | `frontend/src/composables/useNoSiteAccess.ts`、`frontend/src/components/ProTable.vue`、`BillAdminTab` | 无站点权限、空数据、请求失败都容易收敛成“暂无数据”；账单月结失败没有重试；站点详情加载失败没有恢复路径 | 通用表格只提供默认值，页面没有为失败态、无权限态、空态给出各自的动作 | 租户管理员、站点用户 | P1 |
| U10 | `mobile/src/pages/device/list.vue`、`device/detail.vue`、`alert/list.vue`、`home/home.vue`、`mobile/src/api/request.ts` | 设备列表不按站点分组；设备详情没有站点和账单出口、没有遥测曲线；告警详情没有设备跳转；首页 KPI 不可点；冷启动无 token 时连续打 5 个 401 | 移动端独立于桌面端复用链路，页面只请求自己的字典；请求层没有本地无会话短路 | 移动端三种角色 | P1 |

### 重构前导航图

```mermaid
flowchart TD
  L[/login] --> SC{needsScenePicker?}
  SC -->|是| S[/scene 场景选择]
  SC -->|否| H[场景首页]
  S --> G1[工商储场景]
  S --> G2[光储充场景]
  S --> G3[虚拟电厂场景]
  G1 --> D[/dashboard]
  G1 --> O[/workorders]
  G1 --> A[/alert/center]
  G1 --> ST[/asset/sites]
  G1 --> DV[/asset/devices]
  G1 --> R[/revenue/report]
  G1 --> Z[/strategy/energy-storage]
  G2 --> E[/evcs/dashboard]
  G3 --> V[/vpp/dispatch]
  L --> P[/platform]
  P --> PT[/platform/tenants]
  P --> SYS[/admin/* 系统管理]
  P -. 无侧栏入口 .-> ST
  P -. 无侧栏入口 .-> A
  ORG[/org/* 组织管理] --- SYS
```

### 重构前核心流程

```mermaid
flowchart LR
  login[登录] --> land[/platform 固定落地]
  land --> fallback[非超管守卫弹回 /dashboard]
  fallback --> sites[/asset/sites]
  sites -->|无详情入口| stop1[停在列表]
  sites -.URL.-> devices[/asset/devices]
  devices --> detail[/devices/:id]
  detail -->|所属站点纯文本| stop2[无站点返回]
  detail --> alert[/alert/center]
  alert -->|设备名纯文本| stop3[无设备下钻]
  alert -->|逐条| workorder[/workorders]
  workorder -->|空态| empty[暂无数据，无下一步]
  alert -.账单在第4页签.-> revenue[/revenue/report]
```

## 2. 设计决策

原则：任务优先、层级可见、同类操作一致、危险操作可确认/可回退、每页有下一步。每项决策都对应上面的问题，不引入无问题依据的改动。

| 决策 | 对应问题 | 决策内容 |
| --- | --- | --- |
| D1 单一导航事实源 | U1、U6、U7 | 删除前端场景表和 `/scene`，侧栏只渲染 `sys_menu` 树；`V102` 把页面按任务重组为“首页 / 站点与设备 / 运行监控 / 收益与账单 / 分析与报表 / 策略与工具 / 光储充 / VPP / 客户与授权 / 组织管理 / 系统管理”；超管菜单按路径剔除 `/org-group`、`/dashboard`，保留业务分组；登录、Logo、已登录访问 `/login` 统一走 `homeRoute()` |
| D2 站点作为层级枢纽 | U2、U8 | 新增 `/sites/:id`：站点档案 KPI + 运行曲线 / 设备 / 告警 / 账单四个页签；站点列表的站点名、设备数可点；设备详情的站点可点并回写代码；面包屑用 `RouteMeta.parent` 标出列表上级 |
| D3 告警到工单闭环 | U3、U4 | 告警中心增加站点筛选、站点列、设备链接、批量转工单；工单处理人字典按角色选择 `/system/users` 或 `/org/users`，消除 403 死路 |
| D4 账单成为独立任务 | U5、U9 | 新增 `/billing/monthly?siteId=`，从站点详情和收益报表进入；站点作用域写入 URL；加载失败提供重试；生成、确认、封账、收款管理操作只给管理员 |
| D5 状态与空态语义化 | U4、U8、U9 | 复用 `ProTable`、`StatCard`、`PageContainer`、`StatusTag`、`ChartCard` 和 `styles/tokens.css`；无站点权限、空数据、加载失败分别给不同文案和动作；每页顶部或卡片内提供下一步链接 |
| D6 术语统一 | U7、U8 | 菜单名、路由标题、页面标题、e2e 标题统一；“设备列表”统一为“设备管理”，“充电桩(OCPP)”统一为“充电桩管理”；指标 key 映射为中文标签和单位，移除面向用户的 Redis/字段名表达 |
| D7 移动端按任务重排 | U10 | 设备列表按站点分组；设备详情展示所属站点、账单出口和 6 小时遥测；告警详情可跳设备；首页 KPI 可点；请求层在无 token 时本地短路，避免冷启动 401 噪音 |
| D8 API 只增不改 | U2、U3、U5 | 新增 `GET /sites/{id}`、`GET /devices/{id}/telemetry`、`SiteVO.tenantId`、站点列表可选 `tenantId`（仅超管生效）、`listAlerts.siteId`、`revenue` 模块路由 `/billing/monthly`；既有路径、参数和返回结构保持兼容；`V102` 是纯菜单数据迁移，不改表结构 |

### 重构后导航图

```mermaid
flowchart TD
  L[/login] --> HR[homeRoute 按角色]
  HR -->|SUPER_ADMIN| P[/platform]
  HR -->|租户| D[/dashboard]
  HR -->|仅光储充| E[/evcs/dashboard]
  HR -->|仅VPP| V[/vpp/dispatch]
  HR --> M[统一菜单树 sys_menu]
  M --> G1[站点与设备: 站点/设备/接入向导/物模型]
  M --> G2[运行监控: 告警/工单/规则/一次图运行]
  M --> G3[收益与账单: 收益报表/账单月结/电价]
  M --> G4[分析与报表: 能耗/需量/能碳/报表中心]
  M --> G5[策略与工具: 策略/虚拟电表/设计器]
  M --> G6[产品线: 光储充 / VPP]
  M --> G7[客户与授权 / 组织管理 / 系统管理]
```

### 重构后核心流程

```mermaid
flowchart LR
  login[登录] --> home[角色首页 + 下一步]
  home --> sites[/asset/sites]
  sites --> site[/sites/:id 站点枢纽]
  site --> curve[运行曲线]
  site --> devices[设备页签]
  devices --> device[/devices/:id?siteId=]
  device --> site
  site --> alerts[告警页签]
  alerts --> alert[/alert/center?siteId=]
  alert -->|批量转单| workorders[/workorders]
  site --> billing[/billing/monthly?siteId=]
  billing --> report[/revenue/report]
```

## 3. 实施清单

### 信息架构与导航（U1、U6、U7）

- `frontend/src/layouts/BasicLayout.vue`：Logo 与所有登录落地统一 `homeRoute()`；侧栏由完整菜单树渲染；面包屑按分组/父级展示；详情页由 `meta.parent` 高亮所属列表；移除“通用”块与场景切换器。
- `frontend/src/components/SidebarMenuGroup.vue`：菜单 path 使用完整路由；支持 `activePath`；当前分组自动展开。
- `frontend/src/stores/user.ts`：移除场景记忆、场景切片和 `syncSceneFromPath`；保留角色、模块、菜单路径和站点可见范围。
- 删除 `frontend/src/constants/scenes.ts`、`frontend/src/views/scene/ScenePicker.vue`；场景指向的业务页面全部保留，没有删功能。
- `frontend/src/router/index.ts`：新增 `RouteMeta.parent`、`/sites/:id`、`/billing/monthly`；`/scene` 下线；设备详情保留 `siteId`；大屏深链兼容保留。
- `backend/src/main/java/com/energy/system/service/impl/SysMenuServiceImpl.java`：超管菜单裁剪从固定 menu id 改为路径判断。
- `backend/src/main/resources/db/migration/V102__ux_menu_reorg.sql`：新增 6 个任务分组及“账单与月结”菜单，页面归位、重命名、补齐角色绑定；删除已空的“工商储”目录；纯数据迁移。

### 站点枢纽与跨页跳转（U2、U8）

- 新增 `frontend/src/views/site/Detail.vue`：站点档案、KPI、四个页签、每页签下一步、失败重试与空态。
- `frontend/src/views/admin/Sites.vue`：超管显示所属客户，站点名和设备数可点，写操作继续按角色显示。
- `frontend/src/views/admin/Devices.vue`：标题统一“设备管理”，设备名/所属站点可点，列表接受 `?siteId=` 并带回到详情。
- `frontend/src/views/device/DeviceDetail.vue`：标题显示设备名；所属站点可回跳；新增 24 小时遥测曲线、加载/错误/空态和中文指标标签。
- `frontend/src/views/dashboard/Index.vue`：增加“下一步”入口：站点、设备、告警、账单月结。
- `frontend/src/api/site.ts`、`frontend/src/api/deviceDetail.ts`：新增 `getSite`、`getDeviceTelemetry`。
- 后端新增 `DeviceTelemetryHistory`、`DeviceTelemetryQueryService`、`GET /api/devices/{id}/telemetry`；`SiteController` / `SiteServiceImpl` / `SiteVO` 增加站点详情与租户维度。

### 告警、工单与账单闭环（U3、U4、U5、U9）

- `frontend/src/views/alert/Center.vue`：站点筛选与站点列、设备链接、批量转工单；状态筛选保持可用；确认/恢复等写操作仍按角色控制。
- `frontend/src/views/workorder/List.vue`：租户管理员使用 `/org/users`，超管使用 `/system/users`。
- 新增 `frontend/src/views/billing/Monthly.vue`：站点范围、URL 同步、失败重试、返回收益报表。
- `frontend/src/components/report/BillAdminTab.vue`：接受 `siteId` 并跟随 URL 刷新；区分空态/失败态；管理操作仅管理员可见；“收款 / 查看”改为“收款记录”。
- `frontend/src/views/revenue/Report.vue`：移除第 4 个“账单管理”页签，保留显式的“账单与月结”入口。
- `backend/src/main/java/com/energy/system/service/ModuleCatalog.java`：`revenue` 模块增加 `/billing/monthly`，避免开通收益后新页面被守卫拦截。

### 移动端（U10）

- `mobile/src/pages/device/list.vue`：按站点分组展示设备数。
- `mobile/src/pages/device/detail.vue`：所属站点、查看账单、6 小时遥测曲线、独立错误态与空态。
- `mobile/src/pages/alert/list.vue`：告警详情增加设备跳转。
- `mobile/src/pages/home/home.vue`：KPI 卡片可跳收益、告警、设备。
- `mobile/src/api/device.ts`：新增遥测接口；`mobile/src/api/request.ts`：无 token 本地短路与单飞登录跳转；`mobile/src/pages.json`：全局标题统一“源枢能源”。

### 测试与证据

- `frontend/e2e/page-health.spec.ts`：页面标题与路由期望同步到新术语和新页面。
- 新增 `backend/src/test/java/com/energy/device/service/DeviceTelemetryQueryServiceTest.java`；`ModulePathRegistryTest` 补充 `/billing/monthly`。
- `docs/reviews/ux-evidence/`：保留未压缩 PNG 证据、三角色流程 JSON/log、全路由 sweep JSON/log、构建与测试日志，共 75 个文件（49 张 PNG + 7 个 JSON + 19 个 log；清理重复与临时产物后的实数，见 §5「证据入库说明」）。

## 4. 前后对比

| 维度 | 重构前 | 重构后 |
| --- | --- | --- |
| 导航模型 | 场景前端切片 + 后端菜单树双模型，超管侧栏缺业务入口 | 后端菜单树单一事实源，超管可见业务分组，租户按授权显示 |
| 登录落地 | 固定 `/platform`，非超管被守卫弹回；多场景先弹 `/scene` | 按角色落到第一个可访问首页；已登录访问 `/login` 回角色首页 |
| 层级路径 | 站点→设备不可点，设备→站点纯文本 | 站点列表→站点详情→设备/告警/账单；设备详情→站点详情，面包屑保留上级 |
| 遥测 | 设备详情字段散落，原始 key | 站点运行曲线与设备 24 小时分桶曲线，中文指标标签、加载/错误/空态 |
| 告警处理 | 无站点列、无设备链接、逐条转工单 | 站点筛选/列、设备链接、批量转工单到工单页 |
| 账单月结 | 收益报表第 4 页签，无站点范围 | 独立 `/billing/monthly?siteId=`，站点上下文从站点详情带入，失败可重试 |
| 权限边界 | 租户管理员 403、非管理员看到管理入口 | 接口按角色分流、管理操作按角色隐藏、无权访问回退可访问页 |
| 术语 | 多套叫法、技术字段名 | 统一菜单/路由/页面/e2e 标题，中文指标名 |
| 空/错态 | 多为“暂无数据”或静默空表 | 区分无站点权限、空数据、加载失败；每页有下一步 |
| 移动端 | 平铺列表、无遥测、冷启动 401 | 站点分组、遥测曲线、站点/账单/设备跳转、无会话本地短路 |

## 5. 验收证据

### 5.1 证据口径说明（先读这条）

本文件的证据分三个时间层，**不能用早的层去证明晚的层**：

| 层 | 时间 | 覆盖的代码 | 对应日志 |
| --- | --- | --- | --- |
| A 阶段一定向验证 | 2026-12-04 23:10–23:47 | 仅阶段一（UX 重构） | `metrics/mvn-test.log`、`frontend-build-final.log`、`mobile-*-final.log`、`mobile-*-after-fix.log` |
| B 前人阶段二重跑 | 2026-12-15（文件 mtime 09:19） | 阶段二代码，但**早于 7 个本地提交落盘（09:27–09:30）** | `frontend-build-stage2.log`、`mobile-typecheck-stage2.log` |
| C 本轮收尾重跑 | 2026-12-15 13:41–13:53 | HEAD `00de29f`（7 个提交之后、工作树干净） | `mvn-verify-final.log`、`mvn-it6-final.log`、`mvn-arch-final.log`、`frontend-build-closure.log`、`mobile-typecheck-closure.log` |

需要纠正的两处早期偏差：

1. **`metrics/mvn-test.log` 不构成阶段二证据。** 它记录的是 12-04 23:10 的阶段一定向单测
   （`DeviceTelemetryQueryServiceTest`、`ModulePathRegistryTest`、`WriteEndpointGuardTest`），
   而阶段二代码（`V103` 迁移写于 12-05 09:17；`AlertPersistedEvent` / `AlertAutoWorkOrderListener` /
   `BusinessLedgerService` 三个解循环类写于 12-15 08:45–08:46）**晚于该日志**。
   旧版本用这份日志声称「后端定向测试通过」，对阶段二代码并不成立。
2. **前人的 `mvn-verify-stage2.log` 已被替换。** 该文件已不在交付目录，其内容只能据本轮接手时的阅读回顾：
   尾部为 `Finished at: 2026-12-15T09:18:21`、`BUILD SUCCESS`、单测 638 / IT 411（`Skipped: 2`）。
   它在时间上晚于最后一次代码改动（`SysMenuServiceImpl` mtime 09:11），但早于提交落盘，
   无法从日志自身证明对应的就是 HEAD 内容；且 §5.3 曾把「架构守护」一行也指向它
   （它是一份全量日志，并非单独的架构测试记录）。本轮在 HEAD 上重跑后将其删除，
   由 C 层三份可明确归属的日志取代；前人日志的结论已被 C 层完整复现（同样的 638 / 411 / 2 skipped）。

阶段二的结论以 C 层为准；B 层两份前端/移动端日志保留为过程记录，其结论已被 C 层复现。

### 5.2 阶段一（UX 重构）证据

以下为阶段一定向验证，日志时间 2026-12-04 23:10–23:47，**只覆盖阶段一代码**：

- `npm run --prefix frontend build`：通过，`✓ built in 10.38s`；仅 existing chunk >500 kB 警告（`echarts` 543.37 kB、`element-plus` 963.47 kB）。日志：`docs/reviews/ux-evidence/metrics/frontend-build-final.log`。（早期版本写作 `9.44s`，与日志实际内容不符，已按日志更正。）
- `npm run --prefix mobile type-check`：通过（`vue-tsc --noEmit` 无错误）。日志：`docs/reviews/ux-evidence/metrics/mobile-typecheck-final.log`。
- `npm run --prefix mobile build:h5`：通过，`DONE Build complete`。日志：`docs/reviews/ux-evidence/metrics/mobile-h5-after-fix.log`。
- `npm run --prefix mobile build:mp-weixin`：通过，`DONE Build complete`。日志：`docs/reviews/ux-evidence/metrics/mobile-mp-after-fix.log`。
- 后端定向测试：`mvn -o test -Dtest=DeviceTelemetryQueryServiceTest,ModulePathRegistryTest,WriteEndpointGuardTest -Dsurefire.failIfNoSpecifiedTests=false`，`Tests run: 9, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`。日志：`docs/reviews/ux-evidence/metrics/mvn-test.log`。**此日志早于阶段二代码，不构成阶段二证据**（见 §5.1）。
- 告警状态筛选修复后另跑了针对性浏览器检查：状态下拉触发请求带 `status` 参数，并保留站点筛选与批量转单；检查脚本不属于交付代码。

### 5.3 阶段二（业务链闭环）收尾验证

阶段二在 2026-12-15 完成收尾（解 3 处模块循环 + 修时间敏感测试 + 补质量门）。
下表为本轮在 **HEAD `00de29f`、工作树干净**状态上的重跑结果（C 层，13:41–13:53）：

| 验证项 | 命令 | 真实结果 | 日志 |
| --- | --- | --- | --- |
| 架构守护 | `mvn -o test -Dtest=ModuleDependencyArchTest` | `Tests run: 1, Failures: 0, Errors: 0`，**BUILD SUCCESS** | `metrics/mvn-arch-final.log` |
| 全量质量门 | `mvn -B clean verify` | **BUILD SUCCESS**，`Total time: 05:28 min`；单测 638 项 `Failures: 0, Errors: 0, Skipped: 0`，IT 411 项 `Failures: 0, Errors: 0, Skipped: 2`（2 项为既有 `KafkaTelemetryBrokerIT` / `SimulatorCommandBrokerIT` 的 broker 条件跳过，本机无 Kafka/MQTT） | `metrics/mvn-verify-final.log` |
| 6 个阶段二 `*IT` 单独重跑 | `mvn -o verify -Dit.test=<6 个 IT>` | `Tests run: 43, Failures: 0, Errors: 0, Skipped: 0`，**BUILD SUCCESS** | `metrics/mvn-it6-final.log` |
| 前端构建 | `npm --prefix frontend run build` | 通过，`✓ built in 11.53s`（`vue-tsc --noEmit` 先过）；仅既有 chunk >500 kB 警告 | `metrics/frontend-build-closure.log` |
| 移动端类型检查 | `npm --prefix mobile run type-check` | 通过（`vue-tsc --noEmit`，退出码 0，无错误输出） | `metrics/mobile-typecheck-closure.log` |

`ModuleDependencyArchTest` 的规则本身也核对过未被削弱：它是严格的
`slices().matching("com.energy.(*)..").should().beFreeOfCycles()`，不是 `FreezingArchRule`，
`src/test/resources/archunit-store/archunit-violations/` 为空目录；7 个提交均未改动该测试与冻结账本。
本轮 7 个提交**零新增** `@Lazy` / `ObjectProvider` / `@Disabled`
（`NotifyNode` 里的 `ObjectProvider<AlertEventPublisher>` 是 2026-11-10 提交 `0532948` 的既有代码，
不是本次解循环引入的；`96ba205` 新增的是 `ApplicationEventPublisher` + `TransactionTemplate`）。

**6 个 `*IT` 逐项结果**（本轮单独重跑 `mvn-it6-final.log` 与全量 `mvn-verify-final.log` 两次结果一致）：

| 集成测试 | 用例数 | 结果 | 覆盖的阶段二断言（均为查库断言，非 mock） |
| --- | --- | --- | --- |
| `BillPaymentIT` | 13 | ✅ 全过 | 账单确认/收款/撤销的 `gl_entry` 过账行数（`ems_monthly_bill` / `ems_bill_receipt` 各借贷 2 行）、红字 `reversal_of`、封账后确认返回 409 且零过账 |
| `ChargeSessionRaceIT` | 5 | ✅ 全过 | 充电会话结束自动过账（`ems_charge_session`，金额 4.50）、并发原子性 |
| `TelemetryAlertFlowIT` | 5 | ✅ 全过 | 自动建单断言落在 `ackedAlertStaysUnrecoveredAndRecoversKeepingAckTime`：默认规则（未开 `autoWorkOrder`）落库后 `work_order` 计数为 0；规则改 `autoWorkOrder=true` 后告警落库即自动建单（`status=open` / `priority=urgent` / `assignee_id` 与 `create_by` 均为空，事件表 1 条 `create` 且 `operator_id` 为空）；随后手工 `/from-alert` 转单返回**同一张单**，站点工单总数仍为 2（幂等，不重复建单） |
| `VppSettlementVersionApiIT` | 1 | ✅ 全过 | VPP 结算与更正自动过账、红字冲销 |
| `OcppBillingBridgeIT` | 9 | ✅ 全过 | OCPP 事务入账自动过账（`ems_charge_session`） |
| `DomainCapabilityEngineIT` | 10 | ✅ 全过 | 总账过账/红字/封账；**来源保护**：手工过账接口用保留的自动来源类型 `sourceType=ems_monthly_bill` 被拒 400，借贷不平被拒 400，封账后过账被拒 409 |

环境说明（本轮实测，未改仓库内任何配置文件）：

- **PostgreSQL**：Zonky 进程内真实 PG，由 `AbstractIT` 的 `@DynamicPropertySource` 注册，
  每个测试上下文随机端口（日志里可见 `jdbc:postgresql://localhost:61337/...`）。无需外部 PG，
  与 §「基与环境」里 12-04 浏览器实测用的 `127.0.0.1:25483 / ems_ux` 无关。
- **Redis 有两条取址路径，必须各起一个实例**：
  1. 绝大多数 IT 走 `application-dev.yml` 的 `${REDIS_HOST:localhost}:${REDIS_PORT:6379}`，
     本轮通过环境变量 `REDIS_HOST=127.0.0.1 REDIS_PORT=16379 REDIS_PASSWORD=`（空密码）指向一次性实例。
  2. `BillPaymentIT` / `AlertChannelTypeIT` / `BillingExportMonthIT` / `SiteCommissioningIT` /
     `SimulatorCommandBrokerIT` 带 `@ActiveProfiles("it")`，而仓库**没有 `application-it.yml`**，
     于是回落到 Spring Boot 默认 `localhost:6379` 无密码，**不读上述环境变量**
     （日志 `StartupSummary` 实测：`BillPaymentIT` 上下文打印 `Redis : localhost:6379`，其余为 `127.0.0.1:16379`）。
     所以 6379 上也必须有一个可连的 Redis，否则该上下文启动失败；反过来，若 6379 上跑着**别人的**实例，
     这些测试会直接读写它。本轮在 6379 另起一个一次性实例（独立临时目录、无持久化），跑完即停。
  3. 两个一次性实例均以 `D:\Soft\Redis\redis-server.exe --port <port> --bind 127.0.0.1 --save "" --appendonly no --dir <临时目录>`
     拉起；Windows 的 `Redis` 服务保持 `STOPPED`，12-04 浏览器实测遗留的 `26389` 实例未被触碰。
- **本机内存约束（真实阻塞与处置，非代码问题）**：本机 16 GB 物理内存、页面文件固定 16 GB 且非自动管理，
  其他常驻应用占用后提交余量仅约 0.15–1 GB。首次按默认参数跑 `ModuleDependencyArchTest` 时，
  surefire fork 出的 JVM **启动即崩**（`Native memory allocation (mmap) failed ... Failed to commit metaspace`，
  `Tests run: 0` + `BUILD FAILURE`）——这是环境假红，不是架构规则失败。处置：仅通过命令行
  `-DargLine=-Xmx<N>m` 给 fork 设较小的堆上限（架构测试 192m、IT 512m、全量 640m），**未改 `pom.xml`、
  未设 `JAVA_TOOL_OPTIONS`、未改系统页面文件**。`pom.xml` 中没有 `argLine` 配置也没有 JaCoCo 插件，
  该参数不会与覆盖率 agent 冲突。复现者若内存充裕可直接跑原命令。

**收尾中顺带修掉的两个真实缺陷**（均为前人 `mvn clean verify` 首跑暴露、在提交 `2d03ad5` 中修复；
本轮在 HEAD 上复跑，两个锁定测试均绿）：

1. `SysMenuServiceImpl` 超管菜单裁剪只摘父目录不摘子树，导致 `/org-group` 下的用户/角色页变成
   **孤儿根节点**挂在侧栏顶层；同时 V20 里「首页」目录(id=1, type=M)与「首页概览」页(id=11, type=C)
   **共用 `path=/dashboard`**，按路径 indiscriminately 匹配会把目录一起摘掉。修正为：
   命中节点连子树一并剔除，且 `/dashboard` 只匹配 C 页面（`/org-group` 匹配目录本身）。
   由 `MeMenuTreeIT`（孤儿断言）与 `ClientMenuScopeIT`（超管菜单面）锁定；
   本轮全量 verify 中分别为 `Tests run: 2, Failures: 0` 与 `Tests run: 6, Failures: 0`
   （见 `metrics/mvn-verify-final.log`）。
2. `LicenseServiceTest.tamperedSignatureRejected` 是**随机失败**的测试：签名取 HMAC 前 16 字节，
   base64url 无填充后为 22 字符，末位只有高 2 位有效、低 4 位解码时丢弃；旧写法把末位换成
   「任意不同字母」约 1/4 概率解码后仍是同一字节序列 → 验签照过。改为翻转末位高 2 位（有效位）。
   该修复在数学上是确定性的：签名由 `Base64.getUrlEncoder().withoutPadding()` 编码，字符集恰为测试里的
   64 字符字母表，`indexOf` 不会返回 -1，索引与 `0b110000` 异或后仍在 0–63 且高 2 位必变。
   前人观察为「连跑 6 次全过」；本轮独立复跑 **12 次全部通过**（每次 `Tests run: 6, Failures: 0` +
   `BUILD SUCCESS`，见 `metrics/license-test-rep12-final.log`）。若修复无效，12 次全过的概率约 3.7%，
   单凭统计不足以证明，故结论以确定性论证为主、统计为辅。

### 三角色核心流程

三个角色均用真实点击走过（2026-12-04，浏览器实测，阶段一 UI）：登录 → 概览 → 站点 → 站点详情 → 站点设备 → 设备详情与遥测 → 告警 → 运维工单 → 账单与月结 → 收益报表；站点用户另验证越权访问 `/platform` 被回退到 `/dashboard`。三份流程记录逐步 `httpErrors=[]`、`consoleErrors=[]`（本轮核对 JSON：`flow-admin` 12 步、`flow-tenant-admin` 11 步、`flow-site-user` 11 步，每一步两个字段均为空数组）：

- `docs/reviews/ux-evidence/metrics/flow-admin.json` / `flow-admin.log`
- `docs/reviews/ux-evidence/metrics/flow-tenant-admin.json` / `flow-tenant-admin.log`
- `docs/reviews/ux-evidence/metrics/flow-site-user.json` / `flow-site-user.log`

截图（原始 PNG，未压缩，共 49 张）：

- `docs/reviews/ux-evidence/flow-admin/`：12 张；`flow-tenant-admin/`：11 张；`flow-site-user/`：11 张（三角色全流程）。
- 前后对照成对证据：`docs/reviews/ux-evidence/before/`（4 张）与 `docs/reviews/ux-evidence/after/`（4 张），
  同名三对——`alert-center.png`、`asset-sites.png`、`revenue-report.png`，加登录页一对
  （`before/00-login.png` ↔ `after/01-after-login.png`），是 §4「前后对比」的配图。
  本轮按 SHA-256 核对：`after/` 4 张与 `flow-admin/`、`before/` 均不相同，是独立证据而非重复。
- 全路由扫描（每路由记录落地页、标题、面包屑、空态、按钮、`console`、`httpErrors`）：
  `sweep-admin-final2.json` / `.log`（22 条路由）、`sweep-siteuser-final2.json` / `.log`（22 条路由）、
  `sweep-tenantadmin-final3.json`（仅 1 条路由 `/workorders` 的定点复查；其 `.log` 是被清理的
  命名不成对临时产物，未入库）。本轮核对三份 JSON：所有 `httpErrors` 字段均为空数组。
- 流程里 `/workorders` 与 `/billing/monthly` 的 `emptyStates=1` 是合成库没有工单/月账单数据的已处理空态：有说明文案和下一步/重试，不是未处理空态或错误。

### 证据入库说明

仓库 `.gitignore` 忽略 `*.log`（第 9 行）。本文件实际引用的日志用 `git add -f` **显式纳入版本库**，
避免「文档说有、仓库里没有」的证据断链。入库清单与上文的引用**逐一对齐**（均在 `docs/reviews/ux-evidence/metrics/` 下）：

| 日志 | 层 | 支撑的结论 |
| --- | --- | --- |
| `mvn-test.log` | A | §5.2 阶段一定向单测（9 项） |
| `frontend-build-final.log`、`mobile-typecheck-final.log`、`mobile-h5-after-fix.log`、`mobile-mp-after-fix.log` | A | §5.2 阶段一前端/移动端 |
| `frontend-build-stage2.log`、`mobile-typecheck-stage2.log` | B | §5.1 前人阶段二重跑（过程记录，已被 C 层复现） |
| `mvn-arch-final.log`、`mvn-verify-final.log`、`mvn-it6-final.log`、`frontend-build-closure.log`、`mobile-typecheck-closure.log` | C | §5.3 本轮收尾重跑（HEAD `00de29f`） |
| `license-test-rep12-final.log` | C | §5.3 License 随机失败修复的 12 次复跑 |
| `flow-admin.log`、`flow-tenant-admin.log`、`flow-site-user.log` | A | 三角色核心流程 |
| `sweep-admin-final2.log`、`sweep-siteuser-final2.log` | A | 全路由扫描的人可读摘要，与同名 `.json` 成对 |
| `mobile-flow.log` | A | 移动端流程 |

共 **19 个 `.log`**。`.json` 与 `.png` 不受 `.gitignore` 影响，随目录正常入库。
证据目录最终 **75 个文件**：`before/` 4、`after/` 4、`flow-admin/` 12、`flow-tenant-admin/` 11、
`flow-site-user/` 11、`mobile-h5/` 7 张 PNG + 1 个 JSON、`metrics/` 6 个 JSON + 19 个 log。

已清理的重复/临时产物（删除前均用 `rg` 确认全仓无引用；本轮核实现状）：

- `mobile-h5/00-isMobile-launch.png`：调试探针截图，已删除。
- `metrics/sweep-tenantadmin-workorder-final3.log`：与 `sweep-tenantadmin-final3.json` 命名不成对的临时产物，已删除。
- `before-after-admin/`：与 `flow-admin/` 逐字节重复，已删除，只保留 `flow-admin/` 全流程。
- `metrics/mvn-verify-stage2.log`：本轮替换为 C 层三份可明确归属 HEAD 的日志后删除（见 §5.1 第 2 点）。

未入库且已不在交付目录的：`arch-test.log`（本轮首次运行因内存不足 fork 崩溃的原始日志，
属环境噪声，结论已用文字记录在 §5.3，不入库）。

### 移动端

浏览器以手机视口走通：登录 → 首页 → 设备列表（按站点分组）→ 设备详情（遥测）→ 告警列表 → 首页。
记录见 `docs/reviews/ux-evidence/mobile-h5/mobile-flow.json`（内容为 `{"errors":[]}`）与
`docs/reviews/ux-evidence/metrics/mobile-flow.log`；截图 `mobile-h5/01-login.png` 至 `06-home.png`。冷启动的 5 次 401 已消除。

## 6. 剩余问题

1. 合成数据库没有工单和月账单业务记录，所以这三个角色的流程验证看到的是已处理空态；真实生产数据的分页、批量转单和月结状态组合没有在本任务的数据集中覆盖。
2. **后端全量质量门已在 HEAD `00de29f` 上跑绿**（`mvn -B clean verify`：单测 638、IT 411、`Failures: 0, Errors: 0`，见 §5.3 与 `metrics/mvn-verify-final.log`），早先「只跑定向测试」的缺口已闭合；与 `origin/main` 的合并仍未做（见第 7 条）。
3. **本机跑后端验证需要先处理内存**：本机 16 GB 且页面文件非自动管理，其他应用占用后 surefire fork 的 JVM 会因提交内存不足启动即崩（`Tests run: 0` + `BUILD FAILURE`，看似测试失败）。本轮靠 `-DargLine=-Xmx<N>m` 绕过，未改 `pom.xml`。这是环境问题不是代码缺陷，但 CI 以外的复现者会踩到；要不要把 fork 堆上限写进 `pom.xml` 的 `argLine` 属于构建配置变更，留待决定（注意届时需与 JaCoCo 的 `argLine` 合并方式一并考虑）。
4. **部分 IT 依赖一个隐式的 `localhost:6379`**：`BillPaymentIT` / `AlertChannelTypeIT` / `BillingExportMonthIT` / `SiteCommissioningIT` 带 `@ActiveProfiles("it")`，而仓库没有 `application-it.yml`，于是不读 `REDIS_HOST/REDIS_PORT`，直接连 Spring Boot 默认的 `localhost:6379` 无密码、逻辑库 0（`SimulatorCommandBrokerIT` 也带该 profile，但未设 `CLOSURE_MQTT_BROKER` 时整类跳过，不会启动上下文）。本机 6379 上若跑着共享 Redis，这些测试会直接读写它。本轮未改（属于测试基建变更，超出收尾范围），建议后续补 `application-it.yml` 或让这些 IT 统一走环境变量。本轮实测见 §5.3「环境说明」。
5. `mp-weixin` 只完成编译验证（12-04，`mobile-mp-after-fix.log`），没有在微信开发者工具/真机里跑运行时流程；H5 已用浏览器实测。
6. 前端仍有 `echarts` / `element-plus` chunk 超过 500 kB 的既有构建警告；该问题不属于本次问题清单，没有借 UX 重构顺便改动打包策略。
7. **与 `origin/main` 的合并冲突留给下一步单独处理（本轮未碰）**。以本地 `origin/main` 引用（`79aba78`，未 fetch）
   做只读合并干跑（`git merge-tree --write-tree`，不改任何 ref），当前真实状态为：本分支相对 `origin/main`
   **落后 25、领先 8**（`e007ddd` + 7 个 UX 提交），合并基 `a4f5a70`，**19 个冲突文件**（13 个 content + 6 个 add/add）。
   - 早先记录的「领先 1、17 个冲突」是 `e007ddd` 时点的数（11 content + 6 add/add），当时属实；
     7 个 UX 提交**新引入 2 个冲突**：`FinanceLedgerService.java`（`793ab48` 改收纯值时动过）与
     `LicenseServiceTest.java`（`2d03ad5` 修的随机失败，`origin/main` 那侧为同一缺陷也改过）。
   - 6 个 add/add：`V100__enterprise_concurrency_hardening.sql`、`DashboardTelemetrySupport.java`、
     `BillMonthlyServiceCloseTest.java`、`TelemetryBufferOverloadTest.java`、`EnterpriseHardeningIT.java`、
     `FinanceLedgerV100BackfillIT.java`。
   - 13 个 content：`FinanceLedgerService.java`、`DomainCapabilityEngineIT.java`、`LicenseServiceTest.java`、
     `TelemetryBuffer.java`、`DataQualityFindingMapper.java`、`OtaDownloadService.java`、`README.md`、
     `TECH-DEBT.md`、`deploy/restore-check.sql`、`docs/RELEASE-STATUS.md`、`docs/architecture/AMOUNT-SEMANTICS.md`、
     `docs/architecture/ARCHITECTURE-OVERVIEW.md`、`docs/capacity/CAPACITY-BASELINE.md`。
   - 更正一处旧说法：`ChargeSessionService.java` **不是冲突文件**——只有本侧改过（`793ab48`），
     `origin/main` 那侧未动，干跑中自动合并。
   - 本轮**只做本地提交**，未 push、未开 PR、未合并 `origin/main`。本轮的收尾提交只动 `docs/reviews/`，
     不涉及上述任一冲突文件，冲突清单不因收尾而变化；「领先」数会随收尾提交 +N。
8. `V102` 基于当前种子菜单 id 做归位；若已有部署改过菜单树或角色绑定，升级前需要在该环境核对 `sys_menu` / `sys_role_menu`，迁移脚本本身不改表结构。
9. `Sites.vue` 的设备数由前端拉全量设备聚合，设备量大时有性能与口径漂移风险（详见审查报告 §3.4）；`Center.vue` 批量转工单为串行逐条调用，单条失败静默跳过。两者功能正确但不算好实现，未在本轮改动。
10. 后续持续复审由协调者另建自动化；本任务未包含自动化复审流水线。
