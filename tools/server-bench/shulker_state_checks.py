"""A Paper plugin edits an unplaced shulker tile. Check its locks and NBT through real restarts."""
from __future__ import annotations

import struct
from pathlib import Path

import functional_probe as fp
from command_probe import wait_until
from nether_portal_checks import check, click, tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from shulker_checks import A, ADMIN, block, mine, saved, tile
from smithing_probe import receive


def state(admin, action):
    command(admin, '/boxstate ' + action, 'BS ' + action + ' OK', timeout=30)


def select(admin, index):
    admin.send(0x34, struct.pack('>h', index))
    command(admin, '/list', ADMIN)


def check_lock(admin):
    select(admin, 0)
    start = click(admin, A, 3, 0, 10)
    command(admin, '/list', ADMIN)
    check(all(pid != 0x39 for pid, _, _ in admin.packets[start:]), 'lock opened empty-handed')
    select(admin, 2)
    start = len(admin.packets)
    admin.use_item_on(*A, 3, 11)
    view = receive(admin, start, 0x39)
    window, menu, title = view.vi(), view.vi(), view.text_component()
    view.end()
    check(window > 0 and menu == 20 and title in ('Vault', {'text': 'Vault'}), 'locked menu', title)
    admin.container_close(window)
    command(admin, '/list', ADMIN)


def run(args):
    out = stage(args, 'shulker-state', ADMIN)
    compile_plugin(out, Path(__file__).with_name('shulker-state-plugin'), 'ShulkerStateProbe')
    with server(out, args, 'place', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        command(admin, '/gamemode survival', 'Survival')
        tp(admin, admin, (15.5, -59., 8.5), ADMIN)
        state(admin, 'all')
        state(admin, 'seed')
        state(admin, 'check')
        print('PASS detached snapshots, data components and all colors', flush=True)
        click(admin, (15, -60, 5), 1, 0, 1)
        block(admin, A, 'red_shulker_box')
        state(admin, 'world')
        check_lock(admin)
    image = tile(out, A)
    check(image['PublicBukkitValues']['portable:marker'] == 71 and
          image['components']['minecraft:custom_data']['PublicBukkitValues']['portable:marker'] == 73
          and 'Key' in str(image['lock']), 'tile data', image)

    with server(out, args, 'mine', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        state(admin, 'world')
        check_lock(admin)
        # Mine immediately after rejoining. No movement packet has set the ground bit.
        select(admin, 1)
        start = mine(admin, A, 15)
        block(admin, A, 'air')
        tp(admin, admin, (15.5, -59., 5.5), ADMIN)
        check(wait_until(lambda: any(pid == 0x12 for pid, _, _ in admin.packets[start:]), 6), 'pickup')
        check(admin.wait_packet(lambda p: p[0] == 0x7a, 6, start), 'collect item')
        state(admin, 'check')
    log = (out / 'mine.log').read_text(encoding='utf8', errors='replace')
    check('dig START; expected_ticks=8 total_ms=400' in log, 'unexpected mining penalty on reconnect')
    boxes = [row for row in saved(out, ADMIN) if row['id'] == 'minecraft:red_shulker_box']
    check(len(boxes) == 1 and boxes[0]['Slot'] == 0, 'lost box', boxes)
    patch = boxes[0]['components']
    check(patch['minecraft:block_entity_data'] == {'id': 'minecraft:shulker_box',
           'PublicBukkitValues': {'portable:marker': 71}} and 'Key' in str(patch['minecraft:lock'])
          and patch['minecraft:custom_data']['PublicBukkitValues']['portable:marker'] == 73,
          'portable metadata', patch)
    with server(out, args, 'item', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        state(admin, 'check')
    print('PASS locked box, live and edited snapshot drops, independent item and block PDC, restart', flush=True)


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
