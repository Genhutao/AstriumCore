#!/usr/bin/env python3
"""Real 774 bucket use, including 0x40 aim, block CAS, both hands, listeners and isolated dimensions."""
from __future__ import annotations

import re
import struct

from arrow_checks import removed

from command_probe import decode_block_updates, fp, pids_since, wait_until
from placement_support_probe import main, TARGET, state_of
from vertical_placement_probe import dropped


def slot_updates(bot, start, index):
    updates = []
    for pid, body, _ in bot.packets[start:]:
        if pid not in (0x12, 0x14, 0x6a):
            continue
        if pid == 0x6a:
            slot, off = fp.read_vi(body)
            if slot != index:
                continue
            amount, off = fp.read_vi(body, off)
            item = fp.read_vi(body, off)[0] if amount else -1
            updates.append((amount, item))
            continue
        window, off = fp.read_vi(body)
        if window:
            continue
        _, off = fp.read_vi(body, off)
        if pid == 0x14:
            slot = struct.unpack_from('>h', body, off)[0]
            off += 2
            indices = (slot,)
        else:
            count, off = fp.read_vi(body, off)
            indices = range(count)
        for slot in indices:
            amount, off = fp.read_vi(body, off)
            item = -1
            if amount:
                item, off = fp.read_vi(body, off)
                added, off = fp.read_vi(body, off)
                removed, off = fp.read_vi(body, off)
                if added or removed:
                    break  # The probe uses only plain stacks.
            if slot == (45 if index == 40 else 36 + index):
                updates.append((amount, item))
                break
    return updates


def trial(p, expect, a):
    b = p.run_bot('ProbeB', 2, timeout=90, deadline_s=240)
    try:
        fp.wait_initial_sync(b, timeout=120.0)
        seq = 8600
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
                 source='same', option='normal', attempts=1, changed=True, drop=False):
            nonlocal seq
            seq += 1
            which = 'off' if off else 'main'
            result = result or ('BUCKET' if item != 'BUCKET' else 'WATER_BUCKET')
            expect(tag + '.arm', f'/bucketprobe arm {which} {item} {n} {prior} {option} {source} {result}',
                   'BP arm ' + world + ' ' + item + ' ' + option, 5)
            if option == 'chest':
                expect(tag + '.payload', '/item replace block 19 222 20 container.0 with apple[custom_data={origin:32}] 3',
                       'Replaced container.0')
            before = expect(tag + '.ready', '/bucketprobe status', 'BP status ' + world, 5)
            initial = item + 'x' + str(n)
            hands = lambda active: ('APPLEx7 ' + active) if off else (active + ' APPLEx7')
            p.check(tag + '.initial', '0/0/0 ' + hands(initial) in before, before[:200])
            # The last movement rotation deliberately disagrees with the use packet.
            a.send(0x1f, struct.pack('>ffB', 90, 0, 1))
            if option == 'sneak':
                a.send(0x2a, b'\x20')
            if option == 'pair':
                first = len(a.packets)
                pos = (19, 221, 20)
                a.send(0x3f, fp.vi(int(off)) + struct.pack('>q', fp.pack_block_pos(*pos)) + fp.vi(1)
                       + struct.pack('>fff', 0.5, 1, 0.5) + b'\0\0' + fp.vi(seq))
                p.check(tag + '.first-ack', wait_until(lambda: any(pid == 4 and fp.read_vi(data)[0] == seq
                                                                   for pid, data, _ in a.packets[first:]), 2))
                expect(tag + '.passed', '/bucketprobe status', '0/0/0 ' + hands(initial), 5)
                seq += 1
            mark, peer = len(a.packets), len(b.packets)
            pitch = -90 if source == 'miss' else 90
            a.send(0x40, fp.vi(int(off)) + fp.vi(seq) + struct.pack('>ff', 180, pitch))
            p.check(tag + '.ack', wait_until(lambda: any(pid == 4 and fp.read_vi(data)[0] == seq
                                                         for pid, data, _ in a.packets[mark:]), 4))
            if option == 'sneak':
                a.send(0x2a, b'\0')
            after = expect(tag + '.done', '/bucketprobe status', 'BP status ' + world, 5)
            p.check(tag + '.events', f'1/{attempts}/0 ' + hands(output) + f' stored={stored} ' in after, after[:204])
            p.check(tag + '.world', expected in after and
                    (state_of(before) != state_of(after)) == changed, (before[:190], after[:190]))
            if option == 'chest':
                expect(tag + '.contents', '/execute if items block 19 222 20 container.0 apple[custom_data~{origin:32}]',
                       'Test passed, count: 3')
                if item == 'WATER_BUCKET':
                    expect(tag + '.preserve', '/clone 19 222 20 19 222 20 19 222 17', 'Successfully cloned 1 block(s)')
            if option == 'sneak':
                expect(tag + '.support', '/execute if block 19 221 20 stone_slab[waterlogged=false]', 'Test passed')
            if option == 'support':
                p.check(tag + '.support', 'floor=IRON_BLOCK' in after, after[:200])
            if changed:
                # A tick flush can trail the plugin's command response.
                p.check(tag + '.own-block', wait_until(lambda: decode_block_updates(a.packets, mark).get(TARGET)
                                                        == state_of(after), 2),
                        decode_block_updates(a.packets, mark).get(TARGET))
            if together and changed:
                p.check(tag + '.peer', wait_until(lambda: decode_block_updates(b.packets, peer).get(TARGET)
                                                   == state_of(after), 2),
                        decode_block_updates(b.packets, peer).get(TARGET))
            else:
                p.check(tag + '.private', TARGET not in decode_block_updates(b.packets, peer),
                        decode_block_updates(b.packets, peer).get(TARGET))
            if drop:
                p.check(tag + '.drop', wait_until(lambda: len(dropped(a, mark)) == 1, 2)
                        and dropped(a, mark) == [(1, fp.item_id(result))], dropped(a, mark))
                reply = expect(tag + '.overflow', '/bucketprobe overflow', 'BP overflow ' + result + ' id=')
                match = re.search(r'BP overflow \w+ id=(\d+)', reply)
                p.check(tag + '.removed', bool(match and wait_until(
                    lambda: removed(a, mark, int(match[1])), 3)), reply[:160])
            if initial != output:
                material, amount = output.split('x')
                wanted = (int(amount), fp.item_id(material))
                seen = lambda: slot_updates(a, mark, 40 if off else 0)
                p.check(tag + '.inventory', wait_until(lambda: bool(seen()) and seen()[-1] == wanted, 1.3),
                        (wanted, seen()))
            p.check(tag + '.no-peer-slot', not slot_updates(b, peer, 40 if off else 0))

        move(a, 'ProbeA', 'overworld', 'a', False)
        move(b, 'ProbeB', 'overworld', 'b', False)
        mode('survival')
        case('water.place', 'WATER_BUCKET', 'air', 'minecraft:water[level=0]', 'BUCKETx1', source='floor')
        case('water.main-pair', 'WATER_BUCKET', 'air', 'minecraft:water[level=0]', 'BUCKETx1', option='pair', source='floor')
        case('water.off-pair', 'WATER_BUCKET', 'air', 'minecraft:water[level=0]', 'BUCKETx1',
             option='pair', source='floor', off=True)
        case('water.fill', 'BUCKET', 'water', 'minecraft:air', 'WATER_BUCKETx1', off=True)
        case('water.stack', 'BUCKET', 'water', 'minecraft:air', 'BUCKETx2', n=3, stored=1)
        case('water.overflow', 'BUCKET', 'water', 'minecraft:air', 'BUCKETx1', n=2, option='full', off=True, drop=True)
        case('lava.place', 'LAVA_BUCKET', 'air', 'minecraft:lava[level=0]', 'BUCKETx1', source='floor', off=True)
        case('lava.fill', 'BUCKET', 'lava', 'minecraft:air', 'LAVA_BUCKETx1', result='LAVA_BUCKET')
        case('powder.place', 'POWDER_SNOW_BUCKET', 'air', 'minecraft:powder_snow', 'BUCKETx1', source='floor')
        case('powder.fill', 'BUCKET', 'powder_snow', 'minecraft:air', 'POWDER_SNOW_BUCKETx1',
             off=True, result='POWDER_SNOW_BUCKET')
        case('slab.place', 'WATER_BUCKET', 'stone_slab[type=bottom]', 'waterlogged=true', 'BUCKETx1', off=True)
        case('slab.fill', 'BUCKET', 'stone_slab[type=bottom,waterlogged=true]', 'waterlogged=false', 'WATER_BUCKETx1')
        case('stairs.place', 'WATER_BUCKET', 'oak_stairs', 'waterlogged=true', 'BUCKETx1')
        case('stairs.fill', 'BUCKET', 'oak_stairs[waterlogged=true]', 'waterlogged=false', 'WATER_BUCKETx1')
        case('wet.repeat', 'WATER_BUCKET', 'stone_slab[type=top,waterlogged=true]', 'waterlogged=true',
             'BUCKETx1', changed=False)
        expect('wet.above', '/execute if block 19 223 20 air', 'Test passed')
        case('wet.sneak', 'WATER_BUCKET', 'air', 'minecraft:water[level=0]', 'BUCKETx1', source='floor', option='sneak')
        case('bubble', 'BUCKET', 'bubble_column', 'minecraft:air', 'WATER_BUCKETx1')
        case('chest.place', 'WATER_BUCKET', 'chest', 'waterlogged=true', 'BUCKETx1', option='chest')
        case('chest.fill', 'BUCKET', 'chest[waterlogged=true]', 'waterlogged=false', 'WATER_BUCKETx1', option='chest')
        case('flowing', 'BUCKET', 'water[level=1]', 'water[level=1]', 'BUCKETx1', source='floor',
             attempts=0, changed=False)
        case('miss', 'BUCKET', 'water', 'minecraft:water', 'BUCKETx1', source='miss', attempts=0, changed=False)
        case('solid', 'BUCKET', 'stone', 'minecraft:stone', 'BUCKETx1', attempts=0, changed=False)
        case('cancel.fill', 'BUCKET', 'water', 'minecraft:water', 'BUCKETx1', option='cancel', changed=False)
        case('cancel.empty', 'WATER_BUCKET', 'air', 'minecraft:air', 'WATER_BUCKETx1', option='cancel',
             source='floor', changed=False, off=True)
        case('interact', 'BUCKET', 'water', 'minecraft:water', 'BUCKETx1', option='interact', attempts=0, changed=False)
        case('swap', 'BUCKET', 'water', 'minecraft:water', 'BREADx3', option='swap', changed=False)
        case('invalid', 'BUCKET', 'water', 'minecraft:water', 'BUCKETx1', option='invalid', changed=False)
        case('replace', 'BUCKET', 'water', 'minecraft:air', 'DIAMONDx2', option='replace', off=True)
        case('stale', 'BUCKET', 'water', 'minecraft:gold_block', 'BUCKETx1', option='stale')
        case('support', 'WATER_BUCKET', 'air', 'minecraft:air', 'WATER_BUCKETx1', option='support',
             source='floor', changed=False)
        mode('adventure')
        case('adventure', 'BUCKET', 'water', 'minecraft:water', 'BUCKETx1', attempts=0, changed=False)
        mode('spectator')
        case('spectator', 'BUCKET', 'water', 'minecraft:water', 'BUCKETx1', attempts=0, changed=False)
        mode('creative')
        case('creative.fill', 'BUCKET', 'water', 'minecraft:air', 'BUCKETx1', stored=1)
        case('creative.place', 'WATER_BUCKET', 'air', 'minecraft:water', 'WATER_BUCKETx1', source='floor')
        mode('survival')
        move(a, 'ProbeA', 'the_nether', 'nether.a')
        together, world = False, 'world_nether'
        case('nether.water', 'WATER_BUCKET', 'air', 'minecraft:air', 'BUCKETx1', source='floor', changed=False)
        case('nether.lava', 'LAVA_BUCKET', 'air', 'minecraft:lava', 'BUCKETx1', source='floor')
        expect('root', '/execute in overworld if block 19 222 20 water', 'Test passed')
        move(b, 'ProbeB', 'the_nether', 'nether.b')
        together = True
        case('nether.fill', 'BUCKET', 'lava', 'minecraft:air', 'LAVA_BUCKETx1', result='LAVA_BUCKET', off=True)
        move(a, 'ProbeA', 'the_end', 'end.a')
        together, world = False, 'world_the_end'
        case('end.water', 'WATER_BUCKET', 'air', 'minecraft:water', 'BUCKETx1', source='floor', off=True)
        expect('nether', '/execute in the_nether if block 19 222 20 air', 'Test passed')
    finally:
        b.close()


def restart(expect):
    expect('chest.wet', '/execute in overworld if block 19 222 17 chest[waterlogged=true]', 'Test passed')
    expect('chest.payload', '/execute in overworld if items block 19 222 17 container.0 apple[custom_data~{origin:32}]',
           'Test passed, count: 3')
    for dimension, block in [('overworld', 'water'), ('the_nether', 'air'), ('the_end', 'water')]:
        expect(dimension, f'/execute in {dimension} if block 19 222 20 {block}', 'Test passed')


if __name__ == '__main__':
    raise SystemExit(main(trial, __doc__, 'bucket', ('bucket-probe', 'BucketProbe'), restart))
