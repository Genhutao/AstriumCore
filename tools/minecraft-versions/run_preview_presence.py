#!/usr/bin/env python3
"""Exercise 26.4 spectator visibility, listing consent, room isolation and disconnect cleanup."""
import argparse
from contextlib import contextmanager, ExitStack
from dataclasses import replace
import json
import math
import os
from pathlib import Path
import shutil
import socket
import struct
import time
import uuid

import preview_equipment
import preview_transport
from release_chunks import require
from release_wire import offline_id, settings
from run_play393_dual import bounded_int, write_json
from run_preview_navigation import (Modern, file_hash, listener, snapshot, status, verify_modern_chunks)
from run_release_play import free_ports
from test_native_778 import (BUNDLE_FILES, BUNDLE_SHA256, TERRAIN_FILE, TERRAIN_SHA256,
                             refusal)
from test_native_778_roam import BATCH_FINISH, BATCH_START, Pose, Wire
from test_native_778_sessions import FULL_REFUSAL
from viaproxy import LOOPBACK, Payload

ADD, SYNC, UNLIST, INFO, REMOVE = 1, 0x24, 0x47, 0x48, 0x4f
EQUIPMENT, GESTURE = 0x69, 0x7c
PEER_KINDS = {ADD, SYNC, UNLIST, INFO, REMOVE, EQUIPMENT, GESTURE}


def information(show):
    body = settings(778)
    require(body[-3:] == b'\0\x01\0', 'unexpected listing field')
    return body[:-2] + bytes((show, 0))


def packed(angle):
    return math.floor((angle % 360) * 256 / 360) % 256


class PeerWire(Wire):
    """Track each client's tab entries and entity lifetimes from actual wire frames."""
    game_mode = 3

    def __init__(self, sock, name, frames, session):
        super().__init__(sock)
        self.name, self.frames, self.session = name, frames, session
        self.profile = offline_id(name)
        self.listed = False
        self.names, self.entities, self.positions = {}, {}, {}
        self.hands, self.gestures = {}, []
        self.active = self.inside_batch = False
        self.updates = 0

    def apply(self, kind, payload, raw):
        require(not self.inside_batch, 'peer update interleaved with a terrain batch')
        data = Payload(payload)
        if kind == INFO:
            flags = data.read(1)[0]
            require(flags in (8, 13) and data.varint() == 1, 'unexpected Player Info actions or count')
            key = uuid.UUID(bytes=bytes(data.read(16)))
            if flags == 8:
                enabled = data.read(1)[0]
                require(key == self.profile and enabled == int(not self.listed), 'bad self listing transition')
                self.listed = bool(enabled)
            else:
                name = data.string()
                require(key != self.profile and key not in self.names and key == offline_id(name),
                        'duplicate, incorrect or local peer identity')
                require(data.varint() == 0 and data.varint() == self.game_mode and data.read(1) == b'\x01',
                        'peer has an unexpected listing or game mode')
                self.names[key] = name
        elif kind == UNLIST:
            require(data.varint() == 1, 'wrong Player Info Remove count')
            key = uuid.UUID(bytes=bytes(data.read(16)))
            require(key in self.names and self.names[key] not in self.positions, 'unlisted an active or unknown player')
            del self.names[key]
        elif kind == ADD:
            eid = data.varint()
            key = uuid.UUID(bytes=bytes(data.read(16)))
            player_type = 161 if self.protocol == 778 else 159
            require(eid > 1 and eid not in self.entities and key in self.names and data.varint() == player_type,
                    'unknown, duplicate or non-player spawn')
            xyz = data.unpack('>ddd')
            motion, pitch, yaw, head = data.unpack('>BBBB')
            name = self.names[key]
            require(name not in self.positions and motion == 0 and head == yaw and data.varint() == 0,
                    'invalid spectator spawn data')
            self.entities[eid] = name
            self.positions[name] = (eid, xyz, (yaw, pitch), True)
            self.hands[name] = [None, None]
        elif kind in (EQUIPMENT, GESTURE):
            eid = data.varint()
            require(self.game_mode == 1 and eid in self.entities, 'gesture or item from invisible builder')
            name = self.entities[eid]
            if kind == EQUIPMENT:
                self.hands[name] = preview_equipment.equipment(data, self.protocol, self.hands[name])
            else:
                self.gestures.append((name, preview_equipment.gesture(data, self.protocol)))
        elif kind == SYNC:
            eid = data.varint()
            require(eid in self.entities and data.varint() == 0, 'unexpected actor or position path')
            xyz = data.unpack('>ddd')
            yaw, pitch = data.unpack('>ff')
            head = data.unpack('>f')[0] if self.protocol == 778 else yaw
            ground = data.read(1)[0]
            require(yaw == head and ground == 0 and all(map(math.isfinite, (*xyz, yaw, pitch))),
                    'invalid peer rotation, position or on-ground flag')
            self.positions[self.entities[eid]] = (eid, xyz, (yaw, pitch), False)
        elif kind == 0x56 and self.protocol == 777:
            eid = data.varint()
            require(eid in self.entities, 'head rotation for unknown peer')
            _, _, (yaw, _), spawn = self.positions[self.entities[eid]]
            require(not spawn and data.read(1)[0] == packed(yaw), 'stale or incorrect head rotation')
        elif kind == REMOVE:
            require(data.varint() == 1, 'wrong entity removal count')
            eid = data.varint()
            require(eid in self.entities, 'unknown entity removal')
            del self.hands[self.entities[eid]]
            del self.positions[self.entities.pop(eid)]
        else:
            raise ValueError(f'unexpected non-presence packet {kind:#x}')
        data.finish()
        self.updates += 1
        wire_id = kind - int(self.protocol == 777 and kind > 2)
        self.frames.append({'session': self.session, 'id': wire_id, 'frame': raw.hex()})

    def recv(self, deadline, play):
        while True:
            kind, body, raw = super().recv(deadline, play)
            if play and kind in (BATCH_START, BATCH_FINISH):
                self.inside_batch = kind == BATCH_START
            if not play or not self.active or (kind not in PEER_KINDS and not (self.protocol == 777 and kind == 0x56)):
                return kind, body, raw
            self.apply(kind, body, raw)

    def await_state(self, condition, label):
        until = time.monotonic() + 8
        try:
            while not condition():
                self.apply(*super().recv(until, True))
        except TimeoutError as error:
            raise ValueError(f'{self.name}: {label}, peers={self.names}, visible={self.positions}') from error

    def roster(self, listed, names, visible=None):
        expected = set(names)
        visible = set(visible) if visible is not None else expected
        self.await_state(lambda: self.listed == listed and set(self.names.values()) == expected and
                         set(self.positions) == visible, f'expected {expected}, visible={visible}')

    def pose(self, name, wanted, *, previous=None):
        def matches():
            if name not in self.positions:
                return False
            eid, xyz, rotation, spawn = self.positions[name]
            expected = (packed(wanted.yaw), packed(wanted.pitch)) if spawn else (wanted.yaw, wanted.pitch)
            return eid != previous and xyz == (wanted.x, wanted.y, wanted.z) and rotation == expected
        self.await_state(matches, f'expected {name} at {wanted}')
        return self.positions[name][0]

    def stable(self, label):
        start = self.updates
        self.quiet(.21, label)
        require(self.updates == start, f'unexpected peer traffic during {label}')


class Peer(Modern):
    ended = False

    def listing(self, value):
        self.wire.send(b'\x0e' + information(value))

    def terminal(self, reason):
        kind, body, _ = self.wire.recv(time.monotonic() + 24, True)
        expected = b'\x08' + len(reason).to_bytes(2, 'big') + reason.encode('ascii')
        require(kind == 0x21 and body == expected, f'wrong 26.4 disconnect: {kind}, {body!r}')
        require(not self.wire.buf and not self.socket.recv(1), 'unexpected trailing disconnect bytes')
        self.ended = True
        self.record('disconnect', reason=reason)

    def reset_connection(self):
        linger = struct.pack('HH' if os.name == 'nt' else 'ii', 1, 0)
        self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, linger)
        self.socket.close()
        self.ended = True
        self.record('reset')


class Room:
    wire_type = PeerWire
    peer_type = Peer

    def __init__(self, root, port, report):
        self.root, self.port, self.report = root, port, report
        (root / 'frames').mkdir()
        self.sessions = {}

    def count(self, online):
        status(self.port, 778, online, capacity=self.report['capacity'])
        if self.report.get('registry_777'):
            status(self.port, 777, online, capacity=self.report['capacity'])
        self.report['counts'].append(online)

    @contextmanager
    def connect(self, name, *, show=True, delayed=False, duplicate=False):
        case = f'{len(self.sessions):02}-{name}'
        with socket.create_connection((LOOPBACK, self.port), timeout=8) as sock, \
                preview_transport.capture(sock, self.root, case) as captured:
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            wire = self.wire_type(captured, name, self.report['peer_frames'], case)
            protocol = wire.protocol = self.report.get('protocols', {}).get(case, 778)
            require(protocol in (777, 778) and (protocol == 778 or self.report.get('registry_777')),
                    'unconfigured natural terrain protocol')
            alternate = protocol == 777
            store = self.root / ('frames-777' if alternate else 'frames')
            store.mkdir(exist_ok=True)
            chunks = self.report.setdefault('chunks_777' if alternate else 'chunks', {})
            peer = self.peer_type(wire, self.port, self.report['events'], chunks, store, name, .2)
            peer.socket = sock
            session = str(peer.begin_login())
            require(session not in self.sessions, 'session ID reused at reconnect')
            self.sessions[session] = case
            peer.begin_config()
            if show is not None:
                wire.send(b'\x00' + information(show))
            matched = case not in self.report.get('full_nbt', ())
            directory = self.root / ('registry-777' if alternate else 'registry')
            bundle = (directory / BUNDLE_FILES[0 if matched else 1].replace('778', str(protocol))).read_bytes()
            peer.finish_config_offer(b'\x01' + peer.core_pack() if matched else b'\0', bundle)
            if duplicate:
                wire.send(b'\x03')
                peer.terminal('This preview player is already connected')
            else:
                peer.enter_play(bundle)
                wire.active = True
                if not delayed:
                    peer.ack('spawn')
            yield peer
            if not peer.ended:
                peer.where()
                require(not wire.buf, 'unexpected bytes after final barrier')
                sock.shutdown(socket.SHUT_WR)
                sock.settimeout(6)
                require(not sock.recv(1), 'unexpected bytes after client EOF')
                peer.record('closed', keepalives=wire.keepalives)
        self.report['sessions'][case] = {
            'session_id': session, 'profile': str(peer.profile), 'listed': show,
            'duplicate': duplicate, 'protocol': protocol, 'matching_core': matched,
            'keepalives': wire.keepalives,
            'received_sha256': file_hash(self.root / (case + '.received.gz')),
            'sent_sha256': file_hash(self.root / (case + '.sent.gz'))}


def movement(a, b):
    a.wire.roster(True, [b.name])
    b.wire.roster(True, [a.name])
    initial_id = a.wire.pose(b.name, b.spawn)
    b.wire.pose(a.name, a.spawn)
    b.wire.send(b'\x20' + struct.pack('>ffB', -57.25, 22.5, 0))
    b.pose = replace(b.pose, yaw=-57.25, pitch=22.5)
    a.wire.pose(b.name, b.pose)
    b.pose = b.aim(0, 0, ox=12.125, oz=12.875, yaw=10.5, pitch=-1.5)
    b.move(b.pose, 'same chunk')
    a.wire.pose(b.name, b.pose)
    for offset in (1, 2):
        b.step(b.aim(offset, offset), 'approach edge')
        a.wire.pose(b.name, b.pose)
    outside = b.aim(3, 3)
    b.move(outside, 'cross outside observer window')
    b.update(outside, 'withhold ACK')
    a.wire.stable('unconfirmed position change')
    b.ack('commit new window')
    a.wire.roster(True, [b.name], [])
    b.wire.roster(True, [a.name], [])
    a.step(a.aim(1, 1), 'observer approaches')
    require(a.wire.pose(b.name, outside) == initial_id, 'entity ID changed on visibility transition')
    b.wire.pose(a.name, a.pose)
    b.jump('spawn', b.spawn)
    a.wire.pose(b.name, b.pose)
    a.jump('spawn', a.spawn)
    b.wire.pose(a.name, a.pose)
    a.wire.stable('stationary spectators')
    b.listing(False)
    a.wire.roster(True, [])
    b.wire.roster(False, [a.name])
    b.listing(True)
    b.wire.roster(True, [a.name])
    a.wire.roster(True, [b.name])
    a.wire.pose(b.name, b.pose)


def exercise(room, isolated, timeout):
    room.count(0)
    with room.connect('RoomA') as a:
        room.count(1)
        a.wire.roster(True, [])
        with room.connect('RoomB', delayed=True) as b:
            room.count(2)
            a.wire.stable('B awaiting initial terrain acknowledgement')
            b.ack('spawn')
            movement(a, b)
            for duplicate in ('RoomA', 'rooma'):
                with room.connect(duplicate, duplicate=True):
                    room.count(2)
            if isolated:
                with isolated.connect('RoomA') as other, isolated.connect('Second') as visitor:
                    isolated.count(2)
                    other.wire.roster(True, [visitor.name])
                    visitor.wire.roster(True, [other.name])
                    a.wire.stable('separate world')
                    b.wire.stable('separate world')
                    other.wire.stable('separate world')
                isolated.count(0)
            with room.connect('RoomC', show=None) as c:
                c.wire.roster(False, [a.name, b.name])
                a.wire.stable('missing Client Information')
                c.listing(True)
                a.wire.roster(True, [b.name, c.name])
                b.wire.roster(True, [a.name, c.name])
                c.wire.roster(True, [a.name, b.name])
                with room.connect('RoomD') as d:
                    room.count(4)
                    for player in (a, b, c, d):
                        player.wire.roster(True, {a.name, b.name, c.name, d.name} - {player.name})
                    refusal(room.port, 778, FULL_REFUSAL)
                    d.reset_connection()
                room.count(3)
                a.wire.roster(True, [b.name, c.name])
                b.wire.roster(True, [a.name, c.name])
                c.wire.roster(True, [a.name, b.name])
            a.wire.roster(True, [b.name])
            b.wire.roster(True, [a.name])
            first_id = a.wire.pose(b.name, b.spawn)
        room.count(1)
        # Rejoin before the observer consumes any departure frames.
        for attempt in range(4):
            with room.connect('RoomB') as again:
                room.count(2)
                first_id = a.wire.pose(again.name, again.spawn, previous=first_id)
                again.wire.roster(True, [a.name])
                if attempt == 1:
                    again.reset_connection()
                if attempt == 2:
                    again.wire.send(b'\x0e' + information(True) + b'\0')
                    again.terminal('Invalid 26.4 preview client information')
                if attempt == 3 and timeout:
                    target = again.aim(1, 1)
                    again.move(target, 'timeout while peer is visible')
                    again.update(target, 'no batch reply')
                    again.terminal('26.4 preview chunk batch acknowledgement timed out')
            room.count(1)
        a.wire.roster(True, [])
        a.wire.stable('all peers departed')
        a.where()
    room.count(0)
    with room.connect('RoomA', show=False) as last:
        last.wire.roster(False, [])
        last.wire.stable('all old entities and names removed')
    room.count(0)


def stage(root, source, registry, before, capacity):
    shutil.copytree(source, root / 'world')
    require(snapshot(root / 'world') == before, 'staging changed natural world')
    (root / 'registry').mkdir()
    for name, digest in zip([*BUNDLE_FILES, TERRAIN_FILE], [*BUNDLE_SHA256, TERRAIN_SHA256], strict=True):
        target = root / 'registry' / name
        shutil.copy2(registry / name, target)
        require(file_hash(target) == digest, f'wrong registry asset {name}')
    return {'presence': True, 'capacity': capacity, 'chunks': {}, 'events': [], 'sessions': {},
            'world_before': before, 'peer_frames': [], 'counts': []}


def run(args):
    world = args.modern_world.resolve(strict=True)
    out = args.out.resolve()
    for path in (world, args.registry, args.oracle):
        require(not out.is_relative_to(path.resolve()), 'output inside an input directory')
    out.mkdir(parents=True)
    exe = out / 'native' / args.host.name
    exe.parent.mkdir()
    bridge = exe.with_name('mcchajian_bridge.dll')
    shutil.copy2(args.host, exe)
    shutil.copy2(args.host.with_name(bridge.name), bridge)
    before = snapshot(world)
    rooms = {}
    report = {'schema': 'astrium.preview-presence.v1', 'passed': False, 'host_sha256': file_hash(exe),
              'bridge_sha256': file_hash(bridge), 'rooms': rooms, 'timeout_exercised': args.timeout,
              'second_room': args.second_room}
    try:
        with ExitStack() as stack:
            ports = free_ports()
            clients = []
            for name, port, capacity in zip(('primary', 'second'), ports, (4, 2), strict=True):
                if name == 'second' and not args.second_room:
                    break
                root = out / name
                root.mkdir()
                rooms[name] = stage(root, world, args.registry, before, capacity)
                stack.enter_context(listener(root, exe, 778, port, args.hold, rooms[name]))
                clients.append(Room(root, port, rooms[name]))
            exercise(clients[0], clients[1] if args.second_room else None, args.timeout)
        with (out / 'peers.hex').open('x', encoding='ascii') as frames:
            for name, room in rooms.items():
                verify_modern_chunks(out / name, room, args.oracle)
                for item in room['peer_frames']:
                    frames.write(f"{item['id']} {item['frame']}\n")
        report['peers_sha256'] = file_hash(out / 'peers.hex')
        report['passed'] = True
    except Exception as error:
        report['error'] = f'{type(error).__name__}: {error}'
        raise
    finally:
        report['source_unchanged'] = snapshot(world) == before
        report['passed'] &= report['source_unchanged']
        for name, row in rooms.items():
            row['copy_unchanged'] = snapshot(out / name / 'world') == before
            report['passed'] &= row['copy_unchanged']
        write_json(out / 'result.json', report)
    print(json.dumps({'passed': report['passed'], 'frames': {k: len(v['peer_frames']) for k, v in rooms.items()}}))
    return 0 if report['passed'] else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--modern-world', type=Path, required=True)
    parser.add_argument('--registry', type=Path, required=True)
    parser.add_argument('--oracle', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--hold', type=bounded_int(15, 240), default=90)
    parser.add_argument('--second-room', action='store_true')
    parser.add_argument('--timeout', action='store_true')
    return run(parser.parse_args())


if __name__ == '__main__':
    raise SystemExit(main())
