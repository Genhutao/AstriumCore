#!/usr/bin/env python3
"""Build a test-only 1.21.11 mouse isolation agent and verify it without a window."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
SOURCE = HERE / 'ClientMouseIsolationAgent.java'
MAIN = 'astrium.bench.ClientMouseIsolationAgent'
APPLIED = '[play-mouse-isolation] applied Minecraft 1.21.11 gfk.a(D)V'
REFUSED = '[play-mouse-isolation] refused: '
VERIFIED = '[play-mouse-isolation] verified '
CLIENT_SHA1 = 'ba2df812c2d12e0219c489c4cd9a5e1f0760f5bd'
MOUSE_SHA256 = '393fee555cfcdaed1791d8fb346a67fe620ea0c41ca96e56008af18fd83f8d39'
MANIFEST = f'Manifest-Version: 1.0\r\nPremain-Class: {MAIN}\r\n\r\n'


def digest(path, algorithm='sha256'):
    with path.open('rb') as source:
        return hashlib.file_digest(source, algorithm).hexdigest()


def run(cmd, log, timeout=90):
    with log.open('xb') as output:
        result = subprocess.run(cmd, cwd=ROOT, stdout=output, stderr=subprocess.STDOUT,
                                check=False, timeout=timeout)
    if result.returncode:
        raise RuntimeError(f'command exited {result.returncode}; see {log}')
    return log.read_text(encoding='utf-8', errors='replace').splitlines()


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--jdk', type=Path, default=Path('F:/JDK21/jdk-21.0.3+9'))
    cli.add_argument('--install', type=Path, default=ROOT / 'build/tmp/mcclient')
    cli.add_argument('--fixture-agent', type=Path,
                     default=ROOT / 'build/tmp/traffic/status-recovery/agent.jar')
    cli.add_argument('--output', type=Path, required=True, help='new evidence directory')
    args = cli.parse_args()
    install, jdk = args.install.resolve(strict=True), args.jdk.resolve(strict=True)
    fixture = args.fixture_agent.resolve(strict=True)
    client = (install / 'install/versions/1.21.11/1.21.11.jar').resolve(strict=True)
    classpath_file = install / 'classpath.txt'
    classpath = [Path(entry).resolve(strict=True) for entry in
                 classpath_file.read_text(encoding='utf-8').strip().split(os.pathsep) if entry]
    if classpath.count(client) != 1 or not all(p.is_file() for p in classpath):
        raise ValueError('expected the installed official client and libraries in classpath.txt')
    if digest(client, 'sha1') != CLIENT_SHA1:
        raise ValueError('the installed client does not match the Mojang 1.21.11 SHA-1')
    with zipfile.ZipFile(client) as jar:
        if hashlib.sha256(jar.read('gfk.class')).hexdigest() != MOUSE_SHA256:
            raise ValueError('unexpected class bytes in the official client')
    output = args.output.resolve()
    if '=' in str(output) or '=' in str(fixture):
        raise ValueError('javaagent JAR paths may not contain an equals sign')
    output.mkdir(parents=False)
    classes = output / 'classes'
    classes.mkdir()
    binary = '.exe' if os.name == 'nt' else ''
    java, javac = (jdk / 'bin' / (name + binary) for name in ('java', 'javac'))
    compile_argv = [str(javac), '--release', '21', '-encoding', 'UTF-8', '-d', str(classes), str(SOURCE)]
    run(compile_argv, output / 'javac.log')
    agent = output / 'mouse-isolation.jar'
    with zipfile.ZipFile(agent, 'x') as jar:
        def add(name, content):
            info = zipfile.ZipInfo(name, (2000, 1, 1, 0, 0, 0))
            jar.writestr(info, content, compress_type=zipfile.ZIP_DEFLATED)
        add('META-INF/MANIFEST.MF', MANIFEST)
        for item in sorted(classes.rglob('*.class')):
            add(item.relative_to(classes).as_posix(), item.read_bytes())

    base = [str(java), '-Xverify:all', '-Dfile.encoding=UTF-8']
    production_fixture = f'-javaagent:{fixture}'
    load = ['-cp', os.pathsep.join(map(str, [agent, *classpath])), MAIN, str(client)]
    proof = {}
    for label, agents, accept in (
        ('unmodified', [], False),
        ('wrong-archive', [f'-javaagent:{agent}={fixture}'], False),
        ('isolation-only', [f'-javaagent:{agent}={client}'], True),
        ('paired-agents', [f'-javaagent:{agent}={client}', production_fixture], True),
    ):
        argv = [*base, *agents, *load]
        lines = run(argv, output / f'{label}.log')
        applied = [line for line in lines if line == APPLIED]
        refused = [line for line in lines if line.startswith(REFUSED)]
        verified = [line for line in lines if line.startswith(VERIFIED)]
        if (len(applied) != int(accept) or len(refused) != int(label == 'wrong-archive')
                or len(verified) != 1 or MOUSE_SHA256 not in verified[0]):
            raise RuntimeError(f'unexpected JVM verification; see {output / (label + ".log")}')
        proof[label] = dict(applied=applied, refused=refused, verified=verified[0], command=argv)
    summary = dict(passed=True, jdk=str(jdk), official_client=str(client), client_sha1=CLIENT_SHA1,
                   original_gfk_sha256=MOUSE_SHA256, agent=str(agent), agent_sha256=digest(agent),
                   fixture_agent_sha256=digest(fixture), source_sha256=digest(SOURCE),
                   classpath_sha256=digest(classpath_file), compile_command=compile_argv, checks=proof)
    (output / 'result.json').write_text(json.dumps(summary, indent=2) + '\n', encoding='utf-8')
    print(f'PASS pinned mouse isolation and ordinary Astrium fixture agent: {agent}')


if __name__ == '__main__':
    main()
