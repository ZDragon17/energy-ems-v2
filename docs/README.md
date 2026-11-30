# 文档索引

本文是 `docs/` 的目录入口。当前状态、证据与剩余风险以 [RELEASE-STATUS.md](RELEASE-STATUS.md) 为准；历史报告只作快照，不再作为当前结论。

## 目录结构

| 目录 | 用途 |
|---|---|
| [architecture/](architecture/) | 系统架构、金额口径、持久层与 TimescaleDB 设计 |
| [operations/](operations/) | 部署运维、横向扩展、生产日志与恢复流程 |
| [protocol/](protocol/) | 协议标准、SPI 扩展和 OCPP 增量设计 |
| [product/](product/) | 产品能力矩阵、需求对齐与路线 |
| [walkthrough/](walkthrough/) | 业务/代码走查文档与桌面单文件走查 |
| [reviews/](reviews/) | 结构审计、完整性审计和正式复审快照 |
| [adr/](adr/) | 架构决策记录 |
| [capacity/](capacity/) | 容量基线与探测 |
| [archive/](archive/) | 旧手册与历史计划 |

## 当前权威入口

| 文档 | 作用 |
|---|---|
| [RELEASE-STATUS.md](RELEASE-STATUS.md) | 发布状态、CI 证据、上线边界与剩余风险 |
| [architecture/ARCHITECTURE-OVERVIEW.md](architecture/ARCHITECTURE-OVERVIEW.md) | 架构分层、模块边界与协议链路 |
| [architecture/ENTERPRISE-DOMAIN-MODELS.md](architecture/ENTERPRISE-DOMAIN-MODELS.md) | V96 企业能源领域模型基座：九类缺口的对象/关系/规则/事件覆盖与边界 |
| [protocol/PROTOCOL-STANDARDS.md](protocol/PROTOCOL-STANDARDS.md) | MQTT/Modbus/IEC104/SunSpec/OCPP 接入口径 |
| [operations/platform-ops.md](operations/platform-ops.md) | 部署、备份、恢复与平台运维 |
| [operations/HORIZONTAL-SCALE.md](operations/HORIZONTAL-SCALE.md) | 双实例运行口径与验收 |
| [operations/ENTERPRISE-ACCEPTANCE-PLAN.md](operations/ENTERPRISE-ACCEPTANCE-PLAN.md) | 企业级验收总包：影子结算、恢复演练与责任闭环 |
| [product/PRODUCT-CAPABILITY-MATRIX.md](product/PRODUCT-CAPABILITY-MATRIX.md) | 产品能力、自动化证据与生产边界 |
| [product/SCENE-PACK-BASE-CAPABILITY.md](product/SCENE-PACK-BASE-CAPABILITY.md) | 场景包/场景运行时与本底座的能力对齐、缺口清单与落地路径 |
| [walkthrough/energy-ems-walkthrough.html](walkthrough/energy-ems-walkthrough.html) | 可分发的完整走查单页（V94 基线） |

## 维护规则

- 新增当前结论放 `RELEASE-STATUS.md`，不要把历史复审改写成当前状态。
- 新增能力后同步更新产品矩阵、架构总览、协议标准和桌面走查中受影响的段落。
- 审计与复审文档保留原文快照；更新当前状态时不覆盖旧结论。
- 桌面单文件走查入库前必须脱敏本地凭据、本机路径和受控备份路径。
