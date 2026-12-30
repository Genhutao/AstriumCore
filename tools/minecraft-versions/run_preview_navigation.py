#!/usr/bin/env python3
"""Exercise spectator navigation on the two native, read-only loopback listeners."""
import argparse
from contextlib import contextmanager, ExitStack
import gzip
import hashlib
import json
import math
import os
from pathlib import Path
import shutil
import socket
import struct
import time
from types import SimpleNamespace

import preview_transport
from probe_release_status import query
from release_chunks import bitset, read_chunk, require
from release_wire import (RecordedWire, ReplayWire, login, login_start, read_join, read_position,
                          settings, system_text, teleport_ack, unsigned_command)
from run_play393_dual import bounded_int, start_process, stop_process, write_json
from run_release_play import free_ports, wait_log
from test_native_778 import BUNDLE_FILES, BUNDLE_SHA256, CORE_PACK, TERRAIN_FILE, TERRAIN_SHA256
from test_native_778_roam import Pose, Probe, Wire, file_hash, snapshot, teleport
from viaproxy import LOOPBACK, MAX_FRAME, Payload, Wire as RawWire, encode_string, encode_varint

HELP = 'Use /preview where | mark | back | spawn | clear'
WAIT = 'Preview is loading. Try again after terrain and position sync.'
EMPTY = 'No preview mark.'
CLEAR = 'Preview mark cleared.'
VERSIONS = {340: '1.12.2', 393: '1.13', 401: '1.13.1', 404: '1.13.2',
            477: '1.14', 480: '1.14.1', 485: '1.14.2', 490: '1.14.3', 498: '1.14.4',
            573: '1.15', 575: '1.15.1', 578: '1.15.2',
            735: '1.16', 736: '1.16.1', 751: '1.16.2', 753: '1.16.3', 754: '1.16.5',
            755: '1.17', 756: '1.17.1', 757: '1.18.1', 758: '1.18.2',
            759: '1.19', 760: '1.19.2', 761: '1.19.3', 762: '1.19.4', 763: '1.20.1',
            764: '1.20.2', 765: '1.20.4', 766: '1.20.6', 767: '1.21.1',
            768: '1.21.3', 769: '1.21.4', 770: '1.21.5', 771: '1.21.6', 772: '1.21.8',
            773: '1.21.10', 774: '1.21.11', 775: '26.1.2', 776: '26.2', 777: '26.3'}
RELEASES = {version: p for p, version in VERSIONS.items()} | {
    '1.16.4': 754, '1.18': 757, '1.19.1': 760, '1.20': 763, '1.20.3': 765,
    '1.20.5': 766, '1.21': 767, '1.21.2': 768, '1.21.7': 772, '1.21.9': 773,
    '26.1': 775, '26.1.1': 775}


def coordinates(pose):
    cx, cz = pose.center
    return f'x={pose.x:.3f} y={pose.y:.3f} z={pose.z:.3f} chunk=({cx},{cz})'


def marked(pose):
    return 'Preview mark saved for one hour. ' + coordinates(pose)


def destination(action, pose):
    prefix = 'Preview mark ' if action == 'back' else 'Preview spawn '
    return prefix + coordinates(pose)


def status(port, protocol, count, *, capacity=None):
    if capacity is None:
        capacity = 2 if protocol == 778 else 1
    deadline = time.monotonic() + 5
    while True:
        result = query(port, protocol, 5)
        require(result['status_and_ping'] and result['advertised_protocol'] == protocol,
                f'native {protocol} STATUS or PONG failed')
        require(result['status']['version']['name'] == VERSIONS.get(protocol, '26.4'),
                'incorrect native release name')
        players = result['status']['players']
        require(players['max'] == capacity, 'wrong preview capacity')
        if players['online'] == count:
            return
        require(time.monotonic() < deadline, f'native {protocol}: expected {count} online')
        time.sleep(.04)


class Modern(Probe):
    """Reuse the direct stock 26.4 login and exact cache-diff checker."""

    def reply(self, operation, expected):
        body, frame = self.wire.expect(0x7d, play=True)
        actual = system_text(Payload(body), 778)
        require(actual == expected, f'{operation}: expected {expected!r}, received {actual!r}')
        self.record('system_message', operation=operation, text=actual, frame=frame.hex())

    def send_command(self, operation):
        command = ('preview ' + operation).strip()
        self.wire.send(b'\x07' + encode_string(command))

    def message(self, operation, expected):
        self.send_command(operation)
        self.reply(operation, expected)

    def where(self):
        self.message('where', 'Preview ' + coordinates(self.pose))

    def jump(self, operation, pose):
        self.send_command(operation)
        ident, actual, raw = teleport(self.wire)
        require(ident == self.teleport_id + 1 and actual == pose,
                f'{operation}: wrong teleport {ident}, {actual} != {pose}')
        self.teleport_id = ident
        self.record('navigation', operation=operation, pose=actual.__dict__, frame=raw)
        self.reply(operation, destination(operation, pose))
        if actual.center != self.center:
            self.update(actual, operation, navigation=True)
        self.pose = actual
        # Neither pending teleport nor terrain acknowledgement may be bypassed.
        self.message('mark', WAIT)
        self.wire.send(actual.ack(ident))
        if self.batch_open:
            self.message('back', WAIT)
            self.ack(operation)
        self.where()


@contextmanager
def modern_login(port, name, evidence, root, matched):
    with socket.create_connection((LOOPBACK, port), timeout=6) as sock:
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        probe = Modern(Wire(sock), port, evidence['events'], evidence['chunks'],
                       root / 'frames', name, .12)
        probe.begin_login()
        probe.begin_config()
        pack = b'\x01' + CORE_PACK if matched else b'\x00'
        bundle = (root / 'registry' / BUNDLE_FILES[0 if matched else 1]).read_bytes()
        probe.finish_config_offer(pack, bundle)
        probe.enter_play(bundle)
        probe.message('mark', WAIT)
        probe.ack('spawn')
        probe.where()
        yield probe
        probe.wire.close_gracefully()
        probe.record('closed', keepalives=probe.wire.keepalives, batch_in_flight=probe.batch_open)


def check_modern(port, root, evidence, oracle):
    (root / 'frames').mkdir()
    status(port, 778, 0)
    with modern_login(port, 'PreviewB', evidence, root, False) as b:
        b.message('', HELP)
        b.message('back', EMPTY)
        other = b.aim(0, 0, ox=7.75, oz=3.25, yaw=-28.5, pitch=12.25)
        b.move(other, 'independent second profile')
        b.pose = other
        b.message('mark', marked(other))
        with modern_login(port, 'PreviewA', evidence, root, True) as a:
            status(port, 778, 2)
            a.message('back', EMPTY)
            a.message('mark', marked(a.spawn))
            for i in range(1, 6):
                a.step(a.aim(i, i), 'diagonal trip to the saved envelope')
            edge = a.pose
            a.message('mark', marked(edge))
            a.jump('spawn', a.spawn)  # no overlap, all 25 chunks replaced
            for i in range(1, 3):
                a.step(a.aim(i, i), 'partial overlap')
            a.jump('back', edge)  # 2x2 overlap, 21 enter and 21 leave
            a.correct(a.aim(6, 5), 'outside the cached envelope after a jump')
            a.where()
            b.jump('back', other)
        status(port, 778, 1)
        with modern_login(port, 'PreviewA', evidence, root, False) as again:
            again.jump('back', edge)
            again.message('clear', CLEAR)
            again.message('back', EMPTY)
            again.jump('spawn', again.spawn)
            b.jump('back', other)
        status(port, 778, 1)
    status(port, 778, 0)
    with modern_login(port, 'PreviewA', evidence, root, True) as cleared:
        cleared.message('back', EMPTY)
        cleared.message('unknown', HELP)
    status(port, 778, 0)
    verify_modern_chunks(root, evidence, oracle)


def verify_modern_chunks(root, evidence, oracle):
    reference = json.loads((oracle / 'result.json').read_text(encoding='utf-8'))
    require(reference['passed'] and reference['world_unchanged'] and
            reference['world_files_before'] == evidence['world_before'] and
            reference['stock_comparison'].startswith('PASS stock Mojang 26.4 roaming chunks'),
            'world does not match previously checked stock 26.4 evidence')
    for name, row in evidence['chunks'].items():
        require(row['sha256'] == reference['chunks'][name]['sha256'] and
                (root / 'frames' / name).read_bytes() == (oracle / 'frames' / name).read_bytes(),
                f'{name}: changed terrain relative to stock-checked reference')
    evidence['stock_reference_matches'] = len(evidence['chunks'])
    evidence['oracle'] = str(oracle.resolve())


def stored_legacy_chunks(world):
    positions = set()
    for region in (world / 'region').glob('r.*.*.mca'):
        _, x, z = region.stem.split('.')
        with region.open('rb') as stream:
            for index, offset in enumerate(struct.unpack('>1024I', stream.read(4096))):
                if offset:
                    positions.add((int(x) * 32 + index % 32, int(z) * 32 + index // 32))
    return positions


def legacy_window(center, stored, radius=2):
    x, z = center
    span = range(-radius, radius + 1)
    return {(x + i, z + j) for i in span for j in span} & stored


def legacy_profile(protocol, *, building=False):
    require(protocol in VERSIONS or (building and protocol == 778), 'unknown legacy protocol')
    if protocol == 340:
        return SimpleNamespace(protocol=340, join=0x23, position=0x2f, chunk=0x20, forget=0x1d,
                               chat=0x0f, heartbeat=0x1f, reply=0x0b, move=0x0e,
                               controls=(0x46, 0x2c, 0x47))
    if protocol == 778:
        return SimpleNamespace(protocol=778, join=0x33, position=0x4a, chunk=0x2f, forget=0x27,
                               chat=0x7d, heartbeat=0x2e, reply=0x1c, move=0x1f,
                               controls=(0x64, 0x42, 0x74, 0x0b, 0x62, 0x28), center=0x61,
                               features=0x0d, batch_reply=0x0b, sb={'CHAT_COMMAND': 0x07}, player_loaded=0x2c)
    if protocol >= 775:
        late = int(protocol >= 777)
        return SimpleNamespace(protocol=protocol, join=0x31 + late, position=0x48 + late,
                               chunk=0x2d + late, forget=0x25 + late, chat=0x7c if late else 0x79,
                               heartbeat=0x2c + late, reply=0x1c, move=0x1f,
                               controls=(0x61 + 2 * late, 0x40 + late, 0x71 + 2 * late,
                                         0x0a, 0x5f + 2 * late, 0x26 + late),
                               center=0x5e + 2 * late, features=0x0c + late, batch_reply=0x0b,
                               sb={'CHAT_COMMAND': 0x07}, player_loaded=0x2c)
    if protocol >= 773:
        return SimpleNamespace(protocol=protocol, join=0x30, position=0x46, chunk=0x2c, forget=0x25,
                               chat=0x77, heartbeat=0x2b, reply=0x1b, move=0x1e,
                               controls=(0x5f, 0x3e, 0x6f, 0x0a, 0x5d, 0x26), center=0x5c,
                               features=0x0c, batch_reply=0x0a, sb={'CHAT_COMMAND': 0x06},
                               player_loaded=0x2b)
    if protocol >= 770:
        extra = int(protocol >= 771)
        return SimpleNamespace(protocol=protocol, join=0x2b, position=0x41, chunk=0x27, forget=0x21,
                               chat=0x72, heartbeat=0x26, reply=0x1a + extra, move=0x1d + extra,
                               controls=(0x5a, 0x39, 0x6a, 0x0a, 0x58, 0x22), center=0x57,
                               features=0x0c, batch_reply=9 + extra, sb={'CHAT_COMMAND': 5 + extra},
                               player_loaded=0x2a + extra)
    if protocol >= 768:
        return SimpleNamespace(protocol=protocol, join=0x2c, position=0x42, chunk=0x28, forget=0x22,
                               chat=0x73, heartbeat=0x27, reply=0x1a, move=0x1d,
                               controls=(0x5b, 0x3a, 0x6b, 0x0b, 0x59, 0x23), center=0x58,
                               features=0x0c, batch_reply=9, sb={'CHAT_COMMAND': 0x05},
                               player_loaded=0x2a if protocol >= 769 else None)
    if protocol >= 766:
        return SimpleNamespace(protocol=protocol, join=0x2b, position=0x40, chunk=0x27, forget=0x21,
                               chat=0x6c, heartbeat=0x26, reply=0x18, move=0x1b,
                               controls=(0x56, 0x38, 0x64, 0x0b, 0x55, 0x22), center=0x54,
                               features=0x0c, batch_reply=8, sb={'CHAT_COMMAND': 0x04})
    if protocol >= 764:
        new = int(protocol == 765)
        controls = (0x52 + new * 2, 0x36, 0x60 + new * 2, 0x0b, 0x51 + new * 2)
        return SimpleNamespace(protocol=protocol, join=0x29, position=0x3e, chunk=0x25, forget=0x1f,
                               chat=0x67 + new * 2, heartbeat=0x24, reply=0x14 + new, move=0x17 + new,
                               controls=controls + ((0x20,) if new else ()), center=0x50 + new * 2,
                               features=7 + new, batch_reply=7, sb={'CHAT_COMMAND': 0x04})
    if protocol >= 762:
        return SimpleNamespace(protocol=protocol, join=0x28, position=0x3c, chunk=0x24, forget=0x1e,
                               chat=0x64, heartbeat=0x23, reply=0x12, move=0x15,
                               controls=(0x50, 0x34, 0x5e, 0x0c, 0x4f),
                               center=0x4e, light=0x27, sb={'CHAT_COMMAND': 0x04})
    if protocol == 761:
        return SimpleNamespace(protocol=protocol, join=0x24, position=0x38, chunk=0x20, forget=0x1b,
                               chat=0x60, heartbeat=0x1f, reply=0x11, move=0x14,
                               controls=(0x4c, 0x30, 0x5a, 0x0b, 0x4b),
                               center=0x4a, light=0x23, sb={'CHAT_COMMAND': 0x04})
    if protocol == 760:
        return SimpleNamespace(protocol=protocol, join=0x25, position=0x39, chunk=0x21, forget=0x1c,
                               chat=0x62, heartbeat=0x20, reply=0x12, move=0x15,
                               controls=(0x4d, 0x31, 0x5c, 0x0b, 0x4c),
                               center=0x4b, light=0x24, sb={'CHAT_COMMAND': 0x04})
    if protocol == 759:
        return SimpleNamespace(protocol=protocol, join=0x23, position=0x36, chunk=0x1f, forget=0x1a,
                               chat=0x5f, heartbeat=0x1e, reply=0x11, move=0x14,
                               controls=(0x4a, 0x2f, 0x59, 0x0b, 0x49),
                               center=0x48, light=0x22, sb={'CHAT_COMMAND': 0x03})
    if protocol >= 755:
        return SimpleNamespace(protocol=protocol, join=0x26, position=0x38, chunk=0x22, forget=0x1d,
                               chat=0x0f, heartbeat=0x21, reply=0x0f, move=0x12,
                               controls=(0x4b, 0x32, 0x59 if protocol >= 757 else 0x58, 0x0e, 0x4a),
                               center=0x49, light=0x25)
    if protocol >= 735:
        delta = int(protocol >= 751)
        return SimpleNamespace(protocol=protocol, join=0x25 - delta, position=0x35 - delta,
                               chunk=0x21 - delta, forget=0x1d - delta, chat=0x0e,
                               heartbeat=0x20 - delta, reply=0x10, move=0x13,
                               controls=(0x42, 0x31 - delta, 0x4e, 0x0d, 0x41),
                               center=0x40, light=0x24 - delta)
    if protocol >= 573:
        return SimpleNamespace(protocol=protocol, join=0x26, position=0x36, chunk=0x22, forget=0x1e,
                               chat=0x0f, heartbeat=0x21, reply=0x0f, move=0x12,
                               controls=(0x4e, 0x32, 0x4f, 0x0e, 0x42), center=0x41, light=0x25)
    if protocol >= 477:
        return SimpleNamespace(protocol=protocol, join=0x25, position=0x35, chunk=0x21, forget=0x1d,
                               chat=0x0e, heartbeat=0x20, reply=0x0f, move=0x12,
                               controls=(0x4d, 0x31, 0x4e, 0x0d, 0x41), center=0x40, light=0x24)
    return SimpleNamespace(protocol=protocol, join=0x25, position=0x32, chunk=0x22, forget=0x1f,
                           chat=0x0e, heartbeat=0x21, reply=0x0e, move=0x11,
                           controls=(0x49, 0x2e, 0x4a))


def preview_registry(data, *, named=True):
    """Decode bounded, named NBT for the single-dimension 1.16+ preview."""
    def text():
        length = data.unpack('>H')[0]
        require(length <= 256, 'oversized registry identifier')
        return bytes(data.read(length)).decode('ascii')

    def compound(depth):
        require(depth <= 6, 'preview registry too deep')
        fields = {}
        for _ in range(32):
            kind = data.read(1)[0]
            if kind == 0:
                return fields
            key = text()
            require(key not in fields, 'duplicate preview registry field')
            if kind in (1, 3, 5, 6):
                value = data.unpack({1: '>b', 3: '>i', 5: '>f', 6: '>d'}[kind])[0]
            elif kind == 8:
                value = text()
            elif kind == 9:
                item, count = data.unpack('>BI')
                require(count <= 64 and (item in (8, 10) or (item == 0 and count == 0)),
                        'invalid registry list')
                value = [compound(depth + 1) if item == 10 else text() for _ in range(count)]
            elif kind == 10:
                value = compound(depth + 1)
            else:
                raise ValueError(f'unexpected preview registry tag {kind}')
            fields[key] = value
        raise ValueError('preview registry field budget exhausted')
    require(data.read(3 if named else 1) == (b'\x0a\0\0' if named else b'\x0a'),
            'missing preview registry compound')
    return compound(0)


def check_dimension_join(data, protocol, configured=None, *, radius=2, simulation=2, game_mode=3, capacity=1):
    data.read(4)  # entity id
    modern = protocol >= 751
    if protocol >= 764:
        require(data.read(1) == b'\0' and configured is not None, 'wrong configured world')
    else:
        require(data.read(3 if modern else 2) == (bytes((0, game_mode, 255)) if modern else bytes((game_mode, 0))),
                'wrong preview mode or previous mode')
    name = 'minecraft:overworld'
    require(data.varint() == 1 and data.string() == name, 'expected a single saved Overworld')
    if protocol >= 764:
        require(data.read(6) == bytes((capacity, radius, simulation, 0, 1, 0)), 'wrong view or simulation distance')
        registry = configured
    else:
        registry = preview_registry(data)
    if modern:
        expected = {'minecraft:dimension_type', 'minecraft:worldgen/biome'}
        if protocol >= 759:
            expected.add('minecraft:chat_type')
        if protocol >= 762:
            expected.update(('minecraft:damage_type', 'minecraft:trim_pattern', 'minecraft:trim_material'))
        if protocol >= 766:
            expected.update(('minecraft:wolf_variant', 'minecraft:banner_pattern'))
        if protocol >= 767:
            expected.update(('minecraft:painting_variant', 'minecraft:enchantment', 'minecraft:jukebox_song'))
        if protocol >= 768:
            expected.add('minecraft:instrument')
        if protocol >= 770:
            expected.update('minecraft:' + key for key in (
                'wolf_sound_variant', 'pig_variant', 'frog_variant', 'cat_variant',
                'cow_variant', 'chicken_variant', 'test_environment', 'test_instance'))
        if protocol >= 771:
            expected.add('minecraft:dialog')
        if protocol >= 774:
            expected.update(('minecraft:timeline', 'minecraft:zombie_nautilus_variant'))
        if protocol >= 775:
            expected.add('minecraft:world_clock')
            expected.update('minecraft:' + kind + '_sound_variant' for kind in ('cat', 'pig', 'cow', 'chicken'))
        if protocol >= 776:
            expected.add('minecraft:sulfur_cube_archetype')
        if protocol >= 777:
            expected.update(('minecraft:block_transformer', 'minecraft:decorated_pot_pattern',
                             'minecraft:worldgen/block_state_provider'))
        if protocol >= 778:
            expected.update(('minecraft:block_sound_set', 'minecraft:dispense_behavior'))
        require(set(registry) == expected, 'wrong preview registry set')
        require(all(k == v['type'] for k, v in registry.items()), 'wrong registry type')

        def element(key, entry, ident):
            group = registry[key]
            require(len(group['value']) == 1, 'expected one registry entry')
            member = group['value'][0]
            require(group['type'] == key and member['name'] == entry and member['id'] == ident,
                    'wrong preview registry member')
            return member['element']
        dimension = element('minecraft:dimension_type', name, 0)
        if protocol >= 759:
            selected = data.varint() == 0 if protocol >= 766 else data.string() == name
            require(selected and dimension['monster_spawn_light_level'] == 7 and
                    dimension['monster_spawn_block_light_limit'] == 0, 'wrong named dimension')
            if protocol == 759:
                system = element('minecraft:chat_type', 'minecraft:system', 1)
                require(system == {'chat': {}, 'narration': {'priority': 'system'}},
                        'invalid 1.19 system channel')
            else:
                chat = element('minecraft:chat_type', 'minecraft:chat', 0)
                for key, suffix in (('chat', ''), ('narration', '.narrate')):
                    require(chat[key] == {'translation_key': 'chat.type.text' + suffix,
                                          'parameters': ['sender', 'content']},
                            'wrong chat decoration')
        else:
            require(preview_registry(data) == dimension, 'wrong selected dimension')
        if protocol >= 762:
            require(not registry['minecraft:trim_pattern']['value'] and
                    not registry['minecraft:trim_material']['value'], 'unexpected spectator trims')
            damage = registry['minecraft:damage_type']['value']
            keys = [item['name'] for item in damage]
            count = 49 if protocol >= 768 else {762: 42, 766: 45, 767: 47}.get(protocol, 44)
            if protocol >= 774:
                count += 1
            if protocol >= 776:
                count += 1
            require(len(keys) == count and keys == sorted(set(keys)) and
                    all(key.startswith('minecraft:') for key in keys), 'wrong damage type keys')
            for key in ('minecraft:outside_border', 'minecraft:generic_kill'):
                require((key in keys) == (protocol >= 763), 'wrong damage type revision')
            for key in ('minecraft:campfire', 'minecraft:wind_charge'):
                require((key in keys) == (protocol >= 767), 'wrong 1.21 damage types')
            for key in ('minecraft:ender_pearl', 'minecraft:mace_smash'):
                require((key in keys) == (protocol >= 768), 'wrong 1.21.2 damage types')
            require(('minecraft:spit' in keys) == (protocol >= 766), 'wrong 1.20.5 damage type')
            require(('minecraft:spear' in keys) == (protocol >= 774), 'wrong 1.21.11 damage type')
            require(('minecraft:sulfur_cube_hot' in keys) == (protocol >= 776), 'wrong 26.2 damage type')
            for idx, item in enumerate(damage):
                require(item['id'] == idx and item['element'] == {
                    'message_id': 'generic', 'exhaustion': 0.0, 'scaling': 'never'},
                    'unexpected spectator damage type')
        require(dimension['coordinate_scale'] == 1, 'wrong Overworld coordinate scale')
        if protocol >= 774:
            require(dimension['timelines'] == [] and not registry['minecraft:timeline']['value'],
                    'unexpected timeline in a static preview')
            require(dimension['attributes'] == {'minecraft:visual/fog_color': '#c0d8ff',
                                                 'minecraft:visual/sky_color': '#78a7ff'},
                    'wrong Overworld visual attributes')
            element('minecraft:zombie_nautilus_variant', 'minecraft:temperate', 0)
            if protocol >= 775:
                clocks = registry['minecraft:world_clock']['value']
                require(clocks == [{'name': 'minecraft:' + key, 'id': i, 'element': {}}
                                   for i, key in enumerate(('overworld', 'the_end'))],
                        'wrong world clock IDs')
                require(dimension['default_clock'] == name and dimension['has_ender_dragon_fight'] == 0,
                        'wrong Overworld clock or dragon fight flag')
        else:
            require(dimension['effects'] == name, 'wrong Overworld effects')
        if protocol >= 766:
            wolf = element('minecraft:wolf_variant', 'minecraft:pale', 0)
            if protocol >= 770:
                require(set(wolf['assets']) == {'tame', 'angry', 'wild'}, 'wrong wolf assets')
                sounds = element('minecraft:wolf_sound_variant', 'minecraft:classic', 0)
                if protocol >= 775:
                    require(set(wolf['baby_assets']) == set(wolf['assets']), 'missing wolf juvenile assets')
                    for animal, count in (('wolf', 7), ('cat', 9), ('pig', 5), ('chicken', 4), ('cow', 4)):
                        group = element('minecraft:' + animal + '_sound_variant', 'minecraft:classic', 0)
                        if animal == 'cow':
                            require(len(group) == count, 'wrong cow sound count')
                        else:
                            require(len(group['adult_sounds']) == len(group['baby_sounds']) == count,
                                    'wrong adult and juvenile sound counts')
                else:
                    require(len(sounds) == 6, 'wrong wolf sound count')
                for key in ('pig', 'frog', 'cow', 'chicken'):
                    element('minecraft:' + key + '_variant', 'minecraft:temperate', 0)
                element('minecraft:cat_variant', 'minecraft:tabby', 0)
            else:
                require(wolf['biomes'] == 'minecraft:plains', 'wolf variant references an unregistered biome')
            element('minecraft:banner_pattern', 'minecraft:base', 0)
        if protocol >= 767:
            element('minecraft:painting_variant', 'minecraft:kebab', 0)
        plains = element('minecraft:worldgen/biome', 'minecraft:plains', 0 if protocol >= 766 else 1)
        require(plains.get('category') == ('plains' if protocol < 759 else None) and
                plains.get('precipitation') == ('rain' if protocol < 762 else None) and
                plains.get('has_precipitation') == (1 if protocol >= 762 else None),
                'wrong projected biome')
        if protocol >= 774:
            require(plains['effects'] == {'water_color': '#3f76e4'} and
                    plains['attributes'] == {'minecraft:visual/sky_color': '#78a7ff'},
                    'wrong projected biome attributes')
        else:
            require(set(plains['effects']) == {'fog_color', 'water_fog_color', 'water_color', 'sky_color'},
                    'wrong projected biome effects')
        require(('depth' in plains and 'scale' in plains) == (protocol < 757),
                'wrong projected biome terrain fields')
    else:
        dimension = registry['dimension'][0]
        require(dimension['name'] == name and data.string() == name and dimension['shrunk'] == 0,
                'wrong 1.16 dimension type')
    require(dimension['logical_height'] == 256 and dimension['has_skylight'] == 1 and
            dimension['has_ceiling'] == 0, 'wrong Overworld properties')
    if protocol < 774:
        require(dimension['natural'] == 1 and dimension['ultrawarm'] == 0, 'wrong Overworld flags')
    else:
        require(set(dimension).isdisjoint(('natural', 'ultrawarm', 'bed_works', 'effects')),
                'obsolete Overworld flags')
    if protocol >= 755:
        require(dimension['height'] == 256 and dimension['min_y'] == 0,
                'dimension does not match saved vertical range')
    prefix = '#' if protocol >= 758 else ''
    infiniburn = (['minecraft:netherrack', 'minecraft:magma_block'] if protocol >= 776 else
                  prefix + 'minecraft:infiniburn_overworld')
    require(dimension['infiniburn'] == infiniburn, 'wrong dimension infiniburn selection')
    if protocol >= 764:
        mode = bytes((game_mode, 0 if protocol >= 777 else 255))
        fields = (bytes(8) if protocol < 778 else b'') + mode + (b'\0' if protocol < 778 else b'') + b'\1\0\0'
        require(data.string() == name and data.read(len(fields)) == fields,
                'wrong configured player or world settings')
        if protocol >= 768:
            require(data.varint() == 63, 'wrong sea level')
        if protocol >= 776:
            require(data.read(1) == b'\0', 'unexpected online mode in a local preview')
        if protocol >= 766:
            require(data.read(1) == b'\0', 'unexpected secure chat flag')
        data.finish()
        return
    tail = bytes((capacity, radius)) + (bytes([simulation]) if protocol >= 757 else b'') + b'\0\x01\0\x01'
    if protocol >= 759:
        tail += b'\0'  # no previous death location
    if protocol >= 763:
        tail += b'\0'  # no portal cooldown
    require(data.string() == name and data.read(8) == bytes(8) and
            data.read(len(tail)) == tail, 'wrong preview world settings')
    data.finish()


def check_heightmaps(data, padded=False, *, named=True, typed=False):
    if typed:
        names = {1, 4, 5}
        require(data.varint() == len(names), 'wrong typed heightmap count')
    else:
        require(data.read(3 if named else 1) == (b'\x0a\0\0' if named else b'\x0a'),
                'expected heightmap compound')
        names = {b'WORLD_SURFACE', b'MOTION_BLOCKING'}
    while names:
        if typed:
            name, length = data.varint(), data.varint()
        else:
            require(data.read(1) == b'\x0c', 'heightmap must be a long array')
            name = bytes(data.read(data.unpack('>H')[0]))
            length = data.unpack('>I')[0]
        count = 37 if padded else 36
        require(name in names and length == count, 'wrong heightmap name or length')
        names.remove(name)
        words = data.unpack(f'>{count}Q')
        if padded:
            require(all(word >> 63 == 0 for word in words) and words[-1] >> 36 == 0,
                    'nonzero heightmap padding')
        packed = sum(word << ((63 if padded else 64) * i) for i, word in enumerate(words))
        require(all((packed >> (9 * i)) & 511 == 4 for i in range(256)), 'wrong flat height')
    if not typed:
        require(data.read(1) == b'\0', 'unexpected trailing heightmap')


def chunk_pair(data):
    def signed(word):
        return word - (1 << 32) if word >= 1 << 31 else word
    return signed(data.varint()), signed(data.varint())


def check_light(data, point, protocol=477):
    if point is not None:
        require(chunk_pair(data) == point, 'light does not follow its terrain chunk')
    if 735 <= protocol < 763:
        require(data.read(1) == b'\x01', 'wrong edge-light trust flag')
    masks = [bitset(data, 18, byte_array=protocol >= 777) if protocol >= 755 else data.varint()
             for _ in range(4)]
    require(masks == [0x3fffe, 0, 1, 0x3ffff], 'wrong light masks')
    if protocol >= 755:
        require(data.varint() == 17, 'wrong sky-light array count')
    for y in range(17):
        sky = bytes(512) + b'\xff' * 1536 if y == 0 else b'\xff' * 2048
        require(data.varint() == 2048 and data.read(2048) == sky, f'wrong sky light for y={y}')
    if protocol >= 755:
        require(data.varint() == 0, 'unexpected block-light arrays')
    data.finish()


def check_flat(chunk_body, protocol):
    """Verify every projected 1.12.2 fixture block and biome entry."""
    data = Payload(chunk_body)
    data.read(8)
    if protocol < 755:
        require(data.read(1) == b'\x01', 'expected full flat chunk')
    if 735 <= protocol < 751:
        require(data.read(1) == b'\x01', 'expected 1.16 cache replacement')
    if protocol < 757:
        mask = bitset(data, 16) if protocol >= 755 else data.varint()
        require(mask == 1, 'expected one complete flat section')
    if protocol >= 477:
        check_heightmaps(data, padded=protocol >= 735, named=protocol < 764, typed=protocol >= 770)
    if 751 <= protocol < 757:
        require(data.varint() == 1024 and data.read(1024) == b'\x01' * 1024, 'wrong biome registry IDs')
    elif 573 <= protocol < 751:
        require(data.read(4096) == struct.pack('>i', 1) * 1024, 'wrong flat biome volume')
    sections = Payload(data.read(data.varint()))
    if protocol >= 477:
        require(sections.unpack('>H')[0] == 1024, 'wrong flat non-air count')
    if protocol >= 775:
        require(sections.unpack('>H')[0] == 0, 'unexpected fluid in the flat sample')
    require(sections.read(1) == b'\x04' and sections.varint() == 4, 'wrong flat palette width')
    palette = [sections.varint() for _ in range(4)]
    if protocol < 770:
        require(sections.varint() == 256, 'wrong packed state word count')
    bedrock, dirt, grass = (112, 48, 32) if protocol == 340 else (33, 10, 9)
    if protocol >= 759:
        bedrock = 74 if protocol <= 760 else 76 if protocol == 761 else 79 if protocol < 768 else 85
    if protocol >= 777:
        bedrock = 88
    layers = (bedrock, dirt, dirt, grass, *([0] * 12))
    require(set(palette) == set(layers), f'wrong {protocol} flat states {palette}')
    for y, state in enumerate(layers):
        index = palette.index(state)
        require(sections.read(128) == bytes([index * 17]) * 128,
                f'wrong mapped flat block at y={y}')
    if protocol < 477:
        require(sections.read(4096) == bytes(2560) + b'\xff' * 1536, 'wrong inline light')
    if protocol < 573:
        plains = b'\x01' if protocol == 340 else struct.pack('>i', 1)
        require(sections.read(256 * len(plains)) == plains * 256, 'wrong flat plains biome')
    elif protocol >= 757:
        plains = bytes(2 if protocol >= 770 else 3) if protocol >= 766 else b'\0\x01\0'
        require(sections.read(len(plains)) == plains, 'expected plains in lowest section')
        air = bytes(6 if protocol >= 775 else 4 if protocol >= 770 else 5) + plains
        for y in range(1, 16):
            require(sections.read(len(air)) == air,
                    f'wrong implicit air or biome for section {y}')
    sections.finish()
    require(data.varint() == 0, 'flat fixture contains block entities')
    if protocol >= 757:
        check_light(data, None, protocol)
    data.finish()


class Legacy:
    """Observe navigation of a sparse legacy save through a selected protocol."""
    game_mode = 3
    moving_window = False

    def extra(self, kind, data):
        return False

    def __init__(self, wire, port, name, stored, protocol, timestamp, claimed_id,
                 *, server_view=2, config_views=(2,), initial_view=2, capacity=1):
        self.wire, self.stored = wire, stored
        self.capacity = capacity
        self.server_view, self.config_views, self.radius = server_view, config_views, initial_view
        self.profile = legacy_profile(protocol, building=self.game_mode == 1)
        self.timestamp = timestamp
        self.login_id = login(wire, port, self.profile, name, claimed_id=claimed_id)
        self.session_id = None
        if protocol >= 776:
            self.session_id = str(wire.server_session_id)
            require(wire.server_session_id.version == 4 and self.session_id != self.login_id,
                    'expected an independent per-login session ID')
        self.configured = self.configure() if protocol >= 764 else None
        self.batches = []
        self.held_batch = False
        self.events, self.chunks, self.view = [], {}, set()
        self.keepalives = []
        self.center, self.lights = None, 0
        self.controls = set()
        self.pose, self.join, self.tid = None, None, 0
        self.receive(initial=True)
        self.spawn = self.pose
        self.message('mark', WAIT)
        self.ack()
        if protocol >= 764:
            require(self.held_batch, 'expected an outstanding final terrain batch')
            self.message('mark', WAIT)  # position confirmed, terrain still outstanding
            self.ack_batch()
            self.held_batch = False
        if protocol >= 769:
            self.message('mark', WAIT)  # all terrain acknowledged, Player Loaded still pending
            self.wire.send(self.profile.player_loaded)
        self.where()

    def configure(self):
        for radius in self.config_views:
            self.wire.send(0, settings(self.profile.protocol, view=radius))
        features = self.profile.features
        if self.profile.protocol >= 766:
            return self.configure_split()
        for expected in (features, 5, features + 1, 2):
            kind, data = self.wire.receive()
            require(kind == expected, f'wrong preview configuration packet {kind:#x}')
            if kind == features:
                require(data.varint() == 1 and data.string() == 'minecraft:vanilla',
                        'wrong preview enabled features')
            elif kind == 5:
                registry = preview_registry(data, named=False)
            elif kind == features + 1:
                require(data.varint() == 0, 'unexpected preview tag collections')
            data.finish()
        self.wire.send(2)
        return registry

    def configure_split(self):
        kind, data = self.wire.receive()
        require(kind == self.profile.features and data.varint() == 1 and
                data.string() == 'minecraft:vanilla', 'expected enabled features')
        data.finish()
        kind, data = self.wire.receive()
        require(kind == self.profile.features + 2 and data.varint() == 0, 'expected an empty known packs offer')
        data.finish()
        self.wire.send(7, b'\0')
        registry = {}
        for _ in range(64):
            kind, data = self.wire.receive()
            if kind == self.profile.features + 1:
                require(data.varint() == 0, 'unexpected tag collections')
                data.finish()
                break
            require(kind == 7, 'expected split registry data')
            key, count = data.string(), data.varint()
            require(key not in registry and 0 <= count <= 64, 'bad registry header')
            members = []
            for i in range(count):
                name = data.string()
                require(data.read(1) == b'\x01', 'missing full registry entry')
                members.append({'id': i, 'name': name, 'element': preview_registry(data, named=False)})
            data.finish()
            registry[key] = {'type': key, 'value': members}
        else:
            raise ValueError('registry frame limit exceeded')
        kind, data = self.wire.receive()
        require(kind == 3, 'expected Finish Configuration')
        data.finish()
        self.wire.send(3)
        return registry

    def ack_batch(self):
        self.wire.send(self.profile.batch_reply, struct.pack('>f', 20.0))

    def receive(self, *, initial=False, moved=None, teleported=None, message=None, heartbeat=False,
                radius=None, hold_batch=False):
        profile = self.profile
        expected_pose = moved or teleported or self.pose
        got_message = not initial and message is None
        got_teleport = not initial and teleported is None
        old_view = set(self.view)
        light_pending = None
        cached = profile.protocol >= 477
        expected_radius = self.radius if radius is None else radius
        got_radius = not cached or expected_radius == self.radius
        batched = profile.protocol >= 764
        begin_batch = 0x0c if 770 <= profile.protocol < 778 else 0x0d
        end_batch = begin_batch - 1
        batch = None
        for _ in range(512):
            kind, data = self.wire.receive()
            if batched and batch is not None:
                require(kind in (profile.chunk, end_batch), 'non-terrain packet inside a chunk batch')
            if batched and kind == begin_batch:
                require(batch is None and not self.held_batch, 'overlapping chunk batches')
                data.finish()
                batch = 0
            elif batched and kind == end_batch:
                require(batch is not None and 1 <= batch <= 9 and data.varint() == batch,
                        'missing, empty or incorrectly sized chunk batch')
                data.finish()
                self.batches.append(batch)
                batch = None
                if (initial or hold_batch) and self.view == legacy_window(
                        expected_pose.center, self.stored, expected_radius):
                    self.held_batch = True
                else:
                    self.ack_batch()
            elif light_pending is not None:
                require(kind == profile.light, 'missing light update after legacy terrain')
                check_light(data, light_pending, profile.protocol)
                light_pending = None
                self.lights += 1
            elif kind == profile.join:
                require(initial and not self.join, 'unexpected legacy Join Game')
                body = data.data[data.offset:]
                if profile.protocol >= 735:
                    check_dimension_join(Payload(body), profile.protocol, self.configured,
                                         radius=expected_radius, simulation=self.server_view,
                                         game_mode=self.game_mode, capacity=self.capacity)
                elif profile.protocol >= 573:
                    require(body[9:17] == bytes(8) and body[-1] == 1,
                            'unexpected legacy preview seed or respawn screen')
                self.join = read_join(data, profile.protocol)
                require(self.join['game_mode'] == self.game_mode, 'wrong legacy game mode')
                if cached:
                    require(self.join['view_distance'] == expected_radius and self.join['max_players'] == self.capacity,
                            'wrong Join Game view distance or capacity')
            elif kind == profile.position:
                require(not got_teleport, 'unexpected legacy correction')
                if profile.protocol >= 768:
                    probe = Payload(data.data[data.offset:])
                    probe.varint()
                    probe.read(24)
                    require(probe.read(24) == bytes(24) and data.data[-4:] == bytes(4),
                            'unexpected velocity or relative position')
                position, tid = read_position(data, profile.protocol, None)
                actual = Pose(*position)
                require(tid == self.tid + 1 and (initial or actual == teleported),
                        f'wrong legacy teleport {actual} id={tid}')
                expected_pose, self.tid, got_teleport = actual, tid, True
            elif cached and kind == profile.center:
                point = chunk_pair(data)
                data.finish()
                require(expected_pose and point == expected_pose.center and point != self.center,
                        f'wrong chunk cache center {point}')
                self.center = point
            elif cached and not initial and kind == profile.controls[4]:
                require(not got_radius and data.varint() == expected_radius,
                        'unexpected cache radius update')
                data.finish()
                got_radius = True
            elif kind == profile.chunk:
                require(got_radius, 'received a chunk before the updated cache radius')
                if batched:
                    require(batch is not None, 'terrain arrived outside a batch')
                    batch += 1
                body = data.data[data.offset:]
                digest = hashlib.sha256(body).hexdigest()
                check_flat(body, profile.protocol)
                chunk = read_chunk(data, profile.protocol,
                                   section_count=16 if profile.protocol >= 755 else None)
                point = chunk['x'], chunk['z']
                require(chunk['full'] and chunk['nonzero_blocks'] and point not in self.view,
                        f'unexpected legacy chunk {point}')
                require(point in legacy_window(expected_pose.center, self.stored, expected_radius),
                        f'chunk {point} outside the expected preview window')
                if cached:
                    require(self.center == expected_pose.center, 'chunk preceded its new cache center')
                    if profile.protocol >= 757:
                        require(chunk['sections'] == 16 and chunk['light_sections'] == (17, 0),
                                'incomplete 1.18+ combined chunk')
                        self.lights += 1
                    else:
                        light_pending = point
                self.view.add(point)
                key = f'{point[0]},{point[1]}'
                require(self.chunks.setdefault(key, digest) == digest,
                        f'changed legacy terrain {point}')
            elif kind == profile.forget:
                require(got_radius, 'received an unload before the updated cache radius')
                point = data.unpack('>ii')
                if batched:
                    point = point[::-1]  # packed long has Z in the high word
                data.finish()
                require(point in self.view, f'unknown legacy unload {point}')
                require(point not in legacy_window(expected_pose.center, self.stored, expected_radius),
                        f'unloaded retained chunk {point}')
                self.view.remove(point)
            elif kind == profile.chat:
                if profile.protocol >= 759:
                    require(data.data[-1] == (1 if profile.protocol == 759 else 0),
                            'wrong system channel or action-bar flag')
                elif profile.protocol >= 735:
                    require(data.data[-16:] == bytes(16), 'non-system sender in preview chat')
                text = system_text(data, profile.protocol)
                require(not got_message and ('/preview' in text if initial else text == message),
                        f'wrong legacy system reply {text!r}, expected {message!r}')
                self.events.append({'message': text})
                got_message = True
            elif kind == profile.heartbeat:
                payload = bytes(data.read(8))
                data.finish()
                self.wire.send(profile.reply, payload)
                self.keepalives.append(struct.unpack('>q', payload)[0])
                heartbeat = False
            elif initial and kind in profile.controls and kind not in self.controls:
                self.controls.add(kind)
                if kind == profile.controls[0]:
                    if profile.protocol >= 773:
                        require(data.string() == 'minecraft:overworld', 'wrong saved spawn dimension')
                    self.packed_spawn = data.unpack('>Q')[0]
                    if profile.protocol >= 755:
                        require(data.unpack('>f')[0] == 0.0, 'wrong saved spawn angle')
                    if profile.protocol >= 773:
                        require(data.unpack('>f')[0] == 0.0, 'wrong saved spawn pitch')
                elif kind == profile.controls[1]:
                    flags = 15 if self.game_mode == 1 else 7
                    require(data.read(9) == struct.pack('>Bff', flags, .05, .1), 'wrong abilities')
                elif kind == profile.controls[2]:
                    data.read(8)
                    if profile.protocol >= 775:
                        require(data.varint() == 1 and data.varint() == 0,
                                'only the bound Overworld clock may change')
                        require(0 <= data.varint() < 24000 and data.read(8) == bytes(8),
                                'wrong Overworld time or frozen rate')
                    else:
                        day = data.unpack('>q')[0]
                        if profile.protocol >= 768:
                            require(0 <= day < 24000 and data.read(1) == b'\0', 'time is not frozen')
                        else:
                            require(day < 0, 'legacy time is not frozen')
                elif kind == profile.controls[3]:
                    require(data.read(1)[0] <= 3 and data.read(1) == b'\0', 'wrong difficulty')
                elif kind == profile.controls[4]:
                    require(data.varint() == expected_radius, 'wrong chunk cache radius')
                else:
                    require(data.read(5) == b'\x0d' + bytes(4), 'wrong start-loading event')
                data.finish()
            elif not self.extra(kind, data):
                raise ValueError(f'unexpected legacy PLAY frame {kind:#x}')
            if (got_radius and got_teleport and got_message and self.join and expected_pose and
                    not heartbeat and light_pending is None and batch is None):
                # Fixed creative rooms retain their nine spawn chunks.
                fixed = self.game_mode == 1 and not initial and not self.moving_window
                center = self.spawn.center if fixed else expected_pose.center
                if self.view == legacy_window(center, self.stored, expected_radius) and (
                        not cached or self.center == center):
                    if initial:
                        require(self.controls == set(profile.controls), 'missing startup controls')
                        x, y, z = map(math.floor, (expected_pose.x, expected_pose.y, expected_pose.z))
                        x, z = x & 0x3ffffff, z & 0x3ffffff
                        packed = (x << 38) | ((z << 12) | y if cached else (y << 26) | z)
                        require(self.packed_spawn == packed, 'incorrect Spawn Position encoding')
                    self.pose = expected_pose
                    self.radius = expected_radius
                    self.events.append({'pose': self.pose.__dict__, 'teleport_id': self.tid,
                                        'added': sorted(self.view - old_view),
                                        'removed': sorted(old_view - self.view),
                                        'loaded': len(self.view)})
                    return
        raise ValueError('legacy frame budget exhausted')

    def ack(self):
        p = self.pose
        self.wire.send(0, teleport_ack(self.profile.protocol, self.tid, (p.x, p.y, p.z, p.yaw, p.pitch)))

    def command(self, operation):
        if self.profile.protocol >= 759:
            self.wire.send(*unsigned_command(self.profile, self.timestamp, ('preview ' + operation).strip()))
            self.timestamp += 1
            return
        self.wire.send(3 if self.profile.protocol >= 477 else 2,
                       encode_string(('/preview ' + operation).strip()))

    def message(self, operation, expected):
        self.command(operation)
        self.receive(message=expected)

    def where(self):
        self.message('where', 'Preview ' + coordinates(self.pose))

    def step(self, pose, *, hole=False):
        self.wire.send(self.profile.move, struct.pack('>dddffB', pose.x, pose.y, pose.z,
                                                      pose.yaw, pose.pitch,
                                                      2 if self.profile.protocol >= 768 else 0))
        if hole:
            self.receive(teleported=self.pose)
            self.ack()
        else:
            self.receive(moved=pose)
        self.where()

    def jump(self, operation, pose):
        self.command(operation)
        self.receive(teleported=pose, message=destination(operation, pose))
        self.message('mark', WAIT)
        self.ack()
        self.where()


def legacy_case(wire, port, name, stored, case, edge, protocol, timestamp):
    # A reconnect with a different optional profile UUID must still receive
    # the same offline identity and access only its own saved mark.
    claimed_id = bytes(range(16)) if 760 <= protocol <= 763 and case == 'reconnect' else None
    client = Legacy(wire, port, name, stored, protocol, timestamp, claimed_id)
    if case == 'outbound':
        client.message('', HELP)
        client.message('back', EMPTY)
        client.message('mark', marked(client.spawn))
        sx, sz = client.spawn.center
        # The pinned 1.12.2 fixture has three westward neighbors followed by
        # an unallocated region slot. Neither case may create a chunk on disk.
        require((sx - 4, sz) not in stored and
                all((sx - i, sz) in stored for i in range(4)), 'unexpected 340 source terrain')
        for i in range(1, 5):
            target = Pose(client.spawn.x - i * 16, client.spawn.y + .5,
                          client.spawn.z, 21.5, -11.25)
            client.step(target, hole=i == 4)
        edge = client.pose
        client.message('mark', marked(edge))
        client.jump('spawn', client.spawn)
        client.jump('back', edge)
        if not client.keepalives:
            client.receive(heartbeat=True)
        client.where()  # verify the host consumed the echo before closing
    elif case == 'reconnect':
        client.jump('back', edge)
        client.message('clear', CLEAR)
        client.jump('spawn', client.spawn)
        client.message('back', EMPTY)
    else:
        client.message('back', EMPTY)
        client.message('unknown', HELP)
    return {'events': client.events, 'chunks': client.chunks, 'uuid': client.login_id,
            'session_id': client.session_id,
            'keepalives': client.keepalives, 'light_updates': client.lights, 'protocol': protocol,
            'name': name, 'case': case, 'timestamp': timestamp, 'batches': client.batches,
            'claimed_uuid': claimed_id.hex() if claimed_id else None}, edge


def rejected_login(port, other, name, expected):
    with socket.create_connection((LOOPBACK, port), timeout=5) as sock:
        wire = RawWire(sock, time.monotonic() + 5)
        wire.send(0, encode_varint(other) + encode_string(LOOPBACK) + struct.pack('>HB', port, 2))
        wire.send(0, login_start(other, name))
        packet, data = wire.receive()
        require(packet == 0, f'expected an uncompressed login rejection for protocol {other}')
        reason = json.loads(data.string())
        data.finish()
        require(reason == {'text': expected}, f'wrong native rejection {reason}')
        require(not sock.recv(1), 'extra data after native protocol rejection')
        return reason['text']


def check_configuration_boundaries(port, protocol):
    """Hold the only slot through LOGIN/CONFIG and verify cleanup on rejection."""
    profile = legacy_profile(protocol)
    cases = ['login_ack_with_tail', 'truncated_info']
    if protocol >= 766:
        cases += ['finish_before_known_packs', 'unoffered_pack']
    for case in cases:
        with socket.create_connection((LOOPBACK, port), timeout=6) as sock:
            wire = RawWire(sock, time.monotonic() + 15)
            login(wire, port, profile, 'PendingPreview', defer_ack=True)
            status(port, protocol, 0)
            rejected_login(port, protocol, 'NoFreeSlot', 'The server is full.')
            if case == 'login_ack_with_tail':
                wire.send(3, b'\x01')
            else:
                wire.send(3)
                features = profile.features
                expected = (features, features + 2) if protocol >= 766 else (features, 5, features + 1, 2)
                for want in expected:
                    kind, data = wire.receive()
                    require(kind == want, f'unexpected pre-PLAY packet {kind:#x}')
                    if protocol >= 766 and kind == features + 2:
                        require(data.varint() == 0, 'expected empty known packs before rejection')
                        data.finish()
                status(port, protocol, 0)
                rejected_login(port, protocol, 'ConfigOverflow', 'The server is full.')
                if case == 'truncated_info':
                    wire.send(0, settings(protocol)[:-1])
                elif case == 'finish_before_known_packs':
                    wire.send(3)
                else:
                    wire.send(7, b'\x01' + encode_string('minecraft') + encode_string('core') +
                              encode_string(VERSIONS[protocol]))
            wire.set_timeout()
            require(sock.recv(1) == b'', f'expected close during {case}')
        status(port, protocol, 0)
    return cases


def check_legacy(port, root, evidence, protocol):
    stored = stored_legacy_chunks(root / 'world')
    mismatch = f'This AstriumCore listener requires Minecraft {VERSIONS[protocol]} (protocol {protocol}).'
    evidence['rejected_protocols'] = {
        other: rejected_login(port, other, 'WrongProtocol', mismatch)
        for other in (*VERSIONS, 778) if other != protocol}
    evidence['invalid_login'] = rejected_login(port, protocol, 'Invalid*',
                                               'Invalid legacy Login Start or username')
    if protocol >= 764:
        evidence['configuration_rejections'] = check_configuration_boundaries(port, protocol)
    edge = None
    for case, name in [('outbound', 'PreviewA'), ('separate', 'PreviewB'),
                       ('reconnect', 'PreviewA'), ('cleared', 'PreviewA')]:
        status(port, protocol, 0)
        path = root / f'{case}.bin.gz'
        with gzip.open(path, 'xb', compresslevel=1) as stream, \
                socket.create_connection((LOOPBACK, port), timeout=6) as sock, \
                preview_transport.capture(sock, root, case) as captured:
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            wire = RecordedWire(captured, time.monotonic() + 30, stream)
            timestamp = time.time_ns() // 1_000_000
            row, new_edge = legacy_case(wire, port, name, stored, case, edge, protocol, timestamp)
            status(port, protocol, 1)
            if case == 'outbound':
                evidence['at_capacity'] = rejected_login(port, protocol, 'PreviewExtra',
                                                         'The server is full.')
                status(port, protocol, 1)
            sock.shutdown(socket.SHUT_WR)
            require(not sock.recv(1), 'trailing legacy frame')
        with gzip.open(path, 'rb') as stream:
            replay = legacy_case(ReplayWire(stream), port, name, stored, case, edge, protocol, timestamp)
            require((row, new_edge) == replay and not stream.read(1), 'legacy replay mismatch')
        edge = new_edge
        row['transcript_sha256'] = file_hash(path)
        row['transport'] = preview_transport.verify(root, case, evidence['compression_threshold'])
        for key, digest in row['chunks'].items():
            require(evidence['chunks'].setdefault(key, digest) == digest,
                    'legacy terrain changed across sessions')
        evidence['events'].append(row)
    if protocol >= 776:
        require(len({e['session_id'] for e in evidence['events']}) == 4, 'session ID reused across logins')
    status(port, protocol, 0)


@contextmanager
def listener(root, executable, protocol, port, hold, row):
    flags = ['--net-port', str(port), '--bind-ip', LOOPBACK, '--hold-seconds', str(hold)]
    legacy = protocol in VERSIONS or row.get('flat_projection')
    if legacy:
        props = root / 'server.properties'
        settings = f"online-mode=false\nmax-players=1\nview-distance={row.get('server_view', 2)}\n"
        if 'cache_mib' in row:
            settings += f"legacy-preview-cache-mib={row['cache_mib']}\n"
        if row['compression_threshold'] is not None:
            settings += f"network-compression-threshold={row['compression_threshold']}\n"
        props.write_text(settings, encoding='ascii')
        flags += ['--legacy-world', str(root / 'world'), '--server-properties', str(props)]
        if protocol != 340:
            flags += ['--legacy-protocol', str(protocol)]
        if row.get('show_players'):
            flags += ['--legacy-preview-room', str(row['build_dir'])]
        elif row.get('build_dir'):
            flags += ['--legacy-preview-build', str(row['build_dir'])]
        if row.get('capacity', 1) > 1 and not (row.get('show_players') and row['capacity'] == 4):
            flags += ['--legacy-preview-sessions', str(row['capacity'])]
        if row.get('mixed') and not row.get('show_players'):
            flags += ['--legacy-preview-mixed']
        if row.get('build_radius', 1) > 1:
            flags += ['--legacy-preview-radius', str(row['build_radius'])]
    else:
        flags += ['--modern-world', str(root / 'world'), '--modern-registry', str(root / 'registry'),
                  '--modern-roam-radius', str(row.get('roam', 5)), '--modern-preview-sessions', str(row.get('capacity', 2))]
        if row.get('registry_777'):
            flags += ['--modern-preview-26-3', str(row['registry_777'])]
        if row.get('presence'):
            flags.append('--modern-preview-presence')
        if row.get('build_dir'):
            flags += ['--modern-preview-build', str(row['build_dir'])]
    row['host_args'] = flags
    log = root / 'host.log'
    process = start_process([executable, *flags], root, os.environ.copy(), log, str(protocol))
    try:
        marker = 'legacy' if legacy else '778'
        wait_log(log, f'[{marker}] ready 127.0.0.1:{port} ', process, 60)
        yield
        require(process.wait(timeout=hold + 10) == 0, f'{protocol} did not shut down cleanly')
    finally:
        row['process'] = stop_process(process, str(protocol))


def run(args):
    legacy = args.legacy_protocol
    if args.legacy_release:
        legacy = RELEASES[args.legacy_release]
    sources = {key: src.resolve(strict=True)
               for key, src in [(legacy, args.legacy_world), (778, args.modern_world)] if src}
    require(sources, 'supply --legacy-world or --modern-world or both')
    require((legacy == 340 and not args.legacy_release) or args.legacy_world,
            'supply --legacy-world with a selected legacy protocol or release')
    require(args.legacy_threshold is None or args.legacy_world,
            'supply --legacy-world with --legacy-threshold')
    if 778 in sources:
        require(args.registry and args.oracle, 'need --registry and --oracle with --modern-world')
    output = args.out.resolve()
    for source in [*sources.values(), args.registry, args.oracle]:
        if source:
            require(not output.is_relative_to(source.resolve()), 'output inside an input directory')
    output.mkdir(parents=True)
    executable = output / 'native' / args.host.name
    executable.parent.mkdir()
    bridge = args.host.with_name('mcchajian_bridge.dll')
    shutil.copy2(args.host, executable)
    shutil.copy2(bridge, executable.parent / bridge.name)
    rows = {}
    report = {'schema': 'astrium.preview-navigation.v1', 'passed': False,
              'host_sha256': file_hash(executable), 'bridge_sha256': file_hash(executable.parent / bridge.name),
              'scope': 'native loopback spectator wire tests', 'previews': rows}
    try:
        for protocol, source in sources.items():
            root = output / str(protocol)
            root.mkdir()
            before = snapshot(source)
            shutil.copytree(source, root / 'world')
            require(snapshot(root / 'world') == before, 'world copy differs from source')
            rows[protocol] = {'source': str(source), 'world_before': before,
                              'chunks': {}, 'events': []}
            if protocol in VERSIONS:
                rows[protocol]['release'] = args.legacy_release or VERSIONS[protocol]
                rows[protocol]['status_version'] = VERSIONS[protocol]
                rows[protocol]['compression_threshold'] = args.legacy_threshold
            if protocol == 778:
                directory = root / 'registry'
                directory.mkdir()
                for file, digest in zip([*BUNDLE_FILES, TERRAIN_FILE], [*BUNDLE_SHA256, TERRAIN_SHA256],
                                        strict=True):
                    shutil.copy2(args.registry / file, directory / file)
                    require(file_hash(directory / file) == digest, f'wrong 778 registry asset {file}')
        ports = dict(zip((legacy, 778), free_ports(), strict=True))
        with ExitStack() as services:
            for protocol, row in rows.items():
                services.enter_context(listener(output / str(protocol), executable, protocol,
                                                ports[protocol], args.hold, row))
            if 778 in sources:
                check_modern(ports[778], output / '778', rows[778], args.oracle)
            if legacy in sources:
                check_legacy(ports[legacy], output / str(legacy), rows[legacy], legacy)
        report['passed'] = True
    except Exception as error:
        report['error'] = f'{type(error).__name__}: {error}'
        raise
    finally:
        for protocol, row in rows.items():
            row['source_unchanged'] = snapshot(sources[protocol]) == row['world_before']
            row['copy_unchanged'] = snapshot(output / str(protocol) / 'world') == row['world_before']
            report['passed'] &= row['source_unchanged'] and row['copy_unchanged']
        write_json(output / 'result.json', report)
    print(json.dumps({'passed': report['passed'],
                      'unique_chunks': {p: len(r['chunks']) for p, r in rows.items()}}))
    return 0 if report['passed'] else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', required=True, type=Path)
    parser.add_argument('--legacy-world', type=Path, help='1.12.2 spawn2 fixture')
    selection = parser.add_mutually_exclusive_group()
    selection.add_argument('--legacy-protocol', type=int, choices=VERSIONS, default=340)
    selection.add_argument('--legacy-release', choices=RELEASES,
                           help='release label for a distinct run and its stock server JAR comparison')
    parser.add_argument('--legacy-threshold', type=bounded_int(-1, MAX_FRAME),
                        help='explicit network-compression-threshold for the saved legacy world')
    parser.add_argument('--modern-world', type=Path, help='26.4 natural saved world')
    parser.add_argument('--registry', type=Path, help='26.4 registry bundles and terrain table')
    parser.add_argument('--oracle', type=Path, help='passing 26.4 stock-checked roam capture')
    parser.add_argument('--hold', type=bounded_int(22, 180), default=35)
    parser.add_argument('--out', required=True, type=Path, help='new evidence directory')
    return run(parser.parse_args())


if __name__ == '__main__':
    raise SystemExit(main())
