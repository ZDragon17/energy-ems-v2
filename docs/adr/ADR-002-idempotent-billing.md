# ADR-002：补算幂等用 DB 唯一约束 + 乐观锁（不引入 Quartz/Redisson/Seata）

- 状态：已采纳（M3.1 落地，64d819e；调度切换 2026-10-31 批次）
- 日期：2026-10-30
- 决策人：架构演进（PLAN-TOP-TIER M3）

## 背景

PLAN M3 红线「补算零重复」。PLAN 风险表提到 Redisson 可重入锁 + 分片锁，
但项目部署形态是单体单实例 + 单库 PostgreSQL。

## 决策

1. `billing_job.job_id` 唯一约束：`{jobType}:{siteId}:{period}:{billVersion}`，
   首触发 INSERT + CAS 抢占到 running；并发触发者命中已存在记录直接短路
   （不等待、不重复执行）；DuplicateKey 竞争按「被占用」拒绝。
2. 乐观锁 `lock_version`：崩溃残留 running 记录可被下一触发者抢占接管。
3. 定时调度（BillScheduleService）与手动补算统一走 `BillingJobService`：
   例行 version=1；费率变更补算显式递增 version 生成新 job_id。
4. 分布式锁/调度/事务中间件全部不引入——单库 `@Transactional` 即全局事务。

## 后果

- 正面：零新增依赖；语义由数据库约束保证（最硬的幂等）；8 线程并发 IT 实证
  恰执行一次。
- 负面：多实例部署时同一任务可能被两实例先后执行（INSERT 竞争保证只有一台
  真正执行，另一台报「任务被占用」——行为正确但告警噪音）；拆多实例时
  引入 leader 选举或分片（触发条件见 TECH-DEBT）。
- 中性：`bill_daily` 先删后建保留为最后防线（应用层 bug 双保险）。

## 备选方案

- **Redisson 分布式锁**：单实例部署下是纯负担（多一个 Redis 故障域），
  YAGNI 否决；拆库拆服务时再评估。
- **SELECT FOR UPDATE 悲观锁**：连接持有时间长，补算耗时不可控，否决。
