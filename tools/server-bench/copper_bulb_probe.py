"""1.21.11 copper bulb checks against a real bridge, optionally a loopback PLAY host."""
from __future__ import annotations

import argparse
import ctypes as C
import shutil
import struct
import tempfile
import time
import uuid
from pathlib import Path

from functional_probe import read_vi
from redstone_round2_probe import Probe, Y

BULBS = {wax + age + 'copper_bulb': light
         for wax in ('', 'waxed_')
         for age, light in (('', 15), ('exposed_', 12), ('weathered_', 8), ('oxidized_', 4))}
BULB = (5, Y, 6)
LEVER = (4, Y, 6)
WIRE = (7, Y, 6)


class Updates(C.Structure):
    _fields_ = [(k, C.c_uint64) for k in ('notified', 'applied', 'scheduled', 'dropped')] + [('pending', C.c_uint32)]


def bulb_state(p, name, lit, powered):
    return p.state_of(name, lit=str(lit).lower(), powered=str(powered).lower())


def native(p):
    lib = p.lib
    lib.mc_world_updates_stats.argtypes = [C.POINTER(Updates)]
    lib.mc_world_updates_stats.restype = None
    lib.mc_light_state_changes.argtypes = [C.c_uint32, C.c_uint32]
    lib.mc_light_domain_create.argtypes = []
    lib.mc_light_domain_create.restype = C.c_void_p
    lib.mc_light_domain_destroy.argtypes = [C.c_void_p]
    lib.mc_light_domain_destroy.restype = None
    lib.mc_light_domain_build.argtypes = [C.c_void_p, C.c_void_p, C.c_int, C.c_int]
    lib.mc_light_domain_get.argtypes = [C.c_void_p, C.c_int, C.c_int, C.c_int,
                                        C.POINTER(C.c_int), C.POINTER(C.c_int)]
    passed = failed = 0

    def check(label, actual, expected):
        nonlocal passed, failed
        if actual == expected:
            passed += 1
        else:
            failed += 1
            if failed <= 15:
                print(f'[FAIL] t={p.tick - 1} {label}: actual={actual} expected={expected}')

    def stats():
        s = Updates()
        lib.mc_world_updates_stats(C.byref(s))
        return s.notified, s.applied, s.scheduled, s.dropped, s.pending

    def light_pair():
        # Real full BFS on the committed store, independent of the incremental packet path.
        dom = lib.mc_light_domain_create()
        if not dom:
            raise RuntimeError('no light domain')
        try:
            if lib.mc_light_domain_build(dom, p.store, 0, 0) != 0:
                raise RuntimeError('light domain build failed')
            result = []
            for z in (6, 5):
                level = C.c_int()
                if lib.mc_light_domain_get(dom, 5, Y, z, None, C.byref(level)) != 0:
                    raise RuntimeError('light query failed')
                result.append(level.value)
            return tuple(result)
        finally:
            lib.mc_light_domain_destroy(dom)

    def lever_edge():
        state = C.c_uint32()
        if lib.mc_redstone_interact(p.store, *LEVER, C.byref(state)) != 1:
            raise RuntimeError('lever interaction not consumed')
        p.put(*LEVER, state.value)

    def expect_output(label, power):
        # East: direct comparator. South: another comparator reading through one stone.
        actual = (p.part(6, Y, 6, 'powered'), p.part(*WIRE, 'power'),
                  p.part(5, Y, 8, 'powered'), p.part(5, Y, 9, 'power'))
        check(label, actual, (str(bool(power)).lower(), str(power)) * 2)

    def writes(start, pos=BULB):
        return [new for x, y, z, old, new in p.changes[start:] if (x, y, z) == pos]

    stone, source = p.state_of('stone'), p.state_of('redstone_block')
    dust = p.state_of('redstone_wire', power=0, east='none', west='none', north='none', south='none')
    for x, z in ((4, 6), (6, 6), (7, 6), (5, 8), (5, 9)):
        p.put(x, Y - 1, z, stone)
    p.put(*LEVER, p.state_of('lever', face='floor', facing='north', powered='false'))
    p.put(6, Y, 6, p.state_of('comparator', facing='west', mode='compare', powered='false'))
    p.put(5, Y, 7, stone)
    p.put(5, Y, 8, p.state_of('comparator', facing='north', mode='compare', powered='false'))
    p.put(*WIRE, dust)
    p.put(5, Y, 9, dust)
    p.step(5)
    for name, emission in BULBS.items():
        before = failed
        off, on, held, dark = [bulb_state(p, name, *pair) for pair in
                               ((False, False), (True, True), (True, False), (False, True))]
        check(name + ' registry', len({off, on, held, dark}), 4)
        check(name + ' default state', lib.mc_reg_block_default_state(p.find(name)), off)
        check(name + ' optical profile changes', tuple(lib.mc_light_state_changes(a, b) for a, b in
              ((off, on), (on, held), (held, dark), (dark, off))), (1, 0, 1, 0))
        p.put(*BULB, off)
        p.step(4)
        expect_output(name + ' initial', 0)
        light = []
        for edge, target, prev, output, intensity in (('rise', on, 0, 15, emission),
                                                       ('fall', held, 15, 15, emission),
                                                       ('rise2', dark, 15, 0, 0),
                                                       ('fall2', off, 0, 0, 0)):
            label = name + ' ' + edge
            start = len(p.changes)
            lever_edge()
            p.step()
            check(label + ' immediate single write', writes(start), [target])
            check(label + ' state', p.get(*BULB), target)
            expect_output(label + ' T', prev)
            pair = light_pair()
            light.append(pair)
            check(label + ' block light (bulb, air)', pair, (intensity, max(0, intensity - 1)))
            # A contact bounce in the notifier is not another edge in the world.
            for _ in range(6):
                st = p.get(*LEVER)
                lib.mc_world_updates_notify(*LEVER, st, st)
            p.step()
            expect_output(label + ' T+1', prev)
            p.step()
            expect_output(label + ' T+2', output)
            p.step(3)
            check(label + ' no duplicate toggle', writes(start), [target])
            check(label + ' idle queue', stats()[-2:], (0, 0))
        print(f'[native] {name} block_light={light} failed={failed - before}')

    # No position list or periodic timer. Set up a pre-powered fixture before placing the bulb.
    pos, west, top = (9, Y, 11), (8, Y, 11), (9, Y + 1, 11)
    p.put(*west, source)
    p.step(3)
    for name in BULBS:
        p.put(*pos, bulb_state(p, name, False, False))
        p.step()
        check('onPlace ' + name, p.get(*pos), bulb_state(p, name, True, True))
    name = 'waxed_oxidized_copper_bulb'
    start = len(p.changes)
    p.put(*top, source)
    p.step()
    p.put(*west, 0)
    p.step()
    check('second source keeps high', writes(start, pos), [])
    p.put(*top, 0)
    p.step()
    check('last source removed', writes(start, pos), [bulb_state(p, name, True, False)])
    p.put(*top, source)
    p.step()
    check('vertical rising edge', p.get(*pos), bulb_state(p, name, False, True))
    p.put(*top, 0)
    p.step()
    # A lever directly on a stone powers nearby dust through it; the same on a bulb must not.
    p.put(10, Y - 1, 11, stone)
    p.put(10, Y, 11, dust)
    p.put(*top, p.state_of('lever', face='floor', facing='north', powered='true'))
    p.step(3)
    check('lever on bulb, no strong conduction', p.part(10, Y, 11, 'power'), '0')
    p.put(*pos, stone)
    p.step(3)
    check('lever on stone, positive control', p.part(10, Y, 11, 'power'), '15')
    p.put(*pos, bulb_state(p, name, False, False))
    p.step(5)
    check('bulb blocks strong power again', p.part(10, Y, 11, 'power'), '0')
    # Six faces and back-to-back one-tick pulses, with no intervening edits to the bulb.
    pos = (-7, Y, -7)
    p.put(*pos, bulb_state(p, name, False, False))
    p.step(2)
    for i, (dx, dy, dz) in enumerate(((0, -1, 0), (0, 1, 0), (0, 0, -1),
                                      (0, 0, 1), (-1, 0, 0), (1, 0, 0))):
        contact = (-7 + dx, Y + dy, -7 + dz)
        for power in (True, False):
            p.put(*contact, source if power else 0)
            p.step()
            check(f'face={i} power={power}', p.get(*pos), bulb_state(p, name, i % 2 == 0, power))
    # Dust must drive the bulb from the wire's own write, not an explicit poke at the bulb.
    p.put(-8, Y - 1, -7, stone)
    p.put(-8, Y, -7, dust)
    p.step(3)
    for powered in (True, False):
        p.put(-9, Y, -7, source if powered else 0)
        p.step()
        check('wire input power', p.part(-8, Y, -7, 'power'), '15' if powered else '0')
        check('wire-driven bulb', p.get(*pos), bulb_state(p, name, True, powered))
    old_stats = stats()
    p.step(200)
    check('idle: no new updates or schedules over 200 ticks', stats(), old_stats)
    check('idle: no drops or pending work', stats()[-2:], (0, 0))
    print(f'[bulbs] variants={len(BULBS)} passed={passed} failed={failed} idle=200 updates={stats()}')
    return failed


def decode_light(body):
    """Decode clientbound 774 0x2F. Missing section means unchanged, not zero."""
    x, at = read_vi(body)
    z, at = read_vi(body, at)
    if (x, z) != (0, 0):
        return None
    masks = []
    for _ in range(4):
        words, at = read_vi(body, at)
        if words > 1:
            raise ValueError('unexpected mask for 26 light sections')
        masks.append(struct.unpack_from('>Q', body, at)[0] if words else 0)
        at += 8 * words
    sky, block, empty_sky, empty_block = masks
    if sky & empty_sky or block & empty_block or any(m >> 26 for m in masks):
        raise ValueError('invalid light masks')
    section = (Y + 64) // 16 + 1
    pair = (0, 0) if empty_block & (1 << section) else None
    for layer, mask in enumerate((sky, block)):
        count, at = read_vi(body, at)
        if count != mask.bit_count():
            raise ValueError('array count mismatch')
        for i in range(26):
            if not mask & (1 << i):
                continue
            length, at = read_vi(body, at)
            if length != 2048 or at + length > len(body):
                raise ValueError('truncated or malformed light array')
            if layer == 1 and i == section:
                def nibble(z):
                    index = (Y & 15) * 256 + z * 16 + 5
                    return (body[at + index // 2] >> (4 * (index & 1))) & 15
                pair = nibble(6), nibble(5)
            at += length
    if at != len(body):
        raise ValueError('trailing light update bytes')
    return pair


def play(p, host, classes, region, build):
    from container_round2_probe import connect, free_port, offline_uuid, start_host
    from redstone_probe import setblock, updates_since

    out = Path(tempfile.mkdtemp(prefix='bulb-play-', dir=build))
    world = out / 'world'
    shutil.copytree(region, world / 'region')
    for src in (region.parent / 'level.dat', region.parent / 'data'):
        if src.is_file():
            shutil.copy2(src, world / src.name)
        elif src.is_dir():
            shutil.copytree(src, world / src.name)
    ops = out / 'ops.json'
    ops.write_text('[{"uuid":"%s","name":"ProbeA","level":4,"bypassesPlayerLimit":false}]'
                   % uuid.UUID(bytes=offline_uuid('ProbeA')), encoding='utf8')
    port, seconds = free_port(), 24
    print(f'[play] isolated output: {out}', flush=True)
    proc = start_host(host.resolve(), out, world, port, seconds, ops, str(classes.resolve()))
    bot = None
    try:
        bot = connect(port, {'checks': {}})

        def place(pos, spec):
            ok, text = setblock(bot, *pos, spec)
            if not ok:
                raise AssertionError((pos, spec, text))

        for x in (4, 6, 7):
            place((x, Y - 1, 6), 'stone')
        place((6, Y, 6), 'comparator[facing=west,mode=compare,powered=false]')
        place(WIRE, 'redstone_wire[power=0,east=none,north=none,south=none,west=none]')
        for name, emission in BULBS.items():
            # Command replies can precede the separate section update. Drain the setup
            # write before opening the observation window for the first lever edge.
            setup = len(bot.packets)
            place(BULB, name)
            initial = (*BULB, bulb_state(p, name, False, False))
            deadline = time.monotonic() + 2.0
            while initial not in updates_since(bot, setup):
                if time.monotonic() >= deadline:
                    raise AssertionError(('missing initial state packet', name))
                time.sleep(0.025)
            observed = []
            for lit, powered in ((True, True), (True, False), (False, True), (False, False)):
                start = len(bot.packets)
                place(LEVER, f'lever[face=floor,facing=north,powered={str(powered).lower()}]')
                target = bulb_state(p, name, lit, powered)
                pair = (emission, emission - 1) if lit else (0, 0)
                expected_wire = 'power=15,' if lit else 'power=0,'
                deadline = time.monotonic() + 2.0
                watch_until = None
                while True:
                    block_updates = updates_since(bot, start)
                    bulbs = [s for x, y, z, s in block_updates if (x, y, z) == BULB]
                    wires = [p.state_str(s) for x, y, z, s in block_updates if (x, y, z) == WIRE]
                    lights = [v for pid, body, _ in bot.packets[start:]
                              if pid == 0x2F and (v := decode_light(body)) is not None]
                    # Observe beyond the two-tick comparator delay on falls. A missing block
                    # section in a sky-only packet is not evidence that the light went out.
                    if bulbs == [target]:
                        if watch_until is None:
                            watch_until = time.monotonic() + 0.18
                        if powered:
                            valid = lights and lights[-1] == pair and wires and expected_wire in wires[-1]
                        else:
                            valid = not lights and not wires and time.monotonic() >= watch_until
                        if valid:
                            observed.append((lit, powered, lights[-1] if lights else None))
                            break
                    if time.monotonic() >= deadline:
                        raise AssertionError((name, lit, powered, pair, [p.state_str(s) for s in bulbs], wires, lights))
                    time.sleep(0.025)
            print(f'[play] {name}: (lit,powered,0x2F)={observed}', flush=True)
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
    print(f'[play] transitions={4 * len(BULBS)} verified_light_edges={2 * len(BULBS)} host_exit=0')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dll', required=True, type=Path)
    parser.add_argument('--region', required=True, type=Path)
    parser.add_argument('--host', type=Path, help='optional, exercise a real protocol 774 client')
    parser.add_argument('--classes', type=Path, help='private copy including runtime and demo classes')
    args = parser.parse_args()
    build = (Path(__file__).resolve().parents[2] / 'build').resolve()
    region = args.region.resolve()
    if not region.is_relative_to(build) or not region.is_dir():
        parser.error('use a disposable region copy inside this worktree build/')
    if args.host and (not args.classes or not args.classes.resolve().is_relative_to(build)):
        parser.error('supply a private copy of runtime + demo with --classes under build/')
    p = Probe(args.dll.resolve(), region)
    try:
        failed = native(p)
        if args.host:
            play(p, args.host, args.classes, region, build)
        return int(failed != 0)
    finally:
        p.close()


if __name__ == '__main__':
    raise SystemExit(main())
