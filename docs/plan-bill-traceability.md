# 账单溯源方案（第 3 步，待确认）

> 状态：2026-11-02 用户确认（禁止改价 / 同意 V19 / 只做日账单），已实施，dev 库已应用 V19。待业务签字：重算金额差异（见第 6 节）。
> 依据：2026-11-02 只读调研 `BillDailyService.generate`、`TariffSnapshotService`、`BillingJobService`、`TariffSchemeService`、V1/V7 迁移。

## 1. 调研发现

| 编号 | 问题 | 位置 | 性质 |
|---|---|---|---|
| F1 | 站点已有快照后新建的费率方案不会生效：`resolveSnapshot` 先按 `effective_date <= 账期日` 找快照，旧方案快照总能命中，新方案永远不被快照 | `TariffSnapshotService.java:80-86`、`:130-138` | 金额错误（代码推断，待测试复现） |
| F2 | 原地编辑方案（`update`/`addPeriod`/`updateStep`/`updateDemand`）不产生新快照：已快照的方案改价后计费不生效；未快照的方案改价会回溯影响历史账期 | `TariffSchemeService.java:86-92` 等；`snapshotScheme` 按 scheme_id 幂等 `:94-102` | 金额错误 / 违反"改价不得回溯" |
| F3 | 账单不记录用了哪个快照、哪个 job、谁触发 | `bill_daily` 表结构（V1:196）；`billing_job.operator_id` 从未赋值 | 不可溯源 |
| F4 | 重算先删后建，旧账单与明细物理删除；V7 的 `reversed_of`/`reversal_reason` 从未使用 | `BillDailyService.java:51-61` | 历史丢失 |

## 2. 方案

### 2.1 快照解析改为"先定方案、再取快照"（修 F1）

`resolveSnapshot(siteId, date)`：
1. `findEffectiveIncludingDefault(siteId, date)` 确定账期日生效方案；
2. 取该 scheme_id 的最新快照，没有则新建；
3. `findForDate` 同步改为同一口径，保证电度电费与需量电价取同一快照。

### 2.2 已参与计费的方案禁止改价（修 F2）

- 方案一旦有快照，`update` 中涉及价格/模式/生效日的字段，以及时段、阶梯、需量的增删改，一律返回 409："方案已参与计费，请新建方案并设置生效日"；只允许改名称、备注。
- 改价只能新建方案并设置新的 `effective_date`，天然满足"只影响生效日起"。
- 这会改变前端行为（新增 409 分支），属于卡点 3 的轻量变更；前端费率页需要提示"新建方案"。

备选：不禁止编辑，改为按快照内容哈希判定是否新建快照。缺点是未计费日期仍会被回溯，不推荐。

### 2.3 bill_daily 增加溯源列（修 F3，V19 DDL）

```sql
ALTER TABLE bill_daily
    ADD COLUMN snapshot_id   BIGINT,
    ADD COLUMN job_id        VARCHAR(128),
    ADD COLUMN bill_version  INT         NOT NULL DEFAULT 1,
    ADD COLUMN status        VARCHAR(16) NOT NULL DEFAULT 'active',  -- active / superseded
    ADD COLUMN generated_by  BIGINT,                                 -- 定时任务为 null
    ADD COLUMN generated_at  TIMESTAMP   NOT NULL DEFAULT now();
ALTER TABLE bill_daily DROP CONSTRAINT <V1 的 UNIQUE(site_id, bill_date) 约束名>;
CREATE UNIQUE INDEX uk_bill_daily_active ON bill_daily(site_id, bill_date) WHERE status = 'active';
```

- `BillingJobService.claim` 写入 `operator_id = TenantContext.getUserId()`，并把 jobId、billVersion 透传给 `generate`。
- 存量行：`snapshot_id`/`job_id` 为 null，表示"迁移前生成，不可溯源"，不回填，避免伪造历史。

### 2.4 重算保留历史（修 F4）

- 旧行改为 `status='superseded'`，明细保留；新行写 `reversed_of = 旧行 id`、`reversal_reason = '重算 v{n}: {原因}'`。
- 同版本失败重试仍由 job 幂等保证，不产生多行。
- 已锁定账期依旧禁止重算（现有 `isLocked` 校验不变）。

### 2.5 读侧补过滤

以下读点需要加 `status='active'`：
- `BillMonthlyService.java:58`、`:137`
- `BillDailyService.java:133`（分页列表）
- `DashboardQueryService.java:385-386`（原生 SQL，两处 `bill_daily`）
- `docs/reconciliation-wave-c.sql`（对账脚本）

## 3. 影响范围与回滚（卡点 2）

- 表：仅 `bill_daily`，加 6 个可空/带默认值列（PG 14 加带常量默认值的列不重写表），替换一条唯一约束为部分唯一索引。dev 库数据量小，无长时间锁表。生产执行时索引改为 `CREATE UNIQUE INDEX CONCURRENTLY`（与 V13 同处理）。
- 回滚脚本：

```sql
DELETE FROM bill_item WHERE bill_type = 'daily'
  AND bill_id IN (SELECT id FROM bill_daily WHERE status = 'superseded');
DELETE FROM bill_daily WHERE status = 'superseded';
DROP INDEX IF EXISTS uk_bill_daily_active;
ALTER TABLE bill_daily ADD CONSTRAINT bill_daily_site_id_bill_date_key UNIQUE (site_id, bill_date);
ALTER TABLE bill_daily DROP COLUMN snapshot_id, DROP COLUMN job_id, DROP COLUMN bill_version,
    DROP COLUMN status, DROP COLUMN generated_by, DROP COLUMN generated_at;
```

  回滚会丢失 superseded 历史行，执行前先导出。

## 4. 测试（遵循"改价不得回溯"）

方案 A 生效 2026-01-01，方案 B 生效 2026-06-01，价格不同：
1. 先账 2026-03-10（A 快照），再账 2026-06-10：必须用 B 价（F1 复现用例，修复前应失败）；
2. 改价当天 2026-06-01 用 B 价；改价前一天 2026-05-31 用 A 价；
3. 早于首个方案的日期（2025-12-31）：站点无方案时回落默认方案，默认也没有则 404；
4. 已快照方案改价返回 409，未快照方案可改；
5. 重算 v2：旧行变 superseded，新行 reversed_of 指向旧行，月账单只汇总 active 行；
6. 账单行 snapshot_id、job_id、generated_by 与实际一致。

另需真实启动后端，用 dev 库走一遍"建 B 方案，重算"，输出新旧金额差异表，交业务签字（卡点 1）。

## 5. 待确认

1. 2.2 选"已计费方案禁止改价"（推荐），还是哈希快照备选？
2. 是否接受 V19 DDL 与上述回滚方案？
3. `bill_monthly` 本次是否同样加溯源列（建议本次只做日账单，月账单按日汇总，下一步再做）？

## 6. dev 库实测（2026-11-02）

站点 200，2026-10-29，旧单 52（V4 种子写入）按新引擎重算 → 新单 71：

| 字段 | 重算前 | 重算后 | 差异 |
|---|---|---|---|
| kwh | 442.90 | 442.90 | 0.00 |
| energyFee | 336.50 | 334.24 | -2.26 |
| demandFee | 1098.96 | 1098.96 | 0.00 |
| totalFee | 1435.46 | 1433.20 | -2.26 |

差异来自 Wave C 分时桶归属口径（种子按读数区间起点、引擎按读数时间，整点读数下平移 1 小时，见 `docs/reconciliation-wave-c.sql` A 段），不是本次快照改动引起：站点 200 只有快照 1（方案 1），改动前后取到同一快照。此结论为推理，未用旧代码实跑对照。
