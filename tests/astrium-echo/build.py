#!/usr/bin/env python3
"""Build the isolated Astrium echo fixture and run the official-JAR bindings probe."""
from importlib.util import module_from_spec, spec_from_file_location
import hashlib
import json
import os
from pathlib import Path
import subprocess
import zipfile

SOURCE = Path(__file__).resolve().parent
ROOT = SOURCE.parents[1]
OUTPUT = ROOT / 'build/tmp/astriumclient/echo'
CLIENT = ROOT / 'build/tmp/mcclient'


def digest(path, algorithm='sha256'):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, algorithm).hexdigest()


def make_jar(classes, descriptor, jar):
    jar.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(jar, 'w', zipfile.ZIP_DEFLATED) as output:
        for path in sorted(classes.rglob('*.class')):
            output.write(path, path.relative_to(classes).as_posix())
        output.write(SOURCE / descriptor, descriptor)


def compile_java(javac, classes, classpath, *sources):
    classes.mkdir(parents=True, exist_ok=True)
    subprocess.run([javac, '--release', '21', '-proc:none', '-encoding', 'UTF-8', '-cp', classpath,
                    '-d', str(classes), *(str(SOURCE / source) for source in sources)], check=True)


def main():
    java = os.environ.get('ASTRIUM_ECHO_JAVA', 'java')
    javac = os.environ.get('ASTRIUM_ECHO_JAVAC', 'javac')
    asm = ROOT / '_env/apache-maven-3.10.2/lib/asm-9.11.1.jar'
    agent_source = ROOT / 'java/client/build-agent.py'
    spec = spec_from_file_location('build_astrium_agent', agent_source)
    builder = module_from_spec(spec)
    spec.loader.exec_module(builder)
    before = {str(file.relative_to(ROOT)): digest(file) for file in sorted(builder.SOURCE.rglob('*.java'))}
    agent = OUTPUT / 'agent.jar'
    builder.build(asm, agent, javac)
    after = {str(file.relative_to(ROOT)): digest(file) for file in sorted(builder.SOURCE.rglob('*.java'))}
    if before != after:
        raise RuntimeError('Astrium production sources changed during the build. Re-run after those edits settle.')
    classpath_text = (ROOT / 'tools/codegen/deps-cp.txt').read_text(encoding='utf-8').replace('"', '').strip()
    bukkit_cp = os.pathsep.join(str(ROOT / item.strip()) for item in classpath_text.split(';') if item.strip())
    addon_classes = OUTPUT / 'classes/addon'
    compile_java(javac, addon_classes, bukkit_cp, 'EchoBytes.java', 'EchoAddon.java')
    addon = OUTPUT / 'AstriumEchoFixture.jar'
    make_jar(addon_classes, 'plugin.yml', addon)
    mod_classes = OUTPUT / 'classes/mod'
    compile_java(javac, mod_classes, str(agent), 'EchoBytes.java', 'EchoMod.java')
    mod = OUTPUT / 'mods/astrium-echo-fixture.jar'
    make_jar(mod_classes, 'astrium.mod.json', mod)
    offline = OUTPUT / 'classes/offline'
    compile_java(javac, offline, str(agent), 'EchoBytes.java', 'OfflineBindings.java')
    client_jar = CLIENT / 'install/versions/1.21.11/1.21.11.jar'
    client_sha1 = digest(client_jar, 'sha1')
    metadata = json.loads(client_jar.with_suffix('.json').read_text(encoding='utf-8'))
    if client_sha1 != metadata['downloads']['client']['sha1']:
        raise RuntimeError('Official Minecraft 1.21.11 client JAR does not match Mojang metadata')
    (OUTPUT / 'build-proof.json').write_text(json.dumps({
        'client_sha1': client_sha1,
        'source_sha256': before,
        'artifact_sha256': {str(path.relative_to(OUTPUT)): digest(path) for path in (agent, addon, mod)},
    }, indent=2) + '\n', encoding='utf-8')
    client_cp = (CLIENT / 'classpath.txt').read_text(encoding='utf-8').strip()
    cp = os.pathsep.join((str(offline), client_cp))
    with (OUTPUT / 'offline-bindings.log').open('wb') as log:
        result = subprocess.run([java, '-Xverify:all', f'-javaagent:{agent}', '-Dastrium.example=off',
                                 '-cp', cp, 'fixture.echo.OfflineBindings'], cwd=OUTPUT,
                                stdout=log, stderr=subprocess.STDOUT)
    print((OUTPUT / 'offline-bindings.log').read_text(encoding='utf-8', errors='replace'))
    result.check_returncode()


if __name__ == '__main__':
    main()
