#!/usr/bin/env python3
"""Headless crafting-table probe: place/open crafting table, shift-click oak_log into
the 3x3 grid, verify recipe result oak_planks x4, take result and check consumption."""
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


def latest_content(bot, start):
    for p in reversed(bot.packets[start:]):
        if p[0] == 0x12:
            ci = parse_inventory(p[1])
            return ci, {s[0]: (s[1], s[2]) for s in ci['slots']}
    return None, {}


def wait_content(bot, start, predicate, timeout=3.0, interval=0.08):
    """Poll Window Items content until predicate(ci, slots) holds (or timeout).

    第 139 轮（round 101）消抖：服务端点击/creative slot 的 Window Items 内容包在负载下
    可能晚于固定 sleep 到达（r140/r141 批次首跑出现“读回滞后一次点击”导致误报）；这里
    只用于首阶段（初始内容 / 原木入格+结果 / 取结果），等待**期望状态**出现（断言不变：
    超时后仍按实际末态断言失败）。后续 shaped 阶段保持原 sleep+读回逻辑。
    """
    deadline = time.time() + timeout
    ci, slots = latest_content(bot, start)
    while time.time() < deadline:
        if ci is not None and predicate(ci, slots):
            return ci, slots
        time.sleep(interval)
        ci, slots = latest_content(bot, start)
    return ci, slots


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, required=True)
    ap.add_argument('--region', type=Path, required=True)
    ap.add_argument('--out', type=Path, required=True)
    ap.add_argument('--seconds', type=int, default=30)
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
    (out / 'tools/codegen').mkdir(parents=True, exist_ok=True)
    (out / 'tools/codegen/deps-cp.txt').write_bytes(
        (root / 'tools/codegen/deps-cp.txt').read_bytes())
    ops = out / 'ops.json'
    ops.write_text(json.dumps([{'uuid': str(uuid.UUID(bytes=offline_uuid('ProbeA'))),
                                'name': 'ProbeA', 'level': 4,
                                'bypassesPlayerLimit': False}]), encoding='utf8')
    port = free_port()
    classes = f'{root}/java/rt/build/classes;{root}/java/demo/build/classes'
    cmd = [str(args.host), '40', '--fast', '--no-probe', '--net-port', str(port),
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
        table = item_id('CRAFTING_TABLE')
        log_item = item_id('OAK_LOG')
        planks = item_id('OAK_PLANKS')

        bot.creative_slot(36, 1, table)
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
        result['checks']['table_placed'] = placed is not None
        st = len(bot.packets)
        bot.use_item_on(0, -59, 0, 1, 2)
        time.sleep(1.2)
        openp = next((p[1] for p in bot.packets[st:] if p[0] == 0x39), None)
        if openp is not None:
            wid, off = read_vi(openp)
            wtype, off = read_vi(openp, off)
            result['window'] = {'id': wid, 'type': wtype}
            result['checks']['crafting_window_type'] = wtype == 12
            ci, slots = wait_content(bot, st, lambda c, sl: c['count'] == 46)
            result['initial_content'] = ci
            result['checks']['crafting_content_slots'] = ci is not None and ci['count'] == 46
            bot.creative_slot(36, 1, log_item)
            ci, slots = wait_content(bot, st, lambda c, sl: sl.get(37) == (log_item, 1))
            state = ci['state'] if ci else 1
            # Shift-click hotbar 0 (window slot 10+27=37) -> crafting grid slot 1.
            click(bot, wid, state, 37, 0, 1)
            ci, slots = wait_content(
                bot, st, lambda c, sl: sl.get(1) == (log_item, 1) and sl.get(0) == (planks, 4))
            result['after_place'] = ci
            result['after_place_nonempty'] = {k: v for k, v in slots.items() if v[1]}
            result['checks']['log_moved_to_grid'] = slots.get(1) == (log_item, 1)
            result['checks']['recipe_result_oak_planks'] = slots.get(0) == (planks, 4)
            if ci is not None:
                # Shift-click result slot 0 -> player; consumes grid input.
                click(bot, wid, ci['state'], 0, 0, 1)
                ci2, slots2 = wait_content(
                    bot, st, lambda c, sl: sl.get(0, (0, 0))[0] != planks
                    and any(sl.get(s, (0, 0))[0] == planks for s in range(10, 46)))
                result['after_take'] = ci2
                result['after_take_nonempty'] = {k: v for k, v in slots2.items() if v[1]}
                result['checks']['grid_consumed'] = slots2.get(1, (0, 0))[0] != log_item
                result['checks']['result_taken_to_player'] = (
                    slots2.get(0, (0, 0))[0] != planks and
                    any(slots2.get(s, (0, 0))[0] == planks for s in range(10, 46)))

                # Shaped 2x2 recipe: 4 oak_planks at grid (1,2,4,5) -> crafting_table x1.
                # Uses the menu cursor: pick up planks, right-click one into each cell.
                bot.creative_slot(36, 4, planks)
                time.sleep(0.4)
                ci3, slots3 = latest_content(bot, 0)
                state = ci3['state']
                click(bot, wid, state, 37, 0, 0)  # pick up 4 planks (hotbar0)
                time.sleep(0.45)
                ci3, slots3 = latest_content(bot, 0)
                state = ci3['state']
                for gslot in (1, 2, 4, 5):
                    click(bot, wid, state, gslot, 1, 0)  # right-click: place one
                    time.sleep(0.4)
                    ci3, slots3 = latest_content(bot, 0)
                    state = ci3['state']
                result['shaped_grid_nonempty'] = {k: v for k, v in slots3.items() if v[1]}
                result['checks']['shaped_grid_placed'] = all(
                    slots3.get(g, (0, 0)) == (planks, 1) for g in (1, 2, 4, 5))
                result['checks']['shaped_result_crafting_table'] = (
                    slots3.get(0) == (table, 1))
                click(bot, wid, state, 0, 0, 1)  # shift-click result
                time.sleep(0.8)
                ci4, slots4 = latest_content(bot, 0)
                result['after_shaped_take'] = ci4
                result['after_shaped_take_nonempty'] = {k: v for k, v in slots4.items() if v[1]}
                result['checks']['shaped_grid_consumed'] = all(
                    slots4.get(g, (0, 0))[0] != planks for g in (1, 2, 4, 5))
                result['checks']['shaped_result_to_player'] = (
                    slots4.get(0, (0, 0))[0] != table and
                    any(slots4.get(s, (0, 0))[0] == table for s in range(10, 46)))

                # Shaped 3x3 recipe: iron pickaxe = III / _S_ / _S_ via cursor right-clicks.
                ingot = item_id('IRON_INGOT')
                stick = item_id('STICK')
                pick = item_id('IRON_PICKAXE')
                bot.creative_slot(37, 3, ingot)
                bot.creative_slot(38, 2, stick)
                time.sleep(0.45)
                ci5, slots5 = latest_content(bot, 0)
                state = ci5['state']
                click(bot, wid, state, 38, 0, 0)  # pick up 3 iron ingots (hotbar1 -> window 38)
                time.sleep(0.45)
                ci5, slots5 = latest_content(bot, 0)
                state = ci5['state']
                for gslot in (1, 2, 3):
                    click(bot, wid, state, gslot, 1, 0)
                    time.sleep(0.4)
                    ci5, slots5 = latest_content(bot, 0)
                    state = ci5['state']
                click(bot, wid, state, 39, 0, 0)  # pick up 2 sticks (hotbar2 -> window 39)
                time.sleep(0.45)
                ci5, slots5 = latest_content(bot, 0)
                state = ci5['state']
                for gslot in (5, 8):
                    click(bot, wid, state, gslot, 1, 0)
                    time.sleep(0.4)
                    ci5, slots5 = latest_content(bot, 0)
                    state = ci5['state']
                result['scenes'] = result.get('scenes', {})
                result['scenes']['grid_3x3'] = {k: v for k, v in slots5.items() if v[1]}
                result['checks']['shaped_3x3_grid_placed'] = all(
                    slots5.get(g, (0, 0))[0] in (ingot, stick) for g in (1, 2, 3, 5, 8))
                result['checks']['shaped_3x3_result_pickaxe'] = (
                    slots5.get(0) == (pick, 1))
                click(bot, wid, state, 0, 0, 1)  # shift-click result
                time.sleep(0.9)
                ci6, slots6 = latest_content(bot, 0)
                result['after_3x3_take_nonempty'] = {k: v for k, v in slots6.items() if v[1]}
                result['checks']['shaped_3x3_grid_consumed'] = all(
                    slots6.get(g, (0, 0))[0] not in (ingot, stick) for g in (1, 2, 3, 5, 8))
                result['checks']['shaped_3x3_result_to_player'] = (
                    slots6.get(0, (0, 0))[0] != pick and
                    any(slots6.get(s, (0, 0))[0] == pick for s in range(10, 46)))
        bot.close()
        bot = None
    finally:
        if bot is not None:
            bot.close()
        proc.wait(timeout=args.seconds + 15)
    result['host_exit'] = proc.returncode
    failed = [k for k, v in result['checks'].items() if not v]
    result['failed'] = failed
    result['pass'] = not failed
    (out / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2),
                                     encoding='utf8')
    print(json.dumps({k: v for k, v in result.items() if k not in
                      ('initial_content', 'after_place', 'after_take')}, ensure_ascii=False))
    return 0 if not failed else 1


if __name__ == '__main__':
    sys.exit(main())
