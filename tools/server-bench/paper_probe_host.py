"""Isolated real-host fixture for Paper ABI probes. Never opens the input world for writes."""
from __future__ import annotations

import argparse
from contextlib import contextmanager
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import uuid
import zipfile

import functional_probe as fp
from command_probe import Probe, texts_since
from host_readiness import wait_for_host

ROOT = Path(__file__).resolve().parents[2]


def arguments(description):
    parser = argparse.ArgumentParser(description=description)
    parser.add_argument('--host', type=Path, default=ROOT / 'build/native/msvc-x64-rel/mcchajian_host.exe')
    parser.add_argument('--classes', type=Path, default=ROOT / 'java/rt/build/classes')
    parser.add_argument('--demo', type=Path, default=ROOT / 'java/demo/build/classes')
    parser.add_argument('--world-dir', type=Path, default=ROOT / 'fixtures/world-20261209')
    parser.add_argument('--out', type=Path, default=ROOT / 'build')
    parser.add_argument('--startup-timeout', type=float, default=240)
    return parser


def stage(args, prefix, admin):
    args.out.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix=prefix + '-', dir=args.out.resolve()))
    print('[paper] isolated world', out, flush=True)
    ops = [{'uuid': str(uuid.UUID(bytes=fp.offline_uuid(admin))), 'name': admin,
            'level': 4, 'bypassesPlayerLimit': False}]
    (out / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
    fixture = args.world_dir.resolve()
    for folder in ('region', 'data'):
        if (fixture / folder).is_dir():
            shutil.copytree(fixture / folder, out / 'world' / folder)
    shutil.copyfile(fixture / 'level.dat', out / 'world/level.dat')
    (out / 'tools/codegen').mkdir(parents=True)
    shutil.copyfile(ROOT / 'tools/codegen/deps-cp.txt', out / 'tools/codegen/deps-cp.txt')
    return out


def compile_plugin(out, folder, name):
    cp = (out / 'tools/codegen/deps-cp.txt').read_text(encoding='utf-8-sig').strip().strip('"')
    target = out / ('classes-' + name)
    target.mkdir()
    # Do not put Astrium classes on javac's search path. The plugin must link
    # against the public Paper signatures even when the host has a wrong stub.
    subprocess.run(['javac', '-encoding', 'UTF-8', '--release', '21', '-proc:none',
                    '-cp', cp, '-d', str(target), str(folder / (name + '.java'))], check=True)
    (out / 'plugins').mkdir(exist_ok=True)
    with zipfile.ZipFile(out / 'plugins' / (name + '.jar'), 'w') as jar:
        jar.write(folder / 'plugin.yml', 'plugin.yml')
        for path in target.rglob('*.class'):
            jar.write(path, path.relative_to(target))
    return target, cp


def command(bot, line, expected, timeout=15):
    start = len(bot.packets)
    bot.command(line)
    reply = bot.wait_packet(lambda p: p[0] == 0x77 and
                            (fp.body_has(p[1], expected) or b'executeFromNetwork' in p[1]
                             or b'PROBE ERROR' in p[1]), start=start, timeout=timeout)
    if not reply or not fp.body_has(reply[1], expected):
        raise AssertionError((line, expected, texts_since(bot, start), bot.error))
    return reply[1]


@contextmanager
def server(out, args, name, admin, *, properties=None, compatibility=None, capture=None, **options):
    port = fp.free_port()
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env.update(ASTRIUM_LITE='0', MCCHAJIAN_OPS_JSON=str(out / 'ops.json'), **options)
    cp = os.pathsep.join(map(str, [args.classes.resolve(), args.demo.resolve()]))
    cmd = [str(args.host.resolve()), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(out / 'world/region'), '--store-area', '4',
           '--hold-seconds', '300', '--classes', cp, '--max-players', '8', '--world-time', '6000',
           '--plugins', str(out / 'plugins')]
    for protocol, directory in (compatibility or {}).items():
        cmd += [f'--compat-{int(protocol)}', str(directory.resolve(strict=True))]
    if properties is not None:
        config = out / (name + '.properties')
        config.write_text(''.join(f'{key}={value}\n' for key, value in properties.items()), encoding='utf8')
        cmd += ['--server-properties', str(config)]
    log = out / (name + '.log')
    with log.open('wb') as stream:
        proc = subprocess.Popen(cmd, cwd=out, env=env, stdout=stream, stderr=subprocess.STDOUT)
        probe, bots = Probe(out, port), []
        probe.capture = capture

        def join(user):
            bot = probe.run_bot(user, len(bots) + 1, timeout=20)
            bots.append(bot)
            if not bot.wait_packet(lambda p: p[0] == 0x10, start=0, timeout=20):
                raise AssertionError(('no command tree', user, bot.error))
            return bot

        try:
            wait_for_host(proc, log, args.startup_timeout)
            bot = join(admin)
            assert fp.status_query(port)['version']['protocol'] == 774
            yield bot, join
            bot.command('/stop')
            assert proc.wait(timeout=45) == 0, 'host did not stop cleanly'
        finally:
            for bot in bots:
                bot.close()
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=10)
