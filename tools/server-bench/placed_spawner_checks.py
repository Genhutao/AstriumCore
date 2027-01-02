"""Paper setup and removal of spawners in all dimensions, checked on the wire and in Anvil."""
from __future__ import annotations

import json
from pathlib import Path
import struct
import time
import zlib

from biome_storage_probe import compound, integer, listing, read_generated_chunk, tag, text
from dimension_probe import parse_sync_pos
from dragon_battle_probe import check, chunk_at
from functional_probe import unpack_block_pos, wait_initial_sync
from paper_probe_host import arguments, command, compile_plugin, server, stage
from worldgen_probe import nbt_decode, read_vi

ADMIN = 'CageWitness'
CX = CZ = 67
ROOT = (CX*16+8, 214, CZ*16+8)
VISITS = (('overworld', 'world', ROOT), ('the_nether', 'world_nether', (8, 214, 8)),
          ('the_end', 'world_the_end', (8, 214, 8)))
OTHER = ('other:amber', 'minecraft:blaze')


def fixture(region):
    """Independent block-only and opaque templates. Never modify a supplied region."""
    def string(key, value):
        return tag(8, key, text(value))

    x, y, z = ROOT

    def foreign(i, name):
        extra = integer('nonstandard', i) if i else b''
        entity = compound('entity', string('id', name) + extra)
        return (string('id', 'minecraft:mob_spawner') + integer('x', x+i-5) +
                integer('y', y) + integer('z', z) + integer('Delay', 13) +
                compound('SpawnData', entity) + integer('untouched', 709+i) + b'\0')

    states = [0] * 4096
    # The sentinels and block-only cage share a chunk with the writable one.
    for relative in (3, 4, 5):
        states[((y & 15) << 8) | (8 << 4) | relative] = 1
    for level in (3, 10):
        for i in range(level << 8, (level+1) << 8):
            states[i] = 2
    words = [sum(v << (j*4) for j, v in enumerate(states[i:i+16])) for i in range(0, 4096, 16)]
    palette = listing('palette', 10, [string('Name', 'minecraft:'+key)+b'\0'
                                       for key in ('air', 'spawner', 'stone')])
    blocks = compound('block_states', palette+tag(12, 'data', struct.pack('>i256Q', len(words), *words)))
    biome = compound('biomes', listing('palette', 8, [text('minecraft:plains')]))
    section = tag(1, 'Y', bytes([y >> 4])) + blocks + biome + b'\0'
    body = compound('', integer('DataVersion', 4671)+integer('xPos', CX)+integer('zPos', CZ)+
                    integer('yPos', -4)+string('Status', 'minecraft:full')+listing('sections', 10, [section])+
                    listing('block_entities', 10, [foreign(i, key) for i, key in enumerate(OTHER)]))
    packed = b'\x02'+zlib.compress(body)
    check(len(packed)+4 <= 4096, 'oversized fixture')
    header = bytearray(8192)
    struct.pack_into('>I', header, ((CX & 31)+32*(CZ & 31))*4, 513)
    with (region / f'r.{CX >> 5}.{CZ >> 5}.mca').open('xb') as stream:
        stream.write(header+(struct.pack('>I', len(packed))+packed).ljust(4096, b'\0'))


def check_disk(region):
    doc = read_generated_chunk(region, CX, CZ)
    x, y, z = ROOT
    rows = {row['x']: row for row in doc['block_entities'] if row['y'] == y and row['z'] == z}
    for i, name in enumerate(OTHER):
        row = rows[x+i-5]
        entity = dict(id=name)
        if i:
            entity['nonstandard'] = i
        check(row['Delay'] == 13 and row['untouched'] == 709+i and row['SpawnData'] == {'entity': entity},
              'foreign template altered', row)
    for index, delay in ((x-3, 87), (x+2, 7)):
        check(rows[index]['SpawnData'] == {'entity': {}} and rows[index]['Delay'] == delay, 'empty', rows[index])
    check(rows[x]['SpawnData'] == {'entity': {'id': 'minecraft:blaze'}} and rows[x]['Delay'] > 9000,
          'configured', rows[x])
    check(rows[x]['PublicBukkitValues'] == {'cageprobe:note': 'world'}, 'lost marker', rows[x])
    check(rows[x+2]['PublicBukkitValues'] == {'cageprobe:note': 'world'}, 'lost empty marker', rows[x+2])
    print('PASS inert, armed, block-only and opaque Anvil rows', flush=True)


def cage(admin, pos, op='read', **want):
    line = '/cageprobe ' + op + ' ' + ' '.join(map(str, pos))
    body = command(admin, line, 'CG ').decode('utf8', 'replace')
    row = dict(v.split('=', 1) for v in body.split('CG ', 1)[1].split(' end', 1)[0].split())
    for field, expected in dict(errors='-', **want).items():
        check(row.get(field) == str(expected), line, field, expected, row)
    return row


def visit(admin, dimension, pos, *, restart=False):
    x, y, z = pos
    at = (x+.5, float(y), z+5.5)
    start = len(admin.packets)
    command(admin, f'/execute in {dimension} run tp {ADMIN} ' + ' '.join(map(str, at)), 'Teleported')
    check(admin.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == at, 20, start),
          dimension, 'teleport', at)
    admin.move(*at)
    chunk_at(admin, 0 if restart else start, x, z)
    command(admin, '/list', ADMIN)


def wire(admin, start, point, entity):
    rows = []
    for pid, data, _ in admin.packets[start:]:
        if pid != 0x06 or unpack_block_pos(struct.unpack_from('>Q', data)[0]) != point:
            continue
        kind, off = read_vi(data, 8)
        doc, size = nbt_decode(data[off:], network=True)
        check(kind == 9 and off + size == len(data) and set(doc) == {'Delay', 'SpawnData'}, 'private fields', doc)
        rows.append(doc)
    check(rows and rows[-1]['SpawnData'] == {'entity':entity}, 'missing public update', point, entity, rows)


def exercise(admin, label, pos):
    x,y,z = pos
    spare = (x+2,y,z)
    if pos == ROOT:
        for dx in (-5, -4):
            cage(admin,(x+dx,y,z),'protected',protected='true')
        cage(admin,(x-3,y,z),'blockonly',delay=87,type='null')
    start = len(admin.packets)
    cage(admin,spare,'setup',type='null',delay=7,marker=label)
    wire(admin,start,spare,{})
    cage(admin,pos,'setup',active='true',type='null',delay=7,marker=label)
    results = {}
    for mode in ('cancel','deny','clear','replace','allow'):
        start = len(admin.packets)
        cage(admin,pos,mode,order='-',type='BLAZE')
        deadline = time.monotonic()+12
        while True:
            time.sleep(.11)
            row = cage(admin,pos)
            if row['order'] != '-':
                break
            check(time.monotonic() < deadline,'spawn event timeout', label, mode, row)
        check(row['order'] == ('S' if mode == 'cancel' else 'SC'), 'event order', mode, row)
        check(row['alive'] == str(int(mode == 'allow')) and row['valid'] == str(mode == 'allow').lower(),
              'pending entity leak', mode, row)
        if mode in ('clear','replace'):
            check(row['type']=='null', 'reentrant change lost', mode, row)
            if mode == 'clear':
                wire(admin,start,pos,{})
            else:
                check(row['marker']=='-' and row['delay']=='20', 'replaced cage retained old data', row)
                cage(admin,pos,'setup',marker=label)
        else:
            wire(admin,start,pos,{'id':'minecraft:blaze'})
        results[mode] = row
        print('PASS',label,mode,row,flush=True)
    cage(admin,pos,'hold',delay=10000,type='BLAZE',marker=label)
    cage(admin,spare,type='null',delay=7,marker=label)
    return results


def main(args):
    out = stage(args,'placed-spawner',ADMIN)
    compile_plugin(out,Path(__file__).with_name('placed-spawner-plugin'),'PlacedSpawnerProbe')
    region = out/'world'/'region'
    fixture(region)
    result = {}
    with server(out,args,'placed',ADMIN) as (admin, _):
        wait_initial_sync(admin)
        command(admin,'/gamerule doMobSpawning false','is now set to: false')
        command(admin,'/gamemode creative','Creative')
        for dim,name,pos in VISITS:
            visit(admin,dim,pos)
            result[dim]=exercise(admin,name,pos)
        command(admin,'/save-all flush','Saved')
    check_disk(region)
    with server(out,args,'restored',ADMIN) as (admin, _):
        wait_initial_sync(admin)
        for dim,name,pos in reversed(VISITS):
            visit(admin,dim,pos,restart=True)
            loaded = cage(admin,pos,type='BLAZE',marker=name,active='true')
            check(int(loaded['delay'])>9000,'saved countdown',dim,loaded)
            x,y,z = pos
            cage(admin,(x+2,y,z),type='null',delay=7,marker=name)
            cage(admin,pos,'empty',type='null',delay=7,marker=name)
            if pos == ROOT:
                for dx in (-5,-4):
                    cage(admin,(x+dx,y,z),'protected',protected='true')
                cage(admin,(x-3,y,z),type='null',delay=87)
            print('PASS',name,'restored and cleared',flush=True)
    path = out/'result.json'
    path.write_text(json.dumps(result,indent=2)+'\n',encoding='utf8')
    print('PASS',path,flush=True)


if __name__ == '__main__':
    main(arguments(__doc__).parse_args())
