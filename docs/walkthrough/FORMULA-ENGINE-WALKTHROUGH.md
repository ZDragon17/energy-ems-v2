# 第 11 站 · 计算公式引擎（虚拟点位）

> 走查日期 2026-11-17 · 分支 `codex/system-closure-20261106` · 只读走查 + 测试实证，本轮不改生产代码。
> 范围：`backend/src/main/java/com/energy/compute/**`、聚合视图、取数链路、权限与模块门。

## 1. 它解决什么问题

业务页面上的很多数字不是原始遥测，而是公式算出来的：净电量 = {demoImport} − {demoExport}，自发自用率 = {demoExport}/{demoImport}。这些"虚拟点位"让运营不写代码就能定义新指标。三个组成：

- **FormulaParser** — 把字符串公式解析成 AST，求值时代入变量。约 250 行，纯函数、无 IO。
- **ComputedPointService** — 虚拟点位的 CRUD 与取数：把站点原始遥测按小时聚合成桶，再逐桶代入 AST。
- **ComputedPointController + 前端卡片** — 配置入口（管理员）与展示（站点成员）。

## 2. 公式语言：能写什么、不能写什么

递归下降文法：`Expr(+,-) → Term(*,/) → Factor(单目负号/括号/数字/{指标码})`。

| 能力 | 语法/限制 | 越界后果 |
|---|---|---|
| 运算 | `+ - * /` 与括号 | 语法错误 → HTTP 400 |
| 变量 | `{code}`，code 允许字母数字下划线和点，≤64 字符 | — |
| 长度 | 表达式 ≤512 字符 | 超长 400 |
| 数值 | BigDecimal，除法 6 位 HALF_UP，最终输出 2 位 | 除以 0 → 该桶 null（不是报错） |
| **没有** | 函数调用、脚本、对象访问、条件、循环 | — |

安全含义：公式求值不可能执行任意代码——解析器只认识这四种节点（Num/Var/Neg/BinOp，sealed AST）。风险面只有"算错"，没有"注入"。引用集合 `refs` 保序去重，解析失败整体拒绝。

## 3. 数据流：一个数字的诞生

```
device_telemetry(逐拍)
   │  refresh_telemetry_aggs()（普通PG: 物化视图全量重建 / Timescale: 连续聚合）
   ▼
hourly_telemetry_agg (device_sn, metric, bucket 小时, sum_value, avg_value, sample_count)
   │  按站点的全部设备 SN 汇总
   ▼
逐小时时间键（所有引用指标的并集）
   │  每个时间键代入 AST 求值
   ▼
虚拟点位输出（hour: 每小时一桶; day: 24 桶 SUM 折叠成日桶）
```

关键点逐个说清：

1. **引用 = 原始遥测指标，不是点位。** `{BASE}` 里的 `BASE` 只是匹配 `hourly_telemetry_agg.metric` 的名字。嵌套公式（点位引用点位）求不到值 → null；自己引用自己也不报错 → null。**没有依赖图，没有环检测。** 想要层层组合只能把中间结果写成别的原始指标名。
2. **跨设备先聚合再计算。** 同站点所有未删设备的同名指标先加总（SUM 列），然后才代入公式。所以"净电量"是 (A厂+2 + A厂+8 + B厂+10) − (1+3+2)，而不是每台设备算净量再相加——对线性公式两者等价，对除法则完全不同：自用率 = 总进口/总出口，不是各设备比率的和。
3. **时间键是引用的并集。** 某小时如果所有引用指标都没有数据，该小时根本没有桶（union 里不出现）；只有一个引用有数据，桶出现、值为 null。
4. **day 折叠要凑满 24 小时。** 逐小时算完再按天 SUM。24 小时里任何一小时 null，整天就是 null——`foldByDay` 对窗口内每个完整自然日都无条件输出一个桶，所以完全没数据的日子（包括整月无数据）都是 null 日桶，时间键还在；只有 hour 粒度的常量公式在无数据时才没有桶（union 为空）。day 粒度只支持 SUM，AVG 拒绝（400）。
5. **查询窗口下界向下对齐。** day 粒度下起止都 floor 到当日零点（`ComputedPointService.java:130-135`）：`start=10:00` 会把当天 00:00 起的桶都算进来（起点向前扩宽），但 `end=20:00` 会缩到当天零点（终点向前缩短）；同一天内 start=08:00、end=20:00 取整后窗口为空，返回空列表。这是当前口径：取整点/整日才有精确语义。
6. **查询期重算，无快照。** 每次取数都用当前公式对历史时间窗重算。改公式 → 历史曲线立即"改写"；没有版本化、没有落库的历史值。

## 4. 权限与模块门（三层独立）

| 门 | 校验点 | 失败码 |
|---|---|---|
| 角色门 | 写接口 `@SaCheckRole(SUPER_ADMIN|admin)`；读接口只要登录 | 403 |
| 站点门 | `TenantContext.assertSiteVisible`（超管 null=不限；普通用户空集合=全拒） | 403（实证：无绑定站点用户读列表） |
| 租户门 | `/api/computed-points/**` 属 compute 模块；`TenantModuleInterceptor` 每请求查模块集合 | 403 |
| 数据门 | 服务层所有查询带 `tenant_id = 当前租户`；他租户的点位 id 查不到 | 404（实证：他租户管理员 PUT） |

实证细节（`ComputedPointWalkthroughIT.roleSiteTenantAndModuleGuardsRemainIndependent`）：把 `tenant_module.enabled` 直接改 0，**已登录用户的下一个请求仍然 200**——模块集合有 60 秒进程内缓存（`TenantModuleProviderImpl`，TTL 可配 `energy.tenant-module.cache-ttl-seconds`）。运营停用模块的语义是"TTL 内生效"，不是"立即生效"；走服务层停用会调 `invalidate` 立即生效，直接改库则要等缓存过期。这是单实例进程内缓存的固有窗口。

## 5. 取数与展示（前端契约）

- `GET /api/computed-points/values?siteId&code&start&end`：`[{time, value, unit}]`。value 为 null 表示缺数/除零；`application.yml` `default-property-inclusion: non_null` 导致 null 的 value 字段**不序列化**——前端靠 `connectNulls=false` 留出断点，"缺数"和"0"在图上 visibly 不同。
- 前端卡片无时间参数时默认近 24h；管理按钮对普通用户可见但点击 403（前端只做展示裁剪，后端才是门）。
- 改公式即时生效于曲线；停用点位取数 404；软删后 code 可复用（部分唯一索引 `(site_id, code) WHERE deleted=0`）。

## 6. 与计费/收益的关系（重要边界）

**虚拟点位不自动接入计费或收益。** 全工程检索没有任何生产模块消费 `ComputedPointService`——账单（`BillScheduleService`）和收益（`RevenueService`）各自直连遥测/电量口径。虚拟点位目前只是"看板上的数字"。这不是缺陷而是边界：把它接进计费前，需要先解决公式版本化（改公式会改写历史，计费结果不可追溯）。

## 7. 实证清单（ComputedPointWalkthroughIT，10 例）

| # | 实验 | 结论 |
|---|---|---|
| 1 | 跨设备聚合 + AST 优先级 | `(2+8+10)/(1+3+2)` 类计算：先加总后代入；2 位输出 |
| 2 | 0 / 缺 / 全缺三态 | 0 是值；单引用缺 → null 桶；全缺 → 无桶 |
| 3 | day 折叠 | 24h 全齐才 SUM；窗口下界 floor 扩窗；部分日窗口空 |
| 4 | 非法输入 | 坏语法/day+AVG 400 且无落库；重复 code 409 |
| 5 | 引用即原始指标 | 嵌套/自引用 null，无环检测；常量 hour 无桶、day 全 null 桶 |
| 6 | 四层门 | 角色 403、空绑定 403、跨租户写 404、模块停用（缓存窗口）403 |
| 7 | 改公式重算 | 历史按新公式即时改写；停用 404；软删复用 code |
| 8 | 源缺数故障演练 | 删整小时源数据 → hour null + day null → 补数刷新恢复 |
| 9 | 启动切片 | Flyway 全迁移完成；功能旗标 bean 缺席/在场精确断言 |
| 10 | Flyway 失败切片 | 库不存在 → 启动失败根因 FlywayException/SQLState 3D000 |

## 8. 边界与本轮不做的事

- `start` 非零点扩窗是既有口径，有单测背书，本轮不改（已记 TECH-DEBT）。
- 历史聚合的 AVG 未按 `sample_count` 加权（dashboard 直读 agg 时），已记 TECH-DEBT。
- 单位只是标签，不做量纲检查；enabled 值域未严格校验。
- 真实 Timescale 分支未实测（测试环境为普通 PG + 物化视图）。
