#!/usr/bin/env python3
"""Take an elytra from a generated ship with the non-OP first-kill character."""
import json
import math
from pathlib import Path
import struct
import tempfile
import time
from types import SimpleNamespace
import zlib

import functional_probe as fp
from arrow_checks import arrow_spawns, removed
from city_shell_route import CityCombat, Proof, check_city, combat_result, forge, items, wear
from end_city_route_probe import CITY, tower
from survival_route_probe import AIR, PLAYER, Route, arguments, check, item, profile, result, terrain, world
from survival_spike import jump_place
from survival_wing import Guard
from survival_stronghold import Checkpoint, drop_to, hashes, health, record_hash, runtime_hashes, saved_inventory


def report(root):
    return json.loads((root / 'results.json').read_text(encoding='utf8'))


def inspect_source(args):
    from survival_route_compat import Adapter, check_trace
    args.blaze = args.pearls = False
    args.compatibility = Adapter(args.tables, 774)
    args.attempt = SimpleNamespace(leg={'stage': 'city'})
    egg = Checkpoint(args.resume, args.compatibility if 'wire' in report(args.resume) else None)
    city, original = report(args.city), profile(args.city, PLAYER)
    trail = check_city(egg, args.city, original, city)
    start, save = report(args.tower), profile(args.tower, PLAYER)
    check(start['stage'] == 'tower' and start['source'] == record_hash(city)
          and start['save'] == record_hash(hashes(args.tower / 'world'))
          and start['items'] == items(save) and start['xp'] == save['XpTotal'] and start['hp'] == save['Health'],
          'unexpected tower checkpoint')
    combat_result(original, save, start['stats'])
    check(start['items'].get('SHULKER_SHELL', 0) >= 2 and start['items']['COBBLESTONE'] >= 38 and
          not any(k in start['items'] for k in ('ELYTRA','ITEM_FRAME','SHULKER_BOX')), 'need a cleared tower')
    witness = Proof(args.compatibility.profile)
    check_trace(args.tower, start['wire'], profile=args.compatibility.profile, observer=witness)
    witness.verify(start['stats'])
    return egg, trail, start, save


def step(r, dest):
    r.bot.send(0x1f, struct.pack('>ffB', 0., -72., 1))
    r.step(*dest)


def approach(south):
    return ([(1,0)]*3 + [(0,1)]*(south-101) + [(1,0)]*12 + [(0,-1)]*(south-111))


def to_roof(r, guard):
    path = [CITY]
    for z in (103,102,101):
        path.append((104,69,z))
        step(r, path[-1])
    total = r.pocket.total('COBBLESTONE')
    # Approach from outside the west rail and away from the sail. The last
    # two steps are along the actual roof, one block below the new bridge.
    # The cabin wall screens this longer approach from the guards on deck.
    turns = approach(113)
    for i, (dx,dz) in enumerate(turns, 1):
        guard.block_nearby()
        x,y,z = path[-1]
        if r.pocket.slots[36+r.hot][1] != item('COBBLESTONE'):
            r.select('COBBLESTONE')
        check(r.block((x+dx,y-1,z+dz)) in AIR, 'bridge already built or obstructed', r.pos)
        r.extend_edge(dx,dz,'cobblestone')
        path.append((x+dx, y, z+dz))
        step(r, path[-1])
        if i % 7 == 0:
            result(f'{i} bridge blocks placed at {r.pos}, health {health(r)[0]}')
    r.wait_for('COBBLESTONE', total-len(turns))
    path.append((119,68,110))
    step(r, path[-1])
    guard.block_nearby()
    # Screen the opening from the deck before breaking the roof.
    for x in (119,118,120):
        for y in (68,69):
            r.place((x,y,108), 'cobblestone')
    path.append((119,68,109))
    step(r, path[-1])
    check(r.pos == (119.5,68.,109.5), 'wrong cabin', r.pos)
    return path


def strike(r, wire):
    x, y, z = r.pos
    dx, dy, dz = 120.5-x, 66.5-(y+1.62), 109.96875-z
    check(dx*dx+dy*dy+dz*dz < 9, 'out of melee range', r.pos)
    yaw = math.degrees(math.atan2(-dx, dz))
    pitch = -math.degrees(math.atan2(dy, math.hypot(dx,dz)))
    r.bot.send(0x1f, struct.pack('>ffB', yaw,pitch,1))
    r.bot.send(0x19, fp.vi(wire)+b'\1\0')


class RoofGuard(Guard):
    def block_nearby(self):
        until = time.monotonic()+7
        while True:
            self.r.check_alive()
            self.encounter.scan()
            if not any(m['type'] == 113 and math.dist(self.r.pos,(m['x'],m['y'],m['z'])) <= 8.
                       for m in self.encounter.actors.values()):
                break
            self.raise_shield()
            check(time.monotonic() < until, 'trapped on bridge by seeker fire')
            time.sleep(.04)
        self.release()

    def face(self,x,z):
        self.encounter.scan()
        inbound = [m for m in self.encounter.actors.values() if m['type'] == 113]
        nearest = min(inbound, key=lambda m: math.hypot(m['x']-x,m['z']-z),
                      default={'x':123.5,'z':106.5})
        self.yaw = math.degrees(math.atan2(x-nearest['x'], nearest['z']-z))
        self.r.bot.send(0x1f, struct.pack('>ffB',self.yaw,-60.,1))


def raid(r):
    tower(r)
    r.sword_hits = r.pocket.slots[r.pocket.slot('STONE_SWORD')][2].get(3,0)
    guard = RoofGuard(r, CityCombat(r), 112)
    path = to_roof(r, guard)
    guard.raise_shield()
    until = time.monotonic()+3.5
    while time.monotonic() < until:
        guard.raise_shield()
        r.check_alive()
        time.sleep(.06)
    guard.block_nearby()
    guard.remove()
    r.select('STONE_PICKAXE')
    # Start the mining timer only after the server has acknowledged START.
    pos = (119,67,109)
    check(r.block(pos) == 'end_stone_bricks', 'missing cabin roof')
    r.aim(pos,1)
    mark, seq = len(r.bot.packets), r.next_seq()
    r.bot.player_action(0, *pos, 1, seq)
    check(r.bot.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq, 4, mark), 'dig start')
    time.sleep(1.25)
    r.bot.player_action(2, *pos, 1, r.next_seq())
    r.update(mark,pos,AIR)
    drop_to(r, 65)
    r.wait_for('END_STONE_BRICKS', 1)
    frames = arrow_spawns(r.bot, 0, 73)
    check(len(frames) == 1 and frames[0][2] == (120.,66.,109.) and frames[0][-1] == 2,
          'missing frame', frames)
    wire = frames[0][0]
    r.select()
    mark = len(r.bot.packets)
    strike(r, wire)
    time.sleep(.25)
    step(r, (120,65,109))
    r.wait_for('ELYTRA', 1)
    check(not removed(r.bot,mark,wire), 'frame vanished before second hit')
    strike(r, wire)
    r.wait_for('ITEM_FRAME', 1)
    check(removed(r.bot,mark,wire), 'frame not removed')
    result(f'collected one pair of wings and one item frame, health {health(r)[0]}')
    step(r, (119,65,109))
    for _ in range(3):
        jump_place(r, 'cobblestone')
    guard = RoofGuard(r, CityCombat(r), 112)
    for cell in reversed(path[:-1]):
        guard.block_nearby()
        step(r, cell)
    guard.remove()
    check(r.pos == (104.5,69.,104.5), 'failed to return to tower')
    r.check_session(0)
    return path


def raid_result(before, data):
    target = items(before)
    target.update(COBBLESTONE=-38, END_STONE_BRICKS=1, ELYTRA=1, ITEM_FRAME=1)
    check(items(data) == target and wear(data,'stone_pickaxe') == wear(before,'stone_pickaxe')+1,
          'unexpected change in ship supplies', target, items(data))
    check(data['Dimension'] == 'minecraft:the_end' and data['Pos'] == before['Pos'] and
          data['XpTotal'] == before['XpTotal'] and data['playerGameType'] == 0 and data['Health'] > 0,
          'unexpected ship position or reward')


def check_frame(folder):
    raw = (folder / 'world/DIM1/mobs.dat').read_bytes()
    check(raw.startswith(b'MCMOB18\n') and raw[-7] == 3 and int.from_bytes(raw[-6:-4],'little') == 0x3ff
          and zlib.crc32(raw[:-4]) == int.from_bytes(raw[-4:],'little'), 'frame state not persisted')


def route(args):
    egg, trail, start, before = inspect_source(args)
    runtime = runtime_hashes(args)
    check(start['runtime'] == runtime or args.upgrade, 'use --upgrade to run on a new host')
    args.out.mkdir(parents=True, exist_ok=True)
    root = Path(tempfile.mkdtemp(prefix='city-wing-route-', dir=args.out.resolve()))
    print('Wing expedition', root, flush=True)
    ship, home = root/'ship', root/'home'
    registry = terrain.Bridge(args.host.resolve().with_name('mcchajian_bridge.dll'))

    def restore(r):
        r.dimension = 2
        check(tuple(state['Pos']) == r.pos, 'moved across restart')
        saved_inventory(r, state)

    state = before
    with world(args, ship, args.tower) as bot:
        r = Route(bot, registry, resume=SimpleNamespace(restore=restore))
        path = raid(r)
    state = profile(ship, PLAYER)
    saved_inventory(r, state)
    raid_result(before, state)
    check_frame(ship)
    manifest = dict(stage='ship', source=record_hash(start), runtime=runtime,
                    upgraded=start['runtime'] != runtime, save=record_hash(hashes(ship/'world')),
                    trail=path, xp=state['XpTotal'], hp=state['Health'], items=items(state), wire=bot.evidence())
    (ship/'results.json').write_text(json.dumps(manifest, indent=2), encoding='utf8')
    from survival_route_compat import check_trace
    proof = ShipProof(args.compatibility.profile)
    check_trace(ship, manifest['wire'], profile=args.compatibility.profile, observer=proof)
    proof.verify()
    result('checked 38 cobblestone, one mined roof brick, one pick use and empty ship after shutdown')
    args.attempt.leg['stage'] = 'home'
    with world(args, home, ship) as bot:
        r = Route(bot, registry, resume=SimpleNamespace(restore=restore))
        forge(r, egg, trail, state)
        check(not arrow_spawns(bot, 0, 73), 'restocked frame')
    final = profile(home, PLAYER)
    saved_inventory(r, final)
    check_frame(home)
    wanted = items(state)
    wanted.update(SHULKER_SHELL=-2, OAK_PLANKS=-8, SHULKER_BOX=1)
    check(items(final) == wanted and final['Dimension'] == 'minecraft:overworld' and
          final['playerGameType'] == 0 and final['Health'] > 0 and final['XpTotal'] == state['XpTotal']
          and tuple(final['Pos']) == r.pos, 'unexpected final save', wanted, items(final))
    check(hashes(egg.root/'world') == egg.before and record_hash(hashes(args.city/'world')) == report(args.city)['save']
          and record_hash(hashes(args.tower/'world')) == start['save']
          and record_hash(hashes(ship/'world')) == manifest['save'] and runtime_hashes(args) == runtime,
          'changed source or host')
    summary = dict(stage='home', source=record_hash(manifest), xp=final['XpTotal'], hp=final['Health'],
                   items=items(final), save=record_hash(hashes(home/'world')), wire=bot.evidence())
    (home/'results.json').write_text(json.dumps(summary, indent=2), encoding='utf8')
    result('earned elytra and frame alongside the original dragon egg, XP and crafted box')


class ShipProof:
    def __init__(self, profile):
        self.profile = profile
        self.frame = self.hero = None
        self.attacks, self.taken, self.positions, self.awards = 0, [], {}, {}
        self.mounted = self.empty = self.gone = False
        self.levitation = 0
        self.pos = None
        self.placed = 0

    def sent(self, pid, body):
        if pid == self.profile.sb['MOVE_PLAYER_POS']:
            self.pos = struct.unpack_from('>ddd',body)
        elif pid == self.profile.sb['USE_ITEM_ON']:
            self.placed += 1
        elif pid == self.profile.sb['INTERACT']:
            wire, off = fp.read_vi(body)
            check(self.frame == wire and body[off:] == b'\1\0' and self.mounted and not self.gone
                  and self.attacks == len(self.taken)-1 == int(self.empty)
                  and self.pos in ((119.5,65.,109.5), (120.5,65.,109.5)), 'invalid attack on frame')
            self.attacks += 1

    def received(self, pid, body):
        from mob_probe import parse_add_entity
        if pid == self.profile.cb['LOGIN']:
            self.hero, = struct.unpack_from('>i',body)
        elif pid == 1:
            row = parse_add_entity(body)
            wire = row['id']
            xyz = row['x'], row['y'], row['z']
            if row['type'] == 73:
                check(self.frame is None and xyz == (120.,66.,109.) and body[-1] == 2, 'invalid cabin')
                self.frame = wire
            elif row['type'] == 71:
                self.positions[wire] = xyz
        elif pid == 0x61:
            wire, off = fp.read_vi(body)
            if self.frame == wire:
                patch = body[off:]
                if patch == b'\x08\x07\1' + fp.vi(item('ELYTRA')) + b'\0\0\x09\1\0\xff':
                    check(self.attacks == 0, 'unexpectedly replenished elytra')
                    self.mounted = True
                else:
                    check(patch == b'\x08\x07\0\x09\1\0\xff' and self.attacks >= 1, 'invalid empty frame')
                    self.empty = True
            elif wire in self.positions and body[off:off+2] == b'\x08\x07':
                count, off = fp.read_vi(body,off+2)
                material, off = fp.read_vi(body,off)
                for n, key in enumerate(('END_STONE_BRICKS', 'ELYTRA', 'ITEM_FRAME')):
                    if material != item(key):
                        continue
                    point = (120.5,66.5,109.5) if n else (119.5,67.5,109.5)
                    if math.dist(self.positions[wire],point) > .6:
                        continue
                    check(count == 1 and self.attacks == n and body[off:] == b'\0\0\xff'
                          and self.awards.setdefault(n,wire) == wire, 'invalid drop or components', key)
        elif pid == 0x7a:
            wire, off = fp.read_vi(body)
            recipient, off = fp.read_vi(body,off)
            count, off = fp.read_vi(body,off)
            if recipient == self.hero:
                check(off == len(body) and count == 1 and self.awards.get(len(self.taken)) == wire
                      and wire not in self.taken, 'incorrect award or recipient')
                self.taken.append(wire)
        elif pid == 0x4b:
            count, off = fp.read_vi(body)
            for _ in range(count):
                wire, off = fp.read_vi(body,off)
                if self.frame == wire:
                    check(self.empty and self.attacks == 2, 'premature removal')
                    self.gone = True
        elif pid == 0x82:
            wire, off = fp.read_vi(body)
            if wire == self.hero and fp.read_vi(body,off)[0] == 24:
                self.levitation += 1

    def verify(self):
        check(self.gone and len(self.taken) == 3 and self.placed == 38 and not self.levitation,
              'incomplete or levitation-affected crossing', self.gone, self.taken, self.placed, self.levitation)


def replay(args):
    from survival_route_compat import check_trace, replay_wire
    _, _, source, before = inspect_source(args)
    args.out.mkdir(parents=True, exist_ok=True)
    audit = Path(tempfile.mkdtemp(prefix='wing-readback-', dir=args.out.resolve()))
    print('Wing audit', audit, flush=True)
    records = []
    for name in ('ship','home'):
        folder = args.readback / name
        data, evidence = profile(folder, PLAYER), report(folder)
        check_frame(folder)
        check(evidence['stage'] == name and evidence['source'] == record_hash(source)
              and evidence['items'] == items(data) and evidence['xp'] == data['XpTotal']
              and evidence['hp'] == data['Health'] > 0 and data['playerGameType'] == 0
              and evidence['save'] == record_hash(hashes(folder/'world')), 'bad save or chain', name)
        wire = evidence['wire']
        check((wire['protocol'], wire['stage'], wire['source_stage']) ==
              (774, 'city' if name == 'ship' else 'home', 'city'), 'protocol or itinerary', name)
        decoded = replay_wire(folder, wire, args.references, args.java, audit/name, tables=args.tables)
        profile_ = args.compatibility.profile
        proof = ShipProof(profile_) if name == 'ship' else Proof(profile_)
        check_trace(folder, wire, profile=profile_, observer=proof,
                    expected_frames=decoded['official']['frames'])
        if name == 'ship':
            raid_result(before, data)
            check(evidence['upgraded'] == (source['runtime'] != evidence['runtime']), 'upgrade flag')
            proof.verify()
        else:
            wanted = items(before)
            wanted.update(SHULKER_SHELL=-2, OAK_PLANKS=-8, SHULKER_BOX=1)
            check(proof.box and wanted == items(data) and data['Dimension'] == 'minecraft:overworld'
                  and data['XpTotal'] == before['XpTotal'], 'missing home craft or XP')
        records.append(decoded)
        source, before = evidence, data
    (audit/'verified.json').write_text(json.dumps(records,indent=2), encoding='utf8')
    result(f'verified generated item frame, two hits, three pickups and box, '
           f'{sum(d["official"]["frames"] for d in records)} frames')


def main():
    parser = arguments(__doc__)
    parser.add_argument('--resume', type=Path, required=True, help='First-kill egg stage')
    parser.add_argument('--city', type=Path, required=True, help='Original end_city_route_probe.py city stage')
    parser.add_argument('--tower', type=Path, required=True, help='Recorded city_shell_route.py tower stage')
    parser.add_argument('--tables', type=Path, required=True)
    parser.add_argument('--upgrade', action='store_true')
    parser.add_argument('--metrics', action='store_true')
    parser.add_argument('--readback', type=Path)
    parser.add_argument('--references', type=Path)
    parser.add_argument('--java', type=Path)
    args = parser.parse_args()
    if args.readback:
        if not (args.references and args.java) or args.upgrade or args.metrics:
            parser.error('need --readback, --java and --references without --upgrade or --metrics')
        replay(args)
    elif args.references or args.java:
        parser.error('--references and --java require --readback')
    else:
        route(args)


if __name__ == '__main__':
    main()
