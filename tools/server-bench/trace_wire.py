"""Replay a single-source wire through the native rules and verify the FIFO from observer events."""
import argparse
from collections import Counter, deque
import ctypes as c
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import tempfile
from bench_palette import Stats

P, I, U, L = c.c_void_p, c.c_int, c.c_uint32, c.c_uint64
Get = c.CFUNCTYPE(U, P, I, I, I)
Set = c.CFUNCTYPE(I, P, I, I, I, U)
Observer = c.CFUNCTYPE(None, P, I, I, I, U, U)


class Interface(c.Structure):
    _fields_ = [('ctx',P), ('get',Get), ('put',Set)]


class Counts(c.Structure):
    _fields_ = [(k,L) for k in ('notified','applied','scheduled','dropped')] + [('pending',U)]


def replay(events, source, limit):
    pending = deque()
    seen = set()
    visits = Counter()
    rejected = []
    high = 0
    def notify(x,y,z):
        for coord in ((x+1,y,z),(x-1,y,z),(x,y+1,z),(x,y-1,z),(x,y,z+1),(x,y,z-1)):
            if coord not in seen:
                pending.append(coord)
                seen.add(coord)
    for pos in source:
        notify(*pos)
    cursor = 0
    while pending:
        high = max(high,len(pending))
        pos = pending.popleft()
        seen.remove(pos)
        visits[pos] += 1
        if visits[pos] > limit:
            rejected.append([*pos,visits[pos]])
            continue
        x,y,z,old,new = events[cursor]
        cursor += 1
        if pos != (x,y,z):
            raise ValueError((cursor,pos,(x,y,z)))
        if old != new:
            notify(*pos)
    assert cursor == len(events)
    return dict(peak_fifo=high, distinct=len(visits), observed=cursor, rejected=rejected,
                max_visits=max(visits.values()))


def run(dll, folder, n, capacity, echo):
    def bind(name,ret,*args):
        fn=getattr(dll,'mc_'+name)
        fn.restype,fn.argtypes=ret,args
        return fn
    create=bind('store_create',P)
    free=bind('store_destroy',None,P)
    load=bind('store_load_region',I,P,c.c_char_p,I,I,I,I,c.POINTER(Stats))
    get=Get(('mc_store_get',dll))
    put=Set(('mc_store_apply_silent',dll))
    block=bind('reg_find_block',I,c.c_char_p)
    default=bind('reg_block_default_state',U,U)
    show=bind('reg_state_string',I,U,c.c_char_p,c.c_size_t)
    init=bind('world_updates_init',I,U)
    stop=bind('world_updates_shutdown',None)
    torch=bind('world_updates_install_torch_support_rule',I,P)
    install=bind('redstone_install',I,P)
    notify=bind('world_updates_notify',I,I,I,I,U,U)
    tick=bind('world_updates_tick',U,L,c.POINTER(Interface),Observer,P)
    counts=bind('world_updates_stats',None,c.POINTER(Counts))
    events=[]
    @Observer
    def record(_,x,y,z,old,new):
        events.append((x,y,z,old,new))
    store=create()
    if not store:raise MemoryError('store')
    def name(x):
        buf=c.create_string_buffer(512)
        size=show(get(store,x,96,1),buf,len(buf))
        assert 0 < size < len(buf)
        return buf.value.decode()
    try:
        st=Stats()
        if load(store,os.fsencode(folder),0,0,4,4,c.byref(st)) or not st.chunks:raise ValueError(st.error)
        if init(capacity) or torch(store)<0 or install(store):raise RuntimeError('could not install rules')
        iface=Interface(store,get,put)
        wire,lamp,stone,source=[default(block(b)) for b in (b'redstone_wire',b'redstone_lamp',b'stone',b'redstone_block')]
        for x in range(1,n+3):
            if not put(store,x,95,1,stone) or not put(store,x,96,1,0 if x==1 else (lamp if x==n+2 else wire)):
                raise RuntimeError('fixture setup')
        result=dict(length=n,capacity=capacity,echo=echo,ticks=[])
        for t in range(7):
            before,after=Counts(),Counts()
            counts(c.byref(before))
            # Reproduce host_light_flush after previous engine writes and before plugin input.
            seeds=[]
            if echo != 'none':
                for x,y,z,old,new in events:
                    if old!=new and (echo == 'all' or (x,y,z) == (n+2,96,1)):
                        assert notify(x,y,z,old,new)>=0
                        seeds.append((x,y,z))
            events.clear()
            if t < 2:
                old,new=(0,source) if t==0 else (source,0)
                if not put(store,1,96,1,new) or notify(1,96,1,old,new)<0:raise RuntimeError('source toggle')
                seeds.append((1,96,1))
            writes=tick(t,c.byref(iface),record,None)
            counts(c.byref(after))
            powers=[int(re.search(r'power=(\d+)',name(x))[1]) for x in range(2,n+2)]
            lit='lit=true' in name(n+2)
            row=dict(tick=t,writes=writes,powers=powers,lit=lit,pending=after.pending,
                     drops=after.dropped-before.dropped,scheduled=after.scheduled-before.scheduled)
            if t<2:
                row.update(replay(events,seeds,8))
                assert len(row['rejected'])==row['drops'] and row['peak_fifo']<capacity
                assert after.notified-before.notified==len(events)+row['drops']
            result['ticks'].append(row)
        return result
    finally:
        stop()
        free(store)


def main():
    if not __debug__:raise RuntimeError('Run without -O so all checks execute')
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('bridge',type=Path)
    parser.add_argument('region',type=Path)
    parser.add_argument('--out',type=Path)
    args=parser.parse_args()
    dll=c.CDLL(str(args.bridge.resolve(strict=True)))
    report={'bridge_sha256':hashlib.sha256(args.bridge.read_bytes()).hexdigest(),'results':[]}
    with tempfile.TemporaryDirectory() as folder:
        shutil.copy2(args.region/'r.0.0.mca',folder)
        for echo in ('none','all','lamp'):
            for capacity in (4096,16384):
                for n in range(2,16):
                    r=run(dll,folder,n,capacity,echo)
                    first,off,*rest=r['ticks']
                    assert first['powers']==list(range(15,15-n,-1)) and first['lit']
                    assert all(t['powers']==[0]*n for t in [off,*rest])
                    assert [int(t['lit']) for t in r['ticks']]==[1,1,1,1,1,0,0]
                    # Negative controls: all changes replayed, and only the lamp replayed.
                    expected_drops = 6 if echo=='all' else int(echo=='lamp' and n==2)
                    assert [t['drops'] for t in r['ticks']]==[0,expected_drops,0,0,0,0,0],r
                    if n==15:
                        print('echo',echo,capacity,n,'drops',off['drops'],'off',off['powers'],'lamp', [int(t['lit']) for t in r['ticks']], 'peak',off['peak_fifo'])
                    if n==15:print(off['rejected'])
                    if capacity==16384:assert r['ticks']==report['results'][-14]['ticks']
                    report['results'].append(r)
    if args.out:
        with args.out.open('x',encoding='utf8') as out:json.dump(report,out,indent=2)


if __name__=='__main__':main()
