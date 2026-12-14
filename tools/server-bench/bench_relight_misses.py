"""Fresh-process native full-domain miss tests. Not host tick or constrained RAM measurements."""
import argparse
import ctypes as c
import hashlib
import json
import math
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
from bench_palette import Stats


def measure(bridge, region):
    dll = c.CDLL(str(bridge.resolve(strict=True)))
    P, I, U = c.c_void_p, c.c_int, c.c_uint32
    def fn(name, ret, *params):
        f = getattr(dll, 'mc_'+name)
        f.restype, f.argtypes = ret, params
        return f
    create, destroy = fn('store_create', P), fn('store_destroy', None, P)
    load = fn('store_load_region', I, P, c.c_char_p, I, I, I, I, c.POINTER(Stats))
    put = fn('store_apply_silent', I, P, I, I, I, U)
    find = fn('reg_find_block', I, c.c_char_p)
    default = fn('reg_block_default_state', U, U)
    build = fn('light_domain_build', I, P, P, I, I)
    compute = fn('light_compute', I, P, P, I, I)
    export = fn('light_domain_export', I, P, P)
    readers = [fn('light_'+layer, P, P, I) for layer in ['sky', 'block']]
    make, free = fn('light_create', P), fn('light_destroy', None, P)
    make_dom, release = fn('light_domain_create', P), fn('light_domain_destroy', None, P)
    ids = [find(s) for s in (b'air', b'stone', b'glowstone')]
    assert min(ids) >= 0
    air, stone, glow = [default(i) for i in ids]
    assert len({air, stone, glow}) == 3 and max(air, stone, glow) < 65536
    data = {}
    with tempfile.TemporaryDirectory() as tmp:
        shutil.copy2(region/'r.0.0.mca',tmp)
        store, dom, ref, actual = create(), make_dom(), make(), make()
        try:
            assert store and dom and ref and actual
            stats = Stats()
            assert load(store, os.fsencode(tmp), 0, 0, 4, 4, c.byref(stats)) == 0 and stats.chunks == 16
            def write(x,y,z,v):
                assert put(store,x,y,z,v), (x,y,z,v)
            # A roof keeps the direct sky floor unchanged when only emission changes below it.
            for z in range(2,46):
                for x in range(2,46):
                    write(x,305,z,stone)
            for phase, kinds in [('same-floor',1), ('varied',112), ('over-cap',224)]:
                for z in range(2,46):
                    for x in range(2,46):
                        code = ((x+44*z)*71) % kinds
                        for j in range(8):
                            write(x,280+j,z,stone if (code>>j)&1 else air)
                ns, digests = [], []
                # Distinct binary pattern per rebuild. Sky floor remains 305. Include adjacent chunks.
                for n in range(1,97):
                    for bit in range(7):
                        write(27+bit,185,31,glow if (n>>bit)&1 else stone)
                    start = time.perf_counter_ns()
                    rc = build(dom,store,1,1)
                    ns.append(time.perf_counter_ns()-start)
                    assert rc == 0 and export(dom,actual) == 0 and compute(ref,store,1,1) == 0
                    digest = hashlib.sha256()
                    for read in readers:
                        for si in range(26):
                            a, b = read(ref,si), read(actual,si)
                            assert a and b
                            raw = c.string_at(b,2048)
                            assert raw == c.string_at(a,2048), (phase, n, si)
                            digest.update(raw)
                    digests.append(digest.hexdigest())
                data[phase] = dict(ns=ns, digest=hashlib.sha256(''.join(digests).encode()).hexdigest(),
                                   unique_exports=len(set(digests)))
        finally:
            free(actual); free(ref); release(dom); destroy(store)
    return dict(sha256=hashlib.sha256(bridge.read_bytes()).hexdigest(), data=data)


def main():
    if not __debug__:
        raise RuntimeError('Assertions required')
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('region',type=Path)
    p.add_argument('bridges',nargs='+',type=Path)
    p.add_argument('--out',type=Path,required=True)
    p.add_argument('--child',action='store_true',help=argparse.SUPPRESS)
    args = p.parse_args()
    if args.child:
        assert os.environ.get('ASTRIUM_LITE')=='1' and len(args.bridges)==1
        result = measure(args.bridges[0],args.region)
    else:
        result = dict(region_sha256=hashlib.sha256((args.region/'r.0.0.mca').read_bytes()).hexdigest(),runs=[])
        signature = None
        with tempfile.TemporaryDirectory() as tmp:
            for i, bridge in enumerate(args.bridges + args.bridges[::-1]):
                path = Path(tmp)/f'{i}.json'
                subprocess.run([sys.executable,'-B',__file__,str(args.region),str(bridge),'--child','--out',str(path)],
                               env=os.environ|{'ASTRIUM_LITE':'1'}, check=True, timeout=180)
                row = json.loads(path.read_bytes())
                sig = [v['digest'] for v in row['data'].values()]
                if signature is None:
                    signature = sig
                assert sig == signature
                result['runs'].append(row)
                print(i,bridge,flush=True)
        for bridge in args.bridges:
            sha = hashlib.sha256(bridge.read_bytes()).hexdigest()
            rows = [r for r in result['runs'] if r['sha256']==sha]
            assert len(rows)==2
            for key in rows[0]['data']:
                ns = sorted(v for r in rows for v in r['data'][key]['ns'])
                print(bridge.parent.parent.name,key,'unique exports',rows[0]['data'][key]['unique_exports'],
                      'P50/95/99/max ms', [round(ns[math.ceil(q*len(ns)/100)-1]/1e6,4) for q in (50,95,99,100)])
    with args.out.open('x',encoding='utf8') as f:
        json.dump(result,f,separators=(',',':'))


if __name__=='__main__':
    main()
