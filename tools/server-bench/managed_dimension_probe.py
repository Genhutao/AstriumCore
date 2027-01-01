"""Check PLAY block actions in DIM-1/DIM1, with a simultaneous overworld observer."""
from __future__ import annotations

import json
import re
import struct
import time
import uuid
from pathlib import Path

import functional_probe as fp
from command_probe import decode_block_updates, texts_since
from dimension_probe import parse_respawn
from enchanting_probe import click_raw
from grindstone_probe import content, EMPTY
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN = 'DimBuilder'
WATCHER = 'RootWitness'
NEAR = 'NearWitness'
FAR = 'FarWitness'
ROOT = 'world'
WORLDS = ('world_nether', 'world_the_end')
COLUMNS = (2, 6)
TARGETS = {(x, 221, 2) for x in COLUMNS}
TIMEOUT = 15


def check(value, *context):
    if not value:
        raise AssertionError(context)
    return value


def travel(bot, dim, x=4.5):
    start = len(bot.packets)
    name = 'minecraft:' + ('the_nether' if dim == 1 else 'the_end')
    command(bot, f'/execute in {name} run tp @s {x} 221 4.5', 'Teleported')
    packet = check(bot.wait_packet(lambda p: p[0] == 0x50, TIMEOUT, start), 'no respawn', name)
    check(parse_respawn(packet[1]) == (3 if dim == 1 else 2, name),
          'wrong respawn', name, parse_respawn(packet[1]))
    check(bot.wait_packet(lambda p: p[0] == 0x46, TIMEOUT, start), 'no position', name)
    check(bot.wait_packet(lambda p: p[0] == 0x2c and p[1][:8] == struct.pack('>ii', int(x // 16), 0), TIMEOUT, start),
          'missing target chunk', name)
    command(bot, '/execute if dimension ' + name, 'Test passed')
    bot.move(x, 221, 4.5)


def updates(bot, start):
    records = decode_block_updates(bot.packets, start)
    return {pos: state for pos, state in records.items() if pos in TARGETS}


def report(bot, expected):
    # Cancellation of an ordinary block first reverts the world and then
    # refunds the hand via the host sweep. Wait for both sides of the result.
    deadline = time.monotonic() + TIMEOUT
    while True:
        start = len(bot.packets)
        body = command(bot, '/mdprobe report', 'MD report')
        if fp.body_has(body, expected):
            return
        check(time.monotonic() < deadline, 'report', expected, texts_since(bot, start))
        time.sleep(.1)


def action(bot, world, sequence, x, item, decision, placing, after, amount):
    command(bot, f'/mdprobe arm {x} {item} {decision}', f'MD arm {world} {decision}')
    start = len(bot.packets)
    pos = (x, 221, 2)
    if placing:
        bot.use_item_on(x, 220, 2, 1, sequence)
    else:
        bot.player_action(0, *pos, 1, sequence)
        # Chest and dirt with no harvesting tool take 75 and 15 ticks.
        time.sleep(3.85 if item == 'CHEST' else .85)
        bot.player_action(2, *pos, 1, sequence + 1)
    deadline = time.monotonic() + TIMEOUT
    while True:
        value = updates(bot, start).get(pos)
        if value is not None and ((value == 0) == (after == 'AIR')):
            break
        check(time.monotonic() < deadline, 'no authoritative update', world, sequence, pos,
              item, decision, after, updates(bot, start), bot.error)
        time.sleep(.025)
    counts = '1/0/0' if decision == 'interact' else '1/1/0' if placing else '1/0/1'
    report(bot, f'MD report {world} {counts} {after} {item}x{amount}')
    print('PASS', world, sequence, 'place' if placing else 'break', item, decision, after, amount, flush=True)
    return sequence + (1 if placing else 2)


def chest(bot, sequence, quantity, deposit):
    def sync(start):
        response = check(bot.wait_packet(
            lambda p: p[0] == 0x12 and fp.read_vi(p[1])[0] == window, TIMEOUT, start),
            'chest content', sequence, window)
        _, state, slots, cursor = content(response[1])
        check(len(slots) == 63 and cursor == EMPTY, 'chest shape', len(slots), cursor)
        return state, slots

    start = len(bot.packets)
    opened = start
    bot.use_item_on(2, 221, 2, 1, sequence)
    packet = check(bot.wait_packet(lambda p: p[0] == 0x39, TIMEOUT, start), 'no chest', sequence)
    window, off = fp.read_vi(packet[1])
    check(fp.read_vi(packet[1], off)[0] == 2, 'single chest window type')
    state, slots = sync(start)
    expected = (quantity, fp.item_id('CHEST'), {})
    if deposit:
        check(slots[:27] == [EMPTY] * 27 and slots[54] == expected, 'initial contents', slots[:3], slots[54])
        start = len(bot.packets)
        click_raw(bot, window, state, 54, 0, 1)
        state, slots = sync(start)
        check(slots[54] == EMPTY, 'hand after transfer', slots[54])
    check(slots[:27] == [expected] + [EMPTY] * 26, 'chest after transfer/restart', slots[:27])
    bot.container_close(window)
    command(bot, '/list', ADMIN)
    check(chest_sounds(bot, opened) == [330, 328], 'actor chest sounds', chest_sounds(bot, opened))
    print('PASS chest', 'deposit' if deposit else 'reload', quantity, flush=True)


def chest_sounds(bot, start):
    return [fp.read_vi(body)[0] for pid, body, _ in bot.packets[start:]
            if pid == 0x73 and fp.read_vi(body)[0] in (330, 328)]


def verify_observer(bot, start, nearby=False, restart=False):
    command(bot, '/list', ADMIN)
    leaked = updates(bot, start)
    damage = []
    for pid, body, _ in bot.packets[start:]:
        if pid != 0x05:
            continue
        _, off = fp.read_vi(body)
        pos = fp.unpack_block_pos(struct.unpack_from('>q', body, off)[0])
        if pos in TARGETS:
            damage.append(pos)
    sounds = chest_sounds(bot, start)
    if nearby:
        check(sounds == [330, 328], 'nearby chest sounds', sounds)
        if not restart:
            check(set(damage) == TARGETS and set(leaked) == TARGETS,
                  'nearby observer missing updates', damage, leaked)
    else:
        check(not leaked and not damage and not sounds,
              'out-of-scope observer', leaked, damage, sounds)
    print('PASS observer', 'near' if nearby else 'remote',
          len(leaked), 'blocks', len(damage), 'damage', sounds, 'sounds', flush=True)


def phase(args, out, restart):
    label = 'restart' if restart else 'initial'
    options = {} if restart else {'MCCHAJIAN_TEST_MANAGED_COMMIT_FALSE_ONCE': '1'}
    with server(out, args, label, ADMIN, **options) as (bot, join):
        fp.wait_initial_sync(bot)
        watcher = join(WATCHER)
        fp.wait_initial_sync(watcher)
        nearby = join(NEAR)
        fp.wait_initial_sync(nearby)
        distant = join(FAR)
        fp.wait_initial_sync(distant)
        if not restart:
            for x in COLUMNS:
                command(bot, f'/setblock {x} 221 2 diamond_block', 'Changed the block')
            command(bot, '/gamemode survival', 'Survival')
        command(bot, '/list', WATCHER)
        # The sentinel updates are allowed; fence them before watching DIM-1 and DIM1.
        if not restart:
            deadline = time.monotonic() + TIMEOUT
            while len(updates(watcher, 0)) < 2:
                check(time.monotonic() < deadline, 'observer did not see primary markers')
                time.sleep(.025)
        start = len(watcher.packets)
        seq = 1
        for dim, world in enumerate(WORLDS, 1):
            travel(bot, dim)
            travel(nearby, dim, 5.5)
            travel(distant, dim, 644.5)
            near_start = len(nearby.packets)
            far_start = len(distant.packets)
            if not restart:
                command(bot, '/fill 1 220 1 7 220 5 stone', 'block')
                for x, item in zip(COLUMNS, ('CHEST', 'DIRT')):
                    command(bot, '/mdprobe disarm', 'MD disarmed')
                    command(bot, '/mdprobe hand ' + item, 'MD hand ' + item)
                    bot.send(0x34, struct.pack('>h', 0))
                    seq = action(bot, world, seq, x, item, 'interact', True, 'AIR', 8)
                    seq = action(bot, world, seq, x, item, 'cancel', True, 'AIR', 8)
                    seq = action(bot, world, seq, x, item, 'ok', True, item, 7)
                    seq = action(bot, world, seq, x, item, 'cancel', False, item, 7)
                    seq = action(bot, world, seq, x, item, 'suppress', False, 'AIR', 7)
                    seq = action(bot, world, seq, x, item, 'ok', True, item, 6)
                    command(bot, '/mdprobe disarm', 'MD disarmed')
            for x, item in zip(COLUMNS, ('CHEST', 'DIRT')):
                command(bot, f'/mdprobe state {ROOT} {x}', 'MD state world DIAMOND_BLOCK')
                command(bot, f'/mdprobe state {world} {x}', 'MD state ' + world + ' ' + item)
            if not restart:
                command(bot, f'/mdprobe hand CHEST {8 if dim == 1 else 4}', 'MD hand CHEST')
            chest(bot, seq, 8 if dim == 1 else 4, not restart)
            seq += 1
            verify_observer(nearby, near_start, True, restart)
            verify_observer(distant, far_start)
        verify_observer(watcher, start)
    log = (out / (label + '.log')).read_text(encoding='utf8', errors='replace')
    if not restart:
        check(log.count('simulated commit failure once') == 1 and
              log.count('managed placement commit deferred') == 1, 'managed retry did not run')
        totals = re.findall(r'break packets=(\d+) applied=(\d+) rejected=(\d+) \| '
                            r'place packets=(\d+) applied=(\d+) rejected=(\d+)', log)
        check(any(row[1:3] == ('6', '2') and row[4:] == ('12', '4') for row in totals),
              'managed counters', totals)


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'managed-dimension', ADMIN)
    compile_plugin(out, Path(__file__).parent / 'managed-dimension-plugin', 'ManagedDimensionProbe')
    ops = json.loads((out / 'ops.json').read_text())
    for name in (NEAR, FAR):
        ops.append(dict(ops[0], name=name, uuid=str(uuid.UUID(bytes=fp.offline_uuid(name)))))
    (out / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
    phase(args, out, False)
    phase(args, out, True)
    (out / 'result.json').write_text(json.dumps({'pass': True, 'worlds': WORLDS, 'actions': 24,
                                                'sessions': 8, 'restart': True}, indent=2) + '\n')
    print('PASS', out / 'result.json')


if __name__ == '__main__':
    main()
