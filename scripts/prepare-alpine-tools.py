#!/usr/bin/env python3
"""Copy verified regular-file members from pinned Alpine APK v2 archives (never unpack or run them)."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import tarfile


def verify(data, digest, label):
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError(f'SHA-256 mismatch: {label}')
    return data


def prepare(lock, notices, output):
    payloads = {}
    for package in json.loads(lock.read_text())['packages']:
        stem = f"{package['name']}-{package['version']}"
        archive = lock.parent / stem / (stem + '.apk')
        verify((notices / package['notice']).read_bytes(), package['noticeSha256'], package['notice'])
        data = verify(archive.read_bytes(), package['sha256'], archive.name)
        # APK v2 has concatenated signature, control and data tar/gzip streams.
        with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz', ignore_zeros=True) as apk:
            for entry in package['entries']:
                name = entry['jni']
                if not re.fullmatch(r'libhilex_alpine_[a-z]+\.so', name) or name in payloads:
                    raise ValueError(f'Invalid or duplicate JNI entry: {name}')
                member = apk.getmember(entry['member'])
                if not member.isfile():
                    raise ValueError(f'Not a regular file: {member.name}')
                payloads[name] = verify(apk.extractfile(member).read(), entry['sha256'], member.name)
    abi = output / 'arm64-v8a'
    abi.mkdir(parents=True, exist_ok=True)
    for old in abi.glob('libhilex_alpine_*.so'):
        if old.name not in payloads:
            old.unlink()
    for name, data in payloads.items():
        (abi / name).write_bytes(data)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for argument in ('lock', 'notices', 'output'):
        parser.add_argument(argument, type=Path)
    args = parser.parse_args()
    prepare(args.lock, args.notices, args.output)
