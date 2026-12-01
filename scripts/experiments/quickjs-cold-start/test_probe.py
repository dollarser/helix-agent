import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location('cold_start_probe', Path(__file__).with_name('probe.py'))
probe = importlib.util.module_from_spec(spec)
spec.loader.exec_module(probe)


def trace(events):
    return '\n'.join(f' task-{tid} (  101) [002] .... {stamp}: {body}' for tid, stamp, body in events)


class MainThreadScheduleTest(unittest.TestCase):
    def test_measures_preemption_and_wakeup_excludes_sleep_and_filters_other_threads(self):
        sample = trace([
            (2, '0.100', 'sched_wakeup_new: comm=start pid=101 prio=100'),
            (2, '0.102', 'sched_wakeup: comm=start pid=101 prio=100'),
            (2, '0.104', 'sched_switch: prev_pid=2 prev_state=S ==> next_pid=101'),
            (101, '0.105', 'tracing_mark_write: B|101|bindApplication'),
            (101, '0.106', 'sched_switch: prev_pid=101 prev_state=R+ ==> next_pid=303'),
            (303, '0.111', 'sched_switch: prev_pid=303 prev_state=S ==> next_pid=101'),
            (101, '0.112', 'sched_switch: prev_pid=101 prev_state=S ==> next_pid=303'),
            (303, '0.122', 'sched_wakeup: comm=child pid=101 prio=100'),
            (303, '0.125', 'sched_switch: prev_pid=303 prev_state=S ==> next_pid=101'),
            (101, '0.128', 'tracing_mark_write: E'),
            (101, '0.130', 'tracing_mark_write: B|101|serviceBind:example'),
            (101, '0.132', 'tracing_mark_write: E'),
            (101, '0.200', 'sched_switch: prev_pid=101 prev_state=R ==> next_pid=303'),
        ])
        results = probe.main_thread_schedule(sample, ['101'])
        self.assertEqual({'101'}, set(results))
        row = results['101']
        self.assertTrue(row['reached_service_bind'])
        self.assertEqual((10, 12), (row['running_ms'], row['runnable_ms']))
        self.assertEqual([5, 4, 3], [item['ms'] for item in row['longest_waits']])
        self.assertEqual('bindApplication', row['longest_waits'][0]['phase'])

    def test_output_bounds_and_missing_data(self):
        events = []
        for i in range(15):
            events.extend([(2, f'0.{i:02d}0', 'sched_switch: prev_pid=2 prev_state=S ==> next_pid=101'),
                           (101, f'0.{i:02d}1', 'sched_switch: prev_pid=101 prev_state=R ==> next_pid=2')])
        events.append((7, '0.150', 'sched_switch: prev_pid=7 prev_state=S ==> next_pid=8'))
        rows = probe.main_thread_schedule(trace(events), ['101', '404'])
        self.assertEqual(8, len(rows['101']['longest_waits']))
        self.assertEqual(14, rows['101']['runnable_slices'])
        self.assertFalse(rows['101']['reached_service_bind'])
        self.assertEqual('runnable', rows['101']['at_trace_end']['state'])
        self.assertEqual(9, rows['101']['at_trace_end']['observed_ms'])
        self.assertEqual(0, rows['404']['running_slices'])


if __name__ == '__main__':
    unittest.main()
