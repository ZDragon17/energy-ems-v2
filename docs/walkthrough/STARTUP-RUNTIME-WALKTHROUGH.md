# 第 12 站 · 系统启动与运行时骨架

> 走查日期 2026-11-17 · 分支 `codex/system-closure-20261106` · 源码调查（只读 agent 全量梳理）+ 切片实证，本轮不改生产代码。
> 回答的问题：这个 Spring Boot 后端怎么"站起来"？某个依赖缺席/不可用时，什么还能工作、什么悄悄降级、什么干脆起不来？

## 1. 启动链（按发生顺序）

```
EmsApplication.main
 → Spring 容器刷新
    → Flyway 迁移（启动依赖：迁移不过 = 起不来）
    → Bean 创建（大量 @ConditionalOnProperty 功能旗标）
    → ModuleCoverageValidator：全部 /api 映射必须已登记模块规则，否则 fail-fast
 → ApplicationRunner
    → TimescaleContinuousAggInitializer：再查一次 DB，Timescale 可用才初始化连续聚合
 → @Scheduled 任务开始轮转（模拟器、聚合刷新、账单、策略评估…）
```

要点：

1. **Flyway 是硬门槛。** `spring.flyway` 走标准 autoconfiguration，迁移失败（比如数据库不存在、脚本冲突）= 整个上下文失败。实证：`ComputedPointWalkthroughIT.wrongDatabasePreventsFlywaySliceStartupWithoutStoppingAnyService` 用 ApplicationContextRunner 起一个只含 DataSource+Flyway 的切片，指向不存在的库——启动失败，根因链是 FlywayException ← SQLException SQLState=3D000。
2. **fail-fast 是有意设计。** `ModuleCoverageValidator` 启动时遍历所有 `/api` RequestMapping，逐个断言 `ModuleAccessRules` 已登记模块归属。新增接口忘了登记 = 启动直接报错，而不是"这个接口没有模块门也能跑"。这是防"新接口裸奔"的机制闸。
3. **普通 PG vs Timescale 不是同一条路。** `V5__timescale_or_partition.sql` 在迁移时探测 `pg_extension`：有 Timescale 就建扩展/hypertable，否则退回普通物化视图。迁移本身不 fallback：**有扩展但权限不足会让迁移失败**（不是"悄悄用普通 PG"）。连续聚合不是 V5 建的，而是 `TimescaleContinuousAggInitializer`（ApplicationRunner）在启动后创建。测试环境走普通 PG 物化视图分支。
4. **多环境端口约定**：dev 8081（application-dev.yml，读 .env）、prod 8080、docker-compose 覆盖 8082。部署链的 nginx/API 回调配置见第 13 站的部署边界。

## 2. 功能旗标：三种截然不同的"关闭"

这是本站最重要的机制认知——**同样一句 `xxx.enabled=false`，背后是三种不同的架构选择**：

| 旗标 | 关闭后 | 语义 | 实证 |
|---|---|---|---|
| `energy.simulator.enabled` | 无 telemetrySimulator bean | bean 缺席（IOC 层面消失） | containsBean=false |
| `energy.bus.enabled` | 无 telemetryBusConfig/Publisher/Consumer、告警/工单事件生产者消费者、telemetryProducerFactory/telemetryKafkaTemplate bean | 整条消息链 bean 缺席（Boot 的 KafkaAutoConfiguration 独立于该旗标，仍可能注册通用 `kafkaTemplate`，本测试未断言） | containsBean=false（仅 7 个具名 bean，不含 kafkaTemplate） |
| `mqtt.enabled` | 无 mqttConfig/mqttOutboundGateway/mqttCommandTransmitter/mqttConnectivityMonitor 及工厂/channel/adapter | bean 缺席，**但 TelemetryInboundHandler 仍在**——MQTT 关闭不等于所有接入辅助 bean 缺席 | containsBean=true（handler） |
| `energy.billing.schedule-enabled` | bean 保留，方法内部 return | 运行时跳过（调度线程仍活着） | ReflectionTestUtils 断言字段 |
| `energy.strategy.eval-enabled` | bean 保留，方法内跳过；execute-enabled 同 | 运行时跳过 | 源码 + 配置 |
| 聚合刷新 | **没有旗标。** @Scheduled fixedRate 5min/initialDelay 60s，无条件注册 | 只能 mock bean 或占住调度 | 见下 |

三条经验：

- **排查"为什么这功能没跑"时，先分清是哪一层**：bean 缺席（依赖注入失败会暴露）vs bean 在但跳过（表面正常、内部静默）vs 没 bean 也没旗标（永远在跑）。三类症状完全不同。
- `TelemetryAggRefreshService` 这类"无开关无条件"的调度是测试的隐形对手：测试里必须 `@MockBean` 掉它，否则 60 秒后它开始刷物化视图，跟测试自己的显式 `refresh_telemetry_aggs()` 竞争。**不能赌"测试会在 60 秒内跑完"**。
- 离线扫描/命令扫描等后台任务在隔离 DB 上仍会写状态——集成测试必须关模拟器/总线/MQTT/账单/策略，否则 fixture 数据会被后台任务污染。

## 3. Redis 与 Kafka：降级语义的边界

- **Redis（Sa-Token 会话，无条件依赖）**：`AuthServiceImpl.doLogin` 在 `StpUtil.login` 之后用 `storeSession` 写 session（`AuthServiceImpl.java:104-111`），Redis 全断时登录会在这里失败；`LoginRateLimiter` 的 fail-open 只覆盖限流计数，不覆盖会话写入。`TelemetryService` 写的是 `device:state` 实时状态缓存，写失败被断路器/异常吞掉并计 `redisStateDegraded` 指标，丢的是实时状态缓存（设备命令结果落 `device_command_log`，不在 Redis）；`DeviceInstanceService` 状态读**没有**局部 fallback。**本轮只做静态证据，未做真实断连实验**——结论止于源码，不外推启动 Ready 性。
- **Kafka（energy.bus.enabled=false 时生产 bean 缺席）**：注意 Spring Boot 的 Kafka autoconfiguration 是独立的——"我们的 bus bean 都没了"不等于"Kafka 基础设施都没了"。消息链语义：发送失败有 fallback 直报，**消费失败转内存死信不保证端到端**（无 outbox/重投）。

## 4. 测试环境的启动形态

`AbstractIT` = Zonky 嵌入 PG + 本机 Redis（DB15 由各 IT 类的 `@SpringBootTest` properties 指定，如 `ComputedPointWalkthroughIT` 的 `spring.data.redis.database=15`），全量真实迁移跑完（`flyway.info().pending()` 为空），关闭 simulator/bus/mqtt/billing/strategy/command 扫描。这意味着：**集成测试验证的是"真实启动链 + 关闭外部依赖"的形态**，与生产形态的差异就在那些旗标和 Timescale 上。本站新增的启动切片（ApplicationContextRunner）是刻意缩小的容器，用来把"Flyway 失败"从整个应用的失败里孤立出来证明。

## 5. 实证清单

| # | 实验（均在 ComputedPointWalkthroughIT） | 结论 |
|---|---|---|
| 9 | bootMigratesDatabaseAndFeatureFlagsHaveDifferentBeanSemantics | 迁移完成无 pending；7 个 bus/mqtt/simulator bean 缺席；telemetryInboundHandler 在场；billing bean 在场且开关字段=false |
| 10 | wrongDatabasePreventsFlywaySliceStartup | 切片启动失败根因 = FlywayException ← SQLState 3D000，证明迁移是硬门槛 |

## 6. 边界与本轮不做的事

- 未做真实 Redis 断连、真实 Kafka、真实 Timescale、多实例实验（只读源码证据，上文已标注）。
- 部署链（Dockerfile/compose/nginx/CI）的缺口见第 13 站（均只做静态核对）。
