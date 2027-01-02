#!/usr/bin/env python3
"""Check protocol-limited structure generation, discovery and saved-chunk precedence."""
from __future__ import annotations

import ctypes as ct
import hashlib
import os
from pathlib import Path
import shutil
import tempfile

from biome_storage_probe import block_hash
from paper_probe_host import arguments
from survival_route_probe import SEED, check, result
from worldgen_probe import Bridge, leveldat_seed, patch_leveldat

OPTION = 'MCCHAJIAN_WORLDGEN_STRUCTURE_PROTOCOL'
TARGETS = {8: ('mud_bricks', 'packed_mud'), 9: ('obsidian',), 14: ('end_portal_frame',),
           15: ('trial_spawner', 'vault'), 16: ('sculk', 'reinforced_deepslate')}


def select(protocol):
    if protocol is None:
        os.environ.pop(OPTION, None)
    else:
        os.environ[OPTION] = str(protocol)


def locate(lib, kind, expected):
    x, z = ct.c_int(12345), ct.c_int(-12345)
    dim = 2 if kind == 20 else int(kind == 17)
    status = lib.mc_worldgen_locate_structure(SEED, dim, kind, 32, -16, 256, ct.byref(x), ct.byref(z))
    check(status == (0 if expected else 1), 'locate mismatch', kind, expected, status)
    if not expected:
        check((x.value, z.value) == (12345, -12345), 'failed lookup wrote coordinates')
    return x.value, z.value


def sample(bridge, store, column, source):
    check(bridge.load_chunk(store, *column)[0] == 0, 'unable to load chunk', column)
    lib = bridge.lib
    check(lib.mc_store_chunk_source(store, *column) == source, 'wrong block source', column)
    ids = set()
    for i in range(24):
        ptr = lib.mc_store_section_ptr(store, *column, i)
        if ptr:
            ids.update(ptr[:4096])
    return block_hash(lib, store, *column), {bridge.block_name(s) for s in ids}


def test(bridge, fixture, out):
    lib = bridge.lib
    lib.mc_store_chunk_source.argtypes = [ct.c_void_p, ct.c_int, ct.c_int]
    lib.mc_world_save_chunk.argtypes = [ct.c_void_p, ct.c_char_p, ct.c_int, ct.c_int, ct.c_int, ct.c_void_p]
    select(None)
    anchors = {kind: locate(lib, kind, True) for kind in (*TARGETS, 17, 20)}
    columns = {kind: (x >> 4, z >> 4) for kind, (x, z) in anchors.items()}
    check(columns[15] == (1, -1) and anchors[9] == (36, -28), 'wrong seed or fixture', anchors)
    defaults = {}
    samples = {}
    for i, option in enumerate((None, '7', '', '0758', '759x', '758 ', 754, *range(755, 775), 778)):
        select(option)
        enabled = 755 <= option <= 766 if isinstance(option, int) else False
        absent = set()
        if enabled:
            absent.add(15)
            if option < 759:
                absent.update((8, 16))
        for kind in anchors:
            location = locate(lib, kind, kind not in absent)
            if kind not in absent:
                check(location == anchors[kind], 'unaffected structure moved', option, kind, location)
        world = out / f'test-{i}'
        region = world / 'region'
        region.mkdir(parents=True)
        shutil.copyfile(fixture / 'level.dat', world / 'level.dat')
        patch_leveldat(world, noise=True)
        check(leveldat_seed(world) == SEED, 'unexpected fixture seed')
        store = bridge.new_store(region, 0, 0, 1, 1)
        try:
            hashes = {}
            for kind, markers in TARGETS.items():
                hashes[kind], blocks = sample(bridge, store, columns[kind], 2)
                for name in markers:
                    check((name in blocks) == (kind not in absent), 'structure markers', option, kind, name)
            if not defaults:
                defaults = hashes.copy()
            if not absent:
                check(hashes == defaults, 'default geometry changed', option)
            if option in (None, 755):
                for kind in (8, 15, 16):
                    check(lib.mc_world_save_chunk(store, os.fsencode(region), *columns[kind], 2, None) == 0,
                          'save failed', kind)
                samples[option] = (region, hashes)
        finally:
            bridge.close_stores()
    result('structure and /locate checks for 755–774, unset, invalid and unsupported values')
    for before, (region, hashes) in samples.items():
        select(755 if before is None else None)
        def fingerprint():
            return {file.name: hashlib.sha256(file.read_bytes()).hexdigest() for file in region.glob('*.mca')}
        original = fingerprint()
        store = bridge.new_store(region, 0, 0, 1, 1)
        try:
            for kind in (8, 15, 16):
                check(sample(bridge, store, columns[kind], 1)[0] == hashes[kind], 'saved chunk changed', kind)
        finally:
            bridge.close_stores()
        check(original and original == fingerprint(), 'read changed region files')
    result('reloading with the opposite structure policy preserved all six saved chunks and region bytes')


def main():
    args = arguments(__doc__).parse_args()
    bridge = Bridge(args.host.resolve().with_name('mcchajian_bridge.dll'))
    args.out.mkdir(parents=True, exist_ok=True)
    saved = {key: os.environ.pop(key, None) for key in (OPTION, 'MCCHAJIAN_WORLDGEN', 'MCCHAJIAN_WORLDGEN_SEED')}
    try:
        with tempfile.TemporaryDirectory(dir=args.out.resolve(), prefix='structure-protocol-') as tmp:
            test(bridge, args.world_dir.resolve(), Path(tmp))
    finally:
        for key, value in saved.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value


if __name__ == '__main__':
    main()
