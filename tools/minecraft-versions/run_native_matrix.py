#!/usr/bin/env python3
"""Generate tables and test writable direct PLAY on a single localhost listener, serially.

The short run tests saved-item refusal and two player crafting scenarios on
every release. --full adds real workbench and chest transactions, per-adapter startup guards, three world restarts
and concurrent older/774/newer sessions. Each live test uses a fresh copy.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

from release_chunks import require
from run_native773 import RELEASE_PROTOCOL, ROOT, TABLES, TARGET, config_sections, profile_for
from run_native_pocket import versions_for
from run_play393_dual import sha256_file, tree_snapshot, write_json


def profiles(minimum, root):
    return {p: root / f'native{p}-tables' for p in sorted(TABLES) if p >= minimum}


def pairs(tables):
    # Test both ends of each adapter while keeping the suite linear.
    return [(p, 778) for p in tables if p < 774] + [(773, p) for p in tables if 774 < p < 778]


def check_tables(tables):
    for protocol, folder in tables.items():
        name, digest = TABLES[protocol]
        path = folder / name
        require(sha256_file(path) == digest, f'wrong table in {folder}')
        config_sections(path, protocol)
        for release in (TARGET[protocol], '1.21.11'):
            profile_for(folder, release)


def read_pass(path):
    record = json.loads(path.read_text('utf8'))
    require(record.get('pass') is True, f'incomplete report: {path}')
    return record


def check_stock(path, source, releases):
    data = read_pass(path)
    require(data.get('source', data.get('source_sha256')) == sha256_file(source),
            'stock report belongs to a different recording')
    stock = data['stock']
    require(set(stock) == set(releases), f'missing or unexpected official codec results: {list(stock)}')
    require(all(row['sessions'] > 0 and row['chunks'] > 0 and row['frames'] > row['chunks'] and
                row['sections'] == row['chunks'] * 24 for row in stock.values()), 'incomplete stock packet coverage')
    return {key: sum(row[key] for row in stock.values())
            for key in ('sessions', 'frames', 'chunks', 'sections', 'inventories')}


def invoke(tool, *options, host_java=None):
    env = os.environ.copy()
    if host_java:
        env['JAVA_HOME'] = str(host_java.parent.parent)
    command = [sys.executable, '-u', '-B', '-X', 'utf8', str(Path(__file__).with_name(tool + '.py'))]
    subprocess.run([*command, *map(str, options)], check=True, env=env)


def run(args):
    out = args.out.resolve()
    live = args.replay is None
    source = out if live else args.replay.resolve(strict=True)
    tables = profiles(args.minimum, args.tables.resolve(strict=True) if args.tables else source / 'tables')
    releases = versions_for(tables)
    inputs = [args.java, args.java25, args.references]
    if args.tables:
        inputs.append(args.tables)
    if live:
        require(all((args.host, args.world, args.classes, args.demo)), 'live run needs host, world, classes and demo')
        inputs.extend([args.host.parent, args.world, args.classes, args.demo, args.deps_cp])
    else:
        inputs.append(source)
    for path in inputs:
        require(not out.is_relative_to(path.resolve(strict=True)), 'output inside an input')
    before = tree_snapshot(args.world) if live else None
    out.mkdir(parents=True)
    result = {'schema': 'astrium.direct-matrix.v1', 'full': args.full, 'live': live, 'pass': False,
              'releases': list(releases), 'tables': {str(p): TABLES[p][1] for p in tables}, 'checks': {}}
    java = ['--java', args.java, '--references', args.references]
    stock = [*java, '--java25', args.java25]
    server = ['--host', args.host, '--world', args.world, '--classes', args.classes, '--demo', args.demo,
              '--deps-cp', args.deps_cp]
    grid = [arg for p, folder in tables.items() for arg in (f'--tables{p}', folder)]

    def exercise(name, tool, options, official=(), individual=None):
        print('RUN', name, flush=True)
        folder = source / 'runs' / name
        if live:
            invoke(tool, *options, '--out', folder, *server, host_java=args.java)
        run_path = folder / 'report.json'
        record = read_pass(run_path)
        require(record['source_unchanged'], f'{name} modified its source')
        if live:
            require(record['source'] == before, f'{name} used an unexpected world')
        row = result['checks'][name] = {'source': sha256_file(run_path)}
        verified = out / 'stock' / name
        if individual:
            runtime = args.java if individual < 774 else args.java25
            invoke('verify_native773', *options, '--run', folder, '--out', verified,
                   '--java', runtime, '--references', args.references)
        elif official:
            invoke(tool, *options, '--out', folder, '--replay', *stock, '--stock-out', verified)
        else:
            invoke(tool, *options, '--out', folder, '--replay')
        if official:
            report = verified / 'report.json'
            row.update(check_stock(report, run_path, official))
            row['stock'] = sha256_file(report)
        row['pass'] = True

    try:
        if live and not args.tables:
            for p, folder in tables.items():
                generator = 'generate_native773' if p < 774 else 'generate_native778'
                invoke(generator, '--protocol', p, '--out', folder, *(java if p < 774 else stock))
        check_tables(tables)
        exercise('inventory', 'guard_native_inventory', ['--tables', tables[773]])
        adapted = [v for v in releases if RELEASE_PROTOCOL[v] != 774]
        for label, extra in [('pocket', []), ('stew', ['--stew'])]:
            exercise(label, 'run_native_pocket', grid + extra, adapted)
        if args.full:
            # Earlier matrices did not exercise stations. A current archive
            # declaring that check must never silently pass without it.
            if (live or 'stations' in read_pass(source / 'report.json')['checks'] or
                    (source / 'runs/stations/report.json').exists()):
                exercise('stations', 'run_native_pocket', grid + ['--stations'], adapted)
            for p, folder in tables.items():
                options = ['--protocol', p, '--tables', folder]
                if live:
                    guard = out / 'guards' / str(p)
                    invoke('guard_native773', *options, '--out', guard, '--host', args.host)
                    cases = read_pass(guard / 'report.json')['startup_cases']
                    require(len(cases) == (11 if p == 773 else 12), 'incomplete startup cases')
                    result['checks'][f'guard-{p}'] = {'pass': True, 'cases': len(cases),
                                                      'source': sha256_file(guard / 'report.json')}
                exercise(f'world-{p}', 'run_native773', options,
                         [v for v in releases if RELEASE_PROTOCOL[v] == p], p)
            for old, new in pairs(tables):
                options = ['--old-protocol', old, '--old-tables', tables[old],
                           '--modern-protocol', new, '--modern-tables', tables[new]]
                if live and old <= 770:
                    options.append('--controls')
                exercise(f'mixed-{old}-{new}', 'run_native_mixed', options, [TARGET[old], TARGET[new]])
        check_tables(tables)
        result['pass'] = all(c.get('pass') is True for c in result['checks'].values())
    finally:
        if live:
            result['source_unchanged'] = tree_snapshot(args.world) == before
            result['pass'] &= result['source_unchanged']
        write_json(out / 'report.json', result)
    require(result['pass'], 'incomplete matrix or source changed')
    print('PASS', len(releases), 'releases', len(result['checks']), 'checks', out / 'report.json')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for path in ('out', 'java', 'java25', 'references'):
        parser.add_argument('--' + path, type=Path, required=True)
    for path in ('host', 'world', 'classes', 'demo'):
        parser.add_argument('--' + path, type=Path)
    parser.add_argument('--deps-cp', type=Path, default=ROOT / 'tools/codegen/deps-cp.txt')
    parser.add_argument('--tables', type=Path, help='reuse existing nativeNNN-tables folders under this root')
    parser.add_argument('--replay', type=Path, help='verify a previous run folder without starting any host')
    parser.add_argument('--minimum', type=int, choices=tuple(p for p in TABLES if p < 774), default=min(TABLES))
    parser.add_argument('--full', action='store_true', help='include individual worlds and simultaneous sessions')
    run(parser.parse_args())
