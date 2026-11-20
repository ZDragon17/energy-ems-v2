# 技术债账本

> PLAN 纪律：每期结束更新本文件，标注已还 / 新增 / 延期项。
> 更新时间：2026-11-03（平台级未完成迁移批次：可观测 / 多租户收口 / 时序实证 / AI 闭环）

## 本期已还

| 债 | 来源 | 还法 |
|---|---|---|
| 告警责任链命中即停，但 rulesFor 无 ORDER BY（顺序取决于 PG 物理行序，全局规则可能遮蔽精细规则） | 技术债账本（53212c0 登记） | 确定性排序 `AlertRule.MATCH_ORDER`：站点规则 > 「全部站点」兜底 > 画板拖拽 sort > id 倒序，阈值节点 / 列表接口 / 告警规则画板三处同源；ThresholdNodeTest 5 例 + TelemetryAlertFlowIT 站点优先用例（2026-11-03，未提交） |
| 多租户归属校验专项：TariffSchemeService 与 DeviceLifecycleService.scrap/DeviceCommandService 按裸 id 操作无租户校验；ThingModel tenantId 硬编码 1L；publish 不校验产品存在 | 11-02 安全复审 P2-2 登记 | 服务层守卫收口（2026-11-03）：TariffSchemeService listBySite/getById/create/update（改挂站点校验新站点）/currentScheme 加 assertSiteVisible；AlertRuleService update/delete 加 assertOwnedByCurrentTenant（跨租户 404 不泄露存在性）+ list 按 tenant_id 过滤与可见站点裁剪（保留 siteId=null 租户兜底规则；无站点绑定账号 fail-closed 只见兜底规则——11-03 复审 P1-1 修正，AlertRecordService 无站点分支同步改 `IN (-1)`，`EmptySiteScopeIT` 防回归；AlertRecordService 列表按 tenant_id 过滤、ack/recover 他租户记录按 404——无站点记录 `assertSiteVisible(null)` 不设防，租户校验是其唯一护栏（11-03 异构复审 Kimi K3 补，`AlertRecordTenantIT`））；DeviceInstanceService getById 加守卫、delete 走 getById；ThingModelService tenantId 1L 改 currentTenantId()（上下文缺失回退 1L）。DeviceLifecycleService/DeviceCommandService 经自查已自带守卫（账本过时） |
| 租户模块裁剪服务端校验：`ModuleAccessRules` 未命中规则的新接口默认公共放行；「所有 /api 映射均已归类」启动校验未实现 | 11-02 登记（本表下行 67 行） | 模块规则收口（2026-11-03）：`ModuleAccessRules` 整体重写（pub() 显式公共登记、设备写→admin/读→pub、遥测公共规则置于写规则之前防吞、device-auth keys→admin、白标 public、isCovered()）；`ModuleCoverageValidator` 启动期 fail-fast 遍历 RequestMappingHandlerMapping 全部 /api 端点逐一断言，未登记即 IllegalStateException（@Qualifier("requestMappingHandlerMapping") 消除 controllerEndpointHandlerMapping 二义性）。真实角色缺口 POST /api/ai/insight 补 @SaCheckRole（OR）、ack/recover 补 @OpLog 审计；11-03 复审补登记：策略评估历史 `/api/devices/*/strategy/**` 归 storage/evcs（原落入设备读公共兜底）、`/api/system/users/me/menus` 公共（原随 /api/system/** 归 admin，关 admin 模块即菜单裁剪失效）；62 写端点 9 无注解中其余 4 处为刻意例外（login/logout、EMQX authn/authz、设备遥测 API-Key、device-auth/verify 匿名设备认证） |
| 数据级多租户隔离未统一：AlertRuleService.list/update/delete 不按 tenant_id 过滤 | 11-02 登记（本表下行 74 行） | 2026-11-03 收口：update/delete assertOwnedByCurrentTenant、list 租户过滤+可见站点裁剪（详见首行） |
| 千万行生产基准 timescale-benchmark.py（延期表「需真实 TimescaleDB 环境」） | 延期表（11-02） | 时序存储实证（2026-11-03）：云主机 PG 14.24 + TimescaleDB 2.19.3 满规模 1036.8 万行基准——写入 320,630 行/s、压缩率 14.66x（省 93.2%）、Q1 连续聚合 P95 0.07ms（加速 5931x）、Q2 原表直查 415.19ms、Q3 最新值 771.9ms、Q4 日电量 205.74ms、Q5 最新时刻 1.14ms、Q6 天级 0.08ms；修复版脚本 + 结果 JSON 同步回 `performance/`。**口径（11-03 复审）**：写入为服务端 `INSERT…SELECT` 批量吞吐、查询为 EXPLAIN ANALYZE 执行时间、合成数据、PG14/TS2.19 ≠ 部署镜像 PG16/TS2.17——已实证的是压缩率与聚合层加速，应用写路径 P95 与端到端查询 P95 未测 |
| 业务指标零埋点（PLAN M4.2「未实现：主代码无自定义 MeterRegistry 业务指标」） | PLAN-TOP-TIER M4.2 | 可观测落地（2026-11-03）：`BusinessMetrics` 集中出口（energy.* 命名空间，tag 仅低基数枚举——遥测计数只按 source 打 tag，设备上报的 metric 名不入 tag）+ 低频跨网络链路 @Observed（逐帧告警评估改为按冲刷批次的 `energy.alert.evaluate.batch` Timer）+ MQTT 连接 Gauge（仅 mqtt.enabled=true 时注册，只认入站订阅事件）+ OTel tracing（micrometer-tracing-bridge-otel + otlp exporter）；日志 traceId 为 32 位 W3C，响应头 `X-Trace-Id` 回传同值。**OTLP 装配（11-03 复审更正根因）**：启动失败源于 yml 写了 `endpoint: ${OTLP_ENDPOINT:}` 空默认——Boot 的 `@ConditionalOnProperty` 把「已设置但为空」视为已配置，用空地址建 exporter；未设置时 Boot 本就不建。已删该 yml 行、`OtlpAutoConfiguration` 排除项与自定义 `OtlpExporterConfig`，回归 Boot 标准装配（保留 headers/timeout/compression 配置能力），生产以环境变量 `MANAGEMENT_OTLP_TRACING_ENDPOINT` 指向 collector |
| 策略离线评估依赖调用方实算套利（StrategyService.evaluate 无自动数据源，AI 闭环缺收益报告） | 11-02 评审（PLAN M4.4） | AI 闭环落地（2026-11-03）：`StrategyArbitrageEstimator` 套利估算 + `StrategyEvaluationJob` 每日 01:30 定时评估（canary 优先 vs 可执行 active/内置基线）+ `GET /api/devices/{deviceId}/strategy/evaluations` 查询 + `energy.strategy.eval.*` 配置与策略评估/跳过指标。**11-03 复审 P1-2 重写（模型经人确认）**：原估算只数小时数、价差恒取峰−谷、容量无界——峰充谷放与谷充峰放同为 1568 元、全天充放 9408 元，评估结论无效；现为逐小时实际电价 + 容量封顶 + 充电侧效率的稳态日 SOC 仿真，参数取执行引擎口径（模式默认 ← 策略覆盖），反向策略如实为负；评估与明细一条 INSERT 原子落库、输入指纹去重、窗口闭区间 N 天与金额天数一致。StrategyArbitrageEstimatorTest 12/12、StrategyEvaluationJobTest 8/8、StrategyEvaluationJobIT 1/1；另以独立暴力实现（从空电池逐日迭代到稳态）随机对拍 10 万组，日套利与电量逐分一致 |
| device→iot→device 模块环（11-02「统一 encode 链路」引入 ProtocolRegistry 注入 DeviceCommandService，全量测试首次暴露，违反 ArchUnit 冻结规则「新增环直接挂」） | ModuleDependencyArchTest 全量复跑（11-03） | 依赖反转消解：`CommandFrame` 下沉 device 域（device.dto），device 域新增 `CommandEncoder` SPI，iot 域 `ProtocolRegistryEncoder` 适配器实现之；DeviceCommandService 只依赖自身域接口，依赖方向收敛为 device←iot 单向；ProtocolSpiIT/DeviceCommandFlowIT/ThingModelIT 同步修正 |
| site↔system 模块环（HEAD 既存：SiteServiceImpl→SysUserMapper/@OpLog + AuthServiceImpl→ISiteService 双向；被增量编译的陈旧 class 掩盖成假绿，2026-11-05 清理死字段触发全量重编后 ArchUnit 首次真实暴露） | ModuleDependencyArchTest 全量复跑（2026-11-05） | 沿用 TenantModuleProvider SPI 先例断环：common.spi 新增 `VisibleSitesProvider`（visibleSiteIds，null=超管全可见），site 侧 `VisibleSitesProviderImpl` 委托同模块 ISiteService，AuthServiceImpl 改注入 SPI——system→site 边消失，环断。教训：mvn verify 不 clean，模块间新依赖边可能因增量编译延迟暴露；全量重编（如 clean verify）应在架构敏感改动后跑一次 |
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

### 平台级迁移批次新增（2026-11-03）

| 债 | 为什么现在欠 | 触发条件 |
|---|---|---|
| Dashboard 最新值（DISTINCT ON，千万行 P95 771.9ms）与日电量（MAX-MIN，205.74ms）为 O(N) 扫描，不依赖连续聚合 | TimescaleDB 满规模基准暴露：连续聚合无法覆盖 latest/跨日 MAX-MIN，仪表盘慢点候选 | 真实产品化前物化「设备最新值」表（upsert）或将查询改为压缩 + 分区裁剪 |
| 策略离线评估套利的剩余简化（11-03 已升级为逐小时电价 + 容量封顶 + 效率的 SOC 仿真）：可用容量按「额定功率 × eval-storage-hours（默认 2h）」推定（site 无储能 kWh 字段）、往返效率取配置 0.85；未计净负荷封顶（倒送）、自放电、SOC 上下限保留与需量电费 | 用于策略相对排序/灰度推进决策，非财务结算（detailJson 记录全部输入与假设，可复算） | site 补储能容量 kWh/SOC 区间字段、或评估结果开始驱动自动晋级/财务口径时 |
| 策略真实下发未接通（energy.strategy.execute-enabled=false，当前 dry-run 写 device_command_log；canaryHit 生产零调用） | mqtt.enabled=false 下行链路真实可达性未验证，AI 闭环按「评估报告闭环/dry-run 语义」谨慎定界 | EMQX broker 配置加载（M2.4）后接通协议层下发，灰度分流接入运行时 |
| `ModuleAccessRules` 规则表人工维护（启动校验器只兜底「未登记」，不兜底「登记错误」）：`pub("/api/devices/**")` 这类宽兜底会让新增设备读端点**静默**落入公共放行，校验器视其为「已覆盖」无从发现（11-03 复审时策略评估历史即如此，已补 `any("/api/devices/*/strategy/**", "storage", "evcs")`） | 路径规则声明制而非 Controller 注解声明（编译期可见性）；当前校验器已 fail-fast；新增设备读端点须对照前端调用方判断是否模块专属并置于兜底之前登记 | 接口数量继续增长时改 Controller 注解声明模块（编译期可见）、把宽兜底拆为显式读规则，校验器退为第二道 |
| 策略评估调度为单体 @Scheduled 内嵌 cron（无分布式锁） | 单节点部署（ADR-005）；11-03 起输入指纹去重，输入未变的后续运行各实例都会跳过，多实例只在「输入变化后的首次运行」各落一条重复评估（「查最近一次 → 插入」非原子） | 扩多实例时评估任务上 leader 锁（与 mqtt client-id-suffix 同类） |
| 前端策略页未消费评估历史接口（GET /api/devices/{id}/strategy/evaluations 已就绪，UI 未接） | 后端 AI 闭环已交付，收益报告 UI 属产品决策 | 策略面板迭代时接入 |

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
| TelemetryBuffer 失败批次回灌队尾，后续冲刷失败仍可再次回灌；每次回灌遇队满则逐帧丢弃并计数。满载入队也可能丢旧帧或新帧，HTTP 200 不表示持久化成功 | 当前为内存有界队列的 QoS0 语义，没有持久化接受确认或可靠重放；队首重投会放大积压延迟 | 摄入需要结算级可靠交付或出现丢数告警时，统一评审持久化队列、接受确认和幂等 |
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
| ArchUnit 切片只到一级包（模块内子包互环不监控）；账本锚定行号，环内文件重构需先预期 refreeze | 一级包已覆盖本期全部已知环；refreeze 有显式流程（-Darchunit.freeze.refreeze=true） | 模块内子包开始出现互环苗头时升级切片粒度 |
| 租户模块裁剪：模块停用经 60s 进程内缓存生效（`energy.tenant-module.cache-ttl-seconds`）。原登记的「未命中规则默认公共放行」已由 `ModuleCoverageValidator` 启动期 fail-fast 还清（11-03，见「本期已还」）；剩余的「登记错误/宽兜底」见下方平台级迁移批次新增表 | 停用模块最长 60s 后才拦截，属可接受的最终一致 | 有「停用即时生效」合规要求时改为事件驱动失效缓存 |
| /api/device-auth/verify 匿名无限流 | 密钥空间 62^32 暴力破解不可行，属防御纵深；登录口已有 LoginRateLimiter | verify 暴露公网且有监控告警需求时复用 LoginRateLimiter |
| Spring Boot 3.3.5→3.5.14+ 整体升级 | 3.3 线 2025-06 EOL；Framework 6.1 半数 CVE 命中在 6.1 线无 OSS 补丁（a847eca 已用 property 覆盖压住 Tomcat/Jackson/PG 驱动，剩余命中在本项目场景不可触发） | 下次计划内大版本升级（升完核对 Jackson 托管 ≥2.21.8） |
| POI 4.1.2（EasyExcel 传递）命中 CVE-2025-31672 | 仅服务端导出 xlsx（不解析不可信文件），解析型漏洞不可触发 | **加 Excel 导入功能前必须先升 POI ≥5.4 或换 EasyExcel 4.x/FastExcel** |
| Knife4j 4.5.0 UI webjar（axios/DOMPurify）有洞 | prod 已禁 springdoc/knife4j，文档页不对外 | 中期迁 springdoc 原生 UI（knife4j-openapi3 4.5.0 后无后续版本） |
| 依赖 CVE 扫描为一次性人工审计（OSV 批查） | 无 CI 内自动化扫描（NVD 全量镜像在网络受限环境不稳定） | CI 接入 OWASP dependency-check 或定期（季度）重跑人工审计 |
| Wave C 复审 P2 汇总：chargingPower AVG×1h 隐含"读数覆盖整小时"假设，桩中途停报时段会高估（与宁可少计方向相反）；月均折算用当前月 lengthOfMonth，记录跨月时系数混月；（缺日补跑 0 电量账单一项已不成立：严格计量下无遥测日在日账单计算处 422、月账单整体回滚；仅计量完整的真实零用电日会带 warn 汇总，见第 5 站走查）；费率重算日账单后 revenue_daily 不联动重算（composition 服务费与电费口径可能脱节，运营需手动 runDailyRevenue version+1）；月账单补跑整月 31 天单事务长事务窗口偏大；DispatchOptimizer javadoc 与退化计划行为不符 | Wave C 异构复审（group/review）逐项评定 dev 量级可接受，金额差异已在 docs/reconciliation-wave-c.sql 可视化，随卡点 1 签字一并确认 | 对应场景真实出现 / 上生产前专项 |
| 数据级多租户隔离未统一：无全局租户拦截器，tenant_id 过滤靠逐处手写；不挂站点的记录（如「全部站点」告警规则 siteId=null）不受 TenantContext 站点可见性约束，需逐表确认是否已按租户过滤 | 告警模块已收口（11-03：规则匹配侧按设备租户隔离、规则管理接口与告警记录列表/确认/恢复均按租户过滤与跨租户 404，见「本期已还」）；单租户部署无现实伤害 | 开第二个租户前必须定方案：全局租户拦截器（TenantLineInnerInterceptor + 忽略表清单）或逐表审计过滤 |
| 物模型编辑器复审 P2-3/P3 汇总：JSON 视图编辑不更新"草稿有未发布修改"标记（输入只改编辑器内部 jsonText，dirty 判定经防抖 emit 或 ref 读内部状态可修）；解析失败行号依赖 V8 position 消息（新 V8 显示"第 ? 行"）；载入历史版本 raw JSON 时 dirty 字符串比较可能误标；force 复选框不随弹窗重开重置；只读快照切模式仍会 flush emit（不落库无害） | 物模型前端异构复审（group/review）评定不阻断发布；P1-1/P2-2/P2-4/P2-5 已在 063c43d 修复 | 编辑器下次迭代 / 用户反馈误导时优先修 P2-3 |

## 延期（YAGNI 显式推迟，非遗忘）

### 死代码清理批次保留项（2026-11-02，明确不删只登记）

| 项 | 保留原因 | 决策时点 |
|---|---|---|
| manual_meter 全链路（BillingController /manual-meter + ManualMeterService/ManualMeter/Mapper） | Controller javadoc 曾声称"人工电量直接参与计费"，但计费引擎（TelemetryTariffComputeServiceImpl）只从 device_telemetry 的 importKwh 聚合电量，不读 manual_meter，javadoc 已改为如实描述"当前不参与计费"。接计费属金额口径变更（卡点 1），是否接线（人工抄表并入账单）还是整链路删除，须 Wave C 业务对账后决定，清理批次不擅自取舍 | Wave C 业务对账 |
| ~~mobile/ 目录（前端移动端 App 壳）~~ **已还（2026-11-06 走查核销）**：f64cd40 已对接真实后端，全部 API（/auth/*、/devices/*、/revenue/*、/billing/monthly、/alert/records、/devices/strategy、/work-orders/from-alert/*）经契约机检与逐项核对均有对应 Mapping，非纯壳 | — | — |
| MQTT 设备鉴权依赖 broker ACL（应用层无法校验） | 后端是 EMQX 唯一订阅端，入站消息只带 topic+payload，拿不到发布设备的连接身份（username/clientId 在 broker 连接态）；未配 ACL 时越权设备可伪造他机 SN 遥测。已在 MqttConfig javadoc 如实注明，HTTP 链路（device_api_key）已校验不受影响 | 平台侧已还（2026-11-02）：`/api/device-auth/emqx/authn|authz` 回调实现 Key↔SN 绑定与按 SN 的发布/订阅授权。剩余：部署 EMQX 时加载 `deploy/emqx/emqx-auth.hocon`（或 Dashboard 手工配同参数），并为平台订阅连接设置 MQTT_USERNAME/MQTT_PASSWORD |
| RLS 策略已摘除（V17） | V8 的 app.current_site_id 会话变量全库从未设置，策略从未过滤过任何行，属虚假安全感；多租户隔离实际由应用层 TenantContext 承担（fail-closed）。site_id 列/触发器/索引保留 | 若未来要数据库层隔离：先设计会话变量协议（TenantContext 是站点集合，单值变量对不上）再重建 |

| 项 | 推迟理由 |
|---|---|
| Redis 聚合结果缓存（PLAN M1.2 可选） | 聚合层查询实测 4ms，缓存零收益 |
| 冷数据 S3/Parquet 分层（PLAN M1.1） | 演示量级无意义；生产千万行级再上 |
| ~~千万行生产基准 timescale-benchmark.py~~ **已还（2026-11-03）**：云主机 PG 14.24 + TimescaleDB 2.19.3 满规模 1036.8 万行基准完成（脚本 + 结果 JSON 入库 `performance/`）；剩余生产实例部署属部署项 | — |
| 登录 50 并发 P95 贴线 200ms | BCrypt cost-10 是安全要求；干净机器复测后再定优化项 |

### 平台/租户定界与充电域批次新增（2026-11-12，R64–R67 走查落地批次）
| 项 | 推迟理由 | 决策时点 |
|---|---|---|
| 枪（connector）层建模：充电桩一桩多枪，计费/订单/状态都是枪级（orise 四级模型 Operator→Station→Equipment→Connector） | 当前演示与接入桩均为单枪遥测口径，charge_session 以桩级建模够用；引入枪层需改表+向导+监控页三级联动 | 接入真实多枪桩时 |
| 充电会话分时段明细（一次会话按电价段切分电量/电费/服务费，orise SumPeriod 0~32 段） | 会话费用现按 evcs_pricing 当日生效单价整段计；跨段计费需逐段采样与 TOU 快照对齐，量级收益有限 | 需按电价段对账时 |
| 充电会话用户/车牌/VIN/支付字段（orise OmindBill 有 payState/payPlat/transactionId） | 本平台是能源管理侧，充电用户与支付归充电运营系统（如 orise）管辖；跨系统对账属集成课题 | 做充电运营收费时 |
| 充电站站点/设备/物模型批量导入 | 当前 0→1 全 API/向导可用，批量导入交付价值出现在站点数>20 的项目 | 首个大批量交付 |
| 告警通知邮件渠道（webhook 已覆盖企微/钉钉/飞书机器人） | 邮件需 SMTP 基础设施（依赖+配置+模板），机器人 webhook 已覆盖主要值班场景 | 客户要求邮件告警时 |
| 平台/租户定界的声明式归属（对象标 tenant-private/platform/shared，替代散落的 isPlatformSide/COMMON_GROUPS/scope 判断） | 五案（角色/用户/设计器/产品目录/告警推送）已用代码+契约测试固化当前口径，重写收益低于扰动 | 下次新增一类业务对象定界时 |
| 多实例扩展前提清单（SSE 进程内注册表、charge_session 扫描调度、Kafka at-most-once） | ADR-005 单节点有意决策；扩副本前需：SSE→Redis pub/sub、会话扫描加分布式锁、消费改手动提交+幂等 | 部署需求超单节点时 |
| 模拟器 PCS 按站点实际生效方案（当前按内置默认 TOU 边界充放） | 演示数据已能产出套利/需量节省等全链收益；读站点方案需模拟器感知 tariff 表（引入 DB 依赖） | 演示要求严格对齐站点电价时 |

### 告警/计费/设备/AI 域五轮回归新增（2026-11-12 晚，R79–R84）
| 项 | 推迟理由 | 决策时点 |
|---|---|---|
| 冲正单创建链路：bill_daily/bill_monthly/revenue_daily 三实体有 reversed_of/reversal_reason 字段、前端收益页/账单页有冲正标签列，但全库无创建冲正单的端点（费率变更重算走 billVersion 递增：新版本 active、旧版本 superseded，reversed_of 恒 NULL）——「有出口没输入」：展示列永远空 | 冲正工作流（人工发起冲正→生成负向单→关联原单）是会计口径变更（卡点 1），且 billVersion 链已覆盖重算场景；删展示列则未来冲正功能又要加回 | 业务提出冲正需求（差异账单需独立单据留痕）时 |
| 充电收入双口径并存：收益装配器按 chargingPower 逐时 AVG 求和（时间加权），charge_session 按 chargeKwh 当日累计差分（会话口径）——两口径对同一充电量数值可能有小差（逐时 AVG 跨段取整） | 双口径服务不同场景：收益走连续流量聚合（不依赖会话边界识别），会话走差分（单次充电精确对账）；强行统一需二选一，属口径变更（卡点 1） | 业务确认充电收入以哪个口径出账时 |

### 异构复核计划 A/B/C 批次落地（2026-11-13，commit 87391d5 及后续）

> 核验方式：本轮「实现 + 自动化验证」项均有对应回归用例；标「真实环境验证」者依赖试点/生产环境，
> 未在本轮执行，不写「已完成」。历史条目保留原时间与原数字，不回填新测试结果。

| 项 | 状态 | 证据 / 核验时间 |
|---|---|---|
| R12 计费任务入口站点授权（幂等复用前收口，防跨站读金额摘要） | 已实现 + 自动化验证 | `BillingJobService.runDailyBill/runMonthlyBill` 入口 `assertSiteVisible`；`BillingJobAuthzIT`（3/3）2026-11-13 |
| R02 Redis 状态写断路器（此前同类自调用绕 AOP 代理，状态机永不推进） | 已实现 + 自动化验证 | 新增 `DeviceStateWriter` 独立 bean；`DeviceStateBreakerIT` 覆盖 CLOSED→OPEN→HALF_OPEN→CLOSED 2026-11-13 |
| R03b 心跳节流状态提交后推进（回滚不推进，重试不被压） | 已实现 + 自动化验证 | `TelemetryBuffer.persistBatch` 提交后推进；`TelemetryBufferHeartbeatThrottleTest`（3/3）2026-11-13 |
| R01 生产基线隔离（默认凭据超管 + V4 演示数据隔离） | 已实现 + 自动化验证（真实 prod 库验收待环境） | `V73__prod_baseline_guard.sql`（`prodBaseline` 占位符，checksum 与占位符无关）+ `deploy/sql/bootstrap-admin.sql.example`；`ProdBaselineGuardIT`（3/3）2026-11-13 |
| R05 CI 覆盖真实修改范围 + 干净依赖 | 已实现（CI 首次远端运行待接入） | `.github/workflows/ci.yml`：去全局 paths 过滤、Redis service、mobile job、UT+IT 双报告、promtool 规则校验 job 2026-11-13 |
| R08 mobile 多站点收益体验 | 已实现（真实多站点账号联调待环境） | `mobile/src/pages/revenue/report.vue` 站点选择器 + 请求序号竞态守卫 + 区间口径；mobile 类型检查 + H5 构建通过 2026-11-13 |
| R07 监控（本地可复现监控 + 最小告警集） | 配置已交付（真实环境抓取/告警路由待部署） | `deploy/monitoring/`（prometheus.yml + alerts.yml + rules-test.yml + grafana 面板 + README）；补计费失败埋点 `energy.billing_job_total{jobType,result}`；规则本地等价校验通过，promtool 双校验在 CI job 内 2026-11-13 |
| R14 多规则命中确定性 | 核实关闭（已由既有契约覆盖） | `AlertRule.MATCH_ORDER`（站点规则优先→sort 升序→id 降序）稳定排序，插入序不影响命中；`ThresholdNodeTest`（8/8）固化 2026-11-13 |
| R06 MQTT 全链路真实联调（真实 EMQX 拒绝匿名/跨 SN、平台命令订阅成功） | **待真实环境验证** | 配置侧已就绪（compose 挂载 `deploy/emqx/emqx.conf` + `emqx-auth.hocon`，回调 `/api/device-auth/emqx/authn|authz`，默认 `mqtt.enabled=false`）；真实 broker 联调属部署动作，须在隔离环境先验 2026-11-13 |
| 计费失败监控告警的上生产阈值基线复核 | 待试点基线 | 当前阈值为 dev/试点量级（抓取 15s、窗口 5–30min）；上生产前按试点基线复核，尤其缓冲水位 2026-11-13 |
| AI insight 缓存（InsightService.cache 按 siteId 无上限，ConcurrentHashMap） | 单租户+超管下 siteId 集合极小（≤个位数），多租户 SaaS 化前不构成泄漏面；LLM 未启用时结果不入缓存本就避免了大对象驻留 | 多租户 SaaS 化、租户数 >100 时 |
| 平台角色 code 同租户内可重复（并发双建两条同 code PLATFORM 角色，无 UNIQUE 约束） | 鉴权无危害（菜单集按角色 id 绑定，StpInterfaceImpl 按 code 聚合角色仅影响登录角色名展示）；admin 锚点按租户隔离导致 code 全局唯一不可行，部分唯一索引（tenant_id, code, scope）需先澄清租户锚点语义 | 前端角色列表出现双行混淆被用户报障时 |

### 租户行级插件与权限矩阵守护（2026-11-16）
| 项 | 推迟理由 | 决策时点 |
|---|---|---|
| 租户行级插件（`TenantRowFilterInterceptor`，3243c3f）只拦 MyBatis-Plus 路径；手写 `JdbcTemplate` SQL 的服务不经插件，仍只靠各自手工 `tenant_id` 条件：`ai/llm/InsightService`、`ai/service/AiForecastQueryService`、`billing/service/impl/TelemetryTariffComputeServiceImpl`、`billing/service/MonthlyDemandService`、`carbon/CarbonService`、`common/support/SiteScopeSupport`、`dashboard/service/DashboardQueryService`、`dashboard/service/SiteReadinessService`、`demand/DemandService` | JdbcTemplate 是原生 SQL，需逐条改写 SQL 或迁到 Mapper 才能受插件保护。2026-11-16 复核：全工程共 21 个文件用 JdbcTemplate（上列 9 个 + 业务读 2 个 `revenue/service/TelemetryRevenueInputAssembler`、`device/service/DeviceInstanceService` + 超管/平台级 4 个 `platform/PlatformOverviewController`、`system/service/TenantService`、`SysRoleServiceImpl`、`SysUserServiceImpl` + 摄入/调度/DDL 6 个 `TelemetryBuffer`、`TelemetrySimulator`、`TelemetryAggRefreshService`、`TimescaleContinuousAggInitializer`、`OperationLogRetentionService`、`evcs/service/ChargeSessionService`，后两类按设计跨租户）；已读到的业务查询入口均有 assertSiteVisible 或可见站点子句，未发现无守卫路径，但未逐条读完 DashboardQueryService 全部 32 处 SQL。两个小问题已于 01b8748 修复：`trailingWindow/latestTelemetryDay` 水位限可见设备 SN（`latestTelemetryDay` 由调用方传入已过滤 SN 集合）；SN 查重含软删行（`assertSnUsable`，409），软删 SN 不可复用 | 新增 JdbcTemplate 读写租户数据的代码评审时逐条核对租户条件；或迁 Mapper 时顺带收口 |
| 共享目录表豁免（`product_template`/`thing_model_version`/`thing_register_map`/`tariff_scheme`）行上仍盖 tenant_id=1，但全租户共读 | 它们是平台级目录（tariff_scheme 含 siteId=0 全局默认），按租户过滤会让他租户读不到默认方案 | 目录改为租户私有时；`TenantRowFilterIT.everyTenantTableIsCoveredOrExplicitlyShared` 保证新增含 tenant_id 的表必须二选一登记 |

### 公式引擎 / 启动运行 / 综合推演走查（2026-11-17，第 11～13 站）

讲义见 `docs/FORMULA-ENGINE-WALKTHROUGH.md`、`docs/STARTUP-RUNTIME-WALKTHROUGH.md`、`docs/PROJECT-LEARNING-CAPSTONE.md`。本轮只加测试与文档，**未改生产代码**。`ComputedPointWalkthroughIT`（10 例）用随机租户、真实 HTTP 与嵌入 PG，覆盖跨设备聚合、缺数三态、day 折叠、非法输入、引用语义、四层门、改公式重算、源缺数故障恢复、启动旗标与 Flyway 失败切片。测试环境为普通 PG 物化视图分支，未实测 Timescale、真实 Redis 断连、Kafka、容器部署。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 公式无依赖图与环检测 | `{code}` 只匹配原始遥测指标，引用其他虚拟点位或自引用不报错、取数得 null；用户可能误以为能嵌套 | 需要组合指标时先设计点位引用与环检测，或在创建时拒绝引用不存在的原始指标 |
| 改公式即改写历史，无版本快照 | 查询期用当前公式重算历史窗口；若将来接入计费/收益，历史结果不可追溯。目前无生产模块消费 `ComputedPointService` | 接计费前先做公式版本化与结果落库 |
| day 粒度窗口下界向下对齐、需 24 小时凑满 | `start` 非零点会扩窗到当日零点；任一小时缺数则整日 null；常量公式 hour 无桶、day 逐日 null 桶（既有单测背书该口径） | 如需精确窗口再改口径并同步单测 |
| dashboard 直读聚合的历史 AVG 未按 `sample_count` 加权 | `DashboardQueryService` 对 `hourly_telemetry_agg` 取 AVG(avg_value)，各小时样本数不同时有偏差 | 改为加权平均或明确口径 |
| 缺数在 JSON 中不带 `value` 字段 | `application.yml` 的 `default-property-inclusion: non_null` 使缺数桶只有 `time`；前端靠判空画断点，其他消费方需同样处理 | 在接口文档注明；新消费方按“缺字段=缺数” |
| 模块停用有 60 秒缓存窗口 | `TenantModuleProviderImpl` 进程内缓存（`energy.tenant-module.cache-ttl-seconds`），直接改库后已缓存租户仍放行，须 `invalidate`；多实例各自滞后一个 TTL | 运营侧停用统一走服务层；多实例前改共享失效 |
| 聚合刷新任务无旗标 | `TelemetryAggRefreshService` 的 `@Scheduled`（5 分钟，初始延迟 60 秒）无条件注册，测试必须 `@MockBean` 避免干扰 | 增加开关属性 |
| 旗标“关闭”含义不一 | simulator/bus/mqtt 关闭是 bean 缺席（但 `telemetryInboundHandler` 仍在）；billing/strategy 是 bean 在、方法内跳过 | 排障先分清三类；新增旗标统一约定 |
| Redis 降级不一致（仅源码证据） | Sa-Token 会话写 Redis 是硬依赖（Redis 全断时登录失败）；登录限流 fail-open 仅覆盖限流计数；遥测实时状态缓存写降级（丢实时状态，不丢命令日志）；`DeviceInstanceService` 状态读无局部 fallback；未做断连实验 | 做 Redis 故障联调后再定降级策略 |
| 总线消费失败不保证送达（仅源码证据） | `TelemetryBusConsumer` 吞错转内存死信，成功发布后消费失败无直报 fallback | 如要可靠送达，加 outbox/重投并联调真实 Kafka |
| 部署链静态核对发现的缺口（未实跑容器） | `deploy/emqx/emqx-auth.hocon` 回调端口 8080 而 compose 映射 8082；`backend/Dockerfile` 只拷贝预制 jar 而 README quickstart 漏后端打包与 MQTT 凭据；CI 部署 job 只打印指令；`StartupSummary` 只读配置不探活；备份脚本存在但未证明安装后自动执行与恢复演练 | 部署前按目标形态逐项核对并做一次真实容器联调 |

### 工单内部机制学习走查（2026-11-17，第 10 站）

源码与实验解释见 `docs/WORKORDER-INTERNALS-WALKTHROUGH.md`。`WorkOrderInternalsIT` 七例覆盖状态机/重复派单、租户与站点/角色、告警重复转单、外围提交/回滚、事件插入故障、两个真实 HTTP 请求等待同一行后竞争 CAS。通知证据仅到真实事务提交后 `workOrderChanged` 调用；Kafka、多实例和浏览器行为为静态核对，不冒充部署联调。

已验证并修复：手工建单可保存不存在/他租户 assigneeId，而派单接口会拒绝。`doCreate` 对非空处理人复用 `assign` 既有存在性与租户校验，服务器上下文提供租户；null 仍允许待分配，保留原空租户兼容判定。红验不存在处理人创建预期400实际200；修复后非法输入不写主单/事件。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 条件更新不是完整版本锁或请求幂等 | transition 以读到的 status 作 CAS，保护状态迁移；assign 同状态并发可都成功、末写生效，同值重派也新增事件（HTTP 已实证后者） | 按业务决定是否增加期望处理人/版本或请求键，不能仅据状态 CAS 宣称所有并发操作幂等 |
| afterCommit 没有持久 outbox | 提交后进程崩溃仍可丢通知；Kafka发送失败只回退本机SSE，不覆盖其他实例 | 如需可靠待办，设计持久待发送记录、重试/去重与补查水位 |
| 多实例消费组依赖部署参数 | groupId=`energy-workorder-${energy.bus.client-id:ems}`，实例复用client-id会同组分摊；消费异常仅日志且自动提交位移，不构成端到端送达保证 | 部署必须区分实例client-id，可靠性需求另做真实Kafka故障联调 |
| SSE重连没有工单补查 | 无离线游标/补发；前端仅HTTP成功或workorder.changed刷新列表，没有定时轮询或connected补查；打开的详情保持旧快照，刷新列表回第1页 | 补重连/详情刷新与可恢复水位，文案不得声称轮询兜底 |
| 前端权限与状态按钮不完全一致 | 派单按钮按admin隐藏，但resolved仍显示而后端409；新建/流转入口普通用户仍可见而后端403；用户字典请求403被catch但公共拦截器仍提示 | 与后端角色/状态矩阵对齐，区分处理人个人待办与站点广播 |
| 事件次序与数据库约束有限 | detail只按create_time排序，相同时间无id次序兜底；主表status无CHECK，事件order_id无FK，两表一致性依赖Service事务 | 需要稳定审计排序或旁路写入时补约束/排序，不能把事件表当不可篡改账本 |

普通处理人写权限、恢复验收与重复转单的业务规则沿用第9站记录；本站以解释现有机制为目标，未扩展产品流程。

### 同客户同站的业务交接走查（2026-11-17，第 9 站）

主线为平台开通客户→客户改密建站→设备与电价配置→Key 上报→人员站点绑定→策略记录→告警转单与恢复→月度算账及两类导出。操作与证据见 `docs/SITE-BUSINESS-WALKTHROUGH.md`。`SiteBusinessJourneyIT` 使用一次性平台身份和随机客户，客户及资产/运营操作走真实 HTTP；历史整月遥测为 SQL 合成，显式冲刷与聚合刷新消除调度等待，不能当作硬件/部署验收。

已验证并修复：`SiteServiceImpl.saveOrUpdate` 将省略的 status 无条件置 1，编辑名称会意外启用停用站。现仅创建时缺省为 1，更新省略时保留原状态，显式传 1 才启用。回归覆盖停用编辑保持 0、显式启用，以及主线新站默认启用。修复前该例红验 `expected: <0> but was: <1>`。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 站点状态缺取值域校验（既有边界，复审源码核对） | `SiteSaveReq.status` 无 0/1 约束，`SiteServiceImpl.saveOrUpdate` 对显式状态原样赋值；本次只修省略状态意外启用，未扩展状态枚举规则 | 后续收口创建/更新状态为 0/1 并覆盖非法值；省略字段保留规则已有 HTTP 回归守护 |
| 建档、就绪与投运之间缺验收交接 | `DeviceWizard.vue` 建档后即显示“接入成功”，Key 签发失败不阻断；`SiteReadinessService` 电表只检查存在、TOU 只要求至少一段，缺遥测/PCS/规则/外部渠道仅 warn，无 todo 即 ready。新站默认启用，无投运签字接口。主例实测设备 offline 且无遥测仍可 ready | 明确实施验收人、真实数据与通信联测证据；在产品中区分建档、已接通、投运验收，不能据 ready 放行现场 |
| 普通工单处理人无法提交处理结果 | `WorkOrderController` 全部写操作仅 admin/SUPER_ADMIN；同站普通 assignee 可读但 transition 返回 403，主例由管理员代录才能完成。业务角色与权限交接不完整 | 定义处理人/调度人/验收人的操作范围后补授权，不直接给所有处理人管理员权限 |
| 工单状态不强制恢复验收 | `WorkOrderService` resolve 仅要求 note，open/processing 可直接 close，无遥测/ACK/告警核验、无验收人或重开；resolved 不会恢复关联告警，主例先断言 ack 再用正常帧恢复 | 定义恢复证据及验收门；现阶段逐项核对新鲜正常帧时间和值，不能用关单代替恢复 |
| 派单完整性与告警转单幂等 | 创建与 `/assign` 现共用处理人存在及同租户校验（第10站已修创建绕过）；仍未验启用/站点/处理能力。from-alert 不限制活动状态或同告警已有工单，第10站 HTTP 实证 active 重复转单和 recovered 转单均各建新单 | 明确跨站协作、重复转单及重开规则后集中校验 |
| recovered 状态混合不同来源 | 阈值正常、人工标记和停报超过 30 分钟均可 recovered；状态本身不证明设备正常（第6站已分别实证恢复路径） | 增加恢复来源及证据展示；联动关单前核对新鲜度 |
| 收益页展示及导出混淆成本与收益 | `frontend/src/views/revenue/Report.vue` 将 composition 的套利/需量节省标成电度电费/需量电费；顶栏按单月收益命名，实际只传 year，导出全年全部可见站点月成本账单。`BillAdminTab.vue` 文案称异步受理、加版本可重算，与同步生成/禁止替换已存月单不符 | 单独统一页面指标、导出范围/命名与操作文案；本主线按站点调用导出并解码核对实际内容 |
| 月度交付缺客户确认和收付款入口 | `BillMonthlyService` 只生成 generated；`BillingPeriodService` 有状态机但未暴露审核/确认控制器，没有支付流水；月定时只处理上月，旧失败月需人工补算 | 产品先确定对账、差异、更正、确认、开票/支付及补算责任，不能把 generated 当成客户已确认/已付款 |

策略 dry-run 与 PCS 电量/需量收益口径沿用第7、5站记录；本站不重复声称这些边界已闭环。

### AI 与策略走查（2026-11-17，第 7 站）

已验证并修复两处：① 策略下发（`PUT /api/devices/strategy`）版本号是「读最大值 +1」，并发下发撞 `UNIQUE(site_id, version_no)` 抛 `DuplicateKeyException`，落到全局兜底变成 500（6 并发实测 4 个 500）；现由 `DeviceStrategyController` 捕获转 409（事务在 Service 内已回滚，同站点仍至多一个 active）。② 单一电价（谷价=峰价）时 `AiForecastService.recommend` 返回「24 小时既充又放、套利 0」的计划，与 `resolveWindow` 旧 Javadoc 声称的「价差非正拒绝」相反；现按空态返回（空计划、套利 0），Javadoc 改为「推导不拒绝，是否出计划由调用方按价差判断」。由 `AiStrategyWalkthroughIT`（6 例：下发全量与旧版退位、未知模式/他租户设备/非管理员拒绝、6 并发下发、推荐按费率推导并按净负荷封顶、平价空建议、预测与洞察的站点/角色/数据边界）覆盖。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 策略生命周期只有「一步全量」对外 | HTTP 只暴露 `PUT /api/devices/strategy`（draft→canary 99→active 同事务）与两个读接口；`toCanary` / `activate` / `rollbackTo` 仅服务层与测试可调，灰度与回滚没有产品入口，评估作业里「canary 优先」目前只会被手工数据触发 | 做灰度/回滚页面前先补控制器与权限；在此之前文档不宣称支持灰度发布 |
| 「同站至多一个 active」靠代码而非约束 | `activate` 先把旧 active 置 retired 再置新 active，表上只有 `UNIQUE(site_id, version_no)`，没有 active 的部分唯一索引；经 HTTP 下发时版本冲突间接保护（本次已实测），但直接调服务层的并发 `activate` 理论上可能双 active（未复现） | 灰度/回滚上线前加部分唯一索引（`site_id WHERE status='active'`）并捕获冲突 |
| 版本号仍是读最大值 +1 | 现在败者返回 409 而非 500，但调用方须重试；`StrategyService.create` 未加锁 | 如并发下发有真实场景，改站点行锁或序列 |
| 执行引擎只做 dry-run | `energy.strategy.execute-enabled` 默认 false；开启后每 5 分钟只往 `device_command_log` 写 `result=dryRun`（站点每台 PCS 一条），不经协议层下发；用系统时区 `LocalDateTime.now().getHour()`；每条策略重复查 PCS 产品；跨租户遍历依赖行级插件在无会话上下文时旁路 | 真下发前补协议层、回执与时区口径（站点时区） |
| 四个模式里只有「标准套利」会产出动作 | `strategy_mode` 字典里 `DEMAND_PROTECTION` / `BACKUP_POWER` / `CHARGE_FIRST` 没有 chargeHours/dischargeHours：下发成功并显示为当前策略，但执行引擎按 `no-params` 跳过、离线评估也跳过 | 前端对无时段参数的模式提示「仅记录模式，暂不自动执行」，或补这些模式的执行语义 |
| 推荐的充放比例不读模式默认值 | `chargeDischargePct` 只读 active 策略 `params_json` 的 `chargePct/dischargePct`，而界面下发写入的只有 `mode/deviceId`，所以下发 `CHARGE_FIRST`（字典 chargePct=100）不影响推荐，推荐恒用 80/70 | 与执行引擎同口径合并字典默认值（`StrategyExecuteService.mergedParams`） |
| 预测口径 | 负荷 = 站点全部 meter 类设备按小时均值再求和（与第 5 站计费同样不区分进线/分表）；某表某小时无读数则该小时被低估；光伏无天气输入，历史不足退回理论钟形曲线；日型只分工作日/周末，不识别节假日 | 业务确认口径后再调；准确率接口 `forecast/accuracy` 可用来观察 |
| 洞察缓存 | `InsightService` 缓存是进程内 `ConcurrentHashMap<siteId, Insight>`，TTL 10 分钟但无容量上限/淘汰，多实例各自缓存；事实表走 `JdbcTemplate`，租户隔离靠控制器的站点可见校验 | 站点量大或多实例时换带上限的缓存 |
| 离线评估是估算 | `hourly-soc-v1`：不读遥测、不计倒送/自放电/SOC 保留/需量，金额按全站容量潜力口径，未按 `canaryPct` 折算；只用于策略相对排序 | 对外展示须注明「估算，非结算口径」（明细 `assumptions` 已写明） |

### 告警评估走查（2026-11-17，第 6 站）

已验证并修复：告警规则创建/更新（`AlertRuleService.create/update`）只校验站点可见，不校验 `deviceId`——可绑定他租户设备或不存在的设备并保存成功；评估按租户隔离，这类规则永远不会触发，只造成「已配置」的假象并让他租户设备 ID 的存在性可被探测。现要求设备属于当前租户、所属站点会话可见、且与规则站点一致（404 / 403 / 400）；alert 包不能依赖 device 包（`device→alert` 已存在，反向成环），故按表带 `tenant_id` 直查。由 `AlertWalkthroughIT`（独立租户 / 站点 / 设备，6 例：阈值触发+去重+确认+值回落恢复+再触发、静默与解除、停报超时恢复、非管理员只读、规则绑设备归属校验、停用规则级联恢复）覆盖。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 旧单体评估器已无生产调用 | `AlertEvaluator`（@Deprecated）与 `AlertDedupService.shouldSuppress/mergeOccurrence/recoverActive` 仅被自身和 `AlertDedupServiceTest` 引用；生产链路是 `ChainAlertEvaluator → ThresholdNode/DedupNode/NotifyNode`，去重走 `DedupNode`、恢复走 `recoverForRules` | 清理时连同对应单测一并删除，注释里「AlertEvaluator」的说法同步改 |
| 去重非原子 | `DedupNode` 先 `selectCount` 再由 `NotifyNode` insert，`alert_record` 无「同规则同设备仅一条未恢复」的唯一约束；单实例单线程冲刷下不会重复，多实例同时冲刷同一设备可能各插一条 | 上多实例前加部分唯一索引（`rule_id, device_id WHERE status IN ('active','ack')`）并让 insert 捕获冲突 |
| `occur_time` 是评估时刻 | `NotifyNode` 用 `LocalDateTime.now()`，不取帧时间；断网补传的老帧会得到「刚发生」的告警 | 补传场景有告警时间准确性要求时，事件携带帧时间 |
| 超时恢复整实体回写 | `AlertTimeoutRecoveryJob` 先查出实体再 `updateById`，与并发确认/恢复之间没有条件更新保护 | 改为条件更新（只写 status/recover_time，限 active/ack） |
| 静默粒度是规则 | `alert:silence:{ruleId}`：全局规则（不限设备）被静默即全部设备静默，没有按设备静默 | 值班提出按设备静默时再加 deviceId 维度 |

### VPP 虚拟电厂走查（2026-11-17，第 8 站）

已验证并修复：签约状态是自由字符串——create/update 接受任意值（如 "foo"）入库，DB 无 CHECK；结算入口只认 signed/terminated（409），调度补录入口此前不查状态，允许在无法结算的状态下继续补录。现 create/update 按白名单校验（仅 signed/terminated，400），调度补录入口同口径拦截（409），历史自由串数据由两条入口兜住。另修签约期间倒挂——startDate > endDate 静默入库，调度无有效日期，结算仅按月份校验，同月倒挂仍可结算；现创建/更新前 400 拒绝，服务层单边更新按新旧日期合并校验。由 `VppSigningContractIT`（随机独立租户/站点/用户，8 例）覆盖：非法状态创建/更新、同月倒挂创建/更新、单边更新、合法状态、历史异常状态拦截、HTTP 拒绝且不落库，以及签约→调度→首结→预览→更正→幂等重试→版本链→解约完整 HTTP 主线。初版核心用例曾回退修复红验，确认 4 例在未修复代码上失败。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 调度与结算依赖填报量 | 调度入口仅登记日期、削减功率和时长；结算按 Σ(reductionKw × hours) 算电量，未调用设备策略执行器或读取遥测核验履约 | 对接外部邀约、设备执行回执、基线负荷与实测电量后再宣称真实响应闭环 |
| 单价/金额口径按整月，不按天折算 | 结算容量补偿 = adjustableKw × 月单价，月中起约/解约、月中解约生效日均不折算；解约走「生效日前一天为最后有效日」，结算期间校验按整月边界（`settleMonth` 在 [startMonth, endMonth]） | 业务确认按月申报口径后再改；改前文档不宣称按天折算 |
| `monthDispatches` 全量拉取 Java 过滤 | 按 signingId 拉该签约全部调度后在内存按月过滤；单次调度时长 ≤24h 不限制记录条数，历史记录增长会增加查询与内存开销 | 改 SQL 按月过滤并保留 voided 过滤语义 |
| correct 服务层不校验 reason 长度 | HTTP 层 `CorrectionPreviewRequest` 有 `@Size(max=255)`；编程式调用超长 reason 撞 `correction_reason VARCHAR(255)` 变 DB 错误 500（terminate 同参已有 1..255 校验） | 服务层补同款 1..255 校验（顺手项） |
| 普通签约编辑无锁，日期校验有并发窗口 | update 使用 selectById 快照做新旧日期合并校验；两个服务调用同时改不同日期端时，可各自校验通过后交错写出倒挂。HTTP PUT 必传双端日期，单边合并分支仅面向服务调用；普通编辑也未与结算/解约共享行锁 | 后续将普通编辑纳入签约行锁或乐观锁协议，并补并发交错用例 |
| 创建可直接指定 terminated，且无生效日 | create 仍兼容 `status=terminated`，DTO 不含 terminationEffectiveDate，会形成无生效日记录，调度与结算均返回 409；update 已拒绝显式设 terminated（须走 POST /terminate），也拒绝 terminated→signed | 业务确认是否保留历史导入兼容；普通创建可考虑只允许 signed |
| 已结算月份内解约无业务出口 | terminate 遇到生效月及以后存在 current 结算即 409；corrections 始终产生新的 current，不能解除该冲突。现有接口无法撤销整月账单或调整容量补偿，错误文案建议先更正后解约并不能使同月解约成功 | 产品明确撤单/解约重算流程后补业务入口；当前只支持没有冲突账单的生效日 |
| 调度 voided 行可见性 | 更正冲销仅置 voided=true，普通 list 不过滤 voided 行，前端如直接消费列表会显示已冲销调度 | 展示侧过滤或标注；金额计算已正确排除（Σ 非voided） |

### 遥测到计费与收益走查（2026-11-17，第 5 站）

已验证并修复：①月账单首次生成（月内缺日由 `BillMonthlyService` 补跑）此前总返回 422——`BillingJobService.runMonthlyBill` 把补跑引起的日账单指纹变化误判为并发竞态，强制升到第 2 轮，撞上第 1 轮已落库的月账单；账单其实已生成，调用方却收到失败。现仅在月内日账单已齐时才做执行前后指纹比对。由 `BillingWalkthroughIT`（独立租户 / 站点 / 电表，6 例）覆盖。②需量节省恒为 0——`TelemetryRevenueInputAssembler.demandWindow` 的基线 SQL 只取 `MAX(电表桶均值)`，LEFT JOIN 的 PCS 出力从未参与计算，有储能削峰时基线恒等于实际。现改为逐 15 分钟桶「电表读数 + 桶内放电出力 − 桶内充电出力」取最大；PCS 出力取 `dischargeKwh/chargeKwh` 逐拍增量（桶内电量 × 4 = kW），避开 activePower 正负号在模拟器（充正放负）与演示种子（放正充负）间的口径冲突。削峰量为负（充电压低基线）或无 PCS 出力时节省按 0。由 `DemandSaveBaselineIT`（独立 fixture，4 例：峰桶放电加回、无出力为 0、充电桶不反算、放电不在峰桶不虚报）覆盖。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| PCS `chargeKwh/dischargeKwh` 口径冲突 | 模拟器、`TelemetryRevenueInputAssembler.queryPcsEnergy` 与看板 `hourlySum` 都按「逐拍增量」直接 SUM；V14 物模型命名为「累计充/放电量」，V37 报表模板把 dischargeKwh 当累计表码做 DELTA。真实 PCS 若按物模型上报累计值，收益会被 SUM 虚高（与「宁可少计」方向相反）；需量节省的基线出力同源，也会随之虚高；现有模拟器与种子均为增量口径，测不出 | 需业务/协议确认上报口径后统一（物模型命名或聚合方式二选一）；确认前文档与笔记按「逐拍增量」前提表述 |
| 需量节省的电表口径假设 | 基线 =「没有储能时的负荷」隐含假设电表装在进线侧、读数不含储能出力（放电时表读数已被压低）；若电表装在储能下游或读站点总负荷，基线 = 实际，节省自然为 0（方向安全：宁可少计） | 电表安装位置需业务确认；同站多表相加问题见下行 |
| 站点多块电表全部相加 | `TelemetryTariffComputeServiceImpl.findMeterSns` 不区分进线/分表（软删设备由 `@TableLogic` 自动排除），站点若同时登记总表与分表会重复计量 | 确认业务是否允许同站混登；需要时增加进线标识或计量范围配置 |

### 设备接入到遥测落库走查（2026-11-17，第 4 站）

当前遥测冲刷器使用独立单线程调度器，不与账单共享调度池；`ThingModelService.publish` 在事务中核对产品存在，异常会回滚版本插入。这两项不再列为未偿还债。HTTP 主线的设备身份、通用帧校验、队列、缓存和落库按当前代码区分；普通 PostgreSQL 验证不等于 TimescaleDB / EMQX / Kafka 部署验收。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 物模型发布未接到设备版本绑定和 HTTP 摄入校验 | `device_instance` 仅关联 product_id，没有固定版本号；`TelemetryService.validateFrame` 只检查字段格式与整数位宽，不验证指标定义、单位、业务范围 | 接真实厂商前统一定义设备模型版本、兼容发布和按通道校验策略，不能把现有版本表描述为设备已锁定快照 |
| 设备产品引用只校验必填 | `DeviceInstanceService.create/update` 未检查产品存在或启用，迁移脚本也未建立到 product_template 的外键；本项为源码核对，未据此声称已复现全部后果 | 设备录入完整性改造时复用共享产品目录的有效性检查，覆盖不存在、禁用及软删产品 |
| 实时状态只有整键 TTL，没有字段级采集时间 | soc、activePower、temperature 任一指标会刷新同一 Redis Hash 的 TTL；持续上报一个指标可保留另一个较旧指标 | 页面需要逐指标新鲜度时记录采集时间并按字段判断，不能仅根据整键存活认定全部新鲜 |
| 看板 SOC 正常缓存缺失不回查数据库 | `DashboardQueryService.latestSoc` 仅在 Redis 查询抛异常时回退 DB；缓存正常但缺数直接返回 null，与现有注释的“缺数回退”不一致 | 明确面板缺数语义后决定补查或修订契约，并分别测试空值和 Redis 故障 |

### 权限与模块走查（2026-11-17，第 3 站）

已处理的读授权边界：无有效模块时可访问菜单路径为空；充电会话默认列表按可见站点过滤；软删设备历史按含删除行的租户内设备查询恢复站点守卫；设备 Key 元数据列表在 Service 内校验租户与站点。分别由 `MenuEmptyModuleCeilingIT` 与 `SiteReadAuthorizationIT` 验证，不代表全工程读授权已完成审计。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 按钮权限码尚未参与实际鉴权 | `StpInterfaceImpl` 可返回 `sys_menu.perm`，但后端无实际 `@SaCheckPermission` 注解，前端未消费 perms；F 节点配置不能约束现有操作。角色注解、模块门与站点范围仍独立生效 | 产品需要按钮级授权时先定义接口权限清单、角色默认值与菜单覆盖语义，再统一落地后端与前端 |
| 前端模块快照与菜单刷新不一致 | 登录 / initSession 写入 modules；BasicLayout 挂载仅刷新菜单。后台开通新模块后，前端旧快照可能继续拒绝。合法空菜单树也会回退静态菜单 | 增加统一会话权限刷新入口，并区分菜单树未加载与成功返回空树 |
| 过期模块 locked 菜单未应用完整的分配裁剪 | visibleMenuTree 单独从过期模块推导 lockedPaths，可能显示用户未分配的锁定入口；后端仍拒绝过期模块调用 | 菜单计算重构时复用平台 / 管理员 / 用户 / 角色裁剪，不仅取过期模块路径 |
| 租户自助激活尚无前端闭环 | status/activate 后端允许有效 dashboard 模块的本租户管理员；catalog 为平台门，现有 Licenses.vue 为 superOnly | 建设租户授权中心时一起评审目录规则、页面入口与开通后刷新；不直接放宽现有平台门 |
| 授权缓存事务竞窗与到期边界 | LicenseService 在事务提交前 invalidate；并发请求可能用旧提交值重填。缓存固定 TTL 默认 60 秒，也可能延后识别临近到期授权 | 按一致性要求评审提交后失效、并发回填保护与到期时间对 TTL 的约束；现有 60 秒最终一致性债仍适用 |

### 登录到会话走查批次（2026-11-17，第 2 站）
本批已修（不再算债）：登录线程 ThreadLocal 残留串显他租户白标（R179，fb657ff）；新建站点后同租户其他管理员会话不含新站点（25f8348）；登录限流仅按用户名可被恶意锁账号，改三层限流（c1b4e69）；充电曲线水位固定锚电表 activePower（fe950de）。

| 项 | 推迟理由 | 决策时点 |
|---|---|---|
| 登录限流第 3 层（账号全局 30 次/10 分钟）触发后，真用户换到陌生 IP 登录要等窗口过去（只放行 30 天内成功登录过的常用 IP） | 刻意不硬锁账号（硬锁会让攻击者随意锁人）；分布式爆破期间牺牲换 IP 的真用户可接受 | 出现真实投诉，或接入验证码 / 二次验证时 |
| 客户端 IP 只信 `X-Real-IP`（`common/support/ClientIp`，仅当直连对端为回环 / 内网地址）；若 nginx 前还有 Ingress / 负载均衡而未启用 `real_ip` 还原，全体用户共用一个 IP，会集体触发第 2 层（单 IP 20 次/60 秒） | 当前 compose / k8s 清单里 nginx 直接面向流量；是否多一层代理取决于部署 | 上 k8s Ingress 时必须配 `real_ip`，并验证 `LoginRateLimitIT` 思路的端到端表现 |
| `OpLogAspect.resolveIp` 仍取 `X-Forwarded-For` 第一段（nginx 用 `$proxy_add_x_forwarded_for` 会把客户端自带值拼在最前，可伪造） | 仅用于操作日志展示，不参与鉴权 / 限流；限流已改用 `ClientIp` | 操作日志要作为取证依据时，改用 `ClientIp.current()` |
| 无测试专门钉住「`TenantContextInterceptor` 不再排除匿名路径」这一注册变更（`TenantContextInterceptorTest` 在注册被改回去时仍会通过） | 行为有 `LoginThreadLocalHygieneTest` 兜底（`login` 全程不写 TenantContext）；注册变更是第二道保险 | 补一条走真实 MVC 的 IT（匿名请求后线程上下文为空）时 |
| 租户管理员的可见站点集合是登录时会话快照：建站已同步其他管理员会话（25f8348），但删站点不同步（多余 ID 无害，访问时站点不存在）；其他会引起集合变化的路径（改角色、解绑等）走踢下线，未逐一核对 | 当前仅建站会让集合「变大且用户无感知」，其余路径靠重登收敛 | 新增会改变租户全站点集合的操作（如迁站）时一并同步 |
| 未加 5xx 率告警（`deploy/monitoring/alerts.yml`）；`IdempotencyFilter` 不覆盖 multipart / 表单 / >1MB，且在 Sa-Token 之前（已登出 token 10 分钟内可能拿到自己先前的缓存响应），无「同键换用户」用例 | `ResultStatusAdvice`（1e95bbf）与 `IdempotencyFilter`（a9ae49d）刚落地，监控与边角用例待接 | 接入监控栈 / 有写接口需要 multipart 幂等时 |

### 日志诊断（logdiag）复审批次（2026-11-18，门④⑥⑦全放行后的 follow-up 清单）

> 门④（codex/gpt-6.1-sol 代跑，claude-sonnet 5h 窗口满）0 blocker / 0 major / 1 minor；
> 门⑥（group/review-cheap）0/0/5；门⑦（group/review）0/0/5。全部 minor 转 follow-up。
> 凭证：/d/Temp/claude/gate4-logdiag-review-final2.log、gate6-logdiag-review-final.log、gate7-logdiag-review-final.log。

| 项 | 来源 | 后续处理 |
|---|---|---|
| 旧格式日志（yyyy-MM-dd HH:mm:ss.SSS，升级前生成）不被扫描器识别，静默忽略且不计入 malformedHeaders | 门④-1 | 升级部署后首次诊断前轮换/清理旧日志，或补旧格式头识别并提示扫描不完整 |
| `disabledByDefault` 未直接验证 `LogDiagProperties.enabled` 字段默认值为 false | 门⑥-1 | 补一条 `new LogDiagProperties()` 断言默认值即可 |
| `OpLogAspectLoggingTest` 三个用例 try 内 close 后 finally 重复 close，隐式依赖 close() 幂等 | 门⑥-2 | 重构成单点 close 或断言幂等 |
| 权限负向仅覆盖 GET /tools；/diagnose、/egress/send 的非超管 403 无 HTTP 层用例；USER_ID=9350 测试用户无 @AfterEach 清理 | 门⑥-3 | 扩 LogDiagAccessIT：POST 端点 403 + 测试用户清理 |
| `StrategyEvaluationJobTest` 经 TableInfoHelper 写 MyBatis-Plus 全局静态表缓存（跨测试共享） | 门⑥-4 | 仅记录；低风险幂等 |
| `LogbackConfigurationTest` 子进程 -cp 复用 java.class.path，Windows >32K 命令行可能启动失败（IDE 直跑场景） | 门⑥-5 | 改 @argfile 或 manifest jar 传 classpath |
| 文档断言 4 端点过 ModuleCoverageValidator 模块门，diff 无注册改动；LogDiagAccessIT 仅实证角色层 403 | 门⑦-1 | 上线前以启动校验日志确认模块门覆盖 |
| egress 总闸关闭（egress-enabled=false）时 503 分支无直测；/diagnose、/egress/send 无 HTTP 层用例 | 门⑦-2 | 扩 LogDiagAccessIT 覆盖 503 分支（与门⑥-3 同一扩展点） |
| `boundContent` 把测试占位符 `{{SECRET_` 语义固化进生产代码（截断回退保护） | 门⑦-3 | 可选清理：把截断回退改为纯码点扫描，去掉测试字面量特判 |
| docker-compose 未透传 `ENERGY_LOGDIAG_*` 环境变量进容器（仅新增 LOG_PATH） | 门⑦-4 | compose 部署启用 logdiag 时补 environment/env_file 条目 |
| 文档"统一事件入口"表漏列 `http.request.chain.failed`、`req.business.failed/rejected`、`req.client.aborted` | 门⑦-5 | 文档表格补行 |
| webhook 强制 https / DNS pinning（共享 OutboundUrlGuard，与告警渠道 webhook 共守卫，不宜单侧收紧） | 门⑦不受理项 | 告警渠道与诊断出口统一评估时一并处理 |

### 横向扩展批次方案评审（2026-11-20，门②四轮后的兜底处置）

> 门②（方案评审，模型 magpie/group/plan，跨家族）四轮全 fail：v1 3B/4M/2m → v2 2B/8M → v3 2B/12M →
> v4 1B/8M/2m。日志：/d/Temp/claude/gate2-hscale-review{,2,3,4}.log。
> 用户 2026-11-20 拍板（AskUserQuestion 真实回答）：四轮兜底=「转 TECH-DEBT 直接开写（推荐）」——
> v4 可修项并入 ③ 编码基线，下表残余项连同验收标准记档，不再送门②。
> 分拣原则：凡静态评审指出的**可执行修正**（谓词、列、迁移收敛、部署清单）并入编码；
> 只剩**理论交错窗口**且后果=状态抖动/重复投递（at-least-once 已声明）、无资损方向的，按残余记档。

**并入 ③ 编码基线的修正（v4→v4.1，实现时落实）**：

| # | 修正 | 落点 |
|---|---|---|
| F1 | V77 清扫谓词补有效租约豁免：`AND (claimed_until IS NULL OR claimed_until < now())`——不清第 20 次合法认领的在途行 | OutboxRelay 清扫 SQL |
| F2 | V77 发前续租同时校验 token 与租约未过期（`AND claimed_until > now()`），过期持有者续租 0 行即停 | OutboxRelay 续租 SQL |
| F3 | V74 冲突分支终止条件钉死：ON CONFLICT 0 行→回查**恰一次**，回查空或已 recovered=他实例已建+已恢复→只记日志终止，**绝不沿用任何创建侧副作用**（SSE/webhook/计数） | NotifyNode |
| F4 | 生产迁移收敛：CREATE UNIQUE INDEX 前 `DROP INDEX IF EXISTS`（清 CONCURRENTLY 失败残留的 INVALID 同名索引）+ `CREATE UNIQUE INDEX IF NOT EXISTS`；手册明确 Flyway 与手工索引**不并存**（生产禁扫 classpath 迁移或先删 V74/V75 再手工） | §9 手册 + V74/V75 SQL |
| F5 | 双实例放行清单补 MQTT 层：两实例实际订阅 client-id 必须唯一（`mqtt.client-id-suffix` 逐实例配置，默认空=单实例）；bus client-id 唯一不覆盖 MQTT 通道 | docs/HORIZONTAL-SCALE.md + 启动自检 |
| F6 | 模拟器 MQTT 模式（mqttPublish=true 经真实 topic 回环）列入双实例**不放行**范围：模拟器自发帧被入站链标 mqtt 来源，跨实例会自写 600s 让位标记；单实例+HTTP 直发模式不受影响 | §7 部署清单 + 让位 IT 用 HTTP 路径验证 |
| F7 | §8 验收分层化：结算前已落库遥测 / 已持久化告警 / 已确认 Kafka 事件 / 目标 HTTP 收件分别给通过标准；webhook 组切换须**订阅就绪（assignment 回调）后**才置 latest 起点切流；「告警不丢、重复≤2」改为按层断言 | §8 + OutboxRelay/AlertWebhook IT |
| F8 | 文档口径两处：DedupNode 实际口径=ruleId 非空才查、deviceId 为 null 时省略设备谓词（仍按整条规则抑制）；缓存陈旧上界以**最后一次陈旧回填**为 TTL 起点，不承诺提交后墙钟上界 | §1 V74 注记 + §5 表注 |

**残余项（记档，随批次交付声明）**：

| 项 | 边界与影响 | 验收标准（何时必须回来修） |
|---|---|---|
| READ COMMITTED 下扫描器互抢的语句快照竞态（V75 结算 / 停报恢复跨表窗口） | A 的结算/恢复 UPDATE 取快照后等行锁，B 提交新帧/新恢复，A 仍按旧快照写完；后果=会话被切碎一帧间隙、告警状态一次抖动，无资损方向；扫描侧 `pg_advisory_xact_lock(device_id)` 已并入编码把窗口压到帧级交错 | 单实例部署窗口=0；双实例下出现「充电会话 <60s 碎片」或「已恢复告警被反复恢复」类工单时，升级对应 UPDATE 的快照隔离（SELECT … FOR UPDATE 复验或 SERIALIZABLE） |
| V77 暂停后旧持有者仍可发送（token 未换时续租/写回可成功） | 线程暂停超 30s 后恢复仍发送一次；Kafka at-least-once 兜底，消费侧幂等（列表刷新） | 下游出现对重复工单事件敏感的消费方（如对外回调计费）时，改发送前 SELECT FOR UPDATE 复验租约 |
| 模拟器 MQTT 回环自让位（单实例） | 模拟器 mqttPublish 模式自发帧回来被标 mqtt 来源→给自己写 600s 让位→模拟数据断流；仅 dev/演示环境 | dev 环境启用 mqttPublish 且模拟数据断流时，给模拟器发布帧加来源标记（payload 前缀或专用 topic） |
| 设备级全序列化（开单/结算/遥测提交共享边界） | 门②要求的方向=SERIALIZABLE 或设备级 advisory lock 包住读窗+读数+费用输入；本批以「结算证据原子复验+扫描器 advisory lock」达到业务等价，未做全序列化 | 出现跨日结算金额争议（end_kwh 读取与新帧交错）时，把 finish() 整体搬进设备级 advisory lock 事务 |
| 策略评估指纹唯一性（「查最近一次→插入」非原子） | 多实例下输入变化后的首次评估各实例各落一条重复行（输入未变的后续运行按指纹跳过）；单实例零影响 | 双实例部署且策略评估历史出现重复行时，给评估插入加唯一索引或前置 LeaseLock（与 alert-timeout 同口径） |

> 以上残余在 docs/HORIZONTAL-SCALE.md 部署文档「残余限制」节同步登记。

### 横向扩展批次门④⑥⑦复审结果（2026-11-20）

> 三门全部 pass（无 blocker），major 转修正或 follow-up。日志：/d/Temp/claude/gate{4,6,7}-hscale-review.log。
> 门④（代码复审，claude/claude-sonnet-5-5）pass 0B/2M/6m；门⑥（测试复审，group/review-cheap）pass 0B/2M/5m；门⑦（交付复审，group/review）pass 0B/1M/4m。

**两个 major 已当场修复（复审定性：本批引入的回归，违背「不新增债」目标）**：

| # | 问题 | 修复 |
|---|---|---|
| M1（④⑦共报） | `WorkOrderService.recordEvent` 用 `Map.of` 构造 outbox 载荷，siteId/tenantId 为 null 时 NPE 回滚业务事务（旧 publisher 用 HashMap 容忍 null；V77 site_id 本就允许 NULL） | 改 HashMap 显式 put（backend/src/main/java/com/energy/workorder/WorkOrderService.java:271-279） |
| M2（④） | `NotifyNode` 总线开启后删了直连回退——`publisher.publish` 失败（Kafka 抖动）只记 error，urgent 告警站外通知静默丢失 | publish 失败回退本实例直连 SSE+webhook（backend/src/main/java/com/energy/alert/lf/NotifyNode.java:87-100；本实例是唯一创建者不构成重复，极端双发与 at-least-once 同口径） |

**follow-up 清单（三门 minor/major 未修项，按收益排序）**：

| # | 来源 | 项 | 触发条件 |
|---|---|---|---|
| FU1 | ⑥major | CacheGeneration 代际比较/防陈旧回填零测试覆盖（删掉保护全绿） | 下次动 ClusterSignals/缓存失效时补变异测试 |
| FU2 | ⑥major | OutboxRelay 编排层无测试（claim→renew→send→CAS 整环，含续租失败放弃发送） | outbox 出现投递异常排查时补 relay 级 IT |
| FU3 | ④minor | ClusterSignals.evict 在 afterCommit 同步 publishEvent 无 try/catch——监听器异常会 500 已提交请求并跳过后续 afterCommit 回调（TenantService 停用注销排在 evict 之后） | 任何 @EventListener 出现 NPE 时立即修（包一层 RuntimeException 捕获） |
| FU4 | ④minor | 驱逐信号突发静默丢弃（发送队列 32 AbortPolicy/接收 64 DiscardPolicy 仅 debug 日志），批量导入后他实例缓存靠 TTL（5min）收敛 | 批量导入设备/规则常态化时改 (cache,key) 合并或溢出全清信号 |
| FU5 | ④minor | 多个 @EventListener 包私有——被 CGLIB 代理的 Bean（如 @Cacheable）上字段可能为 null 导致失效静默失败 | 给涉及代理的 Bean 补失效集成测试或改 public |
| FU6 | ④minor | TelemetryBuffer.resolveDevice/DeviceProtocolCache 满额改不写入——新 SN 每帧查库（旧实现先放再清过期） | 遥测高吞吐场景缓存命中率下降时改最旧淘汰 |
| FU7 | ④minor+⑦minor | outbox 已发布行无清理任务（bus 关闭每事件留一行死行单调增长）；replay(id) 无调用入口（人工只能 SQL）——独立复审（2026-11-20）复核确认：全代码库无该表 DELETE、replay 仅 IT 调用 | 表超 10 万行或需要人工重放时补保留期清理+管理入口 |
| FU8 | ④minor | 新增 event= 日志键未登记 LogDiag PLAYBOOK（alert.event.publish.failed、workorder.outbox.*、lease.*、cluster.signal.*、simulator.yield.*） | 下次日志诊断迭代时统一登记 |
| FU9 | ⑦minor | HORIZONTAL-SCALE.md 升级步骤缺 F4 的「Flyway 与手工索引不并存」警示 | ✅ 已修复（2026-11-20）：升级步骤 4 已补警示句 |
| FU10 | ⑦minor | 策略评估指纹唯一性残余未按体例入 TECH-DEBT 账本（仅 PLAN #12 与代码注释提及） | ✅ 已修复（2026-11-20）：并入上方残余表（「策略评估指纹唯一性」行） |
| FU11 | ⑦minor | V74 头部注释「合并进保留行」与实际行为（仅置 recovered 不合并字段）不符 | ✅ 已修复（2026-11-20）：头注释改为「其余置 recovered（dedup-merge）；不合并字段、零物理删除」 |
| FU12 | ⑥minor | V74 保留排序测试里 ack 行恰为最小 id，ack 优先 vs id 优先不可区分；ack_time/id 决胜无用例 | 补一个 ack 行 id 更大的夹具 |
| FU13 | ⑥minor | ClusterSignalsIT no-echo 未显式证明（只消费队列首条） | 与 FU1 一并补 |
| FU14 | ⑥minor | AlertDedupRaceIT seed 写 product_template 未清理；ChargeSessionRaceIT 结算断言依赖共享库定价状态有顺序依赖风险 | 下次跑批前清理 |
| FU15 | ⑦minor | webhook 共享组名跨环境复用同一 Kafka 时互相瓜分消息（预发+生产共用集群场景） | 多环境共用 Kafka 时给组名加环境后缀 |
