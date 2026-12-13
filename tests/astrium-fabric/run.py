#!/usr/bin/env python3
"""Verify Fabric 0.18.4 with Astrium and the staged 1.21.11 client on Windows x64."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from urllib.request import urlopen
import uuid
from zipfile import ZipFile


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
WORK = ROOT / 'build/tmp/astriumclient/coexistence'
MOJANG = ROOT / 'build/tmp/mcclient'
INSTALL = MOJANG / 'install'
JAVA = Path('F:/JDK21/jdk-21.0.3+9/bin/java.exe')
ASM = ROOT / '_env/apache-maven-3.10.2/lib/asm-9.11.1.jar'
ASM_SHA256 = 'ae4e6e10d59d0a1500317764b21881ad883f8550e33c66e6142f7032c6fb566c'
METADATA_SHA1 = '48375a2045a20182f402770c146485c94aef4d12'
VERSION = '1.21.11'
PROFILE_ID = 'fabric-loader-0.18.4-1.21.11'
PROFILE = 'https://meta.fabricmc.net/v2/versions/loader/1.21.11/0.18.4/profile/json'
MAVEN = 'https://maven.fabricmc.net/'
PROFILE_JVM = [
    '-XX:+UnlockDiagnosticVMOptions', '-XX:-UseBASE64Intrinsics',
    '-DFabricMcEmu= net.minecraft.client.main.Main ',
]
FABRIC_MAIN = 'net.fabricmc.loader.impl.launch.knot.KnotClient'
LIBRARIES = {
    'org.ow2.asm:asm:9.9': '03d99a74ad1ee5c71334ef67437f4ef4fe3488caa7c96d8645abc73c8e2017d4',
    'org.ow2.asm:asm-analysis:9.9': '6a15d28e8bd29ba4fd5bca4baf9b50e8fba2d7b51fbf78cfa0c875a7214c678b',
    'org.ow2.asm:asm-commons:9.9': 'db2f6f26150bbe7c126606b4a1151836bcc22a1e05a423b3585698bece995ff8',
    'org.ow2.asm:asm-tree:9.9': '42178f3775c9c63f9e5e1446747d29b4eca4d91bd6e75e5c43cfa372a47d38c6',
    'org.ow2.asm:asm-util:9.9': '3842e13cfe324ee9ab7cdc4914be9943541ead397c17e26daf0b8a755bede717',
    'net.fabricmc:sponge-mixin:0.17.0+mixin.0.8.7': 'e7889fcd185e4199052dcbcf0fe2128581cbf8630aea7feb37429667b1ba49a9',
    'net.fabricmc:intermediary:1.21.11': '886da9b21bf26b24a18960ec868612630821f161d7e8b23cd64bbaa51298cabc',
    'net.fabricmc:fabric-loader:0.18.4': 'ea300b841949a290641db8c137e3da205462a089a7472d8f1657179fd23bcf4a',
}
HOOK_METHODS = {
    'class_310.method_1514', 'class_310.method_1574', 'class_310.method_1523', 'class_329.method_1753',
    'class_437.method_25426', 'class_634.method_11120', 'class_634.method_52798', 'class_8673.method_10839',
    'class_634.method_47658', 'class_634.method_11152', 'class_309.method_1466',
}


def verify(path, expected, algorithm='sha256', size=None):
    with path.open('rb') as source:
        digest = hashlib.file_digest(source, algorithm).hexdigest()
    if digest != expected or (size is not None and path.stat().st_size != size):
        raise ValueError(f'artifact verification failed: {path}')
    return path


def maven_path(coordinate):
    group, name, version = coordinate.split(':')
    return f'{group.replace(".", "/")}/{name}/{version}/{name}-{version}.jar'


def stage():
    with urlopen(PROFILE, timeout=30) as response:
        profile = json.load(response)
    if (profile['id'], profile['inheritsFrom'], profile['mainClass'], profile['arguments']['jvm']) != (
        PROFILE_ID, VERSION, FABRIC_MAIN, PROFILE_JVM,
    ) or [entry['name'] for entry in profile['libraries']] != list(LIBRARIES):
        raise ValueError('official Fabric profile differs from the pinned profile')
    for entry in profile['libraries']:
        coordinate = entry['name']
        relative = maven_path(coordinate)
        expected = LIBRARIES[coordinate]
        url = MAVEN + relative
        if entry['url'] != MAVEN:
            raise ValueError(f'unexpected repository for {coordinate}')
        published = entry.get('sha256')
        if published is None:
            with urlopen(url + '.sha256', timeout=30) as response:
                published = response.read().decode('ascii').strip()
        if published != expected:
            raise ValueError(f'published checksum differs from the pin for {coordinate}')
        target = WORK / 'libraries' / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        if not target.exists():
            with tempfile.TemporaryDirectory(dir=target.parent) as temp:
                candidate = Path(temp) / target.name
                with urlopen(url, timeout=60) as response:
                    candidate.write_bytes(response.read())
                verify(candidate, expected, size=entry.get('size')).replace(target)
        verify(target, expected, size=entry.get('size'))
        print(f'{expected}  {coordinate}')
    (WORK / 'fabric-profile.json').write_text(json.dumps(profile, indent=2) + '\n', encoding='utf-8')
    mojang_classpath(launch=True)


def fabric_classpath():
    return [verify(WORK / 'libraries' / maven_path(coordinate), expected)
            for coordinate, expected in LIBRARIES.items()]


def mojang_artifact(path, artifact):
    return verify(path, artifact['sha1'], 'sha1', artifact['size'])


def applies_to_windows(library):
    allowed = 'rules' not in library
    for rule in library.get('rules', []):
        platform = rule.get('os', {})
        if set(rule) - {'action', 'os'} or set(platform) - {'name', 'arch'}:
            raise ValueError(f'unexpected library rule: {rule}')
        if platform.get('name', 'windows') == 'windows' and re.fullmatch(platform.get('arch', '.*'), 'amd64'):
            allowed = rule['action'] == 'allow'
    return allowed


def mojang_classpath(*, launch):
    metadata_path = verify(MOJANG / f'{VERSION}.json', METADATA_SHA1, 'sha1', 42248)
    metadata = json.loads(metadata_path.read_bytes())
    classpath = [mojang_artifact(INSTALL / f'versions/{VERSION}/{VERSION}.jar', metadata['downloads']['client'])]
    for library in metadata['libraries']:
        if not applies_to_windows(library):
            continue
        classifier = library['name'].split(':')[3:]
        if classifier and classifier[0].startswith('natives-') and (not launch or classifier != ['natives-windows']):
            continue
        artifact = library['downloads']['artifact']
        classpath.append(mojang_artifact(INSTALL / 'libraries' / artifact['path'], artifact))
    if launch:
        mojang_artifact(INSTALL / 'assets/indexes/29.json', metadata['assetIndex'])
    return classpath


def java_env():
    return {key: value for key, value in os.environ.items() if key.upper() not in {
        'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'CLASSPATH',
    }}


def build_agent(java, agent):
    subprocess.run([
        sys.executable, str(ROOT / 'java/client/build-agent.py'), '--asm', str(verify(ASM, ASM_SHA256)),
        '--output', str(agent), '--javac', str(java.with_name('javac.exe')),
    ], check=True, env=java_env())


def build_fixture(java, sources, classpath, metadata, destination):
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=destination.parent) as temp:
        work = Path(temp)
        subprocess.run([
            str(java.with_name('javac.exe')), '--release', '21', '-proc:none', '-encoding', 'UTF-8',
            '-cp', os.pathsep.join(map(str, classpath)), '-d', str(work),
            *(str(HERE / f'{name}.java') for name in sources),
        ], check=True, env=java_env())
        archive = work / destination.name
        with ZipFile(archive, 'w') as fixture:
            for path in sorted(work.rglob('*.class')):
                fixture.write(path, path.relative_to(work).as_posix())
            for filename, document in metadata.items():
                fixture.writestr(filename, json.dumps(document))
        archive.replace(destination)


def build_fixtures(java, agent, libraries, game):
    build_fixture(java, ['FabricPreLaunchFixture', 'FabricKeyMixin'], libraries, {
        'fabric.mod.json': {
            'schemaVersion': 1, 'id': 'coexistence_prelaunch', 'version': '1.0.0', 'environment': 'client',
            'entrypoints': {'preLaunch': ['coexistence.FabricPreLaunchFixture']},
            'depends': {'fabricloader': '=0.18.4', 'minecraft': '=1.21.11'},
            'mixins': ['coexistence.mixins.json'],
        },
        'coexistence.mixins.json': {
            'required': True, 'package': 'coexistence.mixin', 'compatibilityLevel': 'JAVA_21',
            'client': ['FabricKeyMixin'], 'injectors': {'defaultRequire': 1},
        },
    }, game / 'fabric-mods/coexistence-prelaunch.jar')
    build_fixture(java, ['AstriumLifecycleFixture'], [agent], {'astrium.mod.json': {
        'id': 'coexistence_lifecycle', 'version': '1.0.0', 'entrypoint': 'coexistence.AstriumLifecycleFixture',
    }}, game / 'astrium-mods/coexistence-lifecycle.jar')


def launch_command(java, agent, libraries, game, *, probe, mods, fabric_mods, port=None, username='AstriumFabric'):
    classpath = libraries + mojang_classpath(launch=not probe)
    jvm = [
        '-Xms256M' if probe else '-Xms1G', '-Xmx2G', '-Dfile.encoding=UTF-8', *PROFILE_JVM,
        f'-Dfabric.modsFolder={fabric_mods}', f'-Djava.io.tmpdir={game}', f'-javaagent:{agent}',
        '-Dastrium.minecraft.version=1.21.11',
    ]
    if probe:
        jvm.extend(['-Xverify:all', '-Djava.awt.headless=true', '-Dastrium.hud=off',
                    f'-Dfabric.systemLibraries={libraries[0]}'])
    if mods is not None:
        jvm.append(f'-Dastrium.mods.dir={mods}')
    offline_id = uuid.UUID(bytes=hashlib.md5(f'OfflinePlayer:{username}'.encode()).digest(), version=3)
    game_args = [
        '--username', username, '--version', PROFILE_ID, '--gameDir', str(game),
        '--assetsDir', str(INSTALL / 'assets'), '--assetIndex', '29', '--uuid', str(offline_id),
        '--accessToken', '0', '--userType', 'legacy', '--userProperties', '{}', '--width', '1280', '--height', '720',
    ]
    if port is not None:
        game_args.extend(['--quickPlayMultiplayer', f'127.0.0.1:{port}'])
    main = str(HERE / 'FabricCoexistenceProbe.java') if probe else FABRIC_MAIN
    return [str(java), *jvm, '-cp', os.pathsep.join(map(str, classpath)), main, *game_args]


def test(java, agent, output=None):
    libraries = fabric_classpath()
    game = output / 'instance' if output is not None else WORK / 'instances/production-fabric-test'
    build_fixtures(java, agent, libraries, game)
    argv = launch_command(java, agent, libraries, game, probe=True, mods=game / 'astrium-mods',
                          fabric_mods=game / 'fabric-mods')
    log_path = (output if output is not None else WORK) / 'production-fabric-test.log'
    with log_path.open('wb') as log:
        result = subprocess.run(argv, check=False, stdout=log, stderr=subprocess.STDOUT,
                                cwd=game, env=java_env(), timeout=240)
    log_text = log_path.read_text(encoding='utf-8', errors='replace')
    patched = set(re.findall(r'\[astrium-agent\] patching net/minecraft/(class_\d+\.method_\d+)\(', log_text))
    verified = '[coexistence] Fabric preLaunch and Mixin ran, Astrium callbacks and packet codec passed' in log_text
    if result.returncode != 0 or patched != HOOK_METHODS or not verified:
        raise RuntimeError(f'Fabric test exited {result.returncode}, patched {sorted(patched)}; see {log_path}')
    if output is not None:
        with agent.open('rb') as binary:
            sha256 = hashlib.file_digest(binary, 'sha256').hexdigest()
        report = dict(minecraft=VERSION, fabric_loader='0.18.4', runtime_namespace='intermediary',
                      mode='headless_probe_before_minecraft_main', exit_code=result.returncode,
                      agent=str(agent), agent_sha256=sha256, hooks=sorted(patched), log=log_path.name)
        (output / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(f'PASS Fabric 0.18.4 / Minecraft {VERSION}: {len(patched)} hooks; {log_path}')


def test_vanilla(java, agent, output):
    output.mkdir(parents=True, exist_ok=False)
    classes = output / 'classes'
    source = HERE / 'VanillaCoexistenceProbe.java'
    with agent.open('rb') as binary:
        sha256 = hashlib.file_digest(binary, 'sha256').hexdigest()
    subprocess.run([str(java.with_name('javac.exe')), '--release', '21', '-proc:none', '-encoding', 'UTF-8',
                    '-cp', str(agent), '-d', str(classes), str(source)], cwd=output,
                   env=java_env(), check=True, timeout=180)
    classpath = os.pathsep.join(map(str, [classes, *mojang_classpath(launch=False)]))
    argv = [str(java), '-Xverify:all', '-Xlog:startuptime=info:file=jvm-startup.log',
            '-Djava.awt.headless=true', '-Dastrium.example=off',
            f'-javaagent:{agent}', '-cp', classpath, 'coexistence.vanilla.VanillaCoexistenceProbe']
    log_path = output / 'vanilla-test.log'
    env = java_env()
    with log_path.open('xb') as log:
        with subprocess.Popen(argv, cwd=output, env=env, stdin=subprocess.DEVNULL, stdout=log,
                              stderr=subprocess.STDOUT) as proc:
            try:
                exit_code = proc.wait(timeout=240)
            except subprocess.TimeoutExpired as exc:
                try:
                    with (output / 'threads.log').open('xb') as threads:
                        subprocess.run([str(java.with_name('jcmd.exe')), str(proc.pid), 'Thread.print', '-l'],
                                       cwd=output, env=env, stdin=subprocess.DEVNULL, stdout=threads,
                                       stderr=subprocess.STDOUT, check=False, timeout=10)
                except (OSError, subprocess.TimeoutExpired):
                    pass
                finally:
                    proc.kill()
                    proc.wait()
                raise RuntimeError(f'Vanilla probe timed out; see {log_path} and JVM diagnostics') from exc
    text = log_path.read_text(encoding='utf-8', errors='replace')
    expected = {'gfj.j()V', 'gfj.x()V', 'gfj.d(Z)V', 'giq.a(Lgir;Lgez;)V', 'gsb.bg_()V',
                'hig.a(Laew;)V', 'hig.a(Lahi;)V', 'hig.a(Lacd;)V', 'hig.j()V',
                'hia.a(Lww;)V', 'gfi.a(JILgzb;)V'}
    patched = re.findall(r'\[astrium-agent\] patching (\S+) \(', text)
    if (exit_code != 0 or len(patched) != len(expected) or set(patched) != expected
            or '[astrium-agent] transform failed' in text or 'PASS original 1.21.11:' not in text):
        raise RuntimeError(f'Vanilla probe exited {exit_code}, patched {patched}; see {log_path}')
    with agent.open('rb') as binary:
        if hashlib.file_digest(binary, 'sha256').hexdigest() != sha256:
            raise ValueError('agent archive changed while running the vanilla probe')
    report = dict(minecraft=VERSION, runtime_namespace='obfuscated', mode='headless_direct_hook_probe',
                  exit_code=exit_code, agent=str(agent), agent_sha256=sha256,
                  hooks=sorted(patched), log=log_path.name)
    (output / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(f'PASS vanilla Minecraft {VERSION}: {len(patched)} hooks and local codec; {log_path}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java', default=JAVA, type=Path)
    actions = parser.add_subparsers(dest='action', required=True)
    actions.add_parser('stage')
    probe = actions.add_parser('test')
    probe.add_argument('--agent', type=Path)
    probe.add_argument('--output', type=Path, help='fresh isolated instance and evidence directory')
    vanilla = actions.add_parser('test-vanilla', help='headless original 1.21.11 regression without any other loader')
    vanilla.add_argument('--agent', type=Path, required=True)
    vanilla.add_argument('--output', type=Path, required=True)
    launch = actions.add_parser('print-launch')
    launch.add_argument('--agent', type=Path, required=True)
    launch.add_argument('--mods', type=Path)
    launch.add_argument('--fabric-mods', type=Path)
    launch.add_argument('--port', type=int, metavar='PORT')
    launch.add_argument('--username', default='AstriumFabric')
    args = parser.parse_args()
    if args.action == 'stage':
        stage()
        return
    java = args.java.resolve(strict=True)
    if args.action == 'test-vanilla':
        test_vanilla(java, args.agent.resolve(strict=True), args.output.resolve())
        return
    if args.action == 'test':
        output = args.output.resolve() if args.output is not None else None
        if output is not None:
            output.mkdir(parents=True, exist_ok=False)
        if args.agent is None:
            args.agent = (output if output is not None else WORK) / 'agent-test.jar'
            build_agent(java, args.agent)
        test(java, args.agent.resolve(strict=True), output)
        return
    if args.port is not None and not 1 <= args.port <= 65535:
        parser.error('--port must be between 1 and 65535')
    game = WORK / 'instances/production-fabric-play'
    fabric_mods = args.fabric_mods.resolve(strict=True) if args.fabric_mods else game / 'fabric-mods'
    fabric_mods.mkdir(parents=True, exist_ok=True)
    game.mkdir(parents=True, exist_ok=True)
    mods = args.mods.resolve(strict=True) if args.mods else None
    argv = launch_command(java, args.agent.resolve(strict=True), fabric_classpath(), game, probe=False,
                          mods=mods, fabric_mods=fabric_mods, port=args.port, username=args.username)
    print(json.dumps({'cwd': str(game), 'argv': argv}, indent=2))


if __name__ == '__main__':
    main()
