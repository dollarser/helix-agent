#!/usr/bin/env python3
"""Drive one synthetic Job through normal UI; kill only main PID outside instrumentation."""
import http.server
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from android_process_control import kill_emulator_app

serial, destination = sys.argv[1:]
mode = os.environ.get("HELIX_HOST_JOB_MODE", "act")
if mode not in ("act", "goal"):
    raise ValueError("Expected act or goal fixture mode")
goal = mode == "goal"
output = Path(destination)
adb = str(Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb")
package = "com.hilex.agent.pro"


def device(*args):
    return subprocess.check_output([adb, "-s", serial, *args], text=True, timeout=30).strip()


facts = dict(line.split("=", 1) for line in device(
    "shell", "run-as", package, "cat", "no_backup/detached-goal-recovery.properties" if goal else "no_backup/host-job-journey.properties"
).splitlines() if "=" in line and not line.startswith("#"))
if not re.fullmatch(r"workspaces/managed/ws-[0-9a-f-]{36}/result\.txt", facts["output"]):
    raise RuntimeError("Expected the fixture result in its managed session workspace")


def completed_goal_turn():
    session = facts["session"]
    if not re.fullmatch(r"[A-Za-z0-9_-]+", session):
        raise ValueError("Invalid fixture session")
    sql = f"SELECT state FROM turns WHERE sessionId='{session}'"
    return device("shell", "run-as", package, "sqlite3", "-readonly", "databases/helix.db", shlex.quote(sql)) == "COMPLETED"


class Model(http.server.BaseHTTPRequestHandler):
    calls = 0

    def log_message(self, *_args):
        pass

    def do_POST(self):
        request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        Model.calls += 1
        results = [message for message in request.get("messages", []) if message.get("role") == "tool"]
        complete = any(message.get("tool_call_id") == "host-job-call" for message in results)
        delta = {"content": "Background command accepted."} if complete else {"tool_calls": [{
            "index": 0, "id": "host-job-call", "type": "function", "function": {
                "name": "bash", "arguments": json.dumps({
                    "run_in_background": True,
                    "script": ("printf STARTED > started.txt; sleep 20; printf goal-result >> result.txt" if goal else
                               "sleep 12; printf host-job-result >> result.txt"),
                    "artifacts": ["result.txt"], "leaseSeconds": 40 if goal else 20,
                })}}]}
        if goal and complete and not any(m.get("tool_call_id") == "host-goal-report" for m in results):
            read = next((m for m in results if m.get("tool_call_id") == "host-goal-read"), None)
            if read is None:
                delta = {"tool_calls": [{"index": 0, "id": "host-goal-read", "type": "function", "function": {
                    "name": "goal_get", "arguments": "{}"}}]}
            else:
                snapshot = json.loads(read["content"].removeprefix("[SUCCEEDED] ").split("\nDelivery facts:")[0])["goal"]
                arguments = {"goal_id": snapshot["id"], "revision": snapshot["revision"],
                             "action": "complete", "summary": "Original result verified"}
                delta = {"tool_calls": [{"index": 0, "id": "host-goal-report", "type": "function", "function": {
                    "name": "goal_update", "arguments": json.dumps(arguments)}}]}
        if not results:
            delta = {"tool_calls": [{"index": 0, "id": "host-job-discovery", "type": "function", "function": {
                "name": "tools_search", "arguments": json.dumps({"query": "bash", "limit": 1})}}]}
        chunks = [{"choices": [{"index": 0, "delta": delta, "finish_reason": None}]},
                  {"choices": [{"index": 0, "delta": {}, "finish_reason": "tool_calls" if "tool_calls" in delta else "stop"}],
                   "usage": {"prompt_tokens": 10, "completion_tokens": 5, "total_tokens": 15}}]
        body = ("".join("data: " + json.dumps(chunk) + "\n\n" for chunk in chunks) + "data: [DONE]\n\n").encode()
        self.send_response(200)
        self.send_header("Connection", "close")
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def snapshot():
    device("shell", "uiautomator", "dump", "/sdcard/host-job-ui.xml")
    xml = device("shell", "cat", "/sdcard/host-job-ui.xml")
    (output / "host-job-ui.xml").write_text(xml)
    return ET.fromstring(xml)


def click(predicate):
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline:
        for node in snapshot().iter("node"):
            if predicate(node.attrib):
                bounds = list(map(int, re.findall(r"\d+", node.attrib["bounds"])))
                device("shell", "input", "tap", str((bounds[0] + bounds[2]) // 2), str((bounds[1] + bounds[3]) // 2))
                return
        time.sleep(.3)
    raise RuntimeError("UI target not found; inspect host-job-ui.xml")


server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Model)
threading.Thread(target=server.serve_forever, daemon=True).start()
try:
    device("reverse", "tcp:" + facts["port"], "tcp:" + str(server.server_port))
    device("shell", "am", "start", "-W", "-n", package + "/com.hilex.app.MainActivity")
    if goal:
        for labels in (("Conversation actions", "会话管理"), ("Goals", "目标"), ("Continue", "继续")):
            click(lambda a: any(a.get(k) in labels for k in ("text", "content-desc")))
    else:
        click(lambda a: a.get("class") == "android.widget.EditText")
        device("shell", "input", "text", "Run%sthe%sbackground%scommand")
        click(lambda a: a.get("content-desc") in ("Send", "发送"))
    deadline = time.monotonic() + 20
    record = None
    while time.monotonic() < deadline:
        roots = device("shell", "run-as", package, "sh", "-c",
                       "'if [ -d files/runtime/jobs ]; then ls files/runtime/jobs; fi'").splitlines()
        for job in roots:
            if re.fullmatch(r"job_[0-9a-f]{12}", job):
                candidate = json.loads(device("shell", "run-as", package, "cat", f"files/runtime/jobs/{job}/record.json"))
                if candidate["state"] == "RUNNING":
                    record = candidate
                    break
        if record is not None and Model.calls >= 3 and (not goal or completed_goal_turn()):
            break
        time.sleep(.2)
    if record is None or (Model.calls not in (4, 5) if goal else Model.calls != 3) or (goal and not completed_goal_turn()):
        snapshot()
        raise RuntimeError("No single accepted background Job through UI")
    job = record["jobId"]
    requests_before_kill = Model.calls
    if goal:
        marker = "files/" + str(Path(facts["output"]).with_name("started.txt"))
        if device("shell", "run-as", package, "cat", marker) != "STARTED":
            raise RuntimeError("The original guest did not write its start marker")
    main_pid = device("shell", "pidof", package)
    runtime_pid = device("shell", "pidof", package + ":proot")
    boot = device("shell", "cat", "/proc/sys/kernel/random/boot_id")
    kill_emulator_app([adb, "-s", serial], package, main_pid)
    deadline = time.monotonic() + 15
    launches = []
    while time.monotonic() < deadline:
        launches.append(device("shell", "am", "start", "-W", "-n", package + "/com.hilex.app.MainActivity"))
        process = subprocess.run([adb, "-s", serial, "shell", "pidof", package], capture_output=True, text=True, timeout=10)
        new_pid = process.stdout.strip()
        if process.returncode == 0 and new_pid.isdigit() and new_pid != main_pid:
            break
        time.sleep(.2)
    else:
        (output / "host-job-launches.txt").write_text("\n".join(launches))
        (output / "host-job-process-logcat.txt").write_text(device("logcat", "-d", "-s", "ActivityManager", "AndroidRuntime"))
        raise RuntimeError("Main PID did not change after ordinary relaunch")
    states = []
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        if device("shell", "pidof", package + ":proot") != runtime_pid:
            raise RuntimeError("Runtime PID changed")
        record = json.loads(device("shell", "run-as", package, "cat", f"files/runtime/jobs/{job}/record.json"))
        states.append(record["state"])
        if record["state"] == "SUCCEEDED":
            break
        if record["state"] != "RUNNING":
            raise RuntimeError("Unexpected Job state: " + record["state"])
        time.sleep(.2)
    if "RUNNING" not in states or states[-1] != "SUCCEEDED" or Model.calls != requests_before_kill:
        raise RuntimeError("Missing original running-to-success evidence or model replay")
    if device("shell", "cat", "/proc/sys/kernel/random/boot_id") != boot:
        raise RuntimeError("Device rebooted")
    if device("shell", "pidof", package) != new_pid:
        raise RuntimeError("Recovered main process did not remain alive")
    commit = record["terminalCommit"]
    if not re.fullmatch(r"[0-9a-f]{64}", commit) or not runtime_pid.isdigit():
        raise RuntimeError("Invalid original commit or Runtime PID")
    if goal:
        (output / "live-host-recovery.json").write_text(json.dumps({
            "job": job, "session": facts["session"], "goal": facts["goal"], "terminalCommit": commit,
            "oldMainPid": main_pid, "newMainPid": new_pid, "runtimePid": runtime_pid,
            "bootId": boot, "states": states, "started": marker, "modelCalls": requests_before_kill,
        }, indent=2))
    verify = (["com.hilex.app.proot.DetachedGoalRecoveryDeviceTest", "-e", "recoveryPhase", "verify-running",
               "-e", "originalJobId", job, "-e", "terminalCommit", commit, "-e", "originalMainPid", main_pid,
               "-e", "survivingRuntimePid", runtime_pid] if goal else
              ["com.hilex.app.proot.DetachedJobHostJourneyDeviceTest", "-e", "hostJobPhase", "verify"])
    result = device("shell", "am", "instrument", "-w", "-r", "-e", "class",
                    *verify,
                    package + ".test/com.hilex.app.HelixAndroidJUnitRunner")
    (output / "host-job-verify.txt").write_text(result)
    if "OK (1 test)" not in result or "FAILURES" in result:
        raise RuntimeError("Final collection verification failed")
    (output / "host-job-result.json").write_text(json.dumps({
        "mainPid": main_pid, "newMainPid": new_pid, "runtimePid": runtime_pid, "bootId": boot,
        "jobId": job, "terminalCommit": commit, "goal": goal, "states": states, "modelCalls": Model.calls, "verifyTests": 1,
    }, indent=2))
finally:
    server.shutdown()
    server.server_close()
    device("reverse", "--remove", "tcp:" + facts["port"])
