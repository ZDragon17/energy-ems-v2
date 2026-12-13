# OCPP 2.0.1 模拟充电桩

用于在没有真实充电桩的情况下联调 CSMS 入站链路与远程命令全链路：握手鉴权 →
BootNotification → Heartbeat → StatusNotification → 等待远程启动 → MeterValues →
TransactionEvent(Started/Updated/Ended)。

## 准备条件

1. 后端已启动，Flyway 已应用 `V91__ocpp_csms.sql` 与 `V92__ocpp_billing_bridge.sql`。
2. 先建 `protocol=ocpp` 的设备，再在「管理 → 充电桩(OCPP)」把设备绑定到桩编号（如 `CP-SIM-001`），并签发设备密钥。
3. 密钥明文只在签发弹窗出现一次，请当场复制；服务端只保存哈希。
4. Python 3.10+；依赖 `websockets>=12`。

## 安装与自检

```bash
cd simulators/ocpp_charger
pip install -r requirements.txt
python charger.py --self-test
```

`--self-test` 只做本地帧构造校验（CALL/CALLRESULT/CALLERROR、时间格式、messageId 长度边界），
不连接后端，也不依赖 `websockets` 是否安装成功。

## 联调运行

```bash
python charger.py --url ws://127.0.0.1:8081/ocpp/CP-SIM-001 \
    --api-key ak_xxxxxxxx --cp-id CP-SIM-001 --sn CP-SIM-001 --iterations 3
```

- 密钥通过 `Sec-WebSocket-Protocol: ocpp2.0.1, ak_xxxxxxxx` 传递，响应只协商 `ocpp2.0.1`。
  客户端统一使用 `websockets.connect(..., subprotocols=["ocpp2.0.1", api_key])`，由库负责协商与 101 校验；
  不要手工设置该请求头（会导致 `NegotiationError: no subprotocols supported`）。`subprotocols` 在 websockets 12/13+/17 均支持。
- 启动后等待服务端下发 `RequestStartTransaction` 最多 15 秒（`--wait-start` 可调整）；
  超时则本地自启事务，仍跑完 Started/Updated/Ended 全流程。
- MeterValues 每轮上报 `Energy.Active.Import.Register`（Wh）、`Power.Active.Import`（W）、`SoC`（%），
  服务端换算后写入 `device_telemetry`。
- `--iterations` 控制循环轮数，`--interval` 控制每轮间隔秒数。

### 异常路径验证

```bash
# 服务端下发的第一个 CALL 回 CALLERROR，验证 pending future 异常完成 → REST 502
python charger.py --url ws://127.0.0.1:8081/ocpp/CP-SIM-001 --api-key ak_xxxxxxxx \
    --reject-call-error --wait-start 5

# BootNotification 与 Ended 复用同一 messageId，验证回执命中缓存、不重复入账
python charger.py --url ws://127.0.0.1:8081/ocpp/CP-SIM-001 --api-key ak_xxxxxxxx \
    --replay-msg-id --iterations 2
```

重放验证结果判读：后端日志出现 `event=ocpp.call.replayed` 或回执查询中同一 `messageId` 只有一条记录；
`ocpp_transaction` 不新增第二条记录，`charge_session_id` 只回填一次。

## 常见问题

- **握手 401**：密钥无效/过期，或请求头未带 `ak_` 项。检查密钥是否与当前绑定设备匹配。
- **握手 403**：桩未预注册，或密钥的 deviceId 与绑定行不一致。先在管理页完成绑定。
- **握手 400**：请求缺少 `ocpp2.0.1` 子协议项。确认参数顺序与逗号分隔写法。
- **命令超时**：REST 返回 504；检查桩是否已连接、是否被 `--reject-call-error` 注入错误。
- **多实例部署**：会话只在本实例注册表内，需 nginx `ip_hash` 保证同一桩总是打到持有连接的实例；
  本期不实现跨实例命令路由。
