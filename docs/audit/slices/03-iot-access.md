# 切片3：IoT 接入（MQTT/OTA/设备影子/协议/模拟器/实时推送）走查报告

范围：`backend/src/main/java/com/energy/iot/**`（auth/bus/config/mqtt/ota/protocol/shadow/simulator，24 个 Java 文件 / 2893 行）、`backend/src/main/java/com/energy/common/realtime/**`（2 文件 / 258 行）、`application*.yml` 的 mqtt/kafka/redis 配置、`deploy/`（emqx + nginx）、前端实时消费（`frontend/src/api/realtime.ts` 及 5 个订阅视图）。

**范围要点（先说结论）**：`iot/ota/` 与 `iot/shadow/` 目前只剩空目录（`iot/ota/mapper/`、`iot/shadow/mapper/` 均无文件），OTA 与设备影子在 `V16__drop_dead_tables.sql` 中作为死代码删除（表 `device_shadow`/`firmware`/`ota_task`/`ota_task_device` 一并 DROP）。**当前代码库不存在 OTA 流程与设备影子状态机**；"影子"角色由 Redis 实时状态哈希（`device:state:{sn}`）近似承担（仅 3 个白名单指标、无期望态/版本号）。

## 1. 功能清单

| # | 用户/运维视角功能 | 说明 |
|---|---|---|
| F1 | 设备 MQTT 遥测接入 | 订阅 `energy/+/telemetry`，按设备协议解码后落库，支持 JSON / Modbus RTU / IEC104 三种报文 |
| F2 | HTTP 直连遥测上报 | 设备凭 API-Key 匿名调用 `POST /api/devices/telemetry` |
| F3 | 协议路由与编解码 SPI | 按 `device_instance.protocol` 路由；未注册协议时按报文形态探测 mqtt→modbus |
| F4 | 设备接入密钥管理 | 管理员签发/列表/吊销/轮换设备 API-Key（明文仅签发时返回一次，库存 SHA-256） |
| F5 | EMQX 认证/授权回调 | 设备以 `username=SN / password=API-Key` 连接；授权仅允许发布/订阅自身 topic |
| F6 | 下行命令下发 | 管理员向在线设备下发命令，按协议编码后发布 `energy/{sn}/command`，写 `device_command_log` |
| F7 | 遥测消息总线（Kafka，可选） | `energy.bus.enabled=true` 时 MQTT→Kafka→消费落库，削峰解耦 |
| F8 | 实时状态查询（准影子） | `GET /api/devices/{id}/state` 读 Redis 哈希（soc/activePower/temperature，TTL 60s） |
| F9 | 实时事件推送（SSE） | 登录用户订阅 `/api/realtime/stream`：`alert.fired` / `telemetry.tick` / `workorder.changed` / `connected` + `:ping` 心跳 |
| F10 | 遥测模拟器（dev 数据源） | `energy.simulator.enabled=true` 时按品类曲线每 30s 造数，可直连 report 或经 MQTT 走真实管道 |
| F11 | 设备在线状态维护 | 遥测冲刷时合并刷新 `last_heartbeat`+`status=online`；离线扫描每 5 分钟置 offline |
| F12 | OTA 固件升级 / 设备影子 | **未实现**：仅遗留空目录与被 DROP 的迁移历史 |

## 2. 端点清单

所有路径均以 `/api` 为前缀（`server.servlet.context-path: /`，`application.yml:4`）。鉴权模型：`SaTokenConfigure` 对 `/api/**` 全量 `StpUtil.checkLogin()`，白名单见 `ANON`（`common/config/SaTokenConfigure.java:18-34`）；模块闸门见 `common/config/ModuleAccessRules.java`。

| # | 方法 + 完整路径 | 权限注解 / 实际鉴权 | 入参 | 返回 | Service 调用链 |
|---|---|---|---|---|---|
| E1 | `POST /api/device-auth/verify` | 匿名（`SaTokenConfigure.java:22`；`ModuleAccessRules.java:106` pub） | Body `Map<String,String>{key}`（无 `@Valid`，无长度/格式约束） | `{ok:boolean, deviceId?, tenantId?}` | `DeviceAuthController.verify` → `DeviceApiKeyService.verify` → `DeviceApiKeyMapper.selectOne(key_hash=sha256, status='active')` → 过期判定 → `updateById`(last_used_at) |
| E2 | `GET /api/device-auth/devices/{deviceId}/keys` | `StpUtil.checkLogin()`（`DeviceAuthController.java:45`）+ `assertDeviceOwned` | Path `deviceId` | `List<DeviceApiKey>`（`keyHash` 被 `@JsonIgnore`，`DeviceApiKey.java:25`） | → `assertDeviceOwned`(selectById device + 租户校验) → `listByDevice` → `selectList(device_id order by create_time desc)` |
| E3 | `POST /api/device-auth/devices/{deviceId}/keys` | `@SaCheckRole({"SUPER_ADMIN","admin"}, OR)` + `checkLogin` + `assertDeviceOwned` | Path `deviceId` | `{key:"ak_…"}` 明文一次 | → `issueForDevice` → `selectById(device)` → `issue`(SecureRandom 32 位) → `insert` |
| E4 | `DELETE /api/device-auth/keys/{keyId}` | `@SaCheckRole(SUPER_ADMIN/admin)` + `checkLogin` | Path `keyId` | `Result<Void>` | → `revoke` → `selectById` → `assertTenantOwns` → `updateById(status=revoked)` |
| E5 | `POST /api/device-auth/keys/{keyId}/rotate` | `@SaCheckRole(SUPER_ADMIN/admin)` + `checkLogin` | Path `keyId` | `{key:"ak_…"}` | → `rotate` → `selectById`+状态校验 → `issue`(insert 新) → `revoke`(update 旧)，**无事务** |
| E6 | `POST /api/device-auth/emqx/authn` | 匿名（`SaTokenConfigure.java:24`；`ModuleAccessRules.java:107`） | `{username, password, clientid?}`（`Map<String,String>`，clientid 未使用） | `{result:"allow"/"deny", is_superuser:bool}`（裸 JSON，非 `Result` 信封） | → `EmqxAuthService.authenticate` → 平台账号常量时间比对 / `DeviceKeyVerifier.verifyForSn` → `DeviceApiKeyService.verify` + `selectById(device)` |
| E7 | `POST /api/device-auth/emqx/authz` | 匿名 | `{username, topic, action}` | `{result:"allow"/"deny"}` | → `EmqxAuthService.authorize` → 精确字符串比对 `energy/{sn}/telemetry` 或 `energy/{sn}/command` |
| E8 | `GET /api/realtime/stream` | 无注解，靠拦截器强制登录（`SaTokenConfigure.java:55-57`）；模块公共（`ModuleAccessRules.java:133`） | 无 | `text/event-stream`（`SseEmitter(0L)` 无超时） | → `RealtimePushService.subscribe` → 注册 `Client(emitter, tenantId, visibleSiteIds)` 快照 → 首帧 `connected` |
| E9 | `POST /api/devices/telemetry` | 匿名（`SaTokenConfigure.java:28`；`ModuleAccessRules.java:95`），业务层校验设备 API-Key | `TelemetryReportRequest`：`sn @NotBlank @Size(max=64)`、`metric @NotBlank @Size(max=64) @Pattern("[A-Za-z0-9_.]+")`、`value @NotNull BigDecimal`、`ts` String 可空 | `Result<Void>` | → `TelemetryService.report(req, plainKey)` → `DeviceKeyVerifier.verifyForSn` → `doReport` → `TelemetryBuffer.offer`（注册校验+入队）→ Redis 状态写（断路器） |
| E10 | `POST /api/devices/{id}/command` | `@SaCheckRole(SUPER_ADMIN/admin)`（`DeviceInstanceController.java:85`） | Path `id`；`CommandRequest{functionCode @NotBlank, params String(JSON)}` | `Result<Long>`（command_log id） | → `DeviceCommandService.sendCommand` → `getById`+online 校验 → `CommandEncoder.encode`（`ProtocolRegistryEncoder`→`ProtocolCodec.encode`）→ `insert(device_command_log, result=pending)` → `CommandTransmitter.sendEncoded`（MQTT 发布）→ 失败 `markFailed` |

> E9/E10 属 device 模块（由本切片的下行/上行链路消费），列出以保证链路完整；其余 8 个端点归属 iot/realtime。

## 3. 核心业务逻辑逐步说明

### 3.1 MQTT 上行主链路（`mqtt.enabled=true` 时装配）

1. **连接与订阅**（`iot/config/MqttConfig.java`）：`DefaultMqttPahoClientFactory`，`broker=${mqtt.broker:tcp://localhost:1883}`，`automaticReconnect=true`、`cleanSession(true)`、`keepAlive=30s`（:99-108）；订阅客户端 id = `mqtt.client-id + mqtt.client-id-suffix + "-sub"`（:160）；发布客户端 `-pub`（:181）。订阅 topic 默认 `energy/+/telemetry`（:79），QoS 1（:167）。
2. **入站通道**：`ExecutorChannel(mqttInboundExecutor)`（:124-127），线程池 core=`energy.mqtt.consumers`(默认 4)/max=2×core/queue=20000（:130-139）。payload 以 `byte[]` 透传（`setPayloadAsBytes(true)`，:164-165），避免二进制帧被 UTF-8 有损解码。
3. **协议路由**（`iot/mqtt/TelemetryInboundHandler.java:52-73`）：从 topic 第二段取 SN（:135-141）→ `DeviceProtocolCache.identityOf(sn)`（查 `device_instance`，正向 TTL 5min / 未注册负缓存 30s，`DeviceProtocolCache.java:61-86`）→ 组装 `DeviceContext(sn, protocol, null, null, productId)`；`decodeFrames`（:96-112）：设备协议已注册则强校验后解码；协议未知则先试 mqtt JSON `validate`，再试 modbus；都不通过抛 `BusinessException`。所有异常在本方法内 `catch` 后只打日志（:69-72），不向 MQTT 容器抛。
4. **下发落库**（:79-90）：`TelemetryBusPublisher` 存在（`energy.bus.enabled=true`）则 `publishAll`；返回 true 结束；返回 false **回退为逐帧直连** `telemetryService.report`。
5. **遥测入口**（`device/service/TelemetryService.java:46-101`）：`report(req)`（MQTT/总线/模拟器共用，**不验 Key**）或 `report(req, plainKey)`（HTTP 路径，`verifyForSn` 校验 Key 与 SN 归属）→ `doReport`：`TelemetryBuffer.offer`（未注册 SN 抛 404）→ `metrics.telemetryReceived(source)` → 若 metric ∈ {soc, activePower, temperature} 则经 resilience4j `redisState` 断路器写 `HSET device:state:{sn}` + `EXPIRE 60s`。
6. **批量落库**（`device/service/TelemetryBuffer.java`）：`@Scheduled(fixedDelay=500)` `flush()`（:125-160）从有界队列 drain 最多 500 帧（队列满丢最旧，:101-123）→ `persistBatch`（:162-213）在一个 `TransactionTemplate` 事务内 `batchUpdate INSERT INTO device_telemetry(time, device_sn, metric, value)` + 合并心跳（同 SN 10s 节流）`UPDATE device_instance SET last_heartbeat=?, status='online' WHERE sn=?`；事务提交后逐帧 `chainAlertEvaluator.evaluate(...)`（失败只记日志）。整批失败回灌队尾重试。`device_telemetry.site_id` 不在 INSERT 列中，由 `BEFORE INSERT` 触发器 `trg_fill_telemetry_site` 按 SN 回查 `device_instance` 补齐（`V8__m4_rls_isolation.sql:46-62`）；V8 的 RLS 策略已于 `V17__remove_unused_rls.sql:43-45` 移除，隔离完全依赖应用层 `TenantContext`。
7. **实时信号**（:215-221）：冲刷成功后 `realtimePushService.telemetryTick(n)`（≥1s 节流），全租户广播帧数（不含数据）。

### 3.2 协议编解码（`iot/protocol/`）

- **注册中心**（`ProtocolRegistry.java:32-42`）：构造期收集所有 `ProtocolCodec` Bean，重复 `protocolCode` 直接抛 `IllegalStateException`（启动失败）；当前实现 3 个：`mqtt` / `modbus` / `iec104`。
- **MQTT JSON**（`MqttJsonCodec`）：`validate` = 能被 `readTree` 解析（:43-53）；`decode` 兼容单对象与数组（:91-103）；逐节点 `toFrame`（:106-128）：**以 topic SN 为准**，payload 自述 SN 不一致则丢弃该帧并 warn；缺 sn/metric/value 抛 `BusinessException`；`value` 用 `new BigDecimal(String.valueOf(raw))`（:127）。`ts` 兼容 epoch 秒/毫秒（以 1e11 为界）与 ISO（`Instant.parse` / `ISO_OFFSET_DATE_TIME` / 空格转 T），坏时间戳降级为服务器时间（:134-162）。`encode` 输出 `{functionCode, params, ts, requestId?}`（:75-88）。
- **Modbus RTU**（`ModbusRtuCodec`）：`validate` = 长度 ≥5 且 CRC16(0xA001, init 0xFFFF) 匹配（:57-60、:179-186）；`decode` 仅支持功能码 0x03（:71-73），读字节数→寄存器数，长度自洽校验（:76-78），按 `thing_register_map`（`RegisterMapCache.byProduct`，TTL 5min）取指标名/地址/scale/类型；无映射回落占位表 `40001 activePower / 40003 soc / 40005 temperature`、scale=2、uint16（:37-47、:96-110）；`int32/uint32/float32` 占 2 寄存器，`int16/uint16` 占 1，剩余字不足则 break 防越界（:104-106）。`encode` 生成 0x06 写单寄存器帧（:139-163）。
- **IEC 60870-5-104 最小子集**（`Iec104Codec`）：`validate` = 0x68 起始符 + 总长自洽（:51-61）；仅解 ASDU 类型 13（M_ME_NC），仅 SQ=0，对象数 1..16（:74-90）；每对象 14B（IOA 3B LSB + float32 BE + CP56Time2a 7B，时标不解析）；IOA 1→`pvPower`、2→`temperature`（:103-111）。`encode` 固定 I 帧序号 0、C_SC_NA 单点遥控 IOA=1（:116-140）。
- **下行编码适配**（`ProtocolRegistryEncoder`）：`device` 域 `CommandEncoder` SPI → `ProtocolRegistry.mustGet(protocol).encode(frame)`（:23-26），实现依赖倒置。

### 3.3 Kafka 总线（可选，`energy.bus.enabled`）

- 生产者（`TelemetryBusConfig.java:44-63`）：`acks=1`、`retries=3`、`linger.ms=20`、`batch.size=16384`、`buffer.memory=32MB`，String 序列化。
- 发布（`TelemetryBusPublisher.java:47-88`）：逐帧 `send(topic, key=sn, json)` 后 **同步 `.get(3, SECONDS)`**，全部成功返回 true；任失败返回 false（部分成功也返回 false）。
- 消费（`TelemetryBusConsumer.java:46-61`）：`@KafkaListener(topics=energy.telemetry.raw, groupId=energy.bus.group)`；解析单帧/数组后逐帧 `telemetryService.report`（与直连同一管道）；异常 catch 后仅打日志。
- 告警/工单事件（同 `energy.bus.*` 配置）：`NotifyNode` → `AlertEventPublisher`（同步 `.get(3s)`）→ `energy.alert` → `AlertEventConsumer`（消费组 `energy-alert-${energy.bus.client-id}`）→ 本实例 SSE + Webhook；工单经 `WorkOrderService`/`WorkOrderEventPublisher`。

### 3.4 设备认证与密钥生命周期（`iot/auth/`）

- **签发**（`DeviceApiKeyService.java:45-61`）：`ak_` + 32 位 SecureRandom 字母数字；库存 `SHA-256` 哈希 + 尾 4 位；`status=active`，`expire_at=now+2y`；明文仅返回一次。
- **校验**（:84-105）：要求 `ak_` 前缀 → 按 `key_hash` + `status=active` 点查 → 过期判定 → 惰性 `updateById(last_used_at)`（异常吞掉）。`verifyForSn`（:111-119）再 `selectById(device_id)` 比对 SN，防"持 A 设备 Key 上报 B"。
- **归属校验**（:159-181）：`assertDeviceOwned` = 设备存在 + `assertTenantOwns`；`SUPER_ADMIN` 豁免；非 Web 上下文（`NotWebContextException`）不直接放行，要求 `TenantContext` 租户一致（fail-closed）。
- **EMQX 回调**（`EmqxAuthService`）：认证——平台账号（`mqtt.username/password` 均非空且相等）以 `is_superuser=true` 放行，否则按 SN+Key 校验；SN 禁止含 `/ + #`（:114-116）；口令比对各用 `MessageDigest.isEqual` 常量时间（:118-120）。授权——平台账号放行全部；设备仅精确匹配 `publish→energy/{sn}/telemetry`、`subscribe→energy/{sn}/command`（:100-105），通配符订阅天然拒绝。EMQX 侧 `no_match=deny`、`deny_action=disconnect`、缓存 TTL 1m（`deploy/emqx/emqx-auth.hocon:29-51`）。

### 3.5 下行命令（device + iot 协同）

`DeviceCommandService.sendCommand`（:63-104）：设备必须 `status=online`，否则 400 拒绝 → 协议编码（失败不落日志直接抛）→ 插入 `device_command_log(result=pending)` → `CommandTransmitter`（`MqttCommandTransmitter` → `MqttOutboundGateway.sendEncoded`）→ 向 `energy/{sn}/command` 投递 `mqttOutboundChannel`（`DirectChannel` + `MqttPahoMessageHandler(async=true, qos=1)`，`MqttConfig.java:147-187`）。发布抛异常时把日志置 `failed`；`mqtt.enabled=false` 时 SPI 为 null，命令直接置 `failed`（:97-102）。**无设备回执（ACK）解析、无 requestId 落库**，`pending` 永不转为成功。

### 3.6 实时状态（"准影子"）

`device:state:{sn}` Redis Hash，仅白名单 3 指标（`TelemetryService.java:35`），每次写刷新整体 TTL 60s；读取 `GET /api/devices/{id}/state` 直接 `HGETALL`（`DeviceInstanceService.java:170-173`），归属经 `getById` + `assertSiteVisible`。无期望态、无版本、无逐指标时间戳；`energy.redis-state-ttl-seconds` 默认 60s（`application.yml:56`）。

### 3.7 SSE 实时推送（`common/realtime/`）

- 订阅：全局 `CopyOnWriteArrayList<Client>`，`MAX_CLIENTS=2000`，固化 `tenantId` + `visibleSiteIds` 快照（`RealtimePushService.java:80-96`）；`SseEmitter(0L)` 无超时，靠 30s `:ping` 心跳 + 5s 单次 send 超时摘除（:211-216、:192-208）。
- 发送模型：所有 send 投递到 `Executors.newVirtualThreadPerTaskExecutor()`，`orTimeout(5s)` 超时即 `remove`（:192-208）；`publish`（:155-173）按 `visible()` 过滤（:176-186：租户一致 且 站点在快照内；`siteIds==null`=超管全站、空集 fail-closed）。
- 事件来源：告警（`NotifyNode` 直连或 Kafka `AlertEventConsumer`）、工单（`WorkOrderService.afterCommit` / Kafka 消费）、遥测冲刷 tick（`TelemetryBuffer`）。`afterCommit` 把事务内推送注册到提交后（:138-149）。

### 3.8 遥测模拟器（dev）

`@ConditionalOnProperty(energy.simulator.enabled=true)`（`TelemetrySimulator.java:53`），`@Scheduled(fixedDelayString=interval*1000)` 默认 30s（:96），每轮全量查产品与设备（`selectList(null)` / `selectList(isNotNull(sn))`，:268-294），按品类曲线（`SimulatorCurveEngine.CATEGORY_METRICS`：meter/inverter/pcs/charger）产出指标；`mqtt-publish=false` 时逐指标 `telemetryService.report`（直连），true 时按协议编码后发布到 `energy/{sn}/telemetry`（JSON / Modbus 0x03 响应帧 / IEC104 帧）。累计量（importKwh、chargeKwh）启动时从 `device_telemetry` 的 MAX 起步（:301-321），charger 的 chargeKwh 跨日清零（`SimulatorCurveEngine.java:91-95`）。

### 3.9 OTA 与设备影子（当前状态）

无实现。`iot/ota/`、`iot/shadow/` 仅有空 `mapper/` 目录；`V16__drop_dead_tables.sql:3-6,19-22` 记录四张表（`device_shadow`/`firmware`/`ota_task`/`ota_task_device`）因"无生产调用方"删除；`V6__m2_device_lifecycle.sql:7-59` 保留原始 DDL 作为回滚依据。

## 4. 数据流

### 4.1 前端页面 → API → Controller → Service → Mapper/SQL → DB

| 前端页面 | API 文件与函数 | 后端端点 | Service | Mapper/SQL | 表/存储 |
|---|---|---|---|---|---|
| `views/device/DeviceDetail.vue:140-156` | `api/deviceDetail.ts:18-33`：`getDevice` / `getDeviceState` / `sendDeviceCommand` | `GET /api/devices/{id}`、`GET /api/devices/{id}/state`、`POST /api/devices/{id}/command` | `DeviceInstanceService.getById/readRealtimeState`、`DeviceCommandService.sendCommand` | `selectById`、`HGETALL device:state:{sn}`、`insert device_command_log` | `device_instance`、Redis Hash、`device_command_log` |
| `views/device/DeviceList`（复用 `api/device.ts:19-21`） | `listDevices` | `GET /api/devices?siteId&productId&status` | `DeviceInstanceService.list` | `selectList`（租户/站点过滤，无分页） | `device_instance` |
| `components/device/DeviceKeysCard.vue:78`、`views/wizard/DeviceWizard.vue:106` | `api/deviceAuth.ts:20-35`：`listDeviceKeys`/`issueDeviceKey`/`revokeDeviceKey`/`rotateDeviceKey` | E2–E5 | `DeviceApiKeyService` | `selectList`/`selectById`/`insert`/`updateById` | `device_api_key` |
| `views/alert/Center.vue:136-147` | `api/realtime.ts:subscribeRealtime`（alert.fired）+ `api/alert.ts` | `GET /api/realtime/stream`；告警列表 REST | `RealtimePushService.subscribe/alertFired`；`AlertRecordService` | SSE 连接注册表（内存）；`alert_record` 查询 | 无表 / `alert_record` |
| `views/bigscreen/BigScreen.vue:362-364` | `subscribeRealtime`（telemetry.tick）+ `api/revenue.ts`、`api/dashboardConfig.ts` | `GET /api/realtime/stream` + 各看板 REST | `RealtimePushService.telemetryTick`；`revenue/dashboard` 服务 | 看板聚合 SQL（见 dashboard 切片） | `device_telemetry` 等 |
| `views/evcs/ChargerMonitor.vue:120-123` | `subscribeRealtime` + `api/evcs.ts` | 同上 + `GET /api/dashboard/chargers` | `DashboardQueryService` | `device_telemetry` 聚合 | `device_telemetry` |
| `views/oneline/RuntimeView.vue:189-195` | `subscribeRealtime` + `api/oneLine.ts` | 同上 + 单线图值接口 | `OneLine` 服务 → `TelemetryBuffer`/`device_telemetry` | 聚合查询 | `device_telemetry` |
| `views/workorder/List.vue:223-228` | `subscribeRealtime`（workorder.changed）+ `api/workorder.ts` | 同上 + 工单 REST | `RealtimePushService.workOrderChanged`；`WorkOrderService` | `selectList` 工单 | `work_order` |
| `mobile/src/pages/device/detail.vue:79` | `mobile/src/api/device.ts:32-35` `getDeviceState` | `GET /api/devices/{id}/state` | `DeviceInstanceService.readRealtimeState` | `HGETALL` | Redis Hash；**移动端无实时通道**，仅手动/进页刷新 |

前端 SSE 客户端细节（`frontend/src/api/realtime.ts`）：`fetch('/api/realtime/stream')` 带 `Authorization: Bearer ${localStorage 'ems_token'}`（:130-134）；帧解析 `parseSseChunk` 按 `\n\n` 切帧、忽略 `:` 注释（:38-63）；指数退避 1s→30s（:66-68、:169）；401 停止重连（:136-140）；90s 无字节看门狗 abort（:107-111）；单例多订阅者（:71-82）。

### 4.2 消息通道清单

| 通道 | 方向 | Topic / 路径 | 生产方 | 消费方 |
|---|---|---|---|---|
| MQTT | 上行 | `energy/+/telemetry`（订阅通配）；设备发布 `energy/{sn}/telemetry` | 设备 / 模拟器（`TelemetrySimulator.publishMqtt/publishModbus/publishIec104`） | `MqttConfig.mqttInbound` → `TelemetryInboundHandler` |
| MQTT | 下行 | `energy/{sn}/command` | `MqttOutboundGateway.sendEncoded`（命令） | 设备（ACL `subscribe energy/{sn}/command`） |
| Kafka | 上行总线 | `energy.telemetry.raw`（key=sn） | `TelemetryBusPublisher` | `TelemetryBusConsumer`（group `energy.bus.group`，默认 `energy-admin`） |
| Kafka | 告警事件 | `energy.alert`（key=`tenantId:recordId`） | `AlertEventPublisher` | `AlertEventConsumer`（group `energy-alert-${client-id}`） |
| Kafka | 工单事件 | `energy.workorder` | `WorkOrderEventPublisher` | `WorkOrderEventConsumer` |
| SSE | 服务端→浏览器 | `GET /api/realtime/stream`，事件 `connected`/`alert.fired`/`telemetry.tick`/`workorder.changed`，注释行 `:ping`（30s） | `RealtimePushService` | 前端 fetch 流（5 个视图订阅） |
| Redis | 状态缓存 | Hash `device:state:{sn}`（soc/activePower/temperature，TTL 60s） | `TelemetryService.writeStateWithBreaker`（断路器 `redisState`） | `DeviceInstanceService.readRealtimeState` |

### 4.3 涉及数据库表（6 张 + 1 超表）

`device_instance`（设备台账/心跳/在线态）、`device_telemetry`（TimescaleDB hypertable，`time/device_sn/metric/value/site_id`；`site_id` 由触发器补齐，索引 `(device_sn, metric, time)` 见 `V13:36-37`）、`device_api_key`（密钥哈希）、`device_command_log`（下行审计，**无 request_id 列**）、`thing_register_map`（Modbus 物模型映射，**迁移中无种子数据**）、`alert_record`（告警事件源，间接）、`work_order`（工单事件源，间接）。V16 已删除：`device_shadow`、`firmware`、`ota_task`、`ota_task_device`。

## 5. 问题清单

共 35 条：P0 × 1、P1 × 5、P2 × 16、P3 × 13。

### P0（致命）

**I-01 总线启用时 Kafka 消费端未绑定 `energy.bus.bootstrap-servers`，遥测整链静默无落库。**
证据：`backend/src/main/java/com/energy/iot/bus/TelemetryBusConfig.java:33`（bootstrap 仅用于自建 `ProducerFactory`，:44-58）；`TelemetryBusConsumer.java:46-47` 的 `@KafkaListener` 使用 Spring Boot 自动装配的 `ConsumerFactory`，而全仓库 `backend/src/main/resources/*.yml` 无任何 `spring.kafka.*` 配置，`docker-compose.yml:94-96` 只设置 `ENERGY_BUS_*`。生产 compose 默认 `ENERGY_BUS_ENABLED=true`、broker 为 `kafka:9092`，生产者写入成功，消费端却连 `localhost:9092` 永不就绪。
影响：所有遥测只进 Kafka、不进 `device_telemetry`；无告警、无 `telemetry.tick`、计费无电量输入；应用不报错（仅容器重试日志），属静默数据全失。
建议：在 `TelemetryBusConfig` 显式声明 `ConsumerFactory`/`ConcurrentKafkaListenerContainerFactory`（同一 `bootstrap-servers`、`groupId`、`auto-offset-reset=earliest`、`enable-auto-commit=false` + 手动 ack），或统一改为 `spring.kafka.*` 配置；加启动自检（bus 开启时 ping broker 失败 fail-fast）。

### P1（严重）

**I-02 EMQX 设备鉴权/ACL 未接入默认部署，且平台订阅凭据未下发，二选一都会踩坑。**
证据：`docker-compose.yml:34-42` 的 emqx 服务未挂载 `deploy/emqx/emqx-auth.hocon`、未开启任何认证；`docker-compose.yml:84-97` 的 `energy-admin` 未传 `MQTT_USERNAME/MQTT_PASSWORD`（`.env.example:14-15` 有定义但 compose 未引用）；`deploy/emqx/emqx-auth.hocon:12-27` 一旦挂载，平台连接因凭据为空被 `EmqxAuthService:59-79` 拒绝。应用层明确不做设备身份校验（`MqttConfig.java:37-47`），唯一控制点在 broker。
影响：按当前 compose 起环境，1883 已映射到宿主机且无鉴权 → 任意客户端可 `PUBLISH energy/{任意已注册SN}/telemetry`，伪造电量/收益输入（计费毒化）；若按文档挂载 ACL 而 compose 不传凭据，平台订阅连接被拒 → 全部遥测中断。
建议：compose 挂载 emqx 认证配置文件并通过 `MQTT_USERNAME/MQTT_PASSWORD` 注入平台凭据；broker 禁止匿名（`allow_anonymous=false`）；把该配置纳入部署验收（EMQX Dashboard 可见两个 HTTP 回调）。

**I-03 总线部分发布失败触发"整批回退直连"，已入 Kafka 的帧被二次落库。**
证据：`TelemetryBusPublisher.java:47-61`（一帧失败即整体返回 false，`ok < size` 时仅 warn）；`TelemetryInboundHandler.java:79-90`（false 时对**全部** frames 逐帧 `telemetryService.report`）。
影响：`device_telemetry` 重复行；对 `importKwh` 差分计费（`value` 差分/求和）造成重复计量与账单虚高；告警重复触发。
建议：回退只针对失败帧（`publish` 返回逐帧结果）；或改为"全批失败才回退"并在回退前按业务幂等键（sn+metric+ts）去重；总线路径落库加 `ON CONFLICT`/唯一约束兜底。

**I-04 多实例部署无共享订阅（`$share`），每条遥测被所有实例重复消费。**
证据：`application.yml:104-107` 与 `MqttConfig.java:79,160` 的订阅 topic 固定 `energy/+/telemetry`，无 `$share/{group}/` 前缀；`MqttConfig.java:86` 注释却声称"多实例共享订阅下各实例独立消费"，`energy.mqtt.consumers` 只放大单实例线程数。
影响：双实例即双倍写入/双倍告警评估，计费输入翻倍；与 I-03 叠加放大。
建议：topic 支持 `${mqtt.topic.telemetry}` 直接配 `$share/ems/energy/+/telemetry` 并在默认值/文档中给出；或明确单实例约束并在健康检查中拒绝多实例。

**I-05 生产 Nginx 未关闭 `proxy_buffering`，SSE 实时事件被缓冲。**
证据：`deploy/nginx.conf:22-30` 的 `/api/` location 只设 `proxy_pass`/header/`client_max_body_size`，无 `proxy_buffering off`、无 `proxy_read_timeout` 放大、无 `proxy_http_version 1.1`。
影响：`text/event-stream` 响应被 Nginx 缓冲，小事件滞留在缓冲区，`alert.fired` 无法即时送达；前端 90s 无字节看门狗会反复断连重连（重连风暴），大屏/告警中心"实时"失效。
建议：为 `/api/realtime/stream` 单独 location：`proxy_buffering off; proxy_cache off; proxy_read_timeout 3600s; proxy_http_version 1.1; proxy_set_header Connection '';`。

**I-06 Modbus 下行 0x06 帧把 4xxxx 寄存器号直接写入 PDU，寄存器地址错位 40001。**
证据：`ModbusRtuCodec.java:139-163`：`addr` 来自 `thing_register_map.register_addr`（DDL 注释即"如 40001"，`V10__m2_thing_model.sql:29`）或无映射默认 40001（:146），随后 `body[2]=(byte)(addr>>8); body[3]=(byte)(addr&0xFF)`（:153-154）→ 实际线上地址 `0x9C41`；`V2/V4/V10` 无任何 `thing_register_map` 种子数据，默认全走 40001。
影响：所有 Modbus 写单寄存器命令打到错误寄存器（标准语义 40001 应映射为 PDU 0x0000），设备无响应也不会报错（无 ACK 链路，见 I-17），运维只能看到 `pending`。
建议：编码前做 4xxxx→0 基址换算（`addr - 40001`）并校验 0..65535；寄存器映射表统一约定 0 基址并在 DDL 注释/前端表单同步；补下行帧单测（当前无 encode 断言）。

### P2（一般）

**I-07 Kafka 消费失败被吞且位移已自动提交，消息永久丢失、无 DLQ。** `TelemetryBusConsumer.java:52-60` 捕获所有异常仅 `log.error`；Spring Kafka 默认 `ackMode=BATCH`，无手动 ack/重试/DLT。影响：DB 抖动期间的遥测不可恢复，计费缺口。建议 `enable-auto-commit=false`+`DefaultErrorHandler`+死信 topic，并对瞬时异常退避重试。

**I-08 总线发布逐帧同步 `.get(3s)`，linger 批量完全失效。** `TelemetryBusPublisher.java:80-81`；入站并发仅 4-8 线程（`MqttConfig.java:130-139`），broker 抖动时每帧最多阻塞 3s，吞吐塌陷。建议 `send` 只入队，批量 flush 后统一等待（或 `whenComplete` 异步 + 有界在途计数）。

**I-09 未注册 SN/坏报文在 MQTT 入站产生"每帧一条 ERROR 堆栈"，无指标。** `TelemetryInboundHandler.java:69-72`、`:87-89`（`report` 抛 `BusinessException` 冒泡到 catch），`BusinessMetrics` 无解码失败计数。影响：任意可连通 broker 的客户端可用随机 SN 刷爆日志（日志放大 DoS），且不可观测。建议按 SN 负缓存告警采样（如 1/1000）、新增 `energy.mqtt.decode.failed{protocol}` 计数。

**I-10 MQTT JSON 单帧坏值中止整批，与注释"不因单帧拖垮整批"相反；首字节判定不识别空白/BOM。** `MqttJsonCodec.java:127`（`value=true`/`"abc"`/对象 → `NumberFormatException`）→ `decode` 的 `catch(Exception)` 包成 `BusinessException`（:69-71）整条消息丢弃；`parse` 取首字节判断数组（:92-93），前导空格或 UTF-8 BOM 会被误判并失败。建议 `toFrame` 内部对 value/ts 逐帧 try-catch 并跳过坏帧，`validate` 用 `readTree` 结果判断类型而非首字节。

**I-11 `DeviceProtocolCache` 容量上限失效，且协议变更最长滞后 5 分钟。** `DeviceProtocolCache.java:75-77`：仅当 `size > MAX_ENTRIES` 时驱逐**已过期**项，若大量未过期负缓存（30s TTL）在短时间内涌入，缓存可无限增长；设备改协议后无主动失效（只有 TTL），期间按旧协议解码失败。建议超限时强制驱逐至阈值（LRU/随机淘汰）+ `DeviceInstanceService.update` 时 `evict(sn)`。

**I-12 SSE 连接上限为全局 2000，无租户配额且计数存在竞态。** `RealtimePushService.java:81-83`（`size()` 判断后 `add`，非原子），多线程同时订阅可越限；单租户/单用户可占满全部连接。建议按租户/用户限流（如每用户 5 条），用 `AtomicInteger` CAS 或 `Semaphore`。

**I-13 `telemetry.tick` 1Hz 广播驱动每个在线客户端全量重查，形成放大。** `TelemetryBuffer.java:215-221`（≥1s 一次、全租户广播）；`BigScreen.vue:362-364`、`ChargerMonitor.vue:120-122`、`RuntimeView.vue:189-191` 收到即 `loadData()/reload()/loadValues()`，无去抖/合并。影响：N 个客户端的看板查询量 = N × 1Hz，纯属重复计算。建议 tick 附带站点/设备范围并按前端可见范围过滤，前端加 2-5s 去抖或按「数据版本」判断是否变化。

**I-14 "设备影子"能力缺口：仅 3 个白名单指标、整 Hash 单 TTL、无逐指标时间戳/期望态；详情页只在挂载时读一次。** `TelemetryService.java:35,92-101`；`DeviceInstanceService.java:170-173`；`frontend/src/views/device/DeviceDetail.vue:146-156`（无轮询、无 SSE 订阅）。影响：`pvPower`/`voltage`/`chargeKwh` 等指标永远读不到；设备停止上报 60s 后整个状态消失（无"最后值+时间"）；详情页数据陈旧。建议按指标存 `{value, ts}`（或 Hash 字段 `metric` + `metric:ts`），并给详情页订阅 `telemetry.tick` 做增量刷新。

**I-15 HTTP 上报路径每帧 3 次 DB 操作（含写），成为设备直连吞吐瓶颈。** `TelemetryService.java:57-61` → `DeviceApiKeyService.java:84-105`（`selectOne` 密钥 + `updateById` last_used_at）→ `:111-119`（`selectById` 设备），外加 `TelemetryBuffer.offer` 的设备查询（缓存命中可免）。影响：数千设备 × 5s 周期即可打满连接池；`last_used_at` 写放大。建议密钥校验结果按 `key_hash` 短 TTL 缓存（如 60s）、`last_used_at` 改为异步/节流（如 5 分钟一次）批量更新。

**I-16 密钥轮换非事务、设备删除后密钥仍可认证、`revoke` 读改写存在竞态。** `DeviceApiKeyService.java:143-152`（`issue` 后 `revoke`，中途失败留双活 Key）；`:84-105` 未校验 `device_instance` 是否存在/已删除；`:126-135` 先 `selectById` 再 `updateById`。建议 `@Transactional` + 条件更新（`UPDATE ... WHERE id=? AND status='active'`），`verify` 增加设备存在性/状态校验或在删除设备时级联吊销（已有 `revokeActiveKeysForDevice` 但仅生命周期报废调用）。

**I-17 下行发布 `async=true` 使失败不可见，且无 ACK/关联，命令状态不可信。** `MqttConfig.java:182`（`handler.setAsync(true)`）+ `MqttOutboundGateway.java:77-91`（`channel.send` 返回即记"published"）→ `DeviceCommandService.java:87-96` 把命令记 success（实际未确认送达）；`requestId` 在 `DeviceCommandService.java:74` 生成但未落 `device_command_log`（表无该列），无上行 ACK 处理。影响：`pending` 永久悬挂/误判成功，运维无从判断。建议：`setAsync(false)` 或配置 `errorChannel` 回写失败；`device_command_log` 增 `request_id`，新增 `energy/{sn}/command/ack` 订阅更新状态（含超时置 failed）。

**I-18 匿名设备认证回调无共享密钥/限流，构成 Key 有效性探测口。** `EmqxHookController.java:31-48`（无鉴权、无速率限制、无调用方校验）；`DeviceAuthController.java:32-40`（`/verify` 返回 `deviceId/tenantId`）。影响：攻击者可离线爆破/验证 Key 并获取租户-设备映射；32 位随机 Key 本身难爆破，但缺少限流与审计仍违反最小暴露面。建议：回调加 `X-Emqx-Secret` 头（与 EMQX 配置共享密钥）、IP 白名单、限流与失败审计；`/verify` 只返回 `ok`。

**I-19 告警总线在评估线程同步 `.get(3s)`，且调用方忽略返回值导致通知静默丢失。** `AlertEventPublisher.java:62-68`；`NotifyNode.java:69-72`（`publisher.publish(rec)` 返回值未检查，false 时不回退 SSE/Webhook）。影响：Kafka 不可用时告警只落库，实时弹窗与站外通知全丢。建议：发布失败时回退直连（复用 else 分支），或改为异步发送 + 本地重试队列。

**I-20 模拟器对所有设备造数，包括 offline/fault 与任意品类，MQTT 模式下帧与物模型映射可能不匹配。** `TelemetrySimulator.java:268-294`（`selectList` 仅按 `sn/protocol` 非空过滤，无 `status`/站点/租户条件）；`:169-196`（Modbus 固定从站 1、固定 40001 布局，忽略 `thing_register_map`）。影响：仅 dev，但会把人工置 offline/fault 的设备刷回 online，掩盖状态机验证；有映射的产品会解出错误指标名。建议默认仅模拟 `status != 'fault'` 且显式标记 `simulated` 的设备，Modbus 帧按映射表生成。

**I-21 MQTT QoS1 语义名不副实：`cleanSession(true)` + 收到即 ack + 内存队列丢弃。** `MqttConfig.java:102,167`；`TelemetryInboundHandler` 在业务处理前即返回（Spring Integration 自动 ack），`ExecutorChannel` 队列满或进程崩溃即丢帧；注释 `:117-120` 亦承认"QoS0 语义"。影响：重启/突发期间丢遥测，计费出现缺口且无补偿。建议：明确降级为 QoS0（避免误导），或落本地 WAL/总线后再 ack（`MANUAL` ack + `cleanSession=false` + 持久会话）。

**I-22 无 MQTT 遗嘱（LWT），离线判定仅靠 5 分钟扫描，状态最长滞后约 20 分钟。** `MqttConfig.java:99-108` 未 `setWill`；`device/service/OfflineScanService.java:31-44`（`fixedRate=5min`，阈值 `offline-cycle(3)×5min`=15min，检出粒度再叠加 ≤5min）。影响：设备掉线后 `device_instance.status` 长时间保持 online，下发命令被误放行（`DeviceCommandService.java:65` 只看状态）。建议：设备侧配置 LWT 到 `energy/{sn}/status`，应用订阅并即时置 offline；或把 `offline-cycle` 语义改为真实采集周期。

### P3（轻微）

**I-23 `iot/ota/`、`iot/shadow/` 空目录残留**（仅 `mapper/` 空文件夹），与切片/文档表述不一致，易误判"已有实现"；建议删除目录或在 TECH-DEBT 标注（`V16__drop_dead_tables.sql:9-16` 已有说明）。

**I-24 `MqttOutboundGateway.sendCommand` 为死代码**（全仓无调用方，`MqttOutboundGateway.java:50-65`），且 `params` 以字符串放入 payload，与 `MqttJsonCodec.encode` 的 Map 形态不一致；建议删除。

**I-25 QoS 注释与实现矛盾**：`MqttConfig.java:117-120` 注释"遥测为 QoS0 语义"，实际 `adapter.setQos(1)`（:167）；建议统一表述并说明为何订阅 QoS1 而业务按 QoS0 处理。

**I-26 指标注册在热路径逐次执行** `Counter.builder(...).register(registry).increment()`（`BusinessMetrics.java:101-105,187-189`），Micrometer 虽按 id 缓存但每次仍做 registry 查表；建议 `@PostConstruct` 预注册或缓存 Counter 引用。

**I-27 IEC104 解码对非有限浮点无防护**：`Iec104Codec.java:110` `BigDecimal.valueOf(Float.intBitsToFloat(bits))` 遇 NaN/Infinity 抛 `NumberFormatException`；整帧被丢弃且无计数。另 `encode` 固定 I 帧序号 0、COT 激活，无 U/S 帧与序号窗口（`:116-140`）。

**I-28 Modbus 帧内布局约定存在错位风险**：16 位指标在帧内只占 1 寄存器，而映射地址按"每指标 2 寄存器"编址（`ModbusRtuCodec.java:90-110`），设备若回传填充字即整体错位；类注释已声明，但无运行时校验（如地址越界/重复 metric）。建议补映射一致性校验（地址唯一、32 位类型必须偶数对齐）。

**I-29 前端 SSE 在 401 后永久停止**：`frontend/src/api/realtime.ts:136-140` `stop()` 清 `running`，但 `handlers` 仍在；重新登录后已挂载视图不会重新 `start()`，实时事件直到刷新页面才恢复。建议 401 时清空 handlers 并在登录成功（store）后广播 `subscribeRealtime` 重建，或监听 storage 变化自动 `start()`。

**I-30 前端 `Device` 类型含后端不存在的字段**：`frontend/src/api/device.ts:12-13` `soc?/powerKw?`，而 `DeviceInstance` 实体无此字段（`backend/.../device/entity/DeviceInstance.java:16-55`）；类型层面欺骗调用方，实际恒 `undefined`。

**I-31 移动端无实时通道**：`mobile/src/pages/device/detail.vue:79` 仅进页调用一次 `getDeviceState`，`mobile/src/api/device.ts:32` 注释称"设备影子"但无 SSE/轮询；状态展示必然过期（可加 10-30s 轮询或复用 SSE + `EventSource` polyfill）。

**I-32 遥测/命令缺少查询端点**：全仓无 `device_telemetry` 历史查询端点，`device_command_log` 也无读取端点（仅 `DeviceCommandService` 写入），前端无法查看曲线/命令结果；`command_log` 只有 ID 返回（`DeviceInstanceController.java:86-87`）。

**I-33 Kafka 生产者为 `acks=1` 且非幂等**（`TelemetryBusConfig.java:51-55`），leader 切换可能丢消息；建议 `acks=all` + `enable.idempotence=true`（或明确 bus 为可丢的削峰通道并文档化）。

**I-34 告警消费组默认 `client-id` 相同，双实例"跨实例扇出"设计失效**：`AlertEventConsumer.java:36-37` 组名 `energy-alert-${energy.bus.client-id:ems}`，默认 `energy-admin-bus`（`application.yml:92`）两实例一致 → 变成竞争消费，副实例的 SSE 客户端收不到事件；注释要求的"实例唯一 client-id"未在 compose/部署文档强制（`docker-compose.yml:84-97` 未设置）。
**I-35 遥测批量插入每行触发一次 `device_instance` 回查**：`V8__m4_rls_isolation.sql:46-62` 的 `trg_fill_telemetry_site` 在 `site_id IS NULL` 时按 SN 查站点，而 `TelemetryBuffer.persistBatch` 的 INSERT 不传 `site_id`（`TelemetryBuffer.java:166-173`）→ 500 帧/批即 500 次额外点查；RLS 已在 V17 移除，站点冗余列已无消费方（全仓无 `SELECT ... site_id FROM device_telemetry` 的隔离用法）。建议 INSERT 直接带入设备站点（`TelemetryBuffer` 缓存已有 `siteId`）并评估删除触发器。


### 5.x 前后端 / 跨模块契约不一致（单列）

| # | 位置 | 不一致点 | 结论 |
|---|---|---|---|
| C1 | `frontend/src/api/device.ts:12-13` ↔ `backend/.../device/entity/DeviceInstance.java:16-55` | 前端 `Device` 声明 `soc`/`powerKw`，后端实体无此字段 | 前端类型虚高，设备列表相关字段恒空（P3，I-30） |
| C2 | `mobile/src/api/device.ts:32` 注释"设备影子" ↔ 实际实现 | 后端仅 Redis 实时哈希，无 shadow 表/期望态 | 命名误导（P3，见 §3.9） |
| C3 | `frontend/src/api/realtime.ts` 事件集 ↔ `RealtimePushService` | 事件名与 payload 字段（id/ruleId/level/metric/value/message/siteId/deviceId）**一致**；`level` 取值 `urgent/important/info` 与 `AlertRecordVO.java:41-42` 一致 | 无问题（核对通过） |
| C4 | `frontend/src/views/device/DeviceDetail.vue:151` ↔ `GET /devices/{id}/state` | 前端按 `Object.entries` 展示任意键值；后端只回 3 个白名单指标 | 契约可运行但语义缺失（P2，I-14） |
| C5 | `deploy/emqx/emqx-auth.hocon:12-27` ↔ `docker-compose.yml:84-97` | 回调地址按容器名配置，但 compose 未挂载该配置、未下发平台 MQTT 凭据 | 部署契约断裂（P1，I-02） |

### 5.y 已有测试覆盖（供汇总参考）

`backend/src/test/java/com/energy/integration/`：`ProtocolSpiIT`（协议路由/JSON/Modbus CRC/入站落库）、`RealtimeStreamIT`（SSE 订阅与租户过滤）、`DeviceCommandFlowIT`、`AnonymousAccessIT`；`frontend/src/api/realtime.spec.ts`（帧解析/退避）。**Kafka 总线链路（I-01/I-03/I-04/I-07）与 MQTT 真连接（ACL、共享订阅、QoS）无自动化覆盖**，本次走查发现的 P0/P1 均落在该盲区。
