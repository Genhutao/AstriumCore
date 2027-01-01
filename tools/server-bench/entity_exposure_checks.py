"""Real Paper entity contact, submerged eyes, exposed rain and cross-dimensional isolation."""
from __future__ import annotations

import json
from pathlib import Path
import struct
import time
import zlib

import functional_probe as fp
from command_probe import wait_until
from daylight_checks import levels
from dimension_probe import parse_sync_pos
from dragon_battle_probe import check
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN, ACTOR = 'ExposureAdmin', 'ExposureActor'
X, Z = -15.9, .5  # The body overlaps the west edge of the chunk. Feet and eyes are inside it.
WATER, UNDER, RAIN, BUBBLE, POWDER, LAVA = 1, 2, 4, 8, 16, 32


def inspect(admin, name):
    packet = command(admin, '/exposure ' + name, 'EXP ').decode('utf8', 'replace')
    row = dict(field.split('=', 1) for field in packet.split('EXP ', 1)[1].split(' end', 1)[0].split())
    check('error' not in row, name, row)
    return {k: int(v) if v.isdigit() else v for k, v in row.items()}


def check_row(row, **expected):
    for key, value in expected.items():
        check(row.get(key) == value, key, value, row)
    return row


def travel(admin, bot, world, y, change=False):
    start = len(bot.packets)
    prefix = '/execute in ' + world + ' run '
    command(admin, prefix + f'tp {ACTOR} {X} {y} {Z}', 'Teleported')
    if change:
        check(bot.wait_packet(lambda p: p[0] == 0x50, timeout=10, start=start), 'missing respawn', world)
        for cx in (-1, -2):
            check(bot.wait_packet(lambda p: p[0] == 0x2c and p[1][:8] == struct.pack('>ii', cx, 0),
                                  timeout=15, start=start), 'missing chunk', cx, world)
    check(bot.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == (X, float(y), Z),
                          timeout=12, start=start), 'missing teleport', world, y)
    bot.move(X, float(y), Z)
    command(bot, '/list', ADMIN)
    command(admin, prefix + f'fill -20 {y-1} -3 -10 {y-1} 3 gold_block', 'Successfully filled')
    command(admin, prefix + f'fill -20 {y-1} -3 -10 {y-1} 3 stone', 'Successfully filled')


def weather(admin, name):
    command(admin, '/weather ' + name + ' 600s', 'Set the weather to')
    target = float(name != 'clear')
    check(wait_until(lambda: levels(admin)[0] == target, 16), 'weather not settled', name, levels(admin))


def transition(admin, name):
    command(admin, '/weather ' + name + ' 600s', 'Set the weather to')
    target = float(name != 'clear')
    observed = []
    end = time.monotonic() + 18
    while True:
        # The event query and the weather packet may straddle one server tick.
        before = levels(admin)[0]
        row = inspect(admin, 'weather')
        after = levels(admin)[0]
        choices = {RAIN if level + step > .2 else 0
                   for level in (before, after) for step in (-.0101, 0., .0101)}
        check(row['flags'] in choices, 'rain not following weather intensity', before, after, row)
        observed.append((after, row['flags']))
        if before == after == target:
            break
        check(time.monotonic() < end, 'weather stalled', observed)
        time.sleep(.16)
    check(any(.03 < v < .18 and not flags for v, flags in observed) and
          any(.22 < v < 1 and flags == RAIN for v, flags in observed), 'no rain threshold samples', observed)
    print('PASS rain intensity threshold', name, 'samples', len(observed), flush=True)
    return observed


def biome(admin, key, y):
    # Cover neighboring quart samples used by the seeded biome zoom.
    command(admin, f'/fillbiome -24 {y-8} -8 -8 {y+8} 8 {key}', 'biome')


def matrix(admin, who, dimension='NORMAL', sky=False):
    row = inspect(admin, who)
    r = RAIN if sky else 0
    check_row(row, dim=dimension, dry=r, restored=r, roof=0)
    # A fluid occupying the feet can cover a short item's entire body, while the player's
    # upper cell still sees rain. Other surface states are independent of weather.
    mask = ~RAIN
    values = {k: value & mask for k, value in row.items() if type(value) is int}
    short = who in ('item', 'high', 'orb')
    eye = UNDER if short and who != 'high' else 0
    check_row(values, feet=WATER | eye, pool=WATER | UNDER, shallow=0 if who == 'high' else WATER,
              logged=WATER | eye, bubble=WATER | eye | BUBBLE, lava=LAVA, powder=POWDER)
    if who in ('player', 'item', 'high'):
        check_row(values, adjacent=WATER, edge=POWDER)
    if who in ('item', 'high'):
        check_row(row, removed=0)
    if not sky:
        check(not any(n & RAIN for n in row.values() if type(n) is int), 'unexpected rain in dry case', row)
    if sky and who == 'player':
        check(row['feet'] & RAIN and not row['pool'] & RAIN, 'rain must sample both feet and head', row)
    print('PASS', who, dimension, row['xyz'], row['biome'], 'sky', bool(r), flush=True)
    return row


def callbacks(admin, bot):
    command(admin, '/setblock -14 223 0 obsidian', 'Changed the block')
    check_row(inspect(admin, 'arm'), shots=0, crystals=0)
    bot.send(0x34, struct.pack('>h', 0))
    bot.send(0x40, fp.vi(0) + fp.vi(301) + struct.pack('>ff', 0., 0.))
    check(wait_until(lambda: inspect(admin, 'events')['shots'] == 1, 7), 'no thrown projectile')
    bot.send(0x34, struct.pack('>h', 1))
    bot.use_item_on(-14, 223, 0, 1, 302)
    check(wait_until(lambda: inspect(admin, 'events')['crystals'] == 1, 7), 'no crystal event')
    row = check_row(inspect(admin, 'events'), shots=1, crystals=1, shot='0/3/32', crystal='0/3/32')
    print('PASS reserved projectile and end crystal event views', flush=True)
    return row


def run(args):
    out = stage(args, 'entity-exposure', ADMIN)
    compile_plugin(out, Path(__file__).with_name('entity-exposure-plugin'), 'EntityExposureProbe')
    # One stationary, unowned XP orb. The players remain far above the vanilla floor.
    orb = struct.pack('>iiii16s16s6dB', 0, 11, 1, 10, bytes(16), bytes(16), 14.5, -59, .5, 0., 0., 0., 1)
    data = b'ASTXP' + bytes((0, 0, 3)) + struct.pack('>I', 1) + orb
    (out / 'world/experience-orbs.dat').write_bytes(data + struct.pack('>I', zlib.crc32(data)))
    rows = {}
    with server(out, args, 'exposure', ADMIN) as (admin, join):
        fp.wait_initial_sync(admin)
        bot = join(ACTOR)
        fp.wait_initial_sync(bot)
        command(admin, '/gamemode creative ' + ADMIN, 'Creative')
        command(admin, '/gamemode creative ' + ACTOR, 'Creative')
        command(admin, '/gamerule advance_weather false', 'is now set to: false')
        command(admin, '/gamerule advance_time false', 'is now set to: false')
        command(admin, '/time set 6000', 'Set the time')
        command(admin, '/tp ' + ADMIN + ' 4.5 224 0.5', 'Teleported')
        travel(admin, bot, 'overworld', 224)
        weather(admin, 'clear')
        biome(admin, 'plains', 224)
        for who in ('player', 'item', 'high', 'orb'):
            rows[who] = matrix(admin, who)
        rows['scaled'] = check_row(inspect(admin, 'scaled'), edge=0, head=3, dry=0,
                                   water=1, lava=32, powder=16, outside=0)
        print('PASS hitbox scaling, dry scan ns', rows['scaled']['ns'], flush=True)
        rows['callbacks'] = callbacks(admin, bot)
        command(admin, '/summon cow -12.5 224 0.5', 'Summoned new')
        rows['cow'] = matrix(admin, 'cow')
        rows['onset'] = transition(admin, 'rain')
        rows['rain'] = matrix(admin, 'player', sky=True)
        rows['rain_item'] = matrix(admin, 'item', sky=True)
        for key in ('desert', 'snowy_plains', 'taiga', 'plains'):
            biome(admin, key, 224)
            row = matrix(admin, 'player', sky=key == 'plains')
            rows['high_' + key] = check_row(row, biome=key)
        # Taiga has rain at low altitude and snow at 224 in this fixture.
        travel(admin, bot, 'overworld', 70)
        # The upper platform itself initially shields the lower sample.
        rows['low_roof'] = matrix(admin, 'player')
        command(admin, '/setblock -16 223 0 air', 'Changed the block')
        biome(admin, 'taiga', 70)
        rows['low_taiga'] = check_row(matrix(admin, 'player', sky=True), biome='taiga')
        for world, environment in (('the_nether', 'NETHER'), ('the_end', 'THE_END')):
            travel(admin, bot, world, 224, True)
            for who in ('player', 'item'):
                rows[world + who] = matrix(admin, who, environment)
        travel(admin, bot, 'overworld', 224, True)
        rows['return'] = matrix(admin, 'player', sky=True)
        rows['clearing'] = transition(admin, 'clear')
    (out / 'result.json').write_text(json.dumps(rows, indent=2) + chr(10), encoding='utf8')
    print('PASS', len(rows), 'entity exposure checks', out / 'result.json', flush=True)


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
