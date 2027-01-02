"""Read the actor fields used by the survival controller on 1.17–26.4.

Only the observations consumed by the controller are normalized. The gzip
capture and stock-client verifier always receive the original wire frames.
"""

import json
import math
import struct

import functional_probe as fp
from survival_route_compat import Payload
from survival_route_probe import check


def lp_vector(row):
    first, = row.unpack('>B')
    if not first:
        return (0., 0., 0.)
    bits = first | row.unpack('>B')[0] << 8 | row.unpack('>I')[0] << 16
    scale = bits & 3
    if bits & 4:
        scale |= row.varint() << 2
    check(0 < scale < (1 << 32), 'invalid vector scale')
    return tuple(scale * (((bits >> n) & 32767) / 16383. - 1.) for n in (3, 18, 33))


def fixed_vector(row):
    return tuple(n / 8000. for n in row.unpack('>hhh'))


# Types from the audited 774 registry. This is intentionally not a general
# metadata converter. For other types the route reads no metadata.
BLAZE, ENDERMAN, DRAGON, ORB, ITEM = 14, 41, 43, 49, 71
FIELDS = {BLAZE: {16: 0}, ENDERMAN: {17: 8, 18: 8}, DRAGON: {9: 3, 16: 1}, ITEM: {8: 7}}


class EntityPackets:
    def __init__(self, adapter):
        self.adapter = adapter
        self.protocol = adapter.protocol
        self.types = {}
        self.pending = None

    def attack(self, raw):
        data = Payload(raw)
        uid = data.varint()
        check(uid > 0 and data.varint() == 1 and data.read(1) == b'\0', 'not a normal attack')
        data.finish()
        # Clients in this span number the head from root instead of root+1.
        if 764 <= self.protocol < 769 and self.types.get(uid - 1) == DRAGON:
            uid -= 1
        if self.protocol >= 775:
            return 'ATTACK', fp.vi(uid)
        return 'INTERACT', fp.vi(uid) + b'\1\0'

    def spawn(self, name, data):
        uid = data.varint()
        if name == 'ADD_EXPERIENCE_ORB':
            check(self.protocol < 770, 'unexpected dedicated orb spawn')
            uuid, kind = bytes(16), ORB  # No UUID on old orb packets.
            xyz = data.unpack('>ddd')
            value, = data.unpack('>h')
            check(value > 0, 'invalid orb', value)
            pitch = yaw = head = 0
        else:
            uuid = bytes(data.read(16))
            kind = self.adapter.reverse['entity_type'][data.varint()]
            check(kind != 65535, 'unmapped actor')
            xyz = data.unpack('>ddd')
            if self.protocol < 759:
                if name == 'ADD_MOB':
                    yaw, pitch, head = data.unpack('>bbb')
                    value = 0
                else:
                    pitch, yaw, value = data.unpack('>bbi')
                    head = yaw
                fixed_vector(data)
            else:
                check(name == 'ADD_ENTITY', 'unexpected separate mob spawn')
                if self.protocol >= 773:
                    lp_vector(data)
                pitch, yaw, head = data.unpack('>bbb')
                value = data.varint()
                if self.protocol <= 772:
                    fixed_vector(data)
            if kind == 51:  # Falling block data is a block-state id.
                value = self.adapter.reverse['block_state'][value]
        data.finish()
        check(uid > 0 and all(map(math.isfinite, xyz)), 'invalid spawn', uid, xyz)
        self.types[uid] = kind
        # parse_add_entity consumes identity, angles and coordinates only.
        # Actual projectile velocities come from sync or split motion below.
        return (b'\1' + fp.vi(uid) + uuid + fp.vi(kind) + struct.pack('>dddBbbb', *xyz, 0, pitch, yaw, head)
                + fp.vi(value))

    def metadata(self, data):
        uid = data.varint()
        kind = self.types.get(uid)
        if kind not in FIELDS:
            # 1.17/1.18 have no prediction sequence. Require the actual
            # LivingEntity hand notification for the player raising a shield.
            field = bytes(data.data[data.offset:])
            if self.protocol <= 758 and field in (b'\x08\0\0\xff', b'\x08\0\1\xff', b'\x08\0\3\xff'):
                return b'\x61' + fp.vi(uid) + field
            return None
        normalized = bytearray(b'\x61' + fp.vi(uid))
        seen = set()
        while True:
            index, = data.unpack('>B')
            if index == 255:
                break
            expected = 0 if index == 0 else FIELDS[kind].get(index)
            tag = data.varint()
            if expected is None and kind != DRAGON:
                # The controller never reads unrelated tracked fields.
                return None
            check(index not in seen and expected is not None and
                  tag == expected - (self.protocol < 761 and expected > 2),
                  'unexpected metadata field', kind, index, tag)
            seen.add(index)
            normalized.extend((index, expected))
            if expected == 1:
                normalized.extend(fp.vi(data.varint()))
            elif expected == 3:
                normalized.extend(data.read(4))
            elif expected == 7:
                normalized.extend(self.adapter.stack(data))
            else:
                value, = data.unpack('>B')
                check(expected != 8 or value <= 1, 'non-boolean flag', index, value)
                normalized.append(value)
        data.finish()
        return bytes(normalized) + b'\xff'

    def split(self, data):
        uid = data.varint()
        if self.protocol >= 777:
            check(data.varint() == 0, 'expected linear position')
            xyz = data.unpack('>ddd')
            yaw, pitch = data.unpack('>ff')
            if self.protocol >= 778:
                head, = data.unpack('>f')
                check(math.isfinite(head), 'invalid head rotation')
        else:
            xyz = data.unpack('>ddd')
            yaw, pitch = (n * (360. / 256) for n in data.unpack('>bb'))
        ground, = data.unpack('>B')
        data.finish()
        check(ground <= 1 and all(map(math.isfinite, (*xyz, yaw, pitch))), 'invalid split position')
        self.pending = (uid, xyz, yaw, pitch, ground)

    def translate(self, name, raw):
        if self.pending is not None:
            data = Payload(raw)
            uid, xyz, yaw, pitch, ground = self.pending
            check(name == 'SET_ENTITY_MOTION' and data.varint() == uid, 'unpaired velocity', uid, name)
            velocity = (fixed_vector if self.protocol < 768 else lp_vector)(data)
            data.finish()
            self.pending = None
            pose = fp.vi(uid) + struct.pack('>6dff', *xyz, *velocity, yaw, pitch)
            if self.types.get(uid) == ORB:
                return b'\x7b' + pose + struct.pack('>iB', 0, ground)
            return b'\x23' + pose + bytes([ground])
        if name in ('ADD_ENTITY', 'ADD_MOB', 'ADD_EXPERIENCE_ORB'):
            return self.spawn(name, Payload(raw))
        if name == 'SET_ENTITY_DATA':
            return self.metadata(Payload(raw))
        if name in ('REMOVE_ENTITY', 'REMOVE_ENTITIES'):
            data = Payload(raw)
            count = 1 if name == 'REMOVE_ENTITY' else data.varint()
            check(0 <= count <= 65536, 'bad actor count', count)
            for _ in range(count):
                self.types.pop(data.varint(), None)
            data.finish()
            return b'\x4b' + (b'\1' if name == 'REMOVE_ENTITY' else b'') + raw
        if ((name == 'ENTITY_POSITION_SYNC' and self.protocol >= 777) or
                (name == 'TELEPORT_ENTITY' and self.protocol < 768)):
            return self.split(Payload(raw))
        if name == 'RESPAWN':
            self.types.clear()
        if name == 'BOSS_EVENT' and self.protocol <= 764 and raw[16] == 0:
            from dragon_battle_probe import TITLE, TITLE_NBT
            data = Payload(raw[17:])
            check(json.loads(data.string()) == {'translate': TITLE.decode()}, 'unexpected boss title')
            tail = bytes(data.read(7))
            data.finish()
            raw = raw[:17] + TITLE_NBT + tail
        if name in ('BOSS_EVENT', 'ENTITY_POSITION_SYNC', 'TELEPORT_ENTITY', 'TAKE_ITEM_ENTITY',
                    'SET_EXPERIENCE', 'EXPLODE'):
            return fp.vi(self.adapter.core.cb[name]) + raw
        return None
