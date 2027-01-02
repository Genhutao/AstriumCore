"""Generated ship frame, wall occlusion, Paper interactions and one-time elytra drops."""
import json
from pathlib import Path
import time
import zlib

import functional_probe as fp
from arrow_checks import arrow_spawns, meta, removed
from command_probe import wait_until
from dragon_battle_probe import attack, check
from paper_probe_host import arguments, command, compile_plugin, server, stage
from player_death_probe import collects

ADMIN, PLAYER = 'WingObserver', 'WingHunter'
OPTIONS = {'difficulty': 'peaceful'}


def status(admin, mode=''):
    response = command(admin, '/shipprobe' + (' ' + mode if mode else ''), 'SF ')
    body = response.decode('utf8', errors='replace').split('SF ', 1)[1].split(' end', 1)[0]
    row = dict(entry.split('=', 1) for entry in body.split())
    check(row.pop('errors') == '-', 'Paper assertion', body)
    return {key: value if key == 'uuid' else int(value) for key, value in row.items()}


def poll(admin, timeout=8, **fields):
    deadline = time.monotonic()+timeout
    while True:
        row = status(admin)
        if all(row[key] == value for key, value in fields.items()):
            return row
        check(time.monotonic() < deadline, 'frame state', fields, row)
        time.sleep(.15)


def saved(out, expected):
    data = (out / 'world/DIM1/mobs.dat').read_bytes()
    check(data.startswith(b'MCMOB18\n') and data[-7] == expected and data[-6:-4] == b'\0\0'
          and int.from_bytes(data[-4:], 'little') == zlib.crc32(data[:-4]),
          'ship state or CRC', data[:8], data[-7:], expected)


def enter(admin):
    fp.wait_initial_sync(admin)
    start = len(admin.packets)
    command(admin, '/execute in minecraft:the_end run tp @s 120.5 65 106.5', 'Teleported')
    return start


def leave(admin):
    command(admin, '/execute in minecraft:overworld run tp @s 6.5 -59 6.5', 'Teleported')
    poll(admin, seen=0)


def observe(bot, start, row, rotation, mounted=True):
    check(wait_until(lambda: arrow_spawns(bot, start, 73), 8), 'missing frame')
    entries = arrow_spawns(bot, start, 73)
    check(len(entries) == 1 and entries[0] == (
        row['wire'], row['uuid'], (120., 66., 109.), (0., 0., 0.), (0,-128,-128), 2),
        'frame vs Bukkit', entries, row)
    metadata(bot, start, row['wire'], rotation, mounted)


def metadata(bot, start, wire, rotation, mounted):
    stack = b'\1' + fp.vi(862) + b'\0\0' if mounted else b'\0'
    expected = b'\x08\x07' + stack + b'\x09\1' + bytes((rotation,255))
    check(wait_until(lambda: expected in meta(bot, start, wire), 6),
          'displayed item or rotation', expected, meta(bot, start, wire))


def interact(bot, wire, hand):
    bot.send(0x19, fp.vi(wire) + fp.vi(0) + fp.vi(hand) + b'\0')


def hunter(admin, join, rotation, first):
    start = enter(admin)
    row = poll(admin, seen=1, viewers=1, rot=rotation, equipped=1)
    observe(admin, start, row, rotation)
    bot = join(PLAYER)
    fp.wait_initial_sync(bot)
    if first:
        command(admin, f'/gamemode survival {PLAYER}', 'Survival')
    command(admin, f'/execute in minecraft:the_end run tp {PLAYER} 120.5 65 107.5 0 0', 'Teleported')
    poll(admin, seen=1, viewers=2, wings=0, frames=0)
    observe(bot, 0, row, rotation)
    if first:
        attack(bot, row['wire'])
        interact(bot, row['wire'], 0)
        time.sleep(.7)
        poll(admin, hits=0, clicks=0, rot=0, removals=0, equipped=1)
        command(admin, '/setblock 120 66 108 air', 'Changed')
    command(admin, f'/tp {PLAYER} 120.5 65 109.5 0 0', 'Teleported')
    time.sleep(.35)
    return bot, row['wire']


def rotate(admin, join):
    bot, wire = hunter(admin, join, 0, True)
    status(admin, 'cancelInteract')
    interact(bot, wire, 1)
    poll(admin, clicks=1, offhand=1, rotations=0, rot=0)
    status(admin, 'cancelChange')
    interact(bot, wire, 0)
    poll(admin, clicks=2, rotations=1, rot=0)
    status(admin, 'normal')
    for turn in range(1,4):
        start = len(bot.packets)
        interact(bot, wire, turn & 1)
        row = poll(admin, clicks=turn+2, rotations=turn+1, rot=turn)
        metadata(bot, start, wire, turn, True)
        check(not arrow_spawns(bot, start, 73), 'movement respawned the item frame')
    leave(admin)
    print('PASS occluded, cancelled, both hands, three rotations and dimension-scoped tracking', flush=True)
    return row


def take(admin, join):
    bot, wire = hunter(admin, join, 3, False)
    for index, mode in enumerate(('cancelHit', 'zero', 'cancelChange', 'replace'), 1):
        status(admin, mode)
        attack(bot, wire)
        poll(admin, hits=index, removals=max(0,index-2), equipped=1, rot=3, wings=0, droppedWings=0)
    status(admin, 'normal')
    start = len(bot.packets)
    attack(bot, wire)
    row = poll(admin, hits=5, removals=3, equipped=0, rot=0, wings=1, frames=0)
    metadata(bot, start, wire, 0, False)
    check(not removed(bot, start, wire), 'empty frame should remain')
    status(admin, 'cancelBreak')
    attack(bot, wire)
    poll(admin, seen=1, breaks=1, wings=1, frames=0)
    status(admin, 'normal')
    attack(bot, wire)
    broken = poll(admin, seen=0, breaks=2, wings=1, frames=1)
    check(wait_until(lambda: removed(bot, start, wire) and len(collects(bot,start))==2, 6),
          'frame removal or pickup', collects(bot, start))
    check(all(owner == bot.entity_id and count == 1 for _,owner,count in collects(bot,start)),
          'wrong collector', collects(bot,start))
    attack(bot, wire)
    time.sleep(.3)
    poll(admin, seen=0, breaks=2, wings=1, frames=1)
    leave(admin)
    print('PASS saved rotation, damage veto, zero damage, item substitution, wing and frame picked once', flush=True)
    return row, broken


def physics(admin):
    start = enter(admin)
    row = poll(admin, seen=1, viewers=1)
    observe(admin, start, row, 0)
    status(admin, 'cancelBreak')
    command(admin, '/setblock 120 66 110 air', 'Changed')
    check(wait_until(lambda: status(admin)['physics'] > 0, 6), 'missing hanging physics')
    before = status(admin, 'repair')
    check(wait_until(lambda: status(admin)['physics'] > before['physics'], 6), 'no repair callback')
    poll(admin, seen=1, equipped=1, droppedWings=0, droppedFrames=0)
    after = status(admin, 'normal')
    time.sleep(1.3)
    poll(admin, seen=1, physics=after['physics'])
    command(admin, '/setblock 120 66 110 air', 'Changed')
    result = poll(admin, seen=0, droppedWings=1, droppedFrames=1)
    check(removed(admin, start, row['wire']), 'no removal after support broke')
    print('PASS physics veto, callback repaired wall, subsequent destruction yielded both items', flush=True)
    return result


def setup(args):
    out = stage(args, 'city-ship', ADMIN)
    compile_plugin(out, Path(__file__).with_name('city-ship-plugin'), 'CityShipProbe')
    return out


def main():
    args = arguments(__doc__).parse_args()
    out = setup(args)
    results = {}
    with server(out, args, 'first', ADMIN, properties=OPTIONS) as (admin, join):
        results['rotation'] = rotate(admin, join)
    saved(out, 13)
    with server(out, args, 'second', ADMIN, properties=OPTIONS) as (admin, join):
        results['pop'], results['broken'] = take(admin, join)
    saved(out, 3)
    with server(out, args, 'third', ADMIN, properties=OPTIONS) as (admin, join):
        start = enter(admin)
        bot = join(PLAYER)
        fp.wait_initial_sync(bot)
        results['restored'] = poll(admin, seen=0, wings=1, frames=1)
        time.sleep(1.)
        check(not arrow_spawns(admin, start, 73) and not arrow_spawns(bot, 0, 73), 'restocked ship')
        print('PASS broken frame did not respawn, harvested items survived another restart', flush=True)
    saved(out, 3)
    sibling = setup(args)
    with server(sibling, args, 'physics', ADMIN, properties=OPTIONS) as (admin, _):
        results['physics'] = physics(admin)
    saved(sibling, 3)
    (out / 'results.json').write_text(json.dumps(results, indent=2), encoding='utf8')


if __name__ == '__main__':
    main()
