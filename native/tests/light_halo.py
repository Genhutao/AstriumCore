"""Offline radius-14 regression and resident-store benchmark.

    python -B native/tests/light_halo.py build/native/msvc-x64-rel/mcchajian_bridge.dll
    python -B native/tests/light_halo.py build/native/msvc-x64-rel/mcchajian_bridge.dll --benchmark-only
"""
import argparse
import ctypes as ct
import os
from pathlib import Path
import statistics
import struct
import tempfile
from time import perf_counter_ns

from sparse_saved_light import configure


def configure_domain(lib):
    p, i, u = ct.c_void_p, ct.c_int, ct.c_uint32
    signatures = {
        'mc_reg_find_block': (i, ct.c_char_p),
        'mc_reg_block_default_state': (u, u),
        'mc_store_apply_silent': (i, p, i, i, i, u),
        'mc_store_load_chunk': (i, p, i, i, p, ct.c_size_t),
        'mc_store_has_chunk': (i, p, i, i),
        'mc_world_dirty_count': (ct.c_uint64,),
        'mc_light_block_at': (i, p, i, i, i),
        'mc_light_sky_at': (i, p, i, i, i),
        'mc_light_domain_create': (p,),
        'mc_light_domain_destroy': (None, p),
        'mc_light_domain_build': (i, p, p, i, i),
        'mc_light_domain_apply_change': (i, p, p, i, i, i, u, u, p),
        'mc_light_domain_export': (i, p, p),
        'mc_light_domain_verify': (i, p, p, p, p, p, p, p, p, p),
    }
    for name, (restype, *args) in signatures.items():
        fn = getattr(lib, name)
        fn.restype, fn.argtypes = restype, args


def write_air_world(directory, lamp=False, corrupt_neighbor=False):
    from sparse_saved_light import named, nbt_string, section

    records = {}
    for z in range(-2, 2):
        for x in range(-2, 2):
            sections = b'\x0a' + bytes(4)
            if lamp and (x, z) == (-1, 0):
                # On-disk source is at (-14,64,0) in the neighboring chunk.
                palette = b''.join(named(8, 'Name', nbt_string(name)) + b'\0'
                                   for name in ('minecraft:air', 'minecraft:glowstone'))
                indices = struct.pack('>iQ', 256, 1 << 8) + bytes(255 * 8)
                states = named(9, 'palette', b'\x0a' + struct.pack('>i', 2) + palette)
                states += named(12, 'data', indices)
                sections = b'\x0a' + struct.pack('>i', 1) + section(4, named(10, 'block_states', states + b'\0'))
            fields = (named(3, 'DataVersion', struct.pack('>i', 4671))
                      + named(3, 'xPos', struct.pack('>i', x))
                      + named(3, 'zPos', struct.pack('>i', z))
                      + named(3, 'yPos', struct.pack('>i', -4))
                      + named(8, 'Status', nbt_string('minecraft:full'))
                      + named(9, 'sections', sections))
            payload = b'\x03' + named(10, '', fields + b'\0')
            if corrupt_neighbor and (x, z) == (1, 0):
                payload = b'\x03\x00'  # Invalid root NBT in an otherwise valid slot.
            record = struct.pack('>I', len(payload)) + payload
            records.setdefault((x >> 5, z >> 5), {})[(z & 31) * 32 + (x & 31)] = record
    for (rx, rz), slots in records.items():
        data = bytearray(8192)
        for idx, value in slots.items():
            struct.pack_into('>I', data, 4 * idx, (len(data) // 4096 << 8) | 1)
            data.extend(value.ljust(4096, b'\0'))
        (directory / f'r.{rx}.{rz}.mca').write_bytes(data)


def state(lib, name):
    idx = lib.mc_reg_find_block(name.encode())
    assert idx >= 0, name
    return lib.mc_reg_block_default_state(idx)


def parity(lib, domain, store):
    sky, block = ct.c_uint64(), ct.c_uint64()
    first = [ct.c_int() for _ in range(5)]
    rc = lib.mc_light_domain_verify(domain, store, ct.byref(sky), ct.byref(block),
                                    *(ct.byref(value) for value in first))
    assert rc == 0, (rc, sky.value, block.value, [v.value for v in first])


def correctness(lib, light, domain, store, path):
    torch, glowstone, stone = (state(lib, name) for name in ('torch', 'glowstone', 'stone'))
    torch_pos = (-13, 64, 0)
    # First load only the target chunk. A dark resident-only result must change
    # after the west neighbor containing the source becomes resident.
    assert lib.mc_store_load_region(store, os.fsencode(path), 0, 0, 1, 1, None) == 0
    assert lib.mc_light_domain_build(domain, store, 0, 0) == 0
    assert lib.mc_light_domain_export(domain, light) == 0
    assert lib.mc_light_block_at(light, 0, 64, 0) == 0
    assert lib.mc_store_load_chunk(store, -1, 0, None, 0) == 0
    assert lib.mc_store_apply_silent(store, *torch_pos, torch) == 1
    # A cached domain cannot apply against a different resident halo.
    assert lib.mc_light_domain_apply_change(domain, store, 5, 64, 5, 0, 0, None) == -2
    assert lib.mc_light_compute(light, store, 0, 0) == 0
    assert [lib.mc_light_block_at(light, x, 64, 0) for x in (0, 1)] == [1, 0]
    assert lib.mc_store_apply_silent(store, *torch_pos, 0) == 1

    assert lib.mc_store_load_region(store, os.fsencode(path), -2, -2, 2, 2, None) == 0
    diagonal = (-24, 64, -22)  # 8 west + 6 north of target (-16,64,-16).
    assert lib.mc_store_apply_silent(store, *diagonal, glowstone) == 1
    assert lib.mc_light_compute(light, store, -1, -1) == 0
    assert [lib.mc_light_block_at(light, x, 64, -16) for x in (-16, -15)] == [1, 0]
    assert lib.mc_store_apply_silent(store, *diagonal, 0) == 1

    # A roof makes the direct-sky column 14 cells to the west the nearest source.
    # Test the minimum world Y as well as under the roof to cover free descent.
    for z in range(-29, -2):
        for x in range(-29, -2):
            assert lib.mc_store_apply_silent(store, x, 319, z, stone) == 1
    assert lib.mc_light_compute(light, store, -1, -1) == 0
    sky = [lib.mc_light_sky_at(light, -16, y, -16) for y in (-64, 318)]
    assert sky == [1, 1], sky
    for z in range(-29, -2):
        for x in range(-29, -2):
            assert lib.mc_store_apply_silent(store, x, 319, z, 0) == 1

    # Top of an all-air column, using nearly all 384 levels for the shadow.
    assert lib.mc_light_domain_build(domain, store, -1, -1) == 0
    for pos, block, restore in (((-16, 319, -16), stone, 0), ((-2, 80, -2), torch, 0)):
        for old, new in ((restore, block), (block, restore)):
            assert lib.mc_store_apply_silent(store, *pos, new) == 1
            assert lib.mc_light_domain_apply_change(domain, store, *pos, old, new, None) == 0
            parity(lib, domain, store)
    print('Cross-edge torch, negative diagonal level 15, residency, and incremental shaft parity passed')


def cold_boundary(lib, light, domain, store, path, corrupt):
    write_air_world(path, lamp=True, corrupt_neighbor=corrupt)
    assert lib.mc_store_load_region(store, os.fsencode(path), 0, 0, 1, 1, None) == 0
    assert lib.mc_store_has_chunk(store, -1, 0) == 0
    saved = {f.name: f.read_bytes() for f in path.glob('*.mca')}
    dirty = lib.mc_world_dirty_count()
    assert lib.mc_light_compute(light, store, 0, 0) == 0
    assert [lib.mc_light_block_at(light, x, 64, 0) for x in (0, 1)] == [1, 0]
    assert lib.mc_store_has_chunk(store, -1, 0) == 0
    assert lib.mc_light_domain_build(domain, store, 0, 0) == 0
    parity(lib, domain, store)
    assert lib.mc_world_dirty_count() == dirty
    assert {f.name: f.read_bytes() for f in path.glob('*.mca')} == saved
    if corrupt:
        assert lib.mc_light_domain_apply_change(domain, store, 5, 64, 5, 0, 0, None) == -2
    else:
        assert lib.mc_light_domain_apply_change(domain, store, 5, 64, 5, 0, 0, None) == 0
        assert lib.mc_store_load_chunk(store, -1, 0, None, 0) == 0
        assert lib.mc_store_apply_silent(store, -14, 64, 0, 0) == 1
        assert lib.mc_light_domain_apply_change(domain, store, 5, 64, 5, 0, 0, None) == -2
        assert lib.mc_light_compute(light, store, 0, 0) == 0
        assert lib.mc_light_block_at(light, 0, 64, 0) == 0


def timing(label, work, runs):
    for _ in range(100):
        work()
    times = []
    for _ in range(runs):
        before = perf_counter_ns()
        work()
        times.append((perf_counter_ns() - before) / 1000)
    values = sorted(times)
    print(f'{label} us p50/p95/p99 = {statistics.median(values):.1f}/'
          f'{values[(len(values) * 95 // 100) - 1]:.1f}/{values[(len(values) * 99 // 100) - 1]:.1f}')


def benchmark(lib, light, domain, store, path, runs, label, x, z, halo=1):
    assert lib.mc_store_load_region(store, os.fsencode(path), x - halo, z - halo,
                                    x + halo + 1, z + halo + 1, None) == 0
    y = 80
    torch, stone = (state(lib, name) for name in ('torch', 'stone'))

    def checked(fn, *args):
        assert fn(*args) == 0

    timing(label + ' full+pack', lambda: checked(lib.mc_light_compute, light, store, x, z), runs)
    timing(label + ' domain build', lambda: checked(lib.mc_light_domain_build, domain, store, x, z), runs)
    timing(label + ' export only', lambda: checked(lib.mc_light_domain_export, domain, light), runs)
    for title, pos, value in (
        ('torch toggle', (x * 16 + 8, y, z * 16 + 8), torch),
        ('top-edge stone toggle', (x * 16, 319, z * 16), stone),
    ):
        cell = 0

        def edit():
            nonlocal cell
            new = value if cell == 0 else 0
            assert lib.mc_store_apply_silent(store, *pos, new) == 1
            checked(lib.mc_light_domain_apply_change, domain, store, *pos, cell, new, None)
            cell = new

        timing(label + ' ' + title, edit, runs)
        if cell != 0:
            edit()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('bridge', type=Path)
    parser.add_argument('--benchmark-only', action='store_true')
    parser.add_argument('--pregen', type=Path)
    parser.add_argument('--runs', type=int, default=1000)
    args = parser.parse_args()
    assert args.runs >= 100
    lib = configure(args.bridge)
    configure_domain(lib)
    store, light, domain = lib.mc_store_create(), lib.mc_light_create(), lib.mc_light_domain_create()
    assert store and light and domain
    try:
        with tempfile.TemporaryDirectory(prefix='light-halo-') as d:
            path = Path(d)
            write_air_world(path)
            if not args.benchmark_only:
                correctness(lib, light, domain, store, path)
            benchmark(lib, light, domain, store, path, args.runs, 'all air', -1, -1)
        if args.pregen:
            benchmark(lib, light, domain, store, args.pregen, args.runs, 'pregen', 0, 0)
            if not args.benchmark_only:
                benchmark(lib, light, domain, store, args.pregen, args.runs, 'pregen cold neighbors',
                          0, 0, halo=0)
        if not args.benchmark_only:
            for corrupt in (False, True):
                with tempfile.TemporaryDirectory(prefix='light-cold-') as d:
                    cold_boundary(lib, light, domain, store, Path(d), corrupt)
            print('Nonresident saved light source, resident precedence, and unreadable-neighbor fallback passed')
    finally:
        lib.mc_light_domain_destroy(domain)
        lib.mc_light_destroy(light)
        lib.mc_store_destroy(store)


if __name__ == '__main__':
    main()
