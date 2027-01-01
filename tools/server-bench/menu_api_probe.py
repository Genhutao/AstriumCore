"""Paper inventory view and event semantics measured against real PLAY window contents."""
import json
from pathlib import Path
import functional_probe as fp
import craft_batch_probe as craft
from craft_batch_probe import Table, PlayerMenu, stack, check, EMPTY
from enchanting_probe import click_raw
from grindstone_probe import content
from paper_probe_host import arguments, command, compile_plugin, server, stage

USER = craft.OWNER


def probe(bot, action, expect=None):
    start = len(bot.packets)
    response = command(bot, '/menuprobe ' + action, 'MENU ' + (expect or action.split()[0] + ' ok'))
    if action == 'reset':
        # updateInventory() is delivered by the tick thread. Its full snapshot
        # can follow the command reply. Consume that snapshot before a stale
        # click requests the state ID for the next interaction.
        def reset_contents(packet):
            if packet[0] != 0x12:
                return False
            window, _, slots, _ = content(packet[1])
            return (window == 0 and len(slots) == 46 and
                    slots[36:38] == [stack('OAK_LOG', 7), stack('DIAMOND', 5)])
        check(bot.wait_packet(reset_contents, 12, start), 'missing reset inventory', bot.error)
    return response


def seen(bot, calls, report):
    probe(bot, 'seen', f'{calls} {report}')


def reconcile(table):
    # Explicitly stale. Never let the test trust a client prediction, and
    # never use the first of two correction packets as the next click's state.
    table.click(0, state=0x7fff)


def personal(bot):
    probe(bot, 'reset')
    table = PlayerMenu(bot)
    probe(bot, 'pocket')
    probe(bot, 'store')
    probe(bot, 'mode veto')
    table.unchanged(36)
    seen(bot, 1, 'CRAFTING/36/0/QUICKBAR/LEFT/PICKUP_ALL/-1/bottom/OAK_LOG*7/-/-')
    probe(bot, 'mode normal')
    table.grid(1)
    seen(bot, 2, 'CRAFTING/1/1/CRAFTING/NUMBER_KEY/HOTBAR_SWAP/0/top/-/-/-')
    check(table.slots[0] == stack('OAK_PLANKS', 4), 'pocket recipe')
    probe(bot, 'mode veto')
    table.unchanged(0, mode=1)
    seen(bot, 3, 'CRAFTING/0/0/RESULT/SHIFT_LEFT/MOVE_TO_OTHER_INVENTORY/-1/top/'
                 'OAK_PLANKS*4/-/minecraft:oak_planks')
    probe(bot, 'mode normal')
    table.click(0, mode=1)
    check(table.slots[44] == stack('OAK_PLANKS', 28), 'uncancel craft', table.slots)
    probe(bot, 'mode replace')
    table.click(37)
    seen(bot, 5, 'CRAFTING/37/1/QUICKBAR/LEFT/PICKUP_ALL/-1/bottom/DIAMOND*5/-/-')
    reconcile(table)
    check(table.slots[37] == stack('IRON_INGOT', 3) and table.cursor == EMPTY, 'unintended second move')
    probe(bot, 'matrix')
    reconcile(table)
    check(table.slots[:2] == [stack('OAK_PLANKS', 4), stack('OAK_LOG', 4)], 'matrix sync')
    probe(bot, 'mode alias')
    table.click(1)
    seen(bot, 6, 'CRAFTING/1/1/CRAFTING/LEFT/PICKUP_ALL/-1/top/OAK_LOG*4/-/-')
    reconcile(table)
    check(table.slots[1] == stack('OAK_LOG', 2) and table.cursor == EMPTY, 'listener alias')
    probe(bot, 'mode cursor')
    table.click(1, button=1)
    seen(bot, 7, 'CRAFTING/1/1/CRAFTING/RIGHT/PICKUP_HALF/-1/top/OAK_LOG*2/-/-')
    reconcile(table)
    check(table.slots[1] == stack('OAK_LOG', 2) and table.cursor == stack('GOLD_INGOT', 6),
          'cursor edit + cancellation', table.cursor)
    probe(bot, 'sword')
    reconcile(table)
    check(table.cursor == stack('DIAMOND_SWORD', 1, {3: 53}), 'cursor components', table.cursor)
    table.close()
    probe(bot, 'stale')
    command(bot, '/menuprobe seen', 'PLAYER/CRAFTING/true/' + USER)
    refreshed = PlayerMenu(bot)
    check(sum(n for n, key, _ in refreshed.slots if key == fp.item_id('OAK_LOG')) == 2 and
          refreshed.slots.count(stack('DIAMOND_SWORD', 1, {3: 53})) == 1, 'close return', refreshed.slots)
    print('PASS personal raw slots, craft veto, replacement, alias, cursor patch, stale view', flush=True)


def drag(table, kind, *slots):
    start = len(table.bot.packets)
    for slot, phase in [(-999, 0), *((s, 1) for s in slots), (-999, 2)]:
        click_raw(table.bot, table.window, table.state, slot, 4 * kind + phase, 5)
    table.sync(start)


def gestures(bot):
    command(bot, '/gamemode survival ' + USER, 'Survival')
    probe(bot, 'reset')
    table = PlayerMenu(bot)
    table.unchanged(36, 2, 3)
    seen(bot, 1, 'CRAFTING/36/0/QUICKBAR/MIDDLE/NOTHING/')
    table.click(36)
    full = stack('OAK_LOG', 7)
    check(table.cursor == full, 'missing pickup')
    probe(bot, 'mode drag-veto')
    drag(table, 0, 9, 10, 11)
    check(table.slots[9:12] == [EMPTY] * 3 and table.cursor == full, 'cancelled drag')
    probe(bot, 'gestures', 'drag 1 EVEN/OAK_LOG*7/OAK_LOG*1/[9, 10, 11]/9=OAK_LOG*2/10=OAK_LOG*2/11=OAK_LOG*2')
    probe(bot, 'mode normal')
    drag(table, 0, 9, 9, 10, 11, 0, 5, 37)
    check(table.slots[9:12] == [stack('OAK_LOG', 2)] * 3 and table.cursor == stack('OAK_LOG')
          and table.slots[0] == table.slots[5] == EMPTY and table.slots[37] == stack('DIAMOND', 5),
          'even drag', table.slots, table.cursor)
    probe(bot, 'gestures', 'drag 2 EVEN/OAK_LOG*7/OAK_LOG*1/[9, 10, 11]/9=OAK_LOG*2/10=OAK_LOG*2/11=OAK_LOG*2')
    table.click(36, 0, 6)
    seen(bot, 3, 'CRAFTING/36/0/QUICKBAR/DOUBLE_CLICK/COLLECT_TO_CURSOR/')
    check(table.slots[9:12] == [EMPTY] * 3 and table.cursor == full, 'collect')
    drag(table, 1, 1, 1, 9, 36)
    probe(bot, 'gestures', 'drag 3 SINGLE/OAK_LOG*7/OAK_LOG*4/[0, 1, 9]/1=OAK_LOG*1/9=OAK_LOG*1/36=OAK_LOG*1')
    check(table.slots[:2] == [stack('OAK_PLANKS', 4), stack('OAK_LOG')]
          and table.slots[36] == table.slots[9] == stack('OAK_LOG') and table.cursor == stack('OAK_LOG', 4),
          'single drag', table.slots, table.cursor)
    table.click(11, 1, 6)
    check(table.slots[:2] == [EMPTY, EMPTY] and table.cursor == full, 'reverse collect', table.slots)
    probe(bot, 'mode drag-mutate')
    drag(table, 0, 10, 11)
    probe(bot, 'gestures', 'drag 4 EVEN/')
    reconcile(table)
    check(table.slots[10:13] == [EMPTY, EMPTY, stack('IRON_INGOT', 4)] and table.cursor == full,
          'drag committed despite listener mutation', table.slots, table.cursor)
    probe(bot, 'mode drag-edit')
    drag(table, 0, 10, 11)
    check(table.slots[10:12] == [stack('OAK_LOG', 3)] * 2 and table.cursor == stack('GOLD_INGOT', 3),
          'drag cursor edit', table.slots, table.cursor)
    table.close()
    print('PASS primary drag, cancellation, deduplication, edits, two-way collect and crafting', flush=True)


def creative(bot):
    command(bot, '/gamemode creative ' + USER, 'Creative')
    probe(bot, 'reset')
    table = PlayerMenu(bot)
    table.click(36, 2, 3)
    seen(bot, 1, 'CRAFTING/36/0/QUICKBAR/MIDDLE/CLONE_STACK/')
    full = stack('OAK_LOG', 64)
    check(table.slots[36] == stack('OAK_LOG', 7) and table.cursor == full, 'creative clone')
    drag(table, 2, 9, 10, 36)
    check(table.slots[9] == table.slots[10] == table.slots[36] == table.cursor == full,
          'creative drag', table.slots, table.cursor)
    probe(bot, 'gestures', 'drag 1 EVEN/OAK_LOG*64/OAK_LOG*64/[0, 9, 10]/9=OAK_LOG*64/10=OAK_LOG*64/36=OAK_LOG*64')
    probe(bot, 'clearhand')
    for calls, (mode, amount, result) in enumerate([
            ('veto', 3, EMPTY), ('creative-edit', 3, stack('EMERALD', 6)),
            ('normal', 3, stack('DIAMOND', 3)), ('normal', 0, EMPTY)], 2):
        probe(bot, 'mode ' + mode)
        bot.creative_slot(38, amount, fp.item_id('DIAMOND'))
        seen(bot, calls, 'CRAFTING/38/2/QUICKBAR/CREATIVE/PLACE_ALL/-1/bottom/')
        reconcile(table)
        check(table.slots[38] == result and table.cursor == EMPTY, 'creative event', mode, table.slots)
    command(bot, '/gamemode survival ' + USER, 'Survival')
    probe(bot, 'reset')
    print('PASS creative clone and fill, creative event cancellation, edit and clear', flush=True)


def throws(bot):
    from command_probe import item_spawns_since, wait_until
    probe(bot, 'reset')
    table = PlayerMenu(bot)
    probe(bot, 'mode veto')
    start = len(bot.packets)
    table.unchanged(36, 0, 4)
    seen(bot, 1, 'CRAFTING/36/0/QUICKBAR/DROP/DROP_ONE_SLOT/')
    probe(bot, 'gestures', 'drag 0 - drop 0 -')
    probe(bot, 'mode drop-veto')
    table.unchanged(36, 1, 4)
    seen(bot, 2, 'CRAFTING/36/0/QUICKBAR/CONTROL_DROP/DROP_ALL_SLOT/')
    probe(bot, 'gestures', 'drag 0 - drop 1 OAK_LOG*7/true/true')
    probe(bot, 'mode drop-edit')
    table.click(36, 0, 4)
    probe(bot, 'gestures', 'drag 0 - drop 2 OAK_LOG*1/true/true')
    reconcile(table)
    check(table.slots[36] == stack('STONE', 3) and not item_spawns_since(bot, start),
          'changed debit source', table.slots)
    probe(bot, 'mode normal')
    table.click(36, 0, 4)
    probe(bot, 'gestures', 'drag 0 - drop 3 STONE*1/true/true')
    check(table.slots[36] == stack('STONE', 2) and wait_until(lambda: item_spawns_since(bot, start) == 1),
          'Q debit', table.slots)
    table.click(36, 1, 4)
    probe(bot, 'gestures', 'drag 0 - drop 4 STONE*2/true/true')
    check(table.slots[36] == EMPTY and wait_until(lambda: item_spawns_since(bot, start) == 2),
          'control-Q debit', table.slots)
    table.click(37)
    table.unchanged(36, 1, 4)
    probe(bot, 'mode drop-veto')
    table.unchanged(-999, 1)
    seen(bot, 8, 'CRAFTING/-999/-999/OUTSIDE/RIGHT/DROP_ONE_CURSOR/')
    probe(bot, 'gestures', 'drag 0 - drop 5 DIAMOND*1/true/true')
    probe(bot, 'mode normal')
    table.click(-999, 1)
    probe(bot, 'gestures', 'drag 0 - drop 6 DIAMOND*1/true/true')
    check(table.cursor == stack('DIAMOND', 4) and wait_until(lambda: item_spawns_since(bot, start) == 3),
          'cursor drop', table.cursor)
    probe(bot, 'mode drop-cursor')
    table.click(-999)
    probe(bot, 'gestures', 'drag 0 - drop 7 DIAMOND*4/true/true')
    reconcile(table)
    check(table.cursor == stack('GOLD_INGOT', 8) and item_spawns_since(bot, start) == 3,
          'changed cursor still dropped', table.cursor)
    probe(bot, 'mode normal')
    table.click(-999)
    probe(bot, 'gestures', 'drag 0 - drop 8 GOLD_INGOT*8/true/true')
    check(table.cursor == EMPTY and wait_until(lambda: item_spawns_since(bot, start) == 4),
          'cursor stack drop', table.cursor)
    print('PASS Q, control-Q, cursor release, drop attribution, veto, re-entry and live spawns', flush=True)


def workbench(bot):
    probe(bot, 'reset')
    command(bot, '/setblock 2 221 2 crafting_table', 'Changed the block')
    table = Table(bot, 1)
    probe(bot, 'store')
    table.click(37, mode=1)
    seen(bot, 1, 'WORKBENCH/37/0/QUICKBAR/SHIFT_LEFT/MOVE_TO_OTHER_INVENTORY/-1/bottom/OAK_LOG*7/-/-')
    probe(bot, 'mode veto')
    table.unchanged(0)
    seen(bot, 2, 'WORKBENCH/0/0/RESULT/LEFT/PICKUP_ALL/-1/top/OAK_PLANKS*4/-/minecraft:oak_planks')
    probe(bot, 'mode close')
    start = len(bot.packets)
    click_raw(bot, table.window, table.state, 1, 0, 0)
    table.packet(start, 0x11, 'close in click')
    command(bot, '/menuprobe seen', 'PLUGIN/WORKBENCH/true/' + USER)
    probe(bot, 'stale')
    restored = PlayerMenu(bot)
    check(restored.slots.count(stack('OAK_LOG', 7)) == 1, 'close during event', restored.slots)
    print('PASS workbench event re-entry and stack conservation', flush=True)


class Chest(Table):
    def __init__(self, bot, sequence):
        self.bot = bot
        start = len(bot.packets)
        bot.use_item_on(*craft.POS, 1, sequence)
        body = self.packet(start, 0x39, 'chest open')
        self.window, off = fp.read_vi(body)
        check(fp.read_vi(body, off)[0] == 2, 'wrong chest menu')
        self.sync(start)

    def sync(self, start):
        _, self.state, self.slots, self.cursor = content(self.packet(start, 0x12, 'chest'))
        check(len(self.slots) == 63, 'chest layout', self.slots)


def chest(bot):
    probe(bot, 'reset')
    command(bot, '/setblock 2 221 2 chest', 'Changed the block')
    table = Chest(bot, 2)
    probe(bot, 'block')
    reconcile(table)
    check(table.slots[0] == stack('DIAMOND', 7), 'plugin chest write')
    probe(bot, 'mode veto')
    table.unchanged(0)
    seen(bot, 1, 'CHEST/0/0/CONTAINER/LEFT/PICKUP_ALL/-1/top/DIAMOND*7/-/-')
    probe(bot, 'mode replace')
    table.click(0)
    seen(bot, 2, 'CHEST/0/0/CONTAINER/LEFT/PICKUP_ALL/-1/top/DIAMOND*7/-/-')
    table.close()
    command(bot, '/menuprobe seen', 'PLAYER/CHEST/true/' + USER)
    again = Chest(bot, 3)
    check(again.slots[0] == stack('IRON_INGOT', 3) and again.cursor == EMPTY, 'persisted chest edit')
    probe(bot, 'mode normal')
    again.click(0)
    check(again.slots[0] == EMPTY and again.cursor == stack('IRON_INGOT', 3), 'normal click')
    again.close()
    print('PASS block-backed edit, cancellation and reopen', flush=True)


class Custom(Table):
    def __init__(self, bot, action, menu=5, size=54, title='Shared 仓库'):
        self.bot, self.size = bot, size
        start = len(bot.packets)
        probe(bot, action)
        self.opened(start, menu, title)

    def opened(self, start, menu, title):
        body = self.packet(start, 0x39, 'plugin open')
        self.window, offset = fp.read_vi(body)
        actual, offset = fp.read_vi(body, offset)
        raw = title.encode('utf-8')
        check(self.window > 0 and actual == menu and body[offset:] ==
              b'\x0a\x08\x00\x04text' + len(raw).to_bytes(2, 'big') + raw + b'\x00',
              'menu or title', menu, title, body)
        self.sync(start)

    def sync(self, start):
        _, self.state, self.slots, self.cursor = content(self.packet(start, 0x12, 'plugin contents'))
        check(len(self.slots) == self.size + 36, 'plugin layout', self.slots)


def custom(bot, join):
    probe(bot, 'reset')
    probe(bot, 'init')
    start = len(bot.packets)
    probe(bot, 'deny')
    check(not any(pid == 0x39 for pid, *_ in bot.packets[start:]), 'veto sent open')
    one = Custom(bot, 'shared')
    check(one.slots[53] == stack('DIAMOND', 9) and one.slots[29] == stack('DIAMOND_SWORD', 1, {3: 43}),
          'second half', one.slots)
    witness = join('GridWitness')
    fp.wait_initial_sync(witness)
    two = Custom(witness, 'shared')
    start = len(bot.packets)
    probe(bot, 'title')
    one.opened(start, 5, 'Renamed')
    left, right = len(bot.packets), len(witness.packets)
    probe(bot, 'alias')
    one.sync(left)
    two.sync(right)
    check(one.slots[17] == two.slots[17] == stack('STONE', 31), 'borrowed stack did not propagate')
    probe(bot, 'mode veto')
    one.unchanged(53)
    seen(bot, 1, 'CHEST/53/53/CONTAINER/LEFT/PICKUP_ALL/-1/top/DIAMOND*9/-/-')
    probe(bot, 'mode normal')
    stale = two.state
    start = len(witness.packets)
    one.click(53)
    two.sync(start)
    check(one.cursor == stack('DIAMOND', 9) and one.slots[53] == two.slots[53] == EMPTY, 'pickup')
    two.unchanged(53, state=stale)
    probe(bot, 'check', 'shared -/STONE*31/DIAMOND_SWORD*1/2/DIAMOND*9')
    start = len(bot.packets)
    two.click(29, mode=1)
    one.sync(start)
    check(one.slots[29] == two.slots[29] == EMPTY and
          two.slots[54:].count(stack('DIAMOND_SWORD', 1, {3: 43})) == 1,
          'shared component transfer', two.slots)
    left, right = len(bot.packets), len(witness.packets)
    probe(bot, 'allclose')
    one.packet(left, 0x11, 'owner close')
    two.packet(right, 0x11, 'peer close')
    probe(bot, 'check', 'shared -/STONE*31/-/0/-')
    restored = PlayerMenu(bot)
    check(sum(n for n, key, _ in restored.slots if key == fp.item_id('DIAMOND')) == 14,
          'shared cursor on close', restored.slots)
    print('PASS shared 54-slot menu, viewer isolation, title override, stale click and damaged item', flush=True)
    for action, menu, size, title in [('builder', 0, 9, 'Single'),
            ('openkind HOPPER', 16, 5, 'By type'), ('openkind DISPENSER', 6, 9, 'By type'),
            ('openkind DROPPER', 6, 9, 'By type'), ('openkind BARREL', 2, 27, 'By type'),
            ('openkind SHULKER_BOX', 20, 27, 'By type')]:
        opened = Custom(bot, action, menu, size, title)
        check(opened.slots[size - 1] == stack('IRON_INGOT', 3), 'custom last slot')
        opened.click(size - 1)
        check(opened.cursor == stack('IRON_INGOT', 3), 'typed pickup', action)
        opened.close()
    print('PASS typed inventories and copied builder', flush=True)


def physical(bot):
    probe(bot, 'mode open-deny')
    start = len(bot.packets)
    bot.use_item_on(*craft.POS, 1, 4)
    probe(bot, 'observed', 'open CHEST/27/-/false')
    check(not any(pid == 0x39 for pid, *_ in bot.packets[start:]), 'veto leaked open')
    for block, sequence, kind, size, menu in [('chest', 5, 'CHEST', 27, 2),
                                             ('crafting_table', 6, 'WORKBENCH', 10, 12),
                                             ('barrel', 7, 'BARREL', 27, 2),
                                             ('dispenser', 8, 'DISPENSER', 9, 6),
                                             ('dropper', 9, 'DROPPER', 9, 6)]:
        if block != 'chest':
            command(bot, '/setblock 2 221 2 ' + block, 'Changed the block')
        probe(bot, 'mode open-edit')
        start = len(bot.packets)
        bot.use_item_on(*craft.POS, 1, sequence)
        table = Custom.__new__(Custom)
        table.bot, table.size = bot, size
        table.opened(start, menu, 'Allowed')
        probe(bot, 'observed', f'open {kind}/{size}/-/true')
        reconcile(table)
        check(table.slots[1] == stack('OAK_LOG', 4), 'physical open edit', block, table.slots)
        if block == 'crafting_table':
            check(table.slots[0] == stack('OAK_PLANKS', 4), 'recomputed preview')
        probe(bot, 'mode normal')
        table.click(1)
        check(table.cursor == stack('OAK_LOG', 4) and table.slots[1] == EMPTY, 'physical pickup', block)
        table.close()
    print('PASS physical open veto before packet, titles, listener writes and view identity', flush=True)


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'menu-api', USER)
    compile_plugin(out, Path(__file__).parent / 'menu-api-plugin', 'MenuProbe')
    with server(out, args, 'menu', USER) as (bot, join):
        fp.wait_initial_sync(bot)
        command(bot, f'/tp {USER} 4.5 221 4.5', 'Teleported')
        personal(bot)
        gestures(bot)
        creative(bot)
        throws(bot)
        workbench(bot)
        chest(bot)
        physical(bot)
        custom(bot, join)
    result = {'pass': True, 'checks': craft.checks}
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', result)


if __name__ == '__main__':
    main()
