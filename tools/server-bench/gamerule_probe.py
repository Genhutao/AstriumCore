#!/usr/bin/env python3
"""Verify Paper's game rules, registry, live fire ticking and save/restart over protocol 774."""
from __future__ import annotations

import gzip
import os
from pathlib import Path
import re
import subprocess
import time

from paper_probe_host import arguments, command, compile_plugin, server, stage
from worldgen_probe import leveldat_raw, nbt_decode

ADMIN = 'RuleAdmin'
PLUGIN = Path(__file__).with_name('gamerule-probe')
RADIUS = 'fire_spread_radius_around_player'


def require(condition, detail):
    if not condition:
        raise AssertionError(detail)


def disk(out, expected):
    rules = nbt_decode(leveldat_raw(out / 'world'))['Data']['game_rules']
    actual = rules['minecraft:' + RADIUS]
    require(actual == expected, (actual, expected))
    print('[rules] level.dat radius', actual, 'PASS', flush=True)


def state(bot):
    reply = command(bot, '/ruleprobe state', 'RULE STATE ')
    pair = re.search(rb'RULE STATE (\d+) ([\d.]+)', reply)
    require(pair is not None, reply)
    return int(pair.group(1)), float(pair.group(2))


def advance(bot, ticks):
    start, hp = state(bot)
    deadline = time.monotonic() + 20 + ticks * 0.12
    current = start
    while current < start + ticks and time.monotonic() < deadline:
        time.sleep(min(0.5, (start + ticks - current) * 0.05))
        current, hp = state(bot)
    require(current >= start + ticks, ('tick progress', current, start, ticks))
    return hp


def conversion(bot):
    def setblock(x, y, z, data):
        command(bot, f'/setblock {x} {y} {z} {data}', f'Changed the block at {x}, {y}, {z}')

    for fluid, z, enabled, expected in [('water', 2, 'false', 1), ('water', 6, 'true', 0),
                                        ('lava', 10, 'false', 2), ('lava', 14, 'true', 0)]:
        command(bot, f'/gamerule {fluid}_source_conversion {enabled}', 'is now set to: ' + enabled)
        command(bot, f'/fill 13 96 {z-1} 17 98 {z+1} stone', 'Successfully filled')
        command(bot, f'/fill 14 97 {z} 16 97 {z} air', 'Successfully filled')
        for x in (14, 16):
            setblock(x, 97, z, fluid)
        advance(bot, 38 if fluid == 'lava' else 10)
        command(bot, f'/execute if block 15 97 {z} {fluid}[level={expected}]', 'Test passed, count: 1')
        print('[rules]', fluid, 'conversion', enabled, 'PASS', flush=True)


def freeze(bot):
    command(bot, '/gamerule naturalRegeneration false', 'is now set to: false')
    command(bot, '/gamerule freezeDamage false', 'is now set to: false')
    command(bot, '/setblock 3 99 3 stone', 'Changed the block')
    command(bot, '/setblock 3 100 3 powder_snow', 'Changed the block')
    command(bot, f'/tp {ADMIN} 3 100 3', 'Teleported ' + ADMIN)
    command(bot, '/gamemode survival', 'Survival')
    require(advance(bot, 155) == 20, 'disabled freeze damaged player')
    command(bot, '/ruleprobe wear', 'RULE BOOTS wear')
    advance(bot, 5)
    command(bot, '/gamerule minecraft:freeze_damage true', 'is now set to: true')
    require(advance(bot, 152) == 20, 'leather protection failed')
    command(bot, '/ruleprobe remove', 'RULE BOOTS remove')
    require(advance(bot, 155) < 20, 'powder snow failed to damage an unprotected player')
    command(bot, '/gamemode creative', 'Creative')
    command(bot, f'/tp {ADMIN} 8 100 8', 'Teleported ' + ADMIN)
    print('[rules] powder snow damage toggle, leather insulation and removal PASS', flush=True)


def exercise(bot):
    def expect(line, text):
        return command(bot, line, text)

    def rule(name, value=None):
        if value is None:
            return expect('/gamerule ' + name, name + ' is currently set to: ')
        return expect(f'/gamerule {name} {value}', f'Gamerule {name} is now set to: {value}')

    def block(value):
        return expect('/ruleprobe block', 'RULE BLOCK ' + value)

    def wait_air():
        deadline = time.monotonic() + 7
        while time.monotonic() < deadline:
            if b'RULE BLOCK AIR' in expect('/ruleprobe block', 'RULE BLOCK '):
                return
            time.sleep(0.08)
        raise AssertionError('existing fire did not resume')

    def fire():
        expect('/setblock 10 100 10 fire[age=15]', 'Changed the block at 10, 100, 10')

    expect('/ruleprobe api', 'RULE API PASS entries=')
    expect('/ruleprobe read', 'RULE READ 17 true false')
    print('[rules] Paper registry, projections and physical limits PASS', flush=True)
    for name, value in [('advance_weather', 'false'), ('spawn_mobs', 'false'),
                        ('mob_drops', 'false'), ('random_tick_speed', '7')]:
        rule('minecraft:' + name, value)
    for alias, expected in [('doWeatherCycle', 'false'), ('doMobSpawning', 'false'),
                            ('doMobLoot', 'false'), ('randomTickSpeed', '7')]:
        expect('/gamerule ' + alias, f'{alias} is currently set to: {expected}')
    for invalid in ('-2', '2147483648', 'true', '2.5'):
        expect(f'/gamerule {RADIUS} {invalid}', 'Invalid value for gamerule')
    expect('/ruleprobe read', 'RULE READ 17 true false')
    expect('/gamerule custom:pvp', 'Unknown game rule')
    rule('allowFireTicksAwayFromPlayer', 'true')
    expect('/ruleprobe read', 'RULE READ -1 true true')
    expect("/scoreboard objectives add firetest dummy", "Added objective 'firetest'")
    for name, value in [(RADIUS, -1), ('doFireTick', 1), ('doMobLoot', 0), ('randomTickSpeed', 7)]:
        expect(f'/execute store result score {ADMIN} firetest run gamerule {name}',
               name + ' is currently set to:')
        expect(f'/scoreboard players get {ADMIN} firetest', f"Score for {ADMIN} on 'firetest' is {value}")
    print('[rules] modern/legacy aliases, signed command results PASS', flush=True)
    expect('/gamemode creative', 'Creative')
    expect(f'/tp {ADMIN} 10 90 10', 'Teleported ' + ADMIN)
    expect('/setblock 10 99 10 stone', 'Changed the block at 10, 99, 10')
    rule(RADIUS, 4)
    fire()
    time.sleep(0.85)
    block('FIRE')  # XZ matches, Y is out of range
    expect(f'/tp {ADMIN} 11 100 10', 'Teleported ' + ADMIN)
    wait_air()
    rule('doFireTick', 'false')
    fire()
    time.sleep(0.85)
    block('FIRE')
    rule('doFireTick', 'true')
    wait_air()
    expect('/gamemode spectator', 'Spectator')
    rule(RADIUS, 4)
    fire()
    time.sleep(0.85)
    block('FIRE')
    rule('minecraft:' + RADIUS, -1)
    wait_air()
    expect('/gamemode creative', 'Creative')
    print('[rules] live fire age, proximity, movement, disabled, spectator and unlimited PASS', flush=True)


def inject_stale_rules(out):
    # A migrated world can retain old string GameRules next to integer game_rules.
    # Add contradictory legacy inputs to a scratch copy only.
    raw = leveldat_raw(out / 'world')
    root = nbt_decode(raw)
    require(set(root) == {'Data'} and raw.endswith(b'\x00\x00') and 'GameRules' not in root['Data'],
            'expected a current-format isolated fixture')
    def text(value):
        return len(value).to_bytes(2, 'big') + value.encode()
    old = {'doFireTick': 'false', 'doMobLoot': 'true', 'playersNetherPortalDefaultDelay': '1',
           'fallDamage': 'true', 'spawnMonsters': 'true', 'randomTickSpeed': '123'}
    compound = b'\x0a' + text('GameRules')
    for key, value in old.items():
        compound += b'\x08' + text(key) + text(value)
    patched = raw[:-2] + compound + b'\x00\x00\x00'
    require(nbt_decode(patched)['Data']['GameRules'] == old, 'injection error')
    (out / 'world/level.dat').write_bytes(gzip.compress(patched))


def run(out, args):
    target, cp = compile_plugin(out, PLUGIN, 'GameRuleProbe')
    runtime = os.pathsep.join(map(str, (target, args.classes.resolve(), args.demo.resolve(), cp)))
    for first in ('GameRules', 'GameRule', 'Registry'):
        subprocess.run(['java', '-ea', '-Xmx192m', '-XX:ActiveProcessorCount=3',
                        '-cp', runtime, 'probe.GameRuleProbe', 'org.bukkit.' + first], check=True)
    with server(out, args, 'first', ADMIN, MCCHAJIAN_WORLDSIM_FAST='1') as (bot, _):
        exercise(bot)
        conversion(bot)
        freeze(bot)
        command(bot, '/ruleprobe simulation', 'RULE SIMULATION PASS')
        command(bot, '/gamerule playersNetherPortalDefaultDelay -1', 'Invalid value for gamerule')
        command(bot, '/ruleprobe verify', 'RULE VERIFY PASS')
        command(bot, '/ruleprobe save', 'RULE SAVE PASS')
        disk(out, -1)
        command(bot, '/gamerule ' + RADIUS + ' 17', 'is now set to: 17')
    disk(out, 17)
    inject_stale_rules(out)
    with server(out, args, 'second', ADMIN) as (bot, _):
        command(bot, '/ruleprobe read', 'RULE READ 17 true false')
        command(bot, '/ruleprobe verify', 'RULE VERIFY PASS')
        command(bot, '/gamerule randomTickSpeed', 'is currently set to: 7')
        command(bot, '/gamerule doMobLoot', 'doMobLoot is currently set to: false')
        command(bot, '/gamerule allowFireTicksAwayFromPlayer true', 'is now set to: true')
    disk(out, -1)
    with server(out, args, 'third', ADMIN) as (bot, _):
        command(bot, '/ruleprobe read', 'RULE READ -1 true true')
        command(bot, '/gamerule ' + RADIUS, 'is currently set to: -1')
    disk(out, -1)


if __name__ == '__main__':
    args = arguments(__doc__).parse_args()
    work = stage(args, 'rules', ADMIN)
    run(work, args)
    print('[rules] RESULT PASS')
