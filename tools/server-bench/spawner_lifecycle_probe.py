"""Test vanilla fortress spawner lifetime on an isolated, controlled world without plugins."""
from __future__ import annotations

import json
import struct
import time
import zlib

import functional_probe as fp
from command_probe import decode_block_updates
from dimension_probe import parse_sync_pos
from natural_dimension_probe import additions, check, rule
from paper_probe_host import arguments, command, server, stage
from worldgen_probe import nbt_decode, parse_chunk_payload

PLAYER = 'CageVisitor'
CAGE = (48, 67, 29)
NEAR = (48.5, 67., 32.5)
# Same chunk remains in view at 16.01 blocks: this is an activation test,
# not an unloading test. Player feet and the centre of the cage differ by .5 Y.
FAR = (48.5, 67., 45.5)
CHUNK = struct.pack('>ii', CAGE[0] >> 4, CAGE[2] >> 4)


def teleport(bot, point):
    mark = len(bot.packets)
    command(bot, '/execute in the_nether run tp ' + PLAYER + ' ' + ' '.join(map(str, point)),
            'Teleported')
    check(bot.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == point, 20, mark),
          'teleport', point, bot.error)
    bot.move(*point)
    return mark


def chunk(bot, start=0):
    packet = check(bot.wait_packet(lambda p: p[0] == 0x2c and p[1][:8] == CHUNK, 20, start),
                   'missing fortress chunk', bot.error)
    return parse_chunk_payload(packet[1], decode_blocks=False, section_count=16)['spawners']


def expected(delay):
    return {'Delay': delay, 'SpawnData': {'entity': {'id': 'minecraft:blaze'}}}


def read_disk(out):
    path = out / 'world/DIM-1/region/r.0.0.mca'
    offset = 4 * ((CAGE[0] >> 4) + (CAGE[2] >> 4) * 32)
    with path.open('rb') as stream:
        stream.seek(offset)
        sector = int.from_bytes(stream.read(3), 'big')
        check(sector >= 2, 'chunk omitted from save', path)
        stream.seek(sector * 4096)
        size, mode = struct.unpack('>IB', stream.read(5))
        check(mode == 2, 'unexpected saved compression', mode)
        data = stream.read(size - 1)
    return nbt_decode(zlib.decompress(data))['block_entities']


def saved_mobs(out):
    body = (out / 'world/DIM-1/mobs.dat').read_bytes()
    record = struct.Struct('<i7d2fiiBiiHBBHHH16s')
    dimension, count = struct.unpack_from('<iI', body, 8)
    check(body[:8] == b'MCMOBS5\n' and dimension == 1 and
          zlib.crc32(body[:-4]) == struct.unpack_from('<I', body, len(body) - 4)[0],
          'invalid mob save', dimension, count)
    offset = 16
    for _ in range(count):
        size, = struct.unpack_from('<H', body, offset)
        offset += 2
        kind = body[offset:offset + size]
        offset += size
        fields = record.unpack_from(body, offset)
        offset += record.size
        check(kind == b'blaze' and fields[0] == 14 and fields[17] == 6,
              'spawner origin', kind, fields)
    check(offset == len(body) - 4, 'unexpected mob save tail')
    return count


def observe(bot, expected_count):
    deadline = time.monotonic() + 6
    while len(additions(bot)) < expected_count and time.monotonic() < deadline:
        time.sleep(.04)
    command(bot, '/list', PLAYER)
    actors = additions(bot)
    check(len(actors) == expected_count and len({a['id'] for a in actors}) == len(actors)
          and all(a['type'] == 14 for a in actors), 'unexpected population', actors, expected_count)


def run(args):
    out = stage(args, 'spawner-lifecycle', PLAYER)
    # Keep the ambient population disabled throughout, including before the
    # first command. No block or block entity is created by this test.
    settings = dict(MCCHAJIAN_MOBS_DISABLE='1')
    with server(out, args, 'spawn', PLAYER, **settings) as (bot, _):
        fp.wait_initial_sync(bot)
        rule(bot, 'doMobSpawning', False)
        rule(bot, 'spawnMonsters', False)
        command(bot, '/gamemode creative', 'Creative')
        mark = teleport(bot, NEAR)
        tiles = chunk(bot, mark)
        check(tiles == {CAGE: expected(20)}, 'generated spawner', tiles)
        time.sleep(1.4)
        observe(bot, 0)
        command(bot, '/gamemode spectator', 'Spectator')
        rule(bot, 'spawnMonsters', True)
        time.sleep(1.4)
        observe(bot, 0)
        teleport(bot, FAR)
        command(bot, '/gamemode creative', 'Creative')
        time.sleep(1.4)
        observe(bot, 0)
        print('PASS ambient spawning off, monster rule off, spectator and outside 16 blocks', flush=True)
        before = time.monotonic()
        teleport(bot, NEAR)
        deadline = time.monotonic() + 8
        while not additions(bot) and time.monotonic() < deadline:
            time.sleep(.02)
        elapsed = time.monotonic() - before
        rule(bot, 'spawnMonsters', False)
        actors = additions(bot)
        check(elapsed > .7 and 1 <= len(actors) <= 4 and all(
            a['type'] == 14 and abs(a['x'] - 48.5) < 4.1 and abs(a['z'] - 29.5) < 4.1
            # Before publication the first gravity tick can already move a
            # blaze spawned one block above the floor by 0.08 * 0.98.
            and (a['y'] == 67. or abs(a['y'] - (68. - .08 * .98)) < 1e-6)
            for a in actors), 'spawn batch', actors, elapsed)
        print('PASS default delay and real blaze batch', actors, flush=True)
    count = saved_mobs(out)
    check(count == len(actors), 'wire/save count', count, actors)
    tiles = read_disk(out)
    delay = tiles[0]['Delay']
    check(0 < delay < 800 and tiles == [dict(id='minecraft:mob_spawner', x=48, y=67, z=29,
                                              MinSpawnDelay=200, MaxSpawnDelay=800, SpawnCount=4,
                                              MaxNearbyEntities=6, RequiredPlayerRange=16, SpawnRange=4,
                                              **expected(delay))], 'stored cage', tiles)
    with server(out, args, 'destroy', PLAYER, **settings) as (bot, _):
        fp.wait_initial_sync(bot)
        check(chunk(bot) == {CAGE: expected(delay)}, 'wrong saved delay', delay, chunk(bot))
        observe(bot, count)
        command(bot, '/execute if block 48 67 29 spawner', 'Test passed')
        mark = len(bot.packets)
        bot.player_action(0, *CAGE, 3, 1)
        bot.player_action(2, *CAGE, 3, 2)
        check(bot.wait_packet(lambda p: p[0] in (0x08, 0x52) and
                              decode_block_updates([p], 0).get(CAGE) == 0, 10, mark),
              'missing spawner removal', decode_block_updates(bot.packets, mark), bot.error)
        command(bot, '/execute if block 48 67 29 air', 'Test passed')
        rule(bot, 'spawnMonsters', True)
        print('PASS SPAWNER origin, persisted cooldown and creative block break', delay, flush=True)
    check(not read_disk(out), 'removed tile resurrected', read_disk(out))
    with server(out, args, 'rejoin', PLAYER, **settings) as (bot, _):
        fp.wait_initial_sync(bot)
        check(not chunk(bot), 'stale tile sent to viewer', chunk(bot))
        command(bot, '/execute if block 48 67 29 air', 'Test passed')
        time.sleep(1.5)
        observe(bot, count)
    check(not read_disk(out) and saved_mobs(out) == count, 'third save changed cage or population')
    path = out / 'result.json'
    path.write_text(json.dumps(dict(protocol=774, seconds_to_spawn=elapsed, actors=actors,
                                    delay=delay, restart_count=count, removed=True), indent=2) + '\n',
                    encoding='utf8')
    print('PASS destroyed cage remains absent on disk and wire across restart', path)


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
