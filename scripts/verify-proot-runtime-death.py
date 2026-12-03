#!/usr/bin/env python3
"""Integrated runtime follow-up: kill only the live private process of the RUNNING Job."""
from pathlib import Path
import json
import os
import re
import subprocess
import sys
import time
import uuid

from candidate_identity import APPLICATION_IDS
from instrumentation_junit import require_passed

PACKAGE = APPLICATION_IDS["developer"]
RUNNER = PACKAGE + '.test/com.hilex.app.HelixAndroidJUnitRunner'
CLASS = 'com.hilex.app.proot.ProotLifecycleE2eDeviceTest'
SETUP = 'coldJobSucceedsThenRunningJobObservesPrivateProcessDeath'
VERIFY = 'phaseQueryTheOrphanedJobByJobId'
PROCESS = PACKAGE + ':proot'


def require_method(raw, method):
    if set(require_passed(raw)) != {(CLASS, method)}:
        raise ValueError(f'Expected exactly {CLASS}#{method}')


def kill_running(marker, shell):
    match = re.fullmatch(r'([1-9][0-9]*) (job_[0-9a-f]{12}) (exec-lc-[0-9a-f]+) ([0-9a-f]{64}) ([1-9][0-9]*)', marker)
    if not match:
        raise ValueError('Missing or invalid RUNNING Job identity')
    pid, job = match.group(1, 2)
    if int(pid) <= 1 or shell('pidof ' + PROCESS) != pid:
        raise ValueError('Expected exactly the original private process')
    # Same UID, exact cmdline checked at signal time. No package force-stop, root or wildcard kill.
    shell(f'''run-as {PACKAGE} sh -c 'test "$(tr -d "\\000" < /proc/{pid}/cmdline)" = "{PROCESS}" && kill -9 {pid}' ''')
    return job


def check_wake_sample(dump, uid):
    """Check the active lock list, not power history or the suspend blockers below it."""
    if not re.fullmatch(r'[1-9][0-9]*', uid):
        raise ValueError('Missing target UID')
    lines = dump.splitlines()
    headers = [(i, m) for i, line in enumerate(lines)
               if (m := re.fullmatch(r'Wake Locks: size=(\d+)', line.strip()))]
    if len(headers) != 1:
        raise ValueError('Missing or ambiguous active wake lock list')
    index, header = headers[0]
    locks = []
    for line in lines[index + 1:]:
        if not line.strip() or not line.startswith(' '):
            break
        locks.append(line)
    if len(locks) != int(header[1]):
        raise ValueError('Truncated or unsupported active wake lock list')
    for line in locks:
        owner = re.search(r"'[^\n]* \(uid=(\d+)\b", line)
        if not owner or owner[1] == uid:
            raise ValueError('Unknown owner or active wake lock owned by Developer UID')


def verify(serial, output):
    if not re.fullmatch(r'emulator-[0-9]+', serial):
        raise ValueError('Expected serial from the owned emulator runner')
    target = [str(Path(os.environ['ANDROID_HOME']) / 'platform-tools/adb'), '-s', serial]
    owner = json.loads((output / 'owner.json').read_text())

    def require_owner():
        if owner['serial'] != serial or owner['pid'] <= 1:
            raise ValueError('Owned emulator identity mismatch')
        os.kill(owner['pid'], 0)
        names = subprocess.check_output([*target, 'emu', 'avd', 'name'], text=True, timeout=10).splitlines()
        if names[:1] != [owner['avd']]:
            raise ValueError('Owned emulator AVD mismatch')

    require_owner()
    adb = [*target, 'shell']
    token = uuid.uuid4().hex
    marker = 'no_backup/proot-death-' + token

    def shell(command):
        return subprocess.check_output([*adb, command], text=True, timeout=10).strip()

    def instrument(method, *extra):
        return [*adb, 'am', 'instrument', '-w', '-r', '-e', 'class', CLASS + '#' + method,
                '-e', 'prootDeathRun', token, *extra, RUNNER]

    # Reset the integrated app once, before either test job exists. Never force-stop it at the death cut.
    shell('am force-stop ' + PACKAGE)
    setup = output / 'proot-death-setup.txt'
    with setup.open('x') as log, subprocess.Popen(instrument(SETUP), stdout=log, stderr=subprocess.STDOUT) as proc:
        try:
            until = time.monotonic() + 300
            while time.monotonic() < until and proc.poll() is None:
                identity = shell(f"run-as {PACKAGE} sh -c 'if test -f {marker}; then cat {marker}; fi'")
                if identity:
                    break
                time.sleep(0.25)
            else:
                raise RuntimeError('Setup did not publish its RUNNING identity; inspect proot-death-setup.txt')
            (output / 'proot-death-running.txt').write_text(identity + '\n')
            require_owner()
            uid = shell('run-as ' + PACKAGE + ' id -u')
            for sample in range(8):
                dump = shell('dumpsys power')
                (output / f'proot-running-power-{sample}.txt').write_text(dump + '\n')
                check_wake_sample(dump, uid)
                if sample < 7:
                    time.sleep(0.25)
            require_owner()
            job = kill_running(identity, shell)
            if proc.wait(timeout=60) != 0:
                raise RuntimeError('Runtime death setup failed')
        finally:
            if proc.poll() is None:
                proc.kill()
    require_method(setup.read_text(), SETUP)  # Includes positive Binder death observation, not just adb exit.
    verify_log = output / 'proot-death-query.txt'
    with verify_log.open('x') as log:
        subprocess.run(instrument(VERIFY, '-e', 'job_id', job), stdout=log, stderr=subprocess.STDOUT,
                       check=True, timeout=120)
    require_method(verify_log.read_text(), VERIFY)
    print(f'Reconciled original {job} after private process death')


if __name__ == '__main__':
    verify(sys.argv[1], Path(sys.argv[2]))
