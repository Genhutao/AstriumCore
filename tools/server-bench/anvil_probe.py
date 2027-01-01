#!/usr/bin/env python3
"""B1b protocol probe: anvil (MenuType 8) rename / enchant-combine / conflict / XP cost.

Flow (survival op ProbeA, temp world copy):
  1. place anvil, give diamond_sword, /xp add 40 levels, clear inventory;
  2. open anvil: Open Window type=8 title container.repair, 39 slots (3 top + 36);
  3. move sword (hotbar0 = menu 30) into left slot 0: no right/rename -> result empty,
     ContainerSetData[0] == -1;
  4. send Rename Item(0x2F) "Excalibur": slot 2 = (1, diamond_sword, components added>0),
     data[0] == 1; take result (click slot 2): left/result emptied, data[0] == -1,
     Set Experience level 40 -> 39; close -> renamed sword returned to hotbar0;
  5. reopen: menu 30 sword still has components (persisted);
  6. give second sword -> hotbar1(menu 31); enchant both swords sharpness 2 via /enchant;
     place both into slots 0/1: result sword with components, data[0] == 3
     (sharpness 2+2 -> 3, anvilCost 1*3); take: XP 39 -> 36, both inputs consumed;
  7. conflict: clear, two swords -> sharpness 1 + smite 1 -> no result (slot 2 empty,
     data[0] == -1);
  8. trident: loyalty + channeling allowed, both reject riptide;
  9. host log: "play anvil took result: cost=1 ... onlyRename=1" and cost=3.
"""
from __future__ import annotations

import argparse
import os
import shutil
import struct
import sys
import time
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parent))
from functional_probe import Bot, free_port, item_id, offline_uuid, read_vi, vi
from grindstone_probe import content, EMPTY
from enchanting_probe import (Checks, connect, start_host, latest_window, latest_state,
                              parse_data_all, parse_set_experience, click_wait, open_window,
                              find_region, setup_command, menu_snapshot)


def send_rename(bot, name):
    data = name.encode('utf-8')
    bot.send(0x2F, vi(len(data)) + data)


def wait_xp(bot, start, level, timeout=2.5):
    end = time.time() + timeout
    while time.time() < end:
        for p in bot.packets[start:]:
            if p[0] == 0x65 and parse_set_experience(p)['level'] == level:
                return True
        time.sleep(0.05)
    return False


def run(host, region, out, args, ck):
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
                   % uuid.UUID(bytes=offline_uuid('ProbeA')), encoding='utf8')
    classes = args.classes or os.pathsep.join(str(ROOT / 'java' / part / 'build/classes') for part in ('rt', 'demo'))
    result = {'checks': {}}
    SWORD = item_id('DIAMOND_SWORD')
    TX, TY, TZ = 2, -59, 2
    port = free_port()
    proc = start_host(host, out, world, port, args.seconds + 12, ops, classes)
    bot = None
    try:
        bot = connect(port, result)
        time.sleep(0.8)
        setup_command(bot, f'setblock {TX} {TY} {TZ} anvil')
        setup_command(bot, 'gamemode survival')
        setup_command(bot, 'clear ProbeA')
        setup_command(bot, 'xp add ProbeA 40 levels')
        setup_command(bot, 'give ProbeA minecraft:diamond_sword 1')

        w1 = open_window(bot, TX, TY, TZ, 1)
        ck.check('anvil.open_window_type8',
                 w1.get('type') == 8 and 'container.repair' in w1.get('title', '') and
                 w1.get('count') == 39,
                 f"type={w1.get('type')} count={w1.get('count')} title={w1.get('title')!r}")
        if not w1.get('window_id'):
            raise RuntimeError('anvil window not opened')
        win = w1['window_id']
        # hotbar0 = menu 30 (3 top + 27 inv + 0)
        wi, data = click_wait(bot, win, 30, 0, 0)
        wi, data = click_wait(bot, win, 0, 0, 0)
        ck.check('anvil.place_left_no_result',
                 bool(wi and wi['slots'].get(0) == (1, SWORD, 0) and
                      wi['slots'].get(2, (0, 0, 0))[0] == 0 and data.get(0, 0) == -1),
                 f"slot0={wi['slots'].get(0) if wi else None} "
                 f"result={wi['slots'].get(2) if wi else None} cost={data.get(0)}")

        # rename -> result + cost 1
        st_r = len(bot.packets)
        send_rename(bot, 'Excalibur')
        wi_r, data_r = menu_snapshot(bot, st_r, win)
        rslot = wi_r['slots'].get(2) if wi_r else None
        ck.check('anvil.rename_offers_result',
                 bool(rslot and rslot[0] == 1 and rslot[1] == SWORD and rslot[2] > 0 and
                      data_r.get(0) == 1),
                 f'result_slot={rslot} cost={data_r.get(0)}')

        # take result: click slot 2
        st_t = len(bot.packets)
        click_wait(bot, win, 2, 0, 0)
        xp_ok = wait_xp(bot, st_t, 39)
        time.sleep(0.3)
        wi_t = latest_window(bot, st_t)
        data_t = parse_data_all(bot.packets[st_t:])
        ck.check('anvil.take_result_xp_minus_1',
                 bool(xp_ok and wi_t and wi_t['slots'].get(0, (1,))[0] == 0 and
                      wi_t['slots'].get(2, (1,))[0] == 0 and data_t.get(0, 0) == -1),
                 f'xp39={xp_ok} slot0={wi_t["slots"].get(0) if wi_t else None} '
                 f'result={wi_t["slots"].get(2) if wi_t else None} cost={data_t.get(0)}')
        bot.container_close(win)
        time.sleep(0.6)

        # reopen: renamed sword returned to hotbar0 (menu 30), components persist
        w2 = open_window(bot, TX, TY, TZ, 2)
        head2 = w2.get('head')
        s30 = head2['slots'].get(30) if head2 else None
        ck.check('anvil.close_returns_renamed_sword',
                 bool(w2.get('type') == 8 and s30 and s30[0] == 1 and s30[1] == SWORD and s30[2] > 0),
                 f'type={w2.get("type")} menu30={s30}')
        if w2.get('window_id'):
            bot.container_close(w2['window_id'])
            time.sleep(0.5)

        # second sword -> hotbar1; enchant both sharpness 2 via /enchant
        setup_command(bot, 'give ProbeA minecraft:diamond_sword 1')
        bot.send(0x34, struct.pack('>h', 0))
        time.sleep(0.3)
        setup_command(bot, 'enchant ProbeA sharpness 2')
        bot.send(0x34, struct.pack('>h', 1))
        time.sleep(0.3)
        setup_command(bot, 'enchant ProbeA sharpness 2')
        bot.send(0x34, struct.pack('>h', 0))
        time.sleep(0.3)

        w3 = open_window(bot, TX, TY, TZ, 3)
        if not w3.get('window_id'):
            raise RuntimeError('anvil window 3 not opened')
        win = w3['window_id']
        wi, data = click_wait(bot, win, 30, 0, 0)
        wi, data = click_wait(bot, win, 0, 0, 0)
        wi, data = click_wait(bot, win, 31, 0, 0)
        wi, data = click_wait(bot, win, 1, 0, 0)
        # real clients send Rename Item with the current hover name ("Excalibur") when the
        # left input changes; without it vanilla treats itemName=null and strips the name (+1).
        st_r2 = len(bot.packets)
        send_rename(bot, 'Excalibur')
        wi, data = menu_snapshot(bot, st_r2, win)
        cost_combine = data.get(0)
        ck.check('anvil.enchant_combine_offers_cost3',
                 bool(wi and wi['slots'].get(0) is not None and
                      wi['slots'].get(0)[:2] == (1, SWORD) and cost_combine == 3),
                 f"slot0={wi['slots'].get(0) if wi else None} cost={cost_combine} "
                 f"data={data}")
        st_c = len(bot.packets)
        click_wait(bot, win, 2, 0, 0)
        xp_ok = wait_xp(bot, st_c, 36)
        time.sleep(0.3)
        wi_c = latest_window(bot, st_c)
        ck.check('anvil.combine_take_xp_minus_3_and_consumes_both',
                 bool(xp_ok and wi_c and wi_c['slots'].get(0, (1,))[0] == 0 and
                      wi_c['slots'].get(1, (1,))[0] == 0 and wi_c['slots'].get(2, (1,))[0] == 0),
                 f'xp36={xp_ok} slots={[(i, wi_c["slots"].get(i)) for i in range(3)] if wi_c else None}')
        bot.container_close(win)
        time.sleep(0.5)

        # conflict: sharpness 1 + smite 1 -> no result, cost -1
        setup_command(bot, 'clear ProbeA')
        setup_command(bot, 'give ProbeA minecraft:diamond_sword 1')
        bot.send(0x34, struct.pack('>h', 0))
        time.sleep(0.25)
        setup_command(bot, 'enchant ProbeA sharpness 1')
        setup_command(bot, 'give ProbeA minecraft:diamond_sword 1')
        bot.send(0x34, struct.pack('>h', 1))
        time.sleep(0.25)
        setup_command(bot, 'enchant ProbeA smite 1')
        bot.send(0x34, struct.pack('>h', 0))
        time.sleep(0.3)
        w4 = open_window(bot, TX, TY, TZ, 4)
        if w4.get('window_id'):
            win = w4['window_id']
            wi, data = click_wait(bot, win, 30, 0, 0)
            wi, data = click_wait(bot, win, 0, 0, 0)
            wi, data = click_wait(bot, win, 31, 0, 0)
            wi, data = click_wait(bot, win, 1, 0, 0)
            r2 = wi['slots'].get(2, (0, 0, 0)) if wi else (1,)
            ck.check('anvil.conflict_sharpness_smite_no_result',
                     bool(wi and r2[0] == 0 and data.get(0, 0) == -1),
                     f"result={r2} cost={data.get(0)}")
            bot.container_close(win)
            time.sleep(0.4)
        # A tag excludes its declaring enchantment from the members, not each member from all others.
        trident = item_id('TRIDENT')
        wire = {'channeling': 5, 'loyalty': 19, 'riptide': 32}
        for seq, (left, right, cost) in enumerate((('loyalty', 'channeling', 8),
                                                   ('riptide', 'loyalty', -1),
                                                   ('channeling', 'riptide', -1)), 5):
            setup_command(bot, 'clear ProbeA')
            for slot, enchant in enumerate((left, right)):
                setup_command(bot, f'item replace entity ProbeA hotbar.{slot} with '
                                   f'minecraft:trident[enchantments={{{enchant}:1}}]')
            trident_menu = open_window(bot, TX, TY, TZ, seq)
            if not trident_menu.get('window_id'):
                raise RuntimeError('trident anvil did not open')
            win = trident_menu['window_id']
            for slot in (30, 0, 31, 1):
                start = len(bot.packets)
                _, data = click_wait(bot, win, slot, 0, 0)
            # The compact menu header reader deliberately stops at the first
            # component. Decode both enchanted inputs and the offered result.
            body = next(pkt[1] for pkt in reversed(bot.packets[start:])
                        if pkt[0] == 0x12 and read_vi(pkt[1])[0] == win)
            _, _, slots, cursor = content(body)
            result_slot = slots[2]
            expected = ((result_slot[:2] == (1, trident)
                         and result_slot[2].get(13) == {wire[left]: 1, wire[right]: 1})
                        if cost > 0 else result_slot == EMPTY)
            inputs = all(slots[i][:2] == (1, trident) and slots[i][2].get(13) == {wire[key]: 1}
                         for i, key in enumerate((left, right)))
            ck.check(f'anvil.trident.{left}.{right}', inputs and cursor == EMPTY and expected and data.get(0) == cost,
                     f'inputs={slots[:2]} result={result_slot} cost={data.get(0)}')
            bot.container_close(win)
            time.sleep(0.3)
        bot.command('stop')
        proc.wait(timeout=45)
        bot.close()
        bot = None
    finally:
        if bot is not None:
            bot.close()
        try:
            proc.wait(timeout=args.seconds + 32)
        except Exception:
            proc.kill()
            proc.wait(timeout=10)
    ck.check('host.exit_zero', proc.returncode == 0, f'rc={proc.returncode}')
    log = proc._log_path.read_text(encoding='utf-8', errors='replace') if proc._log_path.exists() else ''
    took = [ln for ln in log.splitlines() if 'play anvil took result:' in ln]
    ok = any('cost=1 ' in ln and 'onlyRename=1' in ln for ln in took) and \
        any('cost=3 ' in ln and 'onlyRename=0' in ln for ln in took)
    ck.check('host.log_anvil_take_cost1_and_cost3', ok,
             f'took_lines={len(took)} sample={took[:3]}')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path,
                    default=ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_host.exe')
    ap.add_argument('--region', type=Path, default=None)
    ap.add_argument('--classes', help='Runtime classpath, including any isolated test overlays')
    ap.add_argument('--out', type=Path, default=ROOT / 'build' / 'anvil-probe')
    ap.add_argument('--seconds', type=int, default=22)
    args = ap.parse_args()
    region = args.region or find_region()
    if region is None or not Path(region).is_dir():
        raise SystemExit('fixture region not found (pass --region)')
    if not args.host.is_file():
        raise SystemExit(f'host not found: {args.host}')
    ck = Checks()
    print(f'[anvil] host={args.host}')
    print(f'[anvil] region={region}')
    run(args.host, Path(region), args.out, args, ck)
    total = ck.n
    passed = total - ck.fails
    print(f'[anvil] RESULT {"PASS" if ck.fails == 0 else "FAIL"} ({passed}/{total} checks passed)')
    return 0 if ck.fails == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
