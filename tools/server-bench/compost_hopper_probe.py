#!/usr/bin/env python3
"""Probe hopper/composter automation, PLAY events, cooldowns, and restart persistence."""
from __future__ import annotations

import argparse
import ctypes as ct
import os
from pathlib import Path
import re
import shutil
import struct
import tempfile

from composter_probe import (DEFAULT_HOST, PROTOCOL, ROOT, SEQ, block, item_id, launch,
                             pack_block_pos, prepare, receive, select, state, use, vi)
from container_hopper_probe import ItemView

PIE = 'minecraft:pumpkin_pie'       # 100% compost chance
SEEDS = 'minecraft:wheat_seeds'     # 30% compost chance
BONE = 'minecraft:bone_meal'


class Checks:
    def __init__(self):
        self.count = 0
        self.failed = 0

    def check(self, name, ok, detail=''):
        self.count += 1
        if not ok:
            self.failed += 1
        print(f'[compost-hopper] {name:34s} {"PASS" if ok else "FAIL"}  {detail}', flush=True)


def install(lib, store, pos, block_state):
    assert lib.mc_store_set(store, *pos, block_state) == 1, (pos, block_state)
    assert lib.mc_store_commit(store) == 1, pos


def put_slot(lib, store, pos, index, item, count):
    assert lib.mc_container_set_slot(store, *pos, index, item.encode(), count) == 0, (pos, item, count)


def bind_container_api(lib):
    P, I, D = ct.c_void_p, ct.c_int, ct.c_double
    signatures = {
        'mc_container_set_slot': (I, [P, I, I, I, I, ct.c_char_p, I]),
        'mc_itemdrop_ensure_init': (None, []),
        'mc_itemdrop_spawn': (I, [P, D, D, D, I, I]),
        'mc_itemdrop_view_at': (I, [I, ct.POINTER(ItemView)]),
    }
    for name, (result, args) in signatures.items():
        fn = getattr(lib, name)
        fn.restype, fn.argtypes = result, args


def get_slot(lib, store, pos, index=0):
    item = ct.create_string_buffer(96)
    count = ct.c_int(-1)
    rc = lib.mc_container_get_slot(store, *pos, index, item, len(item), ct.byref(count))
    assert rc == 0, (pos, index, rc)
    return item.value.decode(), count.value


def set_rig(lib, store, bin_pos, hopper_pos, compost_state, hopper_state, item, count,
            slot=0):
    install(lib, store, bin_pos, compost_state)
    install(lib, store, hopper_pos, hopper_state)
    put_slot(lib, store, hopper_pos, slot, item, count)


def open_store(lib, region):
    store = lib.mc_store_create()
    assert store
    rc = lib.mc_store_load_region(store, os.fsencode(region), -1, -1, 1, 1, None)
    assert rc == 0, (region, rc)
    return store


def offline_checks(lib, out, ck, states):
    """Drive exact native container ticks against a disposable region copy."""
    scratch = Path(tempfile.mkdtemp(prefix='api-', dir=out))
    region = scratch / 'world' / 'region'
    shutil.copytree(out / 'world' / 'region', region)
    store = open_store(lib, region)
    try:
        levels, hopper_down, hopper_east, hopper_off, redstone = states
        def tick(n=1):
            return sum(lib.mc_container_tick(store) for _ in range(n))

        # A: automatic insertion from above, followed by exactly eight hopper ticks.
        auto_bin, auto_hop = (0, 250, 1), (0, 251, 1)
        set_rig(lib, store, auto_bin, auto_hop, levels[0], hopper_down, PIE, 2)
        tick(1)
        first = (lib.mc_store_get(store, *auto_bin), get_slot(lib, store, auto_hop)[1])
        tick(7)
        held = (lib.mc_store_get(store, *auto_bin), get_slot(lib, store, auto_hop)[1])
        tick(1)
        eighth = (lib.mc_store_get(store, *auto_bin), get_slot(lib, store, auto_hop)[1])
        ck.check('auto_top_8_tick_cooldown',
                 first == (levels[1], 1) and held == (levels[1], 1) and eighth == (levels[2], 0),
                 f't1={first} t8={held} t9={eighth}')

        # B: a horizontally-facing hopper adjacent to a composter has no insertion face.
        side_bin, side_hop = (3, 250, 1), (2, 250, 1)
        set_rig(lib, store, side_bin, side_hop, levels[0], hopper_east, PIE, 2)
        tick(9)
        side = (lib.mc_store_get(store, *side_bin), get_slot(lib, store, side_hop)[1])
        ck.check('side_feed_rejected', side == (levels[0], 2), f'bin/hopper={side}')

        # C: level 7 blocks hopper insertion while the compost is maturing.
        full_bin, full_hop = (6, 250, 1), (6, 251, 1)
        set_rig(lib, store, full_bin, full_hop, levels[7], hopper_down, PIE, 2)
        tick(9)
        full = (lib.mc_store_get(store, *full_bin), get_slot(lib, store, full_hop)[1])
        ck.check('level7_blocks_without_consuming', full == (levels[7], 2), f'bin/hopper={full}')

        # D: a redstone block locks the hopper; removing power resumes the first transfer.
        lock_bin, lock_hop, power = (9, 250, 1), (9, 251, 1), (10, 251, 1)
        set_rig(lib, store, lock_bin, lock_hop, levels[0], hopper_down, PIE, 2)
        install(lib, store, power, redstone)
        tick(9)
        locked = (lib.mc_store_get(store, *lock_bin), get_slot(lib, store, lock_hop)[1],
                  lib.mc_store_get(store, *lock_hop))
        install(lib, store, power, 0)
        tick(1)
        resumed = (lib.mc_store_get(store, *lock_bin), get_slot(lib, store, lock_hop)[1],
                   lib.mc_store_get(store, *lock_hop))
        ck.check('redstone_lock_resume',
                 locked == (levels[0], 2, hopper_off) and resumed == (levels[1], 1, hopper_down),
                 f'locked={locked} resumed={resumed}')

        # E: a hopper below a full composter extracts bone meal; refill the source to
        # observe the same 8-tick transfer cooldown on the output path.
        output_bin, output_hop = (12, 251, 1), (12, 250, 1)
        set_rig(lib, store, output_bin, output_hop, levels[8], hopper_down, BONE, 0)
        tick(1)
        pulled = (lib.mc_store_get(store, *output_bin), get_slot(lib, store, output_hop))
        install(lib, store, output_bin, levels[8])
        tick(7)
        before_due = (lib.mc_store_get(store, *output_bin), get_slot(lib, store, output_hop))
        tick(1)
        due = (lib.mc_store_get(store, *output_bin), get_slot(lib, store, output_hop))
        ck.check('bottom_pull_bone_meal_and_cooldown',
                 pulled == (levels[0], (BONE, 1)) and before_due == (levels[8], (BONE, 1)) and
                 due == (levels[0], (BONE, 2)),
                 f'first={pulled} t8={before_due} t9={due}')
        # A full destination must not remove the virtual output. Opening one space
        # allows exactly one meal to merge, with no item entity as a side effect.
        full, dest = (2, 251, 5), (2, 250, 5)
        set_rig(lib, store, full, dest, levels[8], hopper_down, BONE, 64)
        for i in range(1, 5):
            put_slot(lib, store, dest, i, 'minecraft:stone', 64)
        tick(9)
        unchanged = lib.mc_store_get(store, *full) == levels[8] and get_slot(lib, store, dest) == (BONE, 64)
        put_slot(lib, store, dest, 0, BONE, 63)
        tick(1)
        ck.check('atomic_full_destination', unchanged and lib.mc_store_get(store, *full) == levels[0]
                 and get_slot(lib, store, dest) == (BONE, 64))

        # Both legs may execute in the same tick. The invalid first slot and the
        # chest remainder must survive, and the first low-chance seed always raises 0.
        bin_pos, hop, supply = (5, 249, 5), (5, 250, 5), (5, 251, 5)
        set_rig(lib, store, bin_pos, hop, levels[0], hopper_down, 'minecraft:stone', 7)
        tick(2)
        assert lib.mc_store_get(store, *bin_pos) == levels[0] and get_slot(lib, store, hop)[1] == 7
        put_slot(lib, store, hop, 1, SEEDS, 1)
        install(lib, store, supply, state(lib, 'chest', facing='north', type='single', waterlogged='false'))
        put_slot(lib, store, supply, 0, PIE, 2)
        tick(1)
        ck.check('same_tick_push_pull_and_skip', lib.mc_store_get(store, *bin_pos) == levels[1]
                 and get_slot(lib, store, hop) == ('minecraft:stone', 7)
                 and get_slot(lib, store, hop, 1) == get_slot(lib, store, supply) == (PIE, 1))

        # A non-mature composter still occupies the hopper input. Compare with the
        # same item at the same coordinates after removing the composter.
        lid, collector = (8, 251, 5), (8, 250, 5)
        set_rig(lib, store, lid, collector, levels[4], hopper_down, BONE, 0)
        lib.mc_itemdrop_ensure_init()
        index = lib.mc_itemdrop_spawn(store, 8.5, 251.2, 5.5, item_id('STONE'), 1)
        assert index >= 0
        view = ItemView()
        tick(9)
        blocked = (get_slot(lib, store, collector) == ('', 0)
                   and lib.mc_itemdrop_view_at(index, ct.byref(view)) == 1 and view.count == 1)
        install(lib, store, lid, 0)
        tick(1)
        ck.check('no_suction_through_composter', blocked and get_slot(lib, store, collector) == ('minecraft:stone', 1)
                 and lib.mc_itemdrop_view_at(index, ct.byref(view)) == 0)
    finally:
        lib.mc_store_destroy(store)


BINS = [(x, -59, z) for x in (-2, 1) for z in (-2, 0, 2)]


def above(pos):
    return pos[0], pos[1] + 1, pos[2]


def lock(pos):
    return pos[0] + 1, pos[1] + 1, pos[2]


# A named pie must not turn into a plain stack when seven items are consumed.
# Unnamed compound -> components -> minecraft:custom_name (string) -> end/end.
PIE_TAG = (b'\x0a\x00\x00\x0a\x00\x0acomponents\x08\x00\x15minecraft:custom_name'
           b'\x00\x09Probe pie\x00\x00')


def world(lib, region, states, expected=None):
    levels, down, _, off, power = states
    store = open_store(lib, region)
    try:
        for i, pos in enumerate(BINS):
            hop = above(pos)
            if expected is None:
                for at in (pos, hop, lock(pos)):
                    assert lib.mc_store_get(store, *at) == 0, at
                set_rig(lib, store, pos, hop, levels[int(i > 0)], off, SEEDS if i else PIE, 5 if i else 8)
                if not i:
                    tag = (ct.c_ubyte * len(PIE_TAG)).from_buffer_copy(PIE_TAG)
                    assert lib.mc_container_set_slot_nbt(store, *hop, 0, PIE.encode(), 8, tag, len(tag)) == 0
                install(lib, store, lock(pos), power)
            else:
                if not i:
                    tag = (ct.c_ubyte * 128)()
                    size, count = ct.c_int(), ct.c_int()
                    name = ct.create_string_buffer(64)
                    assert lib.mc_container_get_slot_nbt(store, *hop, 0, name, len(name), ct.byref(count),
                                                         tag, len(tag), ct.byref(size)) == 0
                    assert bytes(tag[:size.value]) == PIE_TAG, bytes(tag[:size.value])
                assert lib.mc_store_get(store, *pos) == levels[expected[pos]], pos
                assert lib.mc_store_get(store, *hop) == down and lib.mc_store_get(store, *lock(pos)) == 0
                assert get_slot(lib, store, hop) == (('', 0) if i else (PIE, 1)), pos
                assert all(get_slot(lib, store, hop, j) == ('', 0) for j in range(1, 5))
        if expected is None:
            assert lib.mc_world_save_all(store, os.fsencode(region), 2, None) == 0
    finally:
        lib.mc_store_destroy(store)


def events(bot):
    bins = {pack_block_pos(*p): p for p in BINS}
    found = {p: [] for p in BINS}
    for pid, data, *_ in bot.packets:
        if pid == 0x2D:
            code, pos, value, distant = struct.unpack('>iQiB', data)
            if code == 1500 and pos in bins:
                assert not distant and value in (0, 1)
                found[bins[pos]].append(value)
    return found


def live(out, lib, ck, states, seconds):
    region = out / 'world/region'
    levels = states[0]
    world(lib, region, states)
    expected = {}

    def first(a, b):
        start = len(a.packets), len(b.packets)
        for pos in reversed(BINS):  # release the guaranteed 7-pie path last
            a.send(0x28, vi(0) + struct.pack('>Q', pack_block_pos(*lock(pos))) + bytes([1]) + vi(next(SEQ)))
        for bot, offset in zip((a, b), start):
            for pos in BINS:
                block(bot, offset, lock(pos), 0)
            for level in range(1, 9):
                block(bot, offset, BINS[0], levels[level])
        attempts = events(a)
        assert attempts == events(b), (attempts, events(b))
        assert attempts[BINS[0]] == [1] * 7, attempts
        expected[BINS[0]] = 8
        for pos in BINS[1:]:
            assert len(attempts[pos]) == 5, attempts
            expected[pos] = 1 + sum(attempts[pos])
        failures = sum(attempts[pos].count(0) for pos in BINS[1:])
        ck.check('1500_both_clients_all_32_attempts', failures > 0, f'failed seeds={failures}/25')

    launch(out, 1, seconds, first)
    trace = (out / 'host1.log').read_text(encoding='utf8', errors='replace')
    coords = ','.join(map(str, BINS[0]))
    times = re.findall(rf'\[compost\] pos={coords} start=(\d+) tick=(\d+) matured=1', trace)
    ck.check('mature_once_after_20_ticks', len(times) == 1 and int(times[0][1]) - int(times[0][0]) == 20, times)
    world(lib, region, states, expected)
    print('PASS saved 7 pies consumed, 1 blocked, all 25 seeds consumed, levels match both clients')

    def second(a, b):
        # Request authoritative corrections on all five non-mature bins.
        for bot in (a, b):
            select(bot, 8)
            for pos in BINS[1:]:
                start = len(bot.packets)
                seq = use(bot, pos)
                assert receive(bot, start, 4, seq) == vi(seq)
                block(bot, start, pos, levels[expected[pos]])
        assert not any(events(a).values()) and not any(events(b).values())

    launch(out, 2, 7, second)
    world(lib, region, states, expected)
    print('PASS restart no replay; 30 slots and six levels match saved world')


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--host', type=Path, default=DEFAULT_HOST)
    ap.add_argument('--fixture', type=Path, default=ROOT / 'fixtures/world-20261209')
    ap.add_argument('--seconds', type=int, default=9, help='minimum first-host lifetime in seconds')
    args = ap.parse_args()
    if not __debug__ or PROTOCOL != 774:
        ap.error('requires enabled assertions and PLAY protocol 774')
    if args.seconds < 8:
        ap.error('--seconds must be at least 8 to observe 20-tick maturation')

    out, lib = prepare(args.host, args.fixture, prefix='hopper-')
    levels = [state(lib, 'composter', level=i) for i in range(9)]
    assert levels == list(range(levels[0], levels[0] + 9))
    hopper_down = state(lib, 'hopper', enabled='true', facing='down')
    hopper_east = state(lib, 'hopper', enabled='true', facing='east')
    hopper_off = state(lib, 'hopper', enabled='false', facing='down')
    redstone = state(lib, 'redstone_block')
    states = (levels, hopper_down, hopper_east, hopper_off, redstone)
    bind_container_api(lib)
    ck = Checks()

    offline_checks(lib, out, ck, states)
    live(out, lib, ck, states, args.seconds)
    print(f'[compost-hopper] RESULT {"PASS" if ck.failed == 0 else "FAIL"} '
          f'({ck.count - ck.failed}/{ck.count} checks passed)')
    print(f'[compost-hopper] scratch={out}')
    return 0 if ck.failed == 0 else 1


if __name__ == '__main__':
    raise SystemExit(main())
