# AI 与手机 App 完善计划（2026-11-02）

> 用户决策：AI 走「算法增强 + 大模型运营助手」；App 一键控制改为「策略模式切换」（复用 dry-run 执行引擎，不真实下发）。
> 完成状态以本文件勾选为准，每项附验证证据。
> 全部完成于 2026-11-02。

## A. 大屏仪表盘控制台报错

- [x] gauge `progress.show` 恒为 true，无数据时透明色（`frontend/src/views/bigscreen/BigScreen.vue:163`）
- 证据：浏览器打开 `/bigscreen`，等待 8s，console **0 error**（之前 `_renderPointer` 读旧数据 undefined 报错）

## B. AI

| # | 项 | 落点 | 验收（已实证） |
|---|---|---|---|
| B1 | 负荷预测：工作日/周末分型 + 近期指数加权；样本不足退化 | `LoadForecaster`、`RecencyWeighting`、`AiForecastQueryService.loadDailyHourly` | `LoadForecasterTest` 5 例绿；真实站点返回 `basis=weekday-weighted, sampleDays=4` |
| B2 | 光伏预测：历史实发校准，不足退回理论曲线；返回 `basis` | `PvForecaster`、`AiForecastQueryService.pvDailyHourly` | `PvForecasterTest` 6 例绿；真实站点 `basis=history-calibrated, sampleDays=7` |
| B3 | 预测准确率回测 `GET /api/ai/forecast/accuracy`（MAPE，跳过实测为 0） | `ForecastAccuracy`、`AccuracyReport`、`AiForecastService` | `PvForecasterTest` 覆盖 MAPE 零值跳过/全零 null；真实接口 200（11-01 无遥测 → hours=0，如实反映） |
| B4 | 调度建议考虑净负荷（负荷−光伏）封顶放电，避免倒送 | `DispatchOptimizer.recommend(..., netLoad)` | `NetLoadCapTest` 3 例绿；真实站点放电计划 9-18 时按净负荷封顶，预期套利 199.01 元 |
| B5 | 执行引擎灰度：同站 canary 按 `canaryHit(sn,pct)` 分流 PCS，其余走 active | `StrategyExecuteService`、`StrategyService.isCanaryHit` | `StrategyCanarySplitTest` 5 例绿（互斥不重叠、旧 canary 不执行、无 canary 时 active 全接管） |
| B6 | 大模型运营助手 `POST /api/ai/insight?siteId=`（Magpie 网关，未配置时「未启用」） | `ai/llm/LlmClient`、`ai/llm/InsightService` | `LlmClientTest` 5 例绿；**真实网关实测**：返回站点诊断 Markdown，10 分钟缓存命中 57ms |
| B7 | 前端：能耗页加负荷预测+准确率；策略页加「AI 运营诊断」 | `frontend/src/api/ai.ts`、`components/ai/{LoadForecastCard,ForecastAccuracyCard,AiInsightCard}` | 浏览器实测两页真实数据、console **0 error**；诊断卡片显示真实模型结论 |
| B8 | 模块规则：`/api/ai/forecast/**`、`/api/ai/insight` | `ModuleAccessRules` | `TenantModuleInterceptorTest` 绿 |
| B9 | 文档如实化：AI = 统计/规则预测 + 大模型诊断（非训练模型）；天气/远程充放电已移除 | 本文件、`mobile/README.md` | — |

### 交付口径（可证伪）

- 预测结果附带 `basis` 与 `sampleDays`，前端原样展示，不把理论曲线伪装成校准值。
- 回测准确率指标缺失时（无实测数据）返回 `null` 而不是 0 或编造值。
- AI 诊断同时返回 `facts` 事实表，结论可逐条对照；提示词约束「只依据事实表，不得编造数字」。
- 发送给大模型的数据仅含站点经营统计（收益/告警/预测），**不含用户、口令、设备凭据**。
- 大模型未配置时返回 `enabled=false` + 提示语，不是错误。

### 新增接口（跨仓库契约增量，需前端/调用方知悉）

| 方法 | 路径 | 响应类型变化 |
|---|---|---|
| GET | `/api/ai/load-forecast` | **破坏性变更**：`ForecastPoint[]` → `ForecastResult`（含 targetDate/basis/sampleDays） |
| GET | `/api/ai/pv-forecast` | **破坏性变更**：同上 |
| GET | `/api/ai/forecast/accuracy` | 新增，返回 `AccuracyReport` |
| GET | `/api/ai/dispatch/recommend` | 结构不变（收益口径改为净负荷封顶） |
| POST | `/api/ai/insight?siteId=&refresh=` | 新增，返回 `Insight`（含 facts） |

前端 `frontend/src/api/ai.ts` 与 `mobile` 端无 AI 调用，已同步适配。

## C. 手机 App（`mobile/`，户用）

- [x] 请求层：H5 走 `/api` + vite 代理到 8081；`VITE_API_BASE_URL` 可覆盖；信封 code 0/200 成功
- [x] 接口改到后端真实存在的：首页 `/revenue/overview` + `/revenue/power-curve`；设备 `/devices` + `/devices/{id}/state`；告警 `/alert/records` + `/{id}/ack`；我的 `/auth/me`；收益 `/revenue/daily` + `/billing/monthly`
- [x] 天气卡片删除（无数据源，不编造）
- [x] 一键控制 → 站点运行模式切换（`GET /api/devices/{id}/strategy`、`PUT /api/devices/strategy`，二次确认，管理员校验）
- [x] 登录改为用户名+口令（后端 `/api/auth/login` 无手机号通道）；页面跳转路径修正为 `/pages/...`
- [x] 验收：`type-check` **0 error**、`build:h5` **DONE**；H5 手机视口（390×844）逐页真实数据、console **0 error**
- [x] `mobile/README.md` 如实改写（接口对照、口径说明）

## D. 收尾

- 后端全量测试 **165 passed / 0 failed**（`mvn test`）
- 前端 vitest **27 passed**、`vue-tsc --noEmit` 与 `vite build` 通过
- 真实启动后端（8081）+ 前端（5173）+ 移动 H5，浏览器逐页验证
- 提交前人工确认（待用户）
