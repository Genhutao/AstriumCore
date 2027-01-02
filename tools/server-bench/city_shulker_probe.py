"""Generated End-city encounters, persistence and real Paper shulker bullet events."""
import json
from pathlib import Path
import struct
import time
import zlib

import functional_probe as fp
from arrow_checks import arrow_spawns, meta, removed
from command_probe import wait_until
from dragon_battle_probe import check
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN, PLAYER = 'ShellObserver', 'ShellHunter'


def status(admin, action=''):
    body = command(admin, '/shellprobe' + (' ' + action if action else ''), 'SH ')
    reply = body.decode('utf8', errors='replace').split('SH ', 1)[1].split(' end', 1)[0]
    row = dict(pair.split('=', 1) for pair in reply.split())
    check(row.pop('errors') == '-', 'Paper assertion', reply)
    return {k: float(v) if k == 'hp' else int(v) for k, v in row.items()}


def poll(admin, timeout=12, **expected):
    stop = time.monotonic() + timeout
    while True:
        row = status(admin)
        if all(row[k] == v for k, v in expected.items()):
            return row
        check(time.monotonic() < stop, 'shulker callbacks', expected, row)
        time.sleep(.15)


def residents(admin, first):
    start = len(admin.packets)
    command(admin, '/execute in minecraft:the_end run tp @s 104.5 69 104.5', 'Teleported')
    check(admin.wait_packet(lambda p: p[0] == 0x50, 10, start), 'no dimension switch')
    # On restart a saved overworld combat fixture may still be spawning
    # while teleport is pending. Count only after the actual respawn packet.
    start = next(i + 1 for i, p in enumerate(admin.packets) if i >= start and p[0] == 0x50)
    active = poll(admin, city=9, spawns=10 if first else 0, launched=0)
    check(wait_until(lambda: len(arrow_spawns(admin, start, 112)) >= 9, 10), 'missing residents', active)
    shells = arrow_spawns(admin, start, 112)
    coords = {(x, y, z) for _, _, (x, y, z), *_ in shells}
    check(len(shells) == len(coords) == 9 and (103.5, 64., 105.5) not in coords and
          (123.5, 65., 106.5) in coords, 'cancelled resident or ship missing', coords)
    # The default is closed, so an initially idle resident has no peek patch.
    check(all(b'\x11\0d\xff' not in meta(admin, start, s[0]) for s in shells),
          'idle closed shells', [meta(admin, start, s[0]) for s in shells])
    print('PASS', '10 real spawn requests, one veto' if first else '9 restored, no duplicated or vetoed spawns',
          'across a tower and ship', flush=True)
    command(admin, '/execute in minecraft:overworld run tp @s 6.5 -59 6.5', 'Teleported')
    return sorted(coords)


def combat(admin, join):
    bot = join(PLAYER)
    fp.wait_initial_sync(bot)
    command(admin, '/gamerule naturalRegeneration false', 'is now set to: false')
    command(admin, f'/tp {PLAYER} 0.5 -59 0.5 0 0', 'Teleported')
    bot.send(0x1e, struct.pack('>dddffB', .5, -59., .5, 0., 0., 1))
    command(admin, f'/gamemode survival {PLAYER}', 'Survival')
    command(admin, '/fill -1 -59 4 1 -57 4 stone', 'Successfully filled')
    start = len(bot.packets)
    command(admin, '/summon shulker 0.5 -59 7.5', 'Summoned new')
    check(wait_until(lambda: arrow_spawns(bot, start, 112), 6), 'no shulker')
    resident, = arrow_spawns(bot, start, 112)
    owner = resident[0]
    time.sleep(1.3)
    check(not arrow_spawns(bot, start, 113) and b'\x11\0d\xff' not in meta(bot, start, owner),
          'closed behind wall', meta(bot, start, owner))
    blocked = status(admin)
    check(blocked['summoned'] == 1 and not blocked['launched'], 'line of sight', blocked)
    command(admin, '/fill -1 -59 4 1 -57 4 air', 'Successfully filled')
    after_veto = poll(admin, denied=1, living=0, hp=20, hit=0)
    check(not arrow_spawns(bot, start, 113) and b'\x11\0d\xff' in meta(bot, start, owner),
          'vetoed before publication', after_veto, meta(bot, start, owner))
    print('PASS closed through wall, opened after mining, vetoed launch has no client entity', flush=True)
    rows = {}
    for count, (mode, hp, hits, effects) in enumerate((
            ('vetoHit', 20, 0, 0), ('vetoDamage', 20, 1, 0),
            ('vetoEffect', 18, 2, 1), ('edit', 16, 3, 2)), 1):
        index = len(bot.packets)
        status(admin, mode)
        check(wait_until(lambda: arrow_spawns(bot, index, 113), 10), 'no bullet', mode, status(admin))
        projectile, = arrow_spawns(bot, index, 113)
        wire, uid, pos, vel, _, shooter = projectile
        check(shooter == owner and pos == (.5, -58.5, 7.5) and vel == (0., 0., 0.), 'muzzle', projectile)
        row = poll(admin, hit=count, damage=hits, effect=effects, living=0, lost=0,
                   evicted=count, hp=hp, **{mode if mode != 'edit' else 'edits': 1})
        check(wait_until(lambda: removed(bot, index, wire), 4), 'client ghost', wire)
        damage = [p for n, p, _ in bot.packets[index:] if n == 0x19 and fp.read_vi(p)[0] == bot.entity_id]
        health = [struct.unpack_from('>f', p)[0] for n, p, _ in bot.packets[index:] if n == 0x66]
        if hp < 20:
            check(health and health[-1] == hp and len(damage) == 1, 'health', hp, health, damage)
            raw = damage[0]
            _, off = fp.read_vi(raw)
            kind, off = fp.read_vi(raw, off)
            causing, off = fp.read_vi(raw, off)
            direct, off = fp.read_vi(raw, off)
            check((kind, causing, direct) == (30, owner + 1, wire + 1), 'source', raw)
        else:
            check(not damage and all(v == 20. for v in health), 'cancelled effect', damage, health)
        check((row['ok'] == 1 and 0 < row['lev'] <= 200) if mode == 'edit' else not row['lev'],
              'levitation', row)
        rows[mode] = row
        print('PASS', mode, 'projectile', wire, 'health', hp, 'levitation ticks', row['lev'], flush=True)
    command(admin, f'/gamemode creative {PLAYER}', 'Creative')
    check(wait_until(lambda: b'\x11\0\0\xff' in meta(bot, index, owner), 4),
          'creative target still tracked', meta(bot, index, owner))
    poll(admin, closed=1, x=0)
    # Shoot from outside melee range while creative keeps the shell closed.
    command(admin, f'/item replace entity {PLAYER} weapon.mainhand with bow', 'Replaced')
    command(admin, f'/tp {PLAYER} 0.5 -59 0.5 0 8', 'Teleported')
    bot.send(0x1e, struct.pack('>dddffB', .5, -59., .5, 0., 8., 1))
    index = len(bot.packets)
    bot.send(0x40, fp.vi(0) + fp.vi(51) + struct.pack('>ff', 0., 8.))
    check(bot.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == 51, 6, index), 'draw bow')
    time.sleep(1.25)
    bot.send(0x28, fp.vi(5) + struct.pack('>qB', 0, 0) + fp.vi(52))
    check(wait_until(lambda: arrow_spawns(bot, index), 6), 'no arrow')
    arrow, = arrow_spawns(bot, index)

    def positions(wire):
        for kind, raw, _ in bot.packets[index:]:
            if kind != 0x23:
                continue
            entity, offset = fp.read_vi(raw)
            if entity == wire:
                yield struct.unpack_from('>dddddd', raw, offset)

    rows['closedHit'] = poll(admin, bounce=1, penetrated=0, closed=1, x=0)
    check(wait_until(lambda: any(p[-1] < -.1 for p in positions(arrow[0])), 4),
          'no reflected arrow velocity', list(positions(arrow[0])))
    print('PASS closed shell reflects a player arrow before damage', flush=True)

    index = len(bot.packets)
    command(admin, '/setblock 0 -60 7 air', 'Changed')
    rows['repair'] = poll(admin, moves=3, x=0, closed=1)
    time.sleep(.5)
    check(status(admin)['moves'] == 3, 'repair during the callback was lost')
    check(not any(p[:3] != (.5, -59., 7.5) for p in positions(owner)), 'published a rejected teleport')
    command(admin, '/setblock 0 -60 7 air', 'Changed')
    rows['redirect'] = poll(admin, moves=4, x=1, closed=1)
    check(wait_until(lambda: any(p[:3] == (1.5, -59., 7.5) for p in positions(owner)), 4),
          'missing redirected position', list(positions(owner)))
    print('PASS cancelled, out-of-range, repaired and redirected shulker teleports', flush=True)
    return rows


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'city-shulker', ADMIN)
    compile_plugin(out, Path(__file__).with_name('city-shulker-plugin'), 'CityShulkerProbe')
    with server(out, args, 'first', ADMIN, properties={'difficulty': 'normal'}) as (admin, join):
        fp.wait_initial_sync(admin)
        coords = residents(admin, True)
        tests = combat(admin, join)
    raw = (out / 'world/DIM1/mobs.dat').read_bytes()
    check(raw.startswith(b'MCMOB18\n') and raw[-7] == 1 and
          int.from_bytes(raw[-6:-4], 'little') == 0x3ff and
          zlib.crc32(raw[:-4]) == int.from_bytes(raw[-4:], 'little'), 'MCMOB18 frame, mask or CRC')
    with server(out, args, 'second', ADMIN, properties={'difficulty': 'normal'}) as (admin, _):
        fp.wait_initial_sync(admin)
        check(residents(admin, False) == coords, 'positions changed across restart')
        poll(admin, moves=0, x=1, closed=1)
    (out / 'results.json').write_text(json.dumps(dict(city=coords, combat=tests), indent=2), encoding='utf8')


if __name__ == '__main__':
    main()
