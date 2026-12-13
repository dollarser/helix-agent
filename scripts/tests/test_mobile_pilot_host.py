import importlib.util
import json
from contextlib import ExitStack, redirect_stderr
from io import StringIO
from pathlib import Path
import shlex
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
spec = importlib.util.spec_from_file_location('mobile_pilot', SCRIPTS / 'run-mobile-pilot.py')
pilot = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pilot)
RUN = '28ef1f68-ebda-495e-9cc5-cae993f816f6'
PNG = b'\x89PNG\r\n\x1a\nfixtureIEND\xaeB`\x82'


class Fixture:
    adb = ['offline-adb']

    def __init__(self, case, *, prior='null', allow=True, crash=False, stale=False, preserve=False):
        self.args = SimpleNamespace(case=case, preserve_downloads=preserve, preserve_chrome=preserve,
                                    prompt='word; $(literal)', timeout=None, chrome_target='chrome')
        self.initial = {pilot.SERVICES: prior, pilot.ENABLED: '1' if prior != 'null' else '0'}
        self.settings = self.initial.copy()
        self.mode = 'ignore'
        self.allow, self.crash, self.stale = allow, crash, stale
        self.commands = []
        self.returncode = None

    def setting(self, key):
        return self.settings[key]

    def set_setting(self, key, value):
        self.settings[key] = value

    def shell(self, *args):
        self.commands.append(args)
        if args[:2] == ('appops', 'get'):
            return f'REQUEST_INSTALL_PACKAGES: {self.mode}; time=+10m ago'
        if args[:2] == ('appops', 'set'):
            self.mode = args[-1]
        elif args[:2] == ('dumpsys', 'accessibility'):
            return 'Enabled services: other\nCrashed services: none'
        elif args[:3] == ('pm', 'list', 'packages'):
            return 'package:' + pilot.WECHAT
        elif args[:2] in [('pm', 'uninstall'), ('pm', 'clear')]:
            return 'Success'
        elif args[:3] == ('run-as', pilot.APP, 'cat'):
            return json.dumps({'hostRun': 'old' if self.stale else RUN, 'failure': None})
        elif args[:3] == ('run-as', pilot.APP, 'touch'):
            if args[-1].endswith('-prepare'):
                assert pilot.SERVICE in self.settings[pilot.SERVICES].split(':')
                if self.args.case == 'unknown-sources':
                    assert self.mode == 'deny'
                    if self.allow:
                        self.mode = 'allow'
                if self.args.case in pilot.PILOTS:
                    self.phase('capture')
                    return ''
            self.emit(f'INSTRUMENTATION_STATUS: class={self.cls}\nINSTRUMENTATION_STATUS: test={self.method}\n'
                      'INSTRUMENTATION_STATUS_CODE: 0\n' + ('Process crashed' if self.crash else 'OK (1 test)\nINSTRUMENTATION_CODE: -1'))
            self.returncode = 0
        return ''

    def emit(self, text):
        self.stdout.write(text + '\n')
        self.stdout.flush()

    def phase(self, name):
        self.emit(f'INSTRUMENTATION_STATUS: stream=mobile-pilot-{RUN}-{name}\nINSTRUMENTATION_STATUS_CODE: 2')

    def process(self, command, stdout, stderr):
        assert command[:2] == self.adb + ['shell']
        fields = shlex.split(command[-1])
        if self.args.case == 'wechat':
            assert fields[fields.index('helixPilotPrompt') + 1] == self.args.prompt
        self.cls, self.method = fields[fields.index('class') + 1].split('#')
        self.stdout = stdout
        self.emit(f'INSTRUMENTATION_STATUS: class={self.cls}\nINSTRUMENTATION_STATUS: test={self.method}\nINSTRUMENTATION_STATUS_CODE: 1')
        self.phase('prepare')
        return self

    def __enter__(self):
        return self

    def __exit__(self, *_):
        pass

    def poll(self):
        return self.returncode

    def kill(self):
        self.returncode = -9


class MobilePilotHostTest(unittest.TestCase):
    def drive(self, fixture, directory):
        def screenshot(command, timeout):
            self.assertEqual(command, fixture.adb + ['exec-out', 'screencap', '-p'])
            return PNG

        with patch.object(pilot.subprocess, 'Popen', fixture.process), \
                patch.object(pilot.subprocess, 'check_output', screenshot), \
                patch.object(pilot.time, 'sleep'), ExitStack() as cleanup:
            pilot.drive(fixture, fixture.args, directory, RUN, cleanup)

    def test_built_in_model_pilots_do_not_request_local_provider_port(self):
        for case in pilot.PILOTS:
            with self.subTest(case=case):
                args = Fixture(case).args
                fields = pilot.instrumentation_args(args, RUN)
                self.assertEqual(fields[fields.index('helixRealModel') + 1], 'true')
                self.assertNotIn('helixPilotProviderPort', fields)

    def test_real_model_requires_opt_in_and_rejects_local_provider_port(self):
        for case in pilot.PILOTS | {'chrome-workflow'}:
            for flags in ([], ['--allow-real-model', '--provider-port', '1234']):
                with self.subTest(case=case, flags=flags), patch.object(pilot, 'Device') as device:
                    argv = ['run-mobile-pilot.py', case, '--serial', 'emulator-5554', '--avd', 'fixture',
                            '--app-apk', 'app.apk', '--test-apk', 'test.apk', *flags]
                    with patch.object(sys, 'argv', argv), redirect_stderr(StringIO()), self.assertRaises(SystemExit) as exit_:
                        pilot.main()
                    self.assertEqual(exit_.exception.code, 2)
                    device.assert_not_called()

    def test_candidate_pair_and_receipt_for_each_outcome(self):
        packages = (pilot.APP, pilot.APP + '.test')
        cases = [('pass', None), ('crash', None)] + [(phase, pkg) for phase in ('before', 'after') for pkg in packages]
        for phase, changed in cases:
            with self.subTest(phase=phase, changed=changed), tempfile.TemporaryDirectory() as temp:
                directory = Path(temp)
                fixture = Fixture('documents')
                args = fixture.args
                args.serial, args.avd = 'emulator-5554', 'fixture'
                args.app_apk, args.test_apk = directory / 'app.apk', directory / 'test.apk'
                args.app_apk.write_bytes(b'app candidate')
                args.test_apk.write_bytes(b'test candidate')
                expected = dict(zip(packages, map(pilot.sha256, (args.app_apk, args.test_apk))))
                installed = expected.copy()
                if phase == 'before':
                    installed[changed] = '0' * 64
                before = installed.copy()

                def shell(command, *fields):
                    if command == 'pm' and fields == ('path', fields[-1]) and fields[-1] in packages:
                        return 'package:/' + fields[-1]
                    if command == 'sha256sum':
                        return installed[fields[0][1:]] + '  ' + fields[0]
                    self.fail((command, fields))

                def drive(device, args, output, run, cleanup):
                    if phase == 'after':
                        cleanup.callback(installed.update, {changed: '0' * 64})
                    if phase == 'crash':
                        raise ValueError('runner failed')

                with patch.object(fixture, 'shell', shell), patch.object(pilot, 'verify_apk_target', return_value=pilot.APP), \
                        patch.object(pilot, 'drive', side_effect=drive) as runner:
                    if phase == 'pass':
                        pilot.run_candidate(fixture, args, directory, RUN)
                    else:
                        with self.assertRaisesRegex(ValueError, 'runner failed' if phase == 'crash' else phase):
                            pilot.run_candidate(fixture, args, directory, RUN)
                    self.assertEqual(runner.call_count, 0 if phase == 'before' else 1)
                receipt = json.loads((directory / 'receipt.json').read_text())
                self.assertEqual(receipt['hostRun'], RUN)
                self.assertEqual(receipt['status'], 'passed' if phase == 'pass' else 'failed')
                self.assertEqual(receipt['candidateSha256'], expected)
                self.assertEqual(receipt['installedBeforeSha256'], before)
                self.assertEqual(receipt.get('installedAfterSha256'), None if phase == 'before' else installed)

    def test_missing_or_split_installed_apk_and_malformed_digest_fail(self):
        fixture = Fixture('documents')
        for outputs in ([''], ['package:/base.apk\npackage:/split.apk'], ['package:/base.apk', 'invalid']):
            with self.subTest(outputs=outputs), patch.object(fixture, 'shell', side_effect=outputs), self.assertRaises(ValueError):
                pilot.installed_hashes(fixture)

    def test_all_methods_restore_initially_disabled_accessibility(self):
        for case in pilot.CASES:
            with self.subTest(case=case), tempfile.TemporaryDirectory() as temp:
                directory = Path(temp)
                fixture = Fixture(case)
                self.drive(fixture, directory)
                self.assertEqual(fixture.settings, fixture.initial)
                self.assertEqual(fixture.mode, 'ignore')
                if case == 'unknown-sources':
                    evidence = json.loads((directory / 'mobile-use-unknown-sources-pilot.json').read_text())
                    self.assertTrue(evidence['permissionAllowed'])
                    self.assertNotIn(('input', 'keyevent', 'KEYCODE_HOME'), fixture.commands)
                if case == 'wechat':
                    self.assertEqual((directory / 'mobile-use-wechat-final.png').read_bytes(), PNG)
                    self.assertIn(('pm', 'clear', pilot.CHROME), fixture.commands)
                    self.assertIn(('pm', 'uninstall', pilot.WECHAT), fixture.commands)

    def test_preserves_chrome_downloads_and_other_services(self):
        fixture = Fixture('wechat', preserve=True, prior='example/.Other:' + pilot.SERVICE)
        with tempfile.TemporaryDirectory() as temp:
            self.drive(fixture, Path(temp))
        self.assertEqual(fixture.settings, fixture.initial)
        self.assertNotIn(('pm', 'clear', pilot.CHROME), fixture.commands)
        self.assertFalse(any(cmd[0] == 'sh' for cmd in fixture.commands))
        self.assertTrue(any(cmd[:3] == ('am', 'start', '-W') for cmd in fixture.commands))

    def test_explicit_deadline_stops_run_and_restores_settings(self):
        fixture = Fixture('unknown-sources')
        fixture.args.timeout = 1
        with tempfile.TemporaryDirectory() as temp, patch.object(pilot.time, 'monotonic', side_effect=[0, 0, 2]):
            with self.assertRaises(TimeoutError):
                self.drive(fixture, Path(temp))
        self.assertIn(('am', 'force-stop', pilot.APP), fixture.commands)
        self.assertEqual(fixture.settings, fixture.initial)
        self.assertEqual(fixture.mode, 'ignore')

    def test_failed_effect_stale_evidence_and_runner_crash_fail_and_restore(self):
        for options in [{'allow': False}, {'stale': True}, {'crash': True}]:
            with self.subTest(options=options), tempfile.TemporaryDirectory() as temp:
                fixture = Fixture('unknown-sources', **options)
                with self.assertRaises(ValueError):
                    self.drive(fixture, Path(temp))
                self.assertEqual(fixture.settings, fixture.initial)
                self.assertEqual(fixture.mode, 'ignore')

    def test_malformed_or_uid_wide_appop_is_not_restored_as_a_guessed_mode(self):
        self.assertEqual(pilot.appop_mode('No operations.'), 'default')
        self.assertEqual(pilot.appop_mode('No operations.\nDefault mode: default'), 'default')
        for raw in ['', 'allow', 'Uid mode: REQUEST_INSTALL_PACKAGES: allow\nREQUEST_INSTALL_PACKAGES: deny']:
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                pilot.appop_mode(raw)
