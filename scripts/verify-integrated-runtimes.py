#!/usr/bin/env python3
"""Run the integrated runtime suite on a new owned emulator; see CASES for scope."""
import argparse
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
CASES = [
    "com.helix.app.proot.IntegratedRuntimeDeviceTest",
    "com.helix.app.proot.LinuxRunToolE2eDeviceTest",
    "com.helix.app.provider.CodexSubscriptionProviderE2eDeviceTest",
    "com.helix.app.provider.CliRuntimeRunningRecoveryDeviceTest",
    "com.helix.app.proot.UpgradeRecoveryDeviceTest",
    "com.helix.app.proot.ProotRuntimeBindingE2eDeviceTest#missingRuntimeServiceIsStablyReported",
    "com.helix.app.proot.ProotRuntimeBindingE2eDeviceTest#aProcessDeathIsDeadObjectAndTheColdRebindRecovers",
    "com.helix.app.proot.ProotRuntimeBindingE2eDeviceTest#aNullOnBindIsAnImmediateBindRefusedNotATimeout",
    "com.helix.app.proot.ProotJobE2eDeviceTest",
    "com.helix.app.proot.IntegratedRuntimeUiDeviceTest",
    "com.helix.app.proot.ProotPtyNativeDeviceTest",
    "com.helix.app.proot.ProotTerminalSessionDeviceTest",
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
    cases = ["com.helix.app.proot.IntegratedRuntimeDeviceTest"] if args.proot_death_only else CASES
    subprocess.run([
        sys.executable, str(ROOT / "scripts/run-owned-emulator.py"),
        "--avd", args.avd, "--port", str(args.port), "--output", args.output,
        "--memory-mb", str(args.memory_mb), "--cores", str(args.cores),
        "--apk", str(ROOT / "app/build/outputs/apk/developer/debug/app-developer-debug.apk"),
        "--test-apk", str(ROOT / "app/build/outputs/apk/androidTest/developer/debug/app-developer-debug-androidTest.apk"),
        "--runner", "com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner",
        "--classes", ",".join(cases), "--timeout", "600", "--raw-results",
        "--after-script", str(ROOT / "scripts/verify-proot-runtime-death.py"),
    ], check=True, cwd=ROOT)
