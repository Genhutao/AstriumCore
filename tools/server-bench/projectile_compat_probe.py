#!/usr/bin/env python3
"""Shoot with real direct PLAY protocol variants alongside a 774 observer.

The operator only sets up the range. Every shot, reload and throw is sent by
a non-op client in its own packet format. Saves the decompressed wire traces
and a compact JSON report in a fresh directory, never modifying the input map.
"""

import argparse
from contextlib import ExitStack
import gzip
import json
import math
from pathlib import Path
import shutil
import socket
import struct
import subprocess
import zipfile
import sys
import tempfile
import time
import uuid

from player_death_probe import ADMIN, ROOT, expect, fp, orb_values, server, wait_until
from arrow_checks import arrow_spawns, meta, position

sys.path.insert(0, str(ROOT / 'tools/minecraft-versions'))
from release_wire import RecordedWire, ReplayWire, configure, login, read_join, read_position, teleport_ack
from release_chunks import read_chunk
from run_native773 import TABLES, TARGET, profile_for
from run_play393_dual import sha256_file, write_json
from viaproxy import LOOPBACK, check_java

# Independent registry IDs from the release reports: arrow, crossbow, pearl,
# pearl entity, charged_projectiles and intangible_projectile. Through 765 items use NBT.
IDS = {
    755: (683, 1032, 858, 90, None, None),
    756: (683, 1032, 858, 90, None, None),
    757: (683, 1033, 858, 90, None, None),
    758: (683, 1033, 858, 90, None, None),
    759: (719, 1078, 897, 94, None, None),
    760: (719, 1078, 897, 94, None, None),
    761: (736, 1112, 925, 95, None, None),
    762: (757, 1137, 948, 28, None, None),
    763: (761, 1143, 952, 28, None, None),
    764: (761, 1143, 952, 28, None, None),
    765: (798, 1182, 990, 29, None, None),
    766: (801, 1189, 993, 32, 29, 19), 767: (802, 1192, 993, 32, 29, 19),
    768: (824, 1233, 1033, 43, 39, 20), 769: (833, 1243, 1042, 42, 39, 20),
    770: (842, 1254, 1053, 42, 40, 19), 771: (859, 1273, 1070, 42, 40, 19),
    772: (859, 1274, 1070, 42, 40, 19), 773: (895, 1322, 1115, 43, 40, 19),
    774: (895, 1339, 1115, 44, 47, 22), 775: (896, 1340, 1116, 44, 49, 22),
    776: (923, 1370, 1144, 44, 49, 22), 777: (1009, 1491, 1265, 45, 51, 22),
    778: (1032, 1517, 1289, 45, 52, 22),
}


# The item registry and entity type registry use independent numbers.
SPECTRAL = {
    755: (1006, 84),
    756: (1006, 84),
    757: (1006, 84),
    758: (1006, 84),
    759: (1049, 87),
    760: (1049, 87),
    761: (1083, 88),
    762: (1108, 94),
    763: (1113, 94),
    764: (1113, 94),
    765: (1152, 95),
    766: (1159, 99), 767: (1159, 99), 768: (1201, 117), 769: (1211, 116),
    770: (1222, 117), 771: (1240, 118), 772: (1240, 118), 773: (1287, 120),
    774: (1292, 123), 775: (1293, 123), 776: (1322, 123), 777: (1443, 126), 778: (1468, 128),
}


# Experience bottle item, thrown entity, orb entity. Protocols before
# 1.21.5 carry the orb value in a dedicated spawn instead of entity data.
BOTTLE = {
    755: (940, 91, 25),
    756: (940, 91, 25),
    757: (940, 91, 25),
    758: (940, 91, 25),
    759: (983, 95, 27),
    760: (983, 95, 27),
    761: (1016, 96, 28),
    762: (1040, 33, 34),
    763: (1044, 33, 34),
    764: (1044, 33, 34),
    765: (1083, 34, 35),
    766: (1088, 37, 38), 767: (1088, 37, 38), 768: (1129, 47, 48), 769: (1138, 46, 47),
    770: (1149, 46, 47), 771: (1167, 46, 47), 772: (1167, 46, 47), 773: (1213, 47, 48),
    774: (1217, 48, 49), 775: (1218, 48, 49), 776: (1247, 48, 49), 777: (1368, 49, 50),
    778: (1393, 49, 50),
}


# Snowball item, egg item, snowball, thrown egg, chicken, chicken variant serializer.
# From 770 onward the two egg colours follow the ordinary egg in the registry.
HATCH = {
    755: (780, 794, 83, 89, 10, None),
    756: (780, 794, 83, 89, 10, None),
    757: (780, 794, 83, 89, 10, None),
    758: (780, 794, 83, 89, 10, None),
    759: (817, 832, 86, 93, 12, None),
    760: (817, 832, 86, 93, 12, None),
    761: (845, 860, 87, 94, 13, None),
    762: (868, 883, 92, 24, 15, None),
    763: (872, 887, 92, 24, 15, None),
    764: (872, 887, 92, 24, 15, None),
    765: (909, 924, 93, 25, 16, None), 766: (912, 927, 97, 28, 19, None),
    767: (912, 927, 97, 28, 19, None), 768: (936, 951, 114, 38, 25, None),
    769: (945, 960, 113, 37, 25, None), 770: (954, 969, 114, 37, 25, 28),
    771: (971, 986, 115, 37, 25, 28), 772: (971, 986, 115, 37, 25, 28),
    773: (1016, 1031, 117, 38, 25, 27), 774: (1016, 1031, 120, 39, 26, 27),
    775: (1017, 1032, 120, 39, 26, 30), 776: (1044, 1060, 120, 39, 26, 30),
    777: (1132, 1148, 123, 40, 26, 30), 778: (1155, 1172, 125, 40, 26, 30),
}


def install_hatch_listener(out):
    cp = (ROOT / 'tools/codegen/deps-cp.txt').read_text(encoding='utf-8-sig').strip().strip('"')
    classes = out / 'egg-plugin'
    source = Path(__file__).with_name('player-death-probe') / 'HatchCompat.java'
    subprocess.run(['javac', '-proc:none', '-encoding', 'UTF-8', '--release', '21',
                    '-cp', cp, '-d', str(classes), str(source)], check=True)
    with zipfile.ZipFile(out / 'plugins/HatchCompat.jar', 'w') as jar:
        jar.writestr('plugin.yml', "name: HatchCompat\nversion: '1'\nmain: probe.HatchCompat\napi-version: '1.21'\n")
        jar.write(classes / 'probe/HatchCompat.class', 'probe/HatchCompat.class')


def simple_stack(p, item, count):
    if p <= 765:
        return b'\1' + fp.vi(item) + bytes((count,0))
    return fp.vi(count) + fp.vi(item) + b'\0\0'


def legacy_charge(spectral):
    # These packets carry named NBT fields, before item components existed.
    key = b'minecraft:spectral_arrow' if spectral else b'minecraft:arrow'
    carrier = b'\x08\0\2id' + struct.pack('>H',len(key)) + key + b'\x01\0\5Count\1\0'
    return b'\x09\0\x12ChargedProjectiles\x0a\0\0\0\3' + 3 * carrier + b'\1\0\7Charged\1'


def lp_vec3(row):
    first, = row.unpack('>B')
    if not first:
        return 0., 0., 0.
    bits = first | row.unpack('>B')[0] << 8 | row.unpack('>I')[0] << 16
    scale = bits & 3
    if bits & 4:
        scale |= row.varint() << 2
    assert scale > 0
    return tuple(scale * (((bits >> n) & 32767) / 16383. - 1.) for n in (3, 18, 33))


class Client:
    def __init__(self, stack, out, port, profile, reference=None):
        self.p = profile.protocol
        self.arrow = 2 if self.p <= 758 else 3 if self.p <= 765 else 4 if self.p < 768 else 6
        _, _, self.snowball, self.egg, self.chicken, _ = HATCH[self.p]
        self.breaks, self.data, self.chicks = [], {}, {}
        self.spectral_item, self.spectral = SPECTRAL[self.p]
        self.bottle_item, self.bottle, self.orb = BOTTLE[self.p]
        self.orb_ids, self.amounts = set(), {}
        self.splashes, self.xp = [], 0
        self.name = f'Bolt{self.p}'
        self.sb, self.cb = profile.sb, profile.cb
        self.reference = reference
        self.port = port
        self.seen = []
        trace = stack.enter_context(gzip.open(out / f'{self.name}.bin.gz', 'xb' if reference is None else 'rb'))
        if reference is None:
            sock = stack.enter_context(socket.create_connection((LOOPBACK, port), timeout=8))
            self.wire = RecordedWire(sock, time.monotonic() + 25, trace)
        else:
            self.wire = ReplayWire(trace)
        self.uid = login(self.wire, port, profile, self.name)
        if self.p >= 764:
            configure(self.wire, profile)
        self.legacy_chunks = set()
        self.legacy_hurt, self.damage_fence = [], False
        self.use_fence = 0
        self.entity, self.seq, self.loaded = 0, 0, False
        self.pose = None
        self.acks, self.stuck, self.removed = set(), set(), set()
        self.ground_pose, self.stopped, self.initial = set(), set(), set()
        self.motion_pending = None
        self.shots, self.inventory, self.health = [], [], []
        self.cooldowns = []
        self.wait(lambda: self.loaded and self.entity and self.pose, 'initial PLAY')

    def send(self, name, data=b''):
        self.wire.send(self.sb[name], data)

    def wait(self, predicate, purpose, timeout=12):
        self.wire.deadline = time.monotonic() + timeout
        try:
            for _ in range(12000):
                if predicate():
                    return
                self.pump()
        except Exception as error:
            raise RuntimeError((self.name, purpose, self.entity, self.pose, self.acks, self.shots,
                                self.stuck, self.removed, self.health, self.splashes, self.amounts,
                                self.xp, str(error))) from error
        raise AssertionError((self.name, purpose, 'excess frames'))

    def pump(self):
        pid, row = self.wire.receive()
        cb, p = self.cb, self.p
        if self.motion_pending is not None:
            assert pid == cb['SET_ENTITY_MOTION'], (p, self.motion_pending, pid)
            entity = row.varint()
            assert entity == self.motion_pending
            self.motion_pending = None
            velocity = lp_vec3(row)
            row.finish()
            if entity in self.ground_pose:
                assert velocity == (0., 0., 0.)
                self.stopped.add(entity)
            else:
                assert all(map(math.isfinite, velocity)) and any(velocity)
            return
        if pid == cb['DISCONNECT']:
            raise ValueError(f'disconnected: {bytes(row.data[row.offset:])[:140]!r}')
        if pid == cb['LOGIN']:
            self.entity = read_join(row, p)['entity_id']
        elif pid == cb['PLAYER_POSITION']:
            self.pose, token = read_position(row, p, self.pose)
            self.send('ACCEPT_TELEPORTATION', teleport_ack(p, token, self.pose))
        elif p < 764 and pid == cb['LEVEL_CHUNK' if p <= 756 else 'LEVEL_CHUNK_WITH_LIGHT']:
            # No batch envelope on this wire. Wait for actual terrain,
            # including the spawn chunk, before issuing range commands.
            chunk = read_chunk(row, p)
            if chunk['full']:
                self.legacy_chunks.add((chunk['x'], chunk['z']))
            if not self.loaded and self.pose is not None and len(self.legacy_chunks) >= 9:
                self.loaded = (math.floor(self.pose[0]) >> 4, math.floor(self.pose[2]) >> 4) in self.legacy_chunks
        elif pid == cb.get('CHUNK_BATCH_FINISHED'):
            assert row.varint() >= 0
            row.finish()
            self.send('CHUNK_BATCH_RECEIVED', struct.pack('>f', 20.0))
            if not self.loaded and 'PLAYER_LOADED' in self.sb:
                self.send('PLAYER_LOADED')
            self.loaded = True
        elif pid in (cb['KEEP_ALIVE'], cb['PING']):
            keepalive = pid == cb['KEEP_ALIVE']
            self.send('KEEP_ALIVE' if keepalive else 'PONG', bytes(row.read(8 if keepalive else 4)))
            row.finish()
        elif pid == cb.get('BLOCK_CHANGED_ACK'):
            self.acks.add(row.varint())
            row.finish()
        elif pid in (cb['CONTAINER_SET_CONTENT'], cb['CONTAINER_SET_SLOT']):
            self.inventory.append(bytes(row.data[row.offset:]))
        elif p <= 761 and pid == cb['COMMAND_SUGGESTIONS']:
            token = row.varint()
            if p <= 758 and token == 700 + self.seq:
                assert self.use_fence < self.seq
                self.use_fence = self.seq
            else:
                assert token == 913 and not self.damage_fence
                self.damage_fence = True
        elif pid == cb['SET_HEALTH']:
            self.health.append(row.unpack('>f')[0])
        elif pid == cb['COOLDOWN']:
            key = row.varint() if p < 768 else row.string()
            assert key == (IDS[p][2] if p < 768 else 'minecraft:ender_pearl'), (p, key)
            self.cooldowns.append(row.varint())
            row.finish()
            assert self.cooldowns in ([20], [20, 0]), self.cooldowns
        elif pid == cb.get('ADD_EXPERIENCE_ORB'):
            entity = row.varint()
            xyz = row.unpack('>ddd')
            amount = row.unpack('>h')[0]
            row.finish()
            assert p < 770 and amount > 0 and entity not in self.orb_ids and all(map(math.isfinite, xyz))
            self.orb_ids.add(entity)
            self.amounts[entity] = amount
        elif pid == cb['SET_EXPERIENCE']:
            progress = row.unpack('>f')[0]
            level, self.xp = row.varint(), row.varint()
            row.finish()
            assert 0 <= progress <= 1 and level >= 0 and self.xp >= 0
        elif pid == cb['LEVEL_EVENT']:
            kind, loc, colour, broadcast = row.unpack('>iQiB')
            row.finish()
            if kind == 2002:
                assert colour == -13083194 and broadcast == 0
                self.splashes.append(loc)
        elif pid == cb['REMOVE_ENTITY' if p == 755 else 'REMOVE_ENTITIES']:
            for _ in range(1 if p == 755 else row.varint()):
                self.removed.add(row.varint())
            row.finish()
        elif pid == (cb['TELEPORT_ENTITY'] if p < 768 else cb['ENTITY_POSITION_SYNC']):
            entity = row.varint()
            if not any(s[0] == entity and s[2] in (self.arrow, self.spectral) for s in self.shots):
                return
            if p >= 777:
                assert row.varint() == 0, 'expected PositionPath.LINEAR'
                self.motion_pending = entity
            x, y, z = row.unpack('>ddd')
            if p < 768:
                _, _, ground = row.unpack('>bbB')
            elif p >= 777:
                angles = row.unpack('>fff' if p >= 778 else '>ff')
                assert all(map(math.isfinite, angles))
                ground, = row.unpack('>B')
            else:
                vx, vy, vz, _, _, ground = row.unpack('>dddffB')
                if ground:
                    assert (vx, vy, vz) == (0., 0., 0.)
                    self.stopped.add(entity)
            row.finish()
            if ground:
                assert ground == 1 and math.isfinite(x) and -59 < y < -56 and 5.94 < z < 5.97, (x, y, z)
                self.ground_pose.add(entity)
        elif p < 768 and pid == cb['SET_ENTITY_MOTION']:
            entity = row.varint()
            if entity in self.ground_pose:
                assert row.unpack('>hhh') == (0, 0, 0)
                row.finish()
                self.stopped.add(entity)
        elif pid == cb['ENTITY_EVENT']:
            entity, status = row.unpack('>iB')
            row.finish()
            if p <= 761 and entity == self.entity and status in (2, 33, 36, 37, 44, 57):
                self.legacy_hurt.append(status)
            if status == 3:
                self.breaks.append(entity)
        elif pid == cb['SET_ENTITY_DATA']:
            entity = row.varint()
            if entity in self.chicks or any(s[0] == entity and s[2] in (self.egg,self.snowball) for s in self.shots):
                self.data[entity] = bytes(row.data[row.offset:])
                return
            if entity in self.orb_ids:
                assert p >= 770 and entity not in self.amounts
                assert row.unpack('>BB') == (8, 1)
                self.amounts[entity] = row.varint()
                assert self.amounts[entity] > 0 and row.unpack('>B')[0] == 255
                row.finish()
                return
            if any(s[0] == entity and s[2] in (self.arrow, self.spectral) for s in self.shots):
                # 1.19.3 to 1.21.1 have no in_ground tracker. Slot 10 is a
                # colour field. Require the short layout *and* the independent
                # position and motion corrections before marking an impact.
                impact = entity in self.ground_pose
                critical = int(not impact)
                expected = bytes((0, 0, 0, 8, 0, critical))
                if p >= 768:
                    expected += bytes((10, 8, int(impact)))
                actual = bytes(row.data[row.offset:])
                assert actual == expected + b'\xff', (entity, actual.hex())
                if impact:
                    assert entity in self.stopped and entity in self.initial
                    self.stuck.add(entity)
                else:
                    self.initial.add(entity)
        elif pid in (cb['ADD_ENTITY'], cb.get('ADD_MOB')):
            wire = row.varint()
            key = str(uuid.UUID(bytes=bytes(row.read(16))))
            kind = row.varint()
            if kind == self.orb:
                assert p >= 770 and wire not in self.orb_ids, ('orb requires a dedicated packet', p, wire)
                self.orb_ids.add(wire)
                return
            if kind == self.chicken:
                if p <= 758:
                    assert pid == cb['ADD_MOB']
                    row.unpack('>dddBBBhhh')
                    row.finish()
                self.chicks[wire] = key
                return
            if kind not in (self.arrow, self.spectral, self.bottle, self.snowball, self.egg, IDS[p][3]):
                return
            pos = row.unpack('>ddd')
            if p >= 773:
                velocity = lp_vec3(row)
            if p <= 758:
                assert pid == cb['ADD_ENTITY']
                _, _, owner = row.unpack('>BBi')
            else:
                row.read(3)
                owner = row.varint()
            if p < 773:
                velocity = tuple(value / 8000. for value in row.unpack('>hhh'))
            row.finish()
            if owner == self.entity:
                assert wire > 0 and all(previous[0] != wire for previous in self.shots)
                self.shots.append((wire, key, kind, pos, velocity))

    def use(self):
        self.seq += 1
        if self.p <= 758:
            # USE_ITEM had no sequence. Confirm the server processed a later
            # request on the same connection before timing the bow draw.
            self.send('USE_ITEM', fp.vi(0))
            self.send('COMMAND_SUGGESTION', fp.vi(700 + self.seq) + fp.mcstr('/li'))
            self.wait(lambda: self.use_fence == self.seq, 'pre-1.19 use fence')
            return
        aim = b'' if self.p <= 766 else struct.pack('>ff', 0., 0.)
        self.send('USE_ITEM', fp.vi(0) + fp.vi(self.seq) + aim)
        self.wait(lambda: self.seq in self.acks, 'use sequence acknowledgement')

    def release(self):
        self.seq += 1
        seq = b'' if self.p <= 758 else fp.vi(self.seq)
        self.send('PLAYER_ACTION', fp.vi(5) + struct.pack('>qB', 0, 0) + seq)

    def check(self, admin, x):
        p = self.p
        arrow, bow, pearl, pearl_kind, charges, free = IDS[p]
        if admin:
            # The first chunks can precede publication of the online player.
            # Do not race the operator against that last stage of login.
            assert wait_until(lambda: self.name in expect(admin,'/list','There are'), 6), self.name
            expect(admin, '/gamemode survival ' + self.name, 'Survival')
            expect(admin, '/clear ' + self.name, 'Cleared')
            expect(admin, f'/tp {self.name} {x} -59 0.5 0 0', 'Teleported')
        self.wait(lambda: self.pose[:3] == [x, -59., .5], 'range teleport')

        def equip(item):
            if admin:
                expect(admin, f'/item replace entity {self.name} mainhand with {item}', 'Replaced')

        def compare(start, index, count, speed, kind):
            self.wait(lambda: len(self.shots) >= index + count, 'projectile spawns')
            local = self.shots[index:]
            assert len(local) == count, local
            native_kind = {self.arrow: 6, self.spectral: 123, self.bottle: 48, pearl_kind: 44,
                           self.snowball: 120, self.egg: 39}[kind]
            if admin:
                assert wait_until(lambda: len(arrow_spawns(admin, start, native_kind)) >= count)
                control = arrow_spawns(admin, start, native_kind)
            else:
                control = self.reference['observer'][index:index+count]
            self.seen.extend(control)
            assert len(control) == count, control
            for observed, reference in zip(local, control):
                wire, uid, actual_kind, xyz, velocity = observed
                assert (wire, uid, xyz, self.entity) == (reference[0], reference[1], tuple(reference[2]), reference[5])
                assert actual_kind == kind and math.isclose(xyz[0], x, abs_tol=.002)
                tolerance = .045 if kind in (self.snowball,self.egg) else .024 if kind == self.bottle else .002
                assert math.isclose(math.hypot(*velocity), speed, abs_tol=tolerance), observed
                assert math.dist(velocity, reference[3]) < .002, (observed, reference)
            return [shot[0] for shot in local]

        equip('bow')
        if admin:
            expect(admin, f'/give {self.name} arrow 4', 'Gave')
        start = len(admin.packets) if admin else 0
        self.use()
        if admin:
            time.sleep(1.25)
        self.release()
        straight = compare(start, 0, 1, 3, self.arrow)
        self.wait(lambda: straight[0] in self.stuck, 'arrow embedded')

        def multishot(item, kind, index):
            prior = len(self.inventory)
            equip('crossbow[enchantments={multishot:1}]')
            if admin and kind == self.spectral:
                expect(admin, f'/give {self.name} spectral_arrow 2', 'Gave')
            self.use()
            if p <= 765:
                signature = legacy_charge(kind == self.spectral)
                outer = b'\1' + fp.vi(bow) + b'\1\x0a'
            else:
                # Match the three nested item IDs and the two unit markers together.
                # 26.x ChargedProjectiles contains ItemStackTemplate entries,
                # so the nested item ID precedes its count even on 1-count arrows.
                entry = fp.vi(item) + fp.vi(1) if p >= 775 else fp.vi(1) + fp.vi(item)
                paid = entry + b'\0\0'
                virtual = entry + b'\1\0' + fp.vi(free)
                # Codec.unit without a stream codec uses an empty compound.
                # Historical recordings predate both this fix and cooldowns.
                if admin or 'cooldown' in self.reference:
                    virtual += b'\x0a\x00'
                signature = fp.vi(charges) + fp.vi(3) + paid + virtual + virtual
                outer = fp.vi(bow)
            self.wait(lambda: any(outer in packet and signature in packet for packet in self.inventory[prior:]),
                      f'three loaded projectiles of type {item} in an inventory packet')
            self.release()
            start = len(admin.packets) if admin else 0
            self.use()
            ids = compare(start, index, 3, 3.15, kind)
            self.wait(lambda: set(ids) <= self.stuck, f'three impacts for type {kind}')
            return ids

        volley = multishot(arrow, self.arrow, 1)
        # Earlier recordings consist of four arrows and a pearl. Keep these replayable.
        if admin or len(self.reference['observer']) > 5:
            if admin:
                expect(admin, '/clear ' + self.name, 'Cleared')
            volley += multishot(self.spectral_item, self.spectral, 4)
        reward = {}
        if admin or 'bottle' in self.reference:
            prior = len(self.inventory)
            equip('experience_bottle 2')
            self.wait(lambda: any(simple_stack(p,self.bottle_item,2) in frame
                                  for frame in self.inventory[prior:]), 'bottle stack')
            start = len(admin.packets) if admin else 0
            self.use()
            bottle = compare(start, 1 + len(volley), 1, .7, self.bottle)[0]
            self.wait(lambda: bottle in self.removed and len(self.splashes) == 1 and self.orb_ids and
                      self.orb_ids <= self.removed and self.orb_ids == set(self.amounts)
                      and self.xp == sum(self.amounts.values()), 'bottle splash, orbs and XP total')
            values = [list(row) for row in sorted(self.amounts.items())]
            assert 3 <= self.xp <= 11 and 5 <= (self.splashes[0] >> 12 & 0x3ffffff) <= 6
            if admin:
                assert wait_until(lambda: sorted(orb_values(admin, start)) == sorted(self.amounts.items()))
            reward = {'bottle': bottle, 'xp': self.xp, 'orbs': values, 'splash': self.splashes[0]}
        prior = len(self.inventory)
        equip('ender_pearl 2')
        self.wait(lambda: any(simple_stack(p,pearl,2) in packet for packet in self.inventory[prior:]),
                  'pearl stack in inventory')
        start = len(admin.packets) if admin else 0
        self.use()
        thrown = compare(start, 1 + len(volley) + bool(reward), 1, 1.5, pearl_kind)
        self.wait(lambda: thrown[0] in self.removed and self.pose[2] > 4.9 and 15. in self.health,
                  'pearl arrival, removal and damage')
        assert self.pose[2] < 5.1 and len(self.shots) == 2 + len(volley) + bool(reward)
        if admin or 'cooldown' in self.reference:
            assert self.cooldowns and self.cooldowns[0] == 20, self.cooldowns
            reward['cooldown'] = self.cooldowns[0]
        hatching = {}
        if admin or 'egg' in self.reference:
            snow_item, egg_item, snowball, egg, chicken, serializer = HATCH[p]
            colour = 0 if serializer is None else 1 + p % 2
            names = ('egg', 'blue_egg', 'brown_egg')
            for name, item, kind in [('snowball',snow_item,snowball), (names[colour],egg_item+colour,egg)]:
                prior = len(self.inventory)
                equip(name + ' 2')
                self.wait(lambda: any(simple_stack(p,item,2) in b for b in self.inventory[prior:]), name+' stack')
                current = set(self.chicks)
                start = len(admin.packets) if admin else 0
                self.use()
                wire, = compare(start,len(self.seen),1,1.5,kind)
                self.wait(lambda: wire in self.removed, name+' break')
                assert self.breaks.count(wire) == 1 and wire in self.data
                stack = b'\x08\x07' + simple_stack(p,item,1) if kind == egg and colour else b''
                assert self.data[wire] == b'\0\0\0' + stack + b'\xff', self.data[wire].hex()
                if kind == snowball:
                    hatching['snowball'] = wire
                    continue
                if admin:
                    assert wait_until(lambda: arrow_spawns(admin,start,26))
                    births = arrow_spawns(admin,start,26)
                    assert len(births) == 1
                    child = births[0][0]
                    assert wait_until(lambda: meta(admin,start,child))
                    native_variant = bytes((17,27,(0 if colour == 1 else 2))) if colour else b''
                    assert meta(admin,start,child)[0] == b'\x10\x08\1' + native_variant + b'\xff'
                else:
                    child = self.reference['child']
                self.wait(lambda: child in self.chicks and child in self.data, 'baby chicken')
                assert set(self.chicks) - current == {child}
                variant = bytes((17,serializer,0 if colour == 1 else 2)) if colour else b''
                baby = bytes((16, 7 if p <= 760 else 8, 1))
                assert self.data[child] == baby + variant + b'\xff', (p,self.data[child].hex())
                if admin:
                    assert self.chicks[child] == births[0][1]
                hatching.update(egg=wire,material=name,child=child,child_uuid=self.chicks[child])
        if p <= 761:
            # Pearl cost uses the owner's direct health update. A separate
            # real poison tick exercises the 774 DamageEvent + status pair.
            # Wait for a response after that pair before counting events.
            self.legacy_hurt.clear()
            if admin:
                expect(admin, f'/effect give {self.name} poison 3 0', 'Applied effect poison')
            self.wait(lambda: self.legacy_hurt and self.health[-1] == 14., 'poison tick and damage status')
            self.send('COMMAND_SUGGESTION', fp.vi(913) + fp.mcstr('/li'))
            self.wait(lambda: self.damage_fence, 'post-damage response')
            assert self.legacy_hurt == [2], ('expected one poison damage response', self.legacy_hurt)
            reward.update(hurt=self.legacy_hurt, poison_health=self.health[-1])
        if not admin:
            assert self.wire.trace.read(1) == b'', 'trailing replay data'
        return {'protocol': p, 'port': self.port, 'player': self.name, 'wire': self.name + '.bin.gz',
                'observer': self.seen, **reward, **hatching,
                'arrows': straight + volley, 'pearl': thrown[0], 'arrived': self.pose, 'health': 15}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--tables', required=True, type=Path, help='Parent of the nativeNNN-tables directories')
    parser.add_argument('--protocols', type=int, nargs='+', choices=sorted(IDS), default=sorted(IDS))
    parser.add_argument('--world-dir', type=Path, default=ROOT / 'fixtures/world-20261209')
    parser.add_argument('--host', type=Path, default=ROOT / 'build/native/msvc-x64-rel/mcchajian_host.exe')
    parser.add_argument('--classes', type=Path, default=ROOT / 'java/rt/build/classes')
    parser.add_argument('--demo', type=Path, default=ROOT / 'java/demo/build/classes')
    parser.add_argument('--out', type=Path, default=ROOT / 'build')
    parser.add_argument('--replay', type=Path, help='Validate saved results and both directions without starting a host')
    parser.add_argument('--stock-out', type=Path, help='Also replay each capture with the original server codec')
    parser.add_argument('--references', type=Path, help='Folder containing RELEASE/server.jar')
    parser.add_argument('--java', type=Path, help='JDK 21 java executable')
    parser.add_argument('--java25', type=Path, help='JDK 25 java executable')
    args = parser.parse_args()
    if args.stock_out and not all((args.replay, args.references, args.java, args.java25)):
        parser.error('--stock-out requires --replay, --references, --java and --java25')
    if args.replay:
        recorded = json.loads((args.replay / 'results.json').read_text(encoding='utf-8'))
        args.protocols = [row['protocol'] for row in recorded]
        if not args.protocols or not set(args.protocols) <= set(IDS):
            parser.error('Unsupported or empty protocol report')
    if len(args.protocols) != len(set(args.protocols)):
        parser.error('Each protocol should appear only once')
    tables = {p: args.tables / f'native{p}-tables' for p in args.protocols if p != 774}
    native = next(iter(tables.values()), args.tables / 'native770-tables')
    profiles = [profile_for(tables.get(p, native), TARGET.get(p, '1.21.11')) for p in args.protocols]
    for p, folder in tables.items():
        if sha256_file(folder / TABLES[p][0]) != TABLES[p][1]:
            parser.error(f'Unverified native table for {p}')
    if args.replay:
        for index, (profile, reference) in enumerate(zip(profiles, recorded, strict=True)):
            with ExitStack() as stack:
                client = Client(stack, args.replay, reference['port'], profile, reference)
                assert client.check(None, -9.5 + index * 2) == reference
            print('PASS replay', profile.release, profile.protocol)
        if args.stock_out:
            from verify_native773 import official
            destination = args.stock_out.resolve()
            if any(destination.is_relative_to(path.resolve(strict=True))
                   for path in (args.tables, args.replay, args.references)):
                parser.error('Output inside inputs')
            destination.mkdir(parents=True)
            java = [check_java(runtime)[0] for runtime in (args.java, args.java25)]
            results = {}
            for profile in profiles:
                trace = args.replay.resolve() / f'Bolt{profile.protocol}.bin.gz'
                result = official(java[profile.protocol >= 775], args.references, profile.release,
                                  [trace], destination, expected=(1, 0, 0))
                results[profile.release] = dict(result, trace_sha256=sha256_file(trace))
                print('PASS stock', profile.release, result['frames'], 'frames', flush=True)
            write_json(destination / 'report.json', results)
        return
    args.out.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix='projectile-compat-', dir=args.out.resolve()))
    print('Disposable projectile compatibility files:', out, flush=True)
    for part in ('region', 'data'):
        shutil.copytree(args.world_dir / part, out / 'world' / part)
    shutil.copyfile(args.world_dir / 'level.dat', out / 'world/level.dat')
    (out / 'ops.json').write_text(json.dumps([{'uuid': str(uuid.UUID(bytes=fp.offline_uuid(ADMIN))),
            'name': ADMIN, 'level': 4, 'bypassesPlayerLimit': False}]), encoding='utf8')
    (out / 'plugins').mkdir()
    (out / 'tools/codegen').mkdir(parents=True)
    shutil.copyfile(ROOT / 'tools/codegen/deps-cp.txt', out / 'tools/codegen/deps-cp.txt')
    observed = []
    install_hatch_listener(out)
    with server(out, args, 'compat', compatibility=tables) as (admin, _):
        # The observer must not compete with the thrower for XP through
        # the impact wall when its lane coincides with a test client.
        position(admin, admin, 4.5, 17.5)
        expect(admin, '/gamerule naturalRegeneration false', 'is now set to: false')
        expect(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        # Two blocks per release with room for both side arrows.
        right = max(20, 2 * len(profiles) - 7)
        expect(admin, f'/fill -20 -59 6 {right} -56 6 stone', 'Successfully filled')
        for index, profile in enumerate(profiles):
            with ExitStack() as stack:
                client = Client(stack, out, admin.port, profile)
                observed.append(client.check(admin, -9.5 + index * 2))
                print('PASS', profile.release, profile.protocol, 'bow, normal and spectral multishot, XP bottle, pearl, snowball, egg, hatch and 774 observer', flush=True)
            (out / 'results.json').write_text(json.dumps(observed, indent=2), encoding='utf-8')
    print('PASS clean shutdown, protocols checked:', len(observed))


if __name__ == '__main__':
    main()
