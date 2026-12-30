#!/usr/bin/env python3
"""Real 26.4 loopback creative actions against the pinned natural-terrain save."""
import argparse
from contextlib import contextmanager
import hashlib
import json
from pathlib import Path
import shutil
import struct
import uuid

from release_chunks import bounded, require
from release_gameplay import packed_position, read_menu
from release_wire import offline_id, read_join
from run_play393_dual import bounded_int, write_json
from run_preview_navigation import file_hash, listener, snapshot, verify_modern_chunks
from run_preview_presence import Peer, PeerWire, Room, stage
from run_release_play import free_ports
from test_native_protocol_gate import frame, varint
from viaproxy import Payload

ACK, BLOCK, MENU, HELD = 0x05, 0x09, 0x13, 0x6c
DIG, SELECT, CREATIVE, USE = 0x29, 0x36, 0x39, 0x42
RESPONSES, ACTIONS = {ACK, BLOCK, MENU, HELD}, {DIG, SELECT, CREATIVE, USE}
ALICE, BOB = 'BuildNorth', 'BuildSouth'
# Stock-checked natural terrain. A grass surface at Y=63, air at Y=64.
P, Q, R = (5, 64, 3), (6, 64, 3), (5, 65, 3)
GROUND = (5, 63, 3)
INITIAL = [(1, 64)] + [None] * 8
SAVED_BAR = [(7, 27), (1, 17)] + [None] * 7
ROUNDS = ('place', 'remove', 'empty')


def unpack_point(raw):
    def signed(num, width):
        mask = 1 << (width - 1)
        return (num ^ mask) - mask
    return (signed(raw >> 38, 26), signed(raw & 4095, 12), signed(raw >> 12 & 0x3ffffff, 26))


def read_response(kind, payload, protocol=778):
    data = Payload(payload)
    if kind == BLOCK:
        point = unpack_point(data.unpack('>Q')[0])
        require(-64 <= point[1] < 320, 'block outside 26.4 build height')
        result = [kind, list(point), bounded(data, 37839 if protocol == 778 else 35722, 'block state')]
    elif kind == MENU:
        number, slots = read_menu(data, protocol, 0, 46)
        require(not any(slots[:36] + slots[45:]) and
                all(not item or 1 <= item[0] <= 7 for item in slots[36:45]), 'unauthorized item in creative inventory')
        result = [kind, number, [list(stack) if stack else None for stack in slots[36:45]]]
    elif kind == HELD:
        result = [kind, bounded(data, 8, 'held slot')]
    elif kind == ACK:
        result = [kind, bounded(data, 0x7fffffff, 'sequence')]
    else:
        raise ValueError('unknown creative response')
    data.finish()
    return result


def read_store(path, *, inventory=False, chest=False):
    raw = path.read_bytes()
    require(76 <= len(raw) <= 65536 + 72 and raw[:8] == b'ASTRPRV\x01' and
            hashlib.sha256(raw[:-32]).digest() == raw[-32:], 'bad preview.dat envelope or checksum')
    data = Payload(raw[40:-32])
    blocks, bars = {}, {}
    count = data.unpack('>H')[0]
    require(count <= 4096, 'oversized edit store')
    previous = -1
    for _ in range(count):
        pos, material = data.unpack('>QB')
        point = unpack_point(pos)
        require(pos > previous and -64 <= point[1] < 320 and 1 <= material <= 7, 'bad stored block')
        blocks[point] = material
        previous = pos
    encoded = data.unpack('>H')[0]
    count, expanded, shared = encoded & 0x3fff, bool(encoded & 0x8000), bool(encoded & 0x4000)
    require(chest or not shared, 'unexpected shared chest')
    require(count <= 64, 'oversized inventory store')
    found_extra = False
    for _ in range(count):
        key = uuid.UUID(bytes=bytes(data.read(16)))
        bar = [data.unpack('>BB') for _ in range(37 if expanded else 9)]
        require(key not in bars and all(pair == (0, 0) or 1 <= pair[0] <= 7 and 1 <= pair[1] <= 64
                                       for pair in bar), 'bad stored inventory')
        bars[key] = [item if item[0] else None for item in bar]
        if inventory and not expanded:
            bars[key] += [None] * 28
        extra = any(bars[key][9:])
        found_extra |= extra
        require(bars[key][:9] != INITIAL or extra, 'noncanonical default inventory')
    require(found_extra == expanded, 'noncanonical expanded inventory')
    if chest:
        box = [None] * 27
        if shared:
            for i in range(27):
                item, count = data.unpack('>BB')
                require((item == count == 0) or (1 <= item <= 7 and 1 <= count <= 64), 'bad shared stack')
                if item:
                    box[i] = (item, count)
            require(any(box), 'noncanonical empty shared chest')
        data.finish()
        return raw[8:40].hex(), blocks, bars, box
    data.finish()
    return raw[8:40].hex(), blocks, bars


def below(point):
    x, y, z = point
    return x, y - 1, z


def place(point, seq):
    return b'\0' + packed_position(778, below(point)) + b'\1' + struct.pack('>fffBB', .5, 1., .5, 0, 0) + varint(seq)


def destroy(point, seq):
    return b'\0' + packed_position(778, point) + b'\1' + varint(seq)


def creative(slot, item, count):
    return struct.pack('>h', slot + 36) + (bytes((count, item, 0, 0)) if count else b'\0')


def canonical_bar(bar):
    return [list(stack) if stack else None for stack in bar]


class BuildWire(PeerWire):
    game_mode = 1

    def __init__(self, *args):
        super().__init__(*args)
        self.actions, self.responses = [], []
        self.blocks = []
        self.bar = None
        self.number = 0

    def apply(self, kind, payload, raw):
        if kind not in RESPONSES:
            return super().apply(kind, payload, raw)
        require(not self.inside_batch, 'creative update inside immutable chunk batch')
        event = read_response(kind, payload, self.protocol)
        if kind == MENU:
            require(event[1] == self.number + 1, 'nonsequential inventory state')
            self.number, self.bar = event[1:]
        elif kind == BLOCK:
            self.blocks.append((tuple(event[1]), event[2]))
        self.responses.append(event)

    def recv(self, deadline, play):
        while True:
            kind, body, raw = super().recv(deadline, play)
            if not play or not self.active or kind not in RESPONSES:
                return kind, body, raw
            self.apply(kind, body, raw)

    def action(self, kind, body):
        require(kind in ACTIONS, 'not a build action')
        self.actions.append(frame(varint(kind) + body).hex())
        self.send(varint(kind) + body)


class Builder(Peer):
    game_mode = 1

    def enter_creative(self, login):
        join = read_join(Payload(login), self.wire.protocol)
        require(join['game_mode'] == 1 and join['entity_id'] == 1 and join['max_players'] == 2 and
                join['view_distance'] == 2, 'bad creative Login')
        self.record('creative_login', join=join)
        for kind in (HELD, MENU):
            payload, raw = self.wire.expect(kind, play=True)
            self.wire.apply(kind, payload, raw)
        require(self.wire.responses[0] == [HELD, 0], 'unexpected initial held slot')

    def hotbar(self, expected):
        require(self.wire.bar == canonical_bar(expected),
                f'{self.name} wrong bar {self.wire.bar} != {expected}')

    def change(self, slot, item, count, *, accept=True):
        expected = self.wire.bar.copy()
        if accept:
            expected[slot] = [item, count] if count else None
        number = self.wire.number
        self.wire.action(CREATIVE, creative(slot, item, count))
        self.wire.await_state(lambda: self.wire.number > number, 'hotbar confirmation')
        require(self.wire.bar == expected, f'wrong creative slot decision {self.wire.bar}')

    def select(self, slot):
        self.wire.action(SELECT, struct.pack('>h', slot))

    def sees_hand(self, peer, stack):
        self.wire.await_state(lambda: self.wire.hands.get(peer.name) == [tuple(stack), None],
                              f'{peer.name} held stack {stack}')

    def sees_swing(self, peer, count):
        self.wire.await_state(lambda: self.wire.gestures.count((peer.name, 0)) >= count,
                              f'{peer.name} swing {count}')

    def near(self):
        self.pose = self.aim(0, 0, ox=5.5, oz=4.5, y=66)
        self.move(self.pose, 'approach two natural grass blocks')
        self.where()

    def interaction(self, action, point, seq, state, reason):
        first = len(self.wire.responses)
        body = place(point, seq) if action == USE else destroy(point, seq)
        self.wire.action(action, body)
        self.wire.await_state(lambda: len(self.wire.responses) > first and
                              self.wire.responses[-1] == [ACK, seq], f'{reason} ACK')
        observed = self.wire.responses[first:]
        require(observed == [[BLOCK, list(point), state], [ACK, seq]],
                f'{reason} expected state {state} before ACK {seq}, received {observed}')
        self.record('build', reason=reason, sequence=seq, point=point, state=state)

    def expect_blocks(self, events, label):
        self.wire.await_state(lambda: len(self.wire.blocks) >= len(events), label)
        require(self.wire.blocks == events, f'{self.name} {label}: {self.wire.blocks} != {events}')
        self.record('observed', label=label, blocks=events.copy())
        self.wire.blocks.clear()

    def unchanged(self, label):
        self.where()
        self.quiet(label)
        self.expect_blocks([], label)


class BuildRoom(Room):
    peer_type = Builder
    wire_type = BuildWire

    @contextmanager
    def connect(self, *args, **kwargs):
        with super().connect(*args, **kwargs) as peer:
            yield peer
        self.report['sessions'][peer.wire.session].update(actions=peer.wire.actions,
                                                         responses=peer.wire.responses)


def joined(a, b):
    a.wire.roster(True, [b.name])
    b.wire.roster(True, [a.name])
    a.sees_hand(b, b.wire.bar[0])
    b.sees_hand(a, a.wire.bar[0])


def place_round(room):
    with room.connect(ALICE) as a:
        a.hotbar(INITIAL)
        with room.connect(BOB, delayed=True) as b:
            b.change(0, 7, 44, accept=False)
            b.hotbar(INITIAL)
            b.ack('spawn')
            joined(a, b)
            room.count(2)
            a.near()
            b.wire.pose(ALICE, a.pose)
            for item in range(1, 8):
                a.change(0, item, item + 20)
                b.sees_hand(a, (item, item + 20))
            a.change(1, 1, 17)
            a.change(0, 8, 1, accept=False)
            a.hotbar(SAVED_BAR)
            for distance in (1, 2, 3):
                b.step(b.aim(distance, distance), 'exit build area')
            a.wire.roster(True, [BOB], [])
            b.wire.roster(True, [ALICE], [])
            a.select(1)
            a.interaction(USE, P, 1, 1, 'place stone')
            a.select(0)
            a.interaction(USE, Q, 2, 7, 'place polished andesite')
            a.interaction(DIG, P, 2, 1, 'reject replayed sequence')
            a.interaction(DIG, GROUND, 3, 9, 'protect saved grass')
            a.expect_blocks([(P, 1), (Q, 7), (P, 1), (GROUND, 9)], 'authoritative builder corrections')
            b.unchanged('out-of-window edits are invisible')
            b.jump('spawn', b.spawn)
            joined(a, b)
            b.expect_blocks([(P, 1), (Q, 7)], 'returning window')
            b.interaction(DIG, P, 1, 1, 'reject out-of-reach dig')
            b.expect_blocks([(P, 1)], 'out-of-reach correction')
            a.unchanged('rejected dig did not reach peer')
            b.near()
            b.interaction(USE, R, 2, 1, 'stack on another player placement')
            b.expect_blocks([(R, 1)], 'stacked stone')
            a.expect_blocks([(R, 1)], 'peer placed stone')
            a.sees_swing(b, 1)
            b.reset_connection()
        a.wire.roster(True, [])
        room.count(1)
        with room.connect(BOB) as resumed:
            joined(a, resumed)
            resumed.hotbar(INITIAL)
            resumed.expect_blocks([(P, 1), (R, 1), (Q, 7)], 'same-UUID reconnect')
            resumed.near()
            resumed.interaction(DIG, R, 1, 0, 'break after reconnect')
            resumed.expect_blocks([(R, 0)], 'own break')
            a.expect_blocks([(R, 0)], 'peer broke stone')
            a.sees_swing(resumed, 2)
        a.wire.roster(True, [])
        a.unchanged('quiescent room does not resend edits')


def remove_round(room):
    with room.connect(ALICE) as a, room.connect(BOB) as b:
        joined(a, b)
        room.count(2)
        a.hotbar(SAVED_BAR)
        b.hotbar(INITIAL)
        for client in (a, b):
            client.expect_blocks([(P, 1), (Q, 7)], 'restart restored both materials')
        b.near()
        for seq, point in enumerate((P, Q), 1):
            b.interaction(DIG, point, seq, 0, 'remove persisted block')
            b.expect_blocks([(point, 0)], 'own persisted break')
            a.expect_blocks([(point, 0)], 'another player removed persisted block')
        a.change(1, 0, 0)
        a.change(0, 1, 64)
        a.sees_swing(b, 1)
        b.sees_hand(a, INITIAL[0])
        a.hotbar(INITIAL)
        b.hotbar(INITIAL)
        b.unchanged('no repeated deletes')


def empty_round(room):
    with room.connect(ALICE) as a, room.connect(BOB) as b:
        joined(a, b)
        room.count(2)
        for client in (a, b):
            client.hotbar(INITIAL)
            client.unchanged('no edits remain after second restart')
        a.near()
        a.interaction(DIG, P, 1, 0, 'probe air after second restart')
        a.expect_blocks([(P, 0)], 'confirmed air')
        b.unchanged('empty dig did not generate peer traffic')


def exercise_round(root, exe, args, row, action, directory, room_type=BuildRoom):
    port = free_ports()[0]
    row.update(build_dir=str(directory), roam=3)
    with listener(root, exe, 778, port, args.hold, row):
        room = room_type(root, port, row)
        room.count(0)
        shutil.copyfile(directory / 'preview.dat', root / 'before.dat')
        action(room)
        room.count(0)
        shutil.copyfile(directory / 'preview.dat', root / 'online.dat')
    shutil.copyfile(directory / 'preview.dat', root / 'after.dat')
    require((root / 'after.dat').read_bytes() == (root / 'online.dat').read_bytes(),
            'committed data changed at shutdown')
    require({p.name for p in directory.iterdir()} == {'preview.dat', 'preview.lock'}, 'unknown store entries')
    verify_modern_chunks(root, row, args.oracle)


def check_stores(out, rounds):
    original = (out / 'place/before.dat').read_bytes()
    previous, fingerprint = original, None
    for name in rounds:
        root = out / name
        require((root / 'before.dat').read_bytes() == previous, 'restart changed the committed store')
        expected = {P: 1, Q: 7} if name == 'place' else {}
        expected_bars = {offline_id(ALICE): SAVED_BAR} if name == 'place' else {}
        for key in ('online', 'after'):
            digest, blocks, bars = read_store(root / (key + '.dat'))
            require(blocks == expected and bars == expected_bars, 'wrong persisted blocks or hotbars')
            require(fingerprint in (None, digest), 'different saved terrain')
            fingerprint = digest
        previous = (root / 'after.dat').read_bytes()
        if not expected:
            require(previous == original, 'reset did not restore the original store bytes')
    return fingerprint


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
    before, rounds = snapshot(world), {}
    report = {'schema': 'astrium.preview-build.v1', 'passed': False, 'host_sha256': file_hash(exe),
              'bridge_sha256': file_hash(bridge), 'rounds': rounds, 'hands': True}
    try:
        for name, action in zip(ROUNDS, (place_round, remove_round, empty_round), strict=True):
            root = out / name
            root.mkdir()
            rounds[name] = stage(root, world, args.registry, before, 2)
            exercise_round(root, exe, args, rounds[name], action, out / 'state')
            report['terrain_fingerprint'] = check_stores(out, rounds)
            print('PASS', name, len(rounds[name]['sessions']), 'sessions', flush=True)
        report['passed'] = True
    except Exception as error:
        report['error'] = f'{type(error).__name__}: {error}'
        raise
    finally:
        report['source_unchanged'] = snapshot(world) == before
        report['passed'] &= report['source_unchanged']
        for name, row in rounds.items():
            row['copy_unchanged'] = snapshot(out / name / 'world') == before
            report['passed'] &= row['copy_unchanged']
        write_json(out / 'result.json', report)
    return 0 if report['passed'] else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--modern-world', type=Path, required=True)
    parser.add_argument('--registry', type=Path, required=True)
    parser.add_argument('--oracle', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--hold', type=bounded_int(10, 240), default=35, help='seconds per independent process')
    return run(parser.parse_args())


if __name__ == '__main__':
    raise SystemExit(main())
