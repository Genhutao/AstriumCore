#!/usr/bin/env python3
"""Redstone round-3 semantics probe (pure C++ DLL via ctypes; no JVM/host).

Covers:
  A. tripwire + tripwire_hook state machine: placement attach (attached/sides),
     entity on wire -> powered + hook powered + redstone wire 15, 10-tick recheck
     release, wire break -> hook temporary power + 10-tick detach, wire re-place
     re-attach, hook break detach.
  B. moving_piston intermediate state: extend/retract write moving_piston
     (facing/type), 2 ticks later finalize to piston_head / pushed block / base
     piston; sticky pull-back destination; MCCHAJIAN_PISTON_ANIM=0 fallback.
  C. (optional --trapped-region) trapped_chest comparator analog from an
     oracle-generated world with a real trapped_chest block entity.

Usage:
  python tools/server-bench/redstone_round3_probe.py \
      --dll build/redstone-round3-probe/mcchajian_bridge.dll \
      --region J:/MC-chajian/fixtures/world-20261209/region
  MCCHAJIAN_PISTON_ANIM=0 python ... (same script; expects immediate final states)
"""
from __future__ import annotations

import argparse
import ctypes
import os
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from redstone_round2_probe import Probe, Runner, Y  # noqa: E402


def anim_enabled() -> bool:
    v = os.environ.get('MCCHAJIAN_PISTON_ANIM')
    if v is None:
        return True
    return not (v == '0' or v == '' or v == 'false')


def run_tripwire(p: Probe, R: Runner) -> None:
    stone = p.state_of('stone')
    tw0 = p.state_of('tripwire', attached='false', disarmed='false', east='false',
                     north='false', powered='false', south='false', west='false')
    wire0 = p.state_of('redstone_wire', east='none', north='none', south='none', west='none',
                       power='0')
    hook_east = p.state_of('tripwire_hook', attached='false', facing='east', powered='false')
    hook_west = p.state_of('tripwire_hook', attached='false', facing='west', powered='false')

    z = 2
    # hook(1) facing east needs support at (0); hook(5) facing west needs support at (6)
    p.put(0, Y, z, stone)
    p.put(6, Y, z, stone)
    p.put(1, Y, z, hook_east)
    p.put(5, Y, z, hook_west)
    for x in (2, 3, 4):
        p.put(x, Y, z, tw0)
    # redstone wire next to the east hook, south of it
    p.put(5, Y - 1, z + 1, stone)
    p.put(5, Y, z + 1, wire0)
    p.step(3)

    def tw(x, key):
        return p.part(x, Y, z, key)

    def rwire():
        m = re.search(r'\bpower=(\d+)', p.state_str(p.get(5, Y, z + 1)))
        return int(m.group(1)) if m else -1

    R.check('A1.1 both hooks attached after placement',
            tw(1, 'attached') == 'true' and tw(5, 'attached') == 'true',
            f'w={p.state_str(p.get(1, Y, z))} e={p.state_str(p.get(5, Y, z))}')
    R.check('A1.2 hooks unpowered with no entity',
            tw(1, 'powered') == 'false' and tw(5, 'powered') == 'false')
    R.check('A1.3 all wires attached=true',
            all(tw(x, 'attached') == 'true' for x in (2, 3, 4)),
            ' | '.join(p.state_str(p.get(x, Y, z)) for x in (2, 3, 4)))
    # wire(2) west connects to hook(1) facing east; wire(4) east connects to hook(5) facing west
    R.check('A1.4 wire sides follow hook/wire neighbours',
            tw(2, 'west') == 'true' and tw(2, 'east') == 'true' and
            tw(2, 'north') == 'false' and tw(2, 'south') == 'false' and
            tw(4, 'east') == 'true' and tw(4, 'west') == 'true' and
            tw(4, 'north') == 'false' and tw(4, 'south') == 'false',
            f'w2={p.state_str(p.get(2, Y, z))} w4={p.state_str(p.get(4, Y, z))}')
    R.check('A1.5 adjacent redstone wire unpowered', rwire() == 0, f'power={rwire()}')

    # ---- entity on wire -> powered + hooks powered + redstone wire 15 ----
    p.set_entities([(3.5, float(Y), z + 0.5)])
    p.step(2)
    R.check('A2.1 entity on wire sets wire powered=true', tw(3, 'powered') == 'true',
            p.state_str(p.get(3, Y, z)))
    R.check('A2.2 both hooks powered=true', tw(1, 'powered') == 'true' and tw(5, 'powered') == 'true',
            f'w={p.state_str(p.get(1, Y, z))} e={p.state_str(p.get(5, Y, z))}')
    R.check('A2.3 adjacent redstone wire gets power=15 from hook', rwire() == 15,
            f'power={rwire()}')

    # ---- entity stays: 10-tick recheck keeps powered ----
    p.step(9)  # ticks +2..+10 (recheck at +10 while entity still inside)
    R.check('A2.4 still powered after 10-tick recheck with entity present',
            tw(3, 'powered') == 'true' and tw(5, 'powered') == 'true' and rwire() == 15,
            f'powered={tw(3, "powered")} hook={tw(5, "powered")} rwire={rwire()}')

    # ---- entity leaves: released at next 10-tick recheck ----
    p.set_entities([])
    p.step(10)  # recheck at +20
    R.check('A3.1 wire releases powered=false after 10-tick recheck',
            tw(3, 'powered') == 'false', p.state_str(p.get(3, Y, z)))
    R.check('A3.2 hooks powered=false after release',
            tw(1, 'powered') == 'false' and tw(5, 'powered') == 'false')
    R.check('A3.3 hook wire drops to 0', rwire() == 0, f'power={rwire()}')
    R.check('A3.4 hooks still attached after release',
            tw(1, 'attached') == 'true' and tw(5, 'attached') == 'true')

    # ---- break middle wire: updateSource(state powered=true) -> temporary power,
    #      hook tick at +10 sees gap -> detach ----
    p.put(3, Y, z, 0)
    p.step(1)
    R.check('A4.1 broken wire: hook temporarily powered via powered=true override',
            tw(5, 'powered') == 'true', f'e={p.state_str(p.get(5, Y, z))}')
    p.step(9)  # hook tick at +10 -> gap
    R.check('A4.2 hooks detach after 10-tick recheck (gap)',
            tw(1, 'attached') == 'false' and tw(5, 'attached') == 'false' and
            tw(1, 'powered') == 'false' and tw(5, 'powered') == 'false',
            f'w={p.state_str(p.get(1, Y, z))} e={p.state_str(p.get(5, Y, z))}')
    R.check('A4.3 remaining wires attached=false after detach',
            tw(2, 'attached') == 'false' and tw(4, 'attached') == 'false',
            f'w2={p.state_str(p.get(2, Y, z))} w4={p.state_str(p.get(4, Y, z))}')
    R.check('A4.4 hook wire 0 after detach', rwire() == 0, f'power={rwire()}')

    # ---- re-place wire: re-attaches line, sides recomputed ----
    p.put(3, Y, z, tw0)
    p.step(2)
    R.check('A5.1 re-placed wire re-attaches hooks and wires',
            tw(1, 'attached') == 'true' and tw(5, 'attached') == 'true' and
            tw(2, 'attached') == 'true' and tw(3, 'attached') == 'true' and
            tw(4, 'attached') == 'true',
            ' | '.join(p.state_str(p.get(x, Y, z)) for x in (1, 2, 3, 4, 5)))
    R.check('A5.2 re-placed wire sides recomputed (west/east)',
            tw(3, 'west') == 'true' and tw(3, 'east') == 'true' and
            tw(3, 'north') == 'false' and tw(3, 'south') == 'false',
            p.state_str(p.get(3, Y, z)))
    R.check('A5.3 hooks unpowered after re-place',
            tw(1, 'powered') == 'false' and tw(5, 'powered') == 'false')

    # ---- disarmed wire (shears state; vanilla flags: disarmed wire powers itself but is
    #      excluded from hook attach/power) ----
    tw_dis = p.state_of('tripwire', attached='true', disarmed='true', east='true',
                        north='false', powered='false', south='false', west='true')
    p.put(3, Y, z, tw_dis)
    p.set_entities([(3.5, float(Y), z + 0.5)])
    p.step(2)
    R.check('A5.4 disarmed wire: wire itself powered=true, hooks stay unpowered & detach',
            tw(3, 'powered') == 'true' and tw(3, 'disarmed') == 'true' and
            tw(3, 'attached') == 'false' and tw(1, 'attached') == 'false' and
            tw(1, 'powered') == 'false' and tw(5, 'powered') == 'false' and rwire() == 0,
            f'w3={p.state_str(p.get(3, Y, z))} hookB={p.state_str(p.get(5, Y, z))} rwire={rwire()}')
    p.set_entities([])
    p.step(10)
    R.check('A5.5 disarmed wire releases powered=false at 10-tick recheck',
            tw(3, 'powered') == 'false', p.state_str(p.get(3, Y, z)))

    # ---- break hook: other hook + wires detach ----
    p.put(5, Y, z, 0)
    p.step(2)
    R.check('A6.1 breaking one hook detaches other hook and wires',
            tw(1, 'attached') == 'false' and tw(1, 'powered') == 'false' and
            tw(2, 'attached') == 'false' and tw(3, 'attached') == 'false' and
            tw(4, 'attached') == 'false',
            ' | '.join(p.state_str(p.get(x, Y, z)) for x in (1, 2, 3, 4)))
    R.check('A6.2 hook signal source removed (redstone wire 0)', rwire() == 0, f'power={rwire()}')

    # ---- support drop: hook loses supporting block ----
    p.put(0, Y, z, 0)
    p.step(2)
    R.check('A6.3 hook drops when support block removed', p.get(1, Y, z) == 0,
            p.state_str(p.get(1, Y, z)))

    st = p.stats()
    R.check('A7.1 tripwire/hook write counters', st.tripwire_writes >= 4 and st.hook_writes >= 4,
            f'tripwire_writes={st.tripwire_writes} hook_writes={st.hook_writes}')


def run_piston(p: Probe, R: Runner, anim: bool) -> None:
    stone = p.state_of('stone')
    rblock = p.state_of('redstone_block')
    piston_off = p.state_of('piston', facing='east', extended='false')
    piston_on = p.state_of('piston', facing='east', extended='true')
    sticky_off = p.state_of('sticky_piston', facing='east', extended='false')
    sticky_on = p.state_of('sticky_piston', facing='east', extended='true')
    head_normal = p.state_of('piston_head', facing='east', short='false', type='normal')
    head_sticky = p.state_of('piston_head', facing='east', short='false', type='sticky')
    moving_normal = p.state_of('moving_piston', facing='east', type='normal')
    moving_sticky = p.state_of('moving_piston', facing='east', type='sticky')

    tag = 'anim' if anim else 'instant'
    # ---- normal piston extend / retract ----
    z = 8
    p.put(2, Y, z, piston_off)
    p.put(3, Y, z, stone)
    p.put(4, Y, z, stone)
    p.put(1, Y, z, rblock)
    p.step(1)
    b, h, d = p.get(2, Y, z), p.get(3, Y, z), p.get(4, Y, z)
    if anim:
        R.check(f'B1.{tag}.1 extend: base immediately extended=true', b == piston_on,
                p.state_str(b))
        R.check(f'B1.{tag}.2 extend: head pos = moving_piston[facing=east,type=normal]',
                h == moving_normal, p.state_str(h))
        R.check(f'B1.{tag}.3 extend: pushed destination = moving_piston[facing=east,type=normal]',
                d == moving_normal, p.state_str(d))
        p.step(1)
        R.check(f'B1.{tag}.4 extend: still moving_piston at +1 tick (2-tick animation)',
                p.get(3, Y, z) == moving_normal and p.get(4, Y, z) == moving_normal,
                f'h={p.state_str(p.get(3, Y, z))} d={p.state_str(p.get(4, Y, z))}')
        p.step(1)
        R.check(f'B1.{tag}.5 extend: final head + pushed stone after 2 ticks',
                p.get(3, Y, z) == head_normal and p.get(4, Y, z) == stone,
                f'h={p.state_str(p.get(3, Y, z))} d={p.state_str(p.get(4, Y, z))}')
        R.check(f'B1.{tag}.6 base stays extended=true through finalize',
                p.get(2, Y, z) == piston_on, p.state_str(p.get(2, Y, z)))
    else:
        R.check(f'B1.{tag}.1 extend immediate: base/head/dest final in same tick',
                b == piston_on and h == head_normal and d == stone,
                f'b={p.state_str(b)} h={p.state_str(h)} d={p.state_str(d)}')
    # retract
    p.put(1, Y, z, 0)
    p.step(1)
    b, h, d = p.get(2, Y, z), p.get(3, Y, z), p.get(4, Y, z)
    if anim:
        R.check(f'B2.{tag}.1 retract: base = moving_piston[facing=east,type=normal]',
                b == moving_normal, p.state_str(b))
        R.check(f'B2.{tag}.2 retract: head pos air immediately, pushed block stays',
                h == 0 and d == stone, f'h={p.state_str(h)} d={p.state_str(d)}')
        p.step(1)
        R.check(f'B2.{tag}.3 retract: still moving_piston at +1 tick', p.get(2, Y, z) == moving_normal,
                p.state_str(p.get(2, Y, z)))
        p.step(1)
        R.check(f'B2.{tag}.4 retract: final base piston[extended=false] after 2 ticks',
                p.get(2, Y, z) == piston_off, p.state_str(p.get(2, Y, z)))
        R.check(f'B2.{tag}.5 retract: head pos air, pushed block stays at x=4',
                p.get(3, Y, z) == 0 and p.get(4, Y, z) == stone,
                f'h={p.state_str(p.get(3, Y, z))} d={p.state_str(p.get(4, Y, z))}')
    else:
        R.check(f'B2.{tag}.1 retract immediate: base extended=false, x3 air, x4 stone',
                b == piston_off and h == 0 and d == stone,
                f'b={p.state_str(b)} h={p.state_str(h)} d={p.state_str(d)}')

    # ---- sticky piston extend / retract (pull back) ----
    z = 10
    p.put(2, Y, z, sticky_off)
    p.put(3, Y, z, stone)
    p.put(1, Y, z, rblock)
    p.step(1)
    if anim:
        R.check(f'B3.{tag}.1 sticky extend: head pos moving_piston[type=sticky]',
                p.get(3, Y, z) == moving_sticky, p.state_str(p.get(3, Y, z)))
        p.step(2)
        R.check(f'B3.{tag}.2 sticky extend: final piston_head[type=sticky]',
                p.get(3, Y, z) == head_sticky and p.get(2, Y, z) == sticky_on,
                f'h={p.state_str(p.get(3, Y, z))} b={p.state_str(p.get(2, Y, z))}')
    else:
        R.check(f'B3.{tag}.1 sticky extend immediate: head sticky, base extended',
                p.get(3, Y, z) == head_sticky and p.get(2, Y, z) == sticky_on,
                f'h={p.state_str(p.get(3, Y, z))}')
    p.put(1, Y, z, 0)
    p.step(1)
    if anim:
        R.check(f'B4.{tag}.1 sticky retract: base moving_piston[type=sticky]',
                p.get(2, Y, z) == moving_sticky, p.state_str(p.get(2, Y, z)))
        R.check(f'B4.{tag}.2 sticky retract: pulled block destination moving_piston[type=normal]',
                p.get(3, Y, z) == moving_normal, p.state_str(p.get(3, Y, z)))
        p.step(1)
        R.check(f'B4.{tag}.3 sticky retract: still moving at +1 tick',
                p.get(2, Y, z) == moving_sticky and p.get(3, Y, z) == moving_normal,
                f'b={p.state_str(p.get(2, Y, z))} h={p.state_str(p.get(3, Y, z))}')
        p.step(1)
        R.check(f'B4.{tag}.4 sticky retract final: base extended=false, pulled stone at x=3',
                p.get(2, Y, z) == sticky_off and p.get(3, Y, z) == stone,
                f'b={p.state_str(p.get(2, Y, z))} h={p.state_str(p.get(3, Y, z))}')
    else:
        R.check(f'B4.{tag}.1 sticky retract immediate: base extended=false, stone at x=3',
                p.get(2, Y, z) == sticky_off and p.get(3, Y, z) == stone,
                f'b={p.state_str(p.get(2, Y, z))} h={p.state_str(p.get(3, Y, z))}')

    st = p.stats()
    if anim:
        R.check('B5.1 piston animation counters',
                st.piston_anim_moves >= 6 and st.piston_anim_finalize >= 6,
                f'moves={st.piston_anim_moves} finalize={st.piston_anim_finalize}')
    else:
        R.check('B5.1 animation disabled: no anim counters',
                st.piston_anim_moves == 0 and st.piston_anim_finalize == 0,
                f'moves={st.piston_anim_moves} finalize={st.piston_anim_finalize}')


def run_trapped(p: Probe, R: Runner, tx: int, ty: int, tz: int) -> None:
    """Trapped chest BE at (tx,ty,tz) in --trapped-region; comparator + wire at +1/+2."""
    cmp_state = p.state_of('comparator', facing='west', mode='compare', powered='false')
    wire0 = p.state_of('redstone_wire', east='none', north='none', south='none', west='none',
                       power='0')
    p.put(tx + 1, ty, tz, cmp_state)
    p.put(tx + 2, ty, tz, wire0)
    p.step(4)
    comp = p.state_str(p.get(tx + 1, ty, tz))
    w = re.search(r'\bpower=(\d+)', p.state_str(p.get(tx + 2, ty, tz)))
    wp = int(w.group(1)) if w else -1
    R.check('C1 trapped_chest comparator powered=true', 'powered=true' in comp, comp)
    R.check('C2 trapped_chest comparator drives wire (>0)', wp > 0, f'wire power={wp}')
    # Paper oracle (scenario-round3, 9 swords + 8x64 stone in trapped_chest): power=10
    R.check('C3 trapped_chest analog matches Paper oracle (wire power=10)', wp == 10,
            f'wire power={wp}')


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--dll', type=Path, default=Path('build/redstone-round3-probe/mcchajian_bridge.dll'))
    ap.add_argument('--region', type=Path, default=Path('J:/MC-chajian/fixtures/world-20261209/region'))
    ap.add_argument('--trapped-region', type=Path, default=None,
                    help='oracle-generated region with a trapped_chest BE at --trapped-pos')
    ap.add_argument('--trapped-pos', default='2,-59,50', help='x,y,z of trapped_chest')
    ap.add_argument('--skip-tripwire', action='store_true')
    ap.add_argument('--skip-piston', action='store_true')
    args = ap.parse_args()
    anim = anim_enabled()
    p = Probe(args.dll, args.region)
    R = Runner()
    try:
        if not args.skip_tripwire:
            run_tripwire(p, R)
        if not args.skip_piston:
            run_piston(p, R, anim)
        if args.trapped_region is not None:
            x, y, z = (int(v) for v in args.trapped_pos.split(','))
            # Re-create probe bound to oracle world (with BEs) for trapped_chest.
            # Oracle world: trapped_chest at (2,-59,50) -> chunk (0,3); load 0..1 x 3..4.
            p.close()
            p = Probe(args.dll, args.trapped_region, 0, 3)
            p.lib.mc_be_load.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_void_p]
            p.lib.mc_be_load.restype = ctypes.c_int
            rc = p.lib.mc_be_load(p.store, str(args.trapped_region).encode(), None)
            R.check('C0 mc_be_load oracle region', rc == 0, f'rc={rc}')
            run_trapped(p, R, x, y, z)
    finally:
        try:
            p.close()
        except Exception:
            pass
    total = R.passed + R.failed
    print(f'[SUMMARY] round3 probe: {R.passed}/{total} PASS, {R.failed} FAIL '
          f'(piston_anim={"on" if anim else "off"})')
    return 0 if R.failed == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
