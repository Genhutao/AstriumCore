#!/usr/bin/env python3
"""Compare preview caching on disposable copies with equal-size, equal-mtime region swaps."""
import argparse
from contextlib import contextmanager
import json
import os
from pathlib import Path
import re
import shutil
import socket
import statistics
import time

from release_chunks import require
from run_play393_dual import bounded_int, write_json
from run_preview_navigation import (Legacy, VERSIONS, file_hash, free_ports, listener,
                                    snapshot, status, stored_legacy_chunks)
from viaproxy import LOOPBACK, Wire


@contextmanager
def unallocated_slot(case, point):
    """Replace a file only in the newly staged case, restore it even on failure."""
    x, z = point
    region = (case / 'world' / 'region').resolve(strict=True)
    target = region / f'r.{x // 32}.{z // 32}.mca'
    require(region.is_relative_to(case.resolve(strict=True)) and not target.is_symlink(),
            'region is outside the isolated case')
    meta = target.stat()
    offset = 4 * ((x % 32) + 32 * (z % 32))
    before = target.read_bytes()
    require(any(before[offset:offset+4]), 'test slot is already missing')
    altered = before[:offset] + bytes(4) + before[offset+4:]

    def swap(payload):
        staged = target.with_suffix('.swap')
        with staged.open('xb') as stream:
            stream.write(payload)
        os.utime(staged, ns=(meta.st_atime_ns, meta.st_mtime_ns))
        os.replace(staged, target)

    try:
        swap(altered)
        stamp = target.stat()
        require(stamp.st_size == meta.st_size and stamp.st_mtime_ns == meta.st_mtime_ns,
                'fixture did not retain size and mtime')
        yield
    finally:
        swap(before)


def observe(port, protocol, case):
    status(port, protocol, 0)
    chunks = stored_legacy_chunks(case / 'world')
    with socket.create_connection((LOOPBACK, port), timeout=10) as sock:
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        wire = Wire(sock, time.monotonic() + 20)
        start = time.perf_counter_ns()
        client = Legacy(wire, port, 'CachePreview', chunks, protocol, time.time_ns() // 1_000_000, None)
        elapsed = time.perf_counter_ns() - start
        sock.shutdown(socket.SHUT_WR)
        require(not sock.recv(1), 'unexpected trailing preview data')
    status(port, protocol, 0)
    return client, elapsed


def exercise(case, executable, args, budget):
    protocol = args.legacy_protocol
    case.mkdir()
    shutil.copytree(args.legacy_world, case / 'world')
    before = snapshot(case / 'world')
    port = free_ports()[0]
    row = {'cache_mib': budget, 'compression_threshold': 256}
    with listener(case, executable, protocol, port, args.hold, row):
        first, cold = observe(port, protocol, case)
        reference = first.chunks
        require(len(reference) > 9, 'need a stored outer ring')
        samples = []
        for _ in range(args.repeats):
            client, elapsed = observe(port, protocol, case)
            require(client.chunks == reference, 'terrain changed during repeated joins')
            samples.append(elapsed)
        center = first.spawn.center
        outer = center[0] - 2, center[1]
        key = f'{outer[0]},{outer[1]}'
        require(key in reference, 'fixture lacks the expected western terrain')
        with unallocated_slot(case, outer):
            client, _ = observe(port, protocol, case)
            require(client.chunks == {k: v for k, v in reference.items() if k != key},
                    'the replaced region was served from a stale frame')
        with unallocated_slot(case, center):
            try:
                observe(port, protocol, case)
            except EOFError:
                require(protocol >= 764, 'unexpected EOF before an old-protocol login rejection')
            except ValueError as error:
                require(protocol < 764 and 'Required preview spawn terrain' in str(error),
                        f'unexpected rejection: {error}')
            else:
                raise ValueError('accepted a session after the spawn slot was removed')
        client, _ = observe(port, protocol, case)
        require(client.chunks == reference, 'data did not recover after restoring the region')
    log = (case / 'host.log').read_text(encoding='utf-8', errors='replace')
    require('Required preview spawn terrain is no longer available' in log,
            'missing explicit host-side spawn rejection')
    match = re.search(r'^\[legacy\] cache (.*)$', log, re.MULTILINE)
    require(match, 'missing cache telemetry')
    stats = {key: int(value) for key, value in re.findall(r'(\w+)=(\d+)', match.group(1))}
    require(stats['budget'] == budget << 20 and stats['bytes'] <= stats['budget'] and
            stats['entries'] <= 256, 'cache outside the configured budget')
    if budget:
        require(stats['hits'] > 0 and stats['stale'] > 0, 'did not exercise hits and invalidation')
    else:
        require(stats['entries'] == stats['hits'] == stats['bytes'] == 0, 'disabled cache retained a frame')
    require(snapshot(case / 'world') == before, 'disposable world was not restored')
    row.update(cache=stats, chunks=reference, first_join_ns=cold, warm_join_ns=samples,
               median_join_ms=statistics.median(samples) / 1e6, spawn_rejected=True, restored=True)
    return row


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--legacy-world', type=Path, required=True)
    parser.add_argument('--legacy-protocol', type=int, choices=VERSIONS, default=777)
    parser.add_argument('--hold', type=bounded_int(10, 180), default=30)
    parser.add_argument('--repeats', type=bounded_int(1, 100), default=8)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    root = args.out.resolve()
    source = args.legacy_world.resolve(strict=True)
    require(not root.is_relative_to(source), 'output inside the source world')
    before = snapshot(source)
    native = root / 'native'
    root.mkdir(parents=True)
    native.mkdir()
    for original in (args.host, args.host.with_name('mcchajian_bridge.dll')):
        shutil.copy2(original, native / original.name)
    executable = native / args.host.name
    result = {'passed': False, 'protocol': args.legacy_protocol, 'source': str(source),
              'host_sha256': file_hash(executable), 'bridge_sha256': file_hash(native / 'mcchajian_bridge.dll'),
              'world_before': before, 'cases': {},
              'scope': 'localhost TCP through initial terrain and first coordinate reply, including client parsing'}
    try:
        for budget in (0, 8):
            result['cases'][budget] = exercise(root / str(budget), executable, args, budget)
        require(result['cases'][0]['chunks'] == result['cases'][8]['chunks'],
                'cache setting affected encoded terrain')
        result['passed'] = True
    finally:
        result['source_unchanged'] = before == snapshot(source)
        result['passed'] &= result['source_unchanged']
        write_json(root / 'result.json', result)
    require(result['passed'], 'saved world changed during cache test')
    print(json.dumps({budget: {k: row[k] for k in ('cache', 'median_join_ms')}
                      for budget, row in result['cases'].items()}))


if __name__ == '__main__':
    main()
