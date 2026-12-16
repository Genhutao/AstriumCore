"""Protocol 774 /setworldspawn regression, always on a new disposable world copy.

Run after building the native host and Java runtime:
    python tools/server-bench/worldspawn_probe.py
"""
import argparse
from contextlib import contextmanager
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import uuid

import functional_probe as fp
from command_probe import Probe, read_mcstr
from persistence_probe import nbt_read

ROOT = Path(__file__).resolve().parents[2]
DIM = 'minecraft:overworld'
OP = 'SpawnAdmin'


def packet(bot, pid, start=0):
    found = bot.wait_packet(lambda p: p[0] == pid, timeout=6, start=start)
    assert found, (bot.name, hex(pid), bot.error, 'missing packet')
    return found[1]


def check_spawn(bot, expected, start=0):
    body = packet(bot, 0x5F, start)
    dimension, off = read_mcstr(body)
    packed, yaw, pitch = struct.unpack('>qff', body[off:])
    actual = (*fp.unpack_block_pos(packed), yaw, pitch)
    assert dimension == DIM and actual == expected, (bot.name, dimension, actual, expected)


def check_position(bot, expected, start=0):
    body = packet(bot, 0x46, start)
    _, off = fp.read_vi(body)
    x, y, z, dx, dy, dz, yaw, pitch, flags = struct.unpack('>6d2fI', body[off:])
    assert (dx, dy, dz, flags) == (0, 0, 0, 0)
    actual = x, y, z, yaw, pitch
    assert actual == expected, (bot.name, actual, expected)


def check_fresh_join(bot, spawn):
    check_spawn(bot, spawn)
    x, y, z, yaw, pitch = spawn
    check_position(bot, (x + .5, y, z + .5, yaw, pitch))
    assert packet(bot, 0x5C) == fp.vi(x // 16) + fp.vi(z // 16), 'spawn chunk'


def check_level(path, expected):
    data = nbt_read(path)['Data']
    spawn = data['spawn']
    assert spawn['dimension'] == data['paperSpawnDimension'] == DIM
    actual = (*spawn['pos'], spawn['yaw'], spawn['pitch'])
    assert actual == expected, (path, actual, expected)
    return data


@contextmanager
def server(out, args, log):
    port = fp.free_port()
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env.update(ASTRIUM_LITE='0', MCCHAJIAN_OPS_JSON=str(out / 'ops.json'))
    classes = [ROOT / 'java/rt/build/classes', ROOT / 'java/demo/build/classes']
    if args.classes:
        classes.insert(0, args.classes.resolve())
    cmd = [str(args.host.resolve()), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(out / 'world/region'), '--store-area', '4',
           '--hold-seconds', '90', '--classes', os.pathsep.join(map(str, classes)), '--max-players', '8']
    with (out / log).open('wb') as stream:
        proc = subprocess.Popen(cmd, cwd=out, env=env, stdout=stream, stderr=subprocess.STDOUT)
        probe = Probe(out, port)
        bots = []

        def join(name):
            bot = probe.run_bot(name, len(bots) + 1, timeout=18)
            bots.append(bot)
            packet(bot, 0x10)  # wait for the connection's own permission-filtered command tree
            return bot

        def expect(bot, line, text):
            result, _ = probe.run(bot, line, text, timeout=5)
            assert text in result, (line, text, result, bot.error)

        try:
            admin = join(OP)
            assert fp.status_query(port)['version']['protocol'] == 774
            yield admin, join, expect
            admin.command('/stop')
            assert proc.wait(timeout=20) == 0, 'host failed to stop cleanly'
        finally:
            for bot in bots:
                bot.close()
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=10)


def run(out, args):
    deps = out / 'tools/codegen'
    deps.mkdir(parents=True)
    shutil.copyfile(ROOT / 'tools/codegen/deps-cp.txt', deps / 'deps-cp.txt')
    ops = [{'uuid': str(uuid.UUID(bytes=fp.offline_uuid(name))), 'name': name, 'level': 4,
            'bypassesPlayerLimit': False} for name in (OP, 'SpawnLive')]
    (out / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
    fixture = ROOT / 'fixtures/world-20261209'
    level = out / 'world/level.dat'
    shutil.copytree(fixture / 'region', level.parent / 'region')
    shutil.copytree(fixture / 'data', level.parent / 'data')
    shutil.copyfile(fixture / 'level.dat', level)
    original = check_level(level, (0, -59, 0, 0, 0))
    with server(out, args, 'first.log') as (admin, join, expect):
        peer = join('SpawnPeer')
        for bot in (admin, peer):
            check_fresh_join(bot, (0, -59, 0, 0, 0))
        tree = packet(admin, 0x10)
        assert fp.mcstr('setworldspawn') in tree and fp.mcstr('setworldspawn') not in packet(peer, 0x10)
        assert fp.mcstr('pos') + fp.vi(8) in tree and fp.mcstr('rotation') + fp.vi(29) in tree
        watch = [admin, peer]
        marks = {bot: len(bot.packets) for bot in watch}
        expect(peer, '/setworldspawn 12 80 10', 'do not have permission')
        for suffix in ('1', '1 2', '1 2 3 4', '1 2 3 4 5 6'):
            expect(admin, '/setworldspawn ' + suffix, 'Usage: /setworldspawn')
        for suffix in ('1.0 2 3', '+1 2 3', '1 2 ^', '^ ^ ~', '~1e3 ~ ~', '1 2 3 NaN 0',
                       '1 2 3 1 Infinity', '1 2 3 ^ ^', '2147483648 0 0'):
            expect(admin, '/setworldspawn ' + suffix, 'Invalid position or rotation')
        for suffix in ('30000000 1 1', '0 -20000001 0', '0 20000000 0', '0 1 -30000001'):
            expect(admin, '/setworldspawn ' + suffix, 'That position is outside the allowed boundaries.')
        print('PASS OP tree, non-OP denial, arity, strict numbers, mixed coordinates and bounds')

        def update(line, spawn):
            expect(admin, line, 'Set the world spawn point to')
            for bot in watch:
                check_spawn(bot, spawn, marks[bot])
                assert [p[0] for p in bot.packets[marks[bot]:] if p[0] in (0x5F, 0x46)] == [0x5F]
                marks[bot] = len(bot.packets)

        admin.send(0x1E, struct.pack('>3d2fB', -1.25, -59, 3.75, 90, 0, 1))
        update('/setworldspawn', (-2, -59, 3, 0, 0))
        update('/setworldspawn ^2 ^1 ^3', (-5, -58, 5, 0, 0))
        update('/setworldspawn ~.5 ~ ~-4 ~130 ~95', (-1, -59, -1, -140, 90))
        update('/setworldspawn 1 -59 3', (1, -59, 3, 0, 0))
        live = (-17, -59, 19, 42.5, -31.25)
        update('/setworldspawn -17 -59 19 402.5 -31.25', live)
        expect(admin, '/setworldspawn -17 -59 19 42.5 -31.25', 'Set the world spawn point to')
        fresh = join('SpawnLive')
        check_fresh_join(fresh, live)
        watch.append(fresh)
        marks[fresh] = len(fresh.packets)
        # No movement packet yet: PlayerRegistry must already know the 0x46 angles.
        expect(fresh, '/setworldspawn ~ ~ ~ ~ ~', '-17, -59, 19 [42.5, -31.25]')
        # A connected player predating the change must not use its join-time spawn.
        peer.send(0x0B, fp.vi(0))
        packet(peer, 0x50, marks[peer])
        check_position(peer, (-16.5, -59, 19.5, 42.5, -31.25), marks[peer])
        check_spawn(peer, live, marks[peer])
        assert sum(p[0] == 0x5F for p in peer.packets[marks[peer]:]) == 1
        marks[peer] = len(peer.packets)
        print('PASS broadcast, no teleport/duplicates, relative/local rotation, new join and respawn')
        # Simulate a missing target only in this disposable copy. Failure must not
        # create a replacement file or clear the dirty spawn before a retry.
        hidden = level.with_name('level.dat.held')
        level.rename(hidden)
        try:
            expect(admin, '/save-all', 'World save failed:')
            assert not level.exists()
        finally:
            hidden.rename(level)
        expect(admin, '/save-all flush', 'Saved the game')
        current = check_level(level, live)
        assert level.with_suffix('.dat.bak').read_bytes() == (fixture / 'level.dat').read_bytes()
        assert {k: v for k, v in current.items() if k != 'spawn'} == {
            k: v for k, v in original.items() if k != 'spawn'}
        final = (20, -59, -12, -180, -90)
        update('/setworldspawn 20 -59 -12 180 -100', final)
    check_level(level, final)
    print('PASS save-all preserved unrelated NBT; clean shutdown saved the later change')
    with server(out, args, 'restart.log') as (admin, join, expect):
        check_spawn(admin, final)
        check_position(admin, (-1.25, -59, 3.75, 90, 0))
        check_fresh_join(join('SpawnReload'), final)
    check_level(level, final)
    print('PASS restart: new spawn, rotation, center chunk and returning player position')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, default=ROOT / 'build/native/msvc-x64-rel/mcchajian_host.exe')
    parser.add_argument('--classes', type=Path, help='optional classpath prefix for a local incremental build')
    args = parser.parse_args()
    out = Path(tempfile.mkdtemp(prefix='worldspawn-', dir=ROOT / 'build'))
    print('Disposable world and host logs:', out, flush=True)
    run(out, args)
