#!/usr/bin/env python3
"""
依赖许可证合规门禁（纯标准库，无额外依赖）。

用法：
  1) python3 scripts/check-license-policy.py <licenses-dir>
     扫描 Maven license-maven-plugin 生成的许可证目录。
  2) python3 scripts/check-license-policy.py --json <license-checker.json>
     扫描前端/移动端 license-checker 输出的 JSON。

失败条件：出现未批准的高风险许可证，或扫描不到任何许可证条目。
退出码：0 通过 / 1 不通过。
"""
from __future__ import annotations

import json
from pathlib import Path
import re
import sys

# 未批准的高风险许可证：传染性强或与商业分发冲突
DENIED = {
    "AGPL-3.0", "AGPL-3.0-only", "AGPL-3.0-or-later",
    "SSPL-1.0",
    "CC-BY-NC-4.0", "CC-BY-NC-SA-4.0",
    "BUSL-1.1",
}

# Substring patterns for full legal names emitted by license-maven-plugin
DENIED_PATTERNS = (
    "affero", "server side public license", "sspl", "business source license",
    "noncommercial", "non-commercial",
)

# 需要人工评审（不阻断，但会在日志里点名）
REVIEW = {
    "GPL-2.0", "GPL-2.0-only", "GPL-3.0", "GPL-3.0-only", "GPL-3.0-or-later",
    "LGPL-2.1", "LGPL-3.0", "MPL-2.0", "EPL-2.0", "CDDL-1.0", "CDDL-1.1",
}

LICENSE_FILE_RE = re.compile(r"^(?P<pkg>.+?)-(?P<ver>[0-9][^-]*)-(?P<lic>[A-Za-z0-9.+-]+)\.txt$")


def normalise(name: str) -> str:
    name = name.strip()
    name = re.sub(r"\s*\(.*?\)\s*", "", name)
    name = name.replace("_", "-")
    return name.strip()


def scan_dir(root: Path) -> list[tuple[str, str]]:
    found: list[tuple[str, str]] = []
    for path in sorted(root.rglob("*.txt")):
        m = LICENSE_FILE_RE.match(path.name)
        if m:
            found.append((m.group("pkg"), normalise(m.group("lic"))))
    return found


def scan_json(path: Path) -> list[tuple[str, str]]:
    data = json.loads(path.read_text(encoding="utf-8"))
    found: list[tuple[str, str]] = []
    for pkg, info in (data or {}).items():
        lic = info.get("licenses")
        if isinstance(lic, str):
            found.append((pkg, normalise(lic)))
        elif isinstance(lic, list):
            for entry in lic:
                if isinstance(entry, str):
                    found.append((pkg, normalise(entry)))
                elif isinstance(entry, dict) and entry.get("type"):
                    found.append((pkg, normalise(entry["type"])))
    return found


def scan_third_party(path: Path) -> list[tuple[str, str]]:
    """Parse license-maven-plugin add-third-party output.

    Supports the default '|' table and the fallback ' - ' / ':' layouts.
    Lines beginning with '#' or markdown rule characters are skipped.
    """
    found: list[tuple[str, str]] = []
    for raw in path.read_text(encoding="utf-8", errors="replace").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or set(line) <= set("-= "):
            continue
        if "|" in line:
            parts = [x.strip().strip('"') for x in line.split("|")]
            if len(parts) < 2:
                continue
            lic, artifacts = parts[0], parts[1]
            # Header row: skip
            if lic.lower() in ("licenses", "license") and artifacts.lower().startswith("artifact"):
                continue
            for art in artifacts.split(";"):
                art = art.strip()
                if art:
                    found.append((art, normalise(lic)))
        elif " - " in line:
            art, lic = line.split(" - ", 1)
            found.append((art.strip(), normalise(lic)))
        elif ":" in line:
            art, lic = line.split(":", 1)
            found.append((art.strip(), normalise(lic)))
    return found


def main() -> int:
    args = sys.argv[1:]
    if not args:
        print("usage: check-license-policy.py <dir> | --json <file> | --third-party <file>")
        return 2

    if args[0] == "--json" and len(args) > 1:
        entries = scan_json(Path(args[1]))
    elif args[0] == "--third-party" and len(args) > 1:
        entries = scan_third_party(Path(args[1]))
    else:
        entries = scan_dir(Path(args[0]))

    if not entries:
        print("FAIL: 没有扫描到任何许可证条目，门禁按失败处理（避免静默放行）。")
        return 1

    denied = sorted({
        (pkg, lic) for pkg, lic in entries
        if lic.upper() in DENIED or any(p in lic.lower() for p in DENIED_PATTERNS)
    })
    review = sorted({(pkg, lic) for pkg, lic in entries if lic.upper() in REVIEW})

    for pkg, lic in review:
        print(f"REVIEW  {pkg}: {lic}")
    for pkg, lic in denied:
        print(f"DENIED  {pkg}: {lic}")

    print(f"scanned {len(entries)} license entries; denied={len(denied)} review={len(review)}")
    if denied:
        print("FAIL: 存在未批准的高风险许可证。")
        return 1
    print("PASS: 许可证策略通过。")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
