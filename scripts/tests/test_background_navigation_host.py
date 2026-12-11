import io
from pathlib import Path
import runpy
import subprocess
import sys
import unittest
from unittest.mock import Mock

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
drive = runpy.run_path(str(SCRIPTS / 'run-background-navigation.py'))['drive']


class BackgroundNavigationHostTest(unittest.TestCase):
    def test_unterminated_output_hits_deadline_and_stops_instrumentation(self):
        stop = Mock()
        log = io.BytesIO()
        with self.assertRaises(TimeoutError):
            drive([sys.executable, '-c', "import time; print('partial', end='', flush=True); time.sleep(10)"],
                  log, self.fail, stop, 1)
        stop.assert_called_once_with()
        self.assertEqual(log.getvalue(), b'partial')

    def test_closed_stdout_does_not_remove_process_deadline(self):
        stop = Mock()
        with self.assertRaises((TimeoutError, subprocess.TimeoutExpired)):
            drive([sys.executable, '-c', 'import os,time; os.close(1); os.close(2); time.sleep(10)'],
                  io.BytesIO(), self.fail, stop, 1)
        stop.assert_called_once_with()

    def test_capture_and_normal_exit(self):
        token = '0' * 36
        request = 'dumpsys activity recents'
        line = f'INSTRUMENTATION_STATUS: stream=NAVIGATION_CAPTURE {token} {request}'
        captured = []
        log = io.BytesIO()
        status = drive([sys.executable, '-c', f'print({line!r})'], log,
                       lambda key, cmd, deadline: captured.append((key, cmd)), self.fail, 5)
        self.assertEqual(status, 0)
        self.assertEqual(captured, [(token, request)])
        self.assertEqual(log.getvalue(), (line + '\n').encode())
