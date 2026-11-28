"""Host-only archive/integrity boundary tests; no network or Android device access."""
import importlib.util
import io
import json
from pathlib import Path
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import patch

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))


def load_recipe(filename):
    spec = importlib.util.spec_from_file_location(filename, SCRIPTS / filename)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


asr = load_recipe('build-asr-assets.py')
tts = load_recipe('build-tts-assets.py')
download = load_recipe('prepare-asr-download-assets.py')


class AsrAssetsTest(unittest.TestCase):
    def test_required_artifacts_include_runtime_licenses_and_locked_fixtures(self):
        notices = {'SOURCES.txt', 'sherpa-Apache-2.0.txt', 'onnxruntime-ThirdPartyNotices.txt',
                   'onnxruntime-LICENSE.txt', 'eigen-COPYING.MPL2.txt', 'kissfft-LICENSES-BSD-3-Clause.txt'}
        licenses = {'assets/asr-licenses/' + name for name in notices}
        self.assertLessEqual(licenses | {'asr-only.aar', 'test-assets/asr-test/0.wav'}, asr.required_outputs())
        for recipe, model, base, required in (
            (download, 'asr', 'test-assets/asr-model/', licenses | {'assets/asr-model-lock.json',
                                                                    'assets/asr-licenses/model-Apache-2.0.txt'}),
            (tts, 'tts', 'test-assets/tts-test/', {'speech.aar', 'assets/tts-model-lock.json',
                                                   'assets/tts-licenses/BUILD.txt', 'assets/tts-licenses/Melo-MIT.txt',
                                                   'assets/tts-licenses/sherpa-Apache-2.0.txt'}),
        ):
            models = json.loads((asr.ROOT / 'config' / model / 'model.lock.json').read_text())['files']
            self.assertLessEqual(required | {base + name for name in models}, recipe.required_outputs())

    def test_prepared_cache_requires_complete_outputs_and_matching_files(self):
        for recipe, output, signature in ((asr, 'BUILD', 'input_signature'), (tts, 'BUILD', 'signature'),
                                          (download, 'OUTPUT', 'inputs')):
            with self.subTest(recipe=recipe.__name__), tempfile.TemporaryDirectory() as folder:
                root = Path(folder)
                outputs = {}
                for name in recipe.required_outputs():
                    path = root / name
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_bytes(b'good')
                    outputs[name] = {'size': 4, 'sha256': asr.digest(path)}

                def record(entries):
                    (root / 'manifest.json').write_text(json.dumps({'inputs': 'locked', 'outputs': entries}))

                with patch.object(recipe, output, root), patch.object(recipe, signature, return_value='locked'):
                    record(outputs)
                    recipe.verify()
                    for name in outputs:
                        with self.subTest(omitted=name):
                            record({key: row for key, row in outputs.items() if key != name})
                            with self.assertRaisesRegex(ValueError, 'missing='):
                                recipe.verify()
                    for invalid in ({}, {'../outside': {}}, outputs | {'/outside': {}}):
                        record(invalid)
                        with self.assertRaises(ValueError):
                            recipe.verify()
                    record(outputs)
                    extra = root / 'test-assets/stale.bin'
                    extra.touch()
                    with self.assertRaisesRegex(ValueError, 'Unexpected prepared asset'):
                        recipe.verify()
                    extra.unlink()
                    with patch.object(recipe, signature, return_value='changed'):
                        with self.assertRaises(ValueError):
                            recipe.verify()
                    path = root / sorted(outputs)[0]
                    path.write_bytes(b'evil')
                    with self.assertRaises(ValueError):
                        recipe.verify()
                    path.unlink()
                    with self.assertRaises(ValueError):
                        recipe.verify()

    def test_tts_signature_tracks_asr_recipe_and_prepared_manifest(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(tts.asr, 'BUILD', Path(folder)):
            recipe = Path(folder) / 'recipe.py'
            manifest = Path(folder) / 'manifest.json'
            recipe.write_text('original')
            manifest.write_text('{}')
            with patch.object(tts.asr, '__file__', str(recipe)):
                original = tts.signature()
                recipe.write_text('changed')
                self.assertNotEqual(original, tts.signature())
                recipe.write_text('original')
                manifest.write_text('{"outputs": {}}')
                self.assertNotEqual(original, tts.signature())

    def test_rejects_archive_traversal(self):
        for name in ('../escape', '/absolute', 'root/../escape'):
            with self.assertRaises(ValueError):
                asr.safe_relative(name)

    def test_source_archive_rejects_unsafe_members_without_writing_outside_root(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            archive = root / 'source.tar.gz'
            with tarfile.open(archive, 'w:gz') as target:
                info = tarfile.TarInfo('source/../escape')
                info.size = 4
                target.addfile(info, io.BytesIO(b'bad!'))
            with self.assertRaises(ValueError):
                asr.unpack_source(archive, root / 'out')
            self.assertFalse((root / 'escape').exists())

    def test_source_restore_preserves_good_files_and_repairs_changed_input(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            archive = root / 'source.tar.gz'
            with tarfile.open(archive, 'w:gz') as target:
                info = tarfile.TarInfo('source/CMakeLists.txt')
                info.size = 4
                target.addfile(info, io.BytesIO(b'good'))
            output = root / 'out'
            asr.unpack_source(archive, output)
            modified = (output / 'CMakeLists.txt').stat().st_mtime_ns
            asr.unpack_source(archive, output)
            self.assertEqual(modified, (output / 'CMakeLists.txt').stat().st_mtime_ns)
            (output / 'CMakeLists.txt').write_bytes(b'bad')
            asr.unpack_source(archive, output)
            self.assertEqual(b'good', (output / 'CMakeLists.txt').read_bytes())


if __name__ == '__main__':
    unittest.main()
