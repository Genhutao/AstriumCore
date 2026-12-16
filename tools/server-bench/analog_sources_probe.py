#!/usr/bin/env python3
"""1.21.11 comparator regression: exercise the native store and actual scheduled ticks.

Use an isolated bridge and a disposable region copy under this worktree's build/.
The default run needs no JVM. Pass --host to also verify real PLAY block updates.
No block-entity edits, direct comparator refreshes or simulated output powers.
"""
from __future__ import annotations

import argparse
import ctypes
import re
import shutil
import tempfile
import time
import uuid
from pathlib import Path

from redstone_round2_probe import Probe, Y


# Expected readings from the 1.21.11 block implementations, not from the bridge.
def sources():
    yield 'cauldron', {}, 0
    yield 'lava_cauldron', {}, 3
    for name in ('water_cauldron', 'powder_snow_cauldron'):
        for level in (1, 2, 3):
            yield name, {'level': level}, level
    for level in range(9):
        yield 'composter', {'level': level}, level
    for bites, signal in enumerate((14, 12, 10, 8, 6, 4, 2)):
        yield 'cake', {'bites': bites}, signal
    for charges, signal in enumerate((0, 3, 7, 11, 15)):
        yield 'respawn_anchor', {'charges': charges}, signal
    bools = ('true', 'false')
    colors = 'white orange magenta light_blue yellow lime pink gray light_gray cyan purple blue brown green red black'
    for name in ['candle_cake'] + [c + '_candle_cake' for c in colors.split()]:
        for lit in bools:
            yield name, {'lit': lit}, 14
    for facing in ('north', 'south', 'west', 'east'):
        for name in ('bee_nest', 'beehive'):
            for level in range(6):
                yield name, {'facing': facing, 'honey_level': level}, level
        for eye in bools:
            yield 'end_portal_frame', {'facing': facing, 'eye': eye}, 15 if eye == 'true' else 0
    for wax in ('', 'waxed_'):
        for age in ('', 'exposed_', 'weathered_', 'oxidized_'):
            prefix = wax + age + 'copper_'
            for powered in bools:
                for lit in bools:
                    yield prefix + 'bulb', {'lit': lit, 'powered': powered}, 15 if lit == 'true' else 0
            for facing in ('north', 'south', 'west', 'east'):
                for wet in bools:
                    for signal, pose in enumerate(('standing', 'sitting', 'running', 'star'), 1):
                        yield prefix + 'golem_statue', {'copper_golem_pose': pose, 'facing': facing,
                                                        'waterlogged': wet}, signal


class Circuit:
    def __init__(self, p: Probe):
        self.p = p
        self.passed = self.failed = 0
        self.stone = p.state_of('stone')
        self.dust = p.state_of('redstone_wire', power=0, north='none', east='none', south='none', west='none')
        self.full = p.state_of('respawn_anchor', charges=4)
        self.cake = p.state_of('cake', bites=0)

    def check(self, label, actual, expected):
        if actual == expected:
            self.passed += 1
        else:
            self.failed += 1
            if self.failed <= 12:
                print(f'[FAIL] {label} tick={self.p.tick - 1}: {actual} != {expected}')

    def lane(self, z, gap=0, mode='compare'):
        # Comparator at (4,z) faces west; output goes east to two dust blocks.
        p = self.p
        for x in range(1, 7):
            p.put(x, Y - 1, z, self.stone)
        for x in range(4 - gap, 4):
            p.put(x, Y, z, self.stone)
        p.put(4, Y, z, p.state_of('comparator', facing='west', mode=mode, powered='false'))
        for x in (5, 6):
            p.put(x, Y, z, self.dust)

    def output(self, z, expected, label):
        p = self.p
        actual = (p.part(4, Y, z, 'powered'), p.part(5, Y, z, 'power'), p.part(6, Y, z, 'power'))
        self.check(label, actual, ('true' if expected else 'false', str(expected), str(max(0, expected - 1))))

    def matrix(self):
        p = self.p
        self.lane(1)
        self.lane(5, gap=1)
        p.step(4)
        last = 0
        states, blocks = set(), set()

        def change(state, expected, label):
            nonlocal last
            # Only mutate the source. Do not prod the conductor or comparator.
            p.put(3, Y, 1, state)
            p.put(2, Y, 5, state)
            p.step()
            self.output(1, last, label + ' direct +1')
            self.output(5, last, label + ' stone +1')
            p.step()
            self.output(1, expected, label + ' direct +2')
            self.output(5, expected, label + ' stone +2')
            last = expected

        for name, props, expected in sources():
            state = p.state_of(name, **props)
            label = p.state_str(state)
            if state in states or label.split('[')[0] != 'minecraft:' + name:
                raise ValueError(f'bad or duplicate registry state: {name} {props}: {label}')
            states.add(state)
            blocks.add(name)
            if last == expected:  # Never let a stale reading satisfy a case.
                change(0 if last else self.full, 0 if last else 15, 'guard')
            change(state, expected, label)
        change(0, 0, 'remove source')
        print(f'[matrix] blocks={len(blocks)} states={len(states)} lanes=direct,stone '
              f'checks={self.passed + self.failed} failed={self.failed}')

    def priority(self):
        p = self.p
        p.put(2, Y, 5, self.cake)
        p.step(3)
        self.output(5, 14, 'source restored')
        for name in ('air', 'glass', 'red_stained_glass', 'tinted_glass', 'oak_leaves', 'glowstone'):
            p.put(3, Y, 5, p.state_of(name))
            p.step(3)
            self.output(5, 0, 'not a conductor: ' + name)
            p.put(3, Y, 5, self.stone)
            p.step(3)
            self.output(5, 14, 'stone restored after ' + name)
        self.lane(-5, gap=2)
        p.put(1, Y, -5, self.full)
        p.step(4)
        self.output(-5, 0, 'no read through two blocks')
        # Strongly power the intervening stone from above. Direct 0 is an override,
        # whereas a reading in the second position must not override ordinary 15.
        lever = p.state_of('lever', face='floor', facing='north', powered='true')
        p.put(3, Y + 1, 5, lever)
        p.put(2, Y, 5, p.state_of('composter', level=4))
        p.step(3)
        self.output(5, 15, 'ordinary 15 wins against second position')
        p.put(3, Y, 5, p.state_of('respawn_anchor', charges=0))
        p.step(3)
        self.output(5, 0, 'direct 0 overrides 15 and hides second position')
        p.put(3, Y, 5, p.state_of('respawn_anchor', charges=2))
        p.step(3)
        self.output(5, 7, 'direct 7 overrides ordinary 15')
        p.put(3, Y + 1, 5, 0)
        p.put(3, Y, 5, self.stone)
        p.put(2, Y, 5, 0)
        p.put(3, Y, 1, self.full)
        p.put(2, Y, 1, self.dust)
        p.step(4)
        self.check('analog is not ordinary power', p.part(2, Y, 1, 'power'), '0')
        p.put(3, Y, 1, 0)
        p.step(3)
        # Mimic host ticks with an empty queue: the pump runs, updates_tick does not.
        p.tick += 50
        p.lib.mc_redstone_tick_pump(p.tick)
        p.tick += 1
        p.put(2, Y, 5, self.full)
        p.put(3, Y, 1, self.full)
        p.step()
        self.output(1, 0, 'idle gap direct +1')
        self.output(5, 0, 'idle gap stone +1')
        p.step()
        self.output(1, 15, 'idle gap direct +2')
        self.output(5, 15, 'idle gap stone +2')
        p.put(2, Y, 5, p.state_of('respawn_anchor', charges=1))
        p.put(2, Y, 5, self.cake)
        p.step()
        self.output(5, 15, 'same tick edits +1')
        p.step()
        self.output(5, 14, 'same tick edits use final state')

    def side(self):
        p = self.p
        self.lane(12, gap=1, mode='subtract')
        for z in (10, 11):
            p.put(4, Y - 1, z, self.stone)
        p.put(4, Y, 11, p.state_of('comparator', facing='north', mode='compare', powered='false'))
        p.put(4, Y, 10, p.state_of('composter', level=4))
        p.step(4)
        for level, expected in ((8, 4), (5, 1), (4, 0), (2, 0), (8, 4)):
            p.put(2, Y, 12, p.state_of('composter', level=level))
            p.step(2)
            self.output(12, expected, f'subtract {level} - 4')
        p.put(4, Y, 10, p.state_of('composter', level=2))
        p.step(3)
        self.output(12, 4, 'cascade +3')
        p.step()
        self.output(12, 6, 'cascade +4, side remains powered')
        new_state = ctypes.c_uint32()
        self.check('toggle consumed', p.lib.mc_redstone_interact(p.store, 4, Y, 12, ctypes.byref(new_state)), 1)
        p.put(4, Y, 12, new_state.value)
        p.step()
        self.check('mode', p.part(4, Y, 12, 'mode'), 'compare')
        self.output(12, 8, 'compare mode immediate refresh')
        for level, expected in ((2, 2), (1, 0), (3, 3)):
            p.put(2, Y, 12, p.state_of('composter', level=level))
            p.step(2)
            self.output(12, expected, f'compare {level} against 2')


def play_probe(p: Probe, host: Path, region: Path, build: Path, classes_dir: Path | None):
    from container_round2_probe import ROOT, connect, free_port, offline_uuid, start_host
    from redstone_probe import setblock, updates_since

    out = Path(tempfile.mkdtemp(prefix='analog-play-', dir=build))
    world = out / 'world'
    shutil.copytree(region, world / 'region')
    for name in ('level.dat', 'data'):
        src = region.parent / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.is_file():
            shutil.copy2(src, world / name)
    ops = out / 'ops.json'
    ops.write_text('[{"uuid":"%s","name":"ProbeA","level":4,"bypassesPlayerLimit":false}]'
                   % uuid.UUID(bytes=offline_uuid('ProbeA')), encoding='utf8')
    port, seconds = free_port(), 18
    classes = str(classes_dir.resolve()) if classes_dir else f'{ROOT}/java/rt/build/classes;{ROOT}/java/demo/build/classes'
    print(f'[play] disposable world and log: {out}', flush=True)
    proc = start_host(host.resolve(), out, world, port, seconds, ops, classes)
    bot = None
    try:
        bot = connect(port, {'checks': {}})

        def place(x, y, z, spec):
            ok, reply = setblock(bot, x, y, z, spec)
            if not ok:
                raise AssertionError((x, y, z, spec, reply))

        for x in range(2, 7):
            place(x, Y - 1, 2, 'stone')
        place(3, Y, 2, 'stone')
        place(4, Y, 2, 'comparator[facing=west,mode=compare,powered=false]')
        for x in (5, 6):
            place(x, Y, 2, 'redstone_wire[power=0,east=none,north=none,south=none,west=none]')
        # Capture only downstream changes, never count /setblock's own acknowledgement.
        cases = [('water_cauldron[level=1]', 1), ('powder_snow_cauldron[level=2]', 2),
                 ('lava_cauldron', 3), ('cauldron', 0), ('composter[level=8]', 8),
                 ('cake[bites=0]', 14), ('cake[bites=5]', 4), ('respawn_anchor[charges=2]', 7),
                 ('respawn_anchor[charges=4]', 15), ('air', 0)]
        for spec, expected in cases:
            start = len(bot.packets)
            place(2, Y, 2, spec)
            deadline = time.monotonic() + 2.0
            target = {5: expected, 6: max(0, expected - 1)} if expected != 1 else {5: 1}
            while True:
                wires = {}
                for x, y, z, s in updates_since(bot, start):
                    if (y, z) == (Y, 2) and x in target:
                        match = re.search(r'\bpower=(\d+)', p.state_str(s))
                        wires[x] = int(match[1]) if match else -1
                if wires == target:
                    break
                if time.monotonic() >= deadline:
                    raise AssertionError((spec, target, wires))
                time.sleep(0.03)
            print(f'[play] {spec} -> downstream wire powers by x: {wires}', flush=True)
    except BaseException:
        if proc.poll() is None:
            proc.terminate()
        raise
    finally:
        if bot:
            bot.close()
        proc.wait(timeout=seconds + 15)
    if proc.returncode:
        raise RuntimeError(f'host exit={proc.returncode}')
    print(f'[play] passed={len(cases)} host_exit={proc.returncode}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dll', required=True, type=Path)
    parser.add_argument('--host', type=Path, help='also run the loopback protocol smoke test')
    parser.add_argument('--classes', type=Path, help='isolated copy of compiled Java runtime classes')
    parser.add_argument('--region', required=True, type=Path)
    args = parser.parse_args()
    build = (Path(__file__).resolve().parents[2] / 'build').resolve()
    if not args.region.resolve().is_relative_to(build):
        parser.error('use a disposable region copy inside the worktree build/ directory')
    p = Probe(args.dll.resolve(), args.region.resolve())
    try:
        c = Circuit(p)
        c.matrix()
        c.priority()
        c.side()
        print(f'[analog] passed={c.passed} failed={c.failed} comparator_writes={p.stats().comparator_writes} '
              f'wire_writes={p.stats().wire_writes}')
        if args.host:
            play_probe(p, args.host, args.region.resolve(), build, args.classes)
        return int(c.failed != 0)
    finally:
        p.close()


if __name__ == '__main__':
    raise SystemExit(main())
