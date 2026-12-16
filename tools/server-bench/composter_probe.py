"""Two real PLAY 774 clients, native composter transactions and a clean save/restart."""
import argparse
import ctypes as ct
import itertools
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
import uuid

from brewing_menu_probe import slot
from container_round2_probe import (ROOT, DEFAULT_HOST, configure_ctypes, connect, free_port,
                                    item_id, offline_uuid, read_vi, vi)
from double_chest_probe import block, mode, receive
from functional_probe import Bot, PROTOCOL, pack_block_pos
from persistence_probe import nbt_read, parse_inventory

PIE, SEEDS, BONE = map(item_id, ('PUMPKIN_PIE', 'WHEAT_SEEDS', 'BONE_MEAL'))
MAIN, COMP = (0, -59, 1), (0, -59, 2)
STORED, REPLACED, LOADED = (-2, -59, 1), (2, -59, 1), (2, -59, -1)
TEST_BINS = [(-2, -59, -1), (-1, -59, -2), (1, -59, -2), (0, -59, -2)]
SEQ = itertools.count(1)


def state(lib, name, **props):
    index = lib.mc_reg_find_block(name.encode())
    assert index >= 0
    strings = ct.c_char_p * len(props)
    keys = strings(*(k.encode() for k in props))
    values = strings(*(str(v).encode() for v in props.values()))
    value = lib.mc_reg_state_of(index, keys, values, len(props))
    assert value > 0, (name, props)
    return value


def region_check(lib, region, expected, seed=False):
    store = lib.mc_store_create()
    path = os.fsencode(region)
    try:
        assert store and lib.mc_store_load_region(store, path, -1, -1, 1, 1, None) == 0
        for pos, value in expected.items():
            if seed:
                assert lib.mc_store_get(store, *pos) == 0, pos
                assert lib.mc_store_set(store, *pos, value) and lib.mc_store_commit(store) == 1
            actual = lib.mc_store_get(store, *pos)
            assert actual == value, (pos, actual, value)
        if seed:
            assert lib.mc_world_save_all(store, path, 2, None) == 0
    finally:
        lib.mc_store_destroy(store)


def use(bot, pos, hand=0):
    sequence = next(SEQ)
    bot.send(0x3F, vi(hand) + struct.pack('>Q', pack_block_pos(*pos)) + vi(1) +
             struct.pack('>fff', .5, 1., .5) + bytes(2) + vi(sequence))
    return sequence


def held(bot, start, index, item, count):
    data = receive(bot, start, 0x6A, index)
    expected = (item, count, None) if count else None
    assert slot(data, len(vi(index))) == (expected, len(data)), (bot.name, index, expected, data.hex())


def feed(a, b, pos, levels, current, count, index=0, item=PIE):
    start, seen = len(a.packets), len(b.packets)
    sequence = use(a, pos)
    assert receive(a, start, 4, sequence) == vi(sequence)
    if count is not None:
        held(a, start, index, item, count)
    event = receive(a, start, 0x2D)
    code, where, raised, global_event = struct.unpack('>iQiB', event)
    assert (code, where, global_event) == (1500, pack_block_pos(*pos), 0)
    assert raised in (0, 1) and (raised or (current and item != PIE)), (current, item, raised)
    assert receive(b, seen, 0x2D) == event
    if raised:
        for bot, off in ((a, start), (b, seen)):
            block(bot, off, pos, levels[current + 1])
    return current + raised


def bone(packet):
    pid, data, _ = packet
    if pid == 0x61:
        entity, off = read_vi(data)
        if data[off:off + 2] == bytes([8, 7]):
            stack, off = slot(data, off + 2)
            if stack and stack[0] == BONE:
                assert stack == (BONE, 1, None) and data[off:] == b'\xff'
                return entity


def select(bot, index):
    bot.send(0x34, struct.pack('>h', index))


def harvest(a, b, pos, levels):
    # Both players use an empty hand. The second interaction cannot legitimately feed the new bin.
    for bot in (a, b):
        select(bot, 8)
    start, seen = len(a.packets), len(b.packets)
    use(a, pos)
    use(b, pos)
    entities = []
    for bot, off in ((a, start), (b, seen)):
        block(bot, off, pos, levels[0])
        packet = bot.wait_packet(bone, start=off)
        assert packet, (bot.name, pos)
        entities.append(bone(packet))
    assert entities[0] == entities[1], entities
    print(f'PASS two empty-hand claims -> one bone meal entity {entities[0]} seen by both', flush=True)
    return start, seen


def play(a, b, levels, comp, expected):
    a.creative_slot(36, 12, PIE)
    a.creative_slot(38, 32, SEEDS)
    select(a, 0)
    feed(a, b, REPLACED, levels, 6, None)
    start, seen = len(a.packets), len(b.packets)
    a.send(0x28, vi(0) + struct.pack('>Q', pack_block_pos(*REPLACED)) + bytes([1]) + vi(next(SEQ)))
    for bot, off in ((a, start), (b, seen)):
        block(bot, off, REPLACED, 0)
    mode(a, 'survival')
    # One serverbound action barrier: offhand must ACK but not consume or raise. Sneak bypasses
    # compost interaction; pie has no block form, so the ordinary placement fallback is inert.
    start = len(a.packets)
    a.send(0x2A, bytes([32]))
    use(a, MAIN)
    a.send(0x2A, bytes([0]))
    offhand = use(a, MAIN, 1)
    assert receive(a, start, 4, offhand) == vi(offhand)
    assert not any(p[0] in (0x2D, 0x6A) for p in a.packets[start:])
    start, seen = len(a.packets), len(b.packets)
    for level in range(7):
        feed(a, b, MAIN, levels, level, 11 - level)
    print('PASS main hand 0 -> 7: both clients, event 1500, exactly seven pies consumed', flush=True)
    blocked = len(a.packets)
    sequence = use(a, MAIN)
    assert receive(a, blocked, 4, sequence) == vi(sequence)
    block(a, blocked, MAIN, levels[7])
    for bot, off in ((a, start), (b, seen)):
        block(bot, off, MAIN, levels[8])
        block(bot, off, COMP, comp[1])
    assert not any(p[0] in (0x2D, 0x6A) for p in a.packets[blocked:])
    print('PASS 7 accepts no more input; observers see 8 and comparator on', flush=True)
    start, seen = harvest(a, b, MAIN, levels)
    for bot, off in ((a, start), (b, seen)):
        block(bot, off, COMP, comp[0])
    select(a, 0)
    feed(a, b, STORED, levels, 6, 4)
    select(a, 2)
    left = 32
    # Up to 24 independent 30% rolls: do not assume any particular random outcome.
    failed = False
    for pos in TEST_BINS:
        left -= 1
        current = feed(a, b, pos, levels, 0, left, 2, SEEDS)
        assert current == 1
        while current < 7:
            left -= 1
            prev = current
            current = feed(a, b, pos, levels, prev, left, 2, SEEDS)
            if current == prev:
                failed = True
                break
        expected[pos] = levels[8 if current == 7 else current]
        if failed:
            break
    assert failed, 'no failed 30% attempt observed; rerun to collect evidence'
    expected['left'] = left
    for bot, off in ((a, start), (b, seen)):
        block(bot, off, STORED, levels[8])
        assert len({bone(p) for p in bot.packets[off:] if bone(p)}) == 1
    print(f'PASS comparator off; creative, sneak, offhand, seeds first/failed roll ({left} left), stored 8', flush=True)


def restart(a, b, levels, left):
    inv = parse_inventory(receive(a, 0, 0x12, 0))['slots']
    assert (36, PIE, 4) in inv and (38, SEEDS, left) in inv, inv[36:39]
    start, seen = harvest(a, b, STORED, levels)
    select(a, 0)
    feed(a, b, MAIN, levels, 0, 3)
    for bot, off in ((a, start), (b, seen)):
        assert len({bone(p) for p in bot.packets[off:] if bone(p)}) == 1
    print('PASS restart inventory and live 8 -> 0, previously emptied bin accepts one pie', flush=True)


def check_player(out, pies, seeds):
    uid = str(uuid.UUID(bytes=offline_uuid('ProbeA')))
    nbt = nbt_read(out / 'world/playerdata' / f'{uid}.dat')
    inv = {v['Slot']: (v['id'], v['count']) for v in nbt['Inventory']}
    assert inv[0] == ('minecraft:pumpkin_pie', pies) and inv[2] == ('minecraft:wheat_seeds', seeds), inv


def launch(out, phase, seconds, check):
    # Private runtime copy. Do not build Java or write to the developer's classes directory.
    port = free_port()
    classes = os.pathsep.join(str(out / 'java' / name / 'build/classes') for name in ('rt', 'demo'))
    args = [str(out / DEFAULT_HOST.name), '40', '--fast', '--no-probe', '--net-port', str(port),
            '--bind-ip', '127.0.0.1', '--store-attach', str(out / 'world/region'), '--store-area', '4',
            '--hold-seconds', str(seconds), '--classes', classes, '--max-players', '4']
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env.update(ASTRIUM_LITE='0', MCCHAJIAN_OPS_JSON=str(out / 'ops.json'), MCCHAJIAN_COMPOST_TRACE='1')
    with (out / f'host{phase}.log').open('wb') as log:
        proc = subprocess.Popen(args, cwd=out, env=env, stdout=log, stderr=subprocess.STDOUT)
    a = b = None
    try:
        a = connect(port, {})
        b = Bot(port, 2, 'ProbeB', {})
        b.start()
        assert b.ready.wait(6) and not a.error and not b.error, (a.error, b.error)
        check(a, b)
        assert not (a.error or b.error or a.kicked or b.kicked), (a.error, b.error)
        a.close()
        b.close()
        a = b = None
        assert proc.wait(timeout=seconds + 20) == 0, proc.returncode
    finally:
        for bot in (a, b):
            if bot:
                bot.close()
        if proc.poll() is None:
            proc.kill()
            proc.wait()


def prepare(host, fixture, prefix='play-'):
    base = ROOT / 'build/compost-world'
    base.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix=prefix, dir=base))
    print(f'run={out}', flush=True)
    dll = out / 'mcchajian_bridge.dll'
    shutil.copy2(host, out / DEFAULT_HOST.name)
    shutil.copy2(host.with_name(dll.name), dll)
    for project in ('rt', 'demo'):
        folder = Path('java') / project / 'build/classes'
        shutil.copytree(ROOT / folder, out / folder)
    (out / 'tools/codegen').mkdir(parents=True)
    shutil.copy2(ROOT / 'tools/codegen/deps-cp.txt', out / 'tools/codegen')
    for name in ('region', 'level.dat', 'data'):
        src = fixture / name
        if src.exists():
            (shutil.copytree if src.is_dir() else shutil.copy2)(src, out / 'world' / name)
    ops = [dict(uuid=str(uuid.UUID(bytes=offline_uuid(name))), name=name, level=4,
                bypassesPlayerLimit=False) for name in ('ProbeA', 'ProbeB')]
    (out / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
    lib = configure_ctypes(dll)
    return out, lib


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, default=DEFAULT_HOST)
    parser.add_argument('--fixture', type=Path, default=ROOT / 'fixtures/world-20261209')
    parser.add_argument('--seconds', type=int, default=9)
    args = parser.parse_args()
    if not __debug__ or PROTOCOL != 774:
        parser.error('requires enabled assertions and protocol 774')
    out, lib = prepare(args.host, args.fixture)
    levels = [state(lib, 'composter', level=i) for i in range(9)]
    assert levels == list(range(levels[0], levels[0] + 9))
    comp = [state(lib, 'comparator', facing='north', mode='compare', powered=p) for p in ('false', 'true')]
    region = out / 'world/region'
    seed = {MAIN: levels[0], COMP: comp[0], STORED: levels[6], REPLACED: levels[6], LOADED: levels[7]}
    seed.update(dict.fromkeys(TEST_BINS, levels[0]))
    region_check(lib, region, seed, seed=True)
    expected = {MAIN: levels[0], COMP: comp[0], STORED: levels[8], REPLACED: 0, LOADED: levels[8]}
    launch(out, 1, args.seconds, lambda a, b: play(a, b, levels, comp, expected))
    left = expected.pop('left')
    trace = (out / 'host1.log').read_text(encoding='utf8', errors='replace')
    for pos in (MAIN, STORED, LOADED):
        coords = ','.join(map(str, pos))
        matches = re.findall(rf'\[compost\] pos={coords} start=(\d+) tick=(\d+) matured=1', trace)
        assert len(matches) == 1 and int(matches[0][1]) - int(matches[0][0]) == 20, (coords, matches)
        print(f'PASS {coords} matured {matches[0][0]} -> {matches[0][1]} (+20 ticks)')
    region_check(lib, region, expected)
    check_player(out, 4, left)
    print('PASS saved region and playerdata; broken level 7 stayed air', flush=True)
    launch(out, 2, args.seconds, lambda a, b: restart(a, b, levels, left))
    expected.update({MAIN: levels[1], STORED: levels[0], COMP: comp[1]})
    region_check(lib, region, expected)
    check_player(out, 3, left)
    print('PASS second save verified; PLAY 774 composter', flush=True)


if __name__ == '__main__':
    main()
