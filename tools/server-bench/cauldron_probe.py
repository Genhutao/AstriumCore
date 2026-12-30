#!/usr/bin/env python3
"""Exercise cauldrons, ambient water bottles, honey harvest and retained components over 774."""
from __future__ import annotations

import struct

from command_probe import decode_block_updates, fp, pids_since, wait_until
from placement_support_probe import main, TARGET, state_of


def contents(bot, start):
    """Decode standard player inventory contents including the Water potion holder (registry id zero)."""
    for pid, body, _ in reversed(bot.packets[start:]):
        if pid != 0x12:
            continue
        window, off = fp.read_vi(body)
        _, off = fp.read_vi(body, off)
        count, off = fp.read_vi(body, off)
        if window != 0 or count != 46:
            continue
        slots = []
        for _ in range(46):
            n, off = fp.read_vi(body, off)
            item, potion = -1, None
            if n:
                item, off = fp.read_vi(body, off)
                added, off = fp.read_vi(body, off)
                removed, off = fp.read_vi(body, off)
                if removed or added > 1:
                    return []
                if added:
                    kind, off = fp.read_vi(body, off)
                    if kind != 49 or body[off] != 1:
                        return []
                    potion, off = fp.read_vi(body, off + 1)
                    if body[off:off + 3] != bytes(3):
                        return []
                    off += 3
            slots.append((item, n, potion))
        return slots
    return []


def trial(p, expect, a):
    b = p.run_bot('ProbeB', 2, timeout=90, deadline_s=240)
    try:
        fp.wait_initial_sync(b, timeout=120.0)
        seq = 9300
        world, together = 'world', True

        def move(bot, name, dimension, tag, cross=True):
            mark = len(bot.packets)
            x = 19.5 if bot is a else 22.5
            expect('move.' + tag, f'/execute in {dimension} run tp {name} {x} 224 20.5',
                   'Teleported 1 player(s) to minecraft:' + dimension)
            packets = {0x46, 0x50, 0x2c} if cross else {0x46}
            p.check(tag + '.arrived', wait_until(lambda: packets.issubset(pids_since(bot, mark)), 10.0))
            bot.move(x, 224, 20.5)

        def mode(name):
            expect('mode.' + name, '/gamemode ' + name + ' ProbeA', name.capitalize())

        def case(tag, item, prior, expected, output, *, off=False, n=1, result=None, stored=0,
                 option='normal', order=None, committed=True, ambient=False):
            nonlocal seq
            seq += 1
            which = 'off' if off else 'main'
            original = item + 'x' + str(n)
            fill, bottle = item in ('GLASS_BOTTLE', 'BUCKET'), item in ('GLASS_BOTTLE', 'WATER', 'POTION')
            reason = ('BOTTLE' if bottle else 'BUCKET') + ('_FILL' if fill else '_EMPTY')
            if ambient:
                reason = 'AMBIENT'
            if result is None:
                if not fill:
                    result = 'GLASS_BOTTLE' if bottle else 'BUCKET'
                elif bottle:
                    result = 'POTION'
                else:
                    result = 'POWDER_SNOW_BUCKET' if prior == 'p3' else 'LAVA_BUCKET' if prior == 'lava' else 'WATER_BUCKET'
            types = {'c': 'cauldron', 'lava': 'lava_cauldron', 'gold': 'gold_block',
                     'water': 'water[level=0]', 'magma': 'lava[level=0]', 'solid': 'stone',
                     'wet': 'stone_slab[type=bottom,waterlogged=true]'}
            for kind in ('beehive', 'bee_nest'):
                types.update({kind + str(i): f'{kind}[facing=west,honey_level={i}]' for i in (0, 4, 5)})
            for base, ch in [('water', 'w'), ('powder_snow', 'p')]:
                types.update({ch + str(i): f'{base}_cauldron[level={i}]' for i in range(1, 4)})
            old = int(prior[-1]) if prior[-1].isdigit() else int(prior == 'lava') * 3
            new = old + (-1 if fill else 1) if bottle else 0 if fill else 3
            order = order if order is not None else 'IL' if bottle else 'IBL'
            expect(tag + '.arm', f'/potprobe arm {which} {item} {n} {types[prior]} {option} {result} {reason} {old} {new}',
                   'CP arm ' + world + ' ' + original + ' ' + option, 6)
            ready = expect(tag + '.ready', '/potprobe status', 'CP status ' + world, 6)
            hands = lambda active: ('APPLEx7 ' + active) if off else (active + ' APPLEx7')
            p.check(tag + '.initial', '-/0 ' + hands(original) in ready and 'minecraft:' + types[prior] in ready, ready[:200])
            mark, peer = len(a.packets), len(b.packets)
            if ambient:
                a.send(0x1f, struct.pack('>ffB', 90, 0, 1))
                a.send(0x40, fp.vi(int(off)) + fp.vi(seq) + struct.pack('>ff', 180, 90))
            else:
                a.send(0x3f, fp.vi(int(off)) + struct.pack('>q', fp.pack_block_pos(*TARGET)) + fp.vi(1)
                       + struct.pack('>fff', 0.5, 0.25, 0.5) + b'\0\0' + fp.vi(seq))
            p.check(tag + '.ack', wait_until(lambda: any(pid == 4 and fp.read_vi(data)[0] == seq
                                                         for pid, data, _ in a.packets[mark:]), 4))
            after = expect(tag + '.done', '/potprobe status', 'CP status ' + world, 6)
            p.check(tag + '.events', '-' + order + '/0 ' + hands(output) + f' stored={stored} ' in after, after[:208])
            p.check(tag + '.state', 'minecraft:' + types[expected] in after, after[:208])
            if expected != prior:
                p.check(tag + '.wire', wait_until(lambda: decode_block_updates(a.packets, mark).get(TARGET)
                                                  == state_of(after), 2), decode_block_updates(a.packets, mark).get(TARGET))
            if together and expected != prior:
                p.check(tag + '.peer', wait_until(lambda: decode_block_updates(b.packets, peer).get(TARGET)
                                                  == state_of(after), 2), decode_block_updates(b.packets, peer).get(TARGET))
            else:
                p.check(tag + '.private', TARGET not in decode_block_updates(b.packets, peer))
            if committed:
                material, amount = output.split('x')
                wanted = (fp.item_id('POTION' if material == 'WATER' else material), int(amount),
                          0 if material == 'WATER' else None)
                wait_until(lambda: 0x12 in pids_since(a, mark), 1)
                items = contents(a, mark)
                p.check(tag + '.inventory', bool(items) and items[45 if off else 36] == wanted,
                        (wanted, items[45 if off else 36] if items else pids_since(a, mark)[:25]))
                if result == 'POTION' and stored:
                    p.check(tag + '.water-component', (fp.item_id('POTION'), 1, 0) in items)
            p.check(tag + '.no-peer-inventory', 0x12 not in pids_since(b, peer))

        move(a, 'ProbeA', 'overworld', 'a', False)
        move(b, 'ProbeB', 'overworld', 'b', False)
        mode('survival')
        case('water', 'WATER_BUCKET', 'c', 'w3', 'BUCKETx1')
        case('water.off', 'BUCKET', 'w3', 'c', 'WATER_BUCKETx1', off=True)
        case('water.stack', 'BUCKET', 'w3', 'c', 'BUCKETx2', n=3, stored=1)
        case('lava', 'LAVA_BUCKET', 'w1', 'lava', 'BUCKETx1', off=True)
        case('lava.off', 'BUCKET', 'lava', 'c', 'LAVA_BUCKETx1')
        case('powder', 'POWDER_SNOW_BUCKET', 'lava', 'p3', 'BUCKETx1')
        case('powder.off', 'BUCKET', 'p3', 'c', 'POWDER_SNOW_BUCKETx1', off=True)
        case('bottle.3', 'GLASS_BOTTLE', 'w3', 'w2', 'WATERx1')
        case('bottle.2', 'GLASS_BOTTLE', 'w2', 'w1', 'WATERx1', off=True)
        case('bottle.1', 'GLASS_BOTTLE', 'w1', 'c', 'GLASS_BOTTLEx2', n=3, stored=1)
        case('refill.1', 'WATER', 'c', 'w1', 'GLASS_BOTTLEx1')
        case('refill.2', 'WATER', 'w1', 'w2', 'GLASS_BOTTLEx1', off=True)
        case('refill.3', 'WATER', 'w2', 'w3', 'GLASS_BOTTLEx1')
        case('partial', 'BUCKET', 'w2', 'w2', 'BUCKETx1', order='', committed=False)
        case('not-water', 'POTION', 'c', 'c', 'POTIONx1', order='', committed=False)
        case('full', 'WATER', 'w3', 'w3', 'WATERx1', order='', committed=False)
        case('submerged', 'LAVA_BUCKET', 'c', 'c', 'LAVA_BUCKETx1', option='submerged', order='', committed=False)
        case('early', 'BUCKET', 'w3', 'w3', 'BUCKETx1', option='interact', order='I', committed=False)
        case('bucket', 'BUCKET', 'w3', 'w3', 'BUCKETx1', option='bucket', order='IB', committed=False)
        case('cancel', 'WATER_BUCKET', 'c', 'c', 'WATER_BUCKETx1', option='cancel', committed=False, off=True)
        case('bottle.cancel', 'GLASS_BOTTLE', 'w2', 'w2', 'GLASS_BOTTLEx1', option='cancel', committed=False)
        case('swap', 'WATER', 'w1', 'w1', 'BREADx3', option='swap', committed=False, off=True)
        case('stale', 'WATER_BUCKET', 'c', 'gold', 'WATER_BUCKETx1', option='stale', committed=False)
        case('foreign', 'WATER_BUCKET', 'c', 'c', 'WATER_BUCKETx1', option='invalid', committed=False)
        case('gift', 'BUCKET', 'lava', 'c', 'DIAMONDx2', option='gift')
        case('half', 'WATER_BUCKET', 'c', 'w2', 'BUCKETx1', option='half')
        case('zero', 'GLASS_BOTTLE', 'w3', 'c', 'WATERx1', option='zero', off=True)
        case('ambient.water', 'GLASS_BOTTLE', 'water', 'water', 'WATERx1', ambient=True, order='I')
        case('ambient.stack', 'GLASS_BOTTLE', 'water', 'water', 'GLASS_BOTTLEx2', n=3, ambient=True,
             order='I', stored=1, off=True)
        case('ambient.wet', 'GLASS_BOTTLE', 'wet', 'wet', 'WATERx1', ambient=True, order='I')
        case('ambient.lava', 'GLASS_BOTTLE', 'magma', 'magma', 'GLASS_BOTTLEx1', ambient=True,
             order='I', committed=False)
        case('ambient.solid', 'GLASS_BOTTLE', 'solid', 'solid', 'GLASS_BOTTLEx1', ambient=True,
             order='I', committed=False)
        case('ambient.cancel', 'GLASS_BOTTLE', 'water', 'water', 'GLASS_BOTTLEx1', ambient=True,
             order='I', committed=False, option='interact')
        case('ambient.swap', 'GLASS_BOTTLE', 'water', 'water', 'BREADx3', ambient=True,
             order='I', committed=False, option='swap_early')
        case('ambient.stale', 'GLASS_BOTTLE', 'water', 'gold', 'GLASS_BOTTLEx1', ambient=True,
             order='I', committed=False, option='change_early')
        case('hive', 'GLASS_BOTTLE', 'beehive5', 'beehive0', 'HONEY_BOTTLEx1', order='I', result='HONEY_BOTTLE')
        case('nest', 'GLASS_BOTTLE', 'bee_nest5', 'bee_nest0', 'GLASS_BOTTLEx2', n=3, order='I',
             result='HONEY_BOTTLE', off=True, stored=1)
        case('hive.cancel', 'GLASS_BOTTLE', 'beehive5', 'beehive5', 'GLASS_BOTTLEx1', order='I',
             result='HONEY_BOTTLE', option='interact', committed=False)
        case('nest.partial', 'GLASS_BOTTLE', 'bee_nest4', 'bee_nest4', 'GLASS_BOTTLEx1', order='',
             result='HONEY_BOTTLE', committed=False)
        case('nest.stale', 'GLASS_BOTTLE', 'bee_nest5', 'gold', 'GLASS_BOTTLEx1', order='I',
             result='HONEY_BOTTLE', option='change_early', committed=False)
        mode('adventure')
        case('adventure', 'BUCKET', 'w3', 'w3', 'BUCKETx1', order='', committed=False)
        mode('spectator')
        case('spectator', 'WATER_BUCKET', 'c', 'c', 'WATER_BUCKETx1', order='', committed=False)
        mode('creative')
        case('creative', 'BUCKET', 'w3', 'c', 'BUCKETx1', stored=1)
        mode('survival')
        move(a, 'ProbeA', 'the_nether', 'nether.a')
        world, together = 'world_nether', False
        case('nether.water', 'WATER_BUCKET', 'c', 'w3', 'BUCKETx1')
        expect('root', '/execute in overworld if block 19 222 20 cauldron', 'Test passed')
        move(b, 'ProbeB', 'the_nether', 'nether.b')
        together = True
        case('nether.bottle', 'GLASS_BOTTLE', 'w3', 'w2', 'WATERx1')
        move(a, 'ProbeA', 'the_end', 'end.a')
        world, together = 'world_the_end', False
        case('end.ambient', 'GLASS_BOTTLE', 'water', 'water', 'WATERx1', off=True, ambient=True, order='I')
        case('end.nest', 'GLASS_BOTTLE', 'bee_nest5', 'bee_nest0', 'HONEY_BOTTLEx1', order='I',
             result='HONEY_BOTTLE', off=True)
        case('end.lava', 'LAVA_BUCKET', 'c', 'lava', 'BUCKETx1', off=True)
        expect('nether', '/execute in the_nether if block 19 222 20 water_cauldron[level=2]', 'Test passed')
    finally:
        b.close()


if __name__ == '__main__':
    raise SystemExit(main(trial, __doc__, 'cauldron', ('cauldron-probe', 'CauldronProbe')))
