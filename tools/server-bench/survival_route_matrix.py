"""Offline audit of independent survival runs on one build for 1.17 through 26.4."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import re
import uuid

from survival_route_compat import Adapter, RELEASE_PROTOCOL, check_trace
from survival_route_probe import PLAYER, SEED, SPAWN, check, result
from survival_stronghold import record_hash, runtime_key, verify_attempt
from verify_native773 import BUILD_STOCK


RELEASES = {r: p for r, p in RELEASE_PROTOCOL.items() if 755 <= p <= 778}


def read_json(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def checked_stock(directory, release, wire, *, require_movement=True):
    """Only count an independent run through its own release's stock decoder."""
    report = read_json(directory / 'readback.json')
    check(report['trace'] == wire['trace_sha256'] and
          report['recorded_as'] == report['read_as'] == wire['release'] == release and
          report['protocol'] == wire['protocol'] == RELEASES[release],
          'readback from a different capture or release', release)
    check(report.get('verified_packet_table') is True and report.get('verified_dimensions') is True,
          'repeat --readback with --tables to verify packet IDs and dimensions', release)
    values = report['official']
    log = (directory / f'{release}.log').read_bytes()
    check(values['jar_sha1'] == BUILD_STOCK[release][1] and
          values['log_sha256'] == hashlib.sha256(log).hexdigest(), 'stock log or JAR mismatch', release)
    matches = re.findall(r'^PASS stock ' + re.escape(release) + r' ((?:[a-z]+=\d+ ?)+)$',
                         log.decode('utf-8', errors='replace').replace('\r\n', '\n'), re.M)
    check(len(matches) == 1, 'expected one successful stock decode', release)
    raw = {key: int(n) for key, n in (field.split('=') for field in matches[0].split())}
    check(raw == {k: v for k, v in values.items() if k not in ('jar_sha1', 'log_sha256', 'driver_sha256')},
          'stock result disagrees with decoder log', release)
    moves = sum(wire['outbound'].get(k, 0) for k in ('MOVE_PLAYER_POS', 'MOVE_PLAYER_POS_ROT'))
    terrain = wire['terrain']
    check(raw['joins'] == raw['sessions'] == raw['full'] == 1 and raw['known'] == 0 and
          raw['movements'] == moves and (not require_movement or moves > 0)
          and raw['inventories'] > 0 and raw['recipes'] > 0 and
          raw['chunks'] == len(terrain) and raw['sections'] == 16 * len(terrain) + 8 * terrain.count('O'),
          'incomplete stock decode', release)
    return values


def checked_row(run, readback, release, tables):
    data = read_json(run / 'results.json')
    wire = data['wire']
    attempt = data['attempt']
    run_id = attempt['id']
    check(attempt == dict(id=uuid.UUID(run_id).hex, origin='fresh', leg=1, previous=None)
          and data['seed'] == SEED and tuple(data['spawn']) == SPAWN and data['account'] == PLAYER
          and data['permission_level'] == 0 and data['difficulty'] == 2 and data['health'] > 0
          and [world for world, _ in data['travel']] == ['minecraft:the_nether', 'minecraft:overworld'],
          'expected one fresh trip in Normal survival', release)
    journal = run.parent / f'survival-attempt-{run_id}.jsonl'
    events = [json.loads(line) for line in journal.read_text(encoding='utf8').splitlines()]
    check([e['event'] for e in events] == ['start', 'begin', 'saved', 'complete'] and
          events[2]['directory'] == run.name and events[2]['digest'] == record_hash(data)
          and verify_attempt(journal) == 0, 'run disagrees with attempt log', release)
    protocol = RELEASES[release]
    check(wire['release'] == release and wire['protocol'] == protocol and
          wire.get('structure_protocol') == (protocol if protocol < 767 else None),
          'incorrect protocol or structure setting', release)
    stock = checked_stock(readback, release, wire)
    check_trace(run, wire, profile=Adapter(tables, protocol, release=release).profile,
                expected_frames=stock['frames'])
    check(data['damage']['FLINT_AND_STEEL'] == 1 and data['damage']['WOODEN_PICKAXE'] == 12
          and data['damage']['STONE_PICKAXE'] > 0 and data['mined']['iron_ore'] >= 1,
          'missing survival tool wear', release)
    return dict(release=release, protocol=protocol, run=run_id, runtime=runtime_key(data),
                trace=wire['trace_sha256'], result=record_hash(data), world=record_hash(read_json(run / 'sha256.json')),
                input_first=data['input_first'], materials=data['items'].get('QUARTZ', 0) > 0,
                gravel=data['mined']['gravel'], seconds=data['elapsed_seconds'], stock=stock)


def summarize(rows):
    check(len(rows) == len(RELEASES) and {row['release']: row['protocol'] for row in rows} == RELEASES,
          'incomplete release set')
    runtimes = {row['runtime'] for row in rows}
    check(len(runtimes) == 1 and None not in runtimes, 'missing or mixed runtime hashes')
    for key in ('run', 'trace', 'world'):
        check(len({row[key] for row in rows}) == len(rows), 'reused survival evidence', key)
    totals = {key: sum(row['stock'][key] for row in rows)
              for key in ('sessions', 'frames', 'chunks', 'movements')}
    return dict(runtime=runtimes.pop(), releases=len(rows), protocols=len(set(RELEASES.values())),
                materials=sum(row['materials'] for row in rows), totals=totals, rows=rows)


def audit(manifest: Path, tables: Path, out: Path):
    """Manifest rows are [release, run folder, stock readback folder]."""
    records = read_json(manifest)
    check(isinstance(records, list) and len(records) == len(RELEASES) and
          all(isinstance(r, list) and len(r) == 3 and all(isinstance(v, str) and v for v in r) for r in records)
          and {r[0] for r in records} == set(RELEASES), 'supply one run and readback per release', len(RELEASES))
    rows = [checked_row((manifest.parent / run).resolve(), (manifest.parent / replay).resolve(), release, tables)
            for release, run, replay in records]
    report = summarize(rows)
    out.mkdir(parents=True, exist_ok=True)
    with (out / 'survival-matrix.json').open('x', encoding='utf-8') as stream:
        json.dump(report, stream, indent=2)
        stream.write('\n')
    result(f"{report['releases']} fresh worlds on {report['protocols']} protocols, "
           f"{report['totals']['frames']} stock-decoded frames, runtime {report['runtime']}")
