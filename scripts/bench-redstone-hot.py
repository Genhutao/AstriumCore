#!/usr/bin/env python3
"""Run alternating Release hosts on identical private region copies.

Example (from the repository): python scripts/bench-redstone-hot.py --region
J:/MC-chajian/fixtures/world-20261209/region --baseline build/blockdata-native-v2/final
--candidate build/rs-hot/optimized/final --pairs 7

Each host runs the existing 48-round probes. Numbers are update-engine tick
latencies, not full host ticks. No server/mod/plugin/network configuration is used.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import statistics
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
WORK = ROOT / 'build' / 'rs-hot'
HOST = 'mcchajian_host.exe' if os.name == 'nt' else 'mcchajian_host'


def timed_run(host, region, output):
    with tempfile.TemporaryDirectory(dir=output.parent) as scratch:
        stage = Path(scratch)
        target = stage / 'world' / 'region'
        target.mkdir(parents=True)
        # Only nonnegative chunk coordinates 0..3 are loaded. Avoid copying unrelated regions.
        shutil.copy2(region / 'r.0.0.mca', target)
        deps = stage / 'tools/codegen/deps-cp.txt'
        deps.parent.mkdir(parents=True)
        shutil.copy2(ROOT / 'tools/codegen/deps-cp.txt', deps)
        env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
        env['MCCHAJIAN_REDSTONE_PROBE'] = '1'
        cp = os.pathsep.join(str(ROOT / 'java' / mod / 'build/classes') for mod in ('rt', 'demo'))
        args = [str(host / HOST), '40', '--fast', '--no-probe', '--classes', cp,
                '--store-attach', str(target), '--store-area', '4']
        p = subprocess.run(args, cwd=stage, env=env, stdout=subprocess.PIPE,
                           stderr=subprocess.STDOUT, timeout=90)
        output.write_bytes(p.stdout)
        log = p.stdout.decode('utf-8', errors='replace')
        if p.returncode or 'G1-OK' not in log or '[redstone-probe] FAIL' in log:
            raise RuntimeError(f'probe failed; inspect {output}')
        lines = [s for s in log.splitlines() if s.startswith('[redstone-probe] ')]
        proof = [s for s in lines if '] perf ' not in s]
        metrics = {}
        for name, fields in [('15line', ('median_us', 'p95_us')), ('100elements', ('median_us',)),
                             ('engine_floor_100_entries', ('avg_us',))]:
            line = next((s for s in lines if s.startswith('[redstone-probe] perf ' + name + ' ')), '')
            values = dict(re.findall(r'(\w+)=([0-9.]+)', line))
            if name != 'engine_floor_100_entries' and values.get('rounds') != '48':
                raise RuntimeError(f'incomplete {name} probe: {output}')
            if name == '15line' and values.get('single_tick_settled') != '1':
                raise RuntimeError(f'wire did not settle: {output}')
            for field in fields:
                value = float(values[field])
                if value <= 0:
                    raise RuntimeError(f'bad timing: {output}')
                metrics[name + '.' + field] = value
        if (sum('state P15.wire_x' in s for s in proof) != 16 or
                not any('stats wire_evals=' in s and re.search(r'wire_writes=[1-9]', s) for s in proof) or
                not any('delta=20' in s for s in proof) or not any('lamp_off_delay' in s for s in proof)):
            raise RuntimeError(f'missing semantic results: {output}')
        return metrics, proof


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--baseline', type=Path, required=True)
    parser.add_argument('--candidate', type=Path)
    parser.add_argument('--region', type=Path, required=True)
    parser.add_argument('--pairs', type=int, default=7)
    args = parser.parse_args()
    if args.pairs < 1:
        parser.error('--pairs must be positive')
    WORK.mkdir(parents=True, exist_ok=True)
    folder = Path(tempfile.mkdtemp(dir=WORK, prefix='bench-'))
    hosts = {'baseline': args.baseline.resolve()}
    if args.candidate:
        hosts['candidate'] = args.candidate.resolve()
    runs = {label: [] for label in hosts}
    reference = None
    for i in range(args.pairs):
        order = list(hosts) if i % 2 == 0 else list(reversed(hosts))
        for label in order:
            log = folder / f'{i:02d}-{label}.log'
            sample, proof = timed_run(hosts[label], args.region.resolve(), log)
            if reference is None:
                reference = proof
            if proof != reference:
                raise RuntimeError(f'non-timing probe output changed: {log}')
            runs[label].append(sample)
    medians = {label: {key: statistics.median(s[key] for s in series) for key in series[0]}
               for label, series in runs.items()}
    summary = {'medians': medians, 'matching_lines': len(reference),
               'semantic_sha256': hashlib.sha256('\n'.join(reference).encode()).hexdigest()}
    if args.candidate:
        summary['speedup'] = {k: round(v / medians['candidate'][k], 3)
                              for k, v in medians['baseline'].items()}
    report = folder / 'report.json'
    report.write_text(json.dumps(dict(summary, samples=runs, hosts=hosts, region=args.region.resolve()),
                                 indent=2, default=str), encoding='utf-8')
    print(json.dumps(summary, indent=2), report)


if __name__ == '__main__':
    main()
