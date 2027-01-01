#!/usr/bin/env python3
"""1.21.11 brewing: real 0x37, 0x39, 0x11, 0x12, 0x13; never edits the fixture.

After building the runtime and release host:
    python tools/server-bench/brewing_menu_probe.py
    python tools/server-bench/container_round2_probe.py --skip-gui
Pass --overlay <classes> for a separately compiled runtime class directory.
"""
import argparse
import shutil
import struct
import tempfile
import time
import uuid
from pathlib import Path

from container_round2_probe import (ROOT, DEFAULT_HOST, click_raw, connect, find_region,
                                   free_port, item_id, offline_uuid, place_block,
                                   read_vi, start_host, vi, wait_join_settled)

POS = (0, -59, 0)
POTION = item_id('POTION')
POWDER = item_id('BLAZE_POWDER')
WART = item_id('NETHER_WART')
STONE = item_id('STONE')
WATER = (POTION, 1, 0)
AWKWARD = (POTION, 1, 3)


def slot(data, off):
    n, off = read_vi(data, off)
    if not n:
        return None, off
    item, off = read_vi(data, off)
    added, off = read_vi(data, off)
    removed, off = read_vi(data, off)
    assert not removed and added in (0, 1), (item, added, removed)
    potion = None
    if added:
        component, off = read_vi(data, off)
        assert component == 49 and data[off] == 1, (item, component, data[off:off+6].hex())
        potion, off = read_vi(data, off + 1)
        assert data[off:off + 3] == bytes(3), 'unexpected potion extension'
        off += 3
    return (item, n, potion), off


def content(data):
    window, off = read_vi(data)
    state, off = read_vi(data, off)
    count, off = read_vi(data, off)
    assert count == 41, (window, count)
    items = []
    for _ in range(count + 1):  # slots 0..40, then the carried stack
        stack, off = slot(data, off)
        items.append(stack)
    assert off == len(data), 'trailing bytes after carried stack'
    return state, items


def creative_potion(bot, index, value):
    # OPTIONAL_UNTRUSTED_STREAM_CODEC is delimited, unlike the S2C stack.
    raw = b'\x01' + vi(value) + bytes(3)
    bot.send(0x37, struct.pack('>h', index) + vi(1) + vi(POTION) + vi(1) + vi(0) +
             vi(49) + vi(len(raw)) + raw)


class Menu:
    def __init__(self, bot, seq):
        self.bot = bot
        self.off = len(bot.packets)
        self.window = None
        self.state = None
        self.slots = []
        self.data = {}
        bot.use_item_on(*POS, 1, seq)
        self.wait('type=11 title=container.brewing count=41',
                  lambda s: self.state is not None and set(self.data) == {0, 1})

    def poll(self):
        for packet in self.bot.packets[self.off:]:
            self.off += 1
            pid, data = packet[:2]
            if pid not in (0x39, 0x12, 0x13, 0x11):
                continue
            window, off = read_vi(data)
            if pid == 0x39:
                kind, off = read_vi(data, off)
                assert kind == 11 and b'container.brewing' in data[off:], (kind, data)
                self.window = window
            elif window == self.window:
                if pid == 0x12:
                    self.state, self.slots = content(data)
                elif pid == 0x13:
                    key, value = struct.unpack('>hh', data[off:])
                    assert key in (0, 1)
                    self.data[key] = value
                else:
                    raise AssertionError('unexpected forced menu close')

    def wait(self, name, test, timeout=3):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            self.poll()
            if self.slots and test(self.slots):
                print(f'[brewing] PASS {name}: state={self.state} data={self.data}', flush=True)
                return
            time.sleep(0.025)
        raise AssertionError((name, self.bot.error, self.window, self.state, self.data,
                              {i: v for i, v in enumerate(self.slots) if v}))

    def click(self, index, name, check, mode=0, button=0, stale=False):
        self.poll()
        state = self.state
        click_raw(self.bot, self.window, (state - 1) & 32767 if stale else state, index, button, mode)
        self.wait(name, lambda s: state != self.state and check(s))

    def close(self):
        self.bot.container_close(self.window)


def gameplay(bot):
    # 第 174 轮（round 123）：等进服收尾（Chunk Batch Finished/initial sequence）再放置，
    # 并像 container 探针一样对 managed placement 竞态重试一次（seq 1/3）。
    wait_join_settled(bot)
    placed = None
    for attempt in range(2):
        placed = place_block(bot, 0, -60, 0, 'BREWING_STAND', 1 if attempt == 0 else 3, POS)
        if placed is not None:
            break
        time.sleep(0.6)
    assert placed is not None, 'failed to place brewing stand'
    for index in (36, 37, 38):
        creative_potion(bot, index, 0)
    creative_potion(bot, 36, 99)  # invalid registry id must leave the water untouched
    bot.creative_slot(39, 1, WART)
    bot.creative_slot(40, 2, POWDER)
    bot.creative_slot(41, 7, STONE)
    m = Menu(bot, 2)
    assert m.data == {0: 0, 1: 0} and m.slots[:5] == [None] * 5
    assert m.slots[32:38] == [WATER] * 3 + [(WART, 1, None), (POWDER, 2, None), (STONE, 7, None)], m.slots
    m.click(32, 'stale click rejected', lambda s: s.count(WATER) == 3 and s[32] == WATER and not s[-1], stale=True)
    m.click(32, 'pickup water with component 49', lambda s: s[-1] == WATER and not s[32])
    m.click(3, 'reject bottle in reagent', lambda s: not s[3] and s[-1] == WATER)
    m.click(4, 'reject bottle in fuel', lambda s: not s[4] and s[-1] == WATER)
    m.click(0, 'put down bottle', lambda s: s[0] == WATER and not s[-1])
    m.click(33, 'quick-move bottle', lambda s: s[1] == WATER and not s[33], mode=1)
    m.click(2, 'swap bottle from hotbar', lambda s: s[:3] == [WATER] * 3 and not s[34], mode=2, button=2)
    m.click(1, 'reject stone swap', lambda s: s[1] == WATER and s[37] == (STONE, 7, None), mode=2, button=5)
    m.click(35, 'quick-move wart', lambda s: not s[35] and s[3] == (WART, 1, None), mode=1)
    m.click(36, 'quick-move blaze powder to fuel', lambda s: not s[36] and s[4] and s[4][0] == POWDER, mode=1)
    m.wait('one fuel charge for three bottles', lambda s: 0 < m.data[0] <= 400 and m.data[1] == 19 and s[4][1] == 1)
    first, previous_state = m.data[0], m.state
    m.wait('progress decreases', lambda s: 0 < m.data[0] < first)
    assert m.state == previous_state, 'timer advanced click state'
    m.click(1, 'active brew: remove one bottle', lambda s: not s[1] and s[-1] == WATER and m.data[0] > 0)
    m.click(1, 'active brew: reinsert without recharging', lambda s: s[1] == WATER and not s[-1] and m.data[1] == 19)
    m.close()
    m = Menu(bot, 3)
    assert m.slots[:3] == [WATER] * 3 and m.data[1] == 19
    m.wait('all three awkward, one wart spent', lambda s: s[:3] == [AWKWARD] * 3 and not s[3]
           and s[4] == (POWDER, 1, None) and m.data == {0: 0, 1: 19}, timeout=32)
    m.click(2, 'quick-move result', lambda s: not s[2] and s[5:41].count(AWKWARD) == 1, mode=1)
    m.click(1, 'pickup result', lambda s: s[-1] == AWKWARD and not s[1])
    m.click(33, 'place result into player inventory', lambda s: s[33] == AWKWARD and not s[-1])
    m.click(0, 'take last bottle onto cursor', lambda s: s[-1] == AWKWARD and s[:3] == [None] * 3)
    m.close()
    m = Menu(bot, 4)
    m.wait('close returns cursor exactly once', lambda s: not s[-1] and s[5:41].count(AWKWARD) == 3 and s.count(AWKWARD) == 3)
    m.click(33, 'reinsert brewed potion', lambda s: s[0] == AWKWARD and not s[33], mode=1)
    m.click(0, 'disconnect with carried potion', lambda s: s[-1] == AWKWARD and not s[0])


def restart(bot):
    m = Menu(bot, 5)
    m.wait('restart: stand, fuel and player potions preserved', lambda s: s[:4] == [None] * 4
           and s[4] == (POWDER, 1, None) and s[5:41].count(AWKWARD) == 3 and not s[-1]
           and m.data == {0: 0, 1: 19})
    index = m.slots.index(AWKWARD)
    m.click(index, 'return a result to the stand after restart', lambda s: s[0] == AWKWARD and not s[index], mode=1)
    index = m.slots.index(AWKWARD, 5)
    m.click(index, 'stage a second result', lambda s: s[1] == AWKWARD and not s[index], mode=1)
    m.close()
    bot.command('gamemode creative')
    time.sleep(0.3)
    for i in range(5, 41):
        if not m.slots[i]:
            bot.creative_slot(i + 4, 64, STONE)
    m = Menu(bot, 6)
    assert all(m.slots[5:41]) and m.slots[5:41].count(AWKWARD) == 1, m.slots
    m.click(0, 'full inventory: pick up brewed potion', lambda s: not s[0] and s[-1] == AWKWARD)
    off = len(bot.packets)
    m.close()
    dropped = wait_for_drop(bot, off, 'full inventory: close drops component 49')
    m = Menu(bot, 7)
    assert not m.slots[0] and m.slots[1] == AWKWARD and not m.slots[-1] and m.slots.count(AWKWARD) == 2
    m.close()
    bot.command('gamemode survival')
    time.sleep(0.6)
    off = len(bot.packets)
    bot.player_action(0, *POS, 1, 8)
    time.sleep(2.65)  # brewing stand mined without a pickaxe
    bot.player_action(2, *POS, 1, 9)
    assert wait_for_drop(bot, off, 'survival break drops component 49') != dropped


def wait_for_drop(bot, off, label):
    end = time.monotonic() + 3
    while time.monotonic() < end:
        for packet in bot.packets[off:]:
            off += 1
            pid, data = packet[:2]
            if pid != 0x61:
                continue
            entity, pos = read_vi(data)
            if data[pos:pos + 2] != bytes([8, 7]):
                continue
            stack, pos = slot(data, pos + 2)
            if stack == AWKWARD and data[pos:] == b'\xff':
                print(f'[brewing] PASS {label}: awkward potion entity={entity}')
                return entity
        time.sleep(0.05)
    raise AssertionError('missing brewed potion entity metadata')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, default=DEFAULT_HOST)
    ap.add_argument('--region', type=Path, default=find_region())
    ap.add_argument('--out', type=Path, default=ROOT / 'build' / 'brewing-menu-probe')
    ap.add_argument('--overlay', type=Path)
    args = ap.parse_args()
    args.out.mkdir(exist_ok=True, parents=True)
    out = Path(tempfile.mkdtemp(prefix='brew-', dir=args.out.resolve()))
    print(f'[brewing] temp copy and logs: {out}', flush=True)
    world = out / 'world'
    shutil.copytree(args.region, world / 'region')
    for name in ('level.dat', 'data'):
        src = args.region.parent / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.is_file():
            shutil.copy2(src, world / name)
    ops = out / 'ops.json'
    ops.write_text('[{"uuid":"%s","name":"ProbeA","level":4,"bypassesPlayerLimit":false}]'
                   % uuid.UUID(bytes=offline_uuid('ProbeA')), encoding='utf8')
    classes = f'{ROOT}/java/rt/build/classes;{ROOT}/java/demo/build/classes'
    if args.overlay:
        classes = f'{args.overlay.resolve()};{classes}'
    for test, seconds in ((gameplay, 37), (restart, 13)):
        port = free_port()
        proc = start_host(args.host.resolve(), out, world, port, seconds, ops, classes, test.__name__ + '.log')
        bot = None
        try:
            bot = connect(port, {'checks': {}})
            time.sleep(0.8)
            test(bot)
        except BaseException:
            if proc.poll() is None:
                proc.terminate()  # the only world here is our disposable copy
            raise
        finally:
            if bot:
                bot.close()
            proc.wait(timeout=seconds + 20)
        assert proc.returncode == 0, (test.__name__, proc.returncode)
    print('[brewing] RESULT PASS')


if __name__ == '__main__':
    main()
