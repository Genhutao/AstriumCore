"""Validate Lite record hits, file identity, rewrite, errors, recovery and eviction on disposable copies."""
import ctypes as c
import hashlib
import os
from pathlib import Path
import struct
import sys
import tempfile
import time
import psutil
from bench_palette import Stats, synthetic


def main():
    os.environ['ASTRIUM_LITE']='1'
    dll=c.CDLL(str(Path(sys.argv[1]).resolve(strict=True)))
    dll.mc_store_create.restype=c.c_void_p
    dll.mc_store_destroy.argtypes=[c.c_void_p]
    dll.mc_store_destroy.restype=None
    load=dll.mc_store_load_region
    load.argtypes=[c.c_void_p,c.c_char_p,c.c_int,c.c_int,c.c_int,c.c_int,c.POINTER(Stats)]
    section=dll.mc_store_section_ptr
    section.argtypes=[c.c_void_p,c.c_int,c.c_int,c.c_int]
    section.restype=c.c_void_p
    proc=psutil.Process()
    def read(directory,expected_calls=None,bad=False):
        store=dll.mc_store_create()
        if not store:raise MemoryError('store')
        try:
            st=Stats();before=proc.io_counters().read_count
            rc=load(store,os.fsencode(directory),0,0,1,1,c.byref(st))
            calls=proc.io_counters().read_count-before
            if bad:
                if not rc or not st.error:raise ValueError('bad record accepted')
                return st.error
            if rc or st.used!=7:raise ValueError((st.error,st.used))
            if expected_calls is not None and calls!=expected_calls:
                raise ValueError((directory,calls,expected_calls))
            h=hashlib.sha256()
            for sy in range(24):
                ptr=section(store,0,0,sy)
                h.update(b'+'+c.string_at(ptr,8192) if ptr else b'-')
            return h.hexdigest()
        finally:
            dll.mc_store_destroy(store)
    with tempfile.TemporaryDirectory() as tmp:
        root=Path(tmp);synthetic(root);target=root/'r.0.0.mca'
        image=target.read_bytes();stamp=target.stat().st_mtime_ns
        def install(path,location):
            with path.open('wb') as f:
                f.write(location+image[4:]);f.truncate(5*1024*1024)
            os.utime(path,ns=(stamp,stamp))
        # cacheable_version guards recently written data for 100 ms, or
        # 2 seconds for a whole-second timestamp. A hit is meaningful only
        # after both change and modification timestamps are old enough.
        def settle():
            time.sleep(2.1)

        install(target, image[:4])
        future = time.time_ns() + 60_000_000_000
        os.utime(target, ns=(future, future))
        a = read(root, 3)
        if read(root, 3) != a:
            raise ValueError('untrusted timestamp changed data')

        os.utime(target, ns=(stamp, stamp))
        settle()
        if read(root, 3) != a or read(root, 0) != a:
            raise ValueError('cache hit changed data')

        tmpfile = root / 'replacement'
        install(tmpfile, image[4:8])
        os.replace(tmpfile, target)
        b = read(root, 3)
        if b == a:
            raise ValueError('stale replacement')
        settle()
        if read(root) != b or read(root, 0) != b:
            raise ValueError('replacement did not become cacheable')

        install(target, image[:4])
        if read(root, 3) != a:
            raise ValueError('stale rewrite')
        install(target, struct.pack('>I', 257))
        error = read(root, bad=True)
        install(target, image[:4])
        if read(root, 3) != a:
            raise ValueError('recovery failed')

        # Age the entire fixture batch together before checking exact I/O.
        directories = []
        for i in range(64):
            directory = root / str(i)
            directory.mkdir()
            install(directory / target.name, image[:4])
            directories.append(directory)
        full = root / 'full'
        full.mkdir()
        with (full / target.name).open('wb') as f:
            f.write(image)
            f.truncate(4 * 1024 * 1024)
        other = root / 'other'
        other.mkdir()
        (other / target.name).write_bytes(image)
        settle()
        if read(root) != a or read(root, 0) != a:
            raise ValueError('recovered record did not become cacheable')
        for directory in directories:
            if read(directory, 3) != a:
                raise ValueError('bad collision')
        if read(root, 3) != a or read(root, 0) != a:
            raise ValueError('eviction failed')
        if read(full, 1) != a or read(full, 0) != a:
            raise ValueError('full-image load failed')
        if read(root, 3) != a or read(root, 3) != a:
            raise ValueError('record exceeded shared budget')
        if read(other, 1) != a or read(root, 3) != a or read(root, 0) != a:
            raise ValueError('record cache did not recover after image eviction')
        print('hit, replacement, in-place rewrite, error, recovery, 64-entry eviction, shared budget passed',error)


if __name__=='__main__':
    main()
