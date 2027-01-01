"""Batch crafting, carrying, byproducts and rollback over real PLAY and Paper inventory writes."""
from collections import Counter
import json
from pathlib import Path
import functional_probe as fp
from enchanting_probe import click_raw
from grindstone_probe import content, EMPTY
from paper_probe_host import arguments, command, compile_plugin, server, stage
from persistent_api_probe import profile

OWNER = 'GridOwner'
POS = (2, 221, 2)
checks = 0


def check(ok, *why):
    global checks
    checks += 1
    if not ok:
        raise AssertionError(why)
    return ok


def stack(name, count=1, patch=None):
    return count, fp.item_id(name), patch or {}


def seed(bot, *specs, action='reset'):
    command(bot, '/craftprobe ' + ' '.join([action, *specs]), 'CRAFT ' + action + ' ok')


def verify_disk(out, bot, expected):
    seed(bot, action='save')
    rows = profile(out, OWNER)['Inventory']
    actual = Counter()
    for row in rows:
        actual[row['id'].removeprefix('minecraft:')] += row['count']
    check(actual == expected, 'persisted totals', expected, rows)
    check(len({row['Slot'] for row in rows}) == len(rows), 'duplicate slot', rows)


class Table:
    def __init__(self, bot, sequence):
        self.bot = bot
        start = len(bot.packets)
        bot.use_item_on(*POS, 1, sequence)
        body = self.packet(start, 0x39, 'open')
        self.window, off = fp.read_vi(body)
        check(fp.read_vi(body, off)[0] == 12, 'wrong menu')
        self.sync(start)
        check(self.slots[:10] == [EMPTY] * 10 and self.cursor == EMPTY, 'stale menu')

    def packet(self, start, pid, what):
        reply = self.bot.wait_packet(lambda p: p[0] == pid and
            (pid == 0x39 or fp.read_vi(p[1])[0] == self.window), 12, start)
        return check(reply, what, self.bot.error)[1]

    def sync(self, start):
        _, self.state, self.slots, self.cursor = content(self.packet(start, 0x12, 'inventory'))
        check(len(self.slots) == 46, 'layout', self.slots)

    def click(self, slot, button=0, mode=0, state=None):
        start = len(self.bot.packets)
        click_raw(self.bot, self.window, self.state if state is None else state, slot, button, mode)
        self.sync(start)

    def unchanged(self, *args, **kwargs):
        before = (self.slots, self.cursor)
        self.click(*args, **kwargs)
        check(before == (self.slots, self.cursor), 'partial commit', before, self.slots, self.cursor)

    def grid(self, *indices):
        for hotbar, slot in enumerate(indices):
            item = self.slots[37 + hotbar]
            check(item != EMPTY, 'missing hotbar input', hotbar, self.slots)
            self.click(slot, hotbar, 2)
            check(self.slots[slot] == item and self.slots[37 + hotbar] == self.cursor == EMPTY,
                  'hotbar swap', slot, self.slots, self.cursor)

    def total(self, key):
        item = fp.item_id(key)
        return sum(n for n, kind, patch in self.slots[10:] if kind == item)

    def close(self):
        self.bot.container_close(self.window)
        command(self.bot, '/list', OWNER)


def workbench(out, bot):
    seed(bot, '0=OAK_LOG:17')
    table = Table(bot, 1)
    original = table.state
    table.click(37, mode=1)
    planks = stack('OAK_PLANKS', 4)
    check(table.slots[1] == stack('OAK_LOG', 17) and table.slots[0] == planks, 'preview')
    table.unchanged(0, mode=1, state=original)
    table.click(0, mode=1)
    check(table.slots[:10] == [EMPTY] * 10 and table.cursor == EMPTY, 'batch inputs')
    check(table.slots[45] == stack('OAK_PLANKS', 64) and table.slots[44] == planks and
          table.total('OAK_PLANKS') == 68, 'reverse batch', table.slots)
    table.unchanged(0, mode=1)
    table.close()
    verify_disk(out, bot, {'oak_planks': 68})
    print('PASS 17 batches, stale click, full stacks and save', flush=True)

    seed(bot, '0=OAK_LOG:6', '2=STONE:9', '3=OAK_PLANKS:54')
    table = Table(bot, 2)
    table.grid(9)
    table.unchanged(0, 2, 2)
    table.click(0, 1, 2)
    check(table.slots[38] == planks and table.slots[9] == stack('OAK_LOG', 5), 'hotbar output')
    table.click(0, 1)
    check(table.cursor == planks and table.slots[9] == stack('OAK_LOG', 4), 'whole right click')
    table.click(0)
    check(table.cursor == stack('OAK_PLANKS', 8) and table.slots[9] == stack('OAK_LOG', 3),
          'merge on cursor')
    table.click(40)
    check(table.slots[40] == stack('OAK_PLANKS', 62) and table.cursor == EMPTY, 'deposit')
    table.click(40)
    table.unchanged(0, 1)
    table.click(40)
    table.click(39)
    table.unchanged(0)
    table.close()
    verify_disk(out, bot, {'oak_log': 3, 'oak_planks': 66, 'stone': 9})
    print('PASS whole result, hotbar, cursor capacity and close', flush=True)

    seed(bot, '0=OAK_LOG:12')
    table = Table(bot, 3)
    table.grid(5)
    seed(bot, '0=OAK_PLANKS:58', action='pack')
    table.click(0, mode=1)
    check(table.total('OAK_PLANKS') == 62 and table.total('STONE') == 35 * 64 and
          table.slots[5] == stack('OAK_LOG', 11) and table.slots[0] == planks,
          'partial second batch', table.slots)
    table.unchanged(0, mode=1)
    seed(bot, '0=OAK_PLANKS:64', action='edit')
    table.click(0, mode=1)
    check(table.slots[5] == stack('OAK_LOG', 11) and table.total('OAK_PLANKS') == 64, 'full')
    seed(bot, action='reset')
    table.close()
    verify_disk(out, bot, {'oak_log': 11})
    print('PASS partial and full inventory preserve ingredients', flush=True)

    ingredients = ['MILK_BUCKET'] * 3 + ['SUGAR', 'EGG', 'SUGAR'] + ['WHEAT'] * 3
    seed(bot, *(f'{i}={name}:1' for i, name in enumerate(ingredients)))
    table = Table(bot, 4)
    table.grid(*range(1, 10))
    check(table.slots[0] == stack('CAKE'), 'cake', table.slots)
    table.click(0)
    check(table.cursor == stack('CAKE') and table.slots[:10] == [EMPTY] + [stack('BUCKET')] * 3 +
          [EMPTY] * 6, 'milk remainders', table.slots, table.cursor)
    verify_disk(out, bot, {'cake': 1, 'bucket': 3})
    table.close()
    verify_disk(out, bot, {'cake': 1, 'bucket': 3})
    print('PASS cake, cursor, three empty buckets and grid checkpoint', flush=True)

    seed(bot, *(f'{i}=HONEY_BOTTLE:2' for i in range(4)))
    table = Table(bot, 5)
    table.grid(5, 6, 8, 9)
    check(table.slots[0] == stack('HONEY_BLOCK'), 'honey preview', table.slots)
    seed(bot, '0=HONEY_BLOCK:62', action='pack')
    table.click(0, mode=1)
    check(table.total('HONEY_BLOCK') == 62 and not table.total('GLASS_BOTTLE') and
          table.slots[:10].count(stack('HONEY_BOTTLE', 2)) == 4, 'no room for glass', table.slots)
    seed(bot, action='reset')
    table.click(0, mode=1)
    check(table.total('HONEY_BLOCK') == 2 and table.total('GLASS_BOTTLE') == 4 and
          table.slots[:10].count(stack('GLASS_BOTTLE')) == 4 and table.slots[0] == EMPTY,
          'bottle distribution', table.slots)
    table.close()
    verify_disk(out, bot, {'honey_block': 2, 'glass_bottle': 8})
    print('PASS remainder rollback, stacked ingredients, grid and inventory glass', flush=True)

    seed(bot, '0=DIAMOND_SWORD:1:53', '1=OAK_LOG:3')
    table = Table(bot, 6)
    table.grid(1, 2)
    table.click(1)
    check(table.cursor == stack('DIAMOND_SWORD', 1, {3: 53}) and table.slots[0] == planks,
          'component preservation', table.slots, table.cursor)
    start = len(bot.packets)
    command(bot, '/setblock 2 221 2 air', 'Changed the block')
    table.packet(start, 0x11, 'forced close')
    verify_disk(out, bot, {'oak_log': 3, 'diamond_sword': 1})
    sword = next(row for row in profile(out, OWNER)['Inventory'] if row['id'] == 'minecraft:diamond_sword')
    check(sword['components']['minecraft:damage'] == 53, 'lost sword damage', sword)
    print('PASS broken table, grid, cursor metadata and unpaid preview', flush=True)


class PlayerMenu(Table):
    def __init__(self, bot):
        self.bot = bot
        self.window = 0
        # Request an authoritative snapshot independent of preceding per-slot updates.
        self.click(0, state=0x7fff)
        check(self.slots[:5] == [EMPTY] * 5 and self.cursor == EMPTY, 'stale pocket')

    def grid(self, *indices):
        for hotbar, slot in enumerate(indices):
            item = self.slots[36 + hotbar]
            check(item != EMPTY, 'missing pocket input', hotbar)
            self.click(slot, hotbar, 2)
            check(self.slots[slot] == item and self.slots[36 + hotbar] == self.cursor == EMPTY,
                  'pocket hotbar', slot, self.slots, self.cursor)

    def refresh(self):
        before = (self.slots, self.cursor)
        start = len(self.bot.packets)
        seed(self.bot, action='sync')
        self.sync(start)
        check(before == (self.slots, self.cursor), 'plugin refresh', before, self.slots, self.cursor)


def patch_updates(bot):
    """Same ID and quantity, changed patch; 0x14 takes the menu slot, not the local index."""
    import struct

    def locate(packet, slot):
        if packet[0] != 0x14:
            return False
        window, off = fp.read_vi(packet[1])
        _, off = fp.read_vi(packet[1], off)
        return window == 0 and struct.unpack_from('>h', packet[1], off)[0] == slot

    def require_slot(start, slot, expected):
        result = bot.wait_packet(lambda p: locate(p, slot), 7, start)
        check(result, 'missing component delta', slot, expected)
        _, offset = fp.read_vi(result[1])
        _, offset = fp.read_vi(result[1], offset)
        # Reuse the component decoder with a one-slot envelope and an empty cursor.
        _, _, slots, cursor = content(b'\x00\x00\x01' + result[1][offset + 2:] + b'\0')
        check(slots == [expected] and cursor == EMPTY, 'wrong slot patch', slot, slots)

    start = len(bot.packets)
    seed(bot, '0=DIAMOND_SWORD:1:31', '9=IRON_SWORD:1:72', '40=STONE_SWORD:1:13')
    require_slot(start, 36, stack('DIAMOND_SWORD', 1, {3: 31}))
    require_slot(start, 9, stack('IRON_SWORD', 1, {3: 72}))
    require_slot(start, 45, stack('STONE_SWORD', 1, {3: 13}))
    start = len(bot.packets)
    seed(bot, '43', action='retag')
    require_slot(start, 36, stack('DIAMOND_SWORD', 1, {3: 43}))
    command(bot, '/list', OWNER)
    command(bot, '/list', OWNER)
    check(sum(locate(packet, 36) for packet in bot.packets[start:]) == 1, 'repeated unchanged delta')
    start = len(bot.packets)
    seed(bot, '0=DIAMOND_SWORD:1', action='edit')
    require_slot(start, 36, stack('DIAMOND_SWORD'))
    start = len(bot.packets)
    seed(bot, '0=DIAMOND_SWORD:1:31', action='edit')
    require_slot(start, 36, stack('DIAMOND_SWORD', 1, {3: 31}))
    print('PASS addressed hotbar, inventory and offhand patches, alias updates and component removal',
          flush=True)


def inventory(out, bot):
    seed(bot, '0=OAK_PLANKS:4', '1=BIRCH_PLANKS:3', '2=DIAMOND_SWORD:1:47')
    grid = PlayerMenu(bot)
    grid.grid(2, 4)
    check(grid.slots[0] == stack('STICK', 4), '2x2 vertical tag recipe', grid.slots)
    grid.refresh()
    state = grid.state
    grid.click(0, 1)
    check(grid.cursor == stack('STICK', 4) and grid.slots[2] == stack('OAK_PLANKS', 3) and
          grid.slots[4] == stack('BIRCH_PLANKS', 2), 'pocket take', grid.slots, grid.cursor)
    grid.unchanged(0, state=state)
    grid.refresh()
    grid.click(9)
    grid.click(0, mode=1)
    check(grid.slots[:5] == [stack('OAK_BUTTON'), EMPTY, stack('OAK_PLANKS'), EMPTY, EMPTY] and
          grid.slots[9] == stack('STICK', 12) and grid.cursor == EMPTY, 'pocket batch', grid.slots)
    grid.click(38)
    check(grid.cursor == stack('DIAMOND_SWORD', 1, {3: 47}), 'pocket cursor', grid.cursor)
    grid.refresh()
    verify_disk(out, bot, {'oak_planks': 1, 'stick': 12, 'diamond_sword': 1})
    grid.close()
    verify_disk(out, bot, {'oak_planks': 1, 'stick': 12, 'diamond_sword': 1})
    print('PASS pocket shaped recipe, partial input, slot 9, cursor, stale and Bukkit refresh', flush=True)

    seed(bot, *(f'{i}=HONEY_BOTTLE:3' for i in range(4)))
    grid = PlayerMenu(bot)
    grid.grid(1, 2, 3, 4)
    check(grid.slots[0] == stack('HONEY_BLOCK'), 'pocket 2x2')
    grid.click(0, mode=1)
    check(grid.slots[:5] == [EMPTY] + [stack('GLASS_BOTTLE')] * 4 and
          grid.slots[44] == stack('HONEY_BLOCK', 3) and grid.slots[45] == EMPTY and
          grid.slots[36] == stack('GLASS_BOTTLE', 8), 'pocket remainder', grid.slots)
    # No cursor: closing must still settle the four unpaid grid slots.
    grid.close()
    verify_disk(out, bot, {'honey_block': 3, 'glass_bottle': 12})
    print('PASS pocket batch, byproducts, offhand exclusion and empty-cursor close', flush=True)

    seed(bot, '0=DIAMOND_SWORD:1:71', '1=OAK_LOG:2')
    grid = PlayerMenu(bot)
    grid.grid(1, 2)
    grid.refresh()
    grid.click(1)
    check(grid.slots[0] == stack('OAK_PLANKS', 4) and
          grid.cursor == stack('DIAMOND_SWORD', 1, {3: 71}), '2x2 preview', grid.slots)
    table = Table(bot, 7)
    check(table.total('DIAMOND_SWORD') == 1 and table.total('OAK_LOG') == 2 and
          not table.total('OAK_PLANKS') and table.cursor == EMPTY and
          table.slots.count(stack('DIAMOND_SWORD', 1, {3: 71})) == 1,
          'pocket to workbench', table.slots)
    table.close()
    verify_disk(out, bot, {'diamond_sword': 1, 'oak_log': 2})
    print('PASS pocket -> workbench ownership, metadata and preview exclusion', flush=True)


def transmute(out, bot):
    seed(bot, '0=BLUE_DYE:2', '1=RED_SHULKER_BOX:1:r17')
    grid = PlayerMenu(bot)
    grid.grid(1, 4)
    blue = stack('BLUE_SHULKER_BOX', 1, {19: 17})
    check(grid.slots[0] == blue, 'shulker preview', grid.slots)
    grid.click(0, mode=1)
    check(grid.slots[44] == blue and grid.slots[:5] == [EMPTY, stack('BLUE_DYE'), EMPTY, EMPTY, EMPTY],
          'shulker inheritance', grid.slots)
    grid.click(4, 8, 2)
    check(grid.slots[0] == EMPTY and grid.slots[4] == blue, 'identity transform', grid.slots)
    grid.unchanged(0)
    grid.close()
    verify_disk(out, bot, {'blue_dye': 1, 'blue_shulker_box': 1})
    box = next(row for row in profile(out, OWNER)['Inventory'] if row['id'] == 'minecraft:blue_shulker_box')
    check(box['components']['minecraft:repair_cost'] == 17, 'disk inheritance', box)
    seed(bot, '0=BUNDLE:1:r23', '1=ORANGE_DYE:1')
    table = Table(bot, 9)
    table.grid(4, 8)
    result = stack('ORANGE_BUNDLE', 1, {19: 23})
    check(table.slots[0] == result, 'bundle preview', table.slots)
    table.click(0, 1)
    check(table.cursor == result and table.slots[:10] == [EMPTY] * 10,
          'bundle right take', table.slots, table.cursor)
    table.click(38)
    check(table.slots[38] == result and table.cursor == EMPTY, 'bundle move', table.slots)
    table.close()
    verify_disk(out, bot, {'orange_bundle': 1})
    print('PASS shulker and bundle transmute in both orders, inherited component and identity rejection',
          flush=True)


# 1.21.11 recipe results, checked independently against the bytes sent to the client.
STEW = [
    ('ALLIUM', 'fire_resistance', 11, 60), ('AZURE_BLUET', 'blindness', 14, 220),
    ('BLUE_ORCHID', 'saturation', 22, 7), ('CLOSED_EYEBLOSSOM', 'nausea', 8, 140),
    ('CORNFLOWER', 'jump_boost', 7, 100), ('DANDELION', 'saturation', 22, 7),
    ('LILY_OF_THE_VALLEY', 'poison', 18, 220), ('OPEN_EYEBLOSSOM', 'blindness', 14, 220),
    ('ORANGE_TULIP', 'weakness', 17, 140), ('OXEYE_DAISY', 'regeneration', 9, 140),
    ('PINK_TULIP', 'weakness', 17, 140), ('RED_TULIP', 'weakness', 17, 140),
    ('TORCHFLOWER', 'night_vision', 15, 100), ('WHITE_TULIP', 'weakness', 17, 140),
    ('WITHER_ROSE', 'wither', 19, 140), ('POPPY', 'night_vision', 15, 100),
]


def stew(out, bot):
    command(bot, '/setblock 4 220 4 stone', 'Changed the block')
    command(bot, '/gamemode survival ' + OWNER, 'Survival')
    command(bot, '/gamerule naturalRegeneration false', 'is now set to: false')
    for i, (flower, effect, code, duration) in enumerate(STEW):
        seed(bot, '0=BOWL:1', '1=BROWN_MUSHROOM:1', '2=RED_MUSHROOM:1', f'3={flower}:1')
        menu = Table(bot, i + 20) if i % 2 else PlayerMenu(bot)
        menu.grid(*(4, 1, 3, 2) if not i % 2 else (1, 7, 5, 9))
        cooked = stack('SUSPICIOUS_STEW', 1, {51: [(code, duration)]})
        check(menu.slots[0] == cooked, 'stew result', flower, menu.slots)
        menu.click(0, 0, 2)
        top = 10 if i % 2 else 5
        check(menu.slots[:top] == [EMPTY] * top and menu.slots[37 if i % 2 else 36] == cooked
              and menu.cursor == EMPTY, 'paid stew', flower, menu.slots)
        menu.close()
        verify_disk(out, bot, {'suspicious_stew': 1})
        row = profile(out, OWNER)['Inventory'][0]
        check(row['components']['minecraft:suspicious_stew_effects'] ==
              [{'id': 'minecraft:' + effect, 'duration': duration}], 'stew NBT', flower, row)
        seed(bot, effect, str(duration), action='stew')
        if flower == 'DANDELION':
            seed(bot, effect, 'plain', action='measure')
            eat_stew(bot, 22, 7)
            measure(bot, 'saturation', 7, 7, 0, 7, 10, 16, 160)
            verify_disk(out, bot, {'bowl': 1})
    eat_stew(bot, 15, 100)
    verify_disk(out, bot, {'bowl': 1})
    effect_cases(bot)
    command(bot, '/gamemode creative ' + OWNER, 'Creative')
    print('PASS all 16 stews, Paper API, binary item round trips, effect packets and bowls', flush=True)


def eat_stew(bot, code, duration):
    import struct
    start = len(bot.packets)
    bot.send(0x40, fp.vi(0) + fp.vi(100 + code) + struct.pack('>ff', 0, 0))
    completed = struct.pack('>iB', bot.entity_id, 9)
    check(bot.wait_packet(lambda p: p[0] == 0x22 and p[1] == completed, 12, start), 'consume stew')
    prefix = fp.vi(bot.entity_id) + fp.vi(code) + fp.vi(0)
    reply = bot.wait_packet(lambda p: p[0] == 0x82 and p[1].startswith(prefix), 8, start)
    check(reply and duration - 2 <= fp.read_vi(reply[1], len(prefix))[0] <= duration, 'effect', code, reply)


def measure(bot, key, ticks, foods, amp, left, health, food=3, saturation=0):
    import time
    expected = f'CRAFT read {key} {ticks}/{foods}/{amp}/{left}/true/{health}.0/{food}/{saturation}'
    end = time.monotonic() + 4
    while True:
        reply = command(bot, '/craftprobe read', 'CRAFT read')
        if fp.body_has(reply, expected):
            check(True)
            return
        if time.monotonic() >= end:
            raise AssertionError((expected, reply))
        time.sleep(.09)


def effect_cases(bot):
    # Durations straddle the first period. Polling is insensitive to host speed.
    for kind, period, health in [('poison', 25, 9), ('wither', 40, 9), ('regeneration', 50, 11)]:
        for rule in ('veto', 'plain'):
            seed(bot, kind, rule, str(period + 3), '0', action='measure')
            measure(bot, kind, 1, 0, 0, period, health if rule == 'plain' else 10)
    for kind, rule, duration, amp, foods, health, food, saturation in [
            ('instant_health', 'plain', None, 0, 0, 14, 3, 0),
            ('instant_health', 'once', 2, 1, 0, 18, 3, 0),
            ('instant_damage', 'veto', 1, 0, 0, 10, 3, 0),
            ('instant_damage', 'plain', 1, 0, 0, 4, 3, 0),
            ('saturation', 'once', 3, 0, 2, 10, 5, 40),
            ('saturation', 'food-veto', 2, 1, 2, 10, 3, 0),
            ('saturation', 'food-edit', 2, 0, 2, 10, 7, 70)]:
        seed(bot, kind, rule, action='measure')
        args = '' if duration is None else f' {duration} {amp}'
        command(bot, f'/effect give {OWNER} {kind}{args}', 'Applied effect ' + kind)
        measure(bot, kind, duration or 1, foods, amp, duration or 1, health, food, saturation)
    seed(bot, 'none', 'plain', action='measure')
    print('PASS duration-based poison, wither and regeneration, Paper vetoes, instant tick units, food edits',
          flush=True)


def capacity(out, bot):
    from persistent_api_probe import player_file
    seed(bot, '0=OAK_LOG:6')
    table = Table(bot, 8)
    table.grid(4)
    seed(bot, '0=OAK_LOG:63', '1=OAK_LOG:59', action='pack')
    table.click(0, state=0x7fff)
    check(table.slots[4] == stack('OAK_LOG', 6) and table.total('OAK_LOG') == 122, 'packed')
    expected = {'stone': 34 * 64, 'oak_log': 128}
    verify_disk(out, bot, expected)
    table.unchanged(0, state=0x7fff)
    baseline = player_file(out, OWNER).read_bytes()
    seed(bot, '0=OAK_LOG:64', action='edit')
    seed(bot, action='blocked')
    check(player_file(out, OWNER).read_bytes() == baseline, 'partial save replaced profile')
    table.click(0, state=0x7fff)
    check(table.slots[4] == stack('OAK_LOG', 6) and table.total('OAK_LOG') == 123,
          'failed save mutated live slots', table.slots)
    seed(bot, '0=OAK_LOG:63', action='edit')
    table.close()
    verify_disk(out, bot, expected)
    current = PlayerMenu(bot)
    check(current.slots[36:38] == [stack('OAK_LOG', 64)] * 2 and
          current.slots[5:9] == [EMPTY] * 4 and current.slots[45] == EMPTY, 'overflow routed to gear')
    current.close()
    print('PASS full-inventory merge, checkpoint isolation and insufficient capacity rollback', flush=True)


def death(out, bot, join):
    from command_probe import item_spawns_since, wait_until
    from player_death_probe import receive, respawn
    watcher = join('GridWitness')
    fp.wait_initial_sync(watcher)
    for x in (10, 16):
        command(bot, f'/setblock {x} 220 4 stone', 'Changed the block')
    command(bot, '/setblock 2 221 2 crafting_table', 'Changed the block')
    command(bot, '/gamemode survival ' + OWNER, 'Survival')
    command(bot, '/gamerule keepInventory false', 'keepInventory is now set to: false')
    command(bot, '/gamerule doImmediateRespawn false', 'doImmediateRespawn is now set to: false')
    for i, (mode, drops) in enumerate([('cancel', 0), ('keep', 0), ('fail', 0),
                                        ('select', 2), ('normal', 3), ('rule', 0)]):
        if mode == 'rule':
            command(bot, '/gamerule keepInventory true', 'keepInventory is now set to: true')
        # Earlier cases spawn real items. Do not pick them up into the
        # next fixture or race their inventory sync against a planned click.
        x = 10 if mode == 'normal' else 16 if mode == 'rule' else 4
        command(bot, f'/tp {OWNER} {x}.5 221 4.5', 'Teleported')
        command(bot, '/craftprobe death ' + mode, 'CRAFT death ' + mode)
        seed(bot, '0=OAK_LOG:3', '1=DIAMOND_SWORD:1:53', '2=APPLE:5')
        table = Table(bot, 20 + i) if mode in ('cancel', 'keep', 'select') else PlayerMenu(bot)
        table.grid(1)
        table.click(38 if table.window else 37)
        check(table.cursor == stack('DIAMOND_SWORD', 1, {3: 53}) and table.slots[0] == stack('OAK_PLANKS', 4),
              'pre-death', mode, table.slots, table.cursor)
        start, remote = len(bot.packets), len(watcher.packets)
        command(bot, '/kill ' + OWNER, 'Killed')
        if mode == 'cancel':
            from command_probe import decode_set_health
            check(wait_until(lambda: 13 in decode_set_health(bot.packets, start), 6), 'revive')
            check(not any(pid in (0x42, 0x11) for pid, *_ in bot.packets[start:]), 'closed on cancel')
            table.unchanged(0, state=0x7fff)
            table.close()
        else:
            receive(bot, 0x42, start)
            if table.window:
                table.packet(start, 0x11, 'death close')
                ids = [pid for pid, *_ in bot.packets[start:]]
                check(ids.index(0x11) < ids.index(0x42), 'late close', mode)
            respawn(bot)
        expected = '0/0/0/0' if mode == 'rule' else '3/5/53/0'
        command(bot, '/craftprobe seen', 'CRAFT seen ' + mode + '/' + expected)
        if drops:
            check(wait_until(lambda: item_spawns_since(watcher, remote) >= drops, 6), 'drops', mode)
        check(item_spawns_since(watcher, remote) == drops, 'drop count', mode, item_spawns_since(watcher, remote))
        kept = {} if mode == 'normal' else {'diamond_sword': 1} if mode == 'select' else {
            'oak_log': 3, 'diamond_sword': 1, 'apple': 5}
        verify_disk(out, bot, kept)
        if kept:
            sword = next(row for row in profile(out, OWNER)['Inventory'] if row['id'] == 'minecraft:diamond_sword')
            check(sword['components']['minecraft:damage'] == 53, 'sword on death', sword)
        print('PASS death', mode, 'spawned', drops, 'retained', kept, flush=True)


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'craft-batch', OWNER)
    compile_plugin(out, Path(__file__).parent / 'craft-batch-plugin', 'CraftProbe')
    with server(out, args, 'craft', OWNER) as (bot, join):
        fp.wait_initial_sync(bot)
        command(bot, f'/tp {OWNER} 4.5 221 4.5', 'Teleported')
        command(bot, '/setblock 2 221 2 crafting_table', 'Changed the block')
        patch_updates(bot)
        inventory(out, bot)
        transmute(out, bot)
        stew(out, bot)
        capacity(out, bot)
        workbench(out, bot)
        death(out, bot, join)
    result = {'pass': True, 'checks': checks}
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', result)


if __name__ == '__main__':
    main()
