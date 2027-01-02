"""Validate authoritative workbench, chest and cross-protocol player state."""
import json
import struct

from release_chest_storage import REGION, read_origin, saved_chests
from release_chunks import bounded, require
from release_containers import CHESTS
from release_gameplay import packed_position, place_stone, read_menu, saved_inventory
from release_wire import list_command, literal_component
from run_native773 import STAR_NAME, STARS, plain_stack, predicted_stack
from run_play393_dual import sha256_file
from viaproxy import encode_varint

# Item IDs from each pinned stock registry. The crafting table follows the chest.
CHEST = {755: 245, 756: 245, 757: 245, 758: 245, 759: 256, 760: 256, 761: 263, 762: 275, 763: 277, 764: 277, 765: 298, 766: 299, 767: 299, 768: 311, 769: 313, 770: 319, 771: 319, 772: 319,
         773: 331, 774: 331, 775: 332, 776: 359, 777: 404, 778: 416}
CHEST_SIZE = 27


def saved_region(folder, players, readback):
    path = folder / REGION
    state = saved_chests(read_origin(path), players, 'withdraw' if readback else 'deposit', expected_item=STAR_NAME)
    return {'sha256': sha256_file(path), 'chests': state}


def saved_stations(path, owner, readback):
    inventory = saved_inventory(path)
    expected = {0: (b'minecraft:oak_planks', 4), 8: (b'minecraft:oak_planks', 64)}
    if readback:
        expected[1] = (STAR_NAME, owner + 1)
    items = {slot: (stack[b'id'], stack[b'count']) for slot, stack in inventory.items()}
    require(items == expected, f'wrong saved workbench or chest result: {items}')
    return sha256_file(path)


def chest_contents(protocol, owner, players, readback, after):
    require(0 <= owner < players <= (len(CHESTS) - 1) * CHEST_SIZE, 'missing a shared chest or workbench')
    base = owner // CHEST_SIZE * CHEST_SIZE
    first = owner + int(after)
    occupied = range(first, min(base + CHEST_SIZE, players)) if readback else range(base, first)
    return {index - base: (STARS[protocol], index + 1) for index in occupied}


def click(protocol, window, state, slot, button=0, mode=0, *, carried=None, changed=()):
    require(0 <= window <= 127 and (protocol == 755 or 0 <= state <= 32767), 'invalid click header')
    revision = b'' if protocol == 755 else encode_varint(state)
    body = bytes([window]) + revision + struct.pack('>hB', slot, button) + encode_varint(mode)
    body += encode_varint(len(changed))
    for index, stack in changed:
        body += struct.pack('>h', index) + predicted_stack(stack, protocol)
    return body + predicted_stack(carried, protocol)


class Stations:
    """An independent prediction for every occupied slot, including the shared chest."""

    def __init__(self, profile, readback, owner, players, items):
        self.profile, self.readback, self.owner, self.players = profile, readback, owner, players
        self.p = profile.protocol
        # Keep the historical table position for archives with one shared chest.
        self.table = CHESTS[(players + CHEST_SIZE - 1) // CHEST_SIZE]
        self.target, self.slot = CHESTS[owner // CHEST_SIZE], owner % CHEST_SIZE
        self.stage = 'login'
        self.waiting, self.awaiting_list = True, False
        self.sequence = 0
        self.menu = self.state = self.first_revision = None
        log, oak, _, _, _, pick = items
        self.star = (STARS[self.p], owner + 1)
        self.logs, self.planks, self.full = (log, 17), (oak, 4), (oak, 64)
        self.slots = {
            'login': {36: self.planks, 44: self.full} if readback else {36: (1, 64), 37: (pick, 1)},
            'table': {37: self.logs, 38: self.star},
            'preview': {0: self.planks, 1: self.logs, 38: self.star},
            'stale': {0: self.planks, 1: self.logs, 38: self.star},
            'batch': {38: self.star, 44: self.planks, 45: self.full},
            'cursor': {38: self.star, 45: self.full},
            'put': {37: self.planks, 38: self.star, 45: self.full},
        }
        for stage, after in (('open', False), ('swap', True)):
            chest = chest_contents(self.p, owner, players, readback, after)
            chest.update({54: self.planks, 62: self.full})
            if bool(readback) == after:
                chest[55] = self.star
            self.slots[stage] = chest

    def observe(self, kind, data, row):
        if self.awaiting_list:
            return
        cb, phase = self.profile.cb, self.stage
        if kind == cb['BLOCK_UPDATE'] and phase in ('place-table', 'place-chest'):
            location = self.table if phase == 'place-table' else self.target
            if data.read(8) != packed_position(self.p, location):
                return
            state = bounded(data, 0x7fffffff, 'block state')
            data.finish()
            require(self.waiting and state, f'{phase} block placement failed')
            row.setdefault('fixtures', []).append([*location, state])
            self.waiting = False
        elif kind == cb['OPEN_SCREEN']:
            require(phase in ('table', 'open') and self.menu is None and self.waiting, 'unexpected screen')
            self.menu = bounded(data, 127, 'menu ID')
            menu_type = data.varint()
            expect = (11 if self.p <= 764 else 13 if self.p == 778 else 12) if phase == 'table' else 2
            require(self.menu > 0 and menu_type == expect, f'wrong screen {phase} {menu_type}')
            key = 'container.crafting' if phase == 'table' else 'container.chest'
            if self.p >= 765:
                offset = data.offset
                title = literal_component(data)
                expected = b'\x0a\x08\x00\x09translate\0' + bytes([len(key)]) + key.encode('ascii') + b'\0'
                require(data.data[offset:data.offset] == expected, 'unexpected translated menu title')
            else:
                title = json.loads(data.string())
                require(title == {'translate': key}, 'unexpected JSON menu title')
            data.finish()
            row.setdefault('screens', []).append([self.menu, menu_type, title])
        elif kind == cb['CONTAINER_SET_CONTENT']:
            require(self.waiting, 'unsolicited menu update')
            if phase != 'login' and data.data[data.offset] == 0:
                read_menu(data, self.p, 0, 46)
                return
            require(phase == 'login' or self.menu is not None, 'content before opening')
            expected = self.slots[phase]
            size = 63 if phase in ('open', 'swap') else 46
            state, slots = read_menu(data, self.p, self.menu or 0, size,
                                     expected_carried=self.planks if phase == 'cursor' else None)
            actual = {i: stack for i, stack in enumerate(slots) if stack}
            require(actual == expected, f'{phase} expected {expected}, got {actual}')
            if phase == 'table':
                self.first_revision = state
            elif phase == 'stale' and self.p != 755:
                require(state != self.first_revision, 'stale click rewound the state')
            elif self.state is not None and phase not in ('open', 'login'):
                require(state != self.state, f'{phase} did not advance state')
            row.setdefault('revisions', []).append(['outside' if self.p == 755 and phase == 'stale' else phase, state])
            self.state, self.waiting = state, False

    def step(self, wire, chunk, row, timestamp):
        if self.waiting or self.awaiting_list:
            return
        phase, sb = self.stage, self.profile.sb
        self.waiting = True

        def create(slot, item, count):
            wire.send(sb['SET_CREATIVE_MODE_SLOT'], struct.pack('>h', slot) + plain_stack(item, count, self.p))

        def use(stage, pos, place=False):
            self.sequence += 1
            self.stage = stage
            x, y, z = pos
            body = place_stone(self.p, (x, y if place else y + 1, z))
            wire.send(sb['USE_ITEM_ON'], body[:-1] + encode_varint(self.sequence) if self.p >= 759 else body)

        def action(stage, slot, button=0, mode=0, *, carried=None, state=None, changed=()):
            self.stage = stage
            body = click(self.p, self.menu, self.state if state is None else state, slot, button, mode,
                         carried=carried, changed=changed)
            wire.send(sb['CONTAINER_CLICK'], body)

        def close():
            wire.send(sb['CONTAINER_CLOSE'], encode_varint(self.menu))
            self.menu = self.state = None

        first = not self.readback and self.slot == 0
        if phase == 'login':
            require(row['join']['game_mode'] == 1 and bool(chunk['sample_state']) != first,
                    'unexpected shared chest or game mode')
            if first and self.owner == 0:
                create(36, CHEST[self.p] + 1, 1)
                use('place-table', self.table, True)
                return
        if phase == 'place-table' or (phase == 'login' and first):
            create(36, CHEST[self.p], 1)
            use('place-chest', self.target, True)
        elif phase in ('login', 'place-chest'):
            if self.readback:
                use('open', self.target)
            else:
                create(36, *self.logs)
                create(37, *self.star)
                use('table', self.table)
        elif phase == 'table':
            action('preview', 37, mode=1)
        elif phase == 'preview':
            # 1.17 has no revision to forge. Request an invalid slot and
            # require the same authoritative result without using an input.
            action('stale', 99 if self.p == 755 else 0, mode=1, state=self.first_revision,
                   changed=[(99, None)] if self.p == 755 else ())
        elif phase == 'stale':
            action('batch', 0, mode=1)
        elif phase == 'batch':
            action('cursor', 44, carried=self.planks, changed=[(44, None)])
        elif phase == 'cursor':
            action('put', 37, changed=[(37, self.planks)])
        elif phase == 'put':
            close()
            use('open', self.target)
        elif phase == 'open':
            after = self.slots['swap']
            action('swap', self.slot, button=1, mode=2, changed=[(i, after.get(i)) for i in (self.slot, 55)])
        elif phase == 'swap':
            close()
            wire.send(*list_command(self.profile, timestamp))
            self.awaiting_list = True
        else:
            raise AssertionError(f'unknown station stage {phase}')
