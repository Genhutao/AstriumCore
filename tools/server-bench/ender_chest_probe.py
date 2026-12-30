"""Personal storage across plugins, simultaneous PLAY menus, dimensions and restarts."""
import gzip
import json
from pathlib import Path
import re
import struct

import functional_probe as fp
from biome_storage_probe import compound, integer, listing, tag, text
from enchanting_probe import click_raw
from grindstone_probe import content, EMPTY
from managed_dimension_probe import travel
from paper_probe_host import arguments, command, compile_plugin, server, stage
from persistent_api_probe import player_file, profile

OWNER, GUEST, FOREIGN = 'ChestOwner', 'ChestGuest', 'ChestOther'
POS = (2, 221, 2)
STONE = (8, fp.item_id('STONE'), {})
DIRT = (7, fp.item_id('DIRT'), {})
SWORD = (1, fp.item_id('DIAMOND_SWORD'), {3: 53})
EMERALD = fp.item_id('EMERALD')
checks = plugin_checks = 0


def check(ok, *context):
    global checks
    checks += 1
    if not ok:
        raise AssertionError(context)
    return ok


def plugin(bot, action, name=OWNER):
    global plugin_checks
    key = name + ' ' + action
    reply = command(bot, '/enderprobe ' + key, 'ENDER ' + key + ' ok')
    plugin_checks += int(check(re.search(rb' ok (\d+)', reply), 'no check count', reply)[1])


def packet(bot, start, pid, pred, label):
    found = bot.wait_packet(lambda p: p[0] == pid and pred(p[1]), start=start, timeout=12)
    return check(found, label, bot.error)[1]


def lid(body):
    return (fp.unpack_block_pos(struct.unpack_from('>Q', body)[0]), body[8], body[9], fp.read_vi(body, 10)[0])


def watch(bot, start, viewers):
    packet(bot, start, 7, lambda data: lid(data) == (POS, 1, viewers, 399), ('lid', viewers))


def sounds(bot, start):
    return [fp.read_vi(body)[0] for pid, body, _ in bot.packets[start:]
            if pid == 0x73 and fp.read_vi(body)[0] in (553, 554)]


def ack(bot, start, seq):
    packet(bot, start, 4, lambda data: fp.read_vi(data)[0] == seq, ('ack', seq))


def blocked(bot, seq):
    start = len(bot.packets)
    bot.use_item_on(*POS, 1, seq)
    ack(bot, start, seq)
    command(bot, '/list', OWNER)
    check(not any(pid == 0x39 for pid, *_ in bot.packets[start:]), 'unexpected window', seq)
    check(sounds(bot, start) == [], 'sound for blocked open')


class Chest:
    def __init__(self, bot, sequence):
        self.bot = bot
        self.start = len(bot.packets)
        bot.use_item_on(*POS, 1, sequence)
        body = packet(bot, self.start, 0x39, lambda _: True, ('open', sequence))
        self.window, off = fp.read_vi(body)
        check(fp.read_vi(body, off)[0] == 2 and b'container.enderchest' in body, 'wrong menu')
        self.sync(self.start)
        ack(bot, self.start, sequence)

    def sync(self, start):
        body = packet(self.bot, start, 0x12, lambda data: fp.read_vi(data)[0] == self.window, 'contents')
        _, self.state, self.slots, self.cursor = content(body)
        check(len(self.slots) == 63, 'shape', len(self.slots))

    def click(self, slot, button=0, mode=0, state=None):
        start = len(self.bot.packets)
        click_raw(self.bot, self.window, self.state if state is None else state, slot, button, mode)
        self.sync(start)

    def close(self):
        self.bot.container_close(self.window)
        command(self.bot, '/list', OWNER)

    def forced(self, start):
        packet(self.bot, start, 0x11, lambda data: fp.read_vi(data)[0] == self.window, 'forced close')

    def expect(self):
        check(self.slots[0] == STONE and self.slots[26] == SWORD and self.slots[6] == (5, EMERALD, {}),
              'restored contents', self.slots[:27])
        check(self.slots.count(EMPTY) == 60 and self.cursor == EMPTY, 'ownership', self.slots)


def command_slots(own, peer):
    """Changing a live personal menu must advance that viewer's state and reject old clicks."""
    def edit(menu, line, expected):
        start, state = len(menu.bot.packets), menu.state
        command(own.bot, line, expected)
        menu.sync(start)
        check(menu.state != state and menu.cursor == EMPTY, 'command menu refresh', line, menu.state)
        return state

    stale = edit(own, f'/item replace entity {OWNER} enderchest.23 from entity {OWNER} enderchest.26',
                 'Replaced enderchest.23')
    check(own.slots[23] == own.slots[26] == SWORD, 'command copy lost damage')
    own.click(23, state=stale)
    check(own.slots[23] == SWORD and own.cursor == EMPTY, 'stale command click')
    edit(own, f'/loot replace entity {OWNER} enderchest.22 2 loot minecraft:carve/pumpkin',
         'Replaced 2 slot(s)')
    check(own.slots[22] == (4, fp.item_id('PUMPKIN_SEEDS'), {}) and own.slots[23] == EMPTY,
          'command range', own.slots[22:24])
    edit(peer, f'/item replace entity {GUEST} enderchest.25 from entity {OWNER} enderchest.26',
         'Replaced enderchest.25')
    check(peer.slots[25] == SWORD and peer.slots[22:24] == [EMPTY, EMPTY] and peer.slots[0] == DIRT,
          'guest command target', peer.slots[:27])
    edit(own, f'/item clear {OWNER} enderchest.22', 'Cleared enderchest.22')
    check(own.slots[22:26] == [EMPTY] * 4 and own.slots[26] == SWORD, 'owner slot isolation')
    edit(peer, f'/item clear {GUEST} enderchest.25', 'Cleared enderchest.25')
    check(peer.slots[:27] == [DIRT] + [EMPTY] * 26, 'guest clear isolation')
    print('PASS command edits refresh only the target menu, reject stale clicks and preserve components', flush=True)


def setup(bot, name):
    command(bot, f'/tp {name} 4.5 221 4.5', 'Teleported')
    plugin(bot, 'new', name)


def block(bot, key, y=221):
    command(bot, f'/setblock 2 {y} 2 {key}', 'Changed the block')


def verify_profile(out):
    verify_saved_items(profile(out, OWNER), profile(out, GUEST))


def verify_saved_items(owner, guest):
    items = {e['Slot']: e for e in owner['EnderItems']}
    check(sorted(items) == [0, 6, 26] and not owner['Inventory'], 'sparse EnderItems', owner)
    check(items[0]['count'] == 8 and items[0]['id'] == 'minecraft:stone', 'stack', items)
    check(items[6]['count'] == 5 and items[6]['id'] == 'minecraft:emerald', 'plugin stack')
    check(items[26]['components']['minecraft:damage'] == 53, 'lost damage', items)
    check(guest['EnderItems'] == [{'Slot': 0, 'count': 7, 'id': 'minecraft:dirt'}], 'guest disk', guest)
    check(not guest['Inventory'], 'guest duplication')


def crafting(out, bot):
    block(bot, 'crafting_table')
    plugin(bot, 'craft')
    start = len(bot.packets)
    bot.use_item_on(*POS, 1, 2)
    data = packet(bot, start, 0x39, lambda _: True, 'workbench')
    window, off = fp.read_vi(data)
    check(fp.read_vi(data, off)[0] == 12, 'crafting menu')
    def sync(start):
        data = packet(bot, start, 0x12, lambda v: fp.read_vi(v)[0] == window, 'crafting content')
        return content(data)[1:]
    state, slots, cursor = sync(start)
    log = (2, fp.item_id('OAK_LOG'), {})
    planks = (4, fp.item_id('OAK_PLANKS'), {})
    check(len(slots) == 46 and slots[38] == log, 'log placement', slots)
    start = len(bot.packets)
    click_raw(bot, window, state, 38, 0, 1)
    state, slots, cursor = sync(start)
    check(slots[0] == planks and slots[1] == log and slots[38] == EMPTY and cursor == EMPTY, 'preview', slots)
    plugin(bot, 'deferred')
    def disk():
        rows = profile(out, OWNER)['Inventory']
        check(sorted((e['id'], e['count']) for e in rows) == [('minecraft:oak_log', 2), ('minecraft:stone', 8)],
              'lost crafting inputs or copied preview', rows)
    disk()
    bot.container_close(window)
    command(bot, '/list', OWNER)
    plugin(bot, 'crafted')
    disk()
    print('PASS crafting preview excluded, grid returned once and checkpointed', flush=True)


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'ender-chest', OWNER)
    compile_plugin(out, Path(__file__).parent / 'ender-chest-plugin', 'EnderProbe')
    with server(out, args, 'dual', OWNER) as (a, join):
        fp.wait_initial_sync(a)
        b = join(GUEST)
        fp.wait_initial_sync(b)
        setup(a, OWNER)
        setup(a, GUEST)
        block(a, 'ender_chest')
        block(a, 'stone', 222)
        blocked(a, 1)
        block(a, 'glass', 222)
        observe = len(b.packets)
        own = Chest(a, 2)
        watch(b, observe, 1)
        check(own.slots[:27] == [EMPTY] * 27 and own.slots[54] == STONE and own.slots[56] == SWORD,
              'initial items', own.slots)
        peer = Chest(b, 1)
        check(peer.slots[:27] == [EMPTY] * 27 and peer.slots[54] == DIRT, 'peer initial', peer.slots)
        watch(a, own.start, 2)
        plugin(a, 'view')
        plugin(a, 'view', GUEST)
        before = own.state
        own.click(54, mode=1)
        check(own.slots[0] == STONE and own.slots[54] == EMPTY and own.cursor == EMPTY, 'shift in')
        own.click(0, mode=1, state=before)
        check(own.slots[0] == STONE and own.slots.count(STONE) == 1, 'stale state')
        own.click(26, button=2, mode=2)
        check(own.slots[26] == SWORD and own.slots[56] == EMPTY, 'damage via number key', own.slots)
        own.click(26)
        check(own.slots[26] == EMPTY and own.cursor == SWORD, 'damaged cursor')
        own.click(26)
        check(own.slots[26] == SWORD and own.cursor == EMPTY, 'damaged cursor return')
        peer.click(54, mode=1)
        check(peer.slots[:27] == [DIRT] + [EMPTY] * 26 and peer.slots[54] == EMPTY, 'peer isolation')
        command_slots(own, peer)
        for action in ('add', 'borrow'):
            start = len(a.packets)
            stale = own.state
            plugin(a, action)
            own.sync(start)
            expected = (4 if action == 'add' else 5, EMERALD, {})
            check(own.slots[6] == expected, 'plugin edit', action, own.slots[6])
            own.click(6, state=stale)
            check(own.slots[6] == expected and own.cursor == EMPTY, 'stale plugin click', action)
        start = len(a.packets)
        peer.close()
        watch(a, start, 1)
        check(sounds(a, own.start) == [554], 'not first or last', sounds(a, own.start))
        plugin(a, 'closed', GUEST)
        start = len(b.packets)
        own.close()
        watch(b, start, 0)
        packet(b, start, 0x73, lambda body: fp.read_vi(body)[0] == 553, 'last opener sound')
        check(sounds(b, observe) == [554, 553], 'lid sound sequence', sounds(b, observe))
        plugin(a, 'closed')
        plugin(a, 'saved')
        plugin(a, 'saved', GUEST)
        verify_profile(out)
        print('PASS two players, shared lid, isolated items, metadata, stale states and manual reload', flush=True)
        own = Chest(a, 3)
        own.expect()
        start = len(a.packets)
        plugin(a, 'close')
        own.forced(start)
        plugin(a, 'closed')
        own = Chest(a, 4)
        start = len(a.packets)
        block(a, 'air')
        own.forced(start)
        plugin(a, 'closed')
        plugin(a, 'verify')
        print('PASS API close and broken target', flush=True)
        travel(a, 1)
        block(a, 'ender_chest')
        observe = len(b.packets)
        own = Chest(a, 5)
        own.expect()
        plugin(a, 'view')
        start = len(a.packets)
        travel(a, 2)
        own.forced(start)
        plugin(a, 'closed')
        block(a, 'ender_chest')
        own = Chest(a, 6)
        own.expect()
        own.close()
        check(not sounds(b, observe), 'cross-dimension sound')
        check(not any(pid == 7 and lid(body)[0] == POS for pid, body, _ in b.packets[observe:]),
              'cross-dimension block event')
        path = player_file(out, OWNER)
        original = path.read_bytes()
        raw = gzip.decompress(original)
        check(raw.count(b'minecraft:emerald') == 1, 'fixture')
        path.write_bytes(gzip.compress(raw.replace(b'minecraft:emerald', b'minecraft:missing')))
        try:
            plugin(a, 'unchanged')
        finally:
            path.write_bytes(original)
        print('PASS dimension changes and rejected reload', flush=True)
        command(a, f'/item replace entity {OWNER} enderchest.23 with apple 2', 'Replaced enderchest.23')
    profile_before_restart = profile(out, OWNER)
    marker = [entry for entry in profile_before_restart['EnderItems'] if entry['Slot'] == 23]
    check(marker == [{'Slot': 23, 'id': 'minecraft:apple', 'count': 2}], 'command marker on disk', marker)
    profile_before_restart['EnderItems'].remove(marker[0])
    verify_saved_items(profile_before_restart, profile(out, GUEST))
    extra = tag(1, 'Slot', b'\x02') + tag(8, 'id', text('example:missing')) + integer('count', 2)
    protected = listing('EnderItems', 10, [extra + integer('opaque', 45) + b'\x00'])
    old = player_file(out, FOREIGN)
    old.write_bytes(gzip.compress(compound('', protected + integer('foreign', 79))))
    with server(out, args, 'cold', OWNER) as (a, join):
        fp.wait_initial_sync(a)
        fp.wait_initial_sync(join(GUEST))
        fp.wait_initial_sync(join(FOREIGN))
        command(a, f'/execute if items entity {OWNER} enderchest.23 apple', 'Test passed, count: 2')
        command(a, f'/item clear {OWNER} enderchest.23', 'Cleared enderchest.23')
        for action in (f'/data get entity {FOREIGN} EnderItems',
                       f'/item clear {FOREIGN} enderchest.2',
                       f'/item replace entity {FOREIGN} enderchest.2 with stone',
                       f'/loot replace entity {FOREIGN} enderchest.2 1 loot minecraft:carve/pumpkin'):
            command(a, action, 'Ender chest unavailable')
        print('PASS command item persisted through reboot and protected EnderItems reject reads and changes',
              flush=True)
        plugin(a, 'verify')
        plugin(a, 'verify', GUEST)
        plugin(a, 'protected', FOREIGN)
        own = Chest(a, 1)
        own.expect()
        own.click(0)
        check(own.cursor == STONE and own.slots[0] == EMPTY, 'cursor')
        plugin(a, 'deferred')
        held = profile(out, OWNER)
        check(sum(e['count'] for e in held['Inventory'] if e['id'] == 'minecraft:stone') == 8, 'cursor snapshot')
        check(all(e['Slot'] != 0 for e in held['EnderItems']), 'carried item duplicated')
        own.close()
        plugin(a, 'returned')
        plugin(a, 'closed')
        crafting(out, a)
    owner = profile(out, OWNER)
    check(sum(e['count'] for e in owner['Inventory'] if e['id'] == 'minecraft:stone') == 8, 'cursor disk')
    check(len(owner['EnderItems']) == 2 and all(e['Slot'] != 0 for e in owner['EnderItems']), 'stale disk')
    check(protected in gzip.decompress(old.read_bytes()) and profile(out, FOREIGN)['foreign'] == 79,
          'unreadable inventory lost')
    result = {'pass': True, 'checks': checks, 'plugin_checks': plugin_checks, 'players': 3, 'worlds': 3}
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', result)


if __name__ == '__main__':
    main()
