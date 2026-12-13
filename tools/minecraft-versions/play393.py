#!/usr/bin/env python3
"""Probe protocol 393 LOGIN and a bounded PLAY exchange on loopback endpoints.

This is a wire-level diagnostic probe, not an official GUI-client test. The
chunk decoder follows the 1.13 serializer shape and deliberately does not
consume a later-version heightmap field.
"""

import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import math
from pathlib import Path
import re
import socket
import struct
import subprocess
import time
import zlib

from probe_release_status import artifact_protocols
from viaproxy import (LOOPBACK, MAX_FRAME, SHA256, SIZE, Wire, check_java,
                      encode_string, encode_varint, loopback_port)

PROTOCOL_393 = 393
# 1.13 / protocol 393 packet IDs (clientbound PLAY, serverbound PLAY).
CB_DISCONNECT = 0x1A
CB_CHUNK_DATA = 0x22
CB_KEEP_ALIVE = 0x21
CB_JOIN_GAME = 0x25
CB_PLAYER_POSITION_LOOK = 0x32
SB_TELEPORT_CONFIRM = 0x00
SB_CLIENT_SETTINGS = 0x04
SB_KEEP_ALIVE = 0x0E
SB_PLAYER_POSITION_LOOK = 0x11
MAX_CHUNK_DATA = 2 << 20
MAX_NBT_BYTES = 2 << 20
MAX_NBT_DEPTH = 64
MAX_NBT_TAGS = 262144
MOJANG_1_13_CLIENT_SIZE = 16_033_625
MOJANG_1_13_CLIENT_SHA1 = 'c0b970952cdd279912da384cdbfc0c26e6c6090b'
MOJANG_1_13_SERVER_SIZE = 32_649_675
MOJANG_1_13_SERVER_SHA1 = 'd0caafb8438ebd206f99930cfaecfa6c9a13dca0'


def sha256_file(path):
    digest = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for block in iter(lambda: stream.read(1 << 20), b''):
            digest.update(block)
    return digest.hexdigest()


def verify_official_113_jar(path, side):
    path = Path(path).resolve(strict=True)
    expected = {
        'client': (MOJANG_1_13_CLIENT_SIZE, MOJANG_1_13_CLIENT_SHA1),
        'server': (MOJANG_1_13_SERVER_SIZE, MOJANG_1_13_SERVER_SHA1),
    }
    if side not in expected:
        raise ValueError('official JAR side must be client or server')
    size, digest = expected[side]
    actual_size = path.stat().st_size
    sha1 = hashlib.sha1()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1 << 20), b''):
            sha1.update(block)
    actual_sha1 = sha1.hexdigest()
    if (actual_size, actual_sha1) != (size, digest):
        raise ValueError(f'Mojang 1.13 {side} JAR size/SHA-1 differs from the pinned identity')
    return {'path': str(path), 'size': actual_size, 'sha1': actual_sha1}


def verify_viaproxy_jar(path):
    path = Path(path).resolve(strict=True)
    if path.stat().st_size != SIZE or sha256_file(path) != SHA256:
        raise ValueError('ViaProxy JAR differs from the pinned 3.5.0 artifact')
    return {'path': str(path), 'size': SIZE, 'sha256': SHA256}


def _skip_nbt_payload(data, tag_type, depth, budget):
    if data.offset > MAX_NBT_BYTES:
        raise ValueError('NBT element exceeds the probe byte limit')
    if depth > MAX_NBT_DEPTH:
        raise ValueError('NBT nesting exceeds the probe limit')
    budget[0] -= 1
    if budget[0] < 0:
        raise ValueError('NBT tag count exceeds the probe limit')
    fixed = {1: 1, 2: 2, 3: 4, 4: 8, 5: 4, 6: 8}
    if tag_type in fixed:
        data.read(fixed[tag_type])
    elif tag_type == 7:
        (count,) = data.unpack('>i')
        if not 0 <= count <= MAX_NBT_BYTES:
            raise ValueError('invalid NBT byte-array length')
        data.read(count)
    elif tag_type == 8:
        (count,) = data.unpack('>H')
        data.read(count)
    elif tag_type == 9:
        (element_type,) = data.unpack('>B')
        (count,) = data.unpack('>i')
        if not 0 <= count <= MAX_NBT_TAGS or element_type > 12:
            raise ValueError('invalid NBT list header')
        if element_type == 0 and count:
            raise ValueError('nonempty NBT list has TAG_End element type')
        for _ in range(count):
            _skip_nbt_payload(data, element_type, depth + 1, budget)
    elif tag_type == 10:
        while True:
            if data.offset > MAX_NBT_BYTES:
                raise ValueError('NBT element exceeds the probe byte limit')
            (child_type,) = data.unpack('>B')
            if child_type == 0:
                break
            if child_type > 12:
                raise ValueError(f'invalid NBT tag type {child_type}')
            (name_size,) = data.unpack('>H')
            data.read(name_size)
            _skip_nbt_payload(data, child_type, depth + 1, budget)
    elif tag_type == 11:
        (count,) = data.unpack('>i')
        if not 0 <= count <= MAX_NBT_BYTES // 4:
            raise ValueError('invalid NBT int-array length')
        data.read(count * 4)
    elif tag_type == 12:
        (count,) = data.unpack('>i')
        if not 0 <= count <= MAX_NBT_BYTES // 8:
            raise ValueError('invalid NBT long-array length')
        data.read(count * 8)
    else:
        raise ValueError(f'invalid NBT payload type {tag_type}')


def read_named_compound(data, budget=None):
    """Consume one protocol-393 named compound NBT element (or TAG_End null)."""
    (tag_type,) = data.unpack('>B')
    if tag_type == 0:  # Via's named compound type permits a null element.
        return False
    if tag_type != 10:
        raise ValueError(f'block entity root NBT type is {tag_type}, expected compound')
    (name_size,) = data.unpack('>H')
    data.read(name_size)
    _skip_nbt_payload(data, 10, 0, budget if budget is not None else [MAX_NBT_TAGS])
    return True


def _packed_values(long_bytes, bits, count, palette=None):
    if len(long_bytes) % 8:
        raise ValueError('1.13 packed block-state data is not long-aligned')
    if count <= 0 or bits <= 0 or (count * bits + 63) // 64 != len(long_bytes) // 8:
        raise ValueError('invalid 1.13 packed block-state bounds')
    words = struct.unpack(f'>{len(long_bytes) // 8}Q', long_bytes)
    mask = (1 << bits) - 1
    non_air = set()
    for index in range(count):
        bit_index = index * bits
        start = bit_index // 64
        shift = bit_index % 64
        value = words[start] >> shift
        if shift + bits > 64:
            value |= words[start + 1] << (64 - shift)
        value &= mask
        if palette is not None:
            if value >= len(palette):
                raise ValueError('1.13 chunk palette index is out of range')
            state = palette[value]
        else:
            state = value
        if state:
            non_air.add(state)
    return non_air


def parse_chunk_393(payload, dimension=0):
    """Parse a 1.13 Chunk Data packet, validate its sections and return evidence.

    Protocol 393 has no heightmap field here. Full-chunk biome IDs live after
    the section records inside the length-delimited section-data blob; the
    outer block-entity array follows that blob.
    """
    if dimension not in (-1, 0, 1):
        raise ValueError(f'unsupported 1.13 dimension {dimension}')
    x, z, raw_full = payload.unpack('>iiB')
    if raw_full not in (0, 1):
        raise ValueError('invalid protocol-393 full-chunk boolean')
    full = bool(raw_full)
    mask = payload.varint()
    if mask < 0 or mask & ~0xffff:
        raise ValueError('invalid 1.13 chunk section mask')
    data_length = payload.varint()
    if not 0 <= data_length <= MAX_CHUNK_DATA:
        raise ValueError('invalid 1.13 chunk section-data length')
    sections = PayloadCompat(payload.read(data_length))
    non_air = set()
    seen_sections = 0
    has_skylight = dimension == 0
    for section_index in range(16):
        if not mask & (1 << section_index):
            continue
        seen_sections += 1
        (raw_bits,) = sections.unpack('>B')
        bits = 14 if raw_bits > 8 else max(raw_bits, 4)
        palette = None
        if bits != 14:
            palette_size = sections.varint()
            if not 0 < palette_size <= (1 << bits):
                raise ValueError('invalid 1.13 local palette size')
            palette = [sections.varint() for _ in range(palette_size)]
            if any(state > 0x7fffffff for state in palette):
                raise ValueError('invalid 1.13 palette state ID')
        long_count = sections.varint()
        expected_longs = (4096 * bits + 63) // 64
        if long_count != expected_longs:
            raise ValueError('invalid 1.13 packed block-state long-array length')
        long_bytes = sections.read(long_count * 8)
        non_air.update(_packed_values(long_bytes, bits, 4096, palette))
        sections.read(2048)  # block light
        if has_skylight:
            sections.read(2048)  # overworld sky light
    if full:
        if sections.offset + 1024 > len(sections.data):
            raise ValueError('truncated 1.13 full-chunk biome array')
        biome_ids = sections.unpack('>256i')
        if any(biome < 0 for biome in biome_ids):
            raise ValueError('invalid negative 1.13 biome ID')
    else:
        biome_ids = None
    sections.finish()
    block_entities = payload.varint()
    if not 0 <= block_entities <= 65536:
        raise ValueError('invalid 1.13 block-entity count')
    nonnull_entities = 0
    nbt_budget = [MAX_NBT_TAGS]
    for _ in range(block_entities):
        nonnull_entities += read_named_compound(payload, nbt_budget)
    payload.finish()
    return {
        'chunk_x': x,
        'chunk_z': z,
        'full': full,
        'section_mask': mask,
        'sections_present': seen_sections,
        'non_air_state_count': len(non_air),
        'non_air_state_ids_sample': sorted(non_air)[:32],
        'biome_count': None if biome_ids is None else len(biome_ids),
        'block_entity_count': block_entities,
        'nonnull_block_entity_count': nonnull_entities,
    }


class PayloadCompat:
    """Small bounded cursor to keep the 393 parser independent of 340 logic."""
    def __init__(self, data):
        self.data = memoryview(data)
        self.offset = 0

    def read(self, size):
        if size < 0 or self.offset + size > len(self.data):
            raise ValueError('truncated protocol-393 packet field')
        start = self.offset
        self.offset += size
        return self.data[start:self.offset]

    def unpack(self, fmt):
        return struct.unpack(fmt, self.read(struct.calcsize(fmt)))

    def varint(self):
        value = 0
        for shift in range(0, 35, 7):
            (byte,) = self.unpack('>B')
            value |= (byte & 0x7f) << shift
            if byte < 0x80:
                if value > 0xffffffff:
                    break
                return value
        raise ValueError('invalid protocol-393 VarInt')

    def finish(self):
        if self.offset != len(self.data):
            raise ValueError('unexpected trailing bytes in protocol-393 packet')

    def string(self):
        size = self.varint()
        if size > MAX_FRAME:
            raise ValueError('oversized protocol-393 string')
        return bytes(self.read(size)).decode('utf-8')


def login_393(wire, port, username):
    wire.send(0, encode_varint(PROTOCOL_393) + encode_string(LOOPBACK) + struct.pack('>HB', port, 2))
    wire.send(0, encode_string(username))
    for _ in range(64):
        packet_id, payload = wire.receive()
        if packet_id == 0:
            raise ValueError(f'1.13 Login Disconnect: {payload.string()}')
        if packet_id == 1:
            raise ValueError('online-mode encryption is not supported by this offline probe')
        if packet_id == 3:
            threshold = payload.varint()
            payload.finish()
            if not 0 <= threshold <= MAX_FRAME:
                raise ValueError('invalid protocol-393 compression threshold')
            wire.threshold = threshold
            continue
        if packet_id == 4:  # Login Plugin Request (1.13)
            message_id = payload.varint()
            channel = payload.string()
            payload.read(len(payload.data) - payload.offset)
            payload.finish()
            wire.send(2, encode_varint(message_id) + b'\x00')
            continue
        if packet_id != 2:
            raise ValueError(f'unexpected protocol-393 LOGIN packet {packet_id:#x}')
        uuid = payload.string()
        returned_name = payload.string()
        payload.finish()
        if not re.fullmatch(r'[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}', uuid):
            raise ValueError('1.13 Login Success UUID is not a UUID string')
        if returned_name != username:
            raise ValueError(f'Login Success returned unexpected username {returned_name!r}')
        return uuid
    raise ValueError('protocol-393 LOGIN packet budget exhausted')


def _read_join_game(payload):
    entity, mode, dimension, difficulty, maximum = payload.unpack('>iBiBB')
    level_type = payload.string()
    (reduced_raw,) = payload.unpack('>B')
    if reduced_raw not in (0, 1):
        raise ValueError('invalid protocol-393 reduced-debug boolean')
    reduced_debug_info = bool(reduced_raw)
    payload.finish()
    if (mode & 0x07) > 3 or (mode & ~0x0f):
        raise ValueError(f'invalid 1.13 game mode {mode}')
    if dimension not in (-1, 0, 1):
        raise ValueError(f'invalid 1.13 dimension {dimension}')
    if not level_type:
        raise ValueError('empty 1.13 level type')
    return {'entity_id': entity, 'game_mode': mode, 'dimension': dimension,
            'difficulty': difficulty, 'max_players': maximum, 'level_type': level_type,
            'reduced_debug_info': reduced_debug_info}


def _read_position_look(payload, previous):
    x, y, z, yaw, pitch, raw_flags = payload.unpack('>dddffB')
    flags = raw_flags if raw_flags < 128 else raw_flags - 256
    teleport_id = payload.varint()
    payload.finish()
    if raw_flags & ~0x1f or not all(math.isfinite(value) for value in (x, y, z, yaw, pitch)):
        raise ValueError('invalid 1.13 player position/look')
    old = previous or (0.0, 0.0, 0.0, 0.0, 0.0)
    result = tuple(value + old[index] if flags & (1 << index) else value
                   for index, value in enumerate((x, y, z, yaw, pitch)))
    if not 0 <= result[1] < 256:
        raise ValueError(f'1.13 overworld spawn Y is outside [0, 256): {result[1]}')
    return result, teleport_id


def _send_client_settings(wire):
    # locale, view-distance, chat-mode, chat-colors, displayed skin parts, main hand
    wire.send(SB_CLIENT_SETTINGS, encode_string('en_us') + struct.pack('>b', 8) +
              encode_varint(0) + b'\x01\x7f' + encode_varint(1))


def play_393(wire):
    join = None
    position = None
    chunks = {}
    echoed_keep_alive = []
    teleport_acks = []
    movement = None
    keepalive_after_move = None
    clientbound_packet_ids = []
    serverbound_packet_ids = []
    for _ in range(8192):
        try:
            packet_id, payload = wire.receive()
            clientbound_packet_ids.append(packet_id)
        except (TimeoutError, EOFError) as error:
            waiting = []
            if join is None: waiting.append('Join Game')
            if position is None: waiting.append('spawn position')
            if not any(item['full'] and item['non_air_state_count'] > 0
                       for item in chunks.values()): waiting.append('nearby populated chunk')
            if not echoed_keep_alive: waiting.append('Keep Alive echo')
            if movement is None: waiting.append('movement send')
            if movement is not None and keepalive_after_move is None: waiting.append('post-movement Keep Alive')
            raise ValueError(f'{error}; waiting for {", ".join(waiting)}') from error
        if packet_id == CB_DISCONNECT:
            raise ValueError(f'1.13 Play Disconnect: {payload.string()}')
        if packet_id == CB_JOIN_GAME:
            if join is not None:
                raise ValueError('duplicate protocol-393 Join Game')
            join = _read_join_game(payload)
            if join['dimension'] != 0:
                raise ValueError('first protocol-393 PLAY probe requires an overworld spawn')
            _send_client_settings(wire)
            serverbound_packet_ids.append(SB_CLIENT_SETTINGS)
        elif packet_id == CB_PLAYER_POSITION_LOOK:
            if join is None:
                raise ValueError('protocol-393 Position and Look arrived before Join Game')
            position, teleport_id = _read_position_look(payload, position)
            wire.send(SB_TELEPORT_CONFIRM, encode_varint(teleport_id))
            serverbound_packet_ids.append(SB_TELEPORT_CONFIRM)
            teleport_acks.append(teleport_id)
        elif packet_id == CB_CHUNK_DATA:
            if join is None:
                raise ValueError('protocol-393 Chunk Data arrived before Join Game')
            chunk = parse_chunk_393(payload, join['dimension'])
            chunks[(chunk['chunk_x'], chunk['chunk_z'])] = chunk
        elif packet_id == CB_KEEP_ALIVE:
            if join is None:
                raise ValueError('protocol-393 Keep Alive arrived before Join Game')
            (value,) = payload.unpack('>q')
            payload.finish()
            wire.send(SB_KEEP_ALIVE, struct.pack('>q', value))
            serverbound_packet_ids.append(SB_KEEP_ALIVE)
            echoed_keep_alive.append(value)
            if movement is not None:
                keepalive_after_move = value
        # Unknown, noncritical PLAY packet bodies are deliberately ignored: packet
        # framing isolates them. Acceptance still requires the explicit 393 fields above.
        if join is not None and position is not None:
            center = (math.floor(position[0] / 16), math.floor(position[2] / 16))
            nearby = next((chunk for (cx, cz), chunk in chunks.items()
                           if abs(cx - center[0]) <= 1 and abs(cz - center[1]) <= 1 and
                           chunk['full'] and chunk['non_air_state_count'] > 0), None)
        else:
            nearby = None
        if (movement is None and join is not None and position is not None and nearby is not None
                and echoed_keep_alive):
            moved = (position[0] + 0.125, position[1], position[2], position[3], position[4])
            wire.send(SB_PLAYER_POSITION_LOOK, struct.pack('>dddff?', *moved, True))
            serverbound_packet_ids.append(SB_PLAYER_POSITION_LOOK)
            movement = moved
        if (join is not None and position is not None and nearby is not None and echoed_keep_alive
                and movement is not None and keepalive_after_move is not None):
            return {
                'join_game': join,
                'position': position,
                'teleport_confirm_ids': teleport_acks,
                'client_settings_sent': True,
                'spawn_chunk': nearby,
                'echoed_keep_alive_values': echoed_keep_alive,
                'movement_position_sent': movement,
                'post_movement_keep_alive': keepalive_after_move,
                'clientbound_play_packet_ids': clientbound_packet_ids,
                'serverbound_play_packet_ids': serverbound_packet_ids,
                'movement_evidence': 'sent; received a later protocol-393 Keep Alive (connection remained active; position acceptance not independently observable)',
            }
    raise ValueError('protocol-393 PLAY packet budget exhausted before required evidence completed')


def probe(port, username, timeout=60):
    deadline = time.monotonic() + timeout
    report = {'endpoint': f'{LOOPBACK}:{port}', 'protocol': PROTOCOL_393,
              'username': username, 'evidence_scope': 'login+play wire; not official GUI'}
    try:
        with socket.create_connection((LOOPBACK, port), timeout=timeout) as sock:
            wire = Wire(sock, deadline)
            report['login_uuid'] = login_393(wire, port, username)
            report['login_pass'] = True
            report['compression_threshold'] = wire.threshold
            report.update(play_393(wire))
        report['pass'] = True
        report['play_pass'] = True
    except (ValueError, OSError, EOFError, zlib.error, struct.error) as error:
        report.update({'pass': False, 'login_pass': report.get('login_pass', False),
                       'play_pass': False, 'error': str(error)})
    return report


def verify_393_mapping(java_path, via_jar):
    java, _ = check_java(Path(java_path))
    mapping = artifact_protocols(java, Path(via_jar), ['1.13'])['1.13']
    if mapping['protocol'] != PROTOCOL_393:
        raise ValueError(f"pinned ViaProxy maps 1.13 to {mapping['protocol']}, not 393")
    return mapping


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mojang-frontend', type=loopback_port, required=True)
    parser.add_argument('--astrium-frontend', type=loopback_port, required=True)
    parser.add_argument('--timeout', type=int, choices=range(20, 181), default=60,
                        metavar='SECONDS (20–180)')
    parser.add_argument('--via-jar', type=Path, required=True,
                        help='local ViaProxy 3.5.0 JAR (exact pinned SHA-256)')
    parser.add_argument('--java', type=Path, required=True,
                        help='Java 17+ used to inspect the pinned ViaProxy mapping')
    parser.add_argument('--mojang-113-client-jar', type=Path, required=True,
                        help='Mojang 1.13 client JAR (identity preflight only)')
    parser.add_argument('--mojang-113-server-jar', type=Path, required=True,
                        help='Mojang 1.13 server JAR (identity preflight only)')
    parser.add_argument('--output', type=Path, required=True,
                        help='new JSON report path; existing files are never overwritten')
    args = parser.parse_args()
    if args.mojang_frontend == args.astrium_frontend:
        parser.error('the Mojang and Astrium endpoints must use distinct ports')
    if args.output.exists():
        parser.error(f'report already exists; choose a fresh output path: {args.output}')
    try:
        artifacts = {
            'via_proxy': verify_viaproxy_jar(args.via_jar),
            'mojang_1_13_client': verify_official_113_jar(args.mojang_113_client_jar, 'client'),
            'mojang_1_13_server': verify_official_113_jar(args.mojang_113_server_jar, 'server'),
        }
        mapping = verify_393_mapping(args.java, args.via_jar)
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
        parser.error(str(error))
    with ThreadPoolExecutor(max_workers=2) as executor:
        control = executor.submit(probe, args.mojang_frontend, 'Via393Control', args.timeout)
        astrium = executor.submit(probe, args.astrium_frontend, 'Via393Astrium', args.timeout)
        report = {
            'evidence_scope': 'protocol-393 LOGIN+PLAY wire probe; not official GUI',
            'artifacts': artifacts,
            'via_mapping': mapping,
            'mojang_control': control.result(),
            'astrium': astrium.result(),
        }
    rendered = json.dumps(report, indent=2) + chr(10)
    try:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with args.output.open('x', encoding='utf-8', newline=chr(10)) as stream:
            stream.write(rendered)
    except OSError as error:
        parser.error(f'cannot create report without overwriting an existing file: {error}')
    print(rendered, end='')
    return 0 if report['mojang_control']['pass'] and report['astrium']['pass'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
