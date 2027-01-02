"""Large portable inventories across the inline boundary, live mutations and world restarts."""
from __future__ import annotations

from pathlib import Path
import struct

import functional_probe as fp
from command_probe import wait_until
from container_round2_probe import click_raw
from nether_portal_checks import check, click, tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from player_death_probe import saved_drops
from shulker_checks import A, ADMIN, RED, block, mine, pdc, saved, stack, tile
from shulker_state_checks import select, state
from smithing_probe import Reader


def payload(slot, revision):
    return bytes((slot * 11 + i * 37 + (i >> 8) * 19 + revision) & 255 for i in range(2048))


def verify_box(row, revision):
    check(row[:2] == (1, RED) and set(row[2]) == {73}, 'outer stack', row[:2], list(row[2]))
    contents = row[2][73]
    check(len(contents) == 27, 'truncated box')
    for slot, item in enumerate(contents):
        check(item == (slot + 1, fp.item_id('STONE'), {0: pdc(payload(slot, revision))}),
              'slot bytes', slot, revision)


def verify_disk(rows, portable):
    rows = sorted(rows, key=lambda row: row['slot' if portable else 'Slot'])
    check(len(rows) == 27, 'row count', len(rows))
    for slot, row in enumerate(rows):
        check(row['slot' if portable else 'Slot'] == slot, 'slot index', slot)
        item = row['item'] if portable else row
        check(item['id'] == 'minecraft:stone' and item.get('count', 1) == slot + 1 and
              item['components']['minecraft:custom_data'] == pdc(payload(slot, 0)), 'saved slot', slot)


def metadata(bot, start, revision=0, wanted=None):
    def packet(value):
        pid, body, _ = value
        if pid != 0x61 or len(body) < 4096:
            return False
        r = Reader(body)
        entity = r.vi()
        return (wanted is None or wanted == entity) and r.take(2) == b'\x08\x07'

    match = check(bot.wait_packet(packet, 10, start), 'missing large drop', revision, bot.error)
    r = Reader(match[1])
    entity = r.vi()
    r.take(2)
    verify_box(stack(r), revision)
    check(r.take(1) == b'\xff', 'metadata terminator')
    r.end()
    return entity


def picked(bot, start):
    def current():
        for pid, data, _ in reversed(bot.packets[start:]):
            if pid != 0x12 or len(data) < 4096:
                continue
            r = Reader(data)
            if r.vi() != 0:
                continue
            version = r.vi()
            rows = [stack(r) for _ in range(r.vi())]
            check(stack(r)[0] == 0, 'box on cursor')
            r.end()
            boxes = [item for item in rows if item[1] == RED]
            if not boxes:
                continue
            check(len(boxes) == 1, 'duplicate box')
            verify_box(boxes[0], 0)
            return (version,)
        return None

    check(bot.wait_packet(lambda p: p[0] == 0x7a, 10, start), 'missing collection')
    check(wait_until(current, 8), 'missing inventory', bot.error)
    state(bot, 'largecheck')
    return current()[0]


def verify_saved_drop(out):
    rows = saved_drops((out / 'world/item-drops.dat').read_bytes())
    check(len(rows) == 1 and rows[0][:3] == (0, RED, 1), 'saved drop', len(rows))
    patch = rows[0][3]
    r = Reader(fp.vi(1) + fp.vi(RED) + patch)
    verify_box(stack(r), 0)
    r.end()
    print('PASS all 27 nested byte arrays, item-drops.dat patch length', len(patch), flush=True)


def run(args):
    out = stage(args, 'shulker-payload', ADMIN)
    compile_plugin(out, Path(__file__).with_name('shulker-state-plugin'), 'ShulkerStateProbe')
    with server(out, args, 'place', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        command(admin, '/gamemode survival', 'Survival')
        tp(admin, admin, (15.5, -59., 8.5), ADMIN)
        state(admin, 'large')
        state(admin, 'largecheck')
        click(admin, (15, -60, 5), 1, 0, 1)
        block(admin, A, 'red_shulker_box')
        state(admin, 'largeblock')
    verify_disk(tile(out, A)['Items'], False)
    with server(out, args, 'break', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        state(admin, 'largeblock')
        select(admin, 1)
        start = mine(admin, A, 21)
        block(admin, A, 'air')
        entity = metadata(admin, start)
        start = len(admin.packets)
        state(admin, 'largeedit')
        metadata(admin, start, 1, entity)
        start = len(admin.packets)
        state(admin, 'largereuse')
        check(metadata(admin, start) != entity, 'wire id reused')
        state(admin, 'largeground')
    verify_saved_drop(out)
    check(tile(out, A) is None, 'stale tile')
    print('PASS live and detached drops, same-length plugin update, large to inline to large, slot reuse', flush=True)
    with server(out, args, 'pickup', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        metadata(admin, 0)
        state(admin, 'largeground')
        start = len(admin.packets)
        tp(admin, admin, (15.5, -59., 5.5), ADMIN)
        version = picked(admin, start)
        # The menu throws along the camera direction with a 40 tick delay.
        # Aim down so this bot can recover the real entity without chasing it.
        admin.send(0x1e, struct.pack('>dddffB', 15.5, -59., 5.5, 0., 90., 1))
        command(admin, '/list', ADMIN)
        start = len(admin.packets)
        click_raw(admin, 0, version, 36, 1, 4)
        metadata(admin, start)
        state(admin, 'largeground')
        picked(admin, start)
        print('PASS inventory throw and re-collection', flush=True)
    boxes = [item for item in saved(out, ADMIN) if item['id'] == 'minecraft:red_shulker_box']
    check(len(boxes) == 1 and boxes[0]['Slot'] == 0, 'saved player')
    verify_disk(boxes[0]['components']['minecraft:container'], True)
    with server(out, args, 'natural', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        state(admin, 'largecheck')
        select(admin, 0)
        tp(admin, admin, (15.5, -59., 8.5), ADMIN)
        click(admin, (15, -60, 5), 1, 0, 1)
        block(admin, A, 'red_shulker_box')
        start = len(admin.packets)
        state(admin, 'largenatural')
        metadata(admin, start)
        block(admin, A, 'air')
    verify_saved_drop(out)
    with server(out, args, 'throw', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        start = len(admin.packets)
        tp(admin, admin, (15.5, -59., 5.5), ADMIN)
        picked(admin, start)
        select(admin, 0)
        start = len(admin.packets)
        admin.player_action(4, 0, 0, 0, 0, 0)
        metadata(admin, start)
        state(admin, 'largeground')
    verify_saved_drop(out)
    check(not any(row['id'] == 'minecraft:red_shulker_box' for row in saved(out, ADMIN)), 'duplicated on Q')
    print('PASS cold pickup, player save, re-placement, breakNaturally, restart, Q drop', flush=True)


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
