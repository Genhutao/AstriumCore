#!/usr/bin/env python3
"""Independently replay the 26.3/26.4 TCP recordings, saved edits and stock natural-world comparison."""
import argparse
from collections import Counter
import json
from pathlib import Path
import re
import shutil
import struct
import tempfile

import preview_equipment
import preview_chest
from generate_modern777 import ARTIFACTS, SOURCES, stock_runner
from preview_transport import archive_evidence
from release_chunks import require
from release_containers import read_open
from run_modern_projection import CASES, FULL_NBT, MAX_WINDOW, WRONG_VERSION
from run_play393_dual import sha256_file, write_json
from run_preview_build import ACTIONS, MENU, RESPONSES, ROUNDS, check_stores, read_response
from run_preview_navigation import snapshot
from run_preview_presence import EQUIPMENT, GESTURE
from test_native_778_roam import BATCH_FINISH, CHUNK, FORGET, KEEPALIVE, KEEPALIVE_REPLY
from verify_preview_build import expected_traffic, verify_hands
from verify_preview_presence import frames, replay_session
from viaproxy import Payload


def replay(root, report, name, case, protocol, files, stats, sources):
    row = report['sessions'][case]
    creative = name != 'survey'
    chest = name in preview_chest.CASES
    matched = case not in FULL_NBT.get(name, ())
    require(row['protocol'] == protocol and row['listed'] and row['matching_core'] == matched and
            row['duplicate'] == (case == '01-ScoutNorth'), f'bad session {case}')
    sent, received, held, swings = [], [], [], []
    clicks, opens, contents, closes = [], [], [], []
    observed = Counter()
    echoed, requests = [], []
    for kind, body, raw in frames(root / (case + '.sent.gz')):
        stats['frames'] += 1
        if kind == KEEPALIVE_REPLY:
            echoed.append(struct.unpack('>q', body)[0])
        elif kind == preview_chest.CLICK:
            clicks.append(body)
        elif kind == preview_chest.CLOSE:
            closes.append(body)
        elif kind in ACTIONS:
            sent.append(raw.hex())

    def visit(kind, body, raw, inside):
        if kind == KEEPALIVE:
            requests.append(struct.unpack('>q', body)[0])
        if kind == BATCH_FINISH:
            stats['batches'] += 1
        if kind == FORGET:
            stats['unloads'] += 1
        if kind == CHUNK:
            x, z = struct.unpack_from('>ii', body)
            observed[f'chunk.{x}.{z}.bin'] += 1
        if kind in (GESTURE, EQUIPMENT):
            require(creative and not inside, 'hand event outside active creative PLAY')
            data = Payload(body)
            data.varint()  # replay_session also checks the live entity identity
            if kind == EQUIPMENT:
                held.append(preview_equipment.equipment(data, protocol, [None, None])[0])
            else:
                swings.append(preview_equipment.gesture(data, protocol))
        if kind == preview_chest.OPEN:
            require(chest and not inside, 'unexpected open screen')
            opens.append(read_open(Payload(body), protocol))
        elif kind == MENU and body[:1] != b'\0':
            require(chest and opens and not inside, 'unopened shared menu')
            contents.append(preview_chest.menu(body, protocol))
        elif kind in RESPONSES:
            require(creative and not inside, 'build response outside active creative PLAY')
            received.append(read_response(kind, body, protocol))

    chunks = report['chunks_777' if protocol == 777 else 'chunks']
    peers = [entry for entry in report['peer_frames'] if entry['session'] == case]
    traces, deliveries = replay_session(root, int(report['host_args'][1]), case, row, peers, chunks,
                                         game_mode=1 if creative else 3, visit=visit,
                                         protocol=protocol, matching_core=matched)
    require(requests == echoed == row['keepalives'] and (creative or row['duplicate'] or requests),
            'wrong or missing heartbeat acknowledgement')
    if chest:
        require(opens == [1] and closes == ([] if name == 'deposit' and case == preview_chest.B else [b'\1']),
                'wrong shared menu lifecycle')
        expected = [(1, i, cells) for i, cells in enumerate(preview_chest.MENUS[name][case], 1)]
        require(clicks == preview_chest.clicks(name, case, protocol) and contents == expected,
                f'wrong shared menus or transactions at {name}/{case}')
        require((sent, received) == (row['actions'], row['responses']) and not swings,
                'unexpected non-container writes during storage')
        stats.update(chest_opens=1, chest_clicks=len(clicks), chest_contents=len(contents))
    elif creative:
        require(not any(swings), 'expected main hand swing')
        verify_hands(name, case, held, len(swings))
        require((sent, received) == expected_traffic(name, case) == (row['actions'], row['responses']),
                f'build actions or authoritative replies differ at {name}/{case}')
    else:
        require(not sent and not received and (row['duplicate'] or set(observed) == MAX_WINDOW),
                'incomplete spectator coverage')
    files.extend(traces)
    stats.update(frames=sum(1 for _ in frames(traces[1])), joins=int(not row['duplicate']), sessions=1,
                 chunks=deliveries, hands=len(held), swings=len(swings), heartbeats=len(requests))
    sources.extend([str(creative).lower(), *traces])
    return observed


def stock(java, references, source, output, protocol, traces, stats):
    root = source / 'survey'
    directory = root / ('frames-777' if protocol == 777 else 'frames')
    with tempfile.TemporaryDirectory(dir=output) as scratch:
        work = Path(scratch)
        command = stock_runner(java, references, work, protocol)
        for script, target in (('modern778_natural_mojang', 'Modern778NaturalMojang'),
                               ('modern_projection_frames', 'ModernProjectionFrames')):
            shutil.copyfile(SOURCES / (script + '.java'), work / (target + '.java'))
        checks = {}
        for side in ('server', 'client'):
            output_log = output / f'{protocol}-{side}.log'
            lines = command('ModernProjectionFrames', protocol, root / 'world', directory, *traces,
                            use_client=side == 'client')
            output_log.write_bytes(b'\n'.join(lines) + b'\n')
            result = [s.decode('ascii') for s in lines if s.startswith(b'PASS ')]
            require(len(result) == 2 and result[0].startswith(f'PASS live protocol={protocol} ') and
                    result[1].startswith(f'PASS terrain protocol={protocol} '), f'missing stock proof in {output_log}')
            live, terrain = [{key: int(n) for key, n in re.findall(r'(\w+)=(\d+)', line)} for line in result]
            require(all(live[k] == stats[k] for k in ('frames', 'chunks', 'joins')) and live['players'] > 0,
                    f'stock frame counts differ at {protocol}/{side}')
            biome_key = 'sampled_quart_biomes' if protocol == 777 else 'per_block_biomes'
            require(terrain['frames'] == 225 and terrain['sections'] == 225 * 24 and
                    terrain['block_states'] == 225 * 24 * 4096 and
                    terrain[biome_key] == 225 * 24 * (64 if protocol == 777 else 4096) and
                    terrain['height_values'] == 225 * 3 * 256 and terrain['light_values'] == 225 * 52 * 4096,
                    'insufficient stock terrain comparison')
            checks[side] = {'live': live, 'terrain': terrain, 'log_sha256': sha256_file(output_log)}
            print('PASS stock', side, protocol, live['frames'], 'frames,', terrain['block_states'], 'blocks', flush=True)
        require(checks['server']['terrain'] == checks['client']['terrain'], 'stock terrain receipts differ')
        return checks


def run(args):
    source, output = args.run.resolve(strict=True), args.out.resolve()
    manifest = source / 'result.json'
    report = json.loads(manifest.read_text('utf8'))
    chest = report.get('chest', False)
    cases = CASES | (preview_chest.CASES if chest else {})
    require(not getattr(args, 'chest', False) or chest, 'missing shared chest rounds')
    require(report['schema'] == 'astrium.modern-projection.v1' and report['passed'] and
            report['source_unchanged'] and report['sample'] == [2, 2, 2] and report['source_data_version'] == 5136 and
            tuple(report['rounds']) == tuple(cases), 'invalid projected-world report')
    require(check_stores(source, ROUNDS) == report['terrain_fingerprint'], 'persisted terrain or build entries differ')
    if chest:
        preview_chest.check_persistence(source, report['rounds'], report['terrain_fingerprint'])
    output.mkdir(parents=True)
    files = [manifest]
    sessions, profiles = set(), {}
    stats = {777: Counter(), 778: Counter()}
    traces = {777: [], 778: []}
    for name, expected in cases.items():
        row = report['rounds'][name]
        root = source / name
        args_used = row['host_args']
        require(row['process']['stopped'] and row['process']['exit_code'] == 0 and
                row['copy_unchanged'] and row['projection_unchanged'] and
                args_used[2:4] == ['--bind-ip', '127.0.0.1'] and '--modern-preview-26-3' in args_used and
                ('--modern-preview-build' in args_used) == (name != 'survey') and
                row['counts'][0] == row['counts'][-1] == 0 and max(row['counts']) == 2 and
                set(row['sessions']) == set(expected), f'invalid room {name}')
        files.append(root / 'host.log')
        if name == 'survey':
            require(row['version_refusal'] == WRONG_VERSION, 'missing wrong-protocol refusal')
            if args.java:
                require(snapshot(root / 'world') == row['world_before'] and
                        snapshot(root / 'registry-777') == ARTIFACTS, 'changed stock inputs')
        else:
            files.extend(root / p for p in ('before.dat', 'online.dat', 'after.dat'))
        loaded = {777: Counter(), 778: Counter()}
        for case, protocol in expected.items():
            observed = row['sessions'][case]
            identifier = observed['session_id']
            require(identifier not in sessions, 'reused session UUID')
            sessions.add(identifier)
            player = case.split('-', 1)[1]
            require(profiles.setdefault(player, observed['profile']) == observed['profile'],
                    'offline profile changed across versions')
            loaded[protocol].update(replay(root, row, name, case, protocol, files, stats[protocol], traces[protocol]))
        for protocol, key in ((777, 'chunks_777'), (778, 'chunks')):
            require(dict(loaded[protocol]) == {f: info['receipts'] for f, info in row[key].items()},
                    'changed chunk delivery counts')
            basis = report['rounds']['survey'][key]
            for filename, entry in row[key].items():
                require(filename in MAX_WINDOW and entry['sha256'] == basis[filename]['sha256'],
                        'changed chunk bytes across rooms')
                if name == 'survey' and args.java:
                    path = root / ('frames-777' if protocol == 777 else 'frames') / filename
                    require(sha256_file(path) == entry['sha256'], 'changed stock input frame')
    proof = {'passed': True, 'capture_sha256': sha256_file(manifest), 'protocols': stats,
             'creative_restarts': len(cases) - 2, 'distinct_sessions': len(sessions), 'stock': {}, 'chest': chest}
    if args.java:
        for protocol in stats:
            proof['stock'][protocol] = stock(args.java.resolve(strict=True), args.references.resolve(strict=True),
                                             source, output, protocol, traces[protocol], stats[protocol])
        older, newer = (proof['stock'][p]['server']['terrain'] for p in stats)
        for key in ('sections', 'block_states', 'nonempty_blocks', 'fluids', 'height_values',
                    'light_values', 'chests', 'spawners'):
            require(older[key] == newer[key], f'wrong cross-version {key}')
        survey = source / 'survey'
        require(snapshot(survey / 'world') == report['rounds']['survey']['world_before'], 'stock test changed the save')
    if args.archive:
        proof['archive_sha256'] = archive_evidence(source, files, output / 'evidence.zip')
    write_json(output / 'replay.json', proof)
    print(json.dumps(proof['protocols']))
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--run', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--java', type=Path)
    parser.add_argument('--references', type=Path)
    parser.add_argument('--archive', action='store_true')
    parser.add_argument('--chest', action='store_true', help='require shared chest verification')
    args = parser.parse_args()
    if bool(args.java) != bool(args.references):
        parser.error('--java and --references must be provided together')
    return run(args)


if __name__ == '__main__':
    raise SystemExit(main())
