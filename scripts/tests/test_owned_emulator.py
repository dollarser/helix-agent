"""Fault checks for ownership rejection and instrumentation false greens; no real device access."""
import importlib.util
from pathlib import Path
from types import SimpleNamespace
import unittest
import tempfile
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("owned", Path(__file__).resolve().parents[1] / "run-owned-emulator.py")
owned = importlib.util.module_from_spec(spec)
spec.loader.exec_module(owned)


class RunnerTest(unittest.TestCase):
    def test_guest_resources_preserve_online_mask_and_kernel_memory(self):
        facts = {"/sys/devices/system/cpu/online": "0-1,4\n", "/proc/meminfo":
                 "MemTotal:        2532116 kB\nMemFree:           12345 kB\n"}
        self.assertEqual(owned.guest_resources(lambda _, __, path, timeout: facts[path]),
                         {"onlineCpus": "0-1,4", "memTotalKiB": 2532116})

    def test_missing_guest_facts_are_not_launch_defaults(self):
        failed = owned.subprocess.CalledProcessError(1, "cat")
        timeout = owned.subprocess.TimeoutExpired("cat", 5)
        for cpu, memory, expected in [("0-", "MemTotal: 100 kB", (None, 100)),
                                      ("0-1", "MemFree: 100 kB", ("0-1", None)),
                                      (failed, "MemTotal: 100 kB", (None, 100)),
                                      ("0", timeout, ("0", None)), (timeout, failed, (None, None))]:
            def device(_, __, path, timeout):
                value = cpu if path.endswith("online") else memory
                if isinstance(value, Exception):
                    raise value
                return value
            with self.subTest(cpu=cpu, memory=memory):
                self.assertEqual(owned.guest_resources(device), dict(zip(("onlineCpus", "memTotalKiB"), expected)))

    def test_optional_resource_probe_does_not_hide_lost_ownership(self):
        def device(*args, **kwargs):
            raise RuntimeError("Owned emulator exited")
        with self.assertRaisesRegex(RuntimeError, "Owned emulator exited"):
            owned.guest_resources(device)

    def test_clean_install_only_removes_exact_verified_packages(self):
        calls = []
        def device(*args):
            calls.append(args)
            if args[0] == "uninstall":
                return "Success\n"
            return "package:app.test.other\n" if args[-1] == "app.test" else "package:app\npackage:app.other\n"
        with tempfile.TemporaryDirectory() as directory:
            owned.clean_install_packages(device, "app", "app.test", Path(directory))
            self.assertEqual([call for call in calls if call[0] == "uninstall"], [("uninstall", "app")])
            self.assertEqual((Path(directory) / "uninstall-app.txt").read_text(), "Success\n")

    def test_clean_install_failure_cannot_continue_as_a_clean_candidate(self):
        def device(*args):
            return "Failure" if args[0] == "uninstall" else "package:app.test\n"
        with tempfile.TemporaryDirectory() as directory, self.assertRaisesRegex(RuntimeError, "did not remove"):
            owned.clean_install_packages(device, "app", "app.test", Path(directory))

    def verify_target(self, package="com.hilex.agent.advanced", target=None,
                      test_package="com.hilex.agent.advanced.test", runner=None):
        manifest = '<manifest package="' + package + '" />'
        test = ('<manifest xmlns:android="http://schemas.android.com/apk/res/android" '
                'package="' + test_package + '"><instrumentation android:name=".Runner" '
                'android:targetPackage="' + (target or package) + '" /></manifest>')
        with patch.object(owned.subprocess, "check_output", side_effect=[manifest, test]):
            return owned.verify_apk_target(Path("/fixture/sdk"), Path("app.apk"), Path("test.apk"),
                                           runner or test_package + "/.Runner")

    def test_integrated_product_target_matches(self):
        self.assertEqual(self.verify_target(), "com.hilex.agent.advanced")

    def test_retired_runtime_and_self_host_cannot_be_product_target(self):
        for package in ("com.helix.runtime.cli", "com.helix.runtime.cli.app.test",
                        "com.helix.runtime.proot", "com.helix.runtime.proot.app.test"):
            with self.subTest(package=package), self.assertRaisesRegex(ValueError, "integrated Helix APK"):
                self.verify_target(package=package)

    def test_wrong_flavor_or_runner_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "does not target"):
            self.verify_target(target="com.hilex.agent")
        with self.assertRaisesRegex(ValueError, "Runner package"):
            self.verify_target(runner="other.test/.Runner")
        with self.assertRaisesRegex(ValueError, "does not target"):
            self.verify_target(runner="com.hilex.agent.advanced.test/.Missing")

    def test_signal_control_rejects_preview_and_unknown_packages_before_adb(self):
        from android_process_control import kill_emulator_app

        with patch.object(owned.subprocess, "check_output") as probe, patch.object(owned.subprocess, "run") as run:
            for package in ("com.helix.agent", "com.helix.agent.developer", "com.other.app"):
                with self.subTest(package=package), self.assertRaises(ValueError):
                    kill_emulator_app(["adb", "-s", "emulator-5560"], package, 123)
            probe.assert_not_called()
            run.assert_not_called()

    def test_both_formal_packages_require_an_owned_pid_before_signalling(self):
        from android_process_control import kill_emulator_app

        base = ["adb", "-s", "emulator-5560"]
        for package in ("com.hilex.agent", "com.hilex.agent.advanced"):
            with self.subTest(package=package), patch.object(owned.subprocess, "check_output", side_effect=["0", "456"]), \
                    patch.object(owned.subprocess, "run") as run, self.assertRaisesRegex(RuntimeError, "PID"):
                kill_emulator_app(base, package, 123)
            run.assert_not_called()
            with patch.object(owned.subprocess, "check_output", side_effect=["0", "123"]), \
                    patch.object(owned.subprocess, "run", return_value=SimpleNamespace(stdout="")) as run:
                kill_emulator_app(base, package, 123)
            run.assert_any_call(base + ["shell", "su", "0", "kill", "-9", "123"], check=True, timeout=5)

    def test_other_library_targets_remain_supported(self):
        self.assertEqual(self.verify_target(package="com.helix.tools.browser.test",
                                           test_package="com.helix.tools.browser.test"),
                         "com.helix.tools.browser.test")

    @patch.dict(owned.os.environ, {"ANDROID_HOME": "/fixture/sdk"})
    @patch.object(owned.subprocess, "Popen")
    @patch.object(owned.subprocess, "check_output", return_value="List of devices attached\nemulator-5598\tdevice\n")
    def test_existing_serial_is_never_borrowed(self, check_output, launch):
        with self.assertRaisesRegex(RuntimeError, "Refusing existing device"):
            owned.run(SimpleNamespace(port=5598, reboot_after_setup=False))
        launch.assert_not_called()


if __name__ == "__main__":
    unittest.main()
