#!/usr/bin/env python3
"""Replay every legacy creative action, transport frame and persisted file, optionally with the stock codecs."""
import argparse
from collections import Counter
import gzip
import hashlib
import json
from pathlib import Path
import re
import shutil
import tempfile

from preview_transport import archive_evidence, paths, verify as verify_transport
from release_chunks import require
from release_wire import ReplayWire
from run_legacy_build import (CASES, CREATOR, PICK, RELEASES, VERSIONS, accepted_store, checked_layouts,
                              execute, saved_items)
from run_play393_dual import sha256_file, write_json
from verify_legacy_preview import ADAPTER, BUILD_STOCK as STOCK, verify as verify_stock
from viaproxy import check_java


def normalize(item):
    return json.loads(json.dumps(item))


def verify_case(folder, metadata, row, layout, heartbeat):
    protocol = row['protocol']
    case = metadata['case']
    trace = folder / (case + '.bin.gz')
    require(sha256_file(trace) == metadata['transcript_sha256'], 'changed recorded game packets')
    transport = verify_transport(folder, case, row['compression_threshold'])
    require(transport == metadata['transport'], 'changed TCP transport')
    with gzip.open(trace, 'rb') as stream:
        actual = execute(ReplayWire(stream), row['port'], {tuple(p) for p in row['stored']}, protocol,
                         metadata['timestamp'], layout, case, row['index'], row['final'], heartbeat,
                         row.get('inventory', False), row.get('pick', False))
        require(not stream.read(1), 'additional data after game session')
    actual.update(transcript_sha256=sha256_file(trace), transport=transport)
    require(normalize(actual) == metadata, f'unexpected decoded actions at {folder}/{case}')
    require(len(actual['chunks']) == 9 and actual['join']['game_mode'] == 1, 'incomplete creative login')
    return [trace, *paths(folder, case)]


def stock_check(directory, adapter, label, root, row, java, references, deadline, *, shared=False):
    """A cache hit requires the same input report, verified JAR, adapter, driver and stock log."""
    driver = Path(__file__).with_name('verify_legacy_preview.py')
    version = RELEASES[label]
    identity = {'adapter': sha256_file(adapter), 'driver': sha256_file(driver),
                'input': sha256_file(root / 'result.json'), 'expected_jar': list(STOCK[label])}
    if shared:
        identity['shared'] = True
        if any(event.get('chest') or event.get('compat') for event in row['events']):
            identity['windows'] = [sha256_file(driver.with_name(name))
                                   for name in ('legacy_chest.py', 'compat_chest.py')]
    key = hashlib.sha256(json.dumps(identity, sort_keys=True).encode()).hexdigest()
    cache = directory / label / key
    result = cache / 'checked.json'
    if not result.exists():
        cache.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=cache.parent) as scratch:
            output = Path(scratch)
            try:
                record = verify_stock(java, root, version, row, label, references, output, adapter,
                                      timeout=deadline, building=True, shared=shared)
            except (ValueError, TimeoutError) as error:
                log = output / label / 'stock.log'
                if not log.is_file():
                    raise
                saved = cache.parent / 'last-failure.log'
                shutil.copyfile(log, saved)
                raise ValueError(f'{label} stock replay failed, see {saved}') from error
            cache.mkdir()
            shutil.copyfile(output / label / 'stock.log', cache / 'stock.log')
            write_json(result, {'identity': identity, 'record': record})
    check = json.loads(result.read_text('utf8'))
    record = check['record']
    log = cache / 'stock.log'
    lines = log.read_text('utf8', errors='replace').splitlines()
    stamped_counts = {k: int(v) for k, v in re.findall(r'(\w+)=(\d+)', record['stock_summary'])}
    if shared:
        from compat_chest import stock_counts
        stamped_counts.update(stock_counts(version, row['events'], lines))
    require(check['identity'] == identity and record['protocol'] == version and record['version'] == label and
            record['server_sha1'] == STOCK[label][1] and record['input_sha256'] == identity['input'] and
            record['stock_summary'].startswith(f'PASS stock {version} ') and record['counts'] == stamped_counts and
            sha256_file(log) == record['stock_log_sha256'] and record['stock_summary'] in lines,
            f'{label} invalid stock receipt')
    return record, log


def replay(args):
    source = args.run.resolve(strict=True)
    summary = source / 'summary.json'
    summary_bytes = summary.read_bytes()
    report = json.loads(summary_bytes)
    require(report['schema'] == 'astrium.legacy-build.v1', 'wrong build report')
    plan, completed = report['versions'], report['completed']
    require(plan and len(set(plan)) == len(plan) and set(plan) <= RELEASES.keys(), 'invalid release plan')
    require(completed and [e['version'] for e in completed] == plan[:len(completed)], 'not a completed prefix')
    final_observed = len(plan) == len(completed)
    complete = bool(report['passed'] and report['source_unchanged'] and final_observed)
    require(complete or args.completed, 'incomplete run, use --completed only for a progress check')
    both = set(plan) == set(RELEASES) and report['heartbeat'] and complete
    require(not args.full or both, 'full verification requires all releases and live heartbeats')
    require(not args.archive or complete, 'archive requires a complete run')
    inventory = report.get('inventory', False)
    require(not args.inventory or inventory, 'the run did not exercise main inventory and offhand')
    pick = report.get('pick', False)
    require((not args.pick or pick) and (not pick or inventory), 'missing block pick or inventory tests')
    pick_labels = {label for label, p in RELEASES.items() if p in PICK}
    pick_all = pick and pick_labels.issubset(plan) and report['heartbeat'] and complete
    require(not args.all_picks or pick_all, 'missing one or more pick-capable releases or live heartbeats')
    layouts = checked_layouts(report['layouts'])
    target = args.out.resolve()
    target.mkdir(parents=True)
    files = [summary]
    stock = {}
    if args.java:
        require(report['heartbeat'], 'stock checks require the full heartbeat path')
        java, java_version = check_java(args.java)
        java25 = version25 = None
        adapter = target / ADAPTER.name
        shutil.copyfile(ADAPTER, adapter)
        adapter_hash = sha256_file(adapter)
        cache = args.stock_cache.resolve() if args.stock_cache else target / 'codecs'
    totals = Counter()
    captures, session_ids, creators, protocols = set(), set(), set(), []
    fingerprint = initial = previous = None
    for index, entry in enumerate(completed):
        label = entry['version']
        protocol = RELEASES[label]
        root, folder = source / label, source / label / str(protocol)
        path = root / 'result.json'
        require(sha256_file(path) == entry['sha256'], 'changed version report')
        row = json.loads(path.read_text('utf8'))
        final = index == len(plan) - 1
        require(row['index'] == index and row['release'] == label and row['protocol'] == protocol == entry['protocol']
                and row['status_version'] == VERSIONS[protocol] and row['final'] == final and row['source_unchanged']
                and row['copy_unchanged'] and row['process']['exit_code'] == 0 and row['process']['stopped']
                and row.get('inventory', False) == inventory
                and row.get('pick', False) == (pick and protocol in PICK)
                and row['host_args'][2:4] == ['--bind-ip', '127.0.0.1']
                and row['host_args'][-2:] == ['--legacy-preview-build', row['build_dir']],
                f'{label}: invalid launch, shutdown or source mutation')
        before, online, after = (folder / name for name in ('before.dat', 'online.dat', 'after.dat'))
        fingerprint = accepted_store(before, saved_items(index - 1, inventory), fingerprint)
        require(row['fingerprint'] == fingerprint, 'wrong saved terrain binding')
        if index == 0:
            initial = before.read_bytes()
        else:
            require(previous == before.read_bytes(), 'the next host did not load the previous data')
        accepted_store(after, None if final else saved_items(index, inventory), fingerprint)
        previous = after.read_bytes()
        require(online.read_bytes() == previous, 'shutdown changed an acknowledged store')
        require(tuple(item['case'] for item in row['events']) == CASES, 'wrong session order')
        files.extend((path, before, online, after, folder / 'host.log'))
        for item in row['events']:
            files.extend(verify_case(folder, item, row, layouts[protocol], report['heartbeat']))
            require(item['transcript_sha256'] not in captures, 'reused login capture')
            captures.add(item['transcript_sha256'])
            if item['session_id']:
                require(item['session_id'] not in session_ids, 'reused session identifier')
                session_ids.add(item['session_id'])
            if item['name'] == CREATOR:
                creators.add(item['uuid'])
            for decision in item['decisions']:
                key = 'placements' if decision['place'] else 'breaks' if decision['accepted'] else 'protected'
                totals[key] += 1
            totals['menus_changed'] += item['menus'] - 1
            if inventory:
                actions = Counter(change[0] for change in item['inventory'])
                totals['slot_writes'] += actions['write']
                totals['swaps'] += actions['swap']
                totals['slot_rejections'] += actions['rejected']
                totals['drop_rejections'] += actions['drop_rejected']
                totals['offhand_placements'] += sum(d.get('offhand', False) and d['accepted'] for d in item['decisions'])
                for change in item['inventory']:
                    if change[0] == 'pick':
                        totals['pick_' + change[1]] += 1
            totals['logins'] += 1
            totals['heartbeats'] += len(item['keepalives'])
            totals['chunks'] += len(item['chunks'])
            totals['lights'] += item['light_updates'] if protocol < 757 else 0
            for direction in ('clientbound', 'serverbound'):
                totals['frames'] += item['transport'][direction]['frames']
                totals['compressed_frames'] += item['transport'][direction]['compressed_frames']
        if args.java:
            if protocol >= 775 and java25 is None:
                java25, version25 = check_java(args.java25) if args.java25 else (java, java_version)
            require(sha256_file(adapter) == adapter_hash, 'stock adapter changed')
            record, log = stock_check(cache, adapter, label, root, row,
                                      java25 if protocol >= 775 else java, args.references, args.jvm_timeout)
            stock[label] = record
            if args.stock_cache:
                copied = target / (label + '.stock.log')
                shutil.copyfile(log, copied)
        protocols.append(protocol)
    count = len(completed)
    menus = count + int(final_observed)
    if inventory:
        picks = sum(p in PICK for p in protocols) if pick else 0
        for action in ('main_to_hotbar', 'reselect', 'new_stack', 'metadata_denied', 'nonmaterial_denied', 'reach_denied'):
            require(totals['pick_' + action] == picks, 'missing or redundant pick action ' + action)
        require(totals['offhand_placements'] == totals['swaps'] == totals['slot_rejections'] ==
                totals['drop_rejections'] == count and totals['slot_writes'] == menus * 4 + 5 * picks,
                'incomplete inventory exercise')
        menus = 7 * count + 4 * int(final_observed) + 11 * picks
    require(totals['logins'] == 3 * count and totals['chunks'] == 27 * count and len(creators) == 1
            and totals['placements'] == 2 * count and totals['breaks'] == 2 * count - int(not final_observed)
            and totals['menus_changed'] == menus and totals['protected'] == count,
            'incomplete creation, protection, removal or inventory checks')
    if complete:
        require(previous == initial and report['fingerprint'] == fingerprint, 'final reset or identity mismatch')
    if report['heartbeat']:
        require(totals['heartbeats'] >= count, 'missing heartbeat observations')
    verdict = {'passed': True, 'complete': complete, 'all_labels': both, 'releases': count, 'protocols': len(set(protocols)),
               'cross_protocol_restarts': sum(a != b for a, b in zip(protocols, protocols[1:])),
               'summary_sha256': hashlib.sha256(summary_bytes).hexdigest(), 'counts': dict(totals),
               'fingerprint': fingerprint}
    if pick:
        verdict.update(all_pick_labels=pick_all, pick_protocols=len(set(protocols) & PICK.keys()))
    if args.java:
        for key in ('logins', 'frames', 'chunks', 'lights', 'heartbeats'):
            require(sum(item['counts'][key] for item in stock.values()) == totals[key],
                    f'stock totals differ at {key}')
        verdict.update(adapter_sha256=adapter_hash, java=java_version, java25=version25, stock=stock)
    if args.archive:
        verdict['archive_sha256'] = archive_evidence(source, files, target / 'evidence.zip')
    write_json(target / 'replay.json', verdict)
    print(json.dumps({k: v for k, v in verdict.items() if k != 'stock'}))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--run', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--full', action='store_true')
    parser.add_argument('--inventory', action='store_true', help='require main inventory and offhand coverage')
    parser.add_argument('--pick', action='store_true', help='require block pick coverage on supported versions')
    parser.add_argument('--all-picks', action='store_true', help='require all releases with Pick Item From Block')
    parser.add_argument('--completed', action='store_true', help='only verify the currently completed prefix')
    parser.add_argument('--archive', action='store_true')
    parser.add_argument('--java', type=Path)
    parser.add_argument('--java25', type=Path)
    parser.add_argument('--references', type=Path)
    parser.add_argument('--stock-cache', type=Path)
    parser.add_argument('--jvm-timeout', type=int, default=300)
    args = parser.parse_args()
    if bool(args.java) != bool(args.references) or ((args.stock_cache or args.java25) and not args.java):
        parser.error('stock verification requires both --java and --references')
    if args.jvm_timeout < 1:
        parser.error('--jvm-timeout must be positive')
    replay(args)


if __name__ == '__main__':
    main()
