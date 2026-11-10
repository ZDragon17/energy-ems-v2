# 切片7：VPP 聚合 / 需求响应 / 需量分析（全量走查）

> 范围：`backend com/energy/vpp/**`（3 controller / 3 service / 3 entity / 3 mapper / 2 dto）、`com/energy/demand/**`（1 controller / 1 service）；前端 `views/vpp/{Signing,Dispatch,Settlement}.vue`、`views/demand/Analysis.vue`、`api/vpp.ts`、`api/demand.ts`；Flyway `V18__vpp_settlement_price_trace.sql`（连带核对 V1/V4/V13/V14/V19/V32）。
> 审计方式：只读取证（未执行构建/测试），所有结论均引用已读到的代码行。
> 切片内**无** MQTT / Kafka / WebSocket / SSE / `@Scheduled`（`grep` 全目录为空），全部为同步 REST + 直读 DB。

---

## 1. 功能清单（用户视角）

| # | 功能 | 页面 | 说明 |
|---|---|---|---|
| F1 | 查看 VPP 签约档案列表 | 虚拟电厂 → 签约管理 | 站点、可调容量、容量/电量单价（空=默认价）、状态、签约期；客户端分页 |
| F2 | 新建签约 | 签约管理 → 新建签约（admin） | 站点必填、可调容量必填；单价可选（空则结算走兜底价 15/0.5）；状态默认 signed |
| F3 | 编辑签约 | 签约管理 → 编辑（admin） | 可改容量/单价/签约期/状态；单价与状态为「传了才覆盖」语义 |
| F4 | 删除签约 | 签约管理 → 删除（admin） | 物理删除，不级联其调度/结算记录 |
| F5 | 查看调度（削峰响应）记录 | 虚拟电厂 → 调度记录 | 站点（经签约映射）、削峰功率、响应时长、调度日期、备注 |
| F6 | 录入调度记录 | 调度记录 → 新建调度（admin） | 后端校验：签约存在+站点可见、reductionKw>0 且 ≤ 可调容量、调度日期落在签约期 |
| F7 | 生成月度收益结算 | 虚拟电厂 → 收益结算 → 生成结算（admin） | 容量补偿 = 可调容量×容量单价；电量补偿 = Σ(削减kW×时长h)×电量单价；同签约同月唯一 |
| F8 | 查看结算列表 + 按结算月筛选 | 收益结算 | 客户端按 `period` 精确匹配后切片；显示 V18 落库单价与单价来源标签 |
| F9 | 结算汇总卡 | 收益结算 | 容量补偿/电量补偿/合计收益/结算笔数（前端对筛选后全量求和） |
| F10 | 需量电费趋势分析 | 需量 → 需量分析 | 站点 + 日期窗口 [start,end)：日粒度 demandFee/energyFee/totalFee 折线，及需量/电度电费合计与账单天数 |
| F11 | 模块与权限门禁 | 路由/接口 | 模块码 `vpp`（PREMIUM）、`demand`（PREMIUM）；写端点 `@SaCheckRole(SUPER_ADMIN|admin)`；其余仅要求登录 + 模块开通 |

**未实现（业务模型缺口）**：VPP 资源聚合（多站点资源池/聚合商实体）、邀约(invitation)→响应(response)→执行→结算 的状态机、基线计算（baseline）、容量核定（capacity verification）、需量 kW 级曲线、结算冲正/作废、与 revenue/billing 的账务衔接。

---

## 2. 端点清单

统一返回 `com.energy.common.result.Result<T>`；`application.yml` 配置 `spring.jackson.default-property-inclusion: non_null`，**值为 null 的字段不下发**（前端接口类型里的 `?: number | null` 实际是缺字段）。

| # | 方法 + 路径 | 权限注解 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|---|
| E1 | `GET /api/vpp/signings` | 无注解（`SaTokenConfigure` 对 `/api/**` 全量 `checkLogin`；模块规则 `any("/api/vpp/**","vpp")`） | `siteId` Long 可选 | `Result<List<VppSigning>>` | `VppSigningController.list`(38-41) → `VppSigningService.list`(101-117)：显式 siteId 走 `assertSiteVisible`+`eq`；否则按 `TenantContext.getVisibleSiteIds()` 过滤，空集合返回 `List.of()`；`orderByDesc(id)`，**无分页** → `vpp_signing` |
| E2 | `POST /api/vpp/signings` | `@SaCheckRole({"SUPER_ADMIN","admin"}, OR)` (49) | body `SigningRequest`（**无 `@Valid`、无任何约束注解**）：siteId、adjustableKw、capacityPricePerKw、energyPricePerKwh、startDate、endDate、status，全部可空 | `Result<VppSigning>` | `create`(29-46)：手判 siteId/adjustableKw 非空 → `assertSiteVisible` → `tenantId=currentTenantId()` → `insert` |
| E3 | `PUT /api/vpp/signings/{id}` | `@SaCheckRole(...)` (62) | path `id` + body `SigningRequest` | `Result<VppSigning>` | `update`(55-78)：`mustGet`→旧/新 siteId 双校验→逐字段 set→`updateById` |
| E4 | `DELETE /api/vpp/signings/{id}` | `@SaCheckRole(...)` (74) | path `id` | `Result<Void>` | `delete`(85-89)：`mustGet`+`assertSiteVisible`+`deleteById`（物理删） |
| E5 | `POST /api/vpp/dispatches` | `@SaCheckRole(...)` (36) | `@Valid DispatchRequest`：`@NotNull` signingId/dispatchDate/reductionKw/hours；remark 无约束 | `Result<VppDispatch>` | `VppDispatchService.create`(34-69)：DTO 校验 + 服务层二次判空 → 签约存在 → `assertSiteVisible(signing.siteId)` → `reductionKw>0`(46) → `≤ adjustableKw`(49-53) → 日期在签约期(55-60) → `insert` |
| E6 | `GET /api/vpp/dispatches` | 无注解（仅登录+模块） | `signingId` Long 可选 | `Result<List<VppDispatch>>` | `list`(78-99)：**signingId 非空时直接 `eq`，无 `assertSiteVisible`**；为空时按可见站点映射签约 ID → `in`；`orderByDesc(dispatchDate)`，无分页 |
| E7 | `POST /api/vpp/settlements/{signingId}` | `@SaCheckRole(...)` (35) | path signingId；query `period` String 可选（yyyy-MM，空=当月） | `Result<VppSettlement>` | `VppSettlementService.settle`(46-138)`@Transactional`：签约存在→`assertSiteVisible`→状态须 `signed`→period 格式校验→重复预检→单价取值/兜底→容量补偿→按月累加电量→`insert`（`DuplicateKeyException`→业务异常） |
| E8 | `GET /api/vpp/settlements` | 无注解（仅登录+模块） | `signingId` Long 可选 | `Result<List<VppSettlement>>` | `list`(147-168)：**signingId 非空时直接 `eq`，无 `assertSiteVisible`**；为空时「站点集合→签约ID列表→`in`」；无 period/month 参数，无分页 |
| E9 | `GET /api/demand/series` | 无注解（仅登录+模块 `demand`） | `siteId` Long **必填**；`start`/`end` LocalDate 必填（`@DateTimeFormat(ISO.DATE)`） | `Result<List<Map<String,Object>>>` 每行 `{date,demandFee,energyFee,totalFee,kwh}` | `DemandController.series`(26-32) → `DemandService.series`(28-31)`assertSiteVisible` → `loadRows`(59-74) 参数化 SQL 读 `bill_daily`（`status='active'`，`bill_date >= start AND < end`） |
| E10 | `GET /api/demand/summary` | 同上 | 同 E9 | `Result<Map>`：`{demandFee,energyFee,totalFee,billDays}` | `monthlySummary`(34-37)`assertSiteVisible`→`loadRows`→`summarize`(40-57) |

---

## 3. 核心业务逻辑逐步说明

### 3.1 签约（状态机事实上的全部内容）

`VppSigning.status` 仅有字符串语义：实体注释声明 `signed / terminated`（`VppSigning.java:43-44`），DDL 默认 `'signed'`（`V1__init_schema.sql:296`），无 CHECK 约束、无枚举类、DTO 无 `@Pattern`。

- 创建：`status == null → "signed"`（`VppSigningService.java:43`），其余任何字符串原样落库。
- 更新：`status` 仅在显式传入时覆盖（`:73-75`）。
- 消费点：结算只接受 `"signed"`（`VppSettlementService.java:55-57`），其他状态抛「签约状态不可结算」。
- **不存在**：解约业务动作（前端只能写 `unsigned`，见 §5 P2-6）、状态流转校验、解约日期、状态历史。

更新语义要点：`s.setSiteId(req.getSiteId())`/`setStartDate`/`setEndDate`（`:62,71,72`）在传 null 时**不会清零**——MyBatis-Plus `updateById` 默认字段策略 `NOT_NULL`（`application.yml:22-31` 未覆盖该策略），null 字段不进入 SET。因此「清空签约期/清空单价」在接口层不可达；同时返回体里这些字段是 null（被 `non_null` 省略），与实际库值不一致。

### 3.2 调度（响应执行记录）校验链

`VppDispatchService.create`（34-69）顺序：
1. 服务层判空（兜底非 HTTP 调用）；
2. 签约必须存在（404）；
3. `TenantContext.assertSiteVisible(signing.siteId)`：可见集合 null=超管不限；非空且不含→`SecurityException`→全局处理器 403（`TenantContext.java:90-103`、`GlobalExceptionHandler.java:65-66`）；
4. `reductionKw.signum() <= 0` → 拒绝；
5. `reductionKw > signing.adjustableKw` → 拒绝（`adjustableKw` 为 null 时跳过此校验）；
6. 调度日期窗口：`(start!=null && date<start) || (end!=null && date>end)` → 拒绝（`&&` 优先级高于 `||`，逻辑正确）；
7. 直接 insert。**hours 无任何范围校验**（`:65`），**未校验 `signing.status`**，**无「同签约同日唯一」约束**。

### 3.3 结算（金额算法 + 幂等 + 事务）

`VppSettlementService.settle(signingId, period)`，`@Transactional`（`:46`）：

1. 签约存在 → 站点可见 → `status` 必须 `signed`；
2. `period` 空取 `YearMonth.now()`（JVM 时区，见 P2-11）；非空用 `YearMonth.parse` 校验格式；
3. 幂等：`selectCount(signing_id=?, period=?) > 0` → 拒绝（`:69-75`），并发由 `uk_vpp_settlement_signing_period`（`V13:30-31`）兜底，`DuplicateKeyException` 转业务异常（`:131-136`）；
4. 单价：先取签约行级单价；任一为 null 则 `priceSource="fallback"` 并 `log.warn`，缺失项回退常量 `15 元/kW·月` / `0.5 元/kWh`（`:29-33,77-92`）；
5. 容量补偿 `= adjustableKw × capacityPrice`，`HALF_UP` 保留 2 位（`:94-96`）——**按整月计，不按签约生效日/解约日折算**；
6. 电量补偿：取该签约**全部**调度记录（`:98-99`），按 `YearMonth.from(dispatchDate).toString().equals(period)` 过滤后累加 `reductionKw × hours`，再乘电量单价（`:100-112`）；
7. `total = capacity + energy`（`:114`）；
8. 落库含 `capacityPriceUsed/energyPriceUsed/priceSource`（V18 三列），`log.info` 全量明细（`:117-130`）。

**无**冲正/作废/重算路径：`vpp_settlement` 无状态列、无删除端点，唯一索引使错误结算永久占据该月。

### 3.4 需量分析（口径）

- 数据源：`bill_daily`（计费引擎产物），`status='active'` 只取当前有效版本（冲正/重算后的 `superseded` 行被排除，见 `V19:11-20`）；`bill_daily` 无「最大需量 kW」列，故本页只呈现**费用**趋势，kW 曲线缺席（代码注释与页面文案均已声明口径：`DemandService.java:14-19`、`Analysis.vue:4,37`）。
- 窗口语义：`[start, end)`；前端默认 `[今天-29, 明天)`，即覆盖最近 30 天（`Analysis.vue:65-71`）。
- 汇总：逐行 BigDecimal 累加后 2 位四舍五入 + `billDays`（行数）（`DemandService.java:40-57`）；`monthlySummary` 名为「月度」但接受任意窗口，实际是**窗口求和**。
- 两次调用（series / summary）各自独立查一遍同一 SQL（`loadRows`），页面每次加载=2 次相同查询。

### 3.5 与 revenue / billing 的衔接（事实：未衔接）

- VPP 侧结算只写 `vpp_settlement`，**不**写 `revenue_daily`（`revenue_daily` 无 vpp 列，`V1:275-286`），也无账单/发票关联字段；`settle` 全仓唯一调用方是 `VppSettlementController`（`grep` 结果）。
- 反向也无引用：`com/energy/revenue/**`、`com/energy/billing/**` 中**零**处出现 `vpp`（`grep -rni "vpp"` 为空）。
- `DemandSavingCalculator`（需量节省收益）**无生产调用方**（仅 `DemandSavingCalculatorTest` 引用），`TelemetryRevenueCalculator.java:46` 注明「需量节省（元，当前恒 0）」；`DemandSavingCalculator` 入参还用 `double` 表示 kW（`DemandSavingCalculator.java:20`）。
- 结论：VPP 补偿与「收益概览/日收益」是两套互不相通的金额，报表侧不会体现 VPP 收入。

---

## 4. 数据流

### 4.1 页面 → API → 后端 → 表

| 前端页面 | api 函数（`frontend/src/api/`） | 端点 | service | SQL / Mapper | 表 |
|---|---|---|---|---|---|
| `views/vpp/Signing.vue:128-132`（`loadSignings` 客户端切片） | `listSignings()` → `vpp.ts:44-46` | E1 | `VppSigningService.list` | `LambdaQueryWrapper` selectList | `vpp_signing` |
| `Signing.vue:154-174`（`onSave`） | `createSigning` / `updateSigning` → `vpp.ts:49-55` | E2 / E3 | `create` / `update` | `insert` / `updateById` | `vpp_signing` |
| `Signing.vue:180-185`（`onDelete`） | `deleteSigning` → `vpp.ts:57-59` | E4 | `delete` | `deleteById` | `vpp_signing` |
| `Dispatch.vue:113-118` | `listDispatches()` → `vpp.ts:79-81` | E6 | `VppDispatchService.list` | selectList + `in(signingIds)` | `vpp_dispatch` ← `vpp_signing` |
| `Dispatch.vue:155-168` | `createDispatch` → `vpp.ts:62-70` | E5 | `create` | `insert` | `vpp_dispatch` |
| `Settlement.vue:145-152` | `listSettlements()` → `vpp.ts:83-85` | E8 | `VppSettlementService.list` | selectList + `in(signingIds)` | `vpp_settlement` ← `vpp_signing` |
| `Settlement.vue:170-185` | `createSettlement` → `vpp.ts:73-77` | E7 | `settle` | select/insert + 唯一索引 | `vpp_settlement`、`vpp_dispatch`、`vpp_signing` |
| `demand/Analysis.vue:92-100` | `getDemandSummary`/`getDemandSeries` → `demand.ts:18-24` | E9 / E10 | `DemandService.series` / `monthlySummary` | `JdbcTemplate` 参数化 SQL（`DemandService.java:60-73`） | `bill_daily`（只读） |

### 4.2 辅助数据流

- 站点下拉/名称映射：三个 VPP 页面与需量页均调 `listSites({pageNum:1,pageSize:200|100})`（`Signing.vue:116`、`Dispatch.vue:90`、`Settlement.vue:123`、`Analysis.vue:82`）。
- 菜单/路由：`router/index.ts:216-221`（`/demand`, module `demand`）、`:277-292`（`/vpp/signing|dispatch|settlement`, module `vpp`）；菜单种子 `V20:4,32-34,57-59`、`V32:32-35`（`/demand`，绑定 role 1=SUPER_ADMIN）；`ModuleCatalog.java:105-107`（vpp 页面与接口前缀）、`:92-94`（demand）。
- 模块门禁：`ModuleAccessRules.java:65`（`/api/vpp/**`→`vpp`）、`:122`（`/api/demand/**`→`demand`）。

### 4.3 异步通道

无。本切片不产生/消费任何 MQTT topic、Kafka topic、WebSocket/SSE 通道；结算与调度均为人工触发的同步 REST。

### 4.4 表清单

`vpp_signing`（V1:289-297 + V14:33-36）、`vpp_dispatch`（V1:299-306）、`vpp_settlement`（V1:308-315 + V13:30-31 + V18:12-14）、只读 `bill_daily`（V1:196-209 + V7:57-58 + V19:11-20），关联配置表 `sys_menu`/`sys_role_menu`（V20/V32）、`tenant_module`（V38:19 含 demand 授权）。

---

## 5. 问题清单

### P0 致命

无。

### P1 严重

**P1-1｜E6/E8 可按任意 `signingId` 越站/越租户读取调度与结算（IDOR）**
`backend/src/main/java/com/energy/vpp/service/VppDispatchService.java:80-81`、`backend/src/main/java/com/energy/vpp/service/VppSettlementService.java:149-150`：`signingId != null` 时只做 `eq(signingId)`，**没有** `TenantContext.assertSiteVisible`（对比 `VppSigningService.list:103-105` 会校验）。签约列表、签约写接口、调度写接口、结算写接口都做了站点守卫，只有这两条「按签约查明细」漏掉。
影响：任意已登录、已开通 vpp 模块的用户传入他人 `signingId` 即可读取其他站点/租户的削减量与补偿金额。
建议：`signingId != null` 分支先 `selectById` 取 `siteId` 并 `assertSiteVisible`（不存在返回 404，与写接口一致）。

**P1-2｜结算期间不受签约期约束，且容量补偿整月全额计，错单不可撤销**
`backend/src/main/java/com/energy/vpp/service/VppSettlementService.java:58-67`（period 只校验格式，未校验落在 `startDate~endDate`）、`:94-96`（`adjustableKw × 单价`，无按天/按生效日折算）、`:69-75` + `V13:30-31`（同签约同月永久唯一）、且无删除/冲正端点（`VppSettlementController` 只有 POST/GET）。
影响：可为签约生效前、解约后、甚至未来月份生成全额容量补偿；一旦生成即被唯一索引锁死，无业务手段纠正，只能改库。
建议：校验 `period` 与签约期有交集、首/末月按实际天数折算；补 settlement 状态列（draft/confirmed/void）+ 冲正端点，幂等键改为 `(signing_id, period, version)`。

**P1-3｜签约 `adjustableKw` 可为负，直接产生负金额结算**
`backend/src/main/java/com/energy/vpp/service/VppSigningService.java:30-32` 只判 null；`SigningRequest.java:17-18` 无 `@Positive/@DecimalMin`；E2 未使用 `@Valid`；`V1:293` 仅 `NOT NULL`。
影响：`adjustableKw = -100` → `settle` 的 `:94-96` 得 `capacityComp = -1500`，`total` 可为负；金额字段还会被前端 `fmtMoney` 正常展示为负数「退款」。
建议：DTO 加 `@NotNull @DecimalMin(value="0.01")`，Controller 加 `@Valid`；服务层补 `signum() <= 0` 兜底（与 dispatch 的 reductionKw 对称）；DDL 加 `CHECK (adjustable_kw > 0)`。

**P1-4｜调度 `hours` 无任何范围校验，可为 0 或负数 → 电量补偿被抹零/倒扣**
`backend/src/main/java/com/energy/vpp/service/VppDispatchService.java:65`（直接 set，`46` 只校验 reductionKw）；`DispatchRequest.java:33-35` 仅 `@NotNull`；`V1:304` 仅 `NOT NULL`。
影响：`hours=-2` 时 `VppSettlementService.java:109` 累加出负 kWh，`energyComp` 为负并冲减容量补偿；`hours=0` 时该调度静默不计补偿（用户已录入却无收益）。
建议：服务层 `hours.signum() <= 0 → 拒绝`，并设上限（如 ≤ 24 与单调响应时长口径一致）；DB 加 `CHECK (hours > 0 AND hours <= 24)`。

### P2 一般

**P2-1｜调度记录无幂等/去重，重复录入导致重复计补**
`VppDispatchService.java:34-69` 无「同签约+同日+同功率」判定，`V1:299-306` 无唯一约束；前端仅靠 `request.ts:27-30` 的 1s 去重窗口。
影响：双击/重试/两次人工录入同一条响应 → 电量补偿翻倍，且结算无校验可发现。
建议：加 `(signing_id, dispatch_date, reduction_kw, hours)` 唯一索引或前端提交令牌 + 服务端去重。

**P2-2｜调度可挂在非 `signed` 签约上，数据静默作废**
`VppDispatchService.java:39-60` 全程未判断 `signing.getStatus()`，而结算只接受 `signed`（`VppSettlementService.java:55-57`）。
影响：对已解约签约录入调度成功返回 200，但该调度永远不会进入任何结算 → 用户以为已响应并会获益。
建议：创建调度时要求 `"signed".equals(status)`，或在结算时把非 signed 的调度单独列出告警。

**P2-3｜签约状态枚举前后端不一致，且无解约路径**
前端 `frontend/src/views/vpp/Signing.vue:79-80` 提供 `signed` / **`unsigned`**；后端语义是 `signed` / **`terminated`**（`VppSigning.java:43`、`VppSettlementService.java:54-56`）；`StatusTag.vue:42` 只登记 `unsigned`，页面 `Signing.vue:25` 把任何非 `signed` 都渲染成「未签约」。
影响：UI 无法解约（写入 `unsigned` 会得到「签约状态不可结算: unsigned」的怪异报错）；真实 `terminated` 签约在列表里显示为「未签约」。
建议：统一枚举（建议 `signed/terminated`），前端改成「已签约/已解约」，并在 `StatusTag` 注册 `terminated`；后端 `SigningRequest.status` 加 `@Pattern(regexp="signed|terminated")`。

**P2-4｜删除签约不级联、无外键，结算/调度成孤儿且对受限用户不可见**
`VppSigningService.java:85-89` 只 `deleteById`；`V1:299-315` 三表无 FK；E6/E8 的可见性仅靠「站点→签约 ID」映射（`VppDispatchService.java:88-94`、`VppSettlementService.java:157-163`）。
影响：删除签约后其结算行仍在库中，但所有非超管用户在列表里再也看不到（查询映射不到 signingId），对账断链；已出账金额失去归属站点。
建议：禁止删除有结算/调度的签约（改为 `terminated` 软终止），或结算表冗余 `site_id` 并加外键。

**P2-5｜同站点可重复签约，容量补偿可叠加**
`VppSigningService.java:29-46` 无同站点重复判定，`V1:289-297` 无 `(site_id) WHERE status='signed'` 唯一索引。
影响：同一站点建两条 signed 签约 → 每月两笔容量补偿；容量「核定」口径缺失（`adjustableKw` 纯手工，不与站点/设备容量比对）。
建议：`CREATE UNIQUE INDEX ... ON vpp_signing(site_id) WHERE status='signed'`；`adjustableKw` 增加与站点可调能力的一致性校验。

**P2-6｜结算/调度列表无分页、无服务端筛选，前端全量拉取后切片**
后端：`VppSigningService.java:116`、`VppDispatchService.java:98`、`VppSettlementService.java:167` 均 `selectList` 全量；E8 无 `period` 参数。前端：`Signing.vue:128-132`、`Dispatch.vue:113-118`、`Settlement.vue:143-152` 全量取回后 `slice`，`Settlement.vue` 还把月筛选放在客户端。
影响：数据量随运行自然增长后（每站点每月 1 条结算、每响应 1 条调度），列表首屏延迟与内存线性膨胀；月筛选无法利用索引。
建议：后端加 `pageNum/pageSize` 与 `period`/`startDate~endDate` 参数，返回 `IPage`；前端改用 `PageResult` 直传。

**P2-7｜需量分析汇总接口错误被「空态」吞掉（前端未处理错误路径）**
`frontend/src/views/demand/Analysis.vue:25`（`v-if="summary.data.value"`）+ `:51`（`v-else-if="!summary.loading.value"` → `el-empty`「选择站点与日期范围后查询」）：`usePageData` 已把失败写入 `summary.error`（`usePageData.ts:26-28`），但页面只把 `series.error` 传给 `ChartCard`（`:43`）。
影响：需量汇总接口 403/500 时，用户看到「请选择站点与日期范围」的引导文案而非错误+重试，且汇总区整体消失（图表区仍显示错误，两处状态自相矛盾）。
建议：`summary.error` 同样渲染错误态与重试按钮（`reloadAll`）。

**P2-8｜需量分析默认窗口用 `toISOString()` 生成日期，东八区会整体前移一天**
`frontend/src/views/demand/Analysis.vue:67`：`const fmt = (d) => d.toISOString().slice(0,10)`，而 `end`/`start` 是本地时间构造（`:68-70`）。
影响：本地时间 00:00–07:59 打开页面时，UTC 日期比本地早一天 → 窗口变成「前天-29 ~ 今天」，最新一天账单被排除、边界日错位，且在不同时段打开会得到不同窗口（不可复现）。
建议：改用本地格式化（`getFullYear/getMonth/getDate` 或 dayjs `format('YYYY-MM-DD')`）。

**P2-9｜`vpp:*` 功能权限码有种子但后端从不消费**
`V20__menu_seed.sql:57-59` 定义了 `vpp:signing:write`、`vpp:dispatch:create`、`vpp:settle`；全仓 `@SaCheckPermission` 仅出现在 `StpInterfaceImpl` 注释里（`grep` 无实际使用），三个 Controller 的写端点全部用 `@SaCheckRole({"SUPER_ADMIN","admin"})`（`VppSigningController.java:49,62,74`、`VppDispatchController.java:36`、`VppSettlementController.java:35`），读端点无注解。
影响：角色管理里给自定义角色勾选这些功能权限**完全无效**，写操作仍被硬角色卡死；权限模型与实际授权源不一致（前端也未有对应指令）。
建议：改用 `@SaCheckPermission("vpp:signing:write")` 等，或在菜单种子中删除这些死权限码。

**P2-10｜VPP 结算与 revenue/billing 完全未衔接**
`grep -rni "vpp"` 在 `com/energy/revenue/**`、`com/energy/billing/**` 下无任何命中；`DemandSavingCalculator` 无生产调用方（仅测试引用），`TelemetryRevenueCalculator.java:46` 标注「需量节省（元，当前恒 0）」；`vpp_settlement` 无 tenant/site/账单关联列（`V1:308-315`）。
影响：收益概览、月报、对账表都不体现 VPP 容量/电量补偿，VPP 收益成为统计孤岛；「需量节省」口径永远为 0。
建议：结算确认后写入 `revenue_daily`（或新建 `vpp_revenue` 并在收益聚合处合并），并明确 baseline 口径（见 P2-11）。

**P2-11｜`period` 缺省取 JVM 当月，跨时区/月初边界会结错月**
`VppSettlementService.java:59`：`YearMonth.now()` 用 JVM 默认时区；`application.yml:18` 仅配置了 Jackson 的 `time-zone: GMT+8`（不影响 `LocalDate/YearMonth.now()`），部署机若为 UTC，则月初 0–8 点会结算到上一个月。
影响：跨月瞬间发起的结算可能落到错误月份并因唯一索引锁死（叠加 P1-2 不可撤销）。
建议：显式使用 `YearMonth.now(ZoneId.of("Asia/Shanghai"))`，或强制前端必须传 period。

**P2-12｜「基线计算 / 容量核定 / 邀约响应」业务模型缺失，补偿完全依赖人工录入**
`vpp_dispatch`（`V1:299-306`）只有 `reduction_kw`/`hours` 两个人工字段，无基线负荷、无邀约单、无响应确认、无实际负荷校验；`vpp_signing.adjustable_kw` 为手工输入（`V1:293`）。
影响：电量补偿本质是「自报削减量 × 时长」，无法与遥测核对，存在虚报风险；与「需求响应」标准流程（邀约→确认→执行→核验→结算）不对应。
建议：补 `vpp_invitation`/`vpp_response` 表与基线算法（如典型日 10 中取 3 平均法），结算前用遥测核验实际削减。

### P3 轻微（共 14 条，摘要）

1. `VppSigningService.java:139-142` 租户缺失时硬编码 `1L`，多租户下可能把数据写进默认租户。
2. 签约 DTO 无 `@Valid`/约束（`SigningRequest.java:12-34`）、Controller E2 未加 `@Valid`，全靠服务层手判；`startDate > endDate` 不校验。
3. `VppSigningService.java:125-129` 的 `get(id)` 无任何 Controller 调用（死代码）；`assertSiteVisible(null)` 直接放行（`TenantContext.java:91-93`），`siteId=0` 亦放行（`:95-97`），签约可绑全局站点 0。
4. 单价/日期无法清空：`update` 显式 `if (req.getXxx() != null)`（`VppSigningService.java:65-70`）+ MP `NOT_NULL` 策略，清空操作被静默忽略，返回体却显示为 null/缺字段。
5. `Settlement.vue:154-159` 汇总用 JS number `reduce` 求和，金额十进制累加存在浮点尾差（后端已 2 位，前端只做展示，风险低）。
6. `Settlement.vue:55,58` 用 `fmtNum` 而非 `fmtMoney` 展示单价、`fmtMoney` 对 ≥1e4 金额做「万/亿」缩写（`format.ts:7-9`），对账表读不到精确分。
7. `Analysis.vue:28,31,34` 汇总卡片直接插值 `¥ {{ }}`，未经 `fmtMoney`，无千分位/两位小数；`kwh` 字段后端已返回但前端未使用（`demand.ts:3-9`）。
8. `Analysis.vue:92-100` 每次加载并发两次完全相同的 `bill_daily` 查询（series+summary 各一次），可合并为一个接口。
9. `Analysis.vue:82-88` 站点下拉 `pageSize:100` 且 `.catch(() => {})` 静默；`Signing/Dispatch/Settlement` 同样 `pageSize:200` + 空 catch（`Signing.vue:120`、`Dispatch.vue:94,99`、`Settlement.vue:127,132`），站点多于此数时选不到。
10. 三个写操作均 `try { ... } finally { ... }` 无 `catch`（`Signing.vue:154-174,180-185`、`Dispatch.vue:155-168`、`Settlement.vue:170-185`）：依赖全局拦截器兜底提示（`request.ts:141-143`），但 `ElMessageBox.confirm` 取消产生的 rejection 未被捕获，控制台未处理拒绝。
11. `Signing.vue:161-165` 的 `payload` 为 `{...form}`，会把 `id` 一并 PUT 给后端（`SigningRequest` 无 id 字段，被忽略）；签约列表无状态筛选、`adjustableKw` 前端 `:min="0"` 允许 0 容量签约（`Signing.vue:57`）。
12. `DemandService.java:66` 用 `rs.getDate(...).toLocalDate()` 依赖 JVM 时区解析 DATE；`:76-78` `nvl` 强转 `(BigDecimal)`，若驱动返回非 BigDecimal 将 ClassCastException。
13. `DemandController` 两个端点无任何 `@SaCheck*`，仅依赖全局登录与模块拦截（`SaTokenConfigure.java:55-57`、`ModuleAccessRules.java:122`）；`bill_daily` 查询无窗口上限（`DemandService.java:60-73`），超大区间可拖慢库。
14. `V4__demo_seed.sql:416-427` 演示数据用容量 12 元、电量 2 元计价，与运行时口径 15/0.5（`VppSettlementService.java:30-33`）自相矛盾（`docs/PLAN-CHAIN-CLOSURE.md:12` 已记录）；移动端无 VPP/需量页面（`mobile/src` 仅 revenue 命中）。

---

## 6. 前后端契约一致性核对（专项）

| 项 | 前端 | 后端 | 结论 |
|---|---|---|---|
| 路径前缀 | `baseURL='/api'`（`request.ts:47`）+ `/vpp/signings` 等（`vpp.ts:45-85`）、`/demand/series|summary`（`demand.ts:19,23`） | `/api/vpp/signings`、`/api/vpp/dispatches`、`/api/vpp/settlements`、`/api/demand/*` | ✅ 全部对齐 |
| 列表分页形态 | 期望数组 `VppSigning[]`，自行切片（`vpp.ts:3-5`） | 返回裸 `List` | ✅ 一致（但见 P2-6） |
| 结算 period 传参 | `params: { period }`，空则省略（`vpp.ts:73-77`） | `@RequestParam(required=false) String period` | ✅ 一致 |
| 结算单价来源 | `priceSource?: 'signing'|'fallback'|null`（`vpp.ts:41`）、`capacityPriceUsed?` | V18 三列，`non_null` 序列化（null 时字段缺失） | ⚠️ 历史结算 `priceSource` 缺失 → 页面 `Settlement.vue:64` 显示 `--`，符合预期，但类型标注 `|null` 与实际「字段不存在」不符 |
| 签约状态枚举 | `signed` / `unsigned`（`Signing.vue:79-80`）、任何非 signed 显示为未签约（`:25`） | `signed` / `terminated` | ❌ 不一致（P2-3） |
| 调度必填字段 | 前端表单 4 项必填 + 额外校验容量/日期（`Dispatch.vue:133-153`） | `DispatchRequest` 4 项 `@NotNull` + 同样语义校验 | ✅ 一致（hours 两侧都缺正向校验，P1-4） |
| 需量行字段 | `DemandDay{date,demandFee,energyFee,totalFee,kwh}: number|null`（`demand.ts:3-9`） | 同名 5 键，null 时缺键 | ⚠️ 类型应为可选（`?`），运行期 `undefined` 不影响 ECharts 断点 |
| 需量汇总字段 | `DemandSummary{demandFee,energyFee,totalFee,billDays}`（`demand.ts:11-16`） | `{demandFee,energyFee,totalFee,billDays}`（`DemandService.java:51-56`） | ✅ 一致（`totalFee` 前端未展示） |
| 需量日期窗口 | `value-format="YYYY-MM-DD"`，`end` 标注「不含」（`Analysis.vue:11-19`） | `bill_date >= ? AND bill_date < ?`（`DemandService.java:62`） | ✅ 语义一致 |
| 权限码 | 无权限指令消费（`isAdmin` 判角色） | `@SaCheckRole` | ⚠️ 种子权限码 `vpp:*` 无人消费（P2-9） |
