"""Mine a second iron ore, make an offhand shield and fight in the fortress."""

from __future__ import annotations

import heapq
import math
import struct
import time

import functional_probe as fp
from survival_hunt import path_to, require


def equip(r):
    from survival_route_probe import TABLE, result
    before = r.pocket.total('OAK_PLANKS')
    dirt = r.pocket.total('DIRT')
    r.step(39, 66, -13)
    r.step(38, 67, -13)
    r.select()
    for h in (68, 67):
        r.dig((37, h, -13), 'oak_log', 60, 5)
    r.step(37, 67, -13)
    r.wait_for('OAK_LOG', 2)
    for _ in range(2):
        r.pocket.craft('OAK_PLANKS', 4, OAK_LOG=[1])
    r.pocket.close()
    r.step(38, 67, -13)
    r.step(39, 66, -13)
    r.step(39, 67, -14)
    r.select('STONE_PICKAXE')
    r.descend()
    for x, z in ((39, -19), (38, -19), (37, -19), (37, -18)):
        for y in (62, 61):
            r.dig((x, y, z), 'stone', 12, 5 if z == -19 else 2)
            r.stone_wear += 1
        if z == -19:
            r.step(x, 61, z)
    r.dig((37, 60, -18), 'iron_ore', 23)
    r.stone_wear += 1
    r.step(37, 60, -18)
    r.wait_for('RAW_IRON', 1)
    r.wait_for('COBBLESTONE', 8)
    r.step(37, 61, -19)
    r.place((37, 60, -18), 'dirt')
    for x in range(38, 41):
        r.step(x, 61, -19)
    r.ascend()
    r.smelt(extra=True)
    bench = r.open(TABLE)
    bench.craft('SHIELD', 1, OAK_PLANKS=[1, 3, 4, 5, 6, 8], IRON_INGOT=[2])
    bench.close()
    r.wait_for('SHIELD', 1)
    require(r.pocket.total('OAK_PLANKS') == before + 1 and r.pocket.total('DIRT') == dirt - 1
            and r.tool_wear('STONE_PICKAXE') == r.stone_wear, 'shield ingredients', r.pocket.slots)
    r.stops.append(('shield', r.pos))
    result('second oak and an iron branch mine supplied a shield at the original bench')


class Guard:
    def __init__(self, route, encounter, species=14, *, other_threats=()):
        self.r = route
        self.encounter = encounter
        self.species = species
        self.other_threats = other_threats
        self.target = None
        self.active = False
        self.yaw = None
        self.equip()

    def equip(self):
        from survival_route_probe import EMPTY, item
        route = self.r
        route.select('SHIELD')
        self.shields = route.pocket.total('SHIELD')
        require(route.pocket.slots[45] == EMPTY, 'occupied offhand')
        expected = route.pocket.slots[36 + route.hot]
        self.swap()
        route.wait_for('SHIELD', self.shields - 1, offhand=expected)
        require(route.pocket.slots[45][1] == item('SHIELD'), 'failed to equip shield', route.pocket.slots)
        route.select('STONE_SWORD')
        self.wear = self.damage()

    def retire_if_broken(self):
        from survival_route_probe import EMPTY
        self.r.pocket.refresh()
        if self.r.pocket.slots[45] != EMPTY:
            return False
        # The shield is absent from both hands and every storage slot.
        # Swapping an empty hand cannot restore a broken item.
        require(self.r.pocket.total('SHIELD') == self.shields - 1,
                'lost or moved shield', self.shields, self.r.pocket.slots)
        self.r.shield_uses.append((self.wear, None))
        self.active = False
        self.shields = 0
        print('GUARD shield broke, starting wear', self.wear, flush=True)
        return True

    def damage(self):
        self.r.pocket.refresh()
        return self.r.pocket.slots[45][2].get(3, 0)

    def swap(self):
        self.r.bot.player_action(6, 0, 0, 0, 0, self.r.next_seq())

    def face(self, x, z):
        self.encounter.scan()
        # Keep all visible threats in the forward half-plane when possible.
        # When surrounded, face the closest projectile (or nearest attacker).
        threats = []
        close_blazes = []
        incoming = {}
        for uid, mob in self.encounter.actors.items():
            projectile = mob['type'] in (6, 52, 118)
            if mob['type'] in (52, 118) and 'velocity' in mob:
                kind = mob['type']
                if kind not in incoming:
                    # A second shot can arrive in the same tick from a
                    # different angle. Aim between both while they fit.
                    incoming[kind] = {key for _, key in self.encounter.shots(20., kind)}
                if uid not in incoming[kind]:
                    continue
            if mob['type'] == 6 and time.monotonic() - mob['moving'] > .22:
                continue  # embedded arrow
            if not projectile and mob['type'] != self.species and mob['type'] not in self.other_threats:
                continue
            if self.target is not None and uid != self.target and not projectile and not mob.get('angry'):
                continue
            dx, dz = mob['x'] - x, mob['z'] - z
            dist = math.hypot(dx, dz)
            if .01 < dist < 20:
                facing = math.atan2(-dx, dz)
                threats.append((dist if projectile else dist + 8, facing))
                if (mob['type'] == 14 and dist < 2.5
                        and abs(mob['y'] - self.r.pos[1]) < 2):
                    close_blazes.append((dist, facing))
        yaw = 180.
        if threats:
            closest, centre = min(threats)
            if closest >= 5 and close_blazes:
                # Prioritise the adjacent attackers. A third blaze on the far
                # side of the room should not split a blockable front into an
                # apparent encirclement before its first shot is in flight.
                threats = close_blazes
                closest, centre = min(threats)
            # A projectile about to arrive can be several metres to the
            # side of its shooter. Face the imminent shot head-on instead
            # of splitting the angle with a distant enemy behind us.
            arc = [math.remainder(a - centre, 2 * math.pi) for dist, a in threats
                   if closest >= 5 or dist < 5]
            if max(arc) - min(arc) < math.pi:
                centre += .5 * (min(arc) + max(arc))
            yaw = math.degrees(centre)
        if not self.active or self.yaw is None or abs(yaw - self.yaw) > 3:
            # This rotation precedes the next position. Preserve the previous
            # feet state while tracking a projectile in mid-jump.
            self.r.bot.send(0x1f, struct.pack('>ffB', yaw, 45. if self.species == 41 else 0.,
                                             self.r.on_ground))
            self.yaw = yaw

    def raise_shield(self):
        if self.retire_if_broken():
            require(self.r.pocket.total('SHIELD'), 'no spare shield after break')
            self.equip()
        self.face(self.r.pos[0], self.r.pos[2])
        if not self.active:
            seq, mark = self.r.next_seq(), len(self.r.bot.packets)
            pitch = 45. if self.species == 41 else 0.
            self.r.bot.send(0x40, fp.vi(1) + fp.vi(seq) + struct.pack('>ff', self.yaw, pitch))
            self.active = True
            if getattr(self.r.bot, 'protocol', 774) < 759:
                # No sequence numbers on 1.17 and 1.18. Observe the server's
                # own LivingEntity flags: currently using the off hand.
                raised = fp.vi(self.r.bot.entity_id) + b'\x08\0\3\xff'
                require(self.r.bot.wait_packet(lambda p: p[:2] == (0x61, raised), 3, mark),
                        'missing offhand use notification', self.r.bot.error)
            else:
                require(self.r.bot.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq,
                                               3, mark), 'shield not acknowledged', seq)

    def release(self, *, wait=True):
        if self.active:
            self.r.bot.player_action(5, 0, 0, 0, 0, self.r.next_seq())
            self.active = False
            if wait:
                time.sleep(.05)

    def clear(self, x, y, z):
        """Free the active hand to extinguish a fire before entering its cell."""
        if any(self.r.block((x, h, z)) in ('fire', 'soul_fire') for h in (y, y + 1)):
            self.release()
            for h in (y, y + 1):
                self.r.clear_fire(x, h, z)

    def retreat(self, x, y, z):
        """Retreat at normal walking speed, blocking any volley down the bridge."""
        fight = self.encounter
        fight.scan()
        self.clear(x, y, z)
        now = time.monotonic()
        if (fight.incoming(20.)[1] is not None or fight.nearest(118)[0] <= 18
                or fight.nearest(14)[0] < 4. or now < fight.last_volley + .9
                or any('charged' in m and 2. <= now - m['charged'] < 4.
                       for m in fight.actors.values())):
            self.raise_shield()
            self.r.step(x, y, z, guarded=self.face)
        else:
            self.release()
            self.r.step(x, y, z)

    def remove(self):
        from survival_route_probe import EMPTY, item
        if self.retire_if_broken():
            return
        self.release()
        damage = self.damage()
        self.r.shield_uses.append((self.wear, damage))
        self.r.select()
        self.swap()
        self.r.wait_for('SHIELD', self.shields, offhand=EMPTY)
        returned = self.r.pocket.slots[36 + self.r.hot]
        require(self.r.pocket.slots[45] == EMPTY and returned[:2] == (1, item('SHIELD')) and
                returned[2].get(3, 0) == damage >= self.wear,
                'shield return', damage, self.r.pocket.slots)
        print('PASS offhand shield returned after combat, damage', self.wear, '->', damage, flush=True)


def avoid_flank(r, actors):
    """Step out of a crossfire before exposing our back during a jump."""
    nearby = [(m['x'], m['z']) for m in actors.values() if m['type'] == 14
              and abs(m['y'] - r.pos[1]) < 2 and math.hypot(m['x'] - r.pos[0], m['z'] - r.pos[2]) < 3.5]
    if len(nearby) < 2:
        return None

    def risk(x, z):
        local = [(a - x, c - z) for a, c in nearby]
        distances = [math.hypot(dx, dz) for dx, dz in local]
        bearings = sorted(math.atan2(dx, dz) for (dx, dz), d in zip(local, distances) if d < 2.6)
        if not bearings:
            return 0.
        bearings.append(bearings[0] + math.tau)
        spread = math.tau - max(b - a for a, b in zip(bearings, bearings[1:]))
        return 2 * sum(d < 2.05 for d in distances) + spread

    x, y, z = math.floor(r.pos[0]), math.ceil(r.pos[1]), math.floor(r.pos[2])
    current = risk(r.pos[0], r.pos[2])
    if current < 4.1:  # a single close opponent, or two in a tight arc
        return None
    moves = []
    for a, c in ((x - 1, z), (x + 1, z), (x, z - 1), (x, z + 1)):
        if (r.block((a, y - 1, c)) != 'nether_bricks'
                or any(r.block((a, h, c)) != 'air' for h in (y, y + 1))
                or any(math.hypot(a + .5 - px, c + .5 - pz) < .85 for px, pz in nearby)):
            continue
        score = risk(a + .5, c + .5)
        if score + .65 < current:
            moves.append((score, abs(c - 8), (a, y, c)))
    return min(moves)[-1] if moves else None


def short_opening(encounter, now):
    """Grounded swings only. Avoid the next shield warmup overlapping an incoming shot."""
    if encounter.incoming(6., kind=118)[1] is not None:
        return False
    for actor in encounter.actors.values():
        if actor['type'] == 118 and 'velocity' not in actor:
            return False
        if actor['type'] == 14 and 'charged' in actor:
            age = now - actor['charged']
            if 2.55 <= age < 3.65 and math.dist(encounter.r.pos, (
                    actor['x'], actor['y'], actor['z'])) < 7:
                return False
    return True


def exit_path(r, actors, entrance):
    """Walk back through the aisle, avoiding fire, crops and hostile groups."""
    start = (math.floor(r.pos[0]), math.ceil(r.pos[1]), math.floor(r.pos[2]))
    hazards = [(actor['x'], actor['z']) for actor in actors.values()
               if actor['type'] == 14 and abs(actor['y'] - start[1]) < 2.]
    costs, parents, queue = {start: 0}, {start: None}, [(0, start)]
    cells = ('air', 'cave_air', 'void_air', 'fire', 'soul_fire', 'nether_wart')
    while queue and len(parents) <= 1024:
        cost, cell = heapq.heappop(queue)
        if cost != costs[cell]:
            continue
        if cell == entrance:
            steps = []
            while cell != start:
                steps.append(cell)
                cell = parents[cell]
            return steps[::-1]
        x, y, z = cell
        for xx, zz in ((x + 1, z), (x - 1, z), (x, z + 1), (x, z - 1)):
            if (xx >> 4, zz >> 4) not in r.chunks:
                continue
            nxt = (xx, y, zz)
            floor = r.block((xx, y - 1, zz))
            if floor not in ('nether_bricks', 'soul_sand'):
                continue
            feet, head = r.block(nxt), r.block((xx, y + 1, zz))
            if feet not in cells or head not in cells:
                continue
            score = cost + 1 + 5 * (floor == 'soul_sand')
            if feet in ('fire', 'soul_fire') or head in ('fire', 'soul_fire'):
                score += 9
            # Crossing the five-by-five space next to a waiting melee
            # attacker is slower and riskier than going around its flank.
            for ex, ez in hazards:
                distance = math.hypot(ex - xx - .5, ez - zz - .5)
                score += 9 if distance < 2 else 2 if distance < 3 else 0
            if score < costs.get(nxt, math.inf):
                costs[nxt], parents[nxt] = score, cell
                heapq.heappush(queue, (score, nxt))
    return None


def hall_targets(r, actors, wing):
    """An unreachable blaze on top of the roof is still a projectile threat."""
    positions = {}
    for uid, actor in actors.items():
        if actor['type'] != 14:
            continue
        x, y, z = actor['x'], actor['y'], actor['z']
        # The hall and the approach have one walkable floor. A drop can be
        # collected on the aisle or in its wart beds, not through a ceiling.
        if abs(y - math.ceil(r.pos[1])) > 2.4 or abs(x - wing - .5) > 8.5:
            continue
        aisle = (z - 8.5) * (1 if wing > 0 else -1)
        if not 1.5 <= aisle <= 28.5 or aisle < 13.5 and abs(x - wing - .5) > 2.:
            continue
        positions[uid] = math.dist(r.pos, (x, y, z))
    return positions


def lane_targets(r, actors, start):
    """Prefer a real wandering blaze on the bridge to a crowded spawner room."""
    choices = []
    for uid, mob in actors.items():
        # Each blaze is 0.6 blocks wide. It can walk off a rail with its
        # centre at z=6.925 and still overlap the bridge, in melee range
        # of a player backing down the centre line to make camp.
        if mob['type'] != 14 or not (6.7 < mob['z'] < 10.3 and 64.8 <= mob['y'] < 67.):
            continue
        x = math.floor(mob['x'])
        if abs(x - start) > 42 or abs(x) > 94 or x * start < 0:
            continue
        gap = math.dist(r.pos, (mob['x'], mob['y'], mob['z']))
        choices.append((gap, uid))
    return sorted(choices)


def lane_hunt(r, encounter, shield, path, rods):
    """Hunt one visible patrol. Walk back to the stairs if no rod dropped."""
    origin = path[-1][0]
    encounter.scan()
    targets = lane_targets(r, encounter.actors, origin)
    if not targets:
        return False
    print('GUARD bridge patrol', r.pos, targets, flush=True)
    limit = time.monotonic() + 85.
    encounter.deadline = limit + 125.
    kills = r.blaze_kills

    def move(x, z=8):
        if abs(x) > 95 or not 7 <= z <= 9 or r.block((x, 64, z)) != 'nether_bricks':
            return False
        if any(r.block((x, y, z)) not in ('air', 'fire') for y in (65, 66)):
            return False
        shield.retreat(x, 65, z)
        return True

    def lane(x):
        now = math.floor(r.pos[0])
        return move(now + (1 if x > now else -1)) if now != x else False

    def recover():
        # The rails cover the shoulders. Return to the aisle before turning.
        if math.floor(r.pos[2]) != 8:
            require(move(math.floor(r.pos[0])), 'blocked bridge aisle', r.pos)

    while time.monotonic() < limit:
        encounter.scan()
        if r.pocket.total('BLAZE_ROD') > rods and r.blaze_kills > kills:
            break
        targets = lane_targets(r, encounter.actors, origin)
        if not targets or r.blaze_kills > kills:
            break
        dist, uid = targets[0]
        mob = encounter.actors[uid]
        if dist > 2.85:
            if not lane(math.floor(mob['x'])):
                break
            continue
        shield.raise_shield()
        now = time.monotonic()
        if (now < encounter.last_hit + .65 or now < mob.get('hurt_until', 0.) or
                now < encounter.last_volley + .85 or not short_opening(encounter, now)):
            time.sleep(.05)
            continue
        if encounter.swing(uid, 1.55, jump_guard=shield):
            r.blaze_kills += 1
            print('BLAZE', uid, 'killed on bridge at', r.pos, 'hits', r.sword_hits, flush=True)
        shield.raise_shield()

    if r.blaze_kills > kills:
        # A kill can drop nothing. Only actual collection ends a successful hunt.
        deadline = time.monotonic() + 6.
        while time.monotonic() < deadline:
            encounter.scan()
            if r.pocket.total('BLAZE_ROD') > rods:
                break
            gap, drop = encounter.nearest(71)
            if gap > 6.:
                time.sleep(.05)
                continue
            stack = encounter.actors[drop]
            x, z = math.floor(stack['x']), math.floor(stack['z'])
            if x != math.floor(r.pos[0]):
                recover()
                if not lane(x):
                    break
            elif z != math.floor(r.pos[2]):
                if not move(x, z):
                    break
            else:
                time.sleep(.05)
    recover()
    encounter.scan()
    if r.pocket.total('BLAZE_ROD') > rods and r.blaze_kills > kills:
        start, end = path[0][0], math.floor(r.pos[0])
        step = 1 if end >= start else -1
        path[:] = [(x, 65, 8) for x in range(start, end + step, step)]
        return True
    while math.floor(r.pos[0]) != origin:
        require(lane(origin), 'blocked route back to the wing', r.pos)
    return False


def raid(r, encounter, path):
    from survival_route_probe import EMPTY
    shield = Guard(r, encounter)
    rods = r.pocket.total('BLAZE_ROD')
    kills = r.blaze_kills
    if lane_hunt(r, encounter, shield, path, rods):
        return shield
    # Resident blazes can reach the foot of the ramp while the old save is
    # loading. Raise the shield below the doorway before taking the first step.
    wing = path[-1][0]
    direction = 1 if wing > 0 else -1
    shield.raise_shield()
    time.sleep(.32)
    for cell in ((wing, 66, 8 + direction), (wing, 67, 8 + 2 * direction)):
        shield.clear(*cell)
        shield.raise_shield()
        r.step(*cell, guarded=shield.face)
        path.append(cell)
    start = len(path)

    def maintain_guard():
        nonlocal shield, blocked_before
        # Swap between volleys, before the last shield breaks during the
        # retreat. Keep the partial shield for a later, shorter encounter.
        damage = shield.damage()
        reserve = r.pocket.total('SHIELD')
        if not reserve:
            return
        if r.pocket.slots[45] == EMPTY:
            shield.retire_if_broken()
        elif (damage > 215 and r.pocket.slots[r.pocket.slot('SHIELD')][2].get(3, 0) < damage - 60
              and time.monotonic() > encounter.last_volley + .6 and encounter.nearest(118)[0] > 5):
            shield.remove()
        else:
            return
        shield = Guard(r, encounter)
        blocked_before = shield.wear
        shield.raise_shield()
        time.sleep(.30)

    def imminent(now, lead):
        # A blaze raises its arms sixty ticks before the first shot. Move
        # at normal walking speed between volleys to avoid a second wave.
        return (now < encounter.last_volley + .9 or encounter.nearest(118)[0] < 7
                or any('charged' in mob and lead <= now - mob['charged'] < 4.
                       for mob in encounter.actors.values()))

    def walk(cell):
        encounter.scan()
        shield.clear(*cell)
        if imminent(time.monotonic(), 2.) or encounter.nearest(14)[0] < 3.7:
            shield.raise_shield()
            r.step(*cell, guarded=shield.face)
        else:
            shield.release()
            r.step(*cell)
        if len(path) > start and path[-2] == cell:
            path.pop()
        else:
            path.append(cell)

    def distance(uid):
        mob = encounter.actors[uid]
        return mob['x'], mob['y'], mob['z']

    encounter.deadline = time.monotonic() + 210
    shield.raise_shield()
    time.sleep(.30)
    wait = 0
    last = None
    pursued = None
    contact_start = 0
    blocked_before = shield.wear
    missed_drops = set()
    last_dodge = 0.
    engaged_since = time.monotonic()
    while True:
        encounter.scan()
        maintain_guard()
        if r.pocket.total('BLAZE_ROD') > rods and r.blaze_kills > kills:
            break
        if time.monotonic() - last_dodge > 1.:
            away = avoid_flank(r, encounter.actors)
            if away:
                print('GUARD sidestep', r.pos, 'to', away, flush=True)
                walk(away)
                last_dodge = time.monotonic()
                continue
        reachable = hall_targets(r, encounter.actors, wing)
        dist, uid = min(((d, key) for key, d in reachable.items()), default=(math.inf, None))
        # Knockback can switch which blaze is closest after every strike.
        # Finish an already-wounded one if it is still within melee reach.
        if pursued in reachable and dist > 1.65 and reachable[pursued] < 5.0:
            dist, uid = reachable[pursued], pursued
        elif dist <= 3.0:
            _, dist, uid = min((-encounter.actors[key].get('swings', 0), d, key)
                               for key, d in reachable.items() if d <= 3.)
        loot_range, loot = encounter.nearest(71, missed_drops)
        if uid != last:
            print('GUARD', r.pos, 'wear', shield.damage(), 'target', uid,
                  distance(uid) if uid else '-', flush=True)
            last = uid
            engaged_since = time.monotonic()
        if dist <= 3.0 and not (loot_range < 5 and r.blaze_kills > kills):
            shield.raise_shield()
            if encounter.actors[uid].get('hurt_until', 0) > time.monotonic():
                time.sleep(.04)
                continue
            if dist < 2.1:
                if not contact_start:
                    contact_start = time.monotonic()
                if shield.damage() == blocked_before and time.monotonic() - contact_start < 1.6:
                    time.sleep(.04)
                    continue
            # Cover all three shots before lowering the shield. A half-second
            # gap still overlaps the final projectile of a six-tick volley.
            now = time.monotonic()
            # With several staggered shooters there may never be a full
            # one-second gap. Once committed, take a short grounded swing
            # between actual incoming shots rather than waiting indefinitely.
            quick = imminent(now, 1.85)
            if encounter.last_hit + .65 > now or quick and (
                    now - max(engaged_since, encounter.last_hit) < 3. or not short_opening(encounter, now)):
                time.sleep(.05)
                continue
            blocked_before = shield.damage()
            contact_start = 0
            if encounter.swing(uid, 1.55, jump_guard=shield, allow_jump=not quick):
                r.blaze_kills += 1
                pursued = None
                print('BLAZE', uid, 'killed at', r.pos, 'hits', r.sword_hits, flush=True)
            elif encounter.actors.get(uid, {}).get('swings'):
                pursued = uid
            shield.raise_shield()
            continue
        contact_start = 0
        if loot_range < 6 and r.blaze_kills > kills:
            # Loot can rest on a fence a block above the aisle. The host
            # collects within a 1.5 block sphere, including vertical offset.
            steps = path_to(r, distance(loot), 1.42, garden=True)
            if steps is None or not steps and wait > 20:
                missed_drops.add(loot)
                continue
        elif direction * (math.floor(r.pos[2]) - 8) < 16:
            # A sidestep around an incoming ball can leave the player beside
            # the centre aisle. Return to that aisle before crossing the gate.
            lane_x = math.floor(r.pos[0])
            if lane_x == wing:
                steps = [(wing, 67, math.floor(r.pos[2]) + direction)]
            else:
                steps = path_to(r, (wing + .5, 67., 8.5 + 16 * direction), .25, garden=True)
        elif uid:
            steps = path_to(r, distance(uid), 2.45, garden=True)
            if steps is None:
                pursued = None
                for key in sorted(reachable, key=reachable.get):
                    if key != uid:
                        steps = path_to(r, distance(key), 2.45, garden=True)
                        if steps:
                            break
        else:
            steps = []
        if steps:
            wait = 0
            walk(steps[0])
        else:
            shield.raise_shield()
            wait += 1
            if wait % 30 == 0:
                print('GUARD waiting', r.pos, 'wear', shield.damage(), 'distance', dist, loot_range,
                      'drop', distance(loot) if loot else None, flush=True)
            time.sleep(.1)
    # After a chase, route around the live spawner room instead of retracing
    # loops through it. Keep the observed approach if no level exit remains.
    if len(path) > start:
        direct = exit_path(r, encounter.actors, path[start - 1])
        if direct is not None:
            path[start:] = [*reversed(direct[:-1]), path[-1]] if direct else []
            print('GUARD direct exit from wing', r.pos, 'steps', len(direct), flush=True)
    # Keep blocking until we are well around the corner. Removing the shield
    # at the upper step still exposes us to the last incoming volley.
    start -= 9
    while len(path) > start:
        maintain_guard()
        walk(path[-2])
    return shield
