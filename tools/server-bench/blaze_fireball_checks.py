"""Protocol 774 blaze volleys, Bukkit projectile edits, difficulty and conditional ignition."""
from __future__ import annotations

import json
import math
import struct
from pathlib import Path
import time

import functional_probe as fp
from arrow_checks import arrow_spawns, meta, removed
from command_probe import decode_block_updates, wait_until
from dragon_battle_probe import attack, check
from end_crystal_probe import explosions
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from player_death_probe import decode_set_health

ADMIN, TARGET = 'BlazeObserver', 'BlazeTarget'
ORIGIN = (.5, -59., .5)
BLAZE, SMALL = 14, 118
MODES = ('peaceful', 'cancel', 'burst', 'rapid', 'shield', 'freeze', 'hitcancel', 'hitremove', 'damagecancel',
         'dry', 'combustcancel', 'rule', 'resistance', 'easy', 'normal', 'hard', 'rewrite', 'water', 'cow',
         'wall-nogrief', 'wall-cancel', 'wall-dry', 'wall-stale', 'wall')


def paper(admin, operation='stats', **expected):
    reply = command(admin, '/blazeprobe ' + operation, 'BF ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in reply.split('BF ', 1)[1].split(' end', 1)[0].split())
    expected.update(errors='-', exploded=0)
    for key, value in expected.items():
        wanted = str(value).lower() if isinstance(value, bool) else str(value)
        check(row.get(key) == wanted, 'blaze callback', operation, key, value, row)
    return row


def poll(admin, condition, timeout=8):
    until = time.monotonic() + timeout
    while True:
        row = paper(admin)
        if condition(row):
            return row
        check(time.monotonic() < until, 'timed out waiting for blaze', row)
        time.sleep(.075)


def check_shot(shot, owner):
    wire, uid, position, velocity, _, source = shot
    check(uid.replace('-', '').startswith('4d4346495245') and source == owner, 'shot identity', shot, owner)
    check(math.dist(position, (.5, -57.6, 4.5)) < .001, 'muzzle', shot)
    return wire, velocity


def fire_flags(observer, start, entity):
    return [bool(flags[2] & 1) for flags in meta(observer, start, entity)
            if len(flags) >= 3 and flags.startswith(bytes(2))]


def trial(admin, bot, mode):
    difficulty = mode if mode in ('easy', 'hard') else 'normal'
    amount = {'easy': 3.5, 'normal': 5., 'hard': 7.5}[difficulty]
    command(admin, '/difficulty ' + difficulty, 'The difficulty has been set to')
    grief = 'false' if mode == 'wall-nogrief' else 'true'
    command(admin, '/gamerule mobGriefing ' + grief, 'is now set to: ' + grief)
    paper(admin, 'rest', hp=20., remaining=0)
    tp(admin, bot, ORIGIN, ADMIN)
    if mode == 'resistance':
        command(admin, '/effect give ' + TARGET + ' fire_resistance 90', 'Applied effect')
    if mode == 'rule':
        command(admin, '/gamerule fireDamage false', 'is now set to: false')
    if mode == 'water':
        command(admin, '/fill 10 -60 4 12 -59 6 stone', 'Successfully filled')
        command(admin, '/setblock 11 -59 5 water', 'Changed the block')
    if mode == 'shield':
        command(admin, f'/item replace entity {TARGET} weapon.offhand with shield', 'Replaced')
        bot.send(0x1e, struct.pack('>dddffB', *ORIGIN, 0., 0., 1))
        bot.send(0x40, fp.vi(1) + fp.vi(101) + struct.pack('>ff', 0., 0.))
        poll(admin, lambda data: data['guarding'] == 'true', 5)
    ready = paper(admin, mode, attempts=0, hits=0, alive=False)
    observed = len(admin.packets)
    start = len(bot.packets)
    command(admin, '/summon blaze 0.5 -59 4.5', 'Summoned new')
    check(wait_until(lambda: arrow_spawns(bot, start, BLAZE), 4), 'blaze not published')
    actor, = arrow_spawns(bot, start, BLAZE)
    owner = actor[0]

    def peaceful():
        command(admin, '/difficulty peaceful', 'The difficulty has been set to')
        check(wait_until(lambda: removed(bot, start, owner), 4), 'blaze retained in peaceful', mode)
        command(admin, '/execute unless entity @e[type=blaze]', 'Test passed')

    if mode == 'peaceful':
        command(admin, '/summon cow 7.5 -59 7.5', 'Summoned new')
        check(wait_until(lambda: arrow_spawns(bot, start, 30), 3), 'no test cow')
        paper(admin, 'burnstate', cowfire=0)
        peaceful()
        row = paper(admin, 'expired', shots=0, attempts=0, hits=0)
        check(not arrow_spawns(bot, start, SMALL), 'shot in peaceful', row)
        return row

    if mode == 'cancel':
        poll(admin, lambda data: int(data['attempts']) >= 3)
        row = paper(admin, attempts=3, gap1=6, gap2=6, shots=0, blocked=3, hits=0, hp=20.)
        check(not arrow_spawns(bot, start, SMALL), 'cancelled burst reached client')
    elif mode == 'rapid':
        poll(admin, lambda data: int(data['hits']) == 3)
        row = paper(admin, attempts=3, gap1=6, gap2=6, hits=3, hp=10., damage=2, burns=0, lights=0)
        check(wait_until(lambda: 10. in decode_set_health(bot.packets, start), 4), 'rapid final hp')
        health = [n for n in decode_set_health(bot.packets, start) if n < 20]
        check(set(health) == {15., 10.} and health[0] == 15., 'rapid hurt time', health)
    elif mode == 'burst':
        check(wait_until(lambda: len(arrow_spawns(bot, start, SMALL)) >= 3, 8), 'missing burst', paper(admin))
        volley = arrow_spawns(bot, start, SMALL)
        check(len(volley) == len({shot[0] for shot in volley}) == 3, 'burst ids', volley)
        for shot in volley:
            wire, velocity = check_shot(shot, owner)
            check(abs(math.hypot(*velocity) - .1) < .0002 and velocity[2] < 0, 'flight', shot)
            check(wait_until(lambda: removed(bot, start, wire), 4), 'shot not consumed', shot)
        row = paper(admin, attempts=3, gap1=6, gap2=6, hits=3, hp=20., burns=0, lights=0)
    else:
        check(wait_until(lambda: arrow_spawns(bot, start, SMALL), 8), 'no shot', mode, paper(admin))
        shot, = arrow_spawns(bot, start, SMALL)
        wire, velocity = check_shot(shot, owner)
        if mode == 'cow':
            command(admin, '/summon cow 0.5 -59 2.5', 'Summoned new')
            check(wait_until(lambda: arrow_spawns(bot, start, 30), 3), 'no cow')
            cow = arrow_spawns(bot, start, 30)[0][0]
            paper(admin, 'aim')
        if mode == 'freeze':
            check(velocity == (0., 0., 0.), 'velocity not applied', shot)
            command(admin, '/execute if entity @e[type=small_fireball]', 'Test passed')
            command(admin, '/execute unless entity @e[type=fireball]', 'Test passed')
            command(admin, '/data get entity @e[type=small_fireball,limit=1] Item.id', 'fire_charge')
            paper(admin, owner=owner, wire=wire, alive=True, trackers=2, fire=False)
            paper(admin, 'owner', owner=owner, alive=True, fire=True, damage=0)
            tp(admin, bot, (.5, -59., 2.5), ADMIN)
            attack(bot, wire)
            command(bot, '/list', ADMIN)
            paper(admin, owner=owner, alive=True, damage=0, hits=0)
            paper(admin, 'remove', alive=False)
        check(wait_until(lambda: removed(bot, start, wire), 4), 'projectile survived', mode, paper(admin))
        row = paper(admin, wire=wire, owner=owner, alive=False, shots=1, hits=int(mode != 'freeze'))
        health = decode_set_health(bot.packets, start)
        if mode == 'cow':
            row = paper(admin, order='LHDC', impact='COW', raw=5., damage=1, burns=1, hp=20.)
            check(0 < int(row['cowfire']) <= 100, 'cow not burning', row)
            check(wait_until(lambda: any(fire_flags(bot, start, cow)), 2), 'missing cow fire bit')
            veto = poll(admin, lambda data: int(data['mobticks']) > 0)
            check(float(veto['cowhp']) == float(row['cowhp']), 'fire damage veto ignored', veto)
            revived = poll(admin, lambda data: int(data['mobdeath']) > 0)
            check(float(revived['cowhp']) == 4., 'fire death veto ignored', revived)
            row = poll(admin, lambda data: int(data['mobdeath']) >= 2)
            check(int(row['mobticks']) == 3 and int(row['cooked']) > 0 and
                  wait_until(lambda: removed(bot, start, cow), 5), 'cow death', row)
        elif mode == 'shield':
            row = paper(admin, hp=20., impact=TARGET, order='LHD', damage=1, guarding=True,
                        raw=5., applied=0., remaining=0, burns=0)
            check(not any(pid == 0x19 and fp.read_vi(data)[0] == bot.entity_id
                          for pid, data, _ in bot.packets[start:]), 'blocked hit sent damage')
            bot.player_action(5, 0, 0, 0, 0, 102)
            poll(admin, lambda data: data['guarding'] == 'false', 4)
            command(admin, f'/clear {TARGET} shield', 'Cleared 1 item')
        elif mode.startswith('wall'):
            fires = mode in ('wall', 'wall-cancel', 'wall-stale')
            row = paper(admin, order='LHF' if fires else 'LH', impact='0,-58,2', face='SOUTH',
                        ignite='0,-58,3' if fires else '-', lights=int(fires), damage=0, burns=0, hp=20.)
            state = {'wall': 'fire', 'wall-stale': 'gold_block'}.get(mode, 'air')
            command(admin, '/execute if block 0 -58 3 ' + state, 'Test passed')
            if state != 'air':
                check(wait_until(lambda: (0, -58, 3) in decode_block_updates(bot.packets, start), 4),
                      'missing ignition broadcast', mode)
            command(admin, '/fill 0 -59 2 0 -58 3 air', 'Successfully filled')
        elif mode in ('hitcancel', 'hitremove', 'damagecancel', 'rule', 'resistance'):
            damaged = int(mode == 'damagecancel')
            row = paper(admin, impact=TARGET, order='LHD' if damaged else 'LH', damage=damaged,
                        burns=0, hp=20., remaining=0, ticks=0)
            check(not [hp for hp in health if hp < 20], 'vetoed hit hurt player', mode, health)
        elif mode != 'freeze':
            burning = mode not in ('combustcancel', 'dry')
            dealt = 2. if mode == 'rewrite' else amount
            row = paper(admin, impact=TARGET, order='LHD' if mode == 'dry' else 'LHDC',
                        damage=1, raw=amount, applied=dealt, burns=int(mode != 'dry'), lights=0)
            check(wait_until(lambda: 20. - dealt in decode_set_health(bot.packets, start), 4),
                  'wrong health packet', mode, decode_set_health(bot.packets, start), row)
            if burning:
                duration = 25 if mode == 'rewrite' else 100
                check(0 < int(row['remaining']) <= duration and float(row['seconds']) == duration / 20,
                      'combustion duration', row)
                check(wait_until(lambda: any(fire_flags(admin, observed, bot.entity_id)), 2),
                      'missing burning metadata', mode, fire_flags(admin, observed, bot.entity_id))
                if mode == 'water':
                    tp(admin, bot, (11.5, -59., 5.5), ADMIN)
                    row = poll(admin, lambda data: int(data['remaining']) == 0, 2)
                    check(int(row['ticks']) == 0 and float(row['hp']) == 15., 'post-water hurt', row)
                    check(wait_until(lambda: fire_flags(admin, observed, bot.entity_id)[-1:] == [False], 2),
                          'still burning in water', fire_flags(admin, observed, bot.entity_id))
                if mode in ('normal', 'rewrite'):
                    row = poll(admin, lambda data: int(data['ticks']) > 0)
                    check(float(row['hp']) < 20. - dealt, 'burning did not affect health', row)
                    if mode == 'rewrite':
                        row = poll(admin, lambda data: int(data['remaining']) == 0)
                        check(int(row['ticks']) <= 2, 'duration edit ignored', row)
            else:
                check(int(row['remaining']) == 0 and not int(row['ticks']), 'unexpected fire', row)
    if mode == 'resistance':
        command(admin, '/effect clear ' + TARGET + ' fire_resistance', 'Removed effect')
    if mode == 'rule':
        command(admin, '/gamerule fireDamage true', 'is now set to: true')
    check(int(row['first']) - int(ready['now']) >= 58, 'no charge-up', ready, row)
    check(not explosions(bot, start) and not arrow_spawns(bot, start, 52), 'unexpected explosion')
    peaceful()
    return row


def run(args):
    out = stage(args, 'blaze-fireball', ADMIN)
    compile_plugin(out, Path(__file__).with_name('blaze-fireball-plugin'), 'BlazeFireballProbe')
    rows = {}
    with server(out, args, 'blaze', ADMIN, properties={'difficulty': 'peaceful'},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        bot = join(TARGET)
        fp.wait_initial_sync(bot)
        command(admin, '/gamerule naturalRegeneration false', 'is now set to: false')
        command(admin, '/gamemode survival ' + TARGET, 'Survival')
        tp(admin, admin, (6.5, -59., 6.5), ADMIN)
        # An observation screen behind the target catches randomized misses of the unedited volley.
        command(admin, '/fill -7 -59 -2 7 -52 -2 obsidian', 'Successfully filled')
        for mode in args.only or MODES:
            row = trial(admin, bot, mode)
            rows[mode] = row
            print('PASS', mode, row['order'], row['impact'], row['hp'], flush=True)
    (out / 'result.json').write_text(json.dumps(rows, indent=2) + '\n', encoding='utf8')
    print(f'PASS {len(rows)} blaze cases', out / 'result.json', flush=True)
    return rows


if __name__ == '__main__':
    parser = arguments(__doc__)
    parser.add_argument('--only', nargs='+', choices=MODES)
    run(parser.parse_args())
