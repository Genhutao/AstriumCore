"""On-foot End traversal from the survival route's own portal and platform."""
from __future__ import annotations

import math
import struct
import time

import functional_probe as fp
from survival_route_probe import AIR, EMPTY, OVEN, check, result
from survival_stronghold import eat


def bridge(r):
    """Walk backwards, crouching on each exposed west face before placing."""
    check(r.pos == (98.5, 50., .5), 'unexpected edge', r.pos)
    before = r.pocket.total('COBBLESTONE')
    start = len(r.bot.packets)

    def stride(x):
        r.bot.send(0x1d, struct.pack('>dddB', x, 50., .5, 1))
        time.sleep(.05)

    pitch = math.degrees(math.atan2(1.27 + .5, .1))
    r.bot.send(0x1f, struct.pack('>ffB', -90., pitch, 1))
    for x in range(98, 81, -1):
        check(r.block((x, 49, 0)) == ('obsidian' if x == 98 else 'cobblestone') and
              all(r.block((x - 1, h, 0)) in AIR for h in (49, 50, 51)), 'bad bridge edge', x)
        if not r.pocket.slots[36 + r.hot][0]:
            r.select('COBBLESTONE')
        # Start the crouch .2 m before the boundary. Even the furthest
        # position leaves 20 cm of the 60 cm player hitbox on the ground.
        for offset in ((.35, .2) if x == 98 else (.72, .54, .36, .2)):
            stride(x + offset)
        r.bot.send(0x2a, b'\x20')
        for i in range(1, 6):
            stride(x + .2 - i * .06)
        mark = len(r.bot.packets)
        r.bot.send(0x3f, fp.vi(0) + struct.pack('>q', fp.pack_block_pos(x, 49, 0)) + fp.vi(4)
                   + struct.pack('>fff', 0., .5, .5) + b'\0\0' + fp.vi(r.next_seq()))
        r.update(mark, (x - 1, 49, 0), ('cobblestone',))
        r.wait_for('COBBLESTONE', before - (99 - x))
        r.bot.send(0x2a, b'\0')
    for offset in (.7, .5):
        stride(81 + offset)
    r.pos = 81.5, 50., .5
    check(not any(pid in (0x42, 0x46, 0x50) for pid, _, _ in r.bot.packets[start:]),
          'unsupported bridge crossing')
    result('crossed the first seventeen hand-placed blocks over the void')


def land(r):
    """Build westward from the obsidian using stone from the stronghold shaft."""
    check(r.dimension == 2 and r.pos == (100.5, 50., .5), 'unexpected End arrival', r.pos)
    check(all(r.block((x, 49, z)) == 'obsidian'
              for x in range(98, 103) for z in range(-2, 3)), 'damaged arrival platform')
    eat(r, target=16)
    initial = r.pocket.total('COBBLESTONE')
    check(initial >= 25, 'insufficient bridge blocks', initial)
    r.select('COBBLESTONE')
    # Stay outside the first orbit's fireball range while recovering.
    # On this low-view-distance host the dragon is still out of sight.
    for x in (99, 98):
        r.step(x, 50, 0)
    bridge(r)
    # One block per overhanging edge, then step up at the last four
    # positions. Every placement consumes one physically selected block.
    height = 50
    for x in range(80, 76, -1):
        if r.pocket.slots[36 + r.hot][0] == 0:
            r.select('COBBLESTONE')
        r.extend_edge(-1, 0, 'cobblestone')
        r.place((x, height, 0), 'cobblestone')
        height += 1
        r.step(x, height, 0)
    check(initial - r.pocket.total('COBBLESTONE') == 25, 'bridge cost')
    # Use only ground that the client sees, never a teleport or generated path.
    for x in range(76, 67, -1):
        ground = next((y for y in (height, height - 1, height - 2)
                       if r.block((x, y, 0)) == 'end_stone'), None)
        check(ground is not None, 'unexpected island slope', x)
        height = ground + 1
        r.bot.send(0x1f, struct.pack('>ffB', 90., 65., 1))
        r.step(x, height, 0)
    check(math.floor(r.pos[0]) == 68 and r.block((68, height - 1, 0)) == 'end_stone',
          'island arrival', r.pos)
    r.stops.append(('island', r.pos))
    result(f'spent 25 cobblestone and reached the main End island at {r.pos}')


def approach(r):
    check(r.dimension == 2 and r.pos in ((68.5, 57., .5), (47.5, 63., .5)),
          'not on the main island', r.pos)
    # The east spike's obsidian extends to z = -4. Pass on its north
    # side, avoiding the chorus plants on the opposite side of the path.
    r.bot.send(0x1f, struct.pack('>ffB', 90., 65., 1))
    start = math.floor(r.pos[0])
    if start == 47:
        from mob_probe import parse_add_entity
        check(r.block((42, 94, 0)) == 'bedrock' and r.block((42, 95, 0)) in AIR,
              'unexpected spike roof after rejoin')
        check(not any(pid == 1 and (row := parse_add_entity(data))['type'] == 45 and
                      (row['x'], row['y'], row['z']) == (42.5, 95., .5)
                      for pid, data, _ in r.bot.packets), 'broken crystal reappeared')
        result('destroyed crystal remains absent after restarting the End')
    route = ([(start, z) for z in range(-1, -7, -1)] +
             [(x, -6) for x in range(start - 1, 6, -1)] +
             [(7, -5)] + [(x, -5) for x in range(6, 1, -1)])
    for x, z in route:
        y = int(r.pos[1])
        ground = next((h for h in (y, y - 1, y - 2)
                       if r.block((x, h, z)) == 'end_stone'), None)
        check(ground is not None, 'no safe foothold near the pillars', x, y, z)
        r.step(x, ground + 1, z)
    check(r.pos == (2.5, 64., -4.5) and r.block((0, 67, 0)) == 'bedrock' and
          r.block((0, 68, 0)) in AIR and r.block((1, 64, 0)) in AIR,
          'invalid podium before the fight', r.pos)
    r.stops.append(('perch', r.pos))
    result(f'walked {len(route)} cells between the spikes to the closed exit at {r.pos}')


class Battle:
    """Read in-flight phase changes and damage directly from the player's stream."""
    def __init__(self, r):
        self.r = r
        self.cursor = 0
        self.dragon = None
        self.visible = False
        self.phase = None
        self.hp = None
        self.damage = 0.
        self.healed = 0.
        self.shots = 0
        self.hits = 0
        self.missed = 0
        self.raised = False
        self.removed = False
        self.start = time.monotonic()

    def scan(self):
        from mob_probe import parse_add_entity, parse_remove
        end = len(self.r.bot.packets)
        for pid, data, _ in self.r.bot.packets[self.cursor:end]:
            if pid == 0x42:
                raise AssertionError(('death during dragon fight', self.r.pos, self.hp, self.phase))
            if pid == 1:
                entity = parse_add_entity(data)
                if entity['type'] == 43:
                    check(self.dragon in (None, entity['id']), 'duplicate dragon', entity)
                    self.dragon = entity['id']
                    self.visible = True
                if entity['type'] == 37:
                    self.shots += 1
            elif pid == 0x4b and self.dragon in parse_remove(data):
                self.visible = False
            elif pid == 9:
                if data[16] == 0:
                    self.raised = True
                if data[16] == 1:
                    self.removed = True
            elif pid == 0x61:
                wire, offset = fp.read_vi(data)
                if self.dragon != wire:
                    continue
                while data[offset] != 255:
                    key = data[offset]
                    codec, offset = fp.read_vi(data, offset + 1)
                    if (key, codec) == (16, 1):
                        self.phase, offset = fp.read_vi(data, offset)
                    elif (key, codec) == (9, 3):
                        hp = struct.unpack_from('>f', data, offset)[0]
                        offset += 4
                        check(0 <= hp <= 200, 'dragon health', hp)
                        if self.hp is not None:
                            self.damage += max(0., self.hp - hp)
                            self.healed += max(0., hp - self.hp)
                        self.hp = hp
                    elif (key, codec) == (0, 0):
                        offset += 1
                    else:
                        raise AssertionError(('dragon metadata', key, codec))
        self.cursor = end
        check(self.r.bot.is_alive() and not self.r.bot.kicked and time.monotonic() - self.start < 430,
              'fight timeout or disconnect', self.r.bot.error, self.phase, self.hp, self.shots, self.r.pos)

    def look_down(self):
        # Alert endermen can approach the podium with their eyes in line
        # with the dragon's head. Keep that aim only for the actual swing.
        self.r.bot.send(0x1f, struct.pack('>ffB', 90., 65., 1))

    def strike(self):
        r = self.r
        check(self.visible and self.phase in (5, 6, 7), 'not perched', self.phase)
        if r.sword_hits >= 130:
            # Preserve the last point for a later repair. A long fight can
            # exhaust one of the three swords made before entering the End.
            r.pocket.refresh()
            reserve = r.pocket.slot('STONE_SWORD')
            r.sword_hits = r.pocket.slots[reserve][2].get(3, 0)
            check(r.sword_hits < 130, 'no usable stone sword left')
            r.select('STONE_SWORD')
        # From the north side the dragon's head is centred at (0.5, 67, -6).
        dx, dy, dz = .5 - r.pos[0], 67. - r.pos[1] - 1.62, -6. - r.pos[2]
        check(math.hypot(dx, dy, dz) <= 3., 'outside normal head reach', r.pos)
        r.bot.send(0x1f, struct.pack('>ffB', math.degrees(math.atan2(-dx, dz)),
                                     math.degrees(math.atan2(-dy, math.hypot(dx, dz))), 1))
        initial = self.hp
        r.bot.send(0x19, fp.vi(self.dragon + 1) + fp.vi(1) + b'\0')
        limit = time.monotonic() + .67
        time.sleep(.075)
        self.look_down()
        while time.monotonic() < limit:
            self.scan()
            time.sleep(.035)
        r.pocket.refresh()
        damage = r.pocket.slots[36 + r.hot][2].get(3, 0)
        if damage == r.sword_hits:
            self.missed += 1
            check(self.missed <= 4 and self.hp == initial, 'failed head strike', self.phase, self.hp, r.pos)
            return
        check(damage == r.sword_hits + 1 and self.hp < initial, 'head hit and sword wear', initial,
              self.hp, damage, r.sword_hits)
        self.missed = 0
        self.hits += 1
        r.sword_hits = damage
        if self.hits == 1 or self.hits % 5 == 0 or not self.hp:
            print('HEAD', self.hits, 'dragon HP', self.hp, 'damage', self.damage, 'healed', self.healed, flush=True)

    def dodge(self, endpoint):
        # The perch cloud reaches the north side of z=-5. Cross the arena
        # one row further south, alternating the two fireball landing sites.
        r = self.r
        self.look_down()
        r.step(2, 64, -4)
        stride = 1 if endpoint > 2 else -1
        for x in range(2 + stride, endpoint + stride, stride):
            r.step(x, 64, -4)
        old = self.shots
        self.scan()
        limit = time.monotonic() + 6
        while self.shots == old and self.phase not in (1, 3, 5, 6, 7) and time.monotonic() < limit:
            self.scan()
            time.sleep(.04)
        for x in range(endpoint - stride, 2 - stride, -stride):
            r.step(x, 64, -4)
        r.step(2, 64, -5)
        self.scan()
        print('DODGE', endpoint, 'fireballs', self.shots, 'phase', self.phase, 'HP', self.hp, flush=True)


def fight(r):
    from dragon_battle_probe import bars, metadata
    check(r.dimension == 2 and r.pos == (2.5, 64., -4.5), 'wrong perch approach', r.pos)
    battle = Battle(r)
    battle.look_down()
    from survival_stronghold import eat
    eat(r)
    battle.look_down()
    r.select('STONE_SWORD')
    side = 11
    while True:
        battle.scan()
        if battle.hp == 0:
            break
        if battle.visible and battle.hp is not None and battle.phase in (5, 6, 7):
            battle.strike()
        elif battle.phase == 4:
            battle.dodge(side)
            side = -9 if side > 0 else 11
        else:
            time.sleep(.04)
    deadline = time.monotonic() + 20
    while not (battle.removed and not battle.visible and r.block((1, 64, 0)) == 'end_portal'
               and r.block((0, 68, 0)) == 'dragon_egg'):
        battle.scan()
        check(time.monotonic() < deadline, 'incomplete dragon death', battle.removed, battle.visible)
        time.sleep(.075)
    check(battle.raised and battle.damage - battle.healed == 200. and battle.hits > 0,
          'dragon health or boss bar mismatch', battle.damage, battle.healed)
    # Keep one identity throughout the fight. The last zero may be sent
    # as a REMOVE directly, without a separate zero-progress update.
    bar, progress, removed = bars(r.bot)
    seen, _ = metadata(r.bot, battle.dragon)
    check(bar and removed and seen and (seen[0], seen[-1]) == (200., 0.)
          and len(progress) in (len(seen), len(seen) - 1)
          and all(math.isclose(hp / 200, value, abs_tol=1e-6) for hp, value in zip(seen, progress)),
          'dragon bar does not match its health stream', seen, progress)
    r.stops.append(('dragon', r.pos))
    r.battle = dict(hits=battle.hits, damage=battle.damage, healed=battle.healed,
                    fireballs=battle.shots, seconds=round(time.monotonic() - battle.start, 2))
    result(f'dragon defeated with an earned stone sword, exit and dragon egg present {r.battle}')


def remaining_orbs(packets):
    """Track the last visible absolute positions of uncollected XP."""
    from mob_probe import parse_add_entity, parse_remove
    visible = {}
    for pid, raw, _ in packets:
        if pid == 1:
            row = parse_add_entity(raw)
            if row['type'] == 49:
                visible[row['id']] = row['x'], row['y'], row['z']
        elif pid == 0x7b:
            uid, off = fp.read_vi(raw)
            if uid in visible:
                check(len(raw) == off + 61 and not any(raw[off + 56:off + 60]), 'non-absolute orb update')
                visible[uid] = struct.unpack_from('>ddd', raw, off)
        elif pid == 0x4b:
            for uid in parse_remove(raw):
                visible.pop(uid, None)
        elif pid == 0x7a:
            uid, _ = fp.read_vi(raw)
            visible.pop(uid, None)
    return visible


def orb_route(r, goal):
    """Stay outside the live portal even when an orb rests against the pillar."""
    from survival_hunt import path_to
    steps = path_to(r, goal, 1.9)
    if steps is not None:
        return steps
    x, y, z = goal
    if not (62. <= y <= 67. and math.hypot(x - .5, z - .5) < 2.6):
        return None
    # The middle of the portal has no safe cell within a 1.9-block walk.
    # Approach along the bedrock on the orb's own side and wait for it to
    # move away from the pedestal instead of pulling it through bedrock.
    rim = [(i + .5, 65., j + .5) for i in range(-3, 4) for j in range(-3, 4)
           if 6 < i*i + j*j <= 12 and r.block((i, 64, j)) == 'bedrock']
    for point in sorted(rim, key=lambda p: math.dist(p, goal)):
        steps = path_to(r, point, .01)
        if steps is not None:
            return steps
    return None


def follow_experience(r, complete):
    # A low initial velocity can leave a bouncing orb behind the central
    # pedestal. Approach from that side and let attraction finish the pickup.
    from survival_hunt import path_to
    for _ in range(4):
        if r.bot.wait_packet(complete, 1.2):
            break
        targets = remaining_orbs(r.bot.packets[:])
        print('REMAINING END ORBS', targets, flush=True)
        paths = []
        for goal in targets.values():
            steps = orb_route(r, goal)
            if steps:
                paths.append(steps)
        if not paths:
            continue
        for where in min(paths, key=len)[:8]:
            r.step(*where)
            if any(complete(p) for p in reversed(r.bot.packets)):
                break
    steps = path_to(r, (.5, 65., -2.5), .01)
    check(steps is not None, 'no safe way back to the rim after collecting XP')
    for where in steps:
        r.step(*where)


def collect_experience(r, checkpoint):
    from mob_probe import parse_add_entity
    check(r.dimension == 2 and r.pos == (2.5, 64., -4.5), 'wrong podium approach', r.pos)
    check(r.block((0, 68, 0)) == 'dragon_egg', 'dragon egg missing on rejoin')
    ring = [(x, 64, z) for x in range(-2, 3) for z in range(-2, 3) if 0 < x*x + z*z <= 6]
    check(all(r.block(p) == 'end_portal' for p in ring), 'incomplete exit portal')
    previous = checkpoint.player['XpTotal']
    expected = checkpoint.data.get('xp_before_dragon', previous) + 12000

    def experience(packet):
        _, data, _ = packet
        level, off = fp.read_vi(data, 4)
        total, end = fp.read_vi(data, off)
        check(end == len(data), 'bad experience packet')
        return level, total

    for where in ((2, 64, -4), (1, 64, -4), (1, 65, -3), (0, 65, -3)):
        r.step(*where)
    orbs = [entity for pid, data, _ in r.bot.packets if pid == 1 and
            (entity := parse_add_entity(data))['type'] == 49]
    positions = {(o['x'], o['y'], o['z']) for o in orbs}
    print('END ORBS', len(orbs), sorted(positions), flush=True)
    def complete(p):
        return p[0] == 0x65 and experience(p)[1] == expected

    check((.5, 68., .5) not in positions, 'XP trapped in the dragon egg', positions)
    if not r.bot.wait_packet(complete, 4):
        # The final drop is spread by the rising dragon. Walk a full loop
        # around the bedrock lip, within attraction range of each side.
        r.step(0, 64, -4)
        route = ([(x, -4) for x in range(1, 5)] + [(4, z) for z in range(-3, 5)] +
                 [(x, 4) for x in range(3, -5, -1)] + [(-4, z) for z in range(3, -5, -1)] +
                 [(x, -4) for x in range(-3, 1)])
        r.bot.send(0x1f, struct.pack('>ffB', 90., 65., 1))
        for x, z in route:
            check(r.block((x, 63, z)) == 'end_stone', 'unsafe reward route', x, z)
            r.step(x, 64, z)
        r.step(0, 65, -3)
        result('walked around the exit to collect the scattered XP')
        follow_experience(r, complete)
    check(r.bot.wait_packet(complete, 10),
          'missing first-kill experience', previous, [experience(p) for p in r.bot.packets if p[0] == 0x65],
          remaining_orbs(r.bot.packets))
    gains = [experience(p) for p in r.bot.packets if p[0] == 0x65]
    check(gains[0][1] == previous and gains[-1][1] == expected, 'observed XP totals', gains)
    r.end_xp = gains[-1]
    result(f'collected the full 12000 dragon XP across restart, level and total {r.end_xp}')


def return_home(r, checkpoint):
    if checkpoint.stage == 'egg':
        check(r.dimension == 2 and r.pos == (1.5, 65., -2.5), 'unexpected rim position', r.pos)
        check(r.pocket.total('DRAGON_EGG') == 1 and r.block((0, 68, 0)) in AIR,
              'egg duplicated or lost on rejoin')
        r.end_xp = checkpoint.player['XpLevel'], checkpoint.player['XpTotal']
        check(r.end_xp[1] == checkpoint.data['xp_before_dragon'] + 12000, 'dragon XP changed')
        result('rejoined on the rim with the earned dragon egg and all experience')
    else:
        collect_experience(r, checkpoint)
    mark = len(r.bot.packets)
    r.step(1 if checkpoint.stage == 'egg' else 0, 64, -2)
    r.cross(mark, 0, end_exit=True)
    check(r.block(OVEN) == 'furnace', 'original furnace lost at the world spawn', r.block(OVEN))
    menu = r.open(OVEN)
    check(menu.kind == 14 and menu.slots[:3] == [EMPTY] * 3 and menu.cursor == EMPTY,
          'changed furnace contents after returning', menu.slots[:3], menu.cursor)
    menu.close()
    if checkpoint.stage == 'egg':
        r.pocket.refresh()
        check(r.pocket.total('DRAGON_EGG') == 1, 'egg missing after leaving the End')
        result('carried the dragon egg back to the original furnace')
    result('opened the original furnace at spawn and confirmed its inventory was preserved')
    if 'cache' in checkpoint.data:
        from survival_cache import reopen
        reopen(r, checkpoint.data['cache'])
