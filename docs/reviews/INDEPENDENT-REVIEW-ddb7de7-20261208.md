# 独立复审快照 · 提交 ddb7de7（2026-12-08）

> 交接规则：复审快照放本文，结论只更新 RELEASE-STATUS。

## 复审输入

- 对象：`ddb7de756933f26d99472ba06c37da1d9068ca29`（相对唯一父提交 `a4f5a70` 的全量 diff，八条链路逐链核对）。
- 请求模型：`claude/claude-sonnet-5-5`（经 Orca worker 派发）。
- **实际服务模型**：`gpt-6.2-sol`（provider `codex`，HTTP 200；经 magpie 本地用量记录核对：
  `requested_model=claude/claude-sonnet-5-5 → served_model=gpt-6.2-sol`，2026-12-08T02:32–02:33 共 4 次）。
- 与实现方（GLM 系）异源，跨家族成立；但非 Claude Sonnet，如实记录。

## 判定

```json
{ "verdict": "fail",
  "issues": [
    {"severity":"blocker","desc":"固定优先重试永久失败批次，后续正常帧与丢弃日志都停止写入；入队校验只看原值整数位，NUMERIC(18,4) 四舍五入进位后仍可越界","loc":"TelemetryBuffer.java:267,280,290；TelemetryService.java:233；V1__init_schema.sql:153"},
    {"severity":"major","desc":"MQTT 多帧报文部分前缀已落库而报文未 ACK 时，跨重投重解码全部帧；省略 ts 的合法报文得到新当前时间，V86 去重键含时间，前缀可重复落库","loc":"TelemetryInboundHandler.java:114,143,166；MqttJsonCodec.java:208"},
    {"severity":"major","desc":"V100 先取最大凭证序号才锁 gl_entry，V99 写入可在回填快照后写入未计入序号","loc":"V100__enterprise_concurrency_hardening.sql:14,33；FinanceLedgerService.java:170,218"},
    {"severity":"major","desc":"verify 未限制会话来源状态，已 completed/rolled_back 会话重复校验失败会被覆盖为 failed","loc":"OtaDownloadService.java:94,99,106"}
  ] }
```

## 处置（后续提交）

| 问题 | 处置 | 落点 |
|---|---|---|
| 数值舍入越界（blocker 之半） | 已修：按 NUMERIC(18,4) 舍入后阈值校验 | `dd8b050` `TelemetryService` + 2 个单测 |
| 固定优先重试批次堵死摄入（blocker 之半） | 已修：`energy.telemetry.retry-attempts`（默认 3）封顶，超限按丢弃记账并放行后续帧 | `2d0132a` `TelemetryBuffer` + 新单测 |
| MQTT 缺 ts 重投重复落库（major） | 未修码：登记为已知限制（RELEASE-STATUS 已知限制），正式计量需固定设备时间戳 | `dd8b050` 文档 |
| V100 快照先于锁（major） | 已修：LOCK TABLE 移到回填快照前 + 并发 IT（3/3） | `dd8b050` 迁移 + `FinanceLedgerV100BackfillIT` |
| OTA 终态覆盖（major） | 已修：终态守卫 + verified 幂等 + 回归 | `dd8b050` `OtaDownloadService` + `DomainCapabilityEngineIT` |

## 修复后回归

- 本机（真实 Redis 16379 / MQTT 18883 / Kafka 19092 同进程引导）：UT 642 / 109 套件、IT 415 / 97 套件，0 失败 0 错误 0 跳过，BUILD SUCCESS（`D:/Temp/ems-closure-review-verify.log`）。
- Linux CI（run 47895340671，`dd8b050`）：编译+全量测试步骤 success，UT 641 / IT 415 全绿；唯二失败步骤为上传产物时 GitHub Artifact 存储配额已满（非代码）。

## 剩余验证（复审自述未覆盖）

目标库 V99 历史与停写演练、MQTT 断连重投、正式结算与现场验收——已在 RELEASE-STATUS 上线边界登记。
