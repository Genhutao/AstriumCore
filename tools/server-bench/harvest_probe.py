#!/usr/bin/env python3
"""B3-2 protocol probe: real harvest rules — hardness/tool-driven mining progress + correct-tool drop gating.

Coverage (fixture world copy, survival):
  * stone hand-broken: block removed, NO cobblestone drop (requiresCorrectToolForDrops);
  * stone with wooden pickaxe: drops cobblestone;
  * diamond_ore with wooden pickaxe: NO diamond; with iron pickaxe: drops diamond;
  * obsidian with iron pickaxe: NO obsidian; with diamond pickaxe: drops obsidian;
  * dirt / oak_log by hand: still drop (no tool requirement);
  * host log `dig START; expected_ticks=...` shows the real hardness/tool formula:
    stone hand 150 ticks (7.5 s), stone wooden pickaxe 23, diamond_ore wooden pickaxe 150,
    diamond_ore iron pickaxe 15, obsidian iron pickaxe 834, obsidian diamond pickaxe 188.
"""
from __future__ import annotations

import argparse
import shutil
import struct
import sys
import time
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parent))
from functional_probe import free_port, offline_uuid
from container_round2_probe import start_host, connect, find_region
from enchanting_probe import Checks
from heavy_join_probe import (decode_block_updates, decode_inventory_sync,
                              parse_add_entity, parse_item_entity_data)

SEQ = 100
ITEM = 71
# Expected survival ticks for the fixture, on the ground with no enchantments.
# Deliberately do not infer the time from host diagnostics: those are under test.
DIG_TICKS = {
    ('stone', None): 150, ('stone', 'wooden_pickaxe'): 23,
    ('diamond_ore', 'wooden_pickaxe'): 150, ('diamond_ore', 'iron_pickaxe'): 15,
    ('obsidian', 'iron_pickaxe'): 834, ('obsidian', 'diamond_pickaxe'): 188,
    ('dirt', None): 15, ('oak_log', None): 60, ('chest', None): 75,
}


def run_cmd(bot, cmd, expect=None, timeout=3.0):
    st = len(bot.packets)
    bot.command(cmd)
    end = time.time() + timeout
    joined = ''
    while time.time() < end:
        texts = []
        for p in bot.packets[st:]:
            if p[0] in (0x77, 0x3F, 0x21):
                from functional_probe import nbt_texts
                texts.extend(nbt_texts(p[1]))
        joined = ' | '.join(texts)
        if expect is None or expect in joined:
            return joined
        time.sleep(0.04)
    return joined


def learn_item(bot, item):
    run_cmd(bot, '/clear ProbeA', 'Cleared')
    time.sleep(0.25)
    st = len(bot.packets)
    run_cmd(bot, '/give ProbeA minecraft:%s 1' % item, 'Gave 1', timeout=5.0)
    time.sleep(0.35)
    ws = [w for w in decode_inventory_sync(bot.packets[st:]) if w['item_id'] > 0]
    rid = ws[0]['item_id'] if ws else None
    run_cmd(bot, '/clear ProbeA', 'Cleared')
    time.sleep(0.25)
    return rid


def give_tool(bot, item):
    """Give a tool in survival and select its hotbar slot; None item -> empty hand."""
    run_cmd(bot, '/clear ProbeA', 'Cleared')
    time.sleep(0.2)
    if item is None:
        bot.send(0x34, struct.pack('>h', 8))
        time.sleep(0.25)
        return None
    st = len(bot.packets)
    run_cmd(bot, '/give ProbeA minecraft:%s 1' % item, 'Gave 1', timeout=5.0)
    time.sleep(0.35)
    slot = None
    for w in decode_inventory_sync(bot.packets[st:]):
        if w['item_id'] > 0:
            slot = (w['slot'] - 36) if w['pid'] == 0x14 else w['slot']
            break
    if slot is not None and 0 <= slot <= 8:
        bot.send(0x34, struct.pack('>h', slot))
        time.sleep(0.25)
    return slot


def _collect_drops(bot, st, x, z):
    drops = []
    for p in bot.packets[st:]:
        if p[0] == 0x01:
            ae = parse_add_entity(p[1])
            if (ae and ae['type'] == ITEM and abs(ae['x'] - (x + 0.5)) <= 2.5
                    and abs(ae['z'] - (z + 0.5)) <= 2.5):
                drops.append(ae)
    meta = []
    for p in bot.packets[st:]:
        if p[0] == 0x61:
            md = parse_item_entity_data(p[1])
            if md:
                meta.append(md)
    return drops, meta


def break_block(bot, x, y, z, timeout=3.5, wait_item_id=None, *, ticks):
    """Break a block and collect item drops. Round 128: when a drop is expected, poll the
    Add Entity(0x01)+Set Entity Data(0x61) packets up to 2.5s (slow-host drop sync was a
    known flake; the break itself is still judged by the real 0x08 block update)."""
    global SEQ
    st = len(bot.packets)
    SEQ += 1
    bot.player_action(0, x, y, z, 1, SEQ)  # START
    time.sleep((ticks + 4) * .05)
    SEQ += 1
    bot.player_action(2, x, y, z, 1, SEQ)  # STOP
    end = time.time() + timeout
    broke = False
    while time.time() < end:
        if any(u['pos'] == [x, y, z] and u['state'] == 0
               for u in decode_block_updates(bot.packets[st:])):
            broke = True
            break
        time.sleep(0.05)
    time.sleep(0.9)
    drops, meta = _collect_drops(bot, st, x, z)
    if wait_item_id is not None:
        end = time.time() + 2.5
        while time.time() < end and not any(
                m.get('item_id') == wait_item_id for m in meta):
            time.sleep(0.08)
            drops, meta = _collect_drops(bot, st, x, z)
    return broke, drops, meta


def place(bot, x, y, z, block):
    r = run_cmd(bot, '/setblock %d %d %d minecraft:%s' % (x, y, z, block),
                'Changed the block', timeout=5.0)
    time.sleep(0.2)
    return 'Changed the block' in r


def case(bot, ck, name, block, tool, expect_drop, item_id, pos):
    x, y, z = pos
    ck.check(name + '.placed', place(bot, x, y, z, block), block)
    give_tool(bot, tool)
    broke, drops, meta = break_block(
        bot, x, y, z, wait_item_id=(item_id if expect_drop else None), ticks=DIG_TICKS[block, tool])
    ck.check(name + '.broken', broke, 'block update state=0')
    ck.check(name + '.air', 'r59-air' in run_cmd(
        bot, '/execute if block %d %d %d minecraft:air run say r59-air' % (x, y, z),
        'r59-air', timeout=5.0), 'air after break')
    # drop item id check: metadata entries within the break window
    got = [m for m in meta if item_id is not None and m.get('item_id') == item_id]
    if expect_drop:
        ck.check(name + '.dropped', bool(got),
                 'entity=%s meta=%s expected_id=%s' % (len(drops), meta[:3], item_id))
        ck.check(name + '.count1', any(m.get('count', 0) >= 1 for m in got),
                 'meta=%s' % (got[:3],))
    else:
        ck.check(name + '.no_drop', not drops and not got,
                 'entities=%s meta=%s expected_forbidden=%s' % (len(drops), meta[:3], item_id))


def run(host, region, out, args, ck):
    out = out.resolve()
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    world = out / 'world'
    shutil.copytree(region, world / 'region')
    for nm in ('level.dat', 'data'):
        src = region.parent / nm
        if src.is_dir():
            shutil.copytree(src, world / nm)
        elif src.exists():
            (world / nm).write_bytes(src.read_bytes())
    ops = out / 'ops.json'
    ops.write_text('[{"uuid": "%s", "name": "ProbeA", "level": 4, '
                   '"bypassesPlayerLimit": false}]'
                   % uuid.UUID(bytes=offline_uuid('ProbeA')), encoding='utf8')
    classes = args.classes
    result = {'checks': {}}
    port = free_port()
    # Add real digging time to the existing start/command/drop budget.
    digging = (sum(DIG_TICKS.values()) + 2 * DIG_TICKS['dirt', None]) // 20 + 6
    proc = start_host(host, out, world, port, args.seconds + 30 + digging, ops, classes)
    bot = None
    try:
        bot = connect(port, result)
        time.sleep(1.0)
        run_cmd(bot, '/gamemode survival', 'Set ProbeA')
        # Mining duration uses the last actual movement flag. Establish ground contact
        # explicitly, and keep all targets in range of the fixture floor.
        bot.move(2.5, -59.0, 1.5)
        time.sleep(0.4)
        run_cmd(bot, '/kill @e[type=minecraft:item]', None)
        time.sleep(0.3)
        ids = {}
        for item in ('cobblestone', 'diamond', 'obsidian', 'dirt', 'oak_log', 'chest'):
            ids[item] = learn_item(bot, item)
        ck.check('ids.learned', all(v is not None for v in ids.values()), ids)

        # A: stone by hand -> no cobblestone
        case(bot, ck, 'stone.hand', 'stone', None, False, ids['cobblestone'], (3, -59, 2))
        # B: stone with wooden pickaxe -> cobblestone
        case(bot, ck, 'stone.wood_pick', 'stone', 'wooden_pickaxe', True,
             ids['cobblestone'], (3, -59, 3))
        # C: diamond ore with wooden pickaxe -> no diamond
        case(bot, ck, 'diamond_ore.wood_pick', 'diamond_ore', 'wooden_pickaxe', False,
             ids['diamond'], (4, -59, 2))
        # D: diamond ore with iron pickaxe -> diamond
        case(bot, ck, 'diamond_ore.iron_pick', 'diamond_ore', 'iron_pickaxe', True,
             ids['diamond'], (4, -59, 3))
        # E: obsidian with iron pickaxe -> no obsidian
        case(bot, ck, 'obsidian.iron_pick', 'obsidian', 'iron_pickaxe', False,
             ids['obsidian'], (5, -59, 2))
        # F: obsidian with diamond pickaxe -> obsidian
        case(bot, ck, 'obsidian.diamond_pick', 'obsidian', 'diamond_pickaxe', True,
             ids['obsidian'], (5, -59, 3))
        # G: dirt by hand -> dirt (no tool requirement)
        case(bot, ck, 'dirt.hand', 'dirt', None, True, ids['dirt'], (3, -59, 4))
        # H: oak_log by hand -> oak_log
        case(bot, ck, 'oak_log.hand', 'oak_log', None, True, ids['oak_log'], (4, -59, 4))

        # I: /gamerule doTileDrops (round 140): false -> survival block break still breaks
        # the block and consumes tool durability, but its own drop (loot table/default) is
        # suppressed; container contents still drop while the container block itself does
        # not; true restores the block drop.
        r = run_cmd(bot, '/gamerule doTileDrops false', 'is now set to: false', timeout=5.0)
        ck.check('tiledrops.set_false',
                 'Gamerule doTileDrops is now set to: false' in r, r[:200])
        r = run_cmd(bot, '/gamerule doTileDrops', 'is currently set to: false', timeout=5.0)
        ck.check('tiledrops.query_false',
                 'Gamerule doTileDrops is currently set to: false' in r, r[:200])
        case(bot, ck, 'tiledrops.off', 'dirt', None, False, ids['dirt'], (3, -59, 4))
        # container: contents still drop, container block item itself does not
        ck.check('tiledrops.container.placed', place(bot, 4, -59, 4, 'chest'), 'chest')
        r = run_cmd(bot, '/data merge block 4 -59 4 '
                    '{Items:[{Slot:0b,id:"minecraft:dirt",count:2}]}',
                    'Modified block data', timeout=5.0)
        ck.check('tiledrops.container.filled',
                 'Modified block data of 4, -59, 4' in r, r[:200])
        time.sleep(0.25)
        give_tool(bot, None)
        broke, drops, meta = break_block(bot, 4, -59, 4, timeout=6.5, wait_item_id=ids['dirt'],
                                          ticks=DIG_TICKS['chest', None])
        ck.check('tiledrops.container.broken', broke, 'block update state=0')
        ck.check('tiledrops.container.contents_dropped',
                 any(m.get('item_id') == ids['dirt'] and m.get('count', 0) >= 2 for m in meta),
                 'meta=%s' % (meta[:4],))
        ck.check('tiledrops.container.self_not_dropped',
                 not any(m.get('item_id') == ids['chest'] for m in meta),
                 'meta=%s' % (meta[:4],))
        r = run_cmd(bot, '/gamerule doTileDrops true', 'is now set to: true', timeout=5.0)
        ck.check('tiledrops.set_true',
                 'Gamerule doTileDrops is now set to: true' in r, r[:200])
        case(bot, ck, 'tiledrops.on', 'dirt', None, True, ids['dirt'], (5, -59, 2))

        # I: real hardness/tool formula in dig START diagnostics
        log_text = (out / 'host.log').read_text(encoding='utf-8', errors='replace')
        for label, ticks in (('stone_hand', 150), ('stone_wood', 23), ('diamond_wood', 150),
                             ('diamond_iron', 15), ('obsidian_iron', 834),
                             ('obsidian_diamond', 188)):
            ck.check('ticks.' + label,
                     ('expected_ticks=%d total_ms=%d' % (ticks, ticks * 50)) in log_text,
                     'expected_ticks=%d total_ms=%d' % (ticks, ticks * 50))
    finally:
        if bot is not None:
            try:
                bot.close()
            except Exception:
                pass
        try:
            proc.terminate()
            proc.wait(timeout=8)
        except Exception:
            try:
                proc.kill()
            except Exception:
                pass
    result['pass'] = ck.fails == 0
    return result


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path,
                    default=ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_host.exe')
    ap.add_argument('--classes', default=f'{ROOT}/java/rt/build/classes;{ROOT}/java/demo/build/classes')
    ap.add_argument('--region', type=Path, default=None)
    ap.add_argument('--out', type=Path, default=ROOT / 'build' / 'harvest-probe')
    ap.add_argument('--seconds', type=int, default=24)
    args = ap.parse_args()
    region = args.region or find_region()
    if region is None or not Path(region).is_dir():
        raise SystemExit('fixture region not found (pass --region)')
    if not args.host.is_file():
        raise SystemExit(f'host not found: {args.host}')
    ck = Checks()
    print(f'[harvest] host={args.host}')
    print(f'[harvest] region={region}')
    run(args.host, Path(region), args.out, args, ck)
    total = ck.n
    passed = total - ck.fails
    print(f'[harvest] RESULT {"PASS" if ck.fails == 0 else "FAIL"} ({passed}/{total} checks passed)')
    return 0 if ck.fails == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
