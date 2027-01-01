"""Real Paper callbacks and wire-level ghast fireballs against a survival player."""
from __future__ import annotations

import json
import math
import struct
import time

from arrow_checks import arrow_spawns, meta, removed
from command_probe import wait_until
from dragon_battle_probe import attack, check
from end_crystal_probe import explosions, level_events
from fireball_checks import install, paper
import functional_probe as fp
from paper_probe_host import arguments, command, server, stage
from player_death_probe import decode_set_health, orb_values

ADMIN, TARGET = 'GhastObserver', 'GhastHunter'
ORIGIN = (0., -59., .5)


def poll(admin, condition, timeout=7):
    until = time.monotonic() + timeout
    while True:
        row = paper(admin)
        if condition(row):
            return row
        check(time.monotonic() < until, 'timed out waiting for fireball', row)
        time.sleep(.075)


def movements(bot, start, wire):
    for pid, body, _ in bot.packets[start:]:
        if pid == 0x23:
            entity, off = fp.read_vi(body)
            if entity == wire:
                yield struct.unpack_from('>dddddd', body, off)


def setup(admin, join):
    fp.wait_initial_sync(admin)
    player = join(TARGET)
    fp.wait_initial_sync(player)
    command(admin, '/gamerule naturalRegeneration false', 'is now set to: false')
    command(admin, '/gamerule mobGriefing false', 'is now set to: false')
    command(admin, '/tp 6.5 -59 6.5', 'Teleported')
    command(admin, f'/tp {TARGET} 0.0 -59 0.5 0 -4', 'Teleported')
    player.send(0x1e, struct.pack('>dddffB', *ORIGIN, 0., -4., 1))
    command(admin, f'/gamemode survival {TARGET}', 'Survival')
    command(admin, '/execute if entity @s[gamemode=creative]', 'Test passed')
    # Limit the shot's initial conditions, not the AI. A 4x4x4 cell has a
    # clear line of sight to the target but no room to wander out of range.
    for region in ('-3 -60 17 2 -55 22 obsidian', '-2 -59 18 1 -56 21 air',
                   '-1 -58 17 0 -57 17 air'):
        command(admin, '/fill ' + region, 'Successfully filled')
    return player


def summon(admin, bot, mode):
    paper(admin, mode)
    start = len(bot.packets)
    command(admin, '/summon ghast 0.0 -59 20.0', 'Summoned new')
    check(wait_until(lambda: arrow_spawns(bot, start, 57), 5), 'no ghast')
    ghost, = arrow_spawns(bot, start, 57)
    return ghost[0], start


def wait_for_shot(bot, start, owner, timeout=6):
    check(wait_until(lambda: arrow_spawns(bot, start, 52), timeout), 'no fireball', owner,
          meta(bot, start, owner), level_events(bot, start, 1015), bot.error)
    shot, = arrow_spawns(bot, start, 52)
    wire, uid, pos, vel, _, shooter = shot
    check(shooter == owner and uid.replace('-', '').startswith('4d4346495245'), 'fireball id', shot)
    check(math.dist(pos, (0., -56.5, 16.)) < .001, 'muzzle', shot)
    return wire, vel


def basic(admin, bot):
    owner, start = summon(admin, bot, 'launchcancel')
    row = poll(admin, lambda data: data['cancelled'] == '1')
    check(row['owner'] == 'GHAST' and row['launch'] == '1' and not arrow_spawns(bot, start, 52),
          'cancelled launch published', row)
    check(wait_until(lambda: b'\x10\x08\0\xff' in meta(bot, start, owner), 3), 'no end of charge')
    check([p for p in meta(bot, start, owner) if p[0] == 16] == [b'\x10\x08\1\xff', b'\x10\x08\0\xff'],
          'wrong charge sequence', meta(bot, start, owner))
    check(len(level_events(bot, start, 1015)) == 1 and not level_events(bot, start, 1016), 'launch sound')
    print('PASS charging metadata, launch cancellation, no orphan or fire sound', flush=True)
    start = len(bot.packets)
    paper(admin, 'edit 0 0 0 1 false')
    wire, vel = wait_for_shot(bot, start, owner)
    check(vel == (0., 0., 0.), 'launch edits', vel)
    check(len(level_events(bot, start, 1016)) == 1, 'launch sound missing')
    paper(admin, f'read {wire}', alive=1, owner='GHAST', ownerwire=owner, trackers=2, fire=False, radius='1.0')
    command(admin, '/execute if entity @e[type=fireball,nbt={ExplosionPower:1b}]', 'Test passed')
    command(admin, '/data get entity @e[type=fireball,limit=1] Item.id', 'fire_charge')
    paper(admin, f'remove {wire}', alive=1)
    check(wait_until(lambda: removed(bot, start, wire), 3), 'removed fireball survived')
    paper(admin, f'read {wire}', alive=0)
    print('PASS edited launch velocity and fire, API identity, two trackers, selectors and remove', flush=True)
    results = {}
    for mode in ('hitcancel', 'damagecancel', 'primecancel'):
        start = len(bot.packets)
        paper(admin, mode)
        wire, vel = wait_for_shot(bot, start, owner)
        check(abs(math.hypot(*vel) - .1) < .00015 and vel[2] < -.09, 'launch direction', vel)
        check(wait_until(lambda: removed(bot, start, wire), 5), 'missed player', mode, paper(admin))
        path = list(movements(bot, start, wire))
        check(len(path) >= 6 and all(a[2] > b[2] and a[5] > b[5] for a,b in zip(path,path[1:])),
              'unaccelerated flight', path)
        hit = paper(admin, launch=1, hit=1, target=TARGET, explode=0, ignites=0)
        health = decode_set_health(bot.packets, start)
        if mode == 'hitcancel':
            paper(admin, cancelled=1, contact=0, prime=0, blast=0)
            check(not health and not explosions(bot, start), 'cancelled contact did damage', hit, health)
        elif mode == 'damagecancel':
            paper(admin, prime=1, contact=1, blast=1, cancelled=2)
            check(not health and len(explosions(bot, start)) == 1, 'damage cancellation', hit, health)
        else:
            paper(admin, cancelled=1, contact=1, prime=1, blast=0)
            check(health and health[-1] == 14. and not explosions(bot, start),
                  'prime veto must preserve direct hit', hit, health)
        results[mode] = hit
        print('PASS', mode, 'accelerating flight samples', len(path), 'health', health, flush=True)
    return owner, results


def reflect(admin, bot, owner):
    results = {}
    command(admin, f'/effect give {TARGET} resistance 60 3', 'Applied effect')
    for mode in ('deflectcancel', 'deathcancel', 'deathdrop'):
        start = len(bot.packets)
        paper(admin, mode)
        wire, vel = wait_for_shot(bot, start, owner)
        attack(bot, wire)  # outside reach must not be sent to listeners
        check(wait_until(lambda: any(0 < p[2] < 5.6 for p in movements(bot, start, wire)), 4),
              'no projectile inside reach', mode, wire)
        attack(bot, wire)
        check(wait_until(lambda: removed(bot, start, wire), 5), 'reflected shot still active', mode)
        history = list(movements(bot, start, wire))
        row = paper(admin, launch=1, hit=1, deflect=1)
        if mode == 'deflectcancel':
            check(all(p[5] < 0 for p in history), 'cancelled deflection changed direction', history)
            paper(admin, owner='GHAST', target=TARGET, cancelled=1, contact=1, blast=1)
        else:
            check(any(p[5] > .95 for p in history), 'no return vector', history)
            paper(admin, target='GHAST', owner=TARGET, killer=TARGET, death=1, contact=1, discs=1)
            if mode == 'deathcancel':
                check(not removed(bot, start, owner) and not orb_values(bot, start),
                      'cancelled ghast death retired actor or paid XP', row)
                paper(admin, cancelled=1)
                command(admin, '/execute if entity @e[type=ghast,nbt={Health:4f}]', 'Test passed')
            else:
                check(wait_until(lambda: removed(bot, start, owner), 3), 'ghast survived', row)
                check(wait_until(lambda: sum(n for _,n in orb_values(bot, start)) == 13, 5),
                      'wrong ghast XP', orb_values(bot, start))
                expected = bytes((8, 7, 2)) + fp.vi(fp.item_id('DIAMOND'))
                def drops():
                    return [entry for item, *_ in arrow_spawns(bot, start, 71)
                            for entry in meta(bot, start, item) if entry.startswith(expected)]
                check(wait_until(drops, 4) and len(drops()) == 1, 'edited diamond drop', drops())
                paper(admin, cancelled=0, xp=13)
        results[mode] = row
        print('PASS', mode, 'owner', row['owner'], 'target', row['target'],
              'flight samples', len(history), 'XP', row['xp'], flush=True)
    return results


def block_effects(admin, bot):
    # A horizontal shot travels above the natural sightline. Its first block
    # is at (0,-57,5), with a second breakable block and a protected backing.
    command(admin, '/fill -6 -60 0 5 -60 13 obsidian', 'Successfully filled')
    command(admin, '/fill -1 -57 4 0 -57 4 obsidian', 'Successfully filled')
    wall = '/fill -1 -57 5 0 -57 5 oak_planks'
    command(admin, wall, 'Successfully filled')
    owner, start = summon(admin, bot, 'edit 0 0 -0.1 3 false')
    rows = {}

    def impact(mode, fire=False):
        nonlocal start
        if rows:
            start = len(bot.packets)
            paper(admin, 'edit 0 -0.024 -0.1 3 true' if fire else 'edit 0 0 -0.1 3 false')
        wire, _ = wait_for_shot(bot, start, owner, 9)
        paper(admin, mode)
        check(wait_until(lambda: removed(bot, start, wire), 5), 'unresolved block impact', mode)
        hit = paper(admin, hit=1, prime=1, target='BLOCK', fire=fire, radius='3.0')
        frames = explosions(bot, start)
        check(len(frames) == 1 and frames[0][1] == 3., 'wrong explosion frame', frames)
        check(frames[0][2] == (0 if mode == 'blockcancel' else int(hit['left'])), 'block count', hit, frames)
        if not fire:
            check(hit['hitat'] == '0,-57,5' and hit['face'] == 'SOUTH', 'impact location', hit)
        rows[mode] = hit
        print('PASS', mode, 'block impact', hit['hitat'], 'broken', frames[0][2],
              'ignition attempts', hit['ignites'], flush=True)
        return hit

    def block(x, material):
        command(admin, f'/execute if block {x} -57 5 {material}', 'Test passed')

    impact('allow')
    rows['mobGriefing=false'] = rows.pop('allow')
    paper(admin, explode=0, ignites=0)
    block(0, 'oak_planks')
    command(admin, '/gamerule mobGriefing true', 'is now set to: true')
    impact('blockcancel')
    paper(admin, explode=1, blocks=2, cancelled=1)
    block(0, 'oak_planks')
    block(-1, 'oak_planks')
    impact('filter 0 -57 5')
    paper(admin, explode=1, blocks=2, left=1)
    block(0, 'oak_planks')
    block(-1, 'air')
    command(admin, wall, 'Successfully filled')
    impact('yield 0')
    paper(admin, explode=1, blocks=2, left=2)
    block(0, 'air')
    block(-1, 'air')
    check(not arrow_spawns(bot, start, 71), 'yield=0 dropped items')
    command(admin, '/execute if block 0 -57 4 obsidian', 'Test passed')
    command(admin, '/fill -1 -57 4 0 -57 4 air', 'Successfully filled')
    for mode in ('ignitecancel', 'allow'):
        hit = impact(mode, True)
        check(int(hit['ignites']) > 0 and int(hit['cancelled']) ==
              (int(hit['ignites']) if mode == 'ignitecancel' else 0), 'ignition veto', hit)
        xyz = hit['ignited'].replace(',', ' ')
        block_type = 'air' if mode == 'ignitecancel' else 'fire'
        command(admin, f'/execute if block {xyz} {block_type}', 'Test passed')
        command(admin, '/execute if block 0 -60 5 obsidian', 'Test passed')
        if mode == 'allow':
            rows['ignite'] = rows.pop('allow')
    return rows


def main():
    parser = arguments(__doc__)
    parser.add_argument('--blocks-only', action='store_true')
    args = parser.parse_args()
    out = stage(args, 'ghast-fireball', ADMIN)
    install(out)
    with server(out, args, 'fireball', ADMIN, properties={'difficulty': 'normal'},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        bot = setup(admin, join)
        rows = {}
        if not args.blocks_only:
            owner, rows = basic(admin, bot)
            rows.update(reflect(admin, bot, owner))
        rows['blocks'] = block_effects(admin, bot)
    (out / 'result.json').write_text(json.dumps(rows, indent=2) + '\n', encoding='utf8')
    print('PASS', out / 'result.json', flush=True)


if __name__ == '__main__':
    main()
