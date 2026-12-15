#!/usr/bin/env python3
"""Headless cursor/container probe: pick up stone into the menu cursor, place it in a
chest, close/reopen, restart the host and verify chest contents persist."""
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


def click(bot, window, state, slot, button=0, mode=0):
    body = (vi(window) + vi(state) + struct.pack('>h', slot) + bytes([button]) +
            vi(mode) + vi(0) + b'\x00')
    bot.send(0x11, body)


def latest_content(bot, start):
    for p in reversed(bot.packets[start:]):
        if p[0] == 0x12:
            ci = parse_inventory(p[1])
            return ci, {s[0]: (s[1], s[2]) for s in ci['slots']}
    return None, {}


def start_host(host, out, world, port, seconds, ops, classes):
    (out / 'tools/codegen').mkdir(parents=True, exist_ok=True)
    (out / 'tools/codegen/deps-cp.txt').write_bytes(
        (Path(__file__).resolve().parents[2] / 'tools/codegen/deps-cp.txt').read_bytes())
    cmd = [str(host), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(world / 'region'),
           '--store-area', '4', '--hold-seconds', str(seconds),
           '--classes', classes, '--max-players', '4']
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env['ASTRIUM_LITE'] = '0'
    env['MCCHAJIAN_OPS_JSON'] = str(ops)
    log = (out / 'host.log').open('wb')
    proc = subprocess.Popen(cmd, cwd=out, env=env, stdout=log, stderr=subprocess.STDOUT)
    log.close()
    return proc


def connect(port, result, attempts=80):
    for _ in range(attempts):
        try:
            bot = Bot(port, 1, 'ProbeA', result)
            bot.start()
            if bot.ready.wait(3):
                return bot
            if bot.error and '正在启动' in bot.error:
                bot.close()
                time.sleep(0.15)
                continue
            raise RuntimeError('join failed: ' + str(bot.error))
        except OSError:
            time.sleep(0.15)
    raise RuntimeError('host not ready')


def open_chest(bot, start):
    st = len(bot.packets)
    bot.use_item_on(0, -59, 0, 1, 2)
    end = time.time() + 2.5
    openp = None
    while time.time() < end and openp is None:
        openp = next((p[1] for p in bot.packets[st:] if p[0] == 0x39), None)
        time.sleep(0.05)
    time.sleep(0.35)
    if openp is None:
        return None, None, {}
    wid, off = read_vi(openp)
    wtype, off = read_vi(openp, off)
    ci, slots = latest_content(bot, st)
    return {'id': wid, 'type': wtype}, ci, slots


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, required=True)
    ap.add_argument('--region', type=Path, required=True)
    ap.add_argument('--out', type=Path, required=True)
    ap.add_argument('--seconds', type=int, default=14)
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
    chest = item_id('CHEST')
    stone = item_id('STONE')

    # ---- host 1: place chest, cursor-pick stone, place into chest, close ----
    port = free_port()
    proc = start_host(args.host, out, world, port, args.seconds, ops, classes)
    bot = None
    try:
        bot = connect(port, result)
        time.sleep(1.0)
        bot.creative_slot(36, 1, chest)
        time.sleep(0.35)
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
        result['placed_state'] = placed
        result['checks']['chest_placed'] = placed is not None
        # Re-fill hotbar0 with stone (creative slot does not consume on place).
        bot.creative_slot(36, 64, stone)
        time.sleep(0.35)
        win, ci, slots = open_chest(bot, len(bot.packets))
        result['window'] = win
        result['checks']['chest_window_type'] = win is not None and win['type'] == 2
        if win and ci:
            # Pick up hotbar 0 (window slot 54): cursor becomes stone x64.
            click(bot, win['id'], ci['state'], 54, 0, 0)
            time.sleep(0.6)
            ci2, slots2 = latest_content(bot, 0)
            result['after_pickup'] = {k: v for k, v in slots2.items() if v[1]}
            result['checks']['cursor_pickup_hotbar_empty'] = slots2.get(54, (0, 0))[0] != stone
            # Place cursor into chest slot 0.
            click(bot, win['id'], ci2['state'], 0, 0, 0)
            time.sleep(0.6)
            ci3, slots3 = latest_content(bot, 0)
            result['after_deposit'] = {k: v for k, v in slots3.items() if v[1]}
            result['checks']['chest_slot0_stone64'] = slots3.get(0) == (stone, 64)
            if ci3:
                bot.container_close(win['id'])
                time.sleep(0.3)
        bot.close()
        bot = None
    finally:
        if bot is not None:
            bot.close()
        proc.wait(timeout=args.seconds + 15)
    result['host1_exit'] = proc.returncode

    # ---- host 2: reopen chest after restart; contents must persist ----
    port = free_port()
    proc = start_host(args.host, out, world, port, args.seconds, ops, classes)
    bot = None
    try:
        bot = connect(port, result)
        time.sleep(1.0)
        win, ci, slots = open_chest(bot, len(bot.packets))
        result['reopen_window'] = win
        result['reopen_nonempty'] = {k: v for k, v in slots.items() if v[1]}
        result['checks']['reopen_chest_type'] = win is not None and win['type'] == 2
        result['checks']['chest_content_persisted'] = slots.get(0) == (stone, 64)
        result['checks']['player_hotbar_empty_after_restart'] = slots.get(54, (0, 0))[0] != stone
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
