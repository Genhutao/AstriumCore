#!/usr/bin/env python3
"""Stage the pinned official Minecraft Forge client in a new Windows x64 test directory."""

from argparse import ArgumentParser
from concurrent.futures import ThreadPoolExecutor
from hashlib import file_digest, sha256
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory, mkdtemp
from urllib.parse import urlsplit
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
SCOPE = ROOT / 'build/tmp/astriumclient/coexistence-round23/forge'
CACHE = ROOT / 'build/tmp/mcclient'
VERSION = '1.21.11'
FORGE = '61.2.4'
COORD_VERSION = f'{VERSION}-{FORGE}'
PROFILE_ID = f'{VERSION}-forge-{FORGE}'
FORGE_DIR = f'net/minecraftforge/forge/{COORD_VERSION}'
INSTALLER = f'forge-{COORD_VERSION}-installer.jar'
MAVEN = 'https://maven.minecraftforge.net/'
INSTALLER_SHA1 = 'd110e0020d37995f8d7bf92fb6b90b0aa34ec4c2'
INSTALLER_SHA256 = 'b1c3ee57baded63f7591293134ff079b69cacef3317d2e6783b28d92cfdc2bf4'
MC_METADATA_SHA1 = '48375a2045a20182f402770c146485c94aef4d12'
FORGE_MAIN = 'net.minecraftforge.bootstrap.ForgeBootstrap'
FORGE_TARGET = ['--launchTarget', 'forge_client']
JAVA_DIRECTORY = Path(os.environ.get('JAVA_HOME') or 'F:/JDK21/jdk-21.0.3+9') / 'bin'
JAVA = JAVA_DIRECTORY / 'java.exe'


def digest(path, algorithm='sha256'):
    with path.open('rb') as src:
        return file_digest(src, algorithm).hexdigest()


def verify(path, expected, alg='sha1', size=None):
    if size is not None and path.stat().st_size != size:
        raise ValueError(f'Wrong size: {path}')
    if digest(path, alg) != expected:
        raise ValueError(f'Wrong {alg}: {path}')
    return path


def verify_artifact(path, entry):
    return verify(path, entry['sha1'], size=entry['size'])


def curl(url, path, limit, *, hosts):
    origin = urlsplit(url)
    if origin.scheme != 'https' or origin.netloc not in hosts:
        raise ValueError(f'Unapproved artifact URL: {url}')
    subprocess.run(['curl.exe', '--proto', '=https', '--proto-redir', '=https', '--fail', '--silent', '--show-error',
                    '--connect-timeout', '10', '--max-time', '60', '--max-filesize', str(limit),
                    '--output', str(path), url], check=True, timeout=65)


def forge_metadata(installer):
    verify(installer, INSTALLER_SHA1)
    verify(installer, INSTALLER_SHA256, 'sha256')
    with ZipFile(installer) as archive:
        profile = json.loads(archive.read('install_profile.json'))
        version = json.loads(archive.read('version.json'))
    if (profile['minecraft'], profile['version'], version['id'], version['inheritsFrom'], version['mainClass'],
        version['arguments']['game']) != (VERSION, PROFILE_ID, PROFILE_ID, VERSION, FORGE_MAIN, FORGE_TARGET):
        raise ValueError('Pinned Forge installer did not contain the expected official client profile')
    return profile, version


def installer_path():
    path = SCOPE / 'artifacts' / INSTALLER
    path.parent.mkdir(parents=True, exist_ok=True)
    if not path.exists():
        with TemporaryDirectory(dir=path.parent) as temp:
            incoming = Path(temp) / INSTALLER
            curl(MAVEN + FORGE_DIR + '/' + INSTALLER, incoming, 20_000_000, hosts={'maven.minecraftforge.net'})
            forge_metadata(incoming)
            incoming.rename(path)
    return path


def mojang_metadata():
    return json.loads(verify(CACHE / f'{VERSION}.json', MC_METADATA_SHA1, size=42248).read_bytes())


def rules_apply(item):
    allowed = 'rules' not in item
    for rule in item.get('rules', []):
        if set(rule) - {'action', 'os'} or set(rule.get('os', {})) - {'name', 'arch'}:
            raise ValueError(f'Unexpected Windows x64 library rule: {rule}')
        match = rule.get('os', {})
        if match.get('name', 'windows') == 'windows' and re.fullmatch(match.get('arch', '.*'), 'amd64'):
            allowed = rule['action'] == 'allow'
    return allowed


def mojang_libraries(metadata):
    for entry in metadata['libraries']:
        if not rules_apply(entry):
            continue
        classifier = entry['name'].split(':')[3:]
        if classifier in (['natives-windows-arm64'], ['natives-windows-x86']):
            continue
        yield entry


def library_entries(profile, version):
    result = {}
    for entry in [*profile['libraries'], *version['libraries']]:
        info = entry['downloads']['artifact']
        path = PurePosixPath(info['path'])
        if path.is_absolute() or '..' in path.parts:
            raise ValueError(f'Non-relative profile path: {path}')
        prev = result.setdefault(path, info)
        if (prev['sha1'], prev['size']) != (info['sha1'], info['size']):
            raise ValueError(f'Conflicting artifact checksums: {path}')
    return result


def populate(installer, profile, version, stage):
    libraries = stage / 'libraries'

    def fetch(item):
        rel, info = item
        target = libraries / rel
        if not info['url']:  # the installer generates the patched client
            return
        target.parent.mkdir(parents=True, exist_ok=True)
        cache_path = CACHE / 'install/libraries' / rel
        with ZipFile(installer) as archive:
            key = f'maven/{rel}'
            embedded = key in archive.namelist()
            if embedded:
                target.write_bytes(archive.read(key))
        if not embedded:
            if cache_path.exists():
                shutil.copyfile(verify_artifact(cache_path, info), target)
            else:
                curl(info['url'], target, info['size'], hosts={'maven.minecraftforge.net', 'libraries.minecraft.net'})
        verify_artifact(target, info)
        print(f'{info["sha1"]}  {rel}', flush=True)

    with ThreadPoolExecutor(max_workers=6) as pool:
        list(pool.map(fetch, library_entries(profile, version).items()))


def isolated_environment(base):
    names = {'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'CLASSPATH', 'APPDATA', 'LOCALAPPDATA',
             'USERPROFILE', 'HOME', 'TEMP', 'TMP', 'GRADLE_USER_HOME'}
    env = {k: v for k, v in os.environ.items() if k.upper() not in names}
    for name in sorted(names - {'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'CLASSPATH'}):
        isolated = base / name.lower()
        isolated.mkdir(parents=True, exist_ok=True)
        env[name] = str(isolated)
    return env


def java_base(java, local):
    return [str(java), '-Djava.awt.headless=true', f'-Duser.home={local / "home"}',
            f'-Djava.io.tmpdir={local / "tmp"}', '-Dfile.encoding=UTF-8', '-Xms128m', '-Xmx2g']


def run_logged(command, path, cwd, env, timeout):
    print(f'Executing at {cwd}; log: {path}', flush=True)
    with path.open('xb') as log:
        proc = subprocess.run(command, cwd=cwd, env=env, timeout=timeout, stdout=log, stderr=subprocess.STDOUT)
    return proc.returncode


def prepare():
    installer = installer_path()
    profile, version = forge_metadata(installer)
    metadata = mojang_metadata()
    stage = Path(mkdtemp(prefix='install-', dir=SCOPE))
    print(f'Stage {stage}', flush=True)
    populate(installer, profile, version, stage)
    for entry in mojang_libraries(metadata):
        info = entry['downloads']['artifact']
        destination = stage / 'libraries' / info['path']
        if destination.exists():
            verify_artifact(destination, info)
        else:
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(verify_artifact(CACHE / 'install/libraries' / info['path'], info), destination)
    vanilla = stage / 'versions' / VERSION
    vanilla.mkdir(parents=True)
    shutil.copyfile(CACHE / f'{VERSION}.json', vanilla / f'{VERSION}.json')
    shutil.copyfile(verify_artifact(CACHE / f'install/versions/{VERSION}/{VERSION}.jar',
                                    metadata['downloads']['client']), vanilla / f'{VERSION}.jar')
    shutil.copyfile(verify_artifact(CACHE / 'client.txt', metadata['downloads']['client_mappings']),
                    stage / 'client.txt')
    assets = stage / 'assets/indexes'
    assets.mkdir(parents=True)
    asset_index = metadata['assetIndex']
    index_file = f'{asset_index["id"]}.json'
    shutil.copyfile(verify_artifact(CACHE / 'install/assets/indexes' / index_file, asset_index), assets / index_file)
    (stage / 'launcher_profiles.json').write_text('{"profiles":{}}\n', encoding='utf-8')
    return stage


def install(java, stage, installer, profile, version):
    local = stage / 'environment'
    env = isolated_environment(local)
    # The official processor downloads its source even when invoked by an offline installer.
    # Pre-seed its verified output instead, using its pinned srgutils and cached Mojang bytes.
    mappings = stage / 'libraries/net/minecraft/client/1.21.11/client-1.21.11-mappings.tsrg'
    mappings.parent.mkdir(parents=True)
    srgutils = stage / 'libraries/net/minecraftforge/srgutils/0.5.10/srgutils-0.5.10.jar'
    cmd = [*java_base(java, local), '-cp', str(srgutils), str(HERE / 'PrepareCachedMappings.java'),
           str(stage / 'client.txt'), str(mappings)]
    if run_logged(cmd, stage / 'mapping.log', stage, env, 40):
        raise RuntimeError(f'Mapping conversion failed: {stage / "mapping.log"}')
    verify(mappings, profile['data']['MOJMAPS_SHA']['client'].strip("'"))
    cmd = [*java_base(java, local), '-jar', str(installer), '--installClient', str(stage), '--offline']
    rc = run_logged(cmd, stage / 'installer.log', stage, env, 180)
    if rc != 0:
        raise RuntimeError(f'Forge installer exited {rc}: {stage / "installer.log"}')
    for entry in version['libraries']:
        info = entry['downloads']['artifact']
        verify_artifact(stage / 'libraries' / info['path'], info)
    profile_file = stage / 'versions' / PROFILE_ID / f'{PROFILE_ID}.json'
    if json.loads(profile_file.read_bytes()) != version:
        raise RuntimeError('Installed profile differed from the pinned installer profile')
    for name in ('universal', 'client'):
        artifact = stage / 'libraries' / FORGE_DIR / f'forge-{COORD_VERSION}-{name}.jar'
        print(f'{digest(artifact)}  {artifact}', flush=True)


def profile_classpath(stage, profile, metadata):
    selected = {}
    for entry in [*profile['libraries'], *mojang_libraries(metadata)]:
        group, name, _, *classifier = entry['name'].split(':')
        key = (group, name, *classifier)
        if key in selected:
            continue  # A Forge library overrides the parent version of the same coordinate.
        selected[key] = entry['downloads']['artifact']
    result = [verify_artifact(stage / 'libraries' / info['path'], info) for info in selected.values()]
    client = stage / 'versions' / VERSION / f'{VERSION}.jar'
    return [*result, verify_artifact(client, metadata['downloads']['client'])]


def build_jar(java, work, source, filename, classpath, manifest, resources=None):
    jar = work / filename
    with TemporaryDirectory(dir=work) as temp:
        temp = Path(temp)
        subprocess.run([str(java.with_name('javac.exe')), '--release', '21', '-proc:none', '-encoding', 'UTF-8',
                        '-cp', os.pathsep.join(map(str, classpath)), '-d', str(temp), str(HERE / source)],
                       env=isolated_environment(work / 'env-build'), cwd=work, timeout=50, check=True)
        with ZipFile(jar, 'x') as output:
            output.writestr('META-INF/MANIFEST.MF', f'Manifest-Version: 1.0\r\n{manifest}\r\n')
            for entry, contents in (resources or {}).items():
                output.writestr(entry, contents)
            for bytecode in sorted(temp.rglob('*.class')):
                output.write(bytecode, bytecode.relative_to(temp).as_posix())
    return jar


def boot(java, stage, version, agent=None, *, drive=False, expect_hooks=0):
    metadata = mojang_metadata()
    artifacts = profile_classpath(stage, version, metadata)
    category = 'driven' if drive else ('baseline' if agent is None else 'candidate')
    run = Path(mkdtemp(prefix=category + '-', dir=SCOPE))
    local = run / 'environment'
    game = run / 'game'
    game.mkdir()
    (game / 'config').mkdir()
    (game / 'config/fml.toml').write_text('earlyWindowControl = false\nversionCheck = false\n', encoding='utf-8')
    (game / 'mods').mkdir()
    natives = game / 'natives'
    natives.mkdir()
    print(f'Run {run}', flush=True)
    asm = [path for path in artifacts if path.name in {'asm-9.10.1.jar', 'asm-tree-9.10.1.jar'}]
    if len(asm) != 2:
        raise RuntimeError('Expected the verified ASM core and tree from the Forge launch profile')
    javafml = next(path for path in artifacts if path.name.startswith('javafmllanguage-'))
    probe = build_jar(java, run, 'HeadlessProbe.java', 'forge-headless-probe.jar', asm,
                      'Premain-Class: forgeprobe.HeadlessProbe\r\nCan-Retransform-Classes: true\r\n')
    forge_fixture = build_jar(java, run, 'ForgeFixture.java', 'astrium-forge-probe.jar', [javafml], '', {
        'META-INF/mods.toml': ('modLoader="javafml"\nloaderVersion="[61,62)"\nlicense="Unlicense"\n'
                              '[[mods]]\nmodId="astrium_forge_probe"\nversion="1.0.0"\n'
                              'displayName="Astrium Forge compatibility probe"\n'),
    })
    shutil.copyfile(forge_fixture, game / 'mods' / forge_fixture.name)
    before_probe = []
    if agent is not None:
        print(f'Astrium candidate SHA-256 {digest(agent)}', flush=True)
        mods = game / 'astrium-mods'
        mods.mkdir()
        build_jar(java, mods, 'AstriumFixture.java', 'astrium-lifecycle-probe.jar', [agent], '', {
            'astrium.mod.json': json.dumps({'id': 'forge_lifecycle_probe', 'version': '1.0.0',
                                            'entrypoint': 'forgefixture.AstriumFixture'}),
        })
        before_probe = [f'-javaagent:{agent}', f'-Dastrium.mods.dir={mods}', '-Dastrium.minecraft.version=1.21.11',
                        '-Dastrium.hud=off']
    args = [*java_base(java, local)[1:], '-Xverify:all', '-Djava.net.preferIPv6Addresses=system',
            f'-Djava.library.path={natives}', f'-Dorg.lwjgl.system.SharedLibraryExtractPath={natives}',
            f'-Djna.tmpdir={natives}', f'-Dio.netty.native.workdir={natives}',
            '-Dhttp.proxyHost=127.0.0.1', '-Dhttp.proxyPort=1', '-Dhttps.proxyHost=127.0.0.1', '-Dhttps.proxyPort=1',
            '-Dminecraft.launcher.brand=forge-headless-probe', '-Dminecraft.launcher.version=1',
            f'-Dforgeprobe.expect-hooks={expect_hooks}', f'-Dforgeprobe.drive={str(drive).lower()}',
            *before_probe, f'-javaagent:{probe}', '-cp', os.pathsep.join(map(str, artifacts)), FORGE_MAIN,
            '--username', 'ForgeProbe', '--version', PROFILE_ID, '--versionType', 'release', '--gameDir', str(game),
            '--assetsDir', str(stage / 'assets'), '--assetIndex', metadata['assetIndex']['id'],
            '--uuid', 'df6addb8660037289f3a624287a34b10', '--accessToken', '0', *FORGE_TARGET]
    argfile = run / 'java.args'
    argfile.write_text('\n'.join('"' + item.replace('\\', '\\\\').replace('"', '\\"') + '"' for item in args) + '\n',
                       encoding='utf-8')
    log = run / 'bootstrap.log'
    rc = run_logged([str(java), f'@{argfile}'], log, game, isolated_environment(local), 120)
    print(f'Forge client bootstrap exited {rc}: {log}', flush=True)
    text = log.read_text(encoding='utf-8', errors='replace')
    if rc != 42 or 'FORGE_PROBE PRE_WINDOW_STOP' not in text or 'FORGE_FIXTURE constructed' not in text:
        raise RuntimeError(f'No successful pre-window checkpoint: {log}')
    print(f'PASS pre-window Forge checkpoint: {log}', flush=True)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['prepare', 'install', 'boot'])
    parser.add_argument('--stage', type=Path)
    parser.add_argument('--agent', type=Path)
    parser.add_argument('--expect-hooks', type=int, choices=[0, 11], default=0)
    parser.add_argument('--drive', action='store_true')
    parser.add_argument('--java', type=Path, default=JAVA)
    args = parser.parse_args()
    if os.name != 'nt':
        parser.error('the pinned bootstrap runner requires Windows x64')
    if args.action == 'prepare':
        print(prepare())
        return
    if args.action == 'boot' and not args.stage:
        parser.error('boot requires --stage from a completed disposable install')
    stage = args.stage.resolve() if args.stage else prepare()
    if stage.parent != SCOPE or not stage.name.startswith('install-'):
        parser.error('requires a disposable install-* directory from prepare')
    installer = installer_path()
    profile, version = forge_metadata(installer)
    if args.action == 'install':
        install(args.java.resolve(), stage, installer, profile, version)
    else:
        if (args.drive or args.expect_hooks) and args.agent is None:
            parser.error('a candidate --agent is required for hook expectations or driven lifecycle')
        if args.drive and args.expect_hooks != 11:
            parser.error('the driven check requires --expect-hooks 11')
        boot(args.java.resolve(), stage, version, args.agent.resolve(strict=True) if args.agent else None,
             drive=args.drive, expect_hooks=args.expect_hooks)


if __name__ == '__main__':
    main()
