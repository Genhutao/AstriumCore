#!/usr/bin/env python3
"""Protocol 774 stonecutter: compare Update Recipes to the vanilla jar, then play on a disposable world."""
import argparse
from collections import Counter
from functools import lru_cache
import json
from pathlib import Path
import shutil
import struct
import tempfile
import uuid
from zipfile import ZipFile

from container_round2_probe import (ROOT, DEFAULT_HOST, click_raw, connect, find_region,
                                   free_port, item_id, offline_uuid, place_block,
                                   read_vi, start_host, vi)


@lru_cache(None)
def registry_id(name):
    return item_id(name.removeprefix('minecraft:').upper())


def vanilla(jar):
    rows = []
    # RecipeManager.prepare uses a TreeMap<Identifier, ...>. Vanilla has one namespace.
    with ZipFile(jar) as archive:
        for path in sorted(archive.namelist()):
            if not (path.startswith('data/minecraft/recipe/') and path.endswith('.json')):
                continue
            recipe = json.loads(archive.read(path))
            if recipe['type'] != 'minecraft:stonecutting':
                continue
            source, result = recipe['ingredient'], recipe['result']
            assert isinstance(source, str) and not source.startswith('#'), (path, source)
            assert set(result) <= {'id', 'count'}, (path, result)
            rows.append((registry_id(source), registry_id(result['id']), result.get('count', 1)))
    return rows


class Reader:
    def __init__(self, body):
        self.body, self.off = body, 0

    def varint(self):
        value, self.off = read_vi(self.body, self.off)
        return value

    def stack(self):
        count = self.varint()
        if not count:
            return (0, 0)
        item = self.varint()
        patch = self.varint(), self.varint()
        assert patch == (0, 0), (item, patch)
        return item, count

    def end(self):
        assert self.off == len(self.body), (self.off, len(self.body))


def receive(bot, start, packet, window=None):
    p = bot.wait_packet(lambda p: p[0] == packet and
                        (window is None or read_vi(p[1])[0] == window), start=start)
    assert p, (f'missing {packet:#x}', window, bot.error, bot.kicked)
    return Reader(p[1])


def check_recipes(bot, expected):
    r = receive(bot, 0, 0x83)
    # RecipePropertySet uses an ordinary item list; only stonecutting uses a direct HolderSet.
    properties = r.varint()
    assert properties == 3, properties
    actual = {}
    for _ in range(properties):
        size = r.varint()
        assert 0 < size <= 64
        key = r.body[r.off:r.off + size].decode('utf8')
        r.off += size
        assert key not in actual, key
        n = r.varint()
        assert 0 < n <= 12, (key, n)
        actual[key] = [r.varint() for _ in range(n)]
        assert len(set(actual[key])) == n, (key, actual[key])
    kinds = ('axe boots chestplate helmet hoe horse_armor leggings nautilus_armor pickaxe shovel spear sword').split()
    assert {key: set(values) for key, values in actual.items()} == {
        'minecraft:smithing_template': {registry_id('netherite_upgrade_smithing_template')},
        'minecraft:smithing_base': {registry_id('diamond_' + kind) for kind in kinds},
        'minecraft:smithing_addition': {registry_id('netherite_ingot')},
    }, actual
    count = r.varint()
    assert count == len(expected), count
    for i, row in enumerate(expected):
        direct, source, display = r.varint(), r.varint(), r.varint()
        output, amount = r.stack()
        assert (direct, display) == (2, 3), (i, direct, display)
        assert (source, output, amount) == row, (i, (source, output, amount), row)
    r.end()
    print(f'PASS 0x83: {count} ordered rows, 58 inputs, 1x147/2x67/4x32/8x8, {r.off} bytes')


def content(bot, start, window):
    r = receive(bot, start, 0x12, window)
    wid, state, count = r.varint(), r.varint(), r.varint()
    assert wid == window and count == (38 if window else 46), (wid, count)
    slots = [r.stack() for _ in range(count)]
    carried = r.stack()
    r.end()
    return state, slots, carried


def totals(slots):
    counts = Counter()
    for item, amount in slots:
        if amount:
            counts[item] += amount
    return counts


EMPTY = (0, 0)
POS = (0, -59, 0)


class Menu:
    def __init__(self, bot, seq):
        self.bot = bot
        start = len(bot.packets)
        bot.use_item_on(*POS, 1, seq)
        r = receive(bot, start, 0x39)
        self.window, kind = r.varint(), r.varint()
        assert self.window > 0 and kind == 24 and b'container.stonecutter' in r.body[r.off:], kind
        self.sync(start)
        self.expect()

    def sync(self, start):
        self.state, self.slots, self.cursor = content(self.bot, start, self.window)
        r = receive(self.bot, start, 0x13, self.window)
        r.varint()
        prop, self.selected = struct.unpack('>hh', r.body[r.off:])
        assert prop == 0, prop
        self.items = totals(self.slots[2:])
        return self

    def click(self, slot, button=0, mode=0, state=None):
        start = len(self.bot.packets)
        click_raw(self.bot, self.window, self.state if state is None else state, slot, button, mode)
        return self.sync(start)

    def select(self, index):
        start = len(self.bot.packets)
        self.bot.send(0x10, vi(self.window) + vi(index))
        return self.sync(start)

    def expect(self, source=EMPTY, selected=-1, preview=EMPTY, cursor=EMPTY):
        actual = self.slots[0], self.selected, self.slots[1], self.cursor
        assert actual == (source, selected, preview, cursor), (self.state, actual, source, selected, preview, cursor)

    def close(self, expected):
        start = len(self.bot.packets)
        self.bot.container_close(self.window)
        _, slots, cursor = content(self.bot, start, 0)
        assert cursor == EMPTY and totals(slots[9:45]) == expected, (cursor, totals(slots), expected)


def play(bot, recipes):
    check_recipes(bot, recipes)
    stone, copper = item_id('STONE'), item_id('COPPER_BLOCK')
    choices = [(out, n) for src, out, n in recipes if src == stone]
    copper_choices = [(out, n) for src, out, n in recipes if src == copper]
    assert len(choices) == 7, choices
    placed = place_block(bot, 0, -60, 0, 'STONECUTTER', 1, POS)
    assert placed is not None, ('place stonecutter', bot.pos, bot.error)
    bot.creative_slot(36, 5, stone)
    bot.creative_slot(37, 3, copper)
    m = Menu(bot, 2)
    assert m.slots[29:31] == [(stone, 5), (copper, 3)], m.slots
    initial = m.items.copy()
    m.select(0).expect()
    m.click(29).expect(cursor=(stone, 5))
    m.click(1).expect(cursor=(stone, 5))  # output is read-only
    m.click(0).expect((stone, 5))
    bot.send(0x10, vi(m.window + 128) + vi(0))
    for invalid in (-1, 7, 128):
        m.select(invalid).expect((stone, 5))
    m.click(1).expect((stone, 5))
    for i, output in enumerate(choices):
        m.select(i).expect((stone, 5), i, output)
    print(f'PASS menu=24 slots=38 data[0]=-1; 0x10 invalid/empty/read-only; stone={choices}')

    slab = item_id('STONE_SLAB')
    index = choices.index((slab, 2))
    m.select(index).expect((stone, 5), index, (slab, 2))
    m.select(128).expect((stone, 5), index, (slab, 2))
    # Occupied hotbar swap and incompatible cursor must not consume a pending result.
    m.click(1, button=1, mode=2).expect((stone, 5), index, (slab, 2))
    m.click(30).expect((stone, 5), index, (slab, 2), (copper, 3))
    m.click(1).expect((stone, 5), index, (slab, 2), (copper, 3))
    m.click(0).expect((copper, 3), cursor=(stone, 5))
    m.click(0).expect((stone, 5), cursor=(copper, 3))
    m.click(30).expect((stone, 5))
    m.select(index).expect((stone, 5), index, (slab, 2))
    old = m.state
    m.click(1, button=1).expect((stone, 4), index, (slab, 2), (slab, 2))
    m.click(1, button=1, state=old).expect((stone, 4), index, (slab, 2), (slab, 2))
    m.click(1).expect((stone, 3), index, (slab, 2), (slab, 4))
    m.click(29).expect((stone, 3), index, (slab, 2))
    m.click(1, mode=1).expect()
    m.click(1, mode=1).expect()
    expected = initial - Counter({stone: 5}) + Counter({slab: 10})
    assert m.items == expected, (m.items, expected)
    print('PASS right/left pickup, stale state rejected, shift-result x3, empty retry: 5 stone -> 10 slabs')

    m.click(30, mode=1).expect((copper, 3))
    for i, output in enumerate(copper_choices):
        m.select(i).expect((copper, 3), i, output)
    cut = item_id('CUT_COPPER_SLAB')
    index = copper_choices.index((cut, 8))
    m.select(index).expect((copper, 3), index, (cut, 8))
    m.click(1).expect((copper, 2), index, (cut, 8), (cut, 8))
    expected[copper] -= 1
    expected[cut] += 8
    m.close(expected)
    bot.container_close(m.window)
    reopened = Menu(bot, 3)
    assert reopened.items == expected, (reopened.items, expected)
    reopened.click(1, mode=1).expect()
    reopened.close(expected)
    print('PASS input swap resets selection, shift-input, close twice/reopen: 2 copper + 8 cut slabs, no preview refund')

    # Exercise both other output sizes, including a direct swap into an empty hotbar slot.
    bot.creative_slot(36, 1, stone)
    bot.creative_slot(37, 1, copper)
    bot.creative_slot(38, 0, 0)
    m = Menu(bot, 4)
    before = m.items.copy()
    brick, cut_block = item_id('STONE_BRICKS'), item_id('CUT_COPPER')
    m.click(29, mode=1).expect((stone, 1))
    index = choices.index((brick, 1))
    m.select(index).expect((stone, 1), index, (brick, 1))
    m.click(1, button=2, mode=2).expect()
    assert m.slots[31] == (brick, 1), m.slots[31]
    m.click(30, mode=1).expect((copper, 1))
    index = copper_choices.index((cut_block, 4))
    m.select(index).expect((copper, 1), index, (cut_block, 4))
    m.click(1, mode=1).expect()
    m.close(before - Counter({stone: 1, copper: 1}) + Counter({brick: 1, cut_block: 4}))
    print('PASS hotbar swap x1, shift x4: 1 stone -> 1 stone bricks, 1 copper -> 4 cut copper')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, default=DEFAULT_HOST)
    parser.add_argument('--classes', default=f'{ROOT}/java/rt/build/classes;{ROOT}/java/demo/build/classes')
    parser.add_argument('--jar', type=Path, default=Path('J:/MC-chajian/build/tmp/server-1.21.11.jar'))
    parser.add_argument('--seconds', type=int, default=15)
    args = parser.parse_args()
    if not __debug__:
        parser.error('assertions required; do not use python -O')
    entries = vanilla(args.jar)
    assert len(entries) == 254 and len({a for a, _, _ in entries}) == 58
    assert Counter(n for _, _, n in entries) == {1: 147, 2: 67, 4: 32, 8: 8}
    region = find_region()
    assert region, 'missing world-20261209 fixture'
    classes = ';'.join(str(Path(p).resolve()) for p in args.classes.split(';'))
    out = Path(tempfile.mkdtemp(prefix='stonecutter-', dir=ROOT / 'build'))
    print(f'run={out}')
    world = out / 'world'
    shutil.copytree(region, world / 'region')
    for name in ('level.dat', 'data'):
        src = region.parent / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.is_file():
            shutil.copyfile(src, world / name)
    ops = out / 'ops.json'
    ops.write_text(json.dumps([dict(uuid=str(uuid.UUID(bytes=offline_uuid('ProbeA'))), name='ProbeA',
                                    level=4, bypassesPlayerLimit=False)]), encoding='utf8')
    port = free_port()
    proc = start_host(args.host.resolve(), out, world, port, args.seconds, ops, classes)
    bot = None
    try:
        bot = connect(port, {'checks': {}})
        play(bot, entries)
        assert not bot.error and not bot.kicked, bot.error
        bot.close()
        bot = None
        assert proc.wait(timeout=args.seconds + 20) == 0, proc.returncode
    finally:
        if bot:
            bot.close()
        if proc.poll() is None:
            proc.kill()
            proc.wait()
    print('PASS stonecutter PLAY 774 host exit=0')


if __name__ == '__main__':
    main()
