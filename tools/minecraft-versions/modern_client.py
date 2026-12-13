#!/usr/bin/env python3
"""Stage the official 26.4 client for Windows x64 and prepare loopback Quick Play (Python 3.12+)."""

import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
import uuid
from zipfile import ZipFile

from legacy_client import (Download, asset_specs, digest_file, download, local_environment,
                           read_json, require_regular, safe_parts, verify, write_json)


ROOT = Path(__file__).resolve().parents[2] / 'build' / 'tmp' / 'minecraft-versions'
STAGE = ROOT / 'launch-modern'
ASSETS = STAGE / 'assets'
LIBRARIES = STAGE / 'libraries'
GAMES = STAGE / 'games'
VERSION = '26.4'
CLIENT = ROOT / 'references' / VERSION / 'client.jar'
JAVA = ROOT / 'runtime-25' / 'bin' / 'java.exe'
METADATA_SHA1 = '3a6156214e8e872d28b5b9e8a0ec6d668db7508c'
METADATA = Download(STAGE / f'{VERSION}.json',
                    f'https://piston-meta.mojang.com/v1/packages/{METADATA_SHA1}/{VERSION}.json',
                    47942, METADATA_SHA1)
INDEX_SHA1 = 'd6b9da100a5398e18577c55d30b83c85e9f3adbc'
MAIN = 'net.minecraft.client.main.Main'
AMD64_PE_MACHINE = 0x8664
NATIVE_PATHS = ('java', 'jna', 'lwjgl', 'netty')
DEFAULT_OPTIONS = 'fullscreen:false\nenableVsync:true\npauseOnLostFocus:false\nskipMultiplayerWarning:true\n'


def real_directory(path):
    if path.is_symlink() or path.is_junction():
        raise ValueError(f'expected an isolated directory: {path}')
    path.mkdir(exist_ok=True)


def inputs():
    verify(METADATA)
    metadata = read_json(METADATA.path)
    if (metadata['id'], metadata['type'], metadata['javaVersion']['majorVersion'],
            metadata['assets'], metadata['mainClass']) != (VERSION, 'release', 25, '36', MAIN):
        raise ValueError('unexpected release identity in pinned launcher metadata')
    index = metadata['assetIndex']
    if (index['id'], index['sha1']) != ('36', INDEX_SHA1):
        raise ValueError('unexpected asset index in pinned launcher metadata')
    logging = metadata['logging']['client']['file']
    return (metadata, Download.official(CLIENT, metadata['downloads']['client']),
            Download.official(ASSETS / 'indexes' / '36.json', index),
            Download.official(ASSETS.joinpath('log_configs', *safe_parts(logging['id'])), logging))


def rule_matches(rule, features):
    if set(rule) - {'action', 'os', 'features'} or rule['action'] not in ('allow', 'disallow'):
        raise ValueError(f'unsupported launcher rule: {rule}')
    platform = rule.get('os', {})
    if set(platform) - {'name', 'arch'}:
        raise ValueError(f'unsupported launcher platform rule: {rule}')
    return (platform.get('name', 'windows') == 'windows'
            and re.fullmatch(platform.get('arch', '.*'), 'amd64') is not None
            and all(features.get(key, False) == value for key, value in rule.get('features', {}).items()))


def allowed(entry, features):
    rules = entry.get('rules')
    if rules is None:
        return True
    result = False
    for rule in rules:
        if rule_matches(rule, features):
            result = rule['action'] == 'allow'
    return result


def classpath(metadata):
    libraries = []
    for library in metadata['libraries']:
        if not allowed(library, {}):
            continue
        # Mojang's metadata gives both architectures the same Windows rule.
        classifier = library['name'].split(':')[3:]
        if classifier in (['natives-windows-arm64'], ['natives-windows-x86']):
            continue
        if 'natives' in library or 'extract' in library or 'classifiers' in library['downloads']:
            raise ValueError(f'unexpected legacy native extraction rule: {library["name"]}')
        source = library['downloads']['artifact']
        libraries.append(Download.official(LIBRARIES.joinpath(*safe_parts(source['path'])), source))
    return libraries


def modern_asset_objects(index):
    # Reuse index validation while keeping every destination under the modern stage.
    return [replace(item, path=ASSETS / 'objects' / item.digest[:2] / item.digest)
            for item in asset_specs(index)]


def stage_objects(items, caches, workers, label):
    def supply(item):
        if (item.path.exists() or item.path.is_symlink() or
                not item.path.is_relative_to(ASSETS / 'objects')):
            return 'stage' if download(item) == 0 else 'download'
        relative = item.path.relative_to(ASSETS / 'objects')
        for cache in caches:
            candidate = cache / relative
            try:
                verify(replace(item, path=candidate))
            except (ValueError, OSError):
                continue
            item.path.parent.mkdir(parents=True, exist_ok=True)
            with tempfile.TemporaryDirectory(dir=item.path.parent) as temporary:
                copy = Path(temporary) / candidate.name
                shutil.copyfile(candidate, copy)
                verify(replace(item, path=copy))
                copy.replace(item.path)
            return str(cache)
        download(item)
        return 'download'

    counts = Counter()
    downloaded = 0
    with ThreadPoolExecutor(max_workers=workers) as pool:
        for done, (item, origin) in enumerate(zip(items, pool.map(supply, items), strict=True), 1):
            counts[origin] += 1
            if origin == 'download':
                downloaded += item.size
            if done % 200 == 0 or done == len(items):
                print(f'{label} {done}/{len(items)}, {downloaded:,} newly downloaded bytes', flush=True)
    return dict(counts), downloaded


def pe_machine(stream):
    header = stream.read(64)
    if len(header) != 64 or header[:2] != b'MZ':
        raise ValueError('expected a Windows PE executable')
    stream.seek(struct.unpack_from('<I', header, 60)[0])
    signature = stream.read(6)
    if len(signature) != 6 or signature[:4] != b'PE\0\0':
        raise ValueError('missing Windows PE signature')
    return struct.unpack_from('<H', signature, 4)[0]


def native_inventory(libraries):
    inventory = {}
    for item in libraries:
        if not item.path.name.endswith('-natives-windows.jar'):
            continue
        dlls = {}
        with ZipFile(item.path) as jar:
            for member in jar.namelist():
                if member.lower().endswith('.dll'):
                    safe_parts(member)
                    with jar.open(member) as dll:
                        if pe_machine(dll) != AMD64_PE_MACHINE:
                            raise ValueError(f'wrong Windows DLL architecture: {member} in {item.path}')
                        dll.seek(0)
                        dlls[member] = hashlib.file_digest(dll, 'sha256').hexdigest()
        if not dlls:
            raise ValueError(f'no packaged Windows DLLs: {item.path}')
        inventory[item.path.relative_to(STAGE).as_posix()] = dlls
    return inventory


def java_version():
    require_regular(JAVA)
    with JAVA.open('rb') as executable:
        if pe_machine(executable) != AMD64_PE_MACHINE:
            raise ValueError('the staged Java 25 launcher is not Windows x64')
    result = subprocess.run([JAVA, '-version'], check=True, capture_output=True, text=True,
                            env=local_environment(), timeout=20)
    version = (result.stdout + result.stderr).strip()
    if not re.search(r'\bversion "25(?:[."+-])', version):
        raise ValueError(f'unexpected staged Java version: {version}')
    return version


def source_record(item):
    return {'path': os.path.relpath(item.path, STAGE).replace('\\', '/'),
            'url': item.url, 'size': item.size, 'sha1': item.digest}


def stage(workers, caches):
    real_directory(STAGE)
    downloaded = download(METADATA)
    metadata, client, index, logging = inputs()
    verify(client)
    version = java_version()
    libraries = classpath(metadata)
    _, new_bytes = stage_objects([index, logging, *libraries], (), workers, 'Index, logging and libraries')
    natives = native_inventory(libraries)
    objects = modern_asset_objects(index)
    origins, object_bytes = stage_objects(objects, caches, workers, 'Asset objects')
    items = [METADATA, client, index, logging, *libraries, *objects]
    verified = sum(item.size for item in items)
    write_json(STAGE / 'sources.json', {
        'version': VERSION, 'platform': 'windows-x64', 'main_class': MAIN,
        'java_version': version, 'java_executable_sha256': digest_file(JAVA),
        'java_executable': os.path.relpath(JAVA, STAGE).replace('\\', '/'),
        'source_files': [source_record(item) for item in items],
        'verified_source_bytes': verified, 'asset_object_sources_this_run': origins,
        'native_classpath_dlls_sha256': natives,
        'native_runtime_subdirectories': NATIVE_PATHS,
    })
    print(f'Verified {verified:,} source bytes ({downloaded + new_bytes + object_bytes:,} newly downloaded).')
    print(f'Source digests: {STAGE / "sources.json"}')


def verified_inputs():
    metadata, client, index, logging = inputs()
    libraries = classpath(metadata)
    items = [METADATA, client, index, logging, *libraries, *modern_asset_objects(index)]
    manifest = read_json(STAGE / 'sources.json')
    if manifest['source_files'] != [source_record(item) for item in items]:
        raise ValueError('staged source list differs from the pinned metadata')
    for item in items:
        verify(item)
    if (manifest['native_classpath_dlls_sha256'] != native_inventory(libraries)
            or manifest['native_runtime_subdirectories'] != list(NATIVE_PATHS)
            or manifest['java_executable_sha256'] != digest_file(JAVA)):
        raise ValueError('staged Java or native inputs differ from the staging record')
    return metadata, libraries, logging


def expand_arguments(entries, values, features):
    for entry in entries:
        if isinstance(entry, str):
            arguments = [entry]
        elif allowed(entry, features):
            value = entry['value']
            arguments = [value] if isinstance(value, str) else value
        else:
            continue
        for argument in arguments:
            yield re.sub(r'\$\{([^}]+)\}', lambda match: values[match[1]], argument)


def prepare_game(instance):
    game = GAMES / instance
    native_dir = game / 'natives'
    for path in (STAGE, GAMES, game, native_dir, *(native_dir / name for name in NATIVE_PATHS)):
        real_directory(path)
    options = game / 'options.txt'
    try:
        with options.open('x', encoding='utf-8') as file:
            file.write(DEFAULT_OPTIONS)
    except FileExistsError:
        require_regular(options)
    return game, native_dir


def command(args, metadata, libraries, logging):
    game, native_dir = prepare_game(args.instance)
    player_id = uuid.UUID(bytes=hashlib.md5(f'OfflinePlayer:{args.username}'.encode()).digest(), version=3)
    values = {
        'natives_directory': native_dir.as_posix(), 'launcher_name': 'local-reference',
        'launcher_version': '1', 'classpath': ';'.join(item.path.as_posix() for item in libraries) + ';' + CLIENT.as_posix(),
        'auth_player_name': args.username, 'version_name': VERSION, 'game_directory': game.as_posix(),
        'assets_root': ASSETS.as_posix(), 'assets_index_name': '36', 'auth_uuid': player_id.hex,
        'auth_access_token': '0', 'clientid': '', 'auth_xuid': '', 'version_type': 'release',
        'quickPlayPath': 'quickPlay/modern-reference.json', 'quickPlayMultiplayer': f'127.0.0.1:{args.port}',
    }
    features = {'has_quick_plays_support': True, 'is_quick_play_multiplayer': True}
    logging_arg = metadata['logging']['client']['argument'].replace('${path}', logging.path.resolve().as_uri())
    arguments = metadata['arguments']
    # The pinned metadata keeps editable user VM defaults separate from required launcher options.
    jvm = ['-Xmx2G', logging_arg, *expand_arguments(arguments['jvm'], values, features)]
    game_args = [*expand_arguments(arguments['game'], values, features), '--offlineDeveloperMode']
    argv = [str(JAVA), *jvm, metadata['mainClass'], *game_args]
    if len(subprocess.list2cmdline(argv).encode('utf-16-le')) // 2 >= 32767:
        raise ValueError('Windows process command line is too long')
    if args.dry_run:
        subprocess.run([str(JAVA), '--dry-run', *argv[1:]], check=True, cwd=game,
                       env=local_environment(), timeout=60)
    return {'cwd': str(game), 'argv': argv, 'unset_environment': ['JDK_JAVA_OPTIONS', 'JAVA_TOOL_OPTIONS',
                                                                 '_JAVA_OPTIONS', 'CLASSPATH']}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='action', required=True)
    staging = commands.add_parser('stage', help='verify the staged client and Java, stage pinned dependencies')
    staging.add_argument('--workers', type=int, choices=range(1, 5), default=3, metavar='1-4')
    staging.add_argument('--cache-objects', type=Path, action='append', default=[], metavar='DIR',
                         help='check an additional read-only content-addressed objects directory')
    prepare = commands.add_parser('command', help='verify the stage and print launch JSON without launching')
    prepare.add_argument('--port', required=True, type=int)
    prepare.add_argument('--username', default='ModernRef')
    prepare.add_argument('--instance', default='reference')
    prepare.add_argument('--dry-run', action='store_true', help='use the JVM launcher dry run without executing Main')
    args = parser.parse_args()
    if os.name != 'nt':
        parser.error('this helper targets Windows x64')
    try:
        if args.action == 'stage':
            caches = [*args.cache_objects, ROOT.parent / 'mcclient' / 'install' / 'assets' / 'objects',
                      ROOT / 'launch-legacy' / 'assets' / 'objects']
            stage(args.workers, list(dict.fromkeys(cache.resolve() for cache in caches if cache.is_dir())))
            return
        if not 1 <= args.port <= 65535:
            parser.error('--port must be in 1..65535')
        if not re.fullmatch(r'[A-Za-z0-9_]{1,16}', args.username):
            parser.error('--username must contain 1–16 letters, digits or underscores')
        if not re.fullmatch(r'[A-Za-z0-9_-]{1,40}', args.instance):
            parser.error('--instance must contain 1–40 letters, digits, underscores or hyphens')
        safe_parts(args.instance)
        print(json.dumps(command(args, *verified_inputs()), indent=2))
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        parser.exit(1, f'{error}\n')


if __name__ == '__main__':
    main()
