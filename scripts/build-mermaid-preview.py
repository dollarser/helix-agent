#!/usr/bin/env python3
"""Build Tiny from source, then apply the locked WebView 91 transform and core-js.

Requires Python 3.12+ with PyYAML, Node (version in the lock), and the four
archives from mermaid.lock.json. --store-dir names a pnpm content store;
use --fetch-dependencies once to populate it. Default builds are offline.
No installation hooks run. Only the reviewed final bytes are published.
"""
import argparse
import base64
import hashlib
import io
import json
import os
from pathlib import Path
import platform
import subprocess
import tarfile
import tempfile


ROOT = Path(__file__).resolve().parents[1]
ASSET = 'ui/shared/src/main/assets/mermaid/mermaid.tiny.js'


def digest(data):
    return hashlib.sha256(data).hexdigest()


def verified_archive(path, spec):
    data = path.read_bytes()
    if (digest(data) != spec['archiveSha256'] or
            'sha512-' + base64.b64encode(hashlib.sha512(data).digest()).decode() != spec['integrity']):
        raise ValueError('Archive integrity mismatch: ' + path.name)
    return io.BytesIO(data)


def member(stream, name, sha256):
    with tarfile.open(fileobj=stream) as archive:
        data = archive.extractfile(name).read()
    if digest(data) != sha256:
        raise ValueError('Archive member changed: ' + name)
    return data


def prepare_workspace(src, control, lock):
    """Keep upstream runtime resolutions/patches and just the tools needed by .esbuild/build.ts."""
    import yaml

    build = lock['sourceBuild']
    version = build['dompurify']
    dep = 'dompurify@' + version
    graph = yaml.safe_load((src / 'pnpm-lock.yaml').read_text())
    old = 'dompurify@' + graph['overrides']['dompurify']
    graph['overrides']['dompurify'] = version
    del graph['packages'][old]
    graph['packages'][dep] = {'resolution': {'integrity': lock['dependencyLicenses'][dep]['integrity']}}
    graph['snapshots'][dep] = graph['snapshots'].pop(old)
    for snapshot in graph['snapshots'].values():
        if 'dompurify' in snapshot.get('dependencies', {}):
            snapshot['dependencies']['dompurify'] = version

    tools = {'.': {'esbuild', 'tsx', 'langium-cli', 'jison', 'ajv', 'js-yaml'},
             'packages/parser': {'langium', 'chevrotain'}, 'packages/mermaid': {'fastdom'},
             'packages/mermaid-layout-tidy-tree': {'non-layered-tidy-tree-layout'}}
    importers = {}
    for path in [src / 'package.json', *sorted(src.glob('packages/*/package.json'))]:
        name = path.parent.relative_to(src).as_posix()
        original = json.loads(path.read_text())
        pkg = {k: original[k] for k in ('name', 'version', 'type', 'dependencies', 'peerDependencies', 'exports')
               if k in original}
        dest = control / name
        dest.mkdir(parents=True, exist_ok=True)
        if name == '.':
            pkg.update(private=True, pnpm=original['pnpm'], packageManager=original['packageManager'])
            pkg['pnpm']['overrides']['dompurify'] = version
            pkg.pop('dependencies', None)
        else:
            for directory in ('src', 'dist'):
                (dest / directory).symlink_to(path.parent / directory, target_is_directory=True)
        pkg['devDependencies'] = {k: v for k, v in original.get('devDependencies', {}).items()
                                  if k == 'mermaid' or k in tools.get(name, set())}
        (dest / 'package.json').write_text(json.dumps(pkg))
        (path.parent / 'node_modules').symlink_to(dest / 'node_modules', target_is_directory=True)
        importer = {}
        for group, entries in graph['importers'][name].items():
            selected = {k: v for k, v in entries.items() if k in pkg.get(group, {}) or k in pkg.get('peerDependencies', {})}
            if 'dompurify' in selected:
                selected['dompurify'] = {'specifier': version, 'version': version}
            if selected:
                importer[group] = selected
        importers[name] = importer
    graph['importers'] = importers
    if digest(json.dumps(graph, sort_keys=True, separators=(',', ':')).encode()) != build['resolvedLockSha256']:
        raise ValueError('Derived pnpm lock differs from reviewed dependency graph')
    (control / 'pnpm-lock.yaml').write_text(yaml.safe_dump(graph, sort_keys=False))
    (control / 'pnpm-workspace.yaml').write_text('packages:\n  - packages/*\n')
    (control / 'patches').symlink_to(src / 'patches', target_is_directory=True)


def build(source_archive, tool_archive, destination, runtime_archive=None, *, pnpm_archive=None,
          store_dir=None, fetch_dependencies=False):
    lock = json.loads((ROOT / 'config/mermaid/mermaid.lock.json').read_text())
    config = lock['build']
    upstream = lock['sourceBuild']
    source_stream = verified_archive(source_archive, lock)
    tool = config['toolPackages'][platform.system() + '-' + platform.machine()]
    tool_stream = verified_archive(tool_archive, tool)
    if not runtime_archive or not pnpm_archive or not store_dir:
        raise ValueError('Explicit core-js archive, pnpm archive and store directory required')
    runtime_stream = verified_archive(runtime_archive, config['runtime'])
    pnpm_stream = verified_archive(pnpm_archive, upstream['pnpm'])
    if subprocess.check_output(['node', '--version'], text=True).strip() != upstream['node']:
        raise ValueError('Expected Node ' + upstream['node'])
    with tempfile.TemporaryDirectory(prefix='mermaid-build-') as temp:
        directory = Path(temp).resolve()
        with tarfile.open(fileobj=source_stream) as archive:
            archive.extractall(directory, filter='data')
        src = directory / 'source'
        (directory / ('mermaid-' + upstream['commit'])).rename(src)
        with tarfile.open(fileobj=pnpm_stream) as archive:
            archive.extractall(directory / 'pnpm', filter='data')
        control = directory / 'control'
        prepare_workspace(src, control, lock)
        env = {**os.environ, 'CI': 'true', 'NO_UPDATE_NOTIFIER': '1'}
        subprocess.run(['node', directory / 'pnpm/package/bin/pnpm.cjs', 'install', '--frozen-lockfile',
                        '--ignore-scripts', '--store-dir', store_dir.resolve(),
                        *([] if fetch_dependencies else ['--offline'])], cwd=control, env=env, check=True)
        # Stable sibling paths matter: esbuild includes relative module names in the bundle.
        launcher = directory / 'launcher'
        launcher.mkdir()
        (launcher / 'packages').symlink_to(src / 'packages', target_is_directory=True)
        subprocess.run([control / 'node_modules/.bin/tsx', src / '.esbuild/build.ts'], cwd=launcher, env=env, check=True)
        tiny = src / 'packages/tiny/dist/mermaid.tiny.js'
        if digest(tiny.read_bytes()) != config['sourceSha256']:
            raise ValueError('Source-built Tiny differs from reviewed output')
        binary = directory / 'esbuild'
        binary.write_bytes(member(tool_stream, 'package/bin/esbuild', tool['executableSha256']))
        binary.chmod(0o700)
        if subprocess.check_output([binary, '--version'], text=True).strip() != config['version']:
            raise ValueError('Unexpected build tool version')
        output = directory / 'output.js'
        subprocess.run([binary, tiny, *config['arguments'], '--outfile=' + str(output)], check=True)
        runtime = config['runtime']
        data = member(runtime_stream, runtime['member'], runtime['sourceSha256']) + b'\n;\n' + output.read_bytes()
        if digest(data) != lock['files'][ASSET]:
            raise ValueError('Generated asset differs from reviewed output')
        destination.write_bytes(data)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('source-archive', 'tool-archive', 'runtime-archive', 'pnpm-archive', 'store-dir', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    parser.add_argument('--fetch-dependencies', action='store_true')
    args = parser.parse_args()
    build(args.source_archive, args.tool_archive, args.output, args.runtime_archive, pnpm_archive=args.pnpm_archive,
          store_dir=args.store_dir, fetch_dependencies=args.fetch_dependencies)
