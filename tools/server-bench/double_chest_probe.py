#!/usr/bin/env python3
"""Protocol 774 double chest probe. Only a new directory below build/chests8 is writable.

Seed actual block states and per-position NBT in a private fixture before the host
starts. All opens, edits, synchronization and removal go through real PLAY packets.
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
        expected = next(({r, l} for r, l, _, _ in PAIRS if pos in (r, l)), {pos}) if double else {pos}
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


def restart(a, b, expected):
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
    base = ROOT / 'build/chests8'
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
    seed(configure_ctypes(dll), out / 'world/region')
    expected = launch(out, args.seconds, 1, play)
    launch(out, args.seconds, 2, lambda a, b: restart(a, b, expected))
    print('PASS double chest PLAY 774, both isolated hosts exited 0')


if __name__ == '__main__':
    main()
