#!/usr/bin/env python3
"""Protocol 774 integration of support-sensitive placement, inventory and Bukkit listeners."""
from __future__ import annotations

import argparse
import json
import os
import re
import struct
from pathlib import Path

from command_probe import Probe, decode_block_updates, fp, pids_since, wait_until
from isolated_command_probe import boot, compile_plugin, prepare_world

TARGET = (19, 222, 20)
HITS = {
    'floor': ((19, 221, 20), 1, (0.5, 1.0, 0.5)),
    'wall': ((18, 222, 20), 5, (1.0, 0.5, 0.5)),
    'ceiling': ((19, 223, 20), 0, (0.5, 0.0, 0.5)),
    'back': ((19, 222, 21), 2, (0.5, 0.5, 0.0)),
    'same': (TARGET, 1, (0.5, 0.5, 0.5)),
    'same_wall': (TARGET, 5, (1.0, 0.5, 0.5)),
    'same_ceiling': (TARGET, 0, (0.5, 0.5, 0.5)),
}


def click(bot, hit, y, seq):
    pos, face, (cx, cy, cz) = HITS[hit]
    bot.send(0x3f, fp.vi(0) + struct.pack('>q', fp.pack_block_pos(*pos)) + fp.vi(face)
             + struct.pack('>fff', cx, cy if y is None else y, cz) + b'\x00\x00' + fp.vi(seq))


def state_of(response):
    state = re.search(r' state=(\d+)', response)
    return int(state[1]) if state else None


def hand_updates(bot, start, selected=0):
    records = []
    for pid, packet, _ in bot.packets[start:]:
        if pid != 0x6a:
            continue
        slot, off = fp.read_vi(packet)
        amount, off = fp.read_vi(packet, off)
        item, off = fp.read_vi(packet, off) if amount else (-1, off)
        if slot == selected:
            records.append((amount, item, packet[off:]))
    return records


def trial(p, expect, a):
    b = p.run_bot('ProbeB', 2, timeout=90, deadline_s=240)
    try:
        fp.wait_initial_sync(b, timeout=120.0)
        seq = 4300
        world = 'world'
        together = True

        def travel(bot, name, dimension, label, cross=True):
            start = len(bot.packets)
            x = 18.5 if bot is a else 20.5
            expect('move.' + label, f'/execute in {dimension} run tp {name} {x} 222 23.5',
                   f'Teleported 1 player(s) to minecraft:{dimension}')
            packets = {0x46, 0x50, 0x2c} if cross else {0x46}
            p.check('arrived.' + label, wait_until(lambda: packets.issubset(pids_since(bot, start)), 12.0))
            bot.move(x, 222, 23.5)

        def case(label, support, item, result='AIR', mode='normal', *, side=False,
                 creative=False, places=0, suffix='', hit='floor', y=None, previous='air', interacts=1):
            nonlocal seq
            seq += 1
            step = label + '.'
            face = 'wall' if side else hit
            before = previous.split('[', 1)[0].upper()
            expect(step + 'arm', f'/supportprobe arm {face} {support} {item} {mode} {previous}',
                   f'SP arm {world} {item} {mode}', 6.0)
            ready = expect(step + 'ready', '/supportprobe status',
                           f'SP report {world} 0/0/0 {before} {item}x5', 6.0)
            if before == 'WATER':
                level_before = previous if '[' in previous else 'water[level=0]'
                p.check(step + 'fluid', level_before in ready, ready[:180])
            start = len(a.packets)
            witness = len(b.packets)
            click(a, face, y, seq)
            ack = wait_until(lambda: any(pid == 0x04 and fp.read_vi(body)[0] == seq
                                         for pid, body, _ in a.packets[start:]), 6.0)
            p.check(step + 'ack', ack, pids_since(a, start))
            success = result != 'AIR'
            expected_hand = 'APPLE' if mode == 'swap' else item
            amount = 3 if mode == 'swap' else 4 if success and not creative else 5
            response = expect(step + 'status', '/supportprobe status', 'SP report', 6.0)
            after = result if success else before
            expected = (f'SP report {world} {interacts}/{1 if success else places}/0 '
                        f'{after} {expected_hand}x{amount} ')
            level = {'tag': 1, 'tag_early': 2, 'tag_late': 3}.get(mode, 0)
            p.check(step + 'events', expected in response and suffix in response
                    and f'level={level}' in response, response[:210])
            if not creative:
                # Protocol 774 component 13 = enchantments, enchantment 40 = unbreaking.
                patch = bytes([1, 0, 13, 1, 40, level]) if level else bytes(2)
                expected_update = amount, fp.item_id(expected_hand), patch
                p.check(step + 'slot', wait_until(lambda: expected_update in hand_updates(a, start), 4.0),
                        hand_updates(a, start))
            own = decode_block_updates(a.packets, start).get(TARGET)
            final_state, previous_state = state_of(response), state_of(ready)
            p.check(step + 'target', own is not None and own == final_state and previous_state is not None
                    and (own != previous_state) == success, (own, final_state, previous_state))
            if success and together:
                p.check(step + 'other', wait_until(
                    lambda: decode_block_updates(b.packets, witness).get(TARGET) == own and own is not None, 5.0))
            else:
                updates = decode_block_updates(b.packets, witness)
                p.check(step + 'unpublished', TARGET not in updates, updates.get(TARGET))
            p.check(step + 'bag.private', not hand_updates(b, witness), hand_updates(b, witness))
            if previous.startswith(('tall_grass[', 'large_fern[')):
                other = (TARGET[0], TARGET[1] + (1 if 'lower' in previous else -1), TARGET[2])
                other_before = previous.replace('lower', 'upper') if 'lower' in previous else previous.replace('upper', 'lower')
                other_final = 'air' if success else 'stone' if mode == 'race_old' else other_before
                expect(step + 'other-state', '/execute if block ' + ' '.join(map(str, other)) + ' ' + other_final,
                       'Test passed')
                if success:
                    p.check(step + 'cleared', decode_block_updates(a.packets, start).get(other) == 0)
                    if together:
                        p.check(step + 'peer-cleared',
                                wait_until(lambda: decode_block_updates(b.packets, witness).get(other) == 0, 3))
                elif together and mode != 'race_old':
                    p.check(step + 'unchanged-neighbor', other not in decode_block_updates(b.packets, witness))


        travel(a, 'ProbeA', 'overworld', 'a', False)
        travel(b, 'ProbeB', 'overworld', 'b', False)
        expect('mode', '/gamemode survival ProbeA', 'Survival')
        expect('cold.root', '/supportprobe unloaded', 'SP unloaded world true', 6.0)
        case('torch', 'stone', 'TORCH', 'TORCH')
        # A foreign block can replace the clicked vegetation or one snow layer. The hit
        # remains the clicked support during callbacks, including when the player turns.
        case('replace.grass', 'dirt', 'GOLD_BLOCK', 'GOLD_BLOCK', hit='same', previous='short_grass')
        case('replace.fern', 'dirt', 'OAK_LOG', 'OAK_LOG', hit='same_wall', previous='fern', suffix='axis=x')
        case('replace.snow', 'stone', 'TORCH', 'TORCH', hit='same', previous='snow[layers=1]')
        case('replace.vine', 'stone', 'TUFF_SLAB', 'TUFF_SLAB', hit='same_ceiling',
             previous='vine[up=true]', suffix='type=top')
        case('replace.cancel', 'dirt', 'GOLD_BLOCK', hit='same', previous='short_grass', mode='cancel', places=1)
        case('replace.early', 'dirt', 'OAK_LOG', hit='same', previous='short_grass', mode='interact')
        case('replace.swap', 'dirt', 'GOLD_BLOCK', hit='same', previous='fern', mode='swap', places=1)
        case('replace.source', 'stone', 'TUFF_SLAB', 'TUFF_SLAB', hit='same', previous='water',
             suffix='type=bottom,waterlogged=true')
        case('replace.above', 'snow[layers=2]', 'TUFF_SLAB', 'TUFF_SLAB', suffix='type=bottom')
        case('replace.lower', 'dirt', 'GOLD_BLOCK', 'GOLD_BLOCK', hit='same', previous='tall_grass[half=lower]')
        case('replace.upper', 'large_fern[half=lower]', 'OAK_LOG', 'OAK_LOG', hit='same_wall',
             previous='large_fern[half=upper]', suffix='axis=x')
        case('replace.adjacent', 'dirt', 'GOLD_BLOCK', 'GOLD_BLOCK', previous='large_fern[half=lower]')
        case('replace.cancel-pair', 'dirt', 'GOLD_BLOCK', hit='same', previous='tall_grass[half=lower]',
             mode='cancel', places=1)
        case('replace.changed-pair', 'dirt', 'TUFF_SLAB', hit='same', previous='large_fern[half=lower]',
             mode='race_old', places=1)
        case('replace.chest-pair', 'dirt', 'CHEST', 'CHEST', hit='same', previous='tall_grass[half=lower]')
        expect('replace.chest-write', '/item replace block 19 222 20 container.0 with apple 3', 'Replaced container.0')
        expect('replace.chest-read', '/execute if items block 19 222 20 container.0 apple', 'Test passed, count: 3')


        case('slab.lower', 'stone_slab[type=bottom]', 'TORCH')
        case('slab.upper', 'stone_slab[type=top]', 'TORCH', 'TORCH')
        case('wall', 'stone', 'TORCH', 'WALL_TORCH', side=True, suffix='wall_torch[facing=east]')
        case('ladder.no_face', 'oak_fence', 'LADDER', side=True)
        case('ladder', 'stone', 'LADDER', 'LADDER', side=True, suffix='ladder[facing=east')
        case('interact', 'stone', 'TORCH', mode='interact')
        case('listener', 'stone', 'TORCH', mode='cancel', places=1)
        case('early', 'stone', 'TORCH', mode='break_early')
        case('late', 'stone', 'TORCH', mode='break_late', places=1)
        case('swap', 'stone', 'TORCH', mode='swap', places=1)
        case('metadata', 'stone', 'TORCH', 'WALL_TORCH', mode='tag', side=True)
        case('metadata.early', 'stone', 'TORCH', mode='tag_early')
        case('metadata.late', 'stone', 'TORCH', mode='tag_late', places=1)
        case('sapling.invalid', 'stone', 'OAK_SAPLING')
        case('sapling', 'dirt', 'OAK_SAPLING', 'OAK_SAPLING')
        case('cactus.invalid', 'sand', 'CACTUS', mode='obstruct')
        case('cactus', 'sand', 'CACTUS', 'CACTUS')
        case('cane.invalid', 'sand', 'SUGAR_CANE')
        # Send explicit fractional, negative-yaw and in-place clicks, not just block center.
        a.send(0x1f, struct.pack('>ffB', -90.0, 0.0, 1))
        case('slab.floor', 'stone', 'CHERRY_SLAB', 'CHERRY_SLAB', suffix='type=bottom,waterlogged=false')
        case('slab.middle', 'stone', 'CHERRY_SLAB', 'CHERRY_SLAB', side=True, y=0.5, suffix='type=bottom')
        case('slab.above', 'stone', 'CHERRY_SLAB', 'CHERRY_SLAB', side=True, y=0.75, suffix='type=top')
        case('slab.ceiling', 'stone', 'CHERRY_SLAB', 'CHERRY_SLAB', hit='ceiling', suffix='type=top')
        case('orient.x', 'stone', 'WARPED_STEM', 'WARPED_STEM', side=True, suffix='axis=x')
        case('orient.z', 'stone', 'STRIPPED_ACACIA_LOG', 'STRIPPED_ACACIA_LOG', hit='back', suffix='axis=z')
        case('orient.y', 'stone', 'BASALT', 'BASALT', suffix='axis=y')
        case('stairs', 'stone', 'CHERRY_STAIRS', 'CHERRY_STAIRS', side=True, y=0.75,
             suffix='facing=east,half=top,shape=straight,waterlogged=false')
        case('trapdoor', 'stone', 'SPRUCE_TRAPDOOR', 'SPRUCE_TRAPDOOR', side=True, y=0.25,
             suffix='facing=east,half=bottom')
        case('button', 'stone', 'BIRCH_BUTTON', 'BIRCH_BUTTON', side=True, suffix='face=wall,facing=east')
        case('chain.wet', 'stone', 'WAXED_COPPER_CHAIN', 'WAXED_COPPER_CHAIN', side=True,
             previous='water', suffix='axis=x,waterlogged=true')
        case('slab.source', 'stone', 'TUFF_SLAB', 'TUFF_SLAB', previous='water',
             suffix='type=bottom,waterlogged=true')
        case('slab.flow', 'stone', 'TUFF_SLAB', 'TUFF_SLAB', previous='water[level=1]',
             suffix='type=bottom,waterlogged=false')
        case('slab.falling', 'stone', 'TUFF_SLAB', 'TUFF_SLAB', previous='water[level=8]',
             suffix='type=bottom,waterlogged=false')
        case('slab.top', 'stone', 'TUFF_SLAB', 'TUFF_SLAB', hit='same',
             previous='tuff_slab[type=bottom,waterlogged=true]', suffix='type=double,waterlogged=false')
        case('slab.underside', 'stone', 'TUFF_SLAB', 'TUFF_SLAB', hit='same_ceiling',
             previous='tuff_slab[type=top]', suffix='type=double')
        case('slab.center_high', 'stone', 'TUFF_SLAB', 'TUFF_SLAB', hit='same_wall', y=0.75,
             previous='tuff_slab[type=bottom]', suffix='type=double')
        case('slab.other', 'tuff_slab[type=bottom]', 'TUFF_SLAB', 'TUFF_SLAB', side=True, y=0.25,
             suffix='type=bottom')
        case('slab.adjacent', 'stone', 'TUFF_SLAB', 'TUFF_SLAB', side=True, y=0.25,
             previous='tuff_slab[type=bottom]', suffix='type=double')
        case('slab.full', 'stone', 'TUFF_SLAB', previous='tuff_slab[type=double]',
             interacts=0, suffix='type=double')
        case('slab.cancel', 'stone', 'TUFF_SLAB', mode='cancel', hit='same',
             previous='tuff_slab[type=bottom,waterlogged=true]', places=1, suffix='type=bottom,waterlogged=true')
        case('slab.early', 'stone', 'TUFF_SLAB', mode='interact', hit='same',
             previous='tuff_slab[type=bottom]', suffix='type=bottom')
        case('candle', 'stone', 'CANDLE', 'CANDLE', hit='same', previous='candle[candles=2]', suffix='candles=3')
        case('snow', 'stone', 'SNOW', 'SNOW', hit='same', previous='snow[layers=3]', suffix='layers=4')
        case('pickle', 'stone', 'SEA_PICKLE', 'SEA_PICKLE', hit='same',
             previous='sea_pickle[pickles=2,waterlogged=true]', suffix='pickles=3,waterlogged=true')
        case('egg', 'sand', 'TURTLE_EGG', 'TURTLE_EGG', hit='same', previous='turtle_egg[eggs=2]', suffix='eggs=3')
        case('flowers', 'dirt', 'PINK_PETALS', 'PINK_PETALS', hit='same',
             previous='pink_petals[flower_amount=2]', suffix='flower_amount=3')
        case('cane', 'sand', 'SUGAR_CANE', 'SUGAR_CANE', mode='water')

        travel(a, 'ProbeA', 'the_nether', 'nether.a')
        world = 'world_nether'
        together = False
        expect('cold.nether', '/supportprobe unloaded', 'SP unloaded world_nether true', 6.0)
        case('nether.unsupported', 'stone', 'OAK_SAPLING')
        case('nether.torch', 'stone', 'TORCH', 'TORCH')
        case('nether.merge', 'stone', 'TUFF_SLAB', 'TUFF_SLAB', hit='same',
             previous='tuff_slab[type=bottom]', suffix='type=double')
        expect('isolation', '/execute in overworld if block 19 222 20 sugar_cane', 'Test passed')
        travel(b, 'ProbeB', 'the_nether', 'nether.b')
        together = True
        case('nether.late', 'stone', 'TORCH', mode='break_late', places=1)
        case('nether.wall', 'stone', 'TORCH', 'WALL_TORCH', side=True, suffix='wall_torch[facing=east]')

        travel(a, 'ProbeA', 'the_end', 'end.a')
        world = 'world_the_end'
        together = False
        expect('cold.end', '/supportprobe unloaded', 'SP unloaded world_the_end true', 6.0)
        expect('creative', '/gamemode creative ProbeA', 'Creative')
        case('end.invalid', 'stone', 'OAK_SAPLING', creative=True)
        case('end.support', 'dirt', 'OAK_SAPLING', 'OAK_SAPLING', creative=True)
        case('end.creative', 'stone', 'TUFF_SLAB', 'TUFF_SLAB', hit='same',
             previous='tuff_slab[type=bottom]', creative=True, suffix='type=double')
        expect('nether.retained', '/execute in the_nether if block 19 222 20 wall_torch[facing=east]', 'Test passed')
    finally:
        b.close()


def main(action=trial, description=__doc__, phase="placement",
         plugin=("placement-support", "PlacementSupportProbe"), restart=None):
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=description)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--world-dir', type=Path, required=True)
    parser.add_argument('--classes', default=os.pathsep.join(
        str(root / 'java' / part / 'build' / 'classes') for part in ('rt', 'demo')))
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    out = args.out.resolve()
    if out.exists() and any(out.iterdir()):
        parser.error('Provide an empty --out directory')
    out.mkdir(exist_ok=True, parents=True)
    args.plugins = compile_plugin(out, args.classes, root, *plugin)
    p = Probe(out, 0)
    try:
        world = prepare_world(out, args.world_dir.resolve())
        boot(p, args, world, phase, lambda expect, bot: action(p, expect, bot), with_bot=True)
        if restart is not None:
            boot(p, args, world, phase + '.restart', restart)
    except Exception as exc:
        import traceback
        traceback.print_exc()
        p.check('completed', False, repr(exc))
    p.result.update({'checks_count': len(p.result['checks']), 'failed': p.failed, 'pass': not p.failed})
    (out / 'result.json').write_text(json.dumps(p.result, ensure_ascii=False, indent=2), encoding='utf8')
    print(json.dumps({'pass': not p.failed, 'checks': len(p.result['checks']), 'failed': p.failed}))
    return int(bool(p.failed))


if __name__ == '__main__':
    raise SystemExit(main())
