# 复审：平台级未完成迁移批次（2026-11-03 15:10–16:19 改动）

**范围**：另一实现方的未提交改动——可观测（BusinessMetrics / OTel / @Observed）、多租户收口（ModuleAccessRules 重写 + ModuleCoverageValidator + 服务层守卫）、命令下发依赖反转、AI 策略离线评估（StrategyEvaluationJob / StrategyArbitrageEstimator）、TimescaleDB 基准，以及 PLAN-TOP-TIER / TECH-DEBT 的状态更新。约 45 个文件。
**审查方**：Claude（与实现方异源）。**结论：需修复后合入**——结构性设计扎实，但有 2 处正确性问题，且 PLAN 中 M1 / M4.4 的「✅ 完成」口径偏高。

## 实测验证（全部真实执行）

| 项 | 结果 |
|---|---|
| `mvn -o verify` | 单测 177/177、集成测试 70/70，BUILD SUCCESS |
| 新 jar 启动 | 19.8s 启动；`ModuleCoverageValidator: 129 个 /api 端点全部已归类`；空 OTLP_ENDPOINT 下启动正常，无 ERROR |
| 前端 E2E（对新后端） | 4/4 通过 |
| 写端点角色覆盖（静态扫描全部 Controller） | 62 个写端点，8 个无角色注解，均为合理例外（login/logout、EMQX authn/authz、设备 API-Key 上报、值班 ack/recover（已加 OpLog）、物模型 validate）——与实现方「62 写端点全角色化」口径一致 |
| `@Observed` | 生效：`energy.alert.evaluate` 带 `class/method` 标签（ObservedAspect 产出），已计 108 次 |
| traceId | 日志已为 32 位 W3C traceId |

## P1（应修）

### P1-1 告警规则列表对「无站点账号」放行（已复现）
- `AlertRuleService.list`（无 siteId 分支）：`if (visible != null && !visible.isEmpty())` 才加站点过滤 → 可见站点为**空集**时不过滤，返回本租户全部站点级规则。
- 复现：临时建无站点绑定的非管理员账号（CUT_TEST 角色）→ `/api/sites` 可见 0 个，`/api/alert/rules` 却返回 7 条，含站点 202/200 的 3 条站点级规则。账号已删除。
- 全库约定是 fail-closed：11 处写法为 `visible.isEmpty() ? Set.of(-1L) : visible` 或空集直接返回；只有 `AlertRuleService`（本批新写）与 `AlertRecordService`（存量）是 fail-open。
- 修法：空集时只返回 `siteId IS NULL` 的兜底规则；`AlertRecordService` 同步改为 `Set.of(-1L)`。补一条无站点账号的 IT。

### P1-2 策略套利估算器不看时段，评估结论无效（已实跑）
- `StrategyArbitrageEstimator.estimate` 只用 `chargeHours.size()` / `dischargeHours.size()`，价差恒取 `峰价 − 谷价`，从不检查这些小时是否落在峰/谷段；「容量无界」又让收益随小时数线性增长。
- 实跑（100kW，谷 0–3 点 0.30 元，峰 17–20 点 1.10 元，7 天）：谷充峰放 = 1568 元；**峰充谷放（亏钱策略）= 1568 元**；**全天同时充放 = 9408 元（6 倍）**。
- 后果：`improvementPct` 会把荒谬策略评为大幅提升；评估本应用于「灰度推进决策」。目前无自动晋级消费该结果，尚无运行时损害，但收益报告不可信。
- 另：评估任务不读任何遥测（类注释称「只读遥测」），7 天窗口只是乘数——参数不变时每天落一条相同记录。
- 这是收益口径，按 AGENTS.md 卡点 1 由人确认模型后再改：至少按小时价格取峰/谷（放电取所在小时价、充电付所在小时价）、按储能容量（kWh）封顶日放电量、计充放效率；补「反向策略收益 ≤ 0」「重叠时段不计」用例。

## P2（建议）

1. **遥测计数器把设备上报的 metric 名当 tag**（`BusinessMetrics.telemetryReceived`）：违反本类自己写的「禁止动态值做 tag」；metric 由设备上报、不在白名单内（MQTT 未加载 broker ACL 时可匿名伪造），可无限扩基数。当前已 9 个值（注释写 8 个）。改为去掉 tag 或映射到物模型白名单 + `other`。
2. **`pub("/api/devices/**")` 兜底让新增设备读端点绕过模块校验**：新端点 `GET /api/devices/{id}/strategy/evaluations` 落入该兜底，未开通 storage/evcs 的租户也能访问；覆盖校验器对此无能为力（兜底已「覆盖」）。补 `any("/api/devices/*/strategy/**", "storage", "evcs")`，并考虑把兜底换成显式读规则。
3. **TraceIdFilter 被 OTel 静默覆盖**：带 `X-Trace-Id: upstream-trace-abc123` 的请求，日志里是 OTel 生成的 traceId——上游透传失效、响应也不回传 traceId，排障无法对齐。删除该过滤器（改用 W3C `traceparent`），或让它把当前 span 的 traceId 写回响应头；同步更新 logback 注释。
4. **OTLP 装配是自找的复杂度**：问题源于 yml 里 `endpoint: ${OTLP_ENDPOINT:}`（「已设置但为空」满足 Boot 条件）；未设置时 Boot 本就不建 exporter。排除整个 `OtlpAutoConfiguration` 后丢了 headers/timeout/compression 与 service connection。建议删掉该 yml 行与排除项，生产用标准环境变量 `MANAGEMENT_OTLP_TRACING_ENDPOINT`；pom 注释与 TECH-DEBT 中「Boot 空 endpoint 仍建 exporter」的表述同步更正。
5. **`@Observed` 挂在逐帧热路径**：`ChainAlertEvaluator.evaluate` 每帧遥测一次，每帧一个 Observation + root span（冲刷线程无父 span）；配置 OTLP 后 10% 的帧变成导出 span。万站规模下开销与导出量过大——改为观测批量冲刷（flush）或用普通 Timer。
6. **基准口径**：①「写入 P95 <10ms」未测——实测的是一条服务端 `INSERT…SELECT generate_series` 的吞吐（320k 行/s），不是应用写路径的延迟，PLAN 却标 ✅；② 查询耗时为 `EXPLAIN ANALYZE` 的 Execution Time（不含规划/网络），0.07ms 即由此而来；③ 测试环境 PG 14.24 + TS 2.19.3，与部署镜像 `timescale/timescaledb:2.17.2-pg16` 不一致；④ 合成数据。建议 M1 改为「压缩率与聚合层加速已实证；写入延迟、端到端查询延迟未测」。
7. **账本口径**：TECH-DEBT 把「数据级多租户隔离未统一」记为已还，但原登记行仍在未还表；且实际仍有 P1-1 与 `list(siteId)` 分支无 tenant 过滤。PLAN M4.4「✅ 评估闭环落地」在 P1-2 修好前不成立。

## P3（小项）
- `MqttConnectivityMonitor`：mqtt.enabled=false 时 Gauge 恒为 0（监控会误报断连）；出站连接失败也会把 Gauge 置 0，而只有入站订阅事件能置回 1。
- `commandSent` 新增 `rejected` 值，`BusinessMetrics` 注释仍写 success|failed；mqtt 未启用时计为 failed 而非 not-sent。
- 评估落库两步写（`evaluate` 插入后再 `updateDetail` 读一次写一次），非原子；`detailJson` 里 `mode` 键装的是整段 params JSON。
- 评估窗口 `start = end − 7` 含两端为 8 个自然日，金额按 7 天计。
- 多处内联 FQCN 注解（`@cn.dev33.satoken.annotation.SaCheckRole(...)`、`@com.energy.system.aop.OpLog(...)`），与项目 import 风格不一致。

## 做得好的
- 命令下发依赖反转：device 域定义 `CommandEncoder` / `CommandTransmitter` 端口，iot 域适配器实现，消解 device↔iot 环且语义清晰；`CommandFrame` 与既有 `TelemetryFrame` 同在 device 域，方向一致。
- `ModuleCoverageValidator` 启动期 fail-fast，把「新接口忘登记 = 默认公共放行」变为启动失败，机制正确。
- `BusinessMetrics` 集中出口、命名空间统一；告警/命令/策略/遥测关键事件都有计数。
- 与本人上一轮告警改动合并无冲突：`AlertRule.MATCH_ORDER`、update 显式清空、create 租户内排序基线均完整保留，新增的租户归属校验（他租户按 404 处理）合理。
- 评估接口 `limit` 夹紧到 1–100，经 `getById` 做站点守卫；基准脚本凭据走环境变量，无硬编码。

## 本人侧遗留（顺带发现）
- 我上一轮新增的 `GET /api/system/users/me/menus` 落在 `any("/api/system/**", "admin")` 下：若租户关闭 admin 模块，该接口 403，前端菜单裁剪退化为不裁剪。应在其前登记 `pub("/api/system/users/me/menus")`。

---

## 修复记录（2026-11-03 晚，用户批准「按推荐全部处理」；未提交、未推送）

| 条目 | 修法 | 证据 |
|---|---|---|
| P1-1 | `AlertRuleService.list` 两个分支都按租户过滤，可见集为空时只返回 `siteId IS NULL` 兜底规则；`AlertRecordService.page` 空集改 `IN (-1)` | `EmptySiteScopeIT` 2/2；运行时临时无站点账号：只见 4 条兜底规则（admin 全量 7 条含 3 条站点级）、告警记录 0，账号已删 |
| P1-2 | 估算器重写为逐小时电价 + 容量封顶 + 充电侧效率的稳态日 SOC 仿真（模型经用户确认：容量 = 功率 × `eval-storage-hours` 默认 2h，效率 `eval-round-trip-efficiency` 默认 0.85，均可配）。复审中新发现并一并修正：估算参数改取执行引擎口径（模式字典默认 ← 策略覆盖）——界面下发的策略 params_json 只有 `{mode, deviceId}`，旧实现读不到时段而回退 TOU 谷峰，评估的不是会执行的策略；无时段参数的模式（需量保护等）跳过而不是硬算。评估任务：评估与明细一条 INSERT、输入指纹去重、窗口闭区间 N 天、detailJson 字段更正、javadoc 更正 | `StrategyArbitrageEstimatorTest` 12/12（手算期望）、`StrategyEvaluationJobTest` 7/7、`StrategyEvaluationJobIT` 1/1（真实 PG）、`StrategyServiceIT` 4/4；演示库真实电价只读预演：125kW/2h 标准套利 174.26 元/日（旧模型 525 元/日），反向策略 −233.82 元/日 |
| P2-1 | 遥测计数器去掉 metric tag，只留 source | 运行时 `energy.telemetry.received` availableTags = [source] |
| P2-2 | `any("/api/devices/*/strategy/**", "storage", "evcs")` 置于设备读兜底之前 | `TenantModuleInterceptorTest` 新增用例 |
| P2-3 | `TraceIdFilter` 排在观测过滤器之后，有 span 时把其 traceId 写回响应头 `X-Trace-Id`（不碰 MDC），无追踪上下文时兜底 | `TraceIdFilterTest` 3/3；运行时：响应头与日志同值、带 `traceparent` 时回传上游 traceId |
| P2-4 | 删 yml 空默认 endpoint、`OtlpAutoConfiguration` 排除项与 `OtlpExporterConfig`，回归 Boot 标准装配 | 新 jar 未设 endpoint 启动正常（无 ERROR） |
| P2-5 | `ChainAlertEvaluator` 去掉 `@Observed`，按冲刷批次记 `energy.alert.evaluate.batch` | 运行时 `energy.alert.evaluate` 已消失、batch 计时在产出 |
| P2-6 / P2-7 | PLAN M1 改为「压缩与聚合加速已实证；写入/端到端查询延迟未测」，M4.2/M4.4 按实现更正；TECH-DEBT 多租户/模块规则/OTLP/估算器条目对账去重；platform-ops、REQUIREMENT-ALIGNMENT 的 traceId 口径更正 | 文档 |
| P3 | MQTT Gauge 仅 `mqtt.enabled=true` 注册、只认入站适配器的失败事件；`COMMAND_SENT` 注释补 rejected；FQCN 注解改 import；评估两步写/窗口天数/`mode` 键（并入 P1-2） | 运行时 mqtt 关闭时无 `energy.mqtt.connected` |
| 本人遗留 | `pub("/api/system/users/me/menus")` 置于 `/api/system/**` 之前 | `TenantModuleInterceptorTest` 新增用例；运行时普通角色账号 200 |

**回归**：`mvn -o verify` 单测 198/198、集成测试 73/73，BUILD SUCCESS（另单跑新增 `StrategyEvaluationJobIT` 1/1）。前端本轮未改。

### 第二轮（Kimi K3 复审意见 → 修复）
Kimi 结论「需修复后通过」，确认了 SOC 仿真与稳态不动点的数学正确性；意见逐条处理如下（复审原文见 review_req/resp_kimi_r4）：

| 条目 | 处理 |
|---|---|
| P1-1 告警记录无租户过滤 | 已修：page 加 tenant_id 过滤；ack/recover 对他租户记录按 404（无站点记录 assertSiteVisible(null) 不设防，租户校验是其唯一护栏）；`AlertRecordTenantIT` 2/2 |
| P2-1 旧 6 参 evaluate 天数少 1、baselineId 被忽略 | 部分采纳：end−start 是**半开区间**口径（存量 IT 以 10-01→10-30 断言 29 天定义了它），非闭区间少算；按「测试只许增不许减」保留口径，javadoc 写明 [start, end) 与 baselineId 不落库、标 @Deprecated 指向 7 参版本；生产路径只用 7 参版本 |
| P2-2 pct 截断与执行引擎不一致、指纹漏判 | 部分采纳：估算器保留物理截断 0–100；指纹改为同时纳入**原始配置参数**（TreeMap 排序防 Map.of 迭代序随 JVM 漂移）与实际采用参数，150→100 这类截断等价改动也会重评；assumptions 写明截断口径；未在执行引擎侧加 clamp（会改下发命令参数语义，交用户决定）。补 150→100 重评用例 |
| P2-3 /strategy 本身是否被 /strategy/** 覆盖存疑 | 已证：补反向用例（dashboard 租户 GET /api/devices/12/strategy 被拒），AntPathMatcher 下 /** 匹配零段 |
| P2-4 灰度比例未纳入口径 | 文档声明：assumptions/PLAN 写明金额为全站容量潜力口径、未按 canaryPct 折算（两侧同口径，改善比例不受影响） |
| P3-1 conflictHours 含未定价小时 | 已修：先剔未定价再判冲突 + 用例 |
| P3-2 金额舍入差 0.01 | 已修：收益/成本先各自到分，日套利 = 两者相减（手算期望值不变） |
| P3-3 traceId 合法字符过宽 | 已修：收窄到 [A-Za-z0-9._-]{1,64} + `gw\|INFO\|forged` 拒收用例 |
| P3-4 时区 | 未改：cron 与 LocalDate.now() 同用 JVM 默认时区，窗口日期只是标签 |
| P3-5 FQCN | 本轮新写文件已改 import；存量 Jackson 全限定名按最小改动不动 |
| P3-6 时段查询无排序 | 未改：与计费引擎同口径（都不排序）；只在估算侧排序反而会与计费各取各的首个命中；重叠时段属配置错误，建议费率保存校验拦截（另行处理） |

**修复回归**：`mvn -o verify` 单测 199/199、集成测试 77/77，BUILD SUCCESS；新 jar 运行时复验 13/13。


### 第三轮确认（Kimi K3）
结论：**代码层面的上轮必须修项全部闭环**；唯一阻塞项是「另一实现方修改了已应用的迁移 V5/V8/V17」——该改动**不是本轮修复引入的**，是并行实现方对 dev 库已有迁移的就地修改（dev 库启动失败由我用 history 表两行 checksum 更新临时修复，等同 flyway repair；fresh 库的 mvn verify 全绿不受影响）。V5/V8/V17 改动本身（TimescaleDB 2.19 兼容、migrate_data、压缩超表跳过 RLS）方向合理，但属 AGENTS.md 卡点 2（DDL），留给用户决定：要么接受「已应用迁移就地修改 + 各存量环境执行 flyway repair」，要么让实现方把改动改为新增 V24 迁移并还原 V5/V8/V17 原文。
P3 建议（均不阻塞）处理：mustGet 依赖的 tenant_id NOT NULL 由 `AlertRecordTenantIT.tenantColumnStaysNotNull` 钉住；assumptions/PLAN 的灰度口径措辞改为「报告的是全量潜力改善比例，灰度实际观察改善约按 canaryPct 折算」；执行侧 clamp 与费率时段重叠校验留作后续项。
终态回归：`mvn -o verify` 199 + 78 全绿；最终 jar（21:43）启动干净，运行时 13/13。

### 第四轮（Claude Opus 5.5 同源复审）
用户要求换 Opus 5.5 再审一遍。审查方与实现方同源（均为 Claude），定位是对 Kimi K3 异构复审的补充，重点核查上一段续做（路由模型 group/deck-auto 完成）的改动及其结论。方法：逐文件读终态代码 + 独立暴力实现随机对拍 + 全量回归 + 运行时复验 + 前端 E2E。

**结论：代码主体正确。本轮修 3 处，另有 3 项交用户决策。**

| # | 级别 | 问题 | 处理 | 证据 |
|---|---|---|---|---|
| 1 | P2 | `OtlpExportIT` 是全部 IT 中唯一另起完整应用上下文的。Sa-Token 把 `StpInterface` 存在全局静态（SaManager），它一启动就换成自己的 bean，同 JVM 后续 IT 的鉴权实际走它的连接池：加 `@DirtiesContext` 时池被关 → 4 个 IT 连锁 500；上一段去掉注解后"全绿"只是池还活着，隐患仍在，注释里"销毁的上下文被后续 IT 命中缓存"的解释不成立。它的定时任务与导出器还会在测试结束后继续运行（IT 日志 6 条 `Failed to export spans` 即此来源） | 改写为 `OtlpTracingExportTest`：`ApplicationContextRunner` + 真实 application.yml/application-dev.yml，只装配三个追踪自动配置，不起应用上下文；删除 `OtlpExportIT` | 3/3（约 2 秒）：不配 endpoint 不建 exporter；配置后假 collector 实收 protobuf；空串 endpoint 启动失败且根因为 `Invalid endpoint, must start with http:// or https://`。全量 IT 期间只建 1 个连接池，导出报错 0 条 |
| 2 | P3 | 估算金额恰落半分（如 591.515）时舍入方向由 double 末位噪声决定：2 万组随机用例中 74 例日套利、22 例电量合计与十进制复算差 0.01，与"detail_json 可复算到分"不符（结果确定、不影响排序） | 每小时电量量化到 1e-6 kWh 后再累加与计价；assumptions 写明计价规则 | 独立暴力实现（从空电池逐日迭代到日末=日初，再算一天）随机对拍 10 万组：日套利、取电量、放电量**零偏差**（覆盖冲突小时、未定价小时、越界小时、越界比例、效率 0.7–1、时长 0.5–4h） |
| 3 | P3 | 第二轮表格中 `gw\|INFO\|forged` 未转义，拆坏表格行 | 已转义 | — |

**核实无误（读码 + 实证）**
- 稳态不动点：对拍证实二分结果等于"从空电池逐日迭代"的收敛点。另：不动点构成区间时，区间内部无截断、各小时电量相同，套利与取哪个解无关。
- 评估任务：单条 INSERT、指纹含原始配置与实际采用参数、闭区间天数、基线选择、跳过原因，终态代码与测试一致。
- 多租户：告警记录唯一入口是 `AlertRecordController`，`page/ack/recover` 都先校验租户，`tenant_id` NOT NULL 有测试钉住。
- 冲刷批次计时只覆盖评估循环；MQTT 监控只认入站适配器；`TraceIdFilter` 白名单与过滤器顺序正确。
- 运行时：当前后端零导出尝试，实证"不配 endpoint 不建 exporter"。
- 文档计数：`StrategyEvaluationJobTest` 实为 8 个（PLAN/TECH-DEBT 原写 7/7），已更正；TECH-DEBT 评估调度多实例条目补充去重后的残余范围。

**交用户决策**
1. **V5/V8/V17 就地修改（另一实现方，卡点 2）**——对 Kimi 建议的补充：据另一实现方在云主机冷部署中的实测，原版 V5 调用的 `create_continuous_aggregate()` 在 TimescaleDB 2.19 不可用、原版 V8 对压缩超表开 RLS 报错，新建 TimescaleDB 库会卡在 V5，所以**"还原原文 + 新增 V24"走不通**（V24 跑不到）。已核对三份脚本的纯 PG 分支与原版语义一致（V5 的 ELSE 分支 80 行逐字相同；V8/V17 无扩展时执行原语句），已迁移的纯 PG 库只差校验和。建议：保留就地修改，把 `flyway repair` 列为每个存量环境的**发布前置步骤**。
   - 影响范围：dev 库已修（V8/V17 两行）；**云主机 8082 库**按 DEPLOY-REPORT 是在无 TimescaleDB 时用原版 V1–V22 迁移的，history 里是 V5/V8/V17 旧校验和，**直接部署当前代码会启动失败**，须先 repair；全新库不受影响。
   - 回滚：git 还原三份脚本后再执行一次 repair（dev 库 V8/V17 旧校验和为 −373239223 / 2094265736）。
2. **`fix_checksum.py`**（仓库根目录，另一实现方留下）含 dev 库明文密码，未被 gitignore，提交前须删除。
3. **dev 库测试残留**：复验脚本留下 6 个已逻辑删除的临时账号（review_nosite、review_nosite2、review_ns_× 4；deleted=1、无角色关联），无功能影响，需要时可物理删除。

**异源确认（Kimi K3，第五轮，只审本轮两处新改）**：结论「通过」，无 P0/P1；确认量化只作用于计量口径、不反馈 SOC 轨迹，runner 测试无全局污染、`forceFlush` 后无竞态。采纳其两条 P2（均为新测试的稳健性）：
- runner 移除系统环境变量与系统属性源：生产用 `MANAGEMENT_OTLP_TRACING_ENDPOINT` 配置导出，构建机若导出该变量（或 `SPRING_PROFILES_ACTIVE`），「不配 endpoint」用例会随机器漂移。已在导出这两个变量（endpoint 指向任意地址、profile=prod）的环境下实跑 3/3 通过。
- Kimi 怀疑 application-dev.yml 未被加载：实际由 application.yml 的 `spring.profiles.active: dev` 带出，现已在用例中断言 dev profile 生效、且只在 dev 文件里定义的数据源地址可读，不再靠推断。

P3 文案一并处理：假设清单与代码注释写明量化舍入为 HALF_UP、充电先折算到电网侧再量化、复算须重跑同一算法（两位小数的电量合计与金额不能直接互推）；测试注释写明覆盖边界（导出链；Micrometer 桥接由运行时复验覆盖；改 gRPC 传输需调整断言）。

**终态回归**：`mvn -o verify` 单测 202/202、集成测试 77/77，BUILD SUCCESS（单测 +3 为 OTLP 装配测试，IT −1 为被取代的 OtlpExportIT；IT 期间导出报错 0、只建 1 个连接池）；最终包 22:44 启动正常，运行时 13/13，前端 E2E 4/4（含告警上报 → 界面确认全链路）。