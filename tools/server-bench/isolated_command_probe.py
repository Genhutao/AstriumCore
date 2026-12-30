"""Fresh disposable worlds and a real local host for the command integration probes."""
from __future__ import annotations

import json
import os
from pathlib import Path
import shutil
import subprocess
import time
import uuid
from zipfile import ZipFile

from command_probe import fp


def prepare_world(out, source):
    world = out / 'world'
    if world.exists():
        raise SystemExit('Use a fresh --out directory so an earlier world is never overwritten')
    shutil.copytree(source / 'region', world / 'region')
    if (source / 'level.dat').is_file():
        shutil.copyfile(source / 'level.dat', world / 'level.dat')
    (out / 'ops.json').write_text(json.dumps([{
        'uuid': str(uuid.UUID(bytes=fp.offline_uuid('ProbeA'))), 'name': 'ProbeA', 'level': 4,
        'bypassesPlayerLimit': False}]), encoding='utf8')
    return world


def compile_plugin(out: Path, classes: str, root: Path, folder: str, name: str, *, extra_sources=()):
    sources = Path(__file__).resolve().with_name(folder)
    deps = out / 'tools' / 'codegen'
    deps.mkdir(parents=True, exist_ok=True)
    cp = deps / 'deps-cp.txt'
    shutil.copyfile(root / 'tools/codegen/deps-cp.txt', cp)
    bytecode = out / 'classes'
    bytecode.mkdir()
    subprocess.run(['javac', '-J-Xmx128m', '-J-XX:ActiveProcessorCount=2', '-J-XX:TieredStopAtLevel=1',
                    '-encoding', 'UTF-8', '--release', '21', '-proc:none', '-cp',
                    classes + os.pathsep + cp.read_text(encoding='utf8').strip(),
                    '-d', str(bytecode), str(sources / (name + '.java')),
                    *(str(sources / source) for source in extra_sources)], check=True)
    plugins = out / 'plugins'
    plugins.mkdir()
    with ZipFile(plugins / (name + '.jar'), 'w') as archive:
        archive.write(sources / 'plugin.yml', 'plugin.yml')
        for f in bytecode.rglob('*.class'):
            archive.write(f, f.relative_to(bytecode).as_posix())
    return plugins


def boot(p, args, world, phase, action, *, with_bot=False):
    # Plugin-less probes need the same runtime dependencies as compiled plugin probes.
    cp = p.out / 'tools/codegen/deps-cp.txt'
    if not cp.is_file():
        cp.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(Path(__file__).resolve().parents[2] / 'tools/codegen/deps-cp.txt', cp)
    port = fp.free_port()
    p.port = port
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env['ASTRIUM_LITE'] = '0'
    env['MCCHAJIAN_OPS_JSON'] = str(p.out / 'ops.json')
    cmd = [str(args.host.resolve()), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(world / 'region'),
           '--store-area', '4', '--hold-seconds', '300', '--classes', args.classes,
           '--max-players', '4', '--motd', 'IsolatedCommandProbe']
    if args.plugins:
        cmd.extend(['--plugins', str((p.out / 'plugins').resolve())])
    with (p.out / (phase + '.log')).open('wb') as log:
        proc = subprocess.Popen(cmd, cwd=p.out, env=env, stdout=log, stderr=subprocess.STDOUT)
        bot = None
        try:
            deadline = time.monotonic() + 180
            while proc.poll() is None and time.monotonic() < deadline:
                try:
                    status = fp.status_query(port)
                    p.check(phase + '.status', status.get('version', {}).get('protocol') == 774)
                    break
                except OSError:
                    time.sleep(0.1)
            else:
                raise RuntimeError(phase + ' server did not start')
            bot = p.run_bot('ProbeA', 1, timeout=90, deadline_s=240)
            fp.wait_initial_sync(bot, timeout=120.0)
            p.check(phase + '.joined', bot.entity_id is not None)

            def expect(label, line, expected, timeout=20.0):
                return p.expect(phase + '.' + label, bot, line, expected, timeout)[0]

            if with_bot:
                action(expect, bot)
            else:
                action(expect)
            expect('flush', '/save-all flush', 'Saved the game')
            expect('stop', '/stop', 'Stopping the server')
            rc = proc.wait(timeout=90)
            p.check(phase + '.clean_exit', rc == 0, rc)
        finally:
            if bot is not None:
                bot.close()
            if proc.poll() is None:
                proc.kill()
                proc.wait(timeout=30)
