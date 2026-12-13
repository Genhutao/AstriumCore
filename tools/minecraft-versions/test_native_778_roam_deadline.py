"""Use loopback to verify the 26.4 preview's outstanding-batch deadline and slot recovery."""

import argparse
import json
from pathlib import Path
import socket
import time
from types import SimpleNamespace

from test_native_778_roam import (
    BUNDLE_FILES, BUNDLE_SHA256, CORE_PACK, TERRAIN_FILE, TERRAIN_SHA256, VERSIONS,
    Probe, Wire, digest, file_hash, host, login, require, snapshot, status,
)
from test_native_778 import ROOT


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, default=ROOT / 'build/native/msvc-x64-rel/mcchajian_host.exe')
    parser.add_argument('--world', type=Path, default=VERSIONS / 'official-26-4-natural-04/server/world')
    parser.add_argument('--registry', type=Path, default=VERSIONS / 'native-778-natural-wire-01/registry')
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--port', type=int, required=True)
    args = parser.parse_args()
    for key in ('host', 'world', 'registry', 'output'):
        setattr(args, key, getattr(args, key).resolve(strict=key != 'output'))
    require(1 <= args.port <= 65535, 'invalid loopback port')
    require(not any(args.output.is_relative_to(src) for src in (args.world, args.registry)),
            'output must be outside the source fixtures')
    saved = snapshot(args.world)
    require(saved and (args.world / 'level.dat').is_file(), 'missing saved world')
    bundles = [(args.registry / name).read_bytes() for name in BUNDLE_FILES]
    require(tuple(map(digest, bundles)) == BUNDLE_SHA256, 'wrong pinned CONFIG bundles')
    require(file_hash(args.registry / TERRAIN_FILE) == TERRAIN_SHA256, 'wrong pinned terrain table')
    args.output.mkdir()
    captures = args.output / 'frames'
    captures.mkdir()
    evidence = dict(events=[], chunks={})
    pack = b'\x01' + CORE_PACK
    user = 'RoamDeadline'
    name = 'host.log'
    expected = b'26.4 preview chunk batch acknowledgement timed out'
    try:
        with host(args, args.port, name, 25, roam=True) as argv:
            with socket.create_connection(('127.0.0.1', args.port), timeout=5) as sock:
                probe = Probe(Wire(sock), args.port, evidence['events'], evidence['chunks'], captures, user, .2)
                first_id = probe.initial(pack, bundles[0])
                probe.ack('spawn received')
                target = probe.aim(0, 1)
                started = time.monotonic()
                probe.move(target, 'start dynamic batch without acknowledging it')
                probe.update(target, 'dynamic batch now in flight')
                probe.move(probe.aim(0, 2), 'a later target must not open another batch')
                pid, body, _ = probe.wire.recv(started + 20, play=True)
                elapsed = time.monotonic() - started
                require(pid == 0x21 and body == b'\x08' + len(expected).to_bytes(2, 'big') + expected,
                        f'expected batch-deadline disconnect, got packet 0x{pid:02x}: {body[:100]!r}')
                require(14.5 <= elapsed < 19.0, f'unexpected 15 s batch deadline: {elapsed:.3f} s')
                require(probe.wire.keepalives == [1], 'expected one normally echoed keepalive while waiting')
                sock.settimeout(5)
                require(not probe.wire.buf and not sock.recv(1), 'expected EOF after timed-out batch disconnect')
            status(args.port, 0)
            fresh = SimpleNamespace(output=args.output, silence=.2)
            with login(args.port, user, pack, bundles[0], evidence, fresh) as (probe, fresh_id):
                require(first_id != fresh_id and probe.center == target.center[:1] + (target.center[1] - 1,),
                        'rejoin reused the old session ID or did not start at spawn')
                probe.ack('new session spawn')
                probe.quiet('no stale deferred move after timeout')
                probe.step(probe.aim(0, 1), 'fresh movement after deadline recovery')
            status(args.port, 0)
    finally:
        require(snapshot(args.world) == saved, 'source world changed')
    log = (args.output / name).read_text(encoding='utf-8')
    require(expected.decode() in log and 'keepalive echoed' in log, 'missing timeout or keepalive in host log')
    report = dict(passed=True, elapsed_seconds=elapsed, echoed_keepalive=1, timed_out_batch=2,
                  reason=expected.decode(), after_timeout_rejoin_verified=True,
                  unchanged_world_files=len(saved), host_exit_code=0, argv=argv,
                  host_sha256=file_hash(args.host),
                  bridge_sha256=file_hash(args.host.with_name('mcchajian_bridge.dll')),
                  events=evidence['events'])
    (args.output / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(f'PASS 778 batch deadline ({elapsed:.3f} s), KeepAlive, clean rejoin and {len(saved)} unchanged world files')


if __name__ == '__main__':
    main()
