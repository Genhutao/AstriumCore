"""Protocol 774 regular-player potions, item debits, splash events, area clouds and reload."""
from __future__ import annotations

import itertools
import json
from pathlib import Path
import struct
import time

import functional_probe as fp
from arrow_checks import arrow_spawns, meta, removed
from command_probe import decode_block_updates, wait_until
from dragon_battle_probe import check
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from smithing_probe import Reader

WATCH, ACTOR = 'PotionWatcher', 'PotionActor'
OWNER, OBSERVER = (.5, 152., .5), (6.5, 152., .5)
SEQ = itertools.count(551)
SPLASH, LINGER, DRINK = 'SPLASH_POTION', 'LINGERING_POTION', 'POTION'
IDS = dict(WATER=0, SWIFTNESS=13, STRONG_SWIFTNESS=15, STRENGTH=34, HEALING=24, HARMING=26,
           STRONG_HARMING=27, REGENERATION=31, WEAKNESS=37)
EMPTY = (0, 0, None)


def expect(row, **expected):
    for k, value in expected.items():
        text = str(value).lower() if isinstance(value, bool) else str(value)
        check(row.get(k) == text, k, value, row)
    return row


def paper(admin, operation='state', **expected):
    data = command(admin, '/potionprobe ' + operation, 'PT ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in data.split('PT ', 1)[1].split(' end', 1)[0].split())
    return expect(row, errors='-', op=False, **expected)


def await_state(admin, test, timeout=4):
    end = time.monotonic() + timeout
    while True:
        row = paper(admin)
        if test(row):
            return row
        check(time.monotonic() < end, 'condition not reached', row)
        time.sleep(.09)


def use(player, off=False, pitch=90.):
    start = len(player.packets)
    player.send(0x40, fp.vi(int(off)) + fp.vi(next(SEQ)) + struct.pack('>ff', 0., pitch))
    return start


def stack(r):
    count = r.vi()
    if not count:
        return EMPTY
    item, patch, removed = r.vi(), r.vi(), r.vi()
    check(patch in (0, 1) and removed == 0, 'item patch', count, item, patch, removed)
    contents = None
    if patch:
        check(r.vi() == 49 and r.vi() == 1, 'potion contents', item)
        contents = r.vi()
        check(r.take(3) == bytes(3), 'unexpected color/custom effects/key')
    return count, item, contents


def inventory(player, start):
    for pid, body, _ in reversed(player.packets[start:]):
        if pid != 0x12:
            continue
        r = Reader(body)
        if r.vi() != 0:
            continue
        r.vi()
        slots = [stack(r) for _ in range(r.vi())]
        check(stack(r) == EMPTY, 'cursor')
        r.end()
        check(all(s == EMPTY for i, s in enumerate(slots) if i not in (36, 45)), 'duplicate/refund', slots)
        return slots[36], slots[45]
    return None


def held(player, start, off, expected):
    one, two = ((4, fp.item_id('APPLE'), None), expected) if off else (expected, (3, fp.item_id('APPLE'), None))
    check(wait_until(lambda: inventory(player, start) == (one, two), 2),
          'held', one, two, inventory(player, start))


def scene(admin, join, restart=False):
    fp.wait_initial_sync(admin)
    player = join(ACTOR)
    fp.wait_initial_sync(player)
    if not restart:
        command(admin, '/fill -7 150 -6 9 151 8 stone', 'Successfully filled')
        command(admin, '/gamerule natural_health_regeneration false', 'is now set to: false')
        command(admin, '/gamemode survival ' + ACTOR, 'Survival')
    tp(admin, player, OWNER, WATCH)
    tp(admin, admin, OBSERVER, WATCH)
    return player


def setup(admin, player, mode, material, potion, off):
    before = len(player.packets)
    paper(admin, f'setup {mode} {material} {potion}' + (' off' if off else ''), clicks=0,
          first='APPLE' if off else material, second=material if off else 'APPLE')
    expected = (1, fp.item_id(material), IDS[potion])
    held(player, before, off, expected)
    return expected


def throw(admin, player, mode, material=SPLASH, potion='SWIFTNESS', off=False):
    expected = setup(admin, player, mode, material, potion, off)
    if mode in ('changeveto', 'extinguish'):
        paper(admin, 'ignite', fire='FIRE')
    peer = len(admin.packets)
    own = use(player, off)
    kind = 105 if material == SPLASH else 106
    veto = mode in ('interact', 'playercancel', 'launchcancel', 'swap')
    final = expected if veto or mode in ('free', 'creative') else EMPTY
    if mode == 'swap':
        final = (6, fp.item_id('CARROT'), None)
    held(player, own, off, final)
    if veto:
        row = await_state(admin, lambda x: int(x['clicks']) > 0)
        time.sleep(.13)
        check(not arrow_spawns(player, own, kind) and not arrow_spawns(admin, peer, kind), 'veto leak', row)
        return expect(row, clicks=1, pp=int(mode != 'interact'), launch=int(mode == 'launchcancel'),
                      flying=0, clouds=0, speed=0, hits=0)
    check(wait_until(lambda: arrow_spawns(player, own, kind) and arrow_spawns(admin, peer, kind), 3),
          'missing spawn', mode, paper(admin))
    shot, = arrow_spawns(player, own, kind)
    other, = arrow_spawns(admin, peer, kind)
    wire, uid, _, velocity, _, _ = shot
    check(shot == other, 'observer spawn', shot, other)
    if mode != 'freeze' and not mode.startswith('peer'):
        check(-.6 < velocity[1] < -.4, 'throw velocity', shot)
    index = 15 if mode == 'rewrite' else IDS[potion]
    metadata = bytes([8, 7, 1]) + fp.vi(fp.item_id(material)) + bytes([1, 0, 49, 1, index, 0, 0, 0, 255])
    for viewer, start in ((player, own), (admin, peer)):
        check(wait_until(lambda: any(row.endswith(metadata) for row in meta(viewer, start, wire)), 2),
              'missing thrown item metadata', viewer.name, metadata.hex(), meta(viewer, start, wire))
    if mode == 'freeze':
        return paper(admin, wire=wire, uuid=uid, tag=potion, flying=1, launch=1, pp=1, hits=0)
    check(wait_until(lambda: removed(player, own, wire) and removed(admin, peer, wire), 3), 'remove', paper(admin))
    row = paper(admin, flying=0, pp=1, launch=1, hits=2 if mode == 'peerveto' else 1, clicks=1)
    check(row['order'].startswith('IPLH'), 'event order', row)
    for viewer, start in ((player, own), (admin, peer)):
        levels = [struct.unpack('>iqIB', body) for pid, body, _ in viewer.packets[start:]
                  if pid == 0x2d and len(body) == 17 and int.from_bytes(body[:4], 'big') in (2002, 2007)]
        vetoed = mode in ('splashcancel', 'lingercancel')
        check(len(levels) == (0 if vetoed else 1), 'splash count', mode, levels, row)
        if levels:
            event, pos, color, wide = levels[0]
            instant = potion in ('HARMING', 'HEALING', 'STRONG_HARMING')
            check(event == (2007 if instant else 2002) and wide == 0 and color >> 24 == 255,
                  'splash event', mode, levels)
        if material == LINGER and mode not in ('lingercancel', 'spawncancel'):
            check(wait_until(lambda: arrow_spawns(viewer, start, 3), 2), 'cloud absent', row)
            cloud, = arrow_spawns(viewer, start, 3)
            state = meta(viewer, start, cloud[0])
            check(cloud[1] == row['uuid'] and len(state) > 0 and b'\x09\x08\x01\x0a\x10\x15' in state[0],
                  'cloud metadata', cloud, state, row)
    return row


def launch_cases(admin, player, rows):
    for veto in ('interact', 'playercancel', 'swap', 'launchcancel'):
        rows[veto] = throw(admin, player, veto)
    for option in ('normal', 'partial', 'exclude', 'free', 'splashcancel', 'effectcancel', 'rewrite', 'creative'):
        if option == 'creative':
            command(admin, '/gamemode creative ' + ACTOR, 'Creative')
        row = throw(admin, player, option, off=option == 'normal')
        rows[option] = expect(row, splash=1, hit='STONE')
        if option in ('exclude', 'splashcancel', 'effectcancel'):
            expect(row, speed=0, effects=int(option == 'effectcancel'))
        else:
            expect(row, effect='speed', effects=1, duration=1800 if option in ('partial', 'rewrite') else 3600,
                   cause='POTION_SPLASH', amp=int(option == 'rewrite'))
            check(0 < int(row['speed']) <= int(row['duration']), 'speed', row)
    command(admin, '/gamemode survival ' + ACTOR, 'Survival')


def peers(admin, player, join, rows):
    peer = join('PotionPeer')
    fp.wait_initial_sync(peer)
    tp(admin, peer, (.5, 152., 2.5), WATCH)
    command(admin, '/gamemode survival PotionPeer', 'Survival')
    command(admin, '/gamerule pvp false', 'is now set to: false')
    for option, potion in (('peerharm', 'HARMING'), ('peerweak', 'WEAKNESS'), ('peerspeed', 'SWIFTNESS')):
        row = throw(admin, player, option, SPLASH, potion)
        expect(row, hit='PLAYER', peerHits=1, peerWeak=0, peerHp=20., intensity=1., damages=0)
        check((int(row['peerSpeed']) > 0) == (option == 'peerspeed'), 'beneficial PvP', row)
        rows[option] = row
    command(admin, '/gamerule pvp true', 'is now set to: true')
    command(admin, '/team add potioncrew', "Added team 'potioncrew'")
    command(admin, '/team join potioncrew ' + ACTOR + ' PotionPeer', "Added PotionPeer to team 'potioncrew'")
    command(admin, '/team modify potioncrew friendlyFire false', 'to false')
    rows['friendly'] = expect(throw(admin, player, 'peerteam', SPLASH, 'HARMING'), hit='PLAYER',
                              peerHits=1, damages=0, peerHp=20., hp=20.)
    command(admin, '/team remove potioncrew', "Removed team 'potioncrew'")
    rows['contact_veto'] = expect(throw(admin, player, 'peerveto', SPLASH, 'HARMING'), hit='STONE',
                                  peerHits=1, splash=1, damages=0, peerHp=20.)
    row = throw(admin, player, 'peeractive', SPLASH, 'WEAKNESS')
    check(int(row['peerWeak']) > 0, 'weakness did not apply', row)
    rows['contact'] = expect(row, peerHits=1, hit='PLAYER', intensity=1., effect='weakness', duration=1800)
    tp(admin, peer, (.5, 152., 3.5), WATCH)
    mark = len(peer.packets)
    row = throw(admin, player, 'peerunowned', SPLASH, 'HARMING')
    rows['unowned'] = expect(row, peerHits=1, hit='PLAYER', peerHp=14., damages=1, hp=20.)
    from player_death_probe import decode_set_health
    check(wait_until(lambda: 14. in decode_set_health(peer.packets, mark), 3), 'victim health', row)
    tp(admin, peer, (7.5, 152., 3.5), WATCH)


def dimensions(admin, player, join, rows):
    # Keep the thrower and one observer at the same numeric positions in two
    # dimensions. A live cloud persists while viewers leave and return.
    observer = join('PotionRemote')
    fp.wait_initial_sync(observer)
    command(admin, '/gamemode creative PotionRemote', 'Creative')

    def switch(destination):
        before = len(observer.packets)
        command(admin, f'/execute in {destination} run tp PotionRemote .5 152 .5', 'Teleported')
        for packet in (0x50, 0x46, 0x2c):
            check(observer.wait_packet(lambda p: p[0] == packet, start=before, timeout=15), 'switch', packet)
        observer.move(*OWNER)
        command(observer, '/list', WATCH)
        return before

    switch('the_nether')
    before = len(observer.packets)
    held_cloud = throw(admin, player, 'persist', LINGER, 'STRENGTH')
    wire = int(held_cloud['wire'])
    check(not arrow_spawns(observer, before, 106) and not arrow_spawns(observer, before, 3) and
          not any(pid == 0x2d and body[:4] == struct.pack('>i', 2002) for pid, body, _ in observer.packets[before:]),
          'cross-world leakage', held_cloud)
    rows['foreign'] = held_cloud
    before = switch('overworld')
    check(wait_until(lambda: arrow_spawns(observer, before, 3), 6), 'cloud not sent after dimension change')
    spawned, = arrow_spawns(observer, before, 3)
    check(spawned[:2] == (wire, held_cloud['uuid']), 'resynced cloud changed', spawned)
    rows['returned'] = paper(admin, clouds=1, wire=wire)
    tp(admin, observer, (7.5, 152., 4.5), WATCH)
    paper(admin, 'setup reset POTION WATER')
    check(wait_until(lambda: removed(observer, before, wire), 3), 'cloud removal after return', wire)


def plugin_api(admin, player, rows):
    row = throw(admin, player, 'reentrant')
    check(0 < int(row['speed']) <= 500, 'nested effect lost', row)
    rows['reentry'] = expect(row, activeAmp=3)
    row = throw(admin, player, 'freeze')
    wire = int(row['wire'])
    markers = [(viewer, len(viewer.packets)) for viewer in (player, admin)]
    action = paper(admin, 'shatter', flying=0, hits=0, splash=1, effects=1)
    for viewer, start in markers:
        check(wait_until(lambda: removed(viewer, start, wire), 3), 'missing plugin removal', action)
        check(sum(pid == 0x2d and body[:4] == struct.pack('>i', 2002) for pid, body, _ in
                  viewer.packets[start:]) == 1, 'missing plugin level event', action)
    rows['shattered'] = action


def drinks(admin, player, rows):
    for option in ('drinkcancel', 'drink', 'effectcancel'):
        off = option == 'drink'
        expect_hand = setup(admin, player, option, DRINK, 'SWIFTNESS', off)
        mark = use(player, off)
        row = await_state(admin, lambda x: x['drink'] == '1', 5)
        cancelled = option == 'drinkcancel'
        if cancelled:
            held(player, mark, off, expect_hand)
        else:
            # Successful consumption sends a local Set Player Inventory and a single finish status.
            expected = fp.vi(40 if off else 0) + fp.vi(1) + fp.vi(fp.item_id('GLASS_BOTTLE')) + bytes(2)
            finish = struct.pack('>iB', player.entity_id, 9)
            check(player.wait_packet(lambda q: q[0] == 0x6a and q[1] == expected, 4, mark), 'empty bottle', row)
            check(sum(pid == 0x22 and body == finish for pid, body, _ in player.packets[mark:]) == 1,
                  'consume exactly once', row)
            expect(row, first='APPLE' if off else 'GLASS_BOTTLE', second='GLASS_BOTTLE' if off else 'APPLE')
        expect(row, launch=0, effects=int(not cancelled), clicks=1)
        if not cancelled:
            expect(row, cause='POTION_DRINK', duration=3600, amp=0)
        check((int(row['speed']) > 0) == (option == 'drink'), 'consumption', row)
        rows['drink_' + option] = row


def clouds(admin, player, rows):
    for mode in ('lingercancel', 'spawncancel', 'applycancel', 'filter', 'resize', 'expire'):
        row = throw(admin, player, mode, LINGER, 'STRENGTH', off=mode == 'expire')
        cancelled = mode in ('lingercancel', 'spawncancel')
        expect(row, linger=1, spawn=int(mode != 'lingercancel'), clouds=int(not cancelled), splash=0)
        if not cancelled:
            wire = int(row['wire'])
            expect(row, entity='AREA_EFFECT_CLOUD', tag='STRENGTH')
            marks = [(viewer, len(viewer.packets)) for viewer in (admin, player)]
            row = await_state(admin, lambda x: int(x['applies']) > 0)
            if mode in ('filter', 'applycancel'):
                expect(row, effects=0, strength=0)
                check(2.8 < float(row['radius']) < 3., 'vetoed application shrank cloud', row)
            else:
                expect(row, effect='strength', cause='AREA_EFFECT_CLOUD', duration=900)
                check(0 < int(row['strength']) <= 900, 'strength duration', row)
                if mode == 'resize':
                    expect(row, radius=1.0)
                else:
                    check(2.3 < float(row['radius']) < 2.5, 'radius on use', row)
                row = await_state(admin, lambda x: x['clouds'] == '0')
                expect(row, applies=2 if mode == 'resize' else 1)
                for viewer, start in marks:
                    check(wait_until(lambda: removed(viewer, start, wire), 2), 'cloud retained', viewer.name, row)
        rows['cloud_' + mode] = row


def water(admin, player, rows):
    for mode in ('changeveto', 'extinguish'):
        row = throw(admin, player, mode, SPLASH, 'WATER')
        rows['water_' + mode] = expect(row, changes=1, water=1, effects=0, splash=1,
                                        fire='FIRE' if mode == 'changeveto' else 'AIR')


def instant(admin, player, rows):
    for mode in ('damagecancel', 'harm'):
        row = throw(admin, player, mode, SPLASH, 'HARMING')
        rows['harm_' + mode] = expect(row, damages=1, direct=SPLASH, victim='PLAYER',
                                      hp=20. if mode == 'damagecancel' else 14.)


def pen(admin):
    command(admin, '/fill 1 152 -1 3 153 1 glass hollow', 'Successfully filled')
    command(admin, '/fill 2 152 0 2 153 0 air', 'Successfully filled')
    command(admin, '/summon cow 2.5 152 0.5', 'Summoned new')
    await_state(admin, lambda q: float(q['mhp']) == 10.)


def mobs(admin, player, rows):
    pen(admin)
    row = throw(admin, player, 'mobeffectcancel', SPLASH, 'STRONG_SWIFTNESS')
    rows['mob_effect_veto'] = expect(row, effects=1, speed=0, mspeed=0)
    for mode, potion, result in (('mobdamagecancel', 'HARMING', 10.), ('mobharm', 'HARMING', 4.),
                                 ('mobhealveto', 'HEALING', 4.), ('mobheal', 'HEALING', 8.)):
        row = throw(admin, player, mode, SPLASH, potion)
        if potion == 'HARMING':
            expect(row, direct=SPLASH, victim='COW', damages=1)
        else:
            expect(row, heals=1)
        rows[mode] = expect(row, mhp=result)
    row = throw(admin, player, 'mobregen', SPLASH, 'REGENERATION')
    check(int(row['mregen']) > 0, 'regen timer', row)
    row = await_state(admin, lambda r: int(r['heals']) > 0, 4)
    check(float(row['mhp']) > 8., 'regen', row)
    rows['mob_regeneration'] = row
    from player_death_probe import orb_values
    for mode in ('mobdeathveto', 'mobkill'):
        markers = [(viewer, len(viewer.packets)) for viewer in (player, admin)]
        row = throw(admin, player, mode, SPLASH, 'STRONG_HARMING')
        rows[mode] = expect(row, deaths=1, victim='COW', mhp=4. if mode == 'mobdeathveto' else -1.)
        if mode == 'mobdeathveto':
            time.sleep(.6)
        for viewer, start in markers:
            if mode == 'mobdeathveto':
                check(not arrow_spawns(viewer, start, 71) and not orb_values(viewer, start), 'revive drops', row)
                continue
            check(wait_until(lambda: arrow_spawns(viewer, start, 71) and orb_values(viewer, start), 3),
                  'missing drops', row)
            drop, = arrow_spawns(viewer, start, 71)
            expected = b'\x08\x07\x02' + fp.vi(fp.item_id('EMERALD')) + b'\x00\x00\xff'
            check(any(item.endswith(expected) for item in meta(viewer, start, drop[0])), 'drop contents',
                  meta(viewer, start, drop[0]), row)
            check(sum(val for _, val in orb_values(viewer, start)) == 7, 'reward amount', row)


def persist(admin, player, rows, has_pen):
    if not has_pen:
        pen(admin)
    else:
        command(admin, '/summon cow 2.5 152 0.5', 'Summoned new')
    timed = throw(admin, player, 'mobspeed', SPLASH, 'STRONG_SWIFTNESS')
    check(1700 < int(timed['mspeed']) <= 1800, 'strong mob speed', timed)
    rows['mob_speed'] = expect(timed, speed=0, mamp=1, amp=1)
    rows['cloud_saved'] = throw(admin, player, 'persist', LINGER, 'STRENGTH')
    expect(rows['cloud_saved'], wait=800, strength=0)
    cloud = '@e[type=area_effect_cloud,limit=1]'
    command(admin, '/execute if entity ' + cloud, 'Test passed, count: 1')
    command(admin, '/data get entity ' + cloud + ' WaitTime 1', 'factor of 1.00 is 800')
    command(admin, '/data get entity ' + cloud + ' potion_duration_scale 100', 'factor of 100.00 is 25')
    command(admin, '/execute if data entity ' + cloud + ' Owner', 'Test passed')
    command(admin, '/data get entity ' + cloud + ' potion_contents.potion', 'minecraft:strength')
    command(admin, '/effect give ' + cloud + ' speed', 'No living entity was found')


def reload(out, args, rows):
    header = (out / 'world/mobs.dat').read_bytes()[:8]
    check(header == b'MCMOB12\n', 'no extended effect record', header)
    with server(out, args, 'reload', WATCH) as (admin, join):
        player = scene(admin, join, True)
        saved = rows['cloud_saved']
        row = await_state(admin, lambda r: int(r['mspeed']) > 0)
        expect(row, tag='STRENGTH', wait=800, clouds=1, strength=0, uuid=saved['uuid'], mamp=1)
        check(int(row['age']) > int(saved['age']), 'age', saved, row)
        check(0 < int(row['mspeed']) < int(saved['mspeed']), 'mob effect lost', saved, row)
        rows['cloud_loaded'] = row
        command(admin, '/data get entity ' + row['uuid'] + ' potion_contents.potion', 'minecraft:strength')
        paper(admin, 'release')
        rows['cloud_applied'] = expect(await_state(admin, lambda r: int(r['strength']) > 0),
                                        cause='AREA_EFFECT_CLOUD', duration=900)
        rows['bottle_saved'] = throw(admin, player, 'freeze', SPLASH, 'SWIFTNESS')
        command(admin, '/data get entity @n[type=splash_potion] Item.id', 'minecraft:splash_potion')
        command(admin, '/execute unless entity @e[type=lingering_potion]', 'Test passed')
    with server(out, args, 'flying', WATCH) as (admin, join):
        player = scene(admin, join, True)
        saved = rows['bottle_saved']
        row = paper(admin, tag='SWIFTNESS', uuid=saved['uuid'], flying=1, clouds=0)
        check(int(row['age']) > int(saved['age']), 'flying timer reset', row, saved)
        rows['bottle_loaded'] = row
        command(admin, '/data get entity ' + row['uuid'] + ' Item.id', 'minecraft:splash_potion')
        paper(admin, 'release')
        rows['bottle_landed'] = expect(await_state(admin, lambda r: int(r['speed']) > 0),
                                       hits=1, splash=1, flying=0, cause='POTION_SPLASH')


def brew(admin, player, rows):
    # The operator supplies only raw materials. An unprivileged player uses
    # normal placement, water collection, brewing, slot switches and item use.
    from brewing_menu_probe import Menu, WATER, AWKWARD

    class Stand(Menu):
        def __init__(self):
            self.bot = player
            self.off = len(player.packets)
            self.window = self.state = None
            self.slots, self.data = [], {}
            player.use_item_on(0, 152, 0, 1, next(SEQ))
            self.wait('placed stand opens', lambda s: self.state is not None and set(self.data) == {0, 1})

    def select(index):
        player.send(0x34, struct.pack('>h', index))

    command(admin, '/setblock 2 151 0 water', 'Changed the block')
    tp(admin, player, (2.5, 152., .5), WATCH)
    paper(admin, 'materials', first='GLASS_BOTTLE')
    select(8)
    start = len(player.packets)
    player.use_item_on(0, 151, 0, 1, next(SEQ))
    check(wait_until(lambda: decode_block_updates(player.packets, start).get((0, 152, 0), 0) != 0, 4),
          'place brewing stand', paper(admin))
    command(admin, '/execute if block 0 152 0 brewing_stand', 'Test passed')
    select(0)
    for _ in range(3):
        mark = use(player)
        check(player.wait_packet(lambda p: p[0] == 0x12, 4, mark), 'collect water', paper(admin))
    command(admin, '/execute if block 2 151 0 water[level=0]', 'Test passed')
    tp(admin, player, (2.5, 152., 1.5), WATCH)
    menu = Stand()
    check(menu.slots[32:35] == [WATER] * 3 and menu.slots[40] is None, 'bottles and stand', menu.slots)
    for i in range(3):
        menu.click(32 + i, 'move water to stand', lambda s: s[i] == WATER and s[32 + i] is None, mode=1)
    # Consuming the powder advances the menu state on a later tick. Wait for
    # both its slot update and its fuel property before the next transaction.
    menu.click(36, 'charge fuel', lambda s: not s[36] and not s[4] and menu.data[1] == 20, mode=1)

    def ingredient(slot, results, fuel, remainder=None):
        menu.click(slot, f'ingredient {slot}', lambda s: not s[slot] and s[3], mode=1)
        menu.wait('progress', lambda s: menu.data[0] > 0)
        menu.wait('brew ' + str(results[0]), lambda s: s[:3] == results and s[3] == remainder and
                  menu.data == {0: 0, 1: fuel}, timeout=35)

    def withdraw(bottle, item):
        menu.click(bottle, 'withdraw', lambda s: s[-1] == item and not s[bottle])
        menu.click(32 + bottle, 'store', lambda s: s[32 + bottle] == item and not s[-1])

    drink, splash, linger = [(fp.item_id(kind), 1, IDS['SWIFTNESS']) for kind in (DRINK, SPLASH, LINGER)]
    ingredient(35, [AWKWARD] * 3, 19)
    ingredient(37, [drink] * 3, 18)
    withdraw(0, drink)
    ingredient(38, [None, splash, splash], 17)
    withdraw(1, splash)
    ingredient(39, [None, None, linger], 16, (fp.item_id('GLASS_BOTTLE'), 1, None))
    withdraw(2, linger)
    check(menu.slots[32:35] == [drink, splash, linger] and not any(menu.slots[35:]),
          'duplicate or lost potion', menu.slots)
    menu.close()
    for i, kind, action, trigger, expected in ((2, LINGER, 'cloud', 'applies', 900),
                                                (1, SPLASH, 'splash', 'splash', 3600),
                                                (0, DRINK, 'drink', 'drink', 3600)):
        select(i)
        check(wait_until(lambda: paper(admin)['first'] == kind, 3), 'select potion', i, paper(admin))
        paper(admin, 'mode ' + action)
        mark = use(player)
        row = await_state(admin, lambda r: int(r[trigger]) > 0 and int(r['duration']) == expected)
        rows['brewed_' + action] = expect(row, effect='speed', first='GLASS_BOTTLE' if i == 0 else 'AIR')
        if i > 0:
            check(arrow_spawns(player, mark, 106 if i == 2 else 105), 'brewed projectile', i, row)
    check(3500 < int(row['speed']) <= 3600, 'brewed effect missing', row)


def run(args):
    out = stage(args, 'potions', WATCH)
    compile_plugin(out, Path(__file__).with_name('potion-plugin'), 'PotionProbe')
    rows = {}
    if 'brew' in args.suites:
        brew_out = out if args.suites == ['brew'] else stage(args, 'brewing', WATCH)
        if brew_out != out:
            compile_plugin(brew_out, Path(__file__).with_name('potion-plugin'), 'PotionProbe')
        with server(brew_out, args, 'brew', WATCH) as (admin, join):
            brew(admin, scene(admin, join), rows)
    if set(args.suites) - {'brew'}:
        regular(out, args, rows)
    (out / 'result.json').write_text(json.dumps(rows, indent=2) + chr(10), encoding='utf8')
    print('PASS', len(rows), 'potion checks', out / 'result.json', flush=True)


def regular(out, args, rows):
    with server(out, args, 'potions', WATCH) as (admin, join):
        player = scene(admin, join)
        if 'launch' in args.suites:
            launch_cases(admin, player, rows)
        if 'plugin' in args.suites:
            plugin_api(admin, player, rows)
        if 'peers' in args.suites:
            peers(admin, player, join, rows)
        if 'dimensions' in args.suites:
            dimensions(admin, player, join, rows)
        if 'drink' in args.suites:
            drinks(admin, player, rows)
        if 'cloud' in args.suites:
            clouds(admin, player, rows)
        if 'water' in args.suites:
            water(admin, player, rows)
        if 'instant' in args.suites:
            instant(admin, player, rows)
        if 'mobs' in args.suites:
            mobs(admin, player, rows)
        if 'restart' in args.suites:
            persist(admin, player, rows, 'mobs' in args.suites)
    if 'restart' in args.suites:
        reload(out, args, rows)


if __name__ == '__main__':
    parser = arguments(__doc__)
    suites = ('launch', 'plugin', 'peers', 'dimensions', 'drink', 'cloud', 'water', 'instant', 'mobs', 'restart', 'brew')
    parser.add_argument('--suites', choices=suites, nargs='+', default=suites)
    run(parser.parse_args())
