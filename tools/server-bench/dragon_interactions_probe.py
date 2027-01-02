"""Protocol 774 right-click and dig tests for dragon breath, ordinary water and dragon eggs."""
from __future__ import annotations

import json
from pathlib import Path
import shutil
import struct
import math

import dragon_battle_probe as battle
import functional_probe as fp
from arrow_checks import arrow_spawns, meta, removed
from command_probe import decode_block_updates, decode_sound_events, wait_until
from dimension_probe import parse_sync_pos
from dragon_battle_probe import ADMIN, DRAGON_EGG, check, goto
from eye_of_ender_probe import use
from paper_probe_host import arguments, command, compile_plugin, server, stage
from smithing_probe import Reader

PLAYER = 'DragonNorth'
BOTTLE, WATER, BREATH, APPLE, CARROT = map(fp.item_id, ('GLASS_BOTTLE', 'POTION', 'DRAGON_BREATH', 'APPLE', 'CARROT'))
WATER_SOUND, BREATH_SOUND = 197, 198  # 774 network holders are registry IDs plus one.
AREA_EFFECT_CLOUD = 3


def probe(admin, operation='read', **expected):
    message = command(admin, '/dragoninteract ' + operation, 'DI ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in message.split('DI ', 1)[1].split(' end', 1)[0].split())
    expected['errors'] = '-'
    for key, value in expected.items():
        check(row.get(key) == str(value), 'Paper event', operation, key, value, row)
    return row


def stack(data, pos):
    count, pos = fp.read_vi(data, pos)
    if not count:
        return (0, 0, None), pos
    item, pos = fp.read_vi(data, pos)
    added, pos = fp.read_vi(data, pos)
    deleted, pos = fp.read_vi(data, pos)
    check(not deleted, 'unexpected removed components', data.hex())
    contents = None
    for _ in range(added):
        kind, pos = fp.read_vi(data, pos)
        if kind == 49:
            check(data[pos] == 1, 'missing potion base')
            contents, pos = fp.read_vi(data, pos + 1)
            check(data[pos:pos+3] == bytes(3), 'water extensions')
            pos += 3
        elif kind == 6:
            reader = Reader(data)
            reader.off = pos
            contents = reader.text_component()
            pos = reader.off
        else:
            raise AssertionError(('unexpected component', kind, data.hex()))
    return (count, item, contents), pos


def client_inventory(bot, mark):
    # Ignore the carried cursor, translate SetPlayerInventory to container slots.
    slots = {}
    for pid, body, _ in bot.packets[mark:]:
        if pid not in (0x12, 0x14, 0x6a):
            continue
        key, pos = fp.read_vi(body)
        if pid == 0x6a:
            target = 36 + key if key < 9 else 45 if key == 40 else key
            slots[target], _ = stack(body, pos)
        elif key == 0:
            _, pos = fp.read_vi(body, pos)
            if pid == 0x14:
                target, = struct.unpack_from('>H', body, pos)
                slots[target], _ = stack(body, pos+2)
            else:
                size, pos = fp.read_vi(body, pos)
                for target in range(size):
                    slots[target], pos = stack(body, pos)
    return slots


def sound_ids(bot, mark):
    return [row[0] for row in decode_sound_events(bot.packets, mark)
            if row[0] in (WATER_SOUND, BREATH_SOUND)]


def arm(admin, kind, hand, amount=1, mode='allow'):
    return probe(admin, f"arm {kind} {'off' if hand else 'main'} {amount} {mode}",
                 clicks=0, vetoes=0, moves=0, hand='-', action='-', mode=mode)


def actor_in_overworld(admin, join):
    fp.wait_initial_sync(admin)
    actor = join(PLAYER)
    fp.wait_initial_sync(actor)
    command(admin, '/gamemode survival ' + PLAYER, 'Survival')
    command(admin, '/gamerule doMobSpawning false', 'is now set to: false')
    return actor


def goto_root(admin, actor, point):
    mark = len(actor.packets)
    command(admin, f'/tp {actor.name} ' + ' '.join(map(str, point)), 'Teleported')
    check(actor.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == point, 10, mark),
          'overworld teleport', point)
    actor.move(*point)
    command(actor, '/list', ADMIN)


def bottle(admin, actor, seq, hand, mode, count, *, dragon=False, creative=False, pitch=90.):
    arm(admin, 'bottle', hand, count, mode)
    mark = len(actor.packets)
    use(actor, hand, seq, pitch=pitch)
    command(actor, '/list', ADMIN)
    approved = mode == 'allow'
    swapped = mode == 'swap'
    remaining = 0 if swapped else count - int(approved and not creative)
    result_id = BREATH if dragon else WATER
    expected_item = CARROT if swapped else BOTTLE if remaining else result_id
    expected_count = 3 if swapped else remaining or 1
    row = probe(admin, clicks=1, hand='OFF_HAND' if hand else 'HAND', bottles=remaining,
                vetoes=int(mode == 'cancel'), breath=int(approved and dragon), water=int(approved and not dragon),
                named=str(mode == 'custom').lower(), below='WATER')
    check(row['action'] == 'RIGHT_CLICK_BLOCK', 'source ray', row)
    held_slot = 45 if hand else 36
    slots = client_inventory(actor, mark)
    check(held_slot in slots and slots[held_slot][:2] == (expected_count, expected_item),
          'client hand', mode, slots.get(held_slot), expected_item, expected_count)
    if mode == 'custom':
        check(slots[held_slot][2] is not None, 'custom name lost', slots[held_slot])
    if approved:
        results = [slot for slot in slots.values() if slot[1] == result_id]
        check(results == [(1, result_id, None if dragon else 0)], 'one filled bottle', results)
    sounds = sound_ids(actor, mark)
    check(sounds == ([BREATH_SOUND if dragon else WATER_SOUND] if approved else []), 'fill sound', sounds)
    print('PASS bottle', 'breath' if dragon else 'water', mode, hand, count, '->', row['main'], row['off'],
          'creative' if creative else 'survival', flush=True)
    return row


def water(admin, actor):
    goto_root(admin, actor, (10.5, -58., 10.5))
    probe(admin, 'water', below='WATER')
    results = []
    for seq, (hand, mode, count) in enumerate(((0, 'cancel', 1), (1, 'swap', 2),
                                              (0, 'allow', 1), (1, 'allow', 3)), 20):
        results.append(bottle(admin, actor, seq, hand, mode, count))
    command(admin, '/execute if block 10 -59 10 water[level=0]', 'Test passed')
    return results


def eggs(admin, actor):
    # One open floor within the teleport bounds keeps the chosen destination
    # observable before a separate, deliberate support removal exercises gravity.
    origin = (16, 140, 16)
    command(admin, '/fill 1 133 1 31 147 31 stone', 'Successfully filled', 30)
    command(admin, '/fill 1 140 1 31 140 31 air', 'Successfully filled', 30)
    command(admin, '/fill 16 141 16 16 141 18 air', 'Successfully filled')
    goto_root(admin, actor, (16.5, 140., 18.5))
    command(admin, '/setblock 16 140 16 dragon_egg', 'Changed the block')
    report = []
    for seq, (hand, attack, mode) in enumerate(((0, False, 'cancel'), (1, False, 'deny'),
                                               (0, False, 'stale'), (0, True, 'deny'),
                                               (0, False, 'borderBefore'), (1, False, 'borderAfter'),
                                               (1, False, 'allow'), (0, True, 'allow')), 40):
        arm(admin, 'egg', hand, 1, mode)
        mark = len(actor.packets)
        if attack:
            actor.player_action(0, *origin, 1, seq)
        else:
            body = fp.vi(hand) + struct.pack('>q', fp.pack_block_pos(*origin)) + fp.vi(1)
            actor.send(0x3f, body + struct.pack('>fff', .5, 1., .5) + bytes(2) + fp.vi(seq))
        check(actor.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq, 10, mark),
              'missing egg acknowledgement', mode, attack, seq, actor.error)
        command(actor, '/list', ADMIN)
        blocked = mode in ('cancel', 'borderBefore')
        row = probe(admin, 'restore' if mode.startswith('border') else 'read',
                    clicks=1, moves=int(not blocked), hand='OFF_HAND' if hand else 'HAND',
                    action='LEFT_CLICK_BLOCK' if attack else 'RIGHT_CLICK_BLOCK',
                    vetoes=int(mode in ('cancel', 'deny')), main='APPLE:7' if hand else 'STICK:1',
                    off='STICK:1' if hand else 'APPLE:7')
        check(row['from'] == '16,140,16', 'egg click location', row)
        report.append(row)
        if blocked:
            check(row['to'] == '-', 'move after cancelled or out-of-border click', row)
        else:
            target = tuple(map(int, row['to'].split(',')))
            check(target != origin and all(abs(old - new) <= n for old, new, n in zip(origin, target, (15, 7, 15))),
                  'invalid egg target', row)
            pos = ' '.join(map(str, target))
        if mode != 'allow':
            command(admin, '/execute if block 16 140 16 dragon_egg', 'Test passed')
            if mode in ('deny', 'stale', 'borderAfter'):
                block = 'gold_block' if mode == 'stale' else 'air'
                command(admin, f'/execute if block {pos} {block}', 'Test passed')
        else:
            check(wait_until(lambda: decode_block_updates(actor.packets, mark).get(origin) == 0, 5),
                  'missing egg source removal', row)
            command(admin, '/execute if block 16 140 16 air', 'Test passed')
            x, _, z = target
            landed = (x, 140, z)
            check(wait_until(lambda: decode_block_updates(actor.packets, mark).get(landed) == DRAGON_EGG, 5),
                  'egg not visible at destination', target, decode_block_updates(actor.packets, mark))
            command(admin, f'/execute if block {x} 140 {z} dragon_egg', 'Test passed')
            if not attack:
                command(admin, f'/setblock {x} 140 {z} air', 'Changed the block')
                command(admin, '/setblock 16 140 16 dragon_egg', 'Changed the block')
            else:
                fall = len(actor.packets)
                command(admin, f'/setblock {x} 139 {z} air', 'Changed the block')
                check(wait_until(lambda: decode_block_updates(actor.packets, fall).get((x, 139, z)) == DRAGON_EGG, 5),
                      'egg did not follow support removal', target)
                command(admin, f'/execute if block {x} 139 {z} dragon_egg if block {x} 140 {z} air', 'Test passed')
        print('PASS dragon egg', mode, row['action'], row['hand'], row['to'], flush=True)
    return report


def cloud_rows(bot, wire, start=0):
    result = []
    for data in meta(bot, start, wire):
        check(data[:2] == bytes((8, 3)) and data[6:8] == bytes((9, 8)) and data[8] in (0, 1)
              and data[9:] == bytes((10, 16, 8)) + struct.pack('>fB', 1., 255), 'cloud metadata', data.hex())
        radius, = struct.unpack_from('>f', data, 2)
        result.append((radius, data[8] != 0))
    return result


def breath(admin, actor, witness):
    def active():
        return [shot for shot in arrow_spawns(actor, 0, AREA_EFFECT_CLOUD)
                if not removed(actor, 0, shot[0]) and (5., True) in cloud_rows(actor, shot[0])]

    if not active():
        probe(admin, 'cloud')
    check(wait_until(active, 12), 'missing dragon breath pool', actor.error)
    wire, uid, pos, *_ = active()[-1]
    check(wait_until(lambda: (5., False) in cloud_rows(actor, wire), 4), 'cloud never left warmup', wire)
    check(wait_until(lambda: any(row[:3] == (wire, uid, pos) for row in arrow_spawns(witness, 0, AREA_EFFECT_CLOUD)),
                     4), 'cloud missing for observer', wire)
    check(not arrow_spawns(admin, 0, AREA_EFFECT_CLOUD), 'End cloud leaked into the overworld')
    # A real water source lies directly under the hand ray. The cloud has
    # priority, even if the attempted collection is denied by a listener.
    x, y, z = pos
    goto(admin, actor, (math.floor(x) + 1.5, y, math.floor(z) + .5))
    probe(admin, 'water', below='WATER')
    report = []
    radius = 5.
    for seq, (hand, mode, count) in enumerate(((0, 'cancel', 1), (1, 'swap', 2), (0, 'custom', 2),
                                              (0, 'allow', 1), (1, 'allow', 3), (0, 'allow', 2)), 60):
        creative = seq == 65
        if creative:
            command(admin, '/gamemode creative ' + actor.name, 'Creative')
        mark = len(actor.packets)
        after = bottle(admin, actor, seq, hand, mode, count, dragon=True, creative=creative)
        report.append(after)
        if mode == 'allow':
            radius -= .5
            check(wait_until(lambda: (radius, False) in cloud_rows(actor, wire, mark), 3),
                  'collection did not shrink the cloud once', wire, radius, cloud_rows(actor, wire))
        else:
            check(not cloud_rows(actor, wire, mark), 'vetoed use shrank the cloud', mode)
    check([r for r, waiting in cloud_rows(actor, wire) if not waiting] == [5., 4.5, 4., 3.5],
          'unexpected cloud debit', cloud_rows(actor, wire))
    check(cloud_rows(actor, wire) == cloud_rows(witness, wire), 'observer metadata mismatch')
    command(admin, '/gamemode survival ' + actor.name, 'Survival')
    check(wait_until(lambda: int(probe(admin)['hits']) > 0, 3), 'no cancellable dragon breath damage')
    # Exhaust the original radius with exactly seven more offhand packets.
    # The stack remains active for all uses and the next click must reach water.
    arm(admin, 'bottle', 1, 8)
    drain = len(actor.packets)
    for i in range(7):
        use(actor, 1, 70 + i, pitch=90.)
        if i < 6:
            expected = 3. - .5*i
            check(wait_until(lambda: (expected, False) in cloud_rows(actor, wire, drain), 2),
                  'missing cloud shrink', i, cloud_rows(actor, wire, drain))
    check(wait_until(lambda: removed(actor, drain, wire) and removed(witness, 0, wire), 3),
          'empty cloud not removed', wire)
    final = probe(admin, clicks=7, bottles=1, water=0, breath=7, main='APPLE:7', off='GLASS_BOTTLE:1')
    slots = client_inventory(actor, drain)
    check(slots[45][:2] == (1, BOTTLE) and sum(n for n, key, _ in slots.values() if key == BREATH) == 7,
          'client charge on repeated use', slots)
    check(sound_ids(actor, drain) == [BREATH_SOUND] * 7, 'repeated breath sounds', sound_ids(actor, drain))
    check(not active(), 'overlapping dragon breath clouds before water fallback', active())
    final_mark = len(actor.packets)
    use(actor, 1, 78, pitch=90.)
    command(actor, '/list', ADMIN)
    fallback = probe(admin, clicks=8, bottles=0, water=1, breath=7, off='POTION:1', below='WATER')
    slots = client_inventory(actor, final_mark)
    check(slots[45] == (1, WATER, 0) and sound_ids(actor, final_mark) == [WATER_SOUND],
          'wrong water fallback', slots, sound_ids(actor, final_mark))
    print('PASS observer sync, ten cloud debits, removal and first water fallback', wire, flush=True)
    return dict(wire=wire, uuid=uid, position=pos, cases=report, metadata=cloud_rows(actor, wire),
                exhausted=final, water_after=fallback)


def run(args):
    out = stage(args, 'dragon-interactions', ADMIN)
    if args.deps_cp:
        shutil.copyfile(args.deps_cp, out / 'tools/codegen/deps-cp.txt')
    compile_plugin(out, Path(__file__).with_name('dragon-interactions-plugin'), 'DragonInteractions')
    report = dict(protocol=774, scenario=args.scenario)
    if args.scenario != 'breath':
        with server(out, args, 'interactions', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
            actor = actor_in_overworld(admin, join)
            if args.scenario in ('all', 'water'):
                report['water'] = water(admin, actor)
            if args.scenario in ('all', 'egg'):
                report['egg'] = eggs(admin, actor)
    if args.scenario in ('all', 'breath'):
        arena = out
        if args.scenario == 'all':
            arena = stage(args, 'dragon-breath', ADMIN)
            shutil.copytree(out / 'plugins', arena / 'plugins')
            shutil.copyfile(out / 'tools/codegen/deps-cp.txt', arena / 'tools/codegen/deps-cp.txt')
            report['breath_stage'] = str(arena)
        with server(arena, args, 'breath', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
            actor, witness = battle.prepare(admin, join, restart=False)
            report['breath'] = breath(admin, actor, witness)
    (out / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print('PASS', out / 'result.json', flush=True)


if __name__ == '__main__':
    parser = arguments(__doc__)
    parser.add_argument('--scenario', choices=('water', 'breath', 'egg', 'all'), default='all')
    parser.add_argument('--deps-cp', type=Path, help='alternate Paper dependency classpath file')
    run(parser.parse_args())
