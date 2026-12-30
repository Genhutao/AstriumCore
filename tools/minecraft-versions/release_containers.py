"""Round-trip plain stone through real chest slots and player saves.

A dedicated non-operator places one plain chest per 27 accounts by speaking
the ordinary 774 protocol. Test accounts access it through ViaProxy. Older
clients use two left clicks and a cursor, newer ones use a number-key swap.
"""
import json
import re
import struct

from release_chunks import bounded, require
from play393 import MAX_NBT_TAGS
from release_gameplay import (creative_stone, packed_position, place_stone, read_hotbar,
                              read_menu, read_stack, registered_session, saved_hotbar, stone_count)
from release_wire import list_command, literal_component
from viaproxy import encode_varint

ROUNDS = ('deposit', 'withdraw', 'check')
CHESTS = ((10, 5, 8), (6, 5, 8), (8, 5, 10))
CHEST_ITEM_774 = 331  # native/gen/furnace_data.gen.cpp, minecraft:chest


def chest_click(protocol, menu, state, slot):
    require(0 < menu <= 127 and 0 <= slot < 27, 'invalid chest menu or slot')
    # The first hotbar key targets a single top slot, with an empty cursor.
    body = bytes((menu,))
    if protocol >= 756:
        require(state is not None and 0 <= state <= 32767, 'missing container state')
        body += encode_varint(state)
    body += struct.pack('>hB', slot, 0)
    if protocol < 755:
        # Through 1.16 the transaction ID precedes ClickType. A number-key
        # swap has an empty return stack regardless of the previous contents.
        return body + b'\0\1\2' + (b'\xff\xff' if protocol <= 401 else b'\0')
    # Report no client-predicted slot changes. We wait for the authoritative
    # container contents and compare the entire top inventory after the swap.
    return body + b'\2\0\0'


def pickup(protocol, menu, slot, count):
    require(protocol < 755 and 0 < menu <= 127 and (slot == 54 or 0 <= slot < 27),
            'invalid legacy pickup')
    # The clicked item is the stack present in that slot *before* a left click.
    # The second left click deposits that stack into an empty slot.
    stack = creative_stone(protocol, count)[2:] if count else (b'\xff\xff' if protocol <= 401 else b'\0')
    return struct.pack('>BhBHB', menu, slot, 0, 1 if count else 2, 0) + stack


def read_open(data, protocol):
    if protocol <= 404:
        menu = data.unpack('>B')[0]
        kind = data.string()
        require(kind in ('minecraft:container', 'minecraft:chest'), f'unexpected old menu {kind}')
        json.loads(data.string())
        require(data.unpack('>B') == (27,), 'expected 27 chest slots')
    else:
        menu = data.varint()
        require(data.varint() == 2, 'expected generic_9x3')
        if protocol < 765:
            json.loads(data.string())
        else:
            literal_component(data)
    data.finish()
    require(0 < menu <= 127, 'invalid chest menu id')
    return menu


def expected_contents(index, players, action, *, after):
    require(action in ROUNDS and 0 <= index < players <= 63, 'invalid chest test')
    first = index // 27 * 27
    def occupied(owner):
        # Deposits run in descending order, withdrawals in ascending order.
        if action == 'check' or owner >= players:
            return False
        if owner == index:
            return after == (action == 'deposit')
        return owner > index
    return [owner + 1 if occupied(owner) else 0 for owner in range(first, first + 27)]


class ChestSetup:
    def __init__(self, profile, players):
        require(profile.protocol == 774 and 1 <= players <= 63, 'expected native setup')
        self.profile = profile
        self.locations = CHESTS[:(players + 26) // 27]
        self.target = self.locations[0]
        self.sent = 0
        self.confirmed = 0
        self.awaiting_list = False

    def observe(self, kind, data, row):
        if kind == self.profile.cb['BLOCK_UPDATE'] and self.sent > self.confirmed:
            point = self.locations[self.confirmed]
            loc = bytes(data.read(8))
            state = bounded(data, 0x7fffffff, 'chest state')
            data.finish()
            if loc == packed_position(774, point):
                require(state != 0, 'fixture chest placement rejected')
                row.setdefault('fixtures', []).append([*point, state])
                self.confirmed += 1

    def step(self, wire, chunk, row, timestamp):
        if self.awaiting_list or self.sent != self.confirmed:
            return
        if not self.sent:
            require(row['join']['game_mode'] == 1 and chunk['sample_state'] == 0,
                    'need a clear creative fixture')
            body = struct.pack('>hB', 36, 1) + encode_varint(CHEST_ITEM_774) + b'\0\0'
            wire.send(self.profile.sb['SET_CREATIVE_MODE_SLOT'], body)
            row['action'] = 'setup'
        if self.sent < len(self.locations):
            point = self.locations[self.sent]
            self.sent += 1
            wire.send(self.profile.sb['USE_ITEM_ON'], place_stone(774, point)[:-1] +
                      encode_varint(self.sent))
        else:
            wire.send(*list_command(self.profile, timestamp))
            self.awaiting_list = True

    def backend(self, log, row, player):
        conn, summary = registered_session(log, row)
        n = len(self.locations)
        counters = re.search(r'place packets=(\d+) applied=(\d+) rejected=(\d+)', summary)
        require(counters and int(counters[1]) == n and counters[3] == '0' and
                row['fixtures'] == [[*p, 3787] for p in self.locations] and
                f'slot=36 (menu) count=1 itemId={CHEST_ITEM_774} -> applied' in log,
                'host did not place the test chests')
        # The chest transaction path in the first compatible host did not
        # increment the general block placement counter. Keep it visible
        # alongside the exact block updates, menu data and subsequent reload.
        return {'connection': int(conn), 'placed_chests': n, 'reported_applied': int(counters[2])}


class ChestGame:
    def __init__(self, profile, index, stage, players, *, reject_stale=False):
        require(stage in ROUNDS and 0 <= index < players <= 63, 'unknown chest test')
        self.profile, self.index, self.stage, self.players = profile, index, stage, players
        self.target = CHESTS[index // 27]
        self.slot = index % 27
        self.count = index + 1
        self.started = self.clicked = self.awaiting_list = False
        self.menu = self.state = None
        self.before = self.after = False
        self.legacy = profile.protocol < 755
        # 1.17 has no client state ID and already supports the new click
        # format. There is no stale version to send on this single protocol.
        self.reject_stale = reject_stale and stage != 'check' and profile.protocol != 755
        self.stale_sent = self.stale_confirmed = False
        self.taking = self.holding = False
        self.carried = self.cleared = False
        self.source, self.destination = ((54, self.slot) if stage == 'deposit' else (self.slot, 54))
        for key in ('CONTAINER_SET_CONTENT', 'OPEN_SCREEN'):
            require(key in profile.cb, f'missing clientbound {key} enum')
        for key in ('CONTAINER_CLICK', 'CONTAINER_CLOSE', 'SET_CREATIVE_MODE_SLOT', 'USE_ITEM_ON'):
            require(key in profile.sb, f'missing serverbound {key} enum')

    def observe(self, kind, data, row):
        cb, protocol = self.profile.cb, self.profile.protocol
        if kind == cb['OPEN_SCREEN']:
            require(self.started and self.menu is None, 'unexpected open screen')
            self.menu = row['menu_id'] = read_open(data, protocol)
        elif (self.legacy and kind == cb.get('CONTAINER_SET_SLOT') and self.menu is not None
              and not self.awaiting_list):
            window, slot = data.unpack('>bh')
            if window == -1 and slot == -1:
                count = stone_count(read_stack(data, protocol, [MAX_NBT_TAGS]))
                data.finish()
                row.setdefault('cursor_updates', []).append(count)
                if self.clicked:
                    require(count == 0, 'cursor not cleared after legacy deposit')
                    self.cleared = True
                elif self.taking:
                    require(count == self.count, 'wrong legacy cursor stack')
                    self.carried = True
                else:
                    require(count == 0, 'initial nonempty cursor')
        elif kind == cb['CONTAINER_SET_CONTENT'] and not self.started:
            count = row['hotbar_before'] = read_hotbar(data, protocol, allow_empty=True)
            expected = {'deposit': 64, 'withdraw': 0, 'check': self.count}[self.stage]
            require(count == expected, f'unexpected player stack {count} != {expected}')
        elif kind == cb['CONTAINER_SET_CONTENT'] and self.menu is not None and not self.awaiting_list:
            state, slots = read_menu(data, protocol, self.menu, 63)
            rejecting = self.stale_sent and not self.stale_confirmed
            key = ('rejected' if rejecting else 'after' if self.clicked else
                   'holding' if self.taking else 'before')
            top = row['top_' + key] = [stone_count(s) for s in slots[:27]]
            hotbar = row['menu_hotbar_' + key] = stone_count(slots[54])
            row['state_' + key] = state
            expected = expected_contents(self.index, self.players, self.stage, after=self.clicked)
            if key == 'holding':
                expected[self.slot] = 0
            require(top == expected, f'wrong chest {key} swap at slot {self.slot}: {top} != {expected}')
            cursor = self.count if key == 'holding' else 0
            require(hotbar + top[self.slot] + cursor == self.count, 'lost or duplicated a stone stack')
            if rejecting:
                require(top == row['top_before'] and hotbar == row['menu_hotbar_before'],
                        'the rejected click changed the inventory')
                if state is not None:
                    require(state != self.state, 'missing menu revision after a rejected click')
                self.stale_confirmed = True
                self.state = state
            elif self.clicked:
                if state is not None:
                    require(state != self.state, 'menu revision did not advance')
                self.after = True
            elif self.taking:
                self.holding = True
            else:
                self.state = state
                self.before = True
        elif kind == cb.get('CONTAINER_CLOSE') and self.menu is not None and not self.awaiting_list:
            raise ValueError('chest closed before the expected response')

    def step(self, wire, chunk, row, timestamp):
        if self.awaiting_list:
            return
        protocol, sb = self.profile.protocol, self.profile.sb
        if not self.started:
            if 'hotbar_before' not in row:
                return
            require(row['join']['game_mode'] == 1 and row['position'][:3] == [8.5, 5., 8.5],
                    'need the creative flat fixture')
            require(chunk['sample_state'] > 0, f'missing chest block at {self.target}')
            row.update(target=list(self.target), chest_slot=self.slot, block_before=chunk['sample_state'],
                       index=self.index, action=self.stage)
            if self.stage == 'deposit':
                wire.send(sb['SET_CREATIVE_MODE_SLOT'], creative_stone(protocol, self.count))
                row['hotbar_written'] = self.count
            # The clicked block itself is the chest, with the upper face hit.
            x, y, z = self.target
            wire.send(sb['USE_ITEM_ON'], place_stone(protocol, (x, y + 1, z)))
            self.started = True
        elif self.before and not self.clicked and self.stage != 'check':
            if self.reject_stale and not self.stale_confirmed:
                if not self.stale_sent:
                    # Old number keys are translated to revision -1 by
                    # ViaBackwards. On newer clients explicitly send the
                    # preceding revision. Neither action may shift an item.
                    stale = None if self.legacy else (self.state - 1) & 32767
                    wire.send(sb['CONTAINER_CLICK'], chest_click(protocol, self.menu, stale, self.slot))
                    row['stale_state'] = -1 if self.legacy else stale
                    self.stale_sent = True
                return
            if self.legacy:
                if not self.taking:
                    wire.send(sb['CONTAINER_CLICK'], pickup(protocol, self.menu, self.source, self.count))
                    self.taking = True
                    return
                if not self.holding or not self.carried:
                    return
                wire.send(sb['CONTAINER_CLICK'], pickup(protocol, self.menu, self.destination, 0))
            else:
                wire.send(sb['CONTAINER_CLICK'], chest_click(protocol, self.menu, self.state, self.slot))
            self.clicked = True
        elif (self.after and (not self.legacy or self.cleared)) or (self.before and self.stage == 'check'):
            wire.send(sb['CONTAINER_CLOSE'], bytes((self.menu,)))
            wire.send(*list_command(self.profile, timestamp))
            self.awaiting_list = True

    def backend(self, log, row, player):
        conn, summary = registered_session(log, row)
        local = log[log.index(f'[net] play conn={conn} player registry:'):]
        local = local[:local.index(f'[net] conn={conn} play stats:')]
        require(f'Container Close(0x12) windowId={self.menu}' in local, 'missing chest close')
        rejections = re.findall(r'container click rejected: window=(\d+) slot=(\d+) mode=(\d+) '
                                r'cursor_before=(\d+) state=(-?\d+)/(\d+) revision=(\d+)/(\d+)', local)
        require('container click NOT committed:' not in local and
                local.count('container click rejected:') == len(rejections) == int(self.reject_stale),
                'unexpected number of rejected clicks')
        if self.reject_stale:
            window, slot, mode, cursor, sent, live, revision, current = map(int, rejections[0])
            require(self.stale_confirmed and window == self.menu and slot == self.slot and mode == 2
                    and cursor == 0 and sent == row['stale_state'] and live != sent
                    and revision == current and (self.legacy or live == row['state_before']),
                    'click was not rejected solely for the expected stale state')
        committed = re.findall(r'container click committed: window=(\d+) slot=(\d+) mode=(\d+) '
                               r'changes=(\d+) cursor_after=(\d+)', local)
        expected = []
        if self.stage != 'check':
            if self.legacy:
                expected = [(str(self.menu), str(self.source), '0', '1', str(self.count)),
                            (str(self.menu), str(self.destination), '0', '1', '0')]
            else:
                expected = [(str(self.menu), str(self.slot), '2', '2', '0')]
        require(committed == expected, f'backend swap count or slot differs: {committed}')
        if self.stage == 'deposit':
            require(f'slot=36 (menu) count={self.count} itemId=1 -> applied' in local,
                    'missing initial creative update')
        saved = saved_hotbar(player, allow_empty=True)
        require(saved == (0 if self.stage == 'deposit' else self.count), 'wrong saved stone stack')
        result = {'connection': int(conn), 'saved_stone': saved, 'chest_clicks': len(committed)}
        if self.reject_stale:
            result['stale_rejected'] = True
        return result
