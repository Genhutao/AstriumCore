"""Test in-world trading through ordinary interaction and persistent Paper villager state."""
import json
from pathlib import Path
import shutil
import functional_probe as fp
import craft_batch_probe as craft
from command_probe import wait_until
from craft_batch_probe import check, stack, EMPTY
from merchant_probe import Capture, Market, decode, disk
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage

USER = craft.OWNER
POS = (2.5, 151., .5)


def probe(bot, action='status', **wanted):
    data = command(bot, '/resident ' + action, 'RES ').decode('utf8', 'replace')
    row = dict(t.split('=', 1) for t in data.split('RES ', 1)[1].split(' end', 1)[0].split())
    check(row['error'] == '-' and all(row[k] == str(v) for k, v in wanted.items()),
          action, row, wanted)
    return row


def use(bot, wire, hand=0):
    mark = len(bot.packets)
    bot.send(0x19, fp.vi(wire) + fp.vi(2) + bytes(12) + fp.vi(hand) + b'\0')
    bot.send(0x19, fp.vi(wire) + fp.vi(0) + fp.vi(hand) + b'\0')
    return mark


class Resident(Market):
    def __init__(self, bot, wire, hand=0):
        self.bot = bot
        mark = use(bot, wire, hand)
        body = self.packet(mark, 0x39, 'villager interact')
        self.window, pos = fp.read_vi(body)
        check(fp.read_vi(body, pos)[0] == 19 and b'villager.' in body, 'menu', body)
        self.sync(mark)
        self.offers(mark)

    def offers(self, start):
        window, self.rows, self.meta = decode(self.packet(start, 0x32, 'offers'))
        check(window == self.window and self.meta[2:] == (True, True), 'metadata', self.meta)


def status(bot, target, wanted, seconds=6):
    row = wait_until(lambda: (value if (value := probe(bot))[target] == str(wanted) else None), seconds)
    return check(row, target, wanted, probe(bot))


def progression(bot, wire):
    probe(bot, 'mode cancel-interact')
    start = use(bot, wire)
    status(bot, 'clicks', 1)
    check(not any(pid == 0x39 for pid, *_ in bot.packets[start:]), 'cancelled interaction')
    probe(bot, 'mode normal')
    t = Resident(bot, wire)
    check(t.meta[:2] == (1, 0) and len(t.rows) == 2 and t.rows[0][:3] ==
          (stack('WHEAT', 20), EMPTY, stack('EMERALD')), 'novice offers', t.meta, t.rows)
    t.select(0)
    check(t.slots[:3] == [stack('WHEAT', 64), EMPTY, stack('EMERALD')], 'fill', t.slots)
    probe(bot, 'mode cancel-buy', trader=USER)
    t.unchanged(2)
    probe(bot, 'mode normal', buys=1, uses=0)
    start = len(bot.packets)
    t.click(2, mode=1)
    t.offers(start)
    check(t.slots[0] == stack('WHEAT', 4) and t.slots[38] == stack('EMERALD', 3) and
          t.meta[:2] == (1, 6) and t.rows[0][4] == 3, 'three payments', t.slots, t.rows, t.meta)
    t.select(0)
    start = len(bot.packets)
    t.click(2, mode=1)
    t.offers(start)
    check(t.slots[:3] == [EMPTY] * 3 and t.slots[38] == stack('EMERALD', 5)
          and t.meta[:2] == (1, 10), 'level xp', t.slots, t.meta)
    probe(bot, trader=USER, buys=6, uses=5, xp=10, rep=10)
    t.close()
    status(bot, 'level', 2)
    probe(bot, trader='-', offers=4, xp=10, rep=10, grants=4)
    print('PASS right-click, cancellation, five wheat transactions, reputation and promotion', flush=True)


def stock(bot, wire):
    probe(bot, 'stock 16', uses=16)
    sold = Resident(bot, wire)
    check(sold.rows[0][3] and sold.rows[0][4:6] == (16, 16), 'sold out', sold.rows[0])
    sold.close()
    probe(bot, 'mode cancel-refill')
    probe(bot, 'restock', uses=16, demand=0, restocks=0, refills=1)
    probe(bot, 'mode normal')
    probe(bot, 'restock', uses=0, demand=16, restocks=1, refills=2, price=36)
    probe(bot, 'stock 12')
    probe(bot, 'demand', uses=12, demand=24, restocks=1, refills=2)
    probe(bot, 'trust 10', trust=10)
    print('PASS sold out, vetoed and completed restock, demand-only refresh, detached reputation', flush=True)


def compete(out, bot, wire, join):
    other = join('Shopper')
    fp.wait_initial_sync(other)
    tp(bot, other, (1.5, 151., 1.5), USER)
    first = Resident(bot, wire, 1)
    check(first.rows[0][7] == -3 and first.rows[0][9] == 24, 'customer price', first.rows[0])
    row = probe(bot, price=41, trader=USER)
    start = use(other, wire)
    status(bot, 'clicks', int(row['clicks']) + 1)
    probe(bot, trader=USER)
    check(not any(pid == 0x39 for pid, *_ in other.packets[start:]), 'occupied villager')
    first.close()
    second = Resident(other, wire)
    check(second.rows[0][7] == 0 and second.rows[0][9] == 24, 'leaked reputation')
    probe(bot, price=44, trader='Shopper')
    other.close()
    status(bot, 'trader', '-')
    probe(bot, 'custom', offers=1, uses=0, price=3, rep=10, trust=10)
    t = Resident(bot, wire)
    check(t.rows[0][7] == -3 and t.rows[0][2] == stack('DIAMOND_SWORD', 1, {3: 17}),
          'customer components', t.rows)
    t.select(0)
    check(t.slots[:3] == [stack('EMERALD', 5), EMPTY, t.rows[0][2]], 'non-stackable preview', t.slots)
    probe(bot, 'mode stale', price=1)
    t.unchanged(2)
    probe(bot, 'mode normal', xp=11, uses=0, rep=10)
    # Repair a stale window after the listener updated the villager's XP.
    t.unchanged(2, state=0x7fff)
    start = len(bot.packets)
    t.click(2)
    t.offers(start)
    check(t.slots[0] == stack('EMERALD', 4) and t.cursor == t.rows[0][2] and
          t.rows[0][4] == 1 and t.meta[:2] == (2, 19), 'charged once', t.slots, t.cursor, t.meta)
    mark = len(bot.packets)
    tp(bot, bot, (11.5, 151., .5), USER)
    t.packet(mark, 0x11, 'distance close')
    probe(bot, 'save', trader='-', xp=19, uses=1, rep=12, trust=10, price=3)
    disk(out, bot, {'emerald': 4, 'diamond_sword': 1}, save=False)
    tp(bot, bot, POS, USER)
    print('PASS two players, off hand, per-player price, stale revision, paid cursor, distance close', flush=True)


def reload(out, bot, uuid):
    fp.wait_initial_sync(bot)
    row = probe(bot, uuid=uuid, job='FARMER', level=2, xp=19, offers=1, uses=1,
                trader='-', result='DIAMOND_SWORD', price=3, rep=12, trust=10, grants=0)
    wire = int(row['wire'])
    t = Resident(bot, wire)
    check(t.rows[0][7] == -3 and t.rows[0][2] == stack('DIAMOND_SWORD', 1, {3: 17})
          and t.slots.count(t.rows[0][2]) == 1 and t.slots.count(stack('EMERALD', 4)) == 1,
          'reload', t.slots, t.rows)
    t.select(0)
    t.click(2, mode=1)
    check(t.slots[0] == EMPTY and t.slots.count(t.rows[0][2]) == 5, 'after restart', t.slots)
    t.close()
    probe(bot, 'save', uses=5, xp=51, rep=20, trust=10, price=3)
    disk(out, bot, {'diamond_sword': 5}, save=False)
    print('PASS persistent UUID, trade book, reputation, component-aware inputs and inventory', flush=True)
    return wire


def careers(bot, wire):
    probe(bot, 'mode cancel-offer')
    probe(bot, 'reset', offers=0)
    start = use(bot, wire)
    status(bot, 'clicks', 2)
    check(not any(pid == 0x39 for pid, *_ in bot.packets[start:]), 'empty book')
    probe(bot, 'mode grant-edit')
    probe(bot, 'reset', offers=2, result='GOLD_INGOT')
    edited = Resident(bot, wire)
    check(edited.rows[0][:3] == (stack('WHEAT', 12), EMPTY, stack('GOLD_INGOT', 4)), 'edited trade')
    edited.close()
    probe(bot, 'mode normal')
    probe(bot, 'job NONE', offers=0, rep=20, trust=10)
    probe(bot, 'all', level=5, xp=0, offers=10, rep=20, trust=10)
    probe(bot, 'novice', level=1, job='LIBRARIAN', xp=0, offers=2, rep=20, trust=10)
    probe(bot, 'trust 0', trust=0, rep=20)
    t = Resident(bot, wire)
    row = t.rows[1]
    check(row[1] == stack('BOOK') and row[2][:2] == stack('ENCHANTED_BOOK')[:2]
          and 41 in row[2][2] and row[7] == -4, 'librarian offer', row)
    t.select(1)
    check(t.slots[:3] == [stack('EMERALD', 32), stack('BOOK', 3), row[2]], 'two inputs')
    t.click(2)
    check(t.slots[:2] == [stack('EMERALD', 32-row[0][0]+4), stack('BOOK', 2)]
          and t.cursor == row[2], 'librarian payment', t.slots, t.cursor)
    t.close()
    probe(bot, 'save', xp=1, rep=22, uses=0)
    print('PASS cancelled and replaced grants, all careers and levels, priced enchanted book', flush=True)
    return row


def replay(cap, bot, out, args, name, moves, minimum=3):
    if cap:
        evidence = out / ('replay-' + name)
        evidence.mkdir()
        return cap.verify(bot, evidence, args.java, args.stock_dir, moves, name, minimum)


def main():
    parser = arguments(__doc__)
    parser.add_argument('--stock-dir', type=Path)
    parser.add_argument('--java', type=Path, default=Path(shutil.which('java') or 'java'))
    args = parser.parse_args()
    out = stage(args, 'villager-trade', USER)
    compile_plugin(out, Path(__file__).with_name('villager-trade-plugin'), 'VillagerTradeProbe')
    cap = Capture() if args.stock_dir else None
    with server(out, args, 'resident', USER, capture=cap, MCCHAJIAN_MOBS_DISABLE='1') as (bot, join):
        fp.wait_initial_sync(bot)
        command(bot, '/fill -8 150 -8 12 150 8 stone', 'Successfully filled')
        tp(bot, bot, POS, USER)
        command(bot, '/gamemode survival ' + USER, 'Survival')
        command(bot, '/summon villager .5 151 .5', 'Summoned new')
        row = probe(bot, 'farm', job='FARMER', level=1, xp=0, offers=2, result='EMERALD')
        wire = int(row['wire'])
        progression(bot, wire)
        stock(bot, wire)
        compete(out, bot, wire, join)
        probe(bot, 'save')
    first = replay(cap, bot, out, args, 'resident', 3)
    with server(out, args, 'resume', USER, capture=cap, MCCHAJIAN_MOBS_DISABLE='1') as (bot, join):
        wire = reload(out, bot, row['uuid'])
        book = careers(bot, wire)
    second = replay(cap, bot, out, args, 'resume', 0)
    with server(out, args, 'library', USER, capture=cap, MCCHAJIAN_MOBS_DISABLE='1') as (bot, join):
        fp.wait_initial_sync(bot)
        state = probe(bot, uuid=row['uuid'], xp=1, rep=22, job='LIBRARIAN', offers=2, grants=0)
        t = Resident(bot, int(state['wire']))
        check(t.rows[1][:3] == book[:3] and t.rows[1][4] == 1 and t.rows[1][7] == -4
              and t.slots.count(book[2]) == 1, 'stored book', t.rows[1], t.slots)
        t.close()
    third = replay(cap, bot, out, args, 'library', 0, 1)
    result = dict(passed=True, checks=craft.checks, readback=[first, second, third])
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', result)


if __name__ == '__main__':
    main()
