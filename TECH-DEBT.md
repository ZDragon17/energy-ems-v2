# 技术债账本

> PLAN 纪律：每期结束更新本文件，标注已还 / 新增 / 延期项。
> 更新时间：2026-11-01（蜂群复审补强批次）

## 本期已还

| 债 | 来源 | 还法 |
|---|---|---|
| Dashboard 24h 曲线对原表整窗聚合 | M1 现状盘点 | `hourlyAgg` 路由到 `hourly_telemetry_agg` 聚合层（da22154） |
| Modbus 解码器无 CRC 校验、伪造空 SN | M2.1 代码盘点 | `ModbusRtuCodec`：CRC-16 前置 + DeviceContext 供身份（c5b6585） |
| 旧协议 SPI「有接口无链路」（dispatcher 无人调用） | M2.1 代码盘点 | 入站链路真实接入 `ProtocolRegistry` 路由；旧链路保留待清理（c5b6585） |
| 聚合层最近一小时曲线空/旧（注释承诺未实现） | 补强批次 | `hourlyAgg` 刷新盲区原表直查覆盖（staleBoundary 起 2 桶） |
| BillScheduleService 绕过幂等引擎 | M4 批次记录 | 调度统一切 `BillingJobService`（runDailyBill/runMonthlyBill），调度即留痕可审计（BillingScheduleIT 实证） |
| 下行命令直连 MqttOutboundGateway 未走 Codec.encode | M2 批次记录 | DeviceCommandService/OtaService 统一 encode 链路，Modbus 下行得合法 CRC 帧（DeviceCommandFlowIT） |
| 旧 `ProtocolDispatcher` 死代码 | M2 批次记录（零引用确认后删除） | 补强批次删除（ProtocolSpiIT 历史对比使命完成） |
| ModbusRtuCodec 寄存器映射为占位表 | M2 批次记录 | thing_register_map 配置化映射驱动解码/编码（M2.2，ThingModelIT 实证映射指标名+缩放生效） |
| **bill_item.detail_json JSONB 插入必炸（运行时账单明细从未落成）** | BillingScheduleIT 真实调度暴露 | V11 列型 TEXT（pgjdbc String 兼容），调度→生成→明细落库全链路通 |
| **无注解端点全量匿名放行（P0）** | PERF-RESULTS 附注引出 | SaInterceptor 传 auth 函数强制全量 checkLogin（de1ee85）+ AnonymousAccessIT 防回归 |
| 收益装配 findSnsByCategory N+1 | 同行审查 | 单条 JOIN SQL（51b3957，上期尾巴本期入库） |

## 本期新增（有意为之，非疏漏）

| 债 | 为什么现在欠 | 触发条件 |
|---|---|---|
| 旧 `ProtocolDecoder` 实现类（MqttProtocolDecoder/ModbusProtocolDecoder）仍保留 | ProtocolSpiIT 新旧解码一致性对比仍在引用 | ProtocolSpiIT 稳定跑 2 个里程碑后随对比用例一起退役 |
| DeviceProtocolCache 与 TelemetryBuffer 两套 SN 缓存并存 | 职责不同（正缓存供路由 / 负缓存防打库），合并反而耦合 | 设备身份服务统一时合并 |
| 物模型前端可视化编辑器未做 | 后端 API/版本化/校验已闭环，编辑器属 UI 增值项 | 厂商接入真实物模型需求出现时 |

### M4 批次新增（2026-10-31）

| 债 | 为什么现在欠 | 触发条件 |
|---|---|---|
| RLS 会话变量未按请求注入（应用层过滤已闭环，RLS 是兜底层） | 单体+池化连接下按请求 SET 有性能成本，应用层三验证面已闭环 | 多应用实例/独立查询服务接入库时启用 AOP 事务级 set_config |
| 前端 19 页文案未全量迁 i18n | 一次性迁移 diff 巨大且无业务收益，随功能迭代逐页迁 | 新页面直接用 t()；老页面触碰时迁 |
| 前端图标全量注册（vendor chunk ~300KB 的一部分） | 模板按需改显式 import 牵涉全部 19 页 | vendor 体积成为关注指标时 |
| 物模型编辑器为 JSON textarea + 行编辑表格 | 结构化 Schema Form 属增值 UI，接口链路已闭环 | 真实厂商批量录入物模型时 |
| ML/RL 策略仅预留 strategy_type 字段 | PLAN 风险表：冷启动数据不足 | 遥测数据积累 ≥3 个月 |
| Seata/分布式事务未引入 | 单库 @Transactional 即全局事务 | 拆库拆服务时 |

### 补强批次新增（2026-11-01，蜂群复审落地批次）

| 债 | 为什么现在欠 | 触发条件 |
|---|---|---|
| 模块循环依赖（device→billing→revenue→dashboard→device）已冻结非已解 | ArchUnit FreezingArchRule 冻结存量环（快照见 archunit-store），新增环直接挂测试；解环需抽公共接口/事件化，改动面跨 4 模块 | 下一期模块边界重构，逐边收敛后从冻结账本删除 |
| `resolveSnapshot(siteId, onDate)` 补算历史日期时若 scheme 当日无生效记录，会快照"当前生效版本"（回溯口径偏差） | 精确历史时点查询需 scheme 全版本快照表，现库只有 effective_date 单维度 | 发现真实回溯补算错账案例时 |
| demand（两部制）模式日账单生成直接抛 BusinessException | 需量计费口径（合同最大需量 vs 实际最大需量、需量电价周期）未经业务确认 | 接入两部制计费站点前 |
| 阶梯（stepped）日账单服务费/其他费用项恒为 0 | 组合计费规则未经业务确认 | 组合计费需求出现时 |
| ThresholdNode 规则缓存 TTL 60s，规则变更后最长 1 分钟内用旧规则 | 规则变更频率极低，每次查库在告警高频路径上不值 | 规则变更需要即时生效时（改为写时失效） |
| TelemetryBuffer 失败重投只尝试一次且排到队尾（非队首），队列满时该批丢弃计数 | QoS0 遥测容忍单批丢失，队首重投会放大积压延迟 | 出现真实丢数告警或对接 QoS1 时 |
| 心跳节流 10s 粒度，设备状态机最快 10s 才落一次心跳写 | 高频心跳写库纯浪费，10s 已满足离线判定（扫描阈值 60s） | 设备在线率需要秒级精度时 |
| VppDispatch 月度查询全表捞后在内存过滤月份 | 签约数据量小（运营侧人工录入），SQL 层过滤收益为零 | 签约量上千后改 SQL 条件 |
| mqtt clientId 多实例互踢未处理（已留 `mqtt.client-id-suffix` 缝） | 单节点部署（ADR-005），多实例才会触发 EMQX 踢线 | 扩多实例时每实例配独立 suffix + 定时任务上 leader 锁 |
| V13 唯一索引建索引语句未用 CONCURRENTLY | dev 库表空无锁风险；生产执行需按 platform-ops 清单改 CONCURRENTLY | 生产环境执行 V13 前 |

## 延期（YAGNI 显式推迟，非遗忘）

| 项 | 推迟理由 |
|---|---|
| Redis 聚合结果缓存（PLAN M1.2 可选） | 聚合层查询实测 4ms，缓存零收益 |
| 冷数据 S3/Parquet 分层（PLAN M1.1） | 演示量级无意义；生产千万行级再上 |
| 千万行生产基准 timescale-benchmark.py | 需真实 TimescaleDB 环境，本机 Zonky 无法验证压缩 |
| 登录 50 并发 P95 贴线 200ms | BCrypt cost-10 是安全要求；干净机器复测后再定优化项 |
