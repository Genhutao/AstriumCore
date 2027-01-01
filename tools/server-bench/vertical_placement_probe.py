#!/usr/bin/env python3
"""Two clients verify vertical placement, paired removal and plugin cancellation in protocol 774."""
from __future__ import annotations

import re
import struct
import time

from command_probe import decode_add_entities, decode_block_updates, fp, pids_since, wait_until
from placement_support_probe import main, hand_updates, TARGET

ABOVE = (TARGET[0], TARGET[1] + 1, TARGET[2])
REPORT = re.compile(r'ids=(\d+)/(\d+) ([a-z_:\[\],0-9=]+) ([a-z_:\[\],0-9=]+)')


def states(bot, mark):
    changes = decode_block_updates(bot.packets, mark)
    return changes.get(TARGET), changes.get(ABOVE)


def dropped(bot, mark):
    entities = {eid for eid, kind, x, y, z in decode_add_entities(bot.packets, mark)
                if kind == 71 and abs(x - 19.5) < 1 and abs(z - 20.5) < 1}
    drops = {}
    for pid, body, _ in bot.packets[mark:]:
        if pid != 0x61:
            continue
        eid, offset = fp.read_vi(body)
        if eid not in entities or body[offset] != 8:
            continue
        _, offset = fp.read_vi(body, offset + 1)
        amount, offset = fp.read_vi(body, offset)
        item, offset = fp.read_vi(body, offset)
        drops[eid] = amount, item
    return list(drops.values())


def trial(p, expect, a):
    b = p.run_bot('ProbeB', 2, timeout=90, deadline_s=240)
    try:
        fp.wait_initial_sync(b, timeout=120.0)
        seq = 5400
        world = 'world'
        together = True
        creative = False

        def move(bot, name, dimension, tag, cross=True):
            start = len(bot.packets)
            x = 18.5 if bot is a else 20.5
            expect('move.' + tag, f'/execute in {dimension} run tp {name} {x} 222 23.5',
                   'Teleported 1 player(s) to minecraft:' + dimension)
            required = {0x46, 0x50, 0x2c} if cross else {0x46}
            p.check('arrived.' + tag, wait_until(lambda: required.issubset(pids_since(bot, start)), 10.0))
            bot.move(x, 222, 23.5)

        def status(tag):
            answer = expect(tag + '.report', '/supportprobe pair', 'SP pair ' + world)
            match = REPORT.search(answer)
            if not match:
                raise AssertionError((tag, answer[:250]))
            return answer, (int(match[1]), int(match[2])), (match[3], match[4])

        def place(tag, item='OAK_DOOR', floor='stone', mode='normal', *, hinge='left', offset=0.5,
                  yaw=-90.0, facing='east', ok=True, interact=1, place_event=1):
            nonlocal seq
            seq += 1
            expect(tag + '.arm', f'/supportprobe arm floor {floor} {item} {mode} air',
                   f'SP arm {world} {item} {mode}', 6.0)
            text, old, _ = status(tag + '.initial')
            p.check(tag + '.setup', old == (0, int(mode == 'blocked'))
                    and f'0/0/0/0/0 {item}x5' in text, text[:200])
            start, witness = len(a.packets), len(b.packets)
            a.send(0x1f, struct.pack('>ffB', yaw, 0, 1))
            pos = fp.pack_block_pos(19, 221, 20)
            a.send(0x3f, fp.vi(0) + struct.pack('>q', pos) + fp.vi(1)
                   + struct.pack('>fff', offset, 1.0, offset) + b'\0\0' + fp.vi(seq))
            p.check(tag + '.ack', wait_until(lambda: any(pid == 4 and fp.read_vi(body)[0] == seq
                                                          for pid, body, _ in a.packets[start:]), 5))
            text, current, names = status(tag + '.final')
            amount = 4 if ok and not creative else 5
            hand = 'APPLEx3' if mode == 'swap' else f'{item}x{amount}'
            p.check(tag + '.events', f'{interact}/{place_event}/{place_event}/0/0 {hand} ' in text, text[:220])
            p.check(tag + '.own', states(a, start) == current, (states(a, start), current))
            if ok:
                power = 'true' if mode == 'power' else 'false'
                if item.endswith('_DOOR'):
                    expected = tuple(f'minecraft:{item.lower()}[facing={facing},half={half},hinge={hinge},'
                                     f'open={power},powered={power}]' for half in ('lower', 'upper'))
                else:
                    expected = tuple(f'minecraft:{item.lower()}[half={half}]' for half in ('lower', 'upper'))
                p.check(tag + '.shape', current[0] != current[1] and all(current) and names == expected, names)
            else:
                p.check(tag + '.unchanged', current == ((0, 1) if mode == 'race' else old), current)
            if together and ok:
                p.check(tag + '.peer', wait_until(lambda: states(b, witness) == current, 5), states(b, witness))
            elif together and mode == 'race':
                p.check(tag + '.plugin_edit', wait_until(lambda: states(b, witness) == (None, 1), 5),
                        states(b, witness))
            else:
                p.check(tag + '.private', states(b, witness) == (None, None), states(b, witness))
            if not creative:
                actual = (3, fp.item_id('APPLE')) if mode == 'swap' else (amount, fp.item_id(item))
                p.check(tag + '.slot', wait_until(lambda: actual + (bytes(2),) in hand_updates(a, start), 5),
                        hand_updates(a, start))
            p.check(tag + '.inventory.private', not hand_updates(b, witness), hand_updates(b, witness))
            return current

        def remove(tag, mode, top, *, drops=None, cancelled=None, times=1, count=1):
            nonlocal seq
            seq += 2
            tuning, watching = len(a.packets), len(b.packets)
            expect(tag + '.tune', '/supportprobe tune ' + mode, 'SP tune ' + mode, 5)
            if mode == 'orphan':
                p.check(tag + '.injected', wait_until(lambda: states(a, tuning)[1] == 1
                        and states(b, watching)[1] == 1, 5), (states(a, tuning), states(b, watching)))
            mark, peer = len(a.packets), len(b.packets)
            pos = ABOVE if top else TARGET
            a.player_action(0, *pos, 1, seq)
            # Plants and creative blocks complete on START alone. Let the
            # selected hand finish mining the other half of each real door.
            if not creative and tag in ('deny', 'top', 'iron.by.hand', 'copper.with.pick',
                                         'orphan.break', 'nether.break'):
                time.sleep({'iron.by.hand': 7.65, 'copper.with.pick': 1.55}.get(tag, 4.65))
                a.player_action(2, *pos, 1, seq + 1)
            if cancelled:
                expected = cancelled
            else:
                expected = (0, 1 if mode == 'orphan' else 0)
            own = (0, None) if mode == 'orphan' else expected
            p.check(tag + '.wire', wait_until(lambda: states(a, mark) == own, 5), states(a, mark))
            text, current, _ = status(tag)
            p.check(tag + '.after', current == expected and f'1/1/1/{times}/0 ' in text, text[:220])
            if not cancelled and together:
                p.check(tag + '.peer', wait_until(lambda: states(b, peer) == own, 4), states(b, peer))
            else:
                p.check(tag + '.private', states(b, peer) == (None, None), states(b, peer))
            if drops:
                wanted = [(count, fp.item_id(drops))]
                p.check(tag + '.drop', wait_until(lambda: dropped(a, mark) == wanted, 5), dropped(a, mark))
                if together:
                    p.check(tag + '.peer.drop', wait_until(lambda: dropped(b, peer) == wanted, 4), dropped(b, peer))
            else:
                # A round trip through the tick queue drains any pending publication.
                expect(tag + '.barrier', '/supportprobe pair', 'SP pair ' + world)
                p.check(tag + '.no_drop', not dropped(a, mark) and not dropped(b, peer), dropped(a, mark))

        def toggle(tag, old, top, opened, mode='open_normal', *, deny=False, replace=False, off=False):
            nonlocal seq
            seq += 1
            mode += ('_upper' if top else '') + ('_off' if off else '')
            expect(tag + '.tune', '/supportprobe tune ' + mode, 'SP tune ' + mode)
            mark, peer = len(a.packets), len(b.packets)
            a.send(0x3f, fp.vi(int(off)) + struct.pack('>q', fp.pack_block_pos(*(ABOVE if top else TARGET)))
                   + fp.vi(3) + struct.pack('>fff', 0.25, 0.625, 1.0) + b'\0\0' + fp.vi(seq))
            p.check(tag + '.ack', wait_until(lambda: any(pid == 4 and fp.read_vi(body)[0] == seq
                                                          for pid, body, _ in a.packets[mark:]), 5))
            signal = expect(tag + '.callback', '/supportprobe opens', f'SP opens {world} ', 6)
            p.check(tag + '.count', '1/0 OAK_DOORx4' in signal and (not off or 'APPLEx2' in signal), signal[:125])
            text, current, names = status(tag)
            if replace:
                p.check(tag + '.guard', current == (old[0], 1), text[:230])
            else:
                p.check(tag + '.halves', (current == old) == deny and 'OAK_DOORx4' in text
                        and all('open=' + opened in name for name in names), text[:230])
            p.check(tag + '.wire', states(a, mark) == current, states(a, mark))
            expected = (None, None) if not together or deny else (None, 1) if replace else current
            p.check(tag + '.viewer', wait_until(lambda: states(b, peer) == expected, 5), states(b, peer))
            pos = ABOVE if top else TARGET
            predicted = pos[0], pos[1], pos[2] + 1
            p.check(tag + '.correction', decode_block_updates(a.packets, mark).get(predicted) == 0
                    and predicted not in decode_block_updates(b.packets, peer), predicted)
            return current

        def sneak_place(tag, support):
            nonlocal seq
            seq += 1
            expect(tag + '.arm', f'/supportprobe arm floor {support} TUFF_SLAB normal air',
                   f'SP arm {world} TUFF_SLAB normal', 6.0)
            source_type = support.split('[', 1)[0].upper()
            expect(tag + '.ready', '/supportprobe status', '0/0/0 AIR TUFF_SLABx5 ' + source_type, 5)
            mark, peer = len(a.packets), len(b.packets)
            a.send(0x2a, b'\x20')
            a.use_item_on(19, 221, 20, 1, seq)
            p.check(tag + '.ack', wait_until(lambda: any(pid == 4 and fp.read_vi(body)[0] == seq
                                                          for pid, body, _ in a.packets[mark:]), 5))
            a.send(0x2a, b'\x00')
            expect(tag + '.placed', '/supportprobe status', '1/1/0 TUFF_SLAB TUFF_SLABx4 ' + source_type, 5)
            expect(tag + '.support', '/execute if block 19 221 20 ' + support, 'Test passed', 5)
            state = states(a, mark)[0]
            p.check(tag + '.wire', state and wait_until(lambda: states(b, peer)[0] == state, 5), state)
            p.check(tag + '.no_screen', 0x39 not in pids_since(a, mark), pids_since(a, mark)[:25])

        move(a, 'ProbeA', 'overworld', 'a', False)
        move(b, 'ProbeB', 'overworld', 'b', False)
        expect('mode', '/gamemode survival ProbeA', 'Survival')
        place('occupied', mode='blocked', ok=False, interact=0, place_event=0)
        place('no.support', floor='stone_slab[type=bottom]', ok=False, place_event=0)
        place('cancel.interact', mode='interact', ok=False, place_event=0)
        place('cancel.multi', mode='deny_pair', ok=False)
        place('cancel.place', mode='cancel', ok=False)
        place('replace.upper', mode='race', ok=False)
        place('remove.floor', mode='break_late', ok=False)
        place('swap', mode='swap', ok=False)
        place('right', offset=0.75, hinge='right')
        place('partner', mode='neighbor', hinge='right')
        place('wall', mode='obstruct', offset=0.75)
        place('powered', mode='power')
        place('north', 'CHERRY_DOOR', yaw=180, facing='north', offset=0.75, hinge='right')
        place('south', 'WAXED_COPPER_DOOR', yaw=0, facing='south', offset=0.25, hinge='right')
        place('west', 'BAMBOO_DOOR', yaw=90, facing='west', offset=0.25, hinge='right')
        oak = place('east')
        toggle('open.cancel', oak, True, 'false', 'open_cancel', deny=True)
        toggle('open.block', oak, False, 'false', 'open_deny_block', deny=True)
        opened = toggle('open', oak, True, 'true', 'open_deny_item')
        closed = toggle('close', opened, False, 'false', off=True)
        remove('deny', 'deny_break', True, cancelled=closed)
        remove('top', 'normal', True, drops='OAK_DOOR', times=2)
        oak = place('reentrant')
        toggle('open.reentrant', oak, False, 'false', 'open_replace', replace=True)
        sneak_place('sneak.chest', 'chest')
        sneak_place('sneak.trapdoor', 'oak_trapdoor[open=false]')
        sneak_place('sneak.lever', 'lever[face=floor,powered=false]')
        place('iron', 'IRON_DOOR')
        # Both metal doors are mineable faster with a pick but 774 marks neither as
        # requiring a tool for drops. Check this separately from the tool-equipped case.
        remove('iron.by.hand', 'normal', False, drops='IRON_DOOR')
        place('copper', 'COPPER_DOOR')
        remove('copper.with.pick', 'pick', False, drops='COPPER_DOOR')
        place('orphan', 'SPRUCE_DOOR')
        remove('orphan.break', 'orphan', False, drops='SPRUCE_DOOR')
        place('sunflower.invalid', 'SUNFLOWER', ok=False, place_event=0)
        for plant, small in [('TALL_GRASS', 'SHORT_GRASS'), ('LARGE_FERN', 'FERN')]:
            place(plant.lower() + '.invalid', plant, ok=False, place_event=0)
            place(plant.lower(), plant, 'dirt')
            remove(plant.lower() + '.sheared', 'shear', plant == 'TALL_GRASS', drops=small, count=2)
            place(plant.lower() + '.fresh', plant, 'dirt')
            remove(plant.lower() + '.suppress', 'suppress', False)
        for flower in ('PEONY', 'LILAC', 'PITCHER_PLANT', 'ROSE_BUSH', 'SUNFLOWER'):
            place(flower.lower(), flower, 'dirt')
        remove('flower.top', 'normal', True, drops='SUNFLOWER')
        place('suppress', 'LILAC', 'dirt')
        remove('flower.lower', 'suppress', False)
        place('retained', 'ROSE_BUSH', 'dirt')

        move(a, 'ProbeA', 'the_nether', 'nether.a')
        together, world = False, 'world_nether'
        remote = place('nether.activate')
        toggle('nether.open', remote, False, 'true')
        place('nether', 'CRIMSON_DOOR')
        expect('primary.lower', '/execute in overworld if block 19 222 20 rose_bush[half=lower]', 'Test passed')
        expect('primary.upper', '/execute in overworld if block 19 223 20 rose_bush[half=upper]', 'Test passed')
        move(b, 'ProbeB', 'the_nether', 'nether.b')
        together = True
        remove('nether.break', 'normal', False, drops='CRIMSON_DOOR')
        place('nether.retained', 'WARPED_DOOR')
        move(a, 'ProbeA', 'the_end', 'end.a')
        together, world = False, 'world_the_end'
        expect('creative', '/gamemode creative ProbeA', 'Creative')
        creative = True
        place('creative.end', 'IRON_DOOR')
        remove('creative.break', 'normal', True)
        expect('nether.upper', '/execute in the_nether if block 19 223 20 warped_door[half=upper]', 'Test passed')
    finally:
        b.close()


if __name__ == '__main__':
    raise SystemExit(main(trial, __doc__, 'vertical'))
