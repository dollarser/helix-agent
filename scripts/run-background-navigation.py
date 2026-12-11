"""Verify installed candidate identity, then exercise the original Shizuku session path."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import selectors
import subprocess
import tempfile
import time

from instrumentation_junit import require_passed, summary_passed

PACKAGE = 'com.hilex.agent.pro'
TEST = 'com.hilex.app.eval.BackgroundNavigationModelDeviceTest#chromeUrlAndSourceSettingsOnOriginalDisplay'
PERMITTED = {
    'getprop ro.boot.qemu.avd_name', 'cmd appops get com.android.chrome REQUEST_INSTALL_PACKAGES',
    'dumpsys activity activities', 'dumpsys activity recents',
}


def remaining(deadline):
    seconds = deadline - time.monotonic()
    if seconds <= 0:
        raise TimeoutError('Background navigation instrumentation exceeded its deadline')
    return seconds


def drive(command, log, capture, stop, timeout):
    deadline = time.monotonic() + timeout
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT) as proc:
        try:
            pending = b''
            with selectors.DefaultSelector() as selector:
                selector.register(proc.stdout, selectors.EVENT_READ)
                while selector.select(remaining(deadline)):
                    chunk = os.read(proc.stdout.fileno(), 65536)
                    if not chunk:
                        break
                    log.write(chunk)
                    log.flush()
                    lines = (pending + chunk).split(b'\n')
                    pending = lines.pop()
                    for line in lines:
                        match = re.fullmatch(rb'INSTRUMENTATION_STATUS: stream=NAVIGATION_CAPTURE ([a-f0-9-]{36}) (.+)', line.strip())
                        if match:
                            token, request = (part.decode('ascii') for part in match.groups())
                            if request not in PERMITTED:
                                raise ValueError('Unexpected host capture')
                            capture(token, request, deadline)
                else:
                    raise TimeoutError('Background navigation instrumentation exceeded its deadline')
            return proc.wait(timeout=remaining(deadline))
        except BaseException:
            proc.kill()
            stop()
            raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('serial')
    parser.add_argument('--timeout', type=int, default=1800, help='Instrumentation deadline in seconds')
    args = parser.parse_args()
    if args.timeout <= 0:
        parser.error('A positive timeout is required')
    adb = ['adb', '-s', args.serial]

    def output(*command):
        return subprocess.check_output(adb + list(command), text=True, timeout=30).strip()

    if output('emu', 'avd', 'name').splitlines() != ['Helix_API_36', 'OK'] or output('shell', 'getprop', 'ro.build.version.sdk') != '36':
        raise ValueError('Expected Helix_API_36 on API 36')
    repo = Path(__file__).resolve().parents[1]
    run = Path(tempfile.mkdtemp(prefix='background-navigation-', dir=repo / 'build'))
    print(run, flush=True)
    apks = repo / 'app/build/outputs/apk'
    files = {PACKAGE: apks / 'developer/debug/app-developer-debug.apk', PACKAGE + '.test': apks / 'androidTest/developer/debug/app-developer-debug-androidTest.apk'}
    expected = {}
    for name, path in files.items():
        with path.open('rb') as stream:
            expected[name] = hashlib.file_digest(stream, 'sha256').hexdigest()
    (run / 'expected.json').write_text(json.dumps(expected, indent=2))

    def verify(phase):
        hashes = {}
        for name in files:
            path = output('shell', 'pm', 'path', name)
            if not path.startswith('package:') or '\n' in path:
                raise ValueError('Expected a single installed APK')
            hashes[name] = output('shell', 'sha256sum', path.removeprefix('package:')).split()[0]
        (run / (phase + '.json')).write_text(json.dumps(hashes, indent=2))
        if hashes != expected:
            raise RuntimeError(f'Installed candidate identity changed at {phase}: {hashes}')

    def evidence_files():
        listing = subprocess.run(adb + ['shell', 'run-as', PACKAGE, 'ls', 'files/validation/emulator-acceptance'], text=True, capture_output=True, timeout=30)
        return {name for name in listing.stdout.splitlines() if name.startswith('navigation-') and name.endswith('.json')}

    def capture(token, request, deadline):
        data = subprocess.check_output(adb + ['exec-out', *request.split()], timeout=min(15, remaining(deadline)))
        name = 'cache/navigation-' + token
        subprocess.run(adb + ['shell', '-T', 'run-as', PACKAGE, 'sh', '-c', f"'cat > {name}.tmp && mv {name}.tmp {name}'"], input=data, check=True, timeout=min(15, remaining(deadline)))

    verify('before')
    prior_files = evidence_files()
    runner = f'{PACKAGE}.test/com.hilex.app.HelixAndroidJUnitRunner'
    instrument = ['am', 'instrument', '-w', '-r', '-e', 'class', TEST, '-e', 'helixRealModel', 'true', '-e', 'helixBackgroundNavigation', 'true', '-e', 'helix.preserveUserSettings', 'true', runner]
    try:
        path = run / 'instrument.txt'
        with path.open('wb') as log:
            status = drive(adb + ['shell', *instrument], log, capture, lambda: output('shell', 'am', 'force-stop', PACKAGE), args.timeout)
        raw = path.read_text()
        if status or not summary_passed(raw) or set(require_passed(raw)) != {tuple(TEST.split('#'))}:
            raise RuntimeError(f'Instrumentation did not pass. See {path}')
    finally:
        verify('after')
        for name in evidence_files() - prior_files:
            if Path(name).name != name:
                raise ValueError('Unexpected evidence name')
            payload = subprocess.check_output(adb + ['exec-out', 'run-as', PACKAGE, 'cat', 'files/validation/emulator-acceptance/' + name], timeout=30)
            (run / name).write_bytes(payload)


if __name__ == '__main__':
    main()
