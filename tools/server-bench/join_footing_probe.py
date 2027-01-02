"""Check the first dig after reconnect, before any move packet can supply onGround."""
from __future__ import annotations

import re

import functional_probe as fp
from nether_portal_checks import check, tp
from paper_probe_host import arguments, command, server, stage
from shulker_checks import saved

ADMIN = 'FootingWitness'
# A full cube, bottom slab, unsupported air, and a narrow overlap across a chunk boundary.
CASES = [
    ('OnCube',   8.5,  81.,  8, 'stone', 6),
    ('OnSlab',  11.5,  80.5, 11, 'stone_slab[type=bottom]', 6),
    ('InAir',   14.5,  81.25, 14, 'stone', 29),
    ('OnEdge',  16.1,  81.,  15, 'stone', 6),
    ('OffEdge', 19.4,  81.,  18, 'stone', 29),
]


def run(args):
    out = stage(args, 'join-footing', ADMIN)
    with server(out, args, 'save', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        for name, x, y, support, material, _ in CASES:
            command(admin, f'/setblock {support} 80 8 {material}', 'Changed the block')
            command(admin, f'/setblock {int(x)} 81 6 stone', 'Changed the block')
            client = join(name)
            fp.wait_initial_sync(client)
            command(admin, '/gamemode survival ' + name, 'Survival')
            command(admin, f'/item replace entity {name} mainhand with diamond_pickaxe', 'Replaced mainhand')
            tp(admin, client, (x, y, 8.5), ADMIN)
    before = {row[0]: saved(out, row[0]) for row in CASES}
    with server(out, args, 'dig', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        for name, x, y, _, _, _ in CASES:
            player = join(name)
            fp.wait_initial_sync(player)
            pos = (int(x), 81, 6)
            for n in (0, 1):
                start = len(player.packets)
                player.player_action(n, *pos, 3, n + 1)
                check(player.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == n + 1,
                                         10, start), 'missing dig ack', name, n)
            command(admin, '/execute if block %d %d %d stone' % pos, 'Test passed')
    log = (out / 'dig.log').read_text(encoding='utf8', errors='replace')
    starts = re.findall(r'pos=\((\d+),81,6\).*?dig START; expected_ticks=(\d+)', log)
    check(len(starts) == len(CASES), 'missing or extra attempts', starts)
    for name, x, y, _, _, ticks in CASES:
        check((str(int(x)), str(ticks)) in starts, 'wrong mining speed', name, y, ticks, starts)
        inventory = saved(out, name)
        tool = [row for row in inventory if row['id'] == 'minecraft:diamond_pickaxe']
        check(inventory == before[name] and len(tool) == 1 and tool[0]['Slot'] == 0 and
              not tool[0].get('components', {}).get('minecraft:damage'), 'cancelled dig wear', name, inventory)
    print('PASS reconnect support and aborted mining', starts, flush=True)


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
