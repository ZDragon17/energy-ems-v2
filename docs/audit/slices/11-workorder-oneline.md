# 切片11：运维工单 / 一次图（单线图）全量走查报告

> 范围：`backend/src/main/java/com/energy/workorder/**`（WorkOrder、WorkOrderEvent、Service、Controller、eventbus、mapper）、`backend/src/main/java/com/energy/oneline/**`、前端 `views/workorder/List.vue`、`views/oneline/{Designer,RuntimeView}.vue`、`components/oneline/OneLineRenderer.vue`、`api/workorder.ts`、`api/oneLine.ts`、Flyway `V26/V27/V28/V33`（并核对后续 `V34` 对 unique 约束的修订）。
> 方法：逐文件通读 + 交叉核对全局拦截器/异常处理/实时推送/设备接口/状态映射组件；未运行构建与测试。
> 规模：**2 个业务域、13 个 HTTP 端点、3 张数据库表、1 个 Kafka topic、1 个 SSE 事件通道、5 个前端页面级组件/视图。**

---

## 1. 功能清单（用户视角）

| # | 功能 | 入口 | 状态 |
|---|------|------|------|
| 1 | 查看运维工单列表（按状态筛选，前端内存分页） | 菜单「运维工单」→ `/workorders` | 可用 |
| 2 | 手工新建工单（站点/标题/描述/优先级） | 列表页「新建工单」 | 可用（无处理人、无截止时间、无附件） |
| 3 | 告警一键转工单（标题缺省取告警摘要） | 告警中心行操作「转工单」 | 可用（仅手工触发，无自动转单、无去重） |
| 4 | 开始处理（open → processing） | 列表行「开始处理」 | 可用 |
| 5 | 处理完毕（processing → resolved，必填说明） | 列表行「处理完毕」弹窗 | 可用 |
| 6 | 关闭工单（open/processing/resolved → closed） | 列表行「关闭」 | 可用（无关闭原因、无验收节点、无退回） |
| 7 | 查看工单详情 + 流转留痕时间轴 | 列表行「详情」 | 可用（操作动作显示英文枚举） |
| 8 | 派单/改派（open/processing 可派） | **无前端入口**（仅 API） | 后端可用 / 前端未接 |
| 9 | 工单变更实时刷新（SSE `workorder.changed`） | 列表页常驻订阅 | 可用（单实例/总线配置正确时） |
| 10 | 创建/重命名管理一次图（按站点多图） | 一次图设计器 `/oneline` | 可用（无重命名、无删图 UI） |
| 11 | 拖拽编辑图元、编辑点位绑定、连线 | 设计器画布 + 左侧面板 | 可用（连线不可删、无撤销/未保存提示） |
| 12 | 保存草稿 / 发布 / 还原发布版 | 设计器右侧按钮 | 可用（无乐观锁） |
| 13 | 一次图运行态实时展示（遥信变色 + 遥测数值 + SOC） | `/oneline-view` | 可用（取值靠“首个上报设备”启发式，多站点时可能取错） |

**明确缺失的能力**（对照任务要求）：工单**超时/升级**机制（`deadline` 落库后无任何消费方、无定时任务、无提醒）、**验收环节**（无验收人/验收结论/退回重处理）、**图片/文件上传**（工单无附件、无现场照片；本切片无任何 `MultipartFile`）。

---

## 2. 端点清单

统一鉴权模型（全模块一致，非本切片可改）：
`SaTokenConfigure.java:55` 全局 `SaInterceptor(handler -> StpUtil.checkLogin())` 覆盖 `/api/**`（除 ANON 白名单）→ **登录必过**；
`TenantModuleInterceptor.java:42-77` 按 `ModuleAccessRules` 校验租户模块开通；
`TenantContext.assertSiteVisible` 做站点级守卫。
**本切片两个 Controller 均无任何 `@SaCheckPermission` / `@SaCheckRole` 注解**（见 P1-1）。

### 2.1 工单 `WorkOrderController`（`@RequestMapping("/api/work-orders")`）

| # | 方法/路径 | 权限注解 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|---|
| 1 | `GET /api/work-orders` | 无（模块 `workorder`，`ModuleAccessRules.java:128`） | `siteId?`、`status?`、`assigneeId?`（均无校验注解） | `Result<List<WorkOrder>>` | `WorkOrderService.list` → `WorkOrderMapper.selectList` |
| 2 | `GET /api/work-orders/{id}` | 无 | `id` 路径变量 | `Result<{order: WorkOrder, events: WorkOrderEvent[]}>` | `detail` → `mustGetOwned`(selectById) + `WorkOrderEventMapper.selectList` |
| 3 | `POST /api/work-orders` | 无 | `@RequestBody WorkOrder`（**无 `@Valid`，无 DTO**；仅读 `siteId/title/description/priority/assigneeId/deadline`，`WorkOrderController.java:44-46`） | `Result<WorkOrder>` | `create` → `doCreate` → insert + `recordEvent` + `pushAfterCommit` |
| 4 | `POST /api/work-orders/from-alert/{alertRecordId}` | 无 | `alertRecordId`；可选 body `{title?, priority?}` | `Result<WorkOrder>` | `createFromAlert` → `AlertRecordMapper.selectById` → 租户/站点校验 → `doCreate` |
| 5 | `POST /api/work-orders/{id}/transition` | 无 | body `{action: start|resolve|close, note?}`（`Map<String,String>`） | `Result<WorkOrder>` | `transition`：验状态机 → 条件 UPDATE → `recordEvent` → push |
| 6 | `POST /api/work-orders/{id}/assign` | 无 | body `{assigneeId}`（`Map<String,Long>`） | `Result<WorkOrder>` | `assign`：状态守卫 → 条件 UPDATE 仅指派列 → `recordEvent` → push |

入参校验现状：仅服务层手写校验（标题 1–128 字 `WorkOrderService.java:238-242`；优先级白名单 `:244-250`），**无 Bean Validation 注解**；`deadline`、`assigneeId`、`siteId` 无校验。

### 2.2 一次图 `OneLineDiagramController`（`@RequestMapping("/api/oneline")`）

| # | 方法/路径 | 权限注解 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|---|
| 7 | `GET /api/oneline?siteId=` | 无（模块 `oneline`，`ModuleAccessRules.java:118`） | `siteId` **必填** | `Result<List<OneLineDiagram>>`（含 `svgJson`+`publishedJson` 全量） | `listBySite` → 站点守卫 → `OneLineDiagramMapper.selectList` |
| 8 | `GET /api/oneline/{id}` | 无 | `id` | `Result<OneLineDiagram>` | `mustGetOwned` → `selectById` + 租户/站点校验 |
| 9 | `POST /api/oneline` | 无 | `Map<String,String>`：`siteId`(字符串转 Long)、`name`、`svgJson` | `Result<OneLineDiagram>` | `create` → `validateName` + 站点守卫 + `validateSvg` → insert（捕获 `DuplicateKeyException` → 409） |
| 10 | `PUT /api/oneline/{id}/svg` | 无 | body `{svgJson}` | `Result<OneLineDiagram>` | `saveSvg` → `mustGetOwned` + `validateSvg` → `updateById` |
| 11 | `POST /api/oneline/{id}/publish` | 无 | 无 body | `Result<OneLineDiagram>` | `publish` → `validateSvg(svgJson)` → `publishedJson=svgJson`、`publishTime=now` → `updateById` |
| 12 | `POST /api/oneline/{id}/reset` | 无 | 无 body | `Result<OneLineDiagram>` | `resetToPublished` → 无发布版则 409 → `svgJson=publishedJson` → `updateById` |
| 13 | `DELETE /api/oneline/{id}` | 无 | `id` | `Result<Void>` | `delete` → `mustGetOwned` → `deleteById`（全局逻辑删除 → `UPDATE deleted=1`） |

---

## 3. 核心业务逻辑

### 3.1 工单状态机（`WorkOrderService.java:40-45`）

```
TRANSITIONS = { open: {processing, closed},
                processing: {resolved, closed},
                resolved: {closed},
                closed: {} }

action start   → processing
action resolve → resolved（note 必填，WorkOrderService.java:158-160）
action close   → closed（同时写 finish_time）
```
- **创建**：`doCreate`（`:115-135`）：`validateTitle` → `assertSiteVisible(siteId)` → 组装实体（`tenantId` 取会话，`status=open`，`priority` 归一）→ `insert` → `recordEvent("create", null, "open")` → `pushAfterCommit`。
- **告警转单**（`:99-112`）：`selectById(alertRecordId)` → 租户不同按 404（不泄露存在性）→ 站点守卫 → 标题缺省 `"[告警] "+message`（截断 128）→ 描述 `来源告警 metric=… value=…`（截断 512）→ 复用 `doCreate`，`alertRecordId` 落库 + 留痕备注 `转自告警#id`。
- **流转**（`:142-188`）：`mustGetOwned` → 映射 action→to → 校验 `TRANSITIONS` → resolve 校验 note → **条件更新** `UPDATE work_order SET status=? WHERE id=? AND status=from`（`:162-173`），影响行数 0 → 409「已被他人变更」→ 成功后写留痕 + 推送。这是全切片唯一有并发防护的写路径（乐观条件更新，非版本号）。
- **派单**（`:192-213`）：`mustGetOwned` → closed/resolved 拒绝 → `assigneeId` 非空 → 条件更新「只 set 指派列 + 状态期望值不变」→ 留痕 `assign`（from=to=当前状态）。
- **事务边界**：`create/createFromAlert/transition/assign` 均 `@Transactional`；`list/detail` 只读无事务。
- **定时任务**：本切片**无任何 `@Scheduled`**（全仓 `@Scheduled` 清单中无 workorder）；`deadline` 仅在实体与建单透传，无超时扫描/升级任务。

### 3.2 告警 → 工单链路

```
告警中心行按钮（仅当 userStore.modules 含 workorder，Center.vue:46）
 → ElMessageBox 确认（Center.vue:124-129）
 → POST /api/work-orders/from-alert/{id}（api/workorder.ts:44-46）
 → WorkOrderService.createFromAlert → AlertRecordMapper.selectById → 租户相等 + 站点可见
 → work_order INSERT + work_order_event(create) 
 → WorkOrderEventPublisher.publish → Kafka energy.workorder → WorkOrderEventConsumer
 → RealtimePushService.workOrderChanged → SSE workorder.changed（按 tenant+site 过滤）
 → 列表页 subscribeRealtime 收到 → refresh()
```
**告警自动转单不存在**：`com/energy/alert/**` 中无任何 `WorkOrder` 引用（grep 为空），链路仅为人工一键转单；无「同一告警已有工单则复用/拒绝」判断。

### 3.3 工单事件总线与 SSE

- 开关：`energy.bus.enabled`（默认 `false`，`application.yml:88`）。开 → `WorkOrderEventPublisher` 生效（`@ConditionalOnProperty`，`WorkOrderEventPublisher.java:29`），`WorkOrderService.pushAfterCommit`（`:216-224`）走总线；关 → `ObjectProvider.getIfAvailable()==null` → 直连 `realtimePushService.afterCommit`。
- 发布：`publish` 组装 `{id,tenantId,siteId,status,action}` JSON，key=`tenantId:id`，`kafkaTemplate.send(...).get(3, SECONDS)`（`:55`）。
- 消费：`@KafkaListener(topics=energy.workorder, groupId="energy-workorder-${energy.bus.client-id:ems}")`（`WorkOrderEventConsumer.java:30-31`）→ `realtimePushService.workOrderChanged`（`RealtimePushService.java:126-132`）→ `publish("workorder.changed", tenantId, siteId, data)`，按 `client.tenantId` 与 `siteIds` 过滤（`:176-186`）。
- 前端：`subscribeRealtime`（`api/realtime.ts`）单例 fetch SSE `/api/realtime/stream`，指数退避重连 + 90s 看门狗；`workorder.changed` 触发列表 `refresh()`（`List.vue:223-228`）。

### 3.4 一次图：草稿/发布两态与结构校验

- 数据模型：`one_line_diagram(id, tenant_id, site_id, name, svg_json, published_json, publish_time, enabled, deleted, create_time, update_time)`，`UNIQUE(site_id,name)`（`V33:7-20`）后被 `V34:7-8` 改为**部分唯一索引** `WHERE deleted=0`，避免逻辑删除后图名占用。
- 校验 `validateSvg`（`OneLineDiagramService.java:140-206`）：JSON 可解析 → 必须有 `nodes`/`links` 数组 → 上限 200 节点/400 连线 → 节点 `id` 非空≤64 且唯一、`type` 命中 8 类白名单、`x∈[0,4000] y∈[0,2400]`、`bindings` 若存在必须为数组且≤10 条、每条 `metric` 匹配 `[a-zA-Z0-9_.]+` 且 `role∈{value,status}` → 连线端点必须存在且非自环。
- 发布 = `published_json ← svg_json` 原子复制；`reset` 反向。删除为逻辑删除（全局 `logic-delete-field: deleted`，`application.yml:29-31`）。
- 实时值**不进图 JSON**：运行态由前端自取（`RuntimeView.vue:119-163`），后端只存结构与绑定。
- 无定时任务、无事务嵌套；`svc` 内 `@Transactional` 覆盖 insert/update。

### 3.5 一次图运行态取值算法（前端）

`loadValues()`（`RuntimeView.vue:119-163`）：
1. `GET /api/devices?pageNum=1&pageSize=200`（**注意：该端点不接受分页参数，也不传 siteId**）；
2. 按设备 `id` 升序；
3. 逐台 `GET /api/devices/{id}/state`（Redis Hash `{metric: value}`）；
4. 遍历图中所有节点 × 所有绑定，`value` 绑定取**第一个**上报该 metric 的设备值（`taken` 集合保证确定性），`status` 绑定覆盖写入并派发 `statusByNode[node.id] = Number(v)>0 ? 'closed' : 'open'`；
5. 值键 `nodeId:metric`，与 `OneLineRenderer.valueOf`（`OneLineRenderer.vue:143-145`）一致。
触发时机：60s 轮询 + 每次 SSE `telemetry.tick`（`:188-191`），以 `valuesInFlight` 去重。

---

## 4. 数据流

### 4.1 工单

| 层 | 证据 |
|---|---|
| 页面 | `frontend/src/views/workorder/List.vue`（ProTable + 新建抽屉 + 详情弹窗）；告警侧入口 `views/alert/Center.vue:46,124-133` |
| API 客户端 | `frontend/src/api/workorder.ts:31-55`（`listWorkOrders/getWorkOrder/createWorkOrder/createFromAlert/transitionWorkOrder/assignWorkOrder`，baseURL `/api`，`api/request.ts:47`） |
| Controller | `WorkOrderController.java` 6 端点 |
| Service | `WorkOrderService.java`（list 56-79 / detail 82-88 / create 92-95 / createFromAlert 99-112 / doCreate 115-135 / transition 142-188 / assign 192-213） |
| Mapper | `WorkOrderMapper`、`WorkOrderEventMapper`（纯 `BaseMapper`，**无 XML、无自定义 SQL**，无 `${}` 拼接 → 无注入面） |
| SQL | `insert` / `selectById` / `selectList` / `update(null, LambdaUpdateWrapper)` 均由 MP 生成（`WorkOrderService.java:130,173,205`）；逻辑删除对 `work_order` 无影响（该表无 `deleted` 列） |
| 表 | `work_order`（`V26:6-23`，索引 `idx_work_order_site(site_id,status)`）、`work_order_event`（`V26:25-35`，索引 `order_id`） |
| 事件/通道 | Kafka `energy.workorder`（key=`tenantId:id`，`application.yml:95`）→ SSE 事件名 `workorder.changed` |

`work_order` 字段：`id, tenant_id, site_id(NOT NULL), alert_record_id, title(128), description(512), assignee_id, status(16), priority(8), deadline, resolve_note(512), create_by, create_time, update_time, finish_time`；**无外键**（不引用 `site`/`sys_user`/`alert_record`）。

### 4.2 一次图

| 层 | 证据 |
|---|---|
| 页面 | `views/oneline/Designer.vue`（编辑/发布）、`views/oneline/RuntimeView.vue`（运行态）+ 共用 `components/oneline/OneLineRenderer.vue`（纯 SVG 渲染） |
| API 客户端 | `frontend/src/api/oneLine.ts:58-84`；常量 `OL_CANVAS_W/H`、`OL_NODE_TYPES` 与后端白名单同源（前端复制、非共享源） |
| Controller | `OneLineDiagramController.java` 7 端点 |
| Service | `OneLineDiagramService.java`（list 50-56 / mustGetOwned 58-65 / create 68-84 / saveSvg 88-95 / publish 99-108 / reset 112-121 / delete 124-129 / validateSvg 140-206） |
| Mapper | `OneLineDiagramMapper`（`BaseMapper`，无自定义 SQL） |
| 表 | `one_line_diagram`（`V33:7-21` + `V34:7-8` 部分唯一索引）；逻辑删除 `deleted` |
| 相邻读链 | 运行态调 `GET /api/devices`（`DeviceInstanceController.java:41-45`）与 `GET /api/devices/{id}/state`（`:78-81`）→ Redis Hash `device:state:{sn}`（`DeviceInstanceService.java:170-173`）；SSE `telemetry.tick` |

菜单/模块绑定：`V27:7-14`（menu id 70 `/workorders`）、`V33:24-31`（menu id 75/76 `/oneline` `/oneline-view`），均绑 `role_id=1`；模块注册 `ModuleCatalog.java:95-100`（`oneline`/`workorder` 均为 PREMIUM），租户 1 授权 `V38:16-22`。前后端路径一一对应，无 404 契约差。

---

## 5. 问题清单

### P0（致命）
（无）

### P1（严重）

**P1-1 全部写端点无 `@SaCheckRole`/`@SaCheckPermission`，与项目约定和前端路由权限不一致（越权）**
- 证据：`backend/src/main/java/com/energy/workorder/WorkOrderController.java:43-68`（create/from-alert/transition/assign）、`backend/src/main/java/com/energy/oneline/OneLineDiagramController.java:41-69`（create/saveSvg/publish/reset/delete）**均无注解**；约定见 `common/config/ModuleAccessRules.java:113-114`「付费模块…写端点另加 `@SaCheckRole(admin)` 控制角色」；同仓对照 `alert/controller/AlertRuleController.java:50`、`device/controller/DeviceInstanceController.java:70,84` 均有 `@SaCheckRole({"SUPER_ADMIN","admin"})`；前端 `router/index.ts:226` 却给一次图设计器加了 `roles: ['admin']`。
- 影响：任意登录的普通租户用户（只要有 `workorder`/`oneline` 模块）可直接调 API：改派工单、关闭他人工单、覆盖/删除他人在用的一次图（`DELETE /api/oneline/{id}` 为逻辑删除，运行态立即消失）；前端路由的角色限制只是 UX，不构成边界。
- 建议：写端点补 `@SaCheckRole({"SUPER_ADMIN","admin"}, mode=SaMode.OR)`（工单可细化为「指派/关闭」限 admin 或工单处理人）；并把模块规则与角色注解在一处登记，避免再度漂移。

**P1-2 一次图运行态取值：跨站点复用设备 + 串行 N+1 请求放大**
- 证据：`frontend/src/views/oneline/RuntimeView.vue:123-125` `request.get('/devices', { params: { pageNum: 1, pageSize: 200 } })` **未传 siteId**；后端 `device/controller/DeviceInstanceController.java:42-45` 支持 `siteId`，`DeviceInstanceService.java:40-63` **无分页**（`pageNum/pageSize` 被忽略，仅按可见站点过滤后全量返回）；随后 `RuntimeView.vue:130-138` 在 for 循环里**串行** `GET /devices/{id}/state`，每次 `telemetry.tick`（`RealtimePushService` 遥测冲刷，秒级）与 60s 轮询都会触发（`:188-191`）。
- 影响：(a) 多站点租户下，A 站点的图会把 B 站点同名设备的读数显示出来，数值错误且无提示；(b) 每轮 N+1（N=全部可见设备数，可达数百）串行 HTTP，秒级 tick 下形成持续压力，页面数值刷新滞后。
- 建议：`/devices` 传 `siteId`（并按站点分页/限制），后端提供「站点批量快照」端点（一次返回 siteId 下全部设备 state）替代逐台请求；`valuesInFlight` 只能防叠加不能降总量。

**P1-3 总线模式下工单事件先于事务提交发布，且在写事务内做同步阻塞 I/O**
- 证据：`backend/src/main/java/com/energy/workorder/WorkOrderService.java:216-224` 在 `@Transactional` 方法体内（调用点 `:133/:186/:211`）直接 `pub.publish(order, action)`，**未走** `afterCommit`；`WorkOrderEventPublisher.java:55` `kafkaTemplate.send(topic,key,json).get(3, TimeUnit.SECONDS)`；注入的 `KafkaTemplate` 来自 `iot/bus/TelemetryBusConfig.java:44-58`，**未设置 `max.block.ms`**（默认 60s）。
- 影响：(a) 事件在 DB 提交前发出，若随后提交失败/连接异常，消费者已把「工单已变更」推给 SSE 客户端 → 幽灵事件（与 `common/realtime/RealtimePushService.java:134-149` 明确声明的 afterCommit 语义冲突）；(b) broker 不可用时 `send()` 元数据等待可达 60s，`get(3s)` 只限制 future → **写事务与连接池被占满**，工单接口整体不可用；(c) 发送成功但 `.get` 超时会同时触发 fallback 直连 → 重复推送。
- 建议：改为 `TransactionSynchronizationManager.registerSynchronization(afterCommit -> pub.publish(...))`（或 `RealtimePushService.afterCommit` 内统一发总线）；生产者配置 `max.block.ms`（如 500ms）、失败只记日志不阻塞请求；消费端按 `id+action+updateTime` 幂等去重。

### P2（一般）

**P2-1 工单列表无分页，前端全量拉取再内存切片**
- `WorkOrderService.java:56-79` 无 `LIMIT`；`views/workorder/List.vue:161-172` 取全量后 `rows.slice(start, start+size)`；且每次 SSE `workorder.changed` 都全量刷新。
- 影响：工单量增长后单次响应与内存分页成本线性上升；`total` 也是前端数组长度（无法反映真实分页语义）。
- 建议：改用 MP `Page`（`MybatisPlusConfig.java:22-26` 已装分页插件、`maxLimit=500`），前端改用服务端分页。

**P2-2 建单缺 `siteId` 时返回 500 而非 400**
- `WorkOrderController.java:44-46` 透传 `req.getSiteId()`；`WorkOrderService.java:118` `assertSiteVisible(null)` 直接放行（`common/context/TenantContext.java:91-93`「null 直接放行」）→ `INSERT` 命中 `site_id NOT NULL`（`V26:9`）→ `DataIntegrityViolationException` → `GlobalExceptionHandler` 兜底 500「系统内部错误」。
- 前端可达路径：租户下无站点时 `List.vue:179` `siteId: sites.value[0]?.id` 为 `undefined`。
- 建议：服务层显式校验 `siteId != null` 抛 400；`WorkOrder` 改用带 `@Valid`/`@NotNull` 的入参 DTO。

**P2-3 一次图建图缺 `siteId` 直接 500**
- `OneLineDiagramController.java:43` `Long.valueOf(body.get("siteId"))` → `null` 抛 `NumberFormatException`（非 `IllegalArgumentException` 的白名单语义）→ 500。`body.get("name")`/`svgJson` 类型不符同理。
- 建议：改 DTO（`@NotNull Long siteId, @NotBlank @Size(max=128) String name, @NotBlank String svgJson`）。

**P2-4 告警转工单无幂等，可生成重复工单**
- `V26:6-23` 无 `alert_record_id` 唯一约束/唯一部分索引；`WorkOrderService.java:99-112` 无「已存在未关闭工单」检查；前端去重仅 1s 窗口（`api/request.ts:28,57-65`，`DEDUP_WINDOW_MS=1000`）。
- 影响：双击（>1s）、两人同时转单、刷新后重试 → 同一告警多张工单，运维重复出勤。
- 建议：`CREATE UNIQUE INDEX ... ON work_order(alert_record_id) WHERE status <> 'closed'`（部分唯一），或转单前查询同 `alert_record_id` 且未关闭的工单直接返回既有单。

**P2-5 一次图保存/发布/还原使用 `updateById` 全字段回写，无版本号 → 丢更新**
- `OneLineDiagramService.java:88-95`（saveSvg）先 `mustGetOwned` 读到实体（含 `publishedJson`），再 `updateById(d)` 写回全部非空列；`:99-108`（publish）、`:112-121`（reset）同。
- 影响：A 读到 `published=v1` 后 B 发布 v2，A 的保存把 `published_json` 覆盖回 v1（发布态被静默回滚）；两人同时编辑草稿亦互相覆盖。
- 建议：改为只 `set(svg_json, update_time)` 的定向 UPDATE；加 `version` 列做乐观锁，409 提示刷新。

**P2-6 一次图列表返回全部图形 JSON（含发布态），无分页/字段裁剪**
- `OneLineDiagramService.java:50-56` `selectList` 返回 `svg_json`+`published_json` 全列，单图上限 200 节点/400 连线 → 列表响应可达数 MB；运行态选择器只用 `id/name`（`RuntimeView.vue:82-89`）。
- 建议：列表只回 `id/name/publishTime/enabled`，图形 JSON 走详情端点。

**P2-7 单线图绑定模型无 `deviceId`，取值靠「首个上报该 metric 的设备」启发式**
- 模型：`api/oneLine.ts:21-35` `OlBinding{metric,role}`，节点无设备字段；后端 `validateSvg` 也不校验设备归属（`OneLineDiagramService.java:185-194` 仅校验 metric 字符串）；运行态实现见 `RuntimeView.vue:113-118` 注释与 `:141-153`。
- 影响：同一站点多台设备上报同名 metric（如 `activePower`）时取 id 最小者 → 图元数值与物理设备无确定对应；不同站点共用 metric 时（叠加 P1-2）更易错。
- 建议：绑定增加 `deviceId`（+可选 `pointKey`），保存时校验设备属于该站点；运行态按绑定精确取数。

**P2-8 设计器无法删除已有连线、无重命名、无未保存提示**
- `Designer.vue:211-215` 只有 `addLink`，无删除连线入口（删节点会连带删连线 `:217-223`，但单条连线删不掉）；`api/oneLine.ts:82-84` `deleteOneLineDiagram` 全仓无调用（删图无 UI）；`onSiteChange/onDiagramChange`（`:142-171`）切换站点/图直接丢弃草稿，无 dirty 校验。
- 影响：画错一条连线只能删节点重画；误切图丢编辑内容。
- 建议：连线列表 + 删除、图名编辑/删除入口、`beforeRouteLeave`/切换前 dirty 确认。

**P2-9 工单状态/优先级未进 `StatusTag` 映射表，界面直出英文枚举**
- `frontend/src/components/StatusTag.vue:16-52` 映射表仅含 `urgent/important/info/active/ack/...`，**无 `open/processing/resolved/closed`，也无 `high/normal/low`**；列表 `List.vue:27,31` 与详情 `:93,96` 均用 `<StatusTag :value="row.status"/>` → 兜底显示原值（`StatusTag.vue:54-59`）。
- 影响：工单列表显示 “open / normal” 而非「待处理 / 普通」，与全站中文文案不一致；`urgent`→「紧急」但 `high`→「high」，同列混排中英。
- 建议：StatusTag 补 4 个工单状态 + 4 个优先级（含颜色），或页内显式映射。

**P2-10 工单列表缺站点/处理人维度，派单功能前端未接**
- `List.vue:7-15` 仅状态筛选；`loadOrders` 只传 `status`（`:162-164`）；`api/workorder.ts:53-55` `assignWorkOrder` 无任何调用（grep 仅定义处）；后端支持 `siteId/assigneeId` 过滤（`WorkOrderService.java:56-79`）。
- 影响：多站点租户无法按站点看单，列表无「站点」列；派单只能靠 API，实际业务闭环缺失（建单即无处理人）；`assigneeId` 以 `#id` 展示（`List.vue:36`）不可读。
- 建议：补站点/处理人筛选与列、处理人选择器（接 `assign`），展示用户名。

**P2-11 `deadline` 落库后无任何消费方：无超时提醒、无升级**
- `deadline` 仅出现在 `WorkOrder.java:51`、`WorkOrderService.java:93-94,116,127`（建单透传）与前端类型 `api/workorder.ts:15`；全仓 `@Scheduled` 清单无 workorder 任务；前端建单表单无该字段（`List.vue:65-85`）。
- 影响：任务要求「超时/升级」实际为零；工单可能长期停留在 processing 无人推动。
- 建议：`@Scheduled` 扫描 `deadline < now() AND status IN ('open','processing')` → 写 `work_order_event(timeout)` + 告警/SSE + 可配升级（改派上级或提优先级）；前端补 deadline 录入与逾期高亮。

**P2-12 状态机无「验收/退回」路径，关闭无原因**
- `WorkOrderService.java:40-45` `resolved → {closed}`，**无 `resolved → processing`（验收不通过退回）**，也无 `reopen`；`close` 不要求 note（`:158-160` 只对 resolve 强制），`work_order` 无 `close_reason` 列（`V26:6-22`）。
- 影响：任务书要求的「验收」环节无法表达；验收不通过只能关单另建，留痕断裂；无法区分「正常关闭」与「取消作废」。
- 建议：增加 `verified/closed` 或 `resolved → processing` 退回动作 + `close_reason`/验收人字段；统计口径按原因拆分。

**P2-13 工单 SSE 消费组默认不按实例隔离**
- `WorkOrderEventConsumer.java:30-31` `groupId = "energy-workorder-${energy.bus.client-id:ems}"`，而 `application.yml:92` `client-id: ${KAFKA_CLIENT_ID:energy-admin-bus}` 默认值全实例相同。
- 影响：双实例部署且未按实例覆盖 `KAFKA_CLIENT_ID` 时，两实例进同一消费组 → topic 分区只投给其中一个实例 → 另一实例的 SSE 客户端收不到 `workorder.changed`，列表不自动刷新（注释 `WorkOrderEventConsumer.java:12-16` 声称“消费组按实例独立”，实现依赖运维配置）。
- 建议：消费组名追加 `HOSTNAME`/实例号，或用广播语义（每实例独立 group），并在 yml 注释中固化。

**P2-14 `@KafkaListener` 未受 `energy.bus.enabled` 约束（开关不对称）**
- 发布侧 `WorkOrderEventPublisher.java:29` 有 `@ConditionalOnProperty(energy.bus.enabled=true)`；消费侧 `WorkOrderEventConsumer.java:30` 只有 `@KafkaListener`，无任何条件注解；全仓 yml 无 `spring.kafka.*`（`application.yml` 无该段）。
- 影响：默认 `energy.bus.enabled=false` 的部署仍会启动 3 个 Kafka 消费容器（本切片 + alert + telemetry 同模式），连默认 `localhost:9092`，持续重连告警日志、占用消费线程；与「关闭总线=历史行为」的文档语义不符。
- 建议：给 Consumer 加同样的 `@ConditionalOnProperty`（或用 `@KafkaListener(autoStartup="${energy.bus.enabled:false}")`）。

**P2-15 时间来源混杂、时区语义不清**
- `work_order.create_time` 由 DB `DEFAULT now()`（`V26:19`），而 `update_time`/`finish_time`/事件 `create_time` 由 JVM `LocalDateTime.now()`（`WorkOrderService.java:166,171,178,183,209,234`）；列为 `TIMESTAMP`（无时区，`V28:8-15`）；`spring.jackson.time-zone: GMT+8`（`application.yml:17`）**对 `LocalDateTime` 无效**（只影响 `Date`）；前端 `utils/format.ts:38-45` 用 `new Date(iso)` 按本地时区直接解析无偏移字符串。
- 影响：容器 TZ≠数据库会话 TZ 时，同一行的 `create_time` 与 `update_time` 相差整数小时；容器默认 UTC 时，界面显示比北京时间早 8 小时（工单创建时间、留痕时间轴、`deadline` 判断均受影响）。
- 建议：全链路统一 `OffsetDateTime/Instant` + `TIMESTAMPTZ`，或显式固定 JVM `-Duser.timezone=Asia/Shanghai` 与 DB `TimeZone=Asia/Shanghai` 并写入部署文档；时间列改由 MyBatis-Plus `MetaObjectHandler` 统一填充，避免 DB/JVM 双时钟。

**P2-16 `assign` 不校验处理人是否存在、同租户、可见站点**
- `WorkOrderService.java:192-213` 仅校验非空与工单状态，随后直接写 `assignee_id`。
- 影响：可指派给不存在/他租户/无该站点权限的用户 → 显示 `#123` 但对方登录看不到单，责任真空；无审计可读性。
- 建议：`sys_user` 同租户 + 站点可见性校验；前端只列可选用户。

### P3（轻微）

1. **`cut()` 可能切断 UTF-16 代理对** → `WorkOrderService.java:253-257`（`substring(0,max)`），emoji/生僻字在 512 边界处变成乱码；建议按 code point 截断。
2. **静默截断无提示**：`description`/`resolve_note`/`note` 超 512 直接截断（`WorkOrderService.java:124,168,185`），前端 textarea（`List.vue:75`）与 `ElMessageBox.prompt`（`:209-211`）都无 `maxlength`。
3. **新建图元 id 用毫秒时间戳** → `Designer.vue:178` `id: 'n' + Date.now()`，同毫秒连续点击产生重复 id，保存时被后端 400 拒（`OneLineDiagramService.java:166-168`）。
4. **弹窗取消产生未捕获 rejection**：`Designer.vue:229-232`、`:266`、`List.vue:201`、`:209`（`ElMessageBox.prompt/confirm` 取消即 reject，调用链无 catch）。
5. **数据加载无错误处理**：`RuntimeView.vue:82-89`（`loadDiagrams`）、`Designer.vue:149-171`、`Designer.vue:233-235` 均无 try/catch，`void loadDiagrams()` 失败后页面停在空态且无重试入口（不同于仓库既有 `usePageData` 三态约定，`composables/usePageData.ts:8-14`）。
6. **留痕动作英文直出** → `List.vue:112` `{{ e.action }}`（create/start/resolve/close/assign），与全站中文不一致。
7. **`enabled` 字段从不使用** → `OneLineDiagram.java:39`、`V33:15`，服务层无过滤、前端无展示；存在「停用图仍被运行态展示」的语义空洞。
8. **无外键、无 `(tenant_id, create_time)` 索引** → `V26:6-35`：站点/用户/告警删除后 `work_order` 留下悬空引用；列表按 `tenant_id` + `create_time DESC` 排序无复合索引（仅有 `(site_id,status)`）。
9. **无附件/图片上传能力** → 本切片 grep `MultipartFile|upload` 为空：工单无法附现场照片，一次图无法附图；任务要求项缺失但不在既有接口契约内。
10. **`svgJson` 请求体无大小上限** → `OneLineDiagramController.java:42-50` `Map<String,String>` 无 `@Size`/`spring.servlet.multipart` 约束，可写入超大 TEXT 拖累读取与渲染（仅校验节点/连线条数）。
11. **连线未查重** → `OneLineDiagramService.java:196-205` 允许同一 `from→to` 多条；渲染层按 index 出多条完全重合的线（`OneLineRenderer.vue:17-27`）。
12. **运行态默认展示草稿** → `RuntimeView.vue:106` `parseOlSvg(d.publishedJson ?? d.svgJson)`，未发布时展示编辑中草稿（仅角标提示“未发布”），易被误认为生产接线。
13. **新建工单表单无字段级校验** → `List.vue:65-85` `<el-form :model="form">` 无 `:rules`/`prop`，仅靠 `onSave` 手写 title 判空（`:184-187`）与 `el-form-item required` 视觉星号；站点为空、描述超长均无前端拦截（超长由后端 `cut` 静默截断）。
14. **详情弹窗信息不全** → `List.vue:88-116` 无站点、处理人姓名、创建人、deadline、处理耗时；无法判断超期。
15. **`WorkOrder` 直接作为 `@RequestBody`**（`WorkOrderController.java:44`）：当前实现只取 6 个字段，暂无可利用的批量赋值；但若后续改为 `insert(req)` 即成越权/篡改面，建议先收敛为 DTO。

### 前后端契约一致性核对（专项）

| 项 | 后端 | 前端 | 结论 |
|---|---|---|---|
| 工单状态枚举 | `WorkOrder.java:23-26` open/processing/resolved/closed | `api/workorder.ts:12` 同；`List.vue:9-12` 同 | ✅ 一致（但展示未本地化，见 P2-9） |
| 工单优先级 | `WorkOrderService.java:47` urgent/high/normal/low | `List.vue:79-82` 同 | ✅ 一致 |
| 流转动作 | start/resolve/close（`WorkOrderService.java:148-153`） | `api/workorder.ts:49` 同 | ✅ 一致 |
| 派单 | `POST /{id}/assign` 存在 | `assignWorkOrder` 已定义**未使用** | ⚠️ 能力未接（P2-10） |
| 详情结构 | `Map{order, events}`（`WorkOrderService.java:87`） | `{ order, events }`（`api/workorder.ts:36`） | ✅ 一致 |
| 一次图节点/连线 schema | `OneLineDiagramService.java:24-27,160-205` | `api/oneLine.ts:28-45` | ⚠️ 后端**允许 `bindings` 缺失**（`:177-181`「缺失视为空数组」），前端 `OlNode.bindings` 为必填且 `OneLineRenderer.vue:139-145`、`Designer.vue:34-42` 直接 `node.bindings.filter/for` → 缺字段的图（手写 JSON/旧数据）渲染即抛错、整图白屏 |
| 画布尺寸/图元类型 | `OneLineDiagramService.java:38-44` | `api/oneLine.ts:4-17`（复制常量） | ✅ 值一致，但双份维护，改一处即漂移 |
| 绑定取值键 | 无（后端不参与取值） | `nodeId:metric`（`RuntimeView.vue:145` / `OneLineRenderer.vue:144`） | ✅ 内部一致 |
| 设备接口参数 | `/devices` 支持 `siteId`、**不支持分页**（`DeviceInstanceController.java:42`、`DeviceInstanceService.java:40-63`） | 传 `pageNum/pageSize`、不传 `siteId`（`RuntimeView.vue:123-125`） | ❌ 契约误用（P1-2） |
| SSE 事件名 | `workorder.changed`（`RealtimePushService.java:131`） | `api/realtime.ts:16`、`List.vue:224` | ✅ 一致 |

---

### 附：本次走查读到的文件（证据基线）

后端：`workorder/{WorkOrder,WorkOrderEvent,WorkOrderService,WorkOrderController}.java`、`workorder/eventbus/{WorkOrderEventPublisher,WorkOrderEventConsumer}.java`、`workorder/mapper/*`、`oneline/{OneLineDiagram,OneLineDiagramService,OneLineDiagramController}.java`、`oneline/mapper/OneLineDiagramMapper.java`、`common/config/{ModuleAccessRules,SaTokenConfigure,TenantModuleInterceptor,TenantContextInterceptor,MybatisPlusConfig}.java`、`common/context/TenantContext.java`、`common/exception/GlobalExceptionHandler.java`、`common/realtime/RealtimePushService.java`、`common/result/Result.java`、`system/service/ModuleCatalog.java`、`device/controller/DeviceInstanceController.java`、`device/service/DeviceInstanceService.java`、`iot/bus/TelemetryBusConfig.java`、`alert/entity/AlertRecord.java`、`application.yml/application-prod.yml`、迁移 `V26/V27/V28/V33/V34/V38`。
前端：`views/workorder/List.vue`、`views/oneline/{Designer,RuntimeView}.vue`、`components/oneline/OneLineRenderer.vue`、`components/{StatusTag,ProTable}.vue`、`api/{workorder,oneLine,request,realtime}.ts`、`composables/usePageData.ts`、`utils/format.ts`、`router/index.ts`、`views/alert/Center.vue`。
