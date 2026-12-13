#!/usr/bin/env python3
"""Exercise Astrium's own loader with a specified release candidate and no Minecraft window."""

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
FIXTURE_WORD = 'nested-resource-ok'


def jar(output, classes, files):
    with ZipFile(output, 'x') as archive:
        for path in sorted(classes.rglob('*.class')):
            archive.write(path, path.relative_to(classes).as_posix())
        for path, data in files.items():
            archive.writestr(path, data)


def require(condition, detail):
    if not condition:
        raise RuntimeError(detail)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--agent', required=True, type=Path)
    parser.add_argument('--java', required=True, type=Path, help='Java 21 JDK executable, with javac alongside')
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    java, agent = (path.resolve(strict=True) for path in (args.java, args.agent))
    javac = java.with_name('javac' + java.suffix)
    output = args.output.resolve()
    output.mkdir(parents=True)
    env = {key: value for key, value in os.environ.items() if key.upper() not in {
        'CLASSPATH', 'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS',
    }}

    def compile_fixture(name, classpath=()):
        classes = output / name
        sources = sorted((HERE / name).glob('*.java'))
        arguments = [str(javac), '--release', '21', '-encoding', 'UTF-8', '-d', str(classes)]
        if classpath:
            arguments += ['-cp', os.pathsep.join(map(str, classpath))]
        subprocess.run([*arguments, *map(str, sources)], cwd=output, env=env, check=True, timeout=60)
        return classes

    launcher = compile_fixture('launch')
    library = compile_fixture('library')
    library_zip = io.BytesIO()
    jar(library_zip, library, {'astrium-fixture.txt': FIXTURE_WORD})
    provider = compile_fixture('provider', [agent, library])
    consumer = compile_fixture('consumer', [agent, provider])
    mods = output / 'mods'
    missing = output / 'missing-provider'
    mods.mkdir()
    missing.mkdir()
    provider_meta = dict(id='fixture_provider', version='1.0.0', entrypoint='fixtures.provider.Provider',
                         jars=['nested/words.jar'])
    consumer_meta = dict(id='fixture_consumer', version='1.0.0', entrypoint='fixtures.consumer.Consumer',
                         depends={'fixture_provider': '1.0.0'})
    jar(mods / '99-provider.jar', provider, {'astrium.mod.json': json.dumps(provider_meta),
                                             'nested/words.jar': library_zip.getvalue()})
    for directory in (mods, missing):
        jar(directory / '00-consumer.jar', consumer, {'astrium.mod.json': json.dumps(consumer_meta)})

    def launch(case, directory, *flags):
        tmp = output / (case + '-tmp')
        tmp.mkdir()
        argv = [str(java), '-Xverify:all', '-XX:-CreateCoredumpOnCrash', '-Djava.awt.headless=true',
                '-Dastrium.minecraft.version=1.21.11', f'-Djava.io.tmpdir={tmp}',
                f'-Dastrium.mods.dir={directory}', f'-javaagent:{agent}', *flags,
                '-cp', str(launcher), 'SmokeMain']
        result = subprocess.run(argv, cwd=output, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=60)
        log = output / (case + '.log')
        log.write_bytes(result.stdout)
        require(not list(tmp.glob('astrium-mods-*')), f'extracted nested archives leaked: {log}')
        return result.returncode, result.stdout.decode('utf-8', errors='replace')

    code, positive = launch('loaded', mods)
    ordered = ['provider:initialize', 'consumer:initialize', 'smoke:main',
               f'provider:tick={FIXTURE_WORD}', f'consumer:tick={FIXTURE_WORD}', 'smoke:tick-body']
    require(code == 0 and all(positive.count(marker) == 1 for marker in ordered)
            and [positive.index(marker) for marker in ordered] == sorted(positive.index(marker) for marker in ordered),
            f'expected one ordered provider/consumer startup and tick: {output / "loaded.log"}')
    missing_code, rejected = launch('missing', missing)
    require(missing_code != 0 and "missing dependency 'fixture_provider'" in rejected
            and 'consumer:class-init' not in rejected and 'smoke:main' not in rejected, 'missing dependency was not rejected early')
    bad_code, rolled_back = launch('rollback', mods, '-Dfixture.fail.provider=true')
    require(bad_code != 0 and 'fixture provider failed' in rolled_back and 'consumer:initialize' not in rolled_back
            and 'smoke:main' not in rolled_back, 'entrypoint failure did not stop dependent startup')
    with agent.open('rb') as archive:
        sha = hashlib.file_digest(archive, 'sha256').hexdigest()
    report = dict(passed=True, agent_sha256=sha, mode='isolated_test_fixture_no_game', ordered_output=ordered,
                  normal_exit=code, missing_dependency_exit=missing_code, rejected_entrypoint_exit=bad_code,
                  nested_archives_cleaned=True)
    (output / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(f'PASS Astrium loader order, nested resource, tick dispatch, rejection and cleanup: {output}')


if __name__ == '__main__':
    main()
