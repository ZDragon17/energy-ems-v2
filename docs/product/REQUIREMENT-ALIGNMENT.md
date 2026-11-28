# 原始需求对齐矩阵（G10）

> 对照《能源EMS系统全量开发提示词》逐条核对。状态：已实现 / 部分 / 偏差 / 未做。
> 生成于 2026-10-30 过夜执行，证据为文件路径:行号 或 实测输出。
> 2026-11-16 复核时序存储、遥测鉴权、备份；2026-11-17 更新系统管理授权边界、三处站点读取隔离与登录限流。其余条目仍为 10-30 口径，未逐条复测。
> 当前状态：本文是历史需求对齐快照；当前能力与边界见 [PRODUCT-CAPABILITY-MATRIX.md](PRODUCT-CAPABILITY-MATRIX.md) 和 [../RELEASE-STATUS.md](../RELEASE-STATUS.md)。

## 4. 功能模块（8 模块）

| 模块 | 状态 | 证据 / 说明 |
|---|---|---|
| 4.1 系统管理（用户/角色/菜单/操作日志/白标） | 已实现；按钮级授权未接入 | system/ 模块；Controller 的 @SaCheckRole 注解由 SaInterceptor 检查；StpInterfaceImpl 提供角色，登录响应含 roles（AuthIntegrationIT）。菜单按有效模块与用户/角色分配裁剪；sys_menu.perm 目前未被后端权限注解或前端按钮消费，不能据此配置操作权限（第 3 站边界见 TECH-DEBT） |
| 4.2 站点管理 + 数据隔离 | 已实现 | site/ 模块；TenantContextHolder 会话存储 + TenantContextInterceptor 每请求恢复 + TenantContext.assertSiteVisible 服务层守卫（SiteAccessControlIT 跨站 403×3） |
| 4.3 设备管理（产品物模型/实例/协议/遥测/离线） | 已实现 | device/ 模块；Mqtt/Modbus 解码器（MqttProtocolDecoderTest）；TelemetryBuffer 批量落库（buffer-capacity 20000 / flush-batch 500）；Redis 实时态 TTL 5s |
| 4.4 费率与计费 | 已实现 | tariff/ 引擎（TouTariffEngine/SteppedTariffEngine/DemandCalculator 纯 POJO 单测）+ 真实接线（TelemetryTariffComputeServiceImpl，TariffReconciliationIT 对账=手算） |
| 4.5 账单管理 | 已实现 | billing/：日/月账单 + 明细 + Excel 导出 + 手工抄表；定时生成 BillScheduleService（每日 00:30 前一日 / 每月 1 日汇总上月，幂等，单站点容错） |
| 4.6 收益管理 | 已实现（口径待签字） | revenue/：峰谷套利/充电营收/投资回收，输入改为遥测聚合（TelemetryRevenueInputAssembler）；需量节省 = PCS 出力逐 15 分钟桶加回电表读数推导基线（DemandSaveBaselineIT 实证，电表进线侧前提待业务确认）；对账表 backend/docs/revenue-reconciliation.md（旧 mock 虚增 +776%） |
| 4.7 告警中心 | 已实现 | alert/：三级规则 + 手写责任链（Threshold→Dedup→Notify）+ 确认/恢复；遥测上报自动触发（TelemetryAlertFlowIT） |
| 4.8 VPP / 光储充 / 储能策略 | 已实现（页面级） | vpp/ 签约/调度/结算 + VppSettlementServiceTest；evcs/ 三页面；strategy/ 页面。深度按 P0 工商储优先，光储充/VPP 为 P1 页面可用级 |

## 5. 前端页面

| 页面 | 状态 | 说明 |
|---|---|---|
| 工商储 Web（登录/首页/策略/能耗/收益/告警） | 已实现 | dashboard 接 getOverview/getPowerCurve/getEnergyComposition（后端已真实化）；Analysis 接 /dashboard/energy-ranking；Report 接 /dashboard/revenue-monthly；G2 实测 200 |
| 后台管理（站点/设备/用户/日志） | 已实现 | admin/ 4 页均接真实 API |
| 光储充（evcs 4 页） | 已实现 | EvcsDashboard→/dashboard/evcs-overview、EvcsRevenue→/dashboard/evcs-revenue（day/month 双模式）、StorageMgmt→/dashboard/evcs-storage、ChargerMonitor→/dashboard/chargers；实测含双站点 SOC/计划差异证据 |
| VPP（签约/调度/结算）+ 向导 | 已实现 | vue-tsc 0 error（G8 清零） |
| 大屏 | 已实现 | 写死 alerts/series/bar 全部消灭：告警接 /alert/records、曲线/SOC/收益接真实接口、排行接 /dashboard/site-revenue-ranking、系统名接白标接口 |
| 数据源审计 | 已实现 | 19 页面逐页核查：登录走 store，其余全部接真实 API 读数据库；页面→API→表映射见 G2 报告（EXECUTION-REPORT.md） |

## 6. 数据与安全

| 项 | 状态 | 证据 / 说明 |
|---|---|---|
| 时序数据存储 | 已实现（11-16 复核更新） | TimescaleDB hypertable 已启用（V5/V23 迁移）；本机空库 Flyway 全量迁移实测 device_telemetry 为 hypertable、8 个 chunk 已压缩、4 个策略 job；满规模基准见 TECH-DEBT 11-03 条目 |
| 密码 BCrypt | 已实现 | sys_user 密文 $2b$10$（V2 种子）；Sa-Token BCrypt 校验 |
| 站点隔离/越权防护 | 已实现；分入口验证 | assertSiteVisible + 403（GlobalExceptionHandler SecurityException handler）；SiteReadAuthorizationIT 覆盖充电会话列表、软删设备历史、设备 Key 元数据，检查显式站点、默认/0、空集合、跨租户与脱敏。此验证不代表已审计所有业务读入口 |
| XSS 防护 | 已实现（输出端编码） | 2026-11-16 起以输出端编码为准：前端全部走 Vue 文本插值（自动转义），ESLint `vue/no-v-html: error` 禁止 `v-html`；后端无服务端 HTML 出口。原 XssFilter（只转义 query/form 参数，对 JSON body 无效且会改写搜索关键字中的 `& < ' "`）已删除 |
| 登录限流 | 已实现（2026-11-17 改三层） | LoginRateLimiter 三层：账号+IP 60s/5 次（只拒该 IP，攻击者锁不住别处的真用户）；单 IP 跨账号 60s/20 次；账号全局 10min/30 次触发降级（仅放行 30 天内成功登录过的常用 IP，不硬锁）。客户端 IP 来自 `ClientIp`（仅在直连对端为回环/内网时信 `X-Real-IP`，不用 XFF）。fail-open（Redis 故障放行）。计数与窗口 TTL 通过 Lua 原子更新。LoginRateLimiterTest 13 / ClientIpTest 5 / LoginRateLimitIT 4。部署注意：nginx 前有 Ingress 时须启用 real_ip |
| 敏感信息环境变量化 | 已实现 | DB_PASSWORD/REDIS_PASSWORD 均 ${ENV:默认}（dev 带本地默认、prod 强制注入）；无明文 secret（G7 全仓核查） |
| 遥测上报鉴权 | 已实现（11-16 复核更新） | HTTP 入口须持有效设备 API-Key 且归属上报 SN，否则 401（TelemetryService.java:64，DeviceApiKeyService）；MQTT 通道走 EMQX authn/authz（EmqxHookController） |
| 备份策略 | 部分（11-16 复核更新） | deploy/backup-rotation.ps1：pg_dump -Fc 全量 + pg_restore -l 校验 + 30 天轮转；未接入 docker-compose，生产需自行配每日 02:00 计划任务 |

## 7. 工程规范

| 项 | 状态 | 证据 / 说明 |
|---|---|---|
| dev/test/prod 配置分离 | 已实现 | application-{dev,prod}.yml；test 由 Zonky @DynamicPropertySource 提供 |
| 日志格式（时间\|级别\|TraceId\|模块\|消息） | 已实现 | traceId 由 OTel tracing 写入 MDC（32 位 W3C，上游经标准 `traceparent` 头透传），TraceIdFilter 把同值写回响应头 `X-Trace-Id` 供报障对查，无追踪上下文时兜底透传合法上游 X-Trace-Id 或生成 8 位短 ID；logback pattern 实测生效；MyBatis SQL 日志已切 Slf4jImpl 纳入规范；按天滚动保留 30 天 |
| RocketMQ 异步削峰 | 偏差（用户已认可） | 以进程内 TelemetryBuffer（有界队列+定时批量冲刷）替代；compose 中 RocketMQ 服务已移除（41dd4d1） |
| 缓存策略 | 已实现 | Redis 实时态 TTL 5s；SN 缓存 5min；负缓存 30s |
| 阿里巴巴手册规约 | 部分 | 命名/分层符合；未引入 P3C 插件扫描 |

## 8. 测试要求

| 项 | 状态 | 证据 / 说明 |
|---|---|---|
| P0 核心单测 | 已实现 | 58 单测（含 G4/G5/G7 新增；基线 40 → 波次A/B 增量） |
| P0 集成测试 | 已实现（替代方案） | 9 个 IT 经 Zonky 进程内 PG 真实跑绿（Testcontainers 需 Docker，本机无 Docker，用户已认可替代）；mvn verify 全绿 |
| 计费/收益对账 | 已实现 | TariffReconciliationIT（计费=手算）+ RevenueReconciliationIT（收益=手算）+ 差异表 |
| Playwright E2E（P1） | 已实测 | golden path 8 页全通过（登录→首页→策略→收益→告警→用户管理→操作日志→能耗分析→大屏），console 0 error，截图 e2e-*.png；过程中发现并修复 4 处前后端断链（含 admin 路由守卫布尔误判——此前超管也无法进管理页） |
| 性能（P1） | 已实测 | 见 performance/PERF-RESULTS.md：上报 P95 92.71ms（<200ms 达标）、查询 P95 8.13ms（<1s 达标）、50 并发登录零失败；口径：12 SN 轮转非 100 站点、同机 loopback |

## 9. 部署

| 项 | 状态 | 说明 |
|---|---|---|
| docker-compose | 已实现（精简） | PG/Redis/EMQX/后端/前端 5 服务（RocketMQ 已移除并获认可） |
| 本机真实运行 | 已验证 | 本地 PG 14.10 常驻 + 后端 8081 真启动 + admin 登录全链（无 Docker 环境的真实替代） |
| Nginx | 已实现 | deploy/nginx.conf |

## 遗留建议（超出今夜范围，按优先级）

1. ~~遥测 HTTP 入口加设备 API-Key（P1 安全）~~ 已还（11-16 复核）
2. ~~TimescaleDB hypertable + 压缩策略~~ 已还（11-16 复核）
3. @OpLog 异步化（登录 P95 从贴线降到 BCrypt 下限 ~60ms）（11-16 未复核）
4. 备份 cron：脚本已有（deploy/backup-rotation.ps1），待生产配置计划任务并接入 compose
5. 户用 APP（P2）（11-16 未复核；现有 mobile/ 为 uni-app 端，范围未核对）
