#!/usr/bin/env python3
"""Replay 778 spectator traffic, optionally round-tripping peer packets on both 26.4 stock JARs."""
import argparse
from collections import Counter
import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import uuid

from preview_transport import archive_evidence

from release_chunks import require
from release_wire import offline_id
from run_play393_dual import sha256_file, write_json
from run_preview_presence import INFO, PEER_KINDS, PeerWire, information
from test_native_778 import BUNDLE_SHA256
from test_native_778_roam import BATCH_FINISH, BATCH_START, CHUNK
from test_native_protocol_gate import frame, read_varint, string, take, varint
from verify_legacy_preview import stock_classpath
from viaproxy import loopback_java_hosts

ADAPTER = Path(__file__).resolve().parents[2] / 'native/tests/modern778_presence_mojang.java'
STOCK = {'server': '61082a6d523bb729ae1e775a0c3c74bdee576c27', 'client': '4c2bf9e253762186ec9d85a4583ace96caa2a82e'}


def frames(path):
    with gzip.open(path, 'rb') as stream:
        while stream.peek(1):
            start = stream.tell()
            length = read_varint(stream)
            require(1 <= length < (1 << 21) and stream.tell() - start == len(varint(length)),
                    'bad length prefix')
            data = take(stream, length)
            packet = io.BytesIO(data)
            kind = read_varint(packet)
            require(packet.tell() == len(varint(kind)) and stream.tell() <= (96 << 20),
                    'bad type or oversized TCP trace')
            yield kind, packet.read(), frame(data)


def replay_session(root, port, case, row, expected, terrain, *, game_mode=3, visit=None,
                   protocol=778, matching_core=True):
    require(re.fullmatch(r'[0-9]{2}-[a-zA-Z0-9_]{1,16}', case), 'bad session filename')
    name = case.split('-', 1)[1]
    peer = offline_id(name)
    require(str(peer) == row['profile'], 'unexpected offline UUID')
    sid = uuid.UUID(row['session_id'])
    require(sid.version == 4 and peer != sid, 'unexpected session UUID')
    files = [root / f'{case}.{leg}.gz' for leg in ('sent', 'received')]
    require(sha256_file(files[0]) == row['sent_sha256'] and sha256_file(files[1]) == row['received_sha256'],
            'changed TCP recording')
    prefix = [(0, varint(protocol) + string('127.0.0.1') + struct.pack('>HB', port, 2)),
              (0, string(name) + bytes(16)), (3, b'')]
    if row['listed'] is not None:
        prefix.append((0, information(row['listed'])))
    version = {777: '26.3', 778: '26.4'}[protocol]
    pack = b'\x01' + string('minecraft') + string('core') + string(version)
    prefix += [(7, pack if matching_core else b'\0'), (3, b'')]
    sent = [(i, body) for i, body, _ in frames(files[0])]
    require(sent[:len(prefix)] == prefix, 'unverified handshake or listing settings')
    entries = []
    wire = PeerWire(None, name, entries, case)
    wire.game_mode = game_mode
    wire.protocol = protocol
    registry = hashlib.sha256()
    offer = [(0x0d, b'\x01' + string('minecraft:vanilla')), (0x0f, pack)]
    state = 'login'
    local = False
    batch = None
    deliveries = 0
    welcome = False
    for kind, body, raw in frames(files[1]):
        if protocol == 777 and state in ('join', 'play') and kind >= 2:
            kind += 1  # reuse 26.4 PLAY dispatch, preserve captured bytes
        if visit and state == 'play':
            visit(kind, body, raw, batch is not None)
        if state == 'login':
            options = b'\0' if protocol == 778 else b''
            require(kind == 2 and body == peer.bytes + string(name) + b'\0' + sid.bytes + options,
                    'bad Login Success')
            state = 'config'
        elif state == 'config':
            if offer:
                require((kind, body) == offer.pop(0), 'wrong CONFIG offer')
            elif kind == 3 and not body:
                if protocol == 777:
                    from generate_modern777 import ARTIFACTS
                    mode = 'matching-core' if matching_core else 'full-nbt'
                    expected_hash = ARTIFACTS[f'registry-777-{mode}.bin']
                else:
                    expected_hash = BUNDLE_SHA256[0 if matching_core else 1]
                require(registry.hexdigest() == expected_hash, 'wrong CONFIG registry/tag bundle')
                state = 'join'
            else:
                registry.update(raw)
        elif state == 'join':
            if row['duplicate']:
                reason = b'This preview player is already connected'
                require(kind == 0x21 and body == b'\x08' + len(reason).to_bytes(2, 'big') + reason,
                        'bad duplicate refusal')
                state = 'closed'
            else:
                require(kind == 0x33 and body[:4] == struct.pack('>i', 1), 'invalid listener Join Game')
                state = 'play'
        elif state == 'closed':
            raise ValueError('data after disconnect')
        elif kind == INFO and not local:
            require(body == b'\x05\x01' + peer.bytes + string(name) + bytes((0, game_mode)), 'wrong local player')
            local = True
        elif kind == BATCH_START:
            require(batch is None and not body, 'nested batch')
            batch = 0
        elif kind == CHUNK:
            require(batch is not None, 'unbatched 26.4 terrain')
            x, z = struct.unpack_from('>ii', body)
            key = f'chunk.{x}.{z}.bin'
            require(hashlib.sha256(raw).hexdigest() == terrain[key]['sha256'], 'unexpected chunk bytes')
            deliveries += 1
            batch += 1
        elif kind == BATCH_FINISH:
            require(batch and body == varint(batch) and (welcome or batch == 25), 'bad Batch Finish')
            batch, welcome = None, True
        elif kind in PEER_KINDS or (protocol == 777 and kind == 0x56):
            require(local and welcome and batch is None, 'peer event outside the PLAY window')
            wire.apply(kind, body, raw)
        elif kind == 0x21:
            state = 'closed'
    require(batch is None and ((row['duplicate'] and state == 'closed') or (welcome and local)),
            'truncated subscription')
    require(entries == expected, 'peer frames do not match the TCP capture')
    return files, deliveries


def stock_compare(java, references, output, packet_file, count, *, adapter=ADAPTER, prefix='player_type=161'):
    jars = {k: (references / '26.4' / (k + '.jar')).resolve(strict=True) for k in STOCK}
    for side, jar in jars.items():
        with jar.open('rb') as stream:
            require(hashlib.file_digest(stream, 'sha1').hexdigest() == STOCK[side], 'wrong 26.4 ' + side)
    results = {}
    with tempfile.TemporaryDirectory(dir=output) as scratch:
        classpath = stock_classpath(jars['server'], '26.4', 778, Path(scratch)).split(os.pathsep)
        for side, jar in jars.items():
            cwd = output / side
            cwd.mkdir()
            (cwd / 'logs').mkdir()
            if side == 'client':
                classpath[0] = str(jar)
            log = cwd / 'codec.log'
            cmd = [str(java.resolve(strict=True)), '-Xms16m', '-Xmx192m', '-XX:+UseSerialGC',
                   '-XX:ActiveProcessorCount=1', '-Djava.awt.headless=true',
                   '-Dlog4j2.formatMsgNoLookups=true', loopback_java_hosts(cwd),
                   '--class-path', os.pathsep.join(classpath), str(adapter), str(packet_file)]
            with log.open('xb') as stream:
                result = subprocess.run(cmd, cwd=cwd, stdout=stream, stderr=subprocess.STDOUT, timeout=240)
            output_lines = log.read_text('utf8', errors='replace').splitlines()
            summary = next((s[s.index('PASS stock 26.4 '):] for s in output_lines if 'PASS stock 26.4 ' in s), '')
            require(result.returncode == 0 and f'{prefix} frames={count} ' in summary,
                    f'{side} codec verification failed, see {log}')
            results[side] = summary
    require(results['server'] == results['client'], 'stock codec summaries differ')
    return results


def run(args):
    source = args.run.resolve(strict=True)
    target = args.out.resolve()
    target.mkdir(parents=True)
    manifest, packet_file = source / 'result.json', source / 'peers.hex'
    report = json.loads(manifest.read_text('utf8'))
    require(report['schema'] == 'astrium.preview-presence.v1' and report['passed'] and report['source_unchanged'],
            'bad or failed presence report')
    require(not args.full or (report['second_room'] and report['timeout_exercised']), 'incomplete test coverage')
    require(set(report['rooms']) == ({'primary', 'second'} if report['second_room'] else {'primary'}),
            'wrong room set')
    files = [manifest, packet_file]
    loads = sessions = 0
    updates = []
    for label, row in report['rooms'].items():
        root = source / label
        require(row['copy_unchanged'] and row['process']['exit_code'] == 0 and row['process']['stopped'] and
                row['host_args'][2:4] == ['--bind-ip', '127.0.0.1'] and
                row['host_args'][-1] == '--modern-preview-presence' and row['counts'][-1] == 0 and
                max(row['counts']) == row['capacity'] and row['stock_reference_matches'] == len(row['chunks']),
                'bad room lifecycle or source binding')
        files.append(root / 'host.log')
        require(len(row['sessions']) == (11 if label == 'primary' else 2), 'incomplete room sessions')
        for case, session in row['sessions'].items():
            expected = [event for event in row['peer_frames'] if event['session'] == case]
            traces, deliveries = replay_session(root, int(row['host_args'][1]), case, session, expected, row['chunks'])
            files.extend(traces)
            loads += deliveries
            sessions += 1
        require(all(item['session'] in row['sessions'] for item in row['peer_frames']), 'unknown session in evidence')
        updates.extend(row['peer_frames'])
    counts = Counter(item['id'] for item in updates)
    require(set(counts) == PEER_KINDS and packet_file.read_text('ascii').splitlines() ==
            [f"{item['id']} {item['frame']}" for item in updates] and
            sha256_file(packet_file) == report['peers_sha256'], 'wrong peer codec input')
    verdict = {'passed': True, 'sessions': sessions, 'rooms': len(report['rooms']),
               'peer_frames': len(updates), 'packet_counts': dict(counts), 'chunks': loads,
               'peers_sha256': report['peers_sha256']}
    if args.java:
        verdict['stock'] = stock_compare(args.java, args.references, target, packet_file, len(updates))
    if args.archive:
        verdict['archive_sha256'] = archive_evidence(source, files, target / 'evidence.zip')
    write_json(target / 'replay.json', verdict)
    print(json.dumps(verdict))


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--run', type=Path, required=True)
    ap.add_argument('--out', type=Path, required=True)
    ap.add_argument('--full', action='store_true', help='require simultaneous rooms and passive disconnect')
    ap.add_argument('--archive', action='store_true', help='write an offline evidence ZIP')
    ap.add_argument('--java', type=Path, help='local Java 25 executable for both stock JARs')
    ap.add_argument('--references', type=Path, help='local, pinned 26.4 references')
    args = ap.parse_args()
    if bool(args.java) != bool(args.references):
        ap.error('use --java and --references together')
    run(args)


if __name__ == '__main__':
    main()
