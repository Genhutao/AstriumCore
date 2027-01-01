"""774 spectral arrows, cancellable glow, observer metadata and restart."""
import math
import re
import struct
import time
import uuid
import zlib

from arrow_checks import Arrows, arrow_spawns, meta, position, removed
from player_death_probe import ADMIN, VICTIM, collects, expect, fp, server, wait_until


class Spectral(Arrows):
    def read(self, operation='state', **wanted):
        body = expect(self.admin, '/spectralprobe ' + operation, 'SP ')
        row = dict(x.split('=', 1) for x in body.split('SP ', 1)[1].split(' end', 1)[0].split() if '=' in x)
        assert row.get('fault') == '-', (operation, row)
        row['active'] = {'true': 'yes', 'false': 'no'}[row['active']]
        for field, value in wanted.items():
            assert row.get(field) == value, (operation, field, value, row)
        return row

    def fire(self, case):
        self.draw(case)
        before = len(self.victim.packets)
        start = self.release()
        assert wait_until(lambda: arrow_spawns(self.admin, start, 123) and arrow_spawns(self.victim, before, 123))
        own, other = arrow_spawns(self.admin, start, 123), arrow_spawns(self.victim, before, 123)
        assert len(own) == 1 and own == other and not arrow_spawns(self.admin, start), (own, other)
        wire, key, _, velocity, _, owner = own[0]
        assert owner == self.admin.entity_id and math.isclose(velocity[2], 3., abs_tol=.001)
        return start, before, wire, key


def flags(bot, start, entity):
    return [row[2] for row in meta(bot, start, entity) if row.startswith(b'\0\0')]


def glow_packets(bot, start, entity):
    result = []
    for pid, body, _ in bot.packets[start:]:
        if pid not in (0x82, 0x4c):
            continue
        target, off = fp.read_vi(body)
        effect, off = fp.read_vi(body, off)
        if entity == target and effect == 23:
            result.append(pid)
    return result


def check_spectral(out, args):
    with server(out, args, 'spectral') as (admin, join):
        victim = join(VICTIM)
        for name, value in [('doMobSpawning', 'false'), ('naturalRegeneration', 'false'), ('pvp', 'true')]:
            expect(admin, f'/gamerule {name} {value}', 'is now set to: ' + value)
        for bot in [admin, victim]:
            expect(admin, '/gamemode survival ' + bot.name, 'Survival')
            expect(admin, '/clear ' + bot.name, 'Cleared')
        position(admin, admin, .5, .5)
        position(admin, victim, 3.5, 10.5)
        shot = Spectral(admin, victim)
        expect(admin, '/setblock 0 -58 6 stone', 'Changed')
        start, before, wire, key = shot.fire('infinity')
        shot.until(lambda r: r['last'] == 'block')
        shot.read(wear='1', calls='1/1/1/1/0/0/0', held='SPECTRAL_ARROW/1', ammo='4/1',
                  arrow=f'{wire}/{key}/200/true/ALLOWED')
        assert wait_until(lambda: bytes.fromhex('0000000800000a0801ff') in meta(victim, before, wire))
        shot.read('mode cancel-pickup')
        position(admin, admin, .5, 5.5)
        shot.until(lambda r: int(r['calls'].split('/')[6]) > 0)
        shot.read(ammo='4/1', arrow=f'{wire}/{key}/200/true/ALLOWED')
        assert (wire, admin.entity_id, 1) not in collects(victim, before)
        shot.read('mode plain')
        shot.until(lambda r: r['ammo'] == '4/2' and r['arrow'] == '-')
        for bot, cursor in ((admin, start), (victim, before)):
            assert wait_until(lambda: removed(bot, cursor, wire))
            assert collects(bot, cursor).count((wire, admin.entity_id, 1)) == 1
        print('PASS offhand spectral before normal, Infinity debit, cancellable pickup and exactly one take per viewer')

        position(admin, admin, .5, .5)
        for case, calls, ammo, held in [('cancel-shot', '1/1/0', '4/2', 'SPECTRAL_ARROW/2'),
                                         ('cancel-launch', '1/1/1', '4/2', 'SPECTRAL_ARROW/2'),
                                         ('swap', '1/1/0', '4/0', 'APPLE/3')]:
            shot.draw(case)
            start = shot.release()
            shot.read(calls=calls + '/0/0/0/0', wear='0', arrow='-', held=held, ammo=ammo)
            assert not arrow_spawns(admin, start, 123)
        start, before, wire, key = shot.fire('free')
        shot.until(lambda r: r['last'] == 'block')
        shot.read(wear='1', ammo='4/2', arrow=f'{wire}/{key}/200/true/CREATIVE_ONLY')
        shot.read('prepare api')
        shot.read('api', wear='0', ammo='4/2')
        launched = shot.until(lambda r: r['last'] == 'block')
        assert launched['calls'] == '0/0/1/1/0/0/0' and '/61/true/' in launched['arrow'], launched
        print('PASS spectral launch cancellation, ammo race, free shot, API consumer, identity and typed entity queries')

        expect(admin, '/setblock 0 -58 6 air', 'Changed')
        position(admin, victim, .5, 8.5)
        target = victim.entity_id
        for case, calls, hp in [('cancel-effect', '1/1', '18.0'), ('cancel-damage', '1/0', '20.0'),
                                 ('zero', '1/0', '18.0')]:
            start, before, wire, _ = shot.fire(case)
            shot.until(lambda r: r['last'] == 'PLAYER')
            shot.read(calls='1/1/1/1/' + calls + '/0', target=hp + '/false/-')
            assert not glow_packets(victim, before, target)
            assert all(not (value & 0x40) for value in flags(admin, start, target))
            time.sleep(.62)  # leave the server's ordinary ten-tick damage immunity
        print('PASS cancelled damage prevents glow, cancelled potion keeps damage, zero duration emits no effect')

        start, before, wire, _ = shot.fire('short')
        shot.until(lambda r: r['last'] == 'PLAYER')
        applied = shot.read(calls='1/1/1/1/1/1/0', action='ADDED/true/-/34', arrow='-')
        assert applied['target'].startswith('18.0/true/') and 0 < int(applied['target'].split('/')[2]) <= 34
        for bot, cursor in ((admin, start), (victim, before)):
            assert wait_until(lambda: 0x40 in flags(bot, cursor, target)), flags(bot, cursor, target)
        shot.read('sneak true')
        assert wait_until(lambda: 0x42 in flags(admin, start, target)), flags(admin, start, target)
        shot.until(lambda r: r['target'] == '18.0/false/-')
        for bot, cursor in ((admin, start), (victim, before)):
            assert wait_until(lambda: 2 in flags(bot, cursor, target)), flags(bot, cursor, target)
        assert glow_packets(victim, before, target) == [0x82, 0x4c], glow_packets(victim, before, target)
        assert not glow_packets(admin, start, target)
        print('PASS add/remove effect only to victim, shared glow flags preserve sneak through expiry on both clients')

        start, before, wire, _ = shot.fire('preserve')
        shot.until(lambda r: r['last'] == 'PLAYER')
        shot.read(action='CHANGED/false/1/120', target='18.0/true/-1/1')
        late = join('SpectralViewer')
        assert wait_until(lambda: 0x40 in flags(late, 0, target)), flags(late, 0, target)
        time.sleep(.62)
        start, before, wire, _ = shot.fire('override')
        shot.until(lambda r: r['last'] == 'PLAYER')
        changed = shot.read(action='CHANGED/false/1/120')
        hp, glow, duration, amp = changed['target'].split('/')
        assert (hp, glow, amp) == ('18.0', 'true', '0') and 0 < int(duration) <= 120, changed
        time.sleep(.62)
        start, before, wire, _ = shot.fire('short')
        shot.until(lambda r: r['last'] == 'PLAYER')
        shot.read('glow true')
        shot.until(lambda r: r['target'] == '18.0/true/-')
        assert flags(admin, start, target)[-1] == 0x40
        mark = len(admin.packets)
        shot.read('glow false', target='18.0/false/-')
        assert wait_until(lambda: 0 in flags(admin, mark, target))
        print('PASS stronger infinite effect, explicit override, late-viewer replay and independent Bukkit glow')

        position(admin, victim, 3.5, 10.5)
        line = expect(admin, '/summon cow 0.5 -59 3.5', 'Summoned new')
        cow = int(re.search(r'network entity id (\d+)', line)[1])
        start, before, wire, _ = shot.fire('mob')
        shot.until(lambda r: r['last'] == 'COW')
        lit = shot.read(calls='1/1/1/1/1/1/0', action='ADDED/true/-/1200')
        assert lit['cow'].startswith(f'{cow}/8.0/true/'), lit
        assert wait_until(lambda: b'\0\0\x40\xff' in meta(victim, before, cow)), meta(victim, before, cow)
        watch = join('SpectralMob')
        assert wait_until(lambda: b'\0\0\x40\xff' in meta(watch, 0, cow)), meta(watch, 0, cow)
        print('PASS living mob damage, potion event, effect API and glowing metadata for existing and new observers')

        expect(admin, '/setblock 4 -58 6 stone', 'Changed')
        position(admin, admin, 4.5, .5)
        start, before, wire, key = shot.fire('saved')
        shot.until(lambda r: r['last'] == 'block')
        shot.read(arrow=f'{wire}/{key}/1007/true/ALLOWED')
    mob_data = (out / 'world/mobs.dat').read_bytes()
    assert mob_data[:8] in (b'MCMOBS3\n', b'MCMOBS5\n') and zlib.crc32(mob_data[:-4]) == int.from_bytes(mob_data[-4:], 'little')
    end = len(mob_data)-4
    if mob_data[:8] == b'MCMOBS5\n':
        end -= 26
        assert struct.unpack_from('<HBBHHH16s',mob_data,end) == (0,0,2,0,0,0,bytes(16))
    remaining = int.from_bytes(mob_data[end-4:end], 'little')
    assert 0 < remaining <= 1200
    path = out / 'world/projectiles.dat'
    saved = path.read_bytes()
    assert saved[:12] == b'ASTARR\0\1\0\0\0\1' and len(saved) == 12 + 21 * 8 + 4
    assert struct.unpack_from('>I', saved, len(saved)-4)[0] == zlib.crc32(saved[:-4])
    assert str(uuid.UUID(bytes=saved[20:36])) == key and saved[36:52] == fp.offline_uuid(ADMIN)
    packed = struct.unpack_from('>21q', saved, 12)[12]
    assert packed >> 32 == 1007 and packed & (1 << 23), packed
    with server(out, args, 'spectral-restart') as (admin, join):
        shot = Spectral(admin)
        recovered = shot.until(lambda r: r['cow'] != '-' and r['arrow'] != '-')
        cow, hp, glow, duration, amp = recovered['cow'].split('/')
        assert (hp, glow, amp) == ('8.0', 'true', '0') and 0 < int(duration) <= remaining, recovered
        assert wait_until(lambda: b'\0\0\x40\xff' in meta(admin, 0, int(cow)))
        fields = recovered['arrow'].split('/')
        assert fields[1:] == [key, '1007', 'true', 'ALLOWED'], recovered
        assert any(r[1] == key and r[3] == (0., 0., 0.) for r in arrow_spawns(admin, 0, 123))
        old = len(admin.packets)
        position(admin, admin, 4.5, 5.5)
        shot.until(lambda r: r['arrow'] == '-' and r['ammo'] == '4/2')
        assert collects(admin, old).count((int(fields[0]), admin.entity_id, 1)) == 1
    assert len(path.read_bytes()) == 16
    print('PASS spectral projectile and glowing mob CRC, stable UUID, remaining duration and post-restart pickup')
