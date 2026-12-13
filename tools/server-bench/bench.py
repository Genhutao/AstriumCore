#!/usr/bin/env python3
"""Paired Minecraft 1.21.11 server baseline from a pregenerated world."""

import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
from datetime import datetime, timezone
import hashlib
import json
import math
import os
from pathlib import Path
import platform
import re
import shutil
import socket
import stat
import statistics
import subprocess
import sys
import time
import zipfile

from probe import HOST, PROTOCOL, query
from process_metrics import metrics_for

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
sys.path.insert(0, str(HERE.parent / 'flat-world-prepare'))
from anvil import level_data  # Reuse the repository's typed NBT reader.

VERSION = '1.21.11'
DATA_VERSION = 4671
MOJANG_SHA256 = 'f83b8e093865806f931c7e34aae41b177d4c076335263dd124c75d6d65dd1726'
MOJANG_URL = 'https://piston-data.mojang.com/v1/objects/64bb6d763bed0a9f1d632ec347938594144943ed/server.jar'
READY = {'astrium': re.compile(rb'\[host\] holding for \d+ s \(net port=(\d+)\)'),
         'mojang': re.compile(rb'Done \([0-9.]+s\)! For help')}
CLEAN_SHUTDOWN = {'astrium': b'G1-OK', 'mojang': b'Stopping server'}
LIMITATIONS = [
    'Idle and server-list status use zero logged-in players. These phases do not test PLAY, chunk streaming or gameplay.',
    'The shared pregenerated input does not establish equal active chunks, entity simulation, dimensions, or autosave work.',
    'Current AstriumCore has an embedded JVM with -Xmx256m and a built-in demo listener. Mojang uses the recorded explicit heap flags.',
    'Status JSON content and its frame count/size can differ. Requests validate protocol, player count and echoed pong only.',
    'Filesystem cache state is uncontrolled. Staging verifies file hashes and may populate the OS cache.',
    'Mojang starts with an empty bundler directory in each run; startup includes first-time extraction.',
    'The two startup log markers represent different lifecycle points; the same status/pong probe follows each marker.',
    'A different loopback port per process avoids bind and TIME_WAIT interference between runs.',
    'No per-tick, allocation or GC measurement is inferred from these phases.',
]


def digest(path):
    with path.open('rb') as file:
        return hashlib.file_digest(file, 'sha256').hexdigest()


def write_json(path, data):
    path.write_text(json.dumps(data, indent=2, ensure_ascii=False, allow_nan=False) + '\n', encoding='utf-8')


def record(file, data):
    file.write(json.dumps(data, ensure_ascii=False, allow_nan=False) + '\n')


def scan_tree(root, reject_lock=False):
    files = {}
    for folder, dirs, names in os.walk(root, followlinks=False):
        for name in sorted(dirs + names):
            path = Path(folder) / name
            info = path.lstat()
            if path.is_symlink() or getattr(info, 'st_file_attributes', 0) & 0x400:
                raise ValueError(f'linked or reparse-point input is unsupported: {path}')
            if reject_lock and name == 'session.lock':
                raise ValueError(f'use an offline world snapshot without session.lock: {path}')
            if stat.S_ISREG(info.st_mode):
                files[path.relative_to(root).as_posix()] = digest(path)
            elif not stat.S_ISDIR(info.st_mode):
                raise ValueError(f'input must be a regular file or directory: {path}')
    return dict(sorted(files.items()))


def manifest_id(files):
    return hashlib.sha256(json.dumps(files, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def validate_world(world, seed):
    files = scan_tree(world, reject_lock=True)
    if not any(name.startswith('region/') and name.endswith('.mca') for name in files):
        raise ValueError('snapshot needs pregenerated overworld region files')
    data = level_data(world)
    if data['DataVersion'].as_kind(3) != DATA_VERSION or data['Version']['Name'].as_kind(8) != VERSION:
        raise ValueError('snapshot is not a Minecraft 1.21.11 save')
    if data['initialized'].as_kind(1) != 1:
        raise ValueError('snapshot is not initialized')
    settings = data['WorldGenSettings']
    actual_seed = settings['seed'].as_kind(4)
    if actual_seed != seed:
        raise ValueError(f'expected world seed {seed}, found {actual_seed} in level.dat')
    overworld = settings['dimensions']['minecraft:overworld']
    if (overworld['type'].as_kind(8) != 'minecraft:overworld'
            or overworld['generator']['type'].as_kind(8) != 'minecraft:flat'):
        raise ValueError('use a standard-height flat overworld for this baseline')
    enabled_kind, enabled_tags = data['DataPacks']['Enabled'].as_kind(9)
    if enabled_kind != 8 or [tag.value for tag in enabled_tags] != ['vanilla']:
        raise ValueError('snapshot must enable only the vanilla datapack')
    if any(name.startswith('datapacks/') for name in files):
        raise ValueError('remove custom datapacks from the prepared snapshot before benchmarking')
    rules = data.get('game_rules')
    if rules is None:
        rules = data.get('GameRules')
    observed_rules = {key: val.value for key, val in rules.as_kind(10).items() if val.kind in (1, 2, 3, 4, 8)} if rules else {}
    return files, {'data_version': DATA_VERSION, 'seed': actual_seed, 'enabled_packs': ['vanilla'],
                   'generator': 'minecraft:flat', 'game_rules': observed_rules}


def settings(args):
    return {
        'server-ip': HOST, 'server-port': args.port, 'online-mode': 'false',
        'enforce-secure-profile': 'false', 'enable-status': 'true', 'enable-rcon': 'false',
        'enable-query': 'false', 'management-server-enabled': 'false', 'white-list': 'false',
        'level-name': 'world', 'level-type': 'minecraft:flat', 'level-seed': args.seed,
        'view-distance': args.view_distance, 'simulation-distance': args.simulation_distance,
        'max-players': args.max_players, 'pause-when-empty-seconds': -1, 'spawn-protection': 0,
        'gamemode': 'survival', 'force-gamemode': 'true', 'difficulty': 'peaceful',
        'spawn-monsters': 'false', 'generate-structures': 'false', 'allow-nether': 'true',
        'network-compression-threshold': 256, 'region-file-compression': 'deflate',
        'sync-chunk-writes': 'true', 'motd': 'Paired 1.21.11 baseline',
    }


def property_text(profile):
    return ''.join(f'{key}={value}\n' for key, value in profile.items())


def executable_identity(path):
    return {'path': str(path), 'bytes': path.stat().st_size, 'sha256': digest(path)}


def release_metadata(path):
    return dict(line.rstrip().replace('"', '').split('=', 1)
                for line in path.read_text(encoding='utf-8').splitlines() if '=' in line)


def dependencies(path, repo):
    files = []
    raw = path.read_text(encoding='utf-8-sig').replace('"', '').replace('\r', '').replace('\n', '')
    for name in raw.split(';'):
        if not name:
            continue
        item = repo / name
        if item.name.startswith(('paper-api', 'asm-')) or '/org/ow2/asm/' in item.as_posix():
            continue  # Same capability exclusions as the host's classpath loader.
        if not item.is_file():
            raise ValueError(f'AstriumCore runtime dependency is missing: {item}')
        if ';' in str(item):
            raise ValueError(f'AstriumCore dependency path contains a classpath separator: {item}')
        files.append(item.resolve())
    if not files:
        raise ValueError('AstriumCore dependency manifest has no usable entries')
    return files


def trace_template(value):
    parts = json.loads(value)
    if not isinstance(parts, list) or not parts or any(not isinstance(part, str) or not part for part in parts):
        raise ValueError('trace command must be a nonempty JSON array of argv strings')
    if '{pid}' not in ''.join(parts):
        raise ValueError('trace command must contain {pid}')
    for part in parts:
        part.format(pid=123, run_dir='run', endpoint='endpoint')
    return parts


def project_identity(repo):
    try:
        return subprocess.check_output(['git', '-C', str(repo), 'rev-parse', 'HEAD'],
                                       text=True, stderr=subprocess.DEVNULL, timeout=5).strip()
    except (OSError, subprocess.SubprocessError):
        return None


def prepare(args):
    args.repo = args.repo.resolve(strict=True)
    for name in ('world', 'jdk', 'server_jar', 'astrium_host', 'bridge', 'rt_classes', 'demo_classes', 'deps'):
        path = getattr(args, name)
        if path.is_symlink() or getattr(path.lstat() if path.exists() else None, 'st_file_attributes', 0) & 0x400:
            raise ValueError(f'linked root argument is unsupported: {path}')
        setattr(args, name, path.resolve(strict=True))
    args.java = args.jdk / 'bin' / ('java.exe' if os.name == 'nt' else 'java')
    args.out = args.out.resolve()
    if args.out.exists():
        raise ValueError('output directory must not already exist')
    if args.out == args.world or args.out.is_relative_to(args.world):
        raise ValueError('output directory must be outside the master world')
    if not args.out.parent.is_dir():
        raise ValueError('output directory parent must already exist')
    if args.mode == 'run' and not args.accept_eula:
        raise ValueError('a benchmark run requires --accept-eula for the Mojang server')
    if args.status_rate * args.measure_seconds < 1 or args.status_rate * args.measure_seconds > 100_000:
        raise ValueError('the status plan must contain 1–100000 requests per run')
    metadata = release_metadata(args.jdk / 'release')
    if metadata.get('JAVA_VERSION') != '21.0.3' or not metadata.get('JAVA_RUNTIME_VERSION', '').startswith('21.0.3+9'):
        raise ValueError('expected the pinned JDK 21.0.3+9')
    jvm = args.jdk / ('bin/server/jvm.dll' if os.name == 'nt' else 'lib/server/libjvm.so')
    world_files, world_info = validate_world(args.world, args.seed)
    mojang = executable_identity(args.server_jar)
    if mojang['sha256'] != MOJANG_SHA256:
        raise ValueError('Mojang server jar SHA-256 does not match the pinned original')
    with zipfile.ZipFile(args.server_jar) as archive:
        version = json.loads(archive.read('version.json'))
    if version.get('id') != VERSION or version.get('protocol_version') != PROTOCOL:
        raise ValueError('Mojang server jar reports an unexpected version or protocol')
    args.dependencies = dependencies(args.deps, args.repo)
    runtime_files = {key: scan_tree(getattr(args, key)) for key in ('rt_classes', 'demo_classes')}
    for key, files in runtime_files.items():
        if not any(name.endswith('.class') for name in files):
            raise ValueError(f'{key} has no compiled Java classes')
    # The archive from the production checkout binds its cwd and classpath. The isolated baseline
    # stages the same class tree for each Astrium repetition; its explicit --classes disables AppCDS.
    trace = trace_template(args.trace_command) if args.trace_command else None
    tick_profile = bool(args.astrium_ticks)
    args.hold_seconds = math.ceil(args.warmup_seconds + args.measure_seconds + 2)
    plan = {
        'schema': 1, 'game_version': VERSION, 'protocol': PROTOCOL, 'world': str(args.world),
        'world_metadata': world_info, 'world_manifest_sha256': manifest_id(world_files),
        'world_files': world_files, 'source_git_head': project_identity(args.repo),
        'harness_files': {path.name: digest(path) for path in sorted(HERE.glob('*.py'))},
        'source_inputs': {name: digest(args.repo / name) for name in (
            'native/src/host/main.cpp', 'native/src/host/jvm_host.cpp', 'native/CMakeLists.txt',
            'java/rt/src/com/mcchajian/rt/Bootstrap.java',
        ) if (args.repo / name).is_file()},
        'machine': {'hostname': platform.node(), 'platform': platform.platform(),
                    'logical_processors': os.cpu_count(), 'python': sys.version,
                    'cpu_affinity': sorted(os.sched_getaffinity(0)) if hasattr(os, 'sched_getaffinity') else None},
        'java': executable_identity(args.java), 'jvm': executable_identity(jvm), 'java_release': metadata,
        'mojang_jar': {**mojang, 'official_url': MOJANG_URL},
        'astrium_host': executable_identity(args.astrium_host), 'astrium_bridge': executable_identity(args.bridge),
        'astrium_runtime_classes': runtime_files, 'astrium_runtime_deps': [executable_identity(p) for p in args.dependencies],
        'astrium_class_data_sharing': 'application archive disabled by explicit --classes',
        'properties': settings(args), 'repetitions': args.repetitions, 'store_area': args.store_area,
        'first_port': args.port,
        'windows': {'warmup_s': args.warmup_seconds, 'measure_s': args.measure_seconds,
                    'status_rate_per_s': args.status_rate, 'status_parallelism': args.status_parallelism,
                    'startup_timeout_s': args.startup_timeout, 'status_timeout_s': args.status_timeout,
                    'shutdown_timeout_s': args.shutdown_timeout},
        'external_trace_command': trace, 'astrium_tick_csv': tick_profile, 'limitations': LIMITATIONS,
        'runs': [],
    }
    for workload in args.workloads:
        for repeat in range(1, args.repetitions + 1):
            for name in (('astrium', 'mojang') if repeat % 2 else ('mojang', 'astrium')):
                run_dir = args.out / workload / f'{repeat:02d}' / name
                port = args.port + len(plan['runs'])
                plan['runs'].append({'workload': workload, 'repetition': repeat, 'endpoint': name,
                                     'run_dir': str(run_dir), 'port': port,
                                     'argv': command(args, name, run_dir, port)})
    return plan


def command(args, endpoint, run_dir, port):
    if endpoint == 'mojang':
        return [str(args.java), '-XX:+UseG1GC', f'-Xms{args.mojang_xms}', f'-Xmx{args.mojang_xmx}',
                '-jar', str(args.server_jar), 'nogui']
    host = run_dir / 'native' / args.astrium_host.name
    classes = os.pathsep.join(str(run_dir / folder) for folder in ('runtime/rt', 'runtime/demo'))
    return [str(host), '40', '--fast', '--no-probe', '--classes', classes,
            '--store-attach', str(run_dir / 'world/region'), '--store-area', str(args.store_area),
            '--hold-seconds', str(args.hold_seconds), '--net-port', str(port), '--bind-ip', HOST,
            '--server-properties', str(run_dir / 'server.properties')]


def stage(args, run, plan):
    root = Path(run['run_dir'])
    root.mkdir(parents=True)
    shutil.copytree(args.world, root / 'world')
    if scan_tree(root / 'world', reject_lock=True) != plan['world_files']:
        raise RuntimeError('world snapshot changed during staging')
    profile = {**plan['properties'], 'server-port': run['port']}
    (root / 'server.properties').write_text(property_text(profile), encoding='ascii', newline='\n')
    if run['endpoint'] == 'mojang':
        if digest(args.server_jar) != plan['mojang_jar']['sha256']:
            raise RuntimeError('Mojang jar changed after fingerprinting')
        (root / 'eula.txt').write_text('eula=true\n', encoding='ascii')
        return root
    (root / 'native').mkdir()
    for name in ('astrium_host', 'bridge'):
        source = getattr(args, name)
        target = Path(shutil.copy2(source, root / 'native'))
        artifact_key = 'astrium_bridge' if name == 'bridge' else name
        if digest(target) != plan[artifact_key]['sha256']:
            raise RuntimeError(f'{source.name} changed during staging')
    for key, suffix in (('rt_classes', 'rt'), ('demo_classes', 'demo')):
        target = root / 'runtime' / suffix
        shutil.copytree(getattr(args, key), target)
        if scan_tree(target) != plan['astrium_runtime_classes'][key]:
            raise RuntimeError(f'{key} changed during staging')
    staged_deps = []
    for index, (source, identity) in enumerate(zip(args.dependencies, plan['astrium_runtime_deps'], strict=True)):
        target_dir = root / 'runtime/deps' / f'{index:03d}'
        target_dir.mkdir(parents=True)
        target = Path(shutil.copy2(source, target_dir))
        if digest(target) != identity['sha256']:
            raise RuntimeError(f'{source.name} changed during staging')
        staged_deps.append(str(target))
    deps_list = root / 'tools/codegen/deps-cp.txt'
    deps_list.parent.mkdir(parents=True)
    deps_list.write_text(';'.join(staged_deps), encoding='utf-8')
    return root


class LogReader:
    def __init__(self, log):
        self.log = log
        self.partial = b''

    def lines(self):
        data = self.partial + self.log.read()
        *lines, self.partial = data.split(b'\n')
        return lines


def observe_readiness(proc, endpoint, log, events, sampler, port, deadline):
    next_sample = 0.0
    while time.perf_counter() < deadline:
        if proc.poll() is not None:
            raise RuntimeError(f'{endpoint} exited before readiness (code {proc.returncode})')
        for line in log.lines():
            match = READY[endpoint].search(line)
            if match:
                if endpoint == 'astrium' and int(match.group(1)) != port:
                    raise RuntimeError('AstriumCore reported an unexpected listening port')
                now = time.perf_counter()
                record(events, {'phase': 'ready_marker', 't_s': now - sampler.origin,
                                'line': line.decode('utf-8', errors='replace').strip()})
                return now
        if time.perf_counter() >= next_sample:
            sampler.take('startup')
            next_sample = time.perf_counter() + 0.1
        time.sleep(0.02)
    raise TimeoutError(f'{endpoint} readiness marker timed out')


class Sampler:
    def __init__(self, metrics, output, origin):
        self.metrics = metrics
        self.output = output
        self.origin = origin
        self.points = []

    def take(self, phase):
        now = time.perf_counter()
        point = {'phase': phase, 't_s': now - self.origin, **self.metrics.sample()}
        record(self.output, point)
        self.points.append(point)
        return point


def sample_idle(proc, sampler, phase, until):
    next_sample = time.perf_counter()
    while time.perf_counter() < until:
        if proc.poll() is not None:
            if phase == 'post_measure' and until - time.perf_counter() <= 0.1:
                return
            raise RuntimeError(f'server exited during {phase} (code {proc.returncode})')
        if time.perf_counter() >= next_sample:
            sampler.take(phase)
            next_sample += 1
        time.sleep(max(0, min(0.1, until - time.perf_counter())))


def perform_status(args, port, due, sequence, origin):
    start = time.perf_counter()
    result = {'sequence': sequence, 'scheduled_s': due - origin, 'start_s': start - origin,
              'dispatch_lag_ms': (start - due) * 1000}
    try:
        result.update(query(port, args.status_timeout, sequence, args.max_players))
        result['ok'] = True
    except (OSError, ValueError) as exc:
        result.update(ok=False, error=str(exc))
    result['finish_s'] = time.perf_counter() - origin
    return result


def sample_status(args, port, proc, sampler, output, start, until):
    total = math.floor(args.measure_seconds * args.status_rate)
    planned = [(index, start + index / args.status_rate) for index in range(total)]
    pending = set()
    results = []
    index = 0
    next_sample = start
    with ThreadPoolExecutor(max_workers=args.status_parallelism) as pool:
        while index < total or pending or time.perf_counter() < until:
            if proc.poll() is not None:
                raise RuntimeError(f'server exited during status workload (code {proc.returncode})')
            now = time.perf_counter()
            for future in tuple(pending):
                if future.done():
                    pending.remove(future)
                    result = future.result()
                    results.append(result)
                    record(output, result)
            while index < total and planned[index][1] <= now:
                number, due = planned[index]
                if len(pending) == args.status_parallelism or now >= until:
                    result = {'ok': False, 'sequence': number, 'scheduled_s': due - sampler.origin,
                              'error': 'driver concurrency/deadline exceeded before dispatch'}
                    results.append(result)
                    record(output, result)
                else:
                    pending.add(pool.submit(perform_status, args, port, due, number, sampler.origin))
                index += 1
            if next_sample <= now < until:
                sampler.take('measure')
                next_sample += 1
            if index < total or pending or now < until:
                time.sleep(0.005)
    return results


def percentile(values, fraction):
    return sorted(values)[max(0, math.ceil(len(values) * fraction) - 1)] if values else None


def distribution(values):
    values = [value for value in values if value is not None]
    if not values:
        return None
    return {'n': len(values), 'min': min(values), 'median': statistics.median(values),
            'p95': percentile(values, 0.95), 'p99': percentile(values, 0.99), 'max': max(values)}


def summarize_metrics(points):
    phases = {}
    for name in ('startup', 'warmup', 'measure', 'shutdown'):
        samples = [p for p in points if p['phase'] == name]
        if not samples:
            continue
        keys = [key for key in samples[0] if key.endswith('_bytes')]
        phases[name] = {key: distribution([row.get(key) for row in samples]) for key in keys}
        phases[name]['samples'] = len(samples)
        first, last = samples[0], samples[-1]
        elapsed = last['t_s'] - first['t_s']
        cpu = (last['user_cpu_s'] - first['user_cpu_s']) + (last['kernel_cpu_s'] - first['kernel_cpu_s'])
        phases[name]['sample_span_s'] = elapsed
        phases[name]['cpu_time_s'] = cpu if elapsed > 0 else None
        phases[name]['cpu_cores'] = cpu / elapsed if elapsed > 0 else None
        host_total = last['system_cpu_total_s'] - first['system_cpu_total_s']
        host_idle = last['system_cpu_idle_s'] - first['system_cpu_idle_s']
        phases[name]['system_cpu_busy_pct'] = 100 * (host_total - host_idle) / host_total if host_total > 0 else None
    return phases


def summarize_status(rows, seconds):
    ok = [row for row in rows if row['ok']]
    return {'attempted': len(rows), 'succeeded': len(ok), 'failed': len(rows) - len(ok),
            'successful_per_s': len(ok) / seconds,
            'latency_ms': distribution([row['status_and_ping_ms'] for row in ok]),
            'status_only_latency_ms': distribution([row['status_ms'] for row in ok]),
            'c2s_total_frame_bytes': sum(row['c2s_frame_bytes'] for row in ok),
            's2c_total_frame_bytes': sum(row['s2c_frame_bytes'] for row in ok),
            'dispatch_lag_ms': distribution([row.get('dispatch_lag_ms') for row in rows])}


def clean_env(args, root, endpoint):
    ignored = {'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'CLASSPATH'}
    env = {k: v for k, v in os.environ.items() if k.upper() not in ignored and not k.upper().startswith('MCCHAJIAN_')}
    env['JAVA_HOME'] = str(args.jdk)
    env['PATH'] = os.pathsep.join((str(args.jdk / 'bin'), str(root / 'native'), env.get('PATH', '')))
    if os.name != 'nt':
        env['LD_LIBRARY_PATH'] = os.pathsep.join((str(root / 'native'), str(args.jdk / 'lib/server'),
                                                env.get('LD_LIBRARY_PATH', ''))).rstrip(os.pathsep)
    if endpoint == 'astrium' and args.astrium_ticks:
        env['MCCHAJIAN_HOLD_TICK_CSV'] = str(root / 'astrium-ticks.csv')
    return env


def stop_process(proc):
    if proc.poll() is None:
        proc.kill()
        proc.wait(timeout=10)


def waiter(proc, sampler, seconds, begin):
    deadline = begin + seconds
    next_sample = begin
    while proc.poll() is None:
        now = time.perf_counter()
        if now >= deadline:
            raise TimeoutError('graceful server shutdown timed out')
        if now >= next_sample:
            try:
                sampler.take('shutdown')
            except OSError:
                if proc.poll() is None:
                    raise
            next_sample += 1
        time.sleep(0.05)
    return time.perf_counter()


def start_trace(stack, plan, endpoint, root, pid):
    if not plan['external_trace_command']:
        return None
    argv = [part.format(pid=pid, run_dir=str(root), endpoint=endpoint) for part in plan['external_trace_command']]
    output = stack.enter_context((root / 'trace.log').open('wb'))
    proc = subprocess.Popen(argv, cwd=root, stdin=subprocess.DEVNULL, stdout=output, stderr=subprocess.STDOUT)
    stack.callback(stop_process, proc)
    return proc


def run_one(args, run, plan):
    root = stage(args, run, plan)
    endpoint = run['endpoint']
    for artifact in ('java', 'jvm'):
        identity = plan[artifact]
        if digest(Path(identity['path'])) != identity['sha256']:
            raise RuntimeError(f'{artifact} changed after fingerprinting')
    port = run['port']
    result = {**run, 'world_manifest_sha256': plan['world_manifest_sha256'], 'valid': False}
    log_path = root / 'server.log'
    with ExitStack() as stack:
        events = stack.enter_context((root / 'events.jsonl').open('w', encoding='utf-8', buffering=1))
        sample_file = stack.enter_context((root / 'samples.jsonl').open('w', encoding='utf-8', buffering=1))
        status_file = stack.enter_context((root / 'status.jsonl').open('w', encoding='utf-8', buffering=1))
        log_sink = stack.enter_context(log_path.open('wb'))
        log = LogReader(stack.enter_context(log_path.open('rb')))
        with socket.socket() as test:
            if os.name == 'nt':
                test.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
            test.bind((HOST, port))
        record(events, {'phase': 'launch', 'utc': datetime.now(timezone.utc).isoformat()})
        started = time.perf_counter()
        proc = stack.enter_context(subprocess.Popen(run['argv'], cwd=root, stdin=(
            subprocess.PIPE if endpoint == 'mojang' else subprocess.DEVNULL), stdout=log_sink,
            stderr=subprocess.STDOUT, env=clean_env(args, root, endpoint)))
        stack.callback(stop_process, proc)
        result['pid'] = proc.pid
        system_metrics = metrics_for(proc.pid)
        stack.callback(system_metrics.close)
        sampler = Sampler(system_metrics, sample_file, started)
        try:
            ready = observe_readiness(proc, endpoint, log, events, sampler, port, started + args.startup_timeout)
            result['startup_marker_s'] = ready - started
            validate = query(port, args.status_timeout, 0, args.max_players)
            result['startup_status_s'] = time.perf_counter() - started
            result['readiness_status'] = validate
            result['ready_attribution'] = system_metrics.attribution()
            record(events, {'phase': 'ready_status', 't_s': result['startup_status_s'], **validate})
            trace = start_trace(stack, plan, endpoint, root, proc.pid)
            warm_boundary = ready + args.warmup_seconds
            end_boundary = warm_boundary + args.measure_seconds
            sampler.take('warmup')
            sample_idle(proc, sampler, 'warmup', warm_boundary)
            measurement_start = time.perf_counter()
            record(events, {'phase': 'measure_start', 't_s': measurement_start - started})
            if measurement_start >= end_boundary:
                raise RuntimeError('readiness or warmup overran the measurement window')
            rows = []
            if run['workload'] == 'status':
                rows = sample_status(args, port, proc, sampler, status_file, warm_boundary, end_boundary)
            else:
                sample_idle(proc, sampler, 'measure', end_boundary)
            sampler.take('measure')
            result['measurement_elapsed_s'] = time.perf_counter() - measurement_start
            result['measure_end_attribution'] = system_metrics.attribution()
            record(events, {'phase': 'measure_end', 't_s': time.perf_counter() - started})
            shutdown_start = ready + args.hold_seconds
            sample_idle(proc, sampler, 'post_measure', shutdown_start)
            if endpoint == 'mojang':
                proc.stdin.write(b'stop\n')
                proc.stdin.flush()
            record(events, {'phase': 'shutdown', 't_s': time.perf_counter() - started})
            exited = waiter(proc, sampler, args.shutdown_timeout, shutdown_start)
            result['exit_code'] = proc.returncode
            result['total_s'] = exited - started
            result['shutdown_s_from_timer'] = max(0, exited - shutdown_start)
            result['status'] = summarize_status(rows, args.measure_seconds) if rows else None
            if trace is not None:
                try:
                    trace.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    stop_process(trace)
                    result['trace_forced_stop'] = True
                result['trace_exit_code'] = trace.returncode
            last_lines = b'\n'.join(log.lines())
            if proc.returncode != 0 or CLEAN_SHUTDOWN[endpoint] not in last_lines:
                raise RuntimeError('server did not exit cleanly; see server.log')
            if endpoint == 'astrium' and b'[worldsave]' in last_lines and '写回失败'.encode() in last_lines:
                raise RuntimeError('AstriumCore reported an error saving the disposable world')
            if endpoint == 'astrium' and args.astrium_ticks and not (root / 'astrium-ticks.csv').is_file():
                raise RuntimeError('requested AstriumCore tick CSV is missing')
            if trace is not None and trace.returncode != 0:
                raise RuntimeError('external trace did not exit successfully; see trace.log')
            if rows and any(not row['ok'] for row in rows):
                raise RuntimeError('one or more status transactions failed; see status.jsonl')
            result['valid'] = True
        except (OSError, RuntimeError, ValueError) as exc:
            result['error'] = str(exc)
            if proc.poll() is None:
                if endpoint == 'mojang':
                    try:
                        proc.stdin.write(b'stop\n')
                        proc.stdin.flush()
                        proc.wait(timeout=args.shutdown_timeout)
                    except (OSError, subprocess.TimeoutExpired):
                        pass
                else:
                    try:
                        proc.wait(timeout=args.hold_seconds + args.shutdown_timeout)
                    except subprocess.TimeoutExpired:
                        pass
                if proc.poll() is None:
                    result['forced_stop'] = True
                    stop_process(proc)
            result['exit_code'] = proc.returncode
        finally:
            result['memory_cpu'] = summarize_metrics(sampler.points)
            if sampler.points:
                result['last_observed_cpu_s'] = sampler.points[-1]['user_cpu_s'] + sampler.points[-1]['kernel_cpu_s']
    write_json(root / 'result.json', result)
    return result


def paired_summaries(results):
    paired = {}
    for result in results:
        paired.setdefault((result['workload'], result['repetition']), {})[result['endpoint']] = result
    summary = {}
    for workload, repeat in paired:
        sides = paired[workload, repeat]
        group = summary.setdefault(workload, {'valid_pairs': 0, 'invalid_pairs': [], 'endpoints': {}})
        if len(sides) != 2 or not all(side['valid'] for side in sides.values()):
            group['invalid_pairs'].append(repeat)
            continue
        group['valid_pairs'] += 1
        for endpoint, result in sides.items():
            cells = group['endpoints'].setdefault(endpoint, {})
            for key in ('startup_marker_s', 'startup_status_s', 'measurement_elapsed_s', 'shutdown_s_from_timer'):
                cells.setdefault(key, []).append(result.get(key))
            measure = result['memory_cpu'].get('measure', {})
            for key in ('rss_bytes', 'private_bytes', 'private_rss_bytes', 'process_commit_bytes', 'system_commit_bytes'):
                cells.setdefault(f'measure_{key}_median', []).append((measure.get(key) or {}).get('median'))
            cells.setdefault('measure_cpu_cores', []).append(measure.get('cpu_cores'))
            cells.setdefault('measure_system_cpu_busy_pct', []).append(measure.get('system_cpu_busy_pct'))
            status = result.get('status')
            if status:
                cells.setdefault('status_latency_ms_median', []).append(status['latency_ms']['median'])
                cells.setdefault('status_latency_ms_p99', []).append(status['latency_ms']['p99'])
                for key in ('successful_per_s', 'c2s_total_frame_bytes', 's2c_total_frame_bytes'):
                    cells.setdefault(f'status_{key}', []).append(status[key])
    for group in summary.values():
        for cells in group['endpoints'].values():
            for key, values in cells.items():
                cells[key] = distribution(values)
    return summary


def positive_int(value):
    number = int(value)
    if number <= 0:
        raise argparse.ArgumentTypeError('expected a positive integer')
    return number


def positive_float(value):
    number = float(value)
    if not math.isfinite(number) or number <= 0:
        raise argparse.ArgumentTypeError('expected a finite positive number')
    return number


def heap_size(value):
    if re.fullmatch(r'[1-9][0-9]*[mMgG]', value) is None:
        raise argparse.ArgumentTypeError('expected a heap size such as 512M')
    return value


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mode', choices=('plan', 'run'), help='plan validates and prints JSON without launching')
    parser.add_argument('--repo', type=Path, default=REPO)
    parser.add_argument('--world', type=Path, required=True, help='offline 1.21.11 flat master snapshot')
    parser.add_argument('--out', type=Path, required=True, help='new output directory')
    parser.add_argument('--jdk', type=Path, required=True)
    parser.add_argument('--server-jar', type=Path)
    parser.add_argument('--astrium-host', type=Path)
    parser.add_argument('--bridge', type=Path)
    parser.add_argument('--rt-classes', type=Path)
    parser.add_argument('--demo-classes', type=Path)
    parser.add_argument('--deps', type=Path, help='AstriumCore dependency classpath manifest')
    parser.add_argument('--accept-eula', action='store_true')
    parser.add_argument('--workload', dest='workloads', choices=('idle', 'status'), action='append')
    parser.add_argument('--repetitions', type=positive_int, default=6)
    parser.add_argument('--warmup-seconds', type=positive_float, default=60)
    parser.add_argument('--measure-seconds', type=positive_float, default=120)
    parser.add_argument('--startup-timeout', type=positive_float, default=180)
    parser.add_argument('--shutdown-timeout', type=positive_float, default=90)
    parser.add_argument('--status-rate', type=positive_float, default=10)
    parser.add_argument('--status-timeout', type=positive_float, default=1)
    parser.add_argument('--status-parallelism', type=positive_int, default=4)
    parser.add_argument('--seed', type=int, default=1234567890)
    parser.add_argument('--view-distance', type=int, choices=range(2, 33), default=4)
    parser.add_argument('--simulation-distance', type=int, choices=range(3, 33), default=4)
    parser.add_argument('--store-area', type=int, choices=range(1, 65), default=16)
    parser.add_argument('--max-players', type=positive_int, default=10)
    parser.add_argument('--port', type=int, default=25585)
    parser.add_argument('--mojang-xms', type=heap_size, default='512M')
    parser.add_argument('--mojang-xmx', type=heap_size, default='2G')
    parser.add_argument('--trace-command', help='JSON argv array with {pid}, optionally {run_dir} and {endpoint}')
    parser.add_argument('--astrium-ticks', action='store_true', help='diagnostic pass with a native CSV-capable build')
    args = parser.parse_args(argv)
    if not 1024 <= args.port <= 65535 or not -(2**63) <= args.seed < 2**63:
        parser.error('port must be 1024–65535 and seed must be signed 64-bit')
    if args.status_timeout > 1:
        parser.error('status timeout must fit the server hold guard (≤1 s)')
    if args.warmup_seconds < args.status_timeout:
        parser.error('warmup must allow the readiness status transaction to complete')
    if args.status_parallelism > 256:
        parser.error('parallel status limit is 256')
    if args.workloads is None:
        args.workloads = ['idle', 'status']
    elif len(set(args.workloads)) != len(args.workloads):
        parser.error('each workload can appear once')
    if args.port + len(args.workloads) * args.repetitions * 2 - 1 > 65535:
        parser.error('run plan exceeds the range of loopback ports')
    args.server_jar = args.server_jar or args.repo / '_testserver/cache/mojang_1.21.11.jar'
    rel = args.repo / 'build/native/msvc-x64-rel'
    args.astrium_host = args.astrium_host or rel / 'mcchajian_host.exe'
    args.bridge = args.bridge or args.astrium_host.with_name('mcchajian_bridge.dll' if os.name == 'nt' else 'libmcchajian_bridge.so')
    args.rt_classes = args.rt_classes or args.repo / 'java/rt/build/classes'
    args.demo_classes = args.demo_classes or args.repo / 'java/demo/build/classes'
    args.deps = args.deps or args.repo / 'tools/codegen/deps-cp.txt'
    return args


def main():
    args = parse_args()
    try:
        plan = prepare(args)
        if args.mode == 'plan':
            print(json.dumps(plan, indent=2, ensure_ascii=True))
            return 0
        args.out.mkdir()
        write_json(args.out / 'manifest.json', plan)
        results = []
        for run in plan['runs']:
            print(f"{run['workload']} {run['repetition']:02d} {run['endpoint']}", flush=True)
            try:
                result = run_one(args, run, plan)
            except (OSError, RuntimeError, ValueError) as exc:
                result = {**run, 'valid': False, 'error': str(exc)}
                path = Path(run['run_dir'])
                if path.is_dir():
                    write_json(path / 'result.json', result)
            results.append(result)
            write_json(args.out / 'summary.json', {'runs': results, 'paired': paired_summaries(results)})
        if scan_tree(args.world, reject_lock=True) != plan['world_files']:
            raise RuntimeError('master world changed during the experiment')
        print(args.out / 'summary.json')
        return 0 if all(result['valid'] for result in results) else 1
    except (OSError, RuntimeError, ValueError, KeyError, zipfile.BadZipFile) as exc:
        print(f'server-bench: {exc}', file=sys.stderr)
        return 2


if __name__ == '__main__':
    raise SystemExit(main())
