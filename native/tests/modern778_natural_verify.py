"""Verify a native PLAY 778 capture against the closed stock 26.4 noise-world save."""

import argparse
import os
from pathlib import Path
import sys
import tempfile

# Keep imported test helpers from writing outside this task's scratch directory.
sys.dont_write_bytecode = True
from modern778_registry_generate import (  # noqa: E402
    INNER_SHA256, SOURCES, VERSIONS, classpath, extract_classpath, file_digest, run, verify_digest,
)
from modern778_world_verify import SERVER_BUNDLE, snapshot  # noqa: E402

OUTPUT = VERSIONS / 'natural-778-stock-verify'
WORLD = VERSIONS / 'official-26-4-natural-04/server/world'
FRAME_NAMES = {f'chunk.{x}.{z}.bin' for x in range(-2, 3) for z in range(-2, 3)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('frames', type=Path, nargs='?', help='Directory with 25 complete uncompressed chunk frames')
    parser.add_argument('--compile-only', action='store_true', help='Check pinned JARs and compile without reading frames')
    parser.add_argument('--world', type=Path, default=WORLD, help='Closed stock overworld save (never modified)')
    parser.add_argument('--server-jar', type=Path, default=VERSIONS / 'references/26.4/server.jar')
    parser.add_argument('--jdk', type=Path, default=VERSIONS / 'runtime-25')
    args = parser.parse_args()
    if args.compile_only == (args.frames is not None):
        parser.error('provide exactly one of a frame directory or --compile-only')

    region = None
    if args.frames is not None:
        frames, world = args.frames.resolve(), args.world.resolve()
        actual = {path.name for path in frames.glob('chunk.*.*.bin') if path.is_file()}
        if actual != FRAME_NAMES:
            parser.error(f'expected the 25 chunks at -2..2 on each axis; '
                         f'missing={sorted(FRAME_NAMES - actual)}, extra={sorted(actual - FRAME_NAMES)}')
        region = world / 'dimensions/minecraft/overworld/region'
        if not region.is_dir():
            parser.error(f'missing versioned overworld region directory: {region}')
        if OUTPUT.resolve().is_relative_to(world):
            parser.error('scratch directory must be outside the source save')

    server = args.server_jar.resolve()
    verify_digest(file_digest(server, 'sha256'), SERVER_BUNDLE, server)
    suffix = '.exe' if os.name == 'nt' else ''
    java, javac = (args.jdk.resolve() / 'bin' / f'{tool}{suffix}' for tool in ('java', 'javac'))
    OUTPUT.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='run-', dir=OUTPUT) as work_path:
        work = Path(work_path)
        inner, libraries = extract_classpath(server, work)
        classes = work / 'classes'
        cp = classpath(classes, inner, *libraries)
        run(javac, '--release', '25', '-encoding', 'UTF-8', '-cp', cp, '-d', classes,
            SOURCES / 'modern778_natural_mojang.java', work=work)
        print(f'Compiled with Java 25; stock Mojang outer SHA-256 {SERVER_BUNDLE}; '
              f'inner SHA-256 {INNER_SHA256}; all bundled libraries verified.', flush=True)
        if region is not None:
            before = snapshot(world)
            try:
                run(java, '-cp', cp, 'Modern778NaturalMojang', region, frames, work=work)
            finally:
                if snapshot(world) != before:
                    raise AssertionError('Source save changed during verification')
                print(f'All {len(before)} source save files remained byte-identical.', flush=True)


if __name__ == '__main__':
    main()
