"""Run the native saved-world test and both offline stock 26.4 packet decoders."""

import argparse
import hashlib
import os
from pathlib import Path
import struct
import sys
import subprocess
import zipfile
import zlib

ROOT = Path(__file__).resolve().parents[2]
VERSIONS = ROOT / 'build/tmp/minecraft-versions'
OUTPUT = VERSIONS / 'world-778-audit/native-verify'
NATIVE = ROOT / 'native'
NET = NATIVE / 'src/net'
BRIDGE = NATIVE / 'src/bridge'
WORLD = VERSIONS / 'official-26-4-gui-04/server/world'
JARS = VERSIONS / 'references/26.4'
JAVA = VERSIONS / 'runtime-25/bin'
SERVER_BUNDLE = '1b7108022d738aa558ae4834cc361f9fc0082f63b9d4962f21b191866e62465d'
SERVER_INNER = '1f599a361965ad5026d7398d4109713217d0507e1b7b13acb8192a0a860279c7'
CLIENT = '14299f656b8cd21c26192296a43617c345479f7223e7e58b5383c90e3c459bb3'
IDS = '0 88 10 9 42'


def run(*args, env=None):
    subprocess.run(args, cwd=OUTPUT, env=env, check=True)


def digest(file):
    with file.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def snapshot(world):
    return {file.relative_to(world): digest(file) for file in world.rglob('*') if file.is_file()}


def verify_pin(file, expected):
    if digest(file) != expected:
        raise ValueError(f'Unexpected pinned JAR hash: {file}')


def java_decoders(frame):
    bundle_path = JARS / 'server.jar'
    client = JARS / 'client.jar'
    verify_pin(bundle_path, SERVER_BUNDLE)
    verify_pin(client, CLIENT)
    with zipfile.ZipFile(bundle_path) as bundle:
        libraries = []
        for name in bundle.namelist():
            if name.startswith('META-INF/libraries/') and name.endswith('.jar'):
                target = OUTPUT / Path(name).name
                target.write_bytes(bundle.read(name))
                libraries.append(target)
        server = OUTPUT / 'server-26.4.jar'
        server.write_bytes(bundle.read('META-INF/versions/26.4/server-26.4.jar'))
    verify_pin(server, SERVER_INNER)
    suffix = '.exe' if os.name == 'nt' else ''
    javac = JAVA / f'javac{suffix}'
    java = JAVA / f'java{suffix}'
    server_classpath = os.pathsep.join(map(str, (OUTPUT, server, *libraries)))
    run(javac, '-cp', server_classpath, '-d', OUTPUT, NATIVE / 'tests/modern778_world_mojang.java')
    for side, jar in (('server', server), ('client', client)):
        classpath = os.pathsep.join(map(str, (OUTPUT, jar, *libraries)))
        ids = OUTPUT / f'{side}-world-ids.txt'
        run(java, '-cp', classpath, 'Modern778WorldMojang', ids)
        if ids.read_text(encoding='ascii').strip() != IDS:
            raise ValueError(f'Unexpected {side} registry IDs in {ids}')
        run(java, '-cp', classpath, 'Modern778WorldMojang', frame, '--decode')


def malformed_region_fixtures(world):
    fixtures = OUTPUT / 'faults'
    fixtures.mkdir(exist_ok=True)
    truncated = bytearray(8192)
    struct.pack_into('>I', truncated, 0, 2 << 8 | 1)
    (fixtures / 'r.0.0.mca').write_bytes(truncated)

    original = (world / 'dimensions/minecraft/overworld/region/r.0.0.mca').read_bytes()
    offset = (struct.unpack_from('>I', original)[0] >> 8) * 4096
    length, compression = struct.unpack_from('>IB', original, offset)
    if compression != 2:
        raise ValueError('Expected an inline zlib source chunk')
    chunk = zlib.decompress(original[offset + 5:offset + 4 + length])
    offset = b'\x03\0\x04xPos'
    light = b'\x01\0\x09isLightOn\x01'
    if chunk.count(offset) != 1 or chunk.count(light) != 1:
        raise ValueError('Missing coordinate or light marker in source chunk')
    chunk = chunk.replace(offset + struct.pack('>i', 0), offset + struct.pack('>i', 32))
    chunk = chunk.replace(light, light[:-1] + b'\0')
    packed = zlib.compress(chunk)
    if len(packed) > 4096 - 5:
        raise ValueError('Negative chunk fixture exceeded one region sector')
    region = bytearray(12288)
    struct.pack_into('>I', region, 0, 2 << 8 | 1)
    struct.pack_into('>IB', region, 8192, len(packed) + 1, 2)
    region[8197:8197 + len(packed)] = packed
    (fixtures / 'r.1.0.mca').write_bytes(region)
    return fixtures


def oversized_region_fixture(world):
    target = OUTPUT / 'oversized'
    target.mkdir(exist_ok=True)
    region = world / 'dimensions/minecraft/overworld/region/r.0.0.mca'
    with region.open('rb') as src:
        location, = struct.unpack('>I', src.read(4))
        src.seek((location >> 8) * 4096)
        sectors = location & 255
        record = src.read(sectors * 4096)
    if not sectors or len(record) != sectors * 4096:
        raise ValueError('Missing source record for oversized region fixture')
    start_sector = 36 * 1024 * 1024 // 4096
    with (target / 'r.0.0.mca').open('wb') as dst:
        dst.write(struct.pack('>I', (start_sector << 8) | sectors))
        dst.seek(start_sector * 4096)
        dst.write(record)
    return target


def native_test(args, frame):
    sources = [NATIVE / 'tests/modern778_world_selftest.cpp', NET / 'modern778_world.cpp', NET / 'modern778_terrain.cpp']
    sources.extend(NET / name for name in ('buffer.cpp', 'packet.cpp', 'varint.cpp'))
    testpath = OUTPUT / 'modern778_world_selftest.exe'
    run(args.cxx, '/nologo', '/std:c++20', '/utf-8', '/W4', '/WX', '/O2', '/EHsc',
        f'/I{NET}', f'/I{BRIDGE}', *sources, args.bridge / 'mcchajian_bridge.lib', f'/Fe:{testpath}')
    env = dict(os.environ)
    env['PATH'] = os.pathsep.join((str(args.bridge), env['PATH']))
    run(testpath, args.world, frame, malformed_region_fixtures(args.world),
        oversized_region_fixture(args.world), *IDS.split(), env=env)


def main():
    global OUTPUT
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--world', type=Path, default=WORLD)
    parser.add_argument('--bridge', type=Path, default=ROOT / 'build/native/msvc-x64-rel')
    parser.add_argument('--cxx', default=os.environ.get('CXX', 'cl'))
    parser.add_argument('--output', type=Path, help='fresh evidence directory, outside the source world')
    args = parser.parse_args()
    args.world = args.world.resolve()
    args.bridge = args.bridge.resolve()
    if args.output is not None:
        OUTPUT = args.output.resolve()
    if OUTPUT.resolve().is_relative_to(args.world):
        parser.error('Verification output must be outside the source world')
    saved = snapshot(args.world)
    frame = OUTPUT / 'spawn-chunk.bin'
    OUTPUT.mkdir(parents=True, exist_ok=args.output is None)
    try:
        native_test(args, frame)
        java_decoders(frame)
    except subprocess.CalledProcessError as error:
        print(f'{Path(error.cmd[0]).name} failed with exit code {error.returncode}', file=sys.stderr)
        raise SystemExit(error.returncode) from None
    finally:
        if snapshot(args.world) != saved:
            raise AssertionError('Saved source bytes changed during verification')
    print(f'All {len(saved)} saved source files remained byte-identical. Native frame SHA-256 {digest(frame)}')


if __name__ == '__main__':
    main()
