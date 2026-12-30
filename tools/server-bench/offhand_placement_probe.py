#!/usr/bin/env python3
"""Verify secondary-hand use against a deliberately placeable main hand, across protocol 774 dimensions."""
from __future__ import annotations

import struct

from command_probe import fp, pids_since, wait_until
from placement_support_probe import hand_updates, main, HITS
from vertical_placement_probe import states, REPORT


def trial(p, expect, a):
    b = p.run_bot('ProbeB', 2, timeout=90, deadline_s=240)
    try:
        fp.wait_initial_sync(b, timeout=120.0)
        seq = 5900
        world = 'world'
        together = True
        game = 'survival'

        def move(bot, name, dimension, tag, cross=True):
            mark = len(bot.packets)
            x = 18.5 if bot is a else 20.5
            expect('move.' + tag, f'/execute in {dimension} run tp {name} {x} 222 23.5',
                   'Teleported 1 player(s) to minecraft:' + dimension)
            packets = {0x46, 0x50, 0x2c} if cross else {0x46}
            p.check(tag + '.arrived', wait_until(lambda: packets.issubset(pids_since(bot, mark)), 10.0))
            bot.move(x, 222, 23.5)

        def mode(name):
            nonlocal game
            expect('mode.' + name, '/gamemode ' + name + ' ProbeA', name.capitalize())
            game = name

        def status(tag):
            response = expect(tag + '.report', '/supportprobe hands', 'SP hands ' + world, 6)
            match = REPORT.search(response)
            if not match:
                raise AssertionError((tag, response[:250]))
            return response, (int(match[1]), int(match[2])), (match[3], match[4])

        def case(tag, item, expected=None, *, support='stone', hit='floor', prior='air', option='normal',
                 events='1/1/0', pair=False, y=None, secondary=True):
            nonlocal seq
            seq += 1
            action = 'off' if secondary else 'arm'
            expect(tag + '.arm', f'/supportprobe {action} {hit} {support} {item} {option} {prior}',
                   f'SP arm {world} {item} {option}', 6)
            before, previous, _ = status(tag + '.ready')
            n = 0 if item == 'AIR' else 1 if option == 'single' else 5
            held = f'{item}x{n}'
            start_text = f'OAK_PLANKSx7 {held}' if secondary else held
            p.check(tag + '.original', '0/0/0/0 ' + start_text in before, before[:176])
            start, peer = len(a.packets), len(b.packets)
            pos, face, (cx, cy, cz) = HITS[hit]
            a.send(0x1f, struct.pack('>ffB', -90, 0, 1))
            a.send(0x3f, fp.vi(int(secondary)) + struct.pack('>q', fp.pack_block_pos(*pos)) + fp.vi(face)
                   + struct.pack('>fff', cx, cy if y is None else y, cz) + b'\0\0' + fp.vi(seq))
            p.check(tag + '.ack', wait_until(lambda: any(pid == 4 and fp.read_vi(body)[0] == seq
                                                          for pid, body, _ in a.packets[start:]), 5))
            response, final, names = status(tag + '.done')
            amount = 3 if option == 'swap' else n - int(expected is not None and game != 'creative')
            material = 'AIR' if amount == 0 else 'APPLE' if option == 'swap' else item
            level = {'tag': 1, 'tag_early': 2, 'tag_late': 3}.get(option, 0)
            hand_text = f'{material}x{amount}'
            if secondary:
                hand_text = 'OAK_PLANKSx7 ' + hand_text + ' level=' + str(level)
            p.check(tag + '.slot_and_events', events + '/0 ' + hand_text in response, response[:210])
            if expected is not None:
                p.check(tag + '.state', final[0] != previous[0] and expected in names[0]
                        and (not pair or 'half=upper' in names[1]), names)
            else:
                p.check(tag + '.unchanged', final == previous, (previous, final))
            changed = final if pair else (final[0], None)
            p.check(tag + '.wire', states(a, start) == changed, (states(a, start), changed))
            if expected is not None and together:
                p.check(tag + '.peer', wait_until(lambda: states(b, peer) == changed, 5), states(b, peer))
            else:
                p.check(tag + '.private', states(b, peer) == (None, None), states(b, peer))
            if secondary:
                p.check(tag + '.primary', not hand_updates(a, start), hand_updates(a, start))
                if game != 'creative':
                    patch = bytes([1, 0, 13, 1, 40, level]) if level else bytes(2)
                    wanted = (amount, fp.item_id(material), patch) if amount else (0, -1, b'')
                    p.check(tag + '.offhand', wait_until(lambda: wanted in hand_updates(a, start, 40), 3),
                            hand_updates(a, start, 40))
            p.check(tag + '.no_peer_slot', not hand_updates(b, peer, 40), hand_updates(b, peer, 40))

        move(a, 'ProbeA', 'overworld', 'a', False)
        move(b, 'ProbeB', 'overworld', 'b', False)
        mode('survival')
        case('empty', 'AIR', events='0/0/0')
        case('food', 'APPLE', events='0/0/0')
        case('ordinary', 'GOLD_BLOCK', 'minecraft:gold_block')
        case('replace.grass', 'GOLD_BLOCK', 'minecraft:gold_block', hit='same', prior='short_grass', support='dirt')
        case('replace.chest', 'CHEST', 'minecraft:chest', hit='same', prior='short_grass', support='dirt')
        case('replace.door', 'BAMBOO_DOOR', 'half=lower', hit='same', prior='short_grass', support='dirt',
             pair=True, events='1/1/1')
        case('replace.cancel', 'OAK_LOG', hit='same_wall', prior='short_grass', support='dirt', option='cancel')
        case('replace.both', 'BAMBOO_DOOR', 'half=lower', hit='same', prior='large_fern[half=lower]',
             support='dirt', pair=True, events='1/1/1')
        case('replace.both-cancel', 'BAMBOO_DOOR', hit='same', prior='tall_grass[half=lower]', option='deny_pair',
             support='dirt', pair=True, events='1/1/1')


        case('last', 'OAK_LOG', 'oak_log[axis=x]', option='single', hit='wall')
        case('wall', 'TORCH', 'wall_torch[facing=east]', hit='wall')
        case('slab', 'TUFF_SLAB', 'type=top', hit='wall', y=0.75)
        case('merge', 'TUFF_SLAB', 'type=double', hit='same', prior='tuff_slab[type=bottom]')
        case('wet', 'TUFF_SLAB', 'waterlogged=true', prior='water')
        case('cancel', 'STONE', option='cancel')
        case('early', 'STONE', option='interact', events='1/0/0')
        case('blocked', 'TORCH', support='stone_slab[type=bottom]', events='1/0/0')
        case('swap', 'STONE', option='swap')
        case('metadata', 'TORCH', 'minecraft:torch', option='tag')
        case('metadata.early', 'TORCH', option='tag_early', events='1/0/0')
        case('metadata.late', 'TORCH', option='tag_late')
        case('door', 'BAMBOO_DOOR', 'facing=east,half=lower', pair=True, events='1/1/1')
        case('door.cancel', 'BAMBOO_DOOR', pair=True, option='deny_pair', events='1/1/1')
        case('flower', 'PEONY', 'peony[half=lower]', support='dirt', pair=True, events='1/1/1')
        case('container', 'CHEST', 'minecraft:chest')
        mode('adventure')
        case('adventure.off', 'STONE', events='0/0/0')
        case('adventure.main', 'STONE', events='0/0/0', secondary=False)
        mode('spectator')
        case('spectator', 'STONE', events='0/0/0')
        mode('creative')
        case('creative.off', 'GOLD_BLOCK', 'minecraft:gold_block')
        move(a, 'ProbeA', 'the_nether', 'nether.a')
        together, world = False, 'world_nether'
        case('nether.wall', 'TORCH', 'wall_torch[facing=east]', hit='wall')
        case('nether.replace', 'OAK_LOG', 'oak_log[axis=x]', hit='same_wall', prior='short_grass', support='dirt')

        expect('root', '/execute in overworld if block 19 222 20 gold_block', 'Test passed')
        move(b, 'ProbeB', 'the_nether', 'nether.b')
        together = True
        case('nether.door', 'WARPED_DOOR', 'half=lower', pair=True, events='1/1/1')
        move(a, 'ProbeA', 'the_end', 'end.a')
        together, world = False, 'world_the_end'
        case('end.layer', 'SNOW', 'layers=4', hit='same', prior='snow[layers=3]')
        expect('nether', '/execute in the_nether if block 19 223 20 warped_door[half=upper]', 'Test passed')
    finally:
        b.close()


if __name__ == '__main__':
    raise SystemExit(main(trial, __doc__, 'offhand'))
