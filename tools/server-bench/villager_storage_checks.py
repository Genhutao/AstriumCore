"""Check village save migration and reject malformed ledgers via the native storage ABI."""
from __future__ import annotations

import argparse
import ctypes as ct
from pathlib import Path
import struct
import tempfile
import zlib

from potion_storage_checks import world_file


def profile(identity=1, kind=2, job=5, level=1, xp=0, restocks=0, day=-1, cooldown=0,
            station=(6,89,-8), bed=(6,89,-10), book=b'', length=None):
    # MCMOB14 effect flags, then the private MCMOB15 villager extension.
    n=len(book) if length is None else length
    return b'\0'+struct.pack('<QBBBiiqqiiiiiiI',identity,kind,job,level,xp,restocks,day,cooldown,
                             *station,*bed,n)+book


def villagers(*rows, last=4, houses=((0,-1,3),), dim=0, origin=8, name=b'villager',
              kind=139, count=None, tail=b''):
    data=bytearray(world_file(b'MCMOB15\n',*rows,species=(name,kind,20.,origin))[:-4])
    struct.pack_into('<i',data,8,dim)
    data.extend(struct.pack('<QI',last,len(houses) if count is None else count))
    for x,z,mask in houses:
        data.extend(struct.pack('<iiB',x,z,mask))
    data.extend(tail)
    return bytes(data)+struct.pack('<I',zlib.crc32(data))


def check(library:Path,out:Path):
    lib=ct.CDLL(str(library.resolve(strict=True)))
    lib.mc_store_create.argtypes,lib.mc_store_create.restype=[],ct.c_void_p
    lib.mc_store_destroy.argtypes,lib.mc_store_destroy.restype=[ct.c_void_p],None
    lib.mc_mobs_init.argtypes,lib.mc_mobs_init.restype=[ct.c_void_p],ct.c_int
    lib.mc_mobs_shutdown.argtypes,lib.mc_mobs_shutdown.restype=[],None
    for operation in (lib.mc_mobs_load,lib.mc_mobs_save):
        operation.argtypes,operation.restype=[ct.c_char_p],ct.c_int
    full=bytes(range(256))*1024
    absent=(0,-4096,0)
    good={
        'resident':(1,villagers(profile())),
        'market':(2,villagers(profile(book=full,level=5,xp=789,restocks=2,day=112,cooldown=8200),
                              profile(2,6,14,bed=(8,89,-10),station=(8,89,-8),book=b'\xff\x00'))),
        'ledger_only':(0,villagers(houses=((-34,191,1),(0,0,3),(1875000,-1875000,2)))),
        'reserved_only':(0,villagers(houses=())),
        'summoned':(1,villagers(profile(job=0,bed=absent,station=absent),origin=2,houses=())),
        'max_identity':(1,villagers(profile(2**62-1),last=2**62-1)),
    }
    bad={
        'origin_old':world_file(b'MCMOB14\n',b'\x00',species=(b'villager',139,20.,8)),
        'wrong_kind':villagers(profile(),kind=30),
        'wrong_name':villagers(profile(),name=b'cow'),
        'wrong_origin':villagers(b'\0',name=b'cow',kind=30),
        'wrong_dimension':villagers(profile(),dim=1),
        'missing_profile':villagers(b'\0'),
        'duplicate_identity':villagers(profile(3),profile(3)),
        'unallocated':villagers(profile(5)),
        'identity_overflow':villagers(profile(2**62),last=2**62),
        'bad_ledger_id':villagers(last=2**64-1),
        'duplicate_house':villagers(houses=((1,1,1),(1,1,2))),
        'empty_claim':villagers(houses=((1,1,0),)),
        'extra_slot':villagers(houses=((1,1,4),)),
        'house_x':villagers(houses=((-1875001,1,1),)),
        'house_z':villagers(houses=((1,1875001,1),)),
        'house_count_limit':villagers(count=131073),
        'short_houses':villagers(count=2),
        'trailing':villagers(profile(),tail=b'\0'),
        'crc_error':villagers(profile())[:-4]+bytes(4),
    }
    for name,params in {
        'identity_zero':dict(identity=0),'type':dict(kind=7),'job':dict(job=15),
        'level_low':dict(level=0),'level_high':dict(level=6),'negative_xp':dict(xp=-1),
        'negative_restocks':dict(restocks=-1),'bad_day':dict(day=-2),'bad_timer':dict(cooldown=-1),
        'station_range':dict(station=(30000001,311,0)),'station_high':dict(station=(1,320,1)),
        'bed_low':dict(bed=(1,-65,1)),'bed_incomplete':dict(bed=(1,-4096,0)),
        'short_payload':dict(length=32),'large_payload':dict(book=full+b'!'),
        'length_wrap':dict(length=0xffffffff)
    }.items():
        bad[name]=villagers(profile(**params))
    out.mkdir(exist_ok=True,parents=True)
    store=lib.mc_store_create()
    assert store,'store'
    try:
        with tempfile.TemporaryDirectory(prefix='villager-storage-',dir=out.resolve()) as temp:
            root=temp.encode('utf8')
            path=Path(temp)/'mobs.dat'
            for name,(count,data) in [*good.items(),*((k,(-1,v)) for k,v in bad.items())]:
                assert lib.mc_mobs_init(store)==0
                path.write_bytes(data)
                loaded=lib.mc_mobs_load(root)
                assert loaded==count,(name,'read',loaded,count)
                saved=lib.mc_mobs_save(root)
                assert saved==count and path.read_bytes()==data,(name,'save',saved,count)
            old=world_file(b'MCMOB14\n',b'\0',species=(b'villager',139,20.,2))
            path.write_bytes(old)
            # A command villager in an unloaded chunk still gets a single,
            # durable identity. Re-save before any chunk has become live.
            for attempt in range(2):
                assert lib.mc_mobs_init(store)==0 and lib.mc_mobs_load(root)==1
                assert lib.mc_mobs_save(root)==1
                saved=path.read_bytes()
                assert saved.startswith(b'MCMOB15\n') and len(saved)>len(old)
                if not attempt:
                    migrated=saved
                assert saved==migrated
    finally:
        lib.mc_mobs_shutdown()
        lib.mc_store_destroy(store)
    print('PASS',len(good),'villager round trips,',len(bad),'rejected untouched, 1 legacy migration')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--library',type=Path,required=True)
    parser.add_argument('--out',type=Path,default=Path('build'))
    args=parser.parse_args()
    check(args.library,args.out)
