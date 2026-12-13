"""Run the pinned vanilla bundler against an isolated world copy."""

import hashlib
import os
import queue
import re
import shutil
import socket
import stat
import subprocess
import threading
import time
from pathlib import Path

from anvil import require

VERSION = '1.21.11'
DATA_VERSION = 4671
JAR_SHA256 = 'f83b8e093865806f931c7e34aae41b177d4c076335263dd124c75d6d65dd1726'
JAR_URL = 'https://piston-data.mojang.com/v1/objects/64bb6d763bed0a9f1d632ec347938594144943ed/server.jar'
BUKKIT_METADATA = b'''{"pack":{"description":"Data pack for resources provided by Bukkit plugins","min_format":[94,1],"max_format":[94,1]}}\n'''
ACK = re.compile(r'Marked chunk \[(-?\d+), (-?\d+)\] in minecraft:overworld to be force loaded')


def sha256(path):
    with path.open('rb') as file:
        return hashlib.file_digest(file, 'sha256').hexdigest()


def check_file_type(path, metadata):
    require(not stat.S_ISLNK(metadata.st_mode) and
            not (getattr(metadata, 'st_file_attributes', 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT),
            f"symlink or reparse point at {path}")
    require(stat.S_ISDIR(metadata.st_mode) or stat.S_ISREG(metadata.st_mode),
            f"unsupported filesystem entry at {path}")


def world_path(path):
    check_file_type(path, path.lstat())
    require(path.is_dir(), f"expected a directory at {path}")
    return path.resolve(strict=True)


def manifest(root):
    """SHA-256 by relative path, including companion regions and datapacks."""
    result = {}
    pending = [root]
    while pending:
        for path in pending.pop().iterdir():
            metadata = path.lstat()
            check_file_type(path, metadata)
            if stat.S_ISDIR(metadata.st_mode):
                pending.append(path)
            else:
                result[path.relative_to(root).as_posix()] = sha256(path)
    return result


def resolve_java(java):
    if java is None:
        home = os.environ.get('JAVA_HOME')
        java = str(Path(home) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')) if home else 'java'
    installed = shutil.which(java)
    require(installed is not None, f"Java executable unavailable: {java}")
    return str(Path(installed).resolve(strict=True))


def vanilla(run, jar, java, targets, seed, generation_seconds, dimension, missing_paper):
    """Use normal ticks, observed target acknowledgments, flush, and clean exit."""
    command = [java, '-Xms512M', '-Xmx2G', '-jar', str(jar), 'nogui']
    with socket.socket() as listener:
        listener.bind(('127.0.0.1', 0))
        port = listener.getsockname()[1]
    lines = {
        'server-ip': '127.0.0.1', 'server-port': port, 'level-name': 'world',
        'enable-rcon': 'false', 'enable-query': 'false', 'enable-status': 'false',
        'online-mode': 'true', 'white-list': 'true', 'enforce-whitelist': 'true',
        'view-distance': 2, 'simulation-distance': 3, 'pause-when-empty-seconds': -1,
        'sync-chunk-writes': 'true', 'region-file-compression': 'deflate', 'max-tick-time': -1,
        'spawn-monsters': 'true',
    }
    (run / 'server.properties').write_text(''.join(f'{key}={value}\n' for key, value in lines.items()), encoding='ascii')
    (run / 'eula.txt').write_text('eula=true\n', encoding='ascii')
    env = os.environ.copy()
    for key in ('JDK_JAVA_OPTIONS', 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS'):
        env.pop(key, None)
    messages = queue.Queue()
    start = time.perf_counter()
    proc = subprocess.Popen(command, cwd=run, stdin=subprocess.PIPE, stdout=subprocess.PIPE, env=env,
                            stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')

    def collect():
        try:
            with (run / 'console.log').open('w', encoding='utf-8') as log:
                for line in proc.stdout:
                    log.write(f'{time.perf_counter() - start:9.3f} {line}')
                    messages.put(line.strip())
        finally:
            messages.put(None)

    collector = threading.Thread(target=collect, daemon=True)
    collector.start()
    approved_missing_paper = re.compile(r'(?:Missing data pack|Unknown data pack) paper(?:[.!]|$)')
    pack_problem = re.compile(r'missing data pack|unknown data pack|failed to (?:load|read).*pack|'
                              r'errors? (?:in|loading) (?:registry|registries)', re.I)

    def expect(pattern, timeout):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            try:
                line = messages.get(timeout=max(0, end - time.monotonic()))
            except queue.Empty:
                break
            require(line is not None, f"Java exited before {pattern.pattern}: {proc.poll()}")
            if pack_problem.search(line):
                require(missing_paper and approved_missing_paper.search(line), f"official datapack error: {line}")
            match = pattern.search(line)
            if match:
                return match
        raise ValueError(f"timed out awaiting official console response {pattern.pattern}")

    def send(text):
        with (run / 'commands.log').open('a', encoding='ascii') as log:
            log.write(f'{time.perf_counter() - start:9.3f} {text}\n')
        proc.stdin.write(text + '\n')
        proc.stdin.flush()

    def stop():
        send('stop')
        return proc.wait(timeout=120)

    metrics = {'jar_sha256': JAR_SHA256, 'version': VERSION, 'java': java, 'port': port}
    execute = f'execute in {dimension} run '
    gametime = re.compile(r'The time is (\d+)')
    try:
        expect(re.compile(r'Done \(\S+\)! For help'), 180)
        metrics['startup_seconds'] = time.perf_counter() - start
        send('list')
        expect(re.compile(r'There are 0 of a max of \d+ players online'), 20)
        send(execute + 'seed')
        result = expect(re.compile(r'Seed: \[(-?\d+)\]'), 20)
        require(int(result[1]) == seed, "official console seed does not match level.dat")
        t = time.perf_counter()
        for x, z in targets:
            send(execute + f'forceload add {16 * x} {16 * z}')
        metrics['acknowledgments'] = [list(map(int, expect(ACK, 100).groups())) for _ in targets]
        require(metrics['acknowledgments'] == [list(c) for c in targets], "incorrect official forceload acknowledgments")
        metrics['forceload_seconds'] = time.perf_counter() - t
        send(execute + 'time query gametime')
        first = int(expect(gametime, 20)[1])
        t = time.perf_counter()
        time.sleep(generation_seconds)
        send(execute + 'time query gametime')
        last = int(expect(gametime, 20)[1])
        require(last > first, "official world did not advance normal game ticks")
        metrics['normal_ticks'] = last - first
        metrics['settle_seconds'] = time.perf_counter() - t
        t = time.perf_counter()
        send('save-all flush')
        expect(re.compile(r'Saved the game'), 120)
        metrics['flush_seconds'] = time.perf_counter() - t
        t = time.perf_counter()
        metrics['exit_code'] = stop()
        metrics['stop_seconds'] = time.perf_counter() - t
        require(metrics['exit_code'] == 0, "official server failed to shut down cleanly")
    except (ValueError, OSError, subprocess.TimeoutExpired) as error:
        details = (run / 'console.log').read_text(encoding='utf-8', errors='replace').splitlines()[-12:]
        raise ValueError(f'{error}\nOfficial console tail:\n' + '\n'.join(details)) from error
    finally:
        if proc.poll() is None:
            proc.kill()
            proc.wait(timeout=15)
        collector.join(timeout=10)
        proc.stdin.close()
        proc.stdout.close()
    return metrics
