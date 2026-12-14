"""Repeated lamp transitions on a disposable world. Compare identical ordered packets, not just TPS."""
import argparse
import csv
import hashlib
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent


def summarize(samples):
    values = sorted(samples)
    return dict(count=len(values), over50=sum(t > 50_000_000 for t in values),
                **{f'p{p}':values[math.ceil(len(values)*p/100)-1]/1e6 for p in (50,95,99,100)})


def run(host, region, memory, label, out, index):
    cmd = [sys.executable, '-B', str(HERE/'mixed_tick.py'), '--host', str(host),
           '--region', str(region), '--lanes', '60', '--length', '15', '--single',
           '--lamp-half', '10', '--players', '20', '--mobs', '20', '--drops', '128',
           '--seconds', '23', '--sync', '--fixed-moves', '39', '--move-stride', '22',
           '--memory', str(memory), '--cores', '4', '--phases', '--light-profile']
    p = subprocess.run(cmd, env=os.environ | {'ASTRIUM_LITE':'1','ASTRIUM_LITE_WIRE_DEDUP':'1'},
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=150)
    (out/f'{index}.log').write_bytes(p.stdout)
    if p.returncode:
        raise RuntimeError(p.stdout[-1500:].decode(errors='replace'))
    wd = Path(p.stdout.splitlines()[0].decode().strip())
    d = json.loads((wd/'result.json').read_bytes())
    assert d['frames']==400 and d['lamp_counts']==dict(half=10,checked=23940,lit=16800)
    assert d['limits']['lite'] and d['limits']['cores']==4 and d['limits']['memory_limit_mib']==memory
    assert d['wire_dedup_requested'] and d['entity_health_updates']==8000 and d['aged_samples']==51072
    assert len(d['players'])==20 and all(x['blocks']==880 and x['moves']==39 and x['move_packets']==741
                                       and x['compression_threshold']==256 for x in d['players'])
    assert len(d['moves_by_receiver'])==20 and all(len(x)==19 and set(x.values())=={39} for x in d['moves_by_receiver'].values())
    assert len(d['block_streams'])==20 and len(set(d['block_streams']))==1
    lights=list(d['light_by_receiver'].values())
    assert len(lights)==20 and all(x==lights[0] for x in lights)
    f=lights[0]
    assert len(f)==800 and len({tuple(x[:2]) for x in f[:20]})==20
    assert all([x[:2] for x in f[i:i+20]]==[x[:2] for x in f[:20]] for i in range(0,len(f),20))
    # First publish may differ from deltas. Verify every later edge against the same polarity.
    for i in range(3,40):
        assert f[20*i:20*(i+1)]==f[20*(i-2):20*(i-1)], (wd.name,i)
    assert f[20:40]!=f[40:60]
    sig={k:d[k] for k in ('state_hash','writes','evals','aged_samples','entity_health_updates','lamp_counts')}
    sig.update(block_stream=d['block_streams'][0], light_sha256=hashlib.sha256(json.dumps(f,separators=(',',':')).encode()).hexdigest(),
               first_off_on=f[:60], plugin=d['sha256']['mixed_tick.dll'])
    raw=(wd/'host.log').read_bytes()
    assert re.findall(rb'\[lite\] workers=(\d+)',raw)==[b'2']
    logs=re.findall(rb'\[lightprop\] tick=\d+ [^\r\n]+',raw)
    profiles=[{k:float(v) for k,v in re.findall(r'(\w+)=([0-9.]+)',line.decode())} for line in logs]
    on=set(range(101,500,20));off=set(range(115,500,20))
    assert [r['tick'] for r in profiles]==sorted(on|off), (wd.name,len(logs))
    for i,r in enumerate(profiles):
        assert r['changes']==60 and r['sent']==400 and r['failed']==0 and r['full']==20*(i+1)
        assert r['payload_bytes']==sum(x[2] for x in f[i*20:i*20+20])
    with (wd/'ticks.csv').open(newline='') as csvfile:
        ticks=[{k:int(v) for k,v in r.items()} for r in csv.DictReader(csvfile) if int(r['tick'])>=100]
    assert [r['tick'] for r in ticks]==list(range(100,500))
    row={k:d[k] for k in ('sha256','limits','work_ms','over50','tps','peak_rss_mib','steady_io')}
    row.update(label=label,run=wd.name,workers=2,profiles=profiles,ticks=ticks)
    row['groups']={k:summarize(t['work_ns'] for t in ticks if t['tick'] in ids)
                   for k,ids in [('on',on),('off',off),('other',set(range(100,500))-on-off)]}
    print(wd.name,label,memory,row['tps'],row['limits']['peak_commit_mib'],row['groups'],flush=True)
    return sig,row


def main():
    if not __debug__:
        raise RuntimeError('Assertions required')
    p=argparse.ArgumentParser(description=__doc__)
    for arg in ('old','new','region'):
        p.add_argument(arg,type=Path)
    p.add_argument('--low-memory',action='store_true',help='Also repeat the new build under 256 MiB')
    args=p.parse_args()
    out=Path(tempfile.mkdtemp(dir=HERE.parents[1]/'build',prefix='lamp-cycles-'))
    print(out,flush=True)
    result={'runs':[]}
    tests=[('old',1024),('new',1024),('new',1024),('old',1024)]
    if args.low_memory:
        tests.append(('new',256))
    hashes={}
    for i,(label,memory) in enumerate(tests):
        sig,row=run(getattr(args,label).resolve(strict=True),args.region.resolve(strict=True),memory,label,out,i)
        ref=result.setdefault('signature',sig)
        assert sig==ref,[k for k in sig if sig[k]!=ref[k]]
        assert hashes.setdefault(label,row['sha256'])==row['sha256']
        result['runs'].append(row)
        (out/'results.json').write_text(json.dumps(result,separators=(',',':')),encoding='utf8')
    assert hashes['old']!=hashes['new']


if __name__=='__main__':
    main()
