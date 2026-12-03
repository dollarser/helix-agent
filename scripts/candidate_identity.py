"""Expected installed identities for Helix candidate acceptance."""

import argparse
import os
from pathlib import Path
import shutil
import subprocess
import xml.etree.ElementTree as ET


APPLICATION_IDS = {
    "consumer": "com.hilex.agent",
    "developer": "com.hilex.agent.advanced",
}

STANDARD = APPLICATION_IDS["consumer"]
ADVANCED = APPLICATION_IDS["developer"]


def instrumentation_runner(package):
    return f"{package}.test/com.hilex.app.HelixAndroidJUnitRunner"


def require_candidate_package(flavor, package):
    expected = APPLICATION_IDS[flavor]
    if package != expected:
        raise ValueError(f"Expected {flavor} package {expected}, found {package!r}")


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


def sdk_for_adb(adb):
    configured = os.environ.get("ANDROID_HOME")
    if configured:
        return Path(configured)
    return Path(shutil.which(adb) or adb).resolve().parent.parent


def verified_debug_package(flavor, sdk, apk_root):
    package = APPLICATION_IDS[flavor]
    app = apk_root / flavor / 'debug' / f'app-{flavor}-debug.apk'
    test = apk_root / 'androidTest' / flavor / 'debug' / f'app-{flavor}-debug-androidTest.apk'
    actual = verify_apk_target(sdk, app, test, instrumentation_runner(package))
    require_candidate_package(flavor, actual)
    return package


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description='Validate the Debug APK pair before installation.')
    parser.add_argument('flavor', choices=APPLICATION_IDS)
    args = parser.parse_args()
    print(verified_debug_package(args.flavor, Path(os.environ['ANDROID_HOME']),
                                 Path(__file__).resolve().parents[1] / 'app/build/outputs/apk'))
