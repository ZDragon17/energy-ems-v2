# 项目完整性审查报告（energy-ems-v2）

> **历史快照补记（2026-11-26 · 基线 39864e1）**
> 本报告是 `e03ea20` / `b5d65a0` **之前**的工作区快照，正文以现在时写的结论**只对快照时点成立**，不得据此判断当前仓库状态。此后 4 批提交 `b5d65a0 / 03fcd09 / abb7d2d / 39864e1` 已把相关 P0/P1 **全部闭环**：
> - P0-1「全部新交付代码未纳入版本控制」、P0-2「临时/调试残留未清理」→ 已入库、残留移出至 `D:\orca-backups\energy-ems-v2\` 并清理；
> - P1-1「OCPP 前端菜单不可达 + 无 E2E」→ `V93` 补 `/admin/ocpp` C 节点（绑 SUPER_ADMIN）+ 前端 E2E 巡检；
> - P1-2「README 数字过期（写 V89 / 486·318 / V92）」→ 已订正到 **V93 / 568 UT·92 套件 + 363 IT·88 套件（verify 实跑）**；README 体积 20KB→**21KB**、`docs/architecture/ARCHITECTURE-OVERVIEW.md` 11.5KB→**13.8KB**、版本 2026-11-05→2026-11-26 并补 3.6 / 3.7；
> - 「Mapper XML 0 个」→ 19 份 XML / 49 条语句已落地、Mapper 接口 SQL 注解归零（`03fcd09`）。
> **§1.1 数字口径订正**：`620 例 / 101 套件` 是把 `surefire-reports` 下 9 个历史残留 `*IT.txt`（合计 52 例）重复计入的错误口径（`568+52=620`、`92+9=101`），**不得再当权威数字**；权威为 **568 UT / 92 套件 + 363 IT / 88 套件（verify 实跑）**，UT 较历史**零增长 / 零回退**，不是「净增约 52 例」。
> **分数**：本报告 `7.5 / 10` 仅适用于快照时点。
> **P2 未闭环项保留**：正文第四节 P2-1~P2-9（OCPP KI 关闭证据、7 Handler 深度业务、出站 schema 校验 + 错误帧回执缓存 + purgeExpired 挂接、设备实例绑定版本、多实例会话亲和、ModuleAccessRules 宽兜底、周期性调度单实例假设、前端物模型编辑器细节、依赖/安全债、数据级多租户隔离）仍按账本受控延期，**不要一并勾掉**。

> 审查人：严过关（Yan）· QA 工程师　|　审查方式：只读核对（未改任何业务源码）　|　日期：2026-11-25
> 门禁命令：`cd backend && /d/Soft/apache-maven-3.9.5/bin/mvn -o verify`（历史已通过，本次未重跑全量）；`cd frontend && npm run build`（本次实测执行）
> 证据原则：所有结论附具体路径与数字；不虚报 PASS，不为凑问题编造。

---

## 一、完整性总览

### 1.1 测试数量（历史快照口径，已按 2026-11-26 实跑订正）

> **订正（2026-11-26，见顶部补记）**：下表快照里的 `620 例 / 101 套件` 是**错误口径**——把 `surefire-reports` 下 9 个历史残留 `*IT.txt`（合计 52 例）重复计入了 UT 聚合（`568+52=620`、`92+9=101`）。权威数字以 `mvn -o verify` 实跑为准：**568 UT / 92 套件 + 363 IT / 88 套件**，UT 较历史**零增长 / 零回退**。下表保留快照原值（加删除线）仅供追溯，**不得再当权威数字**。

| 口径 | UT（`surefire`） | IT（`failsafe`） | 合计 | 失败/错误 |
|---|---|---|---|---|
| 上次 `verify` 实测报告（XML 聚合，报告时间 2026-11-25 14:22） | ~~620 例 / 101 套件~~ → **568 例 / 92 套件** | **363 例 / 88 套件** | ~~983~~ → **931** | 0 失败 / 0 错误（UT 1 skip、IT 2 skip） |
| 源码注解静态统计（`backend/src/test/java`，183 个 java 文件） | 92 类 / 541 例 | 88 类 / 364 例 | 179 类 / 905 例 | — |
| 历史基线（最近的 OCPP 交付） | 568 | 363 | 931 | 全绿 |
| 更早基线（物模型+MQTT / 华为接入） | 538 / 529 | 322 / 320 | 860 / 849 | 全绿 |

注解统计：`@Test`=899、`@ParameterizedTest`=6（`@ValueSource`×4、`@CsvSource`×2）。快照报告例数（983）高于注解数（905）源于参数化展开（`@ValueSource`/`@CsvSource` 多值各计多例）叠加 9 个残留 `*IT.txt` 重复计入，属口径污染；IT 报告 363 vs 注解 364 为 1 例 skip 归集差异。**结论（订正）：UT 较历史基线零增长、IT 稳定在 363，无测试回退；原「净增约 52 例」是把残留 IT 报告重复计入的错误结论，已撤销。**

### 1.2 模块覆盖矩阵（源码注解口径，`com.energy.<module>`）

| 模块 | UT 类 | UT 例 | IT 类 | IT 例 | 备注 |
|---|---:|---:|---:|---:|---|
| integration（跨模块端到端） | — | — | 82 | 322 | 承载 device/thing/计费/OCPP 之外的全链路 IT |
| iot | 13 | 96 | — | — | 协议 Codec（含 SunSpec/MQTT 压缩/短码）+ 模拟器 |
| common | 16 | 86 | 1 | 4 | 拦截器/安全/日志/可观测 |
| ai | 10 | 64 | 2 | 3 | 策略评估 + 指纹竞态 |
| alert | 9 | 49 | — | — | 告警去重/责任链 |
| system | 8 | 39 | — | — | 权限/菜单/登录 |
| ocpp | 1 | 19 | 3 | 35 | 握手 12 + 分发 18 + 计费桥 5 + 消息 19 |
| billing | 6 | 36 | — | — | 计费引擎（端到端在 integration） |
| revenue | 6 | 26 | — | — | 收益装配 |
| tariff | 4 | 25 | — | — | 电价/需量 |
| workorder | 2 | 22 | — | — | Outbox 中继 |
| compute | 2 | 18 | — | — | 虚拟电表 |
| device | 4 | 15 | — | — | **仅 service 子包 4 类；thingmodel 无专门 UT，靠 IT 覆盖** |
| dashboard | 2 | 12 | — | — | — |
| vpp / site / oneline / carbon / report / demand | 各 1 | 4~8 | — | — | 单类薄覆盖，靠 integration IT 补足 |
| arch | 3 | 6 | — | — | 架构守卫（依赖环/写端点/计量不变量） |

**覆盖判断**：无核心模块零测试。device/thingmodel、billing、tariff 等模块的"薄 UT"由 `integration/` 下对应 IT（ThingModelIT、BillingEngineIT、TariffReconciliationIT 等）补足，属分层策略而非缺口。前端另有 13 个 `*.spec.ts`（7 单测 + 6 Playwright E2E），**但无 OCPP 页面 E2E**。

### 1.3 门禁与部署配置状态（本次实测）

| 门禁 | 结果 | 证据 |
|---|---|---|
| 部署链静态门禁 | **29/29 通过** | `python scripts/check-deploy-config.py` 实测，退出码 0 |
| 容量配置门禁 | **7/7 通过** | `python scripts/check-capacity-config.py` 实测，退出码 0 |
| 前端构建 | **通过**（29.16s） | `npm run build` 实测，`dist/assets/OcppChargers-*.js` 已产出 |
| 测试套件 | 0 失败 / 0 错误 | target/surefire-reports、failsafe-reports XML 聚合 |

**配置项一致性核对**（报文上限/压缩）：
- `deploy/emqx/emqx.conf:12` `max_packet_size = 64KB` 与 `k8s/configmap-emqx.yaml:24` 一致，注释均声明对齐后端。
- `backend/src/main/resources/application.yml:214` `max-packet-bytes: ${MQTT_MAX_PACKET_BYTES:65536}`（=64KB），`:216` `max-decompressed-bytes: ${MQTT_MAX_DECOMPRESSED_BYTES:262144}`，`:212` `compression-enabled: ${MQTT_COMPRESSION_ENABLED:true}`；`:82` OCPP 帧上限沿用同口径。**三处一致，无漂移。**
- `ModuleAccessRules` 覆盖 `/api/ocpp/**`(evcs,ADMIN)、`/api/devices/products/**`(读/写分离)、`/api/devices/telemetry`(pub)、thing 相关路径等；提供 `isCovered()`，由 `ModuleCoverageValidator` 启动期遍历全部 `/api` 端点 fail-fast，未登记即启动失败。**覆盖率机制完整（声明制，非逐端点硬编码，宽兜底风险见 P2）。**

---

## 二、五条功能链路闭环矩阵

图例：✅ 闭环/齐备　🟡 部分闭环/有缺口　❌ 缺失　➖ 该链不涉及此层

| 链路 | 前端 | API | 服务 | 落库 | 测试 | 模拟器 | 结论 |
|---|---|---|---|---|---|---|---|
| ① 物模型（ThingModel/SunSpecPointMap/版本快照/导入 API/Products 页） | ✅ `frontend/src/views/admin/Products.vue`（版本、快照、SunSpec 映射、一键导入、派生） | ✅ `ThingModelController` + 导入/版本端点 | ✅ `ThingModelService`/`SunSpecPointMapService`/`ThingPointMapFacade`/`RegisterMapCache` | ✅ `V89__sunspec_point_map.sql` + `V90__thing_model_versioned_points.sql` | ✅ `ThingModelIT`/`ThingModelVersioningIT`/`SunSpecSpiIT` | 🟡 无专属模拟器，复用 SunSpec/MQTT 网关 | **闭环** |
| ② MQTT（压缩/短码/大小限制/落库/模拟器） | ➖ 协议层，无前端页 | ✅ `POST /api/devices/telemetry`（pub 规则） | ✅ `MqttConfig`/`TelemetryInboundHandler`/`PayloadCompressionUtil`/`MqttJsonCodec` | ✅ `device_telemetry` + `V86` 幂等 + `V87` 丢弃日志 | ✅ `MqttCompactFrameTest`/`PayloadCompressionUtilTest`/`MqttCompactInboundIT`/`TelemetryIngestIntegrityIT` | ✅ `simulators/mqtt_compact/device_publisher.py` | **闭环** |
| ③ SunSpec A（网关模型链 + 动态 SF） | 🟡 Products 页配置点位映射；网关侧为 Python | 🟡 经物模型 SunSpec 映射 API 间接配置 | ✅ `SunSpecCodec`/`SunSpecModelCatalog`/`HuaweiSun2000Codec`，按运行时 `sunssf` 换算、越界拒绝 | ✅ `V89` 映射表 + `device_telemetry` | ✅ `SunSpecCodecTest`/`RealDeviceModbusFrameTest`/`SunSpecSpiIT`，`test-frames.txt` 含 NORMAL/SF_MINUS_1/BAD_SF | ✅ `simulators/sunspec/gateway.py` + `simulators/huawei_sun2000/gateway.py` | **闭环** |
| ④ SunSpec B（后端原生 codec + V89 映射 + API） | ✅ `Products.vue` SunSpec 点位映射弹窗 | ✅ 物模型 SunSpec 映射读写端点 | ✅ `SunSpecCodec` 原生解码 + `SunSpecPointMapService`/Facade | ✅ `V89` + `V90`（按当前版本读写） | ✅ `SunSpecCodecTest`（动态 SF/BAD_SF 拒绝）+`SunSpecSpiIT` | ✅ `simulators/sunspec/modbus_slave.py` | **闭环** |
| ⑤ OCPP 2.0.1（握手/12 入站/9 远程命令/计费桥/前端页/模拟器） | 🟡 `OcppChargers.vue` 已建且 build 通过、静态路由已注册；**但 `sys_menu` 无 `/admin/ocpp` 记录，非超管 admin 在 menuPathsReady 后会被 `canAccess` 拦截；无 OCPP 页面 E2E** | ✅ `OcppAdminController`（11 端点）+ `OcppCommandController`（9 命令），`ModuleAccessRules any("/api/ocpp/**", "evcs", ADMIN)` | ✅ `OcppDispatcher` + 12 个 handler + `OcppBillingBridge`/`OcppSessionRegistry`/`OcppHandshakeInterceptor`/`OcppSchemaValidator`（128 schema） | ✅ `V91__ocpp_csms.sql`（4 表）+ `V92__ocpp_billing_bridge.sql`（幂等列） | ✅ `OcppHandshakeIT`12/`OcppDispatcherIT`18/`OcppBillingBridgeIT`5/`OcppMessageTest`19 = 54 例 | ✅ `simulators/ocpp_charger/charger.py`（含 README/requirements） | **部分闭环**（前端菜单可达性 + E2E 缺口） |

**链路结论**：①②③④ 四条闭环；⑤ OCPP 后端/落库/测试/模拟器全齐，唯独前端"菜单可见性 + E2E"存在一处可核实的缺口（见 P1-1）。历史所述"OCPP 原始模拟器真实联调通过、5 项 Known Issues 全关闭"在这批未跟踪文档/模拟器 README 中未找到独立落盘的关闭证据清单（见 P2-4）。

---

## 三、文档完备性评估

| 文档 | 覆盖情况 | 问题 |
|---|---|---|
| `README.md`（21KB） | 技术栈/架构图/快速起步/API/门禁表/FAQ 齐全 | **已订正（2026-11-26）**：原 `:239-240`「UT 486/86 类、IT 318/80 类」、`:97`「86+ UT/530+、80+ IT」、`:96`「Flyway 至 V89」已订正到 **V93 / 568 UT·92 套件 + 363 IT·88 套件（verify 实跑）**；快照所述「实测 620/363、迁移至 V92」为错误口径（见顶部补记）。 |
| `docs/architecture/ARCHITECTURE-OVERVIEW.md` | 13.8KB，版本 2026-11-26（基线 39864e1），已补 3.6 持久层 / 3.7 设备接入协议链路 | 相对 `PROTOCOL-STANDARDS` 偏概括的细节已由 3.7 四条链路补齐 |
| `docs/protocol/PROTOCOL-STANDARDS.md` | 17KB，协议关键词命中 51 处，含 OCPP 章节与多实例会话亲和限制 | 完整 |
| `docs/protocol/protocol-spi.md` | 8.5KB，命中 20 处 | 完整 |
| `docs/protocol/OCPP-INCREMENTAL-DESIGN.md` | 56KB，含 T01–T05、12 入站 + 9 远程命令诚实清单、§13 待明确 9 项、会话亲和限制 | 完整；但 §13 第 4 项（sys_menu 补录）与实际缺失形成呼应 |
| `QUALITY-GATES.md` / `TECH-DEBT.md` / `TECH-DEBT-ARCHIVE.md` | 五红线不变量、停止条件、债项全量账本 | 完整；`TECH-DEBT.md` 顶部"更新时间 2026-11-03"落后于最近批次内容 |
| 各实现报告 / walkthrough | 覆盖公式引擎/工单/站点业务/启动运行/日志诊断等使用路径 | 齐全 |

**文档结论**：面向用户的使用路径文档总体完备；主要瑕疵是 **README 的测试数量与迁移版本数字过期**（最易被感知），以及 OCPP Known Issues 关闭证据未独立落盘。

---

## 四、遗留与技术债清单（P0 / P1 / P2）

### P0（阻断交付完整性，须立即处理）

- **P0-1　全部新交付代码未纳入版本控制。** `git status --short` 共 104 项变更（53 条 `M` + 51 条 `??`）。最近提交 `e03ea20`（2026-11-22）的 HEAD 树中 **无 `backend/src/main/java/com/energy/ocpp/` 目录**。五条链路的新增源码（`SunSpecCodec`/`HuaweiSun2000Codec`/`PayloadCompressionUtil`/`SunSpecPointMap*`/`ThingPointMapFacade`）、迁移 `V86`–`V92`、`backend/src/main/resources/ocpp/`（128 schema）与 `sunspec/`、`simulators/`、`scripts/`、`frontend/src/views/admin/OcppChargers.vue`、OCPP 测试 4 类、docs 新增报告均为未跟踪（`??`）。**风险：磁盘上的"已完成交付"一旦丢失工作区即不可恢复，CI/他人检出拿不到。** 这是比任何单点 bug 更严重的完整性问题。
- **P0-2　临时/调试残留未清理。** `?? .orca-tmp/`、`?? 13-logdiag-2/`（含 backend 整套源码副本与 target）、`scripts/__pycache__/`、`simulators/sunspec/__pycache__/`。其中 `.orca-tmp/__pycache__/charger_qa.cpython-313.pyc` 显示为 OCPP 充电器 QA 调试产物。若这些属一次性工具副本，应在提交前排除或清理，避免污染仓库与误当交付物。

### P1（影响功能闭环或可信度，近期修复）

- **P1-1　OCPP 前端菜单不可达 + 无 E2E。** 菜单为后端 `sys_menu` 驱动动态路由（`frontend/src/router/index.ts:325-376`、`SysMenuServiceImpl.visibleMenuPaths`）。`frontend/src/router/index.ts:162-166` 已静态注册 `admin/ocpp`，meta 含 `module:'admin'`；守卫 `canAccess`（`:394-418`）在 `menuPathsReady` 且非 bigscreen 时要求路径在 `menuPaths` 内。但迁移中 **只有 `V20__menu_seed.sql:38` 的 `/admin/products`，无任何 `/admin/ocpp` 的 sys_menu 行**（`grep -ri ocpp migrations/*.sql` 仅命中 V91/V92 建表脚本）。非超管 admin 即使被授予 admin 角色，因菜单路径不在下发集合，侧栏不显示且直连被拦。设计文档 §13 第 4 项已预警此项。**修复：补一条 sys_menu C 记录（或 V93 迁移）+ 1 条 OCPP 页面 E2E。**
- **P1-2　README 数字过期（用户可感知）。** `:239-240`、`:97`、`:96` 的 UT/IT/迁移版本与实测不符，建议随 P0-1 提交同步订正。**已于 4 批提交中订正到 V93 / 568 UT·92 套件 + 363 IT·88 套件（verify 实跑）；括号内「620/363、V92」为错误口径，见顶部补记。**

### P2（已知限制/技术债，按账本受控延期）

- **P2-1　OCPP 12 入站中 7 个为 🟡「合法应答+记录待扩展」**：`Authorize`（RFID/IdToken 绑定表待 V93）、`DataTransfer`、`SecurityEventNotification`、`FirmwareStatusNotification`、`LogStatusNotification`、`NotifyReport`、`GetReport` 仅审计摘要+hash，不做深度业务。属设计文档 §5 诚实标注，非缺陷，但需产品确认合规留存/白名单数据源。
- **P2-2　OCPP 多实例会话亲和**：`OcppSessionRegistry` 只管本实例，跨实例命令路由不实现；生产需 nginx `ip_hash` 或外部 broker（设计文档 §12-9、§13-5、`PROTOCOL-STANDARDS.md`）。
- **P2-3　OCPP 出站 schema 校验 + 错误帧回执缓存 + purgeExpired 挂接**均为 P1 扩展（设计文档 §14 表第 5/8 项、§10 缓存段），当前只校验入站 Request、只缓存成功帧。
- **P2-4　OCPP 联调 5 项 Known Issues 关闭证据未落盘**：本次在 docs/simulators/TECH-DEBT 中未找到独立清单；仅有 HORIZONTAL-SCALE-PLAN/platform-ops 的泛化提及。建议补一份"KI-1~5 关闭记录"随交付留存。
- **P2-5　ModuleAccessRules 宽兜底**：`pub("/api/devices/**")` 会让新增设备读端点静默落入公共放行，启动校验只兜"未登记"不兜"登记错"（TECH-DEBT 平台级迁移批次新增表已登记）。新增接口须人工对照前置登记。
- **P2-6　周期性调度单实例假设**：策略评估 `@Scheduled` 无分布式锁、账单任务 >15min 无心跳 stale 双执行窗、月账单失败无自动重跑、mqtt clientId 多实例互踢（TECH-DEBT 延期表）。多实例化前须逐项收口。
- **P2-7　前端物模型编辑器细节**：JSON textarea + 行编辑表格，dirty 标记/错误行号/只读快照切模式等 P2/P3（TECH-DEBT 本期新增表）。
- **P2-8　依赖/安全债**：POI 4.1.2（CVE-2025-31672，加 Excel 导入前必升）、Dependabot alerts 需仓库管理员开启、compose 镜像不在扫描范围（TECH-DEBT）。
- **P2-9　数据级多租户隔离**：无全局租户拦截器，靠逐表手写；开第二租户前须定方案（TECH-DEBT 本期新增表）。

> 说明：P2 项均为账本已登记的有意延期（YAGNI），有明确触发条件，不计入"新问题"。

---

## 五、完整性结论

**SCORE: 7.5 / 10**（仅适用于上述快照时点；当前状态见顶部「历史快照补记（2026-11-26）」）

**一句话判断**：功能与测试层面五条链路实质闭环、门禁全绿、测试较历史基线还有增长，工程完成度高；但"交付物几乎全部未提交版本库 + OCPP 前端菜单不可达 + README 数字过期"三处完整性硬伤，使当前工作区处于"磁盘上完成、仓库/CI 层面未完成"的状态，不能判为完全交付。

**最该补的三件事**：
1. **立即提交五条链路全部新增源码、迁移 V86–V92、模拟器、脚本、文档与测试**（`git add` 后核实 HEAD 含 `backend/src/main/java/com/energy/ocpp/`），并清理 `.orca-tmp/`、`13-logdiag-2/`、`__pycache__` 等调试残留——消除 P0-1/P0-2 的"交付不可恢复"风险。
2. **补 OCPP 页面 `sys_menu` 记录 + 1 条前端 E2E**，闭合 P1-1：让非超管 admin 真正能从侧栏到达「充电桩(OCPP)」页，并纳入 `frontend/e2e/` 回归。
3. **订正 README 过期数字**（已订正到 568 UT / 92 套件 + 363 IT / 88 套件 / Flyway V93；快照原写 620 UT / 363 IT / V92 为错误口径）并补一份 OCPP 5 项 Known Issues 关闭记录——恢复文档与实测的一致性(KI 关闭证据可追溯；**该 KI 关闭记录仍属 P2 未闭环，见顶部补记**)。

---

### 附：审查命令与证据索引

- 测试清单：`find backend/src/test -name "*.java"`（183 文件）；注解统计 `@Test` 899 / `@ParameterizedTest` 6。
- 实测报告（快照口径，已订正）：`backend/target/surefire-reports/TEST-*.xml` 快照记 101 套件/620 例，含 9 个历史残留 `*IT.txt` 重复计入，订正为 **92 套件/568 例**；`backend/target/failsafe-reports/TEST-*.xml`（88 套件/363 例，与实跑一致）。
- 门禁：`python scripts/check-deploy-config.py`(29/29)、`python scripts/check-capacity-config.py`(7/7)、`cd frontend && npm run build`(PASS)。
- 配置：`deploy/emqx/emqx.conf`、`k8s/configmap-emqx.yaml`、`backend/src/main/resources/application.yml:212-216`。
- 覆盖守卫：`backend/src/main/java/com/energy/common/config/ModuleAccessRules.java`、`ModuleCoverageValidator.java`。
- 链路证据路径见第二节矩阵各单元格。
- git：`git status --short`（104 项：53 M + 51 ??）、`git ls-tree HEAD backend/src/main/java/com/energy/`（无 ocpp）。
