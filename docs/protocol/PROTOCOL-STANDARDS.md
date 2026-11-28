# 设备接入协议标准与协会规范对照

> 调研日期：2026-11-25。目的：为 EMS 设备接入找"协会维护、国际通用"的规范来源，
> 替代零散博客点位表，并核对项目现有实现与规范的差距。

## 1. 协会与规范体系

| 组织 | 性质 | 规范 | 版本 | 官方地址 |
|---|---|---|---|---|
| Modbus Organization | 非营利协会，2004 年从 Schneider 接过协议所有权 | Modbus Application Protocol Specification | V1.1b3（2012-04-26） | https://www.modbus.org/file/secure/modbusprotocolspecification.pdf |
| Modbus Organization | 同上 | Modbus Messaging Implementation Guide（TCP/IP） | V1.0b（2006-10-24） | https://www.modbus.org/file/secure/messagingimplementationguide.pdf |
| Modbus Organization | 同上 | Modbus Serial Line Protocol and Implementation Guide | V1.02（新实现用这个；1996 版仅 legacy） | https://www.modbus.org/file/secure/modbusoverserial.pdf |
| Modbus Organization | 同上 | Modbus Security Protocol（TLS + X.509，端口 802） | — | https://www.modbus.org/file/secure/modbussecurityprotocol.pdf |
| SunSpec Alliance | 非营利协会，DER/光伏互操作 | SunSpec Device Information Model Specification | V1-4 | https://sunspec.org/wp-content/uploads/2009/03/SunSpec-Device-Information-Model-Specificiation-V1-4.pdf |
| SunSpec Alliance | 同上 | Information Model Reference（全量点位 Excel） | 20240701 | https://sunspec.org/wp-content/uploads/2009/03/SunSpec_Information_Model_Reference_20240701_-1.xlsx |
| SunSpec Alliance | 同上 | 模型定义仓库（SMDX + JSON，机器可读） | master | https://github.com/sunspec/models |
| SunSpec Alliance | 同上 | Modbus 一致性测试规程 | V1-4 | https://sunspec.org/wp-content/uploads/2009/03/SunSpec-Modbus-Conformance-Test-Procedures-v1-4.pdf |
| Open Charge Alliance | 非营利协会，OCPP 维护方 | OCPP 2.0.1 ed3 → IEC 63584（2024） | 2.0.1 ed3 | https://openchargealliance.org/ |
| Open Charge Alliance | 同上 | OCPP 2.1 → IEC 63584-210:2025 | 2.1 Ed1 | https://openchargealliance.org/ |

OCPP 的演变路径值得参考：协会先维护开放规范，成熟后被 IEC 接纳为国际标准。
Modbus 也是协会接手后免费开放规范、无授权费。选协议时应优先选这类有协会、
有版本、有一致性测试的来源，而不是厂商博客里的单点位表。

## 2. 规范关键规则（来自规范正文，不是二手解读）

### Modbus Application Protocol Specification V1.1b3

- **§4.2 Data Encoding**：大端。16 位 `0x1234` 先发 `0x12` 再发 `0x34`。
- **§4.3 Data Model**：四类表（离散输入/线圈/输入寄存器/保持寄存器），每类协议允许
  65536 个元素；逻辑引用号是无符号整数，**从 0 开始**。
- **§4.4 Addressing Model**：数据模型元素编号 1..n，PDU 里地址是 **X-1**。
  这就是 `4xxxx` 显示编号与线上地址的减 1 来源。
- **§6.3 FC03 Read Holding Registers**：响应 `[FC=0x03][Byte Count=2N][N×2 字节寄存器值]`；
  每寄存器高字节在前；单次数量 1..125（`0x7D`）。
- **§7 Exception Responses**：异常响应功能码 = 原功能码 `| 0x80`，数据字段为异常码
  （01 非法功能、02 非法数据地址、03 非法数据值、04 设备故障等）。

### Modbus Messaging on TCP/IP Implementation Guide V1.0b

- **§3.1.3 MBAP Header**：7 字节 = Transaction ID(2) + Protocol ID(2, 必须为 0)
  + Length(2, 后续字节数，含 Unit ID) + Unit ID(1)，全部大端。
- Unit ID 用于经网关路由到串行从站；直连 TCP 设备推荐 `0xFF`。
- 所有 Modbus/TCP ADU 经注册端口 **502** 传送。

### SunSpec Information Model（光伏/储能领域，跨厂商）

- 设备定义 = **Common Model(ID=1) + 一个或多个标准/厂商模型 + End Model(ID=0xFFFF)**；
  每个模型有 2 寄存器头 `[ID][L]`，L 是不含头的寄存器数。
- 客户端读到不认识的 ID 时按 L 跳过，实现前向兼容；模型可链式拼接。
- 工程值 = 原始值 × 10^(scale factor)，**scale factor 本身是一个 `sunssf` 类型寄存器**，
  运行时读取，不是写死在点位表里的常数。
- 官方 `json/model_*.json` 是机器可读的权威定义（`points[].sf` 指向 scale factor 字段名）。
  本项目从仓库直接取到：Model 1 Common、Model 101 单相逆变器、Model 203 三相电表。
- SunSpec 文档用 `4x40001` 这类显示编号；按 Modbus §4.4，线上 PDU 地址应为 X-1。
  现场仍需 test poll 确认设备实际起始地址（不同固件有 0 / 40000 / 40001 三种写法）。

## 3. 项目现状对照

| 规则 | 项目实现 | 结论 |
|---|---|---|
| 大端编码 | `ModbusRtuCodec` / `HuaweiSun2000Codec` 均 `BIG_ENDIAN`；模拟器 MBAP `>HHHB` | 符合 |
| CRC-16（0xA001） | 两个 codec 都校验，失败即拒绝 | 符合 |
| `4xxxx` → PDU 减 1 | `ModbusRtuCodec.toPduAddress()` | 符合（写路径） |
| FC03 响应布局 | 按 `[FC][byteCount][values]` 解析 | 符合 |
| MBAP 7 字节 / port 502 | Python Modbus TCP 从站按规范实现 | 符合（模拟器侧） |
| 异常响应 `FC|0x80` | 网关侧识别 0x83 异常；**Java codec 未解析**，会误报"不支持的功能码 0x83" | **差距** |
| 按绝对地址连续块取字 | 新增的 `HuaweiSun2000Codec` 按 `frameStart + 绝对偏移` 取字 | 符合（仅华为协议） |
| 通用 codec 的帧内布局 | 仍是"每指标固定 2 寄存器紧凑排列"，非规范做法；已由真实帧测试证实会错读 | **已知限制**，靠专用 codec 隔离 |
| RTU 帧无起始地址 | topic 第四段显式带 `{start}`，缺失 fail-closed | 已收口 |
| SunSpec 动态 scale factor | `thing_register_map` 只有静态 `scale` 列，无法表达 `sunssf` 运行时换算 | **差距** |
| SunSpec 模型自发现 / 跳过未知模型 | 完全没有；产品映射是静态表 | **差距** |
| Modbus Security（TLS/X.509/802） | 未涉及 | 未覆盖 |

## 4. 建议路线

如果目标是"国际通用、跨厂商可认证"，SunSpec 比华为私有寄存器图更合适：
标准模型、有认证体系、点位不随固件漂移。落地有两种方案：

- **方案 A（轻量）**：不扩展数据库，在采集网关侧按 SunSpec JSON 定义解析模型链和
  `sunssf`，把工程值直接上报项目 HTTP 入口。项目后端看到的仍是普通遥测，零改动。
  适合先验证链路和数值正确性。
- **方案 B（完整）**：新增 `sunspec_model_map`（产品 → 模型 ID/起始地址/SF 地址），
  后端新增 `SunSpecCodec` 按 `[ID][L]` 遍历模型、按 SF 寄存器换算。
  支持自发现与未知模型跳过，但涉及迁移和前端配置页，工作量明显更大。

建议先做方案 A 的模拟接入（真实 Modbus 帧 + 模型链 + 动态 SF），验证通过后再决定是否上方案 B。

## 5. 本次下载的资料（本地缓存）

`/tmp/ems-standards/`（Windows 路径 `D:\Temp\ems-standards`）：
- `modbus-app-v1.1b3.pdf` / `modbus-app.txt`（提取正文）
- `modbus-tcp-guide.pdf` / `modbus-tcp.txt`
- `sunspec-json/model_{1,101,102,103,203}.json`（官方机器可读模型定义）

SunSpec 官网 PDF 直链有 Cloudflare 挑战，规范正文以 GitHub 官方仓库的 JSON 模型定义为准。

## 6. 方案 A 实现与验证（2026-11-25，已完成）

落地路径：`simulators/sunspec/`，纯标准库，后端零改动。

| 文件 | 职责 |
|---|---|
| `models/model_{1,101,103,203}.json` | 从官方仓库直接下载的机器可读模型定义（不在代码里手写点位） |
| `sunspec_models.py` | 加载 JSON、计算点位偏移、类型解码、`[ID][L]` 模型链遍历、动态 `sunssf` 换算 |
| `modbus_slave.py` | 按官方模型构建寄存器链的 Modbus TCP 从站；支持 FC06 改 SF、故障注入、可选未知厂商模型 |
| `gateway.py` | 分块 FC03 读取（规范上限 125 寄存器/次）、模型自发现、跳过未知 ID、工程值换算、HTTP 上报、`--self-test` |

关键实现点：
- **动态 SF**：原始值不变，仅改 `W_SF` 寄存器 0 → -1，工程值 `8560 W → 856.0 W`，证明不是写死倍率。
- **模型链**：`Common(1,L=66) → Inverter(103,L=50) → [Vendor(65001,L=2)] → Meter(203,L=105) → End(0xFFFF,L=0)`；
  读到未知 ID 按 L 跳过，L 与官方定义不符直接拒绝。
- **异常响应**：从站按规范 §7 返回 `FC|0x80 + code`；网关显式识别，不再当作普通帧。
- **单位换算**：逆变器 `WH` 的 SF 结果 Wh → kWh（同时修正显示单位标签）。

实测（内置从站 + 真实 Modbus TCP + 项目 HTTP 入口）：
- `--self-test` 两种布局（有/无未知模型）全过：模型链、动态 SF、故障注入 `St=6/W=0/gridPower=-320`。
- 真实上报：3 轮 × 7 metric = **21 帧全部 HTTP 200**；落库核对 21 帧 / 7 metric，
  `gridFrequency=50.02`、`innerTemp=36.0`、`dcPower=8580`、`totalYield=18436 kWh`、`gridPower=8264`。
- 动态 SF 真实落库：`activePower` 依次为 `8560 → 856 → 856`，与寄存器变更一致。
- 调试数据已清理（dev 库回到 15 设备 / 4 产品 / 0 残留帧）。

复现命令：
```bash
cd simulators/sunspec
python gateway.py --embedded --self-test --vendor-model
python gateway.py --embedded --sn SUNSPEC-SIM-001 --api-key <key> \
    --api-url http://127.0.0.1:8081 --iterations 3 --sf-probe-at 2
```

限制：仍是网关侧解析（方案 A），后端 `thing_register_map` 无法表达 `sunssf`、也不做模型自发现；
多设备/多从站轮询、断线重连、SunSpec Security（TLS）未覆盖。

## 7. 方案 B 实现与验证（2026-11-25，已完成）

后端原生支持：直接吃设备/网关上报的 Modbus RTU FC03 二进制帧，自己遍历模型链、
读运行时 `sunssf` 换算工程值。**设备 `protocol` 填 `sunspec` 即可，网关无需预换算。**

新增文件：

| 文件 | 职责 |
|---|---|
| `backend/.../iot/protocol/SunSpecCodec.java` | `@Component` 实现 `ProtocolCodec`；FC03+CRC 校验、`[ID][L]` 模型链自发现、未知模型按 L 跳过、动态 SF 换算、fail-closed、下行显式拒绝 |
| `backend/.../iot/protocol/SunSpecModelCatalog.java` | 启动时从 classpath 加载官方 JSON（1/101/103/203），不在 Java 手写点位 |
| `backend/src/main/resources/sunspec/models/*.json` | 官方仓库机器可读模型定义（与方案 A 同一份） |
| `backend/.../thingmodel/SunSpecPointMap.java` + `mapper/` + `SunSpecPointMapCache.java` + `SunSpecPointMapService.java` | 产品 → (模型ID, 点位) → metric + 量纲倍率的可配置映射，TTL 5 分钟 + 集群失效 |
| `backend/src/main/resources/db/migration/V89__sunspec_point_map.sql` | 新表，租户共享目录，唯一约束 `(product_id, model_id, point_name)` |
| `backend/src/test/.../SunSpecCodecTest.java` + `SunSpecSpiIT.java` | 真实 RTU 帧单测 9 例 + SPI 注册/MQTT 入站落库 IT |

修改：`ClusterSignals.Cache` 加 `SUNSPEC_POINT_MAP`；`TenantRowFilterInterceptor.SHARED_CATALOG`
加 `sunspec_point_map`；`ThingModelController` 加 `POST/GET /api/devices/products/{productId}/sunspec-map`。

设计要点：
- **未配置映射时回落内置默认**（与方案 A 网关一致）；显式配置存在时只解码配置中的点位
- **fail-closed**：缺 `frameStart`、CRC 坏、异常响应 `FC|0x80`、L 与官方定义不符、
  SF 越界、点位不存在——一律拒绝，不猜测
- **兼容**：`ProtocolRegistry` 自动收集（现 5 个 codec），旧 3 段 topic 与旧协议零回归

验证：
- 单测 9/9：官方链解析（6 点位全对）、动态 SF（原始值不变 8560→856）、未知模型跳过、
  缺起始地址/坏 CRC/L 不符/SF 越界/异常响应拒绝、配置映射覆盖
- IT：`V89` 迁移应用、`ProtocolRegistry` 注册 `sunspec`、4 段 topic 入站 → 落库
  （`activePower=8560`、`totalYield=18436 kWh`）
- 全量 `mvn -o verify` **RC=0 / BUILD SUCCESS**：单元 538/538（skip1）、集成 322/322（skip2）；
  部署门禁 29/29（新增 V89 + SunSpecCodec 防回退检查）

限制：
- FC03 响应最多 125 寄存器（规范 §6.3）；当前验证链为 Common(68)+Inverter(52)+End(2)=122。
  Meter 203 定义已内置，但含完整电表的大链需网关分块后合并上报，当前 codec 只接受单帧——
  这是下一步多帧合并扩展点。
- 下行编码仍显式拒绝（可写寄存器语义未确认）。
- 前端未加 SunSpec 配置页，目前通过管理 API 配置映射。

## 8. OCPP 2.0.1 接入（2026-11-25，已完成）

### 8.1 传输与握手鉴权

- 端点：`ws(s)://<host>/ocpp/{chargePointId}`，WebSocket 子协议只协商 `ocpp2.0.1`。
- Compose 与 K8s 的 Web 网关转发 `/ocpp/` WebSocket。生产在入口配置受信证书和 WSS，并从设备侧检验握手、心跳和重连。
- 设备密钥通过握手请求头 `Sec-WebSocket-Protocol: ocpp2.0.1, ak_xxxxxxxx` 传递；
  服务端筛出 `ak_` 项交给 `DeviceApiKeyService.verify`，日志只留 `ak_****后4位`。
- 状态码：缺子协议 400、无效/过期密钥或多密钥 401（带 `WWW-Authenticate`）、
  未预注册或 Key 与绑定设备不匹配 403；`X-Ocpp-Reason` 给出固定原因码。
- 桩与设备是**预注册绑定**关系：管理员先建 `protocol=ocpp` 设备并绑定桩编号，
  禁止第一个 BootNotification 自动建绑定。握手期从 DB 快照恢复租户与站点上下文，
  失败路径与每条消息结束都 `TenantContext.clear()`。
- 帧上限 `energy.ocpp.max-frame-bytes`（默认 65536）：超限回 CALLERROR(FormatError) 并 close(1009)；
  帧格式与字段由基线 `OcppMessage` + 128 个 OCA 官方 schema 前置校验，不在 Java 手写字段规则。

### 8.2 Action 支持矩阵

| 方向 | Action | 级别 | 说明 |
|---|---|---|---|
| 入站 | BootNotification / Heartbeat / StatusNotification / MeterValues / TransactionEvent | ✅ | 落库、幂等、官方 schema 应答完整实现 |
| 入站 | Authorize / DataTransfer / SecurityEventNotification / FirmwareStatusNotification / LogStatusNotification / NotifyReport / GetReport | 🟡 | 合法应答 + 审计摘要/hash；深度业务待扩展，不假装支持 |
| 出站 | RequestStartTransaction / RequestStopTransaction / ChangeAvailability / Reset / UnlockConnector / TriggerMessage / ClearCache | ✅ | 10s 超时（可配）、CALLERROR 映射为 REST 502 |
| 出站 | GetVariables / SetVariables | ✅ | 物模型短码优先 + 内置标准变量回落，未知变量回 `UnknownVariable` |
| 任意 | 未注册 Action | ⛔ | CALLERROR(ProtocolError)，不静默 ACK |

`TriggerMessage.requestedMessage` 白名单：`BootNotification / Heartbeat / StatusNotification / MeterValues`；
`Reset / ClearCache / UnlockConnector` 为高危操作，REST 强制 admin 角色 + 审计，前端二次确认。

### 8.3 幂等、计费边界与租户隔离

- 入站幂等键 `(tenant_id, charge_point_id, message_id)`：先 `reserve`（`ON CONFLICT DO NOTHING`），
  冲突方轮询缓存最多 3×100ms，拿不到回 InternalError，绝不执行第二次副作用；
  缓存内容是响应 payload，默认保留 7 天。
- 出站命令 `messageId=UUID.randomUUID()`，由 `OcppSessionRegistry` 的 pending Future 配对，
  成功/失败/超时都在 finally 清理；CALLERROR 由 `registry.complete` 异常完成。
- **防双计费唯一收敛点**：`ChargeSessionService.scan()` 已排除 `protocol='ocpp'` 设备，
  OCPP 桩的会话以 `ocpp_transaction` 为权威；Ended 只经 `OcppBillingBridge.settle()` 入账，
  内部先查账期锁（locked 只记告警不入账），再对事务行 `SELECT … FOR UPDATE`，
  以 V92 新增的 `charge_session_id` 做应用层幂等，V94 再以 `charge_session.ocpp_transaction_id`
  唯一部分索引做数据库兜底；`OcppBillingCompensationJob` 重放 Ended 未入账事务，补偿上限 5 次。缺日初读数或表码倒退时 fail-closed。最终复用 `pricingAt()` 计价口径写一条
  `charge_session(finished)`，与既有账单/收益报表共用，不是两套计费。
- MeterValues 照常写遥测供实时状态与能耗看板使用，但不作为 OCPP 桩的结算输入。
- 管理 API 统一 `Result{code,data,message}`，管理/命令控制器已收敛为 `@SaCheckRole("SUPER_ADMIN")`；
  回执查询只返回响应摘要 hash，密钥明文只在签发/轮换时一次性展示。

### 8.4 已知限制

- `OcppSessionRegistry` 只维护**本实例**会话：多实例部署必须靠 nginx `ip_hash` 或外部 broker
  把同一桩的请求路由到持有连接的实例；**本期不实现跨实例命令路由**，离线桩发命令回 409。
- 本期只做入站 Request 的 schema 校验；出站 Response 由 Handler 按官方 schema 构造，
  `validateResponse` 留作后续增强。
- 审计型 Action（Authorize/DataTransfer/SecurityEvent/NotifyReport/GetReport 等）只保留摘要与 hash，
  结构化入库需产品侧确认留存要求后再排期。

### 8.5 前端菜单接线说明

静态路由已加 `admin/ocpp`；V94 已把该路径登记到 `ModuleCatalog` admin 模块，`/admin/ocpp` 页面与 OCPP 管理/命令 API 均仅 `SUPER_ADMIN` 可达。
V93 已补 `sys_menu` C 节点并绑定 `SUPER_ADMIN`；V94 再把路径登记到 ModuleCatalog，菜单树、路由守卫与 API 角色门一致。


### 8.6 V94 实施收敛（2026-11-28）

- 防双计费：charge_session.ocpp_transaction_id 与 tenant_id 组成唯一部分索引；应用层事务、行锁、回执幂等之外，数据库再兜底同一 OCPP 事务只能生成一条结算会话。
- 补偿：OcppBillingCompensationJob 扫描 Ended 且未入账的事务，按租户上下文重放唯一入账出口；billing_attempts 达到 5 后退出自动扫描，需人工核对账期或站点数据。
- 计量完整性：缺少日初读数或结束读数低于日初时，不入账并保留事务供人工核对；不允许把结束累计表码误算为本次电量。
- 回执治理：OcppReceiptPurgeJob 按配置清理过期回执，失败占位会被释放，桩可用同一 messageId 重试。
- 权限：OCPP 管理/命令 API 只允许 SUPER_ADMIN；前端 /admin/ocpp 仍在平台面，模块目录与菜单种子已收敛。
