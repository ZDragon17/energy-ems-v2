# OCPP 2.0.1 完整接入增量系统设计（Gao / 架构师）

> 项目：`D:\orcaworkspaces\energy-ems-v2`（Spring Boot 4.1.3 + MyBatis-Plus 3.5.16 + Sa-Token 1.45 + PostgreSQL/Flyway）
> 范围：OCPP 2.0.1 ed3，核心 + 远程命令 + 配置 + 安全。物模型、MQTT 两项已完成并全量回归通过，本文只做 OCPP 增量。
> 原则：**不引入第三方 OCPP 库、不另起炉灶**，复用已落地的 `com.energy.ocpp` 三件套与 V91 四表，复用设备/遥测/计费/物模型的现有链路。

---

## 0. 已落地基线（读码确认，不再重复设计）

| 组件 | 真实签名 / 事实 | 本设计的用法 |
|---|---|---|
| `OcppMessage` (record) | `parse(String)` fail-closed（数组、messageId≤36）；`callResult(id,payload)`、`callError(id,code,desc)`、`serialize()`；常量 `CALL=2/CALLRESULT=3/CALLERROR=4` | 原样复用，不改动 |
| `OcppSchemaValidator` | `@Component`；`validateRequest(String action, JsonNode payload)`；URN 前缀 `urn:OCPP:Cp:2:2020:3:`；128 个 OCA 官方 schema 在 `classpath:ocpp/schemas/2.0.1/`；schema 缺失/字段错抛 `BusinessException(400)` | 原样复用；新增 `validateResponse` 为 P1，非本期阻断项 |
| `OcppSessionRegistry` | `Session(chargePointId, deviceId, tenantId, Set<Long> siteIds, WebSocketSession socket)`；`register/unregister/get/isOnline`；`await(id)`、`complete(id,payload,errorCode,errorDesc)`、`removePending(id)`、`awaitResult(id,Duration)` | 原样复用；远程命令统一经它配对 |
| `V91__ocpp_csms.sql` | `ocpp_charge_point` / `ocpp_connector` / `ocpp_transaction` / `ocpp_message_receipt` 四表，唯一键均含 `tenant_id` | 原样复用；仅新增 `V92` 一个幂等列（见 §2） |
| `TenantContext` | `setTenantId/setVisibleSiteIds/setUserId/setCrossTenant/clear`、`assertSiteVisible`、`requireSiteVisible(null 或 0 抛异常)` | 握手线程恢复一次；**每条消息 set → finally clear** |
| `DeviceApiKeyService` | `verify(plainKey)` → `DeviceApiKey(deviceId,tenantId,status,expireAt)`（仅 `ak_` 前缀）；`verifyForSn(plainKey,sn)`；`issueForDevice(deviceId)`；`listByDevice(deviceId)` | 握手鉴权**唯一入口**，禁止自建密钥体系 |
| `DeviceInstance` / Mapper | `id/tenantId/siteId/productId/sn(全局唯一)/protocol/status/lastHeartbeat/deleted`；`refreshHeartbeat(sn, time)`；`DeviceInstanceService.getBySn(sn)` | 充电桩 = `device_instance(protocol='ocpp', category='charger')`；SN ↔ chargePointId 绑定见 §3.3 |
| `TelemetryService` | `report(req)`（可信通道，MQTT 路径）、`report(req, plainKey)`（HTTP 直连验 Key）、`reportFromSimulator(req)`；`validateFrame`: sn≤64、metric≤64 且 `[A-Za-z0-9_.]+`、value 整数位≤14 | MeterValues → `report(req)`，握手已鉴权等价于可信通道 |
| `TelemetryReportRequest` | `sn` / `metric` / `BigDecimal value` / `String ts` | OCPP 采样转换后的落库载体 |
| `ChargeSessionService` | `scan()` 每 30s 扫 `product_template.category='charger'` 的设备，以 `device_telemetry.chargingPower/chargeKwh` 推断开/结算；`finish` 私有，按 `evcs_pricing` 算电费/服务费，含咨询锁与 CAS 防双开 | **双计费收敛点**：scan 排除 `protocol='ocpp'`；OCPP 事务桥接复用其计价口径（见 §8.4） |
| `BillingPeriodService` | `isLocked(siteId, date)`、`lockSite(siteId)`；locked 账期禁补算 | 桥接入账前查锁 |
| `ThingPointMapFacade` | `Source{MODBUS,SUNSPEC,OCPP}`（**OCPP 枚举已存在，`pointsOf` 尚未返回 OCPP 来源**）；`shortCodeMap(productId)`、`metricOf(productId,code)`、`pointsOf`、`evict` | MeterValues 优先查显式短码映射，回落内置 Measurand 表 |
| `ProtocolRegistry` / `ProtocolCodec` | 按 protocolCode 路由，`mustGet(code)` 未注册抛业务异常 | OCPP **不实现 ProtocolCodec**（长连接 WebSocket 与"编解码短帧"模型不同），直接在 ocpp 包内闭环 |
| `TenantRowFilterInterceptor` | 含 tenant_id 且不在 `SHARED_CATALOG` 的表自动追加 `tenant_id = ?`；**无 TenantContext 时整体 bypass** | ocpp_* 四表不在共享目录 → 必须显式 set TenantContext，否则会绕过租户过滤 |
| `application.yml` | MQTT `max-packet-bytes=65536`、`max-decompressed-bytes=262144`；前端 `Result{code,data,message}` | OCPP 帧大小限制沿用同一默认与环境变量风格 |
| `pom.xml` | 已含 `spring-boot-starter-websocket`、`json-schema-validator:1.5.7` | **本期零新增 Maven 依赖** |

---

## 1. 实现方案与框架选型

### 1.1 技术难点

1. **握手期身份恢复**：WebSocket Upgrade 不走 HTTP 拦截器，TenantContext 为空会让 `TenantRowFilterInterceptor` 整体旁路，必须显式恢复租户/站点上下文。
2. **密钥不进日志**：Sec-WebSocket-Protocol 是握手头，若被 access log / APM / `toString()` 打印即泄露。需约定"只取一次、只留后 4 位、响应不回显"。
3. **CSMS 主动命令的应答配对**：命令与桩回包异步跨线程，靠 `OcppSessionRegistry.await/complete` 配对；桩离线/超时必须清理 pending，且命令只能由持有连接的实例发出。
4. **重复帧幂等**：重连重放的 CALL 可能重复开事务、重复计费，靠 `ocpp_message_receipt` 唯一键 + 缓存 response_json 收敛。
5. **双计费风险**：MeterValues 喂遥测会触发 `ChargeSessionService.scan()` 结算，TransactionEvent(Ended) 又结算一次，必须只保留一个结算出口。
6. **未知 action / 未实现 action**：schema 里有 128 个 action，本期只实现 12 个入站，其余必须诚实回错，不得静默 ACK。

### 1.2 选型结论

| 项 | 选择 | 理由 |
|---|---|---|
| WebSocket | Spring `WebSocketHandler` + `WebSocketConfigurer`（原生文本帧） | 已在 pom；OCPP-J 是 JSON 数组帧，非 STOMP，不需要消息代理 |
| 协议校验 | 复用 `OcppSchemaValidator`（networknt draft-06） | 官方 OCA schema 已加载，不在 Java 手写字段 |
| 鉴权 | 复用 `DeviceApiKeyService.verify` | 禁止第二套密钥体系 |
| 报文配对 | 复用 `OcppSessionRegistry` | 已实现 future 配对与 CALLERROR 异常完成 |
| 落库 | MyBatis-Plus `BaseMapper` + 少量 `@Update`/`ON CONFLICT` 原生 SQL | 与现有代码风格一致，避免引入新 ORM |
| 任务编排 | 分层同步处理（endpoint → dispatcher → handler），耗时 IO 不阻塞主链路；命令侧异步 future | 简单可控，符合现有工程习惯 |
| 第三方 OCPP 库 | **不引入**（如 ChargePointJ / ocpp-java） | 会与已落地的 schema/framing/registry 重复且冲突 |

### 1.3 架构分层

```
充电桩 ──WS──> OcppWebSocketEndpoint（帧/大小/握手上下文/幂等/发送）
                    │
                    ├─ OcppSchemaValidator（前置校验）
                    ├─ OcppReceiptService（查重/缓存/写回）
                    └─ OcppDispatcher（action 路由）
                          ├─ 入站 RequestHandler ×12（见 §5）
                          └─ OcppBillingBridge（Ended → charge_session，唯一计费出口）
REST 管理端 ──> OcppCommandController / OcppAdminController
                    └─ OcppRemoteCommandService ──WebSocket CALL──> 桩
                          └─ OcppSessionRegistry.await/complete（应答配对）
```

---

## 2. 文件清单（相对项目根目录）

### 2.1 新增：后端

| 文件 | 职责 |
|---|---|
| `backend/src/main/java/com/energy/ocpp/config/OcppProperties.java` | `@ConfigurationProperties("energy.ocpp")`：`max-frame-bytes`、`subprotocol`、`heartbeat-interval-sec`、`command-timeout-ms`、`receipt-retention-days`、`authorize-accept-all` |
| `backend/src/main/java/com/energy/ocpp/config/OcppWebSocketConfig.java` | `registerWebSocketHandlers`：`/ocpp/{chargePointId}`，`setSupportedProtocols(List.of("ocpp2.0.1"))`，挂握手拦截器 |
| `backend/src/main/java/com/energy/ocpp/OcppHandshakeInterceptor.java` | 从 Sec-WebSocket-Protocol 取 key、验签、恢复 TenantContext、校验绑定、401/403 |
| `backend/src/main/java/com/energy/ocpp/OcppLogSanitizer.java` | `maskKey(String)` 只留 `ak_` + 后 4 位；`cpId()` 脱敏；禁止打印完整头 |
| `backend/src/main/java/com/energy/ocpp/OcppWebSocketEndpoint.java` | `TextWebSocketHandler`：连接注册/注销、帧校验、幂等、分发、应答、context clear |
| `backend/src/main/java/com/energy/ocpp/OcppContext.java` | record：`chargePointId, deviceId, tenantId, Set<Long> siteIds, String sn, WebSocketSession socket` |
| `backend/src/main/java/com/energy/ocpp/OcppRequestHandler.java` | 接口：`String action(); JsonNode handle(OcppContext ctx, JsonNode payload);` |
| `backend/src/main/java/com/energy/ocpp/OcppDispatcher.java` | `Map<String,OcppRequestHandler>` 路由；未注册 action 抛 `ProtocolError` |
| `backend/src/main/java/com/energy/ocpp/OcppErrorMapper.java` | `BusinessException`/异常 → OCPP errorCode（FormatError/ProtocolError/InternalError） |
| `backend/src/main/java/com/energy/ocpp/OcppReceiptService.java` | `findCached(...)`、`reserve(...)`、`complete(...)`：幂等占位 + 缓存回执 |
| `backend/src/main/java/com/energy/ocpp/OcppDeviceBindingService.java` | 握手绑定校验 `resolveForHandshake(cpId, apiKey)`、`bind(...)`、`unbind(...)` |
| `backend/src/main/java/com/energy/ocpp/OcppMeteringMapper.java` | OCPP `measurand/unit/multiplier` → 项目 metric + Wh→kWh；显式映射优先，内置表回落，未知丢弃 |
| `backend/src/main/java/com/energy/ocpp/OcppBillingBridge.java` | TransactionEvent(Ended) → 复用 `evcs_pricing` 口径写 `charge_session`，幂等键 = transaction |
| `backend/src/main/java/com/energy/ocpp/OcppRemoteCommandService.java` | 统一 `send(...)` 框架 + 9 个远程命令方法 |
| `backend/src/main/java/com/energy/ocpp/OcppVariableService.java` | GetVariables/SetVariables 与物模型 `shortCode/metric` 双向映射、变量读写审计 |
| `backend/src/main/java/com/energy/ocpp/OcppAdminController.java` | `/api/ocpp/charge-points*` 绑定/列表/回执/事务查询/Key 管理 |
| `backend/src/main/java/com/energy/ocpp/OcppCommandController.java` | `/api/ocpp/charge-points/{cpId}/commands/**` 远程命令 |
| `backend/src/main/java/com/energy/ocpp/entity/` | `OcppChargePoint` / `OcppConnector` / `OcppTransaction` / `OcppMessageReceipt`（4 个实体，映射 V91 四表） |
| `backend/src/main/java/com/energy/ocpp/mapper/` | 上述 4 个 `BaseMapper` + `upsertOnConflict` 等少量原生 SQL |
| `backend/src/main/java/com/energy/ocpp/handler/` | `BootNotificationHandler`、`HeartbeatHandler`、`StatusNotificationHandler`、`AuthorizeHandler`、`TransactionEventHandler`、`MeterValuesHandler`、`DataTransferHandler`、`SecurityEventNotificationHandler`、`FirmwareStatusNotificationHandler`、`LogStatusNotificationHandler`、`NotifyReportHandler`、`GetReportHandler` |
| `backend/src/main/resources/db/migration/V92__ocpp_billing_bridge.sql` | `ocpp_transaction.charge_session_id BIGINT`（桥接幂等回填），必要索引 |
| `backend/src/test/java/com/energy/ocpp/` | `OcppMessageTest`、`OcppDispatcherIT`、`OcppHandshakeIT`、`OcppBillingBridgeIT` |

### 2.2 新增：前端与模拟器

| 文件 | 职责 |
|---|---|
| `frontend/src/api/ocpp.ts` | 桩列表/绑定/Key/命令/回执/事务 API 封装（沿用 `request` 实例） |
| `frontend/src/views/admin/OcppChargers.vue` | OCPP 充电桩配置与远程命令页（`PageContainer`/`ProTable`/`FormDrawer` 范式） |
| `simulators/ocpp_charger/charger.py` | WebSocket 充电桩模拟器（Boot/Heartbeat/Status/MeterValues/Transaction + 应答远程命令） |
| `simulators/ocpp_charger/requirements.txt` | `websockets>=12` |
| `simulators/ocpp_charger/README.md` | 启动/自测/幂等与 CALLERROR 注入复现命令 |

### 2.3 修改（仅这几处，禁止扩散）

| 文件 | 改动 |
|---|---|
| `backend/src/main/resources/application.yml` | 追加 `energy.ocpp.*` 配置块 |
| `backend/src/main/java/com/energy/evcs/service/ChargeSessionService.java` | ① `scan()` 查询追加 `AND d.protocol <> 'ocpp'`；② 新增 `public void settleFromOcpp(...)` 复用 `pricingAt` 计价口径（私有 `finish` 不动） |
| `frontend/src/router/index.ts` | 新增 `admin/ocpp` 路由，`meta: { module:'admin', title:'充电桩(OCPP)', roles:['admin'] }` |
| `docs/PROTOCOL-STANDARDS.md` | 追加 OCPP 章节与多实例会话亲和限制 |

---

## 3. WebSocket 端点设计与握手鉴权

### 3.1 端点与子协议协商

- URL：`ws(s)://<host>/ocpp/{chargePointId}`（`chargePointId` 为 URL 模板变量，≤64 字符，仅 `[A-Za-z0-9_.\-]`，否则握手 400）。
- 请求头：`Sec-WebSocket-Protocol: ocpp2.0.1, ak_<32位>`。
  - 拦截器 `beforeHandshake` 中 `request.getHeaders().get("Sec-WebSocket-Protocol")` 拿到 **List**；筛出等于 `ocpp2.0.1` 的项用于协商，筛出 `ak_` 前缀项作为 api-key；缺任一 → 握手失败。
  - `OcppWebSocketConfig` 里 `DefaultHandshakeHandler.setSupportedProtocols(List.of("ocpp2.0.1"))`，**服务端只回显 `ocpp2.0.1`，绝不回显 `ak_` 值**。
- **明确否决 query 参数携带密钥**：query 会进 nginx access log、Spring 访问日志、APM trace、浏览器历史，无法保证不泄露。NLB/代理默认不记录请求头，配合下面的脱敏约定才安全。
- 保留了 `Authorization: Bearer ak_xxx` 作为**可选兼容**（`OcppHandshakeInterceptor` 在子协议里找不到 key 时才读该头），优先级：子协议 key > Authorization。

### 3.2 握手鉴权与 401/403

`OcppHandshakeInterceptor.beforeHandshake(...)` 步骤：

1. 解析 `chargePointId`（用 `AntPathMatcher.extractUriTemplateVariables("/ocpp/{chargePointId}", path)`，不依赖 Spring 版本差异）。
2. 取 key → `deviceApiKeyService.verify(key)`：null/过期/非 active → `response.setStatusCode(401)` + `WWW-Authenticate: Bearer` + `X-Ocpp-Reason=invalid-api-key`，`return false`。
3. **恢复上下文**：`TenantContext.setTenantId(key.getTenantId())`、`setVisibleSiteIds(Set.of(绑定站点))`、`setCrossTenant(false)`、`setUserId(null)`（避免握手线程残留）。
4. 查 `ocpp_charge_point WHERE tenant_id=? AND charge_point_id=?`（此时行级过滤器生效）→ 不存在 → 403（`X-Ocpp-Reason=unbound-charge-point`）；存在但 `device_id != key.getDeviceId()` → 403（`device-key-mismatch`）。
5. `attributes.put("ocpp.session", new OcppContext(...))`；attributes **只放 keySuffix，禁止放明文 key**。
6. `finally`：握手线程的 `TenantContext.clear()`（在 `afterConnectionEstablished` 之后由 endpoint 再清一次，双保险）。

> 工程注意：Spring 握手拦截器返回 false 时，`response.setStatusCode()` 在 Tomcat 下会保留。若实测被容器覆盖为 400，改为 `((ServletServerHttpResponse) response).getServletResponse().sendError(401, "...")` 后 `return false`。T01 验收必须覆盖真实返回码。

### 3.3 SN ↔ chargePointId 绑定关系（明确结论）

采用**预注册**模式，禁止"首个 Boot 自动绑定"（否则持 A 桩 Key 可抢注 B 的 chargePointId）：

1. 管理员在设备页创建 `device_instance`：`protocol='ocpp'`、`category='charger'`、`sn=充电桩SN`、`siteId`、`tenantId`。
2. 管理员用 `DeviceApiKeyService.issueForDevice(deviceId)` 签发 Key，交付桩侧。
3. 管理员在 OCPP 配置页 `POST /api/ocpp/charge-points` 绑定 `{chargePointId, deviceId}`，写 `ocpp_charge_point(tenant_id, site_id, device_id, charge_point_id, boot_status='Pending')`。
4. 握手强校验 `(tenant_id, chargePointId)` 存在且 `device_id == key.deviceId`。
5. `BootNotification` 带 `chargingStation.serialNumber` 时，须等于 `device_instance.sn`；不等 → `CALLERROR(SecurityError, "serial mismatch")`，不更新任何状态。

### 3.4 密钥与日志约定（强制）

| 约定 | 说明 |
|---|---|
| 明文 Key 只出现两处 | 握手请求头、`DeviceApiKeyService.verify` 入参；**不写 session attributes、不写异常 message、不落库、不进 receipt** |
| 日志只允许 | `chargePointId` + `OcppLogSanitizer.maskKey()`（`ak_****abcd`）+ `deviceId` |
| 禁止 | `log.info("{}", headers)`、`log.error("handshake failed", e)` 若 e 含明文头；统一用 `OcppLogSanitizer` 包装后再打印 |
| 响应头 | 只回 `ocpp2.0.1`；错误响应只回固定原因码（`invalid-api-key`/`unbound-charge-point`/`device-key-mismatch`） |
| 代理 | nginx/网关 access log 不记录请求头（默认行为）；禁止开启 header dump 调试 |

---

## 4. 消息处理分层与帧路由

### 4.1 `OcppWebSocketEndpoint`

```
afterConnectionEstablished(session)
  → registry.register(new Session(cpId, deviceId, tenantId, siteIds, session))
  → TenantContext.clear()

handleTextMessage(session, message)
  1) 帧大小检查：message.getPayload().length() > energy.ocpp.max-frame-bytes(默认 65536)
       → 回 CALLERROR(FormatError,"frame too large")，计数后 close(1009)
  2) OcppMessage.parse(payload)  ← 帧格式错误由 OcppErrorMapper→FormatError
  3) 恢复 TenantContext（从 session.getAttributes() 的 OcppContext，不信任消息内容）
  4) switch(type):
       CALL           → handleCall(...)
       CALLRESULT     → registry.complete(id, msg.payload(), null, null)   // 远程命令应答
       CALLERROR      → registry.complete(id, msg.payload(), msg.errorCode(), msg.errorDescription())
     所有分支 finally → TenantContext.clear()

handleCall(msg, ctx):
  a) schemaValidator.validateRequest(msg.action(), msg.payload())
  b) receipt = receiptService.findCached(tenantId, cpId, msg.messageId())
     → 命中：直接 send(cached CALLRESULT 帧)，return（幂等，不执行副作用）
  c) receiptService.reserve(...)  // INSERT ... ON CONFLICT DO NOTHING，冲突方走 b 的轮询读缓存
  d) JsonNode respPayload = dispatcher.dispatch(ctx, action, payload)
  e) receiptService.complete(..., respPayload)  // 写 response_json
  f) send(OcppMessage.callResult(id, respPayload).serialize())
  catch: errorCode = OcppErrorMapper.map(e)；send(callError(id, code, desc))；必要时 complete 缓存错误帧

afterConnectionClosed / handleTransportError
  → registry.unregister(cpId)；日志只打 cpId + 脱敏原因
```

### 4.2 `OcppDispatcher`

```java
public JsonNode dispatch(OcppContext ctx, String action, JsonNode payload) {
    OcppRequestHandler h = handlers.get(action);
    if (h == null) {
        throw new BusinessException(400, "OCPP 未实现的 action: " + action); // → ProtocolError
    }
    return h.handle(ctx, payload);
}
```
- handler 通过 Spring 注入 `List<OcppRequestHandler>` 自动建 map；重复 `action()` 直接启动失败（与 `ProtocolRegistry` 同风格）。
- 入站 `CALLRESULT/CALLERROR` 的 messageId 不在 pending 表时直接忽略并 debug 日志（防回声循环），**不回帧**。

### 4.3 CALLERROR 映射（`OcppErrorMapper`）

| 触发 | errorCode | 说明 |
|---|---|---|
| `OcppMessage.parse` 抛异常（JSON/数组/长度/类型错） | `FormatError` | 帧格式错误 |
| `max-frame-bytes` 超限 | `FormatError` | 随后 close(1009) |
| `OcppSchemaValidator.validateRequest` 抛异常 | `FormatError` | 字段不合规/schema 缺失 |
| action 未注册 / 子协议不支持 / 非法状态机 | `ProtocolError` | 协议层不匹配 |
| SN 与绑定不符 / Key 与设备不符（消息阶段发现） | `SecurityError` | 安全类 |
| DB/IO/未知 `RuntimeException` | `InternalError` | 内部错误，日志带 traceId、不带 payload 原文 |
| handler 明确拒绝的业务结果（如 Authorize 拒绝） | **CALLRESULT + `status=Rejected/Invalid`** | 不是 CALLERROR |

> OCPP 2.0.1 允许的标准错误码：`FormatError` / `ProtocolError` / `SecurityError` / `InternalError` / `GenericError`。本期只使用前四种，`GenericError` 仅作兜底不用。

---

## 5. Action 支持清单与处理语义（诚实标注）

**级别定义**
- ✅ **完整处理**：业务逻辑、落库、幂等、应答均有实现并有测试。
- 🟡 **合法应答 + 记录待扩展**：按官方 schema 回合法 Response，落审计日志/receipt，但不做深度业务；**不假装支持**。
- ⛔ **不支持**：schema 里有但未注册 handler → `CALLERROR(ProtocolError)`。

### 5.1 桩 → CSMS（入站 CALL）

| Action | 级别 | 处理语义 | 落库 / 副作用 |
|---|---|---|---|
| `BootNotification` | ✅ | `chargingStation.serialNumber` 与 device.sn 校验；`reason` 记录；回 `{status:"Accepted",currentTime,interval=ocpp.heartbeat-interval-sec}`；重复 Boot 仅刷新 `last_boot_at` | upsert `ocpp_charge_point(vendor,model,serial_number,firmware_version,boot_status,last_boot_at)`；刷新 `device_instance.status` |
| `Heartbeat` | ✅ | 回 `{currentTime}`（UTC ISO 8601） | `device_instance.refreshHeartbeat(sn, now)` + `ocpp_charge_point.heartbeat_at` |
| `StatusNotification` | ✅ | `connectorId`≥1；`connectorStatus/errorCode` 落状态；`transactionId` 关联当前事务 | upsert `ocpp_connector(status,error_code,current_transaction_id)` |
| `Authorize` | 🟡 | 按 `ocpp.authorize-accept-all`（默认 true）回 `{idTokenInfo:{status:"Accepted"}}`；false 时按可配置白名单匹配，未配置白名单 → `Invalid` | 仅审计日志 + receipt；**RFID/IdToken 绑定表是待扩展项** |
| `TransactionEvent` | ✅ | `eventType=Started` 建事务行；`Updated` 刷新 kWh/状态；`Ended` 调 `OcppBillingBridge.settle()`；`seqNo` 单调校验（倒退记告警不回滚）；回 `{idTokenInfo:{status:"Accepted"}}` | upsert `ocpp_transaction(status/started_at/ended_at/start_kwh/end_kwh/energy_kwh/stop_reason)`；Ended 唯一一次生成 `charge_session` |
| `MeterValues` | ✅ | 逐 `sampledValue`：`OcppMeteringMapper` 得 metric + 单位换算（Wh→kWh ÷1000，应用 `unitOfMeasure.multiplier`）；构造 `TelemetryReportRequest(sn,metric,value,ts)` → `telemetryService.report(req)`；未知 measurand 丢弃并计数 | 走现有 `device_telemetry` + Redis 实时状态；**不触发 ChargeSessionService.scan() 的 OCPP 设备会话**（见 §8.4） |
| `DataTransfer` | 🟡 | `vendorId` 路由：已知 vendor 记录 payload 摘要；未知 → `{status:"Rejected"}` | 审计日志 + receipt；厂商私有业务解析待扩展 |
| `SecurityEventNotification` | 🟡 | 回 `{}`；事件类型/时间戳/技术信息写安全审计日志（**payload 中可能含敏感信息，仅存摘要与 hash**） | 审计日志；结构化安全事件入库待扩展 |
| `FirmwareStatusNotification` | 🟡 | 回 `{}`；带 `firmwareVersion` 时刷新 `ocpp_charge_point.firmware_version`，状态仅记日志 | 固件版本更新；固件升级流水线待扩展 |
| `LogStatusNotification` | 🟡 | 回 `{}`；记录日志状态与 `requestId` | 审计日志；日志上传链路待扩展 |
| `NotifyReport` | 🟡 | 回 `{}`；`reportData` 仅记条数与 hash，不整包入库（防大帧） | 审计日志；结构化报表入库待扩展 |
| `GetReport` | 🟡 | 回 `{}`（空报告）+ 记录请求；按 `GetReportResponse` schema 构造 | 审计日志；设备配置报表持久化待扩展 |

### 5.2 远程命令（CSMS → 桩 CALL，均 ✅ 完整处理）

| Action | 语义 | 失败/超时 |
|---|---|---|
| `RequestStartTransaction` | 校验桩在线、connector 可用；带 `remoteStartId`；桩回 `status=Accepted/Rejected` | pending 超时（默认 10s）→ REST 504，`removePending` |
| `RequestStopTransaction` | 按 `transactionId` 停；桩回 `status` | 同上 |
| `ChangeAvailability` | `operationalStatus` + `evse/connectorId` | 同上 |
| `Reset` | `type=Immediate/OnIdle`；命令审计必须记录操作人（Sa-Token 登录态） | 同上 |
| `UnlockConnector` | 按 connector | 同上 |
| `TriggerMessage` | `requestedMessage` 限白名单（本期：`BootNotification/Heartbeat/StatusNotification/MeterValues`） | 非白名单 → REST 400，不发帧 |
| `ClearCache` | 清桩授权缓存；高危操作需 admin 角色 | 同上 |

### 5.3 配置类（Get/SetVariables）✅ 完整处理（含物模型映射）

- `GetVariables` / `SetVariables` 是 CSMS → 桩的 CALL（也可能桩主动发 `NotifyReport` 回报，见 5.1）。
- 变量定位 `(component.name, component.instance, variable.name, variable.instance)`：
  1. 用 `ThingPointMapFacade.shortCodeMap(productId)` 把 `variable.name` 显式映射到项目 metric；
  2. 内置默认表回落：`Reader`/`AuthorizeRemoteTxRequests`/`MeterValueSampleInterval`/`HeartbeatInterval` 等标准变量 → 对应 metric；
  3. 映射不到 → `SetVariablesResponse` 返回 `status="UnknownVariable"`、`GetVariablesResponse` 返回 `status="UnknownVariable"`，不猜测。
- `SetVariables` 成功后写审计（操作人、旧值/新值、脱敏）；**设备侧持久化由桩负责**，CSMS 只保留审计与下发结果。

---

## 6. 数据结构与接口

### 6.1 类图（Mermaid）

```mermaid
classDiagram
    class OcppMessage {
        +int type
        +String messageId
        +String action
        +JsonNode payload
        +String errorCode
        +String errorDescription
        +parse(String text) OcppMessage
        +callResult(String id, JsonNode p) OcppMessage
        +callError(String id, String code, String desc) OcppMessage
        +serialize() String
    }
    class OcppSchemaValidator {
        +validateRequest(String action, JsonNode payload) void
    }
    class OcppSessionRegistry {
        +register(Session s) void
        +unregister(String cpId) Session
        +isOnline(String cpId) boolean
        +await(String msgId) CompletableFuture~JsonNode~
        +complete(String id, JsonNode p, String code, String desc) void
        +removePending(String id) void
        +awaitResult(String id, Duration t) JsonNode
    }
    class OcppContext {
        +String chargePointId
        +Long deviceId
        +Long tenantId
        +Set~Long~ siteIds
        +String sn
        +WebSocketSession socket
    }
    class OcppWebSocketEndpoint {
        +afterConnectionEstablished(WebSocketSession s) void
        +handleTextMessage(WebSocketSession s, TextMessage m) void
        +afterConnectionClosed(WebSocketSession s, CloseStatus st) void
        -handleCall(OcppMessage m, OcppContext c) void
        -restoreContext(OcppContext c) void
    }
    class OcppDispatcher {
        -Map~String,OcppRequestHandler~ handlers
        +dispatch(OcppContext c, String action, JsonNode p) JsonNode
    }
    class OcppRequestHandler {
        <<interface>>
        +String action()
        +handle(OcppContext c, JsonNode p) JsonNode
    }
    class BootNotificationHandler
    class HeartbeatHandler
    class StatusNotificationHandler
    class AuthorizeHandler
    class TransactionEventHandler
    class MeterValuesHandler
    class DataTransferHandler
    class SecurityEventNotificationHandler
    class FirmwareStatusNotificationHandler
    class LogStatusNotificationHandler
    class NotifyReportHandler
    class GetReportHandler
    class OcppReceiptService {
        +findCached(Long tenant, String cp, String msgId) JsonNode
        +reserve(OcppContext c, String msgId, String action) boolean
        +complete(Long tenant, String cp, String msgId, JsonNode resp) void
    }
    class OcppBillingBridge {
        +settle(OcppContext c, String txId, BigDecimal kwh, String stopReason) void
    }
    class OcppRemoteCommandService {
        +send(OcppContext c, String action, JsonNode payload, Duration timeout) JsonNode
        +requestStartTransaction(Long deviceId, JsonNode p) JsonNode
        +requestStopTransaction(Long deviceId, String txId) JsonNode
        +changeAvailability(Long deviceId, JsonNode p) JsonNode
        +reset(Long deviceId, String type) JsonNode
        +unlockConnector(Long deviceId, int connectorId) JsonNode
        +triggerMessage(Long deviceId, String msg) JsonNode
        +clearCache(Long deviceId) JsonNode
    }
    class OcppVariableService {
        +getVariables(OcppContext c, JsonNode p) JsonNode
        +setVariables(OcppContext c, JsonNode p) JsonNode
        +toMetric(String variableName, Long productId) String
    }
    class OcppAdminController
    class OcppCommandController
    class OcppDeviceBindingService {
        +resolveForHandshake(String cpId, DeviceApiKey key) OcppContext
        +bind(String cpId, Long deviceId) void
        +unbind(String cpId) void
    }
    class DeviceApiKeyService {
        +verify(String plainKey) DeviceApiKey
        +verifyForSn(String key, String sn) boolean
        +issueForDevice(Long deviceId) String
    }
    class TelemetryService {
        +report(TelemetryReportRequest req) void
    }
    class ChargeSessionService {
        +scan() void
        +settleFromOcpp(...) void
    }
    class BillingPeriodService {
        +isLocked(Long siteId, LocalDate date) boolean
    }
    class ThingPointMapFacade {
        +shortCodeMap(Long productId) Map
        +metricOf(Long productId, String code) String
    }

    OcppWebSocketEndpoint --> OcppMessage : parse/serialize
    OcppWebSocketEndpoint --> OcppSchemaValidator : validateRequest
    OcppWebSocketEndpoint --> OcppReceiptService : idempotency
    OcppWebSocketEndpoint --> OcppDispatcher : dispatch
    OcppWebSocketEndpoint --> OcppSessionRegistry : complete CALLRESULT/CALLERROR
    OcppWebSocketEndpoint --> OcppContext : per-message restore
    OcppDispatcher --> OcppRequestHandler : route by action
    OcppRequestHandler <|.. BootNotificationHandler
    OcppRequestHandler <|.. HeartbeatHandler
    OcppRequestHandler <|.. StatusNotificationHandler
    OcppRequestHandler <|.. AuthorizeHandler
    OcppRequestHandler <|.. TransactionEventHandler
    OcppRequestHandler <|.. MeterValuesHandler
    OcppRequestHandler <|.. DataTransferHandler
    OcppRequestHandler <|.. SecurityEventNotificationHandler
    OcppRequestHandler <|.. FirmwareStatusNotificationHandler
    OcppRequestHandler <|.. LogStatusNotificationHandler
    OcppRequestHandler <|.. NotifyReportHandler
    OcppRequestHandler <|.. GetReportHandler
    TransactionEventHandler --> OcppBillingBridge : Ended
    MeterValuesHandler --> TelemetryService : report(req)
    OcppBillingBridge --> ChargeSessionService : settleFromOcpp
    OcppBillingBridge --> BillingPeriodService : isLocked
    OcppVariableService --> ThingPointMapFacade : variable to metric
    OcppRemoteCommandService --> OcppSessionRegistry : await/send
    OcppCommandController --> OcppRemoteCommandService
    OcppAdminController --> OcppDeviceBindingService
    OcppDeviceBindingService --> DeviceApiKeyService : verify
```

### 6.2 新增方法签名（精确）

| 类 | 方法 |
|---|---|
| `OcppReceiptService` | `JsonNode findCached(Long tenantId, String cpId, String msgId)`；`boolean reserve(Long tenantId, String cpId, String msgId, String action)`（INSERT ON CONFLICT DO NOTHING）；`void complete(Long tenantId, String cpId, String msgId, JsonNode responsePayload)`；`void purgeExpired(int days)`（可选定时） |
| `OcppDeviceBindingService` | `OcppContext resolveForHandshake(String cpId, DeviceApiKey key)`（内部 set TenantContext，失败抛 403）；`void bind(String cpId, Long deviceId)`；`void unbind(String cpId)`；`List<OcppChargePoint> page(...)` |
| `OcppRemoteCommandService` | `JsonNode send(Long deviceId, String action, JsonNode payload, Duration timeout)`：先 `resolveOnline(deviceId)` → `ctx` → `msgId=UUID.randomUUID().toString()` → `registry.await(msgId)` → `session.sendMessage(new TextMessage(OcppMessage.call(...)))` → `future.get` → `finally removePending`。统一异常 → `Result.fail` |
| `OcppMeteringMapper` | `List<TelemetryReportRequest> map(OcppContext ctx, JsonNode meterValueArray)`；内部 `BigDecimal normalize(BigDecimal v, String unit, Integer multiplier)` |
| `OcppBillingBridge` | `void settle(OcppContext ctx, String transactionId, BigDecimal energyKwh, String stopReason, LocalDateTime endAt)` |
| `ChargeSessionService`（新增） | `void settleFromOcpp(Long tenantId, Long siteId, Long deviceId, String sn, LocalDateTime start, LocalDateTime end, BigDecimal startKwh, BigDecimal endKwh, String stopReason)`；入账前 `billingPeriodService.isLocked(siteId, end.toLocalDate())` |

### 6.3 四表映射与新增列

| 表 | 实体 | Handler 写入点 |
|---|---|---|
| `ocpp_charge_point` | `OcppChargePoint` | BootNotification（vendor/model/serial/firmware/last_boot/boot_status）、Heartbeat（heartbeat_at）、绑定 API（device_id/site_id） |
| `ocpp_connector` | `OcppConnector` | StatusNotification（status/error_code/current_transaction_id） |
| `ocpp_transaction` | `OcppTransaction` | TransactionEvent Started/Updated/Ended；**V92 新增 `charge_session_id`** 记录桥接生成的 charge_session 主键（幂等标志） |
| `ocpp_message_receipt` | `OcppMessageReceipt` | `OcppReceiptService.reserve/complete`；`response_json` 存**响应 payload**（不是整帧），回放时用 `OcppMessage.callResult(id, cached)` 重建 |

V92 SQL：
```sql
ALTER TABLE ocpp_transaction ADD COLUMN IF NOT EXISTS charge_session_id BIGINT;
CREATE INDEX IF NOT EXISTS idx_ocpp_tx_bridge ON ocpp_transaction (tenant_id, charge_session_id)
    WHERE charge_session_id IS NOT NULL;
```

---

## 7. 关键时序图

### 7.1 BootNotification 握手（含鉴权/幂等/租户恢复）

```mermaid
sequenceDiagram
    participant CP as 充电桩
    participant HI as OcppHandshakeInterceptor
    participant KEY as DeviceApiKeyService
    participant DB as ocp_charge_point/device_instance
    participant WS as OcppWebSocketEndpoint
    participant SV as OcppSchemaValidator
    participant RP as OcppReceiptService
    participant DP as OcppDispatcher
    participant BH as BootNotificationHandler

    CP->>HI: HTTP Upgrade /ocpp/CP-001<br/>Sec-WebSocket-Protocol: ocpp2.0.1, ak_****abcd
    HI->>HI: 解析 chargePointId + 提取子协议 key（脱敏日志）
    HI->>KEY: verify(plainKey)
    KEY-->>HI: DeviceApiKey(deviceId=7, tenantId=1)
    HI->>HI: TenantContext.setTenantId(1)/setVisibleSiteIds({siteId})
    HI->>DB: SELECT ocpp_charge_point WHERE tenant_id=1 AND cp='CP-001'
    DB-->>HI: device_id=7, site_id=3
    HI->>HI: key.deviceId==7 校验通过；attributes 存 OcppContext(仅 keySuffix)
    HI-->>CP: 101 Switching Protocols<br/>Sec-WebSocket-Protocol: ocpp2.0.1
    CP->>WS: [2,"m-1","BootNotification",{reason,chargingStation}]
    WS->>WS: size check + OcppMessage.parse + restore TenantContext
    WS->>SV: validateRequest("BootNotification", payload)
    SV-->>WS: OK
    WS->>RP: findCached(1,"CP-001","m-1")
    RP-->>WS: null（首次）
    WS->>RP: reserve(...) → true
    WS->>DP: dispatch(ctx, "BootNotification", payload)
    DP->>BH: handle(ctx, payload)
    BH->>DB: SN 校验 + upsert ocpp_charge_point(vendor/model/firmware/last_boot)
    BH-->>DP: {status:"Accepted", currentTime, interval:60}
    DP-->>WS: response payload
    WS->>RP: complete(..., response)
    WS-->>CP: [3,"m-1",{status:"Accepted",...}]
    WS->>WS: finally TenantContext.clear()
```

### 7.2 TransactionEvent(Ended) 计费打通（防双计费收敛）

```mermaid
sequenceDiagram
    participant CP as 充电桩
    participant WS as OcppWebSocketEndpoint
    participant SV as OcppSchemaValidator
    participant RP as OcppReceiptService
    participant TH as TransactionEventHandler
    participant TX as ocpp_transaction
    participant BR as OcppBillingBridge
    participant BP as BillingPeriodService
    participant CS as ChargeSessionService
    participant DB as charge_session/evcs_pricing

    CP->>WS: [2,"m-9","TransactionEvent",{eventType:"Ended",transactionInfo,...meterValue}]
    WS->>SV: validateRequest + receipt 幂等检查
    WS->>TH: handle(ctx, payload)
    TH->>TX: upsert(status=Ended, end_kwh, energy_kwh, stop_reason)
    TH->>BR: settle(ctx, txId, energyKwh, stopReason, endAt)
    BR->>BP: isLocked(siteId, endAt.date)
    alt 账期已锁定
        BP-->>BR: true
        BR->>BR: 拒绝入账 + 告警日志（事务行仍记 Ended）
    else 账期未锁定
        BP-->>BR: false
        BR->>TX: SELECT charge_session_id FOR UPDATE（幂等）
        alt 已桥接
            TX-->>BR: 非空 → 直接返回，不重复入账
        else 未桥接
            BR->>CS: settleFromOcpp(tenant,site,device,sn,start,end,startKwh,endKwh,reason)
            CS->>DB: 按 evcs_pricing 单价算 elec/svc/total<br/>INSERT charge_session (status=finished)
            DB-->>CS: sessionId
            CS-->>BR: sessionId
            BR->>TX: UPDATE ocpp_transaction SET charge_session_id=sessionId
        end
    end
    TH-->>WS: {idTokenInfo:{status:"Accepted"}}
    WS->>RP: complete(..., response)
    WS-->>CP: [3,"m-9",{...}]
```

### 7.3 远程启停命令完整往返（RequestStartTransaction）

```mermaid
sequenceDiagram
    participant Admin as 管理端前端
    participant API as OcppCommandController
    participant CMD as OcppRemoteCommandService
    participant REG as OcppSessionRegistry
    participant WS as OcppWebSocketEndpoint
    participant CP as 充电桩

    Admin->>API: POST /api/ocpp/charge-points/CP-001/commands/start
    API->>API: Sa-Token admin 角色 + TenantContext.requireSiteVisible(siteId)
    API->>CMD: requestStartTransaction(deviceId, payload)
    CMD->>REG: isOnline("CP-001")
    alt 离线
        REG-->>CMD: false
        CMD-->>API: Result.fail(409,"充电桩离线")
    else 在线
        CMD->>REG: await(msgId) 登记 pending
        CMD->>WS: session.sendMessage(CALL [2,msgId,"RequestStartTransaction",{...}])
        WS-->>CP: CALL 帧
        CP->>WS: CALLRESULT [3,msgId,{status:"Accepted",transactionId:"tx-77"}]
        WS->>REG: complete(msgId, payload, null, null)
        REG-->>CMD: future 完成 → JsonNode payload
        CMD->>CMD: finally removePending(msgId)
        CMD-->>API: {status:"Accepted", transactionId:"tx-77"}
        API-->>Admin: Result{code:0,data:{...},message:"ok"}
    end
    Note over CMD,REG: 超时（默认 10s）→ future 超时 → removePending → Result.fail(504)
    Note over CP,WS: 桩回 CALLERROR → registry.complete(errorCode!=null) → future 异常完成 → 映射为 Result.fail
```

---

## 8. 横切设计

### 8.1 幂等（`ocpp_message_receipt`）

- 唯一键 `(tenant_id, charge_point_id, message_id)`；**只记入站 CALL**，CALLRESULT 由内存 pending 配对，不落表。
- 处理顺序：`validateRequest` → `findCached` → `reserve`（占位写 `response_json=NULL`）→ handler → `complete`（回填）。
- 并发重放：占位冲突（`ON CONFLICT DO NOTHING` 返回 0 行）→ 轮询 `findCached` 最多 3 次 × 100ms；拿到缓存直接回；拿不到 → `CALLERROR(InternalError,"duplicate in progress")`，绝不执行第二次副作用。
- 缓存内容：**响应 payload JSON**，回放时 `OcppMessage.callResult(id, cached).serialize()`；错误帧按同样方式缓存 `errorCode/desc`（本期可只缓存成功帧，P1 扩展错误帧）。
- 保留期默认 7 天，`purgeExpired` 由现有调度机制挂接（P1）；表上 `idx_ocpp_receipt_expiry` 已存在。

### 8.2 租户 / 站点隔离

| 场景 | 措施 |
|---|---|
| 握手线程 | `DeviceApiKeyService.verify` 得 tenantId → `TenantContext.setTenantId` + `setVisibleSiteIds({device.siteId})` + `setCrossTenant(false)`；此后查 ocpp_* 表自动带 `tenant_id` |
| 握手失败 | 任何失败路径 `TenantContext.clear()`；禁止用未校验 key 的租户查库 |
| 每条消息 | endpoint 从 session attributes 的 `OcppContext` 恢复 set；**finally clear**（WebSocket 线程会复用，不清会串租户） |
| 站点守卫 | 入站：设备绑定站点来自握手时 DB 快照，不接受消息内携带的 siteId；出站 REST：`TenantContext.requireSiteVisible(device.siteId)`（null/0 一律拒绝） |
| 管理 API | 沿用 `@SaCheckRole({SUPER_ADMIN,admin}, mode=OR)` + `DeviceInstanceService.getById` 的现有归属校验 |

### 8.3 安全

- schema 前置：任何 handler 执行前 `validateRequest` 通过；`additionalProperties=false` 由官方 schema 保证，多余字段一律 FormatError。
- 帧大小：`energy.ocpp.max-frame-bytes`（默认 65536，与 MQTT `max-packet-bytes` 对齐），超限 FormatError + close(1009)；`NotifyReport` 等大帧同理。
- 未知 action：`CALLERROR(ProtocolError,"unsupported action: X")`，日志计数告警，不静默 ACK。
- CALLERROR 错误码映射：见 §4.3；异常日志带 traceId、cpId、messageId，**不带 payload 原文/密钥**。
- 远程命令高危操作（Reset/ClearCache/UnlockConnector）强制 admin 角色 + 审计（操作人、时间、payload 摘要）。
- 子协议校验：请求必须包含 `ocpp2.0.1`；服务端只协商该值；缺 key / 多 key（>1 个 `ak_` 项）→ 401。

### 8.4 计费边界（防双计费的明确收敛点）

**现状风险**：`ChargeSessionService.scan()` 扫所有 `product_template.category='charger'` 的设备，看 `device_telemetry.chargingPower/chargeKwh` 推断开/结算；MeterValues 若写这两个 metric，会触发一次结算；TransactionEvent(Ended) 若也结算，就是两次。

**收敛决策（唯一结算出口）**：

1. **入站隔离**：`ChargeSessionService.scan()` 的 SQL 追加 `AND d.protocol <> 'ocpp'`。OCPP 桩**不参与遥测推断会话**（对现有 modbus/mqtt/sunspec 设备零影响，回归安全）。
2. **事务权威**：OCPP 桩的充电会话以 `ocpp_transaction` 为权威：`Started` 记 start，`Updated` 推进 kWh，`Ended` 结算。
3. **复用计价口径，不复制计费逻辑**：`OcppBillingBridge` 调新增的 `ChargeSessionService.settleFromOcpp(...)`，内部复用现有 `pricingAt(siteId, date)`（电费/服务费单价），写一条 `charge_session(status='finished')`，供现有账单/收益报表读取（**并存于 `ocpp_transaction`，不是两套计费**）。
4. **幂等双保险**：`ocpp_message_receipt` 防重复 Ended 帧；`ocpp_transaction.charge_session_id`（V92）为空才桥接，`SELECT ... FOR UPDATE` 内回填，防止并发/重放双写。
5. **账期锁**：入账前 `BillingPeriodService.isLocked(siteId, endAt)`，locked 则事务仍记 Ended 但拒绝入账 + 告警（与现有"补算防写"同口径）。
6. **MeterValues 遥测用途**：照常写 `device_telemetry`（实时状态、能耗看板可用），但**不作为 OCPP 桩的结算输入**；`chargeKwh` 若上报，`scan()` 已排除该设备，不会误开会话。

---

## 9. 前端配置页与模拟充电桩

### 9.1 前端 `admin/ocpp` 页面

- 路由：`frontend/src/router/index.ts` 增加 `path:'admin/ocpp'`、`name:'AdminOcppChargers'`、`meta:{module:'admin',title:'充电桩(OCPP)',icon:'ChargingStation',roles:['admin']}`。菜单若由后端 `sys_menu` 驱动，按 `admin/products` 菜单行照抄插入（见 §13 待明确）。
- 页面 `OcppChargers.vue`（沿用 `PageContainer` + `ProTable` + `FormDrawer` + `StatusTag`）：
  - 列表列：chargePointId、绑定设备 SN、站点、在线状态（读 `registry.isOnline`）、boot_status、固件版本、心跳时间、会话数。
  - 绑定抽屉：选设备（`protocol=ocpp` 且未绑定）、填 chargePointId → `POST /api/ocpp/charge-points`。
  - Key 管理：复用 `DeviceApiKeyService.issueForDevice` → 弹窗展示**仅一次的明文**（前端不缓存）、`listByDevice` 显示尾号、吊销/轮换。
  - 远程命令按钮：启动/停止/复位/解锁/ClearCache/TriggerMessage/GetVariables/SetVariables，执行后展示 `transactionId/status`；失败展示 OCPP errorCode。`Reset`/`ClearCache`/`UnlockConnector` 二次确认。
  - 事务与回执 Tab：按 cpId/站点查 `ocpp_transaction`、`ocpp_message_receipt`（脱敏展示 payload 摘要）。
- API `ocpp.ts` 全部走 `request`，返回类型用 `Result<T>` 解包后的 `T`（与 `product.ts` 一致）。

### 9.2 模拟充电桩 `simulators/ocpp_charger/`

- `charger.py`（Python + `websockets>=12`）：
  - 连接 `ws://127.0.0.1:8081/ocpp/{chargePointId}`，`additional_headers={"Sec-WebSocket-Protocol": f"ocpp2.0.1, {api_key}"}`（若库版本对 subprotocol 参数冲突，改用 `subprotocols` + 手工头二选一，README 给出两种写法）。
  - 启动序列：BootNotification → Heartbeat（定时 interval）→ StatusNotification(connectorId=1, status=Available) → 等待 `RequestStartTransaction` → 循环 MeterValues（Energy.Active.Import.Register Wh / Power.Active.Import W / SoC）→ TransactionEvent(Started/Updated/Ended)。
  - 收到服务端 CALL：按 action 回 CALLRESULT（Start→`{status:"Accepted",transactionId}`、Reset→`{status:"Accepted"}`、GetVariables→`{result:[...]}` 等）；`--reject-call-error` 注入 CALLERROR 验证 `registry.complete` 异常路径。
  - `--replay-msg-id` 用同一 messageId 重发 BootNotification/Ended，验证幂等命中缓存响应、不重复入账。
  - `--self-test` 本地校验帧构造/序列化即可，不依赖后端。
- README 复现命令：
  ```bash
  cd simulators/ocpp_charger
  pip install -r requirements.txt
  python charger.py --self-test
  python charger.py --url ws://127.0.0.1:8081/ocpp/CP-SIM-001 \
      --api-key ak_xxxxxxxx --cp-id CP-SIM-001 --sn CP-SIM-001 --iterations 3
  ```

---

## 10. 有序任务列表（按依赖顺序，工程师逐条实现）

> 硬约束：≤5 个任务；每个任务 ≥3 个相关文件；配置文件/入口文件集中在 T01。

### T01 — 项目基础设施：配置、端点骨架与握手鉴权（P0）

- **依赖**：无
- **源文件**
  - `backend/src/main/resources/application.yml`（新增 `energy.ocpp.*`：max-frame-bytes=65536、subprotocol=ocpp2.0.1、heartbeat-interval-sec=60、command-timeout-ms=10000、receipt-retention-days=7、authorize-accept-all=true）
  - `backend/src/main/java/com/energy/ocpp/config/OcppProperties.java`
  - `backend/src/main/java/com/energy/ocpp/config/OcppWebSocketConfig.java`
  - `backend/src/main/java/com/energy/ocpp/OcppHandshakeInterceptor.java`
  - `backend/src/main/java/com/energy/ocpp/OcppLogSanitizer.java`
  - `backend/src/main/java/com/energy/ocpp/OcppErrorMapper.java`
  - `backend/src/main/java/com/energy/ocpp/entity/OcppChargePoint.java`（+ 其余 3 实体一并在 T02 补齐；T01 至少提供握手所需的 charge point 实体与 mapper 引用）
- **验收点**
  1. 正确子协议 + 有效 key + 已绑定 cpId → 握手 101 且响应头只有 `ocpp2.0.1`；
  2. 无效/过期 key → 401；未绑定/key-device 不匹配 → 403；缺子协议 → 400；
  3. `grep` 日志确认任何路径都不出现完整 `ak_` 明文；握手线程结束 `TenantContext.getTenantId()==null`；
  4. `mvn -o -q -pl backend test`（`/d/Soft/apache-maven-3.9.5/bin/mvn -o`）编译通过。

### T02 — 数据层：四表实体/Mapper、握手绑定与幂等仓储（P0）

- **依赖**：T01
- **源文件**
  - `backend/src/main/resources/db/migration/V92__ocpp_billing_bridge.sql`
  - `backend/src/main/java/com/energy/ocpp/entity/`（4 个实体）
  - `backend/src/main/java/com/energy/ocpp/mapper/`（4 个 Mapper，含 upsert/ON CONFLICT SQL）
  - `backend/src/main/java/com/energy/ocpp/OcppDeviceBindingService.java`
  - `backend/src/main/java/com/energy/ocpp/OcppReceiptService.java`
  - `backend/src/test/java/com/energy/ocpp/OcppHandshakeIT.java`
- **验收点**
  1. V92 在 dev 库应用成功，`ocpp_transaction.charge_session_id` 可空且索引存在；
  2. 绑定 API 写入 `ocpp_charge_point` 带正确 tenant_id/site_id；跨租户绑定 403；
  3. 同 `(tenant,cp,msgId)` 连续两次 `reserve` 只有一次返回 true，`complete` 后 `findCached` 拿到同一 payload；
  4. 握手 IT：A 租户 key 连 B 租户 cpId → 403，且日志可追溯。

### T03 — 消息核心：端点、分发器与 12 个入站 Handler（P0）

- **依赖**：T01、T02
- **源文件**
  - `backend/src/main/java/com/energy/ocpp/OcppContext.java`
  - `backend/src/main/java/com/energy/ocpp/OcppWebSocketEndpoint.java`
  - `backend/src/main/java/com/energy/ocpp/OcppDispatcher.java`
  - `backend/src/main/java/com/energy/ocpp/handler/`（12 个 Handler）
  - `backend/src/main/java/com/energy/ocpp/OcppMeteringMapper.java`
  - `backend/src/test/java/com/energy/ocpp/OcppDispatcherIT.java`
- **验收点**
  1. 合法 CALL → 正确 CALLRESULT；重复 messageId → 命中缓存且 handler 未二次执行（计数器断言）；
  2. 非法 JSON/超长 messageId/schema 不合规 → 对应 `FormatError`；未知 action → `ProtocolError`；
  3. `CALLRESULT/CALLERROR` 到达能 `registry.complete`；无 pending 时不回帧；
  4. BootNotification SN 不符 → `SecurityError`；Heartbeat 刷新 `device_instance.last_heartbeat`；StatusNotification 落 `ocpp_connector`；MeterValues 落 `device_telemetry`（含 Wh→kWh）；
  5. 每条消息处理结束 `TenantContext` 全清；帧 > max-frame-bytes → FormatError + close(1009)。

### T04 — 远程命令、配置映射与管理 REST（P0）

- **依赖**：T01、T02、T03
- **源文件**
  - `backend/src/main/java/com/energy/ocpp/OcppRemoteCommandService.java`
  - `backend/src/main/java/com/energy/ocpp/OcppVariableService.java`
  - `backend/src/main/java/com/energy/ocpp/OcppCommandController.java`
  - `backend/src/main/java/com/energy/ocpp/OcppAdminController.java`
  - `backend/src/main/java/com/energy/ocpp/OcppBillingBridge.java`
  - `backend/src/main/java/com/energy/evcs/service/ChargeSessionService.java`（改 `scan()` + 新增 `settleFromOcpp`）
  - `backend/src/test/java/com/energy/ocpp/OcppBillingBridgeIT.java`
- **验收点**
  1. 远程启/停完整往返：REST → CALL → 桩 CALLRESULT → future → `Result.success`；桩回 CALLERROR 时映射为失败；超时 10s 内 `pending` 清空；
  2. 离线桩发命令 → 409；非 admin 角色 → 403；跨站点 → 403；
  3. GetVariables/SetVariables 走物模型映射，未知变量返回 `UnknownVariable` 不猜测；
  4. **防双计费**：重复 Ended 帧 + 并发桥接只生成 1 条 `charge_session`；locked 账期不生成新账单；现有 modbus/mqtt 设备回归用例全部通过（`scan()` 改动零影响）。

### T05 — 前端配置页、模拟充电桩与全量回归（P1）

- **依赖**：T01、T02、T03、T04
- **源文件**
  - `frontend/src/api/ocpp.ts`
  - `frontend/src/views/admin/OcppChargers.vue`
  - `frontend/src/router/index.ts`
  - `simulators/ocpp_charger/charger.py` + `requirements.txt` + `README.md`
  - `docs/PROTOCOL-STANDARDS.md`（追加 OCPP 章节）
- **验收点**
  1. 管理端可完成"绑定 → 签发 Key → 发远程启动命令 → 查看事务/回执"闭环；
  2. 模拟器跑通 Boot→Heartbeat→Status→Transaction(Started/Updated/Ended)→MeterValues，`--replay-msg-id` 命中幂等、`--reject-call-error` 走异常路径；
  3. `/d/Soft/apache-maven-3.9.5/bin/mvn -o verify` **RC=0**（单元 + 集成 + 部署门禁全过）；
  4. 前端 `npm run build`（或项目现有命令）通过，无 TS 报错；
  5. dev 库无调试残留数据（清理脚本或手动）。

### 任务依赖图

```mermaid
graph TD
    T01[T01 基础设施/配置/握手鉴权] --> T02[T02 数据层/绑定/幂等]
    T01 --> T03[T03 端点/分发/12 Handler]
    T02 --> T03
    T01 --> T04[T04 远程命令/配置/计费桥接]
    T02 --> T04
    T03 --> T04
    T01 --> T05[T05 前端/模拟器/回归]
    T02 --> T05
    T03 --> T05
    T04 --> T05
```

---

## 11. 依赖包清单

**本期零新增 Maven 依赖**（已在 `pom.xml`）：

- `org.springframework.boot:spring-boot-starter-websocket`（已存在，WebSocket 端点）
- `com.networknt:json-schema-validator:1.5.7`（已存在，draft-06 校验）
- `com.fasterxml.jackson.core:jackson-databind`（Boot 传递依赖，帧解析）
- `com.baomidou:mybatis-plus-spring-boot4-starter:3.5.16`（已存在）
- `cn.dev33:sa-token-spring-boot4-starter:1.45.0`（已存在，管理 API 角色守卫）
- `org.springframework.boot:spring-boot-starter-actuator` / `micrometer-registry-prometheus`（已存在，指标埋点）
- `io.zonky.test:embedded-postgres`（已存在，test scope，IT 用真实 PG）

**模拟器（Python，非 Maven）**：`websockets>=12`（`requirements.txt`，需确认 pip 源可用，见 §13）。

---

## 12. 共享知识 / 跨文件约定（工程师必读）

1. **帧格式**：CALL `[2,id,action,payload]` / CALLRESULT `[3,id,payload]` / CALLERROR `[4,id,code,desc,details]`；messageId ≤36；`OcppMessage` 是唯一出入口，禁止手写 JSON 数组。
2. **时间**：所有 OCPP 时间按 ISO 8601（UTC，`Z` 结尾）收发；入库转 `LocalDateTime`（UTC 口径与现有 `device_telemetry` 一致）；响应 `currentTime` 用 `Instant.now().toString()`。
3. **错误**：管理 API 一律 `Result{code,data,message}`（`code=0` 成功）；OCPP 层用 CALLERROR 五元组，两者不混用。
4. **租户**：任何查 ocpp_* 表的线程都必须有 `TenantContext`，否则行级过滤器 bypass；任何消息处理结束必须 `clear()`。
5. **密钥**：明文 Key 只存在于握手请求头；日志用 `OcppLogSanitizer.maskKey()`；`response_json`、`device_command_log`、异常 message 里禁止出现密钥。
6. **单位**：OCPP 电量默认 Wh，项目 `chargeKwh`/`energy_kwh` 用 kWh；转换 `÷1000 × 10^multiplier`；功率 W 原值（项目 activePower 口径为 W）；SoC % 原值。
7. **metric 名**：必须匹配 `[A-Za-z0-9_.]+` 且 ≤64；显式物模型短码映射优先，内置表回落，未知丢弃计数，禁止猜测。
8. **幂等键**：入站 `(tenant_id, charge_point_id, message_id)`；命令 `messageId=UUID.randomUUID()`（≤36）；计费桥接 `ocpp_transaction.charge_session_id`。
9. **会话亲和**：`OcppSessionRegistry` 只管本实例；远程命令只能由持有连接的实例发。多实例部署需 nginx `ip_hash` 或外部 broker 路由（见 `PROTOCOL-STANDARDS.md`），**本期不实现跨实例命令路由**。
10. **测试命令**：Maven 不在 PATH；用 `/d/Soft/apache-maven-3.9.5/bin/mvn -o ...`（离线）。DB 迁移走 Flyway，新增迁移必须编号 V92 且幂等（`IF NOT EXISTS`）。
11. **禁止事项**：不改 `OcppMessage`/`OcppSchemaValidator`/`OcppSessionRegistry` 已有签名；不自建密钥体系；不把 OCPP 实现成 `ProtocolCodec`；不修改 `ChargeSessionService.finish` 私有逻辑。

---

## 13. 待明确事项（含本期默认假设）

| # | 事项 | 本期默认假设 | 需谁确认 |
|---|---|---|---|
| 1 | chargePointId ↔ 设备绑定流程 | 预注册（管理员先建设备→绑 cpId），禁止 Boot 自动绑定 | 产品/运维：现场是否接受先注册后上电 |
| 2 | `Authorize` 的 IdToken 白名单数据源 | 默认 `accept-all=true` + 审计；false 时用配置项白名单（无专门表） | 产品：是否需要 RFID 绑定表（V93 另做） |
| 3 | `NotifyReport/GetReport/SecurityEvent` 结构化入库 | 只记审计摘要 + hash，不整包入库 | 产品：是否有合规留存要求 |
| 4 | 前端菜单是否后端 `sys_menu` 驱动 | 同时加静态路由；若菜单由 DB 驱动，需按 `admin/products` 行补一条菜单记录 | 前端/平台管理员 |
| 5 | 多实例会话亲和 | 单实例或 nginx `ip_hash`；不实现跨实例命令路由 | 运维：生产部署拓扑 |
| 6 | `charge_session` 是否需要 source/事务号字段 | V92 只在 `ocpp_transaction` 加 `charge_session_id` 反查，不改 `charge_session` 表结构 | DBA/后端：若要审计来源再加列 |
| 7 | Python 模拟器依赖安装 | `websockets>=12` 需 pip 可下载；离线环境可预置 wheel | 工程师/QA |
| 8 | schema 响应校验 | 本期只校验入站 Request；出站 Response 由 handler 按官方 schema 构造（P1 可加 `validateResponse`） | 架构：如一致性要求严格，T03 补 |
| 9 | 账期 locked 时 OCPP Ended 处理 | 事务记 Ended，拒绝入账 + 告警，不自动冲正 | 财务/产品 |

---

**结论**：本设计在完全复用已落地 OCPP 三件套与四表的基础上，给出握手鉴权不泄露密钥、消息分层、12 入站 + 9 远程命令 + 配置映射的诚实支持清单、幂等与租户隔离、以及"scan 排除 ocpp + 事务桥接唯一结算"的防双计费收敛点。任务按 T01→T05 依赖顺序，每项可直接落地并有明确验收点。
