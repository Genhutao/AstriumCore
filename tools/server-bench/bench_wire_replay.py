"""Validate the independent wire replay switch against the same host and mixed plugin."""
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
        raise RuntimeError('Checks require assertions')
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('host', type=Path)
    p.add_argument('region', type=Path)
    args = p.parse_args()
    out = Path(tempfile.mkdtemp(dir=HERE.parents[1]/'build', prefix='wire-abba-'))
    print(out, flush=True)
    results = []
    tests = [('default',0,1),('lite',1,0),('single',1,1)]
    tests += [('dual',1,flag) for flag in (0,1,1,0)] + [('lamps',1,1)]*2
    signatures = {}
    for i,(test,lite,flag) in enumerate(tests):
        loaded = test in ('dual','lamps')
        cmd = [sys.executable,'-B',str(HERE/'mixed_tick.py'),'--host',str(args.host),'--region',str(args.region),
               '--lanes','60' if loaded else '1','--length','12' if test=='dual' else '15',
               '--players','20' if loaded else '0','--mobs','20' if loaded else '0',
               '--drops','128' if loaded else '0','--seconds','23' if loaded else '2',
               '--phases','--memory','1024','--cores','4']
        if test != 'dual':cmd.append('--single')
        if loaded:cmd += ['--sync','--fixed-moves','192']
        if test == 'lamps':
            # 16 block packets/tick. Keep the first 8 ticks in timing, then walk every two ticks.
            cmd += ['--light-profile','--move-stride','32','--move-offset','128']
        env = os.environ | {'ASTRIUM_LITE':str(lite),'ASTRIUM_LITE_WIRE_DEDUP':str(flag)}
        proc = subprocess.run(cmd,env=env,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=120)
        (out/f'{i}.log').write_bytes(proc.stdout)
        wd = Path(proc.stdout.splitlines()[0].decode().strip())
        raw = (wd/'host.log').read_bytes()
        row = dict(test=test,lite=lite,dedup=flag,run=wd.name,rc=proc.returncode,
                   logs=[s.decode('ascii','replace') for s in re.findall(rb'\[(?:mixed|load)\] [^\r\n]+',raw)])
        if test in ('default','lite'):
            assert proc.returncode and b'tick=2 wire=79 evals=114 dropped=6 pending=83 hash=ad9af21dfcfe6cd5' in raw, row
        else:
            if proc.returncode:raise RuntimeError(proc.stdout[-1000:].decode(errors='replace'))
            d = json.loads((wd/'result.json').read_bytes())
            row.update({k:d[k] for k in ('sha256','state_hash','writes','evals','frames','aged_samples',
                          'entity_health_updates','work_ms','phase_ms','limits','tps','over50')})
            if loaded:
                assert d['frames']==400 and len(d['players'])==20 and len(set(d['block_streams']))==1
                assert all(x['moves']==192 and x['move_packets']==3648 for x in d['players'])
                row.update(stream=d['block_streams'][0],blocks=d['players'][0]['blocks'],moves=sum(x['move_packets'] for x in d['players']))
                sig = [row[k] for k in ('sha256','state_hash','writes','aged_samples','entity_health_updates','stream','blocks','moves')]
                assert signatures.setdefault(test,sig)==sig
                with (wd/'ticks.csv').open(newline='') as f:
                    ticks = [r for r in csv.DictReader(f) if int(r['tick'])>=100]
                row['samples_ns'] = {k:[int(t[k]) for t in ticks] for k in ('work_ns','blocks_ns','flush_ns','net_ns')}
                assert len(ticks)==400
                row['worst'] = max(ticks,key=lambda x:int(x['work_ns']))
            if test=='lamps':
                row['light'] = [x.decode('ascii','replace') for x in re.findall(rb'\[lightprop\] tick=\d+ [^\r\n]+',raw)]
                assert any('rebuild_us=' in x and 'send_us=' in x for x in row['light']),row['light'][:1]
            if test=='dual':assert row['evals']==(467040 if flag else 610620)
        results.append(row)
        print(test,flag,wd.name,row.get('work_ms',row['logs'][:1]),row.get('light',[])[:1],flush=True)
        (out/'results.json').write_text(json.dumps(results,indent=2))
    assert len({r['sha256']['mcchajian_bridge.dll'] for r in results if not r['rc']})==1


if __name__=='__main__':main()
