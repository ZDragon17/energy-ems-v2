"""采集网关：按华为 SUN2000 真实 Modbus 点位读取 -> 工程值 -> 项目遥测入口。

Two outputs per poll, both derived from the SAME real register block:
  1. JSON frames POSTed to /api/devices/telemetry (device API-Key auth).
  2. A real Modbus RTU FC03 response frame dumped as hex, so the backend's
     ModbusRtuCodec can be exercised against an actual vendor block layout
     (absolute, sparse addresses -- NOT the codec's compact metric order).

Usage (self-contained, embedded inverter):
  python gateway.py --embedded --sn HW-SUN2000-SIM-001 --api-key ak_xxx \
      --api-url http://127.0.0.1:8081 --iterations 3 --interval 1 --dump-dir ./dump

Without --api-key the gateway runs in dry-run mode (decodes and dumps frames,
never writes to the backend).
"""

import argparse
import json
import os
import socket
import struct
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime

from modbus_slave import Sun2000RegisterSpace, start_slave
from points import POINTS, Point, read_point, rtu_fc03_response

# Continuous blocks covering all points. Huawei firmware rejects FC03 > 32 regs,
# so these are deliberately split (27 / 10 / 2).
BLOCKS = ((32064, 27), (32106, 10), (37113, 2))


def read_registers(host: str, port: int, start: int, quantity: int,
                   tx: int = 1, timeout: float = 3.0) -> dict[int, int]:
    unit = 1
    pdu = struct.pack(">BHH", 0x03, start, quantity)
    request = struct.pack(">HHHB", tx, 0, len(pdu) + 1, unit) + pdu
    with socket.create_connection((host, port), timeout=timeout) as sock:
        sock.settimeout(timeout)
        sock.sendall(request)
        header = b""
        while len(header) < 7:
            chunk = sock.recv(7 - len(header))
            if not chunk:
                raise ConnectionError("inverter closed Modbus connection")
            header += chunk
        rtx, proto, length, runit = struct.unpack(">HHHB", header)
        if proto != 0 or rtx != tx or runit != unit:
            raise ProtocolError(f"bad MBAP: tx={rtx} proto={proto} unit={runit}")
        body = b""
        while len(body) < length - 1:
            chunk = sock.recv(length - 1 - len(body))
            if not chunk:
                raise ConnectionError("truncated Modbus response")
            body += chunk
    if body[0] & 0x80:
        raise ProtocolError(f"Modbus exception 0x{body[1]:02X} for block {start}")
    if body[0] != 0x03 or body[1] != quantity * 2:
        raise ProtocolError(f"unexpected FC03 payload at {start}: {body[:2].hex()}")
    words = struct.unpack(f">{quantity}H", body[2:])
    return {start + i: word for i, word in enumerate(words)}


class ProtocolError(Exception):
    pass


def values_from(blocks: dict[int, dict[int, int]]) -> list[tuple[Point, float]]:
    result = []
    for point in POINTS:
        reg = next((b for start, b in blocks.items() if start <= point.addr < start + len(b)), None)
        if reg is None:
            continue
        # Build a point-specific view; read_point handles signedness and gain.
        view = {point.addr + i: reg.get(point.addr + i, 0) for i in range(point.words)}
        result.append((point, read_point(view, point)))
    return result


def post_frames(api_url: str, api_key: str, sn: str,
                values: list[tuple[Point, float]], ts: str) -> None:
    url = api_url.rstrip("/") + "/api/devices/telemetry"
    for point, value in values:
        payload = json.dumps({
            "sn": sn,
            "metric": point.metric,
            "value": f"{value:.6f}".rstrip("0").rstrip(".") or "0",
            "ts": ts,
        }).encode("utf-8")
        req = urllib.request.Request(url, data=payload, method="POST", headers={
            "Content-Type": "application/json",
            "Authorization": "Bearer " + api_key,
        })
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                print(f"  POST {point.metric:14s} = {value:>12.3f} {point.unit:4s} -> HTTP {resp.status}")
        except urllib.error.HTTPError as e:
            detail = e.read().decode("utf-8", "replace")[:300]
            print(f"  POST {point.metric:14s} = {value:>12.3f} {point.unit:4s} -> HTTP {e.code} {detail}")
        except urllib.error.URLError as e:
            print(f"  POST {point.metric:14s} -> network error: {e.reason}")
            return


def dump_rtu(dump_dir: str, blocks: dict[int, dict[int, int]], iteration: int) -> None:
    if not dump_dir:
        return
    os.makedirs(dump_dir, exist_ok=True)
    for start, reg in blocks.items():
        words = [reg[i] for i in range(start, start + len(reg))]
        frame = rtu_fc03_response(1, start, words)
        path = os.path.join(dump_dir, f"iter{iteration:02d}_fc03_{start}_{start + len(reg) - 1}.hex")
        with open(path, "w", encoding="ascii") as f:
            f.write(frame.hex() + "\n")
        print(f"  RTU frame -> {path} ({len(frame)} bytes, {len(words)} registers)")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--embedded", action="store_true",
                        help="start an in-process SUN2000 Modbus TCP slave")
    parser.add_argument("--slave-host", default="127.0.0.1")
    parser.add_argument("--slave-port", type=int, default=1502)
    parser.add_argument("--sn", default="HW-SUN2000-SIM-001")
    parser.add_argument("--api-url", default="http://127.0.0.1:8081")
    parser.add_argument("--api-key", default="", help="empty = dry run (no HTTP writes)")
    parser.add_argument("--iterations", type=int, default=3)
    parser.add_argument("--interval", type=float, default=2.0)
    parser.add_argument("--peak-kw", type=float, default=8.6)
    parser.add_argument("--fault-at", type=int, default=0,
                        help="inject a 0x0300 fault state from this iteration (1-based)")
    parser.add_argument("--dump-dir", default="")
    parser.add_argument("--verbose", action="store_true")
    args = parser.parse_args()

    if sys.stdout.encoding and sys.stdout.encoding.lower() != "utf-8":
        try:
            sys.stdout.reconfigure(encoding="utf-8")
        except AttributeError:
            pass

    server = space = None
    if args.embedded:
        space = Sun2000RegisterSpace(peak_kw=args.peak_kw)
        server, space = start_slave(args.slave_host, args.slave_port, space, args.verbose)
        print(f"[gateway] embedded SUN2000 slave listening on "
              f"{args.slave_host}:{args.slave_port} (unit 1)")

    try:
        for i in range(1, args.iterations + 1):
            if space is not None:
                space.tick()
                if args.fault_at and i == args.fault_at:
                    space.inject_fault()
                    print(f"[gateway] injected inverter fault at iteration {i}")
            ts = datetime.now().isoformat(timespec="seconds")
            print(f"\n--- poll {i}/{args.iterations} @ {ts} ---")
            blocks = {}
            for start, quantity in BLOCKS:
                blocks[start] = read_registers(args.slave_host, args.slave_port, start, quantity)
            values = values_from(blocks)
            for point, value in values:
                print(f"  {point.addr:5d} {point.metric:14s} {point.dtype:6s} "
                      f"gain={point.gain:<5d} {value:>12.3f} {point.unit}")
            dump_rtu(args.dump_dir, blocks, i)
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
