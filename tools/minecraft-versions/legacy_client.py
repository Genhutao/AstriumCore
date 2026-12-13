#!/usr/bin/env python3
"""Stage and run the official Minecraft 1.12.2 client for a Windows loopback server (Python 3.12+)."""

import argparse
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path, PureWindowsPath
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import time
from urllib.error import URLError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener
import uuid
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[2] / 'build' / 'tmp' / 'minecraft-versions'
STAGE = ROOT / 'launch-legacy'
CLIENT = ROOT / 'references' / '1.12.2' / 'client.jar'
VERSION = '1.12.2'
METADATA_SHA1 = '832d95b9f40699d4961394dcf6cf549e65f15dc5'
METADATA_URL = f'https://piston-meta.mojang.com/v1/packages/{METADATA_SHA1}/{VERSION}.json'
JRE_NAME = 'OpenJDK8U-jre_x64_windows_hotspot_8u514b01.zip'
JRE_URL = f'https://github.com/adoptium/temurin8-binaries/releases/download/jdk8u514-b01/{JRE_NAME}'
JRE_SHA256 = '24c1162da5716dc261a57544a9a97ab302f5b3bd425ebea68769a39a29af3efe'
JAVA_HOME = STAGE / 'runtime' / 'jdk8u514-b01-jre'
JAVA = JAVA_HOME / 'bin' / 'java.exe'
NATIVES = STAGE / 'natives'
ASSETS = STAGE / 'assets'
LIBRARIES = STAGE / 'libraries'
GAMES = STAGE / 'games'
DEFAULT_OPTIONS = 'version:1343\nfullscreen:false\nenableVsync:true\npauseOnLostFocus:false\n'
MOJANG_HOSTS = {'piston-meta.mojang.com', 'piston-data.mojang.com',
                'libraries.minecraft.net', 'resources.download.minecraft.net'}
JRE_HOSTS = {'github.com', 'release-assets.githubusercontent.com', 'objects.githubusercontent.com'}


@dataclass(frozen=True)
class Download:
    path: Path
    url: str
    size: int
    digest: str
    algorithm: str = 'sha1'

    @classmethod
    def official(cls, path, source):
        return cls(path, source['url'], source['size'], source['sha1'])

    def record(self):
        return {'path': os.path.relpath(self.path, STAGE).replace('\\', '/'),
                'url': self.url, 'size': self.size, self.algorithm: self.digest}


def checked_url(url, hosts):
    parts = urlsplit(url)
    if parts.scheme != 'https' or parts.netloc not in hosts:
        raise ValueError(f'unexpected download host: {parts.netloc}')
    return url


class OfficialRedirect(HTTPRedirectHandler):
    def __init__(self, hosts):
        self.hosts = hosts

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        checked_url(newurl, self.hosts)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def digest_file(path, algorithm='sha256'):
    with path.open('rb') as content:
        return hashlib.file_digest(content, algorithm).hexdigest()


def require_regular(path):
    if not path.is_file() or path.is_symlink():
        raise ValueError(f'expected a regular file: {path}')


def verify(item):
    require_regular(item.path)
    if item.path.stat().st_size != item.size or digest_file(item.path, item.algorithm) != item.digest:
        raise ValueError(f'file differs from its official pin: {item.path}')


def download(item):
    if item.path.exists() or item.path.is_symlink():
        verify(item)
        return 0

    hosts = JRE_HOSTS if item.algorithm == 'sha256' else MOJANG_HOSTS
    request = Request(checked_url(item.url, hosts), headers={'User-Agent': 'legacy-reference-client/1'})
    opener = build_opener(OfficialRedirect(hosts))
    item.path.parent.mkdir(parents=True, exist_ok=True)
    for attempt in range(3):
        try:
            return transfer(item, opener, request)
        except OSError:
            if attempt == 2:
                raise
            time.sleep(attempt + 1)


def transfer(item, opener, request):
    with tempfile.NamedTemporaryFile(dir=item.path.parent, delete=False) as content:
        temporary = Path(content.name)
        try:
            actual = hashlib.new(item.algorithm)
            size = 0
            with opener.open(request, timeout=40) as response:
                while chunk := response.read(1024 * 1024):
                    size += len(chunk)
                    if size > item.size:
                        raise ValueError(f'oversized download: {item.url}')
                    actual.update(chunk)
                    content.write(chunk)
            if size != item.size or actual.hexdigest() != item.digest:
                raise ValueError(f'download verification failed: {item.url}')
            content.close()
            temporary.replace(item.path)
            return size
        finally:
            content.close()
            temporary.unlink(missing_ok=True)


def safe_parts(name):
    parts = name.split('/')
    if any(part in ('', '.', '..') or part.endswith(('.', ' '))
           or re.search(r'[<>:"\\|?*\x00-\x1f]', part) or PureWindowsPath(part).is_reserved()
           for part in parts):
        raise ValueError(f'unsafe Windows path in metadata or archive: {name!r}')
    return parts


def read_json(path):
    return json.loads(path.read_bytes())


def metadata_spec():
    return Download(STAGE / f'{VERSION}.json', METADATA_URL, 18416, METADATA_SHA1)


def java_spec():
    return Download(STAGE / 'runtime' / JRE_NAME, JRE_URL, 40149424, JRE_SHA256, 'sha256')


def read_metadata(item):
    verify(item)
    metadata = read_json(item.path)
    if metadata['id'] != VERSION or metadata['type'] != 'release' or metadata['javaVersion']['majorVersion'] != 8:
        raise ValueError('unexpected official release identity')
    return metadata


def applies_on_windows(library):
    if 'rules' not in library:
        return True
    allowed = False
    for rule in library['rules']:
        if set(rule) - {'action', 'os'} or set(rule.get('os', {})) - {'name'}:
            raise ValueError(f'unsupported library rule: {rule}')
        if rule.get('os', {}).get('name', 'windows') == 'windows':
            allowed = rule['action'] == 'allow'
    return allowed


def library_specs(metadata):
    classpath = {}
    native_archives = {}
    for library in metadata['libraries']:
        if not applies_on_windows(library):
            continue
        downloads = library['downloads']
        if artifact := downloads.get('artifact'):
            item = Download.official(LIBRARIES.joinpath(*safe_parts(artifact['path'])), artifact)
            classpath[item.path] = item
        if classifier := library.get('natives', {}).get('windows'):
            archive = downloads['classifiers'][classifier.replace('${arch}', '64')]
            item = Download.official(LIBRARIES.joinpath(*safe_parts(archive['path'])), archive)
            native_archives[item] = tuple(library.get('extract', {}).get('exclude', ()))
    return list(classpath.values()), native_archives


def asset_index_spec(metadata):
    source = metadata['assetIndex']
    return Download.official(ASSETS / 'indexes' / f"{source['id']}.json", source)


def asset_specs(index):
    verify(index)
    data = read_json(index.path)
    if data.get('virtual') or data.get('map_to_resources'):
        raise ValueError('unexpected legacy asset mapping in the 1.12 index')
    objects = {}
    for source in data['objects'].values():
        digest = source['hash']
        size = source['size']
        if not re.fullmatch(r'[0-9a-f]{40}', digest) or size < 0 or digest in objects and objects[digest].size != size:
            raise ValueError(f'invalid asset object: {source}')
        prefix = digest[:2]
        objects[digest] = Download(ASSETS / 'objects' / prefix / digest,
                                   f'https://resources.download.minecraft.net/{prefix}/{digest}', size, digest)
    return list(objects.values())


def logging_spec(metadata):
    source = metadata['logging']['client']['file']
    return Download.official(ASSETS / 'log_configs' / source['id'], source)


def archive_members(path, *, exclude=(), dlls=False):
    with ZipFile(path) as archive:
        seen = set()
        for info in archive.infolist():
            name = info.orig_filename
            parts = safe_parts(name.removesuffix('/') if info.is_dir() else name)
            mode = stat.S_IFMT(info.external_attr >> 16)
            if mode not in (0, stat.S_IFREG, stat.S_IFDIR) or info.external_attr & 0x400:
                raise ValueError(f'non-regular ZIP member: {name!r}')
            if info.is_dir() or name.startswith(exclude):
                continue
            if dlls and (len(parts) != 1 or not name.lower().endswith('.dll')):
                raise ValueError(f'unexpected Windows native member: {name!r}')
            folded = name.casefold()
            if folded in seen:
                raise ValueError(f'colliding ZIP member: {name!r}')
            seen.add(folded)
            yield archive, info, parts


def extract_archives(target, archives, *, strip_root=None, dlls=False):
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=target.parent) as directory:
        temporary = Path(directory) / 'extract'
        temporary.mkdir()
        fingerprints = unpack_archives(archives, temporary, strip_root=strip_root, dlls=dlls)
        temporary.replace(target)
    return fingerprints


def unpack_archives(archives, target=None, *, strip_root=None, dlls=False):
    fingerprints = {}
    seen = set()
    for item, exclude in archives.items():
        for archive, info, parts in archive_members(item.path, exclude=exclude, dlls=dlls):
            if strip_root:
                if len(parts) < 2 or parts[0] != strip_root:
                    raise ValueError(f'unexpected ZIP root: {info.orig_filename!r}')
                parts = parts[1:]
            name = '/'.join(parts)
            if name.casefold() in seen:
                raise ValueError(f'colliding extracted path: {name}')
            seen.add(name.casefold())
            with archive.open(info) as source:
                if target is None:
                    fingerprints[name] = hashlib.file_digest(source, 'sha256').hexdigest()
                else:
                    path = target.joinpath(*parts)
                    path.parent.mkdir(parents=True, exist_ok=True)
                    with path.open('xb') as content:
                        shutil.copyfileobj(source, content)
                    fingerprints[name] = digest_file(path)
    return fingerprints


def staged_archives(target, archives, *, extract=False, **options):
    if extract and not (target.exists() or target.is_symlink() or target.is_junction()):
        return extract_archives(target, archives, **options)
    fingerprints = unpack_archives(archives, **options)
    verify_extracted(target, fingerprints)
    return fingerprints


def verify_extracted(directory, fingerprints):
    if not directory.is_dir() or directory.is_symlink() or directory.is_junction():
        raise ValueError(f'expected a regular directory: {directory}')
    actual = {}
    for path in directory.rglob('*'):
        if path.is_symlink() or path.is_junction():
            raise ValueError(f'unexpected linked path: {path}')
        if path.is_file():
            actual[path.relative_to(directory).as_posix()] = digest_file(path)
    if actual != fingerprints:
        raise ValueError(f'extracted files differ from their recorded digests: {directory}')


def stage_batch(pool, items, label):
    total = 0
    for completed, downloaded in enumerate(pool.map(download, items), 1):
        total += downloaded
        if completed % 200 == 0 or completed == len(items):
            print(f'{label} {completed}/{len(items)}, {total:,} new bytes', flush=True)
    return total


def local_environment():
    environment = os.environ.copy()
    for key in ('JDK_JAVA_OPTIONS', 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'CLASSPATH'):
        environment.pop(key, None)
    return environment


def java_version():
    result = subprocess.run([JAVA, '-version'], check=True, capture_output=True, text=True,
                            env=local_environment(), cwd=JAVA_HOME, timeout=15)
    version = (result.stdout + result.stderr).strip()
    if '1.8.0_514' not in version or 'Temurin' not in version or '64-Bit' not in version:
        raise ValueError(f'unexpected Java version: {version}')
    return version


def write_json(path, data):
    with tempfile.NamedTemporaryFile(dir=path.parent, mode='w', encoding='utf-8', delete=False) as content:
        temporary = Path(content.name)
        try:
            json.dump(data, content, indent=2, sort_keys=True)
            content.write('\n')
            content.close()
            temporary.replace(path)
        finally:
            content.close()
            temporary.unlink(missing_ok=True)


def stage(workers):
    meta, runtime = metadata_spec(), java_spec()
    downloaded = download(meta)
    metadata = read_metadata(meta)
    client = Download.official(CLIENT, metadata['downloads']['client'])
    verify(client)
    index = asset_index_spec(metadata)
    downloaded += download(index)
    classpath, native_archives = library_specs(metadata)
    logging = logging_spec(metadata)
    objects = asset_specs(index)
    dependencies = [runtime, logging, *classpath, *native_archives]
    with ThreadPoolExecutor(max_workers=workers) as pool:
        downloaded += stage_batch(pool, dependencies, 'Runtime, logging and libraries')
        java_files = staged_archives(JAVA_HOME, {runtime: ()}, strip_root=JAVA_HOME.name, extract=True)
        native_files = staged_archives(NATIVES, native_archives, dlls=True, extract=True)
        version = java_version()
        downloaded += stage_batch(pool, objects, 'Assets')
    all_items = [meta, client, index, *dependencies, *objects]
    verified = sum(item.size for item in all_items)
    write_json(STAGE / 'sources.json', {
        'version': VERSION, 'platform': 'windows-x64',
        'java_version': version, 'verified_source_bytes': verified,
        'source_files': [item.record() for item in all_items],
        'java_files_sha256': java_files, 'native_files_sha256': native_files,
    })
    seed_options(GAMES / 'reference')
    print(version)
    print(f'Verified {verified:,} source bytes ({downloaded:,} newly downloaded).')
    print(f'Source digests: {STAGE / "sources.json"}')


def verified_inputs():
    metadata = read_metadata(metadata_spec())
    runtime = java_spec()
    client = Download.official(CLIENT, metadata['downloads']['client'])
    index = asset_index_spec(metadata)
    objects = asset_specs(index)
    classpath, native_archives = library_specs(metadata)
    logging = logging_spec(metadata)
    items = [metadata_spec(), client, index, runtime, logging, *classpath, *native_archives, *objects]
    manifest = read_json(STAGE / 'sources.json')
    if manifest['source_files'] != [item.record() for item in items]:
        raise ValueError('staged source list differs from official metadata; run stage again')
    for item in items:
        verify(item)
    java_files = staged_archives(JAVA_HOME, {runtime: ()}, strip_root=JAVA_HOME.name)
    native_files = staged_archives(NATIVES, native_archives, dlls=True)
    if java_files != manifest['java_files_sha256'] or native_files != manifest['native_files_sha256']:
        raise ValueError('staged extraction records differ from the pinned archives; run stage again')
    return metadata, classpath, logging


def build_command(args, metadata, classpath, logging):
    game_dir = GAMES / args.instance
    player_id = uuid.UUID(bytes=hashlib.md5(f'OfflinePlayer:{args.username}'.encode()).digest(), version=3)
    java_args = [str(JAVA), '-Xmx1024M', f'-Djava.library.path={NATIVES}',
                 metadata['logging']['client']['argument'].replace('${path}', str(logging.path))]
    if args.javaagent:
        agent = args.javaagent.resolve(strict=True)
        require_regular(agent)
        java_args.append(f'-javaagent:{agent}' + (f'={args.agent_options}' if args.agent_options else ''))
    placeholders = {
        '${auth_player_name}': args.username, '${version_name}': VERSION,
        '${game_directory}': str(game_dir), '${assets_root}': str(ASSETS),
        '${assets_index_name}': metadata['assetIndex']['id'], '${auth_uuid}': player_id.hex,
        '${auth_access_token}': '0', '${user_type}': 'legacy', '${version_type}': 'release',
    }
    game_args = [placeholders.get(token, token) for token in metadata['minecraftArguments'].split()]
    game_args.extend(['--server', args.host, '--port', str(args.port), '--width', '854', '--height', '480'])
    command = [*java_args, '-cp', ';'.join(str(path) for path in [*(item.path for item in classpath), CLIENT]),
               metadata['mainClass'], *game_args]
    if len(subprocess.list2cmdline(command).encode('utf-16-le')) // 2 >= 32767:
        raise ValueError('launch command exceeds the Windows process argument limit')
    return command, game_dir


def seed_options(game_dir):
    for directory in (STAGE, GAMES, game_dir):
        if directory.is_symlink() or directory.is_junction():
            raise ValueError(f'expected an isolated game directory: {directory}')
    game_dir.mkdir(parents=True, exist_ok=True)
    options = game_dir / 'options.txt'
    try:
        with options.open('x', encoding='utf-8') as content:
            content.write(DEFAULT_OPTIONS)
    except FileExistsError:
        require_regular(options)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='action', required=True)
    staging = commands.add_parser('stage', help='verify and download the pinned runtime, libraries and assets')
    staging.add_argument('--workers', type=int, choices=range(1, 5), default=3, metavar='1-4')
    for action, help_text in [('command', 'verify the stage, seed isolated options, and print Windows launch argv'),
                              ('launch', 'verify the stage and start the client for a loopback server')]:
        launcher = commands.add_parser(action, help=help_text)
        launcher.add_argument('--host', choices=['localhost', '127.0.0.1', '::1'], default='127.0.0.1')
        launcher.add_argument('--port', required=True, type=int)
        launcher.add_argument('--username', default='LegacyRef')
        launcher.add_argument('--instance', default='reference')
        launcher.add_argument('--javaagent', type=Path, metavar='JAR')
        launcher.add_argument('--agent-options')
    args = parser.parse_args()
    if os.name != 'nt':
        parser.error('this helper targets Windows x64')
    try:
        if args.action == 'stage':
            stage(args.workers)
            return 0
        if not 1 <= args.port <= 65535:
            parser.error('--port must be in 1..65535')
        if not re.fullmatch(r'[A-Za-z0-9_]{1,16}', args.username):
            parser.error('--username must contain 1–16 letters, digits or underscores')
        if not re.fullmatch(r'[A-Za-z0-9_-]{1,40}', args.instance) or PureWindowsPath(args.instance).is_reserved():
            parser.error('--instance must be a Windows-safe name of up to 40 characters')
        if args.agent_options is not None and args.javaagent is None:
            parser.error('--agent-options requires --javaagent')
        command, game_dir = build_command(args, *verified_inputs())
        seed_options(game_dir)
        if args.action == 'command':
            print(json.dumps({'cwd': str(game_dir), 'argv': command}, indent=2))
            return 0
        return subprocess.run(command, cwd=game_dir, env=local_environment()).returncode
    except (OSError, ValueError, URLError, subprocess.SubprocessError) as error:
        parser.exit(1, f'{error}\n')


if __name__ == '__main__':
    sys.exit(main())
