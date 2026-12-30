"""Shared chest scenarios for the native 26.3 and 26.4 creative preview.

Slot 63 in the sparse expectations represents the (uncommitted) mouse cursor.
The actor names and packet histories are fixed independently from the host.
"""
from contextlib import contextmanager
import struct

from play393 import MAX_NBT_TAGS
from release_chunks import bounded, require
from release_containers import read_open
from release_gameplay import read_stack
from release_wire import offline_id
from run_preview_build import ALICE, BOB, MENU, INITIAL, BuildRoom, BuildWire, Builder, read_store
from test_native_protocol_gate import varint
from viaproxy import Payload

OPEN, CLICK, CLOSE = 0x3d, 0x12, 0x13
A, B, REJOIN = '00-' + ALICE, '01-' + BOB, '02-' + BOB
CASES = {'deposit': {A: 777, B: 778, REJOIN: 777},
         'collect': {A: 778, B: 777}, 'recovered': {A: 777, B: 778}}
STONE, STACK, HALF, REST = (1, 64), (2, 31), (2, 16), (2, 15)
VACANT = [None] * 9
SAVED = [None] * 8 + [STACK]


def menu(payload, protocol):
    data = payload if isinstance(payload, Payload) else Payload(payload)
    number = data.varint() if protocol >= 768 else data.read(1)[0]
    state = bounded(data, 32767, 'shared chest state')
    require(0 < number <= 100 and data.varint() == 63, 'wrong shared chest size or id')
    budget = [MAX_NBT_TAGS]
    slots = {}
    for slot in range(64):
        start = data.offset
        item = read_stack(data, protocol, budget)
        if item:
            require(item[0] <= 7, 'unexpected shared material')
            slots[slot] = item
        # read_stack also accepts metadata produced by protocol translators.
        # These rooms are native only and promise ordinary, unmodified items.
        require(data.offset - start == (4 if item else 1), 'noncanonical shared stack')
    data.finish()
    return number, state, slots


def predicted(item, protocol):
    if not item:
        return b'\0'
    kind, count = item
    if protocol >= 770:  # HashedStack with an empty patch
        return bytes((1, kind, count, 0, 0))
    if protocol >= 766:
        return bytes((count, kind, 0, 0))
    return bytes((1, kind, count, 0))


def click(protocol, state, slot, mode, button=0, *, cursor=None, changed=None, window=1):
    updates = changed or {}
    body = varint(window) + varint(state) + struct.pack('>hB', slot, button) + varint(mode) + varint(len(updates))
    for index, stack in updates.items():
        body += struct.pack('>h', index) + predicted(stack, protocol)
    return body + predicted(cursor, protocol)


# Full, authoritative replies in order. Empty cells must be empty on the wire.
MENUS = {
    'deposit': {
        A: [{54: STACK}, {0: STACK}, {}, {26: STACK}],
        B: [{54: STONE}, {0: STACK, 54: STONE}, {0: STACK, 54: STONE}, {0: STACK, 54: STONE},
            {54: STONE, 63: STACK}],
        REJOIN: [{0: STACK, 54: STONE}, {54: STONE, 62: STACK}, {26: STACK, 54: STONE}],
    },
    'collect': {
        A: [{26: STACK}, {26: REST}, {62: REST}, {0: HALF, 62: REST}, {62: STACK}],
        B: [{26: STACK, 54: STONE}, {26: REST, 54: STONE, 63: HALF}, {26: REST, 27: HALF, 54: STONE},
            {27: HALF, 54: STONE}, {0: HALF, 54: STONE}, {54: STONE}],
    },
    'recovered': {
        A: [{62: STACK}, {0: STACK}, {}],
        B: [{54: STONE}, {0: STACK, 54: STONE}, {54: STONE, 62: STACK}],
    },
}


def clicks(name, case, protocol):
    def make(*args, **kwargs):
        return click(protocol, *args, **kwargs)

    if name == 'deposit':
        return {
            A: [make(1, 0, 2, changed={0: STACK, 54: None})],
            B: [make(1, 0, 1),  # obsolete state
                make(3, 0, 2, 1, changed={0: (7, 63)}),  # impossible client prediction
                make(4, 0, 0, cursor=STACK, changed={0: None})],
            REJOIN: [make(1, 0, 1, changed={0: None, 62: STACK}), make(2, 26, 2, 8)],
        }[case]
    if name == 'collect':
        return {
            A: [make(2, 26, 1), make(4, 0, 1, changed={0: None, 62: STACK})],
            B: [make(1, 26, 0, 1, cursor=HALF, changed={26: REST}),
                make(2, 27, 0, changed={27: HALF}), make(4, 27, 1)],
        }[case]
    return [make(1, 62, 1)] if case == A else [make(2, 0, 1)]


class ChestWire(BuildWire):
    def __init__(self, *args):
        super().__init__(*args)
        self.chest = []

    def apply(self, kind, payload, raw):
        if kind == MENU and payload[:1] != b'\0':
            require(not self.inside_batch, 'chest contents interleaved with terrain')
            self.chest.append(menu(payload, self.protocol))
        else:
            super().apply(kind, payload, raw)


class Visitor(Builder):
    def open(self, name):
        self.send_command('chest')
        payload, _ = self.wire.expect(OPEN, play=True)
        require(read_open(Payload(payload), self.wire.protocol) == 1, 'wrong chest window')
        self.expected = MENUS[name][self.wire.session]
        self.clicks = iter(clicks(name, self.wire.session, self.wire.protocol))
        self.state = 0
        self.receive()

    def receive(self):
        self.state += 1
        self.wire.await_state(lambda: len(self.wire.chest) >= self.state, f'expected chest state {self.state}')
        actual = self.wire.chest[self.state - 1]
        expected = 1, self.state, self.expected[self.state - 1]
        require(actual == expected, f'{self.name}: expected chest {expected}, got {actual}')

    def act(self):
        self.wire.send(bytes((CLICK,)) + next(self.clicks))
        self.receive()

    def close(self, expected_bar):
        require(self.state == len(self.expected) and next(self.clicks, None) is None, 'incomplete chest sequence')
        current = self.wire.number
        self.wire.send(bytes((CLOSE, 1)))
        self.wire.await_state(lambda: self.wire.number > current, 'inventory correction on chest close')
        self.hotbar(expected_bar)


class ChestRoom(BuildRoom):
    wire_type = ChestWire
    peer_type = Visitor

    @contextmanager
    def connect(self, *args, **kwargs):
        with super().connect(*args, **kwargs) as client:
            yield client
        require(len(client.wire.chest) == len(client.expected), 'missing or extra chest frame')


def deposit(room):
    with room.connect(ALICE) as a:
        a.hotbar(INITIAL)
        a.change(0, *STACK)
        a.open('deposit')
        with room.connect(BOB) as b:
            room.count(2)
            b.open('deposit')
            a.act()
            b.receive()
            b.act()
            b.act()
            b.act()
            b.reset_connection()  # held locally, no item has left its source
        a.wire.roster(True, [])
        room.count(1)
        with room.connect(BOB) as again:
            again.open('deposit')
            again.act()
            a.receive()
            again.act()
            a.receive()
            again.close(INITIAL)
        a.close(VACANT)


def collect(room):
    with room.connect(ALICE) as a, room.connect(BOB) as b:
        room.count(2)
        a.hotbar(VACANT)
        b.hotbar(INITIAL)
        a.open('collect')
        b.open('collect')
        b.act()
        a.quiet('uncommitted cursor is private')
        b.act()
        a.receive()
        a.act()
        b.receive()
        b.act()
        a.receive()
        a.act()
        b.receive()
        a.close(SAVED)
        b.close(INITIAL)


def recovered(room):
    with room.connect(ALICE) as a, room.connect(BOB) as b:
        room.count(2)
        a.hotbar(SAVED)
        b.hotbar(INITIAL)
        a.open('recovered')
        b.open('recovered')
        a.act()
        b.receive()
        b.act()
        a.receive()
        a.close(VACANT)
        b.close(INITIAL[:8] + [STACK])
        b.change(8, 0, 0)
        a.change(0, *STONE)


def check_persistence(root, rounds, fingerprint):
    previous = (root / 'empty/after.dat').read_bytes()
    initial = previous
    for name in CASES:
        if name not in rounds:
            break
        current = root / name
        require((current / 'before.dat').read_bytes() == previous, f'{name} changed data before login')
        expected = {} if name == 'recovered' else {offline_id(ALICE): VACANT if name == 'deposit' else SAVED}
        for suffix in ('online.dat', 'after.dat'):
            key, blocks, bars, box = read_store(current / suffix, chest=True)
            wanted = [None] * 26 + [STACK if name == 'deposit' else None]
            require(key == fingerprint and not blocks and bars == expected and box == wanted,
                    f'{name} wrong shared contents or inventory')
        previous = (current / 'after.dat').read_bytes()
        if name == 'recovered':
            require(previous == initial, 'clearing the chest did not restore the original store bytes')


ACTIONS = {'deposit': deposit, 'collect': collect, 'recovered': recovered}
