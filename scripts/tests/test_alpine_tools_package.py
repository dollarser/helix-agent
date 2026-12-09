#!/usr/bin/env python3
"""Exercise offline generation and fail-closed checks on the actual Alpine inputs."""
import hashlib
import json
from pathlib import Path
import runpy
import shutil
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
RUNTIME = ROOT / 'runtime/proot-app'
VENDOR = RUNTIME / 'vendor/alpine'
NOTICES = RUNTIME / 'src/main/assets/runtime/licenses'
PREPARE = runpy.run_path(str(ROOT / 'scripts/prepare-alpine-tools.py'))['prepare']


class AlpinePackageTests(unittest.TestCase):
    def test_clean_extraction_and_rebuild(self):
        lock = VENDOR / 'inputs.lock.json'
        expected = {entry['jni']: entry['sha256'] for package in json.loads(lock.read_text())['packages']
                    for entry in package['entries']}
        self.assertEqual({f'libhilex_alpine_{n}.so' for n in ('file', 'magic', 'mgc', 'jq', 'jqlib', 'onig')},
                         set(expected))
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / 'jni'
            for _ in range(2):
                PREPARE(lock, NOTICES, output)
                abi = output / 'arm64-v8a'
                self.assertEqual({p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in abi.iterdir()}, expected)
                (abi / 'libhilex_alpine_obsolete.so').touch()

    def test_corrupt_package_member_or_license_fails_before_writing(self):
        with tempfile.TemporaryDirectory() as tmp:
            vendor = Path(tmp) / 'vendor'
            shutil.copytree(VENDOR, vendor)
            lock = vendor / 'inputs.lock.json'
            for key in ('sha256', 'member', 'noticeSha256'):
                with self.subTest(key=key):
                    data = json.loads((VENDOR / lock.name).read_text())
                    last = data['packages'][-1]
                    record = last['entries'][0] if key == 'member' else last
                    record['sha256' if key == 'member' else key] = '0' * 64
                    lock.write_text(json.dumps(data))
                    out = Path(tmp) / 'jni'
                    with self.assertRaisesRegex(ValueError, 'SHA-256 mismatch'):
                        PREPARE(lock, NOTICES, out)
                    self.assertFalse(out.exists())


if __name__ == '__main__':
    unittest.main()
