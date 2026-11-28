import importlib.util
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
spec = importlib.util.spec_from_file_location('runtime_death', SCRIPTS / 'verify-proot-runtime-death.py')
driver = importlib.util.module_from_spec(spec)
spec.loader.exec_module(driver)
JOB = 'job_123456789abc'
MARKER = f"234 {JOB} exec-lc-a {'f' * 64} 12345"


def result(method, code=0):
    bundle = f'INSTRUMENTATION_STATUS: class={driver.CLASS}\nINSTRUMENTATION_STATUS: test={method}\n'
    return bundle + 'INSTRUMENTATION_STATUS_CODE: 1\n' + bundle + f'INSTRUMENTATION_STATUS_CODE: {code}\nINSTRUMENTATION_CODE: -1\n'


class IntegratedRuntimeDeathTest(unittest.TestCase):
    def test_refuses_missing_identity_multiple_pids_or_changed_private_process(self):
        for marker, live in [('', '234'), (MARKER, '234 345'), (MARKER, '345'), (MARKER.replace('234 ', '1 '), '1')]:
            with self.subTest(marker=marker, live=live):
                shell = Mock(return_value=live)
                with self.assertRaises(ValueError):
                    driver.kill_running(marker, shell)
                self.assertFalse(any('kill' in call.args[0] for call in shell.call_args_list))

    def test_kill_requires_checked_same_uid_exact_cmdline_and_propagates_failure(self):
        shell = Mock(side_effect=['234', subprocess.CalledProcessError(1, 'kill')])
        with self.assertRaises(subprocess.CalledProcessError):
            driver.kill_running(MARKER, shell)
        cmd = shell.call_args.args[0]
        for required in (f'run-as {driver.PACKAGE}', '/proc/234/cmdline', driver.PROCESS, '&& kill -9 234'):
            self.assertIn(required, cmd)

    def test_requires_the_selected_method_not_summary_skip_crash_or_other_method(self):
        for raw in ['OK (1 test)', result(driver.SETUP, -4), result(driver.VERIFY), result(driver.SETUP) + 'Process crashed']:
            with self.assertRaises(ValueError):
                driver.require_method(raw, driver.SETUP)

    def test_active_wake_locks_require_parseable_inventory_without_developer_owner(self):
        raw = "Wake Locks: size=1\n  PARTIAL_WAKE_LOCK 'service uid=999' ACQ=-1s (uid=10123 pid=52)\n\n"
        driver.check_wake_sample(raw, '999')
        for sample in [raw, raw.replace('size=1', 'size=2'), raw.replace('(uid=', '(unknown='), 'Permission denied']:
            with self.subTest(sample=sample), self.assertRaises(ValueError):
                driver.check_wake_sample(sample, '10123')

    def test_followup_passes_exact_original_job_only_after_observed_death(self):
        for code in [0, -2]:
            with tempfile.TemporaryDirectory() as folder, patch.dict('os.environ', ANDROID_HOME='/sdk'), \
                    patch.object(driver.subprocess, 'Popen') as popen, patch.object(driver.subprocess, 'run') as run, \
                    patch.object(driver.os, 'kill'), \
                    patch.object(driver.time, 'sleep'), \
                    patch.object(driver.subprocess, 'check_output', side_effect=[
                        'Helix_API_36', '', MARKER, 'Helix_API_36', '10042',
                        *['Wake Locks: size=0\n\nSuspend Blockers: size=1'] * 8, 'Helix_API_36', '234', '',
                    ]) as adb:
                (Path(folder) / 'owner.json').write_text('{"serial":"emulator-5622","pid":123,"avd":"Helix_API_36"}')
                def start(cmd, stdout, **kwargs):
                    stdout.write(result(driver.SETUP, code))
                    self.assertIn('emulator-5622', cmd)
                    self.assertIn(driver.CLASS + '#' + driver.SETUP, cmd)
                    proc = Mock()
                    proc.poll.side_effect = [None, 0]
                    proc.wait.return_value = 0
                    return unittest.mock.MagicMock(__enter__=Mock(return_value=proc))

                def query(cmd, stdout, **kwargs):
                    self.assertIn(driver.CLASS + '#' + driver.VERIFY, cmd)
                    self.assertEqual(cmd[cmd.index('job_id') + 1], JOB)
                    stdout.write(result(driver.VERIFY))

                popen.side_effect = start
                run.side_effect = query
                if code:
                    with self.assertRaises(ValueError):
                        driver.verify('emulator-5622', Path(folder))
                    run.assert_not_called()
                else:
                    driver.verify('emulator-5622', Path(folder))
                    run.assert_called_once()
                    commands = [call.args[0][-1] for call in adb.call_args_list]
                    self.assertEqual(commands[1], 'am force-stop ' + driver.PACKAGE)
                    self.assertEqual(commands.count('dumpsys power'), 8)
                    self.assertEqual(len(list(Path(folder).glob('proot-running-power-*.txt'))), 8)

    def test_integrated_and_focused_routes_both_require_the_followup(self):
        script = str(SCRIPTS / 'verify-integrated-runtimes.py')
        for flags in ([], ['--proot-death-only']):
            with patch.object(sys, 'argv', [script, '--avd', 'Helix_API_36', '--port', '5622', '--output', 'unused', *flags]), \
                    patch.object(subprocess, 'run') as run:
                runpy.run_path(script, run_name='__main__')
                args = run.call_args.args[0]
                self.assertEqual(args[args.index('--after-script') + 1], str(SCRIPTS / 'verify-proot-runtime-death.py'))
                classes = args[args.index('--classes') + 1].split(',')
                self.assertIn('--raw-results', args)
                self.assertEqual(args[args.index('--runner') + 1], driver.PACKAGE + '.test/com.helix.app.HelixAndroidJUnitRunner')
                missing = 'com.helix.app.proot.ProotRuntimeBindingE2eDeviceTest#missingRuntimeServiceIsStablyReported'
                self.assertEqual(missing in classes, not flags)
                self.assertEqual(len(classes) == 1, bool(flags))
