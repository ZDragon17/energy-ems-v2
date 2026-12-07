# 技术债账本

> PLAN 纪律：每期结束更新本文件，标注已还 / 新增 / 延期项。
> 更新时间：2026-11-03（平台级未完成迁移批次：可观测 / 多租户收口 / 时序实证 / AI 闭环）
> **导航**：当前有效债在下方「本期新增」「延期」两节；已偿还的历史债与还法见 [TECH-DEBT-ARCHIVE.md](TECH-DEBT-ARCHIVE.md)。十维度走查 Phase 3 拆分，目的仅是降低认知成本，未删除任何原始记录。


## 本期已还

| 债 | 来源 | 还法 |
|---|---|---|
| **V96–V100 企业领域模型并发/跨租户加固 + DashboardQueryService 拆分 + ArchUnit 严格无环收口（2026-12-02，V100）**：①`FinanceLedgerService.reverse()` 无账期状态门禁且先查后插易并发双冲销、`nextEntrySequence()` 按行 `COUNT(*)+1` 并发撞号、超管跨租户操作同代码科目 `TooManyResultsException`；②`MarketClearingService.clear()` 先覆写再 `recordSuperseded` 导致历史快照记录新值、`tenantId` 错取操作者租户且多次覆盖复用同一 `eventKey` 静默丢记录；③`OtaDownloadService.verify()` 在 `@Transactional` 内抛 `BusinessException` 导致 `failed` 状态被回滚；④`IntegrationSyncService.createJob()` 在 `@Transactional` 内捕获 `DuplicateKeyException` 再查库触发 PG `25P02`、缺少终态守卫；⑤`AiPlatformService` / `DomainModelService` / `DataQualityService` 在超管跨租户下存在租户错归属/跨租户全局规则误命中/实验分流非幂等；⑥`DashboardQueryService` 膨胀至 1255 行且 `ModuleDependencyArchTest` 冻结账本已清零但仍停留在 `FreezingArchRule` | 代码深度评审与架构收口批（2026-12-02） | ①**V100 迁移 + 7 个企业服务加固**：新增 `V100__enterprise_concurrency_hardening.sql`（`gl_accounting_period.next_entry_seq` + `uk_gl_entry_reversal_once`）；`FinanceLedgerService` 锁账期生成单调凭证号、红字冲销强制落入 `open` 账期（A1 口径）+ 原分录 `status='posted'` CAS、科目显式按 `tenantId` 过滤；`MarketClearingService` 覆写前先行锁并留痕旧快照；`OtaDownloadService.verify()` 加 `noRollbackFor = BusinessException.class` + 会话行锁；`IntegrationSyncService.createJob()` 脱离大事务防 PG `25P02` + 终态不可回写；`AiPlatformService` / `DomainModelService` / `DataQualityService` 显式目标租户过滤、`DomainEventMapper.insertIgnore` 幂等与规则版本 CAS；新增 `EnterpriseHardeningIT` 多线程并发与双租户反证测试。②**看板服务拆分**：`DashboardQueryService` 拆为 `DashboardTelemetrySupport`、`OverviewDashboardQueryService`、`EvcsDashboardQueryService` 与薄门面，对外签名不变。③**ArchUnit 升格**：`mvn clean test` 验证 0 违例后撤除 `FreezingArchRule` 与 `archunit-store`，升级为全仓严格 `beFreeOfCycles()`。④`deploy/restore-check.sql` 补 `[7/7]` V95–V100 校验，同步 README 与 RELEASE-STATUS。验证：本机 `mvn -B clean verify` UT 629/629、IT 404（0 失败 0 错误；无外部 broker 时 2 条 broker 用例跳过）、前端 Vitest + build、部署/容量/验收脚本（31/31、7/7、self-test）全过 |
| **企业领域模型从「可登记」升级为「可计算」（2026-11-30，V96→V97 两批）**：①上一轮把九类领域缺口（资产拓扑/电力市场/财务总账/控制联锁/OTA/数据质量/多能源/AI/外部系统）以对象/关系/规则/事件四张通用表承载，只解决「概念有地方存」，未解决「能力会算」；②复审发现 P0：前端菜单无路由（点击即死链）、领域属性无类型校验（任意 JSON 可写）、规则评估不按站点隔离（A 站规则命中 B 站对象）、关系有效期不参与查询、对象版本非原子 CAS；③P1：事件强制要求 objectId 且不校验与站点一致、关系/规则无生命周期、规则表达式注释与实现不符、跨站点分页不可用、`GlobalExceptionHandler` 吞掉请求体解析根因导致生产无法定位 | 上一轮 V96 领域模型基座 + 本轮 V96 复审补强与 V97 能力引擎 | **V96 复审补强**：`DomainSchemaValidator` 按类型校验必填与值域；`RuleExpressionEvaluator.validate` 定义期结构校验（未知条件直接拒绝）；规则评估按 `siteId IS NULL OR siteId = 对象站点` 过滤；关系查询纳入 `valid_from/valid_to`；`DomainObjectMapper.updateWithVersion` 数据库条件更新实现原子 CAS；关系/规则新增 PUT 更新端点；事件对象与站点一致性校验；前端补 `/admin/enterprise-models` 路由+页面+API。**V97 能力引擎**：新增八个纯计算内核（`MarketClearingEngine`/`GeneralLedgerEngine`/`InterlockEngine`/`OtaDownloadEngine`/`DataQualityEngine`/`EnergyBalanceEngine`/`AiPlatformEngine`/`IntegrationSyncEngine`）、V97 迁移六张业务表（清算结果/总账科目/会计账期/总账分录/OTA 下载会话/数据质量发现项/外部同步作业）、八个落库服务与 `/api/enterprise/**` 能力接口、`/admin/domain-capabilities` 平台页。**关键落地**：基于配置值的下发门禁通过 device 域 `CommandGuard` SPI 接入普通设备命令链路，条件不满足时拒绝下发且不写命令日志。**许可证归因**：当时只处理了 `LicenseServiceTest` 可能未实际篡改输入的问题，未修生产验签。2026-12-08 上线收口才改 `LicenseService` 拒绝非规范 Base64Url 签名；测试固定序列化顺序与到期日，分别覆盖签名字节变化和非规范编码。`GlobalExceptionHandler` 请求体解析失败时保留根因日志，不将根因返回客户端。验证：UT 627 全绿、IT 395 全绿（含新增 `DomainCapabilityEngineIT` 7 例与 `ControlInterlockCommandIT` 1 例）、引擎单测 47 例、前端 Vitest 7 文件通过与构建通过、部署/容量门禁 31/31 与 7/7 通过。**仍需现场**：市场基线与考核参数、热力焓值口径、OTA 设备侧 Agent、AI 训练平台、ERP/SCADA 接口 |
| **十维度走查实施批（2026-11-22，Phase 0–4 全量落地）**：①部署假能力三处——k8s ConfigMap TZ 错放 metadata（envFrom 读不到）、备份文件名 `$PGDATABASE_` 变量解析错、energy-web hostPath 写死 `/D/...`；②系统声称"金额可溯源到原始遥测"但摄入层静默丢帧（QoS0）且无条件 return true；③13 轮走查每轮仍有 P0、停止条件缺失；④走查高频根因（8+ check-then-act）未固化成机制 | 十维度深度走查报告 + 改善执行计划（本轮） | **Phase 0 止血**：TZ 移入 data、备份改 `${PGDATABASE}_`、前端镜像化（frontend/Dockerfile + CI 构建推送 + k8s energy-web 去 hostPath）、ADR-003 标注 RLS 退役、README 数字订正（486 UT/318 IT、V85）；新增 `scripts/check-deploy-config.py` 部署门禁（纯标准库，10 项断言，反证测试可证伪——曾抓出门禁自身 `split('data:')` 切错 metadata 的 bug 并修复）。**Phase 1 本质修复**：`TelemetryBuffer.offerWithStatus()` 三态返回（DROPPED→HTTP 507 触发重发、模拟器吞掉）、V86 唯一索引 `uk_telemetry_frame(device_sn,metric,time,value)` + ON CONFLICT DO NOTHING、V87 `telemetry_drop_log` 按站点计日持久化丢弃、封账 `lockMonth` 查丢弃 >0 拒 409。**关键教训**：初版唯一键用 (sn,metric,time) 被全量 IT 打回——RevenueReconciliationIT 在 10:00 既有 chargeKwh=0 上追加 100、SiteCommissioningIT 同刻插 124/125 两条——证明"同刻同指标多条不同读数"是合法语义，唯一键必须含 value。**Phase 2/4**：`MeteringInvariantGuardTest` 源码级不变量守卫、`ems-concurrency-guard` Skill、`requireSiteVisible` 严格守卫（不改 assertSiteVisible 的 null/0 放行——那是全局配置的刻意语义，112 处调用零影响）、`QUALITY-GATES.md` 五红线与停止条件。**Phase 3**：TECH-DEBT 拆 ACTIVE/ARCHIVE（保全文）、金额口径表单源。验证：`mvn verify` UT 524/524 + IT 15/15 BUILD SUCCESS（含 RevenueReconciliationIT 8/8、SiteCommissioningIT 5/5、新增 TelemetryIngestIntegrityIT 2/2） |
| 第六批 P2 销账批（2026-11-22，收敛后按账本逐批销账）：①死代码清理——AlertEvaluator 弃用类删除、DeviceProtocolCache.protocolOf 删除、frontend resetDedupState/BRAND_DEEP 删除、mobile getDailyRevenue/MODULE_GROUP_FALLBACK 转私有；②SEC-03 批量端点长度上限（batch-recover/reorder ≤1000 + UserSiteBindReq @Size）；③SEC-04 GEH 对 code≥500 显式业务异常固定文案不回透；④SEC-07 DailyBillRequest @Valid+@NotNull；⑤SEC-05 VPP 签约单价 @DecimalMin/@DecimalMax 上界（capacityPricePerKw 保留可选语义——初版误加 @NotNull 被 VppSettlementVersionApiIT 打回）；⑥CC-04/05 并发 500→409 四处（revenue 重算/字典×2/物模型版本/设备改 SN）；⑦CC-02 V85 告警规则查重部分唯一索引（函数索引 COALESCE NULL 归一）+ create catch 409；⑧CC-06 租户名查重 409；⑨W4-09 月账 Excel 补「结算电表」列；⑩W4-05 server.shutdown graceful；⑪W4-07 mqtt.topic.command-prefix 死键删除 + SaTokenConfigure springfox 死白名单移除 + platform-ops Knife4j→Swagger UI 文案；⑫前端/移动端小修 11 项（CT-02 封账/收益锁 409 本地兜底、CT-03 封账按钮月结预判、CT-04 closeMonthly javadoc、M2-04 触底失败 toast、M2-05 StrategySwitch 竞态守卫、M2-06 列表加载态、M2-07 设备页下拉刷新、M2-10 typeOf 死函数删除、M2-16 fmt 缺省 '--' 口径、F-04 expireSession 清理对齐 logout、F-10 站点表单 rules、F-11 碳排导出 off-by-one、F-13 已登录访问 /login 回跳、R5-P2g BigScreen 防重入） | 第六轮账本批（收敛后按域销账） | 逐项实施；教训两条如实登记：①ChargeSessionMapper @Update 是 **text block 不能做表达式拼接**，STATUS_FINISHED 常量接线以失败告终（回退为字面量，双写风险保留账本）；②第三轮死代码代理「evaluate 6 参重载零引用」判定错误——StrategyServiceIT:102 在用，已恢复（死代码删除必须先自查测试引用，不能只信代理结论）。验证：mvn verify 312 全绿、frontend build/mobile type-check 过 |
| 第四轮走查修复批（2026-11-21，并行工作流回归/性能/四账勾稽 3 方向）：①W4-01 CI 镜像发布链首推必挂——GHCR tag 引用含大写仓库名（github.repository 原样 ZDragon17/energy-ems，OCI 要求全小写，buildx 直接 invalid reference format）；②PF-01 遥测入库应用层吞吐天花板 1000 帧/s（flush 500ms×单批 500），约 5000 设备触顶后队列 20s 缓冲即静默丢计费原始数据——与已测 DB 层 32 万行/s 基准口径错位，应用入口先于 DB 卡死；③X-01/W4-03 封账月收益可重写（两代理独立发现）——封账三道闸只锁电费链，revenue_daily 手工重算无账期锁且无版本留痕，封账月收益构成卡片事后漂移；④X-02 需量节省 SQL 把多表同桶读数混池平均，与月需量计费逐表求和口径矛盾（双表站点需量差 N 倍）；⑤PF-02 月需量价逐日 31×3 次查询；⑥PF-03 chargerList DISTINCT ON 无时间下界随历史线性劣化×桩监控页 1Hz tick 放大；⑦PF-04/07 BigScreen/一次图每 tick（≥1s）全量重拉（5 接口~15 SQL / (N+1) 请求风暴）；⑧PF-05 investment/monthRevenueSummary 全量拉行内存求和（千站=3.1 万行/请求）；⑨X-04 VPP 补偿×套利×需量节省对同一物理放电三账各记一次，无边界声明 | 第四轮走查报告（并行工作流回归/性能/四账勾稽 3 子审计；X-01 与 W4-03 双代理独立撞同一 P0） | ①CI 加 GITHUB_ENV 小写化步骤（IMAGE_REPO=ghcr.io/${GITHUB_REPOSITORY,,}）；②flush 单轮抽干至多 flush-max-batches=8 批（4000 帧/500ms=8000 帧/s，队列清空即止，可配）+ dev 连接串与 .env.example 补 reWriteBatchedInserts=true（批量 INSERT 多行重写）；③RevenueService.calculateDaily 加 periodLocked 409 闸（按表直查 billing_period，revenue→billing 反向依赖会成模块环）+ BillingJobService.runDailyRevenue 同口径闸，RevenueReconciliationIT 补封账 409 用例；④W4-02 处置：先放宽 legacyUnambiguous 后经 BillingWalkthroughIT 打回——并行作者为刻意语义（换表站 NULL-scope 歧义有意 422，逃生通道=恢复歧义表→日单重算 v2→出月单），回退放宽仅保留错误指引改进，残余（pre-V83 已有月单的换表站）登记遗留批；⑤demandWindow 改逐表求和（与月需量同口径）+ 多表未配置进线表时基线=实际（节省 0，宁少计）；⑥resolveMonthPrice 按取价源 memo 化（31×3→常数级）；⑦chargerList 加 2 天时间下界；⑧BigScreen/RuntimeView tick 节流 ≥5s；⑨两处聚合改 SQL SUM（QueryWrapper selectMaps，租户过滤语义不变）；⑩VppSettlementService 类头补三账双计口径声明。验证：mvn verify 312 全绿（含 RevenueReconciliationIT 4 例新增）、frontend build 过。X-02 的多表站点行为变化：DemandSaveBaselineIT 单表用例不受影响 |
| 第三轮走查修复批（2026-11-21，安全/生命周期/移动端/降级/并发/手册 6 方向）：①LC-01 部署链全 UTC——compose/k8s/Dockerfile 无 TZ，容器内日/月账单窗口、15 分钟需量窗口、聚合桶整体平移 8 小时（VM 部署与容器部署对同一批遥测产出两套账单）；②DOC-03 k8s 备份 CronJob 挂 emptyDir 输出随 Pod 丢弃——「有备份动作零留存」数据安全错觉且 k8s/README 未列文件；③SEC-01 compose 把无认证 Kafka（PLAINTEXT）与 PG/Redis/EMQX 端口全部发布 0.0.0.0（同网段匿名直写遥测即毒化账单/收益，资损方向）；④LC-02 收益重算无日期下限 + raw 遥测 90 天保留 + 缺失回退 0——超期重算用全 0 行静默覆盖正确历史收益（日账单/月需量同场景有 422 守卫，收益链独缺）；⑤DG-01 k8s liveness/readiness 同打聚合健康端点——Redis/DB 故障 45s 后 kubelet 反复杀 Pod，把依赖故障放大成遥测缓冲/SSE 全丢；⑥CC-01 站点名查重无 DB 兜底（账本自述实际发生过双建）；⑦移动端 M2-01/02/03：401 并发 reLaunch 风暴、收益页下拉刷新 pages.json 未开（onPullDownRefresh 死代码）、站点切换失败旧站资金数据残留渲染 | 第三轮全链路走查报告（安全/生命周期/移动端/降级/并发/手册 6 子审计） | ①compose postgres TZ+PGTZ、energy-admin TZ、Dockerfile ENV TZ、k8s postgres TZ/PGTZ + configmap TZ，统一 ${APP_TIMEZONE:-Asia/Shanghai}，HORIZONTAL-SCALE 专段说明自建部署口径；②db-backup-cronjob 改挂 db-backup-pvc（新建 5Gi RWO manifest，无默认 StorageClass 时补 storageClassName）+ k8s/README 文件表补两行；③7 个宿主端口（5432/6379/1883/8083/18083/9092/8082）全部改绑 127.0.0.1（本机调试不受影响，服务间走 compose 网络；Kafka SASL 深度加固登记遗留批）；④RevenueService.calculateDaily 加保留期守卫（energy.telemetry.raw-retention-days=90 与 V71 对齐，超期 422 拒绝），RevenueReconciliationIT 补用例；⑤k8s 探针拆分（liveness→health/liveness 仅进程自持、readiness→health/readiness 含依赖）+ application.yml 显式 probes.enabled=true；⑥V84 部分唯一索引 uk_site_tenant_name(tenant_id,name WHERE deleted=0)（软删行可复用名字）+ saveSite catch DuplicateKeyException 转 409，SiteNameUniqueIT 2 例；⑦mobile request.ts 401 单飞守卫（redirecting 标志 + complete 复位）、pages.json 收益页开 enablePullDownRefresh、report.vue 失败分支清空跨站点资金数据。文档：README 两处路由 404 订正（/asset/tariff、/revenue/report 账单 tab）、API 文档地址语境订正（compose=prod 无 springdoc）、HORIZONTAL-SCALE 补 KAFKA_GROUP compose 不可达说明 + 时区段、.env.example 登记 APP_TIMEZONE。验证：mvn verify 309 通过（0 失败，含新增 3 IT）、mobile type-check 过、YAML 15 文件全过 |
| 第二轮走查修复批（2026-11-21，6 方向换角度深挖 + 修复回归审计）：①R-01 设备 /api/device-auth/verify 入参 API-Key 明文落 sys_operation_log.params（审计切面默认捕获 + 脱敏集合缺 key）；②T-01 V35 生产演示种子占用 V4 测试独占 9xxx id 段，RevenueReconciliationIT 每次运行 DELETE 掉 V35 设备；③P1-1 回归：站点删除守卫 COUNT 未过滤软删/历史行（tariff_scheme/one_line_diagram/report_template/computed_point 有 @TableLogic，pricing 改价历史行/strategy retired/signing terminated 全计入）→ 站点软删过一次配置即永久 409；④P1-2 回归：metricSourced 列表标注按租户聚合，设备级规则被同租户其他设备遥测误标 true；⑤P1-4 资金链跨租户断链：手工生成账单盖操作者租户章 + confirm/pay 硬判会话租户无超管豁免（第二租户开通后超管确认/收款必 404）；⑥P1-5 电价方案 effective_date 留空：前端「长期有效」后端 NULL 恒不生效；⑦E-1/R-03 多实例 SSE 扇出前提未接线（KAFKA_CLIENT_ID 无注入点，同组竞争消费另一实例收不到推送）；⑧V-1 vpp.ts 更正预览响应类型字段错位（capacityDelta/energyDelta/totalDelta/expectedVersion 均不存在，真名 originalVersion/delta）；⑨F-1/F-2 前端请求竞态：4 处站点切换 watch+@change 双发 + usePageData/ProTable 无后发先至守卫（金额页慢响应覆盖新数据） | 第二轮全链路走查报告（修复回归/域内部/黄金路径/前端内部/配置矩阵/测试文档 6 子审计） | ①verify 加 @NoAudit（同遥测/EMQX 回调口径）+ SENSITIVE_KEYS 补 key（纵深防御）；②测试设备 id 移 99xxxx 段（与 BillPaymentIT USER=990001 同族约定），V35 不动（已应用迁移不可改）；③countSiteRows 按活跃行口径（deleted=0×4 表 / enabled=1+deleted=0 / status='active' / status='signed' / user_site 全量），新增 SQL 断言测试锁定；④sourcedMetrics 按规则 scope 分桶判定（与 ThresholdNode.scopeMatches 同口径，同 scope 共享判定，每 scope 4 条查询），单测同步适配；⑤BillDailyService/BillMonthlyService 账单行租户改按站点归属盖章（billTenantOf，与调度路径同口径）+ BillPaymentService.ownedBill/lockOwnedBill 平台超管（crossTenant）豁免租户比对并加站点可见守卫——列表所见与可操作性一致；⑥选取链两处四处 wrapper 改 isNull or le + ORDER BY DESC NULLS LAST（TariffEffectiveDateIT 3 例锁定：NULL 恒生效/带日期者竞争胜出/不跨站兜底），前端表单提示「留空 = 长期有效」；⑦compose KAFKA_CLIENT_ID ${} 透传 + k8s 按 POD_NAME fieldRef 自动注入唯一值 + .env.example 登记；⑧vpp.ts 补 CorrectionPreviewResult 接口（13 个真名字段）并注明 expectedVersion 取 originalVersion；⑨usePageData/ProTable 加序号守卫（对齐 useSiteScopedLoad 标准实现）+ Custom.vue/Designer.vue/RuntimeView.vue/ComputedPointCard.vue 清 @change 双发（统一 watch 驱动）+ mobile home.vue getProducts 补降级。验证：新增 TariffEffectiveDateIT 3 例 + SiteServiceDeleteGuardTest SQL 断言例；前端/移动端构建过 |
| 全链路走查修复批（2026-11-21，7 方向并行走查 P0/P1 修复）：①k8s Kafka KRaft quorum 经 Service DNS 拨号 9093 而 services.yaml 只声明 9092（quorum 永建不成、k8s 形态遥测总线全断）；②MQTT_COMMAND_ACK_ENABLED 默认 false 且随附 compose 未设置——设备回执主题平台不订阅，真实已执行命令也一律 ACK_TIMEOUT 终态；③compose 8082 管理端口绑 0.0.0.0 绕过 nginx /actuator 404 防线；④套利收益按全天电量套谷充峰放价（白天充电场景收益虚高，违反「宁可少计」）；⑤需量分析页读 bill_daily.demand_fee 恒 0 字段（F1 口径日单不计需量费）且正式月需量费（bill_monthly）无消费出口；⑥告警规则 metric 自由文本无数据源校验（前端示例 powerKw/cellTempMax 与真实指标对不上，照抄即死规则）；⑦站点删除只拦设备，电价方案/一次图/报表模板/充电定价/调度策略/VPP 签约/虚拟点位/用户绑定/未关闭工单等关联静默挂死站点；⑧日账单导出单页 5000 行静默截断 | 本轮全量走查报告（前端契约/移动端契约/IoT→告警链/资金链/业务域/数据库/部署链 7 子审计） | ①services.yaml 补 controller-9093 端口；②compose 默认 MQTT_COMMAND_ACK_ENABLED=true（.env 可覆盖）+.env.example 说明；③改绑 127.0.0.1（prometheus 走服务名不受影响）；④装配器改经 TariffQueryService.touPeriods（快照优先）逐拍窗口过滤，谷充/峰放只认 TOU 窗口内增量（TelemetryRevenueInputAssembler.queryPcsEnergyWindowed），计费/收益两条链取价同源（B-7 对齐，demandPriceForDate 快照优先）；⑤DemandService 补 maxDemandKw（bill_item 明细观测值）与 formalDemandFee（bill_monthly 合计），前端 Analysis.vue 双图四卡如实呈现 F1 口径；⑥AlertRuleService.metricHasSource 判定（近 30 天遥测/物模型属性/寄存器映射三选一）+ 列表 metricSourced 标注（告警画板「待数据」提示）——不硬拒绝：「设备先建、规则先配、遥测后报」是合法交付流（AlertWalkthroughIT/SiteBusinessJourneyIT/TelemetryAlertFlowIT 九例实证），无来源走 log.warn + 画板标注给配置者可见提示，指标上报后自动翻正；create/update/copyFromTemplate 三入口 + 列表 3 条固定查询批量标注（与规则数无关）；⑦deleteSite 逐表清点 409 阻断（closed 工单与账单历史不阻断，按表直查不新增模块依赖）；⑧分页拉全量 + 200_000 行硬上限显式报错。另：demandSaveKwh→demandSaveKw 命名修正（kW 实义）；AlertRuleTemplates.vue/alertRule.ts 占位示例同步订正；移动端设备页 getProducts 403 降级不再拖垮整页（模块裁剪租户）、首页 KPI 消费 overview.dataDate 副标注（R79 口径）；vpp.ts 更正接口补必填 reason 防接线即 400。验证：新增单测 15 例（告警校验 5/站点删除 4/需量服务 4/绑定通道 2）+ RevenueReconciliationIT 峰段充电不计成本 1 例，前端 vue-tsc+vite 构建过、移动端 vue-tsc 过 |
| 部署链 P2 批量收口（2026-11-21）：compose 7 服务全无 restart；emqx/energy-admin/energy-web 无 healthcheck；ENERGY_BUS_TOPIC_TELEMETRY/ENERGY_BUS_BOOTSTRAP_SERVERS 与后端 KAFKA_TOPIC_TELEMETRY/KAFKA_BOOTSTRAP 变量名不匹配（靠默认值巧合对齐的死配置）；AI_LLM_*/ALERT_WEBHOOK_*/SIMULATOR_*/ENERGY_CLUSTER_*/MQTT_CLIENT_ID_SUFFIX/SHARE_GROUP/KAFKA_TOPIC_ALERT/WORKORDER 可选开关编排层不可达；VITE_API_BASE 死配置；compose 注释引用不存在的 grafana 服务；k8s nginx 缺 /actuator 404 块（与 compose 版分叉）；k8s emqx 整目录挂载遮蔽镜像 etc（升级地雷）；k8s redis/emqx 无探针；k8s energy-admin 无日志持久化；compose/k8s 无备份编排；k8s 镜像名与 CI 不一致/Windows hostPath 无说明 | 本轮部署链子审计 17 项 | compose：全服务 restart: unless-stopped；emqx `emqx ctl status`、energy-admin bash /dev/tcp 探活、energy-web busybox wget 三类 healthcheck + 弱依赖升级 service_healthy；死变量名改为 KAFKA_TOPIC_TELEMETRY（compose+k8s configmap+kafka.yaml 注释）；可选变量按 application.yml 默认值逐项核对透传进 compose/configmap/.env.example；删除 frontend/.env.development（baseURL 硬编码于 request.ts:74）；grafana 注释改如实描述。k8s：nginx 补 /actuator 404；emqx 改 subPath 逐文件挂载；redis（REDISCLI_AUTH 带密）/emqx 补探针；energy-admin 补 emptyDir 日志卷；新增 db-backup CronJob；镜像名/hostPath 补形态说明注释。compose 新增 profile backup 的 db-backup 边车（pg_dump -Fc 滚动保留 14 份）。验证：Python yaml.safe_load_all 全量解析过、探针脚本 Git Bash 实测存亡语义 |
| 架构自主改进批（2026-11-21，m11063 自主落地）：emqx 回调端口 8080≠compose 8082（authn/authz 全拒）；compose 未透传 logdiag 变量；redis 无 healthcheck；VPP correct 无服务层 reason 校验；OpLog IP 取可伪造 XFF 首段；CVE 扫描纯人工；备份脚本无任务计划安装器；README 漏后端打包；logdiag 门⑥-1/⑦-4/⑦-5 | TECH-DEBT 全量盘点（:86/:89/:172/:235/:247/:293/:298-317） | ①emqx-auth.hocon 端口修 8082（k8s configmap/README 同步注明 Service 8080 差异）；②compose 透传 ENERGY_LOGDIAG_* 四变量+redis healthcheck（requirepass 带密探活，depends_on 升 service_healthy）+.env.example 注释段；③VppSettlementService.correct 补 1..255 服务层校验（terminate 同口径）；④OpLogAspect.resolveIp 改 ClientIp.resolve（经可信 nginx 覆盖 X-Real-IP 路径下不可逐请求伪造）；⑤.github/dependabot.yml 四生态周频（patch 组聚合；version updates 非 CVE 告警，alerts 需仓库设置开启——见下表 CVE 行）；⑥deploy/install-backup-task.ps1 安装器（UTF-8 BOM 兼容 PS 5.1；ValidateSet 限 SYSTEM/LocalService/NetworkService；先构造后注册、already-exists 走 Set-ScheduledTask 原地替换，任何失败不删旧任务；Time 正则绑定期校验）；⑦README quickstart 补 mvn -DskipTests package；⑧PRODUCTION-LOGGING.md 事件表补 3 行；⑨LogDiagServiceTest 默认值断言+LogDiagAccessIT 补 POST 403 两例+VppSettlementServiceTest 补 correct 负向/边界 8 例 |
| 告警责任链命中即停，但 rulesFor 无 ORDER BY（顺序取决于 PG 物理行序，全局规则可能遮蔽精细规则） | 技术债账本（53212c0 登记） | 确定性排序 `AlertRule.MATCH_ORDER`：站点规则 > 「全部站点」兜底 > 画板拖拽 sort > id 倒序，阈值节点 / 列表接口 / 告警规则画板三处同源；ThresholdNodeTest 5 例 + TelemetryAlertFlowIT 站点优先用例（2026-11-03，未提交） |
| 多租户归属校验专项：TariffSchemeService 与 DeviceLifecycleService.scrap/DeviceCommandService 按裸 id 操作无租户校验；ThingModel tenantId 硬编码 1L；publish 不校验产品存在 | 11-02 安全复审 P2-2 登记 | 服务层守卫收口（2026-11-03）：TariffSchemeService listBySite/getById/create/update（改挂站点校验新站点）/currentScheme 加 assertSiteVisible；AlertRuleService update/delete 加 assertOwnedByCurrentTenant（跨租户 404 不泄露存在性）+ list 按 tenant_id 过滤与可见站点裁剪（保留 siteId=null 租户兜底规则；无站点绑定账号 fail-closed 只见兜底规则——11-03 复审 P1-1 修正，AlertRecordService 无站点分支同步改 `IN (-1)`，`EmptySiteScopeIT` 防回归；AlertRecordService 列表按 tenant_id 过滤、ack/recover 他租户记录按 404——无站点记录 `assertSiteVisible(null)` 不设防，租户校验是其唯一护栏（11-03 异构复审 Kimi K3 补，`AlertRecordTenantIT`））；DeviceInstanceService getById 加守卫、delete 走 getById；ThingModelService tenantId 1L 改 currentTenantId()（上下文缺失回退 1L）。DeviceLifecycleService/DeviceCommandService 经自查已自带守卫（账本过时） |
| 租户模块裁剪服务端校验：`ModuleAccessRules` 未命中规则的新接口默认公共放行；「所有 /api 映射均已归类」启动校验未实现 | 11-02 登记（本表下行 67 行） | 模块规则收口（2026-11-03）：`ModuleAccessRules` 整体重写（pub() 显式公共登记、设备写→admin/读→pub、遥测公共规则置于写规则之前防吞、device-auth keys→admin、白标 public、isCovered()）；`ModuleCoverageValidator` 启动期 fail-fast 遍历 RequestMappingHandlerMapping 全部 /api 端点逐一断言，未登记即 IllegalStateException（@Qualifier("requestMappingHandlerMapping") 消除 controllerEndpointHandlerMapping 二义性）。真实角色缺口 POST /api/ai/insight 补 @SaCheckRole（OR）、ack/recover 补 @OpLog 审计；11-03 复审补登记：策略评估历史 `/api/devices/*/strategy/**` 归 storage/evcs（原落入设备读公共兜底）、`/api/system/users/me/menus` 公共（原随 /api/system/** 归 admin，关 admin 模块即菜单裁剪失效）；62 写端点 9 无注解中其余 4 处为刻意例外（login/logout、EMQX authn/authz、设备遥测 API-Key、device-auth/verify 匿名设备认证） |
| 数据级多租户隔离未统一：AlertRuleService.list/update/delete 不按 tenant_id 过滤 | 11-02 登记（本表下行 74 行） | 2026-11-03 收口：update/delete assertOwnedByCurrentTenant、list 租户过滤+可见站点裁剪（详见首行） |
| 千万行生产基准 timescale-benchmark.py（延期表「需真实 TimescaleDB 环境」） | 延期表（11-02） | 时序存储实证（2026-11-03）：云主机 PG 14.24 + TimescaleDB 2.19.3 满规模 1036.8 万行基准——写入 320,630 行/s、压缩率 14.66x（省 93.2%）、Q1 连续聚合 P95 0.07ms（加速 5931x）、Q2 原表直查 415.19ms、Q3 最新值 771.9ms、Q4 日电量 205.74ms、Q5 最新时刻 1.14ms、Q6 天级 0.08ms；修复版脚本 + 结果 JSON 同步回 `performance/`。**口径（11-03 复审）**：写入为服务端 `INSERT…SELECT` 批量吞吐、查询为 EXPLAIN ANALYZE 执行时间、合成数据、PG14/TS2.19 ≠ 部署镜像 PG16/TS2.17——已实证的是压缩率与聚合层加速，应用写路径 P95 与端到端查询 P95 未测 |
| 业务指标零埋点（PLAN M4.2「未实现：主代码无自定义 MeterRegistry 业务指标」） | PLAN-TOP-TIER M4.2 | 可观测落地（2026-11-03）：`BusinessMetrics` 集中出口（energy.* 命名空间，tag 仅低基数枚举——遥测计数只按 source 打 tag，设备上报的 metric 名不入 tag）+ 低频跨网络链路 @Observed（逐帧告警评估改为按冲刷批次的 `energy.alert.evaluate.batch` Timer）+ MQTT 连接 Gauge（仅 mqtt.enabled=true 时注册，只认入站订阅事件）+ OTel tracing（micrometer-tracing-bridge-otel + otlp exporter）；日志 traceId 为 32 位 W3C，响应头 `X-Trace-Id` 回传同值。**OTLP 装配（11-03 复审更正根因）**：启动失败源于 yml 写了 `endpoint: ${OTLP_ENDPOINT:}` 空默认——Boot 的 `@ConditionalOnProperty` 把「已设置但为空」视为已配置，用空地址建 exporter；未设置时 Boot 本就不建。已删该 yml 行、`OtlpAutoConfiguration` 排除项与自定义 `OtlpExporterConfig`，回归 Boot 标准装配（保留 headers/timeout/compression 配置能力），生产以环境变量 `MANAGEMENT_OTLP_TRACING_ENDPOINT` 指向 collector |
| 策略离线评估依赖调用方实算套利（StrategyService.evaluate 无自动数据源，AI 闭环缺收益报告） | 11-02 评审（PLAN M4.4） | AI 闭环落地（2026-11-03）：`StrategyArbitrageEstimator` 套利估算 + `StrategyEvaluationJob` 每日 01:30 定时评估（canary 优先 vs 可执行 active/内置基线）+ `GET /api/devices/{deviceId}/strategy/evaluations` 查询 + `energy.strategy.eval.*` 配置与策略评估/跳过指标。**11-03 复审 P1-2 重写（模型经人确认）**：原估算只数小时数、价差恒取峰−谷、容量无界——峰充谷放与谷充峰放同为 1568 元、全天充放 9408 元，评估结论无效；现为逐小时实际电价 + 容量封顶 + 充电侧效率的稳态日 SOC 仿真，参数取执行引擎口径（模式默认 ← 策略覆盖），反向策略如实为负；评估与明细一条 INSERT 原子落库、输入指纹去重、窗口闭区间 N 天与金额天数一致。StrategyArbitrageEstimatorTest 12/12、StrategyEvaluationJobTest 8/8、StrategyEvaluationJobIT 1/1；另以独立暴力实现（从空电池逐日迭代到稳态）随机对拍 10 万组，日套利与电量逐分一致 |
| device→iot→device 模块环（11-02「统一 encode 链路」引入 ProtocolRegistry 注入 DeviceCommandService，全量测试首次暴露，违反 ArchUnit 冻结规则「新增环直接挂」） | ModuleDependencyArchTest 全量复跑（11-03） | 依赖反转消解：`CommandFrame` 下沉 device 域（device.dto），device 域新增 `CommandEncoder` SPI，iot 域 `ProtocolRegistryEncoder` 适配器实现之；DeviceCommandService 只依赖自身域接口，依赖方向收敛为 device←iot 单向；ProtocolSpiIT/DeviceCommandFlowIT/ThingModelIT 同步修正 |
| site↔system 模块环（HEAD 既存：SiteServiceImpl→SysUserMapper/@OpLog + AuthServiceImpl→ISiteService 双向；被增量编译的陈旧 class 掩盖成假绿，2026-11-05 清理死字段触发全量重编后 ArchUnit 首次真实暴露） | ModuleDependencyArchTest 全量复跑（2026-11-05） | 沿用 TenantModuleProvider SPI 先例断环：common.spi 新增 `VisibleSitesProvider`（visibleSiteIds，null=超管全可见），site 侧 `VisibleSitesProviderImpl` 委托同模块 ISiteService，AuthServiceImpl 改注入 SPI——system→site 边消失，环断。教训：mvn verify 不 clean，模块间新依赖边可能因增量编译延迟暴露；全量重编（如 clean verify）应在架构敏感改动后跑一次 |
| Dashboard 24h 曲线对原表整窗聚合 | M1 现状盘点 | `hourlyAgg` 路由到 `hourly_telemetry_agg` 聚合层（da22154） |
| Modbus 解码器无 CRC 校验、伪造空 SN | M2.1 代码盘点 | `ModbusRtuCodec`：CRC-16 前置 + DeviceContext 供身份（c5b6585） |
| 旧协议 SPI「有接口无链路」（dispatcher 无人调用） | M2.1 代码盘点 | 入站链路真实接入 `ProtocolRegistry` 路由；旧链路保留待清理（c5b6585） |
| 旧 `ProtocolDispatcher` 死代码 | M2 批次记录（零引用确认后删除） | 补强批次删除（ProtocolSpiIT 历史对比使命完成） |
| 旧 `ProtocolDecoder` 实现类（MqttProtocolDecoder/ModbusProtocolDecoder）+ `ProtocolDecoder` 接口 | 本期已还 | 死代码清理批次（2026-11-02）：生产链路走 `ProtocolRegistry`→`ProtocolCodec`（TelemetryInboundHandler.java:79-92），旧 Decoder 仅被自测试引用，连同 MqttProtocolDecoderTest、ProtocolSpiIT 对比用例一并删除；`TelemetryFrame` 仍被 iot/protocol 新 Codec 复用故保留 |
| `DeviceShadowService`（iot/shadow/）+ `OtaService`（iot/ota/，含 Firmware/OtaTask/OtaTaskDevice 及三 Mapper） | 本期已还 | 死代码清理批次（2026-11-02）：全仓 grep 仅 DeviceLifecycleIT 自测试引用、无 Controller/调度器调用方；四张空表（device_shadow/firmware/ota_task/ota_task_device，count=0 已实测）由 V16 DROP；DeviceLifecycleIT 保留 API-Key 用例 |
| 聚合层最近一小时曲线空/旧（注释承诺未实现） | 补强批次 | `hourlyAgg` 刷新盲区原表直查覆盖（staleBoundary 起 2 桶） |
| BillScheduleService 绕过幂等引擎 | M4 批次记录 | 调度统一切 `BillingJobService`（runDailyBill/runMonthlyBill），调度即留痕可审计（BillingScheduleIT 实证） |
| 下行命令直连 MqttOutboundGateway 未走 Codec.encode | M2 批次记录 | DeviceCommandService/OtaService 统一 encode 链路，Modbus 下行得合法 CRC 帧（DeviceCommandFlowIT） |
| 旧 `ProtocolDispatcher` 死代码 | M2 批次记录（零引用确认后删除） | 补强批次删除（ProtocolSpiIT 历史对比使命完成） |
| ModbusRtuCodec 寄存器映射为占位表 | M2 批次记录 | thing_register_map 配置化映射驱动解码/编码（M2.2，ThingModelIT 实证映射指标名+缩放生效） |
| **bill_item.detail_json JSONB 插入必炸（运行时账单明细从未落成）** | BillingScheduleIT 真实调度暴露 | V11 列型 TEXT（pgjdbc String 兼容），调度→生成→明细落库全链路通 |
| **无注解端点全量匿名放行（P0）** | PERF-RESULTS 附注引出 | SaInterceptor 传 auth 函数强制全量 checkLogin（de1ee85）+ AnonymousAccessIT 防回归 |
| 收益装配 findSnsByCategory N+1 | 同行审查 | 单条 JOIN SQL（51b3957，上期尾巴本期入库） |

## 本期新增（有意为之，非疏漏）

| 债 | 为什么现在欠 | 触发条件 |
|---|---|---|
| DeviceProtocolCache 与 TelemetryBuffer 两套 SN 缓存并存 | 职责不同（正缓存供路由 / 负缓存防打库），合并反而耦合 | 设备身份服务统一时合并 |
| 物模型前端可视化编辑器未做 | 后端 API/版本化/校验已闭环，编辑器属 UI 增值项 | 厂商接入真实物模型需求出现时 |

### 平台级迁移批次新增（2026-11-03）

| 债 | 为什么现在欠 | 触发条件 |
|---|---|---|
| Dashboard 最新值（DISTINCT ON，千万行 P95 771.9ms）与日电量（MAX-MIN，205.74ms）为 O(N) 扫描，不依赖连续聚合 | TimescaleDB 满规模基准暴露：连续聚合无法覆盖 latest/跨日 MAX-MIN，仪表盘慢点候选 | 真实产品化前物化「设备最新值」表（upsert）或将查询改为压缩 + 分区裁剪 |
| 策略离线评估套利的剩余简化（11-03 已升级为逐小时电价 + 容量封顶 + 效率的 SOC 仿真）：可用容量按「额定功率 × eval-storage-hours（默认 2h）」推定（site 无储能 kWh 字段）、往返效率取配置 0.85；未计净负荷封顶（倒送）、自放电、SOC 上下限保留与需量电费 | 用于策略相对排序/灰度推进决策，非财务结算（detailJson 记录全部输入与假设，可复算） | site 补储能容量 kWh/SOC 区间字段、或评估结果开始驱动自动晋级/财务口径时 |
| 策略真实下发未接通（energy.strategy.execute-enabled=false，当前 dry-run 写 device_command_log；canaryHit 生产零调用） | mqtt.enabled=false 下行链路真实可达性未验证，AI 闭环按「评估报告闭环/dry-run 语义」谨慎定界 | EMQX broker 配置加载（M2.4）后接通协议层下发，灰度分流接入运行时 |
| `ModuleAccessRules` 规则表人工维护（启动校验器只兜底「未登记」，不兜底「登记错误」）：`pub("/api/devices/**")` 这类宽兜底会让新增设备读端点**静默**落入公共放行，校验器视其为「已覆盖」无从发现（11-03 复审时策略评估历史即如此，已补 `any("/api/devices/*/strategy/**", "storage", "evcs")`） | 路径规则声明制而非 Controller 注解声明（编译期可见性）；当前校验器已 fail-fast；新增设备读端点须对照前端调用方判断是否模块专属并置于兜底之前登记 | 接口数量继续增长时改 Controller 注解声明模块（编译期可见）、把宽兜底拆为显式读规则，校验器退为第二道 |
| 策略评估调度为单体 @Scheduled 内嵌 cron（无分布式锁） | 单节点部署（ADR-005）；11-03 起输入指纹去重，输入未变的后续运行各实例都会跳过，多实例只在「输入变化后的首次运行」各落一条重复评估（「查最近一次 → 插入」非原子） | 扩多实例时评估任务上 leader 锁（与 mqtt client-id-suffix 同类） |
| 前端策略页未消费评估历史接口（GET /api/devices/{id}/strategy/evaluations 已就绪，UI 未接） | 后端 AI 闭环已交付，收益报告 UI 属产品决策 | 策略面板迭代时接入 |

### M4 批次新增（2026-10-31）

| 债 | 为什么现在欠 | 触发条件 |
|---|---|---|
| RLS 会话变量未按请求注入（应用层过滤已闭环，RLS 是兜底层） | 单体+池化连接下按请求 SET 有性能成本，应用层三验证面已闭环 | 多应用实例/独立查询服务接入库时启用 AOP 事务级 set_config |
| 前端 19 页文案未全量迁 i18n | 2026-11-01 前端整体重写（PLAN-FRONTEND-REWRITE.md）仍保持中文硬编码，i18n 顺延 | 新页面直接用 t()；老页面触碰时迁 |
| 前端图标全量注册（main.ts 全量 import icons） | 图标经全局注册供动态 component :is 使用（菜单/StatCard），按需 import 牵涉动态渲染 | vendor 体积成为关注指标时（element-plus 包另算，当前 963KB gzip 295KB） |
| 物模型编辑器为 JSON textarea + 行编辑表格 | 结构化 Schema Form 属增值 UI，接口链路已闭环 | 真实厂商批量录入物模型时 |
| ML/RL 策略仅预留 strategy_type 字段 | PLAN 风险表：冷启动数据不足 | 遥测数据积累 ≥3 个月 |
| Seata/分布式事务未引入 | 单库 @Transactional 即全局事务 | 拆库拆服务时 |

### 补强批次新增（2026-11-01，蜂群复审落地批次）

| 债 | 为什么现在欠 | 触发条件 |
|---|---|---|
| ~~模块循环依赖（device→billing→revenue→dashboard→device）已冻结非已解~~ **已还（2026-12-02）**：存量四模块环已清零，2026-12-02 撤除 `FreezingArchRule` 与 `archunit-store`，`ModuleDependencyArchTest` 升级为严格无环断言 | — | — |
| ~~`resolveSnapshot` 补算历史日期口径偏差~~ **已还（2026-11-02 账单溯源）**：改为「账期日生效方案 → 该方案快照」，同时修复同根因的「旧方案已快照后新方案永不生效」；已快照方案禁止改价/删除（code=409），改价只能新建方案设生效日（TariffSnapshotResolutionIT） | — | — |
| 两部制需量费按月出账 | 日单计电度费。月单把各进线表同一 15 分钟窗口的平均功率相加，取整月最大值乘当月明确的需量价。正式结算前需按站点核对进线表、计量窗口和合同费率。 | 接入正式两部制结算站点前 |
| 阶梯（stepped）日账单服务费/其他费用项恒为 0 | 组合计费规则未经业务确认 | 组合计费需求出现时 |
| ThresholdNode 规则缓存 TTL 60s，规则变更后最长 1 分钟内用旧规则 | 规则变更频率极低，每次查库在告警高频路径上不值 | 规则变更需要即时生效时（改为写时失效） |
| 遥测入队确认与持久化之间有时间窗口 | `TelemetryBuffer` 保留失败批次优先重试并计冲刷失败指标；连续 `energy.telemetry.retry-attempts`（默认 3）轮仍失败则按丢弃记账（含 telemetry_drop_log）并放行后续帧，不让永久失败批次堵死摄入。入队满时保留已接收帧，HTTP 返回 507 由发送方重发，MQTT 和 Kafka 等待入队后确认。进程退出仍可能丢失已确认但尚未落库的帧。 | 摄入需要结算级可靠交付或出现丢数告警时，统一验收持久化确认、重放与幂等 |
| 心跳节流 10s 粒度，设备状态机最快 10s 才落一次心跳写 | 高频心跳写库纯浪费，10s 已满足离线判定（扫描阈值 60s） | 设备在线率需要秒级精度时 |
| VppDispatch 月度查询全表捞后在内存过滤月份 | 签约数据量小（运营侧人工录入），SQL 层过滤收益为零 | 签约量上千后改 SQL 条件 |
| mqtt clientId 多实例互踢未处理（已留 `mqtt.client-id-suffix` 缝） | 单节点部署（ADR-005），多实例才会触发 EMQX 踢线 | 扩多实例时每实例配独立 suffix + 定时任务上 leader 锁 |
| V13 唯一索引建索引语句未用 CONCURRENTLY | dev 库表空无锁风险；生产执行需按 platform-ops 清单改 CONCURRENTLY | 生产环境执行 V13 前 |
| 账单任务 >15min 无心跳，stale 接管存在双执行窗口 | 终态回写已加 lock_version CAS 护栏（状态一致性与假终态已堵）；真双执行需"任务实跑 >15min + 恰有并发触发"同时发生，且下游 bill_daily/revenue/bill_monthly 唯一约束兜底金额不重复 | 出现真实 >15min 账单任务后（executor 加周期 touch update_time） |
| billVersion 分配为无锁 read-max+1，并发"费率变更重算"会撞 jobId（重算请求静默短路） | 重算是人工低频操作，撞键方收到"并发触发"语义 | 重算入口并发化或加站点级 advisory lock 时 |
| 月账单调度失败无自动重跑（cron 每月 1 日 01:00 一次；assertDailyCoverage 拒绝后需人工补触发） | 日账单调度次日本身会重跑补齐，月账单挂一枪 | 月任务失败告警接出 / 调度加次日重试 |
| 当月 1 号生成当月月账单覆盖约束退化为零（1 天数据也通过） | requiredEnd=today-1 在月初为上月末，合法但覆盖区间未落字段，前端无从感知只覆盖 1 天 | BillMonthly 增加覆盖区间字段或状态标注 |
| 无设备 ts 的遥测帧批写失败重投后时间戳平移为重试成功时刻 | 需先发生批写失败才触发；跨自然日边界的帧会进错日窗口 | 计费口径发现 importKwh 逐时偏差时（帧入队时固化 ts） |
| BillingJobService 只 catch Exception，Error（OOM 等）终态不回写 | Error 后进程通常已不可信，靠 15min stale 接管收敛 | 出现真实 Error 残留时改 catch Throwable + ExceptionUnwrapper |
| ArchUnit 切片只到一级包（模块内子包互环不监控）；账本锚定行号，环内文件重构需先预期 refreeze | 一级包已覆盖本期全部已知环；refreeze 有显式流程（-Darchunit.freeze.refreeze=true） | 模块内子包开始出现互环苗头时升级切片粒度 |
| 租户模块裁剪：模块停用经 60s 进程内缓存生效（`energy.tenant-module.cache-ttl-seconds`）。原登记的「未命中规则默认公共放行」已由 `ModuleCoverageValidator` 启动期 fail-fast 还清（11-03，见「本期已还」）；剩余的「登记错误/宽兜底」见下方平台级迁移批次新增表 | 停用模块最长 60s 后才拦截，属可接受的最终一致 | 有「停用即时生效」合规要求时改为事件驱动失效缓存 |
| /api/device-auth/verify 匿名无限流 | 密钥空间 62^32 暴力破解不可行，属防御纵深；登录口已有 LoginRateLimiter | verify 暴露公网且有监控告警需求时复用 LoginRateLimiter |
| ~~Spring Boot 3.3.5 整体升级~~ | 已将 POM 升至 4.1.3，适配 JDBC、Flyway、Redis、OTel 和 TestRestTemplate 模块，开发文档使用 Springdoc。HTTP JSON 继续使用 Jackson 2。Redis 会话保留 Sa-Token 1.39 写入的类型名，供混合版本实例和回退读取。 [Spring Boot 4.1.3](https://spring.io/blog/2026/11/20/spring-boot-4-1-3-available-now/) | 新部署用 `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT`，旧属性由 Spring Boot properties migrator 过渡映射。切换 JSON 主版本前重验 API、设备帧以及整套 Redis 会话契约 |
| POI 4.1.2（EasyExcel 传递）命中 CVE-2025-31672 | 仅服务端导出 xlsx（不解析不可信文件），解析型漏洞不可触发 | **加 Excel 导入功能前必须先升 POI ≥5.4 或换 EasyExcel 4.x/FastExcel** |
| ~~Knife4j 4.5.0 UI webjar 安全维护~~ | 已迁移 Springdoc 原生 UI，开发环境入口仍为 `/doc.html` | prod 禁用 API 文档和 UI |
| ~~依赖 CVE 扫描为一次性人工审计（OSV 批查）~~ **部分已还（2026-11-21，门⑦修正口径）**：接入 GitHub Dependabot **版本更新**（`.github/dependabot.yml`，maven/npm/github-actions/docker 四生态周频，只开 PR 不自动合并，升级仍走人工评审）——这是依赖更新通道，不等同 CVE 告警覆盖。**剩余**：Dependabot alerts/security updates 需在 GitHub 仓库 Settings → Code security 手动开启（须仓库管理员操作，首次开启后核实生效）；docker 生态仅覆盖 /backend/Dockerfile，根 compose 使用的 timescaledb/emqx/kafka/redis/nginx 镜像不在扫描范围，需要时补根目录 docker 生态条目或迁移镜像 tag 到可扫描清单。OWASP dependency-check 依赖 NVD 全量镜像（网络受限环境不稳定，原登记即此因）暂不引入，需要 CI 内阻断式扫描时再评估 | 架构批门⑦-1 | 仓库管理员开启 alerts 后复核；compose 镜像扫描另行登记 |
| Wave C 复审 P2 汇总：chargingPower AVG×1h 隐含"读数覆盖整小时"假设，桩中途停报时段会高估（与宁可少计方向相反）；月均折算用当前月 lengthOfMonth，记录跨月时系数混月；（缺日补跑 0 电量账单一项已不成立：严格计量下无遥测日在日账单计算处 422、月账单整体回滚；仅计量完整的真实零用电日会带 warn 汇总，见第 5 站走查）；费率重算日账单后 revenue_daily 不联动重算（composition 服务费与电费口径可能脱节，运营需手动 runDailyRevenue version+1）；月账单补跑整月 31 天单事务长事务窗口偏大；DispatchOptimizer javadoc 与退化计划行为不符 | Wave C 异构复审（group/review）逐项评定 dev 量级可接受，金额差异已在 docs/reconciliation-wave-c.sql 可视化，随卡点 1 签字一并确认 | 对应场景真实出现 / 上生产前专项 |
| 数据级多租户隔离未统一：无全局租户拦截器，tenant_id 过滤靠逐处手写；不挂站点的记录（如「全部站点」告警规则 siteId=null）不受 TenantContext 站点可见性约束，需逐表确认是否已按租户过滤 | 告警模块已收口（11-03：规则匹配侧按设备租户隔离、规则管理接口与告警记录列表/确认/恢复均按租户过滤与跨租户 404，见「本期已还」）；单租户部署无现实伤害 | 开第二个租户前必须定方案：全局租户拦截器（TenantLineInnerInterceptor + 忽略表清单）或逐表审计过滤 |
| 物模型编辑器复审 P2-3/P3 汇总：JSON 视图编辑不更新"草稿有未发布修改"标记（输入只改编辑器内部 jsonText，dirty 判定经防抖 emit 或 ref 读内部状态可修）；解析失败行号依赖 V8 position 消息（新 V8 显示"第 ? 行"）；载入历史版本 raw JSON 时 dirty 字符串比较可能误标；force 复选框不随弹窗重开重置；只读快照切模式仍会 flush emit（不落库无害） | 物模型前端异构复审（group/review）评定不阻断发布；P1-1/P2-2/P2-4/P2-5 已在 063c43d 修复 | 编辑器下次迭代 / 用户反馈误导时优先修 P2-3 |

## 延期（YAGNI 显式推迟，非遗忘）

### 死代码清理批次保留项（2026-11-02，明确不删只登记）

| 项 | 保留原因 | 决策时点 |
|---|---|---|
| manual_meter 全链路（BillingController /manual-meter + ManualMeterService/ManualMeter/Mapper） | Controller javadoc 曾声称"人工电量直接参与计费"，但计费引擎（TelemetryTariffComputeServiceImpl）只从 device_telemetry 的 importKwh 聚合电量，不读 manual_meter，javadoc 已改为如实描述"当前不参与计费"。接计费属金额口径变更（卡点 1），是否接线（人工抄表并入账单）还是整链路删除，须 Wave C 业务对账后决定，清理批次不擅自取舍 | Wave C 业务对账 |
| ~~mobile/ 目录（前端移动端 App 壳）~~ **已还（2026-11-06 走查核销）**：f64cd40 已对接真实后端，全部 API（/auth/*、/devices/*、/revenue/*、/billing/monthly、/alert/records、/devices/strategy、/work-orders/from-alert/*）经契约机检与逐项核对均有对应 Mapping，非纯壳 | — | — |
| MQTT 设备鉴权依赖 broker ACL（应用层无法校验） | 后端是 EMQX 唯一订阅端，入站消息只带 topic+payload，拿不到发布设备的连接身份（username/clientId 在 broker 连接态）；未配 ACL 时越权设备可伪造他机 SN 遥测。已在 MqttConfig javadoc 如实注明，HTTP 链路（device_api_key）已校验不受影响 | 平台侧已还（2026-11-02）：`/api/device-auth/emqx/authn|authz` 回调实现 Key↔SN 绑定与按 SN 的发布/订阅授权。剩余：部署 EMQX 时加载 `deploy/emqx/emqx-auth.hocon`（或 Dashboard 手工配同参数），并为平台订阅连接设置 MQTT_USERNAME/MQTT_PASSWORD |
| RLS 策略已摘除（V17） | V8 的 app.current_site_id 会话变量全库从未设置，策略从未过滤过任何行，属虚假安全感；多租户隔离实际由应用层 TenantContext 承担（fail-closed）。site_id 列/触发器/索引保留 | 若未来要数据库层隔离：先设计会话变量协议（TenantContext 是站点集合，单值变量对不上）再重建 |

| 项 | 推迟理由 |
|---|---|
| Redis 聚合结果缓存（PLAN M1.2 可选） | 聚合层查询实测 4ms，缓存零收益 |
| 冷数据 S3/Parquet 分层（PLAN M1.1） | 演示量级无意义；生产千万行级再上 |
| ~~千万行生产基准 timescale-benchmark.py~~ **已还（2026-11-03）**：云主机 PG 14.24 + TimescaleDB 2.19.3 满规模 1036.8 万行基准完成（脚本 + 结果 JSON 入库 `performance/`）；剩余生产实例部署属部署项 | — |
| 登录 50 并发 P95 贴线 200ms | BCrypt cost-10 是安全要求；干净机器复测后再定优化项 |

### 平台/租户定界与充电域批次新增（2026-11-12，R64–R67 走查落地批次）
| 项 | 推迟理由 | 决策时点 |
|---|---|---|
| 枪（connector）层建模：充电桩一桩多枪，计费/订单/状态都是枪级（orise 四级模型 Operator→Station→Equipment→Connector） | 当前演示与接入桩均为单枪遥测口径，charge_session 以桩级建模够用；引入枪层需改表+向导+监控页三级联动 | 接入真实多枪桩时 |
| 充电会话分时段明细（一次会话按电价段切分电量/电费/服务费，orise SumPeriod 0~32 段） | 会话费用现按 evcs_pricing 当日生效单价整段计；跨段计费需逐段采样与 TOU 快照对齐，量级收益有限 | 需按电价段对账时 |
| 充电会话用户/车牌/VIN/支付字段（orise OmindBill 有 payState/payPlat/transactionId） | 本平台是能源管理侧，充电用户与支付归充电运营系统（如 orise）管辖；跨系统对账属集成课题 | 做充电运营收费时 |
| 充电站站点/设备/物模型批量导入 | 当前 0→1 全 API/向导可用，批量导入交付价值出现在站点数>20 的项目 | 首个大批量交付 |
| 告警通知邮件真发送（W1 已落渠道类型 email + EmailSender 接口，LoggingEmailSender 记录发送尝试） | SMTP 真发送需实现发送器。目前 `energy.notify.smtp.host` 仅用于启动时提示未接线 | 客户要求邮件真送达时 |
| 平台/租户定界的声明式归属（对象标 tenant-private/platform/shared，替代散落的 isPlatformSide/COMMON_GROUPS/scope 判断） | 五案（角色/用户/设计器/产品目录/告警推送）已用代码+契约测试固化当前口径，重写收益低于扰动 | 下次新增一类业务对象定界时 |
| 多实例扩展前提（SSE 进程内注册表、charge_session 扫描调度、Kafka 遥测确认与持久化的间隔） | ADR-005 单节点决策；扩副本前仍需 SSE→Redis pub/sub、会话扫描分布式锁。Kafka 遥测已关闭自动提交，但位移提交早于落库；正式计量需验收持久化、重放与去重。 | 部署需求超单节点或承担正式计量时 |
| 模拟器 PCS 按站点实际生效方案（当前按内置默认 TOU 边界充放） | 演示数据已能产出套利/需量节省等全链收益；读站点方案需模拟器感知 tariff 表（引入 DB 依赖） | 演示要求严格对齐站点电价时 |

### 告警/计费/设备/AI 域五轮回归新增（2026-11-12 晚，R79–R84）
| 项 | 推迟理由 | 决策时点 |
|---|---|---|
| 冲正单创建链路：bill_daily/bill_monthly/revenue_daily 三实体有 reversed_of/reversal_reason 字段、前端收益页/账单页有冲正标签列，但全库无创建冲正单的端点（费率变更重算走 billVersion 递增：新版本 active、旧版本 superseded，reversed_of 恒 NULL）——「有出口没输入」：展示列永远空 | 冲正工作流（人工发起冲正→生成负向单→关联原单）是会计口径变更（卡点 1），且 billVersion 链已覆盖重算场景；删展示列则未来冲正功能又要加回 | 业务提出冲正需求（差异账单需独立单据留痕）时 |
| 充电收入双口径并存：收益装配器按 chargingPower 逐时 AVG 求和（时间加权），charge_session 按 chargeKwh 当日累计差分（会话口径）——两口径对同一充电量数值可能有小差（逐时 AVG 跨段取整） | 双口径服务不同场景：收益走连续流量聚合（不依赖会话边界识别），会话走差分（单次充电精确对账）；强行统一需二选一，属口径变更（卡点 1） | 业务确认充电收入以哪个口径出账时 |

### 异构复核计划 A/B/C 批次落地（2026-11-13，commit 87391d5 及后续）

> 核验方式：本轮「实现 + 自动化验证」项均有对应回归用例；标「真实环境验证」者依赖试点/生产环境，
> 未在本轮执行，不写「已完成」。历史条目保留原时间与原数字，不回填新测试结果。

| 项 | 状态 | 证据 / 核验时间 |
|---|---|---|
| R12 计费任务入口站点授权（幂等复用前收口，防跨站读金额摘要） | 已实现 + 自动化验证 | `BillingJobService.runDailyBill/runMonthlyBill` 入口 `assertSiteVisible`；`BillingJobAuthzIT`（3/3）2026-11-13 |
| R02 Redis 状态写断路器（此前同类自调用绕 AOP 代理，状态机永不推进） | 已实现 + 自动化验证 | 新增 `DeviceStateWriter` 独立 bean；`DeviceStateBreakerIT` 覆盖 CLOSED→OPEN→HALF_OPEN→CLOSED 2026-11-13 |
| R03b 心跳节流状态提交后推进（回滚不推进，重试不被压） | 已实现 + 自动化验证 | `TelemetryBuffer.persistBatch` 提交后推进；`TelemetryBufferHeartbeatThrottleTest`（3/3）2026-11-13 |
| R01 生产基线隔离（默认凭据超管 + V4 演示数据隔离） | 已实现 + 自动化验证（真实 prod 库验收待环境） | `V73__prod_baseline_guard.sql`（`prodBaseline` 占位符，checksum 与占位符无关）+ `deploy/sql/bootstrap-admin.sql.example`；`ProdBaselineGuardIT`（3/3）2026-11-13 |
| R05 CI 覆盖真实修改范围 + 干净依赖 | 已实现（CI 首次远端运行待接入） | `.github/workflows/ci.yml`：去全局 paths 过滤、Redis service、mobile job、UT+IT 双报告、promtool 规则校验 job 2026-11-13 |
| R08 mobile 多站点收益体验 | 已实现（真实多站点账号联调待环境） | `mobile/src/pages/revenue/report.vue` 站点选择器 + 请求序号竞态守卫 + 区间口径；mobile 类型检查 + H5 构建通过 2026-11-13 |
| R07 监控（本地可复现监控 + 最小告警集） | 本地规则检查通过（部署环境的抓取与告警路由待联调） | 2026-11-21 用 CI 同版本 `promtool 2.53.0` 执行 `check rules`（8 条规则）和 `test rules`，均通过。`EmsAdminDown` 时序测试断言保留的 `job=energy-admin` 标签 |
| R14 多规则命中确定性 | 核实关闭（已由既有契约覆盖） | `AlertRule.MATCH_ORDER`（站点规则优先→sort 升序→id 降序）稳定排序，插入序不影响命中；`ThresholdNodeTest`（8/8）固化 2026-11-13 |
| R06 MQTT 设备认证与主题授权 | 隔离 EMQX 5.7.2 联调通过 | 2026-11-21 加载 compose 使用的两份 EMQX 配置，接入 Spring Boot 4.1.3 的 HTTP 回调。验证匿名、错 Key、跨 SN、通配符订阅和过期/吊销 Key 重连被拒，自身遥测/回执发布和命令订阅放行，平台账号连通且设备遥测落库 |
| 计费失败监控告警的上生产阈值基线复核 | 待试点基线 | 当前阈值为 dev/试点量级（抓取 15s、窗口 5–30min）；上生产前按试点基线复核，尤其缓冲水位 2026-11-13 |
| AI insight 缓存（InsightService.cache 按 siteId 无上限，ConcurrentHashMap） | 单租户+超管下 siteId 集合极小（≤个位数），多租户 SaaS 化前不构成泄漏面；LLM 未启用时结果不入缓存本就避免了大对象驻留 | 多租户 SaaS 化、租户数 >100 时 |
| 平台角色 code 同租户内可重复（并发双建两条同 code PLATFORM 角色，无 UNIQUE 约束） | 鉴权无危害（菜单集按角色 id 绑定，StpInterfaceImpl 按 code 聚合角色仅影响登录角色名展示）；admin 锚点按租户隔离导致 code 全局唯一不可行，部分唯一索引（tenant_id, code, scope）需先澄清租户锚点语义 | 前端角色列表出现双行混淆被用户报障时 |

### 租户行级插件与权限矩阵守护（2026-11-16）
| 项 | 推迟理由 | 决策时点 |
|---|---|---|
| 租户行级插件（`TenantRowFilterInterceptor`，3243c3f）只拦 MyBatis-Plus 路径；手写 `JdbcTemplate` SQL 的服务不经插件，仍只靠各自手工 `tenant_id` 条件：`ai/llm/InsightService`、`ai/service/AiForecastQueryService`、`billing/service/impl/TelemetryTariffComputeServiceImpl`、`billing/service/MonthlyDemandService`、`carbon/CarbonService`、`common/support/SiteScopeSupport`、`dashboard/service/DashboardQueryService`、`dashboard/service/SiteReadinessService`、`demand/DemandService` | JdbcTemplate 是原生 SQL，需逐条改写 SQL 或迁到 Mapper 才能受插件保护。2026-11-16 复核：全工程共 21 个文件用 JdbcTemplate（上列 9 个 + 业务读 2 个 `revenue/service/TelemetryRevenueInputAssembler`、`device/service/DeviceInstanceService` + 超管/平台级 4 个 `platform/PlatformOverviewController`、`system/service/TenantService`、`SysRoleServiceImpl`、`SysUserServiceImpl` + 摄入/调度/DDL 6 个 `TelemetryBuffer`、`TelemetrySimulator`、`TelemetryAggRefreshService`、`TimescaleContinuousAggInitializer`、`OperationLogRetentionService`、`evcs/service/ChargeSessionService`，后两类按设计跨租户）；已读到的业务查询入口均有 assertSiteVisible 或可见站点子句，未发现无守卫路径，但未逐条读完 DashboardQueryService 全部 32 处 SQL。两个小问题已于 01b8748 修复：`trailingWindow/latestTelemetryDay` 水位限可见设备 SN（`latestTelemetryDay` 由调用方传入已过滤 SN 集合）；SN 查重含软删行（`assertSnUsable`，409），软删 SN 不可复用 | 新增 JdbcTemplate 读写租户数据的代码评审时逐条核对租户条件；或迁 Mapper 时顺带收口 |
| 共享目录表豁免（`product_template`/`thing_model_version`/`thing_register_map`/`tariff_scheme`）行上仍盖 tenant_id=1，但全租户共读 | 它们是平台级目录（tariff_scheme 含 siteId=0 全局默认），按租户过滤会让他租户读不到默认方案 | 目录改为租户私有时；`TenantRowFilterIT.everyTenantTableIsCoveredOrExplicitlyShared` 保证新增含 tenant_id 的表必须二选一登记 |

### 公式引擎 / 启动运行 / 综合推演走查（2026-11-17，第 11～13 站）

讲义见 `docs/walkthrough/FORMULA-ENGINE-WALKTHROUGH.md`、`docs/walkthrough/STARTUP-RUNTIME-WALKTHROUGH.md`、`docs/archive/PROJECT-LEARNING-CAPSTONE.md`。本轮只加测试与文档，**未改生产代码**。`ComputedPointWalkthroughIT`（10 例）用随机租户、真实 HTTP 与嵌入 PG，覆盖跨设备聚合、缺数三态、day 折叠、非法输入、引用语义、四层门、改公式重算、源缺数故障恢复、启动旗标与 Flyway 失败切片。测试环境为普通 PG 物化视图分支，未实测 Timescale、真实 Redis 断连、Kafka、容器部署。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 公式无依赖图与环检测 | `{code}` 只匹配原始遥测指标，引用其他虚拟点位或自引用不报错、取数得 null；用户可能误以为能嵌套 | 需要组合指标时先设计点位引用与环检测，或在创建时拒绝引用不存在的原始指标 |
| 改公式即改写历史，无版本快照 | 查询期用当前公式重算历史窗口；若将来接入计费/收益，历史结果不可追溯。目前无生产模块消费 `ComputedPointService` | 接计费前先做公式版本化与结果落库 |
| day 粒度窗口下界向下对齐、需 24 小时凑满 | `start` 非零点会扩窗到当日零点；任一小时缺数则整日 null；常量公式 hour 无桶、day 逐日 null 桶（既有单测背书该口径） | 如需精确窗口再改口径并同步单测 |
| dashboard 直读聚合的历史 AVG 未按 `sample_count` 加权 | `DashboardQueryService` 对 `hourly_telemetry_agg` 取 AVG(avg_value)，各小时样本数不同时有偏差 | 改为加权平均或明确口径 |
| 缺数在 JSON 中不带 `value` 字段 | `application.yml` 的 `default-property-inclusion: non_null` 使缺数桶只有 `time`；前端靠判空画断点，其他消费方需同样处理 | 在接口文档注明；新消费方按“缺字段=缺数” |
| 模块停用有 60 秒缓存窗口 | `TenantModuleProviderImpl` 进程内缓存（`energy.tenant-module.cache-ttl-seconds`），直接改库后已缓存租户仍放行，须 `invalidate`；多实例各自滞后一个 TTL | 运营侧停用统一走服务层；多实例前改共享失效 |
| 聚合刷新任务无旗标 | `TelemetryAggRefreshService` 的 `@Scheduled`（5 分钟，初始延迟 60 秒）无条件注册，测试必须 `@MockBean` 避免干扰 | 增加开关属性 |
| 旗标“关闭”含义不一 | simulator/bus/mqtt 关闭是 bean 缺席（但 `telemetryInboundHandler` 仍在）；billing/strategy 是 bean 在、方法内跳过 | 排障先分清三类；新增旗标统一约定 |
| Redis 降级不一致（仅源码证据） | Sa-Token 会话写 Redis 是硬依赖（Redis 全断时登录失败）；登录限流 fail-open 仅覆盖限流计数；遥测实时状态缓存写降级（丢实时状态，不丢命令日志）；`DeviceInstanceService` 状态读无局部 fallback；未做断连实验 | 做 Redis 故障联调后再定降级策略 |
| 总线消费失败不保证送达（仅源码证据） | `TelemetryBusConsumer` 吞错转内存死信，成功发布后消费失败无直报 fallback | 如要可靠送达，加 outbox/重投并联调真实 Kafka |
| 部署链静态核对发现的缺口（未实跑容器） | **部分已还（2026-11-21）**：`emqx-auth.hocon` 回调端口已修 8080→8082（authn/authz 两处）；README quickstart 已补后端 `mvn -DskipTests package` 步骤；compose 已透传 `ENERGY_LOGDIAG_*` 四变量并给 redis 加 healthcheck（depends_on 升 service_healthy）；备份补 `deploy/install-backup-task.ps1` 计划任务安装器（幂等注册每日 02:00）。**剩余未还**：CI 部署 job 仍只打印指令（无真实部署目标，属部署决策非代码缺口）；`StartupSummary` 仍只读配置不探活（类注释已如实声明该边界）；真实容器联调未做 | 部署前按目标形态逐项核对并做一次真实容器联调 |

### 工单内部机制学习走查（2026-11-17，第 10 站）

源码与实验见 `docs/walkthrough/WORKORDER-INTERNALS-WALKTHROUGH.md`。`WorkOrderInternalsIT` 九例覆盖状态与身份校验、租户与站点、告警转单和验收、事务提交与回滚、两次开工请求竞争及改派与提交并发。该套件关闭总线，通知断言覆盖提交后的 `workOrderChanged` 调用。Kafka 扇出和浏览器业务路径分别有独立验证。

已验证并修复：手工建单可保存不存在/他租户 assigneeId，而派单接口会拒绝。`doCreate` 对非空处理人复用 `assign` 既有存在性与租户校验，服务器上下文提供租户；null 仍允许待分配，保留原空租户兼容判定。红验不存在处理人创建预期400实际200；修复后非法输入不写主单/事件。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 派单的并发与幂等边界 | `start`/`resolve` 根据读到的状态与当前指派更新。`assign` 在同一状态下并发可末写生效，同值重派仍新增事件 | 按业务决定是否增加指派版本或请求键 |
| 工单通知的恢复边界 | V77 outbox 与主单、事件同事务记录。Kafka 开启时待发送记录可重试，超过预算挂起。默认关闭总线时提交后尝试本机 SSE | 如需可靠个人待办，补重放入口和客户端补查水位 |
| 多实例消费组依赖部署参数 | groupId=`energy-workorder-${energy.bus.client-id:ems}`，实例复用client-id会同组分摊；消费异常仅日志且自动提交位移，不构成端到端送达保证 | 部署必须区分实例client-id，可靠性需求另做真实Kafka故障联调 |
| SSE重连没有工单补查 | 无离线游标/补发；前端仅HTTP成功或workorder.changed刷新列表，没有定时轮询或connected补查；打开的详情保持旧快照，刷新列表回第1页 | 补重连/详情刷新与可恢复水位，文案不得声称轮询兜底 |
| ~~前端权限与状态按钮不完全一致~~ **部分已还（首站批次）** | `List.vue` 仅向当前指派人显示 start/resolve，建单、派单、验收、取消和重开限管理员。进入验收前核对末次结果的提交人。普通处理人通过处理人 ID 识别派单，不请求管理员字典 | 广播待办与个人待办尚未区分 |
| 事件次序与数据库约束有限 | detail只按create_time排序，相同时间无id次序兜底；主表status无CHECK，事件order_id无FK，两表一致性依赖Service事务 | 需要稳定审计排序或旁路写入时补约束/排序，不能把事件表当不可篡改账本 |

普通处理人写权限、恢复验收与重复转单的业务规则沿用第9站记录；本站以解释现有机制为目标，未扩展产品流程。

### 同客户同站的业务交接走查（2026-11-17，第 9 站）

主线为平台开通客户→客户改密建站→设备与电价配置→Key 上报→人员站点绑定→策略记录→告警转单与恢复→月度算账及两类导出。操作与证据见 `docs/walkthrough/SITE-BUSINESS-WALKTHROUGH.md`。`SiteBusinessJourneyIT` 使用一次性平台身份和随机客户，客户及资产/运营操作走真实 HTTP；历史整月遥测为 SQL 合成，显式冲刷与聚合刷新消除调度等待，不能当作硬件/部署验收。

已验证并修复：`SiteServiceImpl.saveOrUpdate` 将省略的 status 无条件置 1，编辑名称会意外启用停用站。现仅创建时缺省为 1，更新省略时保留原状态，显式传 1 才启用。回归覆盖停用编辑保持 0、显式启用，以及主线新站默认启用。修复前该例红验 `expected: <0> but was: <1>`。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 站点状态缺取值域校验（既有边界，复审源码核对） | `SiteSaveReq.status` 无 0/1 约束，`SiteServiceImpl.saveOrUpdate` 对显式状态原样赋值；本次只修省略状态意外启用，未扩展状态枚举规则 | 后续收口创建/更新状态为 0/1 并覆盖非法值；省略字段保留规则已有 HTTP 回归守护 |
| ~~建档、就绪与投运之间缺验收交接~~ **部分已还（2026-11-20 首站批次）** | 投运签认已落地：`POST /api/dashboard/site-readiness/signoffs`（V81 site_commissioning，append-only，simulation/field 双轨 + 64位配置指纹 + 证据引用 + PCS 计量语义枚举，field 要求 PCS=incremental）。指纹随站点/设备/产品/寄存器/费率/告警规则/渠道更新时间变化，前端就绪抽屉按模式分列并提示「配置已变化，待复核」。备份恢复与回退演练见 `docs/operations/platform-ops.md` 与 `deploy/verify-db-archive.ps1` | 残余：`DeviceWizard.vue` 仍显示“接入成功”（Key 签发失败不阻断）；签认是人工记录，不自动核验现场硬件证明；readiness 的 warn 级检查未收紧 |
| ~~普通工单处理人无法提交处理结果~~ **已还（首站批次）** | `WorkOrderService.transition` 按来源状态和动作校验。start/resolve 仅当前处理人可执行，管理员也须受派，更新同时校验 `assignee_id`。close/cancel/reopen 仅管理员。`WriteEndpointGuardTest` 收录 transition 的服务层授权例外，真实 HTTP 与并发集成测试覆盖该边界 | 派单和建单由管理员执行，独立调度角色按跨站协作需求评估 |
| ~~工单状态不强制恢复验收~~ **已还（2026-11-20 首站批次）** | close 升级为验收门：行锁串行化下要求验收说明、验收人 ≠ 末次 resolve 提交人；关联告警须同租户同站点、已 recovered 且遥测核验恢复（recover_reason=value，恢复时间不早于触发）。timeout/manual/合并恢复返回 409，须先 reopen，再安排返工或填写原因 cancel。open/processing 直接关闭已移除，closed 仅剩验收关闭与取消关单两路 | 残余：恢复遥测新鲜度阈值（如持续 N 分钟）与"验收人已读处理说明"未做；`SiteBusinessJourneyIT` 已覆盖 value 恢复主例 |
| ~~派单完整性与告警转单幂等~~ **部分已还（2026-11-20 首站批次）** | 处理人可见站点校验已补：创建指定处理人与改派均验 VisibleSitesProvider，越站 400「处理人无该站点权限」（冻结门 m00312：管理员可见 ≠ 处理人可见） | 残余：from-alert 转单仍不去重（active/recovered 重复转单各建新单）、启用/能力校验未做；同一告警防重转单需产品定规则 |
| ~~recovered 状态混合不同来源~~ **部分已还（2026-11-20 首站批次）** | 恢复来源已在验收门区分：value（遥测核验）才可验收关闭，timeout/manual/合并 409 且不可作为证据 | 残余：recovered 状态本身仍不区分来源，前端告警列表未展示恢复来源；展示层待产品排期 |
| ~~收益页展示及导出混淆成本与收益~~ **已还（2026-11-20 首站批次）** | `Report.vue` 套利/需量节省改用真实分项名；导出支持精确账期 `yyyy-MM`（年+月同传 400），文件名 `月账单-<month|year|全部>.xlsx` 与导出范围一致（`BillingExportMonthIT` 5 例回归） | 残余：`BillAdminTab.vue` 顶部"受理"提示按 BillingJobRecord.status 语义保留（HTTP 成功≠计费成功属实），月单已有正式单后重算 409 与版本递增提示相符，未再发现不实文案 |
| 月度交付缺客户确认和收付款入口（W2 已补状态机与收款登记，2026-11-20；首站批次已接通收款 UI） | 剩余缺口：客户侧确认/开票/对账单无独立 HTTP 入口（现有 confirm 由平台管理员在账单管理页发起）；发票号/发票时间为收款登记字段，无独立开票流程；月定时只处理上月，旧失败月需人工补算 | 产品定义客户确认与开票责任后补入口 |

策略 dry-run 与 PCS 电量/需量收益口径沿用第7、5站记录；本站不重复声称这些边界已闭环。

### AI 与策略走查（2026-11-17，第 7 站）

已验证并修复两处：① 策略下发（`PUT /api/devices/strategy`）版本号是「读最大值 +1」，并发下发撞 `UNIQUE(site_id, version_no)` 抛 `DuplicateKeyException`，落到全局兜底变成 500（6 并发实测 4 个 500）；现由 `DeviceStrategyController` 捕获转 409（事务在 Service 内已回滚，同站点仍至多一个 active）。② 单一电价（谷价=峰价）时 `AiForecastService.recommend` 返回「24 小时既充又放、套利 0」的计划，与 `resolveWindow` 旧 Javadoc 声称的「价差非正拒绝」相反；现按空态返回（空计划、套利 0），Javadoc 改为「推导不拒绝，是否出计划由调用方按价差判断」。由 `AiStrategyWalkthroughIT`（6 例：下发全量与旧版退位、未知模式/他租户设备/非管理员拒绝、6 并发下发、推荐按费率推导并按净负荷封顶、平价空建议、预测与洞察的站点/角色/数据边界）覆盖。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 策略生命周期只有「一步全量」对外 | HTTP 只暴露 `PUT /api/devices/strategy`（draft→canary 99→active 同事务）与两个读接口；`toCanary` / `activate` / `rollbackTo` 仅服务层与测试可调，灰度与回滚没有产品入口，评估作业里「canary 优先」目前只会被手工数据触发 | 做灰度/回滚页面前先补控制器与权限；在此之前文档不宣称支持灰度发布 |
| 「同站至多一个 active」靠代码而非约束 | `activate` 先把旧 active 置 retired 再置新 active，表上只有 `UNIQUE(site_id, version_no)`，没有 active 的部分唯一索引；经 HTTP 下发时版本冲突间接保护（本次已实测），但直接调服务层的并发 `activate` 理论上可能双 active（未复现） | 灰度/回滚上线前加部分唯一索引（`site_id WHERE status='active'`）并捕获冲突 |
| 版本号仍是读最大值 +1 | 现在败者返回 409 而非 500，但调用方须重试；`StrategyService.create` 未加锁 | 如并发下发有真实场景，改站点行锁或序列 |
| 执行引擎只做 dry-run | `energy.strategy.execute-enabled` 默认 false；开启后每 5 分钟只往 `device_command_log` 写 `result=dryRun`（站点每台 PCS 一条），不经协议层下发；用系统时区 `LocalDateTime.now().getHour()`；每条策略重复查 PCS 产品；跨租户遍历依赖行级插件在无会话上下文时旁路 | 真下发前补协议层、回执与时区口径（站点时区） |
| 四个模式里只有「标准套利」会产出动作 | `strategy_mode` 字典里 `DEMAND_PROTECTION` / `BACKUP_POWER` / `CHARGE_FIRST` 没有 chargeHours/dischargeHours：下发成功并显示为当前策略，但执行引擎按 `no-params` 跳过、离线评估也跳过 | 前端对无时段参数的模式提示「仅记录模式，暂不自动执行」，或补这些模式的执行语义 |
| 推荐的充放比例不读模式默认值 | `chargeDischargePct` 只读 active 策略 `params_json` 的 `chargePct/dischargePct`，而界面下发写入的只有 `mode/deviceId`，所以下发 `CHARGE_FIRST`（字典 chargePct=100）不影响推荐，推荐恒用 80/70 | 与执行引擎同口径合并字典默认值（`StrategyExecuteService.mergedParams`） |
| 预测口径 | 负荷 = 站点全部 meter 类设备按小时均值再求和（与第 5 站计费同样不区分进线/分表）；某表某小时无读数则该小时被低估；光伏无天气输入，历史不足退回理论钟形曲线；日型只分工作日/周末，不识别节假日 | 业务确认口径后再调；准确率接口 `forecast/accuracy` 可用来观察 |
| 洞察缓存 | `InsightService` 缓存是进程内 `ConcurrentHashMap<siteId, Insight>`，TTL 10 分钟但无容量上限/淘汰，多实例各自缓存；事实表走 `JdbcTemplate`，租户隔离靠控制器的站点可见校验 | 站点量大或多实例时换带上限的缓存 |
| 离线评估是估算 | `hourly-soc-v1`：不读遥测、不计倒送/自放电/SOC 保留/需量，金额按全站容量潜力口径，未按 `canaryPct` 折算；只用于策略相对排序 | 对外展示须注明「估算，非结算口径」（明细 `assumptions` 已写明） |

### 告警评估走查（2026-11-17，第 6 站）

已验证并修复：告警规则创建/更新（`AlertRuleService.create/update`）只校验站点可见，不校验 `deviceId`——可绑定他租户设备或不存在的设备并保存成功；评估按租户隔离，这类规则永远不会触发，只造成「已配置」的假象并让他租户设备 ID 的存在性可被探测。现要求设备属于当前租户、所属站点会话可见、且与规则站点一致（404 / 403 / 400）；alert 包不能依赖 device 包（`device→alert` 已存在，反向成环），故按表带 `tenant_id` 直查。由 `AlertWalkthroughIT`（独立租户 / 站点 / 设备，6 例：阈值触发+去重+确认+值回落恢复+再触发、静默与解除、停报超时恢复、非管理员只读、规则绑设备归属校验、停用规则级联恢复）覆盖。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 旧单体评估器已无生产调用 | `AlertEvaluator`（@Deprecated）与 `AlertDedupService.shouldSuppress/mergeOccurrence/recoverActive` 仅被自身和 `AlertDedupServiceTest` 引用；生产链路是 `ChainAlertEvaluator → ThresholdNode/DedupNode/NotifyNode`，去重走 `DedupNode`、恢复走 `recoverForRules` | 清理时连同对应单测一并删除，注释里「AlertEvaluator」的说法同步改 |
| 去重非原子 | `DedupNode` 先 `selectCount` 再由 `NotifyNode` insert，`alert_record` 无「同规则同设备仅一条未恢复」的唯一约束；单实例单线程冲刷下不会重复，多实例同时冲刷同一设备可能各插一条 | 上多实例前加部分唯一索引（`rule_id, device_id WHERE status IN ('active','ack')`）并让 insert 捕获冲突 |
| `occur_time` 是评估时刻 | `NotifyNode` 用 `LocalDateTime.now()`，不取帧时间；断网补传的老帧会得到「刚发生」的告警 | 补传场景有告警时间准确性要求时，事件携带帧时间 |
| ~~超时恢复整实体回写~~ **已还（横扩批次 v4.1 §4，登记销账 2026-11-21）**：`AlertTimeoutRecoveryJob` 现走 `LeaseLock` + `recoverTimeoutAtomic` 条件更新（仅 active/ack 置 recovered，带 recover_reason=timeout），不再整实体回写，与并发确认/恢复无交错窗口 | — | — |
| 静默粒度是规则 | `alert:silence:{ruleId}`：全局规则（不限设备）被静默即全部设备静默，没有按设备静默 | 值班提出按设备静默时再加 deviceId 维度 |

### VPP 虚拟电厂走查（2026-11-17，第 8 站）

已验证并修复：签约状态是自由字符串——create/update 接受任意值（如 "foo"）入库，DB 无 CHECK；结算入口只认 signed/terminated（409），调度补录入口此前不查状态，允许在无法结算的状态下继续补录。现 create/update 按白名单校验（仅 signed/terminated，400），调度补录入口同口径拦截（409），历史自由串数据由两条入口兜住。另修签约期间倒挂——startDate > endDate 静默入库，调度无有效日期，结算仅按月份校验，同月倒挂仍可结算；现创建/更新前 400 拒绝，服务层单边更新按新旧日期合并校验。由 `VppSigningContractIT`（随机独立租户/站点/用户，8 例）覆盖：非法状态创建/更新、同月倒挂创建/更新、单边更新、合法状态、历史异常状态拦截、HTTP 拒绝且不落库，以及签约→调度→首结→预览→更正→幂等重试→版本链→解约完整 HTTP 主线。初版核心用例曾回退修复红验，确认 4 例在未修复代码上失败。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 调度与结算依赖填报量 | 调度入口仅登记日期、削减功率和时长；结算按 Σ(reductionKw × hours) 算电量，未调用设备策略执行器或读取遥测核验履约 | 对接外部邀约、设备执行回执、基线负荷与实测电量后再宣称真实响应闭环 |
| 单价/金额口径按整月，不按天折算 | 结算容量补偿 = adjustableKw × 月单价，月中起约/解约、月中解约生效日均不折算；解约走「生效日前一天为最后有效日」，结算期间校验按整月边界（`settleMonth` 在 [startMonth, endMonth]） | 业务确认按月申报口径后再改；改前文档不宣称按天折算 |
| `monthDispatches` 全量拉取 Java 过滤 | 按 signingId 拉该签约全部调度后在内存按月过滤；单次调度时长 ≤24h 不限制记录条数，历史记录增长会增加查询与内存开销 | 改 SQL 按月过滤并保留 voided 过滤语义 |
| ~~correct 服务层不校验 reason 长度~~ **已还（2026-11-21）**：`VppSettlementService.correct` 在 planCorrection 后补 1..255 校验（与 terminate 同口径 400「reason 必须 1..255 字符」），内部调用/绕过 Bean Validation 的新入口不再撞 `correction_reason VARCHAR(255)` 变 500 | — | — |
| 普通签约编辑无锁，日期校验有并发窗口 | update 使用 selectById 快照做新旧日期合并校验；两个服务调用同时改不同日期端时，可各自校验通过后交错写出倒挂。HTTP PUT 必传双端日期，单边合并分支仅面向服务调用；普通编辑也未与结算/解约共享行锁 | 后续将普通编辑纳入签约行锁或乐观锁协议，并补并发交错用例 |
| 创建可直接指定 terminated，且无生效日 | create 仍兼容 `status=terminated`，DTO 不含 terminationEffectiveDate，会形成无生效日记录，调度与结算均返回 409；update 已拒绝显式设 terminated（须走 POST /terminate），也拒绝 terminated→signed | 业务确认是否保留历史导入兼容；普通创建可考虑只允许 signed |
| 已结算月份内解约无业务出口 | terminate 遇到生效月及以后存在 current 结算即 409；corrections 始终产生新的 current，不能解除该冲突。现有接口无法撤销整月账单或调整容量补偿，错误文案建议先更正后解约并不能使同月解约成功 | 产品明确撤单/解约重算流程后补业务入口；当前只支持没有冲突账单的生效日 |
| 调度 voided 行可见性 | 更正冲销仅置 voided=true，普通 list 不过滤 voided 行，前端如直接消费列表会显示已冲销调度 | 展示侧过滤或标注；金额计算已正确排除（Σ 非voided） |

### 遥测到计费与收益走查（2026-11-17，第 5 站）

已验证并修复：①月账单首次生成（月内缺日由 `BillMonthlyService` 补跑）此前总返回 422——`BillingJobService.runMonthlyBill` 把补跑引起的日账单指纹变化误判为并发竞态，强制升到第 2 轮，撞上第 1 轮已落库的月账单；账单其实已生成，调用方却收到失败。现仅在月内日账单已齐时才做执行前后指纹比对。由 `BillingWalkthroughIT`（独立租户 / 站点 / 电表，6 例）覆盖。②需量节省恒为 0——`TelemetryRevenueInputAssembler.demandWindow` 的基线 SQL 只取 `MAX(电表桶均值)`，LEFT JOIN 的 PCS 出力从未参与计算，有储能削峰时基线恒等于实际。现改为逐 15 分钟桶「电表读数 + 桶内放电出力 − 桶内充电出力」取最大；PCS 出力取 `dischargeKwh/chargeKwh` 逐拍增量（桶内电量 × 4 = kW），避开 activePower 正负号在模拟器（充正放负）与演示种子（放正充负）间的口径冲突。削峰量为负（充电压低基线）或无 PCS 出力时节省按 0。由 `DemandSaveBaselineIT`（独立 fixture，4 例：峰桶放电加回、无出力为 0、充电桶不反算、放电不在峰桶不虚报）覆盖。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| PCS `chargeKwh/dischargeKwh` 口径冲突 | 模拟器、`TelemetryRevenueInputAssembler.queryPcsEnergy` 与看板 `hourlySum` 都按「逐拍增量」直接 SUM；V14 物模型命名为「累计充/放电量」，V37 报表模板把 dischargeKwh 当累计表码做 DELTA。真实 PCS 若按物模型上报累计值，收益会被 SUM 虚高（与「宁可少计」方向相反）；需量节省的基线出力同源，也会随之虚高；现有模拟器与种子均为增量口径，测不出 | 需业务/协议确认上报口径后统一（物模型命名或聚合方式二选一）；确认前文档与笔记按「逐拍增量」前提表述 |
| 需量节省的电表口径假设 | 基线 =「没有储能时的负荷」隐含假设电表装在进线侧、读数不含储能出力（放电时表读数已被压低）；若电表装在储能下游或读站点总负荷，基线 = 实际，节省自然为 0（方向安全：宁可少计） | 电表安装位置需业务确认；同站多表相加问题见下行 |
| ~~站点多块电表全部相加~~ | 日账单按站点批准的总表或独立进线表出账，分表可留作监测。多表未配置或 SN 重复、无效时拒绝写单 | 配置及现场核对要求见站点交付手册，回归见 `BillingWalkthroughIT` |

### 设备接入到遥测落库走查（2026-11-17，第 4 站）

当前遥测冲刷器使用独立单线程调度器，不与账单共享调度池；`ThingModelService.publish` 在事务中核对产品存在，异常会回滚版本插入。这两项不再列为未偿还债。HTTP 主线的设备身份、通用帧校验、队列、缓存和落库按当前代码区分；普通 PostgreSQL 验证不等于 TimescaleDB / EMQX / Kafka 部署验收。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 物模型发布未接到设备版本绑定和 HTTP 摄入校验 | `device_instance` 仅关联 product_id，没有固定版本号；`TelemetryService.validateFrame` 只检查字段格式与整数位宽，不验证指标定义、单位、业务范围 | 接真实厂商前统一定义设备模型版本、兼容发布和按通道校验策略，不能把现有版本表描述为设备已锁定快照 |
| 设备产品引用只校验必填 | `DeviceInstanceService.create/update` 未检查产品存在或启用，迁移脚本也未建立到 product_template 的外键；本项为源码核对，未据此声称已复现全部后果 | 设备录入完整性改造时复用共享产品目录的有效性检查，覆盖不存在、禁用及软删产品 |
| 实时状态只有整键 TTL，没有字段级采集时间 | soc、activePower、temperature 任一指标会刷新同一 Redis Hash 的 TTL；持续上报一个指标可保留另一个较旧指标 | 页面需要逐指标新鲜度时记录采集时间并按字段判断，不能仅根据整键存活认定全部新鲜 |
| 看板 SOC 正常缓存缺失不回查数据库 | `DashboardQueryService.latestSoc` 仅在 Redis 查询抛异常时回退 DB；缓存正常但缺数直接返回 null，与现有注释的“缺数回退”不一致 | 明确面板缺数语义后决定补查或修订契约，并分别测试空值和 Redis 故障 |

### 权限与模块走查（2026-11-17，第 3 站）

已处理的读授权边界：无有效模块时可访问菜单路径为空；充电会话默认列表按可见站点过滤；软删设备历史按含删除行的租户内设备查询恢复站点守卫；设备 Key 元数据列表在 Service 内校验租户与站点。分别由 `MenuEmptyModuleCeilingIT` 与 `SiteReadAuthorizationIT` 验证，不代表全工程读授权已完成审计。

| 项 | 当前边界与影响 | 后续处理 |
|---|---|---|
| 按钮权限码尚未参与实际鉴权 | `StpInterfaceImpl` 可返回 `sys_menu.perm`，但后端无实际 `@SaCheckPermission` 注解，前端未消费 perms；F 节点配置不能约束现有操作。角色注解、模块门与站点范围仍独立生效 | 产品需要按钮级授权时先定义接口权限清单、角色默认值与菜单覆盖语义，再统一落地后端与前端 |
| 前端模块快照与菜单刷新不一致 | 登录 / initSession 写入 modules；BasicLayout 挂载仅刷新菜单。后台开通新模块后，前端旧快照可能继续拒绝。合法空菜单树也会回退静态菜单 | 增加统一会话权限刷新入口，并区分菜单树未加载与成功返回空树 |
| 过期模块 locked 菜单未应用完整的分配裁剪 | visibleMenuTree 单独从过期模块推导 lockedPaths，可能显示用户未分配的锁定入口；后端仍拒绝过期模块调用 | 菜单计算重构时复用平台 / 管理员 / 用户 / 角色裁剪，不仅取过期模块路径 |
| 租户自助激活尚无前端闭环 | status/activate 后端允许有效 dashboard 模块的本租户管理员；catalog 为平台门，现有 Licenses.vue 为 superOnly | 建设租户授权中心时一起评审目录规则、页面入口与开通后刷新；不直接放宽现有平台门 |
| 授权缓存事务竞窗与到期边界 | LicenseService 在事务提交前 invalidate；并发请求可能用旧提交值重填。缓存固定 TTL 默认 60 秒，也可能延后识别临近到期授权 | 按一致性要求评审提交后失效、并发回填保护与到期时间对 TTL 的约束；现有 60 秒最终一致性债仍适用 |

### 登录到会话走查批次（2026-11-17，第 2 站）
本批已修（不再算债）：登录线程 ThreadLocal 残留串显他租户白标（R179，fb657ff）；新建站点后同租户其他管理员会话不含新站点（25f8348）；登录限流仅按用户名可被恶意锁账号，改三层限流（c1b4e69）；充电曲线水位固定锚电表 activePower（fe950de）。

| 项 | 推迟理由 | 决策时点 |
|---|---|---|
| 登录限流第 3 层（账号全局 30 次/10 分钟）触发后，真用户换到陌生 IP 登录要等窗口过去（只放行 30 天内成功登录过的常用 IP） | 刻意不硬锁账号（硬锁会让攻击者随意锁人）；分布式爆破期间牺牲换 IP 的真用户可接受 | 出现真实投诉，或接入验证码 / 二次验证时 |
| 客户端 IP 只信 `X-Real-IP`（`common/support/ClientIp`，仅当直连对端为回环 / 内网地址）；若 nginx 前还有 Ingress / 负载均衡而未启用 `real_ip` 还原，全体用户共用一个 IP，会集体触发第 2 层（单 IP 20 次/60 秒） | 当前 compose / k8s 清单里 nginx 直接面向流量；是否多一层代理取决于部署 | 上 k8s Ingress 时必须配 `real_ip`，并验证 `LoginRateLimitIT` 思路的端到端表现 |
| ~~`OpLogAspect.resolveIp` 仍取 `X-Forwarded-For` 第一段~~ **已还（2026-11-21）**：改用 `ClientIp.resolve(request)`（只在直连对端为内网/回环时采信 `X-Real-IP`，否则用 remoteAddr），与登录限流同口径。**结论边界（门⑦修正）**：经可信 nginx 代理（覆盖 X-Real-IP）的路径下审计 IP 不再可逐请求伪造；但 ClientIp 信任所有内网/回环对端，内网客户端直连已发布后端端口仍可自带 X-Real-IP——彻底收口需后端端口访问限制或可信代理白名单 | 门⑦-3 | 部署面收口：后端 8082 仅容器网内可达（nginx 唯一入口）或引入可信代理白名单 |
| 无测试专门钉住「`TenantContextInterceptor` 不再排除匿名路径」这一注册变更（`TenantContextInterceptorTest` 在注册被改回去时仍会通过） | 行为有 `LoginThreadLocalHygieneTest` 兜底（`login` 全程不写 TenantContext）；注册变更是第二道保险 | 补一条走真实 MVC 的 IT（匿名请求后线程上下文为空）时 |
| 租户管理员的可见站点集合是登录时会话快照：建站已同步其他管理员会话（25f8348），但删站点不同步（多余 ID 无害，访问时站点不存在）；其他会引起集合变化的路径（改角色、解绑等）走踢下线，未逐一核对 | 当前仅建站会让集合「变大且用户无感知」，其余路径靠重登收敛 | 新增会改变租户全站点集合的操作（如迁站）时一并同步 |
| 未加 5xx 率告警（`deploy/monitoring/alerts.yml`）；`IdempotencyFilter` 不覆盖 multipart / 表单 / >1MB，且在 Sa-Token 之前（已登出 token 10 分钟内可能拿到自己先前的缓存响应），无「同键换用户」用例 | `ResultStatusAdvice`（1e95bbf）与 `IdempotencyFilter`（a9ae49d）刚落地，监控与边角用例待接 | 接入监控栈 / 有写接口需要 multipart 幂等时 |

### 日志诊断（logdiag）复审批次（2026-11-18，门④⑥⑦全放行后的 follow-up 清单）

> 门④（codex/gpt-6.1-sol 代跑，claude-sonnet 5h 窗口满）0 blocker / 0 major / 1 minor；
> 门⑥（group/review-cheap）0/0/5；门⑦（group/review）0/0/5。全部 minor 转 follow-up。
> 凭证：/d/Temp/claude/gate4-logdiag-review-final2.log、gate6-logdiag-review-final.log、gate7-logdiag-review-final.log。

| 项 | 来源 | 后续处理 |
|---|---|---|
| 旧格式日志（yyyy-MM-dd HH:mm:ss.SSS，升级前生成）不被扫描器识别，静默忽略且不计入 malformedHeaders | 门④-1 | 升级部署后首次诊断前轮换/清理旧日志，或补旧格式头识别并提示扫描不完整 |
| ~~`disabledByDefault` 未直接验证 `LogDiagProperties.enabled` 字段默认值为 false~~ **已还（2026-11-21）**：测试补 `assertThat(new LogDiagProperties().isEnabled()).isFalse()` | 门⑥-1 | — |
| `OpLogAspectLoggingTest` 三个用例 try 内 close 后 finally 重复 close，隐式依赖 close() 幂等 | 门⑥-2 | 重构成单点 close 或断言幂等 |
| ~~权限负向仅覆盖 GET /tools；/diagnose、/egress/send 的非超管 403 无 HTTP 层用例~~ **部分已还（2026-11-21）**：`LogDiagAccessIT` 补 `diagnoseAndEgressRejectPlainUser`（POST /diagnose 与 /egress/send 普通 403）。剩余：USER_ID=9350 测试用户无 @AfterEach 清理（setUp 先删后建幂等，无跨用例污染，升级为独立随机 ID 时一并做） | 门⑥-3 | 测试用户清理残余 |
| egress 总闸关闭（egress-enabled=false）时 503 分支无直测 | 门⑦-2 | POST 403 已补（2026-11-21，见门⑥-3）；503 分支仍无直测 |
| `boundContent` 把测试占位符 `{{SECRET_` 语义固化进生产代码（截断回退保护） | 门⑦-3 | 可选清理：把截断回退改为纯码点扫描，去掉测试字面量特判 |
| ~~docker-compose 未透传 `ENERGY_LOGDIAG_*` 环境变量进容器（仅新增 LOG_PATH）~~ **已还（2026-11-21）**：compose energy-admin environment 补 4 变量透传，`.env.example` 补注释段 | 门⑦-4 | — |
| ~~文档"统一事件入口"表漏列 `http.request.chain.failed`、`req.business.failed/rejected`、`req.client.aborted`~~ **已还（2026-11-21）**：PRODUCTION-LOGGING.md 表已补三行 | 门⑦-5 | — |
| webhook 强制 https / DNS pinning（共享 OutboundUrlGuard，与告警渠道 webhook 共守卫，不宜单侧收紧） | 门⑦不受理项 | 告警渠道与诊断出口统一评估时一并处理 |

### 架构自主改进批复审 follow-up（2026-11-21，门④⑥放行后的 minor 转清）

> 门④修复轮（codex/gpt-6.1-sol）0/0/0；门⑥（codex/gpt-6.1-sol，与实现方 Claude 异源）pass 0B/1M/3m——
> major（correct 负向测试）当日已补 `VppSettlementServiceTest.should_validateReasonAtServiceLayer_when_correctCalled`（8/8 绿），
> 以下 minor 按「放行=无 blocker 且 major≤2」转 follow-up。
> 凭证：/d/Temp/claude/arch-gate4b.log、arch-gate6.log。

| 项 | 来源 | 后续处理 |
|---|---|---|
| LogDiag yml 配置绑定默认值未锁定（Java 字段默认 false 已断言，但未测"未设环境变量时绑定为 false / 显式设 true 时为 true"） | 架构批门⑥-1 | Spring Boot 配置绑定测试（@SpringBootTest 切最小上下文或 context-runner）补两例 |
| OpLogAspect 改 ClientIp 委托后缺审计链路接线验证（ClientIp 单测已覆盖解析规则，但无"伪造 XFF 被忽略 / 内网对端 X-Real-IP 被采信"的切面级用例） | 架构批门⑥-2 | 切面测试：构造请求上下文捕获 sys_operation_log，断言 IP 口径 |
| install-backup-task.ps1 可执行分支无自动化（注册/更新/失败分支与含空格路径参数） | 架构批门⑥-3 | mock 层验证三分支 + Windows 留存一次真实安装、重复安装与备份冒烟（部署决策时做） |
| 部署验证项（UT/IT 不可替代）：compose 变量展开与 redis 带认证 healthcheck、EMQX 回调 8082 可达性、logdiag 四变量透传后应用配置解析 | 架构批门⑥-4 | 首次真实容器联调时逐项核（与 :172 剩余"容器联调"合并执行） |
| 备份计划任务默认 SYSTEM 超出所需权限（备份只需读 PG + 写备份目录）；PGPASSWORD 系统级环境变量扩大凭据暴露面 | 架构批门⑦-2 | 部署时优先 -TaskUser LocalService + 备份目录写 ACL + PG 只读备份角色；SYSTEM 保留为明确说明的部署选择 |
| emqx 端口修正缺现存环境迁移说明（自定义 8080 监听的已部署环境直接更新挂载配置会使两条回调失效；Dashboard 手工创建的认证器不随仓库文件更新） | 架构批门⑦-3 | 运维手册（platform-ops.md）补"同步检查后端实际监听端口、两条回调 URL、配置加载方式、设备认证冒烟"步骤 |

### 横向扩展批次方案评审（2026-11-20，门②四轮后的兜底处置）

> 门②（方案评审，模型 magpie/group/plan，跨家族）四轮全 fail：v1 3B/4M/2m → v2 2B/8M → v3 2B/12M →
> v4 1B/8M/2m。日志：/d/Temp/claude/gate2-hscale-review{,2,3,4}.log。
> 用户 2026-11-20 拍板（AskUserQuestion 真实回答）：四轮兜底=「转 TECH-DEBT 直接开写（推荐）」——
> v4 可修项并入 ③ 编码基线，下表残余项连同验收标准记档，不再送门②。
> 分拣原则：凡静态评审指出的**可执行修正**（谓词、列、迁移收敛、部署清单）并入编码；
> 只剩**理论交错窗口**且后果=状态抖动/重复投递（at-least-once 已声明）、无资损方向的，按残余记档。

**并入 ③ 编码基线的修正（v4→v4.1，实现时落实）**：

| # | 修正 | 落点 |
|---|---|---|
| F1 | V77 清扫谓词补有效租约豁免：`AND (claimed_until IS NULL OR claimed_until < now())`——不清第 20 次合法认领的在途行 | OutboxRelay 清扫 SQL |
| F2 | V77 发前续租同时校验 token 与租约未过期（`AND claimed_until > now()`），过期持有者续租 0 行即停 | OutboxRelay 续租 SQL |
| F3 | V74 冲突分支终止条件钉死：ON CONFLICT 0 行→回查**恰一次**，回查空或已 recovered=他实例已建+已恢复→只记日志终止，**绝不沿用任何创建侧副作用**（SSE/webhook/计数） | NotifyNode |
| F4 | 生产迁移收敛：CREATE UNIQUE INDEX 前 `DROP INDEX IF EXISTS`（清 CONCURRENTLY 失败残留的 INVALID 同名索引）+ `CREATE UNIQUE INDEX IF NOT EXISTS`；手册明确 Flyway 与手工索引**不并存**（生产禁扫 classpath 迁移或先删 V74/V75 再手工） | §9 手册 + V74/V75 SQL |
| F5 | 双实例放行清单补 MQTT 层：两实例实际订阅 client-id 必须唯一（`mqtt.client-id-suffix` 逐实例配置，默认空=单实例）；bus client-id 唯一不覆盖 MQTT 通道 | docs/operations/HORIZONTAL-SCALE.md + 启动自检 |
| F6 | 模拟器 MQTT 模式（mqttPublish=true 经真实 topic 回环）列入双实例**不放行**范围：模拟器自发帧被入站链标 mqtt 来源，跨实例会自写 600s 让位标记；单实例+HTTP 直发模式不受影响 | §7 部署清单 + 让位 IT 用 HTTP 路径验证 |
| F7 | §8 验收分层化：结算前已落库遥测 / 已持久化告警 / 已确认 Kafka 事件 / 目标 HTTP 收件分别给通过标准；webhook 组切换须**订阅就绪（assignment 回调）后**才置 latest 起点切流；「告警不丢、重复≤2」改为按层断言 | §8 + OutboxRelay/AlertWebhook IT |
| F8 | 文档口径两处：DedupNode 实际口径=ruleId 非空才查、deviceId 为 null 时省略设备谓词（仍按整条规则抑制）；缓存陈旧上界以**最后一次陈旧回填**为 TTL 起点，不承诺提交后墙钟上界 | §1 V74 注记 + §5 表注 |

**残余项（记档，随批次交付声明）**：

| 项 | 边界与影响 | 验收标准（何时必须回来修） |
|---|---|---|
| READ COMMITTED 下扫描器互抢的语句快照竞态（V75 结算 / 停报恢复跨表窗口） | A 的结算/恢复 UPDATE 取快照后等行锁，B 提交新帧/新恢复，A 仍按旧快照写完；后果=会话被切碎一帧间隙、告警状态一次抖动，无资损方向；扫描侧 `pg_advisory_xact_lock(device_id)` 已并入编码把窗口压到帧级交错 | 单实例部署窗口=0；双实例下出现「充电会话 <60s 碎片」或「已恢复告警被反复恢复」类工单时，升级对应 UPDATE 的快照隔离（SELECT … FOR UPDATE 复验或 SERIALIZABLE） |
| V77 暂停后旧持有者仍可发送（token 未换时续租/写回可成功） | 线程暂停超 30s 后恢复仍发送一次；Kafka at-least-once 兜底，消费侧幂等（列表刷新） | 下游出现对重复工单事件敏感的消费方（如对外回调计费）时，改发送前 SELECT FOR UPDATE 复验租约 |
| 模拟器 MQTT 回环自让位（单实例） | 模拟器 mqttPublish 模式自发帧回来被标 mqtt 来源→给自己写 600s 让位→模拟数据断流；仅 dev/演示环境 | dev 环境启用 mqttPublish 且模拟数据断流时，给模拟器发布帧加来源标记（payload 前缀或专用 topic） |
| 设备级全序列化（开单/结算/遥测提交共享边界） | 门②要求的方向=SERIALIZABLE 或设备级 advisory lock 包住读窗+读数+费用输入；本批以「结算证据原子复验+扫描器 advisory lock」达到业务等价，未做全序列化 | 出现跨日结算金额争议（end_kwh 读取与新帧交错）时，把 finish() 整体搬进设备级 advisory lock 事务 |
| 策略评估指纹唯一性（「查最近一次→插入」非原子） | 多实例下输入变化后的首次评估各实例各落一条重复行（输入未变的后续运行按指纹跳过）；单实例零影响 | 双实例部署且策略评估历史出现重复行时，给评估插入加唯一索引或前置 LeaseLock（与 alert-timeout 同口径） |

> 以上残余在 docs/operations/HORIZONTAL-SCALE.md 部署文档「残余限制」节同步登记。

**2026-11-25 收口批次**（用户授权"补齐前三项"含并发改造，5 处逐一收口，均有并发回归测试 + 部署门禁守护；上表保留作为历史根因记录）：

| 项 | 收口做法 | 验证 |
|---|---|---|
| 结算/恢复语句快照窗口（368 行） | `ChargeSettlementSnapshotIT` 实证旧实现等锁期间提交新帧会误结算（updated=1，**有资损方向**）；改拿行锁后独立连接新快照复查最近帧，看到新帧即跳过；异常保守跳过 | `ChargeSettlementSnapshotIT`（旧逻辑反证 updated=1 → 新逻辑 skipped）、`ChargeSessionRaceIT` 5/5 |
| V77 旧持有者发送（369 行） | 续租窗口 30s→60s + 发送前 `assertLeaseValid`（令牌+租约+未发布）原子复验 | `WorkOrderOutboxRelayTest` 4/4（含复验失败跳过用例）、`OutboxRelayIT` |
| 模拟器回环自让位（370 行） | 发布帧带 `_src=sim`，入站据此走 `reportFromSimulator` 源 | `TelemetryInboundHandlerTest` 5/5（正反双例） |
| 设备级全序列化（371 行） | 与结算共享边界：结算在 advisory lock 事务内 + 独立连接证据复验达到业务等价；未做全局 SERIALIZABLE（代价远超残余风险），按帧真实时间逐单复核的口径保留 | 同上快照 IT + Race IT |
| 策略指纹唯一性（372 行） | V88 `input_fingerprint` 列 + 部分唯一索引 + `insertIdempotent(ON CONFLICT DO NOTHING)` | `StrategyFingerprintRaceIT` 双线程 barrier 验证恰一条落库 |

> 收口机制由 `scripts/check-deploy-config.py` 第 9 节始终校验（与是否启用集群无关），防止代码回退复活竞态。

### 横向扩展批次门④⑥⑦复审结果（2026-11-20）

> 三门全部 pass（无 blocker），major 转修正或 follow-up。日志：/d/Temp/claude/gate{4,6,7}-hscale-review.log。
> 门④（代码复审，claude/claude-sonnet-5-5）pass 0B/2M/6m；门⑥（测试复审，group/review-cheap）pass 0B/2M/5m；门⑦（交付复审，group/review）pass 0B/1M/4m。

**两个 major 已当场修复（复审定性：本批引入的回归，违背「不新增债」目标）**：

| # | 问题 | 修复 |
|---|---|---|
| M1（④⑦共报） | `WorkOrderService.recordEvent` 用 `Map.of` 构造 outbox 载荷，siteId/tenantId 为 null 时 NPE 回滚业务事务（旧 publisher 用 HashMap 容忍 null；V77 site_id 本就允许 NULL） | 改 HashMap 显式 put（backend/src/main/java/com/energy/workorder/WorkOrderService.java:271-279） |
| M2（④） | `NotifyNode` 总线开启后删了直连回退——`publisher.publish` 失败（Kafka 抖动）只记 error，urgent 告警站外通知静默丢失 | publish 失败回退本实例直连 SSE+webhook（backend/src/main/java/com/energy/alert/lf/NotifyNode.java:87-100；本实例是唯一创建者不构成重复，极端双发与 at-least-once 同口径） |

**横向扩展复审跟进清单**

| # | 来源 | 项 | 状态或触发条件 |
|---|---|---|---|
| FU1 | ⑥major | CacheGeneration 代际比较与防陈旧回填缺少覆盖 | 已补 `CacheGenerationTest`，验证旧快照拒绝、新快照回填及失效与回填互斥 |
| FU2 | ⑥major | OutboxRelay 编排层无测试（含续租失败放弃发送） | 已补 `WorkOrderOutboxRelayTest`，验证认领提交、续租、Kafka 确认、令牌写回与失败退避。`OutboxRelayIT` 继续实测 PostgreSQL 状态转换 |
| FU3 | ④minor | ClusterSignals.evict 的同步监听器异常可中断提交回调 | 已捕获本地失效发布异常。`ClusterSignalsIT` 验证后续提交回调和远端失效仍可执行 |
| FU4 | ④minor | 驱逐信号突发静默丢弃（发送队列 32 AbortPolicy/接收 64 DiscardPolicy 仅 debug 日志），批量导入后他实例缓存靠 TTL（5min）收敛 | 批量导入设备/规则常态化时改 (cache,key) 合并或溢出全清信号 |
| FU5 | ④minor | 集群 `@EventListener` 方法包私有，增加代理接入难度 | 7 个集群事件监听方法已改为 `public` |
| FU6 | ④minor | TelemetryBuffer.resolveDevice/DeviceProtocolCache 满额改不写入——新 SN 每帧查库（旧实现先放再清过期） | 遥测高吞吐场景缓存命中率下降时改最旧淘汰 |
| FU7 | ④minor+⑦minor | outbox 已发布行无清理任务（bus 关闭每事件留一行死行单调增长）；replay(id) 无调用入口（人工只能 SQL）——独立复审（2026-11-20）复核确认：全代码库无该表 DELETE、replay 仅 IT 调用 | 表超 10 万行或需要人工重放时补保留期清理+管理入口 |
| FU8 | ④minor | 横向扩展的故障事件缺少日志诊断规则 | `LogDiagService` 新增 13 个静态诊断键。原本为 `DEBUG` 的事件在日志捕获该级别时可诊断 |
| FU9 | ⑦minor | HORIZONTAL-SCALE.md 升级步骤缺 F4 的「Flyway 与手工索引不并存」警示 | ✅ 已修复（2026-11-20）：升级步骤 4 已补警示句 |
| FU10 | ⑦minor | 策略评估指纹唯一性残余未按体例入 TECH-DEBT 账本（仅 PLAN #12 与代码注释提及） | ✅ 已修复（2026-11-20）：并入上方残余表（「策略评估指纹唯一性」行） |
| FU11 | ⑦minor | V74 头部注释「合并进保留行」与实际行为（仅置 recovered 不合并字段）不符 | ✅ 已修复（2026-11-20）：头注释改为「其余置 recovered（dedup-merge）；不合并字段、零物理删除」 |
| FU12 | ⑥minor | V74 测试夹具无法区分状态、确认时间和 ID 的优先级 | `HorizontalScaleMigrationIT` 补充较大 ID 的确认行、缺失确认时间和等时决胜用例 |
| FU13 | ⑥minor | 集群信号回音验证缺少最后一次发布后的确认 | `ClusterSignalsIT` 通过同通道有序哨兵确认两个实例都跳过自己的信号 |
| FU14 | ⑥minor | 告警用例遗留产品模板，充电用例依赖共享定价 | 告警按夹具 ID 清理产品模板。充电用例创建独立站点与定价，并按各自 ID 清理 |
| FU15 | ⑦minor | webhook 共享组名跨环境复用同一 Kafka 时互相瓜分消息（预发+生产共用集群场景） | 多环境共用 Kafka 时给组名加环境后缀 |

### 横向扩展复审补强（2026-11-20）

本轮处理 FU1、FU2、FU3、FU5、FU8、FU12、FU13 和 FU14。同步事件分发仍可能因监听器异常而提前结束。本地发布边界捕获异常后，Redis 广播和后续事务提交回调可继续执行。

- `mvn -B verify` 通过。479 项单测中 1 项按既有平台条件跳过，258 项集成测试全部通过。真实 Kafka 扇出测试通过 2 项。
- 代码复审通过。根据意见更新诊断建议，随后定向复跑 21 项单测和 4 项 Redis 集成测试。单测 1 项按既有平台条件跳过，其余通过。
- 在隔离 JVM 中分别去掉代际比较和回填互斥，两个缓存回归用例均能检出对应故障。
- 门⑥测试复审通过，无 blocker 或 major。常用复审路由未返回完整结论，改由独立的 Claude Sonnet 会话复核。两项 minor 记录为测试补充点。中继的确认超时、令牌失效写回和线程中断可加强覆盖。Redis 哨兵使用当前消息格式，变更协议时需同步更新夹具。

### 业务闭环补全批（2026-11-20，W1~W5）

本批在无物理设备的环境下补齐月单确认与收款台账、租户通知渠道、MQTT 命令回执，并为实测 VPP 结算标记预留数据字段。

| 项目 | 实现 | 验证 |
|---|---|---|
| 通知渠道 | V78 保留既有 Webhook，增加企业微信、钉钉、飞书和邮件配置。钉钉支持加签，飞书支持无签名机器人。`EmailSender` 预留 SMTP，默认实现如实返回未接线 | `AlertChannelTypeIT` 5 例、`V78MigrationIT` 1 例、`AlertChannelSenderTest` 6 例。HTTP 发包在本机验证 |
| 账单确认与收款 | V79 新增 `bill_payment`。月单按 `generated → confirmed → paid` 更新。单据行锁串行化收款、汇总与状态变更，非空流水号同账单唯一。原登记人当日可删除未登记发票号的流水，系统按余款重算状态。入口为 `/api/billing/monthly/{id}/confirm` 和其 `/payments` 子路径 | `BillPaymentIT` 7 例，覆盖并发收款、重复流水、状态与删除限制 |
| 命令回执 | `MQTT_COMMAND_ACK_ENABLED` 默认关闭。启用后，平台订阅 `energy/+/command/ack`，设备 ACL 限自身 SN。`CommandResponder` 与独立 Paho 模拟代理可在隔离 broker 上以指定模拟 SN 联调，`prod` profile 禁用代理 | 本机 MQTT broker 上 `SimulatorCommandBrokerIT` 观察到实际下发、回执、`success` 与 `ack_time`。`EmqxAuthServiceTest` 验证授权回调边界 |
| VPP 结算来源 | V80 增加 `baseline_source`。存量与首结记录 `reported`，更正继承原单，预留 `metered` 值 | `VppSigningContractIT` 验证来源标记随首结与更正保留 |
| 操作说明 | 横向扩展手册补通道开关与权限，业务交接手册和桌面走查补月单确认、通知、回执及 VPP 来源 | [部署手册](docs/operations/HORIZONTAL-SCALE.md)、[业务交接](docs/walkthrough/SITE-BUSINESS-WALKTHROUGH.md) |

**后续对接**

- 邮件接入时注册业务 `EmailSender` 实现并将其设为主实现。真实机器人和 SMTP 由部署环境验证。
- 使用实际设备前，在目标 EMQX 验证平台订阅、设备自身 SN 发布与设备端回执字段。模拟回执用来验证传输和状态机。
- 收款登记和渠道类型配置当前由 API 提供。到账与开票凭据由外部系统产生，台账登记流水号和发票号。
- VPP 实测结算需对接调度、设备回执和计量数据，再建立 `metered` 基线算法。

**门④第 1 轮打回与修复（2026-11-20）**：
门④第 1 轮 fail（1 blocker + 6 major），全部修复后第 2 轮复审：
- blocker：AlertChannelService 构造器注入 Map<String,ChannelSender> 被 Spring 按 bean 名解析（非注册表映射），senders.get("webhook") 全 null，存量 webhook 渠道升级即失效。修复：改注入 List<ChannelSender> 服务内自建映射（AlertChannelSenderTest.serviceResolvesAllFiveTypesFromSenderList 锁定）。
- major1：钉钉加签多参数 URI 构造器把已编码 % 再转义（%3D→%253D 必现，errcode 310000）。修复：URI.create 字符串拼接（dingtalkSignIsEncodedExactlyOnce 锁定）。
- major2：WebhookChannelSender 丢结构化字段。修复：ChannelSender.send 加 fields 参数，payload 恢复旧字段集。
- major3：dispatch 同步 HTTP 阻塞告警触发线程（5s×N 渠道）。修复：专用单线程 daemon 池 alert-channel-dispatch + @PreDestroy。
- major4/5：LoggingEmailSender 恒 true 误报成功 + EmailChannelSender 注入具体类不可替换。修复：占位恒 false + isOperational()；注入改接口。
- major6：SimulatorCommandProxy 只判 respond-commands、重连丢订阅。修复：双开关第二道门 + connectComplete 重订阅 + 启用 WARN。
- 同批 minor：AlertChannelVO.maskUrl（IM webhook url 即凭据不回显「已配置」）；V78 头注释订正；Registry 删 channelSenders Map bean 防双注册；LoggingEmailSender 日志不落收件人地址（PII）。
- AlertWalkthroughIT 全量套件失败根因：共享 Redis DB15 上 5min 周期后台任务先持 4min LeaseLock，测试直调被静默跳过。修复：测试直调前 delete 租约 key（单跑 6/6 复验）。
- 门⑥ 2 major 顺手补强：V78MigrationIT（一次性库迁 V77→真实 V78 脚本，存量行 UPDATE 回填 webhook 迁移级锁定）；BillPaymentIT.concurrentFinalPaymentsConvergeUnderRowLock（双线程各 30.00 并发登记，行锁收敛恰好一次 confirmed→paid）。

**门④第 2 轮打回（修复自引回归）与第 3 轮仲裁（2026-11-20）**：
第 2 轮 fail（3 major，均为第 1 轮修复自身引入）：①dispatch Map.of 构造 fields 遇 null NPE；②WebhookChannelSender sendAsync 恒 ok=true（test() 假阳性 + metrics 双计数）；③SimulatorCommandProxy 在 Paho CommsCallback 回调线程同步 publish/subscribe 自死锁。全部修复：①LinkedHashMap 容忍 null；②改同步 send + 指标只在 dispatch 记一次；③callbackExecutor 独立线程承接回调线程内的 MQTT 操作。门④预算 2 轮已用尽，第 3 轮为升级仲裁轮（处置理由：3 个 major 是机械回归非设计缺陷）——**pass（0 blocker/2 major/6 minor）**。
- R3 要求给响应体读取设置整体时限。通知 HTTP 渠道沿用日志诊断回执的限额能力，使用 `BoundedHttpResponse` 限制整次请求 5 秒和响应体 8 KiB。通知分发队列容量 256，拒收时计数。日志记录状态或异常类型，避免记录对端响应正文。
- R3 要求锁定兼容性回归。新增空告警字段分发测试、本地 HTTP 载荷及非 2xx 响应测试。真实 MQTT 往返验证补齐回调转发的接线证据。
- 门⑦首轮（0 blocker、4 major、7 minor）提出 Webhook 兼容性、回执订阅与验证口径问题。复审第二轮通过（0 blocker、0 major、7 minor），之后给 MQTT 回执订阅加默认关闭开关，并补本机 broker 验证。
- 剩余事项包括模拟代理停止过程的回调竞态、IM 目标掩码导致的编辑时地址重填、以及 `bill_payment.bill_monthly_id` 缺外键。现有收款服务在月单行锁内写入，维护该数据时须保留账单与收款关联。

**最终验证**

冻结源码执行 `mvn verify` 成功，单测 489 通过、1 项符号链接用例按平台权限跳过，集成测试 272 通过。其中本机 MQTT 回执 1 例、真实 Kafka 消费组 2 例均执行通过。复跑使用与本地 Redis 匹配的鉴权配置，MQTT 测试上下文由 Spring 在套件结束时清理，修复了后续登录用例复用已关闭 Redis 连接的问题。桌面走查第 6、11、14、15、20 站已同步更新，Edge 验证了目录和站内跳转。

### 全链路走查遗留批（2026-11-21，7 方向并行走查后明确延期/待决策项）

本轮 7 方向走查（前端契约/移动端契约/IoT→告警链/资金链/业务域/数据库一致性/部署链）共核对 234 端点、55 张在役表、80 迁移文件、7 编排服务。P0/P1 修复见「本期已还」前两行；以下为**有意延期**（接 UI 属产品决策或体量过大，不当疏漏挂账）：

| 债 | 现状与证据 | 延期理由 |
|---|---|---|
| 8 个后端死端点（无任何 UI 消费） | `DELETE /api/carbon/factors/{id}`、`DELETE /api/oneline/{id}`、`GET /api/devices/{id}/lifecycle-summary`、`POST /api/licenses/grant`、`PUT /api/white-label`（平台自更新）、`GET /api/tariff/schemes/{id}`、`GET /api/devices/products/{id}`、`GET /api/devices/products/{productId}/thing-model/latest`——前端 api 层部分有封装零调用，后两者连封装都没有 | 「接 UI 或删端点」是产品决策；端点契约已实现且有测试，删除是破坏性动作。统一挂账待 UI 迭代批次按需接入 |
| VPP 看板自助管理入口缺失 | `GET/POST/DELETE /api/dashboards` 三端点零消费（DashboardConfigController.java:31-68），Designer.vue 在 configId 缺失时仅提示种子缺失 | 看板行靠 V31 种子；多看板管理属产品功能 |
| 移动端模块裁剪语义对齐 | 登录响应 modules/permissions 不消费（mobile/src/stores/user.ts:20-25），被裁剪模块页面只显示页内错误；与 Web 菜单裁剪语义不对齐 | 修复需移动端 tab 动态化/路由裁剪，属 UI 迭代；403 有兜底不误操作 |
| 设备生命周期事件与 fault 状态有定义无触发 | ACTIVATE/BIND/UNBIND/OFFLINE 4 类事件全库无发布方（DeviceLifecycleService.addEvent 仅 REGISTER/SCRAP 两处调用）；status=fault 无生产者但前端 StatusTag 渲染「故障」标签；普通删除不吊销 Key 不留痕（软删后 Key 经 @TableLogic 自然失效，非安全洞） | 状态机补触发方需业务规则定义（何时判 fault 等）；离线判定现有 offline 扫描承担 |
| 告警→工单无自动建单 | 唯一通路是手动转单（POST /work-orders/from-alert）；WorkOrderEventConsumer 不订阅 energy.alert | 自动派单规则属产品功能；手动通路闭环已验证 |
| 告警静默仅存 Redis fail-open | AlertSilenceService 纯 Redis TTL，无 DB 兜底表；Redis 重启静默全丢、故障期间静默失效照常告警 | 静默是辅助运营手段，DB 兜底待优先级评估 |
| Modbus/IEC104 设备无命令回执语义 | DeviceCommandService javadoc 自述仅 MQTT JSON 设备有 ACK 闭环；两类协议下发恒 ACK_TIMEOUT | 协议层回执建模需扩展 codec 契约 |
| bill_item 明细除 demand 项外只写不读 | DemandService.loadRows（第二批修复）已 LEFT JOIN 消费 demand 明细（maxDemandKw）；其余 item_type（energy 等）仍无查询方/导出消费 | demand 项已闭环；其余留痕待展示需求 |
| ~~账期锁（billing_period）永久空开~~ | 管理员可对确认或结清的月单封账。核对日单范围、计量和金额后锁定自然月，封账与账单写入共用站点事务锁 | 历史账单对账不一致时须经财务更正 |
| 收益构成 demandSaveKwh 语义命名已修，需量节省口径仍待业务签字 | TelemetryRevenueInput 各输入项口径注释均声明「待业务签字确认」 | 签字是业务流程非代码问题 |
| 套利跨天 TOU 时段 API 无法配置 | TariffSchemeService.validateTouPeriod 强制 start<end（338-341），而引擎与种子支持 wrap；API 配置 22:00-06:00 需拆两段+23:59:59 收口留 1 秒 0 元缺口 | 表单校验放宽需前端联改；引擎侧已兼容 |
| VppDispatch 列表返回 voided 行前端不过滤 / VppSettlement.baselineSource 前端未透出 | TECH-DEBT 第 8 站已登记 voided；V80 baselineSource 仅存 DB 未透 TS 接口 | 展示债，随 VPP 页面迭代接入 |
| 数据库小漂移 | V31/V32 setval 注释与实现相反；V51/V53 残留 flyway.target=47 过时说明；V61/V76 缺号；V20 F 权限种子后端零 @SaCheckPermission（按钮权限全量死配置，TECH-DEBT:281 已登记） | 均为注释/历史缺号/预留权限点，无运行时影响 |
| 移动端小项 | getLifecycleEvents 死封装；非 H5 端 BASE_URL 默认 localhost（构建时必须注入 VITE_API_BASE_URL）；/auth/me 注释漂移 | 预留 API/部署前置项 |
| logdiag 4 端点无 UI | LogDiagController 面向运维 HTTP 工具 API，文档化设计如此 | 非断裂，设计取舍 |

### 第二轮走查遗留批（2026-11-21，6 方向换角度深挖后明确延期项）

P0/P1 已修见「本期已还」第三行；以下为第二轮新发现的**有意延期**项（均已 file:line 实证）：

| 债 | 现状与证据 | 延期理由 |
|---|---|---|
| VPP 更正管道无 UI 入口（预览/提交零调用方） | previewCorrection/submitCorrection 仅 API 层封装；响应契约已对齐（V-1 修复），待 UI 迭代一并接入 | 接 UI 属产品迭代 |
| 工单 outbox parked 行无重放入口 | WorkOrderOutboxMapper.replay() 全仓零调用；parked 计数不进 BusinessMetrics，仅 log.warn | 需要一个 admin 重放端点 + 指标，属运维工具迭代 |
| 告警转工单不携带级别 | Center.vue createFromAlert 不传 priority；urgent 告警转出 normal 工单；API/后端均已支持 {title,priority} | 一条 level→priority 映射属产品口径，待确认后接入 |
| 策略离线评估报告无消费方 | GET /api/devices/{id}/strategy/evaluations 前端零消费（canary 决策最后一环无人看） | 随策略面板 UI 迭代接入 |
| 虚拟点位公式引用无存在性校验 | ComputedPointService 只做语法校验；错引 metric/引用虚拟点位 → 恒 null 无提示（与告警 metric 修法同族） | 需与物模型/遥测指标空间打通，随 compute 域迭代 |
| carbon 光伏日量多逆变器取 MAX 非 Σ | CarbonService dailySiteSeries("dailyYield","MAX")；V4 种子每站点单逆变器不触发，多机站点低估光伏 | 口径需业务确认（另登记「购电=总负荷−光伏自用」拓扑假设，2026-11-04 已用户确认） |
| 模拟器 SOC 钳制后仍报全拍增量 | SimulatorCurveEngine 先算 energyKwh 后钳 soc，chargeKwh/dischargeKwh 照报钳前全量 → live 演示环境收益/需量虚增（V4 定值种子不受影响，prod 禁用模拟器） | 演示口径；修复需 clamp 差值折算，随模拟器迭代 |
| Kafka earliest 重放语义 | SSE 告警监听器未覆盖 auto-offset-reset（webhook 组显式 latest）；组位移丢失→全量重放弹窗风暴/遥测双计 | 与 at-most-once 取舍同族；SSE 监听器改 latest 待评估 |
| evcs 会话 stop_reason 死常量 | STOP_OFFLINE/STOP_MANUAL 仅字典存在，finish 恒 STOP_NORMAL；OFFLINE_MINUTES 定义后零引用 | 离线掉单识别属运营口径，随 evcs 迭代 |
| evcs 零确认窗硬编码 | ZERO_CONFIRM_MINUTES=2 与模拟器 30s 周期耦合，慢上报桩会话碎片化（能量差分守恒） | 需可配置化，随 evcs 迭代 |
| VPP 结算 period 空值注释漂移 | 前端/Controller 注释「空则当月」，实现取上一自然月（Settlement.vue 恒显式传不触发） | 注释订正随 VPP UI 迭代 |
| 前端 P2 批 | 多标签页零状态同步；expireSession 清理不全；isSuperAdmin 注释承诺回退未实现；SSE 401 停连不复活；SSE 驱动刷新缺隐藏页守卫（Center/workorder/BigScreen/RuntimeView）；错误双弹 5 文件；ElMessageBox confirm 裸 await 23 文件；站点表单零校验；碳排报表导出窗口 off-by-one；i18n key 零消费；已登录访问 /login 不回跳 | 体验级债务，随前端质量批次清理 |
| 配置矩阵 P2 批 | mqtt.topic.command-prefix 死键；KAFKA_CLIENT_ID/GROUP 无 yml 通道（client-id 已接编排）；11 个隐性配置键未收编主 yml（schedule-enabled/retention-days/ack-timeout 等）；redis-state TTL 代码默认 5s vs yml 60s；offline-cycle 系数 5 硬编码；RealtimePushService 无 @PreDestroy | 可运营性债务，随配置收编批次 |
| 定时任务多实例 P2 批 | BillSchedule 三任务无 LeaseLock（双实例 409 error 噪音，账单零重复）；StrategyExecuteService dry-run 双写放大 | 与 #52/#78 leader-lock follow-up 同批 |
| k8s Kafka 多副本 quorum 约束 | services.yaml 9093 对单副本 ClusterIP 成立；扩多副本 voter 经 Service DNAT 会错连 | 当前 replicas=1 固定，扩容时改 headless |
| B-1 逐拍拉行无行数护栏 | queryPcsEnergyWindowed 全行回传 Java（索引成立非全表扫），30 台 PCS 月补算百万行级入堆 | 加 SQL 侧窗口过滤/行数上限随收益域迭代 |
| 告警标注 P2 批 | 种子物模型属性键为 code 非 metric（legacy 产品判定 miss，寄存器映射/遥测兜底）；列表标注 4 条固定查询非零代价 | 随告警域迭代 |
| 测试基建 P2 批 | IT 隔离逐类自觉（62 类仅 ~30 显式隔离，文档描述与现实相反）；IT 实际 PG14 vs 承诺 PG16；门控 IT 变量零登记（CLOSURE_MQTT_BROKER/HSCALE_KAFKA_BOOTSTRAP）；README/handbook 数字陈旧（62/46 vs 86/77）；迁移版本承诺 V77 vs V82；e2e 零 CI 门禁；dependabot 缺 mobile npm；.env.example 缺 MQTT_ENABLED；Modbus 多从站占位未登记 | 测试基建与文档批次统一处理 |

### 第三轮走查遗留批（2026-11-21，安全/生命周期/移动端/降级/并发/手册 6 方向）

P0/P1 已修见「本期已还」第四行；以下为第三轮新发现的**有意延期**项（均 file:line 实证）：

| 债 | 现状与证据 | 延期理由 |
|---|---|---|
| Kafka SASL/鉴权深度加固 | compose 端口已收 127.0.0.1（本期已还③），PLAINTEXT 无鉴权本身仍在；SASL_SCRAM 需 broker+客户端双侧改造 | 端口收口后暴露面已闭合到宿主本机；SASL 属深度加固随多租户部署形态决策 |
| EMQX authn 平台口令暴破限流 | EmqxAuthService 有恒时比较但无失败计数（/verify 同族面）；复用 LoginRateLimiter 需按 username+IP 双维度 | 随设备接入安全批次 |
| 管理员批量端点无列表长度上限 | batch-recover/reorder/user-site 绑定逐条 SQL，10 万 id 拖连接池（admin-only） | 统一加 ≤1000 上限随校验收口批 |
| 500 段业务异常回透 message | TariffSnapshotService/InsightService 显式 500 分支带 e.getMessage()（兜底分支已是固定文案） | 一行级改动随错误语义批 |
| VPP 签约单价无金额上界 + adjustableKw 可空 | 结算可产天文数字补偿（对比收款 MAX_PAYMENT 封顶不对称） | 随 VPP UI 迭代一并加 @DecimalMax |
| 平台代重置密码仅 6 位下限 | TenantService:101-103；缓解有首登强制改密 | 随口令策略批对齐 |
| 日账单生成入口漏 @Valid | DailyBillRequest 零约束，date=null 落 500（admin-only 可用性噪音） | 一行级随校验批 |
| k8s secret.yaml 纳入 git 跟踪 | 当前占位值安全；运维替换真值后即入库 | git rm --cached 随部署流程文档化决策 |
| CSP unsafe-inline | index.html 内联启动脚本致 CSP 失去拦截力；当前代码零 HTML sink，残余面仅依赖投毒 | 移除内联脚本随前端安全批 |
| 兜底（无 Timescale）路径无保留+全表 MV 重建 | 纯 PG 兜底 device_telemetry 无限增长、MV 全表重建 O(n) 恶化（生产恒走 Timescale，仅 dev/IT 受影响） | 随时序域迭代 |
| 只写不清表盘点 | alert_record recovered 行、device_command_log、strategy_evaluation/billing_job/tariff_version_snapshot/work_order_event/superseded 账单等慢增长无保留策略 | 统一「保留期收编」批次 |
| 11 张软删表零清理零恢复 | 唯一索引互动已闭合（V29/V34/V57 WHERE deleted=0），软删行慢增长 | 随数据治理批 |
| 连续聚合迟到达窗口 3 天/重建截断 >90 天历史 | TimescaleContinuousAggInitializer start_offset 3/7 天 + 版本重建 DROP 全量重物化；需手工刷新管理入口 | 随时序域迭代（需 Timescale 环境实证） |
| daily_telemetry_agg 零消费 | 兜底路径每 5 分钟陪跑全量重建、TS 路径多一个 30 分钟调度 | 接入日线消费或停建，随时序域决策 |
| 操作日志清理单日 100 万行上限 | 洪峰积压无追赶；清理键用 DB 会话时区（TZ 修复后已对齐） | 随审计域迭代 |
| 移动端 P2 批 | 触底失败静默、StrategySwitch 竞态、设备页无刷新、详情失败伪装离线、profile 假开关、AppSwitch 契约、tabBar 无图标、mp-weixin appid 空、H5 部署落点、fmt 缺省 0.00、对齐登记 4 条（恢复告警/灰度状态/工单闭环/筛选参数） | 随移动端迭代批 |
| 降级 P2 批 | Kafka 断链 relay 占共享调度线程（17 任务 4 线程饥饿）、MQTT 吞吐塌方、命令回执处理异常静默丢、命令 UI「已受理」假象、撤权失败仅 warn、租户门无 stale 兜底、命中帧逐帧查库、导出 15s 全局超时假失败、策略面板空态假象、cleanSession 断连窗口零缓存、起半套无汇总暴露（Kafka 无健康贡献器） | 随降级策略清单批（DG-01 探针拆分已修） |
| 并发 P2 批 | 告警规则查重无索引、VPP 补录无幂等键、revenue_daily 并发 500≠409、三处有索引无 catch（字典/物模型版本/改 SN）、租户名无查重、tariff 快照竞窗、scrap 无 CAS、模块门 TTL 60s、mobile 无在途去重、manual_meter/产品模板零查重 | 随并发收口批（站点名已修） |
| 手册/死代码 P2 批 | README FAQ「端口全可环境变量调整」与硬编码冲突、升级手册止步 V80；死代码候选 12 项（第六批销账后仍留：STATUS_FINISHED 与 SQL 字面量双写（text block 不能拼接，保留字面量+账本登记）/CRON_DEFAULT 已接线/useNoSiteAccess/未消费 dashboards 封装等；evaluate 6 参重载判定订正——StrategyServiceIT:102 在用非死代码；AlertEvaluator/protocolOf/resetDedupState/BRAND_DEEP 等已于第六批删除） | 死代码清单待人工确认后一批删除 |

### 第四轮走查遗留批（2026-11-21，并行工作流回归/性能/四账勾稽 3 方向）

P0/P1 已修见「本期已还」第五行；以下为第四轮新发现的**有意延期**项（均 file:line 实证）：

| 债 | 现状与证据 | 延期理由 |
|---|---|---|
| W4-02 残余：pre-V83 已有月单的换表站点历史月锁死 | NULL-scope 日单 422（刻意语义）+ 月单已在则日单重算 409 → 该月既不能出正式月账也不能修正；仅影响升级前已生成过月单的换表站点 | 逃生通道需产品决策（月单删除端点/legacy scope 接受开关/财务更正流程）；错误信息已指引入口 |
| W4-04 封账 locked→reversed 迁移不可达 | BillingPeriodService TRANSITIONS 允许但 transition 无任何调用方；封账为单向终态，错账只能改库 | 红冲/更正流程属财务产品功能 |
| W4-05 k8s 摘流量无 SSE draining | readiness 摘除 Service endpoints 但既有 SSE 长连接不摘、无 preStop/graceful shutdown；依赖前端退避重连 | server.shutdown graceful 属发布链工程批 |
| W4-06 V84 无存量去重前摇 | 撞存量重名即 Flyway fail 启动不可用（风险低后果重；查重已上线一段时间，种子无重名） | 上生产前跑一次去重断言 |
| W4-07 knife4j 文档残留 | TECH-DEBT:93、platform-ops.md:92 仍以 Knife4j 指称（代码/依赖/配置零残留）；SaTokenConfigure 死白名单 /swagger-resources/** | 文档批顺手清理 |
| W4-08 封账对账不核需量费 | close 只重核 kwh/energyFee，demandFee 沿用月单现值（generate→close 间隔通常短） | 随封账语义批 |
| W4-09 Excel 导出缺 meterScope 列 | 页面已展示「结算电表」而月账导出行模型无该字段，离线财务对账拿不到 | 随导出批 |
| W4-10 前端发布链缺口 | CI 只发后端镜像；k8s energy-web 仍 hostPath + 公共 nginx 镜像（Linux 节点必失败，注释已登记） | 前端镜像化随部署批 |
| X-03 收益/看板电表集合与计费 scope 分叉 | 收益需量节省用全部 meter（不过滤 p.deleted/s.deleted/不认进线表配置）；看板 energyRanking 全表 MAX−MIN 双计分表 | 需跨模块 scope 对齐设计（revenue→billing 环），随勾稽批 |
| X-05 封账后无重开/更正通道（同 W4-04） | 月单 409「变更须走更正流程」而更正流程不存在；对照 VPP 有完整版本链 | 财务产品功能 |
| X-06 月中计量范围变更 → 出账/封账双 422 死锁 | reconcile 要求逐日 scope 等于当前快照，变更月唯一解法是全月重算改写历史 | 「按变更日切分 scope」属计费引擎迭代 |
| X-07 看板用电量与电费账矛盾无标注 | energyRanking 注释自称关口表实际全表 MAX−MIN 钳 0；分表/换表/断数场景与账单必不一致 | 勾稽标注随看板批 |
| X-08 报表 DELTA 与账单电量结构性不等 | 小时桶近似 vs 严格区间分配；页脚未声明不可比 | 文档声明随报表批 |
| X-09 APP_TIMEZONE 非默认值时调度/序列化/窗口三者漂移 | 调度 cron 无 zone 属性、jackson time-zone 硬编码 GMT+8；当前默认值下无错账 | 时区参数化收口批（或显式固定 Asia/Shanghai 禁改） |
| X-10 无生产周期性账间勾稽 | 唯一断言在 close 一瞬；四账间无自动校验入口（对账工具只在测试与 SQL 脚本） | 对账任务/端点属新功能 |
| X-11 月初日账单失败 → 月单缺位无重试 | backfill 单事务重放同批失败、调度次月不再来，月度数据静默缺一本 | 随调度补偿批 |
| PF-02 残余：月需量整月采样入内存 | monthMaxDemand 每块进线表整月 activePower 全量拉行（8.9 万行/表计/月，数十 MB 堆峰值/站点）；价格解析已 memo 化 | 窗口积分改流式/分段随时序域批 |
| PF-06 报表生成逐行查库 | 50 行×366 天 = 50-200 次 agg 查询 + 每行重复 snsOfSite；可一次批量 | 随报表性能批 |
| PF-08~PF-19 性能 P2 批 | deleteSite 10 次 COUNT、管理端小 N+1、OpLog 每写请求用户点查+请求线程脱敏、分页 size 无上限（11+ 处）、SSE 每帧 Redis 校验 2000 GET/s、evcsRevenue 月模式原表扫描、energy-ranking 90 天原表差分、报表预览 366 列无虚拟化、首屏 430KB gzip 无压缩插件、设备导出全量进内存、移动端设备/月账单接口不分页、AI 预测原表逐时聚合 | 性能批次按热点排期（PF-01/03/04/05/07 已修） |

### 第五轮走查遗留批（2026-11-21，R4 回归+账本抽查+契约复查 3 方向；P0=0/P1=0→1 运维项，呈收敛）

| 债 | 现状与证据 | 延期理由 |
|---|---|---|
| CT-01 sa-token 1.45 DAO 实现静默切换待部署冒烟 | redis-jackson 1.45 为空壳 relocation，实际生效 SaTokenDaoForRedisTemplate+SaJsonTemplateForJackson；会话 JSON 约定与 1.39 逐项兼容（@class/日期/未知字段），影子类保旧数据反序列化；单实例 IT 绿，**双实例轮询 token 互认与滚动升级期旧会话读取需部署冒烟** | 需真实多实例环境，属部署验证项非代码缺陷 |
| R5-P2e 封账 SOP 注明 | 月末当天人工提前封账后，次日 00:40 日收益调度对该站点 409（无自动补跑）；封账前须确认当日收益已出 | 运维 SOP 文档项 |
| R5-P2f periodLocked 直查绕租户行过滤拦截器 | JdbcTemplate 不走 TenantRowFilterInterceptor；兜底成立（site_id 全局唯一+assertSiteVisible 前置），与 alert 域直查同模式 | 已知模式（同 JdbcTemplate 绕插件债） |
| R5-P2g BigScreen loadData 无防重入残余 | 4 接口 Promise.allSettled 无 in-flight 守卫；5s 节流后若总耗时>5s 仍可并发两组（概率大降）；RuntimeView 已有守卫 | 随前端质量批 |
| R5-P2a/b 声明精度修正（已修） | memo 声明改「31×3→31×2+3」；X-02 声明补「已配置进线表的多表站点收益链节省也恒 0（宁少计）」 | 本批已改 |
| CT-05 deleteDashboard 死函数 | 账本漂移已订正（端点 fb979f9 已存在）；死函数待死代码批一并处理 | 随死代码批 |

**第五轮遗留批销账标注（2026-11-22，第六批）**：CT-02（409/422 本地兜底）、CT-03（封账按钮预判）、CT-04（closeMonthly javadoc）、CT-05（resetDedupState 等死代码）已在本批修复或清理；CT-01（sa-token DAO 部署冒烟）仍留待真实多实例环境。

**第六批 R8 回归修正（2026-11-22）**：第八轮回归审计抓到一处销账缺陷——CC-04 的 DuplicateKeyException catch 包在硬 DELETE（无 @TableLogic 不可能撞索引）上永不触发，真正的并发败者冲突在后续 insert。已把 catch 移到 `revenueDailyMapper.insert(d)` 并补注释；顺手修正：①CC-02 残余——AlertRuleService.update 改条件后与另一条启用规则同条件走 V85 索引裸 500 → assertNoDuplicate(excludeId) + catch 409；②LogDiag/LlmClient 的「未启用」503 → 409（配置预检语义，避开 GEH 500 屏蔽丢失配置指引；LlmClient 网关运行时故障保留 503 依赖故障语义，LlmClientTest 三用例断言精修回 503）；③DailyRevenueTab confirm 取消兜 .catch 防未处理 rejection。教训如实登记：批量销账后必须做回归审计——R8 抓到的正是第六批自己的缺陷（catch 放错语句，单测 mock 不可见，只有并发 IT/审计能发现）。

**第七批 P2 销账批（2026-11-22；R10 回归判定 PASS——0 P0/0 P1，3 条顺手项见下）**：①CC-08 设备报废 CAS（条件 UPDATE status<>'scrapped'，双报废 409，双份资产档案/事件不再产生）；②PF-08 deleteSite 9 项清点合并单条 UNION ALL（原逐表 10 次 COUNT）+ 守卫测试重写（SQL 文本断言活跃口径 + 单查询断言）；③PF-12 SSE token 身份校验 1s 本地 memo（2000 连接×1Hz ≈2000 Redis GET/s → 常数级；撤权收敛双兜底不变）；④W4-05 k8s energy-admin 补 terminationGracePeriodSeconds:45 + preStop sleep 10（配 graceful shutdown）；⑤X-07 看板用电量口径声明（全部 meter 差分求和≠账单 meter_scope 进线表严格分配，不可比）；⑥X-08 报表页脚补账单不可比声明；⑦测试补充：VppSigningContractIT 价格上界边界 3 断言（10000.01/100.01 拒、10000/100 放行）+ AlertWalkthroughIT batch-recover 超限 400 且零恢复断言；⑧前端/移动端 6 项（子代理）：M2-08 设备详情失败语义区分（网络异常≠设备离线 + 无效 id 参数错误 + 下拉重试）、M2-09 profile 假开关移除 + fetchProfile 失败 toast、M2-17 移动端恢复告警按钮（recoverAlert API + recover_reason=manual）、M2-19 转工单 toast 回带工单 id、F-8 双弹清理 11 处（拦截器统一弹错后 catch 内冗余 ElMessage.error 移除；CT-02 故意兜底保留）、R5-P2g 已于第五轮落地。验证：mvn verify 314 全绿（新增 2 IT）、frontend build/mobile type-check 过。

**R10 顺手项（3 条 P2，已修/登记）**：①PF-12 类 javadoc 措辞更新（memo 后远端撤权最坏收敛 ~6s）；②X-08 note 措辞订正「小时桶差分→全日 MAX−MIN 差分」；③**SseRevocationIT memo 撕裂窗登记**——探针删键与巡检/心跳 memo 写入有 ~100-300ms 竞窗，删键后的 alertFired 经 1s memo 放行致断言偶发失败（~2-6% 向量，仅测试稳定性）；修法：该 IT 的探针轮询改用免 memo 的直查路径或删键后强制清 memo——随测试稳定性批处理。另：移动端人工恢复（recover_reason=manual）被工单验收门有意排除（m00359 冻结门：manual/timeout/dedup-merge 不代表遥测回归，工单走 reopen/cancel）——R10 定性为跨端一致的既定设计，非缺陷。
