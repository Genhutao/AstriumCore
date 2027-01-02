"""Optional iron armor from two branches of the first survival mine."""

from __future__ import annotations

from collections import Counter
import math
import struct
import time

import functional_probe as fp
from survival_route_probe import AIR, EMPTY, OVEN, TABLE, check, click_raw, item, result

# Geometry only. The client has to see every face, clear headroom, check
# the floor, pay the tool wear and receive all of the drops before leaving.
EAST = (
    (47, 60, -20), (47, 59, -19), (46, 58, -19),
    (45, 57, -19), (45, 56, -20), (46, 56, -20),
    (45, 56, -20), (45, 57, -19), (46, 58, -19),
    (46, 57, -18), (46, 56, -17), (45, 55, -17), (45, 54, -16),
    (46, 53, -16), (47, 53, -16), (47, 52, -15), (48, 51, -15),
    (48, 51, -16), (48, 51, -17), (47, 51, -17), (48, 51, -17),
    (48, 51, -18), (48, 51, -19), (48, 51, -20), (48, 51, -21),
    (49, 51, -21), (50, 51, -21), (50, 51, -20), (50, 52, -19),
    (50, 53, -18), (49, 54, -18),
)
NORTH = (
    (44, 61, -26), (44, 61, -27), (44, 61, -28),
    (45, 61, -28), (44, 61, -28), (44, 61, -29), (44, 61, -30),
    (44, 61, -31), (44, 60, -32), (45, 59, -32), (45, 58, -33),
    (45, 58, -34),
)
GALLERY = (
    NORTH[-1], (44, 58, -34), (43, 58, -34), (43, 57, -35),
    (43, 57, -36), (42, 58, -36), (41, 58, -36), (41, 59, -37),
    (41, 59, -38), (41, 59, -37), (42, 59, -37), (43, 59, -37),
)
LOWER = (
    NORTH[-1], (45, 57, -35), (45, 56, -36), (45, 55, -37),
    (46, 54, -37), (47, 53, -37), (47, 52, -36),
)
WEST = (
    (40, 61, -20), (40, 61, -21), (39, 60, -21), (39, 59, -22),
    (39, 58, -23), (39, 57, -24), (40, 56, -24), (41, 55, -24),
    (41, 54, -23), (41, 53, -22), (40, 52, -22), (40, 52, -21),
    (39, 51, -21), (39, 50, -22), (39, 49, -23), (38, 48, -23),
    (38, 47, -24), (38, 46, -25), (39, 46, -25), (39, 46, -24),
    (39, 46, -25), (38, 46, -25), (38, 47, -26), (38, 48, -27),
    (37, 48, -27), (38, 48, -27), (38, 47, -28), (38, 46, -29),
    (39, 45, -29), (40, 45, -29), (40, 46, -30), (40, 47, -31),
    (40, 48, -32), (40, 49, -33), (40, 50, -34), (40, 50, -35), (41, 50, -35),
)
CEILING = {(45, 61, -28), (43, 59, -37)}
FACES = {(1, 0): 4, (-1, 0): 5, (0, 1): 2, (0, -1): 3}
TICKS = {'stone': 12, 'iron_ore': 23, 'coal_ore': 23}


def expedition(stock=False):
    """Retrace each side passage and walk back to the original stairs."""
    if stock:
        return WEST + WEST[-2::-1] + ((40, 61, -19),)
    cross = ((40, 61, -20),) + tuple((x, 61, -21) for x in range(40, 45))
    east = tuple((x, 61, -21) for x in range(45, 48)) + EAST
    north = tuple((44, 61, z) for z in range(-22, -26, -1)) + NORTH
    return (cross + east + east[-2::-1] + (cross[-1],) + north +
            GALLERY[1:] + GALLERY[-2::-1] + LOWER[1:] + LOWER[-2::-1] +
            north[-2::-1] + cross[::-1] + ((40, 61, -19),))


def starting_wear(stops, mined):
    """Account for every paid pick use before the shield mine."""
    # The iron branch spends 132 durability across two picks. Optional
    # two-high cover before a foray is mined back with the same tool.
    after_iron = 45 + int(any(label == 'armor' for label, _ in stops))
    return after_iron + sum(mined.get(block, 0) for block in (
        'basalt', 'blackstone', 'netherrack', 'nether_quartz_ore',
        'nether_gold_ore', 'nether_brick_fence', 'cobblestone'))


def switch_after_stop(r, cell, kind, face):
    """Reproduce the original stock-branch race with a real hotbar change."""
    r.pocket.refresh()
    pick = r.hot
    pick_id = item('STONE_PICKAXE')
    check(r.pocket.slots[pick + 36] == (1, pick_id, {3: 118}), 'expected original worn pick')
    target = next((i for i in range(9) if r.pocket.slots[36 + i][1]
                   in (item('SHIELD'), item('STONE_SWORD'))), None)
    check(target is not None, 'need shield or sword in a different slot')
    other = r.pocket.slots[target + 36]

    mark = None

    def select_now():
        nonlocal mark
        # Send both actions before observing any block or inventory result.
        mark = len(r.bot.packets)
        r.bot.send(0x34, struct.pack('>h', target))
        r.hot = target

    r.dig(cell, kind, TICKS[kind], face, after_stop=select_now)
    deadline = time.monotonic() + 2.
    while True:
        r.check_alive()
        r.pocket.refresh()
        actual = r.pocket.slots[pick + 36]
        if actual == (1, pick_id, {3: 119}):
            break
        check(time.monotonic() < deadline, 'wrong wear after rapid switch', cell, pick, actual)
        time.sleep(.02)
    # Leave the new selection in place past the delayed break callback.
    # A stale clientbound selection can undo the change on a real client.
    time.sleep(.15)
    r.check_alive()
    r.pocket.refresh()
    updates = [fp.read_vi(body)[0] for pid, body, _ in r.bot.packets[mark:] if pid == 0x67]
    check(all(value == target for value in updates), 'stale server held slot after switching', target, updates)
    check(r.hot == target and other == r.pocket.slots[target + 36], 'wrong item damaged', other)
    r.switched_pick = dict(block=cell, original=pick, selected=target, before=118, after=119,
                           server_held_updates=updates)
    r.select('STONE_PICKAXE', wear=119)
    result(f'rapid switch after STOP at {cell}, original slot {pick} paid wear 118 -> 119, slot {target} intact')


def guard_mine(r, start, hp):
    """Stop the pick before engaging a pursuer that got past the plug."""
    end = len(r.bot.packets)
    hurt = False
    for pid, raw, _ in r.bot.packets[start:end]:
        if pid == 0x66:
            value, = struct.unpack_from('>f', raw)
            hurt |= value < hp
            hp = value
    if hurt:
        from survival_stronghold import health
        from survival_supplies import clear_worksite
        mark = r.pos
        # The block update may precede the main-thread tool settlement.
        # Keep the pick equipped until its paid wear is visible on the wire.
        until = time.monotonic() + 2.
        while True:
            r.check_alive()
            r.pocket.refresh()
            if any(key == item('STONE_PICKAXE') and patch.get(3, 0) == r.stone_wear
                   for _, key, patch in r.pocket.slots[9:45]):
                break
            check(time.monotonic() < until, 'unsettled pick before combat', mark, r.stone_wear)
            time.sleep(.02)
        clear_worksite(r, minimum=2.)
        check(r.pos == mark, 'lost footing in the mine', mark, r.pos)
        r.select('STONE_PICKAXE', wear=r.stone_wear)
        r.check_alive()
        return len(r.bot.packets), health(r)[0]
    return end, hp


def extract(r, *, stock=False):
    from survival_supplies import clear_worksite
    if r.pocket.total('SHIELD'):
        clear_worksite(r)
    original = r.stone_wear
    expected_wear = starting_wear(r.stops, r.breaks) if stock else 45
    check(r.pos == (39.5, 67., -13.5) and r.pocket.total('STONE_PICKAXE') == 1
          and r.tool_wear('STONE_PICKAXE') == original == expected_wear < 131,
          'unexpected starting tool', r.pos, original, expected_wear)
    expected = (Counter(stone=81, iron_ore=6, coal_ore=1) if stock else
                Counter(stone=115, iron_ore=15, coal_ore=2))
    stone = r.pocket.total('COBBLESTONE')
    sticks = r.pocket.total('STICK')
    bench = r.open(TABLE)
    bench.craft('STONE_PICKAXE', 1, COBBLESTONE=[1, 2, 3], STICK=[5, 8])
    bench.close()
    r.wait_for('STONE_PICKAXE', 2)
    r.wait_for('COBBLESTONE', stone - 3)
    r.wait_for('STICK', sticks - 2)
    if stock:
        # Crafting takes long enough for a pursuer to reach the bench even
        # when it was safe to open. Clear the stairs before entering them.
        clear_worksite(r, minimum=3.)
    from survival_stronghold import health
    observation = len(r.bot.packets), health(r)[0]
    r.select('STONE_PICKAXE', wear=r.stone_wear)
    r.descend()
    mined = Counter()

    def dig(cell, face):
        nonlocal observation
        observation = guard_mine(r, *observation)
        kind = r.block(cell)
        if kind in AIR:
            return
        check(kind in TICKS, 'unexpected mine block', cell, kind)
        if stock and getattr(r, 'rapid_pick_switch', False) and r.stone_wear == 118:
            switch_after_stop(r, cell, kind, face)
        else:
            r.dig(cell, kind, TICKS[kind], face)
        mined[kind] += 1
        r.stone_wear += 1
        if r.stone_wear == 131:
            r.wait_for('STONE_PICKAXE', 1)
            check(r.pocket.slots[36 + r.hot] == EMPTY, 'broken pick not removed')
            r.stone_wear = 0
            r.select('STONE_PICKAXE', wear=0)
            result('broke the original stone pick and selected the crafted replacement')

    plug = (40, 61, -20)
    dirt = r.pocket.total('DIRT')
    for step, (x, y, z) in enumerate(expedition(stock)):
        a, b, c = map(math.floor, r.pos)
        face = FACES[x - a, z - c]
        returning = stock and (x, y, z) == plug and step > 1
        if returning:
            r.select()
            r.dig(plug, 'dirt', 15, face)
        if y > b:
            dig((a, b + 2, c), 0)
        for h in range(max(b, y) + 1, y - 1, -1):
            dig((x, h, z), face if h >= b else 1)
        r.step(x, y, z)
        if stock and step == 1:
            check(r.block((40, 63, -20)) not in AIR and dirt > 0, 'mine entrance cannot be sealed')
            r.place(plug, 'dirt')
            r.select('STONE_PICKAXE', wear=r.stone_wear)
            result('sealed the two-high mine entrance with one block of carried dirt')
        elif returning:
            r.wait_for('DIRT', dirt)
            r.select('STONE_PICKAXE', wear=r.stone_wear)
            result('reopened the mine and recovered the original dirt block')
        if (x, y, z) in CEILING:
            dig((x, y + 2, z), 0)
        if (x, y, z) in (EAST[-1], GALLERY[-1], LOWER[-1], WEST[-1]):
            r.wait_for('RAW_IRON', mined['iron_ore'])
            result(f'walked to {r.pos}, picked up {mined["iron_ore"]} raw iron')
    check(mined == expected, 'supply mine changed', mined)
    r.wait_for('COAL', expected['coal_ore'])
    r.wait_for('COBBLESTONE', stone - 3 + mined['stone'])
    check(r.tool_wear('STONE_PICKAXE') == r.stone_wear == original + sum(mined.values()) - 131,
          'replacement pick wear')
    r.ascend()
    r.stops.append(('stock' if stock else 'iron', r.pos))
    result(f'returned with {mined["iron_ore"]} raw iron, {mined["coal_ore"]} coal and the replacement pick')


def stock_logs(planks, sticks, cached):
    """Leave 36 planks for shields and four for the stronghold bench."""
    # Cutting the oak for the storage chest can flood the low western
    # approach. With its spare boards, one nearby trunk normally suffices.
    # Otherwise use the dry eastern grove instead of crossing moving water.
    if not cached:
        return 9
    return 5 if planks + 20 - (2 if sticks < 4 else 0) >= 40 else 11


def check_stock_logs(previous, current):
    before = previous['items']
    sticks = before.get('STICK', 0)
    planks = before.get('OAK_PLANKS', 0)
    logs = stock_logs(planks, sticks, 'cache' in previous)
    crafted = int(sticks < 4)
    check(current['mined']['oak_log'] == previous['mined']['oak_log'] + logs and
          current['items']['OAK_PLANKS'] == planks + 4 * logs - 2 * crafted and
          current['items']['STICK'] == sticks + 4 * crafted - 2,
          'incorrect shield wood harvest, stick or plank balance', logs)


def restock(r):
    """Replenish after a long hunt without reusing either depleted armor branch."""
    from survival_stronghold import eat, walk

    def move(cell):
        walk(r, cell, patrol=bool(r.pocket.total('SHIELD')))

    eat(r, target=17)
    target = stock_logs(r.pocket.total('OAK_PLANKS'), r.pocket.total('STICK'),
                        any(label == 'cache' for label, _ in r.stops))
    trees = [(45, 68, -20, 5, (44, 68, -20), 4)]
    if target == 9:
        trees.append((40, 71, -23, 4, (40, 71, -22), 3))
    elif target == 11:
        trees.append((55, 71, -27, 6, (54, 71, -27), 4))
    logs = 0
    for x, y, z, height, approach, face in trees:
        move(approach)
        r.select()
        for h in (y + 1, y):
            r.dig((x, h, z), 'oak_log', 60, face)
        r.step(x, y, z)
        for h in range(y + 2, y + height):
            r.dig((x, h, z), 'oak_log', 60, 0)
        logs += height
        r.wait_for('OAK_LOG', logs)
    from survival_hunt import Encounter
    from survival_supplies import clear_worksite
    # An approaching creeper can demolish both the oven and the first
    # staircase. Meet hostiles in the clearing before walking to the bench.
    clearing = (44, 67, -18)
    if (r.block((44, 66, -18)) in ('grass_block', 'dirt')
            and r.block(clearing) in AIR + ('short_grass',) and r.block((44, 68, -18)) in AIR):
        move(clearing)
        fight = Encounter(r)
        fight.scan()
        if any(fight.nearest(kind)[0] <= 18. for kind in (32, 115, 124, 150)):
            result('defending the clearing away from the furnace and mine')
            clear_worksite(r, minimum=9.)
            eat(r, target=16)
    move((39, 67, -14))
    clear_worksite(r, minimum=2.5)
    planks = r.pocket.total('OAK_PLANKS')
    for _ in range(logs):
        r.pocket.craft('OAK_PLANKS', 4, OAK_LOG=[1])
    stick_cost = 0
    if r.pocket.total('STICK') < 4:
        r.pocket.craft('STICK', 4, OAK_PLANKS=[1, 3])
        stick_cost = 2
    r.pocket.close()
    check(logs == target, 'wrong oak harvest', logs, target)
    r.wait_for('OAK_PLANKS', planks + 4 * logs - stick_cost)
    result(f'gathered {logs} new logs for shield supplies')
    extract(r, stock=True)


def equip(r, key, target):
    """Quick-move in window zero and verify both the source and the equipment slot."""
    pocket = r.pocket
    pocket.refresh()
    source = pocket.slot(key)
    check(pocket.slots[target] == pocket.cursor == EMPTY and pocket.slots[source] == (1, item(key), {}),
          'unexpected armor source or destination', source, target, pocket.slots)
    start = len(r.bot.packets)
    click_raw(r.bot, 0, pocket.state, source, 0, 1)
    reply = r.bot.wait_packet(lambda p: p[0] == 0x5e or
                              (p[0] == 0x12 and fp.read_vi(p[1])[0] == 0), 6, start)
    pocket.refresh()
    check(reply and pocket.slots[source] == pocket.cursor == EMPTY
          and pocket.slots[target] == (1, item(key), {}) and not pocket.total(key),
          'armor quick-move failed', key, source, target, pocket.slots)


def smith(r):
    from survival_supplies import cook
    check(r.pos == (39.5, 67., -13.5) and r.pocket.total('IRON_INGOT') == 1
          and r.pocket.total('COAL') == 2 and r.pocket.total('RAW_IRON') == 15,
          'missing ore, fuel or reserved iron')
    cook(r, OVEN, 'RAW_IRON', 'IRON_INGOT', 15, coal=True)
    result('smelted fifteen ore with two coal and kept the first ingot')
    bench = r.open(TABLE)
    bench.craft('IRON_CHESTPLATE', 1, IRON_INGOT=[1, 3, 4, 5, 6, 7, 8, 9])
    bench.craft('IRON_LEGGINGS', 1, IRON_INGOT=[1, 2, 3, 4, 6, 7, 9])
    bench.close()
    r.wait_for('IRON_INGOT', 1)
    equip(r, 'IRON_CHESTPLATE', 6)
    equip(r, 'IRON_LEGGINGS', 7)
    r.stops.append(('armor', r.pos))
    result('crafted and equipped iron chestplate and leggings, one ingot remains for the portal')


def shields(r):
    """Use the second harvest to replace worn gear while preserving every old shield."""
    from survival_supplies import cook
    check(r.pos == (39.5, 67., -13.5) and r.pocket.total('RAW_IRON') == 6 and
          r.pocket.total('COAL') == 1 and r.pocket.total('OAK_PLANKS') >= 36,
          'missing shield supplies', r.pos)
    iron = r.pocket.total('IRON_INGOT')
    cook(r, OVEN, 'RAW_IRON', 'IRON_INGOT', 6, coal=True)

    def shield_wear():
        return Counter(meta.get(3, 0) for n, k, meta in r.pocket.slots[9:45]
                       if n == 1 and k == item('SHIELD'))

    # A creeper can remove the original table while the iron cooks. The
    # village oven trip already left a real second bench in that world.
    # Keep all four remaining planks for the stronghold if we need it.
    table = TABLE
    if r.block(TABLE) != 'crafting_table':
        from survival_stronghold import FARM, walk
        from survival_supplies import clear_worksite
        check(any(label == 'farm' for label, _ in r.stops), 'no previously built farm bench')
        walk(r, FARM, patrol=bool(r.pocket.total('SHIELD')))
        clear_worksite(r)
        table = (FARM[0], FARM[1], FARM[2] + 1)
        check(r.block(table) == 'crafting_table', 'neither workbench survived', table)
        result('returned to the village workbench after losing the spawn bench')
    planks = r.pocket.total('OAK_PLANKS')
    worn = shield_wear()
    bench = r.open(table)
    for _ in range(6):
        bench.craft('SHIELD', 1, OAK_PLANKS=[1, 3, 4, 5, 6, 8], IRON_INGOT=[2])
    bench.close()
    r.wait_for('SHIELD', sum(worn.values()) + 6)
    r.wait_for('IRON_INGOT', iron)
    r.wait_for('OAK_PLANKS', planks - 36)
    check(shield_wear() == worn + Counter({0: 6}), 'worn shields lost or repaired in crafting')
    r.stops.append(('shields', r.pos))
    result('smelted six iron, crafted six shields and preserved every old shield')
