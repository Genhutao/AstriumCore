"""Read-only reference vs candidate stress for the store's native publication path.

Each run uses fresh generated worlds under the system temporary directory. The C
calls via ctypes release the GIL. No listener or JVM is involved.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import ctypes as ct
import hashlib
import json
import os
from pathlib import Path
import statistics
import tempfile
import threading
import time

from worldgen_probe import Bridge, DEFAULT_DLL


def init(dll):
    b = Bridge(dll.resolve())
    p, i, u64 = ct.c_void_p, ct.c_int, ct.c_uint64
    for name, ret, args in (
            ('mc_store_view_build_ptr', p, [p, i, i, i, i, p]),
            ('mc_store_view_build', p, [p, i, i, i, i, p]),
            ('mc_store_view_ptr', p, []), ('mc_store_set_current', None, [p]),
            ('mc_store_current', p, []), ('mc_store_set_thread_current', None, [p]),
            ('mc_store_register_dimension', None, [i, p]), ('mc_store_dimension_store', p, [i]),
            ('mc_store_view_set_current_ptr', None, [p]),
            ('mc_store_view_refresh_slot', None, [p, i, i, i]),
            ('mc_store_view_refresh_ptrs', None, [p]),
            ('mc_store_view_get_u16', i, [p, i, i, i, ct.POINTER(ct.c_uint16)]),
            ('mc_store_view_epoch', u64, []),
            ('mc_store_view_bytes', u64, []),
            ('mc_store_view_reader_enter', i, []),
            ('mc_store_view_reader_leave', None, [i]),
            ('mc_store_view_reader_capacity', ct.c_uint32, []),
            ('mc_store_view_reader_slots', p, []),
            ('mc_store_view_retired_pending', u64, []),
            ('mc_store_view_epoch_bump', None, []),
            ('mc_store_chunk_is_loaded', i, [p, i, i]),
            ('mc_store_visit_chunks', None, [p, p, p]),
            ('mc_store_current_stats', None, [p, ct.POINTER(u64), ct.POINTER(u64)])):
        fn = getattr(b.lib, name)
        fn.restype, fn.argtypes = ret, args
    if hasattr(b.lib, 'mc_store_view_release'):
        b.lib.mc_store_view_release.argtypes = [p]
        b.lib.mc_store_view_release.restype = i
    return b


def sample_view(b, folder):
    lib = b.lib
    main = b.new_store(folder / 'region', 0, 0, 2, 2)
    assert b.load_chunk(main, 0, 0)[0] == 0
    view = lib.mc_store_view_build_ptr(main, 0, 0, 2, 2, None)
    assert view
    lib.mc_store_view_set_current_ptr(view)
    def sample(x=0):
        value = ct.c_uint16()
        assert lib.mc_store_view_get_u16(view, x, -64, 0, ct.byref(value)) == 1
        return value.value
    row = {}
    expected = b.get(main, 0, -64, 0)
    assert expected != 0 and sample() == expected
    row['view_bytes'] = int(lib.mc_store_view_bytes())
    try:
        for d, name in ((1, 'DIM-1'), (2, 'DIM1')):
            lib.mc_store_view_refresh_ptrs(main)
            original = lib.mc_store_view_epoch()
            other = b.new_store(folder / name / 'region', 0, 0, 2, 2, dimension=d)
            row[name + '_create'] = sample() == expected
            assert b.load_chunk(other, 0, 0)[0] == 0
            lib.mc_store_view_refresh_slot(other, 0, 0, 0)
            row[name + '_refresh_slot'] = sample() == expected
            lib.mc_store_view_refresh_ptrs(other)
            row[name + '_refresh_all'] = sample() == expected
            assert b._regions.pop() == other
            lib.mc_store_destroy(other)
            row[name + '_destroy'] = sample() == expected
            row[name + '_unaffected_epoch'] = lib.mc_store_view_epoch() == original
        assert b.load_chunk(main, 1, 0)[0] == 0
        row['owner_lazy'] = sample(16) == b.get(main, 16, -64, 0) != 0
        lib.mc_store_view_refresh_ptrs(main)
        assert b._regions.pop() == main
        lib.mc_store_destroy(main)
        if hasattr(lib, 'mc_store_view_release'):
            # The still-owned allocation must be detached and zeroed before
            # callers can release it. No section pointers are dereferenced.
            slots = (ct.c_uint64 * (4 * 24)).from_address(view + 128 + 4 * 8)
            row['owner_destroy'] = (not any(slots) and not lib.mc_store_view_ptr()
                                    and ct.c_uint64.from_address(view).value == 0)
        else:
            row['owner_destroy'] = sample() == sample(16) == 0
    finally:
        lib.mc_store_view_set_current_ptr(None)
        if hasattr(lib, 'mc_store_view_release'):
            row['released'] = lib.mc_store_view_release(view) == 1
        b.close_stores()
    return row


def view_lifecycle(b, folder):
    """Rebuild both ABI versions. A stale table cannot replace a valid one."""
    lib = b.lib
    owner = b.new_store(folder / 'region', 0, 0, 1, 1)
    other = b.new_store(folder / 'DIM-1/region', 0, 0, 1, 1, dimension=1)
    lib.mc_store_set_current(owner)
    lib.mc_store_set_thread_current(other)
    lib.mc_store_register_dimension(0, owner)
    lib.mc_store_register_dimension(1, other)
    row = {}
    try:
        active = lib.mc_store_view_build_ptr(owner, 0, 0, 1, 1, None)
        stale = lib.mc_store_view_build_ptr(other, 0, 0, 1, 1, None)
        assert active and stale
        lib.mc_store_view_set_current_ptr(active)
        row['no_release_current'] = lib.mc_store_view_release(active) == 0
        assert b._regions.pop() == other
        lib.mc_store_destroy(other)
        row['secondary_unbound'] = lib.mc_store_current() == owner and not lib.mc_store_dimension_store(1)
        lib.mc_store_view_set_current_ptr(stale)
        row['reject_destroyed_owner'] = lib.mc_store_view_ptr() == active
        row['release_staged'] = lib.mc_store_view_release(stale) == 1
        row['reject_duplicate_free'] = not lib.mc_store_view_release(stale)
        for i in range(128):
            make = lib.mc_store_view_build_ptr if i % 8 else lib.mc_store_view_build
            fresh = make(owner, 0, 0, 1, 1, None)
            assert fresh
            lib.mc_store_view_set_current_ptr(fresh)
            assert lib.mc_store_view_ptr() == fresh
            lib.mc_store_view_set_current_ptr(active)
            assert lib.mc_store_view_ptr() == fresh
            assert lib.mc_store_view_release(active)
            active = fresh
        row['mixed_rebuilds'] = lib.mc_store_view_bytes() == 128 + 200
        assert b._regions.pop() == owner
        lib.mc_store_destroy(owner)
        row['owner_unbound'] = not any((lib.mc_store_current(), lib.mc_store_dimension_store(0),
                                        lib.mc_store_view_ptr(), lib.mc_store_view_bytes()))
        row['release_destroyed'] = lib.mc_store_view_release(active) == 1
        return row
    finally:
        lib.mc_store_view_set_current_ptr(None)
        lib.mc_store_set_current(None)
        lib.mc_store_set_thread_current(None)
        for dim in (0, 1):
            lib.mc_store_register_dimension(dim, None)
        b.close_stores()


def reader_lifetime(b, folder):
    """Track publication counters only. Never dereference a retired pointer."""
    lib = b.lib
    store = b.new_store(folder / 'region', 0, 0, 2, 2)
    assert b.load_chunk(store, 0, 0)[0] == 0
    view = lib.mc_store_view_build_ptr(store, 0, 0, 2, 2, None)
    assert view
    lib.mc_store_view_set_current_ptr(view)
    cap = lib.mc_store_view_reader_capacity()
    epochs = (ct.c_uint64 * cap).from_address(lib.mc_store_view_reader_slots())
    row = {}
    slot = lib.mc_store_view_reader_enter()
    assert 0 <= slot < cap
    try:
        epoch = epochs[slot]
        lib.mc_store_view_epoch_bump()
        inner = lib.mc_store_view_reader_enter()
        row['nested_oldest'] = inner == slot and epochs[slot] == epoch != 0
        lib.mc_store_view_reader_leave(inner)
        row['nested_leave'] = epochs[slot] == epoch
        assert b._regions.pop() == store
        lib.mc_store_destroy(store)
        row['owner_retained'] = lib.mc_store_view_retired_pending() > 0
        if hasattr(lib, 'mc_store_view_release'):
            row['view_reader_pinned'] = not lib.mc_store_view_release(view)
        other = b.new_store(folder / 'DIM-1/region', 0, 0, 1, 1, dimension=1)
        assert b.load_chunk(other, 0, 0)[0] == 0
        b.close_stores()
        for _ in range(3):
            lib.mc_store_view_epoch_bump()
        row['retained_under_pressure'] = lib.mc_store_view_retired_pending() > 0
    finally:
        lib.mc_store_view_reader_leave(slot)
        lib.mc_store_view_set_current_ptr(None)
        b.close_stores()
    if hasattr(lib, 'mc_store_view_release'):
        row['release_after_reader'] = lib.mc_store_view_release(view) == 1
    row['reclaimed'] = not epochs[slot] and lib.mc_store_view_retired_pending() == 0
    # Create more threads than slots, but only one live reader at a time.
    slots = []
    def transient():
        i = lib.mc_store_view_reader_enter()
        slots.append(i)
        lib.mc_store_view_reader_leave(i)
    for _ in range(cap * 2):
        t = threading.Thread(target=transient)
        t.start()
        t.join(timeout=10)
        assert not t.is_alive()
    row['transient_readers'] = len(slots) == 2 * cap and min(slots) >= 0
    # All slots occupied at once must give distinct indexes. One further
    # reader fails cleanly and can acquire again once the first group exits.
    ready = threading.Barrier(cap + 1, timeout=60)
    release = threading.Event()
    slots.clear()
    def concurrent():
        i = lib.mc_store_view_reader_enter()
        try:
            slots.append(i)
            ready.wait()
            assert release.wait(timeout=60)
        finally:
            lib.mc_store_view_reader_leave(i)
    with ThreadPoolExecutor(max_workers=cap) as pool:
        tasks = [pool.submit(concurrent) for _ in range(cap)]
        try:
            ready.wait()
            row['unique_active'] = sorted(slots) == list(range(cap)) and all(epochs)
            full = lib.mc_store_view_reader_enter()
            row['at_capacity'] = full == -1
            if full >= 0:
                lib.mc_store_view_reader_leave(full)
        finally:
            release.set()
        for task in tasks:
            task.result(timeout=60)
    cold = lib.mc_store_view_reader_enter()
    row['reuse'] = cold >= 0
    lib.mc_store_view_reader_leave(cold)
    row['all_inactive'] = not any(epochs)
    return row


def full_store(b, folder, workers):
    """Compete for the last entries with cheap, mostly empty End chunks."""
    limit = 4096
    coords = [(x % 128 + 4096, x // 128 - 8192) for x in range(limit + 2 * workers)]
    store = b.new_store(folder / 'DIM1/region', 0, 0, 1, 1, dimension=2)
    gate = threading.Barrier(workers, timeout=120)
    def load(i):
        items = coords[i::workers]
        out = []
        for j, (x, z) in enumerate(items):
            if j == limit // workers - 1:
                gate.wait()
            code, why = b.load_chunk(store, x, z)
            assert code == 0 or (code == 2 and 'capacity' in why), (x, z, code, why)
            out.append((x, z, code))
        return out
    try:
        with ThreadPoolExecutor(max_workers=workers) as pool:
            published = [item for chunk in pool.map(load, range(workers)) for item in chunk]
        chunks, sections = ct.c_uint64(), ct.c_uint64()
        b.lib.mc_store_current_stats(store, ct.byref(chunks), ct.byref(sections))
        # current_stats counts chunks that have at least one allocated section.
        # A void End chunk is still resident and counts towards capacity.
        resident = []
        visit = ct.CFUNCTYPE(None, ct.c_void_p, ct.c_int, ct.c_int)(
            lambda _, x, z: resident.append((x, z)))
        b.lib.mc_store_visit_chunks(store, visit, None)
        completed = {(x, z) for x, z, code in published if code == 0}
        assert len(resident) == len(completed) == limit and set(resident) == completed
        masks = [b.lib.mc_store_chunk_section_mask(store, x, z) for x, z in resident]
        assert sum(bool(mask) for mask in masks) == chunks.value
        assert sum(mask.bit_count() for mask in masks) == sections.value
        assert not any(mask & ~0xFFFF0 for mask in masks), 'section outside the End height range'
        for x, z, code in published:
            assert b.lib.mc_store_chunk_is_loaded(store, x, z) == int(code == 0)
            assert b.load_chunk(store, x, z)[0] == code
        return dict(loaded=len(resident), nonempty=chunks.value, empty=len(resident)-chunks.value,
                    sections=sections.value, rejected=len(coords)-limit,
                    retries=len(published))
    finally:
        b.close_stores()


def cold_fanout(b, folder, coords, workers, repeat_all=False):
    store = b.new_store(folder / 'region', 0, 0, 1, 1)
    barrier = threading.Barrier(workers + 1, timeout=60)
    def worker(i):
        batch = coords if repeat_all else coords[i::workers]
        barrier.wait()
        for cx, cz in batch:
            code, err = b.load_chunk(store, cx, cz)
            if code:
                raise RuntimeError((cx, cz, code, err))

    try:
        with ThreadPoolExecutor(max_workers=workers) as pool:
            futures = [pool.submit(worker, i) for i in range(workers)]
            start = time.perf_counter_ns()
            barrier.wait()
            for f in futures:
                f.result(timeout=180)
            elapsed = (time.perf_counter_ns() - start) / 1e6
        chunks, sections = ct.c_uint64(), ct.c_uint64()
        b.lib.mc_store_current_stats(store, ct.byref(chunks), ct.byref(sections))
        digest = hashlib.sha256()
        for cx, cz in coords:
            assert b.lib.mc_store_has_chunk(store, cx, cz) == 1
            digest.update(b.digest(store, cx, cz).encode())
        return elapsed, dict(chunks=chunks.value, sections=sections.value, digest=digest.hexdigest())
    finally:
        b.close_stores()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--dll', type=Path, default=DEFAULT_DLL)
    ap.add_argument('--baseline', type=Path)
    ap.add_argument('--out', type=Path)
    ap.add_argument('--chunks', type=int, default=192)
    ap.add_argument('--stress-limits', action='store_true', help='Race a full 4096-chunk End store')
    ap.add_argument('--rounds', type=int, default=3)
    ap.add_argument('--workers', type=int, nargs='+', default=[1, 2, 4, 8])
    args = ap.parse_args()
    assert 1 <= args.chunks < 4096 and args.rounds > 0 and all(1 <= n <= 64 for n in args.workers)
    os.environ['MCCHAJIAN_WORLDGEN'] = '1'
    os.environ['MCCHAJIAN_WORLDGEN_SEED'] = '2357701890557313181'
    bins = {'candidate': args.dll}
    if args.baseline:
        bins['baseline'] = args.baseline
    bridges = {k: init(p) for k, p in bins.items()}
    evidence = dict(hashes={k: hashlib.sha256(v.read_bytes()).hexdigest() for k, v in bins.items()},
                    views={}, fanout={}, identical=True, failures=[])
    with tempfile.TemporaryDirectory(prefix='astrium-store-') as tmp:
        folder = Path(tmp)
        for sub in ('region', 'DIM-1/region', 'DIM1/region'):
            (folder / sub).mkdir(parents=True)
        coords = [(i % 23 - 11, i // 23 - 5) for i in range(args.chunks)]
        for k, b in bridges.items():
            row = sample_view(b, folder)
            print(k, row, flush=True)
            evidence['views'][k] = row
            if k == 'candidate' and (not all(row.values()) or row['view_bytes'] != 128 + 4 * 200):
                evidence['failures'].append('cross-store view')
        if hasattr(bridges['candidate'].lib, 'mc_store_view_release'):
            lifecycle = view_lifecycle(bridges['candidate'], folder)
            print('view_lifecycle', lifecycle, flush=True)
            evidence['view_lifecycle'] = lifecycle
            if not all(lifecycle.values()):
                evidence['failures'].append('view lifecycle')
        lifetime = reader_lifetime(bridges['candidate'], folder)
        print('reader_lifetime', lifetime, flush=True)
        evidence['reader_lifetime'] = lifetime
        if not all(lifetime.values()):
            evidence['failures'].append('reader lifetime')
        if args.stress_limits:
            evidence['full_store'] = full_store(bridges['candidate'], folder, max(args.workers))
            print('full_store', evidence['full_store'], flush=True)
        reference = None
        for n in args.workers:
            times = {k: [] for k in bins}
            for round_no in range(args.rounds):
                order = list(bins) if round_no % 2 else list(reversed(bins))
                for k in order:
                    duration, row = cold_fanout(bridges[k], folder, coords, n)
                    reference = reference or row
                    if row != reference or row['chunks'] != len(coords):
                        evidence['identical'] = False
                        evidence['failures'].append(f'publication mismatch {k}/{n}/{round_no}')
                    times[k].append(round(duration, 3))
            row = {k: dict(runs_ms=t, median_ms=statistics.median(t)) for k, t in times.items()}
            print(n, row, flush=True)
            evidence['fanout'][n] = row
        evidence['reference'] = reference
        _, same = cold_fanout(bridges['candidate'], folder, coords, max(args.workers), repeat_all=True)
        evidence['same_positions'] = same
        if same != reference:
            evidence['failures'].append('competing duplicate publication')
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf8')
    print('failures', evidence['failures'])
    return int(bool(evidence['failures']))


if __name__ == '__main__':
    raise SystemExit(main())
