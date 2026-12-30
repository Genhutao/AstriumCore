#!/usr/bin/env python3
"""Verify dimension-checked JNI sends and compare enqueue cost at equal packet counts."""
from __future__ import annotations

import argparse
import json
import os
import re
import statistics
from pathlib import Path

from command_probe import Probe, decode_stop_sounds, fp, wait_until
from isolated_command_probe import boot, compile_plugin, prepare_world


def trial(p, args, expect, a):
    players = [a]
    try:
        for idx, name in enumerate(('ProbeB', 'ProbeC', 'ProbeD'), 2):
            players.append(p.run_bot(name, idx, timeout=90, deadline_s=200))
            fp.wait_initial_sync(players[-1], timeout=120.0)

        def capture(label, line, expected):
            starts = [len(bot.packets) for bot in players]
            reply = expect(label, '/effectbench ' + line, 'EFFECTBENCH ')
            if 'failed' in reply or 'EFFECTBENCH ' not in reply:
                raise RuntimeError(reply)
            for i, (bot, start) in enumerate(zip(players, starts)):
                def received():
                    return [key for flags, _, key in decode_stop_sounds(bot.packets, start) if flags == 2]
                wait_until(lambda: 'probe:marker' in received(), 3.0)
                frames = received()
                want = expected(i) + ['probe:marker']
                p.check(f'{label}.client.{i}', frames == want, (len(frames), frames[:4], frames[-4:]))
            return reply

        capture('bounds', 'check', lambda i: ['probe:shared'] * (1 + int(i == 0) + int(i < 2)))
        stats = {}
        for size in (2, 4):
            samples = []
            for iteration in range(-args.warmup, args.rounds):
                # The next timed invocation starts only once every writer has
                # delivered the previous marker. Alternate which mode goes first.
                order = ('batch', 'single') if iteration % 2 == 0 else ('single', 'batch')
                pair = {}
                for mode in order:
                    packets = ['probe:shared' if mode == 'batch' else 'probe:single'] * args.events
                    text = capture(f'n{size}.{iteration}.{mode}', f'{size} {args.events} {mode}',
                                   lambda i: packets if i < size else [])
                    raw = re.search(rf'{mode}=(\d+)', text)
                    if not raw:
                        raise RuntimeError(text)
                    pair[mode] = int(raw[1])
                if iteration >= 0:
                    samples.append([pair['single'], pair['batch']])
            single, batch = (statistics.median(col) / args.events for col in zip(*samples))
            stats[str(size)] = {'single_ns_per_event': single, 'batch_ns_per_event': batch,
                                'ratio': single / batch, 'sample_ns': samples,
                                'paired_median': statistics.median(a / b for a, b in samples),
                                'paired_first': [statistics.median(a / b for a, b in samples[start::2])
                                                 for start in range(min(args.rounds, 2))]}
            print(f'{size} viewers: single={single:.1f} ns batch={batch:.1f} ns ratio={single / batch:.3f}')
        p.result['timing'] = {'unit': 'ns per fan-out', 'events': args.events, 'warmup': args.warmup,
                              'rounds': args.rounds, 'viewers': stats}
    finally:
        for bot in players[1:]:
            bot.close()


def main():
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', required=True, type=Path)
    parser.add_argument('--world-dir', required=True, type=Path)
    parser.add_argument('--classes', default=os.pathsep.join(
        str(root / 'java' / part / 'build' / 'classes') for part in ('rt', 'demo')))
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--events', type=int, default=96)
    parser.add_argument('--rounds', type=int, default=20)
    parser.add_argument('--warmup', type=int, default=4)
    args = parser.parse_args()
    if not (1 <= args.events <= 128 and 1 <= args.rounds <= 50 and 0 <= args.warmup <= 10):
        parser.error('events must be 1..128, rounds 1..50 and warmup 0..10')
    out = args.out.resolve()
    if out.exists() and any(out.iterdir()):
        parser.error('Provide an empty --out directory')
    out.mkdir(exist_ok=True, parents=True)
    args.plugins = compile_plugin(out, args.classes, root, 'effect-delivery-probe', 'EffectDeliveryProbe')
    p = Probe(out, 0)
    try:
        world = prepare_world(out, args.world_dir.resolve())
        boot(p, args, world, 'effects', lambda expect, bot: trial(p, args, expect, bot), with_bot=True)
    except Exception as exc:
        import traceback
        traceback.print_exc()
        p.check('completed', False, repr(exc))
    p.result.update({'checks_count': len(p.result['checks']), 'failed': p.failed, 'pass': not p.failed})
    (out / 'result.json').write_text(json.dumps(p.result, ensure_ascii=False, indent=2), encoding='utf8')
    print(json.dumps({'pass': not p.failed, 'checks': len(p.result['checks']), 'failed': p.failed}))
    return int(bool(p.failed))


if __name__ == '__main__':
    raise SystemExit(main())
