# energy-ems-v2 四批落地代码 正式复审报告

> 本文保留 2026-11-26 的复审快照。修复后的结果以对应发布提交和 CI 报告为准。

| 项目 | 内容 |
| --- | --- |
| 报告日期 | 2026-11-26 |
| 复审类型 | 正式复审（只读静态审查 + 门禁实跑 + 需求/交付符合性核对 + 负责人交叉复核） |
| 复审基线 | `b5d65a0^..39864e1`，HEAD `39864e1`，分支 `codex/system-closure-20261106` |
| 基线规模 | 325 个文件，+31,447 / -292 行 |
| 工作区状态 | `?? .workbuddy/`、`?? docs/walkthrough/WALKTHROUGH-UPDATE-PLAN.md`；`ahead 4`（**未 push**） |
| 项目外交付物 | 桌面走查文件 `energy-ems-walkthrough.html`（351,655 B / 2,184 行） |
| 复审团队 | 架构 `reviewer-arch`、实现 `reviewer-impl`、测试证据 `reviewer-qa`、需求交付 `reviewer-req`；团队负责人交叉复核 |
| **总体结论** | **不通过**（代码 Blocker 1 项 + 交付阻断 1 项；四路去重合并后 **Major 12 项** + Minor/Nit 若干；另有疑似风险 9 条待验证，其中 R-02 已由实跑日志部分验证） |

> 本报告只做复审与取证，**未修改任何源码、配置或提交**。报告本身为新增文件，是否入库由用户决定。

---

## 一、复审范围与方法

### 1.1 四批提交（复审对象）

| 批次 | Commit | 内容 |
| --- | --- | --- |
| 1 | `b5d65a0` | 历史在途特性落地：物模型 / MQTT 压缩与字段裁剪 / 华为 SUN2000 + SunSpec / OCPP 2.0.1 全链路 / 灾备容量 / AI 策略 |
| 2 | `03fcd09` | Mapper XML 迁移：19 份 XML 外部化、19 个接口 SQL 注解清零 |
| 3 | `abb7d2d` | OCPP 菜单种子 `V93` + 页面健康与 OCPP E2E 用例 |
| 4 | `39864e1` | 架构、迁移设计、项目结构与完整性审计文档补齐 |

### 1.2 四路分工

- **架构**：分层与依赖方向、租户横切、Flyway 迁移幂等、Mapper XML 架构一致性、安全边界、文档与实现一致性。
- **实现**：OCPP 协议正确性、防双计费链路、MQTT 解压边界、物模型版本、XML SQL 逐字等价、通用代码质量（实际打开约 60 个文件）。
- **测试证据**：实跑 `mvn -o verify`、前端类型检查与构建、e2e 评估、测试覆盖缺口、文档数字与实测比对。
- **需求交付**：三项需求兑现度、此前承诺事项、文档数字、桌面走查 HTML、提交与交接完整性。

### 1.3 负责人独立交叉核验（不依赖单一路结论）

| 核验项 | 命令/方法 | 结果 |
| --- | --- | --- |
| Mapper XML 数量与语句数 | `find` + 标签计数 | 19 份 XML、**49 条真实语句**（select 20 / insert 11 / update 17 / delete 1）；按标签裸计会得到 50，多出的 1 条是 `WorkOrderOutboxMapper.xml:18` **注释里**的 `<select …>` 文字，非真实语句 |
| SQL 注解残留 | `grep -rlE '@(Select\|Insert\|Update\|Delete)\(' …*Mapper.java` | **0** |
| XML namespace 一致性 | 逐份提取 namespace → 找同名 `.java` → 读 package → 拼 FQCN 比对 | **OK=19 / MISMATCH=0** |
| Mapper 接口注册 | `EmsApplication.java:14` | 存在全局 `@MapperScan("com.**.mapper")`，接口无需逐个 `@Mapper`；全库 60 个 `*Mapper.java` 中大量接口本就无 `@Mapper`，属既有长期状态 |
| Flyway 最高版本 | `ls db/migration \| sort -V \| tail` | `V93__ocpp_menu_seed.sql`；区间内新增 `V89`~`V93` |
| OCPP 规模 | `find` | 40 个 Java、128 个 `2.0.1/*.json` |
| 走查 HTML | `wc` + `grep` | 351,655 B / 2,184 行 / 29 `<h2>` / 33 SVG；`stop4a`/`stop5a`/`stop8a` 各 1 处；未出现 `486` / `101` 等旧数字 |
| 推送状态 | `git status -sb` | `## …origin/… [ahead 4]` |
| V92 索引类型 | `grep CREATE.*INDEX V92` | `CREATE INDEX`（**普通**索引，非 UNIQUE） |
| V75 唯一索引 | `V75__charge_session_cas.sql:10-13` | `UNIQUE … ON charge_session(device_id) WHERE status='charging'`，**不覆盖** OCPP 结算写入的 `STATUS_FINISHED` |

---

## 二、总体结论

### 2.1 结论：**不通过**

判定依据不是"测试没通过"，而是**存在一条确定的资金正确性 Blocker**：OCPP 事务 Ended 后计费桥接失败会被吞掉并缓存成功回执，交易可永久漏计费且无补偿路径。这条缺陷直接影响收入完整性，属于上线阻断项。

另有**交付阻断 1 项**：4 批提交全部停在本地（`ahead 4`），CI / 协作者 / 部署均无法检出这批代码。该项属用户决策（此前指令只要求"按 4 批执行提交"，未要求 push），复审不擅自推送。

分路结论（各路对各自维度负责，不等于总体结论）：

| 复审路 | 分路结论 | 发现数 |
| --- | --- | --- |
| 实现 | **不通过** | 确认缺陷 12（Blocker 1 / Major 7 / Minor 4）+ 疑似风险 9（Major 3 / Minor 5 / Nit 1） |
| 架构 | **有条件通过**（最终全量清单） | 17（Major 3 / Minor 8 / Nit 6）：2 个 Major 并入 M-11/M-12、1 个（账期 TOCTOU + 无 DB 兜底）与 M-02 合并补强；部分 Minor/Nit 并入 3.3，逐条见该路最终回复 |
| 需求/交付 | **有条件通过** | 21（Blocker 1 / Major 7 / Minor 11 / Nit 2） |
| 测试证据 | **不通过**（补充取证后改判：已确认 Blocker 在该路径零自动化覆盖，全绿门禁无法拦截） | 13（Blocker 1 / Major 4 / Minor 4 / Nit 4），实跑数据见第六章 |

> 架构路先后给出中间摘要与最终全量清单，最终为 **17 条 / 有条件通过**；本报告以最终全量清单为准。3.4 记录的 namespace/注册疑点**并非架构路清单项**，而是复审交叉核验环节提出并被实证否定的假设，保留记录仅为防止后续误修。

### 2.2 需用户决策的事项（复审不代为执行）

1. 是否 `git push` 这 4 批提交（`ahead 4`）。
2. 是否补交 `docs/walkthrough/WALKTHROUGH-UPDATE-PLAN.md`（未入库，走查文档改动缺少可追溯依据）。
3. 是否在 `.gitignore` 增加 `.workbuddy/`（当前 `git check-ignore` 判定**未被忽略**）；本次实跑临时产物 `frontend/dist-review-verify/` 已由复审收尾清理，若后续仍用该 outDir 建议一并忽略。
4. 是否按第七章顺序修复；复审阶段未改动任何源码。

---

## 三、分级发现汇总（四路去重合并）

### 3.1 Blocker / 交付阻断

**B-01 [Blocker · 代码] 计费桥接失败被吞 + 成功回执缓存 → 交易永久漏计费**

- 证据：`com/energy/ocpp/handler/TransactionEventHandler.java:79-86` 把 `billingBridge.settle(...)` 的 `RuntimeException` catch 后仅记日志，仍返回 `{"idTokenInfo":{"status":"Accepted"}}`；`OcppWebSocketEndpoint.java:163-166` 随后 `receiptService.complete(...)` 缓存该成功响应；`OcppWebSocketEndpoint.java:145-150` 对同 messageId 重放直接 `findCached` 命中并 `event=ocpp.call.replayed` 返回，不再执行 dispatcher；`OcppBillingBridge.java:48` 的 `@Transactional` 回滚后 `ocpp_transaction.charge_session_id` 仍为 NULL。
- 影响：DB 抖动、账期临时锁、站点/计费服务异常都会造成"事务已 Ended、无 charge_session、桩端认为成功、重放无副作用"的静默漏计费；代码中 `TransactionEventHandler.java:78` 注释「重放由 receipt/幂等标志兜底」与实际链路相反。
- 建议：计费失败不得回 `Accepted`（或回 CALLERROR 并清占位）；引入独立的补偿 outbox / 定时扫描 `status='Ended' AND charge_session_id IS NULL` 重新桥接；补一条「bridge 抛异常 → 应答为错误 → 重试成功入账」的 IT。

**B-02 [交付阻断] 4 批提交未 push**

- 证据：`git status -sb` → `[ahead 4]`；`git log` 4 个本地提交 `b5d65a0` / `03fcd09` / `abb7d2d` / `39864e1`。
- 影响：CI 门禁、协作者检出、部署拿不到这批代码；桌面走查 HTML 是项目外文件，也不会随提交分发。
- 建议：用户确认后推送；并明确走查 HTML 与备份目录的交付/存放约定。

### 3.2 Major（合并后 12 项）

| 编号 | 标题 | 关键证据 | 影响 / 建议 |
| --- | --- | --- | --- |
| M-01 | 幂等占位在 dispatch 异常 / complete 失败时不清理，同 messageId 重试被卡 | `OcppWebSocketEndpoint.java:152-174`；`OcppMessageReceiptMapper.xml:17-24` `ON CONFLICT DO NOTHING` 占位行 `response_json=NULL`；`OcppProperties.java:32` `receiptRetentionDays=7` | 与 172 行注释「允许桩用同一 messageId 重试真正的成功路径」直接矛盾，重试必走 `waitForCached` 超时→`duplicate in progress`，最长卡到 7 天清理。建议错误帧删除占位或标记 FAILED 并允许重占，补 IT |
| M-02 | 防双计费缺数据库兜底；账期锁与行锁不构成同一互斥域 | `V92__ocpp_billing_bridge.sql:9-13` 只加列 + 普通索引；`V75__charge_session_cas.sql:10-13` 唯一索引仅约束 `status='charging'`；`ChargeSessionService.java:317` 直接 `insert`；`OcppBillingBridge.java:64` `isLocked` 无锁只读、`BillingPeriodService.java:153-160` 仅 exists 查询，与 71 行 `selectForUpdate` 不同锁 | 多实例 / 崩溃恢复 / 账期在检查后落锁的 TOCTOU 窗口下，防重完全依赖应用层事务。建议加 `(tenant_id, charge_point_id, transaction_id)` 唯一约束或 `charge_session` 侧唯一键；账期检查纳入同一行锁事务或改为 DB 约束（**架构路细化**：崩溃恢复与多实例**不构成**双计费——`settle()` 的 `@Transactional` 保证 `insert + markBridged` 原子、`selectForUpdate` 是跨实例 DB 行锁；真实缺口是账期 TOCTOU，以及 DB 无兜底时数据修复/行重建/桩换 `transactionId` 重发会重复插入且拦不住）。**另：走查 HTML 多处把 V92 普通索引写成「唯一索引」，并据此声称跨实例幂等仍依赖唯一索引 + 行锁，属于对不存在兜底的错误陈述（见 M-10）** |
| M-03 | 物模型版本快照 `MAX(version_no)` 并发覆盖 + 事务内缓存失效 | `ThingRegisterMapMapper.xml:9,17`、`SunSpecPointMapMapper.xml:9,17`；`ThingModelService` 发布路径在事务内 evict 短码缓存 | 并发发布可写同版本号导致新旧点位混用；缓存失效早于事务提交会读到旧映射并缓存，最长约 5 分钟不生效。建议版本号用序列/DB 唯一约束、发布提交后再失效缓存 |
| M-04 | Mapper XML 迁移夹带未声明语义变更 | `WorkOrderOutboxMapper.xml:44-49` `renewLease` 租约 30s→60s，并新增 `assertLeaseValid`；迁移设计文档未记录 | 迁移应是"等价搬迁"，夹带行为变更使逐字等价审计失去意义。建议在 `docs/architecture/MAPPER-XML-MIGRATION-DESIGN.md` 显式登记变更、理由与回归用例；另 `StrategyEvaluationMapper` 在 `b5d65a0` 时为空接口，中间提交编译不自洽 |
| M-05 | 两份审计文档停留在提交前结论，与现代码自相矛盾 | `docs/reviews/PROJECT-STRUCTURE-AUDIT.md`、`docs/reviews/PROJECT-COMPLETENESS-AUDIT.md` 中仍写"缺 OCPP 菜单 / 缺 XML / 未提交"等提交前状态 | 交接者按文档会得出错误结论。建议以本次复审基线重写结论段或标注"历史快照 + 后续提交已修复" |
| M-06 | 质量门禁/测试数字口径互相冲突 | `QUALITY-GATES.md`、`README.md`、完整性审计、走查 HTML 中并列出现 430/231、472/257、478/258、568/363、486/318、620/101 等多套数字 | 需按"实跑 UT/IT 实测值 + 历史快照分节"统一，并写明 620/101 系 IT 报告目录重复计入、486/318 系误记 |
| M-07 | 架构与模块文档版本过期、缺本批新增模块 | `docs/architecture/ARCHITECTURE-OVERVIEW.md`、`README.md` 仍为 OCPP/物模型/MQTT 压缩落地前的结构描述 | 补齐 `com.energy.ocpp`、`thingmodel`、压缩编解码、V89~V93 迁移与菜单种子 |
| M-08 | 128 个 Schema 的校验链路缺自动化证据（负责人独立复核 + QA 补证） | `OcppDispatcherIT.java:89` `schemaValidator = mock(...)`；全 `backend/src/test/java` 仅该 IT 引用 `validateRequest`，无 `loadSchemas()` / `validateRequest()` 独立单测；`OcppDispatcherIT:264-277` 唯一负向用例由 `doThrowSchema` mock 触发；`OcppMessageTest:224` 自认不含字段类型 | 实跑日志已证 `128 definitions` ×15（运行时加载成立），但校验正确性与失败路径零自动化。建议补真实资源加载 + 非法字段→CALLERROR 单测 |
| M-09 | 审计文档中部分结论与真实证据不符（**第六章实跑已校准**） | `PROJECT-COMPLETENESS-AUDIT.md:15,20,81,130,137` 620/101 与「净增约 52 例」、仍写 README 486/86 与 V92；`README.md:259-262`、`QUALITY-GATES.md:19-20`「92 UT/88 IT 套件，本轮 9 新」与 Q2 结论互斥 | 实测 568/92 + 363/88、V93；620/101 = 9 个残留 `*IT.txt` 报告重复计入；未实跑项改写"未验证" |
| M-10 | 桌面走查 HTML 把 `V92` 的普通部分索引误写为「唯一索引」，且「口径诚实」段落以此为前提给出防重强度结论 | `energy-ems-walkthrough.html:877,879,1025,1027,1053,1070,1077` 共 7 处；对照 `V92__ocpp_billing_bridge.sql:11` 为 `CREATE INDEX`（非 UNIQUE），`V75` 唯一索引仅约束 `status='charging'` | 属于**误导性陈述**：读者会以为 DB 层有兜底，实际没有。需全部改为"普通部分索引 + 行锁 + CAS 回填"，并同步修正"跨实例幂等仍依赖唯一索引"的前提，或先按 M-02 真正补上唯一约束 |
| M-11 | OCPP 菜单与 API 权限不对称：租户 admin 看不到页面，却能调用全部管理与远程命令 API | `V93__ocpp_menu_seed.sql:13-23` 菜单 path=`/admin/ocpp`、只绑 `role_id=1`；`SysMenuServiceImpl.java:236-238,287` `isPlatformSide()` 对非超管一律剔除 `/admin/` 前缀；但 `ModuleAccessRules.java:80` `any("/api/ocpp/**","evcs",ADMIN)` 与 `OcppAdminController.java:41` / `OcppCommandController.java:32` 的 `@SaCheckRole({"SUPER_ADMIN","admin"}, OR)` 对租户 admin 放行 | 设计文档 §6.2「租户 admin 走分配菜单」因平台面剔除而失效，COMPLETENESS-AUDIT 的 P1-1 未真正闭合。建议菜单路径改为非平台面或按角色下发，并让可见菜单与可调用 API 口径一致 |
| M-12 | Authorize 生产 fail-open：默认接受任意 IdToken，且无环境开关键 | `application.yml:98` 字面量 `authorize-accept-all: true`（无 `${ENV}` 占位），`OcppProperties.java:35` 默认 true，`application-prod.yml` / `application-dev.yml` 均未覆盖；`AuthorizeHandler.java:37-38` 据此回 `Accepted` | 生产环境任意 IdToken 可获授权，属可操作安全缺口。建议在 prod 显式置 false、把默认值改为 false，并配置 `accepted-id-tokens` 白名单 |

### 3.3 Minor / Nit（四路合并摘要，不逐条展开）

- **代码**：`TransactionEventHandler.guardSeqNo`（103-110 行）用 `ConcurrentHashMap.put` 无条件覆盖导致倒退后不再告警，且 Map 无界、重启丢失、多实例不共享（Minor）；`OcppTransactionMapper.xml:15-19` `upsertStarted` 的 `ON CONFLICT DO UPDATE SET status='Started'` 可让乱序 Started 把已 Ended 事务状态倒退（Minor）；`ChargeSessionService.java:317` 附近 `stop_reason` 按 16 字符硬截断（Minor）；`OcppTransactionMapper.xml:35` 注释"计费桥接留 T04"已过时（Nit）；MQTT 短码畸形帧 / 未知 metricCode 的边界处理（Minor）；`updateEnded`/`refreshHeartbeat` 等 UPDATE 依赖行级过滤器追加租户条件，需实跑确认（Minor）。
- **文档/交付**：`docs/walkthrough/WALKTHROUGH-UPDATE-PLAN.md` 未入库（Minor）；`.gitignore` 无 `.workbuddy/` 规则，`git check-ignore` 判定未忽略（Minor）；走查 HTML 第 66 行已声明「凡标注历史口径/历史批次的数字均为当时快照」，但仍有多套历史测试数字并存、部分站点未标注基准（Minor）；`stop8a` 与最新提交号呼应不足（Minor）；V92「唯一索引」误写因影响防重强度判断已升级为 **M-10（Major）**；桌面走查 HTML 与备份文件属项目外资产，缺交付约定（Nit）。
- **架构（最终全量清单，17 条：0 Blocker / 3 Major / 8 Minor / 6 Nit，有条件通过）**：3 个 Major 中 2 个并入 M-11/M-12、1 个与 M-02 合并补强。值得点名的 Minor：① **claimBatch 文档归因错误**——`ARCHITECTURE-OVERVIEW.md:157` 与迁移设计 §2.3 声称「`affectData` 即 dirtySelect，决定认领写入提交」，但 `WorkOrderOutboxRelay.java:62` 用 `TransactionTemplate.execute(...)` 显式事务提交；`<select affectData>` 的真正必要性是承载 `UPDATE … RETURNING` 结果集并保持拦截器分派不变，代码逐字等价无害，需订正文档；② `OcppWebSocketEndpoint.java:74` 用 `payload.length()`（UTF-16 字符数）校验 `max-frame-bytes`，多字节 UTF-8 帧实际可达约 3× 上限；③ `OcppReceiptService.purgeExpired` 有配置/方法/XML 却**无 `@Scheduled` 挂接**，7 天保留未落地、回执表只增不删（与 M-01 的占位卡死直接相关）；④ OCPP 控制器直注 3 个 Mapper、根包 18 类平铺，ArchUnit 未覆盖 controller→mapper 规则；⑤ 两份 PROJECT-*AUDIT.md 为 `e03ea20` 时点快照（与 M-05 重叠）、迁移夹带（M-04）、zlib magic 仅认 4 种 FLG（实现路 F-10）、事务内 evict 缓存窗口（M-03）。6 条 Nit 含文档仍用 `@Select/@Update` 前缀描述 XML 元素、`OcppHandshakeInterceptor:65` 把日志脱敏函数用于业务查询键、`reject()` 真实状态码未起容器验证、`setAllowedOriginPatterns("*")`、无上下文时 `bind()` 跳过跨租户校验（当前不构成实际越权）、`V90` 依赖 `conname LIKE` 删旧唯一约束。`TenantRowFilterInterceptor` 对 `UPDATE…RETURNING` 的 MP 内部行为仍未实跑验证。

### 3.4 已撤销的误报（重要，避免误修）

> **归属更正**：以下疑点由复审交叉核验环节提出，**不属于架构路清单项**（架构路原始结论即为 19/19 namespace 一致、49 条 id 双向对应）。记录于此仅因它曾被当作 Blocker 讨论，需留存反证以防误修。

| 原报 | 复核结论 |
| --- | --- |
| "5 份 Mapper XML 的 namespace 与接口 FQCN 不一致 + 4 个接口无 `@Mapper` 且 `@MapperScan` 未注册 → 启动即报错"（曾定为 Blocker） | **误报，已撤销**。负责人逐份比对 19 个 namespace 与同名 Java 接口的 `package + 类名`，OK=19 / MISMATCH=0；`EmsApplication.java:14` 有全局 `@MapperScan("com.**.mapper")`；全库 60 个 Mapper 接口中大量本就无 `@Mapper`；历史 `mvn -o verify` BUILD SUCCESS 与之吻合。架构路复核后认可撤销，并把结论修正为"通过" |

### 3.5 疑似风险（9 条，需实跑/联网核对后再定级）

1. **R-01（条件性 Blocker）** OCA OCPP 2.0.1 FINAL 的 `TransactionType` 事务标识字段命名：仓库内 `TransactionEventRequest.json:378-409` 的 definitions 用 `transactionId`（且 `additionalProperties:false`、`required:["transactionId"]`），`TransactionEventHandler.java:51` 也读 `transactionInfo.transactionId`。若官方 FINAL 为 `id`，则真实设备报文会被 Schema 拒绝。需对照 OCA 官方发布包核定；当前只能认定"自造桩与自造 Schema 自洽"。
2. **R-02（已部分验证）** `OcppSchemaValidator.java:61-64` 的 networknt `schemaLoaders` URN 映射：startup 日志实证 `OCPP 2.0.1 schemas loaded: 128 definitions` ×15，说明「128 定义运行时加载」成立；但 `$ref` 解析与非法字段拒绝仍无自动化用例（校验器在 IT 中被 mock，唯一负向用例由 mock 抛出）。故「接入」有运行证据、「校验正确性与失败路径」零证据，M-08 维持 Major。
3. **R-03（架构路交叉验证：主链疑虑不成立）** `MybatisPlusConfig.java:22-30` 把 `TenantRowFilterInterceptor` 注册进 MP 拦截器，`TenantRowFilterInterceptor.java:57-72` 的 `beforeQuery/beforePrepare` 对**每个** MappedStatement 触发（不区分注解/XML/BaseMapper），故 OCPP 计费/事务表无跨租户读写。两个**有意例外**：`SHARED_CATALOG`（含 `thing_register_map`/`sunspec_point_map`）虽有 `tenant_id` 列但按「平台共享目录」不追加，登记为架构弱点；`claimBatch` 的 `UPDATE…RETURNING` 以 `<select>` 分派 + Relay 调度线程 `bypass()` 属跨租户统一领取预期。唯一未实跑项：MP `beforeQuery` 对该语句强转 Select 失败的 catch 行为。
4. **R-04** `simulators/ocpp_charger/charger.py` 与 128 Schema 的字段一致性（此前已修 5 个 P0，需回归）。
5. **R-05~R-09** 实现路其余疑似项：MQTT 解压后字段裁剪边界、SunSpec 动态 SF 极端值、物模型批量导入事务、OCPP 远程命令错误路径、压缩炸弹上限在多段帧下的行为。

---

## 四、需求兑现度核对矩阵

| 需求 / 承诺 | 状态 | 主要证据 | 缺口 |
| --- | --- | --- | --- |
| ① OCPP 完整接入 | **部分完成** | `com/energy/ocpp/` 40 类、128 Schema、`V91`~`V93`、前端 `OcppChargers.vue` + `router/index.ts:163` 静态路由、`frontend/src/api/ocpp.ts`、`simulators/ocpp_charger/charger.py`、12 入站 Handler / 9 远程命令、`OcppBillingBridge` | B-01 漏计费、M-01 占位、M-02 无 DB 兜底、M-08 Schema 校验无自动化证据；R-01 字段命名待核定 |
| ② MQTT 设备端压缩上报 + 云端解析 + 字段裁剪 | **完成（边界待补）** | `PayloadCompressionUtil` / `MqttJsonCodec` / `TelemetryInboundHandler`、`simulators/mqtt_compact/device_publisher.py`、`max-packet-bytes=65536` / `max-decompressed-bytes=262144`、短码数组 `[[metricCode,value,ts?],…]` | 畸形帧 / 未知 metricCode 边界为 Minor，上限在多段帧下的行为待实跑 |
| ③ 物模型（一类设备一次配置） | **部分完成** | `V90__thing_model_versioned_points.sql`、`thing_register_map` / `sunspec_point_map`、版本快照 / 模板继承 / 批量导入、`ThingPointMapFacade`、产品级 API | M-03 版本快照并发与缓存窗口；模板继承与批量导入缺回归用例 |
| 华为 SUN2000 点位 / Modbus 真实帧 | 完成 | `simulators/huawei_sun2000/`、`HuaweiSun2000Codec`、`frameStart` 与 topic 第四段 | 真实硬件联调仍未进行（用户此前要求"真实设备等等再说"） |
| SunSpec A（模型链 + 动态 SF）/ B（模型自发现） | 完成 | `SunSpecCodec` / `SunSpecModelCatalog` / `V89` / `simulators/sunspec/` | 极端 SF 值待补测 |
| 国际协议协会 / 标准调研 | 完成 | `docs/protocol/PROTOCOL-STANDARDS.md`、`docs/protocol/protocol-spi.md` | — |
| 灾备 / P95 / 竞态 | 完成（文档口径需统一） | 相关测试与 `QUALITY-GATES.md` | M-06 数字口径冲突 |
| 真实 e2e | **部分完成** | `frontend/e2e/ocpp.spec.ts`、`page-health.spec.ts`、历史真实模拟器联调（Boot→Heartbeat→Status→远程 Start→MeterValues→TransactionEvent Ended）；本次 `playwright test --list` = 48 tests in 7 files | OCPP 用例仅导航/可见性断言；**完整 e2e 本次未实跑**（8081 未启动、真实 PG 污染风险）；见 6.3 |
| 桌面走查 HTML 深度更新 | 完成（3 处表述偏差） | 351,655 B / 2,184 行 / 29 h2 / 33 SVG / 新增 3 站 | 见 3.3 Minor |

---

## 五、已确认正确的关键设计（避免"全盘否定"）

| 设计 | 证据 |
| --- | --- |
| Mapper XML 迁移本体合格 | 19 接口 SQL 注解清零、49 条语句无重复/遗漏 id、19/19 namespace 与接口 FQCN 一致；实现路抽查 7 份关键 XML 与 `b5d65a0` 注解 SQL 逐字等价；`claimBatch` 的 `affectData="true" flushCache="true" useCache="false"` 与 `FOR UPDATE SKIP LOCKED` 保留；**但文档把 `affectData` 归因于"提交认领写入"是错的，实际由 `WorkOrderOutboxRelay.java:62` 的 `TransactionTemplate` 提交（见 3.3）** |
| 防双计费正向链路存在 | `ChargeSessionService.java:71` `AND d.protocol <> 'ocpp'` 排除 OCPP 设备走遥测扫描；`OcppTransactionMapper.xml:62-66` `markBridged` 带 `AND charge_session_id IS NULL` 的 CAS；`OcppBillingBridge.java:71-81` 行锁 + 幂等标志 |
| OCPP 会话与权限 | `ModuleAccessRules` 已登记 `/api/ocpp/**`（避免 `@SpringBootTest` fail-fast）；`OcppHandshakeInterceptor` 的 `ak_` 密钥 / 子协议校验；`OcppLogSanitizer` 统一脱敏 |
| 幂等回执正向路径 | `OcppMessageReceiptMapper.xml:28-35` `complete` 带 `response_json IS NULL` 防覆盖；`OcppWebSocketEndpoint.java:145-150` 重放返回缓存并记录 `event=ocpp.call.replayed` |
| 菜单种子幂等 | `V93__ocpp_menu_seed.sql:13-23` `WHERE NOT EXISTS` + `ON CONFLICT DO NOTHING`，只绑 `role_id=1`；前端 `/admin/ocpp` 为静态路由，故 `component=NULL` 不影响路由注册 |
| OCPP 校验 fail-closed | `OcppSchemaValidator.java:58-60` 未加载到 schema 资源时拒绝启动；`:80-82` 未知 Action 拒绝；`:86-90` 字段不合规抛 400 |
| 事务字段处理 | `TransactionEventHandler.java:113-120` 结束累计读数减起始读数、跨日清零回落；`:122-157` 只取 `Energy.Active.Import.Register` 并做单位/倍率归一化 |
| 基线交付事实 | 4 批提交覆盖 325 文件；残留已移至 `D:\orca-backups\energy-ems-v2\`；工作区复审前仅两个未跟踪项 |
| 防双计费有真实 PG 并发 IT | `OcppBillingBridgeIT` 用 Zonky 真实 PG + `CyclicBarrier` 双线程断言 `sessionCount()==1`，另有重复 Ended / 账期锁 / `scan` 排除 3 例；**局限**：直调 `bridge.settle()`，绕开 B-01 所在的异常被吞 + 回执缓存入口链路 |
| 压缩炸弹防护有 UT | `PayloadCompressionUtilTest:63-70` 用 `maxDecompressedBytes=16` 断言 413，另有限包与损坏载荷 fail-closed 用例 |
| 128 Schema 运行时加载有日志证据 | startup 日志 `OCPP 2.0.1 schemas loaded: 128 definitions` 共 15 次；但校验器在 IT 中被 mock（见 M-08） |
| 多租户主链（架构路复核） | `MybatisPlusConfig:25-29` 租户拦截器注册在分页之前；`SaTokenConfigure:74-76` 的 `/api/**` 上下文恢复覆盖 OCPP；四表唯一键含 `tenant_id`（V91:26/40/62/79）；握手先 setTenantId 再查库，端点每条消息 restoreContext/finally clear |

---

## 六、测试与运行证据（QA 实跑）

### 6.1 后端门禁（真实实跑，非引用历史报告）

- 环境：Maven 3.9.5（`/d/Soft/apache-maven-3.9.5/bin/mvn`）+ Java 21.0.12.1；`backend/pom.xml` 单模块无 `<modules>`，故不用 `-pl/-am`；运行前 `jps` 无 java 应用进程，`energy-admin.jar` 无锁定；PG 5432 / Redis 6379 在监听，后端 8081 未监听。
- 命令：`cd backend && mvn -o verify > backend/target/qa-review-verify.log 2>&1`。
- **首轮弃用**：后台运行 1m54s 后终止事件丢失，日志 3,850 行停在 Spring 启动中途，仅 3/88 个 IT 套件出结果，无 `BUILD` 结尾 → 不作为证据。前台重跑采信：`MVN_EXIT_CODE=0`、`[INFO] BUILD SUCCESS`、`Total time: 05:16 min`、`Finished at: 2026-11-26T09:59:02+08:00`（日志 9,204 行）。
- 全程未改源码、未 `git commit/reset/clean`、未删 `dist`、未启动后端服务、未改配置或测试。

| 指标 | 实测值 | 日志证据 |
| --- | --- | --- |
| 单元测试 | **568 例 / 92 套件**，0 失败、0 错误、跳过 1（`LogDiagServiceTest`） | `Tests run: 568, Failures: 0, Errors: 0, Skipped: 1`（3712 行） |
| 集成测试 | **363 例 / 88 套件**，0 失败、0 错误、跳过 2（`KafkaTelemetryBrokerIT`、`SimulatorCommandBrokerIT`，broker 依赖） | `Tests run: 363, Failures: 0, Errors: 0, Skipped: 2`（9195 行） |
| `OutboxRelayIT` | **9/9 通过** | 与历史一致 |
| Flyway | **V93**（`Successfully applied 91 migrations … now at version v93`；含 V89~V93 明细，多处 `Schema "public" is up to date`） | 启动日志 |
| 启动日志排错 | `Mapped Statements`=0、`Invalid bound statement`=0、`FactoryBean threw exception`=0；日志另有 `BeanCreationException`×1 / `Error creating bean`×2 / `UnsatisfiedDependencyException`×1，逐条定位为**测试内预期负向上下文**：UT 阶段 `OtlpTracingExportTest`（OTel `spanProcessors`，该测试 3/3 通过）与 IT 阶段 Zonky 迁移守卫（故意连不存在的 `it_missing_*` 库，SQLState 3D000），均与 Mapper 无关；其后 9200 行仍 `BUILD SUCCESS` | 多个 `@SpringBootTest` 上下文实测启动成功（`Tomcat started on port …` / `Started XXXIT in N seconds`），3.4 的误报得到实证反驳 |
| 打包 | `repackage` 执行；jar 116,636,451 B，mtime 仍 11-25（可复现构建固定时间戳），非失败 | 3717-3718 行 |
| OCPP Schema 运行时加载 | `OCPP 2.0.1 schemas loaded: 128 definitions` 在 startup 日志出现 **15 次**，唯一值 N=128 | 生产组件在真实 Spring 上下文确实加载 128 定义；但校验正确性见 6.4 |

**数字口径裁决（可复现）**：`surefire-reports` 共 101 个 `.txt`，本次实跑生成 92 个（全 `*Test.txt`），另 9 个 `*IT.txt` 为历史残留——`DemandSaveBaselineIT(4)`、`MqttCompactInboundIT(1)`、`SunSpecSpiIT(2)`、`TelemetryIngestIntegrityIT(2)`、`ThingModelIT(3)`、`ThingModelVersioningIT(5)`、`OcppBillingBridgeIT(5)`、`OcppDispatcherIT(18)`、`OcppHandshakeIT(12)`，合计 52 例。`568+52=620`、`92+9=101` → 精确证明 `docs/reviews/PROJECT-COMPLETENESS-AUDIT.md:15,20,81,130,137` 把 620/101 当 UT 实测并得出「净增约 52 例」是**把 9 个 IT 套件报告重复计入**；`README.md` 的 568/92 + 363/88 与实跑一致。更早的 430/231、472/257、478/258 与本次实跑均不符，不予采信；486/318 无对应来源。

> **一个不能忽略的信号**：本批新增 OCPP 全链路、MQTT 压缩、物模型、19 份 XML 迁移，但 UT/IT 相对历史**零增长 / 零回退**。门禁全绿不等于新增功能被验证，这与 6.4 的覆盖缺口互为印证。

### 6.2 前端门禁

| 命令 | 结果 |
| --- | --- |
| `npx vue-tsc --noEmit` | **EXIT=0**，无诊断 |
| `npx vite build --outDir dist-review-verify` | **EXIT=0**，`✓ 2624 modules transformed`、`✓ built in 27.98s`；`dist-review-verify` 136 文件，`OcppChargers-U76LSsE_.js` 18,437 B / `OcppChargers-Ct_Agae4.css` 878 B；原 `dist/` 136 文件保留 |

非阻断 warning 2 条：`router/index.ts` 混合动/静态导入不换 chunk；3 个 chunk >500 kB（echarts 543.37 kB、element-plus 963.47 kB、vendor 308.27 kB）。用独立 `--outDir` 是为规避 `npm run build` 触发的沙箱 safe-delete 拦截（历史上已确认非代码问题）。

### 6.3 E2E

- `npx playwright test --list` → EXIT=0，**48 tests in 7 files**（`ocpp` 1 / `page-health` 41 / `platform` 2 / `login` 1 / `dashboard` 1 / `alert` 1 / `evcs` 1）。
- **完整 e2e 未实跑**：`playwright.config.ts:13` 明确前置「后端 API 已在 `http://localhost:8081` 运行」，`webServer` 只启动 Vite dev(5173)；实测 8081 未监听。启动 `energy-admin.jar` 会连真实 PG(5432) 跑 `V1~V93` 迁移并写业务数据，存在污染用户库风险，超出「构建与测试」授权，故未擅自启动。此项如实记为**未验证**，不得写成 PASS。
- 用例性质：`ocpp.spec.ts:10-18` 唯一用例 = 登录→菜单可见→点击→`waitForURL`→页眉可见；`page-health.spec.ts:58-97` 对 `/admin/ocpp` 只做白屏守卫 / console 错误 / HTTP≥400 巡检。48 例中**无** WebSocket 握手、`BootNotification`/`Heartbeat`/`TransactionEvent` 报文、启停充电、9 个远程命令、`charge_session`/`ocpp_transaction` 落库或计费结果断言。

### 6.4 测试覆盖盘点与缺口

`backend/src/test` 共 183 个 Java 文件（92 `*Test` + 89 `*IT` + 2 基类），本次运行 92 UT / 88 IT 套件。

| 关键场景 | 覆盖情况 |
| --- | --- |
| 真实 PG 并发防双计费 | **存在且是真并发**：`OcppBillingBridgeIT` 用 Zonky 真实 PG（`@AutoConfigureTestDatabase(replace=NONE)`），`concurrentSettleCreatesExactlyOneSession` 用 `CyclicBarrier` + 2 线程断言 `sessionCount()==1`；另有 `repeatedEndedFrameIsIdempotent`、`lockedPeriodSkipsBillingButKeepsEndedStatus`、`scanSkipsOcppDeviceButStillHandlesMqttDevice`。**局限**：直调 `bridge.settle()`，非 WebSocket 入口链路级 |
| 压缩炸弹防护 | **存在**：`PayloadCompressionUtilTest:63-70` `should_rejectDecompressionBomb`（`maxDecompressedBytes=16` → 413），另有超限包 413、损坏压缩载荷 fail-closed 用例 |
| Schema 校验失败 | **仅 mock**：`OcppDispatcherIT:264-277 schemaViolationProducesFormatError` 用 `doThrowSchema` 触发并断言 CALLERROR(FormatError) + `verify(receiptService, never()).reserve(...)`；全库无 `new OcppSchemaValidator`、无 `loadSchemas()`/`validateRequest()` 独立单测；`OcppMessageTest:224` 自认 fail-closed 边界不含字段类型。**零真实非法字段校验用例** |
| 握手失败 | **仅 Mock 拦截器**：`OcppHandshakeIT` 10 例（401/403/400/跨租户/多 Key/非法 cpId），文件自认「真实 101/401/403 仍以 P1 真机联调为准」 |
| Mapper XML 迁移 | **0 个专门测试**，仅靠 `@SpringBootTest` 启动隐式兜底 |
| B-01 漏计费链路（QA 追加取证） | **568 UT + 363 IT 零覆盖**：无「计费失败/账期锁/站点缺失后回执仍成功」、无「漏计费补偿」用例；`OcppBillingBridgeIT` 的 `repeatedEndedFrameIsIdempotent` / `concurrentSettleCreatesExactlyOneSession` 均正常调用 `bridge.settle()` 且成功返回，无异常注入；`waitForCached`、`OcppMessageReceiptMapper` 在 `backend/src/test` **0 命中**，receipt 测试全在 `OcppDispatcherIT` 且 `receiptService = mock(...)`；`reserveConflictWaitsForCacheAndSkipsHandler` 验证的是「拿得到缓存」，反证「占位未清理→超时」失败路径无真实 DB IT |

新增功能但无自动化覆盖：19 份 XML 回归、128 Schema 真实校验、OCPP 前后端闭环 e2e、出站 schema / 错误帧回执 / `purgeExpired`、真实 WebSocket 101 升级、V93 菜单种子后端断言、`OcppChargers.vue` 组件测试。

> **QA 结论要点**：B-01 之所以能穿过 568+363 全绿门禁，正是因为该路径零自动化覆盖；`QUALITY-GATES.md` 规则 2「撤销修复即失败」在这条路径上不成立。

### 6.5 QA 分路发现（13 条：Blocker 1 / Major 4 / Minor 4 / Nit 4）

| 编号 | 等级 | 发现 | 证据 / 建议 |
| --- | --- | --- | --- |
| Q-1 | Major | OCPP 缺前端↔后端交互闭环 e2e | `ocpp.spec.ts:10-18` / `page-health.spec.ts:58-97`；补远程命令→会话计费→后端状态断言 |
| Q-2 | Major | 128 Schema 真实校验零覆盖 | `OcppDispatcherIT:89` mock；补 `OcppSchemaValidatorTest` 用真实资源加载非法报文 |
| Q-3 | Major | 19 份 Mapper XML 迁移无专门回归 | 测试源码中 `mapper-locations|Mapped Statements|XMLMapper|@MapperScan` 零命中；补 1 个 IT 遍历 19 个 namespace |
| Q-4 | Major | 审计文档数字口径错误且自身过期 | `PROJECT-COMPLETENESS-AUDIT.md` 620/101 与「净增 52」、仍写 README 486/86 与 V92；订正为 568/92 + 363/88、V93 |
| Q-5 | Minor | 完整 e2e 未实跑（前置缺失） | 8081 未启动、真实 PG 污染风险；建议隔离库 + CI 留存报告 |
| Q-6 | Minor | 门禁命令与项目红线不一致 | `QUALITY-GATES.md:26,34` / `README:179` 要求 `mvn clean verify`，本次为 `mvn -o verify` 未 clean；9 个残留 `*IT.txt` 正是污染源 |
| Q-7 | Minor | 3 个跳过用例易被误读为全通过 | `README:241`「363 IT 含 broker 用例」；363 已含跳过条目，需如实标注 |
| Q-8 | Minor | 四类关键场景覆盖层次局限 | 防双计费停留服务层直调、握手 Mock、Schema 失败 mock 抛异常；按质量门禁规则 2 补真链路反证 |
| Q-9~11 | Nit | 前端 2 条非阻断 warning、首轮后台 verify 取证方法说明、jar mtime 固定时间戳 | 均非产品缺陷 |
| Q-12 | **Blocker（覆盖层）** | 已确认的漏计费 Blocker 零自动化覆盖：计费失败/补偿/回执占位超时在 92 UT+88 IT 中无任何用例，全绿门禁是覆盖盲区而非质量证明 | 先修 B-01，再补 3 条反证：(a) settle 抛异常不得 complete 成功回执；(b) 占位残留→同 messageId 重试不超时或可清理；(c) `charge_session_id` 为 NULL 的重试补偿 |
| Q-13 | Nit | 日志 2 处 BeanCreation（OTel / it_missing 库）为测试预期负向 | 勿误判为启动失败 |

Q-1~Q-4 分别与 M-08、M-08、M-04、M-06/M-07 重叠，合并计入第三章；Q-12 与 B-01 合并（覆盖层证据）；Q-5~Q-8、Q-13 为 QA 独立新增。

### 6.6 QA 分路结论（补充取证后由「有条件通过」改判为**不通过**）

**硬门禁事实不变**：后端 `BUILD SUCCESS` 568/92 + 363/88、0 失败 0 错误、V93、多个 `@SpringBootTest` 上下文启动成功、128 个 Schema 运行时加载；前端 `vue-tsc` + `vite build` 均 EXIT=0、OCPP 产物落盘、原 `dist` 未删。

**改判理由**：QA 追加取证证明，`TransactionEventHandler:79-86 → OcppWebSocketEndpoint:145-166` 这条已确认的 Blocker 路径在 92 UT + 88 IT 中**零覆盖**——无异常注入、无「回执仍成功」断言、无补偿用例、无 `waitForCached` 超时断言；`receiptService` 在 IT 中被 mock，`OcppBillingBridgeIT` 的两个并发用例都正常调用 `bridge.settle()` 并成功返回。因此 568+363 全绿是**覆盖盲区**，不是质量证明，`QUALITY-GATES.md` 红线 2（金额守恒守卫 / 撤销修复即失败）在这条路径上不成立。按用户「不要口头 PASS」的要求，不能据全绿门禁放行。

> QA 与实现路、总体结论至此一致：**不通过**。放行条件：先修 B-01 + M-01，并补齐 Q-12 的 3 条反证测试；再补 Q-1~Q-4、隔离环境实跑 e2e、补一次 `mvn clean verify`、订正审计文档数字。

---

## 七、整改建议与优先级

| 顺序 | 内容 | 涉及发现 | 完成标准 |
| --- | --- | --- | --- |
| P0-1 | 修漏计费链路：计费失败不回成功 / 错误帧清占位 / 增加补偿扫描 outbox | B-01 + M-01 + Q-12 | 新增 3 条反证 IT：(a) settle 抛异常不得 complete 成功回执；(b) 占位残留后同 messageId 重试不超时或可清理；(c) `charge_session_id` 为 NULL 的重试补偿；并验证重试成功时仅生成 1 条 `charge_session` |
| P0-2 | 补数据库兜底：唯一约束 + 账期锁纳入同一行锁事务 | M-02 | 真实 PG 并发 IT：重复 Ended / 账期落锁并发下不产生重复计费 |
| P1-0 | 修 OCPP 权限不对称与 Authorize 生产 fail-open：菜单路径改为非平台面或按角色下发；`application-prod.yml` 显式 `authorize-accept-all: false` 并把默认值改为 false、配白名单 | M-11 + M-12 | 租户 admin 的"可见菜单"与"可调用 API"一致；生产任意 IdToken 不再被接受 |
| P0-3 | 决策并执行 push（用户确认后） | B-02 | `git status` 不再 `ahead 4`，CI 触发成功 |
| P1-1 | Schema 校验链路补测 + 核定 `transactionId` vs `id` 官方命名 | M-08 + R-01 + R-02 | 单测覆盖加载数 / `$ref` 解析 / 非法字段拒绝；与 OCA 官方 Schema 对齐 |
| P1-2 | 物模型版本与缓存时序修复 | M-03 | 并发发布不产生同版本混用，发布后立即生效 |
| P1-3 | 统一文档数字口径、重写两份审计的结论段、补架构文档模块清单、订正走查 HTML 7 处 V92「唯一索引」误写与口径诚实前提 | M-05~M-07、M-09、M-10 | 文档数字与本次实跑一致；V92 表述与 `CREATE INDEX` 相符，不再宣称不存在的 DB 兜底 |
| P1-4 | 迁移设计文档补登记夹带变更，补逐字等价回归 | M-04 | 迁移审计可复现 |
| P2 | 走查 HTML 3 处表述偏差、`WALKTHROUGH-UPDATE-PLAN.md` 入库、`.gitignore` 补 `.workbuddy/` 与构建产物、Minor/Nit 清理 | 3.3 | 工作区干净、文档自洽 |
| P3 | e2e 从导航断言升级为完整交互闭环；真实设备联调（用户此前暂缓） | — | 可复现的端到端脚本 |

---

## 八、附录

### 8.1 复审纪律

- 全程只读源码；未执行 `git commit` / `reset` / `clean`，未改配置、未为通过测试而改测试。
- 允许产生构建产物：`backend/target/`、`frontend/dist-review-verify/`（QA 实跑用独立 outDir，规避 `npm run build` 的沙箱 safe-delete 拦截）。**收尾已清理本次临时产物 `frontend/dist-review-verify/`，原 `dist/` 完整保留**；`backend/target/` 为常规构建输出，保留。
- 未触碰桌面走查 HTML 与 `D:\orca-backups\` 备份内容，仅读取核对。

### 8.2 发现编号来源映射（便于追溯各路原始清单）

- `F-01`~`F-12`：实现路确认缺陷；`R-01`~`R-09`：实现路疑似风险。
- 架构路最终清单共 **17 条**（0 Blocker / 3 Major / 8 Minor / 6 Nit），编号 `A-01`~`A-17`；3 个 Major 中 2 个并入 M-11/M-12、1 个与 M-02 合并补强。namespace/注册疑点不是该路清单项。
- `D-01`~`D-21`：需求/交付路。
- `M-xx` / `B-xx`：本报告去重合并后的编号。

### 8.3 交付状态明细

- 4 批本地提交：`b5d65a0`(281 文件) / `03fcd09`(35) / `abb7d2d`(3) / `39864e1`(6)，合计 325 文件；`git status -sb` 显示 `ahead 4`，**均未 push**。
- 残留已移至 `D:\orca-backups\energy-ems-v2\`：`13-logdiag-2/`(130M)、`.orca-tmp/`、`pycache-scripts/`、`pycache-sunspec/`。
- 项目外交付物为桌面走查文件 `energy-ems-walkthrough.html`，原始备份文件为 `energy-ems-walkthrough.original-20261125.html`。
- 工作区未跟踪：`.workbuddy/`、`docs/walkthrough/WALKTHROUGH-UPDATE-PLAN.md`，以及本复审报告 `docs/reviews/FORMAL-CODE-REVIEW-2026-11-26.md`（**本次新增，未提交**）。

### 8.4 关键命令

```bash
git -C /d/orcaworkspaces/energy-ems-v2 log --oneline -8
git -C /d/orcaworkspaces/energy-ems-v2 diff --stat b5d65a0^..39864e1 | tail -3
git -C /d/orcaworkspaces/energy-ems-v2 status -sb
cd /d/orcaworkspaces/energy-ems-v2/backend && /d/Soft/apache-maven-3.9.5/bin/mvn -o verify
cd /d/orcaworkspaces/energy-ems-v2/frontend && npx vue-tsc --noEmit && npx vite build --outDir dist-review-verify
```
