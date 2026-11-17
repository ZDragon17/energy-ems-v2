# 第10站：从一张工单理解状态机、事务、并发与通知

本站面向深入学习：沿第9站“告警转工单”的业务入口，解释代码为什么这样组织，以及它保证了什么。阅读顺序：先预测下列场景，再看状态表、调用链和实验；最后回到源码定位。本文描述当前实现，不将产品缺口当作已实现能力。

## 1. 先预测四个场景

1. 两个管理员同时对同一张 open 工单点击“开始”，会成功几次、留下几条事件？
2. 主单已插入，随后事件表插入报错，数据库会留下半张工单吗？
3. 工单提交成功，浏览器断线，重新连接后是否一定自动看到新状态？
4. 已派给普通用户的工单，处理人是否因此获得提交处理结果的权限？

前两个问题由数据库更新与事务机制回答，后两个还要追到鉴权、消息和前端。不能只读一个 Service 方法。

## 2. 一次请求穿过哪些边界

入口：`frontend/src/views/workorder/List.vue` → `frontend/src/api/workorder.ts` → `backend/src/main/java/com/energy/workorder/WorkOrderController.java` → `backend/src/main/java/com/energy/workorder/WorkOrderService.java` → 两张表。

| 边界 | 当前实现 | 拒绝方式 |
|---|---|---|
| 身份与上下文 | 登录令牌；请求入口从会话恢复 TenantContext，结束清理 ThreadLocal | 未登录401；线程复用不得继承上次租户 |
| 模块 | ModuleAccessRules 将 `/api/work-orders/**` 归 workorder | 未获模块授权不能访问 |
| 操作角色 | GET无管理员角色注解；全部POST要求 admin 或 SUPER_ADMIN | 普通处理人能读不等于能写，POST为403 |
| 数据归属 | mustGetOwned 先判租户，再 assertSiteVisible；列表按可见站点裁剪 | 他租户/不存在404，本租户未绑站点403；空站点列表为空 |
| 业务规则 | 合法状态迁移、resolve非空note、处理人存在且同租户 | 非法动作400，非法状态或缺处理说明409 |
| 并发写入 | 条件更新只改本次所需列，带 id 和读到的 status | 读后状态变化，影响0行→409 |

角色检查位于HTTP控制器。直接在后台代码调用 Service 不会自动执行控制器的角色注解；调用者还必须正确建立租户/用户/站点上下文。MyBatis-Plus租户插件是另一道行过滤，不能替代站点守卫，也不会自动保护原生JdbcTemplate SQL。

手工创建虽然接收 WorkOrder 实体，控制器只取 siteId/title/description/priority/assigneeId/deadline。tenantId、status、createBy由服务端上下文和规则生成，请求体伪造这些字段不会生效。本站补齐创建时非空 assigneeId 的校验，复用派单既有“存在且同租户”语义；null仍表示待分配。尚未校验账号启用、站点绑定或专业能力。

## 3. 状态机先决定“能做”，CAS再决定“这次是否还来得及”

| 当前状态 | start | resolve | close | assign |
|---|---|---|---|---|
| open | processing | 409 | closed | 保持open，修改处理人 |
| processing | 409 | resolved，note必填 | closed | 保持processing，修改处理人 |
| resolved | 409 | 409 | closed | 409 |
| closed | 409 | 409 | 409 | 409 |

未知action为400。open/processing允许直接关闭，因此closed不证明曾处理完毕。resolve仅要求文字说明；没有核验设备遥测、关联告警恢复或验收人。不存在重开接口。工单关闭也不会自动修改关联告警。

关键SQL等价于：

```sql
UPDATE work_order
SET status = :to, update_time = :now
WHERE id = :id AND status = :from;
```

租户插件还会补租户条件。A和B都读到open后，A更新成功；B等待行锁后由PostgreSQL重新检查WHERE，发现已经processing，更新0行→409。`@Transactional`本身不阻止两次先读到相同旧值；安全性来自带预期状态的条件更新。这里不是整行版本号机制。

assign只修改assignee_id/update_time，避免用旧实体把他人状态覆盖回去。但是两个请求在同一状态下改派给不同人，都可能成功，末次写入生效；同值重复派单也会各写事件，不具请求幂等性。CAS保护范围必须对应具体WHERE条件，不能概括成“所有并发修改都不丢”。

## 4. 两张表与一个事务

`backend/src/main/resources/db/migration/V26__work_orders.sql`：

| 表 | 职责 | 关键字段 |
|---|---|---|
| work_order | 当前可查询状态 | tenant_id/site_id/alert_record_id/assignee_id/status/resolve_note/finish_time/create_by |
| work_order_event | 操作留痕 | order_id/action/from_status/to_status/operator_id/note/create_time |

主表服务当前页面，事件表回答“谁做了什么”。当前代码不是从事件重放重建主表的事件溯源系统，也不是所有SQL写入都自动审计：两表一致性依赖服务入口；数据库没有两表外键或status CHECK约束。

create、createFromAlert、transition、assign的public入口均有`@Transactional`。从Spring代理进入后，主表写入和recordEvent同属一事务；私有doCreate复用内核，不需要靠私有方法事务注解启动事务。事件失败应使主表一并回滚。外围TransactionTemplate开启事务时，Service默认REQUIRED加入外围事务；内层方法返回不代表最终提交。

主表写入 → 事件写入 → 注册afterCommit回调 → 最外层事务提交 → 执行发布。回滚时既不保留这次主单/事件，也不执行注册的发布回调。通知不与数据库形成原子跨系统事务。

## 5. 持久历史与易失提醒

源码路径：WorkOrderService.pushAfterCommit/doPush → WorkOrderEventPublisher/Consumer（可选）→ RealtimePushService → `frontend/src/api/realtime.ts` → List.vue。

| 配置/阶段 | 实际行为 | 能保证到哪里 |
|---|---|---|
| 默认energy.bus.enabled=false | 提交后直接调用本机SSE推送 | 数据已提交，再尝试通知当前连接 |
| 总线开启 | 发布Kafka，key为tenantId:orderId；消费后转本机SSE | 同键分区有序不等于浏览器收到；不宣称端到端恰好一次 |
| 发送失败 | 日志+回退写入实例本机SSE | 不能通知其他实例上的连接 |
| 多实例消费 | groupId包含energy.bus.client-id | 每实例需不同client-id才各自消费；同组会分摊消息 |
| 无连接或发送失败 | 无连接返回；失败连接摘除 | 无离线补发游标 |
| 前端重连 | 指数退避1–30秒，90秒无字节重连，401停止 | 不解析事件id/retry补历史；connected不触发工单补查 |
| 工单页刷新 | HTTP操作成功刷新；workorder.changed刷新列表 | 已打开详情不自动刷新；没有定时轮询兜底 |

afterCommit减少“事务未提交就通知”的问题，但提交后进程崩溃仍会丢通知，没有持久outbox。消费端捕获异常仅记日志，配置自动提交位移；不能据此认定可靠重试。SSE按租户/站点广播，并非向assignee投递一条个人待办。刷新列表还会将页码归1。

**证据范围：上述Kafka、多实例与前端行为来自源码核对；本站实验关闭总线，只观察真实afterCommit→workOrderChanged调用，未验证浏览器收帧或真实Kafka部署。**

## 6. 七个可复现实验

`backend/src/test/java/com/energy/integration/WorkOrderInternalsIT.java`：Zonky独立临时PostgreSQL、随机两租户/站点/用户、Redis15登录会话，真实HTTP；事务实验通过Spring代理。精确清理本fixture，无范围删或FLUSHDB，不和其他Maven构建并行。

| 实验 | 断言重点 |
|---|---|
| createValidatesAssigneeAndUsesServerOwnedFields | 不存在/他租户处理人400且不写；同租户与null可建；伪造tenant/status/createBy无效 |
| stateMachineRecordsOnlySuccessfulActionsAndAssignIsNotIdempotent | 成功动作留痕；拒绝动作无事件；重复派单多一事件；两种直接关闭路径 |
| rolesTenantAndSiteAreSeparateGuards | 已指派普通用户读200/写403；未绑站点详情403/列表空；他租户或不存在404 |
| alertConversionDoesNotDeduplicateOrRequireActiveAlert | 同告警重复转单生成不同ID，recovered仍可转；关单不恢复告警 |
| outerTransactionControlsBothRowsAndAfterCommitPublication | 外围提交前零发布，提交后一次；外围回滚主单/事件零、零发布 |
| eventInsertFailureRollsBackTheAlreadyInsertedOrder | 测试专用触发器拒绝唯一标题对应事件插入，证明先插主单也回滚；finally移除触发器/函数 |
| twoRequestsReadOpenThenOnlyOneConditionalUpdateCommits | 持行锁，观察两UPDATE真实锁等待后释放；200+409，主单processing，仅一start事件及发布调用 |

并发实验不靠延时猜测：pg_stat_activity.wait_event_type=Lock、UPDATE work_order、work_order关系锁三项同时满足，并清除统计快照缓存。等待最多8秒，连接池10，lock_timeout12秒/statement_timeout20秒；先释放持锁事务，再等待请求与关闭线程池。它证明该路径CAS实际生效，不是性能压测。慢CI若8秒内未调度两请求到更新处会使实验报红，应先诊断调度与锁等待；不能将它直接解释为业务并发保护失效。

本次定向验收：显式 `mvn test -Dtest=WorkOrderInternalsIT,WorkOrderServiceTest,SiteBusinessJourneyIT`，7个新实验 + 10个既有工单单测 + 2个第9站业务回归，共19例、零失败零错误，BUILD SUCCESS。显式 `-Dtest` 将IT纳入Surefire执行；这不是全后端套件。修复前单独红验创建非法处理人预期400、实际200。

## 7. 带着问题回读

- 如果把条件更新改为select后updateById整实体，两个请求可能怎样覆盖状态和处理人？
- 如果把推送移到事件INSERT之前，事务失败时页面会观察到什么？
- 如果想实现离线补查，应如何利用持久记录/水位，在哪里承认和处理重复通知？
- 如果允许真正处理人提交结果，应怎样同时校验角色、归属、站点和当前状态，而不是只去掉管理员注解？

本站保持现有产品规则，只修创建绕过处理人校验。学习重点是明确每层机制的保证范围，再据此设计验证和后续需求。
