# ADR-004：集成测试用 Zonky embedded PostgreSQL（不用 Testcontainers）

- 状态：已采纳（测试基建 W0 起沿用）
- 日期：2026-10-30
- 决策人：开发环境约束（本机无 Docker）

## 背景

IT 需要真实 PostgreSQL（RLS/物化视图/Flyway 迁移在 H2 上不可验证）。
开发机是 Windows 11 无 Docker；PLAN 启动条件里的生产 TimescaleDB 也未到位。

## 决策

1. `io.zonky.test:embedded-postgres`：进程内起真实 PG 16 二进制，
   `AbstractIT` 静态单例 + `@DynamicPropertySource` 注入连接信息，
   Flyway 照常跑全量迁移（V1-V12）。
2. Redis 复用本机实例（IT 数据带前缀隔离）。
3. TimescaleDB 专属能力（压缩/连续聚合调度）在 Zonky 上走 PG 兜底路径
   （物化视图 + 5 分钟刷新函数），TS 路径留待生产实例验证——
   V5 双路径迁移保证两路径对上层同构。

## 后果

- 正面：IT 无 Docker 依赖，CI（GitHub Actions ubuntu runner 也无需服务容器）
   直接 `mvn verify` 全绿；RLS/幂等/协议路由全部真库实证。
- 负面：Zonky 默认超级用户连接（绕过 RLS）——RLS 用例必须 SET ROLE 非
   超级角色验证；TS 压缩策略在生产前无自动化验证。
- 中性：pgjdbc JSONB/TIMESTAMPTZ 兼容列型约定（TEXT/TIMESTAMP）由此固化。

## 备选方案

- **Testcontainers**：需 Docker，环境不可用，否决（生产 CI 可平移，
  届时只改 AbstractIT 一处）。
- **共享 dev 库**：测试数据互相污染、无法并行，否决。
