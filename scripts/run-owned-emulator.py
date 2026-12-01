#!/usr/bin/env python3
"""Launch an exclusive emulator, run a bounded instrumentation suite, always close it."""
import argparse
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import re
import signal
import shutil
import socket
import subprocess
import time
import sys
import xml.etree.ElementTree as ET


sys.path.insert(0, str(Path(__file__).resolve().parent))
from instrumentation_junit import require_passed, summary_passed
from emulator_input import enable_hardware_keyboard, enable_onscreen_keyboard


def guest_resources(device):
    """Kernel-visible resources, independent of the requested emulator launch configuration."""
    def sample(path):
        try:
            return device("shell", "cat", path, timeout=5).strip()
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            return ""  # Optional observation only. Never suppress runner ownership failures.

    online = sample("/sys/devices/system/cpu/online")
    total = re.search(r"^MemTotal:[ \t]+([1-9][0-9]*)[ \t]+kB[ \t]*$", sample("/proc/meminfo"), re.MULTILINE)
    return {"onlineCpus": online if re.fullmatch(r"[0-9]+(?:-[0-9]+)?(?:,[0-9]+(?:-[0-9]+)?)*", online) else None,
            "memTotalKiB": int(total[1]) if total else None}


def verify_apk_target(sdk, app_apk, test_apk, runner):
    """Check frozen manifests before launch; library self-tests are not product acceptance."""
    analyzer = sdk / "cmdline-tools/latest/bin/apkanalyzer"
    manifests = [ET.fromstring(subprocess.check_output(
        [str(analyzer), "manifest", "print", str(apk)], timeout=60,
    )) for apk in (app_apk, test_apk)]
    app, test = manifests
    package = app.get("package")
    if not package or package in {
        "com.helix.runtime.cli", "com.helix.runtime.proot",
        "com.helix.runtime.cli.app.test", "com.helix.runtime.proot.app.test",
    }:
        raise ValueError("Runtime product acceptance requires the integrated Helix APK, not a retired Runtime or library test host")
    runner_package, separator, runner_class = runner.partition("/")
    if not separator or not runner_class or runner_package != test.get("package"):
        raise ValueError("Runner package does not match the frozen test APK")
    android = "{http://schemas.android.com/apk/res/android}"
    def qualified(name):
        if name.startswith("."):
            return runner_package + name
        return name if "." in name else runner_package + "." + name
    entries = [entry for entry in test.findall("instrumentation")
               if qualified(entry.get(android + "name", "")) == qualified(runner_class)]
    if len(entries) != 1 or entries[0].get(android + "targetPackage") != package:
        raise ValueError("Instrumentation does not target the frozen application APK")
    return package


def clean_install_packages(device, app_package, runner_package, output):
    """Called only after frozen manifests and the new emulator owner have been verified."""
    for package in dict.fromkeys((runner_package, app_package)):
        installed = device("shell", "pm", "list", "packages", package).splitlines()
        if "package:" + package in installed:
            removed = device("uninstall", package)
            (output / ("uninstall-" + package + ".txt")).write_text(removed)
            if removed.strip() != "Success":
                raise RuntimeError("Clean installation did not remove the exact fixture package")


@contextmanager
def capture_test_logcat(adb, serial, output, owner_alive):
    """Stream this owned run's filtered bytes before instrumentation can overflow logd."""
    if not owner_alive():
        raise RuntimeError("Owned emulator exited before log capture")
    with (output / "test-logcat.txt").open("wb") as log, (output / "logcat-errors.txt").open("wb") as errors:
        capture = subprocess.Popen(
            [adb, "-s", serial, "logcat", "-v", "threadtime", "-s",
             "TestRunner", "System.out", "HelixChat", "HelixFilePreview"],
            stdout=log, stderr=errors,
        )
        try:
            yield
            # Allow the streaming reader to drain final test events, without truncating
            # earlier evidence to a fixed tail or changing the device log buffers.
            time.sleep(0.3)
            if not owner_alive() or capture.poll() is not None:
                raise RuntimeError("Owned log capture ended before instrumentation completed")
        finally:
            if capture.poll() is None:
                capture.terminate()
                try:
                    capture.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    capture.kill()
                    capture.wait(timeout=10)
            (output / "logcat-capture.json").write_text(
                json.dumps({"pid": capture.pid, "exit": capture.returncode, "serial": serial})
            )


def run(args):
    if args.reboot_after_setup and not args.recovery_setup_class:
        raise ValueError("Reboot recovery requires a setup class")
    sdk = Path(os.environ["ANDROID_HOME"])
    adb = str(sdk / "platform-tools/adb")
    serial = f"emulator-{args.port}"
    devices = subprocess.check_output([adb, "devices"], text=True)
    if any(line.split()[0] == serial for line in devices.splitlines()[1:] if line.split()):
        raise RuntimeError(f"Refusing existing device {serial}")
    if args.port % 2 or not 5554 <= args.port <= 5682:
        raise ValueError("Use an even emulator console port between 5554 and 5682")
    for port in (args.port, args.port + 1):
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", port))
    output = Path(args.output)
    output.mkdir(parents=True, exist_ok=False)
    artifacts = {}
    for label, source in (("app", args.apk), ("test", args.test_apk)):
        target = output / f"{label}.apk"
        shutil.copyfile(source, target)
        artifacts[label] = hashlib.sha256(target.read_bytes()).hexdigest()
    (output / "artifacts.json").write_text(json.dumps(artifacts, indent=2))
    app_package = verify_apk_target(sdk, output / "app.apk", output / "test.apk", args.runner)
    enable_hardware_keyboard(args.avd)
    command = [str(sdk / "emulator/emulator"), "-avd", args.avd, "-port", str(args.port),
               "-read-only", "-no-window", "-no-audio", "-no-snapshot", "-no-boot-anim",
               "-memory", str(args.memory_mb), "-cores", str(args.cores), "-gpu", args.gpu]
    (output / "emulator-config.json").write_text(json.dumps({"memoryMb": args.memory_mb, "cores": args.cores,
                                                          "gpu": args.gpu}))
    with (output / "emulator.log").open("w") as log:
        process = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
        (output / "owner.json").write_text(json.dumps({"pid": process.pid, "serial": serial,
                                                     "avd": args.avd, "started": time.time()}, indent=2))

        def device(*argv, timeout=60):
            if process.poll() is not None:
                raise RuntimeError("Owned emulator exited; refusing to access a replacement device")
            return subprocess.run([adb, "-s", serial, *argv], text=True, capture_output=True,
                                  timeout=timeout, check=True).stdout

        def interrupted(signum, frame):
            raise KeyboardInterrupt(f"Signal {signum}")

        old_handlers = {sig: signal.signal(sig, interrupted) for sig in (signal.SIGINT, signal.SIGTERM)}
        try:
            deadline = time.monotonic() + 240
            while time.monotonic() < deadline:
                try:
                    if device("shell", "getprop", "sys.boot_completed", timeout=10).strip() == "1":
                        break
                except subprocess.CalledProcessError:
                    pass
                time.sleep(2)
            else:
                raise TimeoutError("Emulator boot deadline exceeded")
            # Confirm the newly launched instance, never attach to a borrowed device.
            if args.avd not in device("emu", "avd", "name").splitlines():
                raise RuntimeError("AVD identity mismatch")
            enable_onscreen_keyboard(device)
            if args.airplane_mode:
                device("shell", "svc", "wifi", "disable")
                device("shell", "svc", "data", "disable")
            device("shell", "wm", "size", "1080x2400")
            device("shell", "wm", "density", str(args.density_dpi))
            device("shell", "settings", "put", "system", "font_scale", str(args.font_scale))
            properties = {key: device("shell", "getprop", prop).strip() for key, prop in {
                "api": "ro.build.version.sdk", "abi": "ro.product.cpu.abi",
                "fingerprint": "ro.build.fingerprint",
            }.items()}
            properties.update(guest_resources(device))
            properties.update(serial=serial, avd=args.avd, densityDpi=args.density_dpi,
                              fontScale=device("shell", "settings", "get", "system", "font_scale").strip())
            (output / "device-properties.json").write_text(json.dumps(properties, indent=2))
            if args.reverse_port:
                device("reverse", f"tcp:{args.reverse_port}", f"tcp:{args.reverse_port}")
            if args.clean_install:
                # The exact frozen manifests and owned emulator identity were checked above.
                # Disposable pre-release fixtures need no version/migration compatibility chain.
                clean_install_packages(device, app_package, args.runner.split("/", 1)[0], output)
            device("install", "-r", str(output / "app.apk"), timeout=120)
            device("install", "-r", str(output / "test.apk"), timeout=120)
            if args.clear_app_data:
                cleared = device("shell", "pm", "clear", app_package).strip()
                if cleared != "Success":
                    raise RuntimeError(f"Failed to clear target app data: {cleared}")
            if args.grant_shared_storage:
                api = int(device("shell", "getprop", "ro.build.version.sdk").strip())
                if api >= 30:
                    device("shell", "appops", "set", app_package, "MANAGE_EXTERNAL_STORAGE", "allow")
                else:
                    for permission in ("READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE"):
                        device("shell", "pm", "grant", app_package, "android.permission." + permission)
            extras = []
            for argument in args.instrument_arg:
                key, value = argument.split("=", 1)
                extras.extend(["-e", key, value])
            if args.recovery_setup_class:
                setup = device("shell", "am", "instrument", "-w", "-e", "class", args.recovery_setup_class,
                               *extras, "-e", "recoveryPhase", args.recovery_setup_phase,
                               args.runner, timeout=args.timeout)
                (output / "recovery-setup.txt").write_text(setup)
                if "process crashed" not in setup.lower():
                    raise RuntimeError("Recovery setup did not reach the expected process death")
                old_pid = device("shell", "run-as", app_package, "cat", "no_backup/recovery-device-pid").strip()
                if not old_pid.isdigit():
                    raise RuntimeError("Missing durable setup process identity")
                (output / "process-stop.txt").write_text("Process.killProcess at publication; previous pid=" + old_pid)
                if args.reboot_after_setup:
                    before = device("shell", "cat", "/proc/sys/kernel/random/boot_id").strip()
                    if not re.fullmatch(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", before):
                        raise RuntimeError("Missing original kernel boot identity")
                    device("reboot")
                    device("wait-for-device", timeout=180)
                    deadline = time.monotonic() + 180
                    while time.monotonic() < deadline:
                        try:
                            after = device("shell", "cat", "/proc/sys/kernel/random/boot_id", timeout=10).strip()
                            ready = device("shell", "getprop", "sys.boot_completed", timeout=10).strip()
                            if re.fullmatch(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", after) and after != before and ready == "1":
                                break
                        except subprocess.CalledProcessError:
                            pass
                        time.sleep(2)
                    else:
                        raise TimeoutError("Owned emulator did not complete a new boot")
                    (output / "reboot.json").write_text(json.dumps({"before": before, "after": after}))
            if args.between_recovery_script:
                if not args.recovery_setup_class:
                    raise ValueError("Recovery follow-up requires a setup class")
                subprocess.run(["python3", args.between_recovery_script, serial, str(output)],
                               check=True, timeout=args.timeout)
            raw = ["-r"] if getattr(args, "raw_results", False) else []
            with capture_test_logcat(adb, serial, output, lambda: process.poll() is None):
                result = device("shell", "am", "instrument", "-w", *raw, "-e", "class", args.classes, *extras,
                                args.runner, timeout=args.timeout)
            (output / "instrumentation.txt").write_text(result)
            print(result, flush=True)
            try:
                if not summary_passed(result):
                    raise ValueError("Instrumentation did not report a nonempty passing JUnit suite")
                if raw:
                    require_passed(result)
            except ValueError as failure:
                (output / "failure-logcat.txt").write_text(device("logcat", "-d"))
                device("shell", "uiautomator", "dump", "/sdcard/helix-test-window.xml", timeout=30)
                (output / "failure-window.xml").write_text(device("shell", "cat", "/sdcard/helix-test-window.xml"))
                raise RuntimeError(str(failure)) from failure
            if getattr(args, "after_script", None):
                if process.poll() is not None:
                    raise RuntimeError("Owned emulator exited before follow-up")
                with (output / "follow-up.txt").open("w") as followup:
                    subprocess.run(["python3", args.after_script, serial, str(output)],
                                   stdout=followup, stderr=subprocess.STDOUT, check=True, timeout=args.timeout)
        except subprocess.CalledProcessError as error:
            (output / "command-failure.txt").write_text((error.stdout or "") + (error.stderr or ""))
            if process.poll() is None:
                try:
                    # Native crashes can leave non-UTF-8 bytes in logcat. Preserve the
                    # original bytes instead of hiding the primary failure with a decode error.
                    diagnostic = subprocess.run([adb, "-s", serial, "logcat", "-d"],
                                                capture_output=True, timeout=10, check=True)
                    (output / "command-failure-logcat.txt").write_bytes(diagnostic.stdout)
                except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as diagnostic_error:
                    (output / "diagnostic-failure.txt").write_text(str(diagnostic_error))
            raise
        except subprocess.TimeoutExpired as error:
            (output / "timeout.txt").write_text(str(error))
            raise
        finally:
            # Terminate only our process group; no broad adb emu kill or serial-based cleanup.
            if process.poll() is None:
                os.killpg(process.pid, signal.SIGTERM)
                try:
                    process.wait(timeout=20)
                except subprocess.TimeoutExpired:
                    os.killpg(process.pid, signal.SIGKILL)
                    process.wait(timeout=10)
            (output / "closed.json").write_text(json.dumps({"pid": process.pid, "exit": process.returncode}))
            for sig, handler in old_handlers.items():
                signal.signal(sig, handler)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--avd", required=True)
    parser.add_argument("--port", type=int, default=5598)
    parser.add_argument("--apk", required=True)
    parser.add_argument("--test-apk", required=True)
    parser.add_argument("--classes", required=True)
    parser.add_argument("--raw-results", action="store_true", help="Preserve per-test instrumentation status bundles")
    parser.add_argument("--recovery-setup-class")
    parser.add_argument("--recovery-setup-phase", default="setup", choices=("setup", "setup-running"))
    parser.add_argument("--between-recovery-script")
    parser.add_argument("--reboot-after-setup", action="store_true")
    parser.add_argument("--runner", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--timeout", type=int, default=900)
    parser.add_argument("--memory-mb", type=int, choices=(2048, 4096, 8192), default=2048)
    parser.add_argument("--cores", type=int, choices=(2, 4), default=2)
    parser.add_argument("--gpu", choices=("auto", "host", "software", "swiftshader", "swiftshader_indirect"),
                        default="auto", help="Graphics backend; use an explicit mode for controlled rendering comparisons")
    parser.add_argument("--density-dpi", type=int, choices=(400, 420, 640), default=420)
    parser.add_argument("--font-scale", type=float, choices=(1.0, 1.3, 1.5), default=1.0)
    parser.add_argument("--reverse-port", type=int)
    parser.add_argument("--clear-app-data", action="store_true")
    parser.add_argument("--clean-install", action="store_true", help="Remove only the two verified fixture packages on this owned emulator before installation")
    parser.add_argument("--grant-shared-storage", action="store_true")
    parser.add_argument("--airplane-mode", action="store_true",
                        help="Cut the network (disable wifi + data) for the offline scenario")
    parser.add_argument("--instrument-arg", action="append", default=[])
    parser.add_argument("--after-script", help="Run a checked Python follow-up on this owned serial before teardown")
    run(parser.parse_args())
