"""Protocol 774 survival dragon fight using a real ender eye, melee attacks and portal trips."""
from __future__ import annotations

import json
import math
from pathlib import Path
import shutil
import struct
import time
import zlib

import functional_probe as fp
from command_probe import decode_block_updates, decode_set_health, wait_until
from dimension_probe import parse_join_dim, parse_respawn, parse_sync_pos
from mob_probe import parse_add_entity, parse_remove, parse_sync_position
from paper_probe_host import arguments, command, compile_plugin, server, stage
from player_death_probe import orb_values
from worldgen_probe import leveldat_seed, parse_chunk_payload, section_state

ADMIN = 'DragonWitness'
ENTRIES = {'DragonNorth': (6.5, -59, 6.5), 'DragonSouth': (5.5, -59, 6.5)}
LANDING = (100.5, 50, .5)
EXIT = (1, 64, 0)
PORTAL_STEP = (1.5, 64, .5)
FOOTHOLD = {'DragonNorth': (.5, 65, 3.5), 'DragonSouth': (.5, 65, -2.5)}
SPAWN = (2.5, -59, 2.5)
END = (2, 'minecraft:the_end')
ROOT = (0, 'minecraft:overworld')
# 1.21.11 reports/blocks.json and reports/registries.json.
END_PORTAL = 9267
OBSIDIAN = 3168
BEDROCK = 85
DRAGON_EGG = 9277
CRYSTAL = 45
DRAGON = 43
PERCH = (.5, 67.5, .5)
TITLE = b'entity.minecraft.ender_dragon'
TITLE_NBT = b'\x0a\x08\x00\x09translate' + struct.pack('>H', len(TITLE)) + TITLE + b'\0'


def check(ok, *context):
    if not ok:
        raise AssertionError(context)
    return ok


def prepare(admin, join, *, restart):
    fp.wait_initial_sync(admin)
    command(admin, '/gamerule doMobSpawning false', 'is now set to: false')
    if not restart:
        command(admin, '/setworldspawn 2 -59 2', 'Set the world spawn point to')
        # A 5x5 frame with deliberately one missing eye. Activation must come
        # from the survival player's Use Item On, never a direct portal edit.
        for i in (5, 6, 7):
            for x, z, face in ((4, i, 'east'), (8, i, 'west'), (i, 4, 'south'), (i, 8, 'north')):
                eye = 'false' if (x, z) == (8, 6) else 'true'
                command(admin, f'/setblock {x} -59 {z} end_portal_frame[facing={face},eye={eye}]',
                        'Changed the block')
        command(admin, '/execute if block 6 -59 6 air', 'Test passed')
    else:
        command(admin, '/execute if block 6 -59 6 end_portal', 'Test passed')
    players = []
    for name in ENTRIES:
        bot = join(name)
        fp.wait_initial_sync(bot)
        game = check(bot.wait_packet(lambda p: p[0] == 0x30, 10, 0), 'join', name)
        check(parse_join_dim(game[1]) == ROOT, 'join dimension', name)
        if not restart:
            command(admin, '/gamemode survival ' + name, 'Survival')
            command(admin, f'/effect give {name} resistance 240 4', 'Applied effect')
            command(admin, f'/effect give {name} strength 240 1', 'Applied effect')
            item = 'ender_eye' if not players else 'netherite_sword'
            command(admin, f'/item replace entity {name} weapon.mainhand with {item}', 'Replaced')
        command(admin, f'/execute if entity @a[name={name},gamemode=survival]', 'Test passed')
        players.append(bot)
    starts = {bot.name: len(bot.packets) for bot in players}
    for bot in players:
        x, y, z = ENTRIES[bot.name]
        command(admin, f'/tp {bot.name} {x} {y} {z}', 'Teleported')
        check(bot.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == (x, y, z),
                              10, starts[bot.name]), 'position at entrance', bot.name)
        bot.move(x, y, z)
    if not restart:
        first = players[0]
        mark = len(first.packets)
        first.use_item_on(8, -59, 6, 1, 1)
        inside = {(x, -59, z) for x in (5, 6, 7) for z in (5, 6, 7)}
        check(wait_until(lambda: inside <= decode_block_updates(first.packets, mark).keys(), 10),
              'missing 3x3 portal activation', decode_block_updates(first.packets, mark))
        updates = decode_block_updates(first.packets, mark)
        check(all(updates[cell] == END_PORTAL for cell in inside), 'portal state IDs', updates)
        command(admin, '/execute if block 8 -59 6 end_portal_frame[facing=west,eye=true] '
                       'if block 6 -59 6 end_portal', 'Test passed')
        command(admin, f'/item replace entity {first.name} weapon.mainhand with netherite_sword', 'Replaced')
        for bot in players:
            command(admin, f'/enchant {bot.name} sharpness 5', 'Applied enchantment')
    for bot in players:
        transfer(bot, starts[bot.name], END, LANDING)
        check_platform(bot, starts[bot.name])
    for bot in players:
        goto(admin, bot, FOOTHOLD[bot.name])
        check_podium(bot, starts[bot.name], restart)
    print('PASS survival arrival through', 'saved portal' if restart else 'player-activated portal',
          [bot.name for bot in players], flush=True)
    return players


def transfer(bot, start, target, dest):
    response = check(bot.wait_packet(lambda p: p[0] == 0x50, 20, start),
                     'portal transfer', bot.name, target, bot.error)
    check(parse_respawn(response[1]) == target, 'respawn', bot.name, target, parse_respawn(response[1]))
    check(bot.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == dest, 15, start),
          'wrong arrival', bot.name, dest)
    # Coordinates can alias a previous dimension. Only packets following
    # Respawn can describe the target's terrain.
    mark = bot.packets.index(response, start) + 1
    chunk = chunk_at(bot, mark, dest[0], dest[2])
    check(sum(p[0] == 0x50 for p in bot.packets[start:]) == 1, 'unexpected second transfer', bot.name)
    return chunk


def goto(admin, bot, point):
    x, y, z = point
    mark = len(bot.packets)
    command(admin, f'/execute in the_end run tp {bot.name} {float(x)} {float(y)} {float(z)}', 'Teleported')
    check(bot.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == point, 20, mark),
          'server teleport', bot.name, point, bot.error)
    bot.move(*point)


def chunk_at(bot, start, x, z):
    coords = struct.pack('>ii', math.floor(x) >> 4, math.floor(z) >> 4)
    packet = check(bot.wait_packet(lambda p: p[0] == 0x2c and p[1][:8] == coords, 25, start),
                   'target chunk not sent', bot.name, x, z, bot.error)
    return packet[1]


def end_state(chunk, x, y, z):
    check((chunk['cx'], chunk['cz']) == (x >> 4, z >> 4), 'wrong End chunk', x, z)
    return section_state(chunk, y >> 4, y & 15, z & 15, x & 15)


def check_platform(bot, start):
    for z0 in (-2, 0):
        body = chunk_at(bot, start, 100, z0)
        chunk = parse_chunk_payload(body, section_count=16)
        for z in range(z0, 0 if z0 < 0 else 3):
            for x in range(98, 103):
                column = [end_state(chunk, x, y, z) for y in range(49, 53)]
                check(column == [OBSIDIAN, 0, 0, 0], 'End landing platform clearance', x, z, column)


def check_podium(bot, start, opened):
    # Only inspect a chunk sent for this visit. The same (0,0) is also
    # present in the overworld and contains the players' entrance frame.
    start = max((i+1 for i in range(start, len(bot.packets)) if bot.packets[i][0] == 0x50), default=start)
    chunk = parse_chunk_payload(chunk_at(bot, start, 0, 0), section_count=16)
    column = [end_state(chunk, 0, y, 0) for y in range(64, 69)]
    check(column == [BEDROCK] * 4 + [DRAGON_EGG if opened else 0], 'podium column', column)
    portal = end_state(chunk, *EXIT)
    check(portal == (END_PORTAL if opened else 0), 'wrong End exit in chunk', portal, opened)


def resume(admin, join):
    players = []
    for name in ENTRIES:
        bot = join(name)
        fp.wait_initial_sync(bot)
        game = check(bot.wait_packet(lambda p: p[0] == 0x30, 10, 0), 'resume join', name)
        check(parse_join_dim(game[1]) == END and bot.pos == FOOTHOLD[name], 'lost active battle', name, bot.pos)
        check_podium(bot, 0, False)
        command(admin, f'/execute in the_end if entity @a[name={name},gamemode=survival]', 'Test passed')
        command(admin, f'/effect give {name} resistance 260 4', 'Applied effect')
        command(admin, f'/effect give {name} strength 260 1', 'Applied effect')
        players.append(bot)
    return players


def dragons(bot):
    return [entity for pid, body, _ in bot.packets if pid == 1 and
            (entity := parse_add_entity(body))['type'] == DRAGON]


def metadata(bot, eid):
    # 774 Entity defines 8 accessors, LivingEntity 7, Mob 1. The dragon's
    # phase is the next VarInt. Require the exact serializer for each entry.
    health, phases = [], []
    for pid, body, _ in bot.packets:
        if pid != 0x61:
            continue
        entity, off = fp.read_vi(body)
        if entity != eid:
            continue
        seen = set()
        while body[off] != 255:
            key = body[off]
            check(key not in seen, 'duplicate metadata', key, body.hex())
            seen.add(key)
            codec, off = fp.read_vi(body, off + 1)
            if (key, codec) == (9, 3):
                value, = struct.unpack_from('>f', body, off)
                check(0 <= value <= 200, 'invalid dragon health', value)
                if not health or value != health[-1]:
                    health.append(value)
                off += 4
            elif (key, codec) == (16, 1):
                phase, off = fp.read_vi(body, off)
                check(0 <= phase <= 10, 'invalid phase', phase)
                if not phases or phase != phases[-1]:
                    phases.append(phase)
            elif (key, codec) == (0, 0):
                off += 1
            else:
                raise AssertionError(('dragon metadata', key, codec, body.hex()))
        check(off + 1 == len(body), 'trailing metadata', body.hex())
    return health, phases


def bars(bot):
    identity, progress, removed = None, [], False
    for pid, body, _ in bot.packets:
        if pid != 0x09:
            continue
        op, data = body[16], body[17:]
        check(not removed, 'bar packet after REMOVE', bot.name, body.hex())
        if op == 0:
            check(identity is None and body[:16] != bytes(16) and data[:-7] == TITLE_NBT and
                  data[-3:] == bytes((0, 0, 6)), 'ADD title/color/style/music/fog', bot.name, body.hex())
            identity = body[:16].hex()
            value, = struct.unpack('>f', data[-7:-3])
        else:
            check(identity == body[:16].hex(), 'wrong bar UUID', bot.name, body.hex())
            if op == 1:
                check(not data, 'REMOVE payload', body.hex())
                removed = True
                continue
            check(op == 2 and len(data) == 4, 'UPDATE_PROGRESS', bot.name, body.hex())
            value, = struct.unpack('>f', data)
        # A cancelled fatal event can increase progress. inspect_fight checks
        # every value against the authoritative entity health stream.
        check(0 <= value <= 1 and (not progress or value != progress[-1]),
              'duplicate or invalid boss progress', bot.name, progress, value)
        progress.append(value)
    return identity, progress, removed


def trajectory(bot, eid):
    return [tuple(pos[k] for k in 'xyz') for pid, body, _ in bot.packets
            if pid == 0x23 and (pos := parse_sync_position(body))['id'] == eid]


def despawns(bot, eid):
    return sum(eid in parse_remove(body) for pid, body, _ in bot.packets if pid == 0x4b)


def quiet(bot):
    check(not dragons(bot) and bars(bot) == (None, [], False), 'unexpected dragon or bar', bot.name)


def legacy_random(seed):
    """Independent java.util.Random.next(32) oracle for SpikeFeature / gateway order."""
    seed ^= 0x5deece66d
    while True:
        seed = (seed * 0x5deece66d + 11) & ((1 << 48) - 1)
        yield seed >> 16


def shuffled(seed, count):
    rng = legacy_random(seed)
    values = list(range(count))
    for n in range(count, 1, -1):
        draw = next(rng) >> 1
        if n & (n - 1):
            while draw - draw % n + (n - 1) >= 1 << 31:
                draw = next(rng) >> 1
            i = draw % n
        else:
            i = (draw * n) >> 31
        values[i], values[n-1] = values[n-1], values[i]
    return values


def ring(index, count, radius):
    angle = 2 * (-math.pi + math.pi / count * index)
    return math.floor(radius * math.cos(angle)), math.floor(radius * math.sin(angle))


def pillars(seed):
    rng = legacy_random(seed)
    next(rng)
    for i, j in enumerate(shuffled(next(rng) & 65535, 10)):
        x, z = ring(i, 10, 42)
        yield (x, 76 + 3*j, z), 2 + j//3, j in (1, 2)


def gates(seed, number):
    i = shuffled(seed, 20)[-number]
    x, z = ring(i, 20, 96)
    ox, oz = ring(i, 20, 1024)
    return (x, 75, z), (ox, 65, oz)


def crystal_spawns(bot, start=0, *, active=False):
    spawned = {}
    for pid, body, _ in bot.packets[start:]:
        if active and pid == 0x4b:
            for wire in parse_remove(body):
                spawned.pop(wire, None)
        if active and pid == 0x50:
            spawned.clear()
        if pid != 1:
            continue
        entity = parse_add_entity(body)
        if entity['type'] == CRYSTAL:
            pos = (entity['x'] - .5, entity['y'] - 1, entity['z'] - .5)
            check(all(map(float.is_integer, pos)) and entity['data'] == 0 and entity['id'] > 0,
                  'crystal spawn', entity)
            check(not active or entity['id'] not in spawned, 'duplicate crystal', entity['id'])
            spawned[entity['id']] = tuple(map(int, pos))
    return spawned


def live_crystals(bot, start=0):
    return crystal_spawns(bot, start, active=True)


def crystal_meta(bot, wire, start=0):
    rows = []
    for pid, body, _ in bot.packets[start:]:
        if pid != 0x61:
            continue
        eid, off = fp.read_vi(body)
        if eid != wire:
            continue
        fields = {}
        while body[off] != 255:
            key = body[off]
            codec, off = fp.read_vi(body, off+1)
            check(key not in fields, 'duplicate crystal metadata', key, body.hex())
            if (key, codec) == (8, 11):
                check(body[off] in (0, 1), 'beam present flag', body.hex())
                present = body[off]
                fields[key] = fp.unpack_block_pos(struct.unpack_from('>q', body, off+1)[0]) if present else None
                off += 1 + 8*present
            elif (key, codec) == (9, 8):
                check(body[off] in (0, 1), 'show bottom', body.hex())
                fields[key] = bool(body[off])
                off += 1
            elif (key, codec) == (0, 0):
                fields[key] = body[off]
                off += 1
            else:
                raise AssertionError(('crystal metadata', wire, key, codec, body.hex()))
        check(off + 1 == len(body), 'trailing crystal metadata', body.hex())
        rows.append(fields)
    return rows


def check_pillars(bot, seed):
    expected = {base for base, _, _ in pillars(seed)}
    check(wait_until(lambda: set(live_crystals(bot).values()) == expected, 10),
          'wrong starting crystal positions', bot.name, expected, live_crystals(bot))
    live = live_crystals(bot)
    check(len(live) == 10, 'wrong crystal count', bot.name, live)
    for wire in live:
        rows = crystal_meta(bot, wire)
        check(all(row.get(9, True) and row.get(8) is None for row in rows),
              'unexpected initial tower beams/bases', wire, rows)
    chunks = {}
    start = max((i+1 for i, p in enumerate(bot.packets) if p[0] == 0x50), default=0)

    def state(x, y, z):
        key = x >> 4, z >> 4
        if key not in chunks:
            chunks[key] = parse_chunk_payload(chunk_at(bot, start, x, z), section_count=16)
        return end_state(chunks[key], x, y, z)

    for (x, y, z), radius, cage in pillars(seed):
        cap, fire = state(x, y, z), state(x, y+1, z)
        check(cap == BEDROCK and 3174 <= fire <= 3685, 'tower cap/fire', x, y, z, cap, fire,
              decode_block_updates(bot.packets, start).get((x, y+1, z)))
        for dx in range(-radius, radius+1):
            for dz in range(-radius, radius+1):
                solid = dx*dx + dz*dz <= radius*radius + 1
                check(state(x+dx, y-1, z+dz) == (OBSIDIAN if solid else 0), 'column radius', x, z, dx, dz)
        for dx in range(-2, 3):
            for dz in range(-2, 3):
                for height in range(4):
                    bars = cage and (abs(dx) == 2 or abs(dz) == 2 or height == 3)
                    # Reports/blocks.json has 32 consecutive iron bar states.
                    check((7757 <= state(x+dx, y+height, z+dz) <= 7788) == bars,
                          'crystal cage', x, y, z, dx, height, dz)
    return live


def check_exit(admin, opened):
    material = 'end_portal' if opened else 'air'
    egg = 'dragon_egg' if opened else 'air'
    command(admin, '/execute in the_end if block 0 64 0 bedrock if block 0 67 0 bedrock '
                   f'if block 0 68 0 {egg} if block 1 64 0 {material}', 'Test passed')


def attack(bot, target):
    bot.send(0x19, fp.vi(target) + fp.vi(1) + b'\0')


def paper(admin, operation='state', **expected):
    reply = command(admin, '/dragonprobe ' + operation, 'DB ').decode('utf8', 'replace')
    row = dict(item.split('=', 1) for item in reply.split('DB ', 1)[1].split(' end', 1)[0].split())
    check(row.get('errors') == '-', 'Paper state', row)
    for key, value in expected.items():
        check(row.get(key) == str(value), 'Paper state mismatch', key, value, row)
    return row


def paper_active(admin, operation, eid, hp, spawns, attempts):
    row = paper(admin, operation, wire=eid, hp=hp, max='200.0', previous='false', portal='0,64,0',
                bar='true', parts=8, origin='DEFAULT', viewers=','.join(sorted(ENTRIES)),
                spawns=spawns, attempts=attempts, vetoes=attempts, healing=10, gateways=0, crystals=0)
    check(math.isclose(float(row['progress']), hp / 200, abs_tol=1e-6), 'Paper bar progress', row)
    return row


def paper_defeated(admin, *, restart):
    row = paper(admin, wire=0, hp=0, max=0, phase='-', previous='true', portal='0,64,0', bar='false',
                parts=0, viewers='-', spawns=0, lastValid='false', attempts=0 if restart else 2,
                vetoes=0 if restart else 1, xp=-1 if restart else 37, initial=-1 if restart else 12000,
                gateways=1, crystals=0, healing=10)
    check(float(row['progress']) == 0 and (row['killer'] == '-' if restart else row['killer'] in ENTRIES),
          'post-death progress or killer', row)
    return row


def inspect_breath(bot):
    """Check the vanilla 774 layouts and match shots to impacts and clouds."""
    balls, clouds, shots, impacts = {}, {}, [], []
    for pid, body, _ in bot.packets:
        if pid == 1:
            entity = parse_add_entity(body)
            if entity['type'] == 37:
                balls[entity['id']] = []
            if entity['type'] == 3:
                clouds[entity['id']] = (entity, [])
        elif pid == 0x2d:
            code, packed, data, global_event = struct.unpack('>iqiB', body)
            if code in (1017, 2006):
                check(not global_event and data == int(code == 2006), 'fireball effect', body.hex())
                (shots if code == 1017 else impacts).append(fp.unpack_block_pos(packed))
        elif pid == 0x23:
            wire, off = fp.read_vi(body)
            if wire in balls:
                state = struct.unpack_from('>6dffB', body, off)
                check(not state[-1] and all(map(math.isfinite, state)), 'fireball movement', wire, state)
                balls[wire].append(state[:6])
        elif pid == 0x61:
            wire, off = fp.read_vi(body)
            if wire in clouds:
                # Entity data slots 8/3 radius, 9/8 waiting, 10/16 particle.
                # Registry entry 8 (dragon_breath) has a float power, unlike
                # the legacy simple particle of the same name.
                row = struct.unpack('>BBfBBBBBBfB', body[off:])
                check(row[:2] == (8, 3) and row[3:5] == (9, 8) and row[5] in (0, 1) and
                      row[6:] == (10, 16, 8, 1., 255), 'breath metadata', wire, row)
                clouds[wire][1].append((row[2], row[5]))
    check(balls and len(shots) == len(impacts) == len(balls), 'missing fireball or impact', shots, impacts)
    for (wire, route), shot in zip(balls.items(), shots):
        check(despawns(bot, wire) == 1 and len(route) >= 2 and
              tuple(map(math.floor, route[0][:3])) == shot and
              math.isclose(math.hypot(*route[0][3:]), .1), 'fireball launch', wire, shot, route[:1])
        for before, after in zip(route, route[1:]):
            speed = (math.hypot(*before[3:]) + .1) * .95
            check(math.isclose(math.hypot(*after[3:]), speed, rel_tol=1e-6) and
                  math.dist(after[:3], [a + v for a, v in zip(before[:3], after[3:])]) < 1e-6,
                  'fireball acceleration', wire, before, after)
    perched = splash = 0
    for wire, (entity, rows) in clouds.items():
        check(rows and rows[0][1] == 1 and despawns(bot, wire) == 1, 'waiting cloud lifecycle', wire, rows[:1])
        if rows[0][0] == 5.:
            check(entity['x'] == .5 and entity['z'] == -9.5 and all(r == 5. for r, _ in rows),
                  'perch cloud', entity, rows[:2])
            perched += 1
        else:
            check(rows[0][0] == 3. and rows[-1][1] == 0 and rows[-1][0] > 3. and
                  all(math.isclose(b-a, 4/600, abs_tol=5e-7)
                      for (a, _), (b, _) in zip(rows, rows[1:]) if b != a),
                  'expanding impact cloud', wire, rows[:2], rows[-2:])
            splash += 1
    check(perched and splash == len(impacts), 'breath cloud count', perched, splash)
    return dict(fireballs=len(balls), perch_clouds=perched, impact_clouds=splash)


def inspect_fight(bot, eid, bar, initial, events, breath):
    check(len(dragons(bot)) == 1 and despawns(bot, eid) == 1, 'duplicate or missing dragon', bot.name)
    check(not any(eid < fp.read_vi(body)[0] <= eid + 8 for pid, body, _ in bot.packets if pid == 1),
          'dragon part leaked as separate Add Entity or reused', bot.name)
    health, phases = metadata(bot, eid)
    increases = [(a, b) for a, b in zip(health, health[1:]) if b > a]
    healing = [(a, b) for a, b in increases if b == min(a + 1, 200)]
    veto = [(a, b) for a, b in increases if 0 < a <= 5.25 and b == 40]
    check(health[0] == initial and len(health) >= 3 and healing and len(veto) == int(events) and
          len(increases) == len(healing) + len(veto), 'unexpected damage, healing or veto', bot.name, health)
    cycle = [6, 7, 5, 4, 0, 1, 0, 3, 6]
    check(phases[:9] == cycle or (not breath and phases[:5] == [6, 4, 0, 3, 6]),
          'perch, takeoff, circle, land, perch', bot.name, phases)
    route = trajectory(bot, eid)
    orbit = [(x, y, z) for x, y, z in route if math.isclose(math.hypot(x - .5, z - .5), 33)]
    check(PERCH in route and orbit and min(y for x, y, z in orbit) < 93 and
          max(y for x, y, z in orbit) > 100 and
          all(math.isclose(y, 96.5 + 8 * (x-.5) * (z-.5) / 33**2, abs_tol=1e-5) for x, y, z in orbit),
          'incomplete flight', bot.name, orbit[:3])
    identifier, progress, removed = bars(bot)
    check(identifier == bar and removed and math.isclose(progress[0], initial / 200, abs_tol=1e-6)
          and len(progress) >= 3,
          'bar lifecycle', bot.name, identifier, progress, removed)
    check(len(health) == len(progress) or
          (health[-1] == 0 and len(health) == len(progress) + 1),
          'health and progress count', bot.name, health, progress)
    check(all(math.isclose(hp / 200, value, abs_tol=1e-6) for hp, value in zip(health, progress)),
          'health and progress disagreement', bot.name, health, progress)
    statuses = [body[4] for pid, body, _ in bot.packets if pid == 0x22 and
                struct.unpack_from('>i', body)[0] == eid]
    check(2 in statuses and statuses.count(3) == 1, 'root hurt/death', bot.name, statuses)
    check(all(hp > 0 for hp in decode_set_health(bot.packets, 0)), 'unexpected player death', bot.name)
    changes = decode_block_updates(bot.packets, 0)
    check(changes.get(EXIT) == END_PORTAL and changes.get((0, 68, 0)) == DRAGON_EGG,
          'missing portal or first egg update', bot.name)
    rewards = orb_values(bot, 0)
    # The host splits the normal 12000 XP award using Paper denominations.
    expected = [37] if events else [1, 73, 149, 617, 1237, 9923]
    check(len({wire for wire, _ in rewards}) == len(expected) and
          sorted(value for _, value in rewards) == expected,
          'experience orb value or duplicate reward', bot.name, rewards)
    # The death sequence rises 19.9 blocks. Emitting XP at the initial
    # position wedges orbs in the new bedrock pillar or first dragon egg.
    launches = [parse_add_entity(body) for pid, body, _ in bot.packets
                if pid == 1 and fp.read_vi(body)[0] in dict(rewards)]
    check(len(launches) == len(expected) and all(abs(orb['y'] - route[-1][1]) < 1.
          for orb in launches), 'XP did not follow final death position', route[-1], launches)
    return dict(health=health, progress=progress, phases=phases, positions=len(route), heals=len(healing),
                breath=inspect_breath(bot) if breath else None,
                reward=sum(expected), orbs=sorted(rewards))


def fight(admin, players, initial, events, breath=False):
    check(wait_until(lambda: all(dragons(b) for b in players), 8), 'no dragon', [dragons(b) for b in players])
    first, second = players
    dragon, = dragons(first)
    eid = dragon['id']
    check(eid > 0 and dragon['data'] == 0 and dragons(second) == [dragon],
          'not one shared dragon', dragon, dragons(second))
    check(wait_until(lambda: all(bars(b)[1] and all(metadata(b, eid)) for b in players), 8),
          'no initial metadata/bar', [metadata(b, eid) for b in players])
    bar = bars(first)[0]
    for bot in players:
        identity, progress, removed = bars(bot)
        hp, phases = metadata(bot, eid)
        check(hp == [initial] and phases in ([6], [6, 7]) and identity == bar and not removed and
              len(progress) == 1 and math.isclose(progress[0], initial / 200, abs_tol=1e-6),
              'initial phase/health/progress', bot.name, metadata(bot, eid), bars(bot))
    quiet(admin)
    check_exit(admin, False)
    if events:
        row = paper_active(admin, 'rewrite' if initial == 200 else 'veto', eid, initial,
                           int(initial == 200), 0)
        # The command can cross the transition from searching to roaring.
        # In that case require the exact event and both observers' metadata.
        search, roar = 'SEARCH_FOR_BREATH_ATTACK_TARGET', 'ROAR_BEFORE_ATTACK'
        if row['phase'] == roar:
            check(row['from'] == search and row['to'] == roar and row['changes'] == '1'
                  and row['phaseVetoes'] == '0', 'Paper perch transition', row)
            check(wait_until(lambda: all(metadata(b, eid)[1][:2] == [6, 7] for b in players), 3),
                  'perch transition was not delivered', [metadata(b, eid) for b in players])
        else:
            check(row['phase'] == search, 'Paper perch phase', row)
    # At yaw 0 the head is 6.5 blocks north of the root. Neither this
    # out-of-reach head swing nor a body swing in the overworld can hit.
    attack(first, eid + 1)
    attack(admin, eid + 3)
    time.sleep(.7)
    check(metadata(first, eid)[0] == [initial] and len(bars(first)[1]) == 1, 'invalid swing did damage')
    if events:
        paper(admin, hits=0, rewrites=0, attempts=0)
    print('PASS shared dragon, distant head and wrong-world body rejected', eid, bar, initial,
          flush=True)
    deadline = time.monotonic() + 250
    attempts = 0
    veto = dying = None
    while not despawns(first, eid):
        hp, phases = metadata(first, eid)
        check(time.monotonic() < deadline and all(b.is_alive() and not b.kicked for b in players),
              'battle timed out or player disconnected', hp, phases, [b.error for b in players])
        if events and veto is None and len(hp) > 1 and hp[-1] == 40 and hp[-2] < 40:
            veto = paper_active(admin, 'xp', eid, 40., 0, 1)
            check(veto['killer'] in ENTRIES and veto['xp'] == veto['initial'] == '12000' and
                  veto['lastValid'] == 'true', 'death veto', veto)
            check_exit(admin, False)
            for bot in players:
                check(not despawns(bot, eid) and not bars(bot)[2] and not orb_values(bot, 0)
                      and EXIT not in decode_block_updates(bot.packets, 0), 'veto side effect', bot.name)
            print('PASS veto restored 40 HP without death, portal opening or XP', flush=True)
        if bars(first)[2] or hp[-1] == 0:
            if dying is None:
                dying = time.monotonic()
                check_exit(admin, False)
                for bot in players:
                    check(not despawns(bot, eid) and not orb_values(bot, 0),
                          'rewards or removal before death animation', bot.name)
            time.sleep(.1)
            continue
        if phases[-1] not in (5, 6, 7):
            time.sleep(.08)
            continue
        # Each player has time to recharge a sword while the other swings.
        attack(players[attempts % 2], eid + 3)
        attempts += 1
        time.sleep(.60)
        if attempts == 1:
            check(wait_until(lambda: len(metadata(first, eid)[0]) > 1, 2), 'body attack rejected')
            damage = initial - metadata(first, eid)[0][1]
            # Fully charged netherite sword 8 + Strength II 6 + Sharpness V 3.
            # The plugin sees post-part damage and can replace it without a
            # second body reduction when the decision returns to the host.
            base = 17 / 4 + 1
            rewrite = events and initial == 200
            check(math.isclose(damage, 13 if rewrite else base, abs_tol=1e-5), 'body damage', damage)
            if events:
                row = paper(admin, hits=1, rewrites=int(rewrite))
                check(float(row['lastBase']) == base and float(row['lastFinal']) == damage and
                      (not rewrite or float(row['rewrittenBase']) == base), 'plugin body damage', row)
            if initial == 200:
                # Stop with a wounded, live dragon and both players in the End.
                wounded = initial - damage
                check(wait_until(lambda: all(metadata(bot, eid)[0] == [initial, wounded] and
                      math.isclose(bars(bot)[1][-1], wounded / 200, abs_tol=1e-6)
                      for bot in players), 3), 'wound not shared with both players')
                return wounded
    check(dying is not None and time.monotonic() - dying > 8, 'missing 200-tick death animation', dying)
    check(wait_until(lambda: all(despawns(b, eid) and bars(b)[2] for b in players), 8),
          'missing entity or boss bar cleanup')
    check_exit(admin, True)
    snapshots = [inspect_fight(b, eid, bar, initial, events, breath) for b in players]
    check(snapshots[0] == snapshots[1], 'player views disagree', snapshots)
    quiet(admin)
    adjudication = {}
    if events:
        check(veto, 'veto not observed')
        adjudication = dict(veto=veto, death=paper_defeated(admin, restart=False))
    print('PASS body attacks, flight, shared health, boss cleanup and opened exit', attempts,
          'swings, XP', snapshots[0]['reward'], flush=True)
    return dict(entity=eid, bar=bar, body_attacks=attempts, **adjudication, **snapshots[0])


def return_home(admin, players, *, fallback):
    if fallback:
        # A normal first base often puts a furnace right at the saved spawn.
        command(admin, '/setblock 2 -59 2 furnace', 'Changed the block')
    starts = {bot.name: len(bot.packets) for bot in players}
    for bot in players:
        goto(admin, bot, PORTAL_STEP)
    for bot in players:
        dest = (SPAWN[0], SPAWN[1]+1, SPAWN[2]) if fallback else ENTRIES[bot.name]
        transfer(bot, starts[bot.name], ROOT, dest)
        bot.move(*dest)
    if fallback:
        command(admin, '/execute if block 2 -59 2 furnace if block 2 -58 2 air if block 2 -57 2 air',
                'Test passed')
    else:
        # Stand in the receiving panel beyond both the transfer and dwell timers.
        time.sleep(4.75)
        for bot in players:
            check(sum(p[0] == 0x50 for p in bot.packets[starts[bot.name]:]) == 1,
                  'idle player bounced back into the End', bot.name)
    for bot in players:
        command(admin, f'/tp {bot.name} 1.5 -59 1.5', 'Teleported')
    print('PASS both players returned to', 'clear floor over the spawn furnace' if fallback else
          'individual portal entry positions', flush=True)


def read_arena(out, dimension=2):
    """Read the isolated fixture's MCMOBS7 generation without using the server codec."""
    data = (out / ('world/DIM1' if dimension == 2 else 'world') / 'mobs.dat').read_bytes()
    check(data.startswith(b'MCMOBS7\n') and zlib.crc32(data[:-4]) == struct.unpack('<I', data[-4:])[0],
          'arena header/CRC', data[:40])
    offset = 8

    def get(fmt):
        nonlocal offset
        decoder = struct.Struct('<' + fmt)
        value = decoder.unpack_from(data, offset)
        offset += decoder.size
        return value

    dim, defeated, count = get('iBI')
    check(dim == dimension and defeated in (0, 1) and count in (0, 1), 'arena dimension/rows', dim, count)
    row = None
    if count:
        check(get('H12s') == (12, b'ender_dragon'), 'unexpected non-dragon record')
        row = get('i7d2fiiBiiHBBHHH16s')
        check(row[0] == DRAGON and row[17] == 5 and not defeated, 'invalid bound dragon', row)
    flags, gateways, phase, elapsed, remaining, size = get('BBBHHH')
    check(flags < 64 and gateways <= 20 and phase <= 5 and remaining <= 200 and size <= 512,
          'arena metadata', flags, gateways, phase, elapsed, remaining, size)
    crystals = {}
    for _ in range(size):
        x, y, z, bits, origin, bx, by, bz = get('iiiBBiii')
        check((x, y, z) not in crystals and bits < 32 and origin <= 2 and (bits & 2 or not (bx or by or bz)),
              'invalid crystal record', x, y, z, bits, origin)
        crystals[x, y, z] = (bits, origin, (bx, by, bz) if bits & 2 else None)
    breaths = []
    if flags & 32:
        count, = get('B')
        check(count and row and not remaining, 'breath without living dragon', count, row)
        for _ in range(count):
            kind, age, radius, *pos = get('BHf6d')
            check(kind in (0, 1, 2) and age < (220, 200, 620)[kind] and
                  all(map(math.isfinite, (radius, *pos))), 'invalid saved cloud or fireball', kind, age, pos)
            breaths.append((kind, age, radius, *pos))
    death = get('dddfi16s16s') if remaining else None
    check(offset == len(data) - 4, 'trailing arena data', len(data), offset)
    return dict(defeated=defeated, row=row, flags=flags, gateways=gateways, phase=phase,
                elapsed=elapsed, remaining=remaining, crystals=crystals, death=death, breaths=breaths)


def check_natural_towers(out, arena):
    seed = leveldat_seed(out / 'world')
    check(arena['crystals'] == {base: (17, 0, None) for base, _, _ in pillars(seed)},
          'natural crystal bases, flags and provenance', arena['crystals'])
    check(arena['phase'] == 5 and arena['elapsed'] == arena['remaining'] == 0, 'unexpected animation', arena)


def check_active(out, wounded):
    arena = read_arena(out)
    check_natural_towers(out, arena)
    check(arena['row'] and not arena['defeated'] and arena['flags'] == 10 and not arena['gateways'],
          'active fight state', arena)
    row = arena['row']
    check(row[0] == DRAGON and row[1:4] == PERCH and row[7] == wounded and row[17] == 5,
          'saved dragon ID/position/health/origin', row)
    print('PASS one persisted active dragon, CRC and actual remaining health', wounded, flush=True)


def check_defeated(out):
    arena = read_arena(out)
    check_natural_towers(out, arena)
    check(arena['defeated'] and not arena['row'] and arena['flags'] == 15 and arena['gateways'] == 1,
          'invalid defeat record', arena)


def main():
    parser = arguments(__doc__)
    parser.add_argument('--breath', action='store_true',
                        help='require full phase sequence, fireball acceleration, impact and cloud data')
    parser.add_argument('--events', action='store_true',
                        help='compile the Paper probe, veto one fatal hit and replace the final XP reward')
    parser.add_argument('--deps-cp', type=Path, help='alternate Paper dependency classpath file')
    args = parser.parse_args()
    out = stage(args, 'dragon-battle', ADMIN)
    if args.deps_cp:
        shutil.copyfile(args.deps_cp, out / 'tools/codegen/deps-cp.txt')
    if args.events:
        compile_plugin(out, Path(__file__).with_name('dragon-plugin'), 'DragonProbe')
    else:
        (out / 'plugins').mkdir()
    with server(out, args, 'battle', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        players = prepare(admin, join, restart=False)
        towers = check_pillars(players[0], leveldat_seed(out / 'world'))
        check(wait_until(lambda: towers == live_crystals(players[1]), 6) and not live_crystals(admin),
              'initial crystal viewers', towers, live_crystals(players[1]), live_crystals(admin))
        wounded = fight(admin, players, 200., args.events)
    check_active(out, wounded)
    with server(out, args, 'resume', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        players = resume(admin, join)
        result = fight(admin, players, wounded, args.events, args.breath)
        return_home(admin, players, fallback=True)
    check_defeated(out)
    with server(out, args, 'reload', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        players = prepare(admin, join, restart=True)
        check_exit(admin, True)
        if args.events:
            paper_defeated(admin, restart=True)
        return_home(admin, players, fallback=False)
        for bot in [admin, *players]:
            quiet(bot)
    check_defeated(out)
    result.update(protocol=774, players=list(ENTRIES), saved_health=wounded, restarts=2,
                  events=args.events, towers=sorted(towers.values()))
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS defeated dragon did not respawn on new survival visits', out / 'result.json')


if __name__ == '__main__':
    main()
