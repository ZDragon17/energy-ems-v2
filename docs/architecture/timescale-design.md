# M1 时序存储与查询底座设计

> 状态：已实施（M1.1 / M1.2 / M1.3 完成）。本文记录双路径决策、对象契约与验证结论。

## 背景与决策

原 `device_telemetry` 是普通堆表，Dashboard 24h 曲线对原表做整窗 `GROUP BY` 聚合。
演示量级（约 1.2 万行）无感，但按 PLAN 顶层目标（单站点 1000 万行/月）该读路径
会在生产崩掉。M1 的任务是给遥测数据一层时序底座 + 聚合路由。

**核心决策：双路径（dual-path），一套迁移脚本 `V5__timescale_or_partition.sql`。**

| 路径 | 环境 | 机制 |
|---|---|---|
| TimescaleDB | 生产（装了 timescaledb 扩展） | hypertable（1 天 chunk）+ 压缩（7 天，segmentby SN+metric）+ 连续聚合 |
| PG14 原生 | 开发 / IT（Zonky 纯 PG，无扩展） | 物化视图 + 5 分钟定时 `REFRESH ... CONCURRENTLY` |

为什么不是「生产装 TS、开发不管」：IT 是唯一可信回归面，如果开发环境跑不了
V5，每次迁移改动都在裸奔。双路径让两条环境跑同一份迁移，上层查询层无感知。

## 对外契约（两路径同名同构）

| 对象 | 列 | 说明 |
|---|---|---|
| `hourly_telemetry_agg` | bucket, device_sn, metric, avg_value, max_value, min_value, sum_value, sample_count | 小时桶 |
| `daily_telemetry_agg` | day, device_sn, metric, avg_value, max_value, min_value, sum_value, sample_count | 天桶（基于小时桶再聚合，避免全表扫） |
| `refresh_telemetry_aggs()` | — | 兜底路径刷新两视图；TS 路径下空操作（连续聚合自刷新） |

TS 路径细节：连续聚合 `end_offset => 1 hour`（小时桶）/ `1 day`（天桶），
即最近一小时数据不在聚合层，这是 TS 增量刷新的 watermark 机制，不是缺陷。
查询层对此有兜底（见下）。

## 查询层路由（M1.2）

`DashboardQueryService.hourlyAgg()`（backend/src/main/java/com/energy/dashboard/service/DashboardQueryService.java:248）
从原表聚合改为直读 `hourly_telemetry_agg` 的 `avg_value` / `sum_value`：
24h 曲线扫描量从整窗原表行降到 24×SN 数十行视图行。

**实时性兜底**：滚动窗口含「当前小时」时聚合层可能尚未刷新（兜底路径最长 5 分钟
延迟，TS 路径 1 小时 watermark），当前小时桶读到的可能是旧值或空桶。演示口径下
可接受（种子数据只到昨日）；生产口径需补「最近一小时回退原表直查」，已列入
TECH-DEBT（见 M1 遗留项）。

刷新调度：`TelemetryAggRefreshService` 每 5 分钟调 `refresh_telemetry_aggs()`，
失败仅 WARN 不影响业务（查询读旧聚合）。

## 基准与回归门禁（M1.3）

`TelemetryBenchmarkIT`（backend/src/test/java/com/energy/integration/TelemetryBenchmarkIT.java）：

- **灌数**：12 SN × 6 指标 × 90 天逐时 ≈ 15.5 万行（>10 万行 CI 目标），幂等跳过已灌数据。
- **断言**：聚合层 24h 查询 P95 < 50ms（PLAN 验收线）；原表直查 P95 < 200ms（索引护栏）。
- **不做** agg vs raw 比值断言：10 万行两路都是毫秒级（页缓存内），比值是噪声；
  聚合层量级优势要到千万行级才显现，属生产 TimescaleDB 基准（timescale-benchmark.py）范围。
- **实测**（2026-10-30，Zonky 进程内 PG，同 JVM 直连）：agg P95 = 4ms，raw P95 = 2ms，
  batch insert 1000 行 63-77ms。绝对值偏乐观（无网络往返），用于回归告警而非生产承诺。

## 验证证据

| 项 | 结果 |
|---|---|
| `TelemetryAggregationIT`（V5 回归：视图存在/刷新可用/聚合=原表直查/V4 种子可见） | 2/2 绿 |
| `TelemetryBenchmarkIT`（100k 行基线） | 2/2 绿 |
| 全量套件（58 UT + IT，含新增 Benchmark 2 例） | 全绿（2026-10-30 21:5x） |
| 真实服务 `GET /api/revenue/power-curve` | 200，24 桶，load/grid 非零（GROUP BY 修复后实测） |

## 遗留（M1 收尾后仍开放）

1. **最近一小时实时性**：聚合层 watermark 内的数据曲线显示为空/旧，生产前需加原表回退。
2. **千万行生产基准**：`performance/timescale-benchmark.py`（10M 行写入/查询/压缩对比）未做，
   属生产部署验收，需真实 TimescaleDB 环境。
3. **数据分层（冷/温/热）**：PLAN M1.1 的 S3/Parquet 冷层未做——演示量级无意义，YAGNI 推迟。
4. **Redis 聚合缓存**（PLAN M1.2 可选项）：当前聚合层查询 4ms，缓存无收益，推迟。
