"""Restock equipment from the two existing mine branches and trees on the route."""

import math
import time

from survival_hunt import Encounter, path_to
from survival_route_probe import AIR, OVEN, TABLE, EMPTY, UNSUPPORTED, FootingLost, check, item, result
from survival_stronghold import eat, settle, walk


def fell(r):
    walk(r, (35, 73, -22))
    r.select()
    for y in (74, 73, 72):
        r.dig((35, y, -21), 'oak_log', 60, 2 if y > 72 else 1)
    r.step(35, 72, -21)
    for y in (75, 76, 77):
        r.dig((35, y, -21), 'oak_log', 60, 0)
    r.wait_for('OAK_LOG', 6)
    walk(r, (39, 67, -14))
    r.step(39, 66, -13)
    r.step(38, 67, -13)
    r.step(37, 67, -13)
    for y in (69, 70, 71, 72):
        r.dig((37, y, -13), 'oak_log', 60, 0)
    r.wait_for('OAK_LOG', 10)
    before = r.pocket.total('OAK_PLANKS')
    for _ in range(10):
        r.pocket.craft('OAK_PLANKS', 4, OAK_LOG=[1])
    r.pocket.close()
    r.wait_for('OAK_PLANKS', before + 40)
    r.step(38, 67, -13)
    r.step(39, 66, -13)
    r.step(39, 67, -14)
    result('gathered ten more oak logs, crafted forty planks')


def branch(r):
    ore = {(45, 61, -21), (47, 60, -20), (44, 63, -26), (40, 59, -26)}
    cobble = r.pocket.total('COBBLESTONE')
    wear = r.stone_wear

    def dig(cell, face):
        iron = cell in ore
        r.dig(cell, 'iron_ore' if iron else 'stone', 23 if iron else 12, face)
        r.stone_wear += 1

    def dig_step(x, y, z):
        a, b, c = (round(r.pos[0] - .5), round(r.pos[1]), round(r.pos[2] - .5))
        face = {(0, -1): 3, (0, 1): 2, (1, 0): 4, (-1, 0): 5}[x - a, z - c]
        for yy in range(b + 1, y - 1, -1):
            if (x, yy, z) != (42, 62, -21):  # removed for the first sword
                dig((x, yy, z), face if yy >= b else 1)
        r.step(x, y, z)

    r.select('STONE_PICKAXE')
    r.descend()
    for cell in ((40, 61, -20), (40, 61, -21), (41, 61, -21)):
        r.step(*cell)
    for x in range(42, 48):
        dig_step(x, 61, -21)
    dig_step(47, 60, -20)
    r.wait_for('RAW_IRON', 2)
    for x in range(47, 43, -1):
        r.step(x, 61, -21)
    for z in range(-22, -27, -1):
        dig_step(44, 61, z)
    dig((44, 63, -26), 0)
    r.wait_for('RAW_IRON', 3)
    for x in range(43, 39, -1):
        dig_step(x, min(61, x + 19), -26)
    r.wait_for('RAW_IRON', 4)
    r.wait_for('COBBLESTONE', cobble + r.stone_wear - wear - 4)
    for x in range(41, 45):
        r.step(x, min(61, x + 19), -26)
    for z in range(-25, -20):
        r.step(44, 61, z)
    for x in range(43, 39, -1):
        r.step(x, 61, -21)
    r.step(40, 61, -20)
    r.step(40, 61, -19)
    r.ascend()
    check(r.tool_wear('STONE_PICKAXE') == r.stone_wear, 'branch tool wear')
    result('four iron ore drops collected in the extended original mine')


def worksite_targets(fight):
    """Return a reachable melee target and a threat worth facing with the shield."""
    # Vertical separation rules out most melee hits at the rim of a crater.
    # It does not stop skeletons shooting into the exposed furnace clearing.
    screened = {uid for uid, mob in fight.actors.items() if abs(mob['y'] - fight.r.pos[1]) > 1.5}
    creeper = fight.nearest(32)
    if creeper[0] <= 4.:
        return creeper, creeper
    melee = min((fight.nearest(kind, screened) for kind in (150, 115, 32, 124)), key=lambda x: x[0])
    archer = fight.nearest(115)
    danger = archer if archer[0] <= 16. and melee[0] >= 3. else melee
    return melee, danger


def clear_worksite(r, minimum=1.2):
    # Stay at the workbench. Let approaching mobs enter legal melee reach,
    # and wait for the server's hurt and removal packets before opening a menu.
    from survival_wing import Guard
    fight = Encounter(r)
    guard = Guard(r, fight, species=115) if r.pocket.total('SHIELD') else None
    if guard is None:
        r.select('STONE_SWORD')
    ready = time.monotonic() + minimum
    # A fifteen-ore run takes 150 seconds before the output can be checked.
    # Keep the original hunt timeout for short jobs and bound late arrivals.
    fight.deadline = max(fight.deadline, ready + 20.)
    while time.monotonic() < ready:
        fight.scan()
        settle(r)
        (distance, uid), (risk, threat) = worksite_targets(fight)
        now = time.monotonic()
        if guard and risk <= 18:
            guard.species = fight.actors[threat]['type']
            guard.target = threat
            guard.raise_shield()
        if distance < 3.0 and now - fight.last_hit > .68:
            actor = fight.actors[uid]
            if actor['type'] == 32 or now < actor.get('hurt_until', 0):
                time.sleep(.04)
                continue
            if guard:
                guard.release()
            if fight.swing(uid, .65 if actor['type'] == 124 else 1.25):
                result(f"defended the worksite at {r.pos} against hostile type {actor['type']}")
            ready = max(ready, now + 1.6)
        time.sleep(.04)
    if guard:
        guard.remove()


def cook(r, pos, raw, cooked, amount, *, coal=False):
    fuel = (amount + 7) // 8 if coal else (amount * 2 + 2) // 3
    fuel_kind = 'COAL' if coal else 'OAK_PLANKS'
    before = r.pocket.total(cooked)
    clear_worksite(r)
    oven = r.open(pos)
    check(oven.slots[:3] == [EMPTY] * 3 and oven.total(raw) == amount, 'expected full input', oven.slots)
    source = oven.slot(fuel_kind)
    stock = oven.total(fuel_kind)
    check(oven.slots[source][0] >= fuel, 'insufficient fuel stack', fuel_kind, fuel)
    oven.click(source)
    for _ in range(fuel):
        oven.click(1, button=1)
    if oven.cursor != EMPTY:
        oven.click(source)
    check(oven.slots[1][:2] == (fuel, item(fuel_kind)) and oven.total(fuel_kind) == stock - fuel,
          'fuel split', oven.slots)
    oven.click(oven.slot(raw), mode=1)
    check(oven.slots[0][:2] == (amount, item(raw)), 'batch not deposited', oven.slots)
    oven.close()
    # Stay outside the GUI while the furnace runs. The mine exits to open
    # ground, and a second mob can reach us after we have killed the first.
    deadline = time.monotonic() + 30 + 10 * amount
    minimum = amount * 10 + .5
    while True:
        clear_worksite(r, minimum)
        oven = r.open(pos)
        if oven.slots[:3] == [EMPTY, EMPTY, (amount, item(cooked), {})]:
            break
        check(time.monotonic() < deadline, 'batch smelting timeout', oven.slots[:3])
        oven.close()
        minimum = 1.0
    oven.click(2, mode=1)
    check(oven.total(cooked) == before + amount and oven.slots[:3] == [EMPTY] * 3,
          'furnace batch transfer', oven.slots)
    oven.close()
    r.wait_for(cooked, before + amount)
    r.wait_for(fuel_kind, stock - fuel)


def forge(r):
    planks = r.pocket.total('OAK_PLANKS')
    cook(r, OVEN, 'RAW_IRON', 'IRON_INGOT', 4)
    shields = r.pocket.total('SHIELD')
    swords = r.pocket.total('STONE_SWORD')
    # The oven can survive a nearby creeper explosion while the adjacent
    # crafting table is destroyed. Rebuild from collected materials only.
    if r.block(TABLE) in AIR:
        if not r.pocket.total('CRAFTING_TABLE'):
            r.pocket.craft('CRAFTING_TABLE', 1, OAK_PLANKS=[1, 2, 3, 4])
            r.pocket.close()
            planks -= 4
        x, y, z = TABLE
        for level in range(y - 2, y):
            if r.block((x, level, z)) in AIR:
                r.place((x, level, z), 'cobblestone')
        r.place(TABLE, 'crafting_table')
        result('replaced the destroyed crafting table with survival materials')
    bench = r.open(TABLE)
    for _ in range(4):
        bench.craft('SHIELD', 1, OAK_PLANKS=[1, 3, 4, 5, 6, 8], IRON_INGOT=[2])
    bench.craft('STICK', 4, OAK_PLANKS=[1, 4])
    for _ in range(2):
        bench.craft('STONE_SWORD', 1, COBBLESTONE=[1, 4], STICK=[7])
    bench.close()
    r.wait_for('SHIELD', shields + 4)
    r.wait_for('STONE_SWORD', swords + 2)
    check(r.pocket.total('OAK_PLANKS') == planks - 29, 'plank conservation', r.pocket.slots)
    clear_worksite(r)
    eat(r)
    r.stops.append(('supplies', r.pos))
    result('smelted four ingots, crafted four backup shields and two swords')


def repair_footing(r, guard, cell):
    """Rebuild the next missing step from the supported side of a crater."""
    from survival_spike import jump_place
    a, b, c = map(math.floor, r.pos)
    x, y, z = cell
    if 1 < y - b <= 5:
        # The explosion tore away our own footing too. Pillar up just far
        # enough to resume the old path or extend a ledge from this side.
        guard.release()
        climb = y - b - 1
        check(r.pocket.total('COBBLESTONE') >= climb, 'no blocks to climb out', r.pos, cell)
        for _ in range(climb):
            jump_place(r, 'cobblestone')
        r.select('STONE_SWORD')
        result(f'climbed {climb} blocks out of a crater to {r.pos}')
        b = math.floor(r.pos[1])
        if r.block((x, y - 1, z)) not in UNSUPPORTED:
            return cell
    if y + 1 == b and r.block((x, y - 1, z)) in UNSUPPORTED:
        # No reachable top face in the pit. Bridge from the exposed side
        # of the current surface and cross level with the previous step.
        cell = x, b, z
        y = b
    check(abs(a - x) + abs(c - z) == 1 and 0 <= y - b <= 1 and
          r.block((a, b - 1, c)) not in UNSUPPORTED and
          all(r.block((x, h, z)) in UNSUPPORTED for h in range(y - 1, y + 2)),
          'damaged step cannot be rebuilt safely', r.pos, cell,
          [r.block((x, h, z)) for h in range(y - 1, y + 2)])
    bottom = r.block((x, b - 1, z))
    guard.release()
    before = r.pocket.total('COBBLESTONE')
    cost = int(bottom in UNSUPPORTED) + (y - b)
    check(before >= cost, 'not enough mined stone to repair the route', before, cost)
    # A blast near the irrigation channels may fill the missing block with
    # flowing water. Click the exposed solid face, not the fluid itself.
    if bottom in UNSUPPORTED:
        r.select('COBBLESTONE')
        r.extend_edge(x - a, z - c, 'cobblestone', replace=UNSUPPORTED)
    if y > b:
        r.place((x, y - 1, z), 'cobblestone', replace=UNSUPPORTED)
    r.wait_for('COBBLESTONE', before - cost)
    r.select('STONE_SWORD')
    check(r.block((x, y - 1, z)) == 'cobblestone', 'missing rebuilt step', cell)
    result(f'rebuilt the step to {cell} with {cost} mined cobblestone')
    return cell


def defend_path(r, route):
    """Follow the visible route while warding off nearby surface hostiles."""
    from survival_stronghold import drop_to, health
    from survival_wing import Guard
    fight = Encounter(r)
    guard = Guard(r, fight, species=115)
    walked = 0
    target = route[-1] if route else None
    while route:
        cell = route[0]
        changed = False
        wait_for_contact = time.monotonic() + 2.5
        missed = None
        while True:
            fight.scan()
            a, b, c = map(math.floor, r.pos)
            if r.block((a, b - 1, c)) in UNSUPPORTED:
                floor = next((h for h in range(b - 2, b - 14, -1)
                              if r.block((a, h, c)) not in UNSUPPORTED), None)
                check(floor is not None and health(r)[0] > max(0, b - floor - 4) + 2,
                      'lost support above unsafe drop', r.pos, floor)
                drop_to(r, floor + 1, limit=12)
                changed = True
                continue
            distance, uid = fight.nearest(32)
            if distance > 3.5:
                distance, uid = min((fight.nearest(k) for k in (32, 115, 150, 124)), key=lambda p: p[0])
            if uid is None or distance > (16 if fight.actors[uid]['type'] == 115 else 8):
                guard.release()
                break
            kind = fight.actors[uid]['type']
            guard.species = kind
            guard.target = uid
            guard.raise_shield()
            if kind == 32 and distance <= 3.5 and time.monotonic() < wait_for_contact:
                # A primed creeper can be below a ledge. Do not step over
                # it while waiting for the fuse, even if melee is blocked.
                time.sleep(.04)
                continue
            if distance > 2.8 or abs(fight.actors[uid]['y'] - r.pos[1]) > 1.5:
                if (distance < 6. and time.monotonic() < wait_for_contact and
                        (changed or r.block((cell[0], cell[1] - 1, cell[2])) in UNSUPPORTED)):
                    time.sleep(.04)
                    continue
                break
            if kind == 32 or missed == uid:
                break
            if time.monotonic() < max(fight.last_hit + .72, fight.actors[uid].get('hurt_until', 0)):
                time.sleep(.04)
                continue
            # Keep the shield up until a melee enemy has spent its attack.
            # Only then take the short opening to swing, tracking the target
            # through a full jump when there is room above the player.
            if kind in (124, 150):
                wear = guard.damage()
                contact = time.monotonic() + 1.25
                while time.monotonic() < contact and guard.damage() == wear:
                    guard.face(r.pos[0], r.pos[2])
                    if fight.nearest(32)[0] < 3. or uid not in fight.actors:
                        break
                    time.sleep(.04)
                if fight.nearest(32)[0] < 3. or uid not in fight.actors:
                    continue
            if fight.swing(uid, .65 if kind == 124 else 1.25, jump_guard=guard):
                result(f'defended the route against hostile type {kind}')
            elif fight.misses:
                # Do not repeatedly swing through a wall. Reposition with
                # the shield raised, then reassess from the next foothold.
                missed = uid
        if not changed:
            try:
                if cell[1] > r.pos[1] + 1:
                    x, y, z = map(math.floor, r.pos)
                    if any(r.block((x, h, z)) not in AIR for h in range(y, cell[1] + 2)):
                        # A neighbouring field may have started pouring into
                        # the crater during combat. Recheck the new blocks.
                        tx, ty, tz = target
                        route = path_to(r, (tx + .5, ty, tz + .5), .01,
                                        climb=min(r.pocket.total('COBBLESTONE'), 5))
                        check(route, 'blocked crater exit', r.pos,
                              [r.block((x, h, z)) for h in range(y - 1, cell[1] + 2)])
                        continue
                    cell = repair_footing(r, guard, cell)
                r.step(*cell, guarded=guard.face if guard.active else False)
            except FootingLost:
                # Block updates can arrive after the last combat packet.
                # Do not retry corrections or anything already sent.
                pass
            else:
                walked += 1
                route = route[1:]
                continue
        tx, ty, tz = target
        detour = path_to(r, (tx + .5, ty, tz + .5), .01)
        if detour is None:
            route[0] = repair_footing(r, guard, cell)
            continue
        route = detour
        result(f'replanned around a damaged path from {r.pos}')
    guard.remove()
    if target is not None:
        check(r.pos == (target[0] + .5, target[1], target[2] + .5), 'missed patrol target', r.pos, target)
    return walked


def harvest(r):
    """Supplement a long hunt from a second village with its own mature field."""
    check(not any(label == 'harvest' for label, _ in r.stops), 'second field already harvested')
    eat(r, target=15)
    edge = (-4, 93, -30)
    walk(r, edge, patrol=bool(r.pocket.total('SHIELD')))
    if r.pocket.total('SHIELD'):
        clear_worksite(r)
    check(r.pos == (-3.5, 93., -29.5), 'no safe approach to the second field', r.pos)
    r.select()
    before = r.pocket.total('CARROT')
    for z in (-29, -28, -27):
        cell = -4, 93, z
        check(r.block(cell) == 'carrots' and 'age=7' in r.registry.state_string(r.block_state(cell)),
              'missing mature carrot', cell)
        old = r.pocket.total('CARROT')
        r.dig(cell, 'carrots', 0, 2)
        r.step(*cell)
        deadline = time.monotonic() + 4.
        while r.pocket.total('CARROT') == old and time.monotonic() < deadline:
            time.sleep(.05)
            r.pocket.refresh()
        check(r.pocket.total('CARROT') > old, 'missed carrot pickup', cell)
    for z in (-28, -29, -30):
        r.step(-4, 93, z)
    r.pocket.refresh()
    collected = r.pocket.total('CARROT') - before
    check(3 <= collected <= 15, 'unexpected carrot drops', collected)
    r.harvest['CARROT'] += collected
    eat(r, target=19)
    settle(r)
    r.stops.append(('harvest', r.pos))
    result(f'collected {collected} carrots from three mature plants at the second village')


def farm(r):
    from survival_stronghold import FARM
    from survival_route_probe import FARM_OVEN
    eat(r)
    walk(r, FARM, patrol=True)
    r.select()
    prior = {k: r.pocket.total(k) for k in ('WHEAT', 'POTATO', 'WHEAT_SEEDS')}
    for z in (-12, -11, -10):
        r.step(10, 89, z)
    r.step(11, 89, -10)
    for z in (-9, -8):
        pos = (11, 89, z)
        check('age=7' in r.registry.state_string(r.block_state(pos)), 'immature potatoes', pos)
        r.dig(pos, 'potatoes', 0, 2)
        r.step(*pos)
    time.sleep(.6)
    for harvested, z in enumerate((-8, -7, -6), 1):
        pos = (10, 89, z)
        check('age=7' in r.registry.state_string(r.block_state(pos)), 'immature wheat', pos)
        r.dig(pos, 'wheat', 0, 5 if z == -8 else 2)
        r.step(*pos)
        # The deferred drop and pickup delay can outlast a whole row of steps.
        r.wait_for('WHEAT', prior['WHEAT'] + harvested)
    for z in (-7, -8):
        r.step(10, 89, z)
    r.step(11, 89, -8)
    for z in (-9, -10, -11, -12):
        r.step(11, 89, z)
    r.step(10, 89, -12)
    r.step(*FARM)
    potatoes = r.pocket.total('POTATO')
    check(2 <= potatoes <= 10 and not prior['POTATO'], 'missing potato harvest', potatoes)
    for crop, old in prior.items():
        r.harvest[crop] += r.pocket.total(crop) - old
    table = (10, 89, -12)
    r.pocket.craft('CRAFTING_TABLE', 1, OAK_PLANKS=[1, 2, 3, 4])
    r.pocket.close()
    r.place(table, 'crafting_table')
    bench = r.open(table)
    bench.craft('FURNACE', 1, COBBLESTONE=[1, 2, 3, 4, 6, 7, 8, 9])
    bench.craft('BREAD', 1, WHEAT=[1, 2, 3])
    bench.close()
    r.wait_for('BREAD', 1)
    r.place(FARM_OVEN, 'furnace')
    result(f'harvested {potatoes} potatoes and three wheat, crafted a loaf and placed a village oven')
    cook(r, FARM_OVEN, 'POTATO', 'BAKED_POTATO', potatoes)
    eat(r, target=19)
    settle(r)
    r.stops.append(('farm', r.pos))
    result(f'baked {potatoes} potatoes using the remaining oak planks')
