"""Check PLAY outbound queues and packet encoding using the vendored miniz."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

NATIVE = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--cxx', default=os.getenv('CXX', 'cl' if os.name == 'nt' else 'c++'))
    parser.add_argument('--cc', default=os.getenv('CC', 'cl' if os.name == 'nt' else 'cc'))
    args = parser.parse_args()
    net = NATIVE / 'src/net'
    zlib = NATIVE / 'third_party/miniz'
    test = NATIVE / 'tests/chunk_compression_selftest.cpp'
    sources = [test, *(net / f'{unit}.cpp' for unit in ('buffer', 'varint', 'compress'))]
    c_files = sorted(zlib.glob('*.c'))
    with tempfile.TemporaryDirectory(prefix='astrium-chunk-cache-') as name:
        folder = Path(name)
        exe = folder / ('chunk-cache.exe' if os.name == 'nt' else 'chunk-cache')

        def run(*command):
            subprocess.run(command, cwd=folder, check=True)

        if Path(args.cxx).stem.lower() in ('cl', 'clang-cl'):
            run(args.cc, '/c', '/nologo', '/O2', '/w', '/utf-8', *c_files)
            run(args.cxx, '/nologo', '/EHsc', '/std:c++20', '/utf-8', '/O2', '/W4', '/WX',
                f'/I{net}', f'/I{zlib}', *sources, *folder.glob('*.obj'), f'/Fe:{exe}')
        else:
            run(args.cc, '-c', '-O2', *c_files)
            run(args.cxx, '-std=c++20', '-O2', '-Wall', '-Wextra', '-Werror', '-pthread',
                '-I', net, '-I', zlib, *sources, *folder.glob('*.o'), '-o', exe)
        run(exe)
        outbox = [NATIVE / 'tests/play_outbox_selftest.cpp', net / 'play_outbox.cpp']
        test_exe = folder / ('outbox.exe' if os.name == 'nt' else 'outbox')
        if Path(args.cxx).stem.lower() in ('cl', 'clang-cl'):
            run(args.cxx, '/nologo', '/EHsc', '/std:c++20', '/utf-8', '/O2', '/W4', '/WX',
                f'/I{net}', *outbox, f'/Fe:{test_exe}')
        else:
            run(args.cxx, '-std=c++20', '-O2', '-Wall', '-Wextra', '-Werror', '-pthread',
                '-I', net, *outbox, '-o', test_exe)
        run(test_exe)


if __name__ == '__main__':
    main()
