"""Compare the first and subsequent 4x4 reads using Windows process I/O counters."""
import ctypes as c
import hashlib
import json
import os
from pathlib import Path
import statistics
import subprocess
import sys
import tempfile
import time

import psutil
from bench_palette import Stats, synthetic


def child(lib, folder):
    dll = c.CDLL(str(lib))
    dll.mc_store_create.restype = c.c_void_p
    dll.mc_store_destroy.argtypes = [c.c_void_p]
    dll.mc_store_destroy.restype = None
    load = dll.mc_store_load_region
    load.argtypes = [c.c_void_p,c.c_char_p,c.c_int,c.c_int,c.c_int,c.c_int,c.POINTER(Stats)]
    proc = psutil.Process()
    path = os.fsencode(folder)
    samples = []
    for _ in range(33):
        store = dll.mc_store_create()
        if not store:
            raise MemoryError('store')
        try:
            st = Stats()
            start = proc.io_counters()
            t = time.perf_counter_ns()
            rc = load(store,path,0,0,4,4,c.byref(st))
            ms = (time.perf_counter_ns()-t)/1e6
            finish = proc.io_counters()
            if rc or (st.chunks,st.used,st.written,st.unknown) not in ((16,112,346390,56148),(16,16,20606,0)):
                raise RuntimeError((rc,st.error,st.chunks,st.used,st.written,st.unknown))
            samples.append([finish.read_count-start.read_count,finish.read_bytes-start.read_bytes,ms])
        finally:
            dll.mc_store_destroy(store)
    print('RESULT '+json.dumps(samples))


def main():
    if sys.platform != 'win32':
        raise RuntimeError('Use Windows for logical read counters')
    lib = Path(sys.argv[1]).resolve(strict=True)
    if len(sys.argv)>2 and sys.argv[2]=='--child':
        child(lib,Path(sys.argv[3]))
        return
    out = Path(__file__).resolve().parents[2]/'build'
    out.mkdir(exist_ok=True)
    folder = Path(tempfile.mkdtemp(dir=out,prefix='record-io-'))
    print(folder,flush=True)
    region = folder/'r.0.0.mca'
    if len(sys.argv)>2:
        import shutil
        shutil.copyfile(Path(sys.argv[2])/region.name,region)
    else:
        synthetic(folder)
    if region.stat().st_size < 5*1024*1024:
        with region.open('ab') as target:
            target.truncate(5*1024*1024)
    result = dict(dll_sha256=hashlib.sha256(lib.read_bytes()).hexdigest(),
                  file_sha256=hashlib.sha256(region.read_bytes()).hexdigest(),
                  columns=['read_count','logical_bytes','elapsed_ms'],runs=[])
    for mode in '0110':
        p = subprocess.run([sys.executable,'-B',str(Path(__file__).resolve()),str(lib),'--child',str(folder)],
                           cwd=folder,env=os.environ|{'ASTRIUM_LITE':mode},check=True,
                           stdout=subprocess.PIPE,timeout=60)
        rows = json.loads(next(line[7:] for line in p.stdout.splitlines() if line.startswith(b'RESULT ')))
        warm = [statistics.median(col) for col in zip(*rows[1:])]
        print('lite',mode,'first',rows[0],'warm median',warm)
        result['runs'].append(dict(lite=mode,samples=rows))
    (folder/'results.json').write_text(json.dumps(result,indent=2))


if __name__=='__main__':
    main()
