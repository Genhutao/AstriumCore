"""Probe the pre-state-ID container protocols against live, mixed-version rooms."""
import re
import struct
import time

from play393 import MAX_NBT_TAGS
from preview_chest import click, menu
from release_chunks import require
from release_containers import read_open
from release_gameplay import read_stack
from run_legacy_build import raw_slot

OCCUPIED = 'Shared chest in use. Close other windows or try again later.'
# PINNED: Open Screen, Click, Close, Confirm Transaction, client reply, Set Slot.
OLD = {
    340: (0x13, 7, 8, 0x11, 5, 0x16),
    **dict.fromkeys((393, 401, 404), (0x14, 8, 9, 0x12, 6, 0x17)),
    **dict.fromkeys((477, 480, 485, 490, 498, 735, 736), (0x2e, 9, 10, 0x12, 7, 0x16)),
    **dict.fromkeys((573, 575, 578), (0x2f, 9, 10, 0x13, 7, 0x17)),
    **dict.fromkeys((751, 753, 754), (0x2d, 9, 10, 0x11, 7, 0x15)),
    755: (0x2e, 8, 9, None, None, 0x16),
}


def plain(protocol, stack):
    return raw_slot(protocol, 0, stack)[2:] if stack else (b'\xff\xff' if protocol <= 401 else b'\0')


def stack(data, protocol):
    start = data.offset
    item = read_stack(data, protocol, [MAX_NBT_TAGS], stone_variants=True)
    require((not item or item[0] <= 7) and data.data[start:data.offset] == plain(protocol, item),
            'not a plain legacy material')
    return item


def transaction(protocol, window, action, cell, mode, button, before, cursor, changed):
    if protocol < 755:
        return struct.pack('>BhBHB', window, cell, button, action, mode) + plain(protocol, before)
    # 1.17 sends the changed map and carried stack but has neither a
    # transaction number nor a state ID.
    packet = click(protocol, 0, cell, mode, button, cursor=cursor, changed=changed, window=window)
    return packet[:1] + packet[2:]


def expected_clicks(events):
    concurrent = sum(step[0] == 'open' for e in events for step in e.get('chest', ()))
    modes = [step[1] for e in events for step in e.get('compat', ()) if step[0] == 'click']
    return (2 * concurrent + modes.count(0), concurrent + modes.count(1), 3 * concurrent + modes.count(2),
            2 * concurrent + modes.count(1) + modes.count(2))


def stock_counts(protocol, events, lines):
    """Check the official decoded enum counts and the stock map reorderings on cache hits too."""
    pickups, shifts, swaps, limit = expected_clicks(events)
    matches = [line for line in lines if line.startswith('verified chest ')]
    if not pickups + shifts + swaps:
        require(not matches, 'unexpected shared container receipt')
        return {}
    receipt = re.fullmatch(rf'verified chest pickups={pickups} quickMoves={shifts} hotkeySwaps={swaps} '
                           rf'reorderedMaps=(\d+)', matches[0]) if len(matches) == 1 else None
    require(receipt, f'{protocol}: missing or wrong stock click types')
    changed = int(receipt.group(1))
    require(changed <= (limit if protocol >= 755 else 0), f'{protocol}: too many reordered click maps')
    return {'chest_clicks': pickups + shifts + swaps, 'reordered_click_maps': changed}


class Visitor:
    def __init__(self, actor):
        from legacy_chest import LAYOUT
        self.actor = actor
        self.protocol = actor.profile.protocol
        self.old = self.protocol in OLD
        self.window = int(bool(actor.chest))
        self.state = actor.chest[-1][1] if self.window else 0
        self.events = actor.compat
        layout = OLD[self.protocol] if self.old else (*LAYOUT[self.protocol], None, None, None)
        self.open_id, self.click_id, self.close_id, self.ack_id, self.reply_id, self.slot_id = layout

    def take(self, kind):
        wire = self.actor.wire
        original = getattr(wire, 'deadline', None)
        if original is not None:
            wire.deadline = min(original, time.monotonic() + 8)
        try:
            return self.actor.take(kind)
        finally:
            if original is not None:
                wire.deadline = original

    def open(self, top):
        self.window += 1
        self.action = 0
        self.actor.command('chest')
        require(read_open(self.take(self.open_id), self.protocol) == self.window, 'wrong handoff window')
        self.events.append(['open', self.window])
        self.refresh(top)

    def busy(self):
        self.actor.message('chest', OCCUPIED)
        self.events.append(['busy'])

    def cursor(self):
        data = self.take(self.slot_id)
        require(data.read(3) == b'\xff\xff\xff', 'expected cursor Set Slot')
        item = stack(data, self.protocol)
        data.finish()
        return item

    def refresh(self, top, *, held=None, source=None):
        data = self.take(self.actor.layout.menu)
        if self.old:
            require(data.unpack('>BH') == (self.window, 63), 'wrong Window Items header')
            observed = {i: item for i in range(63) if (item := stack(data, self.protocol))}
            data.finish()
            hand = self.cursor()
            if hand:
                observed[63] = hand
        else:
            self.state += 1
            w, state, observed = menu(data, self.protocol)
            require((w, state) == (self.window, self.state), 'wrong modern state in handoff')
        inventory = self.actor.items[9:36] + self.actor.items[:9]
        expected = top | {i + 27: item for i, item in enumerate(inventory) if item}
        if held:
            require(expected.pop(source) == held, 'held stack differs from original')
            expected[63] = held
        require(observed == expected, f'{self.protocol} expected {expected}, got {observed}')
        self.events.append(['menu', self.window, self.state, sorted(observed.items())])

    def send(self, cell, mode, button=0, *, before=None, predicted=None, carried=None, reject=False):
        if not reject:
            self.action += 1
        if self.old:
            packet = transaction(self.protocol, self.window, self.action, cell, mode, button,
                                 before, carried, predicted)
        else:
            packet = click(self.protocol, self.state, cell, mode, button, changed=predicted, window=self.window)
        self.actor.wire.send(self.click_id, packet)
        self.events.append(['click', mode, self.window, self.action, reject])
        if self.ack_id is not None:
            data = self.take(self.ack_id)
            require(data.unpack('>BHB') == (self.window, self.action, int(not reject)), 'wrong old transaction ack')
            data.finish()
            self.events.append(['ack', not reject])
            if reject:
                self.actor.wire.send(self.reply_id, struct.pack('>BHB', self.window, self.action, 1))
                self.events.append(['reply'])

    def close(self):
        self.actor.wire.send(self.close_id, bytes((self.window,)))
        self.actor.inventory(self.take(self.actor.layout.menu), None)
        if self.old:
            require(not self.cursor(), 'cursor persisted after close')
        self.events.append(['close', self.window])


def exercise(players, save):
    """An older writer passes a stack to another protocol and then gets it back."""
    require(len(players) >= 2, 'older windows need a second, competing participant')
    actors = list(map(Visitor, players))
    for index, owner in enumerate(actors):
        if not owner.old:
            continue
        key = 'handoff-' + str(index)
        peer = actors[(index + 1) % len(actors)]
        source, target = owner.actor.items, peer.actor.items
        item = source[0]
        require(item and not target[8], 'need a free hotbar slot')
        top = {0: item}
        owner.open({})
        peer.busy()
        clean = save(key, 'start', {})
        owner.send(54, 0, before=item, carried=item, predicted={54: None})
        owner.refresh({}, held=item, source=54)
        require(save(key, 'cursor', {}) == clean, 'selection left the source store')
        # Repeat the same transaction number. 1.17 instead has to reject
        # this now-inconsistent cursor prediction and changed-slot map.
        owner.send(54, 0, before=item, carried=item, predicted={54: None}, reject=True)
        owner.refresh({})
        require(save(key, 'rejected', {}) == clean, 'rejected transaction changed storage')
        owner.send(54, 1, before=item, predicted={54: None, 0: item})
        source[0] = None
        owner.refresh(top)
        deposited = save(key, 'deposit', top)
        owner.close()
        peer.open(top)
        owner.busy()
        peer.send(0, 2, 8, predicted={0: None, 62: item})
        target[8] = item
        peer.refresh({})
        save(key, 'withdraw', {})
        peer.send(0, 2, 8, predicted={0: item, 62: None})
        target[8] = None
        peer.refresh(top)
        require(save(key, 'returned', top) == deposited, 'return did not restore the same chest')
        peer.close()
        owner.open(top)
        owner.send(0, 0, before=item, carried=item, predicted={0: None})
        owner.refresh(top, held=item, source=0)
        owner.send(54, 0, predicted={54: item})
        source[0] = item
        owner.refresh({})
        owner.send(54, 0, before=item, carried=item, predicted={54: None})
        owner.refresh({}, held=item, source=54)
        owner.close()  # close without placing the selection
        require(save(key, 'restored', {}) == clean, 'close lost or duplicated an old stack')
