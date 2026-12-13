"""Run the official 26.4 GUI against the read-only native preview, with whole-save proof."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import socket
import subprocess
import sys
import time

from native_778_client import ROAM_OUTPUT, ROAM_RADIUS, verify_roam_fixture

ROOT = Path(__file__).resolve().parents[2]
STAGING = ROOT / 'build/tmp/minecraft-versions'


def digest(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def snapshot(world):
    if not (world / 'level.dat').is_file():
        raise ValueError(f'Not a saved world: {world}')
    return {p.relative_to(world).as_posix(): digest(p) for p in sorted(world.rglob('*')) if p.is_file()}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--host', type=Path, required=True)
    p.add_argument('--world', type=Path, required=True)
    p.add_argument('--registry', type=Path, required=True)
    p.add_argument('--port', type=int, required=True)
    p.add_argument('--output', required=True, help='fresh native-778-direct-* client evidence directory name')
    p.add_argument('--natural', action='store_true')
    p.add_argument('--roam', action='store_true', help='with --natural, test the opt-in radius-5 roaming preview')
    p.add_argument('--scripted-roam', action='store_true', help='with --roam, set stock movement keys without Win32 input')
    args = p.parse_args()
    if args.scripted_roam and not args.roam:
        p.error('--scripted-roam requires --roam')
    if os.name != 'nt':
        p.error('the pinned official GUI fixture targets Windows x64')
    if args.roam and (not args.natural or not ROAM_OUTPUT.fullmatch(args.output)):
        p.error('--roam requires --natural and a fresh native-778-direct-roam-* output name')
    if not re.fullmatch(r'native-778-direct(?:-[A-Za-z0-9_-]{1,21})?', args.output) or not 1 <= args.port <= 65535:
        p.error('invalid output name or port')
    host, world, registry = (x.resolve(strict=True) for x in (args.host, args.world, args.registry))
    host_output = STAGING / (args.output + '-host')
    gui_output = STAGING / args.output
    if (any(path.resolve().is_relative_to(world) or path.exists() for path in (host_output, gui_output))):
        p.error('evidence directories must be fresh and outside the source world')
    bridge = host.with_name('mcchajian_bridge.dll')
    hashes = (digest(host), digest(bridge))
    before = snapshot(world)
    if args.roam:
        verify_roam_fixture(world, before)
    with socket.socket() as check:
        check.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        check.bind(('127.0.0.1', args.port))
    host_output.mkdir()
    log = host_output / 'host.log'
    hold_seconds = 60 if args.scripted_roam else (120 if args.roam else 96)
    argv = [str(host), '--modern-world', str(world), '--modern-registry', str(registry),
            '--net-port', str(args.port), '--hold-seconds', str(hold_seconds)]
    observer = [sys.executable, '-B', str(ROOT / 'tools/minecraft-versions/native_778_client.py'),
                '--port', str(args.port), '--output', args.output, '--native-log', str(log),
                '--world', str(world), '--timeout', '35']
    if args.natural:
        observer.append('--natural')
    if args.roam:
        argv.extend(('--modern-roam-radius', str(ROAM_RADIUS)))
        observer.append('--roam')
    if args.scripted_roam:
        observer.append('--scripted-roam')
    try:
        with log.open('xb') as stdout:
            server = subprocess.Popen(argv, cwd=ROOT, stdout=stdout, stderr=subprocess.STDOUT)
            try:
                deadline = time.monotonic() + 12
                expected = f'[778] ready 127.0.0.1:{args.port} chunks=25'.encode()
                while expected not in log.read_bytes():
                    if server.poll() is not None or time.monotonic() >= deadline:
                        raise RuntimeError(f'Native preview did not become ready; see {log}; exit={server.poll()}')
                    time.sleep(.05)
                print(f'26.4 preview ready at 127.0.0.1:{args.port}; starting official GUI', flush=True)
                subprocess.run(observer, cwd=ROOT, check=True)
                if server.wait(timeout=hold_seconds + 4) != 0:
                    raise RuntimeError(f'Listener exited with code {server.returncode}')
            finally:
                if server.poll() is None:
                    server.terminate()
                    server.wait(timeout=10)
    finally:
        if snapshot(world) != before:
            raise RuntimeError('Saved world changed across host startup, the client session, or shutdown')
    if (digest(host), digest(bridge)) != hashes:
        raise RuntimeError('Listener binaries changed during this run')
    report = dict(argv=argv, host_sha256=hashes[0], bridge_sha256=hashes[1],
                  world_unchanged_through_clean_host_shutdown=True, world_files=before,
                  host_exit_code=0, gui_result=str(gui_output / 'result.json'))
    (host_output / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(f'PASS native host and official client closed cleanly; all {len(before)} saved-world files unchanged')


if __name__ == '__main__':
    main()
