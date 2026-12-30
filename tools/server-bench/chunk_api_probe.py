"""Compare real Paper chunk handles, snapshots and async requests with a 774 PLAY client."""
from __future__ import annotations

import gzip
import json
from pathlib import Path
import re
import struct
import time

import functional_probe as fp
from biome_storage_probe import compound, integer, listing, read_generated_chunk, tag, text, write_palette_fixture
from managed_dimension_probe import check, travel
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN = 'ChunkReader'
WORLDS = ('world', 'world_nether', 'world_the_end')


def region(out, dim):
    return out / 'world' / ('', 'DIM-1', 'DIM1')[dim] / 'region'


def ticket_path(out, dim):
    return region(out, dim).parent / 'data/chunks.dat'


def seed_tickets(out, dim):
    if dim == 2:
        return
    path = ticket_path(out, dim)
    path.parent.mkdir(parents=True, exist_ok=True)
    check(not path.exists(), 'unexpected existing ticket fixture', path)
    if dim == 1:
        fields = tag(12, 'Forced', struct.pack('>iq', 1, (43 << 32) | (-37 & 0xffffffff)))
    else:
        prior = (tag(11, 'chunk_pos', struct.pack('>iii', 2, -37, 43)) + integer('level', 31)
                 + tag(8, 'type', text('minecraft:forced')) + integer('probe_keep', 99) + b'\0')
        other = (tag(11, 'chunk_pos', struct.pack('>iii', 2, 2, -1)) + integer('level', 32)
                 + tag(8, 'type', text('minecraft:portal')) + tag(4, 'ticks_left', struct.pack('>q', 47)) + b'\0')
        fields = listing('tickets', 10, [prior, other])
    raw = compound('', integer('DataVersion', 4189 if dim else 4671)
                   + compound('data', fields + integer('untouched', dim + 101)))
    path.write_bytes(gzip.compress(raw))


def check_tickets(out, dim, removed):
    from worldgen_probe import nbt_decode
    path = ticket_path(out, dim)
    root = nbt_decode(gzip.decompress(path.read_bytes()))
    data = root['data']
    if dim != 2:
        check(data.get('untouched') == dim + 101, 'discarded ticket file extension', dim)
    if dim == 1:
        expected = [] if removed else [(43 << 32) | (-37 & 0xffffffff), 1 | (dim << 32)]
        check(sorted(data.get('Forced', [])) == sorted(expected), 'legacy forced chunks', dim, data)
        check('tickets' not in data and root['DataVersion'] == 4189, 'mixed file versions')
        return
    forced = [item for item in data['tickets'] if item['type'] == 'minecraft:forced']
    expected = [] if removed else [[-37, 43], [1, dim]]
    check(sorted(item['chunk_pos'] for item in forced) == expected
          and all(item['level'] == 31 for item in forced), 'forced entries', dim, data)
    if dim == 0:
        check(any(item['type'] == 'minecraft:portal' and item['ticks_left'] == 47
                  for item in data['tickets']), 'discarded foreign ticket', dim)
        if not removed:
            check(any(item.get('probe_keep') == 99 for item in forced), 'discarded ticket extension')
    check(root['DataVersion'] == 4671, 'ticket version')


def seed_metadata(out):
    """Independent named tags, including invalid fields, at identical remote coordinates."""
    for dim in range(3):
        folder = region(out, dim)
        folder.mkdir(parents=True, exist_ok=True)
        seed_tickets(out, dim)
        for x in (-37, -70):
            path = folder / f'r.{x >> 5}.1.mca'
            check(not path.exists(), 'test region collision', path)
            if x == -37:
                fields = (compound('ChunkBukkitValues', integer('interop:prior', 71 + dim))
                          + tag(4, 'InhabitedTime', struct.pack('>q', 8700 + dim)))
            else:
                fields = tag(8, 'ChunkBukkitValues', text('opaque')) + integer('InhabitedTime', -1)
            write_palette_fixture(folder, ['minecraft:plains'], count=1, cx=x, cz=43,
                                  root_data=fields + integer('probe_keep', 171 + dim) + tag(1, 'isLightOn', b'\1'),
                                  section_data=tag(7, 'BlockLight', struct.pack('>i', 2048) + b'\x11' * 2048))


def check_metadata(out, removed):
    for dim, name in enumerate(WORLDS):
        folder = region(out, dim)
        check_tickets(out, dim, removed)
        remote = read_generated_chunk(folder, -37, 43)
        expected = {'interop:prior': 71 + dim}
        if not removed:
            expected.update({'probe:label': name, 'probe:nested': [
                {'probe:label': name, 'probe:array': [-37, 43, dim]}]})
        check(remote.get('ChunkBukkitValues') == expected, 'saved PDC', name, remote.get('ChunkBukkitValues'))
        check(remote.get('InhabitedTime') == (0 if removed else (1 << 36) + dim), 'saved ticks', name)
        check(remote.get('probe_keep') == 171 + dim, 'lost external tag', name)
        check(remote.get('isLightOn') == 1 and remote['sections'][0].get('BlockLight') == b'\x11' * 2048,
              'metadata-only edit invalidated saved light', name)
        check(remote['sections'][0]['block_states']['palette'] == [{'Name': 'minecraft:stone'}],
              'changed block data', name)
        malformed = read_generated_chunk(folder, -70, 43)
        check(malformed.get('ChunkBukkitValues') == 'opaque' and malformed.get('InhabitedTime') == -1,
              'silently rewrote malformed metadata', name)
        origin = read_generated_chunk(folder, 0, 0)
        if removed:
            check('ChunkBukkitValues' not in origin, 'empty compound retained', name)
        else:
            check(origin.get('ChunkBukkitValues') == {'probe:label': 'origin ' + name},
                  'lost data on block update', name)
        print('PASS disk metadata', name, 'removed' if removed else 'written', flush=True)


def sent_keys(bot):
    resident = set()
    for pid, body, _ in bot.packets[:]:
        if pid == 0x50:
            resident.clear()
        elif pid == 0x2c:
            x, z = struct.unpack_from('>ii', body)
            resident.add((z << 32) | (x & 0xffffffff))
        elif pid == 0x25:
            z, x = struct.unpack('>ii', body)
            resident.discard((z << 32) | (x & 0xffffffff))
    return resident


def client_distance(bot, value):
    start = len(bot.packets)
    bot.send(0x0d, fp.mcstr('en_us') + bytes((value, 0, 1, 127, 1, 0, 1, 0)))
    check(bot.wait_packet(lambda p: p[0] == 0x5d, 12, start), 'no radius change', value)


def session(args, out, restart):
    label = 'restart' if restart else 'initial'
    expected = {}
    with server(out, args, label, ADMIN, properties={'view-distance': 4, 'simulation-distance': 3}) as (bot, _):
        fp.wait_initial_sync(bot)
        command(bot, '/execute in minecraft:overworld run tp @s 4.5 221 4.5', 'Teleported')
        for dim, world in enumerate(WORLDS):
            if dim:
                travel(bot, dim)

            def run(action):
                command(bot, '/caprobe ' + action, 'CA ' + action.split()[0] + ' ' + world + ' ok', timeout=30)
                print('PASS', label, world, action, flush=True)

            def view(name, radius=0):
                token = f'{dim}-{name}'
                run(f'view {token} {radius}')
                expected[token] = sent_keys(bot)

            view('arrival')
            run('read' if restart else 'write')
            if restart:
                command(bot, f'/forceload query 1 {dim}', f'Chunk (1, {dim}) is force-loaded')
                command(bot, '/forceload remove all', 'Removed force-load for 1 chunk(s)')
            else:
                if dim == 0:
                    command(bot, '/execute in minecraft:the_nether run forceload add 1 1',
                            'Force-loaded chunk (1, 1)')
                    command(bot, '/forceload query 1 1', 'Chunk (1, 1) is not force-loaded')
                    command(bot, '/execute in minecraft:the_nether run forceload query 1 1',
                            'Chunk (1, 1) is force-loaded')
                    command(bot, '/forceload add 0 0 512 512', 'Too many chunks')
                    command(bot, '/forceload add -1 -1 0 0', 'Force-loaded 4 chunk(s)')
                    command(bot, '/forceload remove -1 -1 0 0', 'Removed force-load for 4 chunk(s)')
                command(bot, f'/forceload add 1 {dim}', f'Force-loaded chunk (1, {dim})')
                command(bot, '/forceload query', '2 chunk(s) force-loaded')
            if dim == 0 and not restart:
                path = ticket_path(out, dim)
                original = path.read_bytes()
                changed = gzip.compress(compound('', compound('data', integer('external', 9))))
                path.write_bytes(changed)
                try:
                    run('saveconflict')
                    check(path.read_bytes() == changed, 'external update overwritten')
                finally:
                    path.write_bytes(original)
            run('save')
            check_tickets(out, dim, restart)
            saved = read_generated_chunk(region(out, dim), -37, 43)
            check(saved.get('InhabitedTime') == (0 if restart else (1 << 36) + dim),
                  'world.save did not flush dimension before shutdown', dim)
            if restart:
                run('restart')
                continue
            run('handles')
            if not dim:
                client_distance(bot, 2)
                view('near', 2)
                command(bot, '/tp @s -12.5 221 4.5', 'Teleported')
                view('moved', 2)
                command(bot, '/tp @s 4.5 221 4.5', 'Teleported')
                client_distance(bot, 6)
                view('far', 6)
            for block in ('2 220 2 oak_log[axis=x]', '4 220 2 chest', '15 220 2 stone', '15 221 2 torch'):
                command(bot, '/setblock ' + block, 'Changed the block')
            command(bot, '/fillbiome 2 64 2 2 64 2 desert', 'biome')
            run('capture')
            command(bot, '/setblock 2 220 2 dirt', 'Changed the block')
            command(bot, '/setblock 15 221 2 air', 'Changed the block')
            run('after')
            run('async')
            time.sleep(.2)
            run('results')
    check_metadata(out, restart)
    log = (out / (label + '.log')).read_text(encoding='utf8', errors='replace')
    check('[chunk-api] ticket cleanup=3' in log, 'plugin disable cleanup missing', label)
    rows = re.findall(r'\[chunk-api\] view (\S+) (\S+) (\d+) ([,0-9-]+)', log)
    check(len(rows) == len(expected), 'missing view records', rows)
    counts = {}
    for token, world, radius, values in rows:
        reported = set(map(int, values.split(',')))
        actual = expected.pop(token)
        check(actual == reported, 'sent chunk mismatch', token, world, radius,
              len(reported), len(actual), sorted(actual - reported)[:8], sorted(reported - actual)[:8])
        counts[token] = len(actual)
    check(not expected, 'missing client samples', expected)
    checks = int(re.findall(r'\[chunk-api\] \w+ \w+ checks=(\d+)', log)[-1])
    print('PASS', label, checks, 'plugin assertions, views', counts, flush=True)
    return {'assertions': checks, 'chunks': counts}


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'chunk-api', ADMIN)
    seed_metadata(out)
    compile_plugin(out, Path(__file__).parent / 'chunk-api-plugin', 'ChunkApiProbe')
    result = {'initial': session(args, out, False), 'restart': session(args, out, True), 'pass': True}
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', out / 'result.json')


if __name__ == '__main__':
    main()
