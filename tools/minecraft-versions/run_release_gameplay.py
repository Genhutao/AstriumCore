#!/usr/bin/env python3
"""Exercise translated creative actions and the saved world across two restarts.

Uses the same pinned ViaProxy, offline 774 backend and stage CLI as run_release_play.py.
A different unprivileged player and block coordinate are allocated per release label.
"""
from datetime import datetime, timezone
import json
import os
import secrets
import shutil

from release_chunks import require
from release_chest_storage import verify_region
from release_containers import ChestGame, ChestSetup, ROUNDS as CHEST_ROUNDS
from release_gameplay import Game, ROUNDS, alternate_profiles
from release_wire import probe
from run_play393_dual import (sha256_file, start_process, stop_process, tree_snapshot,
                             wait_for_port, write_json)
from run_release_play import (check_status, free_ports, parser, prepare_profiles, stage,
                              start_backend, stop_host, wait_log)
from viaproxy import LOOPBACK, SHA256, local_proxy_command


def run_session(args, frontend, profile, index, name, action, folder, motd, host, world, game):
    log_path = folder / 'host.log'
    key = 'fixture' if action == 'setup' else profile.release
    row = {'release': profile.release, 'protocol': profile.protocol, 'username': name,
           'action': action, 'index': index, 'pass': False}
    try:
        row['status'] = check_status(frontend, profile.protocol, motd)
        path = folder / f'{key}.bin.gz'
        row.update(probe(frontend, profile, name, args.timeout, path, game=game))
        row['trace_sha256'] = sha256_file(path)
        if row['wire_pass']:
            log = wait_log(log_path, f'unregister player "{name}"', host, 10)
            player = world / 'playerdata' / f'{row["uuid"]}.dat'
            saved = folder / f'{key}.dat'
            shutil.copy2(player, saved)
            row['playerdata_sha256'] = sha256_file(saved)
            row['backend'] = game.backend(log, row, saved)
            row['pass'] = True
        else:
            try:
                wait_log(log_path, f'unregister player "{name}"', host, 5)
            except TimeoutError:
                row['no_disconnect_log'] = True
    except (ValueError, RuntimeError, OSError, EOFError) as error:
        row.update({'error': f'{type(error).__name__}: {error}'})
    write_json(folder / f'{key}.json', row)
    return row


def run(args):
    require(not args.native_views, '--native-views is only available in run_release_play.py')
    require(not args.reject_stale or args.containers, '--reject-stale requires --containers')
    java, version, verified, check, plan, native, profiles = prepare_profiles(args)
    middle = alternate_profiles(profiles) if args.cross_release else profiles
    rounds = CHEST_ROUNDS if args.containers else ROUNDS
    out = args.out.resolve()
    out.mkdir(parents=True)
    proxy = out / 'proxy'
    proxy.mkdir()
    write_json(out / 'reference-verification.json', verified)
    write_json(out / 'release-mapping.json', plan)
    before = tree_snapshot(args.world)
    backend, frontend = free_ports()
    nonce = secrets.token_hex(3)
    controller, motd = 'Control' + nonce, 'Gameplay-' + nonce
    server = stage(args, out, controller, backend, motd)
    world, exe = server / 'world', server / 'native' / args.host.name
    report = {'schema': 'astrium.release-gameplay.v1',
              'scope': 'translated creative placement, removal and hotbar saves across two host restarts',
              'started': datetime.now(timezone.utc).isoformat(), 'nonce': nonce,
              'cross_release': args.cross_release,
              'containers': args.containers,
              'reject_stale': args.reject_stale,
              'requested': [p.release for p in profiles], 'catalog_sha256': sha256_file(args.catalog),
              'reference_check': check, 'reference_verification_sha256': sha256_file(
                  out / 'reference-verification.json'),
              'source_world': before, 'copy_before': tree_snapshot(world), 'java': version,
              'host_sha256': sha256_file(exe), 'bridge_sha256': sha256_file(exe.with_name(
                  'mcchajian_bridge.dll')), 'via_sha256': SHA256,
              'rt_snapshot': tree_snapshot(server / 'rt'), 'demo_snapshot': tree_snapshot(server / 'demo'),
              'backend_port': backend, 'frontend_port': frontend, 'rounds': [],
              'processes': [], 'pass': False}
    if args.containers:
        report['scope'] = 'translated chest deposits, withdrawals and player saves across two restarts'
    require(before['sha256_manifest'] == report['copy_before']['sha256_manifest'],
            'staged world differs from source')
    host = via = None
    successful = set(range(len(profiles)))
    try:
        for action in rounds:
            require(successful, 'no successful sessions remain')
            folder = out / action
            folder.mkdir()
            log = folder / 'host.log'
            part = {'action': action, 'sessions': [], 'region_before': tree_snapshot(world / 'region')}
            report['rounds'].append(part)
            host = start_backend(args, server, backend, log, len(successful))
            part['pid'] = host.pid
            wait_log(log, '[host] holding for ', host, args.startup_timeout)
            part['control_status'] = check_status(backend, native.protocol, motd)
            if action == 'deposit':
                fixture = run_session(args, backend, native, -1, 'Setup' + nonce, 'setup',
                                      folder, motd, host, world, ChestSetup(native, len(profiles)))
                part['fixture'] = fixture
                require(fixture['pass'], f"chest setup failed: {fixture.get('error')}")
            if via is None:
                command = local_proxy_command(proxy, java, args.via_jar.resolve(), frontend, backend)
                via = start_process(command, proxy, {**os.environ, 'VP_RUN_DIR': str(proxy)},
                                    out / 'proxy.log', 'ViaProxy')
                wait_for_port(LOOPBACK, frontend, via, args.startup_timeout, 'ViaProxy')
            # Fill the outside first. On the next boot remove the nearest
            # columns first so no two actions need to share a column.
            for i in sorted(successful, reverse=action == rounds[0]):
                profile = middle[i] if action == rounds[1] else profiles[i]
                name = f'G{profiles[i].protocol}_{i:02}{nonce}'
                print(f'[{action} {i+1}/{len(profiles)}] {profile.release} ({profile.protocol})', flush=True)
                game = (ChestGame(profile, i, action, len(profiles), reject_stale=args.reject_stale)
                        if args.containers
                        else Game(profile, i, action))
                row = run_session(args, frontend, profile, i, name, action, folder, motd, host, world, game)
                part['sessions'].append(row)
                if not row['pass']:
                    successful.remove(i)
                    print(f"  FAIL {row.get('phase')} {row.get('last_packet')} {row.get('error')}", flush=True)
                    if args.containers:
                        # An uncertain prior slot would invalidate all later
                        # whole-menu comparisons. Close this copy and stop.
                        break
                else:
                    print('  PASS', flush=True)
                require(host.poll() is None and via.poll() is None, 'test service exited early')
            stop_host(host, backend, motd, controller, native)
            part['graceful_shutdown'] = True
            report['processes'].append(stop_process(host, 'Astrium/' + action))
            host = None
            part['host_log_sha256'] = sha256_file(log)
            part['region_after'] = tree_snapshot(world / 'region')
            if args.containers and len(successful) == len(profiles):
                storage = verify_region(world / 'region', folder, part, len(profiles), capture=True)
                write_json(folder / 'storage.json', storage)
            write_json(folder / 'round.json', part)
            if args.containers:
                require(len(successful) == len(profiles), 'stopped at the first chest mismatch')
    except Exception as error:
        report['error'] = f'{type(error).__name__}: {error}'
    finally:
        for name, process in [('ViaProxy', via), ('Astrium', host)]:
            if process is not None:
                report['processes'].append(stop_process(process, name))
        report['source_after'] = tree_snapshot(args.world)
        report['source_unchanged'] = before == report['source_after']
        report['finished'] = datetime.now(timezone.utc).isoformat()
        completed = {i for i in successful if len(report['rounds']) == len(rounds) and
                     all(any(r['index'] == i and r['pass'] for r in part['sessions'])
                         for part in report['rounds'])}
        report['release_pass'] = len(completed)
        report['protocol_pass'] = sum(all(i in completed for i, p in enumerate(profiles)
                                          if p.protocol == protocol)
                                      for protocol in {p.protocol for p in profiles})
        report['pass'] = bool(report['source_unchanged'] and len(completed) == len(profiles)
                              and 'error' not in report and
                              all(s.get('graceful_shutdown') for s in report['rounds']) and
                              all(p['stopped'] for p in report['processes']))
        write_json(out / 'report.json', report)
    print(json.dumps({k: report.get(k) for k in ('pass', 'release_pass', 'protocol_pass',
                                                  'source_unchanged', 'error')}), flush=True)
    return 0 if report['pass'] else 1


if __name__ == '__main__':
    ap = parser(__doc__)
    ap.add_argument('--cross-release', action='store_true',
                    help='change client protocol on the middle login, preserving each account')
    ap.add_argument('--containers', action='store_true',
                    help='exercise independent chest slots and player saves instead of block breaks')
    ap.add_argument('--reject-stale', action='store_true',
                    help='verify rejection and unchanged contents before normal chest clicks')
    raise SystemExit(run(ap.parse_args()))
