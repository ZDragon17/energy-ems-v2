# 第10站：从一张工单理解状态机、事务、并发与通知

本站面向深入学习：沿第9站“告警转工单”的业务入口，解释代码为什么这样组织，以及它保证了什么。阅读顺序：先预测下列场景，再看状态表、调用链和实验；最后回到源码定位。本文描述当前实现，不将产品缺口当作已实现能力。

## 1. 先预测四个场景

1. 当前处理人在两个会话同时对同一张 open 工单点击“开始”，会成功几次、留下几条事件？
2. 主单已插入，随后事件表插入报错，数据库会留下半张工单吗？
3. 工单提交成功，浏览器断线，重新连接后是否一定自动看到新状态？
4. 已派给普通用户的工单，处理人是否因此获得提交处理结果的权限？

（第4题答案：获得执行侧权限——指派处理人本人可 start/resolve；但 close/cancel/reopen 仍仅管理员，验收还须验收人不同、关联告警遥测核验恢复。）

前两个问题由数据库更新与事务机制回答，后两个还要追到鉴权、消息和前端。不能只读一个 Service 方法。

## 2. 一次请求穿过哪些边界

请求从 `frontend/src/views/workorder/List.vue` 经 `frontend/src/api/workorder.ts` 进入 `backend/src/main/java/com/energy/workorder/WorkOrderController.java`。`backend/src/main/java/com/energy/workorder/WorkOrderService.java` 在同一事务写入主单、留痕和 outbox。

| 边界 | 当前实现 | 拒绝方式 |
|---|---|---|
| 身份与上下文 | 登录令牌；请求入口从会话恢复 TenantContext，结束清理 ThreadLocal | 未登录401；线程复用不得继承上次租户 |
| 模块 | ModuleAccessRules 将 `/api/work-orders/**` 归 workorder | 未获模块授权不能访问 |
| 操作角色 | 控制器要求管理员才能 create/createFromAlert/assign。transition 由 Service 按动作检查，start/resolve 限当前处理人，管理员执行时也须获指派。close/cancel/reopen 仅管理员 | 非当前处理人执行或非管理员验收、取消、重开均返回 403 |
| 数据归属 | `mustGetOwned` 先判租户，再用 `assertSiteVisible` 校验站点。派单用 `VisibleSitesProvider` 校验处理人可见站点 | 他租户或不存在返回 404。同租户无站点权限返回 403，列表为空。越站派单返回 400 |
| 业务规则 | 按来源状态校验动作。resolve/close/cancel/reopen 要填写说明。close 还核对验收人与恢复证据 | 未知动作 400，非法状态、缺说明或证据不足 409 |
| 并发写入 | 条件更新检查 id 和读到的 status。start/resolve 同时检查 `assignee_id` | 其他请求先流转或改派后，原执行更新影响 0 行，返回 409 |

后台直接调用 Service 时，调用者须建立租户、用户和可见站点上下文。`transition` 保留自身的身份检查。控制器上的角色注解只覆盖 HTTP 入口。MyBatis-Plus 租户插件提供行过滤，站点范围和 JdbcTemplate 语句分别由调用处负责。

手工创建接收 WorkOrder 实体，控制器只取 siteId/title/description/priority/assigneeId/deadline。tenantId、status、createBy 由服务端确定。建单指定处理人与后续改派共用账号存在性、租户和站点可见性校验，空处理人表示待分配。账号启用和专业能力仍需业务规则。

## 3. 状态机先决定“能做”，CAS再决定“这次是否还来得及”

| 当前状态 | start | resolve | close | cancel | reopen | assign |
|---|---|---|---|---|---|---|
| open | processing | 409 | 409 | closed | 409 | 保持open，修改处理人 |
| processing | 409 | resolved，note必填 | 409 | closed | 409 | 保持processing，修改处理人 |
| resolved | 409 | 409 | closed（验收门） | 409 | processing | 409 |
| closed | 409 | 409 | 409 | 409 | 409 | 409 |

表中以调用者已获对应权限为前提。未识别的动作返回 400。验收关闭须由不同于末次 `resolve` 提交人的管理员执行。关联告警须同租户同站点，且经遥测核验恢复，即 `recover_reason=value` 且恢复时间不早于触发时间。若停报超时、人工标记或合并使告警恢复，管理员须先 `reopen`，再安排返工或填写原因 `cancel`。关闭工单只更新工单及其留痕。

以开工的条件更新为例。

```sql
UPDATE work_order
SET status = 'processing', update_time = :now
WHERE id = :id AND status = 'open' AND assignee_id = :actor_id;
```

租户插件还会补租户条件。并发更新等到行锁释放后，PostgreSQL 重新检查条件。如果另一个请求已开工或改派，更新影响 0 行，返回 409。

assign只修改assignee_id/update_time，避免用旧实体把他人状态覆盖回去。但是两个请求在同一状态下改派给不同人，都可能成功，末次写入生效；同值重复派单也会各写事件，不具请求幂等性。CAS保护范围必须对应具体WHERE条件，不能概括成“所有并发修改都不丢”。

## 4. 主单、留痕和 outbox 同事务

`backend/src/main/resources/db/migration/V26__work_orders.sql` 定义主单和操作留痕，V77 补充待发送记录。

| 表 | 职责 | 关键字段 |
|---|---|---|
| work_order | 当前可查询状态 | tenant_id/site_id/alert_record_id/assignee_id/status/resolve_note/finish_time/create_by |
| work_order_event | 操作留痕 | order_id/action/from_status/to_status/operator_id/note/create_time |
| work_order_event_outbox | 通知载荷与发送状态 | order_id/tenant_id/payload/published_at/publish_attempts |

主单保存当前状态，事件保存操作历史。`create`、`createFromAlert`、`transition`、`assign` 的 Spring 事务同时写入三处，任一写入失败则本次变更回滚。外围 `TransactionTemplate` 控制最终提交。总线关闭时，仅在提交后尝试本机 SSE。总线开启时，outbox 中继处理已提交记录。

## 5. 持久历史与易失提醒

| 配置/阶段 | 实际行为 | 验证边界 |
|---|---|---|
| 默认 `energy.bus.enabled=false` | outbox 行标记无需中继，提交后尝试本机 SSE | `WorkOrderInternalsIT` 核对提交后调用与回滚不推送 |
| Kafka 开启 | `WorkOrderOutboxRelay` 认领待发记录，按 `tenantId:orderId` 发送。失败退避，超过 20 次挂起 | `OutboxRelayIT` 核对认领与写回。交错重试可能重复或乱序，列表重新读取当前状态 |
| 多实例消费 | 独立 `energy.bus.client-id` 使各实例接收同一事件并推本机 SSE。同组会分摊消息 | `KafkaBrokerFanoutIT` 验证 broker 扇出 |
| 浏览器重连 | 重连恢复 SSE 订阅，`connected` 不触发工单补查 | 工单按租户和站点推送刷新提醒。离线提醒、已打开的详情和个人待办仍需单独处理 |

## 6. 九个可复现实验

`backend/src/test/java/com/energy/integration/WorkOrderInternalsIT.java`：Zonky独立临时PostgreSQL、随机两租户/站点/用户、Redis15登录会话，真实HTTP；事务实验通过Spring代理。精确清理本fixture，无范围删或FLUSHDB，不和其他Maven构建并行。

| 实验 | 断言重点 |
|---|---|
| createValidatesAssigneeAndUsesServerOwnedFields | 不存在/他租户处理人400且不写；同租户与null可建；伪造tenant/status/createBy无效；站点不可见处理人建单指定与改派均400 |
| stateMachineRecordsOnlySuccessfulActionsAndAssignIsNotIdempotent | 仅成功动作留痕。resolved 不可 start/cancel，open 不可 reopen。重开、改派、重新提交、独立验收均留痕 |
| rolesTenantAndSiteAreSeparateGuards | 未获指派的管理员 start/resolve 返回 403，普通处理人验收返回 403。未绑站点详情 403，列表为空。他租户或不存在返回 404 |
| alertConversionDoesNotDeduplicateOrRequireActiveAlert | 同告警重复转单生成多个 ID。未恢复或 timeout 恢复验收返回 409。value 恢复可验收。recovered 仍可转单 |
| closeRejectsCrossSiteAlertAndPostReassignmentOperator | 告警漂移他站后验收返回 409。改派后原处理人再次提交返回 403。建单指定处理人不另记 assign |
| outerTransactionControlsBothRowsAndAfterCommitPublication | 提交前零推送，提交后一次。回滚后主单、事件、outbox、推送均为零 |
| eventInsertFailureRollsBackTheAlreadyInsertedOrder | 临时触发器拒绝插入指定工单的事件，验证主单回滚 |
| twoRequestsReadOpenThenOnlyOneConditionalUpdateCommits | 两个开工更新真实等待行锁。释放后一个返回 200，一个返回 409，仅一条 start 事件 |
| reassignmentRejectsInFlightResolveEvenFromPreviouslyAssignedAdmin | 原处理人是管理员且已通过初次授权。改派提交后，其等待行锁的 resolve 返回 409（文案为并发冲突），无结果事件也无 outbox。新处理人可提交 |

并发实验不靠延时猜测：pg_stat_activity.wait_event_type=Lock、UPDATE work_order、work_order关系锁三项同时满足，并清除统计快照缓存。等待最多8秒，连接池10，lock_timeout12秒/statement_timeout20秒；先释放持锁事务，再等待请求与关闭线程池。它证明该路径CAS实际生效，不是性能压测。慢CI若8秒内未调度两请求到更新处会使实验报红，应先诊断调度与锁等待；不能将它直接解释为业务并发保护失效。

定向回归包含 `WorkOrderInternalsIT` 9 例、`WorkOrderServiceTest` 18 例和 `SiteBusinessJourneyIT` 2 例，均通过。`mvn test -Dtest=WorkOrderInternalsIT,WorkOrderServiceTest,SiteBusinessJourneyIT` 可重跑这三组。

## 7. 带着问题回读

- 如果把条件更新改为select后updateById整实体，两个请求可能怎样覆盖状态和处理人？
- 如果把推送移到事件INSERT之前，事务失败时页面会观察到什么？
- 如果想实现离线补查，应如何利用持久记录/水位，在哪里承认和处理重复通知？
- 验收门把 close 从管理员动作升级为证据动作：如果要再加"验收人看过处理说明"或"恢复遥测持续 N 分钟"这类条件，校验窗口应该放在哪把锁后面？

处理人已可自行 start/resolve（2026-11-20 批次）：控制器 transition 不带角色注解，Service 按"身份而非角色"把关——执行侧动作限当前指派处理人，验收侧动作（close/cancel/reopen）仍仅管理员，验收人须不同于最终处理人，关联告警须遥测核验恢复。学习重点是明确每层机制的保证范围，再据此设计验证和后续需求。
