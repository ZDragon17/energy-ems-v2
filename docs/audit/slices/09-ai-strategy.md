# 切片9：AI 策略 / LLM / 计算（虚拟点位）

范围（只读审计）：
- 后端：`backend/src/main/java/com/energy/ai/**`（controller / llm / model / service / strategy + mapper）、`backend/src/main/java/com/energy/compute/**`
- 前端：`frontend/src/views/strategy/**`、`frontend/src/views/compute/**`、`frontend/src/api/ai.ts`、`frontend/src/api/computedPoint.ts`（及被复用的 `frontend/src/components/StrategyPanel.vue`、`frontend/src/components/ai/*`）
- 迁移：`V24__virtual_points.sql`、`V25__computed_point_ts_align.sql`、`V29__computed_point_unique_partial.sql`；关联 `V9__m4_strategy_service.sql`（策略表）、`V14__chain_closure_config.sql`（strategy_mode 字典 + site.pv_capacity_kw/storage_power_kw）
- 配置：`backend/src/main/resources/application.yml`（`energy.ai.llm.*`、`energy.strategy.*`）、`application-dev.yml`

规模：**13 个 HTTP 端点**（AiController 5 + DeviceStrategyController 3 + ComputedPointController 5）；**本切片自有 4 张表**（dispatch_strategy、strategy_evaluation、strategy_mode、computed_point）+ 11 张只读依赖表；**2 个 @Scheduled 任务**；**1 个出向 HTTP 依赖（OpenAI 兼容 LLM 网关）**；本切片无 MQTT topics / Kafka topics / WebSocket 通道（仅经 `DashboardQueryService` 间接读遥测表）。

---

## 1. 功能清单（用户视角）

| # | 功能 | 用户看到的效果 | 入口 |
|---|---|---|---|
| F1 | 次日负荷预测 | 24 点负荷曲线 + 口径（工作日/周末加权、近 7 天加权）+ 样本天数 | 能耗分析页 `LoadForecastCard` |
| F2 | 次日光伏预测 | 24 点光伏功率曲线 + 口径（历史实发校准 / 理论曲线）+ 样本天数 | 能耗分析页 `PvForecastCard` |
| F3 | 预测回测准确率 | 昨日的负荷/光伏 MAPE（%）+ 参与小时数 | 能耗分析页 `ForecastAccuracyCard` |
| F4 | 充放电优化建议 | 24 点充/放电计划柱状图 + 预期日套利收益（元） | 储能策略页 `DispatchRecommendCard` |
| F5 | AI 运营诊断 | 大模型生成的中文 Markdown 诊断（运行概况/风险异常/建议）+ 事实表 | 储能策略页 `AiInsightCard` |
| F6 | 策略模式下发 | 选 4 种模式之一 → 二次确认 → 落库为新版本并全量激活，界面回显版本号/灰度/生效时间 | 储能策略页 `StrategyPanel` |
| F7 | 当前策略回显 | 选设备后显示当前 active 版本（模式、版本、灰度、更新时间） | 同上 |
| F8 | 策略离线评估历史查询 | 站点历次评估记录（基线/策略套利、提升比例、明细） | **无前端入口**（仅后端端点） |
| F9 | 策略定时执行（dry-run） | 无用户可见效果；开启后每 5 分钟为 active/canary 策略写 `device_command_log`（result=dryRun） | `@Scheduled` |
| F10 | 策略定时离线评估 | 每日 01:30 为每个有策略的站点估算套利并落 `strategy_evaluation`，供灰度推进决策 | `@Scheduled` |
| F11 | 虚拟点位管理 | 站点下新建/编辑/停用/删除"虚拟电表"（表达式 + 粒度 + 聚合 + 单位） | 虚拟电表页 `compute/Points.vue` |
| F12 | 虚拟点位曲线 | 24 小时桶曲线（日粒度按完整自然日 SUM 折叠），缺数/除零留空 | 同上「曲线」按钮 |

---

## 2. 端点清单

> 公共约定：所有 `/api/**` 由 `SaTokenConfigure` 统一 `StpUtil.checkLogin()`（`common/config/SaTokenConfigure.java:55-57`），返回统一信封 `{code:0|错误码, message, data}`，HTTP 状态恒为 200（`GlobalExceptionHandler`）；站点隔离由 `TenantContext.assertSiteVisible` 在 service 层执行（`common/context/TenantContext.java:90-101`）。全局未使用 `@SaCheckPermission`，只有角色注解 `@SaCheckRole`。

### 2.1 `AiController`（`/api/ai`）

| 方法 | 路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|---|
| GET | `/api/ai/load-forecast` | 仅登录（`AiController.java:39-43`）+ `assertSiteVisible` | `siteId` (Long, 必填) | `ForecastResult{targetDate, points[24]{hour,value}, basis, sampleDays}` | `AiForecastService.loadForecast(:38)` → `AiForecastQueryService.loadDailyHourly(:73)` → `LoadForecaster.forecast(:38)` → `RecencyWeighting.weightedHourly(:33)` |
| GET | `/api/ai/pv-forecast` | 仅登录（`:48-52`） | `siteId` | `ForecastResult`（basis=history-calibrated/theoretical） | `AiForecastService.pvForecast(:43)` → `query.mustGetSite` + `pvCapacityKw(:130)` + `pvDailyHourly(:89)` → `PvForecaster.forecast(:71)` |
| GET | `/api/ai/forecast/accuracy` | 仅登录（`:57-61`） | `siteId` | `AccuracyReport{targetDate, loadMape, loadBasis, loadHours, pvMape, pvBasis, pvHours}` | `AiForecastService.accuracy(:65)` → `loadForecaster.forecast` + `ForecastAccuracy.mape` + `pvForecaster.forecast` |
| GET | `/api/ai/dispatch/recommend` | 仅登录（`:66-70`） | `siteId` | `Recommendation{chargePlan[24], dischargePlan[24], expectedArbitrage}` | `AiForecastService.recommend(:53)` → `query.storagePowerKw(:142)/chargeDischargePct(:176)/touWindow(:152)` → `DispatchOptimizer.recommend(:50)`；净负荷由 `netLoadOrNull(:84)` |
| POST | `/api/ai/insight` | `@SaCheckRole({"SUPER_ADMIN","admin"}, OR)`（`:80`） | query: `siteId` (必填)、`refresh` (boolean, 默认 false) | `Insight{enabled, model, generatedAt, content, facts}` | `InsightService.insight(:69)` → `collectFacts(:85)`（7 项事实）→ `LlmClient.chat(:72)` |

### 2.2 `DeviceStrategyController`（`/api/devices`，无类级 @RequestMapping，路径逐方法声明）

| 方法 | 路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|---|
| PUT | `/api/devices/strategy` | `@SaCheckRole({"SUPER_ADMIN","admin"}, OR)`（`DeviceStrategyController.java:41`） | body `StrategyDispatchRequest{deviceId @NotNull, mode @NotBlank}`（`StrategyDispatchRequest.java:16-22`） | `DispatchStrategy` 全量实体（含 tenantId/siteId/paramsJson/status/canaryPct） | `StrategyService.dispatch(:61)` → `resolveMode(:297)`(字典校验) → `deviceInstanceService.getById` → `assertSiteVisible` → `create(:85)` → `toCanary(:111, 99)` → `activate(:133)` |
| GET | `/api/devices/{deviceId}/strategy` | 仅登录（`:49-53`） | path `deviceId` | `Map{mode, modeName, versionNo, status, canaryPct, updateTime}`；站点无 active → `null` | `StrategyService.currentForDevice(:313)` → `assertSiteVisible` → `findActive(:273)` → `readParams(:350)` → `modeNameOf(:341)` |
| GET | `/api/devices/{deviceId}/strategy/evaluations` | 仅登录（`:62-72`） | path `deviceId`；query `limit`（默认 10，clamp 1..100） | `List<StrategyEvaluation>`（含 detailJson 全量） | `deviceInstanceService.getById` → `StrategyService.evaluateHistory(:253)` → `assertSiteVisible` → `strategyMapper.selectList` → `evaluationMapper.selectList` |

### 2.3 `ComputedPointController`（`/api/computed-points`）

| 方法 | 路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|---|
| GET | `/api/computed-points` | 仅登录（`ComputedPointController.java:37-41`）→ service `assertSiteVisible` | query `siteId` | `List<ComputedPoint>`（无分页） | `ComputedPointService.listBySite(:49)` |
| POST | `/api/computed-points` | `@SaCheckRole({"SUPER_ADMIN","admin"}, OR)`（`:44`） | body `ComputedPoint`（**非专用 DTO**：siteId/code/name/expression/unit/period/aggregation/enabled，无 Bean Validation 注解，校验在 service） | `ComputedPoint`（回显含 id/tenantId） | `ComputedPointService.create(:59)` → `validate(:200)` → `assertSiteVisible` → `FormulaParser.parse(:65)` → `mapper.insert` → 捕获 `DuplicateKeyException`→409 |
| PUT | `/api/computed-points/{id}` | 同上（`:50`） | path id；body 同上（siteId 必填但被忽略） | `ComputedPoint` | `update(:79)` → `mustGetOwned(:236)`（租户 + 站点归属，失败 404）→ `validate` → `parse` → `mapper.updateById` |
| DELETE | `/api/computed-points/{id}` | 同上（`:57`） | path id | `null` | `delete(:103)` → `mustGetOwned` → `mapper.deleteById`（MP 全局逻辑删除，`application.yml:29-31` → UPDATE deleted=1） |
| GET | `/api/computed-points/values` | 仅登录（`:66-84`） | query `siteId`、`code`、`start`/`end`（ISO.DATE_TIME，可选；默认 end=下一整点、start=end-24h） | `List<{time, value|null, unit}>` | `values(:114)` → `FormulaParser.parse` → 每个引用 `DashboardQueryService.hourlySiteSeries(:391)`（`hourly_telemetry_agg` MV + 近 2h 原表补盲区）→ `FormulaParser.eval(:81)` → 可选 `foldByDay(:173)` |

---

## 3. 核心业务逻辑逐步说明

### 3.1 LLM 客户端（`ai/llm/LlmClient.java`）

1. 配置来源：`energy.ai.llm.base-url`（空=未启用）、`model`（默认 `group/deck-auto`）、`api-key`（空=不带 Authorization）、`timeout-seconds`（默认 60）。全部为 `${ENV:}` 占位（`application.yml:72-78`），**无硬编码密钥**；dev 默认 `http://127.0.0.1:3425/v1`（`application-dev.yml:43-46`），prod 未配置即未启用。
2. `chat(system, user)`：`baseUrl` 去掉尾斜杠 + `/chat/completions`；body = `{model, temperature:0.2, messages:[system,user]}`（**非流式**，`:76-82`）；`HttpRequest.timeout(60s)`，`HttpClient.connectTimeout(5s)`（`:44`）。
3. 错误处理：`!enabled()` → 503；非 2xx → 503（日志截断到 300 字符）；响应 `choices[0].message.content` 缺失/空白 → 503；`InterruptedException` 恢复中断标志；其余异常 → 503。**无重试、无退避、无熔断**。
4. 可观测：`@Observed(name="energy.ai.llm.chat")` 产出 OTel span/指标（`:71`）。

### 3.2 AI 运营诊断（`ai/llm/InsightService.java`）

1. 缓存：`ConcurrentHashMap<Long,Insight>`，TTL 10 分钟（`:38,54,70-72`）；`refresh=true` 跳过缓存。仅成功结果入缓存（`:81`）。
2. 事实表 `collectFacts`（`:85-96`）：`today`、`revenueLast7Days`（`revenue_daily` 按日 SUM 冲正净额）、`activeAlerts`（`alert_record status='active'` 按 level 计数 + 最近 5 条）、`loadForecastTomorrow`、`pvForecastTomorrow`、`forecastAccuracyYesterday`、`dispatchRecommendTomorrow`（`DispatchOptimizer` 建议摘要）。
3. 单点取数失败降级：`optional()` 只捕 `BusinessException` → 写 `{unavailable: message}`（`:99-105`），让模型如实说"数据不足"。
4. 未启用：返回 `enabled=false` + 提示语 + facts（不报错）。
5. 启用：`chat(SYSTEM_PROMPT, "事实表：\n"+prettyJson(facts))`；SYSTEM_PROMPT 约束"只依据事实表、不得编造数字"，要求三节 Markdown。
6. 前端渲染：`AiInsightCard` 逐行极简 Markdown 解析为 `<h4>/<p>`，**不使用 v-html**（`AiInsightCard.vue:66-80`），天然防模型输出脚本注入。

### 3.3 负荷预测算法（`service/LoadForecaster.java` + `service/RecencyWeighting.java`）

1. 取数窗口 = 目标日 − 14 天 ~ 目标日（`AiForecastService.HISTORY_WINDOW_DAYS=14`）；SQL 按 `CAST(time AS DATE), EXTRACT(HOUR FROM time)` 分桶求 `AVG(value)`（`AiForecastQueryService.java:108-118`）。
2. 只用早于目标日的日期（`d.isBefore(target)`）→ 无未来数据泄漏（`LoadForecaster.java:41-43`）。
3. 日型：周六/周日 = weekend。同型历史 ≥2 天 → 取最近 4 天，basis=`weekday-weighted|weekend-weighted`；否则退化取最近 7 天，basis=`recent-weighted`；无任何历史 → 422。
4. 逐小时加权均值：第 k 近的一天权重 `0.7^k`（`RecencyWeighting.DECAY:21`），某小时全缺 → 0（`:33-50`）；结果 `setScale(2, HALF_UP)`。
5. 回测（`AiForecastService.accuracy:65-82`）：取 `[target-14, target+1)`，对 target 日重新预测（预测时 target 自身被过滤），再与 target 实际逐小时比；MAPE 跳过实测为 0/缺数小时（`ForecastAccuracy.java:20-33`）。

### 3.4 光伏预测算法（`service/PvForecaster.java`）

1. 历史日筛除"全天零发电"日（离线/故障日），取最近 7 天（`:74-83`）。
2. 可用日 ≥2 → 近期加权逐小时实发值，截断到 `[0, pv_capacity_kw]`，basis=`history-calibrated`（`:87`），sampleDays=可用日数。
3. 否则退回理论曲线：`capacity × 0.85 × (1 − ((h−12)/6)²)`，6~18 点非零，basis=`theoretical`（`:82`），sampleDays=0。**无天气数据源**（注释已如实说明会高估阴雨日）。
4. `pv_capacity_kw` 未配置 → 422（`AiForecastQueryService.pvCapacityKw:130-135`）。

### 3.5 充放电建议（`service/DispatchOptimizer.java`）

1. TOU 窗口 `resolveWindow`（`:95-124`）：谷价=全时段最低价、峰价=最高价；逐小时（h:00）命中首个时段（`break`，与计费引擎同序）；支持跨天时段（含 `24:00` 被 pgjdbc 读成 `23:59:59.999` 的形态）；谷/峰为空 → 抛异常。
2. 功率比例：默认充 80%/放 70%，可被站点 active 策略 `params_json.chargePct/dischargePct` 覆盖（`AiForecastQueryService.chargeDischargePct:176`，解析失败按默认）。
3. 充电计划：谷段每小时 `batteryKw × chargePct%`；放电计划：峰段每小时 `batteryKw × dischargePct%`，**按净负荷封顶**（`capByNetLoad`：`min(计划功率, max(0, 负荷预测−光伏预测))`，缺该小时则不限）。
4. 预期套利 = Σ放电功率(kW)×1h × (峰价−谷价)，HALF_UP 到分。**未计往返效率、无 SOC/容量约束**。
5. 净负荷获取失败（BusinessException）时退回无约束版（`AiForecastService.netLoadOrNull:84-90`）。

### 3.6 策略生命周期（`strategy/StrategyService.java`）

状态机：`draft → canary(pct 1..99) → active(pct=100)`，同站旧 active 自动 `retired`；`rollbackTo(:161)` 允许 retired/draft 借道 canary 再 activate。

1. `dispatch(deviceId, mode)`（`:61-78`，`@Transactional`）：`resolveMode` 查 `strategy_mode`（code 唯一、enabled=1，未知/停用拒绝）→ 取设备 → `assertSiteVisible` → `create(siteId, name, "rule", "{\"mode\":\"X\",\"deviceId\":N}")` → `toCanary(99)` → `activate()`。**一次下发即全量发布，不落中间态**。
2. `create`（`:85-105`）：`versionNo = max(现有版本)+1`（`:86-90`，拉全站策略到内存求 max）；`tenantId` 取上下文，null 兜底 1。
3. `activate`（`:133-149`）：校验 `canary|active` → 把同站所有 active 置 retired → 本行 active + canaryPct=100。
4. `evaluate`（`:210-230`）：校验基线套利 > 0；`improvementPct = (策略−基线)/基线×100`（`:223-225`，divide scale 4 后 ×100）；`@Transactional` 单条 INSERT（明细 detailJson 随行）。
5. `evaluateHistory`（`:253-270`）：站点全部策略 id → `IN` 查询评估记录，`orderByDesc(createTime)` + `LIMIT clamp(limit,1,100)`（拼接的是 clamp 后的 int）。
6. 灰度分流口径：`floorMod(sn.hashCode(), 100) < canaryPct`（`:286-288`），执行引擎复用同一静态方法。

### 3.7 策略执行引擎（`strategy/StrategyExecuteService.java`，dry-run）

1. 入口 `@Scheduled(cron="0 */5 * * * ?")`（`:63`），开关 `energy.strategy.execute-enabled` 默认 **false**（`:58,65`；`application.yml:63`）。
2. 取 `status IN (active, canary)` 全量策略；每站只取版本号最大的 canary（`latestCanaryBySite:87`）。
3. 分流 `deviceFilter`（`:101-112`）：active 接管未命中灰度哈希的 PCS；非最新 canary 本拍跳过（返回 null）。
4. 单策略：`strategy_type=rl` 跳过 → 读 `params_json.mode`（缺则跳过）→ 查 `strategy_mode`（缺失/停用跳过）→ `mergedParams(:180-193)`（字典 `params_schema` 默认值 ← `params_json` 覆盖，剔除 mode/deviceId）。
5. `resolveAction`（`:195-208`，纯函数）：命中 chargeHours → charge(chargePct)；命中 dischargeHours → discharge(dischargePct)；都未命中 → idle(0)；两组都空 → null（`:198-200`，跳过，如需量保护/备电）。
6. `writeDryRunLogs`（`:211-246`）：取站点 `category='pcs'` 且未删除设备 → 过滤分流 → 每台一条 `device_command_log`（`:244`，`function_code=strategy.execute`，`params` 含 action/powerPct/mode/strategyId/versionNo/dryRun:true，`result=dryRun`）。**不经协议层/网关，无真实下发**。
7. 单策略失败 `catch(Exception)` 打日志不中断其余站点；计数器 `BusinessMetrics.strategyExecuted/strategySkipped/strategyAction`。

### 3.8 策略离线评估（`strategy/StrategyEvaluationJob.java` + `StrategyArbitrageEstimator.java`）

1. `@Scheduled(cron="${energy.strategy.eval-cron:0 30 1 * * ?}")`（`:77`），开关 `eval-enabled` 默认 true；窗口 = 截至昨日的最近 `eval-window-days`（默认 7）个自然日，闭区间（`:311-321`）。
2. 目标策略：站点最新 canary，无 canary 取 active；用**执行引擎口径** `executable()` 取合并参数（保证"评估的就是会执行的"）；无时段参数/RL/模式停用 → 跳过。
3. 电价：`effectiveTouPeriods`（生效 tariff 方案）一次读取，`resolveWindow` + `hourlyPrices`（第 h 小时价格；未覆盖小时 null → 该小时不动作）。
4. 储能参数：`site.storage_power_kw`；容量 = 功率 × `eval-storage-hours`（2h）；往返效率 `eval-round-trip-efficiency`（0.85，计入充电侧）。
5. 基线：目标为 canary 且现行 active 可按时段执行 → active 参数；否则内置基线 `builtin-tou`（TOU 谷充/峰放 + 80%/70%）。
6. 估算器（`StrategyArbitrageEstimator.estimate:118-166`）：冲突小时（同时充放）充电优先并记入 conflictHours；不可定价小时剔除；稳态日初 SOC 用 50 轮二分求"日末=日初"最小不动点；逐小时累积（kWh 量化到 1e-6 后乘当时电价，成本/收益各自到分）；窗口套利 = 日套利 × 天数。
7. 落库去重：把估算输入（模型版本、策略/基线 id 与配置参数、实际动作参数、储能参数、24 小时电价、天数）序列化后 SHA-256 作指纹，与最近一条评估的 `detailJson.inputFingerprint` 相同 → 跳过（reason=unchanged）。
8. 基线套利 ≤ 0 → 跳过（改善比例无意义）；落库失败/序列化失败按站点记错误，不中断其余站点。

### 3.9 虚拟点位计算（`compute/**`）

1. 公式引擎（`FormulaParser`）：LL(1) 递归下降，语法 = 数字、`+ - * /`、括号、一元正负号、`{code}` 引用；表达式 ≤512 字符、code ≤64；词法白名单外字符直接 ParseException（无标识符/函数调用/属性访问 → **无表达式注入面**，无回溯 → 无 ReDoS）。
2. 求值语义（`:81-110`）：**引用缺数 → null 向上传播**（不补 0）；除零 → null（不中断整条曲线）；除法 scale 6 HALF_UP。
3. 保存时预解析（语法错误 → 400 业务码），所以库里表达式必然可解析；读取时再解析一次求值。
4. 取数（`ComputedPointService.values:114-171`）：按 siteId+tenantId+code+enabled=1 找点位 → 每个引用调 `hourlySiteSeries(metric, siteId, start, end, agg)`（MV `hourly_telemetry_agg` + 近 2 小时原表补盲区）→ 时间键并集（TreeMap）→ 逐桶求值。
5. 日粒度：窗口对齐到完整自然日（`:130-135`），**先逐小时求值再按自然日 SUM 折叠**；24 小时任一缺数 → 该日 null（避免部分和冒充日电量）。`day+AVG` 在创建时直接拒绝。
6. 删除为逻辑删除（MP 全局 `logic-delete-field: deleted`，`application.yml:29-31`），V29 把唯一约束改成部分唯一索引 `WHERE deleted = 0`，因此删除后可用同一 code 重建。

---

## 4. 数据流

### 4.1 前端 → 后端（API 客户端）

| 前端页面/组件 | api 文件 | 端点 |
|---|---|---|
| `views/energy/Analysis.vue` → `components/ai/PvForecastCard.vue` | `api/ai.ts:86 getPvForecast` | GET `/api/ai/pv-forecast` |
| 同上 → `LoadForecastCard.vue` | `api/ai.ts:91 getLoadForecast` | GET `/api/ai/load-forecast` |
| 同上 → `ForecastAccuracyCard.vue` | `api/ai.ts:96 getForecastAccuracy` | GET `/api/ai/forecast/accuracy` |
| `views/strategy/EnergyStorageStrategy.vue` → `DispatchRecommendCard.vue` | `api/ai.ts:101 getDispatchRecommend` | GET `/api/ai/dispatch/recommend` |
| 同上 → `AiInsightCard.vue` | `api/ai.ts:119 getAiInsight`（POST） | POST `/api/ai/insight` |
| 同上 → `components/StrategyPanel.vue` | `api/device.ts:35 updateStrategy` / **裸 fetch**（`StrategyPanel.vue:192`） | PUT `/api/devices/strategy` / GET `/api/devices/{id}/strategy` |
| `views/compute/Points.vue` | `api/computedPoint.ts`（5 个函数） | GET/POST/PUT/DELETE `/api/computed-points`、GET `/api/computed-points/values` |

### 4.2 Controller → Service → Mapper/SQL → 表

```
AiController
 ├─ AiForecastService ─ LoadForecaster / PvForecaster / RecencyWeighting / ForecastAccuracy（纯算法，无 DB）
 │   └─ AiForecastQueryService
 │        ├─ jdbcTemplate: SELECT CAST(time AS DATE), EXTRACT(HOUR FROM time), AVG(value)
 │        │                 FROM device_telemetry WHERE device_sn IN (…) AND time>=? AND time<?
 │        │                 AND metric IN (?,?) GROUP BY 1,2          → device_telemetry
 │        ├─ SiteMapper.selectById                                   → site(pv_capacity_kw, storage_power_kw)
 │        ├─ ProductTemplateMapper + DeviceInstanceMapper            → product_template(category=meter/inverter) → device_instance
 │        ├─ TariffQueryService.findEffectiveScheme + TariffTouPeriodMapper → tariff_scheme / tariff_tou_period
 │        └─ DispatchStrategyMapper.selectOne(status=active)         → dispatch_strategy(params_json)
 └─ InsightService
      ├─ JdbcTemplate: revenue_daily 按日 SUM、alert_record status='active'
      ├─ AiForecastService（上述 4 条）
      └─ LlmClient → HTTP POST {base-url}/chat/completions（出向依赖，非本系统 topic）

DeviceStrategyController → StrategyService → DispatchStrategyMapper / StrategyModeMapper / StrategyEvaluationMapper
                                          → dispatch_strategy / strategy_mode / strategy_evaluation

StrategyExecuteService(@Scheduled 5min) → DispatchStrategyMapper / StrategyModeMapper / ProductTemplateMapper
                                        / DeviceInstanceMapper → DeviceCommandLogMapper.insert → device_command_log

StrategyEvaluationJob(@Scheduled 每日01:30) → StrategyService + StrategyExecuteService + AiForecastQueryService
                                            + StrategyArbitrageEstimator（纯算法）→ strategy_evaluation

ComputedPointController → ComputedPointService → ComputedPointMapper → computed_point
                        └→ DashboardQueryService.hourlySiteSeries
                             ├─ SELECT … FROM hourly_telemetry_agg（Timescale 连续聚合/MV）WHERE device_sn IN (…) AND metric=? AND bucket …
                             └─ 近 2h 盲区: SELECT date_trunc('hour',time)… FROM device_telemetry …
```

### 4.3 定时任务与外部通道

| 类型 | 内容 | 位置 |
|---|---|---|
| `@Scheduled` | `0 */5 * * * ?` 策略 dry-run 执行（默认关闭） | `StrategyExecuteService.java:63` |
| `@Scheduled` | `${energy.strategy.eval-cron:0 30 1 * * ?}` 策略离线评估（默认开启） | `StrategyEvaluationJob.java:77` |
| 出向 HTTP | OpenAI 兼容 `chat/completions`（非流式，60s 超时） | `LlmClient.java:76-96` |
| MQTT | **无**（执行引擎刻意不依赖协议层/网关） | `StrategyExecuteService.java:33-40` 注释 |
| Kafka | **无** | — |
| WebSocket/SSE | **无**（前端均为请求-响应 + ECharts 渲染） | — |

---

## 5. 问题清单

> 结论：**未发现 P0 致命问题**（无凭据泄漏、无 SQL 注入、无未鉴权端点）。以下按严重度排列，`path:line` 均为实读位置。

### P1 严重

**P1-1 策略"下发"全链路无真实设备动作，但 UI 承诺"设备侧生效"**
- 证据：`backend/src/main/java/com/energy/ai/strategy/StrategyExecuteService.java:33-40`（类注释：只写 `device_command_log`，结构上杜绝误发）、`:211-246`（`writeDryRunLogs`）、`backend/src/main/resources/application.yml:63`（`execute-enabled: false`）；前端 `frontend/src/components/StrategyPanel.vue:6` `设备侧按版本号生效`、`:47` `生效中`。
- 影响：管理员在"储能策略"页看到"已生效/已下发 v3"，实际只改了 `dispatch_strategy` 一行；执行引擎默认关闭，即使开启也只写 dryRun 日志。需量保护 / 备电 / 充电优先三种模式**永远不会产出动作**（`resolveAction` 无时段参数 → null，`StrategyExecuteService.java:198-200`）。运营方可能据此判断储能已受控，属于运行安全与信任风险。
- 建议：UI 明确标注"仅记录策略，未接入真实下发（dry-run）"；或把"是否接入协议层"的状态通过独立端点回显给前端，让"生效中"文案与事实一致。

**P1-2 负荷/光伏历史取数：多设备取平均而非求和，逆变器混取两种指标**
- 证据：`backend/src/main/java/com/energy/ai/service/AiForecastQueryService.java:99-118`——`SELECT … AVG(value) AS avg_power FROM device_telemetry WHERE device_sn IN (<站点全部 meter/inverter>) … AND metric IN (?, ?) GROUP BY CAST(time AS DATE), EXTRACT(HOUR FROM time)`；`metricA/metricB` 在光伏路径为 `("pvPower","activePower")`（`:91-92`），负荷路径为 `("activePower","activePower")`（`:78-79`）。
- 影响：① 站点有多个电表（电网表 + 负荷表 + 光伏表常见于工商储）时，`AVG` 把总负荷算成"各表平均值"，负荷预测系统性偏低/偏高；② 同一小时两种 metric 的采样点被混进同一 `AVG`，若某逆变器同时上报 `pvPower` 与 `activePower`，权重被摊薄；③ 该口径直接进入 F1/F3/F4/F5（预测、MAPE、放电封顶、AI 事实表），套利收益与"准确率"指标随之失真。仅单表计站点结果才正确。
- 建议：按设备语义区分——负荷取"电网关口表"的 `activePower`（必要时按表计求和/取指定 SN），光伏按单一主指标求和；并在 `basis` 中标注参与设备数与聚合方式，避免把混合口径当站点总负荷。

### P2 一般

**P2-1 执行/评估/推荐三处"充放电时段"口径不一致（字典表写死 vs 电价方案推导）**
- 证据：`backend/src/main/resources/db/migration/V14__chain_closure_config.sql:22-30` 中 `STANDARD_ARBITRAGE.params_schema` 硬编码 `chargeHours [0..7] / dischargeHours [9,10,11,14..18]`；而推荐侧由 tariff TOU 推导（`DispatchOptimizer.resolveWindow:95-124`）；执行引擎用字典默认值（`StrategyExecuteService.mergedParams:180-193`）。
- 影响：站点实际峰谷时段与 0-7/9-18 不符时，执行与评估按错误的时段动作，评估结论（改善比例）失去参考意义；`dispatch()` 只写 `{mode, deviceId}`（`StrategyService.java:70`），永不带真实时段。
- 建议：`dispatch` 时按生效 TOU 把 `chargeHours/dischargeHours` 写入 `params_json`，或执行引擎改为运行时解析 tariff，使三处同源。

**P2-2 定时任务无分布式锁、无显式时区**
- 证据：`StrategyExecuteService.java:63`、`StrategyEvaluationJob.java:77`（`@Scheduled` 未设 `zone`）；全仓仅 `device/config/DeviceSchedulingConfig.java:10` 的 `@EnableScheduling`，未见自定义 `TaskScheduler`/`ZoneId`；`StrategyExecuteService.java:71` 用 `LocalDateTime.now().getHour()`；项目未引入 ShedLock（全仓 grep 无命中）。
- 影响：① 多副本部署时每副本各跑一遍 → dryRun 日志重复、评估并发重复落库（指纹去重只能挡住"已落库之后"的重复）；② 容器 `TZ=UTC` 时 01:30 的评估实际在 CST 09:30 执行、`getHour()` 得到的充放电小时整体偏移 8 小时（DB 时间列为 `Asia/Shanghai` 本地时间，见 `V3__align_schema.sql:26`），cron 注释所称"UTC+8 本地时间由调度器时区决定"实际依赖 JVM 默认值。
- 建议：显式设置调度 zone（`spring.task.scheduling` 或 `@Scheduled(zone="Asia/Shanghai")`）；多副本引入 ShedLock 或 leader 选举。

**P2-3 推荐侧无 SOC/容量与效率约束，与评估器口径不一致**
- 证据：`DispatchOptimizer.recommend:50-73`——峰段放电按 `batteryKw × dischargePct%` 逐小时累加，只做净负荷封顶，未约束"放电量 ≤ 可充入电量×η"；而 `StrategyArbitrageEstimator.estimate:118-166` 做了容量/SOC 仿真与 η 折算，其 `detail.assumptions` 又明确"未计净负荷封顶"。
- 影响：谷段小时数少而峰段长时（如 TOU 谷 1 段、峰 3 段），推荐 `expectedArbitrage` 会高估；同一产品内两个收益数字口径不同，用户对照会困惑。
- 建议：推荐复用评估器同一仿真，或至少对放电总量施加 `Σ充电×η` 上限。

**P2-4 LLM 调用无重试/无并发保护，且 `refresh=true` 可无限制消耗额度**
- 证据：`LlmClient.chat:72-110`（单次 `http.send`，失败即 503，无重试/退避/熔断）；`InsightService.insight:69-83`（`refresh=true` 直接跳缓存，无频率限制）；入口同步阻塞（`AiController.insight:80-86`），最坏占用一个 Tomcat 请求线程 60s。
- 影响：网关抖动 → 管理员看到 503；连点"重新生成"可打出并发 60s 阻塞调用，少量并发即可能耗尽请求线程池；模型额度无配额保护。
- 建议：加 1~2 次指数退避重试 + 简单熔断/信号量限流；`refresh` 增加最短间隔（如 30s）或按用户/租户限速；考虑异步化（提交任务 + 轮询/SSE）。

**P2-5 诊断缓存无上限且无淘汰**
- 证据：`InsightService.java:54` `private final Map<Long, Insight> cache = new ConcurrentHashMap<>();`，`:69-81` 只做 TTL 判断，过期条目永不删除。
- 影响：每个访问过的站点永久驻留一份诊断（含 facts，几十 KB 级），长跑进程内存单调增长。
- 建议：改用 Caffeine 或 put 前清理过期项。

**P2-6 dry-run 审计日志无清理策略**
- 证据：`StrategyExecuteService.java:244` `commandLogMapper.insert(cmdLog)` 每 5 分钟 × 站点 PCS 数；本切片内未见 `device_command_log` 保留期清理逻辑。
- 影响：开启 `execute-enabled` 后单站点 288 行/天/PCS，表单调增长且与设备命令页共用。
- 建议：明确保留期并加清理任务，或 dryRun 结果按站点/小时聚合一行。

**P2-7 虚拟点位取数窗口无上限、无分页**
- 证据：`ComputedPointService.values:114-150`——`start`/`end` 直接使用调用方入参，只对 `day` 粒度做对齐，无最大跨度校验；每个引用各查一次（`:146`），结果全量 `List` 返回。
- 影响：任意登录用户（只需站点可见，不要求 admin）可请求 `start=2000-01-01`，一次拉取全历史小时桶 × 引用数，`queryForList` 全量物化到内存，构成资源消耗点。
- 建议：加最大窗口（如 90 天）与最大点数上限，或强制分页。

**P2-8 业务错误码口径不统一，前端"去配置台账"引导对推荐接口失效**
- 证据：`DispatchOptimizer.java:97,120,136` 抛默认码 500 的 `BusinessException`（"费率方案无分时时段/未推导出谷峰段"）；而 `AiForecastQueryService.java:74-97`、`:130-135` 用 422 表示"未配置/无数据"；前端只把信封 `code===422` 视为业务错误（`frontend/src/api/ai.ts:56-66`），其余走全局 toast + 卡片"加载失败"（`request.ts:140-141`）。
- 影响：缺少生效电价方案的站点点开"AI 充放电建议"时，看到的是"加载失败 + 重试"而不是"去站点/费率台账补齐"引导，引导分流不一致。
- 建议：把该分支统一为 422（台账未配置类），5xx 保留给真正的服务故障。

**P2-9 评估表缺租户列、`improvement_pct` 精度可能溢出**
- 证据：`backend/src/main/resources/db/migration/V9__m4_strategy_service.sql:23-34`（`strategy_evaluation` 无 `tenant_id`）；`improvement_pct NUMERIC(8,4)`；`StrategyService.java:223-225` 计算 `(策略−基线)/基线×100` 未做上限。
- 影响：跨租户隔离只能靠 `strategy_id → dispatch_strategy.tenant_id` 间接推导（现有查询已按站点收敛，风险有限）；当基线套利接近 0（如 0.01 元）时比值可达 1e6 量级，超出 `NUMERIC(8,4)` → 插入报错，被评估任务按站点吞掉为 error 日志，该站当日评估丢失。
- 建议：加 `tenant_id` 列与索引；`improvement_pct` 增大到 `NUMERIC(12,4)` 或对极端比值截断并记异常标记。

**P2-10 已停用点位仍展示"曲线"按钮，点击必然报错**
- 证据：`backend/src/main/java/com/energy/compute/ComputedPointService.java:121`（`values` 强制 `enabled=1`，否则 404）；前端 `frontend/src/views/compute/Points.vue:40` 无条件渲染"曲线"按钮，`:226` 调用后统一提示"曲线数据加载失败"。
- 影响：停用点位（`enabled=0`）的曲线无法查看且提示误导（像是系统故障）。
- 建议：停用点位禁用曲线按钮，或后端允许管理员读取 `enabled=0`。

**P2-11 表达式引用的 metric 不存在时静默为空**
- 证据：`ComputedPointService.values:140-150` 直接以 `{code}` 作为 `metric` 传给 `hourlySiteSeries`（`:146`）；`DashboardQueryService.java:407-414` 查不到即返回空 Map；`FormulaParser` 仅校验词法。
- 影响：拼错 metric（如 `{load_a}`）保存成功、曲线全空、"暂无数据"，无任何提示；也无法引用其他虚拟点位（无递归求值），容易被理解为"计算没生效"。
- 建议：保存时校验引用 metric 是否存在于站点物模型（或 `device_telemetry` 历史），缺失给 warning；文档明确"只能引用原始 metric"。

### P3 轻微

| # | 问题 | 证据 | 影响 / 建议 |
|---|---|---|---|
| P3-1 | `AiInsightCard` 首次挂载缺兜底，其余 3 张 AI 卡片都有 | `frontend/src/components/ai/AiInsightCard.vue:103-108`（仅 `watch`，无 `if (siteId.value != null)`）；对比 `LoadForecastCard.vue:59-62`、`PvForecastCard.vue:50-55`、`ForecastAccuracyCard.vue:72-76` | `AiSiteSelect` 在异步 `listSites` 之后才 emit，实际能命中；属防御性缺失，父组件时序变化即失效。建议补齐一致兜底 |
| P3-2 | 曲线弹窗未注册 `window.resize` 监听（只有 remove） | `frontend/src/views/compute/Points.vue:255,263-270` | 窗口缩放后图表不重绘；死代码。补 `addEventListener` 或改用 `ResizeObserver` |
| P3-3 | 前端未捕获校验失败/确认取消的 rejection | `Points.vue:179`（`await formRef.value.validate()`）、`:201-207`（`ElMessageBox.confirm` 后直连 DELETE） | 取消删除或校验失败产生未处理 promise rejection（控制台噪音）。加 try/catch |
| P3-4 | 死接口与不可达能力 | `DeviceStrategyController.java:62-72`（`/evaluations`）前端零调用（全前端 grep 无命中）；`StrategyService.rollbackTo:161` 无任何调用方 | 评估历史与回滚能力在 UI 层不可达。建议接前端或明确标注"仅接口" |
| P3-5 | `params_json` 字符串拼接 + 版本号并发未兜底 | `StrategyService.java:70`（`"{\"mode\":\""+mode+"\",...}"`）；`:86-90`（拉全站求 max+1），`V9:19` `UNIQUE(site_id,version_no)` | mode 已由字典白名单校验，注入面有限；并发下发会 `DuplicateKeyException` → 500 裸错误。建议用 ObjectMapper 构造 + 捕获冲突返回 409 |
| P3-6 | 虚拟点位创建直接落请求体实体 | `ComputedPointService.java:59-76`（清 `id`，未清 `deleted`/`createTime`/`updateTime`） | 客户端可传 `deleted=1` 造"创建即删除"行（也占用 V29 部分唯一索引豁免）。建议白名单字段拷贝 |
| P3-7 | `listBySite` / `values` 强制当前 tenantId | `ComputedPointService.java:49-53`、`:115-122`；`currentTenantId()` 兜底 1（`:245-247`） | 超管（上下文 null）只能看到租户 1 的点位，跨租户运维不可见。建议超管跳过 tenant 过滤 |
| P3-8 | Jackson `default-property-inclusion: non_null` 使"空"与"缺字段"不可区分 | `application.yml:19`；`Result.success(null)` 时 `data` 键消失 | 前端 `data == null` / `undefined` 皆成立，暂无 bug，但契约可读性差（如 `pvBasis`、`model` 缺键）。可在契约文档中声明 |
| P3-9 | 策略回显用裸 `fetch` + localStorage token | `StrategyPanel.vue:192-195` | 绕过 axios `baseURL:'/api'`（`request.ts:46-47`）与拦截器；一旦部署改域名/前缀即失效，且鉴权逻辑重复。建议用独立 axios 实例（`validateStatus` 放行 404） |
| P3-10 | 诊断提示词包含告警自由文本 | `InsightService.java:117-127`（`message` 字段进 facts → 进 prompt） | 告警消息内容可被构造为提示注入（模型侧风险，非系统漏洞）。建议对自由文本截断/标记为"不可信数据" |
| P3-11 | 评估历史返回全量 `detailJson` | `StrategyService.java:253-270`（最多 100 条，每条含 24 个小时电价、两侧参数与结果） | 响应体可达数百 KB。建议列表接口只回摘要，明细按 id 单独取 |
| P3-12 | `optional()` 只捕 `BusinessException` | `InsightService.java:99-105` | `IllegalArgumentException`/NPE 等会中断整张诊断（多数路径是 BusinessException，属健壮性缺口）。建议捕获 `RuntimeException` 并记原因 |
| P3-13 | 估算器/加权器用 `double` | `StrategyArbitrageEstimator.java:148-166`（`double kw/soc`，仅小时电量量化到 1e-6 后转 BigDecimal）、`RecencyWeighting.java:33-50` | 已在注释声明可复算口径、金额最终 BigDecimal 到分，风险可接受；建议补一条断言二分不动点收敛的单测 |
| P3-14 | 本切片 `compute` 无任何测试 | `backend/src/test/java/com/energy/`（`ai/**` 有 LlmClient/策略/预测等 10+ 用例；`find -path "*compute*"` 无结果） | 公式引擎与日折叠属纯函数、易测，建议补 `FormulaParser`（除零/缺数/越界/超长）与 `foldByDay` 用例 |

### 5.1 前后端契约一致性核对

逐项核对结果：**未发现"前端调用不存在端点"或"字段名不匹配"的硬不一致**。以下为语义层面的差异与确认项：

| 项 | 前端 | 后端 | 结论 |
|---|---|---|---|
| 预测结果字段 | `ForecastResult{targetDate, points[{hour,value}], basis, sampleDays}`（`api/ai.ts:11-19`） | record 同名同类型（`ai/model/ForecastResult.java`、`ForecastPoint.java`） | 一致 |
| basis 枚举 | label 表仅含 `weekday-weighted/weekend-weighted/recent-weighted`（`LoadForecastCard.vue:42-46`）/ `history-calibrated/theoretical`（`PvForecastCard.vue:35-38`） | `LoadForecaster:49-60`、`PvForecaster:82,87` | 一致（未知值回退显示原始 code） |
| 准确率字段 | `loadMape|null, pvMape|null, pvBasis|null` | `AccuracyReport`；null 字段因 `non_null` 被省略 | 语义一致（P3-8） |
| 诊断字段 | `{enabled, model|null, generatedAt, content, facts}`（`api/ai.ts:106-112`） | `Insight` record 同名 | 一致；未启用时 `enabled=false`+提示语，非错误 ✓ |
| 策略下发 | `PUT /devices/strategy` body `{deviceId, mode}`；`StrategyMode` 4 值（`api/device.ts:16,35-37`） | `StrategyDispatchRequest{@NotNull deviceId, @NotBlank mode}`；字典 4 行（V14:22-30） | 一致 |
| 当前策略回显 | 期望 `data.mode/modeName/versionNo/status/canaryPct/updateTime`（`StrategyPanel.vue:152-162`） | `StrategyService.currentForDevice` 同名 key | 一致；无策略时返回 `null` 且 `data` 键消失，前端按"未下发"处理 ✓ |
| 虚拟点位 CRUD | 发送整实体（含 id/siteId/tenantId/时间字段） | `update` 只取 code/name/expression/unit/period/aggregation/enabled，`siteId` 仅用于"非空"校验（`ComputedPointService.java:200-204`） | 字段被忽略但**要求 `siteId` 必填**；前端从行数据回传，当前可用，属隐式契约 |
| 点位曲线 | `getComputedPointValues(siteId, code)` 不传时间窗 | 默认 `end=下一整点`、`start=end-24h`；`day` 粒度对齐后可能只剩 1 天（`values:125-137`） | 一致但"日粒度默认只看昨天"未在 UI 说明 |
| 评估历史 | 无调用 | 存在 `GET /api/devices/{deviceId}/strategy/evaluations` | **前端未接**（P3-4） |

---

### 附：本切片相邻说明

- `DashboardQueryService.hourlySiteSeries` 属切片10（Dashboard/报表）范围，此处仅按被调用关系确认其 SQL 为参数化（`?` 占位符）且聚合列为白名单（`aggCol:530-537` / `rawFn:540-546`），**无 `${}` 拼接、无注入面**；`snsOfSite(:550-555)` 取站点全部未删设备 SN。
- `AiForecastQueryService.dailyHourlyAvg` 的设备 SN 列表由 `IN (?,?,…)` 动态占位符数量生成（`:104-118`），参数数组长度与占位符一致，无注入风险；但 SN 数量随站点设备线性增长，设备极多时会拼出很长的 IN 列表（P3 级性能提示）。
- 本切片的 AI 能力全部为**统计/规则算法**（近端加权、钟形曲线、TOU 谷峰、SOC 二分仿真），唯一真实 LLM 调用点是"运营诊断"（`POST /api/ai/insight`），不参与任何控制/计费链路，AI 输出不落库（仅内存缓存 10 分钟，`InsightService.java:81`）。
