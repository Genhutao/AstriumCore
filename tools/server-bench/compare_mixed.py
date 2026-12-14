"""Compare disposable mixed-tick hosts (ABBA), or check a single host with 1/4/auto workers."""
import argparse
import json
from pathlib import Path
import statistics
import subprocess
import sys
import tempfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--baseline', type=Path, help='Omit to run a worker-count sweep')
    parser.add_argument('--region', type=Path, required=True)
    parser.add_argument('--seconds', type=int, default=120, help='Loaded seconds, excluding 3s for joining')
    parser.add_argument('--phases', action='store_true')
    args = parser.parse_args()
    if args.seconds < 3:
        parser.error('need at least three seconds of load')
    schedule = [('A', args.baseline, None), ('B', args.host, None)] if args.baseline else [
        ('one', args.host, 1), ('four', args.host, 4), ('auto', args.host, None)]
    data = []
    bench = Path(__file__).resolve().with_name('mixed_tick.py')
    output = bench.parents[2] / 'build' / 'mixed-runs'
    output.mkdir(parents=True, exist_ok=True)
    report = Path(tempfile.mkdtemp(prefix='comparison-', dir=output)) / 'runs.json'
    print(report, flush=True)
    for tag, host, workers in schedule + schedule[::-1]:
        cmd = [sys.executable, '-B', str(bench), '--host', str(host), '--region', str(args.region),
               '--seconds', str(args.seconds+3), '--lanes', '60', '--mobs', '52', '--drops', '128',
               '--players', '2', '--sync']
        if workers is not None:
            cmd += ['--threads', str(workers)]
        if args.phases:
            cmd += ['--phases']
        run = subprocess.run(cmd, text=True, stdout=subprocess.PIPE)
        print(tag, run.stdout.splitlines()[:1], flush=True)
        run.check_returncode()
        path = Path(run.stdout.splitlines()[0])
        result = json.loads((path/'result.json').read_text(encoding='utf-8'))
        result.update(tag=tag, wd=path.name)
        data.append(result)
        report.write_text(json.dumps(data, indent=2), encoding='utf-8')
        if result['frames'] != args.seconds*20:
            raise RuntimeError(f'{tag}: unexpected number of loaded ticks')
        for key in ('block_streams', 'frames', 'entity_health_updates', 'aged_samples', 'state_hash', 'writes', 'evals'):
            if result[key] != data[0][key]:
                raise RuntimeError(f'{tag}: incompatible {key}')
        print(result['work_ms'], result['over50'], result['steady_io'], flush=True)
    for tag, _, _ in schedule:
        group = [r for r in data if r['tag'] == tag]
        print(tag, {k: statistics.median(r['work_ms'][k] for r in group) for k in group[0]['work_ms']},
              'rss_mib', statistics.median(r['steady_io']['rss_mib']['p50'] for r in group if r['steady_io'])
              if all(r['steady_io'] for r in group) else None)


if __name__ == '__main__':
    main()
