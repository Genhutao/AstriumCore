"""Real protocol 774 merchant purchases, Paper events, full corrections and settlement."""
from collections import Counter
import gzip
import hashlib
import json
import shutil
import sys
from pathlib import Path
import struct

import functional_probe as fp
import craft_batch_probe as craft
from craft_batch_probe import Table, check, stack, EMPTY
from grindstone_probe import content
from paper_probe_host import arguments, command, compile_plugin, server, stage
from persistent_api_probe import profile
from command_probe import item_spawns_since, wait_until
from player_death_probe import experience, orb_values

USER = craft.OWNER
SEED = [stack('EMERALD', 12), stack('BOOK', 5), stack('GOLD_INGOT', 7),
        stack('DIAMOND_SWORD', 1, {3: 2}), stack('DIAMOND_SWORD', 1, {3: 17})]
PREVIEW = [*SEED[:2], stack('DIAMOND', 2)]


def market(bot, action, expect='ok'):
    return command(bot, '/market ' + action, 'MARKET ' + action.split()[0] + ' ' + expect)


def decode(body):
    offset = 0

    def vi():
        nonlocal offset
        value, offset = fp.read_vi(body, offset)
        return value

    def flag():
        nonlocal offset
        byte = body[offset]
        check(byte in (0, 1), 'invalid flag', offset)
        offset += 1
        return bool(byte)

    def item(cost):
        if cost:
            key, count = vi(), vi()
        else:
            count, key = vi(), vi()
        added = vi()
        if not cost:
            check(vi() == 0, 'unexpected removals')
        patch = {}
        for _ in range(added):
            kind = vi()
            check(kind not in patch, 'duplicate component', kind)
            if kind in (13, 41):
                size = vi()
                patch[kind] = {vi(): vi() for _ in range(size)}
                check(len(patch[kind]) == size, 'duplicate enchantment')
            else:
                check(kind == 3, 'unexpected component', kind)
                patch[kind] = vi()
        return count, key, patch

    window = vi()
    rows = []
    for _ in range(vi()):
        first, result = item(True), item(False)
        second = item(True) if flag() else EMPTY
        sold = flag()
        terms = struct.unpack_from('>iiiifi', body, offset)
        offset += 24
        rows.append((first, second, result, sold, *terms))
    meta = vi(), vi(), flag(), flag()
    check(offset == len(body), 'trailing merchant data', body[offset:])
    return window, rows, meta


class Market(Table):
    def __init__(self, bot, action='open', title='Market'):
        self.bot = bot
        start = len(bot.packets)
        market(bot, action)
        self.opened(start, title)

    def opened(self, start, title):
        body = self.packet(start, 0x39, 'merchant window')
        self.window, pos = fp.read_vi(body)
        kind, pos = fp.read_vi(body, pos)
        raw = title.encode()
        check(kind == 19 and body[pos:] == b'\x08' + len(raw).to_bytes(2, 'big') + raw,
              'open merchant', body)
        self.sync(start)
        self.offers(start)

    def offers(self, start):
        window, rows, meta = decode(self.packet(start, 0x32, 'merchant offers'))
        check(window == self.window and len(rows) == 3 and meta == (0, 0, False, False), 'merchant data', rows, meta)
        self.rows = rows

    def sync(self, start):
        _, self.state, self.slots, self.cursor = content(self.packet(start, 0x12, 'merchant contents'))
        check(len(self.slots) == 39, 'menu layout', self.slots)

    def select(self, index):
        start = len(self.bot.packets)
        self.bot.send(0x32, fp.vi(index))
        self.sync(start)
        return start


def setup(bot, kind='text'):
    start = len(bot.packets)
    market(bot, 'setup ' + kind)
    check(bot.wait_packet(lambda p: p[0] == 0x12 and fp.read_vi(p[1])[0] == 0 and
                          content(p[1])[2][36:41] == SEED, 10, start), 'seed', bot.error)


def basic(bot):
    setup(bot)
    t = Market(bot)
    check(t.slots[:3] == [EMPTY] * 3 and t.slots[30:35] == SEED, 'initial')
    check(t.rows[0] == (stack('EMERALD', 2), stack('BOOK'), stack('DIAMOND', 2),
                        False, 0, 3, 7, -1, .5, 2), 'price components', t.rows)
    check(t.rows[1][:3] == (stack('GOLD_INGOT', 3), EMPTY, SEED[4]) and
          t.rows[2][:3] == (SEED[4], EMPTY, stack('EMERALD', 2)), 'damaged items', t.rows)
    t.select(0)
    check(t.slots[:3] == PREVIEW and t.slots[30:32] == [EMPTY] * 2, 'selection', t.slots)
    market(bot, 'state', USER + ' 0/DIAMOND uses=0/0/0 events=1/1/0/0/0 error=-')
    old = t.state
    start = len(bot.packets)
    t.click(2)
    t.offers(start)
    check(t.rows[0][4] == 1 and t.slots[:3] == [stack('EMERALD', 9), stack('BOOK', 4), PREVIEW[2]]
          and t.cursor == PREVIEW[2], 'purchase', t.rows, t.slots, t.cursor)
    t.unchanged(2, state=old)
    t.click(30)
    t.click(2, mode=1)
    check(t.slots[:3] == [stack('EMERALD', 3), stack('BOOK', 2), EMPTY] and
          t.slots[30] == stack('DIAMOND', 6) and t.cursor == EMPTY, 'stock', t.slots, t.cursor)
    t.unchanged(2)
    market(bot, 'state', USER + ' 0/- uses=3/0/0 events=1/1/3/3/0 error=-')
    t.close()
    market(bot, 'state', '- - uses=3/0/0 events=1/1/3/3/1 error=-')
    check(wait_until(lambda: any(total == 21 for _, total, _ in experience(bot, start)), 8),
          'experience pickup', experience(bot, start), orb_values(bot, start))
    check(orb_values(bot, start), 'missing experience entities')
    print('PASS prices, two costs, click, stale state, shift, exhausted stock and Paper identity', flush=True)


def gestures(bot):
    setup(bot, 'legacy')
    market(bot, 'mode deny-open')
    start = len(bot.packets)
    market(bot, 'open', 'denied')
    check(not any(pid == 0x39 for pid, *_ in bot.packets[start:]), 'denied open emitted frame')
    market(bot, 'mode rename')
    t = Market(bot, title='New title')
    start = len(bot.packets)
    market(bot, 'renamed')
    t.opened(start, 'Other title')
    market(bot, 'mode deny-select')
    t.select(1)
    check(t.slots[:3] == [EMPTY] * 3 and t.slots[30:35] == SEED, 'selection veto')
    market(bot, 'mode normal')
    t.select(99)
    check(t.slots[:3] == [EMPTY] * 3 and t.slots[30:35] == SEED, 'invalid selection')
    # No packet selects a recipe. Fill a two-input trade in reverse order.
    t.click(1, 0, 2)
    t.click(0, 1, 2)
    check(t.slots[:3] == [SEED[1], SEED[0], PREVIEW[2]], 'manual reverse', t.slots)
    market(bot, 'mode deny-click')
    t.unchanged(2)
    market(bot, 'mode cancel')
    t.unchanged(2, mode=1)
    market(bot, 'mode free-stock')
    t.click(2, button=1)
    check(t.cursor == PREVIEW[2] and t.slots[:2] == [stack('BOOK', 4), stack('EMERALD', 9)],
          'full output on right click', t.cursor, t.slots)
    market(bot, 'state', USER + ' 0/DIAMOND uses=0/0/0 events=2/1/3/2/0 error=-')
    t.click(30)
    market(bot, 'mode replace')
    t.click(2)
    check(t.cursor == stack('REDSTONE', 5) and
          t.slots[:2] == [stack('BOOK', 2), stack('EMERALD', 5)], 'listener replacement', t.cursor, t.slots)
    t.click(31)
    market(bot, 'mode touch')
    t.click(2)
    t.click(0, state=0x7fff)
    check(t.cursor == EMPTY and t.slots[:2] == [stack('BOOK', 2), stack('EMERALD', 5)] and
          t.slots[35] == stack('COPPER_INGOT'), 'listener race', t.slots, t.cursor)
    market(bot, 'mode exhaust')
    t.click(2)
    t.click(0, state=0x7fff)
    check(t.cursor == EMPTY and t.slots[:3] == [stack('BOOK', 2), stack('EMERALD', 5), EMPTY],
          'live exhaustion', t.slots)
    market(bot, 'state', USER + ' 0/- uses=3/0/0 events=2/1/6/5/0 error=-')
    t.close()
    print('PASS open veto, title, selection rejection, reversed inputs, cancellation, edits and re-entry', flush=True)


def components(bot):
    setup(bot, 'builder')
    t = Market(bot, 'builder', 'Builder')
    t.select(1)
    check(t.slots[:3] == [SEED[2], EMPTY, SEED[4]], 'single cost preview', t.slots)
    t.unchanged(2, button=1, mode=2)
    t.click(2, button=5, mode=2)
    check(t.slots[35] == SEED[4] and t.slots[0] == stack('GOLD_INGOT', 4) and t.cursor == EMPTY,
          'number key output', t.slots)
    t.click(2, mode=1)
    check(t.slots[38] == SEED[4] and t.slots[:3] == [stack('GOLD_INGOT'), EMPTY, EMPTY],
          'shift damaged output', t.slots)
    t.select(2)
    check(t.slots[:3] == [SEED[4], EMPTY, stack('EMERALD', 2)] and t.slots[33] == SEED[3],
          'component-specific choice', t.slots)
    t.click(0, 3, 2)
    check(t.slots[0] == SEED[3] and t.slots[2] == EMPTY and t.slots[33] == SEED[4],
          'wrong damage accepted', t.slots)
    t.unchanged(2)
    t.click(0, 3, 2)
    t.click(2)
    check(t.cursor == stack('EMERALD', 2) and t.slots[:3] == [EMPTY] * 3, 'redeem tool')
    market(bot, 'state', USER + ' 2/- uses=0/2/1')
    t.close()
    print('PASS typed view builder, selection, numbered key, damaged output and exact ingredient', flush=True)


def recalculation(bot):
    setup(bot)
    t = Market(bot)
    t.select(0)
    old = t.state
    start = len(bot.packets)
    market(bot, 'change')
    t.sync(start)
    t.offers(start)
    check(t.rows[0][7] == 1 and t.state != old, 'updated special price', t.rows, t.state)
    t.unchanged(2, state=old)
    t.click(2, mode=1)
    check(t.slots[:3] == [stack('EMERALD', 2), stack('BOOK', 3), EMPTY] and t.slots[38] == stack('DIAMOND', 4),
          'reprice', t.slots)
    t.close()
    print('PASS in-place recipe change updates prices, rejects stale result and recomputes affordability', flush=True)


def disk(out, bot, expected, name=USER, *, save=True):
    if save:
        market(bot, 'save')
    rows = profile(out, name)['Inventory']
    totals = Counter()
    for row in rows:
        totals[row['id'].split(':')[-1]] += row['count']
    check(totals == expected and len({r['Slot'] for r in rows}) == len(rows), 'profile', name, rows, expected)


def settlement(out, bot, join):
    setup(bot)
    other = join('SecondShopper')
    fp.wait_initial_sync(other)
    t = Market(bot)
    t.select(0)
    t.click(2)
    check(t.cursor == PREVIEW[2], 'cursor before save')
    owned = {'emerald': 9, 'book': 4, 'gold_ingot': 7, 'diamond_sword': 2, 'diamond': 2}
    disk(out, bot, owned)
    t.unchanged(2, state=0x7fff)
    check(t.cursor == PREVIEW[2] and t.slots[2] == t.cursor, 'checkpoint changed cursor')
    start = len(other.packets)
    market(bot, 'open SecondShopper', 'denied')
    check(not any(pid == 0x39 for pid, *_ in other.packets[start:]), 'stolen window')
    previous = len(bot.packets)
    market(bot, 'open SecondShopper force')
    t.packet(previous, 0x11, 'close first merchant')
    second = Market.__new__(Market)
    second.bot = other
    second.opened(start, 'Market')
    check(second.slots[:3] == [EMPTY] * 3 and second.cursor == EMPTY and second.rows[0][4] == 1,
          'prior customer leaked', second.slots)
    market(bot, 'state', 'SecondShopper 0/- uses=1/0/0')
    disk(out, bot, owned)
    other.container_close(second.window)
    command(other, '/list', 'SecondShopper')
    market(bot, 'state', '- - uses=1/0/0')
    print('PASS paid cursor and unpaid inputs in checkpoints, forced and denied competing views', flush=True)

    # Reopen on the second connection. Abrupt removal must not leave an
    # occupied merchant, duplicate its preview or lose a paid cursor.
    market(bot, 'guest SecondShopper')
    start = len(other.packets)
    market(bot, 'open SecondShopper')
    second.opened(start, 'Market')
    second.select(0)
    second.click(2)
    check(second.cursor == PREVIEW[2] and second.slots[2] == PREVIEW[2], 'guest charge', second.slots)
    other.close()
    check(wait_until(lambda: b'unregister player "SecondShopper"' in (out / 'merchant.log').read_bytes(), 15),
          'disconnect settlement')
    disk(out, bot, owned, 'SecondShopper', save=False)
    market(bot, 'state', '- - uses=2/0/0')
    restored = join('SecondShopper')
    fp.wait_initial_sync(restored)
    current = craft.PlayerMenu(restored)
    check(current.slots.count(SEED[3]) == 1 and current.slots.count(SEED[4]) == 1 and
          current.slots.count(PREVIEW[2]) == 1 and current.cursor == EMPTY, 'guest restore', current.slots)
    print('PASS disconnect, stock continuity, no phantom result, reconnect with original components', flush=True)


def death(out, bot):
    from player_death_probe import receive, respawn
    command(bot, '/gamerule keepInventory true', 'keepInventory is now set to: true')
    command(bot, '/gamerule doImmediateRespawn false', 'doImmediateRespawn is now set to: false')
    setup(bot)
    t = Market(bot)
    t.select(0)
    t.click(2)
    start = len(bot.packets)
    command(bot, '/kill ' + USER, 'Killed')
    receive(bot, 0x42, start)
    t.packet(start, 0x11, 'merchant death close')
    ids = [pid for pid, *_ in bot.packets[start:]]
    check(ids.index(0x11) < ids.index(0x42), 'late close')
    respawn(bot)
    market(bot, 'state', '- - uses=1/0/0')
    disk(out, bot, {'emerald': 9, 'book': 4, 'gold_ingot': 7, 'diamond_sword': 2, 'diamond': 2})
    print('PASS death closes trade, retains paid cursor and both inputs, ignores preview', flush=True)


def hotkeys(bot):
    from menu_api_probe import drag
    setup(bot)
    t = Market(bot)
    t.click(30)
    drag(t, 0, 0, 2)
    check(t.slots[:3] == [SEED[0], EMPTY, EMPTY] and t.cursor == EMPTY,
          'drag included derived result', t.slots, t.cursor)
    t.click(1, button=1, mode=2)
    check(t.slots[:3] == PREVIEW, 'manual preview')
    t.click(2)
    t.unchanged(30, mode=6)
    t.unchanged(2, mode=6)
    t.click(30)
    t.click(2, button=40, mode=2)
    t.close()
    current = craft.PlayerMenu(bot)
    check(current.slots[45] == current.slots[36] == PREVIEW[2], 'offhand result', current.slots)
    market(bot, 'state', '- - uses=2/0/0')
    print('PASS drag and double-click exclude result, offhand swap takes exactly one offer', flush=True)


def throw_result(bot):
    setup(bot)
    t = Market(bot)
    t.select(0)
    start = len(bot.packets)
    t.click(2, mode=4)
    check(wait_until(lambda: item_spawns_since(bot, start) == 1, 5) and
          t.slots[:2] == [stack('EMERALD', 9), stack('BOOK', 4)] and t.cursor == EMPTY,
          'dropped output', t.slots)
    market(bot, 'state', USER + ' 0/DIAMOND uses=1/0/0')
    t.close()
    print('PASS Q from result consumes the price and drops the completed output', flush=True)


def reentry(bot):
    for mode in ('close-select', 'close-buy'):
        setup(bot)
        t = Market(bot)
        if mode == 'close-buy':
            t.select(0)
        market(bot, 'mode ' + mode)
        start = len(bot.packets)
        if mode == 'close-buy':
            from enchanting_probe import click_raw
            click_raw(bot, t.window, t.state, 2, 0, 0)
        else:
            bot.send(0x32, fp.vi(1))
        t.packet(start, 0x11, 'listener close')
        market(bot, 'state', '- - uses=0/0/0')
        current = craft.PlayerMenu(bot)
        check(all(current.slots.count(item) == 1 for item in SEED) and current.cursor == EMPTY and
              PREVIEW[2] not in current.slots, 'reentrant close', mode, current.slots)
    print('PASS selection and purchase listeners closing the view before publication', flush=True)


def capacity(bot):
    setup(bot)
    t = Market(bot)
    t.select(0)
    market(bot, 'full')
    t.click(0, state=0x7fff)
    check(t.slots[:3] == PREVIEW and t.slots[3:] == [stack('STONE', 64)] * 36, 'full menu')
    t.unchanged(2, mode=1)
    t.select(1)
    check(t.slots[:3] == PREVIEW and t.cursor == EMPTY, 'partial input return')
    market(bot, 'state', USER + ' 0/DIAMOND uses=0/0/0 events=1/2/1/0/0 error=-')
    start = len(bot.packets)
    t.close()
    check(wait_until(lambda: item_spawns_since(bot, start) >= 2, 6) and item_spawns_since(bot, start) == 2,
          'fallback items', item_spawns_since(bot, start))
    print('PASS full inventory rejects batch purchase and recipe switch, returns exactly two inputs', flush=True)


class Capture:
    def __init__(self):
        self.records = {}

    def __call__(self, bot):
        packets = []
        self.records[bot] = packets
        return lambda direction, data: packets.append((direction, data))

    def verify(self, bot, root, java, directory, movements=0, name='merchant', minimum=3):
        sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'minecraft-versions'))
        from verify_native773 import official
        trace = root / (name + '.bin.gz')
        count = 0
        frames = self.records[bot]
        with gzip.open(trace, 'xb', compresslevel=1) as stream:
            for direction, data in frames:
                pid, off = fp.read_vi(data)
                stream.write(struct.pack('>cII', direction, pid, len(data) - off))
                stream.write(data[off:])
                if direction == b'C' and pid == 0x32:
                    count += 1
        check(count >= minimum and not bot.error, 'missing completed offers', count, bot.error)
        summary = official(java, directory, '1.21.11', [trace], root, expected=(1, 0, movements))
        check(summary['frames'] == len(frames), 'incomplete replay', summary)
        print('PASS stock 1.21.11', summary, flush=True)
        return dict(official=summary, offers=count, trace=hashlib.sha256(trace.read_bytes()).hexdigest())


def main():
    parser = arguments(__doc__)
    parser.add_argument('--stock-dir', type=Path, help='Directory with 1.21.11/server.jar for full codec replay')
    parser.add_argument('--java', type=Path, default=Path(shutil.which('java') or 'java'))
    args = parser.parse_args()
    cap = Capture() if args.stock_dir else None
    out = stage(args, 'merchant', USER)
    compile_plugin(out, Path(__file__).parent / 'merchant-plugin', 'MerchantProbe')
    with server(out, args, 'merchant', USER, capture=cap) as (bot, join):
        fp.wait_initial_sync(bot)
        command(bot, f'/gamemode survival {USER}', 'Survival')
        basic(bot)
        gestures(bot)
        components(bot)
        recalculation(bot)
        reentry(bot)
        settlement(out, bot, join)
        hotkeys(bot)
        death(out, bot)
        capacity(bot)
        throw_result(bot)
    verified = cap.verify(bot, out, args.java, args.stock_dir) if cap else None
    result = {'pass': True, 'checks': craft.checks, 'readback': verified}
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', result)


if __name__ == '__main__':
    main()
