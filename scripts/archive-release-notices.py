#!/usr/bin/env python3
"""Package release notices offline after resolveReleaseNoticeInputs and the unsigned APK build.

./gradlew --offline --no-configuration-cache -I scripts/release-notices.init.gradle :app:resolveReleaseNoticeInputs
python3 -I scripts/archive-release-notices.py --version X.Y.Z DISTRIBUTION PUBLIC_INPUTS OUTPUT_DIRECTORY

PUBLIC_INPUTS holds the pinned runtime-assets-20260917 downloads (each in NAME.d/NAME).
"""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
CHANNELS = ('consumer', 'developer')
PUBLIC = {
    'helix-v0.0.6-third-party-notices.zip': 'fe246d53b42d30b5180f9044c88bd18bde4becc46012ea8a2a764bf4e8c1fe24',
    'alpine-source-manifest.json': 'e2a7be6d1741c11385592b9f73af327df86141280c984e3d866ecabfcf4d4f1f',
    'termux-runtime-source-manifest.json': 'b9f45c020a8407622ace8b92d3ef757a68fe9febf86be417e3a32306a4a4c162',
    'termux-runtime-licenses-notices.tar.gz': 'd64e69a0d433dc7409d1b49506576aa0bff28b1969ff3921f7554890c2ab4966',
}
NOTICE = re.compile(r'(?:^|/)(?:[^/]*(?:licen[cs]es?|notices?|copyright|copying)|authors|patents|about\.html|dependencies)(?:[./_-]|$)', re.I)


def notice_text(name):
    # License trees may contain extensionless COPYING, README or LICENSE-jsonhpp.
    return NOTICE.search(name) and (Path(name).suffix.lower() in ('', '.txt', '.md', '.html', '.htm') or Path(name).name == 'COPYING.LGPLv2.1')
JGIT_NOTICE = 'assets/licenses/JGit-about.html'


def sha(data):
    return hashlib.sha256(data).hexdigest()


def encoded(value):
    return (json.dumps(value, indent=2, ensure_ascii=False, sort_keys=True) + '\n').encode()


def require(condition, message):
    if not condition:
        raise ValueError(message)


class Notices:
    def __init__(self):
        self.files = {}
        self.origins = {}

    def record(self, origin, data):
        key = 'texts/' + sha(data)
        self.files[key] = data
        require(origin not in self.origins or self.origins[origin] == key, origin)
        self.origins[origin] = key

    def scan(self, archive, origin):
        with ZipFile(archive) as z:
            for entry in z.infolist():
                name = entry.filename
                if entry.is_dir():
                    continue
                if name.endswith('.jar'):
                    self.scan(io.BytesIO(z.read(entry)), origin + '!/' + name)
                elif notice_text(name):
                    self.record(origin + '!/' + name, z.read(entry))


def add_pom(coordinate, cache, files):
    group, name, version = coordinate.split(':')
    filename = f'{name}-{version}.pom'
    key = f'poms/{group}/{filename}'
    if key in files:
        return
    candidates = {p.read_bytes() for p in (cache/group/name/version).glob('*/' + filename)}
    require(len(candidates) == 1, 'Missing or ambiguous POM ' + coordinate)
    data = files[key] = candidates.pop()
    parent = ET.fromstring(data).find('{*}parent')
    if parent is not None:
        add_pom(':'.join(parent.findtext('{*}' + tag) for tag in ('groupId', 'artifactId', 'version')), cache, files)


def component(coordinate):
    group, name, version = coordinate.split(':')
    return dict(type='library', group=group, name=name, version=version, purl=f'pkg:maven/{group}/{name}@{version}')


def release_version(value):
    if not re.fullmatch(r'(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}', value):
        raise argparse.ArgumentTypeError('expected a release version X.Y.Z')
    return value


def release_apk(distribution, channel, version):
    folder = distribution/'apk'/channel/'release'
    meta = json.loads((folder/'output-metadata.json').read_text())
    element, = meta['elements']
    require(meta['variantName'] == channel + 'Release', f'Wrong release variant for {channel}')
    require(element['versionName'] == version, f'Expected {channel} release version {version}')
    filename = element['outputFile']
    require(Path(filename).name == filename and filename.endswith('.apk'), 'Expected an APK filename')
    return folder/filename


def collect(args):
    material = Notices()
    files = material.files
    inputs = json.loads((ROOT/'build/release-notices/inputs.json').read_text())
    cache = Path(os.environ.get('GRADLE_USER_HOME', Path.home()/'.gradle'))/'caches/modules-2/files-2.1'
    locked = dict(line.split('=', 1) for line in (ROOT/'app/gradle.lockfile').read_text().splitlines() if '=' in line and not line.startswith('#'))
    checked = set()
    artifact_hashes = {}
    for config, graph in inputs.items():
        expected = {key for key, scope in locked.items() if ':' in key and config in scope.split(',')}
        require(set(graph['modules']) == expected, 'Gradle lock mismatch ' + config)
        for coord in expected:
            add_pom(coord, cache, files)
        for artifact in graph['artifacts']:
            path = Path(artifact['path'])
            if path in checked:
                continue
            checked.add(path)
            origin = (artifact['module'] or 'local') + '/' + path.name
            artifact_hashes[origin] = sha(path.read_bytes())
            material.scan(path, origin)

    jgit, = inputs['helixJgit']['modules']
    upstream, = inputs['helixJgit']['artifacts']
    with ZipFile(upstream['path']) as z:
        about = z.read('about.html')
    require(about == (ROOT/'app/src/main'/JGIT_NOTICE).read_bytes(), 'Upstream JGit notice differs')
    for name, digest in PUBLIC.items():
        data = (args.public_inputs/(name + '.d')/name).read_bytes()
        require(sha(data) == digest, 'Pinned supplemental input changed ' + name)
        if name.endswith('.zip'):
            # Reuse only version-specific supplemental source and original terms.
            with ZipFile(io.BytesIO(data)) as z:
                for member in z.namelist():
                    if member.startswith(('upstream/', 'ndk-28.2.13676358/')) and not member.endswith('/'):
                        files[member] = z.read(member)
        else:
            files['runtime/' + name] = data

    files['THIRD_PARTY_NOTICES.md'] = (ROOT/'THIRD_PARTY_NOTICES.md').read_bytes()
    for name in ('LICENSE', 'config/jgit/README.md', 'config/jgit/AndroidInputStreams.java', 'config/jgit/reject-insecure-tls.gradle.kts'):
        files[name] = (ROOT/name).read_bytes()
    files['artifact-sha256.json'] = encoded(artifact_hashes)
    files['coreLibraryDesugaring.json'] = encoded(inputs['coreLibraryDesugaring']['modules'])
    apks = {}
    for channel in CHANNELS:
        graph = inputs[channel + 'ReleaseRuntimeClasspath']
        components = [component(coord) for coord in sorted(graph['modules'])]
        local = [Path(a['path']) for a in graph['artifacts'] if not a['module']]
        transformed, = (p for p in local if p.name.endswith('-helix-tls.jar'))
        speech, = (p for p in local if p.name == 'speech.aar')
        require(len(local) == 2, 'Unclassified local input')
        with ZipFile(transformed) as z:
            require(z.read('about.html') == about, 'Transformed JGit notice differs')
        for path, row in ((transformed, component(jgit)), (speech, dict(type='library', name='speech.aar'))):
            row['hashes'] = [{'alg': 'SHA-256', 'content': artifact_hashes['local/' + path.name]}]
            row['properties'] = [{'name': 'helix:fileInput', 'value': path.name}]
            components.append(row)
        files[channel + '-runtime-bom.json'] = encoded(dict(bomFormat='CycloneDX', specVersion='1.5', version=1, components=components))
        apk = release_apk(args.distribution, channel, args.version)
        apks[channel] = sha(apk.read_bytes())
        with ZipFile(apk) as z:
            require(z.read(JGIT_NOTICE) == about, 'APK lacks the current JGit notice')
            for entry in z.infolist():
                name = entry.filename
                media_metadata = name in {'assets/runtime/media/' + n for n in ('README.md', 'candidate.json', 'recipe.json', 'sources.json')}
                if not entry.is_dir() and (notice_text(name) or media_metadata or (name.startswith('assets/') and name.endswith('lock.json'))):
                    material.record(channel + '/' + name, z.read(entry))
    files['apk-sha256.json'] = encoded(apks)
    files['notice-index.json'] = encoded(material.origins)
    files['README.txt'] = f'''Hilex {args.version} Standard (consumer) and Pro (developer)\n\nEach runtime BOM lists the resolved pre-R8 graph, including platforms, plus local file inputs. The modified JGit hash identifies the transformed JAR. The upstream hash and other binary input hashes are in artifact-sha256.json. Core library desugaring is resolved separately. Original POMs and their parents retain the declared license metadata.\n\nnotice-index.json maps each original JAR/AAR or APK path to its verbatim copy under texts/. Identical bytes are stored once. APK hashes identify the candidates used for extraction. config/jgit documents the modifications. upstream/ includes exact-version desugaring source, supplementary licenses and QuickJS copyright headers. The NDK notices cover the build toolchain. See THIRD_PARTY_NOTICES.md and the packaged runtime notice texts for separate Alpine, Termux and Ready-AV1 corresponding-source downloads.\n'''.encode()
    return files


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--version', required=True, type=release_version, help='expected versionName of both release APKs')
    for name in ('distribution', 'public_inputs', 'output'):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    files = collect(args)
    args.output.mkdir(parents=True, exist_ok=True)
    archive = args.output/f'helix-v{args.version}-third-party-notices.zip'
    with tempfile.TemporaryDirectory(dir=args.output) as temp:
        candidate = Path(temp)/archive.name
        with ZipFile(candidate, 'w') as z:
            for name, data in sorted(files.items()):
                z.writestr(ZipInfo(name), data, compress_type=ZIP_DEFLATED)
        with ZipFile(candidate) as z:
            require(set(z.namelist()) == set(files), 'Incomplete ZIP')
            for name, expected in files.items():
                require(z.read(name) == expected, 'Readback mismatch ' + name)
        candidate.replace(archive)
    for channel in CHANNELS:
        name = channel + '-runtime-bom.json'
        (args.output/name).write_bytes(files[name])
    print(archive, sha(archive.read_bytes()))


if __name__ == '__main__':
    main()
