"""Exercise the beacon payment slot, selection event and contention over real protocol 774."""
from __future__ import annotations

import json
from pathlib import Path
import time

import functional_probe as fp
from beacon_checks import POS, build, packet_tiles, player_setup, tile
from command_probe import item_spawns_since, wait_until
from dragon_battle_probe import check
from persistent_api_probe import profile
from enchanting_probe import click_raw, parse_data_all
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from wither_checks import ADMIN, BUILDER
from worldgen_probe import nbt_decode


def state(admin, action='state', **expected):
    reply = command(admin, '/beam ' + action, 'BM ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in reply.split('BM ', 1)[1].split(' end', 1)[0].split())
    for key, want in dict(errors='-', **expected).items():
        check(row.get(key) == str(want), action, key, want, row)
    return row


def wait(admin, **expected):
    deadline = time.monotonic() + 9
    while True:
        row = state(admin)
        if all(row.get(k) == str(v) for k, v in expected.items()):
            return row
        check(time.monotonic() < deadline, 'timeout', expected, row)
        time.sleep(.08)


def content(data):
    index = 0

    def vi():
        nonlocal index
        value, index = fp.read_vi(data, index)
        return value

    def item():
        nonlocal index
        count = vi()
        if not count:
            return None
        key, added, removed = vi(), vi(), vi()
        patch = {}
        check(removed == 0, 'unexpected removals', removed)
        for _ in range(added):
            kind = vi()
            check(kind in (0, 6) and kind not in patch, 'unexpected or duplicate component', kind)
            patch[kind], size = nbt_decode(data[index:], network=True)
            index += size
        return key, count, patch

    window, version, count = vi(), vi(), vi()
    check(count == 37, 'beacon slot count', count)
    slots = [item() for _ in range(37)]
    carried = item()
    check(index == len(data), 'trailing bytes', data[index:])
    return window, version, slots, carried


class Menu:
    def __init__(self, bot, seq, powers=(4, 0, 0)):
        self.bot = bot
        mark = len(bot.packets)
        bot.use_item_on(*POS, 1, seq)
        opened = bot.wait_packet(lambda p: p[0] == 0x39, 6, mark)
        check(opened, 'beacon window missing', seq, bot.error)
        self.window, index = fp.read_vi(opened[1])
        kind, index = fp.read_vi(opened[1], index)
        check(kind == 9 and b'container.beacon' in opened[1][index:], 'beacon menu ID/title', opened)
        self.sync(mark)
        self.props(mark, powers)
        check(not self.slots[0] and not self.cursor, 'another payment leaked')

    def props(self, mark, values):
        until = time.monotonic()+5
        while True:
            seen = parse_data_all([p for p in self.bot.packets[mark:]
                                   if p[0] == 0x13 and fp.read_vi(p[1])[0] == self.window])
            if seen == dict(enumerate(values)):
                return
            check(time.monotonic() < until, 'wrong beacon properties', values, seen)
            time.sleep(.02)

    def sync(self, mark):
        packet = self.bot.wait_packet(lambda p: p[0] == 0x12 and fp.read_vi(p[1])[0] == self.window, 6, mark)
        check(packet, 'no content', self.window, self.bot.error)
        _, self.version, self.slots, self.cursor = content(packet[1])

    def click(self, slot=28, button=0, mode=1, version=None):
        mark = len(self.bot.packets)
        click_raw(self.bot, self.window, self.version if version is None else version, slot, button, mode)
        self.sync(mark)

    def choose(self, primary, secondary, *, refresh=True):
        def optional(n):
            return bytes([0]) if n is None else bytes([1])+fp.vi(n)
        mark = len(self.bot.packets)
        self.bot.send(0x33, optional(primary)+optional(secondary))
        if refresh:
            self.sync(mark)
        return mark

    def close(self):
        self.bot.send(0x12, fp.vi(self.window))
        command(self.bot, '/list', ADMIN)


def prepare(admin, runner):
    return state(admin, f'setup {runner.name} ' + ' '.join(map(str, POS)))


def run(args):
    out = stage(args, 'beacon-menu', ADMIN)
    compile_plugin(out, Path(__file__).with_name('beacon-menu-plugin'), 'BeaconMenuProbe')
    report = {}

    def save(label, row):
        report[label] = row
        print('PASS', label, flush=True)

    with server(out, args, 'menu', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        runner = player_setup(admin, join)
        build(admin)
        tp(admin, runner, (.5, -55., -1.5), ADMIN)
        prepare(admin, runner)
        wait(admin, tier=4)
        state(admin, 'arm DIAMOND 1 pdc', hand='DIAMOND:1', named=1)
        state(admin, 'mode denyopen')
        mark = len(runner.packets)
        runner.use_item_on(*POS, 1, 1)
        save('cancel open', wait(admin, opens=1, view='-', gems=1))
        check(not any(p[0] == 0x39 for p in runner.packets[mark:]), 'cancelled open reached client')
        state(admin, 'mode denyclick')
        menu = Menu(runner, 2)
        original = menu.slots[28]
        check(original[:2] == (fp.item_id('DIAMOND'), 1) and b'ticket' in repr(original[2]).encode(),
              'PDC missing on wire', original)
        menu.click()
        check(menu.slots[28] == original and not menu.slots[0], 'vetoed click')
        save('cancel click', state(admin, clicks=1, gems=1, pay='-'))
        state(admin, 'mode normal')
        stale = menu.version
        menu.click()
        check(menu.slots[0] == original and not menu.slots[28], 'single payment movement', menu.slots)
        menu.click(0, version=stale)
        save('stale click preserves payment', state(admin, pay='DIAMOND:1', gems=0, marked='true'))
        for first, second in ((None, None), (1, None), (9, 9), (0, 2), (32, 0), (0, 42)):
            menu.choose(first, second)
            check(menu.slots[0] == original, 'invalid power consumed', first, second)
        save('invalid power combinations', state(admin, selections=0, p='-', pay='DIAMOND:1'))
        state(admin, 'mode cancel')
        menu.choose(0, 0)
        save('cancelled selection', state(admin, selections=1, last='speed,speed', p='-', marked='true'))
        state(admin, 'mode free')
        mark = menu.choose(0, 0)
        menu.props(mark, (4, 3, 10))
        check(menu.slots[0] == original, 'free consumed')
        save('event rewrites both powers and waives payment',
             state(admin, p='haste', s='regeneration', marked='true', view='haste,regeneration'))
        state(admin, 'mode normal')
        mark = menu.choose(4, 4)
        menu.props(mark, (4, 5, 5))
        check(menu.slots[0] is None, 'payment remained')
        check(any(row.get('primary_effect') == 'minecraft:strength' for row in packet_tiles(runner, mark)),
              'missing live tile update')
        menu.choose(2, 9)
        save('one payment and no replay', state(admin, p='strength', amp=1, s='-', pay='-', selections=3))
        menu.close()
        state(admin, view='-', gems=0, named=0)
        state(admin, 'arm STONE 1')
        menu = Menu(runner, 3, (4, 5, 5))
        menu.click(28, mode=0)
        menu.click(0, mode=0)
        check(menu.cursor[:2] == (fp.item_id('STONE'), 1) and not menu.slots[0], 'rejected payment')
        menu.choose(0, None)
        save('ordinary items rejected and cursor preserved',
             state(admin, cursor='STONE:1', pay='-', p='strength', selections=3))
        menu.close()

        # One payment and a separate cursor must survive both checkpoint
        # projection and closing. The PDC remains identical in both slots.
        state(admin, 'arm DIAMOND 3 pdc')
        menu = Menu(runner, 4, (4, 5, 5))
        menu.click(28, mode=0)
        menu.click(0, mode=0)
        check(menu.slots[0] == original and menu.cursor[1:] == (2, original[2]), 'split stack')
        state(admin, 'save', pay='DIAMOND:1', cursor='DIAMOND:2', gems=0)
        rows = profile(out, BUILDER)['Inventory']
        check(sum(it['count'] for it in rows if it['id'].endswith('diamond')) == 3 and
              'ticket' in repr(rows), 'checkpoint lost payment', rows)
        menu.close()
        save('cursor plus payment conserved on checkpoint and close',
             state(admin, view='-', gems=3, named=3, dropped=0))

        state(admin, 'arm DIAMOND 1 pdc')
        state(admin, 'mode swap')
        menu = Menu(runner, 5, (4, 5, 5))
        menu.click()
        menu.choose(2, None)
        save('listener changed the input', state(admin, pay='EMERALD:1', p='strength', selections=4))
        state(admin, 'mode close')
        mark = menu.choose(2, 2, refresh=False)
        check(runner.wait_packet(lambda p: p[0] == 0x11, 6, mark), 'listener did not close')
        save('listener closed menu before charge', state(admin, view='-', gems=1, hand='EMERALD:1', p='strength'))

        state(admin, 'arm DIAMOND 1 pdc')
        state(admin, 'mode rewrite')
        menu = Menu(runner, 6, (4, 5, 5))
        menu.click()
        menu.choose(0, None)
        save('listener rewrote tile during event',
             state(admin, p='strength', range='7.0', marked='true', pay='DIAMOND:1'))
        state(admin, 'mode breakbase')
        mark = menu.choose(0, None)
        save('removed base invalidates power before pulse',
             state(admin, p='strength', marked='true', pay='DIAMOND:1'))
        wait(admin, tier=0)
        menu.props(mark, (0, 5, 5))
        state(admin, 'mode normal')
        menu.choose(0, None)
        state(admin, p='strength', selections=7)
        tile(admin, 1, -56, 1, 'iron_block')
        wait(admin, tier=4)
        state(admin, 'mode replace')
        mark = menu.choose(0, None, refresh=False)
        check(runner.wait_packet(lambda p: p[0] == 0x11, 6, mark), 'replaced beacon left window open')
        save('identical replacement closes and returns payment once',
             wait(admin, tier=4, view='-', p='-', named=1, gems=1, dropped=0))

        state(admin, 'mode normal')
        state(admin, 'lock')
        mark = len(runner.packets)
        runner.use_item_on(*POS, 1, 7)
        check(runner.wait_text('The container is locked.', 6, mark), 'no denial')
        check(not any(p[0] == 0x39 for p in runner.packets[mark:]), 'locked window opened')
        state(admin, 'key')
        menu = Menu(runner, 8)
        check('key' in repr(menu.slots[28][2][6]), 'custom name missing from lock key')
        menu.close()
        save('key lock', state(admin, 'unlock', view='-'))

        state(admin, 'arm DIAMOND 1 pdc')
        menu = Menu(runner, 9)
        menu.click()
        mark = len(runner.packets)
        state(admin, 'power', view='strength,strength', amp=1, pay='DIAMOND:1')
        menu.props(mark, (4, 5, 5))
        save('BeaconView updates shared powers without charging', state(admin, marked='true'))
        menu.close()
        state(admin, 'arm DIAMOND 1 pdc')
        menu = Menu(runner, 10, (4, 5, 5))
        menu.click()
        other = join('SecondBuilder')
        fp.wait_initial_sync(other)
        command(admin, '/gamemode survival SecondBuilder', 'Survival')
        tp(admin, other, (1.5, -55., .5), ADMIN)
        prepare(admin, other)
        state(admin, 'arm EMERALD 1')
        second = Menu(other, 1, (4, 5, 5))
        second.click()
        mark = len(other.packets)
        menu.choose(0, 9)
        second.props(mark, (4, 1, 10))
        state(admin, view='speed,regeneration', pay='EMERALD:1', gems=0)
        mark = len(runner.packets)
        second.choose(10, None)
        menu.props(mark, (4, 11, 0))
        state(admin, pay='-', gems=0)
        second.close()
        prepare(admin, runner)
        menu.choose(2, None)
        save('two viewers share powers but only spend their own items',
             state(admin, view='resistance,-', pay='-', p='resistance', gems=0))
        menu.close()
        other.close()
        state(admin, 'arm DIAMOND 1 pdc')
        menu = Menu(runner, 11, (4, 11, 0))
        menu.click()
        state(admin, 'fill', pay='DIAMOND:1', gems=0)
        mark = len(runner.packets)
        menu.close()
        row = wait(admin, view='-', gems=0, dropped=1)
        check(wait_until(lambda: item_spawns_since(runner, mark) == 1, 5), 'no full-inventory overflow')
        save('full inventory returns one component-bearing drop', row)
        state(admin, 'reset')
        tp(admin, runner, (.5, -54., .5), ADMIN)
        wait(admin, gems=1, named=1, dropped=0)
        tp(admin, runner, (.5, -55., -1.5), ADMIN)
        state(admin, 'arm DIAMOND 1 pdc')
        menu = Menu(runner, 12, (4, 11, 0))
        menu.click()
        runner.close()
        check(wait_until(lambda: ('unregister player "'+BUILDER+'"').encode() in (out/'menu.log').read_bytes(), 15),
              'offline settlement')
        rows = profile(out, BUILDER)['Inventory']
        check(len(rows) == 1 and rows[0]['count'] == 1 and 'ticket' in repr(rows), 'disconnect inventory', rows)
        runner = join(BUILDER)
        fp.wait_initial_sync(runner)
        prepare(admin, runner)
        save('abrupt disconnect and relog', state(admin, named=1, gems=1, view='-', dropped=0))
        menu = Menu(runner, 13, (4, 11, 0))
        menu.click()
        menu.choose(7, 7)
        menu.close()
        state(admin, p='jump_boost', amp=1, gems=0)

    with server(out, args, 'restart', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        runner = player_setup(admin, join)
        tp(admin, runner, (.5, -55., -1.5), ADMIN)
        prepare(admin, runner)
        menu = Menu(runner, 1, (4, 8, 8))
        save('persisted powers and no replay after restart',
             state(admin, p='jump_boost', amp=1, view='jump_boost,jump_boost', gems=0))
        menu.close()

        # Hardware tier always comes from the pyramid, even if the last
        # saved power came from a higher tier. A rejected request spends
        # nothing and never opens a plugin bypass for an invalid selection.
        for level in (4, 3, 2):
            tile(admin, -level, POS[1]-level, -level, 'air')
        wait(admin, tier=1)
        previous = (8, 8)
        for level, payment, first, name in (
                (1, 'IRON_INGOT', 2, 'haste'), (2, 'GOLD_INGOT', 10, 'resistance'),
                (3, 'NETHERITE_INGOT', 4, 'strength'), (4, 'EMERALD', 0, 'speed')):
            if level > 1:
                tile(admin, -level, POS[1]-level, -level, 'netherite_block')
                wait(admin, tier=level)
            state(admin, 'arm '+payment+' 1')
            menu = Menu(runner, level+1, (level, *previous))
            menu.click()
            if level < 4:
                menu.choose(first, 9)
                menu.choose(first, first)
                if level < 3:
                    menu.choose(4, None)
                if level == 1:
                    menu.choose(10, None)
                    menu.choose(7, None)
                state(admin, pay=payment+':1', selections=level-1)
            secondary = 9 if level == 4 else None
            mark = menu.choose(first, secondary)
            previous = first+1, 10 if level == 4 else 0
            menu.props(mark, (level, *previous))
            check(menu.slots[0] is None and menu.slots[28] is None, 'no debit', payment)
            menu.close()
            save('tier '+str(level)+' using '+payment, state(admin, selections=level, p=name,
                 s='regeneration' if level == 4 else '-', pay='-', hand='-'))

        state(admin, 'arm DIAMOND 1 pdc')
        menu = Menu(runner, 6, (4, 1, 10))
        menu.click()
        mark = len(runner.packets)
        tp(admin, runner, (10.5, -59., .5), ADMIN)
        check(runner.wait_packet(lambda p: p[0] == 0x11, 6, mark), 'out-of-reach menu')
        menu.choose(2, None, refresh=False)
        command(runner, '/list', ADMIN)
        save('moved out of range before submit', state(admin, view='-', selections=4,
             p='speed', named=1, gems=1, dropped=0))

    (out/'result.json').write_text(json.dumps(report, indent=2)+'\n', encoding='utf8')
    print('PASS', len(report), 'beacon menu checks', out, flush=True)


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
