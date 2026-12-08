"""Check that sharing a license text preserves every original attribution path."""
import io
from pathlib import Path
import runpy
import unittest
from zipfile import ZipFile


class ReleaseNoticeArchiveTest(unittest.TestCase):
    def test_shared_text_preserves_nested_origins_and_excludes_native_payloads(self):
        recipe = Path(__file__).resolve().parents[1] / 'archive-release-notices.py'
        notices = runpy.run_path(str(recipe))['Notices']()
        jar = io.BytesIO()
        with ZipFile(jar, 'w') as archive:
            archive.writestr('META-INF/LICENSE', b'terms')
        aar = io.BytesIO()
        with ZipFile(aar, 'w') as archive:
            archive.writestr('classes.jar', jar.getvalue())
            archive.writestr('assets/asr-licenses/sherpa-Apache-2.0.txt', b'terms')
            archive.writestr('assets/tts-licenses/BUILD.txt', b'provenance')
            archive.writestr('assets/licenses/native.so', b'binary')
        notices.scan(aar, 'library.aar')
        self.assertEqual(set(notices.origins), {
            'library.aar!/classes.jar!/META-INF/LICENSE',
            'library.aar!/assets/asr-licenses/sherpa-Apache-2.0.txt',
            'library.aar!/assets/tts-licenses/BUILD.txt',
        })
        self.assertCountEqual(notices.files.values(), [b'terms', b'provenance'])
