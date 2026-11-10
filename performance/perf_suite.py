"""energy-ems-v2 性能压测套件（httpx + concurrent.futures，无 locust 依赖）。

三个场景：
  1. 遥测上报：并发 10→50 ramp，已注册 SN 轮转 + 指标加权混合；
  2. 查询串行 30 次：登录 / 30 天收益窗口查询 / power-curve(前端实际调用) / 日收益实时聚合；
  3. 50 并发登录 × 3 轮（正确密码，不触发失败限流）。

运行：
    python D:/orcaworkspaces/energy-ems-v2/performance/perf_suite.py

口径说明（与原始需求「100 站点并发上报」的差异）：
    - 演示库仅 12 台已注册设备，用「并发数 × SN 轮转」逼近上报压力；
    - 压测端与服务端同机（127.0.0.1），无网络往返延迟，数字偏乐观；
    - admin 密码运行时从集成测试文件正则提取，不落盘、不打印；
    - SN 列表运行时从 GET /api/devices 动态拉取，不硬编码。
"""

import json
import math
import random
import re
import statistics
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import httpx

BASE_URL = "http://127.0.0.1:8081"
PERF_DIR = Path(__file__).resolve().parent
REPO_ROOT = PERF_DIR.parent
PASSWORD_SOURCE = REPO_ROOT / "backend/src/test/java/com/energy/integration/AuthIntegrationIT.java"
RESULTS_PATH = PERF_DIR / f"results_{time.strftime('%Y%m%d_%H%M%S')}.json"

# 兜底 SN（动态拉取失败时使用；V4__demo_seed.sql 预置，全部已注册）
FALLBACK_SNS = [
    "DEMO-PCS-001", "DEMO-PV-001", "DEMO-CHG-001",
    "DEMO-PCS-002", "DEMO-PV-002", "DEMO-CHG-002",
    "DEMO-PCS-003", "DEMO-PV-003", "DEMO-CHG-003",
]

# 指标加权混合：前三个走 Redis 实时状态写，后三个仅入批量缓冲
METRIC_WEIGHTS = [
    ("soc", 0.30),
    ("activePower", 0.25),
    ("temperature", 0.15),
    ("chargingPower", 0.15),
    ("chargeKwh", 0.08),
    ("dischargeKwh", 0.07),
]
METRIC_VALUE_GENERATORS = {
    "soc": lambda: round(20 + (90 - 20) * _rand(), 2),
    "activePower": lambda: round(350 * _rand(), 2),
    "temperature": lambda: round(20 + 25 * _rand(), 1),
    "chargingPower": lambda: round(60 * _rand(), 2),
    "chargeKwh": lambda: round(2 * _rand(), 3),
    "dischargeKwh": lambda: round(2 * _rand(), 3),
}


def _rand() -> float:
    """随机数桥接（保持生成器表可读）。"""
    return random.random()


REQUEST_TIMEOUT = httpx.Timeout(10.0)
TELEMETRY_LEVELS = [10, 20, 30, 40, 50]
TELEMETRY_REQUESTS_PER_LEVEL = 1200
SERIAL_REPS = 30
LOGIN_CONCURRENCY = 50
LOGIN_ROUNDS = 3

ADMIN_PASSWORD = ""
DEVICE_SNS: list[str] = []


def load_admin_password() -> str:
    """运行时从集成测试文件提取 admin 密码字面量（集成测试要跑通真实登录，磁盘内容即真值）。"""
    text = PASSWORD_SOURCE.read_text(encoding="utf-8")
    m = re.search(r'password\\":\\"([^"\\]+)\\"', text)
    if not m:
        sys.exit("无法从 AuthIntegrationIT.java 提取密码字面量")
    return m.group(1)


def discover_device_sns(client: httpx.Client, token: str) -> list[str]:
    """从设备列表接口拉取已注册 SN（避免硬编码被环境漂移打穿）。"""
    resp = client.get(f"{BASE_URL}/api/devices",
                      headers={"Authorization": f"Bearer {token}"}, timeout=REQUEST_TIMEOUT)
    rows = resp.json()["data"]
    sns = sorted({r["sn"] for r in rows if r.get("sn")})
    return sns


def build_metric_cdf() -> list[tuple[float, str]]:
    """把指标权重转成 CDF 用于加权抽样。"""
    cdf = []
    acc = 0.0
    for name, w in METRIC_WEIGHTS:
        acc += w
        cdf.append((acc, name))
    return cdf


METRIC_CDF = build_metric_cdf()


def pick_metric() -> tuple[str, float]:
    """按权重选指标并生成合理值。"""
    r = random.random()
    chosen = METRIC_CDF[-1][1]
    for cdf, name in METRIC_CDF:
        if r <= cdf:
            chosen = name
            break
    return chosen, METRIC_VALUE_GENERATORS[chosen]()


def percentile(sorted_values: list[float], p: float) -> float:
    """线性插值百分位（与 numpy 默认一致）。"""
    if not sorted_values:
        return float("nan")
    k = (len(sorted_values) - 1) * p / 100.0
    f = math.floor(k)
    c = min(f + 1, len(sorted_values) - 1)
    if f == c:
        return sorted_values[f]
    return sorted_values[f] + (sorted_values[c] - sorted_values[f]) * (k - f)


def summarize(latencies_ms: list[float], wall_seconds: float, errors: list[str]) -> dict:
    """聚合单场景统计（失败样本约定记负值延迟）。"""
    ok = sorted(v for v in latencies_ms if v >= 0)
    failed = sum(1 for v in latencies_ms if v < 0)
    total = len(latencies_ms)
    return {
        "total": total,
        "ok": len(ok),
        "failed": failed,
        "error_samples": errors[:5],
        "error_rate_pct": round(failed / total * 100, 3) if total else 0.0,
        "p50_ms": round(percentile(ok, 50), 2),
        "p95_ms": round(percentile(ok, 95), 2),
        "p99_ms": round(percentile(ok, 99), 2),
        "mean_ms": round(statistics.fmean(ok), 2) if ok else float("nan"),
        "max_ms": round(max(ok), 2) if ok else float("nan"),
        "throughput_rps": round(len(ok) / wall_seconds, 1) if wall_seconds > 0 else float("nan"),
        "wall_seconds": round(wall_seconds, 3),
    }


class Scenario:
    """单场景执行器：共享连接池 + 线程安全计数。"""

    def __init__(self, client: httpx.Client, token: str):
        self.client = client
        self.token = token
        self.lock = threading.Lock()
        self.latencies: list[float] = []
        self.errors: list[str] = []

    def record(self, ms: float, error: str | None) -> None:
        with self.lock:
            self.latencies.append(-ms if error else ms)
            if error:
                self.errors.append(error)

    def run_parallel(self, concurrency: int, total_requests: int) -> float:
        """闭式压测：concurrency 个线程各跑 total/concurrency 个请求，返回墙钟秒。"""
        per_thread = total_requests // concurrency
        start = time.perf_counter()

        def worker(tid: int) -> None:
            for i in range(per_thread):
                self.run_one(tid * per_thread + i)

        with ThreadPoolExecutor(max_workers=concurrency) as pool:
            list(pool.map(worker, range(concurrency)))
        return time.perf_counter() - start

    def run_serial(self, reps: int) -> float:
        start = time.perf_counter()
        for i in range(reps):
            self.run_one(i)
        return time.perf_counter() - start

    def run_one(self, request_id: int) -> None:
        raise NotImplementedError


class TelemetryScenario(Scenario):
    """遥测上报：POST /api/devices/telemetry，SN 轮转 + 指标加权。"""

    def run_one(self, request_id: int) -> None:
        sn = DEVICE_SNS[request_id % len(DEVICE_SNS)]
        metric, value = pick_metric()
        t0 = time.perf_counter()
        try:
            resp = self.client.post(
                f"{BASE_URL}/api/devices/telemetry",
                json={"sn": sn, "metric": metric, "value": value},
                headers={"Authorization": f"Bearer {self.token}"},
                timeout=REQUEST_TIMEOUT,
            )
            ms = (time.perf_counter() - t0) * 1000
            body = resp.json()
            if resp.status_code != 200 or body.get("code") != 0:
                self.record(ms, f"http={resp.status_code} code={body.get('code')} sn={sn} msg={body.get('message')}")
            else:
                self.record(ms, None)
        except Exception as e:  # noqa: BLE001 — 压测中任何异常都计为失败样本
            self.record((time.perf_counter() - t0) * 1000, f"{type(e).__name__}: {e}")


class LoginScenario(Scenario):
    """登录：POST /api/auth/login（正确密码，不触发失败限流）。"""

    def run_one(self, request_id: int) -> None:
        t0 = time.perf_counter()
        try:
            resp = self.client.post(f"{BASE_URL}/api/auth/login",
                                    json={"username": "admin", "password": ADMIN_PASSWORD},
                                    timeout=REQUEST_TIMEOUT)
            ms = (time.perf_counter() - t0) * 1000
            body = resp.json()
            if resp.status_code != 200 or body.get("code") != 0:
                self.record(ms, f"http={resp.status_code} code={body.get('code')} msg={body.get('message')}")
            else:
                self.record(ms, None)
        except Exception as e:  # noqa: BLE001
            self.record((time.perf_counter() - t0) * 1000, f"{type(e).__name__}: {e}")


class GetScenario(Scenario):
    """带 token 的 GET 查询。"""

    def __init__(self, client: httpx.Client, token: str, path: str):
        super().__init__(client, token)
        self.path = path

    def run_one(self, request_id: int) -> None:
        t0 = time.perf_counter()
        try:
            resp = self.client.get(f"{BASE_URL}{self.path}",
                                   headers={"Authorization": f"Bearer {self.token}"},
                                   timeout=REQUEST_TIMEOUT)
            ms = (time.perf_counter() - t0) * 1000
            body = resp.json()
            if resp.status_code != 200 or body.get("code") != 0:
                self.record(ms, f"http={resp.status_code} code={body.get('code')} msg={body.get('message')}")
            else:
                self.record(ms, None)
        except Exception as e:  # noqa: BLE001
            self.record((time.perf_counter() - t0) * 1000, f"{type(e).__name__}: {e}")


class PostScenario(Scenario):
    """带 token 的 POST 查询（日收益实时聚合）。"""

    def __init__(self, client: httpx.Client, token: str, path: str, payload: dict):
        super().__init__(client, token)
        self.path = path
        self.payload = payload

    def run_one(self, request_id: int) -> None:
        t0 = time.perf_counter()
        try:
            resp = self.client.post(f"{BASE_URL}{self.path}",
                                    json=self.payload,
                                    headers={"Authorization": f"Bearer {self.token}"},
                                    timeout=REQUEST_TIMEOUT)
            ms = (time.perf_counter() - t0) * 1000
            body = resp.json()
            if resp.status_code != 200 or body.get("code") != 0:
                self.record(ms, f"http={resp.status_code} code={body.get('code')} msg={body.get('message')}")
            else:
                self.record(ms, None)
        except Exception as e:  # noqa: BLE001
            self.record((time.perf_counter() - t0) * 1000, f"{type(e).__name__}: {e}")


def main() -> None:
    global ADMIN_PASSWORD, DEVICE_SNS
    ADMIN_PASSWORD = load_admin_password()

    limits = httpx.Limits(max_connections=64, max_keepalive_connections=64)
    results: dict = {"meta": {
        "base_url": BASE_URL,
        "started_at": time.strftime("%Y-%m-%d %H:%M:%S"),
        "python": sys.version.split()[0],
    }}

    with httpx.Client(limits=limits) as client:
        # ---- 登录取 token + 动态发现已注册 SN ----
        resp = client.post(f"{BASE_URL}/api/auth/login",
                           json={"username": "admin", "password": ADMIN_PASSWORD})
        body = resp.json()
        if resp.status_code != 200 or body.get("code") != 0:
            sys.exit(f"登录失败，密码提取可能失效：{body}")
        token = body["data"]["token"]
        DEVICE_SNS = discover_device_sns(client, token)
        if not DEVICE_SNS:
            DEVICE_SNS = FALLBACK_SNS
        results["meta"]["device_sn_count"] = len(DEVICE_SNS)
        print(f"已注册 SN 数：{len(DEVICE_SNS)}")

        # ---- 场景 0：串行预热（JIT / SN 缓存 / 连接池），同时给出 c=1 基准 ----
        warm = TelemetryScenario(client, token)
        wall = warm.run_serial(50)
        results["telemetry_serial_warmup"] = summarize(warm.latencies, wall, warm.errors)
        w = results["telemetry_serial_warmup"]
        print(f"[warmup c=1]   p50={w['p50_ms']}ms p95={w['p95_ms']}ms rps={w['throughput_rps']}")

        # ---- 场景 1：遥测 ramp 10→50 ----
        results["telemetry_ramp"] = {}
        for level in TELEMETRY_LEVELS:
            sc = TelemetryScenario(client, token)
            wall = sc.run_parallel(level, TELEMETRY_REQUESTS_PER_LEVEL)
            s = summarize(sc.latencies, wall, sc.errors)
            results["telemetry_ramp"][str(level)] = s
            print(f"[telemetry c={level:<3}] p50={s['p50_ms']}ms p95={s['p95_ms']}ms "
                  f"p99={s['p99_ms']}ms rps={s['throughput_rps']} err={s['error_rate_pct']}%")
            if s["failed"]:
                print(f"  错误样例: {s['error_samples']}")
            time.sleep(1.0)  # 让批量冲刷跟上来，避免相邻挡位互相污染

        # ---- 场景 2：查询串行 30 次 ----
        today = time.strftime("%Y-%m-%d")
        month_ago = time.strftime("%Y-%m-%d", time.localtime(time.time() - 30 * 86400))
        query_specs = [
            ("login_serial", LoginScenario(client, token)),
            ("revenue_daily_30d_window",
             GetScenario(client, token, f"/api/revenue/daily?siteId=200&start={month_ago}&end={today}&page=1&size=31")),
            ("power_curve_frontend",
             GetScenario(client, token, "/api/revenue/power-curve")),
            ("revenue_daily_calculate_agg",
             PostScenario(client, token, "/api/revenue/daily/calculate", {"siteId": 200, "date": today})),
        ]
        results["query_serial"] = {}
        for name, scenario in query_specs:
            wall = scenario.run_serial(SERIAL_REPS)
            s = summarize(scenario.latencies, wall, scenario.errors)
            results["query_serial"][name] = s
            print(f"[serial {name:<28}] p50={s['p50_ms']}ms p95={s['p95_ms']}ms "
                  f"p99={s['p99_ms']}ms err={s['error_rate_pct']}%")
            if s["failed"]:
                print(f"  错误样例: {s['error_samples']}")

        # ---- 场景 3：50 并发登录 × 3 轮 ----
        results["login_concurrent_50"] = {"rounds": []}
        total_wall = 0.0
        for rnd in range(1, LOGIN_ROUNDS + 1):
            sc = LoginScenario(client, token)
            wall = sc.run_parallel(LOGIN_CONCURRENCY, LOGIN_CONCURRENCY)
            s = summarize(sc.latencies, wall, sc.errors)
            s["round"] = rnd
            results["login_concurrent_50"]["rounds"].append(s)
            total_wall += wall
            print(f"[login c=50 round {rnd}] p50={s['p50_ms']}ms p95={s['p95_ms']}ms "
                  f"p99={s['p99_ms']}ms err={s['error_rate_pct']}% wall={s['wall_seconds']}s")
            if s["failed"]:
                print(f"  错误样例: {s['error_samples']}")
            time.sleep(1.0)
        ok_total = sum(r["ok"] for r in results["login_concurrent_50"]["rounds"])
        results["login_concurrent_50"]["overall"] = {
            "ok_total": ok_total,
            "total_wall_seconds": round(total_wall, 3),
            "throughput_rps": round(ok_total / total_wall, 1) if total_wall > 0 else float("nan"),
        }

    results["meta"]["finished_at"] = time.strftime("%Y-%m-%d %H:%M:%S")
    RESULTS_PATH.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\n结果已写入 {RESULTS_PATH}")


if __name__ == "__main__":
    main()
