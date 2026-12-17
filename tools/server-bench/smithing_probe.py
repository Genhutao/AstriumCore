#!/usr/bin/env python3
"""PLAY 774 smithing upgrades on a disposable host; compare against the vanilla 1.21.11 jar."""
import argparse
from collections import Counter
from functools import lru_cache
import gzip
import hashlib
import json
from pathlib import Path
import shutil
import struct
import tempfile
from typing import NamedTuple
import uuid
from zipfile import ZipFile

from container_round2_probe import (DEFAULT_HOST, ROOT, click_raw, connect, find_region,
                                   free_port, item_id, offline_uuid, place_block, read_vi,
                                   start_host, unpack_block_pos)
from persistence_probe import nbt_read

POS = (0, -59, 0)
PLAYER = str(uuid.UUID(bytes=offline_uuid('ProbeA')))
TEMPLATE = 'netherite_upgrade_smithing_template'
ADDITION = 'netherite_ingot'
SENTRY = 'sentry_armor_trim_smithing_template'
GOLD = 'gold_ingot'
WRONG_BASE = 'iron_sword'


@lru_cache(None)
def registry(name):
    return item_id(name.removeprefix('minecraft:').upper())


def upgrades(jar):
    """Netherite upgrades from the vanilla jar (trims are checked separately)."""
    rows = {}
    with ZipFile(jar) as z:
        for path in sorted(z.namelist()):
            if not (path.startswith('data/minecraft/recipe/') and path.endswith('.json')):
                continue
            r = json.loads(z.read(path))
            if r['type'] != 'minecraft:smithing_transform':
                continue
            extra = r['addition']
            if extra.startswith('#minecraft:'):
                tag = extra.removeprefix('#minecraft:')
                extra, = json.loads(z.read(f'data/minecraft/tags/item/{tag}.json'))['values']
            assert (r['template'], extra) == ('minecraft:' + TEMPLATE, 'minecraft:' + ADDITION), r
            base = r['base'].removeprefix('minecraft:')
            assert base not in rows and set(r['result']) == {'id'}, r
            rows[base] = r['result']['id'].removeprefix('minecraft:')
    assert len(rows) == len(set(rows.values())) == 12, rows
    assert rows['diamond_sword'] == 'netherite_sword', rows
    return rows


class Stack(NamedTuple):
    item: int
    count: int = 1
    damage: int = 0
    name: str = ''
    # ArmourTrim as (material registry id, pattern registry id), both network ids.
    trim: tuple = ()


EMPTY = Stack(0, 0)


def totals(stacks):
    # Count by identity INCLUDING components. Never count the virtual preview.
    result = Counter()
    for s in stacks:
        if s.count:
            result[s._replace(count=1)] += s.count
    return result


def fixture(rows, path):
    """Load real stack patches through playerdata, not the creative-slot projection."""
    bases = [('diamond_sword', 73, 'Probe A'), ('diamond_sword', 195, 'Probe B')]
    bases += [(base, 0, '') for base in rows if base != 'diamond_sword']
    # Hotbar 0 stays free for placing the table. Leave ingredients for the refund check.
    items = {1: (TEMPLATE, len(bases) + 1, 0, ''), 2: (ADDITION, len(bases) + 2, 0, ''),
             3: (SENTRY, 1, 0, ''), 4: (GOLD, 2, 0, ''), 5: (WRONG_BASE, 1, 0, '')}
    for slot, (base, damage, name) in enumerate(bases, 9):
        items[slot] = (base, 1, damage, name)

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
            patch += tag(3, 'minecraft:damage', struct.pack('>i', damage))
            inventory += tag(10, 'components', patch + b'\0')
        inventory += b'\0'
        expected[slot if slot >= 9 else slot + 36] = Stack(registry(kind), count, damage, name)
    # Include the normal mutable player fields so the host can patch and verify the save.
    root = tag(9, 'Pos', struct.pack('>Biddd', 6, 3, 0.5, -59.0, 0.5))
    root += tag(9, 'Rotation', struct.pack('>Biff', 5, 2, 0.0, 0.0))
    root += tag(3, 'playerGameType', struct.pack('>i', 1)) + tag(9, 'Inventory', inventory)
    root += tag(5, 'Health', struct.pack('>f', 20.0)) + tag(5, 'foodSaturationLevel', struct.pack('>f', 5.0))
    root += tag(3, 'foodLevel', struct.pack('>i', 20)) + tag(5, 'XpP', struct.pack('>f', 0.0))
    for key in ('XpTotal', 'XpLevel', 'SelectedItemSlot'):
        root += tag(3, key, struct.pack('>i', 0))
    path.parent.mkdir(parents=True)
    path.write_bytes(gzip.compress(tag(10, '', root + b'\0')))
    crafts = [(Stack(registry(base), 1, damage, name), Stack(registry(rows[base]), 1, damage, name))
              for base, damage, name in bases]
    return expected, crafts


def plain_text(value):
    if isinstance(value, dict):
        assert set(value) == {'text'}, value
        value = value['text']
    assert isinstance(value, str) and value, value
    return value


def read_saved(path):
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
        assert not patch or set(patch) == {'minecraft:damage', 'minecraft:custom_name'}, patch
        slots[index] = Stack(registry(entry['id']), entry['count'], patch.get('minecraft:damage', 0),
                             plain_text(patch['minecraft:custom_name']) if patch else '')
    return slots


class Reader:
    def __init__(self, body):
        self.body, self.off = body, 0

    def take(self, length):
        assert 0 <= length <= len(self.body) - self.off, (length, self.off, len(self.body))
        self.off += length
        return self.body[self.off - length:self.off]

    def vi(self):
        number, self.off = read_vi(self.body, self.off)
        return number

    def nbt_string(self):
        return self.take(struct.unpack('>H', self.take(2))[0]).decode('utf8')

    def text_component(self):
        # Network NBT has no root name. These fixtures use literal or translation-only text.
        kind = self.take(1)[0]
        if kind == 8:
            return self.nbt_string()
        assert kind == 10, kind
        compound = {}
        while (kind := self.take(1)[0]) != 0:
            key = self.nbt_string()
            assert kind == 8 and key not in compound, (kind, key)
            compound[key] = self.nbt_string()
        return compound

    def stack(self):
        count = self.vi()
        if not count:
            return EMPTY
        item, added, removed = self.vi(), self.vi(), self.vi()
        # A trimmed armour stack carries exactly one component (minecraft:trim).
        assert item > 0 and 0 < count <= 64 and added in (0, 1, 2) and removed == 0, (item, count, added, removed)
        patch = {}
        for _ in range(added):
            # DataComponents 774 wire ids are the registration index - 1:
            #   DAMAGE=3, CUSTOM_NAME=6, TRIM=54 (ArmorTrim: material Holder, pattern Holder).
            key = self.vi()
            assert key in (3, 6, 54) and key not in patch, (item, key, patch)
            if key == 3:
                patch[key] = self.vi()
            elif key == 6:
                patch[key] = plain_text(self.text_component())
            else:
                patch[key] = (self.vi(), self.vi())
        return Stack(item, count, patch.get(3, 0), patch.get(6, ''), patch.get(54, ()))

    def end(self):
        assert self.off == len(self.body), ('trailing packet data', self.off, len(self.body))


def receive(bot, start, packet, window=None):
    p = bot.wait_packet(lambda p: p[0] == packet and (window is None or read_vi(p[1])[0] == window), start=start)
    assert p, (f'missing {packet:#x}', window, bot.error, bot.kicked)
    return Reader(p[1])


def check_properties(bot, rows):
    # RecipePropertySet uses a direct item list, not the HolderSet count+1 encoding.
    r = receive(bot, 0, 0x83)
    actual = {}
    size = r.vi()
    assert size == 3, ('0x83 property set count', size)
    for _ in range(size):
        key = r.take(r.vi()).decode('utf8')
        count = r.vi()
        assert key not in actual and 0 < count <= len(rows), (key, count)
        actual[key] = {r.vi() for _ in range(count)}
        assert len(actual[key]) == count, ('duplicate property item', key)
    assert actual == {'minecraft:smithing_template': {registry(TEMPLATE)},
                      'minecraft:smithing_base': {registry(base) for base in rows},
                      'minecraft:smithing_addition': {registry(ADDITION)}}, actual
    # The independent stonecutter probe owns the following recipe displays.
    assert r.vi() == 254, 'misaligned stonecutter recipe list'
    return {key: sorted(values) for key, values in actual.items()}


def content(bot, start, window):
    r = receive(bot, start, 0x12, window)
    wid, state, size = r.vi(), r.vi(), r.vi()
    assert wid == window and size == (40 if window else 46), (wid, size)
    slots, cursor = [r.stack() for _ in range(size)], r.stack()
    r.end()
    return state, slots, cursor


def inventory(bot, start, expected):
    _, slots, cursor = content(bot, start, 0)
    assert cursor == EMPTY and slots[:9] == [EMPTY] * 9 and slots[45] == EMPTY, (cursor, slots)
    assert totals(slots) == expected, ('player inventory', totals(slots) - expected, expected - totals(slots))
    return slots


class Menu:
    def __init__(self, bot, seq, expected):
        self.bot, self.expected = bot, expected.copy()
        start = len(bot.packets)
        bot.use_item_on(*POS, 1, seq)
        r = receive(bot, start, 0x39)
        self.window, kind, title = r.vi(), r.vi(), r.text_component()
        r.end()
        assert self.window > 0 and kind == 21 and title == {'translate': 'container.upgrade'}, (kind, title)
        self.sync(start)
        self.expect()

    def sync(self, start):
        self.state, self.slots, self.cursor = content(self.bot, start, self.window)
        r = receive(self.bot, start, 0x13, self.window)
        assert r.vi() == self.window
        # Every accepted triple in this upgrade-only subset is a valid recipe.
        prop = struct.unpack('>hh', r.take(4))
        r.end()
        assert prop == (0, 0), prop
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

    def reject(self, stack, slot):
        source = self.slots.index(stack, 4)
        self.click(source)
        assert self.cursor == stack and self.slots[source] == EMPTY
        before = self.slots.copy()
        self.click(slot)
        assert self.slots == before and self.cursor == stack, ('accepted invalid item', stack, slot, self.slots)
        self.click(source)
        assert self.cursor == EMPTY and self.slots[source] == stack

    def close(self):
        start = len(self.bot.packets)
        self.bot.container_close(self.window)
        return inventory(self.bot, start, self.expected)


def smithing_events(bot):
    events = []
    for pid, body, *_ in bot.packets:
        if pid == 0x2D and body[:4] == struct.pack('>i', 1044):
            _, pos, data, global_event = struct.unpack('>iqiB', body)
            events.append((unpack_block_pos(pos), data, global_event))
    return events


def play(bot, rows, expected, crafts, report):
    placed = place_block(bot, 0, -60, 0, 'SMITHING_TABLE', 1, POS)
    assert placed == 20598, ('smithing block state', placed, bot.pos, bot.error)
    report['placed'] = placed
    bot.creative_slot(36, 0, 0)
    start = len(bot.packets)
    bot.command('gamemode survival')
    assert bot.wait_packet(lambda p: p[0] == 0x3E and not p[1][0] & 8, start=start), 'not in survival'
    initial = totals(expected)
    m = Menu(bot, 2, initial)
    assert m.slots[4:] == expected[9:45], ('fixture slots', m.slots[4:])
    report['properties'] = check_properties(bot, rows)
    print('PASS survival menu 21, 40 slots, property 0, 0x83 exact 1/12/1, two named damaged bases')
    template, ingot, sentry, gold, iron = expected[37:42]
    first, result = crafts[0]
    # ItemCombinerMenu routes rejected shift-clicks to the opposite player section.
    # `iron` (iron_sword) is still invalid on every slot: it is neither a trim template,
    # nor trimmable armour, nor a trim material.
    for item, slot in ((iron, 0), (iron, 1), (iron, 2)):
        m.reject(item, slot)
    # The sentry armour-trim template and the gold ingot (a trim material) ARE legal smithing
    # ingredients now: the template belongs in slot 0, the material in slot 2. The server must
    # accept each on its own slot and still refuse the mismatched slot.
    for item, good_slot, bad_slot in ((sentry, 0, 1), (gold, 2, 0)):
        # Pick the ingredient up from the player inventory (slots 4..39).
        src_slot = m.slots.index(item, 4)
        m.click(src_slot).expect(cursor=item)
        assert m.slots[src_slot] == EMPTY, (item, m.slots)
        # The mismatched table slot must refuse it: nothing moves, the cursor keeps the item.
        before = m.slots.copy()
        m.click(bad_slot).expect(cursor=item)
        assert m.slots == before, ('accepted wrong slot', item, bad_slot, m.slots)
        # The matching slot accepts it.
        table_slot = {0: 'template', 2: 'addition'}[good_slot]
        m.click(good_slot).expect(**{table_slot: item})
        assert m.slots[good_slot] == item, ('trim ingredient refused', item, good_slot, m.slots)
        # Take it back out so the upgrade flow below starts from an empty table.
        m.click(good_slot).expect(cursor=item)
        m.click(src_slot).expect()
        assert m.slots[src_slot] == item and m.slots[good_slot] == EMPTY, (item, m.slots)
    m.click(m.slots.index(first), mode=1).expect(base=first)
    m.click(m.slots.index(ingot), mode=1).expect(base=first, addition=ingot)
    m.click(3, mode=1).expect(base=first, addition=ingot)
    m.click(2, mode=1).expect(base=first)
    m.click(m.slots.index(template), mode=1).expect(template, first)
    m.click(3).expect(template, first)
    m.click(m.slots.index(ingot), mode=1).expect(template, first, ingot, result)
    m.click(1, mode=1).expect(template, addition=ingot)
    m.click(m.slots.index(first), mode=1).expect(template, first, ingot, result)
    m.close()  # An untaken preview is not a fourth item to refund.
    bot.container_close(m.window)
    m = Menu(bot, 3, initial)
    m.click(3, mode=1).expect()
    assert not smithing_events(bot), 'spurious craft event on invalid inputs or close'
    report['invalid_and_refund'] = True
    print('PASS invalid template/base/material, read-only result, preview invalidation and close twice')
    m.click(m.slots.index(template), mode=1).expect(template)
    m.click(m.slots.index(ingot), mode=1).expect(template, addition=ingot)
    report['crafted'] = []
    for index, (base, output) in enumerate(crafts):
        src = m.slots.index(base, 4)
        m.click(src, mode=1).expect(template, base, ingot, output)
        assert m.slots[src] == EMPTY
        old_state = m.state
        mode = (1, 0, 2)[index] if index < 3 else 1
        if mode == 2:
            destination = m.slots.index(EMPTY, 31)
        elif mode == 1:
            destination = max(i for i in range(4, 40) if m.slots[i] == EMPTY)
        # Commit changes to the oracle only for an actual result take.
        m.expected -= totals([template._replace(count=1), base, ingot._replace(count=1)])
        m.expected += totals([output])
        template = template._replace(count=template.count - 1)
        ingot = ingot._replace(count=ingot.count - 1)
        m.click(3, mode=mode, button=destination - 31 if mode == 2 else 0)
        m.expect(template, addition=ingot, cursor=output if mode == 0 else EMPTY)
        assert m.state != old_state, ('result did not advance state', old_state)
        if mode == 0:
            m.click(src).expect(template, addition=ingot)
            destination = src
        assert m.slots[destination] == output, (mode, destination, m.slots)
        if index < 3:
            # Retry an already consumed result with its previous state; no second item or event.
            before = m.slots.copy()
            m.click(3, mode=1, state=old_state).expect(template, addition=ingot)
            assert m.slots == before
        report['crafted'].append(dict(base=base, output=output, mode=mode))
        print(f'PASS craft {index + 1}: {base} -> {output}, mode={mode}')
    assert (template.count, ingot.count) == (1, 2)
    m.click(m.slots.index(gold, 4)).expect(template, addition=ingot, cursor=gold)
    slots = m.close()
    events = smithing_events(bot)
    assert events == [(POS, 0, 0)] * len(crafts), ('1044 level events', events)
    report['events_1044'] = len(events)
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
    rows = upgrades(args.jar)
    region = find_region()
    assert region, 'missing world-20261209 fixture'
    base = ROOT / 'build/smithing-probe'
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
    ops.write_text(json.dumps([dict(uuid=PLAYER, name='ProbeA', level=4, bypassesPlayerLimit=False)]), 'utf8')
    path = world / 'playerdata' / f'{PLAYER}.dat'
    expected, crafts = fixture(rows, path)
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
                    expected = play(bot, rows, expected, crafts, report)
                else:
                    assert inventory(bot, 0, totals(expected)) == expected, 'reconnected player slot layout'
                    m = Menu(bot, 1, totals(expected))
                    assert m.slots[4:] == expected[9:45], m.slots
                    m.click(3, mode=1).expect()
                    assert m.close() == expected and not smithing_events(bot)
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
            print(f'PASS host {phase} exit=0, playerdata slots, counts, name and damage')
        report['pass'] = True
    except Exception as exc:
        report['failure'] = repr(exc)
        raise
    finally:
        (out / 'result.json').write_text(json.dumps(report, indent=2), encoding='utf8')
    print('PASS smithing PLAY 774: 12 vanilla transformations, 13 takes, survival restart and reconnect')


if __name__ == '__main__':
    main()
