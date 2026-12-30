#!/usr/bin/env python3
"""Fault-inject a disposable world copy while a direct build room is running."""
import argparse
from contextlib import contextmanager
import hashlib
import json
from pathlib import Path
import shutil
import struct

from preview_transport import archive_evidence
from release_chunks import require
from release_wire import offline_id
from run_legacy_build import CATALOG, INITIAL_ITEMS
from run_legacy_shared import ANCHOR, CAPACITY, FAR, HOST, REMOTE, SharedRun
from run_play393_dual import bounded_int, write_json
from run_preview_build import read_store
from run_preview_navigation import file_hash, listener, snapshot, stored_legacy_chunks
from run_release_play import free_ports

MISMATCH = 'corrupt preview build store or mismatched terrain fingerprint'
INVALID = 'invalid block or inventory in preview build store'
CANONICAL = '99ab229db97d34296ff55aa6423cc4571e7bcd8b893f7b408c71b663b2e815ed'
LATEST = '26.4'


@contextmanager
def replace_slot(world, source, point, value):
    """Only edit a staged regular file. A region location is big-endian sector plus count."""
    x, z = point
    relative = Path('region') / f'r.{x // 32}.{z // 32}.mca'
    path = world / relative
    require(path.resolve(strict=True).is_relative_to(world) and not path.samefile(source / relative) and
            path.stat().st_nlink == 1, 'mutation target is not an independent world copy')
    offset = 4 * ((z % 32) * 32 + x % 32)
    before = file_hash(path)

    def write(address):
        with path.open('r+b') as stream:
            stream.seek(offset)
            require(stream.write(address) == 4, 'partial region location write')

    with path.open('rb') as stream:
        stream.seek(offset)
        saved = stream.read(4)
    require(len(saved) == 4 and saved != bytes(4), 'expected an allocated flat slot')
    try:
        write(struct.pack('>I', value))
        yield
    finally:
        write(saved)
        require(file_hash(path) == before, 'failed to restore staged region')


def settings(root, radius, before, hold, build='state'):
    return {'build_dir': str(root / build), 'port': free_ports()[0], 'capacity': CAPACITY,
            'build_radius': radius, 'compression_threshold': 256, 'mixed': True, 'inventory': True,
            'hold': hold, 'heartbeat': False, 'layouts': json.loads(CATALOG.read_text('utf8')),
            'stored': sorted(before)}


def ended(root, name, row):
    log = root / (name + '.log')
    (root / 'host.log').rename(log)
    row['log_sha256'] = file_hash(log)
    return log.read_text(encoding='utf8', errors='replace')


def deny(root, host, results, name, radius, reason, build='state'):
    row = settings(root, radius, (), 4, build)
    store = root / build / 'preview.dat'
    before = file_hash(store)
    try:
        with listener(root, host, 340, row['port'], row['hold'], row):
            raise AssertionError(f'{name}: refused build unexpectedly started')
    except RuntimeError:
        log = ended(root, name, row)
        require(row['process']['exit_code'] and reason in log and '[legacy] ready ' not in log,
                f'{name}: did not refuse startup for the required reason: {log[-650:]}')
        require(file_hash(store) == before, f'{name}: changed a rejected build store')
        results[name] = {'reason': reason, 'store_sha256': before, **row}


def play(scene, mode):
    if mode == 'running':
        with scene.connect(LATEST, HOST, 'select') as player:
            player.walk(FAR)
            player.store_slot(44, (4, 3))
            player.store_slot(45, (6, 2))
            player.wire.send(player.layout.select, struct.pack('>h', 8))
            player.selection = 8
            player.hand_action(swap=True)
            player.action(True, REMOTE, 4, offhand=True)
            player.walk(player.spawn)
    items = INITIAL_ITEMS.copy()
    items[8], items[36] = (6, 2), (4, 3)
    scene.bars[HOST] = items
    with scene.connect(ANCHOR if mode == 'running' else '1.16.5', HOST, mode) as player:
        player.walk(FAR, reload=(REMOTE, 4))
        if mode == 'reopened':
            player.action(False, REMOTE, 0)
            player.store_slot(45, None)
            player.store_slot(44, None)
        player.walk(player.spawn)
    return items


def check_scene(root, host, source, results, name, hold):
    world = root / 'world'
    row = settings(root, 2, stored_legacy_chunks(world), hold)
    scene = SharedRun(root, row)
    with listener(root, host, 340, row['port'], hold, row):
        if name == 'running':
            with replace_slot(world, source, FAR.center, 0):
                require(FAR.center not in stored_legacy_chunks(world), 'fixture still allocated')
                damaged = snapshot(world)
                items = play(scene, name)
                require(snapshot(world) == damaged, 'host rewrote a staged region')
        else:
            items = play(scene, name)
        scene.count(340, 0)
    ended(root, name, row)
    row['timestamps'] = scene.stamps
    replay = SharedRun(root, row, replay=True)
    require(play(replay, name) == items and replay.records == scene.records, 'wrong transcript replay')
    row['sessions'] = scene.records
    store = root / 'state' / 'preview.dat'
    fingerprint, edits, bars = read_store(store, inventory=True)
    if name == 'running':
        require(edits == {REMOTE: 4} and bars == {offline_id(HOST): items}, 'wrong stored edit or inventory')
    else:
        require(not edits and not bars and store.stat().st_size == 76, 'failed to restore default inventory')
    saved = root / (name + '.dat')
    shutil.copyfile(store, saved)
    row.update(fingerprint=fingerprint, store_sha256=file_hash(saved))
    results[name] = row
    return scene.files


def run(args):
    source, root = args.world.resolve(strict=True), args.out.resolve()
    require(not root.is_relative_to(source), 'never write under the input world')
    root.mkdir(parents=True)
    host = root / 'native' / args.host.name
    host.parent.mkdir()
    bridge = host.with_name('mcchajian_bridge.dll')
    shutil.copy2(args.host, host)
    shutil.copy2(args.host.with_name(bridge.name), bridge)
    world = root / 'world'
    before = snapshot(source)
    shutil.copytree(source, world)
    require(snapshot(world) == before, 'staging changed the flat world')
    results = {}
    summary = {'schema': 'astrium.legacy-frozen.v1', 'passed': False, 'checks': results, 'world': before,
               'host_sha256': file_hash(host), 'bridge_sha256': file_hash(bridge)}
    try:
        row = settings(root, 1, (), 3, 'classic')
        with listener(root, host, 340, row['port'], row['hold'], row):
            require(read_store(root / 'classic' / 'preview.dat') == (CANONICAL, {}, {}),
                    'existing hotbar-only build identity changed')
        ended(root, 'classic', row)
        results['classic'] = {'fingerprint': CANONICAL, **row}
        recordings = check_scene(root, host, source, results, 'running', args.hold)
        with replace_slot(world, source, FAR.center, 0):
            deny(root, host, results, 'missing', 2, MISMATCH)
        with replace_slot(world, source, FAR.center, 0xffffff01):
            deny(root, host, results, 'invalid', 2, 'Cannot freeze build chunk (-4, -3)')
        deny(root, host, results, 'narrow', 1, MISMATCH)
        deny(root, host, results, 'wide', 3, MISMATCH)
        # Checksum-valid data with the extended flag but no extended slots.
        isolated = root / 'bad'
        isolated.mkdir()
        prefix = (root / 'running.dat').read_bytes()[:40] + b'\0\0\x80\0'
        (isolated / 'preview.dat').write_bytes(prefix + hashlib.sha256(prefix).digest())
        deny(root, host, results, 'empty_extra', 2, INVALID, 'bad')
        recordings.extend(check_scene(root, host, source, results, 'reopened', args.hold))
        require(results['running']['fingerprint'] == results['reopened']['fingerprint'],
                'same terrain changed identity on restart')
        require(snapshot(world) == before and snapshot(source) == before, 'world changed')
        summary['passed'] = True
    except Exception as error:
        summary['error'] = f'{type(error).__name__}: {error}'
        raise
    finally:
        write_json(root / 'summary.json', summary)
    if args.archive:
        paths = [root / 'summary.json', root / 'running.dat', root / 'reopened.dat',
                 root / 'bad/preview.dat', root / 'classic/preview.dat', *recordings]
        paths.extend(root / (key + '.log') for key in results)
        digest = archive_evidence(root, paths, root / 'evidence.zip')
        print('Evidence SHA-256', digest)
    print('PASS frozen room: live slot removal, selected-hand save, five rejections and restart recovery')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--world', type=Path, required=True, help='pinned stock 1.12.2 flat save')
    parser.add_argument('--out', type=Path, required=True, help='fresh working directory outside the save')
    parser.add_argument('--hold', type=bounded_int(5, 120), default=10)
    parser.add_argument('--archive', action='store_true')
    run(parser.parse_args())
