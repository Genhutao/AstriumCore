#!/usr/bin/env python3
"""Run a command-free Nether expedition or extended journey over 1.17–1.19.2.

The original packets go to the recording. This adapter translates incoming
state for the shared controller and its inventory, block and combat checks.
"""
from collections import deque
from hashlib import sha256
import struct

import functional_probe as fp
from survival_route_compat import Adapter, Client, check, main, terrain

from end_compat_probe import DIMENSION_HASHES, DIMENSION_HASHES_757, DIMENSIONS
from protocol756 import chunk_entities
from release_chunks import bitset, boolean, bounded, chunk_lighting, compound
from viaproxy import MAX_FRAME, Payload, encode_string


class LegacyAdapter(Adapter):
    def create(self, port, out):
        return LegacyClient(self, port, out)

    def decode_chunk(self, body, *, section_count, known_entities):
        if self.protocol >= 757:
            return super().decode_chunk(body, section_count=section_count, known_entities=known_entities)
        # Only decode the block arrays needed by the walking client. The
        # entity reader checks all biomes and compound identities separately.
        entries = chunk_entities(body, section_count)
        for point, (name, _) in entries.items():
            if name != 'minecraft:mob_spawner':
                key = (known_entities or {}).get(point)
                check(key in (0, 1) and name == ('minecraft:furnace', 'minecraft:chest')[key],
                      'unexpected block entity', point, name)
        data = Payload(body)
        data.read(8)
        mask = bitset(data, section_count)
        compound(data, named=True)
        for _ in range(data.varint()):
            data.varint()
        sections = Payload(data.read(bounded(data, MAX_FRAME, 'section bytes')))
        states, output = self.reverse['block_state'], []
        for y in range(section_count):
            if not mask & (1 << y):
                output.append({'uniform': states[0], 'states': None})
                continue
            count, bits = sections.unpack('>HB')
            check(count <= 4096 and (4 <= bits <= 8 or bits == 15), 'invalid old section', count, bits)
            palette = None
            if bits <= 8:
                n = bounded(sections, 1 << bits, 'palette size')
                check(n, 'empty block palette')
                palette = [states[sections.varint()] for _ in range(n)]
            per = 64 // bits
            words = (4096 + per - 1) // per
            check(sections.varint() == words, 'wrong block word count')
            values = terrain.decode_indices(sections.unpack(f'>{words}Q'), bits, per, 4096, palette)
            if palette is None:
                values = [states[v] for v in values]
            output.append({'uniform': None, 'states': values})
        sections.finish()
        return {'sections': output}


class LegacyClient(Client):
    def __init__(self, adapter, port, out):
        super().__init__(adapter, port, out)
        self.chunk = self.menu = None
        self.pending = deque()
        self.replies = self.cursors = self.lights = self.hand_actions = 0
        self.listed = False

    def send_raw(self, payload):
        pid, start = fp.read_vi(payload)
        name = self.adapter.serverbound[pid]
        body = payload[start:]
        data = Payload(body)
        if self.protocol <= 758 and name in ('PLAYER_ACTION', 'USE_ITEM_ON', 'USE_ITEM'):
            first = data.varint()
            if name == 'PLAYER_ACTION':
                pos = bytes(data.read(8))
                face, = data.unpack('>B')
                check(first in (0, 1, 2, 5, 6) and face < 6, 'unexpected player action', first, face)
                end = data.offset
                if first in (5, 6):
                    check(pos == bytes(8) and face == 0, 'unexpected hand-action target')
                    self.hand_actions += 1
                else:
                    self.pending.append((pos, first))
            elif name == 'USE_ITEM_ON':
                data.read(8)
                check(first <= 1 and data.varint() < 6, 'invalid hit vector')
                data.read(12)
                boolean(data)
                end = data.offset
                check(not boolean(data), 'unsupported border flag')
            else:
                check(first <= 1, 'unexpected hand')
                end = data.offset
            data.varint()  # No prediction number on 1.17/1.18.
            if name == 'USE_ITEM':
                data.read(8)  # Old clients use the last sent rotation.
            data.finish()
            body = body[:end]
        elif self.protocol == 755 and name == 'CONTAINER_CLICK':
            window = bounded(data, 127, 'click window')
            check(data.varint() == 0, '1.17 has no remote revision')
            body = bytes([window]) + body[data.offset:]
        else:
            return super().send_raw(payload)
        self.wire.send(self.profile.sb[name], body)
        self.outbound[name] += 1

    def read_dimension(self, data):
        if self.protocol <= 758:
            start = data.offset
            compound(data, named=True)
            holder = sha256(data.data[start:data.offset]).hexdigest()
        else:
            holder = data.string()
        name = data.string()
        code = DIMENSIONS[name][1]
        hashes = DIMENSION_HASHES_757 if self.protocol <= 757 else DIMENSION_HASHES
        check(holder == (hashes[code] if self.protocol <= 758 else name), 'wrong respawn type', name)
        data.read(8)
        return name

    def check_join(self, data):
        data.read(7)  # entity, hardcore, game mode and previous game mode
        names = {data.string() for _ in range(bounded(data, 3, 'dimension names'))}
        check(names == set(DIMENSIONS), 'incorrect dimension names', names)
        compound(data, named=True)
        check(DIMENSIONS[self.read_dimension(data)][1] == self.dimension, 'unexpected initial world')
        data.varint()
        data.varint()
        if self.protocol >= 757:
            data.varint()
        boolean(data)
        boolean(data)
        check(not boolean(data) and not boolean(data), 'expected non-flat, non-debug survival world')
        if self.protocol >= 759:
            check(not boolean(data), 'new player had last death position')
        data.finish()

    def read_respawn(self, body):
        data = Payload(body)
        name = self.read_dimension(data)
        mode, previous = data.unpack('>BB')
        check(mode == 0 and previous in (0, 255) and not boolean(data) and
              not boolean(data) and boolean(data), 'expected normal survival transfer', name)
        if self.protocol >= 759:
            check(not boolean(data), 'unexpected death position')
        data.finish()
        return name, mode

    def old_profile(self, data):
        action = data.varint()
        check(data.varint() == 1 and bytes(data.read(16)) == fp.offline_uuid(self.name),
              'unexpected player or list size')
        if action == 1:
            check(self.listed and data.varint() == 0, 'unexpected game mode change')
            data.finish()
            return None
        check(action == 0 and not self.listed and data.string() == self.name and data.varint() == 0
              and data.varint() == 0, 'missing survival profile')
        latency = data.varint()
        check(not boolean(data) and (self.protocol <= 758 or not boolean(data)), 'unexpected profile data')
        data.finish()
        self.listed = True
        # In 1.17–1.19.2 ADD_PLAYER also lists the player.
        return (b'\x44\x1d\1' + fp.offline_uuid(self.name) + encode_string(self.name) +
                b'\0\0\1' + fp.vi(latency))

    def translate(self, pid, body):
        name = self.adapter.clientbound.get(pid)
        data = Payload(body)
        if self.chunk is not None:
            check(name == 'LIGHT_UPDATE', 'unpaired chunk')
            coords = struct.unpack_from('>ii', self.chunk)
            check((data.varint(), data.varint()) == tuple(v & 0xffffffff for v in coords),
                  'wrong light coordinates', coords)
            chunk_lighting(data, self.protocol, 24 if self.dimension == 'O' else 16)
            data.finish()
            self.lights += 1
            self.terrain.append(self.dimension)
            raw, self.chunk = self.chunk, None
            return b'\x2c' + raw
        if self.menu is not None:
            check(name == 'CONTAINER_SET_SLOT' and data.unpack('>bh') == (-1, -1),
                  'missing 1.17 carried item')
            carried = self.adapter.stack(data)
            data.finish()
            self.cursors += 1
            raw, self.menu = self.menu, None
            return raw + carried
        if name == 'PLAYER_INFO':
            return self.old_profile(data)
        if name == 'LOGIN':
            self.check_join(data)
        if name == 'LEVEL_CHUNK':
            self.chunk = body
            return None
        if name == 'BLOCK_BREAK_ACK':
            # A new dig can start as soon as the block changes, even if the
            # previous STOP awaits the plugin callback. 1.17/18 correlate by
            # position and action, not by the order in which replies arrive.
            point = bytes(data.read(8))
            state = self.adapter.reverse['block_state'][data.varint()]
            action = data.varint()
            check((point, action) in self.pending, 'unsolicited break response', action, point)
            self.pending.remove((point, action))
            check(boolean(data) and (action != 2 or state == 0),
                  'rejected or changed break', action, state, point)
            data.finish()
            self.replies += 1
            return None  # Terrain still requires a real BLOCK_UPDATE.
        if self.protocol == 755:
            if name == 'CONTAINER_SET_CONTENT':
                window, count = data.unpack('>BH')
                check(window <= 127 and 0 < count <= 256, 'invalid 1.17 menu')
                # Zero is local only. The shared route needs an integer for
                # its inventory model, but this protocol has no state field.
                self.menu = b'\x12' + fp.vi(window) + b'\0' + fp.vi(count)
                self.menu += b''.join(self.adapter.stack(data) for _ in range(count))
                data.finish()
                return None
            if name == 'CONTAINER_SET_SLOT':
                body = body[:1] + b'\0' + body[1:]
        return super().translate(pid, body)

    def at_boundary(self):
        return super().at_boundary() and self.chunk is self.menu is None and not self.pending

    def evidence(self):
        report = super().evidence()
        check(self.listed and self.chunk is self.menu is None and not self.pending,
              'incomplete profile, chunk, menu or break receipt')
        if self.protocol <= 758:
            check(self.replies + self.hand_actions == self.outbound['PLAYER_ACTION'], 'missing dig ACK', self.replies)
        if self.protocol <= 756:
            check(self.lights == len(self.terrain), 'incomplete terrain lighting')
        if self.protocol == 755:
            check(self.cursors > 0 or (self.stage != 'route' and not self.outbound['CONTAINER_CLICK']),
                  'no carried item observations')
        report.update(position_acks=self.replies, split_lights=self.lights, split_cursors=self.cursors)
        return report


if __name__ == '__main__':
    main(LegacyAdapter, range(755, 761), 760)
