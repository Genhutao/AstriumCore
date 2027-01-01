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
from worldgen_probe import parse_chunk_payload, section_state

ADMIN = 'DragonWitness'
ENTRIES = {'DragonNorth': (6.5, -59, 6.5), 'DragonSouth': (5.5, -59, 6.5)}
LANDING = (.5, 100, 2.5)
EXIT = (0, 100, 0)
SPAWN = (2.5, -59, 2.5)
END = (2, 'minecraft:the_end')
ROOT = (0, 'minecraft:overworld')
# 1.21.11 reports/blocks.json and reports/registries.json.
END_PORTAL = 9267
OBSIDIAN = 3168
DRAGON = 43
PERCH = (.5, 101., .5)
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
        chunk = transfer(bot, starts[bot.name], END, LANDING)
        check_platform(chunk, restart)
    print('PASS survival arrival through', 'saved portal' if restart else 'player-activated portal',
          [bot.name for bot in players], flush=True)
    return players


def transfer(bot, start, target, dest):
    response = check(bot.wait_packet(lambda p: p[0] == 0x50, 20, start),
                     'portal transfer', bot.name, target, bot.error)
    check(parse_respawn(response[1]) == target, 'respawn', bot.name, target, parse_respawn(response[1]))
    check(bot.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == dest, 15, start),
          'wrong arrival', bot.name, dest)
    # Both worlds use chunk (0,0). Only data following Respawn belongs to the target.
    mark = bot.packets.index(response, start) + 1
    chunk = check(bot.wait_packet(lambda p: p[0] == 0x2c and p[1][:8] == bytes(8), 15, mark),
                  'target chunk not sent', bot.name, target)
    check(sum(p[0] == 0x50 for p in bot.packets[start:]) == 1, 'unexpected second transfer', bot.name)
    return chunk[1]


def check_platform(body, opened):
    chunk = parse_chunk_payload(body, section_count=16)
    check(section_state(chunk, 6, 3, 0, 0) == OBSIDIAN, 'wrong End platform')
    portal = section_state(chunk, 6, 4, 0, 0)
    check(portal == (END_PORTAL if opened else 0), 'wrong End exit in chunk', portal, opened)


def resume(admin, join):
    players = []
    for name in ENTRIES:
        bot = join(name)
        fp.wait_initial_sync(bot)
        game = check(bot.wait_packet(lambda p: p[0] == 0x30, 10, 0), 'resume join', name)
        check(parse_join_dim(game[1]) == END and bot.pos == LANDING, 'lost active battle', name, bot.pos)
        chunk = check(bot.wait_packet(lambda p: p[0] == 0x2c and p[1][:8] == bytes(8), 15, 0),
                      'resume chunk', name)
        check_platform(chunk[1], False)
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


def check_exit(admin, opened):
    material = 'end_portal' if opened else 'air'
    command(admin, '/execute in the_end if block 0 99 0 obsidian '
                   f'if block 0 100 0 {material}', 'Test passed')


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
    row = paper(admin, operation, wire=eid, hp=hp, max='200.0', previous='false', portal='-',
                bar='true', parts=8, origin='DEFAULT', viewers=','.join(sorted(ENTRIES)),
                spawns=spawns, attempts=attempts, vetoes=attempts)
    check(math.isclose(float(row['progress']), hp / 200, abs_tol=1e-6), 'Paper bar progress', row)
    return row


def paper_defeated(admin, *, restart):
    row = paper(admin, wire=0, hp=0, max=0, phase='-', previous='true', portal='0,100,0', bar='false',
                parts=0, viewers='-', spawns=0, lastValid='false', attempts=0 if restart else 2,
                vetoes=0 if restart else 1, xp=-1 if restart else 37, initial=-1 if restart else 12000)
    check(float(row['progress']) == 0 and (row['killer'] == '-' if restart else row['killer'] in ENTRIES),
          'post-death progress or killer', row)
    return row


def inspect_fight(bot, eid, bar, initial, events):
    check(len(dragons(bot)) == 1 and despawns(bot, eid) == 1, 'duplicate or missing dragon', bot.name)
    check(not any(eid < fp.read_vi(body)[0] <= eid + 8 for pid, body, _ in bot.packets if pid == 1),
          'dragon part leaked as separate Add Entity or reused', bot.name)
    health, phases = metadata(bot, eid)
    increases = [(a, b) for a, b in zip(health, health[1:]) if b > a]
    check(health[0] == initial and len(health) >= 3 and
          (len(increases) == 1 and 0 < increases[0][0] <= 5.25 and increases[0][1] == 40
           if events else not increases), 'unexpected health progression', bot.name, health)
    check(phases[:5] == [6, 4, 0, 3, 6], 'perch, takeoff, circle, land, perch', bot.name, phases)
    route = trajectory(bot, eid)
    check(PERCH in route and any(y == 113 and math.isclose(math.hypot(x - .5, z - .5), 11)
                                 for x, y, z in route), 'incomplete flight', bot.name, route[:3])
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
    check(decode_block_updates(bot.packets, 0).get(EXIT) == END_PORTAL, 'missing opened portal update', bot.name)
    rewards = orb_values(bot, 0)
    # The host splits the normal 12000 XP award using Paper denominations.
    expected = [37] if events else [1, 73, 149, 617, 1237, 9923]
    check(len({wire for wire, _ in rewards}) == len(expected) and
          sorted(value for _, value in rewards) == expected,
          'experience orb value or duplicate reward', bot.name, rewards)
    return dict(health=health, progress=progress, phases=phases, positions=len(route),
                reward=sum(expected), orbs=sorted(rewards))


def fight(admin, players, initial, events):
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
        check(metadata(bot, eid) == ([initial], [6]) and identity == bar and not removed and
              len(progress) == 1 and math.isclose(progress[0], initial / 200, abs_tol=1e-6),
              'initial phase/health/progress', bot.name, metadata(bot, eid), bars(bot))
    quiet(admin)
    check_exit(admin, False)
    if events:
        row = paper_active(admin, 'rewrite' if initial == 200 else 'veto', eid, initial,
                           int(initial == 200), 0)
        check(row['phase'] == 'SEARCH_FOR_BREATH_ATTACK_TARGET', 'Paper perch phase', row)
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
    deadline = time.monotonic() + 170
    attempts = 0
    veto = None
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
        if phases[-1] != 6:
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
    check(wait_until(lambda: all(despawns(b, eid) and bars(b)[2] for b in players), 8),
          'missing entity or boss bar cleanup')
    check_exit(admin, True)
    snapshots = [inspect_fight(b, eid, bar, initial, events) for b in players]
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
    starts = {bot.name: len(bot.packets) for bot in players}
    for bot in players:
        bot.move(.5, 100, 1.5)
        bot.move(.5, 100, .5)
    for bot in players:
        transfer(bot, starts[bot.name], ROOT, SPAWN if fallback else ENTRIES[bot.name])
        # Leave the active portal while the transfer cooldown is still in effect.
        command(admin, f'/tp {bot.name} 1.5 -59 1.5', 'Teleported')
    print('PASS both players returned to', 'configured spawn after restart' if fallback else
          'individual portal entry positions', flush=True)


def check_active(out, wounded):
    data = (out / 'world/DIM1/mobs.dat').read_bytes()
    prefix = b'MCMOBS6\n' + struct.pack('<iBIH', 2, 0, 1, 12) + b'ender_dragon'
    check(data.startswith(prefix) and zlib.crc32(data[:-4]) == struct.unpack('<I', data[-4:])[0],
          'active fight header/CRC', data[:40])
    row = struct.unpack('<i7d2fiiBiiHBBHHH16s', data[len(prefix):-4])
    check(row[0] == DRAGON and row[1:4] == PERCH and row[7] == wounded and row[17] == 5,
          'saved dragon ID/position/health/origin', row)
    print('PASS one persisted active dragon, CRC and actual remaining health', wounded, flush=True)


def check_defeated(out):
    # This fixture disables ambient spawns. All that should remain in the
    # dimension is one atomically persisted defeat bit, not a hidden dragon.
    data = (out / 'world/DIM1/mobs.dat').read_bytes()
    expected = b'MCMOBS6\n' + struct.pack('<iBI', 2, 1, 0)
    check(data == expected + struct.pack('<I', zlib.crc32(expected)), 'invalid defeat record', data[:50])


def main():
    parser = arguments(__doc__)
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
        wounded = fight(admin, players, 200., args.events)
    check_active(out, wounded)
    with server(out, args, 'resume', ADMIN) as (admin, join):
        players = resume(admin, join)
        result = fight(admin, players, wounded, args.events)
        return_home(admin, players, fallback=True)
    check_defeated(out)
    with server(out, args, 'reload', ADMIN) as (admin, join):
        players = prepare(admin, join, restart=True)
        check_exit(admin, True)
        if args.events:
            paper_defeated(admin, restart=True)
        return_home(admin, players, fallback=False)
        for bot in [admin, *players]:
            quiet(bot)
    check_defeated(out)
    result.update(protocol=774, players=list(ENTRIES), saved_health=wounded, restarts=2, events=args.events)
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS defeated dragon did not respawn on new survival visits', out / 'result.json')


if __name__ == '__main__':
    main()
