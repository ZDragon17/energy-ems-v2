# Release Status

> 更新时间：2026-12-02 · 基线：V100（待提交）· 分支：codex/system-closure-20261106 · 上一次 Linux CI：46140500379

## 结论

**Release Candidate**。发布门禁已全绿，可进入受控试点和预发验收；尚不建议无附加验收直接承担正式财务结算与真实充电桩接入。

## 当前证据

- Linux CI 全绿：backend build/test、frontend、browser-e2e、mobile、deploy-config、monitoring-rules。
- 后端全量回归包含真实 EMQX/Kafka 用例；CI 校验 broker 用例已执行且零跳过。
- 前端 Vitest 与 Chromium 回归通过；移动端类型检查、H5 和微信小程序构建通过。
- 部署配置、容量配置、备份复制自检、监控规则检查通过。
- OCPP V94 已补防双计费唯一索引、计费补偿、回执清理、权限收敛和菜单模块登记。
- V95 影子设备映射层已落地（`shadow_device_mapping` + `/api/revenue/shadow-device-mappings`），
  外部计量系统设备编号与平台设备按口径映射，active 唯一性由部分唯一索引兜底，集成回归通过。
- V96 企业能源领域模型基座已落地：九类常规 EMS 模型缺口通过 `domain_object/domain_relation/domain_rule/domain_event`
  统一承载，`/api/enterprise/**` 与 `/admin/enterprise-models` 已接入模块门禁。
  这是**可配置骨架**，现场协议、机构接口和业务参数仍需按项目接入，详见
  [architecture/ENTERPRISE-DOMAIN-MODELS.md](architecture/ENTERPRISE-DOMAIN-MODELS.md)。
- V96 复审补强：前端管理页可达、关键领域属性按类型校验、规则按站点隔离、关系有效期参与查询、
  关系/规则支持更新、对象版本 CAS 原子化、事件对象与站点一致性校验；相关后端集成回归 9/9 通过。
- V97 领域能力引擎：市场清算、总账过账与红字冲销、控制联锁、OTA 下载协议、数据质量检测、
  多能源热力与平衡、AI 特征/训练/分流/漂移、外部系统同步与回调验签八项能力落地为可计算引擎，
  配套 V97 迁移（market_clearing_result / gl_account / gl_accounting_period / gl_entry /
  ota_download_session / data_quality_finding / integration_sync_job）、REST 接口与平台页面
  `/admin/domain-capabilities`；安全联锁已接入命令下发链路并有阻断回归。
- 全量走查修复批：领域属性改 Map 直读直写（修复"编辑必失败"）、总账科目存在性校验、
  总账分录唯一键改按行号（允许同科目同方向多行）、数据质量窗口按小时截断去重、
  焓值表外报错、OTA 未校验不可完成、市场清算覆盖前留痕、超管跨租户写入归属站点租户、
  请求体解析根因只进日志；前端补齐红字冲销/OTA 分片校验回滚/质量处置/AI 特征版本/外部系统完成与验签。
- V98–V100 企业领域加固与架构收口批：
  - 新增 `V100__enterprise_concurrency_hardening.sql`（`gl_accounting_period.next_entry_seq` 单调序号 + `uk_gl_entry_reversal_once` 防双冲销部分唯一索引）。
  - 加固 `FinanceLedgerService`（账期行锁单调凭证号、红字冲销强制落入 `open` 账期与状态 CAS、超管跨租户科目显式租户过滤）、`MarketClearingService`（覆写前先写旧快照留痕、跨多次覆盖逐次留痕与目标租户归属）、`OtaDownloadService`（`verify` 失败保留 `failed` 终态再抛 409 + 会话行锁）、`IntegrationSyncService`（非事务建单防 PG `25P02` + 终态不可回写）、`AiPlatformService`（目标租户归属 + 实验分流 `ON CONFLICT DO NOTHING` 幂等 + 状态机一致性）、`DataQualityService`（窗口行锁）、`DomainModelService`（规则/关系/事件超管跨租户隔离 + 规则版本 CAS）。
  - `DashboardQueryService` 拆分为 `DashboardTelemetrySupport`、`OverviewDashboardQueryService`、`EvcsDashboardQueryService` 与薄门面（对外签名零变化）。
  - `ModuleDependencyArchTest` 撤除 `FreezingArchRule` 冻结账本，升级为全仓严格无环断言；`deploy/restore-check.sql` 补 `[7/7]` V95–V100 恢复校验。
  - 本机实跑验证：`mvn -B clean verify` UT 629/629、IT 404（0 失败 0 错误；未启外部 broker 时 2 条 broker 用例跳过）、前端 Vitest + build 通过、部署/容量/验收脚本 31/31 与 7/7 与 self-test 通过。

## 验收执行包

正式结算影子验收、RTO/RPO 演练与责任矩阵见 [operations/ENTERPRISE-ACCEPTANCE-PLAN.md](operations/ENTERPRISE-ACCEPTANCE-PLAN.md)。

## 上线边界

| 事项 | 状态 | 放行条件 |
|---|---|---|
| 后端发布门禁 | 通过 | 合并后 main CI 通过；镜像使用同一次已验证 JAR。 |
| 真实 OCPP 桩 | 未验收 | 至少 1 台真实桩完成握手、Boot/Heartbeat/Transaction、远程命令和结算回读。 |
| 正式结算对账 | 未验收 | 真实站点整月影子结算，与关口表/财务台账逐日核对；多表拓扑按批准口径配置。 |
| 灾备演练 | 未验收 | 目标环境完成 V94 升级、恢复演练、回退演练，并记录 RTO/RPO。 |
| 容量/高可用 | 未验收 | 合同峰值压测、节点故障演练、双实例或托管高可用形态确认。 |
| 安全门禁 | 部分 | 补 SAST、SCA/SBOM、secret scanning、覆盖率阈值和告警阻断。 |
| 企业领域模型现场化 | 未验收 | V96 模型基座已回归；真实资产拓扑、市场接口、ERP/总账、SCADA/DCS 与 OTA Agent 需现场接入验收。 |
| 领域能力现场参数 | 未验收 | V97 引擎已回归；市场基线与考核参数、热力焓值口径、OTA 设备侧 Agent、AI 训练平台需按项目接入与标定。 |

## 已知限制

- OCPP `OcppSessionRegistry` 只持有本实例连接；多实例需连接亲和或外部路由。
- Kafka 遥测消费当前为 at-most-once 语义，崩溃窗口可能丢帧；需要严格计量时先补齐事件身份与重放策略。
- OCPP 补偿达到 5 次后退出自动扫描，需要人工核对账期或站点数据。
- Modbus/IEC104 命令回执语义仍未建立，只能按既有协议能力如实下发。
- 若干 P2 技术债保留在仓库账本中，不阻塞受控试点，但需按上线范围重估。

## 交接规则

- 当前结论只更新本文；复审快照放在 [reviews/](reviews/)，不回写历史结论。
- 新迁移、协议能力、权限边界或计费口径变化时，同步更新 README、架构总览、协议标准、产品矩阵与桌面走查。
