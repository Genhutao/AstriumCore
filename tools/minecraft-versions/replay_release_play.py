#!/usr/bin/env python3
"""Replay a completed local release matrix from its saved post-framing transcripts."""

import argparse
import json
from pathlib import Path
import re

from native_config_views import replay_views
from probe_release_status import BACKEND_PROTOCOL, BACKEND_VERSION, prepare
from release_chunks import require
from release_packets import profile_for, read_packet_tables
from release_wire import offline_id, replay
from run_play393_dual import sha256_file, tree_snapshot, write_json
from run_release_play import host_evidence
from viaproxy import SHA256, check_java


def read(path):
    return json.loads(path.read_text(encoding='utf-8'))


def validate_session(root, profile, row, log):
    label = profile.release
    require(row['release'] == label and row['protocol'] == profile.protocol and
            row['enums'] == profile.enums, f'{label}: release mapping changed')
    require(row['pass'] and row['wire_pass'], f'{label}: live probe did not pass')
    require(row['uuid'] == str(offline_id(row['username'])), f'{label}: mismatched offline UUID')
    status = row['status']
    require(status['advertised_protocol'] == profile.protocol and
            status['ping_sent'] == status['pong_received'] and
            re.fullmatch('[0-9a-f]{16}', status['ping_sent']), f'{label}: bad status or pong')
    trace = root / 'traces' / f'{label}.bin.gz'
    require(sha256_file(trace) == row['trace_sha256'], f'{label}: changed transcript')
    require(read(trace.parent / f'{label}.json') == row, f'{label}: conflicting session evidence')
    replayed = replay(trace, profile, row)
    for key, value in json.loads(json.dumps(replayed)).items():
        require(row[key] == value, f'{label}: replay differs at {key}')
    current = host_evidence(log, row, root / 'server/world')
    require(current == row['backend'], f'{label}: backend evidence changed')
    return {'release': label, 'protocol': profile.protocol,
            'connection': current['connection'], 'chunks': replayed['unique_chunks'],
            'moves': current['accepted_moves'], 'answers': current['keepalives_answered']}


def binding(args, schema):
    root = args.run.resolve(strict=True)
    java, _ = check_java(args.java)
    report = read(root / 'report.json')
    require(report['schema'] == schema and report['pass'] and report['source_unchanged'] and
            report['source_world'] == report['source_after'] and
            all(record['stopped'] for record in report['processes']),
            'live run failed, was interrupted, or altered its source')
    require(report['via_sha256'] == SHA256 and
            report['catalog_sha256'] == sha256_file(args.catalog), 'different test inputs')
    require(report['copy_before']['sha256_manifest'] == report['source_world']['sha256_manifest'],
            'staged world differed from its source')
    verification = root / 'reference-verification.json'
    if 'reference_verification_sha256' in report:
        require(report['reference_verification_sha256'] == sha256_file(verification),
                'reference verification record changed')
    plan = prepare(read(args.catalog), read(verification), java, args.via_jar)
    require(plan == read(root / 'release-mapping.json'), 'release mappings differ')
    tables = read_packet_tables(java, args.via_jar)
    requested = report['requested']
    require(requested and len(set(requested)) == len(requested), 'empty or duplicate release labels')
    profiles = [profile_for(entry['id'], entry['protocol'], tables)
                for entry in plan['releases'] if entry['id'] in requested]
    require([p.release for p in profiles] == requested, 'incomplete release table')
    if args.all:
        require(len(profiles) == plan['release_count'], 'this was a subset run')
    require(report['release_pass'] == len(profiles) and
            report['protocol_pass'] == len({p.protocol for p in profiles}), 'inconsistent totals')
    native = root / 'server/native'
    require(sha256_file(native / 'mcchajian_host.exe') == report['host_sha256'] and
            sha256_file(native / 'mcchajian_bridge.dll') == report['bridge_sha256'],
            'host binaries changed')
    for key in ('rt', 'demo'):
        current = tree_snapshot(root / 'server' / key)
        require(current['sha256_manifest'] == report[key + '_snapshot']['sha256_manifest'],
                f'{key} classes changed')
    return root, report, profiles, tables


def run(args):
    root, report, profiles, tables = binding(args, 'astrium.release-play.v1')
    require(report['graceful_shutdown'] and len(profiles) == len(report['sessions']),
            'incomplete PLAY run')
    log = (root / 'host.log').read_text(encoding='utf-8', errors='replace')
    rows = [validate_session(root, profile, row, log)
            for profile, row in zip(profiles, report['sessions'], strict=True)]
    require(len({row['connection'] for row in rows}) == len(rows), 'reused connection evidence')
    require(all(row['port'] == report['frontend_port'] for row in report['sessions']),
            'wire sessions did not use the same frontend')
    views = {}
    if 'native_views' in report:
        profile = profile_for(BACKEND_VERSION, BACKEND_PROTOCOL, tables)
        views = replay_views(report['backend_port'], profile, report['native_views'],
                             root / 'traces', log)
        connections = [row['connection'] for row in [*rows, *views.values()]]
        require(len(set(connections)) == len(connections), 'reused native connection evidence')
    elif args.native_views:
        raise ValueError('missing native CONFIG and view tests')
    result = {'pass': True, 'scope': 'offline replay of previously recorded wire sessions',
              'releases': len(rows), 'protocols': len({p.protocol for p in profiles}),
              'native_view_cases': len(views), 'sessions': rows}
    if args.output:
        write_json(args.output, result)
    print(json.dumps({k: v for k, v in result.items() if k != 'sessions'}))


def parser(description=__doc__):
    ap = argparse.ArgumentParser(description=description)
    ap.add_argument('--run', type=Path, required=True)
    ap.add_argument('--catalog', type=Path, required=True)
    ap.add_argument('--java', type=Path, required=True)
    ap.add_argument('--via-jar', type=Path, required=True)
    ap.add_argument('--all', action='store_true', help='require the complete catalog')
    ap.add_argument('--native-views', action='store_true', help='require native view evidence')
    ap.add_argument('--output', type=Path)
    return ap


def main():
    run(parser().parse_args())


if __name__ == '__main__':
    main()
