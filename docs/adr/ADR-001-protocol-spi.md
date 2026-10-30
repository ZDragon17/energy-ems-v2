# ADR-001：协议接入采用 SPI 双向编解码（替代单向 decode 接口）

- 状态：已采纳（M2.1 落地，c5b6585）
- 日期：2026-10-30
- 决策人：架构演进（PLAN-TOP-TIER M2）

## 背景

旧 `ProtocolDecoder` 接口只覆盖上行 decode，且从未被入站链路调用（纯死接口）。
PLAN M2 要求「新协议零配置热插拔、100+ 协议并行」，需要完整双向契约。

## 决策

1. `ProtocolCodec` SPI：`protocolCode/validate/decode/encode/version` 五方法，
   上行校验+解码、下行编码一体化；新增协议 = 实现接口 + `@Component`，
   `ProtocolRegistry` 启动收集，零配置注册。
2. 重复 `protocolCode` 启动即失败（`IllegalStateException`）——静默覆盖会让
   「实际路由到哪个实现」变成部署玄学。
3. 设备身份经 `DeviceContext`（sn/protocol/siteId/tenantId/productId）由传输层
   注入，协议层不伪造身份（旧 Modbus 解码器伪造空 SN 的问题由此根治）。
4. 旧 `ProtocolDecoder` 链路已随 M2.2 批次删除（`ProtocolDispatcher` 零引用，
   新旧一致性由 `ProtocolSpiIT` 逐字段对比完成历史使命后退役）。

## 后果

- 正面：下行命令（M2.2 接线）与 OTA 通知统一走 encode；Modbus 寄存器映射
  可按产品物模型（thing_register_map）配置化，换厂商不改代码。
- 负面：协议实现需同时覆盖双向；纯上行协议 encode 可抛
  `BusinessException`（下发时即拒绝）。
- 中性：`ProtocolSpiIT` 保留对新 SPI 的回归职责。

## 备选方案

- **保留旧接口 + 适配器**：多一层间接零收益，否决。
- **策略模式按协议 if-else**：违反开闭，每加协议改核心链路，否决。
