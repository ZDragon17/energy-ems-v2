# 18 并发 / 事务 / 幂等 第三遍（横切复检）

> 状态：已完成。本报告不重复切片逐端点描述，只做跨切片一致性核查与高风险复检。
> 所有结论以本轮实读代码为准，证据均为 `path:line`；未运行构建/测试/服务（按合同只读）。

---

## 1. 核查范围与方法

**范围（后端全量，`backend/src/main/java`，338 个 java 文件）**

- 事务：61 处 `@Transactional` 注解、2 处 `TransactionTemplate`（`billing/engine/BillingJobService.java:49`、`device/service/TelemetryBuffer.java:51`）、1 处 `TransactionSynchronization`（`common/realtime/RealtimePushService.java:139-149`）。
- 调度：11 个 `@Scheduled` 方法（第 4 节逐条列表），`@EnableScheduling` 仅 `device/config/DeviceSchedulingConfig.java:10`，线程池 `spring.task.scheduling.pool.size=4`（`application.yml:12-15`）。
- 消息：3 个 `@KafkaListener`（`iot/bus/TelemetryBusConsumer.java:46`、`alert/eventbus/AlertEventConsumer.java:36`、`workorder/eventbus/WorkOrderEventConsumer.java:30`）；MQTT 入站 `iot/config/MqttConfig.java:160-168`。
- 缓存：Redis 仅 3 类 key（设备实时状态 `device:state:{sn}`、告警静默 `alert:silence:*`、登录失败 `login:fail:*`）；进程内缓存 5 处（`ThresholdNode`、`TenantModuleProviderImpl`、`DeviceProtocolCache`、`RegisterMapCache`、`InsightService`）；无 Spring Cache 抽象、无 Caffeine。
- 唯一约束：`db/migration/V1/V6/V7/V9/V10/V13/V14/V19/V34`（第 3 节逐表对照）。
- 连接池：全仓无 Hikari 配置（`grep -rn "hikari\|maximum-pool-size"` 无命中）→ 默认 `maximumPoolSize=10`。

**方法**

1. 先读切片 01-11 中涉及事务/并发/幂等的条目，形成待验清单；
2. 对每条独立重读实现代码（不采信切片结论），按「事务边界 → 幂等键/唯一约束 → 竞态窗口 → 失败语义」四步核对；
3. 对全仓 `@Transactional` 方法做「事务内是否有网络 IO / 长循环 / 批量写」扫描（逐个人工判读，非正则判定）；
4. 对 `@Scheduled` 逐条列出「单实例重入 / 多实例重复 / 占池时长」三项风险；
5. 对 Kafka/MQTT 逐段核对生产确认、消费位移、失败回退、开关对称性，并核对部署文件（`docker-compose.yml`、`application*.yml`）与代码是否自洽；
6. 复核切片 P0/P1/P2 共 28 条，标注「成立 / 条件成立 / 降级 / 不成立」并给出依据。

**复现方式**：所有行号可用 `read <path>:N-M` 复现；统计类结论附命令（如 `grep -ro "@Scheduled" backend/src/main/java | wc -l` → 13 处文本命中，其中 11 处为真实注解，2 处出现在注释中）。

---

## 2. 事务边界审计

### 2.1 事务内做网络 IO / 阻塞等待（严重）

**[P1] T-1 工单写事务内同步 Kafka 发布（阻塞最长 3s），且先于事务提交发布**

- `WorkOrderService` 的 `create/transition/assign` 均为 `@Transactional`（`:91,98,141,191`），在方法体内调用 `pushAfterCommit`（`:133,186,211`）；`pushAfterCommit`（`:216-224`）在总线 Bean 存在时**不走** `realtimePushService.afterCommit`，而是直接 `publisher.publish(order, action)`。
- `WorkOrderEventPublisher.publish`（`:45-61`）内 `kafkaTemplate.send(...).get(3, TimeUnit.SECONDS)`（`:55`）——数据库事务全程持有连接与行锁，等待 broker 确认。
- 语义后果：broker 慢 → 事务时长 = 3s；事务回滚 → 消费者已收到事件（幽灵事件，且不再有提交后补偿）；消费者先于提交读工单，可能读不到（跨实例 SSE 推送后前端立即拉详情 404）。
- 归属：切片 11 的 P1-3 已指出，本轮**独立确认成立**（证据一致）。修复：`pushAfterCommit` 统一改为「事务同步 afterCommit 里再 publish」或「本地事件表 + 事务提交后异步投递」。

**[P1] T-2 告警责任链在遥测冲刷线程内同步 Kafka 发布，且发布失败被静默丢弃**

- 评估入口在 `TelemetryBuffer.persistBatch` 之后、同一调度线程内逐帧执行（`TelemetryBuffer.java:199-212`，`chainAlertEvaluator.evaluate` 在 `:205`）。
- `NotifyNode.run` 先 `alertRecordMapper.insert(rec)`（`NotifyNode.java:65`，无事务，自动提交），再 `publisher.publish(rec)`（`:71`）；`publish` 内 `send(...).get(3,SECONDS)`（`AlertEventPublisher.java:59`），**返回值未检查**（`:71` 直接丢弃 boolean）。
- 后果：① 总线开启时，每条告警最多阻塞冲刷线程 3s；一批 500 帧中若有 10 条告警，本批冲刷 >30s，`fixedDelay=500ms` 的队列在 20000 上限下会被迅速填满并丢弃帧（`TelemetryBuffer.java:106-118`），**丢的是计费输入**；② 发布失败（false）时既不 SSE 也不 webhook，事件静默丢失（与 `AlertEventPublisher` 类注释「调用方 fallback 直连」相反）。
- 归属：切片 04 P2-4 与切片 03 I-19 已分别指出「阻塞」与「返回值未用」，本轮把两者合并升级为 **P1**（因为丢帧会污染计费输入，不只是告警延迟）。

### 2.2 事务内长循环 / 大计算 / 大导出

**[P1] T-3 月账单生成把「最多 31 天的日账单重算（含写）」包在一个事务里**

- `BillMonthlyService.generate` `@Transactional`（`:43`），事务内：查日账单 → `backfillMissingDailies`（`:67`，缺日循环 `billDailyService.generate` 最多 31 次，`:119-141`）→ 完整性校验 → `deleteById` 旧月账单（`:95`）→ `insert`（`:107`）。
- 每个 `billDailyService.generate` 内部还有：`resolveSnapshot`（可能建快照）、`selectOne` active、`update` superseded、遥测逐时聚合（`device_telemetry` 大表，`TelemetryTariffComputeServiceImpl.compute`）、2 条 `bill_item` 插入（`BillDailyService.java:64-110`）。
- 后果：单站点单月最坏 31×(多次聚合 SQL + 3 次写) 全在同一事务；锁窗口从「单日」放大到「整月」，`bill_daily` 的 superseded 更新会持有旧行锁直到提交，期间其它会话对该站点的账单读写都要排队。更实际的影响是**连接占用**：默认 Hikari 10 连接（§2.5），月账单日与其它长任务叠加时足以让连接池紧张。
- 建议：拆成「逐日独立事务补跑 → 汇总事务只做 delete+insert」，或至少把 `backfillMissingDailies` 移出汇总事务（按日幂等由 `billing_job` 承担）。

**[P2] T-4 日账单事务内包含整日遥测聚合，并把「旧单置 superseded」放在计算之前**

- `BillDailyService.generate` `@Transactional`（`:45,58`）：`selectOne` active（`:64-68`）→ `update` superseded（`:72`）→ `tariffComputeService.compute`（`:77`，当日小时聚合 + 需量 MAX）→ `insert`（`:107`）。
- 问题：`update` 是「无条件按 id 置 superseded」（只 `eq(id)`，无 `eq(status,'active')`），若并发的另一轮重算已经把该行改成 superseded 并插入了新单，本次 update 仍会成功（把已 superseded 的行再写一遍，无害）；但**本次随后 insert 会撞 `uk_bill_daily_active`**（`V19__bill_daily_traceability.sql:20`）→ 整笔回滚 → `billing_job` 记 failed。即：并发重算的失败者是「500/任务失败」而非「静默覆盖」。见 §3 I-2。

**[P2] T-5 `bill_version` 不同的两轮重算没有互斥**

- 幂等键是 `jobId = type:site:period:version`（`BillingJobService.java:83`），**不同 version 天然是不同 job**，可并发执行（例如定时 v1 与管理员手输 v2 同时点、或两个实例各触发一次）。
- `billing_job` 只保证「同 version 至多一个执行者」，不保证「同 site+period 串行」。后果即 T-4 的唯一索引冲突 + `executeIdempotent` 终态 CAS 抛「任务已被其他执行者接管」。资金不会双记（唯一索引兜底），但**操作语义是 500/失败**，且旧 version 可能在新 version 之后完成然后把新单 superseded（`update` 无版本比较）→ 最终 active 行是「最后提交者」，不一定是最高 version。
- 建议：`bill_daily` 的 superseded 更新加 `eq(bill_version < :newVersion)`，或对 `(site,date)` 加 advisory lock / 串行化。

**[P3] T-6 报表预览/导出不在事务内（已正确）**

- `ReportService.generate` 无 `@Transactional`（`report/ReportService.java:100-160`），`ReportController.export` 在 HTTP 线程流式写 EasyExcel（`report/ReportController.java:83-125`），无事务包裹、无长事务。切片 10 若提示「导出长事务」则为误报（见 §9）。

### 2.3 afterCommit / 事务同步语义

- **正确**：`RealtimePushService.afterCommit`（`:138-150`）在无事务时立即发布、有事务时注册 `afterCommit`，回滚不发幽灵事件；工单的**回退直连**分支（`WorkOrderEventPublisher.fallbackDirect:63-66`）走的是它。
- **不一致**：工单总线**主路径**绕过了 afterCommit（T-1）。
- **正确**：`RealtimePushService.sendToClient` 全部投递到虚拟线程执行器并 `orTimeout(5s)`（`:186-205`），业务线程不再同步 `SseEmitter.send`，慢客户端不会拖住事务线程。
- 无其它 `TransactionSynchronization` 用法。

### 2.4 异常被吞导致部分提交

- **[P2] A-1 `BillingJobService` 的三段式提交存在「业务已提交、任务态失败」窗口**：计费执行在事务外（`:96-108`），成功后用独立短事务写终态（`:110-125`）；若终态 CAS 更新 0 行（被 15 分钟 stale 接管）则抛异常，但**账单已落库**。调用方（`BillScheduleService.runForAllSites:120-126`）按失败计数，次日重跑会再生成一版并 supersede。语义上是「重复但幂等」，代价是月账单重算与审计噪声。
- **[P2] A-2 告警落库与下游分裂**：`NotifyNode` 先 `insert`（自动提交）再发布事件；发布失败无补偿（T-2），告警记录在、通知无。
- **已正确**：`DeviceInstanceService.create` 的生命周期留痕用 try/catch 吞异常（`:116-131`），是显式「审计旁路不阻断注册」的设计，不构成部分提交风险（主记录已提交，审计丢失可接受）。
- **已正确**：`DeviceLifecycleService.scrap` 的 5 步（改状态 → 吊销密钥 → 档案 → 事件 → 逻辑删）在同一事务内（`:56-74`），无中途吞异常。
- **已正确**：`TenantService.createTenant` 的 5 段（租户 → 角色 → 管理员 → 模块 → 白标）在同一事务，子服务 `userService.saveUser` 经代理加入同一事务（`:91-165`）。

### 2.5 自调用 / REQUIRES_NEW / 嵌套事务

- **无 `REQUIRES_NEW`、无 `NESTED`、无 `PROPAGATION` 变体**（全仓 grep 仅默认 `REQUIRED`）——不存在「嵌套事务误用」。
- **自调用（注解失效）**：
  - `BillingJobService` 已在注释中记录并改为 `TransactionTemplate`（`:28-30`），**正确**。
  - `StrategyService.dispatch` `@Transactional`（`:110`）内部调用同类 `create/toCanary/activate`（`:113-115`），三者注解被绕过，但外层事务已覆盖，**当前无实际危害**；风险在于后续若有人单独调用 `activate` 之外的入口或改成异步，会丢事务。
  - `BillDailyService.generate(siteId,date)`（`:45`）自调用 `generate(siteId,date,trace)`（`:58`），外层由代理进入，内层同事务，**无危害**。
  - `DeviceLifecycleService.scrap` 自调用 `addAssetRecord/addEvent`（`:65-67`），内层 `@Transactional` 失效但外层覆盖，**无危害**（若未来改成 public 端点直调，则会变成两段独立事务）。
- **结论**：无「自调用导致事务丢失」的现实缺陷；`StrategyService`/`DeviceLifecycleService` 属潜在陷阱，建议内层方法移除注解或改私有，避免误导。

### 2.6 连接池与异步线程

- **[P2] P-1 Hikari 未显式配置**（`application*.yml` 无 `spring.datasource.hikari.*`）→ 默认 `maximumPoolSize=10`；同时消费方：Tomcat（默认 200）× 同步查询、MQTT 入站线程池 `core=4~8`（`MqttConfig.java:131-140`，HTTP 上报路径每帧 3 次 DB 操作，见切片 03 I-15）、4 个调度线程、SSE 虚拟线程（每条推送一次 `send`，无 DB）。月账单长事务（T-3）在 01:00 与 01:30（策略评估）叠加时最易触顶。
- **[P3] P-2 `OpLogAspect` 使用 1 线程 + 队列 1000 + `DiscardOldestPolicy` 的独立执行器**（`system/aop/OpLogAspect.java:50-59`），与业务事务无交集（`save` 在提交后独立执行），不会造成锁竞争；但队列满时静默丢最旧日志，且线程永不 shutdown（daemon，无害）。
- **无 `@Async`/`@EnableAsync`**；异步点只有 SSE 虚拟线程（有 5s 超时）、MQTT ExecutorChannel（有界队列 20000）、op-log 执行器、Kafka 消费线程。全部有界或带超时，**无无界队列**。

---

## 3. 幂等与竞态

### 3.1 逐业务操作：幂等键 / 保护手段 / 结论

| # | 操作 | 幂等键 / 写模式 | 唯一约束 | 并发保护 | 结论 |
|---|---|---|---|---|---|
| I-1 | 日账单生成 | `billing_job(job_id)` + `@Transactional` 先查后改 | `uk_bill_daily_active(site,bill_date) WHERE active`（V19:20）、`billing_job.job_id`（V7:9） | 短事务认领 + 乐观锁 CAS + 15min stale 接管 | **成立**（同 version 单执行）；跨 version 无互斥见 T-5 |
| I-2 | 日账单重算（换 version） | 同上，新 job 键 | 同上 | 无跨 version 互斥 | **P2**：并发重算 → 唯一索引冲突 500/任务 failed；superseded 更新无版本条件，可能把高版本单降级覆盖 |
| I-3 | 月账单生成 | `billing_job` 月键 | `UNIQUE(site_id,bill_month)`（V1:221） | 同 version 单执行 | **P2**：先物理删后插（`BillMonthlyService.java:95-107`），并发不同 version 时一方 500；无历史/冲正链（切片 05 P2-8 成立） |
| I-4 | 日收益 | `billing_job` 日收益键 | `UNIQUE(site_id,revenue_date)`（V1:285） | 定时任务走 `runDailyRevenue`；**HTTP `/api/revenue/daily/calculate` 直调 `calculateDaily` 绕过幂等引擎**（`RevenueController.java:41-45`） | **P2**：直调与 00:40 定时并发 → 先删后插（`RevenueService.java:70-82`）撞唯一索引 → 500；串行重复提交则物理换 id，无审计链 |
| I-5 | VPP 结算 | 先 `selectCount` 后 `insert` | `uk_vpp_settlement_signing_period`（V13:30） | 捕获 `DuplicateKeyException` → 409（`VppSettlementService.java:70-73,132-136`） | **正确**（本轮认可的范式） |
| I-6 | EVCS 改价 | 先失效旧行再插入 | `idx_evcs_pricing_site_active` 部分唯一（V14:59） | 捕获冲突 → 409（`EvcsPricingService.java:55,81-86`） | **正确** |
| I-7 | 工单状态流转 | 条件更新 `WHERE id AND status=from` | 无 | 行数 0 → 409（`WorkOrderService.java:161-171`） | **正确** |
| I-8 | 告警转工单 | 无 | 无（`work_order.alert_record_id` 无唯一） | 无 | **P2**：重复点击生成多张工单（切片 11 P2-4 成立） |
| I-9 | 告警去重 | `selectCount(rule+device+active)` | **无** | 仅应用层 check-then-insert（`alert/lf/DedupNode.java:33-47`） | **P2**：并发评估/双实例可插入多条 active；`NotifyNode.insert` 无事务（`:65`） |
| I-10 | 设备注册 | `selectCount(sn)` 后 insert | `device_instance.sn UNIQUE`（V1:126） | 无捕获 → `DuplicateKeyException` → 全局 500 | **P2**：并发注册/改 SN 返回 500 而非 409（切片 02 同族） |
| I-11 | 物模型发布 | `prev.versionNo+1` | `UNIQUE(product_id,version_no)`（V10:19） | 无 | **P2**（切片 02 P2-13 成立）：并发发布 500 |
| I-12 | 寄存器映射保存 | 全量删后插（`ThingModelService.java:147-180`） | `UNIQUE(product_id,metric)`（V10:33） | 仅校验地址重复，未校验 metric 重复 | **P2**（切片 02 P2-14 成立）；**新增证据**：`RegisterMapCache.evict`（`:80-85`）全仓无调用方 → 即使保存成功，Modbus 解码最长仍用旧映射 5 分钟 |
| I-13 | 用户-站点绑定 | 全量删后插（`UserSiteServiceImpl.java:42-57`） | `UNIQUE(user_id,site_id)`（V1:102） | 未去重请求内重复 id | **P2**（切片 02 P2-19 成立）：重复 id 或并发绑定 → 500 |
| I-14 | 白标配置 | 先查后插 | **无**（V1:73-80） | 无 | **P2**（切片 01 P2-4 成立）：并发可插两行 → `selectOne` 抛 TooManyResults → 登录页白标 500 |
| I-15 | 账期路径 | 先查后插 + 读后写全字段 | `UNIQUE(site_id,period_type,period_start)`（V7:52） | `transition` 读状态 → `updateById` 全字段（`BillingPeriodService.java:74-85`） | **P2**：并发流转丢失更新；`create` 并发 500。当前状态机无入口（切片 05 P1-5），风险为「一旦接线即触发」 |
| I-16 | 费率快照 | 先查方案快照后建 | `UNIQUE(site_id,version_no)`（V7:37） | `nextVersion=max+1`（`TariffSnapshotService.java:120-132`） | **P2**：并发建快照 → 500 |
| I-17 | 策略版本 | `max(versionNo)+1` | `UNIQUE(site_id,version_no)`（V9:19） | 无 | **P2**：并发 `dispatch/create` → 500 |
| I-18 | 策略全量发布 | 列表遍历退旧 active 再置新 active | 无「同 site 唯一 active」约束 | 读-改-写 | **P2**：并发 `activate` 可留下 2 条 active → 执行引擎两条都跑（当前 dry-run，若 `execute-enabled=true` 则重复下发） |
| I-19 | OTA / 固件升级 | — | — | — | **未实现**（全仓无 ota/firmware 实体、端点或表），无需幂等设计；若后续接入，建议 `(device_id, firmware_version)` 唯一 + 任务表状态机 |

### 3.2 唯一索引 vs 先查后插（跨模块一致性）

- **好**：`vpp_settlement`、`evcs_pricing`、`billing_job`、`bill_daily(active)`、`computed_point(site,code)`（V29 部分唯一）、`report_template/dashboard/one_line_diagram`（V34 部分唯一）——均是「DB 约束 + 应用层友好文案」。
- **坏（仅约束无文案 → 500）**：`device_instance.sn`、`thing_model_version(product,version)`、`thing_register_map(product,metric)`、`user_site(user,site)`、`dispatch_strategy(site,version)`、`tariff_version_snapshot(site,version)`、`sys_user.username`、`billing_period(site,type,start)`。
- **缺口（无约束）**：`sys_white_label(tenant)`、`alert_record(rule,device,active)`、`dispatch_strategy(site,active)`、`work_order(alert_record)`、`manual_meter(site,date)`、`tariff_tou_period(重叠区间)`。
- **一致性判定**：项目已形成「能加部分唯一索引就加」的惯例（V19/V29/V34），但 8 张表仍停在「先查后插 + 无约束」阶段，是本类缺陷的主因。

### 3.3 乐观锁 / 悲观锁 / advisor lock

- 全仓**无** MyBatis-Plus `OptimisticLockerInnerInterceptor`（`common/config/MybatisPlusConfig.java:20-30` 仅分页），也**无** `@Version` 字段生效路径；唯一手写乐观锁在 `billing_job.lock_version`（`BillingJobService.java:110-125,150-166,203-211`），实现正确（CAS + 状态双条件）。
- **无**分布式锁 / `pg_advisory_lock`。ADR-005 明确「多实例补算并发」才引入 Redisson，并把「定时任务需叠加 leader 选举」列为多实例前置条件——即**多实例是未完成的迁移项**，本轮据此裁定切片 03 的 I-04（§9）。

### 3.4 重复消费

- 遥测重复来源三处叠加：MQTT 多实例重复订阅（I-04）、Kafka 生产 `acks=1` + `retries=3` 但**未开幂等生产者**（`TelemetryBusConfig.java:51-53`）、总线部分失败整批回退直连（I-03）。三者都让 `device_telemetry` 出现重复行。
- 对计费的定量影响：`importKwh` 走「桶内 last−last」差分，重复行不改变 max/min → **日电量不受影响**；但 `chargeKwh/dischargeKwh` 是**逐拍增量且按日 SUM**（`revenue/service/TelemetryRevenueInputAssembler.java:124-135`）、`chargingPower` 按小时 AVG 再 SUM（`:156-164`）→ **重复帧会把充电收益按重复倍数抬高**；告警评估按重复帧重复触发（去重节点在单实例内可挡，跨实例不可）。
- `device_telemetry` 无 `(time,sn,metric)` 唯一约束（V1:149-155，Timescale 超表亦无），无 `ON CONFLICT`；落库为裸 `batchUpdate`（`TelemetryBuffer.java:166-171`）。

---

## 4. 调度并发

### 4.1 逐任务重入风险表

| # | 任务 | 触发 | 单实例自身重入 | 多实例重复执行 | 占池/时长 | 结论 |
|---|---|---|---|---|---|---|
| S-1 | `TelemetryBuffer.flush` | fixedDelay 500ms（`:125`） | **不会**（fixedDelay 串行） | 各实例独立队列，无重复 | 每轮 ≤500 行 batch insert + 告警链（含 T-2 的 3s 阻塞点） | **[P1] 占池 + 被 T-2 拖长**；500 帧/轮，若单轮 >2.5s 则吞吐 <200 帧/s |
| S-2 | `BillScheduleService.generateDailyBills` | cron 00:30（`:54`） | 不会 | **会**（两实例都遍历站点；靠 `billing_job` 唯一键收敛，输家记 failed 日志） | 每站点 1 个 job；估算 O(站点数) | **可接受**（有幂等键），但失败计数会污染运维告警 |
| S-3 | `generateMonthlyBills` | cron 每月 1 日 01:00（`:72`） | 不会 | **会**，同上 | **最长**：单站点可跑数十秒~分钟（T-3） | **[P1] 多实例 + 长事务**；也是 stale 接管（T-5/§2.4）的触发源 |
| S-4 | `generateDailyRevenues` | cron 00:40（`:89`） | 不会 | **会**，幂等键收敛 | 每站点一次收益装配 | 可接受 |
| S-5 | `AlertTimeoutRecoveryJob` | fixedRate 5min（`:36`） | 不会 | **会**（N 实例重复同一 UPDATE） | 全表扫描 `alert_record` + 每行 NOT EXISTS 子查询（`AlertRecordMapper.java:22-31`） | **[P2]**：结果幂等无害，但大表下慢查询 × N |
| S-6 | `OfflineScanService` | fixedRate 5min（`:33`） | 不会 | 会（同一条 UPDATE） | 单条 UPDATE（`:42-47`） | 无害（幂等），可加 leader 选举减少写竞争 |
| S-7 | `TelemetryAggRefreshService` | fixedRate 5min（`:26`） | 不会 | **会**；PG 物化视图并发 `REFRESH` 互斥/报错，异常被吞（`:29-33`） | 视聚合量 | **[P3]**：多实例下刷新可能长期失败且只 warn |
| S-8 | `StrategyExecuteService.executeOnce` | cron 每 5 分钟（`:63`） | 不会 | **会**；每拍对每策略每设备写一条 dry-run 日志（无幂等键） | 写量 = 设备数 × 12/小时 | **[P2]**：多实例日志翻倍；表无限增长 |
| S-9 | `StrategyEvaluationJob.evaluateAll` | cron 01:30（`:77`） | 不会 | **会**；去重靠「读最近一条评估指纹再插入」（check-then-act） | 每站点仿真 | **[P3]**：多实例重复插入评估行 |
| S-10 | `RealtimePushService.heartbeat` | fixedDelay 30s（`:211`） | 不会 | 各实例只推本实例连接 | 虚拟线程异步 send | 无害 |
| S-11 | `TelemetrySimulator.simulate` | fixedDelay 30s（`:96`） | 不会 | 仅 dev（`@ConditionalOnProperty energy.simulator.enabled`，`:51`；prod 显式 false，`application-prod.yml:34-35`） | 每设备。 | 无害（生产不装配） |

**关于「fixedRate 重叠」的确定性结论**：这 11 个任务都跑在 Spring `ThreadPoolTaskScheduler`（`ScheduledThreadPoolExecutor`）上；`scheduleAtFixedRate`/`scheduleWithFixedDelay`/cron 的 `ReschedulingRunnable` 都**不会让同一任务并发执行**（cron 的下一轮是在本轮结束后再 schedule）。因此「单实例 fixedRate 重叠」**不成立**，真正的风险是：① 长任务占池导致**其它**任务延迟（下一小节）；② 多实例无 leader 选举（表中「会」项）。

### 4.2 线程池饥饿（新发现，[P1]）

- **证据**：`spring.task.scheduling.pool.size=4`（`application.yml:12-15`）——这本身是有人已修过的痕迹（注释明写「默认单线程调度器……长任务互相饿死」）。但 11 个任务共享 4 个线程，且**时间窗高度重叠**：
  - 00:30 日账单（S-2）、00:40 日收益（S-4）、01:00 月账单（S-3，长事务）、01:30 策略评估（S-9）、01:30 策略执行每 5 分钟（S-8）、整点前的 **每 500ms 遥测冲刷（S-1）**；`AlertTimeoutRecoveryJob`/`OfflineScan`/`TelemetryAggRefresh` 每 5 分钟插入。
  - 01:00-01:30 这 30 分钟内，S-3（月账单，分钟级）、S-7（聚合刷新）、S-5（告警超时扫描）、S-6（离线扫描）任一撞车即可占满 4 个线程。
- **后果链**：`TelemetryBuffer.flush` 是 `fixedDelay`，线程被占时它**延迟执行**（不是丢弃），期间 MQTT/HTTP 入站继续入队；20 000 帧上限（`energy.telemetry.buffer-capacity`）在 1000 设备 × 5s 周期下 ≈ 100 分钟即满，但若月账单占池 30 分钟且站点数多（每站月度事务，T-3），队列在 2000 设备规模下 ~50 分钟内溢出，触发「丢最旧」并**永久丢失计费原始数据**（只有一条 warn 日志 + 指标）。
- 建议：把遥测冲刷拆到独立 `TaskScheduler`（或 `ScheduledExecutorService` 专用线程），账单/评估类长任务专用线程池；并在队列水位 >70% 时上报告警。

---

## 5. Kafka / MQTT 语义

### 5.1 生产端

- **遥测生产者**（`TelemetryBusConfig.java:44-58`）：`acks=1`、`retries=3`、`linger=20ms`、`batch=16KB`，**未开 `enable.idempotence`** → leader 切换/重试可产生重复帧（§3.4）。
- **同步等待**：遥测每帧 `send(...).get(3s)`（`TelemetryBusPublisher.java:80-81`），叠加 MQTT 入站线程数 4~8（`MqttConfig.java:131-140`）→ broker 抖动时吞吐塌陷；`publishAll` 逐帧串行，linger 批量化形同虚设（切片 03 I-08 成立）。
- **部分失败回退**：任一帧失败即 `publishAll` 返回 false，调用方对**全部**帧回退直连（`TelemetryInboundHandler.java:79-90`）→ 已成功入 Kafka 的帧二次落库（切片 03 I-03 成立，**P1 级**重复计费输入，尤其充电收益 SUM）。
- **告警/工单生产者**：`.get(3s)`（`AlertEventPublisher.java:59`、`WorkOrderEventPublisher.java:55`），见 T-1/T-2。

### 5.2 消费端

**[P0] K-1（切片 03 I-01，独立复核成立）生产者与消费者使用的 bootstrap 不是同一套**

- 生产者：`TelemetryBusConfig` 自建 `ProducerFactory`，用 `energy.bus.bootstrap-servers`（`:33,47`）。
- 消费者：`@KafkaListener` 使用 Spring Boot 自动装配的 `ConsumerFactory`（`TelemetryBusConsumer.java:46`），全仓无 `spring.kafka.*`、无 `ConsumerFactory`/`ContainerFactory` Bean（`grep` 无命中）。
- 部署：`docker-compose.yml:94-96` 设 `ENERGY_BUS_ENABLED=true`、`ENERGY_BUS_BOOTSTRAP_SERVERS=kafka:9092` → 生产端写 `kafka:9092`，消费端连默认 `localhost:9092`（容器内不存在）→ **遥测只进不出，计费输入全失且不报错**。
- 附：同一缺陷使「告警/工单」总线同样不可用（它们也用自动装配的 ConsumerFactory），只是它们的事件本就不落库，表现为前端不实时。

**[P1] K-2 消费端无手动位移、无错误处理器、无 DLQ；异常全吞**

- `TelemetryBusConsumer.onTelemetry` 捕获所有异常仅 `log.error`（`:52-60`）；Boot 默认 `ackMode=BATCH` + 自动提交 → 失败消息的位移照样提交，**永久丢失**（切片 03 I-07 成立）。
- `AlertEventConsumer`/`WorkOrderEventConsumer` 同样吞异常（`AlertEventConsumer.java:63-65`，`WorkOrderEventConsumer.java:36-38`）。对 SSE 扇出属尽力而为可接受；对遥测不可接受。
- 无 `DefaultErrorHandler`、无 `DeadLetterPublishingRecoverer`、无重试 topic（grep 无命中）。

**[P2] K-3 消费开关不对称：`@KafkaListener` 不受 `energy.bus.enabled` 约束**

- 生产者三件套均 `@ConditionalOnProperty(energy.bus.enabled=true)`（`TelemetryBusConsumer.java:40-41`、`AlertEventPublisher.java:30`、`WorkOrderEventPublisher.java:30`），但 `AlertEventConsumer`、`WorkOrderEventConsumer` **没有**该注解（`grep -n ConditionalOnProperty` 仅命中 Publisher）。
- 后果：`energy.bus.enabled=false`（默认）时，Spring Boot 仍会注册 `KafkaListenerAnnotationBeanPostProcessor`（`spring-kafka` 在 classpath，`backend/pom.xml:62-64`），两个监听器会持续连 `localhost:9092` 失败重连，与「关闭时行为与历史一致」（`TelemetryBusConfig` 类注释）不符；日志噪声 + 无意义线程/连接。
- 归属：切片 11 P2-14 成立，**扩展**：`AlertEventConsumer` 同病，切片 04 未提。

**[P2] K-4 消费组语义与切片结论的冲突（重要，见 §9）**

- 组名：`energy-alert-${energy.bus.client-id:ems}`（`AlertEventConsumer.java:36-37`）、`energy-workorder-${energy.bus.client-id:ems}`（`WorkOrderEventConsumer.java:30-31`）。
- `energy.bus.client-id` 默认 `energy-admin-bus`（`application.yml:92`），`docker-compose.yml` 未给每实例注入不同 `KAFKA_CLIENT_ID`。
- 因此**默认部署（两实例同 client-id）下两个实例属于同一消费组 → 事件分区竞争，每条事件只被一个实例消费**：Webhook 不会重复（切片 04 P2-3 的「N 实例 N 次通知」**不成立**），但 SSE 只能到达其中一个实例的连接（扇出**失效**）。仅当按注释「每实例配不同 client-id」时，才变成「每实例全量消费」→ Webhook 重复（切片 04 P2-3 成立）+ SSE 扇出正常。
- 另：`energy.alert`/`energy.workorder` topic 未在仓库内创建，依赖 broker 自动建 topic（默认 1 分区）——单分区 + 同组 = 单实例消费，与上述一致。

### 5.3 MQTT

- **[P1·条件] M-1 多实例无共享订阅（切片 03 I-04 成立，受 ADR-005 约束）**：订阅 topic 默认 `energy/+/telemetry`（`MqttConfig.java:80,160`），无 `$share/{group}/` 前缀；代码注释（`:86`）却假设「多实例共享订阅下各实例独立消费」。双实例 → 每条遥测被处理两次（`device_telemetry` 双写、告警双评估、充电收益 SUM 翻倍）。ADR-005 把「MQTT 多实例接入」列为**未做项**并要求扩多实例时叠加 leader 选举 → 当前单实例部署下不触发；但配置缝（`mqtt.client-id-suffix`，`:106-107`）鼓励多实例，且**没有启动自检/文档硬约束**。裁定：**条件 P1**（部署形态决定），不是 P0。
- **[P2] M-2 MQTT 入站线程池默认拒绝策略 = AbortPolicy**（`MqttConfig.java:131-140`，未设 `setRejectedExecutionHandler`）：队列 20000 满时任务被拒，异常抛给 Paho 适配器（`adapter.setCompletionTimeout(5000)`，`:163`），无丢弃计数（与 `TelemetryBuffer` 的 QoS0 丢弃计数不对称）。
- **[P2] M-3 订阅 QoS1 + `cleanSession=true`**（`MqttConfig.java:102,167`）：cleanSession=true 使 broker 在断线时丢弃会话（断线期间的 QoS1 消息直接丢，QoS1 语义不完整）；而 Paho 客户端侧未确认的 inflight 消息在重连后可能被重投 → 与 M-1 叠加重复。影响同 §3.4。

---

## 6. 缓存一致性

| 缓存 | 位置 | TTL | 失效方式 | 结论 |
|---|---|---|---|---|
| 设备实时状态 `device:state:{sn}` | Redis Hash（`TelemetryService.java:92-96`） | 60s（`application.yml:56`） | TTL；`put` 后 `expire` 两条命令**非原子** | **[P3]** 进程在两条命令间崩溃 → 无 TTL 的 Hash 永久残留（键空间 = 曾上报过的 SN，无界但增长缓慢）；建议 `SET ... EX` 用 `opsForHash` + `expire` 放在 Lua/`RedisTemplate.execute` 事务 |
| 告警静默 `alert:silence:{ruleId}` | Redis | 用户指定（≤7 天） | TTL + 索引 Set 惰性清理（`AlertSilenceService.java:85-101`） | 正确；但**只有旧引擎读取**（切片 04 P1-3 成立），责任链路径不查 |
| 登录失败 `login:fail:{user}` | Redis | 60s | TTL | **[P3]** `INCR` 与 `EXPIRE` 非原子（`LoginRateLimiter.java:69-75`）：首次 INCR 成功、EXPIRE 失败/进程崩溃 → 计数无 TTL → 5 次失败后**永久锁定**该账号（需人工删 key） |
| 告警规则 | 进程内 `ConcurrentHashMap`（`ThresholdNode.java:40,55`） | 60s | 仅 TTL，**创建/更新/删除规则不失效** | **[P3]** 规则变更最长 60s 后生效；超过 512 条目整体 `clear()`（`:63-65`）→ 瞬时全量回源 |
| 租户模块 | 进程内（`TenantModuleProviderImpl.java:37,79-104`） | 60s | `invalidate(tenantId)` 仅本进程（`LicenseService.activate/grant/revoke` 调用） | 单实例正确；多实例各实例最多滞后 60s（付费模块吊销窗口） |
| 设备协议 | 进程内（`DeviceProtocolCache.java:42,75-92`） | 5min / 负缓存 30s | 仅 TTL，**设备改协议/删除无 evict** | 切片 03 I-11 成立（容量驱逐只清过期项，压力下可超限）；改协议后 5 分钟按旧协议解码失败 |
| 寄存器映射 | 进程内（`RegisterMapCache.java:40,48-72`） | 5min | **`evict` 无调用方** | 见 I-12：保存映射后最长 5 分钟仍用旧映射（Modbus 解码错误） |
| 设备身份（遥测入队） | 进程内（`TelemetryBuffer.java:75-78`） | 5min / 30s 负缓存 | 仅 TTL | 新注册设备最长 30s 被拒；删除/改站点最长 5min 用旧归属（计费租户可能错挂） |
| 诊断洞察 | 进程内（`InsightService.java:54`） | 10min | `refresh=true` 绕过；**无淘汰** | 已过期条目永不移除，但 key 空间 = 站点数（有界）→ 切片 09 P2-5 应降级（§9） |

**总判定**：本仓没有「DB + Redis 双写」型缓存（Redis 只存可重建状态），因此不存在缓存与 DB 不一致的写路径；风险集中在**进程内缓存无主动失效**与**多实例各自为政**，均为 P3 级（单实例部署下最长滞后 = TTL）。**无本地缓存无界增长**的现实缺陷（`ThresholdNode` 有 512 上限、`DeviceProtocolCache` 有 10 万上限、`TelemetryBuffer` 有 1 万上限；`InsightService` 按站点数有界）。

---

## 7. 切片 P0/P1/P2（事务/并发类）逐条复核

> 判定口径：「成立」= 证据复现一致；「条件成立」= 依赖未写明的配置；「降级」= 事实对但影响被高估；「不成立」= 证据与代码不符。

| # | 切片条目 | 判定 | 依据 / 修正 |
|---|---|---|---|
| 1 | 01 P1-1 软删用户同名无法重建（唯一约束 + 逻辑删） | **成立** | `sys_user.username UNIQUE`（V1:10）+ 逻辑删全局配置（`application.yml:29-31`）+ `saveUser` 仅查重（`SysUserServiceImpl.java:115-121`）→ INSERT 撞唯一 → 500 |
| 2 | 01 P2-4 白标无唯一约束 + find-then-insert | **成立** | `SysWhiteLabelServiceImpl.java:44-55,63-67`，DDL 无 UNIQUE（V1:73-80） |
| 3 | 02 P2-13 物模型版本并发 500 | **成立** | `ThingModelService.java:116,120` + V10:19 |
| 4 | 02 P2-14 寄存器 metric 重复 500；缓存不失效 | **成立** | 仅校验地址重复（`:167-174`）；`RegisterMapCache.evict` 零调用（`:80-85`） |
| 5 | 02 P2-19 用户站点重复 id → 500 | **成立** | `UserSiteServiceImpl.java:51-57` 无去重；V1:102 唯一 |
| 6 | 03 P0 I-01 Kafka 消费端 bootstrap 与生产端不一致 | **成立（P0）** | §5.2 K-1：无 `spring.kafka.*`、无 ConsumerFactory，compose 只设 `ENERGY_BUS_*` |
| 7 | 03 P1 I-03 部分发布失败整批回退 → 二次落库 | **成立（P1）** | `TelemetryBusPublisher.java:47-61` + `TelemetryInboundHandler.java:79-90` |
| 8 | 03 P1 I-04 多实例无共享订阅 → 重复消费 | **条件成立（P1）** | 代码事实成立；ADR-005 把多实例接入列为未做项、要求 leader 选举 → 仅在「已扩多实例」部署下生效。**新增量化**：影响充电收益 SUM（§3.4）与告警重复，不只是「双倍写入」 |
| 9 | 03 P2 I-07 消费失败吞 + 位移已提交 + 无 DLQ | **成立（P1 观察）** | §5.2 K-2；对遥测属数据丢失，建议按 P1 跟踪（与 K-1 同链路） |
| 10 | 03 P2 I-08 逐帧 `.get(3s)` 使 linger 失效 | **成立** | `TelemetryBusPublisher.java:80-81` |
| 11 | 03 P2 I-11 设备协议缓存上限失效 / 协议变更滞后 | **部分降级 P3** | 容量判断正确，但负缓存 TTL 仅 30s，超限窗口短暂；「无主动失效」成立。整体影响为「解码失败日志 + 5 分钟窗口」，非数据错误 |
| 12 | 03 P2 I-12 SSE 连接数 check-then-add 竞态 | **成立（P3）** | `RealtimePushService.java:81-83`；越限量级 ≤ 并发订阅数，护栏语义仍在 |
| 13 | 03 P2 I-15 HTTP 上报每帧 3 次 DB 操作 | **成立** | `TelemetryService.java:57-61` + `DeviceApiKeyService.java:84-105`（`updateById` 写放大） |
| 14 | 03 P2 I-16 Key 轮换非事务 | **成立（P3）** | `DeviceApiKeyService.java:143-152`（issue → revoke 无事务） |
| 15 | 03 P2 I-19 告警总线阻塞 + 返回值未用 | **成立，升级 P1** | 与切片 04 P2-4 同一缺陷；因位于遥测冲刷线程（T-2）会引发丢帧，升级 |
| 16 | 04 P2-2 ack/recover 无状态机守卫 | **成立** | `AlertRecordService.java:69-90` 无事务、全字段 `updateById`，可把 recovered 改回 ack |
| 17 | 04 P2-3 双实例 Webhook 重复 | **条件成立（降级 P3）** | §5.2 K-4：默认同 client-id → 同组竞争 → **不重复**但 SSE 扇出失效；仅「每实例配不同 client-id」时重复。原结论未说明前提，需修正为「配置相关二选一」 |
| 18 | 05 P1-4 月账单补跑绕过账期锁 | **成立** | `runMonthlyBill` 无 `isLocked`（`BillingJobService.java:246-251`）；`backfillMissingDailies` 直调 `generate`（`BillMonthlyService.java:133`）会把 locked 账期日账单置 superseded 重建 |
| 19 | 05 P2-12 billVersion 手输 → 幂等命中返回旧 success | **成立** | `executeIdempotent:89-93` + `latestVersion` 无端点（`:261-270`） |
| 20 | 06 P2-1 / 08 P2-E1 `calculateDaily` 先删后建竞态 | **成立（P2）** | `RevenueService.java:51,70-82`；**补充**：HTTP 直调绕过 `billing_job`（§3.1 I-4），并与 00:40 定时任务竞争 |
| 21 | 07 P2-1 调度记录无幂等 / P2-5 重复签约 | **成立** | `VppDispatchService.create` 仅校验后 `insert`（`:34-68`）；`vpp_signing` 无 `(site_id)` 唯一/有效签约约束 |
| 22 | 09 P2-4 LLM 无重试/并发保护、refresh 刷额度 | **成立（P2）** | `InsightService.insight:69-82` 同步调用、无并发上限；`LlmClient.chat` 60s 超时（`application.yml:73-78`）占 Tomcat 线程 |
| 23 | 09 P2-5 诊断缓存无上限且无淘汰 | **降级 P3** | key = siteId，站点数有界；只是过期条目不清理（`InsightService.java:54,58-60`）。「无上限」结论不成立 |
| 24 | 11 P1-3 工单事务内同步发布且先于提交 | **成立（P1）** | §2.1 T-1 |
| 25 | 11 P2-4 转单无幂等 | **成立** | `WorkOrderService.createFromAlert:99-112` 无去重；`work_order.alert_record_id` 无唯一 |
| 26 | 11 P2-13 工单 SSE 消费组默认不按实例隔离 | **成立** | `WorkOrderEventConsumer.java:30-31` + `application.yml:92` 默认 client-id 相同 |
| 27 | 11 P2-14 `@KafkaListener` 未受 bus.enabled 约束 | **成立，范围扩大** | `AlertEventConsumer` 同样未加 `@ConditionalOnProperty`（§5.2 K-3） |
| 28 | 11 P2-5 一次图 `updateById` 全字段回写无版本号 | **成立（P3）** | `OneLineDiagramService` 保存/发布；同族问题亦见 `DashboardConfigService.saveDraft/publish`（`dashboard/DashboardConfigService.java:86-110`）与 `DeviceInstanceService.update`（`:140-152`）——均为「后写者全量覆盖」，无 `@Version` 拦截器可用（§3.3） |

**统计**：复核 28 条（按切片原分级：P0 1 条、P1 5 条、P2 22 条）；其中**更正 3 条**（#11 降级、#17 条件化+后果修正、#23 降级），**升级 2 条**（#15、#9 P2→P1 观察），其余 23 条成立。

---

## 8. 问题清单

### P0（阻断/资金与数据全失）

1. **[P0] Kafka 消费端 bootstrap 与生产端不一致，生产环境遥测只进不出**（复核切片 03 I-01）。`TelemetryBusConfig.java:33,47` 自建 producer 用 `energy.bus.bootstrap-servers`；`TelemetryBusConsumer.java:46` 用 Boot 自动装配 ConsumerFactory（默认 `localhost:9092`）；全仓无 `spring.kafka.*`，`docker-compose.yml:94-96` 只注入 `ENERGY_BUS_*`。后果：`device_telemetry` 无写入 → 账单电量全 0。修复：显式声明 `ConsumerFactory` + `ConcurrentKafkaListenerContainerFactory`（同 bootstrap、`enable-auto-commit=false`、`ackMode=MANUAL_IMMEDIATE`、`auto-offset-reset=earliest`），并加启动自检。

### P1（严重）

1. **[P1] 工单写事务内同步 Kafka `.get(3s)` 且先于提交发布**（T-1）。`WorkOrderService.java:216-224` + `WorkOrderEventPublisher.java:55`。修复：afterCommit 内发布或本地事件表。
2. **[P1] 告警责任链在遥测冲刷线程同步发布，失败无回退**（T-2）。`TelemetryBuffer.java:199-212` + `NotifyNode.java:65,71` + `AlertEventPublisher.java:59`。后果：告警风暴时冲刷线程被 3s×N 占满 → 队列溢出丢帧（计费输入丢失）。修复：异步发布 + 失败回退 + 检查返回值。
3. **[P1] 月账单生成事务横跨最多 31 天日账单重算（含写）**（T-3）。`BillMonthlyService.java:43,67,95-107,119-141`。修复：逐日事务 + 汇总短事务。
4. **[P1] 调度线程池 4 线程与账单/评估/冲刷时间窗重叠 → 遥测冲刷饿死丢帧**（§4.2）。`application.yml:12-15`、`TelemetryBuffer.java:125`、`BillScheduleService.java:72`、`StrategyEvaluationJob.java:77`。修复：冲刷独立调度器；长任务专用池；队列水位告警。
5. **[P1] billing_job 的 15 分钟 stale 接管会与合法长任务并发**（T-5/§2.4）。`BillingJobService.java:42,133-166`：月账单超过 15 分钟时，任何新触发（手动补算/次日定时/另一实例）会抢占同一 job 并再跑一遍，两个执行者同时写 `bill_daily`（唯一索引让其一失败）与 `bill_monthly`（删+插），且原执行者终态被丢弃抛错。修复：心跳续租（执行中每 N 分钟刷新 `update_time`），或把 stale 阈值与任务类型绑定（月任务 ≥60 分钟）。
6. **[P1] 遥测重复来源三处叠加，充电收益 SUM 被放大**（§3.4/§5）。`TelemetryBusConfig.java:51-53`（acks=1+retries 无幂等）、`TelemetryBusPublisher.java:47-61`（部分失败整批回退）、`MqttConfig.java:160`（多实例无 `$share`）；消费侧 `TelemetryRevenueInputAssembler.java:124-135` 按日 `SUM(chargeKwh)`。修复：生产者开 `enable.idempotence=true`；回退只针对失败帧；多实例改共享订阅；`device_telemetry(time,device_sn,metric)` 唯一 + `ON CONFLICT DO NOTHING`（需评估 Timescale 兼容）。
7. **[P1·条件] 多实例 MQTT 重复订阅**（切片 03 I-04，§5.3 M-1）。单实例部署（ADR-005）下不触发；一旦扩多实例即双倍计费输入。修复：默认 topic 支持 `$share/{group}/energy/+/telemetry`，或启动时检测多实例并 fail-fast。
8. **[P1] Kafka 消费失败吞异常 + 位移自动提交 + 无 DLQ**（K-2）。`TelemetryBusConsumer.java:52-60`。修复：`DefaultErrorHandler` + 有限重试 + DLT；遥测落库改为可重入（配合 P1-6 的唯一键）。

### P2（一般）

1. **[P2] 跨 version 账单重算无互斥，输家 500/任务 failed；superseded 更新无版本条件**（T-5/I-2）。`BillingJobService.java:83`、`BillDailyService.java:72`。
2. **[P2] `POST /api/revenue/daily/calculate` 绕过幂等引擎，与 00:40 定时任务竞争**（I-4）。`RevenueController.java:41-45`、`RevenueService.java:70-82`。
3. **[P2] 月账单先物理删后插，无冲正/历史**（I-3）。`BillMonthlyService.java:91-107`。
4. **[P2] 告警去重为 check-then-insert 且无唯一约束**（I-9）。`DedupNode.java:33-47`、`NotifyNode.java:65`。建议 `UNIQUE(rule_id,device_id) WHERE status='active'`（需回填清洗）。
5. **[P2] 告警 ack/recover 无状态机、非事务、全字段回写**（#16）。`AlertRecordService.java:69-90`。
6. **[P2] 告警转工单无幂等**（I-8）。`WorkOrderService.java:99-112`。
7. **[P2] 设备注册 / 改 SN 的 check-then-insert 直接 500**（I-10）。`DeviceInstanceService.java:100-115,142-149`。
8. **[P2] 物模型版本号并发 500**（I-11）。`ThingModelService.java:116-120`。
9. **[P2] 寄存器映射保存：metric 重复未校验（500）+ 缓存无失效**（I-12）。`ThingModelService.java:147-180`、`RegisterMapCache.java:80-85`。
10. **[P2] 用户-站点绑定未去重，重复 id / 并发 → 500**（I-13）。`UserSiteServiceImpl.java:51-57`。
11. **[P2] 白标 find-then-insert 无唯一约束 → 可产生两行并令登录页 500**（I-14）。`SysWhiteLabelServiceImpl.java:44-55`。
12. **[P2] 账期 create/transition 非原子（并发丢更新、并发 500）**（I-15）。`BillingPeriodService.java:44-85`。当前无入口，接线前必须修。
13. **[P2] 费率快照 nextVersion=max+1 并发 500**（I-16）。`TariffSnapshotService.java:110-132`。
14. **[P2] 费率编辑与快照创建存在 TOCTOU**：`assertPricingEditable`（`TariffSchemeService.java:60-66`）检查后写，`resolveSnapshot` 可在此期间建快照 → 修改「保存成功但对已快照账期不生效」；且快照序列化三张子表在 READ COMMITTED 下可能读到「改了一半」的费率。建议方案行 `SELECT ... FOR UPDATE` 或 `scheme.version` 比对。
15. **[P2] 策略版本 max+1 并发 500；并发 activate 可留两条 active**（I-17/I-18）。`StrategyService.java:110-155`。
16. **[P2] 告警超时恢复任务全表扫描 + 每行 NOT EXISTS 子查询，且多实例重复执行**（S-5）。`AlertRecordMapper.java:22-31`。
17. **[P2] `@KafkaListener` 未受 bus.enabled 约束（含 AlertEventConsumer）**（K-3）。`AlertEventConsumer.java:36`、`WorkOrderEventConsumer.java:30`。
18. **[P2] MQTT 入站线程池无拒绝计数/无丢弃策略**（M-2）。`MqttConfig.java:131-140`。
19. **[P2] Hikari 连接池未配置（默认 10）**（P-1）。长事务 + 4 调度线程 + MQTT 线程共享。
20. **[P2] 策略执行每 5 分钟写 dry-run 日志、无幂等键、多实例翻倍**（S-8）。`StrategyExecuteService.java:63-96`。
21. **[P2] 事务内/后状态不一致：账单已提交但 job 终态写失败会抛错并计失败**（A-1）。`BillingJobService.java:110-125`。

### P3（提示）

1. Redis 状态缓存 `put` + `expire` 非原子（`TelemetryService.java:92-96`）。
2. 登录限流 `INCR` + `EXPIRE` 非原子 → 无 TTL 计数可永久锁号（`LoginRateLimiter.java:69-75`）。
3. `DeviceApiKeyService.rotate` 非事务（issue → revoke），中途失败留双活 Key（`:143-152`）。
4. `RegisterMapCache/DeviceProtocolCache` 无主动 evict，改配置/协议最长 5 分钟滞后（`RegisterMapCache.java:80-85`、`DeviceProtocolCache.java:75-92`）。
5. `ThresholdNode` 规则缓存仅 TTL 失效、512 条整体清空（`ThresholdNode.java:40,55-67`）。
6. SSE 连接数上限 check-then-add 竞态（`RealtimePushService.java:81-83`）。
7. `InsightService` 缓存过期不清理（key 空间 = 站点数，有界），无淘汰（`InsightService.java:54,69-82`）。
8. `StrategyEvaluationJob` 指纹去重为读后插（`StrategyEvaluationJob.java:165-175`）。
9. `TelemetryAggRefreshService` 多实例并发 REFRESH 失败仅 warn（`:26-34`）。
10. `RealtimePushService` 订阅快照固化权限，撤权后旧连接不生效（类注释已声明，`RealtimePushService.java:37-40`）。
11. `BillingJobService.claim` 对 `lockVersion=null` 的遗留行 `.eq(lockVersion,null)` 永不匹配 → 报「任务执行中」（`:143-166`）。
12. `OpLogAspect` 队列满 DiscardOldest 静默丢审计日志（`:50-59`）。
13. `DashboardConfigService.saveDraft/publish` 无版本号，并发保存/发布丢更新（`:86-110`）。

### 已确认的正确范式（避免误改）

- `BillingJobService` 的短事务认领 + 乐观锁 CAS + 终态 CAS 护栏（`:82-126,133-218`）——设计质量高，问题只在超时阈值与跨版本互斥。
- `VppSettlementService`、`EvcsPricingService`：先查 + 唯一索引兜底 + 冲突转业务错误。
- `WorkOrderService.transition/assign`：条件更新 + 409。
- `TelemetryBuffer`：有界队列 + 丢弃计数 + 批量落库短事务 + 事务外告警评估（除 T-2 的同步发布）。
- `RealtimePushService`：SSE 全部异步 + 5s 超时 + afterCommit 注册。
- `ReportController` 导出：无事务、流式写。

---

## 9. 与切片报告冲突处的裁定

1. **切片 04 P2-3「双实例 Webhook 重复通知」 vs 切片 11 P2-13「工单消费组默认不按实例隔离」**
   - 二者都只对了一半，且互斥：组名都取 `energy.bus.client-id`（`AlertEventConsumer.java:36-37`、`WorkOrderEventConsumer.java:30-31`，默认 `energy-admin-bus`，`application.yml:92`）。
   - **默认配置（多实例同 client-id）= 同一消费组 = 竞争消费**：事件只被一个实例处理 → **Webhook 不重复**、**SSE 只到单实例**（扇出失效）。→ 切片 04 P2-3 **不成立（默认部署）**，切片 11 P2-13 **成立**。
   - **每实例不同 client-id（注释推荐做法）= 每实例全量消费**：Webhook 重复、SSE 扇出正常。→ 切片 04 P2-3 **成立**，切片 11 P2-13 **不成立**。
   - 裁定：两处都需补「前提条件」。工程上建议统一为「每实例独立组 + 消费端幂等（按 recordId 去重）+ webhook 只在发布端发一次」。
2. **切片 03 P1-I-04（多实例 MQTT 重复消费）**
   - 代码事实**成立**；但 ADR-005 明确「MQTT 多实例接入」为未做项、且把「@Scheduled 需叠加 leader 选举」写成扩多实例的触发条件。→ 裁定为**条件 P1**：单实例不触发，扩多实例即 P0 级（计费输入翻倍）。切片未标注该前提，建议补。
3. **切片 09 P2-5「诊断缓存无上限且无淘汰」**
   - **降级 P3**：`InsightService.cache` 的 key 是 `siteId`（`:54,58-60`），集合大小受站点数约束，不存在「被外部输入撑爆」的无界增长；只有「过期条目不清理」这一半事实成立。
4. **切片 03 I-11「DeviceProtocolCache 可无限增长」**
   - **部分降级 P3**：负缓存 TTL 30s，未过期负条目最多在 30s 窗口内堆积；上限触发时只驱逐过期项，短时可超限但会自愈。对业务的影响是「协议变更最长滞后 5 分钟」，不是内存泄漏。
5. **切片 03 I-19（告警总线 P2）与切片 04 P2-4**
   - 同一缺陷拆成两条且都定 P2；本轮合并并**升级 P1**，理由是它位于遥测冲刷线程，阻塞会转化为计费输入丢帧（§2.1 T-2）。这不是推翻事实，而是影响面被低估。
6. **切片 11 P2-14「开关不对称」**
   - 事实成立，且**范围应扩大**：`AlertEventConsumer` 同样缺 `@ConditionalOnProperty`（grep 全仓仅两个 Publisher 有该注解）。切片只点了工单消费者。
7. **切片 05「计费骨架质量高于平均」（定性）**
   - 部分认可：幂等引擎、CAS、部分唯一索引确实优于全仓平均；但「同 version 单执行」被误读为「同 site+period 单执行」——跨 version 无互斥（T-5），且 15 分钟接管阈值对月任务过短（P1-5）。建议在切片结论中补此保留。
8. **切片 10（报表/看板）如提示导出长事务**（本轮未见该条，仅预防性裁定）：`ReportService`/`ReportController` 无 `@Transactional`，导出为流式写，**不构成事务风险**；真正的风险是无分页全量导出（切片 05 P2-11 同族）与 `excelRows` 全量列表。

---

## 10. 未核查项

1. **OTA / 固件升级**：全仓无实现（无实体、无表、无端点），任务清单中的「OTA 幂等」无对象可查；若二期接入需重新设计幂等键。
2. **移动端 `mobile/` 与前端并发行为**：本报告只覆盖后端；前端 1Hz `telemetry.tick` 放大问题归切片 03 I-13。
3. **运行时验证**：按合同不构建/不启动/不压测；Hikari 实际连接数、`refresh_telemetry_aggs()` 并发行为、Kafka 分区数均按代码与默认值推断，未实测。
4. **TimescaleDB 分支的 `device_telemetry` 唯一约束可行性**：`ON CONFLICT` 在超表上需 PG15+/TS2.11+ 且唯一索引必须包含分区列，仓库未声明 TS 版本，未验证。
5. **Redis 部署形态**（单机/哨兵/集群）与 `StringRedisTemplate` 事务/管道可用性：仓库无相关配置，未核查。
6. **`billing_period` 的入口**：本轮确认「无 controller/定时调用」（与切片 05 P1-5 一致），故其并发缺陷暂不可触发，未继续深挖。
7. **`@KafkaListener` 在 bus 关闭时的实际启动行为**：依据 Spring Boot `KafkaAutoConfiguration` 的默认装配推断（`spring-kafka` 在 classpath 即启用注解处理），未实机验证；验证方法：关闭 bus 后观察是否出现 `Connection to node -1 (localhost/127.0.0.1:9092) could not be established` 周期日志。
8. **`TransactionTemplate` 与 MyBatis-Plus 的 `SqlSession` 绑定**：`BillingJobService`/`TelemetryBuffer` 的短事务实现读代码正确，未在运行期验证与 MP 拦截器的交互。
