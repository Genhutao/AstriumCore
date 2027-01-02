"""Experience bottles on real 774 clients, with a constrained XP pool and restart."""
import math
import struct
import time
import uuid
import zlib

from arrow_checks import arrow_spawns, meta, position, removed
from pearl_checks import Pearls, cooldowns
from player_death_probe import (ADMIN, VICTIM, change_dimension, collects, expect, fp,
                                orb_values, saved_orbs, server, wait_until)


def splashes(bot, start):
    values = []
    for pid, body, _ in bot.packets[start:]:
        if pid != 0x2d:
            continue
        kind, pos, colour, global_ = struct.unpack('>iQiB', body)
        if kind == 2002:
            assert colour == -13083194 and global_ == 0
            x, y, z = pos >> 38, pos & 4095, pos >> 12 & 0x3ffffff
            values.append((x, y-4096 if y >= 2048 else y, z))
    return values


OWNER = str(uuid.UUID(bytes=fp.offline_uuid(ADMIN)))


class Bottles(Pearls):
    def read(self, operation='state', **wanted):
        body = expect(self.admin, '/bottleprobe ' + operation, 'BT ')
        row = dict(x.split('=', 1) for x in body.split('BT ', 1)[1].split(' end', 1)[0].split() if '=' in x)
        assert row.get('fault') == '-', (operation, row)
        for field, value in wanted.items():
            assert row.get(field) == value, (operation, field, value, row)
        return row

    def prepare(self, case):
        return self.read('prepare ' + case, reward='0', held='EXPERIENCE_BOTTLE/3', p='-', total='0')

    def shoot(self, case, victim):
        self.prepare(case)
        start, before = len(self.admin.packets), len(victim.packets)
        if case == 'api':
            self.read('api')
        else:
            self.use(hand=int(case == 'off'))
        assert wait_until(lambda: arrow_spawns(self.admin, start, 48) and arrow_spawns(victim, before, 48))
        own, peer = arrow_spawns(self.admin, start, 48), arrow_spawns(victim, before, 48)
        assert own == peer and len(own) == 1, (own, peer)
        wire, key, xyz, velocity, _, owner = own[0]
        assert owner == self.admin.entity_id and math.dist(xyz, (.5, -57.48, .5)) < .012, own
        assert meta(victim, before, wire)[0] == b'\0\0\0\xff'
        assert not cooldowns(self.admin, start)
        if case == 'api':
            assert math.dist(velocity, (0, 0, 1.25)) < .001
        elif case == 'plane':
            # At tick six z + t*v rounds down to 3.9999999999999996.
            # The actual north face, callback and both viewers must agree.
            assert math.dist(velocity, (0, 0, .6049)) < .001
        elif case == 'hold':
            assert math.hypot(*velocity) < .001
        else:
            assert abs(math.hypot(*velocity) - .7) < .024 and .21 < velocity[1] < .244, own
        return start, before, wire, key

    def settle(self, case, victim, entity=False):
        start, before, wire, key = self.shoot(case, victim)
        assert wait_until(lambda: removed(victim, before, wire) and removed(self.admin, start, wire))
        held = '3' if case in ('api', 'free', 'creative') else '2'
        row = self.read(p='-', held='EXPERIENCE_BOTTLE/' + held)
        assert row['calls'].split('/')[:2] == (['0', '1'] if case == 'api' else ['1', '1']), row
        if case == 'remove':
            assert row['calls'] == '1/1/1/0' and not splashes(victim, before) and not orb_values(victim, before)
            return
        passed = int(row['passed'])
        assert (passed > 0) == (case == 'skip'), row
        assert row['calls'].endswith(f'/{passed + 1}/1') and 3 <= int(row['original']) <= 11, row
        assert row['source'] == key and row['total'] == '0', row
        if entity:
            assert row['hit'] == f'entity/{victim.entity_id}', row
        else:
            assert row['hit'] == '0/-58/4/NORTH', row
        amount = {'zero': 0, 'negative': 0, 'silent': 11, 'random': int(row['original'])}.get(case, 17)
        for bot, cursor in ((self.admin, start), (victim, before)):
            evidence = splashes(bot, cursor)
            if case == 'silent':
                assert not evidence
            elif entity:
                assert len(evidence) == 1 and evidence[0][2] in (1, 2), evidence
            else:
                assert evidence == [(0, -58, 4)], evidence
            assert wait_until(lambda: sum(v for _, v in orb_values(bot, cursor)) == amount), (case, orb_values(bot, cursor))
        if not amount:
            self.read(reward='0', pickups='0', total='0')
            return
        if entity or case == 'skip':
            position(self.admin, victim, 12.5, 12.5)
        origin = key + '/' + OWNER
        self.until(lambda r: r['pickups'] != '0')
        self.read(pair=origin, orb=origin, reward=str(amount), total='0')
        values = orb_values(self.admin, start)
        assert sum(v for _, v in values) == amount
        if case == 'silent':
            assert sorted(v for _, v in values) == [1, 3, 7]
        mark = len(self.admin.packets)
        self.read('collect')
        self.until(lambda r: r['total'] == str(amount) and r['reward'] == '0')
        for eid, value in values:
            assert wait_until(lambda: removed(self.admin, mark, eid))
            assert collects(self.admin, mark).count((eid, self.admin.entity_id, 1)) == 1


def occupied(path, count):
    # Real but unloaded rows fill the pool without sending thousands of packets.
    row = struct.pack('>iiii16s16s6dB', 0, 7, 1, 0, fp.offline_uuid(VICTIM), bytes(16),
                      10000.5, -59, .5, 0, 0, 0, 0)
    payload = b'ASTXP\0\0\3' + struct.pack('>I', count) + row * count
    path.write_bytes(payload + struct.pack('>I', zlib.crc32(payload)))


def check_bottles(out, args):
    with server(out, args, 'bottles') as (admin, join):
        victim = join(VICTIM)
        for bot in (admin, victim):
            expect(admin, '/gamemode survival ' + bot.name, 'Survival')
            expect(admin, '/clear ' + bot.name, 'Cleared')
        expect(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        expect(admin, '/gamerule pvp false', 'is now set to: false')
        expect(admin, '/fill -1 -59 4 1 -56 4 stone', 'Successfully filled')
        position(admin, admin, .5, .5)
        position(admin, victim, 12.5, 12.5)
        shot = Bottles(admin)
        for case, calls, held in [('cancel-hand', '1/0/0/0', 'EXPERIENCE_BOTTLE/3'),
                                    ('cancel-launch', '1/1/0/0', 'EXPERIENCE_BOTTLE/3'),
                                    ('swap', '1/0/0/0', 'APPLE/2')]:
            shot.prepare(case)
            first = shot.use()
            shot.read(calls=calls, held=held, p='-', reward='0')
            assert not arrow_spawns(admin, first, 48)
        print('PASS Paper player and projectile vetoes, no duplicate use, no debit after listener hand mutation')

        spectator = join('BottleViewer')
        change_dimension(admin, spectator, 'the_nether', 130)
        remote = len(spectator.packets)
        for case in ('plane', 'random', 'free', 'off', 'api', 'veto-block'):
            shot.settle(case, victim)
        assert not arrow_spawns(spectator, remote, 48) and not splashes(spectator, remote) and not orb_values(spectator, remote)
        print('PASS 774 cast velocity, random XP, expiry-free repeat use, API launches, both hands and dimension visibility')
        for case in ('zero', 'negative', 'silent', 'remove'):
            shot.settle(case, victim)
        expect(admin, '/gamemode creative', 'Creative')
        shot.settle('creative', victim)
        expect(admin, '/gamemode survival', 'Survival')
        print('PASS independent splash and XP edits, listener removal, creative, directed orb splits and one take per orb')
        for case in ('entity', 'skip'):
            position(admin, victim, .5, 2.5)
            shot.settle(case, victim, case == 'entity')
        print('PASS entity collision without PvP damage, cancelled entity continues to nearest block, source and trigger UUIDs')

        _, _, _, key = shot.shoot('hold', victim)
        held = shot.until(lambda row: row['p'] != '-' and int(row['p'].split('/')[2]) >= 3)
        assert held['p'].split('/')[1] == key and held['p'].endswith('/false/0.5')
        expect(admin, '/execute if entity @e[type=experience_bottle]', 'Test passed, count: 1')
        expect(admin, f'/data get entity {key} id', 'following entity data: "minecraft:experience_bottle"')
        expect(admin, '/data get entity @n[type=experience_bottle] Item.id',
               'following entity data: "minecraft:experience_bottle"')
        expect(admin, '/execute if data entity @n[type=experience_bottle] Owner', 'Test passed')
    projectiles = out / 'world/projectiles.dat'
    payload = projectiles.read_bytes()
    assert payload[:12] == b'ASTARR\0\1\0\0\0\1' and payload[20:36] == uuid.UUID(key).bytes
    assert zlib.crc32(payload[:-4]) == int.from_bytes(payload[-4:], 'big')
    assert struct.unpack_from('>21q', payload, 12)[12] & (1 << 24)
    path = out / 'world/experience-orbs.dat'
    occupied(path, 4096)
    with server(out, args, 'bottles-full') as (admin, _):
        shot = Bottles(admin)
        row = shot.read('resume', held='EXPERIENCE_BOTTLE/2', reward='0')
        assert row['p'].split('/')[1] == key and row['p'].endswith('/false/0.5')
        expect(admin, f'/data get entity {key} Item.count', 'following entity data: 1')
        expect(admin, '/execute if entity @e[type=experience_bottle]', 'Test passed, count: 1')
        time.sleep(.95)
        shot.read(p=row['p'], calls='0/0/0/0', reward='0')
    assert len(saved_orbs(path.read_bytes())) == 4096
    assert struct.unpack_from('>21q', projectiles.read_bytes(), 12)[12] & (1 << 24)
    print('PASS frozen projectile survives restart, 4096 occupied XP rows preserve position, age and listener counts')

    occupied(path, 4095)
    pair = key + '/' + OWNER
    with server(out, args, 'bottles-capacity') as (admin, _):
        shot = Bottles(admin)
        shot.until(lambda r: r['reward'] == '25' and r['p'] == '-')
        shot.read(pair=pair, calls='0/0/1/1', source=key, total='0')
        expect(admin, '/execute unless entity @e[type=experience_bottle]', 'Test passed, count: 1')
    data = saved_orbs(path.read_bytes())
    assert len(data) == 4096
    matches = [row for row in data if row[-1] == 3]
    assert len(matches) == 1 and matches[0][1] == 25 and matches[0][4] == uuid.UUID(key).bytes
    assert matches[0][5] == fp.offline_uuid(ADMIN)
    assert len(projectiles.read_bytes()) == 16
    with server(out, args, 'bottles-collect') as (admin, _):
        shot = Bottles(admin)
        shot.until(lambda r: r['pickups'] != '0')
        shot.read(calls='0/0/0/0', reward='25', pair=pair, orb=pair)
        shot.read('collect')
        shot.until(lambda r: r['reward'] == '0' and r['total'] == '25')
    assert len(saved_orbs(path.read_bytes())) == 4095
    print('PASS last free row conserves full XP, persisted EXP_BOTTLE and UUIDs, no second impact after restart')
