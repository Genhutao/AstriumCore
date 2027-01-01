"""Paper cooking recipes, furnace history, brew duration and XP over three real starts."""
import json
from pathlib import Path
import re
import struct
import time

import craft_batch_probe as craft
import functional_probe as fp
from biome_storage_probe import read_generated_chunk
from brewing_menu_probe import AWKWARD, WATER, POTION, WART, Menu as BrewingMenu, creative_potion
from craft_batch_probe import OWNER, Table, check, stack
from grindstone_probe import EMPTY, content, wait_for
from paper_probe_host import arguments, command, compile_plugin, server, stage
from player_death_probe import collects, experience, orb_values

# x, menu type, block, recipe key, ingredient, output, batch, total recipe uses, speed, XP
BATCHES = (
    (2, 14, 'furnace', 'iron_ingot_from_smelting_raw_iron', 'RAW_IRON', 'IRON_INGOT', 2, 10, 4.0, 7),
    (4, 10, 'blast_furnace', 'iron_nugget_from_blasting', 'IRON_SWORD', 'IRON_NUGGET', 1, 10, 2.5, 1),
    (6, 22, 'smoker', 'cooked_beef_from_smoking', 'BEEF', 'COOKED_BEEF', 2, 20, 2.0, 7),
)
SUGAR = fp.item_id('SUGAR')
SWIFTNESS = (POTION, 1, 13)  # Protocol 774 registry index, not the Bukkit enum ordinal.
java_checks = 0


def request(bot, action):
    global java_checks
    verb = action.split()[0]
    reply = command(bot, '/ovenprobe ' + action, 'OVEN ' + verb + ' ok ')
    count = int(re.search(rb' ok (\d+)', reply)[1])
    check(count > 0, action, 'no plugin checks')
    java_checks += count
    if verb not in ('progress', 'status'):
        print('PASS', action, count, flush=True)
    return {k.decode(): int(v) for k, v in re.findall(rb'(\w+)=(\d+)', reply)}


def properties(bot, window, start):
    for pid, body, _ in bot.packets[start:]:
        if pid == 0x13:
            target, off = fp.read_vi(body)
            if window == target:
                yield struct.unpack('>hh', body[off:])


class Oven(Table):
    def __init__(self, bot, index, sequence):
        x, kind, block, *_ = BATCHES[index]
        self.bot = bot
        self.opened = len(bot.packets)
        bot.use_item_on(x, 221, 2, 1, sequence)
        body = self.packet(self.opened, 0x39, 'open ' + block)
        self.window, off = fp.read_vi(body)
        check(fp.read_vi(body, off)[0] == kind, 'menu type', block, body)
        self.sync(self.opened)

    def sync(self, start):
        _, self.state, self.slots, self.cursor = content(self.packet(start, 0x12, 'oven contents'))
        check(len(self.slots) == 39 and self.cursor == EMPTY, 'oven layout', self.slots, self.cursor)

    def progress(self):
        return list(properties(self.bot, self.window, self.opened))


def cook(bot):
    fp.wait_initial_sync(bot)
    command(bot, '/gamemode survival', 'Survival')
    command(bot, f'/tp {OWNER} 4.5 221 4.5', 'Teleported')
    command(bot, '/fill 1 220 1 9 220 6 stone', 'filled')
    for x, _, block, *_ in BATCHES:
        command(bot, f'/setblock {x} 221 2 {block}', 'Changed the block')
    command(bot, '/setblock 3 221 2 furnace', 'Changed the block')
    command(bot, '/setblock 7 221 2 furnace', 'Changed the block')
    command(bot, '/setblock 8 221 2 brewing_stand', 'Changed the block')
    request(bot, 'recipes')
    request(bot, 'stage')
    # Only the furnace has a viewer. The other two must run without an open menu.
    menu = Oven(bot, 0, 1)
    check(menu.slots[:3] == [stack('RAW_IRON', 2), EMPTY, EMPTY], 'staged input', menu.slots)
    start = len(bot.packets)
    request(bot, 'ignite')
    end = time.monotonic() + 35
    while request(bot, 'progress')['done'] != 3:
        if time.monotonic() > end:
            raise TimeoutError(('uncompleted cooking jobs', menu.progress()[-12:]))
        time.sleep(.16)
    request(bot, 'cooked')
    rows = menu.progress()
    check((3, 50) in rows and any(prop == 2 and 0 < value < 50 for prop, value in rows),
          'cook period and live progress', rows[:24], rows[-10:])
    check(any(prop == 0 and value > 0 for prop, value in rows), 'no active burn time', rows[:24])
    expected = [EMPTY, EMPTY, stack('IRON_INGOT', 2)]
    wait_for(lambda: any(pid == 0x12 and fp.read_vi(data)[0] == menu.window and
                         content(data)[2][:3] == expected for pid, data, _ in bot.packets[start:]),
             'no completed furnace output packet')
    check(not orb_values(bot, start), 'premature XP', orb_values(bot, start))
    menu.close()
    print('PASS live progress, timers, two unobserved jobs, cooked outputs and unpaid history', flush=True)


def disk(out, cleared, resumed=False):
    chunk = read_generated_chunk(out / 'world/region', 0, 0)
    entities = {e['x']: e for e in chunk['block_entities'] if e['z'] == 2 and e['y'] == 221}
    for x, _, block, key, _, output, amount, used, speed, _ in BATCHES:
        row = entities[x]
        check(row['id'] == 'minecraft:' + block, 'tile type', row)
        check(row.get('Paper.CookSpeedMultiplier') == speed, 'stored multiplier', row)
        check(row['lit_total_time'] == (1600 if block == 'furnace' else 800), 'fuel duration', row)
        check(row['cooking_total_time'] == (200 if block == 'furnace' else 100) / speed and
              row['cooking_time_spent'] == 0, 'persisted cooking timers', row)
        expected = {} if cleared else {'minecraft:' + key: used}
        check(row.get('RecipesUsed', {}) == expected, 'stored recipe count', row, expected)
        slots = [(s['Slot'], s['id'], s['count']) for s in row.get('Items', [])]
        check(slots == ([] if cleared else [(2, 'minecraft:' + output.lower(), amount)]),
              'stored output', row)
    paused, brew = entities[3], entities[8]
    check(brew.get('Astrium.RecipeBrewTime') == (1 if resumed else 137) and brew['Fuel'] == (8 if resumed else 11),
          'stand fields', brew)
    if resumed:
        check(paused['Paper.CookSpeedMultiplier'] == 3 and paused['cooking_total_time'] == 67
              and paused['RecipesUsed'] == {'minecraft:glass': 1}, 'resumed job', paused)
        check(paused['Items'] == [{'Slot': 2, 'id': 'minecraft:glass', 'count': 1}], 'tagged input', paused)
        fast = entities[7]
        check(fast['Paper.CookSpeedMultiplier'] == 200 and fast['cooking_total_time'] == 1
              and fast['RecipesUsed'] == {'minecraft:sponge': 1}, 'fast job', fast)
        check({row['Slot']: (row['id'], row['count']) for row in fast['Items']} ==
              {1: ('minecraft:water_bucket', 1), 2: ('minecraft:sponge', 1)}, 'fuel remainder', fast)
        check(brew['BrewTime'] == 0 and len(brew['Items']) == 1, 'finished brew', brew)
        potion = brew['Items'][0]
        check((potion['Slot'], potion['id'], potion['count']) == (0, 'minecraft:potion', 1)
              and potion['components']['minecraft:potion_contents']['potion'] == 'minecraft:swiftness',
              'saved potion', brew)
    else:
        check(paused.get('Paper.CookSpeedMultiplier') == 0 and not paused.get('RecipesUsed'),
              'paused history', paused)
        check({row['Slot']: row['id'] for row in paused['Items']} == {0: 'minecraft:red_sand', 1: 'minecraft:coal'},
              'paused fuel or input lost', paused)
    print('PASS saved Anvil tile data, history', 'cleared' if cleared else 'preserved', flush=True)


def full_inventory(bot):
    request(bot, 'pack')
    request(bot, 'hold 0')
    menu = Oven(bot, 0, 1)
    check(menu.slots[3:] == [stack('COBBLESTONE', 64)] * 36, 'failed to fill storage')
    start = len(bot.packets)
    menu.unchanged(2, mode=1)
    menu.close()
    request(bot, 'blocked 0 0')
    request(bot, 'unpack')
    check(not orb_values(bot, start) and not collects(bot, start), 'failed transfer spent XP')


def take(bot, guest, index, previous):
    x, _, block, _, _, output, amount, _, _, xp = BATCHES[index]
    command(bot, f'/tp {OWNER} {x+.5} 221 3.5', 'Teleported')
    request(bot, f'hold {index}')
    menu = Oven(bot, index, index + 2)
    item = stack(output, amount)
    check(menu.slots[:3] == [EMPTY, EMPTY, item] and item not in menu.slots[3:],
          'reopened output', block, menu.slots)
    rejected = len(bot.packets)
    menu.unchanged(2, mode=1, state=(menu.state - 1) & 0x7fff)
    request(bot, f'blocked {index} {previous}')
    check(not orb_values(bot, rejected) and not collects(bot, rejected), 'stale click spent XP')
    start, watch = len(bot.packets), len(guest.packets)
    menu.click(2, mode=1)
    check(menu.slots[:3] == [EMPTY] * 3 and menu.slots[3:].count(item) == 1,
          'quick move', block, menu.slots)
    wait_for(lambda: request(bot, 'status')['held'] > 0, 'no cancellable XP pickup')
    wait_for(lambda: orb_values(guest, watch), 'no observer XP spawn')
    orbs = sorted(orb_values(bot, start))
    check(sum(n for _, n in orbs) == xp and orbs == sorted(orb_values(guest, watch)),
          'wrong XP or inconsistent observers', block, orbs, orb_values(guest, watch))
    check(not collects(bot, start) and not collects(guest, watch), 'pickup veto ignored')
    request(bot, f'release {index} {previous}')
    total = previous + xp
    wait_for(lambda: any(n == total for _, n, _ in experience(bot, start)), 'missing total XP')
    wait_for(lambda: len(collects(guest, watch)) >= len(orbs) and
             len(collects(bot, start)) >= len(orbs), 'incomplete pickup broadcast')
    expected = [(eid, bot.entity_id, 1) for eid, _ in orbs]
    for player, offset in ((bot, start), (guest, watch)):
        check(sorted(collects(player, offset)) == expected, 'pickup identity', player.name,
              collects(player, offset), expected)
    check(not any(n for _, n, _ in experience(guest, watch)), 'observer awarded XP')
    request(bot, f'settled {index} {xp} {total}')
    mark = len(bot.packets)
    menu.unchanged(2, mode=1)
    menu.close()
    request(bot, f'settled {index} {xp} {total}')
    check(not orb_values(bot, mark) and not collects(bot, mark), 'duplicate payout', block)
    print('PASS', block, 'quick-move', amount, output, 'earned', xp, 'XP exactly once', flush=True)
    return total


class Brewer(BrewingMenu):
    """Reuse the potion component decoder with our persisted stand position."""

    def __init__(self, bot):
        self.bot, self.off = bot, len(bot.packets)
        self.window, self.state, self.slots, self.data = None, None, [], {}
        bot.use_item_on(8, 221, 2, 1, 1)
        self.wait('open persisted brewing stand',
                  lambda _: self.state is not None and set(self.data) == {0, 1}, timeout=12)


def brew(bot, join):
    # Use another player so that the extractor's persisted inventory remains untouched.
    brewer = join('OvenBrewer')
    fp.wait_initial_sync(brewer)
    command(bot, '/tp OvenBrewer 8.5 221 3.5', 'Teleported')
    command(bot, '/gamemode creative OvenBrewer', 'Creative')
    creative_potion(brewer, 36, 0)
    brewer.creative_slot(37, 1, SUGAR)
    # An acknowledgement on the same connection must follow both creation packets.
    command(brewer, '/list', OWNER)
    command(bot, '/gamemode survival OvenBrewer', 'Survival')
    menu = Brewer(brewer)
    check(menu.data == {0: 0, 1: 11}, 'saved stand progress and fuel', menu.data)
    check(menu.slots[32:34] == [WATER, (SUGAR, 1, None)], 'water and sugar', menu.slots)
    menu.click(32, 'water into bottle slot', lambda s: s[0] == WATER and not s[32], mode=1)
    first = len(brewer.packets)
    menu.click(33, 'sugar into reagent slot', lambda s: s[3] == (SUGAR, 1, None) and not s[33], mode=1)
    menu.wait('custom active brew length', lambda _: 0 < menu.data[0] <= 137 and menu.data[1] == 10,
              timeout=8)
    observed = [value for prop, value in properties(brewer, menu.window, first) if prop == 0]
    check(125 <= max(observed, default=0) <= 137, 'wrong duration from custom stand', observed)
    menu.wait('mid-cycle sugar', lambda s: 0 < menu.data[0] <= 93 and s[0] == WATER, timeout=12)
    request(bot, 'swap')
    menu.wait('changing sugar to wart restarts the timer and debits fresh fuel',
              lambda s: s[0] == WATER and s[3] == (WART, 1, None) and
              110 <= menu.data[0] <= 137 and menu.data[1] == 9, timeout=8)
    menu.wait('water becomes awkward after the replacement recipe',
              lambda s: s[:5] == [AWKWARD, None, None, None, None] and menu.data == {0: 0, 1: 9},
              timeout=30)
    request(bot, 'brewed')
    first = len(brewer.packets)
    request(bot, 'fast')
    menu.wait('one-tick brew, one sugar and one fuel spent',
              lambda s: s[:5] == [SWIFTNESS, None, None, None, None] and menu.data == {0: 0, 1: 8},
              timeout=8)
    visible = [value for prop, value in properties(brewer, menu.window, first) if prop == 0]
    check(all(0 <= value <= 1 for value in visible), 'old duration leaked into one-tick brew', visible)
    menu.close()
    request(bot, 'finished')


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'oven-api', OWNER)
    compile_plugin(out, Path(__file__).parent / 'oven-api-plugin', 'OvenProbe')
    with server(out, args, 'cook', OWNER, MCCHAJIAN_MOBS_DISABLE='1') as (bot, _):
        cook(bot)
    disk(out, False)
    with server(out, args, 'take', OWNER, MCCHAJIAN_MOBS_DISABLE='1') as (bot, join):
        fp.wait_initial_sync(bot)
        request(bot, 'cooked')
        command(bot, f'/tp {OWNER} 2.5 221 3.5', 'Teleported')
        full_inventory(bot)
        guest = join('OvenWatch')
        fp.wait_initial_sync(guest)
        command(bot, '/gamemode spectator OvenWatch', 'Spectator')
        command(bot, '/tp OvenWatch 4.5 221 5.5', 'Teleported')
        total = 0
        for index in range(len(BATCHES)):
            total = take(bot, guest, index, total)
        request(bot, 'cleared')
    disk(out, True)
    with server(out, args, 'verify', OWNER, MCCHAJIAN_MOBS_DISABLE='1') as (bot, join):
        fp.wait_initial_sync(bot)
        request(bot, 'cleared')
        check(not orb_values(bot, 0), 'payout replayed on restart')
        request(bot, 'resume')
        brew(bot, join)
    disk(out, True, resumed=True)
    report = {'pass': True, 'java_checks': java_checks, 'wire_disk_checks': craft.checks,
              'starts': 3, 'earned_xp': total, 'recipes': {b[3]: b[7] for b in BATCHES}}
    (out / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print('PASS', report)


if __name__ == '__main__':
    main()
