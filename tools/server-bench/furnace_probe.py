#!/usr/bin/env python3
"""Headless furnace probe: shift-click input/fuel into a real block entity, wait for
vanilla 200-tick smelting, verify Container Set Data(0x13), output slot, lit block
state updates and output extraction."""
from __future__ import annotations

import argparse
import json
import os
import shutil
import struct
import subprocess
import sys
import time
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from functional_probe import (Bot, free_port, item_id, offline_uuid, read_vi, vi,
                              unpack_block_pos)
from persistence_probe import parse_inventory


def click(bot, window, state, slot, button=0, mode=1):
    body = (vi(window) + vi(state) + struct.pack('>h', slot) + bytes([button]) +
            vi(mode) + vi(0) + b'\x00')
    bot.send(0x11, body)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, required=True)
    ap.add_argument('--region', type=Path, required=True)
    ap.add_argument('--out', type=Path, required=True)
    ap.add_argument('--seconds', type=int, default=45)
    ap.add_argument('--classes', type=Path)
    ap.add_argument('--demo', type=Path)
    args = ap.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    if any(out.iterdir()):
        ap.error('--out must be a new or empty scratch directory')
    world = out / 'world'
    shutil.copytree(args.region, world / 'region')
    for name in ('level.dat', 'data'):
        src = args.region.parent / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.exists():
            (world / name).write_bytes(src.read_bytes())
    (out / 'tools/codegen').mkdir(parents=True, exist_ok=True)
    (out / 'tools/codegen/deps-cp.txt').write_bytes(
        (root / 'tools/codegen/deps-cp.txt').read_bytes())
    ops = out / 'ops.json'
    ops.write_text(json.dumps([{'uuid': str(uuid.UUID(bytes=offline_uuid('ProbeA'))),
                                'name': 'ProbeA', 'level': 4,
                                'bypassesPlayerLimit': False}]), encoding='utf8')
    port = free_port()
    classes = os.pathsep.join(str(p.resolve()) for p in (
        args.classes or root / 'java/rt/build/classes',
        args.demo or root / 'java/demo/build/classes'))
    cmd = [str(args.host.resolve()), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(world / 'region'),
           '--store-area', '4', '--hold-seconds', str(args.seconds),
           '--classes', classes, '--max-players', '4']
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env['ASTRIUM_LITE'] = '0'
    env['MCCHAJIAN_OPS_JSON'] = str(ops)
    log = (out / 'host.log').open('wb')
    proc = subprocess.Popen(cmd, cwd=out, env=env, stdout=log, stderr=subprocess.STDOUT)
    log.close()
    result = {'checks': {}}
    bot = None
    try:
        for _ in range(80):
            try:
                bot = Bot(port, 1, 'ProbeA', result)
                bot.start()
                if bot.ready.wait(3):
                    break
                if bot.error and '正在启动' in bot.error:
                    bot.close()
                    time.sleep(0.15)
                    continue
                raise RuntimeError('join failed: ' + str(bot.error))
            except OSError:
                time.sleep(0.15)
        else:
            raise RuntimeError('host not ready')
        time.sleep(1.0)
        furnace_item = item_id('FURNACE')
        raw = item_id('RAW_IRON')
        coal = item_id('COAL')
        ingot = item_id('IRON_INGOT')

        # Place furnace at (0,-59,0) against ground top (0,-60,0).
        bot.creative_slot(36, 1, furnace_item)
        time.sleep(0.4)
        bot.use_item_on(0, -60, 0, 1, 1)
        placed = None
        end = time.time() + 2.5
        while time.time() < end and placed is None:
            for p in bot.packets:
                if p[0] == 0x08:
                    x, y, z = unpack_block_pos(struct.unpack('>q', p[1][:8])[0])
                    st, _ = read_vi(p[1], 8)
                    if (x, y, z) == (0, -59, 0) and st != 0:
                        placed = st
            time.sleep(0.05)
        result['furnace_state_initial'] = placed
        result['checks']['furnace_placed'] = placed is not None

        # Open the furnace GUI.
        st = len(bot.packets)
        bot.use_item_on(0, -59, 0, 1, 2)
        end = time.time() + 2.5
        openp = contentp = None
        while time.time() < end and (openp is None or contentp is None):
            for p in bot.packets[st:]:
                if p[0] == 0x39 and openp is None:
                    openp = p[1]
                elif p[0] == 0x12 and contentp is None:
                    contentp = p[1]
            time.sleep(0.05)
        time.sleep(0.4)
        result['checks']['window_open_and_content'] = openp is not None and contentp is not None
        if openp is not None:
            wid, off = read_vi(openp)
            wtype, off = read_vi(openp, off)
            result['window'] = {'id': wid, 'type': wtype}
            result['checks']['furnace_window_type'] = wtype == 14
            if contentp is not None:
                ci = parse_inventory(contentp)
                result['initial_content'] = ci
                result['checks']['furnace_content_slots'] = ci['count'] == 39
            data_init = []
            for p in bot.packets[st:]:
                if p[0] == 0x13:
                    off2 = 0
                    w, off2 = read_vi(p[1], off2)
                    prop = struct.unpack_from('>h', p[1], off2)[0]
                    val = struct.unpack_from('>h', p[1], off2 + 2)[0]
                    data_init.append((w, prop, val))
            result['initial_data'] = data_init
            result['checks']['furnace_initial_data'] = len(data_init) >= 4

            # Put raw iron in hotbar 0 and coal in hotbar 1.
            bot.creative_slot(36, 1, raw)
            time.sleep(0.35)
            bot.creative_slot(37, 1, coal)
            time.sleep(0.35)

            state = 1
            for p in bot.packets[st:]:
                if p[0] == 0x12:
                    _, o = read_vi(p[1]); state, o = read_vi(p[1], o)
            # Window slot mapping: furnace 0..2 top; main 3..29; hotbar 30..38.
            # Shift-click (mode=1) routes smeltable -> input, fuel -> fuel.
            click(bot, wid, state, 30, 0, 1)
            time.sleep(0.8)
            for p in bot.packets[st:]:
                if p[0] == 0x12:
                    _, o = read_vi(p[1]); state, o = read_vi(p[1], o)
            click(bot, wid, state, 31, 0, 1)
            time.sleep(0.8)
            for p in bot.packets[st:]:
                if p[0] == 0x12:
                    _, o = read_vi(p[1]); state, o = read_vi(p[1], o)
            # Check top slots after routing: input=raw iron, fuel=coal.
            top = None
            for p in reversed(bot.packets[st:]):
                if p[0] == 0x12:
                    top = parse_inventory(p[1])
                    break
            result['after_route'] = top
            result['checks']['route_snapshot'] = top is not None and top['window'] == wid
            if top:
                slots = {s[0]: (s[1], s[2]) for s in top['slots']}
                result['checks']['route_input_raw_iron'] = slots.get(0) == (raw, 1)
                result['fuel_slot_after_route'] = slots.get(1)
                # Coal is consumed on ignition (vanilla), so the post-click snapshot may
                # already show an empty fuel slot; fuel acceptance is proven by lit/progress.

            # Wait for 200 ticks of cooking (host runs 20 Hz while holding).
            cook_start = time.time()
            progress_seen = []
            lit_updates = []
            output_seen = None
            cursor = st
            states = []
            while time.time() - cook_start < 22.0:
                pending = bot.packets[cursor:]
                cursor += len(pending)
                for p in pending:
                    if p[0] == 0x13:
                        o = 0
                        w, o = read_vi(p[1], o)
                        prop = struct.unpack_from('>h', p[1], o)[0]
                        val = struct.unpack_from('>h', p[1], o + 2)[0]
                        if w == wid:
                            progress_seen.append((prop, val))
                    elif p[0] == 0x08:
                        x, y, z = unpack_block_pos(struct.unpack('>q', p[1][:8])[0])
                        s2, _ = read_vi(p[1], 8)
                        if (x, y, z) == (0, -59, 0):
                            lit_updates.append(s2)
                    elif p[0] == 0x12:
                        ci = parse_inventory(p[1])
                        if ci['window'] != wid:
                            continue
                        states.append(ci['state'])
                        slots = {s[0]: (s[1], s[2]) for s in ci['slots']}
                        if slots.get(2, (0, 0))[0] == ingot:
                            output_seen = ci
                if output_seen is not None and any(v > 0 for _, v in progress_seen):
                    break
                time.sleep(0.2)
            result['progress_events'] = progress_seen[:30]
            result['progress_count'] = len(progress_seen)
            result['lit_block_updates'] = lit_updates[:20]
            result['output'] = output_seen
            result['states'] = states
            result['checks']['cook_progress_13'] = any(k == 2 and 0 < v < 200 for k, v in progress_seen)
            result['checks']['cooking_duration'] = (3, 200) in progress_seen
            result['checks']['fuel_duration'] = (1, 1600) in progress_seen
            # Opening, two clicks, fuel ignition and completion can refresh slots.
            # Timer-only updates must not invalidate the state id or resend contents.
            result['checks']['progress_without_full_images'] = (
                3 <= len(states) <= 7 and len(set(states)) == len(states)
                and len([v for prop, v in progress_seen if prop == 2]) > 10)
            result['checks']['output_extracted_to_player'] = False
            result['checks']['cook_output_iron_ingot'] = output_seen is not None
            result['checks']['lit_block_state_changed'] = any(
                s != placed for s in lit_updates if s != 0)
            result['checks']['fuel_burned_lit_or_progress'] = (
                any(s != placed for s in lit_updates if s != 0) or
                any(v > 0 for _, v in progress_seen))
            if output_seen is not None:
                slots = {s[0]: (s[1], s[2]) for s in output_seen['slots']}
                # Extract output with shift-click on slot 2.
                state = output_seen['state']
                click(bot, wid, state, 2, 0, 1)
                extracted = None
                end = time.time() + 3.0
                while time.time() < end:
                    time.sleep(0.15)
                    latest = None
                    for p in reversed(bot.packets[st:]):
                        if p[0] == 0x12:
                            latest = parse_inventory(p[1])
                            break
                    if latest is not None:
                        ls = {s[0]: (s[1], s[2]) for s in latest['slots']}
                        if ls.get(2, (0, 0))[0] != ingot:
                            extracted = latest
                            break
                if extracted is None:
                    for p in reversed(bot.packets[st:]):
                        if p[0] == 0x12:
                            extracted = parse_inventory(p[1])
                            break
                result['after_extract'] = extracted
                if extracted:
                    es = {s[0]: (s[1], s[2]) for s in extracted['slots']}
                    result['checks']['output_extracted_to_player'] = (
                        es.get(2, (0, 0))[0] != ingot and
                        any(es.get(s, (0, 0))[0] == ingot for s in range(3, 39)))
        bot.close()
        bot = None
    finally:
        if bot is not None:
            bot.close()
        proc.wait(timeout=args.seconds + 15)
    result['host_exit'] = proc.returncode
    result['checks']['clean_exit'] = proc.returncode == 0
    failed = [k for k, v in result['checks'].items() if not v]
    result['failed'] = failed
    result['pass'] = not failed
    (out / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2),
                                     encoding='utf8')
    print(json.dumps({k: v for k, v in result.items() if k not in
                      ('after_route', 'output', 'after_extract', 'initial_content')},
                     ensure_ascii=False))
    return 0 if not failed else 1


if __name__ == '__main__':
    sys.exit(main())
