"""Protocol 774 ender eyes guided by /locate and a generated stronghold portal room."""
from __future__ import annotations

import json
import math
from pathlib import Path
import re
import shutil
import struct
import time
import zlib

import functional_probe as fp
from arrow_checks import arrow_spawns, meta, removed
from command_probe import decode_sound_events, wait_until
from dimension_probe import parse_respawn, parse_sync_pos
from end_portal_probe import hash3, ring_offsets
from grindstone_probe import content
from mob_probe import parse_remove
from paper_probe_host import arguments, command, compile_plugin, server, stage
from worldgen_probe import leveldat_seed, packet_state, parse_chunk_payload, patch_leveldat

ADMIN = 'EyeWitness'
PLAYER = 'EyeRunner'
Y = 200
EYE = 50
ITEM = 71
ENDER_EYE = 1128
HANDS = ('weapon.mainhand', 'weapon.offhand')
DIMENSIONS = {'overworld': 0, 'the_nether': 3, 'the_end': 2}


def check(value, *context):
    if not value:
        raise AssertionError(context)
    return value


def locate(admin, x, z, query='minecraft:stronghold'):
    line = f'/execute positioned {float(x)} {Y} {float(z)} run locate structure {query}'
    body = command(admin, line, 'The nearest minecraft:stronghold', 25)
    match = check(re.search(rb'The nearest minecraft:stronghold is at \[(-?\d+), ~, (-?\d+)\] '
                            rb'\((\d+) blocks? away\)', body), 'locate response', line, body[:160])
    bx, bz, distance = map(int, match.groups())
    check(round(math.hypot(bx - math.floor(x), bz - math.floor(z))) == distance,
          'locate distance', x, z, bx, bz, distance)
    return bx, bz


def teleport(admin, bot, x, z, dimension=None):
    before = len(bot.packets)
    prefix = f'/execute in minecraft:{dimension} run ' if dimension else '/'
    command(admin, f'{prefix}tp {bot.name} {float(x)} {Y} {float(z)}', 'Teleported', 20)
    if dimension:
        packet = check(bot.wait_packet(lambda p: p[0] == 0x50, 25, before), 'respawn', dimension)
        check(parse_respawn(packet[1]) == (DIMENSIONS[dimension], 'minecraft:' + dimension),
              'dimension', dimension, parse_respawn(packet[1]))
    check(bot.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == (x, Y, z), 20, before),
          'position', bot.name, x, z, bot.error)
    bot.move(x, Y, z)
    command(bot, '/list', ADMIN)


def room(admin, world):
    # Deliberately start beyond the supplied flat region. A /locate result
    # alone cannot prove that the referenced stronghold actually generated.
    x, z = locate(admin, 1536.5, -1535.5)
    check((x & 15, z & 15) == (8, 8), 'portal center', x, z)
    cx, cz = x >> 4, z >> 4
    seed = leveldat_seed(world)
    roll = hash3(seed, cx, 950, cz, 438)
    check(roll % 8 == 0, 'seed disagrees with locate', seed, x, z)
    floor = -40 + (roll >> 8) % 9
    mark = len(admin.packets)
    teleport(admin, admin, x + .5, z + .5)
    packet = check(admin.wait_packet(lambda p: p[0] == 0x2c and p[1][:8] == struct.pack('>ii', cx, cz),
                                     30, mark), 'no stronghold chunk', cx, cz)
    chunk = parse_chunk_payload(packet[1])
    frames = {(dx, dz): packet_state(chunk, x + dx, floor + 1, z + dz) for dx, dz in ring_offsets()}
    # 774 reports/blocks.json: 9268..9271 contain eyes, 9272..9275 do not.
    check(len(frames) == 12 and all(9268 <= value <= 9275 for value in frames.values()) and
          {pos for pos, value in frames.items() if value <= 9271} == {(0, -2), (2, 0)} and
          packet_state(chunk, x, floor + 1, z) == 0, 'generated portal room', frames, x, floor, z)
    command(admin, f'/execute if block {x} {floor + 1} {z - 2} end_portal_frame[eye=true]',
            'Test passed')
    # Find a position beyond 12 blocks whose nearest structure is the room
    # we inspected. The same seed may contain another room only 16 blocks away.
    for dx, dz in ((15.5, 6.5), (-15.5, 6.5), (6.5, -15.5), (-6.5, 15.5)):
        far = x + dx, z + dz
        if locate(admin, *far, '#minecraft:eye_of_ender_located') == (x, z):
            break
    else:
        raise AssertionError(('no long throw toward generated room', x, z))
    print('PASS /locate, structure tag, generated twelve-frame room', x, floor + 1, z, flush=True)
    return (x, floor + 1, z), far


def hands(admin, counts):
    for slot, count in zip(HANDS, counts):
        command(admin, f'/execute if items entity {PLAYER} {slot} ender_eye[count={count}]',
                f'Test passed, count: {count}')


def inventory(bot, start, hand):
    menu, local = ((36, 0), (45, 40))[hand]
    changes = []
    for pid, body, _ in bot.packets[start:]:
        if pid == 0x12:
            window, _, slots, _ = content(body)
            if not window:
                changes.append(tuple(slots[menu][:2]))
        elif pid in (0x14, 0x6a):
            slot, offset = fp.read_vi(body)
            if pid == 0x14:
                if slot != 0:
                    continue
                _, offset = fp.read_vi(body, offset)
                slot, = struct.unpack_from('>H', body, offset)
                offset += 2
            if slot == (menu if pid == 0x14 else local):
                count, offset = fp.read_vi(body, offset)
                item = fp.read_vi(body, offset)[0] if count else 0
                changes.append((count, item))
    return changes


def use(bot, hand, sequence, yaw=83., pitch=17.):
    before = len(bot.packets)
    bot.send(0x40, fp.vi(hand) + fp.vi(sequence) + struct.pack('>ff', yaw, pitch))
    check(bot.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == sequence, 10, before),
          'missing use sequence acknowledgement', hand, sequence, bot.error)


def destination(origin, target):
    x, y, z = origin
    tx, ty, tz = target
    length = math.hypot(tx - x, tz - z)
    if length > 12:
        return x + 12 * (tx - x) / length, y + 8, z + 12 * (tz - z) / length
    return tx, ty, tz


def trajectory(origin, target):
    """Independent double precision recurrence from 774 EyeOfEnder (ddx)."""
    x, y, z = origin
    tx, ty, tz = destination(origin, target)
    vx = vy = vz = 0.
    for tick in range(1, 82):
        up = 1. if y < ty else -1.
        x, y, z = x + vx, y + vy, z + vz
        dx, dz = tx - x, tz - z
        remaining = math.hypot(dx, dz)
        speed = .9975 * math.hypot(vx, vz) + .0025 * remaining
        if remaining < 1:
            speed *= .8
            vy *= .8
        vx, vz = (speed * dx / remaining, speed * dz / remaining) if remaining else (0., 0.)
        vy = .985 * vy + .015 * up
        yield (x, y, z, vx, vy, vz)


def shatters(bot, start):
    events = []
    for pid, body, _ in bot.packets[start:]:
        if pid != 0x2d:
            continue
        event, packed, data, global_event = struct.unpack('>iqiB', body)
        if event == 2003:
            check(data == global_event == 0, 'shatter payload', body.hex())
            events.append(fp.unpack_block_pos(packed))
    return events


def sounds(bot, start):
    # Sound registry holders use the direct ID plus one.
    return [row for row in decode_sound_events(bot.packets, start) if row[0] in (563, 562)]


def quiet(bot, start, wire=None):
    check(not arrow_spawns(bot, start, EYE) and not sounds(bot, start) and not shatters(bot, start)
          and not arrow_spawns(bot, start, ITEM),
          'eye or return leaked', bot.name, sounds(bot, start), shatters(bot, start),
          arrow_spawns(bot, start, ITEM))
    if wire is not None:
        check(motion(bot, start, wire) == ([], 0), 'invisible eye updated or removed', bot.name, wire)


def motion(bot, start, wire):
    actual = []
    removals = 0
    for pid, body, _ in bot.packets[start:]:
        if pid == 0x4b:
            removals += parse_remove(body).count(wire)
        if pid != 0x23:
            continue
        entity, off = fp.read_vi(body)
        if entity == wire:
            fields = struct.unpack_from('>6dffB', body, off)
            check(off + struct.calcsize('>6dffB') == len(body) and not removals and
                  not fields[-1] and all(map(math.isfinite, fields)), 'invalid position update', fields)
            actual.append(fields[:6])
    return actual, removals


def verify(bot, start, spawn, target, *, resume=None):
    wire, _, pos, velocity, _, data = spawn
    check(data == 0 and not any(velocity) and arrow_spawns(bot, start, EYE) == [spawn],
          'duplicate eye, initial velocity or extra data', spawn)
    first = resume['age'] if resume else 1
    expected = list(trajectory(resume['origin'] if resume else pos, target))
    if resume:
        check(math.dist(pos, expected[first-1][:3]) < 1e-6, 'eye resumed from wrong tick', first, pos)
    actual, removals = motion(bot, start, wire)
    check(len(actual) == 81 - first and removals == 1, '81-tick lifetime', first, len(actual), removals, wire)
    for tick, (got, wanted) in enumerate(zip(actual, expected[first-1:]), first):
        check(math.dist(got, wanted) < 1e-6, 'guidance', bot.name, wire, tick, got, wanted)
    end = expected[-1][:3]
    audio = sounds(bot, start)
    check([row[0] for row in audio] == ([562] if resume else [563, 562]) and
          (resume or .329 <= audio[0][-1] <= .501) and audio[-1][-1] == 1, 'launch/death sounds', audio)
    for row, location in zip(audio, (end,) if resume else (pos, end)):
        check(row[5] == 1 and all(abs(c / 8 - v) <= .125001 for c, v in zip(row[2:5], location)),
              'sound location', row, location)
    items = arrow_spawns(bot, start, ITEM)
    broken = shatters(bot, start)
    if broken:
        check(not items and broken == [tuple(map(math.floor, end))], 'duplicate or misplaced shatter', broken, items)
        return 'shatter', None
    check(len(items) == 1, 'missing or duplicate returned item', items)
    item, _, at, *_ = items[0]
    check(item != wire and math.dist(at, end) < .25, 'wrong return position', at, end)
    patch = b'\x08\x07\x01' + fp.vi(ENDER_EYE) + b'\0\0\xff'
    check(any(body.endswith(patch) for body in meta(bot, start, item)),
          'expected one plain returned eye', meta(bot, start, item))
    return 'drop', item


def launch(admin, runner, remote, other, target, location, counts, hand, sequence, *, creative=False):
    x, z = location
    check(locate(admin, x, z, '#minecraft:eye_of_ender_located') == (target[0], target[2]), 'wrong target')
    teleport(admin, runner, x, z)
    teleport(admin, admin, x + .5, z + .5)
    command(admin, f'/setblock {math.floor(x)} {Y-1} {math.floor(z)} stone', 'Changed the block')
    hands(admin, counts)
    starts = {bot: len(bot.packets) for bot in (runner, admin, remote, other)}
    use(runner, hand, sequence)
    if not creative:
        counts[hand] -= 1
    hands(admin, counts)
    check(wait_until(lambda: inventory(runner, starts[runner], hand)[-1:] == [(counts[hand], ENDER_EYE)], 5),
          'hand not synchronized', hand, counts, inventory(runner, starts[runner], hand))
    check(wait_until(lambda: all(arrow_spawns(bot, starts[bot], EYE) for bot in (runner, admin)), 5),
          'missing eye entity', hand, sequence, [arrow_spawns(bot, i, EYE) for bot, i in starts.items()])
    spawn, = arrow_spawns(runner, starts[runner], EYE)
    wire, uuid, origin, *_ = spawn
    check(math.dist(origin, (x, Y + .9, z)) < 1e-5 and arrow_spawns(admin, starts[admin], EYE) == [spawn],
          'initial position and viewer', spawn, arrow_spawns(admin, starts[admin], EYE))
    for bot in (runner, admin):
        mark = starts[bot]
        check(wait_until(lambda: removed(bot, mark, wire), 12), 'eye not removed', wire, bot.name)
        check(wait_until(lambda: shatters(bot, mark) or arrow_spawns(bot, mark, ITEM), 3),
              'missing return or shatter', wire, bot.name)
        command(bot, '/list', ADMIN)
    a = verify(runner, starts[runner], spawn, target)
    b = verify(admin, starts[admin], spawn, target)
    check(a == b, 'terminal result differs', a, b)
    for bot in (remote, other):
        command(bot, '/list', ADMIN)
        quiet(bot, starts[bot], wire)
    print('PASS', 'creative' if creative else 'survival', HANDS[hand], origin, '->', target,
          '80 position updates, one removal', a, 'hands', counts, flush=True)
    return dict(hand=HANDS[hand], creative=creative, id=wire, uuid=uuid, origin=origin,
                result=a[0], item=a[1], counts=list(counts))


def frame_use(admin, runner, x, z, counts):
    # Looking at a frame belongs to Use Item On. The common trailing Use
    # Item from a client must not consume a second eye or create a flight.
    fx, fy, fz = math.floor(x), Y + 1, math.floor(z) + 2
    at = f'{fx} {fy} {fz}'
    command(admin, f'/setblock {at} end_portal_frame[eye=false]', 'Changed the block')
    before = len(runner.packets)
    use(runner, 0, 5, 0., 0.)
    command(admin, f'/execute if block {at} end_portal_frame[eye=false]', 'Test passed')
    hands(admin, counts)
    runner.send(0x3f, fp.vi(0) + struct.pack('>q', fp.pack_block_pos(fx, fy, fz)) + fp.vi(2)
                + struct.pack('>fff', .5, .62, 0.) + b'\0\0' + fp.vi(6))
    use(runner, 0, 7, 0., 0.)
    counts[0] -= 1
    command(admin, f'/execute if block {at} end_portal_frame[eye=true]', 'Test passed')
    hands(admin, counts)
    quiet(runner, before)
    print('PASS empty and filled frame suppress flight, one insertion consumes exactly one eye', flush=True)


def paper(admin, operation='read', **expected):
    body = command(admin, '/eyeprobe ' + operation, 'EYE ').decode('utf8', 'replace')
    fields = dict(pair.split('=', 1) for pair in body.split('EYE ', 1)[1].split(' end', 1)[0].split())
    if not operation.startswith('loaded '):
        expected['errors'] = '-'
    for key, value in expected.items():
        check(fields.get(key) == str(value), 'Paper interaction', operation, key, value, fields)
    return fields


def interaction_events(admin, runner, target):
    x, _, z = target
    location = (x + 1.5, z + 4.5)
    teleport(admin, runner, *location)
    command(admin, f'/setblock {x + 1} {Y - 1} {z + 4} stone', 'Changed the block')
    # A callback may cancel the click or invalidate a proposal without
    # cancelling. An eye with custom data cannot be represented as a plain
    # item drop. Each rejection must preserve the post-listener state.
    results = {}
    for sequence, mode in enumerate(('cancel', 'swap', 'custom', 'move'), 20):
        named = str(mode == 'custom').lower()
        paper(admin, 'custom' if mode == 'custom' else 'setup', clicks=0, hand='-', item='-', named=named,
              helditem='ENDER_EYE', held=8, offitem='AIR', off=0, cancelled=0)
        if mode != 'custom':
            paper(admin, mode, mode=mode)
        before, observer = len(runner.packets), len(admin.packets)
        use(runner, 0, sequence, pitch=90. if mode == 'cancel' else 17.)
        after = paper(admin, clicks=1, hand='HAND', item='ENDER_EYE', named=named,
                      action='RIGHT_CLICK_BLOCK' if mode == 'cancel' else 'RIGHT_CLICK_AIR',
                      helditem='CARROT' if mode == 'swap' else 'ENDER_EYE', held=7 if mode == 'swap' else 8,
                      offitem='AIR', off=0, cancelled=int(mode == 'cancel'))
        at = (location[0] + (.75 if mode == 'move' else 0), Y, location[1])
        check(tuple(float(after[key]) for key in 'xyz') == at, 'position after event', after, at)
        if mode == 'move':
            check(runner.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == at, 5, before),
                  'event-induced teleport not published', at)
            runner.move(*at)
        command(runner, '/list', ADMIN)
        quiet(runner, before)
        quiet(admin, observer)
        expected = (7, fp.item_id('CARROT')) if mode == 'swap' else (8, ENDER_EYE)
        check(inventory(runner, before, 0)[-1:] == [expected], 'rejected hand not synchronized', mode,
              inventory(runner, before, 0))
        results[mode] = after
    teleport(admin, runner, *location)
    paper(admin, 'offhand', mode='allow', held=7, helditem='CARROT', off=6, offitem='ENDER_EYE')
    start = len(runner.packets)
    use(runner, 1, 24)
    results['offhand'] = paper(admin, clicks=1, hand='OFF_HAND', action='RIGHT_CLICK_AIR', item='ENDER_EYE',
                               held=7, helditem='CARROT', off=5, offitem='ENDER_EYE', cancelled=0)
    check(wait_until(lambda: arrow_spawns(runner, start, EYE), 4), 'no flight on approved callback')
    spawn, = arrow_spawns(runner, start, EYE)
    check(wait_until(lambda: removed(runner, start, spawn[0]), 12) and
          wait_until(lambda: shatters(runner, start) or arrow_spawns(runner, start, ITEM), 3),
          'accepted callback did not complete a flight')
    paper(admin, clicks=1, held=7, off=5)
    check((5, ENDER_EYE) in inventory(runner, start, 1), 'offhand not synchronized')
    verify(runner, start, spawn, target)
    for seq, filled in enumerate(('false', 'true'), 25):
        command(admin, f'/setblock {x + 1} {Y - 1} {z + 4} end_portal_frame[eye={filled}]',
                'Changed the block')
        paper(admin, 'setup', clicks=0, held=8)
        before = len(runner.packets)
        use(runner, 0, seq, pitch=90.)
        results['frame-' + filled] = paper(admin, clicks=0, hand='-', item='-', action='-', held=8)
        quiet(runner, before)
    print('PASS Paper cancel, changed slot, named stack, teleport and one allowed offhand throw', flush=True)
    return results


def interrupt(admin, events):
    # An independent site keeps previously dropped eyes outside the new
    # viewer's chunk set, even when all four ordinary throws survive.
    # No seed/salt-438 hit within a 9x9 chunk square around (-429,409)
    # in world-20261209. The target lies outside the initial player view.
    x, z = -6855.5, 6552.5
    bx, bz = locate(admin, x, z)
    check(math.hypot(x - bx, z - bz) > 12 and (bx & 15, bz & 15) == (8, 8),
          'no distant target for interruption', x, z, bx, bz)
    teleport(admin, admin, x, z)
    command(admin, f'/setblock {math.floor(x)} {Y-1} {math.floor(z)} stone', 'Changed the block')
    command(admin, '/gamemode survival ' + ADMIN, 'Survival')
    command(admin, '/item replace entity @s weapon.mainhand with ender_eye 2', 'Replaced')
    if events:
        paper(admin, f'loaded {bx} {bz}', loaded='false', x=bx, z=bz)
    mark = len(admin.packets)
    use(admin, 0, 90)
    check(wait_until(lambda: arrow_spawns(admin, mark, EYE), 3), 'no flight to interrupt')
    spawn, = arrow_spawns(admin, mark, EYE)
    wire, _, origin, *_ = spawn
    check(math.dist(origin, (x, Y + .9, z)) < 1e-5, 'pre-restart location', spawn)
    command(admin, '/execute if items entity @s weapon.mainhand ender_eye[count=1]', 'Test passed, count: 1')
    check(wait_until(lambda: sum(pid == 0x23 and fp.read_vi(body)[0] == wire
                                 for pid, body, _ in admin.packets[mark:]) >= 8, 4) and
          not removed(admin, mark, wire), 'no active flight at shutdown', wire)
    check([row[0] for row in sounds(admin, mark)] == [563], 'pre-restart sounds')
    if events:
        paper(admin, f'loaded {bx} {bz}', loaded='false', x=bx, z=bz)
        print('PASS unloaded target remains cold after throw', bx, bz, flush=True)
    # Far guidance uses the horizontal target and launch Y+8, never the room Y.
    target = bx, 0, bz
    updates, removals = motion(admin, mark, wire)
    check(not removals and 8 <= len(updates) <= 80 and
          all(math.dist(a, b) < 1e-6 for a, b in zip(updates, trajectory(origin, target))),
          'pre-restart guidance', wire, len(updates))
    return dict(origin=origin, target=target, seen=len(updates), cold_checked=events)


def saved(out, count):
    payload = (out / 'world/ender-eyes.dat').read_bytes()
    check(payload.startswith(b'MCEYES1\n' + struct.pack('<I', count)) and
          len(payload) == 16 + struct.calcsize('<9d2f2B') * count and
          struct.unpack_from('<I', payload, len(payload)-4)[0] == zlib.crc32(payload[:-4]),
          'persisted flights, length and CRC', payload[:20], len(payload))
    return payload[12:-4]


def resume_flight(out, args, info):
    row = struct.unpack('<9d2f2B', saved(out, 1))
    age, survives = row[-2:]
    origin, target = info['origin'], info['target']
    check(info['seen'] <= age <= 80 and survives in (0, 1) and all(map(math.isfinite, row)),
          'saved age or decision', row)
    check(math.dist(row[:6], list(trajectory(origin, target))[age-1]) < 1e-6 and
          math.dist(row[6:9], destination(origin, target)) < 1e-6, 'saved guidance', row)
    info.update(age=age, survives=bool(survives))
    with server(out, args, 'eye-resume', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        command(admin, '/execute if items entity @s weapon.mainhand ender_eye[count=1]', 'Test passed, count: 1')
        check(wait_until(lambda: arrow_spawns(admin, 0, EYE), 6), 'saved eye not visible', age, admin.error)
        spawn, = arrow_spawns(admin, 0, EYE)
        check(wait_until(lambda: removed(admin, 0, spawn[0]), 12) and
              wait_until(lambda: shatters(admin, 0) or arrow_spawns(admin, 0, ITEM), 3),
              'no terminal event after restart', spawn)
        command(admin, '/execute if items entity @s weapon.mainhand ender_eye[count=1]', 'Test passed, count: 1')
        outcome, _ = verify(admin, 0, spawn, target, resume=info)
        check(outcome == ('drop' if survives else 'shatter'), 'survival decision changed', info, outcome)
        info.update(result=outcome)
    saved(out, 0)
    print('PASS resumed eye at tick', age, 'without another launch or charge,', outcome,
          'and persisted no more flights', flush=True)


def probe(out, args):
    with server(out, args, 'eye', ADMIN, properties={'view-distance': 2, 'simulation-distance': 2},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        runner, remote, other = join(PLAYER), join('EyeDistant'), join('EyeNether')
        for bot in (runner, remote, other):
            fp.wait_initial_sync(bot)
        teleport(admin, other, .5, .5, 'the_nether')
        target, far = room(admin, out / 'world')
        x, _, z = target
        command(admin, '/gamemode survival ' + PLAYER, 'Survival')
        command(admin, '/clear ' + PLAYER, 'Cleared')
        counts = [5, 4]
        for slot, count in zip(HANDS, counts):
            command(admin, f'/item replace entity {PLAYER} {slot} with ender_eye {count}', 'Replaced')
        shots = []
        for i, place in enumerate((far, (x - 4.5, z + 2.5), (x, z))):
            shots.append(launch(admin, runner, remote, other, target, place, counts, i % 2, i + 1))
        command(admin, '/gamemode creative ' + PLAYER, 'Creative')
        shots.append(launch(admin, runner, remote, other, target, (x + 5.5, z - 3.5), counts, 1, 4,
                            creative=True))
        command(admin, '/gamemode survival ' + PLAYER, 'Survival')
        frame_use(admin, runner, x + 5.5, z - 3.5, counts)
        for seq, dim in enumerate(('the_nether', 'the_end'), 8):
            teleport(admin, runner, .5, .5, dim)
            start = len(runner.packets)
            use(runner, seq % 2, seq)
            time.sleep(.35)
            hands(admin, counts)
            quiet(runner, start)
            print('PASS no launch or consumption in', dim, flush=True)
        check(len({shot['id'] for shot in shots}) == len({shot['uuid'] for shot in shots}) == len(shots),
              'reused entity identity', shots)
        events = {}
        if args.events:
            teleport(admin, runner, x + 2.5, z + 2.5, 'overworld')
            events = interaction_events(admin, runner, target)
        return dict(protocol=774, target=target, shots=shots, events=events, interrupted=interrupt(admin, args.events))


def main():
    parser = arguments(__doc__)
    parser.add_argument('--events', action='store_true', help='compile the independent Paper interaction probe')
    parser.add_argument('--deps-cp', type=Path, help='alternate Paper dependency classpath file')
    args = parser.parse_args()
    out = stage(args, 'ender-eye', ADMIN)
    if args.deps_cp:
        shutil.copyfile(args.deps_cp, out / 'tools/codegen/deps-cp.txt')
    patch_leveldat(out / 'world', noise=True)
    if args.events:
        compile_plugin(out, Path(__file__).with_name('eye-plugin'), 'EyeProbe')
    else:
        (out / 'plugins').mkdir()
    result = probe(out, args)
    resume_flight(out, args, result['interrupted'])
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', out / 'result.json')


if __name__ == '__main__':
    main()
