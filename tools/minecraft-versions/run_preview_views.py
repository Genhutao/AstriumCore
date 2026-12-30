#!/usr/bin/env python3
"""Check per-connection view changes on native 340–777 saved-world listeners."""
import argparse
import gzip
import json
import shutil
import socket
import struct
import time
from pathlib import Path

import preview_transport
from release_chunks import require
from release_wire import RecordedWire, ReplayWire, settings
from run_play393_dual import bounded_int, write_json
from run_preview_navigation import (CLEAR, Legacy, Pose, VERSIONS, file_hash, legacy_window, listener,
                                    marked, snapshot, status, stored_legacy_chunks)
from run_release_play import free_ports
from viaproxy import LOOPBACK, encode_string


def ids(protocol):
    """PLAY Client Information and Disconnect from pinned release tables."""
    require(protocol in VERSIONS, 'unsupported saved-world protocol')
    settings_id = next(value for last, value in (
        (404, 4), (758, 5), (759, 7), (760, 8), (761, 7), (763, 8), (765, 9),
        (767, 10), (770, 12), (774, 13), (777, 14)) if protocol <= last)
    disconnect = next(value for last, value in (
        (340, 0x1a), (404, 0x1b), (498, 0x1a), (578, 0x1b), (736, 0x1a), (754, 0x19),
        (758, 0x1a), (759, 0x17), (760, 0x19), (761, 0x17), (763, 0x1a), (765, 0x1b),
        (767, 0x1d), (769, 0x1d), (772, 0x1c), (777, 0x20)) if protocol <= last)
    return settings_id, disconnect


class Views(Legacy):
    def request(self, raw):
        protocol = self.profile.protocol
        self.wire.send(ids(protocol)[0], settings(protocol, view=raw, locale='zh_cn'))

    def resized(self, radius, *, hold=False):
        previous = self.radius
        before = set(self.view)
        after = legacy_window(self.pose.center, self.stored, radius)
        require(after != before, 'fixture has no distinct terrain at requested radius')
        self.receive(radius=radius, hold_batch=hold)
        delta = self.events[-1]
        require(delta['added'] == sorted(after - before) and delta['removed'] == sorted(before - after),
                'incorrect view delta')
        delta.update(previous_radius=previous, radius=radius)
        self.where()  # all requested chunks arrived and nothing followed except the reply

    def delayed_move(self):
        require(self.held_batch, 'crossing test requires an outstanding batch')
        flags = 2 if self.profile.protocol >= 768 else 0
        target = Pose(-31.875, self.spawn.y + 1.5, -47.875, 61.5, 10.25)
        for x in (-31.125, target.x):
            self.wire.send(self.profile.move, struct.pack('>dddffB', x, target.y, target.z, 1., 2., flags))
        self.wire.send(self.profile.move + 1, struct.pack('>ffB', target.yaw, target.pitch, flags))
        self.where()  # no premature correction or displacement
        self.ack_batch()
        self.held_batch = False
        self.receive(moved=target)
        self.where()
        self.message('mark', marked(target))
        self.jump('spawn', self.spawn)
        self.jump('back', target)  # the teleport must contain the last look-only update too
        self.message('clear', CLEAR)

    def malformed(self):
        protocol = self.profile.protocol
        settings_id, disconnect = ids(protocol)
        self.wire.send(settings_id, settings(protocol, view=3) + b'\x00')
        kind, data = self.wire.receive()
        reason = b'Malformed preview Client Information'
        expected = (b'\x08' + len(reason).to_bytes(2, 'big') + reason if protocol >= 765
                    else encode_string('{"text":"' + reason.decode('ascii') + '"}'))
        require(kind == disconnect and data.read(len(expected)) == expected,
                'malformed PLAY information did not cause a protocol-specific disconnect')
        data.finish()


def exercise(wire, port, stored, protocol, timestamp, case, cap):
    batched = protocol >= 764
    config = (cap, 2) if batched and case == 'resize' else ()
    initial = min(2, cap) if config else cap
    client = Views(wire, port, 'ViewProbe', stored, protocol, timestamp, None,
                   server_view=cap, config_views=config, initial_view=initial)
    initial_chunks = len(client.view)
    if case == 'resize' and cap > 2:
        if not batched:
            client.request(2)
            client.resized(2)
        client.request(127)
        client.resized(cap, hold=batched)
        if batched:
            require(client.held_batch, 'expected an outstanding final batch')
            # Acknowledgement delayed. Neither earlier requests nor their
            # superseding request may perturb the old view until it arrives.
            client.request(3)
            client.request(cap)
            client.request(1)
            client.where()
            client.ack_batch()
            client.held_batch = False
        else:
            client.request(1)
        client.resized(2)
        for x, z in [(-32.0, -48.0), (-32.125, -48.125)]:
            client.step(Pose(x, client.spawn.y + 1.0, z, 15.0, -1.25))
        require(client.pose.center == (-3, -4), 'negative chunk boundary was not crossed')
        client.request(3)
        client.resized(3, hold=batched)
        if batched:
            client.delayed_move()
        client.request(255)  # signed -1, cannot request the host maximum
        client.resized(2)
    elif case == 'resize':
        client.request(127)
        client.where()
        client.request(0)
        client.where()
    else:
        client.malformed()
    return {'case': case, 'timestamp': timestamp, 'config': list(config),
            'uuid': client.login_id, 'session_id': client.session_id, 'join': client.join,
            'initial_radius': initial, 'initial_chunks': initial_chunks, 'events': client.events,
            'batches': client.batches, 'chunk_hashes': client.chunks, 'lights': client.lights,
            'malformed_rejected': case == 'reconnect', 'final_radius': client.radius}


def probe(root, port, protocol, row):
    stored = stored_legacy_chunks(root / 'world')
    for case in ('resize', 'reconnect'):
        status(port, protocol, 0)
        path = root / (case + '.bin.gz')
        stamp = time.time_ns() // 1_000_000
        params = (port, stored, protocol, stamp, case, row['server_view'])
        with gzip.open(path, 'xb', compresslevel=1) as stream, \
                socket.create_connection((LOOPBACK, port), timeout=8) as sock, \
                preview_transport.capture(sock, root, case) as captured:
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            report = exercise(RecordedWire(captured, time.monotonic() + 30, stream), *params)
            if case == 'resize':
                status(port, protocol, 1)
                sock.shutdown(socket.SHUT_WR)
            require(not sock.recv(1), 'unexpected trailing data')
        status(port, protocol, 0)
        with gzip.open(path, 'rb') as transcript:
            require(exercise(ReplayWire(transcript), *params) == report and not transcript.read(1),
                    'view replay mismatch')
        report['transport'] = preview_transport.verify(root, case, row['compression_threshold'])
        report['transcript_sha256'] = file_hash(path)
        row[case] = report
    check_reconnect(row['resize'], row['reconnect'], protocol)


def check_reconnect(first, second, protocol):
    require(first['uuid'] == second['uuid'], 'expected the same offline identity')
    if protocol >= 776:
        require(first['session_id'] != second['session_id'], 'reused session ID')
    for key, digest in second['chunk_hashes'].items():
        require(first['chunk_hashes'].get(key) == digest, 'changed terrain on reconnect')


def run(args):
    source = args.legacy_world.resolve(strict=True)
    out = args.out.resolve()
    require(not out.is_relative_to(source), 'output inside source world')
    out.mkdir(parents=True)
    host = out / 'native' / args.host.name
    host.parent.mkdir()
    bridge = host.with_name('mcchajian_bridge.dll')
    shutil.copy2(args.host, host)
    shutil.copy2(args.host.with_name(bridge.name), bridge)
    before = snapshot(source)
    report = {'schema': 'astrium.preview-views.v1', 'passed': False, 'source': str(source),
              'world_hashes': before, 'host_sha256': file_hash(host),
              'bridge_sha256': file_hash(bridge), 'previews': {}}
    try:
        for protocol in args.protocol or VERSIONS:
            root = out / str(protocol)
            root.mkdir()
            world = root / 'world'
            shutil.copytree(source, world)
            require(snapshot(world) == before, 'world copy differs from source')
            row = report['previews'][protocol] = {
                'version': VERSIONS[protocol], 'server_view': args.server_view,
                'compression_threshold': 256, 'passed': False}
            try:
                port = free_ports()[0]
                with listener(root, host, protocol, port, args.hold, row):
                    probe(root, port, protocol, row)
                row['passed'] = True
            finally:
                row['copy_unchanged'] = snapshot(world) == before
                row['passed'] &= row['copy_unchanged']
                write_json(root / 'session.json', row)
            require(row['passed'], 'preview wrote to its copy')
            print(f'{protocol} {VERSIONS[protocol]} passed', flush=True)
        report['passed'] = True
    except Exception as error:
        report['error'] = f'{type(error).__name__}: {error}'
        raise
    finally:
        report['source_unchanged'] = snapshot(source) == before
        report['passed'] &= report['source_unchanged']
        write_json(out / 'result.json', report)
    return 0 if report['passed'] else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--legacy-world', type=Path, required=True, help='1.12.2 spawn2 fixture')
    parser.add_argument('--out', type=Path, required=True, help='new evidence directory')
    parser.add_argument('--protocol', type=int, choices=VERSIONS, nargs='+', help='default all profiles')
    parser.add_argument('--server-view', type=bounded_int(2, 8), default=4)
    parser.add_argument('--hold', type=bounded_int(4, 120), default=30)
    args = parser.parse_args()
    if args.protocol and len(args.protocol) != len(set(args.protocol)):
        parser.error('duplicate protocols')
    return run(args)


if __name__ == '__main__':
    raise SystemExit(main())
