#!/usr/bin/env python3
"""Verify agent packaging and real premain on the two supported JVM endpoints."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[2]
FIXTURE = Path(__file__).with_name('PackageSmoke.java')
CLIENT_SHA1 = {'1.12.2': '0f275bc1547d01fa5f56ba34bdc87d981ee12daf',
               '26.4': '4c2bf9e253762186ec9d85a4583ace96caa2a82e'}


def digest(path, algorithm='sha256'):
    with path.open('rb') as file:
        return hashlib.file_digest(file, algorithm).hexdigest()


def members(path, *, relocated=False):
    with zipfile.ZipFile(path) as jar:
        entries = [entry for entry in jar.infolist() if not entry.is_dir()]
        values = {entry.filename: hashlib.sha256(jar.read(entry)).hexdigest() for entry in entries}
        if len(values) != len(entries):
            raise ValueError(f'duplicate files in {path}')
        if relocated:
            for entry in entries:
                if entry.filename.endswith('.class'):
                    header = jar.read(entry)[:8]
                    if header[:4] != b'\xca\xfe\xba\xbe' or int.from_bytes(header[6:8], 'big') > 52:
                        raise ValueError(f'agent contains a class unavailable on Java 8: {entry.filename}')
            manifest = jar.read('META-INF/MANIFEST.MF').decode('ascii').splitlines()
            if ('Premain-Class: astrium.AstriumAgent' not in manifest or
                    'Can-Retransform-Classes: true' not in manifest or
                    'astrium/internal/asm/ClassReader.class' not in values or
                    any(name.startswith('org/objectweb/asm/') for name in values)):
                raise ValueError('expected one standalone premain with private ASM')
    return values


def clean_environment():
    return {key: value for key, value in os.environ.items() if key.upper() not in {
        'CLASSPATH', 'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS',
    }}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--agent', type=Path, required=True)
    parser.add_argument('--compare', type=Path, help='previous build, only read, for content comparison')
    parser.add_argument('--references', type=Path, required=True)
    parser.add_argument('--javac', type=Path, required=True)
    parser.add_argument('--java8', type=Path, required=True)
    parser.add_argument('--java25', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True, help='fresh evidence directory')
    args = parser.parse_args()
    agent = args.agent.resolve(strict=True)
    candidate = members(agent, relocated=True)
    out = args.output.resolve()
    out.mkdir(parents=True)
    classes = out / 'classes'
    classes.mkdir()
    env = clean_environment()
    subprocess.run([str(args.javac.resolve(strict=True)), '--release', '8', '-Xlint:-options', '-encoding', 'UTF-8',
                    '-cp', str(agent), '-d', str(classes), str(FIXTURE)], env=env, cwd=ROOT, check=True, timeout=60)
    report = dict(agent=str(agent), agent_sha256=digest(agent), file_count=len(candidate), runtime_smoke=[])
    if args.compare is not None:
        previous_path = args.compare.resolve(strict=True)
        previous = members(previous_path)
        report['comparison'] = dict(agent=str(previous_path), sha256=digest(previous_path),
                                    files_added=sorted(candidate.keys() - previous.keys()),
                                    files_removed=sorted(previous.keys() - candidate.keys()),
                                    files_changed=sorted(name for name in candidate.keys() & previous.keys()
                                                         if candidate[name] != previous[name]))
    for executable, spec_version, game in ((args.java8, '1.8', '1.12.2'), (args.java25, '25', '26.4')):
        client = (args.references / game / 'client.jar').resolve(strict=True)
        if digest(client, 'sha1') != CLIENT_SHA1[game]:
            raise ValueError(f'official client does not match pin: {client}')
        argv = [str(executable.resolve(strict=True)), '-Xverify:all', '-Djava.awt.headless=true',
                '-Dastrium.example=off', f'-javaagent:{agent}', '-cp', os.pathsep.join(map(str, (classes, client))),
                'coexistence.PackageSmoke', spec_version, game]
        log = out / f'java-{spec_version}.log'
        with log.open('xb') as sink:
            run = subprocess.run(argv, env=env, cwd=out, stdout=sink, stderr=subprocess.STDOUT, timeout=60)
        if run.returncode or 'PASS real premain' not in log.read_text(encoding='utf-8', errors='replace'):
            raise RuntimeError(f'premain smoke failed ({run.returncode}), see {log}')
        report['runtime_smoke'].append(dict(java=spec_version, minecraft=game, client_sha1=CLIENT_SHA1[game],
                                            exit_code=run.returncode, log=log.name))
    if report['agent_sha256'] != digest(agent):
        raise ValueError('agent archive changed while running the smoke tests')
    (out / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(f'PASS agent packaging and real premain on Java 8 / Java 25: {out}')


if __name__ == '__main__':
    main()
