# 全库复核与分阶段优化计划

日期：2026-11-13  
代码基线：`17fbe6b`（分支 `异构复审`）  
本轮范围：后端业务、安全边界、遥测与策略、Web/mobile、CI 与部署；只做审查和计划，不修改业务代码、不部署。

## 1. 结论与目标

**需要继续调整，但优先做正确性和交付可靠性收口，不建议直接启动旧计划中的全部平台化功能。** 当前工程有可复用的模块化单体、真实接口、计费溯源和自动化测试基础；尚不能以现有测试全绿推导生产就绪、真实设备控制闭环或万站容量达标。

本计划以“单体部署、真实业务试点、多租户/多站点正确隔离”为近期目标。若实际目标仅为演示，生产部署任务可后移；若要正式结算或真实设备控制，相应验收门必须提前完成。现阶段保留现有架构，不预设微服务、数据库 RLS、消息队列或 RL 是必选项。

审查方式：代码路径与配置交叉核对，结合已有测试源代码和报告；并行复核后端业务与客户端/部署。并非逐行形式化证明，也未访问真实生产环境或重新执行全量测试。

### 测试证据边界

- 当前 `backend/target/surefire-reports` 合计 175 个用例，`failsafe-reports` 合计 66 个用例，均无失败/错误/跳过；分别有 35、25 个报告文件。它们是已有报告汇总，不是本轮新跑出的结果。
- `BillingEngineIT.java` 最后修改时间为 11:41:35，编译后的 `.class` 为 11:40:45，报告为 11:42:07。最后一次直接运行 Failsafe 未重新编译最新断言，因此不能用这份通过报告证明最终源代码已验证。
- 文档“26 个 IT 类”应更正为当前报告的 25 个；上一轮“补齐 discarded 断言”的说法也需撤回，目前未找到该断言。
- 修复后的验收必须从干净编译开始执行 `mvn -B clean verify`，保留本次构建对应的源码版本、UT/IT 报告。前端此前 27 个测试通过的记录可作为历史基线，不替代本轮之后的验证。

## 2. 已确认问题与任务卡

优先级：P0 = 对应生产能力启用前的放行门；P1 = 近期应修的正确性/可靠性问题；P2 = 后续交付质量和体验改善。P0 不代表已证实线上发生事故。

### R01 / P0：生产初始化隔离演示种子和默认账户

**证据**：`backend/src/main/resources/application-prod.yml:14` 加载全部迁移；`backend/src/main/resources/db/migration/V2__seed_data.sql:5` 创建公开默认凭据的超级管理员；`backend/src/main/resources/db/migration/V4__demo_seed.sql:39` 起插入演示站点、设备和遥测。关闭运行时 simulator 不会阻止 SQL 种子运行。

**影响**：全新生产库包含演示经营数据和默认账户，报表/业务处理可能消费虚构数据，部署者仅配置数据库密码不足以消除应用默认登录入口。

**实施**：设计兼容现有 Flyway 历史的生产基线、开发种子和管理员 bootstrap 分离方案；区分新库初始化与存量库升级。不得直接改已执行历史迁移、修改 checksum 掩盖变化，也不得无依据批删存量数据。

**验收**：新 prod 库无演示账户/业务数据，默认凭据不可登录，初始化管理员由受控流程产生；现有库升级通过 Flyway 校验，真实数据保留。部署和凭据操作另走授权流程。

### R02 / P1：Redis 熔断必须真正经过拦截器

**证据**：`backend/src/main/java/com/energy/device/service/TelemetryService.java:74` 在同一实例内部调用 `writeStateWithBreaker`；注解位于该文件 `:94`。项目使用 Spring AOP 代理，未配置 AspectJ 编织。同类自调用绕过注解代理。

**影响**：Redis 故障时仍逐次尝试写入并等待失败，外层 catch 能保住异常降级，却不能证明断路器开闸阻止后续访问。存在状态 gauge 不等于熔断路径生效。

**实施**：将状态写入拆到独立 Spring bean，或使用显式 CircuitBreaker 包装执行；保留遥测先入队的语义，明确错误与开闸两类计数。

**验收**：从真实 `report` 入口连续注入 Redis 失败，验证 CLOSED→OPEN→HALF_OPEN→CLOSED；OPEN 期间底层 Redis 调用不增加；遥测仍可落库。当前 `backend/src/test/java/com/energy/device/service/TelemetryServiceMetricsTest.java:33` 是直接调用 fallback，`backend/src/test/java/com/energy/integration/TelemetryMetricsIT.java:87` 只断言 gauge 存在，均不能替代此用例。

### R03 / P1：遥测停机排空与异常重试收口

**证据**：`backend/src/main/java/com/energy/device/service/TelemetryBuffer.java:312` 的销毁方法只等待队列变空，最多等待 2 秒，没有主动调用 flush；`:210` 在数据库事务提交前更新心跳节流内存状态。

**影响**：若停机时调度已停止而队列还有数据，等待结束仍会丢残余帧；数据库写入回滚后，内存节流状态可能让下一轮成功重试暂不更新心跳。

**实施**：明确停止接收、停止调度与排空顺序；有限时主动排空并处理在途 flush，超时/失败给出剩余帧数；心跳节流状态在提交后推进或失败时撤销。保留已声明的 QoS0 边界，不以此承诺断电零丢失。

**验收**：有残余队列且无定时任务时关闭应用能排空；DB 持续故障时按上限退出并可观测；事务回滚后重试能更新心跳。需要断电零丢失时再单独评估持久队列。

### R04 / P1：指标与实际结果一致，补故障而非只补计数调用测试

**证据与场景**：

- `backend/src/main/java/com/energy/ai/strategy/StrategyService.java:124`、`:153`、`:176` 在事务提交前增加计数；后续异常/提交失败时 DB 回滚，成功迁移计数不能回滚。
- `backend/src/main/java/com/energy/ai/strategy/StrategyExecuteService.java:218` 逐条落日志，却在 `:221` 全部完成后一次计数；第 N 条插入失败时，前面已持久化的动作未计入。
- `backend/src/main/java/com/energy/device/service/TelemetryBuffer.java:139` 不检查 `poll()` 返回值就计丢弃。队列最初满、随后被消费者排空时，可能记入并未发生的丢帧；`:120` 的 `volatile long++` 也不是原子更新。
- `backend/src/test/java/com/energy/integration/BillingEngineIT.java:119` 将任意异常算预期冲突；没有同步屏障保证冲突一定发生，也没有 discarded 场景。

**实施**：先定义“尝试/已提交/已持久化”的计数契约；成功迁移在提交后计数，动作按实际成功持久化数统计，丢弃仅计真实移除或入队失败；测试通过屏障和指定异常控制竞争，覆盖 stale worker 的 discarded。

**验收**：回滚不增加成功数；部分写入与计数一致；并发排空不虚增 dropped；冲突、复用、失败、过期执行者失去完成权分别有确定性断言。`accepted − dropped = persisted + queued + inFlight` 只作为明确单位、稳定采样条件下的核对式。

### R05 / P1：CI 覆盖真实修改范围，依赖可复现

**证据**：`.github/workflows/ci.yml:7`、`:9` 只监听 backend/workflow；`:52` 前端只构建，不执行 vitest；没有 mobile job；`:33` 只上传 Surefire 报告。`backend/src/test/java/com/energy/integration/AbstractIT.java:46` 使用本机 Redis，而 CI 没有提供 Redis service。

**实施**：补 frontend/mobile/deploy 触发路径和合适的 job 条件；后端 clean verify；前端类型检查、构建、vitest；mobile 类型检查和 H5 构建。提供 test profile 和独立 Redis service，正常运行与依赖故障分开验证；上传 UT/IT 两类报告。

**验收**：纯 Web/mobile PR 均触发对应检查；有意引入类型错误或单测失败能够阻断；干净 runner 无本地 .env 可复现，测试明确验证 Redis 正常路径，而不是依靠 fail-open 通过。

### R06 / P0（启用 MQTT 前）：认证配置与接入链路一起交付

**证据**：`docker-compose.yml:34` 的 EMQX 未加载认证授权配置；`:55` 的后端未配置 MQTT；`backend/src/main/resources/application.yml:74` 默认关闭 MQTT。已有 `deploy/emqx/emqx-auth.hocon:18`、`:40` 的 authn/authz 样例，但 `docs/operations/platform-ops.md:75` 仍引用旧 `/verify`。

**实施**：提供可选 MQTT profile，明确 broker 地址、平台凭据、设备认证/主题授权和网络边界；统一部署文档。保留默认关闭状态，先用隔离环境验证再部署。

**验收**：真实 EMQX 拒绝匿名和跨 SN 发布；合法设备上报入库，平台命令订阅成功；不能仅测 HTTP 回调就标记 MQTT 全链路完成。

### R07 / P1（试点上线前）：把指标变成可用监控

**证据**：`backend/src/main/resources/application-prod.yml:30` 仅暴露 health，Compose 无 Prometheus/Grafana。生产默认不能抓取新增业务指标。

**实施**：先完成 R02/R04，再提供本地可复现监控 profile、内部管理端口/网络方案、抓取配置、Dashboard JSON 与告警规则。对遥测丢弃/写失败/水位持续升高、计费失败、策略异常建立最小告警集；阈值基于试点基线设定，处理无流量/无序列场景。

**验收**：本地 Prometheus 抓到实际序列；规则经 `promtool check rules` 与规则测试验证；故障注入产生预期告警并能恢复；公网不直接暴露管理端点。生产部署仍需环境验证，但准备配置并不需要等待生产环境。

### R08 / P2：移动端联调与多站点收益体验

**现状纠正**：mobile 已有真实 `uni.request`、登录、设备查询、状态查询和策略提交，不能再标为“纯壳”。参见 `mobile/src/api/request.ts:82`、`mobile/src/api/auth.ts:29`、`mobile/src/components/StrategySwitch.vue:82`。

**缺陷证据**：`mobile/src/pages/revenue/report.vue:127` 固定使用第一个站点，页面没有站点选择器；`mobile/src/api/revenue.ts:39` 默认查询 31 条，展示应明确时间范围和汇总口径。

**实施**：复用已有接口，补站点选择/站名、查询区间/分页、无权限/空/错误状态；处理切换期间旧请求覆盖。联调登录失效、设备详情、策略切换及收益页面。

**验收**：两个不同收益的站点可切换且结果正确；不可见站点不可选择；区间合计与查询范围一致；策略 UI 明确这是站点模式配置成功，不宣称设备已经执行。

### R09 / P2；真实控制前升级为放行门：策略建议与执行边界

**证据**：`backend/src/main/java/com/energy/ai/strategy/StrategyExecuteService.java:55` 默认关闭执行，`:32` 明确仅 dry-run；`:126`、`:139`、`:144` 跳过部分不可执行策略，但 `:100` 已先按 canary 分配设备，可能使被分给不可执行 canary 的设备失去 active 动作。`backend/src/main/java/com/energy/ai/service/DispatchOptimizer.java:50` 仅使用功率/时段/净负荷约束，未纳入电池 kWh 容量、SOC 和效率，收益是简化估算。

**实施**：当前阶段如实区分“模式已保存、计划已生成、演练日志已落库、设备已确认执行”；增加 canary 可执行性校验或明确故障回退策略。若进入真实控制阶段，再设计容量/SOC/效率/功率边界、命令幂等、超时、设备确认和停机联锁，不直接把 dry-run 的日志写入替换成下发。

**验收**：无效 canary 不悄悄造成动作空洞；演练不触发物理控制；约束缺失时不把估算称作可执行收益保证。真实控制以模拟设备和现场验收为单独里程碑。

### R10 / P2：文档和交付证据统一

**证据**：`PLAN-TOP-TIER.md:15` 仍说日账单无溯源，与同文档 `:140` 的已实现说明相矛盾；`:184` 标题仍说灰度未接运行时，`:185` 又说明已接；`TECH-DEBT.md:83` 的 mobile 纯壳描述已过期。

**实施**：以本次代码基线建立能力清单，每条区分“实现/自动化验证/真实环境验证/待产品决策”，附证据和最后核验时间；历史报告保留原时间，不把旧数字覆盖成新测试结果。先更新当前计划和债务表，避免再用旧状态推导新任务。

**验收**：当前文档不同时宣称同一能力已完成和未实现；生产监控、MQTT、mobile、dry-run、测试数量均能追溯到对应证据。

### R11 / P1（多站点使用前必须修）：按资源 ID 入口补齐站点授权

**证据**：`backend/src/main/java/com/energy/device/service/DeviceInstanceService.java:68` 的详情仅 selectById，`:131` 更新未校验源/目的站点；`backend/src/main/java/com/energy/device/service/DeviceCommandService.java:55` 下发只查设备与在线状态。`backend/src/main/java/com/energy/tariff/service/TariffSchemeService.java:58`、`:71`、`:99` 的列表/详情/修改无归属校验。现有 MyBatis 插件仅分页，登录拦截与模块开通检查不能替代资源授权。

**影响**：即使仅一个租户，限定在站点 A 的用户仍可能按 ID 读取 B 的设备；站点 A 的管理员可触达 B 的设备修改/命令和费率修改路径。这不是只在未来多租户场景才存在的问题。

**实施**：在服务层对读取的资源校验站点；迁站同时验证原站点和目标站点；全局默认费率 `siteId=0` 单独明确管理权限。区分用户调用与受控后台设备链路，避免直接增加 ThreadLocal 校验后破坏无人登录的合法后台任务。同步清理旧债账，`DeviceLifecycleService.scrap` 已校验站点，不应继续列作缺陷。

**验收**：两站点下普通用户、站点管理员、超管分别覆盖详情、状态、修改、命令、费率；越权返回 403，数据库和 MQTT 均无副作用；合法后台链路仍可工作。

### R12 / P1：计费幂等复用之前必须鉴权

**证据**：`backend/src/main/java/com/energy/billing/engine/BillingJobService.java:92` 未校验站点，`:106` 直接返回已成功任务；真实计算没有执行，末端日/月账单服务的权限检查也不会执行。`backend/src/main/java/com/energy/billing/controller/BillingController.java:56`、`:88` 将任务记录返回客户端。

**影响**：站点 A 的管理员请求 B 已成功的同账期/版本任务，可能获得任务与金额摘要。

**实施**：在所有面向用户的任务入口、幂等查询之前校验站点权限，统一处理任务状态查询/重试等相同边界；不要仅依靠 executor 内校验。

**验收**：预置 B 的 success 日/月任务，以 A 的管理员请求复用必须 403 且不返回金额、操作人或错误摘要；合法复用保持幂等。新任务和正在执行任务同样不能越权创建/读取。

### R13 / P1（正式结算前必须修）：月汇总补日不能绕过锁账

**证据**：`backend/src/main/java/com/energy/billing/engine/BillingJobService.java:69` 只在日任务外层检查锁账；`backend/src/main/java/com/energy/billing/service/BillMonthlyService.java:119` 自动补缺日，在 `:133` 直接调用日账单写入；`backend/src/main/java/com/energy/billing/service/BillDailyService.java:59` 没有锁账检查。现有账期状态机允许数据不齐时进入 locked。

**影响**：已锁账月份缺少日账单时，月汇总仍可补写锁定日期，违反现有“locked 禁止补算”约定。

**实施**：将锁账约束落到日账单写入边界，明确锁定时完整性策略；生成与锁定应有事务/锁协调，避免先查未锁、随后被锁、最后仍写入的竞态。保持未锁账自动补齐行为。

**验收**：locked 月缺日时汇总拒绝，不新增日账单、快照或月单；未锁月可补齐；受控并发下锁定后没有越界写入。此项为已有契约修复，不应延期到红冲/发票新功能。

### R14 / P1：多条告警规则命中结果必须确定

**证据**：`backend/src/main/java/com/energy/alert/lf/ThresholdNode.java:55` 遍历规则，`:63` 首次命中即返回，`:81` 查询无排序；`backend/src/main/java/com/energy/alert/engine/ChainAlertEvaluator.java:49` 任一后续节点不执行即停止整条链。

**影响**：全局温度 >45 的 important 规则先返回时，设备温度 >80 的 urgent 规则可能永远不执行；已有普通告警的去重也会吞掉新严重告警。

**实施**：推荐逐规则评估、逐规则去重；若产品只允许一条告警，则在实施前明确设备/站点优先级、严重性和稳定排序的选择契约。规则语义调整与租户隔离 R15 一并设计，避免重复改造。

**验收**：同一温度 95 同时命中上述两条规则，两种插入顺序得到相同结果；已有普通告警不阻止新严重告警；恢复/再次触发保持正确。

### R15 / P0（多租户告警启用前）：异步事件显式携带可信租户归属

**证据**：`backend/src/main/java/com/energy/device/service/TelemetryBuffer.java:193` 的告警事件仅携带 site/device/metric/value；`backend/src/main/java/com/energy/alert/engine/ChainAlertEvaluator.java:46` 从线程上下文取租户，`:69` 无上下文时默认 1；`backend/src/main/java/com/energy/alert/lf/ThresholdNode.java:81` 查规则无租户过滤，`:89` 仅匹配站点/设备。

**影响**：tenant=2 的设备在无登录上下文的定时 flush 中触发告警，会写入 tenant=1；其他租户未限定站点/设备的全局规则也可被串用。单租户不会暴露此问题。

**实施**：从可信设备/站点归属构造异步事件租户，不信任设备自报租户；规则查询与缓存以 tenant+metric 隔离；如需平台全局规则，显式定义权限与作用域，不用 null 模糊兼容。

**验收**：两个租户相同 metric、不同阈值，在无登录上下文的 flush 中匹配各自规则并写入正确 tenant_id；租户级全局规则不影响另一租户。涉及事件接口/存储的方案走对应评审门。

## 3. 实施顺序与依赖

| 阶段 | 工作 | 依赖与退出条件 |
|---|---|---|
| A：安全与验证基线 | R01 初始化、R05 CI、R11/R12 资源与计费授权；多租户试点加 R15；干净重编译验证 | 新 prod 初始化安全；权限矩阵通过；CI 在干净依赖上执行并保留报告 |
| B：核心正确性与可靠性 | R13 锁账、R14 告警、R02 熔断、R03 停机/心跳、R04 指标 | 锁账与告警回归通过；故障注入与并发用例通过；统计口径与业务提交一致 |
| C：试点交付闭环 | R06 MQTT（若使用）、R07 监控、R08 mobile、R10 文档 | 核心真实链路可演示；告警可触发/恢复；客户端无“保存即执行”的误导 |
| D：按需求扩展 | R09 真实控制，以及容量/结算扩展 | 有明确产品需求、设备条件和业务口径后单独评审 |

独立任务可并行，修改同一业务链路的任务按依赖串行。计划粗估 A–C 为 **3–5 周有效工程时间**（单人实现加独立复审，不含外部环境等待）；权限边界修复范围、生产迁移兼容性和 MQTT 联调可能扩大工期。此为排期量级，不是交付承诺。每个阶段完成后以实测结果重估下一阶段。

执行应按工作区协议拆任务卡：安全/存储/并发/API/schema 改动走重流程和跨模型复审；内部小改走快流程。测试与实现同步完成，独立复审确认后才能标记通过。公共接口/schema、真实凭据和生产部署动作在实施方案具体化后按权限执行，本计划本身不执行这些动作。

## 4. 暂缓项及重启条件

| 项目 | 当前决定 | 重启条件 |
|---|---|---|
| 全量 i18n | 暂缓，保留现有基座 | 明确双语/海外交付；从关键业务页逐步迁移 |
| OTel | 暂缓，不因单体就认定永远无价值 | HTTP→MQTT/外部模型/后台任务存在定位需求，或日志和现有指标不能解释延迟 |
| 微服务、Seata、多活 | 暂缓 | 有隔离部署、容量或可用性指标证据；先明确 RTO/RPO |
| RL/自动自学习 | 暂缓 | 数据质量、离线基线、样本量与上线回退满足要求 |
| TimescaleDB 深化/冷热分层 | 先补真实扩展环境验证与代表性负载基线，再决定迁移 | 查询/存储测量证明瓶颈；纯 PG 测试不能证明 Timescale 连续聚合和压缩分支 |
| 发票税务、红冲、月账单完整溯源 | 正式结算需求确定后单独计划 | 财务口径和验收样例确认；若已用于正式结算，应提前为上线门 |
| 断电零丢失持久队列 | 暂缓新增中间件 | 业务明确不接受现有 QoS0，或丢帧测量超出容忍度 |

## 5. 统一完成标准

1. 每个已确认缺陷至少有一个能暴露原问题的有效测试；并发测试有确定的交错控制，避免依赖概率。
2. 干净编译后的后端 verify、前端类型检查/构建/vitest、mobile 类型检查/H5 构建全部通过，报告绑定提交。
3. 多租户/多站点权限、计费一致性、Redis 故障、遥测停机和依赖故障分别验收；不能靠 happy path 的总用例数替代。
4. 新库初始化、存量库升级和回滚/恢复方案可复现；生产数据与凭据不用于随意测试。
5. 在已声明范围内完成真实 EMQX/监控/客户端联调；未测环境明确保留待验收状态，不写“已完成”。
6. 文档、UI 与实际能力一致；设备策略 dry-run、简化收益估算和正式结算边界都有明确描述。
