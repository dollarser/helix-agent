#!/usr/bin/env python3
"""Owner-authorized six-run single-variable discovery comparison; synthetic fixtures only."""
import os
from pathlib import Path
import subprocess
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from candidate_identity import ADVANCED, instrumentation_runner

adb = str(Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb")
serial, = sys.argv[1:]
output = Path("build/refactor-closeout-20261010/discovery")
output.mkdir(parents=True, exist_ok=False)
runner = instrumentation_runner(ADVANCED)
for index, explicit in enumerate((False, True, True, False, False, True), 1):
    started = time.monotonic()
    result = subprocess.run(
        [adb, "-s", serial, "shell", "am", "instrument", "-w", "-r",
         "-e", "class", "com.hilex.app.proot.LiveJobAwaitDeviceTest#realModelWaitsAndCollectsOneOriginalExecution",
         "-e", "liveJob", "true", "-e", "liveDiscoveryExplicit", str(explicit).lower(), runner],
        capture_output=True, text=True, timeout=330, check=True,
    )
    label = f"{index}-{'candidate' if explicit else 'baseline'}"
    (output / f"{label}.txt").write_text(result.stdout + result.stderr)
    (output / f"{label}.seconds").write_text(str(time.monotonic() - started))
    print(label, result.stdout, flush=True)
