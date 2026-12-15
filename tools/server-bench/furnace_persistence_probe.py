#!/usr/bin/env python3
"""Furnace persistence probe: start smelting, close and restart the host, reopen the
furnace and verify timers (lit/cook) resumed and output is produced after restart."""
from __future__ import annotations

import argparse
import json
import os
import shutil
import struct
import sys
import time
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from functional_probe import Bot, free_port, item_id, offline_uuid, read_vi, vi
from persistence_probe import parse_inventory
from container_cursor_probe import click, connect, start_host, latest_content


def open_furnace(bot):
    st = len(bot.packets)
    bot.use_item_on(0, -59, 0, 1, 2)
    end = time.time() + 2.5
    openp = None
    while time.time() < end and openp is None:
        openp = next((p[1] for p in bot.packets[st:] if p[0] == 0x39), None)
        time.sleep(0.05)
    time.sleep(0.4)
    data = []
    for p in bot.packets[st:]:
        if p[0] == 0x13:
            o = 0
            w, o = read_vi(p[1], o)
            prop = struct.unpack_from('>h', p[1], o)[0]
            val = struct.unpack_from('>h', p[1], o + 2)[0]
            data.append((prop, val))
    ci, slots = latest_content(bot, st)
    return openp, data, ci, slots


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, required=True)
    ap.add_argument('--region', type=Path, required=True)
    ap.add_argument('--out', type=Path, required=True)
    ap.add_argument('--seconds', type=int, default=10)
    args = ap.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.out.resolve()
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    world = out / 'world'
    shutil.copytree(args.region, world / 'region')
    for name in ('level.dat', 'data'):
        src = args.region.parent / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.exists():
            (world / name).write_bytes(src.read_bytes())
    ops = out / 'ops.json'
    ops.write_text(json.dumps([{'uuid': str(uuid.UUID(bytes=offline_uuid('ProbeA'))),
                                'name': 'ProbeA', 'level': 4,
                                'bypassesPlayerLimit': False}]), encoding='utf8')
    classes = f'{root}/java/rt/build/classes;{root}/java/demo/build/classes'
    result = {'checks': {}}
    raw = item_id('RAW_IRON')
    coal = item_id('COAL')
    ingot = item_id('IRON_INGOT')
    furnace = item_id('FURNACE')

    # ---- host 1: place furnace, feed raw iron + coal, start cooking, close mid-way ----
    port = free_port()
    proc = start_host(args.host, out, world, port, args.seconds, ops, classes)
    bot = None
    try:
        bot = connect(port, result)
        time.sleep(1.0)
        bot.creative_slot(36, 1, furnace)
        time.sleep(0.35)
        bot.use_item_on(0, -60, 0, 1, 1)
        time.sleep(0.5)
        bot.creative_slot(36, 1, raw)
        time.sleep(0.3)
        bot.creative_slot(37, 1, coal)
        time.sleep(0.3)
        openp, data, ci, slots = open_furnace(bot)
        if openp is None or ci is None:
            raise RuntimeError('furnace did not open in host1')
        wid, off = read_vi(openp)
        click(bot, wid, ci['state'], 30, 0, 1)  # raw iron -> input
        time.sleep(0.6)
        ci, slots = latest_content(bot, 0)
        click(bot, wid, ci['state'], 31, 0, 1)  # coal -> fuel (ignites)
        time.sleep(2.2)  # ~44 ticks of cooking
        # Close window, leave game; host saves block entity on exit.
        bot.container_close(wid)
        time.sleep(0.3)
        bot.close()
        bot = None
    finally:
        if bot is not None:
            bot.close()
        proc.wait(timeout=args.seconds + 15)
    result['host1_exit'] = proc.returncode

    # ---- host 2: reopen same furnace; timers must resume, output appears ----
    port = free_port()
    proc = start_host(args.host, out, world, port, args.seconds, ops, classes)
    bot = None
    try:
        bot = connect(port, result)
        time.sleep(1.0)
        openp, data, ci, slots = open_furnace(bot)
        result['reopen_data'] = data
        result['reopen_slots'] = {k: v for k, v in slots.items() if v[1]}
        result['checks']['furnace_reopened'] = openp is not None and ci is not None
        # First four 0x13 values are the initial ContainerData snapshot.
        d = dict(data[:4])
        result['checks']['lit_timer_resumed'] = d.get(0, 0) > 0
        result['checks']['cook_timer_resumed'] = d.get(2, 0) > 0
        result['checks']['input_restored'] = slots.get(0) == (raw, 1)
        if openp is not None and ci is not None:
            wid, off = read_vi(openp)
            output = None
            end = time.time() + 12.0
            while time.time() < end:
                _, _, ci2, slots2 = open_furnace(bot) if False else (None, None, None, None)
                # Re-read latest content from the open window without reopening.
                last = None
                for p in reversed(bot.packets):
                    if p[0] == 0x12:
                        last = parse_inventory(p[1])
                        break
                if last is not None:
                    ls = {s[0]: (s[1], s[2]) for s in last['slots']}
                    if ls.get(2, (0, 0))[0] == ingot:
                        output = last
                        break
                time.sleep(0.25)
            result['output_after_restart'] = output
            result['checks']['output_after_restart'] = output is not None
        bot.close()
        bot = None
    finally:
        if bot is not None:
            bot.close()
        proc.wait(timeout=args.seconds + 15)
    result['host2_exit'] = proc.returncode
    failed = [k for k, v in result['checks'].items() if not v]
    result['failed'] = failed
    result['pass'] = not failed
    (out / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2),
                                     encoding='utf8')
    print(json.dumps(result, ensure_ascii=False))
    return 0 if not failed else 1


if __name__ == '__main__':
    sys.exit(main())
