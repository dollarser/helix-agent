"""Exercise the public installer entry point with placeholder APKs and no device."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


SCRIPTS = Path(__file__).resolve().parents[1]
INSTALLER = 'accept-hxa-150-mcp-installer.sh'


class CandidateInstallerTest(unittest.TestCase):
    def test_wrong_pair_stops_before_adb(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            scripts = root / 'scripts'
            scripts.mkdir()
            for name in (INSTALLER, 'candidate_identity.py'):
                shutil.copy(SCRIPTS / name, scripts / name)
            sdk = root / 'sdk'
            analyzer = sdk / 'cmdline-tools/latest/bin/apkanalyzer'
            analyzer.parent.mkdir(parents=True)
            analyzer.write_text('#!/bin/sh\ncat "$3"\n')
            analyzer.chmod(0o755)
            adb = sdk / 'platform-tools/adb'
            adb.parent.mkdir()
            adb.write_text('#!/bin/sh\ntouch "$ADB_USED"\nexit 99\n')
            adb.chmod(0o755)
            marker = root / 'adb-used'
            apks = root / 'app/build/outputs/apk'
            app = apks / 'consumer/debug/app-consumer-debug.apk'
            test = apks / 'androidTest/consumer/debug/app-consumer-debug-androidTest.apk'
            for apk in (app, test):
                apk.parent.mkdir(parents=True)
            package = 'com.hilex.agent'
            runner = 'com.hilex.app.HelixAndroidJUnitRunner'
            for target, app_id, test_id, entry, expected in (
                (package, package, package + '.test', 'other.Runner', 'does not target'),
                ('com.hilex.agent.advanced', package, package + '.test', runner, 'does not target'),
                (package, package, 'com.hilex.agent.advanced.test', runner, 'Runner package'),
                ('com.helix.agent', 'com.helix.agent', package + '.test', runner, 'Expected consumer package'),
            ):
                with self.subTest(app=app_id, target=target, entry=entry, test=test_id):
                    app.write_text(f'<manifest package="{app_id}"/>')
                    test.write_text(f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" '
                                    f'package="{test_id}"><instrumentation android:name="{entry}" '
                                    f'android:targetPackage="{target}"/></manifest>')
                    result = subprocess.run(['bash', scripts / INSTALLER, 'emulator-5560'], capture_output=True,
                                            text=True, env=dict(os.environ, ANDROID_HOME=str(sdk), ADB_USED=str(marker)))
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(expected, result.stderr)
                    self.assertFalse(marker.exists())
