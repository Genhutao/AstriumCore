#!/usr/bin/env python3
"""Concurrent direct PLAY over an older protocol, 774 and one 26.x protocol, with deterministic replay.

The host always runs on a disposable local copy. Only the 774 control account
can issue administrative commands. The two test players use ordinary packets.
"""
import argparse
from contextlib import ExitStack
import gzip
import json
from pathlib import Path
import re
import secrets
import shutil
import socket
import struct
import time
from uuid import UUID

from generate_native773 import NAMED_RECIPES
from release_chunks import boolean, bounded, read_chunk, require
from release_gameplay import TARGETS, break_stone, packed_position, place_stone, read_menu, saved_hotbar
from release_wire import (RecordedWire, ReplayWire, configure, literal_component, login, offline_id, read_join, read_position,
                          settings, system_text, teleport_ack, unsigned_command)
from run_native773 import (PROFILES, RELEASE_PROTOCOL, TABLES, TARGET, captured_config, config_sections,
                           plain_stack, profile_for)
from run_play393_dual import bounded_int, sha256_file, stop_process, tree_snapshot, write_json
from run_release_play import (ROOT, check_status, free_ports, net_log, query, saved_position, stage, start_backend,
                              stop_host, wait_log)
from verify_native773 import SOURCES, official
from viaproxy import LOOPBACK, check_java, encode_string, encode_varint

# Protocol IDs from the pinned reports. Gold block changes both item and state.
PLAYER = {755: 111, 756: 111, 757: 111, 758: 111, 759: 116, 760: 116, 761: 117, 762: 122, 763: 122, 764: 122, 765: 124, 766: 128, 767: 128, 768: 148,
          769: 147, 770: 148, 771: 149, 772: 149, 773: 151,
          774: 155, 775: 155, 776: 156, 777: 159, 778: 161}
GOLD_ITEM = {755: 67, 756: 67, 757: 67, 758: 67, 759: 70, 760: 70, 761: 72, 762: 75, 763: 76, 764: 76, 765: 89, 766: 90, 767: 90, 768: 92, 769: 92,
             770: 92, 771: 92, 772: 92, 773: 92, 774: 92,
             775: 92, 776: 126, 777: 128, 778: 140}
GOLD_STATE = {755: 1483, 756: 1483, 757: 1483, 758: 1483, 759: 1681, 760: 1681, 761: 2039, 762: 2087, 763: 2091, 764: 2091, 765: 2091, 766: 2091, 767: 2091, 768: 2134, 769: 2134,
              770: 2137, 771: 2137, 772: 2137, 773: 2137, 774: 2137,
              775: 2338, 776: 2338, 777: 3830, 778: 3830}
# golden_dandelion, cinnabar, abandoned_camp_map (26.3 and 26.4).
UNMAPPED_ITEM = {775: 230, 776: 40, 777: 1253, 778: 1277}
GOLD = b'minecraft:gold_block'
START = [8.5, 5., 8.5]
POINT = TARGETS[0]


def read_posture(protocol, fields):
    # EntityDataSerializers registers one additional type before Pose
    # in 1.20.5 through 1.21.8. Check the observer's wire format.
    require(protocol in PLAYER, f'unsupported posture protocol {protocol}')
    serializer = {755: 18, 756: 18, 757: 18, 758: 18, 759: 18, 760: 18, 761: 19}.get(protocol, 21 if 766 <= protocol <= 772 else 20)
    require(len(fields) == 7 and fields[:2] == b'\0\0' and fields[3] == 6 and
            fields[5] < 128 and fields[-1] == 255, 'invalid player posture metadata')
    require(fields[4] == serializer,
            f'wrong {protocol} Pose serializer: expected {serializer}, got {fields[4]}')
    return fields[2], fields[5]


def creative(item, count, protocol=774):
    return struct.pack('>h', 36) + plain_stack(item, count, protocol)


class Player:
    def __init__(self, room, role, name, version, core=False):
        self.room, self.role, self.name = room, role, name
        directory = room.tables.get(RELEASE_PROTOCOL[version], room.tables[room.old])
        self.profile = profile_for(directory, version)
        self.protocol = p = self.profile.protocol
        self.cb, self.sb = self.profile.cb, self.profile.sb
        self.stack = room.stack.enter_context(ExitStack())
        self.path = room.out / (role + '.bin.gz')
        self.trace = self.stack.enter_context(gzip.open(self.path, 'rb' if room.replay else 'xb'))
        if room.replay:
            self.wire = ReplayWire(self.trace)
        else:
            check_status(room.port, p, room.motd)
            sock = self.stack.enter_context(socket.create_connection((LOOPBACK, room.port), timeout=8))
            self.wire = RecordedWire(sock, time.monotonic() + room.timeout, self.trace)
        self.uuid = login(self.wire, room.port, self.profile, name)
        if p >= 764:
            configure(self.wire, self.profile, known_core=version if core else None)
        else:
            require(not core, 'core packs require a CONFIG state')
            self.send('CLIENT_INFORMATION', settings(p))
        self.row = {'release': version, 'username': name, 'protocol': p, 'uuid': self.uuid, 'trace': self.path.name,
                    'core': core, 'teleports': [], 'keepalives': [], 'blocks': [], 'messages': [],
                    'recipes': [], 'chat': [], 'added': [], 'removed': [], 'updates': [], 'listed': [], 'unlisted': []}
        self.seen = set()
        self.batch = self.position = self.join = None
        self.loaded = False
        self.packets = 0
        self.entities = {}
        self.names = {}
        room.players[role] = self

    def send(self, name, body=b''):
        self.wire.send(self.sb[name], body)

    def command(self, value):
        self.wire.send(*unsigned_command(self.profile, self.room.stamp, value))

    def wait(self, condition, reason):
        self.wire.deadline = time.monotonic() + self.room.timeout
        while not condition():
            try:
                self.pump()
            except Exception as error:
                raise RuntimeError(f'{self.role}: {reason} after {self.packets} frames: {error}') from error

    def ready(self):
        self.wait(lambda: self.loaded and self.row['keepalives'] and 'hotbar' in self.row and self.batch is None,
                  'initial PLAY')
        require(self.position and self.join and self.row['sample'] == 0, 'missing player or expected flat terrain')
        require(self.join['game_mode'] == 1 and self.join['max_players'] == 3, 'wrong room fixture')
        return self

    def receive(self):
        """Allow focused mixed-version probes to inspect additional packets."""
        return self.wire.receive()

    def pump(self):
        cb, p, row = self.cb, self.protocol, self.row
        self.packets += 1
        require(self.packets <= 16384, 'PLAY budget exhausted')
        kind, data = self.receive()
        if kind == cb['DISCONNECT']:
            raise ValueError(f'PLAY disconnect {bytes(data.data[data.offset:])[:160]!r}')
        if kind == cb['LOGIN']:
            require(self.join is None, 'duplicate join')
            self.join = row['join'] = read_join(data, p)
        elif kind == cb['PLAYER_POSITION']:
            self.position, token = read_position(data, p, self.position)
            self.send('ACCEPT_TELEPORTATION', teleport_ack(p, token, self.position))
            row['teleports'].append([token, self.position])
        elif kind == cb.get('CHUNK_BATCH_START'):
            require(self.batch is None, 'nested batch')
            self.batch = 0
            data.finish()
        elif kind == cb['LEVEL_CHUNK' if p <= 756 else 'LEVEL_CHUNK_WITH_LIGHT']:
            require(p < 764 or self.batch is not None, 'unbatched terrain')
            part = read_chunk(data, p, sample_at=POINT)
            self.seen.add((part['x'], part['z']))
            if p >= 764:
                self.batch += 1
            elif (0, 0) in self.seen and len(self.seen) >= 9:
                self.loaded = True
            if 'sample_state' in part:
                row['sample'] = part['sample_state']
        elif kind == cb.get('CHUNK_BATCH_FINISHED'):
            require(self.batch == data.varint(), 'wrong batch count')
            data.finish()
            self.send('CHUNK_BATCH_RECEIVED', struct.pack('>f', 20.0))
            self.batch = None
            if not self.loaded and (0, 0) in self.seen:
                if 'PLAYER_LOADED' in self.sb:
                    self.send('PLAYER_LOADED')
                self.loaded = True
        elif kind == cb['PING']:
            self.send('PONG', bytes(data.read(4)))
            data.finish()
        elif kind == cb['KEEP_ALIVE']:
            value = data.unpack('>q')[0]
            data.finish()
            self.send('KEEP_ALIVE', struct.pack('>q', value))
            row['keepalives'].append(value)
        elif kind == cb['CONTAINER_SET_CONTENT'] and 'hotbar' not in row:
            _, slots = read_menu(data, p, 0, 46)
            row['hotbar'] = list(slots[36]) if slots[36] else None
        elif p <= 758 and kind == cb['CHAT']:
            component = json.loads(data.string())
            position = data.unpack('>B')[0]
            uid = UUID(bytes=bytes(data.read(16)))
            data.finish()
            if position == 0:
                require(component.get('translate') == 'chat.type.text' and len(component['with']) == 2,
                        'invalid legacy player chat')
                sender, message = component['with']
                require(sender.get('text') == self.names[str(uid)] and isinstance(message.get('text'), str),
                        'legacy chat identity mismatch')
                row['chat'].append([None, str(uid), message['text']])
            else:
                require(position in (1, 2) and not uid.int, 'unexpected system chat source')
                row['messages'].append(component.get('text', '') if isinstance(component, dict) else component)
        elif p <= 758 and kind == cb['BLOCK_BREAK_ACK']:
            point = bytes(data.read(8))
            state, action, accepted = data.varint(), data.varint(), boolean(data)
            data.finish()
            require(point == packed_position(p, POINT) and action == 0 and accepted and state == 0,
                    'legacy creative break result mismatch')
            row.setdefault('break_replies', []).append([state, action, accepted])
        elif kind == cb.get('SYSTEM_CHAT'):
            row['messages'].append(system_text(data, p))
        elif p == 759 and kind == cb['PLAYER_CHAT']:
            message = json.loads(data.string())
            require(isinstance(message, dict) and set(message) == {'text'} and isinstance(message['text'], str),
                    '1.19 message must be a literal component')
            if boolean(data):
                json.loads(data.string())
            require(data.varint() == 0, 'wrong chat channel')
            uid = str(UUID(bytes=bytes(data.read(16))))
            sender = json.loads(data.string()).get('text')
            require(not boolean(data) and self.names.get(uid) == sender, 'chat identity mismatch')
            timestamp, salt = data.unpack('>qq')
            require(timestamp == self.room.stamp and salt == 0 and data.varint() == 0, 'wrong unsigned chat footer')
            data.finish()
            row['chat'].append([None, uid, message['text']])
        elif kind == cb.get('PLAYER_CHAT'):
            index = data.varint() if p >= 770 else None
            if p == 760:
                require(not boolean(data), 'unexpected previous signature')
            uid = str(UUID(bytes=bytes(data.read(16))))
            require(data.varint() == 0 and (p == 760 or not boolean(data)), 'unexpected chat signature')
            text = data.string()
            if p == 760:
                require(not boolean(data), 'unexpected signed preview')
            data.read(16)
            require(data.varint() == 0, 'unexpected signed history')
            if boolean(data):
                if p < 765:
                    json.loads(data.string())
                else:
                    literal_component(data)
            require(data.varint() == 0 and data.varint() == int(p >= 766), 'wrong chat channel')
            sender = json.loads(data.string()).get('text') if p < 765 else literal_component(data)
            require(not boolean(data) and self.names.get(uid) == sender, 'chat identity mismatch')
            data.finish()
            row['chat'].append([index, uid, text])
        elif p <= 760 and kind == cb['PLAYER_INFO']:
            action = data.varint()
            for _ in range(bounded(data, 8, 'players')):
                identity = str(UUID(bytes=bytes(data.read(16))))
                if action == 4:
                    row['unlisted'].append(self.names.pop(identity))
                elif action == 1:
                    require(identity in self.names and 0 <= data.varint() <= 3, 'unexpected game mode update')
                else:
                    require(action == 0, 'unknown player list action')
                    name = data.string()
                    require(str(offline_id(name)) == identity and data.varint() == 0 and data.varint() == 1 and
                            data.varint() >= 0 and not boolean(data) and (p <= 758 or not boolean(data)),
                            'incorrect legacy player profile')
                    self.names[identity] = name
                    row['listed'].append(name)
            data.finish()
        elif kind == cb.get('PLAYER_INFO_UPDATE'):
            mask = data.unpack('>B')[0]
            for _ in range(bounded(data, 8, 'players')):
                identity = str(UUID(bytes=bytes(data.read(16))))
                if mask == 4:
                    data.varint()
                    continue
                require(mask == 0x1d, 'unknown player info update')
                name = data.string()
                require(str(offline_id(name)) == identity and data.varint() == 0 and data.varint() == 1 and
                        boolean(data), 'incorrect listed player')
                data.varint()
                self.names[identity] = name
                row['listed'].append(name)
            data.finish()
        elif kind == cb.get('PLAYER_INFO_REMOVE'):
            for _ in range(bounded(data, 8, 'departures')):
                identity = str(UUID(bytes=bytes(data.read(16))))
                row['unlisted'].append(self.names.pop(identity))
            data.finish()
        elif kind in (cb['ADD_ENTITY'], cb.get('ADD_PLAYER')):
            entity = data.varint()
            uid = str(UUID(bytes=bytes(data.read(16))))
            separate = kind == cb.get('ADD_PLAYER')
            if separate or data.varint() == PLAYER[p]:
                require(separate == (p < 764), 'incorrect player spawn packet')
                require(entity not in self.entities and uid != self.uuid, 'duplicate player entity')
                coords = list(data.unpack('>ddd'))
                if separate:
                    data.read(2)  # yaw, pitch
                    data.finish()
                self.entities[entity] = (uid, coords)
                row['added'].append([entity, uid, coords])
        elif kind == cb['SET_ENTITY_DATA'] and self.room.report.get('controls'):
            entity = data.varint()
            fields = bytes(data.read(len(data.data) - data.offset))
            # Shared flags and Pose. Unrelated mob or item metadata is
            # checked with the stock packet reader in the replay phase.
            if entity in self.entities and fields[:2] == b'\0\0' and fields[3:4] == b'\x06':
                flags, pose = read_posture(p, fields)
                row.setdefault('postures', []).append([self.entities[entity][0], flags, pose])
        elif kind in (cb['MOVE_ENTITY_POS'], cb['MOVE_ENTITY_POS_ROT']):
            entity = data.varint()
            if p >= 777:
                # A linear relative move has a zero VecDelta step count.
                require(data.varint() <= 1, 'unexpected stepped movement')
            delta = data.unpack('>hhh')
            if kind == cb['MOVE_ENTITY_POS_ROT']:
                data.read(2)
            if p < 777:
                boolean(data)
            data.finish()
            if entity in self.entities:
                uid, coords = self.entities[entity]
                new = [old + change / 4096 for old, change in zip(coords, delta)]
                self.entities[entity] = (uid, new)
                row['updates'].append([uid, new])
        elif kind == cb['REMOVE_ENTITY' if p == 755 else 'REMOVE_ENTITIES']:
            for _ in range(1 if p == 755 else bounded(data, 8192, 'removed entities')):
                entity = data.varint()
                if entity in self.entities:
                    row['removed'].append(self.entities.pop(entity)[0])
            data.finish()
        elif kind == cb['BLOCK_UPDATE']:
            location = bytes(data.read(8))
            state = data.varint()
            data.finish()
            if location == packed_position(p, POINT):
                row['blocks'].append(state)
        elif kind == cb.get('RECIPE_BOOK_ADD'):
            row['recipes'].append(bounded(data, 8192, 'recipe count'))
        elif kind == cb.get('RECIPE'):
            operation = bounded(data, 2, 'recipe action')
            settings = [boolean(data) for _ in range(8)]
            original, mapped = NAMED_RECIPES[p]
            recipes = [data.string() for _ in range(bounded(data, original, 'recipe keys'))]
            require(len(set(recipes)) == len(recipes) and all(k.startswith('minecraft:') for k in recipes),
                    'bad named recipe list')
            if not operation:
                highlights = [data.string() for _ in range(bounded(data, len(recipes), 'recipe highlights'))]
                require(set(highlights) <= set(recipes), 'highlighted a recipe not in the book')
                if self.role == 'Returning':
                    require(len(recipes) == mapped and len(highlights) == mapped - 1 and
                            set(recipes) - set(highlights) == {'minecraft:oak_planks'},
                            'old seen-recipe update lost or applied to the wrong key')
                    row['highlights'] = len(highlights)
            data.finish()
            if operation != 2:
                row['recipes'].append(len(recipes))
                if len(recipes) == mapped:
                    require({'minecraft:oak_planks', 'minecraft:chain', 'minecraft:crafting_table'} <= set(recipes)
                            and 'minecraft:iron_chain' not in recipes, 'wrong old recipe names')
                    row['named_settings'] = settings

    def close(self):
        if self.room.replay:
            require(self.trace.read(1) == b'', 'unconsumed capture')
        self.stack.close()
        if not self.room.replay:
            self.room.left(self)
        if self.protocol != 774:
            tables = self.room.tables[self.protocol]
            sections = config_sections(tables / TABLES[self.protocol][0], self.protocol)
            require(captured_config(self.path, self.protocol) == sections[self.row['core']], 'different CONFIG')
        self.row.update(chunks=len(self.seen), trace_sha256=sha256_file(self.path))


class Room:
    def __init__(self, args, stack, out, report, *, host=None):
        self.stack, self.out, self.host, self.report = stack, out, host, report
        self.replay = host is None
        self.timeout = args.timeout
        self.modern = args.modern_protocol
        self.old = args.old_protocol
        self.tables = {self.old: args.old_tables, self.modern: args.modern_tables}
        require(report['tables'] == {str(p): TABLES[p][1] for p in self.tables}, 'wrong mixed profiles')
        self.port, self.motd, self.stamp = report['port'], report['motd'], report['timestamp']
        self.nonce = report['nonce']
        self.players = {}
        self.log = out / 'host.log'

    def left(self, player):
        line = f'player registry: entity_id={player.join["entity_id"]} name="{player.name}" onJoin=registered'
        log = wait_log(self.log, line, self.host, 12)
        conn = connection(log, player.row)
        wait_log(self.log, f'[net] close conn={conn}\n', self.host, 12)
        saved = self.out / 'server/world/playerdata' / (player.uuid + '.dat')
        shutil.copy2(saved, self.out / (player.role + '.dat'))

    def check_online(self, count):
        if self.replay:
            require(self.report['online'][len(self.observed)] == count, 'wrong recorded occupancy')
        else:
            details = query(self.port, 774, 6)
            require(details['status_and_ping'], 'status failure')
            players = details['status']['players']
            require(players['online'] == count and players['max'] == 3,
                    f'wrong occupancy {players} expected {count}/3')
        self.observed.append(count)

    @staticmethod
    def posture(subject, observers):
        entity = encode_varint(subject.join['entity_id'])
        for command, flags, pose in [(0, 2, 5), (1, 0, 0), (3, 8, 0), (4, 0, 0)]:
            before = {p: len(p.row.get('postures', ())) for p in observers}
            if command < 2 and subject.protocol >= 771:
                subject.send('PLAYER_INPUT', bytes([32 if command == 0 else 0]))
            else:
                ordinal = command if subject.protocol < 771 else command - 2
                subject.send('PLAYER_COMMAND', entity + bytes([ordinal, 0]))
            for p in observers:
                expected = [subject.uuid, flags, pose]
                p.wait(lambda: expected in p.row.get('postures', ())[before[p]:], 'observer posture update')

    def run(self):
        self.observed = []
        admin = Player(self, 'Control', 'Op' + self.nonce, '1.21.11').ready()
        old = Player(self, 'Old', 'Old' + self.nonce, TARGET[self.old], core=self.old >= 766).ready()
        new = Player(self, 'New', 'New' + self.nonce, TARGET[self.modern]).ready()
        people = (admin, old, new)
        self.check_online(3)
        for p in people:
            require(p.row['hotbar'] == [1, 64] and p.position[:3] == START, 'bad starting inventory or position')
            for other in people:
                p.wait(lambda: p.names.get(other.uuid) == other.name, 'player info')
                if other != p:
                    entity = other.join['entity_id']
                    p.wait(lambda: entity in p.entities, 'other player spawn')
                    require(p.entities[entity] == (other.uuid, START), 'wrong initial entity or position')
        if self.report.get('controls'):
            self.posture(old, (admin, new))
            self.posture(admin, (old, new))
        for who, pos in [(old, [8.75, 5., 8.5]), (new, [8.5, 5., 8.875])]:
            who.send('MOVE_PLAYER_POS_ROT', struct.pack('>dddffB', *pos, 0., 0., 1))
            for p in people:
                if p != who:
                    p.wait(lambda: [who.uuid, pos] in p.row['updates'], 'peer movement')
            text = 'hello-' + who.name
            footer = b'' if who.protocol <= 758 else struct.pack('>qq', self.stamp, 0) + bytes(
                2 if who.protocol == 759 else 4 if who.protocol == 760 else 6 if who.protocol >= 770 else 5)
            who.send('CHAT', encode_string(text) + footer)
            for p in people:
                p.wait(lambda: any(m[1:] == [who.uuid, text] for m in p.row['chat']), 'chat delivery')
        for sequence, (who, other, count) in enumerate(((old, new, 3), (new, old, 6)), 1):
            who.send('SET_CREATIVE_MODE_SLOT', creative(GOLD_ITEM[who.protocol], count, who.protocol))
            place = place_stone(who.protocol, POINT)
            who.send('USE_ITEM_ON', place if who.protocol <= 758 else place[:-1] + encode_varint(sequence))
            for p in people:
                p.wait(lambda: len(p.row['blocks']) >= sequence * 2 - 1, 'block placement')
                require(p.row['blocks'][-1] == GOLD_STATE[p.protocol], 'wrong audience block ID')
            destroy = break_stone(other.protocol, POINT)
            other.send('PLAYER_ACTION', destroy if other.protocol <= 758 else destroy[:-1] + encode_varint(sequence))
            for p in people:
                p.wait(lambda: len(p.row['blocks']) >= sequence * 2, 'block destruction')
                require(p.row['blocks'][-1] == 0, 'failed to remove gold')
        if old.protocol <= 758:
            old.wait(lambda: len(old.row.get('break_replies', ())) == 1, 'legacy creative break result')
        for who in (old, new):
            before = len(admin.row['messages'])
            admin.command('recipe take ' + who.name + ' *')
            admin.wait(lambda: len(admin.row['messages']) > before, 'clear known recipes')
            admin.command('recipe give ' + who.name + ' *')
            admin.wait(lambda: any('Unlocked ' in line and who.name in line for line in admin.row['messages']),
                       'unlock full catalog')
            expected = {**{p: n for p, (_, n) in NAMED_RECIPES.items()},
                        768: 1337, 769: 1355, 770: 1358, 771: 1391,
                        772: 1391, 773: 1443}.get(who.protocol, 1458)
            who.wait(lambda: expected in who.row['recipes'], 'receive complete recipe display catalog')
        if self.report.get('controls') and old.protocol in NAMED_RECIPES:
            old.send('RECIPE_BOOK_SEEN_RECIPE', encode_string('minecraft:oak_planks'))
            old.send('RECIPE_BOOK_CHANGE_SETTINGS', b'\0\1\1')
        for p in people:
            p.command('list')
            p.wait(lambda: any(all(who.name in line for who in people) for line in p.row['messages']),
                   'three online players')
        # The unrepresentable newer item must not overwrite existing gold.
        new.send('SET_CREATIVE_MODE_SLOT', creative(UNMAPPED_ITEM[self.modern], 1))
        if self.replay:
            while new.trace.peek(1):
                new.pump()
        else:
            try:
                while True:
                    new.pump()
            except (ConnectionResetError, EOFError):
                pass
        new.close()
        self.check_online(2)
        for p in (admin, old):
            p.wait(lambda: new.uuid in p.row['removed'] and new.name in p.row['unlisted'], 'rejected peer removal')
        switched = Player(self, 'Switched', new.name, '1.21.11').ready()
        require(switched.uuid == new.uuid and switched.row['hotbar'] == [GOLD_ITEM[774], 6] and
                switched.position[:3] == [8.5, 5., 8.875], 'unsupported item changed saved data')
        self.check_online(3)
        for p in (old, admin):
            p.wait(lambda: switched.join['entity_id'] in p.entities and p.names.get(new.uuid) == new.name,
                   'same UUID returned on 774')
        switched.close()
        self.check_online(2)
        old.close()
        self.check_online(1)
        admin.wait(lambda: old.uuid in admin.row['removed'] and old.name in admin.row['unlisted'] and
                   admin.row['removed'].count(new.uuid) == 2, 'latest peer cleanup')
        if self.report.get('controls') and old.protocol in NAMED_RECIPES:
            returning = Player(self, 'Returning', old.name, TARGET[self.old]).ready()
            returning.wait(lambda: 'highlights' in returning.row, 'named recipe restoration')
            require(returning.uuid == old.uuid and returning.position[:3] == [8.75, 5., 8.5] and
                    returning.row['hotbar'] == [GOLD_ITEM[self.old], 3] and
                    returning.row.get('named_settings') == [True, True] + [False] * 6,
                    'changed older player position, stack or recipe settings')
            self.check_online(2)
            admin.wait(lambda: returning.join['entity_id'] in admin.entities, 'old client re-entry')
            returning.close()
            self.check_online(1)
            admin.wait(lambda: admin.row['removed'].count(old.uuid) == 2, 'old client cleanup after re-entry')
        admin.close()
        self.check_online(0)
        return {'sessions': {role: p.row for role, p in self.players.items()}, 'online': self.observed}


def connection(log, row):
    ref = f'player registry: entity_id={row["join"]["entity_id"]} name="{row["username"]}" onJoin=registered'
    ids = re.findall(r'\[net\] play conn=(\d+) ' + re.escape(ref), net_log(log))
    require(len(ids) == 1, f'no unique connection for {ref}')
    return ids[0]


def evidence(out, report):
    log = net_log((out / 'host.log').read_text('utf-8', errors='replace'))
    result = {}
    for role, row in report['sessions'].items():
        conn = connection(log, row)
        summary, = [line for line in log.splitlines() if line.startswith(f'[net] conn={conn} play stats:')]
        loaded = 'player_loaded=yes' if row['protocol'] >= 769 else 'player_loaded=no'
        require(row['chunks'] >= 9 and row['keepalives'] and row['teleports'] and loaded in summary,
                'incomplete PLAY')
        require(f'[net] playerdata conn={conn} save uuid={row["uuid"]} name="{row["username"]}"' in log,
                'missing player data write')
        dat = out / (role + '.dat')
        item = b'minecraft:stone' if role == 'Control' else GOLD
        stack = saved_hotbar(dat, expected_item=item)
        require(stack == {'New': 6, 'Old': 3, 'Switched': 6, 'Control': 64, 'Returning': 3}[role],
                'saved stack differs')
        if role in ('Old', 'New'):
            require(all(action + ' packets=1 applied=1 rejected=0' in summary for action in ('place', 'break')),
                    'missing authoritative gameplay')
            require(row['blocks'] == [GOLD_STATE[row['protocol']], 0] * 2, 'wrong final block observations')
        result[role] = {'connection': conn, 'saved': stack, 'position': saved_position(dat),
                        'sha256': sha256_file(dat)}
    require(result['New']['position'] == result['Switched']['position'] == [8.5, 5., 8.875] and
            result['Old']['position'] == [8.75, 5., 8.5], 'wrong saved position')
    protocol = report['sessions']['New']['protocol']
    packet = 57 if protocol >= 777 else 56
    require(f'unsupported or malformed {protocol} serverbound PLAY packet {packet}' in log,
            'missing unmapped-item rejection')
    return result


def replay(args, out, report):
    require(report['schema'] == 'astrium.direct-mixed.v1' and report['source_unchanged'] and
            report['shutdown']['exit_code'] == 0 and report['host_log'] == sha256_file(out / 'host.log'),
            'missing clean shutdown or modified host log')
    with ExitStack() as stack:
        recorded = Room(args, stack, out, report).run()
    require(recorded['sessions'] == report['sessions'] and recorded['online'] == report['online'],
            'live packets disagree with replay')
    require(evidence(out, report) == report['evidence'], 'backend evidence changed')


def stock(args, out):
    require(args.java and args.java25 and args.references, 'need JDK 21, JDK 25 and local references')
    destination = args.stock_out.resolve()
    for root in (args.old_tables, args.modern_tables, args.references, out):
        require(not destination.is_relative_to(root.resolve(strict=True)), 'output inside an input')
    destination.mkdir(parents=True)
    result = {'schema': 'astrium.direct-mixed.stock.v1', 'source': sha256_file(out / 'report.json'),
              'stock': {}, 'pass': False}
    try:
        modern = args.modern_protocol
        old = args.old_protocol
        rows = json.loads((out / 'report.json').read_text('utf-8'))['sessions']
        for p, role, release, runtime, expected in [(old, 'Old', TARGET[old], args.java, (0, 1, 1)),
                                                    (modern, 'New', TARGET[modern], args.java25, (1, 0, 1))]:
            java, version = check_java(runtime)
            traces = [out / (role + '.bin.gz')]
            if role == 'Old':
                if 'Returning' in rows:
                    traces.append(out / 'Returning.bin.gz')
                packs = int(rows['Old']['core'])
                expected = (len(traces) - packs, packs, 1)
            values = official(java, args.references, release, traces, destination, expected=expected)
            result['stock'][release] = dict(values, java=version, adapter_sha256=sha256_file(SOURCES[p]))
            print('PASS mixed', release, 'stock frames', values['frames'], 'chunks', values['chunks'], flush=True)
        result['pass'] = True
    finally:
        write_json(destination / 'report.json', result)


def run(args):
    out = args.out.resolve()
    if args.replay:
        report = json.loads((out / 'report.json').read_text('utf-8'))
        require(report['pass'], 'incomplete source')
        replay(args, out, report)
        print('PASS mixed direct offline replay')
        if args.stock_out:
            stock(args, out)
        return 0
    require(not args.stock_out, '--stock-out requires --replay')
    require(all((args.host, args.world, args.classes, args.demo)), 'need host, world, classes and demo')
    for root in (args.world, args.classes, args.demo, args.host.parent, args.old_tables, args.modern_tables):
        require(not out.is_relative_to(root.resolve(strict=True)), 'output inside an input')
    out.mkdir(parents=True, exist_ok=False)
    before = tree_snapshot(args.world)
    nonce, port = secrets.token_hex(3), free_ports()[0]
    admin, motd = 'Op' + nonce, 'Mixed' + nonce
    server = stage(args, out, admin, port, motd, max_players=3)
    require(tree_snapshot(server / 'world')['sha256_manifest'] == before['sha256_manifest'], 'copy mismatch')
    log = out / 'host.log'
    report = {'schema': 'astrium.direct-mixed.v1', 'source': before, 'nonce': nonce, 'motd': motd, 'port': port,
              'controls': bool(getattr(args, 'controls', False)),
              'timestamp': int(time.time() * 1000), 'host': sha256_file(args.host),
              'bridge': sha256_file(args.host.with_name('mcchajian_bridge.dll')),
              'tables': {str(p): TABLES[p][1] for p in (args.old_protocol, args.modern_protocol)},
              'classes': tree_snapshot(server / 'rt'), 'demo': tree_snapshot(server / 'demo'), 'pass': False}
    host = room = None
    try:
        host = start_backend(args, server, port, log, 6,
                             compatibility={args.old_protocol: args.old_tables, args.modern_protocol: args.modern_tables})
        wait_log(log, '[host] holding for ', host, args.startup_timeout)
        with ExitStack() as stack:
            room = Room(args, stack, out, report, host=host)
            report.update(room.run())
        stop_host(host, port, motd, admin, profile_for(args.old_tables, '1.21.11'))
        report['shutdown'] = stop_process(host, 'Astrium')
        host = None
        report['source_unchanged'] = tree_snapshot(args.world) == before
        report['host_log'] = sha256_file(log)
        report['evidence'] = evidence(out, report)
        replay(args, out, report)
        report['pass'] = True
        print(f'PASS simultaneous {args.old_protocol}/774/{args.modern_protocol} and matching offline replay')
        return 0
    except Exception as error:
        if room:
            report['sessions'] = {role: p.row for role, p in room.players.items()}
        report.update(error=f'{type(error).__name__}: {error}')
        raise
    finally:
        if host:
            report['cleanup'] = stop_process(host, 'Astrium')
        report['source_unchanged'] = tree_snapshot(args.world) == before
        report['pass'] &= report['source_unchanged']
        write_json(out / 'report.json', report)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for option in ('host', 'world', 'classes', 'demo'):
        parser.add_argument('--' + option, type=Path)
    parser.add_argument('--deps-cp', type=Path, default=ROOT / 'tools/codegen/deps-cp.txt')
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--old-protocol', type=int, choices=tuple(p for p in TABLES if p < 774), default=773)
    parser.add_argument('--old-tables', '--tables773', type=Path, required=True)
    parser.add_argument('--controls', action='store_true',
                        help='also observe crouch/sprint from both sides, and restore a named recipe book after re-entry')
    parser.add_argument('--modern-protocol', type=int, choices=tuple(PROFILES), default=778)
    parser.add_argument('--modern-tables', '--tables778', type=Path, required=True)
    parser.add_argument('--replay', action='store_true', help='use an existing --out without starting a host')
    parser.add_argument('--stock-out', type=Path, help='new directory for the two official codec reports')
    parser.add_argument('--java', type=Path)
    parser.add_argument('--java25', type=Path)
    parser.add_argument('--references', type=Path)
    parser.add_argument('--timeout', type=bounded_int(8, 180), default=20)
    parser.add_argument('--startup-timeout', type=bounded_int(30, 300), default=120)
    raise SystemExit(run(parser.parse_args()))
