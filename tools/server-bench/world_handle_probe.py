#!/usr/bin/env python3
"""Real Bukkit world identities, events and independent blocks persisted in three dimensions."""
from __future__ import annotations

import argparse
import json
import os
import struct
from pathlib import Path

from command_probe import (Probe, decode_level_particles, decode_passengers, decode_stop_sounds,
                           fp, pids_since, probe_player_rides, wait_until)
from isolated_command_probe import boot, compile_plugin, prepare_world

DIMS = ('overworld', 'the_nether', 'the_end')
NAMES = ('world', 'world_nether', 'world_the_end')
MARKERS = ('DIAMOND_BLOCK', 'EMERALD_BLOCK', 'GOLD_BLOCK')
BIOMES = ('desert', 'plains', 'badlands')
ENVS = ('NORMAL height=-64/320/384 sea=63', 'NETHER height=0/256/128 sea=32',
        'THE_END height=0/256/256 sea=0')
POS = '8 228 9'


def sound_frames(bot, start):
    """Read the complete registered/inline and positional/entity sound layouts, including seed."""
    frames = []
    for pid, body, _ in bot.packets[start:]:
        if pid not in (0x72, 0x73):
            continue
        sound, offset = fp.read_vi(body, 0)
        if sound == 0:
            length, offset = fp.read_vi(body, offset)
            sound = body[offset:offset + length].decode('utf8')
            offset += length
            if body[offset]:
                offset += 4
            offset += 1
        source, offset = fp.read_vi(body, offset)
        if pid == 0x72:
            position, offset = fp.read_vi(body, offset)
        else:
            position = struct.unpack_from('>iii', body, offset)
            offset += 12
        volume, pitch, seed = struct.unpack('>ffq', body[offset:])
        if sound in (330, 328, 1125, 1138, 'probe:effects.bell', 'minecraft:custom_sfx'):
            frames.append((sound, source, position, volume, pitch, seed))
    return frames


# Independent 774 option bytes from ParticleCodecFixture. The ID is part of the bytes.
PARTICLE_CASES = {
    'flame': ({}, '20'),
    'block': ({'block_state': {'Name': 'minecraft:stone'}}, '0101'),
    'block_marker': ({'block_state': {'Name': 'minecraft:stone'}}, '0201'),
    'falling_dust': ({'block_state': {'Name': 'minecraft:stone'}}, '1d01'),
    'dust_pillar': ({'block_state': {'Name': 'minecraft:stone'}}, '6d01'),
    'block_crumble': ({'block_state': {'Name': 'minecraft:stone'}}, '7101'),
    'dust': ({'color': 1056816, 'scale': 1.25}, '0e001020303fa00000'),
    'dust_color_transition': ({'from_color': 1122867, 'to_color': 10031564, 'scale': 0.5}, '0f00112233009911cc3f000000'),
    'entity_effect': ({'color': 2131763248}, '157f102030'),
    'flash': ({'color': 2131763248}, '2a7f102030'),
    'tinted_leaves': ({'color': 2131763248}, '247f102030'),
    'effect': ({'color': 2131763248, 'power': 0.75}, '107f1020303f400000'),
    'instant_effect': ({'color': 2131763248, 'power': 0.75}, '2e7f1020303f400000'),
    'dragon_breath': ({'power': 1.25}, '083fa00000'),
    'sculk_charge': ({'roll': -1.5}, '26bfc00000'),
    'shriek': ({'delay': 130}, '678201'),
    'trail': ({'target': [-7.25, 212.5, 19.75], 'color': 1056816, 'duration': 140}, '31c01d000000000000406a9000000000004033c00000000000001020308c01'),
    'vibration': ({'destination': {'pos': [-7, 212, 19], 'type': 'minecraft:block'}, 'arrival_in_ticks': 135}, '3000fffffe40000130d48701'),
    'item': ({'item': {'id': 'minecraft:apple', 'count': 2}}, '2f02fd060000'),
}


def particle_frames(bot, start, count):
    return [(body[0], body[46:].hex()) for pid, body, _ in bot.packets[start:]
            if pid == 0x2e and len(body) > 46 and struct.unpack_from('>i', body, 42)[0] == count
            and struct.unpack_from('>ddd', body, 2) == (19.5, 221.5, 20.5)]


def probe_particle_options(p, a, b, expect, api):
    expect('particles.stone', '/setblock 16 230 16 stone', 'Changed the block')
    sa, sb = len(a.packets), len(b.packets)
    api('particles.api', 'effects 0 particles ProbeB', 'effects=particles')
    expected = sorted((1, value[1]) for name, value in PARTICLE_CASES.items() if name != 'flame')
    wait_until(lambda: len(particle_frames(b, sb, 41)) >= len(expected), 3.0)
    actual = sorted(particle_frames(b, sb, 41))
    p.check('particles.api.options', actual == expected, (actual, expected))
    p.check('particles.api.private', not particle_frames(a, sa, 41), particle_frames(a, sa, 41))
    vibration = particle_frames(b, sb, 42)
    valid = False
    if vibration:
        payload = bytes.fromhex(vibration[0][1])
        if len(payload) >= 8 and payload[:2] == bytes((48, 1)):
            entity, pos = fp.read_vi(payload, 2)
            valid = (entity == b.entity_id and pos + 5 == len(payload) and payload[-1] == 17
                     and 0.0 < struct.unpack_from('>f', payload, pos)[0] <= 2.0)
    p.check('particles.api.entity_vibration', valid, vibration)
    wanted = [(1, PARTICLE_CASES['dust'][1])]
    p.check('particles.builder.private',
            particle_frames(b, sb, 43) == wanted and not particle_frames(a, sa, 43), particle_frames(b, sb, 43))
    wanted = [(0, PARTICLE_CASES['dust_color_transition'][1])]
    p.check('particles.builder.radius', particle_frames(a, sa, 44) == wanted and particle_frames(b, sb, 44) == wanted,
            (particle_frames(a, sa, 44), particle_frames(b, sb, 44)))

    sa, sb = len(a.packets), len(b.packets)
    for index, (name, (options, packet)) in enumerate(PARTICLE_CASES.items(), 50):
        raw = json.dumps(options, separators=(',', ':')) if options else ''
        line = f'/particle {name}{raw} 19.5 221.5 20.5 0 0 0 0 {index} force ProbeB'
        expect('particles.command.' + name, line, 'Displaying particle minecraft:' + name + ' for 1 player(s)', 2.0)
        seen = wait_until(lambda: particle_frames(b, sb, index), 2.0)
        p.check('particles.codec.' + name, seen == [(1, packet)], (seen, packet))
        p.check('particles.unicast.' + name, not particle_frames(a, sa, index), particle_frames(a, sa, index))
    expect('particles.spaces', '/particle dust{color: [1.0, 0.5, 0.0], scale: 1.0}'
           ' 19.5 221.5 20.5 0 0 0 0 70 force ProbeB', 'Displaying particle minecraft:dust', 3.0)
    parsed = wait_until(lambda: particle_frames(b, sb, 70), 2.0)
    p.check('particles.codec.normalized', parsed == [(1, '0effff7f003f800000')], parsed)
    expect('particles.cleanup', '/setblock 16 230 16 air', 'Changed the block')


def probe_world_effects(p, a, b, expect, api, crossed=False):
    seed = 0x1234567809abcdef
    position = (156, 1772, 164)
    root = 'cross' if crossed else 'same'

    def capture(label, invoke, expected):
        starts = len(a.packets), len(b.packets)
        invoke()
        for selector, bot, start, want in zip(('a', 'b'), (a, b), starts, expected):
            def observe():
                sounds = sound_frames(bot, start)
                particles = [part for part in decode_level_particles(bot.packets, start)
                             if part[-1] in (32, 60)]
                stops = decode_stop_sounds(bot.packets, start)
                return sounds, particles, stops
            if want is not None:
                wait_until(lambda: want(*observe()), 2.0)
            observed = observe()
            ok = want(*observed) if want is not None else not any(observed)
            p.check(f'effects.{root}.{label}.{selector}', ok, observed)

    def plugin(label, op, expected, dim=0, who='ProbeB'):
        capture(label, lambda: api('fx.' + root + '.' + label, f'effects {dim} {op} {who}', 'effects=' + op),
                expected)

    def command(label, line, reply, expected):
        capture(label, lambda: expect('fx.' + root + '.' + label, line, reply, 4.0), expected)

    def world(sounds, particles, stops):
        return ((330, 4, position, 0.75, 1.25, seed) in sounds and not stops
                and (0, 0, 19.5, 221.5, 20.5, 0.25, 0.5, 0.75, 0.125, 13, 32) in particles)

    def private(sounds, particles, stops):
        return ((328, 5, position, 0.5, 0.75, seed + 1) in sounds
                and (1, 0, 19.5, 221.5, 20.5, 0.5, 0.0, 0.0, 0.25, 7, 60) in particles
                and (3, 5, 'minecraft:block.chest.close') in stops)

    def sound_at(at, volume, pitch=1.0):
        return lambda sounds, *_: any(frame[:5] == (330, 4, at, volume, pitch) for frame in sounds)

    def note_at(sound, at, pitch):
        return lambda sounds, *_: [entry[:5] for entry in sounds] == [(sound, 2, at, 3.0, pitch)]

    def flame(at, count, force):
        return lambda sounds, particles, stops: any(f[0] == force and f[2:5] == at and f[-2:] == (count, 32)
                                                   for f in particles)
    if crossed:
        plugin('nether', 'world', (world, None), dim=1)
        plugin('note.world', 'note_world', (note_at(1125, position, 0.5), None), dim=1)
        plugin('note.private', 'note_private', (None, None), dim=1)
        plugin('overworld', 'world', (None, world))
        # The location for playSound/spawnParticle belongs to a different world.
        # Player.stopSound has no location and still targets that player directly.
        def only_stop(sounds, particles, stops):
            return not sounds and not particles and stops == [(3, 5, 'minecraft:block.chest.close')]
        plugin('private.isolated', 'private', (None, only_stop), dim=1)
        command('nether.particle', '/particle flame 19.5 221.5 20.5 0 0 0 0 7 force @a',
                'Displaying particle minecraft:flame for 1 player(s)',
                (flame((19.5, 221.5, 20.5), 7, 1), None))
        command('overworld.sound', '/execute in overworld positioned 19.5 221.5 20.5 run'
                ' playsound block.chest.open block @a', 'for 1 player(s)', (None, sound_at(position, 1.0)))
        command('overworld.stop', '/execute in overworld run stopsound @a block block.chest.open',
                'for 1 player(s)', (None, lambda s, parts, stops: (3, 4, 'minecraft:block.chest.open') in stops))
        return

    plugin('registry', 'registry', (None, None))
    plugin('world', 'world', (world, world))
    plugin('private', 'private', (None, private))
    note = note_at(1125, position, 0.5)
    plugin('note.world', 'note_world', (note, note))
    plugin('note.private', 'note_private', (None, note_at(1125, (152, 1768, 160), 2.0)))
    plugin('note.head', 'note_head', (None, note_at(1138, (152, 1768, 160), 1.0)))
    plugin('note.invalid', 'note_invalid', (None, None))
    plugin('list', 'list', (None, flame((19.5, 221.5, 20.5), 19, 1)))
    def batch_counts(counts):
        return lambda sounds, parts, stops: (not sounds and not stops and
                [part[-2] for part in parts if part[-1] == 32] == counts)
    plugin('batches', 'batches', (batch_counts([24, 25]), batch_counts([21, 22, 24, 25])))
    entity = lambda sounds, *_: (330, 7, b.entity_id, 1.0, 0.875, seed + 2) in sounds
    plugin('entity', 'entity', (entity, entity))
    custom = lambda sounds, *_: ('probe:effects.bell', 7, position, 1.0, 1.125, seed + 3) in sounds
    plugin('custom', 'custom', (None, custom))
    adv = lambda sounds, parts, stops: (any(s[:5] == (328, 4, position, 0.5, 1.5) for s in sounds)
                                       and (3, 4, 'minecraft:block.chest.close') in stops)
    plugin('adventure', 'adventure', (adv, adv))
    def sound_key(key, source):
        return lambda sounds, parts, stops: (len(sounds) == 1 and not parts and not stops
                and sounds[0][:5] == (key, source, position, 1.0, 1.0))
    play = '/execute positioned 19.5 221.5 20.5 run playsound '
    command('implicit', play + 'block.chest.open', 'source=master) for 1 player(s)', (sound_key(330, 0), None))
    command('implicit_target', play + 'block.chest.open record', 'source=record) for 1 player(s)',
            (sound_key(330, 2), None))
    pack = sound_key('probe:effects.bell', 3)
    command('inline_key', play + 'probe:effects.bell weather @a', 'inline, source=weather) for 2 player(s)',
            (pack, pack))
    command('inline_default', play + 'custom_sfx', 'inline, source=master) for 1 player(s)',
            (sound_key('minecraft:custom_sfx', 0), None))
    command('invalid_key', play + 'demo:BadSound', 'Invalid sound identifier', (None, None))
    local = sound_at((156, 1776, 180), 1.0, 1.25)
    command('local', '/execute positioned 18.5 221 20.5 rotated 0 0 run playsound block.chest.open block @a'
            ' ^1 ^1 ^2 1 1.25', 'for 2 player(s)', (local, local))
    direct = sound_at((284, 1768, 164), 1.0)
    command('range', '/playsound block.chest.open block @a 35.5 221 20.5', 'for 1 player(s)', (None, direct))
    command('minimum', '/playsound block.chest.open block @a 35.5 221 20.5 1 1 0.25',
            'for 2 player(s)', (sound_at((164, 1768, 164), 0.25), direct))
    command('silent', '/playsound block.chest.open block @a 100 221 20',
            'No sound packet was delivered', (None, None))
    command('normal', '/particle flame 51.5 221.5 20.5 0 0 0 0 17 normal @a', 'for 1 player(s)',
            (None, flame((51.5, 221.5, 20.5), 17, 0)))
    far = flame((51.5, 221.5, 20.5), 17, 1)
    command('force', '/execute store result storage handles:fx count int 1 run'
            ' particle flame 51.5 221.5 20.5 0 0 0 0 17 force @a', 'for 2 player(s)', (far, far))
    expect('fx.count', '/data get storage handles:fx count', 'contents: 2')
    command('too_far', '/particle flame 600 221 20 0 0 0 0 17 force @a',
            'The particle was not visible for anybody', (None, None))


def probe_block_previews(p, a, b, api, crossed=False):
    def capture(label, mode, dimension, expected):
        starts = len(a.packets), len(b.packets)
        api('blocks.' + label, f'effects {dimension} {mode} ProbeB', 'effects=' + mode)
        for name, bot, start, wanted in zip(('a', 'b'), (a, b), starts, expected):
            # A server tick may also send unrelated terrain changes, including
            # the preceding particle fixture restoring its source at 16,230,16.
            positions = {packed(20, 233, 18), packed(8192, 233, 8192)}
            sections = {section(cx, sy, 1, [])[1][:8] for cx, sy in ((1, 14), (0, 14), (1, -1))}
            def packets():
                frames = []
                for pid, body, _ in bot.packets[start:]:
                    if pid in (0x06, 0x08) and body[:8] in positions:
                        frames.append((pid, body.hex()))
                    elif pid == 0x05:
                        _, at = fp.read_vi(body, 0)
                        if body[at:at + 8] in positions:
                            frames.append((pid, body.hex()))
                    elif pid == 0x2d and body[4:12] == packed(20, 221, 20):
                        frames.append((pid, body.hex()))
                    elif pid == 0x52 and body[:8] in sections:
                        frames.append((pid, body.hex()))
                return frames
            target = [(pid, body.hex()) for pid, body in wanted]
            if target:
                wait_until(lambda: len(packets()) >= len(target), 2.5)
            got = packets()
            mismatch = next((i for i, pair in enumerate(zip(got, target)) if pair[0] != pair[1]),
                            min(len(got), len(target)))
            p.check('blocks.' + label + '.' + name, got == target,
                    {'length': (len(got), len(target)), 'index': mismatch,
                     'got': got[mismatch:mismatch + 1], 'want': target[mismatch:mismatch + 1]})

    def packed(x, y, z):
        return struct.pack('>Q', fp.pack_block_pos(x, y, z) & 0xffffffffffffffff)

    def section(cx, sy, cz, rows):
        pos = ((cx & 0x3fffff) << 42) | ((cz & 0x3fffff) << 20) | (sy & 0xfffff)
        return 0x52, struct.pack('>Q', pos) + fp.vi(len(rows)) + b''.join(
            fp.vi((state << 12) | ((x & 15) << 8) | ((z & 15) << 4) | (y & 15)) for x, y, z, state in rows)

    def nstr(text):
        raw = text.encode('utf8')
        return struct.pack('>H', len(raw)) + raw

    def tag(key, value):
        return b'\x08' + nstr(key) + nstr(value)

    def sign(styled):
        messages = b'\x09' + nstr('messages') + bytes((10 if styled else 8,)) + struct.pack('>i', 4)
        if styled:
            messages += tag('text', 'Red') + tag('color', 'red') + b'\x00' + (tag('text', '') + b'\x00') * 3
        else:
            messages += b''.join(map(nstr, ('Alpha', 'Beta', '', 'last')))
        nbt = (b'\x0a\x0a' + nstr('front_text') + messages + tag('color', 'light_blue' if styled else 'black')
               + b'\x01' + nstr('has_glowing_text') + bytes((int(styled), 0, 0)))
        return 0x06, packed(20, 233, 18) + fp.vi(7) + nbt

    def event(event_id, data):
        return 0x2d, struct.pack('>i', event_id) + packed(20, 221, 20) + struct.pack('>i?', data, False)

    if crossed:
        capture('cross', 'preview_cross', 1, ([], []))
        capture('level.cross', 'level', 1, ([event(2000, 5)], []))
        return

    pos = packed(20, 233, 18)
    block = 0x08, pos + fp.vi(1)
    wanted = [block, (0x05, fp.vi(1234) + pos + b'\x04'), sign(False),
              (0x05, fp.vi(b.entity_id) + pos + b'\x09'), (0x05, fp.vi(b.entity_id) + pos + b'\xff'), block,
              section(1, 14, 1, [(20, 233, 18, 0), (21, 233, 18, 1)]),
              section(0, 14, 1, [(15, 233, 19, 1)]), section(1, -1, 1, [(18, -2, 19, 1)]),
              section(1, 14, 1, [(20, 233, 18, 1)]), sign(True)]
    capture('single', 'previews', 0, ([], wanted))
    both = [event(2000, 5)]
    private = [event(1505, 42), event(2001, 1), event(2002, 0x010203), event(3002, 2),
               event(3015, 1), event(1010, 1309), event(1011, 0)]
    capture('level', 'level', 0, (both, both + private))


def teleport_events(p, a, expect, api):
    def received(start):
        for pid, body, _ in a.packets[start:]:
            if pid == 0x46:
                _, offset = fp.read_vi(body, 0)
                return (*struct.unpack_from('>ddd', body, offset), *struct.unpack_from('>ff', body, offset + 48))

    start = len(a.packets)
    expect('transport.origin', '/tp @s 18.5 221 20.5 17 9', 'Teleported')
    p.check('transport.start.position', wait_until(lambda: received(start), 3.0) == (18.5, 221, 20.5, 17, 9))
    api('transport.cancel.arm', 'tpwatch cancel', 'armed=cancel')
    start = len(a.packets)
    expect('transport.cancel', '/execute in the_nether run tp @s 0.5 221 0.5 65 -14', 'Teleport failed for ProbeA')
    api('transport.cancel.event', 'tpwatch', 'tp=COMMAND world->world_nether before=17.0/9.0 to=65.0/-14.0')
    p.check('transport.no_teleport', received(start) is None and 0x50 not in pids_since(a, start))
    api('transport.redirect.arm', 'tpwatch redirect', 'armed=redirect')
    start = len(a.packets)
    expect('transport.redirect', '/tp @s 17.5 221 20.5 11 12', 'Teleported')
    api('transport.redirect.event', 'tpwatch', 'tp=COMMAND world->world before=17.0/9.0 to=11.0/12.0')
    p.check('transport.redirect.position',
            wait_until(lambda: received(start), 3.0) == (18.5, 221, 20.5, 32, 14), received(start))


def ride_views(p, a, b, expect, api):
    """The 0x69 stream follows both world membership and the live view, even without a mount edit."""
    def packet(label, bot, start, riders):
        wanted = (b.entity_id, [r.entity_id for r in riders])
        ok = wait_until(lambda: wanted in decode_passengers(bot.packets, start), 4.0)
        p.check('views.' + label, ok, (wanted, decode_passengers(bot.packets, start)[:6]))

    def absent(label, start):
        changes = decode_passengers(a.packets, start)
        p.check('views.' + label, not changes, changes[:6])

    def move(label, bot, who, pos):
        start = len(bot.packets)
        expect('views.' + label, '/tp ' + who + ' ' + pos, 'Teleported')
        ok = wait_until(lambda: 0x46 in pids_since(bot, start) and bot.pos
                        and tuple(bot.pos[:3]) == tuple(map(float, pos.split())), 4.0)
        p.check('views.position.' + label, ok, bot.pos)

    def switch(label, dimension):
        start = len(a.packets)
        expect('views.' + label, '/execute in ' + dimension + ' run tp @s 18.5 221 20.5', 'Teleported')
        ok = wait_until(lambda: {0x46, 0x50, 0x2C}.issubset(pids_since(a, start)), 8.0)
        p.check('views.sync.' + label, ok, pids_since(a, start)[:50])
        expect('views.dimension.' + label, '/execute if dimension ' + dimension, 'Test passed')

    near = '18.5 221 20.5'
    move('rider', a, '@s', near)
    move('carrier', b, 'ProbeB', '20.5 221 20.5')
    teleport_events(p, a, expect, api)
    probe_world_effects(p, a, b, expect, api)
    probe_particle_options(p, a, b, expect, api)
    probe_block_previews(p, a, b, api)
    probe_player_rides(p, a, b)
    start = len(b.packets)
    api('ride.api.attach', 'mount ProbeA ProbeB', 'mount=true ProbeA vehicle=ProbeB riders=-')
    packet('api.mount', b, start, [a])
    api('ride.api.both', 'mounts ProbeB', 'ProbeB vehicle=- riders=ProbeA')
    start = len(b.packets)
    switch('rider.leaves', 'the_nether')
    packet('api.world_switch', b, start, [])
    probe_world_effects(p, a, b, expect, api, crossed=True)
    probe_block_previews(p, a, b, api, crossed=True)
    api('ride.api.clear.rider', 'mounts ProbeA', 'ProbeA vehicle=- riders=-')
    api('ride.api.clear.carrier', 'mounts ProbeB', 'ProbeB vehicle=- riders=-')
    api('ride.api.cross', 'mount ProbeA ProbeB', 'mount=false ProbeA vehicle=- riders=-')
    expect('views.cross.command', '/ride ProbeB mount @s', 'Cannot mount players in different worlds')
    switch('rider.returns', 'overworld')

    # Check new joiner replay before the third client has issued a movement packet.
    start = len(b.packets)
    expect('views.pre_join', '/ride @s mount ProbeB', 'Mounted ProbeA on ProbeB')
    packet('pre_join', b, start, [a])
    c = p.run_bot('ProbeC', 3, timeout=90, deadline_s=200)
    try:
        fp.wait_initial_sync(c, timeout=100.0)
        packet('join.replay', c, 0, [a])
        start = len(c.packets)
        expect('views.pre_graph', '/ride @s dismount', 'Dismounted ProbeA')
        packet('join.remove', c, start, [])
        move('peer', c, 'ProbeC', '22.5 221 20.5')
        api('ride.api.transactions', 'graph', 'graph=ok')

        move('far', a, '@s', '-36.5 221 -36.5')
        sa, sb, sc = len(a.packets), len(b.packets), len(c.packets)
        expect('views.far.mount', '/ride ProbeC mount ProbeB', 'Mounted ProbeC on ProbeB')
        packet('far.carrier', b, sb, [c])
        packet('far.rider', c, sc, [c])
        absent('far.hidden', sa)
        sa = len(a.packets)
        move('near', a, '@s', near)
        packet('near.replay', a, sa, [c])

        switch('watcher.leaves', 'the_nether')
        sa, sb = len(a.packets), len(b.packets)
        expect('views.cross.remove', '/execute in overworld run ride ProbeC dismount', 'Dismounted ProbeC')
        packet('cross.remove', b, sb, [])
        sb = len(b.packets)
        expect('views.cross.mount', '/execute in overworld run ride ProbeC mount ProbeB',
               'Mounted ProbeC on ProbeB')
        packet('cross.mount', b, sb, [c])
        absent('cross.hidden', sa)
        sa = len(a.packets)
        switch('watcher.returns', 'overworld')
        packet('cross.replay', a, sa, [c])
        sc = len(c.packets)
        expect('views.two', '/ride @s mount ProbeB', 'Mounted ProbeA on ProbeB')
        packet('two.ordered', c, sc, [c, a])
        api('ride.api.two', 'mounts ProbeB', 'ProbeB vehicle=- riders=ProbeC,ProbeA')
        expect('views.two.count', '/execute as ProbeB on passengers if dimension overworld',
               'Test passed, count: 2')
        sb = len(b.packets)
        expect('views.one', '/ride @s dismount', 'Dismounted ProbeA')
        packet('one.remains', b, sb, [c])
    finally:
        sb = len(b.packets)
        c.close()
    packet('disconnect', b, sb, [])
    # 0x69 is published as soon as the connection closes. Player data is then
    # saved and onLeave removes the Bukkit player. Wait for that independent
    # lifecycle boundary before asserting the relationship on the live carrier.
    def unregistered():
        reply, _ = p.run(a, '/worldcheck players', 'WORLD players ', 2.0)
        return 'WORLD players 0=ProbeA,ProbeB 1=- 2=-' in reply
    p.check('views.disconnect.unregistered', wait_until(unregistered, 10.0))
    api('ride.api.disconnect', 'mounts ProbeB', 'ProbeB vehicle=- riders=-')
    api('ride.players.disconnect', 'players', 'players 0=ProbeA,ProbeB 1=- 2=-')


def phase(p, a, expect, name, restart):
    def api(label, args, expected):
        line = '/worldcheck ' + args
        reply, _ = p.run(a, line, 'WORLD ', 4.0)
        text = reply.partition(' | ')[0]
        key = f'{name}.{label}'
        ok = 'WORLD ' + expected in text
        p.result['commands'][key] = {'cmd': line, 'ok': ok, 'text': text[:360]}
        p.check(key, ok, text or reply[:300])

    def command(label, dim, line, response):
        expect(label, f'/execute in {DIMS[dim]} run {line}', response, 5.0)

    def players(dim):
        return ('players 0=ProbeA,ProbeB 1=- 2=-', 'players 0=ProbeB 1=ProbeA 2=-',
                'players 0=ProbeB 1=- 2=ProbeA')[dim]

    def travel(dim):
        start = len(a.packets)
        command('travel.' + str(dim), dim, 'tp @s 0.5 221 0.5', 'Teleported')
        ok = wait_until(lambda: {0x46, 0x50, 0x2C}.issubset(pids_since(a, start)), 8.0)
        p.check(f'{name}.travel.{dim}.sync', ok, pids_since(a, start)[:80])
        expect('source.' + str(dim), '/execute if dimension ' + DIMS[dim], 'Test passed', 4.0)
        api('players.' + str(dim), 'players', players(dim))
        count = 2 if dim == 0 else 1
        expect(f'predicate.dimension.{dim}', f'/execute if entity @a[predicate=handles:{DIMS[dim]}]',
               f'Test passed, count: {count}')
        expect(f'predicate.actor.{dim}', '/execute in overworld positioned 0 80 0 if entity'
               f' @s[predicate=handles:{DIMS[dim]},predicate=!handles:{DIMS[(dim + 1) % 3]}]',
               'Test passed, count: 1')
        if dim == 1:
            # Reusing a parsed modifier must not retain the first branch's dimension.
            # The two players are in different worlds, so exactly one branch may add an apple.
            expect('modifier.reset', '/item replace entity @s mainhand with apple', 'Replaced mainhand')
            expect('modifier.fork', '/execute store result storage handles:state changed int 1 run'
                   ' execute at @a run item modify entity @s mainhand handles:the_nether', 'Modified 1 item(s)')
            expect('modifier.count', '/data get storage handles:state changed', 'contents: 1')
            expect('modifier.verify', '/execute if items entity @s mainhand apple[count=2]', 'Test passed, count: 2')

    b = p.run_bot('ProbeB', 2, timeout=90, deadline_s=200)
    try:
        fp.wait_initial_sync(b, timeout=100.0)
        api('handles', 'handles', 'handles=3 names=ok ids=ok keys=ok')
        base = 'enchants=43 curses=2 trades=40 discoverable=40 treasure='
        api('enchants.pack', 'enchants', base + '1 sharpness=true mending=false')
        expect('enchants.disable', '/datapack disable handles', 'Disabled data pack handles')
        api('enchants.default', 'enchants', base + '7 sharpness=false mending=true')
        expect('enchants.enable', '/datapack enable handles first', 'Enabled data pack handles')
        api('enchants.restore', 'enchants', base + '1 sharpness=true mending=false')
        api('players.initial', 'players', players(0))
        for dim in (1, 2, 0):
            travel(dim)
            api(f'meta.{dim}', f'meta {dim}', f'world={NAMES[dim]} env={ENVS[dim]} loaded=true distant=false')

        if not restart:
            for dim, block in enumerate(MARKERS):
                api(f'write.{dim}', f'set {dim} {block}', f'set={block}')
                command(f'biome.set.{dim}', dim, f'fillbiome {POS} {POS} {BIOMES[dim]}', 'biome entry/entries set')
                expect(f'marker.check.{dim}', f'/execute in {DIMS[dim]} if block {POS} {block.lower()}',
                       'Test passed', 4.0)
            for dim, block in enumerate(MARKERS):
                api(f'veto.enable.{dim}', f'veto {dim}', f'veto={dim}')
                command(f'veto.command.{dim}', dim, f'setblock {POS} lapis_block', 'placement cancelled')
                api(f'veto.events.{dim}', 'events', f'events=1 world={NAMES[dim]} before={block} veto=true')
                api(f'veto.plugin.{dim}', f'set {dim} LAPIS_BLOCK', 'set=' + block)
                api(f'veto.twice.{dim}', 'events', f'events=2 world={NAMES[dim]} before={block} veto=true')
                api(f'veto.disable.{dim}', 'veto -1', 'veto=-1')
                api(f'stale.snapshot.{dim}', f'save {dim}', 'snapshot=' + block)
                command(f'accepted.{dim}', dim, f'setblock {POS} redstone_block', 'Changed the block')
                api(f'accepted.event.{dim}', 'events', f'events=1 world={NAMES[dim]} before={block} veto=false')
                api(f'stale.reject.{dim}', f'commit {dim} LAPIS_BLOCK', 'commit=false type=REDSTONE_BLOCK')
                api(f'snapshot.{dim}', f'save {dim}', 'snapshot=REDSTONE_BLOCK')
                api(f'commit.{dim}', f'commit {dim} {block}', 'commit=true type=' + block)
            for dim in (1, 2):
                command(f'floor.{dim}', dim, 'setblock 10 229 9 stone', 'Changed the block')
                command(f'torch.{dim}', dim, 'setblock 10 230 9 torch', 'Changed the block')
                api(f'light.spawn.{dim}', f'light {dim}', 'light=14/13 sky=' + ('0' if dim == 1 else '15'))
            command('torch.remove', 1, 'setblock 10 230 9 air', 'Changed the block')
            api('light.removed', 'light 1', 'light=0/0 sky=0')
            api('light.untouched', 'light 2', 'light=14/13 sky=15')
            command('torch.restore', 1, 'setblock 10 230 9 torch', 'Changed the block')

        for dim, block in enumerate(MARKERS):
            api(f'read.{dim}', f'read {dim}', 'type=' + block)
            api(f'height.{dim}', f'height {dim}', 'top=228/228')
            api(f'biome.{dim}', f'biome {dim}', 'biome=minecraft:' + BIOMES[dim])
            api(f'light.{dim}', f'light {dim}', ('light=0/0', 'light=14/13 sky=0', 'light=14/13 sky=15')[dim])
            expect(f'command.{dim}', f'/execute in {DIMS[dim]} if block {POS} {block.lower()}',
                   'Test passed', 4.0)
        if not restart:
            ride_views(p, a, b, expect, api)
    finally:
        b.close()


def run(p, args):
    world = prepare_world(p.out, args.world_dir.resolve())
    pack = world / 'datapacks' / 'handles'
    predicates = pack / 'data' / 'handles' / 'predicate'
    predicates.mkdir(parents=True)
    (pack / 'pack.mcmeta').write_text(json.dumps({'pack': {
        'description': 'selector dimensions', 'pack_format': 94}}), encoding='utf8')
    for dim in DIMS:
        (predicates / (dim + '.json')).write_text(json.dumps({
            'condition': 'location_check', 'predicate': {'dimension': 'minecraft:' + dim}}), encoding='utf8')
    tags = pack / 'data' / 'minecraft' / 'tags' / 'enchantment'
    tags.mkdir(parents=True)
    (tags / 'treasure.json').write_text(json.dumps({'replace': True, 'values': ['minecraft:sharpness']}),
                                        encoding='utf8')
    modifiers = predicates.with_name('item_modifier')
    modifiers.mkdir()
    (modifiers / 'the_nether.json').write_text(json.dumps({
        'function': 'set_count', 'add': True, 'count': 1,
        'conditions': [{'condition': 'reference', 'name': 'handles:the_nether'}]}), encoding='utf8')
    for name, restart in (('first', False), ('restart', True)):
        boot(p, args, world, name, lambda expect, bot: phase(p, bot, expect, name, restart), with_bot=True)


def main():
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', required=True, type=Path)
    parser.add_argument('--world-dir', required=True, type=Path)
    parser.add_argument('--classes', default=os.pathsep.join(
        str(root / 'java' / part / 'build' / 'classes') for part in ('rt', 'demo')))
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    out = args.out.resolve()
    if out.exists() and any(out.iterdir()):
        parser.error('Provide an empty --out directory')
    out.mkdir(exist_ok=True, parents=True)
    args.plugins = compile_plugin(out, args.classes, root, 'world-handle-probe', 'WorldHandleProbe')
    p = Probe(out, 0)
    try:
        run(p, args)
    except Exception as exc:
        import traceback
        traceback.print_exc()
        p.check('completed', False, repr(exc))
    p.result.update({'checks_count': len(p.result['checks']), 'failed': p.failed, 'pass': not p.failed})
    (out / 'result.json').write_text(json.dumps(p.result, ensure_ascii=False, indent=2), encoding='utf8')
    print(json.dumps({'pass': not p.failed, 'checks': len(p.result['checks']), 'failed': p.failed}))
    return int(bool(p.failed))


if __name__ == '__main__':
    raise SystemExit(main())
