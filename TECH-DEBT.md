# 技术债账本

> PLAN 纪律：每期结束更新本文件，标注已还 / 新增 / 延期项。
> 更新时间：2026-11-02（死代码清理批次）

## 本期已还

| 债 | 来源 | 还法 |
|---|---|---|
| Dashboard 24h 曲线对原表整窗聚合 | M1 现状盘点 | `hourlyAgg` 路由到 `hourly_telemetry_agg` 聚合层（da22154） |
| Modbus 解码器无 CRC 校验、伪造空 SN | M2.1 代码盘点 | `ModbusRtuCodec`：CRC-16 前置 + DeviceContext 供身份（c5b6585） |
| 旧协议 SPI「有接口无链路」（dispatcher 无人调用） | M2.1 代码盘点 | 入站链路真实接入 `ProtocolRegistry` 路由；旧链路保留待清理（c5b6585） |
| 旧 `ProtocolDispatcher` 死代码 | M2 批次记录（零引用确认后删除） | 补强批次删除（ProtocolSpiIT 历史对比使命完成） |
| 旧 `ProtocolDecoder` 实现类（MqttProtocolDecoder/ModbusProtocolDecoder）+ `ProtocolDecoder` 接口 | 本期已还 | 死代码清理批次（2026-11-02）：生产链路走 `ProtocolRegistry`→`ProtocolCodec`（TelemetryInboundHandler.java:79-92），旧 Decoder 仅被自测试引用，连同 MqttProtocolDecoderTest、ProtocolSpiIT 对比用例一并删除；`TelemetryFrame` 仍被 iot/protocol 新 Codec 复用故保留 |
| `DeviceShadowService`（iot/shadow/）+ `OtaService`（iot/ota/，含 Firmware/OtaTask/OtaTaskDevice 及三 Mapper） | 本期已还 | 死代码清理批次（2026-11-02）：全仓 grep 仅 DeviceLifecycleIT 自测试引用、无 Controller/调度器调用方；四张空表（device_shadow/firmware/ota_task/ota_task_device，count=0 已实测）由 V16 DROP；DeviceLifecycleIT 保留 API-Key 用例 |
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
| DeviceProtocolCache 与 TelemetryBuffer 两套 SN 缓存并存 | 职责不同（正缓存供路由 / 负缓存防打库），合并反而耦合 | 设备身份服务统一时合并 |
| 物模型前端可视化编辑器未做 | 后端 API/版本化/校验已闭环，编辑器属 UI 增值项 | 厂商接入真实物模型需求出现时 |

### M4 批次新增（2026-10-31）

| 债 | 为什么现在欠 | 触发条件 |
|---|---|---|
| RLS 会话变量未按请求注入（应用层过滤已闭环，RLS 是兜底层） | 单体+池化连接下按请求 SET 有性能成本，应用层三验证面已闭环 | 多应用实例/独立查询服务接入库时启用 AOP 事务级 set_config |
| 前端 19 页文案未全量迁 i18n | 2026-11-01 前端整体重写（PLAN-FRONTEND-REWRITE.md）仍保持中文硬编码，i18n 顺延 | 新页面直接用 t()；老页面触碰时迁 |
| 前端图标全量注册（main.ts 全量 import icons） | 图标经全局注册供动态 component :is 使用（菜单/StatCard），按需 import 牵涉动态渲染 | vendor 体积成为关注指标时（element-plus 包另算，当前 963KB gzip 295KB） |
| 物模型编辑器为 JSON textarea + 行编辑表格 | 结构化 Schema Form 属增值 UI，接口链路已闭环 | 真实厂商批量录入物模型时 |
| ML/RL 策略仅预留 strategy_type 字段 | PLAN 风险表：冷启动数据不足 | 遥测数据积累 ≥3 个月 |
| Seata/分布式事务未引入 | 单库 @Transactional 即全局事务 | 拆库拆服务时 |

### 补强批次新增（2026-11-01，蜂群复审落地批次）

| 债 | 为什么现在欠 | 触发条件 |
|---|---|---|
| 模块循环依赖（device→billing→revenue→dashboard→device）已冻结非已解 | ArchUnit FreezingArchRule 冻结存量环（快照见 archunit-store），新增环直接挂测试；解环需抽公共接口/事件化，改动面跨 4 模块 | 下一期模块边界重构，逐边收敛后从冻结账本删除 |
| ~~`resolveSnapshot` 补算历史日期口径偏差~~ **已还（2026-11-02 账单溯源）**：改为「账期日生效方案 → 该方案快照」，同时修复同根因的「旧方案已快照后新方案永不生效」；已快照方案禁止改价/删除（code=409），改价只能新建方案设生效日（TariffSnapshotResolutionIT） | — | — |
| demand（两部制）模式日账单生成直接抛 BusinessException | 需量计费口径（合同最大需量 vs 实际最大需量、需量电价周期）未经业务确认 | 接入两部制计费站点前 |
| 阶梯（stepped）日账单服务费/其他费用项恒为 0 | 组合计费规则未经业务确认 | 组合计费需求出现时 |
| ThresholdNode 规则缓存 TTL 60s，规则变更后最长 1 分钟内用旧规则 | 规则变更频率极低，每次查库在告警高频路径上不值 | 规则变更需要即时生效时（改为写时失效） |
| TelemetryBuffer 失败重投只尝试一次且排到队尾（非队首），队列满时该批丢弃计数 | QoS0 遥测容忍单批丢失，队首重投会放大积压延迟 | 出现真实丢数告警或对接 QoS1 时 |
| 心跳节流 10s 粒度，设备状态机最快 10s 才落一次心跳写 | 高频心跳写库纯浪费，10s 已满足离线判定（扫描阈值 60s） | 设备在线率需要秒级精度时 |
| VppDispatch 月度查询全表捞后在内存过滤月份 | 签约数据量小（运营侧人工录入），SQL 层过滤收益为零 | 签约量上千后改 SQL 条件 |
| mqtt clientId 多实例互踢未处理（已留 `mqtt.client-id-suffix` 缝） | 单节点部署（ADR-005），多实例才会触发 EMQX 踢线 | 扩多实例时每实例配独立 suffix + 定时任务上 leader 锁 |
| V13 唯一索引建索引语句未用 CONCURRENTLY | dev 库表空无锁风险；生产执行需按 platform-ops 清单改 CONCURRENTLY | 生产环境执行 V13 前 |
| 账单任务 >15min 无心跳，stale 接管存在双执行窗口 | 终态回写已加 lock_version CAS 护栏（状态一致性与假终态已堵）；真双执行需"任务实跑 >15min + 恰有并发触发"同时发生，且下游 bill_daily/revenue/bill_monthly 唯一约束兜底金额不重复 | 出现真实 >15min 账单任务后（executor 加周期 touch update_time） |
| billVersion 分配为无锁 read-max+1，并发"费率变更重算"会撞 jobId（重算请求静默短路） | 重算是人工低频操作，撞键方收到"并发触发"语义 | 重算入口并发化或加站点级 advisory lock 时 |
| 月账单调度失败无自动重跑（cron 每月 1 日 01:00 一次；assertDailyCoverage 拒绝后需人工补触发） | 日账单调度次日本身会重跑补齐，月账单挂一枪 | 月任务失败告警接出 / 调度加次日重试 |
| 当月 1 号生成当月月账单覆盖约束退化为零（1 天数据也通过） | requiredEnd=today-1 在月初为上月末，合法但覆盖区间未落字段，前端无从感知只覆盖 1 天 | BillMonthly 增加覆盖区间字段或状态标注 |
| 无设备 ts 的遥测帧批写失败重投后时间戳平移为重试成功时刻 | 需先发生批写失败才触发；跨自然日边界的帧会进错日窗口 | 计费口径发现 importKwh 逐时偏差时（帧入队时固化 ts） |
| BillingJobService 只 catch Exception，Error（OOM 等）终态不回写 | Error 后进程通常已不可信，靠 15min stale 接管收敛 | 出现真实 Error 残留时改 catch Throwable + ExceptionUnwrapper |
| TelemetryBuffer.flush 与账单长任务共池（4 线程），极端重叠时 flush 被挤出靠 20k 队列吸收 | 每月 1 日 00:30/01:00 双账单任务 + 两个 5min fixedRate 恰好同时才占满 | 高频遥测场景给 flush 配独立单线程调度器 |
| ArchUnit 切片只到一级包（模块内子包互环不监控）；账本锚定行号，环内文件重构需先预期 refreeze | 一级包已覆盖本期全部已知环；refreeze 有显式流程（-Darchunit.freeze.refreeze=true） | 模块内子包开始出现互环苗头时升级切片粒度 |
| 多租户归属校验专项：TariffSchemeService 与 DeviceLifecycleService.scrap/DeviceCommandService 按裸 id 操作无租户校验；ThingModel tenantId 硬编码 1L；publish 不校验产品存在 | 单租户（白标）阶段无现实危害（安全复审 P2-2 评定）；上线多租户前必须收口 | 多租户/多应用实例上线前专项 |
| 租户模块裁剪服务端校验为路径规则表（`common/config/ModuleAccessRules`），未命中规则的新接口默认公共放行；模块停用经 60s 进程内缓存生效（`energy.tenant-module.cache-ttl-seconds`） | 2026-11-02 起后端已拦截未开通模块的专属接口（返回业务码 403），共用接口按 anyOf 放行；规则须随新增接口对照前端调用方补齐 | 接口数量继续增长时改为 Controller 注解声明模块（编译期可见），并加「所有 /api 映射均已归类」的启动校验 |
| /api/device-auth/verify 匿名无限流 | 密钥空间 62^32 暴力破解不可行，属防御纵深；登录口已有 LoginRateLimiter | verify 暴露公网且有监控告警需求时复用 LoginRateLimiter |
| Spring Boot 3.3.5→3.5.14+ 整体升级 | 3.3 线 2025-06 EOL；Framework 6.1 半数 CVE 命中在 6.1 线无 OSS 补丁（a847eca 已用 property 覆盖压住 Tomcat/Jackson/PG 驱动，剩余命中在本项目场景不可触发） | 下次计划内大版本升级（升完核对 Jackson 托管 ≥2.21.8） |
| POI 4.1.2（EasyExcel 传递）命中 CVE-2025-31672 | 仅服务端导出 xlsx（不解析不可信文件），解析型漏洞不可触发 | **加 Excel 导入功能前必须先升 POI ≥5.4 或换 EasyExcel 4.x/FastExcel** |
| Knife4j 4.5.0 UI webjar（axios/DOMPurify）有洞 | prod 已禁 springdoc/knife4j，文档页不对外 | 中期迁 springdoc 原生 UI（knife4j-openapi3 4.5.0 后无后续版本） |
| 依赖 CVE 扫描为一次性人工审计（OSV 批查） | 无 CI 内自动化扫描（NVD 全量镜像在网络受限环境不稳定） | CI 接入 OWASP dependency-check 或定期（季度）重跑人工审计 |
| Wave C 复审 P2 汇总：chargingPower AVG×1h 隐含"读数覆盖整小时"假设，桩中途停报时段会高估（与宁可少计方向相反）；月均折算用当前月 lengthOfMonth，记录跨月时系数混月；缺日补跑把无遥测日生成 0 电量账单仅 log.warn（设备故障月账单静默偏低，建议暴露到响应）；费率重算日账单后 revenue_daily 不联动重算（composition 服务费与电费口径可能脱节，运营需手动 runDailyRevenue version+1）；月账单补跑整月 31 天单事务长事务窗口偏大；DispatchOptimizer javadoc 与退化计划行为不符 | Wave C 异构复审（group/review）逐项评定 dev 量级可接受，金额差异已在 docs/reconciliation-wave-c.sql 可视化，随卡点 1 签字一并确认 | 对应场景真实出现 / 上生产前专项 |
| 告警责任链 ThresholdNode 同 metric 多条规则命中第一条即中断，且 rulesFor 的 selectList 无 ORDER BY（顺序取决于 PG 物理行序）；旧 AlertEvaluator 是逐条全触发，语义不一致 | V14 种子的全局 temperature>45 规则会遮蔽设备/站点级精细规则（精细规则可能永远不触发）；dev 现阶段规则少无现实伤害，TelemetryAlertFlowIT 已用独占指标隔离（53212c0） | 上线前必须定产品语义：逐规则全触发+各自去重，或确定性排序（specificity > severity > id） |
| 物模型编辑器复审 P2-3/P3 汇总：JSON 视图编辑不更新"草稿有未发布修改"标记（输入只改编辑器内部 jsonText，dirty 判定经防抖 emit 或 ref 读内部状态可修）；解析失败行号依赖 V8 position 消息（新 V8 显示"第 ? 行"）；载入历史版本 raw JSON 时 dirty 字符串比较可能误标；force 复选框不随弹窗重开重置；只读快照切模式仍会 flush emit（不落库无害） | 物模型前端异构复审（group/review）评定不阻断发布；P1-1/P2-2/P2-4/P2-5 已在 063c43d 修复 | 编辑器下次迭代 / 用户反馈误导时优先修 P2-3 |

## 延期（YAGNI 显式推迟，非遗忘）

### 死代码清理批次保留项（2026-11-02，明确不删只登记）

| 项 | 保留原因 | 决策时点 |
|---|---|---|
| manual_meter 全链路（BillingController /manual-meter + ManualMeterService/ManualMeter/Mapper） | Controller javadoc 曾声称"人工电量直接参与计费"，但计费引擎（TelemetryTariffComputeServiceImpl）只从 device_telemetry 的 importKwh 聚合电量，不读 manual_meter，javadoc 已改为如实描述"当前不参与计费"。接计费属金额口径变更（卡点 1），是否接线（人工抄表并入账单）还是整链路删除，须 Wave C 业务对账后决定，清理批次不擅自取舍 | Wave C 业务对账 |
| mobile/ 目录（前端移动端 App 壳） | 部分 API 指向不存在的后端接口，属纯壳；但整 App 删除超出本次清理范围（涉及前端工程与产品决策），整目录登记待定 | 移动端专项评估 |
| MQTT 设备鉴权依赖 broker ACL（应用层无法校验） | 后端是 EMQX 唯一订阅端，入站消息只带 topic+payload，拿不到发布设备的连接身份（username/clientId 在 broker 连接态）；未配 ACL 时越权设备可伪造他机 SN 遥测。已在 MqttConfig javadoc 如实注明，HTTP 链路（device_api_key）已校验不受影响 | 平台侧已还（2026-11-02）：`/api/device-auth/emqx/authn|authz` 回调实现 Key↔SN 绑定与按 SN 的发布/订阅授权。剩余：部署 EMQX 时加载 `deploy/emqx/emqx-auth.hocon`（或 Dashboard 手工配同参数），并为平台订阅连接设置 MQTT_USERNAME/MQTT_PASSWORD |
| RLS 策略已摘除（V17） | V8 的 app.current_site_id 会话变量全库从未设置，策略从未过滤过任何行，属虚假安全感；多租户隔离实际由应用层 TenantContext 承担（fail-closed）。site_id 列/触发器/索引保留 | 若未来要数据库层隔离：先设计会话变量协议（TenantContext 是站点集合，单值变量对不上）再重建 |

| 项 | 推迟理由 |
|---|---|
| Redis 聚合结果缓存（PLAN M1.2 可选） | 聚合层查询实测 4ms，缓存零收益 |
| 冷数据 S3/Parquet 分层（PLAN M1.1） | 演示量级无意义；生产千万行级再上 |
| 千万行生产基准 timescale-benchmark.py | 需真实 TimescaleDB 环境，本机 Zonky 无法验证压缩 |
| 登录 50 并发 P95 贴线 200ms | BCrypt cost-10 是安全要求；干净机器复测后再定优化项 |
