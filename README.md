# 源枢能源管理平台（白标贴牌）

Java 21 + Spring Boot 3.3 + MyBatis-Plus + Sa-Token + PostgreSQL/TimescaleDB + Redis + EMQX，前端 Vue3 + Vite + TypeScript + Element Plus + ECharts。

> 架构说明（2026-10-29 与实现核对后）：
> - **消息中间件**：默认路径为进程内有界队列（`TelemetryBuffer`，可配容量/批量），告警评估在落库后触发；可选 Kafka 遥测总线（`energy.bus.enabled=true`，iot/bus + alert/workorder eventbus，docker-compose 已配对），跨进程削峰/多实例扇出时启用。
> - **告警规则链**：手写责任链（ThresholdNode → DedupNode → NotifyNode），非 LiteFlow。
> - **安全模型**：登录后可见站点集合存入 Sa-Token 会话，`TenantContextInterceptor` 每请求恢复，服务层 `TenantContext.assertSiteVisible()` 强制拦截越权站点访问；管理接口 `@SaCheckRole` 注解鉴权（角色码 SUPER_ADMIN，`StpInterfaceImpl` 提供数据源）。
> - **计费引擎**：`tariff/engine/` 纯 POJO 可独立单测；billing 侧接线为真实计费（`TelemetryTariffComputeServiceImpl`：遥测逐时增量 + DB 费率方案 + 需量电价），`MockTariffComputeServiceImpl` 仅作对账参照。收益计算同为遥测驱动（`revenue/service/TelemetryRevenueInputAssembler`），口径清单见 `backend/docs/revenue-reconciliation.md`（待业务签字）。

## 目录结构

```
energy-ems-v2/
├── backend/                # Spring Boot 主程序
│   ├── src/main/java/com/energy/
│   │   ├── EmsApplication.java
│   │   ├── common/         # Result/异常/上下文/Sa-Token/MyBatis 配置
│   │   ├── system/         # 用户/角色/菜单/登录/操作日志/白标
│   │   ├── site/           # 站点/用户-站点绑定/数据隔离
│   │   ├── device/         # 产品物模型/设备实例/协议解码/遥测/离线判断
│   │   │                   #   TelemetryBuffer：有界队列批量落库（SN 缓存 + 心跳合并 + 告警链触发）
│   │   ├── tariff/         # 费率方案 + 纯POJO引擎（engine/）
│   │   ├── billing/        # 日/月账单/手工抄表/Excel 导出/定时生成（计费走真实遥测聚合）
│   │   ├── revenue/        # 峰谷套利/需量节省/光储充/投资回收
│   │   ├── alert/          # 三级告警规则/责任链评估（阈值/去重/通知）/确认恢复
│   │   └── vpp/            # 虚拟电厂签约/调度/结算
│   └── src/main/resources/
│       ├── application.yml / application-dev.yml / application-prod.yml
│       └── db/migration/    # Flyway V1 建表 + V2 种子（迁移至 V58）
├── frontend/               # Vue3 + Vite + Element Plus
├── deploy/nginx.conf
└── docker-compose.yml
```

## 快速开始

### 后端
```bash
cd backend
# 需要 JAVA_HOME 指向 JDK 21
mvn -DskipTests package
java -jar target/energy-admin.jar
```
默认连 `localhost:5432/energy_ems`，可用环境变量覆盖：
- `DB_URL` / `DB_USER` / `DB_PASSWORD`
- `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD`

dev 配置不再内置真实口令：启动前先 `cp .env.example .env` 并填好 `DB_PASSWORD` / `REDIS_PASSWORD`。
dev profile 会自动读取根目录 `.env`（从根目录或 `backend/` 启动均可），Playwright e2e 也会自动读取其中的 `E2E_ADMIN_PASSWORD`；
同名环境变量优先级更高。

首次启动 Flyway 自动建表并写入：
- 超管账号 `admin / admin123`（BCrypt，登录后请改）
- 4 个产品物模型模板（PCS / 光伏逆变器 / 电表 / 充电桩）
- 深圳工业分时电价默认方案

### 前端
```bash
cd frontend
npm install
npm run dev
```

### Docker Compose 一键起
```bash
cp .env.example .env   # 填写 DB_PASSWORD / REDIS_PASSWORD / EMQX_DASHBOARD_PASSWORD
cd frontend && npm ci && npm run build && cd ..   # nginx ro 挂载 ./frontend/dist，缺失即空站
docker-compose up -d
```
- 后端 http://localhost:8082（compose 设 SERVER_PORT=8082，与 EXPOSE/映射/nginx 反代对齐）
- 前端 http://localhost
- API 文档：prod 已禁用 springdoc/knife4j（dev 环境 http://localhost:8081/doc.html）
- EMQX Dashboard http://localhost:18083（账号 admin，密码为 `.env` 中的 `EMQX_DASHBOARD_PASSWORD`；仅首次初始化生效）

## 模块约定
- 按领域分包，不按技术分包；模块间只通过 Service 接口调用，不跨表直读。
- 所有业务表预留 `tenant_id`（白标阶段单租户，未来 SaaS 化）。
- **站点隔离强制执行**：登录时把可见站点集合写入 Sa-Token 会话，`TenantContextInterceptor` 每请求恢复 ThreadLocal（请求结束清理防线程复用串数据）；所有按 siteId 的查询/写入先过 `TenantContext.assertSiteVisible()`，未指定 siteId 的列表查询自动按可见集合过滤（超管不过滤）。
- **注解鉴权**：`/api/system/**` 与站点写操作挂 `@SaCheckRole`，角色数据源 `StpInterfaceImpl`（sys_user_role → sys_role.code）。
- 设备实时状态（SOC/功率）走 Redis，TTL 60 秒（`energy.redis-state-ttl-seconds`）；遥测批量落库见 `TelemetryBuffer`。
- 集成测试用 Zonky 进程内 PG（无需 Docker）+ 本机 Redis，经 failsafe 在 `mvn verify` 执行（`*IT.java`）。

## P0 范围
工商储全流程：登录→首页概览→储能策略→能耗分析→收益报表→告警中心→后台管理（站点/设备/用户/日志）+ 账单 Excel 导出 + 核心业务单测。
