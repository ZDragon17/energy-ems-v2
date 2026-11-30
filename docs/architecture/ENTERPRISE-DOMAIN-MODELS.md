# 企业能源领域模型基座

> 更新时间：2026-11-30 · 基线：V97 · 状态：模型基座 + 八项可计算能力引擎已落地

## 1. 背景与边界

常规云上能源管理系统不止需要“站点/设备/遥测/账单”通用模型，还需要资产电气拓扑、
电力市场、财务总账、控制联锁、OTA 灰度、数据质量、多能源平衡、AI 训练闭环和外部系统对接等领域概念。
V96 把这些缺口收敛为一套可扩展的**领域模型基座**：

- 不是把 ERP/ISO/RTO/SCADA 的现场协议全部实现；
- 不是把 AI 训练平台和总账系统搬到 EMS 内；
- 是提供统一的对象、关系、规则、事件主数据与 API，使上述领域能力可被配置、关联、审计和回归。

现场协议、机构接口和业务参数仍按项目接入；本基座保证“有地方存、有关系查、有规则判、有事件留痕”。

## 1.1 能力引擎（V97）

V96 只解决「概念可登记」，V97 把八项能力变成真正会算的引擎：纯计算内核
（`com.energy.enterprise.engine`）+ 落库服务 + REST 接口 + 自动化回归。

| 能力 | 引擎 | 关键口径 |
|---|---|---|
| 市场清算 | `MarketClearingEngine` | 基线（简单平均/最高 X 个均值）→ 偏差 → 死区 + 惩罚系数考核；容量市场按义务容量独立结算 |
| 总账过账 | `GeneralLedgerEngine` | 复式记账借贷必平（容差 0.01），多币种按汇率折本位币；红字以冲销分录表达并关联原分录 |
| 控制联锁 | `InterlockEngine` | 属性 + 比较符（equals/not_equals/gt/gte/lt/lte/in）判定，阻断性条件不满足即拒绝下发 |
| OTA 设备侧协议 | `OtaDownloadEngine` | 分片计划 → 严格连续接收 → 断点续传位置 → 哈希与签名校验 → 健康不达标自动回滚 |
| 数据质量 | `DataQualityEngine` | 完整度、MAD 稳健 Z 分数异常检测、相对漂移率、线性/保持插值 |
| 多能源热力 | `EnergyBalanceEngine` | 饱和蒸汽焓值表插值、压力体积修正、管网损耗与设备效率折算、能量平衡容差核对 |
| AI 平台 | `AiPlatformEngine` | 特征版本递增、训练状态机、确定性实验分流、PSI 漂移监控 |
| 外部系统 | `IntegrationSyncEngine` | 幂等作业、固定间隔/指数退避调度、失败分级、HMAC-SHA256 回调验签与重放窗口 |

安全联锁已真实接入命令下发链路：device 域通过 `CommandGuard` SPI 调用 enterprise 域判定
（依赖反转，不新增模块环），联锁不满足时拒绝下发且不写命令日志。

## 1.2 已知边界

- 蒸汽焓值与压力体积修正为工程近似，用于能效分析与平衡核对，**不作为结算依据**；
  正式结算需按项目替换为当地计量口径。
- 市场清算的基线与考核参数由调用方传入，平台不内置某市场的结算规则。
- OTA 引擎定义的是平台侧下载协议状态机，设备侧 OTA Agent 仍需设备厂商实现。
- AI 引擎提供特征版本、训练编排与分流/漂移监控，模型训练本身由外部训练平台执行。

## 2. 模型结构

| 层 | 表 | 作用 |
|---|---|---|
| 对象 | `domain_object` | 类型化领域对象：变压器、断路器、应收单、固件、特征集、外部系统等 |
| 关系 | `domain_relation` | 电气连通性、总账分录借贷、控制编排边、数据回流、能源平衡边 |
| 规则 | `domain_rule` | 声明式规则：拓扑完整性、考核、对账、联锁、回滚、插值、模型监控 |
| 事件 | `domain_event` | 幂等审计：市场清算、红冲、回滚、分片下载、补测、外部回调 |
| 字典 | `domain_type_catalog` | 九类领域类型单一来源，新增类型必须登记 |

`attributes`/`expression`/`payload` 均为 PostgreSQL `jsonb`。规则表达式只支持
`all/any/not/equals/exceeds/in`，**不执行脚本、不反射调用 Bean**，避免把规则配置变成远程代码执行入口。

已登记对象与关系类型按类型校验必填字段和值域，例如变压器要求 `ratedKva`/`voltageKv`，
应收应付要求金额、币种和到期日，总账分录要求借贷双方科目。规则表达式在写入前做结构校验，
未知条件直接拒绝。

## 3. 九类覆盖

| 缺口 | 本基座的落地方式 | 后续现场接入点 |
|---|---|---|
| 领域专用资产与电气拓扑 | transformer/breaker/busbar/storage_cluster/pcs/bms/thermal_node + electrical_connection | 一次图/IEC61850/SCADA 点表映射 |
| 完整电力市场 | 辅助服务/容量市场/ISO 协议/基线方法 + 考核规则 + 清算事件 | 市场运营机构接口与结算文件格式 |
| 完整财务 | 应收应付/科目/税费/汇率/账期 + 总账分录关系 + 红冲事件 + 对账规则 | ERP/税务/银行系统同步 |
| 控制闭环 | 联锁/能力约束/批量编排 + 控制步骤边 + 防抖规则 + 回滚事件 | 现场互锁确认和设备协议能力协商 |
| OTA 完整流程 | 固件/灰度窗口/证书 + 下载步骤 + 自动回滚规则 + 分片事件 | 设备侧 OTA Agent 与签名验签 |
| 数据质量 | 漂移/标定/完整度规则 + 插值策略 + 补测事件 | 计量采集系统与审批流 |
| 多能源 | 热焓/管网损耗/效率 + 能源平衡边 | 热网/气网计量与热力公司接口 |
| AI 平台化 | 特征集/训练任务/推理服务/实验 + 数据回流 + 模型监控规则 | 训练集群、特征存储、在线推理网关 |
| 外部系统 | ERP/SCADA/调度/聚合商/CRM/气象/税务/银行对象 + 同步策略 + 回调事件 | 现场接口与租户级凭据 |

## 4. API 与权限

- `GET /api/enterprise/catalog`：查询领域类型字典。
- `GET/POST/PUT /api/enterprise/objects`：领域对象查询/创建/版本更新。
- `GET/POST /api/enterprise/relations`：关系图查询/创建。
- `POST /api/enterprise/rules` + `GET /api/enterprise/rules/evaluate`：规则定义与评估。
- `PUT /api/enterprise/rules/{id}`：更新规则定义与启用状态。
- `PUT /api/enterprise/relations/{id}`：更新关系状态与有效期。
- `POST /api/enterprise/events`：幂等事件登记。

API 归属 `admin` 模块；写操作要求 SUPER_ADMIN/admin 角色；服务层同时校验租户归属与站点可见性。
平台菜单入口 `/admin/enterprise-models` 由 V96 种子写入 SUPER_ADMIN。
前端路由 `/admin/enterprise-models` 提供字典查询与领域对象列表/编辑；复杂规则和关系编辑仍走 API。

## 5. 回归证据

- `DomainTypeCatalogGuardTest`：把九类领域与关键类型固化成源码级门禁，删除条目即失败。
- `RuleExpressionEvaluatorTest`：组合条件、阈值、集合、脚本注入拒绝。
- `DomainSchemaValidatorTest`：关键领域类型的必填属性与值域校验。
- `EnterpriseDomainModelsIT`：真实 PG/Flyway 下验证字典、对象/关系/规则/事件闭环、重复编码 409、
  未登记类型 400、跨租户 403、事件幂等、属性校验、规则站点隔离、关系有效期、生命周期更新与版本 CAS。
- E2E `page-health.spec.ts`：覆盖 `/admin/enterprise-models` 页面可达且无异常。
