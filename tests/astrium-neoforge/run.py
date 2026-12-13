#!/usr/bin/env python3
"""Isolated Windows x64 NeoForge 21.11.48 / Minecraft 1.21.11 production-client audit."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import sys
import tempfile
from urllib.parse import urlparse
from urllib.request import HTTPRedirectHandler, Request, build_opener
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
WORK = ROOT / 'build/tmp/astriumclient/coexistence-round23/neoforge'
MOJANG = ROOT / 'build/tmp/mcclient'
MC = '1.21.11'
NF = '21.11.48'
FML = '10.0.36'
NEOFORM = '20251209.172050'
PROFILE_ID = f'neoforge-{NF}'
MAIN = 'net.neoforged.fml.startup.Client'
JAVA = Path('F:/JDK21/jdk-21.0.3+9/bin/java.exe')
REPOS = {'maven.neoforged.net', 'libraries.minecraft.net', 'piston-data.mojang.com'}
INSTALLER_URL = f'https://maven.neoforged.net/releases/net/neoforged/neoforge/{NF}/{PROFILE_ID}-installer.jar'
INSTALLER_SHA256 = '1f14a4bac4aa885a497550fa5a8374451b7014cec27e1bb69ab16742fb689db0'
INSTALL_PROFILE_SHA256 = 'ceb653d3b1a1e899a7761a7943796416eeaaf66e42fa7b9223019a6649e127e5'
LAUNCH_PROFILE_SHA256 = '33c353712a8e69c26c5269a97f5cd6c5c03a1d649ea77e3c16e3fbf3b3b61bc3'
MC_METADATA_SHA1 = '48375a2045a20182f402770c146485c94aef4d12'
MC_METADATA_SHA256 = 'da98d0ea1cec2eaeeece146b50baaa9ddd3daa5db010cb6c15c4fcf16c976d63'
MC_CLIENT_SHA256 = '1473c9489ac50fda3c435049a76a70d61a10b8610db27f5ba9d8756b686cd3bd'
CANDIDATE_SHA256 = 'bb698568241745bad2c6b6c693329fd20b4f44f5ff1b07e273097dc857f7fa8b'
STAGE = WORK / 'install'
LIBRARIES = STAGE / 'libraries'
PATCHED = LIBRARIES / f'net/neoforged/minecraft-client-patched/{NF}/minecraft-client-patched-{NF}.jar'
TOOL = LIBRARIES / 'net/neoforged/installertools/installertools/4.0.6/installertools-4.0.6-fatjar.jar'
FORM = LIBRARIES / f'net/neoforged/neoform/{MC}-{NEOFORM}/neoform-{MC}-{NEOFORM}-mappings.tsrg.lzma'
MAPPINGS = LIBRARIES / f'net/minecraft/client/{MC}/client-{MC}-mappings.txt'
UNIVERSAL = LIBRARIES / f'net/neoforged/neoforge/{NF}/{PROFILE_ID}-universal.jar'
STAGE_CLIENT = STAGE / f'versions/{MC}/{MC}.jar'
MAX_FILE = 40 * 1024 * 1024
MAX_TOTAL = 250 * 1024 * 1024
HOOKS = {
    'net/minecraft/client/Minecraft.run()V -> onClientStart',
    'net/minecraft/client/Minecraft.runTick(Z)V -> onRunTick',
    'net/minecraft/client/Minecraft.tick()V -> onClientTick',
    'net/minecraft/client/gui/screens/Screen.init()V -> onScreenInit',
    'net/minecraft/client/gui/Gui.render(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V -> onGuiRender',
    'net/minecraft/client/KeyboardHandler.keyPress(JILnet/minecraft/client/input/KeyEvent;)V -> onKeyPress',
    'net/minecraft/client/multiplayer/ClientPacketListener.close()V -> onDisconnect',
    'net/minecraft/client/multiplayer/ClientPacketListener.handleLogin(Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V -> onLogin',
    'net/minecraft/client/multiplayer/ClientPacketListener.handleConfigurationStart(Lnet/minecraft/network/protocol/game/ClientboundStartConfigurationPacket;)V -> onReconfiguration',
    'net/minecraft/client/multiplayer/ClientPacketListener.handleCustomPayload(Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;)V -> onCustomPayload',
    'net/minecraft/client/multiplayer/ClientCommonPacketListenerImpl.onDisconnect(Lnet/minecraft/network/DisconnectionDetails;)V -> onDisconnect',
}


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def fetch(url, limit):
    parsed = urlparse(url)
    if parsed.scheme != 'https' or parsed.netloc not in REPOS or not 0 < limit <= MAX_FILE:
        raise ValueError(f'URL/limit not approved: {url} / {limit}')
    with build_opener(NoRedirect()).open(Request(url, headers={'User-Agent': 'Astrium-NeoForge-audit/1'}),
                                         timeout=45) as response:
        data = response.read(limit + 1)
    if len(data) > limit:
        raise ValueError(f'oversize download: {url}')
    return data


def from_bytes(path, data):
    # Re-running stage verifies instead of overwriting prior evidence.
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists():
        if path.read_bytes() != data:
            raise ValueError(f'refusing to overwrite different bytes: {path}')
    else:
        with path.open('xb') as file:
            file.write(data)
    return path


def sha(path, algorithm='sha256'):
    with path.open('rb') as source:
        return hashlib.file_digest(source, algorithm).hexdigest()


def require(path, digest, size=None, algorithm='sha256'):
    observed = sha(path, algorithm)
    if observed != digest or (size is not None and path.stat().st_size != size):
        raise ValueError(f'{algorithm} / size mismatch for {path}: {observed} / {path.stat().st_size}')
    return path


def artifact(path, expected, cached=None, download=False):
    size, digest = expected['size'], expected['sha1']
    if not 0 < size <= MAX_FILE or not re.fullmatch(r'[a-f0-9]{40}', digest):
        raise ValueError(f'unexpected pinned artifact preset: {expected}')
    if not path.is_file():
        if cached is not None and cached.is_file():
            data = require(cached, digest, size, 'sha1').read_bytes()
        elif download:
            data = fetch(expected['url'], size)
        else:
            raise FileNotFoundError(path)
        if len(data) != size or hashlib.sha1(data).hexdigest() != digest:
            raise ValueError(f'download/cache verification failed: {path}')
        from_bytes(path, data)
    return require(path, digest, size, 'sha1')


def maven_path(coordinate):
    coordinate, _, extension = coordinate.partition('@')
    group, artifact_id, version, *classifier = coordinate.split(':')
    name = '-'.join([artifact_id, version, *classifier])
    return f'{group.replace(".", "/")}/{artifact_id}/{version}/{name}.{extension or "jar"}'


def library_artifact(entry):
    expected = entry['downloads']['artifact']
    rel = expected['path']
    parts = PurePosixPath(rel)
    if parts.is_absolute() or '..' in parts.parts or maven_path(entry['name']) != rel:
        raise ValueError(f'inconsistent library profile entry: {entry}')
    parsed = urlparse(expected['url'])
    if parsed.scheme != 'https' or parsed.netloc not in REPOS or not parsed.path.endswith('/' + rel):
        raise ValueError(f'unapproved library profile URL: {expected}')
    return expected


def windows(library):
    allowed = 'rules' not in library
    for rule in library.get('rules', []):
        platform = rule.get('os', {})
        if set(rule) - {'action', 'os'} or set(platform) - {'name', 'arch'}:
            raise ValueError(f'unknown library/argument rule: {rule}')
        if platform.get('name', 'windows') == 'windows' and re.fullmatch(platform.get('arch', '.*'), 'amd64'):
            allowed = rule['action'] == 'allow'
    return allowed


def profiles(download=False):
    installer = WORK / f'{PROFILE_ID}-installer.jar'
    if download:
        published = WORK / 'installer.sha256'
        if not published.is_file():
            from_bytes(published, fetch(INSTALLER_URL + '.sha256', 1024))
        if published.read_text(encoding='ascii').strip() != INSTALLER_SHA256:
            raise ValueError('official installer checksum disagrees with pin')
        if not installer.is_file():
            data = fetch(INSTALLER_URL, 4236966)
            if hashlib.sha256(data).hexdigest() != INSTALLER_SHA256:
                raise ValueError('downloaded installer disagrees with pin')
            from_bytes(installer, data)
    require(installer, INSTALLER_SHA256, 4236966)
    profiles = []
    with ZipFile(installer) as jar:
        for name, digest in [('install_profile.json', INSTALL_PROFILE_SHA256), ('version.json', LAUNCH_PROFILE_SHA256)]:
            data = jar.read(name)
            if hashlib.sha256(data).hexdigest() != digest:
                raise ValueError(f'embedded {name} differs from the pin')
            if download:
                from_bytes(WORK / name, data)
            profiles.append(json.loads(data))
    installation, launch = profiles
    metadata = require(MOJANG / f'{MC}.json', MC_METADATA_SHA256, 42248)
    require(metadata, MC_METADATA_SHA1, 42248, 'sha1')
    if download:
        from_bytes(STAGE / f'versions/{MC}/{MC}.json', metadata.read_bytes())
        from_bytes(STAGE / f'versions/{PROFILE_ID}/{PROFILE_ID}.json', (WORK / 'version.json').read_bytes())
    if (installation['minecraft'], installation['version'], launch['id'], launch['inheritsFrom'],
            launch['mainClass'], launch['type'], launch['arguments']['game']) != (
            MC, PROFILE_ID, PROFILE_ID, MC, MAIN, 'release',
            ['--fml.neoForgeVersion', NF, '--fml.mcVersion', MC, '--fml.neoFormVersion', NEOFORM]):
        raise ValueError('unexpected installer or official production client profile')
    return installation, launch, json.loads(metadata.read_bytes())


def installed_libraries(installation, launch, mojang):
    libraries = {}
    for layer in (installation['libraries'], launch['libraries'], filter(windows, mojang['libraries'])):
        for entry in layer:
            expected = library_artifact(entry)
            previous = libraries.setdefault(expected['path'], expected)
            if previous != expected:
                raise ValueError(f'conflicting inputs at {expected["path"]}')
    return libraries


def environment(run):
    env = {key: value for key, value in os.environ.items() if key.upper() not in {
        'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'CLASSPATH',
    }}
    home, tmp = run / 'home', run / 'tmp'
    for directory in (home / 'Roaming', home / 'Local', tmp):
        directory.mkdir(parents=True, exist_ok=True)
    env.update(APPDATA=str(home / 'Roaming'), LOCALAPPDATA=str(home / 'Local'), USERPROFILE=str(home),
               HOME=str(home), TEMP=str(tmp), TMP=str(tmp))
    jvm = [f'-Duser.home={home}', f'-Djava.io.tmpdir={tmp}', '-Djava.awt.headless=true', '-Dfile.encoding=UTF-8']
    return env, jvm


def record_process(argv, run, name, timeout):
    from_bytes(run / (name + '.command.json'), (json.dumps([str(arg) for arg in argv], indent=2) + '\n').encode())
    log_path = run / (name + '.log')
    env, _ = environment(run)
    with log_path.open('xb') as log:
        try:
            result = subprocess.run([str(arg) for arg in argv], cwd=run, env=env, stdin=subprocess.DEVNULL,
                                    stdout=log, stderr=subprocess.STDOUT, timeout=timeout)
            code = result.returncode
        except subprocess.TimeoutExpired:
            code = 'timeout'
        log.write(f'\n[AUDIT] exit={code}\n'.encode())
    print(f'{name}: exit={code} log={log_path}', flush=True)
    return code, log_path


def stage(java):
    WORK.mkdir(parents=True, exist_ok=True)
    installation, launch, mojang = profiles(download=True)
    libraries = installed_libraries(installation, launch, mojang)
    client = mojang['downloads']['client']
    mappings = mojang['downloads']['client_mappings']
    index = mojang['assetIndex']
    if sum(a['size'] for a in [*libraries.values(), client, mappings, index]) > MAX_TOTAL:
        raise ValueError('pinned install inputs exceed staging budget')
    entries = [(LIBRARIES / rel, a, MOJANG / 'install/libraries' / rel) for rel, a in libraries.items()]
    entries += [(STAGE_CLIENT, client, MOJANG / f'install/versions/{MC}/{MC}.jar'),
                (MAPPINGS, mappings, None),
                (STAGE / f'assets/indexes/{index["id"]}.json', index,
                 MOJANG / f'install/assets/indexes/{index["id"]}.json')]
    print(f'Verifying {len(entries)} pinned inputs; production entrypoint {MAIN}', flush=True)
    with ThreadPoolExecutor(max_workers=8) as executor:
        results = list(executor.map(lambda args: artifact(*args, download=True), entries))
    require(STAGE_CLIENT, MC_CLIENT_SHA256)
    manifest = ''.join(f'{sha(path)}  {path.relative_to(STAGE).as_posix()}\n' for path in sorted(results))
    from_bytes(WORK / 'input-artifacts.sha256', manifest.encode())
    with ZipFile(WORK / f'{PROFILE_ID}-installer.jar') as installer:
        patches = from_bytes(WORK / 'client.lzma', installer.read('data/client.lzma'))
    # Installer client recipe: DOWNLOAD_MOJMAPS is replaced with validation of the exact Mojang mapping
    # download above; PROCESS_MINECRAFT_JAR below is executed verbatim after placeholder resolution.
    processor = next(p for p in installation['processors'] if 'PROCESS_MINECRAFT_JAR' in p['args'])
    substitutions = {'{MINECRAFT_JAR}': STAGE_CLIENT, '{MOJMAPS}': MAPPINGS, '{PATCHED}': PATCHED,
                     '{ROOT}/libraries/': LIBRARIES, f'[net.neoforged:neoform:{MC}-{NEOFORM}:mappings@tsrg.lzma]': FORM,
                     '{BINPATCH}': patches}
    if processor['jar'] != 'net.neoforged.installertools:installertools:4.0.6:fatjar' or processor['classpath'] != [processor['jar']]:
        raise ValueError('production processor differs from the pinned recipe')
    run = Path(tempfile.mkdtemp(prefix='process-client-', dir=WORK))
    if PATCHED.exists():
        output_manifest = WORK / 'processed-client.sha256'
        expected, rel = output_manifest.read_text(encoding='ascii').strip().split('  ', 1)
        if rel != PATCHED.relative_to(STAGE).as_posix():
            raise ValueError('bad processed client manifest')
        require(PATCHED, expected)
    else:
        PATCHED.parent.mkdir(parents=True, exist_ok=True)
        _, jvm = environment(run)
        argv = [java, *jvm, '-Xmx2G', '-jar', TOOL, *(substitutions.get(v, v) for v in processor['args'])]
        result, log = record_process(argv, run, 'official-process-client', 180)
        if result != 0:
            raise RuntimeError(f'official processor failed; see {log}')
        from_bytes(WORK / 'processed-client.sha256', f'{sha(PATCHED)}  {PATCHED.relative_to(STAGE).as_posix()}\n'.encode())
    with ZipFile(PATCHED) as patched:
        for name in ('net/minecraft/client/main/Main.class', 'net/minecraft/client/Minecraft.class'):
            patched.getinfo(name)
    print(f'Staged verified official inputs and processed named client: {PATCHED}', flush=True)


def launch_inputs():
    installation, launch, mojang = profiles()
    for rel, expected in installed_libraries(installation, launch, mojang).items():
        artifact(LIBRARIES / rel, expected)
    artifact(STAGE_CLIENT, mojang['downloads']['client'])
    index = mojang['assetIndex']
    artifact(STAGE / f'assets/indexes/{index["id"]}.json', index)
    expected, _, rel = (WORK / 'processed-client.sha256').read_text(encoding='ascii').strip().partition('  ')
    if rel != PATCHED.relative_to(STAGE).as_posix():
        raise ValueError('bad processed client manifest')
    require(PATCHED, expected)
    # Child profile overrides parent libraries by Maven group/artifact/classifier; the patched
    # and universal jars are discovered by FML and deliberately not on the launcher classpath.
    jars = {}
    for entry in [*launch['libraries'], *filter(windows, mojang['libraries'])]:
        group, name, _, *classifier = entry['name'].split(':')
        jars.setdefault((group, name, *classifier), LIBRARIES / library_artifact(entry)['path'])
    return launch, mojang, list(jars.values())


def build_fixture(java, work, run, source, classpath, resources, output):
    classes = work / (source + '-classes')
    classes.mkdir()
    _, jvm = environment(run)
    command = [java.with_name('javac.exe'), f'-J{jvm[0]}', f'-J{jvm[1]}', '--release', '21',
               '-proc:none', '-encoding', 'UTF-8', '-cp', os.pathsep.join(map(str, classpath)),
               '-d', classes, HERE / (source + '.java')]
    result, log = record_process(command, run, 'build-' + source, 45)
    if result != 0:
        raise RuntimeError(f'Fixture compilation failed; see {log}')
    output.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(output, 'x') as jar:
        for name, data in resources.items():
            jar.writestr(name, data)
        for path in sorted(classes.rglob('*.class')):
            jar.write(path, path.relative_to(classes).as_posix())
    return output


def audit(java, mode, agent):
    launch, mojang, libraries = launch_inputs()
    instance = Path(tempfile.mkdtemp(prefix=mode + '-', dir=WORK))
    game = instance / 'game'
    build = instance / 'fixtures'
    game.mkdir()
    build.mkdir()
    from_bytes(game / 'config/fml.toml', b'earlyWindowControl = false\n')
    guard_manifest = ('Manifest-Version: 1.0\r\n'
                      'Premain-Class: coexistence.neoforge.audit.HeadlessGuard\r\n'
                      'Can-Retransform-Classes: true\r\n\r\n')
    guard = build_fixture(java, build, instance, 'HeadlessGuard', libraries,
                          {'META-INF/MANIFEST.MF': guard_manifest}, build / 'headless-guard.jar')
    neo_mod = ('modLoader="javafml"\nloaderVersion="[10,)"\nlicense="MIT"\n'
               '[[mods]]\nmodId="astrium_neoforge_fixture"\nversion="1.0.0"\n'
               'displayName="Astrium NeoForge audit fixture"\n')
    build_fixture(java, build, instance, 'NeoForgeFixture', libraries,
                  {'META-INF/neoforge.mods.toml': neo_mod}, game / 'mods/neo-fixture.jar')
    env, jvm = environment(instance)
    del env
    jvm += ['-Xms256M', '-Xmx3G', '-Xverify:all', '-Djava.net.useSystemProxies=false',
            f'-Dorg.lwjgl.glfw.libname={instance / "graphics-prohibited-glfw.dll"}',
            f'-Dorg.lwjgl.tinyfd.libname={instance / "graphics-prohibited-tinyfd.dll"}']
    if agent is not None:
        mods = game / 'astrium-mods'
        descriptor = json.dumps({'id': 'neo_coexistence', 'version': '1.0.0',
                                 'entrypoint': 'coexistence.neoforge.astrium.AstriumFixture'})
        build_fixture(java, build, instance, 'AstriumFixture', [agent], {'astrium.mod.json': descriptor},
                      mods / 'astrium-fixture.jar')
        jvm += [f'-javaagent:{agent}', f'-Dastrium.minecraft.version={MC}', f'-Dastrium.mods.dir={mods}',
                '-Dastrium.hud=off', '-Dastrium.neoforge.audit.agent=true']
    if mode == 'driven':
        jvm += ['-Dastrium.neoforge.audit.driven=true']
    jvm += [f'-javaagent:{guard}']
    jvm += [v.replace('${library_directory}', str(LIBRARIES)) for v in launch['arguments']['jvm']]
    if any('${' in v for v in jvm):
        raise ValueError('unresolved profile substitution')
    username = 'NeoHeadlessAudit'
    argv = [java, *jvm, '-cp', os.pathsep.join(map(str, [*libraries, STAGE_CLIENT])), launch['mainClass'],
            *launch['arguments']['game'], '--username', username, '--version', PROFILE_ID, '--versionType', 'release',
            '--gameDir', game, '--assetsDir', STAGE / 'assets', '--assetIndex', mojang['assetIndex']['id'],
            '--uuid', 'd413a32a-c7ad-3c4e-83fb-5fc68d6a93718', '--accessToken', '0',
            '--disableMultiplayer', '--disableChat']
    code, log = record_process(argv, instance, 'production-client', 170)
    result = log.read_text(encoding='utf-8', errors='replace')
    indicators = [f'define {MAIN.replace(".", "/")} loader=jdk.internal.loader.ClassLoaders$AppClassLoader',
                  'define net/minecraft/client/main/Main loader=net.neoforged.fml.classloading.transformation.TransformingClassLoader',
                  '[neo-fixture] constructor production=true', '[neo-fixture] FMLConstructModEvent',
                  '[neo-fixture] verified six production target classes without initialization',
                  '[neo-audit] CHECKPOINT official Main after ClientModLoader.begin and before RenderSystem.initRenderThread']
    if code != 73 or any(indicator not in result for indicator in indicators) or 'BLOCKED unexpected graphics path' in result:
        raise RuntimeError(f'production baseline checkpoint criteria failed; see {log}')
    observed_sites = set(re.findall(r'^\[neo-audit\] hook (.+)$', result, re.MULTILINE))
    expected_sites = HOOKS if mode in {'named', 'driven'} else set()
    if observed_sites != expected_sites:
        raise RuntimeError(f'unexpected hook-site set: missing={sorted(expected_sites - observed_sites)} '
                           f'extra={sorted(observed_sites - expected_sites)}; see {log}')
    if agent is not None:
        required = ['[astrium-fixture] initialized loader=astrium.ModLoader$ModClassLoader '
                    'apiLoader=jdk.internal.loader.ClassLoaders$AppClassLoader']
        required += [f'[neo-fixture] Astrium identity astrium.{name} same=true readable=true'
                     for name in ('ClientMod', 'Events', 'AstriumHook')]
        if any(marker not in result for marker in required):
            raise RuntimeError(f'Astrium fixture or game-loader identity failed; see {log}')
    callback_lines = set(re.findall(r'^\[astrium-fixture\] (onClientStart|onClientTick|key|payload)$', result, re.MULTILINE))
    if mode == 'driven':
        if (callback_lines != {'onClientStart', 'onClientTick', 'key', 'payload'}
                or '[neo-drive] Networking.selftest=true' not in result
                or 'encoded=12 bytes, decoded+dispatched=true' not in result
                or any(err in result for err in ('InaccessibleObjectException', 'IllegalAccessError', 'IllegalAccessException'))):
            raise RuntimeError(f'synthetic callback or payload codec failed; see {log}')
    elif callback_lines or '[neo-drive]' in result:
        raise RuntimeError(f'unexpected callback in checkpoint-only mode; see {log}')
    if mode == 'original':
        print(f'EXPECTED MISMATCH: FML fixture passed and Astrium addon initialized, but zero Mojang hook sites; {log}')
    else:
        print(f'PASS {mode}: official FML + Main reached pre-render checkpoint; '
              f'{len(observed_sites)} hooks, {len(callback_lines)} driven callbacks; {log}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java', type=Path, default=JAVA)
    parser.add_argument('action', choices=['stage', 'baseline', 'original', 'named', 'driven'])
    args = parser.parse_args()
    java = args.java.resolve(strict=True)
    named = ('candidate-named-01', '5001f9d933b79950e90d6f58135ae5f5d63a3fdee06c5a5459fce095ac1a3e65')
    candidates = {'original': ('candidate', CANDIDATE_SHA256), 'named': named, 'driven': named}
    if args.action == 'stage':
        stage(java)
    else:
        candidate = candidates.get(args.action)
        agent = require(WORK.parent / candidate[0] / 'agent.jar', candidate[1]) if candidate else None
        audit(java, args.action, agent)


if __name__ == '__main__':
    main()
