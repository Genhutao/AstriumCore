"""Paper and disk checks for active chunk time, including overlapping players and failed saves."""
from __future__ import annotations

import json
from pathlib import Path
import re
import struct
import time
import zlib

import functional_probe as fp
from biome_storage_probe import compound, integer, read_generated_chunk, tag, write_palette_fixture
from chunk_api_probe import region, WORLDS
from managed_dimension_probe import check, travel
from paper_probe_host import arguments, command, compile_plugin, server, stage
from worldgen_probe import patch_leveldat

ADMIN = 'TimeKeeper'
WITNESS = 'TimeWitness'
X = -37
Z = (43, 0, 0)
START = 1 << 36
LIMIT = (1 << 63) - 1
PROPERTIES = {'view-distance': 4, 'simulation-distance': 3}
TIME = re.compile(rb'CA_TIME (\d+) (\d+) (\d+) (\d+) (\d+)')


def source(out, dim):
    return region(out, dim) / f'r.{X >> 5}.{Z[dim] >> 5}.mca'


def unpack(out, dim):
    data = source(out, dim).read_bytes()
    slot = ((X & 31) + 32 * (Z[dim] & 31)) * 4
    offset = int.from_bytes(data[slot:slot + 3], 'big') * 4096
    length, compression = struct.unpack_from('>IB', data, offset)
    check(offset >= 8192 and compression == 2, 'unreadable record', offset, compression)
    return zlib.decompress(data[offset + 5:offset + length + 4])


def seed(out):
    patch_leveldat(out / 'world', noise=True)
    for dim in range(3):
        folder = region(out, dim)
        folder.mkdir(parents=True, exist_ok=True)
        check(not source(out, dim).exists(), 'test region collision')
        fields = compound('ChunkBukkitValues', integer('other:kept', dim + 79))
        if dim != 1:
            fields += tag(4, 'InhabitedTime', struct.pack('>q', START + dim))
        write_palette_fixture(folder, ['minecraft:plains'], count=1, cx=X, cz=Z[dim],
                              root_data=fields + integer('keep_after', 913))


def sample(bot, dim, action='time'):
    body = command(bot, f'/caprobe {action} {WORLDS[dim]} {X} {Z[dim]}', 'CA_TIME ', timeout=30)
    match = check(TIME.search(body), 'unreadable result', body)
    return tuple(map(int, match.groups()))


def elapsed(bot, dim, description, active, action='time'):
    first = sample(bot, dim)
    time.sleep(.38)
    last = sample(bot, dim, action)
    ticks = last[0] - first[0]
    check(ticks > 0, 'no scheduler ticks', first, last)
    expected = ticks if active else 0
    check(last[1] - first[1] == expected and last[2] - first[2] == expected and last[3] == first[3],
          'wrong activity', description, first, last, expected)
    print('PASS', WORLDS[dim], description, 'ticks', ticks, 'delta', expected, flush=True)
    return last


def verify(out, dim, saved):
    folder = region(out, dim)
    root = read_generated_chunk(folder, X, Z[dim])
    check(root.get('ChunkBukkitValues') == {'other:kept': dim + 79} and root.get('keep_after') == 913,
          'unrelated data lost', dim)
    check(root.get('InhabitedTime') == saved[1], 'disk center', dim, root.get('InhabitedTime'), saved)
    edge = read_generated_chunk(folder, X + 3, Z[dim])
    check(edge.get('InhabitedTime') == saved[2], 'disk edge', dim, edge.get('InhabitedTime'), saved)
    return unpack(out, dim)


def run(out, args):
    saved = []
    with server(out, args, 'active', ADMIN, properties=PROPERTIES) as (bot, join):
        fp.wait_initial_sync(bot)
        for dim in range(3):
            row = sample(bot, dim)
            check(row[1] == (0 if dim == 1 else START + dim), 'unexpected seed', row)
        elapsed(bot, 0, 'loaded only', False)
        command(bot, f'/tp @s {X * 16 + 8} 221 {Z[0] * 16 + 8}', 'Teleported')
        elapsed(bot, 0, 'one player', True)
        peer = join(WITNESS)
        fp.wait_initial_sync(peer)
        command(bot, f'/tp {WITNESS} @s', 'Teleported')
        elapsed(bot, 0, 'two players count once', True)
        command(bot, '/gamemode spectator @s', 'Spectator')
        elapsed(bot, 0, 'one spectator and a player', True)
        command(bot, f'/gamemode spectator {WITNESS}', 'Spectator')
        elapsed(bot, 0, 'only spectators', False)
        command(bot, '/gamemode creative @s', 'Creative')
        sample(bot, 0, 'timemax')
        first = elapsed(bot, 0, 'saturating long', True, 'timesave')
        check(first[4] == LIMIT, 'overflow', first)
        raw = verify(out, 0, first)
        # A malformed source must not be replaced, or consume the pending times.
        path = source(out, 0)
        original = path.read_bytes()
        path.write_bytes(b'corrupt')
        try:
            command(bot, '/caprobe saveconflict', 'CA saveconflict world ok', timeout=30)
            check(path.read_bytes() == b'corrupt', 'overwrote malformed source')
        finally:
            path.write_bytes(original)
        command(bot, '/gamemode spectator @s', 'Spectator')
        retry = elapsed(bot, 0, 'failed save retry', False, 'timesave')
        check(retry[1] > first[1] and retry[4] == LIMIT, 'pending time lost', first, retry)
        check(verify(out, 0, retry) == raw.replace(tag(4, 'InhabitedTime', struct.pack('>q', first[1])),
                                                  tag(4, 'InhabitedTime', struct.pack('>q', retry[1]))),
              'changed bytes beyond the root long')
        saved.append(retry)
        for dim in (1, 2):
            travel(bot, dim, X * 16 + 8)
            elapsed(bot, dim, 'arrived as spectator', False)
            command(bot, '/gamemode creative @s', 'Creative')
            elapsed(bot, dim, 'same coordinates in another dimension', True)
            elapsed(bot, dim - 1, 'previous dimension', False)
            command(bot, '/gamemode spectator @s', 'Spectator')
            row = elapsed(bot, dim, 'paused after travel', False, 'timesave' if dim == 1 else 'time')
            if dim == 1:
                verify(out, dim, row)
            saved.append(row)
        command(bot, '/execute in minecraft:overworld run tp @s 4.5 221 4.5', 'Teleported')
    for dim, row in enumerate(saved):
        verify(out, dim, row)
    with server(out, args, 'restart', ADMIN, properties=PROPERTIES) as (bot, _):
        fp.wait_initial_sync(bot)
        for dim, row in enumerate(saved):
            actual = sample(bot, dim)
            check(actual[1:] == row[1:], 'restart mismatch', dim, actual, row)
            print('PASS restart', WORLDS[dim], row[1:], flush=True)
    return saved


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'inhabited', ADMIN)
    seed(out)
    compile_plugin(out, Path(__file__).parent / 'chunk-api-plugin', 'ChunkApiProbe')
    rows = run(out, args)
    (out / 'result.json').write_text(json.dumps({'pass': True, 'rows': rows}, indent=2) + '\n', encoding='utf8')
    print('PASS', out / 'result.json')


if __name__ == '__main__':
    main()
