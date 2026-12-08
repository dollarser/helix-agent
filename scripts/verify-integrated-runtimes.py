#!/usr/bin/env python3
"""Run the integrated runtime suite on a new owned emulator; see CASES for scope."""
import argparse
from pathlib import Path
import subprocess
import sys

from candidate_identity import APPLICATION_IDS, instrumentation_runner

ROOT = Path(__file__).resolve().parents[1]
CASES = [
    "com.hilex.app.proot.IntegratedRuntimeDeviceTest",
    "com.hilex.app.proot.LinuxRunToolE2eDeviceTest",
    "com.hilex.app.provider.CodexSubscriptionProviderE2eDeviceTest",
    "com.hilex.app.provider.CliRuntimeRunningRecoveryDeviceTest",
    "com.hilex.app.proot.UpgradeRecoveryDeviceTest",
    "com.hilex.app.proot.ProotRuntimeBindingE2eDeviceTest#missingRuntimeServiceIsStablyReported",
    "com.hilex.app.proot.ProotRuntimeBindingE2eDeviceTest#aProcessDeathIsDeadObjectAndTheColdRebindRecovers",
    "com.hilex.app.proot.ProotRuntimeBindingE2eDeviceTest#aNullOnBindIsAnImmediateBindRefusedNotATimeout",
    "com.hilex.app.proot.ProotJobE2eDeviceTest",
    "com.hilex.app.proot.IntegratedRuntimeUiDeviceTest",
    "com.hilex.app.proot.ProotPtyNativeDeviceTest",
    "com.hilex.app.proot.ProotTerminalSessionDeviceTest",
]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--avd", required=True)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--memory-mb", type=int, choices=(2048, 4096), default=2048)
    parser.add_argument("--cores", type=int, choices=(2, 4), default=2)
    parser.add_argument("--output", required=True, help="New output directory; never reuses existing evidence")
    parser.add_argument("--proot-death-only", action="store_true",
                        help="Run the private-process installation check and the two PRoot death phases only")
    args = parser.parse_args()
    cases = ["com.hilex.app.proot.IntegratedRuntimeDeviceTest"] if args.proot_death_only else CASES
    subprocess.run([
        sys.executable, str(ROOT / "scripts/run-owned-emulator.py"),
        "--avd", args.avd, "--port", str(args.port), "--output", args.output,
        "--memory-mb", str(args.memory_mb), "--cores", str(args.cores),
        "--apk", str(ROOT / "app/build/outputs/apk/developer/debug/app-developer-debug.apk"),
        "--test-apk", str(ROOT / "app/build/outputs/apk/androidTest/developer/debug/app-developer-debug-androidTest.apk"),
        "--runner", instrumentation_runner(APPLICATION_IDS["developer"]),
        "--classes", ",".join(cases), "--timeout", "600", "--raw-results",
        "--after-script", str(ROOT / "scripts/verify-proot-runtime-death.py"),
    ], check=True, cwd=ROOT)
