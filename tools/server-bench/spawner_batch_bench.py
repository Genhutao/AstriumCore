"""Time real spawner countdowns with known Anvil data and check every timer in a PLAY chunk."""
from __future__ import annotations

import argparse
import ctypes as ct
import json
from pathlib import Path
from statistics import median
import struct
import tempfile
from time import perf_counter_ns
import zlib

from biome_storage_probe import compound, integer, listing, tag, text
from worldgen_probe import Bridge, parse_chunk_payload

DELAY = 30000
Y = 64


class Player(ct.Structure):
    _fields_ = [('id', ct.c_int32), ('x', ct.c_double), ('y', ct.c_double), ('z', ct.c_double)]


def check(value, *context):
    if not value:
        raise AssertionError(context)


def fixture(region, count, armed):
    region.mkdir()
    def string(key, value):
        return tag(8, key, text(value))
    def cage(index):
        entity = string('id', 'minecraft:blaze') if armed else b''
        return (string('id', 'minecraft:mob_spawner') + integer('x', index & 15) +
                integer('y', Y) + integer('z', index >> 4) + integer('Delay', DELAY) +
                compound('SpawnData', compound('entity', entity)) + b'\0')

    palette = listing('palette', 10, [string('Name', 'minecraft:'+key)+b'\0' for key in ('air', 'spawner', 'stone')])
    words = [sum(1 << (4*j) for j in range(16) if i+j < count) for i in range(0, 4096, 16)]
    words[-1] = 2  # Keep the zero-cage control chunk resident.
    blocks = compound('block_states', palette+tag(12, 'data', struct.pack('>i256Q', len(words), *words)))
    biome = compound('biomes', listing('palette', 8, [text('minecraft:plains')]))
    section = tag(1, 'Y', bytes([Y >> 4])) + blocks + biome + b'\0'
    root = compound('', integer('DataVersion', 4671)+integer('xPos', 0)+integer('zPos', 0)+
                    integer('yPos', -4)+string('Status', 'minecraft:full')+listing('sections', 10, [section])+
                    listing('block_entities', 10, [cage(i) for i in range(count)]))
    body = b'\x02'+zlib.compress(root)
    check(len(body)+4 <= 4096, 'fixture too large')
    header = bytearray(8192)
    struct.pack_into('>I', header, 0, 513)
    (region/'r.0.0.mca').write_bytes(header+(struct.pack('>I',len(body))+body).ljust(4096,b'\0'))


def benchmark(bridge, region, cages, viewers, armed, batches, ticks):
    fixture(region, cages, armed)
    store = bridge.new_store(region, 0, 0, 1, 1)
    lib = bridge.lib
    check(lib.mc_mobs_init(store) == 0, 'init')
    try:
        lib.mc_mobs_set_natural_spawning(0)
        lib.mc_world_dirty_clear()
        players = (Player*viewers)(*(Player(i+1, 8., Y+1., 8.) for i in range(viewers)))
        ns = []
        advance = lib.mc_mobs_tick
        for sample in range(batches+2):
            start = perf_counter_ns()
            for i in range(sample*ticks, (sample+1)*ticks):
                advance(i, store, players, viewers, 6000)
            ns.append((perf_counter_ns()-start)/ticks)
        dirty = lib.mc_world_dirty_count()
        check(dirty == int(bool(cages and armed)), 'dirty count', dirty, cages, armed)
        rc, packet = bridge.encode(store,0,0)
        check(rc == 0, 'encode', rc)
        visible = parse_chunk_payload(packet, decode_blocks=False)['spawners']
        expected = DELAY - ((batches+2)*ticks if armed else 0)
        check(len(visible) == cages and all(row['Delay'] == expected for row in visible.values()),
              'timer drift', cages, viewers, expected, len(visible), list(visible.values())[:2])
        return dict(cages=cages, viewers=viewers, armed=armed, delay=expected,
                    median_ns=round(median(ns[2:])), samples_ns=list(map(round,ns[2:])))
    finally:
        lib.mc_mobs_shutdown()
        bridge.close_stores()
        lib.mc_world_dirty_clear()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--library', type=Path, required=True)
    p.add_argument('--out', type=Path, default=Path('build'))
    p.add_argument('--ticks', type=int, default=96)
    p.add_argument('--batches', type=int, default=9)
    p.add_argument('--control-only', action='store_true', help='Run idle, empty and one-cage controls only')
    a = p.parse_args()
    check(a.ticks>0 and a.batches>0 and (a.batches+2)*a.ticks < DELAY, 'countdown range')
    a.out.mkdir(parents=True,exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix='spawner-tick-', dir=a.out))
    bridge = Bridge(a.library)
    for name, args, result in [
        ('mc_mobs_init',[ct.c_void_p],ct.c_int),
        ('mc_mobs_shutdown',[],None),
        ('mc_mobs_set_natural_spawning',[ct.c_int],None),
        ('mc_mobs_tick',[ct.c_uint64,ct.c_void_p,ct.POINTER(Player),ct.c_int,ct.c_int64],None),
    ]:
        fn = getattr(bridge.lib,name)
        fn.argtypes,fn.restype = args,result
    rows = []
    for count, viewers, armed in [(0,1,False), (256,512,False), (1,1,True), (1,512,True),
                                   (64,1,True), (64,128,True), (256,512,True)]:
        if a.control_only and armed and (count > 1 or viewers > 1):
            continue
        row = benchmark(bridge,out/str(len(rows)),count,viewers,armed,a.batches,a.ticks)
        rows.append(row)
        print('PASS',count,viewers,armed,row['median_ns'],'ns/tick',flush=True)
    path = out/'result.json'
    path.write_text(json.dumps(dict(library=str(a.library),ticks=a.ticks,batches=a.batches,rows=rows),indent=2)+'\n',
                    encoding='utf8')
    print('PASS', path, flush=True)


if __name__ == '__main__':
    main()
