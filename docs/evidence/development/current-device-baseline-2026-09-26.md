# Current Device Baseline (2026-09-26)

## 3. Infrastructure Convergence Details

### 3.1 D1 — Discovery & Manifest Generation (`generate-current-device-class-list.py`)
- Scans `app/src/androidTest/kotlin/**/*.kt` (197 source files).
- Strips comments (`//`, `/* */`), triple-quoted raw strings (`"""`), regular string literals (`"`), and character literals (`'`) character-by-character to preserve brace depth and structure deterministically.
- Identifies all top-level, non-abstract classes containing at least one `@Test` method.
- Correctly discovers multi-class files:
  - `GoalModelReportFlowDeviceTest.kt` -> `GoalModelReportFlowDeviceTest` + `LiveGoalModelReportDeviceTest`
  - `RunControlUiDeviceTest.kt` -> `RunControlModeUiDeviceTest` + `RunControlSettingsUiDeviceTest`
- Outputs sorted, deduplicated manifest to `scripts/debug/2026-09-26/current-consumer-device-classes.txt` and `current-device-manifest.json` with SHA-256 fingerprint (`04b0a77a...`).

### 3.2 D2 — Single-Writer & Atomic Results (`run-isolated.py` + `run-isolated.sh`)
- Enforces single active runner via `<out-dir>/.runner.lock` containing PID, run ID, and timestamp. If an active process holds the lock, new invocations fail closed immediately.
- Records run metadata in `<out-dir>/run.json` (run ID, PID, commit, class list hash, target/test packages, runner, timestamp).
- Writes per-class results atomically to `<out-dir>/results/<class>.json` and logs to `<out-dir>/logs/<class>.log`.
- Avoids concurrent appends to `summary.tsv`; final aggregation is performed by a single-threaded aggregator (`summarize-current-device-baseline.py`).
- Verifies at aggregation time: duplicate classes = fatal error, missing classes = incomplete warning/error, unexpected classes = fatal mismatch error.

### 3.3 D3 — Crash Recovery & Health Probing
- Before each test execution: verifies device connectivity (`get-state`), executes `pm clear` and `am force-stop` on target and test packages.
- When a process crash or timeout occurs:
  1. Checks `adb get-state` and `sys.boot_completed`.
  2. Runs a fast (~150ms) health probe test (`TurnReviewResolutionDeviceTest#deterministicReviewClosesOldTurnAndGoalRunWithoutOpeningAnotherModelCall`).
  3. If health probe fails, performs minimal recovery (`pm clear` + `am force-stop`).
  4. If health probe still fails, aborts the run immediately with `BASELINE_INFRA_FAILURE` to prevent cascading fake crashes.

### 3.4 D4 — Phase Runner Recognition
- Dedicated phase runner contracts are explicitly distinguished from product regressions:
  - Classes requiring two-phase execution, SIGKILL host drivers, or special parameters are marked `PHASE_RUNNER_REQUIRED`.
  - Headless/windowless emulator limitations (touch injection) are classified as `ENVIRONMENT_LIMITATION`.
  - Known pre-existing failures from `a015222d` / `7d7f9053` baselines are classified as `KNOWN_EXISTING_FAILURE`.

### Runner 并发与归因

原实现是 `exists() → open("w")`，两个极端同时启动的进程仍可能同时越过检查。后续改为 OS-backed `flock(LOCK_EX | LOCK_NB)`，锁在进程整个生命周期持有；`run.json`、per-class log/result 也改为 temp + `os.replace` 原子替换。

同一个历史失败类如果出现新的失败原因，也可能被旧白名单吞掉。
