# 全局 Goal：能源 EMS 过夜自主执行任务（至次日 09:00）

> 本文档是唯一的任务来源。执行者按此推进，不重新发明目标，不重做已完成项。
> 执行模式：autoresearch/goal-loop——每个工作包走「实现 → 全量验证 → 通过保留 / 失败回滚」闭环，
> **时间盒硬停次日 09:00**，轮数不设上限（预估 ≥ 12 轮，每 WP ≥ 1 轮完整闭环）。
> 每轮结束：跑 `mvn verify`，绿了 commit 并进入下一 WP；红了最多重试 2 次后回滚该 WP 改动，不得带病前进。

---

## 0. 不可逾越的硬边界（高于一切进度压力）

1. **三道人工卡点**（不因过夜而失效）：
   - 涉及金额/计费/结算口径的改动 → 实现可以写、测试可以跑，但**必须在产出物中列「AI 计算 vs 手算/旧值」差异表**，标注「待业务签字」，禁止自称已获业务批准；
   - 不执行任何面向生产/共享环境的 DDL、部署、push；本地 git commit 允许且必须；
   - 不改 Controller 返回结构（前端契约），新增字段允许、删除/改名禁止。
2. **危险命令**（DROP/TRUNCATE/无 WHERE 的 UPDATE·DELETE/递归 rm）禁止。
3. **不虚报**：测试失败就说失败；没跑过的验证不许写「通过」；跳过的项要明说。所有结论以命令输出为证。
4. **最小改动**：Edit 精确替换，不整文件重写；不顺手重构与 WP 无关的代码。
5. **删除测试换绿 = 失败**。测试总数只许增不许减（当前基线：40 单测 + 7 IT）。

---

## 1. 环境事实（已验证，勿再探测）

| 项 | 事实 |
|---|---|
| OS / Shell | Windows 11，Git Bash |
| JDK | 21（Eclipse Adoptium） |
| Maven | `D:\C-Moved\Users\27374\.m2\wrapper\dists\apache-maven-3.9.12\79931fd5c7d55aacb7af590779e9e4d3e4003e63fe9818ad25bdc5e505bf8990\bin\mvn`（不在 PATH） |
| Node | v24 + npm 12（前端 `npx vite build` 可用；`vue-tsc` 有存量错误见 G8） |
| Docker | **不存在**。Testcontainers 不可用 |
| 集成测试 | 已接 Zonky 进程内 PG（`AbstractIT`），跑 `mvn verify` 即可，无需 Docker |
| Redis | 本机服务运行中 `localhost:6379`，密码见 `backend/src/main/resources/application-dev.yml` |
| 本地常驻 PG | 无。需要时用 Zonky 已下载的 PG 二进制 initdb 起常驻实例（见 G1） |
| 版本控制 | git 已初始化（main 分支，3 个 commit），commit 允许，push 禁止 |
| MQTT | dev 配置 `mqtt.enabled: false`，遥测走 HTTP `/api/devices/telemetry`，过夜任务不需要 EMQX |

## 2. 当前基线（2026-10-30 凌晨，commit 0771680）

已完成并测试证明，**不要重做**：
- W0 验证基建：failsafe + Zonky；3 个存量 IT 修复后首次真实跑绿（曾漏 Bearer 前缀）
- W1 站点隔离：`TenantContextHolder` 会话 + 拦截器每请求恢复 + `TenantContext.assertSiteVisible` 越权 403（`SiteAccessControlIT`）
- W2 告警接线：遥测上报自动触发责任链（`TelemetryAlertFlowIT`）
- W3 权限：`StpInterfaceImpl` + `@SaCheckRole`（`RoleAccessControlIT`）；登录响应已含 `roles`
- W4 遥测批写：`TelemetryBuffer` 有界队列 + 500ms 批量 flush + SN 缓存
- W5 依赖清理：liteflow/RocketMQ starter 已删（pom 与 compose 均无）
- W6 SQL 收敛：V3 迁移对齐现网；根目录补丁 SQL 已删
- W8 计费真实化：`TelemetryTariffComputeServiceImpl`（遥测逐时增量 + DB 费率 + tariff_demand 需量价），`TariffReconciliationIT` 对账 = 手算基准
- 测试基线：**40 单测 + 7 IT 全绿**

已知遗留（本任务要处理的入口）：
- `RevenueService.calculateDaily` 内部仍是硬编码 mock 输入（`valleyChargeKwh=120` 等）
- 前端页面数据来源未审计（疑似大量写死数据）
- 账单只有手工触发接口，无定时任务
- 日志无 TraceId；密码等敏感配置未全部环境变量化
- 前端 `vue-tsc` 存量错误：`views/vpp/Settlement.vue`、`views/vpp/Signing.vue`、`views/wizard/DeviceWizard.vue`
- `device_telemetry` 未启用 hypertable（现网也未启用，保持一致，不擅自启用）

## 3. 全局目标（一句话）

**到次日 09:00，系统在真实启动状态下，所有页面数据均来自数据库并经真实 API 渲染，收益计算脱离 mock 输入，账单自动生成，日志/安全/测试满足原始需求规范，`mvn verify` 全绿 + Playwright 主流程通过 + 性能三项有实测数字，并交付逐条对照原始需求的对齐矩阵。**

### 总验收清单（每项都要有命令级证据）

1. `mvn verify`：单测 ≥ 40、IT ≥ 7，全绿，BUILD SUCCESS
2. 后端真实启动：健康端点 200，日志含 TraceId 格式 `时间|级别|TraceId|模块|消息`
3. 前端：`npx vite build` 成功且 `npx vue-tsc --noEmit` **0 error**
4. Playwright（Chrome）：登录→首页→储能策略→收益报表→告警中心 全流程通过，截图留档，console 无 JS 错误
5. 页面数据源审计表：每个页面 → 数据来自哪个 API → 该 API 读哪张表；**不允许存在写死数据的页面**
6. 收益真实化对账表（telemetry 驱动 vs 旧 mock），标注待业务签字
7. 性能实测：100 站点并发上报 P95、1 个月曲线查询、50 并发登录——给出真实数字（不达标如实写）
8. 需求对齐矩阵：原始需求 4.1~9 逐条「已实现/部分/偏差/未做 + 证据 + 理由」
9. `git log`：每个 WP ≥ 1 个 commit，信息符合 Conventional Commits

---

## 4. 工作包（按序执行；每包独立 commit）

### G1 真实运行环境（一切 E2E 的基座，~1h）
- 用 Zonky 已缓存的 PG 二进制（`~/.embedded-postgres` 或 `~/.m2` 中 embedded-postgres-binaries-windows-amd64 解压后的 `bin/initdb`/`pg_ctl`）initdb 一个常驻数据目录，端口 5432，库名/账号对齐 `application-dev.yml`（energy_ems/energy）
- 启动后端（dev profile），确认 Flyway V1-V3 执行成功、健康端点 200
- 前端 `npm run dev` 起服务
- 验收：两个服务常驻（记录 PID 与日志文件路径）；`curl` 健康检查输出贴进报告
- 注意：PG 数据目录放 `D:\orcaworkspaces\energy-ems-v2\.local-pg\`（gitignore）

### G2 前端数据源 DB 化（核心 WP，~3h）
- 逐页审计 `frontend/src/views/**`（19 个页面）：列出每处写死的数据（数组常量、假报表数字）
- 缺的后端 API 按现有风格补（Controller→Service→Mapper，含站点守卫与权限注解），不为前端造假接口
- 改造所有页面走真实 API；ECharts 数据来自接口返回
- 验收：产出「页面→API→表」数据源审计表；Playwright 打开各页无 console error
- 契约约束：只新增接口/字段，不改既有字段名

### G3 演示种子数据 V4（~1.5h）
- `V4__demo_seed.sql`：幂等（ON CONFLICT DO NOTHING / 固定 ID 段 200+，避开测试用 9xxx）
- 内容：≥3 个站点（factory/evcs 各有）、每站点 PCS/逆变器/电表/充电桩设备、**7 天 × 24h × 多指标遥测**（用 `generate_series` 批量生成，符合设备量级：≥3000 行）、对应日账单/收益/告警/VPP 记录、若干普通用户及站点绑定
- 验收：全新 Zonky 库跑 Flyway 全链成功；既有 7 个 IT 仍全绿；页面有真实数据可渲染
- 注意：种子含时间序列，须与 `TelemetryBuffer` 的写入格式（`time`/`device_sn`/`metric`/`value`）一致

### G4 收益计算真实化（~2h，卡点1）
- `RevenueService` 去 mock 输入：谷充/峰放电量从 telemetry（PCS 指标）取，充电营收从充电桩遥测/会话数据取，价差读费率方案
- 产出对账表（真实计算 vs 旧 mock vs 手算），**标注待业务签字**
- 验收：新增单测 + 1 个对账 IT（模式参照 `TariffReconciliationIT`）

### G5 账单/收益定时任务（~1h）
- 每日 00:30 生成前一日日账单（遍历全部站点，复用 `BillDailyService.generate`）；每月 1 日 01:00 汇总月账单
- 幂等：重跑不重复计费；失败不阻断其他站点（逐站点 try/catch + 错误日志）
- 验收：单测 mock 时钟验证调度逻辑 + IT 验证两站点批量生成

### G6 日志规范（~0.5h）
- MDC Filter 生成 TraceId（无 TraceId 的入口如定时任务自行生成），logback pattern 改为 `时间|级别|TraceId|模块|消息`，按天滚动保留 30 天
- 验收：启动日志与一次请求日志符合格式；现有测试不因日志改动受影响

### G7 安全收尾（~1h）
- 敏感信息环境变量化：`application*.yml` 中密码全部 `${ENV:默认}` 形式；默认值仅限本地 dev
- 全局 XSS 过滤（请求参数 HTML 转义 Filter）；登录接口简单限流（同用户名 1 分钟 5 次，Redis 计数）
- 前端 `request.ts`：401 统一跳登录、403 统一提示
- 验收：现有全部测试仍绿；新增限流单测

### G8 前端质量（~1h）
- `vue-tsc` 存量错误清零（三个文件 + 审计中新引入的）；引入/运行 ESLint+Prettier 对改动过的文件过一遍
- 验收：`npx vue-tsc --noEmit` 0 error；`npx vite build` 成功

### G9 Playwright E2E + 性能实测（~2h）
- Playwright（MCP 或脚本）走：登录 → 首页概览 → 储能策略 → 收益报表 → 告警中心 → 后台用户管理（admin）；截图 + console 检查
- 性能：复用 `performance/locustfile.py` 或写 JMeter 计划，压三个场景（100 站点上报 P95<200ms 目标 / 1 个月曲线 <1s / 50 并发登录），输出真实数字到报告
- 验收：golden path 通过截图在案；性能结果如实记录（未达标写明瓶颈分析，不硬凑）

### G10 需求对齐审计 + 交付报告（收尾必做，~1h）
- 对照原始需求 4.1~9 逐条产出对齐矩阵（已实现/部分/偏差/未做 + 证据文件:行号 + 理由）
- 已知偏差如实列出：短信/推送网关未接（NotifyNode 落库+日志）、hypertable 未启用、RocketMQ 以进程内批量缓冲替代（已获用户认可）、户用 APP 未动（P2）
- 汇总 `EXECUTION-REPORT.md`：各 WP 状态、测试证据（命令+输出摘要）、对账表、性能数字、待人工确认清单（收益口径签字等）、遗留风险
- 最终全量 `mvn verify` + 构建 + E2E 各跑一遍作为收官证据

## 5. 明确不做（防 scope 爬升）

户用 APP / uni-app、大屏视觉美化、真实短信/推送网关对接、生产部署与 push、hypertable 启用、AI 预测模块增强、跨仓库契约变更。

## 6. 进度心跳与止损

- 每完成一个 WP：commit + 在 `EXECUTION-REPORT.md` 追加一行进度（时间|WP|状态|证据）
- 单 WP 连续 2 轮修不绿 → 回滚该 WP，记录原因，进入下一 WP（进度优先于完美）
- 08:30 起无论进行到哪：停止新 WP，进入 G10 收尾与报告
- 09:00 硬停：输出最终报告，未完成项如实列入遗留清单
