#!/usr/bin/env python3
"""Fluid/fire round2 probe: lava-water reactions + grass shade fade.

Independent protocol-less probe (ctypes on the native bridge DLL, temp copy of
the world fixture; the fixture is never modified). Covers the vanilla rules
implemented in native/src/world/worldplay.cpp:

  * LiquidBlock.shouldSpreadLiquid: a lava cell with water above or on one of
    its 4 horizontal neighbours turns into OBSIDIAN (source) or COBBLESTONE
    (flowing lava); soul soil below + blue ice neighbour -> BASALT.
  * LavaFluid.spreadTo(DOWN): lava above a water cell turns that water cell
    into STONE (it is not replaced by lava).
  * Flowing lava reaching (horizontally) a water source: the newly flowing
    lava cell hardens to cobblestone on the next tick.
  * GrassBlock.canBeGrass: grass under a light-blocking roof fades back to
    dirt on a random tick (open-sky grass stays grass).

Scratch area: chunk (0,0), x 2..14, z 2..14, y 196..214; stone floor at y=195.
Run from the worktree root (after building the bridge):

    python tools/server-bench/fluids_round2_probe.py [--dll PATH] [--mode fast|production]
"""
import argparse
import ctypes as ct
import os
from pathlib import Path
import shutil
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_DLL = ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_bridge.dll'


def find_region():
    for p in (Path('J:/MC-chajian/fixtures/world-20261209/region'),
              ROOT / 'fixtures' / 'world-20261209' / 'region',
              ROOT.parents[2] / 'fixtures' / 'world-20261209' / 'region'):
        if p.is_dir() and any(p.glob('r.*.mca')):
            return p
    return None


class Checks:
    def __init__(self):
        self.fails = 0
        self.n = 0

    def check(self, name, ok, detail=''):
        self.n += 1
        if not ok:
            self.fails += 1
        print(f'[fluids2] {name:38s} {"PASS" if ok else "FAIL"}  {detail}')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--dll', default=str(DEFAULT_DLL))
    ap.add_argument('--mode', choices=['fast', 'production'], default='fast')
    args = ap.parse_args()
    if args.mode == 'fast':
        os.environ['MCCHAJIAN_WORLDSIM_FAST'] = '1'
    else:
        os.environ.pop('MCCHAJIAN_WORLDSIM_FAST', None)
    dll = Path(args.dll)
    region = find_region()
    if not dll.is_file():
        raise SystemExit(f'DLL not found: {dll}')
    if region is None:
        raise SystemExit('fixture region not found')
    print(f'[fluids2] dll={dll} region={region} mode={args.mode}')

    lib = ct.CDLL(str(dll))
    P, I, S, U, U64 = ct.c_void_p, ct.c_int, ct.c_char_p, ct.c_uint32, ct.c_uint64
    sig = {
        'mc_store_create': (P, []),
        'mc_store_destroy': (None, [P]),
        'mc_store_load_region': (I, [P, S, I, I, I, I, P]),
        'mc_store_get': (U, [P, I, I, I]),
        'mc_store_apply_silent': (I, [P, I, I, I, U]),
        'mc_world_updates_init': (I, [U]),
        'mc_world_updates_ready': (I, []),
        'mc_world_updates_rule_count': (U, []),
        'mc_world_updates_tick': (U, [U64, P, P, P]),
        'mc_world_updates_notify': (I, [I, I, I, U, U]),
        'mc_worldplay_init': (I, [P]),
        'mc_worldplay_tick': (None, [U64, P]),
        'mc_worldplay_shutdown': (None, []),
        'mc_reg_find_block': (ct.c_int32, [S]),
        'mc_reg_block_default_state': (U, [U]),
        'mc_reg_block_of_state': (U, [U]),
        'mc_reg_state_of': (U, [U, P, P, U]),
        'mc_reg_state_string': (I, [U, S, ct.c_size_t]),
    }
    for name, (res, a) in sig.items():
        f = getattr(lib, name)
        f.restype, f.argtypes = res, a

    names = ['air', 'stone', 'water', 'lava', 'obsidian', 'cobblestone', 'basalt',
             'soul_soil', 'blue_ice', 'grass_block', 'dirt']
    bname = {n: lib.mc_reg_find_block(n.encode()) for n in names}
    for n in names:
        if bname[n] < 0:
            raise SystemExit(f'registry missing block: {n}')

    def dflt(n):
        return lib.mc_reg_block_default_state(bname[n])

    def state_of(name, **props):
        b = bname[name]
        keys = (ct.c_char_p * len(props))(*[k.encode() for k in props])
        vals = (ct.c_char_p * len(props))(*[str(v).encode() for v in props.values()])
        return lib.mc_reg_state_of(b, keys, vals, len(props))

    def sstr(st):
        buf = ct.create_string_buffer(128)
        lib.mc_reg_state_string(st, buf, 128)
        return buf.value.decode()

    water_src = state_of('water', level=0)
    lava_src = state_of('lava', level=0)
    lava_flow = state_of('lava', level=2)
    obsidian = dflt('obsidian')
    cobble = dflt('cobblestone')
    basalt = dflt('basalt')
    stone = dflt('stone')
    grass = dflt('grass_block')
    dirt = dflt('dirt')
    air = 0

    GET_CB = ct.CFUNCTYPE(U, P, I, I, I)
    SET_CB = ct.CFUNCTYPE(I, P, I, I, I, U)
    OBS_CB = ct.CFUNCTYPE(None, P, I, I, I, U, U)

    class Iface(ct.Structure):
        _fields_ = [('ctx', P), ('get_state', GET_CB), ('set_state', SET_CB)]

    holder = {'store': None}

    def _get(ctx, x, y, z):
        return lib.mc_store_get(holder['store'], x, y, z)

    def _set(ctx, x, y, z, st):
        return 1 if lib.mc_store_apply_silent(holder['store'], x, y, z, st) != 0 else 0

    def _obs(ctx, x, y, z, old, new):
        pass

    c_get, c_set, c_obs = GET_CB(_get), SET_CB(_set), OBS_CB(_obs)
    iface = Iface(None, c_get, c_set)

    checks = Checks()
    tmp = tempfile.mkdtemp(prefix='fluids2-')
    try:
        dst = Path(tmp) / 'region'
        dst.mkdir()
        for mca in region.glob('r.*.mca'):
            shutil.copy2(mca, dst / mca.name)
        store = lib.mc_store_create()
        holder['store'] = store
        assert store and lib.mc_store_load_region(
            store, os.fsencode(str(dst)), 0, 0, 2, 2, None) == 0
        assert lib.mc_world_updates_init(65536) == 0
        wrc = lib.mc_worldplay_init(store)
        checks.check('init.worldplay', wrc == 0,
                     f'rc={wrc} rules={lib.mc_world_updates_rule_count()}')

        X0, X1, Z0, Z1, Y0, Y1 = 2, 14, 2, 14, 196, 214
        for y in range(Y0, Y1 + 1):
            for z in range(Z0, Z1 + 1):
                for x in range(X0 - 1, X1 + 1):
                    lib.mc_store_apply_silent(store, x, y, z, air)
        for z in range(Z0 - 1, Z1 + 1):
            for x in range(X0 - 1, X1 + 1):
                lib.mc_store_apply_silent(store, x, 195, z, stone)

        def put(x, y, z, st):
            lib.mc_store_apply_silent(store, x, y, z, st)

        def get(x, y, z):
            return lib.mc_store_get(store, x, y, z)

        def notify(x, y, z, st):
            lib.mc_world_updates_notify(x, y, z, 0, st)

        def place(x, y, z, st):
            put(x, y, z, st)
            notify(x, y, z, st)

        # ---- scene setup: each row is an independent z-lane (floor y=195) ----
        # S1 z=3: lava source (3,196,3) + water source side (4,196,3) -> obsidian
        place(3, 196, 3, lava_src)
        place(4, 196, 3, water_src)
        # S2 z=6: flowing lava level=2 (3,196,6) + water source side (4,196,6) -> cobblestone
        place(3, 196, 6, lava_flow)
        place(4, 196, 6, water_src)
        # S3 z=9: lava source (3,196,9) + water source directly above (3,197,9) -> obsidian
        place(3, 196, 9, lava_src)
        place(3, 197, 9, water_src)
        # S4 z=3 row: water source (7,196,3) + lava source above (7,197,3) -> water -> stone
        place(7, 196, 3, water_src)
        place(7, 197, 3, lava_src)
        # S5 z=6 row: soul_soil (7,196,6), lava source (7,197,6), blue_ice (8,197,6) -> basalt
        place(7, 196, 6, dflt('soul_soil'))
        place(8, 197, 6, dflt('blue_ice'))
        place(7, 197, 6, lava_src)
        # S6 z=9 row: lava source (10,196,9), water source (12,196,9), gap (11,196,9)
        #   Water spreads into the gap (flowing water adjacent to the lava source) ->
        #   source + water -> obsidian; the gap stays flowing water.
        place(10, 196, 9, lava_src)
        place(12, 196, 9, water_src)
        # S7 z=12 row (x=10): flowing lava level=2 above water source -> water -> stone.
        place(10, 196, 12, water_src)
        place(10, 197, 12, lava_flow)
        # S10 far corner (x 25..31, z 25..31, chunk (1,1)): lava source (27,196,27) |
        #   stone wall (28,196,27) | water source (29,196,27) sealed in stone -> no reaction.
        for yy in (196, 197, 198):
            for zz in range(25, 32):
                for xx in range(25, 32):
                    lib.mc_store_apply_silent(store, xx, yy, zz, air)
        for zz in range(25, 32):
            for xx in range(25, 32):
                lib.mc_store_apply_silent(store, xx, 195, zz, stone)
        place(27, 196, 27, lava_src)
        place(28, 196, 27, stone)
        place(29, 196, 27, water_src)
        put(30, 196, 27, stone)
        put(29, 196, 26, stone)
        put(29, 196, 28, stone)
        put(29, 197, 27, stone)
        # S8 z=3 row (x=13): water source (13,198,3), air (13,197,3), lava source (13,196,3)
        #   water falls onto lava source -> obsidian.
        place(13, 196, 3, lava_src)
        place(13, 198, 3, water_src)
        # S9 z=12 row: roofed grass (5,196,12) under stone (5,197,12); open grass (8,196,12)
        #   with dirt (9,196,12) (ground under open grass: dirt at 7,196,12).
        put(7, 196, 12, dirt)
        place(8, 196, 12, grass)
        place(9, 196, 12, dirt)
        place(5, 196, 12, grass)
        put(5, 197, 12, stone)
        notify(5, 196, 12, grass)

        obs = {}
        TOTAL = 44
        for t in range(0, TOTAL + 1):
            lib.mc_world_updates_tick(t, ct.byref(iface), c_obs, None)
            lib.mc_worldplay_tick(t, store)
            if t == 44:
                obs['s1'] = (get(3, 196, 3), get(4, 196, 3))
                obs['s2'] = (get(3, 196, 6), get(4, 196, 6))
                obs['s3'] = (get(3, 196, 9), get(3, 197, 9))
                obs['s4'] = (get(7, 196, 3), get(7, 197, 3))
                obs['s5'] = (get(7, 197, 6), get(7, 196, 6), get(8, 197, 6))
                obs['s6'] = (get(10, 196, 9), get(11, 196, 9), get(12, 196, 9))
                obs['s7'] = (get(10, 196, 12), get(10, 197, 12))
                obs['s8'] = (get(13, 196, 3), get(13, 197, 3), get(13, 198, 3))
                obs['s9'] = (get(5, 196, 12), get(5, 197, 12), get(8, 196, 12),
                             get(9, 196, 12))
                obs['s10'] = (get(27, 196, 27), get(28, 196, 27), get(29, 196, 27))

        # ---- assertions ----
        s1 = obs['s1']
        checks.check('obsidian.lava_source_water_side',
                     s1[0] == obsidian and s1[1] == water_src,
                     f'lava->{sstr(s1[0])} water={sstr(s1[1])}')
        s2 = obs['s2']
        checks.check('cobblestone.flowing_lava_water_side',
                     s2[0] == cobble and s2[1] == water_src,
                     f'lava->{sstr(s2[0])} water={sstr(s2[1])}')
        s3 = obs['s3']
        checks.check('obsidian.water_above_lava_source',
                     s3[0] == obsidian and s3[1] == water_src,
                     f'lava->{sstr(s3[0])} above={sstr(s3[1])}')
        s4 = obs['s4']
        checks.check('stone.lava_above_water',
                     s4[0] == stone and s4[1] == lava_src,
                     f'water->{sstr(s4[0])} lava={sstr(s4[1])}')
        s5 = obs['s5']
        checks.check('basalt.soul_soil_blue_ice',
                     s5[0] == basalt and s5[1] == dflt('soul_soil')
                     and s5[2] == dflt('blue_ice'),
                     f'lava->{sstr(s5[0])} soul={sstr(s5[1])} ice={sstr(s5[2])}')
        s6 = obs['s6']
        gap_water = s6[1] != air and s6[1] != lava_src and s6[1] != obsidian
        checks.check('obsidian.lava_source_adjacent_flowing_water',
                     s6[0] == obsidian and gap_water and s6[2] == water_src,
                     f'src={sstr(s6[0])} gap={sstr(s6[1])} water={sstr(s6[2])}')
        s7 = obs['s7']
        checks.check('stone.flowing_lava_above_water',
                     s7[0] == stone and s7[1] == lava_flow,
                     f'water->{sstr(s7[0])} lava={sstr(s7[1])}')
        s10 = obs['s10']
        checks.check('no_reaction.separated_by_wall',
                     s10[0] == lava_src and s10[1] == stone and s10[2] == water_src,
                     f'lava={sstr(s10[0])} wall={sstr(s10[1])} water={sstr(s10[2])}')
        s8 = obs['s8']
        checks.check('obsidian.water_falls_onto_lava_source',
                     s8[0] == obsidian and s8[2] == water_src,
                     f'lava->{sstr(s8[0])} above={sstr(s8[1])} src={sstr(s8[2])}')
        s9 = obs['s9']
        checks.check('grass.fades_under_roof',
                     s9[0] == dirt and s9[1] == stone and s9[2] == grass,
                     f'roofed={sstr(s9[0])} roof={sstr(s9[1])} open={sstr(s9[2])} '
                     f'open_neighbor_dirt={sstr(s9[3])}')
        checks.check('grass.open_sky_stays_grass', s9[2] == grass, sstr(s9[2]))

        lib.mc_worldplay_shutdown()
        lib.mc_world_updates_shutdown()
        lib.mc_store_destroy(store)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    print(f'[fluids2-probe] RESULT {"PASS" if checks.fails == 0 else "FAIL"} '
          f'({checks.n - checks.fails}/{checks.n} checks passed)')
    return 0 if checks.fails == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
