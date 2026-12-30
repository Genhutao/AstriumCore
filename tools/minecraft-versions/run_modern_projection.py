#!/usr/bin/env python3
"""Exercise an optional 26.3 view of a pinned 26.4 natural save, including cross-version creative restarts."""
import argparse
from pathlib import Path
import shutil
import time

import preview_chest
from generate_modern777 import ARTIFACTS, generate
from release_chunks import require
from run_play393_dual import bounded_int, write_json
from run_preview_build import ALICE, BOB, ROUNDS, check_stores, empty_round, exercise_round, place_round, remove_round
from run_preview_navigation import file_hash, listener, snapshot
from run_preview_presence import Room, movement, stage
from run_release_play import free_ports
from test_native_778 import refusal

CASES = {
    'survey': {'00-ScoutNorth': 777, '01-ScoutNorth': 778, '02-ScoutSouth': 778},
    'place': {'00-' + ALICE: 778, '01-' + BOB: 777, '02-' + BOB: 778},
    'remove': {'00-' + ALICE: 777, '01-' + BOB: 778},
    'empty': {'00-' + ALICE: 778, '01-' + BOB: 777},
}
FULL_NBT = {'survey': ['02-ScoutSouth'], 'place': ['01-' + BOB], 'remove': [], 'empty': ['01-' + BOB]}
MAX_WINDOW = {f'chunk.{x}.{z}.bin' for z in range(-7, 8) for x in range(-7, 8)}
WRONG_VERSION = 'This AstriumCore listener requires Minecraft 26.3 or 26.4 (protocol 777 or 778).'


def walk(player):
    require(player.center == (0, 0), 'fixture origin changed')
    for x, z in ((-5, -5), (5, -5), (5, 0), (-5, 0), (-5, 5), (5, 5)):
        while player.center != (x, z):
            cx, cz = player.center
            step = player.aim(cx + max(-1, min(1, x - cx)), cz + max(-1, min(1, z - cz)))
            player.step(step, 'visit every loaded chunk')
    player.jump('spawn', player.spawn)
    require(set(player.chunks) == MAX_WINDOW, 'incomplete 15x15 terrain coverage')


def survey(root, host, row, hold):
    row['roam'] = 5
    port = free_ports()[0]
    with listener(root, host, 778, port, hold, row):
        room = Room(root, port, row)
        room.count(0)
        row['version_refusal'] = refusal(port, 776, WRONG_VERSION)
        with room.connect('ScoutNorth') as older:
            room.count(1)
            with room.connect('ScoutNorth', duplicate=True):
                pass
            room.count(1)
            with room.connect('ScoutSouth') as newer:
                room.count(2)
                for protocol in (777, 778):
                    version = '26.3' if protocol == 777 else '26.4'
                    refusal(port, protocol, f'The {version} preview is full.')
                movement(older, newer)
                for player in (older, newer):
                    walk(player)
                older.wire.roster(True, [newer.name])
                newer.wire.roster(True, [older.name])
                deadline = time.monotonic() + 15
                for player in (older, newer):
                    while not player.wire.keepalives:
                        require(time.monotonic() < deadline, 'no live heartbeat during survey')
                        player.quiet('heartbeat')
                    player.where()
            older.wire.roster(True, [])
            room.count(1)
        room.count(0)


def stage_projection(source, target):
    target.mkdir()
    for filename, expected in ARTIFACTS.items():
        shutil.copyfile(source / filename, target / filename)
        require(file_hash(target / filename) == expected, f'wrong projection input {filename}')


def run(args):
    world = args.modern_world.resolve(strict=True)
    out = args.out.resolve()
    inputs = [world, args.registry, args.oracle]
    if args.registry_777:
        inputs.append(args.registry_777)
    if args.references:
        inputs.append(args.references)
    for path in inputs:
        require(not out.is_relative_to(path.resolve(strict=True)), 'output inside an input directory')
    out.mkdir(parents=True)
    projection = args.registry_777 or out / 'generated-777'
    if not args.registry_777:
        generate(argparse.Namespace(out=projection, java=args.java, references=args.references, registry=args.registry))
    exe = out / 'native' / args.host.name
    exe.parent.mkdir()
    bridge = exe.with_name('mcchajian_bridge.dll')
    shutil.copy2(args.host, exe)
    shutil.copy2(args.host.with_name(bridge.name), bridge)
    before, rounds = snapshot(world), {}
    report = {'schema': 'astrium.modern-projection.v1', 'passed': False,
              'host_sha256': file_hash(exe), 'bridge_sha256': file_hash(bridge),
              'rounds': rounds, 'source_data_version': 5136, 'sample': [2, 2, 2], 'chest': args.chest}
    actions = dict(zip(ROUNDS, (place_round, remove_round, empty_round), strict=True))
    cases = CASES | (preview_chest.CASES if args.chest else {})
    try:
        for name, protocols in cases.items():
            root = out / name
            root.mkdir()
            row = rounds[name] = stage(root, world, args.registry, before, 2)
            stage_projection(projection, root / 'registry-777')
            row.update(protocols=protocols, full_nbt=FULL_NBT.get(name, []), registry_777=str(root / 'registry-777'))
            if name == 'survey':
                survey(root, exe, row, args.hold)
            elif name in preview_chest.CASES:
                exercise_round(root, exe, args, row, preview_chest.ACTIONS[name], out / 'state', preview_chest.ChestRoom)
                preview_chest.check_persistence(out, rounds, report['terrain_fingerprint'])
            else:
                exercise_round(root, exe, args, row, actions[name], out / 'state')
                report['terrain_fingerprint'] = check_stores(out, [n for n in ROUNDS if n in rounds])
            require({case: entry['protocol'] for case, entry in row['sessions'].items()} == protocols,
                    f'unexpected actors in {name}')
            for key in ('chunks', 'chunks_777'):
                require(all(data['sha256'] == rounds['survey'][key][file]['sha256']
                            for file, data in row[key].items()), f'terrain changed across modes at {name}')
            print('PASS', name, len(row['sessions']), 'sessions, unique 777/778 chunks',
                  len(row['chunks_777']), len(row['chunks']), flush=True)
        report['passed'] = True
    except Exception as error:
        report['error'] = f'{type(error).__name__}: {error}'
        raise
    finally:
        report['source_unchanged'] = snapshot(world) == before
        report['passed'] &= report['source_unchanged']
        for name, row in rounds.items():
            root = out / name
            row['copy_unchanged'] = snapshot(root / 'world') == before
            row['projection_unchanged'] = snapshot(root / 'registry-777') == ARTIFACTS
            report['passed'] &= row['copy_unchanged'] and row['projection_unchanged']
        write_json(out / 'result.json', report)
    require(report['passed'], 'world or projection inputs changed')
    if args.java:
        import verify_modern_projection
        return verify_modern_projection.run(argparse.Namespace(
            run=out, out=out / 'verified', java=args.java, references=args.references, archive=True))
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for option in ('host', 'modern-world', 'registry', 'oracle', 'out'):
        parser.add_argument('--' + option, type=Path, required=True)
    parser.add_argument('--registry-777', type=Path, help='reuse the four checked outputs of generate_modern777.py')
    parser.add_argument('--hold', type=bounded_int(20, 240), default=45, help='seconds for each host')
    parser.add_argument('--chest', action='store_true', help='also test shared storage across three more hosts')
    parser.add_argument('--java', type=Path, help='JDK 25 java, also run both official codecs and archive evidence')
    parser.add_argument('--references', type=Path)
    args = parser.parse_args()
    if bool(args.java) != bool(args.references):
        parser.error('--java and --references must be provided together')
    if not args.registry_777 and not args.java:
        parser.error('provide --java with --references to generate 26.3 assets, or specify --registry-777')
    return run(args)


if __name__ == '__main__':
    raise SystemExit(main())
