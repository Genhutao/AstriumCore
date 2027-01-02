"""Protocol 774 repair menus, with fixtures compiled against the public Paper API."""
import json
import struct
import time
from pathlib import Path

import functional_probe as fp
from enchanting_probe import click_raw, parse_data_all
from paper_probe_host import arguments, command, compile_plugin, server, stage
from player_death_probe import experience, orb_values


ADMIN = 'GrindTester'
POS = (2, -59, 0)
EMPTY = (0, 0, {})
SWORD = fp.item_id('DIAMOND_SWORD')
BOOK = fp.item_id('BOOK')
ENCHANTED = fp.item_id('ENCHANTED_BOOK')
STONE = fp.item_id('STONE')
DIRT = fp.item_id('DIRT')


def require(ok, *what):
    if not ok:
        raise AssertionError(what)


def content(body):
    """Decode every owned slot and the cursor, including both enchantment components."""
    offset = 0

    def varint():
        nonlocal offset
        value, offset = fp.read_vi(body, offset)
        return value

    def item():
        nonlocal offset
        count = varint()
        if not count:
            return EMPTY
        key = varint()
        added, removed = varint(), varint()
        require(not removed, 'removed component', removed)
        patch = {}
        for _ in range(added):
            kind = varint()
            require(kind not in patch, 'duplicate component', kind)
            if kind in (3, 19):
                patch[kind] = varint()
            elif kind == 6:
                from smithing_probe import Reader
                reader = Reader(body)
                reader.off = offset
                patch[kind] = reader.text_component()
                offset = reader.off
            elif kind == 51:
                patch[kind] = [(varint(), varint()) for _ in range(varint())]
            elif kind == 67:
                power = varint()
                require(0 <= power <= 255 and varint() == 0, 'invalid flight rocket')
                patch[kind] = power
            elif kind in (13, 41):
                size = varint()
                patch[kind] = {varint(): varint() for _ in range(size)}
                require(len(patch[kind]) == size, 'duplicate enchantment')
            else:
                raise AssertionError(('unexpected component', kind, key, body.hex()[:120]))
        return count, key, patch

    window, state, size = varint(), varint(), varint()
    slots = [item() for _ in range(size)]
    cursor = item()
    require(offset == len(body), 'trailing bytes', offset, len(body))
    return window, state, slots, cursor


def events(bot, start):
    return [(struct.unpack_from('>i', body)[0], fp.unpack_block_pos(struct.unpack_from('>Q', body, 4)[0]))
            for pid, body, _ in bot.packets[start:] if pid == 0x2d]


def wait_for(predicate, label, timeout=12):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(.025)
    raise TimeoutError(label)


class Menu:
    def __init__(self, bot, seq, kind=15, title='container.grindstone'):
        self.bot = bot
        self.start = len(bot.packets)
        bot.use_item_on(*POS, 1, seq)
        packet = bot.wait_packet(lambda p: p[0] == 0x39, 12, self.start)
        require(packet, 'no window', seq, bot.error)
        self.window, off = fp.read_vi(packet[1])
        self.kind, off = fp.read_vi(packet[1], off)
        require(self.kind == kind and title.encode() in packet[1][off:], 'menu type and title', packet)
        self.sync(self.start)

    def sync(self, start):
        packet = self.bot.wait_packet(lambda p: p[0] == 0x12 and fp.read_vi(p[1])[0] == self.window, 12, start)
        require(packet, 'no content', self.window, self.bot.error)
        _, self.state, self.slots, self.cursor = content(packet[1])
        require(len(self.slots) == 39, 'menu slot count', len(self.slots))
        if self.kind == 15:
            require(not parse_data_all(self.bot.packets[self.start:]), 'grindstone sent anvil cost')

    def click(self, slot, button=0, mode=0, state=None):
        start = len(self.bot.packets)
        click_raw(self.bot, self.window, self.state if state is None else state, slot, button, mode)
        self.sync(start)
        return start

    def close(self):
        self.bot.container_close(self.window)
        command(self.bot, '/list', ADMIN)

    def cleared(self):
        require(self.slots[:3] == [EMPTY] * 3, 'unconsumed input or stale result', self.slots[:3])

    def preview_unchanged(self):
        snapshot = (self.slots, self.cursor)
        self.click(2, state=(self.state - 1) & 0x7fff)
        require((self.slots, self.cursor) == snapshot, 'stale click changed menu', snapshot, self.slots[:3])
        require(not events(self.bot, self.start) and not orb_values(self.bot, self.start), 'preview side effects')


def setup(bot, scenario):
    command(bot, '/gstest ' + scenario, 'GS ready ' + scenario)


def assert_gained(bot, start, low, high):
    wait_for(lambda: orb_values(bot, start) and events(bot, start), 'reward and grindstone event')
    wait_for(lambda: experience(bot, start), 'XP pickup')
    # All orbs are sent in one batch, before they can be collected.
    values = [value for _, value in orb_values(bot, start)]
    effects = events(bot, start)
    require(low <= sum(values) <= high, 'reward range', low, high, values)
    require(effects == [(1042, POS)], 'level event', effects)
    print('PASS grindstone xp', values, 'total', sum(values), 'expected', low, high, flush=True)
    return sum(values)


def tool_scenario(bot):
    setup(bot, 'tools')
    menu = Menu(bot, 1)
    # A dirt stack cannot be inserted, even via a hotbar SWAP.
    menu.click(0, 2, 2)
    require(menu.slots[0] == EMPTY and menu.slots[32] == (1, DIRT, {}), 'invalid input accepted')
    menu.click(30, mode=1)
    require(menu.slots[0] == (1, SWORD, {3: 1350, 13: {33: 2, 41: 1}, 19: 31}),
            'source tool', menu.slots[0])
    require(menu.slots[2] == (1, SWORD, {3: 1350, 13: {41: 1}, 19: 1}),
            'single tool preview', menu.slots[2])
    menu.click(31, mode=1)
    result = (1, SWORD, {3: 1161, 13: {2: 1, 41: 1}, 19: 3})
    require(menu.slots[2] == result, 'two tool preview', menu.slots[:3])
    menu.preview_unchanged()
    start = menu.click(2, mode=1)
    menu.cleared()
    require(menu.slots.count(result) == 1 and menu.cursor == EMPTY, 'shift ownership', menu.slots, menu.cursor)
    menu.click(2, mode=1)
    menu.cleared()
    require(menu.slots.count(result) == 1, 'double take', menu.slots)
    xp = assert_gained(bot, start, 9, 17)
    menu.close()
    print('PASS invalid input, both tool previews, stale and repeated take, curse merge and repair cost')
    return xp


def book_scenario(bot):
    setup(bot, 'book')
    menu = Menu(bot, 2)
    menu.click(30)
    require(menu.cursor == (1, ENCHANTED, {41: {33: 2}}), 'stored cursor', menu.cursor)
    menu.click(1)
    require(menu.slots[0] == EMPTY and menu.slots[2] == (1, BOOK, {}), 'right book', menu.slots[:3])
    menu.preview_unchanged()
    start = menu.click(2)
    menu.cleared()
    require(menu.cursor == (1, BOOK, {}), 'book conversion', menu.cursor)
    xp = assert_gained(bot, start, 6, 11)
    menu.click(30)
    menu.close()
    print('PASS right-only input, stored enchantment removed and converted to a book')
    return xp


def pair_scenario(bot):
    setup(bot, 'full')
    menu = Menu(bot, 3)
    menu.click(0, 0, 2)
    menu.click(1, 1, 2)
    require(menu.slots[2] == (2, STONE, {}), 'two identical non-tools', menu.slots[:3])
    command(bot, '/gstest seal', 'GS sealed')
    menu.click(2, mode=1)
    require(menu.slots[:3] == [(1, STONE, {13: {33: 1}})] * 2 + [(2, STONE, {})]
            and menu.slots[32] == (63, STONE, {}) and menu.slots.count((64, DIRT, {})) == 35,
            'partial shift transfer', menu.slots)
    menu.preview_unchanged()
    start = menu.click(2, button=1)
    menu.cleared()
    require(menu.cursor == (2, STONE, {}), 'right click split derived result', menu.cursor)
    xp = assert_gained(bot, start, 1, 1)
    # Free a slot with a real command before closing, keeping the next fixture independent.
    command(bot, '/clear ' + ADMIN + ' dirt', 'Cleared')
    menu.click(30)
    menu.close()
    print('PASS nearly-full inventory, rollback and atomic right-click take of both items')
    return xp


def save_input(bot):
    setup(bot, 'cursed')
    menu = Menu(bot, 4)
    menu.click(30, mode=1)
    require(menu.slots[2] == (1, ENCHANTED, {19: 1, 41: {41: 1}}), 'cursed preview', menu.slots[:3])
    menu.close()
    command(bot, '/gstest verify', 'GS books=1')
    require(not orb_values(bot, menu.start) and not events(bot, menu.start), 'close paid XP')
    print('PASS closing a preview returns the original stored book exactly once')


def reload_input(bot):
    command(bot, '/gstest verify', 'GS books=1')
    menu = Menu(bot, 5)
    original = (1, ENCHANTED, {41: {33: 2, 41: 1}})
    require(menu.slots.count(original) == 1, 'reloaded book', menu.slots)
    menu.click(menu.slots.index(original), mode=1)
    start = menu.click(2, mode=1)
    menu.cleared()
    cursed = (1, ENCHANTED, {19: 1, 41: {41: 1}})
    require(menu.slots.count(cursed) == 1, 'lost curse', menu.slots)
    xp = assert_gained(bot, start, 6, 11)
    menu.click(menu.slots.index(cursed), mode=1)
    start = menu.click(2, mode=1)
    menu.cleared()
    command(bot, '/list', ADMIN)
    require(menu.slots.count(cursed) == 1 and not orb_values(bot, start) and events(bot, start) == [(1042, POS)],
            'curse-only grinding', menu.slots, orb_values(bot, start), events(bot, start))
    menu.close()
    print('PASS stored book on restart and curse-only zero XP')
    return xp


def transfer(bot):
    command(bot, '/setblock 2 -59 0 anvil', 'Changed the block')
    command(bot, '/xp add ' + ADMIN + ' 10 levels', '10')
    setup(bot, 'transfer')
    menu = Menu(bot, 6, 8, 'container.repair')
    menu.click(30, mode=1)
    menu.click(31, mode=1)
    result = (1, SWORD, {13: {33: 2}, 19: 1})
    require(menu.slots[2] == result, 'anvil stored book preview', menu.slots[:3])
    menu.click(2, mode=1)
    menu.cleared()
    require(menu.slots.count(result) == 1, 'anvil transfer', menu.slots)
    menu.close()
    print('PASS anvil applies a stored enchantment and increases prior work')


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'grindstone', ADMIN)
    compile_plugin(out, Path(__file__).parent / 'grindstone-plugin', 'GrindstoneProbe')
    result = {}
    with server(out, args, 'initial', ADMIN) as (bot, _):
        fp.wait_initial_sync(bot)
        command(bot, '/setblock 2 -59 0 grindstone', 'Changed the block')
        command(bot, '/gamemode survival', 'Survival')
        result['tools'] = tool_scenario(bot)
        result['book'] = book_scenario(bot)
        result['pair'] = pair_scenario(bot)
        save_input(bot)
    with server(out, args, 'restart', ADMIN) as (bot, _):
        fp.wait_initial_sync(bot)
        result['reload'] = reload_input(bot)
        transfer(bot)
    result['pass'] = True
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', out / 'result.json')


if __name__ == '__main__':
    main()
