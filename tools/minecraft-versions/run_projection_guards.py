#!/usr/bin/env python3
"""Check fail-closed 26.3 terrain admission using disposable copies of the 26.4 fixture."""
import argparse
from pathlib import Path
import shutil
import subprocess
import zlib

from generate_modern777 import ARTIFACTS
from release_chunks import require
from run_modern_projection import WRONG_VERSION, stage_projection
from run_play393_dual import write_json
from run_preview_navigation import file_hash, listener, snapshot, status as projected_status
from run_preview_presence import stage
from run_release_play import free_ports
from test_native_778 import refusal, status
from viaproxy import LOOPBACK

DEFAULT_VERSION = 'This AstriumCore listener requires Minecraft 26.4 (protocol 778).'
UNREPRESENTABLE = '26.3 preview chunk (0,0): cannot represent a block, biome or section in 26.3'
# Only the two known scalar palette forms in DataVersion 5136 are eligible.
VARIANTS = {
    'block': (b'\x08\0\0', b'minecraft:stone', b'minecraft:snow_bricks'),
    'biome': (b'\x09\0\x07palette\x08\0\0\0\x01', b'minecraft:jungle', b'minecraft:ice_caves'),
}


def chunk_zero(path):
    """Read the saved (0,0) chunk only, requiring a disjoint, allocated sector range."""
    with path.open('rb') as f:
        positions = f.read(4096)
        require(len(positions) == 4096, 'truncated region header')
        start = int.from_bytes(positions[:3], 'big')
        count = positions[3]
        require(start >= 2 and count, 'missing (0,0) region allocation')
        for i in range(4, len(positions), 4):
            other = int.from_bytes(positions[i:i+3], 'big')
            size = positions[i+3]
            require(not size or start + count <= other or other + size <= start, 'shared sectors in fixture')
        offset = start * 4096
        f.seek(offset)
        record = f.read(count * 4096)
        require(len(record) == count * 4096, 'truncated region')
        return offset, record


def replace_palette(record, variant):
    size = int.from_bytes(record[:4], 'big')
    require(1 < size <= len(record) - 4 and record[4] == 2, 'need an embedded zlib chunk')
    inflater = zlib.decompressobj()
    original = inflater.decompress(record[5:4+size], 4 << 20)
    require(inflater.eof and not inflater.unused_data and not inflater.unconsumed_tail,
            'oversized or malformed chunk')
    prefix, old, new = VARIANTS[variant]
    needle = prefix + len(old).to_bytes(2, 'big') + old
    target = prefix + len(new).to_bytes(2, 'big') + new
    require(needle in original and new not in original, 'wrong natural fixture')
    modified = original.replace(needle, target, 1)
    compressed = zlib.compress(modified, 9)
    output = (1 + len(compressed)).to_bytes(4, 'big') + b'\2' + compressed
    require(len(output) <= len(record), 'insufficient allocated space in test chunk')
    return output.ljust(len(record), b'\0')


def control(root, exe, name, projection=False):
    row = {'capacity': 1, 'roam': 0}
    if projection:
        row['registry_777'] = str(root / 'registry-777')
    port = free_ports()[0]
    with listener(root, exe, 778, port, 3, row):
        if projection:
            for protocol in (777, 778):
                projected_status(port, protocol, 0, capacity=1)
            row['reason'] = refusal(port, 776, WRONG_VERSION)
        else:
            row['status'] = status(port, 0)
            row['reason'] = refusal(port, 777, DEFAULT_VERSION)
    (root / 'host.log').rename(root / (name + '.log'))
    return row


def reject(root, exe, name, message):
    projection = root / 'registry-777'
    build = (projection if name == 'nested-state' else root) / 'must-not-open'
    alt = ['--modern-preview-26-3', str(projection)]
    base = ['--net-port', str(free_ports()[0]), '--bind-ip', LOOPBACK, '--hold-seconds', '2',
            '--modern-world', str(root / 'world'), '--modern-registry', str(root / 'registry')]
    options = {'missing-base': alt, 'duplicate': base + alt + alt,
               'empty': base + ['--modern-preview-26-3', '']}
    command = [str(exe), *options.get(name, base + alt + ['--modern-preview-sessions', '2',
               '--modern-preview-presence', '--modern-preview-build', str(build)])]
    log = root / (name + '.log')
    with log.open('xb') as output:
        run = subprocess.run(command, cwd=root, stdout=output, stderr=subprocess.STDOUT, timeout=45)
    text = log.read_text('utf8', errors='replace')
    require(run.returncode == 1 and message in text and '[778] ready ' not in text and '[net] listening' not in text,
            f'expected startup refusal at {name}, see {log}')
    require(not build.exists(), f'opened build state on invalid input at {name}')
    return {'reason': message, 'exit_code': run.returncode, 'unopened': True, 'host_args': command[1:]}


def run(args):
    world = args.modern_world.resolve(strict=True)
    root = args.out.resolve()
    for source in (world, args.registry, args.registry_777):
        require(not root.is_relative_to(source.resolve(strict=True)), 'output inside an input directory')
    root.mkdir(parents=True)
    exe = root / 'native' / args.host.name
    exe.parent.mkdir()
    bridge = exe.with_name('mcchajian_bridge.dll')
    shutil.copy2(args.host, exe)
    shutil.copy2(args.host.with_name(bridge.name), bridge)
    before = snapshot(world)
    catalogs = snapshot(args.registry)
    stage(root, world, args.registry, before, 1)
    staged_catalogs = snapshot(root / 'registry')
    projection = root / 'registry-777'
    stage_projection(args.registry_777, projection)
    checks = {}
    report = {'schema': 'astrium.modern-projection-guards.v1', 'passed': False, 'checks': checks,
              'host_sha256': file_hash(exe), 'bridge_sha256': file_hash(bridge), 'world_before': before}
    try:
        checks['default'] = control(root, exe, 'default')
        checks['dual'] = control(root, exe, 'dual', projection=True)
        for name, reason in [('missing-base', 'preview requires --modern-world'),
                             ('duplicate', 'requires one 26.3 registry'),
                             ('empty', 'requires one 26.3 registry'),
                             ('nested-state', 'preview build directory must be empty or dedicated, outside')]:
            checks[name] = reject(root, exe, name, reason)
        for filename in ARTIFACTS:
            if not filename.endswith('.bin'):
                continue
            path = projection / filename
            old = path.read_bytes()
            try:
                path.write_bytes(old[:-1] + bytes((old[-1] ^ 1,)))
                expected = '26.3 projection table' if filename.startswith('projection-') else '26.3 registry bundle'
                checks[path.stem] = reject(root, exe, path.stem, expected + ' SHA-256 mismatch')
                checks[path.stem]['mutated_sha256'] = file_hash(path)
            finally:
                path.write_bytes(old)
        region = root / 'world/dimensions/minecraft/overworld/region/r.0.0.mca'
        offset, original = chunk_zero(region)
        for kind in VARIANTS:
            altered = replace_palette(original, kind)
            try:
                with region.open('r+b') as f:
                    f.seek(offset)
                    f.write(altered)
                # Validate the original 778 view first, so a corrupt fixture cannot
                # pass as a successful test of the older protocol's coverage.
                name = 'native-' + kind
                checks[name] = control(root, exe, name)
                checks[name]['region_sha256'] = file_hash(region)
                checks[kind] = reject(root, exe, kind, UNREPRESENTABLE)
                checks[kind]['substitution'] = [key.decode('ascii') for key in VARIANTS[kind][1:]]
                require(file_hash(region) == checks[name]['region_sha256'], 'failed projection altered the fixture')
            finally:
                with region.open('r+b') as f:
                    f.seek(offset)
                    f.write(original)
        report['passed'] = True
    except Exception as error:
        report['error'] = f'{type(error).__name__}: {error}'
        raise
    finally:
        report['source_unchanged'] = (snapshot(world) == before and snapshot(args.registry) == catalogs
                                      and all(file_hash(args.registry_777 / k) == v for k, v in ARTIFACTS.items()))
        report['copy_restored'] = (snapshot(root / 'world') == before and snapshot(projection) == ARTIFACTS
                                   and snapshot(root / 'registry') == staged_catalogs)
        report['logs'] = {p.name: file_hash(p) for p in sorted(root.glob('*.log'))}
        report['passed'] &= report['source_unchanged'] and report['copy_restored']
        write_json(root / 'result.json', report)
    require(report['passed'], 'input drift during projection checks')
    print('PASS', len(checks), 'startup checks, source unchanged, unsupported projection refused before storage')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('host', 'modern-world', 'registry', 'registry-777', 'out'):
        parser.add_argument('--' + name, type=Path, required=True)
    run(parser.parse_args())


if __name__ == '__main__':
    main()
