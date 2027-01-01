"""Protocol 774 skeleton family, arrow identity, hit cancellation, shields, fire and potion effects."""
from __future__ import annotations

import json
import math
import struct
import time
from pathlib import Path

import functional_probe as fp
from arrow_checks import arrow_spawns, meta, removed
from command_probe import wait_until
from dragon_battle_probe import check
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from player_death_probe import decode_set_health

ADMIN, TARGET = 'ArrowObserver', 'ArrowTarget'
ORIGIN = (.5, -59., .5)
TYPES = {'skeleton': (115, 0, 0), 'stray': (128, 9154528, 600),
         'bogged': (16, 8889187, 100), 'parched': (97, 4738376, 600)}
MODES = ('natural', 'normal', 'cancel', 'remove', 'launchcancel', 'freeze', 'ownerleft', 'hitcancel', 'hitremove',
         'damagecancel', 'rewrite', 'stray', 'bogged', 'parched', 'effectcancel', 'strong',
         'burn', 'combustcancel', 'shield', 'cowkill', 'cow', 'cowweak', 'cowpoison')


def paper(admin, op='stats', **wanted):
    line = command(admin, '/skeletonprobe ' + op, 'SA ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in line.split('SA ', 1)[1].split(' end', 1)[0].split())
    wanted['errors'] = '-'
    for key, value in wanted.items():
        expected = str(value).lower() if isinstance(value, bool) else str(value)
        check(row.get(key) == expected, 'skeleton plugin', op, key, expected, row)
    return row


def poll(admin, predicate, timeout=5):
    until = time.monotonic() + timeout
    while True:
        row = paper(admin)
        if predicate(row):
            return row
        check(time.monotonic() < until, 'timed out', row)
        time.sleep(.06)


def trial(admin, bot, mode):
    kind = mode if mode in TYPES else 'stray' if mode in (
        'strong', 'shield', 'ownerleft', 'effectcancel', 'damagecancel', 'hitremove', 'hitcancel', 'cow') else 'skeleton'
    kind = {'cowweak': 'parched', 'cowpoison': 'bogged'}.get(mode, kind)
    type_id, color, ticks = TYPES[kind]
    # Passive cows survive /difficulty peaceful. Keep each trial on a separate line of fire.
    x = {'cowweak': -9.5, 'cowpoison': 10.5}.get(mode, .5)
    command(admin, '/difficulty normal', 'The difficulty has been set to')
    paper(admin, 'rest', hp=20., fire=0)
    tp(admin, bot, (x, -59., .5), ADMIN)
    if mode == 'shield':
        command(admin, f'/item replace entity {TARGET} weapon.offhand with shield', 'Replaced')
        bot.send(0x1e, struct.pack('>dddffB', *ORIGIN, 0., 0., 1))
        bot.send(0x40, fp.vi(1) + fp.vi(101) + struct.pack('>ff', 0., 0.))
        poll(admin, lambda row: row['blocking'] == 'true')
    ready = paper(admin, mode, hits=0, shots=0, alive=False)
    start = len(bot.packets)
    command(admin, f'/summon {kind} {x} -59 6.5', 'Summoned new')
    check(wait_until(lambda: arrow_spawns(bot, start, type_id), 4), 'no archer', mode)
    actor, = arrow_spawns(bot, start, type_id)
    owner = actor[0]
    if mode == 'natural':
        end = time.monotonic() + 5
        while paper(admin, 'draw')['draw'] == '0':
            check(time.monotonic() < end, 'no active bow')
            time.sleep(.06)
    row = poll(admin, lambda data: data['shots'] != '0')
    check(int(row['first']) - int(ready['now']) >= 19 and int(row['owner']) == owner, 'bow charge', row, ready)
    equipment = fp.vi(owner) + bytes((0, 1)) + fp.vi(894) + bytes(2)
    check(any(pid == 0x64 and bytes(body) == equipment for pid, body, _ in bot.packets[start:]),
          'bow equipment', owner)
    drawing = bytes((8, 0, 1, 15, 0, 4, 255))
    check(drawing in meta(bot, start, owner), 'missing bow pose', meta(bot, start, owner))
    check(wait_until(lambda: any(body.startswith(bytes((8, 0, 0, 15, 0)))
                                for body in meta(bot, start, owner)), 2), 'missing release pose')
    if mode in ('cancel', 'remove', 'launchcancel'):
        row = paper(admin, order='SL' if mode == 'launchcancel' else 'S', hits=0, alive=False, hp=20.)
        check(not arrow_spawns(bot, start), 'cancelled arrow published', row)
    else:
        check(wait_until(lambda: arrow_spawns(bot, start), 4), 'no arrow', row, paper(admin))
        arrow, = arrow_spawns(bot, start)
        wire, uid, pos, velocity, _, shooter = arrow
        check(shooter == owner and wire == int(row['wire']) and uid == row['uuid'], 'arrow identity', arrow, row)
        if color:
            check(wait_until(lambda: any(bytes((11, 1)) + fp.vi(color) in body
                                         for body in meta(bot, start, wire)), 2),
                  'effect color', color, meta(bot, start, wire))
        if mode in ('freeze', 'ownerleft') or mode.startswith('cow'):
            check(math.hypot(*velocity) < .001, 'frozen shot moving', arrow)
            poll(admin, lambda data: int(data['trackers']) >= 2)
        if mode == 'natural':
            check(1.28 < math.hypot(*velocity) < 1.93 and velocity[2] < 0 and
                  abs(pos[1] - (-59. + 1.74 - .1)) < .01, 'native unedited aim', arrow)
            row = poll(admin, lambda data: int(data['shots']) > 1)
            check(int(row['gap']) == 60 and len(arrow_spawns(bot, start)) == 1, 'bow cadence', row)
        elif mode == 'ownerleft':
            command(admin, '/difficulty peaceful', 'The difficulty has been set to')
            check(wait_until(lambda: removed(bot, start, owner), 4), 'owner did not leave')
            command(admin, '/difficulty normal', 'The difficulty has been set to')
            paper(admin, 'release')
            poll(admin, lambda data: data['hits'] != '0')
            row = paper(admin, order='SLHDP', hits=1, effects=1, damage=1, hp=17.)
            check(int(row['ticks']) > 0 and wait_until(lambda: removed(bot, start, wire), 4),
                  'orphaned arrow did not commit', row)
        elif mode == 'freeze':
            row = paper(admin, 'discard', hits=0, damage=0, alive=False)
            check(wait_until(lambda: removed(bot, start, wire), 4), 'arrow not discarded')
        elif mode.startswith('cow'):
            command(admin, f'/summon cow {x} -59 3.5', 'Summoned new')
            check(wait_until(lambda: arrow_spawns(bot, start, 30), 3), 'no cow')
            cow = arrow_spawns(bot, start, 30)[0][0]
            paper(admin, 'aim')
            poll(admin, lambda data: int(data['damage']) == 1)
            if mode == 'cowkill':
                row = paper(admin, order='SLHDX', target='COW', hp=20., deaths=1)
                check(wait_until(lambda: removed(bot, start, cow), 3), 'mob death')
            else:
                row = paper(admin, order='SLHDP', target='COW', hp=20., deaths=0, effects=1)
                check(0 < float(row['cowhp']) < 10. and 0 < int(row['cowticks']) <= ticks,
                      'cow health or remaining effect', row)
                if mode == 'cowpoison':
                    veto = poll(admin, lambda data: int(data['poison']) > 0)
                    check(int(veto['poison']) == 1 and float(veto['cowhp']) == 7., 'poison veto', veto)
                    row = poll(admin, lambda data: int(data['poison']) > 1)
                    check(float(row['cowhp']) == 1. and int(row['deaths']) == 0, 'nonlethal poison', row)
                    row = poll(admin, lambda data: data['cowticks'] == '0', 8)
                    check(float(row['cowhp']) == 1. and int(row['deaths']) == 0, 'poison expiry', row)
        else:
            check(.99 < math.hypot(*velocity) < 1.01, 'velocity rewrite', arrow)
            poll(admin, lambda data: data['hits'] != '0')
            if mode in ('hitcancel', 'hitremove'):
                if mode == 'hitcancel':
                    # The plugin only vetoes the first contact. Check again after the arrow has left
                    # this player's hit box so a second callback can neither damage nor poison them.
                    poll(admin, lambda data: int(data['now']) - int(data['first']) >= 15)
                row = paper(admin, order='SLH', hits=1, damage=0, hp=20., effects=0)
            elif mode == 'damagecancel':
                row = paper(admin, order='SLHD', hp=20., effects=0)
            elif mode == 'shield':
                row = paper(admin, order='SLHD', amount=0., hp=20., blocking=True, effects=0)
                check(not any(pid == 0x19 and fp.read_vi(data)[0] == bot.entity_id
                              for pid, data, _ in bot.packets[start:]), 'blocked damage packet')
                bot.player_action(5, 0, 0, 0, 0, 102)
                poll(admin, lambda data: data['blocking'] == 'false')
                command(admin, f'/clear {TARGET} shield', 'Cleared 1 item')
            else:
                burning = mode in ('burn', 'combustcancel')
                row = paper(admin, target='PLAYER', order='SLHD' + ('P' if ticks else 'C' if burning else ''),
                            damage=1, raw=3., amount=2. if mode == 'rewrite' else 3.,
                            effects=int(bool(ticks)), burns=int(burning))
                hp = 20. - float(row['amount'])
                check(wait_until(lambda: hp in decode_set_health(bot.packets, start), 3), 'player health', row)
                check((int(row['fire']) > 0) == (mode == 'burn'), 'fire', row)
                if mode == 'strong':
                    check(int(row['level']) == 2 and int(row['ticks']) > 600, 'stronger potion replaced', row)
                elif ticks and mode != 'effectcancel':
                    check(int(row['level']) == 0 and 0 < int(row['ticks']) <= ticks, 'potion duration', row)
                else:
                    check(int(row['ticks']) == 0, 'unexpected player potion', row)
    command(admin, '/difficulty peaceful', 'The difficulty has been set to')
    check(wait_until(lambda: removed(bot, start, owner), 4), 'archer retained by peaceful', mode)
    return row


def run(args):
    out = stage(args, 'skeleton', ADMIN)
    compile_plugin(out, Path(__file__).with_name('skeleton-plugin'), 'SkeletonProbe')
    rows = {}
    with server(out, args, 'skeleton', ADMIN, properties={'difficulty': 'peaceful'},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        bot = join(TARGET)
        fp.wait_initial_sync(bot)
        command(admin, '/gamerule naturalRegeneration false', 'is now set to: false')
        command(admin, '/gamemode survival ' + TARGET, 'Survival')
        tp(admin, admin, (6.5, -59., 6.5), ADMIN)
        command(admin, f'/item replace entity {TARGET} hotbar.8 with arrow 19', 'Replaced')
        command(admin, '/fill -7 -59 -2 7 -52 -2 obsidian', 'Successfully filled')
        for mode in args.only or MODES:
            row = trial(admin, bot, mode)
            rows[mode] = row
            print('PASS', mode, row['order'], row['target'], row['hp'], flush=True)
    (out / 'result.json').write_text(json.dumps(rows, indent=2) + chr(10), encoding='utf8')
    print(f'PASS {len(rows)} skeleton cases', out / 'result.json', flush=True)
    return rows


if __name__ == '__main__':
    parser = arguments(__doc__)
    parser.add_argument('--only', nargs='+', choices=MODES)
    run(parser.parse_args())
