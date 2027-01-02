#!/usr/bin/env python3
"""Round-2 container probe (task-193): hopper/dispenser GUI + brewing stand.

Part A (ctypes, no host): brewing stand block entity + tick + recipes + fuel +
NBT persistence (save -> reload), plus hopper slot NBT persistence.  Uses a temp
fixture copy and the real store write path so block-entity lifecycle hooks run.

Part B (protocol bot against mcchajian_host.exe, temp world copy):
  * hopper GUI: right-click opens MenuType 16 / 41 slots; player-slot mapping;
    pickup/place/quick_move/swap clicks through the stored-window transaction;
    close/reopen; tick<->GUI coordination with a chest above (hopper pulls while
    the window is open, GUI edit -> next pull reads the same BE); restart
    persistence; survival break drops contents as item entities.
  * dispenser/dropper GUI: right-click opens MenuType 6 / 45 slots; slot 0..8
    mapping; place/close/reopen persistence; dropper title.

Run (from the worktree root, after building host + bridge):
    python tools/server-bench/container_round2_probe.py
"""
from __future__ import annotations

import argparse
import ctypes as ct
import os
import shutil
import struct
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_DLL = ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_bridge.dll'
DEFAULT_HOST = ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_host.exe'
FIXTURE_CANDIDATES = [
    Path('J:/MC-chajian/fixtures/world-20261209/region'),
    ROOT / 'fixtures' / 'world-20261209' / 'region',
    ROOT.parents[2] / 'fixtures' / 'world-20261209' / 'region',
]

sys.path.insert(0, str(Path(__file__).resolve().parent))
from functional_probe import Bot, free_port, item_id, nbt_texts, offline_uuid, read_vi, \
    vi, unpack_block_pos


def _wait_chat(bot, needle, timeout=3.0, start=0):
    """Wait for a system-chat packet containing needle; return joined decoded text."""
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        for p in bot.packets[start:]:
            if p[0] in (0x77, 0x3F, 0x21):
                texts = nbt_texts(p[1])
                if any(needle in t for t in texts):
                    return ' | '.join(texts)
        time.sleep(0.03)
    return ''


class Checks:
    def __init__(self):
        self.fails = 0
        self.n = 0

    def check(self, name, ok, detail=''):
        self.n += 1
        if not ok:
            self.fails += 1
        print(f'[container-r2] {name:42s} {"PASS" if ok else "FAIL"}  {detail}')


def find_region():
    for p in FIXTURE_CANDIDATES:
        if p.is_dir() and any(p.glob('r.*.mca')):
            return p
    return None


# ===========================================================================
#  Part A: ctypes (brewing stand + hopper BE NBT persistence)
# ===========================================================================

def configure_ctypes(dll):
    lib = ct.CDLL(str(dll.resolve()))
    P, I, S, U, D = ct.c_void_p, ct.c_int, ct.c_char_p, ct.c_uint32, ct.c_double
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
        'mc_container_get_slot': (I, [P, I, I, I, I, S, I, ct.POINTER(I)]),
        'mc_container_set_slot_nbt': (I, [P, I, I, I, I, S, I, ct.POINTER(ct.c_ubyte), I]),
        'mc_container_get_slot_nbt': (I, [P, I, I, I, I, S, I, ct.POINTER(I),
                                          ct.POINTER(ct.c_ubyte), I, ct.POINTER(I)]),
        'mc_brewing_state': (I, [P, I, I, I, ct.POINTER(I), ct.POINTER(I)]),
        'mc_brewing_potion': (I, [P, I, I, I, I, S, I]),
        'mc_reg_find_block': (ct.c_int32, [S]),
        'mc_reg_block_default_state': (U, [U]),
        'mc_reg_state_of': (U, [U, ct.POINTER(S), ct.POINTER(S), U]),
        'mc_world_save_all': (I, [P, S, I, P]),
    }
    for name, (res, args) in sig.items():
        f = getattr(lib, name)
        f.restype, f.argtypes = res, args
    return lib


def nbt_potion_payload(potion: str) -> bytes:
    """Disk NBT payload for a potion stack: unnamed root compound with
    components -> minecraft:potion_contents -> potion (1.20.5+ component format)."""
    def s(name: str, value: str) -> bytes:
        nb, vb = name.encode(), value.encode()
        return b'\x08' + struct.pack('>H', len(nb)) + nb + struct.pack('>H', len(vb)) + vb

    def c(name: str, body: bytes) -> bytes:
        nb = name.encode()
        return b'\x0a' + struct.pack('>H', len(nb)) + nb + body + b'\x00'

    return c('', c('components', c('minecraft:potion_contents',
                                   s('potion', potion))))


def run_brewing_ctypes(lib, region, ck):
    tmp = tempfile.mkdtemp(prefix='container-r2-')
    try:
        dst = Path(tmp) / 'region'
        dst.mkdir()
        for mca in region.glob('r.*.mca'):
            shutil.copy2(mca, dst / mca.name)

        def open_store():
            s = lib.mc_store_create()
            assert s and lib.mc_store_load_region(
                s, os.fsencode(str(dst)), 0, 0, 2, 2, None) == 0
            assert lib.mc_store_has_chunk(s, 0, 0) == 1
            return s

        store = open_store()

        def blk(name):
            b = lib.mc_reg_find_block(name.encode())
            assert b >= 0, name
            return b

        BREW = lib.mc_reg_block_default_state(blk('brewing_stand'))
        HOPPER = lib.mc_reg_block_default_state(blk('hopper'))
        assert BREW and HOPPER

        X0, X1, Z0, Z1 = 2, 12, 2, 12
        for y in range(246, 258):
            for z in range(Z0, Z1 + 1):
                for x in range(X0, X1 + 1):
                    lib.mc_store_apply_silent(store, x, y, z, 0)

        def place(x, y, z, st):
            assert lib.mc_store_set(store, x, y, z, st) == 1
            assert lib.mc_store_commit(store) == 1

        def tick(n=1):
            total = 0
            for _ in range(n):
                total += lib.mc_container_tick(store)
            return total

        def set_nbt(x, y, z, slot, item, count, payload=b''):
            if payload:
                buf = (ct.c_ubyte * len(payload)).from_buffer_copy(payload)
                return lib.mc_container_set_slot_nbt(
                    store, x, y, z, slot, item.encode(), count, buf, len(payload))
            return lib.mc_container_set_slot_nbt(
                store, x, y, z, slot, item.encode() if item else None, count, None, 0)

        def get_nbt(x, y, z, slot):
            ibuf = ct.create_string_buffer(64)
            cnt = ct.c_int(-1)
            pbuf = (ct.c_ubyte * 256)()
            plen = ct.c_int(0)
            rc = lib.mc_container_get_slot_nbt(
                store, x, y, z, slot, ibuf, 64, ct.byref(cnt), pbuf, 256, ct.byref(plen))
            return rc, ibuf.value.decode(), cnt.value, bytes(pbuf[:plen.value])

        def brew_state(x, y, z):
            bt, fu = ct.c_int(-1), ct.c_int(-1)
            rc = lib.mc_brewing_state(store, x, y, z, ct.byref(bt), ct.byref(fu))
            return rc, bt.value, fu.value

        def potion(x, y, z, slot=0):
            buf = ct.create_string_buffer(64)
            rc = lib.mc_brewing_potion(store, x, y, z, slot, buf, 64)
            return rc, buf.value.decode()

        def set_bottle(x, y, z, item, potion_state):
            payload = nbt_potion_payload(potion_state) if potion_state else b''
            return set_nbt(x, y, z, 0, item, 1, payload)

        def ensure_fuel(x, y, z):
            rc, bt, fu = brew_state(x, y, z)
            if rc == 0 and fu <= 0:
                set_nbt(x, y, z, 4, 'minecraft:blaze_powder', 1)

        def brew(x, y, z, bottle_item, bottle_potion, ingredient, ticks=401):
            ensure_fuel(x, y, z)
            set_bottle(x, y, z, bottle_item, bottle_potion)
            assert set_nbt(x, y, z, 3, ingredient, 1) == 0
            tick(ticks)
            return potion(x, y, z)

        # ---- 1) BE creation ---------------------------------------------------
        P1 = (2, 250, 2)
        place(*P1, BREW)
        rc, bt, fu = brew_state(*P1)
        ck.check('brewing.be_created', rc == 0 and bt == 0 and fu == 0,
                 f'state_rc={rc} brew={bt} fuel={fu}')
        rc0, item0, cnt0, _ = get_nbt(*P1, 0)
        ck.check('brewing.empty_slots', rc0 == 0 and cnt0 == 0,
                 f'slot0={item0}x{cnt0}')

        # Old 3-slot writers must not corrupt bottle slots. Test an unmatched third
        # bottle in the same batch; its complete payload must remain untouched.
        ck.check('brewing.five_slots_and_legacy_rejected',
                 all(get_nbt(*P1, i)[0] == 0 for i in range(5)) and get_nbt(*P1, 5)[0] != 0 and
                 set_nbt(*P1, 1, 'minecraft:nether_wart', 1) != 0 and
                 set_nbt(*P1, 2, 'minecraft:blaze_powder', 1) != 0 and
                 set_nbt(*P1, 2, 'minecraft:glass_bottle', 2) != 0 and
                 set_nbt(*P1, 4, 'minecraft:stone', 1) != 0, 'slots 0..2/3/4')
        set_bottle(*P1, 'minecraft:potion', 'minecraft:water')
        assert set_nbt(*P1, 1, 'minecraft:splash_potion', 1, nbt_potion_payload('minecraft:water')) == 0
        assert set_nbt(*P1, 2, 'minecraft:potion', 1, nbt_potion_payload('minecraft:healing')) == 0
        third = get_nbt(*P1, 2)
        set_nbt(*P1, 3, 'minecraft:nether_wart', 1)
        set_nbt(*P1, 4, 'minecraft:blaze_powder', 1)
        tick(1)
        _, bt1, fu1 = brew_state(*P1)
        _, _, fuel_cnt, _ = get_nbt(*P1, 4)
        ck.check('brewing.fuel_topup_and_start',
                 (bt1, fu1) == (400, 19) and fuel_cnt == 0,
                 f'brew={bt1} fuel={fu1} fuel_slot={fuel_cnt}')
        tick(399)
        _, bt18, _ = brew_state(*P1)
        _, pot18 = potion(*P1)
        ck.check('brewing.timer_holds_at_1gt', bt18 == 1 and pot18 == 'minecraft:water',
                 f'brew={bt18} potion={pot18}')
        tick(1)
        _, bt_done, fu_done = brew_state(*P1)
        _, pot_done = potion(*P1)
        _, _, ing_cnt, _ = get_nbt(*P1, 3)
        ck.check('brewing.water_to_awkward',
                 pot_done == 'minecraft:awkward' and ing_cnt == 0 and
                 (bt_done, fu_done) == (0, 19),
                 f'potion={pot_done} ingredient={ing_cnt} state=({bt_done},{fu_done})')

        ck.check('brewing.two_of_three_preserve_unmatched',
                 potion(*P1, 1)[1] == 'minecraft:awkward' and get_nbt(*P1, 2) == third,
                 f'splash={potion(*P1, 1)} third={potion(*P1, 2)}')
        for i in (1, 2):
            assert set_nbt(*P1, i, None, 0) == 0

        # ---- 3) awkward -> healing / regeneration / strength / swiftness / poison
        effects = [
            ('glistering_melon_slice', 'minecraft:healing'),
            ('ghast_tear', 'minecraft:regeneration'),
            ('blaze_powder', 'minecraft:strength'),
            ('sugar', 'minecraft:swiftness'),
            ('spider_eye', 'minecraft:poison'),
        ]
        results = []
        for ingredient, expect in effects:
            rc_p, got = brew(*P1, 'minecraft:potion', 'minecraft:awkward', ingredient)
            results.append((ingredient, got == expect, got))
        ck.check('brewing.awkward_effects', all(ok for _, ok, _ in results),
                 ' '.join(f'{i}->{g}' for i, ok, g in results))

        # ---- 4) redstone / glowstone / fermented spider eye / gunpowder --------
        _, got = brew(*P1, 'minecraft:potion', 'minecraft:swiftness', 'redstone')
        ck.check('brewing.redstone_long', got == 'minecraft:long_swiftness', got)
        _, got = brew(*P1, 'minecraft:potion', 'minecraft:healing', 'glowstone_dust')
        ck.check('brewing.glowstone_strong', got == 'minecraft:strong_healing', got)
        _, got = brew(*P1, 'minecraft:potion', 'minecraft:healing',
                      'fermented_spider_eye')
        ck.check('brewing.fermented_healing_to_harming', got == 'minecraft:harming', got)
        _, got = brew(*P1, 'minecraft:potion', 'minecraft:night_vision',
                      'fermented_spider_eye')
        ck.check('brewing.fermented_night_to_invis', got == 'minecraft:invisibility', got)

        # gunpowder: potion -> splash_potion, potion state kept
        ensure_fuel(*P1)
        set_bottle(*P1, 'minecraft:potion', 'minecraft:swiftness')
        set_nbt(*P1, 3, 'minecraft:gunpowder', 1)
        tick(401)
        _, splash_item, _, _ = get_nbt(*P1, 0)
        _, splash_pot = potion(*P1)
        ck.check('brewing.gunpowder_to_splash',
                 splash_item == 'minecraft:splash_potion' and
                 splash_pot == 'minecraft:swiftness',
                 f'item={splash_item} potion={splash_pot}')
        # dragon breath: splash -> lingering, state kept
        ensure_fuel(*P1)
        set_bottle(*P1, 'minecraft:splash_potion', 'minecraft:swiftness')
        set_nbt(*P1, 3, 'minecraft:dragon_breath', 1)
        tick(401)
        _, ling_item, _, _ = get_nbt(*P1, 0)
        _, ling_pot = potion(*P1)
        ck.check('brewing.dragon_breath_to_lingering',
                 ling_item == 'minecraft:lingering_potion' and
                 ling_pot == 'minecraft:swiftness' and get_nbt(*P1, 3)[1:3] == ('minecraft:glass_bottle', 1),
                 f'item={ling_item} potion={ling_pot}')

        # ---- 5) water variants + invalid recipe --------------------------------
        water_cases = [
            ('redstone', 'minecraft:mundane'),
            ('glowstone_dust', 'minecraft:thick'),
            ('fermented_spider_eye', 'minecraft:weakness'),
        ]
        wres = []
        for ingredient, expect in water_cases:
            _, got = brew(*P1, 'minecraft:potion', 'minecraft:water', ingredient)
            wres.append((ingredient, got == expect, got))
        ck.check('brewing.water_variants', all(ok for _, ok, _ in wres),
                 ' '.join(f'{i}->{g}' for i, ok, g in wres))

        P2 = (4, 250, 2)
        place(*P2, BREW)
        set_bottle(*P2, 'minecraft:potion', 'minecraft:water')
        set_nbt(*P2, 3, 'minecraft:sugar', 1)
        tick(3)
        _, bt_inv, fu_inv = brew_state(*P2)
        _, pot_inv = potion(*P2)
        _, _, ing_inv, _ = get_nbt(*P2, 3)
        ck.check('brewing.invalid_recipe_no_brew',
                 bt_inv == 0 and fu_inv == 0 and pot_inv == 'minecraft:water' and
                 ing_inv == 1,
                 f'brew={bt_inv} fuel={fu_inv} potion={pot_inv} ingredient={ing_inv}')
        # awkward + redstone is not a vanilla recipe either
        set_bottle(*P2, 'minecraft:potion', 'minecraft:awkward')
        set_nbt(*P2, 3, 'minecraft:redstone', 1)
        tick(3)
        _, bt_inv2, _ = brew_state(*P2)
        _, pot_inv2 = potion(*P2)
        ck.check('brewing.awkward_redstone_invalid',
                 bt_inv2 == 0 and pot_inv2 == 'minecraft:awkward',
                 f'brew={bt_inv2} potion={pot_inv2}')

        # ---- 6) fuel depletion + recharge --------------------------------------
        P3 = (6, 250, 2)
        place(*P3, BREW)
        ensure_fuel(*P3)  # 1 blaze powder -> 20 uses
        set_bottle(*P3, 'minecraft:potion', 'minecraft:awkward')
        set_nbt(*P3, 3, 'minecraft:sugar', 1)
        tick(401)  # use #1 -> fuel 19
        _, got_first = potion(*P3)
        # 19 more brews exhaust the blaze powder (fuel 19 -> 0)
        ok_all = got_first == 'minecraft:swiftness'
        for _ in range(19):
            set_bottle(*P3, 'minecraft:potion', 'minecraft:awkward')
            set_nbt(*P3, 3, 'minecraft:sugar', 1)
            tick(401)
            _, got_i = potion(*P3)
            ok_all = ok_all and got_i == 'minecraft:swiftness'
        _, bt_f, fu_f = brew_state(*P3)
        set_bottle(*P3, 'minecraft:potion', 'minecraft:awkward')
        set_nbt(*P3, 3, 'minecraft:sugar', 1)
        tick(5)
        _, bt_empty, fu_empty = brew_state(*P3)
        _, pot_empty = potion(*P3)
        ck.check('brewing.fuel_exhaustion',
                 ok_all and fu_f == 0 and bt_empty == 0 and fu_empty == 0 and
                 pot_empty == 'minecraft:awkward',
                 f'20_brews_ok={ok_all} fuel_after={fu_f} stalled=({bt_empty},{fu_empty})')
        set_nbt(*P3, 4, 'minecraft:blaze_powder', 1)
        tick(1)
        _, bt_re, fu_re = brew_state(*P3)
        ck.check('brewing.blaze_powder_recharge',
                 (bt_re, fu_re) == (400, 19),
                 f'brew={bt_re} fuel={fu_re}')

        # ---- 7) cancel when ingredient removed mid-brew ------------------------
        P4 = (8, 250, 2)
        place(*P4, BREW)
        ensure_fuel(*P4)
        set_bottle(*P4, 'minecraft:potion', 'minecraft:water')
        set_nbt(*P4, 3, 'minecraft:nether_wart', 1)
        tick(1)
        _, bt_c1, _ = brew_state(*P4)
        set_nbt(*P4, 3, None, 0)
        tick(1)
        _, bt_c2, _ = brew_state(*P4)
        _, pot_c2 = potion(*P4)
        tick(25)
        _, pot_c3 = potion(*P4)
        ck.check('brewing.cancel_mid_brew',
                 bt_c1 == 400 and bt_c2 == 0 and pot_c2 == 'minecraft:water' and
                 pot_c3 == 'minecraft:water',
                 f'start={bt_c1} after_remove={bt_c2} potion={pot_c3}')

        set_nbt(*P4, 3, 'minecraft:nether_wart', 1)
        tick()
        set_nbt(*P4, 3, 'minecraft:redstone', 1)  # also valid for water
        tick()
        ck.check('brewing.change_valid_ingredient_cancels_no_refund',
                 brew_state(*P4) == (0, 0, 18) and potion(*P4)[1] == 'minecraft:water', str(brew_state(*P4)))
        set_nbt(*P4, 0, 'minecraft:potion', 1)  # prototype is EMPTY, *not* water
        tick(402)
        ck.check('brewing.empty_component_not_water',
                 brew_state(*P4) == (0, 0, 18) and not get_nbt(*P4, 0)[3] and get_nbt(*P4, 3)[2] == 1,
                 str(brew_state(*P4)))

        # Unsupported component fields in a foreign save must not be silently stripped.
        custom = nbt_potion_payload('minecraft:water')[:-3] + b'\x03\x00\x0ccustom_color\x00\x01\x02\x03' + bytes(3)
        assert set_nbt(*P4, 0, 'minecraft:potion', 1, custom) == 0
        tick(401)
        ck.check('brewing.unsupported_patch_unchanged', get_nbt(*P4, 0)[3] == custom and
                 brew_state(*P4) == (0, 0, 18) and get_nbt(*P4, 3)[2] == 1, str(brew_state(*P4)))

        # ---- 8) NBT persistence: save -> reload (BrewTime/Fuel/Items) ----------
        P5 = (10, 250, 2)
        place(*P5, BREW)
        set_bottle(*P5, 'minecraft:potion', 'minecraft:water')
        set_nbt(*P5, 3, 'minecraft:nether_wart', 1)
        set_nbt(*P5, 4, 'minecraft:blaze_powder', 2)
        for i, item in ((1, 'splash_potion'), (2, 'lingering_potion')):
            assert set_nbt(*P5, i, 'minecraft:' + item, 1, nbt_potion_payload('minecraft:water')) == 0
        tick(1)  # brew=400, fuel=19; one powder remains in slot 4
        _, bt_save, fu_save = brew_state(*P5)
        H = (2, 252, 4)
        place(*H, HOPPER)
        rc_h = set_nbt(*H, 0, 'minecraft:stone', 3)
        save_rc = lib.mc_world_save_all(store, os.fsencode(str(dst)), 2, None)
        ck.check('brewing.save_before_reload',
                 bt_save == 400 and fu_save == 19 and rc_h == 0 and save_rc == 0,
                 f'brew={bt_save} fuel={fu_save} save_rc={save_rc}')
        lib.mc_store_destroy(store)

        store = open_store()
        rc_after, bt_after, fu_after = brew_state(*P5)
        _, item_after, cnt_after, payload_after = get_nbt(*P5, 0)
        _, ing_after, ing_cnt_after, _ = get_nbt(*P5, 3)
        ck.check('brewing.benbt_reload_state',
                 rc_after == 0 and (bt_after, fu_after) == (400, 19) and
                 item_after == 'minecraft:potion' and cnt_after == 1 and
                 ing_after == 'minecraft:nether_wart' and ing_cnt_after == 1 and
                 b'minecraft:water' in payload_after,
                 f'state=({bt_after},{fu_after}) slot0={item_after}x{cnt_after} '
                 f'slot3={ing_after}x{ing_cnt_after}')
        tick(399)
        _, bt_mid, _ = brew_state(*P5)
        _, pot_mid = potion(*P5)
        tick(1)
        _, pot_end = potion(*P5)
        _, bt_end, fu_end = brew_state(*P5)
        ck.check('brewing.resume_after_reload',
                 bt_mid == 1 and pot_mid == 'minecraft:water' and
                 pot_end == 'minecraft:awkward' and ing_cnt_after == 1 and
                 (bt_end, fu_end) == (0, 19),
                 f't+399 brew={bt_mid} potion={pot_mid} -> final={pot_end} state=({bt_end},{fu_end})')
        after = [get_nbt(*P5, i) for i in range(5)]
        ck.check('brewing.all_three_single_charge',
                 all(potion(*P5, i)[1] == 'minecraft:awkward' for i in range(3)) and
                 [x[2] for x in after] == [1, 1, 1, 0, 1] and after[4][1] == 'minecraft:blaze_powder',
                 str([x[1:3] for x in after]))
        assert lib.mc_world_save_all(store, os.fsencode(str(dst)), 2, None) == 0
        lib.mc_store_destroy(store)
        store = open_store()
        ck.check('brewing.finished_reload', after == [get_nbt(*P5, i) for i in range(5)] and
                 brew_state(*P5) == (0, 0, 19), 'all five stacks and fuel unchanged')
        # hopper slot persisted too (checked on the reloaded store)
        rc_hs, item_hs, cnt_hs, _ = get_nbt(*H, 0)
        ck.check('hopper.slot_persisted_reload',
                 rc_hs == 0 and item_hs == 'minecraft:stone' and cnt_hs == 3,
                 f'slot0={item_hs}x{cnt_hs}')

        # Top hopper pushes only ingredient; bottom hopper pulls bottles (including
        # their NBT) and the glass remainder, never wart or blaze powder.
        stand, top, bottom = (12, 250, 10), (12, 251, 10), (12, 249, 10)
        for location, kind in ((stand, BREW), (top, HOPPER), (bottom, HOPPER)):
            place(*location, kind)
        # Stone is a real infested-potion reagent in 1.21.11. Dirt is not.
        assert set_nbt(*top, 0, 'minecraft:dirt', 2) == 0
        assert set_nbt(*top, 1, 'minecraft:nether_wart', 1) == 0
        assert set_nbt(*stand, 4, 'minecraft:blaze_powder', 2) == 0
        tick(10)
        ck.check('brewing.hopper_top_filter', get_nbt(*top, 0)[2] == 2 and get_nbt(*top, 1)[2] == 0
                 and get_nbt(*stand, 3)[1:3] == ('minecraft:nether_wart', 1)
                 and get_nbt(*stand, 4)[1:3] == ('minecraft:blaze_powder', 1)
                 and get_nbt(*bottom, 0)[2] == 0,
                 str([(loc, [get_nbt(*loc, i)[1:3] for i in range(5)]) for loc in (top, stand, bottom)]))
        assert set_bottle(*stand, 'minecraft:potion', 'minecraft:healing') == 0
        original = get_nbt(*stand, 0)
        tick(12)
        ck.check('brewing.hopper_bottle_payload', get_nbt(*bottom, 0) == original and get_nbt(*stand, 0)[2] == 0
                 and get_nbt(*stand, 3)[2] == 1 and get_nbt(*stand, 4)[2] == 1, str(get_nbt(*bottom, 0)[1:3]))

        # ---- 9) break removes the block entity (air write) ---------------------
        lib.mc_store_set(store, P5[0], P5[1], P5[2], 0)
        lib.mc_store_commit(store)
        rc_gone, _, _ = brew_state(*P5)
        ck.check('brewing.break_removes_be', rc_gone == -1,
                 f'brewing_state_after_air_rc={rc_gone}')
        lib.mc_store_destroy(store)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


# ===========================================================================
#  Part B: protocol bot (hopper / dispenser GUI + tick + restart + break drops)
# ===========================================================================

def start_host(host, out, world, port, seconds, ops, classes, log_name='host.log'):
    import subprocess
    (out / 'tools/codegen').mkdir(parents=True, exist_ok=True)
    (out / 'tools/codegen/deps-cp.txt').write_bytes(
        (ROOT / 'tools/codegen/deps-cp.txt').read_bytes())
    cmd = [str(host), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(world / 'region'),
           '--store-area', '4', '--hold-seconds', str(seconds),
           '--classes', classes, '--max-players', '4']
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env['ASTRIUM_LITE'] = '0'
    env['MCCHAJIAN_OPS_JSON'] = str(ops)
    log = (out / log_name).open('wb')
    proc = subprocess.Popen(cmd, cwd=out, env=env, stdout=log, stderr=subprocess.STDOUT)
    log.close()
    return proc


def connect(port, result, attempts=200):
    """第 145/155 轮：启动/重启等待放宽（并发高负载下 host 启动可能 >12s）。
    第 155 轮（round 112）：3s 就绪等待超时且 bot.error 仍为 None（join 未完成/无错误）也
    按瞬态重试（并发 heavy 负载下曾报 join failed: None）；总时限 90s。"""
    end = time.time() + 90.0
    for _ in range(attempts):
        if time.time() >= end:
            break
        try:
            bot = Bot(port, 1, 'ProbeA', result)
            bot.start()
            # 第 174 轮（round 123）：初始序列（Update Recipes 等）在慢启动/重载 host 上可能
            # >3s；原 3s ready 超时会提前关闭 bot，服务端 PLAY 注册未清理，重试随即命中
            # "该用户名已在线"（duplicate name）而被当成致命错误。这里改为**短间隔轮询**
            # ready（最多 8s）：若连接在 host 启动瞬间被静默关闭（Bot 线程结束/无 error），
            # 立即重试而不是空等满 8s（空等会把下一次 join 挤到 host hold 末尾，导致
            # managed_early 的 wait_join 用例撞上关服 → ConnectionAborted 10053）。
            ok = False
            deadline = time.time() + 8.0
            while time.time() < deadline:
                if bot.ready.wait(0.15):
                    ok = True
                    break
                if not bot.is_alive() or bot.error is not None:
                    break
            if ok and bot.error is None and bot.state == 'play':
                return bot
            err = str(bot.error or '')
            bot.close()
            transient = ((not ok and bot.error is None) or '正在启动' in err
                         or '该用户名已在线' in err or 'duplicate' in err.lower())
            if transient:
                time.sleep(0.25)
                continue
            raise RuntimeError('join failed: ' + err)
        except OSError:
            time.sleep(0.2)
    raise RuntimeError('host not ready')


def wait_join_settled(bot, timeout=60.0):
    from functional_probe import wait_initial_sync
    wait_initial_sync(bot, timeout)


def latest_content(bot, start=0):
    from persistence_probe import parse_inventory
    for p in reversed(bot.packets[start:]):
        if p[0] == 0x12:
            ci = parse_inventory(p[1])
            return ci, {s[0]: (s[1], s[2]) for s in ci['slots']}
    return None, {}


def click_raw(bot, window, state, slot, button=0, mode=0):
    body = (vi(window) + vi(state) + struct.pack('>h', slot) + bytes([button]) +
            vi(mode) + vi(0) + b'\x00')
    bot.send(0x11, body)


def click_wait(bot, window, slot, button=0, mode=0, timeout=1.6):
    _, cur = latest_content(bot, 0)
    ci, _ = latest_content(bot, 0)
    if ci is None:
        return None, {}
    start = len(bot.packets)
    click_raw(bot, window, ci['state'], slot, button, mode)
    end = time.time() + timeout
    while time.time() < end:
        ci2, slots2 = latest_content(bot, start)
        if ci2 is not None:
            return ci2, slots2
        time.sleep(0.04)
    return latest_content(bot, start)


def open_window(bot, x, y, z, seq, timeout=3.0):
    st = len(bot.packets)
    bot.use_item_on(x, y, z, 1, seq)
    end = time.time() + timeout
    openp = None
    while time.time() < end and openp is None:
        openp = next((p for p in bot.packets[st:] if p[0] == 0x39), None)
        if openp is None:
            time.sleep(0.05)
    time.sleep(0.45)
    info = {'opened': openp is not None}
    if openp is not None:
        body = openp[1]
        wid, off = read_vi(body)
        wtype, off = read_vi(body, off)
        # Title is an anonymous NBT text component ({"translate": "container.xxx"}).
        title = body[off:].decode('latin1', errors='ignore')
        ci, slots = latest_content(bot, st)
        info.update(window_id=wid, type=wtype, title=title,
                    state=ci['state'] if ci else None,
                    count=ci['count'] if ci else None, slots=slots)
    return info


def nonempty(slots):
    return {k: v for k, v in slots.items() if v[0] and v[1]}


def iter_block_updates(packets, start=0):
    """第 146 轮（round 108）：解码 Block Update(0x08) 与 Section Blocks Update(0x52)。

    托管放置（hopper 等容器方块）走 tick 线程 managed placement，其广播与同 tick 其它
    变更聚合时可能以 0x52 下发：i64 SectionPos + VarInt count + VarLong(state<<12|localPos)；
    localPos=((x&15)<<8)|((z&15)<<4)|(y&15)；SectionPos=(x<<42)|(y&0xFFFFF)|(z<<20)
    （见 native/src/net/play_state.h 0x52 注释）。旧实现只收 0x08，会误判托管放置失败。
    """
    for p in packets[start:]:
        pid, body = p[0], p[1]
        if pid == 0x08:
            try:
                bx, by, bz = unpack_block_pos(struct.unpack('>q', body[:8])[0])
                st, _ = read_vi(body, 8)
                yield (bx, by, bz, st)
            except Exception:
                pass
        elif pid == 0x52 and len(body) >= 12:
            try:
                sec = struct.unpack('>q', body[:8])[0] & 0xFFFFFFFFFFFFFFFF
                sx = (sec >> 42) & 0x3FFFFF
                sy = sec & 0xFFFFF
                sz = (sec >> 20) & 0x3FFFFF
                if sx >= (1 << 21):
                    sx -= (1 << 22)
                if sy >= (1 << 19):
                    sy -= (1 << 20)
                if sz >= (1 << 21):
                    sz -= (1 << 22)
                off = 8
                count, off = read_vi(body, off)
                for _ in range(count):
                    v, off = read_vi(body, off)
                    lp = v & 0xFFF
                    yield (sx * 16 + ((lp >> 8) & 15), sy * 16 + (lp & 15),
                           sz * 16 + ((lp >> 4) & 15), v >> 12)
            except Exception:
                pass


def place_block(bot, x, y, z, item_name, seq, expect):
    """Set hotbar 0 to item_name and right-click (x,y,z) face UP; wait for 0x08/0x52."""
    bot.creative_slot(36, 1, item_id(item_name))
    time.sleep(0.35)
    st = len(bot.packets)
    bot.use_item_on(x, y, z, 1, seq)
    end = time.time() + 2.5
    state = None
    while time.time() < end and state is None:
        for (bx, by, bz, st_v) in iter_block_updates(bot.packets, st):
            if (bx, by, bz) == expect and st_v != 0:
                state = st_v
                break
        time.sleep(0.05)
    return state


def add_entity_types(bot, start):
    types = []
    for pkt in bot.packets[start:]:
        pid, body = pkt[0], pkt[1]
        if pid != 0x01 or len(body) < 12:
            continue
        off = 0
        _eid, off = read_vi(body, off)
        if off + 16 > len(body):
            continue
        off += 16
        et, _ = read_vi(body, off)
        types.append(et)
    return types


def log_text(out):
    try:
        return (out / 'host.log').read_text(encoding='utf8', errors='replace')
    except OSError:
        return ''


def run_gui_protocol(host, region, out, args, ck):
    out = out.resolve()
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    world = out / 'world'
    shutil.copytree(region, world / 'region')
    for name in ('level.dat', 'data'):
        src = region.parent / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.exists():
            (world / name).write_bytes(src.read_bytes())
    ops = out / 'ops.json'
    ops.write_text('[{"uuid": "%s", "name": "ProbeA", "level": 4, '
                   '"bypassesPlayerLimit": false}]'
                   % __import__('uuid').UUID(bytes=offline_uuid('ProbeA')),
                   encoding='utf8')
    classes = args.classes
    STONE = item_id('STONE')
    DIAMOND = item_id('DIAMOND')
    result = {'checks': {}}
    x, y, z = 0, -59, 0

    # ---------------- host 1: hopper GUI + click transactions + tick sync ----
    # B1a：新增 barrel/shulker 测试段使 host1/host2 各多约 8-10s，放宽保持时间余量。
    host1_seconds = args.seconds + 28
    host2_seconds = args.seconds + 46  # allow real mining time after each START
    port = free_port()
    proc = start_host(host, out, world, port, host1_seconds, ops, classes, 'host1.log')
    bot = None
    try:
        bot = connect(port, result)
        wait_join_settled(bot)
        placed = None
        # 第 146 轮：managed placement 若因竞态被回滚（0x08/0x52 均无），重试一次（seq 3）。
        for attempt in range(2):
            placed = place_block(bot, x, y - 1, z, 'HOPPER', 1 if attempt == 0 else 3,
                                 (x, y, z))
            if placed is not None:
                break
            time.sleep(0.6)
        ck.check('hopper.placed', placed is not None, f'state={placed}')
        bot.creative_slot(36, 64, STONE)
        time.sleep(0.4)
        w1 = open_window(bot, x, y, z, 2)
        ck.check('hopper.open_window_type16',
                 w1.get('type') == 16 and 'container.hopper' in w1.get('title', ''),
                 f"type={w1.get('type')} title={w1.get('title')!r}")
        ck.check('hopper.window_slots_41',
                 w1.get('count') == 41 and w1.get('slots', {}).get(32) == (STONE, 64),
                 f"count={w1.get('count')} hotbar0_slot32={w1.get('slots', {}).get(32)} "
                 f"hoppers0-4={[w1.get('slots', {}).get(i) for i in range(5)]}")

        if 'window_id' not in w1:
            raise RuntimeError(('hopper open failed', placed, bot.state, bot.error, bot.kicked))
        # pickup from player hotbar 0 (window slot 5+27+0=32), place in hopper slot 0
        ci, slots = click_wait(bot, w1['window_id'], 32, 0, 0)
        ck.check('hopper.click_pickup_player_slot',
                 slots.get(32, (0, 0))[0] == 0,
                 f'after_pickup hotbar0={slots.get(32)}')
        ci, slots = click_wait(bot, w1['window_id'], 0, 0, 0)
        ck.check('hopper.click_place_slot0', slots.get(0) == (STONE, 64),
                 f'hopper_slot0={slots.get(0)}')

        # quick_move from hopper slot 0 -> player inventory
        ci, slots = click_wait(bot, w1['window_id'], 0, 0, 1)
        moved = [k for k in range(5, 41)
                 if slots.get(k) == (STONE, 64)]
        ck.check('hopper.quick_move_to_player',
                 slots.get(0, (0, 0))[0] == 0 and len(moved) == 1,
                 f'hopper_slot0={slots.get(0)} player_slots={moved}')

        # pickup the moved stone, place into hopper slot 2 (slot mapping 0..4)
        stone_slot = moved[0] if moved else None
        if stone_slot is not None:
            ci, slots = click_wait(bot, w1['window_id'], stone_slot, 0, 0)
            ci, slots = click_wait(bot, w1['window_id'], 2, 0, 0)
        ck.check('hopper.place_slot2_mapping', slots.get(2) == (STONE, 64),
                 f'hopper_slot2={slots.get(2)}')
        # round 134: /data get block reads the real native container snapshot -> SNBT.
        st_data = len(bot.packets)
        bot.command(f'data get block {x} {y} {z}')
        hopper_data = _wait_chat(bot, 'has the following block data', 3.0, st_data)
        ck.check('data_get_block.hopper_items',
                 hopper_data != ''
                 and f'{x}, {y}, {z} has the following block data:' in hopper_data
                 and 'id:"minecraft:hopper"' in hopper_data
                 and 'Slot:2b' in hopper_data
                 and 'id:"minecraft:stone"' in hopper_data
                 and 'count:64' in hopper_data,
                 hopper_data[:360])
        # round 137: /execute if items block on the real hopper snapshot (slot 2 stone,
        # slot 0 empty).
        st_data = len(bot.packets)
        bot.command(f'execute if items block {x} {y} {z} container.2 minecraft:stone'
                    f' run data get block {x} {y} {z} x')
        hopper_items_ok = _wait_chat(bot, 'has the following block data', 3.0, st_data)
        ck.check('if_items.hopper_slot2_stone',
                 hopper_items_ok != ''
                 and f'{x}, {y}, {z} has the following block data: {x}' in hopper_items_ok,
                 hopper_items_ok[:360])
        st_data = len(bot.packets)
        bot.command(f'execute if items block {x} {y} {z} container.0 minecraft:stone'
                    f' run data get block {x} {y} {z} x')
        hopper_empty_ok = _wait_chat(bot, 'Condition failed: if items block', 3.0, st_data)
        ck.check('if_items.hopper_empty_slot0_false',
                 'Condition failed: if items block' in hopper_empty_ok,
                 hopper_empty_ok[:360])

        # swap mode 2: hopper slot 2 <-> hotbar 0 (button 0)
        ci, slots = click_wait(bot, w1['window_id'], 2, 0, 2)
        ck.check('hopper.swap_slot2_with_hotbar0',
                 slots.get(32) == (STONE, 64) and slots.get(2, (0, 0))[0] == 0,
                 f'hotbar0={slots.get(32)} hopper_slot2={slots.get(2)}')
        # swap empty hopper slot 0 with hotbar 0 stone
        ci, slots = click_wait(bot, w1['window_id'], 0, 0, 2)
        ck.check('hopper.swap_empty_slot0_with_hotbar0',
                 slots.get(0) == (STONE, 64) and slots.get(32, (0, 0))[0] == 0,
                 f'hopper_slot0={slots.get(0)} hotbar0={slots.get(32)}')

        bot.container_close(w1['window_id'])
        time.sleep(0.35)
        w2 = open_window(bot, x, y, z, 3)
        ck.check('hopper.close_reopen_persists',
                 w2.get('type') == 16 and w2.get('slots', {}).get(0) == (STONE, 64),
                 f"type={w2.get('type')} slot0={w2.get('slots', {}).get(0)}")

        # empty the hopper via GUI (slot 0 -> hotbar 0) before tick coordination
        ci, slots = click_wait(bot, w2['window_id'], 0, 0, 0)
        ci, slots = click_wait(bot, w2['window_id'], 32, 0, 0)
        bot.container_close(w2['window_id'])
        time.sleep(0.35)
        ck.check('hopper.emptied_via_gui',
                 slots.get(0, (0, 0))[0] == 0 and slots.get(32) == (STONE, 64),
                 f'slot0={slots.get(0)} hotbar0={slots.get(32)}')

        # chest above hopper at (0,-58,0) via /setblock; a redstone block at
        # (1,-59,0) powers the hopper (enabled=false -> no pull) so we can fill the
        # chest before opening an EMPTY hopper window.
        bot.command(f'setblock {x} {y + 1} {z} chest')
        bot.command(f'setblock {x + 1} {y} {z} redstone_block')
        time.sleep(0.8)
        wc = open_window(bot, x, y + 1, z, 4)
        chest_ok = wc.get('type') == 2 and wc.get('window_id') is not None
        chest_slot0 = wc.get('slots', {}).get(0)
        if chest_ok:
            # Put 6 stones into the chest: pick up hotbar 0 stack, right-click slot 0 6x.
            ci, slots = click_wait(bot, wc['window_id'], 54, 0, 0)
            for _ in range(6):
                ci, slots = click_wait(bot, wc['window_id'], 0, 1, 0)
            chest_slot0 = slots.get(0)
            chest_ok = chest_slot0 == (STONE, 6)
            bot.container_close(wc['window_id'])
            time.sleep(0.4)
        ck.check('hopper.chest_above_supplied_powered', chest_ok,
                 f'chest_type={wc.get("type")} chest_slot0={chest_slot0} '
                 f'(hopper powered -> no pull yet)')
        # round 134: /data get block on the chest that holds 6 real stones (Slot 0).
        st_data = len(bot.packets)
        bot.command(f'data get block {x} {y + 1} {z}')
        chest_data = _wait_chat(bot, 'has the following block data', 3.0, st_data)
        ck.check('data_get_block.chest_items',
                 chest_data != ''
                 and f'{x}, {y + 1}, {z} has the following block data:' in chest_data
                 and 'id:"minecraft:chest"' in chest_data
                 and 'Slot:0b' in chest_data
                 and 'id:"minecraft:stone"' in chest_data
                 and 'count:6' in chest_data,
                 chest_data[:360])
        # round 137: /execute if items block on the real chest snapshot (slot 0 stone x6).
        st_data = len(bot.packets)
        bot.command(f'execute if items block {x} {y + 1} {z} container.0 minecraft:stone'
                    f' run data get block {x} {y + 1} {z} x')
        chest_items_ok = _wait_chat(bot, 'has the following block data', 3.0, st_data)
        ck.check('if_items.chest_slot0_stone',
                 chest_items_ok != ''
                 and f'{x}, {y + 1}, {z} has the following block data: {x}' in chest_items_ok,
                 chest_items_ok[:360])

        # tick -> GUI: open hopper while powered/empty; unpower it with /setblock air
        # and watch the open window resync from the same BE as the hopper pulls.
        wh = open_window(bot, x, y, z, 5)
        _, slots = latest_content(bot, 0)
        empty_at_open = slots.get(0, (0, 0))[0] == 0
        bot.command(f'setblock {x + 1} {y} {z} air')
        end = time.time() + 4.0
        pulled = None
        while time.time() < end:
            _, slots = latest_content(bot, 0)
            if slots.get(0, (0, 0))[0] == STONE and slots.get(0, (0, 0))[1] >= 1:
                pulled = slots.get(0)
                break
            time.sleep(0.05)
        ck.check('hopper.tick_pull_visible_in_gui',
                 empty_at_open and pulled is not None and pulled[1] >= 1,
                 f'empty_at_open={empty_at_open} window_slot0={pulled}')

        # GUI edit -> tick: move the pulled stack to slot 2; the hopper keeps
        # ticking on the same BE and pulls the remaining chest stones, merging them
        # into the GUI-moved stack in slot 2 (same-item merge) -> count grows.
        ci, slots = click_wait(bot, wh['window_id'], 0, 0, 0)
        ci, slots = click_wait(bot, wh['window_id'], 2, 0, 0)
        s2_after = slots.get(2, (0, 0))
        moved_ok = s2_after[0] == STONE and s2_after[1] >= 1
        end = time.time() + 4.0
        grew = None
        while time.time() < end:
            _, slots = latest_content(bot, 0)
            s2 = slots.get(2, (0, 0))
            if s2[0] == STONE and s2[1] > s2_after[1]:
                grew = s2
                break
            time.sleep(0.05)
        ck.check('hopper.gui_edit_then_tick_continues',
                 moved_ok and grew is not None,
                 f'moved_to_slot2={s2_after} tick_merged_into_slot2={grew}')
        if wh.get('window_id'):
            bot.container_close(wh['window_id'])
            time.sleep(0.3)

        # ---- B1a: barrel (generic_9x3 / container.barrel) + shulker box (MenuType 20) ----
        bot.command('setblock 5 -59 0 barrel')
        bot.command('setblock 5 -59 1 shulker_box')
        time.sleep(0.8)
        bot.creative_slot(36, 4, STONE)
        time.sleep(0.4)
        wb = open_window(bot, 5, -59, 0, 6)
        ck.check('barrel.open_window_type2',
                 wb.get('type') == 2 and 'container.barrel' in wb.get('title', '') and
                 wb.get('count') == 63 and wb.get('slots', {}).get(54) == (STONE, 4),
                 f"type={wb.get('type')} title={wb.get('title')!r} count={wb.get('count')} "
                 f"hotbar0_menu54={wb.get('slots', {}).get(54)}")
        if wb.get('window_id'):
            ci, slots = click_wait(bot, wb['window_id'], 54, 0, 0)
            ci, slots = click_wait(bot, wb['window_id'], 0, 0, 0)
            ck.check('barrel.click_place_slot0', slots.get(0) == (STONE, 4),
                     f'barrel_slot0={slots.get(0)}')
            bot.container_close(wb['window_id'])
            time.sleep(0.35)
        bot.creative_slot(36, 3, STONE)
        time.sleep(0.4)
        wsb = open_window(bot, 5, -59, 1, 7)
        ck.check('shulker.open_window_type20',
                 wsb.get('type') == 20 and 'container.shulkerBox' in wsb.get('title', '') and
                 wsb.get('count') == 63 and wsb.get('slots', {}).get(54) == (STONE, 3),
                 f"type={wsb.get('type')} title={wsb.get('title')!r} count={wsb.get('count')} "
                 f"hotbar0_menu54={wsb.get('slots', {}).get(54)}")
        if wsb.get('window_id'):
            ci, slots = click_wait(bot, wsb['window_id'], 54, 0, 0)
            ci, slots = click_wait(bot, wsb['window_id'], 0, 0, 0)
            ck.check('shulker.click_place_slot0', slots.get(0) == (STONE, 3),
                     f'shulker_slot0={slots.get(0)}')
            bot.container_close(wsb['window_id'])
            time.sleep(0.35)
        bot.close()
        bot = None
    finally:
        if bot is not None:
            bot.close()
        proc.wait(timeout=host1_seconds + 20)
    ck.check('host1.exit_zero', proc.returncode == 0, f'rc={proc.returncode}')

    # ---------------- host 2: restart persistence + survival break + dispenser -
    port = free_port()
    proc = start_host(host, out, world, port, host2_seconds, ops, classes, 'host2.log')
    bot = None
    try:
        bot = connect(port, result)
        wait_join_settled(bot)
        time.sleep(0.6)
        # 第 145 轮（round 108）：重启后首次开窗可能落在 host/chunk 就绪前（高负载下
        # 旧实现固定等待→type=None 误报）；轮询重试直到拿到 hopper 窗口（16），最多 12s。
        wh = {}
        wh_deadline = time.time() + 12.0
        while time.time() < wh_deadline:
            wh = open_window(bot, x, y, z, 10)
            if wh.get('type') == 16:
                break
            time.sleep(0.5)
        rs0 = wh.get('slots', {}).get(0, (0, 0))
        rs2 = wh.get('slots', {}).get(2, (0, 0))
        ck.check('hopper.restart_persists',
                 wh.get('type') == 16 and rs2[0] == STONE and rs2[1] >= 2,
                 f"type={wh.get('type')} slot0={rs0} slot2={rs2}")
        if wh.get('window_id'):
            bot.container_close(wh['window_id'])
            time.sleep(0.3)

        # ---- survival break: hopper drops its 2 stacks as item entities ---------
        bot.command('item replace entity @s weapon.mainhand with diamond_pickaxe')
        bot.command('tp 2.5 -59 2.5')
        time.sleep(.4)
        bot.move(2.5, -59, 2.5)
        bot.command('gamemode survival')
        time.sleep(0.5)
        st_brk = len(bot.packets)
        bot.player_action(0, x, y, z, 1, 20)   # START_DESTROY_BLOCK
        time.sleep(.85)
        bot.player_action(2, x, y, z, 1, 21)   # STOP_DESTROY_BLOCK (completes in runtime)
        end = time.time() + 3.0
        broke = False
        while time.time() < end and not broke:
            for (bx, by, bz, st_v) in iter_block_updates(bot.packets, st_brk):
                if (bx, by, bz) == (x, y, z) and st_v == 0:
                    broke = True
                    break
            time.sleep(0.06)
        time.sleep(1.6)
        types = add_entity_types(bot, st_brk)
        item_entities = [t for t in types if t == 71]
        ck.check('hopper.survival_break_block_air', broke, f'broke={broke}')
        # 2 item entities = hopper block item + the stone stack(s) from the BE; the
        # in-session pickup (survival) may collect them right after spawn.
        ck.check('hopper.break_drops_contents', len(item_entities) >= 2,
                 f'item_entities(type71)={len(item_entities)} (block item + contents)')

        # ---- dispenser GUI (MenuType 6, 9+36=45 slots, slots 0..8) -------------
        bot.command('gamemode creative')
        time.sleep(0.5)
        st_cmd = len(bot.packets)
        bot.command('setblock 2 -59 0 dispenser')
        time.sleep(0.7)
        bot.creative_slot(36, 3, DIAMOND)
        time.sleep(0.4)
        wd = open_window(bot, 2, -59, 0, 30)
        ck.check('dispenser.open_window_type6',
                 wd.get('type') == 6 and 'container.dispenser' in wd.get('title', '') and
                 wd.get('count') == 45 and
                 wd.get('slots', {}).get(36) == (DIAMOND, 3),
                 f"type={wd.get('type')} title={wd.get('title')!r} count={wd.get('count')} "
                 f"hotbar0_slot36={wd.get('slots', {}).get(36)}")
        if wd.get('window_id'):
            ci, slots = click_wait(bot, wd['window_id'], 36, 0, 0)
            ci, slots = click_wait(bot, wd['window_id'], 4, 0, 0)
            ck.check('dispenser.click_place_slot4', slots.get(4) == (DIAMOND, 3),
                     f'dispenser_slot4={slots.get(4)}')
            # move slot 4 -> slot 8 (edge of the 3x3) then close/reopen
            ci, slots = click_wait(bot, wd['window_id'], 4, 0, 0)
            ci, slots = click_wait(bot, wd['window_id'], 8, 0, 0)
            ck.check('dispenser.slot8_mapping', slots.get(8) == (DIAMOND, 3),
                     f'dispenser_slot8={slots.get(8)}')
            bot.container_close(wd['window_id'])
            time.sleep(0.35)
            wd2 = open_window(bot, 2, -59, 0, 31)
            ck.check('dispenser.close_reopen_persists',
                     wd2.get('type') == 6 and
                     wd2.get('slots', {}).get(8) == (DIAMOND, 3),
                     f"type={wd2.get('type')} slot8={wd2.get('slots', {}).get(8)}")
            if wd2.get('window_id'):
                bot.container_close(wd2['window_id'])
                time.sleep(0.3)

        # dropper: same generic_3x3 menu, title container.dropper
        bot.command('setblock 4 -59 0 dropper')
        time.sleep(0.7)
        wdr = open_window(bot, 4, -59, 0, 32)
        ck.check('dropper.open_window_type6',
                 wdr.get('type') == 6 and 'container.dropper' in wdr.get('title', '') and
                 wdr.get('count') == 45,
                 f"type={wdr.get('type')} title={wdr.get('title')!r} count={wdr.get('count')}")
        if wdr.get('window_id'):
            bot.container_close(wdr['window_id'])
            time.sleep(0.25)

        # ---- B1a: barrel/shulker restart persistence + hopper<-barrel + break drops ----
        wbr = open_window(bot, 5, -59, 0, 50)
        ck.check('barrel.restart_persists',
                 wbr.get('type') == 2 and 'container.barrel' in wbr.get('title', '') and
                 wbr.get('slots', {}).get(0) == (STONE, 4),
                 f"type={wbr.get('type')} title={wbr.get('title')!r} "
                 f"slot0={wbr.get('slots', {}).get(0)}")
        if wbr.get('window_id'):
            bot.container_close(wbr['window_id'])
            time.sleep(0.3)
        wsr = open_window(bot, 5, -59, 1, 51)
        ck.check('shulker.restart_persists',
                 wsr.get('type') == 20 and 'container.shulkerBox' in wsr.get('title', '') and
                 wsr.get('slots', {}).get(0) == (STONE, 3),
                 f"type={wsr.get('type')} title={wsr.get('title')!r} "
                 f"slot0={wsr.get('slots', {}).get(0)}")
        if wsr.get('window_id'):
            bot.container_close(wsr['window_id'])
            time.sleep(0.3)

        # hopper under barrel pulls from it (hopper at 0,-59,0; barrel at 0,-58,0)
        bot.command('setblock 0 -59 0 hopper')
        bot.command('setblock 0 -58 0 barrel')
        time.sleep(0.8)
        bot.creative_slot(36, 2, STONE)
        time.sleep(0.4)
        whb = open_window(bot, 0, -58, 0, 52)
        hb_ok = whb.get('type') == 2 and whb.get('window_id') is not None
        if hb_ok:
            ci, slots = click_wait(bot, whb['window_id'], 54, 0, 0)
            ci, slots = click_wait(bot, whb['window_id'], 0, 0, 0)
            hb_ok = slots.get(0) == (STONE, 2)
            bot.container_close(whb['window_id'])
            time.sleep(0.3)
        time.sleep(1.8)
        whp = open_window(bot, 0, -59, 0, 53)
        hopper_slots = [whp.get('slots', {}).get(i) for i in range(5)]
        pulled_to_hopper = [s for s in hopper_slots if s and s[0] == STONE]
        ck.check('barrel.hopper_pulls_from_barrel',
                 hb_ok and len(pulled_to_hopper) >= 1,
                 f'barrel_filled={hb_ok} hopper_slots={hopper_slots}')
        if whp.get('window_id'):
            bot.container_close(whp['window_id'])
            time.sleep(0.3)

        # A barrel spills its inventory. A portable box keeps the same stacks inside its only drop.
        bot.command('gamemode survival')
        time.sleep(0.5)

        def break_and_count(bx, by, bz, seq):
            st = len(bot.packets)
            bot.player_action(0, bx, by, bz, 1, seq)
            time.sleep(3.9)  # barrel and shulker box take 75 ticks by hand
            bot.player_action(2, bx, by, bz, 1, seq + 1)
            end = time.time() + 3.0
            broke = False
            while time.time() < end and not broke:
                for (px, py, pz, st_v) in iter_block_updates(bot.packets, st):
                    if (px, py, pz) == (bx, by, bz) and st_v == 0:
                        broke = True
                        break
                time.sleep(0.06)
            time.sleep(1.6)
            return broke, len([t for t in add_entity_types(bot, st) if t == 71])

        brk_b, cnt_b = break_and_count(5, -59, 0, 60)
        ck.check('barrel.survival_break_drops_contents',
                 brk_b and cnt_b >= 2,
                 f'broke={brk_b} item_entities(type71)={cnt_b} (block item + contents)')
        mark = len(bot.packets)
        brk_s, cnt_s = break_and_count(5, -59, 1, 62)
        spawned = set()
        for pid, body, _ in bot.packets[mark:]:
            if pid == 0x01:
                eid, off = read_vi(body)
                if read_vi(body, off + 16)[0] == 71:
                    spawned.add(eid)
        # Entity metadata slot 8, item serializer 7, one patch containing
        # minecraft:container, length 1, slot 0 = 3 plain stone.
        packed = b''.join(vi(n) for n in (8, 7, 1, item_id('SHULKER_BOX'), 1, 0, 73, 1,
                                            3, STONE, 0, 0)) + bytes([255])
        match = any(pid == 0x61 and body == vi(eid) + packed
                    for pid, body, _ in bot.packets[mark:] for eid in spawned)
        ck.check('shulker.survival_break_packs_contents',
                 brk_s and cnt_s == 1 and match,
                 f'broke={brk_s} item_entities(type71)={cnt_s} packed_stone={match}')
        bot.command('gamemode creative')
        time.sleep(0.5)

        # brewing stand block break drop (managed break path): place via /setblock,
        # break in survival, expect the brewing_stand item entity.
        bot.command('setblock 3 -59 0 brewing_stand')
        bot.command('item replace entity @s weapon.mainhand with diamond_pickaxe')
        time.sleep(0.7)
        bot.command('gamemode survival')
        time.sleep(0.5)
        st_bw = len(bot.packets)
        bot.player_action(0, 3, -59, 0, 1, 40)
        time.sleep(.3)
        bot.player_action(2, 3, -59, 0, 1, 41)
        end = time.time() + 3.0
        bw_broke = False
        while time.time() < end and not bw_broke:
            for (bx, by, bz, st_v) in iter_block_updates(bot.packets, st_bw):
                if (bx, by, bz) == (3, -59, 0) and st_v == 0:
                    bw_broke = True
                    break
            time.sleep(0.06)
        time.sleep(1.2)
        bw_items = [t for t in add_entity_types(bot, st_bw) if t == 71]
        ck.check('brewing.break_drops_block_item',
                 bw_broke and len(bw_items) >= 1,
                 f'broke={bw_broke} item_entities(type71)={len(bw_items)}')
        bot.command('gamemode creative')
        time.sleep(0.4)
        bot.close()
        bot = None
    finally:
        if bot is not None:
            bot.close()
        proc.wait(timeout=host2_seconds + 20)
    ck.check('host2.exit_zero', proc.returncode == 0, f'rc={proc.returncode}')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--dll', type=Path, default=DEFAULT_DLL)
    ap.add_argument('--host', type=Path, default=DEFAULT_HOST)
    ap.add_argument('--region', type=Path, default=None)
    ap.add_argument('--out', type=Path, default=ROOT / 'build' / 'container-round2-probe')
    ap.add_argument('--seconds', type=int, default=10)
    ap.add_argument('--classes', default=os.pathsep.join(str(ROOT / 'java' / part / 'build' / 'classes')
                                                         for part in ('rt', 'demo')))
    ap.add_argument('--skip-ctypes', action='store_true')
    ap.add_argument('--skip-gui', action='store_true')
    args = ap.parse_args()
    region = args.region or find_region()
    if region is None or not Path(region).is_dir():
        raise SystemExit('fixture region not found (pass --region)')
    ck = Checks()
    print(f'[container-r2] dll={args.dll}')
    print(f'[container-r2] region={region}')
    if not args.skip_ctypes:
        if not args.dll.is_file():
            raise SystemExit(f'bridge DLL not found: {args.dll}')
        lib = configure_ctypes(args.dll)
        run_brewing_ctypes(lib, Path(region), ck)
    if not args.skip_gui:
        if not args.host.is_file():
            raise SystemExit(f'host not found: {args.host}')
        run_gui_protocol(args.host, Path(region), args.out, args, ck)
    total = ck.n
    passed = total - ck.fails
    print(f'[container-r2] RESULT {"PASS" if ck.fails == 0 else "FAIL"} '
          f'({passed}/{total} checks passed)')
    return 0 if ck.fails == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
