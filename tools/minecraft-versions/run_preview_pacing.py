#!/usr/bin/env python3
"""Measure native spectator chunk delivery and exercise delayed or missing acknowledgements."""
import argparse
import gzip
import json
import select
import shutil
import socket
import struct
import time
from pathlib import Path

import preview_transport
from release_chunks import require
from release_wire import RecordedWire, ReplayWire
from run_play393_dual import bounded_int, write_json
from run_preview_navigation import (VERSIONS, file_hash, legacy_profile, listener, snapshot, status,
                                    stored_legacy_chunks)
from run_preview_views import Views, ids
from run_release_play import free_ports
from viaproxy import LOOPBACK, encode_string

RATE = 0.5
CAP = 4


class TimedWire(RecordedWire):
    def __init__(self, sock, deadline, trace):
        super().__init__(sock, deadline, trace)
        self.records = []
        self.origin = time.monotonic_ns()

    def record(self, direction, packet_id, body):
        self.records.append((direction.decode('ascii'), packet_id, time.monotonic_ns() - self.origin))
        super().record(direction, packet_id, body)


class SlowReceiver(Views):
    def ack_batch(self):
        # The first batch precedes the welcome message. Withhold ACK #2 instead,
        # while more chunks are still needed and no unrelated frames are due.
        if len(self.batches) == 2 and isinstance(self.wire, TimedWire):
            sockets, _, _ = select.select([self.wire.sock.sock], [], [], .4)
            require(not sockets, 'received bytes while the second batch was unacknowledged')
        self.wire.send(self.profile.batch_reply, struct.pack('>f', RATE))


def run_session(wire, port, protocol, stored, stamp, check_idle, timeout):
    client = SlowReceiver(wire, port, 'PaceProbe', stored, protocol, stamp, None,
                          server_view=CAP, config_views=(CAP,), initial_view=CAP)
    batches = list(client.batches)
    loaded = len(client.view)
    if check_idle:
        if not client.keepalives:
            client.receive(heartbeat=True)
        client.where()  # force an observable reply after the keepalive echo
    if timeout:
        client.request(2)
        client.resized(2)
        client.request(3)
        client.resized(3, hold=True)
        require(client.held_batch, 'missing final unacknowledged batch')
        before = len(client.keepalives)
        client.receive(heartbeat=True)
        client.where()
        require(len(client.keepalives) > before, 'timeout case must keep answering heartbeats')
        kind, data = wire.receive()
        while kind == client.profile.heartbeat:
            wire.send(client.profile.reply, bytes(data.read(8)))
            data.finish()
            kind, data = wire.receive()
        reason = b'Timed out waiting for chunk batch acknowledgement'
        expected = (b'\x08' + len(reason).to_bytes(2, 'big') + reason if protocol >= 765
                    else encode_string('{"text":"' + reason.decode('ascii') + '"}'))
        require(kind == ids(protocol)[1] and data.read(len(expected)) == expected,
                'missing ACK did not trigger its own timeout')
        data.finish()
    return {'batches': batches, 'chunks': loaded, 'heartbeats': len(client.keepalives),
            'session_id': client.session_id, 'uuid': client.login_id, 'events': client.events,
            'timed_out': timeout, 'idle_checked': check_idle}


def metrics(records, session, protocol, strict):
    profile = legacy_profile(protocol)
    chunks = [ns for direction, kind, ns in records if direction == 'C' and kind == profile.chunk]
    count = session['chunks']
    require(count > 9 and len(chunks) >= count, 'expected terrain beyond the initial ring')
    elapsed = (chunks[count - 1] - chunks[8]) / 1e6
    results = {'first_ring_to_full_ms': round(elapsed, 2)}
    if protocol < 764:
        return results
    batches = session['batches']
    require(batches[0] == 9 and sum(batches) == count, 'incorrect delivery count')
    end_id = 0x0b if protocol >= 770 else 0x0c
    ends = [ns for direction, kind, ns in records if direction == 'C' and kind == end_id]
    acks = [ns for direction, kind, ns in records if direction == 'S' and kind == profile.batch_reply]
    require(len(ends) == len(acks) + int(session['timed_out']), 'unexpected ACK count')
    withheld = (acks[1] - ends[1]) / 1e6
    require(withheld >= 390, 'probe did not exercise delayed ACK')
    results.update(max_followup_batch=max(batches[1:]), second_ack_delay_ms=round(withheld, 2))
    if strict:
        require(max(batches[1:]) == 1, 'low receiver rate was ignored')
        # Clocking happens before the socket send, so allow scheduling jitter
        # and two boundary intervals when measuring from the client.
        require(elapsed >= (count - 11) * 100, 'chunks exceeded the requested average rate')
    if session['timed_out']:
        interval = (records[-1][-1] - ends[-1]) / 1e9
        require(29 <= interval <= 38, 'unexpected acknowledgement timeout interval')
        results['timeout_seconds'] = round(interval, 3)
    return results


def probe(root, protocol, port, row, args):
    stored = stored_legacy_chunks(root / 'world')
    status(port, protocol, 0)
    batched = protocol >= 764
    params = (port, protocol, stored, time.time_ns() // 1_000_000, args.idle,
              args.timeout and batched)
    row['stamp'] = params[3]
    case = 'paced'
    path = root / (case + '.bin.gz')
    with gzip.open(path, 'xb', compresslevel=1) as trace, socket.socket() as sock:
        sock.settimeout(8)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 8192)
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        sock.connect((LOOPBACK, port))
        row['receive_buffer'] = sock.getsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF)
        with preview_transport.capture(sock, root, case) as captured:
            wire = TimedWire(captured, time.monotonic() + args.hold, trace)
            result = row['session'] = run_session(wire, *params)
            if not result['timed_out']:
                status(port, protocol, 1)
                sock.shutdown(socket.SHUT_WR)
            sock.settimeout(6)
            require(not sock.recv(1), 'unexpected trailing data')
    status(port, protocol, 0)
    with gzip.open(path, 'rb') as trace:
        require(run_session(ReplayWire(trace), *params) == result and not trace.read(1),
                'paced session replay mismatch')
    row['trace_sha256'] = file_hash(path)
    row['wire'] = preview_transport.verify(root, case, row['compression_threshold'])
    row['frame_times_ns'] = wire.records
    row['metrics'] = metrics(wire.records, result, protocol, not args.baseline)
    print(json.dumps({'protocol': protocol, **row['metrics']}), flush=True)


def run(args):
    source = args.legacy_world.resolve(strict=True)
    target = args.out.resolve()
    require(not target.is_relative_to(source), 'output inside source')
    target.mkdir(parents=True)
    before = snapshot(source)
    exe = target / 'native' / args.host.name
    exe.parent.mkdir()
    bridge = exe.with_name('mcchajian_bridge.dll')
    shutil.copy2(args.host, exe)
    shutil.copy2(args.host.with_name(bridge.name), bridge)
    report = {'schema': 'astrium.preview-pacing.v1', 'passed': False, 'measurement_only': args.baseline,
              'server_view': CAP, 'requested_chunks_per_tick': RATE, 'host_sha256': file_hash(exe),
              'bridge_sha256': file_hash(bridge), 'world_hashes': before, 'sessions': {}}
    try:
        for protocol in args.protocol:
            root = target / str(protocol)
            root.mkdir()
            shutil.copytree(source, root / 'world')
            require(snapshot(root / 'world') == before, 'world copy changed before start')
            row = report['sessions'][protocol] = {'server_view': CAP, 'version': VERSIONS[protocol],
                                                  'compression_threshold': args.threshold}
            try:
                port = free_ports()[0]
                with listener(root, exe, protocol, port, args.hold, row):
                    probe(root, protocol, port, row, args)
            finally:
                row['copy_unchanged'] = snapshot(root / 'world') == before
            require(row['copy_unchanged'], 'host wrote the preview world')
        report['passed'] = True
    except Exception as error:
        report['error'] = f'{type(error).__name__}: {error}'
        raise
    finally:
        report['source_unchanged'] = snapshot(source) == before
        report['passed'] &= report['source_unchanged']
        write_json(target / 'result.json', report)
    return 0 if report['passed'] else 1


class TimedReplay(ReplayWire):
    """Bind each captured timestamp to its directional packet before using it."""
    def __init__(self, stream, records):
        super().__init__(stream)
        self.records = iter(records)
        self.previous = -1

    def record(self, expected):
        kind, body = super().record(expected)
        direction, saved, stamp = next(self.records)
        require((direction.encode('ascii'), saved) == (expected, kind) and
                isinstance(stamp, int) and stamp >= self.previous, 'incorrect timing record')
        self.previous = stamp
        return kind, body


def replay(args):
    root = args.replay.resolve(strict=True)
    out = args.out.resolve()
    require(not out.is_relative_to(args.legacy_world.resolve()), 'output inside source world')
    out.mkdir(parents=True)
    manifest = root / 'result.json'
    report = json.loads(manifest.read_text('utf8'))
    require(report['schema'] == 'astrium.preview-pacing.v1' and report['passed'] and
            report['source_unchanged'] and report['world_hashes'] == snapshot(args.legacy_world) and
            report['measurement_only'] == args.baseline and report['server_view'] == CAP and
            report['requested_chunks_per_tick'] == RATE and
            set(report['sessions']) == set(map(str, args.protocol)), 'wrong pacing test or inputs')
    stored = stored_legacy_chunks(args.legacy_world)
    files = [manifest]
    result = {'passed': True, 'measurement_only': args.baseline, 'metrics': {}}
    for protocol in args.protocol:
        row = report['sessions'][str(protocol)]
        directory = root / str(protocol)
        path = directory / 'paced.bin.gz'
        require(row['copy_unchanged'] and row['process']['stopped'] and row['process']['exit_code'] == 0 and
                row['compression_threshold'] == args.threshold and file_hash(path) == row['trace_sha256'] and
                preview_transport.verify(directory, 'paced', args.threshold) == row['wire'],
                'altered transport or host failed')
        records = row['frame_times_ns']
        with gzip.open(path, 'rb') as trace:
            wire = TimedReplay(trace, records)
            session = run_session(wire, int(row['host_args'][1]), protocol, stored, row['stamp'],
                                  args.idle, args.timeout and protocol >= 764)
            require(not trace.read(1) and next(wire.records, None) is None and
                    json.loads(json.dumps(session)) == row['session'], 'incorrect paced session')
        measured = metrics(records, session, protocol, not args.baseline)
        require(measured == row['metrics'], 'changed pacing metrics')
        result['metrics'][protocol] = measured
        files.extend([path, *preview_transport.paths(directory, 'paced'),
                      directory / 'server.properties', directory / 'host.log'])
    result['archive_sha256'] = preview_transport.archive_evidence(root, files, out / 'evidence.zip')
    write_json(out / 'replay.json', result)
    print(json.dumps(result))
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--host', type=Path)
    mode.add_argument('--replay', type=Path, help='verify and archive a completed capture')
    parser.add_argument('--legacy-world', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--protocol', choices=VERSIONS, type=int, nargs='+', default=[340, 777])
    parser.add_argument('--hold', type=bounded_int(5, 180), default=80)
    parser.add_argument('--threshold', type=bounded_int(-1, 65536), default=256)
    parser.add_argument('--idle', action='store_true', help='wait for a keepalive after loading')
    parser.add_argument('--timeout', action='store_true', help='withhold the final ACK on 764 and newer')
    parser.add_argument('--baseline', action='store_true', help='measure without enforcing the receiver rate')
    args = parser.parse_args()
    if len(set(args.protocol)) != len(args.protocol):
        parser.error('duplicate protocols')
    return replay(args) if args.replay else run(args)


if __name__ == '__main__':
    raise SystemExit(main())
