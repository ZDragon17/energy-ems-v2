# 技术债账本

> PLAN 纪律：每期结束更新本文件，标注已还 / 新增 / 延期项。
> 更新时间：2026-10-30（M1 + M2.1 + P0 安全修复收口）

## 本期已还

| 债 | 来源 | 还法 |
|---|---|---|
| Dashboard 24h 曲线对原表整窗聚合 | M1 现状盘点 | `hourlyAgg` 路由到 `hourly_telemetry_agg` 聚合层（da22154） |
| Modbus 解码器无 CRC 校验、伪造空 SN | M2.1 代码盘点 | `ModbusRtuCodec`：CRC-16 前置 + DeviceContext 供身份（c5b6585） |
| 旧协议 SPI「有接口无链路」（dispatcher 无人调用） | M2.1 代码盘点 | 入站链路真实接入 `ProtocolRegistry` 路由；旧链路保留待清理（c5b6585） |
| **无注解端点全量匿名放行（P0）** | PERF-RESULTS 附注引出 | SaInterceptor 传 auth 函数强制全量 checkLogin（de1ee85）+ AnonymousAccessIT 防回归 |
| 收益装配 findSnsByCategory N+1 | 同行审查 | 单条 JOIN SQL（51b3957，上期尾巴本期入库） |

## 本期新增（有意为之，非疏漏）

| 债 | 为什么现在欠 | 触发条件 |
|---|---|---|
| 旧 `ProtocolDecoder` + `ProtocolDispatcher` 无调用方仍保留 | PLAN 风险表要求新旧并行 IT 对比过渡 | ProtocolSpiIT 稳定跑 2 个里程碑后删除 |
| 聚合层最近一小时 watermark 内数据曲线为空/旧 | 演示口径（种子只到昨日）无感知 | 生产部署前补「最近 1 小时回退原表直查」 |
| ModbusRtuCodec 寄存器映射为占位表 | 物模型结构化存储（M2.2）未做，接了也是错的 | M2.2 thing_model_json 落地后替换 |
| 下行命令仍直连 MqttOutboundGateway（未走 Codec.encode） | Modbus 设备无下行通道，单切 MQTT 侧无收益 | 与 Modbus 网关下行通道一起做（M2.4） |
| DeviceProtocolCache 与 TelemetryBuffer 两套 SN 缓存并存 | 职责不同（正缓存供路由 / 负缓存防打库），合并反而耦合 | 设备身份服务统一时合并 |

## 延期（YAGNI 显式推迟，非遗忘）

| 项 | 推迟理由 |
|---|---|
| Redis 聚合结果缓存（PLAN M1.2 可选） | 聚合层查询实测 4ms，缓存零收益 |
| 冷数据 S3/Parquet 分层（PLAN M1.1） | 演示量级无意义；生产千万行级再上 |
| 千万行生产基准 timescale-benchmark.py | 需真实 TimescaleDB 环境，本机 Zonky 无法验证压缩 |
| 登录 50 并发 P95 贴线 200ms | BCrypt cost-10 是安全要求；干净机器复测后再定优化项 |
