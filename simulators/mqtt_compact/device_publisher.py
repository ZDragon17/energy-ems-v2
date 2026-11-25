#!/usr/bin/env python3
"""设备端「紧凑短码 + gzip」上报示例（纯标准库，dry-run 零依赖）。

WHAT
  物模型 property.code 作为短码，payload 只传 [[code, value, ts?], ...]：
    - SN 由 topic energy/{sn}/telemetry[/start][/gz] 携带，payload 不再重复
    - ts 可省略，云端降级为服务器时间
    - gzip 后 broker/后端按 topic 第五段 gz 或 magic byte 识别解压
  与后端 PayloadCompressionUtil / MqttJsonCodec 紧凑分支一一对应。

USAGE
  # 只看编码结果，不连 broker
  python device_publisher.py --dry-run

  # 真上报（需 pip install paho-mqtt；username=SN, password=API-Key）
  python device_publisher.py --broker localhost:1883 --sn DEVICE-SN \
      --api-key ak_xxx --iterations 3 --interval 2
"""
from __future__ import annotations

import argparse
import gzip
import json
import sys
import time
import zlib
from typing import Any


def build_compact(points: list[tuple[str, Any, int | None]], with_ts: bool) -> bytes:
    """生成紧凑短码数组；ts=None 或 --no-ts 时省略第三元素。"""
    rows: list[list[Any]] = []
    for code, value, ts in points:
        row: list[Any] = [code, value]
        if with_ts and ts is not None:
            row.append(ts)
        rows.append(row)
    return json.dumps(rows, separators=(",", ":"), ensure_ascii=False).encode("utf-8")


def encode(payload: bytes, encoding: str) -> tuple[bytes, str]:
    """压缩无收益时退回明文——小报文 gzip 反而变大，必须实测再决定。"""
    if encoding == "gz":
        out = gzip.compress(payload, mtime=0)
        if len(out) < len(payload):
            return out, "gz"
    if encoding == "def":
        out = zlib.compress(payload)
        if len(out) < len(payload):
            return out, "def"
    return payload, "none"


def sample_points(now_ms: int) -> list[tuple[str, Any, int | None]]:
    return [
        ("P", 8560, now_ms),
        ("HZ", 50.02, now_ms),
        ("TMP", 36.0, now_ms),
        ("ST", 512, None),  # t=0 不给时间戳，验证云端降级
    ]


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--sn", default="SN-COMPACT")
    ap.add_argument("--broker", default="localhost:1883")
    ap.add_argument("--api-key", default="")
    ap.add_argument("--encoding", choices=["gz", "def", "none"], default="gz")
    ap.add_argument("--iterations", type=int, default=1)
    ap.add_argument("--interval", type=float, default=1.0)
    ap.add_argument("--no-ts", action="store_true", help="省略 ts，验证云端降级为服务器时间")
    ap.add_argument("--dry-run", action="store_true", help="只打印编码结果，不连接 broker")
    args = ap.parse_args()

    client = None
    if not args.dry_run:
        try:
            import paho.mqtt.client as mqtt
        except ImportError:
            print("需要 paho-mqtt：pip install paho-mqtt（或加 --dry-run 只做编码演示）", file=sys.stderr)
            return 2
        client = mqtt.Client(client_id=f"compact-{args.sn}")
        client.username_pw_set(args.sn, args.api_key)
        host, _, port = args.broker.partition(":")
        client.connect(host, int(port or 1883), 30)
        client.loop_start()

    for i in range(args.iterations):
        now_ms = int(time.time() * 1000)
        raw = build_compact(sample_points(now_ms), not args.no_ts)
        wire, used = encode(raw, args.encoding)
        # 第五段显式标记编码（第四段是二进制协议的 frameStart，JSON 用 0 占位）
        # 未带标记时后端仍可按 magic byte 识别
        topic = (f"energy/{args.sn}/telemetry" if used == "none"
                 else f"energy/{args.sn}/telemetry/0/{used}")
        if args.dry_run:
            print(f"iter={i + 1} topic={topic}")
            print(f"  raw   ({len(raw)}B): {raw.decode('utf-8')}")
            print(f"  wire  ({len(wire)}B, {used}) = {wire[:24].hex()}...")
            continue
        info = client.publish(topic, wire, qos=1)
        info.wait_for_publish(timeout=5)
        print(f"iter={i + 1} published {len(raw)}B -> {len(wire)}B topic={topic}")
        if i + 1 < args.iterations:
            time.sleep(args.interval)

    if client:
        client.loop_stop()
        client.disconnect()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
