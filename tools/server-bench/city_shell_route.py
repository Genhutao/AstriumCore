#!/usr/bin/env python3
"""Non-OP shell collection after a verified first-kill city expedition.

Import an untouched tower checkpoint and its egg source, never the return copy.
The actor earns random loot, climbs more floors when needed, then walks home
on the old bridge and crafts a box. A run without two drops fails as such.
"""
from collections import Counter
import json
import math
from pathlib import Path
import struct
import tempfile
import time
from types import SimpleNamespace
import zlib

import functional_probe as fp
from end_city_route_probe import CITY, RIM, expected, step, tower
from mob_probe import parse_add_entity
from survival_hunt import Encounter
from survival_route_probe import (AIR, EMPTY, OVEN, PLAYER, TABLE, Route, arguments, check,
                                  item, profile, result, terrain, world)
from survival_stronghold import Checkpoint, hashes, record_hash, runtime_hashes, saved_inventory
from survival_wing import Guard


def items(data):
    inventory = Counter()
    for row in data['Inventory']:
        inventory[row['id'].removeprefix('minecraft:').upper()] += row['count']
    return inventory


def wear(data, key):
    return sum(stack.get('components', {}).get('minecraft:damage', 0)
               for stack in data['Inventory'] if stack['id'] == 'minecraft:' + key)


def check_city(egg, src, original, report):
    path = [tuple(p) for p in report['trail']]
    check(egg.stage == 'egg' and egg.player['XpTotal'] == egg.data['xp_before_dragon'] + 12000,
          'missing first-kill reward')
    check(report['source'] == record_hash(egg.data) and report['save'] == record_hash(hashes(src / 'world')),
          'source checkpoint or city save changed')
    check(report['stage'] == 'city' and path[0] == RIM and path[-1] == CITY and
          all(abs(x-a)+abs(z-c) == 1 and abs(y-b) <= 1 for (x,y,z), (a,b,c) in zip(path,path[1:])),
          'incorrect route to tower')
    inventory = items(original)
    required = Counter(egg.data['items'])
    required.update(COBBLESTONE=-report['spent'], PURPUR_BLOCK=2)
    check(report['spent'] > 0 and required == inventory == report['inventory'] and
          inventory['DRAGON_EGG'] == 1 and not any(inventory[k] for k in ('SHULKER_SHELL', 'SHULKER_BOX', 'CHEST')),
          'unearned goods in the checkpoint', inventory)
    check(inventory['OAK_PLANKS'] >= 8 and inventory['SHIELD'] and inventory['STONE_SWORD'],
          'the original party needs eight spare planks, a sword and a shield')
    check(original['Dimension'] == 'minecraft:the_end' and tuple(original['Pos']) == (104.5,69.,104.5)
          and original['Health'] > 0 and original['playerGameType'] == 0, 'dead or misplaced character')
    return path


class CityCombat(Encounter):
    def scan(self):
        for pid, raw, _ in self.bot.packets[self.offset:]:
            if pid == 1:
                row = parse_add_entity(raw)
                if row['type'] in (112, 113):
                    self.actors[row['id']] = row
        super().scan()


class DoorGuard(Guard):
    def face(self, x, z):
        # Both residents on this floor stand one block to the left and
        # right of its centre line. Keep them both in the shield's arc.
        self.yaw = 180. if self.r.pos[1] == 75 else 0.
        self.r.bot.send(0x1f, struct.pack('>ffB', self.yaw, 0., 1))


def clear_room(r, floor, ledger):
    fight = CityCombat(r)
    r.pocket.refresh()
    r.sword_hits = r.pocket.slots[r.pocket.slot('STONE_SWORD')][2].get(3, 0)
    check(r.sword_hits <= 110, 'not enough sword durability')
    guard = DoorGuard(r, fight, 112)
    guard.raise_shield()
    end = time.monotonic() + 5
    while True:
        fight.scan()
        residents = sorted(uid for uid, row in fight.actors.items() if row['type'] == 112
                           and row['y'] == floor and 102 < row['x'] < 106 and 102 < row['z'] < 106)
        if len(residents) == 2:
            break
        check(time.monotonic() < end, 'expected two live residents', floor, residents)
        time.sleep(.025)
    # The first volley is the dangerous one. Both residents have a clear shot
    # as the player enters. Hold the shield until their first seekers pass.
    opening = time.monotonic() + 1.5
    for uid in residents:
        row = fight.actors[uid]
        check(math.dist(r.pos, (row['x'], row['y'], row['z'])) <= 2.5, 'melee distance', row, r.pos)
        start = r.sword_hits
        while True:
            r.check_alive()
            check(time.monotonic() < fight.deadline and r.sword_hits < start + 10, 'resident survived', row)
            fight.scan()
            incoming = any(m['type'] == 113 and
                           math.dist(r.pos, (m['x'], m['y'], m['z'])) < 4.
                           for m in fight.actors.values())
            if incoming or time.monotonic() < opening:
                guard.raise_shield()
                time.sleep(.035)
                continue
            cooldown = max(fight.last_hit + .67, row.get('hurt_until', 0.)) - time.monotonic()
            if cooldown > .01:
                time.sleep(min(.04, cooldown))
                continue
            killed = fight.swing(uid, .75, jump_guard=guard, allow_jump=False)
            guard.raise_shield()
            if killed:
                break
        ledger['kills'].append(dict(floor=floor, wire=uid, blows=r.sword_hits-start))
        result(f'killed shulker {uid} on floor {floor} with {r.sword_hits-start} stone-sword hits')
    guard.remove()
    # Collect the actual stacks and experience where the two residents stood.
    z = 103 if floor == 75 else 105
    for x, target_z in ((104,z), (103,z), (104,z), (105,z), (104,z), (104,104)):
        step(r, (x, floor, target_z))
    time.sleep(.35)
    r.pocket.refresh()
    shells = r.pocket.total('SHULKER_SHELL')
    check(shells <= len(ledger['kills']), 'too many shells for unenchanted sword', shells)
    ledger['shells'] = shells
    result(f'collected {shells} shell(s) from {len(ledger["kills"])} shulkers')


def ascend(r, floor, ledger):
    # Wrap a six-step staircase around the outside of the north face. Two
    # blocks per step buy an intact floor for the descent with no extra mining.
    x, z = 104, 101
    y = floor - 6
    route = [(x,y,104), (x,y,103), (x,y,102), (x,y,z)]
    for cell in route[1:]:
        step(r, cell)
    r.select('COBBLESTONE')
    # Cross the old approach at step five, above the walker's head.
    for dx,dz in ((-1,0), (-1,0), (0,-1), (1,0), (1,0), (0,1)):
        r.extend_edge(dx, dz, 'cobblestone')
        x, y, z = x+dx, y+1, z+dz
        r.place((x, y-1, z), 'cobblestone')
        ledger['spent'] += 2
        route.append((x,y,z))
        step(r, route[-1])
    r.select('STONE_PICKAXE')
    check(r.pocket.slots[36+r.hot][2].get(3, 0) <= 128, 'insufficient durability')
    for h in (y+1,y):
        r.dig((104,h,102), 'purpur_block', 15, 2)
        ledger['mined'] += 1
    for c in (102,103,104):
        route.append((x,y,c))
        step(r, route[-1])
    r.wait_for('PURPUR_BLOCK', 2+ledger['mined'])
    return route


def hunt(r, ledger, floors):
    route = [CITY]
    tower(r)
    for floor in (69, 75, 81)[:floors]:
        if floor != 69:
            route.extend(ascend(r, floor, ledger)[1:])
        clear_room(r, floor, ledger)
        if ledger['shells'] >= 2:
            break
    # Wait in the sheltered room until the last levitation timer can expire.
    # Never step straight off the tower during an effect.
    if any(pid == 0x19 for pid, _, _ in r.bot.packets):
        time.sleep(10.1)
    for cell in reversed(route[:-1]):
        step(r, cell)
    r.check_session(0)
    ledger['climb'] = route


def combat_result(initial, data, stats):
    target = items(initial)
    target.update(COBBLESTONE=-stats['spent'], PURPUR_BLOCK=stats['mined'],
                  SHULKER_SHELL=stats['shells'])
    check(items(data) == target, 'unexplained combat inventory change', target, items(data))
    check(wear(data, 'stone_sword') - wear(initial, 'stone_sword') == sum(k['blows'] for k in stats['kills'])
          and wear(data, 'stone_pickaxe') - wear(initial, 'stone_pickaxe') == stats['mined'], 'tool charges')
    check(data['XpTotal'] == initial['XpTotal'] + 5*len(stats['kills'])
          and data['Health'] > 0 and data['playerGameType'] == 0 and data['Pos'] == initial['Pos']
          and data['Dimension'] == 'minecraft:the_end', 'incomplete reward or invalid save', data['XpTotal'])


def forge(r, egg, trail, before):
    for cell in reversed(trail[:-1]):
        # Look away from the natural endermen below the high bridge.
        r.bot.send(0x1f, struct.pack('>ffB', 0., -72., 1))
        r.step(*cell)
    check(r.pos == (1.5,65.,-2.5) and r.block((0,68,0)) in AIR, 'original exit podium')
    r.end_xp = before['XpLevel'], before['XpTotal']
    mark = len(r.bot.packets)
    r.step(1,64,-2)
    r.cross(mark, 0, end_exit=True)
    check(r.block(OVEN) == 'furnace' and r.block(TABLE) == 'crafting_table', 'lost original base')
    furnace = r.open(OVEN)
    check(furnace.slots[:3] == [EMPTY]*3 and furnace.cursor == EMPTY, 'furnace changed')
    furnace.close()
    if 'cache' in egg.data:
        from survival_cache import reopen
        reopen(r, egg.data['cache'])
    bench = r.open(TABLE)
    bench.craft('CHEST', 1, OAK_PLANKS=[1,2,3,4,6,7,8,9])
    bench.craft('SHULKER_BOX', 1, SHULKER_SHELL=[2,8], CHEST=[5])
    bench.close()
    r.wait_for('SHULKER_BOX', 1)
    r.check_session(1)
    result('walked home, reopened the original furnace and crafted one box from a chest and two earned shells')


def route(args):
    from survival_route_compat import Adapter, Client

    class ShellClient(Client):
        def prepare_stage(self, stage, resume, *, combat=False):
            # A legacy egg save may predate raw recording. Its save hash and
            # entire inventory have been checked separately before launch.
            if stage == 'city' and resume == src and 'wire' not in city:
                super().prepare_stage(stage, None, combat=combat)
                self.source_stage = 'city'
            else:
                super().prepare_stage(stage, resume, combat=combat)

    class ShellAdapter(Adapter):
        def create(self, port, out):
            return ShellClient(self, port, out)

    args.blaze = args.pearls = False
    args.compatibility = ShellAdapter(args.tables, 774) if args.tables else None
    args.attempt = SimpleNamespace(leg={'stage': 'city'})
    recorded = 'wire' in json.loads((args.resume / 'results.json').read_text(encoding='utf8'))
    check(not recorded or args.tables, 'matched wire tables required for a recorded egg')
    egg = Checkpoint(args.resume, args.compatibility if recorded else None)
    src = args.city.resolve(strict=True)
    first = profile(src, PLAYER)
    city = json.loads((src / 'results.json').read_text(encoding='utf8'))
    trail = check_city(egg, src, first, city)
    runtime = runtime_hashes(args)
    check(city['runtime'] == runtime or args.upgrade, 'use --upgrade for a new runtime on an old copy')
    registry = terrain.Bridge(args.host.resolve().with_name('mcchajian_bridge.dll'))
    args.out.mkdir(parents=True, exist_ok=True)
    root = Path(tempfile.mkdtemp(prefix='city-shell-route-', dir=args.out.resolve()))
    print('Shell expedition', root, flush=True)
    combat, home = root / 'tower', root / 'home'

    def restore(r):
        check(r.pos == (104.5,69.,104.5), 'wrong tower rejoin')
        r.dimension, r.spent = 2, city['spent']
        expected(r, egg, first)

    stats = dict(kills=[], spent=0, mined=0, shells=0)
    with world(args, combat, src) as bot:
        r = Route(bot, registry, resume=SimpleNamespace(restore=restore))
        hunt(r, stats, args.floors)
    state = profile(combat, PLAYER)
    saved_inventory(r, state)
    combat_result(first, state, stats)
    save = hashes(combat / 'world')
    raw = (combat / 'world/DIM1/mobs.dat').read_bytes()
    check((raw.startswith(b'MCMOB17\n') or (raw.startswith(b'MCMOB18\n') and raw[-7] == 1)) and
          int.from_bytes(raw[-6:-4], 'little') == 0x3ff and
          zlib.crc32(raw[:-4]) == int.from_bytes(raw[-4:], 'little'), 'untracked residents')
    evidence = dict(stage='tower', source=record_hash(city), runtime=runtime,
                    upgraded=city['runtime'] != runtime, save=record_hash(save), stats=stats,
                    xp=state['XpTotal'], hp=state['Health'], items=items(state))
    if args.compatibility:
        evidence['wire'] = bot.evidence()
    (combat / 'results.json').write_text(json.dumps(evidence, indent=2), encoding='utf8')
    check(stats['shells'] >= 2, 'insufficient natural drops, tower checkpoint preserved', stats)

    def restore_hunt(r):
        r.dimension = 2
        check(tuple(state['Pos']) == r.pos, 'moved across restart')
        saved_inventory(r, state)

    args.attempt.leg['stage'] = 'home'
    with world(args, home, combat) as bot:
        r = Route(bot, registry, resume=SimpleNamespace(restore=restore_hunt))
        tower(r)
        forge(r, egg, trail, state)
    final = profile(home, PLAYER)
    saved_inventory(r, final)
    wanted = items(state)
    wanted.update(OAK_PLANKS=-8, SHULKER_SHELL=-2, SHULKER_BOX=1)
    check(items(final) == wanted and final['playerGameType'] == 0 and final['Health'] > 0 and
          final['XpTotal'] == state['XpTotal'] and final['Dimension'] == 'minecraft:overworld'
          and tuple(final['Pos']) == r.pos, 'unexpected final state', wanted, items(final))
    check(hashes(combat / 'world') == save and hashes(egg.root / 'world') == egg.before and
          record_hash(hashes(src / 'world')) == city['save'] and runtime_hashes(args) == runtime,
          'source world, intermediate save or runtime changed')
    summary = dict(stage='home', source=record_hash(evidence), xp=final['XpTotal'], hp=final['Health'],
                   items=items(final), save=record_hash(hashes(home / 'world')))
    if args.compatibility:
        summary['wire'] = bot.evidence()
    (home / 'results.json').write_text(json.dumps(summary, indent=2), encoding='utf8')
    result(f'one dragon egg, one box and all {final["XpTotal"]} XP verified on disk')


class Proof:
    """Check parsed combat and workshop actions independently of the log."""
    def __init__(self, profile):
        self.profile = profile
        self.mobs, self.drops, self.shells = {}, {}, {}
        self.awards, self.collected = {}, set()
        self.hero = None
        self.attacks, self.deaths = Counter(), []
        self.taken, self.chest, self.box = 0, False, False

    def sent(self, pid, body):
        if pid == self.profile.sb['INTERACT']:
            wire, off = fp.read_vi(body)
            action, off = fp.read_vi(body, off)
            check(wire in self.mobs and wire not in self.deaths and action == 1 and body[off:] == b'\0',
                  'invalid sword swing', wire)
            self.attacks[wire] += 1

    def received(self, pid, body):
        if pid == self.profile.cb['LOGIN']:
            self.hero, = struct.unpack_from('>i', body)
        elif pid == 1:
            row = parse_add_entity(body)
            if row['type'] == 112:
                self.mobs[row['id']] = row['x'], row['y'], row['z']
            elif row['type'] == 71:
                point = row['x'], row['y'], row['z']
                # Attribute the spawn itself, never an item left on the floor
                # before combat. The two residents stand two blocks apart.
                self.drops[row['id']] = [wire for wire in self.deaths
                                         if math.dist(point, self.mobs[wire]) < .8]
        elif pid == 0x22 and body[4] == 3:
            wire, = struct.unpack_from('>i', body)
            if wire in self.mobs:
                check(self.attacks[wire] and wire not in self.deaths, 'unearned resident death')
                self.deaths.append(wire)
        elif pid == 0x61:
            wire, off = fp.read_vi(body)
            if wire in self.drops and body[off:off+2] == b'\x08\x07':
                count, off = fp.read_vi(body, off+2)
                material, off = fp.read_vi(body, off)
                if material == item('SHULKER_SHELL'):
                    check(self.deaths and count == 1 and body[off:] == b'\0\0\xff',
                          'unexpected shell components or supply')
                    sources = self.drops[wire]
                    check(len(sources) == 1 and wire not in self.collected,
                          'unattributed shell spawn', wire, sources)
                    previous = self.awards.setdefault(sources[0], wire)
                    check(previous == wire, 'second shell from one resident', sources[0])
                    self.shells[wire] = count
        elif pid == 0x7a:
            wire, off = fp.read_vi(body)
            check(wire not in self.collected, 'duplicated shell pickup', wire)
            if wire in self.shells:
                recipient, off = fp.read_vi(body, off)
                count, off = fp.read_vi(body, off)
                check(off == len(body) and recipient == self.hero and count == self.shells[wire],
                      'unmatched shell pickup')
                del self.shells[wire]
                self.collected.add(wire)
                self.taken += count
        elif pid == 0x12:
            from grindstone_probe import content
            window, _, slots, _ = content(body)
            if not window or len(slots) != 46:
                return
            chest, plank, shell = ((1, item(k), {}) for k in ('CHEST', 'OAK_PLANKS', 'SHULKER_SHELL'))
            if slots[0] == chest:
                check(slots[1:10] == [plank]*4 + [EMPTY] + [plank]*4, 'chest preview')
                self.chest = True
            if slots[0] == (1, item('SHULKER_BOX'), {}):
                check(self.chest and slots[1:10] == [EMPTY, shell, EMPTY, EMPTY, chest, EMPTY, EMPTY, shell, EMPTY],
                      'box preview')
                self.box = True

    def verify(self, stats):
        expected_kills = [row['wire'] for row in stats['kills']]
        check(self.deaths == expected_kills and len(self.awards) == self.taken == stats['shells'] and
              set(self.awards.values()) == self.collected and not self.shells,
              'death and shell evidence', self.deaths, self.taken)
        for row in stats['kills']:
            wire, floor = row['wire'], row['floor']
            x, y, z = self.mobs[wire]
            check(floor in (69, 75, 81) and y == floor and x in (103.5, 105.5) and
                  z == (103.5 if floor == 75 else 105.5) and
                  self.attacks[wire] >= row['blows'] >= 6, 'invalid shulker origin or blow count', row)


def replay(args):
    from survival_route_compat import Adapter, check_trace, replay_wire
    src = args.city.resolve(strict=True)
    root = args.readback.resolve(strict=True)
    adapter = Adapter(args.tables, 774)
    recorded = 'wire' in json.loads((args.resume / 'results.json').read_text(encoding='utf8'))
    egg = Checkpoint(args.resume, adapter if recorded else None)
    before = profile(src, PLAYER)
    city = json.loads((src / 'results.json').read_text(encoding='utf8'))
    check_city(egg, src, before, city)
    args.out.mkdir(parents=True, exist_ok=True)
    audit = Path(tempfile.mkdtemp(prefix='shell-readback-', dir=args.out.resolve()))
    print('Shell audit', audit, flush=True)
    source = city
    proofs = []
    for name in ('tower', 'home'):
        folder = root / name
        report = json.loads((folder / 'results.json').read_text(encoding='utf8'))
        data = profile(folder, PLAYER)
        check(report['stage'] == name and report['source'] == record_hash(source) and
              report['save'] == record_hash(hashes(folder / 'world')) and report['items'] == items(data)
              and report['xp'] == data['XpTotal'] and report['hp'] == data['Health'] > 0 and
              data['playerGameType'] == 0, 'record or save changed', name)
        wire = report['wire']
        check((wire['protocol'], wire['stage'], wire['source_stage']) ==
              (774, 'city' if name == 'tower' else 'home', 'city'), 'bad wire resume', name)
        checked = replay_wire(folder, wire, args.references, args.java, audit / name, tables=args.tables)
        observer = Proof(adapter.profile)
        check_trace(folder, wire, profile=adapter.profile, observer=observer,
                    expected_frames=checked['official']['frames'])
        if name == 'tower':
            check(report['upgraded'] == (report['runtime'] != source['runtime']), 'omitted upgrade')
            combat_result(before, data, report['stats'])
            observer.verify(report['stats'])
        else:
            expected_items = Counter(source['items'])
            expected_items.update(OAK_PLANKS=-8, SHULKER_SHELL=-2, SHULKER_BOX=1)
            check(observer.box and data['Dimension'] == 'minecraft:overworld' and
                  expected_items == items(data) and source['xp'] == data['XpTotal'], 'box or home transfer')
        source = report
        proofs.append(checked)
    (audit / 'verified.json').write_text(json.dumps(proofs, indent=2), encoding='utf8')
    result(f'confirmed entity IDs, pickups, recipes and {sum(p["official"]["frames"] for p in proofs)} frames')


def main():
    parser = arguments(__doc__)
    parser.add_argument('--resume', type=Path, required=True, help='Original first-kill egg stage')
    parser.add_argument('--city', type=Path, required=True, help='Untouched end_city_route_probe.py city/ stage')
    parser.add_argument('--upgrade', action='store_true', help='Allow a new host on the copied save')
    parser.add_argument('--floors', choices=(1,2,3), type=int, default=3, help='Maximum tower floors to visit')
    parser.add_argument('--metrics', action='store_true')
    parser.add_argument('--tables', type=Path, help='Record protocol 774 play frames')
    parser.add_argument('--readback', type=Path, help='Recorded shell expedition root')
    parser.add_argument('--java', type=Path)
    parser.add_argument('--references', type=Path)
    args = parser.parse_args()
    if args.readback:
        if not (args.tables and args.references and args.java) or args.metrics or args.upgrade:
            parser.error('supply --resume, --city, --tables, --references and --java to verify a recorded run')
        replay(args)
    else:
        if args.java or args.references:
            parser.error('--java and --references require --readback')
        route(args)


if __name__ == '__main__':
    main()
