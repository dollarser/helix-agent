#!/usr/bin/env python3
"""HXA-252 follow-up only on run-owned-emulator's new read-only API36 process.

Requires current owner authorization for the signed-in built-in model. Never launch alone
against a daily emulator. Frozen app variants share one Room schema and one test APK.
"""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from candidate_identity import ADVANCED, instrumentation_runner, verify_apk_target
from instrumentation_junit import parse

serial, output = sys.argv[1:]
output = Path(output)
owner = json.loads((output / "owner.json").read_text())
assert owner["serial"] == serial
os.kill(owner["pid"], 0)
assert json.loads((output / "device-properties.json").read_text())["api"] == "36"
sdk = Path(os.environ["ANDROID_HOME"])
adb = str(sdk / "platform-tools/adb")
runner = instrumentation_runner(ADVANCED)
frozen = Path("build/discovery-guidance-20261010")
inventory = (output / "instrumentation.txt").read_text()
identity = re.findall(r"VALIDATION_ROOM_IDENTITY=(\S+)", inventory)
if len(identity) != 1:
    raise RuntimeError("Initial Room identity missing or ambiguous")


def device(*args, timeout=60):
    os.kill(owner["pid"], 0)
    return subprocess.run([adb, "-s", serial, *args], capture_output=True, text=True,
                          timeout=timeout, check=True).stdout


def passed(result, test):
    records = parse(result)
    key = tuple(test.split("#"))
    if set(records) != {key}:
        raise RuntimeError(f"Unexpected instrumentation method for {test}")
    return records[key][0] == 0


for variant in ("baseline", "candidate"):
    verify_apk_target(sdk, frozen / f"{variant}.apk", output / "test.apk", runner)

tasks = {
    "manual": "com.hilex.app.proot.LiveJobAwaitDeviceTest#realModelWaitsAndCollectsOneOriginalExecution",
    "auto": "com.hilex.app.proot.LiveJobAwaitDeviceTest#realModelAutoWaitsAndSettlesOneOriginalExecution",
    "archive": "com.hilex.app.eval.LiveDiscoveryArchiveDeviceTest#realModelCreatesOneVerifiedArchive",
}
selected = os.environ.get("HXA252_DISCOVERY_TASKS", "manual,auto,archive").split(",")
if not selected or len(set(selected)) != len(selected) or any(task not in tasks for task in selected):
    raise ValueError("Unknown or duplicate task selection; never silently skip requested tasks")
tasks = {task: tasks[task] for task in selected}
(output / "experiment.json").write_text(json.dumps({
    "tasks": selected, "repeats": 2, "modelSource": "built-in",
    "testSha256": hashlib.sha256((output / "test.apk").read_bytes()).hexdigest(),
}, indent=2))
rows = []
for repeat in range(2):
    for task_index, (task, test) in enumerate(tasks.items()):
        variants = ("baseline", "candidate") if (repeat + task_index) % 2 == 0 else ("candidate", "baseline")
        for variant in variants:
            index = len(rows) + 1
            label = f"{index:02d}-{task}-{variant}"
            apk = frozen / f"{variant}.apk"
            device("install", "-r", str(apk), timeout=120)
            room_test = "com.hilex.app.eval.ValidationInventoryDeviceTest#reportInstalledRoomIdentityOnly"
            room = device("shell", "am", "instrument", "-w", "-r", "-e", "class",
                          room_test, runner)
            (output / f"{label}-room.txt").write_text(room)
            if not passed(room, room_test) or re.findall(r"VALIDATION_ROOM_IDENTITY=(\S+)", room) != identity:
                raise RuntimeError("Room identity changed; stop before running comparison")
            started = time.monotonic()
            result = device("shell", "am", "instrument", "-w", "-r", "-e", "class", test,
                            "-e", "liveDiscovery" if task == "archive" else "liveJob", "true",
                            runner, timeout=330)
            (output / f"{label}.txt").write_text(result)
            rows.append({"index": index, "task": task, "variant": variant,
                         "passed": passed(result, test), "seconds": time.monotonic() - started,
                         "appSha256": hashlib.sha256(apk.read_bytes()).hexdigest()})
            (output / "comparison.json").write_text(json.dumps(rows, indent=2))
            if task != "archive":
                diagnostic_test = "com.hilex.app.eval.ValidationInventoryDeviceTest#reportLatestSyntheticJobFailure"
                diagnostic = device("shell", "am", "instrument", "-w", "-r", "-e", "class",
                                    diagnostic_test, runner)
                (output / f"{label}-audit.txt").write_text(diagnostic)
                if not passed(diagnostic, diagnostic_test):
                    raise RuntimeError("Synthetic diagnostic failed; evidence incomplete")
            print(f"{label} passed={rows[-1]['passed']} seconds={rows[-1]['seconds']:.2f}", flush=True)
# Product failures are deliberately retained in comparison.json; infrastructure errors raise.
print(json.dumps(rows, indent=2), flush=True)
