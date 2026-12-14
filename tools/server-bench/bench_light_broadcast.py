"""Compare two Lite hosts on the same first-light burst with per-receiver wire hashes."""
import argparse
import csv
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent


def main():
    if not __debug__:
        raise RuntimeError('Assertions required')
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ('old', 'new', 'region'):
        parser.add_argument(key, type=Path)
    parser.add_argument('--workers', nargs=2, type=int, metavar=('OLD','NEW'),
                        help='Compare explicit pool sizes, including on the same executable')
    args = parser.parse_args()
    if args.workers and min(args.workers) < 1:
        parser.error('Worker counts must be positive')
    out = Path(tempfile.mkdtemp(dir=HERE.parents[1]/'build', prefix='light-abba-'))
    print(out, flush=True)
    rows = []
    ref = None
    for label in ('old', 'new', 'new', 'old'):
        host = getattr(args, label).resolve(strict=True)
        cmd = [sys.executable, '-B', str(HERE/'mixed_tick.py'), '--host', str(host),
               '--region', str(args.region.resolve(strict=True)), '--lanes', '60', '--length', '15',
               '--single', '--players', '20', '--mobs', '20', '--drops', '128', '--seconds', '23',
               '--sync', '--fixed-moves', '192', '--move-stride', '32', '--move-offset', '128',
               '--memory', '1024', '--cores', '4', '--phases', '--light-profile']
        requested = args.workers[int(label == 'new')] if args.workers else None
        if requested:
            cmd += ['--threads', str(requested)]
        proc = subprocess.run(cmd, env=os.environ | {'ASTRIUM_LITE':'1','ASTRIUM_LITE_WIRE_DEDUP':'1'},
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=135)
        (out/f'{len(rows)}.log').write_bytes(proc.stdout)
        if proc.returncode:
            raise RuntimeError(proc.stdout[-1200:].decode(errors='replace'))
        wd = Path(proc.stdout.splitlines()[0].decode().strip())
        d = json.loads((wd/'result.json').read_bytes())
        frames = list(d['light_by_receiver'].values())
        assert len(frames) == 20 and all(f == frames[0] for f in frames)
        assert len(frames[0]) == len({tuple(f[:2]) for f in frames[0]}) == 20
        assert all(f[2] >= 16384 and f[3] == f[2]+1 for f in frames[0])
        assert d['wire_dedup_requested'] and d['limits']['lite'] and d['frames'] == 400
        assert len(d['players']) == 20 and len(set(d['block_streams'])) == 1
        assert all(p['blocks']==6384 and p['move_packets']==3648 and p['moves']==192
                   and p['compression_threshold']==256 for p in d['players'])
        sig = {k:d[k] for k in ('state_hash','writes','evals','aged_samples','entity_health_updates')}
        sig.update(block_stream=d['block_streams'][0], light=frames[0], plugin=d['sha256']['mixed_tick.dll'])
        if ref is None:
            ref = sig
        assert ref == sig, [k for k in ref if ref[k] != sig[k]]
        raw = (wd/'host.log').read_bytes()
        workers = re.findall(rb'\[lite\] workers=(\d+)', raw)
        assert len(workers)==1 and (requested is None or int(workers[0])==requested), workers
        logs = re.findall(rb'\[lightprop\] tick=101 [^\r\n]+', raw)
        assert len(logs) == 1
        profile = {k:float(v) for k,v in re.findall(r'(\w+)=([0-9.]+)',logs[0].decode())}
        assert profile['sent']==400 and not profile['failed'] and profile['full']==20
        with (wd/'ticks.csv').open(newline='') as f:
            ticks = [{k:int(v) for k,v in r.items()} for r in csv.DictReader(f) if int(r['tick'])>=100]
        assert len(ticks)==400 and ticks[1]['tick']==101
        row = {k:d[k] for k in ('limits','sha256','work_ms','phase_ms','tps','over50','peak_rss_mib')}
        row.update(label=label, run=wd.name, workers=int(workers[0]), profile=profile, first_light=ticks[1],
                   worst=max(ticks,key=lambda t:t['work_ns']), work_ns=[t['work_ns'] for t in ticks])
        rows.append(row)
        print(label,wd.name,d['work_ms'],d['over50'],d['limits']['peak_commit_mib'],profile,flush=True)
        (out/'results.json').write_text(json.dumps(dict(signature=ref,runs=rows),indent=2))
    assert rows[0]['sha256']==rows[3]['sha256'] and rows[1]['sha256']==rows[2]['sha256']
    if args.old.samefile(args.new):
        assert args.workers and args.workers[0]!=args.workers[1] and rows[0]['sha256']==rows[1]['sha256']
    else:
        assert rows[0]['sha256']!=rows[1]['sha256']


if __name__ == '__main__':
    main()
