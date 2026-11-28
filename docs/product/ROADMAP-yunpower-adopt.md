# 吸收云捷EMS长处 + 落地其宣传功能 — 实施账本

> 依据：docs/review-platform-batch-2026-11-03.md 的对比结论 + 用户批准的六期计划（2026-11-04）。
> 纪律：每期 `mvn -o verify` 全绿 + 运行时验证 + E2E + Kimi K3 异构复审；测试只增不减；不提交不推送。
> 状态：**期 1-3 已完成并验证**；期 4-6 待实施。
> 当前状态：本文是历史路线账本；当前能力与上线边界见 [PRODUCT-CAPABILITY-MATRIX.md](PRODUCT-CAPABILITY-MATRIX.md) 和 [../RELEASE-STATUS.md](../RELEASE-STATUS.md)。

## 期 1 基建：动态路由 + 请求去重 + SSE 实时推送 ✅

| 项 | 实现 | 证据 |
|---|---|---|
| 菜单树接口 | `GET /api/system/users/me/menu-tree`（SysMenuServiceImpl.visibleMenuTree：可见 C 沿父链上溯剪枝，扁平 /menus 保留） | MeMenuTreeIT 2/2；运行时 5 分组与种子一致 |
| 后端菜单驱动侧边栏 | BasicLayout 菜单 = 后端树优先、静态 IA 兜底（树空/后端未升级不白屏）；图标按路径映射（种子未带 icon） | E2E 4/4（侧边栏渲染正常） |
| 动态路由能力 | router.syncDynamicMenus：component 有值的 C 节点动态注册（种子暂未填 component，填值即生效） | 代码路径 router/index.ts |
| 写请求防重复 | request.ts 拦截器：在途 + 完成后 1s 内重复静默拒绝（吸收云捷拦截器思路，修正其"连响应都拒"的缺陷）；键序无关稳定序列化 | request.spec.ts 新增 4 用例 |
| SSE 推送 | common/realtime：RealtimePushService（订阅快照租户/可见站点过滤、30s 心跳、2000 上限、事件/连接指标）+ RealtimeController；事件 alert.fired（NotifyNode）/telemetry.tick（TelemetryBuffer 节流 1s）/workorder.changed（期 3） | RealtimeStreamIT；运行时真设备上报 → alert.fired 2s 内实收 |
| 前端 SSE 客户端 | api/realtime.ts：fetch 流式（EventSource 带不了 Bearer 头）、指数退避重连、90s 假死看门狗、401 停连；parseSseChunk/backoffMillis 纯函数可测 | realtime.spec.ts 8 用例；AlertCenter/BigScreen/ChargerMonitor 接入，usePolling 保留为降级 |

**指标**：`energy.realtime.clients`（Gauge）、`energy.realtime.events{event}`（Counter）。

## 期 2 虚拟电表 / 公式点位 ✅（对方最核心宣传项，其开源部分并无实现）

| 项 | 实现 | 证据 |
|---|---|---|
| 数据模型 | V24 computed_point（site 内 code 唯一→V29 改部分唯一索引排除软删行）；V25/V28 时间列对齐 TIMESTAMP（项目约定：映射 LocalDateTime 的列不带时区） | 迁移文件含影响范围+回滚语句 |
| 公式引擎 | compute/FormulaParser：数字/+ - * //括号/一元负号/{code} 引用；词法白名单外字符直接拒绝（无标识符/函数调用=无注入面）、单遍解析无回溯；缺数与除零 → 该桶 null（不补 0） | FormulaParserTest 9 例（含注入串拒绝、长度上限） |
| 取数求值 | ComputedPointService：引用 metric → DashboardQueryService.hourlySiteSeries（聚合层 + 刷新盲区原表覆盖，SQL 端 GROUP BY 产出站点级 SUM/AVG）；hour 逐桶求值；day 先逐小时求值再按日 SUM 折叠（先求值后折叠，缺数日如实 null）；day+AVG 创建时明确拒绝（日均值需样本加权，不做静默错口径） | ComputedPointServiceTest 8 例（手算期望） |
| 接口 | /api/computed-points CRUD + /values；写归 admin、读站点级公共读 | ModuleAccessRules；运行时：注入串 400、重复编码 409、曲线 24 点非空（演示库站点 200，站点功率合计 1183.25 kW） |
| 前端 | ComputedPointCard（能耗分析页）：站点/点位选择 + 曲线（null 留空不连）+ 管理弹窗 + FormDrawer 表单 | vue-tsc 绿 |

**修正竞品的坑**：云捷把"补数/限值替换"做在入库链路（改原始值，而原始值是计费依据）；本项目治理只挂元数据作用于展示，原始遥测只增不改。

## 期 3 告警 → 工单 + webhook 通知 ✅

| 项 | 实现 | 证据 |
|---|---|---|
| 数据模型 | V26 work_order + work_order_event（流转留痕）；V28 时间列对齐 | 迁移文件含影响范围+回滚语句 |
| 状态机 | open→processing→resolved→closed（open/processing 可直接关闭；closed 终态）；非法迁移 409（拒绝静默改状态——竞品工单 status 随意改属反面教材）；resolve 必填处理说明；assign 不改状态 | WorkOrderServiceTest 8/8 |
| 告警转单 | POST /api/work-orders/from-alert/{id}：标题缺省取告警摘要、来源留痕；他租户告警 404 | 运行时全流转：转单→start→resolve(空说明409)→close→终态409→留痕 5 条 |
| 通知 | NotifyNode 补 WebhookNotifier（yml energy.notify.webhook-url，空=停用；JDK HttpClient 异步 5s 超时，失败不重试不阻断，计 energy.notify.webhook{result}） | 默认停用零副作用 |
| 前端 | 工单页（列表/新建/状态流转/详情时间线）；告警中心行内"转工单"；SSE workorder.changed 触发列表刷新；菜单种子 V27（工商储组） | 侧边栏自动出现「运维工单」（期 1 菜单树驱动的即插即用） |
| 移动端 | 告警列表"转工单"（uni.showModal 确认 → from-alert API） | mobile/src/pages/alert/list.vue |

## 事故与修复（如实记录）

1. **ArchUnit 冻结失效**：snsOfSite 等新引用触发冻结的既有环（billing→revenue→dashboard→device→billing）报新行——按显式流程 refreeze；顺带清掉了另一实现方依赖反转重构后**已不存在**的 device↔iot 过期冻结（账实对齐）。
2. **TIMESTAMPTZ 事故（两处）**：V24 误用 TIMESTAMPTZ（pgjdbc 不支持→LocalDateTime 直转）；更糟的是改号期间旧构建残留 `V25__work_orders.sql` 被启动应用到 dev 库，导致 V25 校验和冲突 + work_order 表以 TIMESTAMPTZ 建成。修复按纪律走新增迁移（V25/V28 对齐、V29 部分唯一索引），dev 库删除了那条误应用的 V25 history 行（其内容与 V26 相同、全部幂等重建）——**未就地修改任何已应用迁移**。
3. target/classes 迁移残留：改号后旧文件残留 classpath 致 Flyway "Found more than one migration with version 25"（30 个 IT 连锁失败）——清理构建产物后恢复。

## 回归基线（期 3 完成时）

- `mvn -o verify`：单测 **227/227**、集成测试 **80/80**，BUILD SUCCESS（较起点 +52 单测）
- 前端：vitest 44/44、vue-tsc 绿、Playwright E2E 4/4
- 运行时：期 1 SSE/菜单树、期 2 曲线、期 3 工单全流转脚本全 PASS
- 迁移链：dev 库 V1→V29 全部成功；142 端点 ModuleCoverageValidator 全归类

## 异构复审（期 1–3，Kimi K3，2026-11-04）

结论：需修复后通过（P0×1 / P1×7 / P2×10）。逐条处理：

| 条目 | 处理 |
|---|---|
| **P0-1** SSE 同步 send 阻塞业务线程/事务（慢客户端写满缓冲可拖垮连接池） | **已修**：所有 send（含心跳）改投 Java 21 虚拟线程执行器——阻塞只发生在虚拟线程上；单次 send 5s 超时未完成即摘除连接；业务事务内推送改 `afterCommit` 注册（回滚不发幽灵事件，P2-4 一并解决） |
| P1-1 租户无 tenant_module 行时菜单全空，与"未配置=全放开"注释矛盾 | **已修**：模块行空集 = 未裁剪（untrimmed），全部 C 路径放行 |
| P1-2 `moduleOf` 缺 `/workorders` 映射，工单菜单永不入树 | **已修**：补 alert 映射（与 ModuleAccessRules 同归属） |
| P1-3 工单 transition action=null → NPE 500 | **已修**：判空 → 400 |
| P1-4 工单并发流转丢失更新（读-改-写全字段回写） | **已修**：状态迁移改条件更新 `WHERE id AND status=期望`，未命中 409；assign 同样只 set 指派列 |
| P1-5 day 粒度把部分日当完整日（默认 24h 窗口必然跨不完整日） | **已修**：窗口对齐完整自然日（截掉两端部分日）、完整日内 24 小时任一缺数该日 null（窗口不足一天返回空） |
| P1-6 webhook 同步异常可中断告警主链 | **已修**：构造期 URI 校验（非法降级停用）；send 全体 try/catch；NotifyNode 再包一层 |
| P1-7 前端 realtime stop→start 双 loop 竞态 | **已修**：generation 代际令牌，旧 loop 各 await 点检查退出 |
| P2-1 values 查询缺租户过滤 | **已修** |
| P2-2 hourlySiteSeries NUMERIC→double 丢精度 + COALESCE 伪 0 | **已修**：`new BigDecimal(v.toString())`、去 COALESCE（null 自然传播为"缺数"） |
| P2-3 转单产生两条 create 留痕/两次 SSE | **已修**：doCreate 内核单 insert 单留痕（运行时留痕 5→4 条验证） |
| P2-5 subscribe 先 send 后 add 的死连接竞态 | **已修**：先 add 再发首帧 |
| P2-6 lastCompletedAt 只增不减 | **已修**：超 256 条清扫窗口外记录 |
| P2-7 动态路由跨会话残留 | **已修**：logout 时 resetDynamicRoutes（移除 Dyn* + 复位标志） |
| P2-9 停用点位仍可选 | **已修**：选项禁用 + 标注"停用" |
| P2-8 字段超长 | **已修**：统一 cut 截断（转单标题/描述/备注） |
| P2-10 HttpClient 无界 common pool | **延后**：默认停用 + 5s 超时已兜底；有 webhook 实际使用时再配有界 executor |
| P3 各项 | P3-2（\r\n 兼容）、P3-4/5（过滤测试深度）、P3-9（N+1）、P3-10（code 可变断链）等记入下迭代；P3-7 已修（@DateTimeFormat ISO） |

**复审后回归**：`mvn -o verify` 单测 **229/229**、IT **80/80**（新增 action 缺失/并发冲突/完整日对齐/窗口过短用例）；vitest 44/44、vue-tsc 绿；运行时期 2 曲线 + 期 3 全流转（留痕 4 条）全 PASS；E2E 4/4。

## 期 4 智能报表模板 + 看板/大屏拖拽 ✅（2026-11-04）

| 项 | 实现 | 证据 |
|---|---|---|
| 报表模板 | V30 report_template（行=指标 ref/label/agg，列=完整自然日）；ReportService.generate 复用 dailySiteSeries（完整日语义），页脚声明"AVG 为小时均值简单平均、非财务口径" | ReportServiceTest 4/4；运行时：预览列=[11-03, 11-04]、购入电量 47228454.27/缺数 null、导出 xlsx 3615 字节（PK 头） |
| Excel 导出 | EasyExcel 动态表头（首列日期 + 各行指标），复用 blob 下载模式 | ReportController.export |
| 可配置看板 | V30 dashboard_config（草稿/发布两态，吸收云捷设计）；DashboardConfigService 布局校验（类型白名单 8 类、内置类型去重、坐标越界、cptrend 须绑点位） | DashboardConfigServiceTest 4/4；运行时：未知类型 "video" 被拒 |
| 大屏配置化 | BigScreen.vue 从写死三列改为绝对定位卡片渲染（published 布局驱动，无配置回退内置布局）；V31 种子复刻现行布局为可编辑底稿 | 运行时：默认看板 7 卡、发布 8 卡读回一致 |
| 设计器 | 自研 Pointer 拖拽（移动/右下角缩放/网格画布 1920×1080 等比缩放），RuleFlow 同源方案无第三方依赖；cptrend 卡绑虚拟点位 | views/dashboard/Designer.vue |
| 菜单种子 | V31 报表中心/大屏设计器（侧边栏即插即用——期 1 菜单树驱动） | 运行时菜单树出现新分组项 |

**期 4 修复**：dailySiteSeries 的 AVG 分支恒 null bug（acc 复用当完整性标志）——改为显式 complete 标志，补单测回归。

## 期 5 能碳 v1 + 需量分析 ✅（2026-11-04，因子口径经用户确认）

| 项 | 实现 | 证据 |
|---|---|---|
| 排放因子 | V32 emission_factor + 种子 0.5366（2022 全国平均，生态环境部 2024 公告）；生效规则=最新年份启用行 | 运行时返回因子 0.5366 + 公告全文 |
| 碳折算口径（用户确认） | Scope 2 外购电力；购电 = bill_daily 日电量（与电费同源）− 光伏 dailyYield 日最大值（v1 无上网计量全视为自用，光伏零碳）；负值封 0；无绿证/CCER 抵扣，note 全文声明 | CarbonServiceTest 3/3（手算 37.56/封 0/配置因子 0.5568） |
| 需量分析 | 读 bill_daily.demand_fee/energy_fee/total_fee 日序列 + 月汇总，纯展示不参与计费；如实声明"账单暂未落最大需量 kW 明细，kW 曲线待计费补列" | 运行时：7 天账单需量 ¥7357.56/电度 ¥2250.34 |
| 前端 | 能碳报表页（合计卡 + 日趋势 + 因子维护抽屉）、需量分析页（汇总卡 + 三线费用趋势）；菜单 V32 | 侧边栏即插即用 |

**支撑重构**：hourlySiteSeries/dailySiteSeries 聚合参数 boolean→String（SUM/AVG/MAX——MAX 支撑 dailyYield 日量口径），全部调用方与测试同步。

**回归**：`mvn -o verify` 单测 **241/241**、IT **80/80**；vitest 44/44、vue-tsc 绿；E2E 4/4；运行时期 4/5 脚本全 PASS；160 端点归类校验通过。

## 期 6 一次图完整编辑器 v1 ✅（2026-11-04，6a 编辑器 + 6b 运行态一次交付）

| 项 | 实现 | 证据 |
|---|---|---|
| 数据模型 | V33 one_line_diagram（site 内 name 唯一；svg_json 草稿/published_json 发布两态；时间列直接用 TIMESTAMP——期 2/3 的教训内化） | 迁移含影响范围+回滚 |
| 图元模型 | 8 类图元（母线/断路器/隔离开关/变压器/负荷/光伏/储能/电表）+ 拓扑连线 + 点位绑定（value 遥测/status 遥信）；结构校验：类型白名单、id 唯一、连线端点存在、禁自环、坐标越界 4000×2400、绑定指标名字符白名单 | OneLineDiagramServiceTest 4/4 |
| 编辑器 | 自研 SVG + Pointer（RuleFlow 同源）：图元库点击添加、点选拖动、绑定行编辑、连线选择、属性面板、草稿保存/发布/还原发布版 | views/oneline/Designer.vue |
| 运行态 | 渲染器共用组件：母线/双圆变压器/开关分合变色（遥信）/储能 SOC 标签/遥测数值文本；SSE telemetry.tick + 60s 轮询刷新 | views/oneline/RuntimeView.vue；运行时：建 5 图元 4 连线 → 发布 → 草稿追加节点后 draft=6/published=5 分离 → reset 回退=5 |
| 接口 | /api/oneline CRUD + /svg + /publish + /reset；读站点级公共读，写归 admin | ModuleAccessRules；167 端点归类通过 |

**修正竞品的坑**：云捷一次图编辑器是外部 iframe + token 拼 URL（凭据泄露面）；本项目为进程内路由页 + Sa-Token 头认证。发布的图 JSON 只含拓扑与绑定关系，不含实时数据快照。

## 六期总账（对比立项时的承诺）

| 期 | 交付 | 状态 |
|---|---|---|
| 1 | SSE 实时推送 / 菜单树+动态路由 / 写去重 | ✅（Kimi 复审 P0×1+P1×7 全修复） |
| 2 | 虚拟电表公式点位（对方无实现的头号宣传项） | ✅ |
| 3 | 告警→工单状态机 + webhook | ✅ |
| 4 | 自定义报表（完整日口径+Excel）+ 看板拖拽/大屏配置化 | ✅ |
| 5 | 能碳 v1（因子口径经用户确认）+ 需量分析 | ✅ |
| 6 | 一次图完整编辑器 v1（对方闭源招牌项） | ✅ |

**终态回归**：单测 **245/245**、集成测试 **80/80**、vitest 44/44、vue-tsc 绿、E2E 4/4；167 端点归类；迁移链 V1→V33 全部应用成功。全程未提交未推送。

## 期 4–6 异构复审（Kimi K3，2026-11-04）与修复

结论：**无 P0**；P1×4 + P2×8 需修复后通过。逐条处理：

| 条目 | 处理 |
|---|---|
| P1-1 遥信(status)绑定从不取数、开关变色失效 | **已修**：loadValues 回填 status 绑定并派生 statusByNode 传入渲染器 |
| P1-2 运行态 N×D 乘性请求风暴 | **已修**：按设备去重（每台设备一次 status，不再逐绑定放大）+ in-flight 去重 |
| P1-3 一次图拖拽用合成事件（clientX=0 跳变、未按键即拖动） | **已修**：删除 watch+合成事件，nodeClick 的真实 Pointer 事件起拖 |
| P1-4 报表/碳排窗口与行数无上限、导出全内存 | **已修**：窗口 ≤366 天（400）、行数 ≤50、rows_json ≤4096 字符 |
| P2-1 看板 x+w int 溢出绕过越界校验 | **已修**：long 运算 |
| P2-2 一次图 bindings 缺失/非数组致前端崩溃、数组无上限 | **已修**：非数组 400、节点 ≤200/连线 ≤400/单节点绑定 ≤10 |
| P2-3 大屏设计器加载 published（草稿两态失效） | **已修**：新增 parseDraft，设计器读草稿、大屏读发布 |
| P2-4 cptrend 卡无法添加（循环依赖） | **已修**：解除禁用、点位随选中卡站点加载、保存前校验提示 |
| P2-5 moduleOf 漏登 /oneline* + 双表漂移 | **已修**：补登映射 + `ModulePathRegistryTest`（种子全部 C 路径逐一断言，漏登记即失败） |
| P2-6 碳因子忽略 region（数值随任意区域因子漂移） | **已修**：v1 锁定全国单一有效因子（effective 过滤 + create 拒绝非全国） |
| P2-7 一次图两页首屏不加载 | **已修**：挂载后显式 loadDiagrams |
| P2-8 看板设计器拖动未除 scale | **已修** |
| P3 摘要 | 文件名 +→%20、导出模板查询去重、SVG 卡 id 唯一性等留下迭代；迁移注释与 setval 值不符两处**不改已应用迁移**，记录在案 |

### 复审后运行时发现的新 bug（脚本复跑暴露）

- **逻辑删除全局失效**：yml 配置了 MP 全局 `logic-delete-field: deleted`，手写 `setDeleted(1)+updateById` 被框架从 SET 子句排除——**删除静默无效**（deleted 仍 0、软删行占用唯一键致同键重建 409、验证脚本复跑报错）。**已修**：OneLineDiagram/Carbon 因子删除改 `deleteById`（框架自动转 UPDATE SET deleted=1）；ComputedPoint 原本就正确。新增 V34：one_line_diagram/report_template/emission_factor 唯一约束改部分索引 `WHERE deleted=0`（删除后可重建）。dev 库物理清理了失效期遗留的验证因子行（id=100 year=2021）。
- 复审后回归：`mvn -o verify` 单测 **248/248**、IT **80/80**；期 4/5/6 运行时脚本全 PASS（期 6 复跑两遍验证删除-重建闭环）；E2E 4/4；V1→V34 迁移全部成功。

### 遗留（如实登记，不影响功能可用）

- P2-10 webhook HttpClient 有界线程池（默认停用兜底）、P3-9 一次图取数设备级聚合口径（v1=按设备 id 首个上报值，多设备聚合待迭代）、P3-13 当前代码 context 缺失静默回退租户 1（存量口径，全局改造另立专项）。
- V31/V32 迁移注释与 setval 值不符两处：已应用迁移不改注释，以本账本为准。
- dev 库物理清理记录：emission_factor id=100（验证残留）1 行。

## 本轮续修（2026-11-04 下午）：JDBC/启动侧根因

**现象**：后端启动失败、前端 E2E 4/4 全部失败（含纯只读页），日志根因两层：

| 层 | 根因 | 处置 |
|---|---|---|
| Flyway | `Detected resolved migration not applied to database: 25`——早前为修复误应用的 V25（当时内容为 work_orders）删除过 history 行，导致 `V25__computed_point_ts_align`（**TIMESTAMPTZ→TIMESTAMP 对齐**，即 JDBC 侧 "Cannot convert the column of type TIMESTAMPTZ to requested type LocalDateTime" 的根治迁移）一直未执行 | 以 `--spring.flyway.out-of-order=true` 启动一次补执行 V25（幂等 ALTER），history 恢复 V25=success；未改仓库配置 |
| 种子 | 另一实现方新增 `V35__iec104_seed.sql` 用固定 id 212–214，与库中「走查/向导临时 PCS」主键冲突；`ON CONFLICT (sn)` 覆盖不到主键 → 迁移失败回滚、应用启动失败 | V35 从未成功应用，直接修：id 改空闲高段 9500–9502、`ON CONFLICT DO NOTHING`、末尾 `setval` 推至 9600 |

**同轮修复的复审遗留项**：

- `GlobalExceptionHandler` 兜底分支增加客户端断连守卫（响应已提交 / AsyncRequestNotUsable / abort·reset·broken pipe → 只记 warn 返回 null）：SSE 客户端中途断开属常态，原实现会往 preset 为 `text/event-stream` 的响应写 Result JSON，产生 `HttpMessageNotWritableException` 噪音。
- 导出：模板查询改走 `mustGetOwnedForExport`（去掉二次列表查询与删除竞态）；文件名空格编码 `+`→`%20`。
- 报表 `agg` 输出归一（null→SUM，与内部口径一致）；碳排 note 补「光伏当日无读数按 0、与真实零发电不可区分，该日排放会抬高」。
- 看板布局校验补卡片 id 唯一/长度（≤64）、title 长度（≤64）。
- 需量 `monthlySummary` 复用内部 `loadRows`，去掉重复站点守卫与二次查询。

**环境依赖**：另一实现方新增的 `spring-kafka 3.2.4` 与 `sa-token-redis-jackson 1.39.0` 本地仓库缺失（此前其 package 失败、产出过一个 810KB 的薄 jar）；已在线拉取到本地仓库，合并后可离线构建。

**本轮验证**：`mvn -o verify` 单测 **254/254**、IT **80/80**（含对方新增 `Iec104CodecTest` 6/6）；V1→V35 迁移全部成功；167 端点归类；ProtocolRegistry 识别 modbus/iec104/mqtt 三 codec；期 1–6 运行时脚本全 PASS（phase23 初次 FAIL 为脚本未预清理、遇正常告警去重，补 ACK 后通过）；前端 vitest 44/44、vue-tsc 绿、E2E 4/4。

**未做（如实声明）**：对方新增的 Kafka 总线（`iot/bus`、`alert/eventbus`，默认 `energy.bus.enabled=false` 关闭）、Redis 会话共享、ExecutorChannel 并发消费未做深度异构复审与压测复现，仅验证合并后编译、全量测试与既有运行链路正常。

### 关账前最后一轮（用户查看效果时发现并修复）

| 现象 | 根因 | 处置 |
|---|---|---|
| 报表「购入电量」显示 4700 万 kWh | `importKwh`/`dischargeKwh` 是**累计表码**（17135→17598 单调递增），报表按 SUM 把 24 小时表码加总 | 新增 `DELTA` 聚合（表码日增量 = 当日最大 − 当日最小，要求 24 小时齐否则 null）；`DashboardQueryService.aggCol/rawFn` 补 MIN；报表行白名单与前端选项加「日增量(表码)」；V37 更新种子模板；补单测 |
| 报表/碳排/需量页打开全空、按钮禁用 | 日期默认空 + 站点异步加载后才设置，`usePageData` 首次请求早退 | 三页默认最近 30 天（报表 7 天）+ `watch(siteId)` 就绪后重查；报表模板就绪后自动生成一次 |
| 报表页未生成时渲染空表头表格 | `previewData` 初始为 `{columns:[],rows:[]}`（真值） | 表格与空态都以 `columns.length` 判定 |
| 一次图运行页空白 | 两页 `loadDiagrams` 在 siteId 未就绪时早退、无 watch | 两页补 `watch(siteId)` |
| 一次图运行页图形挤在左上角 | 画布 4000×2400 固定 viewBox，内容只占一角 | 渲染器新增 `fitContent`：按节点包围盒 + 边距计算 viewBox 铺满容器 |
| 一次图遥测值全 `--` | 前端调用了不存在的 `GET /devices/{id}/status`（500 NoResourceFound） | 改用真实端点 `GET /devices/{id}/state`（Redis Hash 扁平结构） |
| 「运维工单」「报表中心」等菜单只在超管可见 | 路由侧正常（此前已补 moduleOf），但演示模板/一次图缺失导致页面空 | 补 V36 报表模板种子（三演示站点）、预置并发布 202 站点一次图「主接线」（7 图元 6 连线，绑定 Redis 实际存在的指标） |

**关账回归**：单测 **255/255**、IT **80/80**、vitest 44/44、vue-tsc 绿、E2E 4/4；11 个页面冒烟全渲染、无 console error；V1→V37 迁移全部成功。

### 大屏设计器修复（用户查看效果时反馈）

| 现象 | 根因 | 处置 |
|---|---|---|
| 「添加卡片」面板没有任何按钮 | `addableTypes` 只遍历 SINGLETON_TYPES（7 类内置卡默认布局已齐全→全被过滤），而 cptrend 根本不在候选列表里——永远无法添加 | 改用 CARD_TYPES 遍历：cptrend 始终可加（支持多张不同点位），内置 7 类已存在才排除 |
| 画布被裁切，右侧卡片跑到画布外 | `fitScale` 在 onMounted 时 viewport 尚未完成 flex 布局（clientWidth≈0），scale 失真；且 transform scale 不改变布局占位，外层 overflow:hidden 裁掉缩放后内容 | ① ResizeObserver 监听容器实际尺寸重算 scale；② 增加 canvas-holder 占位层（按缩放后尺寸参与 flex 居中），canvas 绝对定位 + origin top left 缩放 |
| 拖动位移失真 | onPointerMove 未除以 scale | 已随上轮修复（dx/scale） |

验证：`vue-tsc` 绿；截图确认画布完整、7 卡片在界内居中、cptrend 按钮出现；E2E 4/4、vitest 44/44 无回归。

### 登录落地页按角色分流（方案 A 落地，2026-11-04）

「三入口」讨论的结论：登录统一已是既成事实（Sa-Token 单认证源，Web/大屏/移动端共用），不拆三个独立 Web（成本：三份构建+公共逻辑漂移；收益的部署隔离需求当前不存在）。落地低成本分流：登录成功后 redirect 参数优先，否则跳「当前角色第一个可访问页面」（导出 `router.fallbackRoute` 复用，login.vue 动态 import 避开与 stores/user 的静态循环）——admin 与运营用户各落自己可见的首屏；未开通 dashboard 模块的租户直接落自己能看的页面，省一次守卫回退。大屏维持独立地址直达。升级预案：未来需要部署隔离（大屏放客户大厅/分域名）时升 Vite 多入口构建（同仓库 `admin/ops/screen` 三 HTML 入口），随时可拆。

回归：E2E 4/4（login.spec 断言 /dashboard 不受影响——admin 首个可访问页面即 Dashboard）、vitest 44/44、vue-tsc 绿。

## 积木化模块 + 免费付费分层 + 激活码授权 ✅（2026-11-04 晚，方案经用户确认）

| 项 | 实现 | 证据 |
|---|---|---|
| 模块注册表 | ModuleCatalog（system/service/ModuleCatalog.java）：15 个积木（4 免费 + 11 高阶），每个含 code/name/tier/menuPaths/menuPrefixes/apiPatterns；moduleOf() 委托派生（最长前缀优先），根治双表漂移（异构复审 P2-5 的最终闭环） | ModuleCatalogTest 4/4（种子路径覆盖/API 断言/tier 划分/精确路径优先） |
| 付费授权 | V38 tenant_module.expires_at（NULL=免费/永久）；TenantModuleProviderImpl.enabledModules 过滤过期（过期→未开通）、expiredModules 返回过期集；TenantModuleInterceptor 403 文案区分「未开通」与「已过期请续费」 | 运行时：吊销 reports→GET 403→grant 恢复→200 全闭环 |
| 激活码 | LicenseService：EMSL1.<b64url(payload)>.<b64url(HMAC-SHA256 前 16B)>；离线交付（admin 生成→客户输入激活→upsert tenant_module）；secret 读 energy.license.secret（空=启动随机+warn，生产须配置固定值）；签发校验（premium/已注册/≤20 个/到期 ≤5 年）；激活校验（验签/过期/未知积木） | LicenseServiceTest 4/4（签发→激活闭环/过期拒/篡改拒/免费拒签）；运行时：生成 89 字符、篡改码 400 |
| 授权管理接口 | TenantLicenseController（/api/licenses/**，admin 模块）：catalog/status/generate/activate/grant/revoke | 运行时全链路：吊销→403→开通→200→签发→篡改→400→me modules 正确 |
| 前端授权页 | admin/Licenses.vue：选租户 → 积木表格（tier/状态/到期）→ 行操作开通/吊销 + 激活码签发对话框（多选积木+到期日→生成码复制）+ 激活码输入激活 | 截图验证 |
| 菜单种子 | V39 /admin/licenses 菜单（系统管理组，admin 角色） | 侧边栏即插即用 |
| 模块归属更新 | ModuleCatalog.moduleOf 替代手写 if 链：/reports→reports、/carbon→carbon、/demand→demand、/oneline*→oneline、/workorders→workorder、/admin/dashboard-designer→bigscreen（漂移修正） | ModulePathRegistryTest + ModuleCatalogTest 双防回归 |
| ModuleAccessRules 归属变化 | premium 积木（computed-points/oneline/carbon/demand/reports/dashboards/work-orders）去 admin 兜底——租户开通本身就是门，admin 兜底会让旁路永远可用（运行时实证吊销后仍 200 的根因） | 运行时吊销后 403 实证 |

商业边界（如实声明）：授权是商业软保护（防误用/续费对账），非防破解安全边界——私有化部署客户拿得到 DB。技术上做到前端隐藏+后端拦截+激活码签名三层，写入 LicenseService javadoc。

tier 划分（用户确认）：
- 免费：dashboard（监控概览）、alert（告警中心+规则）、admin（后台管理）、energy（能耗分析含 AI 预测）
- 付费：storage（储能策略+AI 调度）、compute（虚拟电表）、revenue（收益+账单）、reports（报表中心）、carbon（能碳）、demand（需量）、oneline（一次图）、workorder（运维工单）、evcs（光储充）、vpp（虚拟电厂）、bigscreen（大屏+设计器）

回归：单测 263/263（+8 ModuleCatalog/LicenseService/ModulePathRegistry 更新）、IT 80/80、vitest 44/44、vue-tsc 绿、E2E 4/4；运行时期授权链路全 PASS；V1→V39 迁移全部成功；173 端点归类。

## 待实施

- **期 4**：智能报表模板（report_template + EasyExcel 导出）+ 看板/大屏拖拽（dashboard_config 草稿/发布两态，RuleFlow Pointer 方案迁移）
- **期 5**：能碳 v1（emission_factor + 折算 + 报表；**因子口径实现前交用户确认**）+ 需量分析页（读 bill_daily.demandFee/tariff_demand，纯展示）
- **期 6**：一次图完整编辑器 v1（one_line_diagram svg_json 草稿/发布 + 自研 SVG 编辑器 + SSE 实时联动；6a 编辑器/6b 运行态两次验收）
- 每期完成后追加本账本 + Kimi K3 异构复审该期 diff

## 双角色全场景打磨 + 场景分离 + 授权复审修复 ✅（2026-11-05 凌晨）

### 本轮功能

| 项 | 实现 | 证据 |
|---|---|---|
| 平台运营概览 | GET /api/platform/overview（JdbcTemplate 聚合：租户/站点/设备/在线/告警/授权到期）+ V40 菜单种子 + views/platform/Overview.vue（6 卡片 + 授权到期提醒表） | 截图 platform-overview-final.png；curl 200 |
| 场景分离 | BasicLayout 侧边栏顶部场景切换器（场景=菜单树顶层 M 组：首页/工商储/光储充/虚拟电厂/系统管理），切换只渲染该组子菜单，localStorage 持久化（经 codes 白名单校验），单场景用户隐藏 | 截图可见 5 场景 tab |
| 登录分流 | admin 且 menuPaths 含 /platform 时登录落 /platform（redirect 参数优先） | E2E login.spec 断言 /platform 通过 |
| 监控首页打磨 | StatCard 点击跳转 + 功率曲线 markPoint 峰值 + 饼图中心总电量 + 告警行 urgent/important 背景色（--el-table-tr-bg-color token）+ ChartCard 支持 #empty 定制空态插槽 | 截图 dashboard-polished.png（中心 5,428 可见） |
| 告警中心 | 转工单按钮按 workorder 积木显隐（未开通租户不显示，免点按钮吃 403） | admin（含 workorder）按钮可见；vue-tsc 绿 |
| 报表中心 | 此前已达标（默认 7 天窗口自动加载/导出 loading/空态），本轮确认无改动 | — |

### Kimi K3 异构复审（review-licensing-scene-2026-11-05.md）→ 需修复后通过 → 全部必修项已修

| 级别 | 条目 | 处置 |
|---|---|---|
| P0-1 | TenantLicenseController 无角色注解（javadoc 虚报） | 类级 @SaCheckRole({"SUPER_ADMIN","admin"}, OR) + activate 归属校验（tenantId==当前租户或 SUPER_ADMIN）；运营约定写入 javadoc（新租户必含 admin 行，FREE） |
| P1-2 | activate() 遗漏缓存失效 | 尾部补 tenantModuleProvider.invalidate(tenantId)，与 grant/revoke 同口径立即生效 |
| P1-3 | visibleMenuPaths 不过滤 expires_at | 天花板查询补 isNull(expiresAt) OR gt(expiresAt, now)，与拦截器单一口径 |
| P1-4 | /platform（V40）未登记 ModuleCatalog → 菜单被裁、分流失效（**运行时实证复现**） | admin.menuPaths 并入 /platform；ModuleCatalogTest/ModulePathRegistryTest 清单补录 |
| P1-5 | Licenses.vue toolbar 标签配对损坏（el-select 自闭合 + 游离 el-option/</el-select>） | 恢复 el-select > el-option 包裹结构 |
| **运行时追加** | **V39 /admin/licenses 同构漏网**（复审未抓到，截图验证时实证：menuPaths 32→31 缺 licenses，授权页被守卫弹回 dashboard） | admin.menuPaths 并入 /admin/licenses；两测试清单补录 + 版本注释补 V39 |
| P3-15/16 | Overview.vue 死 import、测试注释笔误 | 顺手清理 |

### 复审确认做对（摘）

验签先于 JSON 解析、MessageDigest.isEqual 常量时间比较、拦截器 fail-closed、403 文案区分未开通/已过期、localStorage 场景值白名单校验、JdbcTemplate 零拼接、ModuleCoverageValidator fail-fast。

### Backlog（P2/P3，不阻断合入）

- P2-6 激活码无租户绑定可跨租户重放（payload 加 tenantId；商业软保护定位下可接受）
- P2-7 HMAC 密钥熵无下限（启动校验 ≥32 字符 fail-fast + openssl rand -base64 32 文档）
- P2-8 Controller 入参健壮性（CCE/NFE/DateTimeParseException → 500 应转 400，换 DTO+@Validated）
- P2-9 防漂移单向（规则表引用未注册模块码静默失效 → 测试断言 RULES 模块码 ⊆ ModuleCatalog）
- P3-10 moduleOf 前缀裸 startsWith（改段边界 equals||startsWith(prefix+"/")）
- P3-11 licenseExpiring 不含已过期（最需续费租户不可见）
- P3-12/13 LicenseService N+1 与死字段、AuthServiceImpl 死字段
- P3-14 全链路 LocalDateTime 无时区（容器时区漂移敏感）
- P3-17 拦截器 anyOf 与菜单裁剪天然缝隙（只开通 B 的租户手输 URL 可达归 A 的页面）

### 回归证据（真实执行）

- 后端：mvn -o verify **BUILD SUCCESS**，单测 **263/263**、IT **80/80**（三次：修复前/修复后/licenses 追加修复后）
- 前端：vue-tsc 绿、vitest **44/44**、E2E **4/4**（login.spec 断言更新为 /platform——admin 分流是预期行为变化）
- 运行时（dev 库，V1→V40 全部迁移成功）：
  - /api/platform/overview 200；/api/licenses/catalog 200（类级 @SaCheckRole 不阻 SUPER_ADMIN）
  - me/menus 32 条含 /platform + /admin/licenses（修复前 31 条缺两者之一）
  - admin 登录落地 /platform（截图）；/admin/licenses 授权页完整渲染 15 积木（截图）
  - dashboard 饼图中心总电量/场景切换器可见（截图）

### Backlog 清偿（2026-11-05 上午，复审 P2/P3 全清 + 意外挖出模块环）

| 项 | 处置 | 证据 |
|---|---|---|
| P2-6 激活码无租户绑定可重放 | payload 增 `tenantId`（签发选定、激活校验一致）；跨租户激活 403、旧格式存量码 400 提示重签（codeForLegacy 供测试构造）；前端签发对话框传当前租户 | 单测 tenantBindingEnforced；运行时：签发 107 字符码 → 激活租户 1 成功 |
| P2-7 HMAC 密钥弱口令可爆破 | 配置 secret <32 字符启动 fail-fast（IllegalStateException），javadoc 给 openssl rand -base64 32 | 单测 weakSecretRejected |
| P2-8 入参异常 500 | controller 加 reqTenantId/reqModules/reqString/optExpiry 校验 helper，类型/解析错误统一业务码 400 | 运行时：tenantId=abc → `{"code":400,"message":"tenantId 须为数字"}`；bad-date → 400 |
| P2-9 防漂移单向 | ModuleAccessRules.referencedModules()（public，测试支撑）+ ModuleCatalogTest 断言规则引用码 ⊆ 注册码，拼错码即测试红 | 单测 ruleReferencedModulesAllRegistered |
| P3-10 moduleOf 裸 startsWith | 前缀匹配改段边界（equals || startsWith(prefix+"/")） | — |
| P3-11 到期提醒漏已过期 | SQL 去 `> now()` 上界、增 `expired` 布尔列；前端「已过期」danger tag 区分 | 运行时 200（dev 库当前无到期/过期行，空表正确） |
| P3-12/15 死代码与前端残留 | LicenseService.secretNote/PostConstruct import、AuthServiceImpl.tenantModuleMapper 死字段清除；Licenses.vue 激活成功清空输入、吊销按钮防重 | — |

**意外收获——site↔system 模块环（陈旧编译产物掩盖的真债）**：清理死字段后全量重编触发 ArchUnit 爆环——site→system（SiteServiceImpl→SysUserMapper、@OpLog）+ system→site（AuthServiceImpl→ISiteService）双向成环。此前 verify 绿是增量编译未重编 site 的假绿（环在 HEAD 就存在，非本轮引入）。解法沿用 TenantModuleProvider 先例：common.spi 新增 `VisibleSitesProvider`，site 侧 VisibleSitesProviderImpl 委托 ISiteService，AuthServiceImpl 改走 SPI——system→site 边消失，环断。 | mvn verify BUILD SUCCESS（266/266 + 80/80，ArchUnit 绿）

**回归**：单测 **266/266**（+3：租户绑定/弱密钥/反向防漂移）、IT **80/80**、vitest 44/44、vue-tsc 绿、E2E 4/4；运行时激活码租户绑定链路 + 400 文案实证。

### 复审二轮（P2/P3 清偿增量，review-p2-backlog-2026-11-05.md）→ 需修复后通过 → 必修全清

| 级别 | 条目 | 处置 |
|---|---|---|
| P1-1 | 平台概览无角色门，任意登录用户可读全租户聚合与授权明细 | 类级 @SaCheckRole("SUPER_ADMIN")；运行时 SUPER_ADMIN 200 实证 |
| P1-2 | grant/revoke/generate 对 admin 角色无租户作用域（开通权下放=计费绕过） | generate/grant/revoke 方法级 @SaCheckRole("SUPER_ADMIN")（平台侧计费动作不下放）；status 加 tenantId==current || SUPER_ADMIN 作用域；前端签发/开通按钮按 isSuperAdmin 显隐（'输入激活码'保留给租户自助激活） |
| P2-1 | BusinessException(String) 默认 500，generate 业务校验未 400 化 | 实证默认码=500 后全部显式 400；运行时「免费积木无需签发授权」→ code 400 |
| P2-4 | insert+catch 回读在 PG 约束冲突后事务 aborted 必 500 | TenantModuleMapper 加原生 upsert：upsertGrant（激活，GREATEST 保留长授权）/upsertGrantRaw（平台开通，覆写语义允许主动调整）；activate/grant 全部改走 |
| P3-3 | 重放更早到期码会缩短已有长授权 | upsertGrant SQL 内 GREATEST(COALESCE(existing,excluded), excluded)——降权只能走 revoke 显式操作 |
| P3-7 | 过期+旧格式交叉时报「已过期」误导 | tenantId 绑定校验提前至验期之前 |
| P3-4 | reqModules 硬编码 20 与 MAX_MODULES 双份 | LicenseService.MAX_MODULES 改 public，controller 引用同源 |
| P3-5 | status 15 次 selectOne N+1；licenseExpiring 无 LIMIT | selectByTenantId 一次拉取内存组装；SQL LIMIT 100 |
| P3-6 | AuthServiceImpl 残留 TenantModule import | 清除 |
| P2-3 | 吊销防重竞态（confirm 后置+全局单 flag） | 行级 pendingRevokes Set 前置于 confirm + 吞取消；revoking 请求期锁全表 |
| 不修（记录） | P2-2 熵判定（长度下限→解码熵估算）与启动炸弹权衡：v1 未上线+生产才配密钥，fail-fast 语义保留；P3-1 codeForLegacy 留 main（测试需访问 secret）；P3-2 已随 P3-7 顺手补 expiry/modules 非空防御 | backlog |

断环语义等价性专项：复审确认通过（null=超管透传完整、Bean 图无环、ArchUnit 绿）。

**回归**：mvn -o verify **BUILD SUCCESS 266/266 + 80/80**；vue-tsc 绿、vitest 44/44、E2E **6/6**（+2 platform/licenses 保护）；运行时：SUPER_ADMIN generate/grant/revoke/platform 200、免费积木签发 400、status 自查 200。

### 收尾增补（2026-11-05 上午）

- **授权操作审计**：generate/activate/grant/revoke 四写操作补 @OpLog（module=积木授权），运行时实证 `sys_operation_log` 落「签发激活码」「激活授权」记录——操作日志页可审计授权全链路（轮 5 验证点闭环）。
- **移动端兼容排查**：mobile 调用面（alert/auth/billing/devices/revenue/sites）全部在模块门既有归属内，403 文案透出页面错误态、登录响应 modules 字段已解析、无 /api/licenses 依赖——模块门与激活码契约变更对移动端零改动。
- **运营手册**：platform-ops.md 追加「积木授权运营手册」节（角色门禁矩阵、6 条运营约定：新租户必含 admin 行/码绑定租户/不缩短授权/密钥要求/到期提醒口径/软保护定位）。
- **回归**：mvn verify **BUILD SUCCESS 266/266 + 80/80**、E2E **6/6**；最终 jar（含 @OpLog）已在 8081 运行。

### 整体复核（2026-11-05，用户要求端到端复核）

| 复核面 | 方法 | 结论 |
|---|---|---|
| 改动全景 | git status/diff 对照 | 工作区含各期累积改动（不提交纪律），本轮授权/平台/断环文件无意外改动 |
| 菜单四方对齐 | **实测**：psql 拉 dev 库 32 条 C 路径逐一比对 ModuleCatalog 源码 | 31 条精确登记 + 1 条（/system/alert-rules）走 admin 前缀兜底（功能正确）；/evcs·/system·/vpp 为 M 目录前缀（设计如此）；规则引用 15 模块码全部注册、无幽灵路径 |
| 角色门矩阵 | 源码核对 | 类级 OR（SUPER_ADMIN/admin）+ generate/grant/revoke 方法级仅 SUPER_ADMIN + status/activate 租户作用域 + @OpLog 四写——与复审 P1-2 收敛一致 |
| upsert 语义 | **补 LicenseUpsertIT 4 用例**（PG 级） | **发现并修复真缺陷**：upsertGrant 原用 COALESCE(existing, excluded) 取 max，永久（NULL）授权被短码激活会误缩为短码——改 CASE 显式判空保留 NULL；新增 IT 锁定 4 行为：长授权不被短码缩短/永久不被缩短/平台开通覆写语义/吊销后重激活恢复 |
| 编译真伪 | **mvn clean verify 全量重编**（防 site↔system 环类假绿） | BUILD SUCCESS：单测 266/266、IT **84/84**（+4）；无隐藏环 |
| 运行时 | 冒烟 | platform/status/catalog 200；E2E 6/6；vitest 44/44；vue-tsc 绿 |
| 移动端 | 调用面排查 | 13 端点全部在模块门既有归属内，零改动（详见上节） |

复核净产出：1 个真缺陷修复（永久授权缩短）+ 4 个 DB 级回归锁 + clean verify 验收基线。

### 双角色后台分离（2026-11-05，用户复核发现的核心逻辑缺陷）

**缺陷实证**：客户租户用户（demo_ops，无角色绑定）登录后看到与超管几乎相同的后台——32 条菜单含 12+ 条平台管理面（站点/用户/角色/白标/操作日志/授权/大屏设计器），且这些页面 API 全部可达（admin 积木 FREE 恒在 + "无角色绑定继承租户模块全量"规则 + 前端无超管守卫）。双角色后台一样 = 商业模型与安全双重缺陷。

**方案**：admin 积木语义收敛为「平台管理面」，按**当前用户是否超管**（而非租户是否开通）三层收口——
1. **API 层**：TenantModuleInterceptor 对 anyOf 恰为 admin 的纯平台接口（/api/system、/api/users、/api/licenses、/api/platform、站点/设备写、白标、电价、静默等）非超管一律 403「平台管理功能仅平台方可用」；含 admin 但有业务旁路的接口（/api/evcs/**=evcs|admin）不拦——客户开通业务积木即可用。超管豁免，无会话 fail-closed。
2. **菜单层**：visibleMenuPaths 非超管剔除平台管理面路径（/admin/*、/system/*、/wizard/*、/platform）——按路径前缀而非积木码判定（/admin/dashboard-designer 商业归属 bigscreen，但页面属平台配置面）。
3. **快照层**：AuthServiceImpl login/me 的 modules 非超管剔除 admin（前端路由守卫/按钮显隐联动）。
4. **前端**：/platform 路由 meta.superOnly（isSuperAdmin=rawRoles 含 SUPER_ADMIN；admin 角色码的租户管理员不算平台方）。登录分流自动兼容（menuPaths 已不含 /platform，客户落 /dashboard）。

**运行时实证**（浏览器截图 client-view-demo-ops.png + curl）：
- 超管：modules 15 含 admin、菜单 32 条、场景切换器 5 个（含系统管理）、落 /platform
- 客户 demo_ops：modules 14 不含 admin、菜单 **18 条**纯业务、场景切换器 **4 个**（无系统管理）、落 /dashboard
- 客户直调 /api/system/users → 业务码 403；业务读（/api/sites、/api/alert/records）200 不受影响

**测试**：拦截器单测 admin 门 fail-closed 化（+1 用例）；新增 ClientMenuScopeIT 5 用例（客户 modules 剔除/菜单剔除/API 403/业务读正常/超管不受影响）；UserMenuIT 语义修正（继承=业务侧全量）；EmptySiteScopeIT/EvcsPricingIT 回归过（告警规则归还 alert 积木读端、纯 admin 判定不误伤 evcs|admin 旁路）。mvn verify **BUILD SUCCESS 267/267 + 89/89**（IT +5）、vue-tsc 绿、vitest 44/44、E2E 6/6。

**设计取舍（如实）**：「站点管理」「设备管理」页面当前整页随管理面收走；客户租户如需自助维护自己站点，后续迭代可拆「业务自助站点页」（读公共+站点守卫已有地基），v1 不做。

### 资产自助划界（2026-11-05，用户定界修正：站点/设备是客户自有资产，与 admin 无关除非自营）

上一轮把站点/设备随管理面收走是归属判定错误。本轮按「资产归客户、配置归平台」重划：

**新增 FREE 积木 `asset`（资产自助）**：/asset/sites、/asset/devices、/asset/wizard + API 依赖（/api/sites/**、/api/devices/**、device-auth keys）。告警规则（/alert/rules，URL 从 /system/alert-rules 迁移）随告警中心归 alert 积木。admin 积木更名「平台管理」，剩余：平台概览/物模型/用户/角色/授权/操作日志/电价/白标/用户站点绑定。

**三层同步**：
- V41 迁移：4 行 sys_menu 改 path + parent 挪工商储组 + 租户 1 补 asset 行（回滚语句齐全）
- ModuleAccessRules：站点/设备写、device-auth keys 改 admin|asset 双归属（平台代管或客户自助）；拦截器纯 admin 门不误伤双归属规则
- 服务层补防越权：SiteServiceImpl.saveSite 更新分支/deleteSite 原本无可见性校验（放开客户自助前必须补），加 TenantContext.assertSiteVisible（超管不受限）；设备写原有守卫不动
- 前端：router 4 条路由改 path/module（meta.module=asset×3、alert×1）并**去掉 roles:['admin']**（客户页面非管理页）；5 处引用替换（BasicLayout 静态兜底×4、DeviceDetail/DeviceWizard 跳转、InvestmentPayback/AiErrorAlert 链接）

**运行时实证**（截图 client-asset-sites.png）：
- 客户 demo_ops：modules 15（含 asset 不含 admin）、菜单 22 条（18 业务+4 资产自助，工商储组可见站点管理/设备列表/设备接入向导/告警规则）、成功打开 /asset/sites 看到自己可见的 2 站点并可编辑/新建
- 超管：modules 16（asset+admin 全量）、管理面原样
- E2E 6/6（licenses 永久免费 tag 4→5 随 FREE 积木 +1 更新）；mvn verify BUILD SUCCESS 267/267 + 89/89；vue-tsc 绿、vitest 44/44

**定界备忘（backlog 待用户后续确认）**：电价方案（tariff，绑定站点的客户计费配置）与用户/角色管理（租户内用户）当前仍留平台管理面——按同样逻辑未来可下放租户管理员自助，v1 不动。

### 用户拍板双修（2026-11-05）：电价模板双轨 + 用户/角色各自管理

**1. 电价双轨（模板+实例）**：平台维护权威「电价模板」（tariff_scheme.is_template=1，site_id 放宽可空，V43），客户一键引用（copyFromTemplate 复制方案+分时时段+阶梯子表，绑定自己站点）或自建；页面顶部模板卡片区（截图 client-tariff-template.png）。模板写=SUPER_ADMIN 专属端点；模板行保护：站点方案端点触达模板行→非超管 403；GET /templates 登录可读（客户引用入口）。规则 /api/tariff/** = admin|asset 双归属，服务层 assertSiteVisible 5 处守卫既有。

**2. 用户/角色各自管理（租户隔离）**：
- 真锚点修正：先按 tenant_id 过滤，但 v1 演示库全表 tenant_id=1 无区分度（SUPER_ADMIN 混进客户列表——OrgAccessIT 首轮即复现）→ V45 新增 `sys_role.scope`（PLATFORM/TENANT，SUPER_ADMIN 标 PLATFORM）；服务层全部改按 scope 锚定。
- 客户侧新 API：/api/org/users、/api/org/roles（OrgUserController/OrgRoleController，复用 ISysUserService/ISysRoleService，规则 admin|asset），V44 菜单「组织管理」组（/org/users、/org/roles，/org 前缀非管理面→客户自动继承）；前端路由复用管理页组件。
- 越权防线（服务层，OrgAccessIT 3 用例全过）：非超管角色列表只含 TENANT scope；建角色强制 scope=TENANT + 保留角色码 SUPER_ADMIN 拒用；改/删/分配菜单遇 PLATFORM 角色 404（防探测）；建用户强制本租户归属；绑角色遇 PLATFORM（如 SUPER_ADMIN）→ 403「无权绑定平台全局角色」（运行时实证）；改/删平台管理员账号（username=admin）→ 403。平台侧全视角 /api/users、/api/system/roles 保持纯 admin 门（超管专属）不变。
- **顺带修复存量 Bug**：V2/V4/V20 种子手工指定 id 未推进 BIGSERIAL 序列——新库首次自动 insert（建角色/用户/菜单）即撞主键 500（OrgAccessIT 首轮复现）。V45 setval 校准 sys_role/sys_user/sys_menu 三张表序列，对存量部署同样是必要修复。

**回归**：mvn verify **BUILD SUCCESS 267/267 + 92/92**（+3 OrgAccessIT）；vue-tsc 绿、vitest 44/44、E2E 6/6；运行时：超管建模板→客户读模板可见→客户管理员建角色成功→绑 SUPER_ADMIN 403 全链实证。
