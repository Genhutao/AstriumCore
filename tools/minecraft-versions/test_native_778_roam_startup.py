"""Check opt-in 778 roam startup boundaries without touching the stock fixture."""

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import time

from test_native_778 import BUNDLE_FILES, BUNDLE_SHA256, CORE_PACK, ROOT, digest, play, require, status

STAGE = ROOT / 'build/tmp/minecraft-versions'
RELEASE = ROOT / 'build/native/msvc-x64-rel/mcchajian_host.exe'


def hash_file(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def snapshot(world):
    require((world / 'level.dat').is_file(), f'not a world: {world}')
    return {p.relative_to(world).as_posix(): hash_file(p) for p in sorted(world.rglob('*')) if p.is_file()}


def omit_chunk(world, cx, cz):
    region = world / 'dimensions/minecraft/overworld/region' / f'r.{cx // 32}.{cz // 32}.mca'
    offset = 4 * (cx % 32 + 32 * (cz % 32))
    with region.open('r+b') as data:
        data.seek(offset)
        require(int.from_bytes(data.read(4), 'big') > 0, 'copied fixture did not contain the requested chunk')
        for offset_in_header in (offset, offset + 4096):
            data.seek(offset_in_header)
            data.write(bytes(4))
    return region


def rejection(out, name, argv, reason):
    result = subprocess.run(argv, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=15)
    (out / f'{name}.log').write_bytes(result.stdout)
    require(result.returncode != 0 and reason.encode() in result.stdout, f'{name}: unexpected startup result')
    require(b'[net] listening' not in result.stdout and b'[778] ready' not in result.stdout,
            f'{name}: unexpectedly opened a listener')
    return {'exit_code': result.returncode, 'reason': reason}


def accept_preview(out, name, argv, port, bundle, cache_marker=None):
    log = out / f'{name}.log'
    with log.open('xb') as stdout:
        server = subprocess.Popen(argv, cwd=ROOT, stdout=stdout, stderr=subprocess.STDOUT)
        try:
            until = time.monotonic() + 12
            ready = f'[778] ready 127.0.0.1:{port} chunks=25'.encode()
            while ready not in log.read_bytes():
                require(server.poll() is None and time.monotonic() < until, f'{name}: failed to start, see {log}')
                time.sleep(.05)
            if cache_marker is None:
                require(b'[778] roam cache' not in log.read_bytes(), 'fixed mode created a roaming cache')
            else:
                require(cache_marker in log.read_bytes(), 'wrong roaming cache geometry')
            status(port, 0)
            session = play(port, b'\x01' + CORE_PACK, bundle, 'Startup778', verify_reserved=False)
            require(server.wait(timeout=16) == 0, f'{name}: host did not exit cleanly')
        finally:
            if server.poll() is None:
                server.kill()
                server.wait(timeout=10)
    return session


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, default=RELEASE)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--port', type=int, required=True)
    args = parser.parse_args()
    host, out = args.host.resolve(strict=True), args.output.resolve()
    port = args.port
    require(1 <= port < 65535, 'two consecutive loopback ports are required')
    natural = STAGE / 'official-26-4-natural-04/server/world'
    flat = STAGE / 'official-26-4-gui-04/server/world'
    flat_registry = STAGE / 'registry-778'
    natural_registry = STAGE / 'native-778-natural-wire-01/registry'
    require(not any(out.is_relative_to(fixture) for fixture in (natural, flat, flat_registry, natural_registry)),
            'use an output outside all source fixtures')
    before = {'natural': snapshot(natural), 'flat': snapshot(flat)}
    out.mkdir()
    clone = out / 'world-missing-outer-chunk'
    shutil.copytree(natural, clone)
    omitted = (-7, -7)
    changed = omit_chunk(clone, *omitted)
    clone_before = snapshot(clone)
    difference = {name for name, sha in clone_before.items() if sha != before['natural'].get(name)}
    require(clone_before.keys() == before['natural'].keys() and difference == {changed.relative_to(clone).as_posix()},
            'more than one source region changed in the fixture copy')
    core_bundle = (flat_registry / BUNDLE_FILES[0]).read_bytes()
    require(digest(core_bundle) == BUNDLE_SHA256[0], 'wrong reference core bundle')
    natural_argv = [str(host), '--modern-world', str(clone), '--modern-registry', str(natural_registry),
                    '--net-port', str(port), '--hold-seconds', '6']
    roam = '--modern-roam-radius'
    bad_value = '--modern-roam-radius requires an integer in 0..5 chunks'
    cases = [('radius_negative', [roam, '-1'], bad_value), ('radius_above_max', [roam, '6'], bad_value),
             ('radius_trailing_chars', [roam, '5x'], bad_value), ('radius_no_value', [roam], bad_value),
             ('duplicate_radius', [roam, '1', roam, '2'], bad_value),
             ('roam_missing_outer_chunk', [roam, '5'], '26.4 preview chunk (-7,-7): region location is empty')]
    checks = {name: rejection(out, name, natural_argv + tail, message) for name, tail, message in cases}
    checks['roam_without_preview'] = rejection(out, 'roam_without_preview', [str(host), roam, '1'],
                                               'preview requires --modern-world, --modern-registry')
    cap = '--modern-preview-sessions'
    bad_cap = '--modern-preview-sessions requires an integer in 1..4'
    cap_conflict = 'max-players must match --modern-preview-sessions (default 1)'
    isolated = '26.4 preview is a loopback offline listener without plugins or mods'
    properties = out / 'online.properties'
    properties.write_text('online-mode=true\n', encoding='ascii')
    session_cases = [
        ('sessions_zero', [cap, '0'], bad_cap),
        ('sessions_negative', [cap, '-1'], bad_cap),
        ('sessions_above_max', [cap, '5'], bad_cap),
        ('sessions_overflow', [cap, '2147483648'], bad_cap),
        ('sessions_trailing_chars', [cap, '2x'], bad_cap),
        ('sessions_empty', [cap, ''], bad_cap),
        ('sessions_missing', [cap], bad_cap),
        ('sessions_duplicate', [cap, '1', cap, '2'], bad_cap),
        ('regular_max_cannot_enable_sessions', ['--max-players', '2'], cap_conflict),
        ('sessions_conflicting_max', [cap, '2', '--max-players', '1'], cap_conflict),
        ('sessions_public_bind', [cap, '2', '--bind-ip', '0.0.0.0'], isolated),
        ('sessions_online', [cap, '2', '--server-properties', str(properties)], isolated),
        ('sessions_plugins', [cap, '2', '--astrium-plugins', str(out)], isolated),
        ('sessions_legacy_conflict', [cap, '2', '--legacy-world', str(clone)], isolated),
    ]
    checks.update({name: rejection(out, name, natural_argv + tail, message)
                   for name, tail, message in session_cases})
    checks['sessions_without_preview'] = rejection(out, 'sessions_without_preview', [str(host), cap, '2'],
                                                    'preview requires --modern-world, --modern-registry')
    fixed = accept_preview(out, 'fixed_with_missing_outer_chunk', natural_argv + [roam, '0', cap, '1'], port, core_bundle)
    flat_argv = [str(host), '--modern-world', str(flat), '--modern-registry', str(flat_registry),
                 '--net-port', str(port + 1), '--hold-seconds', '6', roam, '1']
    checks['projected_flat_rejected'] = rejection(out, 'projected_flat_rejected',
        flat_argv + ['--modern-preview-26-3', str(flat_registry)], '26.3 terrain projection requires a 26.4 overworld')
    flat_roam = accept_preview(out, 'flat_roam_radius_one', flat_argv, port + 1, core_bundle,
                               b'[778] roam cache radius=1 chunks=49 ')
    flat_before = {p.name: hash_file(p) for p in (STAGE / 'native-778-flat-regression-03/frames').glob('chunk.*.bin')}
    flat_now = {p.name: hash_file(p) for p in (STAGE / 'native-778-roam-fixed-flat-01/frames').glob('chunk.*.bin')}
    require(len(flat_before) == 25 and flat_before == flat_now == flat_roam['chunk_sha256'],
            'flat spawn frames diverge between historical fixed, new fixed, and new roam')
    require(snapshot(clone) == clone_before and snapshot(natural) == before['natural'] and snapshot(flat) == before['flat'],
            'fixture bytes changed')
    report = dict(passed=True, startup_rejections=checks, omitted_from_copy=omitted,
                  fixed_play=fixed, flat_roam_radius_one_play=flat_roam, identical_flat_spawn_frames=len(flat_before),
                  unchanged_natural_files=len(before['natural']), unchanged_flat_files=len(before['flat']),
                  host_sha256=hash_file(host), bridge_sha256=hash_file(host.with_name('mcchajian_bridge.dll')))
    (out / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(f'PASS 778 startup boundaries, unchanged fixtures and 25 byte-identical flat frames: {out}')


if __name__ == '__main__':
    main()
