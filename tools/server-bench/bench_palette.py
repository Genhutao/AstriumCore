"""Isolated native store decoder benchmark: compare all slots, stats and data across processes."""
import argparse
import ctypes as c
import hashlib
import json
import math
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import zlib


class Stats(c.Structure):
    _fields_ = [(n,c.c_uint64) for n in ('chunks','sections','bytes','written','unknown')] + [
        ('error',c.c_char*256),('populated',c.c_uint64),('used',c.c_uint64)]


def synthetic(folder):
    def string(s):
        b=s.encode('utf8'); return struct.pack('>H',len(b))+b
    def tag(t,key,value):
        return bytes([t])+string(key)+value
    def block(name, prop=None):
        b=tag(8,'Name',string('minecraft:'+name))
        if prop is not None:
            b+=tag(10,'Properties',tag(8,'axis',string(prop))+b'\0')
        return b+b'\0'
    header=bytearray(8192); data=bytearray()
    for z in range(4):
        for x in range(4):
            sections=[]
            for i in range(8):
                pal=[block('stone'),block('air'),block('oak_log','x' if i%2 else 'y'),
                     block('oak_log','z'),block('bench_unknown'),block('dirt')]
                if i==6:pal=[block('air')]
                if i==7:pal=[block('stone')]
                states=tag(9,'palette',struct.pack('>Bi',10,len(pal))+b''.join(pal))
                if len(pal)>1:
                    # Vary runs and mix a bad palette index (existing decoder falls back to entry zero).
                    indices=[((j//(1<<x)+z)%7) for j in range(4096)]
                    words=[sum(indices[j+k]<<(4*k) for k in range(16)) for j in range(0,4096,16)]
                    states+=tag(12,'data',struct.pack('>i256Q',256,*words))
                sections.append(tag(1,'Y',struct.pack('b',i-4))+tag(10,'block_states',states+b'\0')+b'\0')
            chunk=tag(10,'',tag(3,'DataVersion',struct.pack('>i',4671))+tag(3,'xPos',struct.pack('>i',x))+
                      tag(3,'zPos',struct.pack('>i',z))+tag(8,'Status',string('minecraft:full'))+
                      tag(9,'sections',struct.pack('>Bi',10,len(sections))+b''.join(sections))+b'\0')
            body=b'\x02'+zlib.compress(chunk); record=struct.pack('>I',len(body))+body
            sectors=(len(record)+4095)//4096
            struct.pack_into('>I',header,4*(32*z+x),((2+len(data)//4096)<<8)|sectors)
            data+=record.ljust(sectors*4096,b'\0')
    (folder/'r.0.0.mca').write_bytes(header+data)


def callback_digest(dll,path,nested_path=None):
    """Exercise the original C visitor outside timed samples, including its error path."""
    props=c.POINTER(c.c_char_p)
    callback=c.CFUNCTYPE(None,c.c_void_p,c.c_int,c.c_int,c.c_int,c.c_uint32,props,props,c.c_uint32)
    class AnvilStats(c.Structure):
        _fields_=[('counts',c.c_uint64*5),('max_state',c.c_uint32),('bedrock',c.c_uint32),('error',c.c_char*256)]
    visit=dll.anvil_visit_chunk
    visit.restype=c.c_int
    visit.argtypes=[c.c_char_p,c.c_int,c.c_int,callback,c.c_void_p,c.POINTER(AnvilStats)]
    h=hashlib.sha256();calls=0;errors=[];st=AnvilStats();inner_calls=0
    @callback
    def inner(*args):
        nonlocal inner_calls
        inner_calls+=1
    @callback
    def record(user,x,y,z,idx,keys,vals,n):
        nonlocal calls
        try:
            if user!=123:raise ValueError('callback context')
            if nested_path and n and not inner_calls:
                nested=AnvilStats()
                if visit(nested_path,0,0,inner,456,c.byref(nested)) or not inner_calls:
                    raise ValueError('nested visitor failed')
            h.update(struct.pack('<iiiII',x,y,z,idx,n))
            for i in range(n):h.update(keys[i]+b'\0'+vals[i]+b'\0')
            calls+=1
        except Exception as exc:
            errors.append(exc)
    if visit(path,0,0,callback(),None,c.byref(st))!=1 or st.error!=b'invalid argument':
        raise RuntimeError('null callback was not rejected')
    if visit(path,0,0,record,123,c.byref(st)) or errors or not calls:
        raise RuntimeError((st.error,errors[:1],calls))
    if nested_path and not inner_calls:
        raise RuntimeError('fixture never invoked the nested visitor')
    return [calls,h.hexdigest(),list(st.counts),st.max_state,st.bedrock]


def measure(lib,folder,repeats):
    dll=c.CDLL(str(lib.resolve(strict=True)))
    def fn(name,result,*args):
        f=getattr(dll,'mc_store_'+name);f.restype=result;f.argtypes=args;return f
    create=fn('create',c.c_void_p);destroy=fn('destroy',None,c.c_void_p)
    load=fn('load_region',c.c_int,c.c_void_p,c.c_char_p,*([c.c_int]*4),c.POINTER(Stats))
    section=fn('section_ptr',c.c_void_p,c.c_void_p,c.c_int,c.c_int,c.c_int)
    times=[];ref=None;path=os.fsencode(folder.resolve())
    for trial in range(repeats+3):
        store=create(); st=Stats()
        if not store:raise MemoryError('store')
        try:
            start=time.perf_counter_ns();rc=load(store,path,0,0,4,4,c.byref(st));elapsed=time.perf_counter_ns()-start
            if rc or not st.chunks or not st.written:raise RuntimeError((rc,st.error,st.chunks,st.written))
            h=hashlib.sha256()
            for x in range(4):
                for z in range(4):
                    for sy in range(24):
                        ptr=section(store,x,z,sy)
                        h.update(b'+'+c.string_at(ptr,8192) if ptr else b'-')
            sig=[h.hexdigest()]+[getattr(st,n) for n,_ in Stats._fields_ if n!='error']
            if ref is None:ref=sig
            if ref!=sig:raise RuntimeError('unstable store')
            if trial>=3:times.append(elapsed/1e6)
        finally:destroy(store)
    return dict(signature=ref+[callback_digest(dll,path)],ms=times)


def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('region',type=Path);p.add_argument('libs',type=Path,nargs='+')
    p.add_argument('--repeats',type=int,default=31);p.add_argument('--child',action='store_true');a=p.parse_args()
    if a.child:
        print('RESULT '+json.dumps(measure(a.libs[0],a.region,a.repeats)));return
    if not 1<=len(a.libs)<=2 or a.repeats<1:p.error('one or two bridge builds and positive repeats required')
    out=Path(__file__).resolve().parents[2]/'build';out.mkdir(exist_ok=True)
    wd=Path(tempfile.mkdtemp(dir=out,prefix='palette-'));print(wd,flush=True)
    for name in ('world','mixed','oversized'):
        folder=wd/name;folder.mkdir()
        if name=='world':shutil.copy2(a.region/'r.0.0.mca',folder)
        elif name=='mixed':synthetic(folder)
        else:
            # Only add unused sectors to the disposable file. Preserve all location entries.
            target=folder/'r.0.0.mca'
            shutil.copyfile(wd/'mixed'/target.name,target)
            with target.open('ab') as f:f.truncate(5*1024*1024)
        results=[]
        if name!='oversized':ref=None
        for lib in a.libs+a.libs[::-1]:
            cmd=[sys.executable,'-B',str(Path(__file__).resolve()),str(folder),str(lib.resolve()),'--repeats',str(a.repeats),'--child']
            proc=subprocess.run(cmd,cwd=wd,env=os.environ|{'ASTRIUM_LITE':'1'},stdout=subprocess.PIPE,timeout=180,check=True)
            row=json.loads(next(x[7:] for x in proc.stdout.splitlines() if x.startswith(b'RESULT ')))
            if ref is None:ref=row['signature']
            if ref!=row['signature']:raise RuntimeError('store mismatch: '+str(row['signature']))
            if name=='mixed' and (ref[2]!=112 or ref[5]==0):raise RuntimeError('synthetic input not decoded: '+str(ref))
            row['library']=str(lib);row['sha256']=hashlib.sha256(lib.read_bytes()).hexdigest();results.append(row)
            print(name,lib,ref,'P50/95 ms',*[round(sorted(row['ms'])[math.ceil(q*a.repeats)-1],4) for q in (.5,.95)],flush=True)
        (wd/(name+'.json')).write_text(json.dumps(results,indent=2))


if __name__=='__main__':main()
