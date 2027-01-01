"""Cross-dimensional portal search, frame CAS, cancellation and redirected arrival."""
from __future__ import annotations

import json
import math
from pathlib import Path
import struct
import time

import functional_probe as fp
from dimension_probe import parse_respawn, parse_sync_pos
from nether_portal_checks import ADMIN, check, click, frame, tp
from paper_probe_host import arguments, command, compile_plugin, server, stage

FROM = (15.5, -59., 5.5)
OUTSIDE = (15.5, -59., 8.5)


def paper(admin, operation='read', **expected):
    reply = command(admin, '/pairprobe ' + operation, 'PT ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in reply.split('PT ', 1)[1].split(' end', 1)[0].split())
    expected['errors'] = '-'
    for key, value in expected.items():
        check(row.get(key) == str(value), 'portal travel', operation, key, value, row)
    return row


def nether(admin, cmd, result='Test passed'):
    return command(admin, '/execute in the_nether ' + cmd, result)


def coordinate(value):
    return tuple(map(float, value.split(',')[1:]))


def arrival(bot, start, expected, facing):
    dim = check(bot.wait_packet(lambda p: p[0] == 0x50, 20, start), 'respawn', expected, bot.error)
    check(parse_respawn(dim[1])[1] == 'minecraft:' + expected, 'destination', parse_respawn(dim[1]))
    sync = check(bot.wait_packet(lambda p: p[0] == 0x46, 15, start), 'position', expected, bot.error)
    _, off = fp.read_vi(sync[1])
    check(struct.unpack_from('>ff', sync[1], off+48) == facing, 'yaw/pitch', sync[1].hex(), facing)
    check(bot.wait_packet(lambda p: p[0] == 0x2c, 15, start), 'chunks', expected)
    point = parse_sync_pos(sync[1])[1:]
    bot.move(*point)
    return point


def wait_order(admin, order, timeout=8):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        row = paper(admin)
        if row['order'] == order:
            return row
        if row['order'] != '-' and not order.startswith(row['order']):
            raise AssertionError(('unexpected order', order, row))
        time.sleep(.12)
    raise AssertionError(('events missing', order, paper(admin)))


def run(args):
    out = stage(args, 'portal-travel', ADMIN)
    compile_plugin(out, Path(__file__).with_name('portal-travel-plugin'), 'PortalTravelProbe')
    report = {}
    with server(out, args, 'pairs', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        command(admin, '/gamerule players_nether_portal_default_delay 0', 'is now set to: 0')
        command(admin, '/gamerule players_nether_portal_creative_delay 0', 'is now set to: 0')
        tp(admin, admin, (15.5, -59., 7.5))
        border, cells = frame(admin)
        paper(admin, 'equip')
        click(admin, border, 5, 0, 1)
        command(admin, '/execute if block 15 -59 5 nether_portal', 'Test passed')
        tp(admin, admin, (17.5, -59., 8.5))

        def enter(mode):
            bot = join('Traveler' + str(len(report)))
            fp.wait_initial_sync(bot)
            tp(admin, bot, OUTSIDE)
            paper(admin, mode + ' ' + bot.name, order='-')
            start = len(bot.packets)
            bot.move(*FROM)
            return bot, start

        def denied(mode, order, cancelled=0):
            bot, start = enter(mode)
            wait_order(admin, order)
            # Stay inside briefly. A denied trip must not spam the event each tick.
            time.sleep(.36)
            bot.move(*OUTSIDE)
            row = paper(admin, order=order, cancelled=cancelled, radius=16, creation=16,
                        before='world,15.5,-59.0,5.5', scaled='world_nether,1.9375,-59.0,0.6875')
            check(not any(p[0] == 0x50 for p in bot.packets[start:]), 'denied trip transferred', mode)
            check(row['pos'].startswith('world,'), 'left source', mode, row)
            if 'P' in order:
                check(row['panels'] == '6' and row['gate'] != '-', 'pair proposal missing', row)
                pos = row['gate'].replace(',', ' ')
                block = 'nether_portal' if mode == 'exitcancel' else 'air'
                nether(admin, f'if block {pos} {block}')
                if mode == 'small':
                    x, y, z = map(int, row['gate'].split(','))
                    check((x, z) == (10, 5), 'creation radius was ignored', row)
                if mode == 'replace':
                    side = row['side'].replace(',', ' ')
                    nether(admin, f'if block {side} stone')
                    nether(admin, f'run setblock {side} air', 'Changed the block')
            report[mode] = row
            print('PASS', mode, row, flush=True)
            bot.close()

        denied('searchcancel', 'S', 1)
        denied('wrongworld', 'S')
        denied('nocreate', 'S')
        denied('paircancel', 'SP', 1)
        denied('truncate', 'SP')
        denied('edit', 'SP')
        denied('replace', 'SP')
        # Prepare one deterministic column in the destination world.
        nether(admin, 'run fill 7 91 2 13 96 8 stone', 'Successfully filled')
        nether(admin, 'run fill 7 92 2 13 96 8 air', 'Successfully filled')
        denied('small', 'SP', 1)
        denied('exitcancel', 'SPT', 1)
        denied('restrict', 'S')
        nether(admin, 'run setblock 10 91 5 netherrack', 'Changed the block')
        for danger in ('stone', 'fire', 'lava'):
            nether(admin, f'run setblock 10 92 5 {danger}', 'Changed the block')
            denied(danger, 'ST')

        bot, mark = enter('reuse')
        point = arrival(bot, mark, 'the_nether', (-102.25, 33.5))
        row = wait_order(admin, 'STA')
        check(coordinate(row['actual']) == point and row['panels'] == '0' and row['radius'] == '16',
              'must find existing Nether portal without construction', row, point)
        report['reuse'] = row
        print('PASS reuse', row, flush=True)

        # Stay on the panel beyond the former 200-tick timeout. Only stepping
        # away lets the player's ten-tick counter run down.
        mark = len(bot.packets)
        initial = paper(admin, 'return ' + bot.name, order='-', cooldown=10)
        deadline = time.monotonic() + 25
        while time.monotonic() < deadline:
            time.sleep(.65)
            inside = paper(admin, order='-', cooldown=10)
            if int(inside['now']) - int(initial['now']) > 200:
                break
        else:
            raise AssertionError(('server clock stalled on panel', initial, inside))
        check(not any(p[0] == 0x50 for p in bot.packets[mark:]), 'bounced on panel', inside)
        # A diagonal step leaves both X- and Z-oriented panels.
        outside = (point[0] + 1., point[1], point[2] + 1.)
        bot.move(*outside)
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline:
            free = paper(admin, order='-')
            if free['cooldown'] == '0':
                break
            time.sleep(.06)
        else:
            raise AssertionError(('cooldown did not expire off panel', inside, free))
        check(coordinate(free['pos']) == outside and int(free['now']) - int(inside['now']) >= 9,
              'travel delay after leaving', outside, inside, free)
        check(not any(p[0] == 0x50 for p in bot.packets[mark:]), 'bounced after leaving', free)
        bot.move(*point)
        dest = arrival(bot, mark, 'overworld', (137.5, -21.))
        row = wait_order(admin, 'STA')
        check(dest == (20.5, -59., 9.5) and row['panels'] == '0' and row['radius'] == '128' and
              coordinate(row['before']) == point and coordinate(row['scaled']) ==
              (point[0] * 8, point[1], point[2] * 8), 'return geometry', row, dest, point)
        check(coordinate(row['actual']) in (FROM, (16.5, -59., 5.5)), 'missing original panel', row)
        report['return'] = row
        print('PASS return', row, flush=True)
        bot.close()
        denied('exitchange', 'ST')
        damaged = coordinate(report['exitchange']['actual'])
        edited = ' '.join(str(math.floor(v)) for v in damaged)
        nether(admin, f'if block {edited} stone')
        denied('originchange', 'S')
        command(admin, '/execute if block 15 -59 5 stone', 'Test passed')
    path = out / 'result.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print(f'PASS {len(report)} portal travel cases', path, flush=True)
    return report


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
