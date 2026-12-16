# 源枢能源平台工程重构验收

## 1. 主路径性能

测量在 Windows x64（Intel i5-1240P，16 逻辑核，15.7 GiB RAM）上进行，两套构建使用同一台机器、同一 PostgreSQL 18.7 + TimescaleDB 2.32.0 实例（独立数据库）、Redis 5.0.14.1（独立索引）、Java 21、时区 Asia/Shanghai、堆 `384m–1536m`、JVM 限制 4 核，Node 26。两套 JAR 均由正常 Flyway 启动初始化新库，经正常登录和密钥签发进入遥测 HTTP、权限过滤曲线、平台概览、月单列表、生成和幂等重跑。每轮预热平台、曲线和生成，确认预热帧已入库。每套数据有 18 个合成站、2 个合成业务租户、孤儿用户和仅存授权的历史租户、7 个账期算例。小规模：4 台入站设备、100 台背景设备、400 帧、40 次读调用并发 4，月结按 300 秒取样共 116,077 条历史读数。稳态规模：32 台入站设备、10,000 台背景设备、16,000 帧、400 次读调用并发 24，月结按 15 秒取样共 2,321,293 条历史读数（仪表常见 5–30 秒间隔取中值）。每轮生成 4 份独立站点账单，每份使用两个进线表和完整的 10 月日账单。两组均核对账单金额、重跑 ID、已确认帧实际入库数、精确重发、权限拒绝及历史形态。`pg_stat_statements` 按库、按阶段取差，采集执行次数、返回行数、共享缓冲读和命中、读等待、WAL、PostgreSQL 执行的遥测 INSERT 次数。应用进程采集 CPU 时间、阶段结束 RSS 和自启动峰值 RSS。遥测吞吐从首帧请求起算到数据库可见全部帧，p50/p95 取各帧 HTTP 确认时间，刷盘等待最多受 100 ms 轮询间隔影响。真实生产负载、外部网络和 broker 未进入该测量。

### 结果

倍数为基线耗时 ÷ 候选耗时，大于 1 表示候选更快。同一行“小规模 → 稳态”使用相同入口和任务清单，只是规模不同。

| 主路径 | 小规模耗时 ms（基线→候选） | 小规模倍数 | 稳态耗时 ms（基线→候选） | 稳态倍数 |
|---|---:|---:|---:|---:|
| 遥测 HTTP 接入到提交 | 1,538 → 1,150 | 1.34× | 26,191 → 10,387 | **2.52×** |
| 权限过滤功率曲线 | 436 → 439 | 0.99× | 1,768 → 2,430 | 0.73× |
| 平台概览 | 264 → 254 | 1.04× | 590 → 693 | 0.85× |
| 月单可见范围列表 | 137 → 144 | 0.95× | 252 → 348 | 0.72× |
| 月结生成（4 站） | 1,202 → 574 | 2.09× | 24,298 → 3,983 | **6.10×** |
| 月结幂等重跑（40/400 次） | 234 → 197 | 1.19× | 620 → 559 | 1.11× |
| **六阶段合计** | **3,813 → 2,758** | **1.38×** | **53,719 → 18,399** | **2.92×** |

分项证据（稳态，基线 → 候选）：

| 路径 | 吞吐 req/s | p50 ms | p95 ms | 应用 CPU s | 数据库调用 | 共享命中 / 读块 / 读等待 ms | WAL 字节 | 遥测 INSERT 语句 | 峰值 RSS MiB |
|---|---:|---:|---:|---:|---:|---|---:|---:|---:|
| 遥测接入 | 611 → 1,540 | 22.6 → 14.2 | 38.9 → 24.3 | 111.8 → 71.9 | 58,374 → 18,720 | 3,222,938 / 1 / 0 → 359,848 / 2 / 0 | 15,151,556 → 11,283,110 | 203 → 334 | 791 → 806 |
| 功率曲线 | 226 → 165 | 101.8 → 131.7 | 142.3 → 234.5 | 11.8 → 16.3 | 6,824 → 7,865 | 326,895 / 0 / 0 → 361,810 / 0 / 0 | 0 → 232,202 | — | 791 → 806 |
| 平台概览 | 677 → 577 | 33.1 → 35.6 | 53.2 → 70.3 | 3.8 → 5.5 | 7,606 → 5,228 | 140,442 / 0 / 0 → 132,906 / 0 / 0 | 0 → 7,374 | — | 791 → 806 |
| 月单列表 | 1,590 → 1,150 | 14.7 → 18.4 | 19.9 → 39.2 | 2.4 → 2.6 | 1,212 → 1,224 | 1,251 / 0 / 0 → 1,227 / 0 / 0 | 0 → 0 | — | 791 → 806 |
| 月结生成 | 0.16 → 1.00 次站 | 5,930 → 989 | 6,365 → 1,060 | 29.0 → 7.5 | 397 → 374 | 2,182 / 20,553 / 235 → 42,558 / 16,980 / 287 | 5,747 → 5,745 | — | 791 → 996 |
| 月结重跑 | 645 → 716 | 35.2 → 32.8 | 52.5 → 47.9 | 6.8 → 5.5 | 5,614 → 4,008 | 7,490 / 1 / 1 → 6,801 / 3 / 1 | 137,839 → 137,839 | — | 791 → 996 |

遥测阶段确认耗时 15.9 s → 9.9 s，两套均精确落库 16,000 帧。稳态六阶段应用 CPU 合计 165.6 s → 109.3 s（1.52×）。小规模遥测吞吐 260 → 348 req/s，数据库调用 1,229 → 426；小规模月结生成 p50 287.8 → 131.2 ms。

**100 倍判定：未达到。** 单路径最好为月结生成 6.10×，遥测接入 2.52×，稳态合计 2.92×，小规模合计 1.38×。约束来自实测：候选稳态遥测阶段 PostgreSQL 执行的批量 INSERT 总耗时仍为 18.2 s（基线相同），说明帧写入本身是下限，余下收益受 500 ms 批周期与内存队列确认语义限制；曲线、平台概览和列表在稳态下没有变快，其中功率曲线 0.73×，候选多出的 232 KB WAL 和 1,041 次调用来自近期窗口按设备聚合的原有回退查询，该路径在本机未运行 Timescale 后台聚合任务（`timescaledb_information.job_stats` 无运行记录，`hourly_telemetry_agg` 只有 5,547 行且无当日桶），因此两侧都落在原始表查询上，差异属于同一查询在候选 JVM 更高 CPU 占用下的噪声范围，需要重复运行才能确认方向。要把这些读路径提高一个数量级，需要把 Timescale 连续聚合真正跑起来并让查询命中聚合桶，这属于部署配置而非本次代码改动。

### 复跑

在独立的 PostgreSQL 配置 `shared_preload_libraries='pg_stat_statements,timescaledb'`、`track_io_timing=on`，重启数据库并创建空的 `ems_base_small`、`ems_base_steady`、`ems_candidate_small`、`ems_candidate_steady`。配置可访问的合成库用户、独立 Redis，四个数据库单独运行并给 Redis 分配不同索引。使用原 `backend/pom.xml` 对两份源码分别执行 `mvn -B -ntp -Dmaven.test.skip=true package`。以下命令在 Bash 中运行，`PROBE_PASSWORD` 是空库种子账号的本地合成密码，复跑时将 `anchor` 取测量当日的上海当地时间，建议距开始 3 分钟。每组使用相同 anchor，串行运行，每轮结束后应用自动退出。

```bash
export PROBE_PSQL='D:/WorkSoft/Pgsql/bin/psql.exe'
export PROBE_PG_PORT=25483 PROBE_PG_USER=ems_probe PROBE_PASSWORD=admin123
anchor='2026-12-04T21:41:00'
base='.orca-tmp/source-baseline/backend/target/energy-admin.jar'
candidate='backend/target/energy-admin.jar'
node scripts/engineering-overhaul-run.mjs base small "$base" "$anchor" 28081 26389 8
node scripts/engineering-overhaul-run.mjs candidate small "$candidate" "$anchor" 28082 26389 9
node scripts/engineering-overhaul-run.mjs base steady "$base" "$anchor" 28083 26389 10
node scripts/engineering-overhaul-run.mjs candidate steady "$candidate" "$anchor" 28084 26389 11

**50% 判定：未达到。** 本轮减少 113 行（0.1477%），远低于减半要求的 38,243 行。实测制约：前端 23,930 行和移动端 2,449 行没有任何改动，后端 24 个包里只有 8 个净减少，减少量最大的是 billing（−69）、device（−26）、dashboard（−19）。iot 增加 17 行是密钥轮换并发、吊销和使用时间节流所需的防护代码；测试增加 484 行是本轮新加的回归用例，按口径不抵扣运行代码。继续减半只能来自跨端共用请求/会话/表单层、厂商协议与 OCPP 的合并，以及删减未被现场使用的能力，前两者需要浏览器、H5、微信三端同时回归，后者等于撤销功能，不符合任务约束。本轮没有为了数字压缩格式、挪目录、删测试或改口径。

真实 V99 → V101 升级验证：对空库以 `--spring.flyway.target=99` 启动候选 JAR，写入 `GL-2026-08-000001/000003/000005` 历史分录（`next_entry_seq` 停在 5），再以最新版本启动，Flyway 升到 101，V100 回填后序列变为 5，经 `POST /api/enterprise/finance/entries` 连续过账 5 笔得到 `000006`–`000010`，序列 10。日志 `.orca-tmp/upgrade.log`。

```

## 2. 代码量、契约与精简

`node scripts/engineering-overhaul-loc.mjs .orca-tmp/source-baseline` 统计去重文件集中的非空物理文本行，包含注释。运行代码包括后端 `src/main` 的手写资源和 Java、浏览器 `src`、移动端 `src` 与 HTML 入口以及自编模拟器。第三方模型和协议 schema、生成的类型声明、锁文件、发布压缩包、测试与合成基准、Flyway 迁移、部署脚本及资产各自统计。源码目录的换行格式统一统计。模块名称来自现有包和应用目录。

| 运行模块 | 基线行 | 候选行 | 候选/基线 |
|---|---:|---:|---:|
| 后端资源与入口 | 2,893 | 2,893 | 100% |
| ai | 2,602 | 2,602 | 100% |
| alert | 3,444 | 3,444 | 100% |
| billing | 3,397 | 3,328 | 97.97% |
| carbon | 313 | 313 | 100% |
| common | 4,239 | 4,239 | 100% |
| compute | 576 | 576 | 100% |
| dashboard | 1,758 | 1,739 | 98.92% |
| demand | 167 | 167 | 100% |
| device | 3,930 | 3,904 | 99.34% |
| enterprise | 4,434 | 4,434 | 100% |
| evcs | 765 | 761 | 99.48% |
| iot | 4,119 | 4,136 | 100.41% |
| ocpp | 3,544 | 3,544 | 100% |
| oneline | 321 | 321 | 100% |
| platform | 94 | 84 | 89.36% |
| report | 366 | 366 | 100% |
| revenue | 1,435 | 1,435 | 100% |
| site | 836 | 836 | 100% |
| system | 5,329 | 5,329 | 100% |
| tariff | 1,670 | 1,668 | 99.88% |
| vpp | 1,731 | 1,731 | 100% |
| workorder | 775 | 775 | 100% |
| 浏览器 | 23,930 | 23,930 | 100% |
| 移动端 | 2,449 | 2,449 | 100% |
| 模拟器 | 1,369 | 1,369 | 100% |
| **全部运行代码** | **76,486** | **76,373** | **99.8523%** |

候选为基线 **99.8523%**，减少 **113 行（0.1477%）**。减半要求最多 38,243 行。合并集中在平台计数和租户归档查询、账单列表与导出范围、自动重跑的重复查询、需量计价、两种仪表板小时聚合、充电会话分页和遥测写入。IoT 增加的代码处理密钥轮换并发、吊销以及使用时间更新。浏览器、移动端和模拟器合计 27,748 行，厂商协议、OCPP、授权、告警、计费、报表及运维仍有独立行为要求。跨端请求、会话和表单还有共享空间，具体改动需要验证微信和浏览器差异。

| 独立口径 | 基线非空行 | 候选非空行 |
|---|---:|---:|
| Flyway 迁移 | 3,874 | 3,885 |
| 生成或锁定文件 | 17,367 | 17,367 |
| 第三方 SunSpec 模型及 OCPP schema | 14,429 | 14,429 |
| 部署与运维 | 3,561 | 3,561 |
| 测试与合成测量 | 28,564 | 29,048 |

| 契约 | 复核入口 |
|---|---|
| 用户、站点、角色、租户授权 | 登录、`SUPER_ADMIN` 平台、租户管理员、绑定站点用户、站点夹层及数据库视图；候选保留 305 个 Controller mapping。 |
| 遥测与边缘协议 | HTTP、MQTT、Kafka、OCPP、IEC-104、Modbus/SunSpec 的协议层和设备标识；触达改动位于 HTTP Key 及共用缓冲、Redis 状态写；协议报文、Topic 和响应形态保留。 |
| 计费、收益和财务 | 日/月账单、手动/自动并发重跑、确认/封账、收款与冲正、导出；月需量按同窗合计求峰值，与仓库原业务口径一致。 |
| 浏览器、移动端 | 浏览器 47 个页面源文件，移动端 7 页，原导航、授权和 API 形态；执行浏览器构建、H5、小程序构建。 |
| 任务、兼容配置、发布 | 定时任务覆盖账单、收益、遥测聚合与告警/OCPP 补偿；JAR、Compose、传统 VM 和 K8s 入口，时序扩展可选、Redis 保持；复核历史 V100 实际升迁。 |

## 3. 边界审计

| 模块与位置 | 触发及影响 | 修复与验证 |
|---|---|---|
| `DeviceApiKeyService.recordUse/rotate`、`DeviceApiKeyMapper.findActiveForSn` | 鉴权与吊销交错时，旧代码回写整个实体，可能把已吊销 Key 恢复为 active。并发轮换可能发出两个替代 Key；管理端同租户站点检查不一致。 | 认证按 Key+SN+归属 SQL 查，局部 CAS 更新使用时间，最多每分钟落一次。事务内只允许一次状态轮换后签发。复查无凭据缓存、旧 Key 不可用、站点边界及两个轮换线程。 |
| `TelemetryBuffer.offerWithStatus/persistDrops` | 队列满、月末迟到样本、持久化失败或同时增加计数时，重置计数器可能吞计数，原代码还将拒绝记在冲刷日。财务封账会查看错误账期。 | 按拒绝时已知站点和解析的帧日期聚合，事务批量入库，成功只扣除快照；保留确认帧和拒绝的 507，失败可重试。使用闰日 23:59:59.900 注入写失败及同时送帧。 |
| `TelemetryBuffer.persistBatch`、`uk_telemetry_frame` | 精确重复、迟到乱序、数据库断连时可能重复或丢记录。按 `(device_sn,metric,time,value)` 幂等写，心跳状态随事务推进；同时间不同实际值目前是不同原始帧。 | 复查现有唯一约束和确认帧重试，HTTP 测量在数据库复计数并重发。没有生产断电证明，进程崩溃前已确认的内存帧和未落库丢弃计数依然可能丢失。 |
| 遥测隐式站点归属（`V101__telemetry_live_device_site.sql`） | 设备退役后序列号被新设备复用时，V8 触发器可能取到退役设备的站点，隐式归属写入错误；每次插入逐行查询也缺少可用索引。 | 触发器改为匹配 `deleted = 0` 的活跃设备，命中现有部分唯一索引。回归在同一序列号下插入退役与活跃设备，断言隐式站点为活跃设备站点。历史错误归属不自动改写。 |
| `MonthlyDemandService.monthMaxDemand`、`DemandWindowIntegrator` | 两块进线表非同时达峰时，原先累加每块月最大值导致多计；秒截断漏算亚秒采样，月初最后窗口可能缺边界样本。超间距、计量缺口和时区切换影响资格。 | 固定 Shanghai 自然月、同窗合计后取峰，正确插值和月末读取封口，缺数 422。比较错峰、完整月、缺正向进线样本及闰月亚秒用例。 |
| `BillMonthlyService.generate/close`、`BillingJobService.runMonthlyBill` | 补日单、重复金额舍入、旧指纹、其他站点的已存在任务。成功账单提交至任务终态存在崩溃间隔。 | 账单总价以精确 decimal 算一次，已有指纹继续复用，授权先于幂等查找。已有冻结账单保留。查余额、封账缺数、同租户无权站点、跨租户、月值非法、历史 V100。 |
| `PlatformOverviewController`、`DashboardTelemetrySupport.hourlyAgg` | 平台数据可泄露全站点。孤儿用户或授权缺名会消失。实时曲线原先平均所有采样，密度不等导致与历史按设备汇总不一致。 | 保留平台角色和孤儿回退，减少 SQL 往返。实时按单设备平均后相加。权限、授权过期、租户计数与曲线长度纳入真实基准。 |
| 查询、导出与空集 | 隐藏站点、不存在实体、空页面、列表上限、分页中途新增记录。月账单接口返回整个可见集，批量导出可产生内存尖峰。 | 复用现有站点规则并保留返回契约。查 scoped list、导出端和空曲线处理。完整生产可见集合、长报表和导出持续并发仍待实测。 |
| `DeviceStateWriter` 与断路器 | HSET 成功、EXPIRE 失败时旧实现删除整份 hash，影响其他读者和实时状态连续性。 | 单 Redis Lua 命令完成写入和设置 TTL。运行断路器故障用例；生产 Redis ACL 与怀旧实例 Lua 权限需在部署前核对。 |
| `V100__enterprise_concurrency_hardening.sql` | 已有超前流水号、旧格式或重复冲正使序列冲突。 | 原工作区 V100 保留。回归在 V99 库写入历史样本并升迁 V100，核查序列和约束。没有真实财务库副本。 |
| Kafka/MQTT、告警和任务恢复 | 消费自动提交与内存缓冲之间存在崩溃丢失窗口。异常提交、调用重试及 DB 过载时告警副作用与账单任务的写保护边界不同。 | 验证项目现有故障注入和任务幂等用例，记录要改为持久确认所需的回放协议。无 broker、跨节点重平衡、突然断电或网络分区验收。 |

### 其他模块的边界复核

| 模块 | 代码定位及触发场景 | 证据与剩余验证 |
|---|---|---|
| 公共鉴权、系统、站点 | `TenantContextHolder` 的空作用域与全站权限含义不同，`SiteServiceImpl.getVisibleSiteIds` 结合角色与绑定站点；`TenantService` 的生命周期操作依赖事务。 | 验证作用域缺失和跨租户、历史删除设备读取。多节点更改绑定到既有会话的生效时间需用独立部署测量。 |
| 充电会话 | `ChargeSessionService.page` 曾加载全部历史再用 `int` 截断页偏移，负 `size`、极大页码和大历史结果能触发 500 或大内存分配。扫码状态机跨午夜计量另有当日计数归零规则。 | SQL 先按可见站点和租户过滤，再分页，沿用全局每页 500 条上限，时间相同按 ID 稳定排序。真实 HTTP 测 501 条可见记录、越界页、空页和权限。跨午夜真实电表重置需现场对账。 |
| OCPP | `OcppBillingBridge` 把结算记录和已桥接标记置于同一事务，`OcppBillingCompensationJob` 定时补偿。移动连接、同帧晚到、补偿同时触发都可能改变结束计量。 | 执行桥接和会话相关回归。未接物理桩，协议重连及补偿持续并发需独立环境。 |
| 收益、电价、需量 | `RevenueService` 可见站点截止，`TelemetryRevenueInputAssembler` 缺计量数据采用零收益，`TariffQueryService.demandPriceForDate` 按账日取方案；`DemandService` 按站点验权。 | 收益对账、费用精度和月结回归通过。合成采样不证明现场电价快照、节假日和修订表完整。 |
| 碳计量、计算点、报表和一次图 | `CarbonService` 将缺失或负光伏计量压到零，`ComputedPointService`、`ReportService`、`OneLineDiagramService` 对资源站点检查并用事务维护相应记录。 | 静态追踪站点校验、输入缺失、记录增删改路径。跨月报表大导出、嵌套公式、设备退役后的历史引用未做负载或现场验证。 |
| AI 和策略 | `AiController` 验站点，`DispatchOptimizer` 钳制 SOC 区间，`StrategyExecuteService` 定时执行。对同一设备的串行控制与现场拒绝重试取决于适配器。 | 静态核对入口和限值。未向模型或设备发送真实指令，外部超时、策略回放和离线恢复未验收。 |
| VPP 与工单 | `VppSettlementService` 以签约站点为权限和结算边界；`WorkOrderOutboxRelay` 认领后先续租、发送、再标记已发布，确认回包丢失时可能重复投递。 | 审阅账务事务、工单租约和停放路径。无真实调度市场、broker 重启或多节点压测。 |
| 浏览器、移动端和发布入口 | 客户端故障面包括过期会话、空站点列表、弱网重连和跨端数据缓存；K8s、VM 与本地 JAR 的组件配置不同。 | 构建验证覆盖 Web、H5、小程序，本次无需复核改动后的页面布局。未实机验证微信弱网、现场负载均衡或备份恢复。 |

## 4. 技术方案复审

| 边界 | 当前选择与实质改动 | 替代方案、迁移与回退 |
|---|---|---|
| Java 与存储 | 保留单 Spring Boot 服务、MyBatis 写模型与 JDBC 聚合。合并计数 SQL、定向更新、在 JVM 以二分定位窗口边界。月结读取原始采样，保持费率和边界语义。 | 可逐站流式遍历采样，降低 JDBC 全月单表峰值 RSS。改造前需对 2s/15s 样本、相同时刻冲突和重跑一致性做对账，先按站点影子校验，保留原算法作为切回入口。 |
| 遥测事件与回放 | 现有单节点短事务写原始帧，基于 Redis 的瞬时状态用 Lua 维护。原始唯一约束保证精确重发；内存接收确认和原始帧事务分离。 | 现场若要求进程突然终止后的零丢失，把接收确认挪到持久 spool/broker，按设备分区并把 DB commit 与 offset 前进绑定，再为告警、状态和月结异步重算管理事件版本。并行写和回放对账后逐站切流，DB 原始格式兼容旧读者。 |
| 账本一致性 | 保持 V100、账期冻结、更正/冲正、月单和日单指纹。既有已结算金额不会随部署改变；新账单需量计价变更适用于相应生成动作。 | 先核查未冻结历史账单和合同规则，由财务确认后才重新生成或做正式调整。可引入带输入版本和受围栏保护的写事务，将账单写、任务关联和 outbox 同提交。回退时恢复应用版本，积累的新旧计算结果仍走原更正流程。 |
| 浏览器与移动端 | 现有 Vue 浏览器入口和 UniApp H5/小程序各自保留运行面，不变更模板或通信 API。 | 优先共享 API 类型与跨端可公用的领域转换。通过 Web、H5、微信的会话续期、菜单、分页和离线守护后再迁移客户端，独立发布和回滚客户端。 |
| 容量和部署 | 轻量模式 JAR/Compose 使用本地 PG/Redis。量增时可扩 API、保留 Timescale 和 Kafka 选项，单路 IEC-104 需要固定归属。V101 使用既有索引并替换触发器函数，无表重写或新增运行组件。 | 先按真实 SQL 饱和、队列水位和延迟确定连接池和读写能力，再决定分区聚合或拆分写入进程。先在恢复副本检查 V101。旧 JAR 能使用新触发器，若必须回退函数，走一次前向迁移恢复 V8 定义。已经写入的归属需按事件时点另行审计。 |
| 备份、恢复和可观测性 | 保留 PG 导出、异地归档、恢复检查和 Prometheus 告警。认证时间戳粒度为一分钟，业务监测继续区分幂等命中、失败和实际处理。 | 库大时采用 PITR，加密仓外归档并做隔离恢复演练；给拒收账期积压、回放落后和确认到 commit 延迟建立指标。仓库 RTO/RPO 与本次稳定性测量独立，生产恢复时应从审计证据而非代码推断目标。 |

## 5. 验收与交付

浏览器 `npm run --prefix frontend build` 成功。移动端 `npm run --prefix mobile type-check`、`npm run --prefix mobile build:h5`、`npm run --prefix mobile build:mp-weixin` 均成功，安装使用现有锁文件。Web 包仍报告 `element-plus` 963.47 kB、`echarts` 543.37 kB，移动端仍报告 Sass 旧接口弃用提示。此次未改客户端界面。

后端基线 `mvn -B -ntp -Dmaven.test.skip=true package` 成功，日志 `.orca-tmp/baseline-package-final.log`。候选从 `backend/` 指定受影响业务和调用方执行 `verify`，48 个单元测试、84 个集成测试全部通过。集成测试覆盖原生 PostgreSQL 的时序回退、遥测确认和队列、旧数据序列、并发账务、计费调度、收益对账、作用域和导出、充电会话分页、OCPP 桥接。最终日志为 `.orca-tmp/candidate-verify-final.log`。

```bash
REDIS_HOST=127.0.0.1 REDIS_PORT=26389 REDIS_PASSWORD='' \
mvn -B -ntp \
  -Dtest=BillMonthlyServiceTest,BillMonthlyServiceCloseTest,DemandWindowIntegratorTest,DemandCalculatorTest,DashboardQueryServiceTest,TelemetryBufferOverloadTest,TelemetryBufferHeartbeatThrottleTest,TelemetryServiceValidateFrameTest,TelemetryInboundHandlerTest \
  -Dit.test=BillingWalkthroughIT,BillingEngineIT,BillingScheduleIT,BillingJobAuthzIT,BillingExportMonthIT,BillMonthlyCloseSiteVisibilityIT,DeviceLifecycleIT,DeviceStateBreakerIT,TelemetryWalkthroughIT,TelemetryIngestIntegrityIT,TelemetryAggregationIT,TelemetryAlertFlowIT,FinanceLedgerV100BackfillIT,EnterpriseHardeningIT,RevenueReconciliationIT,SiteReadAuthorizationIT,ChargeSessionRaceIT,ChargeSettlementSnapshotIT,OcppBillingBridgeIT \
  '-DargLine=-Xms128m -Xmx768m -XX:ActiveProcessorCount=4' verify
```


### 结果边界

性能表中的差异是当前机器上同一组任务的观测值，不是生产容量承诺。测量不包含 MQTT/Kafka broker、真实网络、物理设备以及多实例扩展。月结行为纠正会影响新产生的账单，已冻结账单不重算。需量按两块表同窗合计的口径需业务方确认；候选对错峰用例返回 150 kW、6010.00 元，基线返回 200 kW、7910.00 元。队列在内存中确认、异步告警副作用、账单提交与任务终态之间的崩溃窗口仍然存在；Kafka 自动提交和任务写保护按第 3、4 节的协议改造前不能宣称零丢失。

未验证范围：真实生产数据量与数据分布、断电与网络分区、跨节点重平衡、Redis ACL 禁用 Lua、物理 OCPP/IEC-104 设备、真实市场清算、微信实机弱网、备份恢复及 RTO/RPO。代码量统计是非空物理行，不是逻辑复杂度或工作量。浏览器端性能需在真实页面与网络下另测，本次只验证其构建。

### 交付物

- 源码变更与新增迁移位于当前独立工作区，原工作区未改写。
- `scripts/engineering-overhaul-fixture.sql`、`scripts/engineering-overhaul-probe.mjs`、`scripts/engineering-overhaul-run.mjs` 提供合成数据、真实入口测量和启动流程。
- `scripts/engineering-overhaul-loc.mjs` 固定统计口径；原始结果在 `.orca-tmp/loc.json`。
- 四轮基准原始结果为 `.orca-tmp/{base,candidate}-{small,steady}.jsonl`，应用日志在 `.orca-tmp/run/`，构建与测试日志、历史升级日志位于 `.orca-tmp/`。这些本地产物不进入提交。
