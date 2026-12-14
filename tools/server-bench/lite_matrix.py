"""Run fixed workload tiers sequentially. Refuse partial ticks or missing packets."""
import argparse
import json
import os
import re
from pathlib import Path
import subprocess
import sys
import tempfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--region', type=Path, required=True)
    parser.add_argument('--reference', type=Path)
    parser.add_argument('--fixed-moves', type=int, default=0)
    parser.add_argument('--tiers', nargs='+', default=['1024/4/20/0/20', '1024/4/20/12/20',
                                                       '1024/4/20/20/20', '1024/4/20/24/20'],
                        help='MiB/cores/clients/extra entities/loaded seconds')
    args = parser.parse_args()
    bench = Path(__file__).with_name('mixed_tick.py')
    out = Path(tempfile.mkdtemp(prefix='lite-', dir=bench.resolve().parents[2]/'build'))
    print(out, flush=True)
    reference = {}
    def check(d):
        key = (len(d['players']), d['frames'])
        sig = {k:d[k] for k in ('state_hash','writes','evals','aged_samples','block_streams')}
        if reference.setdefault(key,sig) != sig:
            raise RuntimeError('Different block state, work count or ordered delivery')
    if args.reference:
        check(json.loads(args.reference.read_bytes()))
    reports = []
    for index, tier in enumerate(args.tiers):
        mib, cores, clients, mobs, seconds = map(int,tier.split('/'))
        cmd = [sys.executable,'-B',str(bench),'--host',str(args.host),'--region',str(args.region),
               '--memory',str(mib),'--cores',str(cores),'--players',str(clients),'--lanes','60',
               '--drops','128','--mobs',str(mobs),'--seconds',str(seconds+3),'--sync','--phases']
        if args.fixed_moves:
            cmd.extend(['--fixed-moves', str(args.fixed_moves)])
        p = subprocess.run(cmd,env=os.environ|{'ASTRIUM_LITE':'1'},stdout=subprocess.PIPE,
                           stderr=subprocess.STDOUT,text=True,errors='replace')
        (out/f'{index}.log').write_text(p.stdout, encoding='utf8')
        wd = Path(p.stdout.splitlines()[0]); entry = dict(tier=tier,run=wd.name,exitcode=p.returncode)
        log = wd/'host.log'
        if log.is_file():
            raw = log.read_bytes()
            if b'[pool-sample]' in raw:
                samples = re.findall(rb'\[pool-sample\] capacity=(\d+) online=(\d+) mapped=(\d+) player_slots=(\d+) other_slots=(\d+) free=(\d+)\b', raw)
                if len(samples) != 1:
                    raise RuntimeError(f'Invalid entity pool sample in {log}')
                capacity, online, mapped, players, others, free = map(int, samples[0])
                if (players+others+free != capacity or mapped > min(online, players)
                        or (not p.returncode and (online != clients or mapped != clients))):
                    raise RuntimeError(f'Inconsistent entity pool counts: {samples[0]}')
                entry['slots_before_spawn'] = dict(capacity=capacity, online=online, mapped=mapped,
                                                   player_slots=players, other_slots=others, free=free)
        if not p.returncode:
            d = json.loads((wd/'result.json').read_bytes())
            if d['frames'] != seconds*20 or len(d['players']) != clients:
                raise RuntimeError('Missing clients or ticks')
            check(d)
            entry.update({k:d[k] for k in ('frames','work_ms','over50','tps','peak_rss_mib','limits',
                         'state_hash','writes','evals','aged_samples','entity_health_updates','steady_io')})
            entry.update(blocks=d['players'][0]['blocks'],stream=d['block_streams'][0],
                         min_moves=min(x['moves'] for x in d['players']))
        else:
            entry['failure'] = p.stdout.splitlines()[-1]
        print(entry,flush=True);reports.append(entry)
        (out/'matrix.json').write_text(json.dumps(reports,indent=2))
    if any(r['exitcode'] for r in reports):
        raise SystemExit(1)


if __name__=='__main__':
    main()
