#!/usr/bin/env python3
"""Run independent loopback saved-world projections and replay them on stock packet codecs.

Each release starts its own native host with a copy of the same 1.12.2 world.
At most one stock Java verifier runs at a time. The separate 26.4 natural
preview and the normal writable 1.21.11 server use different entry points.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
from types import SimpleNamespace
import zipfile

from release_chunks import require
from run_play393_dual import bounded_int, sha256_file, write_json
from run_preview_navigation import RELEASES, VERSIONS, run as navigate
from verify_legacy_preview import ADAPTER, STOCK, compare
from viaproxy import MAX_FRAME


def selection(requested):
    require(RELEASES.keys() == STOCK.keys(), 'missing a pinned server JAR identity')
    labels = requested or sorted(RELEASES, key=lambda v: tuple(map(int, v.split('.'))))
    require(labels and len(set(labels)) == len(labels), 'duplicate or empty release selection')
    require(set(labels) <= RELEASES.keys(), 'unknown release')
    return labels


def launch(args, base, label):
    target = base / label
    print(f'Starting {label} on protocol {RELEASES[label]}', flush=True)
    result = navigate(SimpleNamespace(
        host=args.host, legacy_world=args.legacy_world, legacy_release=label, legacy_protocol=340,
        legacy_threshold=args.legacy_threshold, modern_world=None, registry=None, oracle=None,
        hold=args.hold, out=target))
    require(result == 0, f'{label}: navigation failed')
    return target


def summarize(base, checks, labels):
    require(set(checks['checks']) == set(labels), 'comparison omitted a release')
    builds, worlds, rows = set(), [], []
    for label in labels:
        stock = checks['checks'][label]
        report = base / label / 'result.json'
        require(sha256_file(report) == stock['input_sha256'], f'{label}: input changed after verification')
        data = json.loads(report.read_text(encoding='utf-8'))
        builds.add((data['host_sha256'], data['bridge_sha256']))
        protocol = RELEASES[label]
        live = data['previews'][str(protocol)]
        worlds.append(live['world_before'])
        require(live['release'] == label and live['status_version'] == VERSIONS[protocol],
                f'{label}: unexpected status or release label')
        require(set(map(int, live['rejected_protocols'])) == (set(VERSIONS) | {778}) - {protocol},
                f'{label}: incomplete mismatch coverage')
        rejected = live.get('configuration_rejections', [])
        require(len(rejected) == (4 if protocol >= 766 else 2 if protocol >= 764 else 0),
                f'{label}: incomplete configuration coverage')
        row = {'release': label, 'protocol': protocol, **stock['counts'],
               'unique_chunks': len(live['chunks']), 'threshold': live['compression_threshold'],
               'mismatch_rejections': len(live['rejected_protocols']),
               'configuration_rejections': rejected}
        for direction in ('clientbound', 'serverbound'):
            row[direction] = {k: sum(event['transport'][direction][k] for event in live['events'])
                              for k in ('frames', 'compressed_frames', 'wire_bytes', 'baseline_bytes')}
        rows.append(row)
    require(len(builds) == 1 and all(world == worlds[0] for world in worlds),
            'captures must use a single build and identical saved-world files')
    host, bridge = next(iter(builds))
    return {'schema': 'astrium.preview-matrix.v1', 'passed': True,
            'scope': 'loopback spectator projections of the same saved 1.12.2 world',
            'releases': len(labels), 'protocols': checks['protocols'],
            'complete': set(labels) == RELEASES.keys(), 'host_sha256': host, 'bridge_sha256': bridge,
            'world_files': len(worlds[0]), 'counts': checks['counts'], 'checks': rows}


def archive(base, labels):
    """Include evidence only. Leave binaries, JARs and saved worlds out."""
    target = base / 'evidence.zip'
    stock = base / 'stock'
    files = [base / 'summary.json', stock / 'result.json', stock / ADAPTER.name]
    for label in labels:
        case = base / label
        files.extend((case / 'result.json', stock / label / 'stock.log'))
        files.extend(sorted(p for p in (case / str(RELEASES[label])).iterdir()
                            if p.is_file() and p.suffix in ('.gz', '.log', '.properties')))
    with zipfile.ZipFile(target, 'x', zipfile.ZIP_DEFLATED, compresslevel=1) as bundle:
        for item in files:
            bundle.write(item, item.relative_to(base))
    with zipfile.ZipFile(target) as bundle:
        require(bundle.testzip() is None, 'evidence archive verification failed')
    write_json(base / 'archive.json', {'file': target.name, 'sha256': sha256_file(target),
                                       'size': target.stat().st_size, 'members': len(files)})


def run(args):
    labels = selection(args.release)
    base = args.out.resolve()
    for source in (args.legacy_world, args.references):
        require(not base.is_relative_to(source.resolve(strict=True)), 'output inside an input directory')
    for label in labels:
        jar = args.references / label / 'server.jar'
        require(jar.is_file() and jar.stat().st_size == STOCK[label][0], f'{label}: missing or wrong server JAR')
    base.mkdir(parents=True)
    pool = ThreadPoolExecutor(max_workers=args.hosts)
    try:
        sources = pool.map(lambda label: launch(args, base, label), labels)
        checks = compare(sources, base / 'stock', args.references, args.java, args.java25,
                         args.jvm_timeout, set(labels) == RELEASES.keys())
    finally:
        pool.shutdown(wait=True, cancel_futures=True)
    summary = summarize(base, checks, labels)
    write_json(base / 'summary.json', summary)
    archive(base, labels)
    print(json.dumps({k: v for k, v in summary.items() if k != 'checks'}), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--legacy-world', type=Path, required=True)
    parser.add_argument('--references', type=Path, required=True)
    parser.add_argument('--java', type=Path, required=True, help='Java 21 launcher for 1.x')
    parser.add_argument('--java25', type=Path, help='Java 25 launcher for 26.x')
    parser.add_argument('--release', action='append', choices=RELEASES,
                        help='repeat for a subset, omit for all pinned projections')
    parser.add_argument('--legacy-threshold', type=bounded_int(-1, MAX_FRAME), default=256)
    parser.add_argument('--hosts', type=bounded_int(1, 2), default=1,
                        help='concurrent isolated native listeners (default 1)')
    parser.add_argument('--hold', type=bounded_int(22, 180), default=35)
    parser.add_argument('--jvm-timeout', type=bounded_int(1, 3600), default=360)
    parser.add_argument('--out', type=Path, required=True, help='new evidence directory')
    run(parser.parse_args())


if __name__ == '__main__':
    main()
