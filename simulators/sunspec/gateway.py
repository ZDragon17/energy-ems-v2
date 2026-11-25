"""SunSpec 采集网关：模型链自发现 + 运行时 scale factor 换算 + 项目遥测上报。

这是方案 A：所有 SunSpec 语义解析都在网关侧完成，项目后端零改动——后端看到的
仍是普通 metric/value 遥测。若验证通过，再考虑方案 B（后端 SunSpecCodec）。

Usage:
  # 干跑（不写库），含动态 SF 演示
  python gateway.py --embedded --self-test

  # 真实上报
  python gateway.py --embedded --sn SUNSPEC-SIM-001 --api-key ak_xxx \
      --api-url http://127.0.0.1:8081 --iterations 3 --interval 1

  # 验证跳过未知厂商模型
  python gateway.py --embedded --vendor-model --iterations 1
"""

from __future__ import annotations

import argparse
import json
import socket
import struct
import sys
import time
import urllib.error
import urllib.request
from decimal import Decimal

from modbus_slave import SunSpecRegisterSpace, start_slave
from sunspec_models import END_MODEL_ID, engineer_value, load_model, model_chain, raw_value

KNOWN_MODELS = {1, 103, 203}
DEFAULT_BASE = 0           # 4x40001 → PDU 0
DEFAULT_READ_LENGTH = 240  # 覆盖到 End Model

# (模型 ID, 点位) → (项目 metric, 单位换算系数)
METRIC_MAP = {
    (103, "W"): ("activePower", Decimal(1)),
    (103, "Hz"): ("gridFrequency", Decimal(1)),
    (103, "TmpSnk"): ("innerTemp", Decimal(1)),
    (103, "St"): ("deviceStatus", Decimal(1)),
    (103, "DCW"): ("dcPower", Decimal(1)),
    (103, "WH"): ("totalYield", Decimal("0.001")),  # Wh → kWh
    (203, "W"): ("gridPower", Decimal(1)),
}

# 做了单位换算的点位，显示标签也要跟着换，避免"18436 Wh"实际是 kWh 的误导
UNIT_OVERRIDE = {(103, "WH"): "kWh"}


class ProtocolError(Exception):
    pass


def read_registers(host: str, port: int, start: int, quantity: int,
                   tx: int = 1, timeout: float = 3.0) -> dict[int, int]:
    """按 Modbus TCP 规范读保持寄存器；异常响应（FC|0x80）显式抛错。"""
    pdu = struct.pack(">BHH", 0x03, start, quantity)
    request = struct.pack(">HHHB", tx, 0, len(pdu) + 1, 1) + pdu
    with socket.create_connection((host, port), timeout=timeout) as sock:
        sock.settimeout(timeout)
        sock.sendall(request)
        header = b""
        while len(header) < 7:
            chunk = sock.recv(7 - len(header))
            if not chunk:
                raise ConnectionError("device closed Modbus connection")
            header += chunk
        rtx, proto, length, unit = struct.unpack(">HHHB", header)
        if proto != 0 or rtx != tx or unit != 1:
            raise ProtocolError(f"bad MBAP: tx={rtx} proto={proto} unit={unit}")
        body = b""
        while len(body) < length - 1:
            chunk = sock.recv(length - 1 - len(body))
            if not chunk:
                raise ConnectionError("truncated Modbus response")
            body += chunk
    if body[0] & 0x80:
        raise ProtocolError(f"Modbus exception 0x{body[1]:02X}")
    if body[0] != 0x03 or body[1] != quantity * 2:
        raise ProtocolError(f"unexpected FC03 payload: {body[:2].hex()}")
    words = struct.unpack(f">{quantity}H", body[2:])
    return {start + i: word for i, word in enumerate(words)}


def read_all(host: str, port: int, base: int, length: int, chunk: int = 125) -> dict[int, int]:
    """按规范 §6.3 的 FC03 单次上限（125 寄存器）分块读取，合并成一个寄存器视图。"""
    words: dict[int, int] = {}
    for start in range(base, base + length, chunk):
        qty = min(chunk, base + length - start)
        words.update(read_registers(host, port, start, qty))
    return words


def write_register(host: str, port: int, addr: int, value: int,
                   tx: int = 2, timeout: float = 3.0) -> None:
    """FC06 写单寄存器（用于运行时修改 sunssf，验证网关不是写死倍率）。"""
    pdu = struct.pack(">BHH", 0x06, addr, value & 0xFFFF)
    request = struct.pack(">HHHB", tx, 0, len(pdu) + 1, 1) + pdu
    with socket.create_connection((host, port), timeout=timeout) as sock:
        sock.settimeout(timeout)
        sock.sendall(request)
        header = b""
        while len(header) < 7:
            chunk = sock.recv(7 - len(header))
            if not chunk:
                raise ConnectionError("device closed connection")
            header += chunk
        rtx, proto, length, unit = struct.unpack(">HHHB", header)
        body = b""
        while len(body) < length - 1:
            chunk = sock.recv(length - 1 - len(body))
            if not chunk:
                raise ConnectionError("truncated response")
            body += chunk
    if body[0] & 0x80:
        raise ProtocolError(f"FC06 exception 0x{body[1]:02X}")
    if rtx != tx or proto != 0 or unit != 1:
        raise ProtocolError("FC06 MBAP mismatch")


def poll(host: str, port: int, base: int, length: int, verbose: bool = False):
    """读全寄存器块 → 遍历模型链 → 按官方定义与动态 SF 换算。"""
    words = read_all(host, port, base, length)
    chain = model_chain(words, base=base)
    results = []
    for mid, model_len, offset in chain:
        if mid == END_MODEL_ID:
            if verbose:
                print(f"  [model] End @ {offset}")
            break
        if mid not in KNOWN_MODELS:
            print(f"  [model] unknown ID={mid} L={model_len} @ {offset} -> skip by L")
            continue
        model = load_model(mid)
        if model.length != model_len:
            raise ProtocolError(f"模型 {mid} 声明 L={model_len}，官方定义 L={model.length}，拒绝按旧定义解析")
        # 点位 offset 是模型内相对偏移，故视图 key 也用相对地址（0 = 模型 ID 寄存器）
        view = {k - offset: v for k, v in words.items() if offset <= k < offset + 2 + model.length}
        print(f"  [model] ID={mid} L={model_len} {model.label} @ {offset}")
        for (pmid, point_name), (metric, factor) in METRIC_MAP.items():
            if pmid != mid:
                continue
            point = model.point(point_name)
            value = engineer_value(model, point, view)
            if isinstance(value, Decimal):
                value = value * factor
            unit = UNIT_OVERRIDE.get((mid, point_name), point.units)
            results.append((mid, point_name, metric, value, unit))
    return results


def post_frames(api_url: str, api_key: str, sn: str,
                values: list, ts: str) -> None:
    url = api_url.rstrip("/") + "/api/devices/telemetry"
    for mid, point_name, metric, value, unit in values:
        text = format(value, "f") if isinstance(value, Decimal) else str(value)
        payload = json.dumps({"sn": sn, "metric": metric, "value": text, "ts": ts}).encode("utf-8")
        req = urllib.request.Request(url, data=payload, method="POST", headers={
            "Content-Type": "application/json",
            "Authorization": "Bearer " + api_key,
        })
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                print(f"  POST {metric:14s} = {text:>12s} {unit:4s} (M{mid}.{point_name}) -> HTTP {resp.status}")
        except urllib.error.HTTPError as e:
            detail = e.read().decode("utf-8", "replace")[:200]
            print(f"  POST {metric} -> HTTP {e.code} {detail}")
        except urllib.error.URLError as e:
            print(f"  POST {metric} -> network error: {e.reason}")
            return


def self_test(space: SunSpecRegisterSpace, host: str, port: int, base: int, length: int) -> None:
    """核心断言：模型链、动态 SF、未知模型跳过、故障注入。"""
    values = poll(host, port, base, length, verbose=True)
    got = {(m, p): v for m, p, _, v, _ in values}
    assert got[(103, "W")] == Decimal(8560), got
    assert got[(103, "Hz")] == Decimal("50.02"), got
    assert got[(103, "TmpSnk")] == Decimal("36.0"), got
    assert got[(103, "WH")] == Decimal("18436.000"), got
    assert got[(203, "W")] == Decimal(8264), got
    print("[self-test] 官方模型定义 + 动态 SF 初值 OK")

    # 不改原始值，只改 W_SF 寄存器 0 → -1：工程值必须跟着变（证明不是写死倍率）
    inv = load_model(103)
    sf_addr = base + 68 + inv.point("W_SF").offset
    write_register(host, port, sf_addr, 0xFFFF)  # int16 -1
    after = {(m, p): v for m, p, _, v, _ in poll(host, port, base, length)}
    assert after[(103, "W")] == Decimal("856.0"), after
    print(f"[self-test] 动态 SF: W_SF 0 → -1，W 8560 → {after[(103, 'W')]} (原始值未变) OK")
    write_register(host, port, sf_addr, 0)

    if space.with_vendor_model:
        words = read_all(host, port, base, length)
        chain = [mid for mid, _, _ in model_chain(words, base=base)]
        assert 65001 in chain, chain
        print(f"[self-test] 未知模型 65001 在链中且被跳过，链={chain} OK")

    space.inject_fault()
    faulted = {(m, p): v for m, p, _, v, _ in poll(host, port, base, length)}
    assert faulted[(103, "St")] == 6 and faulted[(103, "W")] == 0, faulted
    assert faulted[(203, "W")] == -320, faulted
    print(f"[self-test] 故障注入: St=6 W=0 gridPower=-320 OK")
    space.fault = False
    space.tick()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--embedded", action="store_true", help="启动内置 SunSpec 从站")
    parser.add_argument("--slave-host", default="127.0.0.1")
    parser.add_argument("--slave-port", type=int, default=1503)
    parser.add_argument("--base", type=int, default=DEFAULT_BASE)
    parser.add_argument("--read-length", type=int, default=DEFAULT_READ_LENGTH)
    parser.add_argument("--vendor-model", action="store_true", help="注入未知厂商模型验证跳过")
    parser.add_argument("--sn", default="SUNSPEC-SIM-001")
    parser.add_argument("--api-url", default="http://127.0.0.1:8081")
    parser.add_argument("--api-key", default="", help="空 = 干跑，不写后端")
    parser.add_argument("--iterations", type=int, default=3)
    parser.add_argument("--interval", type=float, default=2.0)
    parser.add_argument("--fault-at", type=int, default=0)
    parser.add_argument("--sf-probe-at", type=int, default=0,
                        help="在第 N 轮把 W_SF 改为 -1，观察工程值变化")
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--verbose", action="store_true")
    args = parser.parse_args()

    if sys.stdout.encoding and sys.stdout.encoding.lower() != "utf-8":
        try:
            sys.stdout.reconfigure(encoding="utf-8")
        except AttributeError:
            pass

    server = None
    space = None
    if args.embedded:
        space = SunSpecRegisterSpace(with_vendor_model=args.vendor_model)
        server, space = start_slave(args.slave_host, args.slave_port, space, args.verbose)
        print(f"[gateway] SunSpec slave @ {args.slave_host}:{args.slave_port}"
              f" (base PDU={args.base}, vendor={args.vendor_model})")

    try:
        if args.self_test:
            if space is None:
                print("--self-test 需要 --embedded", file=sys.stderr)
                return 2
            self_test(space, args.slave_host, args.slave_port, args.base, args.read_length)
            return 0

        for i in range(1, args.iterations + 1):
            if space is not None:
                space.tick()
                if args.fault_at and i == args.fault_at:
                    space.inject_fault()
                    print(f"[gateway] injected fault at iteration {i}")
                if args.sf_probe_at and i == args.sf_probe_at:
                    inv = load_model(103)
                    addr = args.base + 68 + inv.point("W_SF").offset
                    write_register(args.slave_host, args.slave_port, addr, 0xFFFF)
                    print(f"[gateway] W_SF set to -1 at iteration {i} (raw W unchanged)")
            ts = time.strftime("%Y-%m-%dT%H:%M:%S")
            print(f"\n--- poll {i}/{args.iterations} @ {ts} ---")
            values = poll(args.slave_host, args.slave_port, args.base, args.read_length,
                          verbose=args.verbose)
            for mid, point_name, metric, value, unit in values:
                print(f"  M{mid:3d} {point_name:10s} {metric:14s} "
                      f"{str(value):>12s} {unit}")
            if args.api_key:
                post_frames(args.api_url, args.api_key, args.sn, values, ts)
            else:
                print("  [dry-run] no API-Key supplied, telemetry not written")
            if i < args.iterations:
                time.sleep(args.interval)
    finally:
        if server is not None:
            server.shutdown()
            server.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
