"""Compare each exported Lite domain with the independent full light path in the same DLL."""
import argparse
import ctypes as c
import hashlib
import json
import os
from pathlib import Path
import random
import shutil
import tempfile
from bench_palette import Stats


def main():
    if not __debug__:
        raise RuntimeError('Assertions required')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('bridge', type=Path)
    parser.add_argument('region', type=Path)
    parser.add_argument('--out', type=Path)
    args = parser.parse_args()
    if os.environ.get('ASTRIUM_LITE') != '1':
        parser.error('Launch with ASTRIUM_LITE=1 in a new process')
    dll = c.CDLL(str(args.bridge.resolve(strict=True)))
    P, I, U = c.c_void_p, c.c_int, c.c_uint32

    def bind(name, ret, *types):
        fn = getattr(dll, 'mc_'+name)
        fn.restype, fn.argtypes = ret, types
        return fn

    create = bind('store_create', P)
    destroy = bind('store_destroy', None, P)
    load = bind('store_load_region', I, P, c.c_char_p, I, I, I, I, c.POINTER(Stats))
    put = bind('store_apply_silent', I, P, I, I, I, U)
    get = bind('store_get', U, P, I, I, I)
    find = bind('reg_find_block', I, c.c_char_p)
    default = bind('reg_block_default_state', U, U)
    make = bind('light_create', P)
    free = bind('light_destroy', None, P)
    full = bind('light_compute', I, P, P, I, I)
    domain = bind('light_domain_create', P)
    release = bind('light_domain_destroy', None, P)
    build = bind('light_domain_build', I, P, P, I, I)
    export = bind('light_domain_export', I, P, P)
    change = bind('light_domain_apply_change', I, P, P, I, I, I, U, U, c.POINTER(c.c_uint64))
    readers = [(k, bind('light_'+k, P, P, I)) for k in ('sky','block')]
    msg = c.create_string_buffer(512)
    assert bind('light_selftest', I, c.c_char_p, c.c_size_t)(msg, len(msg)) == 0, msg.value
    names = 'air stone water glass oak_leaves torch stone_slab oak_stairs glowstone ice tinted_glass'.split()
    ids = [find(n.encode()) for n in names]
    assert min(ids) >= 0, ids
    states = [default(i) for i in ids]
    assert max(states) < 65536
    results = []
    rng = random.Random(774)
    with tempfile.TemporaryDirectory() as tmp:
        shutil.copy2(args.region/'r.0.0.mca', tmp)
        store, ref, actual, dom = create(), make(), make(), domain()
        try:
            assert store and ref and actual and dom
            stats = Stats()
            assert load(store, os.fsencode(tmp), 0, 0, 4, 4, c.byref(stats)) == 0 and stats.chunks == 16

            def compare(label, cx, cz, rebuild=True):
                assert full(ref, store, cx, cz) == 0
                if rebuild:
                    assert build(dom, store, cx, cz) == 0
                assert export(dom, actual) == 0
                digest = hashlib.sha256()
                for layer, read in readers:
                    for si in range(26):
                        a, b = read(ref, si), read(actual, si)
                        assert a and b
                        wanted, got = c.string_at(a, 2048), c.string_at(b, 2048)
                        if wanted != got:
                            j = next(i for i in range(2048) if wanted[i] != got[i])
                            raise ValueError((label, cx, cz, layer, si, j, wanted[j], got[j]))
                        digest.update(got)
                results.append([label,cx,cz,digest.hexdigest()])

            def grid(label):
                for cx in range(4):
                    for cz in range(4):
                        compare(label, cx, cz)

            grid('source')
            for x in range(64):
                for z in range(64):
                    assert put(store, x, 319, z, states[(x//4 + z//3) % len(states)])
                    assert put(store, x, 318, z, rng.choice(states))
                    assert put(store, x, -64, z, rng.choice(states))
                    assert put(store, x, 144+(x*3+z)%48, z, rng.choice(states))
            grid('roof-and-floor')
            for iteration in range(3):
                for _ in range(7000):
                    x, z = rng.randrange(64), rng.randrange(64)
                    y = rng.choice([319, 318, -64, 96, rng.randrange(-64,320)])
                    assert put(store, x, y, z, rng.choice(states))
                grid('scatter-'+str(iteration))
            assert build(dom, store, 1, 1) == 0
            for i in range(24):
                x, z = rng.choice([16,23,31]), rng.choice([16,24,31])
                y = (-64, 319, 100, 318, 179, 95)[i%6]
                old = get(store, x, y, z)
                new = rng.choice([v for v in states if v != old])
                assert put(store, x, y, z, new)
                rc = change(dom, store, x, y, z, old, new, None)
                assert rc == 0, (i,rc)
                compare('incremental-'+str(i), 1, 1, False)
        finally:
            release(dom)
            free(actual)
            free(ref)
            destroy(store)
    evidence = dict(bridge_sha256=hashlib.sha256(args.bridge.read_bytes()).hexdigest(),
                    fixture_sha256=hashlib.sha256((args.region/'r.0.0.mca').read_bytes()).hexdigest(),
                    seed=774,states=dict(zip(names,states)),selftest=msg.value.decode(),results=results)
    if args.out:
        with args.out.open('x', encoding='utf8') as f:
            json.dump(evidence, f, indent=2)
    print('PASS',len(results),'domain exports,',len(results)*26*2*2048,'bytes',msg.value)


if __name__ == '__main__':
    main()
