#!/usr/bin/env python3
"""Carry a powered beacon through a chain of real classic and tall-world sessions."""
import struct
import time

from compat_sessions import run_scenario
from functional_probe import unpack_block_pos
from merchant_compat_probe import CLASSIC, DIAMOND, Trader, read_chunk, require, saved_profile, vi
from release_gameplay import place_stone
from worldgen_probe import nbt_decode

# All four layers cross both chunk axes. The same location is safe in both world layouts.
POS = (0, 150, 0)
SPOT = (.5, 150., 2.5)
NAMES = {None: '-', 0: 'speed', 2: 'haste', 4: 'strength', 9: 'regeneration'}
POWERS = ((0, 0), (2, None), (4, 9))
TOKEN = (1, DIAMOND, {})


def previous(index):
    return POWERS[(index - 1) % len(POWERS)] if index else (None, None)


def properties(pair, protocol):
    empty = -1 if protocol < 764 else 0
    return [4, *(empty if item is None else item + 1 for item in pair)]


def expected_tile(pair, protocol):
    if protocol < 764:
        return dict(Levels=4, Primary=properties(pair, protocol)[1], Secondary=properties(pair, protocol)[2])
    return dict(Levels=4, **{key: 'minecraft:' + NAMES[power] for key, power in
                            zip(('primary_effect', 'secondary_effect'), pair) if power is not None})


class BeaconTraveller(Trader):
    def __init__(self, *args):
        self.initial, self.live, self.props = [], [], {}
        self.transfers = []
        super().__init__(*args)

    def tile(self, pos, kind, raw, *, initial):
        if pos is not None and pos != POS:
            return
        p = self.p
        if p >= 764:
            tile, size = nbt_decode(raw, network=True)
            require(size == len(raw), 'trailing public tag data')
        else:
            require(raw[:3] == b'\x0a\0\0' and raw[-1] == 0, 'missing named compound')
            tile, size = nbt_decode(raw[:1] + raw[3:], network=True)
            require(size + 2 == len(raw), 'trailing named tile data')
        if pos is None:
            if tuple(tile.get(axis) for axis in 'xyz') != POS:
                return
        elif p < 757:
            require(kind == 3, f'wrong beacon action {kind}')
        else:
            require(self.codec.map['block_entity_type'][kind] == 15, f'wrong beacon id {kind}')
        if pos is None or p in CLASSIC:
            require(tile.pop('id') == 'minecraft:beacon' and tuple(tile.pop(axis) for axis in 'xyz') == POS,
                    f'wrong embedded identity {tile}')
        allowed = {'Levels', 'Primary', 'Secondary'} if p < 764 else {'Levels', 'primary_effect', 'secondary_effect'}
        require('Levels' in tile and tile.keys() <= allowed and 0 <= tile['Levels'] <= 4, f'private tile data {tile}')
        if p < 764:
            require(set(tile) == allowed and all(isinstance(x, int) for x in tile.values()),
                    f'incomplete legacy effects {tile}')
        (self.initial if initial else self.live).append(tile)

    def on_packet(self, name, data):
        p = self.p
        if name in ('LEVEL_CHUNK', 'LEVEL_CHUNK_WITH_LIGHT'):
            chunk = read_chunk(data, p, on_tile=lambda *args: self.tile(*args, initial=True))
            self.chunks.add((chunk['x'], chunk['z']))
            if p >= 764:
                self.batch += 1
        elif name == 'BLOCK_ENTITY_DATA':
            pos = unpack_block_pos(data.unpack('>Q')[0])
            kind = data.varint() if p >= 757 else data.unpack('>B')[0]
            self.tile(pos, kind, bytes(data.data[data.offset:]), initial=False)
        elif name == 'OPEN_SCREEN':
            self.window = data.varint()
            require(0 < self.window < 128 and self.codec.map['menu'][data.varint()] == 9, 'wrong beacon menu')
            require(b'container.beacon' in bytes(data.data[data.offset:]), 'wrong title')
            self.props.clear()
        elif name == 'CONTAINER_SET_DATA':
            window = data.varint() if p >= 768 else data.unpack('>B')[0]
            key, value = data.unpack('>hh')
            data.finish()
            require(window == self.window and key in (0, 1, 2), f'property for wrong menu {window} {key}')
            self.props[key] = value
        elif name == 'CONTAINER_SET_CONTENT' and data.data[data.offset] != 0:
            window = data.varint() if p >= 768 else data.unpack('>B')[0]
            require(window == self.window, 'payment on another menu')
            self.state = data.varint() if p >= 756 else None
            require((data.varint() if p >= 756 else data.unpack('>h')[0]) == 37, 'wrong menu size')
            self.slots = []
            for i in range(37):
                start = data.offset
                self.slots.append(self.codec.stack(data))
                if i == 28:
                    self.held = bytes(data.data[start:data.offset])
            if p >= 756:
                self.cursor = self.codec.stack(data)
            data.finish()
            require(self.cursor is None, 'unexpected carried payment')
            self.contents += 1
        else:
            super().on_packet(name, data)

    def inspect(self, action='state', **expected):
        reply = self.command('beam ' + action, 'BM ')
        row = dict(token.split('=', 1) for token in reply.split('BM ', 1)[1].split(' end', 1)[0].split())
        expected['errors'] = '-'
        require(all(row.get(k) == str(value) for k, value in expected.items()), f'{action}: {expected}, got {row}')
        return row

    def build(self):
        self.wait(lambda: {(x, z) for x in (-1, 0) for z in (-1, 0)} <= self.chunks, 'all pyramid chunks')
        for d in range(1, 5):
            y = POS[1] - d
            self.command(f'fill {-d} {y} {-d} {d} {y} {d} minecraft:iron_block', 'Successfully filled')
        self.command('setblock 0 149 2 minecraft:stone', 'Changed the block')
        self.command('setblock 0 150 0 minecraft:beacon', 'Changed the block')
        self.command('tp ' + self.user + ' ' + ' '.join(map(str, SPOT)))
        self.wait(lambda: tuple(self.pose[:3]) == SPOT, 'stand near beacon')

    def update(self, packet, payload, pair, token, *, receipt=False):
        before = self.contents
        self.props.clear()
        self.send(packet, payload)
        self.wait(lambda: self.contents > before and len(self.props) == 3 and
                  (not receipt or self.receipts), f'{packet} contents and properties')
        actual = [self.props[i] for i in range(3)]
        require(actual == properties(pair, self.p), f'wrong power properties {actual} for {pair}')
        inventory = {i: stack for i, stack in enumerate(self.slots) if stack}
        require(inventory == ({} if token is None else {token: TOKEN}), f'wrong payment {inventory}')
        self.transfers.append(actual)

    def pay(self, pair):
        window, p = self.window, self.p
        if p in CLASSIC:
            body = struct.pack('>BhBHB', window, 28, 0, 1, 1) + self.held
        else:
            state = vi(self.state) if p >= 756 else b''
            changes = b'\0' if p >= 770 else struct.pack('>BhBh', 2, 28, 0, 0) + self.held
            body = vi(window) + state + struct.pack('>hBB', 28, 0, 1) + changes + b'\0'
        self.update('CONTAINER_CLICK', body, pair, 0, receipt=p in CLASSIC)
        require(self.receipts == ([(window, 1, True)] if p in CLASSIC else []), 'wrong payment receipt')

    def select(self, requested, actual, token):
        def encode(effect):
            if self.p < 759:
                return vi(0xffffffff if effect is None else effect + 1)
            return b'\0' if effect is None else b'\1' + vi(effect + (self.p < 764))
        self.update('SET_BEACON', b''.join(map(encode, requested)), actual, token)

    def exercise(self, index):
        before, after = previous(index), POWERS[index % len(POWERS)]
        wanted = expected_tile(before, self.p)
        if index == 0:
            require(not self.initial, 'fresh world already has the test beacon')
            self.build()
        else:
            self.wait(lambda: self.initial, 'restored beacon in initial chunk')
            require(self.initial == [wanted] and tuple(self.pose[:3]) == SPOT,
                    f'wrong initial tile/position {self.initial}/{self.pose}')
        self.send('MOVE_PLAYER_POS_ROT', struct.pack('>dddff?', *SPOT, 180., 20., True))
        row = self.inspect(f'setup {self.user} 0 150 0', gems=0, pay='-')
        limit = time.monotonic() + 10
        while row['tier'] != '4':
            require(time.monotonic() < limit, f'beacon not powered {row}')
            time.sleep(.08)
            row = self.inspect()
        base = {key: int(row[key]) for key in ('opens', 'clicks', 'closes', 'selections')}
        self.inspect('arm DIAMOND 1', hand='DIAMOND:1', gems=1)
        self.update('USE_ITEM_ON', place_stone(self.p, (0,151,0)), before, 28)
        self.pay(before)
        self.inspect('mode cancel', clicks=base['clicks']+1, pay='DIAMOND:1', gems=0)
        pair = ','.join(NAMES[effect] for effect in after)
        self.select(after, before, 0)
        self.inspect('mode normal', pay='DIAMOND:1', selections=base['selections']+1, last=pair)
        mark = len(self.live)
        self.select(after, after, None)
        wanted = expected_tile(after, self.p)
        self.wait(lambda: wanted in self.live[mark:], 'live public beacon update')
        self.inspect(pay='-', gems=0, selections=base['selections']+2, view=pair, last=pair)
        self.send('CONTAINER_CLOSE', vi(self.window))
        final = self.inspect(view='-', pay='-', gems=0, opens=base['opens']+1,
                             closes=base['closes']+1, p=NAMES[after[0]])
        return dict(protocol=self.p, release=self.profile.release, window=self.window,
                    receipts=list(map(list, self.receipts)),
                    initial=self.initial, live=self.live, properties=self.transfers, plugin=final,
                    chunks=len(self.chunks), selections=self.counts['CONTAINER_SET_DATA'])


class BeaconScenario:
    schema = 'astrium.compat-beacon.v1'
    player = 'BeaconTravel'
    modes = ('beacon',)
    malformed = box_literals = False
    gamemode = 'survival'
    plugin = ('beacon-menu-plugin', 'BeaconMenuProbe')
    client = BeaconTraveller

    def __init__(self, mode):
        require(mode == 'beacon', 'wrong mode')

    def exercise(self, client, index):
        return client.exercise(index)

    def saved(self, root, index):
        saved = saved_profile(root, self.player)
        require(not saved['Inventory'], 'paid diamond returned after logout')
        return dict(position=saved['Pos'], inventory=saved['Inventory'])

    def verify(self, row, index):
        p, before, after = row['protocol'], previous(index), POWERS[index % len(POWERS)]
        require(row['initial'] == ([expected_tile(before, p)] if index else []) and
                expected_tile(after, p) in row['live'] and row['saved'] == dict(position=list(SPOT), inventory=[])
                and row['properties'] == [properties(before, p)] * 3 + [properties(after, p)]
                and row['plugin']['errors'] == '-' and row['plugin']['last'] == ','.join(map(NAMES.get, after))
                and row['plugin']['p'] == NAMES[after[0]] and row['plugin']['pay'] == '-'
                and row['plugin']['gems'] == '0' and row['plugin']['view'] == '-'
                and row['receipts'] == ([[row['window'], 1, True]] if p in CLASSIC else [])
                and row['chunks'] >= 9 and row['selections'] >= 12, f'wrong beacon session {row}')


if __name__ == '__main__':
    run_scenario(BeaconScenario, __doc__)
