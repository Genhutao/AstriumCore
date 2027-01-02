#!/usr/bin/env python3
"""Run original 1.16–1.16.5 codecs on explicitly created, exclusively owned worlds."""
import argparse
import collections
import contextlib
import gzip
import json
import math
import os
from pathlib import Path
import shutil
import socket
import struct
import subprocess
import time
import zipfile
import zlib

from generate_native773 import DIGESTS, PATCHES, PER_VERSION
from protocol735 import RELEASES as EARLY
from protocol754 import RELEASES as CLASSIC
from release_chunks import MAX_NBT_TAGS, compound, read_chunk, require
from play393 import _skip_nbt_payload
from release_chest_storage import read_origin
from release_gameplay import break_stone, field_name, place_stone, read_items, read_stack
from release_wire import RecordedWire, login, login_start, offline_id, read_join, teleport_ack
from run_native773 import profile_for
from run_play393_dual import sha256_file, write_json
from run_release_play import free_ports, saved_position
from verify_native773 import official
from viaproxy import LOOPBACK, Payload, Wire, encode_string, encode_varint


OWNER = 'ClassicOwner'
GUEST = 'ClassicGuest'
CHEST = (10, 4, 8)
CHEST_STATES = (2035, 2041, 2047, 2053)
START = (8.5, 4., 8.5)
EXCURSION = {OWNER: (8.5, -1., 8.5), GUEST: (8.5, 270., 8.5)}
LOW = (9, 0, 8)
HIGH = (9, 255, 8)
TARGET = (8, 4, 10)
MARKER = '.astrium-flat-754'
RELEASES = PATCHES[754]

BOOK_KEYS = (
    b'isGuiOpen', b'isFilteringCraftable',
    b'isFurnaceGuiOpen', b'isFurnaceFilteringCraftable',
    b'isBlastingFurnaceGuiOpen', b'isBlastingFurnaceFilteringCraftable',
    b'isSmokerGuiOpen', b'isSmokerFilteringCraftable',
)
BOOK_FLAGS = {OWNER: bytes((1, 0, 0, 1, 1, 1, 0, 0)), GUEST: bytes((0, 1, 1, 0, 0, 0, 1, 1))}


def saved_book(path):
    # The early client only receives the first two pairs. Verify that the
    # other two survive a real cold restart by inspecting the saved compound.
    with gzip.open(path, 'rb') as source:
        raw = source.read(1 << 20)
    require(len(raw) < 1 << 20, 'oversized player profile')
    data = Payload(raw)
    require(data.read(1) == b'\x0a', 'not a player compound')
    field_name(data)
    budget, flags = [MAX_NBT_TAGS], None
    while tag := data.unpack('>B')[0]:
        if field_name(data) != b'recipeBook':
            _skip_nbt_payload(data, tag, 1, budget)
            continue
        require(tag == 10 and flags is None, 'duplicate or malformed recipeBook')
        flags = {}
        while field := data.unpack('>B')[0]:
            key = field_name(data)
            if key not in BOOK_KEYS:
                _skip_nbt_payload(data, field, 2, budget)
                continue
            require(field == 1 and key not in flags, 'invalid recipeBook setting')
            flags[key] = data.unpack('>B')[0]
    data.finish()
    require(flags is not None, 'missing saved recipe book')
    return bytes(flags.get(key, 0) for key in BOOK_KEYS)


def item(value, pickaxe):
    if not value:
        return b'\0'
    # A pristine damageable item is written with Damage=0 by these clients.
    tag = b'\x0a\0\0\x03\0\x06Damage\0\0\0\0\0' if value[0] == pickaxe else b'\0'
    return b'\x01' + encode_varint(value[0]) + bytes((value[1],)) + tag


def point(data):
    (raw,) = data.unpack('>Q')

    def signed(n, bits):
        mask = 1 << (bits - 1)
        return ((n & (2 * mask - 1)) ^ mask) - mask

    return signed(raw >> 38, 26), signed(raw, 12), signed(raw >> 12, 26)


def status(port, requested, enabled):
    with socket.create_connection((LOOPBACK, port), timeout=6) as sock:
        wire = Wire(sock, time.monotonic() + 6)
        wire.send(0, encode_varint(requested) + encode_string(LOOPBACK) + struct.pack('>HB', port, 1))
        wire.send(0, b'')
        kind, data = wire.receive()
        version = json.loads(data.string())['version']
        data.finish()
        expected = requested if requested in enabled else max(enabled)
        require(kind == 0 and version['protocol'] == expected and
                version['name'] == '/'.join(CLASSIC[expected]), f'wrong status for {requested}: {version}')
        return version


def reject_login(port, protocol, enabled):
    with socket.create_connection((LOOPBACK, port), timeout=6) as sock:
        wire = Wire(sock, time.monotonic() + 6)
        wire.send(0, encode_varint(protocol) + encode_string(LOOPBACK) + struct.pack('>HB', port, 2))
        wire.send(0, login_start(protocol, 'GateCheck'))
        kind, data = wire.receive()
        require(kind == 0, f'unexpected login stage for {protocol}')
        message = data.string()
        data.finish()
        for p, names in CLASSIC.items():
            require(('/'.join(names) + f' ({p})' in message) == (p in enabled), f'wrong whitelist {message}')
        return message


class Peer:
    def __init__(self, stack, directory, profile, port, name, expected=START):
        self.name, self.profile = name, profile
        # Older clients have a different item order, including the pickaxe
        # and diamond used during handover between two releases.
        self.pickaxe, self.diamond = (589, 581) if profile.protocol in EARLY else (585, 578)
        self.path = directory / f'{profile.release}-{name}.bin.gz'
        self.socket = stack.enter_context(socket.create_connection((LOOPBACK, port), timeout=12))
        self.wire = RecordedWire(self.socket, time.monotonic() + 18, stack.enter_context(gzip.open(self.path, 'xb')))
        self.kind = {v: k for k, v in profile.cb.items()}
        self.counts = collections.Counter()
        self.join, self.position, self.window, self.cursor = None, None, None, None
        self.content, self.chunks, self.updates, self.acks, self.receipts = {}, {}, {}, [], []
        self.pending, self.lit = None, set()
        self.history = collections.deque(maxlen=12)
        self.messages = []
        self.players, self.swings, self.observed = {}, [], None
        self.mode, self.tool_wear = None, []
        self.book_width, self.books = (4 if profile.protocol in EARLY else 8), []
        login(self.wire, port, profile, name)
        self.send('CLIENT_INFORMATION', encode_string('en_us') + bytes((2, 0, 1, 127, 1)))
        self.until(lambda: self.counts['KEEP_ALIVE'] and self.position and self.join and
                   len(self.lit) >= 25 and 0 in self.content, 'initial PLAY')
        require(tuple(self.position[:3]) == expected and self.join['game_mode'] == 1,
                f'wrong join pose or game mode {self.position} {self.join}')
        self.login_pos = tuple(self.position[:3])
        require(self.counts['UPDATE_TAGS'] == self.counts['UPDATE_RECIPES'] == 1, 'missing tags/recipes')
        self.until(lambda: any(action == 0 for action, _ in self.books), 'recipe INIT')
        expected_flags = (BOOK_FLAGS[name] if expected != START else bytes(8))[:self.book_width]
        require(self.books[-1][1] == expected_flags, f'wrong recipe settings {self.books}')
        if expected != START:
            self.tp(*START)
        elif profile.protocol in EARLY:
            self.send('RECIPE_BOOK', bytes((1,)) + BOOK_FLAGS[name])
        else:
            for key in range(4):
                self.send('RECIPE_BOOK_CHANGE_SETTINGS', bytes((key,)) + BOOK_FLAGS[name][key * 2:key * 2 + 2])
        self.send('MOVE_PLAYER_POS_ROT', struct.pack('>dddff?', 8.625, 4., 8.5, 15., 0., True))

    def send(self, name, body):
        self.wire.deadline = time.monotonic() + 12
        self.wire.send(self.profile.sb[name], body)

    def command(self, text):
        self.send('CHAT', encode_string('/' + text))

    def until(self, ready, label):
        self.wire.deadline = time.monotonic() + 12
        try:
            for _ in range(8192):
                if ready():
                    return
                self.process()
        except (OSError, ValueError, EOFError) as error:
            raise AssertionError(f'{self.name}: waiting for {label}: {list(self.history)}') from error
        raise AssertionError(f'missing {label}')

    def inventory_stack(self, data, menu, slot, budget):
        start = data.offset
        value = read_stack(data, self.profile.protocol, budget)
        if value == (self.pickaxe, 1) and (menu, slot) in ((0, 36), (-2, 0)):
            raw = bytes(data.data[start:data.offset])
            prefix = b'\x01' + encode_varint(self.pickaxe) + b'\x01\x0a\0\0\x03\0\x06Damage'
            require(raw.startswith(prefix) and len(raw) == len(prefix) + 5 and raw[-1] == 0,
                    f'wrong pickaxe tag {raw.hex()}')
            self.tool_wear.append(struct.unpack('>i', raw[-5:-1])[0])
        return value

    def process(self):
        kind, data = self.wire.receive()
        name = self.kind[kind]
        self.counts[name] += 1
        self.history.append(name)
        if self.pending is not None:
            require(name == 'LIGHT_UPDATE', f'expected light after chunk, got {name}')
        if name == 'KEEP_ALIVE':
            self.wire.send(self.profile.sb[name], data.read(8))
            data.finish()
        elif name == 'RECIPE':
            action = data.varint()
            flags = data.read(self.book_width)
            require(0 <= action <= 2 and max(flags) <= 1, 'invalid recipe book header')
            for _ in range(2 if action == 0 else 1):
                count = data.varint()
                require(0 <= count <= 859, 'oversized recipe list')
                keys = {data.string() for _ in range(count)}
                require(len(keys) == count, 'duplicate recipe')
            data.finish()
            self.books.append((action, flags))
        elif name == 'LOGIN':
            require(self.join is None, 'duplicate Join Game')
            self.join = read_join(data, self.profile.protocol)
        elif name == 'PLAYER_POSITION':
            # Flight and falling are allowed outside the block storage
            # range. Every position here has an explicit expected value.
            *values, flags = data.unpack('>dddffB')
            tx = data.varint()
            data.finish()
            require(flags <= 31 and all(map(math.isfinite, values)), 'invalid position')
            base = self.position or (0.,) * 5
            self.position = [v + base[i] if flags & (1 << i) else v for i, v in enumerate(values)]
            self.wire.send(self.profile.sb['ACCEPT_TELEPORTATION'], teleport_ack(self.profile.protocol, tx, self.position))
        elif name == 'LEVEL_CHUNK':
            raw = bytes(data.data[data.offset:])
            chunk = read_chunk(data, self.profile.protocol)
            require(chunk['full'] and chunk['biome_entries'] == 1024, 'non-classic chunk')
            self.pending = (chunk['x'], chunk['z'])
            self.chunks[self.pending] = raw
        elif name == 'LIGHT_UPDATE':
            coord = tuple((data.varint() ^ 0x80000000) - 0x80000000 for _ in range(2))
            if self.pending:
                require(coord == self.pending, 'light coordinates differ')
                self.lit.add(coord)
                self.pending = None
            require(data.unpack('>B')[0] in (0, 1), 'bad light trust flag')
            masks = [data.varint() for _ in range(4)]
            require(all(0 <= m < 1 << 18 for m in masks) and
                    not (masks[0] & masks[2] or masks[1] & masks[3]), 'light outside 16 sections')
            for active in masks[:2]:
                for _ in range(active.bit_count()):
                    require(data.varint() == 2048, 'light length')
                    data.read(2048)
            data.finish()
        elif name == 'GAME_EVENT':
            event, value = data.unpack('>Bf')
            data.finish()
            if event == 3:
                self.mode = value
        elif name == 'ADD_PLAYER':
            entity, uid = data.varint(), bytes(data.read(16))
            pos = data.unpack('>ddd')
            data.read(2)
            data.finish()
            require(entity not in self.players and uid != offline_id(self.name).bytes, 'duplicate player')
            self.players[entity] = (uid, pos)
        elif name in ('MOVE_ENTITY_POS', 'MOVE_ENTITY_POS_ROT', 'TELEPORT_ENTITY'):
            entity = data.varint()
            absolute = name == 'TELEPORT_ENTITY'
            delta = data.unpack('>ddd' if absolute else '>hhh')
            if name != 'MOVE_ENTITY_POS':
                data.read(2)
            require(data.unpack('>B')[0] in (0, 1), 'wrong on-ground flag')
            data.finish()
            if entity in self.players:
                uid, pos = self.players[entity]
                new = delta if absolute else tuple(val + d / 4096 for val, d in zip(pos, delta))
                self.players[entity] = (uid, new)
        elif name == 'REMOVE_ENTITIES':
            for _ in range(data.varint()):
                self.players.pop(data.varint(), None)
            data.finish()
        elif name == 'ANIMATE':
            self.swings.append((data.varint(), data.unpack('>B')[0]))
            data.finish()
        elif name == 'BLOCK_UPDATE':
            pos, state = point(data), data.varint()
            data.finish()
            self.updates[pos] = state
            self.history.append((pos, state))
        elif name == 'BLOCK_BREAK_ACK':
            ack = (point(data), data.varint(), data.varint(), data.unpack('>?')[0])
            data.finish()
            self.acks.append(ack)
            self.history.append(ack)
        elif name == 'OPEN_SCREEN':
            self.window = data.varint()
            require(self.window in range(1, 128) and data.varint() == 2 and data.string(), 'wrong generic 9x3 menu')
            data.finish()
        elif name == 'CONTAINER_SET_CONTENT':
            menu, size = data.unpack('>Bh')
            require(size == (63 if menu else 46), 'wrong inventory size')
            budget = [MAX_NBT_TAGS]
            self.content[menu] = [self.inventory_stack(data, menu, i, budget) for i in range(size)]
            data.finish()
        elif name == 'CONTAINER_SET_SLOT':
            menu, slot = data.unpack('>bh')
            value = self.inventory_stack(data, menu, slot, [MAX_NBT_TAGS])
            data.finish()
            self.history.append((menu, slot, value))
            if menu == -1 and slot == -1:
                self.cursor = value
            elif menu == -2:
                require(0 <= slot <= 40, 'bad inventory slot')
                index = slot + 36 if slot < 9 else slot if slot <= 35 else 44 - slot if slot < 40 else 45
                self.content[0][index] = value
            else:
                require(menu in self.content and 0 <= slot < len(self.content[menu]), 'bad menu slot')
                self.content[menu][slot] = value
        elif name == 'CONTAINER_ACK':
            ack = data.unpack('>BH?')
            data.finish()
            self.receipts.append(ack)
            self.history.append(ack)
        elif name == 'CHAT':
            self.messages.append(data.string())
            self.history.append(self.messages[-1][:140])
        elif name == 'DISCONNECT':
            raise ValueError(data.string())

    def sample(self, pos):
        data = Payload(self.chunks[pos[0] // 16, pos[2] // 16])
        return read_chunk(data, self.profile.protocol, sample_at=pos)['sample_state']

    def boundary_biomes(self):
        data = Payload(self.chunks[0, 0])
        require(data.unpack('>ii?') == (0, 0, True), 'wrong origin header')
        early = self.profile.protocol in EARLY
        if early:
            require(data.read(1) == b'\1', 'old chunk data retained')
        require(data.varint() <= 65535, 'wrong origin mask')
        compound(data, named=True)
        if early:
            values = data.unpack('>1024i')
        else:
            require(data.varint() == 1024, 'wrong 1.16 biome count')
            values = [data.varint() for _ in range(1024)]
        return values[15], values[1023]

    def tp(self, x, y, z):
        n = self.counts['PLAYER_POSITION']
        self.command(f'tp @s {x} {y} {z}')
        self.until(lambda: self.counts['PLAYER_POSITION'] > n, 'server teleport')
        require(tuple(self.position[:3]) == (x, y, z), f'teleport mismatch {self.position}')

    def setslot(self, index, stack):
        # Creative inventory writes have no success echo. Do not prefill
        # the authoritative cache. Subsequent menu replies and block
        # changes independently establish what the server actually used.
        self.send('SET_CREATIVE_MODE_SLOT', struct.pack('>h', index) + item(stack, self.pickaxe))

    def changed(self, pos, expected):
        self.until(lambda: self.updates.get(pos) in expected, f'{pos} in {expected}')
        return self.updates.pop(pos)

    def put(self, pos, expected):
        self.updates.pop(pos, None)
        self.send('USE_ITEM_ON', place_stone(self.profile.protocol, pos))
        return self.changed(pos, expected)

    def dig(self, pos, success=True):
        start = len(self.acks)
        self.send('PLAYER_ACTION', break_stone(self.profile.protocol, pos))
        self.until(lambda: len(self.acks) > start, f'break result {pos}')
        require(self.acks[-1] == (pos, 0, 0, success), f'unexpected break acknowledgement {self.acks[-1]}')

    def click(self, menu, slot, button, mode, transaction, stack=None, *, accepted=True):
        n = len(self.receipts)
        body = struct.pack('>BhBHB', menu, slot, button, transaction, mode) + item(stack, self.pickaxe)
        self.send('CONTAINER_CLICK', body)
        self.until(lambda: len(self.receipts) > n, f'transaction {menu}/{transaction}')
        require(self.receipts[-1] == (menu, transaction, accepted), f'wrong transaction reply {list(self.history)}')
        if not accepted:
            self.send('CONTAINER_ACK', struct.pack('>BH?', menu, transaction, True))

    def open_chest(self):
        self.window = None
        self.send('USE_ITEM_ON', place_stone(self.profile.protocol, (CHEST[0], CHEST[1] + 1, CHEST[2])))
        self.until(lambda: self.window is not None and self.window in self.content, 'chest')
        return self.content[self.window]

    def close_chest(self):
        self.send('CONTAINER_CLOSE', bytes((self.window,)))
        del self.content[self.window]
        self.window = None

    def observe(self, other, hand):
        uid = offline_id(other.name).bytes
        self.until(lambda: any(value[0] == uid for value in self.players.values()), f'{other.name} entity')
        entity, = [k for k, value in self.players.items() if value[0] == uid]
        target = (8.25 if hand else 8.75, 4., 8.5)
        other.send('MOVE_PLAYER_POS_ROT', struct.pack('>dddff?', *target, 30., 0., True))
        other.send('SWING', encode_varint(hand))
        self.until(lambda: self.players.get(entity) == (uid, target) and (entity, 3 if hand else 0) in self.swings,
                   f'{other.name} motion and swing')
        self.observed = dict(name=other.name, uuid=uid.hex(), id=entity, move=target, swing=hand)

    def summary(self):
        return dict(player=self.name, release=self.profile.release, trace=self.path.name, login=self.login_pos,
                    observed=self.observed, wear=self.tool_wear, incoming=dict(self.counts),
                    transactions=self.receipts, breaks=self.acks,
                    books=[(action, list(flags)) for action, flags in self.books])


def survival_mine(actor, witness):
    # A wooden pickaxe breaks stone after 23 ticks. STOP alone, even
    # followed by an immediate START/STOP pair, must not consume the tool.
    actor.command('setblock 8 4 10 stone')
    for player in actor, witness:
        player.changed(TARGET, (1,))
    actor.tool_wear.clear()
    actor.setslot(36, (actor.pickaxe, 1))
    actor.command('gamemode survival @s')
    actor.until(lambda: actor.mode == 0, 'survival mode')
    start = break_stone(actor.profile.protocol, TARGET)
    stop = b'\x02' + start[1:]
    n = len(actor.acks)
    for body in (stop, start, stop):
        actor.send('PLAYER_ACTION', body)
    actor.until(lambda: len(actor.acks) >= n + 3, 'early break correction')
    require(actor.acks[n:] == [(TARGET, 1, 2, False), (TARGET, 1, 0, True), (TARGET, 1, 2, False)]
            and not any(actor.tool_wear), f'wrong rejected break {actor.acks[n:]}')
    actor.send('PLAYER_ACTION', start)
    actor.until(lambda: len(actor.acks) == n + 4, 'break start')
    require(actor.acks[-1] == (TARGET, 1, 0, True), 'wrong START result')
    time.sleep(1.35)
    actor.send('PLAYER_ACTION', stop)
    actor.until(lambda: len(actor.acks) == n + 5 and 1 in actor.tool_wear, 'break commit and pickaxe wear')
    require(actor.acks[-1] == (TARGET, 0, 2, True) and max(actor.tool_wear) == 1, 'wrong STOP result')
    for player in actor, witness:
        player.changed(TARGET, (0,))
    actor.command('gamemode creative @s')
    actor.until(lambda: actor.mode == 1, 'restore creative mode')


def scenario(actor, witness, fresh):
    witness.observe(actor, 0)
    actor.observe(witness, 1)
    for peer in (actor, witness):
        require(peer.sample((8, 3, 8)) == 9 and peer.sample((8, 2, 8)) == 10, 'terrain changed')
        require(peer.sample((8, 0, 8)) == 33 and peer.sample((8, 255, 8)) == 0, 'wrong height bounds')
        if fresh:
            require(peer.sample(LOW) == 33 and peer.sample(HIGH) == 0 and peer.sample(CHEST) == 0,
                    'non-empty new world')
        else:
            require(peer.sample(LOW) == 1 and peer.sample(HIGH) == 1 and
                    peer.sample(CHEST) in CHEST_STATES and peer.sample(TARGET) == 0, 'persistence mismatch')
    if fresh:
        # A valid exchange of equal stacks dirties no slots. The next action
        # must still consume a fresh, authoritative revision (754 and 755).
        actor.setslot(36, (1, 5))
        actor.setslot(37, (1, 5))
        actor.setslot(38, (actor.diamond, 3))
        actor.click(0, 37, 0, 2, 65534)
        actor.click(0, 38, 0, 2, 65535)
        require(actor.content[0][36:39] == [(actor.diamond, 3), (1, 5), (1, 5)], 'swap did not commit')
        actor.click(0, 38, 0, 2, 0)
        require(actor.content[0][36:39] == [(1, 5), (1, 5), (actor.diamond, 3)], 'wrapped transaction failed')
        actor.put(TARGET, (1,))
        witness.changed(TARGET, (1,))
        actor.dig(TARGET)
        witness.changed(TARGET, (0,))
        actor.setslot(36, (180, 1))
        chest = actor.put(CHEST, CHEST_STATES)
        witness.changed(CHEST, (chest,))
    slots = actor.open_chest()
    menu = actor.window
    if fresh:
        require(slots[0] is None and slots[56] == (actor.diamond, 3), f'wrong chest or inventory {slots}')
        actor.click(menu, 56, 0, 0, 1, (actor.diamond, 3))
        require(actor.cursor == (actor.diamond, 3) and actor.content[menu][56] is None, 'failed pickup')
        actor.click(menu, 0, 0, 0, 2)
        require(actor.cursor is None and actor.content[menu][0] == (actor.diamond, 3), 'failed deposit')
        actor.click(menu, 0, 0, 0, 2, (actor.diamond, 3), accepted=False)
        require(actor.cursor is None and actor.content[menu][0] == (actor.diamond, 3), 'duplicate click mutated chest')
    else:
        require(slots[0] == (actor.diamond, 3) and slots[56] is None, 'duplicate or missing diamond stack after restart')
        actor.click(menu, 0, 0, 0, 1, (actor.diamond, 3))
        actor.click(menu, 56, 0, 0, 2)
        require(actor.cursor is None and actor.content[menu][56] == (actor.diamond, 3), 'failed withdrawal')
    actor.close_chest()
    require(witness.open_chest()[0] == ((witness.diamond, 3) if fresh else None), 'second viewer saw stale chest')
    witness.close_chest()
    if fresh:
        actor.setslot(36, (1, 5))
        actor.command('setblock 9 0 8 stone')
        actor.changed(LOW, (1,))
        witness.changed(LOW, (1,))
        actor.dig((9, -1, 8), success=False)
        actor.command('setblock 9 254 8 stone')
        actor.changed((9, 254, 8), (1,))
        actor.command('setblock 8 253 8 stone')
        actor.changed((8, 253, 8), (1,))
        actor.tp(8.5, 254, 8.5)
        actor.put(HIGH, (1,))
        witness.changed(HIGH, (1,))
        actor.dig((9, 256, 8), success=False)
        actor.send('USE_ITEM_ON', place_stone(actor.profile.protocol, (9, 256, 8)))
        actor.tp(*START)
        require(actor.updates.get((9, 256, 8), 0) == 0, 'out-of-height placement')
    else:
        actor.tp(*START)
    witness.tp(*START)
    survival_mine(actor, witness)


def install_probe(args):
    source = Path(__file__).with_name('classic754-plugin')
    out = args.out / 'probe-classes'
    plugins = args.out / 'plugins'
    out.mkdir()
    plugins.mkdir()
    compiler = args.java.with_name('javac' + args.java.suffix)
    # Only the Paper dependencies may appear on javac's class path.
    subprocess.run([str(compiler), '--release', '21', '-encoding', 'UTF-8', '-proc:none',
                    '-cp', args.deps_cp.read_text('utf-8-sig').strip(), '-d', str(out),
                    str(source / 'ClassicHeightProbe.java')], check=True, env=environment(args.java))
    with zipfile.ZipFile(plugins / 'ClassicHeightProbe.jar', 'x') as jar:
        jar.write(source / 'plugin.yml', 'plugin.yml')
        for path in out.rglob('*.class'):
            jar.write(path, path.relative_to(out))


def check_probe(actor, witness, fresh):
    mode = 'write' if fresh else 'read'
    actor.command('heightprobe ' + mode)
    expected = f'HEIGHT_OK {mode} y=0..255 block=gold biomes=desert,forest invalidEvents=0'
    actor.until(lambda: any(expected in m for m in actor.messages), 'Paper height checks')
    for peer in (actor, witness):
        peer.until(lambda: peer.pending is None and peer.boundary_biomes() == (2, 4), 'low/high biome updates')
        for y in (0, 255):
            require(peer.sample((11, y, 8)) == 1427, f'{peer.name} missing gold block at {y}')
    return expected


def environment(java):
    env = {k: value for k, value in os.environ.items()
           if not k.upper().startswith(('MCCHAJIAN_', 'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS'))}
    env['JAVA_HOME'] = str(java.parent.parent)
    env['PATH'] = os.pathsep.join((str(java.parent), str(java.parent / 'server'), env['PATH']))
    env.update(JAVA_TOOL_OPTIONS='-Xms48m -Xmx320m -XX:+UseSerialGC -XX:ActiveProcessorCount=1',
               MCCHAJIAN_MOBS_DISABLE='1')
    return env


def arguments(args, port, root, fresh, enabled=None):
    cp = os.pathsep.join((str(args.classes), str(args.demo), args.deps_cp.read_text('utf-8').strip()))
    return [str(args.host), '40', '--fast', '--no-probe', '--classes', cp,
            '--bind-ip', LOOPBACK, '--net-port', str(port), '--store-area', '2', '--hold-seconds', '120',
            *(part for p in (enabled or args.profiles)
              for part in (f'--compat-{p}', str(args.profiles[p]))),
            '--new-world-754' if fresh else '--open-world-754', str(root)]


def saved_world(root, full):
    """Read the on-disk format separately from the protocol's 16-section masks."""
    data = read_origin(root / 'region' / 'r.0.0.mca')
    budget = [MAX_NBT_TAGS]
    require(data.unpack('>B') == (10,), 'not chunk NBT')
    field_name(data)
    fields = {}

    def row(source, depth):
        values = {}
        while tag := source.unpack('>B')[0]:
            name = field_name(source)
            require(name not in values, 'duplicate field')
            if name in (b'Y', b'x', b'y', b'z'):
                require(tag == (1 if name == b'Y' else 3), 'bad position tag')
                values[name] = source.unpack('>b' if tag == 1 else '>i')[0]
            elif name == b'id' and tag == 8:
                values[name] = field_name(source)
            elif name == b'Items' and tag == 9:
                values[name] = read_items(source, budget, chest=True)
            else:
                _skip_nbt_payload(source, tag, depth, budget)
                values[name] = tag
        return values

    while tag := data.unpack('>B')[0]:
        name = field_name(data)
        require(name not in fields, 'duplicate root tag')
        if name in (b'xPos', b'yPos', b'zPos') and tag == 3:
            fields[name] = data.unpack('>i')[0]
        elif name == b'AstriumWorldProfile' and tag == 8:
            fields[name] = field_name(data)
        elif name in (b'sections', b'block_entities') and tag == 9:
            kind, size = data.unpack('>Bi')
            require(kind == 10 and size == (16 if name == b'sections' else 1), 'unexpected column size')
            fields[name] = [row(data, 3) for _ in range(size)]
        else:
            _skip_nbt_payload(data, tag, 1, budget)
    data.finish()
    require(fields[b'AstriumWorldProfile'] == b'astrium:flat_754_v1' == (root / MARKER).read_bytes(),
            'wrong world or chunk marker')
    require(fields[b'xPos'] == fields[b'zPos'] == fields[b'yPos'] == 0, 'wrong origin')
    sections = fields[b'sections']
    require([s[b'Y'] for s in sections] == list(range(16)) and
            all(s[b'block_states'] == s[b'biomes'] == 10 for s in sections), 'truncated or shifted section list')
    chest, = fields[b'block_entities']
    require(chest[b'id'] == b'minecraft:chest' and tuple(chest[k] for k in (b'x', b'y', b'z')) == CHEST,
            'wrong saved chest')
    contents = chest[b'Items']
    require(set(contents) == ({0} if full else set()), 'unexpected saved chest contents')
    if full:
        require(contents[0][b'id'] == b'minecraft:diamond' and contents[0][b'count'] == 3, 'wrong saved diamonds')
    for actor in (OWNER, GUEST):
        path = root / 'playerdata' / f'{offline_id(actor)}.dat'
        expected = EXCURSION[actor] if full else START
        require(tuple(saved_position(path)) == expected, f'wrong saved position for {actor}')
        require(saved_book(path) == BOOK_FLAGS[actor], f'wrong saved recipe settings for {actor}')
    with gzip.open(root / 'level.dat') as source:
        raw = source.read(1 << 20)
        require(len(raw) < 1 << 20 and b'\x0a\x00\x0agame_rules' in raw and
                b'minecraft:advance_time' in raw, 'missing rules after first save')
    return dict(region=sha256_file(root / 'region' / 'r.0.0.mca'), level=sha256_file(root / 'level.dat'),
                min_y=0, max_y=255, sections=len(sections), diamonds=3 if full else 0,
                books={actor: list(flags) for actor, flags in BOOK_FLAGS.items()})


def rejected_run(args, folder, label, cmd, expected, rc=1):
    path = folder / f'{label}.log'
    with path.open('xb') as out:
        process = subprocess.run(cmd, cwd=folder, env=environment(args.java), stdout=out,
                                 stderr=subprocess.STDOUT, timeout=18)
    output = path.read_text('utf-8', errors='replace')
    require(process.returncode == rc and expected in output and 'holding for' not in output,
            f'{label} did not reject cleanly: {path}')
    return sha256_file(path)


def manifest(root):
    return {p.relative_to(root).as_posix(): (sha256_file(p) if p.is_file() else 'dir')
            for p in root.rglob('*')}


def protect(args, job):
    root = job / 'world'
    before = manifest(root)
    folder = job / 'guard'
    folder.mkdir()
    results = {}

    def denied(label, path, expected, *, new=False, extra=(), ordinary=False):
        original = manifest(path)
        cmd = arguments(args, free_ports()[0], path, new)
        if ordinary:
            cmd = cmd[:-2 * (len(args.profiles) + 1)] + ['--store-attach', str(path / 'region')]
        results[label] = rejected_run(args, folder, label, [*cmd, *extra], expected, 14 if ordinary else 1)
        require(manifest(path) == original, f'{label} changed a protected file')

    denied('new_existing', root, 'nonexistent directory', new=True)
    denied('ordinary_attach', root, 'dedicated 754 store and world profile disagree', ordinary=True)
    denied('mixed_listener', root, 'requires exactly one', extra=('--compat-755', str(args.profiles[754])))
    denied('foreign_store', root, 'requires exactly one', extra=('--store-attach', str(root / 'region')))
    denied('external_output', root, 'requires exactly one', extra=('--region-write', str(folder)))
    denied('double_selection', root, 'one dedicated directory', extra=('--new-world-754', str(root)))
    if len(args.profiles) > 1:
        # A later invalid table must be rejected before the new world is created.
        swaps = [(751, 754), (753, 751), (754, 753)]
        if set(EARLY).issubset(args.profiles):
            swaps += [(735, 736), (736, 735)]
        for p, other in swaps:
            bad = folder / f'table-{p}'
            bad.mkdir()
            target = folder / f'no-world-{p}'
            shutil.copyfile(args.profiles[other] / f'protocol-{other}.bin', bad / f'protocol-{p}.bin')
            cmd = arguments(args, free_ports()[0], target, True)
            cmd[cmd.index(f'--compat-{p}') + 1] = str(bad)
            key = f'wrong_table_{p}'
            results[key] = rejected_run(args, folder, key, cmd, f'protocol-{p}.bin SHA-256 mismatch')
            require(not target.exists(), 'invalid codec created a new world')
    # Only edit isolated copies created by this probe.
    copy = folder / 'without-marker'
    (copy / 'region').mkdir(parents=True)
    shutil.copyfile(root / 'level.dat', copy / 'level.dat')
    denied('missing_marker', copy, 'missing or invalid dedicated 754 marker')
    (copy / MARKER).write_bytes(b'astrium:flat_754_v2')
    denied('bad_marker', copy, 'invalid 754 marker')
    (copy / MARKER).write_bytes((root / MARKER).read_bytes())
    with gzip.open(copy / 'level.dat', 'rb') as f:
        changed = f.read().replace(b'astrium:flat_754_v1', b'minecraft:overworld')
    with gzip.open(copy / 'level.dat', 'wb') as f:
        f.write(changed)
    denied('foreign_level', copy, 'needs dedicated four-layer terrain')
    region = root / 'region' / 'r.0.0.mca'
    raw = read_origin(region).data.tobytes()
    for label, old, new in (('negative_origin', b'\x03\x00\x04yPos' + bytes(4),
                            b'\x03\x00\x04yPos' + struct.pack('>i', -4)),
                           ('high_section', b'\x01\x00\x01Y\x0f', b'\x01\x00\x01Y\x10'),
                           ('low_section', b'\x01\x00\x01Y\x00', b'\x01\x00\x01Y\xff')):
        require(raw.count(old) == 1, 'ambiguous test mutation')
        record = b'\x02' + zlib.compress(raw.replace(old, new))
        file = bytearray(region.read_bytes())
        pos = int.from_bytes(file[:3], 'big') * 4096
        length = file[3] * 4096
        require(len(record) + 4 <= length, 'record exceeds original allocation')
        file[pos:pos + length] = (struct.pack('>I', len(record)) + record).ljust(length, b'\x00')
        clone = folder / label
        (clone / 'region').mkdir(parents=True)
        for f in ('level.dat', MARKER):
            shutil.copyfile(root / f, clone / f)
        (clone / 'region' / region.name).write_bytes(file)
        denied(label, clone, 'invalid 754 chunk or foreign region')
    require(before == manifest(root), 'source world changed during refusal checks')
    return results


def start(args, job, fresh, enabled, releases):
    port = free_ports()[0]
    phase = 'create' if fresh else 'reopen'
    path = job / phase
    path.mkdir()
    opts = ['server-ip=' + LOOPBACK, f'server-port={port}', 'online-mode=false', 'gamemode=creative',
            'network-compression-threshold=256', 'view-distance=2', 'difficulty=peaceful', 'spawn-protection=0',
            'level-name=world', 'max-players=6', 'pause-when-empty-seconds=-1']
    (job / 'server.properties').write_text('\n'.join(opts) + '\n', encoding='utf-8')
    if fresh:
        write_json(job / 'ops.json', [dict(name=name, uuid=str(offline_id(name)), level=4, bypassesPlayerLimit=False)
                                      for name in (OWNER, GUEST)])
    log = path / 'host.log'
    command = arguments(args, port, job / 'world', fresh, enabled)
    if args.events:
        command.extend(('--plugins', str(args.out / 'plugins')))
    with log.open('xb') as stream:
        host = subprocess.Popen(command, cwd=job, env=environment(args.java), stdout=stream, stderr=subprocess.STDOUT)
    try:
        for _ in range(800):
            require(host.poll() is None, f'host exit before login: {log}')
            if b'holding for' in log.read_bytes():
                break
            time.sleep(.05)
        else:
            raise TimeoutError(f'host not ready: {log}')
        lease = rejected_run(args, path, 'second_host', arguments(args, free_ports()[0], job / 'world', False),
                             '754 world already in use')
        queries = (*CLASSIC, 752, 755, 774)
        statuses = {p: status(port, p, enabled) for p in queries}
        rejected = {p: reject_login(port, p, enabled) for p in queries if p not in enabled}
        with contextlib.ExitStack() as stack:
            players = [Peer(stack, path, profile_for(args.profiles[PER_VERSION[v]], v), port, user,
                            START if fresh else EXCURSION[user])
                       for v, user in zip(releases, (OWNER, GUEST), strict=True)]
            scenario(*players, fresh)
            plugin = check_probe(*players, fresh) if args.events else None
            if fresh:
                for player in players:
                    player.tp(*EXCURSION[player.name])
            players[0].command('stop')
            require(host.wait(timeout=35) == 0, 'server shutdown failed')
        text = log.read_text('utf-8', errors='replace')
        require('[world] handle=McWorld name=world min=0 max=256' in text and
                'encode failed' not in text and '写回失败' not in text and 'Exception in thread' not in text,
                f'bad runtime or persistence: {log}')
        return {'path': str(path.relative_to(args.out)), 'status': statuses, 'enabled': enabled,
                'rejected': rejected, 'lease': lease, 'plugin': plugin,
                'disk': saved_world(job / 'world', fresh),
                'peers': [player.summary() for player in players]}
    finally:
        if host.poll() is None:
            host.terminate()
            host.wait(timeout=12)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--events', action='store_true', help='also compile and run the bundled Paper API probe')
    for name in ('host', 'classes', 'demo', 'deps-cp', 'java', 'references', 'out'):
        parser.add_argument('--' + name, type=lambda s: Path(s).resolve(), required=True)
    tables = parser.add_mutually_exclusive_group(required=True)
    tables.add_argument('--tables', type=Path, help='single protocol-754.bin directory (1.16.4/5 only)')
    tables.add_argument('--family', type=Path, help='directory of native{751,753,754}-tables and optionally both native{735,736}-tables')
    args = parser.parse_args()
    if args.family:
        has_early = any((args.family / f'native{p}-tables').exists() for p in EARLY)
        args.profiles = {p: args.family.resolve() / f'native{p}-tables'
                         for p in CLASSIC if has_early or p not in EARLY}
        # Repeat with a different set of enabled codecs on the same saved world.
        # The owning account must recover its position, diamonds and chest contents.
        runs = [
            ('mixed', (tuple(args.profiles), ('1.16.2', '1.16.4')), (tuple(args.profiles), ('1.16.3', '1.16.5'))),
            ('pair', ((751, 753), ('1.16.3', '1.16.2')), ((754,), RELEASES[::-1])),
            ('solo', ((751,), ('1.16.2',) * 2), ((753,), ('1.16.3',) * 2)),
        ]
        if has_early:
            runs += [
                ('early', ((735, 736), ('1.16', '1.16.1')), ((735, 736), ('1.16.1', '1.16'))),
                ('isolated', ((735,), ('1.16',) * 2), ((736,), ('1.16.1',) * 2)),
                ('share', ((735, 754), ('1.16', '1.16.5')), ((736, 751), ('1.16.2', '1.16.1'))),
                ('return', ((736, 753), ('1.16.1', '1.16.3')), ((735, 754), ('1.16.4', '1.16'))),
            ]
    else:
        args.profiles = {754: args.tables.resolve()}
        runs = [('', ((754,), RELEASES), ((754,), RELEASES[::-1]))]
    for p, path in args.profiles.items():
        require(sha256_file(path / f'protocol-{p}.bin') == DIGESTS[p], f'unverified {p} table')
    args.out.mkdir(parents=True, exist_ok=False)
    if args.events:
        install_probe(args)
    sessions = []
    for label, create, reopen in runs:
        job = args.out / label
        if label:
            job.mkdir()
        for fresh, (enabled, releases) in ((True, create), (False, reopen)):
            session = start(args, job, fresh, enabled, releases)
            sessions.append(session)
            write_json(args.out / session['path'] / 'test.json', session)
            print('PASS', session['path'], releases, 'shared players, height, chest, blocks and persistence', flush=True)
    report = {'schema': 'astrium.classic-754.v1', 'table': DIGESTS[754],
              'tables': {p: DIGESTS[p] for p in args.profiles},
              'host': sha256_file(args.host), 'sessions': sessions, 'stock': {},
              'refusals': protect(args, args.out / runs[0][0])}
    for protocol in args.profiles:
        for version in CLASSIC[protocol]:
            traces = [args.out / s['path'] / p['trace'] for s in sessions for p in s['peers'] if p['release'] == version]
            count = sum(versions.count(version) for _, a, b in runs for _, versions in (a, b))
            require(len(traces) == count and count > 0, f'missing live sessions for {version}')
            report['stock'][version] = official(args.java, args.references, version, traces, args.out,
                                                expected=(count, 0, count * 2))
    write_json(args.out / 'report.json', report)
    print('PASS dedicated protocols', *args.profiles, json.dumps(report['stock']))


if __name__ == '__main__':
    main()
