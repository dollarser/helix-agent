#!/usr/bin/env python3
"""Run the P5 Harness system suites on one owned emulator with the signed-in built-in model."""
import hashlib
import json
import os
from pathlib import Path
import statistics
import subprocess
import sys
import time


ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "scripts"))
from candidate_identity import ADVANCED

SUITES = ("files", "javascript", "skills", "goal")
PREFIXES = {"files": "file-", "javascript": "js-", "skills": "skill-", "goal": "goal-"}
DATASET = ROOT / "evals/m10/fixed-evals.tsv"
CASE_HOST_TIMEOUT_SECONDS = 300


def percentile(values, fraction):
    if not values:
        return None
    rows = sorted(values)
    index = max(0, min(len(rows) - 1, int((len(rows) * fraction + 0.999999)) - 1))
    return rows[index]


def main():
    serial, output = sys.argv[1:]
    out = Path(output).resolve()
    if not serial.startswith("emulator-"):
        raise ValueError("An explicit emulator serial is required")

    suite_rows = []
    case_rows = []
    dataset_lines = DATASET.read_text().splitlines()
    expected = [(suite, line.split("\t", 1)[0]) for suite in SUITES for line in dataset_lines if line.startswith(PREFIXES[suite])]
    selected = os.environ.get("HELIX_P5_CASES", "")
    if selected:
        requested = selected.split(",")
        known = {case for _, case in expected}
        if len(requested) != len(set(requested)) or not set(requested) <= known:
            raise ValueError("HELIX_P5_CASES must contain unique fixed case IDs")
        expected = [(suite, case) for suite, case in expected if case in requested]
    expected_count = len(expected)
    adb = str(Path.home() / "Library/Android/sdk/platform-tools/adb")
    prefix = [adb, "-s", serial]
    for suite, case_id in expected:
        target = out / f"builtin-{suite}-{case_id}"
        if target.exists():
            raise FileExistsError(f"Case output already exists: {target}")
        log_path = out / f"builtin-{suite}-{case_id}-host.log"
        started = time.monotonic()
        timed_out = False
        return_code = 0
        with log_path.open("w") as log:
            try:
                process = subprocess.run(
                    [
                        sys.executable,
                        "scripts/run-hxa100-provider-evals.py",
                        serial,
                        "--suite",
                        suite,
                        "--case-id",
                        case_id,
                        "--output",
                        str(target),
                    ],
                    cwd=ROOT,
                    stdout=log,
                    stderr=subprocess.STDOUT,
                    check=False,
                    timeout=CASE_HOST_TIMEOUT_SECONDS,
                )
                return_code = process.returncode
            except subprocess.TimeoutExpired:
                timed_out = True
                return_code = 124
                log.write(f"\nP5 HOST CASE TIMEOUT after {CASE_HOST_TIMEOUT_SECONDS}s: {suite}/{case_id}\n")
                log.flush()
                subprocess.run(prefix + ["shell", "am", "force-stop", ADVANCED], check=False)
                subprocess.run(prefix + ["shell", "am", "force-stop", ADVANCED + ".test"], check=False)
        host_wall_ms = round((time.monotonic() - started) * 1000)
        # Preserve delivery failures from this case.
        # A NO_TURN_CREATED record alone cannot distinguish a fixture race from admission failure.
        with (out / f"builtin-{suite}-{case_id}-delivery.log").open("w") as diagnostic:
            subprocess.run(
                prefix + ["logcat", "-d", "-s", "SessionInputDelivery:W", "HelixChat:E", "AndroidRuntime:E"],
                stdout=diagnostic, stderr=subprocess.STDOUT, check=False, timeout=20,
            )
        device_dir = target / "device"
        records = [json.loads(path.read_text()) for path in sorted(device_dir.glob("*.json"))] if device_dir.is_dir() else []
        if len(records) == 1 and records[0].get("id") == case_id:
            record = records[0]
            elapsed = record.get("elapsedMs", record.get("elapsedMillis"))
            calls = record.get("calls")
            case_rows.append(
                {
                    "suite": suite,
                    "id": record.get("id"),
                    "result": record.get("result") if return_code == 0 or record.get("result") == "FAIL" else "ERROR",
                    "elapsedMs": elapsed,
                    "turnState": record.get("turnState"),
                    "errorCode": record.get("errorCode"),
                    "toolCallCount": len(calls) if isinstance(calls, list) else None,
                    "calls": calls,
                    "runnerExitCode": return_code,
                    "hostTimedOut": timed_out,
                    "hostWallMs": host_wall_ms,
                }
            )
        else:
            case_rows.append(
                {
                    "suite": suite,
                    "id": case_id,
                    "result": "ERROR",
                    "elapsedMs": None,
                    "turnState": None,
                    "errorCode": "HOST_CASE_TIMEOUT" if timed_out else "INSTRUMENTATION_OR_FIXTURE_ERROR",
                    "toolCallCount": None,
                    "calls": [],
                    "runnerExitCode": return_code,
                    "hostTimedOut": timed_out,
                    "hostWallMs": host_wall_ms,
                }
            )

    for suite in SUITES:
        rows = [row for row in case_rows if row["suite"] == suite]
        suite_rows.append(
            {
                "suite": suite,
                "passed": all(row["result"] == "PASS" for row in rows) if rows else None,
                "count": len(rows),
                "passCount": sum(row["result"] == "PASS" for row in rows),
                "errorCount": sum(row["result"] == "ERROR" for row in rows),
                "hostWallMs": sum(row["hostWallMs"] for row in rows),
                "expectedIds": [case for owner, case in expected if owner == suite],
            }
        )

    elapsed = [row["elapsedMs"] for row in case_rows if isinstance(row.get("elapsedMs"), int)]
    passed_cases = [row for row in case_rows if row.get("result") == "PASS"]
    targets = [out / f"builtin-{suite}-{case_id}" for suite, case_id in expected]
    sources = [json.loads((target / "source-manifest.json").read_text())["sha256"]
               for target in targets if (target / "source-manifest.json").is_file()]
    configs = [json.loads((target / "config.json").read_text())
               for target in targets if (target / "config.json").is_file()]
    installed = {json.dumps(config["installedApkSha256"], sort_keys=True) for config in configs}
    bindings = {(config["provider"], config["model"]) for config in configs}
    consistent = (len(sources) == len(configs) == expected_count and
                  len(set(sources)) == len(installed) == len(bindings) == 1)
    summary = {
        "schemaVersion": 1,
        "purpose": "P5 fixed functional evaluations",
        "configuredBindings": [{"provider": provider, "model": model} for provider, model in sorted(bindings)],
        "identity": {
            "gitCommit": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip(),
            "dirty": bool(subprocess.check_output(["git", "status", "--porcelain"], cwd=ROOT, text=True).strip()),
            "datasetSha256": hashlib.sha256(DATASET.read_bytes()).hexdigest(),
            "sourceManifestSha": sources[0] if consistent else None,
            "installedApkSha256": json.loads(next(iter(installed))) if consistent else None,
        },
        "scope": {
            "suites": list(SUITES),
            "expectedCaseCount": expected_count,
            "caseCount": len(case_rows),
            "allSuitesPassed": all(row["passed"] for row in suite_rows if row["count"]) and consistent,
            "allCasesPassed": len(passed_cases) == len(case_rows) == expected_count and consistent,
            "baselineComplete": not selected and consistent and len(case_rows) == 15 and
                                all(row["result"] in ("PASS", "FAIL") for row in case_rows),
        },
        "performance": {
            "metric": "Harness end-to-end case elapsedMs; includes model, tool, approval and persistence work",
            "caseElapsedMsCount": len(elapsed),
            "meanMs": round(statistics.mean(elapsed), 1) if elapsed else None,
            "medianMs": round(statistics.median(elapsed), 1) if elapsed else None,
            "p95Ms": percentile(elapsed, 0.95),
            "maxMs": max(elapsed) if elapsed else None,
            "suiteHostWallMs": {row["suite"]: row["hostWallMs"] for row in suite_rows},
            "notMeasured": ["server prefill", "time to first token", "decode throughput", "server GPU memory"],
        },
        "suites": suite_rows,
        "cases": case_rows,
    }
    (out / "p5-builtin-summary.json").write_text(json.dumps(summary, indent=2, ensure_ascii=False) + "\n")
    print(json.dumps(summary, indent=2, ensure_ascii=False))
    if not consistent:
        raise SystemExit("P5 did not verify one source, installed APK pair and model binding across all cases")
    if len(case_rows) != expected_count:
        raise SystemExit("P5 built-in evaluation did not collect all fixed cases")
    if not summary["scope"]["allCasesPassed"]:
        raise SystemExit("P5 collected evidence, but one or more cases failed")


if __name__ == "__main__":
    main()
