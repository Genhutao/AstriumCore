#!/usr/bin/env python3
"""Observe one real End fight from every enabled writable direct protocol.

The two survival players use protocol 774. Each additional client has its
own LOGIN, registry exchange, view, teleports, metadata and gateway transfer.
--replay rechecks saved bidirectional frames, without running the host.
--portals adds a Nether round trip and a walk into the activated End portal.
"""
from collections import Counter
from contextlib import ExitStack
import gzip
from hashlib import sha256
import json
import math
from pathlib import Path
import shutil
import socket
import struct
import sys
from threading import Thread
import time

from release_wire import RecordedWire, ReplayWire, configure, login, read_join, read_position, settings, teleport_ack
from release_chunks import bitset, chunk_lighting, compound
from protocol756 import chunk_entities
from run_native773 import TABLES, TARGET, profile_for
from run_play393_dual import sha256_file
from viaproxy import LOOPBACK, Payload

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'server-bench'))
import dragon_battle_probe as battle
import end_crystal_probe as crystals
import functional_probe as fp
from paper_probe_host import arguments, command, stage
from player_death_probe import ADMIN, server
from projectile_compat_probe import lp_vec3
from worldgen_probe import leveldat_seed


# Independent registry oracle from the pinned releases' reports/registries.json.
# Entity types: dragon, crystal, cloud, dragon fireball, ghast, fireball.
# Gateway block entity and block. Particles: breath, explosion, emitter.
# Last: raw sound_event ID (the network holder adds one).
IDS = {
    755: (20, 19, 0, 16, 30, 43, 20, 513, 9, 24, 23, 399),
    756: (20, 19, 0, 16, 30, 43, 20, 513, 9, 24, 23, 399),
    757: (20, 19, 0, 16, 30, 43, 20, 513, 8, 23, 22, 402),
    758: (20, 19, 0, 16, 30, 43, 20, 513, 8, 23, 22, 402),
    759: (22, 21, 1, 18, 33, 46, 20, 537, 8, 23, 22, 430),
    760: (22, 21, 1, 18, 33, 46, 20, 537, 8, 23, 22, 430),
    761: (23, 22, 1, 19, 34, 47, 21, 576, 8, 23, 22, 465),
    762: (27, 26, 1, 22, 41, 57, 21, 600, 8, 23, 22, 508),
    763: (27, 26, 1, 22, 41, 57, 21, 603, 8, 23, 22, 517),
    764: (27, 26, 1, 22, 41, 57, 21, 603, 8, 23, 22, 517),
    765: (28, 27, 1, 23, 42, 58, 21, 603, 8, 23, 22, 546),
    766: (31, 30, 1, 26, 45, 62, 21, 603, 7, 22, 21, 576),
    767: (31, 30, 1, 26, 45, 62, 21, 603, 7, 22, 21, 576),
    768: (42, 44, 3, 36, 56, 51, 22, 624, 7, 22, 21, 596),
    769: (41, 43, 3, 35, 55, 50, 22, 631, 7, 22, 21, 602),
    770: (41, 43, 3, 35, 55, 50, 22, 635, 7, 22, 21, 606),
    771: (41, 43, 3, 35, 55, 50, 22, 635, 7, 22, 21, 615),
    772: (41, 43, 3, 35, 55, 50, 22, 635, 7, 22, 21, 615),
    773: (42, 44, 3, 36, 56, 51, 22, 665, 8, 23, 22, 646),
    774: (43, 45, 3, 37, 57, 52, 22, 665, 8, 23, 22, 668),
    775: (43, 45, 3, 37, 57, 52, 22, 667, 8, 23, 22, 697),
    776: (43, 45, 3, 37, 57, 52, 22, 667, 15, 30, 29, 699),
    777: (44, 46, 3, 38, 58, 53, 22, 725, 15, 30, 29, 703),
    778: (44, 46, 3, 38, 59, 53, 22, 734, 15, 30, 29, 501),
}
check = battle.check
DIMENSIONS = {'minecraft:overworld': (0, 'O'), 'minecraft:the_nether': (3, 'N'),
              'minecraft:the_end': (2, 'E')}
NETHER_LEDGE = (11.5, -59., 13.5)
END_LEDGE = (6.5, -59., 3.5)
# 1.17.x and 1.18.1 encode identical compounds after setting the tall overworld bounds.
DIMENSION_HASHES_757 = {
    'O': '07eb26cd9688486e97ae455c776e43ba68e26ee4bfafc5ca011c236e89cf0d56',
    'N': '870f8ca8745de66125491f0ec46a6667aad9f5d26d4f3f604fc613b02a9636e9',
    'E': 'c70e618593447d8b7d2203a9e57a93f2f76f3fe0bf71075c3629ab0027802d1c',
}
DIMENSION_HASHES = {
    'O': '0f13d68a263a9b1290b4de0dc8e50134e4e5ab5e6b8e0b19557edb1018b6e02b',
    'N': '595e1266b8860c0e5d3f21211f96555d52667a91897dd172be25150c081a01cc',
    'E': '1a5c38d15a62208fe7a0031dcf4052a6063a55d3a7d67c4ddf4bca937af9547a',
}


def respawn(data, protocol):
    if protocol <= 758:
        start = data.offset
        compound(data, named=True)
        holder = sha256(data.data[start:data.offset]).hexdigest()
    else:
        holder = data.string() if protocol < 766 else data.varint()
    name = data.string()
    check(name in DIMENSIONS, 'unknown dimension', name)
    index, code = DIMENSIONS[name]
    hashes = DIMENSION_HASHES_757 if protocol <= 757 else DIMENSION_HASHES
    expected = hashes[code] if protocol <= 758 else name if protocol < 766 else index
    check(holder == expected, 'dimension registry mismatch', holder, name)
    if protocol < 778:
        data.read(8)  # hashed biome seed
    mode, previous = (data.varint(), data.varint()) if protocol >= 777 else data.unpack('>BB')
    check(mode == 1 and previous in ((0, 2) if protocol >= 777 else (1, 255)),
          'creative observer changed game mode', mode, previous)
    if protocol < 778:
        check(data.read(1)[0] == 0, 'unexpected debug world')
    check(data.read(1)[0] < 2, 'flat flag')
    if protocol <= 760:
        check(data.read(1)[0] == 1, 'did not keep attributes during transfer')
    elif protocol < 764:
        check(data.read(1)[0] == 3, 'did not keep attributes and entity data')
    if protocol >= 759:
        check(data.read(1)[0] == 0, 'unexpected death position')
    if protocol >= 763:
        check(data.varint() >= 0, 'negative portal cooldown')
    if protocol >= 768:
        sea = (data.varint() ^ 0x80000000) - 0x80000000
        check(-64 <= sea < 320, 'bad sea level', sea)
    if protocol >= 764:
        check(data.read(1)[0] == 3, 'did not keep attributes and entity data')
    data.finish()
    return code


def explosion(data, protocol):
    """Read a generic host effect via the target release's own wire layout."""
    _, small, large, sound = IDS[protocol][-4:]
    center = data.unpack('>fff' if protocol <= 760 else '>ddd')
    check(all(map(math.isfinite, center)), 'explosion origin', center)
    radius = count = None
    if protocol < 768:
        radius, = data.unpack('>f')
        check(data.varint() == 0 and data.unpack('>fff') == (0., 0., 0.), 'old explosion blocks or push')
        if protocol >= 765:
            check((data.varint(), data.varint(), data.varint()) == (0, small, large), 'old effects')
            if protocol == 765:
                check(data.string() == 'minecraft:entity.generic.explode' and data.read(1)[0] == 0,
                      'direct explosion sound')
            else:
                check(data.varint() == sound+1, 'explosion holder')
    else:
        if protocol >= 773:
            radius, count = data.unpack('>fi')
            check(0 <= count <= 65536, 'explosion block count', count)
        check(data.read(1)[0] == int(protocol == 778), 'push flag or optional particle')
        particle = data.varint()
        check(particle in (small, large), 'unknown explosion particle', particle)
        if protocol == 778:
            check(data.read(1)[0] == 1, 'missing optional explosion sound')
        check(data.varint() == sound + 1, 'wrong sound holder')
        if protocol >= 773:
            check(data.varint() == 0, 'unexpected weighted block particles')
            check(particle == (large if radius >= 2 else small), 'particle size', radius, particle)
        if protocol == 777:
            check(data.read(1)[0] == 1, 'silent 26.3 explosion')
    data.finish()
    check(radius is None or (math.isfinite(radius) and radius > 0), 'radius', radius)
    return center, radius, count


def particles(data, p):
    breath, _, large, _ = IDS[p][-4:]
    particle = data.unpack('>i')[0] if p <= 758 else data.varint() if p <= 765 or p >= 777 else None
    if p >= 777:
        if particle not in (breath, large):
            return 'other_particle'
        if particle == breath:
            check(data.unpack('>f') == (1.25,), 'wrong leading breath power')
    flags = bytes(data.read(1 if p < 769 else 2))
    if p >= 777:
        x, y, z, sx, sy, sz, speed, vy, vz = data.unpack('>dddffffff')
        count = data.varint()
        check(speed == vy == vz and data.varint() == 0, 'motion axes or randomization', p)
    else:
        x, y, z, sx, sy, sz, speed, count = data.unpack('>dddffffi')
    if particle is None:
        particle = data.varint()
    if particle == breath:
        check((x, y, z, sx, sy, sz, speed, count) == (.5, 67., .5, 0., 0., 0., 0., 17)
              and flags[0] == 1, 'breath level particles', x, y, z, count, flags)
        if 773 <= p < 777:
            check(data.unpack('>f') == (1.25,), 'wrong breath power')
        data.finish()
        return 'breath_particle'
    if particle == large and (x, z, count) == (.5, .5, 1):
        check((sx, sy, sz) == (2., 2., 2.) and math.isclose(speed, .12, abs_tol=1e-6),
              'death effects', y, flags)
        data.finish()
        return 'death_particle'
    return 'other_particle'


def boss_event(data, protocol, known):
    bar, op = bytes(data.read(16)), data.varint()
    if op == 0:
        check(not known, 'duplicate dragon boss bar')
        if protocol <= 764:
            check(json.loads(data.string()) == {'translate': battle.TITLE.decode()}, 'boss title JSON')
        else:
            check(data.read(len(battle.TITLE_NBT)) == battle.TITLE_NBT, 'boss title NBT')
        check(data.unpack('>fBBB') == (1., 0, 0, 6), 'bar appearance')
    elif op in (1, 2):
        check(known == bar, 'unexpected boss UUID')
        if op == 2:
            check(0 <= data.unpack('>f')[0] <= 1, 'boss health')
    else:
        raise AssertionError(('boss operation', op))
    data.finish()
    return (None if op == 1 else bar), op


def cloud(data, p):
    # Older clouds retain their independent colour at slot 9.
    slot = 10 if p < 766 else 9
    check(data.unpack('>BB') == (8, 2 if p <= 760 else 3), 'cloud radius header')
    radius, = data.unpack('>f')
    check(3 <= radius <= 7.001 and data.unpack('>BB') == (slot, 7 if p <= 760 else 8), 'cloud size or waiting slot', radius)
    waiting = data.read(1)[0]
    check(waiting <= 1 and data.unpack('>BB') == (slot + 1, 15 if p <= 760 else 17 if 762 <= p < 773 else 16),
          'cloud particle header', p)
    check(data.varint() == IDS[p][8], 'cloud particle ID', p)
    if p >= 773:
        check(data.unpack('>f') == (1.,), 'cloud power', p)
    check(data.read(1)[0] == 255, 'metadata terminator')
    data.finish()
    return radius, waiting


class Observer:
    def __init__(self, out, port, profile, seed, *, replay=False, known=False, portals=False):
        self.profile, self.port, self.p = profile, port, profile.protocol
        self.known = known
        self.name = 'Core774' if known else f'Arena{self.p}'
        self.path = out / (self.name + '.bin.gz')
        self.replay, self.error, self.running = replay, None, True
        self.pose, self.loaded, self.arrived, self.bar = None, False, False, None
        self.boss_id = self.dragon_id = None
        self.motion = None
        self.pending_light = None
        self.count, self.types, self.towers = Counter(), {}, set()
        self.inner, self.outer = battle.gates(seed, 1)
        x, y, z = self.inner
        self.home = (x + (-3 if x > 0 else 3) + .5, y - 1., z + .5)
        self.away = (self.outer[0]+3.5, self.outer[1]-2., self.outer[2]+.5)
        self.blast = list(battle.pillars(seed))[6][0]
        self.gate_pos = (x+.5, float(y), z+.5)
        self.portals = portals
        self.terrain = []
        self.verify_sky = True
        self.walk_back = True
        self.nether_clock = None
        self.unbatched = set()
        self.dimensions = ['O']
        self.landings = []
        self.waiting_for_pose = False
        self.charging = []
        self.broken = set()
        self.wall = {}
        self.reported_broken = None
        self.in_end = False
        self.thread = Thread(target=self.run, name=self.name, daemon=True)

    def run(self):
        try:
            with ExitStack() as stack:
                trace = stack.enter_context(gzip.open(self.path, 'rb' if self.replay else 'xb', compresslevel=1))
                if self.replay:
                    self.wire = ReplayWire(trace)
                else:
                    sock = stack.enter_context(socket.create_connection((LOOPBACK, self.port), timeout=10))
                    self.wire = RecordedWire(sock, time.monotonic() + 30, trace)
                # Exercise the optional Login Start UUID in addition to the
                # absent UUID used by the separate persistence run. The host
                # must still return the offline UUID for this name.
                login(self.wire, self.port, self.profile, self.name,
                      claimed_id=bytes(range(16)) if 760 <= self.p < 764 else None)
                if self.p >= 764:
                    configure(self.wire, self.profile, known_core=self.profile.release if self.known else None)
                else:
                    self.send('CLIENT_INFORMATION', settings(self.p))
                while self.running and not self.arrived:
                    self.wire.deadline = time.monotonic() + 30
                    self.pump()
                if self.replay:
                    check(trace.read(1) == b'', 'unread trace suffix', self.name)
        except Exception as exc:
            self.error = exc

    def send(self, name, body=b''):
        self.wire.send(self.profile.sb[name], body)

    def move(self, point):
        self.send('MOVE_PLAYER_POS', struct.pack('>dddB', *point, 1))
        self.count['moves'] += 1

    def wall_update(self, x, y, z, state):
        if not self.count['ghast_fireball'] or z != 5 or not (-3 <= x <= 2 and -59 <= y <= -55):
            return
        key = x, y, z
        if key not in self.wall:
            check(state > 0, 'glass was not placed', key, state)
            self.wall[key] = state
        elif state != self.wall[key]:
            # Fire can occupy a broken cell in the same tick.
            self.broken.add(key)

    def terrain_ready(self):
        if not self.loaded and 'PLAYER_LOADED' in self.profile.sb:
            self.send('PLAYER_LOADED')
        self.loaded = True
        c = self.count
        if not self.waiting_for_pose and self.landings:
            c['landed_' + self.dimensions[-1]] += 1
        if c['inner'] and tuple(self.pose[:3]) == self.home:
            c['inner_batch'] += 1
        if c['outer'] and tuple(self.pose[:3]) == self.away:
            self.arrived = True

    def end_light(self, data, kind):
        # The stock End type first sets has_skylight in 1.21.9 (773).
        # Check bounds, section counts and all 2048-byte arrays before
        # checking both sky masks against that version's registry contract.
        start = data.offset
        sky, _ = chunk_lighting(data, self.p, 16)
        data.finish()
        masks = Payload(data.data[start + (1 if self.p < 763 else 0):])
        present, _, empty = [bitset(masks, 18, byte_array=self.p >= 777) for _ in range(3)]
        if self.p < 773:
            check(not (present or empty), 'unexpected legacy End skylight', self.p, kind, present, empty)
        elif kind == 'gateway':
            check(sky and (present | empty) == (1 << 18) - 1, 'missing End skylight', self.p, present, empty)
        self.count['end_light_' + kind] += 1
        self.count['end_sky_' + kind] += sky

    def unbatched_ready(self, coords):
        # Before 1.20.2 wait for actual terrain at each new pose. In 1.17
        # each chunk is complete only when its separate light arrives.
        if self.pose and not self.waiting_for_pose:
            self.unbatched.add(coords)
            center = (math.floor(self.pose[0]) >> 4, math.floor(self.pose[2]) >> 4)
            if center in self.unbatched and len(self.unbatched) >= 9:
                self.terrain_ready()
                self.unbatched.clear()

    def pump(self):
        pid, data = self.wire.receive()
        p, cb, c = self.p, self.profile.cb, self.count
        dragon, crystal, pool, ball, ghast, fireball, be, block = IDS[p][:8]
        c['frames'] += 1
        check(c['frames'] <= 60000, 'excess PLAY frames')
        if self.pending_light is not None:
            coords, kind = self.pending_light
            check(pid == cb['LIGHT_UPDATE'] and (data.varint(), data.varint()) ==
                  tuple(i & 0xffffffff for i in coords), 'missing separate light packet', coords)
            if self.in_end and self.verify_sky:
                self.end_light(data, kind)
            self.pending_light = None
            self.unbatched_ready(coords)
            return
        if self.motion is not None:
            check(pid == cb['SET_ENTITY_MOTION'] and data.varint() == self.motion,
                  'position not paired with motion', p, self.motion, pid)
            speed = lp_vec3(data)
            check(all(map(math.isfinite, speed)), 'invalid entity motion', speed)
            if self.types.get(self.motion) == ball:
                check(math.hypot(*speed) > 0, 'stationary dragon fireball', speed)
                c['fireball_motion'] += 1
            self.motion = None
            data.finish()
            c['motions'] += 1
            return
        if pid == cb['DISCONNECT']:
            raise ValueError(f'disconnected: {bytes(data.data[data.offset:])[:160]!r}')
        if pid == cb['LOGIN']:
            join = read_join(data, p)
            check(join['entity_id'] > 0 and join['game_mode'] == 1, 'unexpected observer', join)
            c['join'] += 1
        elif pid == cb['RESPAWN']:
            dimension = respawn(data, p)
            self.dimensions.append(dimension)
            self.in_end = dimension == 'E'
            self.waiting_for_pose = True
            self.types.clear()
            c['respawns'] += 1
        elif pid == cb['PLAYER_POSITION']:
            self.unbatched.clear()
            self.pose, token = read_position(data, p, self.pose)
            self.send('ACCEPT_TELEPORTATION', teleport_ack(p, token, self.pose))
            c['positions'] += 1
            pos = tuple(self.pose[:3])
            if self.waiting_for_pose:
                self.waiting_for_pose = False
                self.landings.append(pos)
                if self.dimensions[-1] == 'N':
                    x, y, z = pos
                    check(abs(x - 1.5) <= 14 and abs(z - 1.5) <= 14 and 2 <= y <= 123,
                          'misplaced Nether gate', pos)
                elif self.dimensions[-1] == 'O':
                    check(pos in ((11.5, -59., 12.5), (12.5, -59., 12.5)), 'return portal', pos)
                    self.move((pos[0], pos[1], 13.5))
                elif self.portals and pos != self.away:
                    check(pos == battle.LANDING, 'arrival platform', pos)
            elif self.portals and self.dimensions == ['O'] and pos == NETHER_LEDGE:
                self.move((11.5, -59., 12.5))
            elif self.portals and self.dimensions[-1] == 'O' and pos == END_LEDGE:
                self.move((6.5, -59., 6.5))
        elif pid == cb['SET_TIME'] and self.walk_back and self.dimensions[-1] == 'N' and c['landed_N']:
            now, = data.unpack('>q')
            # Remaining on the panel refreshes its ten-tick cooldown.
            # Wait on it, then step diagonally off either axis before
            # walking back in. Use host ticks so replays remain deterministic.
            if self.nether_clock is None:
                self.nether_clock = now
            elif not c['left_panel'] and now - self.nether_clock >= 20:
                x, y, z = self.landings[0]
                self.move((x + 1., y, z + 1.))
                self.nether_clock = now
                c['left_panel'] += 1
            elif c['left_panel'] and not c['reentered'] and now - self.nether_clock >= 40:
                self.move(self.landings[0])
                c['reentered'] += 1
        elif pid == cb['LIGHT_UPDATE'] and self.in_end and self.verify_sky:
            data.varint()
            data.varint()
            self.end_light(data, 'update')
        elif pid == cb['LEVEL_CHUNK' if p <= 756 else 'LEVEL_CHUNK_WITH_LIGHT']:
            self.terrain.append(self.dimensions[-1])
            body = bytes(data.data[data.offset:])
            coords = struct.unpack_from('>ii', body)
            if p <= 756:
                self.pending_light = coords, 'initial'
            for source, target, key in ((self.inner, self.away, 'inner'), (self.outer, self.home, 'outer')):
                if self.in_end and coords == (source[0] >> 4, source[2] >> 4):
                    opened = bool(c['dragon_removed'])
                    if p <= 756:
                        rows = chunk_entities(body, 16)
                        check((source in rows) == opened, 'legacy gateway presence', coords, opened, rows)
                        if opened:
                            name, raw = rows[source]
                            check(name == 'minecraft:end_gateway', 'wrong legacy gateway type', name)
                            crystals.gateway_tag(raw, source, target, classic=True, named=True)
                        self.pending_light = coords, 'gateway'
                    else:
                        offset = crystals.gateway_chunk(body, source, target, protocol=p, kind=be, present=opened)
                        if self.verify_sky:
                            self.end_light(Payload(body[offset:]), 'gateway')
                    c[key if opened else 'before_death_' + key] += 1
            if 757 <= p < 764:
                self.unbatched_ready(coords)
        elif pid == cb.get('CHUNK_BATCH_FINISHED'):
            check(data.varint() >= 0, 'batch count')
            data.finish()
            self.send('CHUNK_BATCH_RECEIVED', struct.pack('>f', 20.))
            self.terrain_ready()
        elif pid in (cb['KEEP_ALIVE'], cb['PING']):
            keep = pid == cb['KEEP_ALIVE']
            self.send('KEEP_ALIVE' if keep else 'PONG', bytes(data.read(8 if keep else 4)))
            data.finish()
            c['keepalive' if keep else 'ping'] += 1
        elif pid in (cb['ADD_ENTITY'], cb.get('ADD_MOB')):
            wire = data.varint()
            data.read(16)
            kind = data.varint()
            if p <= 758 and kind in (dragon, ghast, crystal, pool, ball, fireball):
                mob = kind in (dragon, ghast)
                check(mob == (pid == cb['ADD_MOB']), 'wrong legacy spawn packet', p, kind, pid)
                pose = data.unpack('>ddd')
                check(all(map(math.isfinite, pose)), 'non-finite spawn', pose)
                data.unpack('>BBBhhh' if mob else '>BBihhh')
                data.finish()
            self.types[wire] = kind
            if kind == dragon:
                self.dragon_id = wire
            if kind == crystal:
                self.towers.add(wire)
            elif kind in (dragon, pool, ball, ghast, fireball):
                c[{dragon: 'dragon', pool: 'cloud', ball: 'dragon_fireball',
                   ghast: 'ghast', fireball: 'ghast_fireball'}[kind]] += 1
        elif p >= 777 and pid == cb['ENTITY_POSITION_SYNC']:
            self.motion = data.varint()
            check(data.varint() == 0, 'expected a linear position path', p)
            pose = data.unpack('>dddff')
            check(all(map(math.isfinite, pose)), 'invalid absolute position', pose)
            if p == 778:
                check(data.unpack('>f')[0] == pose[3], 'mismatched head rotation', pose)
            check(data.read(1)[0] <= 1, 'invalid onGround')
            data.finish()
            c['paths'] += 1
        elif pid == cb['SET_ENTITY_DATA']:
            wire = data.varint()
            kind = self.types.get(wire)
            if kind == crystal:
                check(data.unpack('>BBB') == (8, 10 if p <= 760 else 11, 0), 'unexpected crystal beam', wire)
                check(data.unpack('>BBBB') == (9, 7 if p <= 760 else 8, 1, 255), 'crystal base', wire)
                data.finish()
                c['crystal_meta'] += 1
            elif kind == pool:
                radius, waiting = cloud(data, p)
                c['cloud_meta'] += 1
                c['active' if not waiting else 'waiting'] += 1
                c['perch' if radius == 5. else 'impact'] += 1
            elif kind == ghast:
                body = bytes(data.data[data.offset:])
                serializer = 7 if p <= 760 else 8
                if bytes((16, serializer)) in body:
                    check(body[-4:] in (bytes((16, serializer, 0, 255)), bytes((16, serializer, 1, 255))),
                          'ghast charging', body.hex())
                    self.charging.append(body[-2])
        elif pid == cb['REMOVE_ENTITY' if p == 755 else 'REMOVE_ENTITIES']:
            for _ in range(1 if p == 755 else data.varint()):
                wire = data.varint()
                kind = self.types.pop(wire, None)
                if kind == dragon:
                    c['dragon_removed'] += 1
                elif kind == ball:
                    c['ball_removed'] += 1
            data.finish()
        elif pid == cb['BOSS_EVENT']:
            self.bar, op = boss_event(data, p, self.bar)
            if not op:
                self.boss_id = self.bar.hex()
            c['bar' + str(op)] += 1
        elif pid == cb['LEVEL_PARTICLES']:
            name = particles(data, p)
            c[name] += 1
            if name == 'breath_particle':
                check(c['inner_batch'] and tuple(self.pose[:3]) == self.home, 'missing gateway ledge')
                self.move(self.gate_pos)
        elif pid == cb['EXPLODE']:
            point, radius, count = explosion(data, p)
            x, y, z = self.blast
            if point == (x+.5, y+1., z+.5):
                check(radius in (None, 6.), 'wrong crystal blast size', radius)
                c['crystal_blast'] += 1
            else:
                check(not self.in_end and radius in (1., None) and abs(point[0]) < .1 and
                      -59 < point[1] < -55 and 5.9 <= point[2] <= 6.5, 'missed glass wall', point, radius)
                check(count is None or count > 0, 'blast reported no damage', point)
                self.reported_broken = count
                c['other_blast'] += 1
        elif pid == cb['BLOCK_UPDATE'] and not self.in_end:
            x, y, z = fp.unpack_block_pos(data.unpack('>q')[0])
            state = data.varint()
            data.finish()
            self.wall_update(x, y, z, state)
        elif pid == cb['SECTION_BLOCKS_UPDATE'] and not self.in_end:
            section, = data.unpack('>q')
            sx = section >> 42
            sy = ((section & 0xfffff) ^ 0x80000) - 0x80000
            sz = (((section >> 20) & 0x3fffff) ^ 0x200000) - 0x200000
            if p < 763:
                check(data.read(1)[0] == 0, 'suppressed edge relighting')
            amount = data.varint()
            check(0 <= amount <= 4096, 'section delta count', amount)
            for _ in range(amount):
                # All supported states fit in 16 bits and thus in 28 bits
                # when combined with one 12-bit local position.
                packed = data.varint()
                check(0 <= packed < 1 << 28, 'malformed state or position', packed)
                self.wall_update(sx * 16 + ((packed >> 8) & 15), sy * 16 + (packed & 15),
                                 sz * 16 + ((packed >> 4) & 15), packed >> 12)
            data.finish()
        elif pid == cb['LEVEL_EVENT']:
            code, packed, value, global_effect = data.unpack('>iqiB')
            data.finish()
            if code in (1015, 1016, 1017, 2006, 1028):
                check((value, global_effect) == (int(code == 2006), int(code == 1028)), 'level event', code)
                c[f'event_{code}'] += 1
        elif pid in (cb['BLOCK_ENTITY_DATA'], cb['BLOCK_EVENT']):
            point = fp.unpack_block_pos(data.unpack('>q')[0])
            if point == self.inner:
                if pid == cb['BLOCK_ENTITY_DATA']:
                    check(data.varint() == (8 if p <= 756 else be), 'gateway block entity kind', be)
                    crystals.gateway_tag(bytes(data.data[data.offset:]), point, self.away,
                                         classic=p < 766, named=p < 764)
                    c['refresh'] += 1
                else:
                    check(data.unpack('>BB') == (1, 0) and data.varint() == block, 'gateway cooldown', p)
                    data.finish()
                    c['cooldown'] += 1
                    check(c['refresh'] >= c['cooldown'], 'missing gateway refresh before cooldown')

    def validate(self, ghast):
        if self.error:
            raise self.error
        c = self.count
        check(self.arrived and ''.join(self.dimensions) == ('ONOEE' if self.portals else 'OEE') and
              c['positions'] >= 4 and c['inner'] and c['outer'] and c['cooldown'] and c['refresh'] and
              c['moves'] == (4 + 2 * self.walk_back if self.portals else 1),
              'gateway transfer', self.name, self.dimensions, c)
        if self.verify_sky:
            check(c['end_light_gateway'] >= 2, 'missing gateway lighting samples', self.name, c)
        if self.portals:
            if self.walk_back:
                check(c['left_panel'] == c['reentered'] == 1, 'Nether portal cooldown path', self.name, c)
            check(c['landed_N'] and c['landed_O'] and c['landed_E'] and c['before_death_inner'] and
                  self.terrain.count('N') >= 9 and self.landings[2:] == [battle.LANDING, self.away],
                  'incomplete portal passage', self.landings, c)
        check(c['join'] == c['bar0'] == c['bar1'] == c['dragon'] == c['dragon_removed'] == 1 and
              c['bar2'] and not self.bar and c['keepalive'], 'boss lifecycle', self.name, c)
        check(c['event_1017'] and c['event_2006'] and c['event_1028'] == 1 and c['death_particle']
              and c['dragon_fireball'] and c['ball_removed'], 'dragon shots and death', self.name, c)
        check(c['cloud'] >= 2 and c['perch'] and c['impact'] and c['active'] and c['waiting']
              and c['breath_particle'] == 1, 'incomplete clouds', self.name, c)
        check(len(self.towers) == 10 and c['crystal_meta'] >= 10 and c['crystal_blast'] == 1,
              'crystal lifecycle', self.name, self.towers, c)
        if self.p >= 777:
            check(c['paths'] == c['motions'] and c['fireball_motion'] > 1 and self.motion is None,
                  'missing path or motion update', self.name, c)
        if ghast:
            check(c['ghast'] and c['ghast_fireball'] == c['other_blast'] == 1 and
                  c['event_1015'] and c['event_1016'] and self.broken and
                  len(self.wall) == 30 and len(set(self.wall.values())) == 1 and
                  self.reported_broken == (len(self.broken) if self.p >= 773 else None) and
                  any(a == 1 and b == 0 for a, b in zip(self.charging, self.charging[1:])),
                  'ghast charge and fireball', self.name, self.charging, c)
        return dict(protocol=self.p, release=self.profile.release, known=self.known, counters=dict(c),
                    dragon=self.dragon_id, boss=self.boss_id,
                    towers=sorted(self.towers), charging=self.charging, broken=sorted(self.broken),
                    reported_broken=self.reported_broken,
                    dimensions=''.join(self.dimensions), landings=self.landings,
                    terrain=''.join(self.terrain), digest=sha256_file(self.path))


def barrier(bots, predicate, reason, timeout=20):
    deadline = time.monotonic() + timeout
    while True:
        for bot in bots:
            if bot.error:
                raise RuntimeError((bot.name, reason, bot.pose, bot.count)) from bot.error
        waiting = [bot for bot in bots if not predicate(bot)]
        if not waiting:
            return
        if time.monotonic() >= deadline:
            bot = waiting[0]
            raise TimeoutError((reason, bot.name, bot.pose, bot.count, bot.charging))
        time.sleep(.05)


def ghast_attack(admin, join, bots):
    player = join('FireTarget')
    fp.wait_initial_sync(player)
    command(admin, '/tp 10.5 -59 6.5', 'Teleported')
    command(admin, '/tp FireTarget 0.0 -59 0.5 0 -4', 'Teleported')
    player.send(0x1e, struct.pack('>dddffB', 0., -59., .5, 0., -4., 1))
    command(admin, '/gamemode survival FireTarget', 'Survival')
    command(admin, '/effect give FireTarget resistance 90 4', 'Applied effect')
    # A four-high obsidian enclosure with two blocks of sight line,
    # identical to the independent native ghast fixture.
    for region in ('-3 -60 17 2 -55 22 obsidian', '-2 -59 18 1 -56 21 air',
                   '-1 -58 17 0 -57 17 air'):
        command(admin, '/fill ' + region, 'Successfully filled')
    command(admin, '/summon ghast 0.0 -59 20.0', 'Summoned')
    # After launch, put a single layer of glass across the line of flight.
    # All versions receive individual block updates. Only 773+ carry the
    # affected count in the explosion itself.
    barrier(bots[:1], lambda b: b.count['ghast_fireball'], 'ghast launch')
    command(admin, '/fill -3 -59 5 2 -55 5 glass', 'Successfully filled')
    barrier(bots, lambda b: b.count['ghast_fireball'] and b.count['other_blast'] and b.broken and 1 in b.charging,
            'charging ghast and fireball')
    command(admin, '/gamemode creative FireTarget', 'Creative')
    print('PASS witnessed a charging ghast, blast and glass deltas', len(bots[0].broken), flush=True)


def nether_round_trip(admin, bots):
    fp.wait_initial_sync(admin)
    command(admin, '/tp 10.5 -59 13.5', 'Teleported')
    admin.move(10.5, -59., 13.5)
    for area in ('10 -60 12 13 -60 12', '10 -56 12 13 -56 12',
                 '10 -59 12 10 -57 12', '13 -59 12 13 -57 12'):
        command(admin, '/fill ' + area + ' obsidian', 'Successfully filled')
    admin.creative_slot(36, 1, fp.item_id('FLINT_AND_STEEL'))
    admin.use_item_on(10, -59, 12, 5, 1)
    command(admin, '/execute if block 11 -59 12 nether_portal[axis=x]', 'Test passed')
    for bot in bots:
        command(admin, f'/tp {bot.name} 11.5 -59 13.5', 'Teleported')
    barrier(bots, lambda b: b.count['landed_N'], 'enter Nether and receive destination terrain', 55)
    # The observers must leave the destination panel and walk back into
    # it. Standing on it holds the player cooldown at its initial value.
    barrier(bots, lambda b: b.count['landed_O'], 'return to original Overworld gate', 40)
    # Creation uses the first bottom cell. Reuse chooses whichever bottom
    # cell is closer to the scaled position, possibly its neighbour.
    points = sorted({b.landings[0] for b in bots})
    check(len(points) == 1 or (len(points) == 2 and points[0][1] == points[1][1] and
                             math.dist(*points) == 1.), 'different Nether gates', points)
    for landing in points:
        x, y, z = map(math.floor, landing)
        command(admin, f'/execute in the_nether if block {x} {y-1} {z} obsidian '
                       f'if block {x} {y} {z} nether_portal if block {x} {y+1} {z} nether_portal',
                'Test passed')
    print('PASS created and traversed Nether portal both ways', bots[0].landings, flush=True)


def fight(admin, join, bots, ghast):
    for bot in bots:
        bot.thread.start()
        barrier([bot], lambda b: b.loaded and b.pose, 'login and first terrain', 45)
    if bots[0].portals:
        nether_round_trip(admin, bots)
    players = battle.prepare(admin, join, restart=False)
    if ghast:
        # Only FireTarget can attract the ghast in the Overworld. The two
        # survival fighters have already entered the End.
        ghast_attack(admin, join, bots)
    actor, witness = players
    if bots[0].portals:
        for bot in bots:
            command(admin, f'/tp {bot.name} 6.5 -59 3.5', 'Teleported')
        barrier(bots, lambda b: b.count['landed_E'], 'walk into End portal and receive landing terrain', 45)
        print('PASS all observers entered through the player-activated End portal', flush=True)
    for bot in bots:
        command(admin, f'/execute in the_end run tp {bot.name} 3.5 65 3.5', 'Teleported')
    barrier(bots, lambda b: len(b.towers) == 10 and b.count['bar0'] and b.count['dragon'],
            'enter End and observe ten towers')
    root = battle.dragons(witness)[-1]['id']
    bar_id, _, _ = battle.bars(witness)
    towers = set(battle.live_crystals(witness))
    check(all(b.dragon_id == root and b.boss_id == bar_id and b.towers == towers for b in bots),
          'observer IDs disagree with the survival player')
    print('PASS same dragon, ten towers and boss bar', [bot.p for bot in bots], flush=True)
    base = bots[0].blast
    x, y, z = base
    battle.goto(admin, actor, (x+2.5, y, z+.5))
    wire = check(crystals.find_crystal(witness, base), 'missing tower', base)
    check(crystals.wait_until(lambda: crystals.find_crystal(actor, base) == wire, 8), 'unseen tower', wire)
    battle.attack(actor, wire)
    barrier(bots, lambda b: b.count['crystal_blast'], 'tower explosion')
    battle.goto(admin, actor, battle.FOOTHOLD[actor.name])
    barrier(bots, lambda b: all(b.count[k] for k in ('event_1017', 'event_2006', 'dragon_fireball',
                                                     'perch', 'impact', 'active', 'waiting')),
            'dragon attack, clouds and fireball', 38)
    print('PASS crystal blast, breath, clouds and dragon fireball', flush=True)
    crystals.kill(admin, players, root, False)
    barrier(bots, lambda b: b.count['dragon_removed'], 'death animation', 25)
    battle.check_exit(admin, True)
    # A real movement from the arrival ledge triggers each teleport. Every
    # observer must decode the main/outer gateway pair in its own chunks.
    for bot in bots:
        x, y, z = bot.home
        command(admin, f'/execute in the_end run tp {bot.name} {x} {y} {z}', 'Teleported')
    # Issue the movement signal only after the ledge has actually loaded
    # for everyone. Teleport acknowledgement alone does not make the new
    # chunk an active viewer of nearby cooldown and block entity events.
    barrier(bots, lambda b: b.count['inner_batch'], 'gateway ledge terrain')
    command(admin, '/execute in the_end run particle dragon_breath{power:1.25} 0.5 67 0.5 0 0 0 0 17 force @a',
            'Displaying particle minecraft:dragon_breath')
    barrier(bots, lambda b: b.arrived, 'gateway landing and outer island', 45)


def stock(args, rows):
    """Run the pinned release's own decoder and encoder on all frames."""
    from verify_native773 import official
    from viaproxy import check_java

    java = {False: check_java(args.java), True: check_java(args.java25)}
    result = {'adapted': {}, 'native': {}, 'pass': False}
    target = args.stock_out.resolve()
    for folder in (args.replay, args.tables, args.references):
        check(not target.is_relative_to(folder.resolve(strict=True)), 'output inside input', target, folder)
    target.mkdir(parents=True, exist_ok=False)
    try:
        for row in rows:
            protocol, release = row['protocol'], row['release']
            known = row['known']
            destination = target
            if known:
                check(protocol == 774, 'unexpected core selection', protocol)
                destination = target / 'known-core'
                destination.mkdir()
            runtime, version = java[protocol >= 775]
            trace = args.replay.resolve() / ('Core774.bin.gz' if known else f'Arena{protocol}.bin.gz')
            check(sha256_file(trace) == row['digest'], 'changed trace', trace)
            moves = 6 if 'left_panel' in row['counters'] else 4
            record = official(runtime, args.references, release, [trace], destination,
                              expected=(int(not known), int(known), moves if args.portals else 1),
                              terrain=row['terrain'])
            group = result['native'] if protocol == 774 else result['adapted']
            key = ('known' if known else 'full') if protocol == 774 else release
            group[key] = dict(record, java=version, trace_sha256=row['digest'])
            print('PASS original codec', release, record['frames'], 'frames', record['chunks'], 'chunks', flush=True)
        result['pass'] = True
    finally:
        (target / 'report.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')


def main():
    parser = arguments(__doc__)
    parser.add_argument('--tables', type=Path, required=True, help='Parent of nativeNNN-tables directories')
    parser.add_argument('--deps-cp', type=Path)
    parser.add_argument('--protocols', nargs='+', type=int, choices=sorted(IDS), default=sorted(IDS))
    parser.add_argument('--replay', type=Path)
    parser.add_argument('--stock-out', type=Path, help='Also replay the adapted sessions with original codecs')
    parser.add_argument('--references', type=Path, help='Directory containing RELEASE/server.jar')
    parser.add_argument('--java', type=Path, help='JDK 21 java executable')
    parser.add_argument('--java25', type=Path, help='JDK 25 java executable')
    parser.add_argument('--ghast', action='store_true')
    parser.add_argument('--portals', action='store_true')
    args = parser.parse_args()
    if args.stock_out and not all((args.replay, args.references, args.java, args.java25)):
        parser.error('--stock-out requires --replay, --references, --java and --java25')
    if args.replay:
        out = args.replay.resolve(strict=True)
        report = json.loads((out / 'report.json').read_text('utf-8'))
        args.protocols = [row['protocol'] for row in report['observers'] if not row['known']]
        args.ghast = report['ghast']
        args.portals = report['portals']
    if len(set(args.protocols)) != len(args.protocols) or not args.protocols:
        parser.error('expected a nonempty list of distinct protocols')
    tables = {p: args.tables / f'native{p}-tables' for p in args.protocols if p != 774}
    for p, path in tables.items():
        name, expected = TABLES[p]
        check(sha256_file(path / name) == expected, 'unverified native table', p)
    native = next(iter(tables.values()), args.tables / 'native770-tables')
    profiles = [(profile_for(tables.get(p, native), TARGET.get(p, '1.21.11')), False) for p in args.protocols]
    if 774 in args.protocols:
        profiles.append((profile_for(native, '1.21.11'), True))
    if args.replay:
        for (profile, known), row in zip(profiles, report['observers'], strict=True):
            bot = Observer(out, report['port'], profile, report['seed'], replay=True, known=known,
                           portals=args.portals)
            bot.verify_sky = 'end_light_gateway' in row['counters']
            bot.walk_back = 'left_panel' in row['counters']
            bot.run()
            check(json.loads(json.dumps(bot.validate(args.ghast))) == row, 'trace mismatch', bot.name)
            print('PASS replay', bot.name)
        if args.stock_out:
            stock(args, report['observers'])
        return
    out = stage(args, 'end-compat', ADMIN)
    if args.deps_cp:
        shutil.copyfile(args.deps_cp, out / 'tools/codegen/deps-cp.txt')
    (out / 'plugins').mkdir()
    seed = leveldat_seed(out / 'world')
    with server(out, args, 'battle', compatibility=tables, max_players=len(profiles)+5) as (admin, join):
        bots = [Observer(out, admin.port, profile, seed, known=known, portals=args.portals)
                for profile, known in profiles]
        try:
            fight(admin, join, bots, args.ghast)
        finally:
            for bot in bots:
                bot.running = False
            for bot in bots:
                if bot.thread.ident is not None:
                    bot.thread.join(timeout=2)
        observers = []
        for bot in bots:
            check(not bot.thread.is_alive(), 'unfinished observer', bot.name)
            observers.append(bot.validate(args.ghast))
            check(bot.broken == bots[0].broken, 'glass deltas disagree', bot.name, bot.broken)
            print('PASS End and gateway', bot.p, bot.profile.release, bot.count['frames'], flush=True)
    report = dict(port=admin.port, seed=seed, ghast=args.ghast, portals=args.portals, observers=observers,
                  survival_players=list(battle.ENTRIES), survival_protocol=774)
    (out / 'report.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print('PASS clean shutdown', out)


if __name__ == '__main__':
    main()
