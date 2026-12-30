#!/usr/bin/env python3
"""Reconstruct every spectator view from captured packets and the original saved-chunk index."""
import argparse
import gzip
import json
from pathlib import Path

import preview_transport
from release_chunks import require
from release_wire import ReplayWire
from run_play393_dual import bounded_int, write_json
from run_preview_navigation import VERSIONS, file_hash, snapshot, stored_legacy_chunks
from run_preview_views import check_reconnect, exercise
from viaproxy import LOOPBACK


def replay(root, source, protocols, cap, archive=None):
    manifest = root / 'result.json'
    report = json.loads(manifest.read_text(encoding='utf-8'))
    require(report.get('schema') == 'astrium.preview-views.v1' and report['passed'] and
            report['source_unchanged'] and snapshot(source) == report['world_hashes'],
            'wrong report or saved world')
    rows = report['previews']
    require(set(rows) == {str(p) for p in protocols} and len(rows) == len(protocols),
            'unexpected protocol coverage')
    stored = stored_legacy_chunks(source)
    files = [manifest]
    summary = {'protocols': list(protocols), 'server_view': cap, 'sessions': 0,
               'frames': 0, 'wire_bytes': 0, 'resizes': 0, 'added': 0, 'removed': 0,
               'batch_crossings': 0, 'malformed_rejections': 0, 'passed': True}
    for protocol in protocols:
        group = root / str(protocol)
        row = rows[str(protocol)]
        require(row['version'] == VERSIONS[protocol] and row['passed'] and row['copy_unchanged'] and
                row['process']['exit_code'] == 0 and row['process']['stopped'] and
                row['server_view'] == cap and row['compression_threshold'] == 256,
                f'{protocol}: invalid host evidence')
        args = row['host_args']
        require(args[0] == '--net-port' and args[2:4] == ['--bind-ip', LOOPBACK] and
                args[10:] == ([] if protocol == 340 else ['--legacy-protocol', str(protocol)]),
                f'{protocol}: invalid listener')
        port = int(args[1])
        props = group / 'server.properties'
        require(props.read_text(encoding='ascii').splitlines() ==
                ['online-mode=false', 'max-players=1', f'view-distance={cap}',
                 'network-compression-threshold=256'], 'preview properties differ')
        files.extend([props, group / 'host.log'])
        for case in ('resize', 'reconnect'):
            record = row[case]
            transcript = group / (case + '.bin.gz')
            require(file_hash(transcript) == record['transcript_sha256'], 'transcript digest mismatch')
            files.extend([transcript, *preview_transport.paths(group, case)])
            with gzip.open(transcript, 'rb') as stream:
                actual = exercise(ReplayWire(stream), port, stored, protocol, record['timestamp'], case, cap)
                require(not stream.read(1), 'unconsumed view transcript')
            actual['transcript_sha256'] = file_hash(transcript)
            actual['transport'] = preview_transport.verify(group, case, 256)
            require(json.loads(json.dumps(actual)) == record, f'{protocol}/{case}: view replay mismatch')
            summary['sessions'] += 1
            summary['malformed_rejections'] += int(actual['malformed_rejected'])
            for direction in ('clientbound', 'serverbound'):
                stats = actual['transport'][direction]
                summary['frames'] += stats['frames']
                summary['wire_bytes'] += stats['wire_bytes']
            for event in actual['events']:
                summary['resizes'] += int('radius' in event)
                summary['added'] += len(event.get('added', ()))
                summary['removed'] += len(event.get('removed', ()))
        check_reconnect(row['resize'], row['reconnect'], protocol)
        summary['batch_crossings'] += int(protocol >= 764 and cap > 2)
    if archive:
        require(not archive.resolve().is_relative_to(source.resolve()), 'archive inside source world')
        summary['archive_sha256'] = preview_transport.archive_evidence(root, files, archive)
    return summary


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--run', type=Path, required=True)
    parser.add_argument('--legacy-world', type=Path, required=True)
    parser.add_argument('--protocol', type=int, choices=VERSIONS, nargs='+', help='default all profiles')
    parser.add_argument('--server-view', type=bounded_int(2, 8), default=4)
    parser.add_argument('--archive', type=Path, help='new evidence ZIP excluding binaries and worlds')
    parser.add_argument('--output', type=Path, help='new replay report')
    args = parser.parse_args()
    if args.output and (args.output.exists() or args.output.resolve().is_relative_to(args.legacy_world.resolve())
                        or (args.archive and args.output.resolve() == args.archive.resolve())):
        parser.error('choose a new output outside the saved world and separate from the archive')
    summary = replay(args.run, args.legacy_world, args.protocol or VERSIONS, args.server_view, args.archive)
    if args.output:
        write_json(args.output, summary)
    print(json.dumps(summary))


if __name__ == '__main__':
    main()
