"""Real 774 bow and arrow regression. Invoked by player_death_probe --arrows."""
import math
import struct
import time
import uuid
import zlib

from player_death_probe import (ADMIN, VICTIM, change_dimension, collects, decode_add_entities, decode_set_health,
                                expect, fp, pids_since, receive, respawn, server, wait_until)


def arrow_spawns(bot, start, expected_type=6):
    result = []
    for pid, body, _ in bot.packets[start:]:
        if pid != 0x01:
            continue
        wire, off = fp.read_vi(body)
        uid = uuid.UUID(bytes=bytes(body[off:off+16]))
        kind, off = fp.read_vi(body, off+16)
        if kind != expected_type:
            continue
        pos = struct.unpack_from('>ddd', body, off)
        off += 24
        if not body[off]:
            velocity = (0., 0., 0.)
            off += 1
        else:
            bits = int.from_bytes(body[off:off+2], 'little') | (int.from_bytes(body[off+2:off+6], 'big') << 16)
            off += 6
            scale = bits & 3
            if bits & 4:
                high, off = fp.read_vi(body, off)
                scale |= high << 2
            velocity = tuple(scale * (((bits >> shift) & 32767) / 16383. - 1.) for shift in (3, 18, 33))
        rotation = struct.unpack_from('>bbb', body, off)
        owner, end = fp.read_vi(body, off+3)
        assert end == len(body) and wire > 0, body.hex()
        result.append((wire, str(uid), pos, velocity, rotation, owner))
    return result


def removed(bot, start, target):
    for pid, body, _ in bot.packets[start:]:
        if pid != 0x4b:
            continue
        count, off = fp.read_vi(body)
        for _ in range(count):
            wire, off = fp.read_vi(body, off)
            if wire == target:
                return True
    return False


def meta(bot, start, wire):
    result = []
    for pid, body, _ in bot.packets[start:]:
        if pid == 0x61:
            entity, off = fp.read_vi(body)
            if entity == wire:
                result.append(bytes(body[off:]))
    return result


class Arrows:
    def __init__(self, admin, victim=None):
        self.admin = admin
        self.victim = victim
        self.seq = 0

    def read(self, action='state', **wanted):
        body = expect(self.admin, '/arrowprobe ' + action, 'AP ')
        values = body.split('AP ', 1)[1].split(' end', 1)[0].split()
        row = dict(x.split('=', 1) for x in values if '=' in x)
        assert row.get('fault') == '-', (action, row)
        for field, expected in wanted.items():
            assert row.get(field) == expected, (action, field, expected, row)
        return row

    def until(self, predicate, timeout=6):
        end = time.monotonic() + timeout
        while True:
            row = self.read()
            if predicate(row):
                return row
            assert time.monotonic() < end, row
            time.sleep(.07)

    def draw(self, case, hand=0, full=True, yaw=0, pitch=0):
        self.read('prepare ' + case)
        self.seq += 1
        start = len(self.admin.packets)
        self.admin.send(0x40, fp.vi(hand) + fp.vi(self.seq) + struct.pack('>ff', yaw, pitch))
        assert self.admin.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == self.seq,
                                      start=start, timeout=6)
        self.read(active='yes')
        if full:
            self.read('hold 24', active='yes')
        return start

    def release(self):
        self.seq += 1
        start = len(self.admin.packets)
        self.admin.send(0x28, fp.vi(5) + struct.pack('>qB', 0, 0) + fp.vi(self.seq))
        self.until(lambda d: d['active'] == 'no')
        return start

    def shoot(self, case='plain', hand=0, yaw=0, pitch=0):
        self.draw(case, hand, yaw=yaw, pitch=pitch)
        before = len(self.victim.packets)
        start = self.release()
        assert wait_until(lambda: arrow_spawns(self.admin, start), 4), self.read()
        assert wait_until(lambda: arrow_spawns(self.victim, before), 4), self.read()
        own, peer = arrow_spawns(self.admin, start), arrow_spawns(self.victim, before)
        assert len(own) == 1 and own == peer, (own, peer)
        wire, key, pos, v, rot, owner = own[0]
        assert owner == self.admin.entity_id and key != str(uuid.UUID(int=0)), own
        assert math.isclose(pos[0], .5, abs_tol=.005) and math.isclose(pos[1], -57.48, abs_tol=.015), own
        if not yaw and not pitch:
            assert math.isclose(v[2], 2.75 if case == 'edit' else 3., abs_tol=.001), own
            assert abs(v[0]) + abs(v[1]) < .001 and rot == (0, 0, 0), own
        return start, before, wire, key


def position(admin, player, x, z):
    expect(admin, f'/tp {player.name} {x} -59 {z}', 'Teleported')
    player.move(x, -59, z)


def check_grounded_volley(shot, observers=()):
    """Exercise the lazy player sample and fall through a cancelled collector."""
    admin, victim = shot.admin, shot.victim
    shot.read('prepare empty', count='0', received='0')
    starts = [(bot, len(bot.packets)) for bot in (admin, victim, *observers)]
    shot.read('volley', live='true')
    row = shot.until(lambda r: r['calls'] == '0/0/64/0/64/0/0/0')
    assert row['arrow'].startswith('64/') and f'/true/ALLOWED/{len(starts)}/' in row['arrow'], row
    assert wait_until(lambda: all(len(arrow_spawns(bot, start)) == 64 for bot, start in starts))
    own, *others = (arrow_spawns(bot, start) for bot, start in starts)
    ids = {a[0] for a in own}
    assert all(own == rows for rows in others) and len(ids) == len({a[1] for a in own}) == 64
    assert all(a[5] == admin.entity_id for a in own)
    shot.read('mode cancel-pickup')
    pickup_z = .5 if observers else 5.5
    position(admin, admin, .5, pickup_z)
    shot.until(lambda r: int(r['calls'].split('/')[6]) >= 64)
    position(admin, victim, .5, pickup_z)
    shot.read(count='0', received='0', live='true')
    assert all(not any(take[0] in ids for take in collects(bot, start)) for bot, start in starts)
    delivery = len(victim.packets)
    shot.read('mode cancel-shooter')
    row = shot.until(lambda r: r['received'] == '64' and r['arrow'] == '-')
    assert row['count'] == '0' and row['live'] == 'false', row
    for bot, start in starts:
        assert wait_until(lambda: all(removed(bot, start, wire) for wire in ids))
        takes = [take for take in collects(bot, start) if take[0] in ids]
        assert sorted(takes) == [(wire, victim.entity_id, 1) for wire in sorted(ids)], takes
    # The receiving player has no other inventory. The new stack lands in
    # hotbar slot zero (menu index 36). Check the final, complete wire image.
    snapshots = [body for pid, body, _ in victim.packets[delivery:] if pid == 0x12]
    assert len(snapshots) == 1, ('expected one inventory per collector', len(snapshots))
    packet = snapshots[0]
    window, off = fp.read_vi(packet)
    revision, off = fp.read_vi(packet, off)
    slots, off = fp.read_vi(packet, off)
    assert window == 0 and revision > 0 and slots == 46
    expected = b'\0' * 36 + fp.vi(64) + fp.vi(895) + b'\0\0' + b'\0' * 10
    assert bytes(packet[off:]) == expected, packet.hex()
    position(admin, admin, .5, .5)
    position(admin, victim, .5, 10.5)
    expect(admin, '/clear ' + victim.name, 'Cleared')
    print('PASS 64 grounded arrows, overlapping players, shooter veto, 64 unique takes per viewer and one final inventory')


def check_arrows(out, args):
    if args.arrow_grid:
        with server(out, args, 'arrow-grid', max_players=24) as (admin, join):
            victim = join(VICTIM)
            for bot in (admin, victim):
                expect(admin, '/gamemode survival ' + bot.name, 'Survival')
                expect(admin, '/clear ' + bot.name, 'Cleared')
            watchers = []
            for i in range(22):
                watch = join(f'Arrow{10+i}')
                position(admin, watch, 3.5 + i % 6, -8.5 + (i // 6) * 5)
                watchers.append(watch)
            # Embedded at x=-0.5, z≈-0.05. Both collectors wait in (0,0)
            # while the projectiles are tracked and indexed in chunk (-1,-1).
            position(admin, admin, -.5, -5.5)
            position(admin, victim, .5, 10.5)
            expect(admin, '/setblock -1 -58 0 stone', 'Changed')
            check_grounded_volley(Arrows(admin, victim), watchers)
            print('PASS 24 real clients across both signed chunk seams, 1536 matching arrow spawns and takes')
        return
    with server(out, args, 'arrows') as (admin, join):
        victim = join(VICTIM)
        for name, value in [('doMobSpawning', 'false'), ('naturalRegeneration', 'false'), ('pvp', 'true')]:
            expect(admin, f'/gamerule {name} {value}', 'is now set to: ' + value)
        for bot in [admin, victim]:
            expect(admin, '/gamemode survival ' + bot.name, 'Survival')
            expect(admin, '/clear ' + bot.name, 'Cleared')
        position(admin, admin, .5, .5)
        position(admin, victim, .5, 10.5)
        expect(admin, '/setblock 0 -58 6 stone', 'Changed')
        shot = Arrows(admin, victim)
        start, before, wire, key = shot.shoot()
        hit = shot.until(lambda r: r['last'].startswith('block/'))
        assert hit['last'] == 'block/0/-58/6/NORTH' and hit['calls'] == '1/1/1/1/1/0/0/0', hit
        assert hit['main'] == 'BOW/1' and hit['count'] == '2' and hit['force'] == '1.0', hit
        assert hit['arrow'].startswith(f'1/{wire}/{key}/true/ALLOWED/2/'), hit
        assert meta(victim, before, wire)[0] == bytes.fromhex('0000000800010a0800ff'), meta(victim, before, wire)
        assert wait_until(lambda: bytes.fromhex('0000000800000a0801ff') in meta(victim, before, wire))
        print('PASS projectile spawn owner, velocity, shooter and observer UUID, block collider and in-ground state')

        # A full inventory and cancelled pickups cannot orphan or duplicate the arrow.
        shot.read("mode cancel-pickup")
        position(admin, admin, .5, 5.5)
        shot.until(lambda row: int(row['calls'].split('/')[6]) > 0)
        shot.read(count='2', live='true')
        assert (wire, admin.entity_id, 1) not in collects(victim, before)
        shot.read('mode plain')
        shot.until(lambda row: row['count'] == '3' and row['live'] == 'false')
        for bot, cursor in ((admin, start), (victim, before)):
            assert wait_until(lambda: removed(bot, cursor, wire), 5), wire
            assert collects(bot, cursor).count((wire, admin.entity_id, 1)) == 1, collects(bot, cursor)
        print('PASS cancelled pickup preserves the arrow, successful pickup sends one take and one removal')
        position(admin, admin, .5, .5)
        check_grounded_volley(shot)
        shot.draw('timing', full=False)
        timer = shot.until(lambda r: int(r['ticks']) >= 20)
        assert int(timer['ticks']) < 300, timer
        cursor = shot.release()
        shot.until(lambda r: r['last'].startswith('block/'))
        row = shot.read(force='1.0', count='2', main='BOW/1')
        assert len(arrow_spawns(admin,cursor)) == 1
        shot.draw('tap', full=False)
        cursor = len(admin.packets)
        shot.read('hold 0')
        shot.release()
        tapped = shot.read(active='no',count='3',main='BOW/0',arrow='-')
        assert 0 <= int(tapped['elapsed']) < 3, tapped
        assert not arrow_spawns(admin,cursor)
        shot.draw('partial', full=False)
        cursor = len(admin.packets)
        shot.read('hold 10')
        shot.release()
        row = shot.read(active='no', count='2', main='BOW/1')
        elapsed = int(row['elapsed'])
        assert 10 <= elapsed < 20, row
        charge = elapsed / 20
        speed = charge * charge + 2 * charge
        assert math.isclose(float(row['force']), speed/3, abs_tol=1e-6), row
        assert wait_until(lambda: arrow_spawns(admin, cursor))
        assert math.isclose(arrow_spawns(admin, cursor)[0][3][2],speed,abs_tol=.001)
        shot.draw('swap-slot')
        cursor = len(admin.packets)
        admin.send(0x34,struct.pack('>h',1))
        shot.until(lambda r: r['active'] == 'no')
        shot.release()
        shot.read(count='3',arrow='-',calls='0/0/0/0/0/0/0/0')
        assert not arrow_spawns(admin,cursor)
        admin.send(0x34,struct.pack('>h',0))
        shot.until(lambda r:r['main']=='BOW/0')
        print('PASS real draw timer, sub-threshold release, partial velocity and hotbar interruption')
        for case, calls, ammo, main in [
                ('cancel-ready', '1/0/0/0', 'ARROW/3', 'BOW/0'),
                ('cancel-shoot', '1/1/0/0', 'ARROW/3', 'BOW/0'),
                ('cancel-launch', '1/1/1/0', 'ARROW/3', 'BOW/0'),
                ('remove', '1/1/1/0', 'ARROW/3', 'BOW/0'),
                ('swap', '1/1/0/0', 'APPLE/2', 'BOW/0'),
                ('swap-launch', '1/1/1/0', 'ARROW/3', 'APPLE/0'),
                ('swap-wear', '1/1/1/1', 'APPLE/4', 'BOW/0')]:
            shot.draw(case)
            cursor = shot.release()
            shot.read(calls=calls+'/0/0/0/0', ammo=ammo, main=main, live='false', arrow='-')
            assert not arrow_spawns(admin, cursor), case
        print('PASS all shot vetoes and listener replacements leave authoritative ammunition and wear intact')

        shot.read('prepare empty')
        shot.seq += 1
        cursor = len(admin.packets)
        admin.send(0x40, fp.vi(0) + fp.vi(shot.seq) + struct.pack('>ff', 0, 0))
        assert admin.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == shot.seq, start=cursor, timeout=6)
        shot.read(active='no', count='0', arrow='-', main='BOW/0')
        shot.release()
        assert not arrow_spawns(admin, cursor)
        for case, count, main, off, hand, pickup in [
                ('offhand','2','AIR/0','BOW/1','OFF_HAND','ALLOWED'),
                ('no-wear','2','BOW/0','AIR/0','HAND','ALLOWED'),
                ('free','3','BOW/1','AIR/0','HAND','CREATIVE_ONLY'),
                ('infinity','3','BOW/1','AIR/0','HAND','CREATIVE_ONLY')]:
            start, before, wire, key = shot.shoot(case, int(hand == 'OFF_HAND'))
            shot.until(lambda row: row['last'].startswith('block/'))
            hit = shot.read(count=count, main=main, off=off, hand=hand, live='true')
            assert f'/{pickup}/' in hit['arrow'], hit
            shot.release()
            assert len(arrow_spawns(admin, start)) == 1 and shot.read()['count'] == count
        print('PASS offhand bow, empty quiver, Infinity, no-consume, wear veto and duplicate release')
        shot.read('clear')
        expect(admin, '/gamemode creative', 'Creative')
        start, before, wire, key = shot.shoot('empty')
        row = shot.until(lambda row: row['last'].startswith('block/'))
        assert row['main'] == 'BOW/0' and row['count'] == '0' and '/CREATIVE_ONLY/' in row['arrow'], row
        position(admin, admin, .5, 5.5)
        shot.until(lambda row: row['live'] == 'false')
        shot.read(count='0', main='BOW/0')
        position(admin, admin, .5, .5)
        expect(admin, '/gamemode survival', 'Survival')
        shot.read('prepare api')
        row = shot.read('launch', live='true', count='3', main='BOW/0')
        row = shot.until(lambda row: row['last'].startswith('block/'))
        assert '/DISALLOWED/' in row['arrow'] and row['calls'] == '0/0/1/0/1/0/0/0', row
        print('PASS creative launch and pickup do not create ammunition, Bukkit launchProjectile runs consumer')
        shot.read('clear')

        expect(admin, '/setblock 0 -58 6 air', 'Changed')
        expect(admin, '/setblock 0 -58 13 stone', 'Changed')
        for case, damage in [('cancel-hit', '0'), ('cancel-damage', '1'), ('wall', '1')]:
            start, before, wire, key = shot.shoot(case)
            row = shot.until(lambda row: int(row['calls'].split('/')[4]) > 0)
            time.sleep(.23)
            row = shot.read(count='2', main='BOW/1')
            assert row['calls'].split('/')[5] == damage, row
            assert 0x19 not in pids_since(victim, before), (case, row)
            if case == 'cancel-hit':
                assert row['last'] == 'block/0/-58/13/NORTH', row
            if case == 'wall':
                expect(admin, '/setblock 0 -58 9 air', 'Changed')
        print('PASS vetoed contact, cancelled damage, newly placed cover and swept collision beyond a player')
        start, before, wire, key = shot.shoot('edit')
        assert wait_until(lambda: 16. in decode_set_health(victim.packets, before), 4), (
            shot.read(), decode_set_health(victim.packets, before))
        row = shot.read(count='2', main='BOW/1', live='false', arrow='-', chain='PROJECTILE/false/3.5')
        assert row['last'] == f'entity/{victim.entity_id}/PLAYER' and row['calls'] == '1/1/1/1/1/1/0/0', row
        assert float(row['damage']) in (9, 10), row
        expected = fp.vi(victim.entity_id) + fp.vi(0) + fp.vi(admin.entity_id + 1) + fp.vi(wire + 1) + b'\0'
        for observer, cursor in [(victim, before), (admin, start)]:
            assert wait_until(lambda: removed(observer,cursor,wire))
            assert [bytes(body) for pid, body, _ in observer.packets[cursor:] if pid == 0x19] == [expected]
        print('PASS 10-block PvP, plugin velocity and damage edits, direct arrow and causing player on 0x19')
        time.sleep(.65)
        shot.read('target')
        start, before, wire, key = shot.shoot('power')
        row = shot.until(lambda d: d['live'] == 'false')
        assert row['chain'] == 'PROJECTILE/true/4.0' and 12 <= float(row['damage']) <= 19, row
        print('PASS Power enchantment, critical flag and actual speed-derived damage')

        # Distinguish the arrow hit, its separate cancellable ignition and the subsequent on_fire damage.
        for case in ('flame-cancel', 'flame-rule', 'flame'):
            time.sleep(.65)
            shot.read('target')
            if case == 'flame-rule':
                expect(admin, '/gamerule fireDamage false', 'is now set to: false')
            start, before, wire, key = shot.shoot(case)
            status = shot.until(lambda r:r['combust']=='1')
            assert status['chain'].startswith('PROJECTILE/true/'), status
            if case == 'flame-cancel':
                assert status['burn'] == '0', status
                assert not any(flags[2] & 1 for flags in meta(admin,start,victim.entity_id)
                               if flags.startswith(b'\x00\x00'))
                continue
            assert 0 < int(status['burn']) <= 50, status
            assert wait_until(lambda: any(flags[2] & 1 for flags in meta(admin,start,victim.entity_id)
                                          if flags.startswith(b'\x00\x00')))
            initial = float(status['victim'].split('/')[0])
            if case == 'flame-rule':
                time.sleep(1.25)
                after = shot.read()
                assert float(after['victim'].split('/')[0]) == initial, after
                expect(admin, '/gamerule fireDamage true', 'is now set to: true')
                shot.read('quench')
            else:
                status = shot.until(lambda r: int(r['fireHits']) == 1)
                assert math.isclose(float(status['victim'].split('/')[0]), initial-1), status
                shot.until(lambda r: r['burn'] == '0')
                assert any(flags[2] & 1 == 0 for flags in meta(admin,start,victim.entity_id)
                           if flags.startswith(b'\x00\x00'))
        print('PASS Flame combustion veto, fractional duration, synchronized fire bit, gamerule and burn timer')
        time.sleep(.65)
        shot.read('target')
        cursor = len(victim.packets)
        shot.shoot('lethal')
        screen = receive(victim,0x42,cursor,6)
        assert b'was shot by' in screen and ADMIN.encode() in screen, screen.hex()
        shot.until(lambda r:r['calls'].endswith('/1'))
        respawn(victim)
        position(admin,victim,.5,10.5)
        shot.read('target')
        print('PASS projectile death uses the actual direct and causing entities, shooter message and respawn')
        # No permanent effects may survive a view reset or another semantically different attack.
        shot.read('clear')
        shot.read('target')
        expect(admin, '/gamerule pvp false', 'is now set to: false')
        start, before, wire, key = shot.shoot()
        hit = shot.until(lambda r: r['last'].startswith('block/'))
        assert hit['last'] == 'block/0/-58/13/NORTH' and hit['calls'].split('/')[5] == '0', hit
        assert 0x19 not in pids_since(victim,before)
        expect(admin, '/gamerule pvp true', 'is now set to: true')
        shot.read('clear')
        expect(admin, f'/tp {VICTIM} 0.5 -59 10.5 180 0', 'Teleported')
        expect(admin, f'/item replace entity {VICTIM} offhand with shield', 'with 1 shield')
        b = len(victim.packets)
        victim.send(0x40,fp.vi(1)+fp.vi(51)+struct.pack('>ff',180,0))
        assert victim.wait_packet(lambda p:p[0] == 4 and fp.read_vi(p[1])[0] == 51, start=b,timeout=6)
        shot.until(lambda r:r['victim'].endswith('/true'))
        start, before, wire, key = shot.shoot()
        blocked = shot.until(lambda r: int(r['calls'].split('/')[5]) > 0)
        assert blocked['victim'].startswith('20.0/SHIELD/') and int(blocked['victim'].split('/')[2]) > 0, blocked
        assert blocked['live'] == 'true' and 0x19 not in pids_since(victim,before), blocked
        victim.send(0x28,fp.vi(5)+struct.pack('>qB',0,0)+fp.vi(52))
        expect(admin, '/clear '+VICTIM, 'Cleared')
        print('PASS PvP-disabled projectiles pass through players, a raised shield deflects and wears once')
        shot.read('clear')
        position(admin,victim, 3.5, 10.5)
        # A live cow starts walking immediately. Keep its feet in the target
        # square throughout the draw, with the arrow lane above the low walls.
        pen = [(-1,-59,9), (1,-59,9), (0,-59,8), (0,-59,10), (0,-57,9)]
        for x, y, z in pen:
            expect(admin, f'/setblock {x} {y} {z} stone', 'Changed')
        line = expect(admin,'/summon cow 0.5 -59 9.5','Summoned new')
        import re
        cow = int(re.search(r'network entity id (\d+)',line)[1])
        assert wait_until(lambda: any(e[0] == cow for e in decode_add_entities(admin.packets,0)))
        start, before, wire, key = shot.shoot('lethal')
        # The first real mob death can cold-load the loot classes. Wait for the
        # network death transaction itself before queueing a Bukkit command, so
        # slow class reads cannot expire an unrelated command in the tick queue.
        assert wait_until(lambda: removed(victim, before, cow) and removed(victim, before, wire), 12)
        assert wait_until(lambda: any(e[1] == 49 for e in decode_add_entities(victim.packets, before)))
        assert sum(pid == 0x22 and body[:5] == struct.pack('>iB', cow, 3)
                   for pid, body, _ in victim.packets[before:]) == 1
        death = shot.read(live='false', last=f'entity/{cow}/COW')
        assert death['calls'].split('/')[7] == '1', death
        for x, y, z in pen:
            expect(admin, f'/setblock {x} {y} {z} air', 'Changed')
        print('PASS ranged hostile/animal damage pipeline, EntityDeathEvent, experience attribution and wire removal')
        shot.read('clear')
        blocker = join('ArrowObserver')
        change_dimension(admin,blocker,'the_nether',130)
        other = len(blocker.packets)
        expect(admin, '/setblock 0 -58 6 stone', 'Changed')
        start, before, wire, key = shot.shoot()
        in_ground = shot.until(lambda r: '/true/ALLOWED/2/' in r['arrow'])
        assert not arrow_spawns(blocker,other)
        cursor = change_dimension(admin,blocker,'overworld',-59)
        assert wait_until(lambda: any(r[1] == key for r in arrow_spawns(blocker,cursor)))
        shot.until(lambda r: '/true/ALLOWED/3/' in r['arrow'])
        cursor = change_dimension(admin,blocker,'the_nether',130)
        assert removed(blocker,cursor,wire)
        shot.until(lambda r: '/true/ALLOWED/2/' in r['arrow'])
        position(admin,victim,160.5,.5)
        assert wait_until(lambda: removed(victim,before,wire))
        shot.until(lambda r: '/true/ALLOWED/1/' in r['arrow'])
        start = len(victim.packets)
        position(admin,victim,.5,10.5)
        assert wait_until(lambda: any(r[1] == key for r in arrow_spawns(victim,start)), 6)
        print('PASS cross-dimension isolation, transfer removal, view exit and replay with the original UUID')
        shot.read('mode cancel-pickup')
        shot.until(lambda row: '/true/ALLOWED/2/' in row['arrow'])
    path = out / 'world/projectiles.dat'
    saved = path.read_bytes()
    assert saved[:12] == b'ASTARR\0\1\0\0\0\1' and len(saved) == 12 + 21*8 + 4, saved[:16]
    assert struct.unpack_from('>I',saved,len(saved)-4)[0] == zlib.crc32(saved[:-4])
    assert str(uuid.UUID(bytes=saved[20:36])) == key
    assert saved[36:52] == fp.offline_uuid(ADMIN)
    with server(out,args,'arrows-restart') as (admin,join):
        shot = Arrows(admin)
        row = shot.until(lambda r: '/true/ALLOWED/1/' in r['arrow'])
        fields = row['arrow'].split('/')
        assert fields[2] == key and fields[6] == str(uuid.UUID(bytes=fp.offline_uuid(ADMIN))), row
        assert int(fields[7]) >= int(in_ground['arrow'].split('/')[7]), row
        assert any(r[1] == key and r[3] == (0.,0.,0.) for r in arrow_spawns(admin,0))
        old = len(admin.packets)
        position(admin,admin,.5,5.5)
        shot.until(lambda r:r['arrow'] == '-' and r['count'] == '3')
        assert (int(fields[1]),admin.entity_id,1) in collects(admin,old)
    empty = path.read_bytes()
    assert len(empty) == 16 and empty[8:12] == b'\0'*4 and zlib.crc32(empty[:12]) == int.from_bytes(empty[12:],'big')
    print('PASS saved arrow UUID, shooter UUID, age, embedded block and post-restart pickup with no duplication')
    corrupt = bytearray(saved)
    corrupt[-1] ^= 1
    path.write_bytes(corrupt)
    with server(out,args,'arrows-corrupt') as (admin,join):
        shot = Arrows(admin)
        shot.read(arrow='-')
        position(admin,admin,.5,.5)
        shot.read('prepare api')
        shot.read('launch',live='true')
        shot.until(lambda r:r['last'].startswith('block/'))
    assert path.read_bytes() == corrupt
    print('PASS corrupt checksum never partially restores or overwrites disk, fresh arrows still simulate')
