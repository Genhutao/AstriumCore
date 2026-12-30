#!/usr/bin/env python3
"""Verify translated placement, break, hotbar and restart evidence offline."""

import json
from pathlib import Path
import re
import zipfile

from release_chunks import require
from release_chest_storage import verify_region
from release_containers import ChestGame, ChestSetup, ROUNDS as CHEST_ROUNDS
from release_gameplay import Game, ROUNDS, alternate_profiles
from release_packets import profile_for
from release_wire import replay
from probe_release_status import BACKEND_VERSION, BACKEND_PROTOCOL
from replay_release_play import binding, parser, read
from run_play393_dual import sha256_file, tree_snapshot, write_json


def verify_trace(folder, key, row, profile, game, log):
    trace = folder / f'{key}.bin.gz'
    player = folder / f'{key}.dat'
    require(read(folder / f'{key}.json') == row and row['trace'] == trace.name and
            sha256_file(trace) == row['trace_sha256'] and
            sha256_file(player) == row['playerdata_sha256'], f'{key}: changed evidence')
    evidence = replay(trace, profile, row, game=game)
    for field, value in json.loads(json.dumps(evidence)).items():
        require(row[field] == value, f'{key}: {game.__class__.__name__} replay differs at {field}')
    fresh = game.backend(log, row, player)
    require(fresh == row['backend'], f'{key}: changed backend session')
    return evidence, fresh


def validate(root, report, profiles, native):
    rounds = report['rounds']
    containers = report.get('containers', False)
    actions = CHEST_ROUNDS if containers else ROUNDS
    middle = alternate_profiles(profiles) if report.get('cross_release') else profiles
    require([p['action'] for p in rounds] == list(actions), 'missing or reordered gameplay round')
    require(all(p['graceful_shutdown'] for p in rounds), 'host was not shut down cleanly')
    require(len({p['pid'] for p in rounds}) == len(rounds), 'missing host restart evidence')
    require(len(report['processes']) == 4, 'expected three backend lifetimes and one proxy')
    samples = []
    for i, profile in enumerate(profiles):
        samples.append({'release': profile.release, 'protocol': profile.protocol,
                        actions[1] + '_release': middle[i].release,
                        actions[1] + '_protocol': middle[i].protocol,
                        'username': f'G{profile.protocol}_{i:02}' + report['nonce'],
                        'block': [], 'hotbar': [], 'saved': [], 'connections': []})
    hashes = set()
    previous = None
    for part, process in zip(rounds, report['processes'][:3], strict=True):
        action = part['action']
        folder = root / action
        require(process['label'] == 'Astrium/' + action and process['pid'] == part['pid'] and
                process['exit_code'] == 0, 'wrong backend lifetime or exit status')
        require(part == read(folder / 'round.json'), 'round metadata changed')
        require(previous is None or previous == part['region_before'],
                'world changed between controlled backend lifetimes')
        require((part['region_before'] == part['region_after']) == (action == 'check'),
                'unexpected on-disk change in the gameplay region')
        previous = part['region_after']
        log_path = folder / 'host.log'
        require(sha256_file(log_path) == part['host_log_sha256'], 'host log changed')
        log = log_path.read_text(encoding='utf-8', errors='replace')
        rows = sorted(part['sessions'], key=lambda r: r['index'])
        require(len(rows) == len(profiles), f'missing {action} sessions')
        seen = set()
        if action == 'deposit':
            fixture = part['fixture']
            require(fixture['pass'] and fixture['wire_pass'] and fixture['port'] == report['backend_port']
                    and fixture['username'] == 'Setup' + report['nonce'] and
                    fixture['protocol'] == native.protocol, 'invalid chest provisioning session')
            _, owner = verify_trace(folder, 'fixture', fixture, native, ChestSetup(native, len(profiles)), log)
            seen.add(owner['connection'])
        legs = middle if action == actions[1] else profiles
        for i, (row, profile, sample) in enumerate(zip(rows, legs, samples, strict=True)):
            label = profile.release
            require(row['release'] == label and row['protocol'] == profile.protocol and
                    row['enums'] == profile.enums and row['index'] == i and
                    row['username'] == sample['username'] and row['action'] == action,
                    f'{label}: {action} identity mismatch')
            require(row['wire_pass'] and row['pass'] and row['port'] == report['frontend_port'],
                    f'{label}: live {action} session did not pass')
            require(row['status']['advertised_protocol'] == profile.protocol and
                    row['status']['ping_sent'] == row['status']['pong_received'] and
                    re.fullmatch('[0-9a-f]{16}', row['status']['ping_sent']), 'incorrect status')
            require(row['trace_sha256'] not in hashes, 'reused transcript')
            hashes.add(row['trace_sha256'])
            game = (ChestGame(profile, i, action, len(profiles), reject_stale=report.get('reject_stale'))
                    if containers
                    else Game(profile, i, action))
            evidence, fresh = verify_trace(folder, label, row, profile, game, log)
            require(fresh['connection'] not in seen, f'{label}: reused backend session')
            require(row['uuid'] == sample.get('uuid', row['uuid']), 'new UUID after reconnect')
            seen.add(fresh['connection'])
            sample.update(target=list(game.target), uuid=row['uuid'])
            if containers:
                sample['chest_slot'] = game.slot
                sample.setdefault('top', []).append(evidence['top_before'][game.slot])
                sample.setdefault('clicks', []).append(fresh['chest_clicks'])
                sample.setdefault('rejected', []).append(int(fresh.get('stale_rejected', False)))
            sample['connections'].append(fresh['connection'])
            sample['block'].append(evidence['block_before'])
            sample['hotbar'].append(evidence['hotbar_before'])
            sample['saved'].append(fresh['saved_stone'])
    current = tree_snapshot(root / 'server/world/region')
    require(all(current[key] == previous[key] for key in ('file_count', 'total_bytes', 'sha256_manifest')),
            'final region snapshot changed')
    require(len({(tuple(s['target']), s.get('chest_slot')) for s in samples}) == len(samples) ==
            len({s['uuid'] for s in samples}), 'overlapping test players or block positions')
    for sample in samples:
        require(sample['saved'][:2] == sample['hotbar'][1:], 'restored inventory differs')
    return samples


def archive_run(root, report, result, destination):
    """Export only local replay inputs, without the reference JARs or source world."""
    paths = ['report.json', 'reference-verification.json', 'release-mapping.json', 'proxy.log',
             'server/native/mcchajian_host.exe', 'server/native/mcchajian_bridge.dll']
    for directory in ('server/rt', 'server/demo', 'server/world/region'):
        paths.extend(p.relative_to(root).as_posix() for p in sorted((root / directory).rglob('*'))
                     if p.is_file())
    for part in report['rounds']:
        folder = part['action']
        paths += [f'{folder}/round.json', f'{folder}/host.log']
        if report.get('containers'):
            paths.append(f'{folder}/r.0.0.mca')
            if (root / folder / 'storage.json').is_file():
                paths.append(f'{folder}/storage.json')
        names = [r['release'] for r in part['sessions']]
        if 'fixture' in part:
            names.append('fixture')
        paths.extend(f'{folder}/{name}{ext}' for name in names for ext in ('.json', '.bin.gz', '.dat'))
    require(len(set(paths)) == len(paths), 'duplicate replay inputs')
    for name in paths:
        path = root / name
        require(path.resolve(strict=True).is_relative_to(root) and path.is_file(),
                f'replay input outside this run: {name}')
    target = destination.resolve()
    require(not (target.is_relative_to(root / 'server') or target.is_relative_to(root / 'proxy')),
            'archive must be outside the staged services')
    target.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(target, 'x', compression=zipfile.ZIP_DEFLATED, compresslevel=4) as out:
        for name in paths:
            out.write(root / name, name)
        out.writestr('replay.json', json.dumps(result, ensure_ascii=False, indent=2) + '\n')
    with zipfile.ZipFile(target) as saved:
        require(saved.testzip() is None, 'archive integrity check failed')
    return {'file': target.name, 'size': target.stat().st_size, 'members': len(paths) + 1,
            'sha256': sha256_file(target)}


def run(args):
    require(not args.native_views, 'this test only verifies translated gameplay')
    root, report, profiles, tables = binding(args, 'astrium.release-gameplay.v1')
    if args.cross_release:
        require(report.get('cross_release'), 'missing cross-protocol reconnect test')
    if args.containers:
        require(report.get('containers'), 'missing chest transactions')
    if args.reject_stale:
        require(report.get('containers') and report.get('reject_stale'), 'missing stale click tests')
    rows = validate(root, report, profiles, profile_for(BACKEND_VERSION, BACKEND_PROTOCOL, tables))
    containers = report.get('containers', False)
    partner = 'withdraw_protocol' if containers else 'break_protocol'
    result = {'pass': True, 'scope': 'offline replay of recorded creative sessions and saved NBT',
              'releases': len(rows), 'protocols': len({p.protocol for p in profiles}),
              'sessions': len(ROUNDS) * len(rows), 'restarts': len(ROUNDS) - 1,
              'protocol_changes': sum(r['protocol'] != r[partner] for r in rows) * 2,
              'samples': rows}
    if containers:
        storage = []
        for part in report['rounds']:
            directory = root / part['action']
            saved = verify_region(root / 'server/world/region', directory, part, len(profiles))
            if (directory / 'storage.json').is_file():
                require(read(directory / 'storage.json') == saved, 'changed storage observation')
            storage.append(saved)
        result.update(deposits=len(rows), withdrawals=len(rows), chest_checks=len(rows),
                      storage=storage,
                      committed_clicks=sum(sum(r['clicks']) for r in rows),
                      rejected_stale=sum(sum(r['rejected']) for r in rows),
                      setup_sessions=1, inventory_writes=len(rows))
        if args.reject_stale:
            require(result['rejected_stale'] > 0, 'no protocol in this set can submit a stale state')
    else:
        result.update(placements=len(rows), breaks=len(rows), inventory_writes=len(rows) * 2)
    if args.output:
        write_json(args.output, result)
    if args.archive:
        print(json.dumps(archive_run(root, report, result, args.archive)))
    print(json.dumps({k: v for k, v in result.items() if k not in ('samples', 'storage')}))


if __name__ == '__main__':
    ap = parser(__doc__)
    ap.add_argument('--cross-release', action='store_true', help='require cross-protocol reconnects')
    ap.add_argument('--containers', action='store_true', help='require chest transactions')
    ap.add_argument('--reject-stale', action='store_true', help='require rejected stale clicks')
    ap.add_argument('--archive', type=Path, help='new ZIP with staged binaries, classes and replay evidence')
    run(ap.parse_args())
