# 深度走查测试战役 II（2026-11-11 · ≥10 轮）

> 前情：静态走查战役 I（R0-R10，60+ 修复）+ UI 走查战役（R1-R10，12 修复）+ 并行会话 R59-R185（158 提交，含其对我「遗留」项的收敛）。
> 本战役：在 R185 基础上以**自动化测试、运行时故障注入、越权矩阵、性能基线**为主攻——选并行会话未覆盖的面。
> 基线：f32f6d5..HEAD 共 158 提交；后端 356 主文件 + 102 测试；迁移至 V63；clean verify 在线重跑中（首跑 -o 因 clean-plugin 3.3.2 未入本地仓失败）。
> 工作树：干净（仅 components.d.ts 自动生成 + docs/audit 记录 + 产物脚本未跟踪）。

## 轮次计划（每轮：实测→发现→修复→回归）

| 轮 | 主攻 | 说明 |
|---|---|---|
| R1 | 基线回归门 | clean verify（在线拉依赖）+ 三端构建 + 62 迁移确认 |
| R2 | **全端点×角色自动化越权矩阵** | 枚举全部端点 × {匿名/普通/租户admin/超管} 逐一探测，产出矩阵并修异常 |
| R3 | **运行时故障注入** | 实际停 Redis 观察降级/断 EMQX 观察重连/LLM 网关断连——代码审过，本轮实测 |
| R4 | **并发压力实测** | 遥测洪水 + 月账单任务 + UI 操作三线并发，观察指纹幂等/缓冲/限流 |
| R5 | **全新库迁移实跑** | V1-V63 干净库执行 + 实体/列对齐扫描（含 V60/V62 timestamptz 教训） |
| R6 | 新面代码审查 | IEC104 协议栈/K8s 12 清单/会话撤销服务（158 提交新增，未审） |
| R7 | **性能基线矩阵** | 端点响应时间自动化测量 + 慢查询定位（首建基线资产） |
| R8 | 输入 fuzzing | XSS/超长/负数/类型混淆/Unicode 自动化注入面扫描 |
| R9 | 前端长会话稳定性 | Playwright 长会话内存/轮询泄漏/路由往返 |
| R10 | 终审全量回归 | 全部门重跑 + 资产固化（矩阵/fuzzing 脚本入 docs/） |

## R1 基线（进行中）

- 工作树干净（158 提交全入库，仅 components.d.ts 自动生成 + docs/audit 记录 + 产物脚本未跟踪）
- clean verify 首跑因 clean-plugin 3.3.2 未入本地仓库离线失败 → 去 -o 在线重跑中
- 新增面确认：IEC104（Iec104Codec/Iec104Session）、K8s 12 清单、会话撤销服务——158 提交的主要新面，列入 R6 审查

## R9：安全测试（已收口 · 主动探测 + 基线红批收敛）

基线红批根因收敛（clean verify 2F+6E 全部修复）：
1. **[P1→已修复] VppSettlement.requestId UUID 无类型处理器** → 所有结算插入 500（restEndpointsFollowApprovedContract expected 0 was 500）。修复：UuidTypeHandler + @TableField + autoResultMap
2. **[测试对齐] BillingEngineIT.monthlyBillIsNotSilentlyReplaced**：月份 2077-03 为未来月，撞 F1「未结束月不出正式单」→ 改 2025-03（31 天整月，cleanup 参数化已覆盖）
3. **[P3→已修复] GlobalExceptionHandler 缺 HttpRequestMethodNotSupportedException 处理**（GET 打到 PUT /{id} 模式 500）→ 补 405
4. **[测试对齐] ThingModelIT scale 契约**：encode 仅支持 scale=0（写寄存器带缩放会损坏设备值）→ 测试改 activePower scale=0、断言原值
5. **[测试对齐+服务收紧] VppSigning 旧 PUT terminated**：已解约再 PUT 一律 409 引导 POST /terminate（前端编辑按钮仅 signed 可见，UI 无影响）
6. **[P2→已修复] 告警下钻模式操作按钮**：admin 下钻他租户显示确认按钮但 API 租户隔离 404 → 下钻只读（canOperate）
- 数据库列类型：V63 已含 TIMESTAMPTZ 对齐（前批），本轮实测 0 复现
- 资产：TariffSnapshotResolutionIT 补 F4 计量夹具（电表设备+全天 importKwh 遥测），VppSettlement IT 12 用例全绿

## R10：终审回归（进行中）

- R9 后端全量单测 358 绿 ✅（含并行会话新增用例）
- 前端 build + vitest **54/54** ✅（含并行会话新增 10 用例）
- R10 failsafe IT 终审（V60/V62/V63 全迁移链）运行中
