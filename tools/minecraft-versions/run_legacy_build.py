#!/usr/bin/env python3
"""Direct creative PLAY and same-UUID restarts on the 1.12.2 flat preview projection."""
import argparse
from dataclasses import dataclass
import gzip
import hashlib
import json
from pathlib import Path
import shutil
import socket
import struct
import time

import preview_transport
from release_chunks import require
from release_gameplay import break_stone, packed_position, place_stone, read_menu
from release_packets import profile_for, read_packet_tables, version_tuple
from release_wire import RecordedWire, ReplayWire, offline_id
from run_play393_dual import bounded_int, write_json
from run_preview_build import INITIAL, read_store
from run_preview_navigation import (Legacy, Pose, RELEASES as READ_ONLY_RELEASES, VERSIONS as READ_ONLY_VERSIONS,
                                    file_hash, listener,
                                    snapshot, status, stored_legacy_chunks)
from run_release_play import free_ports
from viaproxy import LOOPBACK, encode_varint

CREATOR = 'FlatCreator'
OBSERVER = 'FlatObserver'
P, Q, GROUND = (-22, 4, -40), (-22, 4, -39), (-22, 3, -40)
INITIAL_ITEMS = INITIAL + [None] * 28
CASES = ('build', 'other', 'reconnect')
VERSIONS = READ_ONLY_VERSIONS | {778: '26.4'}
RELEASES = READ_ONLY_RELEASES | {'26.4': 778}
CATALOG_SHA256 = '496d948d229475e3ea1dfb63ad3e68f7332b23456b4cc1d6cfeadc3ea916ec85'
PREVIOUS_CATALOG_SHA256 = 'f883378f97a822baf116997f3749a8635c64c91965c8324a54b9ca6d7f1b26a9'
CATALOG = Path(__file__).with_name('legacy_build_packets.json')
PICK = {769: 0x22, 770: 0x22, 771: 0x23, 772: 0x23, 773: 0x23, 774: 0x23,
        775: 0x24, 776: 0x24, 777: 0x24, 778: 0x24}


@dataclass(frozen=True)
class Layout:
    dig: int
    select: int
    creative: int
    use: int
    update: int
    ack: int | None
    menu: int
    held: int


def checked_layouts(rows):
    raw = json.dumps(rows, sort_keys=True, separators=(',', ':')).encode('ascii')
    require(hashlib.sha256(raw).hexdigest() in (CATALOG_SHA256, PREVIOUS_CATALOG_SHA256),
            'unexpected build packet layouts')
    return {int(k): Layout(*row) for k, row in rows.items()}


def load_layouts(args):
    # The checked-in numeric rows were read from the fixed ViaProxy 3.5.0
    # packet enums. --java / --via-jar can independently regenerate them.
    if not args.java:
        rows = json.loads((args.layouts or CATALOG).read_text('utf8'))
    else:
        tables = read_packet_tables(args.java, args.via_jar)
        rows = {}
        for protocol, version in VERSIONS.items():
            profile = profile_for(version, protocol, tables)
            cb, sb = profile.cb, profile.sb
            require(sb.get('PICK_ITEM_FROM_BLOCK') == PICK.get(protocol), 'changed pick-block catalog')
            rows[str(protocol)] = [sb['PLAYER_ACTION'], sb['SET_CARRIED_ITEM'], sb['SET_CREATIVE_MODE_SLOT'],
                                   sb['USE_ITEM_ON'], cb['BLOCK_UPDATE'], cb.get('BLOCK_CHANGED_ACK', cb.get('BLOCK_BREAK_ACK')),
                                   cb['CONTAINER_SET_CONTENT'], cb.get('SET_HELD_SLOT', cb.get('SET_CARRIED_ITEM'))]
    checked_layouts(rows)
    return rows


def material(index):
    # Keep the 1.12.2 damage bits significant even in the first release.
    return (index + 6) % 7 + 1, index % 63 + 1


def hotbar(item):
    return [item] + [None] * 8 if item else INITIAL


def raw_slot(protocol, index, stack):
    item, count = stack
    require(protocol in VERSIONS and 0 <= index < 9 and 1 <= item <= 7 and 1 <= count <= 64,
            'invalid creative slot or stone variant')
    prefix = struct.pack('>h', 36 + index)
    if protocol == 340:
        return prefix + struct.pack('>hBHB', 1, count, item - 1, 0)
    if protocol <= 401:
        return prefix + struct.pack('>hBB', item, count, 0)
    if protocol < 766:
        return prefix + bytes((1, item, count, 0))
    return prefix + bytes((count, item, 0, 0))


def state_id(protocol, item):
    return 15 + item if protocol == 340 and item else item


class Builder(Legacy):
    game_mode = 1

    def __init__(self, wire, port, name, stored, protocol, timestamp, layout, expected, block, *, capacity=1):
        self.layout, self.expected, self.block = layout, expected, block
        self.selected = self.menus = self.restored = 0
        self.decisions = []
        super().__init__(wire, port, name, stored, protocol, timestamp, None,
                         server_view=1, initial_view=1, capacity=capacity)
        require(self.login_id == str(offline_id(name)), 'unexpected build identity')
        require(self.spawn == Pose(-23.5, 4., -39.5, 0., 0.) and len(self.view) == 9,
                'wrong flat fixture or build bounds')
        require(self.selected == self.menus == 1, 'missing initial held slot or inventory')
        if block and not self.restored:
            self.block_update(self.take(layout.update), P, state_id(protocol, block[0]))
            self.restored += 1
        require(self.restored == int(bool(block)), 'wrong count of restored overlay blocks')

    def extra(self, kind, data):
        if kind == self.layout.held:
            require(data.varint() == 0 and self.selected == self.menus == 0, 'bad initial held slot')
            self.selected = 1
        elif kind == self.layout.menu:
            require(self.selected == 1 and self.menus == 0, 'unexpected inventory initialization')
            self.inventory(data, self.expected)
        elif kind == self.layout.update:
            require(self.block and not self.restored and len(self.view) == 9, 'unexpected initial block update')
            self.block_update(data, P, state_id(self.profile.protocol, self.block[0]))
            self.restored += 1
        else:
            return False
        data.finish()
        return True

    def take(self, expected):
        for _ in range(4):
            kind, data = self.wire.receive()
            if kind == self.profile.heartbeat:
                payload = bytes(data.read(8))
                data.finish()
                self.wire.send(self.profile.reply, payload)
                self.keepalives.append(struct.unpack('>q', payload)[0])
                continue
            require(kind == expected, f'expected {expected:#x}, got {kind:#x}')
            return data
        raise ValueError('unexpected heartbeat stream')

    def inventory(self, data, expected):
        proto = self.profile.protocol
        number, slots = read_menu(data, proto, 0, 46, stone_variants=True)
        self.menus += 1
        require(number == (self.menus if proto >= 756 else None), 'wrong menu version')
        require(slots == [None] * 36 + hotbar(expected) + [None],
                f'wrong saved or acknowledged stack {slots[36]} != {expected}')

    def put(self, stack):
        self.wire.send(self.layout.creative, raw_slot(self.profile.protocol, 0, stack))
        self.inventory(self.take(self.layout.menu), stack)

    def block_update(self, data, point, raw):
        require(data.read(8) == packed_position(self.profile.protocol, point) and data.varint() == raw,
                f'wrong block update, expected {point} state {raw}')
        data.finish()

    def action(self, place, point, state, *, applied=True, offhand=False):
        proto, ids = self.profile.protocol, self.layout
        seq = len(self.decisions) + 1
        require(place or not offhand, 'offhand only applies to placement')
        packet = place_stone(proto, point, hand=int(offhand)) if place else break_stone(proto, point)
        if proto >= 759:
            require(packet[-1] == 1, 'expected standard prediction sequence')
            packet = packet[:-1] + encode_varint(seq)
        self.wire.send(ids.use if place else ids.dig, packet)
        self.block_update(self.take(ids.update), point, state)
        if place and not applied:
            x, y, z = point
            self.block_update(self.take(ids.update), (x, y - 1, z), 32 if proto == 340 else 9)
        if proto >= 759:
            ack = self.take(ids.ack)
            require(ack.varint() == seq, 'wrong Block Changed ACK')
            ack.finish()
        elif not place and ids.ack:
            ack = self.take(ids.ack)
            require(ack.read(8) == packed_position(proto, point) and ack.varint() == state and
                    ack.varint() == 0 and ack.read(1) == bytes([applied]), 'wrong legacy Block Break ACK')
            ack.finish()
        self.decisions.append({'target': point, 'state': state, 'place': place, 'accepted': applied})
        if offhand:
            self.decisions[-1]['offhand'] = True


class InventoryBuilder(Builder):
    """For a full inventory, validate every carried stack after each server decision."""
    def __init__(self, wire, port, name, stored, protocol, stamp, layout, expected, block, *, capacity=1):
        self.items = expected.copy() if isinstance(expected, list) else None
        self.selection = 0
        self.changes = []
        super().__init__(wire, port, name, stored, protocol, stamp, layout, expected, block, capacity=capacity)

    def inventory(self, data, expected):
        if self.items is None:
            return super().inventory(data, expected)
        p = self.profile.protocol
        number, slots = read_menu(data, p, 0, 46, stone_variants=True)
        self.menus += 1
        require(number == (self.menus if p >= 756 else None), 'wrong inventory state after mutation')
        require(slots == [None] * 9 + self.items[9:36] + self.items[:9] + self.items[36:],
                f'unexpected creative inventory or offhand at menu {self.menus}, protocol {p}')
        self.changes.append(['menu', self.menus, self.items.copy()])

    def store_slot(self, slot, stack):
        p = self.profile.protocol
        item = raw_slot(p, 0, stack)[2:] if stack else (b'\xff\xff' if p <= 401 else b'\0')
        self.wire.send(self.layout.creative, struct.pack('>h', slot) + item)
        if 9 <= slot <= 45:  # creative room disallows armor and crafting slots
            index = 36 if slot == 45 else slot - 36 if slot >= 36 else slot
            self.items[index] = stack
        self.changes.append(['write' if 9 <= slot <= 45 else 'rejected', slot, stack])
        self.inventory(self.take(self.layout.menu), None)

    def hand_action(self, *, swap):
        # SWAP_ITEM_WITH_OFFHAND and DROP_ALL_ITEMS carry no block prediction.
        p = self.profile.protocol
        kind = (6 + int(p >= 777) + int(p >= 778)) if swap else (3 + int(p >= 777))
        self.wire.send(self.layout.dig, bytes((kind,)) + bytes(9 + (p >= 759)))
        if swap:
            self.items[self.selection], self.items[36] = self.items[36], self.items[self.selection]
        self.changes.append(['swap' if swap else 'drop_rejected'])
        self.inventory(self.take(self.layout.menu), None)

    def pick(self, point, selected, outcome, *, include_data=False):
        proto = self.profile.protocol
        self.wire.send(PICK[proto], packed_position(proto, point) + bytes((include_data,)))
        self.inventory(self.take(self.layout.menu), None)
        reply = self.take(self.layout.held)
        require(reply.varint() == selected, 'wrong selection after block pick')
        reply.finish()
        self.selection = selected
        self.changes.append(['pick', outcome, point, selected, include_data])

    def exercise_pick(self, item):
        """Select the other player's new block, checking all 46 slots after every response."""
        def select(index):
            self.wire.send(self.layout.select, struct.pack('>h', index))
            self.selection = index

        def move(pose):
            self.pose = pose
            self.wire.send(self.profile.move, struct.pack('>dddffB', pose.x, pose.y, pose.z, pose.yaw, pose.pitch, 0))
            self.where()

        self.store_slot(36, None)
        self.store_slot(9, (item, 23))
        select(8)
        self.pick(P, 8, 'metadata_denied', include_data=True)
        self.pick(GROUND, 8, 'nonmaterial_denied')
        move(Pose(-30.5, 4., -39.5, 0., 0.))
        self.pick(P, 8, 'reach_denied')
        move(self.spawn)
        self.items[8], self.items[9] = self.items[9], None
        self.pick(P, 8, 'main_to_hotbar')
        select(0)
        self.pick(P, 8, 'reselect')
        self.store_slot(44, None)
        self.items[8] = (item, 1)
        self.pick(P, 8, 'new_stack')
        self.store_slot(44, None)
        self.store_slot(36, INITIAL[0])
        require(self.items == INITIAL_ITEMS, 'observer inventory leaked across sessions')

    def equip(self, index):
        self.store_slot(36, material(index))
        self.store_slot(9, material(index + 1))
        self.store_slot(35, material(index + 2))
        self.store_slot(45, material(index + 3))
        self.store_slot(8, material(index + 4))
        self.hand_action(swap=True)
        self.hand_action(swap=False)
        require(self.items[0] == material(index + 3) and self.items[36] == material(index),
                'swap changed the wrong slot')

    def clear_items(self):
        for slot in (9, 35, 45):
            self.store_slot(slot, None)
        self.store_slot(36, INITIAL[0])
        require(self.items == INITIAL_ITEMS, 'failed to clear personal inventory')


def saved_items(index, inventory):
    if index < 0:
        return None
    if not inventory:
        return material(index)
    items = INITIAL_ITEMS.copy()
    items[0], items[9], items[35], items[36] = (material(index + offset) for offset in (3, 1, 2, 0))
    return items


def execute(wire, port, stored, protocol, stamp, ids, case, index, final, heartbeat, inventory=False, pick=False):
    name = OBSERVER if case == 'other' else CREATOR
    previous = saved_items(index - 1, inventory)
    current = saved_items(index, inventory)
    visible = previous if case == 'build' else current
    expected = None if case == 'other' else visible
    if inventory:
        expected = expected or INITIAL_ITEMS
        visible = visible[0] if visible else None
    c = InventoryBuilder(wire, port, name, stored, protocol, stamp, ids, expected, visible)
    if case == 'build':
        # A legal movement followed by a genuine correction at the 3x3 boundary.
        c.pose = Pose(-23.25, 4.5, -39.25, 0., 5.)
        c.wire.send(c.profile.move, struct.pack('>dddffB', c.pose.x, c.pose.y, c.pose.z, c.pose.yaw, c.pose.pitch, 0))
        c.where()
        c.step(Pose(-48.5, 4., -39.25, 30., 15.), hole=True)
        if previous:
            c.action(False, P, 0)
        if inventory:
            c.equip(index)
        else:
            c.put(current)
        c.wire.send(ids.select, b'\0\0')
        c.action(True, P, state_id(protocol, current[0][0] if inventory else current[0]))
        c.action(True, Q, state_id(protocol, material(index)[0]), offhand=inventory)
        c.action(False, Q, 0)
        c.action(False, GROUND, 32 if protocol == 340 else 9, applied=False)
        if heartbeat:
            c.receive(heartbeat=True)
    elif case == 'other' and pick:
        c.exercise_pick(current[0][0])
    elif case == 'reconnect' and final:
        c.action(False, P, 0)
        if inventory:
            c.clear_items()
        else:
            c.put(INITIAL[0])
    c.where()
    row = {'protocol': protocol, 'case': case, 'name': name, 'timestamp': stamp, 'uuid': c.login_id,
           'session_id': c.session_id, 'events': c.events, 'join': c.join, 'chunks': c.chunks,
           'keepalives': c.keepalives, 'batches': c.batches, 'light_updates': c.lights,
           'menus': c.menus, 'restored': c.restored, 'decisions': c.decisions}
    if inventory:
        row['inventory'] = c.changes
    return row


def accepted_store(path, stack, fingerprint):
    full = isinstance(stack, list)
    actual, blocks, bars = read_store(path, inventory=full)
    require(fingerprint in (None, actual), 'changed 1.12.2 terrain fingerprint')
    require(blocks == ({P: stack[0][0] if full else stack[0]} if stack else {}), f'wrong persistent blocks at {path}')
    require(bars == ({offline_id(CREATOR): stack if full else hotbar(stack)} if stack else {}),
            f'wrong saved inventory at {path}')
    return actual


def run_one(root, directory, version, index, final, fingerprint, exe, world, before, layout, args):
    protocol = RELEASES[version]
    folder = root / str(protocol)
    folder.mkdir(parents=True)
    shutil.copytree(world, folder / 'world')
    require(snapshot(folder / 'world') == before, 'bad staged flat world')
    stored = stored_legacy_chunks(folder / 'world')
    port = free_ports()[0]
    row = {'protocol': protocol, 'release': version, 'status_version': VERSIONS[protocol],
           'compression_threshold': args.threshold, 'events': [], 'build_dir': str(directory),
           'port': port, 'index': index, 'final': final, 'stored': sorted(stored), 'flat_projection': True,
           'inventory': args.inventory, 'pick': args.pick and protocol in PICK}
    try:
        with listener(folder, exe, protocol, port, args.hold, row):
            shutil.copyfile(directory / 'preview.dat', folder / 'before.dat')
            fingerprint = accepted_store(folder / 'before.dat', saved_items(index - 1, args.inventory), fingerprint)
            for case in CASES:
                status(port, protocol, 0, capacity=1)
                path = folder / (case + '.bin.gz')
                with socket.create_connection((LOOPBACK, port), timeout=8) as sock, \
                        preview_transport.capture(sock, folder, case) as captured, \
                        gzip.open(path, 'xb', compresslevel=1) as stream:
                    sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                    stamp = time.time_ns() // 1_000_000
                    live = RecordedWire(captured, time.monotonic() + 38, stream)
                    trace = execute(live, port, stored, protocol, stamp, layout, case, index, final,
                                    args.heartbeat, args.inventory, row['pick'])
                    status(port, protocol, 1, capacity=1)
                    sock.shutdown(socket.SHUT_WR)
                    require(not sock.recv(1), 'trailing data after client EOF')
                with gzip.open(path, 'rb') as stream:
                    replay = execute(ReplayWire(stream), port, stored, protocol, stamp, layout,
                                     case, index, final, args.heartbeat, args.inventory, row['pick'])
                    require(replay == trace and not stream.read(1), 'different replayed gameplay')
                trace['transcript_sha256'] = file_hash(path)
                trace['transport'] = preview_transport.verify(folder, case, args.threshold)
                row['events'].append(trace)
                saved = None if final and case == 'reconnect' else saved_items(index, args.inventory)
                accepted_store(directory / 'preview.dat', saved, fingerprint)
            status(port, protocol, 0, capacity=1)
            shutil.copyfile(directory / 'preview.dat', folder / 'online.dat')
        shutil.copyfile(directory / 'preview.dat', folder / 'after.dat')
        require((folder / 'after.dat').read_bytes() == (folder / 'online.dat').read_bytes(),
                'store changed during shutdown')
        require({path.name for path in directory.iterdir()} == {'preview.lock', 'preview.dat'},
                'unexpected pending files')
        row['fingerprint'] = fingerprint
    finally:
        row['source_unchanged'] = snapshot(world) == before
        row['copy_unchanged'] = snapshot(folder / 'world') == before
        write_json(root / 'result.json', row)
    require(row['source_unchanged'] and row['copy_unchanged'], 'flat input or staged world changed')
    return row


def run(args):
    source = args.world.resolve(strict=True)
    output = args.out.resolve()
    require(not output.is_relative_to(source), 'cannot write test results under the source world')
    versions = args.release or sorted((label for label, p in RELEASES.items() if not args.pick or p in PICK),
                                      key=version_tuple)
    require(len(set(versions)) == len(versions), 'duplicate version')
    require(not args.pick or any(RELEASES[v] in PICK for v in versions), 'no block pick protocol selected')
    layouts = load_layouts(args)
    wires = checked_layouts(layouts)
    require(all(RELEASES[v] in wires for v in versions), 'packet layouts omit a selected version')
    output.mkdir(parents=True)
    exe = output / 'native' / args.host.name
    exe.parent.mkdir()
    bridge = exe.with_name('mcchajian_bridge.dll')
    shutil.copy2(args.host, exe)
    shutil.copy2(args.host.with_name(bridge.name), bridge)
    before = snapshot(source)
    report = {'schema': 'astrium.legacy-build.v1', 'passed': False, 'host_sha256': file_hash(exe),
              'bridge_sha256': file_hash(bridge), 'versions': versions, 'layouts': layouts,
              'heartbeat': args.heartbeat, 'world_before': before, 'completed': [], 'inventory': args.inventory,
              'pick': args.pick}
    fingerprint = None
    def checkpoint():
        temporary = output / 'summary.pending'
        write_json(temporary, report)
        temporary.replace(output / 'summary.json')

    try:
        for index, version in enumerate(versions):
            protocol = RELEASES[version]
            row = run_one(output / version, output / 'state', version, index, index == len(versions) - 1,
                          fingerprint, exe, source, before, wires[protocol], args)
            fingerprint = row['fingerprint']
            report['completed'].append({'version': version, 'protocol': protocol,
                                        'sha256': file_hash(output / version / 'result.json')})
            checkpoint()
            print(f'[{index+1}/{len(versions)}] PASS {version} protocol={protocol} sessions=3', flush=True)
        first = output / versions[0] / str(RELEASES[versions[0]]) / 'before.dat'
        require(first.read_bytes() == (output / 'state/preview.dat').read_bytes(),
                'expected byte-identical empty store after final removal')
        report.update(passed=True, fingerprint=fingerprint)
    except Exception as error:
        report['error'] = f'{type(error).__name__}: {error}'
        raise
    finally:
        report['source_unchanged'] = snapshot(source) == before
        report['passed'] &= report['source_unchanged']
        checkpoint()
    return 0 if report['passed'] else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--world', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--java', type=Path)
    parser.add_argument('--via-jar', type=Path, help='packet enum lookup only, no proxy process')
    parser.add_argument('--layouts', type=Path, help='override bundled checked packet layout JSON')
    parser.add_argument('--release', action='append', choices=list(RELEASES))
    parser.add_argument('--threshold', type=bounded_int(-1, 65535), default=256)
    parser.add_argument('--no-heartbeat', dest='heartbeat', action='store_false')
    parser.add_argument('--inventory', action='store_true', help='verify main inventory and offhand across restarts')
    parser.add_argument('--pick', action='store_true',
                        help='also test Pick Item From Block (defaults to all releases with this request)')
    parser.add_argument('--hold', type=bounded_int(3, 240), default=23)
    args = parser.parse_args()
    args.inventory |= args.pick
    if args.heartbeat and args.hold < 18:
        parser.error('a real heartbeat needs at least 18 seconds')
    if bool(args.java) != bool(args.via_jar) or (args.java and args.layouts):
        parser.error('use --java together with --via-jar, separately from --layouts')
    return run(args)


if __name__ == '__main__':
    raise SystemExit(main())
