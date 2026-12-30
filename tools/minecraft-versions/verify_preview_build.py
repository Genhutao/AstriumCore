#!/usr/bin/env python3
"""Reconstruct the 26.4 build test from both TCP legs and the committed bytes at each restart."""
import argparse
from collections import Counter
import json
from pathlib import Path
import struct

from preview_transport import archive_evidence
from release_chunks import require
from run_play393_dual import sha256_file, write_json
from run_preview_presence import EQUIPMENT, GESTURE
from run_preview_build import (ACK, ACTIONS, ALICE, BLOCK, BOB, CREATIVE, DIG, GROUND, HELD, INITIAL,
                               MENU, P, Q, R, RESPONSES, ROUNDS, SAVED_BAR, SELECT, USE, canonical_bar,
                               check_stores, creative, destroy, place, read_response)
from test_native_protocol_gate import frame, varint
from verify_preview_presence import frames, replay_session, stock_compare
from viaproxy import Payload

import preview_equipment

ADAPTER = Path(__file__).resolve().parents[2] / 'native/tests/modern778_build_mojang.java'


def expected_traffic(round_name, case):
    """Independent ordering specification for the two material edits and their observers."""
    sender, responses = [], [[HELD, 0]]
    a, b, rejoined = '00-' + ALICE, '01-' + BOB, '02-' + BOB
    bar = (SAVED_BAR if (round_name, case) == ('remove', a) else INITIAL).copy()
    number = 0

    def menu():
        nonlocal number
        number += 1
        responses.append([MENU, number, canonical_bar(bar)])

    def send(kind, body):
        sender.append(frame(varint(kind) + body).hex())

    def put(index, item, count, accept=True):
        send(CREATIVE, creative(index, item, count))
        if accept:
            bar[index] = (item, count) if count else None
        menu()

    def observe(point, state):
        responses.append([BLOCK, list(point), state])

    def act(kind, point, seq, state):
        send(kind, (place if kind == USE else destroy)(point, seq))
        observe(point, state)
        responses.append([ACK, seq])

    menu()
    if round_name == 'place':
        if case == a:
            for item in range(1, 8):
                put(0, item, item + 20)
            put(1, 1, 17)
            put(0, 8, 1, False)
            send(SELECT, struct.pack('>h', 1))
            act(USE, P, 1, 1)
            send(SELECT, struct.pack('>h', 0))
            act(USE, Q, 2, 7)
            act(DIG, P, 2, 1)
            act(DIG, GROUND, 3, 9)
            observe(R, 1)
            observe(R, 0)
        elif case == b:
            put(0, 7, 44, False)
            observe(P, 1)
            observe(Q, 7)
            act(DIG, P, 1, 1)
            act(USE, R, 2, 1)
        elif case == rejoined:
            observe(P, 1)
            observe(R, 1)
            observe(Q, 7)
            act(DIG, R, 1, 0)
    elif round_name == 'remove':
        observe(P, 1)
        observe(Q, 7)
        if case == a:
            observe(P, 0)
            observe(Q, 0)
            put(1, 0, 0)
            put(0, 1, 64)
        else:
            act(DIG, P, 1, 0)
            act(DIG, Q, 2, 0)
    elif case == a:
        act(DIG, P, 1, 0)
    return sender, responses


def verify_hands(round_name, case, held, swings):
    actor = '00-' + ALICE
    starter, saved = INITIAL[0], SAVED_BAR[0]
    expected, allowed = [starter], {0}
    if round_name == 'place':
        if case == actor:
            expected, allowed = [starter] * 3, {2}
        elif case == '01-' + BOB:
            expected = [starter] + [(i, i + 20) for i in range(1, 8)] + [saved]
        else:
            expected = [saved]
    elif round_name == 'remove':
        if case == actor:
            allowed = {1, 2}  # rapid consecutive breaks may share an animation
        else:
            expected = [saved, starter]
    require(held == expected and swings in allowed,
            f'{round_name}/{case}: unexpected hand display {held} or swing count {swings}')


def run(args):
    source = args.run.resolve(strict=True)
    target = args.out.resolve()
    target.mkdir(parents=True)
    manifest = source / 'result.json'
    report = json.loads(manifest.read_text('utf8'))
    require(not args.hands or report.get('hands'), 'capture did not include hands')
    require(report['schema'] == 'astrium.preview-build.v1' and report['passed'] and
            report['source_unchanged'] and tuple(report['rounds']) == ROUNDS, 'invalid build report')
    require(check_stores(source, ROUNDS) == report['terrain_fingerprint'], 'terrain fingerprint mismatch')
    files = [manifest]
    codec = []
    sessions, loads, counters = set(), 0, Counter()
    for name, room in report['rounds'].items():
        root = source / name
        flags = room['host_args']
        require(room['copy_unchanged'] and room['process']['exit_code'] == 0 and room['process']['stopped'] and
                flags[2:4] == ['--bind-ip', '127.0.0.1'] and
                flags[-3:-1] == ['--modern-preview-presence', '--modern-preview-build'] and
                room['counts'][-1] == 0 and max(room['counts']) == 2 and
                room['stock_reference_matches'] == len(room['chunks']), 'bad room lifecycle')
        cases = {'00-' + ALICE, '01-' + BOB} | ({'02-' + BOB} if name == 'place' else set())
        require(set(room['sessions']) == cases, 'wrong test accounts')
        files.extend(root / item for item in ('host.log', 'before.dat', 'online.dat', 'after.dat'))
        for case, row in room['sessions'].items():
            require(not row['duplicate'] and row['listed'] and row['session_id'] not in sessions,
                    'invalid session or reused login token')
            sessions.add(row['session_id'])
            sent, received = [], []
            held, swings = [], 0
            for kind, _, raw in frames(root / f'{case}.sent.gz'):
                if kind in ACTIONS:
                    sent.append(raw.hex())
                    codec.append(f'S{kind} {raw.hex()}')
                    counters[f'S{kind}'] += 1

            def visit(kind, body, raw, in_batch):
                nonlocal swings
                if kind in (EQUIPMENT, GESTURE):
                    require(report.get('hands') and not in_batch, 'unexpected gesture or held stack')
                    data = Payload(body)
                    data.varint()  # replay_session separately checks the live entity
                    if kind == EQUIPMENT:
                        held.append(preview_equipment.equipment(data, 778, [None, None])[0])
                    else:
                        require(preview_equipment.gesture(data, 778) == 0, 'wrong creative swing hand')
                        swings += 1
                    codec.append(f'C{kind} {raw.hex()}')
                    counters[f'C{kind}'] += 1
                if kind in RESPONSES:
                    require(not in_batch, 'server edited a partial batch')
                    received.append(read_response(kind, body))
                    codec.append(f'C{kind} {raw.hex()}')
                    counters[f'C{kind}'] += 1

            peers = [event for event in room['peer_frames'] if event['session'] == case]
            traces, count = replay_session(root, int(flags[1]), case, row, peers, room['chunks'],
                                           game_mode=1, visit=visit)
            if report.get('hands'):
                verify_hands(name, case, held, swings)
            require((sent, received) == expected_traffic(name, case) == (row['actions'], row['responses']),
                    f'unexpected recorded actions, edits, hotbars or acknowledgements at {name}/{case}')
            files.extend(traces)
            loads += count
    require(loads == 7 * 25 + 3 * 9 + 21 and len(sessions) == 7, 'incomplete terrain movement or sessions')
    packet_file = target / 'build.hex'
    packet_file.write_text(''.join(line + '\n' for line in codec), 'ascii')
    verdict = {'passed': True, 'sessions': len(sessions), 'restarts': 2, 'chunks': loads,
               'packet_counts': dict(counters), 'frames': len(codec), 'codec_sha256': sha256_file(packet_file)}
    if args.java:
        verdict['stock'] = stock_compare(args.java, args.references, target, packet_file, len(codec),
                                         adapter=ADAPTER, prefix='materials=7')
    if args.archive:
        verdict['archive_sha256'] = archive_evidence(source, files, target / 'evidence.zip')
    write_json(target / 'replay.json', verdict)
    print(json.dumps(verdict))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--run', required=True, type=Path)
    parser.add_argument('--out', required=True, type=Path)
    parser.add_argument('--archive', action='store_true')
    parser.add_argument('--hands', action='store_true', help='require equipment and gesture events')
    parser.add_argument('--java', type=Path)
    parser.add_argument('--references', type=Path)
    args = parser.parse_args()
    if bool(args.java) != bool(args.references):
        parser.error('provide both --java and --references for local Mojang codec verification')
    run(args)


if __name__ == '__main__':
    main()
