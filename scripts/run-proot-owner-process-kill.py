#!/usr/bin/env python3
"""Kill a dedicated emulator's PRoot client owner; reconcile only its original synthetic Runtime Job."""
from candidate_identity import ADVANCED, instrumentation_runner, require_candidate_package, sdk_for_adb, verify_apk_target
import argparse
import hashlib
import json
import pathlib
import re
import shutil
import subprocess
import time

from android_process_control import kill_emulator_app, verify_emulator_signal_control


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--adb', default=shutil.which('adb'))
    parser.add_argument('--output', type=pathlib.Path, required=True)
    parser.add_argument('--kill-runtime', action='store_true', help='Signal both verified original processes before recovery')
    parser.add_argument('--apk', type=pathlib.Path, default=pathlib.Path('app/build/outputs/apk/developer/debug/app-developer-debug.apk'))
    parser.add_argument('--test-apk', type=pathlib.Path, default=pathlib.Path('app/build/outputs/apk/androidTest/developer/debug/app-developer-debug-androidTest.apk'))
    args = parser.parse_args()
    if not args.adb:
        parser.error('adb required')
    sdk = sdk_for_adb(args.adb)
    actual = verify_apk_target(sdk, args.apk, args.test_apk, instrumentation_runner(ADVANCED))
    require_candidate_package('developer', actual)
    base = [args.adb, '-s', args.serial]
    verify_emulator_signal_control(base)
    args.output.mkdir(parents=True, exist_ok=False)
    hashes = {}
    for pkg, path in [(ADVANCED, args.apk), (f'{ADVANCED}.test', args.test_apk)]:
        remote = subprocess.check_output(base + ['shell', 'pm', 'path', pkg], text=True).strip().removeprefix('package:')
        actual = subprocess.check_output(base + ['shell', 'sha256sum', remote], text=True).split()[0]
        assert actual == hashlib.sha256(pathlib.Path(path).read_bytes()).hexdigest(), pkg
        hashes[pkg] = actual
    records = []
    job = None
    boot_cmd = base + ['shell', 'cat', '/proc/sys/kernel/random/boot_id']
    boot = subprocess.check_output(boot_cmd, text=True).strip()
    for phase in ['prepare', *(['dual-recover', 'dual-final'] if args.kill_runtime else ['recover', 'recover-final'])]:
        log = args.output / f'proot-owner-{phase}.log'
        cmd = base + ['shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
            'com.hilex.app.proot.ProotOwnerProcessKillDeviceTest', '-e', 'proot.owner.phase', phase,
            instrumentation_runner(ADVANCED)]
        with log.open('w') as output:
            proc = subprocess.Popen(cmd, stdout=output, stderr=subprocess.STDOUT)
            if phase == 'prepare':
                # The owned fresh app installs its embedded RootFS before submitting the Job.
                deadline = time.monotonic() + 60
                match = None
                while time.monotonic() < deadline:
                    match = re.search(r'PROOT_OWNER_KILL_READY pid=(\d+) job=(job_[0-9a-f]{12}) marker=(files/workspaces/(?:app|managed)/(?:[\w-]+/)+started\.txt)(?=\s|$)', log.read_text())
                    if match or proc.poll() is not None:
                        break
                    time.sleep(.05)
                if not match:
                    raise RuntimeError(f'No ready Job boundary: {log}; inspect owned fixture before continuing')
                pid, job, started_path = match.groups()
                started = None
                until = time.monotonic() + 5
                while time.monotonic() < until:
                    started = subprocess.run(base + ['shell', 'run-as', ADVANCED, 'cat', started_path], capture_output=True, text=True)
                    if started.returncode == 0 and started.stdout.strip() == 'PROOT_OWNER_STARTED':
                        break
                    time.sleep(.05)
                assert started and started.returncode == 0 and started.stdout.strip() == 'PROOT_OWNER_STARTED', 'Guest shell did not write its start marker'
                runtime = subprocess.check_output(base + ['shell', 'pidof', f'{ADVANCED}:proot'], text=True).split()
                if args.kill_runtime:
                    app = ADVANCED
                    assert len(runtime) == 1 and runtime[0].isdigit() and int(runtime[0]) > 1
                    assert pid.isdigit() and int(pid) > 1 and pid != runtime[0]
                    assert subprocess.check_output(base + ['shell', 'pidof', app], text=True).split() == [pid]
                    subprocess.run(base + ['shell', 'su', '0', 'kill', '-9', pid, runtime[0]], check=True, timeout=5)
                else:
                    kill_emulator_app(base, ADVANCED, pid)
                proc.wait(timeout=10)
                assert 'shortMsg=Process crashed.' in log.read_text()
                if args.kill_runtime:
                    for name, original in [(app, pid), (app + ':proot', runtime[0])]:
                        check = subprocess.run(base + ['shell', 'pidof', name], capture_output=True, text=True, timeout=5)
                        assert check.returncode in (0, 1) and original not in check.stdout.split()
                records.append(dict(phase=phase, job=job, mainPid=int(pid), runtimePids=runtime, runtimeKilled=args.kill_runtime,
                                    guestStarted=True, marker=started_path, signal='SIGKILL', signalAuthority='emulator host su 0'))
            else:
                proc.wait(timeout=60 if args.kill_runtime else 15)
                text = log.read_text()
                assert 'OK (1 test)' in text, text
                found = re.search(r'PROOT_OWNER_RECOVERED state=(CANCELLED|ORPHANED) job=(job_[0-9a-f]{12})', text)
                assert found and found.group(2) == job
                if args.kill_runtime:
                    assert found.group(1) == 'ORPHANED' and f'job={job};acknowledged=false' in text
                records.append(dict(phase=phase, job=job, state=found.group(1), tests=1))
        assert subprocess.check_output(boot_cmd, text=True).strip() == boot
    result = dict(serial=args.serial, bootId=boot, installedApks=hashes, records=records,
                  scope='Production private-process PRoot client and guest shell, shared UID; no model service or ChatService/Goal binding')
    (args.output / 'result.json').write_text(json.dumps(result, indent=2)+'\n')
    print(json.dumps(result), flush=True)


if __name__ == '__main__':
    main()
