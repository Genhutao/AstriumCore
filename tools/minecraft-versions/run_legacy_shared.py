#!/usr/bin/env python3
"""Exercise one direct loopback build room with four simultaneous clients on different protocols."""
import argparse
from contextlib import contextmanager, ExitStack
import gzip
import json
import os
from pathlib import Path
import shutil
import socket
import struct
import time

import preview_transport
import compat_chest
import legacy_chest
import legacy_presence
from release_chunks import require
from release_packets import version_tuple
from release_wire import RecordedWire, ReplayWire, login, offline_id
from run_legacy_build import (InventoryBuilder, CATALOG, GROUND, INITIAL, INITIAL_ITEMS, P, Q, RELEASES,
                              checked_layouts, hotbar, material, state_id)
from run_play393_dual import bounded_int, write_json
from run_preview_build import read_store
from run_preview_navigation import (Pose, RawWire, coordinates, file_hash, legacy_profile, legacy_window, listener, rejected_login,
                                    snapshot, status, stored_legacy_chunks)
from run_release_play import free_ports
from viaproxy import LOOPBACK

ANCHOR = '1.12.2'
HOST = 'FlatHost'
NAMES = ('FlatNorth', 'FlatEast', 'FlatSouth')
CAPACITY = len(NAMES) + 1
DUPLICATE = 'This preview player is already connected'
FULL = 'The server is full.'
SCHEMA = 'astrium.legacy-shared.v1'
ORIGIN = (-2, -3)
FAR = Pose(-55.5, 4., -39.5, 0., 0.)
REMOTE = (-54, 4, -40)


def plan(versions, *, chest_guards=False):
    """Interleave generations so a reconnect of the same player changes the wire layout."""
    require(ANCHOR in versions and len(set(versions)) == len(versions) and set(versions) <= RELEASES.keys(),
            'select unique flat releases including the 1.12.2 anchor')
    ordered = sorted(versions, key=version_tuple)
    if chest_guards:
        # Exercise concurrent modern writers and an older exclusive
        # opener. Keep full waves except for the last older pair so
        # returning identities and clean-up indices stay unchanged.
        writers = [v for v in ordered if RELEASES[v] >= 756]
        older = [v for v in ordered if RELEASES[v] < 756]
        require(len(writers) == 34 and len(older) == 19, 'need every pinned label for the chest guard matrix')
        groups = [[writers.pop(), older.pop(0), writers.pop()]]
        while writers:
            groups.append([writers.pop(0), older.pop(0), writers.pop()])
        return groups + [older]
    alternated = []
    while ordered:
        alternated.append(ordered.pop())
        if ordered:
            alternated.append(ordered.pop(0))
    return [alternated[i:i+len(NAMES)] for i in range(0, len(alternated), len(NAMES))]


class Participant(InventoryBuilder):
    def __init__(self, wire, port, name, stored, protocol, stamp, layout, expected, block):
        self.chest = []
        self.compat = []
        self.observed = []
        self.travel = []
        self.reload = None
        self.selection = 0
        super().__init__(wire, port, name, stored, protocol, stamp, layout, expected, block, capacity=CAPACITY)
        require(self.join['max_players'] == CAPACITY, 'wrong shared capacity in Join Game')

    def refreshed(self, data):
        point, item = self.reload
        self.block_update(data, point, state_id(self.profile.protocol, item))
        self.travel.append(['reload', point, item])
        self.reload = None

    def extra(self, kind, data):
        if self.reload and kind == self.layout.update:
            self.refreshed(data)
            return True
        return super().extra(kind, data)

    def walk(self, pose, *, reload=None):
        self.reload = reload
        self.wire.send(self.profile.move, struct.pack('>dddffB', pose.x, pose.y, pose.z, pose.yaw, pose.pitch, 0))
        if self.moving_window:
            self.command('where')
            self.receive(moved=pose, message='Preview ' + coordinates(pose))
            if self.reload:
                self.refreshed(self.take(self.layout.update))
            return
        self.pose = pose
        self.where()  # barrier after the server applied movement

    def observe(self, point, item):
        raw = state_id(self.profile.protocol, item)
        self.block_update(self.take(self.layout.update), point, raw)
        self.observed.append((point, raw))


def publish(players, actor, point, item, *, offhand=False):
    """Each recipient must see the canonical state in its own wire layout, before the next action."""
    actor.action(bool(item), point, state_id(actor.profile.protocol, item), offhand=offhand)
    for peer in players:
        if peer is not actor:
            peer.observe(point, item)


class VisibleParticipant(legacy_presence.Visible, Participant):
    pass


def center_pose(point):
    return Pose(16 * point[0] + 8.5, 4., 16 * point[1] + 8.5, 0., 0.)


def route(stored):
    """Visit all connected saved slots. Use edge steps across a two-chunk diagonal."""
    visited = set()

    def visit(point):
        visited.add(point)
        x, z = point
        for target in sorted(legacy_window(point, stored, 2),
                             key=lambda q: ((x-q[0])**2 + (z-q[1])**2, q)):
            if target in visited:
                continue
            dx, dz = target[0] - x, target[1] - z
            extra = dx*dx + dz*dz > 4
            if extra:
                edge = Pose(x*16 + (15.5 if dx > 0 else .5), 4., z*16 + (15.5 if dz > 0 else .5), 0., 0.)
                near = Pose(target[0]*16 + (.5 if dx > 0 else 15.5), 4.,
                            target[1]*16 + (.5 if dz > 0 else 15.5), 0., 0.)
                yield edge
                yield near
            yield center_pose(target)
            yield from visit(target)
            if extra:
                yield near
                yield edge
            yield center_pose(point)

    yield from visit(ORIGIN)


def survey(host, original):
    """Probe a hole and a saved but out-of-bounds slot, then return to the spawn."""
    require((0, -3) not in original, 'expected fixture hole')
    host.step(center_pose((0, -3)), hole=True)
    outside = original - host.stored
    visited, tested = {ORIGIN}, None
    for pose in route(host.stored):
        host.walk(pose)
        visited.add(pose.center)
        if tested is None and pose == center_pose(pose.center):
            nearby = legacy_window(pose.center, outside, 1)
            if nearby:
                tested = min(nearby)
                host.step(center_pose(tested), hole=True)
    received = {tuple(map(int, key.split(','))) for key in host.chunks}
    expected = set().union(*(legacy_window(point, host.stored, 1) for point in visited))
    require(host.pose == host.spawn and tested and received == expected, 'incomplete frozen terrain survey')
    host.travel.append(['survey', len(host.stored), len(visited), len(received), tested])


def excursion(players, current, visible):
    """Revisit an edit beyond the spawn window and remove it on a different protocol."""
    host, *guests = players
    home = (P, current[0]) if current else None
    host.walk(FAR)
    require(ORIGIN not in host.view, 'spawn not unloaded')
    if visible:
        host.wait_for(lambda view: not view.active())
    for guest in guests:
        host.action(True, REMOTE, state_id(host.profile.protocol, 1))
        guest.where()  # No update can escape into a recipient's unloaded chunk.
        guest.walk(FAR, reload=(REMOTE, 1))
        if visible:
            host.visible_at(guest.observer.name, FAR)
            guest.visible_at(HOST, FAR)
        guest.action(False, REMOTE, 0)
        host.block_update(host.take(host.layout.update), REMOTE, 0)
        host.travel.append(['peer_break', REMOTE])
        guest.walk(guest.spawn, reload=home)
        if visible:
            host.wait_for(lambda view: not view.active())
    host.walk(host.spawn, reload=home)
    if visible:
        legacy_presence.matching_rosters(players)


def normalized(row):
    return json.loads(json.dumps(row))


class SharedRun:
    """Execute identical actions online or against every recorded connection in lockstep."""
    def __init__(self, root, report, *, replay=False):
        self.root, self.report, self.replay = root, report, replay
        self.port, self.layout = report['port'], checked_layouts(report['layouts'])
        self.original = {tuple(row) for row in report['stored']}
        self.radius = report.get('build_radius', 1)
        self.stored = legacy_window(ORIGIN, self.original, self.radius)
        self.current, self.bars = None, {}
        self.stamps = {}
        self.records, self.gates, self.files = {}, [], []
        self.fingerprint = None
        self.heartbeats = report['heartbeat']
        self.presence = report.get('show_players', False)
        self.chat = report.get('room_chat', False)
        self.inventory = report.get('inventory', False)
        self.hands = report.get('hands', False)
        self.chest = report.get('chest', False)
        self.handoff = report.get('chest_handoff', False)
        require(not self.chest or self.inventory, 'shared chest requires the full inventory')
        require(not self.hands or self.inventory and self.presence, 'hands require inventories and visible players')
        require(not self.chat or self.presence, 'chat needs a visible room')
        self.remote_ids = set()

    def count(self, protocol, online):
        if not self.replay:
            status(self.port, protocol, online, capacity=CAPACITY)
        self.gates.append(['status', protocol, online])

    def reject(self, protocol, name, expected):
        if not self.replay:
            rejected_login(self.port, protocol, name, expected)
        self.gates.append(['rejected', protocol, name, expected])

    def pending(self):
        # Hold a 26.3 connection immediately after Login Success. Its name is
        # reserved across the older protocols, while STATUS still reports one.
        with ExitStack() as resources:
            if not self.replay:
                sock = resources.enter_context(socket.create_connection((LOOPBACK, self.port), timeout=6))
                wire = RawWire(sock, time.monotonic() + 10)
                login(wire, self.port, legacy_profile(777), 'PendingFlat', defer_ack=True)
            self.count(777, 1)
            self.reject(340, 'PendingFlat', DUPLICATE)
            if not self.replay:
                wire.send(3, b'\1')
                require(not sock.recv(1), 'trailing data after malformed Login Acknowledged')
        self.count(340, 1)

    @contextmanager
    def connect(self, label, name, case='shared', reset=False):
        protocol = RELEASES[label]
        folder = self.root / label / str(protocol)
        trace = folder / (case + '.bin.gz')
        key = label + '/' + case
        with ExitStack() as resources:
            if self.replay:
                stream = resources.enter_context(gzip.open(trace, 'rb'))
                wire = ReplayWire(stream)
                stamp = self.report['timestamps'][key]
            else:
                folder.mkdir(parents=True, exist_ok=True)
                sock = resources.enter_context(socket.create_connection((LOOPBACK, self.port), timeout=10))
                sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                recorded = resources.enter_context(preview_transport.capture(sock, folder, case))
                stream = resources.enter_context(gzip.open(trace, 'xb', compresslevel=1))
                wire = RecordedWire(recorded, time.monotonic() + self.report['hold'], stream)
                stamp = time.time_ns() // 1_000_000
            self.stamps[key] = stamp
            client = VisibleParticipant if self.presence else Participant
            actor = client(wire, self.port, name, self.stored, protocol, stamp, self.layout[protocol],
                           self.bars.get(name, INITIAL_ITEMS if self.inventory else None), self.current)
            actor.moving_window = self.radius > 1
            yield actor
            if self.replay:
                require(not stream.read(1), f'{key}: trailing replay data')
            elif reset:
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER,
                                struct.pack('HH' if os.name == 'nt' else 'ii', 1, 0))
            else:
                sock.shutdown(socket.SHUT_WR)
                require(not sock.recv(1), f'{key}: trailing data after EOF')
        transport = preview_transport.verify(folder, case, self.report['compression_threshold'])
        row = {'case': case, 'name': name, 'protocol': protocol, 'timestamp': stamp, 'reset': reset,
               'uuid': actor.login_id, 'session_id': actor.session_id, 'join': actor.join, 'events': actor.events,
               'chunks': actor.chunks, 'keepalives': actor.keepalives, 'light_updates': actor.lights,
               'batches': actor.batches, 'decisions': actor.decisions, 'observed': actor.observed,
               'restored': actor.restored, 'menus': actor.menus, 'transcript_sha256': file_hash(trace),
               'transport': transport}
        if self.presence:
            row['presence'] = actor.observer.events
        if self.radius > 1:
            row['travel'] = actor.travel
        if self.inventory:
            row['inventory'] = actor.changes
        if self.chest:
            row['chest'] = actor.chest
        if self.handoff:
            row['compat'] = actor.compat
        self.records.setdefault(label, {})[case] = normalized(row)
        self.files.extend((trace, *preview_transport.paths(folder, case)))

    def save(self, name):
        path = self.root / (name + '.dat')
        if not self.replay:
            shutil.copyfile(self.root / 'state/preview.dat', path)
        fingerprint, edits, bars = read_store(path, inventory=self.inventory)
        require(self.fingerprint in (None, fingerprint), 'the build room changed its terrain identity')
        self.fingerprint = fingerprint
        require(edits == ({P: self.current[0]} if self.current else {}), 'unexpected persisted block')
        require(bars == {offline_id(k): v if self.inventory else hotbar(v) for k, v in self.bars.items()},
                'unexpected saved inventory')
        self.files.append(path)
        return file_hash(path)

    def chest_round(self, group, players):
        def save(index, step, top):
            path = self.root / f'chest-{group:02d}-{index}-{step}.dat'
            if not self.replay:
                shutil.copyfile(self.root / 'state/preview.dat', path)
            key, edits, bars, contents = read_store(path, inventory=True, chest=True)
            require(key == self.fingerprint and edits == ({P: self.current[0]} if self.current else {}),
                    'shared chest changed terrain or edits')
            player_items = self.bars | {NAMES[i]: p.items for i, p in enumerate(players)}
            require(bars == {offline_id(k): v for k, v in player_items.items() if v != INITIAL_ITEMS},
                    f'wrong inventories during {step}')
            require(contents == [top.get(i) for i in range(27)], f'wrong shared contents during {step}')
            self.files.append(path)
            return file_hash(path)

        if self.handoff:
            newer = [p for p in players if p.profile.protocol in legacy_chest.LAYOUT]
            if newer:
                legacy_chest.exercise(newer, save)
            compat_chest.exercise(players, save)
        else:
            legacy_chest.exercise(players, save)
        if self.heartbeats:
            for player in players:
                if not player.keepalives:
                    player.receive(heartbeat=True)
        elif not self.replay:
            time.sleep(.85)  # allow one full interaction-budget refill before the next action burst

    def play(self):
        versions = self.report['versions']
        rounds = plan(versions, chest_guards=self.report.get('chest_guards') or self.report.get('chest_pairs'))
        self.count(340, 0)
        initial = self.save('initial')
        with self.connect(ANCHOR, HOST, 'anchor') as host:
            self.count(340, 1)
            self.pending()
            if self.radius > 1:
                survey(host, self.original)
            if self.presence:
                self.reject(778, HOST.lower(), DUPLICATE)
            for group, labels in enumerate(rounds):
                with ExitStack() as connections:
                    peers = [host]
                    leases = []
                    for j, label in enumerate(labels):
                        self.reject(RELEASES[label], HOST, DUPLICATE)
                        lease = connections.enter_context(ExitStack())
                        leases.append(lease)
                        client = lease.enter_context(
                            self.connect(label, NAMES[j], reset=(j == 0 and group % 2 == 0)))
                        peers.append(client)
                        self.count(RELEASES[label], len(peers))
                    if len(peers) == CAPACITY:
                        self.reject(778, 'ExtraVisitor', FULL)
                    if self.presence:
                        legacy_presence.exercise(peers, chat=self.chat)
                        if self.hands:
                            legacy_presence.matching_hands(peers)
                            legacy_presence.gesture(peers, host, 0)
                        remote = set(host.observer.entities)
                        require(remote.isdisjoint(self.remote_ids), 'a rejoin reused a departed entity ID')
                        self.remote_ids.update(remote)
                    if self.chest:
                        self.chest_round(group, peers[1:])
                    for j, actor in enumerate(peers[1:]):
                        index = group * len(NAMES) + j
                        stack = material(index)
                        if self.inventory:
                            actor.equip(index)
                            self.bars[NAMES[j]] = actor.items.copy()
                            if self.hands:
                                legacy_presence.matching_hands(peers)
                                legacy_presence.exercise_selection(peers, actor)
                        else:
                            actor.put(stack)
                            self.bars[NAMES[j]] = stack
                        # A cross-version participant occupies the target. No
                        # rejected prediction may be broadcast to the others.
                        host.walk(Pose(Q[0]+.5, 4., Q[2]+.5, 0., 0.))
                        actor.action(True, Q, 0, applied=False)
                        host.walk(host.spawn)
                        if self.hands:
                            legacy_presence.gesture(peers, actor, 1,
                                                    lambda: publish(peers, actor, Q, stack[0], offhand=True))
                        else:
                            publish(peers, actor, Q, stack[0], offhand=self.inventory)
                        publish(peers, host, Q, 0)
                        if self.current:
                            publish(peers, actor, P, 0)
                        self.current = actor.items[0] if self.inventory else stack
                        publish(peers, actor, P, self.current[0])
                        actor.action(False, GROUND, 32 if actor.profile.protocol == 340 else 9, applied=False)
                        if index + len(NAMES) >= len(versions):
                            if self.inventory:
                                actor.clear_items()
                            else:
                                actor.put(INITIAL[0])
                            del self.bars[NAMES[j]]
                    if group + 1 == len(rounds):
                        publish(peers, host, P, 0)
                        self.current = None
                    if self.radius > 1:
                        excursion(peers, self.current, self.presence)
                    if self.hands:
                        legacy_presence.matching_hands(peers)
                    self.save(f'round-{group:02d}')
                    for actor in peers[1:]:
                        if self.heartbeats and not actor.keepalives:
                            actor.receive(heartbeat=True)
                        actor.where()
                    if self.presence:
                        while leases:
                            leases.pop().close()
                            peers.pop()
                            legacy_presence.matching_rosters(peers)
                self.count(340, 1)
                # The anchor logged in before all round participants. Its
                # next heartbeat can be queued while we wait for theirs.
                if self.heartbeats and not host.keepalives:
                    host.receive(heartbeat=True)
                host.where()
                if not self.replay:
                    print(f'[{group+1}/{len(rounds)}] PASS live peer updates {labels}', flush=True)
        self.count(778, 0)
        require(initial == self.save('empty'), 'shared store did not return to its initial bytes')
        return {'gates': self.gates, 'timestamps': self.stamps, 'fingerprint': self.fingerprint}

    def reports(self):
        for label, cases in self.records.items():
            row = {'protocol': RELEASES[label], 'version': label, 'process': self.report['process'],
                   'source_unchanged': self.report['source_unchanged'], 'copy_unchanged': self.report['copy_unchanged'],
                   'events': [cases[k] for k in sorted(cases)],
                   'compression_threshold': self.report['compression_threshold']}
            path = self.root / label / 'result.json'
            if self.replay:
                require(file_hash(path) == self.report['captures'][label] and json.loads(path.read_text('utf8')) == row,
                        f'{label}: recorded interaction changed')
            else:
                write_json(path, row)
            self.files.append(path)
            yield label, row


def run(args):
    versions = args.release or sorted(RELEASES, key=version_tuple)
    pairs = args.chest and len(versions) == len(RELEASES)
    rounds = plan(versions, chest_guards=pairs)
    require(not args.chest or all(len(group) >= 2 and
            sum(RELEASES[v] in legacy_chest.LAYOUT for v in group) != 1 for group in rounds),
            'each chest round needs at least two visitors and either zero or multiple modern writers')
    hold = args.hold or ((18 if args.heartbeat else 9) * len(rounds) + (60 if args.radius > 1 else 18))
    root = args.out.resolve()
    source = args.world.resolve(strict=True)
    require(not root.is_relative_to(source), 'never write test output under the source save')
    root.mkdir(parents=True)
    host = root / 'native' / args.host.name
    host.parent.mkdir()
    bridge = host.with_name('mcchajian_bridge.dll')
    shutil.copy2(args.host, host)
    shutil.copy2(args.host.with_name(bridge.name), bridge)
    before = snapshot(source)
    shutil.copytree(source, root / 'world')
    require(snapshot(root / 'world') == before, 'bad staged flat world')
    port = free_ports()[0]
    row = {'schema': SCHEMA, 'passed': False, 'versions': versions, 'heartbeat': args.heartbeat, 'port': port,
           'capacity': CAPACITY, 'hold': hold, 'show_players': args.room or args.chat or args.hands,
           'room_chat': args.chat, 'hands': args.hands, 'chest': args.chest,
           'chest_pairs': pairs, 'chest_handoff': args.chest,
           'inventory': args.inventory or args.hands or args.chest,
           'layouts': json.loads(CATALOG.read_text('utf8')), 'build_radius': args.radius,
           'build_dir': str(root / 'state'), 'compression_threshold': args.threshold, 'mixed': True,
           'host_sha256': file_hash(host), 'bridge_sha256': file_hash(bridge), 'world_before': before,
           'stored': sorted(stored_legacy_chunks(root / 'world'))}
    try:
        live = SharedRun(root, row)
        with listener(root, host, 340, port, hold, row):
            row.update(live.play())
        row['source_unchanged'] = snapshot(source) == before
        row['copy_unchanged'] = snapshot(root / 'world') == before
        require(row['source_unchanged'] and row['copy_unchanged'], 'shared build mutated a flat save')
        require((root / 'empty.dat').read_bytes() == (root / 'state/preview.dat').read_bytes(),
                'shared store changed during shutdown')
        row['captures'] = {label: file_hash(root / label / 'result.json') for label, _ in live.reports()}
        replay = SharedRun(root, row, replay=True)
        require(replay.play() == {k: row[k] for k in ('timestamps', 'gates', 'fingerprint')},
                'different shared replay')
        require(len(dict(replay.reports())) == len(versions), 'missing shared sessions')
        row['passed'] = True
    except Exception as error:
        row['error'] = f'{type(error).__name__}: {error}'
        raise
    finally:
        write_json(root / 'summary.json', row)
    print(f'PASS shared direct creative PLAY: {len(versions)} releases, {len(rounds)} rounds, one host')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--world', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--release', action='append', choices=list(RELEASES))
    parser.add_argument('--threshold', type=bounded_int(-1, 65535), default=256)
    parser.add_argument('--radius', type=bounded_int(1, 6), default=1,
                        help='freeze a wider build area and verify unload, exploration and re-entry')
    parser.add_argument('--hold', type=bounded_int(3, 1200))
    parser.add_argument('--no-heartbeat', dest='heartbeat', action='store_false')
    parser.add_argument('--room', action='store_true', help='also require player lists, movement and visibility')
    parser.add_argument('--chat', action='store_true', help='also require room chat and consent checks (implies --room)')
    parser.add_argument('--inventory', action='store_true', help='exercise main inventory, hand swap, and offhand use')
    parser.add_argument('--hands', action='store_true', help='also require hand equipment and gesture synchronization')
    parser.add_argument('--chest', action='store_true', help='also exchange shared stacks on 1.12.2..26.4')
    run(parser.parse_args())


if __name__ == '__main__':
    main()
