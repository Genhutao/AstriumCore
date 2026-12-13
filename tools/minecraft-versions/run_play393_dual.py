#!/usr/bin/env python3
"""Stage isolated 1.21.11 backends, run paired ViaProxy 393 probes, and clean up."""

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import time

HERE = Path(__file__).resolve().parent
PROBE = HERE / 'play393.py'


def sha256_file(path):
    digest = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for block in iter(lambda: stream.read(1 << 20), b''):
            digest.update(block)
    return digest.hexdigest()


def tree_snapshot(root):
    root = Path(root).resolve(strict=True)
    digest = hashlib.sha256()
    count = total = 0
    for path in sorted(p for p in root.rglob('*') if p.is_file()):
        rel = path.relative_to(root).as_posix().encode('utf-8')
        file_hash = sha256_file(path).encode('ascii')
        digest.update(rel + b'\0' + file_hash + b'\n')
        count += 1
        total += path.stat().st_size
    return {'path': str(root), 'file_count': count, 'total_bytes': total,
            'sha256_manifest': digest.hexdigest()}


def update_property(path, key, value):
    path = Path(path)
    text = path.read_text(encoding='utf-8')
    lines = text.splitlines(keepends=True)
    prefix = key + '='
    found = [i for i, line in enumerate(lines) if line.startswith(prefix)]
    if len(found) != 1:
        raise ValueError(f'expected exactly one {key}= property in {path}, found {len(found)}')
    i = found[0]
    ending = '\r\n' if lines[i].endswith('\r\n') else '\n' if lines[i].endswith('\n') else ''
    lines[i] = prefix + str(value) + ending
    path.write_text(''.join(lines), encoding='utf-8', newline='')


def bounded_int(minimum, maximum):
    def parse(value):
        try:
            result = int(value)
        except ValueError as error:
            raise argparse.ArgumentTypeError('must be an integer') from error
        if not minimum <= result <= maximum:
            raise argparse.ArgumentTypeError(f'must be between {minimum} and {maximum}')
        return result
    return parse


def validate_ports(host, ports):
    if host != '127.0.0.1':
        raise ValueError('test services must bind to 127.0.0.1')
    if len(set(ports)) != len(ports) or any(not 1 <= p <= 65535 for p in ports):
        raise ValueError('four distinct valid TCP ports are required')
    for port in ports:
        with socket.socket() as sock:
            try:
                sock.bind((host, port))
            except OSError as error:
                raise ValueError(f'loopback port {port} is unavailable: {error}') from error


def wait_for_port(host, port, process, timeout, label):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if process.poll() is not None:
            raise RuntimeError(f'{label} exited before listening (exit={process.returncode})')
        try:
            with socket.create_connection((host, port), timeout=0.4):
                return
        except OSError:
            time.sleep(0.25)
    raise TimeoutError(f'{label} did not listen on {host}:{port} within {timeout}s')


def start_process(argv, cwd, env, log_path, label, stdin_pipe=False):
    log_path = Path(log_path)
    with log_path.open('w', encoding='utf-8', newline='\n') as log:
        process = subprocess.Popen(
            [str(arg) for arg in argv], cwd=str(cwd), env=env,
            stdin=subprocess.PIPE if stdin_pipe else subprocess.DEVNULL,
            stdout=log, stderr=subprocess.STDOUT, text=stdin_pipe,
            creationflags=getattr(subprocess, 'CREATE_NEW_PROCESS_GROUP', 0))
    return process


def stop_process(process, label, graceful_line=None):
    if process is None or process.poll() is not None:
        return {'label': label, 'pid': process.pid if process else None,
                'exit_code': process.returncode if process else None, 'stopped': True}
    if graceful_line and process.stdin:
        try:
            process.stdin.write(graceful_line + '\n')
            process.stdin.flush()
            process.wait(timeout=12)
        except (BrokenPipeError, OSError, subprocess.TimeoutExpired):
            pass
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=8)
        except subprocess.TimeoutExpired:
            if os.name == 'nt':
                subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'],
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                               check=False, timeout=10)
            else:
                process.kill()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                pass
    if process.stdin:
        try:
            process.stdin.close()
        except OSError:
            pass
    return {'label': label, 'pid': process.pid, 'exit_code': process.poll(),
            'stopped': process.poll() is not None}


def proxy_argv(java, via_jar, frontend_port, backend_port):
    return [java, '-Djava.awt.headless=true', '-DskipUpdateCheck=true', '-Xmx512M',
            '-jar', via_jar, 'cli', '--bind-address', f'127.0.0.1:{frontend_port}',
            '--backend-address', f'127.0.0.1:{backend_port}', '--backend-version', '1.21.11',
            '--frontend-online-mode', 'false', '--auth-method', 'none',
            '--wildcard-domain-handling', 'none', '--rewrite-transfer-packets', 'false',
            '--bungeecord-player-info-passthrough', 'false', '--frontend-haproxy', 'false',
            '--backend-haproxy', 'false']


def write_json(path, data):
    path = Path(path)
    with path.open('x', encoding='utf-8', newline='\n') as stream:
        json.dump(data, stream, indent=2, ensure_ascii=False)
        stream.write('\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mojang-backend-source', type=Path, required=True,
                        help='existing staged Mojang backend directory to copy')
    parser.add_argument('--astrium-backend-source', type=Path, required=True,
                        help='existing staged Astrium backend directory to copy')
    parser.add_argument('--mojang-server-jar', type=Path, required=True)
    parser.add_argument('--java', type=Path, required=True)
    parser.add_argument('--via-jar', type=Path, required=True)
    parser.add_argument('--mojang-113-client-jar', type=Path, required=True)
    parser.add_argument('--mojang-113-server-jar', type=Path, required=True)
    parser.add_argument('--output-dir', type=Path, required=True,
                        help='new run directory; must not already exist')
    parser.add_argument('--mojang-backend-port', type=int, default=59170)
    parser.add_argument('--mojang-frontend-port', type=int, default=59171)
    parser.add_argument('--astrium-backend-port', type=int, default=59172)
    parser.add_argument('--astrium-frontend-port', type=int, default=59173)
    parser.add_argument('--startup-timeout', type=bounded_int(30, 300), default=120)
    parser.add_argument('--probe-timeout', type=bounded_int(20, 180), default=90)
    args = parser.parse_args()

    sources = {
        'mojang_backend': args.mojang_backend_source.resolve(strict=True),
        'astrium_backend': args.astrium_backend_source.resolve(strict=True),
    }
    assets = {
        'mojang_server_1_21_11': args.mojang_server_jar.resolve(strict=True),
        'java': args.java.resolve(strict=True),
        'via_proxy': args.via_jar.resolve(strict=True),
        'mojang_1_13_client': args.mojang_113_client_jar.resolve(strict=True),
        'mojang_1_13_server': args.mojang_113_server_jar.resolve(strict=True),
    }
    host = '127.0.0.1'
    ports = [args.mojang_backend_port, args.mojang_frontend_port,
             args.astrium_backend_port, args.astrium_frontend_port]
    validate_ports(host, ports)
    output_dir = args.output_dir.resolve()
    output_dir.mkdir(parents=True, exist_ok=False)
    stage = output_dir / 'stage'
    logs = output_dir / 'logs'
    stage.mkdir()
    logs.mkdir()

    processes = []
    process_records = []
    report = {
        'schema': 'astrium.protocol-393.dual-run.v1',
        'created_utc': datetime.now(timezone.utc).isoformat(),
        'evidence_scope': 'protocol-393 LOGIN+PLAY wire probe; not official GUI; movement acceptance is not independently observable',
        'stage_directory': str(stage),
        'ports': dict(zip(('mojang_backend', 'mojang_frontend', 'astrium_backend', 'astrium_frontend'), ports)),
        'assets': {name: {'path': str(path), 'size': path.stat().st_size,
                          'sha256': sha256_file(path)} for name, path in assets.items()},
        'source_snapshots_before': {name: tree_snapshot(path) for name, path in sources.items()},
        'world_snapshots_before': {
            name: tree_snapshot(path / 'world') for name, path in sources.items()},
        'server_artifact_identity': {
            'mojang_server_jar': {'path': str(assets['mojang_server_1_21_11']),
                                  'sha256': sha256_file(assets['mojang_server_1_21_11'])},
            'astrium_host': {
                'path': str(sources['astrium_backend'] / 'native' / 'mcchajian_host.exe'),
                'sha256': sha256_file(sources['astrium_backend'] / 'native' / 'mcchajian_host.exe')},
            'astrium_bridge': {
                'path': str(sources['astrium_backend'] / 'native' / 'mcchajian_bridge.dll'),
                'sha256': sha256_file(sources['astrium_backend'] / 'native' / 'mcchajian_bridge.dll')},
        },
        'probe_return_code': None,
        'probe_report': None,
        'error': None,
        'processes': process_records,
    }
    exit_code = 1
    try:
        mojang_dir = stage / 'mojang' / 'backend'
        astrium_dir = stage / 'astrium' / 'backend'
        mojang_dir.parent.mkdir(parents=True)
        astrium_dir.parent.mkdir(parents=True)
        shutil.copytree(sources['mojang_backend'], mojang_dir)
        shutil.copytree(sources['astrium_backend'], astrium_dir)
        update_property(mojang_dir / 'server.properties', 'server-ip', host)
        update_property(mojang_dir / 'server.properties', 'server-port', args.mojang_backend_port)
        update_property(astrium_dir / 'server.properties', 'server-ip', host)
        update_property(astrium_dir / 'server.properties', 'server-port', args.astrium_backend_port)
        report['staged_backend_snapshots'] = {
            'mojang': tree_snapshot(mojang_dir), 'astrium': tree_snapshot(astrium_dir)}

        mojang_env = os.environ.copy()
        astrium_env = os.environ.copy()
        mojang_argv = [str(assets['java']), '-XX:+UseG1GC', '-Xms256M', '-Xmx768M',
                       '-jar', str(assets['mojang_server_1_21_11']), 'nogui']
        mojang = start_process(mojang_argv, mojang_dir, mojang_env,
                               logs / 'mojang-backend.log', 'Mojang 1.21.11 backend', True)
        processes.append(('Mojang backend', mojang, 'stop'))
        wait_for_port(host, args.mojang_backend_port, mojang, args.startup_timeout,
                      'Mojang backend')

        host_exe = astrium_dir / 'native' / 'mcchajian_host.exe'
        runtime = astrium_dir / 'runtime'
        astrium_argv = [str(host_exe), '40', '--fast', '--no-probe', '--classes',
                        str(runtime / 'rt') + ';' + str(runtime / 'demo'), '--store-attach',
                        str(astrium_dir / 'world' / 'region'), '--store-area', '6',
                        '--hold-seconds', str(args.startup_timeout + args.probe_timeout + 60),
                        '--net-port', str(args.astrium_backend_port), '--bind-ip', host,
                        '--server-properties', str(astrium_dir / 'server.properties')]
        astrium = start_process(astrium_argv, astrium_dir, astrium_env,
                                logs / 'astrium-backend.log', 'Astrium backend')
        processes.append(('Astrium backend', astrium, None))
        wait_for_port(host, args.astrium_backend_port, astrium, args.startup_timeout,
                      'Astrium backend')

        mojang_proxy_dir = stage / 'mojang' / 'proxy'
        astrium_proxy_dir = stage / 'astrium' / 'proxy'
        mojang_proxy_dir.mkdir()
        astrium_proxy_dir.mkdir()
        mojang_proxy_env = os.environ.copy()
        mojang_proxy_env['VP_RUN_DIR'] = str(mojang_proxy_dir)
        astrium_proxy_env = os.environ.copy()
        astrium_proxy_env['VP_RUN_DIR'] = str(astrium_proxy_dir)
        mojang_proxy = start_process(
            proxy_argv(assets['java'], assets['via_proxy'], args.mojang_frontend_port,
                       args.mojang_backend_port), mojang_proxy_dir, mojang_proxy_env,
            logs / 'mojang-viaproxy.log', 'Mojang ViaProxy')
        processes.append(('Mojang ViaProxy', mojang_proxy, None))
        astrium_proxy = start_process(
            proxy_argv(assets['java'], assets['via_proxy'], args.astrium_frontend_port,
                       args.astrium_backend_port), astrium_proxy_dir, astrium_proxy_env,
            logs / 'astrium-viaproxy.log', 'Astrium ViaProxy')
        processes.append(('Astrium ViaProxy', astrium_proxy, None))
        wait_for_port(host, args.mojang_frontend_port, mojang_proxy, args.startup_timeout,
                      'Mojang ViaProxy')
        wait_for_port(host, args.astrium_frontend_port, astrium_proxy, args.startup_timeout,
                      'Astrium ViaProxy')

        probe_report_path = output_dir / 'probe-report.json'
        probe_argv = [str(assets['java'])]  # Recorded below only as preflight metadata.
        del probe_argv
        python_argv = [sys.executable, '-B', str(PROBE),
                       '--mojang-frontend', str(args.mojang_frontend_port),
                       '--astrium-frontend', str(args.astrium_frontend_port),
                       '--timeout', str(args.probe_timeout), '--via-jar', str(assets['via_proxy']),
                       '--java', str(assets['java']), '--mojang-113-client-jar',
                       str(assets['mojang_1_13_client']), '--mojang-113-server-jar',
                       str(assets['mojang_1_13_server']), '--output', str(probe_report_path)]
        completed = subprocess.run(python_argv, cwd=HERE.parent.parent, capture_output=True,
                                   text=True, encoding='utf-8', errors='replace',
                                   timeout=args.probe_timeout + 90, check=False)
        (logs / 'play393-stdout.txt').write_text(completed.stdout, encoding='utf-8')
        (logs / 'play393-stderr.txt').write_text(completed.stderr, encoding='utf-8')
        report['probe_return_code'] = completed.returncode
        if probe_report_path.exists():
            report['probe_report'] = json.loads(probe_report_path.read_text(encoding='utf-8'))
        if completed.returncode == 0:
            exit_code = 0
        else:
            report['error'] = f'protocol-393 probe exited with code {completed.returncode}'
    except Exception as error:
        report['error'] = f'{type(error).__name__}: {error}'
    finally:
        for label, process, graceful_line in reversed(processes):
            process_records.append(stop_process(process, label, graceful_line))
        report['source_snapshots_after'] = {
            name: tree_snapshot(path) for name, path in sources.items()}
        report['world_snapshots_after'] = {
            name: tree_snapshot(path / 'world') for name, path in sources.items()}
        report['source_unchanged'] = all(
            report['source_snapshots_before'][name]['sha256_manifest'] ==
            report['source_snapshots_after'][name]['sha256_manifest'] for name in sources)
        report['source_worlds_unchanged'] = all(
            report['world_snapshots_before'][name]['sha256_manifest'] ==
            report['world_snapshots_after'][name]['sha256_manifest'] for name in sources)
        if not report['source_unchanged'] or not report['source_worlds_unchanged']:
            exit_code = 1
            report['error'] = 'source backend or world changed during the run'
        report['finished_utc'] = datetime.now(timezone.utc).isoformat()
        write_json(output_dir / 'run-report.json', report)
    print(json.dumps({'run_report': str(output_dir / 'run-report.json'),
                      'probe_report': str(output_dir / 'probe-report.json'),
                      'probe_return_code': report['probe_return_code'],
                      'source_unchanged': report.get('source_unchanged'),
                      'source_worlds_unchanged': report.get('source_worlds_unchanged'),
                      'error': report['error']}, ensure_ascii=False, indent=2))
    return exit_code


if __name__ == '__main__':
    raise SystemExit(main())
