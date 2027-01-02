"""Gather a chest, bank authenticated surplus stacks and revisit the same chest."""

from __future__ import annotations

from collections import Counter

from biome_storage_probe import read_generated_chunk
from survival_route_probe import CACHE, EMPTY, TABLE, Menu, check, item, result


# These are never required as ingredients while exploring the stronghold or the End.
STORABLE = ('QUARTZ', 'GOLD_NUGGET', 'BASALT', 'NETHERRACK', 'NETHER_BRICK_FENCE',
            'WHEAT_SEEDS', 'WOODEN_PICKAXE', 'ROTTEN_FLESH', 'SPIDER_EYE', 'SPRUCE_SAPLING')


def manifest(stacks):
    """Keep slot and wear. Reject duplicate slots, partial matches and hidden metadata."""
    seen, entries = set(), []
    for stack in stacks:
        slot = stack['Slot']
        key = stack['id'].removeprefix('minecraft:').upper()
        count = stack['count']
        components = stack.get('components', {})
        wear = components.get('minecraft:damage', 0)
        check(type(slot) is int and 0 <= slot < 27 and slot not in seen and key in STORABLE
              and stack['id'] == 'minecraft:' + key.lower() and type(count) is int and 1 <= count <= 64
              and components == ({'minecraft:damage': wear} if wear else {})
              and type(wear) is int and (0 <= wear < 59 and count == 1 if key == 'WOODEN_PICKAXE' else wear == 0),
              'invalid or duplicate chest stack', stack)
        seen.add(slot)
        entries.append([slot, key, count, wear])
    return sorted(entries)


def check_deposit(previous, current):
    check(previous and 'cache' not in previous and any(tag == 'farm' for tag, _ in previous['travel']),
          'missing farm or repeated cache')
    deposited = Counter()
    for index, (slot, key, count, wear) in enumerate(current['cache']):
        check(slot == index and key in STORABLE and previous['items'].get(key, 0) <= count
              and count > 0 and wear == previous['damage'].get(key, 0), 'incorrect deposit', slot, key)
        deposited[key] += count
    check(deposited['WOODEN_PICKAXE'] == 1 and deposited['QUARTZ'] and deposited['GOLD_NUGGET']
          and all(deposited[key] == previous['items'].get(key, 0) for key in
                  ('QUARTZ', 'GOLD_NUGGET', 'BASALT', 'NETHERRACK', 'NETHER_BRICK_FENCE', 'WOODEN_PICKAXE'))
          and all(deposited[key] >= previous['items'].get(key, 0) and not current['items'].get(key)
                  for key in STORABLE), 'chest inventory mismatch', deposited)
    check(current['mined'].get('oak_log', 0) == previous['mined'].get('oak_log', 0) + 6
          and current['items']['OAK_PLANKS'] == previous['items'].get('OAK_PLANKS', 0) + 16
          and not current['items'].get('CHEST'), 'incorrect chest recipe or unplaced chest')
    def loaves(row):
        return row['items'].get('BREAD', 0) + row.get('eaten', {}).get('BREAD', 0)
    used = previous['items'].get('WHEAT', 0) - current['items'].get('WHEAT', 0)
    check(used in (0, 3) and 3 * (loaves(current) - loaves(previous)) == used,
          'unaccounted wheat or bread during deposit')


def read_disk(root, expected):
    cx, _, cz = CACHE
    chunk = read_generated_chunk(root / 'world' / 'region', cx >> 4, cz >> 4)
    rows = [row for row in chunk['block_entities'] if tuple(row[axis] for axis in 'xyz') == CACHE]
    check(len(rows) == 1 and rows[0]['id'] == 'minecraft:chest',
          'missing or replaced storage chest', rows)
    actual = manifest(rows[0]['Items'])
    check(actual == expected, 'chest contents changed on disk', actual, expected)


def verify_menu(menu, expected):
    slots = [EMPTY] * 27
    for idx, key, count, wear in expected:
        slots[idx] = (count, item(key), {3: wear} if wear else {})
    check(menu.kind == 2 and menu.cursor == EMPTY and menu.slots[:27] == slots,
          'chest contents changed on wire', menu.slots[:27], slots)


def reopen(r, expected):
    check(r.block(CACHE) == 'chest', 'storage missing at spawn', CACHE, r.block(CACHE))
    menu = r.open(CACHE)
    verify_menu(menu, expected)
    menu.close()
    result(f'reopened chest at {CACHE} with all {len(expected)} stacks, including the worn wooden pick')


def deposit(r):
    from survival_stronghold import eat, health, walk
    from survival_hunt import Encounter
    from survival_supplies import clear_worksite, worksite_targets

    def move(cell):
        walk(r, cell, patrol=bool(r.pocket.total('SHIELD')))

    # A resumed pre-cache world can already contain ten unstackable shields.
    # Use a stick to open the bench and merge a new loaf into the food stack.
    if EMPTY not in r.pocket.slots[9:45]:
        move((39, 67, -14))
        r.pocket.refresh()
        bread = r.pocket.total('BREAD')
        check(0 < bread < 64 and r.pocket.total('WHEAT') == 3 and r.block(TABLE) == 'crafting_table',
              'full inventory and no room to combine wheat', bread, r.pocket.slots)
        r.select('STICK')
        bench = Menu(r.bot, r.interact(TABLE), 12)
        bench.craft('BREAD', 1, WHEAT=[1, 2, 3])
        bench.close()
        r.wait_for('BREAD', bread + 1)
        check(not r.pocket.total('WHEAT') and EMPTY in r.pocket.slots[9:45], 'bread did not free a slot')
        result('freed a slot without discarding supplies by baking the remaining wheat')

    # A separate oak, untouched by the branch for shield supplies.
    move((43, 70, -22))
    lookout = Encounter(r)

    def cut(y, face):
        # Six hand-mined logs take at least eighteen seconds. Check the
        # movement packets between cuts, including enemies following the walk.
        lookout.scan()
        if worksite_targets(lookout)[1][0] <= 8.:
            clear_worksite(r, minimum=1.5)
        if health(r)[1] <= 17:
            eat(r)
        r.pocket.refresh()
        # A log pickup can use the last free slot while the sword is drawn.
        r.select('STICK' if EMPTY not in r.pocket.slots[9:45] else None)
        r.dig((43, y, -23), 'oak_log', 60, face)

    for y in (71, 70):
        cut(y, 3)
    r.step(43, 70, -23)
    for y in range(72, 76):
        cut(y, 0)
    r.wait_for('OAK_LOG', 6)
    move((39, 67, -14))
    if r.pocket.total('SHIELD'):
        clear_worksite(r)
    planks = r.pocket.total('OAK_PLANKS')
    for _ in range(6):
        r.pocket.craft('OAK_PLANKS', 4, OAK_LOG=[1])
    r.pocket.close()
    bench = r.open(TABLE)
    bench.craft('CHEST', 1, OAK_PLANKS=[1, 2, 3, 4, 6, 7, 8, 9])
    bench.close()
    r.wait_for('CHEST', 1)
    r.wait_for('OAK_PLANKS', planks + 16)
    r.place(CACHE, 'chest')
    menu = r.open(CACHE)
    verify_menu(menu, [])
    expected = []
    totals = Counter()
    for key in STORABLE:
        while menu.total(key):
            source = menu.slot(key)
            count, _, components = menu.slots[source]
            menu.click(source, mode=1)
            expected.append([len(expected), key, count, components.get(3, 0)])
            totals[key] += count
            check(menu.slots[source] == EMPTY, 'stack not banked', key, source)
            verify_menu(menu, expected)
    check(totals['WOODEN_PICKAXE'] == 1 and totals['QUARTZ'] and totals['GOLD_NUGGET'],
          'missing tools or Nether harvest', totals)
    menu.close()
    r.pocket.refresh()
    check(not any(r.pocket.total(key) for key in totals), 'deposited stacks still carried', totals)
    reopen(r, expected)
    r.cache = expected
    r.stops.append(('cache', r.pos))
    result(f'crafted and placed one chest, banked {sum(totals.values())} items in {len(expected)} slots')
