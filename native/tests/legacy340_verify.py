"""Build Mojang 1.12.2 wire fixtures offline and run an isolated native comparison.

Run with a C++20 compiler and Java 17+ on PATH. On Windows, use a Visual Studio
Developer Command Prompt with `cl` on PATH, or set CXX to a GCC/Clang executable.
"""

import argparse
import hashlib
import os
from pathlib import Path
import subprocess


ROOT = Path(__file__).resolve().parents[2]
PINNED_JAR = ROOT / 'build/tmp/minecraft-versions/references/1.12.2/server.jar'
PINNED_SHA1 = '886945bfb2b978778c3a0288fd7fab09d315b25f'
OUTPUT = ROOT / 'build/tmp/legacy340-test'


def run(*args):
    subprocess.run(args, cwd=OUTPUT, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, default=PINNED_JAR)
    parser.add_argument('--cxx', default=os.environ.get('CXX', 'cl' if os.name == 'nt' else 'c++'))
    args = parser.parse_args()
    jar = args.jar.resolve(strict=True)
    with jar.open('rb') as source:
        digest = hashlib.file_digest(source, 'sha1').hexdigest()
    if digest != PINNED_SHA1:
        parser.error(f'wrong Mojang 1.12.2 server JAR SHA-1: {digest}')

    OUTPUT.mkdir(parents=True, exist_ok=True)
    tests = ROOT / 'native/tests'
    net = ROOT / 'native/src/net'
    run('javac', '-cp', jar, '-d', OUTPUT, tests / 'legacy340_mojang.java')
    run('java', '-cp', os.pathsep.join(map(str, (OUTPUT, jar))), 'Legacy340Mojang', OUTPUT)

    sources = [tests / 'legacy340_selftest.cpp']
    sources += [net / name for name in ('legacy340.cpp', 'buffer.cpp', 'packet.cpp', 'varint.cpp')]
    exe = OUTPUT / ('legacy340_selftest.exe' if os.name == 'nt' else 'legacy340_selftest')
    if Path(args.cxx).stem.lower() in {'cl', 'clang-cl'}:
        run(args.cxx, '/nologo', '/std:c++20', '/utf-8', '/W4', '/WX', '/O2', '/EHsc',
            f'/I{net}', *sources, f'/Fe:{exe}')
    else:
        run(args.cxx, '-std=c++20', '-Wall', '-Wextra', '-Werror', '-O2', '-I', net,
            *sources, '-o', exe)
    run(exe, OUTPUT)


if __name__ == '__main__':
    main()
