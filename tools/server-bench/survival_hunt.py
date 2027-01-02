"""Movement and melee for the optional survival_route_probe.py --blaze leg."""
from __future__ import annotations

import heapq
import math
import struct
import time

import functional_probe as fp
from mob_probe import parse_add_entity, parse_remove, parse_sync_position


NETHER_FLOORS = {'netherrack', 'warped_nylium', 'crimson_nylium', 'blackstone', 'basalt',
                 'soul_soil', 'gravel', 'nether_quartz_ore', 'nether_gold_ore', 'nether_bricks',
                 'obsidian'}


def require(ok, *context):
    if not ok:
        raise AssertionError(context)
    return ok


class Encounter:
    def __init__(self, route):
        self.r = route
        self.bot = route.bot
        self.offset = route.entity_start
        self.actors = {}
        self.last_hit = 0
        self.misses = 0
        self.last_volley = 0
        self.deadline = time.monotonic() + 145

    def scan(self):
        end = len(self.bot.packets)
        for pid, raw, _ in self.bot.packets[self.offset:end]:
            if pid == 1:
                row = parse_add_entity(raw)
                if row['type'] == 6:
                    row['moving'] = time.monotonic()
                if row['type'] in (6, 14, 41, 52, 57, 71, 118, 150, 115, 32, 124):
                    self.actors[row['id']] = row
                if row['type'] == 118:
                    self.last_volley = time.monotonic()
            elif pid == 0x23:
                loc = parse_sync_position(raw)
                if loc['id'] in self.actors:
                    actor = self.actors[loc['id']]
                    if actor['type'] == 6 and any(actor[a] != loc[a] for a in ('x', 'y', 'z')):
                        actor['moving'] = time.monotonic()
                    if actor['type'] in (52, 118):
                        _, start = fp.read_vi(raw)
                        actor['velocity'] = struct.unpack_from('>ddd', raw, start + 24)
                    actor.update(loc)
            elif pid == 0x4b:
                for wire in parse_remove(raw):
                    self.actors.pop(wire, None)
            elif pid == 0x61:
                uid, offset = fp.read_vi(raw)
                mob = self.actors.get(uid)
                if mob and mob['type'] == 14 and raw[offset:] in (
                        b'\x10\0\x01\xff', b'\x10\0\0\xff'):
                    # Blaze.DATA_FLAGS_ID bit zero marks the start of its
                    # sixty-tick charge, followed by a three-shot volley.
                    if raw[offset + 2] & 1:
                        mob.setdefault('charged', time.monotonic())
                    else:
                        mob.pop('charged', None)
                elif mob and mob['type'] == 41 and raw[offset:offset+2] == b'\x11\x08':
                    # The native observer sends DATA_CREEPY first. A former
                    # target can teleport back while we are pursuing another.
                    mob['angry'] = bool(raw[offset + 2])
                    if raw[offset + 3:offset + 5] == b'\x12\x08':
                        mob['stared'] = bool(raw[offset + 5])
            elif pid == 0x22 and raw[4] == 2:
                uid = struct.unpack_from('>i', raw)[0]
                if uid in self.actors:
                    self.actors[uid]['hurt_until'] = time.monotonic() + .52
            elif pid == 0x42:
                raise AssertionError(('death en route', self.r.pos, self.r.blaze_kills))
        self.offset = end
        self.r.pocket.refresh()
        require(time.monotonic() < self.deadline, 'hunt timeout', self.r.pos, self.actors)

    def nearest(self, kind, skip=()):
        x, y, z = self.r.pos
        return min(((math.dist((x, y, z), (a['x'], a['y'], a['z'])), uid)
                    for uid, a in self.actors.items() if a['type'] == kind and uid not in skip),
                   default=(math.inf, None))

    def shots(self, radius, kind):
        """Yield every approaching shot, excluding paths already missing the player."""
        x, y, z = self.r.pos
        for uid, ball in self.actors.items():
            if ball['type'] != kind or 'velocity' not in ball:
                continue
            delta = ball['x'] - x, ball['y'] + (.5 if kind == 52 else .15625) - y - 1.62, ball['z'] - z
            dist = math.hypot(*delta)
            if dist >= radius:
                continue
            vel = ball['velocity']
            towards = -sum(a * b for a, b in zip(delta, vel))
            if towards <= 0:
                continue
            # Fast-moving balls sometimes pass overhead on a descent.
            if dist**2 - towards**2 / sum(v*v for v in vel) <= (4. if kind == 52 else 2.)**2:
                yield dist, uid

    def incoming(self, radius=15., *, kind=52):
        return min(self.shots(radius, kind), default=(radius, None))

    def strike_fireball(self, wire, distance, guard=None):
        """Try one real attack. Only the server can decide the deflection."""
        ball = self.actors.get(wire)
        if not ball or ball['type'] != 52 or ball.get('attempted'):
            return
        x, y, z = self.r.pos
        dx, dy, dz = ball['x'] - x, ball['y'] + .5 - y - 1.62, ball['z'] - z
        # Reach is measured to the closest point on the 1x1x1 fireball,
        # not its centre. A fast shot can cross 1.5 blocks in a single tick.
        gap = math.hypot(*(max(0., abs(v) - .5) for v in (dx, dy, dz)))
        if gap > 3.:
            return
        if guard:
            # Release and attack in this input tick. Waiting an extra tick
            # here made the player take the projectile after lowering guard.
            guard.release(wait=False)
        yaw = math.degrees(math.atan2(-dx, dz))
        pitch = math.degrees(math.atan2(-dy, math.hypot(dx, dz)))
        ball['attempted'] = True
        self.bot.send(0x1f, struct.pack('>ffB', yaw, pitch, 1))
        self.bot.send(0x19, fp.vi(wire) + fp.vi(1) + b'\0')
        self.last_hit = time.monotonic()
        print('FIREBALL attempted return', wire, 'distance', round(distance, 2), flush=True)

    def defend_bridge(self):
        """Wait on the supported step while a large fireball approaches the staircase."""
        while True:
            self.scan()
            distance, wire = self.incoming(42.)
            if wire is None:
                return
            self.strike_fireball(wire, distance)
            time.sleep(.015)

    def blaze_threat(self, *, eating=False):
        """Identify an incoming small fireball or a blaze about to start its volley."""
        _, wire = self.incoming(22., kind=118)
        if wire is not None:
            return wire
        # Allow five ticks for the shield to activate plus time to stop
        # walking. Before eating, also cover the uninterrupted use interval.
        now = time.monotonic()
        threshold = .55 if eating else 2.25
        candidates = []
        for uid, actor in self.actors.items():
            if actor['type'] == 14:
                if 'charged' not in actor or not threshold <= now - actor['charged'] <= 3.85:
                    continue
            elif actor['type'] != 118 or 'velocity' in actor or now > self.last_volley + .45:
                continue
            distance = math.dist(self.r.pos, (actor['x'], actor['y'], actor['z']))
            if distance <= 22.:
                candidates.append((distance, uid))
        return min(candidates, default=(math.inf, None))[1]

    def lure(self, uid, guard):
        """Try to draw one distant enderman across a cliff with eye contact."""
        from survival_route_probe import AIR
        mob = self.actors[uid]
        if mob.get('angry') or mob.get('looked') or self.incoming()[1] is not None:
            return False
        x, y, z = self.r.pos
        eye = x, y + 1.62, z
        target = mob['x'], mob['y'] + 2.55, mob['z']
        samples = math.ceil(2 * math.dist(eye, target))
        # Do not look into opaque terrain or wait on unrevealed columns.
        for i in range(1, samples):
            cell = tuple(math.floor(a + (b - a)*i/samples) for a, b in zip(eye, target))
            if (cell[0] >> 4, cell[2] >> 4) not in self.r.chunks or self.r.block(cell) not in AIR:
                return False
        mob['looked'] = True
        guard.target = uid
        guard.raise_shield()
        for _ in range(9):
            self.scan()
            if uid not in self.actors or mob.get('angry') or self.incoming()[1] is not None:
                break
            dx, dy, dz = mob['x'] - x, mob['y'] + 2.55 - eye[1], mob['z'] - z
            yaw = math.degrees(math.atan2(-dx, dz))
            pitch = math.degrees(math.atan2(-dy, math.hypot(dx, dz)))
            self.bot.send(0x1f, struct.pack('>ffB', yaw, pitch, 1))
            time.sleep(.05)
        # Look down immediately. Continuing to stare stops their approach.
        guard.yaw = None
        guard.face(x, z)
        if not (mob.get('angry') and mob.get('stared')):
            guard.release()
            return False
        print('ENDERMAN confirmed stare', uid, 'range', round(math.dist(eye, target), 2), flush=True)
        until = time.monotonic() + 5
        while uid in self.actors and time.monotonic() < until:
            if math.dist(self.r.pos, (mob['x'], mob['y'], mob['z'])) <= 3.15:
                break
            guard.face(x, z)
            time.sleep(.04)
        return True

    def swing(self, uid, aim, *, jump_guard=None, allow_jump=True):
        mob = self.actors[uid]
        if mob.get('hurt_until', 0.) > time.monotonic():
            return False
        x, y, z = self.r.pos
        jump = False
        if jump_guard and allow_jump and mob['y'] >= y - .25:
            from survival_route_probe import AIR
            cell = math.floor(x), math.floor(y), math.floor(z)
            jump = all(self.r.block((cell[0], h, cell[2])) in AIR
                       for h in range(cell[1] + 2, cell[1] + 4))
        # A full jump takes twelve ticks. Track the target and shield the
        # ascent, then swing on descent, never asserting a fictitious fall.
        height, speed = 0., .42
        for tick in range(1, 11 if jump else 2):
            if jump:
                self.scan()
                height += speed
                speed = (speed - .08) * .98
            dx, dy, dz = mob['x'] - x, mob['y'] + aim - y - 1.62 - height, mob['z'] - z
            yaw = math.degrees(math.atan2(-dx, dz))
            pitch = math.degrees(math.atan2(-dy, math.hypot(dx, dz)))
            if jump:
                self.bot.send(0x1e, struct.pack('>dddffB', x, y + height, z, yaw, pitch, 0))
                if tick == 10:
                    jump_guard.release()
                else:
                    time.sleep(.05)
            else:
                if jump_guard:
                    jump_guard.release()
                self.bot.send(0x1f, struct.pack('>ffB', yaw, pitch, 1))
        mark = len(self.bot.packets)
        self.bot.send(0x19, fp.vi(uid) + fp.vi(1) + b'\0')
        self.last_hit = time.monotonic()
        if jump:
            for _ in range(2):
                height = max(0., height + speed)
                speed = (speed - .08) * .98
                self.bot.send(0x1d, struct.pack('>dddB', x, y + height, z, height == 0.))
                time.sleep(.05)
        frame = self.bot.wait_packet(lambda p: p[0] == 0x42 or
                                     (p[0] == 0x22 and p[1][:4] == struct.pack('>i', uid)
                                      and p[1][4] in (2, 3)), .4, mark)
        require(not frame or frame[0] != 0x42, 'death in combat', self.r.pos, uid)
        self.r.pocket.refresh()
        damage = self.r.pocket.slots[36 + self.r.hot][2].get(3, 0)
        if damage == self.r.sword_hits:
            # Environmental damage (e.g. burning) also sends status 2. It
            # can make the next swing immune. Never count it as a sword hit.
            self.misses += 1
            require(self.misses <= 6 and (not frame or frame[1][4] != 3),
                    'unconfirmed damage or death', self.r.pos, mob, damage)
            mob['hurt_until'] = time.monotonic() + .52
            return False
        require(frame, 'accepted attack missing', self.r.pos, mob, self.bot.error)
        require(damage == self.r.sword_hits + 1, 'sword damage mismatch', damage, self.r.sword_hits)
        self.misses = 0
        self.r.sword_hits += 1
        mob['swings'] = mob.get('swings', 0) + 1
        if frame[1][4] != 3:
            return False
        require(self.bot.wait_packet(lambda p: p[0] == 0x4b and uid in parse_remove(p[1]),
                                     2, mark), 'death without removal', uid)
        time.sleep(.16)
        return True

    def ledge_opening(self, uid, guard):
        """A two-block lip obscures a standing attack and can prevent a counterattack."""
        mob = self.actors[uid]
        # The tenth jump tick in swing raises our eyes from 1.62 to 2.115.
        # Keep a small margin, and avoid opening while surrounded or under fire.
        return (guard.target == uid and guard.active and 1.62 < mob['y'] - self.r.pos[1] <= 2.05
                and self.incoming(20.)[1] is None and self.nearest(41, {uid})[0] > 5.5)

    def counter_opening(self, uid, guard):
        """Watch for a single blocked Normal enderman hit before starting a jump."""
        mob = self.actors[uid]
        now = time.monotonic()
        stamp, wear = mob.get('shield', (0., -1))
        current = guard.damage()
        mob['shield'] = (now, current)
        # A twelve-tick jump plus five ticks to raise the shield must fit
        # within the twenty-tick attack interval. Use the older sample as
        # the conservative lower bound for when the shield took damage.
        return (guard.target == uid and guard.active and wear >= 0 and current == wear + 8
                and 0 <= now - stamp <= .08 and self.incoming(20.)[1] is None
                and self.nearest(41, {uid})[0] > 5.5)



def path_to(r, goal, reach, *, garden=False, climb=0):
    """Route over received terrain only. Never request an unseen column."""
    start = tuple(map(math.floor, r.pos))
    floors = NETHER_FLOORS.copy()
    air = ('air', 'cave_air', 'void_air')
    if garden:
        # The two wart beds beside the spawner are walkable. Drops can
        # settle among the crops, one eighth of a block below the aisle.
        start = (start[0], math.ceil(r.pos[1]), start[2])
        floors.add('soul_sand')
        air += ('nether_wart', 'fire', 'soul_fire')
    if not r.dimension:
        floors.update(('grass_block', 'dirt', 'stone', 'sand', 'coarse_dirt', 'podzol',
                       'cobblestone', 'oak_planks', 'obsidian'))
        # The north side of the original frame may be the only land exit
        # after an explosion. Crossing straight through is below the delay.
        air += ('short_grass', 'nether_portal', 'torch', 'wall_torch')
    elif r.dimension == 2:
        floors.update(('end_stone', 'bedrock', 'cobblestone', 'obsidian'))
        air += ('wall_torch', 'torch')
    gx, gy, gz = goal
    seen = {start: None}
    blocks = {start: 0} if climb else None
    queue = [(0., 0, start)]
    while queue and len(seen) < 2400:
        _, cost, cell = heapq.heappop(queue)
        x, y, z = cell
        if math.dist((x + .5, y, z + .5), goal) <= reach:
            result = []
            while cell != start:
                result.append(cell)
                cell = seen[cell]
            return result[::-1]
        for xx, zz in ((x + 1, z), (x - 1, z), (x, z - 1), (x, z + 1)):
            if (xx >> 4, zz >> 4) not in r.chunks:
                continue
            levels = (y,) if garden else (y, y - 1, y + 1)
            if climb and blocks[cell] < climb:
                levels += tuple(range(y + 2, y + 2 + min(4, climb - blocks[cell])))
            for yy in levels:
                nxt = xx, yy, zz
                if nxt in seen or r.block((xx, yy - 1, zz)) not in floors:
                    continue
                if any(r.block((xx, h, zz)) not in air for h in range(yy, max(yy, y) + 2)):
                    continue
                if yy > y and r.block((x, y + 2, z)) not in air:
                    continue
                # An exit from a blast crater may require pillaring before
                # the final one-block jump. Each jump needs clear headroom.
                rises = max(0, yy - y - 1)
                if rises and any(r.block((x, h, z)) not in ('air', 'cave_air', 'void_air')
                                 for h in range(y, yy + 2)):
                    continue
                seen[nxt] = (x, y, z)
                if climb:
                    blocks[nxt] = blocks[cell] + rises
                estimate = abs(xx + .5 - gx) + abs(zz + .5 - gz) + abs(yy - gy) * .25
                next_cost = cost + 1 + 4 * rises
                heapq.heappush(queue, (next_cost + estimate, next_cost, nxt))
                break
    return None


def next_on_trail(route, trail):
    """Rejoin our walked route after a blast, without stepping over a missing floor."""
    from survival_route_probe import AIR
    from survival_stronghold import drop_to
    require(len(trail) > 1 and trail[-1] == tuple(map(math.floor, route.pos)), 'invalid return path')

    def supported(cell):
        x, y, z = cell
        return (route.block((x, y - 1, z)) in NETHER_FLOORS and
                all(route.block((x, h, z)) in AIR for h in (y, y + 1)))

    x, y, z = trail[-1]
    if route.block((x, y - 1, z)) in AIR:
        base = next((h for h in range(y - 2, y - 6, -1) if route.block((x, h, z)) not in AIR), None)
        require(base is not None and supported((x, base + 1, z)), 'unsafe fall in the Nether', route.pos)
        drop_to(route, base + 1)
        trail[-1] = (x, base + 1, z)
    elif supported(trail[-2]):
        return trail[-2]
    # Prefer a short detour. When the blast severed an entire ledge, try
    # the original portal approach before giving up on the visible terrain.
    for index in (*range(len(trail) - 2, max(0, len(trail) - 12), -1), 0):
        candidate = trail[index]
        if not supported(candidate):
            continue
        x, y, z = candidate
        path = path_to(route, (x + .5, y, z + .5), .01)
        if path:
            trail[index:] = [*reversed(path), trail[-1]]
            print('DETOUR in the Nether', route.pos, 'to', candidate, 'steps', len(path), flush=True)
            return trail[-2]
    raise AssertionError(('no safe return around the damaged trail', route.pos, trail[-2]))


def pearls(route, amount=1):
    """Follow a visible, naturally spawned enderman on foot and retrieve a real drop."""
    encounter = Encounter(route)
    encounter.deadline += 120 + (amount - 1) * 130
    previous = route.enderman_kills
    route.select('STONE_SWORD')
    guard = None
    if route.pocket.total('SHIELD'):
        from survival_wing import Guard
        guard = Guard(route, encounter, species=41)
    trail = [tuple(map(math.floor, route.pos))]
    ignored = set()
    # A provoked enderman can teleport across a ledge that we cannot path
    # around. Ignore a failed route, never a nearby returning attacker.
    provoked = set()

    def cover(*, eating=False):
        if not guard:
            return
        # Host sends a fresh position and velocity each tick. Stop walking
        # and face a large fireball early enough to raise the real shield.
        encounter.scan()
        while True:
            distance, wire = encounter.incoming()
            if wire is None:
                small = encounter.blaze_threat(eating=eating)
                if small is None:
                    return
                # A blaze may pursue us down from the fortress. A small
                # fireball can be blocked but cannot be reflected. Keep
                # the previous enderman target for the next counterattack.
                target, species = guard.target, guard.species
                guard.target, guard.species = small, 14
                try:
                    guard.raise_shield()
                finally:
                    guard.target, guard.species = target, species
                time.sleep(.03)
                encounter.scan()
                continue
            guard.raise_shield()
            if encounter.nearest(41)[0] > 5.:
                encounter.strike_fireball(wire, distance, guard)
            time.sleep(.02)
            encounter.scan()

    def watch(food):
        # Never keep waiting in open terrain for passive regeneration while
        # a ghast can launch another volley. Cover a shot already in flight
        # before freeing the hand to eat, then keep moving.
        cover(eating=food < 20)
        if guard:
            guard.release()
        return food < 20 or encounter.nearest(57)[0] > 64.

    def walk(cell):
        # Look at the ground while travelling, not into the eyes of a
        # second enderman directly behind the current target.
        if guard and not guard.active:
            cover()
            guard.release()
            route.bot.send(0x1f, struct.pack('>ffB', 0., 62., 1))
        if len(trail) > 1 and cell == trail[-2]:
            cell = next_on_trail(route, trail)
        elif route.block((cell[0], cell[1] - 1, cell[2])) not in NETHER_FLOORS:
            # An explosion during cover() can invalidate a freshly planned
            # step too. Let the caller request a new path from this cell.
            return False
        route.step(*cell, guarded=guard.face if guard and guard.active else False)
        if cell in trail:
            # Wandering targets lead the scout in loops. Keep only the
            # walkable path back to the origin, not every historical step.
            del trail[trail.index(cell) + 1:]
        else:
            trail.append(cell)
        return True

    def destination(uid):
        mob = encounter.actors[uid]
        return mob['x'], mob['y'], mob['z']

    # These are terrain waypoints near the warped forest, not mob positions.
    east = [(24.5, 36., -19.5), (41.5, 44., -18.5), (46.5, 45., -21.5),
            (44.5, 43., -6.5), (41.5, 38., -29.5), (55.5, 33., -37.5),
            (64.5, 38., -43.5), (64.5, 38., -58.5)]
    west = [(-13.5, 38., -18.5), (-28.5, 40., -18.5), (-41.5, 52., -20.5),
            (-56.5, 49., -20.5), (-67.5, 45., -24.5), (-81.5, 32., -25.5),
            (-86.5, 32., -35.5), (-97.5, 35., -39.5), (-110.5, 32., -41.5)]
    patrol = east
    waypoints = iter(patrol)
    next_point = None
    engaged = None
    while True:
        encounter.scan()
        cover()
        threat = min(((math.dist(route.pos, destination(key)), key)
                      for key, mob in encounter.actors.items() if mob['type'] == 41
                      and (key in provoked or mob.get('angry'))), default=(math.inf, None))
        if route.pocket.total('ENDER_PEARL') >= amount and threat[0] > 5.5:
            break
        if guard and threat[0] <= 5.5 and threat[1] != engaged and (
                engaged not in encounter.actors or math.dist(route.pos, destination(engaged)) > 3.15):
            engaged = guard.target = threat[1]
            ignored.discard(engaged)
            guard.raise_shield()
            blocked_before = guard.damage()
            print('GUARD returning enderman', engaged, 'at', route.pos, flush=True)
            time.sleep(.3)
            continue
        if engaged in encounter.actors:
            uid = engaged
            dist = math.dist(route.pos, destination(uid))
        else:
            if guard:
                guard.release()
            dist, uid = encounter.nearest(41, ignored)
        if uid is None:
            if next_point is None:
                next_point = next(waypoints, None)
            if next_point is None:
                # Natural spawns are throttled. Retrace our own trail out of
                # the local cap, then check newly received terrain on return.
                while len(trail) > 1:
                    walk(trail[-2])
                    encounter.scan()
                    if encounter.nearest(41, ignored)[1] is not None:
                        break
                ignored.clear()
                patrol = west if patrol is east else east
                waypoints = iter(patrol)
                time.sleep(.4)
                continue
            steps = path_to(route, next_point, 2.5)
            if not steps:
                next_point = None
                continue
            walk(steps[0])
            continue
        target = destination(uid)
        elapsed = time.monotonic() - encounter.last_hit
        jump = None
        if encounter.actors[uid].get('hurt_until', 0.) > time.monotonic():
            if guard:
                guard.raise_shield()
            time.sleep(.04)
            continue
        if uid == engaged and guard:
            # The enderman closes after a hit. Keep facing it through the
            # counterattack, then use its regular one-second attack cooldown.
            guard.raise_shield()
            if uid not in encounter.actors:
                continue
            if dist <= 3.15 and elapsed >= .7 and (encounter.ledge_opening(uid, guard)
                    or dist <= 2.75 and encounter.counter_opening(uid, guard)):
                jump = guard
            if elapsed < .7 or (not jump and elapsed < 5 and guard.damage() == blocked_before):
                time.sleep(.04)
                continue
        elif uid == engaged and elapsed < .7:
            # Back away along cleared ground while the stone sword recharges.
            if dist < 3.3 and len(trail) > 1:
                walk(trail[-2])
            else:
                time.sleep(.04)
            continue
        if dist > 3.15:
            if uid == engaged and elapsed < 1.4:
                time.sleep(.04)
                continue
            if guard and not engaged and threat[1] is None and 18. <= dist < 48. and encounter.lure(uid, guard):
                provoked.add(uid)
                continue
            steps = path_to(route, target, 2.85)
            if not steps:
                ignored.add(uid)
                engaged = None
                print('ENDERMAN unreachable', uid, target, flush=True)
                continue
            if guard and (uid != engaged or dist > 5.5):
                guard.release()
            walk(steps[0])
            continue
        remaining = encounter.last_hit + .7 - time.monotonic()
        if remaining > 0:
            time.sleep(remaining)
            continue
        if guard:
            if not jump:
                guard.release()
            blocked_before = guard.damage()
        if encounter.swing(uid, min(2.45, max(.4, route.pos[1] + 1.62 - target[1])), jump_guard=jump):
            engaged = None
            route.enderman_kills += 1
            print('ENDERMAN killed', uid, target, 'hits', route.sword_hits, flush=True)
            encounter.scan()
            drop, loot = encounter.nearest(71)
            if drop < 4.5:
                steps = path_to(route, destination(loot), 1.1)
                if steps:
                    for cell in steps:
                        if not walk(cell):
                            break
            time.sleep(.65)
            encounter.scan()
            if amount > 1:
                print('PEARLS', route.pocket.total('ENDER_PEARL'), '/', amount, flush=True)
            if route.pocket.total('ENDER_PEARL') < amount and route.enderman_kills - previous <= 4:
                # A real kill with no usable drop is progress. Allow up to
                # three extra minutes for the search, never an idle loop.
                encounter.deadline += 45
            if any(route.pocket.total(food) for food in ('CARROT', 'BAKED_POTATO', 'BREAD')):
                from survival_stronghold import eat
                eat(route, target=17, watch=watch if guard else None)
                route.select('STONE_SWORD')
            if (guard and guard.damage() > 255 and route.pocket.total('SHIELD') and
                    route.pocket.total('ENDER_PEARL') < amount):
                guard.remove()
                guard = Guard(route, encounter, species=41)
        else:
            engaged = uid
            provoked.add(uid)
            if guard:
                guard.target = uid
                guard.raise_shield()
    require(route.enderman_kills > previous and route.tool_wear('STONE_SWORD') == route.sword_hits,
            'enderman attack accounting')
    route.nether_loot['ENDER_PEARL'] = route.pocket.total('ENDER_PEARL')
    route.stops.append(('ender_pearl', route.pos))
    print('PASS collected', route.nether_loot['ENDER_PEARL'], 'natural enderman drop(s) at', route.pos, flush=True)
    end = trail[0]
    direct = path_to(route, (end[0] + .5, end[1], end[2] + .5), .01)
    if direct is not None:
        trail[:] = [*reversed(direct), trail[-1]]
    # The collecting deadline covers the hunt. A remote last kill can leave
    # another 150+ steps to the portal, including jumps and projectile cover.
    encounter.deadline = time.monotonic() + 25 + (len(trail) - 1) * .65
    if guard:
        guard.release()
    while len(trail) > 1:
        walk(trail[-2])
        encounter.scan()
    if guard:
        guard.remove()
    require(route.pos == (end[0] + .5, end[1], end[2] + .5), 'missed return path', route.pos, end)


def fortress_path(route):
    """Alternate approaches on later visits. Preserve the actual side of a resumed raid."""
    left = -2
    if route.pos == (-1.5, 65., 8.5):
        last = next((pos[0] for kind, pos in reversed(route.stops) if kind == 'blaze_rod'), None)
        wing = 48 if last is not None and last < 0 else -48
    else:
        wing = math.floor(route.pos[0])
        require(wing in (-48, 48) and route.pos == (wing + .5, 65., 8.5),
                'not on a fortress approach', route.pos)
    direction = 1 if wing > 0 else -1
    return [(x, 65, 8) for x in range(left, wing + direction, direction)]


def hunt(route):
    from survival_wing import raid
    encounter = Encounter(route)
    route.select('STONE_SWORD')
    # Walk the central lane, then the two steps through the side entrance.
    trail = fortress_path(route)
    if route.pos == (-1.5, 65., 8.5):
        for cell in trail[1:]:
            encounter.scan()
            route.step(*cell)
    require(route.pos == (trail[-1][0] + .5, 65., 8.5), 'wrong fortress wing', route.pos)
    earlier = route.blaze_kills
    guard = raid(route, encounter, trail)
    require(route.blaze_kills > earlier, 'a blaze rod without a kill')
    route.stops.append(('blaze_rod', route.pos))
    # Blazes can follow the player past the bend. Keep the offhand available
    # until the stairs are behind us, then free it for inventory operations.
    encounter.deadline = time.monotonic() + 30 + (len(trail) + 36) * 1.35
    for cell in reversed(trail[:-1]):
        guard.retreat(*cell)
    route.descend_bridge(guard)
    guard.remove()
    encounter.scan()
    require(route.tool_wear('STONE_SWORD') == route.sword_hits, 'sword wear', route.sword_hits)
    rods = route.pocket.total('BLAZE_ROD')
    route.pocket.craft('BLAZE_POWDER', 2, BLAZE_ROD=[1])
    route.pocket.close()
    route.nether_loot['BLAZE_ROD'] = rods - 1
    route.nether_loot['BLAZE_POWDER'] = 2
    print('PASS', route.blaze_kills - earlier, 'new blaze kills,', rods,
          'rods collected, one crafted into two blaze powder', flush=True)
