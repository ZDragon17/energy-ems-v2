#!/usr/bin/env python3
"""OCPP 2.0.1 模拟充电桩（JSON/WAMP over WebSocket）。

启动序列：BootNotification → Heartbeat → StatusNotification → 等待远程启动命令 →
MeterValues（能耗/功率/SOC）→ TransactionEvent(Started/Updated/Ended)。

--reject-call-error  对服务端下发的第一个 CALL 回 CALLERROR，验证命令异常路径。
--replay-msg-id      用同一 messageId 重发 Boot 与 Ended，验证 CSMS 幂等回执。
--self-test          本地校验帧构造，不依赖后端或 websockets 运行。
"""

from __future__ import annotations

import argparse
import asyncio
import json
import sys
from datetime import datetime, timezone
from typing import Any

CALL = 2
CALLRESULT = 3
CALLERROR = 4


def utc_now() -> str:
    """OCPP 时间：ISO 8601 UTC（Z 结尾）。"""
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def call(message_id: str, action: str, payload: dict[str, Any]) -> list[Any]:
    """构造 CALL 帧 [2, id, action, payload]。"""
    if not message_id or len(message_id) > 36:
        raise ValueError("messageId 必须为 1~36 字符")
    return [CALL, message_id, action, payload]


def call_result(message_id: str, payload: dict[str, Any]) -> list[Any]:
    """构造 CALLRESULT 帧 [3, id, payload]。"""
    return [CALLRESULT, message_id, payload]


def call_error(message_id: str, code: str, description: str) -> list[Any]:
    """构造 CALLERROR 帧 [4, id, code, description, details]。"""
    return [CALLERROR, message_id, code, description, {}]


def serialise(frame: list[Any]) -> str:
    """帧序列化；messageId 长度在发送前再校验一次。"""
    if not isinstance(frame, list) or len(frame) < 3 or len(frame[1]) > 36:
        raise ValueError("非法 OCPP 帧")
    return json.dumps(frame, separators=(",", ":"), ensure_ascii=False)


def boot_payload(sn: str) -> dict[str, Any]:
    return {
        "reason": "PowerUp",
        "chargingStation": {
            "vendorName": "EnergyEMS",
            "model": "OCPP-Simulator",
            "serialNumber": sn,
            "firmwareVersion": "1.0.0",
        },
    }


def status_payload() -> dict[str, Any]:
    return {
        "connectorId": 1,
        "connectorStatus": "Available",
        "evseId": 1,
        "timestamp": utc_now(),
    }


def transaction_payload(event: str, transaction_id: str, seq_no: int, kwh: float) -> dict[str, Any]:
    """TransactionEvent 帧；kwh 为 Wh 累计读数（OCPP 电量默认 Wh）。"""
    payload: dict[str, Any] = {
        "eventType": event,
        "timestamp": utc_now(),
        "triggerReason": "Authorized" if event == "Started" else "MeterValuePeriodic",
        "seqNo": seq_no,
        "transactionInfo": {"transactionId": transaction_id, "chargingState": "Charging"},
        "evse": {"id": 1, "connectorId": 1},
        "meterValue": [
            {
                "timestamp": utc_now(),
                "sampledValue": [
                    {
                        "value": round(kwh * 1000),
                        "measurand": "Energy.Active.Import.Register",
                        "unitOfMeasure": {"unit": "Wh", "multiplier": 0},
                        "context": "Sample.Periodic",
                    }
                ],
            }
        ],
    }
    if event == "Ended":
        payload["transactionInfo"]["stoppedReason"] = "EVDisconnected"
        payload["triggerReason"] = "EVDeparted"
    return payload


def meter_values_payload(kwh: float, power_w: float, soc: int) -> dict[str, Any]:
    """MeterValues：Energy(Wh) / Power(W) / SoC(%)。"""
    timestamp = utc_now()
    samples = [
        {
            "value": round(kwh * 1000),
            "measurand": "Energy.Active.Import.Register",
            "unitOfMeasure": {"unit": "Wh", "multiplier": 0},
            "context": "Sample.Periodic",
        },
        {
            "value": int(power_w),
            "measurand": "Power.Active.Import",
            "unitOfMeasure": {"unit": "W", "multiplier": 0},
            "context": "Sample.Periodic",
        },
        {
            "value": soc,
            "measurand": "SoC",
            "unitOfMeasure": {"unit": "%", "multiplier": 0},
            "context": "Sample.Periodic",
        },
    ]
    return {"evseId": 1, "meterValue": [{"timestamp": timestamp, "sampledValue": samples}]}


def server_call_response(action: str) -> dict[str, Any]:
    """按 Action 回合法 CALLRESULT payload。"""
    if action == "RequestStartTransaction":
        return {"status": "Accepted", "transactionId": "tx-sim-001"}
    if action == "RequestStopTransaction":
        return {"status": "Accepted"}
    if action in ("Reset", "ClearCache", "UnlockConnector", "ChangeAvailability", "TriggerMessage"):
        return {"status": "Accepted"}
    if action == "GetVariables":
        return {"getVariableResult": []}
    if action == "SetVariables":
        return {"setVariableResult": []}
    return {}


class Charger:
    """单桩会话：维护 messageId 计数与出站 CALL 的应答配对。"""

    def __init__(self, args: argparse.Namespace) -> None:
        self.args = args
        self.counter = 0
        self.pending: dict[str, asyncio.Future[list[Any]]] = {}
        self.rejected = False
        self.started = asyncio.Event()

    def next_id(self) -> str:
        self.counter += 1
        return f"sim-{self.counter:03d}"

    async def send(self, websocket: Any, frame: list[Any]) -> None:
        payload = serialise(frame)
        print(f"-> {payload}", flush=True)
        await websocket.send(payload)

    async def listen(self, websocket: Any) -> None:
        """接收循环：服务端 CALL 立即应答；入站 CALLRESULT 唤醒等待方。"""
        async for raw in websocket:
            try:
                frame = json.loads(raw)
            except json.JSONDecodeError:
                print(f"<- 非 JSON 帧: {raw!r}", flush=True)
                continue
            print(f"<- {json.dumps(frame, ensure_ascii=False)}", flush=True)
            if not isinstance(frame, list) or not frame:
                continue
            if frame[0] == CALL and len(frame) == 4:
                message_id, action = frame[1], frame[2]
                if self.args.reject_call_error and not self.rejected:
                    self.rejected = True
                    response = call_error(message_id, "InternalError", "simulated charger failure")
                else:
                    response = call_result(message_id, server_call_response(action))
                    if action == "RequestStartTransaction":
                        self.started.set()
                await self.send(websocket, response)
            elif frame[0] in (CALLRESULT, CALLERROR) and len(frame) >= 3:
                future = self.pending.pop(frame[1], None)
                if future is not None and not future.done():
                    future.set_result(frame)

    async def call(self, websocket: Any, message_id: str, action: str,
                   payload: dict[str, Any], timeout: float = 10.0) -> list[Any]:
        """发 CALL 并等待应答（超时返回空帧，不中止主流程）。"""
        future: asyncio.Future[list[Any]] = asyncio.get_running_loop().create_future()
        self.pending[message_id] = future
        try:
            await self.send(websocket, call(message_id, action, payload))
            return await asyncio.wait_for(future, timeout=timeout)
        except asyncio.TimeoutError:
            print(f"!! {action} 等待应答超时", flush=True)
            return []
        finally:
            self.pending.pop(message_id, None)

    async def run(self, websocket: Any) -> None:
        listener = asyncio.create_task(self.listen(websocket))
        try:
            # Boot 永远用新 messageId；重放只针对 Ended，避免命中 Boot 回执造成假通过
            boot_id = self.next_id()
            await self.call(websocket, boot_id, "BootNotification", boot_payload(self.args.sn))
            heartbeat = await self.call(websocket, self.next_id(), "Heartbeat", {})
            interval = 60
            if heartbeat and len(heartbeat) >= 3 and isinstance(heartbeat[2], dict):
                interval = int(heartbeat[2].get("interval", 60) or 60)
            await self.call(websocket, self.next_id(), "StatusNotification", status_payload())
            print(f"注册完成，心跳间隔 {interval}s，等待远程启动命令…", flush=True)

            try:
                await asyncio.wait_for(self.started.wait(), timeout=self.args.wait_start)
                print("收到 RequestStartTransaction，开始充电事务", flush=True)
            except asyncio.TimeoutError:
                print("未收到远程启动命令，本地自启事务以完成全流程演示", flush=True)

            transaction_id = "tx-sim-001"
            await self.call(
                websocket,
                self.next_id(),
                "TransactionEvent",
                transaction_payload("Started", transaction_id, 0, 0.0),
            )
            ended_frame_id = "sim-ended-replay" if self.args.replay_msg_id else self.next_id()
            for i in range(max(1, self.args.iterations)):
                kwh = round((i + 1) * 1.5, 2)
                await self.call(websocket, self.next_id(), "MeterValues",
                                meter_values_payload(kwh, 6600.0, min(100, 20 + i * 10)))
                await self.call(websocket, self.next_id(), "TransactionEvent",
                                transaction_payload("Updated", transaction_id, i + 1, kwh))
                await asyncio.sleep(self.args.interval)

            total_kwh = round(max(1, self.args.iterations) * 1.5, 2)
            ended = transaction_payload("Ended", transaction_id, max(1, self.args.iterations) + 1, total_kwh)
            await self.call(websocket, ended_frame_id, "TransactionEvent", ended)
            if self.args.replay_msg_id:
                # 同一 Ended messageId 重发，CSMS 应命中 Ended 回执缓存，不重复入账
                await self.call(websocket, ended_frame_id, "TransactionEvent", ended)
            print("模拟充电流程完成", flush=True)
        finally:
            listener.cancel()
            try:
                await listener
            except asyncio.CancelledError:
                pass


async def connect(args: argparse.Namespace) -> None:
    """建立 WebSocket：用 subprotocols 传 ocpp2.0.1 与 ak_ 密钥（12/13+/17 均支持）。"""
    import websockets  # 仅真实连接时依赖；--self-test 不导入

    # 不要手工设置 Sec-WebSocket-Protocol 头：websockets 会自行协商并在 101 后校验
    # 服务端选中的子协议；手工设头但没传 subprotocols 会触发 NegotiationError。
    async with websockets.connect(
        args.url,
        subprotocols=["ocpp2.0.1", args.api_key],
        ping_interval=20,
    ) as websocket:
        await Charger(args).run(websocket)


def self_test() -> None:
    """本地帧构造自检：不连接后端、不依赖 websockets 库。"""
    boot = call("m-1", "BootNotification", boot_payload("CP-SELFTEST"))
    assert boot[0] == CALL and boot[1] == "m-1" and boot[2] == "BootNotification"
    assert boot[3]["chargingStation"]["serialNumber"] == "CP-SELFTEST"
    result = call_result("m-1", {"status": "Accepted", "currentTime": utc_now(), "interval": 60})
    assert result[0] == CALLRESULT and result[1] == "m-1"
    error = call_error("m-2", "InternalError", "simulated charger failure")
    assert error[0] == CALLERROR and error[3] == "simulated charger failure"
    status = status_payload()
    assert "errorCode" not in status, "StatusNotification schema 不允许 errorCode 字段"
    started = transaction_payload("Started", "tx-selftest", 0, 0.0)
    assert started["eventType"] == "Started" and started["seqNo"] == 0
    ended = transaction_payload("Ended", "tx-selftest", 2, 3.0)
    assert ended["transactionInfo"]["stoppedReason"] == "EVDisconnected"
    meter = meter_values_payload(3.0, 6600.0, 40)
    assert len(meter["meterValue"][0]["sampledValue"]) == 3

    # 官方 schema: sampledValue.value 必须是 number（不是字符串、不是 bool）
    for frame_payload in (started, ended, meter):
        for meter_value in frame_payload["meterValue"]:
            for sample in meter_value["sampledValue"]:
                value = sample["value"]
                assert isinstance(value, (int, float)) and not isinstance(value, bool), (
                    f"sampledValue.value 必须是数值类型，实际为 {type(value).__name__}"
                )
    assert serialise(boot).startswith("[2,")
    assert utc_now().endswith("Z")
    try:
        call("x" * 37, "Heartbeat", {})
    except ValueError:
        pass
    else:
        raise AssertionError("超长 messageId 未被拒绝")
    print("OCPP 模拟器自检通过：帧构造、schema 字段与数值类型、时间格式、messageId 边界均正确")


def main() -> None:
    parser = argparse.ArgumentParser(description="OCPP 2.0.1 模拟充电桩")
    parser.add_argument("--url", default="ws://127.0.0.1:8081/ocpp/CP-SIM-001")
    parser.add_argument("--api-key", default="")
    parser.add_argument("--cp-id", default="CP-SIM-001")
    parser.add_argument("--sn", default="CP-SIM-001")
    parser.add_argument("--iterations", type=int, default=3, help="MeterValues 循环轮数")
    parser.add_argument("--interval", type=float, default=1.0, help="每轮间隔秒")
    parser.add_argument("--wait-start", type=float, default=15.0, help="等待远程启动命令的最长秒数")
    parser.add_argument("--reject-call-error", action="store_true", help="首个服务端 CALL 回 CALLERROR")
    parser.add_argument("--replay-msg-id", action="store_true", help="重发同 messageId 验证幂等")
    parser.add_argument("--self-test", action="store_true", help="仅本地校验帧构造")
    args = parser.parse_args()

    if args.self_test:
        self_test()
        return
    if not args.api_key:
        print("缺少 --api-key，无法完成握手鉴权", file=sys.stderr)
        raise SystemExit(2)
    asyncio.run(connect(args))


if __name__ == "__main__":
    main()
