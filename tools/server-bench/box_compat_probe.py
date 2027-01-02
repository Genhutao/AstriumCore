#!/usr/bin/env python3
"""Carry two filled shulkers across original protocol sessions with one UUID per world."""
import struct

from compat_sessions import run_scenario
from merchant_compat_probe import CLASSIC, Payload, Trader, boolean, field_name, require, saved_profile, vi

PLAYER = 'BoxTraveller'
RED, BLUE = 596, 593


def legacy_tag(data, kind=10, depth=0):
    """Read only the fixture's typed NBT, without coalescing duplicate fields."""
    require(depth <= 7, 'recursive inventory')
    if kind in (1, 2, 3):
        return data.unpack({1: '>b', 2: '>h', 3: '>i'}[kind])[0]
    if kind == 8:
        return field_name(data).decode('ascii')
    if kind == 9:
        child, count = data.unpack('>Bi')
        require(child == 10 and 0 < count <= 27, 'invalid list')
        return [legacy_tag(data, child, depth + 1) for _ in range(count)]
    require(kind == 10, 'unknown tag')
    result = {}
    while child := data.unpack('>B')[0]:
        key = field_name(data).decode('ascii')
        require(key not in result and len(result) < 8, f'duplicate or excessive tag {key}')
        result[key] = legacy_tag(data, child, depth + 1)
    return result


def expected_old(p, full):
    values = [
        dict(Slot=0, id='minecraft:diamond', Count=3),
        dict(Slot=2, id='minecraft:diamond_sword', Count=1,
             tag=dict(Enchantments=[dict(id='minecraft:sharpness', lvl=2)], Damage=17)),
        dict(Slot=3, id='minecraft:enchanted_book', Count=1,
             tag=dict(StoredEnchantments=[dict(id='minecraft:mending', lvl=1)])),
        dict(Slot=4, id='minecraft:splash_potion', Count=1, tag=dict(Potion='minecraft:healing')),
        dict(Slot=5, id='minecraft:crossbow', Count=1,
             tag=dict(ChargedProjectiles=[dict(id='minecraft:arrow', Count=1)], Charged=1, Damage=0)),
    ]
    if full:
        values.append(dict(Slot=26, id='minecraft:stone', Count=7))
    root = dict(Items=values)
    if p >= 757:
        root['id'] = 'minecraft:shulker_box'
    return dict(BlockEntityTag=root)


def expected_modern(full):
    entries = [None] * (27 if full else 6)
    entries[0] = 898, 3, {}
    entries[2] = 936, 1, {3: 17, 13: (33, 2)}
    entries[3] = 1244, 1, {41: (23, 1)}
    entries[4] = 1291, 1, {49: 24}
    entries[5] = 1339, 1, {47: (895, 1, {})}
    if full:
        entries[26] = 1, 7, {}
    return {73: entries}


class Traveller(Trader):
    def __init__(self, *args):
        self.slots, self.seen = [None] * 46, []
        super().__init__(*args)

    def component_stack(self, data, depth=0):
        require(depth <= 2, 'invalid box recursion')
        if depth and self.p >= 775:
            if depth == 1 and not boolean(data):
                return None
            item = self.codec.map['item'][data.varint()]
            count = data.varint()
        else:
            count = data.varint()
            if not count:
                return None
            item = self.codec.map['item'][data.varint()]
        added = data.varint()
        require(0 < count <= 99 and 0 <= added <= 5 and data.varint() == 0, 'invalid patch')
        result = {}
        for _ in range(added):
            kind = self.codec.map['data_component_type'][data.varint()]
            require(kind not in result, 'duplicate component')
            if kind == 73:
                size = data.varint()
                require(not depth and size in (6, 27), f'bad dense length {size}')
                value = [self.component_stack(data, depth + 1) for _ in range(size)]
            elif kind == 3:
                value = data.varint()
            elif kind in (13, 41):
                require(data.varint() == 1, 'wrong enchantment count')
                value = self.codec.map['enchantment'][data.varint()], data.varint()
                if self.p < 770:
                    require(boolean(data), 'wrong tooltip visibility')
            elif kind == 47:
                require(data.varint() == 1, 'wrong number of charges')
                value = self.component_stack(data, depth + 1)
            elif kind == 49:
                require(boolean(data), 'missing healing potion')
                value = data.varint()
                require(not boolean(data) and data.varint() == 0 and
                        (self.p < 768 or not boolean(data)), 'wrong potion patch')
            else:
                raise AssertionError(f'unexpected component {kind}')
            result[kind] = value
        return item, count, result

    def read_item(self, data):
        start = data.offset
        if self.p < 766:
            if not boolean(data):
                return None
            item = self.codec.map['item'][data.varint()]
            count, kind = data.unpack('>bB')
            require(kind in (0, 10), 'invalid NBT')
            if kind and self.p < 764:
                require(field_name(data) == b'', 'named root')
            patch = legacy_tag(data) if kind else {}
            expected = expected_old(self.p, item == RED)
        else:
            value = self.component_stack(data)
            if value is None:
                return None
            item, count, patch = value
            expected = expected_modern(item == RED)
        if item in (RED, BLUE):
            require(count == 1 and patch == expected, f'{self.p} corrupt box {item}: {patch!r}')
            self.seen.append(item)
        return item, bytes(data.data[start:data.offset])

    def on_packet(self, name, data):
        p = self.p
        if name == 'CONTAINER_SET_CONTENT':
            require((data.varint() if p >= 768 else data.unpack('>B')[0]) == 0, 'foreign menu')
            self.state = data.varint() if p >= 756 else None
            require((data.varint() if p >= 756 else data.unpack('>h')[0]) == 46, 'invalid player inventory')
            self.slots = [self.read_item(data) for _ in range(46)]
            if p >= 756:
                self.cursor = self.read_item(data)
            self.contents += 1
        elif name == 'CONTAINER_SET_SLOT':
            menu = data.varint() if p >= 768 else data.unpack('>b')[0]
            state = data.varint() if p >= 756 else None
            slot = data.unpack('>h')[0]
            value = self.read_item(data)
            if (menu, slot) == (-1, -1):
                self.cursor = value
            elif menu == -2:
                require(0 <= slot <= 40, 'wrong raw slot')
                index = slot + 36 if slot < 9 else slot if slot <= 35 else 44 - slot if slot < 40 else 45
                self.slots[index] = value
            else:
                require(menu == 0 and 0 <= slot < 46, 'wrong inventory slot')
                self.state, self.slots[slot] = state, value
        elif name == 'SET_PLAYER_INVENTORY':
            slot = data.varint()
            require(0 <= slot <= 40, 'bad player slot')
            index = slot + 36 if slot < 9 else slot if slot <= 35 else 44 - slot if slot < 40 else 45
            self.slots[index] = self.read_item(data)
        elif name == 'SET_CURSOR_ITEM':
            self.cursor = self.read_item(data)
        else:
            return super().on_packet(name, data)
        data.finish()

    def matches(self, side):
        return self.cursor is None and {i: stack[0] for i, stack in enumerate(self.slots) if stack} == {
            36 + side: RED, 38 + side: BLUE}

    def check(self, side, *, create=False):
        action = 'seed' if create else 'check'
        self.command('boxprobe ' + action, f'BOX {action} red={side} blue={side+2} end')
        self.wait(lambda: self.matches(side), 'two exact boxes and no duplicate')

    def predicted(self, item):
        return item[1]

    def click(self, index, item, take):
        self.transaction += 1
        serial = self.transaction
        p = self.p
        if p in CLASSIC:
            # The echoed pre-click item is never the source of a creative grant.
            raw = struct.pack('>BhBHB', 0, index, 0, serial, 0) + (item[1] if take else b'\0')
        else:
            raw = b'\0' + (vi(self.state) if p >= 756 else b'') + struct.pack('>hBB', index, 0, 0)
            if p < 770:
                raw += b'\1' + struct.pack('>h', index)
                raw += (b'\0' + self.predicted(item)) if take else (self.predicted(item) + b'\0')
            else:
                # Omit optimistic hash predictions and require the server's real slot and cursor.
                raw += b'\0\0'
        self.send('CONTAINER_CLICK', raw)
        self.wait(lambda: self.slots[index] == (None if take else item) and
                  self.cursor == (item if take else None) and
                  (p not in CLASSIC or len(self.receipts) >= serial), f'box transaction {serial}')
        if p in CLASSIC:
            require(self.receipts[-1] == (0, serial, True), 'wrong container acknowledgement')

    def box_creative(self, stack):
        raw = stack[1]
        if self.p < 770:
            return raw
        data = Payload(raw)
        require(data.varint() == 1 and self.codec.map['item'][data.varint()] == stack[0]
                and data.varint() == 1 and data.varint() == 0
                and self.codec.map['data_component_type'][data.varint()] == 73, 'unexpected source patch')
        return raw[:data.offset] + vi(len(raw) - data.offset) + raw[data.offset:]

    def accept_box(self, index, target):
        stack = self.slots[index]
        self.send('SET_CREATIVE_MODE_SLOT', struct.pack('>h', target) + self.box_creative(stack))
        # A successful creative write is normally predicted locally. Ask the
        # Paper API to republish the real server inventory, without editing it.
        self.command('boxprobe sync', 'BOX sync end')
        self.wait(lambda: self.slots[target] == stack, f'creative write at {target}')
        self.send('SET_CREATIVE_MODE_SLOT', struct.pack('>h', index) + b'\0')
        self.command('boxprobe sync', 'BOX sync end')
        self.wait(lambda: self.slots[index] is None, f'creative clear at {index}')

    def reject_boxes(self, side):
        slot = 36 + side
        source = self.box_creative(self.slots[38 + side])
        cases = [source[:-1], source + b'\0', b'\0\1', b'\xff\xff\xff\xff\x0f']
        if self.p < 766:
            position = source.index(b'\x01\0\x04Slot') + 7
            second = source.index(b'\x01\0\x04Slot', position) + 7
            assert source[position] == 0 and source[second] == 2
            cases.extend((source[:position] + b'\x1b' + source[position + 1:],
                          source[:second] + b'\0' + source[second + 1:]))
        else:
            data = Payload(source)
            data.varint()
            box = data.varint()
            data.varint()
            data.varint()
            key = data.varint()
            def entry(value):
                return vi(len(value)) + value if self.p >= 770 else value
            def contents(value):
                return b'\1' + vi(box) + b'\1\0' + vi(key) + entry(value)
            nested = b'\1' + vi(box) + (b'\1' if self.p >= 775 else b'') + b'\0\0'
            cases.extend((b'\2' + source[1:], contents(b'\1' + nested), contents(vi(28) + b'\0' * 28),
                          b'\1' + vi(box) + b'\2\0' + (vi(key) + entry(b'\0')) * 2))
            if self.p >= 770:
                # Truncated, underreported and inflated component lengths.
                data.varint()
                value = source[data.offset:]
                cases.extend((source[:data.offset] + value[:-2],
                              contents(value[:-1]) + value[-1:],
                              source[:data.offset] + b'\0' + value))
        for i, invalid in enumerate(cases):
            before = self.contents
            self.send('SET_CREATIVE_MODE_SLOT', struct.pack('>h', slot) + invalid)
            self.wait(lambda: self.contents > before, f'creative correction {i}')
            require(self.matches(side), f'creative reject {i} changed a stack')
            self.check(side)
        return len(cases)

    def transfer(self, side, create, mode):
        self.send('MOVE_PLAYER_POS_ROT', struct.pack('>dddff?', *self.pose, True))
        if not create:
            self.wait(lambda: self.matches(side), 'restored inventory before any plugin call')
        self.check(side, create=create)
        rejected = self.reject_boxes(side) if mode == 'reject' else 0
        for index in (36, 38):
            if mode == 'creative':
                self.accept_box(index + side, index + 1 - side)
            else:
                item = self.slots[index + side]
                self.click(index + side, item, True)
                self.click(index + 1 - side, item, False)
        self.check(1 - side)
        return dict(release=self.profile.release, protocol=self.p, before=side, after=1 - side,
                    red=self.seen.count(RED), blue=self.seen.count(BLUE), receipts=[list(entry) for entry in self.receipts],
                    clicks=self.transaction, rejected=rejected, creative=4 if mode == 'creative' else 0,
                    chunks=len(self.chunks))


PDC = 'PublicBukkitValues'
MARKER = 'portable:marker'
KEY = {'components': {'minecraft:custom_name': {'text': 'Key'}}}
KEY_JSON = {'components': {'minecraft:custom_name': '"Key"'}}


class StatefulTraveller(Traveller):
    """Keep the item's PDC separate from the tile's PDC across identity changes."""
    def __init__(self, *args):
        self.submissions = {}
        super().__init__(*args)

    def predicted(self, item):
        return self.submissions[item[1]]

    def read_item(self, data):
        start = data.offset
        if self.p < 766:
            if not boolean(data):
                return None
            item = self.codec.map['item'][data.varint()]
            count, kind = data.unpack('>bB')
            require(kind in (0, 10), 'invalid legacy NBT')
            if kind and self.p < 764:
                require(field_name(data) == b'', 'unexpected legacy item name')
            patch = legacy_tag(data) if kind else {}
            if item == RED:
                tile = dict(Items=[dict(Slot=26, id='minecraft:diamond', Count=3)],
                            Lock='Key', PublicBukkitValues={MARKER: 71})
                if self.p >= 757:
                    tile['id'] = 'minecraft:shulker_box'
                require(patch == {PDC: {MARKER: 73}, 'display': {'Name': '{"text":"Vault"}'},
                                  'BlockEntityTag': tile}, f'bad legacy tile {patch}')
            creative = bytes(data.data[start:data.offset])
        else:
            count = data.varint()
            if not count:
                return None
            item = self.codec.map['item'][data.varint()]
            fields = data.varint()
            require(0 <= fields <= 5 and data.varint() == 0, 'invalid box metadata count')
            encoded = bytearray(data.data[start:data.offset])
            patch = {}
            for _ in range(fields):
                field = data.varint()
                key = self.codec.map['data_component_type'][field]
                offset = data.offset
                require(key not in patch, 'duplicate tile component')
                if key == 73:
                    require(data.varint() == 27, 'lost container length')
                    patch[key] = [self.component_stack(data, 1) for _ in range(27)]
                else:
                    require(key in (0, 6, 58, 76), f'unknown tile component {key}')
                    if key == 58 and self.p >= 773:
                        require(data.varint() == 24, 'invalid shulker tile type')
                    patch[key] = legacy_tag(data, data.unpack('>B')[0])
                value = bytes(data.data[offset:data.offset])
                if key == 6:
                    literal = patch[key]['text'].encode('ascii')
                    value = b'\x08' + struct.pack('>H', len(literal)) + literal
                elif key == 76 and self.p >= 770:
                    require(patch[key] == KEY, 'unexpected key predicate')
                    value = (b'\x0a\x0a\x00\x0acomponents\x08\x00\x15minecraft:custom_name'
                             b'\x00\x03Key\x00\x00')
                encoded.extend(vi(field))
                if self.p >= 770:
                    encoded.extend(vi(len(value)))
                encoded.extend(value)
            creative = bytes(encoded)
            if item == RED:
                values = {PDC: {MARKER: 71}}
                if self.p < 773:
                    values['id'] = 'minecraft:shulker_box'
                expected = {0: {PDC: {MARKER: 73}}, 6: {'text': 'Vault'}, 58: values,
                            73: [None] * 26 + [(898, 3, {})], 76: 'Key' if self.p < 768 else KEY_JSON if self.p < 770 else KEY}
                require(patch == expected, f'bad tile components {patch}')
        require(count == 1 if item == RED else 0 < count <= 99, 'unexpected stateful item count')
        raw = bytes(data.data[start:data.offset])
        if item == RED:
            self.seen.append(item)
            self.submissions[raw] = creative
        return item, raw

    def transfer(self, side, create, mode):
        self.send('MOVE_PLAYER_POS_ROT', struct.pack('>dddff?', *self.pose, True))
        if create:
            self.command('boxstate seed', 'BS seed OK')
        self.wait(lambda: self.slots[36] and self.slots[36][0] == RED, 'source before first inspection')
        self.command('boxstate check', 'BS check OK')
        box = self.slots[36]
        self.click(36, box, True)
        self.click(39, box, False)
        # Slot 36 has now been emptied by a real menu transaction. The API
        # check must read the newly imported stack, never the seeded object.
        self.send('SET_CREATIVE_MODE_SLOT', struct.pack('>h', 36) + self.submissions[box[1]])
        self.send('SET_CREATIVE_MODE_SLOT', struct.pack('>h', 39) + b'\0')
        self.command('boxstate check', 'BS check OK')
        return dict(release=self.profile.release, protocol=self.p, before=side, after=1 - side,
                    red=self.seen.count(RED), receipts=[list(entry) for entry in self.receipts],
                    clicks=self.transaction, rejected=0, creative=2, chunks=len(self.chunks))


def inspect_tile(root):
    items = saved_profile(root, PLAYER)['Inventory']
    by_slot = {it['Slot']: it for it in items}
    require(len(items) == 3 and set(by_slot) == {0, 1, 2}, f'bad tile save slots {by_slot}')
    box = by_slot[0]
    require(box['id'] == 'minecraft:red_shulker_box' and box['count'] == 1, 'lost red box')
    values = box['components']
    require(values['minecraft:custom_data'] == {PDC: {MARKER: 73}}
            and values['minecraft:block_entity_data'] == {'id': 'minecraft:shulker_box', PDC: {MARKER: 71}}
            and values['minecraft:custom_name'] == {'text': 'Vault'} and values['minecraft:lock'] == KEY
            and values['minecraft:container'] == [{'slot': 26, 'item': {'id': 'minecraft:diamond', 'count': 3}}],
            f'bad persisted tile {values}')
    return values


def inspect_saved(root, side, mode):
    if mode == 'state':
        return inspect_tile(root)
    items = saved_profile(root, PLAYER)['Inventory']
    require(len(items) == 2, f'wrong saved count {items!r}')
    by_slot = {it['Slot']: it for it in items}
    for expected, slot, full in (('red', side, True), ('blue', side + 2, False)):
        box = by_slot[slot]
        require(box['id'] == f'minecraft:{expected}_shulker_box' and box['count'] == 1, 'wrong saved box')
        rows = box['components']['minecraft:container']
        positions = [0, 2, 3, 4, 5, 26] if full else [0, 2, 3, 4, 5]
        require([row['slot'] for row in rows] == positions, f'wrong sparse slots {rows}')
        children = {row['slot']: row['item'] for row in rows}
        for index, material, count in ((0, 'diamond', 3), (2, 'diamond_sword', 1), (3, 'enchanted_book', 1),
                                       (4, 'splash_potion', 1), (5, 'crossbow', 1), (26, 'stone', 7)):
            if index == 26 and not full:
                continue
            item = children[index]
            require(item['id'] == 'minecraft:' + material and item.get('count', 1) == count, 'wrong saved contents')
        sword = children[2]['components']
        require(sword['minecraft:damage'] == 17 and sword['minecraft:enchantments'] == {'minecraft:sharpness': 2},
                'wrong saved sword')
        require(children[3]['components']['minecraft:stored_enchantments'] == {'minecraft:mending': 1} and
                children[4]['components']['minecraft:potion_contents'] == {'potion': 'minecraft:healing'} and
                [s['id'] for s in children[5]['components']['minecraft:charged_projectiles']] == ['minecraft:arrow'],
                'missing nested components')
    return items


class BoxScenario:
    schema = 'astrium.compat-box.v1'
    player = PLAYER
    modes = ('survival', 'creative', 'reject', 'state')

    def __init__(self, mode):
        self.mode = mode
        self.gamemode = 'survival' if mode == 'survival' else 'creative'
        self.malformed = mode == 'reject'
        self.box_literals = mode == 'state'
        self.plugin = (('shulker-state-plugin', 'ShulkerStateProbe') if self.box_literals
                       else ('box-compat-plugin', 'BoxCompatProbe'))
        self.client = StatefulTraveller if self.box_literals else Traveller

    def exercise(self, client, index):
        return client.transfer(index % 2, index == 0, self.mode)

    def saved(self, root, index):
        return inspect_saved(root, 1 - index % 2, self.mode)

    def verify(self, row, index):
        p, release = row['protocol'], row['release']
        clicks = {'state': 2, 'creative': 0}.get(self.mode, 4)
        require(row['before'] == index % 2 and row['after'] == 1 - index % 2 and
                row['clicks'] == clicks and row.get('creative', 0) == 4 - clicks and
                row.get('rejected', 0) == ((6 if p < 766 else 8 if p < 770 else 11) if self.malformed else 0)
                and (row['red'] >= 3 and row['blue'] >= 3 if not self.box_literals else row['red'] >= 3) and
                row['receipts'] == ([[0, i, True] for i in range(1, clicks + 1)] if p in CLASSIC else []),
                f'bad session for {release}')


def main():
    run_scenario(BoxScenario, __doc__)


if __name__ == '__main__':
    main()
