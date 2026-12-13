"""Windows Release microbench: real packet encoder, synthetic oversized MCA route.

Run: python -B region_packet_route_bench.py OLD_DLL NEW_DLL NEW_OUTPUT_DIR
All encoder timings are in-process calls, not server or network latency.
On Windows, each route also records process-wide read I/O deltas, excluding warmup.
These include cached reads and are not physical disk traffic.
"""
import ctypes as c
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import statistics
import struct
import subprocess
import sys
from threading import Barrier
from time import perf_counter_ns
import zlib

COORDS = tuple((x, z) for z in range(2) for x in range(29, 35))
REPEATS = 768
WORKERS = 4
SECTOR = 4096
LARGE_SECTOR = 36 * 1024 * 1024 // SECTOR
BIOMES = ('minecraft:plains', 'minecraft:bamboo_jungle')


def tag(kind, name, body):
    return bytes((kind,)) + string(name) + body


def string(value):
    raw = value.encode('ascii')
    return struct.pack('>H', len(raw)) + raw


def marker(x, z):
    return f'route-chest-{x}-{z}'


def chunk(x, z):
    section = (tag(1, 'Y', b'\0') +
               tag(10, 'block_states', tag(9, 'palette', struct.pack('>BI', 10, 1) +
                   tag(8, 'Name', string('minecraft:stone')) + b'\0') + b'\0') +
               tag(10, 'biomes', tag(9, 'palette', struct.pack('>BI', 8, 1) +
                   string(BIOMES[(x + z) % 2])) + b'\0') + b'\0')
    entity = (tag(8, 'id', string('minecraft:chest')) +
              tag(3, 'x', struct.pack('>i', x * 16)) +
              tag(3, 'y', struct.pack('>i', 1)) +
              tag(3, 'z', struct.pack('>i', z * 16)) +
              tag(8, 'CustomName', string(marker(x, z))) + b'\0')
    return tag(10, '', tag(9, 'sections', struct.pack('>BI', 10, 1) + section) +
               tag(9, 'block_entities', struct.pack('>BI', 10, 1) + entity) + b'\0')


def fixture(root):
    root.mkdir()
    for rx in (0, 1):
        coords = [(x, z) for x, z in COORDS if x >> 5 == rx]
        header = bytearray(8192)
        records = []
        for i, (x, z) in enumerate(coords):
            slot = (z & 31) * 32 + (x & 31)
            struct.pack_into('>I', header, slot * 4, ((LARGE_SECTOR + i) << 8) | 1)
            data = zlib.compress(chunk(x, z))
            record = struct.pack('>IB', len(data) + 1, 2) + data
            assert len(record) <= SECTOR
            records.append(record.ljust(SECTOR, b'\0'))
        with (root / f'r.{rx}.0.mca').open('xb') as f:
            f.write(header)
            f.seek(LARGE_SECTOR * SECTOR)
            f.write(b''.join(records))


def bind(dll, name, restype, *argtypes):
    fn = getattr(dll, name)
    fn.restype, fn.argtypes = restype, argtypes
    return fn


def percentile(samples, p):
    return sorted(samples)[(len(samples) - 1) * p // 100] / 1000


def process_read_counter():
    if os.name != 'nt':
        return None
    kernel = c.WinDLL('kernel32', use_last_error=True)
    process = bind(kernel, 'GetCurrentProcess', c.c_void_p)()
    counters = c.c_ulonglong * 6  # IO_COUNTERS: read/write/other operations, then transfer bytes.
    query = bind(kernel, 'GetProcessIoCounters', c.c_int, c.c_void_p, c.POINTER(counters))

    def read():
        result = counters()
        if not query(process, c.byref(result)):
            raise c.WinError(c.get_last_error())
        return result[0], result[3]

    return read


def sample(dll_path, world):
    dll = c.CDLL(str(dll_path.resolve()))
    create = bind(dll, 'mc_store_create', c.c_void_p)
    destroy = bind(dll, 'mc_store_destroy', None, c.c_void_p)
    load = bind(dll, 'mc_store_load_region', c.c_int, c.c_void_p, c.c_char_p,
                c.c_int, c.c_int, c.c_int, c.c_int, c.c_void_p)
    encode = bind(dll, 'mc_net_encode_chunk_data', c.c_int, c.c_void_p, c.c_int,
                  c.c_int, c.c_void_p, c.c_size_t, c.POINTER(c.c_size_t))
    store = create()
    assert store
    try:
        assert load(store, os.fsencode(world), 29, 0, 35, 2, None) == 0
        buffer = c.create_string_buffer(393216)
        n = c.c_size_t()
        expected = {}
        for point in COORDS:
            assert encode(store, *point, buffer, len(buffer), c.byref(n)) == 0
            wire = buffer[:n.value]
            assert struct.unpack_from('>ii', wire) == point and marker(*point).encode() in wire
            expected[point] = wire
        routes = {
            'single': (COORDS[2],),
            'burst_4': tuple(point for point in COORDS for _ in range(4)),
            'alternating_2': COORDS[2:4],
            'sweep_12': COORDS,
        }
        results = {}
        read_process_io = process_read_counter()
        warmup = 32
        for name, route in routes.items():
            ready = Barrier(WORKERS, timeout=20)
            io_samples = []

            def mark_io():
                if read_process_io is not None:
                    io_samples.append(read_process_io())

            measurement = Barrier(WORKERS, action=mark_io, timeout=20)

            def worker(index):
                out = c.create_string_buffer(393216)
                count = c.c_size_t()
                dest = c.byref(count)
                start = index * len(route) // WORKERS
                phase = tuple(route[(start + i) % len(route)] for i in range(REPEATS + warmup))
                times = []
                ready.wait()
                for i, point in enumerate(phase):
                    if i == warmup:
                        measurement.wait()
                    t = perf_counter_ns()
                    rc = encode(store, *point, out, len(out), dest)
                    dt = perf_counter_ns() - t
                    assert rc == 0 and out[:count.value] == expected[point], point
                    if i >= warmup:
                        times.append(dt)
                measurement.wait()
                return times

            with ThreadPoolExecutor(max_workers=WORKERS) as pool:
                times = [t for values in pool.map(worker, range(WORKERS)) for t in values]
            row = {'packets': len(times), 'p50_us': percentile(times, 50),
                   'p95_us': percentile(times, 95), 'p99_us': percentile(times, 99)}
            if read_process_io is not None:
                (start_ops, start_bytes), (end_ops, end_bytes) = io_samples
                assert start_ops <= end_ops and start_bytes <= end_bytes
                row.update(process_read_operations=end_ops - start_ops,
                           process_read_transfer_bytes=end_bytes - start_bytes)
            results[name] = row
        wire_hashes = {str(k): hashlib.sha256(w).hexdigest() for k, w in expected.items()}
        return {'routes': results, 'wire_hashes': wire_hashes}
    finally:
        destroy(store)


def sha(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def run(old, new, out):
    out.mkdir()
    world = out / 'region'
    fixture(world)
    immutable = {p.name: sha(p) for p in world.glob('*.mca')}
    binaries = {'old': sha(old), 'new': sha(new)}
    runs = []
    for pair in range(4):
        order = [('old', old), ('new', new)]
        if pair % 2:
            order.reverse()
        for side, dll in order:
            args = [sys.executable, '-B', __file__, '--sample', str(dll), str(world)]
            row = json.loads(subprocess.check_output(args, text=True))
            assert sha(dll) == binaries[side], f'{side} DLL changed during the benchmark'
            row.update(side=side, pair=pair, dll_sha256=binaries[side])
            (out / f'{pair}-{side}.json').write_text(json.dumps(row, indent=2), encoding='utf-8')
            print(pair, side, row['routes'], flush=True)
            runs.append(row)
    assert all(r['wire_hashes'] == runs[0]['wire_hashes'] for r in runs)
    assert immutable == {p.name: sha(p) for p in world.glob('*.mca')}
    metrics = ('p50_us', 'p95_us', 'p99_us')
    if os.name == 'nt':
        metrics += ('process_read_operations', 'process_read_transfer_bytes')
    medians = {
        route: {
            side: {metric: statistics.median(r['routes'][route][metric] for r in runs if r['side'] == side)
                   for metric in metrics}
            for side in ('old', 'new')
        }
        for route in runs[0]['routes']
    }
    result = dict(medians=medians, runs=runs, world_hashes=immutable, dll_sha256=binaries,
                  packets_per_route_per_run=WORKERS * REPEATS)
    (out / 'summary.json').write_text(json.dumps(result, indent=2), encoding='utf-8')
    print(json.dumps(medians, indent=2))


if __name__ == '__main__':
    if len(sys.argv) != 4:
        raise SystemExit(__doc__)
    if sys.argv[1] == '--sample':
        print(json.dumps(sample(Path(sys.argv[2]), Path(sys.argv[3]).resolve())))
    else:
        run(*(Path(p).resolve() for p in sys.argv[1:]))
