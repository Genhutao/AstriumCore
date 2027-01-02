"""Survival field tools, ordinary ignition, fertilizing and harvesting via real UseItemOn packets."""
from __future__ import annotations

import json
import struct
from pathlib import Path

import functional_probe as fp
from command_probe import decode_block_updates, decode_sound_events, wait_until
from dimension_probe import parse_sync_pos
from harvest_probe import _collect_drops
from placement_support_probe import hand_updates
from nether_portal_checks import ADMIN, FOOD, check, click, hands, tp
from paper_probe_host import arguments, command, compile_plugin, server, stage

RUNNER = 'FieldRunner'
GROUND, ABOVE = (15, -60, 5), (15, -59, 5)
HOE, AXE, SPADE = 'IRON_HOE', 'IRON_AXE', 'IRON_SHOVEL'


def paper(admin, operation='read', **expected):
    reply = command(admin, '/fieldprobe ' + operation, 'FT ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in reply.split('FT ', 1)[1].split(' end', 1)[0].split())
    expected['errors'] = '-'
    for key, value in expected.items():
        check(row.get(key) == str(value), 'field event', operation, key, value, row)
    return row


def run(args):
    out = stage(args, 'field-tool', ADMIN)
    compile_plugin(out, Path(__file__).with_name('field-tool-plugin'), 'FieldToolProbe')
    report = {}
    with server(out, args, 'field', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        bot = join(RUNNER)
        fp.wait_initial_sync(bot)
        command(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        command(admin, '/gamerule randomTickSpeed 0', 'is now set to: 0')
        command(admin, '/gamemode survival ' + RUNNER, 'Survival')
        tp(admin, bot, (15.5, -59., 7.5))
        tp(admin, admin, (17.5, -59., 8.5))
        sequence = 0

        def expect(where, state):
            command(admin, '/execute if block ' + ' '.join(map(str, where)) + ' ' + state, 'Test passed', 4)

        def ground(block, upper='air'):
            # Force a change even when the previous scenario ended in the same state.
            command(admin, '/fill 15 -60 5 15 -59 5 gold_block', 'Successfully filled')
            for at, state in ((GROUND, block), (ABOVE, upper)):
                command(admin, '/setblock ' + ' '.join(map(str, at)) + ' ' + state, 'Changed the block')

        def case(name, item, state, sound, order='IPW', *, mode='ok', hand=0, count=1, damage=5,
                 left=None, wear=None, at=GROUND, target=None, swapped=False, success=True,
                 check_wire=True, **fields):
            nonlocal sequence
            left = count if left is None else left
            wear = int('W' in order and success and mode != 'wearcancel') if wear is None else wear
            target = target or at
            paper(admin, f"{mode} {'off' if hand else 'main'} {item} {count} {damage}",
                  main=7 if hand else count, off=count if hand else 7, order='-')
            sequence += 1
            seen = len(admin.packets)
            start = click(bot, at, 1, hand, sequence)
            active = hand ^ int(swapped)
            row = paper(admin, order=order, main=7 if active else left, off=left if active else 7,
                        mark='field' if damage >= 0 and left and not swapped else '-', **fields)
            expect(target, state)
            if item == 'WHEAT_SEEDS':
                expected = left, fp.item_id(item), bytes(2)
                check(wait_until(lambda: expected in hand_updates(bot, start), 4), 'seed slot', hand_updates(bot, start))
            elif check_wire:
                check(wait_until(lambda: hands(bot, start) is not None, 4), 'missing inventory', name)
                pair = hands(bot, start)
                check(pair[1-active][:2] == (7, FOOD), 'other hand', name, pair)
                check(pair[active][:2] == (left, fp.item_id(item) if left else 0), 'payment', name, pair)
                if left and damage >= 0:
                    check(0 in pair[active][2], 'missing wire PDC', name, pair)
                    if damage or wear:
                        check(pair[active][2].get(3, 0) == damage + wear, 'durability', name, pair)
            for peer, mark in ((admin, seen), (bot, start)):
                if success:
                    check(wait_until(lambda: target in decode_block_updates(peer.packets, mark), 4),
                          'no world change', name, peer.name, decode_block_updates(peer.packets, mark))
                if sound is not None:
                    point = tuple(8 * x + 4 for x in target)
                    def sounds():
                        return [s for s in decode_sound_events(peer.packets, mark) if s[0] == sound + 1]
                    if success:
                        check(wait_until(lambda: bool(sounds()), 3), 'missing sound', name, peer.name,
                              decode_sound_events(peer.packets, mark))
                    check(len(sounds()) == int(success) and all(s[1:5] == (4, *point) for s in sounds()),
                          'action sound', name, peer.name, sounds())
            report[name] = row
            print('PASS', name, order, state, flush=True)
            return start

        def drop(mark, item, valid):
            def matches():
                return [md for md in _collect_drops(bot, mark, 15, 5)[1]
                        if md['item_id'] == fp.item_id(item) and md['count'] in valid]
            check(wait_until(lambda: bool(matches()), 5), 'missing drop', item, _collect_drops(bot, mark, 15, 5))
            return matches()[0]

        ground('dirt')
        case('till', HOE, 'farmland', 791, before='DIRT', after='FARMLAND')
        case('sow', 'WHEAT_SEEDS', 'wheat[age=0]', None, 'IP', count=4, damage=-1, left=3, target=ABOVE)
        case('cancel-meal', 'BONE_MEAL', 'wheat[age=0]', 191, 'IG', mode='cancel',
             hand=1, count=5, damage=0, at=ABOVE, success=False)
        case('ripen', 'BONE_MEAL', 'wheat[age=7]', 191, 'IG', mode='ripen',
             hand=1, count=5, damage=0, left=4, at=ABOVE)
        sequence += 1
        mark = len(bot.packets)
        bot.player_action(0, *ABOVE, 1, sequence)
        report['wheat-drop'] = drop(mark, 'WHEAT', (1,))
        expect(ABOVE, 'air')
        print('PASS wheat-drop', flush=True)

        for mode, order in [('deny', 'I'), ('clickswap', 'I'), ('nobuild', 'IP'), ('cancel', 'IP'),
                            ('placeswap', 'IP'), ('wearswap', 'IPW'), ('clone', 'IPW'), ('stale', 'IPW')]:
            ground('dirt')
            case('till-' + mode, HOE, 'dirt', 791, order, mode=mode, hand=1,
                 swapped=mode.endswith('swap'), success=False)
            if mode == 'stale':
                expect(ABOVE, 'stone')
        ground('grass_block', 'stone')
        case('covered', HOE, 'grass_block', 791, '-', success=False)
        ground('coarse_dirt')
        case('loosen', HOE, 'dirt', 791, mode='double', wear=2)
        case('offhand-till', HOE, 'farmland', 791, hand=1, mode='wearcancel', wear=0)
        ground('rooted_dirt')
        mark = case('rooted', HOE, 'dirt', 791)
        report['roots-drop'] = drop(mark, 'HANGING_ROOTS', (1,))
        case('path', SPADE, 'dirt_path', 1401, 'IP', mode='unbreakable', hand=1)
        case('break-tool', 'WOODEN_HOE', 'farmland', 791, 'IPWB', hand=1, damage=58, left=0)
        ground('oak_log[axis=x]')
        case('strip-axis', AXE, 'stripped_oak_log[axis=x]', 88, hand=1)
        ground('oxidized_cut_copper_stairs[facing=east,half=top]')
        case('scrape', AXE, 'weathered_cut_copper_stairs[facing=east,half=top]', 89)
        case('wax', 'HONEYCOMB', 'waxed_weathered_cut_copper_stairs[facing=east,half=top]', 806,
             'IP', count=4, hand=1, damage=0, left=3)
        case('wax-off', AXE, 'weathered_cut_copper_stairs[facing=east,half=top]', 90, hand=1)
        ground('exposed_copper')
        case('copper', AXE, 'copper_block', 89)

        for mode in ('cancel', 'clear', 'replace', 'stale'):
            ground('farmland', 'carrots[age=3]')
            case('growth-' + mode, 'BONE_MEAL', 'carrots[age=3]', 191, 'IG', mode=mode,
                 count=4, damage=0, at=ABOVE, success=False)
        expect(GROUND, 'farmland[moisture=7]')
        ground('farmland', 'potatoes[age=5]')
        case('potatoes', 'BONE_MEAL', 'potatoes[age=7]', 191, 'IG', count=1, damage=0, left=0, at=ABOVE)
        case('mature', 'BONE_MEAL', 'potatoes[age=7]', 191, '-', count=4, damage=0, at=ABOVE, success=False)
        ground('dirt', 'sweet_berry_bush[age=2]')
        case('grow-berries', 'BONE_MEAL', 'sweet_berry_bush[age=3]', 191, 'IG',
             count=5, damage=0, left=4, at=ABOVE)
        for mode in ('cancel', 'invalid'):
            mark = case('pick-' + mode, 'AIR', 'sweet_berry_bush[age=3]', 1550, 'IH',
                        mode=mode, count=0, damage=-1, at=ABOVE, success=False)
            check(not _collect_drops(bot, mark, 15, 5)[1], 'partial harvest', mode)
        mark = case('sweet', 'AIR', 'sweet_berry_bush[age=1]', 1550, 'IH',
                    count=0, damage=-1, at=ABOVE, check_wire=False)
        report['berries-drop'] = drop(mark, 'SWEET_BERRIES', (2, 3))
        ground('dirt', 'sweet_berry_bush[age=2]')
        mark = case('edited-drops', AXE, 'sweet_berry_bush[age=1]', 1550, 'IH', mode='rewrite', hand=1,
                    at=ABOVE, check_wire=False)
        report['apple-drop'] = drop(mark, 'APPLE', (2,))
        report['nugget-drop'] = drop(mark, 'GOLD_NUGGET', (3,))
        ground('dirt', 'cave_vines[berries=false]')
        case('grow-vine', 'BONE_MEAL', 'cave_vines[berries=true]', 191, 'IG',
             count=5, damage=0, left=4, at=ABOVE)
        mark = case('glow', 'AIR', 'cave_vines[berries=false]', 291, 'IH',
                    hand=1, count=0, damage=-1, at=ABOVE, check_wire=False)
        report['glow-drop'] = drop(mark, 'GLOW_BERRIES', (1,))

        ground('stone')
        for mode in ('ignitecancel', 'igniteswap'):
            case(mode, 'FLINT_AND_STEEL', 'air', 611, 'IF', mode=mode, hand=1, target=ABOVE,
                 cause='FLINT_AND_STEEL', swapped=mode.endswith('swap'), success=False)
        case('no-fire', 'FIRE_CHARGE', 'air', 595, 'IFP', mode='cancel', target=ABOVE, cause='FIREBALL',
             count=5, damage=0, success=False)
        case('fire', 'FLINT_AND_STEEL', 'fire', 611, 'IFPW', target=ABOVE, cause='FLINT_AND_STEEL')
        ground('soul_soil')
        case('soul-fire', 'FIRE_CHARGE', 'soul_fire', 595, 'IFP', target=ABOVE, cause='FIREBALL',
             hand=1, count=5, damage=0, left=4)
        ground('stone', 'campfire[lit=true,facing=west]')
        case('extinguish', SPADE, 'campfire[lit=false,facing=west]', 606, at=ABOVE)
        case('relight', 'FLINT_AND_STEEL', 'campfire[lit=true,facing=west]', 611, 'IFPW',
             at=ABOVE, hand=1, cause='FLINT_AND_STEEL')
        ground('stone', 'white_candle[lit=false,candles=3]')
        case('light-candle', 'FIRE_CHARGE', 'white_candle[lit=true,candles=3]', 595, 'IFP',
             at=ABOVE, count=1, damage=0, left=0, cause='FIREBALL')
        command(admin, '/gamemode creative ' + RUNNER, 'Creative')
        ground('dirt')
        case('creative-tool', HOE, 'farmland', 791, 'IP', hand=1)
        ground('stone')
        case('creative-charge', 'FIRE_CHARGE', 'fire', 595, 'IFP', target=ABOVE, cause='FIREBALL',
             count=5, damage=0)

        # Two worlds, identical coordinates. Only the NETHER recipient gets the new state and sound.
        command(admin, '/gamemode survival ' + RUNNER, 'Survival')
        command(admin, '/setblock 15 110 5 diamond_block', 'Changed the block')
        tp(admin, admin, (17.5, 111., 8.5))
        mark = len(bot.packets)
        position = (15.5, 111., 7.5)
        command(admin, '/execute in the_nether run tp ' + RUNNER + ' 15.5 111 7.5', 'Teleported')
        check(bot.wait_packet(lambda packet: packet[0] == 0x46 and parse_sync_pos(packet[1])[1:] == position,
                              15, mark), 'missing Nether position')
        # Position precedes terrain. The independent admin connection can issue
        # /fill before the target's adjacent chunk has loaded. Require both
        # chunks of this particular Nether batch, never an old overworld packet.
        changes = [i for i, packet in enumerate(bot.packets[mark:], mark) if packet[0] == 0x50]
        check(len(changes) == 1, 'missing or duplicate Nether respawn')
        for cx in (0, 1):
            check(bot.wait_packet(lambda p: p[0] == 0x2c and p[1][:8] == struct.pack('>ii', cx, 0),
                                  15, changes[0] + 1), 'missing Nether field chunk', cx)
        bot.move(*position)
        command(admin, '/execute in the_nether run fill 14 110 4 18 113 9 stone', 'Successfully filled')
        command(admin, '/execute in the_nether run fill 14 110 4 18 113 9 air', 'Successfully filled')
        command(admin, '/execute in the_nether run fill 14 110 4 18 110 9 dirt', 'Successfully filled')
        paper(admin, 'ok off IRON_HOE 1 5', order='-')
        seen = len(admin.packets)
        start = click(bot, (15, 110, 5), 1, 1, sequence + 1)
        report['nether'] = paper(admin, order='IPW', before='DIRT', after='FARMLAND',
                                 damage=6, mark='field', main=7, off=1)
        command(admin, '/execute in the_nether if block 15 110 5 farmland', 'Test passed')
        expect((15, 110, 5), 'diamond_block')
        check(wait_until(lambda: (15, 110, 5) in decode_block_updates(bot.packets, start) and
                         any(s[0] == 792 for s in decode_sound_events(bot.packets, start)), 4),
              'missing Nether effect')
        check((15, 110, 5) not in decode_block_updates(admin.packets, seen) and
              not any(s[0] == 792 for s in decode_sound_events(admin.packets, seen)), 'cross-world leak')

    path = out / 'result.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print(f'PASS {len(report)} field cases', path, flush=True)
    return report


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
