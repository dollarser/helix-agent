#!/usr/bin/env python3
"""Bounded recovery and layout checks."""
import json
import os
from pathlib import Path
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from instrumentation_junit import require_passed

ROOT = Path(__file__).resolve().parents[3]
serial, destination = sys.argv[1:]
output = Path(destination).resolve()
owner = json.loads((output / "owner.json").read_text())
assert owner["serial"] == serial
os.kill(owner["pid"], 0)
package = os.environ["HXA214_PACKAGE"]
assert package in ("com.helix.agent", "com.helix.agent.developer")
adb = [str(Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb"), "-s", serial]
runner = package + ".test/com.helix.app.HelixAndroidJUnitRunner"

subprocess.run([sys.executable, str(ROOT / "scripts/fixtures/conversation/composer-recovery.py"),
                serial, str(output)], check=True, cwd=ROOT)

classes = ["com.helix.app.ui.ProviderSettingsFormDeviceTest", "com.helix.app.ui.ProviderContextRecoveryDeviceTest"]
for width in (320, 360, 412):
    subprocess.run(adb + ["shell", "wm", "density", "160"], check=True)
    subprocess.run(adb + ["shell", "wm", "size", f"{width}x900"], check=True)
    subprocess.run(adb + ["shell", "settings", "put", "system", "font_scale", "1.3"], check=True)
    result = subprocess.run(adb + ["shell", "am", "instrument", "-w", "-r", "-e", "class",
        ",".join(classes),
        runner], text=True, capture_output=True, timeout=180, check=True)
    (output / f"layout-{width}.txt").write_text(result.stdout + result.stderr)
    require_passed(result.stdout + result.stderr, classes=classes)
