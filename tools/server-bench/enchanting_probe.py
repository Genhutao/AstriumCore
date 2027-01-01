#!/usr/bin/env python3
"""B1b protocol probe: enchanting table (MenuType 13) real offers + button apply.

Flow (survival player, op ProbeA, temp world copy):
  1. place enchanting_table, give diamond_sword / lapis_lazuli x6 / book, /xp add 40 levels;
  2. open table: Open Window type=13 title container.enchant, 38 slots;
  3. move lapis (hotbar1 -> slot 1), move sword (hotbar0 -> slot 0); read ContainerSetData
     offers (cost 0..2, clue 0..2, level 0..2); assert at least one paid offer;
  4. click button (0x10) on a paid offer with level >= cost: expect
       - 0x12 slot 0: count 1, diamond_sword, components added>0 (enchantment written);
       - 0x13 offers re-seeded (costs/clues changed);
       - 0x65 Set Experience level == 40 - (slot+1);
  5. close window -> 0x14 SetSlot for hotbar0/1: sword keeps components, lapis count
     == 6 - (slot+1);
  6. reopen table: hotbar0 sword (menu slot 29) still has components (persisted through
     return-to-inventory); re-insert sword -> offers generated again;
  7. book -> enchanted_book transmute (slot 0 item id == enchanted_book, added>0);
  8. 16 bookshelves around table -> power 15 -> offer slot 2 cost >= 30.
"""
from __future__ import annotations

import argparse
import os
import shutil
import struct
import subprocess
import sys
import time
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_HOST = ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_host.exe'
FIXTURE_CANDIDATES = [
    Path('J:/MC-chajian/fixtures/world-20261209/region'),
    ROOT / 'fixtures' / 'world-20261209' / 'region',
    ROOT.parents[2] / 'fixtures' / 'world-20261209' / 'region',
]
sys.path.insert(0, str(Path(__file__).resolve().parent))
from functional_probe import Bot, free_port, item_id, offline_uuid, read_vi, vi


class Checks:
    def __init__(self):
        self.n = 0
        self.fails = 0

    def check(self, name, ok, detail=''):
        self.n += 1
        if not ok:
            self.fails += 1
        print(f'[enchanting] {name:<46} {"PASS" if ok else "FAIL"}  {detail}',
              flush=True)


def find_region():
    for cand in FIXTURE_CANDIDATES:
        if cand.is_dir():
            return cand
    return None


def start_host(host, out, world, port, seconds, ops, classes, log_name='host.log'):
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
    proc._log_path = out / log_name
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


def read_signed_u16(b):
    return b if b < 32768 else b - 65536


def parse_data_all(packets):
    """ContainerSetData(0x13): windowId vi, property u16, value u16(signed)."""
    out = {}
    for pkt in packets:
        if pkt[0] != 0x13:
            continue
        off = 0
        wid, off = read_vi(pkt[1], off)
        prop = struct.unpack('>H', pkt[1][off:off + 2])[0]
        val = read_signed_u16(struct.unpack('>H', pkt[1][off + 2:off + 4])[0])
        out[prop] = val
    return out


def parse_window_head(body):
    """Parse ContainerSetContent(0x12) up to the first component-bearing slot."""
    off = 0
    wid, off = read_vi(body, off)
    state, off = read_vi(body, off)
    count, off = read_vi(body, off)
    slots = {}
    for i in range(count):
        if off >= len(body):
            break
        c, off = read_vi(body, off)
        if c == 0:
            slots[i] = (0, 0, 0)
            continue
        item, off = read_vi(body, off)
        added, off = read_vi(body, off)
        removed, off = read_vi(body, off)
        slots[i] = (c, item, added)
        if added or removed:
            break
    return {'window': wid, 'state': state, 'count': count, 'slots': slots}


def parse_set_slot(pkt):
    """ContainerSetSlot(0x14): windowId vi, state vi, slot i16, count vi, item vi, added vi."""
    body = pkt[1]
    off = 0
    wid, off = read_vi(body, off)
    state, off = read_vi(body, off)
    slot = struct.unpack('>h', body[off:off + 2])[0]
    off += 2
    c, off = read_vi(body, off)
    if c == 0:
        return {'window': wid, 'slot': slot, 'count': 0, 'item': 0, 'added': 0}
    item, off = read_vi(body, off)
    added, off = read_vi(body, off)
    return {'window': wid, 'slot': slot, 'count': c, 'item': item, 'added': added}


def parse_set_experience(pkt):
    """SetExperience(0x65): f32 progress, VarInt level, VarInt total."""
    body = pkt[1]
    progress = struct.unpack('>f', body[:4])[0]
    level, off = read_vi(body, 4)
    total, _ = read_vi(body, off)
    return {'progress': progress, 'level': level, 'total': total}


def click_raw(bot, window, state, slot, button=0, mode=0):
    body = (vi(window) + vi(state) + struct.pack('>h', slot) + bytes([button]) +
            vi(mode) + vi(0) + b'\x00')
    bot.send(0x11, body)


def latest_window(bot, start=0):
    for p in reversed(bot.packets[start:]):
        if p[0] == 0x12:
            return parse_window_head(p[1])
    return None


def latest_state(bot, start=0):
    for p in reversed(bot.packets[start:]):
        if p[0] == 0x12:
            return parse_window_head(p[1])['state']
    return None


def setup_command(bot, command, timeout=20):
    """Wait for the command's own reply before timing a dependent window action."""
    verb = command.split()[0]
    prefix = {'setblock': 'Changed the block at', 'gamemode': 'Set own game mode',
              'clear': 'Cleared the inventory', 'xp': 'Gave ', 'give': 'Gave ',
              'enchant': 'Applied enchantment', 'item': 'Replaced '}[verb]
    expected = prefix.encode('utf-8')
    # A missing reply can mean that the tick already owns the command. Only a
    # matching null response from CommandBridge certifies it was never executed.
    rejected = f'命令未执行（命令通道失败）: /{verb} -- Java executeFromNetwork 返回 null'.encode('utf-8')
    deadline = time.monotonic() + timeout
    first = len(bot.packets)
    for attempt in range(1, 4):
        start = len(bot.packets)
        bot.command(command)
        packet = bot.wait_packet(
            lambda p: (p[0] in (0x77, 0x3F, 0x21) and expected in p[1])
            or (p[0] == 0x77 and rejected in p[1]),
            start=start, timeout=max(0, deadline - time.monotonic()))
        if packet is None:
            break
        if expected in packet[1]:
            return
        delay = 0.2 * attempt
        if attempt == 3 or time.monotonic() + delay >= deadline:
            break
        print(f'[setup] {command!r} explicitly rejected before execution, retry {attempt}/2')
        time.sleep(delay)
    replies = [p[1][:180] for p in bot.packets[first:] if p[0] == 0x77]
    raise RuntimeError(f'No {prefix!r} response to {command!r}: {replies[:3]}, bot={bot.error}')


def menu_snapshot(bot, start, window, timeout=5):
    """Collect both content and menu properties, even across separate reads."""
    end = time.monotonic() + timeout
    content = None
    data = {}
    while time.monotonic() < end:
        batch = bot.packets[start:]
        start += len(batch)
        for p in batch:
            if p[0] in (0x12, 0x13) and read_vi(p[1])[0] == window:
                if p[0] == 0x12:
                    content = parse_window_head(p[1])
                else:
                    data.update(parse_data_all([p]))
        if content is not None and (9 if content['count'] == 38 else 0) in data:
            break
        time.sleep(.02)
    return content, data


def click_wait(bot, window, slot, button=0, mode=0, timeout=5.0):
    previous = latest_window(bot, 0)
    if previous is None or previous['window'] != window:
        raise RuntimeError(f'Missing initial content for menu {window}')
    start = len(bot.packets)
    click_raw(bot, window, previous['state'], slot, button, mode)
    return menu_snapshot(bot, start, window, timeout)


def open_window(bot, x, y, z, seq, timeout=8.0):
    st = len(bot.packets)
    bot.use_item_on(x, y, z, 1, seq)
    openp = bot.wait_packet(lambda packet: packet[0] == 0x39, start=st, timeout=timeout)
    info = {'opened': openp is not None, 'start': st}
    if openp is not None:
        body = openp[1]
        wid, off = read_vi(body)
        wtype, off = read_vi(body, off)
        title = body[off:].decode('latin1', errors='ignore')
        wi, _ = menu_snapshot(bot, st, wid, timeout)
        info.update(window_id=wid, type=wtype, title=title,
                    count=wi['count'] if wi else None, head=wi)
    return info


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
    LAPIS = item_id('LAPIS_LAZULI')
    BOOK = item_id('BOOK')
    ENCHANTED_BOOK = item_id('ENCHANTED_BOOK')
    TX, TY, TZ = 2, -59, 2
    port = free_port()
    proc = start_host(host, out, world, port, args.seconds, ops, classes)
    bot = None
    try:
        bot = connect(port, result)
        time.sleep(0.8)
        setup_command(bot, f'setblock {TX} {TY} {TZ} enchanting_table')
        setup_command(bot, 'gamemode survival')
        setup_command(bot, 'clear ProbeA')
        for cmd in ('give ProbeA minecraft:diamond_sword 1',
                    'give ProbeA minecraft:lapis_lazuli 6',
                    'give ProbeA minecraft:book 1',
                    'xp add ProbeA 40 levels'):
            setup_command(bot, cmd)

        w1 = open_window(bot, TX, TY, TZ, 1)
        ck.check('enchant.open_window_type13',
                 w1.get('type') == 13 and 'container.enchant' in w1.get('title', '') and
                 w1.get('count') == 38,
                 f"type={w1.get('type')} count={w1.get('count')} title={w1.get('title')!r}")
        if not w1.get('window_id'):
            raise RuntimeError('enchanting window not opened')
        win = w1['window_id']
        # hotbar0/1/2 -> menu slots 2+27+0..2 = 29,30,31
        wi, _ = click_wait(bot, win, 30, 0, 0)       # pick up lapis from hotbar1
        wi, data = click_wait(bot, win, 1, 0, 0)     # place into slot 1
        lapis_ok = wi and wi['slots'].get(1) == (6, LAPIS, 0)
        wi, data = click_wait(bot, win, 29, 0, 0)    # pick up sword from hotbar0
        wi, data = click_wait(bot, win, 0, 0, 0)     # place into slot 0
        offers = {i: (data.get(i, 0), data.get(4 + i, -1), data.get(7 + i, -1))
                  for i in range(3)}
        paid = [i for i in range(3) if offers[i][0] > 0]
        clues_ok = all(offers[i][1] >= 0 for i in paid)
        ck.check('enchant.move_lapis_and_sword',
                 bool(lapis_ok and wi and wi['slots'].get(0) == (1, SWORD, 0)),
                 f"lapis_slot1={wi['slots'].get(1) if wi else None} "
                 f"sword_slot0={wi['slots'].get(0) if wi else None}")
        ck.check('enchant.offers_generated',
                 len(paid) >= 1 and clues_ok,
                 f'offers(cost,clue,lvl)={offers}')

        # choose a paid offer with requirement <= current level (40)
        chosen = None
        for i in sorted(paid, key=lambda k: offers[k][0]):
            if offers[i][0] <= 40:
                chosen = i
                break
        ck.check('enchant.has_affordable_offer', chosen is not None, f'chosen={chosen} offers={offers}')
        level_after = None
        slot0_after = None
        if chosen is not None:
            st_btn = len(bot.packets)
            bot.send(0x10, vi(win) + vi(chosen))
            end = time.time() + 2.5
            while time.time() < end:
                if any(p[0] == 0x65 and parse_set_experience(p)['level'] == 40 - (chosen + 1)
                       for p in bot.packets[st_btn:]):
                    break
                time.sleep(0.05)
            time.sleep(0.3)
            wi_after = latest_window(bot, st_btn)
            data_after = parse_data_all(bot.packets[st_btn:])
            xp_after = [parse_set_experience(p) for p in bot.packets[st_btn:] if p[0] == 0x65]
            slot0_after = wi_after['slots'].get(0) if wi_after else None
            level_after = xp_after[-1]['level'] if xp_after else None
            new_offers = {i: (data_after.get(i, 0), data_after.get(4 + i, -1),
                              data_after.get(7 + i, -1)) for i in range(3)}
            ck.check('enchant.button_applies_enchantment',
                     bool(slot0_after and slot0_after[0] == 1 and slot0_after[1] == SWORD
                          and slot0_after[2] > 0),
                     f'slot0_after(count,item,added)={slot0_after}')
            ck.check('enchant.xp_deducted_slot_plus_one',
                     level_after == 40 - (chosen + 1),
                     f'chosen={chosen} level_after={level_after} expect={40 - (chosen + 1)}')
            ck.check('enchant.offers_reseeded',
                     new_offers != offers,
                     f'before={offers} after={new_offers}')

        # close & reopen: returned enchanted sword + lapis are in player inventory; reopening
        # shows sword at menu 29 with components (persisted through return-to-inventory).
        bot.container_close(win)
        time.sleep(0.6)
        w2 = open_window(bot, TX, TY, TZ, 2)
        head2 = w2.get('head')
        sword_reopen = head2['slots'].get(29) if head2 else None
        ck.check('enchant.reopen_persists_enchantment',
                 bool(w2.get('type') == 13 and sword_reopen and sword_reopen[0] == 1 and
                      sword_reopen[1] == SWORD and sword_reopen[2] > 0),
                 f'type={w2.get("type")} menu29={sword_reopen}')
        level2 = level_after if level_after is not None else 40
        chosen2 = None
        level3 = level2
        if w2.get('window_id'):
            win = w2['window_id']
            # lapis returned to hotbar1 (menu 30): move it into slot 1 for the second apply
            wi, _ = click_wait(bot, win, 30, 0, 0)
            wi, _ = click_wait(bot, win, 1, 0, 0)
            # reinsert enchanted sword (menu 29 -> slot 0): offers must regenerate
            wi, data = click_wait(bot, win, 29, 0, 0)
            wi, data = click_wait(bot, win, 0, 0, 0)
            offers2 = {i: (data.get(i, 0), data.get(4 + i, -1), data.get(7 + i, -1))
                       for i in range(3)}
            ck.check('enchant.reinsert_enchanted_sword_regenerates_offers',
                     bool(wi and wi['slots'].get(0) is not None and
                          wi['slots'].get(0)[:2] == (1, SWORD) and
                          wi['slots'].get(0)[2] > 0 and
                          any(offers2[i][0] > 0 for i in range(3))),
                     f'slot0={wi["slots"].get(0) if wi else None} offers={offers2}')
            for i in sorted([k for k in range(3) if offers2[k][0] > 0],
                            key=lambda k: offers2[k][0]):
                if offers2[i][0] <= level2:
                    chosen2 = i
                    break
            ck.check('enchant.second_apply_affordable', chosen2 is not None,
                     f'chosen2={chosen2} level={level2} offers={offers2}')
            if chosen2 is not None:
                st_b2 = len(bot.packets)
                bot.send(0x10, vi(win) + vi(chosen2))
                end = time.time() + 2.5
                while time.time() < end:
                    if any(p[0] == 0x65 and parse_set_experience(p)['level'] ==
                           level2 - (chosen2 + 1) for p in bot.packets[st_b2:]):
                        break
                    time.sleep(0.05)
                time.sleep(0.3)
                xp2 = [parse_set_experience(p) for p in bot.packets[st_b2:] if p[0] == 0x65]
                level3 = xp2[-1]['level'] if xp2 else None
                ck.check('enchant.second_apply_deducts_level',
                         level3 == level2 - (chosen2 + 1),
                         f'chosen2={chosen2} level {level2} -> {level3}')
            # sword -> hotbar0 (0 -> 29); book (menu 31) -> slot 0
            wi, _ = click_wait(bot, win, 0, 0, 0)
            wi, _ = click_wait(bot, win, 29, 0, 0)
            wi, _ = click_wait(bot, win, 31, 0, 0)
            wi, data = click_wait(bot, win, 0, 0, 0)
            book_offers = {i: (data.get(i, 0), data.get(4 + i, -1), data.get(7 + i, -1))
                           for i in range(3)}
            curlvl = level3 if level3 is not None else 40
            bslot = None
            for i in sorted([k for k in range(3) if book_offers[k][0] > 0],
                            key=lambda k: book_offers[k][0]):
                if book_offers[i][0] <= curlvl:
                    bslot = i
                    break
            ck.check('enchant.book_offers_generated',
                     bool(wi and wi['slots'].get(0) == (1, BOOK, 0) and bslot is not None),
                     f'slot0={wi["slots"].get(0) if wi else None} offers={book_offers} bslot={bslot}')
            if bslot is not None:
                st_b = len(bot.packets)
                bot.send(0x10, vi(win) + vi(bslot))
                time.sleep(1.1)
                wi_b = latest_window(bot, st_b)
                sb = wi_b['slots'].get(0) if wi_b else None
                ck.check('enchant.book_transmutes_to_enchanted_book',
                         bool(sb and sb[0] == 1 and sb[1] == ENCHANTED_BOOK and sb[2] > 0),
                         f'slot0_after_book(count,item,added)={sb} expect_item={ENCHANTED_BOOK}')
            bot.container_close(win)
            time.sleep(0.5)

        # 16 bookshelves around table -> power 15 -> offer slot 2 cost >= 30
        shelves = []
        for z in range(-2, 3):
            shelves += [(TX - 2, TY, TZ + z), (TX + 2, TY, TZ + z)]
        for x in range(-1, 2):
            shelves += [(TX + x, TY, TZ - 2), (TX + x, TY, TZ + 2)]
        for (bx, by, bz) in shelves:
            setup_command(bot, f'setblock {bx} {by} {bz} bookshelf')
        w3 = open_window(bot, TX, TY, TZ, 3)
        if w3.get('window_id'):
            win = w3['window_id']
            wi, _ = click_wait(bot, win, 29, 0, 0)
            wi, data = click_wait(bot, win, 0, 0, 0)
            power_offers = {i: (data.get(i, 0), data.get(4 + i, -1), data.get(7 + i, -1))
                            for i in range(3)}
            ck.check('enchant.bookshelves_power_offer2_ge_30',
                     bool(wi and wi['slots'].get(0) is not None and
                          wi['slots'].get(0)[:2] == (1, SWORD) and
                          power_offers[2][0] >= 30),
                     f'slot0={wi["slots"].get(0) if wi else None} offers={power_offers}')
            bot.container_close(win)
            time.sleep(0.4)
        bot.command('stop')
        proc.wait(timeout=45)
        bot.close()
        bot = None
    finally:
        if bot is not None:
            bot.close()
        try:
            proc.wait(timeout=args.seconds + 20)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=10)
    ck.check('host.exit_zero', proc.returncode == 0, f'rc={proc.returncode}')
    # host log assertions (enchanting applied log)
    log = proc._log_path.read_text(encoding='utf-8', errors='replace') if proc._log_path.exists() else ''
    applied = log.count('play enchanting applied:')
    ck.check('host.log_enchanting_applied_3_ops',
             applied >= 3 and 'lapis=5' in log,
             f'applied_lines={applied} first_lapis5={"lapis=5" in log}')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, default=DEFAULT_HOST)
    ap.add_argument('--region', type=Path, default=None)
    ap.add_argument('--classes', help='Runtime classpath, including any isolated test overlays')
    ap.add_argument('--out', type=Path, default=ROOT / 'build' / 'enchanting-probe')
    ap.add_argument('--seconds', type=int, default=14)
    args = ap.parse_args()
    region = args.region or find_region()
    if region is None or not Path(region).is_dir():
        raise SystemExit('fixture region not found (pass --region)')
    if not args.host.is_file():
        raise SystemExit(f'host not found: {args.host}')
    ck = Checks()
    print(f'[enchanting] host={args.host}')
    print(f'[enchanting] region={region}')
    run(args.host, Path(region), args.out, args, ck)
    total = ck.n
    passed = total - ck.fails
    print(f'[enchanting] RESULT {"PASS" if ck.fails == 0 else "FAIL"} '
          f'({passed}/{total} checks passed)')
    return 0 if ck.fails == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
