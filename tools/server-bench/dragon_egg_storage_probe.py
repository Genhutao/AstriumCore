#!/usr/bin/env python3
"""Exercise End egg recovery in a real MSVC bridge, without a JVM or a live map.

python tools/server-bench/dragon_egg_storage_probe.py --dll .../mcchajian_bridge.dll
"""
import argparse
import ctypes as ct
import json
import os
from pathlib import Path
import tempfile

from biome_storage_probe import write_palette_fixture
from worldgen_probe import Bridge, DEFAULT_DLL, ROOT, Checks


def register(lib, symbol, result, *inputs):
    fn = getattr(lib, symbol)
    fn.restype, fn.argtypes = result, inputs
    return fn


def run(bridge, base, checks):
    lib = bridge.lib
    i, u, p, q = ct.c_int, ct.c_uint32, ct.c_void_p, ct.c_uint64
    # No testing ABI in the product. These two no-argument, void namespace
    # functions use the exports that the MSVC build already provides.
    tick = register(lib, '?tick@dragon_egg@mc@@YAXXZ', None)
    reset = register(lib, '?reset@dragon_egg@mc@@YAXXZ', None)
    save = register(lib, 'mc_world_save_chunk', i, p, ct.c_char_p, i, i, i, p)
    bind = register(lib, 'mc_store_register_dimension', None, i, p)
    set_block = register(lib, 'mc_store_apply_silent', i, p, i, i, i, u)
    ring = register(lib, 'mc_store_cmd_ring', ct.POINTER(q))
    drain = register(lib, 'mc_store_cmd_ring_drain', q, p)
    active_count = register(lib, 'mc_itemdrop_active_count', i)
    active_slots = register(lib, 'mc_itemdrop_active_slots', u, ct.POINTER(i), u)
    drop_at = register(lib, 'mc_itemdrop_view_at', i, i, p)
    despawn = register(lib, 'mc_itemdrop_despawn', i, i)
    register(lib, 'mc_itemdrop_ensure_init', None)()

    def ticks(n):
        for _ in range(n):
            tick()

    def block(name):
        index = lib.mc_reg_find_block(name.encode())
        if index < 0:
            raise RuntimeError(f'Missing block {name}')
        return lib.mc_reg_block_default_state(index)

    def direct_write(store, x, y, z, value):
        # Single test producer in an isolated process. Mirror the Java
        # direct-section write followed by its ordinary notification record.
        pointer = lib.mc_store_section_ptr(store, x >> 4, z >> 4, (y + 64) >> 4)
        words = ring()
        if not pointer or not words or words[2] < 1 or words[3] != words[4]:
            raise RuntimeError('direct write requires a section and an empty ring')
        cell = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15)
        old = pointer[cell]
        pointer[cell] = value
        seq = words[4]
        offset = 8 + 4 * (seq % words[2])
        words[offset] = ((y & 0xffffffff) << 32) | (x & 0xffffffff)
        words[offset + 1] = (value << 32) | (z & 0xffffffff)
        words[offset + 2] = old
        words[offset + 3] = seq
        words[4] = seq + 1
        if drain(store) != 1:
            raise RuntimeError('missed direct write notification')

    egg, stone, torch = block('dragon_egg'), block('stone'), block('torch')
    reset()
    for dim in range(3):
        for lazy in (False, True):
            label = f"egg.dim{dim}.{'lazy' if lazy else 'preload'}"
            with tempfile.TemporaryDirectory(dir=base) as tmp:
                region = Path(tmp) / ('region', 'DIM-1/region', 'DIM1/region')[dim]
                region.mkdir(parents=True)
                cx, cz = -3 + dim, 1 - dim
                points = [(cx*16 + 1, 80, cz*16 + 15), (cx*16 + 2, 90, cz*16 + 2),
                          (cx*16 + 10, 91, cz*16 + 8)]
                write_palette_fixture(region, ['minecraft:the_end'], 1, cx=cx, cz=cz)

                def load(deferred):
                    start_x, start_z = (cx+10, cz+10) if deferred else (cx, cz)
                    store = bridge.new_store(region, start_x, start_z, start_x+1, start_z+1, dimension=dim)
                    bind(dim, store)
                    if deferred and bridge.load_chunk(store, cx, cz)[0] != 0:
                        raise RuntimeError('lazy chunk load failed')
                    return store

                def close():
                    bind(dim, None)
                    bridge.close_stores()

                def persist(store):
                    if save(store, os.fsencode(region), cx, cz, 2, None) != 0:
                        raise RuntimeError('region save failed')

                def put(store, x, y, z, value):
                    if not set_block(store, x, y, z, value):
                        raise RuntimeError(('failed block write', x, y, z, value))

                try:
                    s = load(False)
                    for x, y, z in points:
                        put(s, x, y, z, egg)
                    ticks(7)
                    checks.check(label + '.midair', all(bridge.get(s, x, y, z) == egg for x, y, z in points))
                    persist(s)
                    close()
                    ticks(4)
                    s = load(lazy)
                    checks.check(label + '.restart', all(bridge.get(s, x, y, z) == egg for x, y, z in points))
                    ticks(115)
                    checks.check(label + '.settled', all(bridge.get(s, x, y, z) == 0 and
                                 bridge.get(s, x, 16, z) == egg for x, y, z in points))
                    for x, _, z in points:
                        if bridge.get(s, x, 15, z) != stone:
                            raise RuntimeError('fixture section is not stone')
                        put(s, x, 15, z, 0)
                    ticks(17)
                    checks.check(label + '.section_boundary', all(bridge.get(s, x, 15, z) == egg for x, _, z in points))
                    persist(s)
                    close()
                    s = load(not lazy)
                    ticks(120)
                    checks.check(label + '.exactly_once', all(
                        [h for h in range(-64,320) if bridge.get(s, x,h,z) == egg] == [15]
                        for x, _, z in points))
                    x, _, z = points[0]
                    put(s, x, 14, z, torch)
                    put(s, x, 15, z, 0)
                    put(s, x, 32, z, egg)
                    ticks(100)
                    slots = (i * 4)()
                    view = (ct.c_int32 * 32)()
                    n = active_slots(slots, 4)
                    if n == 1:
                        drop_at(slots[0], ct.byref(view))
                    checks.check(label + '.torch_drop',
                                 n == active_count() == 1 and view[2] == 437 and view[3] == 1
                                 and bridge.get(s, x, 14, z) == torch and not bridge.get(s, x, 32, z),
                                 {'slots': n, 'item': view[2], 'count': view[3]})
                    for slot in slots[:min(n, 4)]:
                        despawn(slot)
                    if dim == 0:
                        x, _, z = points[1]
                        direct_write(s, x, 14, z, 0)
                        ticks(17)
                        checks.check(label + '.java_direct_support',
                                     bridge.get(s, x, 14, z) == egg and not bridge.get(s, x, 15, z))
                        # A different column, with the gap present first.
                        x += 3
                        put(s, x, 13, z, 0)
                        direct_write(s, x, 14, z, egg)
                        ticks(17)
                        checks.check(label + '.java_direct_egg',
                                     bridge.get(s, x, 13, z) == egg and not bridge.get(s, x, 14, z))
                finally:
                    close()
    reset()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dll', type=Path, default=DEFAULT_DLL)
    parser.add_argument('--out', type=Path, default=ROOT / 'build' / 'dragon-egg-storage')
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    checks = Checks()
    run(Bridge(args.dll), args.out, checks)
    (args.out / 'checks.json').write_text(json.dumps(checks.rows, indent=2), encoding='utf-8')
    print(f'[egg-storage] {len(checks.rows)-checks.failures}/{len(checks.rows)} passed')
    return int(checks.failures != 0)


if __name__ == '__main__':
    raise SystemExit(main())
