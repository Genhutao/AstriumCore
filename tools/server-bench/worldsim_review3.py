#!/usr/bin/env python3
"""Read-only review of worldplay sapling/grass/light patch (worldsim review3, kept as regression)."""
import ctypes as ct
import os
from pathlib import Path
import shutil
import tempfile

ROOT = Path(__file__).resolve().parents[2]
DLL = ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_bridge.dll'
REGION = Path('J:/MC-chajian/fixtures/world-20261209/region')
if not REGION.is_dir():
    REGION = Path('J:/AstriumCore/fixtures/world-20261209/region')


def main():
    os.environ['MCCHAJIAN_WORLDSIM_FAST'] = '1'
    lib = ct.CDLL(str(DLL))
    P, I, S, U, U64 = ct.c_void_p, ct.c_int, ct.c_char_p, ct.c_uint32, ct.c_uint64
    sig = {
        'mc_store_create': (P, []), 'mc_store_destroy': (None, [P]),
        'mc_store_load_region': (I, [P, S, I, I, I, I, P]),
        'mc_store_get': (U, [P, I, I, I]),
        'mc_store_apply_silent': (I, [P, I, I, I, U]),
        'mc_world_updates_init': (I, [U]),
        'mc_world_updates_tick': (U, [U64, P, P, P]),
        'mc_world_updates_notify': (I, [I, I, I, U, U]),
        'mc_worldplay_init': (I, [P]), 'mc_worldplay_tick': (None, [U64, P]),
        'mc_worldplay_shutdown': (None, []),
        'mc_reg_find_block': (ct.c_int32, [S]),
        'mc_reg_block_default_state': (U, [U]),
        'mc_reg_block_of_state': (U, [U]),
        'mc_reg_state_of': (U, [P, P, P, U]),
        'mc_reg_state_string': (I, [U, ct.c_char_p, ct.c_size_t]),
    }
    for n, (r, a) in sig.items():
        f = getattr(lib, n)
        f.restype, f.argtypes = r, a
    names = ['air', 'stone', 'sand', 'water', 'oak_sapling', 'oak_log', 'oak_leaves',
             'wheat', 'dirt', 'farmland', 'grass_block', 'oak_planks']
    bn = {n: lib.mc_reg_find_block(n.encode()) for n in names}

    def dflt(n):
        return lib.mc_reg_block_default_state(bn[n])

    def state_of(n, **p):
        keys = (ct.c_char_p * len(p))(*[k.encode() for k in p])
        vals = (ct.c_char_p * len(p))(*[str(v).encode() for v in p.values()])
        return lib.mc_reg_state_of(bn[n], keys, vals, len(p))

    def sstr(st):
        buf = ct.create_string_buffer(128)
        lib.mc_reg_state_string(st, buf, 128)
        return buf.value.decode()

    def nm(st):
        b = lib.mc_reg_block_of_state(st)
        for n, v in bn.items():
            if v == b:
                return n
        return f'#{b}'

    GET = ct.CFUNCTYPE(U, P, I, I, I)
    SET = ct.CFUNCTYPE(I, P, I, I, I, U)
    h = {}

    class Iface(ct.Structure):
        _fields_ = [('ctx', P), ('get_state', GET), ('set_state', SET)]

    cg = GET(lambda c, x, y, z: lib.mc_store_get(h['s'], x, y, z))
    cs = SET(lambda c, x, y, z, st: 1 if lib.mc_store_apply_silent(h['s'], x, y, z, st) != 0 else 0)
    iface = Iface(None, cg, cs)
    tmp = tempfile.mkdtemp(prefix='ws-rev3-')
    try:
        dst = Path(tmp) / 'r'
        dst.mkdir()
        for m in REGION.glob('r.*.mca'):
            shutil.copy2(m, dst / m.name)
        store = lib.mc_store_create()
        h['s'] = store
        assert lib.mc_store_load_region(store, os.fsencode(str(dst)), 0, 0, 1, 1, None) == 0
        assert lib.mc_world_updates_init(65536) == 0
        assert lib.mc_worldplay_init(store) == 0
        t = {'t': 0}

        def get(x, y, z):
            return lib.mc_store_get(store, x, y, z)

        def put(x, y, z, st, notify=True):
            lib.mc_store_apply_silent(store, x, y, z, st)
            if notify:
                lib.mc_world_updates_notify(x, y, z, 0, st)

        def step(n=1):
            for _ in range(n):
                t['t'] += 1
                lib.mc_world_updates_tick(t['t'], ct.byref(iface), None, None)
                lib.mc_worldplay_tick(t['t'], store)

        def clear(y0=195, h_=40):
            for y in range(y0, y0 + h_):
                for x in range(16):
                    for z in range(16):
                        lib.mc_store_apply_silent(store, x, y, z, 0)
            step(3)

        def floor():
            for x in range(16):
                for z in range(16):
                    lib.mc_store_apply_silent(store, x, 195, z, dflt('stone'))

        # 1) sapling on stone -> pops
        clear(); floor()
        put(4, 196, 4, dflt('oak_sapling'))
        step(5)
        print('1 sapling_on_stone(5t):', nm(get(4, 196, 4)), '(expect air)')

        # 2) sapling on dirt, open sky -> grows tree (fast watch)
        clear(); floor()
        put(4, 196, 4, dflt('dirt'))
        put(4, 197, 4, dflt('oak_sapling'))
        step(80)
        logs = sum(1 for y in range(197, 208) if nm(get(4, y, 4)) == 'oak_log')
        leaves = sum(1 for x in range(2, 7) for z in range(2, 7) for y in range(197, 208)
                     if nm(get(x, y, z)) == 'oak_leaves')
        print(f'2 sapling_on_dirt_open_sky(80t): logs={logs} leaves={leaves} (expect logs>=4 leaves>0)')

        # 2b) sapling on grass_block -> grows tree
        clear(); floor()
        put(4, 196, 4, dflt('grass_block'))
        put(4, 197, 4, dflt('oak_sapling'))
        step(80)
        logs2 = sum(1 for y in range(197, 208) if nm(get(4, y, 4)) == 'oak_log')
        print(f'2b sapling_on_grass(80t): logs={logs2} (expect >=4)')

        # 3) sapling on dirt under stone roof (y=199 stone; air y=198) -> no growth
        clear(); floor()
        put(4, 196, 4, dflt('dirt'))
        put(4, 197, 4, dflt('oak_sapling'))
        put(4, 199, 4, dflt('stone'))
        step(60)
        st3 = get(4, 197, 4)
        print('3 sapling_under_roof(60t):', sstr(st3), '(expect oak_sapling[stage=0], not tree)')

        # 4) wheat on farmland under stone roof -> no growth; open sky -> grows
        clear(); floor()
        put(4, 196, 4, dflt('farmland'))
        put(4, 197, 4, state_of('wheat', age=0))
        put(4, 199, 4, dflt('stone'))
        put(8, 196, 4, dflt('farmland'))
        put(8, 197, 4, state_of('wheat', age=0))
        step(40)
        print('4 wheat_roofed(40t):', sstr(get(4, 197, 4)), '| wheat_open:', sstr(get(8, 197, 4)),
              '(expect roofed age=0, open age>0)')

        # 5) grass under roof with adjacent dirt -> no spread; open sky -> spreads
        clear(); floor()
        put(4, 196, 4, dflt('grass_block'))
        put(5, 196, 4, dflt('dirt'))
        put(4, 198, 4, dflt('stone'))  # roof over grass; dirt at x=5 has open sky though
        # also roof the dirt column to prevent spread via target's open sky (target check: only source sky)
        put(5, 198, 4, dflt('stone'))
        put(10, 196, 4, dflt('grass_block'))
        put(11, 196, 4, dflt('dirt'))
        step(40)
        print('5 grass_roofed(40t): grass neighbor=', nm(get(5, 196, 4)), '| open: neighbor=',
              nm(get(11, 196, 4)), '(expect dirt | grass_block)')

        # 6) sapling on farmland (not in dirt tag) -> pops
        clear(); floor()
        put(4, 196, 4, dflt('farmland'))
        put(4, 197, 4, dflt('oak_sapling'))
        step(5)
        print('6 sapling_on_farmland(5t):', nm(get(4, 197, 4)), '(expect air; soil excludes farmland)')

        # 7) grass covered by stone directly above -> does it turn to dirt? (not required; record)
        clear(); floor()
        put(4, 196, 4, dflt('grass_block'))
        put(4, 197, 4, dflt('stone'))
        step(30)
        print('7 grass_covered(30t):', nm(get(4, 196, 4)), '(record: current impl keeps grass)')

        lib.mc_worldplay_shutdown()
        lib.mc_world_updates_shutdown()
        lib.mc_store_destroy(store)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


if __name__ == '__main__':
    main()
