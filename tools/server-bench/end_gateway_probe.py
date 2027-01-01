"""Survival gateway contact, Paper snapshots, pearl travel, cancellation and restart."""
from __future__ import annotations

import json
import math
from pathlib import Path
import struct
import time

from arrow_checks import arrow_spawns, removed
from command_probe import wait_until
from dimension_probe import parse_sync_pos
import dragon_battle_probe as battle
import end_crystal_probe as crystal
from end_gateway_checks import install, paper, check_state, check_persistence
import functional_probe as fp
from paper_probe_host import arguments, command, server
from pearl_checks import cooldowns
from worldgen_probe import leveldat_seed

check = battle.check


def observe(bot, start, source, target, age):
    key = struct.pack('>q', fp.pack_block_pos(*source))
    records = [data[8:] for pid, data, _ in bot.packets[start:] if pid == 6 and data[:8] == key]
    check(records, 'no live gateway update', source, start)
    check(all(b'PublicBukkitValues' not in raw and b'retained' not in raw for raw in records),
          'plugin data was visible to observers', source)
    kind, off = fp.read_vi(records[-1])
    check(kind == 22, 'gateway block entity type', kind)
    crystal.gateway_tag(records[-1][off:], source, target, age=age)
    return len(records)


def pearls(admin, bot, count, *, set_item=False):
    if set_item:
        command(admin, f'/item replace entity {bot.name} weapon.mainhand with ender_pearl {count}', 'Replaced')
    command(admin, f'/execute if items entity {bot.name} weapon.mainhand ender_pearl[count={count}]',
            f'Test passed, count: {count}')


def aim(bot, feet, gateway, seq):
    dx, dy = gateway[0] + .5 - feet[0], gateway[1] + .5 - feet[1] - 1.52
    yaw = -90. if dx > 0 else 90.
    pitch = -math.degrees(math.atan2(dy + .04, abs(dx)))
    bot.send(0x1e, struct.pack('>dddffB', *feet, yaw, pitch, 1))
    time.sleep(.15)
    start = len(bot.packets)
    bot.send(0x40, fp.vi(0) + fp.vi(seq) + struct.pack('>ff', yaw, pitch))
    check(bot.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq, start=start, timeout=6),
          'no pearl acknowledgement', bot.name, seq)
    check(wait_until(lambda: arrow_spawns(bot, start, 44), 4), 'pearl not thrown', bot.name, seq)
    shots = arrow_spawns(bot, start, 44)
    check(len(shots) == 1 and ('minecraft:ender_pearl', 20) in cooldowns(bot, start),
          'duplicate projectile or missing cooldown', shots, cooldowns(bot, start))
    wire = shots[0][0]
    check(wait_until(lambda: removed(bot, start, wire), 5), 'pearl survived contact', shots)
    return start


def hopped(bot, start, source, target, receiving, reverse, *, age, receiving_age):
    battle.transfer(bot, start, battle.END, target)
    expected = struct.pack('>qBB', fp.pack_block_pos(*source), 1, 0) + fp.vi(665)
    events = [data for pid, data, _ in bot.packets[start:] if pid == 7 and data[:8] == expected[:8]]
    check(events == [expected], 'gateway block event', source, events)
    check(observe(bot, start, source, target, age) == 1, 'duplicate gateway update')
    index = next(i for i in range(start, len(bot.packets)) if bot.packets[i][0] == 0x50)
    chunk = battle.chunk_at(bot, index+1, receiving[0], receiving[2])
    crystal.gateway_chunk(chunk, receiving, reverse, age=receiving_age)
    bot.move(*target)


def denied(admin, bot, start, source):
    time.sleep(.35)
    check(not any(pid in (0x46, 0x50, 0x07) for pid, _, _ in bot.packets[start:]),
          'cancelled gateway moved traveller or played success', source)
    return paper(admin, calls=1, dedicated=1, pearls=0, cancelled=1, gateway=source, player=bot.name)


def run(out, args):
    seed = leveldat_seed(out / 'world')
    source, other = battle.gates(seed, 1)
    x, y, z = source
    home = (x + (-3 if x > 0 else 3) + .5, y - 1, z + .5)
    away = (other[0]+3.5, other[1]-2, other[2]+.5)
    target = tuple(map(math.floor, away))
    info = crystal.death_checkpoint(out, args, seed)
    with server(out, args, 'gateway', battle.ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        players = crystal.rejoin(admin, join)
        bot, witness = players
        check(wait_until(lambda: battle.dragons(witness), 7), 'missing dying dragon')
        root, = [row['id'] for row in battle.dragons(witness)]
        crystal.finish_kill(admin, players, root, 0, False)
        battle.goto(admin, bot, home)
        crystal.end_block(admin, source, 'end_gateway')
        mark = len(bot.packets)
        info['snapshot'] = check_state(admin, source, target)
        command(bot, '/list', battle.ADMIN)
        info['updates'] = observe(bot, mark, source, away, 733)
        print('PASS loaded gateway, snapshot and live updates, stale rejection, clear and PDC', flush=True)
        pearls(admin, bot, 5, set_item=True)
        paper(admin, 'cancel')
        start = aim(bot, home, source, 61)
        info['cancel'] = denied(admin, bot, start, source)
        pearls(admin, bot, 4)
        print('PASS cancelled pearl, one Paper gateway event, one consumed item, no movement', flush=True)
        time.sleep(2.15)
        paper(admin, 'allow')
        start = aim(bot, home, source, 62)
        hopped(bot, start, source, away, other, home, age=733, receiving_age=200)
        info['out'] = paper(admin, calls=1, player=bot.name, gateway=source, pearls=0, cancelled=0)
        pearls(admin, bot, 3)
        time.sleep(2.15)
        start = aim(bot, away, other, 63)
        hopped(bot, start, other, home, source, away, age=200, receiving_age=733)
        info['back'] = paper(admin, calls=2, player=bot.name, gateway=other, pearls=0, cancelled=0)
        pearls(admin, bot, 2)
        print('PASS two-way pearl flights, one gateway callback per hit, no regular pearl teleport', flush=True)
    with server(out, args, 'gateway-restart', battle.ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        bot, witness = crystal.rejoin(admin, join)
        check(bot.wait_packet(lambda p: p[0] == 0x2c, start=0, timeout=15), 'no restored chunks')
        chunk = battle.chunk_at(bot, 0, x, z)
        crystal.gateway_chunk(chunk, source, away, age=733)
        check(b'PublicBukkitValues' not in chunk and b'retained' not in chunk,
              'plugin data was visible on login', source)
        info['saved'] = check_persistence(admin, source, target)
        pearls(admin, bot, 2)
        paper(admin, 'cancel')
        start = len(bot.packets)
        bot.move(x+.5, y, z+.5)
        time.sleep(.35)
        info['cancel_walk'] = denied(admin, bot, start, source)
        bot.move(*home)
        time.sleep(2.1)
        dest = (home[0], home[1], home[2]+1)
        paper(admin, f'redirect {dest[0]} {dest[1]} {dest[2]} -31 27')
        mark = len(bot.packets)
        bot.move(x+.5, y, z+.5)
        battle.transfer(bot, mark, battle.END, dest)
        packet = next(body for pid, body, _ in bot.packets[mark:] if pid == 0x46 and parse_sync_pos(body)[1:] == dest)
        _, off = fp.read_vi(packet)
        check(struct.unpack_from('>ff', packet, off+48) == (-31., 27.), 'lost facing', packet.hex())
        bot.move(*dest)
        info['redirect'] = paper(admin, calls=1, player=bot.name, gateway=source, pearls=0, cancelled=0)
        print('PASS restart preserves destination, age, PDC and items; redirected walking preserves facing',
              flush=True)
    return dict(info, seed=seed, source=source, other=other, home=home, away=away, protocol=774)


def main():
    parser = arguments(__doc__)
    parser.add_argument('--deps-cp', type=Path)
    args = parser.parse_args()
    args.events = False
    out = crystal.stage_probe(args, 'gateway')
    print('Gateway workspace', out, flush=True)
    install(out)
    report = run(out, args)
    (out / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print('PASS', out / 'result.json', flush=True)


if __name__ == '__main__':
    main()
