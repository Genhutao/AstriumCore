"""Public API plugin and two real 774 clients. Called by player_death_probe --pearls."""
import math
import struct
import time

from arrow_checks import arrow_spawns, meta, position, removed
from player_death_probe import (VICTIM, change_dimension, confirm_arrival, decode_set_health, expect, fp,
                                pids_since, receive, respawn, server, wait_until)


class Pearls:
    def __init__(self, admin):
        self.admin = admin
        self.seq = 0

    def read(self, action='state', **wanted):
        body = expect(self.admin, '/pearlprobe ' + action, 'PP ')
        data = body.split('PP ',1)[1].split(' end',1)[0].split()
        row = dict(token.split('=',1) for token in data if '=' in token)
        assert row.get('fault') == '-', (action, row)
        for key, value in wanted.items():
            assert row[key] == value, (action,key,value,row)
        return row

    def until(self, predicate):
        deadline = time.monotonic() + 8
        while True:
            row = self.read()
            if predicate(row):
                return row
            assert time.monotonic() < deadline, row
            time.sleep(.07)

    def prepare(self, case):
        expect(self.admin, '/tp 0.5 -59 0.5 0 0', 'Teleported')
        self.admin.move(.5,-59,.5)
        return self.read('prepare '+case, cooldown='0', owned='0', hp='20.0', active='false')

    def use(self, hand=0, wait=True):
        self.seq += 1
        start = len(self.admin.packets)
        self.admin.send(0x40, fp.vi(hand) + fp.vi(self.seq) + struct.pack('>ff',0,0))
        if wait:
            assert self.admin.wait_packet(lambda p:p[0] == 4 and fp.read_vi(p[1])[0] == self.seq,
                                          start=start, timeout=6)
        return start


def cooldowns(bot, start):
    out = []
    for pid, body, _ in bot.packets[start:]:
        if pid != 0x16:
            continue
        size, offset = fp.read_vi(body)
        key = body[offset:offset+size].decode()
        ticks, end = fp.read_vi(body,offset+size)
        assert len(body) == end
        out.append((key,ticks))
    return out


def check_pearls(out,args):
    with server(out,args,'pearls') as (admin,join):
        victim = join(VICTIM)
        shot = Pearls(admin)
        expect(admin,'/gamerule naturalRegeneration false','is now set to: false')
        expect(admin,'/gamerule enderPearlsVanishOnDeath','currently set to: true')
        expect(admin,'/gamemode survival','Survival')
        expect(admin,'/gamemode survival '+VICTIM,'Survival')
        position(admin,victim,3.5,8.5)
        expect(admin,'/setblock 0 -58 6 stone','Changed')
        for case,calls,item in [('veto-throw','1/0/0/0/0','ENDER_PEARL/3'),
                                ('veto-launch','1/1/0/0/0','ENDER_PEARL/3'),
                                ('replace','1/0/0/0/0','APPLE/2')]:
            shot.prepare(case)
            first = shot.use()
            shot.read(hand=item,calls=calls,active='false',cooldown='0',owned='0', live='false')
            assert not arrow_spawns(admin,first,44)
        print('PASS Paper throw and launch vetoes, stale hand replacement, no debit or cooldown')

        shot.prepare('plain')
        old = len(victim.packets)
        first = shot.use()
        shot.use()
        row = shot.until(lambda r:r['calls']=='1/1/1/1/1')
        assert row['hand'] == 'ENDER_PEARL/2' and row['hp'] == '15.0' and row['cause'] == 'FALL/NORMAL',row
        assert row['hit'] == '0/-58/6/NORTH' and row['owned']=='0',row
        shot.until(lambda item:item['next'] == 'ok')
        pos = tuple(float(n) for n in row['at'].split('/'))
        assert pos[0] == .5 and -57.8 < pos[1] < -57.4 and 4.9 < pos[2] < 5.1, row
        assert ('minecraft:ender_pearl',20) in cooldowns(admin,first)
        assert wait_until(lambda: 15 in decode_set_health(admin.packets,first))
        assert wait_until(lambda: arrow_spawns(victim,old,44))
        own, peer = arrow_spawns(admin,first,44), arrow_spawns(victim,old,44)
        assert len(own) == 1 and own == peer, (own,peer)
        wire, key, _, velocity, _, owner = peer[0]
        assert owner == admin.entity_id and math.isclose(velocity[2],1.5,abs_tol=.001),peer
        assert wait_until(lambda: removed(victim,old,wire))
        assert meta(victim,old,wire)[0] == b'\0\0\0\xff'
        assert 0x46 in pids_since(admin,first)
        print('PASS 774 pearl launch, duplicate-use cooldown, free-space arrival, exact five damage and remove')
        for case, hp, calls in [('veto-contact','20.0','1/1/1/0/0'),('veto-move','20.0','1/1/1/1/0'),
                                ('veto-cost','20.0','1/1/1/1/1'),('edit-cost','18.0','1/1/1/1/1'),
                                ('redirect','15.0','1/1/1/1/1'),('free','15.0','1/1/1/1/1'),
                                ('off','15.0','1/1/1/1/1')]:
            shot.prepare(case)
            cursor = shot.use(int(case=='off'))
            row = shot.until(lambda r:r['owned']=='0' and r['calls'].startswith('1/1/1'))
            assert row['calls']==calls and row['hp']==hp and row['live']=='false',row
            assert row['hand']=='ENDER_PEARL/'+('3' if case=='free' else '2'),row
            assert len(arrow_spawns(admin,cursor,44)) == 1
            if case in ('veto-contact','veto-move'):
                assert row['at'].startswith('0.500/-59.000/0.500/') and 0x46 not in pids_since(admin,cursor),row
            if case=='redirect':
                assert row['at']=='4.500/-59.000/4.500/73.0/14.0',row
        print('PASS cancelled contact, teleport and cost, location edits, offhand and no-consume semantics')

        expect(admin,'/gamerule fallDamage false','is now set to: false')
        shot.prepare('safe')
        shot.use()
        row=shot.until(lambda r:r['owned']=='0' and r['calls']=='1/1/1/1/0')
        assert row['hp']=='20.0',row
        expect(admin,'/gamerule fallDamage true','is now set to: true')
        expect(admin,'/gamemode creative','Creative')
        shot.prepare('creative')
        shot.use()
        row=shot.until(lambda r:r['owned']=='0' and r['calls']=='1/1/1/1/0')
        assert row['hp']=='20.0' and row['hand']=='ENDER_PEARL/3',row
        expect(admin,'/gamemode survival','Survival')
        shot.prepare('api')
        shot.read('api')
        row=shot.until(lambda r:r['owned']=='0' and r['calls']=='0/1/1/1/1')
        assert row['cooldown']=='0' and row['hand']=='ENDER_PEARL/3',row
        print('PASS fallDamage immunity, creative immunity and Bukkit launchProjectile without item consumption')

        shot.prepare('nether')
        cursor=shot.use()
        receive(admin,0x50,cursor)
        confirm_arrival(admin,cursor,'the_nether')
        row=shot.until(lambda r:r['calls']=='1/1/1/1/1')
        assert row['hp']=='18.0' and row['cause']=='FALL/NETHER' and row['world']=='NETHER',row
        change_dimension(admin,admin,'overworld',-59)
        print('PASS redirected transfer charges damage after the destination world becomes active')

        position(admin,victim,.5,3.5)
        shot.prepare('entity')
        shot.use()
        row=shot.until(lambda r:r['owned']=='0' and r['calls']=='1/1/1/1/1')
        assert row['hit']=='victim/'+str(victim.entity_id) and row['hp']=='15.0',row
        position(admin,victim,3.5,8.5)
        print('PASS swept entity contact teleports the shooter rather than damaging the hit player')

        for vanish in (True,False):
            expect(admin,'/gamerule minecraft:ender_pearls_vanish_on_death '+str(vanish).lower(),
                   'is now set to: '+str(vanish).lower())
            shot.prepare('hold')
            start=shot.use()
            row=shot.until(lambda r:r['owned']=='1')
            uid=row['id']
            assert uid!='-'
            before=len(admin.packets)
            expect(admin,'/kill '+admin.name,'Killed')
            receive(admin,0x42,before)
            respawn(admin)
            row=shot.read(owned='0' if vanish else '1')
            if not vanish:
                assert row['id']==uid,row
        print('PASS death removes or preserves owned flying pearls according to the saved gamerule')
    with server(out,args,'pearls-restart') as (admin,join):
        shot=Pearls(admin)
        expect(admin,'/gamerule enderPearlsVanishOnDeath','currently set to: false')
        row=shot.until(lambda r:r['owned']=='1')
        assert row['id']==uid,row
        assert wait_until(lambda:any(s[1]==uid for s in arrow_spawns(admin,0,44)))
        shot.read('release')
        row=shot.until(lambda r:r['owned']=='0' and r['calls'].startswith('0/0/1/1/'))
        assert row['hit']=='0/-58/6/NORTH',row
    print('PASS no-gravity pearl survives shutdown and resumes under the returning player UUID')
