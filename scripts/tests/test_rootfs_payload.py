"""Host-only tests for the encoded RootFS build input; no guest execution."""
import hashlib
import importlib.util
import json
import lzma
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("rootfs_payload", ROOT / "scripts/prepare-rootfs-payload.py")
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class RootfsPayloadTests(unittest.TestCase):
    def fixture(self, root):
        assets = root / "assets"
        (assets / "rootfs").mkdir(parents=True)
        (assets / 'proot/lib').mkdir(parents=True)
        for name in ('proot', 'loader', 'lib/libtalloc.so.2', 'lib/libandroid-shmem.so'):
            (assets / 'proot' / name).touch()
        (root / 'native-loader.so').touch()
        raw = b"locked content" * 100
        (assets / "rootfs/test.tar").write_bytes(raw)
        (assets / "runtime-lock.json").write_text(json.dumps({"components": [{
            "id": "alpine-rootfs", "url": "https://example.org/test.tar", "size": len(raw),
            "sha256": hashlib.sha256(raw).hexdigest(),
        }]}))
        return assets, raw

    def test_deterministic_single_xz_stream_preserves_locked_bytes(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            assets, raw = self.fixture(root)
            target = MODULE.prepare(assets, root / "output", root / 'native-loader.so')
            first = target.read_bytes()
            MODULE.prepare(assets, root / "output", root / 'native-loader.so')
            self.assertEqual(first, target.read_bytes())
            decoder = lzma.LZMADecompressor(memlimit=16 * 1024 * 1024)
            self.assertEqual(raw, decoder.decompress(first))
            self.assertEqual(lzma.CHECK_CRC32, decoder.check)
            self.assertTrue(decoder.eof)
            self.assertEqual(b"", decoder.unused_data)

    def test_bad_hash_preserves_previous_payload_and_cleans_temporary_file(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            assets, raw = self.fixture(root)
            target = MODULE.prepare(assets, root / "output", root / 'native-loader.so')
            previous = target.read_bytes()
            (assets / "rootfs/test.tar").write_bytes(b"x" * len(raw))
            with self.assertRaises(ValueError):
                MODULE.prepare(assets, root / "output", root / 'native-loader.so')
            self.assertEqual(previous, target.read_bytes())
            self.assertEqual([target], list(target.parent.iterdir()))

    def test_corrupt_encoded_payload_fails_before_replacing_output(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            assets, _ = self.fixture(root)
            loader = root / 'native-loader.so'
            target = MODULE.prepare(assets, root / 'output', loader)
            original = target.read_bytes()
            open_xz = lzma.open

            def open_corrupt_archive(path, mode):
                Path(path).write_bytes(b'invalid xz header')
                return open_xz(path, mode)

            with patch.object(MODULE.lzma, 'open', open_corrupt_archive), self.assertRaises(lzma.LZMAError):
                MODULE.prepare(assets, root / 'output', loader)
            self.assertEqual(original, target.read_bytes())
            self.assertEqual([target], list(target.parent.iterdir()))

    def test_duplicate_rootfs_lock_entries_are_ambiguous(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            assets, _ = self.fixture(root)
            lock = assets / 'runtime-lock.json'
            data = json.loads(lock.read_text())
            data['components'] *= 2
            lock.write_text(json.dumps(data))
            with self.assertRaisesRegex(ValueError, 'exactly one'):
                MODULE.prepare(assets, root / 'output', root / 'native-loader.so')

    def test_missing_runtime_inputs_prevent_packaging(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            assets, _ = self.fixture(root)
            loader = root / 'native-loader.so'
            for path in (loader, assets / 'proot/proot', assets / 'proot/loader',
                         assets / 'proot/lib/libtalloc.so.2', assets / 'proot/lib/libandroid-shmem.so'):
                with self.subTest(missing=path.name):
                    path.unlink()
                    with self.assertRaises(FileNotFoundError):
                        MODULE.prepare(assets, root / 'output', loader)
                    self.assertFalse((root / 'output').exists())
                    path.touch()

    def test_size_mismatch_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            assets, _ = self.fixture(root)
            (assets / "rootfs/test.tar").write_bytes(b"wrong")
            with self.assertRaises(ValueError):
                MODULE.prepare(assets, root / "output", root / 'native-loader.so')
            self.assertFalse((root / "output").exists())


if __name__ == "__main__":
    unittest.main()
