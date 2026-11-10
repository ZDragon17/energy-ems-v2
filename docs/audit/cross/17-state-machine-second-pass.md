# 17 状态机第二遍走查报告（告警 / 设备 / 工单 / IoT / realtime）

> 审计人：StateMachineSecondPass（跨切片一致性第二阶段）
> 范围：`alert/engine+lf+eventbus`、`device/lifecycle+service`（OfflineScanService、TelemetryBuffer、DeviceInstanceService）、`workorder/**`、`iot/protocol+shadow(ota)`、`common/realtime`。
> 方法：先读切片 02/03/04/11 报告，再独立实读代码逐节点验证/补漏/更正；所有结论附 `path:line` 证据；未运行构建/测试。行号基于 2026-11-05 仓库快照。

---

## 1. 核查范围与方法

- 切片输入：`docs/audit/slices/02-site-device.md`、`03-iot-access.md`、`04-alert.md`、`11-workorder-oneline.md`。
- 独立实读后端：alert 全部 26 文件中 engine/lf/eventbus/service/controller/entity/mapper 关键 12 个；device 的 TelemetryBuffer/TelemetryService/DeviceInstanceService/OfflineScanService/DeviceLifecycleService(+Controller)/DeviceInstance 实体；workorder 全部 8 个核心文件；iot 的 MqttConfig/TelemetryInboundHandler/DeviceProtocolCache/TelemetryBusConfig|Consumer|Publisher/DeviceApiKeyService/EmqxAuthService/ModbusRtuCodec；common 的 RealtimePushService/TenantContext/GlobalExceptionHandler/ModuleAccessRules。
- 独立实读前端：`workorder/List.vue`、`alert/Center.vue`、`oneline/RuntimeView.vue`、`StatusTag.vue`、`api/alert.ts`、`router/index.ts`（权限相关段）；移动端 `pages/alert/list.vue`、`api/alert.ts`。
- 基础设施：`application.yml`/`application-prod.yml`（无 `spring.kafka.*`）、`docker-compose.yml`、Flyway V1/V4/V14/V22/V26/V28/V52 中告警/工单相关段。
- 交叉 grep：全仓 `@Scheduled` 清单、`AlertEvaluator/AlertSilenceService` 调用方、`ShedLock`（不存在）、`spring-kafka` 依赖、`evict(` 调用方。

## 2. 告警全链路状态机

### 2.1 全链路（现行生效路径）

```
设备 ──HTTP(Bearer Key)──► verifyForSn ─┐
    └─MQTT(EMQX连接期认证)──────────────┤
                                        ▼
                     TelemetryBuffer.offer ──(队列,满丢最旧)──► flush(500ms,批500)
                                        ▼ 事务内
        INSERT device_telemetry + UPDATE device_instance(心跳10s节流, status='online')
                                        ▼ 事务提交后,逐帧
        ChainAlertEvaluator ─► ThresholdNode(60s规则缓存,命中即停)
                              ─► DedupNode(selectCount active)
                              ─► NotifyNode(INSERT alert_record + Kafka energy.alert 同步3s)
                                        ▼
        AlertEventConsumer(每实例) ─► SSE alert.fired + Webhook
侧路：AlertTimeoutRecoveryJob(5min) ─► 超时 active/ack ─► recovered
人工：POST ack / recover ─► status 变更（无事件）；一键转工单（人工，无幂等）
```

### 2.2 逐节点核查

| # | 节点 | 证据 | 结论 |
|---|------|------|------|
| N1 | 接入 | HTTP：`TelemetryService.java:57-62`（Key 无效 401）；MQTT：`TelemetryInboundHandler.java:52-73`（无每帧鉴权，依赖 EMQX 连接期 authn + authz topic 串匹配 `EmqxAuthService.java:89-106`，**不验 Key**） | MQTT 已建连设备吊 Key 后仍可发布（报废/吊销的缝隙，见 §3） |
| N2 | 缓冲 | `TelemetryBuffer.java:101-120`（offer 丢最旧）、`:255-272`（正缓存 5min/负缓存 30s）、`:125-154`（flush 整批失败回灌队尾 `:138-153`） | 缓存无任何失效钩子：设备删除/报废/改 SN 后最长 5min 仍按旧身份入队（新 P1，见 §7-X1/X4） |
| N3 | 落库+心跳 | `persistBatch:162-194`：batch INSERT 无 `site_id` 列（触发器补，`V8:46-62`）；心跳 `UPDATE device_instance SET last_heartbeat=?, status='online' WHERE sn=?`（`:186-193`，**原生 JdbcTemplate，无 deleted/status 过滤**） | 已删行被刷回 online 且永不回 offline（OfflineScan 走 MP 包装自动加 `deleted=0`，`OfflineScanService.java:38-42`）→ 僵尸 online（新 P1） |
| N4 | 评估 | `persistBatch:196-212`：事务提交后逐帧 `evaluate`，tenantId/siteId 取自 5min 缓存快照（`:205-206`） | 设备改绑站点/租户后最长 5min 告警挂旧租户/站点（数据归属漂移，新 P2 子项） |
| N5 | 规则匹配 | `ThresholdNode.java:52-99`：60s 缓存 `:82-87` 查询仅 `enabled=1+metric`，**无 `is_template=0`** → 平台模板（tenant 1、site/device 空）对租户 1 设备生效；`MATCH_ORDER`（`AlertRule.java:22-25`）与列表/画板一致（`AlertRuleService.list:109-132` 排除模板） | 切片04 P1-1 **成立**。`scopeMatches:95-99` 租户内存隔离正确（缓存跨租户共享但过滤在匹配时做） |
| N6 | 恢复分支 | `ThresholdNode.java:67-68` 未命中即 `return false` 中断整链；值回落恢复只存在于死代码 `AlertEvaluator.java:58-61`（全仓无调用方，grep 证实仅 javadoc 引用） | 切片04 P1-4 **成立**：指标回落后告警只能等 5min 级超时任务（且仅当设备整体停报）或人工 |
| N7 | 去重 | `DedupNode.java:33-47`：`selectCount(rule_id,[device_id],status='active')` check-then-insert，`NotifyNode:65` insert 无唯一索引兜底；`alert_record` 全迁移仅 `idx_alert_site(site_id,status)`（`V1:272`） | 切片04 P1-5 **成立**（热路径无索引）；新发现：check-then-insert 竞态（多实例双评估下必产重复 active，见 §7-X3） |
| N8 | 落库通知 | `NotifyNode.java:53-98`：INSERT `status='active'`、`occur_time=LocalDateTime.now()`（`:64`，**帧时间不进 occur_time，断网补传帧告警时间失真，P3**）；`:69-71` `publisher.publish(rec)` **返回值被忽略** → Kafka 失败不回退直连，SSE/webhook 静默丢 | 切片04 P2-4 **成立**；前端无轮询兜底（`Center.vue:135` 注释自认「轮询兜底仍在 usePageData」但页内无），失真叠加 |
| N9 | Kafka 扇出 | 发布：`AlertEventPublisher.java:45-65` 同步 `.get(3s)` 阻塞冲刷线程；消费：`AlertEventConsumer.java:36-37` 每实例独立组（按 `client-id`），默认 `energy-admin-bus`（`application.yml:92`）全实例相同 → 竞争消费，扇出断裂；`:36` 消费端**无 `@ConditionalOnProperty`**（pom `spring-kafka` 无条件引入 `pom.xml:62-64`）→ bus 关闭也连 localhost:9092 重试 | 切片03 I-34、切片11 P2-13/P2-14 **成立**；切片04 §3.2 描述准确 |
| N10 | ack/recover | `AlertRecordService.ack:69-75`/`recover:83-90`：**无前置状态校验、无操作人字段**（`AlertRecord.java` 无 ack_by）；recovered 记录可被 ack 改回 `status=ack` 且 `recover_time` 残留 → TimeoutJob `WHERE recover_time IS NULL`（`AlertRecordMapper.java:25`）永久跳过 → 僵尸 ack 态（新 P2）；前端按钮有 UI 守卫（`Center.vue:40-45` disabled）但仅前端约束 | 切片04 P2-2 **成立**+新增僵尸态细节；ack/recover/超时自动恢复**均不发任何 SSE/Kafka 事件**（新 P1 X2，多端失同步） |
| N11 | 超时恢复 | `AlertTimeoutRecoveryJob.java:36-58` + `selectTimeoutActive`（`AlertRecordMapper.java:22-31`）：30min 内**任意指标**无遥测即恢复（NOT EXISTS 不分指标）→ 低频指标（日读数）告警误恢复；无 LIMIT 全量加载；恢复不发事件 | 切片04 P2-5 **成立**；「值回落恢复缺失」的另一面：设备只报其他指标时，越限指标告警永挂 active（与 P1-4 同根） |
| N12 | 静默 | `AlertSilenceService.silence:43-63`：只查规则存在+`assertSiteVisible(rule.getSiteId())`，无规则租户校验；`TenantContext.assertSiteVisible(null)` 直接放行（`TenantContext.java:90-93`）→ 跨租户压制「全部站点」规则；`isSilenced:71-77` 仅死代码 `AlertEvaluator:65` 调用 | 切片04 P1-2、P1-3 **成立**；`listActive:84-104` Redis index 无租户命名空间，跨租户泄漏（P2-8 **成立**） |
| N13 | 转工单 | `WorkOrderService.createFromAlert:99-112`：租户 404 语义 ✓、站点守卫 ✓；**无幂等**（`V26:6-23` 无 alert_record_id 唯一索引、无已存在工单检查）；不校验告警状态（recovered 也可转单）；告警不回写状态（设计约定，`V26:4` 注释） | 切片11 P2-4 **成立**；新 P3：转 recovered 告警不提示 |

### 2.3 断点 / 重复 / 丢事件 / 顺序依赖汇总

- **断点**：① Kafka 失败 → SSE/webhook 静默丢（N8）；② 静默不生效（N12）；③ 值回落不恢复（N6）；④ bus 模式消费端连错地址（§5 P0，整链断）。
- **重复**：① 无 $share 多实例双消费（I-04）× DedupNode 竞态 → 重复 active 告警；② webhook 每实例发一次；③ Kafka get 超时+fallback 双推送（工单侧）。
- **丢事件**：① 队列满丢帧（QoS0 语义，有计数）；② ack/recover/自动恢复无事件；③ 消费组共享默认时副实例 SSE 全丢。
- **顺序依赖**：规则命中顺序依赖 `MATCH_ORDER`（确定 ✓）；告警评估在落库事务之后（失败不影响落库 ✓）；批内 FIFO 基本保序，但 `parseFrameTime` 回退冲刷时刻（`TelemetryBuffer.java:236-247`，切片02 P1-5 **成立**）+ `occur_time=now()` 叠加使补传帧时间双重失真。

## 3. 设备生命周期状态机

### 3.1 状态迁移核查

```
create → status='offline', last_heartbeat=now（恒 offline，create 不进 online）
telemetry(事务内) → status='online'（心跳节流 10s）
OfflineScan(5min) → online 且 last_heartbeat<now-15min → offline（UPDATE 复检防竞态 ✓ :37-42）
scrap → status='scrapped' + 吊全部 Key + 档案 + 事件 + 逻辑删（事务内 5 步，重复报废 409 ✓ DeviceLifecycleService.java:57-74）
delete → 仅逻辑删（不吊 Key、无事件、不清缓存）
fault → 人工态：OfflineScan eq(status,'online') 不触碰 ✓（javadoc 与实现一致）
```

### 3.2 逐项结论

1. **register 事件在 create 里绕过 addEvent 直插**（`DeviceInstanceService.java:117-128`，空 catch 旁路）；`activate/bind/unbind/offline` 四个事件类型全仓无写入方（grep 证实）→ 切片02 §3.2 **成立**。
2. **update 不校验目标站点、tenantId 不重算**（`DeviceInstanceService.java:139-152`，仅 getById 校验旧站点后 `copyProperties` 直接覆盖）→ 切片02 P1-2 **成立**（跨租户串数路径真实：`TelemetryTariffComputeServiceImpl.findMeterSns:123-133` 按 siteId 聚合）。
3. **同 SN 重建**：预查被逻辑删过滤（`:100-104`）→ INSERT 撞 `V1:126` 全行 UNIQUE → `GlobalExceptionHandler` 无 `DuplicateKeyException` 分支（`:31-139` 无该 handler）→ 500。切片02 P1-1 **成立**。报废是终态但同 SN 永远无法重接（返修复用不可能），无 409 可读语义。
4. **删除不吊 Key 的实际影响**：HTTP 路径被 `verifyForSn` 兜住（`DeviceApiKeyService.java:112-119`：`selectById` 逻辑删过滤 → null → 401）；MQTT 路径 5min 正缓存窗口内仍入队（新 P1）。切片03 I-16「删除后密钥仍可认证」需**细化更正**：verify() 本身（`:84-105`）确不查设备，但 HTTP 上报走 verifyForSn 会拒绝；可认证残留面是 EMQX authn 回调（key 存在即可连，连上后 publish 授权只匹配 topic 字符串不查设备存活）——结论仍成立但机理为「可建立连接」，帧级上报仍被 resolveDevice 404 挡（缓存窗口除外）。
5. **scrap 的缝隙（新 P1）**：吊 Key 只影响新连接（EMQX authn 连接期；authz 不验 Key）；已建连设备继续发布 → resolveDevice 正缓存 5min 内照常入队 → 心跳 UPDATE 把 `deleted=1,status='scrapped'` 行刷回 `online` → OfflineScan（MP 自动 deleted=0）永不再改 → **僵尸 online**；Redis `device:state:{sn}` 60s TTL 自愈但期间仍可读。
6. **命令下发**：`DeviceCommandService` 在线校验读 DB status，滞后最长 ~20min（5min 扫描+15min 阈值，无 LWT `MqttConfig.java:99-108`）→ 切片03 I-22 **成立**；`pending` 永不终态（无 ACK 解析、`device_command_log` 无 request_id 列）→ I-17 **成立**。
7. **Redis 状态 vs DB**：3 指标白名单（`TelemetryService.java:35`）、TTL 60s（`application.yml:56`，代码兜底默认 5s 不会被用到）、断路器降级 ✓（`:91-103`）；删除设备不清 key（60s 自愈，同 SN 重建后最长 60s 串旧值，P3）。
8. **iot/shadow、iot/ota**：实查仅存空 `mapper/` 目录（`ls` 证实）→ 切片03 §0/§3.9 **成立**（OTA/影子状态机不存在，无期望态/版本号语义可审）。
9. **DeviceProtocolCache**：`identityOf`（`DeviceProtocolCache.java:61-86`）容量超限只驱逐**已过期**项（`:75-77`）→ 负缓存洪峰可无界增长；无失效钩子（`evict` 仅测试调用）→ 切片03 I-11 **成立**。

## 4. 工单状态机

### 4.1 迁移与守卫

- `TRANSITIONS`（`WorkOrderService.java:40-45`）：open→{processing,closed}、processing→{resolved,closed}、resolved→{closed}、closed→{}。
- `transition:141-188`：action 白名单 → 迁移表校验（409）→ resolve 强制 note（`:158-160`）→ **条件 UPDATE**（`:162-176`，0 行即 409「已被他人变更」）→ 留痕 + 推送。全仓状态机并发防护最完整的一处 ✓。
- `assign:192-213`：closed/resolved 拒绝；条件更新仅 set 指派列 ✓；**不校验处理人存在/同租户/站点可见** → 切片11 P2-16 **成立**。
- `create/doCreate:115-135`：`@RequestBody WorkOrder` 无 `@Valid`（`WorkOrderController.java:44`）；siteId null → `assertSiteVisible(null)` 放行 → INSERT 撞 NOT NULL → 500（`V26:9`）→ 切片11 P2-2 **成立**；优先级白名单 ✓（`:244-250`）。
- `createFromAlert:99-112`：无幂等（见 N13）；**超时/验收/退回缺失**：`deadline` 全仓无消费方、workorder 无任何 `@Scheduled`（grep 全部 @Scheduled 证实）、无 resolved→processing 回退、close 无原因 → 切片11 P2-11/P2-12 **成立**。

### 4.2 事件投递语义

- `pushAfterCommit:216-224`：**总线分支未走 afterCommit** —— `pub.publish(order, action)` 在 `@Transactional` 方法体内同步执行；`WorkOrderEventPublisher.publish:45-59` `send().get(3s)`；catch 内 `fallbackDirect:63-66` 走 `afterCommit` 直连。
  → 切片11 P1-3 **成立**，且补充两个精确机理：① 提交失败 → 消费者已推 SSE = 幽灵事件（类注释 `WorkOrderService.java:32` 声称 afterCommit 语义，仅直连分支满足）；② `send` 已入 broker 但 `.get(3s)` 超时 → Kafka 消息 + fallback 直连**双重推送**。
- 消费端：无条件启动 + groupId 共享默认 → 切片11 P2-13/P2-14 **成立**（机制同 §2.2 N9）。
- 直连分支 `realtimePushService.afterCommit:138-149` ✓（有事务注册到提交后，无事务立即推）。

### 4.3 前后端按钮与守卫一致性

| 前端（`List.vue`） | 后端 | 一致性 |
|---|---|---|
| 开始处理 仅 open（`:43`） | open→processing ✓ | ✅ |
| 处理完毕 仅 processing，note 必填校验（`:208-215`） | processing→resolved + note 必填 ✓ | ✅ |
| 关闭 status!=='closed'（`:55`） | open/processing/resolved→closed ✓ | ✅ |
| 无派单 UI（`assignWorkOrder` 全仓无调用） | assign 端点存在 | ⚠️ 能力断链（切片11 P2-10 成立） |
| 按钮不区分角色 | 6 端点无 `@SaCheckRole`（`WorkOrderController.java:29-68` 全查无注解；`ModuleAccessRules.java:128` 仅模块门） | ❌ 切片11 P1-1 **成立**（租户内任意登录用户可流转/改派/关闭他人工单） |
| `StatusTag` 无 open/processing/resolved/closed、无 high/normal/low（`StatusTag.vue:16-46`） | — | ❌ 切片11 P2-9 **成立** |

## 5. IoT / realtime 横切

1. **P0 I-01 成立（_bus 模式遥测整链静默无落库_）**：全仓 yml 无 `spring.kafka.*`（grep 证实）；`TelemetryBusConfig.java:44-63` 只建 ProducerFactory/KafkaTemplate（bootstrap=`kafka:9092` via compose `docker-compose.yml:95`）；三个 `@KafkaListener` 消费容器由 Spring Boot 自动装配 `ConsumerFactory`（默认 `localhost:9092`）→ 生产者写 kafka:9092 成功、消费者连容器自身 localhost 永不就绪 → `energy.telemetry.raw` 无人消费，遥测不落库、不告警、不 tick、计费无输入，且仅重试日志无报错。告警/工单事件同受影响。
2. **I-03 成立**：`TelemetryInboundHandler.reportFrames:79-90` 总线任一帧失败返回 false → **全部**帧逐帧直连 report，已成功发布的帧被二次消费落库（重复行 → importKwh 差分计费虚高、告警重复评估）。
3. **I-04 成立**：订阅 topic 固定 `energy/+/telemetry`（`MqttConfig.java:160`，默认 `application.yml:104-107` 段）无 `$share/`；双实例双倍落库+双倍告警评估（TelemetryBuffer 每实例独立队列/缓存，互相不可见 → DedupNode 跨实例失效）。
4. **I-06 成立**：`ModbusRtuCodec.encode:146-154` 40001 直接写 PDU（应为 40001→0x0000），下行全部打错寄存器且无 ACK 不可发现。
5. **I-05 成立**：`deploy/nginx.conf` 无 `proxy_buffering off`/`proxy_read_timeout`（grep 无命中）→ SSE 缓冲 + 90s 看门狗重连风暴。
6. **I-22 成立**：无遗嘱（LWT）、离线判定 5min×(3 倍周期)=15min + 扫描粒度 → 状态滞后最长 ~20min。
7. **SSE**：订阅快照/租户站点过滤/虚拟线程发送/30s 心跳（`RealtimePushService.java:80-96,155-208,211-216`）整体健壮；`MAX_CLIENTS` check-then-add 竞态（`:81-90`，I-12 成立）；`telemetry.tick` 全租户 1Hz 广播驱动各页全量重查（I-13 成立）；前端 401 永久停连（切片03 I-29，`api/realtime.ts`）。
8. **多实例定时任务**：全仓无 ShedLock/选主（grep 证实），调度池 4 线程共享（`application.yml:11-15`）。双实例下 OfflineScan/TimeoutJob 双跑——UPDATE 幂等无实害，但 TelemetryBuffer.flush 每实例独立、告警链双评估（I-04 后果）；记录为 P3（根因在 I-01/I-04）。

## 6. 切片 02/03/04/11 P0/P1 复核裁定

| 切片 | 条目 | 裁定 | 关键证据（本次实读） |
|---|---|---|---|
| 04 | P1-1 平台模板参与真实匹配 | ✅ 成立 | `ThresholdNode.java:82-84` 无 is_template 过滤；模板 tenant=1、site/device 空（`AlertRuleService.java:222-227`）；scopeMatches 租户相等即过（`:95-99`） |
| 04 | P1-2 静默在现行链路失效 | ✅ 成立 | `isSilenced` 唯一调用方=死代码 `AlertEvaluator.java:65`（grep 全仓证实） |
| 04 | P1-3 静默接口跨租户越权 | ✅ 成立 | `AlertSilenceService.java:54-58` 无规则租户校验；`TenantContext.java:90-93` null 放行 |
| 04 | P1-4 值回落自动恢复缺失 | ✅ 成立 | `ThresholdNode.java:67-68` 未命中断链；恢复仅在 `AlertEvaluator.java:58-61` |
| 04 | P1-5 DedupNode 热路径无索引 | ✅ 成立 | 迁移仅 `V1:272 idx_alert_site`；`DedupNode.java:37-40` |
| 02 | P1-1 同 SN 重建 500 | ✅ 成立 | `V1:126` UNIQUE 全行；`V34:7-15` 未覆盖 device_instance；预查 `DeviceInstanceService.java:100-104`；异常处理无 DuplicateKey 分支 `GlobalExceptionHandler.java:31-160` |
| 02 | P1-2 update 不校验目标站点 | ✅ 成立 | `DeviceInstanceService.java:139-152` |
| 02 | P1-3 删 meter 产品静默退出计费 | ✅ 成立 | `ProductTemplateService.java:96-98` 仅 deleteById；join 产品表口径 `TelemetryTariffComputeServiceImpl.findMeterSns` |
| 02 | P1-4 物模型双写源不回写 | ✅ 成立 | `ThingModelService.java:120` 仅 versionMapper.insert；产品表单可直写 thingModelJson |
| 02 | P1-5 时间戳静默回退 | ✅ 成立 | `TelemetryBuffer.parseFrameTime:236-247` 仅两种格式，`Z`/毫秒/时区全回退 |
| 03 | I-01（P0）消费端未绑定 bootstrap | ✅ 成立 | §5 第 1 条，四重证据 |
| 03 | I-02 EMQX 部署未接入鉴权 | ✅ 成立（部署类） | `docker-compose.yml:34-42` emqx 无挂载 hocon、无 MQTT_USERNAME |
| 03 | I-03 部分失败整批回退重复落库 | ✅ 成立 | `TelemetryInboundHandler.java:79-90` |
| 03 | I-04 无 $share 双实例重复消费 | ✅ 成立 | `MqttConfig.java:160`；`application.yml` telemetry topic 默认值 |
| 03 | I-05 Nginx 缓冲 SSE | ✅ 成立 | `deploy/nginx.conf` grep 无 proxy_buffering |
| 03 | I-06 Modbus 40001 偏移 | ✅ 成立 | `ModbusRtuCodec.java:146-154` |
| 11 | P1-1 写端点无角色注解 | ✅ 成立 | WorkOrder 6 端点（`:29-68`）+ OneLineDiagram 5 写端点 grep 无 @SaCheckRole；`ModuleAccessRules.java:118,128` 仅模块门 |
| 11 | P1-2 一次图跨站点取值+N+1 | ✅ 成立（含更正①） | `RuntimeView.vue:123-125` 仍不传 siteId；`:130-138` 仍逐设备串行 /state（每 tick + 60s 轮询） |
| 11 | P1-3 事务内发 Kafka+pre-commit | ✅ 成立（含补充②） | `WorkOrderService.java:216-224`；`WorkOrderEventPublisher.java:45-59,63-66` |

**裁定汇总：复核 P0×1 + P1×17，全部成立（0 条不成立、0 条需降级）；2 条带补充更正（见 §8）。**

## 7. 问题清单（新发现）

### P1
- **X1 报废/删除设备产生僵尸遥测窗口与永久 online 僵尸态**：`TelemetryBuffer` 设备正缓存 5min 无失效钩子（`:255-272`）+ 心跳 UPDATE 原生 SQL 无 `deleted`/`status` 过滤（`:186-193`）+ OfflineScan 走 MP 自动排除已删行（`OfflineScanService.java:38-42`）→ 报废（Key 已吊但 MQTT 已建连不受影响，authz 不验 Key `EmqxAuthService.java:89-106`）或删除后最长 5min 内：遥测继续落库、告警继续触发（引用已删 deviceId）、scrapped 行被刷回 `status='online'` 且永不再回 offline。建议：offer/identityOf 命中正缓存前校验行存活（或删除/报废时失效双缓存）；心跳 UPDATE 加 `AND deleted=0 AND status<>'scrapped'`。
- **X2 告警状态变更零事件传播**：ack/recover（`AlertRecordService.java:69-90`）与超时自动恢复（`AlertTimeoutRecoveryJob.java:50-55`）均不发 SSE/Kafka/webhook；Web 端无轮询（`Center.vue:135` 注释与实现不符）、移动端无实时通道 → 多端（Web 双开、Web↔移动）告警状态互不可见，值班协作语义断裂。建议：复用 `workorder.changed` 模式增 `alert.changed` 事件（发布端 afterCommit），前端订阅刷新。

### P2
- **X3 DedupNode check-then-insert 竞态无 DB 兜底**：`alert_record` 无 `(rule_id,device_id)` 部分唯一索引；同批多帧/多实例双评估（I-04）下并发通过 `selectCount` → 重复 active 告警（触发重复 webhook/弹窗）。建议：`CREATE UNIQUE INDEX ... ON alert_record(rule_id,device_id) WHERE status='active'` + insert 捕获 DuplicateKey 忽略。
- **X4 设备双缓存（TelemetryBuffer.deviceCache / DeviceProtocolCache）无失效钩子**：改绑站点/租户后 5min 内告警按旧租户/站点落库（N4）；改 SN 后旧 SN 缓存指向原设备 id，旧 topic 帧写入孤儿 `device_sn`、同 SN 立即重建新设备时缓存串写（新设备帧按旧设备 id 评估告警）。建议：DeviceInstanceService.update/delete 后调用两缓存的失效接口（新增）。
- **X5 recovered→ack 僵尸态**：ack 无状态守卫（`AlertRecordService.java:69-75`）把 recovered 改回 `status=ack` 而 `recover_time` 残留 → TimeoutJob（`WHERE recover_time IS NULL`）永久跳过、去重盾失效、界面显示「已确认」但永不恢复。建议：ack 仅允许 active；或 ack 时清 recover_time。
- **X6 告警 occur_time 丢失帧时间**：`NotifyNode.java:64` 用评估时刻而非遥测帧时间，叠加 N2 的 ts 回退 → 断网补传帧的告警时间双重失真（大屏/报表按 occur_time 统计偏移）。建议：TelemetryEvent 携带帧时间并在链上传递。

### P3
- **X7 转工单不校验告警状态**：recovered 告警可转单（`WorkOrderService.java:100-105` 无 status 判断），仅语义瑕疵；建议前端对 recovered 隐藏入口或后端提示确认。
- **X8 定时任务无分布式锁**：双实例 TimeoutJob/OfflineScan 双跑（幂等无实害但日志/指标翻倍）；根因治理随 I-01/I-04，建议引入 ShedLock 或单实例约束声明。
- **X9 同 SN 重建后 Redis 旧状态残留**：`device:state:{sn}` 60s 内返回旧设备读数（`DeviceInstanceService.java:170-173` 按 sn 取）；建议删除/报废时 DEL 该 key。

## 8. 与切片报告冲突裁定

1. **切片11 P1-2 描述需更正（结论维持成立）**：`RuntimeView.vue:113-118` 现有注释自称「复审 P1-2 修正：按设备去重」，实际修复的是「逐绑定×逐设备」乘性放大；切片所指两个核心问题——不传 siteId（`:123-125`）与逐设备串行 N+1（`:130-138`，每 tick+60s）——**仍在**，P1 维持。切片对代码行为的描述与现状一致，无冲突；仅提醒后续复核者勿被该注释误导。
2. **切片03 I-16 机理细化**：「设备删除后密钥仍可认证」成立，但 HTTP 上报链实际被 `verifyForSn`（`DeviceApiKeyService.java:112-119`）的设备存在性检查挡住（401）；残留风险面是 EMQX authn 可建连 + 已建连不断开，帧级上报被 resolveDevice 404（缓存窗口除外）。切片结论成立，攻击面描述收窄。
3. 其余复核条目与切片报告无实质冲突；切片04 对「NotifyNode 忽略 publish 返回值」（`:69-71`）、切片02 对「生命周期事件仅 register/scrap」（create 绕过 addEvent 直插 `:117-128`）的读码均与本次独立复核一致。

## 9. 未核查项说明

- `WebhookNotifier` 超时/重试参数、`MqttJsonCodec`/`Iec104Codec` 逐帧解析细节、`TelemetrySimulator` 曲线逻辑：依赖切片03/04 证据，未逐行复测（与状态机结论无交叠）。
- `deploy/emqx/emqx-auth.hocon` 内容、`api/realtime.ts` 帧解析：切片03 已核对，未重复。
- 前端 `RuleFlow.vue`/`AlertRules.vue` 拖拽交互、`admin/Products.vue` 物模型 UI：属切片04/02 范围，未复测。
- 计费差分对重复落库的数值影响（I-03 后果量化）：未复算，仅确认结构路径。
- Kafka 重平衡重放导致 SSE/webhook 重复的实际频率：静态推断（at-least-once + 无幂等消费），未运行验证。
