# 源枢能源管理平台（Energy EMS）

一站式**储能/光储充电站运营管理平台**：设备接入 → 遥测采集 → 计费账单 → 收益分析 → 告警运维 → 虚拟电厂，全链路真实数据闭环，内置演示数据池开箱即跑。

> **技术栈**：Java 21 · Spring Boot 4.1 · MyBatis-Plus · Sa-Token · PostgreSQL/TimescaleDB · Redis · EMQX (MQTT) · Kafka (可选) · Vue 3 · Vite · TypeScript · Element Plus · ECharts · uni-app

---

## ✨ 系统亮点

- **单体内聚、领域分包**——22 个业务域（system/site/device/tariff/billing/revenue/alert/evcs/ocpp/vpp/ai/enterprise…）按领域而非技术分包，模块间只经 Service 接口调用；部署一个 jar，运维成本 ≈ 0
- **真实计费闭环**——账单由遥测逐时增量 × DB 费率方案真实聚合（非 mock），费率快照建版 + 账期状态机 + 幂等补算 + billVersion 版本链，任何一笔金额可溯源到**已落库的**原始遥测（摄入层为有界缓冲：队列满时已接收帧保留，HTTP 返回 507 由发送方重试，MQTT 直连保留当前帧重试，Kafka 等入队后提交位移。HTTP 队列拒收仍按站点计日留存；存在丢弃的账期拒绝封账，见 `telemetry_drop_log`）
- **多协议设备接入**——MQTT（EMQX HTTP 认证回调 + 主题级 ACL）/ Modbus RTU / IEC-104 三种协议 SPI 插拔，设备 API-Key 签发/轮换/吊销全生命周期管理
- **多租户 + 站点级数据隔离**——可见站点集合登录时写入会话，服务层 `assertSiteVisible()` 逐请求强制收口；越权访问一律 403/404，权限矩阵有集成测试固化
- **三级告警责任链**——阈值 → 去重 → 通知手写责任链（60 秒规则缓存热路径零查库），值回落自动恢复、静默期 Redis TTL、webhook 渠道推送（企微/钉钉/飞书，SSRF 守卫）
- **虚拟电厂（VPP）**——签约容量计费 → 调度登记 → 周期结算 → 指纹更正（幂等 requestId + inputFingerprint 双保险）→ 版本链 current/superseded 可追溯
- **AI 辅助**——次日负荷/光伏预测（同日型近期加权，回测 MAPE 报告）、TOU 充放电优化建议、LLM 运营诊断（事实表注入，缓存 10 分钟）
- **内置模拟器**——合成曲线走真实上报管道（TelemetryBuffer → 计费/告警），真实设备上报后自动让位 10 分钟；演示数据池开箱即跑
- **可观测内建**——20 个业务指标（遥测/计费/策略/告警）Prometheus 抓取，8 条最小告警集 + promtool 用例 + Grafana 面板随仓库交付
- **自动化回归**——`mvn verify` 运行后端单测和集成测试（Zonky 进程内 PG，免 Docker）；CI 运行 Web 单测、Chromium 端到端回归，以及移动端类型检查、H5 和微信小程序构建

## 💻 运行环境

| 组件 | 版本 | 必需 |
|---|---|---|
| JDK | 21（Temurin 实测） | ✅ |
| PostgreSQL / TimescaleDB | 15+ / 2.x（V23 自动建超表，V71 压缩+保留策略） | ✅ |
| Redis | 6+ | ✅ |
| Node.js | 20+（前端/移动端） | 前端/移动端 ✅ |
| Maven | 3.9+ | ✅ |
| EMQX | 5.7（MQTT 接入时） | 可选 |
| Kafka | 3.8（跨进程遥测总线时） | 可选 |
| Docker Compose | v2（一键起全栈） | 可选 |

## 🏗️ 系统架构

```
                    ┌──────────────────────────────────────────────┐
   设备侧           │                energy-admin (8081/8082)       │        客户端
   ──────────       │  ┌────────┐ ┌────────┐ ┌────────┐ ┌───────┐  │   ─────────────
   充电桩 ─MQTT─▶   │  │ device │ │ tariff │ │ billing│ │ revenue│  │   管理后台 Vue3
   储能PCS ─Modbus─▶│  │ 遥测/  │ │ 费率/  │ │ 日/月  │ │ 套利/  │  │   (5173 dev)
   逆变器 ─IEC104─▶ │  │ 告警链 │ │ 快照   │ │ 账单   │ │ 需量   │  │   H5 移动端
        │           │  └────────┘ └────────┘ └────────┘ └───────┘  │   (5174 dev)
        │ HTTP      │  ┌────────┐ ┌────────┐ ┌────────┐ ┌───────┐  │        │
        └─API-Key─▶ │  │ evcs   │ │  vpp   │ │   ai   │ │ system│  │◀── REST + SSE
  Kafka 总线(可选)▶ │  │ 充电   │ │ 虚拟电厂│ │ 预测/LLM│ │ 用户/ │  │   实时推送
                    │  └────────┘ └────────┘ └────────┘ │ 租户   │  │
                    │         TelemetryBuffer ─┐         └───────┘  │
                    └──────────────────────────┼────────────────────┘
                                               ▼
                    PostgreSQL/TimescaleDB (账单溯源)   Redis (实时状态/会话)
```

**数据流**：设备帧（MQTT/Modbus/104/HTTP）→ 协议 SPI 解码 → `TelemetryBuffer` 有界队列（500ms 批量）→ TimescaleDB 落库 + 心跳合并 + 告警责任链 → 日账单（遥测×费率快照）→ 月汇总（完整性守卫）→ 收益装配 → 大屏/报表/移动端。

## 📦 业务模块结构

```
backend/src/main/java/com/energy/
├── system/      # 用户/角色/菜单/租户/白标/操作日志/模块授权(license)
├── site/        # 站点档案/用户-站点绑定（数据隔离锚点）/站点详情（枢纽页取数）
├── device/      # 产品物模型/设备台账/生命周期/命令(ACK 闭环)/遥测缓冲/设备遥测历史查询
├── iot/         # 协议 SPI（mqtt/modbus/iec104）/EMQX 认证回调/设备 API-Key/Kafka 总线
├── tariff/      # 费率方案/分时时段/阶梯/快照建版（纯 POJO 引擎可独立单测）
├── billing/     # 日/月账单/账期锁定/手动抄表/幂等任务引擎/Excel 导出
├── revenue/     # 峰谷套利/需量节省/充电收入/投资回收期
├── alert/       # 责任链(阈值→去重→通知)/静默/通知渠道(webhook)/确认恢复/落库后发事件(规则可设自动建工单)
├── evcs/        # 充电桩定价/会话状态机(charging→finished)/枪收益
├── ocpp/        # OCPP 2.0.1 CSMS WebSocket 协议栈/Schema 校验/防双计费桥接
├── vpp/         # 虚拟电厂签约/调度/结算/更正版本链
├── ai/          # 负荷/光伏预测/回测准确率/调度建议/LLM 运营诊断/策略引擎(灰度+离线评估)
├── enterprise/  # 企业能源领域模型(V96)/八项领域能力引擎(V97–V100：清算/总账/下发门禁/OTA/质检/平衡/AI/同步)/业务过账(BusinessLedgerService)
├── carbon/      # 碳排因子/月度核算
├── dashboard/   # 大屏聚合/站点就绪度检查/看板配置
├── oneline/     # 一次图设计器(拓扑校验)/运行态
├── report/      # 自定义报表模板(行指标/聚合)/Excel 导出
├── workorder/   # 工单状态机(open→processing→resolved→closed)/告警转单/监听告警落库事件自动建单
├── compute/     # 虚拟计算点位（{引用} 公式语法，保存时预解析）
├── demand/      # 需量序列/月度汇总
├── platform/    # 平台运营概览/积木授权
└── common/      # Result/异常(错误码语义)/租户上下文/指标(20 项)/SSRF 守卫/会话撤销
```

**前端** `frontend/`：44 个页面 · 50 条路由——平台运营/租户管理/站点设备/费率账单/收益碳排/告警工单/大屏设计器/一次图/充电/VPP/AI/接入向导。
侧栏由后端 `sys_menu` 树单一事实源渲染（场景切换器 `/scene` 已下线，菜单按用户任务分组，见 `V102`）；新增站点详情 `/sites/:id`（档案/运行曲线/设备/告警/账单）与账单与月结 `/billing/monthly`，设计与验收证据见 [docs/reviews/UX-OVERHAUL.md](docs/reviews/UX-OVERHAUL.md)。
**移动端** `mobile/`：uni-app H5/小程序——首页概览/设备查询与策略下发/收益报表（多站点切换）/告警/个人中心。

## 🗂️ 目录结构

```
energy-ems-v2/
├── backend/                    # Spring Boot 单体（一个 jar 跑全部）
│   ├── src/main/java/com/energy/   # 20 业务域，见上
│   ├── src/main/resources/
│   │   ├── application.yml         # 公共配置（MQTT 默认关、监控默认只露 health）
│   │   ├── application-dev.yml     # dev：模拟器开、API 文档开
│   │   ├── application-prod.yml    # prod：模拟器关、文档禁、V73 生产基线守卫
│   │   ├── db/migration/           # Flyway 至 V103（V73 生产基线 / V79–V88 闭环与幂等 / V91–V94 OCPP / V95 影子映射 / V96–V100 企业领域模型与并发加固 / V101–V103 站点枢纽、菜单重组与业务链闭环）
│   │   └── mapper/                 # 自定义 SQL 的 XML（19 个 Mapper / 49 条语句；BaseMapper 通用方法仍由 MP 注入）
│   └── src/test/                   # 666 UT 例 + 418 IT 例，3 例跳过（KafkaTelemetryBrokerIT 2 例 + SimulatorCommandBrokerIT 1 例；合并验证 `mvn -B clean verify` 实跑）
├── frontend/                   # Vue3 管理后台（44 页面，vitest + Playwright e2e）
├── mobile/                     # uni-app 移动端（H5 + 小程序）
├── deploy/
│   ├── emqx/                   # EMQX 5 认证/授权 HOCON（HTTP 回调 + 主题 ACL）
│   ├── monitoring/             # Prometheus 抓取/8 条告警集/promtool 用例/Grafana 面板
│   ├── nginx.conf              # 公网入口（CSP/SSE 透传/actuator 404）
│   └── sql/                    # bootstrap-admin.sql.example（生产首管受控模板）
├── k8s/                        # K8s 清单（namespace/stateful/deploy/configmap/secret 全套）
├── docs/                       # 分区文档：architecture / protocol / operations / product / walkthrough / reviews / archive
├── docker-compose.yml          # PG/Redis/EMQX/Kafka/admin/web 一键起（--profile monitoring 加监控）
├── .env.example                # 凭据模板（复制为 .env 填写）
└── TECH-DEBT.md                # 技术债账本（含证据与核验时间）
```

## ⚙️ 快速开始

### 〇、准备凭据

```bash
cp .env.example .env
# 编辑 .env：DB_PASSWORD / REDIS_PASSWORD / EMQX_DASHBOARD_PASSWORD / E2E_ADMIN_PASSWORD
```

> dev profile 启动时自动读取根目录 `.env`；同名环境变量优先级更高。**不再内置真实口令**。

### 一、Docker Compose 一键起（推荐）

```bash
# 先构建后端 jar（Dockerfile 只 COPY 预制 target/energy-admin.jar，不打包 Maven，
# 跳过这步 compose build 会因文件缺失失败）与前端产物（nginx 只读挂载 ./frontend/dist）
cd backend && mvn -DskipTests package && cd ..
cd frontend && npm ci && npm run build && cd ..

docker compose up -d
# 可选：加监控（Prometheus + 告警规则）
# .env 中设 MANAGEMENT_EXPOSE=health,info,metrics,prometheus 后：
# docker compose --profile monitoring up -d prometheus
```

| 服务 | 地址 |
|---|---|
| 管理后台 | http://localhost（nginx 80） |
| 后端 API | http://localhost:8082 |
| API 文档 | Springdoc 仅在 **dev 本机跑法**提供（http://localhost:8081/doc.html）；compose 路径为 prod profile，springdoc 已关闭且容器端口为 8082，无 API 文档 |
| EMQX Dashboard | http://localhost:18083（admin / `.env` 中的 `EMQX_DASHBOARD_PASSWORD`） |

### 二、本地手工跑（开发模式）

**后端**（需 JDK 21、本机 PG+Redis）：
```bash
# 首次：用超管初始化库/角色/TimescaleDB（幂等；无 TimescaleDB 时去掉脚本里的扩展与授权段即可走分区兜底）
psql -h 127.0.0.1 -U postgres -d postgres -v pw="$DB_PASSWORD" -f deploy/sql/local-pg-init.sql
cd backend
mvn -DskipTests package
java -jar target/energy-admin.jar          # 默认 8081；连 localhost:5432/energy_ems
# 可覆盖：DB_URL / DB_USER / DB_PASSWORD / REDIS_HOST / REDIS_PORT / REDIS_PASSWORD
```

**前端**：
```bash
cd frontend
npm install
npm run dev                                 # http://localhost:5173
```

**移动端**：
```bash
cd mobile
npm install
npm run dev:h5                              # http://localhost:5174
```

**首次启动** Flyway 自动执行至 V103：
- dev/演示库写入超管 `admin / admin123`（BCrypt，登录后请改）+ 4 个产品物模型 + 深圳分时电价方案 + **V4 演示数据池**（3 站点/12 设备/近 7 天遥测曲线/账单/告警/VPP 全套）
- **prod 库自动守卫**（V73）：停用默认凭据超管、精确清除演示数据——首管管理员走 `deploy/sql/bootstrap-admin.sql.example` 受控流程

### 三、跑测试

```bash
cd backend
mvn clean verify        # 单测和集成测试（Zonky 进程内 PG + 本机 Redis，免 Docker）

cd frontend
npm test                # Vitest
npx playwright test     # Chromium 端到端测试（需 .env 中 E2E_ADMIN_PASSWORD）
```

验证真实 MQTT 和 Kafka 时，另启动回环地址上的隔离 broker，并在运行 `mvn clean verify` 的进程中设置
`CLOSURE_MQTT_BROKER=tcp://127.0.0.1:<port>` 与 `HSCALE_KAFKA_BOOTSTRAP=127.0.0.1:<port>`。
该配置启用 MQTT 命令回执与遥测落库，以及 Kafka 消费组与应用遥测落库回归。

## 🌈 核心功能

| 域 | 能力 |
|---|---|
| **设备接入** | 物模型模板（PCS/逆变器/电表/充电桩）、设备台账、生命周期（安装→维护→报废终态）、API-Key 签发/轮换/吊销、命令下发 + ACK 结果查询、在线离线心跳判定 |
| **遥测采集** | MQTT/Modbus RTU/IEC-104/HTTP 四通道、有界队列批量落库（MQTT QoS 1 支持手动确认）、实时状态 Redis 缓存（断路器降级）、Kafka 总线（可选，死信计数）、设备遥测历史查询（`GET /api/devices/{id}/telemetry`，Web 设备详情与移动端曲线取数） |
| **计费账单** | 分时电价/阶梯/需量三类费率、费率快照建版（已快照禁改价）、日账单遥测逐时聚合、账期锁定、月汇总完整性守卫（缺日/重复/零电量拒绝）、billVersion 补算版本链、Excel 导出、账务过账（月账单确认/收款登记/充电结算/VPP 结算与更正自动写总账凭证，与业务写入同事务） |
| **收益分析** | 峰谷套利（充放电曲线）、需量节省（15 分钟窗口）、充电收入、投资回收期、收益构成占比 |
| **告警运维** | 三级（urgent/important/info）规则、责任链评估、值回落自动恢复、确认/恢复/静默、webhook 渠道（minLevel 过滤 + 测试发送）、工单状态机 + 告警一键/批量转单、规则级「自动建工单」开关（告警落库后经事件建单，alert 模块不直接依赖 workorder） |
| **充电业务** | 桩定价（电费+服务费）、充电会话状态机（遥测驱动开/结算）、桩监控实时订阅、充电收益日/月 |
| **虚拟电厂** | 签约（容量/电量单价）、调度登记（可调容量守卫）、周期结算（409 当月未完守卫）、更正链（指纹预览 → 幂等提交 → 版本链）、解约（未来预约拒绝） |
| **AI 能力** | 次日负荷/光伏预测（basis 口径声明）、回测 MAPE 准确率、TOU 充放电建议、LLM 运营诊断（admin 限定）、储能策略灰度发布 + 离线评估指纹去重 |
| **平台运营** | 租户开通/停用/白标、模块授权（激活码签发/激活/吊销）、平台运营概览、操作日志全量留痕 |
| **可视化** | 大屏设计器（卡片类型白名单/画布校验/发布两态）、一次图设计器（拓扑/绑定校验）+ 运行态、40+ 业务页面 |

## 🖥️ 页面导览（本地演示）

| 路由 | 页面 | 路由 | 页面 |
|---|---|---|---|
| `/platform` | 平台运营概览 | `/asset/devices` | 设备台账 |
| `/asset/sites` | 站点管理 | `/sites/:id` | 站点详情（档案/运行曲线/设备/告警/账单） |
| `/asset/wizard` | 接入向导 | `/billing/monthly` | 账单与月结（原收益报表的账单管理页签，已独立成页并按站点限定范围） |
| `/asset/tariff` | 费率方案 | `/revenue/report` | 收益报表 |
| `/carbon` | 碳排管理 | `/alert/center` | 告警中心 |
| `/alert/rules` | 告警规则 | `/workorders` | 工单 |
| `/strategy/energy-storage` | 储能策略 | `/energy/analysis` | 能耗分析 |
| `/evcs/dashboard` | 充电概览 | `/vpp/signing` | VPP 签约/结算 |
| `/oneline-view` | 一次图运行态 | `/bigscreen/designer` | 大屏设计器 |
| `/admin/licenses` | 模块授权 | | |

> 小白学习：双击打开 **[docs/archive/handbook.html](docs/archive/handbook.html)**（无需联网，三标签：快速上手 / 架构图解 / 架构地图）。

## 🔐 安全模型

- **认证**：Sa-Token 会话（Redis 存储），登录失败限流（429），改密/停用/删号 afterCommit 即踢下线
- **鉴权**：管理接口 `@SaCheckRole(SUPER_ADMIN/admin)`；资源归属服务层强制（跨租户 404 防探测，内置保留角色码全视角禁改删）
- **租户隔离**：可见站点集合会话化 + `assertSiteVisible()` 逐请求收口；计费任务入口幂等复用前同样鉴权
- **设备面**：API-Key 哈希存储（明文仅签发时一次可见）、EMQX HTTP 认证回调 + 主题 ACL（`no_match = deny`）、伪造 SN 上报不可绕过
- **纵深**：全局错误码语义（输入 400/冲突 409/越权 403/限流 429）、webhook SSRF 守卫（拒内网/元数据端点）、nginx CSP + actuator 404、生产库 V73 基线守卫（默认凭据自动停用）

## 📊 可观测性

- **指标**：`/actuator/prometheus` 暴露遥测接收、拒收、冲刷失败与队列水位，以及计费任务、策略评估、告警和 MQTT/SSE 连接指标。
- **告警**：`deploy/monitoring/alerts.yml` 9 条规则（丢弃/冲刷失败/水位/Redis 降级/死信/计费失败/策略停摆/实例不可达/MQTT 断连），promtool check + test 双校验在 CI 门禁
- **面板**：`deploy/monitoring/grafana-dashboard.json` 一键导入
- **API 文档**：dev 环境 `http://localhost:8081/doc.html`（prod 禁用）

## 🧪 质量基线

| 层 | 规模 | 入口 |
|---|---|---|
| 后端 UT | 666 用例（合并验证 `mvn -B clean verify` 实跑，含严格无环检查） | `mvn test` |
| 后端 IT | 418 用例，3 例跳过（KafkaTelemetryBrokerIT 2 例 + SimulatorCommandBrokerIT 1 例；Zonky 内嵌 PG、独立 Redis） | `mvn verify`（failsafe） |
| 前端单测 | 65 用例 / 7 spec 文件（实跑） | `npm test` |
| 前端 e2e | 48 场景 / 7 spec 文件（实跑；含页面健康巡检与 `/admin/ocpp` 菜单可达） | `npx playwright test` |
| CI | 后端 clean verify、Web 单测与构建、独立 PostgreSQL/Redis 上的 Chromium 回归、移动端类型检查及 H5/微信小程序构建、promtool 规则校验 | `.github/workflows/ci.yml` |

> 口径提示：spec 是**文件数**，用例/场景是**执行条目数**，两者不可互换；前端 e2e 文件数 7 与场景数 48 系不同维度。

合并到 `main` 所触发的镜像发布须等上述检查通过，并使用同一次 CI 产出的已验证 JAR。浏览器回归使用该 JAR 与 Web 构建产物，测试管理员凭据在隔离库内初始化。发布工作流止于 GHCR 推送，目标环境部署按运维手册执行。

## 📖 深入文档

| 文档 | 内容 |
|---|---|
| [docs/README.md](docs/README.md) | **文档索引**：权威入口、目录分区与维护规则 |
| [docs/RELEASE-STATUS.md](docs/RELEASE-STATUS.md) | **当前发布状态**：CI 证据、上线边界与剩余风险 |
| [docs/product/PRODUCT-CAPABILITY-MATRIX.md](docs/product/PRODUCT-CAPABILITY-MATRIX.md) | **产品能力矩阵**：能力口径、自动化证据与生产边界 |
| [docs/architecture/ARCHITECTURE-OVERVIEW.md](docs/architecture/ARCHITECTURE-OVERVIEW.md) | 架构总览 |
| [docs/operations/platform-ops.md](docs/operations/platform-ops.md) | 运维手册（部署清单/积木授权运营） |
| [docs/operations/PRODUCTION-LOGGING.md](docs/operations/PRODUCTION-LOGGING.md) | 生产日志：报障 traceId、请求/后台任务关联、文件留存与进程崩溃取证 |
| [docs/operations/HORIZONTAL-SCALE.md](docs/operations/HORIZONTAL-SCALE.md) | 双实例配置、V73 升级、工单投递排障与验收 |
| [docs/protocol/protocol-spi.md](docs/protocol/protocol-spi.md) | 设备协议 SPI 扩展指南 |
| [docs/architecture/timescale-design.md](docs/architecture/timescale-design.md) | TimescaleDB 超表/压缩/保留设计 |
| [docs/protocol/PROTOCOL-STANDARDS.md](docs/protocol/PROTOCOL-STANDARDS.md) | 协议标准与接入口径 |
| [docs/protocol/OCPP-INCREMENTAL-DESIGN.md](docs/protocol/OCPP-INCREMENTAL-DESIGN.md) | OCPP 2.0.1 CSMS 增量设计 |
| [docs/walkthrough/energy-ems-walkthrough.html](docs/walkthrough/energy-ems-walkthrough.html) | 完整走查单页（V94 基线，已入库脱敏） |
| [docs/architecture/MAPPER-XML-MIGRATION-DESIGN.md](docs/architecture/MAPPER-XML-MIGRATION-DESIGN.md) | 自定义 SQL 的 Mapper XML 迁移约定（19 XML / 49 条语句；含 `UPDATE…RETURNING` 的 `affectData` 处理） |
| [docs/reviews/PROJECT-COMPLETENESS-AUDIT.md](docs/reviews/PROJECT-COMPLETENESS-AUDIT.md) | 项目完整性审计（历史快照） |
| [docs/reviews/PROJECT-STRUCTURE-AUDIT.md](docs/reviews/PROJECT-STRUCTURE-AUDIT.md) | 项目结构审计（历史快照） |
| [docs/reviews/UX-OVERHAUL.md](docs/reviews/UX-OVERHAUL.md) | 界面与流程全量重构：导航单一事实源、站点枢纽、遥测查询、告警自动建单、账务过账；含验收证据与分层口径 |
| [TECH-DEBT.md](TECH-DEBT.md) | 技术债账本（每项含推迟理由/决策时点/证据） |
| [k8s/README.md](k8s/README.md) | Kubernetes 部署说明 |

## ❓ FAQ

**Q：默认账号密码？**
A：dev/演示库 `admin / admin123`（首次登录后请修改）。生产库 V73 守卫会自动停用该账号——首管走 `deploy/sql/bootstrap-admin.sql.example` 受控生成。

**Q：为什么日账单是 0 / 月账单 422？**
A：计费是真实口径——无遥测、无费率方案、账期锁定、计量不完整都会拒绝出单（422 带原因），不做静默补零。先接入向导绑定设备，让模拟器跑出遥测再触发。

**Q：模拟器数据从哪来？**
A：dev profile 自动开启，合成演示曲线走真实上报管道；真实设备一旦经 API-Key/MQTT 上报，模拟器对该 SN 自动让位 10 分钟。生产默认禁用。

**Q：MQTT 要开吗？**
A：默认关。启用 = `.env` 设 `MQTT_ENABLED=true` + compose 已挂载的 `deploy/emqx/` 认证配置；设备凭据在「设备 → 接入密钥」签发（SN 作 username、`ak_` Key 作 password）。

**Q：端口冲突？**
A：dev 默认 8081/5173/5174/5432/6379，compose 用 8082/80/18083。全部可经配置环境变量调整。

**Q：Windows 能跑吗？**
A：能。JDK 21 + Maven + 本机 PG/Redis（或 WSL/Docker 起 PG/Redis）即可；后端 jar 与前端 dev server 均在 Windows 实测。

## 📄 开源协议与商业授权

本项目采用 **[GNU Affero General Public License v3.0 (AGPL-3.0)](LICENSE)** 协议开源。

- 允许个人学习、技术评审以及遵守 AGPL-3.0 协议的开源衍生与部署（如修改源码后对外提供网络服务，需按协议向用户开放对应修改源码）。
- 如需用于**闭源商业部署、企业级二次定制交付或能源物联网现场排障与架构咨询**，请通过 GitHub 主页联系作者获取商业授权。
