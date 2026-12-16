#!/usr/bin/env python3
"""Protocol 774 double chest probe in a private build/chest-pair fixture.

Exercise both pre-existing containers and pairs actually placed through PLAY.
"""
import argparse
from collections import Counter
import ctypes as ct
import itertools
import json
import os
from pathlib import Path
import shutil
import struct
import tempfile
import uuid

from brewing_menu_probe import slot
from command_probe import decode_block_updates
from container_round2_probe import (ROOT, DEFAULT_HOST, click_raw, configure_ctypes, connect,
                                    free_port, item_id, nbt_potion_payload, offline_uuid,
                                    read_vi, start_host, vi)
from functional_probe import Bot, PROTOCOL, pack_block_pos, unpack_block_pos

RIGHT, LEFT = (0, -59, 1), (-1, -59, 1)  # north; crosses chunk and region boundary
PAIRS = [(RIGHT, LEFT, 'north', 'chest'),
         ((1, -59, 2), (2, -59, 2), 'south', 'trapped_chest'),
         ((2, -59, 1), (2, -59, 0), 'east', 'chest'),
         ((3, -59, 0), (3, -59, 1), 'west', 'trapped_chest')]
SINGLES = [('single', 'single', 'north', 'chest'),
           ('left', 'right', 'east', 'chest'),
           ('left', 'right', 'north', 'trapped_chest'),
           ('left', 'left', 'north', 'chest'),
           ('right', 'left', 'north', 'chest')]
# Empty cells above solid ground, independent of the pre-built menu fixtures.
NEW_RIGHT, NEW_LEFT = (0, -59, -2), (-1, -59, -2)
NEW_PAIRS = [(NEW_RIGHT, NEW_LEFT, 'north', 'chest'),
             ((0, -59, 3), (1, -59, 3), 'south', 'trapped_chest'),
             ((2, -59, -1), (2, -59, -2), 'east', 'chest'),
             ((3, -59, -2), (3, -59, -1), 'west', 'trapped_chest')]
EXTRA = (1, -59, -2)
CANCEL, LOADED, ACCEPT = (3, 5, 5), (4, 5, 5), (5, 5, 5)  # DemoPlugin cancels at (3,5,5)
CHEST, TRAPPED = item_id('CHEST'), item_id('TRAPPED_CHEST')
SEQ = itertools.count(1)
STONE, GEM, GOLD, POTION = (item_id(n) for n in ('STONE', 'DIAMOND', 'GOLD_INGOT', 'POTION'))
AWKWARD = POTION, 1, 3
GEMS = GEM, 5, None
INGOTS = GOLD, 3, None
FULL = STONE, 64, None


def state(lib, name, facing, side):
    block = lib.mc_reg_find_block(name.encode())
    assert block >= 0
    strings = ct.c_char_p * 3
    value = lib.mc_reg_state_of(block, strings(b'facing', b'type', b'waterlogged'),
                                strings(facing.encode(), side.encode(), b'false'), 3)
    assert value > 0, (name, facing, side)
    return value


def seed(lib, region):
    store = lib.mc_store_create()
    path = os.fsencode(region)
    assert store and lib.mc_store_load_region(store, path, -1, -1, 1, 1, None) == 0
    placed = set()

    def put(pos, name, facing, side):
        value = state(lib, name, facing, side)
        assert pos not in placed and lib.mc_store_get(store, *pos) == 0, pos
        placed.add(pos)
        assert lib.mc_store_set(store, *pos, value) and lib.mc_store_commit(store) == 1
        assert lib.mc_store_get(store, *pos) == value

    def stack(pos, index, name, count, payload=b''):
        buf = (ct.c_ubyte * len(payload)).from_buffer_copy(payload) if payload else None
        assert lib.mc_container_set_slot_nbt(store, *pos, index, ('minecraft:' + name).encode(),
                                             count, buf, len(payload)) == 0, (pos, index)

    try:
        for right, left, facing, name in PAIRS:
            put(right, name, facing, 'right')
            put(left, name, facing, 'left')
            stack(right, 26, 'diamond', 5)
            stack(left, 26, 'gold_ingot', 3)
        stack(RIGHT, 0, 'stone', 62)
        stack(LEFT, 0, 'stone', 60)
        stack(LEFT, 25, 'potion', 1, nbt_potion_payload('minecraft:awkward'))
        for z, (a, b, facing, name) in enumerate(SINGLES, -2):
            p, q = (-3, -59, z), (-2, -59, z)
            put(p, 'chest', 'north', a)
            put(q, name, facing, b)
            stack(p, 26, 'diamond', 5)
            stack(q, 26, 'gold_ingot', 3)
        put(LOADED, 'chest', 'north', 'single')
        stack(LOADED, 12, 'potion', 1, nbt_potion_payload('minecraft:awkward'))
        stone = lib.mc_reg_block_default_state(lib.mc_reg_find_block(b'stone'))
        for x in (3, 4, 5):
            assert lib.mc_store_set(store, x, 4, 5, stone) and lib.mc_store_commit(store) == 1
        assert lib.mc_world_save_all(store, path, 2, None) == 0
    finally:
        lib.mc_store_destroy(store)


def receive(bot, start, pid, wid=None):
    packet = bot.wait_packet(lambda p: p[0] == pid and (wid is None or read_vi(p[1])[0] == wid),
                             start=start)
    assert packet, (bot.name, hex(pid), wid, bot.pos, bot.error, bot.trace[-10:])
    return packet[1]


def content(bot, start, wid, expected):
    raw = receive(bot, start, 0x12, wid)
    _, off = read_vi(raw)
    revision, off = read_vi(raw, off)
    count, off = read_vi(raw, off)
    assert count == expected, (count, expected)
    items = []
    for _ in range(count + 1):  # includes carried stack
        item, off = slot(raw, off)
        items.append(item)
    assert off == len(raw)
    return revision, items


def total(stacks):
    result = Counter()
    for entry in stacks:
        if entry:
            item, count, patch = entry
            result[item, patch] += count
    return result


class Menu:
    def __init__(self, bot, pos, double=True, trapped=False):
        self.bot = bot
        self.count = 90 if double else 63
        start = len(bot.packets)
        # Encode unsigned so negative x can exercise both sides of x=0.
        bot.send(0x3F, vi(0) + struct.pack('>Q', pack_block_pos(*pos)) + vi(1) +
                 struct.pack('>fff', .5, 1., .5) + bytes(2) + vi(next(SEQ)))
        raw = receive(bot, start, 0x39)
        self.wid, off = read_vi(raw)
        kind, off = read_vi(raw, off)
        key = b'container.chestDouble' if double else b'container.chest'
        assert kind == (5 if double else 2), (pos, kind, raw)
        assert raw[off:] == b'\x0a\x08\x00\x09translate' + struct.pack('>H', len(key)) + key + b'\0'
        self.read(start)
        assert self.items[-1] is None
        expected = next(({r, l} for r, l, _, _ in PAIRS + NEW_PAIRS if pos in (r, l)), {pos}) if double else {pos}
        for block in expected:
            p = bot.wait_packet(lambda packet: packet[0] == 7 and
                                unpack_block_pos(struct.unpack('>Q', packet[1][:8])[0]) == block, start=start)
            assert p and p[1][8:] == bytes((1, 1)) + vi(468 if trapped else 200), (block, p)

    def read(self, start):
        self.rev, self.items = content(self.bot, start, self.wid, self.count)

    def click(self, index, button=0, mode=0, revision=None):
        before = total(self.items)
        start = len(self.bot.packets)
        click_raw(self.bot, self.wid, self.rev if revision is None else revision, index, button, mode)
        self.read(start)
        assert before == total(self.items), (index, before, total(self.items))

    def close(self):
        self.bot.container_close(self.wid)


def block(bot, offset, pos, expected):
    # Open-window prediction corrections can precede an independent player's break.
    packet = bot.wait_packet(lambda p: p[0] in (8, 0x52) and
                             decode_block_updates([p], 0).get(pos) == expected, start=offset)
    assert packet, (bot.name, pos, expected, decode_block_updates(bot.packets, offset), bot.pos, bot.error)


def mode(bot, name):
    start = len(bot.packets)
    bot.command('gamemode ' + name)
    assert bot.wait_text(name.capitalize(), start=start), (bot.name, name, bot.error)


def place(a, b, pos, yaw, expected, neighbor=None, held=None, sneak=False, face=1):
    x, y, z = pos
    hit = (x, y - 1, z) if face == 1 else (x, y, z + 1)  # UP or NORTH
    seq = next(SEQ)
    a.send(0x1F, struct.pack('>ffB', yaw, 0., 1))
    if sneak:
        a.send(0x2A, bytes([32]))
    start, seen = len(a.packets), len(b.packets)
    a.send(0x3F, vi(0) + struct.pack('>Q', pack_block_pos(*hit)) + vi(face) +
           struct.pack('>fff', .5, 1., .5) + bytes(2) + vi(seq))
    if sneak:
        a.send(0x2A, bytes([0]))
    assert receive(a, start, 4, seq) == vi(seq)
    for bot, offset in ((a, start), (b, seen)):
        block(bot, offset, pos, expected)
        if neighbor:
            block(bot, offset, *neighbor)
    if held is not None:
        data = receive(a, start, 0x6A, 0)
        assert slot(data, 1) == (held, len(data)), (pos, data.hex(), held)


def place_pairs(a, b, lib):
    # First put a marker stack into a *single* right chest, then grow it.
    a.creative_slot(36, 4, CHEST)
    a.creative_slot(37, 5, GEM)
    mode(a, 'survival')
    place(a, b, NEW_RIGHT, 0, state(lib, 'chest', 'north', 'single'), held=(CHEST, 3, None))
    m = Menu(a, NEW_RIGHT, False)
    assert m.items[55] == GEMS
    m.click(55, mode=1)
    assert m.items[0] == GEMS and m.items[55] is None, m.items
    m.close()
    observer = Menu(b, NEW_RIGHT, False)
    off = len(b.packets)
    place(a, b, NEW_LEFT, 0, state(lib, 'chest', 'north', 'left'),
          (NEW_RIGHT, state(lib, 'chest', 'north', 'right')), (CHEST, 2, None))
    assert receive(b, off, 0x11, observer.wid) == vi(observer.wid)
    place(a, b, EXTRA, 0, state(lib, 'chest', 'north', 'single'), held=(CHEST, 1, None))
    m = Menu(a, EXTRA, False)
    assert m.items[54] == (CHEST, 1, None)
    m.close()
    m = Menu(a, NEW_LEFT)
    assert m.items[0] == GEMS and m.items.count(GEMS) == 1
    m.close()
    print('PASS survival 4 -> 3 -> 2 -> 1, single window invalidated, NBT retained, no triple')
    mode(a, 'creative')
    for right, left, facing, kind in NEW_PAIRS[1:]:
        trapped = kind == 'trapped_chest'
        item = TRAPPED if trapped else CHEST
        a.creative_slot(36, 3, item)
        yaw = {'south': 180, 'east': 90, 'west': -90}[facing]
        # East uses a sneaking side-click with intentionally conflicting yaw.
        side = facing == 'east'
        first, second = (right, left) if side else (left, right)
        place(a, b, first, yaw, state(lib, kind, facing, 'single'))
        place(a, b, second, 0 if side else yaw, state(lib, kind, facing, 'left' if side else 'right'),
              (first, state(lib, kind, facing, 'right' if side else 'left')), sneak=side, face=2 if side else 1)
        m = Menu(a, second, trapped=trapped)
        assert m.items[81] == (item, 3, None)
        m.close()
    print('PASS PLAY placements N/S/E/W, both orders and materials, shift side-click, creative retained 3')

    # DemoPlugin.onPlace cancels only (3,5,5). Try both sides of the same saved single.
    a.move(4.5, 5., 3.5)
    a.creative_slot(36, 2, CHEST)
    mode(a, 'survival')
    a.send(0x1F, struct.pack('>ffB', 0., 0., 1))
    start, seq = len(a.packets), next(SEQ)
    a.use_item_on(3, 4, 5, 1, seq)
    assert receive(a, start, 4, seq) == vi(seq)
    block(a, start, CANCEL, 0)
    m = Menu(a, LOADED, False)
    assert m.items[12] == AWKWARD and m.items[54] == (CHEST, 2, None)
    m.close()
    place(a, b, ACCEPT, 0, state(lib, 'chest', 'north', 'right'),
          (LOADED, state(lib, 'chest', 'north', 'left')), (CHEST, 1, None))
    m = Menu(a, LOADED)
    assert m.items[39] == AWKWARD and m.items.count(AWKWARD) == 1
    m.close()
    mode(a, 'creative')
    a.creative_slot(36, 0, 0)
    a.move(.5, -59., .5)
    print('PASS cancelled BlockPlaceEvent keeps 2 chests and saved potion, success consumes exactly 1')


def play(a, b):
    for right, left, _, kind in PAIRS:
        for pos in (left, right):
            m = Menu(a, pos, trapped=kind == 'trapped_chest')
            assert (m.items[26], m.items[53]) == (GEMS, INGOTS), (pos, m.items)
            m.close()
    print('PASS both entry points, N/S/E/W, RIGHT then LEFT, 0x39 type 5, 90 slots, both block actions')
    for z, (_, _, _, kind) in enumerate(SINGLES, -2):
        for x, marker in [(-3, GEMS), (-2, INGOTS)]:
            m = Menu(a, (x, -59, z), False, x == -2 and kind == 'trapped_chest')
            assert m.items[26] == marker and sum(bool(v) for v in m.items[:27]) == 1
            m.close()
    print('PASS 10 single windows: single/single, mismatched facing, mixed class, same side, wrong offset')
    a.creative_slot(36, 6, STONE)
    m, observer = Menu(a, LEFT), Menu(b, RIGHT)
    assert m.items[:54] == observer.items[:54]
    assert m.items[81] == (STONE, 6, None) and m.items[52] == AWKWARD
    old = observer.rev
    offset = len(b.packets)
    m.click(81, mode=1)
    assert m.items[0] == m.items[27] == FULL and m.items[81] is None
    observer.read(offset)
    assert observer.rev != old and observer.items[:54] == m.items[:54]
    snapshot = observer.items.copy()
    observer.click(53, revision=old)
    assert observer.items == snapshot
    print('PASS shared window atomic shift 62+60+6 -> 64+64, observer refresh and stale state rejection')
    offset = len(b.packets)
    m.click(52)
    assert m.items[-1] == AWKWARD and m.items[52] is None
    observer.read(offset)
    assert observer.items[52] is None and observer.items[-1] is None
    m.click(25)
    assert m.items[25] == AWKWARD and m.items[-1] is None
    m.click(26, button=1)
    assert m.items[-1] == (GEM, 3, None)
    m.click(28)
    assert m.items[28] == (GEM, 3, None) and m.items[26] == (GEM, 2, None)
    m.click(53, button=8, mode=2)
    assert m.items[89] == INGOTS and m.items[53] is None
    m.click(53, button=8, mode=2)
    assert m.items[53] == INGOTS and m.items[89] is None
    before = m.items.copy()
    m.click(90)
    assert before == m.items
    m.close()
    observer.close()
    print('PASS cross-half potion patch and split, right click, swap 53 <-> 89, invalid 90, conservation')
    return before[:54]


def restart(a, b, expected, lib):
    for right, left, facing, kind in NEW_PAIRS:
        for pos in (right, left):
            m = Menu(a, pos, trapped=kind == 'trapped_chest')
            if right == NEW_RIGHT:
                assert m.items[0] == GEMS and m.items.count(GEMS) == 1
            m.close()
        start, seen = len(a.packets), len(b.packets)
        b.send(0x28, vi(0) + struct.pack('>Q', pack_block_pos(*left)) + bytes([1]) + vi(next(SEQ)))
        for bot, off in ((a, start), (b, seen)):
            block(bot, off, left, 0)
            block(bot, off, right, state(lib, kind, facing, 'single'))
        m = Menu(a, right, False, kind == 'trapped_chest')
        if right == NEW_RIGHT:
            assert m.items[0] == GEMS and m.items.count(GEMS) == 1
        m.close()
    print('PASS restart player-built pairs; two clients see air and single on all four breaks; diamonds preserved')
    m, observer = Menu(a, LEFT), Menu(b, RIGHT)
    assert expected == m.items[:54] == observer.items[:54]
    assert m.items[81] is None
    print('PASS restart: both independent chunk/region halves and NBT match the last committed menu')
    m.click(53)
    assert m.items[-1] == INGOTS
    start_a, start_b = len(a.packets), len(b.packets)
    b.player_action(0, *RIGHT, 1, next(SEQ))
    for menu, offset in ((m, start_a), (observer, start_b)):
        assert receive(menu.bot, offset, 0x11, menu.wid) == vi(menu.wid)
    _, inv = content(a, start_a, 0, 46)
    assert inv[-1] is None and inv.count(INGOTS) == 1
    click_raw(a, m.wid, m.rev, 28)
    single = Menu(a, LEFT, False)
    assert single.items[:27] == expected[27:53] + [None] and single.items[27:].count(INGOTS) == 1
    single.close()
    print('PASS break other half -> 2 x 0x11; cursor returned once, closed-window click inert, survivor 27 + 36')


def launch(out, seconds, phase, check):
    port = free_port()
    classes = ';'.join(str(out / 'java' / name / 'build/classes') for name in ('rt', 'demo'))
    proc = start_host(out / DEFAULT_HOST.name, out, out / 'world', port, seconds,
                      out / 'ops.json', classes, f'host{phase}.log')
    a = b = None
    try:
        a = connect(port, {})
        b = Bot(port, 2, 'ProbeB', {})
        b.start()
        assert b.ready.wait(6) and not a.error and not b.error, (a.error, b.error)
        value = check(a, b)
        assert not (a.error or b.error or a.kicked or b.kicked), (a.error, b.error)
        a.close()
        b.close()
        a = b = None
        assert proc.wait(timeout=seconds + 20) == 0, proc.returncode
        return value
    finally:
        for bot in (a, b):
            if bot:
                bot.close()
        if proc.poll() is None:
            proc.kill()
            proc.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, default=DEFAULT_HOST, help='source for the executable and adjacent DLL')
    parser.add_argument('--fixture', type=Path, default=ROOT / 'fixtures/world-20261209')
    parser.add_argument('--seconds', type=int, default=12)
    args = parser.parse_args()
    if not __debug__ or PROTOCOL != 774:
        parser.error('requires enabled assertions and protocol 774')
    base = ROOT / 'build/chest-pair'
    base.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix='play-', dir=base))
    print(f'run={out}', flush=True)
    dll = out / 'mcchajian_bridge.dll'
    shutil.copy2(args.host, out / DEFAULT_HOST.name)
    shutil.copy2(args.host.with_name(dll.name), dll)
    for project in ('rt', 'demo'):
        folder = Path('java') / project / 'build/classes'
        shutil.copytree(ROOT / folder, out / folder)
    for name in ('region', 'level.dat', 'data'):
        src = args.fixture / name
        if src.exists():
            (shutil.copytree if src.is_dir() else shutil.copy2)(src, out / 'world' / name)
    ops = [dict(uuid=str(uuid.UUID(bytes=offline_uuid(name))), name=name, level=4,
                bypassesPlayerLimit=False) for name in ('ProbeA', 'ProbeB')]
    (out / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
    lib = configure_ctypes(dll)
    region = out / 'world/region'
    seed(lib, region)

    def first(a, b):
        expected = play(a, b)
        place_pairs(a, b, lib)
        return expected

    expected = launch(out, args.seconds, 1, first)
    assert b'[demo] place event=BlockPlaceEvent cancelled=1' in (out / 'host1.log').read_bytes()
    launch(out, args.seconds, 2, lambda a, b: restart(a, b, expected, lib))
    store = lib.mc_store_create()
    try:
        assert store and lib.mc_store_load_region(store, os.fsencode(region), -1, -1, 1, 1, None) == 0
        for right, left, facing, kind in NEW_PAIRS:
            assert lib.mc_store_get(store, *left) == 0
            assert lib.mc_store_get(store, *right) == state(lib, kind, facing, 'single')
        assert lib.mc_store_get(store, *LEFT) == state(lib, 'chest', 'north', 'single')
        assert lib.mc_store_get(store, *CANCEL) == 0
        assert lib.mc_store_get(store, *LOADED) == state(lib, 'chest', 'north', 'left')
        assert lib.mc_store_get(store, *ACCEPT) == state(lib, 'chest', 'north', 'right')
        item, count = ct.create_string_buffer(64), ct.c_int()
        payload, size = (ct.c_ubyte * 512)(), ct.c_int()
        assert lib.mc_container_get_slot_nbt(store, *LOADED, 12, item, len(item), ct.byref(count),
                                             payload, len(payload), ct.byref(size)) == 0
        assert item.value == b'minecraft:potion' and count.value == 1
        assert bytes(payload[:size.value]) == nbt_potion_payload('minecraft:awkward')
        print('PASS reloaded store: five survivors single, both break directions, byte-identical neighbor NBT')
    finally:
        lib.mc_store_destroy(store)
    print('PASS double chest PLAY 774, both isolated hosts exited 0')


if __name__ == '__main__':
    main()
