# M4 平台化运维手册

> 状态：M4 完成（本机可验证部分全落地，生产设施项标注部署条件）。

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

- 端点：`/actuator/health|metrics|prometheus`（`show-details: when-authorized`）——已引入 `micrometer-registry-prometheus`，dev 实测 `/actuator/prometheus` 返回 200（JVM/HTTP 等内置指标）；prod 仍只暴露 health；业务侧自定义指标尚未实现（2026-11-02 核验）
- traceId：TraceIdFilter 每请求生成贯穿 MDC；定时任务（BillSchedule/OfflineScan）自造 traceId
- 指标：JVM/HTTP/连接池 micrometer 自动；业务侧遥测缓冲水位、redisState 断路器状态自动暴露
- 生产部署：Prometheus 抓 `/actuator/prometheus`，Grafana 大盘模板随环境配；Zipkin/Jaeger 接入只需补 Micrometer Tracing 依赖 + 端点配置（代码无需改动点）

## 熔断降级（M4.3）

`redisState` 断路器（Resilience4j）包裹遥测 Redis 状态写：

- 阈值：滑动窗口 20 次失败率 >50% → OPEN 10s → 半开 3 次探测 → 恢复
- 语义：Redis 故障**只丢实时状态缓存**（SOC/功率卡片短暂陈旧），遥测落库主链路零影响
- 验证：TelemetryAlertFlowIT 回归（断路器存在不影响正常路径）

**备份**：`deploy/backup-rotation.ps1`——pg_dump 自定义格式（支持单表抽取/并行恢复）、头部校验（pg_restore -l）、30 天轮转、季度恢复演练提示。凭据走 `PGPASSWORD` 环境变量。生产以任务计划每日 02:00 调用。

**多活/读写分离/WAL-G**：生产基础设施项，依赖部署环境（PLAN 启动条件 2）。单库阶段不建议预建——拆库时按 ADR 决策。

## AI 策略服务（M4.4）

`StrategyService`（V9 表 dispatch_strategy / strategy_evaluation）：

- **生命周期**：draft → canary（1-99% 灰度，hash 分流稳定）→ active（同站唯一，旧版自动 retired）→ retired
- **回滚**：任意历史版本复活接管，现行退位
- **离线评估**：窗口套利对比基线，改善% 精确计算落库；提升>0 才建议灰度推进
- **RL 预留**：strategy_type=rl 字段就绪；Gym 环境/在线 A/B 属数据积累后二期（PLAN 风险表：冷启动不足先规则）

## 前端 i18n 基座（M4.5）

`frontend/src/locales/`：zh-CN（源）/en 双包，`t()` 三级回退（当前→中文→key 兜底不空白），`setLocale` 持久化 localStorage，Element Plus locale 联动。页面文案按模块渐进迁移（TECH-DEBT 记录节奏）。

## 部署清单（生产上线前核对）

- [ ] TimescaleDB 生产实例 + 压缩策略生效验证（V5 路径 A）
- [ ] 数据库应用账号：非超级用户、非表 owner（RLS 生效前提）
- [ ] V13 索引在生产执行时改 `CREATE INDEX CONCURRENTLY`（迁移文件内建索引为普通式，表大时会锁写；dev/空表无影响）
- [ ] EMQX：HTTP 认证回调指向 `/api/device-auth/verify`；ACL 按 `energy/{sn}/telemetry` 发布、`energy/{sn}/command` 订阅收紧
- [ ] EMQX 设备端凭据轮转机制：device_api_key 支持 rotate 接口，生产建立季度轮转 + 泄露即时 revoke 流程
- [ ] Redis/PG 凭据走环境变量（备份脚本 PGPASSWORD 同）
- [ ] Swagger/Knife4j 与 actuator 已在 application-prod.yml 关闭/收紧（springdoc 禁用、exposure 仅 health），部署后抽验 `/doc.html`、`/v3/api-docs` 返回 404
- [ ] nginx 安全头（X-Frame-Options/X-Content-Type-Options/Referrer-Policy）与 2m 上传上限已随 deploy/nginx.conf 生效，`curl -I` 抽验
- [ ] Prometheus 抓取 + Alertmanager 告警路由配置
- [ ] 备份任务计划 + 首次恢复演练
- [ ] M3.3 发票/税务实施前业务签字（卡点 1）
- [x] CI：`.github/workflows/ci.yml`（后端 `mvn verify` UT+IT 全量 + 前端 build；Zonky 进程内 PG，runner 免 Docker）——远端仓库接入后即生效
