# EMS 后端双实例部署

## 放行范围

两台应用实例可以共用 PostgreSQL、Redis 和 Kafka。MQTT JSON 与 Modbus RTU 上报可由同一共享订阅组分配。IEC104 需要一个 MQTT 入口，因为每台应用独立维护 IEC104 会话序号。策略执行器与演示模拟器最多各开一份。启用共享订阅时，演示模拟器使用直报模式。

| 配置 | 同一部署的实例配置 |
| --- | --- |
| `DB_URL`、`REDIS_HOST` 及 Redis DB | 指向同一数据库和 Redis DB，登录会话也保存在共享 Redis 中 |
| `ENERGY_CLUSTER_ENABLED` | `true`。启用缓存刷新、遥测 SSE 广播和模拟器跨实例让位 |
| `ENERGY_CLUSTER_CHANNEL` | 同部署取同值，如 `ems:prod:cluster:v1`。Redis Pub/Sub 不按 DB 编号隔离，环境之间使用独立通道和 Redis |
| `ENERGY_BUS_ENABLED`、`KAFKA_BOOTSTRAP` | 启用总线时同为 `true`，指向同一 broker 集群 |
| `KAFKA_GROUP` | 同部署取同值，用于遥测消费组。**compose 形态注意**：该变量未在 docker-compose 的 environment 里透传（默认值 `energy-admin` 可用），改 `.env` 不生效，需自行加 `${KAFKA_GROUP:-energy-admin}` 透传或改 compose |
| `KAFKA_CLIENT_ID` | 每实例唯一，建议使用稳定标识。告警与工单 SSE 消费组跟随该标识 |
| `KAFKA_TOPIC_TELEMETRY`、`KAFKA_TOPIC_ALERT`、`KAFKA_TOPIC_WORKORDER` | 同部署取同值。告警 webhook 组名 `ems-alert-webhook` 固定，环境之间至少隔离 topic |
| `MQTT_ENABLED`、`MQTT_BROKER` | MQTT 入口实例启用，连接同一 broker。EMQX 的设备认证与授权回调指向应用服务 |
| `MQTT_SHARE_GROUP` | 双 MQTT 入口使用相同非空组，例如 `ems-prod`。订阅为 `$share/ems-prod/energy/+/telemetry` |
| `MQTT_CLIENT_ID_SUFFIX` | 逐实例不同，例如 `-a` 和 `-b`。共享订阅要求非空 |

仓库的 Compose 与 K8s 清单按单实例部署。双实例验收时通过部署覆盖层注入上表配置。

**时区口径（复审 LC-01）**：compose/k8s 已统一 `TZ=Asia/Shanghai`（postgres 另配 `PGTZ`），JVM 与 DB 会话时区一致，日/月账单窗口、15 分钟需量窗口、聚合桶边界才与业务层口径对齐。自建部署（裸 VM/裸容器）必须同样设置——缺省 UTC 时账单窗口整体平移 8 小时，且 VM 部署与容器部署会对同一批遥测产出两套不同账单。可用 `APP_TIMEZONE` 覆盖默认值。同一应用访问入口支持 SSE，代理关闭响应缓冲并允许心跳流量。实例各自保存 SSE 连接，连接重建后由连接到的实例继续发送。

## 从 V73 升级

1. 在相同 PostgreSQL 或 TimescaleDB 版本的预发库演练。核对 `flyway_schema_history` 已至 V94，以及 `alert_record`、`charge_session`、`ocpp_transaction` 和 `ocpp_message_receipt` 的表量与停写预算。迁移采用 Flyway 事务内建索引，建索引会锁写。
2. 停止接入和后台写入，等已入队的遥测落库后下线旧应用。保留一致的数据库备份并验证可恢复。应用旧版写路径无法可靠处理新增唯一约束，切换时统一升级写入实例。
3. 核对重复充电会话。查询返回行时，由运营按遥测和账单确认各会话的归属与结算口径，完成受控更正后再迁移。V75 遇到重复 `charging` 会话时事务回滚并保留原行，便于核对。

   ```sql
   SELECT device_id, array_agg(id ORDER BY start_time, id) AS session_ids
   FROM charge_session
   WHERE status = 'charging'
   GROUP BY device_id
   HAVING count(*) > 1;
   ```

4. 让一台新版本实例执行受 Flyway 管理的迁移，保持接入隔离。V74 新增 `recover_reason`，按已确认优先、确认时间最早、主键最小的顺序保留一条活跃告警，其他重复行置 `recovered` 并保留 ID。V75 为 `charging` 会话创建部分唯一索引。V77 新建 `work_order_event_outbox`，旧 `work_order_event` 保持原样。核对 Flyway 成功记录、两个唯一索引有效、升级前工单仍可读。Flyway 迁移与手工 `CREATE INDEX CONCURRENTLY` 不并存：若曾按旧手册手工建过同名索引，迁移前先删除（含 `INVALID` 残留），否则 `CREATE UNIQUE INDEX IF NOT EXISTS` 会静默跳过并把失败残留当作成功。
5. 其余实例统一升级后启动。等 MQTT 订阅确认、Kafka 各消费组完成分区分配并建立起始位移后恢复接入。普通订阅和共享订阅交叠会重复分发，同一告警 topic 上的旧版 webhook 消费组也会和新版并行通知。对外接收方用告警记录 ID 幂等处理。

回退应用前先停流、停中继，记录 pending 与 parked 工单事件。部分唯一索引改变旧写路径的冲突行为。需要撤回数据变更时以停写点的备份为准，核对切换后新增数据并制定补录方案。V74 归并后，删除索引无法恢复原告警状态。V77 待发事件保留供核对与补发。

### V78–V80 业务接口升级

Flyway 保留 V78–V80 的版本记录。V78 保留既有 Webhook 渠道。V79 新建收款台账，月单保留原 ID 与状态。V80 将存量 VPP 结算来源标为 `reported`。

启用命令回执时设置 `mqtt.enabled=true` 和 `MQTT_COMMAND_ACK_ENABLED=true`。核对平台可订阅 `energy/+/command/ack`，设备凭据可发布自身 `energy/{SN}/command/ack`。使用仓库的 EMQX HTTP 授权回调时，应用提供这条设备授权规则。多实例继续使用不同的 `MQTT_CLIENT_ID_SUFFIX`。回执消费采用条件更新，重复回执不会再次推进状态。

本地联调选用隔离 broker 和专用模拟 SN。设置 `SIMULATOR_RESPOND_COMMANDS=true`、`SIMULATOR_MQTT_PUBLISH=true` 和 `SIMULATOR_COMMAND_PROXY_SNS` 后，模拟代理应答 JSON 命令。`prod` profile 不装配模拟代理。

## 运行口径

| 链路 | 当前行为 |
| --- | --- |
| 告警 | PostgreSQL 保证非空规则和设备组合至多一条 `active` 或 `ack`。创建成功才计数和推送。停报恢复在 `UPDATE` 时重查最近 30 分钟的遥测，并用状态条件防止重复恢复 |
| 充电会话 | 每设备在事务内用 advisory lock 串行扫描。部分唯一索引约束开单，按会话 ID 更新，结束时重查 2 分钟内正功率并一次写入所有费用列。费用沿用原定价与跨日清零口径 |
| 后台任务 | Redis 租约限制充电扫描、告警停报恢复、策略评估、遥测聚合刷新和操作日志清理的重叠执行。Redis 异常时继续跑，由业务约束承担正确性。租约到期和迟到实例仍可能重复执行 |
| 工单 | 工单、审计与 outbox 同事务。总线开启时中继每轮认领最多 8 行，90 秒租约，发前复验令牌并续租 30 秒。broker `acks=all` 后更新 `published_at`。总线关闭时新行直接置 `published_at`，提交后尽力推本地 SSE |
| 告警通知 | 告警 SSE 与工单 SSE 按实例订阅。告警 webhook 由共享组分配。新组无位移时从 `latest` 开始，已有位移的组恢复后续读离线积压 |
| 遥测刷新 | 遥测批次落库后向本地 SSE 发送 `telemetry.tick`。跨实例信号仅携带帧计数，经 Redis Pub/Sub 尽力发送，每实例最多约一秒一次。大屏与组态运行页有 60 秒轮询，充电监控有 30 秒轮询 |
| 模拟器让位 | 真实帧被入站缓冲接收后按 SN 记录让位，本地即刻可见。集群模式用有界队列批量刷入 Redis，标记有效期最长 10 分钟。Redis 故障时保留本地判断 |

### 缓存失效

写事务提交后清本地缓存并广播失效事件。到达的失效事件同时阻止此前在途查询写回旧值。丢失事件由后续失效或 TTL 收敛。以下是缓存配置值，实际从每项加载的时间点计算。

| 缓存 | 默认 TTL |
| --- | --- |
| 租户状态 | 5 秒 |
| 租户模块权限、告警规则、告警恢复负缓存 | 60 秒 |
| 寄存器映射、设备协议和设备存在信息 | 5 分钟，有关未知设备的负缓存 30 秒 |

寄存器或协议配置生效前接收的数据可能按旧映射解码。经确认的历史错值需要修正后重灌数据，再进行聚合与计费复算。

### 工单积压处置

用只读查询核对待发数量、最早创建时间和 parked 数量，同时检查 `event=workorder.outbox.send.failed` 与 `event=workorder.outbox.ack.stale`。失败按 `2^attempts` 分钟退避，上限 60 分钟。达到 20 次且租约已到期后进入 parked。修复 broker 或配置后，按经批准的行 ID 重放，匹配 `publish_state='parked' AND published_at IS NULL`，重置状态、次数、退避时间和令牌。已有积压在总线关闭期间保留，恢复总线后继续处理。工单消费者把事件当作列表刷新信号，重复和乱序均可收敛。

```sql
SELECT publish_state, count(*), min(create_time) AS oldest
FROM work_order_event_outbox
WHERE published_at IS NULL
GROUP BY publish_state;
```

## 预发验收

用两台应用、隔离的测试 topic、两份 SSE 连接和可记收件 ID 的 webhook 接收器。各阶段保留 broker 位移、数据库查询与应用日志。

1. 两台 MQTT 客户端稳定在线后，按唯一的 `(device_sn, metric, time)` 发送有编号的测试帧。平稳窗口内每条落库一次。停止一台后等待重新分配，再发送新批次并确认存活实例落库。已经进入旧实例内存缓冲的帧单独记录丢失窗口。
2. 用并发命中同一规则验证恰一条活跃告警。记录两个 SSE 接收结果和一条 webhook 收件 ID。恢复后同一设备可再次产生告警。重启或重平衡后按告警 ID 审核重复和缺收。
3. 暂停 broker 后创建工单，确认业务、审计与待发 outbox 都提交。恢复连接后确认测试行获 broker 确认并写入 `published_at`，两台实例的 SSE 可触发列表刷新。杀停中继后按已确认与未确认集合核对，允许重复投递。
4. 在实例 A 修改设备或寄存器映射，用实例 B 的随后上报、缓存和 SSE 验证失效与刷新。模拟 Redis 信号中断，核对 TTL 与页面轮询收敛。
5. 以受监控的负载压测观察 MQTT 重连、Kafka 消费滞后、遥测队列丢弃、PostgreSQL 连接与锁等待、outbox 最旧待发年龄。数据库连接池按副本数累加，Redis 和 Kafka 容量也按实际吞吐验收。

## 残余限制

> 2026-11-25 批次：TECH-DEBT 登记的 5 处双实例竞态已逐一收口（下表标「已收口」项均有并发回归测试与部署门禁守护）。

- **已收口**｜策略评估指纹唯一性：V88 加 `input_fingerprint` 列 + 部分唯一索引，`insertIdempotent` 用 `ON CONFLICT DO NOTHING`——双实例同输入评估仅一条落库（`StrategyFingerprintRaceIT` 双线程 barrier 验证）。
- **已收口**｜充电结算 / 告警恢复的语句快照窗口：`ChargeSettlementSnapshotIT` 实证旧实现在等行锁期间提交新帧会误结算（updated=1，资损）。修复为拿行锁后用**独立连接新快照**复查最近帧（`ChargeSessionService.finish` / `AlertTimeoutRecoveryJob.deviceReportedRecently`），看到新帧即跳过——堵住 READ COMMITTED 的 EPQ 不重查 `NOT EXISTS` 子查询的窗口。查询异常按"有新帧"保守跳过（宁可下轮再算，不在证据不明时结算）。
- **已收口**｜Outbox 暂停后旧持有者发送：续租窗口 30s→60s + 发送前 `assertLeaseValid` 原子复验（令牌+租约+未发布），租约过期或令牌被接管即放弃发送，由他实例按 at-least-once 续投（`WorkOrderOutboxRelayTest` + `OutboxRelayIT` 验证）。
- **已收口**｜模拟器 MQTT 回环自让位：模拟器发布帧带 `_src=sim`，入站处理器据此走 `reportFromSimulator` 源，不给自己写 600s 让位标记（`TelemetryInboundHandlerTest` 正反双例验证）。
- **仍为架构边界（非竞态）**｜MQTT QoS1 重投与 Kafka 超时后直写的晚到副本可能重复落库：协议级事件身份是端到端去重的前提，at-least-once 已声明。Outbox 持久化边界到 Kafka 确认后的崩溃窗口；broker 耐久性取决于复制因子和 `min.insync.replicas`；告警 webhook 尽力通知可失败/重复。
- **仍为单点**｜单节点 PostgreSQL、Redis、Kafka 是基础设施单点，横向扩展需按 PLAN 启动条件拆库。IEC104 多入口会话序号状态要求单一 MQTT 入口实例（该组合不在双实例放行范围，见 §7）。

### OCPP 双实例边界（V94）

- OCPP WebSocket 长连接没有共享订阅语义；`OcppSessionRegistry` 只持有本实例连接。远程命令需由持有连接的实例发出，当前跨实例命令路由未验收。
- V94 已给 `charge_session.ocpp_transaction_id` 建唯一部分索引，并用应用层事务、行锁和回执幂等收敛重放。数据库兜底不替代连接亲和。
- `OcppBillingCompensationJob` 在多实例下可能并发扫描同一未入账事务；行锁与唯一索引保证最终一条会话，但重复扫描会增加连接压力。生产多实例前应确认调度租约或按实例分片。
