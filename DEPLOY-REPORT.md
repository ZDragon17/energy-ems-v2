# 真实部署验证报告（云主机）

> 目的：把系统真实部署到云主机（env_id=vm）上运行，验证四块平台级迁移（多租户收口 / 可观测 / 时序存储 / AI 闭环）在真实环境的表现。
> 时间：2026-11-03 19:00-19:15（+08）
> 结论：**部署成功，四块全部在真实环境实证生效**；顺带把「TimescaleDB 生产实例」遗留项在真实部署库上完成接入实证。

## 1. 部署环境

| 项 | 值 |
|---|---|
| 云主机 | Ubuntu 22.04.5（容器型，无 systemd），env_id=vm |
| 资源 | 3.9 GiB 内存 / 9.7 GiB 磁盘可用 |
| 网络 | 经代理访问外网（apt 换华为云镜像源后 27 MB/s） |
| 运行时 | JDK 21.0.2（华为云镜像，二进制直装 /home/user/deploy/jdk21） |
| 数据库 | PostgreSQL 14.24 + TimescaleDB 2.19.3（与 #6 基准同版本） |
| 缓存 | Redis 6.0.16（127.0.0.1:6379，无密码） |
| 应用 | energy-admin.jar 86.5MB（本机 Maven 构建 → 上传 → 云主机下载） |
| 启动 | `java -Xms256m -Xmx1g -jar energy-admin.jar --spring.profiles.active=dev --server.port=8082` |

端口避让：8080/8081 为宿主/未知服务监听，应用部署在 **8082**。

## 2. 启动结果

- Flyway 迁移 **22 个全部成功**（V1 初始化 → V22 告警规则排序），429ms 完成
- `Started EmsApplication in 12.256 seconds`
- **ModuleCoverageValidator：129 个 /api 端点全部已归类**（#4 启动期 fail-fast 校验在真实环境通过）
- 进程稳定：CPU 8.4% / MEM 13.5%（PID 3795）

## 3. 四块验收证据（全部真实接口/库实证）

### #4 多租户收口 ✅
- 启动期全 /api 端点登记校验通过（129/129，未归类即拒绝启动——本部署即证明守卫生效）
- 匿名访问写接口（POST /api/devices、/api/ai/insight、/api/alert-rules）→ 业务码 **401 未登录或登录已过期**
- 读接口匿名可读（设备列表 GET /api/devices 匿名 200，pub 公共读设计）
- admin/admin123 登录成功（V2 种子 + BCrypt）

### #5 可观测 ✅
- Prometheus 出口 `/actuator/prometheus` 暴露 `energy.*` 业务指标：
  - `energy_alert_evaluate_seconds`（告警评估，72 次已累计）
  - `energy_telemetry_received_total` / `energy_telemetry_flush_duration_seconds` / `energy_telemetry_flush_rows_total`（批量落库 216+ 行）
  - `energy_telemetry_buffer_usage` / `energy_mqtt_connected`（Gauge）
- **日志 traceId 32 位 W3C 实证**：`|8ba65fbcb42e2e3a924cd8f5f0ea6cb3|`（MDC traceId 字段）

### #6 时序存储实证（真实部署库闭环）✅
- 模拟器（dev simulator.enabled=true）每 30s 造 12 台设备遥测，走真实管道（TelemetryService → 批量落库）持续入库
- `device_telemetry` 行数持续增长：5691 → 5907（30s 周期 +36 行 = 12 设备 × 3 指标，精确吻合）
- `hourly_telemetry_agg` 聚合表 5583 行（聚合链路生效）
- **普通表 → hypertable 无损迁移实证**：V5 迁移在无 timescaledb 扩展时回退普通表（4 个 btree 索引 + site 填充触发器）；本次部署后接入 TimescaleDB 2.19.3，`create_hypertable('device_telemetry','time', migrate_data=>TRUE)` 数据无损转 hypertable（timescaledb_information.hypertables 确认 1 维）
- 满规模吞吐能力由 #6 基准背书（1036.8 万行 / 320,630 行/s / 压缩 14.66x）

### #7 AI 闭环 ✅
- `strategy_evaluation` 表就绪（V9 迁移）
- `GET /api/devices/{deviceId}/strategy/evaluations` 对真实设备（DEMO-PCS-001 等，id=200+）返回 `code:0 ok`（空数组——评估调度 01:30 未到点，符合预期；链路与权限已通）
- `energy.strategy.eval-enabled=true`、`eval-cron=0 30 1 * * ?`（服务器时区 +08，即本地 01:30）
- 估算器公式（TOU 价差×日循环×储能功率）由 StrategyArbitrageEstimatorTest 6/6 背书

## 4. 真实环境发现与处置

| 发现 | 处置/备注 |
|---|---|
| V5 迁移名「timescale or partition」：无扩展时回退普通表，时序库未用 TimescaleDB | 部署中直接实证 hypertable 化可行（无损迁移）；**建议固化到 V23 迁移**（条件：timescaledb 扩展存在才 create_hypertable），避免生产部署漏配 |
| 容器无 systemd | PG 用 `pg_ctlcluster`、Redis 用 daemonize、应用用 nohup 启动；生产容器需对应守护方案 |
| 8080/8081 被宿主/未知服务占用 | 应用部署 8082；生产端口规划需避开 |
| PG 重启后应用自动恢复 | Hikari 连接池自愈，`/actuator/health` 恢复 UP |
| AI_LLM_BASE_URL 为空 | 按设计「AI 运营诊断未启用」；配置网关地址即启用（数据出境需评估） |
| EMQX / 前端 | 未接（mqtt.enabled=false）；vm 无 node，验收走 API 层 |

## 5. 验收覆盖与缺口

- 已覆盖：health / 登录 / 角色（匿名写 401 / 读 pub）/ 129 端点登记校验 / energy.* 指标 / traceId 32 位 / 遥测真实落库+聚合 / hypertable 化 / 策略评估接口与表
- 未覆盖（需真实业务侧条件）：策略评估调度触发落库（等 01:30 或手动触发）、命令下发（无真实设备/EMQX）、前端 UI（vm 无 node，本地 e2e 已 4/4 覆盖）

## 6. 复现命令

```bash
# 云主机 /home/user/deploy
export DB_URL=jdbc:postgresql://127.0.0.1:5432/energy_ems DB_USER=energy DB_PASSWORD=<部署密码>
export REDIS_HOST=127.0.0.1 REDIS_PORT=6379 REDIS_PASSWORD= AI_LLM_BASE_URL=
/home/user/deploy/jdk21/bin/java -Xms256m -Xmx1g -jar energy-admin.jar \
  --spring.profiles.active=dev --server.port=8082
# 验收
curl http://127.0.0.1:8082/actuator/health
curl -s http://127.0.0.1:8082/actuator/prometheus | grep -E "^energy_"
```

---

## 迭代4+：修复循环直至干净（2026-11-03，vm 重置后终态）

### 本轮修复与实证（全部真实 vm 环境）
1. **Timescale 初始化器 refresh 缺陷修复闭环**：pgjdbc escapeProcessing 改写 `CALL refresh_continuous_aggregate(...)` 为函数调用导致启动失败；改用原生 `Statement + setEscapeProcessing(false) + 字面量 CALL` 修复（jar 90699110B）。重启实测：Started 10.4s、health UP、hourly_telemetry_agg 物化 5583 行 / daily_telemetry_agg 267 行、2 条刷新策略驻留，幂等通过。
2. **AI 闭环调度完整实证（每分钟 cron 临时触发）**：
   - 补实证种子：site 200 storage_power_kw=100、dispatch_strategy id=1「峰谷套利V1」active（params_json 含 mode=STANDARD_ARBITRAGE + chargeHours/dischargeHours）。
   - 首次无 mode → 跳过（no-params，指标 energy.strategy.eval.skipped=1）；补 mode 后触发评估落库：baseline=builtin-tou、窗口 [2026-10-27, 2026-11-02]、sample_days=7、baseline=975.87 元、target=583.87 元、improvement=-40.17%（种子时段含 flat 放电劣于基线，机制正确）；修正为标准时段后重评落库 improvement=0.00%；下一轮输入指纹相同 → unchanged 跳过。
   - 终态：strategy_evaluation 2 行持久化（重启后仍在）、energy.strategy.evaluated=2.0、eval.skipped=3.0（reason=unchanged/no-params）。
   - 恢复正式 cron（默认每日 01:30）重启驻留：pid 5898、health UP。
3. **应用层隔离实证**：无 token GET /api/sites → 业务码 401「未登录或登录已过期」（fail-closed）；带 token → 全量 3 站点（tenantId=1）。RLS 摘除为设计意图（V17，压缩超表跳过）。
4. **前端站点重建（vm 重置后失效项）**：dist 在 /home/user/deploy/frontend（baseURL=/api）；平台 nginx（/opt/gem，8080/8081 勿碰）不加载自定义站点 → 独立 nginx 实例（/home/user/deploy/ems-nginx.conf、pid 6046、监听 8083、/api 反代 127.0.0.1:8082）。实测：index.html 200、assets 200、登录 200（token 下发全链路通）。

### 终态验收清单（2026-11-03 21:00）
| 项 | 证据 |
|---|---|
| 后端 jar 真实驻留 | java pid 5898，/actuator/health UP |
| Timescale 时序存储 | hourly 5583 / daily 267 行，2 刷新策略，初始化器幂等 |
| 多租户/隔离 | 无 token 401、带 token 全量站点；RLS 摘除=设计意图 |
| 可观测 | 84 指标 + energy.telemetry.* 实测；energy.strategy.* 惰性注册（正式 cron 触发后重现） |
| AI 闭环 | strategy_evaluation 2 行持久化 + 指标实证 + 指纹去重 |
| 前端站点 | 8083 站点驻留，index/assets/api 全 200，登录链路通 |

### 已知环境限制（非缺陷）
- vm 公网端口由平台网关统一管理（外部 8080/8083 直连超时），浏览器外网渲染验证受环境限制；站内 curl 全链路已实证。
- 指标为进程内存态 Counter（micrometer 标准行为），重启后惰性注册、正式 cron 触发后重现；落库结果不受影响。