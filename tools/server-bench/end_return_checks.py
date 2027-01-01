"""Exercise End portal vetoes, redirects, live transfers and saved personal spawns."""
from __future__ import annotations

import json
from pathlib import Path
import struct
import time

import functional_probe as fp
from dimension_probe import parse_respawn, parse_sync_pos
from dragon_battle_probe import LANDING, PORTAL_STEP, goto, chunk_at
from nether_portal_checks import check, tp
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN, TRAVELER = 'ExitWitness', 'EndTraveler'
ENTRANCE, OUTSIDE = (6.5, -59., 6.5), (6.5, -59., 8.5)
BED = (160.5, 300., 135.5)
PRESERVED = dict(hp='13.0', food='14', xp='333', emeralds='17')


def read(admin, mode='', **expected):
    body = command(admin, '/exitprobe' + (' ' + mode if mode else ''), 'EP ').decode('utf8', 'replace')
    row = dict(v.split('=', 1) for v in body.split('EP ', 1)[1].split(' end', 1)[0].split())
    expected['errors'] = '-'
    for key, value in expected.items():
        check(row[key] == str(value), 'unexpected report', mode, key, value, row)
    return row


def wait(admin, order, timeout=10):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        row = read(admin)
        if row['order'] == order:
            return row
        check(row['order'] == '-' or order.startswith(row['order']), 'event order', order, row)
        time.sleep(.1)
    raise AssertionError(('missing portal callback', order, read(admin)))


def run(args):
    out = stage(args, 'end-return', ADMIN)
    compile_plugin(out, Path(__file__).parent / 'end-return-plugin', 'EndReturnProbe')
    report = {}

    def begin(mode, entering):
        read(admin, mode, order='-')
        if entering:
            start = len(bot.packets)
            bot.move(*ENTRANCE)
        else:
            goto(admin, bot, PORTAL_STEP)
            start = len(bot.packets)
        return start

    def deny(mode, order, entering=False):
        start = begin(mode, entering)
        wait(admin, order)
        time.sleep(.25)
        row = read(admin, order=order, **PRESERVED)
        check(not any(p[0] == 0x50 for p in bot.packets[start:]), 'veto ignored', mode, row)
        check(row['pos'].startswith('NORMAL,' if entering else 'THE_END,'), 'source world', row)
        report[mode] = row
        read(admin, 'off')
        if entering:
            tp(admin, bot, OUTSIDE, ADMIN)
        else:
            goto(admin, bot, LANDING)
        print('PASS', mode, order, 'no transfer', flush=True)

    def cross(mode, point, flags, *, name='overworld', angles=None, code=None):
        entering = name == 'the_end'
        start = begin(mode, entering)
        packet = check(bot.wait_packet(lambda p: p[0] == 0x50, 12, start),
                       mode, 'no travel', point, read(admin), bot.error)
        check(parse_respawn(packet[1])[1] == 'minecraft:' + name and packet[1][-1] == 3,
              'dimension and live data flags', mode, packet[1].hex())
        mark = bot.packets.index(packet, start) + 1
        sync = check(bot.wait_packet(lambda p: p[0] == 0x46, 10, mark), 'no sync', mode)
        actual = parse_sync_pos(sync[1])[1:]
        check(actual == point, mode, 'wrong target', actual, point, read(admin))
        if angles:
            _, off = fp.read_vi(sync[1])
            check(struct.unpack_from('>ff', sync[1], off + 48) == angles, 'wrong facing', mode, angles)
        chunk_at(bot, mark, point[0], point[2])
        bot.move(*point)
        wait(admin, 'PTA' if entering else 'PTRA')
        row = read(admin, flags=flags, **PRESERVED)
        check(sum(p[0] == 0x50 for p in bot.packets[start:]) == 1, mode, 'duplicate transfer')
        report[code or mode] = row
        print('PASS', code or mode, row['order'], row['flags'], point, flush=True)

    def end():
        read(admin, 'off')
        goto(admin, bot, LANDING)
        command(bot, '/list', ADMIN)

    with server(out, args, 'return', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        command(admin, '/setworldspawn 2 -59 2', 'Set the world spawn point to')
        command(admin, '/setblock 6 -59 6 end_portal', 'Changed the block')
        command(admin, '/gamerule allow_entering_nether_using_portals false', 'is now set to: false')
        bot = join(TRAVELER)
        fp.wait_initial_sync(bot)
        tp(admin, bot, OUTSIDE, ADMIN)
        read(admin, 'equip', **PRESERVED)
        for mode, order in [('cancel', 'P'), ('wrong', 'P'), ('veto', 'PT'), ('replace', 'PT')]:
            deny(mode, order, True)
        command(admin, '/setblock 6 -59 6 end_portal', 'Changed the block')
        cross('angle', (101.5, 50., 1.5), '-', name='the_end', angles=(26.5, 13.25))
        deny('exitcancel', 'P')
        deny('unsafe', 'PTR')
        read(admin, 'setbed', hot='true/true')
        deny('breakbed', 'PTR')
        cross('missing', ENTRANCE, 'missing')
        end()
        cross('setbed', BED, 'bed', angles=(0., 0.))
        end()
        cross('forced', (10.5, -59., 11.5), 'plain', angles=(31., -9.))
        end()
        cross('blocked', (2.5, -59., 2.5), 'missing')
        end()
        cross('redirect', (12.5, -59., 9.5), 'missing', angles=(-50., 14.))
        end()
        read(admin, 'setanchor')
        deny('emptyanchor', 'PTR')
        cross('setanchor', (8.5, 213., 7.5), 'anchor', name='the_nether')
        command(admin, '/execute in the_nether if block 8 213 8 respawn_anchor[charges=1]', 'Test passed')
        end()
        read(admin, 'setbed', hot='true/true', **PRESERVED)
        read(admin, 'off')

    with server(out, args, 'cold', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        bot = join(TRAVELER)
        fp.wait_initial_sync(bot)
        row = read(admin, hot='false/false', point='NORMAL,160.0,300.0,136.0')
        check(row['pos'].startswith('THE_END,'), 'restart dimension', row)
        cross('cold', BED, 'bed')
        read(admin, hot='true/true', **PRESERVED)
    path = out / 'result.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print('PASS', len(report), 'End transfer cases in two boots', path, flush=True)


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
