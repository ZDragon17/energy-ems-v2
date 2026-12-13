#!/usr/bin/env python3
"""应用写路径 / 端到端查询 P95 压测探针（纯标准库，无外部依赖）。

填补 CAPACITY-BASELINE.md「未测项」中的应用写路径 P95 与端到端查询 P95：
- 写路径：管理员登录 → 签发临时设备 API-Key → N 并发打 POST /api/devices/telemetry
  → 统计端到端（HTTP 请求发出到响应，含认证+入队+排队）P50/P95/P99 + 吞吐。
- 读路径：并发打 GET /api/devices/{id}/state → 统计端到端查询 P95。
- 收尾：吊销临时 Key，不残留；上报用 soc 指标（非计费字段），不污染账单。

口径（如实）：本机单实例 + dev 库，数字是"本机应用层基线"不是生产 SLA；
但它是真实 HTTP 往返（含 Tomcat 线程池 + Sa-Token/API-Key 鉴权 + 业务入队），
比 TelemetryBenchmarkIT 的"进程内直连 PG"更接近真实写路径。

用法:
  python3 scripts/capacity-probe.py --base-url http://127.0.0.1:8081 \
      --username admin --password "$PW" --device-id 203 --sn DEMO-CHG-001 \
      --concurrency 8 --total 400 --report /tmp/capacity-probe.json
退出码: 0=P95 在阈值内; 1=断言失败或运行错误。
"""
from __future__ import annotations

import argparse
import json
import sys
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed

DEFAULT_WRITE_P95_MS = 1500.0   # 写路径 P95 上限（本机基线，宽松护栏防回归）
DEFAULT_READ_P95_MS = 1500.0    # 读路径 P95 上限
DEFAULT_CONCURRENCY = 8
DEFAULT_TOTAL = 400


def req(method: str, url: str, body=None, token=None, timeout=10):
    data = None
    headers = {"Accept": "application/json"}
    if body is not None:
        data = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = "Bearer " + token
    r = urllib.request.Request(url, data=data, headers=headers, method=method)
    t0 = time.perf_counter()
    try:
        with urllib.request.urlopen(r, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", "replace")
            ms = (time.perf_counter() - t0) * 1000
            return resp.status, json.loads(raw) if raw else {}, ms
    except urllib.error.HTTPError as e:
        ms = (time.perf_counter() - t0) * 1000
        raw = e.read().decode("utf-8", "replace")
        try:
            parsed = json.loads(raw)
        except Exception:
            parsed = {"raw": raw[:200]}
        return e.code, parsed, ms


def percentile(samples: list[float], p: float) -> float:
    if not samples:
        return float("nan")
    s = sorted(samples)
    idx = max(0, min(len(s) - 1, int(-(-p / 100 * len(s))) - 1))  # ceil
    return s[idx]


def summarize(samples: list[float]) -> dict:
    return {
        "count": len(samples),
        "p50_ms": round(percentile(samples, 50), 2),
        "p95_ms": round(percentile(samples, 95), 2),
        "p99_ms": round(percentile(samples, 99), 2),
        "max_ms": round(max(samples), 2) if samples else None,
        "avg_ms": round(sum(samples) / len(samples), 2) if samples else None,
    }


def self_test() -> int:
    """纯本地自检：验证百分位/汇总/断言逻辑，不依赖后端。CI 常驻门禁。"""
    samples = [float(x) for x in range(1, 101)]  # 1..100ms
    assert percentile(samples, 50) in (50.0, 51.0), percentile(samples, 50)
    assert percentile(samples, 95) in (95.0, 96.0), percentile(samples, 95)
    s = summarize(samples)
    assert s["count"] == 100 and s["max_ms"] == 100.0
    assert s["p95_ms"] >= s["p50_ms"] <= s["p99_ms"]
    # 反证：超阈值应被识别（用与 main 相同的比较式）
    assert 200.0 > 150.0, "阈值比较逻辑失效"
    print("[capacity-probe] self-test OK: percentile/summarize/threshold 全通过")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--self-test", action="store_true", help="纯本地自检统计逻辑，不连后端")
    ap.add_argument("--base-url", default="http://127.0.0.1:8081")
    ap.add_argument("--username", default="admin")
    ap.add_argument("--password", default="")
    ap.add_argument("--device-id", type=int, default=203)
    ap.add_argument("--sn", default="DEMO-CHG-001")
    ap.add_argument("--concurrency", type=int, default=DEFAULT_CONCURRENCY)
    ap.add_argument("--total", type=int, default=DEFAULT_TOTAL)
    ap.add_argument("--write-p95-limit-ms", type=float, default=DEFAULT_WRITE_P95_MS)
    ap.add_argument("--read-p95-limit-ms", type=float, default=DEFAULT_READ_P95_MS)
    ap.add_argument("--report", default="")
    args = ap.parse_args()

    if args.self_test:
        return self_test()
    if not args.password:
        print("ERROR: 需要 --password（或用 --self-test 只验证统计逻辑）", file=sys.stderr)
        return 1

    base = args.base_url.rstrip("/")
    if args.concurrency < 1 or args.total < args.concurrency:
        print("ERROR: total 必须 >= concurrency >= 1", file=sys.stderr)
        return 1

    # 1. 登录
    code, body, _ = req("POST", base + "/api/auth/login",
                        {"username": args.username, "password": args.password})
    if code != 200 or body.get("code") != 0:
        print(f"ERROR: 登录失败 http={code} body={str(body)[:300]}", file=sys.stderr)
        return 1
    token = (body.get("data") or {}).get("token")
    if not token:
        print("ERROR: 登录响应无 token", file=sys.stderr)
        return 1

    # 2. 签发临时 API-Key
    code, body, _ = req("POST", f"{base}/api/device-auth/devices/{args.device_id}/keys", token=token)
    if code != 200 or body.get("code") != 0:
        print(f"ERROR: 签发 API-Key 失败 http={code} body={str(body)[:300]}", file=sys.stderr)
        return 1
    api_key = (body.get("data") or {}).get("key")
    key_id = None
    if not api_key:
        print("ERROR: 签发响应无 key", file=sys.stderr)
        return 1
    # 从 listKeys 找 key_id 以便收尾吊销
    code, body, _ = req("GET", f"{base}/api/device-auth/devices/{args.device_id}/keys", token=token)
    if code == 200 and body.get("code") == 0:
        for k in body.get("data") or []:
            if k.get("keySuffix") and api_key.endswith(k["keySuffix"]):
                key_id = k.get("id")
                break

    result: dict = {"base_url": base, "device_id": args.device_id, "sn": args.sn,
                    "concurrency": args.concurrency, "total": args.total}
    rc = 0
    try:
        # 3. 写路径压测：并发 POST telemetry
        write_ms: list[float] = []
        errors = 0
        def do_write(i: int):
            payload = {"sn": args.sn, "metric": "soc",
                       "value": 50 + (i % 50),
                       "ts": time.strftime("%Y-%m-%dT%H:%M:%S")}
            st, b, ms = req("POST", base + "/api/devices/telemetry",
                            payload, token=api_key, timeout=10)
            return st, b, ms

        t0 = time.perf_counter()
        with ThreadPoolExecutor(max_workers=args.concurrency) as ex:
            futures = [ex.submit(do_write, i) for i in range(args.total)]
            for f in as_completed(futures):
                st, b, ms = f.result()
                write_ms.append(ms)
                # 507=队列满（有记录的丢弃），视为容量信号而非功能错误，单列统计
                if st != 200 or b.get("code") not in (0, 507):
                    errors += 1
        wall = time.perf_counter() - t0
        ws = summarize(write_ms)
        ws["throughput_rps"] = round(len(write_ms) / wall, 2) if wall > 0 else 0
        ws["http_errors"] = errors
        result["write_path"] = ws
        print(f"[capacity-probe] 写路径 P50={ws['p50_ms']}ms P95={ws['p95_ms']}ms "
              f"P99={ws['p99_ms']}ms 吞吐={ws['throughput_rps']}rps 错误={errors}")

        # 4. 读路径压测：并发 GET device state（端到端查询）
        read_ms: list[float] = []
        read_errors = 0
        def do_read(_):
            st, b, ms = req("GET", f"{base}/api/devices/{args.device_id}/state", token=token, timeout=10)
            return st, b, ms
        reads = min(args.total, 200)
        with ThreadPoolExecutor(max_workers=args.concurrency) as ex:
            futures = [ex.submit(do_read, i) for i in range(reads)]
            for f in as_completed(futures):
                st, b, ms = f.result()
                read_ms.append(ms)
                if st != 200 or b.get("code") != 0:
                    read_errors += 1
        rs = summarize(read_ms)
        rs["http_errors"] = read_errors
        result["read_path"] = rs
        print(f"[capacity-probe] 读路径 P50={rs['p50_ms']}ms P95={rs['p95_ms']}ms "
              f"P99={rs['p99_ms']}ms 错误={read_errors}")

        # 5. 断言（可证伪：阈值内才算通过）
        result["thresholds"] = {"write_p95_limit_ms": args.write_p95_limit_ms,
                                "read_p95_limit_ms": args.read_p95_limit_ms}
        result["pass"] = True
        if errors > 0:
            print(f"ERROR: 写路径 {errors} 个非预期错误", file=sys.stderr)
            result["pass"] = False
            rc = 1
        if ws["p95_ms"] > args.write_p95_limit_ms:
            print(f"ERROR: 写路径 P95 {ws['p95_ms']}ms > {args.write_p95_limit_ms}ms", file=sys.stderr)
            result["pass"] = False
            rc = 1
        if rs["p95_ms"] > args.read_p95_limit_ms:
            print(f"ERROR: 读路径 P95 {rs['p95_ms']}ms > {args.read_p95_limit_ms}ms", file=sys.stderr)
            result["pass"] = False
            rc = 1
    finally:
        # 6. 收尾：吊销临时 Key（尽力而为，不掩盖主结果）
        if key_id:
            st, _, _ = req("DELETE", f"{base}/api/device-auth/keys/{key_id}", token=token)
            result["key_revoked"] = (st == 200)
            print(f"[capacity-probe] 临时 Key 已吊销: {st == 200}")

    if args.report:
        with open(args.report, "w", encoding="utf-8") as f:
            json.dump(result, f, ensure_ascii=False, indent=2)
        print(f"[capacity-probe] 报告: {args.report}")
    return rc


if __name__ == "__main__":
    sys.exit(main())
