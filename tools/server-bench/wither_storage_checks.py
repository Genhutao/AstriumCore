"""Round-trip charged withers and enforce MCMOB16 record and migration boundaries."""
from __future__ import annotations

import argparse
import ctypes as ct
from pathlib import Path
import struct
import tempfile
import zlib

from potion_storage_checks import world_file


def fixture(ticks=220, portal=0, name=b'wither', kind=145, health=100., origin=9,
            version=b'MCMOB16\n', dim=0, truncate=0, trailing=b''):
    data=bytearray(world_file(version,b'\0',species=(name,kind,health,origin))[:-4])
    struct.pack_into('<i',data,8,dim)
    if version == b'MCMOB16\n' and name == b'wither':
        data.extend(struct.pack('<iB',ticks,portal))
    data.extend(struct.pack('<QI',0,0))
    if truncate:
        del data[-truncate:]
    data.extend(trailing)
    return bytes(data)+struct.pack('<I',zlib.crc32(data))


def star_file(items):
    rows=b''.join(struct.pack('>8i8d',0,item,1,0,age,flags,0,0,0.,2.,0.,5.,0.,0.,0.,0.)
                  for item,age,flags in items)
    return b'ASTDROP\x02'+struct.pack('>iiI',774,len(items),zlib.crc32(rows))+rows


def star_timers(lib, store, root, path):
    for operation in (lib.mc_itemdrop_storage_load,lib.mc_itemdrop_storage_save):
        operation.argtypes,operation.restype=[ct.c_char_p],ct.c_int
    lib.mc_itemdrop_tick.argtypes,lib.mc_itemdrop_tick.restype=[ct.c_void_p,ct.c_double],ct.c_int
    # These invalid records have valid file CRCs. Preserve the whole rejected save.
    for row in ((1240,6000,0),(1240,12000,32),(1,50,32),(1240,1,64)):
        original=star_file([row])
        path.write_bytes(original)
        assert lib.mc_itemdrop_storage_load(root)==-1,('invalid reward clock',row)
        assert lib.mc_itemdrop_storage_save(root)==-1 and path.read_bytes()==original,('corrupt save',row)
    # A normal star and the reward share the column but not a deadline. Never
    # merge the two before their independent timeout checks. No attached store
    # is the native single-world test path. An attached cold chunk pauses both.
    rows=[(1240,5980,0),(1240,5980,32),(1240,11999,32)]
    original=star_file(rows)
    path.write_bytes(original)
    assert lib.mc_itemdrop_storage_load(root)==3
    assert lib.mc_itemdrop_tick(store,.05)==3
    assert lib.mc_itemdrop_storage_save(root)==3 and path.read_bytes()==original
    for step in range(20):
        count=lib.mc_itemdrop_tick(None,.05)
        assert count==(2 if step<19 else 1),('reward deadline',step,count)
    assert lib.mc_itemdrop_storage_save(root)==1
    saved=path.read_bytes()
    assert struct.unpack_from('>8i',saved,20)==(0,1240,1,0,6000,32,0,0)
    print('PASS Wither reward clock, ordinary star, cold chunk, merge isolation and 4 rejected files')


def check(library:Path,out:Path):
    lib=ct.CDLL(str(library.resolve(strict=True)))
    lib.mc_store_create.argtypes,lib.mc_store_create.restype=[],ct.c_void_p
    lib.mc_store_destroy.argtypes,lib.mc_store_destroy.restype=[ct.c_void_p],None
    lib.mc_mobs_init.argtypes,lib.mc_mobs_init.restype=[ct.c_void_p],ct.c_int
    lib.mc_mobs_shutdown.argtypes,lib.mc_mobs_shutdown.restype=[],None
    for operation in (lib.mc_mobs_load,lib.mc_mobs_save):
        operation.argtypes,operation.restype=[ct.c_char_p],ct.c_int
    good={'ritual':fixture(),'finished':fixture(0,health=300.),
          'maximum':fixture(2147483647,1),'plugin':fixture(0,1,origin=2)}
    bad={'negative':fixture(-1),'portal':fixture(portal=2),'wrong_id':fixture(kind=146),
         'overheal':fixture(health=300.5),'zero':fixture(health=0.),'not_finite':fixture(health=float('nan')),
         'bad_reason':fixture(origin=10),'fake_reason':fixture(origin=9,name=b'cow',kind=30),
         'wrong_name':fixture(name=b'cow',origin=2),'short':fixture(truncate=13),
         'trailing':fixture(trailing=b'\0'),'crc':fixture()[:-4]+bytes(4),
         'old_origin':fixture(version=b'MCMOB15\n'),'wrong_dim':fixture(dim=1)}
    out.mkdir(exist_ok=True,parents=True)
    store=lib.mc_store_create()
    assert store,'store'
    try:
        with tempfile.TemporaryDirectory(prefix='wither-storage-',dir=out.resolve()) as directory:
            root=directory.encode('utf8')
            path=Path(directory)/'mobs.dat'
            for name,data in {**good,**bad}.items():
                expected=1 if name in good else -1
                assert lib.mc_mobs_init(store)==0
                path.write_bytes(data)
                observed=lib.mc_mobs_load(root)
                assert observed==expected,(name,'load',observed,expected)
                observed=lib.mc_mobs_save(root)
                assert observed==expected and path.read_bytes()==data,(name,'save',observed,expected)
            # Unmodified command summons should not force a new format.
            path.write_bytes(fixture(version=b'MCMOB15\n',origin=2))
            for pass_number in range(2):
                assert lib.mc_mobs_init(store)==0 and lib.mc_mobs_load(root)==1
                assert lib.mc_mobs_save(root)==1
                saved=path.read_bytes()
                if not pass_number:
                    migrated=saved
                assert migrated==saved and b'wither' in saved and not saved.startswith(b'MCMOB16\n')
            star_timers(lib,store,root,Path(directory)/'item-drops.dat')
    finally:
        lib.mc_mobs_shutdown()
        lib.mc_store_destroy(store)
    print('PASS',len(good),'wither round trips,',len(bad),'rejected untouched, 1 legacy migration')


if __name__ == '__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--library',type=Path,required=True)
    parser.add_argument('--out',type=Path,default=Path('build'))
    args=parser.parse_args()
    check(args.library,args.out)
