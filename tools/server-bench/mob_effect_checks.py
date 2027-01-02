"""Mob effects through Paper, effect selectors, combat ticks and shared storage (774)."""
from __future__ import annotations

import json
from pathlib import Path
import time

import functional_probe as fp
from arrow_checks import arrow_spawns, meta
from command_probe import wait_until
from dragon_battle_probe import check
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from potion_checks import expect

ADMIN, RUNNER = 'EffectWatcher', 'EffectRunner'
ONE = '@e[type=cow,x=2.5,y=152,z=0.5,distance=..2,limit=1]'
BOTH = '@e[type=cow,x=4.5,y=152,z=0.5,distance=..4]'
ZOMBIE = '@e[type=zombie,x=10.5,y=152,z=0.5,distance=..2,limit=1]'


def paper(admin, operation='state', **expected):
    data = command(admin, '/mobfx ' + operation, 'ME ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in data.split('ME ', 1)[1].split(' end', 1)[0].split())
    return expect(row, errors='-', **expected)


def await_state(admin, test, action='state', timeout=5):
    until = time.monotonic() + timeout
    while True:
        row = paper(admin, action)
        if test(row):
            return row
        check(time.monotonic() < until, 'waiting for', action, row)
        time.sleep(.1)


def select(admin, x=2, world='NORMAL'):
    return await_state(admin, lambda row: row['found'] == 'true', f'select {world} {x}')


def create_pen(admin, x=2, dim='', kind='cow'):
    prefix = f'/execute in {dim} run ' if dim else '/'
    command(admin, prefix + f'fill {x-1} 151 -1 {x+1} 158 1 glass hollow', 'Successfully filled')
    command(admin, prefix + f'summon {kind} {x+.5} 152 0.5', 'Summoned new')


def scene(admin, join, fresh=True):
    fp.wait_initial_sync(admin)
    runner = join(RUNNER)
    fp.wait_initial_sync(runner)
    if fresh:
        command(admin, '/fill -4 150 -5 15 150 6 stone', 'Successfully filled')
        command(admin, '/time set night', 'Set the time')
        command(admin, '/gamerule advance_time false', 'is now set to: false')
        command(admin, '/gamemode survival ' + RUNNER, 'Survival')
    tp(admin, runner, (.5, 151., .5), ADMIN)
    tp(admin, admin, (5.5, 151., 3.5), ADMIN)
    return runner


def give(admin, name, args, expected='Applied effect'):
    command(admin, f'/effect give {name} {args}', expected)


def commands(admin, runner, rows):
    target = select(admin)
    second = select(admin, 6)
    check(target['uid'] != second['uid'], 'duplicate', target, second)
    select(admin)
    command(runner, '/effect give ' + ONE + ' speed', 'do not have permission')
    paper(admin, count=0)
    give(admin, ONE, 'speed 30 1')
    first = paper(admin, cause='COMMAND', action='ADDED', count=1, amp=1, flags='-PI')
    check(560 < int(first['left']) <= 600, first)
    command(admin, '/data get entity ' + ONE + ' active_effects[0].amplifier 2', 'factor of 2.00 is 2')
    rows['selector'] = first
    give(admin, target['uid'], 'minecraft:speed 90 0', 'Unable to apply')
    rows['weaker'] = paper(admin, amp=1, action='CHANGED')
    paper(admin, 'mode override')
    give(admin, target['uid'], 'speed 90 0 true')
    rows['override'] = paper(admin, changes=1, amp=0, flags='---')
    paper(admin, 'mode cancel')
    give(admin, ONE, 'speed infinite 3', 'Unable to apply')
    command(admin, '/effect clear ' + ONE + ' speed', "doesn't have")
    rows['cancel'] = paper(admin, changes=2, action='REMOVED', amp=0)
    paper(admin, 'mode replace')
    give(admin, ONE, 'speed infinite 3', 'Unable to apply')
    rows['replace'] = paper(admin, changes=2, amp=5, flags='A-I')
    paper(admin, 'mode reset')
    command(admin, '/effect clear ' + ONE, 'Removed every effect')
    paper(admin, changes=1, action='CLEARED', count=0)
    command(admin, '/scoreboard objectives add fx dummy', 'objective')
    command(admin, '/execute store result score Amount fx run effect give ' + BOTH + ' speed 40 2', 'to 2 targets')
    command(admin, '/execute if score Amount fx matches 2', 'Test passed')
    rows['multi'] = paper(admin, amp=2, count=1)
    paper(admin, 'mode cancel')
    command(admin, '/execute store result score Amount fx run effect clear ' + BOTH, 'from 1 targets')
    command(admin, '/execute if score Amount fx matches 1', 'Test passed')
    rows['partial'] = paper(admin, count=1, action='CLEARED')
    expect(select(admin, 6), count=0)
    select(admin)
    command(admin, '/effect clear ' + ONE, 'Removed every effect')
    paper(admin, 'mode playercancel')
    give(admin, RUNNER, 'speed 5', 'Unable to apply')
    rows['player_cancel'] = paper(admin, players=1)
    paper(admin, 'mode -')
    give(admin, RUNNER, 'speed 5')
    command(admin, '/data get entity ' + RUNNER + ' active_effects[0].show_icon 1', 'factor of 1.00 is 1')
    command(admin, '/effect clear ' + RUNNER, 'Removed every effect')
    rows['player'] = paper(admin, players=2)


def plugins(admin, rows):
    select(admin)
    paper(admin, 'key speed')
    rows['many'] = paper(admin, 'many', count=2, cause='PLUGIN', result=True, changes=2)
    rows['luck'] = paper(admin, 'key luck', amp=2, left=-1, flags='A-I')
    paper(admin, 'mode keep')
    rows['clear_veto'] = paper(admin, 'clear', count=1, result=True, action='CLEARED', changes=2)
    paper(admin, 'mode reset')
    rows['remove'] = paper(admin, 'remove', count=0, cause='PLUGIN', action='REMOVED')
    paper(admin, 'key glowing')
    rows['glow'] = paper(admin, 'add 100 0 -', count=1, flags='---', result=True)
    paper(admin, 'mode extend')
    paper(admin, 'add 5 1 -', result=True, amp=1)
    rows['defer_expiry'] = await_state(admin, lambda q: q['expired'] == '2' and q['count'] == '0')
    paper(admin, 'mode renew')
    paper(admin, 'key slowness')
    paper(admin, 'add 4 3 P', flags='-P-', amp=3, result=True)
    rows['renewed'] = await_state(admin, lambda q: q['expired'] == '1' and int(q['left']) >= 360)
    paper(admin, 'mode reset')
    paper(admin, 'clear', count=0)
    paper(admin, 'key speed')
    for tag, args in [('zero', '0 0 -'), ('negative', '-2 0 -'), ('high', '600 256 -')]:
        rows[tag] = paper(admin, 'add ' + args, result=False, count=0, changes=1)
    paper(admin, 'mode replace')
    rows['reentrant_add'] = paper(admin, 'add 100 1 PI', result=False, amp=5, changes=2)
    paper(admin, 'mode -')
    paper(admin, 'clear', count=0)


def appearance(admin, runner, join, rows):
    row = select(admin)
    wire = int(row['wire'])
    viewers = [admin, runner]

    def flags(mode, action, expected):
        markers = [(bot, len(bot.packets)) for bot in viewers]
        command(admin, '/effect ' + action, 'effect')
        for bot, start in markers:
            wanted = bytes((0, 0, expected, 255))
            check(wait_until(lambda: wanted in meta(bot, start, wire), 4),
                  'entity flags', mode, bot.name, meta(bot, start, wire))
        rows[mode] = paper(admin, invisible=bool(expected & 32), glowing=bool(expected & 64))

    flags('invisible', f'give {ONE} invisibility infinite 0 true', 32)
    flags('both_flags', f'give {ONE} glowing infinite', 96)
    late = join('EffectLate')
    fp.wait_initial_sync(late)
    tp(admin, late, (4., 151., 1.5), ADMIN)
    check(wait_until(lambda: bytes((0, 0, 96, 255)) in meta(late, 0, wire), 4), 'missing join flags',
          meta(late, 0, wire))
    viewers.append(late)
    flags('still_glowing', f'clear {ONE} invisibility', 64)
    flags('clear_flags', f'clear {ONE} glowing', 0)


def combat(admin, runner, rows):
    from player_death_probe import orb_values

    select(admin)
    paper(admin, 'key instant_damage')
    for mode, hp in [('tickcancel', 10.), ('damagecancel', 10.), ('rewrite', 8.)]:
        paper(admin, 'mode ' + mode)
        give(admin, ONE, 'instant_damage')
        row = await_state(admin, lambda q: q['expired'] == '1')
        rows[mode] = expect(row, ticks=1, hp=hp, hits=0 if mode == 'tickcancel' else 1,
                            dmg='-' if mode == 'tickcancel' else 'MAGIC')
        time.sleep(.62)
    for mode, hp in [('healcancel', 8.), ('rewrite', 9.), ('heal', 10.)]:
        paper(admin, 'mode ' + mode)
        give(admin, ONE, 'instant_health')
        row = await_state(admin, lambda q: q['expired'] == '1')
        rows['health_' + mode] = expect(row, ticks=1, hp=hp, heals=1)
    time.sleep(.62)
    paper(admin, 'mode deferdamage')
    give(admin, ONE, 'instant_damage')
    row = await_state(admin, lambda q: q['expired'] == '2')
    rows['deferred_damage'] = expect(row, hits=1, ticks=1, hp=4., dmg='MAGIC')
    give(admin, ONE, 'instant_health 1 1')
    await_state(admin, lambda q: q['hp'] == '10.0')
    time.sleep(.62)
    paper(admin, 'mode poison')
    paper(admin, 'key poison')
    paper(admin, 'add 25 0 P', count=1, result=True)
    row = await_state(admin, lambda q: q['hits'] == '1')
    rows['poison'] = expect(row, ticks=1, hp=9., dmg='POISON')
    paper(admin, 'remove', count=0)
    time.sleep(.62)
    paper(admin, 'mode wither')
    paper(admin, 'key wither')
    paper(admin, 'add 40 0 PI', count=1, result=True)
    row = await_state(admin, lambda q: q['hits'] == '1')
    rows['wither'] = expect(row, ticks=1, hp=8., dmg='WITHER')
    paper(admin, 'remove', count=0)
    paper(admin, 'key regeneration')
    paper(admin, 'mode regen')
    paper(admin, 'add 50 0 PI', count=1, result=True)
    row = await_state(admin, lambda q: q['heals'] == '1')
    rows['regeneration'] = expect(row, ticks=1, hp=9.)
    paper(admin, 'remove', count=0)
    paper(admin, 'key levitation')
    paper(admin, 'add 40 2 P', count=1, result=True)
    rows['lift'] = await_state(admin, lambda q: float(q['y']) >= 153.1)
    paper(admin, 'remove', count=0)
    await_state(admin, lambda q: float(q['y']) == 152.)
    paper(admin, 'key instant_damage')
    for mode in ('revive', 'death'):
        time.sleep(.62)
        paper(admin, 'mode ' + mode)
        markers = [(viewer, len(viewer.packets)) for viewer in (runner, admin)]
        give(admin, ONE, 'instant_damage 1 1')
        row = await_state(admin, lambda q: q['deaths'] == '1')
        rows[mode] = expect(row, ticks=1, hits=1, hp=3. if mode == 'revive' else -1., dmg='MAGIC')
        time.sleep(.3)
        for viewer, start in markers:
            check(not orb_values(viewer, start), 'anonymous damage credited a player', row)
            if mode == 'revive':
                check(not arrow_spawns(viewer, start, 71), 'cancelled death dropped items', row)
                continue
            check(wait_until(lambda: arrow_spawns(viewer, start, 71), 3), 'missing drop', row)
            drop, = arrow_spawns(viewer, start, 71)
            expected = b'\x08\x07\x02' + fp.vi(fp.item_id('EMERALD')) + b'\x00\x00\xff'
            check(any(raw.endswith(expected) for raw in meta(viewer, start, drop[0])), 'drop contents', row)
    rows['stale'] = paper(admin, 'add 50 0 -', result=False, found=False)
    command(admin, '/summon cow 2.5 152 0.5', 'Summoned new')
    paper(admin, 'add 50 0 -', result=False, found=False)
    rows['replacement'] = expect(select(admin), found=True, hp=10., count=0)
    create_pen(admin, 10, kind='zombie')
    select(admin, 10)
    paper(admin, 'key poison')
    give(admin, ZOMBIE, 'poison', 'Unable to apply')
    rows['undead'] = paper(admin, count=0, changes=0)
    paper(admin, 'mode invert')
    give(admin, ZOMBIE, 'instant_health')
    row = await_state(admin, lambda q: q['hits'] == '1')
    rows['invert_harm'] = expect(row, hp=14., dmg='MAGIC')
    paper(admin, 'mode invert')
    give(admin, ZOMBIE, 'instant_damage')
    row = await_state(admin, lambda q: q['heals'] == '1')
    rows['invert_heal'] = expect(row, hp=18.)


def dimensions(admin, runner, rows):
    before = len(runner.packets)
    command(admin, f'/gamemode creative {RUNNER}', 'Creative')
    command(admin, f'/execute in the_nether run tp {RUNNER} .5 152 .5', 'Teleported')
    for packet in (0x50, 0x46, 0x2c):
        check(runner.wait_packet(lambda p: p[0] == packet, start=before, timeout=15), 'switch', packet)
    runner.move(.5, 152., .5)
    command(runner, '/list', ADMIN)
    create_pen(admin, dim='the_nether')
    first = select(admin)
    remote = select(admin, 2, 'NETHER')
    check(first['uid'] != remote['uid'], first, remote)
    paper(admin, 'key speed')
    give(admin, ONE, 'speed 1000000 6 true')
    rows['foreign'] = paper(admin, count=0, changes=0)
    command(admin, '/execute in the_nether run effect give ' + ONE + ' speed infinite 255', 'Applied effect')
    rows['nether'] = paper(admin, count=1, changes=1, amp=255, left=-1, flags='-PI')
    first = select(admin)
    check(19999000 < int(first['left']) <= 20000000, 'max duration', first)
    expect(first, amp=6, flags='---')
    rows['overworld'] = first
    command(admin, '/effect clear ' + ONE, 'Removed every effect')
    expect(select(admin, 2, 'NETHER'), left=-1, amp=255)


def persist(admin, rows):
    select(admin, 6)
    paper(admin, 'key speed')
    rows['saved'] = paper(admin, 'add -1 255 A', result=True, amp=255, left=-1, flags='A--')
    paper(admin, 'key luck')
    rows['saved_timer'] = paper(admin, 'add 18000000 9 PI', result=True, amp=9, count=2, flags='-PI')
    paper(admin, 'key glowing')
    rows['saved_glow'] = paper(admin, 'add -1 0 P', result=True, count=3, flags='-P-', left=-1)


def reload(out, args, rows):
    header = (out / 'world/mobs.dat').read_bytes()[:8]
    check(header == b'MCMOB13\n', 'missing extended record', header)
    with server(out, args, 'reload', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        scene(admin, join, False)
        select(admin, 6)
        rows['loaded'] = paper(admin, 'key speed', count=3, amp=255, flags='A--', left=-1)
        row = paper(admin, 'key luck', count=3, amp=9, flags='-PI')
        check(17998000 < int(row['left']) < int(rows['saved_timer']['left']), 'timer', row)
        rows['loaded_timer'] = row
        rows['loaded_glow'] = paper(admin, 'key glowing', amp=0, flags='-P-', left=-1, count=3)
        rows['cleared'] = paper(admin, 'clear', changes=3, count=0, result=True)


def run(args):
    out = stage(args, 'mob-fx', ADMIN)
    compile_plugin(out, Path(__file__).with_name('mob-effect-plugin'), 'MobEffectProbe')
    rows = {}
    with server(out, args, 'effects', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        runner = scene(admin, join)
        create_pen(admin)
        create_pen(admin, 6)
        if 'commands' in args.suites:
            commands(admin, runner, rows)
        if 'plugins' in args.suites:
            plugins(admin, rows)
        if 'appearance' in args.suites:
            appearance(admin, runner, join, rows)
        if 'combat' in args.suites:
            combat(admin, runner, rows)
        if 'dimensions' in args.suites:
            dimensions(admin, runner, rows)
        if 'restart' in args.suites:
            persist(admin, rows)
    if 'restart' in args.suites:
        reload(out, args, rows)
    (out / 'result.json').write_text(json.dumps(rows, indent=2) + '\n', encoding='utf8')
    print('PASS', len(rows), 'mob effects', out / 'result.json', flush=True)


if __name__ == '__main__':
    parser = arguments(__doc__)
    suites = ('commands', 'plugins', 'appearance', 'combat', 'dimensions', 'restart')
    parser.add_argument('--suites', choices=suites, nargs='+', default=suites)
    run(parser.parse_args())
