"""Power a beacon across four chunks, check live Paper events, public wire NBT and restart isolation."""
from __future__ import annotations

import json
from pathlib import Path
import struct
import time

from dragon_battle_probe import check
from functional_probe import unpack_block_pos, vi
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from wither_checks import ADMIN, BUILDER, prepare
from worldgen_probe import nbt_decode, read_vi

POS = (0, -55, 0)
LAYERS = ('iron_block', 'gold_block', 'diamond_block', 'emerald_block')
PUBLIC = dict(Levels=4, primary_effect='minecraft:speed', secondary_effect='minecraft:speed')


def state(admin, operation='state', **expected):
    reply = command(admin, '/beacons ' + operation, 'BC ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in reply.split('BC ', 1)[1].split(' end', 1)[0].split())
    expected['errors'] = '-'
    for key, want in expected.items():
        check(row.get(key) == str(want), operation, key, want, row)
    return row


def wait(admin, predicate, seconds=9.):
    deadline = time.monotonic() + seconds
    while True:
        row = state(admin)
        if predicate(row):
            return row
        check(time.monotonic() < deadline, 'timeout', row)
        time.sleep(.1)


def tile(admin, x, y, z, material):
    command(admin, f'/setblock {x} {y} {z} minecraft:{material}', 'Changed the block')


def build(admin):
    for d, material in enumerate(LAYERS, 1):
        y = POS[1]-d
        command(admin, f'/fill {-d} {y} {-d} {d} {y} {d} minecraft:{material}', 'Successfully filled')
    tile(admin, *POS, 'beacon')


def packet_tiles(bot, start=0, *, initial=False):
    found = []
    for pid, data, _ in bot.packets[start:]:
        if not initial:
            if pid != 0x06 or unpack_block_pos(struct.unpack_from('>Q', data)[0]) != POS:
                continue
            kind, off = read_vi(data, 8)
            check(kind == 15, 'beacon block entity ID', kind)
            value, size = nbt_decode(data[off:], network=True)
            check(off + size == len(data), 'trailing data')
            found.append(value)
            continue
        if pid != 0x2C or struct.unpack_from('>ii', data) != (0, 0):
            continue
        count, off = read_vi(data, 8)
        for _ in range(count):
            _, off = read_vi(data, off)
            size, off = read_vi(data, off)
            off += size * 8
        size, off = read_vi(data, off)
        count, off = read_vi(data, off+size)
        for _ in range(count):
            xz, y = struct.unpack_from('>Bh', data, off)
            kind, off = read_vi(data, off+3)
            value, size = nbt_decode(data[off:], network=True)
            off += size
            if (xz >> 4, y, xz & 15) == POS:
                check(kind == 15, 'initial beacon type', kind)
                found.append(value)
    return found


def player_setup(admin, join):
    runner = prepare(admin, join)
    tp(admin, runner, (7.5, -59., .5), ADMIN)
    return runner


def run(args):
    out = stage(args, 'beacon', ADMIN)
    compile_plugin(out, Path(__file__).with_name('beacon-plugin'), 'BeaconProbe')
    report = {}

    def save(label, row):
        report[label] = row
        print('PASS', label, flush=True)

    with server(out, args, 'base', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        runner = player_setup(admin, join)
        state(admin, tier=-1)
        tile(admin, *POS, 'beacon')
        state(admin, 'snapshot', tier=0)
        tile(admin, *POS, 'air')
        tile(admin, *POS, 'beacon')
        save('identical replacement rejects stale update', state(admin, 'stale', tier=0, p='-'))
        tile(admin, *POS, 'air')
        build(admin)
        wait(admin, lambda r: r['tier'] == '4')
        save('four layers', state(admin, on=1, targets=2, range='50.0', inside='true'))
        for d in range(4, 0, -1):
            tile(admin, -d, POS[1]-d, -d, 'air')
            row = wait(admin, lambda r: int(r['tier']) == d-1)
            check(float(row['range']) == 10*d, 'range', row)
            save(f'layer {d} incomplete', row)
        for d in range(1, 5):
            tile(admin, -d, POS[1]-d, -d, 'netherite_block')
        wait(admin, lambda r: r['tier'] == '4')
        tile(admin, 0, 131, 0, 'stone')
        wait(admin, lambda r: r['tier'] == '0')
        tile(admin, 0, 131, 0, 'bedrock')
        wait(admin, lambda r: r['tier'] == '4')
        tile(admin, 0, 130, 0, 'red_stained_glass')
        begin = int(state(admin)['tick'])
        wait(admin, lambda r: int(r['tick']) > begin + 22)
        save('height/opacity/bedrock/glass', state(admin, tier=4, on=3, off=2))
        mark = len(runner.packets)
        save('snapshot and lock', state(admin, 'edit', p='speed.1', s='-', named='Aurora', locked='secret', data='kept'))
        wait(admin, lambda r: packet_tiles(runner, mark))
        check(packet_tiles(runner, mark) == [PUBLIC], 'unsafe live NBT', packet_tiles(runner, mark))
        save('live public NBT', PUBLIC)
        save('live range', state(admin, 'short', range='1.25', inside='false', targets=0))
        state(admin, 'range', range='50.0', inside='true')
        command(admin, '/gamemode spectator '+BUILDER, 'Spectator')
        save('spectator excluded', state(admin, targets=1, inside='false'))
        command(admin, '/gamemode creative '+BUILDER, 'Creative')
        for dim, included in [('the_nether', 'false'), ('overworld', 'true')]:
            start = len(runner.packets)
            command(admin, f'/execute in minecraft:{dim} run tp {BUILDER} 7.5 221 0.5', 'Teleported')
            check(runner.wait_packet(lambda p: p[0] == 0x50, 12, start), dim, 'no respawn')
            check(runner.wait_packet(lambda p: p[0] == 0x46, 12, start), dim, 'no position')
            runner.move(7.5, 221., .5)
            # Respawn and Sync Position precede the destination chunk batch.
            # Barrier on this connection before the other player requests a
            # second transfer. Do not mask a genuinely rejected teleport.
            command(runner, '/list', ADMIN)
            wait(admin, lambda r: r['inside'] == included)
            save('high target '+dim, state(admin, inside=included))
        state(admin, 'high')
        wait(admin, lambda r: r['speed'] == 'speed.1')
        save('upward projection', state(admin, apply=1))
        tp(admin, runner, (7.5, -59., .5), ADMIN)
        command(admin, '/gamemode survival '+BUILDER, 'Survival')
        for case, calls, speed, haste in [('veto', 0, '-', '-'), ('cancel', 1, '-', '-'),
                                         ('strong', 0, 'speed.3', '-'), ('rewrite', 1, '-', 'haste.2'),
                                         ('normal', 1, 'speed.1', '-')]:
            mark = len(runner.packets)
            state(admin, case)
            wait(admin, lambda r: int(r['first']) > 0)
            save(case, state(admin, apply=calls, speed=speed, haste=haste, amp=1, ticks=340))
            if case in ('rewrite', 'normal'):
                code, amp, duration = (2, 2, 400) if case == 'rewrite' else (0, 1, 340)
                prefix = vi(runner.entity_id) + vi(code) + vi(amp)
                packet = runner.wait_packet(lambda p: p[0] == 0x82 and p[1].startswith(prefix), 6, mark)
                check(packet, 'missing client effect', case)
                ticks, off = read_vi(packet[1], len(prefix))
                check(duration-3 <= ticks <= duration and off+1 == len(packet[1]), 'effect duration', case, ticks)
                save('wire '+case, dict(id=code, amplifier=amp, ticks=ticks, flags=packet[1][-1]))
    with server(out, args, 'reload', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        runner = player_setup(admin, join)
        wait(admin, lambda r: packet_tiles(runner, initial=True))
        rows = packet_tiles(runner, initial=True)
        check(all(row == PUBLIC for row in rows), 'unsafe initial NBT', rows)
        save('initial public NBT', rows[0])
        save('restored tile', state(admin, tier=4, p='speed.1', named='Aurora', locked='secret', data='kept'))
        state(admin, 'double', p='speed.0', s='regeneration.0')
        wait(admin, lambda r: int(r['extra']) > 0)
        save('secondary power', state(admin, speed='speed.0', regen='regeneration.0', apply=2, amp=0))
        state(admin, 'obstruct')
        wait(admin, lambda r: int(r['first']) > 0 and r['tier'] == '0')
        save('obstruct inside BeaconEffectEvent', state(admin, speed='-', regen='-', apply=0, extra=0))
        state(admin, 'destroy')
        tile(admin, 0, -52, 0, 'air')
        wait(admin, lambda r: int(r['broken']) > 0)
        save('break inside potion event', state(admin, tier=-1, speed='-', regen='-', apply=1, extra=0))
    with server(out, args, 'absent', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        runner = player_setup(admin, join)
        state(admin, tier=-1)
        check(not packet_tiles(runner, initial=True), 'deleted beacon leaked after restart')
        tile(admin, *POS, 'beacon')
        wait(admin, lambda r: r['tier'] == '4')
        save('deleted/replaced clean', state(admin, named='null', locked='', data='null', p='-', s='-'))
    path = out/'result.json'
    path.write_text(json.dumps(report, indent=2)+'\n', encoding='utf8')
    print('PASS', len(report), 'beacon cases', path, flush=True)


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
