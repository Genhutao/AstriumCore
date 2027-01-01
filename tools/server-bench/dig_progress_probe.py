#!/usr/bin/env python3
"""Observe actual protocol 774 crack animations and duration diagnostics across four clients."""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import struct

from command_probe import Probe, fp, pids_since, wait_until
from isolated_command_probe import boot, prepare_world


TARGET = (21, 221, 20)
OTHER = (21, 221, 21)


def progress(bot, start):
    events = []
    for pid, body, _ in bot.packets[start:]:
        if pid == 0x05:
            entity, offset = fp.read_vi(body)
            packed, stage = struct.unpack('>qb', body[offset:])
            events.append((entity, tuple(fp.unpack_block_pos(packed)), stage))
    return events


def trial(p, expect, a):
    players = [a]
    sequence = 800
    try:
        for index, name in enumerate(('ProbeB', 'ProbeC', 'ProbeD'), 2):
            bot = p.run_bot(name, index, timeout=60, deadline_s=120)
            players.append(bot)
            fp.wait_initial_sync(bot, timeout=90.0)
        a, b, c, d = players
        p.check('players.unique', len({bot.entity_id for bot in players}) == 4)

        def begin():
            return {bot: len(bot.packets) for bot in players}

        def move(bot, who, x, y, z, dimension='overworld', *, travel=False):
            start = len(bot.packets)
            tag = who + '.' + dimension + ('.travel' if travel else '')
            expect('move.' + tag, f'/execute in {dimension} run tp {who} {x} {y} {z}',
                   f'Teleported 1 player(s) to minecraft:{dimension} at {float(x)}, {float(y)}, {float(z)}')
            wanted = {0x46, 0x50, 0x2c} if travel else {0x46}
            p.check('moved.' + tag,
                    wait_until(lambda: wanted.issubset(pids_since(bot, start)), 12.0))
            bot.move(x, y, z)

        def paired(label, viewer, actor, start=0):
            # The actor's ADD_ENTITY is published after the viewer's new chunks and respawn.
            # A viewer cannot see this actor's crack packets until the pair actually exists.
            paired_now = wait_until(lambda: any(
                pid == 0x01 and fp.read_vi(data)[0] == actor.entity_id
                for pid, data, _ in viewer.packets[start:]), 12.0)
            p.check('tracked.' + label, paired_now, (viewer.entity_id, actor.entity_id))

        def send(bot, kind, where=TARGET):
            nonlocal sequence
            start = len(bot.packets)
            sequence += 1
            bot.player_action(kind, *where, 1, sequence)
            if not wait_until(lambda: any(pid == 0x04 and fp.read_vi(data)[0] == sequence
                                          for pid, data, _ in bot.packets[start:]), 5.0):
                raise RuntimeError(f'Missing ack for {kind} at {where}, sequence {sequence}')
            p.check('ack.' + str(sequence), True)

        def check(label, receiver, start, expected):
            found = wait_until(lambda: all(event in progress(receiver, start[receiver]) for event in expected), 4.0)
            p.check(label, found, progress(receiver, start[receiver]))

        def quiet(label, receiver, start):
            events = progress(receiver, start[receiver])
            p.check(label, not events, events)

        def state(label, pos, block):
            expect(label, '/setblock ' + ' '.join(map(str, pos)) + ' ' + block, 'Changed the block')

        def diagnostics():
            data = (p.out / 'dig.log').read_text(encoding='utf8', errors='replace')
            return [(int(t), int(ms)) for t, ms in re.findall(
                r'pos=\(21,221,20\) stage=0[^\r\n]*dig START; expected_ticks=(-?\d+) total_ms=(\d+)', data)]

        def timing(label, ticks, watch_stage=False):
            offset = len(diagnostics())
            start = begin()
            send(a, 0)
            check(label + '.visible', b, start, [(a.entity_id, TARGET, 0)])
            if watch_stage:
                wait_until(lambda: any(e == a.entity_id and 0 < value < 10
                                       for e, _, value in progress(b, start[b])), 3.0)
            send(a, 1)
            check(label + '.reset', b, start, [(a.entity_id, TARGET, -1)])
            values = [value for e, pos, value in progress(b, start[b]) if e == a.entity_id and pos == TARGET]
            p.check(label + '.order', len(values) >= (3 if watch_stage else 2) and values[0] == 0
                    and values[-1] == -1 and all(0 <= n <= 9 for n in values[:-1])
                    and values[:-1] == sorted(set(values[:-1])), values)
            quiet(label + '.private', a, start)
            quiet(label + '.range', d, start)
            wait_until(lambda: len(diagnostics()) > offset, 3.0)
            recorded = diagnostics()[offset:]
            p.check(label + '.ticks', recorded == [(ticks, ticks * 50)], recorded)

        for who in ('ProbeA', 'ProbeB', 'ProbeC'):
            expect('survival.' + who, '/gamemode survival ' + who, 'Survival')
            expect('clear.' + who, '/clear ' + who, 'Cleared the inventory of ' + who)
        for bot, who, x, z in ((a, 'ProbeA', 18.5, 20.5), (b, 'ProbeB', 19.5, 19.5),
                               (c, 'ProbeC', 20.5, 18.5), (d, 'ProbeD', 55.5, 20.5)):
            move(bot, who, x, 221, z)
        state('stone', TARGET, 'stone')
        state('spare', OTHER, 'oak_log')
        state('unbreakable', (21, 221, 19), 'bedrock')
        state('out_of_reach', (39, 221, 20), 'stone')

        paired('observer.first', c, a)
        paired('observer.second', c, b)
        paired('second.first', b, a)
        paired('first.second', a, b)

        # Two actors share one target and keep independent animation identifiers.
        start = begin()
        send(a, 0)
        check('together.first', c, start, [(a.entity_id, TARGET, 0)])
        send(b, 0)
        check('together.both', c, start, [(a.entity_id, TARGET, 0), (b.entity_id, TARGET, 0)])
        # Both actors are empty-handed. Wait for the second actor's
        # actual stone-mining animation instead of finishing at stage zero.
        p.check('together.ready', wait_until(lambda: (b.entity_id, TARGET, 9) in
                progress(c, start[c]), 12), progress(c, start[c]))
        send(b, 2)
        check('together.reset', c, start, [(a.entity_id, TARGET, -1), (b.entity_id, TARGET, -1)])
        for observer, name in ((a, 'a'), (b, 'b')):
            own = progress(observer, start[observer])
            p.check('together.no_self.' + name, all(entry[0] != observer.entity_id for entry in own), own)
        quiet('together.range', d, start)
        expect('together.finished', '/execute if block 21 221 20 air', 'Test passed')
        state('replacement', TARGET, 'stone')

        start = begin()
        send(a, 0)
        send(a, 0, OTHER)
        # The abort position is deliberately different: the tracked target must be cleared.
        send(a, 1, TARGET)
        check('switch.targets', b, start, [(a.entity_id, TARGET, 0), (a.entity_id, TARGET, -1),
                                           (a.entity_id, OTHER, 0), (a.entity_id, OTHER, -1)])
        start = begin()
        for pos in ((20, 221, 20), (21, 221, 19), (39, 221, 20), (21, 320, 20)):
            send(a, 0, pos)
            send(a, 1, pos)
        expect('rejected.barrier', '/execute if block 21 221 19 bedrock', 'Test passed')
        quiet('rejected.no_cracks', b, start)
        quiet('rejected.no_remote', d, start)

        timing('hand', 150)
        expect('pick', '/item replace entity ProbeA mainhand with diamond_pickaxe', 'Replaced mainhand')
        timing('pick', 6, watch_stage=True)
        expect('efficiency', '/enchant ProbeA efficiency 2', 'Applied enchantment')
        timing('efficiency', 4)
        a.send(0x1d, struct.pack('>dddB', 18.5, 221.25, 20.5, 0))
        timing('airborne', 18)
        a.move(18.5, 221, 20.5)
        state('water', (18, 222, 20), 'water')
        timing('underwater', 18)
        expect('scale', '/attribute ProbeA minecraft:scale base set 2', 'set to 2')
        timing('scaled', 4)
        expect('restore_scale', '/attribute ProbeA minecraft:scale base set 1', 'set to 1')
        state('dry', (18, 222, 20), 'air')
        expect('haste', '/effect give ProbeA haste 60 1', 'Applied effect haste')
        timing('haste', 3)
        expect('clear_haste', '/effect clear ProbeA haste', 'effect')

        # The same coordinates in a different store must use obsidian hardness.
        move(a, 'ProbeA', 18.5, 221, 20.5, 'the_nether', travel=True)
        nether_entry = len(b.packets)
        move(b, 'ProbeB', 19.5, 221, 19.5, 'the_nether', travel=True)
        paired('nether', b, a, nether_entry)
        state('nether.obsidian', TARGET, 'obsidian')
        expect('other.store', '/execute in overworld if block 21 221 20 stone', 'Test passed')
        start = begin()
        timing('nether', 116)
        quiet('nether.isolated', c, start)
        start = begin()
        send(a, 0)
        check('travel.start', b, start, [(a.entity_id, TARGET, 0)])
        overworld_entry = len(a.packets)
        move(a, 'ProbeA', 18.5, 221, 20.5, 'overworld', travel=True)
        paired('return', a, c, overworld_entry)
        check('travel.cleared', b, start, [(a.entity_id, TARGET, -1)])

        start = begin()
        send(c, 0)
        check('leave.start', a, start, [(c.entity_id, TARGET, 0)])
        former = c.entity_id
        c.close()
        check('leave.cleared', a, start, [(former, TARGET, -1)])
        expect('creative', '/gamemode creative ProbeA', 'Creative')
        second_return = len(b.packets)
        move(b, 'ProbeB', 19.5, 221, 19.5, 'overworld', travel=True)
        paired('creative', b, a, second_return)
        start = begin()
        send(a, 0)
        expect('creative.instant', '/execute if block 21 221 20 air', 'Test passed')
        quiet('creative.no_crack', b, start)
    finally:
        for bot in players[1:]:
            bot.close()


def main():
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--world-dir', type=Path, required=True)
    parser.add_argument('--classes', default=os.pathsep.join(
        str(root / 'java' / part / 'build' / 'classes') for part in ('rt', 'demo')))
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    out = args.out.resolve()
    if out.exists() and any(out.iterdir()):
        parser.error('Provide an empty --out directory')
    out.mkdir(exist_ok=True, parents=True)
    args.plugins = False
    p = Probe(out, 0)
    try:
        world = prepare_world(out, args.world_dir.resolve())
        boot(p, args, world, 'dig', lambda expect, bot: trial(p, expect, bot), with_bot=True)
    except Exception as exc:
        import traceback
        traceback.print_exc()
        p.check('completed', False, repr(exc))
    p.result.update({'checks_count': len(p.result['checks']), 'failed': p.failed, 'pass': not p.failed})
    (out / 'result.json').write_text(json.dumps(p.result, ensure_ascii=False, indent=2), encoding='utf8')
    print(json.dumps({'pass': not p.failed, 'checks': len(p.result['checks']), 'failed': p.failed}))
    return int(bool(p.failed))


if __name__ == '__main__':
    raise SystemExit(main())
