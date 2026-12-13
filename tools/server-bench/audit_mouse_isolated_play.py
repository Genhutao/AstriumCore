#!/usr/bin/env python3
"""Audit completed paired two-client 1.21.11 crossing captures without starting Minecraft."""

import argparse
import json
import math
from pathlib import Path
import re

from build_play_mouse_isolation import APPLIED, REFUSED, digest


MIB = 1 << 20
PAUSE = re.compile(r'^\[([\d.]+)s\]\[info\]\[gc\s*\] GC\(\d+\) Pause .* ([\d.]+)ms$', re.M)
AXIS = {'look', 'position_look'}
POSITION = {'position', 'position_look'}


def require(test, message):
    if not test:
        raise ValueError(message)


def load(path):
    return json.loads(path.read_bytes())


def expected_aim(crossings):
    return [0.0 if n % 2 == 0 else -180.0 for n in range(crossings)]


def angle_error(actual, expected):
    return abs((actual - expected + 180) % 360 - 180)


def audit_client(home, player, endpoint, agent, crossings, start_chunk, destination):
    capture = home / 'capture/conn01'
    index = capture / 'capture.jsonl'
    meta = load(capture / 'meta.json')
    require(meta['state_final'] == 'play' and not meta['errors'] and meta['packets']['decode_fail'] == 0,
            f'{home}: bad final capture metadata')
    markers = (home / 'client.log').read_text(encoding='utf-8', errors='replace').splitlines()
    require(sum(line.endswith(APPLIED) for line in markers) == 1 and not any(REFUSED in line for line in markers),
            f'{home}: invalid isolation markers')
    events = [match.groups() for line in markers
              if (match := re.search(r'\[r3-fixture\] applied (\d+) (aim|key|quit)$', line))]
    commands = [item for _ in range(crossings) for item in ('aim', 'key', 'key')] + ['quit']
    require(events == list(zip(map(str, range(2, 2 + len(commands))), commands)),
            f'{home}: fixture did not send the original aim/key/quit commands')
    argv = load(home / 'commands.json')['client']
    require(argv[1].startswith(f'-javaagent:{agent}=') and '-javaagent:' not in argv[1].split('=', 1)[1],
            f'{home}: verified isolation JAR not first in the command')

    planned_yaw = expected_aim(crossings)
    cur_chunk = start_chunk
    current_yaw = None
    input_sequence, transitions, centers, aim_updates = [], [], [], []
    coordinates = None
    max_lane_error = max_height_error = 0.0
    move_count = 0
    with index.open(encoding='utf-8') as source:
        for line in source:
            row = json.loads(line)
            if row['state'] != 'play':
                continue
            name = row['name']
            seq = row['seq']
            fields = row.get('fields') or {}
            if row['dir'] == 'S2C' and name == 'update_view_position':
                centers.append((fields['chunkX'], fields['chunkZ']))
                continue
            if row['dir'] != 'C2S' or name not in AXIS | POSITION | {'player_input'}:
                continue
            require(row['decoded'] and row['leftover'] == 0, f'{home}: invalid movement frame {seq}')
            if name in AXIS:
                yaw, pitch = fields['yaw'], fields['pitch']
                turn = len(input_sequence) // 2
                # The initial pose (before any aim) is also 0 degrees. During a
                # released interval we allow only the last and the next planned yaw.
                if len(input_sequence) % 2:
                    allowed = [planned_yaw[turn]]
                else:
                    allowed = planned_yaw[max(0, turn - 1):turn + 1]
                    if not allowed:
                        allowed = [0.0]
                require(any(angle_error(yaw, value) < 1e-4 for value in allowed) and abs(pitch) < 1e-4,
                        f'{home}: unexpected view at frame {seq}: {yaw}, {pitch}')
                current_yaw = yaw
                aim_updates.append(dict(seq=seq, yaw=yaw, pitch=pitch))
            if name in POSITION:
                coordinates = [fields[k] for k in 'xyz']
                lane_error = abs(coordinates[0] - player['start'][0])
                height_error = abs(coordinates[1] - player['start'][1])
                max_lane_error = max(max_lane_error, lane_error)
                max_height_error = max(max_height_error, height_error)
                chunk = math.floor(coordinates[0] / 16), math.floor(coordinates[2] / 16)
                require(lane_error < .1 and height_error < .01 and chunk in (start_chunk, destination),
                        f'{home}: position left the lane at frame {seq}')
                if chunk != cur_chunk:
                    transitions.append(chunk)
                    cur_chunk = chunk
                move_count += 1
            if name == 'player_input':
                value = fields['inputs']['_raw']
                leg = len(input_sequence) // 2
                require(leg < crossings and value == 1 - len(input_sequence) % 2,
                        f'{home}: unexpected input mask {value} at frame {seq}')
                if value:
                    require(current_yaw is not None and angle_error(current_yaw, planned_yaw[leg]) < 1e-4,
                            f'{home}: scripted view not established before walk at frame {seq}')
                input_sequence.append(value)

    expected = [destination if i % 2 == 0 else start_chunk for i in range(crossings)]
    require(input_sequence == [1, 0] * crossings and transitions == expected and centers[-crossings:] == expected,
            f'{home}: fixture input or movement/view-center sequence differs')
    require(coordinates is not None and all(abs(a - b) < 1e-6 for a, b in zip(coordinates, player['saved'])),
            f'{home}: saved position differs from last captured position')
    require(len(player['initial']) == 117 and len(player['crossings']) == crossings
            and all(len(leg['added']) == 11 for leg in player['crossings'])
            and len(player['terrain']) == 11 * crossings,
            f'{home}: validated region packet workload is not the expected footprint')
    return dict(endpoint=endpoint, name=player['name'], capture=str(index), capture_sha256=digest(index),
                packet_counts=meta['packets'], position_frames=move_count, view_frames=aim_updates,
                input_sequence=input_sequence, transitions=transitions, view_centers=centers,
                largest_x_deviation=max_lane_error, largest_y_deviation=max_height_error, saved=player['saved'],
                initial_chunks=len(player['initial']), acknowledged_chunks=len(player['terrain']),
                crossing_span_s=player['crossings'][-1]['crossing_proxy_s'] - player['crossings'][0]['crossing_proxy_s'])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('run', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    root = args.run.resolve(strict=True)
    manifest = load(root / 'manifest.json')
    summary = load(root / 'summary.json')
    require(all(summary[field] is True for field in
                ('valid', 'identical_staged_worlds', 'master_unchanged', 'footprints_equal')),
            'pair is invalid; no comparable performance result')
    profile = manifest['multiplayer']
    crossings = profile['crossings']
    agent = profile['mouse_isolation']['agent']
    require(crossings > 1 and manifest['route']['region_boundary'] and manifest['oversized_regions'],
            'expected the alternating oversized-region crossing profile')
    start_chunk = tuple(manifest['route']['start_chunk'])
    destination = tuple(manifest['route']['destination_chunk'])
    require([row['endpoint'] for row in summary['runs']] == [row['endpoint'] for row in manifest['runs']]
            and len(summary['runs']) == 2 and {row['endpoint'] for row in summary['runs']} == {'astrium', 'mojang'},
            'the run does not cover both endpoints in the recorded order')
    output = dict(passed=True, manifest_sha256=digest(root / 'manifest.json'), summary_sha256=digest(root / 'summary.json'),
                  mouse_agent_sha256=profile['mouse_isolation']['agent_sha256'],
                  phase_seconds=manifest['windows']['measure_s'],
                  checks='all captured C2S PLAY view, position and input frames; full-run logs and final lane saves',
                  endpoints={})
    for row in summary['runs']:
        endpoint = row['endpoint']
        side = root / endpoint
        require(row['valid'] is True and row['mouse_isolation_verified'] == profile['players']
                and [p['name'] for p in row['players']] == profile['players'], f'{endpoint}: failed pair gate')
        players = [audit_client(side / f'player-{n}', player, endpoint, agent, crossings, start_chunk, destination)
                   for n, player in enumerate(row['players'], 1)]
        measure = row['memory_cpu']['measure']
        log = (side / 'server-gc.log').read_text(encoding='utf-8')
        pauses = [(float(t), float(d)) for t, d in PAUSE.findall(log)]
        require(pauses, f'{endpoint}: missing recorded GC pause durations')
        totals = dict(rss_mib=measure['rss_bytes']['median'] / MIB,
                      private_commit_mib=measure['process_commit_bytes']['median'] / MIB,
                      cpu_cores=measure['cpu_cores'], cpu_s=measure['cpu_time_s'], samples=measure['samples'],
                      system_cpu_busy_pct=measure['system_cpu_busy_pct'], duration_s=row['measurement_elapsed_s'],
                      gc_logged_pauses=len(pauses), gc_longest_logged_pause_ms=max(d for _, d in pauses),
                      gc_last_logged_uptime_s=max(t for t, _ in pauses),
                      measure_start_since_process_launch_s=row['measure_start_since_launch_s'])
        output['endpoints'][endpoint] = dict(players=players, measure=totals, ticks=row.get('ticks'))
    with args.output.open('x', encoding='utf-8') as file:
        json.dump(output, file, indent=2)
        file.write('\n')
    for endpoint, evidence in output['endpoints'].items():
        print(endpoint, evidence['measure'], 'position frames', [p['position_frames'] for p in evidence['players']])


if __name__ == '__main__':
    main()
