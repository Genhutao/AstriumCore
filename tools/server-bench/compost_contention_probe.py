"""PLAY 774. Account for every mature bin across two real clients and saved hoppers."""
import argparse
import ctypes as ct
import math
import os
from pathlib import Path
import struct

from composter_probe import (DEFAULT_HOST, PIE, PROTOCOL, ROOT, SEQ, block, bone, feed, launch,
                             pack_block_pos, prepare, read_vi, receive, region_check, select, state,
                             use, vi)

# Three blocks between columns so a redstone block powers exactly one hopper.
BINS = [(x, -58, z) for x in (-2, 1) for z in (-3, -1, 1, 3)]


def below(p):
    return p[0], p[1] - 1, p[2]


def lock(p):
    return p[0] + 1, p[1] - 1, p[2]


def inventory(lib, region, seed=False):
    store = lib.mc_store_create()
    path = os.fsencode(region)
    hoppers = {}
    try:
        assert store and lib.mc_store_load_region(store, path, -1, -1, 1, 1, None) == 0
        for p in BINS:
            h = below(p)
            if seed:
                for at, value in [(p, state(lib, 'composter', level=8)),
                                  (h, state(lib, 'hopper', facing='down', enabled='false')),
                                  (lock(p), state(lib, 'redstone_block'))]:
                    assert lib.mc_store_get(store, *at) == 0, at
                    assert lib.mc_store_set(store, *at, value) and lib.mc_store_commit(store) == 1
                # Sentinel avoids relying on lazy creation of empty BE data in a read-only check.
                assert lib.mc_container_set_slot_nbt(store, *h, 4, b'minecraft:stone', 3, None, 0) == 0
                continue
            assert lib.mc_store_get(store, *p) == state(lib, 'composter', level=0), p
            assert lib.mc_store_get(store, *lock(p)) == 0, p
            assert lib.mc_store_get(store, *h) == state(lib, 'hopper', facing='down', enabled='true'), h
            contents = {}
            for index in range(5):
                name, count = ct.create_string_buffer(64), ct.c_int()
                assert lib.mc_container_get_slot(store, *h, index, name, 64, ct.byref(count)) == 0
                if count.value:
                    contents[index] = (name.value, count.value)
            assert contents.pop(4) == (b'minecraft:stone', 3)
            assert contents in ({}, {0: (b'minecraft:bone_meal', 1)}), (h, contents)
            hoppers[p] = int(bool(contents))
        if seed:
            assert lib.mc_world_save_all(store, path, 2, None) == 0
        return hoppers
    finally:
        lib.mc_store_destroy(store)


def drops(packets):
    ids = {entity for packet in packets if (entity := bone(packet)) is not None}
    result = {}
    for pid, data, _ in packets:
        if pid != 1:
            continue
        entity, off = read_vi(data)
        if entity in ids:
            _, off = read_vi(data, off + 16)
            x, _, z = struct.unpack_from('>ddd', data, off)
            result[entity] = (math.floor(x), -58, math.floor(z))
    assert result.keys() == ids and set(result.values()) <= set(BINS), (result, ids)
    return result


def unlock(bot, pos):
    bot.send(0x28, vi(0) + struct.pack('>Q', pack_block_pos(*lock(pos))) + bytes([1]) + vi(next(SEQ)))


def compete(a, b, zero, observed):
    starts = len(a.packets), len(b.packets)
    for bot in (a, b):
        select(bot, 8)
    for i, p in enumerate(BINS):
        off = len(a.packets), len(b.packets)
        if i == 0:
            # Control 1: let the player harvest with the hopper still locked.
            use(a, p)
            for client, idx in zip((a, b), off):
                assert client.wait_packet(bone, start=idx)
            unlock(b, p)
        elif i == 1:
            # Control 2: delay the claim until the hopper commits.
            unlock(b, p)
            block(a, off[0], p, zero)
        else:
            # Race: remove power and send both claims without waiting for responses.
            unlock(b, p)
        s1, s2 = use(a, p), use(b, p)
        for client, idx, seq in zip((a, b), off, (s1, s2)):
            assert receive(client, idx, 4, seq) == vi(seq)
            block(client, idx, lock(p), 0)
            block(client, idx, p, zero)
    # Use a real 20-tick maturation as a barrier for late entity and block packets.
    a.creative_slot(36, 1, PIE)
    select(a, 0)
    gate = (0, -59, 0)
    gate_start = len(a.packets), len(b.packets)
    feed(a, b, gate, list(range(zero, zero + 9)), 6, None)
    for client, idx in zip((a, b), gate_start):
        block(client, idx, gate, zero + 8)
    seen = [drops(client.packets[idx:]) for client, idx in zip((a, b), starts)]
    assert seen[0] == seen[1], seen
    observed.update(seen[0])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, default=DEFAULT_HOST)
    parser.add_argument('--fixture', type=Path, default=ROOT / 'fixtures/world-20261209')
    args = parser.parse_args()
    if not __debug__ or PROTOCOL != 774:
        parser.error('requires assertions and PLAY 774')
    out, lib = prepare(args.host, args.fixture, 'contention-')
    region = out / 'world/region'
    inventory(lib, region, seed=True)
    region_check(lib, region, {(0, -59, 0): state(lib, 'composter', level=6)}, seed=True)
    zero = state(lib, 'composter', level=0)
    observed = {}
    launch(out, 1, 10, lambda a, b: compete(a, b, zero, observed))
    saved = inventory(lib, region)
    assert saved[BINS[0]] == 0 and saved[BINS[1]] == 1, saved
    for p in BINS:
        assert saved[p] + list(observed.values()).count(p) == 1, (p, saved, observed)
    print(f'PASS {len(BINS)} bins, 2 controls + 6 unbarriered releases, '
          f'both clients saw {len(observed)} drops, {sum(saved.values())} saved in hoppers', flush=True)

    def recheck(a, b):
        for bot in (a, b):
            select(bot, 8)
        starts = len(a.packets), len(b.packets)
        for p in BINS:
            for bot in (a, b):
                start = len(bot.packets)
                seq = use(bot, p)
                assert receive(bot, start, 4, seq) == vi(seq)
                block(bot, start, p, zero)
        for bot, start in zip((a, b), starts):
            assert not drops(bot.packets[start:])

    launch(out, 2, 7, recheck)
    assert inventory(lib, region) == saved
    print('PASS second shutdown preserved exact five-slot contents and all empty bins')


if __name__ == '__main__':
    main()
