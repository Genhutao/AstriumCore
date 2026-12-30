"""Independent mixed-room player list and entity observer. Never simulates a missing frame."""
from dataclasses import dataclass, field
import hashlib
import json
import math
from pathlib import Path
import struct
import time
import uuid

from release_chunks import require
import preview_equipment
from release_wire import offline_id, settings
from run_preview_navigation import Pose


@dataclass(frozen=True)
class Wire:
    info: int
    unlist: int
    spawn: int
    remove: int
    relative: int
    absolute: int
    head: int
    player_type: int
    equipment: int
    animation: int
    swing: int


def load_catalog():
    rows = json.loads(Path(__file__).with_name('legacy_presence_packets.json').read_text('utf8'))
    digest = hashlib.sha256(json.dumps(rows, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
    require(digest == '3630944a32c6a350338fa42adc2028b881689fe4ffc90a105eb6e1a0a01abb9a',
            'changed presence packet catalog')
    return {int(protocol): Wire(*wire) for protocol, wire in rows.items()}


LAYOUT = load_catalog()


def client_information(protocol, listed, *, filtered=False, visibility=0):
    require(protocol >= 757, 'this client has no listing preference')
    packet_id = (14 if protocol >= 775 else 13 if protocol >= 771 else 12 if protocol >= 768 else
                 10 if protocol >= 766 else 9 if protocol >= 764 else 8 if protocol in (760, 762, 763) else
                 7 if protocol >= 759 else 5)
    body = bytearray(settings(protocol, view=2))
    body[7] = visibility  # en_us prefix, locale and radius
    body[-3 if protocol >= 768 else -2] = int(filtered)
    body[-2 if protocol >= 768 else -1] = int(listed)
    return packet_id, bytes(body)


def u8(data):
    return data.read(1)[0]


def angle(degrees):
    return math.floor(degrees * 256 / 360.) & 255


def read_identity(data):
    return str(uuid.UUID(bytes=bytes(data.read(16))))


@dataclass
class Entity:
    entity: int
    name: str
    position: tuple
    yaw: int
    pitch: int
    head: int
    held: list = field(default_factory=lambda: [None, None])

    def matches(self, pose):
        return self.position == (pose.x, pose.y, pose.z) and self.yaw == self.head == angle(pose.yaw) and \
               self.pitch == angle(pose.pitch)


class Observer:
    def __init__(self, protocol, name):
        self.protocol, self.wire, self.name = protocol, LAYOUT[protocol], name
        self.names, self.listed, self.entities, self.events = {}, set(), {}, []

    def active(self):
        return {actor.name: actor for actor in self.entities.values()}

    def receive(self, kind, data):
        ids, p = self.wire, self.protocol
        if kind == ids.info:
            action = u8(data)
            require(data.varint() == 1, 'invalid roster update length')
            uid = read_identity(data)
            if p < 761 and action == 4:
                self.forget(uid)
            elif p >= 761 and action == 8:
                require(self.names.get(uid) == self.name, 'unexpected partial roster entry')
                listed = u8(data)
                require(listed in (0, 1), 'bad listing flag')
                (self.listed.add if listed else self.listed.discard)(self.name)
                self.events.append(('listed', self.name, listed))
            else:
                require(action == (13 if p >= 761 else 0), 'unexpected roster action')
                name = data.string()
                require(uid == str(offline_id(name)) and uid not in self.names and name not in self.names.values(),
                        'wrong or reused roster identity')
                require(data.varint() == 0 and data.varint() == 1, 'unexpected properties or mode')
                if p >= 761:
                    listed = u8(data)
                    require(listed == int(name != self.name), 'unexpected initial listing state')
                else:
                    require(data.varint() == 0 and u8(data) == 0 and (p < 759 or u8(data) == 0),
                            'unexpected latency, display name or key')
                    listed = 1
                self.names[uid] = name
                if listed:
                    self.listed.add(name)
                self.events.append(('add', name, uid, listed))
        elif p >= 761 and kind == ids.unlist:
            require(data.varint() == 1, 'invalid roster removal length')
            self.forget(read_identity(data))
        elif kind == ids.spawn:
            entity, uid = data.varint(), read_identity(data)
            name = self.names.get(uid)
            require(entity > 1 and entity not in self.entities and name in self.listed and
                    name != self.name and name not in self.active(), 'invalid remote entity')
            if p >= 764:
                require(data.varint() == ids.player_type, 'unexpected entity type')
            xyz = data.unpack('>ddd')
            if p < 764:
                yaw, pitch = data.unpack('>BB')
                head = yaw
                if p < 573:
                    require(u8(data) == 255, 'expected empty entity metadata')
            else:
                if p >= 773:
                    require(u8(data) == 0, 'unexpected packed initial motion')
                pitch, yaw, head = data.unpack('>BBB')
                require(yaw == head and data.varint() == 0 and (p >= 773 or data.read(6) == bytes(6)),
                        'wrong initial look or movement')
            self.entities[entity] = Entity(entity, name, xyz, yaw, pitch, head)
            self.events.append(('spawn', name, entity, xyz, yaw, pitch))
        elif kind == ids.equipment:
            entity = data.varint()
            require(entity in self.entities, 'equipment for an invisible player')
            actor = self.entities[entity]
            actor.held = preview_equipment.equipment(data, p, actor.held)
            self.events.append(('equipment', actor.name, entity, actor.held.copy()))
        elif kind == ids.animation:
            entity = data.varint()
            require(entity in self.entities, 'gesture from an invisible player')
            hand = preview_equipment.gesture(data, p)
            self.events.append(('swing', self.entities[entity].name, entity, hand))
        elif kind == ids.remove:
            if p != 755:
                require(data.varint() == 1, 'invalid entity removal length')
            entity = data.varint()
            require(entity in self.entities, 'removing a missing entity')
            self.events.append(('remove', self.entities.pop(entity).name, entity))
        elif kind in (ids.relative, ids.absolute, ids.head):
            entity = data.varint()
            require(entity in self.entities, 'moving a missing entity')
            actor = self.entities[entity]
            if kind == ids.head:
                actor.head = u8(data)
                require(actor.head == actor.yaw, 'head differs from body yaw')
                self.events.append(('head', actor.name, entity, actor.head))
            else:
                relative = kind == ids.relative
                if p >= 777:
                    require(data.varint() == 0, 'expected linear movement without steps')
                if relative:
                    delta = data.unpack('>hhh')
                    actor.position = tuple(x + d/4096 for x, d in zip(actor.position, delta))
                else:
                    actor.position = data.unpack('>ddd')
                    if 768 <= p < 777:
                        require(data.read(24) == bytes(24), 'unexpected absolute movement velocity')
                if not relative and p >= 768:
                    yaw, pitch = data.unpack('>ff')
                    actor.yaw, actor.pitch = angle(yaw), angle(pitch)
                    if p >= 778:
                        actor.head = angle(data.unpack('>f')[0])
                else:
                    actor.yaw, actor.pitch = data.unpack('>BB')
                if not relative or p < 777:
                    require(u8(data) == 0, 'unexpected on-ground flag')
                self.events.append(('relative' if relative else 'absolute', actor.name, entity,
                                    actor.position, actor.yaw, actor.pitch))
        else:
            return False
        data.finish()
        return True

    def forget(self, uid):
        require(uid in self.names, 'unlisting an unknown profile')
        name = self.names.pop(uid)
        require(name != self.name and name not in self.active() and name in self.listed,
                'profile removed before its entity')
        self.listed.remove(name)
        self.events.append(('forget', name, uid))

    def roster(self, expected):
        return self.listed == expected and set(self.names.values()) == expected and \
               set(self.active()) == expected - {self.name}


class Visible:
    """Mixin for a Builder. Peer packets can interleave with other PLAY replies."""
    def __init__(self, wire, port, name, stored, protocol, *args):
        self.observer = Observer(protocol, name)
        super().__init__(wire, port, name, stored, protocol, *args)
        if 757 <= protocol < 764:
            self.wire.send(*client_information(protocol, True))
            self.where()

    def extra(self, kind, data):
        return self.observer.receive(kind, data) or super().extra(kind, data)

    def consume(self, expected=None):
        kind, data = self.wire.receive()
        if kind == expected:
            return data
        if kind == self.profile.heartbeat:
            payload = bytes(data.read(8))
            data.finish()
            self.wire.send(self.profile.reply, payload)
            self.keepalives.append(struct.unpack('>q', payload)[0])
        else:
            require(self.observer.receive(kind, data), f'unexpected interleaved frame {kind:#x}')
        return None

    def take(self, expected):
        for _ in range(48):
            reply = self.consume(expected)
            if reply is not None:
                return reply
        raise ValueError('too many unsolicited packets')

    def wait_for(self, predicate):
        original = getattr(self.wire, 'deadline', None)
        if original is not None:
            self.wire.deadline = min(original, time.monotonic() + 8)
        try:
            for _ in range(48):
                if predicate(self.observer):
                    return
                self.consume()
            raise ValueError('missing presence event')
        finally:
            if original is not None:
                self.wire.deadline = original

    def peers(self, expected):
        self.wait_for(lambda view: view.roster(expected))

    def visible_at(self, name, pose):
        self.wait_for(lambda view: name in view.active() and view.active()[name].matches(pose))


def matching_rosters(players):
    names = {client.observer.name for client in players}
    for client in players:
        client.peers(names)
        for name in names - {client.observer.name}:
            client.visible_at(name, client.spawn)


def matching_hands(players):
    for client in players:
        for actor in players:
            if actor is client:
                continue
            expected = [actor.items[actor.selection], actor.items[36]]
            name = actor.observer.name
            client.wait_for(lambda view: name in view.active() and view.active()[name].held == expected)


def exercise_selection(players, actor):
    for slot in (8, 0):
        actor.wire.send(actor.layout.select, struct.pack('>h', slot))
        actor.selection = slot
        matching_hands(players)


def gesture(players, actor, hand, operation=None):
    """Observe a new hand action on every other connection, including 26.3+'s implicit swing."""
    peers = [p for p in players if p is not actor]
    start = [len(p.observer.events) for p in peers]
    if operation:
        operation()
    swing = actor.observer.wire.swing
    if swing >= 0:
        actor.wire.send(swing, bytes((hand,)))
    else:
        require(operation, '26.3+ needs an actual edit to swing')
    for client, offset in zip(peers, start):
        client.wait_for(lambda view: any(e[0] == 'swing' and e[1] == actor.observer.name and e[3] == hand
                                         for e in view.events[offset:]))


CHAT_DISABLED = 'Enable player listing and full unfiltered chat first.'
CHAT_LIMIT = 'Use /preview say with up to 192 bytes of plain text.'


def exercise_chat(players):
    """Check literals, per-player opt-outs and exact delivery to the remaining roster."""
    host, *guests = players
    # Use the final visible guest to check filtering even when listed. Their
    # next /where acts as a barrier and rejects any unexpected chat as well.
    muted = next((p for p in guests[1:] if p.profile.protocol >= 757), None)
    if muted:
        muted.wire.send(*client_information(muted.profile.protocol, True, filtered=True))
        muted.message('say filtered', CHAT_DISABLED)
    for index, sender in enumerate(guests):
        sender.message('say ' + 'x' * 193, CHAT_LIMIT)
        message = f'v{sender.profile.protocol} 一起建设🧱 "<>&=\\\''
        expected = f'[{sender.observer.name}] {message}'
        sender.message('say ' + message, expected)
        for recipient in players:
            if recipient not in (sender, muted):
                recipient.receive(message=expected)
        if index == 0 and muted:
            muted.where()
            muted.wire.send(*client_information(muted.profile.protocol, False))
            muted.message('say unlisted', CHAT_DISABLED)
            matching_rosters([p for p in players if p is not muted])
            muted.wire.send(*client_information(muted.profile.protocol, True))
            muted.where()
            matching_rosters(players)
            muted = None


def exercise(players, *, chat=False):
    """Synchronize only after receiving a real update for each requested state."""
    host, *visitors = players
    matching_rosters(players)
    name = host.observer.name
    for actor in visitors:
        if actor.profile.protocol < 757:
            continue
        actor.wire.send(*client_information(actor.profile.protocol, False))
        actor.where()
        remaining = [client for client in players if client is not actor]
        matching_rosters(remaining)
        if chat:
            actor.message('say unlisted', CHAT_DISABLED)
            actor.wire.send(*client_information(actor.profile.protocol, True, visibility=1))
            actor.message('say commands only', CHAT_DISABLED)
            matching_rosters(players)
            actor.wire.send(*client_information(actor.profile.protocol, False))
            actor.where()
            matching_rosters(remaining)
        actor.wire.send(*client_information(actor.profile.protocol, True))
        actor.where()
        matching_rosters(players)
    for pose in (Pose(-23., 4.25, -39., 90., -45.), Pose(-10.5, 4., -39.5, 180., 0.)):
        host.walk(pose)
        for actor in visitors:
            actor.visible_at(name, pose)
    host.walk(Pose(-2.5, 4., -18.5, 270., 0.))
    for actor in visitors:
        actor.wait_for(lambda view: name in view.listed and name not in view.active())
    host.wait_for(lambda view: not view.active())
    host.walk(host.spawn)
    matching_rosters(players)
    for actor in visitors:
        short = Pose(-24., 4.25, -40., 270., 45.)
        actor.walk(short)
        host.visible_at(actor.observer.name, short)
        actor.walk(actor.spawn)
        host.visible_at(actor.observer.name, actor.spawn)
    if chat:
        exercise_chat(players)
