#!/usr/bin/env python3
"""World simulation (worldplay) probe: fluid / gravity / random ticks / fire.

Loads the native bridge DLL, loads a temporary copy of the world fixture into a
fresh chunk store, then:

  1. prints the registry properties worldplay relies on (independent ctypes read);
  2. runs the C++ self-check ``mc_worldplay_probe_run(store)`` which builds a
     scratch scene high above chunk (0,0), advances ~145 ticks through the real
     blockupdates engine and prints one ``[worldplay-probe] ... PASS/FAIL`` line
     per behavior (water/falling/infinite source, sand/gravel/3-stack gravity,
     wheat on farmland + pop on dirt, oak tree, leaf distance/decay, grass
     spread, fire age/burn/spread, lava 30-tick 2/4/6 + falling, observer count);
     the probe explicitly enables random-tick acceleration (watch hot list +
     short fire tick) and restores production defaults afterwards;
  3. checks the C API is safe after shutdown (tick becomes a no-op).

Usage (from the repository root, after building the bridge):
    python tools/server-bench/worldsim_probe.py [bridge.dll] [region_dir]

Defaults:
    bridge.dll  = build/native/msvc-x64-rel/mcchajian_bridge.dll
    region_dir  = <repo>/fixtures/world-20261209/region, falling back to
                  <main-repo>/fixtures/world-20261209/region for git worktrees
                  that do not carry the (large) region fixture.

All writes happen in a temporary copy; the fixture is never modified.
"""
import ctypes as ct
import os
from pathlib import Path
import shutil
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_DLL = ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_bridge.dll'


def find_region():
    candidates = [
        ROOT / 'fixtures' / 'world-20261209' / 'region',
        # git worktree: main checkout is three levels above the worktree root
        ROOT.parents[2] / 'fixtures' / 'world-20261209' / 'region',
    ]
    for path in candidates:
        if path.is_dir() and any(path.glob('r.*.mca')):
            return path
    return None


def configure(dll_path):
    lib = ct.CDLL(str(dll_path.resolve()))
    ptr, integer, string, u32, u64 = (
        ct.c_void_p, ct.c_int, ct.c_char_p, ct.c_uint32, ct.c_uint64)
    signatures = {
        'mc_store_create': (ptr,),
        'mc_store_destroy': (None, ptr),
        'mc_store_load_region': (integer, ptr, string, integer, integer, integer, integer, ptr),
        'mc_store_get': (u32, ptr, integer, integer, integer),
        'mc_store_apply_silent': (integer, ptr, integer, integer, integer, u32),
        'mc_world_updates_init': (integer, u32),
        'mc_world_updates_ready': (integer,),
        'mc_world_updates_rule_count': (u32,),
        'mc_world_updates_shutdown': (None,),
        'mc_worldplay_init': (integer, ptr),
        'mc_worldplay_tick': (None, u64, ptr),
        'mc_worldplay_shutdown': (None,),
        'mc_worldplay_probe_run': (integer, ptr),
        'mc_reg_find_block': (ct.c_int32, string),
        'mc_reg_block_default_state': (u32, u32),
        'mc_reg_prop_count': (u32, u32),
        'mc_reg_prop_at': (integer, u32, u32, ct.c_void_p),
        'mc_reg_prop_value_name': (string, u32, u32, u32),
    }
    for name, (result, *args) in signatures.items():
        func = getattr(lib, name)
        func.restype, func.argtypes = result, args
    return lib


class PropDesc(ct.Structure):
    _fields_ = [('name', ct.c_char_p), ('num_values', ct.c_uint32)]


def print_registry(lib):
    """Independently read the property layout worldplay depends on."""
    print('[worldsim] registry properties used by worldplay:')
    for name in ('water', 'lava', 'sand', 'gravel', 'red_sand',
                 'black_concrete_powder', 'red_concrete_powder',
                 'wheat', 'carrots', 'potatoes', 'beetroots',
                 'oak_sapling', 'oak_leaves', 'grass_block', 'short_grass',
                 'fire', 'oak_log', 'farmland', 'torch', 'redstone_wire'):
        b = lib.mc_reg_find_block(name.encode())
        if b < 0:
            print(f'  {name:16s} ABSENT')
            continue
        descs = []
        for i in range(lib.mc_reg_prop_count(b)):
            d = PropDesc()
            if lib.mc_reg_prop_at(b, i, ct.byref(d)) == 0:
                vals = [lib.mc_reg_prop_value_name(b, i, v).decode()
                        for v in range(d.num_values)]
                shown = ','.join(vals[:10]) + ('...' if len(vals) > 10 else '')
                descs.append(f'{d.name.decode()}[{shown}]')
        state = lib.mc_reg_block_default_state(b)
        print(f'  {name:16s} block={b:<4d} default_state={state:<5d} props={"; ".join(descs) or "-"}')


def main():
    if len(sys.argv) > 3:
        raise SystemExit(f'Usage: {sys.argv[0]} [bridge.dll] [region_dir]')
    dll_path = Path(sys.argv[1]) if len(sys.argv) > 1 else DEFAULT_DLL
    if not dll_path.is_file():
        raise SystemExit(f'bridge DLL not found: {dll_path} (build with '
                         'scripts/build-native.ps1 -Preset msvc-x64-rel)')
    region = Path(sys.argv[2]) if len(sys.argv) > 2 else find_region()
    if region is None or not region.is_dir():
        raise SystemExit('world fixture region dir not found; pass it as the 2nd argument')

    print(f'[worldsim] dll={dll_path}')
    print(f'[worldsim] region={region}')
    lib = configure(dll_path)
    failures = 0

    for sym in ('mc_worldplay_init', 'mc_worldplay_tick', 'mc_worldplay_shutdown',
                'mc_worldplay_probe_run'):
        ok = hasattr(lib, sym)
        print(f'[worldsim] export {sym:24s} {"PASS" if ok else "FAIL"}')
        failures += 0 if ok else 1

    print_registry(lib)

    with tempfile.TemporaryDirectory(prefix='worldsim-probe-') as tmp:
        world = Path(tmp) / 'world'
        dst_region = world / 'region'
        dst_region.mkdir(parents=True)
        for mca in region.glob('r.*.mca'):
            shutil.copy2(mca, dst_region / mca.name)

        store = lib.mc_store_create()
        if not store:
            raise SystemExit('[worldsim] mc_store_create failed')
        rc = lib.mc_store_load_region(store, os.fsencode(dst_region), 0, 0, 2, 2, None)
        if rc != 0:
            print(f'[worldsim] mc_store_load_region rc={rc} FAIL')
            lib.mc_store_destroy(store)
            raise SystemExit(1)
        print('[worldsim] store loaded region [0,2)x[0,2)')

        rc = lib.mc_world_updates_init(65536)
        ok = rc == 0
        print(f'[worldsim] engine init           {"PASS" if ok else "FAIL"} rc={rc}')
        failures += 0 if ok else 1
        rc = lib.mc_worldplay_init(store)
        ok = rc == 0
        print(f'[worldsim] worldplay init        {"PASS" if ok else "FAIL"} rc={rc}')
        failures += 0 if ok else 1
        if ok:
            print(f'[worldsim] blockupdates rules registered = {lib.mc_world_updates_rule_count()}')

        # ---- C++ self-check probe (builds scratch scene, runs ~65 ticks) ----
        print('[worldsim] --- mc_worldplay_probe_run ---')
        probe_rc = lib.mc_worldplay_probe_run(store)
        ok = probe_rc == 0
        print(f'[worldsim] mc_worldplay_probe_run {"PASS" if ok else "FAIL"} rc={probe_rc}')
        failures += 0 if ok else 1

        # ---- C API lifecycle sanity after probe ----
        lib.mc_worldplay_tick(1000000, store)  # post-probe tick must not crash
        lib.mc_worldplay_shutdown()
        lib.mc_worldplay_tick(1000001, store)  # tick after shutdown = safe no-op
        print('[worldsim] post-shutdown tick    PASS (no crash)')

        lib.mc_world_updates_shutdown()
        lib.mc_store_destroy(store)

    print(f'[worldsim-probe] RESULT {"PASS" if failures == 0 else "FAIL"} '
          f'({failures} failure(s))')
    return 0 if failures == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
