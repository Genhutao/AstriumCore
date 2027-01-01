"""Protocol 774 undead head gear, sunlight callbacks, equipment observers and persistent slots."""
from __future__ import annotations

import json
from pathlib import Path
import time

import functional_probe as fp
from blaze_fireball_checks import fire_flags
from command_probe import wait_until
from dragon_battle_probe import check
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN, OBSERVER = 'SunReader', 'SunWitness'
IRON, PUMPKIN, BOW = 966, 357, 894


def paper(admin, mode, op='read', **expected):
    raw = command(admin, f'/sunprobe {op} {mode}', 'SUN ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in raw.split('SUN ', 1)[1].split(' end', 1)[0].split())
    expected['errors'] = '-'
    for key, wanted in expected.items():
        want = str(wanted).lower() if isinstance(wanted, bool) else str(wanted)
        check(row.get(key) == want, op, mode, key, want, row)
    return row


def slot(bot, wire, *, since=0, index=5):
    prefix = fp.vi(wire) + bytes((index,))
    return [bytes(data[len(prefix):]) for pid, data, _ in bot.packets[since:]
            if pid == 0x64 and data.startswith(prefix)]


def check_slot(players, wire, count, item, marker=None, *, since=(0, 0), index=5):
    prefix = fp.vi(count) + (fp.vi(item) if count else b'')
    result = []
    for bot, offset in zip(players, since, strict=True):
        def correct():
            packets = slot(bot, wire, since=offset, index=index)
            if not packets:
                return False
            data = packets[-1]
            if marker is not None:
                return data.startswith(prefix) and b'solar:marker' in data and marker.encode() in data
            return data == prefix + (bytes(2) if count else b'')

        check(wait_until(correct, 6), 'missing equipment', bot.name, wire, item, marker,
              slot(bot, wire, since=offset, index=index)[-2:])
        result.append(slot(bot, wire, since=offset, index=index)[-1])
    check(result[0] == result[1], 'different equipment across viewers', wire, result)
    return result[0]


def marks(players):
    return tuple(len(bot.packets) for bot in players)


def prepare(admin, join):
    fp.wait_initial_sync(admin)
    bot = join(OBSERVER)
    fp.wait_initial_sync(bot)
    command(admin, '/gamerule advance_time false', 'is now set to: false')
    command(admin, '/gamerule advance_weather false', 'is now set to: false')
    command(admin, '/weather clear 600s', 'Set the weather to clear')
    command(admin, '/time set 18000', 'Set the time to 18000')
    for i, player in enumerate((admin, bot)):
        command(admin, f'/gamemode creative {player.name}', 'Creative')
        tp(admin, player, (i + .5, -59., -.5), ADMIN)
    return admin, bot


def summon(admin, mode, kind, i, **expected):
    paper(admin, mode, 'arm', armed=mode)
    x, z = (i % 5) * 2 - 3.5, (i // 5) * 2 + 2.5
    cancelled = mode == 'cancelled'
    command(admin, f'/summon {kind} {x} -59 {z}', 'Failed to summon' if cancelled else 'Summoned new')
    if cancelled:
        return paper(admin, mode, 'stale', alive=False)
    return paper(admin, mode, alive=True, type=kind.upper(), **expected)


def equipment(out, args, rows):
    with server(out, args, 'gear', ADMIN, properties={'difficulty': 'normal'},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        players = prepare(admin, join)
        rows['cancelled'] = summon(admin, 'cancelled', 'zombie', 0)
        saved = summon(admin, 'saved', 'zombie', 1, flag=False, hat='IRON_HELMET', mark='saved',
                       main='AIR', wear=17)
        wire = int(saved['id'])
        encoded = check_slot(players, wire, 1, IRON, 'saved')
        paper(admin, 'saved', 'invalid', wear=17, mark='saved')
        paper(admin, 'cancelled', 'stale', alive=False)
        paper(admin, 'saved', flag=False, wear=17, mark='saved')
        rows['saved'] = saved
        print('PASS pending spawn, cancellation, invalid count, stale isolation and PDC', flush=True)
        block = summon(admin, 'block', 'skeleton', 2, flag=True, hat='STONE', count=7, main='BOW')
        wire = int(block['id'])
        check_slot(players, wire, 7, 1)
        check_slot(players, wire, 1, BOW, index=0)
        since = marks(players)
        paper(admin, 'block', 'swap', hat='IRON_HELMET', mark='swap', wear=29)
        check_slot(players, wire, 1, IRON, 'swap', since=since)
        since = marks(players)
        rows['swap'] = paper(admin, 'block', 'clear', hat='AIR', main='BOW')
        check_slot(players, wire, 0, 0, since=since)
        print('PASS stacked head slot, unchanged bow, replacement and explicit clear for both observers', flush=True)
        for i, kind in enumerate(('stray', 'bogged', 'parched', 'husk', 'drowned', 'zombie_villager',
                                  'phantom', 'wither_skeleton', 'zombified_piglin'), 3):
            expected = kind not in ('parched', 'husk', 'zombified_piglin')
            rows[kind] = summon(admin, kind, kind, i, flag=expected)
        command(admin, '/save-all flush', 'Saved the game', timeout=30)
    with server(out, args, 'gear-resume', ADMIN, properties={'difficulty': 'normal'},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        players = prepare(admin, join)
        check(wait_until(lambda: any(pid == 0x64 and b'solar:marker' in body and b'saved' in body
                                     for pid, body, _ in admin.packets), 10), 'restored helmet not published')
        row = paper(admin, 'saved', 'restore', alive=True, flag=False, hat='IRON_HELMET', mark='saved', wear=17)
        check(check_slot(players, int(row['id']), 1, IRON, 'saved') == encoded, 'head slot changed across restart')
        rows['restored'] = row
        print('PASS spawn metadata and restart preserved full slot bytes and the daylight override', flush=True)


def sunlight(out, args, rows):
    with server(out, args, 'sunlight', ADMIN, properties={'difficulty': 'normal'},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        players = prepare(admin, join)
        modes = {'cancel': 'zombie', 'allow': 'zombie', 'rewrite': 'skeleton', 'supply': 'zombie',
                 'halt': 'zombie', 'off': 'skeleton', 'force': 'husk', 'immune': 'wither_skeleton',
                 'wear': 'zombie', 'unbreakable': 'stray', 'break': 'zombie',
                 'pumpkin': 'skeleton', 'block': 'bogged', 'dry': 'parched',
                 'clear': 'zombie', 'unhat': 'skeleton', 'air': 'stray', 'silent': 'bogged',
                 'override': 'zombie', 'refresh': 'skeleton'}
        start = marks(players)
        initial = {}
        for i, (mode, kind) in enumerate(modes.items()):
            initial[mode] = summon(admin, mode, kind, i, sky=15, attempts=0, fire=0)
        first = check_slot(players, int(initial['wear']['id']), 1, IRON, 'wear')
        check_slot(players, int(initial['break']['id']), 1, IRON, 'break')
        check_slot(players, int(initial['pumpkin']['id']), 1, PUMPKIN)
        check_slot(players, int(initial['block']['id']), 7, 1)
        print('PASS night, exposed positions and both observers', flush=True)
        midday = marks(players)
        command(admin, '/time set 6000', 'Set the time to 6000')
        pending = {'wear': 'wear', 'break': 'attempts', 'allow': 'ticks', 'rewrite': 'ticks',
                   'override': 'max', 'refresh': 'attempts',
                   'cancel': 'attempts', 'force': 'attempts', 'supply': 'attempts', 'halt': 'attempts'}
        deadline = time.monotonic() + 50
        removals = ('clear', 'unhat', 'air', 'silent')
        removed = False
        while pending or not removed:
            if not removed and 'break' not in pending:
                for mode in removals:
                    wire = int(initial[mode]['id'])
                    paper(admin, mode, hat='CARVED_PUMPKIN', attempts=0)
                    check_slot(players, wire, 1, PUMPKIN)
                    marker = marks(players)
                    paper(admin, mode, mode, hat='AIR')
                    check_slot(players, wire, 0, 0, since=marker)
                    pending[mode] = 'attempts'
                removed = True
            for mode, key in list(pending.items()):
                row = paper(admin, mode, alive=True)
                if int(row[key]) > (17 if key == 'wear' else 0):
                    print('PASS', mode, key, row[key], flush=True)
                    del pending[mode]
            check(time.monotonic() < deadline, 'missing exposure', pending, row)
            if pending:
                time.sleep(.19)
        # Stop the random trials. Every positive observation above happened while
        # disabled, immune and covered neighbours shared the same sunny chunk.
        command(admin, '/time set 18000', 'Set the time to 18000')
        for mode in modes:
            row = paper(admin, mode, alive=True)
            rows[mode] = row
            wire = int(row['id'])
            durations = {'allow': 160, 'rewrite': 70, 'override': 25, 'refresh': 160}
            if mode in durations:
                duration = durations[mode]
                check(duration - 2 <= int(row['max']) <= duration and
                      (mode not in ('allow', 'rewrite') or int(row['ticks']) > 0),
                      'wrong burn duration or missing damage event', row)
            else:
                check(row['max'] == row['fire'] == row['ticks'] == '0', 'unexpected fire', row)
            for bot, offset in zip(players, start, strict=True):
                flags = fire_flags(bot, offset, wire)
                check(any(flags) == (mode in durations), 'fire metadata', bot.name, flags, row)
            if mode in ('wear', 'off', 'immune', 'dry', 'pumpkin', 'unbreakable', 'block'):
                check(row['attempts'] == '0', 'protected mob ignited', row)
        paper(admin, 'off', flag=False)
        paper(admin, 'immune', flag=True)
        paper(admin, 'force', flag=True)
        paper(admin, 'dry', flag=False)
        paper(admin, 'supply', attempts=1, hat='CARVED_PUMPKIN')
        check_slot(players, int(rows['supply']['id']), 1, PUMPKIN, since=midday)
        paper(admin, 'halt', flag=False, attempts=1)
        paper(admin, 'unbreakable', hat='IRON_HELMET', mark='unbreakable', wear=17, unbreakable=True)
        paper(admin, 'block', hat='STONE', count=7)
        paper(admin, 'wear', hat='IRON_HELMET', mark='wear')
        current = check_slot(players, int(rows['wear']['id']), 1, IRON, 'wear', since=midday)
        check(current != first, 'wear was not published')
        broken = paper(admin, 'break', hat='AIR', count=0)
        check(0 < int(broken['bare']) <= int(broken['first']), 'helmet broke and burned in one trial', broken)
        check_slot(players, int(broken['id']), 0, 0, since=midday)
        print('PASS wear, break tick, four ways to remove a helmet, reentrant protection and fire metadata', flush=True)
        # Wait for a real refresh and trigger rain well before natural expiration.
        command(admin, '/time set 6000', 'Set the time to 6000')
        deadline = time.monotonic() + 25
        while True:
            refreshed = paper(admin, 'refresh')
            if int(refreshed['attempts']) > int(rows['refresh']['attempts']) and int(refreshed['fire']) > 130:
                break
            check(time.monotonic() < deadline, 'no repeated daylight', refreshed)
            time.sleep(.12)
        before = marks(players)
        command(admin, '/weather rain 600s', 'Set the weather to rain')
        while True:
            soaked = paper(admin, 'refresh')
            elapsed = int(soaked['now']) - int(refreshed['now'])
            check(elapsed < 100, 'burning outlasted rain', elapsed, soaked)
            if int(soaked['fire']) == 0:
                break
            time.sleep(.12)
        for player, offset in zip(players, before, strict=True):
            check(wait_until(lambda: False in fire_flags(player, offset, int(soaked['id'])), 3),
                  'observer missed extinguish', player.name)
        rows['rain'] = dict(before=refreshed, after=soaked)
        print('PASS daylight refresh and rain extinguish after', elapsed, 'ticks', flush=True)
        command(admin, '/difficulty peaceful', 'The difficulty has been set to')


def run(args):
    out = stage(args, 'sunlight', ADMIN)
    compile_plugin(out, Path(__file__).with_name('sunlight-plugin'), 'SunlightProbe')
    rows = {}
    if args.only in ('all', 'sun'):
        sunlight(out, args, rows)
    if args.only in ('all', 'gear'):
        equipment(out, args, rows)
    (out / 'result.json').write_text(json.dumps(rows, indent=2) + chr(10), encoding='utf8')
    print('PASS', len(rows), 'sunlight cases', out / 'result.json', flush=True)
    return rows


if __name__ == '__main__':
    parser = arguments(__doc__)
    parser.add_argument('--only', choices=('gear', 'sun', 'all'), default='all')
    run(parser.parse_args())
