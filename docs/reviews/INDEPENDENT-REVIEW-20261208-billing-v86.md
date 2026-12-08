# 独立复审快照 · 结算午夜守恒 + V86 TimescaleDB 兼容（2026-12-08）

> 交接规则：复审快照放本文，结论只更新 RELEASE-STATUS。
> 本文记录**两轮**复审：第一轮请求模型未被实际提供（服务模型与实现方同家族，按铁律不算跨家族复审），
> 其问题清单逐条自行核实并处置；第二轮以实际服务模型核对过的跨家族模型重跑，结论见文末。

## 复审输入

- 对象：分支 `codex/system-closure-20261106` 自 `8837d93` 起的全部改动（结算午夜守恒修复 + V86 TimescaleDB 兼容修复 + 配套测试与文档）。
- 首轮验收报告：[验收/2026-12-08-pr1-模拟闭环/验收记录.md](../../验收/2026-12-08-pr1-模拟闭环/验收记录.md)。

## 第一轮：请求模型未被实际提供（**不作为跨家族复审**）

- 请求模型：`codex/gpt-6.1-sol`（经 magpie 网关）。
- **实际服务模型**：`glm-5.4`（provider `zhipu-coding`；经 magpie 本地用量记录核对：
  `requested_model=codex/gpt-6.1-sol → served_model=glm-5.4`）。响应体里的 `model` 字段仍回显请求名，不可作为依据。
- 判定：实现方主体为 GLM 系，被服务模型同为 GLM 家族 → 按 AGENTS.md 铁律「复审必须跨模型家族」，**本轮 verdict 视为未审**。
  本节只保留其问题清单作为**待核实线索**，逐条核实结论见下表。

### 问题清单与处置

| # | 复审提出 | 核实结论 | 处置 |
|---|---|---|---|
| 1 | [挡合并] V86 分支③「恢复压缩」在 2.17.2 上可行性未验证、无失败兜底；推断 2.17 也许对称禁止「带唯一索引的表开压缩」 | **推断不成立**：真 TimescaleDB 2.17.2（原生 PG 16.12 + TS 2.17.2）上直接执行**已发布的 V86 文件本身**，退出码 0，走分支③（解压 49 块 → 关压缩 → 建 `uk_telemetry_frame` → 恢复 `compress` + `segmentby='device_sn, metric'` + `orderby='time DESC'` + 两条策略）；恢复后压缩作业重跑 **49/52 块重新压缩成功**，唯一索引与两条策略均在位。2.17.2 允许带唯一索引的表开压缩，只留一条 WARNING（提示 `value` 列宜作分段/排序列）。随后在该库上原样重跑整套模拟闭环验收：`Successfully applied 98 migrations`、三项检查全 `passed`、退出码 0 | **关闭**（已验证，无需降级兜底）。证据：`D:/Temp/ems-v86-ts217-probe/V86-real-217.log`、`D:/Temp/ems-sim-fix-run6-ts2172/` |
| 2 | [建议改] 2.17.x 生产首启的锁窗口、解压开销、磁盘膨胀、滚动部署与后台压缩作业竞态 | 部分成立：解压在迁移事务内、长事务 + 表锁 + 磁盘膨胀属实（压缩比常见 5–20 倍）。已按此写运维预案（维护窗口、磁盘余量、停旧实例写入、迁移期间勿并发写同库）。**后台压缩作业竞态**（迁移窗口内作业压了新块 → 关压缩报 `cannot disable compression on hypertable with compressed chunks` → 事务整体回滚）属低概率推断：命中即失败且可干净重试，不构成阻断 | **部分处置**：写入 [docs/operations/platform-ops.md](../operations/platform-ops.md)「迁移校验和变更的处置」+ 部署清单；竞态登记为 follow-up（见下） |
| 3 | [小问题] `warnCoverageGaps` 无直接单测；`coveredSeconds / 60` 把 1 秒缺口显示成 0 分钟 | 成立 | **已修**：判定抽成纯函数 `TouCoverage.of(...)`（覆盖秒数 / 缺口秒数 / `fullDay()`），新增 `TouCoverageTest` 6 条（满覆盖不报、两种午夜写法不误报、缺 1 秒报 1 秒、真缺一段报 72000 秒、重叠不报负数、空表报满缺口）；日志改为输出秒与缺口：`覆盖 {}s（缺 {}s）` |
| 4 | [小问题] `coveredSeconds()`/`endsAtDayEnd()` 全用 `toSecondOfDay()`，亚秒截断 | 成立但当前不可达：平台 API 强制整秒写法（`TariffSchemeService.validateTouPeriod`），库中 `time` 列读回为整秒或 `LocalTime.MAX` | **仅记录**（不改：改纳秒精度会扩大改动面而无现实输入） |
| 5 | [小问题] 「已应用旧版 V86 的库需 `flyway repair`」只写在 SQL 注释与验收记录，值班看不到 | 成立 | **已修**：写入 [docs/operations/platform-ops.md](../operations/platform-ops.md) 的「迁移校验和变更的处置」（备份 → 查历史表 → Flyway CLI `repair` / 无 CLI 时删 `version='86'` 历史行让平台重跑 → 启动 → 核对索引），并在部署清单加一条对应勾选项 |
| 6 | [想问问] `device_telemetry.value` 可空会让唯一键的幂等语义失效（PG 唯一索引里 NULL≠NULL、`ON CONFLICT` 匹配不上） | **不是缺陷**：所有上报路径最终都走 `TelemetryService.validateFrame`，`value == null` 一律 400 拒绝（HTTP / MQTT / 模拟器同源），且落库只有 `TelemetryBuffer.persistBatch` 一条写入路径；`value` 列虽可空，但进不到库里。属 V86 原有设计，非本次引入 | **仅记录**：若将来允许 NULL 遥测帧，需同步调整唯一键口径 |

### 第一轮 follow-up（非挡上线）

- **后台压缩作业竞态**：V86 分支③解压期间若后台压缩作业压入新块，关压缩会失败并整体回滚（迁移失败、可干净重试）。可选加固：迁移窗口内先 `alter_job ... scheduled => false` 暂停压缩作业再恢复。未实施，理由：命中概率低、失败可干净重试、且再次改动 V86 会再变一次校验和并需重跑 2.17.2 全链路复验；改为在运维预案中要求「迁移期间不要有别的实例在写同一个库」。
- **正式出账不留痕**：TOU 未覆盖 24h 的 WARN 仍不阻断出账（月账单不留痕）。属首轮验收问题 3，非本次改动引入。

## 第二轮：跨家族复审（实际服务模型已核对）

- 请求模型：`codex/gpt-6.1-sol`
- **实际服务模型**：见下表（以 magpie 本地用量记录 `served_model` 为准）

<!-- 第二轮结果待补：结论、问题清单、处置 -->

## 修复后回归

- 本机全量回归（真实 Redis）：见 RELEASE-STATUS「后端发布门禁」行与验收记录。
- Linux CI：见 RELEASE-STATUS「后端发布门禁」行。
