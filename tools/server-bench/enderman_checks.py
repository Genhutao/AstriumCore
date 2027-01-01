"""Protocol 774 Enderman gaze, activation, plugin targeting, safe teleport, arrows and water."""
from __future__ import annotations

import json
import math
from pathlib import Path
import struct
import time

import functional_probe as fp
from arrow_checks import arrow_spawns, meta, removed
from command_probe import decode_sound_events, wait_until
from dragon_battle_probe import attack, check
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from player_death_probe import receive, respawn

ADMIN, VIEWER, OTHER = 'EnderObserver', 'EnderViewer', 'EnderOther'
FAR, NEAR, ORIGIN = (.5, -59., .5), (.5, -59., 4.), (.5, -59., 7.5)
EXIT = (4.5, -59., 5.5)
MODES = ('api', 'move', 'recursive', 'toward', 'cow', 'blocked', 'block', 'disguise', 'force',
         'notarget', 'clear', 'creative', 'self', 'redirect', 'allow', 'escape', 'veto',
         'staremove', 'distant', 'arrowdeny', 'arrow', 'wetveto', 'wetdamage', 'water', 'rain', 'daylight', 'melee', 'universal', 'forgive', 'remember', 'restart')
MELEE = ('melee', 'universal', 'forgive', 'remember')


def paper(admin, action='stats', **wanted):
    reply = command(admin, '/enderprobe ' + action, 'EM ').decode('utf8', 'replace')
    row = dict(entry.split('=', 1) for entry in reply.split('EM ', 1)[1].split(' end', 1)[0].split())
    wanted['errors'] = '-'
    for key, value in wanted.items():
        expected = str(value).lower() if isinstance(value, bool) else str(value)
        check(row.get(key) == expected, 'Enderman event', action, key, expected, row)
    return row


def poll(admin, predicate, timeout=6):
    end = time.monotonic() + timeout
    while True:
        row = paper(admin)
        if predicate(row):
            return row
        check(time.monotonic() < end, 'Enderman timeout', row)
        time.sleep(.055)


def position(row):
    return tuple(map(float, row['pos'].split(',')))


def inside(row):
    # Native wandering can vary the feet within the enclosed 1x1 column. A .6-wide
    # Enderman is clear of all three walls exactly when its center stays in this region.
    x, y, z = position(row)
    return abs(y + 59) < .001 and abs(x - .5) <= .201 and abs(z - 7.5) <= .201


def ticks(admin, count):
    first = int(paper(admin)['now'])
    return poll(admin, lambda row: int(row['now']) >= first + count, timeout=max(6, count / 10))


def look(bot, location, on):
    pitch = -math.degrees(math.atan2(2.55 - 1.62, ORIGIN[2] - location[2])) if on else 0.
    bot.send(0x1e, struct.pack('>dddffB', *location, 0. if on else 180., pitch, 1))


def flags(bot, start, wire, key, expected):
    return any(bytes((key, 8, int(expected))) in body for body in meta(bot, start, wire))


def teleport_signal(bot, start, wire, moved):
    def sounds():
        return [sound for sound in decode_sound_events(bot.packets, start) if sound[:2] == (569, 5)]

    def particles():
        return [struct.unpack_from('>ddd', body, 2) for pid, body, _ in bot.packets[start:]
                if pid == 0x2e and len(body) == 47 and body[46] == 58 and
                struct.unpack_from('>i', body, 42)[0] == 16]

    def arrived():
        for pid, body, _ in bot.packets[start:]:
            if pid != 0x23:
                continue
            entity, off = fp.read_vi(body)
            if entity == wire and math.dist(struct.unpack_from('>ddd', body, off), EXIT) < .35:
                return True
        return False

    if moved:
        check(wait_until(lambda: len(sounds()) >= 2 and len(particles()) >= 2 and arrived(), 4),
              'missing teleport feedback', bot.name, wire, sounds(), particles(), arrived())
        check(len(sounds()) == len(particles()) == 2 and math.dist(particles()[1], (4.5, -57.65, 5.5)) < .01,
              'teleport endpoint count', bot.name, sounds(), particles())
    else:
        check(not sounds() and not particles() and not arrived(), 'veto leaked teleport', bot.name, sounds(), particles())


def prepare(admin, bot, mode):
    command(admin, '/difficulty normal', 'The difficulty has been set to')
    point = NEAR if mode in ('staremove', 'veto', 'escape') else FAR
    if mode in MELEE:
        point = (.5, -59., 4.85)
    tp(admin, bot, point, ADMIN)
    look(bot, point, False)
    if mode in ('disguise', 'force'):
        command(admin, f'/item replace entity {VIEWER} armor.head with carved_pumpkin', 'Replaced')
    start = len(bot.packets)
    command(admin, '/summon enderman 0.5 -59 7.5', 'Summoned new')
    check(wait_until(lambda: arrow_spawns(bot, start, 41), 5), 'no Enderman', mode)
    actor, = arrow_spawns(bot, start, 41)
    wire = actor[0]
    row = paper(admin, 'watch ' + str(wire), alive=True, target='-', scream=False, stared=False)
    check(inside(row), 'wrong origin', row)
    paper(admin, 'mode ' + mode)
    return point, start, wire


def api(admin, bot, wire):
    start = len(bot.packets)
    paper(admin, 'flags true true', scream=True, stared=True, target='-')
    check(wait_until(lambda: all(flags(bot, start, wire, key, True) for key in (17, 18)), 4),
          'missing screaming metadata', meta(bot, start, wire))
    start = len(bot.packets)
    paper(admin, 'flags false false', scream=False, stared=False)
    check(wait_until(lambda: all(flags(bot, start, wire, key, False) for key in (17, 18)), 4),
          'missing calm metadata', meta(bot, start, wire))
    paper(admin, 'self', result=False, moves=0)
    reports = {}
    for veto in ('veto', 'null', 'nan', 'cold', 'otherworld', 'solid'):
        paper(admin, 'mode ' + veto)
        row = paper(admin, 'jump', result=False, order='M', moves=1, escapes=0)
        check(inside(row), 'moved despite veto', row)
        reports[veto] = row
    return reports


def shoot(admin, bot):
    command(admin, f'/item replace entity {VIEWER} weapon.mainhand with bow', 'Replaced')
    command(admin, f'/item replace entity {VIEWER} hotbar.8 with arrow 4', 'Replaced')
    mark = len(bot.packets)
    bot.send(0x40, fp.vi(0) + fp.vi(37) + struct.pack('>ff', 0., 0.))
    check(bot.wait_packet(lambda packet: packet[0] == 4 and fp.read_vi(packet[1])[0] == 37,
                          start=mark, timeout=5), 'bow not ready')
    ticks(admin, 24)
    bot.player_action(5, 0, 0, 0, 0, 38)
    check(wait_until(lambda: arrow_spawns(bot, mark), 5), 'bow did not launch')


def climate(admin, mode):
    command(admin, '/gamerule advance_time false', 'set to: false')
    command(admin, '/gamerule advance_weather false', 'set to: false')
    command(admin, '/time set 6000', 'Set the time to 6000')
    command(admin, '/weather clear 600s', 'Set the weather to')

    def roof(block):
        command(admin, '/setblock 0 -56 7 ' + block, 'Changed the block')

    def sheltered(label):
        state = ticks(admin, 30)
        check(inside(state) and state['order'] == '-' and float(state['hp']) == 40., label, state)

    if mode == 'rain':
        # A motion-blocking transparent roof transmits sky but keeps rain out.
        roof('glass')
        command(admin, '/weather rain 600s', 'Set the weather to')
        sheltered('glass cover')
        command(admin, '/fill 3 -56 4 5 -56 6 glass', 'Successfully filled')
        for name in ('desert', 'snowy_plains', 'plains'):
            # Cover all eight perturbed quart centres around the mob, including
            # neighbours across x=0 and z=8.
            command(admin, '/fillbiome -4 -64 0 7 -49 11 ' + name, 'biome entry/entries set')
            if name == 'desert':
                roof('air')
            if name != 'plains':
                sheltered(name)
        row = poll(admin, lambda r: int(r['moves']) > 0)
        check(row['reason'] == 'DROWN' and row['order'] == 'WEM' and row['rewrites'] == '1' and
              float(row['hp']) == 39., 'rain escape', row)
        command(admin, '/weather clear 600s', 'Set the weather to')
        roof('obsidian')
        return row

    # Check the full initial grace interval on an open column, then let
    # that interval expire under a solid roof. Test night and daylight
    # separately, including an EscapeEvent veto before the successful move.
    roof('air')
    early = poll(admin, lambda row: int(row['age']) >= 560, timeout=45)
    check(early['order'] == '-' and int(early['age']) < 600, 'early sunlight escape', early)
    roof('obsidian')
    poll(admin, lambda row: int(row['age']) >= 630, timeout=10)
    sheltered('opaque cover')
    command(admin, '/time set 18000', 'Set the time to 18000')
    roof('air')
    sheltered('night')
    paper(admin, 'mode escape')
    command(admin, '/time set 6000', 'Set the time to 6000')
    veto = poll(admin, lambda r: int(r['escapes']) > 0, timeout=27)
    check(veto['reason'] == 'RUNAWAY' and veto['moves'] == '0' and inside(veto), 'daylight veto', veto)
    paper(admin, 'mode daylight')
    row = poll(admin, lambda r: int(r['moves']) > 0, timeout=27)
    check(row['order'] == 'EM' and row['reason'] == 'RUNAWAY' and row['rewrites'] == '1' and
          float(row['hp']) == 40., 'retreat from daylight', row)
    roof('obsidian')
    return row


def trial(admin, bot, other, mode):
    if mode in MELEE or mode == 'restart':
        # Closer than the real attacker. Reconnect this player first to reuse the old network slot.
        tp(admin, other, (2.5, -59., 7.5), ADMIN)
        look(other, (2.5, -59., 7.5), False)
    witness = len(admin.packets)
    point, start, wire = prepare(admin, bot, mode)
    if mode == 'api':
        row = api(admin, bot, wire)
    elif mode in ('move', 'recursive', 'toward', 'cow'):
        if mode == 'cow':
            command(admin, '/summon cow 7.5 -59 3.5', 'Summoned new')
            check(wait_until(lambda: arrow_spawns(bot, start, 30), 4), 'no cow')
        action = {'move': 'random', 'recursive': 'jump'}.get(mode, mode)
        if mode in ('cow', 'toward'):
            paper(admin, 'mode move')
        row = paper(admin, action, result=True, order='M', moves=1, escapes=0, rewrites=1)
        check(math.dist(position(row), EXIT) < .01, 'plugin destination not applied', row)
    elif mode in ('rain', 'daylight'):
        row = climate(admin, mode)
    elif mode.startswith('wet') or mode == 'water':
        command(admin, '/setblock 0 -59 7 water', 'Changed the block')
        row = poll(admin, lambda r: int(r['wet']) > 0)
        if mode == 'wetveto':
            row = paper(admin, hp=40., damage=0)
        elif mode == 'wetdamage':
            row = poll(admin, lambda r: int(r['escapes']) > 0)
            check(row['reason'] == 'DROWN' and int(row['moves']) == 0 and
                  float(row['hp']) == 40. - int(row['wet']) * 3, 'water edit', row)
        else:
            row = poll(admin, lambda r: int(r['moves']) > 0)
            check(row['reason'] == 'DROWN' and int(row['rewrites']) == 1 and float(row['hp']) < 40.,
                  'water escape', row)
        command(admin, '/setblock 0 -59 7 air', 'Changed the block')
    elif mode in MELEE:
        universal = str(mode == 'universal').lower()
        forgive = str(mode != 'remember').lower()
        command(admin, '/gamerule universal_anger ' + universal, 'is now set to: ' + universal)
        command(admin, '/gamerule forgive_dead_players ' + forgive, 'is now set to: ' + forgive)
        bot.send(0x1e, struct.pack('>dddffB', *point, 0., 0., 1))
        attack(bot, wire)
        who = OTHER if mode == 'universal' else VIEWER
        poll(admin, lambda data: data['target'] == who)
        row = paper(admin, damage=1, stares=0, stared=False, scream=True, target=who)
        check(float(row['hp']) < 40., 'melee damage', row)
        if mode == 'universal':
            command(admin, '/gamerule universal_anger false', 'is now set to: false')
            row = poll(admin, lambda data: data['target'] == '-' and data['scream'] == 'false')
        if mode in ('forgive', 'remember'):
            death = len(bot.packets)
            command(admin, '/kill ' + VIEWER, 'Killed')
            receive(bot, 0x42, death)
            respawn(bot)
            tp(admin, bot, FAR, ADMIN)
            look(bot, FAR, False)
            ticks(admin, 10)
            retain = mode == 'remember'
            row = paper(admin, stares=0, scream=retain, target=VIEWER if retain else '-')
            command(admin, '/gamerule forgive_dead_players true', 'is now set to: true')
    elif mode.startswith('arrow'):
        shoot(admin, bot)
        poll(admin, lambda r: int(r['escapes']) > 0)
        row = paper(admin, arrows=1, escapes=1, reason='INDIRECT', moves=int(mode == 'arrow'), damage=0, hp=40.)
        if mode == 'arrow':
            check(int(row['rewrites']) == 1, 'missed arrow edit', row)
        command(admin, f'/clear {VIEWER} bow', 'Cleared 1 item')
        command(admin, f'/clear {VIEWER} arrow', 'Cleared')
    else:
        if mode == 'blocked':
            command(admin, '/setblock 0 -57 6 obsidian', 'Changed the block')
            look(bot, point, True)
            ticks(admin, 13)
            before = int(paper(admin, stares=0, targets=0, target='-')['now'])
            command(admin, '/setblock 0 -57 6 air', 'Changed the block')
        else:
            before = int(paper(admin)['now'])
            look(bot, point, True)
        row = poll(admin, lambda r: int(r['stares']) > 0)
        check(row['viewer'] == VIEWER and int(row['first']) - before >= 4, 'gaze threshold', row, before)
        if mode in ('block', 'disguise'):
            row = paper(admin, targets=0, target='-', scream=False, stared=False)
            check(int(row['masked']) == (int(row['stares']) if mode == 'disguise' else 0), 'head gear', row)
        elif mode in ('notarget', 'clear', 'creative', 'self'):
            row = paper(admin, target='-', scream=False, stared=False, original=VIEWER)
            check(int(row['targets']) >= 1, 'no target event', row)
        else:
            expected = OTHER if mode == 'redirect' else VIEWER
            row = poll(admin, lambda r: r['target'] == expected)
            check(row['original'] == VIEWER and row['order'].startswith('ST') and int(row['targets']) == 1,
                  'targeting order', row)
            if mode == 'force':
                check(row['masked'] == '1', 'missing default veto', row)
            if mode in ('escape', 'veto', 'staremove'):
                row = poll(admin, lambda r: int(r['escapes']) > 0)
                check(row['reason'] == 'STARE', 'stare escape', row)
                if mode == 'staremove':
                    check(row['moves'] == '1' and row['rewrites'] == '1', 'missing move', row)
                else:
                    check((int(row['moves']) == 0) == (mode == 'escape') and inside(row),
                          'escape veto', row)
            elif mode == 'distant':
                point = (.5, -59., -14.5)
                tp(admin, bot, point, ADMIN)
                look(bot, point, False)
                row = poll(admin, lambda r: int(r['moves']) > 0)
                check(row['escapes'] == '0', 'approach should only dispatch teleport', row)
            else:
                check(row['scream'] == row['stared'] == 'true' and
                      wait_until(lambda: all(flags(bot, start, wire, key, True) for key in (17, 18)), 3),
                      'angry state', row, meta(bot, start, wire))
        look(bot, point, False)
        if mode in ('disguise', 'force'):
            command(admin, f'/clear {VIEWER} carved_pumpkin', 'Cleared 1 item')
    if mode == 'restart':
        return row
    if mode in ('api', 'move', 'recursive', 'toward', 'cow', 'veto', 'escape', 'arrow', 'arrowdeny', 'water',
                'wetdamage', 'wetveto', 'rain', 'daylight'):
        moved = mode in ('move', 'recursive', 'toward', 'cow', 'arrow', 'water', 'rain', 'daylight')
        for peer, mark in ((bot, start), (admin, witness)):
            teleport_signal(peer, mark, wire, moved)
    command(admin, '/difficulty peaceful', 'The difficulty has been set to')
    check(wait_until(lambda: removed(bot, start, wire), 4), 'not removed', mode)
    paper(admin, 'stale', alive=False)
    if mode == 'rain':
        # Do not leave a free-roaming Enderman in fading rain after testing
        # the first escape. The next trial starts with a clear weather level.
        ticks(admin, 108)
        command(admin, '/fill 3 -56 4 5 -56 6 air', 'Successfully filled')
    return row


def resume(args, out):
    with server(out, args, 'enderman-restored', ADMIN, properties={'difficulty': 'normal'},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        other = join(OTHER)
        fp.wait_initial_sync(other)
        check(wait_until(lambda: arrow_spawns(other, 0, 41), 5), 'missing restored Enderman')
        restored, = arrow_spawns(other, 0, 41)
        # The probe resolves a watched mob by ID independently of player login order.
        paper(admin, 'watch ' + str(restored[0]), alive=True, target='-')
        ticks(admin, 7)
        paper(admin, target='-', stares=0)
        bot = join(VIEWER)
        fp.wait_initial_sync(bot)
        row = poll(admin, lambda current: current['target'] == VIEWER)
        check(row['stares'] == '0' and row['targets'] == '0' and row['scream'] == 'true',
              'retained UUID or anger state', row)
        print('PASS player UUID restored after reconnect in reversed order', flush=True)
        return row


def run(args):
    out = stage(args, 'enderman', ADMIN)
    compile_plugin(out, Path(__file__).with_name('enderman-plugin'), 'EndermanProbe')
    rows = {}
    with server(out, args, 'enderman', ADMIN, properties={'difficulty': 'peaceful'},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        bot, other = join(VIEWER), join(OTHER)
        fp.wait_initial_sync(bot)
        fp.wait_initial_sync(other)
        command(admin, '/gamerule mobGriefing false', 'is now set to: false')
        command(admin, '/gamemode creative ' + ADMIN, 'Creative')
        command(admin, '/gamemode survival ' + VIEWER, 'Survival')
        command(admin, '/gamemode survival ' + OTHER, 'Survival')
        tp(admin, admin, (6.5, -59., 6.5), ADMIN)
        tp(admin, other, (10.5, -59., .5), ADMIN)
        look(other, (10.5, -59., .5), False)
        # A two-high eye window keeps a line of sight but stops the Enderman walking out.
        command(admin, '/fill -1 -59 6 1 -56 8 obsidian', 'Successfully filled')
        command(admin, '/fill 0 -59 7 0 -57 7 air', 'Successfully filled')
        command(admin, '/fill 0 -58 6 0 -57 6 air', 'Successfully filled')
        modes = args.only or MODES
        for mode in sorted(modes, key=lambda m: m == 'restart'):
            row = trial(admin, bot, other, mode)
            rows[mode] = row
            print('PASS', mode, row.get('order', '-'), row.get('reason', '-'), flush=True)
    if 'restart' in rows:
        rows['resume'] = resume(args, out)
    (out / 'result.json').write_text(json.dumps(rows, indent=2) + chr(10), encoding='utf8')
    print(f'PASS {len(rows)} Enderman cases', out / 'result.json', flush=True)
    return rows


if __name__ == '__main__':
    parser = arguments(__doc__)
    parser.add_argument('--only', nargs='+', choices=MODES)
    run(parser.parse_args())
