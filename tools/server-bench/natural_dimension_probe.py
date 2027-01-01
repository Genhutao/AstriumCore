"""Check natural cavern spawns through Paper events, simultaneous PLAY clients and a restart."""
from __future__ import annotations

import json
import math
import re
import shutil
import struct
import time
import zlib
from pathlib import Path

import functional_probe as fp
from dimension_probe import parse_join_dim, parse_respawn
from mob_probe import parse_add_entity
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN = 'NaturalRoot'
WORLDS = {'NETHER': (3, 'minecraft:the_nether'), 'THE_END': (2, 'minecraft:the_end')}
USERS = {'NETHER': 'NaturalNether', 'THE_END': 'NaturalEnd'}
# 1.21.11 reports/registries.json minecraft:entity_type, plus the fixture's exact feet Y.
TYPES = {'ZOMBIFIED_PIGLIN': ('NETHER', 154, 95), 'ENDERMAN': ('THE_END', 41, 71),
         'BLAZE': ('NETHER', 14, 119)}
FAST = dict(MCCHAJIAN_MOBS_DISABLE='1', MCCHAJIAN_MOBS_SPAWN_FAST='1')


def check(ok, *detail):
    if not ok:
        raise AssertionError(detail)
    return ok


def state(admin, operation='state'):
    response = command(admin, '/naturalprobe ' + operation, 'ND ').decode('utf8', 'replace')
    row = dict(item.split('=', 1) for item in response.split('ND ', 1)[1].split(' done', 1)[0].split())
    check(row.get('fault') == '-', 'Paper probe', row)
    for field in ('root', 'nether', 'end', 'admitted', 'rejected', 'ghasts'):
        row[field] = int(row[field])
    for field in ('actors', 'births'):
        records = [item.split('/') for item in row[field].split(',') if item]
        row[field] = {int(wire): values for wire, *values in records}
        check(len(records) == len(row[field]), 'duplicate wire ID', row)
    return row


def await_state(admin, predicate, what):
    deadline = time.monotonic() + 12
    while True:
        row = state(admin)
        if predicate(row):
            return row
        check(time.monotonic() < deadline, what, row)
        time.sleep(.06)


def rule(admin, key, enabled):
    value = str(enabled).lower()
    command(admin, f'/gamerule {key} {value}', 'is now set to: ' + value)


def fill(admin, env, box, material):
    command(admin, f'/execute in {WORLDS[env][1]} run fill {box} {material}', 'Successfully filled', 30)


def enter(admin, bot, env, *, fast=True):
    command(admin, '/gamemode creative ' + bot.name, 'Creative')
    start = len(bot.packets)
    command(admin, f'/execute in {WORLDS[env][1]} run tp {bot.name} 8.5 95 8.5', 'Teleported')
    reply = check(bot.wait_packet(lambda p: p[0] == 0x50, 20, start), 'respawn', env)
    check(parse_respawn(reply[1]) == WORLDS[env], 'incorrect respawn', env)
    check(bot.wait_packet(lambda p: p[0] == 0x46, 20, start), 'no teleport', env)
    check(bot.wait_packet(lambda p: p[0] == 0x2c and p[1][:8] == bytes(8), 20, start),
          'missing chunk (0,0)', env)
    floor = 'netherrack' if env == 'NETHER' else 'end_stone'
    if not fast:
        # Respawn and the center chunk can precede the outer chunk stream.
        # Do not issue a large fill until its entire footprint has arrived.
        pending = {struct.pack('>ii', x, z) for x in range(-2, 4) for z in range(-2, 4)}

        def ready(packet):
            if packet[0] == 0x2c:
                pending.discard(packet[1][:8])
            return not pending

        check(bot.wait_packet(ready, 30, start), 'incomplete spawn area', env, pending)
        # Cover all possible samples of the normal 14..40 block annulus.
        fill(admin, env, '-32 94 -32 48 94 48', floor)
        fill(admin, env, '1 95 1 1 95 1', 'diamond_block')
        fill(admin, env, '-32 95 -32 48 97 48', 'air')
        return
    # A hollow chamber puts the two external floors at feet 70 and 120.
    # Neither is in the inclusive [71,119] window around the player.
    fill(admin, env, '1 69 1 15 119 15', 'stone hollow')
    fill(admin, env, '2 94 2 14 94 14', floor)


def additions(bot):
    return [parse_add_entity(body) for pid, body, _ in bot.packets if pid == 1
            and body[fp.read_vi(body)[1]:][:6] == b'MCMOBS']


def verify_wire(bots, row, kinds, *, restart=False, fast=True):
    actors = row['actors']
    check(sorted(actors.values()) == sorted([TYPES[k][0], k, 'NATURAL'] for k in kinds),
          'world actor set', row)
    if not restart:
        check(row['admitted'] == len(kinds) and actors.keys() == row['births'].keys(),
              'event count', row)
        for wire, (env, kind, x, y, z) in row['births'].items():
            # Sampling is rounded to the containing block's center.
            radius = math.hypot(float(x) - 8.5, float(z) - 8.5)
            low, high = (3, 7) if fast else (14, 40)
            check(actors[wire][:2] == [env, kind] and float(y) == (TYPES[kind][2] if fast else 95) and
                  low - math.sqrt(.5) <= radius <= high + math.sqrt(.5), 'spawn site', row)
    for env, bot in bots.items():
        expected = sorted((wire, TYPES[kind][1]) for wire, (world, kind, _) in actors.items()
                          if world == env)
        deadline = time.monotonic() + 10
        while len(received := additions(bot)) < len(expected):
            check(time.monotonic() < deadline, 'missing Add Entity', env, expected, received, bot.error)
            time.sleep(.04)
        command(bot, '/list', ADMIN)
        received = additions(bot)
        check(sorted((entry['id'], entry['type']) for entry in received) == expected,
              'mob leak, duplicate, or wrong ID', env, expected, received)
        if not restart:
            for entry in received:
                birth = row['births'][entry['id']]
                # The event precedes this tick's AI. Creative viewers are not
                # combat targets, so at most one 0.06-block wander step can run
                # before the observer snapshot, on the same supporting block.
                x, y, z = map(float, birth[2:])
                check(entry['y'] == y and math.hypot(entry['x'] - x, entry['z'] - z) <= .060001,
                      'spawn position', entry, birth)


def blocked(admin, bots, phase):
    # Prove the tick loop is advancing through simultaneous overworld callbacks.
    before = state(admin)
    rule(admin, 'doMobSpawning', True)
    await_state(admin, lambda r: r['root'] >= before['root'] + 12, phase)
    rule(admin, 'doMobSpawning', False)
    row = state(admin)
    check(row['nether'] == row['end'] == 0, phase, row)
    verify_wire(bots, row, ())
    print('PASS', phase, 'overworld callbacks', row['root'] - before['root'], flush=True)


def exercise(out, args):
    with server(out, args, 'natural', ADMIN, **FAST) as (admin, join):
        fp.wait_initial_sync(admin)
        rule(admin, 'doMobSpawning', False)
        command(admin, '/gamemode creative', 'Creative')
        bots = {'NORMAL': admin}
        for env, name in USERS.items():
            bot = bots[env] = join(name)
            fp.wait_initial_sync(bot)
            enter(admin, bot, env)
        initial = state(admin)
        check(initial['root'] == initial['nether'] == initial['end'] == 0, 'disabled at startup', initial)
        rule(admin, 'spawnMonsters', False)
        blocked(admin, bots, 'monster gate on valid ground')
        rule(admin, 'spawnMonsters', True)
        fill(admin, 'NETHER', '2 95 2 14 95 14', 'lava')
        fill(admin, 'NETHER', '7 95 7 9 95 9', 'bedrock')
        fill(admin, 'NETHER', '8 95 8 8 95 8', 'air')
        fill(admin, 'THE_END', '2 97 2 14 97 14', 'bedrock')
        blocked(admin, bots, 'lava, two-block headroom and floors outside vertical range')
        fill(admin, 'NETHER', '2 95 2 14 95 14', 'air')
        fill(admin, 'THE_END', '2 94 2 14 94 14', 'air')
        fill(admin, 'THE_END', '7 94 7 9 94 9', 'end_stone')
        fill(admin, 'THE_END', '2 70 2 14 70 14', 'end_stone')
        rule(admin, 'doMobSpawning', True)
        row = await_state(admin, lambda r: min(r['nether'], r['end']) >= 3, 'vetoed candidates')
        check(row['rejected'] == 3, 'missing veto', row)
        verify_wire(bots, row, ())
        state(admin, 'pair')
        await_state(admin, lambda r: r['admitted'] == 2, 'admit two dimensions')
        rule(admin, 'doMobSpawning', False)
        pair = state(admin)
        verify_wire(bots, pair, ('ZOMBIFIED_PIGLIN', 'ENDERMAN'))
        print('PASS cancelled candidates invisible, Nether and End admitted independently', pair, flush=True)
        fill(admin, 'NETHER', '2 94 2 14 94 14', 'bedrock')
        fill(admin, 'NETHER', '2 119 2 14 121 14', 'air')
        fill(admin, 'NETHER', '2 118 2 14 118 14', 'nether_bricks')
        check(state(admin, 'blaze') == pair, 'callbacks while gamerule disabled', pair)
        rule(admin, 'doMobSpawning', True)
        await_state(admin, lambda r: r['admitted'] == 3, 'admit blaze')
        rule(admin, 'doMobSpawning', False)
        final = state(admin)
        verify_wire(bots, final, TYPES)
        print('PASS Nether brick blaze and both inclusive Y endpoints', final, flush=True)
        return final


def check_save(out):
    record = struct.Struct('<i7d2fiiBiiHBBHHH16s')
    for dim, env, folder in ((1, 'NETHER', 'DIM-1'), (2, 'THE_END', 'DIM1')):
        body = (out / 'world' / folder / 'mobs.dat').read_bytes()
        expected = sorted((kind.lower(), wire) for kind, (world, wire, _) in TYPES.items() if world == env)
        check(body[:8] == b'MCMOBS5\n' and struct.unpack_from('<iI', body, 8) == (dim, len(expected))
              and zlib.crc32(body[:-4]) == struct.unpack_from('<I', body, len(body) - 4)[0],
              'persistence header or CRC', env)
        off, found = 16, []
        for _ in expected:
            size, = struct.unpack_from('<H', body, off)
            off += 2
            key = body[off:off + size].decode('utf8')
            off += size
            fields = record.unpack_from(body, off)
            off += record.size
            check(fields[17] == 1, 'saved source must be natural', key, fields)
            found.append((key, fields[0]))
        check(sorted(found) == expected and off == len(body) - 4, 'saved mob set', env, found)


def reload_world(out, args):
    # Replay the saved gamerule, without the explicit startup override.
    with server(out, args, 'reload', ADMIN, MCCHAJIAN_MOBS_SPAWN_FAST='1') as (admin, join):
        bots = {'NORMAL': admin}
        for env, name in USERS.items():
            bot = bots[env] = join(name)
            fp.wait_initial_sync(bot)
            packet = check(bot.wait_packet(lambda p: p[0] == 0x30, 15, 0), 'join', env)
            check(parse_join_dim(packet[1]) == WORLDS[env], 'rejoin dimension', env)
        row = await_state(admin, lambda r: len(r['actors']) == len(TYPES), 'restored actors')
        verify_wire(bots, row, TYPES, restart=True)
        check(row['root'] == row['nether'] == row['end'] == row['admitted'] == 0 and not row['births'],
              'reload fired new spawn events', row)
        print('PASS restored NATURAL actors and target-dimension Join Game, no fresh events', row, flush=True)
        return row


def normal_range(out, args):
    # A separate fixture keeps the annulus and its actors independent of
    # both the close-range chambers and the checked reload above.
    normal = stage(args, 'natural-range', ADMIN)
    shutil.copytree(out / 'plugins', normal / 'plugins')
    shutil.copyfile(out / 'tools/codegen/deps-cp.txt', normal / 'tools/codegen/deps-cp.txt')
    with server(normal, args, 'range', ADMIN, MCCHAJIAN_MOBS_DIAG='1') as (admin, join):
        rule(admin, 'doMobSpawning', False)
        bots = {'NORMAL': admin}
        for env, name in USERS.items():
            bot = bots[env] = join(name)
            fp.wait_initial_sync(bot)
            enter(admin, bot, env, fast=False)
        state(admin, 'pair')
        rule(admin, 'doMobSpawning', True)
        await_state(admin, lambda r: r['admitted'] == 2, 'natural 20-tick spawns')
        rule(admin, 'doMobSpawning', False)
        row = state(admin)
        verify_wire(bots, row, ('ZOMBIFIED_PIGLIN', 'ENDERMAN'), fast=False)
    log = (normal / 'range.log').read_text(encoding='utf8', errors='replace')
    ticks = [int(tick) for tick in re.findall(r'\[mobs\] natural spawn tick=(\d+)', log)]
    check(len(ticks) == 2 and all(tick % 20 == 0 for tick in ticks), 'spawn cadence', ticks)
    print('PASS default 14..40 range, both dimensions, 20-tick cadence', ticks, row, flush=True)
    return dict(directory=normal.name, ticks=ticks, state=row)


def ghast(out, args):
    """A room tall enough for piglins, then one for floating 4x4 targets."""
    hunt = stage(args, 'natural-ghast', ADMIN)
    shutil.copytree(out / 'plugins', hunt / 'plugins')
    shutil.copyfile(out / 'tools/codegen/deps-cp.txt', hunt / 'tools/codegen/deps-cp.txt')
    with server(hunt, args, 'ghast', ADMIN, **FAST) as (admin, join):
        rule(admin, 'doMobSpawning', False)
        bot = join(USERS['NETHER'])
        fp.wait_initial_sync(bot)
        enter(admin, bot, 'NETHER')
        # Use the same solid exterior as the veto tests, widened for all
        # rounded sample sites and the 4x4 body. The lower floor is stone.
        fill(admin, 'NETHER', '-3 93 -3 19 113 19', 'stone hollow')
        fill(admin, 'NETHER', '-2 94 -2 18 94 18', 'netherrack')
        fill(admin, 'NETHER', '-2 100 -2 18 100 18', 'stone')
        rule(admin, 'doMobSpawning', True)
        low = await_state(admin, lambda r: r['nether'] >= 30, 'low ceiling samples')
        check(low['ghasts'] == 0 and not low['admitted'] and not additions(bot), 'low ceiling', low)
        fill(admin, 'NETHER', '-2 100 -2 18 100 18', 'air')
        veto = await_state(admin, lambda r: r['ghasts'] > 0, 'cancelled ghast candidate')
        check(not veto['actors'] and not additions(bot), 'cancelled ghast leaked', veto)
        state(admin, 'ghast')
        await_state(admin, lambda r: r['admitted'] == 1, 'natural ghast')
        rule(admin, 'doMobSpawning', False)
        row = state(admin)
        wire, = row['actors']
        check(row['actors'][wire] == ['NETHER', 'GHAST', 'NATURAL'], 'wrong species', row)
        x, y, z = map(float, row['births'][wire][2:])
        radius = math.hypot(x - 8.5, z - 8.5)
        check(3 - math.sqrt(.5) <= radius <= 7 + math.sqrt(.5) and y == 97,
              'ghast hover position', row)
        deadline = time.monotonic() + 8
        while not additions(bot):
            check(time.monotonic() < deadline, 'missing ghast Add Entity', bot.error)
            time.sleep(.05)
        first, = additions(bot)
        check((first['id'], first['type']) == (wire, 57) and
              math.dist((first['x'], first['y'], first['z']), (x, y, z)) <= .10001,
              'ghast first step', first, row)
        moved = check(bot.wait_packet(lambda p: p[0] == 0x23 and fp.read_vi(p[1])[0] == wire, 8, 0),
                      'missing ghast movement')
        pos = struct.unpack_from('>ddd', moved[1], fp.read_vi(moved[1])[1])
        check(math.dist((first['x'], first['y'], first['z']), pos) > 1e-6 and
              0 <= pos[0] <= 17 and 95 <= pos[1] <= 109 and 0 <= pos[2] <= 17,
              'invalid ghast movement', pos)
        check(not additions(admin), 'nether ghast leaked to overworld')
    with server(hunt, args, 'ghast-reload', ADMIN, MCCHAJIAN_MOBS_SPAWN_FAST='1') as (admin, join):
        bot = join(USERS['NETHER'])
        fp.wait_initial_sync(bot)
        restored = await_state(admin, lambda r: len(r['actors']) == 1, 'restored ghast')
        check(list(restored['actors'].values()) == [['NETHER', 'GHAST', 'NATURAL']] and
              not restored['births'] and restored['nether'] == 0, 'restored identity', restored)
        wire, = restored['actors']
        check(bot.wait_packet(lambda p: p[0] == 1 and fp.read_vi(p[1])[0] == wire, 8, 0),
              'no restored ghast frame', restored)
        check([(r['id'], r['type']) for r in additions(bot)] == [(wire, 57)] and not additions(admin),
              'restored ghast frame', additions(bot))
    print('PASS natural ghast, low ceiling, veto, flight, dimensions and restart', row, flush=True)
    return dict(initial=row, reloaded=restored, directory=hunt.name)


def warped(out, args):
    # Isolate the biome from the ground material. The same solid netherrack
    # floor must switch from piglins to endermen after the biome cell changes.
    hunt = stage(args, 'natural-warped', ADMIN)
    shutil.copytree(out / 'plugins', hunt / 'plugins')
    with server(hunt, args, 'warped', ADMIN, **FAST) as (admin, join):
        command(admin, '/gamemode creative', 'Creative')
        rule(admin, 'doMobSpawning', False)
        bot = join(USERS['NETHER'])
        fp.wait_initial_sync(bot)
        enter(admin, bot, 'NETHER')
        state(admin, 'warped')
        rule(admin, 'doMobSpawning', True)
        before = await_state(admin, lambda r: r['nether'] >= 12, 'ordinary cavern')
        rule(admin, 'doMobSpawning', False)
        check(not before['births'] and not additions(bot), 'unexpected nether enderman', before)
        command(admin, '/execute in minecraft:the_nether run fillbiome 0 92 0 15 95 15 '
                'minecraft:warped_forest', 'biome entry/entries set')
        command(admin, '/execute in minecraft:the_nether if biome 8 95 8 warped_forest', 'Test passed')
        fill(admin, 'NETHER', '2 97 2 14 97 14', 'bedrock')
        ceiling = state(admin)
        rule(admin, 'doMobSpawning', True)
        low = await_state(admin, lambda r: r['root'] >= ceiling['root'] + 12, 'low ceiling')
        check(low['nether'] == ceiling['nether'] and not additions(bot), 'no headroom', low)
        fill(admin, 'NETHER', '2 97 2 14 97 14', 'air')
        row = await_state(admin, lambda r: r['admitted'] == 1, 'warped forest enderman')
        rule(admin, 'doMobSpawning', False)
        wire, = row['births']
        env, kind, x, y, z = row['births'][wire]
        check(row['actors'] == {wire: ['NETHER', 'ENDERMAN', 'NATURAL']} and
              (env, kind, float(y)) == ('NETHER', 'ENDERMAN', 95) and
              2 < float(x) < 15 and 2 < float(z) < 15, 'warped birth', row)
        check(bot.wait_packet(lambda p: p[0] == 1 and fp.read_vi(p[1])[0] == wire, 8, 0),
              'missing warped forest enderman', row)
        check([(r['id'], r['type']) for r in additions(bot)] == [(wire, 41)] and not additions(admin),
              'warped actor wire', additions(bot))
        print('PASS warped biome, three-block clearance and natural Nether enderman', row, flush=True)
        return row


def overworld(out, args):
    # Start in a fresh overworld and admit just one natural enderman. An End
    # visit must not be a prerequisite for obtaining a pearl.
    hunt = stage(args, 'natural-night', ADMIN)
    shutil.copytree(out / 'plugins', hunt / 'plugins')
    with server(hunt, args, 'night', ADMIN, **FAST) as (admin, _):
        command(admin, '/gamemode survival', 'Survival')
        command(admin, '/time set 6000', 'Set the time to')
        state(admin, 'hunt')
        rule(admin, 'doMobSpawning', True)
        day = await_state(admin, lambda row: row['root'] >= 12, 'daytime spawns')
        check(day['admitted'] == 0 and not additions(admin), 'daytime enderman', day)
        command(admin, '/time set 18000', 'Set the time to')
        row = await_state(admin, lambda r: r['admitted'] == 1, 'nighttime enderman')
        rule(admin, 'doMobSpawning', False)
        wire, = row['births']
        check(row['actors'] == {wire: ['NORMAL', 'ENDERMAN', 'NATURAL']}, 'night mob', row)
        check([(entry['id'], entry['type']) for entry in additions(admin)] == [(wire, 41)],
              'night wire', additions(admin))
        print('PASS natural overworld enderman before any dimension travel', row, flush=True)
        return row


def main():
    parser = arguments(__doc__)
    parser.add_argument('--deps-cp', type=Path, help='alternate Paper dependency classpath file')
    args = parser.parse_args()
    out = stage(args, 'natural-dimension', ADMIN)
    if args.deps_cp:
        shutil.copyfile(args.deps_cp, out / 'tools/codegen/deps-cp.txt')
    compile_plugin(out, Path(__file__).parent / 'natural-dimension-plugin', 'NaturalDimensionProbe')
    first = exercise(out, args)
    check_save(out)
    reloaded = reload_world(out, args)
    check_save(out)
    result = dict(protocol=774, initial=first, reloaded=reloaded, normal=normal_range(out, args),
                  night=overworld(out, args), ghast=ghast(out, args), warped=warped(out, args))
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', out / 'result.json')


if __name__ == '__main__':
    main()
