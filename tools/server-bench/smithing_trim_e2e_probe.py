#!/usr/bin/env python3
"""PLAY an armour trim on a disposable host and verify it persists across a restart.

The upgrade probe (smithing_probe.py) owns the netherite path and leaves the table full of
upgrade ingredients, so bolting a trim onto it invalidates the container window. This probe
starts from a clean fixture and does exactly one thing: place a sentry trim template, an iron
chestplate and a gold ingot, take the trimmed result, and check that the trim component
survives the save/reload path.

Expectations come from the vanilla 1.21.11 jar (18 smithing_trim recipes, 11 trim materials),
never from the implementation.
"""
import argparse
from collections import Counter
import gzip
import hashlib
import json
from pathlib import Path
import shutil
import struct
import sys
import tempfile
import uuid

from container_round2_probe import (DEFAULT_HOST, ROOT, click_raw, connect, find_region,
                                    free_port, item_id, offline_uuid, place_block, read_vi,
                                    start_host)
from persistence_probe import nbt_read
from smithing_probe import EMPTY, Reader, Stack, content, inventory, receive, registry, totals

POS = (0, -59, 0)
# connect() logs in as ProbeA, so the op entry must use that exact name.
PLAYER = str(uuid.UUID(bytes=offline_uuid('ProbeA')))

TEMPLATE = 'sentry_armor_trim_smithing_template'
BASE = 'iron_chestplate'
MATERIAL = 'gold_ingot'

# Second combination: wild pattern (index 17), emerald material (index 3), diamond helmet.
TEMPLATE2 = 'wild_armor_trim_smithing_template'
BASE2 = 'diamond_helmet'
MATERIAL2 = 'emerald'
TRIM_MATERIAL2 = 3
TRIM_PATTERN2 = 17
# Wire indices: gold is trim_material #4, sentry is trim_pattern #8 (registry order).
TRIM_MATERIAL = 4
TRIM_PATTERN = 8
TRIM_MATERIAL_ID = 'minecraft:gold'

# Registry order, matching ArmorTrimValue / the native wire tables.
MATERIALS = ['amethyst', 'copper', 'diamond', 'emerald', 'gold', 'iron', 'lapis', 'netherite',
             'quartz', 'redstone', 'resin']
PATTERNS = ['bolt', 'coast', 'dune', 'eye', 'flow', 'host', 'raiser', 'rib', 'sentry', 'shaper',
            'silence', 'snout', 'spire', 'tide', 'vex', 'ward', 'wayfinder', 'wild']


def vanilla(key):
    return key[len('minecraft:'):] if key.startswith('minecraft:') else key
TRIM_PATTERN_ID = 'minecraft:sentry'


def vanilla_trim(jar):
    """The vanilla smithing_trim recipe for the sentry template, from the jar."""
    from zipfile import ZipFile
    with ZipFile(jar) as z:
        raw = z.read('data/minecraft/recipe/sentry_armor_trim_smithing_template_smithing_trim.json')
    recipe = json.loads(raw)
    assert recipe['type'] == 'minecraft:smithing_trim', recipe
    assert recipe['template'] == 'minecraft:' + TEMPLATE, recipe
    assert recipe['pattern'] == TRIM_PATTERN_ID, recipe
    return recipe


def fixture(path):
    """One template, one chestplate, a stack of gold ingots, and a spare diamond sword."""
    items = {1: (TEMPLATE, 1, 0, ''), 2: (BASE, 1, 0, 'Probe'), 3: (MATERIAL, 5, 0, ''),
             4: ('diamond_sword', 1, 0, ''),
             # Second combination, different material index and pattern index.
             5: (TEMPLATE2, 1, 0, ''), 6: (BASE2, 1, 0, ''), 7: (MATERIAL2, 3, 0, '')}

    def text(value):
        encoded = value.encode('utf8')
        return struct.pack('>H', len(encoded)) + encoded

    def tag(kind, key, value):
        return bytes([kind]) + text(key) + value

    inventory = bytearray(struct.pack('>Bi', 10, len(items)))
    expected = [EMPTY] * 46
    for slot, (kind, count, damage, name) in items.items():
        inventory += tag(1, 'Slot', bytes([slot])) + tag(8, 'id', text('minecraft:' + kind))
        inventory += tag(3, 'count', struct.pack('>i', count))
        if name:
            patch = tag(8, 'minecraft:custom_name', text(name))
            inventory += tag(10, 'components', patch + b'\0')
        inventory += b'\0'
        expected[slot if slot >= 9 else slot + 36] = Stack(registry(kind), count, damage, name)
    root = tag(9, 'Pos', struct.pack('>Biddd', 6, 3, 0.5, -59.0, 0.5))
    root += tag(9, 'Rotation', struct.pack('>Biff', 5, 2, 0.0, 0.0))
    root += tag(3, 'playerGameType', struct.pack('>i', 1)) + tag(9, 'Inventory', inventory)
    root += tag(5, 'Health', struct.pack('>f', 20.0)) + tag(5, 'foodSaturationLevel', struct.pack('>f', 5.0))
    root += tag(3, 'foodLevel', struct.pack('>i', 20)) + tag(5, 'XpP', struct.pack('>f', 0.0))
    for key in ('XpTotal', 'XpLevel', 'SelectedItemSlot'):
        root += tag(3, key, struct.pack('>i', 0))
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(gzip.compress(tag(10, '', root + b'\0')))
    return expected


def read_saved(path):
    """Player data, including the trim component when present."""
    data = nbt_read(path)
    assert data['playerGameType'] == 0, data['playerGameType']
    slots = [EMPTY] * 46
    for entry in data['Inventory']:
        index = entry['Slot']
        assert 0 <= index < 36, entry
        if index < 9:
            index += 36
        assert slots[index] == EMPTY and entry['count'] > 0, entry
        patch = entry.get('components', {})
        allowed = {'minecraft:damage', 'minecraft:custom_name', 'minecraft:trim'}
        assert not patch or set(patch) <= allowed, patch
        trim = ()
        if 'minecraft:trim' in patch:
            trim_tag = patch['minecraft:trim']
            assert set(trim_tag) == {'material', 'pattern'}, trim_tag
            # The wire/network form uses registry indices; the disk form uses registry keys.
            # Normalise to indices so both sides compare equal.
            trim = (MATERIALS.index(vanilla(trim_tag['material'])),
                    PATTERNS.index(vanilla(trim_tag['pattern'])))
        name = ''
        if 'minecraft:custom_name' in patch:
            from smithing_probe import plain_text
            name = plain_text(patch['minecraft:custom_name'])
        slots[index] = Stack(registry(entry['id']), entry['count'],
                             patch.get('minecraft:damage', 0), name, trim)
    return slots


class Menu:
    """Smithing menu over the probe's own expectations."""

    def __init__(self, bot, seq, expected):
        self.bot = bot
        self.expected = expected if isinstance(expected, Counter) else totals(expected)
        start = len(bot.packets)
        bot.use_item_on(*POS, 1, seq)
        r = receive(bot, start, 0x39)
        self.window, kind, title = r.vi(), r.vi(), r.text_component()
        r.end()
        assert self.window > 0 and kind == 21 and title == {'translate': 'container.upgrade'}, (kind, title)
        self.sync(start)

    def sync(self, start):
        self.state, self.slots, self.cursor = content(self.bot, start, self.window)
        r = receive(self.bot, start, 0x13, self.window)
        assert r.vi() == self.window
        prop = struct.unpack('>hh', r.take(4))
        r.end()
        assert prop in ((0, 0), (0, 1)), prop
        actual = totals(self.slots[:3] + self.slots[4:] + [self.cursor])
        assert actual == self.expected, ('item conservation', self.state, actual - self.expected,
                                         self.expected - actual, self.slots[:4], self.cursor)

    def click(self, slot, mode=0, button=0, state=None):
        start = len(self.bot.packets)
        click_raw(self.bot, self.window, self.state if state is None else state, slot, button, mode)
        self.sync(start)
        return self

    def expect(self, template=EMPTY, base=EMPTY, addition=EMPTY, preview=EMPTY, cursor=EMPTY):
        actual = self.slots[:4] + [self.cursor]
        expected = [template, base, addition, preview, cursor]
        assert actual == expected, (self.state, actual, expected)

    def close(self):
        start = len(self.bot.packets)
        self.bot.container_close(self.window)
        return inventory(self.bot, start, self.expected)


def play(bot, expected, report):
    placed = place_block(bot, 0, -60, 0, 'SMITHING_TABLE', 1, POS)
    assert placed == 20598, ('smithing block state', placed, bot.pos, bot.error)
    report['placed'] = placed
    bot.creative_slot(36, 0, 0)
    start = len(bot.packets)
    bot.command('gamemode survival')
    assert bot.wait_packet(lambda p: p[0] == 0x3E and not p[1][0] & 8, start=start), 'not in survival'
    m = Menu(bot, 2, expected)
    combos = [
        (TEMPLATE, BASE, MATERIAL, TRIM_MATERIAL, TRIM_PATTERN, 'sentry/gold'),
        (TEMPLATE2, BASE2, MATERIAL2, TRIM_MATERIAL2, TRIM_PATTERN2, 'wild/emerald'),
    ]
    report['trims'] = []
    for template_name, base_name, material_name, want_mat, want_pat, label in combos:
        # Clear any leftover material from the previous combination so the addition slot is
        # free before this round places its own inputs.
        for slot in range(4):
            if m.slots[slot].count:
                m.click(slot)
                m.click(m.slots.index(EMPTY, 31))
        assert not any(st.count for st in m.slots[:4]), ('table not empty', label, m.slots[:4])
        # Locate the fixture stacks by identity: the host may place them in either section.
        by_item = {st.item: st for st in m.slots[4:] if st.count}
        template = by_item[registry(template_name)]
        base = by_item[registry(base_name)]
        material = by_item[registry(material_name)]
        assert template.item == registry(template_name), (label, template)
        assert base.item == registry(base_name), (label, base)

        # Place the three inputs. A stacked material is the case the preview gate used to reject.
        m.click(m.slots.index(template, 4), mode=1).expect(template=template)
        m.click(m.slots.index(base, 4), mode=1).expect(template=template, base=base)
        m.click(m.slots.index(material, 4), mode=1)
        preview = m.slots[3]
        assert preview.item == registry(base_name), ('trim preview item', label, preview)
        assert preview.trim == (want_mat, want_pat), ('trim preview value', label, preview.trim)
        assert preview.damage == base.damage, ('trim preview lost damage', label, preview, base)
        print(f'PASS trim preview ({label}): {base_name} -> {preview.trim}')

        # Take it: one material is consumed, the base keeps its identity but gains the trim.
        m.expected -= totals([template._replace(count=1), base, material._replace(count=1)])
        m.expected += totals([preview])
        m.click(3).expect(addition=material._replace(count=material.count - 1), cursor=preview)
        m.click(m.slots.index(EMPTY, 31)).expect(
                addition=material._replace(count=material.count - 1))
        assert any(st == preview for st in m.slots[4:]), ('trim not stored', label, m.slots)
        report['trims'].append(dict(label=label, item=preview.item, trim=list(preview.trim)))
        print(f'PASS trim taken ({label}), one material consumed')

    slots = m.close()
    for entry in report['trims']:
        # The name is display data; the identity that matters here is item + trim component.
        assert any(st.item == entry['item'] and st.count == 1 and st.trim == tuple(entry['trim'])
                   for st in slots), ('trim lost on close', entry, slots)
    return slots


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--host', type=Path, default=DEFAULT_HOST)
    ap.add_argument('--classes', default=f'{ROOT}/java/rt/build/classes;{ROOT}/java/demo/build/classes')
    ap.add_argument('--jar', type=Path, default=Path('J:/MC-chajian/build/tmp/server-1.21.11.jar'))
    ap.add_argument('--seconds', type=int, default=20)
    args = ap.parse_args()
    if not __debug__:
        ap.error('assertions required; do not use python -O')
    vanilla_trim(args.jar)
    region = find_region()
    assert region, 'missing world-20261209 fixture'
    base = ROOT / 'build/trim-probe'
    base.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix='play-', dir=base))
    print(f'run={out}', flush=True)
    world = out / 'world'
    shutil.copytree(region, world / 'region')
    for name in ('level.dat', 'data'):
        src = region.parent / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.is_file():
            shutil.copyfile(src, world / name)
    ops = out / 'ops.json'
    ops.write_text(json.dumps([dict(uuid=PLAYER, name='ProbeA', level=4,
                                    bypassesPlayerLimit=False)]), 'utf8')
    path = world / 'playerdata' / f'{PLAYER}.dat'
    expected = fixture(path)
    classes = ';'.join(str(Path(p).resolve()) for p in args.classes.split(';'))
    host = args.host.resolve()
    report = {'sha256': {f.name: hashlib.sha256(f.read_bytes()).hexdigest()
                         for f in (host, host.with_name('mcchajian_bridge.dll'))}, 'ports': [], 'exits': []}
    try:
        for phase, seconds in enumerate((args.seconds, 7)):
            port = free_port()
            while port in report['ports']:
                port = free_port()
            report['ports'].append(port)
            proc = start_host(host, out, world, port, seconds, ops, classes, f'host-{phase}.log')
            bot = None
            try:
                bot = connect(port, {'checks': {}})
                if phase == 0:
                    expected = play(bot, expected, report)
                else:
                    assert inventory(bot, 0, totals(expected)) == expected, 'reconnected layout'
                    m = Menu(bot, 1, totals(expected))
                    assert m.slots[4:] == expected[9:45], m.slots
                    m.click(3, mode=1).expect()
                    assert m.close() == expected
                assert not bot.error and not bot.kicked, (bot.error, bot.kicked)
                bot.close()
                bot = None
                report['exits'].append(proc.wait(timeout=seconds + 20))
                assert proc.returncode == 0, proc.returncode
            finally:
                if bot:
                    bot.close()
                if proc.poll() is None:
                    proc.kill()
                    proc.wait()
            saved = read_saved(path)
            assert saved == expected, ('disk inventory', saved, expected)
            report[f'saved_{phase}'] = [dict(slot=i, stack=s) for i, s in enumerate(saved) if s.count]
            trims = [s for s in saved if s.trim]
            want = sorted(tuple(entry['trim']) for entry in report['trims'])
            got = sorted(s.trim for s in trims)
            assert got == want, ('trim set on disk', got, want)
            print(f'PASS host {phase} exit=0, {len(trims)} trims survived the save ({got})')
        report['pass'] = True
    except Exception as exc:
        report['failure'] = repr(exc)
        raise
    finally:
        (out / 'result.json').write_text(json.dumps(report, indent=2), encoding='utf8')
    print('PASS smithing trim PLAY 774: preview, take, restart and reconnect with the trim intact')


if __name__ == '__main__':
    main()
