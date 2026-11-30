# 场景包 / 场景运行时 对应的底座能力说明

> 更新时间：2026-11-30 · 基线：V97 · 状态：能力对齐说明（现状口径，非历史快照）
> 输入物：`智控魔方-场景运行时-demo.html`（单文件前端原型，全程前端仿真）
> 落点底座：本仓库 `energy-ems-v2`（源枢能源管理平台）

---

## 0. 一句话结论

**智控魔方是"产品层"，energy-ems-v2 是"底座层"。**
底座已经具备场景运行所需的**全部原子能力**（接入、遥测、指标、规则、告警、工单、看板、报表、租户、授权、AI、审计），
缺的不是运行时能力，而是**「场景包」这一层抽象**：包、版本、依赖 DAG、契约校验、发布审批、实例化与回滚。

具体地：

- **可直接复用（约 80%）**：告警责任链、工单状态机、设备接入与物模型、租户隔离、积木授权、看板/报表、
  V96 领域模型基座、AI 引擎、数据质量引擎 —— 这些都已在底座生产实现并有自动化回归。
- **必须新建（约 20%）**：场景包实体与生命周期、能力组件（积木）库的依赖建模、包级发布/升级/回滚、
  多级空间树、"实例 + 覆盖层"两层模型、订阅计量、场景化菜单与指标口径。
- **关键结论**：底座的**原子能力不随行业场景变化**。8 个场景包里，
  能源 / 园区 / 工商储能 / 充电站 4 个底座已原生覆盖；冷链 / 消防 / 户用 3 个**只需要新增配置**，
  不需要新增底座能力 —— 这正是"场景包"模式存在的价值。

---

## 1. 两者的分层关系

```
┌──────────────────────────────────────────────────────────────────────┐
│ 智控魔方（demo / 产品层）                                            │
│                                                                     │
│  运营指挥中心     场景产品中心         客户交付中心     场景运行时    │
│  运营态势/告警    编排/目录/组件库     授权/交付/工作台  驾驶舱/告警/   │
│  治理/工单        AI 顾问/体检/发布    套餐/订阅        工单/资产/…    │
│                                                                     │
│  横切：AI 巡检雷达 · AI 场景生成器 · 审计留痕 · 数据质量治理          │
└──────────────────────────────────────────────────────────────────────┘
                          │  场景包 = 纯声明式配置（9 维拼装）
                          │  空间→资产类型→指标→事件→规则→动作→工单流→看板→报表
                          ▼
┌──────────────────────────────────────────────────────────────────────┐
│ energy-ems-v2（底座层 / energy-admin 单体）                          │
│                                                                     │
│  system  租户·用户·角色·菜单·积木授权·白标·操作审计                  │
│  site    站点档案·用户站点绑定（数据隔离锚点）                         │
│  device  产品物模型·设备台账·生命周期·命令下发·遥测缓冲               │
│  iot     协议 SPI(mqtt/modbus/iec104)·EMQX 认证·设备 API-Key         │
│  compute 虚拟点位（受限公式派生指标）                                │
│  alert   阈值→去重→通知 责任链 · 静默 · 通知渠道                     │
│  workorder 工单状态机 · 告警转单 · outbox                           │
│  dashboard/report/oneline 看板·报表·一次图                           │
│  enterprise V96 领域模型基座 + V97 八项能力引擎                      │
│  ai      预测·回测·TOU 建议·LLM 运营诊断·策略灰度                    │
│  evcs/vpp/billing/revenue/tariff/demand/carbon/ocpp 行业与结算域      │
└──────────────────────────────────────────────────────────────────────┘
```

demo 自己给出的口径与这个分层一致（`DEFAULT_ANALYTICS.note`）：

> "共用底座提供资产、告警、工单、报表闭环；场景包决定行业指标、菜单名称和分析视角。"

demo 全部数据是前端仿真（`stepProject()` 用 `Math.random()` 生成曲线与故障），
**不是**底座能力的实现；底座的对应能力是真库、真协议、真计费。

---

## 2. 底座能力全景（13 个能力域）

下面按"底座能力域 → demo 对应积木 → 现有实现 → 覆盖度"列出对齐结果。
覆盖度口径：**齐备** = demo 需要的形态底座已有；**部分** = 底座有但语义/粒度不同；**缺** = 需新建。

| # | 底座能力域 | demo 对应积木 | 底座现有实现（可点开核对） | 覆盖度 |
|---|---|---|---|---|
| B1 | 租户与数据隔离 | 租户、客户、项目 | `common/context/TenantContext`、`site/entity/Site`、`site/entity/UserSite`、`site/VisibleSitesProviderImpl` | **部分**：底座隔离锚点是"站点"，demo 是"租户→项目→空间树"三层 |
| B2 | 组织、角色与菜单 | 成员权限中心、菜单裁剪 | `system/controller/OrgUserController`、`OrgRoleController`、`UserSiteController`、`SysMenu`、`MeMenuController` | 齐备（按站点定界，非按空间） |
| B3 | 积木目录与授权订阅 | 能力组件中心、客户授权中心、套餐 | `system/service/ModuleCatalog`（code/name/tier/group/menuPaths/apiPatterns）、`system/entity/TenantModule`、`TenantLicenseController`（`/api/licenses`）、`platform/PlatformOverviewController` | **部分**：已有"积木"概念，但码是 16 个功能模块，不是场景包 |
| B4 | 设备接入与物模型 | 资产类型、设备绑定、接入治理 | `device/entity/ProductTemplate`（`thingModelJson` jsonb / `parentId` 派生）、`device/entity/DeviceInstance`（siteId/productId/sn/protocol）、`device/thingmodel/ThingModelService` + `ThingModelVersion` | 齐备（demo 的 `attrMap` = 物模型属性子集） |
| B5 | 遥测与实时状态 | 指标、运行链路 | `device/service/TelemetryBuffer`、`TelemetryService`、`DeviceStateWriter`、`common/realtime/RealtimeController`（SSE） | 齐备 |
| B6 | 指标派生 | 指标（由资产类型派生）、虚拟点位 | `compute/ComputedPoint`（受限公式 `{code}` 引用 + `FormulaParser`） | 齐备 |
| B7 | 规则与告警责任链 | 规则、事件、告警治理 | `alert/entity/AlertRule`（`isTemplate` 平台模板 / `sort` 命中即停 / `level` urgent-important-info）、`ThresholdNode`→`DedupNode`→`NotifyNode`（`ChainAlertEvaluator`）、`AlertRecord`、`AlertSilence`、`AlertChannel`（webhook/邮件/企微） | 齐备。demo 的"规则只产候选、告警中心建告警"与责任链语义一致 |
| B8 | 工单闭环 | 工单调度、工单流程 | `workorder/WorkOrder`（open→processing→resolved→closed、`priority`、`deadline`、`assigneeId`）、`WorkOrderService.ALLOWED_ACTIONS`、`eventbus/WorkOrderOutboxRelay` | **部分**：底座工单状态机固定，缺"流程模板（步骤/角色花名册/通知渠道）" |
| B9 | 看板 / 报表 / 拓扑 | 看板、报表、空间态势图 | `dashboard/DashboardConfig`（`draftJson`/`publishedJson` 两态）、`report/ReportTemplate`（`rowsJson` ref/label/agg）、`oneline/OneLineDiagram`（nodes/links/bindings） | **部分**：看板/报表是自由配置，不是场景包驱动的口径与命名 |
| B10 | 领域模型基座 + 能力引擎 | 组件契约、依赖 DAG、动作副作用 | `enterprise/entity/DomainObject｜DomainRelation｜DomainRule｜DomainEvent｜DomainTypeCatalog`、`DomainSchemaValidator`、`RuleExpressionEvaluator`、`DomainModelService`（版本乐观并发 + `eventKey` 幂等 + 站点可见性）、V97 八项引擎 | 齐备（最接近"积木契约"的一套现成设施） |
| B11 | AI 能力 | AI 场景生成器、体检雷达、阈值建议、根因 | `ai/controller/AiController`（负荷/光伏预测、MAPE 回测、TOU 建议、LLM 运营诊断、策略灰度+离线评估）、`enterprise/service/AiPlatformService`（特征版本、训练态迁移、实验分流、PSI 漂移） | **部分**：有"分析型 AI"，缺"配置生成型 AI"通道 |
| B12 | 数据质量与外部集成 | 数据质量评分、AI 治理补绑、外部 API 动作 | `enterprise/service/DataQualityService` + `DataQualityFinding`、`enterprise/engine/DataQualityEngine`、`IntegrationSyncJob` + `IntegrationSyncEngine`（HMAC 验签/退避重试） | 齐备 |
| B13 | 审计与可观测 | 审计留痕中心 | `system/aop/OpLog` + `OpLogAspect`、`system/entity/SysOperationLog`、`enterprise/DomainEvent`、`common` 错误码语义与 SSRF 守卫、20 项 Prometheus 指标 | 齐备 |

---

## 3. 逐个 demo 积木的底座落点

demo 把能力拆成 9 类积木（CATS）。下表是每一类在底座的真实落点与差异。

| demo 积木 | 语义 | 底座落点 | 差异 / 需要注意 |
|---|---|---|---|
| `space` 空间结构 | 多级空间树（基地→库区→冷库），带数据域 | `site`（**平铺**，无 `parent_id`）+ `UserSite`（用户-站点绑定） | **需新建空间树**：底座的"站点"是平的，`site.type` 仅 factory/evcs/home。可用 `enterprise/DomainRelation` 表达层级，但需新增空间实体 |
| `assetType` 资产类型 | 产品 + 携带指标（`attrMap`） | `product_template`（`thingModelJson`）+ `device_type` + `manufacturer` | 齐备。demo 的 `attrMap` 就是物模型属性的一个子集投影 |
| `metric` 指标 | 由资产类型派生，带量程/临界/枚举 | 物模型属性 + 遥测时序 + `computed_point` 派生 | 齐备。demo 的 `nominal/band/crit/noise` 是仿真参数，底座用真实上报值 |
| `event` 事件类型 | 指标越限的业务语义 | `domain_event`（`eventKey` 幂等）+ `alert` 事件消费链 | 齐备 |
| `rule` 规则 | 指标 + 比较符 + 阈值 + 持续时长 + 级别 + 责任人 + 动作 | `alert_rule`（`metric/op/threshold/level/messageTpl/isTemplate/sort`）+ `domain_rule`（声明式表达式 `all/any/not/equals/exceeds/in`） | **需补两点**：① 持续时长 `durMin`（底座目前是即时阈值 + 去重）；② 规则的**动作绑定**（见下） |
| `action` 动作 | 通知/工单/短信/设备指令/外部 API/触发另一策略 | `DeviceCommandService` + `CommandGuard`（设备指令）、`AlertChannel` + `WebhookNotifier`（通知）、`WorkOrderService`（工单）、`IntegrationSyncJob`（外部 API） | 齐备到"能发"，缺"规则动作编排"这一层绑定关系（底座目前是告警中心统一扇出） |
| `ticketFlow` 工单流程 | 步骤 + 角色花名册 + 通知渠道 | `work_order` 状态机 + `SysUser`/`SysRole`（角色） | **需新建流程模板**：底座状态机固定 4 态且不区分流程模板；demo 的 `roster`/`notify`/SLA 分级（严重 2-4-20 / 重要 3-6-40 / 提示 5-10-60）需建模 |
| `dashboard` 看板 | 空间态势图 / 台账 / 趋势 / 驾驶舱 | `dashboard_config`（草稿/发布两态 + 1920×1080 画布） | **需补**：场景包驱动的"卡片类型白名单 + 指标口径"绑定 |
| `report` 报表 | 日报/月报/能耗/故障/SLA | `report_template`（行=站点遥测指标、列=完整自然日）+ Excel 导出 | **需补**：周期维度目前只有 day，无月报与 SLA 类报表 |

---

## 4. 场景包（Package）层的落点与缺口

demo 的"场景包"是**纯声明式配置**，底座目前没有对应实体。可复用的零件与需要新建的部分如下。

### 4.1 可复用的零件

| demo 场景包要素 | 底座已有的近似物 | 复用方式 |
|---|---|---|
| 积木目录（模块库） | `ModuleCatalog`（16 个功能模块，带 tier/group/menuPaths/apiPatterns） | 扩成 `ModuleDef` 的第二类：**场景组件**（space/assetType/metric/event/rule/action/ticketFlow/dashboard/report） |
| 类型字典（先登记才能用） | `domain_type_catalog`（domain/kind/typeCode 单一来源，`requireType` 强制登记） | **直接照搬这个模式**：场景积木类型必须先登记，否则不可发布 |
| 契约校验（输入/输出/依赖/副作用/失败语义） | `DomainSchemaValidator` + `RuleExpressionEvaluator.validate` | 把 demo 的 `moduleContract()` 落成"积木 schema 注册 + 发布前校验" |
| 依赖 DAG 与悬空依赖检测 | `DomainModelService` 关系两端校验 | 底座补一个场景积木级 DAG 校验器（demo 侧为 `detectDagCycle`） |
| 版本号与乐观并发 | `domain_object.version` + `updateWithVersion`（冲突 409） | 场景包版本沿用同款乐观并发语义 |
| 模板层 / 实例层两层模型 | `alert_rule.is_template`（平台模板行 vs 租户规则行）+ 匹配顺序 | **这是底座已有的最佳先例**：场景包 = 模板层，实例 = 租户层 |
| 幂等事件键 | `domain_event.event_key` 唯一索引 + 重复返回 200 | 实例化、升级、发布事件沿用 |
| 授权与到期 | `tenant_module` + `LicenseService`（激活码签发/激活/吊销）+ `expires_at` | 场景包授权沿用"免费/付费 tier + 到期"语义 |

### 4.2 必须新建的（缺口清单）

| # | 缺口 | demo 依据 | 底座现状 | 优先级 |
|---|---|---|---|---|
| G1 | **场景包实体与生命周期** | DRAFT→VALIDATED→SANDBOXED→PUBLISHED→AUTHORIZED→INSTANTIATED→UPGRADE_AVAILABLE | 无 package 表 | P0 |
| G2 | **包版本 / manifest / 兼容策略** | semver、`minor_compatible`、`manual_confirm`、manifest 文本块 | 无；底座有 `billVersion` 版本链与 VPP 更正链可参考 | P0 |
| G3 | **发布审批 + 人工确认升级 + 回滚点** | 发布抽屉：契约校验 / 流程影响 / 实例影响 / 回滚策略四段差异报告，逐实例确认 | 无发布流程；`domain_object` 只有乐观并发 | P0 |
| G4 | **能力组件（积木）库 + 依赖/被依赖 + 级联影响** | `modNeeds` / `modDependents` / `cascadeBanner` | `ModuleCatalog` 是功能模块目录，`domain_type_catalog` 是类型字典，两者都不是可编排积木 | P0 |
| G5 | **多级空间树** | `sp_warehouse` 树 + `spacePath()` + 空间级数据域（`inScope`） | `site` 平铺 | P0 |
| G6 | **实例（Project）层 + 覆盖层（override）** | 场景包 → 授权 → 实例（自己的资产/空间/规则覆盖/工单流）；`pr.overrides[ruleCode].th` 只改实例不改标准包 | 底座只有 tenant→site→device，无实例层；`alert_rule` 模板/实例两层不分级覆盖 | P0 |
| G7 | **工单流程模板 + SLA 分级 + 升级链** | `ticketFlow`（steps/roster/notify）+ `slaFor(level)` + 超时升级 | 工单状态机固定 4 态，无流程模板、无 SLA 分级定义 | P1 |
| G8 | **场景化菜单与指标口径** | 每个场景包自带 `nav`（菜单名与分组）与 `SCENE_ANALYTICS`（卡片/轴/报表行/签名图） | `sys_menu` + `ModuleCatalog.menuPaths` 静态；看板为自由布局 | P1 |
| G9 | **订阅计量（套餐 / 额度 / 到期）** | `PLANS` 三档：资产数、包数、短信条数、API 调用量、特性开关；升级/续费申请与审批 | `tenant_module.expires_at` 只管模块到期，无用量计量、无套餐 | P1 |
| G10 | **配置生成型 AI 通道** | LLM 在受限词表内选 id → JSON 抽取 → 归一化 → 自动修复 → 体检 → 沙盒预览 | `ai` 域是分析型 AI（预测/诊断/建议），无"生成领域配置"通道 | P1 |
| G11 | **知识沉淀（SOP 库）** | 验收通过的工单自动沉淀为 SOP 条目 | 无知识库 | P2 |
| G12 | **跨场景包运营态势** | `ops_dash`：跨租户项目/告警/工单总览 | `PlatformOverviewController` 有租户/站点/设备/告警/授权到期聚合，但无"场景/应用"维度 | P2 |

---

## 5. 8 个场景包对底座的复用度

底座的行业能力是"能源生产与交易"向的，所以**场景包不是等价的**。逐个看：

| demo 场景包 | 底座原生覆盖度 | 结论 |
|---|---|---|
| ⚡ 能源管理 | **高** | `/energy/analysis`、`/demand`、`/compute/points`、`/dashboard` 可直接对应"能耗统计、需量越限、峰谷分析、节能策略" |
| 🏢 智慧园区 | **高** | `/dashboard` + `/asset/sites` + 告警/工单/报表 + `/bigscreen` 覆盖"配电、环境、工单、园区经营看板" |
| 🔋 工商储能站 | **高** | `/strategy/energy-storage`、`/revenue/report`、`/vpp/*`、`/billing` + `evcs/storage` 覆盖"电芯过温、PCS 过载、储能安全、月度经营" |
| 🔌 充电站监控 | **高** | `/evcs/*` + `ChargeSession` + OCPP 覆盖"桩故障、枪温、巡检、故障报表"；枪温需在物模型里补点 |
| 🏭 智慧厂区 | **中** | `site.type=factory`、配电告警、工单可用；现场安全指标需补物模型点 |
| 🏠 户用储能 | **中** | `site.type=home` 存在，但缺"用户侧服务/客服工单/户用收益报表"的产品化路径 |
| ❄️ 冷链监控 | **低** | 底座无冷链语义，但所需原子能力（温湿度遥测、越限告警、工单、报表）全有 → **只需新增配置** |
| 🧯 消防监控 | **低** | 底座无消防语义，声光联动需 `device` 命令下发 + 告警链 → **只需新增配置 + 一条联动动作** |

**这张表就是"场景包模式"的价值证明**：底座覆盖弱的场景（冷链、消防）缺的不是能力，是配置。
反过来，覆盖强的场景（储能、充电）也说明底座本身已是一个"深场景"实现 —— 它同时说明
**底座不该被做成只为某一个行业服务的系统**，而应把行业语义全部上移到场景包层。

---

## 6. 落地路径建议

分三步走，每步都能独立交付价值，且不推翻已有底座。

### 第一步：把"包"立起来（P0，约等于新增 1 个业务域）

新建 `scene` 域，沿用 `enterprise` 的成熟范式：

```
scene_package            场景包（id/code/name/icon/version/lifecycle/manifest_json）
scene_component           能力组件（category/code/name/contract_json/schema_version）
scene_component_dep       组件依赖边（needs / dependents，供 DAG 校验与级联影响）
scene_package_component   包↔组件引用（带参数覆盖）
scene_instance            实例（租户下的一次场景应用，指向 package + 版本快照）
scene_instance_override   实例覆盖层（规则阈值、工单流程、菜单名）
scene_space               多级空间树
scene_space_asset         空间 ↔ 资产挂载
scene_release             发布记录（版本、审批人、差异报告、回滚点）
```

复用清单（不新建、只接线）：

- 类型登记 → `domain_type_catalog` 同款强制登记模式；
- 契约校验 → `DomainSchemaValidator` 同款"发布前 reject"；
- 版本并发 → `domain_object.version` + 409 冲突语义；
- 幂等事件 → `domain_event.event_key`；
- 授权到期 → `tenant_module.expires_at` + `LicenseService`。

### 第二步：把运行时接上（P1）

实例化后，把底座既有域"投影"成场景视图，**不改底座语义**：

| demo 运行时页面 | 底座数据来源 |
|---|---|
| 运营驾驶舱 | `dashboard` 聚合 + 场景包指定的卡片口径 |
| 告警治理 | `alert_record` + `alert_rule`（实例覆盖层过滤） |
| 工单调度 | `work_order` + 场景包指定的流程模板与 SLA |
| 空间资产 | `scene_space` 树 + `device_instance` |
| 设备绑定 | `device_instance` + `product_template`（AI 推荐改用 `ThingPointMapFacade`） |
| 运行链路 | `TelemetryBuffer` → `alert` 责任链 → `work_order` 的链路埋点 |
| 策略编排 | `alert_rule` + `computed_point` + `device` 命令下发 |
| 经营看板 | `dashboard_config` + 场景包口径 |
| 分析报表 | `report_template` + `billing`/`revenue` |
| 数据质量治理 | `DataQualityFinding`（已有"完整度/异常/漂移"口径） |
| AI 巡检雷达 | `AiPlatformService` + `DataQualityService` + `ai` 域模型评分 |

### 第三步：把"生成"和"商业化"补上（P1/P2）

- **配置生成型 AI**：复用 demo 的关键设计 —— LLM 只在受限积木词表内选 id，
  服务端做 JSON 抽取、id 白名单归一化、依赖修复、体检打分，**LLM 不产出自由结构**。
  底座的 `ai` 域已有 LLM 通道与缓存，需要新增"生成 → 校验 → 人工确认"的状态机。
- **订阅计量**：`tenant_module` 加用量累计（资产数 / 场景包数 / 通知条数 / API 调用量），
  套餐阈值落 `tenant_module` 或新表，与 `LicenseService` 的"计费动作仅 SUPER_ADMIN"门禁保持一致。
- **知识沉淀**：从 `work_order` 的 `resolved`/`closed` 工单派生 SOP，挂在场景包维度。

---

## 7. 边界声明

1. **demo 的数据全部是前端仿真**（`stepProject()` 用 `Math.random()` 生成曲线、故障、告警、工单），
   不能作为底座实现正确性的证据；本文只把它当作**产品形态与配置口径的需求说明书**。
2. **demo 假设设备来源是 JetLinks**（登录页脚"JetLinks 仅作设备来源"）。底座**不依赖 JetLinks**，
   对应能力是 `device` + `iot` 域（协议 SPI：MQTT / Modbus RTU / IEC-104 / OCPP，EMQX 认证回调，
   设备 API-Key 签发轮换）。demo 的 `JL-` 设备编码前缀应替换为 `device_instance.sn`。
3. **场景包不是安全边界**。底座的租户/站点隔离由 `TenantContext.assertSiteVisible()` 与
   `ModuleAccessRules` 强制收口，任何场景包配置都不得绕过这两层；场景包只决定
   "看什么指标、叫什么名字、触发什么动作"。
4. **本文是现状口径**，不是承诺。缺口清单（G1–G12）中标 P0 的项在落地前应回到
   [RELEASE-STATUS.md](../RELEASE-STATUS.md) 更新当前结论；
   能力边界以 [PRODUCT-CAPABILITY-MATRIX.md](PRODUCT-CAPABILITY-MATRIX.md) 为准。

---

## 8. 交叉引用

| 文档 | 用途 |
|---|---|
| [PRODUCT-CAPABILITY-MATRIX.md](PRODUCT-CAPABILITY-MATRIX.md) | 底座当前能力口径、自动化证据与生产边界 |
| [../architecture/ENTERPRISE-DOMAIN-MODELS.md](../architecture/ENTERPRISE-DOMAIN-MODELS.md) | V96/V97 领域模型基座与八项能力引擎（本文 B10 的依据） |
| [../architecture/ARCHITECTURE-OVERVIEW.md](../architecture/ARCHITECTURE-OVERVIEW.md) | 分层与模块边界 |
| [../walkthrough/energy-ems-walkthrough.html](../walkthrough/energy-ems-walkthrough.html) | 底座现有能力完整走查单页 |
| [../operations/platform-ops.md](../operations/platform-ops.md) | 积木授权运营流程（本文 B3 的操作口径） |
| `智控魔方-场景运行时-demo.html` | 输入原型（单文件，不在仓库内） |

