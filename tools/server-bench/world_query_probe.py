"""Real Paper generator and world queries on a flat and a procedural world."""
from __future__ import annotations

import json
from pathlib import Path
import re
import struct

import functional_probe as fp
from biome_storage_probe import compound, integer, listing, read_generated_chunk, tag, text, write_palette_fixture
from chunk_api_probe import region, WORLDS
from managed_dimension_probe import check
from paper_probe_host import arguments, command, compile_plugin, server, stage
from worldgen_probe import patch_leveldat

ADMIN = 'WorldReader'


def run(bot, action, name):
    request = f'{action} {name}'
    result = command(bot, '/wqprobe ' + request, 'WQ ' + request + ' ok', timeout=60)
    count = int(check(re.search(rb' ok (\d+)', result), 'no assertion count', result)[1])
    print('PASS', request, count, 'cumulative assertions', flush=True)
    return count


def seed_structures(out):
    folder = region(out, 0)
    cx, cz = -32, -35
    x, z = cx * 16, cz * 16
    owner = ((cz & 0xffffffff) << 32) | (cx & 0xffffffff)
    key = 'minecraft:village_savanna'
    refs = compound('References', tag(12, key, struct.pack('>iQQQ', 3, owner, owner, 0)))
    pieces = [tag(8, 'id', text('minecraft:jigsaw')) + tag(11, 'BB', struct.pack('>7i', 6, *bb))
              + integer('unknown_piece', 991) + b'\0' for bb in (
                  (x - 3, 65, z + 4, x + 2, 66, z + 7),
                  (x + 6, 61, z + 10, x + 8, 70, z + 11))]
    start = compound(key, tag(8, 'id', text(key)) + integer('ChunkX', cx) + integer('ChunkZ', cz)
                     + integer('references', 0) + listing('Children', 10, pieces)
                     + compound('StructureBukkitValues', integer('other:prior', 73)))
    invalid = compound('minecraft:village_plains', tag(8, 'id', text('INVALID')))
    for chunk, contents in ((cx, start + invalid), (cx - 1, b'')):
        path = folder / f'r.{chunk >> 5}.{cz >> 5}.mca'
        check(not path.exists(), 'structure test region collision', path)
        root = compound('structures', compound('starts', contents) + refs + integer('keep_unknown', 371))
        write_palette_fixture(folder, ['minecraft:plains'], count=1, cx=chunk, cz=cz, root_data=root)


    other = -65
    other_x = other * 16
    bb = tag(11, 'BB', struct.pack('>7i', 6, other_x, 60, z, other_x + 3, 65, z + 4)) + b'\0'
    second = compound(key, tag(8, 'id', text(key)) + integer('ChunkX', other) + integer('ChunkZ', cz)
                      + integer('references', 0) + listing('Children', 10, [bb]))
    check(not (folder / f'r.{other >> 5}.{cz >> 5}.mca').exists(), 'structure test region collision')
    write_palette_fixture(folder, ['minecraft:plains'], count=1, cx=other, cz=cz,
                          root_data=compound('structures', compound('starts', second)))


def verify_structures(out, removed):
    for dim, (x, z, name) in enumerate(((-32, -35, 'village_savanna'), (0, 0, 'fortress'), (6, 6, 'end_city'))):
        info = read_generated_chunk(region(out, dim), x, z)['structures']
        start = info['AstriumStarts' if dim else 'starts']['minecraft:' + name]
        check(start['references'] == 1, 'map reference not persisted', dim)
        expected = {} if dim else {'other:prior': 73}
        if not removed:
            expected['probe:structure'] = WORLDS[dim]
        check(start.get('StructureBukkitValues', {}) == expected, 'structure PDC', dim)
        if not expected:
            check('StructureBukkitValues' not in start, 'empty structure PDC', dim)
        if not dim:
            check(info.get('keep_unknown') == 371 and start['Children'][0]['unknown_piece'] == 991
                  and info['starts']['minecraft:village_plains']['id'] == 'INVALID', 'unknown data lost')
        else:
            check(info['starts'] == {} and len(start['Children']) == (22 if dim == 1 else 2), 'native geometry', dim)
            if dim == 1:
                boxes = {tuple(child['BB']) for child in start['Children']}
                check((-96, 64, 6, 96, 65, 10) in boxes and len(boxes) == 22, 'bridge', boxes)
                for side in (-1, 1):
                    x, z = side * 48, 8 + side * 21
                    check((x - 8, 64, z - 7, x + 8, 73, z + 7) in boxes, 'fortress hall', boxes)
                    for dx in (-6, 6):
                        for dz in (-5, 5):
                            check((x + dx - 1, 20, z + dz - 1, x + dx + 1, 63, z + dz + 1) in boxes,
                                  'fortress support', boxes)
        print('PASS structure disk', dim, removed, flush=True)


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'world-query', ADMIN)
    seed_structures(out)
    compile_plugin(out, Path(__file__).parent / 'world-query-plugin', 'WorldQueryProbe')
    with server(out, args, 'flat', ADMIN) as (bot, _):
        fp.wait_initial_sync(bot)
        flat = run(bot, 'flat', 'world')
    patch_leveldat(out / 'world', noise=True)
    with server(out, args, 'noise', ADMIN) as (bot, _):
        fp.wait_initial_sync(bot)
        for world in WORLDS:
            count = run(bot, 'biomes', world)
            count = run(bot, 'starts', world)
        verify_structures(out, False)
    with server(out, args, 'reload', ADMIN) as (bot, _):
        fp.wait_initial_sync(bot)
        for world in WORLDS:
            reload_count = run(bot, 'removed', world)
        verify_structures(out, True)
    result = {'pass': True, 'checks': flat + count + reload_count}
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', result, out / 'result.json')


if __name__ == '__main__':
    main()
