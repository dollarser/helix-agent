#!/usr/bin/env python3
"""Build pinned ASR JNI/licenses and a public audio fixture; weights are prepared separately."""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import shutil
import subprocess
import tarfile
import zipfile

from ci.fetch_locked_asset import fetch, matches

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / 'build/asr'
LOCK = ROOT / 'config/asr/dependencies.lock.json'
ABIS = ('arm64-v8a', 'x86_64')


DEPENDENCY_NOTICES = {
    'kaldi_native_fbank': ['LICENSE'], 'kaldi_decoder': ['LICENSE'], 'kaldifst': ['LICENSE'],
    'openfst': ['COPYING', 'AUTHORS'], 'simple-sentencepiece': ['LICENSE'],
    'kissfft': ['COPYING', 'LICENSES/BSD-3-Clause'], 'json': ['LICENSE.MIT'],
    'eigen': ['COPYING.MPL2', 'COPYING.BSD', 'COPYING.MINPACK', 'COPYING.APACHE', 'COPYING.README'],
}


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def safe_relative(name):
    path = PurePosixPath(name)
    if path.is_absolute() or '..' in path.parts or not path.parts:
        raise ValueError('Unsafe archive member: ' + name)
    return Path(*path.parts)


def unpack_source(archive, destination):
    with tarfile.open(archive) as source:
        for member in source:
            relative = safe_relative(member.name)
            if member.isfile():
                output = destination / Path(*relative.parts[1:])
                output.parent.mkdir(parents=True, exist_ok=True)
                content = source.extractfile(member).read()
                if not output.is_file() or output.read_bytes() != content:
                    output.write_bytes(content)


def input_signature():
    return {'lock': digest(LOCK), 'recipe': digest(Path(__file__)),
            'notices': {p.name: digest(p) for p in sorted((ROOT / 'config/asr/notices').glob('*.txt'))}}


def license_outputs():
    names = {'SOURCES.txt', 'sherpa-Apache-2.0.txt'}
    names.update(p.name for p in (ROOT / 'config/asr/notices').glob('*.txt'))
    for dependency, paths in DEPENDENCY_NOTICES.items():
        names.update(dependency + '-' + path.replace('/', '-') + '.txt' for path in paths)
    return {'assets/asr-licenses/' + name for name in names}


def required_outputs():
    return license_outputs() | {'asr-only.aar', 'test-assets/asr-test/0.wav'}


def verify_outputs(root, outputs, required):
    if not isinstance(outputs, dict):
        raise ValueError('Expected a speech manifest output map')
    missing = sorted(required - outputs.keys())
    unexpected = sorted(outputs.keys() - required)
    if missing or unexpected:
        raise ValueError(f'Speech manifest paths differ: missing={missing}, unexpected={unexpected}')
    # Gradle packages these directories wholesale, including files absent from the manifest.
    for folder in ('assets', 'test-assets'):
        for path in (root / folder).rglob('*'):
            if path.is_symlink() or (path.is_file() and path.relative_to(root).as_posix() not in required):
                raise ValueError('Unexpected prepared asset: ' + str(path))
    for name in sorted(required):
        path = root / name
        if path.resolve() != root.resolve() / name or not matches(path, outputs[name]['sha256'], outputs[name]['size']):
            raise ValueError('Missing or modified speech output: ' + name)


def verify():
    manifest = json.loads((BUILD / 'manifest.json').read_text())
    if manifest['inputs'] != input_signature():
        raise ValueError('ASR input lock/recipe changed; run python3 scripts/build-asr-assets.py')
    verify_outputs(BUILD, manifest['outputs'], required_outputs())
    print('ASR JNI/audio/attribution integrity verified (host-only)')


def package_runtime():
    output = BUILD / 'asr-only.aar'
    with zipfile.ZipFile(BUILD / 'sherpa.aar') as original, zipfile.ZipFile(output, 'w', zipfile.ZIP_DEFLATED) as target:
        for name in ('AndroidManifest.xml', 'classes.jar', 'R.txt', 'META-INF/com/android/build/gradle/aar-metadata.properties'):
            target.writestr(name, original.read(name))
        for abi in ABIS:
            library = BUILD / 'native' / abi / 'lib/libsherpa-onnx-jni.so'
            target.write(library, f'jni/{abi}/libsherpa-onnx-jni.so')
            target.write(BUILD / 'ort/jni' / abi / 'libonnxruntime.so', f'jni/{abi}/libonnxruntime.so')
        target.writestr('proguard.txt', '-keep class com.k2fsa.sherpa.onnx.** { *; }\n')


def attribution():
    output = BUILD / 'assets/asr-licenses'
    output.mkdir(parents=True, exist_ok=True)
    deps = BUILD / 'native/arm64-v8a/_deps'
    files = {'sherpa-Apache-2.0.txt': BUILD / 'source/LICENSE'}
    for dependency, names in DEPENDENCY_NOTICES.items():
        for name in names:
            files[dependency + '-' + name.replace('/', '-') + '.txt'] = deps / (dependency + '-src') / name
    # Preserve notices supplied by the archive and supplement them with the pinned texts below.
    with zipfile.ZipFile(BUILD / 'ort.zip') as archive:
        for name in archive.namelist():
            if 'license' in name.lower() or 'notice' in name.lower():
                if not name.endswith('/'):
                    (output / ('onnxruntime-' + Path(name).name)).write_bytes(archive.read(name))
    for name, source in files.items():
        shutil.copyfile(source, output / name)
    (output / 'SOURCES.txt').write_text(
        'Intermediate ASR build: TTS/eSpeak, speaker diarization, WebSocket and binaries disabled.\n'
        'The app ships the combined ASR + Melo TTS runtime described in tts-licenses/BUILD.txt.\n'
        'sherpa-onnx v1.13.8, Apache-2.0; ONNX Runtime 1.28.2, MIT.\n'
        'Native sources and transitive source URLs/hashes: https://github.com/k2-fsa/sherpa-onnx/tree/v1.13.8/cmake\n'
        'Unmodified Eigen 5.0.1 MPL-2.0 source: https://gitlab.com/libeigen/eigen/-/archive/5.0.1/eigen-5.0.1.tar.gz\n'
        'No Operit implementation is copied.\n', encoding='utf-8')
    for notice in (ROOT / 'config/asr/notices').glob('*.txt'):
        shutil.copyfile(notice, output / notice.name)


def build():
    BUILD.mkdir(parents=True, exist_ok=True)
    lock = json.loads(LOCK.read_text())
    for name, value in lock.items():
        path = BUILD / name
        if not matches(path, value['sha256'], value['size']):
            fetch(value['url'], path, value['sha256'], value['size'])
    unpack_source(BUILD / 'source.tar.gz', BUILD / 'source')
    if not (BUILD / 'ort/headers/onnxruntime_c_api.h').exists():
        with zipfile.ZipFile(BUILD / 'ort.zip') as source:
            for name in source.namelist():
                relative = safe_relative(name)
                if not name.endswith('/'):
                    output = BUILD / 'ort' / relative
                    output.parent.mkdir(parents=True, exist_ok=True)
                    output.write_bytes(source.read(name))
    sdk = Path(os.environ.get('ANDROID_HOME', os.environ.get('ANDROID_SDK_ROOT', Path.home() / 'Library/Android/sdk')))
    cmake = sdk / 'cmake/3.31.6/bin/cmake'
    ndk = sdk / 'ndk/28.2.13676358'
    for abi in ABIS:
        environment = dict(os.environ, SHERPA_ONNXRUNTIME_LIB_DIR=str(BUILD / 'ort/jni' / abi),
                           SHERPA_ONNXRUNTIME_INCLUDE_DIR=str(BUILD / 'ort/headers'))
        args = [str(cmake), '-S', str(BUILD / 'source'), '-B', str(BUILD / 'native' / abi), '-G', 'Ninja',
                '-DCMAKE_MAKE_PROGRAM=' + str(sdk / 'cmake/3.31.6/bin/ninja'),
                '-DCMAKE_TOOLCHAIN_FILE=' + str(ndk / 'build/cmake/android.toolchain.cmake'),
                '-DANDROID_ABI=' + abi, '-DANDROID_PLATFORM=android-29', '-DANDROID_STL=c++_static',
                '-DCMAKE_BUILD_TYPE=Release', '-DBUILD_SHARED_LIBS=ON', '-DCMAKE_CXX_FLAGS=-DEIGEN_MPL2_ONLY']
        flags = {'TTS': 'OFF', 'SPEAKER_DIARIZATION': 'OFF', 'BINARY': 'OFF', 'C_API': 'OFF',
                 'PORTAUDIO': 'OFF', 'WEBSOCKET': 'OFF', 'JNI': 'ON', 'PYTHON': 'OFF', 'TESTS': 'OFF', 'CHECK': 'OFF'}
        args += [f'-DSHERPA_ONNX_ENABLE_{key}={value}' for key, value in flags.items()]
        subprocess.run(args, env=environment, check=True)
        subprocess.run([str(cmake), '--build', str(BUILD / 'native' / abi), '--target', 'sherpa-onnx-jni',
                        '-j', str(min(os.cpu_count() or 2, 6))], env=environment, check=True)
    package_runtime()
    for generated in ('assets', 'test-assets'):
        if (BUILD / generated).exists():
            shutil.rmtree(BUILD / generated)
    sample = BUILD / 'test-assets/asr-test/0.wav'
    sample.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(BUILD / 'test-audio.wav', sample)
    attribution()
    outputs = [BUILD / 'asr-only.aar'] + [p for folder in ('assets', 'test-assets') for p in (BUILD / folder).rglob('*') if p.is_file()]
    manifest = {'inputs': input_signature(), 'outputs': {str(p.relative_to(BUILD)): {'sha256': digest(p), 'size': p.stat().st_size} for p in outputs}}
    (BUILD / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    verify()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--verify', action='store_true', help='Verify prepared inputs without network/build/device access')
    args = parser.parse_args()
    if args.verify:
        verify()
    else:
        build()


if __name__ == '__main__':
    main()
