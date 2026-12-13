# M4 平台化运维手册

> 状态：M4 完成，当前发布状态见 [../RELEASE-STATUS.md](../RELEASE-STATUS.md)。本手册覆盖平台部署与备份；OCPP 运营边界见下方 V94 节。

## 隔离三层纵深（M4.1）

| 层 | 机制 | 验证 |
|---|---|---|
| 接口层 | Sa-Token 全量 checkLogin（P0 修复后 `/api/**` 无匿名面）+ RBAC + 显式 `StpUtil.checkLogin` | AnonymousAccessIT 9 端点 |
| 应用层 | TenantContext 站点过滤贯穿 Service/SQL | SiteIsolationIT / RoleAccessControlIT / SiteAccessControlIT |
| 数据库层 | **当前无 RLS**：V8 策略因应用从未设置 `app.current_site_id` 而从未生效，已由 V17 摘除；仅保留 BEFORE INSERT 触发器按 SN 反填 site_id | TelemetrySiteFillIT（仅断言反填） |

**RLS 生产要点**（以下为将来重新启用 RLS 时的前提，当前未启用）：
1. **应用账号必须非超级用户**——PG 超级用户绕过 RLS（连 FORCE 都无效），这是 IT 用 SET ROLE 验证的原因。生产连接串用受限账号，且该账号非表 owner（owner 虽受 FORCE 约束，最小权限原则仍要求分离）。
2. 会话变量设置：应用层当前未按请求 `SET app.current_site_id`（应用层过滤已闭环，RLS 是兜底层）。启用姿势：Hikari `connection-init-sql` 按租户池化，或 AOP 在事务开启前 `SELECT set_config('app.current_site_id', ?, true)`（事务级，连接归还即失效，无跨请求泄漏）。
3. 触发器兜底：应用 INSERT 不带 site_id 时自动按 SN 反填，冗余列永不失真。

## 可观测（M4.2）

- 端点：`/actuator/health|metrics|prometheus`（`show-details: when-authorized`）——已引入 `micrometer-registry-prometheus`，dev 实测 `/actuator/prometheus` 返回 200；prod 仍只暴露 health
- traceId（2026-11-03 实测）：OTel tracing 写入 MDC（32 位 W3C）——HTTP 请求经 ServerHttpObservationFilter、`@Scheduled` 任务经 Spring 调度观测（`tasks.scheduled.execution`）各自成链，遥测冲刷为每批一条链而非每帧；响应头 `X-Trace-Id` 回传与日志相同的 traceId（前端报障可对查）；上游续链用 W3C `traceparent` 头（带 traceparent 时响应头即上游 traceId）；无追踪上下文时 TraceIdFilter 兜底（合法上游 X-Trace-Id 或 8 位短 ID）。已知：`@Async` 操作日志落库线程未传播上下文（日志为 N/A）；BillScheduleService 仍自造 8 位 traceId 覆盖调度观测的值
- 指标：JVM/HTTP/连接池/调度任务 micrometer 自动；业务指标 `energy.*` 由 `BusinessMetrics` 集中注册（遥测 received〔仅 source tag〕/dropped/flush、命令 sent、告警 triggered/recovered/evaluate.batch、策略 executed/skipped/action/evaluated/eval.skipped、MQTT inbound；Gauge：telemetry.buffer.usage、mqtt.connected〔仅 mqtt.enabled=true 注册〕）
- 生产部署使用 Prometheus 抓取 `/actuator/prometheus`，Grafana 大盘模板随环境配置。链路追踪用 `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT` 指向 collector 的 `/v1/traces`，鉴权头和超时使用 `management.opentelemetry.tracing.export.otlp` 前缀。采样率由 `management.tracing.sampling.probability` 控制，默认 0.1。

## 熔断降级（M4.3）

`redisState` 断路器（Resilience4j）包裹遥测 Redis 状态写：

- 阈值：滑动窗口 20 次失败率 >50% → OPEN 10s → 半开 3 次探测 → 恢复
- 语义：Redis 故障**只丢实时状态缓存**（SOC/功率卡片短暂陈旧），遥测落库主链路零影响
- 验证：TelemetryAlertFlowIT 回归（断路器存在不影响正常路径）

`deploy/backup-rotation.ps1`（Windows 计划任务）与 `k8s/db-backup-cronjob.yaml`（k8s CronJob）都生成 PostgreSQL **custom-format**（`-Fc`）备份，检查归档目录并轮转 30 天。生产凭据通过 `PGPASSWORD` / Secret 提供，按目标环境配置备份计划。

**本地备份 ≠ 灾备**：备份落 PVC（单节点）在节点/机房故障时会与系统一起丢失。第二故障域由 `k8s/db-backup-offsite-cronjob.yaml`（02:45，本地备份之后独立执行）推到 S3 兼容对象存储（MinIO/AWS S3/COS），附 SHA-256 清单，异地保留 90 天（长于本地 30 天）。凭据 `OFFSITE_S3_*` 从 Secret 注入，`.env.example` 留空即关闭异地链（单机房演示形态）。`deploy/replicate-backup.sh` 提供可插拔后端（local 挂载点 / s3 命令注入）与 `--self-test`（CI 每次跑，验证复制→校验→篡改检出→过期清理），生产环境须按 `docs/operations/platform-ops.md` 配好对象存储后开启异地 Job。

**异地副本必须验证可恢复，不是文件存在即可**：季度演练时把异地副本拉回本地，用同样的 `verify-db-archive.sh` 走隔离集群恢复 + `restore-check.sql` 断言（2026-11-25 实测：从异地副本恢复 flyway=73、5 项断言全过、28 秒）。

**为什么必须是 `-Fc`**：恢复演练脚本走 `pg_restore` 路径，只认 custom-format 归档；plain SQL+gzip 无法被演练脚本恢复，等于"有备份动作、无恢复能力"。`scripts/check-deploy-config.py`（CI `deploy-config` job）已加门禁拦截这类漂移。

**恢复演练不是可选项**：每季度、每次升级前后、以及任何备份链变更后执行。两个平台脚本任选其一（Windows 用 `.ps1`、Linux/macOS/CI 用 `.sh`），两者等价。业务断言统一在 `deploy/restore-check.sql`。

### 升级、恢复与回退演练

1. 在目标环境的隔离副本上冻结写入，记录当前应用版本与 Flyway 版本，保存升级前的归档。保存当前应用包及其配置版本。执行升级时使用 [双实例部署手册](HORIZONTAL-SCALE.md) 的停写、迁移和启流顺序。
2. 检查应用健康、登录和关键页面。抽查迁移前已有的遥测、账单与工单，再走一笔签认、工单验收和收款流程。升级后再生成一份归档。
3. 用与源库匹配的 PostgreSQL 和扩展，在新临时集群内分别恢复两个归档。`deploy/verify-db-archive.ps1` 启动只监听本机的临时集群，执行完整 `pg_restore`，校验 Flyway 版本和失败记录。可通过 `-CheckSql` 运行本地断言，例如核对签认类型和收款合计。TimescaleDB 归档需指定源扩展版本，遇到自定义作业角色时通过 `-SourceJobRole` 提供角色名。脚本保留证据目录并在结束后停止临时集群。
4. 用证据目录下 `pgdata` 重启升级前的临时集群，继续绑定本机地址。TimescaleDB 集群启动时需再次传入 `-c shared_preload_libraries=timescaledb`。归档恢复跳过原对象所有权和授权，使用旧应用的账号读回时，先为隔离库配置该角色和所需权限。将旧应用包指向隔离库，验证健康和业务读回，记录恢复耗时和恢复的数据时间点，与交付约定的 RTO、RPO 核对。生产回退前冻结新写入，保存升级后归档，核对切换后新增的业务流水，经现场发布负责人批准后再切换。

```powershell
# Windows（PowerShell）
.\deploy\verify-db-archive.ps1 -PgBin 'C:\pgsql\bin' -Archive 'D:\rehearsal\before.dump' `
    -EvidenceDir 'D:\rehearsal' -ExpectedVersion 80 -TimescaleVersion '2.32.0' `
    -SourceJobRole energy -CheckSql '.\deploy\restore-check.sql'
```

```bash
# Linux / macOS / CI（bash）
./deploy/verify-db-archive.sh \
    --pgbin /usr/lib/postgresql/16/bin \
    --archive /backups/energy_ems_20260101.dump \
    --evidence-dir /tmp/restore-evidence \
    --expected-version 87 \
    --timescale-version 2.32.0 \
    --source-job-role energy \
    --check-sql deploy/restore-check.sql
```

- **必须给 `-SourceJobRole` / `--source-job-role`**：源库有自定义作业属主（本机是 `energy`）时，隔离集群缺该角色会让 `pg_restore` 在 COPY `bgw_job` 阶段失败。脚本以 `NOLOGIN` 建出这些角色。
- **禁止 in-place 恢复**：不要对现有库用 `pg_restore --clean`。TimescaleDB hypertable 的 `_timescaledb_internal._hyper_*` chunk 触发器在重建时大量报 `relation does not exist`（实测 164 处），并最终造成 Flyway 历史与 schema 状态撕裂。必须在全新隔离集群恢复。
- 示例版本来自本机演练。运行时使用实际归档、Flyway 版本及 TimescaleDB 版本，`EvidenceDir` 指向已存在的隔离目录。脚本成功后会打印证据目录与 `flyway=<v> failedMigrations=0`，失败则退出码非 0 并打印原因。

**多活/读写分离/WAL-G**：生产基础设施项，依赖部署环境（PLAN 启动条件 2）。单库阶段不建议预建——拆库时按 ADR 决策。

### 迁移校验和变更的处置（V86，2026-12-08）

`V86__telemetry_ingest_idempotency.sql` 在 2026-12-08 改过内容（TimescaleDB 兼容；独立复审后又加固了异常诊断与压缩作业暂停，**当日共两次内容变更，校验和变了两次**），**迁移校验和随之变化**：

- **已应用过旧版 V86 的库**（本分支自建的开发/演练库）启动会报 `Migration checksum mismatch`；旧版 V86 在 TimescaleDB 2.17.x 上建唯一索引失败时，历史表里还会留下一行 `success = false` 的失败记录，同样要求先处置再启动。
- **生产基线 main 最高 V59**，从未应用过 V86，不受影响；未应用过 V86 的新库直接正常启动。

处置顺序（先备份 → 再改历史表 → 最后启动）：

1. 备份目标库（`deploy/backup-rotation.ps1` / `deploy/backup-rotation.sh`），确认归档可恢复。
2. 查当前历史状态：

   ```sql
   SELECT installed_rank, version, checksum, success
   FROM flyway_schema_history
   WHERE version = '86';
   ```

3. 处置，二选一：

   - **有 Flyway CLI（推荐，版本须与平台同大版本：平台用的是 flyway-core 12.4.0）**：

     ```bash
     flyway -url=jdbc:postgresql://<host>:5432/<db> -user=<user> -password=<pwd> \
       -locations=filesystem:./backend/src/main/resources/db/migration repair
     ```

     `repair` 只重算校验和并清理失败迁移记录，**不改库结构**。
   - **无 CLI 时的兜底（仅适用于本仓库 V86 这一条）**：删掉 V86 的历史行，让平台下次启动重跑 V86。V86 是幂等的（去重 DELETE 只保留一行、`CREATE UNIQUE INDEX IF NOT EXISTS`、写入侧 `ON CONFLICT … DO NOTHING`），重跑不产生副作用：

     ```sql
     DELETE FROM flyway_schema_history WHERE version = '86';
     ```

     重跑前确认三件事：① 已备份；② 目标库若是 TimescaleDB 2.17.x 且已有 90 天历史数据，重跑要走「解压全部压缩块 → 关压缩 → 建索引 → 恢复压缩与策略」路径，长事务 + 表锁 + 解压后的额外磁盘占用，**须在维护窗口执行并预留磁盘余量**（TimescaleDB 2.32+ 直接建索引，无此代价）；③ 迁移期间不要有别的实例在写同一个库（迁移自身会暂停该表的后台压缩作业并在结束时还原调度状态，其它实例的写入不受此保护）。
4. 启动平台，确认日志出现 `Successfully applied 98 migrations to schema "public", now at version v100`，且无 checksum 报错。
5. 核对唯一索引在位（索引名在迁移文件里固定）：

   ```sql
   SELECT indexname FROM pg_indexes WHERE indexname = 'uk_telemetry_frame';
   ```

## AI 策略服务（M4.4）

`StrategyService`（V9 表 dispatch_strategy / strategy_evaluation）：

- **生命周期**：draft → canary（1-99% 灰度，hash 分流稳定）→ active（同站唯一，旧版自动 retired）→ retired
- **回滚**：任意历史版本复活接管，现行退位
- **离线评估**：窗口套利对比基线，改善% 精确计算落库；提升>0 才建议灰度推进
- **执行引擎灰度（2026-11-02）**：`StrategyExecuteService` 同拍拉取 active+canary，同站取版本号最大的 canary；
  `hash(sn)%100 < canaryPct` 的 PCS 归 canary，其余归 active，两边互斥不重叠（`StrategyCanarySplitTest`）。
- **RL 预留**：strategy_type=rl 字段就绪；Gym 环境/在线 A/B 属数据积累后二期（PLAN 风险表：冷启动不足先规则）

## AI 预测与运营诊断（2026-11-02）

**如实口径**：本项目 AI 是「统计/规则预测 + 大模型诊断」，**不是训练出的机器学习模型**；不宣称气象预测或强化学习在线决策。

- **负荷预测**（`LoadForecaster`）：遥测逐日逐小时均值 → 按工作日/周末分型 → 近端指数加权（衰减 0.7）；
  同期样本 <2 天退化近 7 天加权。返回 `basis`（weekday-weighted / weekend-weighted / recent-weighted）与样本天数。
- **光伏预测**（`PvForecaster`）：优先历史实发校准（≥2 个有发电日，剔除离线零日，截断到装机容量），
  不足退回钟形理论曲线，`basis=history-calibrated|theoretical` 如实标注。
- **回测准确率**（`GET /api/ai/forecast/accuracy`）：用昨日之前数据预测昨日，对比昨日实测算 MAPE；
  实测为 0 的小时跳过（夜间/停机），无可比小时返回 `null` 而非 0。
- **调度建议**（`DispatchOptimizer`）：TOU 推导谷/峰与价差；放电按「负荷预测 − 光伏预测」净负荷逐小时封顶，
  避免倒送电网高估套利；无负荷历史时退回额定比例。
- **运营诊断**（`POST /api/ai/insight`）：聚合近 7 天收益、在途告警、次日预测与调度建议为事实表，
  经 OpenAI 兼容网关（默认本机 Magpie，`energy.ai.llm.base-url`）生成诊断；事实表随结果返回可逐条对照；
  10 分钟缓存；未配置时返回「未启用」。发送内容不含用户/口令/设备凭据。
- **配置**：`energy.ai.llm.{base-url,model,api-key,timeout-seconds}`；生产启用前需评估数据出境合规。


## 前端 i18n 基座（M4.5）

`frontend/src/locales/`：zh-CN（源）/en 双包，`t()` 三级回退（当前→中文→key 兜底不空白），`setLocale` 持久化 localStorage，Element Plus locale 联动。页面文案按模块渐进迁移（TECH-DEBT 记录节奏）。

## 部署清单（生产上线前核对）

- [ ] TimescaleDB 生产实例 + 压缩策略生效验证（V5 路径 A）
- [ ] 数据库应用账号：非超级用户、非表 owner（RLS 生效前提）
- [ ] V13 索引在生产执行时改 `CREATE INDEX CONCURRENTLY`（迁移文件内建索引为普通式，表大时会锁写；dev/空表无影响）
- [ ] V86 迁移校验和变更（2026-12-08，TimescaleDB 兼容 + 复审后加固，**当日两次内容变更**）的库级处置：**已应用过任何一版旧 V86 的库**（分支自建的开发/演练库）启动前先 `flyway repair`（无 Flyway CLI 时删 `flyway_schema_history` 里 `version='86'` 的行让平台重跑，V86 幂等）；TimescaleDB 2.17.x 且已有 90 天历史数据的库须留维护窗口 + 磁盘余量。生产基线 main 最高 V59，不受影响。详见「迁移校验和变更的处置」
- [x] EMQX 设备认证/授权：回调端点为 `/api/device-auth/emqx/authn`（认证）与 `/api/device-auth/emqx/authz`（授权），设备凭据 = SN + API-Key；主题授权按 `energy/{sn}/telemetry` 发布、`energy/{sn}/command` 订阅收紧，回调未命中即拒绝（`no_match = deny`）——配置件 `deploy/emqx/emqx.conf`（include `emqx-auth.hocon`）已由 compose 挂载生效；回滚 = 删除 compose 中 emqx 服务的两行 volumes（**匿名可发布的风险随之回来，回滚须同步收紧网关**）
- [ ] EMQX 设备端凭据轮转机制：device_api_key 支持 rotate 接口，生产建立季度轮转 + 泄露即时 revoke 流程
- [ ] Redis/PG 凭据走环境变量（备份脚本 PGPASSWORD 同）
- [ ] Swagger/Swagger UI（springdoc） 与 actuator 已在 application-prod.yml 关闭/收紧（springdoc 禁用、exposure 仅 health），部署后抽验 `/doc.html`、`/v3/api-docs` 返回 404
- [ ] nginx 安全头（X-Frame-Options/X-Content-Type-Options/Referrer-Policy）与 2m 上传上限已随 deploy/nginx.conf 生效，`curl -I` 抽验
- [x] 生产基线隔离（复核 R01）：`application-prod.yml` 置 `flyway.placeholders.prodBaseline=true` → V73 迁移停用默认凭据超管（admin/admin123）并精确清除 V4 演示业务数据；**首管管理员由受控流程产生**（模板 `deploy/sql/bootstrap-admin.sql.example`，授权流程内执行后清除口令痕迹）；存量库升级经 Flyway 校验，真实数据保留
- [ ] Prometheus 抓取 + Alertmanager 告警路由配置（配置件已就绪：`deploy/monitoring/`——prometheus.yml + alerts.yml + rules-test.yml + grafana 面板；生产默认只暴露 health，启用监控时由部署环境变量放开暴露面，Prometheus 内网直连后端端口，公网侧 nginx 显式 404 掉 /actuator）
- [ ] 备份任务计划 + 首次恢复演练（安装器已就绪：`deploy/install-backup-task.ps1` 幂等注册每日 02:00 计划任务；权限建议 -TaskUser LocalService + 备份目录写 ACL + PG 只读备份角色，SYSTEM 为备选）
- [ ] EMQX 回调端口核对：仓库默认回调 `http://energy-admin:8082/...`（与 compose `SERVER_PORT=8082` 对齐）。**存量环境迁移注意**：若后端自定义监听非 8082（或 Dashboard 手工创建过认证器/授权源——Dashboard 配置不随仓库文件更新），更新挂载配置前先核对后端实际监听端口与两条回调 URL，更新后做一次设备认证冒烟（错误 SN/API-Key 应被拒、正确凭据可连）；k8s 形态经 Service 端口 8080（见 k8s/configmap-emqx.yaml 头部说明）
- [ ] M3.3 发票/税务实施前业务签字（卡点 1）
- [x] CI：`.github/workflows/ci.yml`（后端 `mvn clean verify` UT+IT 全量 + 真实 Redis service；前端 vitest + 类型检查 + build；mobile 类型检查 + H5 构建；监控规则 promtool check/test；UT+IT 双报告上传；无全局 paths 过滤——纯前端/mobile PR 同样触发对应检查；Zonky 进程内 PG，runner 免 Docker）——远端仓库接入后即生效

## 积木授权运营手册（2026-11-05，随复审二轮收敛更新）

### 角色与门禁（谁能做什么）

| 操作 | 接口 | 权限 |
|---|---|---|
| 查看积木清单 | GET /api/licenses/catalog | 平台角色（SUPER_ADMIN 或 admin 角色码） |
| 查看授权状态 | GET /api/licenses/status/{tenantId} | 本租户自查；SUPER_ADMIN 可查任意租户 |
| 签发激活码 | POST /api/licenses/generate | **仅 SUPER_ADMIN**（平台侧计费动作） |
| 激活 | POST /api/licenses/activate/{tenantId} | 本租户自助（激活码绑定签发租户，跨租户拒收）；SUPER_ADMIN 可代激活 |
| 直接开通/吊销 | POST /api/licenses/grant、/revoke | **仅 SUPER_ADMIN**（开通权下放=计费绕过，复审 P1-2 收敛） |

前端「积木授权」页：签发/开通按钮仅超管可见（isSuperAdmin）；租户管理员保留状态查看与自助激活。全部写操作经 @OpLog 落操作日志（签发/激活/开通/吊销）。

### 运营约定（重要）

1. **新建租户种子必含 admin 积木行（FREE）**——否则该租户连自助激活入口都被模块拦截器 403（激活接口归 admin 模块门）。
2. **激活码绑定租户**：签发时必选目标租户，码只能被该租户激活；旧格式码（无绑定）激活会 400 提示重签。
3. **激活码不缩短既有授权**：重放更早到期的码不会把租户已有长授权改短（SQL GREATEST 保留）；缩短/收回只能走吊销。
4. **签名密钥**：生产必须配置 `energy.license.secret`（≥32 字符，不足启动 fail-fast；`openssl rand -base64 32` 生成）。未配置=启动随机，重启后未激活的码作废（已激活落库不受影响）。
5. **到期提醒**：平台概览「授权到期提醒」含 30 天内到期与已过期未续的行（已过期标红）；到期租户 API 立即 403（文案区分未开通/已过期请续费），菜单同步隐藏。
6. **授权定位如实声明**：商业软保护（防误用/续费对账），非防破解边界——私有化客户拿得到 DB。

## OCPP 运营边界（V94）

- 网关：Compose 与 K8s Web 网关已转发 `/ocpp/` WebSocket。生产入口必须配置受信证书并强制 WSS；设备侧需验证握手、心跳与重连。
- 权限：`/admin/ocpp` 与 OCPP 管理/命令 API 仅 `SUPER_ADMIN`。模块目录、菜单种子和角色门已收敛。
- 数据：V94 为 `charge_session.ocpp_transaction_id` 建唯一部分索引，并为 OCPP 补偿增加尝试数；升级演练需覆盖 V91→V94。
- 备份：OCPP 事务、回执与充电会话包含计费证据，备份恢复断言应覆盖月单、收款和 OCPP 结算一致性。
- 多实例：OCPP 长连接不做共享订阅；远程命令必须路由到持有连接的实例。当前未验收跨实例命令路由。
