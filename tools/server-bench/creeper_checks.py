"""Creeper fuses and powered state, manual ignition, blast events and slot safety on protocol 774."""
from __future__ import annotations

import json
import time
from pathlib import Path

import functional_probe as fp
from arrow_checks import arrow_spawns, meta, removed
from breeding_probe import click
from command_probe import decode_sound_events, wait_until
from dragon_battle_probe import check
from end_crystal_probe import explosions
from nether_portal_checks import CHARGE, FOOD, TOOL, hands, tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from player_death_probe import decode_set_health

ADMIN, TARGET = 'CreeperWitness', 'CreeperRunner'
FAR, NEAR = (.5, -59., -6.5), (.5, -59., 1.0)
CREEPER = 32


def paper(admin, operation='stats', **expected):
    reply = command(admin, '/creepprobe ' + operation, 'CP ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in reply.split('CP ', 1)[1].split(' end', 1)[0].split())
    expected.update(errors='-')
    for key, value in expected.items():
        wanted = str(value).lower() if isinstance(value, bool) else str(value)
        check(row.get(key) == wanted, 'creeper event', operation, key, value, row)
    return row


def poll(admin, condition, timeout=7):
    until = time.monotonic() + timeout
    while True:
        row = paper(admin)
        if condition(row):
            return row
        check(time.monotonic() < until, 'timed out waiting for creeper', row)
        time.sleep(.08)


def spawn(admin, runner):
    start = len(runner.packets)
    command(admin, '/summon creeper 0.5 -59 3.5', 'Summoned new')
    check(wait_until(lambda: arrow_spawns(runner, start, CREEPER), 5), 'creeper missing')
    actor, = arrow_spawns(runner, start, CREEPER)
    wire = actor[0]
    paper(admin, 'watch ' + str(wire), alive=True, powered=False, lit=False, owner='-', radius=3, max=30)
    return wire


def flags(peer, mark, wire, index, value):
    entry = bytes([index]) + (b'\1' + fp.vi(value) if index == 16 else bytes([8, value]))
    return any(entry in fragment for fragment in meta(peer, mark, wire))


def api(admin, bot, wire):
    paper(admin, 'bounds', max=30, radius=3, fuse=0)
    paper(admin, 'max 400', max=400)
    paper(admin, 'fuse 120', fuse=120)
    paper(admin, 'fuse 10', fuse=10)
    paper(admin, 'max 80', max=80)
    paper(admin, 'fuse 0', fuse=0)
    paper(admin, 'mode powercancel')
    paper(admin, 'power true', order='T', powered=False)
    paper(admin, 'mode powerstale')
    paper(admin, 'power true', order='T', powered=False, radius=4)
    paper(admin, 'mode allow')
    start = len(bot.packets)
    paper(admin, 'power true', order='T', powered=True)
    check(wait_until(lambda: flags(bot, start, wire, 17, 1), 3), 'no powered metadata', meta(bot, start, wire))
    paper(admin, 'light', order='TL', owner=TARGET, lit=True)
    check(wait_until(lambda: flags(bot, start, wire, 18, 1), 3), 'no ignition metadata', meta(bot, start, wire))
    command(admin, '/execute if entity @e[type=creeper,nbt={powered:1b,ignited:1b,Fuse:80s,ExplosionRadius:4b}]',
            'Test passed')
    paper(admin, 'defuse', order='TLU', owner='-', lit=False)
    paper(admin, 'power false', order='TLUF', powered=False)
    check(wait_until(lambda: flags(bot, start, wire, 18, 0) and flags(bot, start, wire, 17, 0), 3),
          'missing clear metadata', meta(bot, start, wire))
    paper(admin, 'mode recursive')
    paper(admin, 'ignite', order='L', owner='-', lit=True)
    paper(admin, 'defuse', order='LU', lit=False)
    paper(admin, 'mode allow')
    command(admin, '/summon cow 8.5 -59 1.5', 'Summoned new')
    check(wait_until(lambda: arrow_spawns(bot, start, 30), 5), 'no igniter')
    paper(admin, 'cow', order='L', owner='COW')
    paper(admin, 'defuse', order='LU', owner='-', lit=False)
    paper(admin, 'mode primecancel')
    paper(admin, 'power true', powered=True)
    paper(admin, 'radius 32', radius=32)
    paper(admin, 'explode')
    poll(admin, lambda row: row['primes'] == '1')
    check(not explosions(bot, start), 'cancelled forced blast')
    row = paper(admin, first=32., lit=False, fuse=0, alive=True, blasts=0)
    paper(admin, 'power false', powered=False)
    paper(admin, 'radius 3', radius=3)
    print('PASS API bounds, powered, fuse, forced blast veto, type and metadata', flush=True)
    return row


def manual(admin, bot, wire):
    report = {}
    paper(admin, 'max 1800')
    tp(admin, bot, NEAR, ADMIN)

    def case(mode, order, *, hand=1, tool=True, count=None, damage=5, left=None,
             final=None, ok=False, swap=False, duplicate=False):
        count = count if count is not None else (1 if tool else 4)
        left = count if left is None else left
        final = damage if final is None else final
        op = f"equip {mode} {'off' if hand else 'main'} {'tool' if tool else 'charge'} {count} {damage}"
        paper(admin, op, main=7 if hand else count, off=count if hand else 7, order='-', lit=False,
              owner='-', mark='tool', damage=damage if tool else -1)
        seen = len(admin.packets)
        start = len(bot.packets)
        click(bot, wire, hand)
        poll(admin, lambda row: row['order'] != '-', timeout=4)
        active = hand ^ int(swap)
        row = paper(admin, main=7 if active else left, off=left if active else 7, order=order,
                    lit=ok, owner=TARGET if ok else '-', mark='tool' if left and not swap else '-',
                    damage=final if tool and left and not swap else -1, radius=4 if 'stale' in mode else 3)
        check(wait_until(lambda: hands(bot, start) is not None, 4), 'no hand update', mode)
        pair = hands(bot, start)
        check(pair[1-active][:2] == (7, FOOD), 'other hand', mode, pair)
        check(pair[active][:2] == (left, (TOOL if tool else CHARGE) if left else 0), 'payment', mode, pair)
        if left:
            check(0 in pair[active][2], 'wire PDC', mode, pair)
            if tool:
                check(pair[active][2].get(3, 0) == final, 'wire wear', mode, pair)
        if duplicate:
            click(bot, wire, hand)
            poll(admin, lambda state: state['order'] == order + 'I', timeout=4)
            paper(admin, main=7 if active else left, off=left if active else 7, lit=True, owner=TARGET,
                  damage=final if tool else -1)
        for peer, mark in ((admin, seen), (bot, start)):
            def sounds():
                return [s for s in decode_sound_events(peer.packets, mark) if s[0] in (612, 596)]
            if ok:
                check(wait_until(lambda: sounds(), 3), 'missing ignition sound', peer.name, mode)
            check(len(sounds()) == int(ok) and all(s[0] == (612 if tool else 596) for s in sounds()),
                  'wrong or duplicate ignition', mode, peer.name, sounds())
        report[mode] = row
        print('PASS', mode, row['order'], row['lit'], flush=True)

    for mode in ('deny', 'clickswap'):
        case(mode, 'I', swap=mode.endswith('swap'))
    for mode in ('cancel', 'rewrite', 'stale', 'swaphand'):
        case(mode, 'IL', swap=mode == 'swaphand')
    for mode in ('wearswap', 'wearstale', 'clone'):
        case(mode, 'ILW', swap=mode == 'wearswap')
    case('tool', 'ILW', hand=0, ok=True, final=6, duplicate=True)
    case('double', 'ILW', ok=True, final=7)
    case('unbreakable', 'IL', ok=True)
    case('wearcancel', 'ILW', ok=True)
    case('break', 'ILWB', damage=63, ok=True, left=0)
    case('charge', 'IL', tool=False, ok=True, left=3, duplicate=True)
    case('last', 'IL', hand=0, tool=False, count=1, left=0, ok=True)
    command(admin, '/gamemode creative ' + TARGET, 'Creative')
    case('creative-charge', 'IL', tool=False, ok=True)
    case('creative-tool', 'IL', ok=True)
    tp(admin, bot, FAR, ADMIN)
    # Manual and automatic ignition can otherwise fall in the same mob tick.
    # Let the last manual ignition reach both clients, then require a real
    # cooling transition before starting the automatic approach.
    poll(admin, lambda row: row['lit'] == 'true' and int(row['fuse']) >= 2)
    paper(admin, 'mode reset')
    marks = [(peer, len(peer.packets)) for peer in (admin, bot)]
    paper(admin, 'defuse', lit=False)
    for peer, mark in marks:
        check(wait_until(lambda: flags(peer, mark, wire, 16, -1) and flags(peer, mark, wire, 18, 0), 3),
              'missing manual defuse', peer.name, meta(peer, mark, wire))
    poll(admin, lambda row: row['fuse'] == '0')
    command(admin, '/gamemode survival ' + TARGET, 'Survival')
    return report


def ai(admin, bot, wire):
    paper(admin, 'mode primecancel')
    paper(admin, 'max 80')
    paper(admin, 'fuse 0')
    mark, stable = len(bot.packets), len(admin.packets)
    tp(admin, bot, NEAR, ADMIN)
    before = poll(admin, lambda row: int(row['fuse']) >= 10)
    check(before['lit'] == 'false' and wait_until(lambda: flags(bot, mark, wire, 16, 1), 3),
          'automatic swell', before, meta(bot, mark, wire))
    tp(admin, bot, FAR, ADMIN)
    poll(admin, lambda row: row['fuse'] == '0')
    # A teleport can replace the moving client's entire entity view. A stationary witness
    # must see both metadata transitions, including the signed -1 direction.
    check(wait_until(lambda: flags(admin, stable, wire, 16, 1) and flags(admin, stable, wire, 16, -1), 3),
          'no fuse recovery', meta(admin, stable, wire), meta(bot, mark, wire))
    check(any(event[0] == 451 for event in decode_sound_events(admin.packets, stable)), 'no priming sound')
    tp(admin, bot, NEAR, ADMIN)
    poll(admin, lambda row: int(row['fuse']) >= 10)
    command(admin, '/setblock 0 -58 2 obsidian', 'Changed the block')
    poll(admin, lambda row: row['fuse'] == '0')
    command(admin, '/setblock 0 -58 2 air', 'Changed the block')
    paper(admin, 'max 30')
    poll(admin, lambda row: row['primes'] == '1')
    tp(admin, bot, FAR, ADMIN)
    row = poll(admin, lambda data: data['fuse'] == '0')
    check(row['alive'] == 'true' and not explosions(bot, mark), 'prime cancellation', row)
    print('PASS charge, retreat, wall obstruction and reset on veto', flush=True)
    return row


def blast_tests(admin, bot, wire):
    report = {}

    def burst(mode, *, initial=3, actual=3, preserve=False, grief=True):
        nonlocal wire
        command(admin, f"/gamerule mobGriefing {str(grief).lower()}", f"is now set to: {str(grief).lower()}")
        paper(admin, 'mode ' + mode)
        paper(admin, 'radius ' + str(initial), radius=initial)
        start = len(bot.packets)
        paper(admin, 'explode')
        poll(admin, lambda row: row['primes'] == '1')
        if preserve:
            row = paper(admin, alive=True, first=float(initial), blasts=0, fuse=0)
            check(not explosions(bot, start) and not removed(bot, start, wire), 'vetoed blast', mode)
        else:
            check(wait_until(lambda: removed(bot, start, wire) and explosions(bot, start), 5),
                  'no blast or despawn', mode, paper(admin))
            explosion, = explosions(bot, start)
            check(explosion[1] == actual, 'radius edit missing', mode, explosion)
            row = paper(admin, 'expired', first=float(initial), primes=1, alive=False)
            if mode == 'blockcancel' or not grief:
                check(explosion[2] == 0, 'destruction despite veto', mode, explosion)
            if mode == 'rewritehit':
                check(row['hurt'] == '1' and float(row['amount']) > 0 and int(row['mob']) > 0,
                      'missing blast damage', mode, row)
                check(wait_until(lambda: 18. in decode_set_health(bot.packets, start), 4),
                      'damage edit missing', decode_set_health(bot.packets, start))
            report[mode + '-wire'] = explosion
        report[mode] = row
        print('PASS blast', mode, row['order'], row['blocks'], row['hurt'], row['mob'], row['pos'], flush=True)

    def floor():
        command(admin, '/fill -2 -60 1 2 -60 5 iron_block', 'Successfully filled')
        command(admin, '/fill -2 -60 1 2 -60 5 oak_planks', 'Successfully filled')

    def intact():
        command(admin, '/execute if block 0 -60 3 oak_planks', 'Test passed')

    tp(admin, bot, FAR, ADMIN)
    floor()
    burst('invalid', preserve=True)
    burst('grief-off', grief=False)
    intact()
    wire = spawn(admin, bot)
    burst('blockcancel')
    check(int(report['blockcancel']['blocks']) > 0, 'empty blast proposal', report['blockcancel'])
    intact()
    wire = spawn(admin, bot)
    burst('filter')
    check(report['filter']['blasts'] == '1' and report['filter-wire'][2] > 0, 'filter not applied')
    intact()
    floor()
    wire = spawn(admin, bot)
    burst('small', actual=1)
    floor()
    wire = spawn(admin, bot)
    burst('fire', initial=5, actual=5)
    check(int(report['fire']['flames']) > 0, 'no blast ignition proposals')
    floor()
    wire = spawn(admin, bot)
    paper(admin, 'max 1800')
    command(admin, '/fill -1 -59 2 1 -57 4 air', 'Successfully filled')
    mark = len(bot.packets)
    command(admin, '/summon cow 1.5 -59 3.5', 'Summoned new')
    check(wait_until(lambda: arrow_spawns(bot, mark, 30), 5), 'no victim')
    tp(admin, bot, NEAR, ADMIN)
    burst('rewritehit', grief=False)
    tp(admin, bot, FAR, ADMIN)
    return report


def persist(admin, bot):
    command(admin, '/difficulty peaceful', 'The difficulty has been set to')
    command(admin, '/difficulty normal', 'The difficulty has been set to')
    command(admin, '/fill -1 -59 2 1 -59 4 obsidian', 'Successfully filled')
    command(admin, '/setblock 0 -59 3 air', 'Changed the block')
    wire = spawn(admin, bot)
    paper(admin, 'max 2000')
    paper(admin, 'radius 7')
    paper(admin, 'power true')
    paper(admin, 'fuse 151')
    row = paper(admin, 'light', lit=True, powered=True, owner=TARGET)
    check(0 < int(row['fuse']) < 2000, 'initial progress', row)
    return wire, row


def resume(out, args, last):
    with server(out, args, 'creeper-resume', ADMIN, properties={'difficulty': 'normal'},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        bot = join(TARGET)
        fp.wait_initial_sync(bot)
        check(wait_until(lambda: arrow_spawns(bot, 0, CREEPER), 6), 'missing restored mob')
        actor, = arrow_spawns(bot, 0, CREEPER)
        row = paper(admin, 'watch ' + str(actor[0]), max=2000, radius=7, powered=True,
                    lit=True, owner='-', alive=True)
        check(int(last['fuse']) <= int(row['fuse']) < 2000, 'lost fuse', last, row)
        paper(admin, 'defuse', lit=False)
        poll(admin, lambda r: int(r['fuse']) < int(row['fuse']))
        print('PASS persisted fuse, radius, power and ignition with no stale actor', flush=True)
        return row


def run(args):
    out = stage(args, 'creeper', ADMIN)
    compile_plugin(out, Path(__file__).with_name('creeper-plugin'), 'CreeperProbe')
    report = {}
    with server(out, args, 'creeper', ADMIN, properties={'difficulty': 'normal'},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        runner = join(TARGET)
        fp.wait_initial_sync(runner)
        command(admin, '/gamerule naturalRegeneration false', 'is now set to: false')
        command(admin, '/gamerule mobGriefing false', 'is now set to: false')
        command(admin, '/gamemode survival ' + TARGET, 'Survival')
        tp(admin, admin, (7.5, -59., 6.5), ADMIN)
        tp(admin, runner, FAR, ADMIN)
        # The low ceiling and three walls keep the head visible in the window and prevent hopping.
        command(admin, '/fill -1 -59 2 1 -57 4 obsidian', 'Successfully filled')
        command(admin, '/fill 0 -58 2 0 -58 3 air', 'Successfully filled')
        command(admin, '/setblock 0 -59 3 air', 'Changed the block')
        wire = spawn(admin, runner)
        if args.only in ('all', 'api'):
            report['api'] = api(admin, runner, wire)
        if args.only in ('all', 'manual'):
            report.update(manual(admin, runner, wire))
        if args.only in ('all', 'ai'):
            report['ai'] = ai(admin, runner, wire)
        if args.only in ('all', 'blasts'):
            report.update(blast_tests(admin, runner, wire))
        if args.only in ('all', 'save'):
            _, report['saved'] = persist(admin, runner)
    if 'saved' in report:
        report['restored'] = resume(out, args, report['saved'])
    path = out / 'result.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print('PASS', len(report), 'creeper cases', path, flush=True)
    return report


if __name__ == '__main__':
    parser = arguments(__doc__)
    parser.add_argument('--only', choices=('all', 'api', 'manual', 'ai', 'blasts', 'save'), default='all')
    run(parser.parse_args())
