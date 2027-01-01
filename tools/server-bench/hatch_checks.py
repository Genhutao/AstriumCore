"""Real 774 throws, Paper event ordering, private hatch admission and growth."""
import math
import struct
import time
import zlib

from arrow_checks import arrow_spawns, meta, position, removed
from pearl_checks import Pearls, cooldowns
from player_death_probe import (VICTIM, change_dimension, expect, fp, item_spawns_since, orb_values,
                                server, wait_until)


def statuses(bot, start, wire):
    return [body[4] for pid, body, _ in bot.packets[start:] if pid == 0x22 and
            struct.unpack_from('>i', body)[0] == wire]


def chickens(row):
    return {int(k): (kind, int(age)) for k, kind, age in
            (s.split('/') for s in row['chicken'].split(',') if s)}


class Throws(Pearls):
    def read(self, operation='state', **wanted):
        body = expect(self.admin, '/hatchprobe ' + operation, 'HT ')
        row = dict(x.split('=', 1) for x in body.split('HT ', 1)[1].split(' end', 1)[0].split() if '=' in x)
        assert row.get('fault') == '-', (operation, row)
        for field, value in wanted.items():
            assert row.get(field) == value, (operation, field, value, row)
        return row

    def prepare(self, mode, material):
        return self.read(f'prepare {mode} {material}', held=material+'/3', calls='0/0/0/0/0/0/0')

    def shoot(self, mode, victim, material='EGG', *, target=False, free=None):
        egg = material != 'SNOWBALL'
        kind = 39 if egg else 120
        before = self.prepare(mode, material)
        starts = [(b, len(b.packets)) for b in (self.admin, victim)]
        if mode == 'api':
            self.read('api')
        else:
            self.use(hand=int(mode == 'off'))
        for bot, start in starts:
            assert wait_until(lambda: arrow_spawns(bot, start, kind)), (mode, bot.name, self.read())
        owner, peer = [arrow_spawns(b, t, kind) for b, t in starts]
        assert owner == peer and len(owner) == 1, (owner, peer)
        wire, key, xyz, velocity, _, source = owner[0]
        assert source == self.admin.entity_id and abs(xyz[1]+57.48) < .012 and abs(xyz[2]-.5) < .012, owner
        if mode == 'api':
            assert math.dist(velocity, (0,0,1.25)) < .001, owner
        elif mode == 'hold':
            assert math.hypot(*velocity) < .001
        else:
            assert abs(math.hypot(*velocity) - 1.5) < .045 and abs(velocity[1]) < .027, owner
        encoded = b'\0\0\0'
        if material in ('BLUE_EGG', 'BROWN_EGG'):
            encoded += b'\x08\x07\x01' + fp.vi(1032 if material == 'BLUE_EGG' else 1033) + b'\0\0'
        for bot, start in starts:
            assert wait_until(lambda: meta(bot, start, wire))
            assert meta(bot, start, wire)[0] == encoded + b'\xff', (material, meta(bot, start, wire))
        assert not cooldowns(*starts[0])
        held = material + ('/3' if mode in ('api','creative','free') else '/2')
        if mode == 'hold':
            row = self.read(calls='1/1/0/0/0/0/0', held=held)
            assert material + '/' + key in row['shots'].split(','), row
            return material + '/' + key
        for bot, start in starts:
            assert wait_until(lambda: removed(bot, start, wire)), (mode, bot.name, self.read())
            assert statuses(bot, start, wire) == ([] if mode in ('remove','paper-remove') else [3])
        row = self.read(held=held, shots='')
        hand, launched, collisions, proposals, hatches, attempts, vetoes = map(int,row['calls'].split('/'))
        assert (hand,launched) == (int(mode != 'api'),1), row
        assert (collisions >= 2 if mode == 'skip' else collisions == 1), row
        if target:
            assert row['hit'] == f'entity/{victim.entity_id}', row
        elif mode != 'blaze':
            assert row['hit'] == f'{math.floor(xyz[0])}/-58/4/NORTH', row
        assert proposals == hatches == int(egg and mode != 'remove'), row
        spawn = egg and mode not in ('remove','paper-remove','none','paper-veto','negative')
        expected = free if mode == 'full' else 3 if mode == 'partial' else int(spawn)
        assert (attempts, vetoes) == (expected, int(mode in ('partial','deny'))), row
        count = attempts-vetoes
        if mode in ('cow','paper-type'):
            assert int(row['cows']) == int(before['cows']) + 1, row
            count = 0
        current = chickens(row)
        born = set(current) - set(chickens(before))
        assert len(born) == count, (mode, row)
        for bot, start in starts:
            assert wait_until(lambda: len(arrow_spawns(bot, start, 26)) >= count)
            assert {item[0] for item in arrow_spawns(bot, start, 26)} == born, (mode, born)
            for child in born:
                variant, age = current[child]
                expected_variant = {'BLUE_EGG':'cold','BROWN_EGG':'warm'}.get(material,'temperate')
                assert variant == expected_variant and -24000 <= age < -23500, row
                value = {'cold':b'\x11\x1b\x00', 'warm':b'\x11\x1b\x02', 'temperate':b''}[variant]
                assert b'\x10\x08\x01' + value + b'\xff' in meta(bot, start, child), meta(bot, start, child)
        return row


# MCMOBS4 consists of the checked v3 record plus an unsigned remaining age
# and variant. Only this disposable copy is edited to age one chicken faster.
ROW = struct.Struct('<i7d2fiiBiiHB')


def storage(path):
    data = bytearray(path.read_bytes())
    traits = data[:8] == b'MCMOBS5\n'
    assert traits or data[:8] == b'MCMOBS4\n'
    assert zlib.crc32(data[:-4]) == struct.unpack_from('<I', data, len(data)-4)[0]
    dim, count = struct.unpack_from('<iI', data, 8)
    assert dim == 0 and count <= 512
    cursor, rows = 16, []
    for _ in range(count):
        length = struct.unpack_from('<H',data,cursor)[0]
        cursor += 2
        species = data[cursor:cursor+length].decode('utf8')
        cursor += length
        fields = ROW.unpack_from(data,cursor)
        cursor += ROW.size
        rows.append((species,fields,cursor-3))
        if traits:
            state = struct.unpack_from('<BHHH16s',data,cursor)
            assert state == (3 if fields[-1] else 2,0,0,0,bytes(16)), (species,fields,state)
            cursor += 23
    assert len(data) == cursor+4
    return data, rows


def write_checked(path, payload):
    path.write_bytes(payload + struct.pack('<I', zlib.crc32(payload)))


def check_growth(out, args):
    path = out / 'world/mobs.dat'
    data, rows = storage(path)
    assert sorted((name,v[-1]) for name,v,_ in rows if v[-1]) == [
            ('chicken',1),('chicken',1),('chicken',2),('chicken',3),('chicken',3),('cow',1),('cow',1)]
    assert all(23000 < v[-2] <= 24000 for _,v,_ in rows if v[-1])
    offset = next(offset for _,v,offset in rows if v[-1] == 2)
    struct.pack_into('<H', data, offset, 120)
    write_checked(path, data[:-4])
    with server(out, args, 'hatching-growth') as (admin, join):
        expect(admin, '/gamemode creative', 'Creative')
        shot = Throws(admin)
        # Chunks spanning the signed seam can be loaded by the first PLAY
        # batch. The mob pool admits those deferred rows every ten ticks.
        initial = shot.until(lambda r: len(chickens(r)) == 5 and r['cows'] == '2')
        assert initial['calls'] == '0/0/0/0/0/0/0', initial
        birds = chickens(initial)
        assert len(birds) == 5, initial
        cold, = [k for k,(v,age) in birds.items() if v == 'cold' and -120 <= age < 0]
        assert wait_until(lambda: b'\x10\x08\x01\x11\x1b\x00\xff' in meta(admin,0,cold))
        assert wait_until(lambda: b'\x10\x08\x00\xff' in meta(admin,0,cold), 9)
        assert chickens(shot.read())[cold] == ('cold',0)
        late = join('LateHatch')
        assert wait_until(lambda: b'\x10\x08\x00\x11\x1b\x00\xff' in meta(late,0,cold))
        assert b'\x10\x08\x01\x11\x1b\x00\xff' not in meta(late,0,cold)
    _, rows = storage(path)
    assert [v[-2] for _,v,_ in rows if v[-1] == 2] == [0]
    print('PASS egg variants, age and species across restart, adult dimensions and late-viewer replay')


def check_limit(out, args):
    path = out / 'world/mobs.dat'
    # Far outside loaded chunks. Restored rows must consume admission capacity
    # without ticking, appearing to clients or changing the saved growth age.
    row = struct.pack('<H',7)+b'chicken'+ROW.pack(
            26,10000.5,-59,.5,0,0,0,4,0,0,0,0,1,0,0,23456,2)
    for free in (0,1):
        count = 512-free
        write_checked(path,b'MCMOBS4\n'+struct.pack('<iI',0,count)+row*count)
        with server(out, args, 'hatching-pool-'+str(free)) as (admin,join):
            observer = join(VICTIM)
            expect(admin, '/gamemode survival', 'Survival')
            position(admin, admin, .5, .5)
            position(admin, observer, 12.5, 12.5)
            shot = Throws(admin)
            shot.read(chicken='')
            result = shot.shoot('full',observer,'BROWN_EGG',free=free)
            assert len(chickens(result)) == free, result
        _, records = storage(path)
        assert len(records) == 512
        assert len([1 for _,v,_ in records if v[-2:] == (23456,2)]) == count
        assert len([1 for _,v,_ in records if v[-1] == 3 and 23000 < v[-2] <= 24000]) == free
    print('PASS 127 requested births against zero and one free slot, no phantom spawns, inactive row ages preserved')


def check_hatching(out, args):
    with server(out, args, 'hatching') as (admin, join):
        victim = join(VICTIM)
        for bot in (admin, victim):
            expect(admin, '/gamemode survival ' + bot.name, 'Survival')
            expect(admin, '/clear ' + bot.name, 'Cleared')
        expect(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        expect(admin, '/gamerule naturalRegeneration false', 'is now set to: false')
        expect(admin, '/fill -1 -59 4 26 -56 4 stone', 'Successfully filled')
        position(admin, admin, .5, .5)
        position(admin, victim, 12.5, 12.5)
        shot = Throws(admin)
        for case, calls, held in [('cancel-hand', '1/0/0/0/0/0/0', 'BLUE_EGG/3'),
                                    ('cancel-launch', '1/1/0/0/0/0/0', 'BLUE_EGG/3'),
                                    ('swap', '1/0/0/0/0/0/0', 'APPLE/2')]:
            shot.prepare(case, 'BLUE_EGG')
            first = shot.use()
            shot.read(calls=calls, held=held, shots='')
            assert not arrow_spawns(admin, first, 39)
        print('PASS transactional launch vetoes, hand mutation, no projectile or stale inventory debit')
        for mode in ('free','off','api'):
            shot.shoot(mode, victim, 'SNOWBALL')
        position(admin, victim, .5, 2.5)
        shot.shoot('skip', victim, 'SNOWBALL')
        for mode in ('normal','cancel-hit','edit'):
            time.sleep(.6)
            start = len(victim.packets)
            row = shot.shoot(mode, victim, 'SNOWBALL', target=True)
            assert row['damage'] == 'PLAYER/0.0' and row['damages'] == '1', row
            health = lambda: [struct.unpack_from('>f', body)[0] for pid, body, _ in victim.packets[start:] if pid == 0x66]
            if mode == 'edit':
                assert wait_until(lambda: 16.0 in health()), health()
            else:
                assert all(h == 20.0 for h in health()), health()
        position(admin, victim, 12.5, 12.5)
        print('PASS snowball 774 flight, both hands, API, cancelled hit, zero base, damage edit and health sync')
        remote = join('HatchViewer')
        change_dimension(admin, remote, 'the_nether', 130)
        start = len(remote.packets)
        for mode in ('none','paper-veto','negative','deny','remove','paper-remove'):
            shot.shoot(mode, victim)
        print('PASS PlayerEggThrowEvent, ThrownEggHatchEvent, CreatureSpawnEvent vetoes and private rollback')
        for i, (mode, material) in enumerate([('off','BLUE_EGG'),('partial','BROWN_EGG'),('api','EGG'),
                ('veto-block','EGG'),('cow','BLUE_EGG'),('paper-type','EGG')]):
            position(admin, admin, i*3+.5, .5)
            shot.shoot(mode, victim, material)
        assert not any(arrow_spawns(remote, start, kind) for kind in (26,39,120))
        print('PASS colored eggs, partial acceptance, disabled block interaction, two species overrides and dimension fences')
        position(admin, admin, .5, .5)
        frozen = {shot.shoot('hold',victim,m) for m in ('BLUE_EGG','BROWN_EGG','SNOWBALL')}
        assert set(shot.read()['shots'].split(',')) == frozen
        expect(admin, '/execute if entity @e[type=egg]', 'Test passed, count: 2')
        expect(admin, '/execute if entity @e[type=egg,nbt={Item:{id:"minecraft:blue_egg"}}]',
               'Test passed, count: 1')
        expect(admin, '/data get entity @n[type=egg,nbt=!{Item:{id:"minecraft:blue_egg"}}] Item.id',
               'following entity data: "minecraft:brown_egg"')
        expect(admin, '/data get entity @n[type=snowball] Item.id', 'following entity data: "minecraft:snowball"')
        shot.read('remove', shots='')
        print('PASS typed world, chunk and radius lookups for three distinct suspended projectiles')

        position(admin, admin, 20.5, .5)
        shot.shoot('hunt',victim)
        expect(admin, '/deathprobe gear ' + admin.name + ' sword none 0', 'DP-GEAR=')
        mark = len(admin.packets)
        for _ in range(5):
            row = shot.read('hunt')
            target = int(row['target'])
            admin.send(0x19, fp.vi(target) + fp.vi(1) + b'\0')
            if wait_until(lambda: removed(admin, mark, target), .7):
                break
        shot.read(died='1')
        assert not item_spawns_since(admin,mark) and not orb_values(admin,mark)
        print('PASS melee reaches the newborn hitbox and EntityDeathEvent has no baby loot or XP')

        position(admin, admin, 22.5, .5)
        expect(admin, '/summon blaze 22.5 -59 2.5', 'Summoned new')
        row = shot.shoot('blaze',victim,'SNOWBALL')
        assert row['damage'] == 'BLAZE/3.0' and row['damages'] == '1', row
        # Do not leave a survival player within reach of the saved Blaze
        # during the six-second growth watch on the next host.
        expect(admin, '/gamemode creative', 'Creative')
        position(admin,admin,-10.5,.5)
        print('PASS live blaze contact has genuine thrown damage with a three-point base')

    check_growth(out,args)
    check_limit(out,args)
