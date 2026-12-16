# Release Status

> 更新时间：2026-12-08 · 基线：V100 · 分支：codex/system-closure-20261106

## 结论

**发布候选**。合并前需核对当前提交的 Linux CI、独立复审和目标库迁移历史。正式上线另行审批，结算对账、现场设备和灾备演练见上线边界。

## 当前证据

- 历史 CI `46140500379` 覆盖后端、前端、Chromium、移动端、部署配置和监控检查，后端启用了 EMQX 与 Kafka 集成用例。当前提交的 CI 状态以 PR 检查为准。
- OCPP V94 已补防双计费唯一索引、计费补偿、回执清理、权限收敛和菜单模块登记。
- V95 影子设备映射层已落地（`shadow_device_mapping` + `/api/revenue/shadow-device-mappings`），
  外部计量系统设备编号与平台设备按口径映射，active 唯一性由部分唯一索引兜底，集成回归通过。
- V96 企业能源领域模型基座已落地：九类常规 EMS 模型缺口通过 `domain_object/domain_relation/domain_rule/domain_event`
  统一承载，`/api/enterprise/**` 与 `/admin/enterprise-models` 已接入模块门禁。
  这是**可配置骨架**，现场协议、机构接口和业务参数仍需按项目接入，详见
  [architecture/ENTERPRISE-DOMAIN-MODELS.md](architecture/ENTERPRISE-DOMAIN-MODELS.md)。
- V96 复审补强：前端管理页可达、关键领域属性按类型校验、规则按站点隔离、关系有效期参与查询、
  关系/规则支持更新、对象版本 CAS 原子化、事件对象与站点一致性校验；相关后端集成回归 9/9 通过。
- V97 领域能力引擎：市场清算、总账过账与红字冲销、配置值下发门禁、OTA 下载协议、数据质量检测、
  多能源热力与平衡、AI 特征/训练/分流/漂移、外部系统同步与回调验签八项能力落地为可计算引擎，
  配套 V97 迁移（market_clearing_result / gl_account / gl_accounting_period / gl_entry /
  ota_download_session / data_quality_finding / integration_sync_job）、REST 接口与平台页面
  `/admin/domain-capabilities`；配置值门禁已接入普通设备命令下发链路并有阻断回归。OCPP 远程启停走独立链路。
- 全量走查修复批：领域属性改 Map 直读直写（修复"编辑必失败"）、总账科目存在性校验、
  总账分录唯一键改按行号（允许同科目同方向多行）、数据质量窗口按小时截断去重、
  焓值表外报错、OTA 未校验不可完成、市场清算覆盖前留痕、超管跨租户写入归属站点租户、
  请求体解析根因只进日志；前端补齐红字冲销/OTA 分片校验回滚/质量处置/AI 特征版本/外部系统完成与验签。
- V98–V100 企业领域加固与架构收口批：
  - 新增 `V100__enterprise_concurrency_hardening.sql`（`gl_accounting_period.next_entry_seq` 单调序号 + `uk_gl_entry_reversal_once` 防双冲销部分唯一索引）。迁移创建唯一索引前检查存量重复冲销，命中时报告冲销键并回滚，待财务核对后重试。
  - 加固 `FinanceLedgerService`（账期行锁单调凭证号、红字冲销强制落入 `open` 账期与状态 CAS、超管跨租户科目显式租户过滤）、`MarketClearingService`（覆写前先写旧快照留痕、跨多次覆盖逐次留痕与目标租户归属）、`OtaDownloadService`（完成传输后哈希或签名不符记 `failed` 并返回 409，未完成可继续续传且清除旧失败原因）、`IntegrationSyncService`（非事务建单防 PG `25P02` + 终态不可回写）、`AiPlatformService`（目标租户归属 + 实验分流 `ON CONFLICT DO NOTHING` 幂等 + 状态机一致性）、`DataQualityService`（检测与处置均受行锁保护）、`DomainModelService`（规则/关系/事件超管跨租户隔离 + 规则版本 CAS）。
  - `DashboardQueryService` 拆分为 `DashboardTelemetrySupport`、`OverviewDashboardQueryService`、`EvcsDashboardQueryService` 与薄门面（对外签名零变化）。
  - `ModuleDependencyArchTest` 撤除 `FreezingArchRule` 冻结账本，升级为全仓严格无环断言；`deploy/restore-check.sql` 补 `[7/7]` V95–V100 恢复校验。
  - 本机回归规模及依赖见 [README 的质量基线](../README.md#-质量基线)。前端 65 项 Vitest、类型检查和构建通过；部署及容量配置检查 31/31、7/7。独立 PostgreSQL 验证恢复自检的版本判断，不代替目标环境灾备演练。

## 验收执行包

正式结算影子验收、RTO/RPO 演练与责任矩阵见 [operations/ENTERPRISE-ACCEPTANCE-PLAN.md](operations/ENTERPRISE-ACCEPTANCE-PLAN.md)。

## 上线边界

| 事项 | 状态 | 放行条件 |
|---|---|---|
| 后端发布门禁 | 待核对 | 独立复审两轮：**第二轮为有效的跨家族复审**（请求 `kilo/nvidia/nemotron-3-ultra-550b-a55b:free`，经 magpie 本地用量记录核对**实际服务模型** `nvidia/nemotron-3-ultra-550b-a55b:free`，NVIDIA 家族、与实现方 GLM 系异源；第一轮请求模型被静默替换为 `glm-5.4`，按铁律视为未审）。第二轮 verdict「改完这几处再合」，8 条问题逐条处置（5 项修复 / 1 项部分修复 / 1 项仅记录 / 1 项证伪），复审快照见 [reviews/INDEPENDENT-REVIEW-20261208-billing-v86.md](reviews/INDEPENDENT-REVIEW-20261208-billing-v86.md)。结算引擎午夜守恒修复 + V86 TimescaleDB 兼容修复 + 覆盖判定（并集口径 + 重叠告警）补齐后本机全量回归 **660 UT / 415 IT** 全绿（0 失败 0 错误 0 跳过，05:04，真实 Redis + MQTT + Kafka，`D:/Temp/ems-closure-billing-fix3-verify.log`）；V86 因复审加固**当日第二次内容变更、校验和再变**，已应用过任一版旧 V86 的库须 `flyway repair`（处置见 [operations/platform-ops.md](operations/platform-ops.md)「迁移校验和变更的处置」）。当前 PR 的 Linux CI（run `47985526762`，提交 `bdf89c7`）：`build-test` 的「编译 + 全量测试（含真实 MQTT 和 Kafka）」**BUILD SUCCESS，660 UT / 415 IT、0 失败 0 错误 0 跳过**（与本机一致），`frontend` 的 vitest + 类型检查 + 构建、`mobile`、`deploy-config`、`monitoring-rules` 全过；唯二失败为 GitHub 产物存储配额已满（`frontend` 保存 Web 产物、`build-test` 上传测试报告两个 upload-artifact 步骤，报 `Artifact storage quota has been hit`），依赖 job（`browser-e2e`、`docker-image`）被跳过、配额每 6–12 小时重算——属账号侧基础设施限额，非代码失败。合并后 main CI 通过，镜像使用同一次 CI 产出的已验证 JAR。 |
| 模拟闭环验收（2026-12-08） | 通过（复验，含真 TimescaleDB 2.17.2） | 两个挡上线项均已修复并复验：① V86 唯一索引在 TimescaleDB 路径下不再阻断启动（98 迁移全过），② 结算 30 天日账单 flat 全部 480.00、月账单 28806/13926/2432/16358 与独立预计算完全一致（原先少计 0.30 kWh）。设备指令/断链/ACK 超时/告警/离线/重连六项全过，零 TOU 覆盖缺口 WARN。原样重跑三遍：TimescaleDB 2.32.0（run5）、真 TimescaleDB 2.17.2（run6）与真 TS 2.1.7.2 的加固版 V86（run7，`D:/Temp/ems-sim-run7.out` `ACCEPTANCE_RC=0`，三项检查全 `passed`：设备指令与断链、月结算、离线与重连）均退出码 0；V86 在真 2.17.2 压缩超表上按已发布文件执行成功，恢复压缩后 60/60 块可重新压缩。复验记录见 [验收/2026-12-08-pr1-模拟闭环/验收记录.md](../../验收/2026-12-08-pr1-模拟闭环/验收记录.md)。 |
| 真实 OCPP 桩 | 未验收 | 至少 1 台真实桩完成握手、Boot/Heartbeat/Transaction、远程命令和结算回读。 |
| 正式结算对账 | 未验收 | 真实站点整月影子结算，与关口表/财务台账逐日核对；多表拓扑按批准口径配置。 |
| 灾备演练 | 未验收 | 核对目标库 Flyway 校验和，停旧版总账写入，再演练 V99→V100、备份恢复和回退并记录 RTO/RPO。 |
| 容量/高可用 | 未验收 | 合同峰值压测、节点故障演练、双实例或托管高可用形态确认。 |
| 安全门禁 | 部分 | 补 SAST、SCA/SBOM、secret scanning、覆盖率阈值和告警阻断。 |
| 企业领域模型现场化 | 未验收 | V96 模型基座已回归；真实资产拓扑、市场接口、ERP/总账、SCADA/DCS 与 OTA Agent 需现场接入验收。 |
| 领域能力现场参数 | 未验收 | V97 引擎已回归；市场基线与考核参数、热力焓值口径、OTA 设备侧 Agent、AI 训练平台需按项目接入与标定。 |

## 已知限制

- OCPP `OcppSessionRegistry` 只持有本实例连接；多实例需连接亲和或外部路由。
- Kafka 遥测在入队处理后提交位移，MQTT QoS 1 在报文处理后确认。已确认但尚待落库的帧仍在进程内，异常退出可能丢失。进程内数据库写失败时批次优先重试，连续 `energy.telemetry.retry-attempts`（默认 3）轮仍失败才按丢弃记账并放行后续帧。MQTT 报文缺少有效采样时间时，断线重投可能为已落库的帧赋新时间，无法靠现有唯一键去重；正式计量需固定设备时间戳，并验收断线重放、去重和缺测补偿。
- OTA 平台侧 `sha256:<hex>` 一致性校验不验证固件发布者身份；正式升级需设备侧可信公钥验签与回滚演练。
- OCPP 补偿达到 5 次后退出自动扫描，需要人工核对账期或站点数据。
- V86（遥测摄入幂等唯一索引）在 TimescaleDB 2.17.x 上会走「解压全部压缩块 → 关压缩 → 建索引 → 恢复压缩与策略」路径，解压发生在迁移事务内：新环境无压缩块、代价可忽略；已有 90 天历史数据的库属重量级操作，需维护窗口 + 磁盘余量。TimescaleDB 2.32+ 走直接建索引路径，无此代价。该路径已在**真 TimescaleDB 2.17.2**（原生 PG 16.12 + TS 2.17.2，与 compose 默认镜像同版本对）上执行已发布文件验证通过；compose 镜像封装层因本机无 Docker 未跑。2026-12-08 独立复审后再次加固（普通路径失败的错误上下文可诊断、只在「确实是压缩超表」时才走重量级路径、关压缩窗口前自动暂停后台压缩作业并在结束时还原其调度状态），加固后的文件又在真 2.17.2 上以 60 个全压缩 chunk 的存量库复验通过（唯一索引建成、压缩设置与策略按 V71 口径恢复、作业调度状态还原、重压 60/60 成功）。迁移内容于 2026-12-08 **变更两次**（校验和变化两次），已应用过任一版旧 V86 的分支本地库需 `flyway repair`（处置步骤见 [operations/platform-ops.md](operations/platform-ops.md)「迁移校验和变更的处置」）；生产基线 main 最高 V59，不受影响。
- Modbus/IEC104 命令回执语义仍未建立，只能按既有协议能力如实下发。
- 若干 P2 技术债保留在仓库账本中，不阻塞受控试点，但需按上线范围重估。

## 交接规则

- 当前结论只更新本文；复审快照放在 [reviews/](reviews/)，不回写历史结论。
- 新迁移、协议能力、权限边界或计费口径变化时，同步更新 README、架构总览、协议标准、产品矩阵与桌面走查。
