#!/usr/bin/env python3
"""Offline probe for container round 1 (task-190): hopper / dispenser / dropper.

Loads the native bridge DLL, loads a temp copy of the world fixture into a fresh
chunk store, then drives ``mc_container_tick(store)`` deterministically (no host,
no client, no JVM) over scratch blocks high above chunk (0,0):

  * chest -> hopper -> chest chain, 8gt cadence, counts at every stage;
  * hopper idle / full destination / unstackable / stacking / pull-from-above;
  * hopper powered stop (enabled=false) and resume;
  * hopper pulls item entities above (split stack 2 -> 1 + remaining 1);
  * dropper: 4gt delayed drop toward facing, redstone triggered state, into chest;
  * dispenser: places block item into replaceable facing cell, falls back to drop
    when target is occupied, drops non-block items; triggered state edge;
  * slot helper roundtrip/validation; item entity views checked via itemdrop API.

Run (from the worktree root, after building the bridge):
    python tools/server-bench/container_hopper_probe.py [bridge.dll]

Everything happens in a temp fixture copy; the fixture is never modified.
"""
import ctypes as ct
import os
from pathlib import Path
import shutil
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_DLL = ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_bridge.dll'
FIXTURE_CANDIDATES = [
    Path('J:/MC-chajian/fixtures/world-20261209/region'),
    ROOT / 'fixtures' / 'world-20261209' / 'region',
    ROOT.parents[2] / 'fixtures' / 'world-20261209' / 'region',
]


class Checks:
    def __init__(self):
        self.fails = 0
        self.n = 0

    def check(self, name, ok, detail=''):
        self.n += 1
        if not ok:
            self.fails += 1
        print(f'[container-probe] {name:38s} {"PASS" if ok else "FAIL"}  {detail}')


class ItemView(ct.Structure):
    _fields_ = [
        ('slot', ct.c_int32), ('entity_id', ct.c_uint32), ('item_id', ct.c_int32),
        ('count', ct.c_int32), ('x', ct.c_double), ('y', ct.c_double), ('z', ct.c_double),
        ('health', ct.c_double), ('pickup_delay', ct.c_uint32), ('age_ticks', ct.c_uint32),
        ('flags', ct.c_uint32), ('nbt_len', ct.c_uint32), ('thrower_entity_id', ct.c_uint32),
        ('vx', ct.c_double), ('vy', ct.c_double), ('vz', ct.c_double),
    ]


def find_region():
    for p in FIXTURE_CANDIDATES:
        if p.is_dir() and any(p.glob('r.*.mca')):
            return p
    return None


def configure(dll):
    lib = ct.CDLL(str(dll.resolve()))
    P, I, S, U, U64, D = (ct.c_void_p, ct.c_int, ct.c_char_p, ct.c_uint32, ct.c_uint64,
                          ct.c_double)
    sig = {
        'mc_store_create': (P, []),
        'mc_store_destroy': (None, [P]),
        'mc_store_load_region': (I, [P, S, I, I, I, I, P]),
        'mc_store_get': (U, [P, I, I, I]),
        'mc_store_set': (I, [P, I, I, I, U]),
        'mc_store_commit': (I, [P]),
        'mc_store_apply_silent': (I, [P, I, I, I, U]),
        'mc_store_has_chunk': (I, [P, I, I]),
        'mc_container_tick': (I, [P]),
        'mc_container_set_slot': (I, [P, I, I, I, I, S, I]),
        'mc_container_get_slot': (I, [P, I, I, I, I, S, I, ct.POINTER(I)]),
        'mc_reg_find_block': (ct.c_int32, [S]),
        'mc_reg_block_default_state': (U, [U]),
        'mc_reg_state_of': (U, [U, ct.POINTER(S), ct.POINTER(S), U]),
        'mc_reg_state_string': (I, [U, S, ct.c_size_t]),
        'mc_reg_block_of_state': (U, [U]),
        'furnace_item_id_by_name': (I, [S]),
        'furnace_item_name_by_id': (S, [I]),
        'mc_itemdrop_ensure_init': (None, []),
        'mc_itemdrop_spawn': (I, [P, D, D, D, I, I]),
        'mc_itemdrop_despawn': (I, [I]),
        'mc_itemdrop_active_count': (I, []),
        'mc_itemdrop_active_slots': (U, [ct.POINTER(ct.c_int32), U]),
        'mc_itemdrop_view_at': (I, [I, ct.POINTER(ItemView)]),
        'mc_itemdrop_capacity': (U, []),
    }
    for name, (res, args) in sig.items():
        f = getattr(lib, name)
        f.restype, f.argtypes = res, args
    return lib


def main():
    dll = Path(sys.argv[1]) if len(sys.argv) > 1 else DEFAULT_DLL
    region = find_region()
    if not dll.is_file():
        raise SystemExit(f'bridge DLL not found: {dll}')
    if region is None:
        raise SystemExit('fixture region not found')
    print(f'[container-probe] dll={dll}')
    print(f'[container-probe] region={region}')
    lib = configure(dll)
    ck = Checks()
    lib.mc_itemdrop_ensure_init()

    # ---- registry helpers -------------------------------------------------
    def blk(name):
        b = lib.mc_reg_find_block(name.encode())
        assert b >= 0, name
        return b

    def dflt(name):
        return lib.mc_reg_block_default_state(blk(name))

    def state_of(name, pairs):
        b = blk(name)
        keys = (ct.c_char_p * len(pairs))(*[k.encode() for k, _ in pairs])
        vals = (ct.c_char_p * len(pairs))(*[v.encode() for _, v in pairs])
        return lib.mc_reg_state_of(b, keys, vals, len(pairs))

    def sstr(st):
        buf = ct.create_string_buffer(128)
        lib.mc_reg_state_string(st, buf, 128)
        return buf.value.decode()

    def item_id(name):
        i = lib.furnace_item_id_by_name(name.encode())
        assert i > 0, name
        return i

    Q = lambda *xs: xs  # tuple shorthand

    # Block states used below (property order = registry declaration order).
    STONE = dflt('stone')
    REDSTONE_BLOCK = dflt('redstone_block')
    CHEST = dflt('chest')
    HOPPER_DOWN = state_of('hopper', [('enabled', 'true'), ('facing', 'down')])
    HOPPER_EAST = state_of('hopper', [('enabled', 'true'), ('facing', 'east')])
    DROPPER_EAST = state_of('dropper', [('facing', 'east'), ('triggered', 'false')])
    DISPENSER_EAST = state_of('dispenser', [('facing', 'east'), ('triggered', 'false')])
    STONE_ITEM = item_id('minecraft:stone')
    PICK_ITEM = item_id('minecraft:diamond_pickaxe')
    DIAMOND_ITEM = item_id('minecraft:diamond')

    tmp = tempfile.mkdtemp(prefix='container-probe-')
    try:
        dst = Path(tmp) / 'region'
        dst.mkdir()
        for mca in region.glob('r.*.mca'):
            shutil.copy2(mca, dst / mca.name)
        store = lib.mc_store_create()
        assert store and lib.mc_store_load_region(
            store, os.fsencode(str(dst)), 0, 0, 2, 2, None) == 0
        assert lib.mc_store_has_chunk(store, 0, 0) == 1

        # ---- scratch area -------------------------------------------------
        X0, X1, Z0, Z1, Y0, Y1 = 2, 14, 2, 14, 240, 262
        for y in range(Y0, Y1 + 1):
            for z in range(Z0, Z1 + 1):
                for x in range(X0, X1 + 1):
                    lib.mc_store_apply_silent(store, x, y, z, 0)
        # Floor at y=240 (stone) so dropped items rest visually; not required by logic.
        for z in range(Z0, Z1 + 1):
            for x in range(X0, X1 + 1):
                lib.mc_store_apply_silent(store, x, 240, z, STONE)

        def place(x, y, z, st):
            # Real store write path (commit -> apply_block) so BE lifecycle hooks run.
            assert lib.mc_store_set(store, x, y, z, st) == 1
            assert lib.mc_store_commit(store) == 1

        def get(x, y, z):
            return lib.mc_store_get(store, x, y, z)

        def tick(n=1):
            changes = 0
            for _ in range(n):
                changes += lib.mc_container_tick(store)
            return changes

        def set_slot(x, y, z, slot, item, count):
            return lib.mc_container_set_slot(store, x, y, z, slot, item.encode() if item else None,
                                             count)

        def get_slot(x, y, z, slot):
            buf = ct.create_string_buffer(64)
            cnt = ct.c_int(-1)
            rc = lib.mc_container_get_slot(store, x, y, z, slot, buf, 64, ct.byref(cnt))
            if rc != 0:
                return (None, -1, rc)
            return (buf.value.decode(), cnt.value, rc)

        def slot_count(x, y, z, slot):
            return get_slot(x, y, z, slot)[1]

        def active_views():
            cap = max(1, min(1024, int(lib.mc_itemdrop_capacity())))
            arr = (ct.c_int32 * cap)()
            n = lib.mc_itemdrop_active_slots(arr, cap)
            out = []
            for i in range(n):
                v = ItemView()
                # mc_itemdrop_view_at returns 1 on success (0 = invalid/absent slot).
                if lib.mc_itemdrop_view_at(arr[i], ct.byref(v)) > 0:
                    out.append(v)
            return out

        def despawn_all():
            arr = []
            for v in active_views():
                lib.mc_itemdrop_despawn(v.slot)
            return arr

        dflt('hopper')
        ck.check('init.symbols', True,
                 f'hopper={blk("hopper")} dispenser={blk("dispenser")} dropper={blk("dropper")} '
                 f'item_ids stone={STONE_ITEM} pickaxe={PICK_ITEM} diamond={DIAMOND_ITEM}')

        # ===================================================================
        # 1) chest -> hopper -> chest chain, 8gt cadence
        #    upper chest (4,251,4) | hopper (4,250,4) facing down | lower chest (4,249,4)
        # ===================================================================
        place(4, 251, 4, CHEST)
        place(4, 250, 4, HOPPER_DOWN)
        place(4, 249, 4, CHEST)
        assert set_slot(4, 251, 4, 0, 'minecraft:stone', 3) == 0
        # Slot helper sanity: read back + invalid cases.
        s0 = get_slot(4, 251, 4, 0)
        bad_slot = set_slot(4, 251, 4, 27, 'minecraft:stone', 1)
        bad_air = set_slot(2, 260, 2, 0, 'minecraft:stone', 1)
        ck.check('helper.slot_roundtrip', s0[0] == 'minecraft:stone' and s0[1] == 3 and
                 bad_slot < 0 and bad_air < 0,
                 f'slot0={s0[0]}x{s0[1]} bad_slot_rc={bad_slot} air_rc={bad_air}')

        def chain_state():
            return (slot_count(4, 251, 4, 0), slot_count(4, 250, 4, 0), slot_count(4, 249, 4, 0))

        c1 = tick(1)
        s_t1 = chain_state()
        s_t8 = None
        tick(7)
        s_t8 = chain_state()
        tick(1)  # t=9
        s_t9 = chain_state()
        tick(8)  # t=17
        s_t17 = chain_state()
        tick(8)  # t=25
        s_t25 = chain_state()
        ck.check('chain.t1_pull_one', s_t1 == (2, 1, 0) and c1 > 0,
                 f'upper/hopper/lower={s_t1} changes={c1}')
        ck.check('chain.t8_cooldown_holds', s_t8 == (2, 1, 0), f'upper/hopper/lower={s_t8}')
        ck.check('chain.t9_push_and_pull', s_t9 == (1, 1, 1), f'upper/hopper/lower={s_t9}')
        ck.check('chain.t17_second_item_lands', s_t17 == (0, 1, 2), f'upper/hopper/lower={s_t17}')
        ck.check('chain.t25_all_delivered', s_t25 == (0, 0, 3), f'upper/hopper/lower={s_t25}')

        # ===================================================================
        # 2) idle hopper: empty source/target -> 0 changes
        # ===================================================================
        place(6, 251, 4, CHEST)
        place(6, 250, 4, HOPPER_DOWN)
        idle = tick(3)
        ck.check('hopper.idle_noop', idle == 0 and slot_count(6, 250, 4, 0) == 0,
                 f'changes={idle}')

        # ===================================================================
        # 3) full destination: push fails, hopper keeps item; dest untouched
        # ===================================================================
        place(8, 251, 4, CHEST)
        place(8, 250, 4, HOPPER_DOWN)
        place(8, 249, 4, CHEST)
        for s in range(27):
            assert set_slot(8, 249, 4, s, 'minecraft:stone', 64) == 0
        assert set_slot(8, 251, 4, 0, 'minecraft:stone', 1) == 0
        tick(9)
        full_ok = all(slot_count(8, 249, 4, s) == 64 for s in range(27))
        ck.check('hopper.full_dest_blocks_push',
                 full_ok and slot_count(8, 250, 4, 0) == 1 and slot_count(8, 251, 4, 0) == 0,
                 f'dest_full={full_ok} hopper={slot_count(8, 250, 4, 0)} '
                 f'upper={slot_count(8, 251, 4, 0)}')

        # ===================================================================
        # 4) unstackable: diamond pickaxe must not merge with same item (max 1)
        # ===================================================================
        place(10, 251, 4, CHEST)
        place(10, 250, 4, HOPPER_DOWN)
        place(10, 249, 4, CHEST)
        assert set_slot(10, 251, 4, 0, 'minecraft:diamond_pickaxe', 1) == 0
        assert set_slot(10, 249, 4, 0, 'minecraft:diamond_pickaxe', 1) == 0
        tick(9)
        ck.check('hopper.unstackable_no_merge',
                 slot_count(10, 249, 4, 0) == 1 and slot_count(10, 249, 4, 1) == 1 and
                 slot_count(10, 250, 4, 0) == 0,
                 f'dest[0]={slot_count(10, 249, 4, 0)} dest[1]={slot_count(10, 249, 4, 1)} '
                 f'hopper={slot_count(10, 250, 4, 0)}')

        # ===================================================================
        # 5) stacking: dest has stone 63 -> first push fills to 64, next to slot 1
        # ===================================================================
        place(12, 251, 4, CHEST)
        place(12, 250, 4, HOPPER_DOWN)
        place(12, 249, 4, CHEST)
        assert set_slot(12, 251, 4, 0, 'minecraft:stone', 2) == 0
        assert set_slot(12, 249, 4, 0, 'minecraft:stone', 63) == 0
        tick(17)
        ck.check('hopper.stack_to_64_then_next_slot',
                 slot_count(12, 249, 4, 0) == 64 and slot_count(12, 249, 4, 1) == 1 and
                 slot_count(12, 250, 4, 0) == 0,
                 f'dest[0]={slot_count(12, 249, 4, 0)} dest[1]={slot_count(12, 249, 4, 1)} '
                 f'hopper={slot_count(12, 250, 4, 0)}')

        # ===================================================================
        # 6) pull from above + push to side (hopper facing east)
        # ===================================================================
        place(3, 251, 6, CHEST)
        place(3, 250, 6, HOPPER_EAST)
        place(4, 250, 6, CHEST)
        assert set_slot(3, 251, 6, 0, 'minecraft:stone', 1) == 0
        tick(1)
        a = (slot_count(3, 250, 6, 0), slot_count(4, 250, 6, 0))
        tick(8)  # t=9
        b = (slot_count(3, 250, 6, 0), slot_count(4, 250, 6, 0))
        ck.check('hopper.pull_above_push_side', a == (1, 0) and b == (0, 1),
                 f't1 hopper/side={a} t9 hopper/side={b}')

        # ===================================================================
        # 7) powered hopper stops (enabled=false) and resumes when unpowered
        # ===================================================================
        place(8, 251, 6, CHEST)          # source above
        place(8, 250, 6, HOPPER_DOWN)    # no dest below
        place(9, 250, 6, REDSTONE_BLOCK)  # side neighbor: powered
        assert set_slot(8, 251, 6, 0, 'minecraft:stone', 1) == 0
        tick(3)
        st_off = sstr(get(8, 250, 6))
        off_ok = ('enabled=false' in st_off and slot_count(8, 250, 6, 0) == 0 and
                  slot_count(8, 251, 6, 0) == 1)
        place(9, 250, 6, 0)  # remove power
        tick(1)
        st_on = sstr(get(8, 250, 6))
        on_ok = ('enabled=true' in st_on and slot_count(8, 250, 6, 0) == 1 and
                 slot_count(8, 251, 6, 0) == 0)
        ck.check('hopper.powered_stops_enabled_false', off_ok, st_off)
        ck.check('hopper.unpowered_resumes', on_ok, st_on)

        # ===================================================================
        # 8) hopper pulls item entity above (stack 2 split into 1 + rest)
        # ===================================================================
        place(10, 250, 6, HOPPER_DOWN)  # no container above/dest
        spawn_slot = lib.mc_itemdrop_spawn(store, 10.5, 251.2, 6.5, STONE_ITEM, 2)
        assert spawn_slot >= 0
        original, = active_views()
        tick(1)
        views = active_views()
        v_after1 = [(v.count, round(v.x, 2), round(v.y, 2), round(v.z, 2)) for v in views]
        hopper1 = slot_count(10, 250, 6, 0)
        tick(8)  # t=9
        views2 = active_views()
        hopper2 = slot_count(10, 250, 6, 0)
        ck.check('hopper.pulls_item_entity_split',
                 hopper1 == 1 and len(views) == 1 and views[0].count == 1 and
                 views[0].entity_id == original.entity_id and views[0].slot == original.slot and
                 views[0].age_ticks == original.age_ticks and views[0].pickup_delay == original.pickup_delay and
                 abs(views[0].x - 10.5) < 0.01 and abs(views[0].y - 251.2) < 0.01 and
                 hopper2 == 2 and len(views2) == 0,
                 f't1 hopper={hopper1} items={v_after1} t9 hopper={hopper2} items={len(views2)}')
        despawn_all()

        # ===================================================================
        # 9) dropper: 4gt delayed drop to facing (+x), triggered state, edge reset
        # ===================================================================
        place(4, 250, 10, DROPPER_EAST)
        assert set_slot(4, 250, 10, 0, 'minecraft:stone', 1) == 0
        place(4, 251, 10, REDSTONE_BLOCK)  # power above
        tick(3)
        pre = (slot_count(4, 250, 10, 0), len(active_views()), 'triggered=true' in sstr(get(4, 250, 10)))
        tick(1)  # t=4 -> dispense
        views = active_views()
        v = views[0] if views else None
        post = (slot_count(4, 250, 10, 0), len(views),
                v is not None and v.item_id == STONE_ITEM and v.count == 1,
                v is not None and abs(v.x - 5.5) < 0.01 and abs(v.y - 250.5) < 0.01 and
                abs(v.z - 10.5) < 0.01,
                'triggered=true' in sstr(get(4, 250, 10)))
        place(4, 251, 10, 0)  # unpower
        tick(1)
        reset_ok = 'triggered=false' in sstr(get(4, 250, 10))
        ck.check('dropper.4gt_delay_and_drop',
                 pre == (1, 0, True) and post[0] == 0 and post[1] == 1 and post[2] and post[3] and
                 post[4],
                 f't3={pre} t4 slot={post[0]} items={post[1]} id/count/pos_ok='
                 f'{post[2]}/{post[3]} triggered={post[4]}')
        ck.check('dropper.triggered_resets_unpowered', reset_ok, sstr(get(4, 250, 10)))
        despawn_all()

        # ===================================================================
        # 10) dropper into facing chest; only once per power cycle (edge)
        # ===================================================================
        place(6, 250, 10, DROPPER_EAST)
        place(7, 250, 10, CHEST)
        assert set_slot(6, 250, 10, 0, 'minecraft:stone', 2) == 0
        place(6, 251, 10, REDSTONE_BLOCK)
        tick(4)
        a = (slot_count(6, 250, 10, 0), slot_count(7, 250, 10, 0))
        tick(10)  # held powered: no second trigger
        b = (slot_count(6, 250, 10, 0), slot_count(7, 250, 10, 0))
        place(6, 251, 10, 0)
        tick(1)
        place(6, 251, 10, REDSTONE_BLOCK)
        tick(4)
        c = (slot_count(6, 250, 10, 0), slot_count(7, 250, 10, 0))
        ck.check('dropper.inserts_into_facing_chest',
                 a == (1, 1) and b == (1, 1) and c == (0, 2),
                 f't4={a} held14={b} second_cycle={c}')

        # ===================================================================
        # 11) dispenser: places block item; occupied target -> drop fallback;
        #     power cycle re-triggers; triggered state edges
        # ===================================================================
        place(4, 250, 13, DISPENSER_EAST)
        assert set_slot(4, 250, 13, 0, 'minecraft:stone', 2) == 0
        pre_views = active_views()
        ck.check('dispenser.clean_start_no_items', len(pre_views) == 0,
                 f'items={len(pre_views)}')
        place(4, 251, 13, REDSTONE_BLOCK)
        tick(3)
        pre = (slot_count(4, 250, 13, 0), get(5, 250, 13) == 0,
               'triggered=true' in sstr(get(4, 250, 13)))
        tick(1)  # t=4: place
        placed_ok = get(5, 250, 13) == STONE and slot_count(4, 250, 13, 0) == 1
        tick(6)  # held powered: no second dispense
        held_views = active_views()
        held_ok = (get(5, 250, 13) == STONE and slot_count(4, 250, 13, 0) == 1 and
                   len(held_views) == 0)
        place(4, 251, 13, 0)
        tick(1)
        trig_off_detail = sstr(get(4, 250, 13))
        trig_off = 'triggered=false' in trig_off_detail
        place(4, 251, 13, REDSTONE_BLOCK)
        tick(4)  # second cycle: target occupied -> drop item entity at target
        views = active_views()
        v = views[0] if views else None
        vdesc = ([(w.item_id, w.count, round(w.x, 2), round(w.y, 2), round(w.z, 2))
                  for w in views])
        # Target cell is occupied by stone: itemdrop collision resolution lifts the
        # spawned entity onto the block top (y ~ 251.0) while x/z stay at target center.
        fallback_ok = (get(5, 250, 13) == STONE and slot_count(4, 250, 13, 0) == 0 and
                       len(views) == 1 and v is not None and v.item_id == STONE_ITEM and
                       abs(v.x - 5.5) < 0.01 and 250.4 <= v.y <= 251.2 and
                       abs(v.z - 13.5) < 0.01)
        ck.check('dispenser.places_block_after_4gt', pre == (2, True, True) and placed_ok,
                 f't3={pre} t4 placed={placed_ok}')
        ck.check('dispenser.single_trigger_per_power_cycle', held_ok,
                 f'held: target_stone={get(5, 250, 13) == STONE} slot={slot_count(4, 250, 13, 0)} '
                 f'items={len(held_views)}')
        ck.check('dispenser.triggered_resets_unpowered', trig_off, trig_off_detail)
        ck.check('dispenser.drop_fallback_when_target_occupied', fallback_ok,
                 f'target_stone={get(5, 250, 13) == STONE} slot={slot_count(4, 250, 13, 0)} '
                 f'items={vdesc}')
        despawn_all()

        # ===================================================================
        # 12) dispenser: non-block item drops toward facing
        # ===================================================================
        place(8, 250, 13, DISPENSER_EAST)
        assert set_slot(8, 250, 13, 0, 'minecraft:diamond', 1) == 0
        place(8, 251, 13, REDSTONE_BLOCK)
        tick(4)
        views = active_views()
        v = views[0] if views else None
        ok = (get(9, 250, 13) == 0 and slot_count(8, 250, 13, 0) == 0 and len(views) == 1 and
              v is not None and v.item_id == DIAMOND_ITEM and abs(v.x - 9.5) < 0.01 and
              abs(v.y - 250.5) < 0.01 and abs(v.z - 13.5) < 0.01)
        ck.check('dispenser.drops_non_block_item', ok,
                 f'target_air={get(9, 250, 13) == 0} slot={slot_count(8, 250, 13, 0)} '
                 f'items={[(v.item_id, round(v.x, 1), round(v.y, 1), round(v.z, 1)) for v in views]}')
        despawn_all()

        # cleanup: clear scratch containers (optional; temp store destroyed anyway)
        lib.mc_container_tick(store)
        lib.mc_store_destroy(store)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    print(f'[container-probe] RESULT {"PASS" if ck.fails == 0 else "FAIL"} '
          f'({ck.n - ck.fails}/{ck.n} checks passed)')
    return 0 if ck.fails == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
