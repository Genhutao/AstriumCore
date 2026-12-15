#!/usr/bin/env python3
"""Independent verification for worldplay P0 fixes (world2, read-only on fixture).

Covers P0-1 lava, P0-2 fire consumes fuel, P0-3 leaves distance propagation,
P0-4 stacked gravity landing, P0-6 crop support, P0-7 infinite water, plus an
observer/broadcast count proving writes go through blockupdates observers.

Scratch area: chunk (0,0), x 2..14, z 2..14, y 195..216 (floor at y=195);
snapshot + restore. Uses a temp copy of the world fixture; never writes it.

Run (from worktree root, after building the bridge):
    python tools/server-bench/worldsim_p0_verify.py [--dll PATH] [--mode fast|production]

Default mode `fast` sets MCCHAJIAN_WORLDSIM_FAST=1 before worldplay init so
random-tick driven behaviours (fire fuel, leaf decay) run at the probe-accelerated
rate. `production` runs without that env (checks only deterministic behaviour plus
non-accelerated sanity).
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
        print(f'[w2verify] {name:36s} {"PASS" if ok else "FAIL"}  {detail}')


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
    print(f'[w2verify] dll={dll} region={region} mode={args.mode}')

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
        'mc_world_updates_stats': (None, [P]),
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

    bname = {n: lib.mc_reg_find_block(n.encode()) for n in [
        'air', 'stone', 'water', 'lava', 'sand', 'gravel', 'oak_planks', 'oak_log',
        'oak_leaves', 'wheat', 'dirt', 'farmland', 'fire', 'torch', 'grass_block',
        'oak_sapling', 'red_concrete_powder']}
    for n in ('water', 'lava', 'sand', 'oak_leaves', 'wheat', 'farmland', 'fire',
              'oak_planks', 'oak_log', 'dirt', 'torch'):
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

    # Expected property states (all properties supplied explicitly).
    water_states = {L: state_of('water', level=L) for L in range(16)}
    lava_states = {L: state_of('lava', level=L) for L in range(16)}
    lava_state_level = {v: k for k, v in lava_states.items()}
    leaves_states = {
        d: state_of('oak_leaves', distance=d, persistent='false', waterlogged='false')
        for d in range(1, 8)
    }
    leaves_state_dist = {v: k for k, v in leaves_states.items()}
    air = 0

    GET_CB = ct.CFUNCTYPE(U, P, I, I, I)
    SET_CB = ct.CFUNCTYPE(I, P, I, I, I, U)
    OBS_CB = ct.CFUNCTYPE(None, P, I, I, I, U, U)

    class Iface(ct.Structure):
        _fields_ = [('ctx', P), ('get_state', GET_CB), ('set_state', SET_CB)]

    holder = {'store': None}
    obs_stats = {'calls': 0, 'writes': 0, 'blocks': set(), 'recheck': 0}

    def _get(ctx, x, y, z):
        return lib.mc_store_get(holder['store'], x, y, z)

    def _set(ctx, x, y, z, st):
        return 1 if lib.mc_store_apply_silent(holder['store'], x, y, z, st) != 0 else 0

    def _obs(ctx, x, y, z, old, new):
        obs_stats['calls'] += 1
        if old != new:
            obs_stats['writes'] += 1
            obs_stats['blocks'].add(lib.mc_reg_block_of_state(new))
        else:
            obs_stats['recheck'] += 1

    c_get, c_set, c_obs = GET_CB(_get), SET_CB(_set), OBS_CB(_obs)
    iface = Iface(None, c_get, c_set)

    checks = Checks()
    tmp = tempfile.mkdtemp(prefix='w2verify-')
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
        checks.check('init.worldplay', wrc == 0, f'rc={wrc} rules={lib.mc_world_updates_rule_count()}')

        # ---- scratch area snapshot + clear + floor ----
        X0, X1, Z0, Z1, Y0, Y1 = 2, 14, 2, 14, 195, 216
        saved = {}
        for y in range(Y0, Y1 + 1):
            for z in range(Z0, Z1 + 1):
                for x in range(X0, X1 + 1):
                    saved[(x, y, z)] = lib.mc_store_get(store, x, y, z)
                    lib.mc_store_apply_silent(store, x, y, z, air)
        stone = dflt('stone')
        for z in range(Z0, Z1 + 1):
            for x in range(X0, X1 + 1):
                lib.mc_store_apply_silent(store, x, 195, z, stone)

        def put(x, y, z, st):
            lib.mc_store_apply_silent(store, x, y, z, st)

        def get(x, y, z):
            return lib.mc_store_get(store, x, y, z)

        def notify(x, y, z, st):
            lib.mc_world_updates_notify(x, y, z, 0, st)

        # ---- scene setup (all notifications before the tick loop) ----
        # P0-4: 3 stacked sand at x=4, z=2 (floor y=195 -> land 196,197,198)
        sand = dflt('sand')
        for y in (205, 206, 207):
            put(4, y, 2, sand)
            notify(4, y, 2, sand)

        # P0-7: infinite water in a 3x1 stone basin: sources at (4,196,5) and (6,196,5);
        # middle (5,196,5) air. Basin walls at y=196 (z=4/z=6 x=3..7, x=3/x=7 z=4..6)
        # keep water from flooding the other scenes.
        for x in range(3, 8):
            put(x, 196, 4, stone)
            put(x, 196, 6, stone)
        for z in range(4, 7):
            put(3, 196, z, stone)
            put(7, 196, z, stone)
        wsrc = water_states[0]
        put(4, 196, 5, wsrc)
        notify(4, 196, 5, wsrc)
        put(6, 196, 5, wsrc)
        notify(6, 196, 5, wsrc)

        # P0-3: log at (4,196,7); default leaves (distance=7) at x=5,6,7; isolated at x=10
        log_st = dflt('oak_log')
        leaf_st = dflt('oak_leaves')
        assert leaf_st in leaves_state_dist, sstr(leaf_st)
        put(4, 196, 7, log_st)
        notify(4, 196, 7, log_st)
        for x in (5, 6, 7):
            put(x, 196, 7, leaf_st)
            notify(x, 196, 7, leaf_st)
        put(10, 196, 7, leaf_st)
        notify(10, 196, 7, leaf_st)

        # P0-1: lava: row source at (4,196,9) on floor; falling source at (12,198,9)
        lsrc = lava_states[0]
        put(4, 196, 9, lsrc)
        notify(4, 196, 9, lsrc)
        put(12, 198, 9, lsrc)
        notify(12, 198, 9, lsrc)

        # P0-2: fire + planks row x=3..9 (gap at 6 = fire), z=12, y=196
        planks = dflt('oak_planks')
        for x in (3, 4, 5, 7, 8, 9):
            put(x, 196, 12, planks)
        fire_st = state_of('fire', age=0)
        put(6, 196, 12, fire_st)
        notify(6, 196, 12, fire_st)

        # P0-6: crops: dirt+wheat at (10,196..197,4); farmland+wheat at (12,..,4);
        # farmland+wheat at (14,..,4) (support later removed)
        dirt = dflt('dirt')
        farm = dflt('farmland')
        wheat = dflt('wheat')
        put(10, 196, 4, dirt)
        put(10, 197, 4, wheat)
        notify(10, 197, 4, wheat)
        put(12, 196, 4, farm)
        put(12, 197, 4, wheat)
        notify(12, 197, 4, wheat)
        put(14, 196, 4, farm)
        put(14, 197, 4, wheat)
        notify(14, 197, 4, wheat)

        # ---- tick loop with observation points ----
        TOTAL = 180
        obs = {}
        for t in range(0, TOTAL + 1):
            lib.mc_world_updates_tick(t, ct.byref(iface), c_obs, None)
            lib.mc_worldplay_tick(t, store)
            if t == 20:
                obs['gravity'] = [get(4, y, 2) for y in range(196, 200)]
                obs['gravity_old'] = [get(4, y, 2) for y in (205, 206, 207)]
                obs['water_mid'] = get(5, 196, 5)
                # support removal for crop test at x=14
                lib.mc_store_apply_silent(store, 14, 196, 4, air)
                notify(14, 196, 4, farm)
            if t == 25:
                obs['leaf5'] = get(5, 196, 7)
                obs['leaf6'] = get(6, 196, 7)
                obs['leaf7'] = get(7, 196, 7)
                # remove log -> distance should climb to 7 then decay
                lib.mc_store_apply_silent(store, 4, 196, 7, air)
                notify(4, 196, 7, log_st)
            if t == 55:
                # record leaf decay before the z=9 lava row reaches z=7 (~t=90)
                obs['leaves_after_remove'] = (get(5, 196, 7), get(6, 196, 7), get(7, 196, 7))
            if t == 40:
                obs['lava40'] = (get(5, 196, 9), get(6, 196, 9),
                                 get(12, 197, 9), get(12, 196, 9))
            if t == 70:
                obs['lava70'] = (get(6, 196, 9), get(12, 196, 9), get(5, 196, 9))
            if t == 100:
                obs['lava100'] = (get(7, 196, 9), get(8, 196, 9), get(6, 196, 9))
            if t == 30:
                obs['crop_dirt'] = get(10, 197, 4)
                obs['crop_farm'] = get(12, 197, 4)
                obs['crop_removed'] = get(14, 197, 4)

        # ---- P0-4 stacked gravity ----
        g = obs['gravity']
        old = obs['gravity_old']
        ok = (g[0] == sand and g[1] == sand and g[2] == sand and g[3] == air
              and all(s == air for s in old))
        checks.check('P0-4.gravity_stack_3', ok,
                     f'landed={[sstr(s) for s in g]} old={[sstr(s) for s in old]}')

        # ---- P0-7 infinite water ----
        checks.check('P0-7.infinite_water_source', obs['water_mid'] == wsrc,
                     f'middle={sstr(obs["water_mid"])}')

        # ---- P0-3 leaves distance ----
        d5 = leaves_state_dist.get(obs['leaf5'])
        ok_near = (d5 is not None and 1 <= d5 <= 6 and obs['leaf6'] != air and obs['leaf7'] != air)
        la = obs['leaves_after_remove']
        ok_after = (la[0] == air and la[1] == air and la[2] == air)
        iso_air = get(10, 196, 7) == air
        checks.check('P0-3.leaves_near_log_recalc', ok_near,
                     f'leaf@5={sstr(obs["leaf5"])} dist={d5} leaf@6={sstr(obs["leaf6"])} leaf@7={sstr(obs["leaf7"])}')
        # NOTE: evaluated at t=55 (before z=9 lava reaches z=7 at ~t=90; afterwards the
        # decayed cells are legitimately filled by lava).
        checks.check('P0-3.leaves_decay_after_log_removed', ok_after and iso_air,
                     f'at_t55_after_log_removed={[sstr(s) for s in la]} isolated={sstr(get(10,196,7))}')

        # ---- P0-1 lava ----
        l40 = obs['lava40']
        l70 = obs['lava70']
        l100 = obs['lava100']
        lov = lambda st: (lava_state_level.get(st), sstr(st))
        ok40 = (l40[0] == lava_states[2] and l40[1] == air
                and l40[2] == lava_states[8] and l40[3] == air)
        ok70 = (l70[0] == lava_states[4] and l70[1] == lava_states[8])
        ok100 = (l100[0] == lava_states[6] and l100[1] == air)
        checks.check('P0-1.lava_slow_horizontal', ok40 and ok70 and ok100,
                     f't40={[lov(s) for s in l40]} t70={[lov(s) for s in l70]} t100={[lov(s) for s in l100]}')
        checks.check('P0-1.lava_falling_level8', obs['lava40'][2] == lava_states[8] and
                     l70[1] == lava_states[8],
                     f'(12,197,9)@40={sstr(obs["lava40"][2])} (12,196,9)@70={sstr(l70[1])}')

        # ---- P0-2 fire consumes fuel ----
        remaining_planks = [x for x in (3, 4, 5, 7, 8, 9) if get(x, 196, 12) == planks]
        fires_left = []
        for y in range(196, 203):
            for z in range(11, 15):
                for x in range(2, 13):
                    if lib.mc_reg_block_of_state(get(x, y, z)) == bname['fire']:
                        fires_left.append((x, y, z))
        burned = 6 - len(remaining_planks)
        checks.check('P0-2.fire_consumes_planks', burned >= 1,
                     f'planks_remaining={remaining_planks} burned={burned}/6')
        checks.check('P0-2.fire_burns_out', len(fires_left) == 0, f'fires_left={fires_left[:5]}')

        # ---- P0-6 crop support ----
        cd, cf, cr = obs['crop_dirt'], obs['crop_farm'], obs['crop_removed']
        checks.check('P0-6.crop_pops_on_dirt', cd == air,
                     f'wheat@dirt={sstr(cd)}')
        checks.check('P0-6.crop_survives_on_farmland', lib.mc_reg_block_of_state(cf) == bname['wheat'],
                     f'wheat@farmland={sstr(cf)}')
        checks.check('P0-6.crop_pops_when_farmland_removed', cr == air,
                     f'wheat@removed_farmland={sstr(cr)}')

        # ---- observer / broadcast proof ----
        required = {bname['sand'], bname['water'], bname['fire']}
        seen = obs_stats['blocks'] & required
        checks.check('observer.writes_through_observer',
                     obs_stats['writes'] > 0 and required <= obs_stats['blocks'],
                     f'calls={obs_stats["calls"]} writes={obs_stats["writes"]} '
                     f'recheck={obs_stats["recheck"]} required_blocks_seen={len(seen)}/3 '
                     f'distinct_written_blocks={len(obs_stats["blocks"])}')

        # stats (for the report)
        class St(ct.Structure):
            _fields_ = [('notified', U64), ('applied', U64), ('scheduled', U64),
                        ('dropped', U64), ('pending', U)]
        st = St()
        lib.mc_world_updates_stats(ct.byref(st))
        print(f'[w2verify] engine stats: notified={st.notified} applied={st.applied} '
              f'scheduled={st.scheduled} dropped={st.dropped} pending={st.pending}')
        print(f'[w2verify] observer: calls={obs_stats["calls"]} writes={obs_stats["writes"]} '
              f'recheck={obs_stats["recheck"]}')

        # restore
        for (x, y, z), old_st in saved.items():
            if get(x, y, z) != old_st:
                lib.mc_store_apply_silent(store, x, y, z, old_st)
        lib.mc_worldplay_shutdown()
        lib.mc_world_updates_shutdown()
        lib.mc_store_destroy(store)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    print(f'[w2verify] RESULT {"PASS" if checks.fails == 0 else "FAIL"} '
          f'({checks.n - checks.fails}/{checks.n} checks passed, mode={args.mode})')
    return 0 if checks.fails == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
