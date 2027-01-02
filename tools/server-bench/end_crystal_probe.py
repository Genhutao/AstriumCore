"""Real protocol-774 crystal placement, damage, death, gateway and resurrection checks.

Use --scenario placement for just ordinary interactions, --scenario arena for
the survival End fight. --events adds independent Paper API observers. Every
server instance operates on an isolated copy of the selected fixture.
"""
from __future__ import annotations

import json
import math
from pathlib import Path
import shutil
import struct
import time

import dragon_battle_probe as battle
import functional_probe as fp
from arrow_checks import arrow_spawns, removed
from command_probe import decode_block_updates, wait_until
from dimension_probe import parse_join_dim, parse_respawn, parse_sync_pos
from dragon_battle_probe import (BEDROCK, CRYSTAL, DRAGON_EGG, END, END_PORTAL, EXIT, FOOTHOLD,
                                 attack, check, crystal_meta, crystal_spawns, despawns, dragons, gates,
                                 goto, live_crystals, metadata, paper, pillars, read_arena)
from eye_of_ender_probe import inventory
from paper_probe_host import arguments, command, compile_plugin, server, stage
from player_death_probe import experience, orb_values
from world_region_scan import _read_nbt
from worldgen_probe import leveldat_seed

ADMIN, PLAYER = 'CrystalWitness', 'CrystalRunner'
SOURCE = (5, -60, 5)
STAND = (5.5, -59, 7.5)
RITUAL = ((-3, 64, 0), (3, 64, 0), (0, 64, -3), (0, 64, 3))
BEAM = (0, 128, 0)
END_CRYSTAL = 1282
END_GATEWAY = 14614
END_STONE = 9276
SLOTS = ('weapon.mainhand', 'weapon.offhand')


def trigger(bot, base, seq, hand=0):
    start = len(bot.packets)
    body = fp.vi(hand) + struct.pack('>q', fp.pack_block_pos(*base)) + fp.vi(1)
    bot.send(0x3f, body + struct.pack('>fff', .5, 1., .5) + b'\0\0' + fp.vi(seq))
    check(bot.wait_packet(lambda p: p[0] == 0x04 and fp.read_vi(p[1])[0] == seq, 10, start),
          'missing placement confirmation', bot.name, base, seq, bot.error)
    return start


def require_stack(admin, bot, count, hand=0):
    command(admin, f'/execute if items entity {bot.name} {SLOTS[hand]} end_crystal[count={count}]',
            f'Test passed, count: {count}')


def stack(admin, bot, count, hand=0):
    command(admin, f'/item replace entity {bot.name} {SLOTS[hand]} with end_crystal {count}', 'Replaced')
    require_stack(admin, bot, count, hand)


def synchronized(bot, start, count, hand=0, item=END_CRYSTAL):
    changes = inventory(bot, start, hand)
    check(changes and changes[-1] == (count, item), 'crystal hand correction', bot.name, changes, count)


def experiment(admin, op='read', **expected):
    reply = command(admin, '/crystalprobe ' + op, 'CRE ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in reply.split('CRE ', 1)[1].split(' end', 1)[0].split())
    expected['errors'] = '-'
    for key, value in expected.items():
        check(row.get(key) == str(value), 'crystal callback', op, key, value, row)
    return row


def explosions(bot, start):
    # ClientboundExplodePacket (774 aek). Its two Vec3 fields are full
    # doubles, and the block count is fixed-width, unlike a collection size.
    found = []
    for pid, body, _ in bot.packets[start:]:
        if pid != 0x24:
            continue
        x, y, z, radius, blocks, has_push = struct.unpack_from('>3dfiB', body)
        check(has_push in (0, 1) and blocks >= 0, 'explosion header', body.hex())
        pos = struct.calcsize('>3dfiB')
        push = struct.unpack_from('>3d', body, pos) if has_push else (0., 0., 0.)
        particle, pos = fp.read_vi(body, pos + 24*has_push)
        sound, pos = fp.read_vi(body, pos)
        count, pos = fp.read_vi(body, pos)
        check(all(map(math.isfinite, (x, y, z, radius, *push))) and radius > 0 and
              particle in (22, 23) and sound == 669 and count == 0 and pos == len(body),
              'explosion particle, sound or length', body.hex())
        found.append(((x, y, z), radius, blocks, push))
    return found


def level_events(bot, start, code):
    results = []
    for pid, body, _ in bot.packets[start:]:
        if pid == 0x2d:
            event, packed, data, global_effect = struct.unpack('>iqiB', body)
            if event == code:
                results.append((fp.unpack_block_pos(packed), data, global_effect))
    return results


def teleport(admin, bot, point):
    mark = len(bot.packets)
    command(admin, '/tp ' + bot.name + ' ' + ' '.join(str(float(c)) for c in point), 'Teleported')
    check(bot.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == point, 12, mark),
          'teleport', bot.name, point)
    bot.move(*point)
    command(bot, '/list', admin.name)


def ready(admin, join, *, restart=False):
    fp.wait_initial_sync(admin)
    runner = join(PLAYER)
    fp.wait_initial_sync(runner)
    if not restart:
        command(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        command(admin, '/gamemode survival ' + PLAYER, 'Survival')
        command(admin, '/clear ' + PLAYER, 'Cleared')
        teleport(admin, admin, (8.5, -59, 7.5))
        teleport(admin, runner, STAND)
    command(admin, f'/effect give {PLAYER} resistance 250 4', 'Applied effect')
    command(admin, f'/effect give {ADMIN} resistance 250 4', 'Applied effect')
    return runner


def placed(admin, bot, base, mark, *, bottom=False, beam=None):
    check(wait_until(lambda: base in live_crystals(bot).values() and base in live_crystals(admin).values(), 5),
          'missing crystal', base, live_crystals(bot), live_crystals(admin))
    spawn, = arrow_spawns(bot, mark, CRYSTAL)
    wire, identity, position, velocity, _, data = spawn
    check(position == (base[0]+.5, base[1]+1., base[2]+.5) and not any(velocity) and data == 0,
          'crystal position', spawn, base)
    for peer in (admin, bot):
        check(live_crystals(peer)[wire] == base and spawn in arrow_spawns(peer, 0, CRYSTAL), 'viewer', peer.name)
        check(wait_until(lambda: crystal_meta(peer, wire)[-1:] == [{8: beam, 9: bottom}], 4),
              'beam or base', wire, peer.name, crystal_meta(peer, wire))
    return wire, identity


def strike(admin, bot, wire, base, *, radius=6.):
    marks = {peer: len(peer.packets) for peer in (admin, bot)}
    attack(bot, wire)
    for peer, mark in marks.items():
        check(wait_until(lambda: removed(peer, mark, wire), 6), 'crystal not destroyed', peer.name, wire)
        command(peer, '/list', ADMIN)
        check(despawns(peer, wire) == 1 and wire not in live_crystals(peer), 'stale crystal', wire)
        effects = explosions(peer, mark)
        check(len(effects) == 1 and effects[0][:2] == ((base[0]+.5, base[1]+1., base[2]+.5), radius),
              'expected a single explosion at the crystal', wire, effects)


def rejected_callbacks(admin, bot):
    results = {}
    for seq, op in enumerate(('cancel', 'deny', 'spawncancel', 'swap', 'custom', 'move'), 30):
        named = str(op == 'custom').lower()
        experiment(admin, 'custom' if op == 'custom' else 'setup', mode='allow', clicks=0, places=0, spawns=0,
                   held=8, helditem='END_CRYSTAL', named=named, count=0)
        if op != 'custom':
            experiment(admin, op, mode=op)
        mark = len(admin.packets)
        start = trigger(bot, SOURCE, seq)
        item = 'CARROT' if op == 'swap' else 'END_CRYSTAL'
        row = experiment(admin, clicks=1, places=int(op not in ('cancel', 'custom')), spawns=int(op == 'spawncancel'),
                         hand='HAND', item='END_CRYSTAL', action='RIGHT_CLICK_BLOCK', valid='false', count=0,
                         held=7 if op == 'swap' else 8, helditem=item, off=0, named=named,
                         cancelled=int(op in ('cancel', 'deny', 'spawncancel')))
        command(bot, '/list', ADMIN)
        synchronized(bot, start, int(row['held']), item=fp.item_id(item))
        check(not crystal_spawns(admin, mark) and not crystal_spawns(bot, start), 'uncommitted crystal sent', op)
        position = tuple(float(row[key]) for key in 'xyz')
        desired = (STAND[0]+.75, *STAND[1:]) if op == 'move' else STAND
        check(position == desired, 'callback location', op, position)
        if op == 'move':
            check(bot.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == desired, 5, start),
                  'missing callback teleport', desired)
            teleport(admin, bot, STAND)
        results[op] = row
    print('PASS interact, placement and spawn vetoes, stale hand, custom data and move', flush=True)
    return results


def approved_callbacks(admin, bot):
    experiment(admin, 'offhand', held=7, helditem='CARROT', off=6, offitem='END_CRYSTAL')
    experiment(admin, 'edit')
    start = trigger(bot, SOURCE, 40, 1)
    wire, identity = placed(admin, bot, SOURCE, start, bottom=True, beam=BEAM)
    synchronized(bot, start, 5, 1)
    row = experiment(admin, held=7, off=5, clicks=1, hand='OFF_HAND', places=1, spawns=1, wire=wire, count=1,
                     valid='true', bottom='true', beam='0,128,0', uuid=identity, viewers=PLAYER + ',' + ADMIN)
    experiment(admin, 'clear', bottom='false', beam='-')
    for peer in admin, bot:
        check(wait_until(lambda: crystal_meta(peer, wire)[-1:] == [{8: None, 9: False}], 4),
              'live state not cleared', wire, peer.name)
    experiment(admin, 'shield', invulnerable='true')
    attack(bot, wire)
    time.sleep(.65)
    experiment(admin, 'unshield', valid='true', invulnerable='false')
    for op, n in (('hitcancel', 1), ('primecancel', 2)):
        experiment(admin, op)
        mark = len(bot.packets)
        attack(bot, wire)
        time.sleep(.65)
        experiment(admin, valid='true', count=1, hits=n, primes=n-1, cancelled=n, cause='ENTITY_ATTACK',
                   direct='PLAYER', attacker=PLAYER)
        check(not removed(bot, mark, wire) and not explosions(bot, mark), 'vetoed explosion', op)
    experiment(admin, 'small')
    strike(admin, bot, wire, SOURCE, radius=1.5)
    final = experiment(admin, count=0, valid='false', hits=3, primes=2, cancelled=2, radius='1.5')
    print('PASS API identity, edit, clear, shield, damage/explosion vetoes and radius', flush=True)
    return dict(edit=row, small=final)


def placement(out, args):
    results = {}
    with server(out, args, 'placement', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        runner = ready(admin, join)
        stack(admin, runner, 8)
        for seq, material in enumerate(('stone', 'obsidian', 'bedrock'), 1):
            command(admin, f'/setblock 5 -60 5 {material}', 'Changed the block')
            if seq == 2:
                command(admin, '/setblock 5 -59 5 stone', 'Changed the block')
            if seq == 3:
                command(admin, '/setblock 5 -59 5 air', 'Changed the block')
                teleport(admin, admin, (5.5, -59, 5.5))
            start = trigger(runner, SOURCE, seq)
            require_stack(admin, runner, 8)
            check(not crystal_spawns(runner, start) and not live_crystals(admin),
                  'bad base, blocked space or occupied column accepted', seq)
        teleport(admin, admin, (8.5, -59, 7.5))
        start = trigger(runner, SOURCE, 5)
        wire, _ = placed(admin, runner, SOURCE, start)
        require_stack(admin, runner, 7)
        synchronized(runner, start, 7)
        # Both exact and intersecting positions must be rejected without
        # spending another item. Test the second with a valid supporting block.
        command(admin, '/setblock 6 -60 5 obsidian', 'Changed the block')
        trigger(runner, SOURCE, 6)
        trigger(runner, (6, -60, 5), 7)
        require_stack(admin, runner, 7)
        check(live_crystals(runner) == {wire: SOURCE}, 'overlap', live_crystals(runner))
        teleport(admin, admin, (18.5, -59, 5.5))
        attack(admin, wire)
        time.sleep(.4)
        check(wire in live_crystals(runner), 'remote hit')
        teleport(admin, admin, (8.5, -59, 7.5))
        strike(admin, runner, wire, SOURCE)
        print('PASS base, headroom, player collision, overlap, survival charge and reach', flush=True)
        command(admin, '/setblock 5 -60 5 obsidian', 'Changed the block')
        if args.events:
            results['rejections'] = rejected_callbacks(admin, runner)
            results['events'] = approved_callbacks(admin, runner)
            experiment(admin, 'setup')
        command(admin, '/gamemode creative ' + PLAYER, 'Creative')
        stack(admin, runner, 4, 1)
        start = trigger(runner, SOURCE, 50, 1)
        wire, _ = placed(admin, runner, SOURCE, start)
        require_stack(admin, runner, 4, 1)
        synchronized(runner, start, 4, 1)
        # First leave and re-enter the tracking radius, then close the host.
        mark = len(runner.packets)
        teleport(admin, runner, (212.5, -59, 7.5))
        check(wait_until(lambda: removed(runner, mark, wire), 5) and wire in live_crystals(admin),
              'wrong tracking scope after separation', wire)
        mark = len(runner.packets)
        teleport(admin, runner, STAND)
        check(placed(admin, runner, SOURCE, mark)[0] == wire, 'same-session identity changed')
        command(admin, '/gamemode survival ' + PLAYER, 'Survival')
        print('PASS free creative offhand placement and tracking re-entry', flush=True)
    arena = read_arena(out, 0)
    check(arena['crystals'] == {SOURCE: (0, 1, None)} and not arena['flags'] and not arena['row']
          and not arena['defeated'] and not arena['gateways'], 'saved overworld crystal', arena)
    with server(out, args, 'placement-resume', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        runner = ready(admin, join, restart=True)
        require_stack(admin, runner, 4, 1)
        wire, _ = placed(admin, runner, SOURCE, 0)
        strike(admin, runner, wire, SOURCE)
        require_stack(admin, runner, 4, 1)
    with server(out, args, 'placement-final', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        runner = ready(admin, join, restart=True)
        require_stack(admin, runner, 4, 1)
        command(admin, '/execute if block 5 -60 5 obsidian', 'Test passed')
        check(not crystal_spawns(admin) and not crystal_spawns(runner), 'destroyed crystal returned')
    print('PASS two restarts preserve then remove a player crystal', flush=True)
    results['restarts'] = 2
    return results


def crystal_api(admin, bot, n_heal, n_ritual, *, invulnerable=None, resumed=None):
    def completed():
        if resumed is None:
            return 0
        # The snapshot has one finished tower. Each subsequent rebuild must
        # emit exactly one blast, in order, on the uninterrupted witness.
        blasts = [pos for pos, radius, _, _ in explosions(bot, 0) if radius == 5.]
        expected = [(x+.5, y, z+.5) for x, y, z in resumed[1:]]
        check(blasts == expected[:len(blasts)], 'out-of-order tower blast', blasts)
        return 1 + len(blasts)

    before = completed()
    msg = command(admin, '/dragonprobe crystals', 'DRAGON ').decode('utf8', 'replace')
    data = dict(pair.split('=', 1) for pair in msg.split('DRAGON ', 1)[1].split(' end', 1)[0].split())
    check(data['errors'] == '-' and int(data['healing']) == n_heal and int(data['crystals']) == n_ritual,
          'Paper crystal counts', data)
    live = live_crystals(bot)
    seen, shields = set(), set()
    for entry in data['rows'].split('|') if data['rows'] != '-' else []:
        eid, x, y, z, bottom, shield, *coords = entry.split(',')
        eid = int(eid)
        base = int(x), int(y), int(z)
        beam = None if coords == ['-']*3 else tuple(map(int, coords))
        check(eid not in seen and live.get(eid) == base, 'Paper crystal location or ID', entry, live)
        expected = {8: beam, 9: bool(int(bottom))}
        if resumed is None:
            check(crystal_meta(bot, eid)[-1:] == [expected], 'Paper beam/base', entry)
        else:
            # The next tick can retarget all four beams between the command
            # reply and the other connection delivering the new metadata.
            check(wait_until(lambda: expected in crystal_meta(bot, eid), 3), 'resumed beam/base', entry)
        seen.add(eid)
        if shield == '1':
            shields.add(base)
    check(len(seen) == n_heal + n_ritual, 'Paper crystal enumeration', data)
    if resumed is not None:
        count = len(shields)
        check(count >= before and shields == set(resumed[:count]) and
              wait_until(lambda: completed() >= count, 3), 'resumed tower shields', before, shields, completed())
    if invulnerable is not None:
        check(shields == set(invulnerable), 'regenerating invulnerable crystals', shields, invulnerable)
    return data


def account_rewards(players, expected):
    # Orbs outside pickup reach survive a restart. Count them once from
    # the stationary observer's current entity set plus both player totals.
    witness = players[1]
    orbs = dict(orb_values(witness, 0))
    for pid, body, _ in witness.packets:
        if pid == 0x4b:
            for wire in battle.parse_remove(body):
                orbs.pop(wire, None)
    totals = [experience(p, 0)[-1][1] for p in players]
    check(sum(totals)+sum(orbs.values()) == expected, 'lost or repeated award', totals, orbs, expected)


def find_crystal(bot, base):
    return next((wire for wire, pos in live_crystals(bot).items() if pos == base), None)


def await_beam(bot, wire, target, timeout=4):
    check(wait_until(lambda: crystal_meta(bot, wire) and crystal_meta(bot, wire)[-1].get(8) == target, timeout),
          'wrong beam target', bot.name, wire, target, crystal_meta(bot, wire)[-4:])


def strike_tower(admin, actor, witness, root, base, events, *, veto):
    """Break the currently healing crystal, without relying on a test-only damage hook."""
    x, y, z = base
    goto(admin, actor, (x+2.5, y, z+.5))
    wire = check(find_crystal(witness, base), 'missing tower', base)
    check(wait_until(lambda: find_crystal(actor, base) == wire, 6), 'attacker cannot see tower', base)
    if events:
        paper(admin, 'blastdeny' if veto else 'allow')

    def closest():
        positions = battle.trajectory(witness, root)
        if not positions:
            return False
        at = positions[-1]
        scores = sorted((math.dist(at, (cx+.5, cy+1., cz+.5)), idx)
                        for idx, (cx, cy, cz) in live_crystals(witness).items())
        # Leave some slack for the tick between receiving the frame and attacking.
        return scores[0][1] == wire and scores[0][0] < 24 and scores[0][0] + 3 < scores[1][0]

    check(wait_until(closest, 32), 'dragon never near tower', base, battle.trajectory(witness, root)[-1:])
    stamp = len(witness.packets)
    hp = metadata(witness, root)[0]
    attack(actor, wire)
    check(wait_until(lambda: removed(witness, stamp, wire) and wire not in live_crystals(actor), 5),
          'tower destruction', base, wire)
    command(witness, '/list', battle.ADMIN)
    check(explosions(witness, stamp)[0][:2] == ((x+.5, y+1., z+.5), 6.), 'tower blast', base)
    check(wait_until(lambda: decode_block_updates(witness.packets, stamp).get((x, y+1, z)) == 0, 3),
          'destroyed tower fire persisted', base)
    following = metadata(witness, root)[0][len(hp):]
    if veto:
        check(not following or min(following) >= hp[-1], 'vetoed backlash damaged dragon', hp[-1], following)
    else:
        check(any(a - b == 10 for a, b in zip([hp[-1], *following], following)),
              'missing ten-point crystal backlash', hp[-1], following)
    if events:
        paper(admin, blasts=1 if veto else 2, blastVetoes=1)
    print('PASS controlled attack on nearest tower', base, 'backlash veto' if veto else '-10 HP', flush=True)


def weaken(admin, players, seed, events):
    first, second = players
    towers = battle.check_pillars(second, seed)
    check(len(towers) == 10 and live_crystals(first) == towers, 'shared ten towers')
    root = dragons(second)[-1]['id']
    hp = lambda: metadata(second, root)[0]
    if events:
        crystal_api(admin, second, 10, 0, invulnerable=[])
        paper(admin, 'healdeny', healing=10, crystals=0)
    attack(first, root+3)
    check(wait_until(lambda: hp() and hp()[-1] < 200, 4), 'failed to wound dragon')
    wounded = hp()[-1]
    if events:
        deadline = time.monotonic()+25
        while int(paper(admin)['healVetoes']) == 0:
            check(time.monotonic() < deadline, 'healing never offered')
            time.sleep(.1)
        check(hp()[-1] == wounded, 'cancelled heal changed health', hp())
        paper(admin, 'healedit')
        check(wait_until(lambda: wounded+3 in hp(), 5), 'modified heal', wounded, hp())
        paper(admin, 'allow', healAmount='3.0')
    else:
        check(wait_until(lambda: wounded + 1 in hp(), 25), 'no one-point heal', hp())
    order = [base for base, _, _ in pillars(seed)]
    broken = [order[3], order[6]] if events else [order[6]]
    for index, base in enumerate(broken):
        strike_tower(admin, first, second, root, base, events, veto=events and index == 0)
    goto(admin, first, FOOTHOLD[first.name])
    if events:
        crystal_api(admin, second, 10-len(broken), 0, invulnerable=[])
    return root, broken


def kill(admin, players, root, events, *, second=False):
    """Use the same survival attacks as the normal probe, with an explicit time-saving effect."""
    first, witness = players
    command(admin, f'/effect give {first.name} strength 120 99', 'Applied effect')
    mark = len(witness.packets)
    deadline = time.monotonic() + 50
    attacks = 0
    while time.monotonic() < deadline:
        hp, phases = metadata(witness, root)
        if hp and hp[-1] == 0:
            break
        if phases and phases[-1] == 6:
            attack(first, root+3)
            attacks += 1
            time.sleep(.65)
        else:
            time.sleep(.1)
    check(attacks and hp[-1] == 0 and phases[-1] == 9 and not removed(witness, mark, root),
          'dragon did not enter its death animation', root, hp[-5:], phases[-5:])
    check(level_events(witness, mark, 1028) == [((0, 67, 0), 0, 1)], 'death sound',
          level_events(witness, mark, 1028))
    check(not orb_values(witness, mark) and not level_events(witness, mark, 3000),
          'death reward or gateway too early', root)
    if events:
        paper(admin, attempts=1, initial=500 if second else 12000, xp=500 if second else 12000,
              previous='true' if second else 'false', gateways=int(second))
    command(admin, '/execute in the_end if block 1 64 0 air', 'Test passed')
    print('PASS dragon death began, reward and portal deferred', root, attacks, flush=True)
    return mark


def rejoin(admin, join, *, witness_first=False):
    fp.wait_initial_sync(admin)
    players = []
    # The ritual clock restarts as soon as one player enters the End. The
    # witness must be that player to record all nine remaining blasts.
    names = list(battle.ENTRIES)
    for name in reversed(names) if witness_first else names:
        bot = join(name)
        fp.wait_initial_sync(bot)
        game = check(bot.wait_packet(lambda p: p[0] == 0x30, 12, 0), 'End rejoin', name)
        check(parse_join_dim(game[1]) == END, 'wrong dimension on rejoin', name, bot.pos)
        command(admin, f'/execute in the_end if entity @a[name={name},gamemode=survival]', 'Test passed')
        command(admin, f'/effect give {name} resistance 220 4', 'Applied effect')
        players.append(bot)
    return players[::-1] if witness_first else players


def finish_kill(admin, players, root, mark, events, *, second=False):
    witness = players[1]
    check(wait_until(lambda: removed(witness, mark, root), 20), 'death animation never ended', root)
    command(witness, '/list', battle.ADMIN)
    battle.check_exit(admin, True)
    reward = 500 if second else 12000
    awards = orb_values(witness, mark)
    check(len({wire for wire, _ in awards}) == len(awards) and sum(value for _, value in awards) == reward,
          'missing or repeated XP reward', reward, awards)
    changes = decode_block_updates(witness.packets, mark)
    check(changes.get(EXIT) == END_PORTAL and (changes.get((0, 68, 0)) == DRAGON_EGG if not second else
                                               (0, 68, 0) not in changes), 'portal or first egg update', second)
    if not second:
        check(not level_events(witness, mark, 1028), 'restart replayed death sound')
    if events:
        paper(admin, previous='true', gateways=2 if second else 1, wire=0, bar='false', crystals=0,
              respawn='NONE', portal='0,64,0')
    print('PASS opened exit, first egg only and', reward, 'XP', flush=True)
    return reward


def death_checkpoint(out, args, seed):
    with server(out, args, 'first-kill', battle.ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        players = battle.prepare(admin, join, restart=False)
        root, broken = weaken(admin, players, seed, args.events)
        kill(admin, players, root, args.events)
        time.sleep(.45)
    arena = read_arena(out)
    check(arena['defeated'] and arena['row'] is None and not arena['gateways'] and arena['flags'] == 10
          and 0 < arena['remaining'] < 200 and arena['death'][:3] == battle.PERCH and
          arena['death'][4] == 12000 and arena['death'][5] == fp.offline_uuid(players[0].name),
          'death checkpoint', arena)
    check(set(arena['crystals']) == {pos for pos, _, _ in pillars(seed)} - set(broken),
          'broken tower restored during death', arena['crystals'])
    print('PASS saved death with', arena['remaining'], 'ticks left, XP and attacker', flush=True)
    return dict(broken=broken, remaining=arena['remaining'])


def end_block(admin, pos, material):
    x, y, z = pos
    command(admin, f'/execute in the_end if block {x} {y} {z} {material}', 'Test passed')


def network_tag(data, off, *, named=False):
    if named:
        check(data[off:off+3] == b'\x0a\0\0', 'expected empty compound name', data[off:off+8])
        fields, consumed = _read_nbt(data[off:])
        return fields, off + consumed
    check(data[off] == 10, 'expected anonymous compound', data[off:off+8])
    fields, consumed = _read_nbt(b'\x0a\0\0' + data[off+1:])
    return fields, off + consumed - 2


def gateway_tag(raw, source, target, *, age=200, classic=False, named=False):
    fields, end = network_tag(raw, 0, named=named)
    expected = list(map(math.floor, target))
    check(end == len(raw) and fields.get('Age') == age and fields.get('ExactTeleport') == 1
          and b'\x04\0\x03Age' + struct.pack('>q', age) in raw and b'\x01\0\rExactTeleport\1' in raw,
          'gateway age or teleport mode', source, fields)
    if 'id' in fields:
        check(fields['id'] == 'minecraft:end_gateway' and tuple(fields[k] for k in 'xyz') == source,
              'gateway block entity identity', source, fields)
    if classic:
        check('exit_portal' not in fields and fields.get('ExitPortal') == dict(zip('XYZ', expected))
              and b'\x0a\0\x0aExitPortal' in raw, 'legacy gateway exit', source, fields, expected)
    else:
        check('ExitPortal' not in fields and fields.get('exit_portal') == expected
              and b'\x0b\0\x0bexit_portal' + struct.pack('>iiii', 3, *expected) in raw,
              'gateway exit', source, fields, expected)


def gateway_chunk(data, source, target, *, protocol=774, kind=22, age=200, present=True):
    cx, cz = struct.unpack_from('>ii', data)
    check((cx, cz) == (source[0] >> 4, source[2] >> 4), 'wrong gateway chunk', cx, cz, source)
    if protocol < 770:
        _, off = network_tag(data, 8, named=protocol < 764)
    else:
        heightmaps, off = fp.read_vi(data, 8)
        for _ in range(heightmaps):
            _, off = fp.read_vi(data, off)
            longs, off = fp.read_vi(data, off)
            off += longs * 8
    size, off = fp.read_vi(data, off)
    count, off = fp.read_vi(data, off + size)
    seen = 0
    for _ in range(count):
        packed, y = struct.unpack_from('>Bh', data, off)
        info = (cx * 16 + (packed >> 4), y, cz * 16 + (packed & 15))
        entry_kind, off = fp.read_vi(data, off + 3)
        start = off
        if data[off]:
            _, off = network_tag(data, off, named=protocol < 764)
        else:
            off += 1
        if info == source:
            check(entry_kind == kind, 'gateway registry ID', protocol, entry_kind, kind)
            gateway_tag(data[start:off], source, target, age=age, classic=protocol < 766, named=protocol < 764)
            seen += 1
    check(seen == int(present), 'unexpected gateway count in chunk', protocol, source, count, seen, present)
    return off  # First byte of the chunk's light masks, including legacy trustEdges.


def gateway_hop(bot, mark, source, target, destination, return_to):
    body = battle.transfer(bot, mark, END, target)
    expected = struct.pack('>qBB', fp.pack_block_pos(*source), 1, 0) + fp.vi(665)
    events = [(pid, data) for pid, data, _ in bot.packets[mark:]
              if pid in (6, 7) and data[:8] == expected[:8]]
    check([pid for pid, _ in events] == [6, 7] and events[1][1] == expected,
          'gateway refresh and cooldown event', source, events)
    kind, offset = fp.read_vi(events[0][1], 8)
    check(kind == 22, 'gateway update type', source, kind)
    gateway_tag(events[0][1][offset:], source, target)
    respawn = next(i for i in range(mark, len(bot.packets)) if bot.packets[i][0] == 0x50)
    gateway_chunk(battle.chunk_at(bot, respawn + 1, destination[0], destination[2]), destination, return_to)
    bot.move(*target)
    return body


def through_gateway(admin, bot, seed, number):
    inner, outer = gates(seed, number)
    ix, iy, iz = inner
    ox, oy, oz = outer
    toward = -3 if ix > 0 else 3
    home, away = (ix+toward+.5, iy-1, iz+.5), (ox+3.5, oy-2, oz+.5)
    goto(admin, bot, home)
    for pos, material in ((inner, 'end_gateway'), ((ix, iy+2, iz), 'bedrock'),
                          ((ix+toward, iy-2, iz), 'end_stone')):
        end_block(admin, pos, material)
    start = len(bot.packets)
    bot.move(ix+.5, iy, iz+.5)
    body = gateway_hop(bot, start, inner, away, outer, home)
    check(not live_crystals(bot), 'main island entities leaked to outer island')
    at = len(bot.packets)
    # Move onto the return block immediately. A second teleport must be
    # suppressed for 40 ticks, including ticks spent in the arrival callback.
    bot.move(ox+.5, oy, oz+.5)
    for pos, material in ((outer, 'end_gateway'), ((ox, oy-2, oz), 'bedrock'),
                          ((ox+3, oy-3, oz), 'end_stone')):
        end_block(admin, pos, material)
    time.sleep(.25)
    check(not any(pid == 0x50 for pid, _, _ in bot.packets[at:]), 'gateway bounced immediately')
    # On the first island deliberately obstruct the receiving platform.
    # The server must re-check it and let the traveller retry after repair.
    if number == 1:
        target = f'{ix+toward} {iy-1} {iz}'
        command(admin, f'/execute in the_end run setblock {target} stone', 'Changed the block')
        time.sleep(2.2)
        bot.move(ox+.5, oy, oz+.5)
        time.sleep(.3)
        check(not any(pid == 0x50 for pid, _, _ in bot.packets[at:]), 'teleported into obstructed target')
        command(admin, f'/execute in the_end run setblock {target} air', 'Changed the block')
    else:
        time.sleep(2.05)
    if not any(pid == 0x50 for pid, _, _ in bot.packets[at:]):
        bot.move(ox+.5, oy, oz+.5)
    gateway_hop(bot, at, outer, home, inner, away)
    print('PASS gateway', number, inner, '<->', outer, 'unique block entities, cooldown and safe return', flush=True)
    return dict(inner=inner, outer=outer, return_to=home, island=away, bytes_in_chunk=len(body))


def station(base):
    x, y, z = base
    return (x+.5 + (2 if x > 0 else -2 if x < 0 else 0), y+1.,
            z+.5 + (2 if z > 0 else -2 if z < 0 else 0))


def beam_sequence(bot, start, wire):
    out = []
    for row in crystal_meta(bot, wire, start):
        if 8 in row and row[8] is not None and (not out or out[-1] != row[8]):
            out.append(row[8])
    return out


def start_ritual(admin, players, seed, broken, events):
    first, witness = players
    goto(admin, witness, (4.5, 65, 4.5))
    stack(admin, first, 8)
    for index, base in enumerate(RITUAL):
        goto(admin, first, station(base))
        start = trigger(first, base, 61+index)
        check(wait_until(lambda: find_crystal(witness, base), 4), 'unseen ritual crystal', base)
        require_stack(admin, first, 7-index)
        synchronized(first, start, 7-index)
        if index < 3:
            end_block(admin, EXIT, 'end_portal')
            check(crystal_meta(witness, find_crystal(witness, base))[-1:] == [{8: None, 9: False}],
                  'early ritual beam or visible base', base)
    ritual = {base: find_crystal(witness, base) for base in RITUAL}
    for wire in ritual.values():
        await_beam(witness, wire, BEAM)
    end_block(admin, EXIT, 'air')
    if events:
        crystal_api(admin, witness, 10-len(broken), 4, invulnerable=[])
        paper(admin, wire=0, previous='true', crystals=4, gateways=1, respawn='PREPARING_TO_SUMMON_PILLARS')
    # Hit the last crystal while still in reach. The other three should
    # remain available, release their beams and no longer count as ritual.
    last = RITUAL[-1]
    mark = len(witness.packets)
    attack(first, ritual[last])
    check(wait_until(lambda: removed(witness, mark, ritual[last]), 5), 'failed to interrupt ritual')
    for base in RITUAL[:-1]:
        await_beam(witness, ritual[base], None)
    battle.check_exit(admin, True)
    require_stack(admin, first, 4)
    if events:
        paper(admin, wire=0, respawn='NONE', crystals=0, previous='true', gateways=1)
    print('PASS four survival placements, interrupt on one attack, reopen exit and clear beams', flush=True)
    mark = len(witness.packets)
    start = trigger(first, last, 65)
    require_stack(admin, first, 3)
    synchronized(first, start, 3)
    ritual[last] = check(wait_until(lambda: find_crystal(witness, last), 4), 'missing replacement crystal')
    for wire in ritual.values():
        await_beam(witness, wire, BEAM)
    end_block(admin, EXIT, 'air')
    # Stop after one complete pillar, before a second one can be built.
    check(wait_until(lambda: explosions(witness, mark), 14), 'first tower never rebuilt')
    bases = [pos for pos, _, _ in pillars(seed)]
    expected = [BEAM] + [(x, y+1, z) for x, y, z in bases[:2]]
    for wire in ritual.values():
        await_beam(witness, wire, expected[-1])
        check(beam_sequence(witness, mark, wire) == expected, 'pre-restart ritual beams', wire)
    x, y, z = bases[0]
    blasts = explosions(witness, mark)
    check(len(blasts) == 1 and blasts[0][:2] == ((x+.5, y, z+.5), 5.), 'first tower blast', blasts)
    check(level_events(witness, mark, 3001) == [(BEAM, 0, 0)]*9, 'preparation growls',
          level_events(witness, mark, 3001))
    if events:
        crystal_api(admin, witness, 10-len(broken), 4, invulnerable=bases[:1])
        paper(admin, wire=0, respawn='SUMMONING_PILLARS', gateways=1, healing=10-len(broken))
    return sorted(ritual)


def ritual_checkpoint(out, args, seed, info):
    with server(out, args, 'resume-death', battle.ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        players = rejoin(admin, join)
        witness = players[1]
        check(wait_until(lambda: dragons(witness), 7), 'restored death not visible')
        root, = [d['id'] for d in dragons(witness)]
        check(wait_until(lambda: metadata(witness, root) == ([0.], [9]), 4),
              'wrong ghost state', metadata(witness, root))
        check(not battle.bars(witness)[1], 'dying dragon gained a boss bar')
        info['first_xp'] = finish_kill(admin, players, root, 0, args.events)
        info['gateway1'] = through_gateway(admin, players[0], seed, 1)
        info['ritual'] = start_ritual(admin, players, seed, info['broken'], args.events)
    arena = read_arena(out)
    check(arena['defeated'] and not arena['row'] and arena['flags'] == 11 and arena['gateways'] == 1
          and arena['phase'] == 2 and 40 <= arena['elapsed'] < 80 and not arena['death'], 'ritual snapshot', arena)
    bases = [pos for pos, _, _ in pillars(seed)]
    x, y, z = bases[1]
    expected = {base: (17, 0, None) for base in bases if base not in info['broken']}
    expected[bases[0]] = (23, 2, BEAM)
    expected.update({base: (10, 1, (x, y+1, z)) for base in RITUAL})
    check(arena['crystals'] == expected, 'wrong crystal origins or targets in saved ritual', arena['crystals'])
    info['ritual_tick'] = arena['elapsed']
    print('PASS persisted ritual at pillar tick', arena['elapsed'], 'with a shielded replacement', flush=True)


def resume_ritual(admin, players, seed, info, events):
    first, witness = players
    check(not dragons(witness), 'dragon appeared before the ritual finished')
    require_stack(admin, first, 3)
    end_block(admin, EXIT, 'air')
    end_block(admin, (0, 68, 0), 'dragon_egg')
    bases = [pos for pos, _, _ in pillars(seed)]
    ritual = [check(find_crystal(witness, p), 'lost altar crystal', p) for p in RITUAL]
    if events:
        paper(admin, respawn='SUMMONING_PILLARS', healing=10-len(info['broken']), crystals=4, gateways=1)
        crystal_api(admin, witness, 10-len(info['broken']), 4, resumed=bases)
    x, y, z = bases[0]
    protected = check(find_crystal(witness, bases[0]), 'lost first tower')
    await_beam(witness, protected, BEAM)
    goto(admin, first, (x+2.5, y, z+.5))
    attempt = len(first.packets)
    attack(first, protected)
    time.sleep(.45)
    check(find_crystal(first, bases[0]) == protected and not removed(first, attempt, protected),
          'destroyed a protected pillar during rebuild')
    goto(admin, first, FOOTHOLD[first.name])
    # The ceremony runs on the server. No keys, phase mutation or administrative
    # commands advance it. The second player records an uninterrupted view.
    check(wait_until(lambda: dragons(witness), 45), 'respawn timed out', witness.error)
    root, = [d['id'] for d in dragons(witness)]
    check(wait_until(lambda: metadata(witness, root) == ([200.], [6]) and
                     len(live_crystals(witness)) == 10, 5), 'bad respawn', root, metadata(witness, root))
    check(set(live_crystals(witness).values()) == set(bases), 'missing regenerated towers', live_crystals(witness))
    expected = [(x, y+1, z) for x, y, z in bases[1:]] + [BEAM]
    for wire in ritual:
        visible = beam_sequence(witness, 0, wire)
        check(visible == expected and despawns(witness, wire) == 1,
              'beam routing or duplicate removal', wire, visible, expected)
    for wire in live_crystals(witness):
        check(crystal_meta(witness, wire)[-1] == {8: None, 9: True}, 'uncleared tower beam', wire)
    growth = level_events(witness, 0, 3001)
    check(growth == [(BEAM, 0, 0)]*24, 'summoning sound pulses', growth)
    effects = explosions(witness, 0)
    check([pos for pos, radius, _, _ in effects if radius == 5.] ==
          [(x+.5, y, z+.5) for x, y, z in bases[1:]], 'pillar explosion order', effects)
    check(len(effects) == 13 and {pos for pos, radius, _, _ in effects if radius == 6.} ==
          {(x+.5, y+1., z+.5) for x, y, z in RITUAL}, 'ritual explosion count', effects)
    account_rewards(players, 12000)
    info.update(beams=expected, ritual_explosions=len(effects)+1, growls=len(growth)+9)
    if events:
        crystal_api(admin, witness, 10, 0, invulnerable=[])
        paper(admin, wire=root, hp='200.0', previous='true', gateways=1, respawn='NONE', healing=10,
              crystals=0, bar='true', parts=8, spawns=1)
    command(admin, '/execute in the_end if block 1 64 0 air if block 0 68 0 dragon_egg', 'Test passed')
    print('PASS resumed beams, 10 regenerated spikes, 4 sacrifices, 33 pulses and one new dragon', flush=True)
    return root


def final_fight(out, args, seed, info):
    with server(out, args, 'resume-ritual', battle.ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        players = rejoin(admin, join, witness_first=True)
        root = resume_ritual(admin, players, seed, info, args.events)
        mark = kill(admin, players, root, args.events, second=True)
        info['second_xp'] = finish_kill(admin, players, root, mark, args.events, second=True)
        info['gateway2'] = through_gateway(admin, players[0], seed, 2)
        goto(admin, players[0], (4.5, 65., 4.5))
    scope = read_arena(out)
    expected = {base: (17, 2, None) for base, _, _ in pillars(seed)}
    check(scope['flags'] == 15 and scope['defeated'] and not scope['row'] and scope['gateways'] == 2
          and scope['crystals'] == expected and scope['phase'] == 5 and not scope['remaining'],
          'final state missing gateways or replacement crystal origins', scope)
    with server(out, args, 'after-second', battle.ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        players = rejoin(admin, join)
        for bot in players:
            battle.quiet(bot)
            check(wait_until(lambda: set(live_crystals(bot).values()) == set(expected), 5),
                  'missing towers on final join', bot.name)
        account_rewards(players, 12500)
        if args.events:
            paper(admin, wire=0, previous='true', respawn='NONE', healing=10, gateways=2, attempts=0)
        battle.check_exit(admin, True)
        through_gateway(admin, players[0], seed, 1)
        through_gateway(admin, players[0], seed, 2)
    check(read_arena(out) == scope, 'visiting gateways changed the saved fight')
    print('PASS two gateway pairs after cold restart, no duplicate dragon or crystal generation', flush=True)


def arena_fight(out, args):
    seed = leveldat_seed(out / 'world')
    info = death_checkpoint(out, args, seed)
    ritual_checkpoint(out, args, seed, info)
    final_fight(out, args, seed, info)
    info.update(seed=seed, restarts=3)
    return info


def stage_probe(args, mode):
    admin = ADMIN if mode == 'placement' else battle.ADMIN
    out = stage(args, 'crystal-' + mode, admin)
    if args.deps_cp:
        shutil.copyfile(args.deps_cp, out / 'tools/codegen/deps-cp.txt')
    if args.events:
        if mode == 'placement':
            compile_plugin(out, Path(__file__).with_name('crystal-plugin'), 'CrystalProbe')
        else:
            compile_plugin(out, Path(__file__).with_name('dragon-plugin'), 'DragonProbe')
    else:
        (out / 'plugins').mkdir(exist_ok=True)
    return out


def main():
    parser = arguments(__doc__)
    parser.add_argument('--scenario', choices=('placement', 'arena', 'all'), default='all')
    parser.add_argument('--events', action='store_true', help='compile the Paper API probes')
    parser.add_argument('--deps-cp', type=Path, help='alternate Paper dependency classpath file')
    args = parser.parse_args()
    modes = ('placement', 'arena') if args.scenario == 'all' else (args.scenario,)
    for mode in modes:
        out = stage_probe(args, mode)
        results = placement(out, args) if mode == 'placement' else arena_fight(out, args)
        results.update(protocol=774, events_enabled=args.events, mode=mode)
        (out / 'result.json').write_text(json.dumps(results, indent=2) + '\n', encoding='utf8')
        print('PASS', out / 'result.json', flush=True)


if __name__ == '__main__':
    main()
