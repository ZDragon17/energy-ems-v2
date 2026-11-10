# M2.1 协议 SPI 内核设计

> 状态：M2.1 + M2.2 已实施（SPI + Registry + 双 Codec + 入站路由 + 下行 encode 接线 + 物模型寄存器映射）。
> DeviceSessionManager / DeviceShadow / OTA 属 M2 后续批次。

## 背景与问题

代码盘点发现旧协议层是「有 SPI 无链路」状态：

| 组件 | 现状 | 问题 |
|---|---|---|
| `ProtocolDecoder`（旧 SPI） | 接口 + mqtt/modbus 两实现 | **从未被入站链路调用**——`TelemetryInboundHandler` 自己 JSON 反序列化，SPI 是旁路 |
| `ProtocolDispatcher` | 按 code 聚合 Bean | 无人调用；重复 code 静默覆盖 |
| `ModbusProtocolDecoder` | 占位实现 | 无 CRC 校验（违反 Modbus 基本契约）；SN 伪造空串 |
| 下行命令 | `MqttOutboundGateway` 写死 JSON + topic | 协议语义与 MQTT 传输耦合，Modbus 设备无下行路径 |

## M2.1 内核设计

### 新 SPI（`com.energy.iot.protocol`）

```java
public interface ProtocolCodec {
    String protocolCode();                                    // 与 device_instance.protocol 对齐
    String version();                                         // 多版本共存（dl645-1997/2007）
    boolean validate(byte[] payload);                         // CRC/长度/魔数，失败即丢弃
    List<TelemetryFrame> decode(byte[] payload, DeviceContext ctx);  // 上行：一帧多指标
    byte[] encode(CommandFrame cmd);                          // 下行：统一命令帧 → 协议报文
}
```

关键设计决策：

1. **`DeviceContext` 携带设备身份**：MQTT JSON 自带 sn，Modbus 帧只有从站地址——
   身份统一由传输层（topic/会话）解析后传入，协议层不造身份。修掉旧 Modbus
   解码器返回空 sn 的坑。
2. **decode 返回 `List<TelemetryFrame>`**：Modbus 多寄存器响应一帧含多指标，
   旧 SPI 单帧返回值表达不了。
3. **validate 独立于 decode**：入站链路先 validate 再 decode，校验失败在
   链路层丢弃（不进告警、不进落库），符合「解析错误不应产生误告警」的 IoT 规则。
4. **重复 protocolCode 启动即失败**：两个 Bean 声明同码是部署错误，
   静默覆盖会让路由变成玄学。

### 注册中心（`ProtocolRegistry`）

构造时收集所有 `ProtocolCodec` Bean，`find()/mustGet()` 路由。
新协议 = 实现接口 + `@Component`，零配置接入。

### 双 Codec 首批实现

- **`MqttJsonCodec`**：单帧 `{sn,metric,value,ts?}` + 批量 `[{...}]` 两种形态；
  报文无 sn 时取 ctx 身份（Modbus 网关转 JSON 场景）。decode 语义与旧
  `MqttProtocolDecoder` 逐字段一致（IT 对比保障）。
- **`ModbusRtuCodec`**：标准帧 `[地址][功能码][数据][CRC低在前]`；
  CRC-16(0xA001/0xFFFF) 校验前置；功能码 0x03 多寄存器响应拆多帧遥测；
  encode 出 0x06 写单寄存器帧。**M2.2 起寄存器映射接物模型**：
  `DeviceContext.productId` → `thing_register_map`（`RegisterMapCache` TTL 5min）
  取指标名/缩放/地址，无映射产品回落内置占位表（老设备零影响）。

### 入站链路路由（`TelemetryInboundHandler` 改造）

```
MQTT 消息 → topic 解析 SN → DeviceProtocolCache 查设备协议
  → 命中且已注册：该 Codec validate → decode → 逐帧 TelemetryService.report
  → 未命中：先试 mqtt JSON validate（现网主力），再探测 modbus，都不行则拒绝
```

`DeviceProtocolCache`：SN → 协议正缓存，TTL 5 分钟（设备改配后路由自动刷新），
上限 10 万条防扫描撑爆（超限清空重建）。与 `TelemetryBuffer` 的 SN 负缓存
职责互补：那边防无效 SN 打库，这边供协议路由。

### 兼容性策略（PLAN 风险表要求）

旧 `ProtocolDecoder` + 两个实现保留（`ProtocolSpiIT.mqttDecodeMatchesLegacyDecoder`
逐字段对比仍在引用）；`ProtocolDispatcher` 经零引用确认已删除（补强批次，
对比用例完成历史使命后随旧实现一起退役）。

### 下行链路（M2.2 接线完成）

```
DeviceCommandService.sendCommand / OtaService.notifyDevice
  → CommandFrame(sn, functionCode, params, requestId, productId)
  → ProtocolRegistry.mustGet(device.protocol).encode(cmd)   // 协议层编码
  → MqttOutboundGateway.sendEncoded(sn, bytes)              // 传输层只投递
```

- MQTT 设备：JSON（含 requestId 关联设备回执）；Modbus 设备：0x06 写单寄存器
  CRC 帧，地址取物模型映射（functionCode=指标名）。
- 编码在 `device_command_log` 落库**前**执行——协议未注册等失败直接抛业务
  异常，不留悬挂 pending 日志（`DeviceCommandFlowIT` 实证）。

## 验证证据

`ProtocolSpiIT` 7/7 + `DeviceCommandFlowIT` 3/3 + `ThingModelIT` 3/3 绿
（Zonky 真实 PG + 真实 Spring 上下文）：

| 用例 | 覆盖 |
|---|---|
| registryRoutesByProtocolCode | 注册路由 + 未注册协议异常 |
| mqttDecodeMatchesLegacyDecoder | **新旧解码逐字段一致**（兼容性契约） |
| mqttDecodeBatchPayload | 批量上报一帧多指标 |
| mqttDecodeFallsBackToContextSn | 无 sn 报文取传输层身份 |
| modbusValidateCrcAndDecode | CRC 好帧拆帧 + 坏帧拒绝（篡改 1 字节用例） |
| inboundHandlerRoutesAndPersists | **端到端**：MQTT 消息 → 协议路由 → 落库（真实等待 500ms 批量冲刷） |
| commandEncodingPerProtocol | 下行：CommandFrame → MQTT JSON / Modbus 0x06 帧 |
| DeviceCommandFlowIT（3 例） | 下行真实链路：MQTT/Modbus 编码落日志、离线拒绝、非法参数不留悬挂日志、encode 输出过自身 CRC 校验 |
| ThingModelIT（3 例） | 物模型校验/兼容 force/版本递增；寄存器映射驱动解码（指标名+缩放）与编码（映射地址） |

端到端用例选种子协议为 `mqtt` 的充电桩 SN；协议为 `modbus` 的 PCS SN 收
JSON 会被 CRC 拒绝——**这本身就是路由按设备协议生效的行为证据**。

## 遗留（M2 后续批次）

1. **DeviceSessionManager**：设备会话生命周期（心跳/离线/重连/下发队列），
   现有 OfflineScanService 是其雏形。
2. **DeviceShadow**：期望态/报告态/版本，MQTT `$shadow` 主题同步。
3. **DL/T645 等新协议**：SPI 就绪后按需实现，验收标准即「新协议零配置接入」。
