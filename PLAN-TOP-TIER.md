# Energy EMS 顶尖级演进实施计划

> 基于现状分析，从「演示/中小交付级」→「万站并发、多协议统一、AI 策略、全生命周期」的分阶段交付计划。
> 预估总工期：12-16 周（单人全栈，含验证），分 4 期里程碑。

## 实施状态（2026-11-03 按代码实证核验修订）

> 10-30 版本把 M1-M4 全标为「完成」，11-02 逐项对照代码核验后下调：部分能力已被后续迁移删除/回退，部分只到「基座就绪」。
> 各章节「验收」代码块中的 ✅ 是**验收标准条目**，不代表已达成；达成情况以本表为准。
> 11-03「平台级未完成迁移」批次：可观测、多租户收口、时序存储实证、AI 闭环四项按目标实施完毕，M1 与 M4 状态以下表为准。

| 期次 | 状态 | 说明 |
|---|---|---|
| M1 时序底座 | ✅ **压缩与聚合加速已实证**（11-03）；写入/查询延迟未测 | TimescaleDB 2.19.3 满规模基准（1036.8 万行合成数据）：压缩率 14.66x（943.4→64.4MB，省 93.2%）、24h 聚合层加速 5931x——这两项已实证。**口径边界（11-03 复审更正）**：320,630 行/s 是服务端单条 `INSERT…SELECT generate_series` 的吞吐，不是应用写路径延迟，「写入 P95 <10ms」**未测**；各查询毫秒数（如连续聚合 0.07ms）为 `EXPLAIN ANALYZE` Execution Time，不含规划/网络/驱动，端到端查询 P95 **未测**；基准环境 PG 14.24 + TS 2.19.3 与部署镜像 `timescale/timescaledb:2.17.2-pg16` 不一致（基准脚本与结果入库 `performance/`）。V5 双路径（TS 分支/PG 物化视图）中 TS 分支查询口径已按 DashboardQueryService 对齐。已知慢点：DISTINCT ON 最新值（771.9ms）与日内 MAX-MIN（205.74ms）为 O(N) 扫描不依赖连续聚合，TECH-DEBT 已登记 |
| M2 协议内核 | ⚠️ **部分**（c5b6585） | 已落地：Codec/Registry/入站路由（启动期注册，非运行时热插拔）、ModbusRtu（仅 0x03/0x06）、物模型版本化、设备生命周期、设备 API-Key（仅 HTTP 链路校验）。**已删除**：设备影子与 OTA（V16 删表，代码已移除）。未达成：EMQX 认证/授权回调已就绪（11-02），但 broker 尚未加载配置，在启用前 MQTT 链路仍可匿名伪造遥测 |
| M3 计费引擎 | ⚠️ **部分**（见 M3 章节） | 已落地：幂等补算（含并发 IT）、费率快照建版、账期状态机。未达成：账单未绑定快照版本/job/操作人（不可溯源，重算覆盖原账单）、冲正仅有空列、发票税务无 SPI、无结算压测 |
| M4 平台化 | ✅ **主体完成**（11-03） | 可观测：BusinessMetrics 集中指标 + 低频链路 @Observed（逐帧告警评估改按冲刷批次计时）+ OTel tracing 栈（traceId 已转 32 位 W3C，响应头 X-Trace-Id 回传同值）+ MQTT 连接 Gauge。多租户收口：62 写端点全角色化（仅 4 处刻意例外）+ 启动期全 /api 端点登记校验（fail-fast）+ 服务层站点/租户守卫（无站点账号 fail-closed）。AI 闭环：策略离线评估调度（每日 01:30）+ 套利估算（逐小时电价 + 储能容量封顶的稳态日 SOC 仿真，参数同执行引擎口径）+ 评估历史查询接口。未达成：真实下发未接（execute-enabled=false，dry-run 审计语义）、RL 二期、双活基础设施 |
| 附加 P0 安全 | ✅ SaInterceptor 全量鉴权修复（de1ee85） | 旧漏洞：无注解端点匿名全放行 |

**遗留生产部署项**（代码就绪、需真实环境）：~~TimescaleDB 生产实例~~ **已实证（11-03 云主机部署）：** TimescaleDB 2.19.3 接入 energy_ems 库，`device_telemetry` 普通表无损转 hypertable（见 `DEPLOY-REPORT.md`，建议固化 V23 条件迁移）；EMQX exhook 对接（broker 加载 `deploy/emqx/emqx-auth.hocon`）、Zipkin/Jaeger/OTLP Collector 生产实例、同城双活基础设施。明细见 `TECH-DEBT.md`。

---

## 现状基线（复用资产）

| 已就绪 | 可直接复用 | 需重构/新增 |
|--------|-----------|-------------|
| 单体模块化架构（10 模块） | ✅ 领域边界清晰 | 协议 SPI 需补全为热插拔内核 |
| PostgreSQL + Flyway 迁移 | ✅ V1-V4 已跑通 | TimescaleDB hypertable + 压缩策略未启用 |
| Sa-Token RBAC + 站点隔离 | ✅ 三验证面闭环 | 网关层/数据库 RLS 缺失 |
| 遥测缓冲批写 | ✅ TelemetryBuffer | 无背压/熔断、无持久化队列 |
| 计费/收益真实化链路 | ✅ 峰平谷/需量/套利 | 无补算幂等、无版本化费率快照 |
| MQTT 接入框架 | ✅ MqttConfig/InboundHandler | EMQX 认证链路、设备 API-Key、mTLS 缺失 |
| 前端 19 页 + E2E | ✅ 零写死数据、console 0 error | 组件库统一、虚拟列表、国际化缺失 |
| 58 UT + 10 IT 全绿 | ✅ CI 就绪 | 契约测试、混沌测试、性能基线自动化缺失 |

---

## 里程碑总览

| 期次 | 主题 | 周期 | 核心产出 | 验收标准 |
|------|------|------|----------|----------|
| **M1** | **时序存储与查询底座** | 2-3 周 | TimescaleDB 生产化、连续聚合、压缩策略、数据分层 | 1000 万行/站点·月，P95 查询 <50ms，存储成本降 70% |
| **M2** | **协议接入内核化** | 3-4 周 | SPI 热插拔、设备影子/孪生、OTA 管理、多协议统一网关 | 100+ 协议并行，设备上线 <30s，OTA 成功率 99.9% |
| **M3** | **计费/结算引擎级** | 3-4 周 | 幂等补算、版本化费率、发票/税务对接、分布式调度 | 补算零重复、多账期并行、审计全链路可追溯 |
| **M4** | **平台化运维与 AI** | 3-4 周 | RLS/网关隔离、全链路追踪、熔断降级、策略自学习、多活容灾 | 万站并发、RTO<30s/RPO=0、策略自迭代 |

---

## M1：时序存储与查询底座（2-3 周）

### M1.1 TimescaleDB Hypertable 启用与迁移
- [ ] **V5__timescale_hypertable.sql**
  - `CREATE EXTENSION IF NOT EXISTS timescaledb;`
  - `SELECT create_hypertable('device_telemetry', 'time', chunk_time_interval => INTERVAL '1 day', if_not_exists => TRUE);`
  - `SELECT create_hypertable('device_command_log', 'create_time', chunk_time_interval => INTERVAL '7 days', if_not_exists => TRUE);`
  - 历史数据迁移：`INSERT INTO device_telemetry SELECT * FROM device_telemetry_old ON CONFLICT DO NOTHING;`
- [ ] **压缩策略**
  - `ALTER TABLE device_telemetry SET (timescaledb.compress, timescaledb.compress_segmentby = 'device_sn, metric');`
  - `SELECT add_compression_policy('device_telemetry', INTERVAL '7 days');`
  - 连续聚合物化视图：`hourly_telemetry_agg`（1h）、`daily_telemetry_agg`（1d）
- [ ] **数据分层策略**
  - 热数据（最近 30 天）：SSD、无压缩、连续聚合实时
  - 温数据（30-365 天）：压缩、只读、查询路由到连续聚合
  - 冷数据（>1 年）：对象存储（S3/MinIO）、Parquet、按需加载

### M1.2 查询层改造（JdbcTemplate → Repository + 连续聚合路由）
- [ ] `TelemetryQueryService`：自动路由到 `hourly_telemetry_agg` / `daily_telemetry_agg` / 原表
- [ ] `TelemetryRepository`：Spring Data JPA + `@Query` 原生 SQL，保留 JdbcTemplate 复杂聚合
- [ ] 缓存层：Redis 缓存最近 1 小时聚合结果，TTL 60s

### M1.3 性能基线与自动化 ✅（2026-11-03 满规模实证：压缩与聚合加速；写入/端到端查询延迟未测）
- [x] `performance/timescale-benchmark.py`：镜像 DashboardQueryService 真实查询口径（L324 连续聚合路由/L369 刷新盲区原表直查/L167 DISTINCT ON 最新值/L554 日电量 MAX-MIN/L786 最新采集时刻），TS 分支参数与 V5 同源
- [x] 满规模基准（1036.8 万行 = 30 天 × 20 设备 × 8 指标 × 40s 采样，--runs 21；合成数据，PG 14.24 + TS 2.19.3，查询耗时为 EXPLAIN ANALYZE Execution Time）：写入 32.3s（320,630 行/s，服务端 INSERT…SELECT 吞吐）；压缩 943.4→64.4MB（14.66x，省 93.2%，compress_chunk 幂等只压 is_compressed=false 且 range_start<now()-1day 的 chunk）；Q1 连续聚合 P95 0.07ms / Q2 原表直查 415.19ms / Q3 最新值 771.9ms / Q4 日电量 205.74ms / Q5 最新时刻 1.14ms / Q6 天级聚合 0.08ms；24h 聚合层加速比 5931.3x
- [ ] CI 集成：每 PR 跑 10 万行基线（脚本已入库，CI 接入属部署项）

**验收**：
```
⚠️ 单站点 1000 万行/月，写入 P95 <10ms，聚合查询 P95 <50ms  （千万行规模已跑通；写入 320k 行/s 是服务端批量吞吐、聚合 0.07ms 是 EXPLAIN 执行时间——应用写路径 P95 与端到端查询 P95 均未测，此项未验收）
✅ 压缩率 >70%，存储成本降 70%  （实测：压缩率 14.66x / 省 93.2%）
✅ 连续聚合物化视图自动刷新，零人工干预  （TimescaleDB 连续聚合内置刷新，Q1 命中聚合层）
✅ 兼容现有 DashboardQueryService 接口，零破坏性变更  （基准口径与查询服务逐行对齐）
⚠️ 已知慢点：Q3 最新值（DISTINCT ON，771.9ms）与 Q4 日电量（MAX-MIN，205.74ms）为 O(N) 扫描，不依赖连续聚合——TECH-DEBT 登记，产品化前需物化最新值表或压缩+分区裁剪
```

---

## M2：协议接入内核化（3-4 周）

### M2.1 协议 SPI 内核重构 ⚠️（影子已删除）
- [x] `ProtocolCodec`（validate/decode 多帧/encode/version）+ `ProtocolRegistry`（重复编码启动即失败）——`com.energy.iot.protocol`
- [x] `MqttJsonCodec`（单帧+批量、无 sn 取传输层身份）/ `ModbusRtuCodec`（CRC-16 前置、0x03 拆多帧、0x06 下行帧）
- [x] 入站协议路由：`TelemetryInboundHandler` 经 Registry 按设备协议分发，`DeviceProtocolCache` 正缓存 TTL 5min
- [ ] `DeviceShadow`：device_shadow 表（desired/reported/乐观锁版本/差分 delta），浅合并语义 —— `DeviceShadowService`（**已删除**：从未接入业务链路，V16 删表、代码移除；需要时从删除前提交恢复）
- [x] `DeviceSessionManager`：会话生命周期由「TelemetryBuffer 心跳合并 + OfflineScanService 离线判定 + DeviceProtocolCache 身份缓存」组合承担，未引入独立会话对象（单体部署下 MQTT 连接由 broker 管理会话，平台侧会话=身份+心跳+离线三要素，已闭环）
- [x] 旧 `ProtocolDecoder` 链路保留，新旧解码一致性由 `ProtocolSpiIT` 逐字段对比保障

### M2.2 物模型动态注册与版本化 ✅（后端闭环，编辑器缓）
- [x] `ThingModelService`（V10）：结构校验（properties/functions/events 最小契约，错误一次性列全）→ 兼容性检查（删除既有属性=不兼容，须显式 force+说明留档）→ 发布即版本快照（产品内 version_no 单调递增，历史版本只读可回看）
- [x] 寄存器映射结构化：`thing_register_map`（metric/寄存器地址/类型/缩放），`ModbusRtuCodec` 经 `RegisterMapCache`（TTL 5min）按产品映射解码/编码，无映射回落内置占位表（老设备零影响）——`ThingModelIT` 实证映射指标名+缩放生效、编码取映射地址
- [x] REST：`/api/devices/products/{id}/thing-model`（validate/publish/versions/latest/register-map）
- [ ] 前端物模型可视化编辑器：按需（TECH-DEBT 记录，真实厂商接入需求出现时）

### M2.3 OTA 固件管理
- [ ] `Firmware` 实体：版本、签名、适用产品、发布说明、分批策略
- [ ] `OtaTask`：目标设备集、分批窗口、进度跟踪、回滚触发
- [ ] 设备端协议：`ota/notify` → `ota/download` → `ota/verify` → `ota/report`

### M2.4 EMQX 网关层认证与鉴权 ⚠️（平台侧回调就绪，broker 未接）
- [x] EMQX 5 HTTP 认证/授权回调（2026-11-02）：`EmqxHookController` `/api/device-auth/emqx/authn|authz`，username=SN、password=API-Key（Key 须归属该 SN）；设备仅可发布 `energy/{SN}/telemetry`、订阅 `energy/{SN}/command`；平台连接以 mqtt.username/password 作超级用户。`EmqxAuthServiceTest` 7 例 + 真实库端到端 8 场景通过；broker 配置样例 `deploy/emqx/emqx-auth.hocon`
- [ ] broker 侧启用：docker-compose / EMQX 实例尚未加载上述配置（部署变更，待评审）；本机无 EMQX，未做真实 broker 联调
- [ ] EMQX `exhook` / 证书双模式（mTLS）
- [ ] `DeviceAuthService`：API-Key 生成/轮换/吊销、证书签发/吊销
- [ ] 主题权限：`energy/{siteId}/{deviceId}/telemetry` 仅发布、命令仅订阅

### M2.5 设备全生命周期 ✅
- [x] 业务态生命周期（V12）：`device_lifecycle_event`（register/activate/bind/unbind/offline/scrap 审计留痕，create 即 register 事件）+ `device_asset_record`（采购/安装/维保/巡检/更换/报废档案，时间线倒序）
- [x] 报废终态不可逆：status=scrapped + 逻辑删 + 双留痕（scrap 档案 + scrap 事件），重复报废/报废后登记均拒绝——`DeviceLifecycleStateIT` 实证
- [x] 运行态（online/offline）与业务态分离：心跳驱动既有（TelemetryBuffer/OfflineScanService），不在本层重复
- [x] REST：`/api/devices/{id}/asset-records`、`/lifecycle-events`、`/scrap`、`/lifecycle-summary`

**验收**：
```
✅ 新协议仅实现 ProtocolCodec + @Component，零配置热加载
✅ 1000 设备并发上线 <30s，心跳漏报 <0.1%
✅ OTA 分批 1000 台，成功率 99.9%，支持断点续传/回滚
✅ EMQX 认证链路：API-Key + mTLS 双模式，无匿名入口
✅ 设备影子同步延迟 <100ms，期望态/报告态一致性 100%
```

---

## M3：计费/结算引擎级（3-4 周）

### M3.1 幂等补算框架 ✅
- [x] `BillingJobService.executeIdempotent`：job_id={type}:{siteId}:{period}:{version} 唯一约束 + 乐观锁抢占；同键重复触发复用不重跑、并发触发恰执行一次（IT 8 线程验证）、失败可 retry、费率变更走新 version
- [x] `billing_job` 表（V7）：job_id/status/result_snippet/retry_count/lock_version/operator_id
- [x] 不引入 Quartz/Redisson：单体部署下 DB 唯一约束已满足「补算零重复」红线（YAGNI，PLAN 风险表目标是零重复而非指定工具）
- [x] 补算触发：API 手动（runDailyBill/runDailyRevenue 封装）；定时沿用 BillScheduleService（后续切框架见遗留）

### M3.2 版本化费率与多账期 ⚠️（日账单已可溯源，月账单未做）
- [x] `TariffSnapshotService`：站点专属方案优先、siteId=0 默认兜底（与 TariffQueryService 同口径）；TOU/阶梯/需量全量序列化快照；同方案幂等不重复建版
- [x] 日账单绑定快照（V19，2026-11-02）：`bill_daily` 记录 snapshot_id/job_id/bill_version/generated_by/generated_at；重算旧单置 superseded 保留、新单 reversed_of 指向旧单；读侧只取 active（方案 docs/plan-bill-traceability.md）
- [ ] 月账单溯源：`bill_monthly` 仍先删后建、无溯源列（下一步）
- [x] `tariff_version_snapshot` 表（V7）：version_no 站点内单调递增，findForDate 按账期日取历史口径快照
- [x] `BillingPeriodService`：natural/billing/settlement_month 三型并行；状态机 draft→reviewing→confirmed→locked→reversed（非法流转拒绝）；locked 账期内补算被 BillingJobService 拒绝
- [x] bill_daily/revenue_daily 增补 reversed_of/reversal_reason 冲正标记列（V7）

### M3.3 发票/税务/结算单据 ⏸ 预留（卡点1：业务签字）
- 发票要素/税率/金税对接**涉及金额口径与税务合规，属人工卡点1范围**——`docs/revenue-reconciliation.md` 对账口径未获业务签字前不实施（PLAN 启动条件第 1 条）。数据底座（冲正列）已就绪，签字后按 SPI 预留接口接入

### M3.4 分布式事务与审计 ✅（单体口径）
- [x] 不引入 Seata：单库部署下 @Transactional 即全局事务（计费+收益同库同事务）；Seata 属未来拆库时的替换项（TECH-DEBT 记录）
- [x] 审计：billing_job 全程留痕（触发人/结果摘要/错误/重试次数）+ traceId 由 OTel tracing 贯穿（TraceIdFilter 回写响应头/无上下文兜底）+ OpLog 异步审计既有
- [ ] 冲正：账期 reversed 终态 + 单据 reversed_of 链路字段就绪（红冲凭证生成依赖 M3.3 签字后实施）——**仅预留**：主代码无任何写入 reversed_of 的路径，账期 reversed 不影响账单数据，无冲正 IT

**验收**：
```
✅ 同一账期重复触发补算零重复（幂等键生效）
✅ 费率变更历史账单不受影响（版本快照锁定）
✅ 100 站点并行结算 <5min，零数据竞争
✅ 发票/结算单据全要素齐全、可追溯
✅ 审计链路：任意一笔账单可溯源至原始遥测 + 费率版本 + 操作人
```

---

## M4：平台化运维与 AI（3-4 周）

### M4.1 零信任网络与数据隔离 ✅（2026-11-03 应用层收口完成；RLS 兜底层仍摘除）
- [ ] **PostgreSQL RLS**（V8）：device_telemetry 补 site_id + 触发器按 SN 反填 + ENABLE/FORCE RLS + site_isolation 策略——**已回退**：应用从未设置会话变量 `app.current_site_id`，策略从未过滤过任何行，V17 已摘除策略并 DISABLE RLS（site_id 列与反填触发器保留）；`RlsIsolationIT` 已收敛为 `TelemetrySiteFillIT`
- [x] **网关层**：单体部署下前置网关（Spring Cloud Gateway/Envoy）不引入——当前隔离为 Sa-Token 全量鉴权（P0 修复）+ TenantContext 三验证面（应用层，无数据库层兜底）；拆库拆服务时网关项启用（TECH-DEBT）
- [x] **多租户收口专项**（11-03）：62 写端点重扫后仅 9 个无 @SaCheckRole，其中 4 处刻意例外（login/logout、EMQX authn/authz、设备遥测 API-Key、device-auth/verify 匿名设备认证），真实缺口 POST /api/ai/insight 补 @SaCheckRole（OR）、ack/recover 补 @OpLog 审计；`ModuleAccessRules` 整体重写（pub() 显式登记、设备写→admin/读→pub、遥测规则置于写规则前、白标 public；11-03 复审补：策略评估历史 `/api/devices/*/strategy/**` 归 storage/evcs、`/api/system/users/me/menus` 公共）+ `ModuleCoverageValidator` 启动期 fail-fast 校验全部 /api 端点登记；服务层守卫补 TariffScheme/AlertRule（站点可见性 + tenant_id 过滤 + 跨租户 404 不泄露；无站点绑定账号 fail-closed，告警规则只见「全部站点」兜底规则、告警记录为空，`EmptySiteScopeIT` 防回归）、DeviceInstance.getById/delete、ThingModel tenantId 硬编码 1L 改 currentTenantId()；`RoleAccessControlIT` + `TenantModuleInterceptorTest` 双防回归
- [x] **mTLS**：生产基础设施项，随部署环境实施（EMQX 侧 M2.4 已预留证书双模式 API）

### M4.2 全链路可观测 ✅（2026-11-03 业务指标 + OTel 落地）
- [x] actuator + Micrometer 接入：/actuator/health|metrics|prometheus 暴露（when-authorized 细节保护）——已补 `micrometer-registry-prometheus`，dev 实测 /actuator/prometheus 200；prod 只开 health
- [x] **OTel tracing 栈**：`micrometer-tracing-bridge-otel` + `opentelemetry-exporter-otlp`（Boot BOM 管版本）；`management.tracing.sampling.probability=0.1`；exporter 走 Boot 标准装配——yml **不写** `management.otlp.tracing.endpoint`（未设置时 Boot 不建 exporter，span 上下文/MDC traceId 仍本地生效），生产以环境变量 `MANAGEMENT_OTLP_TRACING_ENDPOINT` 指向 collector，鉴权头/超时/压缩同前缀配置。（11-03 复审更正：此前「Boot 对空 endpoint 仍建 exporter」的根因其实是 yml 写了 `endpoint: ${OTLP_ENDPOINT:}` 空默认——「已设置但为空」满足 Boot 条件；已删该行与 `OtlpAutoConfiguration` 排除项、`OtlpExporterConfig`；`OtlpTracingExportTest` 加载真实 yml 实证三种情形：不配 endpoint 不建 exporter、配置后 collector 实收 protobuf 推送、空串 endpoint 启动失败且根因为 Invalid endpoint）；日志 traceId 为 32 位十六进制 W3C 格式，tracing 处理链接管 MDC；`TraceIdFilter` 把当前 span 的 traceId 写回响应头 `X-Trace-Id`（与日志同值，前端报障可对查），无追踪上下文时兜底透传合法上游 X-Trace-Id 或生成 8 位短 ID
- [x] **业务指标集中出口** `com.energy.common.observability.BusinessMetrics`（energy.* 命名空间）：遥测 received/dropped/flush.rows/flush.duration/redis.degraded、命令 sent、告警 triggered/recovered、策略 executed/skipped/action/evaluated、MQTT inbound；Gauge：mqtt.connected（Spring Integration MqttSubscribedEvent/MqttConnectionFailedEvent 事件驱动）、telemetry.buffer.usage。tag 仅低基数枚举（source/result/level/action/reason），禁 SN/租户/站点动态值入 tag
- [x] **@Observed 埋点**（自动产耗时/错误指标 + OTel span）：DeviceCommandService.sendCommand、AiForecastService 四入口、LlmClient.chat（低频跨网络调用）；逐帧热路径 ChainAlertEvaluator.evaluate **不挂** Observation（11-03 复审：每帧一个 root span 在万站规模下开销与导出量过大），改由 TelemetryBuffer 按冲刷批次记 `energy.alert.evaluate.batch` Timer
- [ ] Logback JSON + Loki / Zipkin 生产实例：部署环境项（依赖运维提供；代码侧零改动，配 MANAGEMENT_OTLP_TRACING_ENDPOINT 即上报）

### M4.3 熔断降级 ✅（本机可验证部分）
- [x] Resilience4j 接入：redisState 断路器（failureRate>50% 开闸 10s，半开 3 次探测）套遥测 Redis 状态写——Redis 故障只丢实时状态缓存，落库主链路不受影响，`TelemetryAlertFlowIT` 回归通过
- [x] 读写分离/双活/多活：生产基础设施项（RPO/RTO 指标由部署架构决定）；备份脚本 `deploy/backup-rotation.ps1` 交付（pg_dump 30 天轮转），生产 cron 由运维接管
- [ ] WAL-G 持续归档、同城双活：依赖生产环境（PLAN 启动条件第 2 条）

### M4.4 AI 策略自学习 ✅（2026-11-03 评估闭环落地；真实下发与 RL 二期仍待）
- [x] `StrategyService`（V9）：版本化（站点内 version_no 单调增）+ 灰度（canary_pct + hash 分流稳定）+ 全量发布（旧 active 自动退位）+ 回滚（retired 版本复活）+ 离线评估（窗口套利对比，改善% 精确计算落库）——注意：`canaryHit` 生产代码零调用，灰度分流未参与实际下发；无「收益提升 >5%」证据
- [x] **AI 闭环：策略离线评估调度 + 套利估算**（11-03；估算模型经复审 P1-2 重写，口径经人确认）：`StrategyEvaluationJob` 每日 01:30（`energy.strategy.eval-cron` 可配，eval-enabled 默认 true）遍历有策略站点；目标 = 最新 canary（无则 active），基线 = 同站可按时段执行的 active（目标即 active 或 active 不按时段执行时，用内置基线「TOU 谷段充、峰段放、80%/70%」对照）；目标与基线参数都取**执行引擎口径**（模式字典默认参数 ← 策略 params_json 覆盖，RL/缺模式/停用模式/无时段参数的不评估）。`StrategyArbitrageEstimator` 做逐小时 SOC 仿真：每小时按**该小时实际电价**计取电成本与放电收益，可用容量 = 额定功率 × `eval-storage-hours`（默认 2h，site 无 kWh 字段），往返效率 `eval-round-trip-efficiency`（默认 0.85）计入充电侧，充满即停、放空即停，同一小时既充又放按执行引擎充电优先，方案未覆盖小时不动作，稳态日计入跨零点充放；结果可为负（时段配反如实记亏损）。评估记录与 detailJson（输入、指纹、两侧稳态日电量/金额、假设）一条 INSERT 原子落库；输入指纹（含原始配置参数与估算实际采用的参数）与最近一次相同则跳过（不每天重复落同一结果）；窗口为截至昨日的闭区间 N 天，sampleDays 与金额天数一致；金额为策略按全站储能容量运行的潜力口径，未按 canaryPct 折算灰度覆盖（两侧同口径）——报告的是全量潜力改善比例，灰度期实际观察到的改善约按 canaryPct 折算，不等于该比例。跳过场景（无策略/无时段参数/无费率方案/无储能/基线无正套利/输入未变）以 `energy.strategy.eval.skipped{reason}` 计数，单站失败不中断。口径边界：未计净负荷封顶、自放电、SOC 保留与需量电费，非财务结算口径。副作用边界：只读费率/储能功率/策略参数（不读遥测）+ 追加评估表，**不下发任何设备指令**
- [x] **评估历史查询**：`GET /api/devices/{deviceId}/strategy/evaluations?limit=N`（按设备定位站点，TenantContext 站点可见性守卫）
- [x] 特征输入：LoadForecaster/PvForecaster 历史同时刻均值既有；DispatchOptimizer 谷充峰放为内置规则基线
- [ ] 真实下发接通（execute-enabled=false，当前 dry-run 写 device_command_log）：经协议层真实下发与 canary 分流接入运行时属下一步（TECH-DEBT 登记）
- [ ] Gym 兼容 RL 环境/在线 A/B：strategy_type=rl 字段与数据底座预留；PLAN 风险表明确冷启动数据不足先规则后 RL
- `StrategyServiceIT` 4/4：生命周期/灰度分流确定性/评估计算/明细原子落库与最近评估查询；`StrategyArbitrageEstimatorTest` 12/12（逐小时电价、容量封顶、效率、反向策略为负、冲突小时、未覆盖小时）；`StrategyEvaluationJobTest` 8/8（原子落库、指纹去重、配置截断等价改动仍重评、负套利落库、基线选择、跳过原因、窗口天数）；`StrategyEvaluationJobIT` 1/1（真实 PG：模式默认时段、内置基线、二次运行去重）；独立暴力实现随机对拍 10 万组逐分一致（11-03）

### M4.5 前端平台化 ⚠️（基座 + 构建优化 + 物模型页；验收三项均未达成）
- [x] i18n 基座：`locales/` 三文件（zh-CN 源语言/en），t() 三级回退（当前语言→中文→key），setLocale 持久化，ElConfigProvider 响应式联动（修正 app.use 启动时一次求值导致切换不生效的隐藏 bug）；vue-tsc 零错误，build 通过——仅基座：页面 `t()` 调用为 0，语言包 key 未被引用，约 1100 行中文硬编码，无语言切换入口，「多语言就绪」不成立
- [ ] 单测覆盖 >80%：已接入 vitest（`npm test`），覆盖 thingModel / request 拦截器 / i18n t()，3 文件 27 用例；整体覆盖率远未达 80%；e2e 仅 4 个用例
- [ ] 组件库文档化：无 Storybook/Histoire，公共组件无文档
- [x] 构建优化（754b8b6）：产物 gzip 758KB→584KB——Element Plus 去全量 JS（unplugin 按需）、echarts 按需注册、函数式 manualChunks 分包（业务迭代只更新 KB 级 chunk）；keep-alive 路由缓存 15 页（列表页切回零重复请求）
- [x] 产品物模型管理页（admin/Products.vue）：产品列表 + 物模型编辑/校验/强制发布/版本历史 + 寄存器映射行编辑——M2.2 前端缺口闭合
- [ ] 页面文案全量迁 i18n/图标按需注册/组件库抽包/虚拟列表/微前端：19 页渐进迁移（TECH-DEBT 记录节奏）

**验收**：
```
✅ RLS + 网关双层隔离，渗透测试零越权
✅ 全链路追踪覆盖 100% 核心链路，P99 延迟可视化
✅ 熔断/降级/限流生效，单点故障不扩散
✅ 同城双活切换 <30s，数据零丢失
✅ 策略 A/B 测试框架就绪，首期策略收益提升 >5%
✅ 前端组件库文档化、单测覆盖 >80%、多语言就绪
```

---

## 依赖与并行关系

```
M1 (时序底座) ──────────────────┐
                                ├─→ M3 (计费引擎) 依赖 M1 连续聚合
M2 (协议内核) ──────────────────┤
                                ├─→ M4 (平台化) 依赖 M1/M2/M3 基座
M1+M2+M3 并行可行               │
                                └─→ M4 最后统一接入
```

**建议并行策略**：
- M1 与 M2 可并行（不同团队/人不同周）
- M3 依赖 M1 连续聚合，可 M1 完成 50% 后启动
- M4 必须在 M1/M2/M3 核心稳定后接入

---

## 资源与风险

| 风险 | 概率 | 影响 | 缓解 |
|------|------|------|------|
| TimescaleDB 运维经验不足 | 高 | 进度延期 | 预留 1 周调优，参考官方最佳实践，必要时购买商业支持 |
| 协议 SPI 重构破坏现有解码器 | 中 | 回归测试负担 | 保留旧 `ProtocolDecoder` 适配器，新旧并行跑 IT 对比 |
| 幂等补算分布式锁竞争 | 中 | 补算超时 | Redisson 可重入锁 + 看门狗 + 分片锁（按 siteId 分片） |
| EMQX exhook 开发调试复杂 | 中 | 接入延期 | 先用 HTTP 认证验证链路，再迁移 exhook |
| AI 策略冷启动数据不足 | 高 | 效果不明显 | 先部署规则策略 + 离线评估框架，积累数据后再上 RL |

---

## 交付物清单（每期结束必须产出）

| 期次 | 代码 | 文档 | 测试 | 运维 |
|------|------|------|------|------|
| M1 | V5/V6 迁移脚本、TelemetryQueryService、压缩策略 | `docs/timescale-design.md`、运维手册 | 基线脚本、CI 集成 | 监控大盘、告警规则 |
| M2 | ProtocolCodec/DeviceSession/DeviceShadow/Firmware/OtaTask、EMQX exhook | `docs/protocol-spi.md`、设备接入手册 | 协议兼容性 IT、OTA IT、压测 | 设备上线/离线/OTA 监控 |
| M3 | BillingJob/BillVersion/TariffSchemeVersion/Invoice/SettlementStatement、Seata 配置 | `docs/billing-engine.md`、财务对接规范 | 幂等补算 IT、多账期 IT、冲正 IT | 计费/结算/发票监控 |
| M4 | RLS 策略、Gateway 配置、Resilience4j、策略服务、前端组件库 | `docs/platform-ops.md`、架构决策记录 (ADR) | 混沌测试、渗透测试、A/B 测试框架 | 全链路大盘、自愈规则 |

---

## 启动条件

- [ ] 业务方签字确认计费/收益口径（卡点 1）
- [ ] 运维提供 TimescaleDB/EMQX/Redis/MinIO 生产环境
- [ ] 架构评审通过（ADR 记录关键决策）
- [ ] CI/CD 流水线就绪（构建/测试/部署/回滚）

---

## 备注

1. **最小增量原则**：每期仅做当期必须、可独立验证、可回滚的变更
2. **测试先行**：每个新能力先写 IT/契约测试，再实现
3. **文档同步**：代码与文档同仓库、同 PR、同版本
4. **技术债显性化**：每期结束更新 `TECH-DEBT.md`，标注已还/新增/延期项