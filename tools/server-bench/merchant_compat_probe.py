#!/usr/bin/env python3
"""Trade on isolated local worlds and round-trip both directions using each release's server JAR."""
import argparse
from collections import Counter, deque
from contextlib import ExitStack
import gzip
import json
from pathlib import Path
import os
import shutil
import socket
import struct
import subprocess
import sys
import time
from uuid import UUID
import zipfile

from functional_probe import item_id
from persistent_api_probe import profile as saved_profile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / 'minecraft-versions'))
from generate_native773 import DIGESTS, KEYS, PATCHES
from release_chunks import boolean, read_chunk, require
from release_gameplay import field_name
from release_wire import (RecordedWire, configure, login, offline_id, read_join, read_position,
                          settings, system_text, teleport_ack, unsigned_command)
from protocol754 import RELEASES as CLASSIC
from run_classic754 import environment
from run_native773 import EXTRA_RELEASES, TABLES, TARGET, profile_for
from run_play393_dual import sha256_file, tree_snapshot, write_json
from run_release_play import free_ports
from verify_native773 import official
from viaproxy import LOOPBACK, Payload, encode_varint as vi

VERSIONS = {**{p: names[-1] for p, names in CLASSIC.items()}, **TARGET, 774: '1.21.11'}
ENCHANTMENTS = {'minecraft:mending': 23, 'minecraft:sharpness': 33}
EMERALD, BOOK, DIAMOND, TOME, SWORD = map(item_id, ('EMERALD', 'BOOK', 'DIAMOND', 'ENCHANTED_BOOK', 'DIAMOND_SWORD'))
GEAR = (1, SWORD, {3: 17, 13: {33: 2}})
STORED = (1, TOME, {41: {23: 1}})
GEMS = (2, DIAMOND, {})
SPOT = (2.5, 151., .5)


def payment(n, item=EMERALD):
    return (n, item, {}) if n else None


def registry(folder, p):
    # Read only validated tables. Keys point back to the same 774 item or
    # component regardless of whether this release predates data components.
    if p == 774:
        return {key: range(size) for key, size in zip(KEYS,
                (1505, 157, 0, 104, 0, 40, 0, 43, 0, 0, 49, 25))}
    name, digest = ((f'protocol-{p}.bin', DIGESTS[p]) if p in CLASSIC else TABLES[p])
    table = folder / name
    require(sha256_file(table) == digest, f'bad table {p}')
    data = Payload(table.read_bytes())
    require(bytes(data.read(8)) == f'ASTR{p}\x01'.encode(), 'bad registry header')
    order = {'menu': range(25), 'block_entity_type': range(49)}
    for key in KEYS[:8 if p == 773 else 12]:
        src, dst = data.unpack('>HH')
        values = data.unpack(f'>{src}H')
        if key not in ('item', 'entity_type', 'data_component_type', 'menu', 'enchantment',
                       'mob_effect', 'block_entity_type'):
            continue
        reverse = {v: i for i, v in enumerate(values) if v != 65535}
        require(len(reverse) == len(values) - values.count(65535) and max(reverse, default=-1) < dst,
                f'ambiguous mapping {p}/{key}')
        order[key] = values if p == 773 else reverse
    return order


def old_patch(data, p):
    tag = data.unpack('>B')[0]
    if tag == 0:
        return {}
    require(tag == 10 and (p >= 764 or field_name(data) == b''), 'invalid Slot tag')
    result = {}
    while kind := data.unpack('>B')[0]:
        name = field_name(data)
        if name == b'Damage':
            require(kind == 3 and 3 not in result, 'invalid damage')
            result[3] = data.unpack('>i')[0]
            continue
        key = {b'StoredEnchantments': 41, b'Enchantments': 13}[name]
        require(key not in result and kind == 9 and data.unpack('>Bi') == (10, 1), 'invalid enchantment list')
        fields = {}
        while field := data.unpack('>B')[0]:
            label = field_name(data)
            require(label not in fields and (label, field) in ((b'id', 8), (b'lvl', 2)), 'enchantment tag')
            fields[label] = field_name(data).decode() if field == 8 else data.unpack('>h')[0]
        result[key] = {ENCHANTMENTS[fields[b'id']]: fields[b'lvl']}
    return result


class Decoder:
    def __init__(self, folder, p):
        self.p = p
        self.map = registry(folder, p)

    def stack(self, data, *, cost=False):
        if self.p < 766:
            if not boolean(data):
                return None
            item, amount = data.varint(), data.unpack('>b')[0]
            patch = old_patch(data, self.p)
        else:
            if cost:
                item, amount = data.varint(), data.varint()
            else:
                amount = data.varint()
                if not amount:
                    return None
                item = data.varint()
            n = data.varint()
            require(0 <= n <= 2 and (cost or data.varint() == 0), 'unexpected patch')
            patch = {}
            for _ in range(n):
                key = self.map['data_component_type'][data.varint()]
                require(key not in patch and key in (3, 13, 41), f'unknown or duplicate component {key}')
                if key == 3:
                    patch[key] = data.varint()
                else:
                    require(data.varint() == 1, 'wrong enchantment count')
                    patch[key] = {self.map['enchantment'][data.varint()]: data.varint()}
                    require(self.p >= 770 or boolean(data), 'missing tooltip flag')
        require(0 < amount <= 127, 'invalid item count')
        return amount, self.map['item'][item], patch

    def offers(self, data, window):
        require(data.varint() == window, 'offers for another window')
        size = data.unpack('>B')[0] if self.p <= 758 else data.varint()
        require(size == 3, f'wrong offer count {size}')
        rows = []
        for _ in range(size):
            a, result = self.stack(data, cost=True), self.stack(data)
            b = self.stack(data, cost=True) if 759 <= self.p <= 765 or boolean(data) else None
            sold = boolean(data)
            terms = data.unpack('>iiiifi')
            rows.append((a, b, result, sold, *terms))
        meta = data.varint(), data.varint(), boolean(data), boolean(data)
        data.finish()
        return rows, meta

    def contents(self, data, window):
        menu = data.varint() if self.p >= 768 else data.unpack('>B')[0]
        require(menu == window, 'contents for another menu')
        state = data.varint() if self.p >= 756 else None
        size = data.varint() if self.p >= 756 else data.unpack('>h')[0]
        require(size == 39 and (state is None or 0 <= state <= 32767), 'invalid menu layout')
        slots = []
        result = b''
        for index in range(size):
            start = data.offset
            slots.append(self.stack(data))
            if index == 2:
                result = bytes(data.data[start:data.offset])
        cursor = self.stack(data) if self.p >= 756 else None
        data.finish()
        return state, slots, cursor, result

    def metadata(self, data):
        # Only the target villager is passed here. An entity's frozen-ticks
        # field was added in 1.17 and shifts every subclass field by one.
        p = self.p
        expected = 16 if p <= 760 else 17 if p == 761 else 19 if 766 <= p <= 772 else 18
        row = None
        while (index := data.unpack('>B')[0]) != 255:
            kind = data.varint()
            if p in CLASSIC and index >= 7:
                index += 1
            if index == 18:
                require(kind == expected and row is None, 'wrong VillagerData serializer')
                row = data.varint(), data.varint(), data.varint()
            elif kind == 1:
                data.varint()
            elif kind == (2 if p <= 760 else 3):
                data.read(4)
            elif kind in (0, 7 if p <= 760 else 8):
                data.read(1)
            else:
                raise AssertionError((p, 'villager metadata', index, kind))
        data.finish()
        return row


class Trader:
    def __init__(self, args, stage, stack, port, release, p, user):
        folder = (next(args.tables.glob('native*-tables/packets-774.json')).parent
                  if p == 774 else args.tables / f'native{p}-tables')
        self.codec = Decoder(folder, p)
        self.profile = profile_for(folder, release)
        self.p, self.user, self.path = p, user, stage / (release + '.bin.gz')
        self.kind = {v: k for k, v in self.profile.cb.items()}
        self.counts, self.last = Counter(), deque(maxlen=18)
        self.entities, self.messages, self.chunks = {}, [], set()
        self.trades, self.receipts, self.positions = [], [], []
        self.appearance, self.state, self.cursor, self.window = None, None, None, None
        self.pose = self.batch = self.rows = None
        self.transaction = self.contents = self.cursors = self.predictions = 0
        sock = stack.enter_context(socket.create_connection((LOOPBACK, port), timeout=12))
        self.wire = RecordedWire(sock, time.monotonic() + 25, stack.enter_context(gzip.open(self.path, 'xb')))
        login(self.wire, port, self.profile, user)
        if p >= 764:
            configure(self.wire, self.profile, initial_info=settings(p, 2))
        else:
            self.send('CLIENT_INFORMATION', settings(p, 2))
        self.wait(lambda: self.pose and len(self.chunks) >= 9 and self.batch is None and
                  self.counts['KEEP_ALIVE'] and self.counts['CONTAINER_SET_CONTENT'], 'join')
        require(self.counts['LOGIN'] == 1, 'missing Join Game')

    def send(self, name, body=b''):
        self.wire.deadline = time.monotonic() + 15
        self.wire.send(self.profile.sb[name], body)

    def wait(self, test, why):
        deadline = time.monotonic() + 14
        try:
            for _ in range(4096):
                if test():
                    return
                self.wire.deadline = deadline
                self.process()
            raise ValueError('no progress')
        except Exception as exc:
            raise AssertionError((self.p, why, list(self.last), self.messages[-3:])) from exc

    def command(self, text, prefix=None):
        start = len(self.messages)
        self.wire.deadline = time.monotonic() + 15
        self.wire.send(*unsigned_command(self.profile, int(time.time() * 1000), text))
        if prefix is not None:
            self.wait(lambda: any(prefix in m for m in self.messages[start:]), text)
            return next(m for m in self.messages[start:] if prefix in m)

    def quote(self, action, **expected):
        prefix = f'QUOTE {action} '
        msg = self.command('pricelist ' + action, prefix)
        row = dict(token.split('=', 1) for token in msg.split(prefix, 1)[1].split(' end', 1)[0].split())
        require(row.get('error') == '-' and all(row.get(k) == str(v) for k, v in expected.items()),
                f'{action} wanted {expected}, got {row}')
        return row

    def process(self):
        kind, data = self.wire.receive()
        name = self.kind[kind]
        self.counts[name] += 1
        self.last.append(name)
        self.on_packet(name, data)

    def on_packet(self, name, data):
        p = self.p
        if name == 'DISCONNECT':
            raise ValueError(bytes(data.data)[:180])
        if name == 'LOGIN':
            read_join(data, p)
        elif name == 'KEEP_ALIVE':
            self.send(name, data.read(8))
            data.finish()
        elif name == 'PING':
            self.send('PONG', data.read(4))
            data.finish()
        elif name == 'PLAYER_POSITION':
            self.pose, token = read_position(data, p, self.pose)
            self.send('ACCEPT_TELEPORTATION', teleport_ack(p, token, self.pose))
            self.positions.append(self.pose)
        elif name == 'CHUNK_BATCH_START':
            require(self.batch is None, 'nested batch')
            self.batch = 0
        elif name in ('LEVEL_CHUNK', 'LEVEL_CHUNK_WITH_LIGHT'):
            chunk = read_chunk(data, p)
            self.chunks.add((chunk['x'], chunk['z']))
            if p >= 764:
                self.batch += 1
        elif name == 'CHUNK_BATCH_FINISHED':
            require(self.batch == data.varint(), 'chunk count')
            self.send('CHUNK_BATCH_RECEIVED', struct.pack('>f', 20.0))
            self.batch = None
            if self.counts[name] == 1 and 'PLAYER_LOADED' in self.profile.sb:
                self.send('PLAYER_LOADED')
        elif name in ('SYSTEM_CHAT', 'CHAT'):
            self.messages.append(system_text(data, p))
        elif name in ('ADD_ENTITY', 'ADD_MOB'):
            entity = data.varint()
            uuid = UUID(bytes=bytes(data.read(16)))
            raw = data.varint()
            if self.codec.map['entity_type'][raw] == 139:
                require(name == ('ADD_MOB' if p < 759 else 'ADD_ENTITY'), 'villager spawn packet')
                self.entities[entity] = str(uuid)
        elif name == 'SET_ENTITY_DATA':
            entity = data.varint()
            if entity in self.entities:
                appearance = self.codec.metadata(data)
                if appearance:
                    self.appearance = (entity, appearance)
        elif name == 'OPEN_SCREEN':
            self.window = data.varint()
            menu = data.varint()
            require(0 < self.window < 128 and self.codec.map['menu'][menu] == 19, 'non-merchant menu')
            title = bytes(data.data[data.offset:])
            require(b'Exchange' in title or b'villager.' in title, f'wrong menu title {title!r}')
            self.transaction = 0
        elif name == 'MERCHANT_OFFERS':
            self.rows, self.meta = self.codec.offers(data, self.window)
        elif name == 'CONTAINER_SET_CONTENT' and data.data[data.offset] != 0:
            self.state, self.slots, self.cursor, self.result = self.codec.contents(data, self.window)
            self.contents += 1
        elif name == 'CONTAINER_SET_SLOT' and p <= 755 and data.data[data.offset] == 255:
            require(data.unpack('>bh') == (-1, -1), 'wrong cursor slot')
            self.cursor = self.codec.stack(data)
            self.cursors += 1
            data.finish()
        elif name == 'CONTAINER_ACK':
            answer = data.unpack('>BH?')
            self.receipts.append(answer)
            if not answer[2]:
                self.send('CONTAINER_ACK', struct.pack('>BH?', *answer[:2], True))
            data.finish()

    def position(self, spot, *, prepare=False):
        self.wait(lambda: (0, 0) in self.chunks, 'platform chunk')
        if prepare:
            self.command('fill 0 150 0 5 150 5 stone', 'Successfully filled')
        self.command('tp ' + self.user + ' ' + ' '.join(map(str, spot)))
        self.wait(lambda: tuple(self.pose[:3]) == spot, 'approach villager')
        self.send('MOVE_PLAYER_POS_ROT', struct.pack('>dddff?', *spot, 90., 0., True))
        self.command('gamemode survival ' + self.user, 'Survival')
        if prepare:
            self.command('summon villager .5 151 .5', 'Summoned new')

    def use(self, target, hand):
        if self.p >= 775:
            self.send('INTERACT', vi(target) + vi(hand) + b'\0\0')  # zero LpVec3, not sneaking
        else:
            self.send('INTERACT', vi(target) + b'\2' + bytes(12) + vi(hand) + b'\0')
            self.send('INTERACT', vi(target) + b'\0' + vi(hand) + b'\0')

    def snapshot(self, action, *, updates=False, accepted=None):
        base, carried, offers = self.contents, self.cursors, self.counts['MERCHANT_OFFERS']
        acknowledgements = len(self.receipts)
        action()
        self.wait(lambda: self.contents > base and (self.p >= 756 or self.cursors > carried) and
                  (not updates or self.counts['MERCHANT_OFFERS'] > offers) and
                  (self.p not in CLASSIC or accepted is None or len(self.receipts) > acknowledgements),
                  'authoritative merchant snapshot')
        if self.p in CLASSIC and accepted is not None:
            require(self.receipts[-1] == (self.window, self.transaction, accepted),
                    f'wrong transaction outcome {self.receipts[-1]}')

    def select(self, index):
        self.snapshot(lambda: self.send('SELECT_TRADE', vi(index)), updates=True)

    def buy(self, *, accept, stale=False):
        self.transaction += 1
        # Old clients send complete stacks in their prediction. Use the
        # actual result bytes received over this client's wire, including
        # the tooltip flag or the legacy NBT, on vetoes as well as sales.
        if self.p < 770 and self.slots[2]:
            self.predictions += 1
        if self.p in CLASSIC:
            body = struct.pack('>BhBHB', self.window, 2, 0, self.transaction, 1) + self.result
        else:
            state = vi(32767 if stale else self.state) if self.p >= 756 else b''
            changes = b'\0'
            if self.p < 770 and self.slots[2]:
                dest = next(i for i in range(38, 2, -1) if self.slots[i] is None)
                changes = struct.pack('>BhBh', 2, 2, 0, dest) + self.result
            body = vi(self.window) + state + struct.pack('>hBB', 2, 0, 1) + changes + b'\0'
        self.snapshot(lambda: self.send('CONTAINER_CLICK', body), updates=True, accepted=accept)

    def report(self):
        return dict(release=self.profile.release, protocol=self.p, user=self.user,
                    positions=self.positions, villager=self.appearance, traces=self.path.name,
                    trace_sha256=sha256_file(self.path), transactions=self.trades,
                    receipts=self.receipts, predictions=self.predictions, packets=dict(self.counts))


def inventory(player):
    items = [row for row in player.slots if row]
    if player.cursor:
        items.append(player.cursor)
    # A displayed output is not an owned item.
    if player.slots[2]:
        items.remove(player.slots[2])
    return items


def check_totals(player, emeralds, books, extra):
    actual = inventory(player)
    for stack in extra:
        require(stack in actual, f'missing {stack} in {actual}')
        actual.remove(stack)
    require(all(key in (EMERALD, BOOK) and not patch for _, key, patch in actual), f'extra items {actual}')
    require(tuple(sum(n for n, key, _ in actual if key == item) for item in (EMERALD, BOOK)) ==
            (emeralds, books), f'bad payment {actual}')


def trade(player, witness, resident):
    name = 'resident' if resident else 'market'
    setup = {}
    if resident:
        setup = player.quote(name, hero='true', trader='-', uses='0/0/0')
        wire = int(setup['wire'])
        player.wait(lambda: player.appearance == (wire, (2, 9, 1)), 'librarian metadata')
        require(player.entities[wire] == setup['resident'], 'wrong villager identity')
        player.snapshot(lambda: player.use(wire, 1), updates=True)
    else:
        player.snapshot(lambda: player.quote(name, hero='false', trader=player.user), updates=True)
    require(player.meta == ((1, 0, True, True) if resident else (0, 0, False, False)),
            f'unexpected {name} level {player.meta}')
    prices = (-2, -1, -1) if resident else (0, 0, 0)
    recipes = [(payment(8), payment(1, BOOK), STORED), (payment(4), None, GEAR), (GEAR, None, GEMS)]
    for row, recipe, price in zip(player.rows, recipes, prices, strict=True):
        require(row == (*recipe, False, 0, 1, 1, price, 0., 0), f'wrong {name} deal {row}')
    require(player.slots[:3] == [None] * 3 and player.cursor is None, 'initial merchant state')
    check_totals(player, 16, 3, [])
    if resident and witness:
        mark = witness.counts['OPEN_SCREEN']
        witness.wait(lambda: wire in witness.entities, 'shared villager')
        require(witness.entities[wire] == setup['resident'], 'wrong shared NPC')
        witness.use(wire, 0)
        for _ in range(8):
            if int(witness.quote('state', trader=player.user)['interactions']) == 2:
                break
            time.sleep(.05)
        else:
            raise AssertionError('second interaction did not reach villager')
        require(witness.counts['OPEN_SCREEN'] == mark, 'two clients opened one merchant')

    player.select(0)
    require(player.slots[:3] == [payment(16), payment(3, BOOK), STORED], f'bad preview {player.slots}')
    before = player.slots.copy()
    player.quote('cancel', attempts=0)
    player.buy(accept=False)
    require(player.slots == before and not player.cursor, 'cancelled purchase changed inventory')
    player.quote('allow', attempts=1, uses='0/0/0')
    if player.p >= 756:
        player.buy(accept=False, stale=True)
        require(player.slots == before and not player.cursor, 'stale state changed inventory')
        player.quote('state', attempts=1, uses='0/0/0')

    balance = 16
    for index, output in enumerate((STORED, GEAR, GEMS)):
        if index:
            player.select(index)
            require(player.slots[2] == output and (index != 2 or player.slots[0] == GEAR),
                    f'component predicate mismatch {player.slots[:3]}')
        player.buy(accept=True)
        require(player.cursor is None and player.slots[2] is None and
                player.rows[index][3:6] == (True, 1, 1), f'wrong stock {player.rows[index]}')
        balance -= ((8, 4)[index] + prices[index]) if index < 2 else 0
        check_totals(player, balance, 2, [STORED] + ([output] if index else []))
        if not index:
            before = player.slots.copy()
            player.buy(accept=False)
            require(player.slots == before and player.cursor is None, 'sold out purchase changed inventory')
        xp = index + 1 if resident else 0
        player.quote('state', attempts=index + 2, xp=xp, trader=player.user)
        require(player.meta[1] == xp, f'wrong XP after payment: {player.meta}')

    player.send('CONTAINER_CLOSE', vi(player.window))
    player.quote('save', trader='-', attempts=4, uses='1/1/1')
    player.trades.append(dict(kind=name, remaining_emeralds=balance, accepted=3,
                              discount=prices, rejected=2 + int(player.p >= 756),
                              contested=bool(resident and witness), uuid=setup.get('resident')))


def saved_inventory(root, row):
    # The final transaction exchanged the damaged sword back for diamonds.
    # Check the canonical server-side book component even on NBT-era clients.
    expected = {
        'minecraft:emerald': (7, {}),
        'minecraft:book': (2, {}),
        'minecraft:diamond': (2, {}),
        'minecraft:enchanted_book': (1, {'minecraft:stored_enchantments': {'minecraft:mending': 1}}),
    }
    saved = saved_profile(root, row['user'])['Inventory']
    require(len(saved) == len(expected) == len({item['Slot'] for item in saved}) and
            {item['id']: (item['count'], item.get('components', {})) for item in saved} == expected,
            f"wrong persisted payment for {row['release']}: {saved}")
    return saved


def compile_plugin(args, folder='merchant-compat-plugin', name='MerchantCompatProbe'):
    source = HERE / folder
    classes = args.out / 'probe'
    classes.mkdir()
    compiler = args.java.with_name('javac' + args.java.suffix)
    subprocess.run([str(compiler), '--release', '21', '-proc:none', '-encoding', 'UTF-8',
                    '-cp', args.deps_cp.read_text('utf-8-sig').strip(), '-d', str(classes),
                    str(source / (name + '.java'))], check=True, env=environment(args.java))
    plugin = args.out / (name + '.jar')
    with zipfile.ZipFile(plugin, 'x') as jar:
        jar.write(source / 'plugin.yml', 'plugin.yml')
        for path in classes.rglob('*.class'):
            jar.write(path, path.relative_to(classes))
    return plugin


def session(args, group, releases, plugin):
    root = args.out / group
    root.mkdir()
    port = free_ports()[0]
    cp = os.pathsep.join((str(args.classes), str(args.demo), args.deps_cp.read_text('utf-8-sig').strip()))
    options = ['server-ip=' + LOOPBACK, f'server-port={port}', 'online-mode=false', 'gamemode=creative',
               'network-compression-threshold=256', 'view-distance=2', 'difficulty=peaceful',
               'spawn-protection=0', 'max-players=6', 'level-name=world', 'pause-when-empty-seconds=-1']
    (root / 'server.properties').write_text('\n'.join(options) + '\n', encoding='utf8')
    users = [(p, version, 'Trader' + version.replace('.', '_')) for p, version in releases]
    write_json(root / 'ops.json', [dict(name=u, uuid=str(offline_id(u)), level=4, bypassesPlayerLimit=False)
                                   for _, _, u in users])
    (root / 'plugins').mkdir()
    shutil.copyfile(plugin, root / 'plugins' / plugin.name)
    cmd = [str(args.host), '40', '--fast', '--no-probe', '--classes', cp,
           '--bind-ip', LOOPBACK, '--net-port', str(port), '--max-players', '6',
           '--store-area', '2', '--hold-seconds', '420', '--plugins', str(root / 'plugins')]
    for p in sorted({p for p, _ in releases} - {774}):
        cmd += [f'--compat-{p}', str(args.tables / f'native{p}-tables')]
    if group == 'classic':
        cmd += ['--new-world-754', str(root / 'world')]
    else:
        shutil.copytree(args.world / 'region', root / 'world/region')
        shutil.copyfile(args.world / 'level.dat', root / 'world/level.dat')
        cmd += ['--store-attach', str(root / 'world/region')]
    log = root / 'host.log'
    env = environment(args.java)
    env.update(MCCHAJIAN_OPS_JSON=str(root / 'ops.json'))
    with log.open('xb') as stream:
        host = subprocess.Popen(cmd, cwd=root, env=env, stdout=stream, stderr=subprocess.STDOUT)
    try:
        for _ in range(1200):
            require(host.poll() is None, f'host startup failed: {log}')
            if b'holding for' in log.read_bytes():
                break
            time.sleep(.05)
        else:
            raise TimeoutError(log)
        # Pair different releases on the same NPC. Reuse that NPC for the
        # next pair without restarting the world or touching its inventory.
        results = []
        for i in range(0, max(1, len(users) - 1), 2):
            with ExitStack() as stack:
                pair = []
                size = 3 if len(users) - i == 3 else 2
                for p, version, user in users[i:i + size]:
                    player = Trader(args, root, stack, port, version, p, user)
                    player.position(SPOT if not pair else (1.5, 151., 1.5), prepare=not i and not pair)
                    pair.append(player)
                for player in pair:
                    witness = next((other for other in pair if other != player), None)
                    trade(player, witness, False)
                    trade(player, witness, True)
                    print('PASS', player.profile.release, 'menu, resident, discounts, book, gear, veto and stock',
                          flush=True)
                if i + size >= len(users):
                    pair[0].command('stop')
                    require(host.wait(timeout=45) == 0, 'host exit')
            for player in pair:
                row = player.report()
                wanted = 0 if player.p >= 770 else 10 if player.p >= 756 else 8
                require(player.predictions == wanted, f'missing predicted stacks for {player.profile.release}')
                results.append(row)
        output = log.read_text('utf8', errors='replace')
        require('encode failed' not in output and 'Exception in thread' not in output
                and 'AssertionError' not in output, f'host errors: {log}')
        require(len({x['transactions'][1]['uuid'] for x in results}) == 1, 'NPC identity changed between pairs')
        for row in results:
            row['inventory'] = saved_inventory(root, row)
            write_json(root / (row['release'] + '.json'), row)
        return results
    finally:
        if host.poll() is None:
            host.terminate()
            host.wait(timeout=20)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('host', 'classes', 'demo', 'deps-cp', 'java', 'java25', 'world', 'tables', 'references',
                 'readback', 'out'):
        parser.add_argument('--' + name, type=lambda x: Path(x).resolve(), required=name == 'out')
    parser.add_argument('--protocols', type=int, nargs='+', choices=sorted(VERSIONS))
    parser.add_argument('--all-releases', action='store_true')
    args = parser.parse_args()
    protocols = args.protocols or sorted(VERSIONS)
    require(len(set(protocols)) == len(protocols), 'duplicate protocols')
    targets = []
    for p in protocols:
        names = PATCHES.get(p, (*EXTRA_RELEASES.get(p, ()), VERSIONS[p]))
        targets.extend((p, release) for release in (names if args.all_releases or p in CLASSIC else (VERSIONS[p],)))
    if not args.readback:
        require(all((args.host, args.classes, args.demo, args.deps_cp, args.java, args.tables, args.world)),
                'missing host, Java or data inputs')
        for source in (args.world, args.tables, args.classes, args.demo, args.host.parent):
            require(not args.out.is_relative_to(source.resolve(strict=True)), 'output inside inputs')
    if args.references:
        require((min(protocols) >= 775 or args.java) and (max(protocols) < 775 or args.java25),
                'provide JDK 21 for versions through 1.21.11 and JDK 25 for 26.x')
    elif args.readback:
        parser.error('--readback requires --references')
    args.out.mkdir(parents=True, exist_ok=False)
    source = args.readback or args.out
    result = dict(schema='astrium.compat-merchant.v1', live={}, stock={})
    if not args.readback:
        before = tree_snapshot(args.world)
        plugin = compile_plugin(args)
        result.update(host=sha256_file(args.host), bridge=sha256_file(args.host.with_name('mcchajian_bridge.dll')),
                      classes=tree_snapshot(args.classes), source=before, plugin=sha256_file(plugin))
        for group, classic in (('classic', True), ('tall', False)):
            rows = [t for t in targets if (t[0] in CLASSIC) == classic]
            if rows:
                result['live'][group] = session(args, group, rows, plugin)
        require(before == tree_snapshot(args.world), 'input world changed')
        write_json(args.out / 'live.json', result)
    if args.references:
        for p, release in targets:
            root = source / ('classic' if p in CLASSIC else 'tall')
            row = json.loads((root / (release + '.json')).read_text('utf8'))
            trace = root / (release + '.bin.gz')
            require(row['trace_sha256'] == sha256_file(trace) and row['protocol'] == p and
                    row['release'] == release and [t['accepted'] for t in row['transactions']] == [3, 3],
                    f'bad live evidence for {release}')
            inventory = saved_inventory(root, row)
            java = args.java25 if p >= 775 else args.java
            checked = official(java, args.references, release, [trace], args.out, expected=(1, 0, 1))
            checked.update(inventory=inventory, trace_sha256=row['trace_sha256'])
            result['stock'][release] = checked
            print('PASS stock', release, checked['frames'], 'frames', flush=True)
    write_json(args.out / 'report.json', result)


if __name__ == '__main__':
    main()
