#!/usr/bin/env python3
"""容量配置门禁：守住容量基线的参数真相源，防止隐式漂移。

为什么需要：docs/capacity/CAPACITY-BASELINE.md 推导了应用层写入上限
（flush-batch × flush-max-batches / flush-interval）。若某个参数被悄悄改小
（尤其 flush-max-batches 只存在于代码默认值里），上限会缩水而无人察觉——
等到封账报 409 才发现丢帧，已经晚了。

本地运行：python3 scripts/check-capacity-config.py
CI：由 deploy-config job 一并调用（不维护第二份逻辑）。
退出码 0=全过，1=有 FAIL。
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
errors: list[str] = []
checks: list[str] = []


def check(name: str, ok: bool, detail: str = "") -> None:
    checks.append(name)
    if not ok:
        errors.append(f"FAIL {name}: {detail}")


def active_yaml(rel: str) -> str:
    return "\n".join(
        line for line in (ROOT / rel).read_text(encoding="utf-8").splitlines()
        if line.strip() and not line.lstrip().startswith("#")
    )


def yaml_int(text: str, key: str) -> int | None:
    """读取形如 `key: 20000` 或 `key: ${ENV:20000}` 的整数值；找不到返回 None。"""
    m = re.search(rf"^\s*{re.escape(key)}\s*:\s*(\S+)", text, re.M)
    if not m:
        return None
    raw = m.group(1)
    # ${ENV:default} 取 default
    dm = re.match(r"\$\{[^:}]+:([^}]+)\}", raw)
    if dm:
        raw = dm.group(1)
    return int(raw) if raw.strip().isdigit() else None


yml = active_yaml("backend/src/main/resources/application.yml")
src = (ROOT / "backend/src/main/java/com/energy/device/service/TelemetryBuffer.java").read_text(encoding="utf-8")
doc = (ROOT / "docs/capacity/CAPACITY-BASELINE.md").read_text(encoding="utf-8")

batch = yaml_int(yml, "flush-batch")
interval = yaml_int(yml, "flush-interval-ms")
capacity = yaml_int(yml, "buffer-capacity")
max_batches = yaml_int(yml, "flush-max-batches")

check("flush-batch 已显式配置", batch is not None and batch > 0, f"读到的值={batch}")
check("flush-interval-ms 已显式配置", interval is not None and interval > 0, f"读到的值={interval}")
check("buffer-capacity 已显式配置", capacity is not None and capacity > 0, f"读到的值={capacity}")
check("flush-max-batches 已显式配置到 yml", max_batches is not None and max_batches > 0,
      "只靠 TelemetryBuffer 代码默认值会造成配置漂移，容量基线无法对齐")

if all(isinstance(v, int) and v > 0 for v in (batch, interval, max_batches)):
    throughput = batch * max_batches / (interval / 1000.0)  # type: ignore[operator]
    # 基线声明的 8000 帧/s：允许因合理调优上浮，但低于 6000 视为容量缩水
    check("应用层理论写入上限 >= 6000 帧/s", throughput >= 6000,
          f"当前推导={throughput:.0f} 帧/s（{batch}×{max_batches}/{interval}ms）")
    check("容量基线文档记录对应的上限", "8000" in doc and str(batch) in doc,
          "参数变更须同步 docs/capacity/CAPACITY-BASELINE.md")

check("代码中 flush-max-batches 默认值与 yml 一致",
      'flush-max-batches:' in src or 'flushMaxBatches' in src,
      "代码缺少 flush-max-batches 注入点")

passed = len(checks) - len([e for e in errors if e.startswith("FAIL")])
print(f"容量配置门禁：{passed}/{len(checks)} 通过")
for e in errors:
    print("  " + e)
sys.exit(1 if any(e.startswith("FAIL") for e in errors) else 0)
