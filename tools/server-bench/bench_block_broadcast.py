"""ABBA comparison of two Lite hosts with the same real loopback clients and plugin."""
import argparse
import csv
import json
import math
from pathlib import Path
import subprocess
import sys
import tempfile


HERE = Path(__file__).resolve().parent
BUILD = HERE.parents[1] / 'build'


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('old', type=Path)
    p.add_argument('new', type=Path)
    p.add_argument('region', type=Path)
    p.add_argument('reference', type=Path, help='Prior successful synchronized 20-player, 400-tick run')
    p.add_argument('--fixed-moves', type=int, choices=[0, 192], default=0)
    args = p.parse_args()
    out = Path(tempfile.mkdtemp(dir=BUILD, prefix='broadcast-'))
    print(out, flush=True)
    ref = json.loads(args.reference.read_bytes())
    keys = ('state_hash', 'writes', 'evals', 'aged_samples', 'entity_health_updates', 'block_streams')
    report = {'tier': '1024/4/20/20/20', 'platform': 'Windows x64, loopback, Lite', 'runs': []}
    plugin = None
    for idx, (name, host) in enumerate([('old', args.old), ('new', args.new), ('new', args.new), ('old', args.old)]):
        cmd = [sys.executable, '-B', str(HERE/'lite_matrix.py'), '--host', str(host), '--region',
               str(args.region), '--reference', str(args.reference), '--tiers', report['tier']]
        if args.fixed_moves:
            cmd.extend(['--fixed-moves', str(args.fixed_moves)])
        report['fixed_moves_per_player'] = args.fixed_moves
        run = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                             errors='replace', timeout=150)
        (out/f'{idx}.log').write_text(run.stdout, encoding='utf8')
        print(run.stdout, flush=True)
        run.check_returncode()
        row, = json.loads((Path(run.stdout.splitlines()[0])/'matrix.json').read_bytes())
        folder = BUILD/'mixed-runs'/row['run']
        d = json.loads((folder/'result.json').read_bytes())
        if any(d[k] != ref[k] for k in keys) or len(d['players']) != 20 or len(set(d['block_streams'])) != 1:
            raise ValueError('Different work or ordered block stream')
        if [x['blocks'] for x in d['players']] != [x['blocks'] for x in ref['players']]:
            raise ValueError('Different packet counts')
        codec = [{k:x.get(k, 0) for k in ('compression_threshold','inflated_frames','compressed_blocks','plain_blocks')}
                 for x in d['players']]
        for peer, stats in zip(d['players'], codec):
            if (stats['compression_threshold'] != 256 or not stats['inflated_frames'] or
                    stats['compressed_blocks'] + stats['plain_blocks'] != peer['blocks']):
                raise ValueError(f'Unexpected compression or packet counts: {stats}')
        row['client_codec'] = codec
        row['moves_by_receiver'] = d['moves_by_receiver']
        row['moves_sent'] = [x['moves'] for x in d['players']]
        row['moves_received'] = [x['move_packets'] for x in d['players']]
        row['absolute_sync'] = [x.get('absolute_sync', 0) for x in d['players']]
        sha = d['sha256']['mixed_tick.dll']
        if plugin is not None and plugin != sha:
            raise ValueError('Plugin changed during experiment')
        plugin = sha
        with (folder/'ticks.csv').open(newline='') as f:
            samples = [r for r in csv.DictReader(f) if int(r['tick']) >= 100]
        if len(samples) != 400 or not d['phase_ms']:
            raise ValueError('Incomplete phase timing')
        row.update(version=name, sha256=d['sha256'], phase_ms=d['phase_ms'],
                   samples_ns={key:[int(r[key]) for r in samples] for key in ('work_ns','flush_ns','net_ns','blocks_ns')})
        report['runs'].append(row)
    report['combined_ms'] = {}
    for name in ('old','new'):
        group = [r for r in report['runs'] if r['version']==name]
        if group[0]['sha256'] != group[1]['sha256']:
            raise ValueError('Binary changed between repeats')
        dst = report['combined_ms'][name] = {}
        for key in group[0]['samples_ns']:
            values = sorted(x for r in group for x in r['samples_ns'][key])
            dst[key[:-3]] = {f'p{q}': values[math.ceil(len(values)*q/100)-1]/1e6 for q in (50,95,99,100)}
        dst['over50'] = sum(r['over50'] for r in group)
        dst['peak_commit_mib'] = [r['limits']['peak_commit_mib'] for r in group]
        print(name, dst)
    (out/'results.json').write_text(json.dumps(report, indent=2)+'\n', encoding='utf8')


if __name__ == '__main__':
    main()
