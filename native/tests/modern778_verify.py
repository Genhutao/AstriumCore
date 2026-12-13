"""Build and run the isolated protocol 778 selftest. No JARs are needed by default.

On Windows, use a Visual Studio Developer Command Prompt or set CXX to a
GCC/Clang executable. Pass --mojang to also regenerate and check the pinned
fixture against both original 26.4 JARs and the repository's Java 25 runtime.
"""

import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import zipfile


ROOT = Path(__file__).resolve().parents[2]
VERSIONS = ROOT / 'build/tmp/minecraft-versions'
OUTPUT = ROOT / 'build/tmp/modern778-verify'
TESTS = ROOT / 'native/tests'
NET = ROOT / 'native/src/net'
FIXTURE = TESTS / 'modern778_login.hex'
CLIENT = VERSIONS / 'references/26.4/client.jar'
SERVER = VERSIONS / 'references/26.4/server.jar'
SERVER_ENTRY = 'META-INF/versions/26.4/server-26.4.jar'


def run(*args):
    subprocess.run(args, cwd=OUTPUT, check=True)


def verify_hash(path, algorithm, expected):
    with path.open('rb') as stream:
        actual = hashlib.file_digest(stream, algorithm).hexdigest()
    if actual != expected:
        raise RuntimeError(f'unexpected {algorithm} for {path}: {actual}')


def generate_mojang(fixtures_only):
    verify_hash(CLIENT, 'sha1', '4c2bf9e253762186ec9d85a4583ace96caa2a82e')
    verify_hash(SERVER, 'sha1', '61082a6d523bb729ae1e775a0c3c74bdee576c27')
    with zipfile.ZipFile(SERVER) as bundle:
        libraries = []
        for name in bundle.namelist():
            if name.startswith('META-INF/libraries/') and name.endswith('.jar'):
                target = OUTPUT / Path(name).name
                target.write_bytes(bundle.read(name))
                libraries.append(target)
        server_jar = OUTPUT / 'server-26.4.jar'
        server_jar.write_bytes(bundle.read(SERVER_ENTRY))
    verify_hash(server_jar, 'sha256', '1f599a361965ad5026d7398d4109713217d0507e1b7b13acb8192a0a860279c7')

    tools = VERSIONS / 'runtime-25/bin'
    extension = '.exe' if os.name == 'nt' else ''
    classpath = os.pathsep.join(map(str, (OUTPUT, server_jar, *libraries)))
    run(tools / ('javac' + extension), '-cp', classpath, '-d', OUTPUT, TESTS / 'modern778_mojang.java')
    generated = []
    for side, jar in (('server', server_jar), ('client', CLIENT)):
        path = OUTPUT / f'{side}-login.hex'
        classpath = os.pathsep.join(map(str, (OUTPUT, jar, *libraries)))
        run(tools / ('java' + extension), '-cp', classpath, 'Modern778Mojang', path)
        generated.append(path.read_text(encoding='ascii'))
    if generated[0] != generated[1]:
        raise RuntimeError('the original client and server LOGIN codecs differ')
    if fixtures_only:
        print(f'Client and server fixtures agree: {OUTPUT / "server-login.hex"}')
        return
    if FIXTURE.read_text(encoding='ascii') != generated[0]:
        raise RuntimeError('the pinned LOGIN fixture differs from the original JAR codecs')
    print('Client and server LOGIN fixtures match the pinned bytes', flush=True)


def native_test(cxx):
    sources = [TESTS / 'modern778_selftest.cpp']
    sources += [NET / name for name in ('modern778.cpp', 'buffer.cpp', 'packet.cpp', 'varint.cpp')]
    exe = OUTPUT / ('modern778_selftest.exe' if os.name == 'nt' else 'modern778_selftest')
    if Path(cxx).stem.lower() in {'cl', 'clang-cl'}:
        run(cxx, '/nologo', '/std:c++20', '/utf-8', '/W4', '/WX', '/O2', '/EHsc',
            f'/I{NET}', *sources, f'/Fe:{exe}')
    else:
        run(cxx, '-std=c++20', '-Wall', '-Wextra', '-Werror', '-O2', '-I', NET,
            *sources, '-o', exe)
    run(exe, FIXTURE)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mojang', action='store_true', help='compare both JAR codecs with the fixture')
    parser.add_argument('--generate', action='store_true', help='generate both JAR outputs in scratch')
    parser.add_argument('--cxx', default=os.environ.get('CXX', 'cl' if os.name == 'nt' else 'c++'))
    args = parser.parse_args()
    OUTPUT.mkdir(parents=True, exist_ok=True)
    if args.mojang or args.generate:
        generate_mojang(args.generate)
    if not args.generate:
        native_test(args.cxx)


if __name__ == '__main__':
    main()
