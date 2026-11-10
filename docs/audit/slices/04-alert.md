# 切片4：告警（规则引擎/事件/与工单联动）走查报告

> 审计范围：`backend/src/main/java/com/energy/alert/**`（controller/engine/entity/dto/mapper/eventbus/lf/service）、`com/energy/workorder/eventbus/*`（告警→工单事件部分）、`WorkOrderService.createFromAlert`（告警转单联动）、前端 `frontend/src/views/alert/Center.vue`、`views/admin/AlertRules.vue`、`views/admin/AlertRuleTemplates.vue`、`api/alert.ts|alertRule.ts|alertSilence.ts`、`components/alert/RuleFlow.vue`、移动端 `mobile/src/pages/alert/list.vue`、`mobile/src/api/alert.ts`、Flyway V22/V52/V53 及 alert 相关建表迁移。

---

## 1) 功能清单（用户视角）

| # | 功能 | 说明 |
|---|------|------|
| 1 | 告警规则画板（RuleFlow） | 自上而下匹配、命中即停；站点泳道 +「全部站点」兜底泳道；拖拽调序/跨泳道改绑站点（AlertRules.vue:32-40） |
| 2 | 告警规则 CRUD | 指标+比较符(gt/lt/eq)+阈值+级别(urgent/important/info)+文案模板；启停开关（AlertRules.vue:74-84,386-419） |
| 3 | 规则拖拽排序持久化 | ids 顺序即目标顺序，逐条写 sort（AlertRuleController.java:62-67 → AlertRuleService.reorder:140-154） |
| 4 | 创建去重 | 同租户同站点同指标/操作符/阈值且启用的规则禁止重复创建/引用（AlertRuleService.java:175-199） |
| 5 | 平台告警规则模板 | 平台维护模板（is_template=1），客户参考 + 一键引用复制为本租户规则（AlertRuleController.java:96-135） |
| 6 | 告警记录分页查询 | 按 级别/状态/站点 过滤；超管可传 tenantId 下钻（AlertRecordController.java:40-49） |
| 7 | 告警确认（ack） | 单条确认，OpLog 留痕（AlertRecordController.java:60-64） |
| 8 | 告警恢复（recover） | 手动置 recovered（AlertRecordController.java:75-79） |
| 9 | 告警自动恢复-值回落 | 遥测值回到阈值内自动把同规则同设备 active 记录置 recovered（DedupNode 之外的恢复路径在 ThresholdNode 未命中即中断——见 §3.4 问题） |
| 10 | 告警自动恢复-离线超时 | 每 5 分钟扫描设备停报>30min（或设备已删）的 active/ack 告警自动恢复（AlertTimeoutRecoveryJob.java:36-58） |
| 11 | 告警去重/风暴抑制 | 责任链 DedupNode：同 rule+device 已有 active 即中断（DedupNode.java:33-47）；旧引擎另有 30min 静默窗口+合并刷新（仅死代码路径） |
| 12 | 告警静默 | Redis TTL 静默某规则（30min~7天档位），到期自动解除（AlertSilenceService.java:43-63；alertSilence.ts:4-14） |
| 13 | 告警实时推送 | Kafka `energy.alert` 解耦 → 各实例消费 → SSE `alert.fired` 扇出 + 前端弹窗（NotifyNode.java:67-87、AlertEventConsumer.java:36-67、Center.vue:136-147） |
| 14 | Webhook 站外通知 | 可配 `energy.notify.webhook-url`，fire-and-forget 异步 POST + X-Webhook-Secret（WebhookNotifier.java:38-109） |
| 15 | 告警一键转工单 | Web 告警中心/移动端 → POST /api/work-orders/from-alert/{id}（Center.vue:124-133、list.vue:104-119、WorkOrderService.java:99-112） |
| 16 | 移动端告警列表 | 卡片展开、确认告警、转工单；仅首页 20 条（mobile list.vue:52-60） |
| 17 | 业务指标 | alert.triggered / alert.recovered / notify.webhook{result} 计数（NotifyNode.java:66、AlertRecordService.java:88、WebhookNotifier.java:97-103） |

注：范围要求的「阈值/持续时间/恢复」中，**持续时间(duration)维度不存在**——规则结构只有单帧阈值比较，无持续时间/去抖参数（见 §5 P2-1）。

## 2) 端点清单（15 个）

全局门禁：`SaTokenConfigure` 对 `/api/**` 强制 checkLogin（SaTokenConfigure.java:55-57）；模块门禁 `ModuleAccessRules`：`read(/api/alert/records/**)=alert|dashboard|bigscreen`、`write(records)=alert`、`any(rules)=alert`、`any(silence)=alert|admin`、`any(/api/work-orders/**)=workorder`（ModuleAccessRules.java:109-112,128）。以下「登录」=全局 checkLogin+模块拦截已通过。

| # | 方法 路径 | 权限注解 | 入参 | 返回 | Service 链 |
|---|-----------|----------|------|------|------------|
| 1 | GET /api/alert/rules | 登录（无 @SaCheck*） | query: siteId? | `Result<List<AlertRule>>` | AlertRuleService.list → assertSiteVisible/getVisibleSiteIds 过滤 + MATCH_ORDER 排序（AlertRuleService.java:109-132） |
| 2 | POST /api/alert/rules | @SaCheckRole(SUPER_ADMIN,admin OR) | body AlertRuleRequest{siteId?,deviceId?,metric,op,threshold:BigDecimal,level,messageTpl?,name?,enabled?}（无任何校验注解，service 手工校验 metric/threshold 非空:292-296） | `Result<AlertRule>` | create → assertSiteVisible → assertNoDuplicate → sort=tail+1 → insert（:34-53） |
| 3 | PUT /api/alert/rules/sort | @SaCheckRole(SUPER_ADMIN,admin OR) | body `{ids:[Long]}`（Map 取 "ids"，null 抛 BusinessException） | `Result<Void>` | reorder：@Transactional，逐条 `update set sort=i where id=? and tenant_id=? and is_template=0`（:140-154） |
| 4 | PUT /api/alert/rules/{id} | @SaCheckRole(SUPER_ADMIN,admin OR) | path id + body AlertRuleRequest（PUT 全量替换语义） | `Result<AlertRule>` | update：@Transactional，租户归属+非模板+新旧站点双守卫，updateById 后显式 SET site/device/messageTpl 实现「清空」（:62-85） |
| 5 | DELETE /api/alert/rules/{id} | @SaCheckRole(SUPER_ADMIN,admin OR) | path id | `Result<Void>` | delete：归属+非模板+站点守卫 → deleteById（:92-101） |
| 6 | GET /api/alert/rules/templates | 登录 | 无 | `Result<List<AlertRule>>` | listTemplates：is_template=1 按 id 倒序（:211-215） |
| 7 | POST /api/alert/rules/templates | @SaCheckRole(SUPER_ADMIN) | body AlertRuleRequest（name 前端必填，后端不校验） | `Result<AlertRule>` | createTemplate：tenant=1、site/device 强制 null、is_template=1（:218-230） |
| 8 | PUT /api/alert/rules/templates/{id} | @SaCheckRole(SUPER_ADMIN) | path id + body | `Result<AlertRule>` | updateTemplate（:233-245） |
| 9 | DELETE /api/alert/rules/templates/{id} | @SaCheckRole(SUPER_ADMIN) | path id | `Result<Void>` | deleteTemplate（:248-254） |
| 10 | POST /api/alert/rules/templates/{id}/copy | @SaCheckRole(SUPER_ADMIN,admin OR) | path id + query siteId? | `Result<AlertRule>` | copyFromTemplate：复制为 is_template=0、enabled=1、sort=tail+1，assertNoDuplicate（:260-290） |
| 11 | GET /api/alert/records | 登录（read 模块 alert/dashboard/bigscreen） | query: siteId?,level?,status?,tenantId?(超管),page=1,size=20 | `Result<Page<AlertRecordVO>>`（VO=实体+levelLabel 中文） | SiteScopeSupport.withTenantSiteScope → AlertRecordService.page：租户过滤+可见站点 IN + level/status eq + occur_time 倒序分页（AlertRecordService.java:37-61） |
| 12 | POST /api/alert/records/{id}/ack | 登录 + @OpLog(告警/确认告警)（无角色注解） | path id | `Result<AlertRecord>` | ack：mustGet(租户+站点守卫) → status=ack、ackTime=now → updateById（:69-75） |
| 13 | POST /api/alert/records/{id}/recover | 登录 + @OpLog | path id | `Result<AlertRecord>` | recover：mustGet → status=recovered、recoverTime=now → updateById + metrics（:83-90） |
| 14 | POST /api/alert/silence | @SaCheckRole(SUPER_ADMIN,admin OR) | body SilenceRequest{ruleId,minutes?}(null→0) | `Result<Void>` | silence：minutes∈(0,10080]，规则存在 + assertSiteVisible(siteId) → Redis SETEX `alert:silence:{ruleId}` + SADD index（AlertSilenceService.java:43-63） |
| 15 | GET /api/alert/silence/active | 登录（无角色注解） | 无 | `Result<List<Long>>` | listActive：SMEMBERS index → 逐个 EXISTS 过滤 TTL 过期（:84-104） |

## 3) 核心业务逻辑

### 3.1 评估引擎（责任链，现行生效）
- 入口：`TelemetryBuffer.persistBatch`（device/service/TelemetryBuffer.java:162-212）——遥测批量落库**事务提交后**，逐帧构造 `TelemetryEvent(siteId,deviceId,metric,value,tenantId)`（tenantId 来自设备缓存，非 ThreadLocal）调 `ChainAlertEvaluator.evaluate`。
- `ChainAlertEvaluator`（@Primary，ChainAlertEvaluator.java:22-73）：按 Spring @Order 注入节点列表 [ThresholdNode(10) → DedupNode(20) → NotifyNode(30)]，任一节点 `shouldRun=false` 即 break；整体 try/catch 吞异常仅 log.error。
- `ThresholdNode`（ThresholdNode.java:51-99）：`metric→rules` 60s 内存缓存（TTL 60_000ms，>512 条整体 clear），查 `enabled=1 and metric=?`（**无 is_template=0 过滤**），按 `AlertRule.MATCH_ORDER`（站点专属→全部站点兜底→sort 升序→id 倒序，AlertRule.java:22-25）排序后在内存做租户+设备+站点匹配，`match()` 用 BigDecimal.compareTo 实现 gt/lt/eq（:118-130），命中回填 ruleId/level/message（模板渲染 {metric}{value}{op}{threshold}）并放行；未命中中断链。
- `DedupNode`（DedupNode.java:33-47）：`selectCount(rule_id=?, [device_id=?], status='active')>0` 即中断（风暴抑制）；deviceId 为空时退化为全规则去重。
- `NotifyNode`（NotifyNode.java:53-98）：insert alert_record(status=active, occur_time=now, tenantId=ctx) → metrics.alertTriggered → 总线启用（energy.bus.enabled=true）时 `AlertEventPublisher.publish`（Kafka 同步 get(3s)），否则回退直连 SSE + webhook；按 level 打 error/warn/info 日志。

### 3.2 事件流（Kafka 解耦）
- `AlertEventPublisher`（@ConditionalOnProperty energy.bus.enabled，AlertEventPublisher.java:30）：告警记录 JSON → topic `energy.alert`（可配 energy.bus.topic-alert），key=`tenantId:recordId`，`send(...).get(3, TimeUnit.SECONDS)` 同步等待确认，失败返回 false。**注意：NotifyNode 未使用返回值**——publish 失败返回 false 时（NotifyNode.java:69-71）不会回退直连 SSE/Webhook，与类注释「调用方 fallback 直连」不符（SSE/webhook 静默丢失，前端有轮询兜底）。
- `AlertEventConsumer`（AlertEventConsumer.java:36-67）：`@KafkaListener(topics=energy.alert, groupId="energy-alert-{client-id}")`——消费组按实例独立 → **每实例都消费全量事件**：各自推本实例 SSE（跨实例扇出，设计意图）+ 各自发 Webhook（**外部重复通知，见 P2**）；value 以字符串回传后 Long/Double 宽松解析（:70-79）；解析失败整条事件丢弃仅日志。
- 工单侧对称：`WorkOrderEventPublisher`（publish 失败回退 afterCommit 直连 SSE，WorkOrderEventPublisher.java:45-66）→ `WorkOrderEventConsumer`（topic `energy.workorder`，groupId 按实例，WorkOrderEventConsumer.java:30-44）→ SSE `workorder.changed`。

### 3.3 生命周期状态机
- 状态：`active → ack（人工确认）→ recovered（人工/自动恢复）`；`active → recovered`（值回落/超时任务）。
- 触发：责任链命中且无同 rule+device active 记录 → 新建 active。
- 确认：POST ack → status=ack + ackTime（**无前置状态校验**：recovered 记录可被改回 ack；不记录操作人）。
- 恢复：a) 手动 recover（同样无状态守卫，recovered 可被重复 recover 刷新 recoverTime）；b) 值回落自动恢复——**现行责任链没有该逻辑**：ThresholdNode 未命中即中断整条链，恢复分支只存在于废弃的 AlertEvaluator.evaluate:56-61（调 AlertDedupService.recoverActive）；现行链下 active 告警只能靠人工恢复或超时任务收敛；c) `AlertTimeoutRecoveryJob` @Scheduled(fixedRate=5min, initialDelay=60s)：`selectTimeoutActive`（AlertRecordMapper.java:22-31）= alert_record LEFT JOIN device_instance，status IN(active,ack) 且 recover_time IS NULL 且（设备已删/sn 空/30 分钟内无遥测）→ 逐条置 recovered。
- 关闭：无「关闭(closed)」终态；recovered 即终态。

### 3.4 去重/风暴抑制
- 责任链路径：仅「存在 active 即抑制」（无时间窗、无合并刷新 occur_time/value——`AlertDedupService.shouldSuppress/mergeOccurrence`（:47-92）只在死代码 AlertEvaluator 路径被调用）。
- 静默：AlertSilenceService，Redis `alert:silence:{ruleId}` TTL + `alert:silence:index` Set 下标；isSilenced 在旧引擎里使用——**责任链三个节点均未调用 AlertSilenceService**，即现行引擎下「规则静默」功能不生效（仅前端标签展示），见 §5 P1-3。

### 3.5 告警 → 工单联动
- `WorkOrderController POST /api/work-orders/from-alert/{alertRecordId}`（WorkOrderController.java:49-56）→ `WorkOrderService.createFromAlert`（WorkOrderService.java:98-112，@Transactional）：租户归属校验（他租户 404）+ assertSiteVisible → 标题缺省 `[告警] {message}`（截 128）、描述 `metric=.. value=..`（截 512）→ `doCreate` 单条 INSERT work_orders(alert_record_id) + 工单事件留痕（"转自告警#id"）+ afterCommit SSE；告警记录本身**不回写任何状态**（V26 迁移注释明确 work_orders 只引用 alert_record id）。
- 无自动建单：告警触发不会自动生成工单，仅人工一键转单（Web/移动端）。

### 3.6 lf 模块用途
`com.energy.alert.lf` = 告警责任链（lightweight flow）实现包：`AlertRuleNode`（shouldRun/run SPI，@Order 排序）+ `AlertContext`（链上共享上下文）+ 三个节点（Threshold/Dedup/Notify）+ `WebhookNotifier`（HTTP client 实例级复用、连接超时 3s、请求超时 5s、sendAsync fire-and-forget、URL 非法启动即停用）。与 `engine` 包的旧单体 `AlertEvaluator` 并存，ChainAlertEvaluator 标 @Primary 接管。

### 3.7 定时任务
- `AlertTimeoutRecoveryJob.recoverTimeoutAlerts`：每 5 分钟；扫描+逐条 updateById；无租户过滤（系统任务合理）、无 LIMIT/分批。

## 4) 数据流

### 4.1 前端 Web
- 告警中心 `views/alert/Center.vue` → `api/alert.ts`（GET /alert/records?page&size&level&status[&tenantId]、POST /alert/records/{id}/ack、POST /alert/records/{id}/recover）→ AlertRecordController → AlertRecordService.page/ack/recover → AlertRecordMapper（MyBatis-Plus BaseMapper）→ `alert_record`。设备名映射：`api/device.ts listDevices()`（GET /api/devices 裸数组全量）本地 Map。
- 规则页 `views/admin/AlertRules.vue` → `api/alertRule.ts`（GET/POST/PUT/DELETE /alert/rules、PUT /alert/rules/sort、templates 五件套、copy）→ AlertRuleController → AlertRuleService → AlertRuleMapper → `alert_rule`；静默：`api/alertSilence.ts` → POST /alert/silence、GET /alert/silence/active → Redis。
- 模板页 `views/admin/AlertRuleTemplates.vue`（superOnly 路由）→ 同 alertRule.ts templates API。
- 实时：`api/realtime.ts subscribeRealtime` → SSE `/api/realtime`（RealtimeController）事件 `alert.fired`/`workorder.changed`/`telemetry.tick`，与后端 RealtimePushService.publish 事件名一致（RealtimePushService.java:101-132）。
- 转工单：`api/workorder.ts createFromAlert` → POST /work-orders/from-alert/{id} → WorkOrderService。

### 4.2 移动端
- `mobile/src/pages/alert/list.vue` → `mobile/src/api/alert.ts`（GET /alert/records?page=1&size=20、POST /alert/records/{id}/ack、POST /work-orders/from-alert/{id} body={}）→ 同后端。

### 4.3 后端链路（引擎）
- 设备 MQTT/HTTP 上报（IoT 切片）→ TelemetryBuffer 缓冲 → 冲刷线程 persistBatch：JdbcTemplate batchUpdate → `device_telemetry`（TimescaleDB 超表）+ `device_instance.last_heartbeat`；事务外逐帧 → ChainAlertEvaluator → `alert_record` INSERT → Kafka `energy.alert` → AlertEventConsumer → SSE `/api/realtime` + Webhook HTTP。
- 超时恢复：@Scheduled → SQL JOIN `alert_record × device_instance × device_telemetry` → UPDATE alert_record。
- 涉及 DB 表：**alert_rule、alert_record**（本切片写）；只读关联 device_instance、device_telemetry；work_orders 引用 alert_record_id（工单切片）。
- MQTT topic：本切片不直接触达（经 TelemetryBuffer 间接）；Kafka：`energy.alert`、`energy.workorder`；SSE：`alert.fired`、`workorder.changed`；Redis：`alert:silence:*`。

### 4.4 迁移
- V1: alert_rule/alert_record 建表（V1__init_schema.sql:244-272，唯一索引 idx_alert_site(site_id,status)）；V4/V14: 种子规则；V22: `sort INT DEFAULT 0` + idx_alert_rule_sort(tenant_id,sort)；V26: work_orders.alert_record_id；V52: `is_template`+`name` 列（**注释声明 flyway.target=47，需手动应用**）；V53: 平台模板菜单。

## 5) 问题清单

### P1（严重）
1. **[P1] 平台模板规则参与真实告警匹配**：ThresholdNode 查询只过滤 `enabled=1`+metric，未排除 `is_template=1`（ThresholdNode.java:82-84）；模板行 tenant_id=1 且 enabled 默认 1（AlertRuleService.java:222-227），scopeMatches 仅按租户相等（:95-99）→ 租户 1（默认/演示租户）的设备遥测会命中平台模板并产生真实 alert_record，模板从「参考配置」变成「生效规则」。建议：查询加 `.eq(AlertRule::getIsTemplate, 0)`。
2. **[P1] 静默功能在现行引擎中失效**：ChainAlertEvaluator 的三个节点均未调用 `AlertSilenceService.isSilenced`（grep 全 lf/engine 包无引用），「静默中的规则不再产生新告警」仅靠 DedupNode 的 active 存在性检查间接掩盖（静默期内若告警被人工恢复，新帧立即重新触发）；静默只剩前端标签作用。建议：在 ThresholdNode 后或 DedupNode 前接入 isSilenced 短路。
3. **[P1] 静默接口跨租户越权**：AlertSilenceService.silence 仅 `assertSiteVisible(rule.getSiteId())`（AlertSilenceService.java:58），而 `assertSiteVisible(null)` 直接放行（TenantContext.java:90-93）→ 租户 A 的 admin 可对租户 B 的「全部站点」兜底规则（site_id=null，id 序号可枚举）开启静默，压制他租户告警。建议：补租户归属校验（同 AlertRuleService.assertOwnedByCurrentTenant:157-162）。
4. **[P1] 告警「值回落自动恢复」在生效链路中缺失**：恢复逻辑只在死代码 AlertEvaluator.evaluate:56-61（recoverActive）；现行责任链 ThresholdNode 未命中即中断（:67-68），不触发恢复 → 指标恢复正常后告警永久挂 active，只能靠 5 分钟级超时任务（设备停报判定）或人工恢复，实时性/正确性双失。建议：在链中增加 RecoveryNode（未命中时 recoverActive）或恢复 AlertEvaluator 的恢复语义。
5. **[P1] 热路径无索引 count 查询**：DedupNode 每个命中帧执行 `selectCount(rule_id=?, status='active')`（DedupNode.java:37-40），alert_record 仅有 idx_alert_site(site_id,status)（V1__init_schema.sql:272），rule_id 无索引 → 告警风暴期间按表体积线性扫描，随历史增长持续恶化。建议：加 `(rule_id, device_id, status)` 部分索引（WHERE status='active'）或改用 Redis/内存去重。

### P2（一般）
1. **[P2] 规则无持续时间/去抖维度**：范围宣称「阈值/持续时间/恢复」，实体与引擎只有单帧阈值比较（AlertRule.java:40-47、ThresholdNode.match:118-130），瞬时毛刺直接成单（仅靠 active 去重限流）。属功能缺口，需产品决策。
2. **[P2] ack/recover 无状态机守卫**：ack 可把 recovered 记录改回 ack（AlertRecordService.ack:69-75 无 status 检查）；recover 可重复执行刷新 recoverTime（:83-90）；前端按钮禁用（Center.vue:40-45）只是 UI 约束。且 ack 不记录操作人（alert_record 无 ack_by 列，AlertRecord.java:16-57；仅 OpLog 旁路留痕）。建议：service 层状态前置校验 + 增加 ack_by。
3. **[P2] 双实例 Webhook 重复通知**：AlertEventConsumer 每实例独立消费组各自消费全量事件（AlertEventConsumer.java:16-18,36-37），SSE 扇出是设计意图，但 webhookNotifier.send 同样每实例执行一次（:53-57）→ N 实例 = N 次外部通知。建议：webhook 移到发布端或引入分布式去重。
4. **[P2] Kafka 发布同步阻塞评估线程**：publish 用 `send(...).get(3,SECONDS)`（AlertEventPublisher.java:59），broker 抖动时每条告警最多阻塞冲刷线程 3s，与「削峰解耦」目标相悖；且 NotifyNode 忽略 publish 返回值（NotifyNode.java:69-71），发布失败后 SSE/webhook 静默丢失（类注释声称会 fallback 直连，未实现）。建议：异步发送+回调兜底，失败走直连分支。
5. **[P2] 超时恢复任务粗放**：selectTimeoutActive 无 LIMIT 全量加载（AlertRecordMapper.java:22-31）+ 逐条 updateById（AlertTimeoutRecoveryJob.java:50-55）；`device_telemetry` 相关子查询逐行 NOT EXISTS；低频指标（如日读数）设备 30 分钟无遥测即被误判离线、真实存在的越限告警被自动 recovered（业务语义失真，AlertTimeoutRecoveryJob.java:29 固定 30min 不分指标）。建议：分批 + 按规则/指标可配超时 + 批量 UPDATE。
6. **[P2] 旧引擎死代码与文档漂移**：AlertEvaluator 全仓库无调用方（仅 ChainAlertEvaluator 标 @Primary 共存，ChainAlertEvaluator.java:20；grep 无 import），且其内部含租户错赋值 bug（alert_record.tenantId 取 ThreadLocal 兜底 1L 而非 event.tenantId()，AlertEvaluator.java:86,141-144——异步线程恒写 tenant 1）；AlertTimeoutRecoveryJob javadoc:17、alertRule.ts:10 注释仍引用它。建议：删除 AlertEvaluator + AlertDedupService.shouldSuppress/mergeOccurrence/findActive（或将其合并语义迁入责任链）。
7. **[P2] V52 迁移不随 Flyway 自动执行**：V52__alert_rule_template.sql 注释「运行时 flyway.target=47 不会自动执行 >47 的迁移」→ 新环境/未手动补丁环境缺 is_template/name 列，实体含这些字段的全部规则查询/插入将 SQL 报错（AlertRule.java:56-59）。属部署风险，建议修正 target 或纳入常规迁移。
8. **[P2] 静默列表跨租户泄漏**：Redis index 无租户命名空间，`GET /api/alert/silence/active`（AlertSilenceController.java:45-48，无角色注解）返回全平台静默 ruleId（AlertSilenceService.java:84-104），他租户规则 id 可枚举。建议：按租户过滤（查 alert_rule 归属）或 key 加租户前缀。
9. **[P2] 规则 site/device 归属不校验**：create/update 不验证 rule.deviceId 属于 rule.siteId（AlertRuleService.create:34-53/update:62-85），前端也仅手输设备 ID 数字（AlertRules.vue:124-132），配错后规则永不命中且无任何提示（仅前端改绑时有 confirm，AlertRules.vue:349-361）。建议：后端校验归属或前端改为站点联动设备选择器。
10. **[P2] 移动端告警只有首页 20 条**：getAlertList(page=1,size=20)（mobile/src/api/alert.ts:29-31），list.vue 无加载更多/下拉刷新（list.vue:52-60）→ 第 21 条起告警在手机上不可见。
11. **[P2] alert_record 查询索引不足**：分页查询条件 tenant_id eq + site_id IN + occur_time 倒序（AlertRecordService.java:40-56），现仅 idx_alert_site(site_id,status)；超管下钻/大租户场景排序走 filesort。建议补 (tenant_id, occur_time) 索引。

### P3（轻微）
1. [P3] 创建/引用查重无 DB 唯一约束兜底，并发可重复插入（AlertRuleService.assertNoDuplicate:175-199 应用层 check-then-insert）；update 改成与既有规则完全相同也不查重（update:62-85）。
2. [P3] 前端 AlertRules.vue 新建/编辑/删除/静默按钮未按 isAdmin 隐藏（AlertRules.vue:6,105-106,91-100 仅 RuleFlow 用 can-write:37），非 admin 操作必 403；路由 alert/rules 未设 roles（router/index.ts:152-156）。
3. [P3] AlertEventConsumer 消息缺字段（id/tenantId/level…）即 NPE 丢弃整条（AlertEventConsumer.java:41-48 外层 catch）；value 经 Long/Double 解析有精度/超范围风险（:70-79）。
4. [P3] Center.vue 设备名映射全量拉取 /api/devices（Center.vue:81-88），设备多时首屏开销大；listAlerts 未传 siteId 维度过滤。
5. [P3] 前后端注释漂移：AlertRule.siteId javadoc「可空，表示站点级规则」与实际语义（null=全部站点兜底，AlertRuleService.java:118）相反（AlertRule.java:34-35）；alertRule.ts:10 引用已废弃 AlertEvaluator；mobile AlertItem.status 注释漏 'ack'（mobile/src/api/alert.ts:13）；Center.vue 注释「轮询兜底仍在 usePageData」（Center.vue:135）页内并无轮询实现。
6. [P3] 告警无「关闭」终态、无批量确认/批量恢复（前端与后端均无，Center.vue:38-50 单条操作）——如产品需要批量值班操作需另立端点。
7. [P3] 时间处理全链 LocalDateTime.now()（AlertRecordService.java:72,86、NotifyNode.java:64）写 TIMESTAMPTZ 列，依赖 JVM/DB 时区一致；超时任务用 DB NOW()（AlertRecordMapper.java:28），跨时区部署会出现偏移。
8. [P3] reorder 逐条 UPDATE 循环（AlertRuleService.java:146-153），规则量大时 N 条 SQL（有事务包裹，可接受）；部分提交 ids 时未列入 ids 的规则保留旧 sort，可能与新顺序交叉（画板语义下无害）。

### 前后端契约不一致（专项）
- 无路径级断裂：前端调用的全部端点（/alert/records、/alert/rules、/alert/rules/sort、/alert/rules/templates*、/alert/silence*、/work-orders/from-alert/{id}）后端均存在且方法/参数匹配（逐条核对 §2）。
- 行为级不一致：① 前端假定「静默中规则不产生新告警」（alertSilence.ts:11 注释、AlertRules.vue:88-90 静默标签），后端生效链路未接静默（见 P1-2）；② 前端模板页面向 SUPER_ADMIN（router superOnly），后端模板读接口登录即可读、写仅 SUPER_ADMIN（一致）；③ mobile 传输「确认后该告警标记为已处理」（list.vue:89），后端 ack 仅置状态不阻断后续（去重依赖 active 存在，ack 后同规则会再次触发新告警——语义与移动端文案相悖，P2-2 关联）。

## 附：数据库表清单
- 本切片读写：`alert_rule`（V1:244-255 + V22 sort + V52 is_template/name）、`alert_record`（V1:257-271）。
- 只读关联：`device_instance`、`device_telemetry`；被引用：`work_orders.alert_record_id`（V26）。
- 外部存储：Redis（静默 TTL）、Kafka topic `energy.alert` / `energy.workorder`、SSE 通道 `alert.fired` / `workorder.changed`。
