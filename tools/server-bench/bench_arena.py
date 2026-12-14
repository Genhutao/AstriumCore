"""Measure retained private memory of long-lived native decoders (Windows x64)."""
import argparse
import concurrent.futures
import ctypes as c
import hashlib
import json
import os
from pathlib import Path
import statistics
import struct
import subprocess
import sys
import tempfile
import threading
import time
import zlib

import psutil
from bench_palette import Stats, synthetic


def make_inputs(root):
    # Keep the same sections. Add a valid, ignored root ByteArray to a single chunk.
    small = root/'small'
    small.mkdir()
    synthetic(small)
    raw = (small/'r.0.0.mca').read_bytes()
    offset = (struct.unpack_from('>I',raw)[0] >> 8)*4096
    n = struct.unpack_from('>I',raw,offset)[0]
    nbt = zlib.decompress(raw[offset+5:offset+4+n])
    size = 3*1024*1024
    padded = nbt[:-1]+b'\x07\x00\x03pad'+struct.pack('>I',size)+bytes(size)+b'\0'
    for name, data in [('large',padded), ('invalid',padded[:-1])]:
        folder = root/name
        folder.mkdir()
        body = b'\x02'+zlib.compress(data)
        record = struct.pack('>I',len(body))+body
        count = (len(record)+4095)//4096
        header = struct.pack('>I',(2 << 8)|count).ljust(8192,b'\0')
        (folder/'r.0.0.mca').write_bytes(header+record.ljust(4096*count,b'\0'))


def measure(lib, root):
    mod = c.CDLL(str(lib.resolve(strict=True)))
    create = mod.mc_store_create
    create.restype = c.c_void_p
    destroy = mod.mc_store_destroy
    destroy.argtypes = [c.c_void_p]
    destroy.restype = None
    load = mod.mc_store_load_region
    load.argtypes = [c.c_void_p,c.c_char_p,c.c_int,c.c_int,c.c_int,c.c_int,c.POINTER(Stats)]
    section = mod.mc_store_section_ptr
    section.argtypes = [c.c_void_p,c.c_int,c.c_int,c.c_int]
    section.restype = c.c_void_p
    proc = psutil.Process()
    barrier = threading.Barrier(4,timeout=15)
    def worker(kind,count):
        path = os.fsencode(root/kind)
        times = []
        signature = None
        barrier.wait()
        for _ in range(count):
            store = create()
            if not store:
                raise MemoryError('store')
            try:
                stats = Stats()
                start = time.perf_counter_ns()
                rc = load(store,path,0,0,1,1,c.byref(stats))
                times.append((time.perf_counter_ns()-start)/1e6)
                if kind == 'invalid':
                    if not rc or not stats.error:
                        raise ValueError('invalid chunk accepted')
                    sig = stats.error.decode()
                else:
                    if rc or stats.chunks != 1 or stats.used != 7 or not stats.unknown:
                        raise ValueError((rc,stats.error,stats.chunks,stats.used,stats.unknown))
                    h = hashlib.sha256()
                    for sy in range(24):
                        ptr = section(store,0,0,sy)
                        h.update(b'+'+c.string_at(ptr,8192) if ptr else b'-')
                    sig = [h.hexdigest(),stats.written,stats.unknown]
                if signature is None:
                    signature = sig
                if signature != sig:
                    raise ValueError('unstable decode')
            finally:
                destroy(store)
        return signature,times,threading.get_native_id()
    results = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        for kind,count in [('small',20),('large',100),('small',7),('small',1),('small',8),
                           ('large',1),('invalid',1),('small',16)]:
            run = [future.result() for future in [pool.submit(worker,kind,count) for _ in range(4)]]
            ids = sorted(r[2] for r in run)
            if len(set(ids)) != 4 or (results and ids != results[0]['ids']):
                raise RuntimeError('thread replacement')
            samples = [ms for _,times,_ in run for ms in times]
            if any(sig != run[0][0] for sig,_,_ in run):
                raise RuntimeError('different worker signatures')
            mem = proc.memory_info()
            results.append(dict(kind=kind,per_thread=count,private_mib=mem.private/2**20,
                                rss_mib=mem.rss/2**20,p50_ms=statistics.median(samples),
                                signature=run[0][0],ids=ids))
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('libs',nargs='+',type=Path)
    parser.add_argument('--child',type=Path)
    args = parser.parse_args()
    if args.child:
        print('RESULT '+json.dumps(measure(args.libs[0],args.child)))
        return
    if sys.platform != 'win32':
        parser.error('Windows private commit counter required')
    out = Path(__file__).resolve().parents[2]/'build'
    out.mkdir(exist_ok=True)
    root = Path(tempfile.mkdtemp(dir=out,prefix='arena-'))
    print(root,flush=True)
    make_inputs(root)
    data = []
    expected = {}
    for lite in ('1','0'):
        for lib in args.libs+args.libs[::-1]:
            cmd = [sys.executable,'-B',str(Path(__file__).resolve()),str(lib.resolve()),'--child',str(root)]
            proc = subprocess.run(cmd,cwd=root,env=os.environ|{'ASTRIUM_LITE':lite},
                                  stdout=subprocess.PIPE,timeout=90,check=True)
            rows = json.loads(next(x[7:] for x in proc.stdout.splitlines() if x.startswith(b'RESULT ')))
            for r in rows:
                key = r['kind']=='invalid'
                if expected.setdefault(key,r['signature']) != r['signature']:
                    raise ValueError('incorrect states or parse error')
            print(lite,lib,'private MiB',*[round(r['private_mib'],2) for r in rows],
                  'large P50',round(rows[1]['p50_ms'],3),flush=True)
            data.append(dict(lite=lite,lib=str(lib),sha256=hashlib.sha256(lib.read_bytes()).hexdigest(),stages=rows))
    (root/'results.json').write_text(json.dumps(data,indent=2))


if __name__=='__main__':
    main()
