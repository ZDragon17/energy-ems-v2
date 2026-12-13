#!/usr/bin/env python3
"""Enterprise acceptance evidence helpers.

Subcommands:
  shadow-template   Write the normalized platform/external reconciliation CSV.
  shadow-reconcile  Compare normalized platform and external evidence rows.
  drill-init        Create an RTO/RPO evidence directory and manifest.
  drill-check       Validate that a drill manifest has actionable evidence.
  self-test         Run dependency-free checks used by CI.

The tool intentionally uses only the Python standard library.
"""
from __future__ import annotations

import argparse
import csv
import json
from dataclasses import dataclass
from datetime import datetime, timezone
from decimal import Decimal, InvalidOperation
from pathlib import Path
from typing import Iterable

RECONCILIATION_COLUMNS = [
    "category",
    "metric",
    "period",
    "platform_value",
    "external_value",
    "tolerance",
    "currency",
    "business_status",
    "source_ref",
    "note",
]

METRICS = [
    ("daily", "daily_kwh", "kWh"),
    ("daily", "daily_energy_fee", "CNY"),
    ("daily", "daily_total_fee", "CNY"),
    ("monthly", "monthly_kwh", "kWh"),
    ("monthly", "monthly_energy_fee", "CNY"),
    ("monthly", "monthly_demand_fee", "CNY"),
    ("monthly", "monthly_total_fee", "CNY"),
    ("finance", "payment_total", "CNY"),
    ("ocpp", "ocpp_settlement_total", "CNY"),
]


@dataclass(frozen=True)
class ReconciliationRow:
    category: str
    metric: str
    period: str
    platform_value: Decimal
    external_value: Decimal
    tolerance: Decimal
    currency: str
    business_status: str
    source_ref: str
    note: str


def _utc_now() -> str:
    return datetime.now(timezone.utc).isoformat()


def _write_csv(path: Path, fieldnames: list[str], rows: Iterable[dict[str, object]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", newline="", encoding="utf-8") as handle:
        writer = csv.DictWriter(handle, fieldnames=fieldnames)
        writer.writeheader()
        writer.writerows(rows)


def _parse_decimal(value: str, field: str, line_no: int) -> Decimal:
    try:
        return Decimal(value)
    except InvalidOperation as exc:
        raise ValueError(f"row {line_no}: {field} is not a number: {value!r}") from exc


def _read_reconciliation(path: Path) -> list[tuple[int, dict[str, str]]]:
    if not path.is_file():
        raise FileNotFoundError(path)
    with path.open("r", newline="", encoding="utf-8-sig") as handle:
        reader = csv.DictReader(handle)
        if reader.fieldnames is None:
            raise ValueError(f"empty reconciliation CSV: {path}")
        missing = [name for name in RECONCILIATION_COLUMNS if name not in reader.fieldnames]
        if missing:
            raise ValueError(f"{path}: missing required columns: {', '.join(missing)}")
        return [(reader.line_num, dict(row)) for row in reader]


def shadow_template(path: Path, site_id: str, period_start: str, period_end: str) -> None:
    rows: list[dict[str, object]] = []
    for category, metric, currency in METRICS:
        rows.append({
            "category": category,
            "metric": metric,
            "period": f"{period_start}/{period_end}",
            "platform_value": "",
            "external_value": "",
            "tolerance": "0" if currency == "CNY" else "0.01",
            "currency": currency,
            "business_status": "pending",
            "source_ref": "",
            "note": f"site_id={site_id}; fill platform and external evidence before reconciliation",
        })
    _write_csv(path, RECONCILIATION_COLUMNS, rows)


def shadow_reconcile(input_path: Path, output_dir: Path) -> dict[str, object]:
    raw_rows = _read_reconciliation(input_path)
    parsed: list[tuple[int, ReconciliationRow]] = []
    seen: set[tuple[str, str, str]] = set()
    duplicates: list[str] = []
    for line_no, row in raw_rows:
        key = (row["category"].strip(), row["metric"].strip(), row["period"].strip())
        if key in seen:
            duplicates.append(f"row {line_no}: {key}")
        seen.add(key)
        try:
            tolerance = _parse_decimal(row["tolerance"], "tolerance", line_no)
            if tolerance < 0:
                raise ValueError("tolerance must be non-negative")
            row_obj = ReconciliationRow(
                category=key[0],
                metric=key[1],
                period=key[2],
                platform_value=_parse_decimal(row["platform_value"], "platform_value", line_no),
                external_value=_parse_decimal(row["external_value"], "external_value", line_no),
                tolerance=tolerance,
                currency=row["currency"].strip(),
                business_status=row["business_status"].strip().lower(),
                source_ref=row["source_ref"].strip(),
                note=row["note"].strip(),
            )
        except ValueError as exc:
            raise ValueError(f"{exc}") from exc
        parsed.append((line_no, row_obj))

    if duplicates:
        raise ValueError("duplicate reconciliation keys: " + "; ".join(duplicates))
    if not parsed:
        raise ValueError("reconciliation CSV has no data rows")

    results: list[dict[str, object]] = []
    failures: list[dict[str, object]] = []
    for line_no, row in parsed:
        difference = row.platform_value - row.external_value
        absolute = abs(difference)
        if absolute <= row.tolerance:
            status = "PASS"
        elif row.business_status == "approved":
            status = "BUSINESS_ACCEPTED"
        elif row.business_status == "rejected":
            status = "REJECTED"
        else:
            status = "FAIL"
        result = {
            "line": line_no,
            "category": row.category,
            "metric": row.metric,
            "period": row.period,
            "currency": row.currency,
            "platformValue": str(row.platform_value),
            "externalValue": str(row.external_value),
            "difference": str(difference),
            "tolerance": str(row.tolerance),
            "businessStatus": row.business_status,
            "sourceRef": row.source_ref,
            "note": row.note,
            "status": status,
        }
        results.append(result)
        if status in {"FAIL", "REJECTED"}:
            failures.append(result)

    passed = sum(item["status"] == "PASS" for item in results)
    business_accepted = sum(item["status"] == "BUSINESS_ACCEPTED" for item in results)
    report = {
        "generatedAt": _utc_now(),
        "input": str(input_path),
        "rowCount": len(results),
        "passCount": passed,
        "businessAcceptedCount": business_accepted,
        "failureCount": len(failures),
        "canProceed": len(failures) == 0,
        "conclusion": "PASS" if len(failures) == 0 else "FAIL",
        "results": results,
    }

    output_dir.mkdir(parents=True, exist_ok=True)
    report_path = output_dir / "shadow-reconciliation.json"
    report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    _write_csv(
        output_dir / "shadow-differences.csv",
        RECONCILIATION_COLUMNS + ["line", "difference", "status"],
        [
            {
                "category": result["category"],
                "metric": result["metric"],
                "period": result["period"],
                "platform_value": result["platformValue"],
                "external_value": result["externalValue"],
                "tolerance": result["tolerance"],
                "currency": result["currency"],
                "business_status": result["businessStatus"],
                "source_ref": result["sourceRef"],
                "note": result["note"],
                "line": result["line"],
                "difference": result["difference"],
                "status": result["status"],
            }
            for result in results
            if result["status"] != "PASS"
        ],
    )

    lines = [
        "# Shadow settlement reconciliation",
        "",
        f"- Conclusion: **{report['conclusion']}**",
        f"- Rows: {len(results)}; pass: {passed}; business accepted: {business_accepted}; failure: {len(failures)}",
        "",
        "| line | category | metric | period | platform | external | difference | tolerance | status |",
        "|---|---|---|---|---:|---:|---:|---:|---|",
    ]
    for item in results:
        lines.append(
            f"| {item['line']} | {item['category']} | {item['metric']} | {item['period']} | "
            f"{item['platformValue']} | {item['externalValue']} | {item['difference']} | "
            f"{item['tolerance']} | {item['status']} |"
        )
    lines.extend(["", "Do not release formal bills while unapproved differences remain.", ""])
    (output_dir / "shadow-reconciliation.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    return report


DRILL_DIRECTORIES = ["inputs", "restore", "application", "metrics", "signoff"]
DRILL_REQUIRED_FIELDS = [
    "drillDate",
    "environment",
    "archiveSha256",
    "expectedFlywayVersion",
    "restoreStartedAt",
    "databaseReadyAt",
    "applicationHealthyAt",
    "lastBusinessEventAt",
    "rollbackStartedAt",
    "rollbackHealthyAt",
    "businessOwner",
    "productionOwner",
    "signoffStatus",
]


def drill_init(output_dir: Path) -> Path:
    output_dir.mkdir(parents=True, exist_ok=True)
    for directory in DRILL_DIRECTORIES:
        (output_dir / directory).mkdir(exist_ok=True)
    manifest = {
        "createdAt": _utc_now(),
        "drillDate": "",
        "environment": "",
        "archiveSha256": "",
        "expectedFlywayVersion": "",
        "restoreStartedAt": "",
        "databaseReadyAt": "",
        "applicationHealthyAt": "",
        "lastBusinessEventAt": "",
        "rollbackStartedAt": "",
        "rollbackHealthyAt": "",
        "businessOwner": "",
        "productionOwner": "",
        "signoffStatus": "pending",
        "requiredEvidence": {
            "restore": ["pg_restore.log", "flyway.txt", "restore-check.txt"],
            "application": ["health.json", "business-read.txt"],
            "metrics": ["rto.txt", "rpo.txt", "rollback.txt"],
            "signoff": ["acceptance.md"],
        },
    }
    manifest_path = output_dir / "manifest.json"
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (output_dir / "README.md").write_text(
        "# RTO/RPO drill evidence\n\n"
        "Fill manifest.json after the drill. Required evidence files must stay in the listed directories.\n",
        encoding="utf-8",
    )
    return manifest_path


def drill_check(evidence_dir: Path) -> dict[str, object]:
    manifest_path = evidence_dir / "manifest.json"
    if not manifest_path.is_file():
        raise FileNotFoundError(manifest_path)
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    missing_fields = [field for field in DRILL_REQUIRED_FIELDS if not str(manifest.get(field, "")).strip()]
    missing_files: list[str] = []
    for directory, filenames in manifest.get("requiredEvidence", {}).items():
        for filename in filenames:
            target = evidence_dir / str(directory) / str(filename)
            if not target.is_file():
                missing_files.append(f"{directory}/{filename}")
    result = {
        "evidenceDir": str(evidence_dir),
        "missingFields": missing_fields,
        "missingFiles": missing_files,
        "signoffStatus": manifest.get("signoffStatus", ""),
        "canProceed": not missing_fields and not missing_files and manifest.get("signoffStatus") == "approved",
    }
    (evidence_dir / "drill-check.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    return result


def self_test(root: Path) -> None:
    root.mkdir(parents=True, exist_ok=True)
    template = root / "shadow-template.csv"
    shadow_template(template, "201", "2026-06-01", "2026-06-30")
    with template.open("r", newline="", encoding="utf-8-sig") as handle:
        rows = list(csv.DictReader(handle))
    filled: list[dict[str, str]] = []
    for row in rows:
        row["platform_value"] = "100.00"
        row["external_value"] = "100.00"
        row["business_status"] = "approved"
        filled.append(row)
    passing = root / "passing.csv"
    _write_csv(passing, RECONCILIATION_COLUMNS, filled)
    report = shadow_reconcile(passing, root / "passing-evidence")
    assert report["conclusion"] == "PASS", report

    for row in filled:
        if row["metric"] == "monthly_total_fee":
            row["platform_value"] = "101.00"
            row["external_value"] = "100.00"
            row["business_status"] = "pending"
    failing = root / "failing.csv"
    _write_csv(failing, RECONCILIATION_COLUMNS, filled)
    report = shadow_reconcile(failing, root / "failing-evidence")
    assert report["conclusion"] == "FAIL", report
    assert report["failureCount"] == 1, report

    drill_dir = root / "drill"
    manifest_path = drill_init(drill_dir)
    assert manifest_path.is_file()
    check = drill_check(drill_dir)
    assert not check["canProceed"], check


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    template = sub.add_parser("shadow-template", help="write a normalized reconciliation CSV")
    template.add_argument("output", type=Path)
    template.add_argument("--site-id", required=True)
    template.add_argument("--period-start", required=True)
    template.add_argument("--period-end", required=True)

    reconcile = sub.add_parser("shadow-reconcile", help="compare platform and external evidence")
    reconcile.add_argument("input", type=Path)
    reconcile.add_argument("output-dir", type=Path)

    init = sub.add_parser("drill-init", help="create an RTO/RPO evidence directory")
    init.add_argument("output-dir", type=Path)

    check = sub.add_parser("drill-check", help="validate RTO/RPO evidence completeness")
    check.add_argument("evidence-dir", type=Path)

    selftest = sub.add_parser("self-test", help="run dependency-free checks")
    selftest.add_argument("output-dir", type=Path, nargs="?", default=Path("target/enterprise-acceptance-selftest"))
    return parser


def main() -> int:
    parser = build_parser()
    args = parser.parse_args()
    try:
        if args.command == "shadow-template":
            shadow_template(args.output, args.site_id, args.period_start, args.period_end)
            print(f"template written: {args.output}")
        elif args.command == "shadow-reconcile":
            report = shadow_reconcile(args.input, Path(getattr(args, "output-dir")))
            print(json.dumps({key: report[key] for key in ("conclusion", "rowCount", "passCount", "businessAcceptedCount", "failureCount")}, ensure_ascii=False))
            return 0 if report["canProceed"] else 2
        elif args.command == "drill-init":
            print(f"evidence directory initialized: {drill_init(Path(getattr(args, 'output-dir')))}")
        elif args.command == "drill-check":
            result = drill_check(Path(getattr(args, "evidence-dir")))
            print(json.dumps(result, ensure_ascii=False))
            return 0 if result["canProceed"] else 2
        elif args.command == "self-test":
            self_test(getattr(args, "output-dir"))
            print("enterprise acceptance self-test OK")
        return 0
    except (OSError, ValueError, json.JSONDecodeError) as exc:
        print(f"ERROR: {exc}", file=__import__('sys').stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
