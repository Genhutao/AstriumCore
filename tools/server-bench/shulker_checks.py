"""Real protocol 774 portable boxes, event races, GUI and persistence through restarts."""
from __future__ import annotations

import json
from pathlib import Path
import struct
import time
import uuid

import functional_probe as fp
from command_probe import decode_block_updates, wait_until
from container_round2_probe import click_raw
from nether_portal_checks import check, click, tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from persistence_probe import nbt_read
from smithing_probe import Reader, receive
from world_region_scan import _chunk_nbt_from_payload, _read_nbt, read_region_payloads

ADMIN, RUNNER, RECEIVER = 'BoxWitness', 'BoxCarrier', 'BoxReceiver'
A, B = (15, -59, 5), (16, -59, 5)
RED, BLUE = (fp.item_id(color + '_SHULKER_BOX') for color in ('RED', 'BLUE'))
EMPTY = (0, 0, {})


def paper(admin, operation='read', **expected):
    text = command(admin, '/shulkerprobe ' + operation, 'SB ').decode('utf-8', 'replace')
    row = dict(word.split('=', 1) for word in text.split('SB ', 1)[1].split(' end', 1)[0].split())
    expected['errors'] = '-'
    for key, value in expected.items():
        check(row.get(key) == str(value), operation, key, value, row)
    return row


def stack(r, child=False):
    count = r.vi()
    if not count:
        return EMPTY
    item, added, removed = r.vi(), r.vi(), r.vi()
    check(1 <= count <= 64 and item > 0 and removed == 0, 'stack', count, item, removed)
    patch = {}
    for _ in range(added):
        key = r.vi()
        check(key not in patch, 'duplicate component', key)
        if key in (0, 6):
            data = r.body[r.off:]
            tag, end = _read_nbt(data[:1] + bytes(2) + data[1:])
            r.take(end - 2)
            patch[key] = tag
        elif key == 3:
            patch[key] = r.vi()
        elif key == 73 and not child:
            size = r.vi()
            check(0 <= size <= 27, 'container size', size)
            patch[key] = [stack(r, True) for _ in range(size)]
        else:
            raise AssertionError(('unexpected component', key, item))
    return count, item, patch


def pdc(value):
    return {'PublicBukkitValues': {'portable:marker': value}}


def expected(count):
    slots = [EMPTY] * 27
    slots[0] = (count, fp.item_id('DIAMOND'), {})
    slots[8] = (1, fp.item_id('DIAMOND_SWORD'), {3: 17, 0: pdc(1701)})
    slots[26] = (7, fp.item_id('STONE'), {})
    return slots


def verify_box(item, diamonds):
    check(item[:2] == (1, RED), 'outer stack', item)
    patch = item[2]
    check(set(patch) == {0, 6, 73} and patch[0] == pdc(2302)
          and patch[6] in ('Expedition', {'text': 'Expedition'})
          and patch[73] == expected(diamonds), 'portable contents', diamonds, patch)


def contents(bot, start, window=0):
    r = receive(bot, start, 0x12, window)
    wid, state, size = r.vi(), r.vi(), r.vi()
    check(wid == window and size == (63 if window else 46), 'window layout', wid, size)
    slots, cursor = [stack(r) for _ in range(size)], stack(r)
    r.end()
    return state, slots, cursor


def drops(bot, start):
    ids = set()
    decoded = {}
    for packet, data, _ in bot.packets[start:]:
        if packet not in (1, 0x61):
            continue
        r = Reader(data)
        entity = r.vi()
        if packet == 1:
            r.take(16)
            if r.vi() == 71:
                ids.add(entity)
        elif entity in ids and r.take(2) == b'\x08\x07':
            decoded[entity] = stack(r)
            check(r.take(1) == b'\xff', 'metadata terminator')
            r.end()
    return ids, decoded


def one_drop(bot, start, count):
    check(wait_until(lambda: drops(bot, start)[1], 5), 'missing drop', drops(bot, start))
    ids, items = drops(bot, start)
    check(len(ids) == 1 and ids == set(items), 'spilled contents', ids, items)
    entity = next(iter(ids))
    verify_box(items[entity], count)
    return entity


def saved(out, player):
    file = out / 'world/playerdata' / (str(uuid.UUID(bytes=fp.offline_uuid(player))) + '.dat')
    return nbt_read(file).get('Inventory', [])


def tile(out, xyz):
    x, y, z = xyz
    chunks = read_region_payloads(out / 'world/region/r.0.0.mca')
    nbt = _chunk_nbt_from_payload(chunks[x >> 4, z >> 4])
    rows = [tag for tag in nbt.get('block_entities', [])
            if tuple(tag.get(k) for k in 'xyz') == xyz]
    check(len(rows) < 2, 'duplicate block entities', rows)
    return rows[0] if rows else None


def verify_disk(rows, diamonds, portable):
    if portable:
        check([row['slot'] for row in rows] == [0, 8, 26], 'sparse item slots', rows)
        rows = [row['item'] for row in rows]
    else:
        rows = sorted(rows, key=lambda item: item['Slot'])
        check([row['Slot'] for row in rows] == [0, 8, 26], 'block slots', rows)
    check([(row['id'], row.get('count', 1)) for row in rows] ==
          [('minecraft:diamond', diamonds), ('minecraft:diamond_sword', 1), ('minecraft:stone', 7)],
          'inventory on disk', rows)
    sword = rows[1]['components']
    check(sword['minecraft:damage'] == 17 and sword['minecraft:custom_data'] == pdc(1701), 'sword', rows)


def verify_tile(out, point, count):
    image = tile(out, point)
    check(image and image['id'] == 'minecraft:shulker_box' and 'Expedition' in str(image['CustomName'])
          and image['components']['minecraft:custom_data'] == pdc(2302), 'placed box data', image)
    verify_disk(image['Items'], count, False)


def verify_player(out, count):
    boxes = [item for name in (RUNNER, RECEIVER) for item in saved(out, name)
             if item['id'] == 'minecraft:red_shulker_box']
    check(len(boxes) == 1 and boxes[0] in saved(out, RECEIVER), 'handoff', boxes)
    patch = boxes[0]['components']
    check('Expedition' in str(patch['minecraft:custom_name']) and patch['minecraft:custom_data'] == pdc(2302),
          'box shell', patch)
    verify_disk(patch['minecraft:container'], count, True)


def block(admin, pos, material):
    command(admin, '/execute if block %d %d %d %s' % (*pos, material), 'Test passed')


def setup(admin, join):
    fp.wait_initial_sync(admin)
    first, other = join(RUNNER), join(RECEIVER)
    for player in (first, other):
        fp.wait_initial_sync(player)
    tp(admin, admin, (12.5, -59., 7.5), ADMIN)
    tp(admin, first, (15.5, -59., 8.5), ADMIN)
    tp(admin, other, (19.5, -59., 8.5), ADMIN)
    return first, other


def open_box(bot, point, seq, count):
    start = len(bot.packets)
    bot.use_item_on(*point, 3, seq)
    r = receive(bot, start, 0x39)
    window, menu, title = r.vi(), r.vi(), r.text_component()
    r.end()
    check(menu == 20 and title in ('Expedition', {'text': 'Expedition'}), 'menu', menu, title)
    state, slots, cursor = contents(bot, start, window)
    check(window > 0 and cursor == EMPTY and slots[:27] == expected(count), 'slots on open', slots[:27], cursor)
    return window, state, slots


def check_open(admin, bot):
    for seq, obstacle in enumerate(['stone', 'stone_slab[type=bottom]'], 10):
        command(admin, '/setblock 15 -58 5 ' + obstacle, 'Changed the block')
        start = click(bot, A, 3, 0, seq)
        paper(admin, opens=0)
        check(all(pid != 0x39 for pid, _, _ in bot.packets[start:]), 'blocked lid', obstacle)
    command(admin, '/setblock 15 -58 5 stone_slab[type=top]', 'Changed the block')
    window, state, slots = open_box(bot, A, 12, 5)
    check(slots[56] == (1, BLUE, {}), 'blue fixture', slots[56])
    cursor = EMPTY

    def transfer(slot, mode=0):
        nonlocal state, slots, cursor
        start = len(bot.packets)
        click_raw(bot, window, state, slot, mode=mode)
        state, slots, cursor = contents(bot, start, window)

    transfer(56, 1)
    check(cursor == EMPTY and slots[56] == (1, BLUE, {}) and slots[:27] == expected(5), 'nested shift')
    transfer(56)
    check(cursor == (1, BLUE, {}) and slots[56] == EMPTY, 'blue on cursor')
    transfer(3)
    check(cursor == (1, BLUE, {}) and slots[:27] == expected(5), 'nested cursor')
    transfer(56)
    check(cursor == EMPTY and slots[56] == (1, BLUE, {}), 'return blue')
    transfer(26)
    check(cursor == (7, fp.item_id('STONE'), {}) and slots[26] == EMPTY, 'take last')
    transfer(26)
    check(cursor == EMPTY and slots[:27] == expected(5), 'return last')
    bot.container_close(window)
    command(bot, '/list', RUNNER)
    command(admin, '/setblock 15 -58 5 air', 'Changed the block')
    paper(admin, 'verify', result=5, opens=1)
    print('PASS half-cell collision, custom title, nested cursor / quick move rejection, last slot', flush=True)


def mine(bot, point, seq, *, creative=False):
    start = len(bot.packets)
    bot.player_action(0, *point, 1, seq)
    if not creative:
        # Start the survival mining interval at the server's START receipt.
        # Under concurrent joins the connection may still be processing its tool switch.
        check(bot.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq, 12, start),
              'no dig start acknowledgement', seq, bot.error)
        time.sleep(.64)
        seq += 1
        bot.player_action(2, *point, 1, seq)
    check(bot.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq, 12, start),
          'no dig acknowledgement', seq, bot.error)
    command(bot, '/list', bot.name)
    return start


def collected(bot, start, count):
    def received():
        for pid, body, _ in reversed(bot.packets[start:]):
            if pid != 0x12 or fp.read_vi(body)[0]:
                continue
            r = Reader(body)
            r.vi()
            r.vi()
            values = [stack(r) for _ in range(r.vi())]
            check(stack(r) == EMPTY, 'pickup on cursor')
            r.end()
            if any(item[1] == RED for item in values):
                boxes = [item for item in values if item[1] == RED]
                check(len(boxes) == 1, 'duplicate pickup', boxes)
                verify_box(boxes[0], count)
                return True
        return False
    check(wait_until(received, 8), 'pickup sync', bot.error)


def rules(args):
    out = stage(args, 'shulker-rules', ADMIN)
    compile_plugin(out, Path(__file__).with_name('shulker-plugin'), 'ShulkerProbe')
    with server(out, args, 'rules', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        first, other = setup(admin, join)
        command(admin, '/gamemode creative ' + RUNNER, 'Creative')
        command(admin, '/gamemode survival ' + RECEIVER, 'Survival')
        paper(admin, 'seed')
        click(first, (15, -60, 5), 1, 0, 50)
        paper(admin, 'verify', carrier=3, result=3)
        start = mine(first, A, 51, creative=True)
        block(admin, A, 'air')
        one_drop(first, start, 3)
        paper(admin, carrier=3, seen=3, breaks=1)
        pick = len(other.packets)
        tp(admin, other, (15.5, -59., 5.5), ADMIN)
        collected(other, pick, 3)
        tp(admin, other, (19.5, -59., 8.5), ADMIN)
        command(admin, '/setblock 15 -59 5 blue_shulker_box', 'Changed the block')
        mark = mine(first, A, 52, creative=True)
        block(admin, A, 'air')
        command(admin, '/gamemode survival ' + RUNNER, 'Survival')
        click(first, (15, -60, 5), 1, 0, 53)
        paper(admin, 'verify', carrier=0, result=3)
        first.send(0x34, struct.pack('>h', 1))
        command(first, '/list', RUNNER)
        paper(admin, 'suppress')
        mine(first, A, 54)
        block(admin, A, 'air')
        paper(admin, 'allow', receiver=3, wear=1)
        tp(admin, other, (15.5, -59., 8.5), ADMIN)
        click(other, (15, -60, 5), 1, 0, 56)
        paper(admin, 'verify', carrier=0, receiver=0, result=3)
        command(admin, '/gamerule doTileDrops false', 'is now set to: false')
        mine(first, A, 57)
        block(admin, A, 'air')
        paper(admin, carrier=0, receiver=0, wear=2)
        command(admin, '/setblock 10 -59 5 shulker_box', 'Changed the block')
        command(admin, '/setblock 10 -58 5 hopper[facing=down]', 'Changed the block')
        paper(admin, 'push')
        check(wait_until(lambda: paper(admin, 'observe')['result'] == '2', 6), 'hopper push')
        command(admin, '/setblock 10 -60 5 hopper[facing=down]', 'Changed the block')
        check(wait_until(lambda: paper(admin, 'extract')['result'] == '2', 6), 'hopper pull')
        check(not drops(first, mark)[0], 'suppressed drop', drops(first, mark))
    check(not tile(out, (10, -59, 5)).get('Items'), 'hopper pull disk')
    above, below = tile(out, (10, -58, 5)), tile(out, (10, -60, 5))
    check([(it['id'], it.get('count', 1)) for it in above['Items']] == [('minecraft:blue_shulker_box', 1)],
          'hopper rejected box on disk', above)
    check([(it['id'], it.get('count', 1)) for it in below['Items']] == [('minecraft:diamond', 2)],
          'hopper received diamonds on disk', below)
    print('PASS creative filled / empty, event suppression, doTileDrops and both hopper directions', flush=True)


def capacity(args):
    import zlib
    from player_death_probe import saved_drops
    out = stage(args, 'shulker-full', ADMIN)
    compile_plugin(out, Path(__file__).with_name('shulker-plugin'), 'ShulkerProbe')
    items = out / 'world/item-drops.dat'
    data = b''.join(struct.pack('>8I8d', 0, fp.item_id('STONE'), 64, 0, 0, 1, 0, 0,
                                10000.5 + i * 2, -59, .5, 5., 0., 0., 0., 0.) for i in range(4096))
    items.write_bytes(b'ASTDROP\x02' + struct.pack('>III', 774, 4096, zlib.crc32(data)) + data)
    with server(out, args, 'full', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        first, _ = setup(admin, join)
        command(admin, '/gamemode survival ' + RUNNER, 'Survival')
        paper(admin, 'seed')
        click(first, (15, -60, 5), 1, 0, 80)
        paper(admin, 'verify', carrier=0, result=3)
        first.send(0x34, struct.pack('>h', 1))
        command(first, '/list', RUNNER)
        start = mine(first, A, 81)
        block(admin, A, 'red_shulker_box')
        paper(admin, 'natural', result=0, carrier=0, breaks=1, wear=0)
        block(admin, A, 'red_shulker_box')
        paper(admin, 'verify', result=3, wear=0)
        check(not drops(first, start)[0], 'unreserved drop')
    verify_tile(out, A, 3)
    rows = saved_drops(items.read_bytes())
    check(len(rows) == 4096 and all(row[1] == fp.item_id('STONE') for row in rows), 'occupied pool')
    print('PASS 4,096 occupied drop slots preserve the box, inventory and tool', flush=True)


def run(args):
    out = stage(args, 'shulker', ADMIN)
    compile_plugin(out, Path(__file__).with_name('shulker-plugin'), 'ShulkerProbe')
    report = {}
    with server(out, args, 'place', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        first, other = setup(admin, join)
        for player in (first, other):
            command(admin, '/gamemode survival ' + player.name, 'Survival')
        start = len(first.packets)
        paper(admin, 'seed', carrier=3, receiver=0)
        verify_box(contents(first, start)[1][36], 3)
        for seq, mode, carried in [(1, 'deny', 3), (2, 'swap', 5), (3, 'allow', 0)]:
            paper(admin, mode)
            click(first, (15, -60, 5), 1, 0, seq)
            block(admin, A, 'air' if carried else 'red_shulker_box[facing=up]')
            report[mode] = paper(admin, places=seq, hand='HAND', seen=5 if seq == 3 else 3,
                                 carrier=carried, receiver=0)
        paper(admin, 'verify', result=5)
        print('PASS veto, same-color hand mutation, survival placement and snapshot isolation', flush=True)
    verify_tile(out, A, 5)
    with server(out, args, 'carry', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        first, other = setup(admin, join)
        paper(admin, 'verify', result=5, carrier=0, receiver=0, wear=0)
        check_open(admin, first)
        first.send(0x34, struct.pack('>h', 1))
        command(first, '/list', RUNNER)
        for seq, mode in enumerate(['veto', 'stale', 'allow'], 1):
            paper(admin, mode)
            witness, pick = len(admin.packets), len(other.packets)
            start = mine(first, A, 20 + seq * 2)
            accepted = mode == 'allow'
            block(admin, A, 'air' if accepted else 'red_shulker_box[facing=up]')
            report['mine_' + mode] = paper(admin, breaks=seq, seen=6 if accepted else 5,
                                           carrier=0, receiver=0, wear=int(accepted))
            if not accepted:
                paper(admin, 'verify', result=5 + int(mode == 'stale'))
                check(not drops(first, start)[0] and not drops(admin, witness)[0], 'failed break drop', mode)
                continue
            check(wait_until(lambda: decode_block_updates(first.packets, start).get(A) == 0, 3), 'no air update')
            ids = [one_drop(player, mark, 6) for player, mark in ((first, start), (other, pick), (admin, witness))]
            check(len(set(ids)) == 1, 'different drop ids', ids)
            tp(admin, other, (15.5, -59., 5.5), ADMIN)
            collected(other, pick, 6)
            paper(admin, carrier=0, receiver=6, wear=1)
        print('PASS veto, stale inventory, tool wear, single packed entity and second-player pickup', flush=True)
    check(tile(out, A) is None, 'stale entity after break')
    verify_player(out, 6)
    with server(out, args, 'redeploy', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        first, other = setup(admin, join)
        paper(admin, carrier=0, receiver=6)
        tp(admin, other, (16.5, -59., 8.5), ADMIN)
        command(admin, '/setblock 15 -59 5 stone', 'Changed the block')
        other.player_action(6, 0, 0, 0, 0, 0)
        command(other, '/list', RECEIVER)
        click(other, A, 5, 1, 31)
        block(admin, B, 'red_shulker_box[facing=east]')
        report['offhand'] = paper(admin, 'verify 16', receiver=0, places=1, hand='OFF_HAND', result=6)
        command(admin, '/setblock 17 -59 5 stone', 'Changed the block')
        denied = click(other, B, 3, 0, 32)
        paper(admin, opens=0)
        check(all(pid != 0x39 for pid, _, _ in other.packets[denied:]), 'side lid blocked')
        command(admin, '/setblock 17 -59 5 air', 'Changed the block')
        window, _, _ = open_box(first, B, 33, 6)
        first.container_close(window)
        command(first, '/list', RUNNER)
        paper(admin, 'verify 16', opens=1, result=6)
    verify_tile(out, B, 6)
    check(not any(row['id'] == 'minecraft:red_shulker_box' for row in saved(out, RECEIVER)), 'offhand not consumed')
    with server(out, args, 'natural', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        first, other = setup(admin, join)
        paper(admin, 'verify 16', result=6)
        start = len(first.packets)
        report['natural'] = paper(admin, 'natural 16', result=6, breaks=0)
        block(admin, B, 'air')
        one_drop(first, start, 6)
    from player_death_probe import saved_drops
    saved_rows = saved_drops((out / 'world/item-drops.dat').read_bytes())
    check(len(saved_rows) == 1 and saved_rows[0][:3] == (0, RED, 1), 'stored item drop', saved_rows)
    reader = Reader(fp.vi(1) + fp.vi(RED) + saved_rows[0][3])
    verify_box(stack(reader), 6)
    reader.end()
    with server(out, args, 'recover-drop', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        first, other = setup(admin, join)
        paper(admin, receiver=0, carrier=0)
        one_drop(first, 0, 6)
        pick = len(other.packets)
        tp(admin, other, (16.5, -59., 5.5), ADMIN)
        collected(other, pick, 6)
        paper(admin, receiver=6)
    verify_player(out, 6)
    check(tile(out, B) is None, 'stale entity after natural break')
    print('PASS player save, offhand placement across chunk edge, side lid, natural break, drop save and pickup', flush=True)
    rules(args)
    capacity(args)

    (out / 'report.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print('PASS portable shulker boxes', flush=True)


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
