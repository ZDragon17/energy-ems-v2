# 企业能源领域模型基座

> 更新时间：2026-11-30 · 基线：V96 · 状态：可配置骨架，核心写入边界已收紧并纳入回归

## 1. 背景与边界

常规云上能源管理系统不止需要“站点/设备/遥测/账单”通用模型，还需要资产电气拓扑、
电力市场、财务总账、控制联锁、OTA 灰度、数据质量、多能源平衡、AI 训练闭环和外部系统对接等领域概念。
V96 把这些缺口收敛为一套可扩展的**领域模型基座**：

- 不是把 ERP/ISO/RTO/SCADA 的现场协议全部实现；
- 不是把 AI 训练平台和总账系统搬到 EMS 内；
- 是提供统一的对象、关系、规则、事件主数据与 API，使上述领域能力可被配置、关联、审计和回归。

现场协议、机构接口和业务参数仍按项目接入；本基座保证“有地方存、有关系查、有规则判、有事件留痕”。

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
