"""After-script for run-owned-acceptance-emulator.py. Measure API 36 isolated process startup."""
import json
import os
from pathlib import Path
import re
import subprocess
import sys


PACKAGE = 'com.helix.agent.developer'
SERVICE = PACKAGE + ':helix_js:com.helix.runtime.quickjs.JsExecutionService:'
CASE = 'com.hilex.app.CodeJavascriptRunDeviceTest#gatewayDeliversOmittedNullAndStructuredInputToJavascript'
EVENT = re.compile(r'^\s*(\d+\.\d+).*?\b(am_proc_start|am_proc_bound|am_proc_died|am_anr)\s*:\s*\[\d+,(\d+),')


def processes(events):
    result = {}
    for line in events.splitlines():
        if SERVICE in line and (match := EVENT.match(line)):
            stamp, event, pid = match.groups()
            result.setdefault(pid, {})[event] = float(stamp)
    return result


def lifecycle(trace, pids):
    """ATrace main-thread synchronous spans (nested begin/end markers on the same TID)."""
    stacks = {pid: [] for pid in pids}
    result = {pid: {} for pid in pids}
    row = re.compile(r'-(\d+)\s+(?:\([^)]*\)\s*)?\[\d+\].*?\s(\d+\.\d+):\s+tracing_mark_write:\s*(.*)$')
    for line in trace.splitlines():
        match = row.search(line)
        if not match or match[1] not in stacks:
            continue
        pid, timestamp, marker = match.groups()
        if marker.startswith('B|'):
            fields = marker.split('|', 2)
            if len(fields) == 3:
                stacks[pid].append((float(timestamp), fields[2].split(':', 1)[0]))
        elif (marker == 'E' or marker.startswith('E|')) and stacks[pid]:
            begin, label = stacks[pid].pop()
            if label in ('bindApplication', 'serviceCreate', 'serviceBind'):
                result[pid].setdefault(label, []).append(round((float(timestamp) - begin) * 1000, 2))
    return result


def main_thread_schedule(trace, pids):
    """Count complete scheduler intervals up to the first serviceBind end for each main TID."""
    event = re.compile(r'\s(\d+\.\d+):\s+(sched_switch|sched_wakeup(?:_new)?|tracing_mark_write):\s*(.*)$')
    switch = re.compile(r'\bprev_pid=(\d+).*?prev_state=(\S+).*?next_pid=(\d+)')
    wake = re.compile(r'\bpid=(\d+)\b')
    tid = re.compile(r'-(\d+)\s+(?:\([^)]*\)\s*)?\[\d+\]')
    stacks = {pid: [] for pid in pids}
    states = {}
    origins = {}
    done = set()
    last_stamp = None
    results = {pid: dict(running_ms=0.0, runnable_ms=0.0, running_slices=0, runnable_slices=0,
                         longest_waits=[], reached_service_bind=False) for pid in pids}

    def transition(pid, state, stamp):
        if pid not in results or pid in done:
            return
        origin = origins.setdefault(pid, stamp)
        previous, start, phase = states.get(pid, (None, stamp, None))
        if state == previous:
            return  # A duplicate wakeup does not restart a runnable interval.
        row = results[pid]
        if previous in ('running', 'runnable') and stamp >= start:
            duration = (stamp - start) * 1000
            row[previous + '_ms'] += duration
            row[previous + '_slices'] += 1
            if previous == 'runnable':
                waits = row['longest_waits']
                waits.append(dict(start_ms=round((start - origin) * 1000, 3), ms=round(duration, 3), phase=phase))
                waits.sort(key=lambda w: w['ms'], reverse=True)
                del waits[8:]
        phase = next((s for s in reversed(stacks[pid]) if s), 'outside_lifecycle_spans')
        states[pid] = state, stamp, phase

    for line in trace.splitlines():
        match = event.search(line)
        if not match:
            continue
        stamp, kind, fields = match.groups()
        stamp = float(stamp)
        last_stamp = stamp
        if kind == 'sched_switch' and (m := switch.search(fields)):
            prev, status, nxt = m.groups()
            transition(prev, 'runnable' if status.startswith('R') else 'offcpu', stamp)
            transition(nxt, 'running', stamp)
        elif kind.startswith('sched_wakeup') and (m := wake.search(fields)):
            if states.get(m[1], (None,))[0] != 'running':
                transition(m[1], 'runnable', stamp)
        elif kind == 'tracing_mark_write' and (m := tid.search(line)) and m[1] in stacks:
            pid = m[1]
            if fields.startswith('B|'):
                label = fields.split('|', 2)[-1].split(':', 1)[0]
                stacks[pid].append(label if label in ('bindApplication', 'serviceCreate', 'serviceBind') else None)
            elif (fields == 'E' or fields.startswith('E|')) and stacks[pid]:
                if stacks[pid].pop() == 'serviceBind':
                    transition(pid, 'end', stamp)
                    done.add(pid)
                    results[pid]['reached_service_bind'] = True
    for pid, row in results.items():
        # An ANR can leave the thread runnable past the final event in the capture.
        # Keep that lower bound separate from closed intervals and their totals.
        if pid not in done and pid in states:
            state, start, phase = states[pid]
            row['at_trace_end'] = dict(state=state, phase=phase, start_ms=round((start - origins[pid]) * 1000, 3),
                                       observed_ms=round(max(0, last_stamp - start) * 1000, 3))
        for metric in ('running_ms', 'runnable_ms'):
            row[metric] = round(row[metric], 3)
    return results


def anr_main_frames(report, pid):
    """Keep class/method names only, and only from the matching isolated process."""
    blocks = re.split(r'(?m)(?=^----- pid )', report)
    for block in reversed(blocks):
        if not block.startswith(f'----- pid {pid} ') or not re.search(r'^Cmd line: ' + re.escape(SERVICE), block, re.M):
            continue
        thread = re.search(r'^"main"[^\n]*\n((?:[^\n]+\n)*)', block, re.M)
        if thread:
            return re.findall(r'^\s+at ([\w.$<>]+)\(', thread[1], re.M)[:32]
    return []


def measure(serial, out):
    owner = json.loads((out / 'owner.json').read_text())
    if serial != owner['serial'] or not re.fullmatch(r'emulator-\d+', serial):
        raise RuntimeError('The serial must identify the emulator owned by the invoking runner')
    adb = [str(Path(os.environ['ANDROID_HOME']) / 'platform-tools/adb'), '-s', serial]

    def run(*args, timeout=120):
        return subprocess.check_output(adb + list(args), text=True, timeout=timeout)

    if owner['avd'] not in run('emu', 'avd', 'name').splitlines() or run('shell', 'getprop', 'ro.build.version.sdk').strip() != '36':
        raise RuntimeError('Expected the original owned API 36 AVD')
    rows = []
    for iteration in range(6):
        since = run('shell', 'date', '+%s.%N').strip()
        run('shell', 'atrace', '--async_start', '-b', '32768', 'am', 'sched')
        try:
            result = run('shell', 'am', 'instrument', '-w', '-e', 'class', CASE,
                         PACKAGE + '.test/com.hilex.app.HelixAndroidJUnitRunner')
            passed = 'OK (1 test)' in result
            measurement = 'completed'
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as exc:
            passed = False
            measurement = type(exc).__name__
        finally:
            trace = run('shell', 'atrace', '--async_stop', 'am', 'sched')
        events = run('logcat', '-b', 'events', '-v', 'epoch', '-d', '-T', since, '-s', 'am_proc_start:I', 'am_proc_bound:I', 'am_proc_died:I', 'am_anr:I')
        pids = processes(events)
        spans = lifecycle(trace, pids)
        sched = main_thread_schedule(trace, pids)
        rows.append(dict(iteration=iteration + 1, instrumentation=measurement, passed=passed,
                         process_events=pids, main_thread_ms=spans, schedule=sched))
        anr_pids = [pid for pid, event in pids.items() if 'am_anr' in event]
        if anr_pids:
            report = run('shell', 'dumpsys', 'dropbox', '--print', 'data_app_anr', timeout=45)
            rows[-1]['anr_main_frames'] = {pid: anr_main_frames(report, pid) for pid in anr_pids}
        (out / 'quickjs-cold-start.json').write_text(json.dumps(rows, indent=2) + '\n')
        if not passed or len(pids) != 3 or any('am_anr' in e or 'am_proc_start' not in e or 'am_proc_bound' not in e for e in pids.values()):
            raise RuntimeError('Expected three successful, separately started and attached isolated processes')
        if any(not row['reached_service_bind'] or not row['running_slices'] for row in sched.values()):
            raise RuntimeError('Missing main-thread scheduler coverage before service binding')
        if any(set(values) != {'bindApplication', 'serviceCreate', 'serviceBind'} for values in spans.values()):
            labels = {label: sum(label in line for line in trace.splitlines()) for label in ('tracing_mark_write:', 'bindApplication', 'serviceCreate:', 'serviceBind:')}
            raise RuntimeError(f'Incomplete isolated-process lifecycle coverage; trace marker counts {labels}')
    print('Captured all three lifecycle spans in 18 successful isolated processes')


if __name__ == '__main__':
    measure(sys.argv[1], Path(sys.argv[2]))
