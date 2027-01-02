"""Paper containers, live inventory ownership, atomic chest halves and restart recovery."""
import json
from pathlib import Path
import re
import functional_probe as fp
from biome_storage_probe import read_generated_chunk
from craft_batch_probe import OWNER, stack, check
from menu_api_probe import Chest, Custom
from paper_probe_host import arguments, command, compile_plugin, server, stage

KINDS = ('BARREL', 'DISPENSER', 'DROPPER', 'LIGHT_BLUE_SHULKER_BOX', 'SHULKER_BOX',
         'TRAPPED_CHEST', 'FURNACE', 'SMOKER', 'BLAST_FURNACE', 'HOPPER', 'BREWING_STAND')


def request(bot, action):
    response = command(bot, '/tileprobe ' + action, 'TILE ' + action.split()[0] + ' ok ')
    count = int(re.search(rb' ok (\d+)', response)[1])
    check(count > 0, 'no assertions', action)
    print('PASS', action, count, flush=True)
    return count


def place(bot, x, block):
    command(bot, f'/setblock {x} 221 2 {block}', 'Changed the block')


def disk(out, expected):
    chunk = read_generated_chunk(out / 'world/region', 0, 0)
    entities = {e['x']: e for e in chunk['block_entities'] if e['z'] == 2 and e['y'] == 221}
    chest = entities[2]
    if expected:
        check(chest['PublicBukkitValues'] == {'tileprobe:note': '仓库 ⚒', 'tileprobe:count': 314159265358979},
              'PDC', chest)
        check('lock' in chest and 'CustomName' in chest, 'custom name', chest)
    else:
        check('lock' not in chest and 'PublicBukkitValues' not in chest and 'CustomName' not in chest, 'unremoved fields', chest)
    items = {row['Slot']: row for row in chest['Items']}
    check(items[0]['count'] == 7 and items[10]['count'] == 11 and
          items[26]['components']['minecraft:damage'] == 53, 'durability', items)
    check([(r['Slot'], r['count']) for r in entities[6]['Items']] == [(0, 41), (26, 3)], 'half A', entities[6])
    check(entities[7]['Items'][0]['components']['minecraft:damage'] == 53, 'half B', entities[7])
    print('PASS Anvil, tile fields and both halves', flush=True)


def locked(bot):
    count = request(bot, 'named 2')

    def rejected(x, seq):
        start = len(bot.packets)
        bot.use_item_on(x, 221, 2, 1, seq)
        checks = request(bot, 'denied ' + str(x))
        check(not any(p[0] == 0x39 for p in bot.packets[start:]), 'locked inventory opened', x, seq)
        return checks

    count += rejected(2, 2)
    count += request(bot, 'key 2 Wrong')
    count += rejected(2, 3)
    count += request(bot, 'key 2 Entry')
    start = len(bot.packets)
    single = Chest(bot, 4)
    packet = single.packet(start, 0x39, 'named chest')
    check('仓库 ⚒'.encode() in packet, 'title bytes', packet)
    check(single.slots[54][2].get(6) == {'text': 'Entry'}, 'key label', single.slots[54])
    count += request(bot, 'title 2')
    single.close()
    count += request(bot, 'typedkey 7')
    count += rejected(6, 5)
    count += request(bot, 'blade 6')
    start = len(bot.packets)
    bot.use_item_on(6, 221, 2, 1, 6)
    pair = Custom.__new__(Custom)
    pair.bot, pair.size = bot, 54
    body = pair.packet(start, 0x39, 'unlocked pair')
    pair.window, idx = fp.read_vi(body)
    check(fp.read_vi(body, idx)[0] == 5, 'not a double chest')
    pair.sync(start)
    count += request(bot, 'doubleview 6')
    pair.close()
    count += request(bot, 'unseal 7')
    command(bot, '/setblock 7 222 2 stone', 'Changed the block')
    count += request(bot, 'blocked 6')
    count += rejected(6, 7)
    command(bot, '/setblock 7 222 2 air', 'Changed the block')
    return count


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'tile-api', OWNER)
    compile_plugin(out, Path(__file__).parent / 'tile-api-plugin', 'TileProbe')
    count = 0
    with server(out, args, 'write', OWNER) as (bot, join):
        fp.wait_initial_sync(bot)
        command(bot, f'/tp {OWNER} 4.5 221 4.5', 'Teleported')
        count += request(bot, 'replace 10')
        count += request(bot, 'replaced 10')
        count += request(bot, 'gateway 12')
        count += request(bot, 'gatewayread 12')
        place(bot, 2, 'chest')
        count += request(bot, 'single 2')
        place(bot, 5, 'chest')
        count += request(bot, 'retain 5')
        place(bot, 5, 'air')
        place(bot, 5, 'chest')
        count += request(bot, 'stale 5')
        for kind in KINDS:
            place(bot, 4, kind.lower())
            count += request(bot, 'typed 4 ' + kind)
        place(bot, 6, 'chest[facing=north,type=left]')
        place(bot, 7, 'chest[facing=north,type=right]')
        count += request(bot, 'pair 6')
        guest = join('GridGuest')
        fp.wait_initial_sync(guest)
        command(bot, '/tp GridGuest 4.5 221 4.5', 'Teleported')
        first, second = Chest(bot, 1), Chest(guest, 1)
        a, b = len(bot.packets), len(guest.packets)
        count += request(bot, 'view 2')
        first.sync(a)
        second.sync(b)
        check(first.slots[13] == second.slots[13] == stack('GOLD_INGOT', 9), 'unpublished live change')
        check(first.slots[26] == stack('DIAMOND_SWORD', 1, {3: 53}), 'unrelated patch')
        first.close()
        second.close()
        count += locked(bot)
    disk(out, True)
    with server(out, args, 'reopen', OWNER) as (bot, _):
        fp.wait_initial_sync(bot)
        count += request(bot, 'replaced 10')
        count += request(bot, 'gatewayread 12')
        count += request(bot, 'read 2')
        count += request(bot, 'reopen 6')
        command(bot, f'/tp {OWNER} 4.5 221 4.5', 'Teleported')
        bot.use_item_on(2, 221, 2, 1, 1)
        count += request(bot, 'denied 2')
        count += request(bot, 'unseal 2')
        count += request(bot, 'clear 2')
    disk(out, False)
    import craft_batch_probe as craft
    report = {'pass': True, 'java_checks': count, 'wire_disk_checks': craft.checks}
    (out / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print('PASS', report)


if __name__ == '__main__':
    main()
