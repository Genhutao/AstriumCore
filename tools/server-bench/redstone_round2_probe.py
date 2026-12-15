#!/usr/bin/env python3
"""Redstone round-2 semantics probe (pure C++ DLL via ctypes, no JVM/host).

Covers: redstone torch lit inversion (2-tick delay) + 8/60-tick burnout + 160-tick
recovery; daylight_detector power curve (day/night, inverted, 20-tick cadence);
pressure plates (stone/wood-style powered, light/heavy weighted power, entity
present/absent) driven through mc_redstone_set_entities; wire power delivery from
each new source. Assertions come from the C API / store state only.

Usage:
  python tools/server-bench/redstone_round2_probe.py \
      --dll build/native/msvc-x64-rel/mcchajian_bridge.dll \
      --region J:/MC-chajian/fixtures/world-20261209/region
"""
from __future__ import annotations

import argparse
import ctypes
import re
import sys
from pathlib import Path

Y = 200  # air layer in fixture chunks (-1..0, -1..0); foundation at Y-1


class Probe:
    def __init__(self, dll: Path, region: Path, x0: int = -1, z0: int = -1):
        self.lib = ctypes.CDLL(str(dll))
        L = self.lib
        L.mc_reg_find_block.restype = ctypes.c_int32
        L.mc_reg_find_block.argtypes = [ctypes.c_char_p]
        L.mc_reg_block_default_state.restype = ctypes.c_uint32
        L.mc_reg_block_default_state.argtypes = [ctypes.c_uint32]
        L.mc_reg_state_string.restype = ctypes.c_int
        L.mc_reg_state_string.argtypes = [ctypes.c_uint32, ctypes.c_char_p, ctypes.c_size_t]
        L.mc_reg_state_of.restype = ctypes.c_uint32
        L.mc_reg_state_of.argtypes = [
            ctypes.c_uint32, ctypes.POINTER(ctypes.c_char_p),
            ctypes.POINTER(ctypes.c_char_p), ctypes.c_uint32,
        ]
        L.mc_store_create.restype = ctypes.c_void_p
        L.mc_store_load_region.restype = ctypes.c_int
        L.mc_store_load_region.argtypes = [
            ctypes.c_void_p, ctypes.c_char_p, ctypes.c_int, ctypes.c_int,
            ctypes.c_int, ctypes.c_int, ctypes.c_void_p,
        ]
        L.mc_store_get.restype = ctypes.c_uint32
        L.mc_store_get.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_int, ctypes.c_int]
        L.mc_store_apply_silent.restype = ctypes.c_int
        L.mc_store_apply_silent.argtypes = [
            ctypes.c_void_p, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_uint32,
        ]
        L.mc_store_destroy.argtypes = [ctypes.c_void_p]
        L.mc_world_updates_init.restype = ctypes.c_int
        L.mc_world_updates_init.argtypes = [ctypes.c_uint32]
        L.mc_world_updates_shutdown.argtypes = []
        L.mc_world_updates_install_torch_support_rule.restype = ctypes.c_int
        L.mc_world_updates_install_torch_support_rule.argtypes = [ctypes.c_void_p]
        L.mc_world_updates_notify.restype = ctypes.c_int
        L.mc_world_updates_notify.argtypes = [
            ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_uint32, ctypes.c_uint32,
        ]
        L.mc_world_updates_tick.restype = ctypes.c_uint32
        L.mc_world_updates_tick.argtypes = [
            ctypes.c_uint64, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p,
        ]
        L.mc_redstone_install.restype = ctypes.c_int
        L.mc_redstone_install.argtypes = [ctypes.c_void_p]
        L.mc_redstone_is_ready.restype = ctypes.c_int
        L.mc_redstone_tick_pump.argtypes = [ctypes.c_uint64]
        L.mc_redstone_on_world_change.argtypes = [
            ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_uint32, ctypes.c_uint32,
        ]
        L.mc_redstone_set_day_time.argtypes = [ctypes.c_int64]
        L.mc_redstone_set_entities.argtypes = [
            ctypes.POINTER(ctypes.c_double), ctypes.POINTER(ctypes.c_double),
            ctypes.POINTER(ctypes.c_double), ctypes.c_int,
        ]
        L.mc_redstone_interact.restype = ctypes.c_int
        L.mc_redstone_interact.argtypes = [
            ctypes.c_void_p, ctypes.c_int, ctypes.c_int, ctypes.c_int,
            ctypes.POINTER(ctypes.c_uint32),
        ]

        class Stats(ctypes.Structure):
            _fields_ = [
                ('wire_writes', ctypes.c_uint64), ('wire_evals', ctypes.c_uint64),
                ('lamp_writes', ctypes.c_uint64), ('lamp_off_sched', ctypes.c_uint64),
                ('lamp_off_dedup', ctypes.c_uint64), ('button_releases', ctypes.c_uint64),
                ('button_presses', ctypes.c_uint64), ('interact_lever', ctypes.c_uint64),
                ('repeater_writes', ctypes.c_uint64), ('comparator_writes', ctypes.c_uint64),
                ('observer_writes', ctypes.c_uint64), ('piston_extend', ctypes.c_uint64),
                ('piston_retract', ctypes.c_uint64), ('support_drops', ctypes.c_uint64),
                ('interact_repeater', ctypes.c_uint64), ('interact_comparator', ctypes.c_uint64),
                ('press_pending', ctypes.c_uint32),
                ('torch_toggles', ctypes.c_uint64), ('torch_burnouts', ctypes.c_uint64),
                ('daylight_writes', ctypes.c_uint64), ('plate_writes', ctypes.c_uint64),
                ('interact_daylight', ctypes.c_uint64),
                # round3 追加字段（保持 ABI 偏移；探针需同步结构体大小）
                ('tripwire_writes', ctypes.c_uint64), ('hook_writes', ctypes.c_uint64),
                ('piston_anim_moves', ctypes.c_uint64),
                ('piston_anim_finalize', ctypes.c_uint64),
            ]
        self.Stats = Stats
        L.mc_redstone_stats_get.argtypes = [ctypes.POINTER(Stats)]

        self.store = L.mc_store_create()
        assert self.store, 'mc_store_create failed'
        # (cx0, cz0, cx1, cz1) with cx1/cz1 exclusive: -1..0 loads chunks (-1,-1),(-1,0),(0,-1),(0,0)
        rc = L.mc_store_load_region(self.store, str(region).encode(), x0, z0, x0 + 2, z0 + 2, None)
        assert rc == 0, f'mc_store_load_region failed: {rc}'
        assert L.mc_world_updates_init(65536) == 0, 'engine init failed'
        assert L.mc_world_updates_install_torch_support_rule(self.store) == 0, 'torch support rule failed'
        assert L.mc_redstone_install(self.store) == 0, 'redstone install failed (state selftest?)'
        assert L.mc_redstone_is_ready() == 1

        self.tick = 0
        self.changes: list[tuple[int, int, int, int, int]] = []
        probe = self

        GET = ctypes.CFUNCTYPE(ctypes.c_uint32, ctypes.c_void_p, ctypes.c_int, ctypes.c_int, ctypes.c_int)
        SET = ctypes.CFUNCTYPE(ctypes.c_int, ctypes.c_void_p, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_uint32)

        def _get(_ctx, x, y, z):
            return probe.lib.mc_store_get(probe.store, x, y, z)

        def _set(_ctx, x, y, z, state):
            old = probe.lib.mc_store_get(probe.store, x, y, z)
            if probe.lib.mc_store_apply_silent(probe.store, x, y, z, state) == 0:
                return 0
            if old != state:
                probe.changes.append((x, y, z, old, state))
                probe.lib.mc_redstone_on_world_change(x, y, z, old, state)
            return 1

        self._get_cb = GET(_get)
        self._set_cb = SET(_set)

        class Iface(ctypes.Structure):
            _fields_ = [('ctx', ctypes.c_void_p), ('get_state', GET), ('set_state', SET)]
        self.Iface = Iface
        self.iface = Iface(None, self._get_cb, self._set_cb)

    # ---- registry helpers ----
    def find(self, name: str) -> int:
        b = self.lib.mc_reg_find_block(name.encode())
        assert b >= 0, f'unknown block {name}'
        return b

    def state_of(self, name: str, **props) -> int:
        b = self.find(name)
        keys = (ctypes.c_char_p * len(props))(*[k.encode() for k in props])
        vals = (ctypes.c_char_p * len(props))(*[str(v).encode() for v in props.values()])
        return int(self.lib.mc_reg_state_of(b, keys, vals, len(props)))

    def state_str(self, s: int) -> str:
        buf = ctypes.create_string_buffer(256)
        self.lib.mc_reg_state_string(s, buf, 256)
        return buf.value.decode()

    def get(self, x: int, y: int, z: int) -> int:
        return int(self.lib.mc_store_get(self.store, x, y, z))

    def part(self, x: int, y: int, z: int, key: str):
        m = re.search(rf'\b{key}=([^,\]]+)', self.state_str(self.get(x, y, z)))
        return m.group(1) if m else None

    # ---- world ops (mirror host: apply_silent + notify + redstone on_world_change) ----
    def put(self, x: int, y: int, z: int, state: int):
        old = self.get(x, y, z)
        if old == state:
            return
        assert self.lib.mc_store_apply_silent(self.store, x, y, z, state) == 1, \
            f'apply_silent failed at {(x, y, z)} (unloaded chunk?)'
        self.lib.mc_world_updates_notify(x, y, z, old, state)
        self.lib.mc_redstone_on_world_change(x, y, z, old, state)

    def step(self, n: int = 1):
        for _ in range(n):
            t = self.tick
            self.lib.mc_redstone_tick_pump(t)
            self.lib.mc_world_updates_tick(t, ctypes.byref(self.iface), None, None)
            self.tick += 1

    def set_entities(self, pts):
        n = len(pts)
        xs = (ctypes.c_double * max(n, 1))(*[p[0] for p in pts])
        ys = (ctypes.c_double * max(n, 1))(*[p[1] for p in pts])
        zs = (ctypes.c_double * max(n, 1))(*[p[2] for p in pts])
        self.lib.mc_redstone_set_entities(xs, ys, zs, n)

    def stats(self):
        st = self.Stats()
        self.lib.mc_redstone_stats_get(ctypes.byref(st))
        return st

    def close(self):
        self.lib.mc_world_updates_shutdown()
        self.lib.mc_store_destroy(self.store)


class Runner:
    def __init__(self):
        self.passed = 0
        self.failed = 0
        self.lines: list[str] = []

    def check(self, name: str, cond: bool, detail: str = ''):
        if cond:
            self.passed += 1
            tag = 'PASS'
        else:
            self.failed += 1
            tag = 'FAIL'
        line = f'[{tag}] {name}' + (f' — {detail}' if detail else '')
        print(line)
        self.lines.append(line)


def foundation(p: Probe, x: int, z: int):
    stone = p.state_of('stone')
    for dx in range(-1, 4):
        for dz in range(-1, 2):
            p.put(x + dx, Y - 1, z + dz, stone)


def run(dll: Path, region: Path) -> int:
    p = Probe(dll, region)
    R = Runner()
    stone = p.state_of('stone')
    redstone_block = p.state_of('redstone_block')
    torch_on = p.state_of('redstone_torch', lit='true')
    torch_off = p.state_of('redstone_torch', lit='false')
    wire0 = p.state_of('redstone_wire', east='none', north='none', south='none', west='none', power='0')

    def wire_power(x, y, z):
        m = re.search(r'\bpower=(\d+)', p.state_str(p.get(x, y, z)))
        return int(m.group(1)) if m else -1

    # =====================================================================
    # 1. Torch inversion (standing) + wire delivery, 2-tick delay
    # =====================================================================
    tx, ty, tz = 2, Y + 1, 2
    foundation(p, tx, tz)
    p.put(tx, Y, tz, stone)
    p.put(tx + 1, Y, tz, stone)                 # wire support
    p.put(tx + 1, ty, tz, wire0)                # wire east of torch
    p.put(tx, ty, tz, torch_on)                 # torch on stone
    p.step(1)                                   # wire evaluates against lit torch
    R.check('T1.1 torch initial lit=true', p.part(tx, ty, tz, 'lit') == 'true',
            p.state_str(p.get(tx, ty, tz)))
    R.check('T1.2 wire powered 15 by lit torch', wire_power(tx + 1, ty, tz) == 15,
            f'wire power={wire_power(tx + 1, ty, tz)}')

    # power the block beneath the torch (redstone_block replaces stone)
    p.put(tx, Y, tz, redstone_block)
    p.step(1)                                   # tick N: neighborChanged handled -> tick at N+2
    R.check('T1.3 still lit after notify tick (2-tick delay)', p.part(tx, ty, tz, 'lit') == 'true',
            p.state_str(p.get(tx, ty, tz)))
    p.step(1)                                   # tick N+1: still waiting
    R.check('T1.3b still lit at +1 tick', p.part(tx, ty, tz, 'lit') == 'true',
            p.state_str(p.get(tx, ty, tz)))
    p.step(1)                                   # tick N+2: scheduled torch tick fires
    R.check('T1.4 torch inverted to lit=false', p.part(tx, ty, tz, 'lit') == 'false',
            p.state_str(p.get(tx, ty, tz)))
    R.check('T1.5 wire drops to power=0 when torch off', wire_power(tx + 1, ty, tz) == 0,
            f'wire power={wire_power(tx + 1, ty, tz)}')

    # remove power -> lit false & no signal -> lit=true
    p.put(tx, Y, tz, stone)
    p.step(1)                                   # tick M: neighborChanged handled -> tick at M+2
    R.check('T1.6 still unlit after notify tick (2-tick delay)', p.part(tx, ty, tz, 'lit') == 'false',
            p.state_str(p.get(tx, ty, tz)))
    p.step(1)                                   # tick M+1
    R.check('T1.6b still unlit at +1 tick', p.part(tx, ty, tz, 'lit') == 'false',
            p.state_str(p.get(tx, ty, tz)))
    p.step(1)                                   # tick M+2: re-light
    R.check('T1.7 torch re-lit after power removed', p.part(tx, ty, tz, 'lit') == 'true',
            p.state_str(p.get(tx, ty, tz)))
    R.check('T1.8 wire powered 15 again', wire_power(tx + 1, ty, tz) == 15,
            f'wire power={wire_power(tx + 1, ty, tz)}')

    # ---- 1b. Wall torch inversion: facing=north, support to the south ----
    wx, wy, wz = 8, Y + 1, 8
    wall_on = p.state_of('redstone_wall_torch', facing='north', lit='true')
    p.put(wx, wy, wz + 1, stone)                # support block (south of torch = back)
    p.put(wx, wy, wz, wall_on)
    p.step(1)
    R.check('T1.9 wall torch initial lit=true', p.part(wx, wy, wz, 'lit') == 'true',
            p.state_str(p.get(wx, wy, wz)))
    p.put(wx, wy, wz + 1, redstone_block)       # power the support block
    p.step(3)                                   # notify + 2-tick delay
    R.check('T1.10 wall torch inverted to lit=false when support powered',
            p.part(wx, wy, wz, 'lit') == 'false', p.state_str(p.get(wx, wy, wz)))
    p.put(wx, wy, wz + 1, stone)
    p.step(3)
    R.check('T1.11 wall torch re-lit when support unpowered',
            p.part(wx, wy, wz, 'lit') == 'true', p.state_str(p.get(wx, wy, wz)))

    # ---- 1c. Torch placed directly on an already-powered block: turns off in 2 ticks ----
    px, py, pz = 12, Y + 1, 8
    p.put(px, Y, pz, redstone_block)
    p.put(px, py, pz, torch_on)                 # placement on powered block
    p.step(2)                                   # placement tick + 2-tick torch tick
    R.check('T1.12 torch placed on powered block turns off (2 ticks)',
            p.part(px, py, pz, 'lit') == 'false', p.state_str(p.get(px, py, pz)))

    # =====================================================================
    # 2. Burnout: 8 off-toggles within 60 ticks -> extinguished & 160-tick recovery
    # =====================================================================
    bx, by, bz = 8, Y + 1, 2
    foundation(p, bx, bz)
    p.put(bx, Y, bz, stone)
    p.put(bx, by, bz, torch_on)
    # Let the torch settle (no pending); then toggle 8 times.
    cycles = 0
    burnout_seen = False
    for _ in range(8):
        p.put(bx, Y, bz, redstone_block)
        p.step(3)                               # notify, +1, tick(+2) -> off
        p.put(bx, Y, bz, stone)
        p.step(3)                               # notify, +1, tick(+2) -> on (unless burnout)
        cycles += 1
        if p.part(bx, by, bz, 'lit') == 'false':
            burnout_seen = True
            break
    st = p.stats()
    R.check('T2.1 8 fast toggles trigger burnout', burnout_seen and st.torch_burnouts >= 1,
            f'cycles={cycles} lit={p.part(bx, by, bz, "lit")} burnouts={st.torch_burnouts} toggles={st.torch_toggles}')
    # stays off while power still present; then remove power -> must stay off during 160-tick window
    p.put(bx, Y, bz, stone)
    p.step(3)
    R.check('T2.2 burned-out torch stays off after power removed', p.part(bx, by, bz, 'lit') == 'false',
            p.state_str(p.get(bx, by, bz)))
    p.step(150)
    R.check('T2.3 still off before 160-tick recovery', p.part(bx, by, bz, 'lit') == 'false',
            p.state_str(p.get(bx, by, bz)))
    p.step(12)
    R.check('T2.4 torch recovers lit=true after 160-tick window', p.part(bx, by, bz, 'lit') == 'true',
            p.state_str(p.get(bx, by, bz)))

    # =====================================================================
    # 3. Daylight detector: 20-tick cadence, day curve, inverted, wire delivery
    # =====================================================================
    dx, dy, dz = 2, Y, 8
    p.put(dx, Y - 1, dz, stone)
    p.put(dx + 1, Y - 1, dz, stone)             # wire support
    det0 = p.state_of('daylight_detector', inverted='false', power='0')
    p.put(dx, dy, dz, det0)
    p.put(dx + 1, dy, dz, wire0)
    p.lib.mc_redstone_set_day_time(0)           # 0 = day -> 15
    # first evaluation at next 20-tick boundary (tickEntity gameTime % 20 == 0)
    flip_tick = None
    for _ in range(25):
        p.step(1)
        if p.part(dx, dy, dz, 'power') == '15':
            flip_tick = p.tick - 1              # tick index of the engine tick that flipped it
            break
    R.check('T3.0 daylight update happens on a 20-tick boundary', flip_tick is not None and flip_tick % 20 == 0,
            f'flip_tick={flip_tick}')
    R.check('T3.1 daylight power=15 at day_time=0', p.part(dx, dy, dz, 'power') == '15',
            p.state_str(p.get(dx, dy, dz)))
    R.check('T3.2 wire powered 15 by daylight detector', wire_power(dx + 1, dy, dz) == 15,
            f'wire power={wire_power(dx + 1, dy, dz)}')

    p.lib.mc_redstone_set_day_time(6000)
    p.step(20)                                  # boundary 40 -> round(7.5)=8
    R.check('T3.3 daylight power=8 at day_time=6000 (linear day curve)', p.part(dx, dy, dz, 'power') == '8',
            p.state_str(p.get(dx, dy, dz)))
    R.check('T3.4 wire powered 8', wire_power(dx + 1, dy, dz) == 8,
            f'wire power={wire_power(dx + 1, dy, dz)}')

    p.lib.mc_redstone_set_day_time(12000)
    p.step(20)                                  # boundary 60 -> 0 (night)
    R.check('T3.5 daylight power=0 at day_time=12000 (night)', p.part(dx, dy, dz, 'power') == '0',
            p.state_str(p.get(dx, dy, dz)))
    R.check('T3.6 wire drops to 0 at night', wire_power(dx + 1, dy, dz) == 0,
            f'wire power={wire_power(dx + 1, dy, dz)}')

    # inverted toggle via interaction API (right-click semantics), at night -> 15
    out = ctypes.c_uint32(0)
    rc = p.lib.mc_redstone_interact(p.store, dx, dy, dz, ctypes.byref(out))
    p.put(dx, dy, dz, int(out.value))
    p.step(1)                                   # wire notification processed
    R.check('T3.7 interact toggles inverted=true', p.part(dx, dy, dz, 'inverted') == 'true' and rc == 1,
            p.state_str(p.get(dx, dy, dz)))
    R.check('T3.8 inverted at night -> power=15', p.part(dx, dy, dz, 'power') == '15',
            p.state_str(p.get(dx, dy, dz)))
    R.check('T3.9 wire powered 15 by inverted detector', wire_power(dx + 1, dy, dz) == 15,
            f'wire power={wire_power(dx + 1, dy, dz)}')

    p.lib.mc_redstone_set_day_time(0)
    for _ in range(25):
        if p.part(dx, dy, dz, 'power') == '0':
            break
        p.step(1)
    R.check('T3.10 inverted at day -> power=0', p.part(dx, dy, dz, 'power') == '0',
            p.state_str(p.get(dx, dy, dz)))
    R.check('T3.11 wire 0 for inverted detector at day', wire_power(dx + 1, dy, dz) == 0,
            f'wire power={wire_power(dx + 1, dy, dz)}')
    R.check('T3.12 daylight_writes counted', p.stats().daylight_writes >= 4,
            f'daylight_writes={p.stats().daylight_writes}')

    # =====================================================================
    # 4. Pressure plates: stone (powered 15), light weighted (max 15), heavy (max 150)
    # =====================================================================
    p.set_entities([])
    p.step(1)

    def plate_case(label, x, z, block_name, points_expected):
        p.put(x, Y - 1, z, stone)
        p.put(x + 1, Y - 1, z, stone)           # wire support
        default_state = int(p.lib.mc_reg_block_default_state(p.find(block_name)))
        p.put(x, Y, z, default_state)
        p.put(x + 1, Y, z, wire0)
        base = p.get(x, Y, z)
        p.set_entities([])
        p.step(2)
        ok_rest = p.get(x, Y, z) == base and wire_power(x + 1, Y, z) == 0
        R.check(f'T4.{label}.1 unpowered with no entities', ok_rest,
                f'base={base} now={p.state_str(p.get(x, Y, z))} wire={wire_power(x + 1, Y, z)}')
        for pts, expect in points_expected:
            p.set_entities(pts)
            p.step(2)                           # pump schedules same-tick PLATE_TICK, engine writes
            cur = p.get(x, Y, z)
            if p.part(x, Y, z, 'powered') is not None:
                got = 15 if p.part(x, Y, z, 'powered') == 'true' else 0
            else:
                got = int(p.part(x, Y, z, 'power'))
            w = wire_power(x + 1, Y, z)
            R.check(f'T4.{label}.{len(pts)} entities -> {expect}', got == expect and w == expect,
                    f'{p.state_str(cur)} (signal={got}) wire={w}')
        # leave -> releases
        p.set_entities([])
        p.step(2)
        released = p.get(x, Y, z) == base and wire_power(x + 1, Y, z) == 0
        R.check(f'T4.{label}.release resets to unpowered', released,
                f'{p.state_str(p.get(x, Y, z))} wire={wire_power(x + 1, Y, z)}')

    def at(cx, cz, n=1, dy=0.0625):
        return [(cx + 0.5, Y + dy, cz + 0.5)] * n

    # stone plate: 1 player -> powered=true / wire 15
    plate_case('stone', 2, 12, 'stone_pressure_plate', [
        (at(2, 12, 1), 15),
    ])
    # light weighted (gold, maxWeight=15): 1 -> ceil(1/15*15)=1; 5 -> 5; 15 -> 15
    plate_case('light', 6, 12, 'light_weighted_pressure_plate', [
        (at(6, 12, 1), 1),
        (at(6, 12, 5), 5),
        (at(6, 12, 15), 15),
    ])
    # heavy weighted (iron, maxWeight=150): 1 -> 1; 10 -> ceil(1)=1; 15 -> ceil(1.5)=2; 150 -> 15
    plate_case('heavy', 10, 12, 'heavy_weighted_pressure_plate', [
        (at(10, 12, 1), 1),
        (at(10, 12, 10), 1),
        (at(10, 12, 15), 2),
        (at(10, 12, 150), 15),
    ])
    # oak (wood-style) plate: powered bool, 15
    plate_case('oak', 14, 12, 'oak_pressure_plate', [
        (at(14, 12, 1), 15),
    ])
    R.check('T4.stats plate_writes counted', p.stats().plate_writes >= 10,
            f'plate_writes={p.stats().plate_writes}')

    # =====================================================================
    # 5. Support drop still works for torch with new lit logic
    # =====================================================================
    sx, sy, sz = 14, Y + 1, 2
    p.put(sx, Y, sz, stone)
    p.put(sx, sy, sz, torch_on)
    p.step(1)
    p.put(sx, Y, sz, 0)                         # remove support
    p.step(2)
    R.check('T5.1 standing redstone torch drops without support', p.get(sx, sy, sz) == 0,
            p.state_str(p.get(sx, sy, sz)))

    total = R.passed + R.failed
    print(f'[SUMMARY] round2 probe: {R.passed}/{total} PASS, {R.failed} FAIL')
    p.close()
    return 0 if R.failed == 0 else 1


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--dll', type=Path, default=Path('build/native/msvc-x64-rel/mcchajian_bridge.dll'))
    ap.add_argument('--region', type=Path, default=Path('J:/MC-chajian/fixtures/world-20261209/region'))
    args = ap.parse_args()
    return run(args.dll, args.region)


if __name__ == '__main__':
    sys.exit(main())
