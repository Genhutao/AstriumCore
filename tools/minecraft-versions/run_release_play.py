#!/usr/bin/env python3
"""Stage an isolated Astrium 774 host and a pinned ViaProxy for release PLAY tests.

Each selected release runs its own wire client, even when several releases
share a protocol. All service endpoints use 127.0.0.1. No GUI is launched.
"""
import argparse
from datetime import datetime, timezone
import gzip
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import time

from native_config_views import probe_views
from play393 import MAX_NBT_BYTES, MAX_NBT_TAGS, _skip_nbt_payload
from probe_release_status import BACKEND_PROTOCOL, prepare, query
from release_chunks import require
from release_packets import profile_for, read_packet_tables
from release_wire import exchange, offline_id, player_loaded_marker, probe
from run_play393_dual import (bounded_int, sha256_file, start_process, stop_process,
                             tree_snapshot, wait_for_port, write_json)
from verify_references import verify
from viaproxy import LOOPBACK, SHA256, Payload, Wire, check_java, local_proxy_command

ROOT = Path(__file__).resolve().parents[2]


def free_ports():
    with socket.socket() as a, socket.socket() as b:
        a.bind((LOOPBACK, 0))
        b.bind((LOOPBACK, 0))
        return a.getsockname()[1], b.getsockname()[1]


def stage(args, out, control, backend, motd, *, max_players=1):
    require(1 <= max_players <= 64, 'invalid loopback fixture capacity')
    server = out / 'server'
    server.mkdir()
    native = server / 'native'
    native.mkdir()
    for file in (args.host, args.host.with_name('mcchajian_bridge.dll')):
        shutil.copy2(file, native / file.name)
    for name, source in [('world', args.world), ('rt', args.classes), ('demo', args.demo)]:
        shutil.copytree(source, server / name)
    (server / 'tools/codegen').mkdir(parents=True)
    shutil.copy2(args.deps_cp, server / 'tools/codegen/deps-cp.txt')
    props = [f'server-port={backend}', f'server-ip={LOOPBACK}', 'online-mode=false',
             'enforce-secure-profile=false', 'network-compression-threshold=256',
             'gamemode=creative', 'difficulty=peaceful', 'spawn-protection=0',
             'view-distance=4', 'simulation-distance=4', 'level-name=world',
             f'max-players={max_players}', 'pause-when-empty-seconds=-1', f'motd={motd}']
    (server / 'server.properties').write_text('\n'.join(props) + '\n', encoding='utf-8')
    write_json(server / 'ops.json', [{'name': control, 'uuid': str(offline_id(control)),
                                      'level': 4, 'bypassesPlayerLimit': False}])
    return server


def saved_position(player_file):
    """Read a unique root Pos TAG_List<TAG_Double>, never a nested byte match."""
    with gzip.open(player_file, 'rb') as stream:
        payload = stream.read(MAX_NBT_BYTES + 1)
    require(len(payload) <= MAX_NBT_BYTES, 'oversized player file')
    data = Payload(payload)
    root, name_length = data.unpack('>BH')
    require(root == 10, 'player root is not a compound')
    data.read(name_length)
    budget, position = [MAX_NBT_TAGS], None
    while True:
        (tag,) = data.unpack('>B')
        if not tag:
            break
        (size,) = data.unpack('>H')
        if data.read(size) == b'Pos':
            require(position is None and tag == 9 and data.unpack('>Bi') == (6, 3),
                    'duplicate or invalid root Pos')
            position = list(data.unpack('>ddd'))
        else:
            _skip_nbt_payload(data, tag, 1, budget)
    data.finish()
    require(position is not None, 'missing root Pos')
    return position


def net_log(log):
    # Two writers can emit their fixed prefix before either formats its
    # message. Only collapse identical markers at the start of a line.
    log = re.sub(r'^(?:\[net\] ){2,}', '[net] ', log, flags=re.M)
    # On Windows a Java demo join line can interrupt the native registry
    # write. Reassemble that one record only if the entire result parses.
    interrupted = (r'^(\[net\] play conn=\d+ player registry: [^\n]{0,140}?)'
                   r'(\[demo\] join player=[A-Za-z0-9_]{1,16} event=PlayerJoinEvent)\r?\n([^\n]{1,200})$')
    def repair(match):
        record = match[1] + match[3]
        if re.fullmatch(r'\[net\] play conn=\d+ player registry: entity_id=\d+ name="[A-Za-z0-9_]{1,16}" '
                        r'onJoin=registered \(per-connection McPlayer \+ isolated inventory\)\r?', record):
            return match[2] + '\n' + record
        return match[0]
    return re.sub(interrupted, repair, log, flags=re.M)


def host_evidence(log, row, world):
    log = net_log(log)
    name = re.escape(row['username'])
    ids = re.findall(r'\[net\] play conn=(\d+) player registry: entity_id=\d+ name="' +
                     name + r'" onJoin=registered', log)
    require(len(ids) == 1, f'expected one registered session for {name}, got {ids}')
    conn = ids[0]
    lines = log.splitlines()
    play = [line for line in lines if line.startswith(f'[net] play conn={conn} ')]
    summary = next((line for line in lines
                    if line.startswith(f'[net] conn={conn} play stats:')), '')
    require(summary, f'missing play stats for connection {conn}')
    kept = re.search(r'keepalive sent=(\d+) answered=(\d+) pending=0', summary)
    moved = re.search(r'move packets=(\d+) accepted=(\d+) rejected=0 cancelled=0', summary)
    commands = re.search(r'commands=(\d+) executed=(\d+) unavailable=0 rejected=0', summary)
    require(kept and int(kept[1]) == int(kept[2]) >= 2, 'backend keepalive mismatch')
    require(moved and int(moved[2]) >= 1, 'backend did not accept movement')
    require(commands and int(commands[2]) >= 1, 'backend did not execute /list')
    require(any('Accept Teleportation' in line and ' ok ' in line for line in play),
            'backend did not confirm teleport')
    require('client_info=yes locale="en_us" view_distance=4 ' + player_loaded_marker(row) in summary,
            'backend did not finish player initialization')
    if row['protocol'] >= 764:
        require(f'[net] config conn={conn} Client Information(0x0) locale="en_us" view_distance=4'
                in log, 'backend did not apply configuration-phase client information')
    require(any('Move Player(' in line and 'accepted=1' in line for line in play),
            'missing accepted movement log')
    saved = re.search(r'\[net\] playerdata conn=' + conn +
                      r' save uuid=([0-9a-f-]+) name="' + name + '"', log)
    require(saved and saved[1] == row['uuid'], 'missing or mismatched save UUID')
    player_file = world / 'playerdata' / f'{saved[1]}.dat'
    position = saved_position(player_file)
    require(position == row['movement'][:3], 'saved Pos does not match submitted movement')
    return {'connection': int(conn), 'keepalives_answered': int(kept[2]),
            'accepted_moves': int(moved[2]), 'executed_commands': int(commands[2]),
            'teleport_confirmed': True, 'saved_position': position,
            'playerdata_sha256': sha256_file(player_file)}


def wait_log(path, text, process, seconds):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        log = net_log(path.read_text(encoding='utf-8', errors='replace'))
        if text in log:
            return log
        if process.poll() is not None:
            raise RuntimeError(f'host exited ({process.returncode}) before {text!r}')
        time.sleep(.1)
    raise TimeoutError(f'host did not report {text!r}')


def check_status(port, protocol, motd):
    result = query(port, protocol, 8)
    require(result['status_and_ping'] and result['advertised_protocol'] == protocol and
            result.get('status', {}).get('description') == {'text': motd},
            f'wrong loopback endpoint or protocol: {result}')
    return {k: result[k] for k in ('advertised_protocol', 'ping_sent', 'pong_received')}


def stop_host(process, port, motd, controller, profile):
    require(process.poll() is None, 'host exited before shutdown')
    check_status(port, BACKEND_PROTOCOL, motd)
    with socket.create_connection((LOOPBACK, port), timeout=5) as sock:
        exchange(Wire(sock, time.monotonic() + 15), port, profile, controller,
                 0, {}, local_control=True)
        process.wait(timeout=30)
    require(process.returncode == 0, f'host exited with {process.returncode}')


def start_backend(args, server, backend, log_path, sessions, *, compatibility=None):
    env = os.environ.copy()
    env['MCCHAJIAN_OPS_JSON'] = str(server / 'ops.json')
    hold = args.startup_timeout + 120 + sessions * (args.timeout + 18)
    command = [str(server / 'native' / args.host.name), '40', '--fast', '--no-probe',
               '--classes', os.pathsep.join(str(server / name) for name in ('rt', 'demo')),
               '--store-attach', str(server / 'world' / 'region'), '--store-area', '6',
               '--hold-seconds', str(hold), '--net-port', str(backend), '--bind-ip', LOOPBACK,
               '--server-properties', str(server / 'server.properties')]
    for protocol, tables in (compatibility or {}).items():
        require(protocol in range(759, 774) or protocol in range(775, 779), 'unrecognized direct adapter')
        command.extend([f'--compat-{protocol}', str(tables.resolve(strict=True))])
    return start_process(command, server, env, log_path, 'Astrium')


def prepare_profiles(args):
    java, java_version = check_java(args.java)
    catalog = json.loads(args.catalog.read_text(encoding='utf-8'))
    if args.reference_report:
        verified = json.loads(args.reference_report.read_text(encoding='utf-8'))
        check = 'prior verification record, identity checked against the current catalog'
    else:
        verified = verify(catalog, args.references)
        check = 'fresh size and SHA-1 checks of all local reference JARs'
    plan = prepare(catalog, verified, java, args.via_jar)
    tables = read_packet_tables(java, args.via_jar)
    profiles = [profile_for(row['id'], row['protocol'], tables) for row in plan['releases']]
    native_profile = next(p for p in profiles if p.protocol == BACKEND_PROTOCOL)
    if args.release:
        require(set(args.release) <= {p.release for p in profiles},
                'unknown requested release')
        profiles = [p for p in profiles if p.release in args.release]
    out = args.out.resolve()
    for source in [args.world, args.classes, args.demo]:
        require(not out.is_relative_to(source.resolve()), 'output inside a source directory')
    require((args.world / 'region').is_dir() and (args.world / 'level.dat').is_file(),
            'supply the flat 774 test world containing level.dat and region/')
    return java, java_version, verified, check, plan, native_profile, profiles


def run(args):
    java, java_version, verified, check, plan, native_profile, profiles = prepare_profiles(args)
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=False)
    traces = out / 'traces'
    traces.mkdir()
    proxy = out / 'proxy'
    proxy.mkdir()
    write_json(out / 'reference-verification.json', verified)
    write_json(out / 'release-mapping.json', plan)
    backend, frontend = free_ports()
    nonce = secrets.token_hex(3)
    controller, motd = 'Control' + nonce, 'Matrix-' + nonce
    before = tree_snapshot(args.world)
    server = stage(args, out, controller, backend, motd)
    log_path = out / 'host.log'
    world = server / 'world'
    host_path = server / 'native' / args.host.name
    report = {'schema': 'astrium.release-play.v1',
              'scope': 'one translated wire session per release label, not GUI or native support',
              'started': datetime.now(timezone.utc).isoformat(),
              'requested': [p.release for p in profiles], 'catalog_sha256': sha256_file(args.catalog),
              'reference_check': check,
              'reference_verification_sha256': sha256_file(out / 'reference-verification.json'),
              'source_world': before, 'copy_before': tree_snapshot(world), 'java': java_version,
              'host_sha256': sha256_file(host_path), 'via_sha256': SHA256,
              'bridge_sha256': sha256_file(host_path.with_name('mcchajian_bridge.dll')),
              'rt_snapshot': tree_snapshot(server / 'rt'), 'demo_snapshot': tree_snapshot(server / 'demo'),
              'backend_port': backend, 'frontend_port': frontend, 'sessions': [],
              'processes': [], 'pass': False}
    require(before['sha256_manifest'] == report['copy_before']['sha256_manifest'],
            'staged world differs from source')
    host = via = None
    try:
        host = start_backend(args, server, backend, log_path, len(profiles))
        wait_log(log_path, '[host] holding for ', host, args.startup_timeout)
        report['control_status'] = check_status(backend, BACKEND_PROTOCOL, motd)
        proxy_env = {**os.environ, 'VP_RUN_DIR': str(proxy)}
        command = local_proxy_command(proxy, java, args.via_jar.resolve(), frontend, backend)
        via = start_process(command, proxy, proxy_env, out / 'proxy.log', 'ViaProxy')
        wait_for_port(LOOPBACK, frontend, via, args.startup_timeout, 'ViaProxy')
        for i, profile in enumerate(profiles):
            name = f'Mx{profile.protocol}_{i:02}{nonce}'
            trace_path = traces / f'{profile.release}.bin.gz'
            print(f'[{i + 1}/{len(profiles)}] {profile.release} ({profile.protocol})', flush=True)
            row = {'release': profile.release, 'protocol': profile.protocol, 'username': name}
            try:
                status = check_status(frontend, profile.protocol, motd)
                row.update(probe(frontend, profile, name, args.timeout, trace_path))
                row['status'] = status
                row['trace_sha256'] = sha256_file(trace_path)
                if row['wire_pass']:
                    log = wait_log(log_path, f'unregister player "{name}"', host, 8)
                    row['backend'] = host_evidence(log, row, world)
                    row['pass'] = True
                else:
                    row['pass'] = False
                    # Do not let a failed test occupy the sole slot during the
                    # next login. Preserve its original diagnostic.
                    try:
                        wait_log(log_path, f'unregister player "{name}"', host, 5)
                    except TimeoutError:
                        row['no_disconnect_log'] = True
            except (OSError, ValueError, RuntimeError) as error:
                row.update({'pass': False, 'error': f'{type(error).__name__}: {error}'})
            report['sessions'].append(row)
            write_json(traces / f'{profile.release}.json', row)
            print('  PASS' if row['pass'] else
                  f"  FAIL {row.get('phase')} {row.get('last_packet')} {row.get('error')}", flush=True)
            if host.poll() is not None or via.poll() is not None:
                raise RuntimeError('a test service exited early')
        if args.native_views:
            report['native_views'] = probe_views(
                backend, native_profile, nonce, traces,
                lambda name: wait_log(log_path, f'unregister player "{name}"', host, 8))
        stop_host(host, backend, motd, controller, native_profile)
        report['graceful_shutdown'] = True
    except Exception as error:
        report['error'] = f'{type(error).__name__}: {error}'
    finally:
        for name, process in [('ViaProxy', via), ('Astrium', host)]:
            report['processes'].append(stop_process(process, name))
        after = report['source_after'] = tree_snapshot(args.world)
        report['source_unchanged'] = before == after
        report['finished'] = datetime.now(timezone.utc).isoformat()
        rows = report['sessions']
        report['release_pass'] = sum(r['pass'] for r in rows)
        protocols = {p.protocol for p in profiles}
        report['protocol_pass'] = sum(
            all(any(r['release'] == p.release and r['pass'] for r in rows)
                for p in profiles if p.protocol == protocol) for protocol in protocols)
        report['pass'] = bool(report.get('graceful_shutdown') and before == after and
                              report['release_pass'] == len(profiles) and 'error' not in report and
                              all(p['stopped'] for p in report['processes']))
        write_json(out / 'report.json', report)
    print(json.dumps({k: report.get(k) for k in ('pass', 'release_pass', 'protocol_pass',
                                                  'source_unchanged', 'error')}), flush=True)
    return 0 if report['pass'] else 1


def parser(description=__doc__):
    ap = argparse.ArgumentParser(description=description)
    ap.add_argument('--catalog', type=Path, required=True)
    verification = ap.add_mutually_exclusive_group(required=True)
    verification.add_argument('--references', type=Path, help='recheck every pinned official JAR')
    verification.add_argument('--reference-report', type=Path,
                              help='reuse a previous complete JAR verification for development runs')
    ap.add_argument('--java', type=Path, required=True)
    ap.add_argument('--via-jar', type=Path, required=True)
    ap.add_argument('--world', type=Path, required=True, help='flat 774 source world to copy')
    ap.add_argument('--out', type=Path, required=True, help='new output directory')
    ap.add_argument('--release', action='append', help='select a release label, repeatable')
    ap.add_argument('--native-views', action='store_true',
                    help='also test native 774 CONFIG settings and PLAY radius changes')
    ap.add_argument('--timeout', type=bounded_int(15, 180), default=35)
    ap.add_argument('--startup-timeout', type=bounded_int(30, 300), default=120,
                    help='seconds to allow each isolated service to start')
    ap.add_argument('--host', type=Path, default=ROOT / 'build/native/msvc-x64-rel/mcchajian_host.exe')
    ap.add_argument('--classes', type=Path, default=ROOT / 'java/rt/build/classes')
    ap.add_argument('--demo', type=Path, default=ROOT / 'java/demo/build/classes')
    ap.add_argument('--deps-cp', type=Path, default=ROOT / 'tools/codegen/deps-cp.txt')
    return ap


def main():
    return run(parser().parse_args())


if __name__ == '__main__':
    raise SystemExit(main())
