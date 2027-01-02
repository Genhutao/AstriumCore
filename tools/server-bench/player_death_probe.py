#!/usr/bin/env python3
"""Exercise real Paper listeners, player death and XP orbs on an isolated 774 host."""
from __future__ import annotations

import argparse
from contextlib import contextmanager
import gzip
import json
import math
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import time
import uuid
import zipfile
import zlib

import functional_probe as fp
from command_probe import (Probe, decode_add_entities, decode_block_updates, decode_set_health, decode_sound_events,
                           item_spawns_since, pids_since, texts_since, wait_until)

ROOT = Path(__file__).resolve().parents[2]
PLUGIN = Path(__file__).resolve().with_name('player-death-probe')
ADMIN, VICTIM = 'DeathAdmin', 'DeathVictim'


def compile_plugin(out: Path, classes: Path, demo: Path, *, glide=False, crossbow=False, all_checks=False):
    target = out / 'probe-classes'
    target.mkdir()
    deps = ROOT / 'tools/codegen/deps-cp.txt'
    cp = deps.read_text(encoding='utf-8-sig').strip().strip('"')
    subprocess.run(['javac', '-encoding', 'UTF-8', '--release', '21', '-proc:none',
                    '-cp', cp, '-d', str(target), str(PLUGIN / 'PlayerDeathProbe.java'),
                    str(PLUGIN / 'VisibilityOwnerProbe.java'), str(PLUGIN / 'SwimProbe.java'),
                    str(PLUGIN / 'FarmProbe.java'), str(PLUGIN / 'HatchProbe.java'), str(PLUGIN / 'BottleProbe.java'), str(PLUGIN / 'SpectralProbe.java'), str(PLUGIN / 'ArrowProbe.java'), str(PLUGIN / 'CrossbowProbe.java'), str(PLUGIN / 'PearlProbe.java'), str(PLUGIN / 'KnockbackProbe.java'), str(PLUGIN / 'MobApiProbe.java')], check=True)
    tests = out / 'self-test'
    tests.mkdir()
    runtime = os.pathsep.join(map(str, [tests, classes.resolve(), demo.resolve(), cp]))
    subprocess.run(['javac', '-encoding', 'UTF-8', '--release', '21', '-proc:none',
                    '-cp', runtime, '-d', str(tests), str(PLUGIN / 'ExperiencePointsSelfTest.java'),
                    str(PLUGIN / 'SavedAbilitiesSelfTest.java'), str(PLUGIN / 'GliderComponentSelfTest.java')], check=True)
    subprocess.run(['java', '-ea', '-Xmx128m', '-cp', runtime,
                    'com.mcchajian.rt.bukkit.ExperiencePointsSelfTest'], check=True)
    subprocess.run(['java', '-ea', '-Xmx128m', '-cp', runtime,
                    'com.mcchajian.rt.bukkit.SavedAbilitiesSelfTest'], check=True)
    if crossbow:
        subprocess.run(['javac', '-encoding', 'UTF-8', '--release', '21', '-proc:none',
                        '-cp', runtime, '-d', str(tests), str(PLUGIN / 'CrossbowComponentSelfTest.java')], check=True)
        subprocess.run(['java', '-ea', '-Xmx128m', '-cp', runtime,
                        'com.mcchajian.rt.inventory.CrossbowComponentSelfTest'], check=True)
    if all_checks:
        subprocess.run(['javac', '-encoding', 'UTF-8', '--release', '21', '-proc:none',
                        '-cp', runtime, '-d', str(tests), str(PLUGIN / 'WireEntityUuidSelfTest.java')], check=True)
        subprocess.run(['java', '-ea', '-Xmx128m', '-cp', runtime,
                        'com.mcchajian.rt.entity.WireEntityUuidSelfTest'], check=True)
    if glide:
        subprocess.run(['java', '-ea', '-Xmx128m', '-cp', runtime,
                        'com.mcchajian.rt.inventory.GliderComponentSelfTest'], check=True)
    (out / 'plugins').mkdir()
    with zipfile.ZipFile(out / 'plugins/PlayerDeathProbe.jar', 'w') as jar:
        jar.write(PLUGIN / 'plugin.yml', 'plugin.yml')
        for path in target.rglob('*.class'):
            if path.name not in ('FarmProbe.class', 'HatchProbe.class', 'BottleProbe.class', 'SpectralProbe.class', 'CrossbowProbe.class', 'PearlProbe.class', 'ArrowProbe.class', 'VisibilityOwnerProbe.class', 'SwimProbe.class', 'KnockbackProbe.class', 'MobApiProbe.class'):
                jar.write(path, path.relative_to(target))
    (out / 'tools/codegen').mkdir(parents=True)
    # Load the second plugin only in the multi-owner visibility scenario.
    with zipfile.ZipFile(out / 'tools/VisibilityOwnerProbe.jar', 'w') as jar:
        jar.write(PLUGIN / 'visibility-owner.yml', 'plugin.yml')
        jar.write(target / 'probe/VisibilityOwnerProbe.class', 'probe/VisibilityOwnerProbe.class')
    with zipfile.ZipFile(out / 'tools/SwimProbe.jar', 'w') as jar:
        jar.write(PLUGIN / 'swim.yml', 'plugin.yml')
        jar.write(target / 'probe/SwimProbe.class', 'probe/SwimProbe.class')
    with zipfile.ZipFile(out / 'tools/KnockbackProbe.jar', 'w') as jar:
        jar.write(PLUGIN / 'knockback.yml', 'plugin.yml')
        jar.write(target / 'probe/KnockbackProbe.class', 'probe/KnockbackProbe.class')
    with zipfile.ZipFile(out / 'tools/CrossbowProbe.jar', 'w') as jar:
        jar.write(PLUGIN / 'crossbow.yml', 'plugin.yml')
        jar.write(target / 'probe/CrossbowProbe.class', 'probe/CrossbowProbe.class')
    with zipfile.ZipFile(out / 'tools/FarmProbe.jar', 'w') as jar:
        jar.write(PLUGIN / 'farm.yml', 'plugin.yml')
        jar.write(target / 'probe/FarmProbe.class', 'probe/FarmProbe.class')
    with zipfile.ZipFile(out / 'tools/HatchProbe.jar', 'w') as jar:
        jar.write(PLUGIN / 'hatch.yml', 'plugin.yml')
        jar.write(target / 'probe/HatchProbe.class', 'probe/HatchProbe.class')
    with zipfile.ZipFile(out / 'tools/BottleProbe.jar', 'w') as jar:
        jar.write(PLUGIN / 'bottle.yml', 'plugin.yml')
        jar.write(target / 'probe/BottleProbe.class', 'probe/BottleProbe.class')
    with zipfile.ZipFile(out / 'tools/SpectralProbe.jar', 'w') as jar:
        jar.write(PLUGIN / 'spectral.yml', 'plugin.yml')
        jar.write(target / 'probe/SpectralProbe.class', 'probe/SpectralProbe.class')
    with zipfile.ZipFile(out / 'tools/ArrowProbe.jar', 'w') as jar:
        jar.write(PLUGIN / 'arrow.yml', 'plugin.yml')
        jar.write(target / 'probe/ArrowProbe.class', 'probe/ArrowProbe.class')
    with zipfile.ZipFile(out / 'tools/PearlProbe.jar', 'w') as jar:
        jar.write(PLUGIN / 'pearl.yml', 'plugin.yml')
        jar.write(target / 'probe/PearlProbe.class', 'probe/PearlProbe.class')
    with zipfile.ZipFile(out / 'tools/MobApiProbe.jar', 'w') as jar:
        jar.write(PLUGIN / 'mob-api.yml', 'plugin.yml')
        jar.write(target / 'probe/MobApiProbe.class', 'probe/MobApiProbe.class')
    shutil.copyfile(deps, out / 'tools/codegen/deps-cp.txt')


def receive(bot, pid, start, timeout=20):
    pkt = bot.wait_packet(lambda p: p[0] == pid, start=start, timeout=timeout)
    assert pkt, (bot.name, hex(pid), pids_since(bot, start)[:35], texts_since(bot, start), bot.error)
    return pkt[1]


def experience(bot, start):
    result = []
    for pid, body, _ in bot.packets[start:]:
        if pid != 0x65:
            continue
        level, off = fp.read_vi(body, 4)
        total, end = fp.read_vi(body, off)
        assert end == len(body)
        result.append((level, total, struct.unpack('>f', body[:4])[0]))
    return result


def orb_values(bot, start):
    ids = {eid for eid, kind, *_ in decode_add_entities(bot.packets, start) if kind == 49}
    values = []
    for pid, body, _ in bot.packets[start:]:
        if pid != 0x61:
            continue
        eid, off = fp.read_vi(body)
        if eid not in ids:
            continue
        assert body[off:off+2] == b'\x08\x01', body.hex()
        val, off = fp.read_vi(body, off + 2)
        assert body[off:] == b'\xff' and val > 0, body.hex()
        values.append((eid, val))
    return values


def collects(bot, start):
    result = []
    for pid, body, _ in bot.packets[start:]:
        if pid == 0x7A:
            entity, off = fp.read_vi(body)
            collector, off = fp.read_vi(body, off)
            count, end = fp.read_vi(body, off)
            assert end == len(body)
            result.append((entity, collector, count))
    return result


def expect(bot, line, text):
    for attempt in range(3):
        start = len(bot.packets)
        bot.command(line)
        reply = bot.wait_packet(lambda p: p[0] == 0x77 and (fp.body_has(p[1], text) or
                                b'executeFromNetwork' in p[1]), start=start, timeout=20)
        if reply and fp.body_has(reply[1], text):
            return reply[1].decode('utf8', errors='replace')
        # A saturated host can expire a queued request before dispatch. Retry
        # explicit channel rejections for reads and idempotent gamerules only.
        if not reply or not line.startswith(('/deathprobe state ', '/deathprobe counters',
                                             '/gamerule ', '/xp query ')):
            break
    raise AssertionError((line, text, texts_since(bot, start), bot.error))


def mode(admin, name):
    expect(admin, '/deathprobe mode ' + name, 'DP-MODE=' + name)


def state(admin, who, expected):
    return expect(admin, '/deathprobe state ' + who, expected)


def counters(admin, *parts):
    result = expect(admin, '/deathprobe counters', 'DP-COUNTS')
    for expected in (*parts, 'thread=true'):
        assert expected in result, (expected, result)
    return result


def respawn(victim):
    start = len(victim.packets)
    victim.send(0x0B, b'\x00')
    receive(victim, 0x50, start)
    receive(victim, 0x65, start)
    return start


def levels(admin, count):
    expect(admin, f'/xp set {VICTIM} {count} levels', f'Set {count} experience levels')


@contextmanager
def server(out: Path, args, name, *, compatibility=None, max_players=8):
    port = fp.free_port()
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env.update(ASTRIUM_LITE='0', MCCHAJIAN_OPS_JSON=str(out / 'ops.json'))
    if compatibility is not None or args.crossbow or args.pearls or args.arrows or args.spectral or args.bottles or getattr(args, "hatching", False) or args.mob_storage or args.mob_worlds or args.mob_api or args.orb_api or args.query_cost or args.mob_views or args.mob_combat or args.knockback or args.hunt or args.mob_death or args.shield or args.consume or args.teleport or args.hands or args.item_views or args.pickup_events or args.item_lifecycle or args.player_views or args.movement or args.flight or args.ability_storage or args.glide or args.landing or args.sleep or args.swim:
        # Avoid a natural spawn between the first join and the gamerule command.
        env['MCCHAJIAN_MOBS_DISABLE'] = '1'
    if getattr(args, 'farm', False):
        env['MCCHAJIAN_MOBS_SPAWN_FAST'] = '1'
        env['MCCHAJIAN_MOBS_DISABLE'] = '1'
    classes = os.pathsep.join(map(str, [args.classes.resolve(), args.demo.resolve()]))
    cmd = [str(args.host.resolve()), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(out / 'world/region'), '--store-area', '4',
           '--hold-seconds', '300', '--classes', classes, '--max-players', str(max_players), '--world-time', '6000',
           '--plugins', str(out / 'plugins')]
    if any(getattr(args, opt, False) for opt in ('mob_combat', 'defense', 'knockback', 'mob_worlds', 'shield')):
        # These fixtures assert the unscaled three-point zombie hit and its
        # shield wear. difficulty_probe independently verifies all four levels.
        props = out / 'combat.properties'
        props.write_text('difficulty=normal\n', encoding='ascii')
        cmd.extend(['--server-properties', str(props)])
    for protocol, directory in (compatibility or {}).items():
        cmd.extend([f'--compat-{protocol}', str(directory.resolve(strict=True))])
    with (out / f'{name}.log').open('wb') as stream:
        proc = subprocess.Popen(cmd, cwd=out, env=env, stdout=stream, stderr=subprocess.STDOUT)
        probe = Probe(out, port)
        bots = []

        def join(n):
            bot = probe.run_bot(n, len(bots) + 1, timeout=18)
            bots.append(bot)
            receive(bot, 0x10, 0, timeout=12)
            return bot

        try:
            # Loading the real Paper plugin can take longer than the login retry
            # budget on busy builders. Wait for a ready marker, avoiding needless
            # handshake attempts and surfacing JVM startup errors directly.
            log = out / f'{name}.log'
            deadline = time.monotonic() + 240
            while b'[host] holding for ' not in log.read_bytes():
                if proc.poll() is not None or time.monotonic() >= deadline:
                    raise AssertionError((name, proc.poll(), log.read_bytes()[-1800:]))
                time.sleep(0.15)
            admin = join(ADMIN)
            assert fp.status_query(port)['version']['protocol'] == 774
            expect(admin, '/gamerule doMobSpawning', 'doMobSpawning is currently set to:')
            # Combat and identity fixtures need an undamaged zombie. Exposed
            # mobs now ignite during daylight, independently tested by sunlight_checks.
            if any(getattr(args, opt, False) for opt in (
                    'defense', 'mob_combat', 'knockback', 'shield', 'mob_api', 'mob_views',
                    'mob_worlds', 'mob_death', 'hunt', 'mob_storage')):
                expect(admin, '/time set 18000', 'Set the time to')
            yield admin, join
            admin.command('/stop')
            assert proc.wait(timeout=25) == 0, 'host did not stop cleanly'
        finally:
            for bot in bots:
                bot.close()
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=10)


def check_death(admin, victim):
    expect(admin, '/gamerule doMobSpawning false', 'doMobSpawning is now set to: false')
    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    expect(admin, '/gamemode survival', 'Survival')
    expect(admin, '/gamerule keepInventory false', 'keepInventory is now set to: false')
    expect(admin, '/gamerule doImmediateRespawn false', 'doImmediateRespawn is now set to: false')
    expect(admin, '/gamerule naturalRegeneration false', 'naturalRegeneration is now set to: false')
    expect(victim, '/kill ' + ADMIN, 'do not have permission')
    expect(victim, '/damage ' + ADMIN + ' 1', 'do not have permission')
    expect(victim, '/xp add ' + VICTIM + ' 1', 'do not have permission')
    expect(admin, '/deathprobe experience ' + VICTIM, 'DP-XP-API=true/4')
    state(admin, VICTIM, 'xp=3/43')
    start = len(victim.packets)
    expect(admin, '/xp add ' + VICTIM + ' 9 points', 'Gave 9 experience points')
    expect(admin, '/xp query ' + VICTIM + ' levels', 'has 4 experience levels')
    expect(admin, '/xp query ' + VICTIM + ' points', 'has 0 experience points')
    assert wait_until(lambda: (4, 52, 0.0) in experience(victim, start), 5), experience(victim, start)
    expect(admin, '/xp add ' + VICTIM + ' -5 levels', 'Gave -5 experience levels')
    state(admin, VICTIM, 'xp=0/0')
    print('PASS XP setters, commands, non-OP permissions and independent history counter')
    for name in (ADMIN, VICTIM):
        expect(admin, '/clear ' + name, 'Cleared the inventory of ' + name)
    expect(admin, f'/item replace entity {VICTIM} mainhand with apple 5', 'with 5 apple')
    expect(admin, f'/item replace entity {VICTIM} offhand with shield', 'with 1 shield')
    levels(admin, 5)
    mode(admin, 'deny')
    before = len(victim.packets)
    expect(admin, '/damage ' + VICTIM + ' 4 minecraft:magic', 'Unable to damage')
    expect(admin, '/kill ' + VICTIM, 'Could not kill')
    state(admin, VICTIM, 'hp=20.0 xp=5/')
    counters(admin, 'damage=2/generic_kill death=0/0/-')
    assert 0x42 not in pids_since(victim, before)
    mode(admin, 'adjust')
    expect(admin, f'/damage {VICTIM} 15 fall', 'health 20.0 -> 18.0')
    counters(admin, 'damage=1/fall death=0/0/-')
    print('PASS /kill and /damage cancellation and listener damage edits')
    mode(admin, 'revive')
    before = len(victim.packets)
    expect(admin, '/kill ' + VICTIM, 'Killed')
    assert wait_until(lambda: 13 in decode_set_health(victim.packets, before), 4)
    state(admin, VICTIM, 'hp=13.0 xp=5/')
    state(admin, VICTIM, 'main=APPLE/5/0 off=SHIELD/1/0')
    counters(admin, 'death=1/1/generic_kill', 'initial=35/2')
    assert 0x42 not in pids_since(victim, before)
    assert not orb_values(victim, before) and not item_spawns_since(victim, before)
    print('PASS cancelled death restores health before any loot, XP or death screen')
    mode(admin, 'loot')
    a, b = len(admin.packets), len(victim.packets)
    expect(admin, f'/damage {VICTIM} 30 minecraft:fall', 'Damaged')
    body = receive(victim, 0x42, b)
    assert fp.read_vi(body)[0] == victim.entity_id and b'DEATH-SCREEN' in body, body.hex()
    assert admin.wait_text('DEATH-PUBLIC', start=a)
    assert 0x42 not in pids_since(admin, a)
    assert len([p for p in pids_since(victim, b) if p == 0x42]) == 1
    assert any(s[0:2] == (1251, 7) and s[5:] == (0.25, 0.75)
               for s in decode_sound_events(admin.packets, a))
    assert wait_until(lambda: len(orb_values(admin, a)) >= 2, 5), orb_values(admin, a)
    changes = orb_values(admin, a)
    assert len(changes) == 2 and changes[0][0] == changes[1][0] and [v for _, v in changes] == [7, 9], changes
    assert wait_until(lambda: item_spawns_since(admin, a) == 1)
    assert wait_until(lambda: len(collects(admin, a)) >= 2, 5), collects(admin, a)
    assert (changes[0][0], admin.entity_id, 1) in collects(admin, a)
    assert (1, 11) in [v[:2] for v in experience(admin, a)], experience(admin, a)
    state(admin, ADMIN, 'main=DIAMOND/2/0')
    state(admin, VICTIM, 'hp=0.0 xp=3/43 main=- off=SHIELD/1/0')
    counters(admin, 'death=1/1/fall', 'initial=35/2', 'pickups=2/1/1', 'from=' +
             str(uuid.UUID(bytes=fp.offline_uuid(VICTIM))))
    assert 0x12 in pids_since(victim, b) or 0x14 in pids_since(victim, b), pids_since(victim, b)
    r = respawn(victim)
    xp = experience(victim, r)[-1]
    assert xp[:2] == (3, 43) and math.isclose(xp[2], 2/13, abs_tol=1e-6), xp
    counters(admin, 'respawns=1')
    print('PASS mutable drops, selective keep, XP edits, screen and chat, sound, orb cancellation and pickup')


def check_flags(admin, victim):
    mode(admin, 'silent')
    a, b = len(admin.packets), len(victim.packets)
    expect(admin, '/kill ' + VICTIM, 'Killed')
    body = receive(victim, 0x42, b)
    state(admin, VICTIM, 'hp=0.0 xp=0/0 main=- off=SHIELD/1/0')
    counters(admin, 'death=1/1/generic_kill', 'initial=21/1')
    assert b'INVISIBLE-DEATH' not in body and 'INVISIBLE-DEATH' not in texts_since(admin, a)
    assert not any(s[0] == 1251 for s in decode_sound_events(admin.packets, a))
    assert not item_spawns_since(admin, a) and not orb_values(admin, a)
    respawn(victim)
    levels(admin, 1)
    expect(admin, '/deathprobe tool ' + ADMIN, 'DP-TOOL=DIAMOND_SWORD/1/8')
    mode(admin, 'levels')
    a, b = len(admin.packets), len(victim.packets)
    expect(admin, '/kill ' + VICTIM, 'Killed')
    body = receive(victim, 0x42, b)
    assert b'died' not in body
    assert wait_until(lambda: len(collects(admin, a)) > 0, 4)
    assert 0x12 in pids_since(admin, a) or 0x14 in pids_since(admin, a), pids_since(admin, a)
    state(admin, VICTIM, 'hp=0.0 xp=1/0 main=- off=-')
    state(admin, ADMIN, 'xp=1/14 main=DIAMOND_SWORD/1/0')
    counters(admin, 'initial=7/1', 'pickups=1/1/1', 'repairs=1')
    respawn(victim)
    print('PASS independent keepInventory/keepLevel, hidden messages and sound, mending before XP')
    mode(admin, 'default')
    expect(admin, '/gamerule keepInventory true', 'keepInventory is now set to: true')
    expect(admin, '/gamerule doImmediateRespawn true', 'doImmediateRespawn is now set to: true')
    expect(admin, '/deathprobe vanish ' + VICTIM, 'DP-VANISH=DIAMOND_SWORD')
    a, b = len(admin.packets), len(victim.packets)
    expect(admin, '/kill ' + VICTIM, 'Killed')
    receive(victim, 0x50, b)
    pids = pids_since(victim, b)
    assert pids.count(0x42) == pids.count(0x50) == 1 and pids.index(0x42) < pids.index(0x50), pids
    state(admin, VICTIM, 'hp=20.0 xp=1/0 main=DIAMOND_SWORD')
    assert not orb_values(admin, a) and not item_spawns_since(admin, a)
    counters(admin, 'initial=0/0', 'respawns=1')
    assert receive(victim, 0x50, b)[-1] == 1
    expect(admin, '/gamerule keepInventory false', 'keepInventory is now set to: false')
    expect(admin, '/gamerule doImmediateRespawn false', 'doImmediateRespawn is now set to: false')
    levels(admin, 0)
    mode(admin, 'fault')
    a, b = len(admin.packets), len(victim.packets)
    expect(admin, '/kill ' + VICTIM, 'Killed')
    receive(victim, 0x42, b)
    state(admin, VICTIM, 'hp=0.0 xp=0/0 main=- off=-')
    counters(admin, 'initial=0/0', 'death=1/1/generic_kill')
    assert not item_spawns_since(admin, a)
    respawn(victim)
    print('PASS immediate respawn ordering, vanishing curse and exception isolation')
    mode(admin, 'overflow')
    expect(admin, f'/item replace entity {VICTIM} mainhand with apple 5', 'with 5 apple')
    a, b = len(admin.packets), len(victim.packets)
    expect(admin, '/kill ' + VICTIM, 'Killed')
    receive(victim, 0x42, b, timeout=12)
    state(admin, VICTIM, 'hp=0.0 xp=0/0 main=APPLE/5/0')
    assert not item_spawns_since(admin, a)
    respawn(victim)
    print('PASS exhausted item table rolls back staged entities and retains original inventory')


def check_respawn(admin, victim):
    for name, target, angle in [('redirect', (11.5, -59, 8.5), (63, -14)),
                                ('invalid', (0.5, -59, 0.5), (0, 0))]:
        mode(admin, name)
        start = len(victim.packets)
        expect(admin, '/kill ' + VICTIM, 'Killed')
        receive(victim, 0x42, start)
        start = respawn(victim)
        body = receive(victim, 0x46, start)
        _, offset = fp.read_vi(body)
        assert struct.unpack_from('>ddd', body, offset) == target
        assert struct.unpack_from('>ff', body, offset + 48) == angle
        counters(admin, 'respawns=1', 'death=1/1/generic_kill')
    print('PASS primary-thread respawn, cloned plugin location and rotation, invalid destination fallback')


def prepare_restart(admin, victim):
    mode(admin, 'default')
    expect(admin, '/gamemode spectator', 'Spectator')
    expect(admin, '/deathprobe food ' + ADMIN + ' 20 13 2.75 1.5 10 80 80',
           'DP-FOOD 20.0/13/2.75/1.5')
    expect(admin, '/clear ' + VICTIM, 'Cleared')
    levels(admin, 5)
    a, b = len(admin.packets), len(victim.packets)
    expect(admin, '/kill ' + VICTIM, 'Killed')
    receive(victim, 0x42, b)
    assert wait_until(lambda: len(orb_values(admin, a)) == 3, 5), orb_values(admin, a)
    assert sorted(amount for _, amount in orb_values(admin, a)) == [1, 17, 17]
    state(admin, VICTIM, 'hp=0.0 xp=0/0 main=- off=-')
    time.sleep(0.4)
    assert not collects(admin, a)
    counters(admin, 'initial=35/0', 'pickups=0/0/0')
    print('PASS default XP denominations, no pickup by spectators or dead players')


def check_restart(admin):
    expect(admin, '/gamerule minecraft:natural_health_regeneration', 'currently set to: false')
    expect(admin, '/deathprobe food ' + ADMIN, 'DP-FOOD 20.0/13/2.75/1.5')
    assert wait_until(lambda: len(orb_values(admin, 0)) == 3, 5), orb_values(admin, 0)
    assert sorted(v for _, v in orb_values(admin, 0)) == [1, 17, 17]
    a = len(admin.packets)
    expect(admin, '/gamemode survival', 'Survival')
    assert wait_until(lambda: len(collects(admin, a)) == 3, 6), collects(admin, a)
    assert sorted(c[0] for c in collects(admin, a)) == sorted(x[0] for x in orb_values(admin, 0))
    assert all(who == admin.entity_id for _, who, _ in collects(admin, a))
    state(admin, ADMIN, 'xp=4/49 main=DIAMOND_SWORD/1/0')
    counters(admin, 'pickups=3/3/3', 'from=' + str(uuid.UUID(bytes=fp.offline_uuid(VICTIM))))
    print('PASS restart restores XP orbs with source UUID and consumes each exactly once')


def spawn_info(body, *, join=False):
    """Decode both optional GlobalPos branches and ensure trailing fields retain alignment."""
    def string(offset):
        size, start = fp.read_vi(body, offset)
        return body[start:start + size].decode('utf8'), start + size

    offset = 0
    if join:
        count, offset = fp.read_vi(body, 5)
        assert 1 <= count <= 3
        for _ in range(count):
            _, offset = string(offset)
        for _ in range(3):
            _, offset = fp.read_vi(body, offset)
        offset += 3
    _, offset = fp.read_vi(body, offset)
    world, offset = string(offset)
    offset += 12  # hashed seed, current and previous mode, debug and flat
    flag = body[offset]
    assert flag in (0, 1), (flag, body)
    offset += 1
    death = None
    if flag:
        dimension, offset = string(offset)
        death = (dimension, fp.unpack_block_pos(struct.unpack_from('>q', body, offset)[0]))
        offset += 8
    cooldown, offset = fp.read_vi(body, offset)
    _, offset = fp.read_vi(body, offset)
    assert cooldown <= 2147483647 and offset + 1 == len(body), (body, offset)
    return world, death


def change_dimension(admin, player, dimension, y):
    before = len(player.packets)
    expect(admin, f'/execute in minecraft:{dimension} run tp {player.name} 0.5 {y} 0.5', 'Teleported')
    assert spawn_info(receive(player, 0x50, before, timeout=12))[0] == 'minecraft:' + dimension
    receive(player, 0x46, before)
    confirm_arrival(player, before, dimension)
    return before


def confirm_arrival(player, before, dimension):
    receive(player, 0x2C, before, timeout=12)
    # One chunk does not signal completion of a multi-chunk world transfer.
    # Wait for the actual main-thread event before issuing a second transfer.
    environment = {'the_end': 'THE_END', 'the_nether': 'NETHER', 'overworld': 'NORMAL'}[dimension]
    ack = f'DP-ARRIVED={environment}/true/true'
    assert player.wait_packet(lambda p: p[0] == 0x77 and fp.body_has(p[1], ack),
                              start=before, timeout=20), (ack, texts_since(player, before))


def check_dimensions(admin, victim, join):
    expect(admin, '/gamerule doMobSpawning false', 'doMobSpawning is now set to: false')
    expect(admin, '/gamemode creative', 'Creative')
    expect(admin, '/gamemode creative ' + victim.name, 'Creative')
    for name in (admin.name, victim.name):
        expect(admin, '/clear ' + name, 'Cleared')
    change_dimension(admin, victim, 'the_end', 68)
    expect(admin, f'/item replace entity {VICTIM} mainhand with apple 5', 'with 5 apple')
    levels(admin, 1)
    # Both clients are at the same coordinates but in different dimensions.
    expect(admin, f'/tp {ADMIN} 0.5 68 0.5', 'Teleported')
    a, b = len(admin.packets), len(victim.packets)
    expect(admin, f'/kill {VICTIM}', 'Killed')
    receive(victim, 0x42, b)
    assert wait_until(lambda: item_spawns_since(victim, b) == 1 and len(orb_values(victim, b)) == 1, 4), (
        decode_add_entities(victim.packets, b), pids_since(victim, b)[:25])
    time.sleep(0.7)
    assert not item_spawns_since(admin, a) and not orb_values(admin, a) and not collects(admin, a)
    state(admin, ADMIN, 'main=- off=-')
    counters(admin, 'pickups=0/0/0')
    # A newcomer must receive existing items and orbs from the destination dimension.
    mode(admin, 'hold-orb')
    watcher = join('OrbWatcher')
    expect(admin, '/gamemode spectator OrbWatcher', 'Spectator')
    w = change_dimension(admin, watcher, 'the_end', 68)
    a = change_dimension(admin, admin, 'the_end', 68)
    assert wait_until(lambda: item_spawns_since(admin, a) == 1 and len(orb_values(admin, a)) == 1, 6), (
        decode_add_entities(admin.packets, a), pids_since(admin, a)[:30])
    orb = orb_values(admin, a)[0][0]
    assert wait_until(lambda: (orb, 7) in orb_values(watcher, w) and any(
        eid == admin.entity_id for eid, *_ in decode_add_entities(watcher.packets, w))), (
            orb, orb_values(watcher, w), decode_add_entities(watcher.packets, w))
    # Entity motion continues while a slow client loads terrain. Follow the
    # most recent absolute position, including post-spawn corrections.
    xyz = next((x, y, z) for eid, kind, x, y, z in decode_add_entities(admin.packets, a)
               if kind == 49 and eid == orb)
    for pid, body, _ in admin.packets[a:]:
        if pid == 0x7b and (entity := fp.read_vi(body))[0] == orb:
            xyz = struct.unpack_from('>ddd', body, entity[1])
    expect(admin, f'/tp {ADMIN} {xyz[0]:.3f} {xyz[1]:.3f} {xyz[2]:.3f}', 'Teleported')
    assert wait_until(lambda: 'pickups=0/' not in counters(admin), 8), (xyz, orb, counters(admin))
    assert not any(row[0] == orb for row in collects(admin, a))
    print('PASS XP and drops isolated across dimensions, visible to later visitors')
    # Change the observer's chunk scope *inside* PlayerExpChangeEvent. A
    # rejected publication must retry the animation without giving XP again.
    begin, peer = len(admin.packets), len(watcher.packets)
    admin.command('/deathprobe mode orb-cross')
    assert watcher.wait_packet(lambda p: p[0] == 0x77 and fp.body_has(p[1], 'DP-ORB-CROSS'),
                               start=peer, timeout=8), texts_since(watcher, peer)
    watcher.send(0x1d, struct.pack('>dddB', -.5, 68, .5, 1))
    receive(watcher, 0x2c, peer)
    from mob_probe import parse_remove
    for player, offset in ((admin, begin), (watcher, peer)):
        assert wait_until(lambda: any(pid == 0x4b and orb in parse_remove(body)
                                      for pid, body, _ in player.packets[offset:]), 8), (
            player.name, orb, pids_since(player, offset))
        assert [row for row in collects(player, offset) if row[0] == orb] == [(orb, admin.entity_id, 1)], (
            player.name, xyz, orb_values(player, offset), collects(player, offset))
    assert experience(admin, begin) == [(1, 7, 0.0)], experience(admin, begin)
    counters(admin, 'pickups=1/1/1')
    print('PASS one 7 XP award and one Take per viewer survive an observer chunk shift in the pickup event')
    r = respawn(victim)
    assert b'minecraft:overworld' in receive(victim, 0x50, r)
    a, b = len(admin.packets), len(victim.packets)
    expect(admin, '/loot spawn 2 68 1 minecraft:blocks/conduit', 'Dropped 1 item')
    assert wait_until(lambda: item_spawns_since(admin, a) > 0)
    assert not item_spawns_since(victim, b), decode_add_entities(victim.packets, b)
    print('PASS respawn returns to overworld and /loot spawn remains in the End')


def point_report(admin, who, *parts, action=''):
    result = expect(admin, '/deathprobe point ' + who + (' ' + action if action else ''), 'DP-POINT=')
    for part in (*parts, 'thread=true'):
        assert part in result, (part, result)
    return result


def point_respawn(admin, victim, dimension, pos, angles=(0, 0)):
    before = len(victim.packets)
    previous = next(spawn_info(body, join=pid == 0x30)[0]
                    for pid, body, _ in reversed(victim.packets[:before]) if pid in (0x30, 0x50))
    expect(admin, '/kill ' + victim.name, 'Killed')
    receive(victim, 0x42, before)
    start = respawn(victim)
    body = receive(victim, 0x50, start)
    assert spawn_info(body)[0] == 'minecraft:' + dimension, (body, dimension)
    body = receive(victim, 0x46, start)
    _, offset = fp.read_vi(body)
    actual = struct.unpack_from('>ddd', body, offset)
    assert actual == pos, (actual, pos)
    actual = struct.unpack_from('>ff', body, offset + 48)
    assert actual == angles, (actual, angles)
    if previous != 'minecraft:' + dimension:
        confirm_arrival(victim, start, dimension)
    return start


def use_respawn_block(player, x, y, z, seq, hand=0):
    start = len(player.packets)
    if hand == 0:
        player.use_item_on(x, y, z, 1, seq)
    else:
        data = (fp.vi(hand) + struct.pack('>q', fp.pack_block_pos(x, y, z)) + fp.vi(1) +
                struct.pack('>fff', .5, 1.0, .5) + b'\0\0' + fp.vi(seq))
        player.send(0x3F, data)
    assert player.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq, start=start, timeout=8), (
        (x, y, z), seq, pids_since(player, start), texts_since(player, start))
    return start


def creative_mainhand(player, item, seq, position):
    # A packet sent by the administrator can race a creative edit arriving
    # on another socket. Use a no-op abort and its acknowledgement as a
    # barrier on the same connection before inspecting the exact slot.
    start = len(player.packets)
    player.creative_slot(36, 1 if item else 0, fp.item_id(item) if item else 0)
    player.player_action(1, *position, 1, seq)
    assert player.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq,
                              start=start, timeout=10), (item, pids_since(player, start))


def check_bed_placement(out, args):
    with server(out, args, 'bed-placement') as (admin, join):
        victim = join(VICTIM)
        expect(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        expect(admin, '/gamerule keepInventory true', 'is now set to: true')
        expect(admin, '/gamemode creative ' + VICTIM, 'Creative')
        expect(admin, '/clear ' + VICTIM, 'Cleared')
        before = len(victim.packets)
        expect(admin, '/tp ' + VICTIM + ' 0.5 -59 14.5', 'Teleported')
        receive(victim, 0x46, before)
        victim.move(.5, -59, 14.5)
        creative_mainhand(victim, 'BLUE_BED', 881, (0, -60, 14))
        state(admin, VICTIM, 'main=BLUE_BED/1/')
        expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
        foot, head = (2, -59, 15), (2, -59, 16)
        def cells(bot, start):
            def updated():
                data = decode_block_updates(bot.packets, start)
                return data if foot in data and head in data else None
            assert wait_until(updated, 8), (decode_block_updates(bot.packets, start), texts_since(bot, start))
            data = updated()
            return data[foot], data[head]

        def dig(part, seq):
            before = len(victim.packets)
            victim.player_action(0, *part, 1, seq)
            time.sleep(.4)  # 0.2 hardness, six hand-mining ticks
            victim.player_action(2, *part, 1, seq + 1)
            return before

        expect(admin, '/setblock 2 -59 16 stone', 'Changed the block')
        start = use_respawn_block(victim, 2, -60, 15, 1)
        a, b = cells(victim, start)
        assert a == 0 and b != 0, (a, b)
        point_report(admin, VICTIM, 'beds=0/0')
        state(admin, VICTIM, 'main=BLUE_BED/1/')
        expect(admin, '/setblock 2 -59 16 air', 'Changed the block')
        mode(admin, 'deny-place')
        start = use_respawn_block(victim, 2, -60, 15, 2)
        assert cells(victim, start) == (0, 0)
        point_report(admin, VICTIM, 'beds=1/0')
        state(admin, VICTIM, 'main=BLUE_BED/1/')
        mode(admin, 'replace-head')
        start = use_respawn_block(victim, 2, -60, 15, 3)
        assert cells(victim, start) == (0, b)
        point_report(admin, VICTIM, 'beds=1/0')
        state(admin, VICTIM, 'main=BLUE_BED/1/')
        expect(admin, '/setblock 2 -59 16 air', 'Changed the block')
        print('PASS bed head obstruction, placement cancellation and listener write preserve both inventory and world')

        mode(admin, 'plain')
        other = len(admin.packets)
        start = use_respawn_block(victim, 2, -60, 15, 4)
        placed = cells(victim, start)
        assert placed[0] and placed[1] and placed[0] != placed[1] and cells(admin, other) == placed, placed
        point_report(admin, VICTIM, 'beds=1/0')
        state(admin, VICTIM, 'main=-')
        use_respawn_block(victim, *foot, 5)
        point_report(admin, VICTIM, 'DP-POINT=2,-59,16,0,0')
        mode(admin, 'deny-break')
        other = len(admin.packets)
        start = dig(head, 6)
        assert cells(victim, start) == placed
        assert not item_spawns_since(admin, other)
        point_report(admin, VICTIM, 'beds=0/1')
        print('PASS cross-chunk bed placement, head and foot broadcast, single consumption and cancelled break')

        mode(admin, 'plain')
        start = dig(foot, 8)
        assert cells(victim, start) == (0, 0)
        assert wait_until(lambda: item_spawns_since(victim, start) == 1)
        point_report(admin, VICTIM, 'beds=0/1')
        # The player receives exactly one real entity from this break.
        expect(admin, '/tp ' + VICTIM + ' 2.5 -59 15.5', 'Teleported')
        assert wait_until(lambda: len(collects(victim, start)) == 1, 8), collects(victim, start)
        state(admin, VICTIM, 'main=BLUE_BED/1/')
        assert item_spawns_since(victim, start) == 1
        point_respawn(admin, victim, 'overworld', (.5, -59, .5))
        point_report(admin, VICTIM, 'DP-POINT=-', 'flags=false/false/true')
        print('PASS breaking either part removes both blocks, drops one bed and invalidates the saved spawn')


def check_beds(out, args):
    with server(out, args, 'beds') as (admin, join):
        victim = join(VICTIM)
        expect(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        expect(admin, '/gamerule keepInventory true', 'is now set to: true')
        expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
        expect(admin, '/clear ' + VICTIM, 'Cleared')
        expect(admin, '/setblock 1 -59 1 red_bed[part=foot,facing=east]', 'Changed the block')
        expect(admin, '/setblock 2 -59 1 red_bed[part=head,facing=east]', 'Changed the block')
        for n, reject in enumerate(('reject-point', 'reject-paper'), start=1):
            mode(admin, reject)
            expect(admin, '/spawnpoint ' + VICTIM + ' 2 -59 4', 'Spawn point change cancelled')
            point_report(admin, VICTIM, 'DP-POINT=-', 'causes=COMMAND/' + ('-' if n == 1 else 'COMMAND'))
            use_respawn_block(victim, 1, -59, 1, n)
            point_report(admin, VICTIM, 'DP-POINT=-', 'causes=BED/' + ('-' if n == 1 else 'BED'))
        mode(admin, 'edit-point')
        start = use_respawn_block(victim, 2, -59, 1, 3)
        assert wait_until(lambda: 'DP-NOTIFIED' in str(texts_since(victim, start)))
        point_report(admin, VICTIM, 'DP-POINT=-3,-59,-6,24,6', 'causes=BED/BED')
        point_respawn(admin, victim, 'overworld', (-3, -59, -6), (24, 6))
        point_report(admin, VICTIM, 'flags=false/false/false')
        print('PASS primary-thread spawn events, cancellation, edits, forced flag and Paper notification')

        mode(admin, 'plain')
        expect(admin, '/tp ' + VICTIM + ' 0.5 -59 0.5', 'Teleported')
        use_respawn_block(victim, 1, -59, 1, 4)
        point_report(admin, VICTIM, 'DP-POINT=2,-59,1,0,0', 'causes=BED/BED')
        point_respawn(admin, victim, 'overworld', (2.5, -59, .5))
        point_report(admin, VICTIM, 'flags=true/false/false')
        # The preferred side of an east-facing bed is north at yaw 0. A lower
        # slab raises the head into the third block. Obstruction there must
        # switch to the foot side and face the player back towards the pillow.
        expect(admin, '/setblock 2 -59 0 oak_slab[type=bottom]', 'Changed the block')
        point_respawn(admin, victim, 'overworld', (2.5, -58.5, .5))
        expect(admin, '/setblock 2 -57 0 stone', 'Changed the block')
        point_respawn(admin, victim, 'overworld', (1.5, -59, .5), (-45, 0))
        expect(admin, '/setblock 2 -57 0 air', 'Changed the block')
        expect(admin, '/setblock 2 -59 0 oak_fence', 'Changed the block')
        point_respawn(admin, victim, 'overworld', (1.5, -59, .5), (-45, 0))
        expect(admin, '/setblock 2 -59 0 stone', 'Changed the block')
        point_respawn(admin, victim, 'overworld', (1.5, -59, .5), (-45, 0))
        expect(admin, '/setblock 1 -59 0 end_portal', 'Changed the block')
        yaw = struct.unpack('>f', struct.pack('>f', math.degrees(math.atan2(1, 2)) - 90))[0]
        point_respawn(admin, victim, 'overworld', (.5, -59, .5), (yaw, 0))
        expect(admin, '/setblock 1 -59 0 air', 'Changed the block')
        print('PASS fractional support, raised head clearance, invalid portal, tall fence and bed-local yaw')
        expect(admin, '/setblock 1 -59 1 air', 'Changed the block')
        point_respawn(admin, victim, 'overworld', (.5, -59, .5))
        point_report(admin, VICTIM, 'DP-POINT=-', 'flags=false/false/true', 'causes=RESET/PLAYER_RESPAWN')
        print('PASS both bed halves, safe exit selection, obstruction and missing counterpart reset')

        expect(admin, '/gamemode creative ' + VICTIM, 'Creative')
        change_dimension(admin, victim, 'the_nether', 128)
        anchor = (1, 128, 0)
        def update(start):
            assert wait_until(lambda: anchor in decode_block_updates(victim.packets, start), 6), (
                decode_block_updates(victim.packets, start), texts_since(victim, start))
            return decode_block_updates(victim.packets, start)[anchor]

        creative_mainhand(victim, 'RESPAWN_ANCHOR', 882, (0, 127, 0))
        state(admin, VICTIM, 'main=RESPAWN_ANCHOR/1/')
        start = use_respawn_block(victim, 1, 127, 0, 5)
        empty = update(start)
        creative_mainhand(victim, None, 883, (0, 127, 0))
        state(admin, VICTIM, 'main=-')
        use_respawn_block(victim, *anchor, 6)
        point_report(admin, VICTIM, 'DP-POINT=-')
        creative_mainhand(victim, 'GLOWSTONE', 884, (0, 127, 0))
        state(admin, VICTIM, 'main=GLOWSTONE/1/')
        start = use_respawn_block(victim, *anchor, 7)
        once = update(start)
        assert once != empty
        state(admin, VICTIM, 'main=GLOWSTONE/1/')
        expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
        start = use_respawn_block(victim, *anchor, 8)
        twice = update(start)
        assert twice not in (empty, once)
        state(admin, VICTIM, 'main=-')
        use_respawn_block(victim, *anchor, 9)
        point_report(admin, VICTIM, 'DP-POINT=1,128,0,0,0', 'causes=RESPAWN_ANCHOR/RESPAWN_ANCHOR',
                     'worlds=NETHER/NETHER/', 'events=NETHER/NETHER/')
        print('PASS real Nether roof placement, empty anchor rejection, creative and survival charging')

        # A different dimension at the same coordinates cannot spend the charge.
        mode(admin, 'cross-anchor')
        point_respawn(admin, victim, 'the_end', (1.5, 128, -.5))
        point_report(admin, VICTIM, 'flags=false/true/false', 'worlds=THE_END/NETHER/NETHER',
                     'events=NETHER/NETHER/NETHER')
        change_dimension(admin, victim, 'the_nether', 128)
        mode(admin, 'redirect-anchor')
        start = len(victim.packets)
        point_respawn(admin, victim, 'the_nether', (11.5, 128, 8.5), (63, -14))
        assert anchor not in decode_block_updates(victim.packets, start)
        mode(admin, 'plain')
        start = len(victim.packets)
        point_respawn(admin, victim, 'the_nether', (1.5, 128, -.5))
        assert update(start) == once
        point_report(admin, VICTIM, 'flags=false/true/false')
        assert anchor not in decode_block_updates(admin.packets, 0)
        print('PASS listener redirect leaves charge alone, actual anchor respawn spends exactly one charge')
    with server(out, args, 'anchors') as (admin, join):
        victim = join(VICTIM)
        point_report(admin, VICTIM, 'DP-POINT=1,128,0,0,0')
        start = len(victim.packets)
        point_respawn(admin, victim, 'the_nether', (1.5, 128, -.5))
        assert update(start) == empty
        point_report(admin, VICTIM, 'flags=false/true/false')
        point_respawn(admin, victim, 'overworld', (.5, -59, .5))
        point_report(admin, VICTIM, 'DP-POINT=-', 'flags=false/false/true')
        print('PASS Nether anchor and player point survive restart, last charge consumed before missing fallback')

        # One absent block and one absent exit must both be treated as unknown,
        # without erasing a valid saved point or loading a neighbour on demand.
        for setup in ('edge-half', 'edge-exit'):
            point_report(admin, VICTIM, 'DP-POINT=159,300,136,0,0', action=setup)
            point_respawn(admin, victim, 'overworld', (.5, -59, .5))
            point_report(admin, VICTIM, 'DP-POINT=159,300,136,0,0', 'flags=false/false/true', action='edge-state')
        point_report(admin, VICTIM, 'DP-POINT=159,300,136,0,0', action='edge-load')
        point_respawn(admin, victim, 'overworld', (160.5, 300, 136.5), (90, 0))
        point_report(admin, VICTIM, 'flags=true/false/false')
        print('PASS unloaded bed half or exit retains the spawn until an explicit load enables safe respawn')


def check_points(out, args):
    def data(who):
        return out / 'world/playerdata' / (str(uuid.UUID(bytes=fp.offline_uuid(who))) + '.dat')

    def tag(kind, key, value=b''):
        return struct.pack('>BH', kind, len(key)) + key.encode() + value

    spawn = tag(10, 'respawn')
    death = tag(10, 'LastDeathLocation')
    extra = tag(3, 'probeOpaque', struct.pack('>i', -12345))
    forced = tag(1, 'forced', bytes([1]))
    with server(out, args, 'points') as (admin, join):
        victim = join(VICTIM)
        assert spawn_info(receive(victim, 0x30, 0), join=True) == ('minecraft:overworld', None)
        expect(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        expect(admin, '/gamerule keepInventory true', 'is now set to: true')
        expect(admin, '/gamemode creative ' + VICTIM, 'Creative')
        expect(victim, '/spawnpoint ' + ADMIN + ' 6 80 3', 'do not have permission')
        expect(admin, '/execute in minecraft:the_end run spawnpoint ' + VICTIM + ' 7 82 9',
               'Set spawn point for ' + VICTIM + ' to 7, 82, 9')
        point_report(admin, VICTIM, 'DP-POINT=7,82,9,0,0 bed=7,82,9,0,0 last=-',
                     'worlds=NORMAL/THE_END/-', 'events=THE_END/THE_END/-')
        mode(admin, 'revive')
        expect(admin, '/kill ' + VICTIM, 'Killed')
        assert wait_until(lambda: 'death=1/1/' in counters(admin))
        point_report(admin, VICTIM, 'last=-')
        mode(admin, 'plain')
        r = point_respawn(admin, victim, 'the_end', (7, 82, 9))
        assert spawn_info(receive(victim, 0x50, r))[1] == ('minecraft:overworld', (0, -59, 0))
        point_report(admin, VICTIM, 'last=0,-59,0,', 'flags=false/false/false',
                     'worlds=THE_END/THE_END/NORMAL', 'events=THE_END/THE_END/THE_END')
        r = point_respawn(admin, victim, 'the_end', (7, 82, 9))
        assert spawn_info(receive(victim, 0x50, r))[1] == ('minecraft:the_end', (7, 82, 9))
        point_report(admin, VICTIM, 'last=7,82,9,', 'worlds=THE_END/THE_END/THE_END')
    print('PASS permission, forced cross- and same-dimension respawn, cancelled death leaves no last death')
    original = gzip.decompress(data(VICTIM).read_bytes())
    for key in (spawn, death, forced):
        assert original.count(key) == 1, key
    assert original.count(b'minecraft:the_end') >= 2
    edited = original.replace(spawn, spawn + extra).replace(death, death + extra)
    data(VICTIM).write_bytes(gzip.compress(edited))
    with server(out, args, 'points-restored') as (admin, join):
        victim = join(VICTIM)
        assert spawn_info(receive(victim, 0x30, 0), join=True)[1] == ('minecraft:the_end', (7, 82, 9))
        point_report(admin, VICTIM, 'DP-POINT=7,82,9,0,0 bed=7,82,9,0,0 last=7,82,9,0,0',
                     '/THE_END/THE_END')
        point_respawn(admin, victim, 'the_end', (7, 82, 9))
        point_report(admin, VICTIM, 'DP-POINT=13,82,-4,103,-18 bed=13,82,-4,103,-18', action='force')
        point_respawn(admin, victim, 'the_end', (13, 82, -4), (103, -18))
    edited = gzip.decompress(data(VICTIM).read_bytes())
    assert edited.count(extra) == 2 and edited.count(forced) == 1
    print('PASS restart points, Bukkit/Paper aliases, defensive clones, yaw/pitch and opaque tag retention')

    # Older saves used root Spawn* tags. A modern explicit clear must remove
    # the old values too, or the next login silently restores the old point.
    legacy = b''.join(tag(3, 'Spawn' + axis, struct.pack('>i', coordinate))
                      for axis, coordinate in zip('XYZ', (-8, -59, 7)))
    legacy += tag(5, 'SpawnAngle', struct.pack('>f', 114)) + tag(1, 'SpawnForced', bytes([1]))
    legacy += tag(8, 'SpawnDimension', struct.pack('>H', 19) + b'minecraft:overworld')
    admin_raw = gzip.decompress(data(ADMIN).read_bytes())
    assert admin_raw[-1] == 0
    data(ADMIN).write_bytes(gzip.compress(admin_raw[:-1] + extra + legacy + admin_raw[-1:]))
    with server(out, args, 'points-clear') as (admin, join):
        victim = join(VICTIM)
        point_report(admin, ADMIN, 'DP-POINT=-8,-59,7,114,0')
        point_report(admin, ADMIN, 'DP-POINT=- bed=-', action='clear')
        point_report(admin, VICTIM, 'DP-POINT=13,82,-4,103,-18')
        point_report(admin, VICTIM, 'DP-POINT=- bed=-', action='clear')
        r = point_respawn(admin, victim, 'overworld', (0.5, -59, 0.5))
        assert spawn_info(receive(victim, 0x50, r))[1] == ('minecraft:the_end', (13, 82, -4))
        point_report(admin, VICTIM, 'last=-', action='forget')
        r = change_dimension(admin, victim, 'the_end', 68)
        assert spawn_info(receive(victim, 0x50, r))[1] is None
        print('PASS Join Game and Respawn GlobalPos, signed coordinates, independent world and explicit clear')
        mode(admin, 'cross-point')
        point_report(admin, VICTIM, 'DP-POINT=4,128,-3,60,14', 'worlds=THE_END/THE_END/-',
                     'events=NORMAL/NORMAL/NORMAL', action='remote')
        mode(admin, 'cross-respawn')
        r = point_respawn(admin, victim, 'the_nether', (4, 128, -3), (60, 14))
        assert spawn_info(receive(victim, 0x50, r))[1] == ('minecraft:the_end', (0, 68, 0))
        point_report(admin, VICTIM, 'worlds=NETHER/THE_END/THE_END', 'events=NORMAL/NORMAL/THE_END')
        mode(admin, 'plain')
        point_report(admin, VICTIM, 'worlds=NETHER/NORMAL/THE_END', action='remote')
        point_report(admin, VICTIM, 'last=-23,79,7', 'worlds=NETHER/NORMAL/THE_END', action='last')
        point_report(admin, VICTIM, 'worlds=NETHER/-/THE_END', action='clear')
        point_report(admin, VICTIM, 'worlds=NETHER/-/-', action='forget')
        print('PASS live Bukkit world handles, Paper spawn override and cross-world respawn listener')
    edited = gzip.decompress(data(VICTIM).read_bytes())
    assert spawn not in edited and death not in edited
    admin_raw = gzip.decompress(data(ADMIN).read_bytes())
    assert extra in admin_raw and b'SpawnX' not in admin_raw and b'SpawnForced' not in admin_raw
    print('PASS legacy playerdata migration, clear, overworld fallback and untouched root extension')


def saved_drops(data, *, extended=False):
    assert data[:8] in (b'ASTDROP\x01', b'ASTDROP\x02')
    protocol, count, checksum = struct.unpack_from('>III', data, 8)
    assert protocol == 774 and zlib.crc32(data[20:]) == checksum
    rows = []
    offset = 20
    for _ in range(count):
        dimension, item, amount, delay, age, flags, fire, size, *fields = struct.unpack_from(
            '>8I8d', data, offset)
        offset += struct.calcsize('>8I8d')
        assert all(math.isfinite(f) for f in fields)
        assert 0 <= dimension <= 2 and 1 <= item <= 1504 and 1 <= amount <= (99 if extended else 64)
        owner = None
        if data[7] == 2 and flags & 0x80000000:
            owner = data[offset:offset+16]
            offset += 16
            flags &= 0x7fffffff
        assert 0 <= age < 6000 and 0 <= delay <= (32767 if extended else 40) and 0 <= flags <= 31 and fire == 0
        assert offset + size <= len(data)
        rows.append((dimension, item, amount, data[offset:offset+size], offset, owner))
        offset += size
    assert offset == len(data)
    return rows


def view_drops(admin, player, count, operation=''):
    reply = expect(admin, f'/deathprobe viewdrop {player.name}' +
                   (' ' + operation if operation else ''), 'DP-VIEW')
    assert f'n={count} ' in reply and 'ok=true' in reply, reply
    return reply


def check_owned_drops(out, args):
    data = out / 'world/item-drops.dat'
    with server(out, args, 'owner-save') as (admin, join):
        victim = join(VICTIM)
        expect(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        for peer in (admin, victim):
            expect(admin, '/clear ' + peer.name, 'Cleared')
            expect(admin, f'/tp {peer.name} 0.5 -59 0.5', 'Teleported')
        expect(admin, '/gamemode spectator ' + VICTIM, 'Spectator')
        expect(admin, '/gamemode creative ' + ADMIN, 'Creative')
        expect(admin, f'/deathprobe pickup {ADMIN} false', 'DP-PICKUP=false')
        start = len(admin.packets)
        uuids = expect(admin, f'/deathprobe owned {VICTIM}', 'DP-OWNED=')
        listed = view_drops(admin, admin, 3)
        assert wait_until(lambda: item_spawns_since(admin, start) == 3), decode_add_entities(admin.packets, start)
        for pid, body, _ in admin.packets[start:]:
            if pid != 0x01:
                continue
            eid, pos = fp.read_vi(body)
            kind, _ = fp.read_vi(body, pos + 16)
            if kind == 71:
                identity = f'{eid}/' + str(uuid.UUID(bytes=body[pos:pos+16]))
                assert identity in uuids and identity in listed, (uuids, listed)
        time.sleep(0.6)
        assert not collects(admin, start)
        expect(admin, f'/deathprobe pickup {ADMIN} true', 'DP-PICKUP=true')
        assert wait_until(lambda: len(collects(admin, start)) == 2), collects(admin, start)
        time.sleep(0.3)
        state(admin, ADMIN, 'main=APPLE/7/0')
        state(admin, VICTIM, 'main=- off=-')
        assert all(who == admin.entity_id for _, who, _ in collects(admin, start))
    rows = saved_drops(data.read_bytes())
    assert len(rows) == 1 and rows[0][2] == 2 and rows[0][5] == fp.offline_uuid(VICTIM), rows
    print('PASS owner-only pickup, owner clearing, player pickup switch, separate merge groups and wire UUIDs')
    with server(out, args, 'owner-load') as (admin, join):
        assert wait_until(lambda: item_spawns_since(admin, 0) == 1)
        time.sleep(0.5)
        assert not collects(admin, 0)
        state(admin, ADMIN, 'main=APPLE/7/0')
        listed = view_drops(admin, admin, 1)
        assert 'APPLE/2/0/' + str(uuid.UUID(bytes=fp.offline_uuid(VICTIM))) in listed, listed
        victim = join(VICTIM)
        start = len(admin.packets)
        expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
        assert wait_until(lambda: len(collects(admin, start)) == 1), collects(admin, start)
        assert collects(admin, start)[0][1] == victim.entity_id
        state(admin, VICTIM, 'main=APPLE/2/0')
        state(admin, ADMIN, 'main=APPLE/7/0')
        expect(admin, f'/deathprobe viewdrop {ADMIN} stale', 'DP-VIEW stale=true')
        view_drops(admin, admin, 0)
    assert saved_drops(data.read_bytes()) == []
    print('PASS UUID pickup restriction survives restart and releases exactly once to the returning owner')


def end_island_floor(player, start, position):
    # In flight the initial Add Entity y is already stale by the time the
    # operator exits spectator mode. Decode the island column the client sees.
    from worldgen_probe import parse_chunk_payload
    x, y, z = map(math.floor, position)
    payload = player.wait_packet(lambda p: p[0] == 0x2C and
                                 struct.unpack_from('>ii', p[1]) == (x >> 4, z >> 4),
                                 start=start, timeout=12)
    assert payload, position
    sections = parse_chunk_payload(payload[1], section_count=16)['sections']
    for level in range(90, 0, -1):
        section = sections[level >> 4]
        index = ((level & 15) << 8) | ((z & 15) << 4) | (x & 15)
        state = section['uniform'] if section['states'] is None else section['states'][index]
        if state:
            assert level < y <= 72, (position, level)
            return level + 1
    raise AssertionError(('No central End island below drop', position))


def check_storage(out, args):
    data = out / 'world/item-drops.dat'
    orbs = out / 'world/experience-orbs.dat'
    with server(out, args, 'store') as (admin, join):
        victim = join(VICTIM)
        expect(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        expect(admin, '/gamemode spectator', 'Spectator')
        expect(admin, '/gamemode creative ' + VICTIM, 'Creative')
        for name in (ADMIN, VICTIM):
            expect(admin, '/clear ' + name, 'Cleared')
        change_dimension(admin, victim, 'the_end', 68)
        expect(admin, '/deathprobe tool ' + VICTIM, 'DP-TOOL=DIAMOND_SWORD/1/8')
        a, b = len(admin.packets), len(victim.packets)
        expect(admin, '/loot spawn 0 -59 0 minecraft:blocks/conduit', 'Dropped 1 item')
        expect(admin, '/kill ' + VICTIM, 'Killed')
        receive(victim, 0x42, b)
        assert wait_until(lambda: item_spawns_since(victim, b) == 1 and item_spawns_since(admin, a) == 1)
        assert not collects(admin, a)
        assert '/CONDUIT/1/0/' in view_drops(admin, admin, 1)
        assert '/DIAMOND_SWORD/1/8/' in view_drops(admin, victim, 1)
    original = data.read_bytes()
    rows = saved_drops(original)
    assert len(rows) == 2 and {row[0] for row in rows} == {0, 2}, rows
    assert not next(row for row in rows if row[0] == 0)[3]
    end = next(row for row in rows if row[0] == 2)
    assert len(end[3]) > 3, end
    print('PASS item-drop save has two dimensions, per-stack components and consistent framing')

    # V1 omitted the optional owner payload. All rows above are unowned and
    # byte-compatible, so a legacy header must load the exact same components.
    assert all(row[5] is None for row in rows)
    data.write_bytes(original[:7] + bytes([1]) + original[8:])

    with server(out, args, 'restore') as (admin, _):
        assert wait_until(lambda: item_spawns_since(admin, 0) == 1)
        assert not collects(admin, 0)
        start = change_dimension(admin, admin, 'the_end', 68)
        assert wait_until(lambda: item_spawns_since(admin, start) == 1)
        assert '/DIAMOND_SWORD/1/8/' in view_drops(admin, admin, 1)
        xyz = next((x, y, z) for _, kind, x, y, z in decode_add_entities(admin.packets, start) if kind == 71)
        floor = end_island_floor(admin, start, xyz)
        expect(admin, '/gamemode creative', 'Creative')
        expect(admin, f'/tp {ADMIN} {xyz[0]:.3f} {floor} {xyz[2]:.3f}', 'Teleported')
        assert wait_until(lambda: len(collects(admin, start)) == 1, 8), (xyz, floor, collects(admin, start))
        state(admin, ADMIN, 'main=DIAMOND_SWORD/1/8')
        start = change_dimension(admin, admin, 'overworld', -59)
        assert wait_until(lambda: len(collects(admin, start)) == 1, 8), collects(admin, start)
    assert saved_drops(data.read_bytes()) == []
    print('PASS restart gives only same-world drops, restores tool damage and removes collected rows')

    # Corrupt the component count of a later row while keeping the CRC valid.
    # The first, valid record must not be partially published. Preserve both
    # invalid files even if another item is spawned before clean shutdown.
    bad = bytearray(original)
    bad[end[4]] = 127
    struct.pack_into('>I', bad, 16, zlib.crc32(bad[20:]))
    data.write_bytes(bad)
    malformed_orbs = b'ASTXP\x00\x00\x01' + struct.pack('>I', 1) + b'truncated'
    orbs.write_bytes(malformed_orbs)
    with server(out, args, 'malformed') as (admin, _):
        assert not item_spawns_since(admin, 0) and not orb_values(admin, 0)
        expect(admin, '/loot spawn 4 -59 1 minecraft:blocks/conduit', 'Dropped 1 item')
    assert data.read_bytes() == bad and orbs.read_bytes() == malformed_orbs
    report = (out / 'malformed.log').read_text(encoding='utf-8', errors='replace')
    assert '[itemdrop] invalid or unreadable' in report and '[xp] failed to load' in report
    print('PASS malformed metadata and truncated orb file rejected atomically, originals unchanged')


def saved_orbs(data):
    assert data[:7] == b'ASTXP\x00\x00' and data[7] in (2, 3)
    count = struct.unpack_from('>I', data, 8)[0]
    row = struct.Struct('>iiii16s16s6d' + ('B' if data[7] == 3 else ''))
    assert len(data) == 16 + count * row.size
    assert zlib.crc32(data[:-4]) == struct.unpack_from('>I', data, len(data) - 4)[0]
    return [row.unpack_from(data, 12 + row.size * i) for i in range(count)]


def check_query_cost(out, args):
    import re
    import statistics
    # Same world, same plugin, identical commands on both builds. Setup, network
    # writes and the direct all-entity oracle are outside the measured section.
    source = fp.offline_uuid(VICTIM)
    path = out / 'world/experience-orbs.dat'
    count = args.query_orbs
    if count:
        row = struct.pack('>iiii16s6d', 0, 7, 1, 0, source, 14.5, -59, 14.5, 0, 0, 0)
        path.write_bytes(b'ASTXP\x00\x00\x01' + struct.pack('>I', count) + row * count)
    with server(out, args, 'query-cost') as (admin, _):
        expect(admin, '/gamemode spectator', 'Spectator')
        expect(admin, '/summon cow -12.5 -59 0.5', 'Summoned new')
        expect(admin, '/loot spawn 3 -59 2 minecraft:blocks/conduit', 'Dropped 1 item')
        response = expect(admin, f'/mobview fixture {count}', 'DP-MOB')
        assert f'DP-MOB ok orbs={count}' in response, response
        print(f'PASS class, interface, mixed, player, item and living queries match full scan with {count} XP orbs')
        samples = []
        # Use longer batches in empty worlds so timer granularity and class
        # initialization are a small part of the cost. Keep dense scans bounded.
        rounds, warmup = (8 if count else 120), 5
        for i in range(warmup + 11):
            response = expect(admin, f'/mobview cost {rounds} {args.query_kind}', 'DP-MOB')
            fields = re.search(r'DP-MOB ok queries=(\d+) nanos=(\d+) bytes=(-?\d+)', response)
            assert fields, response
            n, elapsed, allocated = map(int, fields.groups())
            assert n == rounds * 6 and elapsed > 0
            if i >= warmup:
                samples.append((elapsed / n, allocated / n if allocated >= 0 else -1))
        print('QUERY-COST', json.dumps({'orbs': count, 'kind': args.query_kind, 'warmup_batches': warmup, 'queries_per_batch': rounds * 6,
              'median_ns': statistics.median(row[0] for row in samples),
              'median_java_bytes': statistics.median(row[1] for row in samples),
              'samples': samples}))
    if count:
        assert len(saved_orbs(path.read_bytes())) == count


def check_orb_api(out, args):
    from mob_probe import parse_add_entity, parse_remove
    path = out / 'world/experience-orbs.dat'
    origin = uuid.UUID('ec9a0412-7841-48f4-94c5-ba97cccddc2d')
    trigger = uuid.UUID(bytes=fp.offline_uuid(ADMIN))
    absent = uuid.UUID(int=0)
    # Keep one loaded survivor beyond the first row, one unloaded row outside
    # the store and one End orb. Querying Bukkit must not materialize the far row.
    rows = [
        (0, 5, 2, 10, origin.bytes, trigger.bytes, 14.5, -59, .5, 0, 0, 0, 1),
        (0, 11, 3, 51, trigger.bytes, absent.bytes, -16.0, -59, .5, 0, 0, 0, 0),
        (0, 17, 1, 33, trigger.bytes, trigger.bytes, 10000.5, 71, .5, 0, 0, 0, 2),
        (2, 23, 1, 40, trigger.bytes, trigger.bytes, 14.5, 198, .5, 0, 0, 0, 2),
    ]
    data = bytearray(b'ASTXP\x00\x00\x03' + struct.pack('>I', len(rows)))
    for row in rows:
        data.extend(struct.pack('>iiii16s16s6dB', *row))
    path.write_bytes(data + struct.pack('>I', zlib.crc32(data)))

    def identify(player, start, amount):
        assert wait_until(lambda: any(v == amount for _, v in orb_values(player, start)), 8), (
            player.name, amount, orb_values(player, start))
        wire = next(e for e, v in orb_values(player, start) if v == amount)
        entity = next(parse_add_entity(body) for pid, body, _ in player.packets[start:]
                      if pid == 1 and fp.read_vi(body)[0] == wire)
        return wire, str(uuid.UUID(hex=entity['uuid']))

    def view(command, expect_text):
        response = expect(admin, '/mobview ' + command, 'DP-MOB')
        assert 'DP-MOB ok ' in response and expect_text in response, (command, response)
        return response

    def inspect(entity, argv, viewers):
        wire, uid = entity
        expected = ','.join(sorted(p.name for p in viewers)) or '-'
        return view(f'orb {uid} {wire} {argv}', f'orb={wire} trackers={expected} ')

    with server(out, args, 'orb-api') as (admin, join):
        expect(admin, '/gamemode spectator', 'Spectator')
        victim = join(VICTIM)
        expect(admin, f'/gamemode survival {VICTIM}', 'Survival')
        expect(admin, f'/tp {VICTIM} 0.5 -59 0.5', 'Teleported')
        first, second = identify(admin, 0, 5), identify(admin, 0, 11)
        assert identify(victim, 0, 5) == first and identify(victim, 0, 11) == second
        a = inspect(first, f'{origin} {trigger} ENTITY_DEATH 5 2 NORMAL 2 watch', (admin, victim))
        b = inspect(second, f'{trigger} null PLAYER_DEATH 11 3 NORMAL 2 survivor', (admin, victim))
        expect(admin, f'/data get entity {second[1]} Value', 'following entity data: 11')
        expect(admin, f'/data get entity {second[1]} Count', 'following entity data: 3')
        assert 'ground=true' in a and 'ground=true' in b, (a, b)
        print('PASS live XP orb wire UUID, grouped values, origin, typed lists, bounds, ray and read-only worker guards')

        wire = first[0]
        begin, other = len(victim.packets), len(admin.packets)
        expect(admin, f'/tp {VICTIM} 14.5 -59 0.5', 'Teleported')
        for bot in (victim, admin):
            assert wait_until(lambda: (wire, 9) in orb_values(bot, 0), 8), (bot.name, orb_values(bot, 0))
        assert experience(victim, begin) == [] and not collects(victim, begin) and not collects(admin, other)
        inspect(first, f'{origin} {trigger} ENTITY_DEATH 9 1 NORMAL 2 check', (admin, victim))
        print('PASS cancelled pickup preserves edited value and count through reentrant Bukkit queries and metadata')
        view('release', 'release=' + str(wire))
        for bot, offset in ((victim, begin), (admin, other)):
            assert wait_until(lambda: any(pid == 0x4b and wire in parse_remove(body)
                                          for pid, body, _ in bot.packets[offset:]), 8), (
                bot.name, wire, pids_since(bot, offset))
            assert collects(bot, offset) == [(wire, victim.entity_id, 1)], collects(bot, offset)
            assert orb_values(bot, 0).count((wire, 9)) == 1, orb_values(bot, 0)
            effects = decode_sound_events(bot.packets, offset)
            assert all(sound[0] != 588 for sound in effects), ('duplicate XP pickup sound', bot.name, effects)
        assert wait_until(lambda: bool(experience(victim, begin)), 4)
        awards = experience(victim, begin)
        assert len(awards) == 1 and awards[0][:2] == (1, 11), awards
        view('gone', 'gone=' + str(wire))
        print('PASS one edited XP award, one Take per viewer, expired handle and retained survivor after compaction')
        start = change_dimension(admin, admin, 'the_end', 68)
        end = identify(admin, start, 23)
        inspect(end, f'{trigger} {trigger} GRINDSTONE 23 1 THE_END 1 check', (admin,))
        expect(admin, '/execute if entity @e[type=experience_orb,distance=..512]', 'Test passed, count: 1')
        expect(admin, f'/execute unless entity {first[1]}', 'Test passed, count: 1')
        inspect(second, f'{trigger} null PLAYER_DEATH 11 3 NORMAL 1 check', (victim,))
        assert second[0] not in {eid for eid, _ in orb_values(admin, start)}
        assert end[0] not in {eid for eid, _ in orb_values(victim, 0)}
    saved = saved_orbs(path.read_bytes())
    assert len(saved) == 3 and rows[2] in saved and not any(row[1] in (5, 9) for row in saved), saved
    print('PASS End vs overworld XP visibility and tracker isolation, unloaded row preserved on disk')


def check_orb_grid(out, args):
    path = out / 'world/experience-orbs.dat'
    source = fp.offline_uuid(VICTIM)
    # Dense and indexed paths run in a single session. Start with four local
    # viewers, move one across more than one cell, then return to the cluster.
    rows = [(0.5, 7), (320.5, 17)] + [(1000.0 + i * 2, 1) for i in range(520)]
    data = bytearray(b'ASTXP\x00\x00\x01' + struct.pack('>I', len(rows)))
    for x, value in rows:
        data.extend(struct.pack('>iiii16s6d', 0, value, 1, 0, source, x, 220.0, 0.5, 0, 0, 0))
    path.write_bytes(data)

    def removed(bot, start):
        ids = set()
        for pid, body, _ in bot.packets[start:]:
            if pid != 0x4B:
                continue
            count, pos = fp.read_vi(body)
            for _ in range(count):
                entity, pos = fp.read_vi(body, pos)
                ids.add(entity)
        return ids

    def move(admin, player, x, amount, old):
        start = len(player.packets)
        expect(admin, f'/tp {player.name} {x} -59 0.5', 'Teleported')
        assert wait_until(lambda: old in removed(player, start) and
                          any(value == amount for _, value in orb_values(player, start)), 10), (
            old, removed(player, start), orb_values(player, start), player.error)
        return next(eid for eid, value in orb_values(player, start) if value == amount)

    with server(out, args, 'orb-grid') as (admin, join):
        expect(admin, '/gamerule doMobSpawning false', 'doMobSpawning is now set to: false')
        observer = join('OrbObserver')
        fixed = [admin, join('OrbFixedOne'), join('OrbFixedTwo')]
        players = {peer.entity_id for peer in [*fixed, observer]}
        assert admin.entity_id == 1 and len(players) == 4, players
        loaded = {oid for oid, kind, *_ in decode_add_entities(admin.packets, 0) if kind == 49}
        assert players.isdisjoint(loaded), ('player and restored orb wire IDs collide', players, loaded)
        for peer in [*fixed, observer]:
            expect(admin, f'/gamemode spectator {peer.name}', 'Spectator')
            expect(admin, f'/tp {peer.name} 0.5 -59 0.5', 'Teleported')
            assert wait_until(lambda: bool(orb_values(peer, 0))), peer.name
        near = orb_values(observer, 0)[-1]
        assert near[1] == 7, near
        # Exactly 64 blocks away, but the rounded radius-2 view excludes
        # the orb's chunk. Moving one chunk closer must replay it only once.
        start = len(observer.packets)
        expect(admin, f'/tp {observer.name} -63.5 -59 0.5', 'Teleported')
        assert wait_until(lambda: near[0] in removed(observer, start), 7), removed(observer, start)
        start = len(observer.packets)
        expect(admin, f'/tp {observer.name} -47.5 -59 0.5', 'Teleported')
        assert wait_until(lambda: near in orb_values(observer, start), 7)
        assert orb_values(observer, start) == [near], orb_values(observer, start)
        assert next(i for i, p in enumerate(observer.packets[start:]) if p[0] == 0x2c) < next(
            i for i, p in enumerate(observer.packets[start:]) if p[0] == 1 and fp.read_vi(p[1])[0] == near[0])
        print('PASS XP tracking requires a delivered chunk at the signed 64-block boundary')
        since = len(admin.packets)
        far = move(admin, observer, 320.5, 17, near[0])
        assert move(admin, observer, 0.5, 7, far) == near[0]
        assert move(admin, observer, 320.5, 17, near[0]) == far
        start = change_dimension(admin, observer, 'the_end', 68)
        from mob_probe import parse_remove
        old = next(i for i, p in enumerate(observer.packets[start:]) if p[0] == 0x4b and far in parse_remove(p[1]))
        reset = next(i for i, p in enumerate(observer.packets[start:]) if p[0] == 0x50)
        assert old < reset
        time.sleep(0.3)
        assert not orb_values(observer, start)
        start = change_dimension(admin, observer, 'overworld', -59)
        assert wait_until(lambda: near in orb_values(observer, start), 7), orb_values(observer, start)
        expect(admin, f'/spawnpoint {observer.name} 0 -59 0', 'spawn point')
        expect(admin, '/gamerule keepInventory true', 'is now set to: true')
        died = len(observer.packets)
        expect(admin, f'/kill {observer.name}', 'Killed')
        receive(observer, 0x42, died)
        start = respawn(observer)
        assert wait_until(lambda: near in orb_values(observer, start), 7), orb_values(observer, start)
        old = next(i for i, p in enumerate(observer.packets[start:]) if p[0] == 0x4b and near[0] in parse_remove(p[1]))
        reset = next(i for i, p in enumerate(observer.packets[start:]) if p[0] == 0x50)
        replay = next(i for i, p in enumerate(observer.packets[start:]) if p[0] == 1 and fp.read_vi(p[1])[0] == near[0])
        assert old < reset < replay
        print('PASS world switches and same-world Respawn withdraw old XP before replay')
        assert near[0] not in removed(admin, since) and not orb_values(admin, since)
        assert all(not collects(peer, 0) for peer in [*fixed, observer])
        assert max(players) >= len(rows), ('expected multi-byte player IDs', players)
        start = len(admin.packets)
        expect(admin, '/loot spawn 0 -59 0 minecraft:blocks/conduit', 'Dropped 1 item')
        assert wait_until(lambda: item_spawns_since(admin, start) == 1)
        item = next(eid for eid, kind, *_ in decode_add_entities(admin.packets, start) if kind == 71)
        late = join('OrbLate')
        assert len({*players, near[0], far, item, late.entity_id}) == 8, (
            players, near, far, item, late.entity_id)
        print('PASS first player ID, restored XP, high VarInt IDs, Java drops and late joins share no IDs')
    assert len(saved_orbs(path.read_bytes())) == len(rows)
    print('PASS 522 XP orbs, four viewers, dense/index transitions and cross-cell removal/reappearance')


def check_orb_storage(out, args):
    path = out / 'world/experience-orbs.dat'
    victim_id, killer_id = fp.offline_uuid(VICTIM), fp.offline_uuid(ADMIN)
    # A legacy world can contain an orb whose source is known but trigger is not.
    path.write_bytes(b'ASTXP\x00\x00\x01' + struct.pack('>Iiiii16s6d', 1,
                     2, 3, 1, 0, victim_id, 0.5, 68, 0.5, 0, 0, 0))
    with server(out, args, 'orb-migration') as (admin, join):
        victim = join(VICTIM)
        for key, value in [('naturalRegeneration', 'false'), ('doMobSpawning', 'false'),
                           ('keepInventory', 'false'), ('doImmediateRespawn', 'false'), ('pvp', 'true')]:
            expect(admin, f'/gamerule {key} {value}', f'is now set to: {value}')
        for player in (admin, victim):
            expect(admin, '/clear ' + player.name, 'Cleared')
            expect(admin, '/gamemode survival ' + player.name, 'Survival')
            expect(admin, f'/tp {player.name} 0.5 -59 0.5', 'Teleported')
        mode(admin, 'hold-orb')
        for plugin_damage in (False, True):
            expect(admin, f'/deathprobe food {VICTIM} 1 20 5 0 10 80 80', 'DP-FOOD 1.0/20/5.0')
            levels(admin, 1)
            a, b = len(admin.packets), len(victim.packets)
            if plugin_damage:
                expect(admin, f'/deathprobe injure {VICTIM} entity', 'DP-INJURE=0.0')
            else:
                admin.send(0x19, fp.vi(victim.entity_id) + fp.vi(1) + b'\x00')
            receive(victim, 0x42, b)
            assert wait_until(lambda: any(v == 7 for _, v in orb_values(admin, a)), 5), orb_values(admin, a)
            if not plugin_damage:
                respawn(victim)
                expect(admin, f'/tp {VICTIM} 0.5 -59 0.5', 'Teleported')
        counters(admin, 'attack=2/' + ADMIN, 'killer=' + ADMIN)
        expect(admin, '/gamemode spectator', 'Spectator')
    original = path.read_bytes()
    rows = saved_orbs(original)
    assert len(rows) == 3, rows
    assert all(row[4] == victim_id for row in rows), rows
    assert sorted((row[0], row[1], row[5]) for row in rows) == [
        (0, 7, killer_id), (0, 7, killer_id), (2, 3, bytes(16))], rows
    print('PASS v1 orb migration, PvP and plugin killer UUIDs, world identity and checksum')

    if original[7] == 3:
        assert all(row[-1] == 0 for row in rows), rows
        # A true v2 record carries both UUIDs but no spawn reason.
        legacy = b'ASTXP\x00\x00\x02' + struct.pack('>I', len(rows))
        legacy += b''.join(struct.pack('>iiii16s16s6d', *row[:-1]) for row in rows)
        path.write_bytes(legacy + struct.pack('>I', zlib.crc32(legacy)))
    with server(out, args, 'orb-reload') as (admin, _):
        assert wait_until(lambda: len(orb_values(admin, 0)) == 2, 5), orb_values(admin, 0)
        start = len(admin.packets)
        expect(admin, '/gamemode survival', 'Survival')
        assert wait_until(lambda: len(collects(admin, start)) == 2, 7), collects(admin, start)
        counters(admin, 'pickups=2/2/2', 'from=' + str(uuid.UUID(bytes=victim_id)),
                 'trigger=' + str(uuid.UUID(bytes=killer_id)))
        start = change_dimension(admin, admin, 'the_end', 68)
        assert wait_until(lambda: len(collects(admin, start)) == 1, 7), (
            orb_values(admin, start), collects(admin, start))
        counters(admin, 'pickups=3/3/3', 'trigger=null')
    assert saved_orbs(path.read_bytes()) == []
    print('PASS reloaded Paper XP events distinguish source, killer and absent legacy trigger')

    # Keep all fields in range while editing one value and leaving the original checksum.
    corrupt = bytearray(original)
    corrupt[19] ^= 1
    path.write_bytes(corrupt)
    with server(out, args, 'orb-corrupt') as (admin, _):
        assert not orb_values(admin, 0)
        expect(admin, f'/xp set {ADMIN} 2 levels', 'Set 2 experience levels')
        expect(admin, '/kill ' + ADMIN, 'Killed')
    assert path.read_bytes() == corrupt
    assert '[xp] failed to load' in (out / 'orb-corrupt.log').read_text(encoding='utf-8', errors='replace')
    print('PASS valid-looking orb edit with stale checksum rejected without replacing the original')
    if original[7] == 3:
        # Structural validation is independent of CRC correctness.
        bad_reason = bytearray(original)
        bad_reason[-5] = 255
        struct.pack_into('>I', bad_reason, len(bad_reason) - 4, zlib.crc32(bad_reason[:-4]))
        path.write_bytes(bad_reason)
        with server(out, args, 'orb-invalid-reason') as (admin, _):
            assert not orb_values(admin, 0)
            expect(admin, f'/xp set {ADMIN} 2 levels', 'Set 2 experience levels')
            expect(admin, '/kill ' + ADMIN, 'Killed')
        assert path.read_bytes() == bad_reason
        assert '[xp] failed to load' in (out / 'orb-invalid-reason.log').read_text(encoding='utf-8', errors='replace')
        print('PASS v2 trigger migration and invalid v3 reason with valid checksum rejected without overwrite')


def check_damage_rules(admin, victim):
    expect(admin, '/gamerule doMobSpawning false', 'doMobSpawning is now set to: false')
    expect(admin, '/gamerule doImmediateRespawn false', 'doImmediateRespawn is now set to: false')
    expect(admin, '/gamerule naturalRegeneration false', 'naturalRegeneration is now set to: false')
    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    mode(admin, 'default')
    checks = [
        ('fallDamage', 'fall_damage', 'source', ('fall', 'ender_pearl', 'stalagmite')),
        ('fireDamage', 'fire_damage', 'fire', ('lava', 'campfire', 'in_fire', 'on_fire', 'hot_floor',
                                                'unattributed_fireball', 'fireball')),
        ('drowningDamage', 'drowning_damage', 'drown', ('drown',)),
        ('freezeDamage', 'freeze_damage', 'freeze', ('freeze',)),
    ]
    for alias, key, plugin, types in checks:
        expect(admin, f'/gamerule {alias} false', 'is now set to: false')
        expect(admin, f'/gamerule minecraft:{key}', 'currently set to: false')
        for index, damage in enumerate(types):
            cause = damage if index % 2 else 'minecraft:' + damage
            expect(admin, f'/damage {VICTIM} 1 {cause}', f'minecraft:{damage} disabled by game rules')
        expect(admin, f'/deathprobe injure {VICTIM} {plugin}', 'DP-INJURE=20.0')
    state(admin, VICTIM, 'hp=20.0')
    counters(admin, 'damage=0/- death=0/0/-')
    expect(admin, f'/damage {VICTIM} 1 minecraft:lightning_bolt', 'Damaged ' + VICTIM)
    state(admin, VICTIM, 'hp=19.0')
    before = len(victim.packets)
    expect(admin, '/kill ' + VICTIM, 'Killed')
    receive(victim, 0x42, before)
    counters(admin, 'damage=2/generic_kill death=1/1/generic_kill')
    print('PASS four disabled damage rules block all 12 registry members without blocking lightning or /kill')
    respawn(victim)
    mode(admin, 'default')
    health = 20
    for alias, key, plugin, types in checks:
        expect(admin, f'/gamerule minecraft:{key} true', 'is now set to: true')
        expect(admin, f'/gamerule {alias}', 'currently set to: true')
        expect(admin, f'/damage {VICTIM} 1 {types[0]}', 'Damaged ' + VICTIM)
        health -= 2
        expect(admin, f'/deathprobe injure {VICTIM} {plugin}', f'DP-INJURE={health}.0')
    counters(admin, 'damage=8/freeze death=0/0/-')
    print('PASS canonical and legacy keys restore both command and Bukkit DamageSource damage')


def check_mob_storage(out, args):
    import re
    from mob_probe import parse_add_entity, parse_remove

    def path(dimension):
        return out / 'world' / ('', 'DIM-1', 'DIM1')[dimension] / 'mobs.dat'

    def encode(name, network_id, x, y, z, hp, age=0):
        key = name.encode('utf8')
        return (struct.pack('<H', len(key)) + key + struct.pack('<i7d2fiiB', network_id, x, y, z,
                0, 0, 0, hp, 0, 0, age, 0, 1))

    def decode(dimension):
        body = path(dimension).read_bytes()
        traits = body[:8] == b'MCMOBS5\n'
        assert (traits or body[:8] == b'MCMOBS2\n') and len(body) >= 20, body[:20]
        assert zlib.crc32(body[:-4]) == struct.unpack_from('<I', body, len(body) - 4)[0]
        dim, count = struct.unpack_from('<iI', body, 8)
        assert dim == dimension and count <= 512
        result = []
        off = 16
        row = struct.Struct('<i7d2fiiBi' + ('iHBBHHH16s' if traits else ''))
        for _ in range(count):
            length = struct.unpack_from('<H', body, off)[0]
            off += 2
            name = body[off:off + length].decode('utf8')
            off += length
            fields = row.unpack_from(body, off)
            if traits:
                # Only the controlled /summon targets have a known command origin.
                assert fields[14:17] == (0,0,0) and fields[17] == (2 if dimension else 0), (name,fields)
                assert fields[18:] == (0,0,0,bytes(16)), (name, fields)
            result.append((name, *fields[:14]))
            off += row.size
        assert off == len(body) - 4
        return result

    def mobs(bot, start=0):
        return [parse_add_entity(body) for pid, body, _ in bot.packets[start:] if pid == 0x01
                and body[fp.read_vi(body)[1]:][:6] == b'MCMOBS']

    def summon(admin, command):
        response = expect(admin, command, 'Summoned new')
        return int(re.search(r'network entity id (\d+)', response)[1])

    # A v1 save with two dormant entries. A missing mod must not be resolved by
    # its old numerical ID, even when that ID is currently a vanilla zombie.
    missing = encode('retired:missing', 150, .5, -59, .5, 3, 43)
    sleeping = encode('pig', 150, 12000.5, -59, .5, 5.75, 27)
    legacy = encode('pig', 150, 3.5, -59, .5, 5.75, 1)
    path(0).write_bytes(b'MCMOBS1\n' + struct.pack('<I', 3) + missing + sleeping + legacy)
    with server(out, args, 'mob-first') as (admin, join):
        expect(admin, '/gamerule doMobSpawning false', 'doMobSpawning is now set to: false')
        nether, end = join('NetherVisitor'), join('EndVisitor')
        for bot in (admin, nether, end):
            expect(admin, '/gamemode creative ' + bot.name, 'Creative')
        expect(nether, '/summon pig', 'do not have permission')
        assert wait_until(lambda: mobs(admin)), mobs(admin)
        assert len(mobs(admin)) == 1 and mobs(admin)[0]['type'] != 150, mobs(admin)
        old = mobs(admin)[0]['id']
        n0 = change_dimension(admin, nether, 'the_nether', 130)
        e0 = change_dimension(admin, end, 'the_end', 84)
        expect(admin, '/execute in minecraft:the_nether run fill -4 129 -4 8 129 4 stone', 'Successfully filled')
        expect(admin, '/execute in minecraft:the_end run fill -4 83 -4 8 83 4 stone', 'Successfully filled')
        start = len(admin.packets)
        n = summon(admin, '/execute in minecraft:the_nether run summon cow 3.5 130 0.5')
        e = summon(admin, '/execute in minecraft:the_end run summon chicken 3.5 84 0.5')
        assert len({old, n, e}) == 3
        assert wait_until(lambda: mobs(nether, n0) and mobs(end, e0), 8)
        assert not mobs(admin, start), mobs(admin, start)
        assert [m['id'] for m in mobs(nether, n0)] == [n], mobs(nether, n0)
        assert [m['id'] for m in mobs(end, e0)] == [e], mobs(end, e0)
        types = [mobs(admin)[0]['type'], mobs(nether, n0)[0]['type'], mobs(end, e0)[0]['type']]
        assert len(set(types)) == 3, types
        print('PASS v1 name migration and separate live overworld, Nether and End entities with non-op protection')

        expect(admin, '/gamerule doMobLoot true', 'doMobLoot is now set to: true')
        expect(admin, '/deathprobe gear ' + nether.name + ' sword none 0', 'DP-GEAR=')
        start = change_dimension(admin, admin, 'the_nether', 130)
        assert wait_until(lambda: any(m['id'] == n for m in mobs(admin, start)), 5)
        target = summon(admin, '/summon pig ~1 ~ ~')
        assert wait_until(lambda: any(m['id'] == target for m in mobs(nether, n0)), 5)
        source, local, remote = len(admin.packets), len(nether.packets), len(end.packets)
        for _ in range(5):
            admin.send(0x19, fp.vi(target) + fp.vi(1) + b'\x00')
            if wait_until(lambda: any(pid == 0x4B and target in parse_remove(body)
                                      for pid, body, _ in admin.packets[source:]), .66):
                break
        assert any(pid == 0x4B and target in parse_remove(body) for pid, body, _ in nether.packets[local:])
        assert wait_until(lambda: item_spawns_since(nether, local), 5)
        assert not item_spawns_since(end, remote)
        change_dimension(admin, admin, 'overworld', -59)
        print('PASS Nether mob combat publishes its loot only to Nether observers')

    saved = [decode(i) for i in range(3)]
    assert [len(d) for d in saved] == [3, 1, 1], saved
    assert [d[-1][0] for d in saved] == ['pig', 'cow', 'chicken'], saved
    assert saved[0][0][0] == 'retired:missing' and saved[0][0][11] == 43, saved[0]
    assert saved[0][1][2] == 12000.5 and saved[0][1][11] == 27, saved[0]
    assert saved[0][2][8] == 5.75, saved[0]
    with server(out, args, 'mob-restored') as (admin, join):
        nether, end = join('NetherVisitor'), join('EndVisitor')
        for idx, bot in enumerate((admin, nether, end)):
            assert wait_until(lambda: mobs(bot), 12), (idx, mobs(bot))
            assert [m['type'] for m in mobs(bot)] == [types[idx]], (idx, mobs(bot), types)
        assert len({mobs(p)[0]['id'] for p in (admin, nether, end)}) == 3
    again = [decode(i) for i in range(3)]
    assert again[0][:2] == saved[0][:2], again
    assert again[0][2][8] == 5.75
    print('PASS restart preserves dimension, partial health, unresolved mod identity and unloaded chunk age')

    # A valid first row and truncated last row must not lead to partial spawns.
    broken = [b'MCMOBS1\n' + struct.pack('<I', 2) + legacy + legacy[:-2],
              path(1).read_bytes()[:-1] + bytes([path(1).read_bytes()[-1] ^ 32])]
    for dim, content in enumerate(broken):
        path(dim).write_bytes(content)
    with server(out, args, 'mob-corrupt') as (admin, join):
        nether, end = join('NetherVisitor'), join('EndVisitor')
        assert wait_until(lambda: mobs(end), 12)
        time.sleep(.6)
        assert not mobs(admin) and not mobs(nether), (mobs(admin), mobs(nether))
        assert [m['type'] for m in mobs(end)] == [types[2]]
    assert all(path(i).read_bytes() == content for i, content in enumerate(broken))
    assert len(decode(2)) == 1
    print('PASS corrupt v1 and checked dimension files neither partially activate nor overwrite, healthy End still saves')


def check_mob_api(admin, victim):
    import re
    from mob_probe import parse_add_entity, parse_remove

    def view(command):
        response = expect(admin, '/mobview ' + command, 'DP-MOB')
        assert 'DP-MOB ok ' in response, response
        return dict(re.findall(r'(\w+)=([A-Za-z0-9,.-]+)', response))

    def summon(bot, kind, xyz, world='overworld'):
        begin = len(bot.packets)
        line = expect(admin, f'/execute in minecraft:{world} run summon {kind} {xyz}', 'Summoned new')
        wire = int(re.search(r'network entity id (\d+)', line)[1])
        spawn = bot.wait_packet(lambda p: p[0] == 1 and fp.read_vi(p[1])[0] == wire,
                                start=begin, timeout=8)
        assert spawn, (line, pids_since(bot, begin))
        actor = parse_add_entity(spawn[1])
        uid = str(uuid.UUID(hex=actor['uuid']))
        dimension = {'overworld': 'NORMAL', 'the_end': 'THE_END', 'the_nether': 'NETHER'}[world]
        return wire, uid, f'check {uid} {wire} {kind.upper()} {dimension}'

    def inspect(actor, *tracking):
        fields = view(actor[2])
        expected = ','.join(sorted(p.name for p in tracking)) or '-'
        assert int(fields['id']) == actor[0] and fields['trackers'] == expected, (actor, fields, expected)
        return fields

    def removed(bot, start, wire):
        assert wait_until(lambda: any(pid == 0x4b and wire in parse_remove(body)
                                      for pid, body, _ in bot.packets[start:]), 8), (wire, pids_since(bot, start))

    expect(admin, '/gamerule doMobSpawning false', 'doMobSpawning is now set to: false')
    for player in (admin, victim):
        expect(admin, '/gamemode creative ' + player.name, 'Creative')
    expect(admin, '/tp ' + ADMIN + ' -0.5 -59 -0.5', 'Teleported')
    # Retain the first mob at a signed chunk edge. The other chamber keeps a
    # live tail row to be moved by the first death without obscuring the hit.
    expect(admin, '/fill -5 -59 1 0 -57 3 stone', 'Successfully filled')
    for x in (-1, -4):
        expect(admin, f'/fill {x} -59 2 {x} -58 2 air', 'Successfully filled')
    zombie = summon(admin, 'zombie', '-0.5 -59 2.5')
    cow = summon(admin, 'cow', '-3.5 -59 2.5')
    before = inspect(zombie, admin, victim)
    assert before['target'] == '-' and before['ground'] == 'true', before
    inspect(cow, admin, victim)
    print('PASS native mob IDs, Bukkit type and UUID, chunk membership, body overlap and entity ray contact')

    change_dimension(admin, victim, 'the_end', 68)
    pig = summon(victim, 'pig', '1.5 68 0.5', 'the_end')
    inspect(pig, victim)
    inspect(zombie, admin)
    change_dimension(admin, victim, 'the_nether', 130)
    bird = summon(victim, 'chicken', '1.5 130 0.5', 'the_nether')
    inspect(bird, victim)
    inspect(pig)
    assert len({e[1] for e in (zombie, cow, pig, bird)}) == 4
    print('PASS global UUID lookup selects one world, viewer changes never leak mobs across all three worlds')

    start = len(admin.packets)
    # Leave the two-chunk client view but stay inside the 128-block
    # despawn radius. The same live UUID must be replayed on the way back.
    expect(admin, '/tp ' + ADMIN + ' 96.5 -59 0.5', 'Teleported')
    removed(admin, start, zombie[0])
    inspect(zombie)
    start = len(admin.packets)
    expect(admin, '/tp ' + ADMIN + ' -0.5 -59 -0.5', 'Teleported')
    assert admin.wait_packet(lambda p: p[0] == 1 and fp.read_vi(p[1])[0] == zombie[0], start=start, timeout=8)
    expect(admin, '/gamemode survival ' + ADMIN, 'Survival')
    assert wait_until(lambda: inspect(zombie, admin)['target'] == ADMIN, 5)
    expect(admin, '/gamemode creative ' + ADMIN, 'Creative')
    assert wait_until(lambda: inspect(zombie, admin)['target'] == '-', 5)
    assert int(inspect(zombie, admin)['age']) > int(before['age'])
    assert view('arm ' + zombie[1])['armed'] == str(zombie[0])
    print('PASS signed view changes, tracker replay, live target and age, nine async query rejections')

    expect(admin, '/fill -1 -59 1 -1 -58 1 air', 'Successfully filled')
    mark = len(admin.packets)
    admin.send(0x19, fp.vi(zombie[0]) + fp.vi(1) + b'\x00')
    removed(admin, mark, zombie[0])
    inspect(cow, admin)
    replacement = summon(admin, 'pig', '-0.5 -59 2.5')
    inspect(replacement, admin)
    assert replacement[1] != zombie[1] and view('stale')['stale'] == str(zombie[0])
    print('PASS retained world handle matches damage and death, swapped tail stays live, slot reuse is isolated')


def check_mob_worlds(admin, victim):
    import re
    from mob_probe import parse_add_entity, parse_damage_event, parse_entity_event, parse_remove

    expect(admin, '/gamerule doMobSpawning false', 'doMobSpawning is now set to: false')
    expect(admin, '/gamerule naturalRegeneration false', 'naturalRegeneration is now set to: false')
    expect(admin, '/fill -12 67 -4 8 67 4 stone', 'Successfully filled')
    expect(admin, '/fill 1 68 -2 1 70 2 stone', 'Successfully filled')
    expect(admin, '/gamemode survival ' + ADMIN, 'Survival')
    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    expect(admin, '/tp ' + ADMIN + ' 0.5 68 0.5', 'Teleported')
    change_dimension(admin, victim, 'the_end', 68)
    expect(admin, '/deathprobe gear ' + VICTIM + ' sword none 0', 'DP-GEAR=')
    expect(admin, '/deathprobe food ' + ADMIN + ' 20 20 5 0 10 80 80', 'DP-FOOD 20.0')
    a, b = len(admin.packets), len(victim.packets)
    summoned = expect(admin, '/summon zombie 2.3 68 0.5', 'Summoned new')
    mob_id = int(re.search(r'network entity id (\d+)', summoned)[1])

    def packets(bot, start):
        result = []
        for pid, body, _ in bot.packets[start:]:
            if pid == 0x01:
                if fp.read_vi(body)[0] == mob_id:
                    result.append(('spawn', parse_add_entity(body)['uuid']))
            elif pid in (0x23, 0x51, 0x63) and fp.read_vi(body)[0] == mob_id:
                result.append(('move', pid))
            elif pid == 0x4B and mob_id in parse_remove(body):
                result.append(('remove', mob_id))
            elif pid == 0x22 and parse_entity_event(body)['id'] == mob_id:
                result.append(('status', parse_entity_event(body)['event']))
            elif pid == 0x19:
                event = parse_damage_event(body)
                if event['direct'] == mob_id or event['cause'] == mob_id:
                    result.append(('hit', event['id']))
        return result

    def cross(bot, destination, previous=None):
        before = change_dimension(admin, bot, destination, 68)
        # Moves queued while the command is pending still belong to the old
        # dimension. The wire boundary is the 0x50 Respawn frame itself.
        r = next(i for i in range(before, len(bot.packets)) if bot.packets[i][0] == 0x50)
        if previous is not None:
            removed = [eid for pid, body, _ in bot.packets[before:r] if pid == 0x4B
                       for eid in parse_remove(body)]
            assert removed.count(previous) == 1, (previous, removed)
        return r + 1

    def hit(bot):
        bot.send(0x19, fp.vi(mob_id) + fp.vi(1) + b'\x00')

    def spawns(bot, start):
        return [value for tag, value in packets(bot, start) if tag == 'spawn']

    assert wait_until(lambda: spawns(admin, a), 5), summoned
    first = spawns(admin, a)
    hit(victim)
    hit(admin)
    time.sleep(.7)
    assert not packets(victim, b), packets(victim, b)
    assert not [p for p in packets(admin, a) if p[0] in ('status', 'hit')], packets(admin, a)
    state(admin, VICTIM, 'hp=20.0')
    state(admin, ADMIN, 'hp=20.0')
    print('PASS same-coordinate End player cannot be targeted or attack, and stone wall blocks both melee directions')

    expect(admin, '/tp ' + ADMIN + ' -10.5 68 0.5', 'Teleported')
    expect(admin, '/fill 1 68 -2 1 70 2 air', 'Successfully filled')
    hit(admin)
    time.sleep(.3)
    expect(admin, '/tp ' + ADMIN + ' 0.5 76 0.5', 'Teleported')
    hit(admin)
    time.sleep(1.1)
    assert not [p for p in packets(admin, a) if p[0] in ('status', 'hit')], packets(admin, a)
    state(admin, ADMIN, 'hp=20.0')
    assert not packets(victim, b)
    print('PASS long-range and vertically separated attacks rejected, including hostile AI')

    expect(admin, '/gamemode creative ' + VICTIM, 'Creative')
    entered = cross(victim, 'overworld')
    assert wait_until(lambda: spawns(victim, entered), 5)
    assert first == spawns(victim, entered) and len(first) == 1, (first, spawns(victim, entered))
    away = cross(admin, 'the_end', mob_id)
    mark = len(victim.packets)
    pig = expect(admin, '/summon pig ~1 ~ ~', 'Summoned new')
    pig_id = int(re.search(r'network entity id (\d+)', pig)[1])
    assert wait_until(lambda: any(m[0] == pig_id for m in decode_add_entities(admin.packets, away)))
    assert pig_id != mob_id and not any(m[0] == pig_id for m in decode_add_entities(victim.packets, mark))
    hit(admin)
    time.sleep(.65)
    assert not packets(admin, away), packets(admin, away)
    assert not [p for p in packets(victim, entered) if p[0] in ('status', 'hit')], packets(victim, entered)
    back = cross(admin, 'overworld', pig_id)
    assert wait_until(lambda: spawns(admin, back), 5)
    assert spawns(admin, back) == first and spawns(victim, entered) == first
    print('PASS dimension-local summon, old-world removal, single stable snapshot and remote attack rejection')

    away = cross(victim, 'the_end', mob_id)
    assert wait_until(lambda: ('hit', admin.entity_id) in packets(admin, back), 5), packets(admin, back)
    for _ in range(7):
        hit(admin)
        if wait_until(lambda: ('remove', mob_id) in packets(admin, back), .65):
            break
    local = packets(admin, back)
    assert ('status', 2) in local and ('status', 3) in local and local.count(('remove', mob_id)) == 1, local
    assert not packets(victim, away), packets(victim, away)
    assert not [s for s in decode_sound_events(victim.packets, away) if s[0] in (1245, 1252)]
    assert spawns(admin, back) == first
    print('PASS real mob hit, hurt, death, sound and removal stay in the owning dimension')


def check_item_lifecycle(out, args):
    with server(out, args, 'item-lifecycle') as (admin, join):
        expect(admin, f'/gamemode creative {ADMIN}', 'Creative')
        expect(admin, f'/tp {ADMIN} 0.5 -59 0.5', 'Teleported')
        admin.move(.5, -59, .5)

        def inspect(action='state'):
            body = expect(admin, f'/deathprobe pile {ADMIN} {action}', 'DP-PILE')
            data = dict(x.split('=', 1) for x in body.split('DP-PILE ', 1)[1].split() if '=' in x)
            assert data.get('thread', 'true').startswith('true'), data
            return data

        def pair(action, small, large, merges, new='-'):
            before = inspect(action)
            assert before['merged'] == '0' and before['fixed'] == '32767', (action, before)
            released = inspect('release')
            assert wait_until(lambda: int(inspect()['age']) >= int(released['age']) + 8, 8), (action, inspect())
            data = inspect()
            expected = dict(small=small, large=large, merged=str(merges), new=new, expired='0')
            assert all(data[key] == value for key, value in expected.items()), (action, expected, data)
            if merges == 1 and small == '-' and new == '-':
                assert int(data['delay']) > 5000, (action, data)
            if action in ('fixed', 'veto'):
                assert int(data['fixed']) == 32767, (action, data)

        assert inspect('bounds')['bounds'].startswith('4/true/true')
        pair('swords', 'DIAMOND_SWORD/1/1', 'DIAMOND_SWORD/1/1', 0)
        pair('over', 'SNOWBALL/5/16', 'SNOWBALL/12/16', 0)
        pair('snow', '-', 'SNOWBALL/16/16', 1)
        pair('normal', '-', 'APPLE/5/64', 1)
        print('PASS 1/16/64 prototypes, capacity boundaries, smaller source and longest pickup delay')
        pair('down', 'APPLE/2/4', 'APPLE/3/4', 0)
        pair('pdc', 'APPLE/2/4', 'APPLE/3/4', 0)
        pair('up', '-', 'SNOWBALL/27/32', 1)
        pair('mismatch', 'APPLE/2/16', 'APPLE/3/16', 0)
        print('PASS explicit stack limits below and above prototypes, custom data and unequal patches')
        pair('fixed', 'APPLE/2/64', 'APPLE/3/64', 0)
        pair('veto', 'APPLE/2/64', 'APPLE/3/64', 1)
        pair('retag', 'APPLE/2/64', 'APPLE/3/64', 1)
        pair('restack', 'APPLE/2/64', 'BREAD/4/64', 1)
        pair('reuse', '-', 'APPLE/3/64', 1, 'BREAD/7/64')
        print('PASS infinite pickup delay, merge cancellation, ownership and generation revalidation')
        for action in ('expire', 'expire-veto', 'expire-reuse'):
            inspect(action)
            inspect('release')
            assert wait_until(lambda: inspect()['expired'] == '1', 6), (action, inspect())
            data = inspect()
            assert data['merged'] == '0' and data['small'] == '-', (action, data)
            assert data['large'] == ('APPLE/3/64' if action == 'expire-veto' else '-'), (action, data)
            assert data['new'] == ('BREAD/7/64' if action == 'expire-reuse' else '-'), (action, data)
            assert 0 <= int(data['age']) < 200, (action, data)
        print('PASS 6000-tick expiry, veto age reset and same-slot replacement survival')
        pair('wide', 'APPLE/6/99', 'APPLE/64/99', 1)
        assert inspect('wide-rows')['wide'].startswith('3/APPLE/65/99/APPLE/99/99')

    data = out / 'world/item-drops.dat'
    rows = saved_drops(data.read_bytes(), extended=True)
    assert sorted(row[2] for row in rows) == [6, 64, 65, 99], rows
    with server(out, args, 'item-lifecycle-restart') as (admin, join):
        expect(admin, f'/deathprobe pile {ADMIN} load', 'DP-PILE counts=[6,64,65,99]')
        print('PASS merge to 64 retains the remainder, manual 65/99 stacks and custom data survive restart')

    # The checksum is valid and the patch is well formed, but the largest
    # synthetic record would violate its new component limit by exactly one.
    damaged = bytearray(data.read_bytes())
    last = next(row for row in saved_drops(damaged, extended=True) if row[2] == 99)
    assert last[3][-2:] == bytes([1, 99]), last
    damaged[last[4] + len(last[3]) - 1] = 98
    struct.pack_into('>I', damaged, 16, zlib.crc32(damaged[20:]))
    data.write_bytes(damaged)
    with server(out, args, 'item-lifecycle-invalid') as (admin, join):
        expect(admin, f'/deathprobe pile {ADMIN} load', 'DP-PILE counts=[]')
        assert not item_spawns_since(admin, 0)
    assert data.read_bytes() == damaged
    print('PASS valid-CRC overflow row is rejected atomically, original file retained')


def check_pickup_events(admin, picker):
    from mob_probe import parse_remove

    for bot in (admin, picker):
        expect(admin, '/gamemode creative ' + bot.name, 'Creative')
        expect(admin, f'/tp {bot.name} 0.5 -59 0.5', 'Teleported')
        bot.move(.5, -59, .5)

    def inspect(action='state'):
        body = expect(admin, f'/deathprobe catchitem {VICTIM} {action}', 'DP-CATCH')
        data = dict(x.split('=', 1) for x in body.split('DP-CATCH ', 1)[1].split() if '=' in x)
        assert data['thread'].startswith('true'), data
        return data

    def packets(bot, mark, entity):
        for pid, body, _ in bot.packets[mark:]:
            if pid in (0x01, 0x61, 0x7a) and fp.read_vi(body)[0] == entity:
                yield pid, body
            elif pid == 0x4b and entity in parse_remove(body):
                yield pid, body

    def case(action, *, steps='A5/0L5/0E5/0', slot='-', rest='APPLE/5/0', animation=0,
             created='-', enchant=0):
        viewers = (admin, picker)
        marks = [len(bot.packets) for bot in viewers]
        initial = inspect(action)
        entity = int(initial['id'])
        assert initial['steps'] == '' and initial['rest'] == 'APPLE/5/0', initial
        for bot, mark in zip(viewers, marks):
            assert wait_until(lambda: sum(pid == 1 for pid, _ in packets(bot, mark, entity)) == 1, 5), (
                action, initial, bot.name)
        marks = [len(bot.packets) for bot in viewers]
        inspect('release')
        assert wait_until(lambda: inspect()['steps'] != '', 7), (action, inspect())
        data = inspect()
        expected = dict(steps=steps, slot=slot, rest=rest, new=created, enchant=str(enchant))
        assert all(data[key] == value for key, value in expected.items()), (action, expected, data)
        # The following host ticks must neither duplicate a credit nor turn a
        # cancelled flight into an actual debit.
        for bot, mark in zip(viewers, marks):
            def wire():
                return [pid for pid, _ in packets(bot, mark, entity)]
            if rest == '-':
                assert wait_until(lambda: 0x4b in wire(), 5), (action, bot.name, wire())
            elif action == 'partial':
                assert wait_until(lambda: 0x61 in wire(), 5), wire()
                meta = next(body for pid, body in packets(bot, mark, entity) if pid == 0x61)
                pos = fp.read_vi(meta)[1]
                assert meta[pos:pos+3] == bytes([8, 7, 3]), meta.hex()
            elif action == 'fly':
                assert wait_until(lambda: 1 in wire(), 5), wire()
                assert wire().index(0x7a) < wire().index(1), wire()
            takes = [p for p in collects(bot, mark) if p[0] == entity]
            assert takes == ([(entity, picker.entity_id, animation)] if animation else []), (action, takes, wire())
            assert (0x4b in wire()) == (rest == '-'), (action, wire())
        assert inspect() == data, (action, data, inspect())

    case('full', steps='A5/5', slot='STONE/64/0')
    case('partial', steps='A5/3L2/3E2/3', slot='APPLE/64/0', rest='APPLE/3/0', animation=2)
    print('PASS pickup attempt sees a full inventory, partial views credit only two and retain three')
    case('attempt', steps='A5/0')
    case('legacy', steps='A5/0L5/0')
    case('modern')
    print('PASS staged pickup vetoes stop subsequent events and preserve the drop and both inventories')
    case('override', steps='A5/0L5/0cE5/0c', slot='APPLE/5/0', rest='-', animation=5)
    case('silent', slot='APPLE/5/0', rest='-')
    case('fly', steps='A5/0', animation=5)
    print('PASS player and entity pre-cancellation, suppressed animations and cancelled fly replay')
    case('replace', steps='A5/0L5/0E1/0', slot='DIAMOND_SWORD/1/37', enchant=3, rest='-', animation=1)
    case('fill', slot='STONE/64/0')
    print('PASS metadata replacement and late inventory capacity changes survive plugin callbacks')
    case('owner')
    case('reuse', rest='-', created='BREAD/7/0')
    case('move')
    print('PASS owner edits, item generation reuse and teleporting the picker prevent stale debits')


def check_ability_storage(out, args):
    guest, damaged = 'FlightGuest', 'FlightBroken'

    def file(who):
        return out / 'world/playerdata' / (str(uuid.UUID(bytes=fp.offline_uuid(who))) + '.dat')

    def raw(who):
        return gzip.decompress(file(who).read_bytes())

    def tag(kind, key, value=b''):
        return struct.pack('>BH', kind, len(key)) + key.encode() + value

    def api(who, action='state', **expected):
        line = expect(admin, f'/deathprobe flight {who} {action}', 'DP-FLIGHT')
        data = dict(x.split('=', 1) for x in line.split('DP-FLIGHT ', 1)[1].split() if '=' in x)
        assert data['thread'].startswith('true'), data
        for key, value in expected.items():
            assert data.get(key) == value, (who, action, key, value, data)
        return data

    def first(bot, flags, fly, walk):
        frames = [(i, body) for i, (pid, body, _) in enumerate(bot.packets) if pid == 0x3e]
        assert len(frames) == 1, (bot.name, frames)
        assert next(i for i, p in enumerate(bot.packets) if p[0] == 0x30) < frames[0][0]
        assert frames[0][1] == struct.pack('>Bff', flags, fly, walk), (bot.name, frames)

    root = tag(10, 'abilities')
    opaque = tag(10, 'other:ability', tag(3, 'unknown', struct.pack('>i', -879)) + b'\x00')
    speed = tag(5, 'flySpeed', struct.pack('>f', -.125))
    enabled = tag(1, 'flying', b'\x01')
    disabled = tag(1, 'flying', b'\x00')
    with server(out, args, 'abilities') as (admin, join):
        victim = join(VICTIM)
        first(victim, 13, .05, .1)
        api(VICTIM, 'speed')
        api(VICTIM, 'fly', flying='true/true')
        victim.close()
        assert wait_until(lambda: 'There are 1 of' in expect(admin, '/list', 'There are'), 12)
        victim = join(VICTIM)
        first(victim, 15, -.125, .25)
        api(VICTIM, mode='CREATIVE', flying='true/true', speed='-0.25/0.5/0.25')
        print('PASS live reconnect restores creative flight and signed movement speeds in the first client abilities packet')
        join(guest)
        expect(admin, f'/gamemode survival {guest}', 'Survival')
        api(guest, 'grant')
        api(guest, 'speed')
        api(guest, 'fly', flying='true/true')
        join(damaged)
        api(damaged, 'speed')
        api(damaged, 'fly')
        api(ADMIN, 'state', mode='CREATIVE')

    assert root not in raw(ADMIN), 'unchanged login added an abilities compound'
    broken_speed = tag(5, 'flySpeed', struct.pack('>I', 0x7fc12345))
    for who in (VICTIM, guest, damaged):
        current = raw(who)
        assert all(current.count(marker) == 1 for marker in (root, speed, enabled)), (who, current)
        edited = current.replace(root, root + opaque)
        if who == damaged:
            edited = edited.replace(speed, broken_speed)
        file(who).write_bytes(gzip.compress(edited))

    with server(out, args, 'abilities-restored') as (admin, join):
        first(join(VICTIM), 15, -.125, .25)
        api(VICTIM, 'land', mode='CREATIVE', flying='true/false')
        visitor = join(guest)
        first(visitor, 0, -.125, .25)
        api(guest, mode='SURVIVAL', flying='false/false', speed='-0.25/0.5/0.25')
        first(join(damaged), 13, .05, .1)
        api(damaged, 'fly', flying='true/true')
        api(damaged, 'speed')
    updated = raw(VICTIM)
    assert updated.count(disabled) == updated.count(speed) == updated.count(opaque) == 1
    untouched = raw(guest)
    assert untouched.count(opaque) == untouched.count(enabled) == untouched.count(speed) == 1
    corrupt = raw(damaged)
    assert corrupt.count(opaque) == corrupt.count(broken_speed) == 1
    print('PASS restart preserves opaque and unreadable NBT, restores authorized speeds and drops transient survival flight')


def check_flight(admin, victim):
    def read(action='state', **expected):
        reply = expect(admin, f'/deathprobe flight {VICTIM} {action}', 'DP-FLIGHT')
        data = dict(x.split('=', 1) for x in reply.split('DP-FLIGHT ', 1)[1].split() if '=' in x)
        assert data['thread'].startswith('true'), data
        for key, wanted in expected.items():
            if key == 'speed':
                actual = [float(v) for v in data[key].split('/')]
                target = [float(v) for v in wanted.split('/')]
                assert len(actual) == 3 and all(abs(a - b) < 1e-6 for a, b in zip(actual, target)), (data, target)
                continue
            assert data.get(key) == wanted, (action, key, wanted, data)
        return data

    sequence = 0
    def request(pid, data):
        nonlocal sequence
        start = len(victim.packets)
        victim.send(pid, fp.vi(data))
        # A second packet on this connection is a barrier even for denied actions
        # with no client reply. Avoid sleeping to guess when the server ran it.
        sequence += 1
        victim.player_action(1, 0, -59, 2, 1, 900 + sequence)
        assert victim.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == 900 + sequence,
                                  start=start, timeout=10), (sequence, pids_since(victim, start))
        return start

    def wire(start, *wanted):
        packets = [struct.unpack('>Bff', data) for pid, data, _ in victim.packets[start:] if pid == 0x3e]
        assert len(packets) == len(wanted), (wanted, packets)
        for (flags, fly, walk), expected in zip(packets, wanted):
            values = expected if isinstance(expected, tuple) else (expected, .05, .1)
            assert flags == values[0] and all(abs(a - b) < 1e-6 for a, b in
                                               zip((fly, walk), values[1:])), (packets, wanted)

    def mode_change(start, number, *ability):
        changes = [data for pid, data, _ in victim.packets[start:] if pid == 0x26 and data[:1] == b'\x03']
        uid = fp.offline_uuid(VICTIM)
        profiles = [data for pid, data, _ in victim.packets[start:] if pid == 0x44 and uid in data]
        assert changes == ([] if number is None else [struct.pack('>Bf', 3, number)]), (number, changes)
        assert profiles == ([] if number is None else [b'\x04\x01' + uid + fp.vi(number)]), profiles
        wire(start, *ability)

    mode(admin, 'default')
    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    expect(admin, '/gamerule naturalRegeneration false', 'is now set to: false')
    expect(admin, '/gamerule fallDamage true', 'is now set to: true')
    expect(admin, '/gamerule doImmediateRespawn false', 'is now set to: false')
    expect(admin, f'/spawnpoint {VICTIM} 0 -59 0', 'spawn point')
    read('clear', mode='SURVIVAL', op='false/false', flying='false/false', speed='0.1/0.2/0.1')
    a = len(victim.packets)
    read('invalid', rejected='5')
    request(0x04, 1)
    request(0x27, 15)
    read(mode='SURVIVAL', flying='false/false', toggles='0/0', changes='0/0')
    mode_change(a, None)
    read('op', op='true/true')
    read('deny-node', op='true/false')
    mode_change(request(0x04, 1), None)
    read('clear-node', op='true/true', changes='0/0')
    mode(admin, 'revoke-op')
    mode_change(request(0x04, 1), None)
    read(mode='SURVIVAL', op='false/false', game='SURVIVAL/CREATIVE/GAMEMODE_SWITCHER')
    mode(admin, 'default')
    mode_change(request(0x04, 1), None)
    read(changes='1/1')
    print('PASS mode switcher checks live op and explicit denials, listener revocation, unauthorized flight and invalid speeds')

    read('allow-node', op='false/true')
    mode(admin, 'deny-mode')
    a = request(0x04, 1)
    mode_change(a, None)
    assert 'DP-CANCEL-MODE' in texts_since(victim, a), texts_since(victim, a)
    read(mode='SURVIVAL', changes='2/1')
    a = len(victim.packets)
    expect(admin, '/gamemode spectator ' + VICTIM, 'Game mode change cancelled')
    read(game='SURVIVAL/SPECTATOR/COMMAND', changes='3/1', mode='SURVIVAL')
    read('creative', game='SURVIVAL/CREATIVE/PLUGIN', changes='4/1', mode='SURVIVAL')
    mode_change(a, None)
    mode(admin, 'reentrant-mode')
    a = request(0x04, 1)
    read(mode='CREATIVE', previous='SURVIVAL', changes='5/2', game='SURVIVAL/CREATIVE/GAMEMODE_SWITCHER',
         flying='true/false')
    mode_change(a, 1, 13)
    mode_change(request(0x04, 1), None)
    read(changes='5/2')
    print('PASS plugin, command and switcher causes, cancellation message, reentry, same-mode no-op and initial creative flags')

    mode(admin, 'deny-flight')
    a = request(0x27, 2)
    read(flying='true/false', toggles='1/0', latest='false/true/true')
    wire(a, 13)
    mode(admin, 'default')
    wire(request(0x27, 2), 15)
    wire(request(0x27, 2))
    read(flying='true/true', toggles='2/1')
    mode(admin, 'deny-flight')
    wire(request(0x27, 0), 15)
    read(flying='true/true', toggles='3/1', latest='true/false/true')
    mode(admin, 'default')
    mode_change(request(0x04, 3), 3, 7)
    mode_change(request(0x04, 1), 1, 15)
    mode_change(request(0x04, 2), 2, 0)
    read(mode='ADVENTURE', previous='CREATIVE', flying='false/false', changes='8/5')
    read('clear-node', op='false/false')
    mode_change(request(0x04, 1), None)
    print('PASS flight veto correction, duplicate input, spectator-to-creative preservation, adventure reset and permission removal')

    a = len(victim.packets)
    read('survival', mode='SURVIVAL', previous='ADVENTURE', game='ADVENTURE/SURVIVAL/PLUGIN')
    read('grant', flying='true/false')
    read('speed', speed='-0.25/0.5/0.25')
    mode(admin, 'revoke-flight')
    request(0x27, 2)
    read(flying='false/false', toggles='4/2')
    def custom(flags):
        return flags, -.125, .25
    mode_change(a, 0, 0, 4, (4, -.125, .1), custom(4), custom(0))
    mode(admin, 'default')
    a = len(victim.packets)
    read('grant')
    request(0x27, 15)
    read(flying='true/true', toggles='5/3')
    wire(a, custom(4), custom(6))
    a = len(victim.packets)
    read('revoke', flying='false/false')
    read('grant')
    read('fly')
    read('fly')
    read('land')
    read('fly')
    request(0x27, 2)
    read(flying='true/true', toggles='5/3')
    wire(a, custom(0), custom(4), custom(6), custom(4), custom(6))
    print('PASS transient survival flight, plugin revocation inside event, signed speed conversion and movement attribute')

    def after_reset(start):
        body = receive(victim, 0x50, start)
        _, pos = fp.read_vi(body)
        size, pos = fp.read_vi(body, pos)
        assert body[pos + size + 8] == 0, body.hex()
        wire(start, custom(6))
        read(flying='true/true', mode='SURVIVAL', speed='-0.25/0.5/0.25')
    after_reset(change_dimension(admin, victim, 'the_nether', 130))
    after_reset(change_dimension(admin, victim, 'overworld', -59))
    died = len(victim.packets)
    expect(admin, f'/kill {VICTIM}', 'Killed')
    receive(victim, 0x42, died)
    after_reset(respawn(victim))
    print('PASS dimension switches and same-world respawn preserve authorized flight, exact game mode and both signed speeds')

    def descend():
        mark = len(victim.packets)
        expect(admin, f'/tp {VICTIM} 0.5 -50 0.5', 'Teleported')
        receive(victim, 0x46, mark)
        for y in (-50, -53, -56, -59):
            victim.send(0x1d, struct.pack('>dddB', .5, y, .5, int(y == -59)))
            time.sleep(.15)
        return mark
    read('fall', fall='TRUE')
    descend()
    read(hp='20.0')
    read('land')
    read('protect', fall='FALSE')
    descend()
    read(hp='20.0')
    read('fall', fall='TRUE')
    mark = descend()
    assert wait_until(lambda: float(read()['hp']) < 20, 5), (read(), decode_set_health(victim.packets, mark))
    assert float(read()['hp']) == 14.0, read()
    print('PASS airborne movement suppresses fall accumulation, grounded mayfly respects Paper flying fall damage policy')


def player_poses(viewer, start, player_id):
    result = []
    for pid, body, _ in viewer.packets[start:]:
        if pid != 0x61:
            continue
        eid, index = fp.read_vi(body)
        if eid == player_id and body[index:index+2] == b'\x00\x00':
            assert body[index+3:index+5] == b'\x06\x14' and body[index+6:] == b'\xff', body.hex()
            result.append((body[index+2], body[index+5]))
    return result


def check_swim(admin, victim, join):
    def read(action='state', **expected):
        line = expect(admin, '/waterprobe ' + action, 'SWIM mode=')
        info = dict(pair.split('=', 1) for pair in line.split('SWIM ', 1)[1].split() if '=' in pair)
        assert info['thread'] == 'true', info
        for key, value in expected.items():
            assert info[key] == value, (action, key, value, info)
        if info['active'] == 'true':
            assert info['pose'] == 'SWIMMING', info
            assert abs(float(info['eye']) - .4) < .0001 and abs(float(info['height']) - .6) < .0001, info
        return info

    def until(predicate=None, **expected):
        seen = []
        def ready():
            data = read()
            seen.append(data)
            return all(data[key] == value for key, value in expected.items()) and (not predicate or predicate(data))
        assert wait_until(ready, 6), (expected, seen[-2:])
        return seen[-1]

    def plugin(name):
        return read('mode=' + name, mode=name)

    def cell(y, material):
        expect(admin, f'/setblock 0 {y} 0 {material}', 'Changed the block')

    def pose(bot, start, flags, value):
        def values():
            return player_poses(bot, start, victim.entity_id)
        assert wait_until(lambda: (flags, value) in values(), 6), (bot.name, values())
        assert values().count((flags, value)) == 1, values()

    def air(bot, start):
        found = []
        prefix = fp.vi(victim.entity_id) + b'\x01\x01'
        for pid, body, _ in bot.packets[start:]:
            if pid != 0x61 or not body.startswith(prefix):
                continue
            amount, off = fp.read_vi(body, len(prefix))
            assert body[off:] == b'\xff', body.hex()
            found.append(amount if amount < 2**31 else amount - 2**32)
        return found

    def pop(bot, start):
        return [packet for pid, packet, _ in bot.packets[start:] if
                pid == 0x22 and packet == struct.pack('>iB', victim.entity_id, 67)]

    expect(admin, '/gamerule doMobSpawning false', 'is now set to: false')
    expect(admin, '/gamerule naturalRegeneration false', 'is now set to: false')
    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    expect(admin, '/tp ' + ADMIN + ' 3.5 -59 0.5', 'Teleported')
    expect(admin, '/tp ' + VICTIM + ' 0.5 -59 0.5', 'Teleported')
    read('reset', active='false', pose='STANDING', air='300', max='300', water='false/false/false')

    plugin('hold-enter')
    read('start', active='false', events='1/0', allowed='0/0', transition='false/true')
    plugin('hold-exit')
    read('start', active='true', allowed='1/0')
    read('stop', active='true', allowed='1/0', transition='true/false')
    plugin('allow')
    until(active='false', allowed='1/1')
    plugin('nested')
    read('reset')
    read('start', active='true', events='1/0', allowed='1/0')
    until(active='false', allowed='1/1', events='1/1')
    print('PASS public swimming setters, cancellation in both directions, re-entry guard and primary thread')

    plugin('hold-enter')
    read('reset')
    # The upper source has a surface at 8/9. Keep the eyes just above that
    # surface inside the same cell, then lower them without changing the block.
    expect(admin, '/fill -1 -60 -1 1 -56 1 glass outline', 'Successfully filled')
    cell(-59, 'water')
    cell(-58, 'water')
    expect(admin, '/tp ' + VICTIM + ' 0.5 -58.7 0.5', 'Teleported')
    victim.send(0x29, fp.vi(victim.entity_id) + fp.vi(1) + fp.vi(0))
    prior = until(active='false', sprint='true', water='true/false/false', air='300', events='0/0')
    settled = until(lambda v: int(v['tick']) >= int(prior['tick']) + 12, active='false', air='300')
    assert settled['cell'] == settled['upper'] == 'minecraft:water[level=0]', settled
    expect(admin, '/tp ' + VICTIM + ' 0.5 -59 0.5', 'Teleported')
    until(lambda v: int(v['air']) < 300, active='false', water='true/true/false',
          transition='false/true', allowed='0/0')
    a, b = len(admin.packets), len(victim.packets)
    plugin('allow')
    until(active='true', allowed='1/0')
    pose(victim, b, 24, 3)
    pose(admin, a, 24, 3)
    viewer = join('SwimObserver')
    pose(viewer, 0, 24, 3)
    assert wait_until(lambda: any(0 < n < 300 for n in air(viewer, 0)), 6), air(viewer, 0)
    a = len(admin.packets)
    victim.send(0x2a, b'\x20')
    pose(admin, a, 26, 3)
    a = len(admin.packets)
    victim.send(0x2a, b'\0')
    pose(admin, a, 24, 3)
    cell(-58, 'air')
    prior = until(active='true', water='true/true/false')
    until(lambda v: int(v['tick']) >= int(prior['tick']) + 12, active='true',
          water='true/true/false', cell='minecraft:water[level=0]', upper='minecraft:air')
    plugin('hold-exit')
    victim.send(0x29, fp.vi(victim.entity_id) + fp.vi(2) + fp.vi(0))
    until(sprint='false', active='true', allowed='1/0', transition='true/false')
    a, b = len(admin.packets), len(victim.packets)
    plugin('allow')
    until(active='false', water='true/false/false', allowed='1/1')
    pose(victim, b, 0, 0)
    pose(admin, a, 0, 0)
    until(air='300')
    print('PASS shallow fluid height, submerged sprint, surface swimming, crouch flags and late viewer replay')

    cell(-59, 'air')
    read('max=37', max='37')
    plugin('nested')
    read('air=37', air='37')
    plugin('hold-air')
    read('air=8', air='37', last='37/8/8/true')
    plugin('edit-air')
    read('air=7', air='19', last='37/7/19/false')
    plugin('hold-air')
    read(air='19')
    a = len(victim.packets)
    plugin('allow')
    until(air='37')
    trace = air(victim, a)
    assert [23, 27, 31, 35, 37] == trace[-5:], trace
    cell(-59, 'water')
    cell(-58, 'water')
    until(lambda v: int(v['air']) < 37, water='true/true/false')
    plugin('hold-air')
    frozen = int(read()['air'])
    until(lambda v: v['last'].endswith('/true'), air=str(frozen))
    plugin('allow')
    expect(admin, f'/effect give {VICTIM} water_breathing 120 0', 'Applied effect')
    until(air='37', water='true/true/false')
    cell(-59, 'bubble_column')
    cell(-58, 'bubble_column')
    expect(admin, f'/effect clear {VICTIM}', 'Removed every effect')
    read('air=9')
    until(air='37', water='true/true/true')
    print('PASS editable and cancellable air, signed values, four-tick-unit recovery, breathing and bubbles')

    cell(-59, 'water')
    cell(-58, 'water')
    read('reset')
    a, b = len(admin.packets), len(victim.packets)
    read('air=2')
    until(drowned='1', exhausted='1', hp='18.0')
    plugin('hold-air')
    for bot, start in ((victim, b), (admin, a)):
        assert wait_until(lambda: len(pop(bot, start)) == 1, 5), (bot.name, pop(bot, start))
        trace = air(bot, start)
        assert any(trace[i:i + 21] == list(range(0, -20, -1)) + [0] for i in range(len(trace))), trace
    expect(admin, '/gamerule drowningDamage false', 'is now set to: false')
    plugin('allow')
    read('air=-19', air='-19')
    until(lambda v: int(v['exhausted']) >= 2, drowned='1', hp='18.0')
    expect(admin, '/gamerule drowningDamage true', 'is now set to: true')
    plugin('hold-damage')
    read('air=-19', air='-19')
    until(lambda v: int(v['drowned']) >= 2, hp='18.0')
    plugin('hold-air')
    print('PASS 0x61 signed air supply, 0x22 status 67, first damage at -20, game rule and damage veto')

    plugin('redirect')
    read('sprint')
    until(x='5.5', active='false', water='false/false/false')
    read('walk')
    plugin('allow')
    read('max=300')
    read('air=300')
    expect(admin, '/tp ' + VICTIM + ' 0.5 -59 0.5', 'Teleported')
    read('sprint')
    until(active='true', world='NORMAL')
    read('air=238')
    expect(admin, '/gamemode spectator ' + VICTIM, 'Spectator')
    until(active='false', air='300')
    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    read('sprint')
    until(active='true', world='NORMAL')
    change_dimension(admin, victim, 'the_end', 68)
    until(active='false', world='THE_END', air='300', water='false/false/false')
    change_dimension(admin, victim, 'overworld', -59)
    read('walk')
    read('sprint')
    until(active='true', world='NORMAL')
    cell(-58, 'air')
    point_respawn(admin, victim, 'overworld', (.5, -59, .5))
    until(active='false', sprint='false', air='300', hp='20.0')
    print('PASS teleport inside a swim callback, spectator mode, world transitions and respawn clear stale pose and air')


def check_sleep(out, args):
    def read(action='state', player=VICTIM, **expected):
        line = expect(admin, f'/deathprobe sleep {player} {action}', 'DP-SLEEP')
        data = dict(x.split('=', 1) for x in line.split('DP-SLEEP ', 1)[1].split() if '=' in x)
        assert data['thread'].startswith('true'), data
        for key, wanted in expected.items():
            assert data.get(key) == wanted, (action, key, wanted, data)
        if data['active'] == 'true':
            assert data['pose'] == 'SLEEPING' and data['bed'] == '2/-59/1', data
            assert abs(float(data['eye']) - .2) <= 1e-5 and abs(float(data['y']) + 58.3125) <= 1e-6, data
        else:
            assert data['bed'] == '-' and data['deep'] == 'false', data
        return data

    def until(timeout=6, **expected):
        seen = []
        def ready():
            data = read()
            seen.append(data)
            return all(data[k] == v for k, v in expected.items())
        assert wait_until(ready, timeout), (expected, seen[-2:])
        return seen[-1]

    def clock(ticks):
        expect(admin, f'/time set {ticks}', 'Set the time to')

    def rule(name, value):
        expect(admin, f'/gamerule {name} {value}', f'is now set to: {value}')

    def foot():
        expect(admin, '/setblock 1 -59 1 red_bed[part=foot,facing=east]', 'Changed the block')

    def at_bed():
        expect(admin, f'/tp {VICTIM} 0.5 -59 0.5', 'Teleported')

    def pose(viewer, start, active):
        entry = fp.vi(victim.entity_id) + bytes([0, 0, 0, 6, 20, 2 if active else 0, 14, 11, int(active)])
        if active:
            entry += struct.pack('>q', fp.pack_block_pos(2, -59, 1))
        entry += b'\xff'
        def frames():
            return [(pid, body) for pid, body, _ in viewer.packets[start:]
                    if pid in (0x02, 0x61) and fp.read_vi(body)[0] == victim.entity_id]
        assert wait_until(lambda: (0x61, entry) in frames(), 6), (viewer.name, entry, frames())
        assert frames().count((0x61, entry)) == 1, frames()
        if not active:
            wake = (2, fp.vi(victim.entity_id) + b'\x02')
            assert frames().count(wake) == 1 and frames().index(wake) < frames().index((0x61, entry)), frames()

    with server(out, args, 'sleep') as (admin, join):
        victim = join(VICTIM)
        expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
        rule('doMobSpawning', 'false')
        rule('doDaylightCycle', 'false')
        rule('doWeatherCycle', 'false')
        expect(admin, '/weather clear', 'clear')
        clock(6000)
        at_bed()
        foot()
        expect(admin, '/setblock 2 -59 1 red_bed[part=head,facing=east]', 'Changed the block')
        read('reset', occupied='00', active='false', rule='100', phase='6000')
        read('wake', result='awake')
        read('invalid', result='false')
        mode(admin, 'bed-freeze')
        read('time', cause='CUSTOM', original='1000', full='6000')
        expect(admin, '/time set 18000', 'Time change cancelled')
        read(cause='COMMAND', original='12000', full='6000')
        mode(admin, 'bed-clock')
        read('full', cause='CUSTOM', original='300', changed='432', full='6432')
        clock(18000)
        read(cause='COMMAND', original='11568', changed='432', full='6864')
        mode(admin, 'default')
        clock(6000)
        print('PASS custom and command time skips support cancellation, exact relative deltas and rewritten duration')

        read('reset')
        mark = use_respawn_block(victim, 1, -59, 1, 201)
        read(enter='NOT_POSSIBLE_NOW/2/light/true/DEFAULT/true', events='1/0/0/0',
             failed='NOT_POSSIBLE_NOW/2/false/false', active='false', occupied='00')
        assert wait_until(lambda: 'DP-FAILED-BED' in str(texts_since(victim, mark)), 5)
        point_report(admin, VICTIM, 'DP-POINT=2,-59,1,0,0')
        clock(18000)
        expect(admin, '/setblock 2 -58 1 stone', 'Changed the block')
        read('sleep', result='false', enter='OBSTRUCTED/2/dark/true/DEFAULT/false')
        expect(admin, '/setblock 2 -58 1 air', 'Changed the block')
        expect(admin, f'/tp {VICTIM} 9.5 -59 0.5', 'Teleported')
        read('sleep', result='false', enter='TOO_FAR_AWAY/2/dark/true/DEFAULT/false')
        read('force', result='true', occupied='11')
        read('wake', result='ok', occupied='00')
        at_bed()
        mode(admin, 'bed-veto')
        read('reset')
        read('sleep', result='false', events='1/0/0/0', occupied='00')
        mode(admin, 'bed-replace')
        read('sleep', result='false', occupied='-0')
        foot()
        print('PASS daytime spawn and failure message, range and obstruction, forced sleep, veto and replaced-foot CAS')

        mode(admin, 'default')
        read('reset')
        a, b = len(admin.packets), len(victim.packets)
        use_respawn_block(victim, 1, -59, 1, 202)
        read(active='true', occupied='11', events='1/1/0/0')
        pose(victim, b, True)
        pose(admin, a, True)
        read('force', ADMIN, result='false', occupied='11')
        watch = join('BedObserver')
        pose(watch, 0, True)
        expect(admin, '/gamemode spectator BedObserver', 'Spectator')
        victim.send(0x1d, struct.pack('>dddB', 7.5, -55, 2.5, 0))
        mode(admin, 'bed-stay')
        a, b = len(admin.packets), len(victim.packets)
        victim.send(0x29, fp.vi(victim.entity_id) + fp.vi(0) + fp.vi(0))
        until(active='true', occupied='11', events='1/1/1/0', leave='2/true/true')
        mode(admin, 'default')
        victim.send(0x29, fp.vi(victim.entity_id) + fp.vi(0) + fp.vi(0))
        until(active='false', occupied='00', events='1/1/2/0')
        pose(victim, b, False)
        pose(admin, a, False)
        print('PASS 0x61 optional bed position, two-part occupancy, late join, movement lock, veto and 0x02 wake order')

        rule('playersSleepingPercentage', 50)
        read('reset', rule='50')
        mode(admin, 'bed-shallow')
        read('sleep', result='true')
        shallow = until(11, active='true', deep='false', events='1/1/0/1')
        assert int(shallow['ticks']) < 0 and shallow['phase'] == '18000', shallow
        read('wake', result='ok')
        mode(admin, 'default')
        rule('doDaylightCycle', 'true')
        clock(18000)
        read('reset')
        mode(admin, 'bed-freeze')
        read('sleep', result='true')
        frozen = until(11, active='true', deep='true', cause='NIGHT_SKIP')
        assert int(frozen['original']) > 0 and int(frozen['phase']) >= 18000, frozen
        mode(admin, 'bed-later')
        later = until(active='false', occupied='00', cause='NIGHT_SKIP', changed='1000')
        assert 1000 <= int(later['phase']) - int(frozen['phase']) < 1200, (frozen, later)
        print('PASS 100-tick deep sleep veto, spectator exclusion, half vote and cancellable night skip with edited delta')

        mode(admin, 'default')
        rule('minecraft:players_sleeping_percentage', 100)
        clock(18000)
        read('reset')
        read('sleep', result='true')
        full = until(11, active='true', deep='true', events='1/1/0/1')
        assert full['skips'] == '0', full
        read('ignore', ADMIN, ignored='true')
        awake = until(active='false', occupied='00', cause='NIGHT_SKIP')
        assert int(awake['phase']) < 200 and int(awake['full']) >= 24000, awake
        read('include', ADMIN, ignored='false')
        print('PASS full quorum requires a real deep sleeper and the ignored peer contributes one vote')

        rule('doDaylightCycle', 'false')
        rule('playersSleepingPercentage', 101)
        clock(18000)
        read('sleep', result='true')
        expect(admin, '/setblock 1 -59 1 stone', 'Changed the block')
        until(active='false', occupied='-0')
        foot()
        read('sleep', result='true')
        at_bed()
        read(active='false', occupied='00')
        read('sleep', result='true')
        victim.close()
        assert wait_until(lambda: 'There are 2 of' in expect(admin, '/list', 'There are'), 10)
        read('state', ADMIN, occupied='00')
        print('PASS bed replacement preserves the newer block and teleport or disconnect releases both occupied states')

    with server(out, args, 'sleep-restored') as (admin, join):
        victim = join(VICTIM)
        read(active='false', occupied='00', rule='101')
        clock(18000)
        at_bed()
        read('sleep', result='true')
        read('wake', result='ok')
        expect(admin, '/summon zombie 8 -59 1', 'Summoned')
        read('sleep', result='false', enter='NOT_SAFE/2/dark/true/DEFAULT/false')
        expect(admin, '/gamemode creative ' + VICTIM, 'Creative')
        read('sleep', result='true')
        print('PASS sleeping percentage and clean bed survive restart, hostiles block survival sleep with creative bypass')


def check_landing(admin, victim):
    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    expect(admin, '/gamerule naturalRegeneration false', 'is now set to: false')
    expect(admin, '/gamerule fallDamage true', 'is now set to: true')
    expect(admin, '/setblock 0 -60 0 stone', 'Changed the block')

    def read(action='state'):
        line = expect(admin, f'/deathprobe landing {VICTIM} {action}', 'DP-LAND')
        data = dict(x.split('=', 1) for x in line.split('DP-LAND ', 1)[1].split() if '=' in x)
        assert data['thread'].startswith('true'), data
        return data

    def until(**expected):
        seen = []
        def ready():
            data = read()
            seen.append(data)
            return all(data[k] == v if isinstance(v, str) else abs(float(data[k]) - v) < 1e-5
                       for k, v in expected.items())
        assert wait_until(ready, 5), (expected, seen[-2:])
        return seen[-1]

    def move(y, ground=False):
        victim.send(0x1d, struct.pack('>dddB', .5, y, .5, int(ground)))

    def descend(damage, *, action=None, plugin='default', landing=-59, total=9,
                event=None, historical=None, glide=False, brake=None):
        mode(admin, plugin)
        read('reset')
        first = landing + total
        mark = len(victim.packets)
        expect(admin, f'/tp {VICTIM} 0.5 {first} 0.5', 'Teleported')
        receive(victim, 0x46, mark)
        move(first)
        until(y=first, ground='false', distance=0, hp=20)
        if glide:
            expect(admin, f'/deathprobe glide {VICTIM} wing', 'equipped=ELYTRA/1/0')
            victim.send(0x29, fp.vi(victim.entity_id) + fp.vi(6) + fp.vi(0))
            until(glide='true')
        drop = total - min(3, total / 2)
        move(first - drop)
        until(y=first - drop, ground='false', distance=drop, hp=20)
        # A stalled connection is not a zero-speed sample.
        if glide:
            time.sleep(.16)
            until(distance=drop, glide='true')
        if action:
            read(action)
        if brake:
            distance = drop
            previous = first - drop
            for y in brake:
                dy = y - previous
                distance = (min(1, distance) if dy > -.5 else distance) - dy
                move(y)
                until(y=y, ground='false', distance=distance, hp=20, glide='true')
                previous = y
        start = len(victim.packets)
        move(landing, True)
        original = event if event is not None else damage
        result = until(y=landing, ground='true', distance=0, hp=20 - damage,
                       event='1/fall' if original else '0/-', glide='false')
        if original:
            assert float(result['recorded']) == (total if historical is None else historical), result
            assert float(result['original']) == original, result
        if damage:
            assert wait_until(lambda: any(abs(e - (20 - damage)) < 1e-5
                                          for e in decode_set_health(victim.packets, start)), 5), result
        else:
            assert all(e >= 20 for e in decode_set_health(victim.packets, start)), result

    descend(6)
    descend(1, action='safe')
    descend(10, action='scale')
    descend(0, action='immune')
    descend(2, action='fragile', total=2)
    print('PASS live safe distance and multiplier change the next landing, including a normally harmless short fall')
    descend(0, action='zero')
    descend(8, action='raise', historical=11)
    descend(0, plugin='deny', event=6)
    descend(2, plugin='adjust', event=6)
    expect(admin, '/gamerule fallDamage false', 'is now set to: false')
    descend(0)
    expect(admin, '/gamerule fallDamage true', 'is now set to: true')
    print('PASS Bukkit get/setFallDistance, primary-thread event, cancellation, adjustment and fallDamage rule')
    descend(6, glide=True)
    descend(6, glide=True, brake=(-56.5,))
    descend(0, glide=True, brake=(-56.25, -58, -58.25))
    expect(admin, f'/deathprobe glide {VICTIM} clear', 'equipped=-')
    print('PASS gliding faster than or at -0.5 retains fall distance, braking caps it, idle network ticks do not fake a brake')
    for material, expected in [('hay_block', 1), ('honey_block', 1), ('slime_block', 0)]:
        expect(admin, f'/setblock 0 -60 0 {material}', 'Changed the block')
        descend(expected, landing=-59.0625 if material == 'honey_block' else -59)
    descend(6, action='sneak')
    expect(admin, '/setblock 0 -60 0 stone', 'Changed the block')
    expect(admin, '/setblock 0 -59 0 red_bed', 'Changed the block')
    descend(1, landing=-58.4375)
    expect(admin, '/setblock 0 -59 0 oak_slab[type=bottom]', 'Changed the block')
    descend(6, landing=-58.5)
    print('PASS hay and honey scale damage, slime responds to crouch, bed and slab heights use collision surfaces')


def check_glide(admin, victim, join):
    def read(action='state', **expected):
        line = expect(admin, f'/deathprobe glide {VICTIM} {action}', 'DP-GLIDE')
        data = dict(x.split('=', 1) for x in line.split('DP-GLIDE ', 1)[1].split() if '=' in x)
        assert data['thread'].startswith('true'), data
        for key, wanted in expected.items():
            assert data.get(key) == wanted, (action, key, wanted, data)
        if data['active'] == 'true':
            assert data['pose'] == 'FALL_FLYING' and abs(float(data['eye']) - .4) < .0001, data
        return data

    def eventually(**expected):
        seen = []
        def ready():
            data = read()
            seen.append(data)
            return all(data.get(k) == v for k, v in expected.items())
        assert wait_until(ready, 5), (expected, seen[-2:])
        return seen[-1]

    def poses(viewer, start):
        return player_poses(viewer, start, victim.entity_id)

    def changed(viewer, start, flags, pose):
        assert wait_until(lambda: poses(viewer, start), 5), (viewer.name, pids_since(viewer, start))
        assert poses(viewer, start) == [(flags, pose)], poses(viewer, start)

    def move(y, ground=False, x=.5):
        victim.send(0x1d, struct.pack('>dddB', x, y, .5, int(ground)))
        # The ACK places a barrier behind the movement on the same connection.
        mark = len(victim.packets)
        victim.player_action(1, 0, -59, 2, 1, 933)
        assert victim.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == 933,
                                  start=mark, timeout=10), pids_since(victim, mark)
        eventually(ground=str(ground).lower())

    def launch(active=False, transition=False, **expected):
        a, b = len(admin.packets), len(victim.packets)
        victim.send(0x29, fp.vi(victim.entity_id) + fp.vi(6) + fp.vi(0))
        changed(victim, b, 128 if active else 0, 1 if active else 0)
        read(active=str(active).lower(), **expected)
        if transition:
            changed(admin, a, 128, 1)
        else:
            assert not poses(admin, a), poses(admin, a)
        return a, b

    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    mode(admin, 'default')
    read('reset', active='false', pose='STANDING', toggles='0/0')
    move(-56.5)
    launch(toggles='0/0')
    read('wrong-slot')
    launch(toggles='0/0')
    read('fragile', equipped='ELYTRA/1/431')
    launch(toggles='0/0')
    read('wing', equipped='ELYTRA/1/0')
    move(-59, True)
    launch(toggles='0/0')
    move(-59)
    launch(toggles='0/0')
    expect(admin, '/setblock 1 -58 0 oak_slab[type=bottom]', 'Changed the block')
    move(-57.5, x=.9)
    launch(toggles='0/0')
    expect(admin, '/setblock 1 -58 0 air', 'Changed the block')
    expect(admin, '/setblock 1 -59 0 oak_fence', 'Changed the block')
    move(-57.5, x=1.1)
    launch(toggles='0/0')
    expect(admin, '/setblock 1 -59 0 air', 'Changed the block')
    print('PASS standing across the edge of a slab or on a 1.5-block fence denies forged flight')
    move(-56.5)
    for action in ('grant', 'fly'):
        expect(admin, f'/deathprobe flight {VICTIM} {action}', 'DP-FLIGHT')
    launch(toggles='0/0')
    expect(admin, f'/deathprobe flight {VICTIM} revoke', 'flying=false/false')
    expect(admin, f'/effect give {VICTIM} levitation 60 0', 'Applied effect')
    launch(toggles='0/0')
    expect(admin, f'/effect clear {VICTIM}', 'Removed every effect')
    expect(admin, '/setblock 0 -57 0 water', 'Changed the block')
    launch(toggles='0/0')
    expect(admin, '/setblock 0 -57 0 air', 'Changed the block')
    print('PASS grounded (including forged airborne), submerged, levitating, flying, broken and unequipped glide requests self-correct')

    mode(admin, 'deny-glide')
    launch(toggles='1/0', latest='false/true')
    mode(admin, 'replace-glide')
    launch(toggles='2/1', equipped='-')
    mode(admin, 'deny-wing-wear')
    read('wing')
    launch(True, True, toggles='3/2', latest='false/true')
    launch(True, toggles='3/2')
    a = len(admin.packets)
    victim.send(0x2a, b'\x20')
    changed(admin, a, 130, 1)
    read(active='true')
    witness = join('GlideWitness')
    changed(witness, 0, 130, 1)
    a = len(admin.packets)
    victim.send(0x2a, b'\x00')
    changed(admin, a, 128, 1)
    assert wait_until(lambda: int(read()['wear']) >= 1, 5)
    read(active='true', equipped='ELYTRA/1/0')
    print('PASS host-thread veto, equipment recheck, one effective glide transition, crouch ordering and late observer replay')

    mode(admin, 'hold-glide')
    a, b = len(admin.packets), len(victim.packets)
    move(-59, True)
    seen = eventually(active='true', latest='true/false')
    assert int(seen['toggles'].split('/')[0]) > 3 and seen['toggles'].endswith('/2'), seen
    assert not poses(admin, a) and not poses(victim, b)
    mode(admin, 'default')
    seen = eventually(active='false', latest='true/false', pose='STANDING')
    assert seen['toggles'].endswith('/3'), seen
    changed(victim, b, 0, 0)
    changed(admin, a, 0, 0)
    print('PASS cancelled landing leaves the old glide visible until allowed, then clears the owner and peers exactly once')

    move(-56.5)
    read('reset')
    read('worn', equipped='ELYTRA/1/430')
    launch(True, True)
    eventually(active='false', equipped='ELYTRA/1/431', toggles='2/2', wear='1')
    launch(toggles='2/2')
    mode(admin, 'swap-wing-wear')
    read('wing')
    launch(True, True)
    eventually(active='false', equipped='LEATHER_CHESTPLATE/1/0', toggles='4/4', wear='2')
    print('PASS 20-tick durability boundary, cancellable damage and listener slot replacement survive flight expiry')

    mode(admin, 'default')
    read('wing')
    read('reset')
    a, b = len(admin.packets), len(victim.packets)
    read('start', active='true', toggles='0/0')
    changed(admin, a, 128, 1)
    changed(victim, b, 128, 1)
    read('stop', active='false', toggles='0/0')
    read('clear')
    read('start', active='true', toggles='0/0')
    eventually(active='false', toggles='1/1')
    read('wing')
    launch(True, True)
    expect(admin, '/gamemode spectator ' + VICTIM, 'Spectator')
    eventually(active='false', toggles='3/3')
    launch(toggles='3/3')
    print('PASS Bukkit direct glide setters, authoritative equipment loss and spectator transitions share the same pose state')

    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    move(-56.5)
    read('reset')

    def equipment(start, material, patch):
        frame = fp.vi(victim.entity_id) + b'\x04\x01' + fp.vi(fp.item_id(material)) + patch
        def seen():
            return [body for pid, body, _ in admin.packets[start:] if pid == 0x64 and fp.read_vi(body)[0] == victim.entity_id]
        assert wait_until(lambda: frame in seen(), 6), (frame, seen())
        assert seen().count(frame) == 1, seen()

    a = len(admin.packets)
    read('suppressed', equipped='ELYTRA/1/3', component='false/false/true/false')
    equipment(a, 'ELYTRA', bytes([1, 1, 3, 3, 34]))
    launch(toggles='0/0')
    a = len(admin.packets)
    read('custom', equipped='LEATHER_CHESTPLATE/1/0', component='true/true/true/true')
    equipment(a, 'LEATHER_CHESTPLATE', bytes([1, 0, 34]))
    launch(True, True, toggles='1/1')
    eventually(active='true', equipped='LEATHER_CHESTPLATE/1/1', component='true/true/true/true')
    equipment(a, 'LEATHER_CHESTPLATE', bytes([2, 0, 3, 1, 34]))
    read('stop')
    read('custom')
    expect(admin, '/deathprobe glide ' + ADMIN + ' suppressed', 'component=false/false/true/false')
    print('PASS exact equipment patches disable the prototype elytra and enable durable custom armor via Paper')


def check_glide_storage(out, args):
    for who, component in [(VICTIM, 'minecraft:glider'), (ADMIN, '!minecraft:glider')]:
        path = out / 'world/playerdata' / (str(uuid.UUID(bytes=fp.offline_uuid(who))) + '.dat')
        unit = struct.pack('>BH', 10, len(component)) + component.encode() + b'\x00'
        saved = gzip.decompress(path.read_bytes())
        assert saved.count(unit) == 1, (who, component, saved[:160])
    with server(out, args, 'glide-restored') as (admin, join):
        victim = join(VICTIM)
        for who, gear, component in [(VICTIM, 'LEATHER_CHESTPLATE/1/0', 'true/true/true/true'),
                                     (ADMIN, 'ELYTRA/1/3', 'false/false/true/false')]:
            line = expect(admin, f'/deathprobe glide {who} state', 'DP-GLIDE')
            assert f'equipped={gear} component={component}' in line and 'active=false' in line, line
        victim.send(0x1d, struct.pack('>dddB', .5, -56.5, .5, 0))
        b = len(victim.packets)
        victim.send(0x29, fp.vi(victim.entity_id) + fp.vi(6) + fp.vi(0))
        assert wait_until(lambda: player_poses(victim, b, victim.entity_id), 5)
        assert player_poses(victim, b, victim.entity_id) == [(128, 1)]
        expect(admin, f'/deathprobe glide {VICTIM} state', 'active=true')
    print('PASS both Unit patches survive a full playerdata restart with a working custom glider')


def check_movement(admin, victim, join):
    def state(action='state'):
        line = expect(admin, f'/deathprobe motion {VICTIM} {action}', 'DP-MOTION')
        data = dict(x.split('=', 1) for x in line.split('DP-MOTION ', 1)[1].split() if '=' in x)
        assert data['thread'].startswith('true'), data
        return data

    def verify(keys, effective, events, trace, action='state'):
        seen = []
        def ready():
            sample = state(action)
            seen.append(sample)
            return all(sample[key] == expected for key, expected in
                       [('keys', str(keys)), ('effective', effective), ('events', events), ('trace', trace)])
        # Deliveries from the player and admin are separate socket streams. Only
        # poll reads, never repeat a command that mutates the player's pose.
        assert ready() or (action == 'state' and wait_until(ready, 4)), seen[-2:]
        data = seen[-1]
        low = effective.startswith('1')
        assert data['pose'] == ('SNEAKING' if low else 'STANDING'), data
        assert abs(float(data['eye']) - (1.27 if low else 1.62)) < 0.0001, data
        assert data['first'] == ('-1' if initial else '85'), data

    def poses(viewer, start):
        return player_poses(viewer, start, victim.entity_id)

    def changed(start, flags, viewer=admin):
        assert wait_until(lambda: poses(viewer, start), 5), (viewer.name, pids_since(viewer, start))
        assert poses(viewer, start) == [(flags, 5 if (flags & 2) else 0)], poses(viewer, start)

    def keys(bits):
        victim.send(0x2a, bytes([bits]))

    def sprint(enabled, actor=victim):
        victim.send(0x29, fp.vi(actor.entity_id) + fp.vi(1 if enabled else 2) + fp.vi(0))

    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    mode(admin, 'default')
    initial = True
    verify(0, '0/0', '0/0/0/0', '', 'clear')
    initial = False
    a, b = len(admin.packets), len(victim.packets)
    keys(85)
    verify(85, '0/0', '1/0/0/0', 'I0>85,')
    keys(85)
    keys(127)
    verify(127, '1/0', '2/1/0/1', 'I0>85,I85>127,C0>1,')
    changed(a, 2)
    assert not poses(victim, b), poses(victim, b)
    a, b = len(admin.packets), len(victim.packets)
    verify(127, '0/0', '2/1/0/1', 'I0>85,I85>127,C0>1,', 'stand')
    changed(a, 0)
    changed(b, 0, victim)
    a = len(admin.packets)
    keys(127)
    keys(95)
    verify(95, '0/0', '3/2/0/2', 'I0>85,I85>127,C0>1,I127>95,C0>0,')
    assert not poses(admin, a), poses(admin, a)
    print('PASS immutable seven-key snapshots, input-before-toggle, effective eye height and direct API self metadata')

    state('clear')
    mode(admin, 'deny-crouch')
    keys(32)
    verify(32, '0/0', '1/1/0/0', 'I95>32,C0>1,')
    keys(32)
    mode(admin, 'default')
    keys(0)
    verify(0, '0/0', '2/2/0/1', 'I95>32,C0>1,I32>0,C0>0,')
    assert not poses(admin, a), poses(admin, a)
    keys(32)
    verify(32, '1/0', '3/3/0/2', 'I95>32,C0>1,I32>0,C0>0,I0>32,C0>1,')
    changed(a, 2)
    a = len(admin.packets)
    mode(admin, 'deny-crouch')
    keys(0)
    verify(0, '1/0', '4/4/0/2', 'I95>32,C0>1,I32>0,C0>0,I0>32,C0>1,I32>0,C1>0,')
    assert not poses(admin, a), poses(admin, a)
    print('PASS cancelled crouch and release keep effective pose, update raw input and skip ignoreCancelled listeners')

    state('clear')
    mode(admin, 'default')
    sprint(True)
    verify(0, '1/1', '0/0/1/1', 'R0>1,')
    changed(a, 10)
    a = len(admin.packets)
    sprint(True)
    verify(0, '1/1', '0/0/2/2', 'R0>1,R1>1,')
    mode(admin, 'deny-run')
    sprint(False)
    verify(0, '1/1', '0/0/3/2', 'R0>1,R1>1,R1>0,')
    assert not poses(admin, a), poses(admin, a)
    mode(admin, 'default')
    sprint(False, admin)
    sprint(False)
    verify(0, '1/0', '0/0/4/3', 'R0>1,R1>1,R1>0,R1>0,')
    changed(a, 2)
    a, b = len(admin.packets), len(victim.packets)
    verify(0, '1/1', '0/0/4/3', 'R0>1,R1>1,R1>0,R1>0,', 'run')
    changed(a, 10)
    changed(b, 10, victim)
    witness = join('MotionWitness')
    changed(0, 10, witness)
    assert any(eid == victim.entity_id for eid, *_ in decode_add_entities(witness.packets, 0))
    print('PASS sprint commands enforce sender identity and cancellation, repeated values and late join carry one effective pose')

    keys(17)
    verify(17, '1/1', '1/0/4/3', 'R0>1,R1>1,R1>0,R1>0,I0>17,')
    expect(admin, f'/spawnpoint {VICTIM} 0 -59 0', 'spawn point')
    a, died = len(admin.packets), len(victim.packets)
    expect(admin, f'/kill {VICTIM}', 'Killed')
    receive(victim, 0x42, died)
    respawn(victim)
    verify(0, '0/0', '1/0/4/3', 'R0>1,R1>1,R1>0,R1>0,I0>17,')
    assert wait_until(lambda: any(eid == victim.entity_id for eid, *_ in decode_add_entities(admin.packets, a)), 7)
    assert all(flags & 10 == 0 for flags, _ in poses(admin, a)), poses(admin, a)
    print('PASS respawn clears raw keys and both effective movement bits without fabricating input events')

    state('unlisten')
    state('clear')
    a = len(admin.packets)
    keys(32)
    verify(32, '1/0', '0/0/0/0', '')
    changed(a, 2)
    a = len(admin.packets)
    sprint(True)
    verify(32, '1/1', '0/0/0/0', '')
    changed(a, 10)
    keys(0)
    sprint(False)
    verify(0, '0/0', '0/0/0/0', '')
    print('PASS unregistered listeners retain input, eye height, sprint and crouch updates on the fast path')


def check_player_views(admin, join):
    from mob_probe import parse_remove

    def track(action='state', viewer=admin):
        line = expect(admin, f'/deathprobe playertrack {VICTIM} {viewer.name} {action}', 'DP-PEER')
        data = dict(x.split('=', 1) for x in line.split('DP-PEER ', 1)[1].split() if '=' in x)
        assert int(data['id']) == actor.entity_id and data['ok'].startswith('true'), data
        return data

    def trackers(*bots):
        names = ','.join(sorted(bot.name for bot in bots))
        assert wait_until(lambda: track()['names'] == names, 8), (names, track())

    def refs(viewer, start, subject):
        eid = subject.entity_id
        uid = fp.offline_uuid(subject.name)
        results = []
        for i, (pid, body, _) in enumerate(viewer.packets[start:], start):
            if pid == 0x4b:
                if eid in parse_remove(body):
                    results.append((pid, i, body))
            elif pid in (0x43, 0x44):
                if uid in body:
                    results.append((pid, i, body))
            elif pid in (0x01, 0x02, 0x05, 0x19, 0x23, 0x33, 0x34, 0x36, 0x51, 0x61, 0x63, 0x64):
                entity, off = fp.read_vi(body)
                if eid == entity:
                    results.append((pid, i, body[off:]))
        return results

    def one(viewer, start, subject, pid, prefix=b''):
        def found():
            return [(i, data) for kind, i, data in refs(viewer, start, subject)
                    if kind == pid and data.startswith(prefix)]
        assert wait_until(found, 7), (viewer.name, subject.name, hex(pid), refs(viewer, start, subject), track())
        result = found()
        assert len(result) == 1, (viewer.name, subject.name, hex(pid), result)
        return result[0]

    def absent(viewer, start, subject):
        found = [row for row in refs(viewer, start, subject) if row[0] not in (0x44, 0x43)]
        assert not found, (viewer.name, subject.name, found)

    def spawn(viewer, start, subject, gear=None, *, profile=False, chunk=False):
        index, add = one(viewer, start, subject, 0x01)
        assert add[:16] == fp.offline_uuid(subject.name) and fp.read_vi(add, 16)[0] == 155, add
        if profile:
            assert one(viewer, start, subject, 0x44)[0] < index
        if chunk:
            assert any(p[0] == 0x2c for p in viewer.packets[start:index]), (viewer.name, start, index)
        if gear is not None:
            stamp, body = one(viewer, start, subject, 0x64)
            assert stamp > index and body == gear, (stamp, index, body, gear)
            return stamp
        return index

    def travel(bot, x, z=.5):
        before = len(bot.packets)
        expect(admin, f'/tp {bot.name} {x} -59 {z}', 'Teleported')
        receive(bot, 0x46, before)

    def stack(material, patch=b'\x00\x00'):
        return b'\x01' + fp.vi(fp.item_id(material)) + patch

    for rule, value in [('doMobSpawning', 'false'), ('keepInventory', 'true'), ('doImmediateRespawn', 'false')]:
        expect(admin, f'/gamerule {rule} {value}', 'is now set to: ' + value)
    expect(admin, '/gamemode creative', 'Creative')
    travel(admin, .5)
    expect(admin, '/clear ' + ADMIN, 'Cleared')
    before = len(admin.packets)
    actor = join(VICTIM)
    spawn(admin, before, actor, profile=True)
    spawn(actor, 0, admin, profile=True)
    expect(admin, '/gamemode creative ' + VICTIM, 'Creative')
    travel(actor, .5)
    trackers(admin)
    assert fp.read_vi(receive(admin, 0x5d, 0))[0] == 2

    # Check every 774 continuation bit, registry ID, count and patch.
    armor = (b'\x81' + stack('SHIELD') + b'\x82' + stack('LEATHER_BOOTS') +
             b'\x83' + stack('IRON_LEGGINGS') + b'\x84' + stack('GOLDEN_CHESTPLATE') +
             b'\x05' + stack('DIAMOND_HELMET'))
    sword = b'\x00' + stack('DIAMOND_SWORD', b'\x01\x00\x03')
    full = b'\x80' + sword[1:] + b'\x07' + armor
    marks = len(admin.packets), len(actor.packets)
    assert track('gear')['main'] == 'DIAMOND_SWORD/1/7'
    for bot, start in zip((admin, actor), marks):
        actual = one(bot, start, actor, 0x64)[1]
        assert actual == full, (actual, full)
    time.sleep(.22)
    assert one(admin, marks[0], actor, 0x64)[1] == full
    print('PASS Player Info precedes Add Entity and one six-slot equipment frame reaches self and observer')

    start = len(admin.packets)
    actor.send(0x34, struct.pack('>h', 1))
    assert one(admin, start, actor, 0x64)[1] == sword + b'\x08'
    assert track()['slot'] == '1'
    start = len(admin.packets)
    assert track('wear')['main'] == 'DIAMOND_SWORD/1/11'
    assert one(admin, start, actor, 0x64)[1] == sword + b'\x0b'
    start = len(admin.packets)
    track('enchant')
    enchanted = one(admin, start, actor, 0x64)[1]
    assert enchanted.startswith(b'\x00' + stack('DIAMOND_SWORD', b'\x02\x00')), enchanted
    start = len(admin.packets)
    track('stamp')
    stamped = one(admin, start, actor, 0x64)[1]
    assert stamped.startswith(b'\x00' + stack('DIAMOND_SWORD', b'\x03\x00')) and b'worn' in stamped, stamped
    full_stamped = b'\x80' + stamped[1:] + armor
    print('PASS hotbar, durability, enchantment and in-place PDC edits send exact main-hand deltas')

    # The radius-2 chunk set reaches chunk 3, but excludes chunk 4.
    for x, inside in [(64.5, 48.5), (-48.0625, -47.5)]:
        before = len(admin.packets)
        travel(actor, x)
        gone = one(admin, before, actor, 0x4b)[0] + 1
        trackers()
        actor.move(x, -59, .75)
        time.sleep(.16)
        absent(admin, gone, actor)
        before = len(admin.packets)
        travel(actor, inside)
        spawn(admin, before, actor, full_stamped)
        trackers(admin)
    # Both endpoints share the same chunk, straddling the 64-block circle.
    travel(actor, 48.5, 42.5)
    trackers(admin)
    before = len(admin.packets)
    travel(actor, 48.5, 43.5)
    gone = one(admin, before, actor, 0x4b)[0] + 1
    trackers()
    track('off-clear')
    time.sleep(.15)
    absent(admin, gone, actor)
    before = len(admin.packets)
    travel(actor, 48.5, 42.5)
    spawn(admin, before, actor, b'\x80' + stamped[1:] + armor[1 + len(stack('SHIELD')):])
    travel(actor, .5)
    trackers(admin)
    print('PASS stationary teleport, signed chunk edges and intra-chunk range exit suppress stale moves and equipment')

    before = len(admin.packets)
    track('gear')
    one(admin, before, actor, 0x64)
    before = len(admin.packets)
    track('shield')
    one(admin, before, actor, 0x61, b'\x08\x00\x03\xff')
    watch = join('GearWatch')
    gear = spawn(watch, 0, actor, full, profile=True)
    assert one(watch, 0, actor, 0x61, b'\x08\x00\x03\xff')[0] > gear
    trackers(admin, watch)
    before = len(watch.packets)
    track('release')
    one(watch, before, actor, 0x61, b'\x08\x00\x00\xff')
    print('PASS late join replays profile, player, equipment and raised offhand in order before release')

    before = len(admin.packets)
    crossing = change_dimension(admin, actor, 'the_nether', 130)
    removed = one(admin, before, actor, 0x4b)[0] + 1
    reset = next(i for i, p in enumerate(actor.packets[crossing:], crossing) if p[0] == 0x50)
    for peer in (admin, watch):
        assert one(actor, crossing, peer, 0x4b)[0] < reset
    trackers()
    late = join('GearLate')
    one(late, 0, actor, 0x44)
    time.sleep(.16)
    absent(late, 0, actor)
    arrival = change_dimension(admin, late, 'the_nether', 130)
    spawn(late, arrival, actor, full, chunk=True)
    trackers(late)
    absent(admin, removed, actor)
    before = len(admin.packets)
    change_dimension(admin, actor, 'overworld', -59)
    spawn(admin, before, actor, full)
    trackers(admin, watch)
    print('PASS world switch removes former peers before Respawn and pairs only after destination chunk delivery')

    expect(admin, f'/spawnpoint {VICTIM} 0 -59 0', 'spawn point')
    before, died = len(admin.packets), len(actor.packets)
    expect(admin, f'/kill {VICTIM}', 'Killed')
    receive(actor, 0x42, died)
    start = respawn(actor)
    reset = next(i for i, p in enumerate(actor.packets[start:], start) if p[0] == 0x50)
    assert one(actor, start, admin, 0x4b)[0] < reset < spawn(actor, start, admin)
    removed = one(admin, before, actor, 0x4b)[0]
    assert removed < spawn(admin, before, actor, full)
    trackers(admin, watch)
    print('PASS same-world Respawn rebuilds both player pairings and preserved equipment without duplication')

    before = len(watch.packets)
    assert track('hide', watch)['see'] == 'false'
    removed = one(watch, before, actor, 0x4b)[0]
    hidden = one(watch, before, actor, 0x43)[0]
    assert removed < hidden
    trackers(admin)
    assert track('hideLegacy', watch)['see'] == track('show', watch)['see'] == 'false'
    changed = len(admin.packets)
    track('off-clear')
    assert one(admin, changed, actor, 0x64)[1] == b'\x01\x00'
    changed = len(admin.packets)
    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    one(admin, changed, actor, 0x44)
    travel(actor, 1.5)
    time.sleep(.15)
    assert not refs(watch, hidden + 1, actor), refs(watch, hidden + 1, actor)
    before = len(watch.packets)
    assert track('showLegacy', watch)['see'] == 'true'
    spawn(watch, before, actor, full[:-len(armor)] + armor[1 + len(stack('SHIELD')):], profile=True)
    trackers(admin, watch)
    print('PASS plugin and legacy visibility owners independently hide tab, entity, movement and hand changes')

    before = len(watch.packets)
    track('hideEntity', watch)
    hidden = one(watch, before, actor, 0x43)[0] + 1
    trackers(admin)
    cut = len(admin.packets)
    old = actor
    actor.close()
    assert one(admin, cut, old, 0x4b)[0] < one(admin, cut, old, 0x43)[0]
    assert not refs(watch, hidden, old)
    # Tab removal precedes the registry callback and release of the login name.
    assert wait_until(lambda: 'There are 3 of' in expect(admin, '/list', 'There are'), 12)
    before = len(admin.packets)
    actor = join(VICTIM)
    assert actor.entity_id != old.entity_id
    spawn(admin, before, actor, profile=True)
    trackers(admin)
    assert track('state', watch)['see'] == 'false'
    assert not refs(watch, hidden, actor)
    before = len(watch.packets)
    track('showEntity', watch)
    spawn(watch, before, actor, profile=True)
    trackers(admin, watch)
    before = len(watch.packets)
    track('clear')
    delta = one(watch, before, actor, 0x64)[1]
    assert delta == b'\x80\x00\x82\x00\x83\x00\x84\x00\x05\x00', delta
    print('PASS disconnect removes entity before profile and hidden UUID survives reconnect with a new ID')

    masked = join('GearMasked')
    assert wait_until(lambda: track(viewer=masked)['join'] != 'pending', 10)
    status = track(viewer=masked)
    assert status['join'] in ('early', 'late') and status['see'] == 'false', status
    trackers(admin, watch)
    hidden = 0
    if status['join'] == 'late' and any(p[0] == 0x44 for p in refs(masked, 0, actor)):
        # The event ran after initial chunk delivery. A pre-existing profile
        # must be withdrawn; subsequent changes still must not leak.
        hidden = one(masked, 0, actor, 0x43)[0] + 1
    before = len(admin.packets)
    track('gear')
    one(admin, before, actor, 0x64)
    expect(admin, '/gamemode creative ' + VICTIM, 'Creative')
    one(admin, before, actor, 0x44)
    time.sleep(.12)
    assert not refs(masked, hidden, actor), (status, refs(masked, hidden, actor))
    before = len(masked.packets)
    track('show', masked)
    spawn(masked, before, actor, full, profile=True)
    trackers(admin, watch, masked)
    print('PASS PlayerJoinEvent hide applies to initial profiles or withdraws a late profile and filters gamemode updates')

    # Check effective changes across two independent, live plugin instances.
    assert track('resetEvents')['visible'] == '0/0'
    a, b = len(admin.packets), len(watch.packets)
    assert track('hideOwner', watch)['visible'] == '1/0'
    one(watch, b, actor, 0x43)
    assert track('hide', watch)['visible'] == '1/0'
    assert track('hideOwner', admin)['visible'] == '2/0'
    one(admin, a, actor, 0x43)
    trackers(masked)
    a, b = len(admin.packets), len(watch.packets)
    data = track('disableOwner', watch)
    assert data['visible'] == '2/1' and data['see'] == 'false', data
    spawn(admin, a, actor, full, profile=True)
    trackers(admin, masked)
    assert not refs(watch, b, actor), refs(watch, b, actor)
    assert track('show', watch)['visible'] == '2/2'
    spawn(watch, b, actor, full, profile=True)
    trackers(admin, watch, masked)
    print('PASS two plugins receive one event per effective change and disabling one preserves other hide owners')

    a, b = len(admin.packets), len(actor.packets)
    actor.send(0x3c, b'\x00')
    assert one(admin, a, actor, 2)[1] == b'\x00'
    assert track()['arms'] == '1/1/1/HAND/ARM_SWING/false'
    mode(admin, 'deny-swing')
    a = len(admin.packets)
    actor.send(0x3c, b'\x01')
    denied = '2/2/1/OFF_HAND/OFF_ARM_SWING/true'
    assert wait_until(lambda: track()['arms'] == denied, 7), track()
    time.sleep(.15)
    assert not [r for r in refs(admin, a, actor) + refs(actor, b, actor) if r[0] == 2]
    for operation, hand in (('swingMain', b'\x00'), ('swingOff', b'\x03')):
        a, b = len(admin.packets), len(actor.packets)
        assert track(operation)['arms'] == denied
        assert one(admin, a, actor, 2)[1] == one(actor, b, actor, 2)[1] == hand
    print('PASS shared Paper and Bukkit swing event, cancellation, ignoreCancelled and server-side self animation')

    # Hidden players still affect the world. Neither their identity nor any
    # packet referring to their unpaired entity should be sent to this viewer.
    expect(admin, '/gamerule pvp true', 'is now set to: true')
    expect(admin, '/gamerule naturalRegeneration false', 'is now set to: false')
    for peer, x in ((admin, 1.5), (actor, .5), (watch, 2.5), (masked, 3.5)):
        expect(admin, '/gamemode survival ' + peer.name, 'Survival')
        expect(admin, '/clear ' + peer.name, 'Cleared')
        travel(peer, x)
    mode(admin, 'default')
    start = len(watch.packets)
    track('hide', watch)
    hidden = one(watch, start, actor, 0x43)[0] + 1
    trackers(admin, masked)
    far = len(late.packets)
    for hand, action in ((0, b'\x00'), (1, b'\x03')):
        mark = len(admin.packets)
        actor.send(0x3c, fp.vi(hand))
        assert one(admin, mark, actor, 2)[1] == action
    target = (0, -59, 2)
    packed = struct.pack('>q', fp.pack_block_pos(*target))
    expect(admin, '/setblock 0 -59 2 stone', 'Changed the block')
    for sequence, action, stage in ((822, 0, b'\x00'), (823, 1, b'\xff')):
        mark = len(admin.packets)
        actor.player_action(action, *target, 1, sequence)
        one(admin, mark, actor, 0x05, packed + stage)
    expect(admin, '/setblock 0 -59 2 air', 'Changed the block')
    watch.send(0x19, fp.vi(actor.entity_id) + fp.vi(1) + b'\x00')
    time.sleep(.3)
    counters(admin, 'attack=0/-', 'damage=0/')
    state(admin, VICTIM, 'hp=20.0')
    assert not refs(watch, hidden, actor), refs(watch, hidden, actor)
    absent(late, far, actor)
    print('PASS hidden or cross-world players do not leak swings or mining stages and a stale attack ID cannot hit a hidden player')

    def damage_source(viewer, mark, victim, source):
        _, data = one(viewer, mark, victim, 0x19)
        _, pos = fp.read_vi(data)
        cause, pos = fp.read_vi(data, pos)
        direct, pos = fp.read_vi(data, pos)
        assert cause == direct == source + 1 and data[pos:] == b'\0', (source, cause, direct, data)

    mark = len(masked.packets)
    admin.send(0x19, fp.vi(actor.entity_id) + fp.vi(1) + b'\x00')
    damage_source(masked, mark, actor, admin.entity_id)
    one(masked, mark, actor, 0x63)
    a, b = len(watch.packets), len(masked.packets)
    actor.send(0x19, fp.vi(admin.entity_id) + fp.vi(1) + b'\x00')
    damage_source(watch, a, admin, -1)
    damage_source(masked, b, admin, actor.entity_id)
    counters(admin, 'attack=2/' + VICTIM)
    assert not refs(watch, hidden, actor), refs(watch, hidden, actor)
    absent(late, far, actor)
    print('PASS hidden targets suppress damage and knockback, visible victims report only tracked source IDs')

    for peer, x in ((admin, 20.5), (watch, 21.5), (masked, 22.5), (actor, .5)):
        travel(peer, x)
        expect(admin, '/deathprobe pickup ' + peer.name + ' false', 'DP-PICKUP=false')
    trackers(admin, masked)

    def pickup(start, viewer_start, kind):
        assert wait_until(lambda: any(k == kind for _, k, *_ in decode_add_entities(watch.packets, viewer_start)), 6), kind
        item = next(eid for eid, k, *_ in decode_add_entities(watch.packets, viewer_start) if k == kind)
        assert wait_until(lambda: (item, actor.entity_id, 1) in collects(admin, start), 9), collects(admin, start)
        assert wait_until(lambda: any(p == 0x4b and item in parse_remove(d)
                                      for p, d, _ in watch.packets[viewer_start:]), 6), (kind, item)
        assert not collects(watch, viewer_start), collects(watch, viewer_start)

    a, b = len(admin.packets), len(watch.packets)
    expect(admin, '/loot spawn 0 -59 0 minecraft:blocks/conduit', 'Dropped 1 item')
    assert wait_until(lambda: item_spawns_since(admin, a) == 1)
    expect(admin, f'/deathprobe pickup {VICTIM} true', 'DP-PICKUP=true')
    pickup(a, b, 71)
    expect(admin, '/gamerule keepInventory false', 'is now set to: false')
    travel(masked, .5)
    expect(admin, f'/xp set {masked.name} 1 levels', 'Set 1 experience levels')
    a, b = len(admin.packets), len(watch.packets)
    expect(admin, f'/kill {masked.name}', 'Killed')
    pickup(a, b, 49)
    assert not refs(watch, hidden, actor), refs(watch, hidden, actor)
    print('PASS item and XP removal reaches all local observers and Take Item Entity excludes hidden collectors')


def check_item_views(admin, viewer, join):
    from mob_probe import parse_remove

    for rule in ('doMobSpawning', 'naturalRegeneration'):
        expect(admin, f'/gamerule {rule} false', 'is now set to: false')
    for bot in (admin, viewer):
        expect(admin, '/gamemode creative ' + bot.name, 'Creative')
        expect(admin, '/clear ' + bot.name, 'Cleared')
        expect(admin, '/deathprobe pickup ' + bot.name + ' false', 'DP-PICKUP=false')
        assert fp.read_vi(receive(bot, 0x5d, 0))[0] == 2
    expect(admin, f'/tp {ADMIN} 0.5 -59 0.5', 'Teleported')
    admin.move(.5, -59, .5)

    def track(action='state'):
        body = expect(admin, f'/deathprobe trackdrop {ADMIN} {action}', 'DP-TRACK')
        data = dict(x.split('=', 1) for x in body.split('DP-TRACK ', 1)[1].split() if '=' in x)
        assert data['ok'].startswith('true'), data
        return data

    def trackers(*bots):
        names = ','.join(sorted(bot.name for bot in bots))
        assert wait_until(lambda: track()['names'] == names, 8), (names, track())

    def travel(x):
        start = len(viewer.packets)
        expect(admin, f'/tp {VICTIM} {x} -59 0.5', 'Teleported')
        body = receive(viewer, 0x5c, start)
        cx, off = fp.read_vi(body)
        assert (cx & 0xffffffff, fp.read_vi(body, off)[0]) == (math.floor(x/16) & 0xffffffff, 0)
        receive(viewer, 0x2c, start)
        return start

    def refs(bot, start, eid):
        found = []
        for index, (pid, body, _) in enumerate(bot.packets[start:], start):
            if pid in (0x01, 0x23, 0x61, 0x63, 0x7a) and fp.read_vi(body)[0] == eid:
                found.append((pid, index, body))
            elif pid == 0x4b and eid in parse_remove(body):
                found.append((pid, index, body))
        return found

    def seen(bot, start, eid, pid):
        def packets():
            return [entry for entry in refs(bot, start, eid) if entry[0] == pid]
        assert wait_until(packets, 8), (bot.name, eid, pid, refs(bot, start, eid), track())
        matches = packets()
        assert len(matches) == 1, matches
        return matches[0]

    def meta(bot, start, eid):
        packet = seen(bot, start, eid, 0x61)[2]
        _, pos = fp.read_vi(packet)
        index, pos = fp.read_vi(packet, pos)
        _, pos = fp.read_vi(packet, pos)
        amount, pos = fp.read_vi(packet, pos)
        item, pos = fp.read_vi(packet, pos)
        assert index == 8 and packet[-1] == 255, packet
        return amount, item, packet[pos:-1]

    def spawned(bot, start, state, *, after_chunk=False):
        eid = int(state['id'])
        _, at, packet = seen(bot, start, eid, 1)
        _, offset = fp.read_vi(packet)
        assert str(uuid.UUID(bytes=packet[offset:offset+16])) == state['uuid']
        assert fp.read_vi(packet, offset+16)[0] == 71
        if after_chunk:
            assert any(pid == 0x2c and struct.unpack_from('>ii', body) == (0, 0)
                       for pid, body, _ in bot.packets[start:at]), 'item arrived before its chunk'
        return meta(bot, start, eid)

    distant = travel(64.5)
    origin = len(admin.packets)
    current = track('create')
    entity = int(current['id'])
    plain = spawned(admin, origin, current)
    assert plain[0] == 1 and plain[2] == bytes(2), plain
    trackers(admin)
    mark = len(admin.packets)
    track('count')
    assert meta(admin, mark, entity) == (3, plain[1], plain[2])
    assert not refs(viewer, distant, entity), refs(viewer, distant, entity)
    print('PASS item spawn and quantity metadata remain inside the published chunk footprint')

    incoming = travel(48.5)
    assert spawned(viewer, incoming, current, after_chunk=True)[0] == 3
    trackers(admin, viewer)
    travel(32.5)
    travel(-47.5)
    hidden = seen(viewer, travel(-48.0625), entity, 0x4b)[1] + 1
    trackers(admin)
    mark = len(admin.packets)
    track('type')
    damaged = meta(admin, mark, entity)
    assert damaged[0] == 1 and damaged[1] != plain[1] and len(damaged[2]) > 2, damaged
    mark = len(admin.packets)
    track('patch')
    edited = meta(admin, mark, entity)
    assert edited[:2] == damaged[:2] and edited[2] != damaged[2], (edited, damaged)
    assert not refs(viewer, hidden, entity), refs(viewer, hidden, entity)
    again = travel(-47.5)
    assert spawned(viewer, again, current, after_chunk=True) == edited
    trackers(admin, viewer)
    print('PASS signed view edges, in-place component edits and a stable UUID with fresh metadata on re-entry')

    late = join('DropWitness')
    assert spawned(late, 0, current, after_chunk=True) == edited
    trackers(admin, viewer, late)
    before = change_dimension(admin, viewer, 'the_nether', 130)
    removed = seen(viewer, before, entity, 0x4b)[1]
    assert removed < next(i for i, p in enumerate(viewer.packets[before:], before) if p[0] == 0x50)
    trackers(admin, late)
    mark = len(admin.packets)
    track('count')
    assert meta(admin, mark, entity)[0] == 3
    assert not refs(viewer, removed + 1, entity), refs(viewer, removed + 1, entity)
    back = change_dimension(admin, viewer, 'overworld', -59)
    assert spawned(viewer, back, current, after_chunk=True)[0] == 3
    trackers(admin, viewer, late)
    print('PASS late join and dimension transfer remove old item identities before Respawn and replay after chunk data')

    expect(admin, f'/spawnpoint {VICTIM} 0 -59 0', 'spawn point')
    died = len(viewer.packets)
    expect(admin, f'/kill {VICTIM}', 'Killed')
    receive(viewer, 0x42, died)
    respawn_start = respawn(viewer)
    previous_removed = seen(viewer, respawn_start, entity, 0x4b)[1]
    new_added = seen(viewer, respawn_start, entity, 1)[1]
    assert previous_removed < new_added and meta(viewer, respawn_start, entity)[0] == 3
    trackers(admin, viewer, late)
    print('PASS same-world respawn rebuilds the item view without duplicate announcements')

    far = seen(viewer, travel(64.5), entity, 0x4b)[1] + 1
    trackers(admin, late)
    a, b = len(admin.packets), len(late.packets)
    track('pickup')
    for bot, start in ((admin, a), (late, b)):
        take = seen(bot, start, entity, 0x7a)[1]
        assert take < seen(bot, start, entity, 0x4b)[1]
        assert (entity, admin.entity_id, 3) in collects(bot, start), collects(bot, start)
    assert not refs(viewer, far, entity), refs(viewer, far, entity)
    assert track()['valid'] == 'false'
    print('PASS take animation precedes removal only for active observers, including the collector')

    expect(admin, f'/deathprobe pickup {ADMIN} false', 'DP-PICKUP=false')
    travel(-47.5)
    a, b = len(admin.packets), len(viewer.packets)
    moving = track('edge')
    entity = int(moving['id'])
    spawned(viewer, b, moving)
    spawned(admin, a, moving)
    trackers(admin, viewer, late)
    a, b = len(admin.packets), len(viewer.packets)
    track('push')
    hidden = seen(viewer, b, entity, 0x4b)[1] + 1
    trackers(admin, late)
    assert wait_until(lambda: any(p[0] == 0x23 for p in refs(admin, a, entity)), 6), refs(admin, a, entity)
    a = len(admin.packets)
    track('remove')
    seen(admin, a, entity, 0x4b)
    assert not refs(viewer, hidden, entity), refs(viewer, hidden, entity)
    print('PASS an item crossing the edge is removed for a stationary viewer and updates moving observers')


def check_mob_views(admin, viewer):
    import re
    from mob_probe import parse_add_entity, parse_damage_event, parse_entity_event, parse_remove

    expect(admin, '/gamerule doMobSpawning false', 'doMobSpawning is now set to: false')
    expect(admin, '/gamerule naturalRegeneration false', 'naturalRegeneration is now set to: false')
    for bot in (admin, viewer):
        expect(admin, '/gamemode creative ' + bot.name, 'Creative')
        assert fp.read_vi(receive(bot, 0x5d, 0))[0] == 2

    def travel(bot, x):
        start = len(bot.packets)
        expect(admin, f'/tp {bot.name} {x} -59 0.5', 'Teleported')
        body = receive(bot, 0x5c, start)
        cx, offset = fp.read_vi(body)
        assert (cx & 0xffffffff, fp.read_vi(body, offset)[0]) == (math.floor(x / 16) & 0xffffffff, 0)
        assert wait_until(lambda: 0x2c in pids_since(bot, start), 8)
        return start

    def summon(x):
        start = len(admin.packets)
        line = expect(admin, f'/summon zombie {x} -59 0.5', 'Summoned new')
        eid = int(re.search(r'network entity id (\d+)', line)[1])
        assert wait_until(lambda: spawns(admin, start, eid), 5)
        return eid, spawns(admin, start, eid)[0][1]

    def spawns(bot, start, eid):
        return [(i, parse_add_entity(body)['uuid']) for i, (pid, body, _) in enumerate(bot.packets[start:], start)
                if pid == 0x01 and fp.read_vi(body)[0] == eid]

    def removes(bot, start, eid):
        return [i for i, (pid, body, _) in enumerate(bot.packets[start:], start)
                if pid == 0x4b and eid in parse_remove(body)]

    def references(bot, start, eid):
        found = []
        for pid, body, _ in bot.packets[start:]:
            if pid in (0x01, 0x23, 0x51) and fp.read_vi(body)[0] == eid:
                found.append(pid)
            elif pid == 0x4b and eid in parse_remove(body):
                found.append(pid)
            elif pid == 0x22 and parse_entity_event(body)['id'] == eid:
                found.append(pid)
            elif pid == 0x19 and parse_damage_event(body)['direct'] == eid:
                found.append(pid)
        return found

    def entered(start, eid, identity):
        assert wait_until(lambda: spawns(viewer, start, eid), 7), (eid, references(viewer, start, eid))
        seen = spawns(viewer, start, eid)
        assert len(seen) == 1 and seen[0][1] == identity, seen
        return seen[0][0]

    def left(start, eid):
        assert wait_until(lambda: removes(viewer, start, eid), 7), (eid, references(viewer, start, eid))
        seen = removes(viewer, start, eid)
        assert len(seen) == 1, seen
        return seen[0] + 1

    distant = travel(viewer, 64.5)
    eid, identity = summon(2.5)
    mark = len(admin.packets)
    expect(admin, '/gamemode survival ' + ADMIN, 'Survival')
    assert wait_until(lambda: 0x19 in references(admin, mark, eid), 7)
    assert not references(viewer, distant, eid), references(viewer, distant, eid)
    assert not decode_sound_events(viewer.packets, distant), decode_sound_events(viewer.packets, distant)
    # Stay a real pursuit target. Cancel subsequent damage so the stationary
    # observer can sample both signed borders without the target dying.
    mode(admin, 'hunt-deny')
    print('PASS distant same-world observer receives no mob spawn, motion, damage attribution or sound')

    start = travel(viewer, 48.5)
    first = entered(start, eid, identity)
    assert any(pid == 0x2c and struct.unpack_from('>ii', body) == (0, 0)
               for pid, body, _ in viewer.packets[start:first]), 'entity preceded its owning chunk'
    travel(viewer, 32.5)
    travel(viewer, -47.5)
    removed = left(travel(viewer, -48.0625), eid)
    assert len(spawns(viewer, start, eid)) == 1 and len(removes(viewer, start, eid)) == 1
    back = travel(viewer, -47.5)
    assert not references(viewer, removed, eid) or references(viewer, removed, eid)[0] == 0x01
    entered(back, eid, identity)
    print('PASS observer crossing both signed chunk edges receives one removal and stable re-entry after chunk data')

    distant = left(travel(viewer, -48.0625), eid)
    mode(admin, 'hunt-kill')
    start = len(admin.packets)
    admin.send(0x19, fp.vi(eid) + fp.vi(1) + b'\x00')
    assert wait_until(lambda: removes(admin, start, eid), 6), references(admin, start, eid)
    assert 0x22 in references(admin, start, eid) and decode_sound_events(admin.packets, start)
    assert not references(viewer, distant, eid), references(viewer, distant, eid)
    assert not decode_sound_events(viewer.packets, distant)
    print('PASS remote viewer sees no hit or death feedback for an already hidden mob')

    # The observer remains at chunk -3. Moving the mob across x=16 must
    # reconcile visibility even though this observer sends no movement.
    travel(viewer, -47.5)
    travel(admin, 20.5)
    start = len(viewer.packets)
    eid, identity = summon(18.5)
    time.sleep(.3)
    assert not references(viewer, start, eid), references(viewer, start, eid)
    travel(admin, 12.5)
    first = entered(start, eid, identity)
    assert references(viewer, start, eid)[0] == 0x01
    travel(admin, 20.5)
    hidden = left(first, eid)
    time.sleep(.35)
    assert not references(viewer, hidden, eid)
    travel(admin, 12.5)
    entered(hidden, eid, identity)
    assert len(spawns(viewer, start, eid)) == 2 and len(removes(viewer, start, eid)) == 1
    assert len(spawns(admin, 0, eid)) == 1 and not removes(admin, 0, eid)
    print('PASS moving mob enters, leaves and re-enters a stationary view without duplicate announcements')


def check_mob_death(out, args):
    import re
    from mob_probe import parse_add_entity, parse_remove, parse_entity_event
    path = out / 'world/experience-orbs.dat'
    killer = uuid.UUID(bytes=fp.offline_uuid(ADMIN))

    def report():
        body = expect(admin, '/deathprobe rewards', 'DP-REWARDS')
        result = dict(x.split('=', 1) for x in body.split('DP-REWARDS ', 1)[1].split() if '=' in x)
        assert result['thread'].startswith('true'), result
        return result

    def configure():
        for rule, value in [('doMobLoot', 'true'), ('doMobSpawning', 'false'), ('naturalRegeneration', 'false')]:
            expect(admin, f'/gamerule {rule} {value}', f'is now set to: {value}')
        expect(admin, '/gamemode survival ' + ADMIN, 'Survival')
        expect(admin, '/clear ' + ADMIN, 'Cleared')
        expect(admin, '/tp ' + ADMIN + ' 0.5 -59 0.5', 'Teleported')
        admin.move(.5, -59, .5)

    def summon(kind):
        start = len(admin.packets)
        line = expect(admin, f'/summon {kind} 2.5 -59 0.5', 'Summoned new')
        eid = int(re.search(r'network entity id (\d+)', line)[1])
        packet = admin.wait_packet(lambda p: p[0] == 0x01 and fp.read_vi(p[1])[0] == eid,
                                   start=start, timeout=6)
        assert packet, (eid, pids_since(admin, start))
        return eid, uuid.UUID(hex=parse_add_entity(packet[1])['uuid']), kind

    def lethal(target, action):
        eid, network_id, kind = target
        mode(admin, 'reward-' + action)
        start = len(admin.packets)
        admin.send(0x19, fp.vi(eid) + fp.vi(1) + b'\x00')
        status = 2 if action == 'revive' else 3
        packet = admin.wait_packet(lambda p: p[0] == 0x22 and parse_entity_event(p[1])['id'] == eid,
                                   start=start, timeout=5)
        assert packet and parse_entity_event(packet[1])['event'] == status, (packet, report())
        if status == 3:
            assert wait_until(lambda: any(pid == 0x4b and eid in parse_remove(body)
                                          for pid, body, _ in admin.packets[start:]), 5), report()
        result = report()
        assert result['count'] == '1', result
        info = result['info'].split('/')
        assert info[0] == 'true' and info[3:] == ['entity.' + kind + '.death',
               'HOSTILE' if kind == 'zombie' else 'NEUTRAL', str(network_id), 'NORMAL'], result
        if action == 'no':
            assert info[1:3] == ['0', '0'], result
        elif kind == 'zombie':
            assert info[1] == '5', result
        else:
            assert 1 <= int(info[1]) <= 3 and int(info[2]) >= 1, result
        return start

    with server(out, args, 'mob-death') as (admin, _):
        configure()
        initial = int(report()['xp'])
        zombie = summon('zombie')
        start = lethal(zombie, 'revive')
        time.sleep(.75)
        hp = expect(admin, '/deathprobe hunt', 'DP-HUNT')
        assert 'hp=20.0/4.5/20.0' in hp and 'alive=true/true' in hp, hp
        assert not item_spawns_since(admin, start) and not orb_values(admin, start)
        assert not any(pid == 0x4B and zombie[0] in parse_remove(body) for pid, body, _ in admin.packets[start:])
        print('PASS synchronous EntityDeathEvent source, cancellation, custom revival and no premature rewards')
        start = lethal(zombie, 'hold')
        assert wait_until(lambda: item_spawns_since(admin, start) == 2 and orb_values(admin, start), 5), (
            report(), decode_add_entities(admin.packets, start))
        assert [value for _, value in orb_values(admin, start)] == [17]
        # 774 uses registry ID + 1. The melee hit and a zombie hurt sound remain audible.
        sounds = decode_sound_events(admin.packets, start)
        assert not any(holder == 1801 for holder, *_ in sounds), sounds
        # A mob can walk between the two hits. Move to the actual reward location.
        x, _, z = next(row[2:] for row in decode_add_entities(admin.packets, start) if row[1] == 49)
        expect(admin, f'/tp {ADMIN} {x} -59 {z}', 'Teleported')
        admin.move(x, -59, z)
        origin = f'ENTITY_DEATH/{zombie[1]}/{killer}/true/17'
        assert wait_until(lambda: report()['origin'] == origin, 6), report()
        assert wait_until(lambda: report()['items'] == '3/1', 6), report()
        result = report()
        assert result['xp'] == str(initial) and result['pickups'].endswith('/0'), result
        assert item_spawns_since(admin, start) == 2
        expect(admin, '/gamemode spectator', 'Spectator')
        print('PASS mutable drops retain stack counts, wear and enchantments, muted sound and deferred XP')
    rows = saved_orbs(path.read_bytes())
    assert len(rows) == 1 and rows[0][1:3] == (17, 1) and rows[0][4:6] == (zombie[1].bytes, killer.bytes), rows
    assert rows[0][-1] == 1
    # Retain the genuine mob row, and add a dormant tagged reward in the End.
    # A single restart checks the enum mapping and the world seen during pickup.
    data = bytearray(path.read_bytes()[:-4])
    struct.pack_into('>I', data, 8, 2)
    data.extend(struct.pack('>iiii16s16s6dB', 2, 3, 1, 0, killer.bytes, killer.bytes,
                            .5, 68., .5, 0, 0, 0, 2))
    path.write_bytes(data + struct.pack('>I', zlib.crc32(data)))
    with server(out, args, 'mob-reward-restore') as (admin, _):
        expect(admin, '/gamemode survival', 'Survival')
        expect(admin, f'/tp {ADMIN} {x} -59 {z}', 'Teleported')
        assert wait_until(lambda: report()['xp'] == str(initial + 17), 6), report()
        result = report()
        assert result['pickups'] == '1/1' and result['origin'] == origin, result
        print('PASS reloaded entity-death orb restores source, killer and reason and grants XP once')
        configure()
        expect(admin, '/gamerule doMobLoot false', 'is now set to: false')
        start = lethal(summon('pig'), 'no')
        assert not item_spawns_since(admin, start) and not orb_values(admin, start)
        expect(admin, '/gamerule doMobLoot true', 'is now set to: true')
        start = lethal(summon('pig'), 'volume')
        sounds = decode_sound_events(admin.packets, start)
        assert any(holder == 1216 and src == 6 and abs(volume - .35) < 1e-5 and pitch == 1.25
                   for holder, src, *_, volume, pitch in sounds), sounds
        assert not item_spawns_since(admin, start) and not orb_values(admin, start)
        print('PASS doMobLoot blocks default rewards, restored pork drops and custom death sound volume and pitch')
        mode(admin, 'plain')
        change_dimension(admin, admin, 'the_end', 68)
        origin = f'GRINDSTONE/{killer}/{killer}/true/3'
        assert wait_until(lambda: report()['origin'] == origin, 6), report()
        change_dimension(admin, admin, 'overworld', -59)
        print('PASS reloaded grindstone reward keeps a distinct XP spawn reason')
    assert not saved_orbs(path.read_bytes())

    # At capacity, a player kill remains possible. Award the plugin-adjusted XP
    # directly without an imaginary pickup or evicting a saved dormant orb.
    data = bytearray(b'ASTXP\x00\x00\x03' + struct.pack('>I', 4096))
    data.extend(struct.pack('>iiii16s16s6dB', 2, 1, 1, 0, zombie[1].bytes, bytes(16),
                            100000., 220., .5, 0, 0, 0, 0) * 4096)
    path.write_bytes(data + struct.pack('>I', zlib.crc32(data)))
    with server(out, args, 'mob-reward-full') as (admin, _):
        configure()
        before = int(report()['xp'])
        start = lethal(summon('pig'), 'full')
        result = report()
        assert int(result['xp']) == before + 19 and result['direct'] == '17', result
        assert result['pickups'] == '0/0' and not orb_values(admin, start), result
    assert len(saved_orbs(path.read_bytes())) == 4096
    print('PASS full XP pool keeps dormant orbs and credits the killer via one mutable XP event')


def check_hunt(admin):
    import re
    from mob_probe import parse_add_entity, parse_remove, parse_entity_event, parse_sync_position

    for rule in ('doMobSpawning', 'naturalRegeneration', 'pvp'):
        expect(admin, f'/gamerule {rule} false', f'{rule} is now set to: false')
    expect(admin, '/gamemode survival ' + ADMIN, 'Survival')
    expect(admin, '/clear ' + ADMIN, 'Cleared')
    expect(admin, '/tp ' + ADMIN + ' 0.5 -59 0.5', 'Teleported')
    admin.move(0.5, -59, 0.5)
    mode(admin, 'hunt-deny')

    def wall(x, block):
        # Keep this knockback corridor on X. The route planner can otherwise
        # follow the end of a short wall and approach along Z after it opens.
        expect(admin, f'/fill {x} -59 -20 {x} -55 20 {block}', 'Successfully filled')

    def report():
        body = expect(admin, '/deathprobe hunt', 'DP-HUNT')
        reply = dict(x.split('=', 1) for x in body.split('DP-HUNT ', 1)[1].split() if '=' in x)
        assert reply['thread'].startswith('true'), reply
        return reply

    def prepare(action, weapon):
        mode(admin, 'hunt-' + action)
        expect(admin, f'/deathprobe gear {ADMIN} {weapon} none 0', 'DP-GEAR=')
        assert wait_until(lambda: report()['reset'].endswith('/1.0'), 5), report()

    def summon(kind):
        start = len(admin.packets)
        line = expect(admin, f'/summon {kind} 2.5 -59 0.5', 'Summoned new')
        eid = int(re.search(r'network entity id (\d+)', line)[1])

        def seen():
            return [parse_add_entity(body) for pid, body, _ in admin.packets[start:]
                    if pid == 0x01 and fp.read_vi(body)[0] == eid]

        assert wait_until(seen, 5)
        entity = seen()[0]
        return eid, f"{eid}/{uuid.UUID(hex=entity['uuid'])}/{kind.upper()}"

    def statuses(eid, start):
        return [packet['event'] for pid, body, _ in admin.packets[start:]
                if pid == 0x22 and (packet := parse_entity_event(body))['id'] == eid]

    def swing(target, status=0, twice=False):
        eid, expected = target
        start = len(admin.packets)
        for _ in range(2 if twice else 1):
            admin.send(0x19, fp.vi(eid) + fp.vi(1) + b'\x00')
        assert wait_until(lambda: report()['count'] != '0', 5), report()
        if status:
            assert wait_until(lambda: status in statuses(eid, start), 5), report()
        else:
            time.sleep(.15)
        result = report()
        assert result['count'] == '1' and result['mob'] == expected and result['source'] == 'true', result
        assert result['crit'] == 'false', result
        assert statuses(eid, start) == ([status] if status else []), (statuses(eid, start), result)
        if status == 3:
            assert wait_until(lambda: any(pid == 0x4b and eid in parse_remove(body)
                                          for pid, body, _ in admin.packets[start:]), 5), result
        return result

    def numbers(field, expected):
        values = [float(v) for v in field.split('/')]
        assert len(values) == len(expected) and all(abs(a - b) < .0001 for a, b in zip(values, expected)), (
            values, expected)

    wall(1, 'stone')
    wall(4, 'stone')
    wall(-4, 'stone')
    prepare('deny', 'smite')
    zombie = summon('zombie')
    admin.send(0x19, fp.vi(zombie[0]) + fp.vi(1) + b'\x00')
    time.sleep(.5)
    assert report()['count'] == '0', report()
    wall(1, 'air')
    # Diamond sword = 1 + 6 base. Smite III adds 7.5 before zombie armor.
    for action in ('deny', 'zero'):
        prepare(action, 'smite')
        hit = swing(zombie)
        numbers(hit['hit'], [14.5, 14.5, -.232, 14.268] if action == 'deny' else [14.5, 0, 0, 0])
        numbers(hit['hp'], [20, 20, 20])
        assert hit['reset'] == '0/-1.0/1.0' and hit['wear'] == '0/0', hit
        assert hit['hand'] == 'DIAMOND_SWORD/1/0', hit
    print('PASS opaque wall rejects before dispatch, zero and cancelled mob hits cost no cooldown, health or wear')

    # Compare a complete 20-tick window, not a wall-clock interval that can
    # include fewer ticks under disk pressure. Allow the chase to settle first.
    start = len(admin.packets)

    def server_times():
        return [(i, struct.unpack_from('>q', body)[0]) for i, (pid, body, _) in
                enumerate(admin.packets[start:], start) if pid == 0x6f]

    assert wait_until(lambda: len(server_times()) >= 3, 12), server_times()
    (begin, t0), (end, t1) = server_times()[-2:]
    movement = [(pid, len(body)) for pid, body, _ in admin.packets[begin:end]
                if pid in (0x23, 0x51) and fp.read_vi(body)[0] == zombie[0]]
    print('Stationary engagement', t1 - t0, 'ticks', len(movement), 'updates',
          sum(n for _, n in movement), 'payload bytes')
    assert t1 - t0 >= 20 and not movement, (t1 - t0, movement,
        [parse_sync_position(body) for pid, body, _ in admin.packets[:end]
         if pid == 0x23 and fp.read_vi(body)[0] == zombie[0]][-25:])
    prepare('edit', 'smite')
    hit = swing(zombie, 2, twice=True)
    numbers(hit['hit'], [14.5, 4, -.064, 3.936])
    numbers(hit['hp'], [20, 16.064, 20])
    assert hit['reset'] == '1/1.0/1.0' and hit['wear'] == '1/1', hit
    assert hit['hand'] == 'DIAMOND_SWORD/1/3' and hit['alive'] == 'true/true', hit
    print('PASS Smite, innate zombie armor, mutable damage, single wear and cancellable cooldown on a real mob')
    time.sleep(.7)

    prepare('push', 'push')
    start = len(admin.packets)
    hit = swing(zombie, 2)
    numbers(hit['hp'], [16.064, 12.128, 20])

    def stream():
        return [pos for pid, body, _ in admin.packets[start:] if pid == 0x23
                and (pos := parse_sync_position(body))['id'] == zombie[0]]

    assert wait_until(lambda: any(abs(pos['x'] - .5) >= 2.7 and pos['y'] > -59 for pos in stream()), 4), stream()[:12]
    assert wait_until(lambda: stream()[-1]['y'] == -59, 5), stream()[-8:]
    assert all(-3 <= pos['x'] < 4 and pos['y'] >= -59 for pos in stream()), stream()[:15]
    velocities = [struct.unpack_from('>ddd', body, off + 24) for pid, body, _ in admin.packets[start:]
                  if pid == 0x23 for eid, off in [fp.read_vi(body)] if eid == zombie[0]]
    assert any(abs(vx) > .5 and vy > .3 and abs(vz) < .001 for vx, vy, vz in velocities), velocities[:6]
    print('PASS stationary target emits no position or head updates, knockback carries actual wire velocity')
    prepare('kill', 'break')
    hit = swing(zombie, 3)
    numbers(hit['hp'], [12.128, 0, 20])
    assert hit['broken'] == '1/DIAMOND_SWORD' and hit['hand'] == '-' and hit['alive'] == 'false/false', hit
    print('PASS knockback, vertical motion, wall collision, lethal hit, item break and stale entity handle')

    for kind, tool, base in [('pig', 'smite', 7), ('spider', 'bane', 14.5), ('cod', 'impale', 14.5)]:
        prepare('kill', tool)
        hit = swing(summon(kind), 3)
        numbers(hit['hit'], [base, 100, 0, 100])
        assert hit['wear'] == '1/1' and hit['hand'] == 'DIAMOND_SWORD/1/1', hit
    print('PASS creature tags distinguish arthropod, aquatic and unaffected passive targets while PvP is disabled')


def check_defense(admin, victim):
    import re
    from mob_probe import parse_add_entity, parse_damage_event, parse_remove, parse_sync_position

    for rule, value in (('doMobSpawning', 'false'), ('naturalRegeneration', 'false'),
                        ('doImmediateRespawn', 'false'), ('fireDamage', 'true'), ('fallDamage', 'true')):
        expect(admin, f'/gamerule {rule} {value}', f'{rule} is now set to: {value}')
    for bot, x in ((admin, 26.5), (victim, 1.5)):
        expect(admin, '/gamemode survival ' + bot.name, 'Survival')
        expect(admin, '/tp ' + bot.name + f' {x} -59 0.5', 'Teleported')
        bot.move(x, -59, .5)

    def report():
        reply = expect(admin, '/deathprobe defense ' + VICTIM, 'DP-DEFENSE')
        fields = dict(x.split('=', 1) for x in reply.split('DP-DEFENSE ', 1)[1].split() if '=' in x)
        assert fields['thread'].startswith('true'), fields
        return fields

    def gear(arm='none', absorption=0, action='defense'):
        mode(admin, action)
        expect(admin, f'/deathprobe gear {VICTIM} sword {arm} {absorption}', 'DP-GEAR=')

    def hit(type_id, damage=8):
        expect(admin, f'/damage {VICTIM} {damage} minecraft:{type_id}', 'Damaged ' + VICTIM)
        result = report()
        assert result['event'] == '1/' + type_id and result['cause'] == 'true', result
        return result

    def numbers(result, expected, wear):
        observed = [float(value) for value in (result['hit'] + '/' + result['hp']).split('/')]
        assert len(observed) == len(expected)
        assert all(math.isclose(x, y, abs_tol=.0001) for x, y in zip(observed, expected)), (result, expected)
        assert result['wear'] == wear, result

    def hearts(start):
        values = []
        for pid, body, _ in victim.packets[start:]:
            if pid != 0x61:
                continue
            player, off = fp.read_vi(body)
            if player == victim.entity_id and body[off:off + 2] == b'\x11\x03':
                assert len(body) == off + 7 and body[-1] == 255, body
                values.append(struct.unpack_from('>f', body, off + 2)[0])
        return values

    gear()
    mark = len(victim.packets)
    expect(admin, f'/effect give {VICTIM} absorption 60 1', 'Applied effect')
    assert wait_until(lambda: 8.0 in hearts(mark)), (hearts(mark), report())
    numbers(hit('generic', 3), [3, 3, 0, 0, 0, -3, 0, 20, 5], '0/0')
    assert wait_until(lambda: 5.0 in hearts(mark)), hearts(mark)
    expect(admin, f'/effect clear {VICTIM}', 'Removed every effect')
    assert wait_until(lambda: hearts(mark)[-1:] == [0.0]), hearts(mark)
    gear(absorption=2)
    mark = len(victim.packets)
    expect(admin, f'/effect give {VICTIM} absorption 2 0', 'Applied effect')
    assert wait_until(lambda: 4.0 in hearts(mark)), hearts(mark)
    numbers(hit('generic', 1), [1, 1, 0, 0, 0, -1, 0, 20, 3], '0/0')
    assert wait_until(lambda: hearts(mark)[-1:] == [2.0], 6), (hearts(mark), report())
    assert report()['hp'] == '20.0/2.0'
    print('PASS real 0x61 absorption hearts, partial consumption, clear and timed expiry preserve manual hearts')

    gear('diamond')
    mark = len(victim.packets)
    numbers(hit('mob_attack'), [8, 8, -5.76, 0, 0, 0, 2.24, 17.76, 0], '4/8')
    assert wait_until(lambda: 0x12 in pids_since(victim, mark))
    gear('feather')
    numbers(hit('fall'), [8, 8, 0, 0, -3.84, 0, 4.16, 15.84, 0], '0/0')
    for armor, cause in (('blast', 'explosion'), ('fire', 'lava'), ('arrow', 'arrow')):
        gear(armor)
        numbers(hit(cause), [8, 8, -5.76, 0, -.7168, 0, 1.5232, 18.4768, 0], '4/8')
    gear('netherite')
    numbers(hit('lava'), [8, 8, -5.888, 0, 0, 0, 2.112, 17.888, 0], '0/0')
    gear('protect')
    expect(admin, f'/effect give {VICTIM} resistance 60 0', 'Applied effect')
    numbers(hit('magic'), [8, 8, 0, -1.6, -4.096, 0, 2.304, 17.696, 0], '0/0')
    expect(admin, f'/effect clear {VICTIM}', 'Removed every effect')
    print('PASS /damage shares armor, feather, explosion, fire and projectile protection, resistance and bypass tags')

    gear('feather', action='hazard-deny')
    expect(admin, f'/deathprobe injure {VICTIM} source', 'DP-INJURE=20.0')
    assert report()['cause'] == 'false'
    mode(admin, 'hazard-edit')
    expect(admin, f'/deathprobe injure {VICTIM} source', 'DP-INJURE=')
    numbers(report(), [1, 8, 0, 0, -3.84, 0, 4.16, 15.84, 0], '0/0')
    gear('fire', action='hazard-deny')
    expect(admin, '/setblock 1 -59 0 lava', 'Changed the block')
    assert wait_until(lambda: report()['event'].endswith('/lava'), 6), report()
    current = report()
    assert current['hp'] == '20.0/0.0' and current['wear'] == '0/0' and current['cause'] == 'false', current
    mode(admin, 'hazard-edit')
    assert wait_until(lambda: report()['event'].endswith('/lava'), 6), report()
    expect(admin, '/setblock 1 -59 0 air', 'Changed the block')
    numbers(report(), [4, 8, -5.76, 0, -.7168, 0, 1.5232, 18.4768, 0], '4/8')
    print('PASS actual environmental and Bukkit damage cancellation, edited base, protection and delayed wear')

    gear('diamond', action='mob-deny')
    start = len(victim.packets)
    line = expect(admin, '/summon zombie 2.5 -59 0.5', 'Summoned new')
    actor = int(re.search(r'network entity id (\d+)', line)[1])

    def mob_hits():
        return [event for pid, body, _ in victim.packets[start:] if pid == 0x19
                and (event := parse_damage_event(body))['direct'] == actor]

    assert wait_until(lambda: report()['event'].endswith('/mob_attack'), 6), report()
    spawned = next(parse_add_entity(body) for pid, body, _ in victim.packets[start:]
                   if pid == 0x01 and fp.read_vi(body)[0] == actor)
    expected_actor = f"{actor}/{uuid.UUID(hex=spawned['uuid'])}/ZOMBIE/20.0/20.0"
    current = report()
    assert current['mob'] == expected_actor and current['retained'] == 'true/20.0', current
    assert current['wear'] == '0/0' and current['hp'] == '20.0/0.0' and not mob_hits(), current
    mode(admin, 'mob-edit')
    assert wait_until(mob_hits, 6), report()
    expect(admin, '/gamemode creative ' + VICTIM, 'Creative')
    current = report()
    assert current['mob'] == expected_actor and current['cause'] == 'true', current
    numbers(current, [3, 8, -5.76, 0, 0, 0, 2.24, 17.76, 0], '4/8')
    assert len(mob_hits()) == 1 and mob_hits()[0]['damage_type'] == 28
    print('PASS cancellable mob attack uses exact network ID, UUID, type, source and listener-adjusted damage')

    expect(admin, '/gamemode creative ' + ADMIN, 'Creative')
    expect(admin, '/tp ' + ADMIN + ' 0.5 -59 0.5', 'Teleported')
    # Neither creative player is a chase target. Follow the actual zombie
    # between sword strikes, including displacement caused by earlier hits.
    removed = False
    for _ in range(6):
        latest = next((parse_sync_position(body) for pid, body, _ in reversed(victim.packets[start:])
                       if pid == 0x23 and fp.read_vi(body)[0] == actor), spawned)
        x, z = latest['x'] - 1.0, latest['z']
        expect(admin, f'/tp {ADMIN} {x:.5f} -59 {z:.5f}', 'Teleported')
        assert wait_until(lambda: math.hypot(admin.pos[0] - x, admin.pos[2] - z) < .01, 4), admin.pos
        admin.send(0x19, fp.vi(actor) + fp.vi(1) + b'\x00')
        if wait_until(lambda: any(pid == 0x4B and actor in parse_remove(body)
                                  for pid, body, _ in victim.packets[start:]), .66):
            removed = True
            break
    assert removed, report()
    expect(admin, '/summon cow 5.5 -59 0.5', 'Summoned new')
    assert report()['retained'] == 'false/0.0', report()
    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    gear('protect', 40, 'plain')
    start = len(victim.packets)
    expect(admin, '/kill ' + VICTIM, 'Killed')
    receive(victim, 0x42, start)
    respawn(victim)
    assert report()['hp'] == '20.0/0.0', report()
    print('PASS stale mob reference does not sample a reused slot, /kill bypasses and respawn clears absorption')


def check_hands(admin, victim):
    for rule in ('doMobSpawning', 'naturalRegeneration'):
        expect(admin, f'/gamerule {rule} false', 'is now set to: false')
    for bot, x in ((admin, -5.5), (victim, .5)):
        expect(admin, '/gamemode survival ' + bot.name, 'Survival')
        expect(admin, '/clear ' + bot.name, 'Cleared')
        expect(admin, f'/tp {bot.name} {x} -59 0.5 0 0', 'Teleported')
        bot.move(x, -59, .5)
        expect(admin, '/deathprobe pickup ' + bot.name + ' false', 'DP-PICKUP=false')
    expect(admin, f'/deathprobe food {VICTIM} 20 8 0 0 10 80 80', 'DP-FOOD')
    seq = 0

    def details(action=''):
        body = expect(admin, f'/deathprobe hands {VICTIM}' + (' ' + action if action else ''), 'DP-HANDS')
        result = dict(x.split('=', 1) for x in body.split('DP-HANDS ', 1)[1].split() if '=' in x)
        assert result['thread'].startswith('true'), result
        return result

    def events(counts):
        current = {}
        def ready():
            current.update(details())
            return current['events'] == counts
        assert wait_until(ready, 5), (counts, current)
        return current

    def slot_change(index, case, expected):
        mode(admin, 'hand-' + case)
        mark = len(victim.packets)
        victim.send(0x34, struct.pack('>h', index))
        if index != expected:
            held = receive(victim, 0x67, mark)
            assert fp.read_vi(held)[0] == expected, held
            receive(victim, 0x12, mark)
        data = events('1/0/0/0')
        assert int(data['selected']) == expected, data
        return data

    def action(ordinal, case, accepted, clicks='0'):
        nonlocal seq
        mode(admin, 'hand-' + case)
        victim_mark = len(victim.packets)
        mark = len(admin.packets)
        seq += 1
        victim.send(0x28, fp.vi(ordinal) + struct.pack('>qB', 0, 0) + fp.vi(seq))
        data = events(f'0/{int(ordinal == 6)}/{int(ordinal != 6)}/{clicks}')
        if accepted:
            for slot in ((0, 40) if ordinal == 6 else (0,)):
                assert victim.wait_packet(lambda p: p[0] == 0x6A and fp.read_vi(p[1])[0] == slot,
                                          start=victim_mark, timeout=4), (slot, data, pids_since(victim, victim_mark))
        else:
            receive(victim, 0x12, victim_mark)
        if accepted and ordinal != 6:
            assert data['published'] != '-', data
            entity = int(data['published'].rsplit('/', 1)[1])
            assert wait_until(lambda: any(e[0] == entity and e[1] == 71 for e in
                                          decode_add_entities(admin.packets, mark)), 5), (data, decode_add_entities(admin.packets, mark))
        else:
            assert data['published'] == '-' and not item_spawns_since(admin, mark), data
        return data

    def use(hand, case, expected):
        nonlocal seq
        mode(admin, 'hand-' + case)
        seq += 1
        mark = len(victim.packets)
        victim.send(0x40, fp.vi(hand) + fp.vi(seq) + struct.pack('>ff', 0, 0))
        assert victim.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq, start=mark, timeout=6)
        data = events('0/0/0/1')
        assert (data['active'] == 'true') == expected, data
        return data

    assert details('seed')['selected'] == '0'
    assert slot_change(1, 'veto', 0)['info'] == '0/1/0'
    assert slot_change(1, 'stale', 3)['info'] == '0/1/0'
    assert slot_change(0, 'plain', 0)['info'] == '3/0/3'
    for bad in (0, 10, 11, -1):
        victim.send(0x34, struct.pack('>h', bad))
    time.sleep(.15)
    current = details()
    assert current['events'] == '1/0/0/0' and current['main'] == 'APPLE/5/0', current
    print('PASS held selection cancellation and slot override repair, duplicate and invalid slot rejection')

    for case in ('veto', 'item-deny'):
        data = use(0, case, False)
        assert data['click'] == 'HAND/APPLE/5/0/DENY/DEFAULT/true/SELF/false', data
    assert use(0, 'stale', False)['main'] == 'COAL/3/0'
    details('seed')
    assert use(0, 'click', True)['main'] == 'APPLE/5/0'
    assert slot_change(1, 'plain', 1)['active'] == 'false'
    slot_change(0, 'plain', 0)
    data = use(1, 'plain', True)
    assert data['click'].startswith('OFF_HAND/SHIELD/1/0/'), data
    assert slot_change(1, 'plain', 1)['active'] == 'true'
    details('stop')
    slot_change(0, 'plain', 0)
    data = details('start')
    assert data['events'] == '1/0/0/0' and data['active'] == 'true', data
    details('stop')
    print('PASS independent event decisions for air use, listener replacement, active hand and API use')

    details('gear')
    data = action(6, 'veto', False)
    assert data['info'] == 'APPLE/5/0,DIAMOND_SWORD/1/37' and data['sharp'] == '2/0', data
    data = action(6, 'plain', True)
    assert data['off'] == 'DIAMOND_SWORD/1/37' and data['main'] == 'APPLE/5/0' and data['sharp'] == '0/2', data
    data = action(6, 'stale', False)
    assert data['main'] == 'COAL/3/0' and data['off'] == 'DIAMOND_SWORD/1/37', data
    action(6, 'edit', True)
    data = details('mutate')
    assert data['main'] == 'EMERALD/4/0' and data['off'] == '-', data
    print('PASS atomic F-key exchange, enchanted tool survival, mutable proposals and plugin slot conflict')

    for case in ('veto', 'remove', 'zero', 'stale'):
        details('seed')
        data = action(4, case, False)
        assert data['drop'] == 'APPLE/1/0/40/true/true/true/0/10/30', data
        assert data['main'] == ('COAL/3/0' if case == 'stale' else 'APPLE/5/0'), data
    print('PASS vetoed, removed, empty or stale Q drops are never published and never debit the old hand')

    details('seed')
    data = action(4, 'reentry', True)
    assert data['drop'].endswith('/false') and data['main'] == 'APPLE/4/0', data
    listed = view_drops(admin, victim, 1, 'near')
    assert '/APPLE/1/0/null' in listed, listed
    expect(admin, f'/deathprobe viewdrop {VICTIM} unloaded', 'DP-VIEW hidden=true')
    details('query-async')
    assert wait_until(lambda: details()['api'] == 'denied', 5), details()
    print('PASS live world, server, UUID, type, nearby bounds and chunk lookup, unloaded and worker isolation')
    data = action(3, 'edit', True)
    assert data['drop'].startswith('APPLE/4/0/') and data['main'] == '-', data
    assert data['published'].startswith('DIAMOND_SWORD/1/37/2/true/'), data
    print('PASS Q and full-stack drop, launch physics, re-entry denial, staged component and owner edits')

    mode(admin, 'hand-veto')
    details('seed')
    data = details('slot')
    assert data['api'] == 'false' and data['pack'] == 'IRON_INGOT/6/0' and data['drop'].startswith('IRON_INGOT/2/0/99/'), data
    mode(admin, 'hand-plain')
    data = details('slot')
    assert data['api'] == 'true' and data['pack'] == 'IRON_INGOT/4/0', data
    assert details('all')['off'] == '-'
    assert details('boolean')['main'] == 'APPLE/4/0'
    data = details('stack')
    assert data['main'] == 'APPLE/4/0' and data['published'].startswith('GOLD_INGOT/2/0/'), data
    mode(admin, 'hand-plain')
    details('async')
    assert wait_until(lambda: details()['api'] == 'denied', 5), details()
    print('PASS Bukkit slot, equipment, boolean and supplied-stack drops, pre-drop callback and worker rejection')

    data = details('capacity')
    assert data['api'] == 'full' and data['main'] == 'APPLE/4/0' and data['events'] == '0/0/0/0', data
    assert action(4, 'plain', True)['main'] == 'APPLE/3/0'
    print('PASS full 4096-row item pool leaves inventory intact and repeated release permits a later drop')


def check_teleport(admin, victim, join):
    for rule in ('doMobSpawning', 'naturalRegeneration'):
        expect(admin, f'/gamerule {rule} false', 'is now set to: false')
    expect(admin, '/gamemode creative ' + VICTIM, 'Creative')
    for bot, x in ((admin, -5.5), (victim, .5)):
        expect(admin, f'/tp {bot.name} {x} -59 0.5 13 7', 'Teleported')
        bot.move(x, -59, .5)

    def travel(action=''):
        body = expect(admin, f'/deathprobe travel {VICTIM}' + (' ' + action if action else ''), 'DP-TRAVEL')
        result = dict(x.split('=', 1) for x in body.split('DP-TRAVEL ', 1)[1].split() if '=' in x)
        assert result['thread'].startswith('true'), result
        return result

    def movement(start, pos, facing, flags=0):
        packet = receive(victim, 0x46, start)
        _, off = fp.read_vi(packet)
        actual = struct.unpack_from('>ddd', packet, off)
        yaw, pitch, bits = struct.unpack_from('>ffI', packet, off + 48)
        assert (actual, (yaw, pitch), bits) == (pos, facing, flags), (actual, yaw, pitch, bits)

    def arrived(start, old, new, name, pos, facing, flags=0):
        assert spawn_info(receive(victim, 0x50, start))[0] == 'minecraft:' + name
        movement(start, pos, facing, flags)
        receive(victim, 0x2C, start)
        prefix = f'1/{old}/{new}/true/'
        assert wait_until(lambda: travel()['changed'].startswith(prefix), 15), travel()
        data = travel()
        assert data['location'].startswith(new + '/'), data
        assert data['changed'].split('/')[-1] == data['location'].split('/')[-1], data
        assert data['events'].startswith('1/PLUGIN/'), data
        return data

    def no_transfer(mark):
        time.sleep(.2)
        assert not ({0x46, 0x50} & set(pids_since(victim, mark))), (pids_since(victim, mark), travel())

    mode(admin, 'travel-no')
    initial = travel()['location']
    assert initial == 'NORMAL/0,-59,0,13,7', initial
    for action, case in [('remote', 'no'), ('local', 'no'), ('remote', 'invalid'), ('remote', 'nested')]:
        mode(admin, 'travel-' + case)
        mark = len(victim.packets)
        data = travel(action)
        assert data['ok'] == 'false' and data['location'] == initial and data['events'].startswith('1/PLUGIN/'), data
        assert data['changed'] == '0/-', data
        no_transfer(mark)
    mode(admin, 'travel-plain')
    data = travel('nan')
    assert data['ok'] == 'invalid' and data['events'] == '0/-', data
    print('PASS cancelled local and remote transfers, invalid target and re-entrant event leave position and angle intact')

    mode(admin, 'travel-plain')
    mark = len(victim.packets)
    data = travel('flags')
    assert data['ok'] == 'true' and data['events'] == '1/PLUGIN/NORMAL/NORMAL/3/true/true/true/true', data
    movement(mark, (10.5, -59., 3.5), (54, -13), 32 | 128 | 256)
    assert data['location'] == 'NORMAL/10,-59,3,54,-13' and data['changed'] == '0/-', data
    mode(admin, 'travel-back')
    mark = len(victim.packets)
    data = travel('remote')
    assert data['ok'] == 'true' and data['location'] == 'NORMAL/7,130,3,-30,19', data
    movement(mark, (7.5, 130., 3.5), (-30, 19))
    assert 0x50 not in pids_since(victim, mark)
    print('PASS relative velocity mask, yaw/pitch and mutable event destination redirected back into the source world')

    mode(admin, 'travel-redirect')
    mark = len(victim.packets)
    assert travel('local')['ok'] == 'true'
    data = arrived(mark, 'NORMAL', 'NETHER', 'the_nether', (19.5, 130., -16.5), (72, 12))
    assert data['location'] == 'NETHER/19,130,-17,72,12', data
    mode(admin, 'travel-plain')
    mark = len(victim.packets)
    assert travel('same')['ok'] == 'true'
    data = arrived(mark, 'NETHER', 'THE_END', 'the_end', (19.5, 130., -16.5), (72, 12))
    assert data['events'] == '1/PLUGIN/NETHER/THE_END/0/true/false/true/false', data
    mode(admin, 'travel-plain')
    mark = len(victim.packets)
    assert travel('home')['ok'] == 'true'
    arrived(mark, 'THE_END', 'NORMAL', 'overworld', (10.5, -59., 3.5), (54, -13))
    print('PASS listener redirection across realms, identical-coordinate dimension change and post-chunk world events')

    mode(admin, 'travel-plain')
    mark = len(victim.packets)
    assert travel('remote-flags')['ok'] == 'true'
    data = arrived(mark, 'NORMAL', 'THE_END', 'the_end', (10.5, 110., 3.5), (54, -13), 0x1e0)
    assert data['events'].startswith('1/PLUGIN/NORMAL/THE_END/4/'), data
    mode(admin, 'travel-plain')
    mark = len(victim.packets)
    assert travel('home')['ok'] == 'true'
    arrived(mark, 'THE_END', 'NORMAL', 'overworld', (10.5, -59., 3.5), (54, -13))
    print('PASS all four requested velocity flags cross the world boundary and the next transfer resets the mask')

    mode(admin, 'travel-no')
    mark = len(victim.packets)
    travel('async')
    assert wait_until(lambda: travel()['async'] == 'false/true/0', 12), travel()
    no_transfer(mark)
    mode(admin, 'travel-plain')
    mark = len(victim.packets)
    travel('worker')
    data = arrived(mark, 'NORMAL', 'NETHER', 'the_nether', (10.5, 130., 3.5), (54, -13))
    assert data['async'] == 'true/true/1', data
    mode(admin, 'travel-plain')
    mark = len(victim.packets)
    assert travel('entity')['ok'] == 'true'
    arrived(mark, 'NETHER', 'NORMAL', 'overworld', (-5.5, -59., .5), (13, 7))
    print('PASS worker-thread teleportAsync completion after world ready, cancellation and entity-target overload')

    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    expect(admin, '/clear ' + VICTIM, 'Cleared')
    expect(admin, f'/item replace entity {VICTIM} mainhand with chorus_fruit 2', 'with 2 chorus_fruit')
    mode(admin, 'travel-no')
    initial = travel()['location']
    mark = len(victim.packets)
    victim.send(0x40, fp.vi(0) + fp.vi(1) + struct.pack('>ff', 0, 0))
    receive(victim, 0x22, mark)
    data = travel()
    assert data['events'].startswith('1/CONSUMABLE_EFFECT/') and data['location'] == initial, data
    assert data['changed'] == '0/-', data
    state(admin, VICTIM, 'main=CHORUS_FRUIT/1/0')
    receive(victim, 0x16, mark)
    no_transfer(mark)
    print('PASS cancelling the chorus teleport preserves the consumed item count, cooldown and current location')

    expect(admin, '/gamerule keepInventory true', 'is now set to: true')
    expect(admin, f'/deathprobe food {VICTIM} 20 9 0 0 10 80 80', 'DP-FOOD')
    expect(admin, f'/item replace entity {VICTIM} mainhand with apple 2', 'with 2 apple')
    mode(admin, 'travel-plain')
    mark = len(victim.packets)
    victim.send(0x40, fp.vi(0) + fp.vi(2) + struct.pack('>ff', 0, 0))
    assert victim.wait_packet(lambda p: p[0] == 0x61 and p[1] == fp.vi(victim.entity_id) + b'\x08\x00\x01\xff',
                              start=mark, timeout=4)
    expect(admin, '/kill ' + VICTIM, 'Killed')
    receive(victim, 0x42, mark)
    assert 'active=false/false' in expect(admin, f'/deathprobe meal {VICTIM}', 'DP-MEAL')
    respawn(victim)
    state(admin, VICTIM, 'main=APPLE/2/0')
    assert 'events=0/-' in expect(admin, f'/deathprobe meal {VICTIM}', 'DP-MEAL')
    travel('retain')
    victim.close()
    assert wait_until(lambda: 'There are 1 of' in expect(admin, '/list', 'There are'), 15)
    victim = join(VICTIM)
    mode(admin, 'travel-plain')
    mark = len(victim.packets)
    travel('stale')
    assert wait_until(lambda: travel()['async'] == 'false/true/0', 12), travel()
    assert travel()['events'] == '0/-', travel()
    no_transfer(mark)
    print('PASS death interrupts active food and a disconnected player handle cannot transfer a new session')


def check_consume(admin, victim, join):
    for rule in ('doMobSpawning', 'naturalRegeneration'):
        expect(admin, f'/gamerule {rule} false', 'is now set to: false')
    for bot in (admin, victim):
        expect(admin, '/gamemode survival ' + bot.name, 'Survival')
        expect(admin, '/clear ' + bot.name, 'Cleared')
        expect(admin, f'/tp {bot.name} 0.5 -59 0.5', 'Teleported')
        bot.move(.5, -59, .5)
    seq = 0

    def meal(action=''):
        text = expect(admin, f'/deathprobe meal {VICTIM}' + (' ' + action if action else ''), 'DP-MEAL')
        data = dict(x.split('=', 1) for x in text.split('DP-MEAL ', 1)[1].split() if '=' in x)
        if 'offline' not in data:
            assert data['thread'].startswith('true'), data
        return data

    def setup(item, count=1, hand=0, level=8, case='plain'):
        mode(admin, 'consume-' + case)
        slot = 'offhand' if hand else 'mainhand'
        expect(admin, f'/item replace entity {VICTIM} {slot} with {item} {count}', f'with {count} {item}')
        expect(admin, f'/deathprobe food {VICTIM} 20 {level} 0 0 10 80 80', 'DP-FOOD')

    def hands(start):
        result = []
        for pid, packet, _ in victim.packets[start:]:
            if pid != 0x61:
                continue
            entity, offset = fp.read_vi(packet)
            if entity == victim.entity_id and packet[offset:offset + 2] == b'\x08\x00':
                assert packet[offset + 3:] == b'\xff'
                result.append(packet[offset + 2])
        return result

    def completions(start):
        expected = struct.pack('>iB', victim.entity_id, 9)
        return sum(pid == 0x22 and body == expected for pid, body, _ in victim.packets[start:])

    def start(hand=0, duplicate=False, expect_hand=True):
        nonlocal seq
        mark = len(victim.packets)
        for _ in range(2 if duplicate else 1):
            seq += 1
            victim.send(0x40, fp.vi(hand) + fp.vi(seq) + struct.pack('>ff', 0, 0))
            assert victim.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq, start=mark, timeout=6)
        if expect_hand:
            assert wait_until(lambda: (3 if hand else 1) in hands(mark), 5), (hands(mark), meal())
        else:
            time.sleep(.2)
            assert not hands(mark) and not completions(mark), (hands(mark), meal())
        return mark

    def finish(mark, success=True, slot=0):
        assert wait_until(lambda: 0 in hands(mark), 12), (hands(mark), meal())
        assert hands(mark) == [3 if slot == 40 else 1, 0], (hands(mark), meal())
        if success:
            assert wait_until(lambda: completions(mark), 3), (pids_since(victim, mark), meal())
            receive(victim, 0x66, mark)
            if slot >= 0:
                assert victim.wait_packet(lambda p: p[0] == 0x6A and fp.read_vi(p[1])[0] == slot,
                                          start=mark, timeout=4), (pids_since(victim, mark), meal())
        data = meal()
        assert completions(mark) == int(success), (completions(mark), data)
        assert data['active'] == 'false/false', data
        return data

    setup('apple', 3)
    mark = start(duplicate=True)
    progress = meal()
    assert progress['main'] == 'APPLE/3/0' and progress['events'] == '0/-', progress
    assert progress['active'] == 'true/false' and sum(map(int, progress['ticks'].split('/'))) == 32, progress
    assert not completions(mark)
    data = finish(mark)
    assert data['main'] == 'APPLE/2/0' and data['events'] == '1/HAND/APPLE/3/0/32/0/true', data
    assert data['food'] == '12/2.4' and data['meals'] == '1/APPLE/1/0', data
    assert not data['stop'].startswith('1/'), data
    print('PASS delayed food, duplicate use, start/stop flags, stack snapshot, exact tick count and slot sync')

    setup('apple', 2)
    mark = start()
    seq += 1
    victim.send(0x28, fp.vi(5) + struct.pack('>qB', 0, 0) + fp.vi(seq))
    data = finish(mark, False)
    assert data['stop'].startswith('1/') and data['stop'].endswith('/APPLE/2/0'), data
    assert data['main'] == 'APPLE/2/0' and data['events'] == '0/-', data
    mark = start()
    victim.send(0x34, struct.pack('>h', 1))
    data = finish(mark, False)
    assert data['events'] == '0/-' and data['main'] == '-', data
    victim.send(0x34, struct.pack('>h', 0))
    assert wait_until(lambda: meal()['main'] == 'APPLE/2/0', 5), meal()
    setup('apple', 2, level=20)
    start(expect_hand=False)
    assert meal()['events'] == '0/-'
    print('PASS early release callback, selected-slot interruption and rejection when full')

    for case, expected in [('cancel', 'APPLE/3/0'), ('swap', 'EMERALD/4/0'), ('clear', 'APPLE/3/0')]:
        setup('apple', 3, case=case)
        mark = start()
        meal('skip')
        data = finish(mark, False)
        assert data['events'] == '1/HAND/APPLE/3/0/32/0/true' and data['main'] == expected, data
        assert data['food'] == '8/0.0' and data['meals'] == '0/-', data
        receive(victim, 0x12, mark)
    print('PASS Paper consume cancellation, direct hand substitution and listener clear resync without effects')

    for case, expected, eaten, level in [('edit', 'DIAMOND_SWORD/1/23', '1/BREAD/1/0', '13/'),
                                         ('substitute', 'BREAD/2/0', '1/BREAD/1/0', '13/'),
                                         ('empty', '-', '0/-', '8/'),
                                         ('air', '-', '1/APPLE/1/0', '12/'),
                                         ('reentrant', 'APPLE/2/0', '1/APPLE/1/0', '12/')]:
        setup('apple', 3, case=case)
        mark = start()
        meal('finish')
        data = finish(mark)
        assert data['events'].startswith('1/HAND/APPLE/3/0/') and data['events'].endswith('/true'), data
        assert data['main'] == expected and data['food'].startswith(level) and data['meals'] == eaten, data
    print('PASS Bukkit complete API, changed item, explicit replacement, AIR, empty use and recursion protection')

    setup('dried_kelp', 2)
    data = finish(start())
    assert data['events'] == '1/HAND/DRIED_KELP/2/0/16/0/true' and data['food'] == '9/0.6', data
    setup('rabbit_stew')
    mark = start()
    meal('skip')
    data = finish(mark)
    assert data['main'] == 'BOWL/1/0' and data['food'] == '18/12.0', data
    setup('honey_bottle', 2, hand=1, level=20)
    mark = start(1)
    data = meal()
    assert sum(map(int, data['ticks'].split('/'))) == 40 and data['off'] == 'HONEY_BOTTLE/2/0', data
    assert wait_until(lambda: hands(mark) == [3, 0], 12), (hands(mark), meal())
    receive(victim, 0x12, mark)
    data = meal()
    assert data['events'] == '1/OFF_HAND/HONEY_BOTTLE/2/0/40/0/true', data
    assert data['bottles'] == '1' and data['off'] == 'HONEY_BOTTLE/1/0' and completions(mark) == 1, data
    print('PASS 16-tick kelp, soup bowl, full-hunger 40-tick honey and stacked offhand remainder')

    def force(item, hand=0, level=8):
        setup(item, hand=hand, level=level)
        mark = start(hand)
        meal('finish')
        return finish(mark, slot=40 if hand else 0)

    data = force('golden_apple', level=20)
    assert data['hp'] == '20.0/4.0' and 'regeneration/1,' in data['effects'], data
    data = force('enchanted_golden_apple', level=20)
    assert data['hp'] == '20.0/16.0' and all(x in data['effects'] for x in
            ['regeneration/1,', 'absorption/3,', 'resistance/0,', 'fire_resistance/0,']), data
    data = force('milk_bucket', 1, level=20)
    assert data['hp'] == '20.0/0.0' and data['off'] == 'BUCKET/1/0' and not data['effects'], data
    data = force('pufferfish')
    assert all(x in data['effects'] for x in ['poison/1,', 'hunger/2,', 'nausea/0,']), data
    data = force('honey_bottle', 1)
    assert 'poison/' not in data['effects'] and 'hunger/2,' in data['effects'], data
    assert data['off'] == 'GLASS_BOTTLE/1/0', data
    force('milk_bucket', 1)
    print('PASS golden apple effects and absorption, offhand milk, pufferfish, targeted poison removal')

    data = force('chorus_fruit', level=20)
    assert int(data['cool']) > 0 and data['loc'].split(',')[:3] != ['0', '-59', '0'], data
    expect(admin, f'/tp {VICTIM} 0.5 -59 0.5', 'Teleported')
    victim.move(.5, -59, .5)
    setup('apple', 3)
    expect(admin, '/gamemode creative ' + VICTIM, 'Creative')
    mark = start()
    meal('finish')
    data = finish(mark)
    assert data['main'] == 'APPLE/3/0' and data['food'].startswith('12/'), data
    setup('apple', 3)
    mark = start()
    expect(admin, '/gamemode spectator ' + VICTIM, 'Spectator')
    data = finish(mark, False)
    assert data['events'] == '0/-' and data['main'] == 'APPLE/3/0', data
    start(expect_hand=False)
    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    print('PASS loaded-world chorus fruit, cooldown, creative stack retention and spectator interruption')

    mode(admin, 'consume-full')
    expect(admin, '/clear ' + VICTIM, 'Cleared')
    meal('full')
    a = len(admin.packets)
    mark = start(1)
    meal('finish')
    assert wait_until(lambda: hands(mark) == [3, 0] and item_spawns_since(admin, a) == 1, 6), meal()
    time.sleep(.8)
    data = meal()
    assert data['off'] == 'HONEY_BOTTLE/1/0' and data['bottles'] == '0' and completions(mark) == 1, data
    assert not collects(admin, a), collects(admin, a)
    state(admin, ADMIN, 'main=- off=-')
    meal('space')
    assert wait_until(lambda: len(collects(admin, a)) == 1, 6), collects(admin, a)
    assert collects(admin, a)[0][1:] == (victim.entity_id, 1), collects(admin, a)
    assert meal()['bottles'] == '1', meal()
    print('PASS full storage emits one protected glass bottle, recovered only by the intended player')

    expect(admin, '/clear ' + VICTIM, 'Cleared')
    setup('apple', 3)
    mark = start()
    change_dimension(admin, victim, 'the_nether', 130)
    data = meal()
    assert data['events'] == '0/-' and data['active'] == 'false/false' and not completions(mark), data
    assert data['main'] == 'APPLE/3/0', data
    change_dimension(admin, victim, 'overworld', -59)
    setup('apple', 3)
    start()
    victim.close()
    # Avoid reading mutable entity data while the previous connection is being reaped.
    assert wait_until(lambda: 'There are 1 of' in expect(admin, '/list', 'There are'), 12)
    assert 'offline' in meal()
    victim = join(VICTIM)
    time.sleep(2)
    data = meal()
    assert data['main'] == 'APPLE/3/0' and data['events'] == '0/-' and data['active'] == 'false/false', data
    print('PASS cross-dimension and disconnect interruption preserve the held stack without delayed effects')




def check_knockback(admin, victim):
    import re
    from mob_probe import parse_damage_event, parse_sync_position

    def cmd(line, text):
        return expect(admin, '/' + line, text)

    def state(action=''):
        line = cmd('pushprobe' + (' ' + action if action else ''), 'DP-PUSH')
        result = dict(item.split('=', 1) for item in line.split('DP-PUSH ', 1)[1].split() if '=' in item)
        assert result['valid'].startswith('true'), result
        return result

    def gear(action=''):
        line = cmd(f'deathprobe guard {VICTIM}' + (' ' + action if action else ''), 'DP-GUARD')
        return dict(item.split('=', 1) for item in line.split('DP-GUARD ', 1)[1].split() if '=' in item)

    def vectors(bot, start, entity):
        result = []
        for pid, body, _ in bot.packets[start:]:
            if pid != 0x63:
                continue
            eid, offset = fp.read_vi(body)
            if eid != entity:
                continue
            raw = body[offset:]
            if raw == b'\0':
                result.append((0, 0, 0))
                continue
            assert len(raw) >= 6, raw
            bits = int.from_bytes(raw[:2], 'little') | int.from_bytes(raw[2:6], 'big') << 16
            scale = bits & 3
            if bits & 4:
                scale |= fp.read_vi(raw, 6)[0] << 2
            result.append(tuple((((bits >> n) & 32767) / 16383 - 1) * scale for n in (3, 18, 33)))
        return result

    def matches(observed, wanted):
        if isinstance(observed, str):
            observed = tuple(map(float, observed.split('/')))
        assert len(observed) == 3 and all(abs(x - y) < .0002 for x, y in zip(observed, wanted)), (
            observed, wanted)

    def event(target, source, shield, force, veto):
        assert wait_until(lambda: state()['count'] == '1/1', 6), state()
        result = state()
        assert result['receiver'] == str(target) and result['from'] == str(source), result
        assert result['cause'] == ('SHIELD_BLOCK' if shield else 'ENTITY_ATTACK'), result
        assert abs(float(result['force']) - force) < .00001 and result['veto'] == veto, result
        return result

    for rule in ['doMobSpawning', 'naturalRegeneration']:
        cmd('gamerule ' + rule + ' false', 'is now set to: false')
    cmd('gamerule pvp true', 'is now set to: true')
    for bot, z in ((admin, .5), (victim, 2.5)):
        cmd('gamemode survival ' + bot.name, 'Survival')
        cmd('clear ' + bot.name, 'Cleared')
        cmd(f'tp {bot.name} 0.5 -59 {z} 180 0', 'Teleported')
        bot.move(.5, -59, z)
    clock = 0

    def swing(action, velocity, veto='false/false', shield=False):
        nonlocal clock
        assert wait_until(lambda: int(state()['clock']) >= clock + 22, 6), state()
        mode(admin, 'shield-plain')
        if not shield:
            cmd(f'deathprobe food {VICTIM} 20 20 5 0 10 80 80', 'DP-FOOD 20.0/20/5.0')
        state(action)
        a, b = len(admin.packets), len(victim.packets)
        admin.send(0x19, fp.vi(victim.entity_id) + fp.vi(1) + b'\0')
        moved, source = (admin, victim) if shield else (victim, admin)
        result = event(moved.entity_id, source.entity_id, shield, .5 if shield else .4, veto)
        clock = int(result['clock'])
        if action in ('bukkit', 'paper'):
            matches(result['paper'], (.125, .25, -.375))
        for bot, start in ((admin, a), (victim, b)):
            if velocity is not None:
                assert wait_until(lambda: vectors(bot, start, moved.entity_id), 4), result
                frames = vectors(bot, start, moved.entity_id)
                assert len(frames) == 1, frames
                matches(frames[0], velocity)
                matches(result['current'], velocity)
            else:
                time.sleep(.08)
                assert not vectors(bot, start, moved.entity_id), (result, vectors(bot, start, moved.entity_id))
                matches(result['current'], (0, 0, 0))
            assert not vectors(bot, start, source.entity_id)
        if shield:
            assert gear()['hp'] == '20.0/0.0'
            assert not any(pid == 0x19 and parse_damage_event(body)['id'] == victim.entity_id
                           for pid, body, _ in victim.packets[b:])
        else:
            assert wait_until(lambda: 19.0 in decode_set_health(victim.packets, b), 4), (result, gear())
            assert any(pid == 0x29 and fp.read_vi(body)[0] == victim.entity_id
                       for pid, body, _ in victim.packets[b:])

    swing('bukkit', (.125, .25, -.375))
    swing('paper', (-.375, .125, .25))
    swing('deny-bukkit', None, 'true/true')
    swing('deny-paper', None, 'false/true')
    swing('resume', (.375, .125, -.25), 'true/false')
    swing('invalid', None)
    print('PASS Bukkit final velocity, Paper delta, veto inheritance, un-cancel, invalid vectors and two-client 0x63')

    cmd(f'deathprobe food {VICTIM} 20 20 5 0 10 80 80', 'DP-FOOD 20.0/20/5.0')
    cmd(f'tp {VICTIM} 0.5 -59 2.5 180 0', 'Teleported')
    gear('off')
    gear('api')
    assert wait_until(lambda: gear()['active'].startswith('true/true/'), 4), gear()
    swing('paper', (-.375, .125, .25), shield=True)
    swing('deny-bukkit', None, 'true/true', shield=True)
    print('PASS shield recoil targets the attacker, can be edited or vetoed, and never sends motion for the blocker')

    cmd('gamemode creative ' + ADMIN, 'Creative')
    state('mob')
    start = len(victim.packets)
    line = cmd('summon zombie 0.5 -59 0.5', 'Summoned new')
    actor = int(re.search(r'network entity id (\d+)', line)[1])
    result = event(actor, victim.entity_id, True, .5, 'false/false')
    moving = lambda: [p for pid, body, _ in victim.packets[start:] if pid == 0x23
                      and (p := parse_sync_position(body))['id'] == actor and p['x'] > 1.1]
    assert wait_until(moving, 4), result
    cmd('gamemode creative ' + VICTIM, 'Creative')
    assert gear()['hp'] == '20.0/0.0'
    print('PASS a Paper shield impulse changes the native mob trajectory without damaging its blocker')

    gear('clear')
    state('paper')
    start = len(victim.packets)
    cmd('gamemode survival ' + VICTIM, 'Survival')
    result = event(victim.entity_id, actor, False, .4, 'false/false')
    cmd('gamemode creative ' + VICTIM, 'Creative')
    assert wait_until(lambda: vectors(victim, start, victim.entity_id), 4), result
    matches(vectors(victim, start, victim.entity_id)[0], (-.375, .125, .25))
    assert 17.0 in decode_set_health(victim.packets, start), result
    print('PASS a hostile hit applies plugin motion to the victim while preserving its three damage points')

    mode(admin, 'hunt-push')
    state('mob')
    start = len(admin.packets)
    line = cmd('summon cow 0.5 -59 2.5', 'Summoned new')
    actor = int(re.search(r'network entity id (\d+)', line)[1])
    assert wait_until(lambda: any(pid == 1 and fp.read_vi(raw)[0] == actor
                                  for pid, raw, _ in admin.packets[start:]), 4)
    admin.send(0x19, fp.vi(actor) + fp.vi(1) + b'\0')
    result = event(actor, admin.entity_id, False, .4, 'false/false')
    assert wait_until(lambda: any(pid == 0x23 and (pos := parse_sync_position(body))['id'] == actor
                                  and pos['x'] > 1.1 for pid, body, _ in admin.packets[start:]), 4), result
    print('PASS player-to-mob feedback uses the plugin vector in the real collision simulation')


def check_mob_combat(admin, victim):
    """A low ceiling prevents pathfinding around a moving eye-height gate."""
    import re
    from mob_probe import parse_add_entity, parse_damage_event

    def cmd(line, expected):
        return expect(admin, '/' + line, expected)

    for rule in ('doMobSpawning', 'naturalRegeneration', 'pvp'):
        cmd('gamerule ' + rule + ' false', 'is now set to: false')
    cmd('gamemode creative ' + ADMIN, 'Creative')
    cmd('gamemode survival ' + VICTIM, 'Survival')
    cmd('clear ' + VICTIM, 'Cleared')
    cmd('fill -1 -59 -1 1 -57 3 stone', 'Successfully filled')
    cmd('fill 0 -59 0 0 -58 2 air', 'Successfully filled')
    cmd('setblock 0 -59 1 stone', 'Changed the block')
    cmd('tp ' + ADMIN + ' 0.5 -59 0.5', 'Teleported')
    cmd('tp ' + VICTIM + ' 0.5 -59 2.5 180 0', 'Teleported')
    seq = 0

    def guard(action=''):
        body = cmd(f'deathprobe guard {VICTIM}' + (' ' + action if action else ''), 'DP-GUARD')
        data = dict(x.split('=', 1) for x in body.split('DP-GUARD ', 1)[1].split() if '=' in x)
        assert data['thread'].startswith('true'), data
        return data

    def ticks(count):
        end = int(guard()['clock']) + count
        assert wait_until(lambda: int(guard()['clock']) >= end, 10), guard()

    def gate(opened):
        slab = 'bottom' if opened else 'top'
        cmd('setblock 0 -58 1 stone_slab[type=' + slab + ']', 'Changed the block')

    def raise_item(kind='off', yaw=180):
        nonlocal seq
        guard(kind)
        start = len(victim.packets)
        seq += 1
        victim.send(0x40, fp.vi(1) + fp.vi(seq) + struct.pack('>ff', yaw, 0))
        assert victim.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq, start=start, timeout=6)
        assert wait_until(lambda: guard()['active'].startswith('true/true/OFF_HAND/5'), 5), guard()

    def damage(start):
        return [event for pid, raw, _ in victim.packets[start:] if pid == 0x19
                and (event := parse_damage_event(raw))['id'] == victim.entity_id]

    def sounds(start):
        return [event[0] for event in decode_sound_events(victim.packets, start)
                if event[0] in (1252, 1395, 1396)]

    def no_hurt(start):
        assert not damage(start) and not any(pid in (0x29, 0x63) and fp.read_vi(raw)[0] == victim.entity_id
                                             for pid, raw, _ in victim.packets[start:]), guard()
        assert 1252 not in sounds(start)

    def attack_count(minimum=1):
        assert wait_until(lambda: int(guard()['hit'].split('/')[0]) >= minimum, 7), guard()
        data = guard()
        assert int(data['actor']) == actor, data
        return data

    gate(False)
    mode(admin, 'shield-ai-deny')
    raise_item()
    start = len(victim.packets)
    line = cmd('summon zombie 0.5 -59 0.5', 'Summoned new')
    actor = int(re.search(r'network entity id (\d+)', line)[1])
    assert wait_until(lambda: any(pid == 1 and fp.read_vi(raw)[0] == actor
                                  and parse_add_entity(raw)['type'] == 150
                                  for pid, raw, _ in victim.packets[start:]), 4)
    ticks(24)
    assert guard()['hit'] == '0', guard()
    victim.send(0x2A, b'\x20')
    assert wait_until(lambda: guard()['pose'] == 'SNEAKING', 5), guard()
    gate(True)
    ticks(24)
    assert guard()['hit'] == '0', guard()
    victim.send(0x2A, b'\0')
    result = attack_count(2)
    first, second = map(int, result['ticks'].split('/'))
    assert second - first == 20, result
    assert result['hit'] == '2/3.0/-3.0/0.0' and result['wear'] == '0/0', result
    assert result['hp'] == '20.0/0.0' and result['off'] == 'SHIELD/1/0', result
    no_hurt(start)
    assert not sounds(start), sounds(start)
    print('PASS attacks respect both eye heights, creative bystanders, cancellation and a 20-tick mob cooldown')

    mode(admin, 'shield-ai-cover')
    start = len(victim.packets)
    result = attack_count()
    ticks(24)
    result = guard()
    assert result['hit'] == '1/3.0/-3.0/0.0' and result['wear'] == '0/0', result
    assert result['off'] == 'SHIELD/1/0' and result['hp'] == '20.0/0.0', result
    no_hurt(start)
    assert not sounds(start), sounds(start)
    mode(admin, 'shield-ai-tp')
    start = len(victim.packets)
    gate(True)
    attack_count()
    receive(victim, 0x46, start)
    assert wait_until(lambda: abs(victim.pos[2] - 7.5) < .01, 5), victim.pos
    result = guard()
    assert result['wear'] == '0/0' and result['hp'] == '20.0/0.0', result
    assert result['off'] == 'SHIELD/1/0' and not sounds(start), (result, sounds(start))
    no_hurt(start)
    print('PASS synchronous cover placement and same-world listener teleport abort a pending hit without shield wear')

    gate(False)
    cmd('tp ' + VICTIM + ' 0.5 -59 2.5 180 0', 'Teleported')
    mode(admin, 'shield-ai-block')
    raise_item()
    start = len(victim.packets)
    gate(True)
    result = attack_count()
    gate(False)
    assert wait_until(lambda: 1395 in sounds(start), 4), (result, sounds(start))
    assert result['hit'] == '1/3.0/-3.0/0.0' and result['wear'] == '1/4', result
    assert result['off'] == 'SHIELD/1/4' and result['hp'] == '20.0/0.0', result
    assert result['active'].startswith('true/true/OFF_HAND/5'), result
    no_hurt(start)

    mode(admin, 'shield-ai-wear')
    start = len(victim.packets)
    gate(True)
    result = attack_count()
    gate(False)
    assert result['off'] == 'SHIELD/1/4' and result['wear'] == '1/4', result
    assert wait_until(lambda: 1395 in sounds(start), 4), (result, sounds(start))
    no_hurt(start)
    mode(admin, 'shield-ai-block')
    raise_item('fragile')
    start = len(victim.packets)
    gate(True)
    result = attack_count()
    gate(False)
    assert wait_until(lambda: 1396 in sounds(start), 4), (result, sounds(start))
    assert result['broken'] == '1/SHIELD' and result['off'] == '-', result
    assert result['active'].startswith('false/false/') and result['hp'] == '20.0/0.0', result
    no_hurt(start)
    print('PASS a frontal zombie hit applies shield wear once, respects a wear veto and breaks a fragile shield')

    mode(admin, 'shield-ai-block')
    cmd('tp ' + VICTIM + ' 0.5 -59 2.5 0 0', 'Teleported')
    raise_item(yaw=0)
    start = len(victim.packets)
    gate(True)
    result = attack_count()
    cmd('gamemode creative ' + VICTIM, 'Creative')
    assert result['hit'] == '1/3.0/0.0/3.0' and result['hp'] == '17.0/0.0', result
    assert result['off'] == 'SHIELD/1/0' and result['wear'] == '0/0', result
    assert wait_until(lambda: 17.0 in decode_set_health(victim.packets, start), 5), result
    assert damage(start) == [dict(id=victim.entity_id, damage_type=28, cause=actor, direct=actor)], damage(start)
    assert sounds(start) == [1252], sounds(start)
    ticks(24)
    cmd('gamemode spectator ' + VICTIM, 'Spectator')
    ticks(24)
    assert guard()['hit'] == '1/3.0/0.0/3.0' and len(damage(start)) == 1, guard()
    print('PASS attacks from behind bypass the shield and changing to creative or spectator clears aggro')


def check_shield(admin, victim, join):
    for rule, value in [('doMobSpawning', 'false'), ('naturalRegeneration', 'false'), ('pvp', 'true')]:
        expect(admin, f'/gamerule {rule} {value}', f'is now set to: {value}')
    for bot, z in [(admin, .5), (victim, 2.5)]:
        expect(admin, '/gamemode survival ' + bot.name, 'Survival')
        expect(admin, '/clear ' + bot.name, 'Cleared')
        expect(admin, f'/tp {bot.name} 0.5 -59 {z}', 'Teleported')
        bot.move(.5, -59, z)
    seq = 0

    def guard(action=''):
        body = expect(admin, f'/deathprobe guard {VICTIM}' + (' ' + action if action else ''), 'DP-GUARD')
        result = dict(x.split('=', 1) for x in body.split('DP-GUARD ', 1)[1].split() if '=' in x)
        assert result['thread'].startswith('true'), result
        return result

    def hands(who, start):
        result = []
        for pid, data, _ in who.packets[start:]:
            if pid != 0x61:
                continue
            entity, offset = fp.read_vi(data)
            if entity == victim.entity_id and data[offset:offset+2] == b'\x08\x00':
                assert data[offset + 3:] == b'\xff'
                result.append(data[offset + 2])
        return result

    def cooldowns(start):
        result = []
        for pid, data, _ in victim.packets[start:]:
            if pid != 0x16:
                continue
            size, pos = fp.read_vi(data)
            ticks, end = fp.read_vi(data, pos + size)
            assert end == len(data)
            result.append((data[pos:pos + size].decode('utf8'), ticks))
        return result

    def start(hand=1, expected=True, yaw=180):
        nonlocal seq
        seq += 1
        a, b = len(admin.packets), len(victim.packets)
        victim.send(0x40, fp.vi(hand) + fp.vi(seq) + struct.pack('>ff', yaw, 0))
        assert victim.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq, start=b, timeout=6)
        if expected:
            value = 3 if hand else 1
            assert wait_until(lambda: value in hands(victim, b), 6), (guard(), hands(victim, b))
            assert wait_until(lambda: value in hands(admin, a), 6), (guard(), hands(admin, a))
        else:
            time.sleep(.22)
            assert not hands(victim, b) and not hands(admin, a), (hands(victim, b), hands(admin, a))
        return b

    def release():
        nonlocal seq
        seq += 1
        a, b = len(admin.packets), len(victim.packets)
        victim.send(0x28, fp.vi(5) + struct.pack('>qB', 0, 0) + fp.vi(seq))
        assert wait_until(lambda: 0 in hands(victim, b) and 0 in hands(admin, a), 6), guard()
        return guard()

    def equip(kind='off', weapon='sword', yaw=180, absorb=0, armor='none'):
        mode(admin, 'shield-baseline')
        expect(admin, f'/tp {VICTIM} 0.5 -59 2.5 {yaw} 0', 'Teleported')
        expect(admin, f'/deathprobe gear {VICTIM} {weapon} {armor} {absorb}', 'DP-GEAR=')
        return guard(kind)

    def raised():
        assert wait_until(lambda: guard()['active'].startswith('true/true/'), 5), guard()

    def swing(action='plain', outcome='block'):
        mode(admin, 'shield-' + action)
        assert wait_until(lambda: guard()['reset'].endswith('/1.0'), 5), guard()
        start = len(victim.packets)
        admin.send(0x19, fp.vi(victim.entity_id) + fp.vi(1) + b'\x00')
        assert wait_until(lambda: guard()['hit'].startswith('1/'), 6), guard()
        if outcome == 'hurt':
            receive(victim, 0x29, start)
        elif outcome == 'block':
            assert wait_until(lambda: any(e[0] == 1395 for e in decode_sound_events(victim.packets, start)), 5), (
                guard(), decode_sound_events(victim.packets, start))
        else:
            time.sleep(.2)
        result = guard()
        hurt = [pid for pid, raw, _ in victim.packets[start:]
                if pid in (0x19, 0x29, 0x63) and fp.read_vi(raw)[0] == victim.entity_id]
        sounds = [e[0] for e in decode_sound_events(victim.packets, start)]
        if outcome == 'hurt':
            assert 0x29 in hurt and 1252 in sounds and 1395 not in sounds, (hurt, sounds, result)
        else:
            assert not hurt and 1252 not in sounds, (hurt, sounds, result)
            if outcome == 'deny':
                assert 1395 not in sounds and result['reset'].startswith('0/'), result
            else:
                assert result['reset'].startswith('1/'), result
        return result, start

    equip()
    guard('slow')
    start()
    result = guard()
    assert result['active'] == 'true/false/OFF_HAND/100' and result['use'] == 'SHIELD/1/0', result
    assert result['main'] == 'APPLE/3/0', result
    assert guard('timer')['timer'] == '70/71930'
    guard('normal')
    raised()
    result = release()
    assert result['active'].startswith('false/false/') and result['use'] == '-', result
    count, duration, item = result['stop'].split('/', 2)
    assert count == '1' and int(duration) >= 70 and item == 'SHIELD/1/0', result
    print('PASS main/offhand metadata, shield delay, Paper tick aliases and release callback')

    equip(armor='diamond', absorb=3)
    start()
    raised()
    for action in ['deny', 'zero']:
        result, _ = swing(action, 'deny')
        assert result['wear'] == '0/0' and result['off'] == 'SHIELD/1/0', result
    result, _ = swing('edit')
    assert result['hit'] == '1/5.0/-5.0/0.0' and result['wear'] == '1/6', result
    assert result['off'] == 'SHIELD/1/2' and result['hp'] == '20.0/3.0', result
    assert 'armor=0/0/0/0/' in expect(admin, '/deathprobe melee ' + VICTIM, 'DP-MELEE')
    result, _ = swing('wear')
    assert result['off'] == 'SHIELD/1/2' and result['wear'] == '1/8', result
    result, _ = swing('swap')
    assert result['off'] == 'APPLE/7/0' and result['active'].startswith('false/false/'), result
    print('PASS shield modifier recomputation, cancellation, no knockback, armor and absorption preserved')

    equip('main', yaw=0)
    start(0, yaw=0)
    raised()
    result, _ = swing(outcome='hurt')
    assert result['hit'] == '1/7.0/0.0/7.0' and result['hp'] == '13.0/0.0', result
    assert result['main'] == 'SHIELD/1/0', result
    equip('main')
    start(0)
    raised()
    result, _ = swing('bypass', 'hurt')
    assert result['hit'] == '1/7.0/0.0/7.0' and result['main'] == 'SHIELD/1/0', result
    equip('fragile')
    start()
    raised()
    result, _ = swing()
    assert result['off'] == '-' and result['broken'] == '1/SHIELD', result
    assert result['active'].startswith('false/false/'), result
    print('PASS rear attack, explicit block override and item break clear active use')

    equip(weapon='axe')
    start()
    raised()
    result, _ = swing('no-disable')
    assert result['shield'] == f'1/{ADMIN}/100' and result['cooldown'] == '0/0', result
    assert result['active'].startswith('true/true/OFF_HAND'), result
    result, b = swing('axe')
    assert result['shield'] == f'1/{ADMIN}/100' and result['active'].startswith('false/false/'), result
    assert result['events'] == '1/1/SHIELD/minecraft:shield/80', result
    assert ('minecraft:shield', 40) in cooldowns(b), cooldowns(b)
    assert 1396 in [s[0] for s in decode_sound_events(victim.packets, b)]
    start(expected=False)
    assert wait_until(lambda: ('minecraft:shield', 0) in cooldowns(b), 7), (guard(), cooldowns(b))
    assert guard()['cooldown'] == '0/0'
    print('PASS cancel/modify axe disable, material and group cooldown events and 0x16 start/end')

    mode(admin, 'shield-no-cooldown')
    assert guard('item')['cooldown'] == '0/0'
    mode(admin, 'shield-keys')
    b = len(victim.packets)
    guard('material')
    assert guard('group')['cooldown'].endswith('/45')
    assert guard('reset')['cooldown'].startswith('0/')
    assert cooldowns(b) == [('minecraft:shield', 200), ('probe:other', 45), ('minecraft:shield', 0)], cooldowns(b)
    assert guard('api')['active'].startswith('true/'), guard()
    guard('swap')
    assert wait_until(lambda: guard()['active'].startswith('false/false/'), 4), guard()
    assert guard()['stop'].startswith('0/'), guard()
    equip('main')
    expect(admin, f'/deathprobe food {VICTIM} 20 8 0 0 10 80 80', 'DP-FOOD')
    b = start(1)
    receive(victim, 0x22, b)
    result = guard()
    assert result['main'] == 'SHIELD/1/0' and result['off'] == 'APPLE/2/0', result
    print('PASS Bukkit cooldown overloads, hand replacement and offhand food consume exactly one item')

    def poses(who, mark):
        values = []
        for pid, body, _ in who.packets[mark:]:
            if pid != 0x61:
                continue
            entity, pos = fp.read_vi(body)
            if entity == victim.entity_id and body[pos:pos + 2] == b'\x00\x00':
                assert body[pos+3:pos+5] == b'\x06\x14', body.hex()
                values.append((body[pos+2], body[pos+5]))
        return values

    def crouch(enabled):
        mark = len(admin.packets)
        victim.send(0x2A, b'\x20' if enabled else b'\x00')
        assert wait_until(lambda: poses(admin, mark), 5), pids_since(admin, mark)
        assert poses(admin, mark) == ([(2, 5)] if enabled else [(0, 0)]), poses(admin, mark)

    def travel(x):
        mark = len(witness.packets)
        expect(admin, f'/tp {witness.name} {x} -59 0.5', 'Teleported')
        receive(witness, 0x5c, mark)
        receive(witness, 0x2c, mark)
        return mark

    def replay(mark):
        assert wait_until(lambda: hands(witness, mark) and poses(witness, mark), 7), (
            hands(witness, mark), poses(witness, mark), guard())
        assert hands(witness, mark) == [3] and poses(witness, mark) == [(2, 5)], (
            hands(witness, mark), poses(witness, mark))
        bodies = witness.packets[mark:]
        first = next(i for i, (pid, data, _) in enumerate(bodies) if pid == 0x61 and
                     fp.read_vi(data)[0] == victim.entity_id and
                     data[fp.read_vi(data)[1]] in (0, 8))
        assert any(pid == 0x2c and struct.unpack_from('>ii', data) == (0, 0)
                   for pid, data, _ in bodies[:first]), 'active state preceded actor chunk'

    def hidden(mark):
        release()
        crouch(False)
        start()
        crouch(True)
        time.sleep(.2)
        assert not hands(witness, mark) and not poses(witness, mark), (hands(witness, mark), poses(witness, mark))

    equip('off')
    start()
    crouch(True)
    witness = join('ShieldWitness')
    replay(0)
    expect(admin, '/gamemode spectator ' + witness.name, 'Spectator')
    travel(80.5)
    hidden(len(witness.packets))
    replay(travel(.5))
    change_dimension(admin, witness, 'the_end', 68)
    hidden(len(witness.packets))
    replay(change_dimension(admin, witness, 'overworld', -59))
    b = len(witness.packets)
    release()
    crouch(False)
    assert wait_until(lambda: hands(witness, b) == [0] and poses(witness, b) == [(0, 0)], 5)
    print('PASS late joins and chunk/realm changes replay hand and pose once without distant disclosure')

    equip('off')
    start()
    raised()
    mode(admin, 'shield-plugin')
    expect(admin, '/deathprobe injure ' + VICTIM + ' entity', 'DP-INJURE=20.0')
    result = guard()
    assert result['hit'] == '1/1.0/-1.0/0.0' and result['wear'] == '0/0', result
    expect(admin, '/deathprobe injure ' + VICTIM + ' generic', 'DP-INJURE=19.0')
    mode(admin, 'shield-hostile')
    expect(admin, '/gamemode spectator ' + ADMIN, 'Spectator')
    b = len(victim.packets)
    expect(admin, '/summon zombie 0.5 -59 1', 'Summoned new')
    assert wait_until(lambda: any(s[0] == 1395 for s in decode_sound_events(victim.packets, b)), 6), guard()
    result = guard()
    _, base, reduction, final = map(float, result['hit'].split('/'))
    assert base > 0 and base == -reduction and final == 0 and result['hp'] == '19.0/0.0', result
    assert not any(pid in (0x19, 0x29, 0x63) and fp.read_vi(raw)[0] == victim.entity_id
                   for pid, raw, _ in victim.packets[b:])
    print('PASS threshold, generic damage bypass and a real hostile attack blocked without hurt or impulse')


def check_melee(admin, victim):
    for rule, value in (('doMobSpawning', 'false'), ('naturalRegeneration', 'false'), ('pvp', 'true')):
        expect(admin, f'/gamerule {rule} {value}', f'{rule} is now set to: {value}')
    for bot, x in ((admin, 0.5), (victim, 1.5)):
        expect(admin, '/gamemode survival ' + bot.name, 'Survival')
        expect(admin, '/clear ' + bot.name, 'Cleared')
        expect(admin, f'/tp {bot.name} {x} -59 0.5', 'Teleported')
        bot.move(x, -59, 0.5)
    next_hit = 0

    def report():
        body = expect(admin, '/deathprobe melee ' + VICTIM, 'DP-MELEE')
        result = dict(part.split('=', 1) for part in body.split('DP-MELEE ', 1)[1].split() if '=' in part)
        assert result['thread'].startswith('true'), result
        return result

    def gear(weapon='sword', armor='none', absorb=0, action='normal', charged=True):
        mode(admin, 'melee-' + action)
        expect(admin, f'/deathprobe gear {VICTIM} {weapon} {armor} {absorb}', 'DP-GEAR=')
        time.sleep(max(0, next_hit - time.monotonic()))
        if charged:
            assert wait_until(lambda: report()['reset'].endswith('/1.0'), 5), report()

    def attack(rejected=False, twice=False, sound=1245, impulse=0.4):
        nonlocal next_hit
        start, source = len(victim.packets), len(admin.packets)
        for _ in range(2 if twice else 1):
            admin.send(0x19, fp.vi(victim.entity_id) + fp.vi(1) + b'\x00')
        if rejected:
            assert wait_until(lambda: report()['damage'].startswith('1/1/'), 5), report()
            time.sleep(.12)
        else:
            receive(victim, 0x29, start)
            next_hit = time.monotonic() + .64
        data = report()
        assert data['damage'] == '1/1/' + ADMIN, data
        assert data['cause'] == str(not rejected).lower(), data
        frames = [(pid, body) for pid, body, _ in victim.packets[start:]
                  if pid in (0x19, 0x29, 0x63) and fp.read_vi(body)[0] == victim.entity_id]
        sounds = [entry[0] for entry in decode_sound_events(victim.packets, start)
                  if entry[0] in (1242, 1245, 1247, 1252)]
        if rejected:
            assert not frames and not sounds, (frames, sounds, data)
            assert data['wear'] == '0/0' and data['reset'].startswith('0/-1.0/'), data
        else:
            assert sorted(pid for pid, _ in frames) == [0x19, 0x29, 0x63], (frames, data)
            assert sorted(sounds) == [sound, 1252], (sounds, data)
            assert data['reset'].startswith('1/'), data
            # Decode the wire LpVec3 rather than trusting a server log.
            packet = next(body for pid, body in frames if pid == 0x63)
            _, off = fp.read_vi(packet)
            vec = packet[off:]
            assert len(vec) >= 6, vec
            bits = int.from_bytes(vec[:2], 'little') | int.from_bytes(vec[2:6], 'big') << 16
            scale = bits & 3
            if bits & 4:
                scale |= fp.read_vi(vec, 6)[0] << 2
            vx = (((bits >> 3 & 32767) / 16383) - 1) * scale
            assert abs(vx - impulse) < .0002, (vx, impulse, data)
        return data, start, source

    def values(data, original, base, armor, resistance, magic, absorbed, final, hp, left=0, crit=False):
        expected = [original, base, armor, resistance, magic, absorbed, final, hp, left]
        actual = list(map(float, (data['hit'] + '/' + data['hp']).split('/')))
        assert len(actual) == len(expected)
        assert all(math.isclose(a, b, abs_tol=.00001) for a, b in zip(actual, expected)), (expected, data)
        assert data['crit'] == str(crit).lower(), data

    gear('sharp', 'protect', 5, 'deny')
    expect(admin, f'/deathprobe injure {VICTIM} empty', 'DP-INJURE=20.0')
    assert report()['damage'] == '0/0/-'
    result, _, _ = attack(rejected=True)
    assert result['armor'] == '0/0/0/0/' and result['hand'] == 'DIAMOND_SWORD/1/0', result
    values(result, 10, 10, -7, 0, -1.92, -1.08, 0, 20, 5)
    gear('sharp', 'protect', 5, 'zero')
    result, _, _ = attack(rejected=True)
    values(result, 10, 0, 0, 0, 0, 0, 0, 20, 5)
    print('PASS zero Bukkit damage, cancelled melee and zero edits leave armor, absorption and cooldown untouched')

    gear('sharp', 'protect', action='keep-speed')
    expect(admin, '/deathprobe speed slow', 'DP-SPEED=1.0/1.0')
    result, start, source = attack(twice=True)
    values(result, 10, 10, -7, 0, -1.92, 0, 1.08, 18.92)
    assert result['wear'] == '5/9' and result['armor'] == '2/2/2/2/', result
    assert result['hand'] == 'DIAMOND_SWORD/1/1' and result['reset'] == '1/1.0/1.0', result
    assert 0x12 in pids_since(victim, start) and 0x12 in pids_since(admin, source)
    print('PASS sharpness, diamond toughness, protection, durability, both inventory syncs and cancelled reset')

    gear(absorb=20)
    result, _, _ = attack(twice=True)
    values(result, 7, 7, 0, 0, 0, -7, 0, 20, 13)
    assert result['wear'] == '1/1' and result['reset'] == '1/1.0/0.0', result
    expect(admin, '/deathprobe food ' + VICTIM, 'exhaust=1/ATTACK')
    gear(charged=False)
    expect(admin, '/deathprobe speed reset', 'DP-SPEED=0.0/0.0')
    result, _, _ = attack(sound=1247)
    values(result, 1.4, 1.4, 0, 0, 0, 0, 1.4, 18.6)
    expect(admin, '/deathprobe speed normal', 'DP-SPEED=')
    print('PASS fully absorbed hit consumes once, immunity and cooldown survive zero HP loss, weak attack audio')

    gear('sharp', 'protect', action='edit')
    result, _, _ = attack()
    values(result, 10, 8, -5.76, 0, -1.4336, 0, .8064, 19.1936)
    gear('mace', 'diamond', action='keep-gear')
    result, _, _ = attack()
    values(result, 6, 6, -1.776, 0, 0, 0, 4.224, 15.776)
    assert result['wear'] == '5/5' and result['armor'] == '0/0/0/0/' and result['hand'] == 'MACE/1/0', result
    gear('axe', 'diamond', action='ignore-armor')
    result, _, _ = attack()
    values(result, 9, 9, 0, 0, 0, 0, 9, 11)
    assert result['wear'] == '5/10' and result['hand'] == 'IRON_AXE/1/2', result
    print('PASS damage edits recalculate modifiers, breach, per-modifier override and cancelled durability')

    gear(action='wear')
    result, _, _ = attack()
    assert result['hand'] == 'DIAMOND_SWORD/1/4', result
    gear('break')
    result, _, _ = attack()
    assert result['hand'] == '-' and result['broken'] == '1/DIAMOND_SWORD', result
    gear(action='swap')
    result, _, _ = attack()
    assert result['hand'] == 'APPLE/1/0' and result['broken'] == '0/-', result
    gear('eternal')
    result, _, _ = attack()
    assert result['hand'] == 'DIAMOND_SWORD/1/0' and result['wear'] == '0/0', result
    print('PASS edited wear, exact break event, listener replacement and unbreakable gear')

    gear('push', 'netherite')
    result, _, _ = attack(impulse=.84)
    values(result, 7, 7, -5.208, 0, 0, 0, 1.792, 18.208)
    gear('spear')
    expect(admin, f'/effect give {ADMIN} strength 60 0', 'Applied effect')
    expect(admin, f'/effect give {VICTIM} resistance 60 1', 'Applied effect')
    result, _, _ = attack()
    values(result, 7, 7, 0, -2.8, 0, 0, 4.2, 15.8)
    expect(admin, f'/effect clear {ADMIN}', 'Removed every effect')
    expect(admin, f'/effect clear {VICTIM}', 'Removed every effect')
    print('PASS netherite and knockback LpVec3, spear stats, strength and resistance effects')

    def descend():
        for y in (-56.1, -56.6):
            admin.send(0x1D, struct.pack('>dddB', .5, y, .5, 0))
            time.sleep(.18)

    gear('sharp')
    descend()
    result, _, _ = attack(sound=1242)
    values(result, 13.5, 13.5, 0, 0, 0, 0, 13.5, 6.5, crit=True)
    gear('sharp')
    expect(admin, f'/effect give {ADMIN} blindness 60 0', 'Applied effect')
    descend()
    result, _, _ = attack()
    values(result, 10, 10, 0, 0, 0, 0, 10, 10)
    admin.move(.5, -59, .5)
    print('PASS descending critical, unscaled sharpness bonus, critical sound and blindness suppression')


def check_combat(admin, victim, observer):
    expect(admin, '/gamerule doMobSpawning false', 'doMobSpawning is now set to: false')
    expect(admin, '/gamerule doImmediateRespawn false', 'doImmediateRespawn is now set to: false')
    expect(admin, '/gamerule naturalRegeneration false', 'naturalRegeneration is now set to: false')
    expect(admin, '/gamerule pvp true', 'pvp is now set to: true')
    for player in (admin, victim):
        expect(admin, '/gamemode survival ' + player.name, 'Survival')
        expect(admin, '/clear ' + player.name, 'Cleared')
    change_dimension(admin, victim, 'the_end', 68)
    expect(admin, f'/tp {ADMIN} 0.5 68 0.5', 'Teleported')
    expect(admin, f'/deathprobe food {VICTIM} 4 20 5 0 10 80 80', 'DP-FOOD 4.0/20/5.0')

    def attacks(bot, start):
        return [pid for pid, body, _ in bot.packets[start:]
                if pid in (0x19, 0x29, 0x63) and fp.read_vi(body)[0] == victim.entity_id]

    def sounds(bot, start):
        return [sound[0] for sound in decode_sound_events(bot.packets, start)
                if sound[0] in (1245, 1252)]

    def hit():
        admin.send(0x19, fp.vi(victim.entity_id) + fp.vi(1) + b'\x00')

    def rejected(events=0):
        start = len(victim.packets)
        hit()
        time.sleep(0.45)
        state(admin, VICTIM, 'hp=4.0')
        counters(admin, f'damage={events}/', 'death=0/0/-',
                 f'attack={events}/' + (ADMIN if events else '-'), 'killer=-')
        assert not attacks(victim, start) and not sounds(victim, start), (
            attacks(victim, start), sounds(victim, start))
        assert 0x42 not in pids_since(victim, start)

    mode(admin, 'default')
    rejected()
    change_dimension(admin, admin, 'the_end', 68)
    expect(admin, '/gamerule pvp false', 'pvp is now set to: false')
    rejected()
    expect(admin, '/gamerule pvp true', 'pvp is now set to: true')
    expect(admin, '/gamemode creative ' + VICTIM, 'Creative')
    rejected()
    expect(admin, '/gamemode spectator ' + VICTIM, 'Spectator')
    rejected()
    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    expect(admin, '/gamemode spectator ' + ADMIN, 'Spectator')
    rejected()
    expect(admin, '/gamemode survival ' + ADMIN, 'Survival')
    print('PASS same coordinates across dimensions, disabled PvP, creative targets and spectator gates precede damage listeners')

    mode(admin, 'immune-during-hit')
    rejected(1)
    expect(admin, f'/deathprobe flight {VICTIM} state', 'mode=CREATIVE')
    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    print('PASS becoming creative inside a damage listener vetoes settlement before health and feedback')

    mode(admin, 'deny')
    rejected(1)
    expect(admin, '/deathprobe food ' + VICTIM, 'exhaust=0/-')
    print('PASS cancelled PvP leaves health, hunger, knockback, sounds and damage packets untouched')

    mode(admin, 'adjust')
    start, other = len(victim.packets), len(observer.packets)
    hit()
    hit()  # Damage invulnerability must prevent a second event even within one batch.
    assert wait_until(lambda: 2.0 in decode_set_health(victim.packets, start), 5), (
        attacks(victim, start), decode_set_health(victim.packets, start))
    state(admin, VICTIM, 'hp=2.0')
    counters(admin, 'damage=1/player_attack death=0/0/-', 'attack=1/' + ADMIN)
    assert sorted(attacks(victim, start)) == [0x19, 0x29, 0x63], attacks(victim, start)
    assert sorted(sounds(victim, start)) == [1245, 1252], sounds(victim, start)
    expect(admin, '/deathprobe food ' + VICTIM, 'exhaust=2/ATTACK')
    time.sleep(0.75)
    hit()
    receive(victim, 0x42, start)
    counters(admin, 'damage=2/player_attack death=1/1/player_attack',
             'attack=2/' + ADMIN, 'killer=' + ADMIN)
    assert not attacks(observer, other) and not sounds(observer, other)
    print('PASS edited PvP damage, immunity, exact killer/source identity and dimension-local feedback')

    respawn(victim)
    change_dimension(admin, admin, 'overworld', 68)
    expect(admin, f'/deathprobe food {VICTIM} 6 20 5 0 10 80 80', 'DP-FOOD 6.0/20/5.0')
    mode(admin, 'deny')
    for variant in ('generic', 'source', 'entity'):
        expect(admin, f'/deathprobe injure {VICTIM} {variant}', 'DP-INJURE=6.0')
    counters(admin, 'damage=3/player_attack death=0/0/-', 'attack=1/' + ADMIN)
    mode(admin, 'adjust')
    expect(admin, f'/deathprobe injure {VICTIM} generic', 'DP-INJURE=4.0')
    counters(admin, 'damage=1/generic')
    expect(admin, f'/deathprobe injure {VICTIM} source', 'DP-INJURE=2.0')
    counters(admin, 'damage=2/fall')
    start = len(victim.packets)
    expect(admin, f'/deathprobe injure {VICTIM} entity', 'DP-INJURE=0.0')
    receive(victim, 0x42, start)
    counters(admin, 'damage=3/player_attack death=1/1/player_attack',
             'attack=1/' + ADMIN, 'killer=' + ADMIN)
    respawn(victim)
    mode(admin, 'zero')
    expect(admin, f'/deathprobe injure {VICTIM} entity', 'DP-INJURE=19.0')
    start = len(victim.packets)
    expect(admin, f'/deathprobe injure {VICTIM} zero', 'DP-INJURE=0.0')
    receive(victim, 0x42, start)
    counters(admin, 'damage=1/player_attack death=1/1/generic', 'killer=-')
    print('PASS Bukkit damage overloads and direct health writes preserve or clear attribution')



def check_food(admin, victim):
    expect(admin, '/gamerule doMobSpawning false', 'doMobSpawning is now set to: false')
    expect(admin, '/gamemode survival ' + VICTIM, 'Survival')
    expect(admin, '/gamerule naturalRegeneration', 'currently set to: true')
    expect(admin, '/gamerule minecraft:natural_health_regeneration', 'currently set to: true')
    expect(admin, '/gamerule naturalRegeneration off', 'Expected true or false')
    expect(victim, '/gamerule naturalRegeneration false', 'do not have permission')
    expect(admin, '/clear ' + VICTIM, 'Cleared')

    def food(*parts, set_to=''):
        text = expect(admin, '/deathprobe food ' + VICTIM + set_to, 'DP-FOOD')
        for key in (*parts, 'thread=true'):
            assert key in text, (key, text)
        return text

    def health(target, start, timeout=4):
        assert wait_until(lambda: target in decode_set_health(victim.packets, start), timeout), (
            target, decode_set_health(victim.packets, start), texts_since(victim, start))

    def eat(seq):
        start = len(victim.packets)
        victim.send(0x40, fp.vi(0) + fp.vi(seq) + struct.pack('>ff', 0, 0))
        receive(victim, 0x22, start)
        receive(victim, 0x66, start)
        return start

    # A single point of damage at full food costs six exhaustion. One point
    # of saturation is spent on the next tick, leaving two exhaustion.
    mode(admin, 'default')
    food('rates=10/80/80')
    start = len(victim.packets)
    food(set_to=' 19 20 6 0 10 80 80')
    health(20, start)
    time.sleep(0.18)
    food('DP-FOOD 20.0/20/5.0/2.0', 'heal=1/0', 'exhaust=1/REGEN')
    start = len(victim.packets)
    food(set_to=' 19 18 0 0 10 3 80')
    health(20, start)
    time.sleep(0.18)
    food('DP-FOOD 20.0/17/0.0/2.0', 'heal=1/1', 'hunger=1')
    print('PASS saturated and slow regeneration, exhaustion, hunger cost and configurable delays')

    mode(admin, 'deny-healing')
    food(set_to=' 18 20 6 0 2 80 80')
    time.sleep(0.45)
    line = food('DP-FOOD 18.0/20/6.0/0.0')
    assert 'heal=0/0' not in line and 'exhaust=0/' not in line, line
    mode(admin, 'edit-healing')
    time.sleep(0.45)
    food('DP-FOOD 20.0/20/5.0/1.0', 'heal=1/0', 'exhaust=1/REGEN')
    mode(admin, 'default')
    expect(admin, '/gamerule minecraft:natural_health_regeneration false', 'is now set to: false')
    food(set_to=' 15 20 6 0 2 3 80')
    time.sleep(0.45)
    food('DP-FOOD 15.0/20/6.0/0.0', 'heal=0/0', 'exhaust=0/')
    expect(admin, '/gamerule naturalRegeneration', 'currently set to: false')
    print('PASS primary-thread heal/exhaustion cancellation and edits, both gamerule names')

    mode(admin, 'deny-food')
    food(set_to=' 20 12 0 5 10 80 80')
    time.sleep(0.15)
    food('DP-FOOD 20.0/12/0.0/1.0', 'hunger=1')
    expect(admin, f'/item replace entity {VICTIM} mainhand with apple 3', 'with 3 apple')
    eat(1)
    food('DP-FOOD 20.0/12/0.0/1.0', 'meals=1/APPLE/1/0/16')
    state(admin, VICTIM, 'main=APPLE/2/0')
    mode(admin, 'edit-food')
    eat(2)
    food('DP-FOOD 20.0/14/2.4/1.0', 'meals=1/APPLE/1/0/16')
    state(admin, VICTIM, 'main=APPLE/1/0')
    food(set_to=' 20 20 2 1 10 80 80')
    start = len(victim.packets)
    victim.send(0x40, fp.vi(0) + fp.vi(3) + struct.pack('>ff', 0, 0))
    time.sleep(0.3)
    state(admin, VICTIM, 'main=APPLE/1/0')
    assert 0x22 not in pids_since(victim, start)
    print('PASS food-change listeners, real component saturation, item count and full-bar rejection')

    # The fixture is Easy. Starting just above each floor makes an extra
    # starvation hit visible, regardless of the number of ticks in the wait.
    mode(admin, 'default')
    start = len(victim.packets)
    food(set_to=' 11 0 0 0 10 80 3')
    health(10, start)
    time.sleep(0.4)
    food('DP-FOOD 10.0/0/0.0/0.0')
    counters(admin, 'damage=1/starve')
    assert 0x19 in pids_since(victim, start)
    expect(admin, '/difficulty normal', 'has been set to Normal')
    start = len(victim.packets)
    health(1, start, 7)
    time.sleep(0.3)
    food('DP-FOOD 1.0/0/0.0/0.0')
    mode(admin, 'deny')
    expect(admin, '/difficulty hard', 'has been set to Hard')
    time.sleep(0.4)
    food('DP-FOOD 1.0/0/0.0/0.0')
    assert 'damage=0/' not in counters(admin, 'death=0/0/-')
    start = len(victim.packets)
    mode(admin, 'default')
    receive(victim, 0x42, start)
    counters(admin, 'damage=1/starve', 'death=1/1/starve')
    respawn(victim)
    food('DP-FOOD 20.0/20/5.0/0.0')
    expect(admin, '/difficulty peaceful', 'has been set to Peaceful')
    food(set_to=' 5 0 0 0 10 80 2')
    time.sleep(0.5)
    food('DP-FOOD 5.0/0/0.0/0.0')
    expect(admin, '/gamerule naturalRegeneration true', 'is now set to: true')
    start = len(victim.packets)
    health(6, start)
    print('PASS starvation damage, cancellation, Easy/Normal/Hard thresholds and Peaceful recovery')


def run(out, args):
    ops = [{'uuid': str(uuid.UUID(bytes=fp.offline_uuid(ADMIN))), 'name': ADMIN, 'level': 4,
            'bypassesPlayerLimit': False}]
    (out / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
    fixture = args.world_dir.resolve()
    for directory in ('region', 'data'):
        shutil.copytree(fixture / directory, out / 'world' / directory)
    shutil.copyfile(fixture / 'level.dat', out / 'world/level.dat')
    if args.crossbow:
        from crossbow_checks import check_crossbows
        shutil.copyfile(out / 'tools/CrossbowProbe.jar', out / 'plugins/CrossbowProbe.jar')
        check_crossbows(out, args)
        return
    if args.pearls:
        from pearl_checks import check_pearls
        shutil.copyfile(out / 'tools/PearlProbe.jar', out / 'plugins/PearlProbe.jar')
        check_pearls(out, args)
        return
    if args.farm:
        from farm_checks import check_farm
        shutil.copyfile(out / 'tools/FarmProbe.jar', out / 'plugins/FarmProbe.jar')
        check_farm(out, args)
        return
    if args.hatching:
        from hatch_checks import check_hatching
        shutil.copyfile(out / 'tools/HatchProbe.jar', out / 'plugins/HatchProbe.jar')
        check_hatching(out, args)
        return
    if args.bottles:
        from bottle_checks import check_bottles
        shutil.copyfile(out / 'tools/BottleProbe.jar', out / 'plugins/BottleProbe.jar')
        check_bottles(out, args)
        return
    if args.spectral:
        from spectral_checks import check_spectral
        shutil.copyfile(out / 'tools/SpectralProbe.jar', out / 'plugins/SpectralProbe.jar')
        check_spectral(out, args)
        return
    if args.arrows:
        from arrow_checks import check_arrows
        shutil.copyfile(out / 'tools/ArrowProbe.jar', out / 'plugins/ArrowProbe.jar')
        check_arrows(out, args)
        return
    if args.bed_placement:
        check_bed_placement(out, args)
        return
    if args.beds:
        check_beds(out, args)
        return
    if args.respawn_points:
        check_points(out, args)
        return
    if args.owners:
        check_owned_drops(out, args)
        return
    if args.storage:
        check_storage(out, args)
        return
    if args.query_cost:
        shutil.copyfile(out / 'tools/MobApiProbe.jar', out / 'plugins/MobApiProbe.jar')
        check_query_cost(out, args)
        return
    if args.orb_api:
        shutil.copyfile(out / 'tools/MobApiProbe.jar', out / 'plugins/MobApiProbe.jar')
        check_orb_api(out, args)
        return
    if args.orb_grid:
        check_orb_grid(out, args)
        return
    if args.orb_storage:
        check_orb_storage(out, args)
        return
    if args.damage_rules:
        with server(out, args, 'damage-rules') as (admin, join):
            check_damage_rules(admin, join(VICTIM))
        return
    if args.mob_storage:
        check_mob_storage(out, args)
        return
    if args.mob_worlds:
        with server(out, args, 'mob-worlds') as (admin, join):
            check_mob_worlds(admin, join(VICTIM))
        return
    if args.ability_storage:
        check_ability_storage(out, args)
        return
    if args.swim:
        shutil.copyfile(out / 'tools/SwimProbe.jar', out / 'plugins/SwimProbe.jar')
        with server(out, args, 'swim') as (admin, join):
            check_swim(admin, join(VICTIM), join)
        return
    if args.sleep:
        check_sleep(out, args)
        return
    if args.landing:
        with server(out, args, 'landing') as (admin, join):
            check_landing(admin, join(VICTIM))
        return
    if args.glide:
        with server(out, args, 'glide') as (admin, join):
            check_glide(admin, join(VICTIM), join)
        check_glide_storage(out, args)
        return
    if args.flight:
        with server(out, args, 'flight') as (admin, join):
            check_flight(admin, join(VICTIM))
        return
    if args.movement:
        with server(out, args, 'movement') as (admin, join):
            check_movement(admin, join(VICTIM), join)
        return
    if args.player_views:
        shutil.copyfile(out / 'tools/VisibilityOwnerProbe.jar', out / 'plugins/VisibilityOwnerProbe.jar')
        with server(out, args, 'player-views') as (admin, join):
            check_player_views(admin, join)
        return
    if args.item_lifecycle:
        check_item_lifecycle(out, args)
        return
    if args.pickup_events:
        with server(out, args, 'pickup-events') as (admin, join):
            check_pickup_events(admin, join(VICTIM))
        return
    if args.item_views:
        with server(out, args, 'item-views') as (admin, join):
            check_item_views(admin, join(VICTIM), join)
        return
    if args.knockback:
        shutil.copyfile(out / 'tools/KnockbackProbe.jar', out / 'plugins/KnockbackProbe.jar')
        with server(out, args, 'knockback') as (admin, join):
            check_knockback(admin, join(VICTIM))
        return
    if args.mob_api:
        shutil.copyfile(out / 'tools/MobApiProbe.jar', out / 'plugins/MobApiProbe.jar')
        with server(out, args, 'mob-api') as (admin, join):
            check_mob_api(admin, join(VICTIM))
        return
    if args.mob_combat:
        with server(out, args, 'mob-combat') as (admin, join):
            check_mob_combat(admin, join(VICTIM))
        return
    if args.mob_views:
        with server(out, args, 'mob-views') as (admin, join):
            check_mob_views(admin, join(VICTIM))
        return
    if args.mob_death:
        check_mob_death(out, args)
        return
    if args.hunt:
        with server(out, args, 'hunt') as (admin, join):
            check_hunt(admin)
        return
    if args.defense:
        with server(out, args, 'defense') as (admin, join):
            check_defense(admin, join(VICTIM))
        return
    if args.hands:
        with server(out, args, 'hands') as (admin, join):
            check_hands(admin, join(VICTIM))
        return
    if args.teleport:
        with server(out, args, 'teleport') as (admin, join):
            check_teleport(admin, join(VICTIM), join)
        return
    if args.consume:
        with server(out, args, 'consume') as (admin, join):
            check_consume(admin, join(VICTIM), join)
        return
    if args.shield:
        with server(out, args, 'shield') as (admin, join):
            check_shield(admin, join(VICTIM), join)
        return
    if args.melee:
        with server(out, args, 'melee') as (admin, join):
            check_melee(admin, join(VICTIM))
        return
    if args.combat:
        with server(out, args, 'combat') as (admin, join):
            check_combat(admin, join(VICTIM), join('DeathWatcher'))
        return
    if args.food:
        with server(out, args, 'food') as (admin, join):
            check_food(admin, join(VICTIM))
        return
    if args.dimensions:
        with server(out, args, 'dimensions') as (admin, join):
            check_dimensions(admin, join(VICTIM), join)
        return
    with server(out, args, 'first') as (admin, join):
        victim = join(VICTIM)
        check_death(admin, victim)
        check_flags(admin, victim)
        check_respawn(admin, victim)
        prepare_restart(admin, victim)
    admin_data = out / 'world/playerdata' / (str(uuid.UUID(bytes=fp.offline_uuid(ADMIN))) + '.dat')
    saved_player = gzip.decompress(admin_data.read_bytes())
    for name, tag, value in [('foodLevel', 3, struct.pack('>i', 13)),
                             ('foodSaturationLevel', 5, struct.pack('>f', 2.75)),
                             ('foodExhaustionLevel', 5, struct.pack('>f', 1.5)),
                             ('foodTickTimer', 3, struct.pack('>i', 0))]:
        key = struct.pack('>BH', tag, len(name)) + name.encode() + value
        assert saved_player.count(key) == 1, (name, saved_player.count(key))
    saved_world = gzip.decompress((out / 'world/level.dat').read_bytes())
    assert b'minecraft:natural_health_regeneration\x00' in saved_world
    data = out / 'world/experience-orbs.dat'
    assert data.is_file() and struct.unpack('>I', data.read_bytes()[8:12])[0] == 3
    with server(out, args, 'restart') as (admin, join):
        check_restart(admin)
        victim = join(VICTIM)
        receive(victim, 0x42, 0)
        counters(admin, 'death=0/0/-')
        respawn(victim)
        counters(admin, 'respawns=1')
        print('PASS dead reconnect only restores the screen, no duplicate event or reward')
    assert struct.unpack('>I', data.read_bytes()[8:12])[0] == 0


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, default=ROOT / 'build/native/msvc-x64-rel/mcchajian_host.exe')
    parser.add_argument('--classes', type=Path, default=ROOT / 'java/rt/build/classes')
    parser.add_argument('--demo', type=Path, default=ROOT / 'java/demo/build/classes')
    parser.add_argument('--world-dir', type=Path, default=ROOT / 'fixtures/world-20261209')
    parser.add_argument('--out', type=Path, default=ROOT / 'build')
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--all', action='store_true', help='Run all scenarios with one plugin compilation')
    group.add_argument('--dimensions', action='store_true', help='Exercise dimension switching in a fresh world')
    group.add_argument('--storage', action='store_true', help='Exercise item restarts and malformed files')
    group.add_argument('--owners', action='store_true', help='Exercise owned drops, merging and pickup across restart')
    group.add_argument('--respawn-points', action='store_true', help='Exercise personal spawn points, API and migration')
    group.add_argument('--beds', action='store_true', help='Exercise bed selection, anchor charging and spawn events')
    group.add_argument('--bed-placement', action='store_true', help='Exercise two-block bed transactions and cancellation')
    group.add_argument('--orb-storage', action='store_true', help='Exercise orb migration, attribution and corruption')
    group.add_argument('--query-cost', action='store_true', help='Measure typed queries in a live loaded world')
    parser.add_argument('--query-kind', choices=('typed', 'bounded'), default='typed')
    parser.add_argument('--query-orbs', type=int, default=4096, help='Loaded XP orbs for --query-cost, 0..4096')
    group.add_argument('--orb-api', action='store_true', help='Exercise live Bukkit XP orbs and pickup callbacks')
    group.add_argument('--orb-grid', action='store_true', help='Exercise XP visibility for moving clients')
    group.add_argument('--food', action='store_true', help='Exercise hunger, regeneration and starvation')
    group.add_argument('--knockback', action='store_true', help='Exercise ordered Bukkit/Paper knockback and physical impulses')
    group.add_argument('--mob-combat', action='store_true', help='Exercise hostile AI sight, cooldown and shield interactions')
    group.add_argument('--mob-api', action='store_true', help='Exercise Bukkit native mob handles, queries and trackers')
    group.add_argument('--mob-storage', action='store_true', help='Exercise per-dimension mob saves and recovery')
    group.add_argument('--mob-worlds', action='store_true', help='Exercise mob visibility, aggro and melee across worlds')
    group.add_argument('--ability-storage', action='store_true', help='Check live reconnect, first flight packet and named abilities NBT')
    group.add_argument('--swim', action='store_true', help='Check swimming, signed air, fluid contact, events and drowning')
    group.add_argument('--sleep', action='store_true', help='Check bed occupancy, events, night skip, player cleanup and persistence')
    group.add_argument('--landing', action='store_true', help='Check landing distances, attributes, glide speed, support and vetoes')
    group.add_argument('--glide', action='store_true', help='Check elytra equipment, glide events, pose and durability')
    group.add_argument('--flight', action='store_true', help='Check switcher permissions, flight events, speeds and fall damage')
    group.add_argument('--movement', action='store_true', help='Check input, crouch, sprint, cancellation and pose metadata')
    group.add_argument('--player-views', action='store_true', help='Check player and equipment visibility, hide/show and respawns')
    group.add_argument('--item-lifecycle', action='store_true', help='Exercise item merges, limits, expiry and restart')
    group.add_argument('--pickup-events', action='store_true', help='Exercise pickup ordering, vetoes, inventory and visuals')
    group.add_argument('--item-views', action='store_true', help='Exercise item tracking, metadata and screen changes')
    group.add_argument('--mob-views', action='store_true', help='Exercise mob visibility at moving chunk boundaries')
    group.add_argument('--mob-death', action='store_true', help='Exercise mob death, drops, XP, reload and capacity')
    group.add_argument('--hunt', action='store_true', help='Exercise player hits on mobs and combat events')
    group.add_argument('--defense', action='store_true', help='Exercise incoming damage, absorption hearts and mob events')
    group.add_argument('--hands', action='store_true', help='Exercise hotbar, air use, swaps and staged player drops')
    group.add_argument('--teleport', action='store_true', help='Exercise Bukkit teleport events, redirects and async transfers')
    group.add_argument('--consume', action='store_true', help='Exercise timed use, cancellation and remainders')
    group.add_argument('--crossbow', action='store_true', help='Exercise charge, Multishot, Piercing and restart')
    group.add_argument('--pearls', action='store_true', help='Exercise pearl impacts, cost, transfer and lifecycle')
    group.add_argument('--arrow-grid', action='store_true', help='Test overlapping collectors on a 24-player signed chunk seam')
    group.add_argument('--farm', action='store_true', help='Natural and command spawns, cancellation and reload')
    group.add_argument('--hatching', action='store_true', help='Snowballs and egg impacts, hatching, variants, growth and restart')
    group.add_argument('--bottles', action='store_true', help='Experience bottle impacts, events, capacity and restart')
    group.add_argument('--spectral', action='store_true', help='Exercise spectral arrows, glowing metadata, events and restart')
    group.add_argument('--arrows', action='store_true', help='Verify bow draw, arrows, combat and restart')
    group.add_argument('--shield', action='store_true', help='Exercise shields, hand state, cooldowns and Paper events')
    group.add_argument('--melee', action='store_true', help='Exercise melee equipment, damage and cooldown')
    group.add_argument('--combat', action='store_true', help='Exercise cancellable melee, worlds and attribution')
    group.add_argument('--damage-rules', action='store_true', help='Exercise typed damage rules, commands and API')
    args = parser.parse_args()
    if args.arrow_grid:
        args.arrows = True
    if not 0 <= args.query_orbs <= 4096:
        parser.error('--query-orbs must be between 0 and 4096')
    args.out.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix='player-death-', dir=args.out.resolve()))
    print('Disposable world and host logs:', out, flush=True)
    compile_plugin(out, args.classes, args.demo, glide=args.glide or args.all,
                   crossbow=args.crossbow or args.all, all_checks=args.all)
    if args.all:
        for scenario in ('storage', 'respawn_points', 'beds', 'bed_placement', 'default', 'combat', 'melee', 'shield', 'arrows', 'pearls', 'crossbow', 'spectral', 'bottles', 'hatching', 'farm', 'consume', 'teleport', 'hands', 'defense', 'hunt',
                         'mob_worlds', 'mob_combat', 'knockback', 'mob_api', 'mob_views', 'item_views', 'pickup_events', 'item_lifecycle', 'player_views', 'movement', 'flight', 'ability_storage', 'glide', 'landing', 'sleep', 'swim', 'mob_storage', 'mob_death',
                         'damage_rules', 'food', 'dimensions', 'orb_storage', 'orb_api', 'orb_grid', 'owners'):
            child = out / scenario.replace('_', '-')
            print('Scenario', child.name, flush=True)
            for part in ('plugins', 'tools'):
                shutil.copytree(out / part, child / part)
            variant = argparse.Namespace(**vars(args))
            if scenario != 'default':
                setattr(variant, scenario, True)
            run(child, variant)
    else:
        run(out, args)
