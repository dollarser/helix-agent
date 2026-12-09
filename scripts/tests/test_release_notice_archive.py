"""Check that sharing a license text preserves every original attribution path."""
import argparse
import io
import json
from tempfile import TemporaryDirectory
from pathlib import Path
import runpy
import unittest
from zipfile import ZipFile


class ReleaseNoticeArchiveTest(unittest.TestCase):
    recipe = runpy.run_path(str(Path(__file__).resolve().parents[1] / 'archive-release-notices.py'))

    def test_expected_version_is_a_canonical_numeric_triple(self):
        parse = self.recipe['release_version']
        self.assertEqual(parse('1.20.3'), '1.20.3')
        for value in ('', '1.2', '1.2.3\n', '01.2.3', '1.2.3-beta', '../1.2.3', '１.2.3'):
            with self.subTest(value=value), self.assertRaises(argparse.ArgumentTypeError):
                parse(value)

    def test_each_release_output_must_match_the_requested_version_and_channel(self):
        with TemporaryDirectory() as temp:
            dist = Path(temp)
            for channel in ('consumer', 'developer'):
                folder = dist/'apk'/channel/'release'
                folder.mkdir(parents=True)
                metadata = folder/'output-metadata.json'
                element = {'versionName': '1.20.3', 'outputFile': 'candidate.apk'}
                variant = channel + 'Release'
                def check(elements, name=variant):
                    metadata.write_text(json.dumps({'variantName': name, 'elements': elements}))
                    return self.recipe['release_apk'](dist, channel, '1.20.3')
                self.assertEqual(check([element]), folder/'candidate.apk')
                for elements, name in (([element], channel + 'Debug'), ([element, element], variant),
                                       ([dict(element, versionName='0.1.0')], variant),
                                       ([dict(element, outputFile='../candidate.apk')], variant)):
                    with self.subTest(channel=channel, elements=elements, name=name), self.assertRaises(ValueError):
                        check(elements, name)

    def test_shared_text_preserves_nested_origins_and_excludes_native_payloads(self):
        notices = self.recipe['Notices']()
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
