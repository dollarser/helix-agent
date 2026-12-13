"""Run one Mobile Use journey on an owner-selected, already provisioned project emulator."""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import re
import shlex
import subprocess
import time
import uuid

from candidate_identity import ADVANCED as APP, instrumentation_runner, require_candidate_package, sdk_for_adb, verify_apk_target
from owned_acceptance import sha256
from instrumentation_junit import require_passed, summary_passed

CHROME = 'com.android.chrome'
WECHAT = 'com.tencent.mm'
OP = 'REQUEST_INSTALL_PACKAGES'
SERVICE = APP + '/com.hilex.extensions.mobileuse.automation.HelixAccessibilityService'
SERVICES = 'enabled_accessibility_services'
ENABLED = 'accessibility_enabled'
CASES = {
    'wechat': ('MobileUseWechatPilotDeviceTest', 'downloadAndInstallWechatWithRealModel'),
    'unknown-sources': ('MobileUseUnknownSourcesPilotDeviceTest', 'recoverChromeUnknownAppSourceWithRealModel'),
    'documents': ('MobileSelectionMenuDeviceTest', 'selectedFileExposesItsVisibleContextMenu'),
    'chrome-baseline': ('MobileUseWorkflowLearningDeviceTest', 'independentlyResetsChromeBetweenChats'),
    'chrome-workflow': ('MobileUseWorkflowLearningDeviceTest', 'learnsAndReusesFixtureWorkflow'),
}
PILOTS = {'wechat', 'unknown-sources'}


class Device:
    def __init__(self, serial):
        self.adb = ['adb', '-s', serial]

    def shell(self, *args):
        return subprocess.check_output(self.adb + ['shell', shlex.join(args)], timeout=30, text=True).strip()

    def setting(self, key):
        return self.shell('settings', 'get', 'secure', key)

    def set_setting(self, key, value):
        if value == 'null':
            self.shell('settings', 'delete', 'secure', key)
        else:
            self.shell('settings', 'put', 'secure', key, value)


def appop_mode(raw):
    empty = re.fullmatch(r'No operations\.(?:\nDefault mode: (allow|ignore|deny|default|foreground))?', raw.strip())
    if empty:
        return empty.group(1) or 'default'
    modes = re.findall(r'^REQUEST_INSTALL_PACKAGES:\s*(allow|ignore|deny|default|foreground)(?=[;\s]|$)', raw, re.M)
    if len(modes) != 1 or 'Uid mode:' in raw:
        raise ValueError(f'Unexpected Chrome app-op: {raw!r}')
    return modes[0]


def read_op(device):
    return device.shell('appops', 'get', CHROME, OP)


def set_op(device, mode):
    device.shell('appops', 'set', CHROME, OP, mode)
    if appop_mode(read_op(device)) != mode:
        raise RuntimeError('Chrome app-op readback failed')


def restore_ax(device, services, enabled):
    try:
        device.set_setting(SERVICES, services)
    finally:
        device.set_setting(ENABLED, enabled)
    if (device.setting(SERVICES), device.setting(ENABLED)) != (services, enabled):
        raise RuntimeError('Accessibility settings restoration failed')


def prepare_ax(device, cleanup):
    services, enabled = device.setting(SERVICES), device.setting(ENABLED)
    cleanup.callback(restore_ax, device, services, enabled)
    original = [] if services in ('null', '') else services.split(':')
    others = [component for component in original if component != SERVICE]
    if SERVICE in original:
        device.set_setting(SERVICES, ':'.join(others) or 'null')
        deadline = time.monotonic() + 15
        while True:
            states = [line for line in device.shell('dumpsys', 'accessibility').splitlines()
                      if line.strip().startswith(('Enabled services:', 'Crashed services:'))]
            if len(states) >= 2 and all(SERVICE not in line for line in states):
                break
            if time.monotonic() >= deadline:
                raise RuntimeError('Helix accessibility service did not unbind')
            time.sleep(.2)
    device.set_setting(SERVICES, ':'.join(others + [SERVICE]))
    device.set_setting(ENABLED, '1')


def prepare(device, args, cleanup):
    prepare_ax(device, cleanup)
    if args.case == 'unknown-sources':
        cleanup.callback(set_op, device, appop_mode(read_op(device)))
        set_op(device, 'deny')
        # Keep the calling activity visible for Android's Settings intent launch.
    if args.case == 'wechat':
        if device.shell('pm', 'list', 'packages', WECHAT).splitlines().count('package:' + WECHAT):
            if device.shell('pm', 'uninstall', WECHAT) != 'Success':
                raise RuntimeError('Could not remove previous WeChat fixture')
        device.shell('am', 'force-stop', 'com.google.android.packageinstaller')
        if not args.preserve_downloads:
            device.shell('sh', '-c', 'rm -f /sdcard/Download/weixin*.apk /sdcard/Download/WeChat*.apk')
        if not args.preserve_chrome and device.shell('pm', 'clear', CHROME) != 'Success':
            raise RuntimeError('Could not clear Chrome fixture')
        if args.preserve_downloads:
            device.shell('am', 'start', '-W', '-n', CHROME + '/org.chromium.chrome.browser.app.download.home.DownloadActivity')
        else:
            device.shell('input', 'keyevent', 'KEYCODE_HOME')


def capture(device, case, output):
    if case == 'wechat':
        png = subprocess.check_output(device.adb + ['exec-out', 'screencap', '-p'], timeout=15)
        if not png.startswith(b'\x89PNG\r\n\x1a\n') or not png.endswith(b'IEND\xaeB`\x82'):
            raise ValueError('Incomplete WeChat screenshot')
        (output / 'mobile-use-wechat-final.png').write_bytes(png)
        return {}
    raw = read_op(device)
    return {'chromeInstallAppOp': raw, 'permissionAllowed': appop_mode(raw) == 'allow'}


def capture_evidence(device, case, output, run):
    facts = capture(device, case, output)
    name = 'mobile-use-' + case + '-pilot.json'
    evidence = json.loads(device.shell('run-as', APP, 'cat', 'files/' + name))
    if evidence.get('hostRun') != run:
        raise ValueError('Stale pilot evidence')
    evidence.update(facts)
    (output / name).write_text(json.dumps(evidence, ensure_ascii=False, indent=2))
    return facts


def instrumentation_args(args, run):
    cls, method = CASES[args.case]
    extras = {'class': 'com.hilex.app.eval.' + cls + '#' + method, 'helixMobilePilotHostRun': run}
    if args.case in PILOTS:
        extras.update(helixRealModel='true')
    if args.case == 'wechat':
        extras['helixWechatPilot'] = 'true'
        if args.prompt is not None:
            extras['helixPilotPrompt'] = args.prompt
    elif args.case == 'unknown-sources':
        extras['helixUnknownSourcesPilot'] = 'true'
    elif args.case == 'documents':
        extras['helixSelectionMenu'] = 'true'
    else:
        extras['helixWorkflowTarget'] = args.chrome_target
        extras['helixCheckChromeBaseline' if args.case == 'chrome-baseline' else 'helixRealWorkflowLearning'] = 'true'
        extras['helixWorkflowRunId'] = run
    return ['am', 'instrument', '-w', '-r', *[x for k, v in extras.items() for x in ('-e', k, v)], instrumentation_runner(APP)]


def drive(device, args, output, run, cleanup):
    phases = ['prepare', 'capture'] if args.case in PILOTS else ['prepare']
    paths = [f'files/mobile-pilot-{run}-{phase}' for phase in phases]
    cleanup.callback(device.shell, 'run-as', APP, 'rm', '-f', *paths)
    log = output / 'instrumentation.log'
    facts = {}
    capture_error = None
    with log.open('w') as stream, subprocess.Popen(device.adb + ['shell', shlex.join(instrumentation_args(args, run))],
                                                   stdout=stream, stderr=subprocess.STDOUT) as proc:
        try:
            deadline = time.monotonic() + args.timeout if args.timeout is not None else None
            pending = list(zip(phases, paths))
            while proc.poll() is None:
                if deadline is not None and time.monotonic() >= deadline:
                    raise TimeoutError('Instrumentation exceeded its deadline')
                if pending:
                    phase, path = pending[0]
                    marker = f'INSTRUMENTATION_STATUS: stream=mobile-pilot-{run}-{phase}'
                    if marker in log.read_text().splitlines():
                        if phase == 'prepare':
                            prepare(device, args, cleanup)
                        else:
                            try:
                                facts = capture_evidence(device, args.case, output, run)
                            except (ValueError, OSError, subprocess.SubprocessError) as error:
                                # Release the test so its provider/session cleanup still runs.
                                capture_error = error
                        device.shell('run-as', APP, 'touch', path)
                        pending.pop(0)
                time.sleep(.2)
        finally:
            if proc.poll() is None:
                proc.kill()
                device.shell('am', 'force-stop', APP)
    raw = log.read_text()
    cls, method = CASES[args.case]
    cls = 'com.hilex.app.eval.' + cls
    if proc.returncode or pending or not summary_passed(raw) or set(require_passed(raw, classes=[cls])) != {(cls, method)}:
        raise ValueError(f'Incomplete {args.case} run; see {log}')
    if capture_error is not None:
        raise capture_error
    if args.case == 'unknown-sources' and facts['permissionAllowed'] is not True:
        raise ValueError('Chrome installation permission was not enabled')


def installed_hashes(device):
    hashes = {}
    for package in (APP, APP + '.test'):
        path = re.fullmatch(r'package:(/[^\r\n]+)', device.shell('pm', 'path', package))
        if not path:
            raise ValueError(f'Expected one installed APK for {package}')
        fields = device.shell('sha256sum', path[1]).split(maxsplit=1)
        if len(fields) != 2 or not re.fullmatch('[0-9a-f]{64}', fields[0]) or fields[1] != path[1]:
            raise ValueError(f'Invalid installed SHA-256 for {package}')
        hashes[package] = fields[0]
    return hashes


def run_candidate(device, args, output, run):
    receipt = {'hostRun': run, 'case': args.case, 'serial': args.serial, 'avd': args.avd, 'status': 'failed'}
    try:
        expected = {APP: sha256(args.app_apk), APP + '.test': sha256(args.test_apk)}
        receipt['candidateSha256'] = expected
        package = verify_apk_target(sdk_for_adb(device.adb[0]), args.app_apk, args.test_apk, instrumentation_runner(APP))
        require_candidate_package('developer', package)
        receipt['installedBeforeSha256'] = installed_hashes(device)
        if receipt['installedBeforeSha256'] != expected:
            raise ValueError('Installed APKs differ from the selected candidate before instrumentation')
        try:
            with ExitStack() as cleanup:
                drive(device, args, output, run, cleanup)
        finally:
            receipt['installedAfterSha256'] = installed_hashes(device)
            if receipt['installedAfterSha256'] != expected:
                raise ValueError('Installed APKs differ from the selected candidate after instrumentation')
        receipt['status'] = 'passed'
    finally:
        (output / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('case', choices=CASES)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--avd', required=True)
    parser.add_argument('--app-apk', required=True, type=Path)
    parser.add_argument('--test-apk', required=True, type=Path)
    parser.add_argument('--allow-real-model', action='store_true')
    parser.add_argument('--prompt')
    parser.add_argument('--preserve-downloads', action='store_true')
    parser.add_argument('--preserve-chrome', action='store_true')
    parser.add_argument('--chrome-target', choices=['chrome', 'chrome-address'], default='chrome')
    parser.add_argument('--timeout', type=int, help='Explicit wall-clock limit in seconds')
    args = parser.parse_args()
    if not re.fullmatch(r'emulator-\d+', args.serial):
        parser.error('A project emulator serial is required')
    if args.timeout is not None and args.timeout <= 0:
        parser.error('--timeout must be positive')
    if args.case in PILOTS | {'chrome-workflow'} and not args.allow_real_model:
        parser.error('This journey requires --allow-real-model')
    device = Device(args.serial)
    avd = subprocess.check_output(device.adb + ['emu', 'avd', 'name'], timeout=10, text=True).splitlines()
    if avd != [args.avd, 'OK'] or device.shell('getprop', 'ro.kernel.qemu') != '1':
        raise ValueError('Emulator identity mismatch')
    run = str(uuid.uuid4())
    output = Path(__file__).resolve().parents[1] / 'build/mobile-pilot' / run
    output.mkdir(parents=True)
    print(output, flush=True)
    run_candidate(device, args, output, run)


if __name__ == '__main__':
    main()
