"""Real 774 crossbow use, discharge, veto, piercing, inventory and restart checks."""
import math
import struct
import time

from player_death_probe import ADMIN, VICTIM, decode_set_health, expect, fp, server, wait_until
from arrow_checks import arrow_spawns, meta, position, removed


def charged_wire(bot, start, free=False):
    marker = b'\x01\x00\x16\x0a\x00' if free else b'\x00\x00'
    stack = (fp.vi(1) + fp.vi(fp.item_id('CROSSBOW')) + b'\x01\x00\x2f\x01' +
             fp.vi(1) + fp.vi(fp.item_id('ARROW')) + marker)
    return any(stack in bytes(body) for pid, body, _ in bot.packets[start:] if pid in (0x12, 0x14, 0x61, 0x64))


class Crossbows:
    def __init__(self, admin, observer=None):
        self.admin = admin
        self.observer = observer
        self.seq = 0

    def read(self, action='state', **expected):
        body = expect(self.admin, '/crossbowprobe ' + action, 'CB ')
        fields = body.split('CB ', 1)[1].split(' end', 1)[0].split()
        row = dict(x.split('=', 1) for x in fields if '=' in x)
        assert row.get('fault') == '-', (action, row)
        for field, value in expected.items():
            assert row.get(field) == value, (action, field, value, row)
        return row

    def until(self, **fields):
        end = time.monotonic() + 6
        while True:
            row = self.read()
            if all(row[k] == v for k, v in fields.items()):
                return row
            assert time.monotonic() < end, (fields, row)
            time.sleep(.06)

    def use(self, hand=0):
        start = len(self.admin.packets)
        self.seq += 1
        self.admin.send(0x40, fp.vi(hand) + fp.vi(self.seq) + struct.pack('>ff', 0., 0.))
        assert self.admin.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == self.seq, start=start, timeout=6)
        return start

    def release(self):
        self.seq += 1
        self.admin.send(0x28, fp.vi(5) + struct.pack('>qB', 0, 0) + fp.vi(self.seq))
        self.until(active='false')

    def draw(self, mode, real=False):
        self.read('prepare ' + mode)
        start = self.use(int(mode == 'offhand'))
        self.until(active='true')
        if not real:
            self.read('hold 26')
        return start

    def load(self, mode, real=False):
        start = self.draw(mode, real)
        row = self.until(load='1/1', active='true')
        assert row['fire'] == '0/0/0/0' and row['hits'] == '0' and row['ammo'] == ('3' if mode == 'free' else '2'), row
        assert row['hand'] == ('OFF_HAND' if mode == 'offhand' else 'HAND'), row
        prefix = row['off'] if mode == 'offhand' else row['main']
        flags = 'PFF' if mode.startswith('volley') else 'F' if mode == 'free' else 'P'
        assert prefix.endswith('/' + flags), row
        assert not arrow_spawns(self.admin, start), row
        self.release()
        self.read(active='false', stops='1', load='1/1')
        return row, start

    def fire(self, count=1, hand=0):
        peer = len(self.observer.packets) if self.observer else 0
        start = self.use(hand)
        assert wait_until(lambda: len(arrow_spawns(self.admin, start)) >= count), self.read()
        own = arrow_spawns(self.admin, start)
        assert len(own) == count and len({a[1] for a in own}) == count, own
        for item in own:
            assert item[5] == self.admin.entity_id and math.isclose(math.hypot(*item[3]), 3.15, abs_tol=.001), item
        if self.observer:
            assert wait_until(lambda: arrow_spawns(self.observer, peer) == own), (own, arrow_spawns(self.observer, peer))
        return start, peer, own


def check_crossbows(out, args):
    with server(out, args, 'crossbow') as (admin, join):
        victim = join(VICTIM)
        for rule, value in [('doMobSpawning', 'false'), ('naturalRegeneration', 'false'), ('pvp', 'true')]:
            expect(admin, f'/gamerule {rule} {value}', 'is now set to: ' + value)
        for bot in [admin, victim]:
            expect(admin, '/gamemode survival ' + bot.name, 'Survival')
            expect(admin, '/clear ' + bot.name, 'Cleared')
        position(admin, admin, .5, .5)
        position(admin, victim, .5, 10.5)
        expect(admin, '/fill -3 -59 6 3 -56 6 stone', 'Successfully filled')
        cb = Crossbows(admin, victim)

        # A charged stack is already visible on the wire while the hand is still raised.
        normal, packets = cb.load('normal', real=True)
        assert int(normal['tick']) == 25, normal
        assert wait_until(lambda: charged_wire(admin, packets)), normal
        start, peer, arrows = cb.fire()
        cb.until(main='C/1/-', ammo='2', active='false', fire='1/1/1/0', live='1/1/1/1', hits='1')
        assert meta(victim, peer, arrows[0][0])[0] == bytes.fromhex('0000000800010a0800ff')
        cb.release()
        cb.read(main='C/1/-', ammo='2', fire='1/1/1/0')
        # The arrow is lodged in the wall. Read back the projectile seen on
        # the wire before the next test modifies the shooter's inventory.
        arrow = arrows[0][1]
        expect(admin, '/execute if entity @e[type=arrow,distance=..12]', 'Test passed, count: 1')
        expect(admin, '/execute if entity @e[type=#minecraft:arrows,distance=..12]', 'Test passed, count: 1')
        expect(admin, '/execute in minecraft:the_nether unless entity @e[type=arrow,distance=..12]', 'Test passed')
        expect(admin, f'/data get entity {arrow} id', 'following entity data: "minecraft:arrow"')
        expect(admin, '/data get entity @n[type=arrow] inGround', 'following entity data: 1b')
        expect(admin, '/data get entity @n[type=arrow] pickup', 'following entity data: 1b')
        expect(admin, '/data get entity @n[type=arrow] item.id', 'following entity data: "minecraft:arrow"')
        expect(admin, '/execute if data entity @n[type=arrow] Owner', 'Test passed')
        expect(admin, f'/data modify entity {arrow} damage set value 99d', 'Unable to modify entity data')
        expect(admin, '/scoreboard objectives add shaft dummy', "Added objective 'shaft'")
        expect(admin, '/scoreboard players set @e[type=arrow] shaft 17', "Set " + arrow + "'s score")
        expect(admin, '/execute if entity @n[type=arrow,scores={shaft=17}]', 'Test passed, count: 1')
        expect(admin, '/scoreboard objectives remove shaft', "Removed objective 'shaft'")
        print('PASS projectile query matches wire UUID, loaded dimension, arrow tags and scoreboard identity')

        quick, _ = cb.load('quick', real=True)
        assert int(quick['tick']) == 10, quick
        cb.fire()
        cb.until(hits='1', main='C/1/-', ammo='2', live='1/1/1/1')
        print('PASS held 25 ticks and Quick Charge III 10 ticks, real charged inventory packet, one discharge')

        cb.draw('short', real=True)
        cb.release()
        cb.read(main='C/0/-', ammo='3', load='0/0', fire='0/0/0/0', stops='1')
        cb.read('prepare empty')
        mark = cb.use()
        cb.read(main='C/0/-', active='false', ammo='0', load='0/0')
        assert not arrow_spawns(admin, mark)
        cb.load('offhand')
        cb.fire(hand=1)
        cb.until(hits='1', main='-', off='C/1/-', hand='OFF_HAND', ammo='2', live='1/1/1/1')
        print('PASS sub-threshold release, empty quiver and independent offhand charging and firing')

        for mode, expected, main, ammo in [('load-veto', '1/0', 'C/0/-', '3'),
                                            ('swap-load', '1/0', 'STICK', '3'),
                                            ('ready-veto', '1/1', 'C/0/-', '3'),
                                            ('swap-ammo', '1/1', 'C/0/-', '0')]:
            cursor = cb.draw(mode)
            cb.until(active='false', main=main, ammo=ammo, load=expected, fire='0/0/0/0')
            cb.release()
            assert not arrow_spawns(admin, cursor)
        print('PASS load and ammunition vetoes and stale listener edits cannot charge a replaced slot')

        for mode, fire, item in [('shoot-veto', '1/0/0/0', 'C/0/P'), ('launch-veto', '1/1/0/0', 'C/0/P'),
                                 ('swap-shot', '1/0/0/0', 'STICK'), ('volley-veto', '2/1/1/0', 'C/0/PFF')]:
            cb.load(mode)
            cursor = cb.use()
            cb.until(fire=fire, main=item, ammo='2', live='0/0/0/0')
            assert not arrow_spawns(admin, cursor)
        cb.read('mode normal')
        cursor, _, volley = cb.fire(3)
        cb.until(fire='5/4/4/0', main='C/3/-', ammo='2', live='3/3/1/3', hits='3')
        spread = sorted(math.degrees(math.atan2(a[3][0], a[3][2])) for a in volley)
        assert all(abs(a - b) < .02 for a, b in zip(spread, [-10, 0, 10])), spread
        position(admin, admin, .5, 5.5)
        cb.until(ammo='3', live='2/2/0/2')
        assert removed(admin, cursor, volley[0][0])
        position(admin, admin, .5, .5)
        print('PASS atomic three-arrow launch, second shot veto, distinct directions and one recoverable arrow')

        cb.load('wear-veto')
        cb.fire()
        cb.until(hits='1', fire='1/1/1/0', main='C/0/-', ammo='2')
        cb.load('broken')
        cb.fire()
        cb.until(hits='1', fire='1/1/1/1', main='-', ammo='2')
        _, cursor = cb.load('free')
        assert wait_until(lambda: charged_wire(admin, cursor, True))
        cb.fire()
        cb.until(main='C/1/-', fire='1/1/1/0', ammo='3', live='1/1/0/1')
        expect(admin, '/gamemode creative ' + ADMIN, 'Creative')
        cb.draw('empty')
        cb.until(main='C/0/F', ammo='0', active='true')
        cb.release()
        cb.fire()
        cb.until(main='C/0/-', ammo='0', live='1/1/0/1', fire='1/1/0/0')
        expect(admin, '/gamemode survival ' + ADMIN, 'Survival')
        print('PASS cancelled wear, final durability, no-consume load marker and creative immunity to wear')

        # The earlier arrow would resume flight after its support block is removed.
        cb.read('clear', live='0/0/0/0')
        # Two bodies in one segment. Piercing I bypasses the raised shield, hits each once and expires.
        expect(admin, '/fill -3 -59 6 3 -56 6 air', 'Successfully filled')
        watcher = join('DeathWatcher')
        expect(admin, '/gamemode survival ' + watcher.name, 'Survival')
        expect(admin, '/clear ' + watcher.name, 'Cleared')
        position(admin, watcher, .5, 8.5)
        expect(admin, f'/tp {VICTIM} 0.5 -59 7.5 180 0', 'Teleported')
        expect(admin, f'/item replace entity {VICTIM} offhand with shield', 'with 1 shield')
        b = len(victim.packets)
        victim.send(0x40, fp.vi(1) + fp.vi(51) + struct.pack('>ff', 180., 0.))
        assert victim.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == 51, start=b, timeout=6)
        cb.until(victim='20.0/true/SHIELD/0')
        cb.load('pierce')
        w = len(watcher.packets)
        start, peer, shots = cb.fire()
        wire = shots[0][0]
        cb.until(main='C/1/-', ammo='2', victim='17.0/true/SHIELD/0', damage='2', hits='2',
                 targets=f'-/{victim.entity_id}/{watcher.entity_id}', live='0/0/0/0')
        assert wait_until(lambda: removed(admin, start, wire))
        assert meta(victim, peer, wire)[0] == bytes.fromhex('0000000800010900010a0800ff')
        for bot, cursor in [(victim, peer), (watcher, w)]:
            assert wait_until(lambda: 17. in decode_set_health(bot.packets, cursor))
            expected = fp.vi(bot.entity_id) + fp.vi(0) + fp.vi(admin.entity_id + 1) + fp.vi(wire + 1) + b'\0'
            assert [bytes(body) for pid, body, _ in bot.packets[cursor:] if pid == 0x19 and
                    fp.read_vi(body)[0] == bot.entity_id] == [expected]
        print('PASS Piercing I metadata and ordered swept hits on two players, raised shield bypass and health sync')

        # A private scoreboard on the front player disallows friendly fire.
        # A fresh non-piercing arrow must skip them before choosing the nearest
        # entity, or the player immediately behind in this segment goes unharmed.
        victim.send(0x28, fp.vi(5) + struct.pack('>qB', 0, 0) + fp.vi(52))
        cb.until(victim='17.0/false/SHIELD/0')
        position(admin, victim, .5, 7.5)
        position(admin, watcher, .5, 8.5)
        cb.read('board target')
        cb.load('team')
        w = len(watcher.packets)
        start, peer, shots = cb.fire()
        wire = shots[0][0]
        cb.until(main='C/1/-', ammo='2', hits='1', damage='1', targets=f'-/{watcher.entity_id}',
                 victim='17.0/false/SHIELD/0', live='0/0/0/0')
        assert wait_until(lambda: removed(admin, start, wire))
        assert wait_until(lambda: 14. in decode_set_health(watcher.packets, w))
        assert not any(pid == 0x19 and fp.read_vi(body)[0] == victim.entity_id
                       for pid, body, _ in victim.packets[peer:])
        print('PASS non-piercing arrow skips a protected teammate and hits the next target in the same segment')

        # Damage uses the attacker's current scoreboard. The victim's private
        # board is not a substitute, and denial precedes Bukkit damage events.
        position(admin, victim, .5, 2.5)
        cb.read('board shooter', melee='0')
        mark = len(victim.packets)
        admin.send(0x19, fp.vi(victim.entity_id) + fp.vi(1) + b'\x00')
        cb.read(melee='0')
        time.sleep(.6)
        cb.read(melee='0', victim='17.0/false/SHIELD/0')
        assert not any(pid in (0x19, 0x29, 0x63, 0x66) for pid, _, _ in victim.packets[mark:])
        cb.read('board target', melee='0')
        mark = len(victim.packets)
        admin.send(0x19, fp.vi(victim.entity_id) + fp.vi(1) + b'\x00')
        cb.until(melee='1')
        assert wait_until(lambda: any(0 < h < 17. for h in decode_set_health(victim.packets, mark)))
        cb.read('board main')
        print('PASS attacker private scoreboard blocks melee before events, replacing it restores melee')

        expect(admin, '/fill -3 -59 6 3 -56 6 stone', 'Successfully filled')
        cb.load('volley')
        cb.read(main='C/0/PFF', ammo='2', live='0/0/0/0')
    with server(out, args, 'crossbow-restart') as (admin, join):
        cb = Crossbows(admin)
        cb.read(main='C/0/PFF', ammo='2', active='false', load='0/0')
        cb.fire(3)
        cb.until(main='C/3/-', ammo='2', fire='3/3/3/0', live='3/3/1/3', hits='3')
    with server(out, args, 'crossbow-impact-restart') as (admin, join):
        cb = Crossbows(admin)
        cb.until(main='C/3/-', ammo='2', live='3/3/1/3', active='false')
        position(admin, admin, .5, 5.5)
        cb.until(main='C/3/-', ammo='3', live='2/2/0/2')
    print('PASS charged volley survives player save, fired arrows survive another restart without duplicating pickup')
