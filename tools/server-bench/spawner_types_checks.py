"""Check spawner policies, mob identities, cancelled candidates and the stored plain template."""
from __future__ import annotations

import json
from pathlib import Path
import time

from dragon_battle_probe import check
from functional_probe import wait_initial_sync
from paper_probe_host import arguments, command, compile_plugin, server, stage
from placed_spawner_checks import ADMIN, cage, visit, wire

POINT = (8, 210, 8)
HOSTILES = ('BOGGED', 'CAVE_SPIDER', 'CREEPER', 'ENDERMAN', 'HUSK', 'PARCHED', 'SKELETON',
            'SPIDER', 'STRAY', 'WITCH', 'WITHER_SKELETON', 'ZOMBIE', 'ZOMBIE_VILLAGER')
ANIMALS = ('CHICKEN', 'COW', 'PIG', 'SHEEP')


def surface(bot, block, *, ceiling=False):
    y, a, b = (215, -12, 28) if ceiling else (209, 1, 15)
    command(bot, f'/fill {a} {y} {a} {b} {y} {b} {block}', 'Successfully filled')


def arm(bot, kind, mode='sample'):
    start = len(bot.packets)
    state = cage(bot, POINT, mode+':'+kind, order='-', type=kind, active='true')
    check(state['marker'] in ('world','world_nether','world_the_end'), 'lost marker', state)
    wire(bot, start, POINT, {'id': 'minecraft:'+kind.lower()})


def blocked(bot, kind, *, paused=False):
    arm(bot, kind)
    time.sleep(.65)
    row = cage(bot, POINT, type=kind, order='-', valid='false', delay=int(paused))
    print('PASS blocked', kind, row['delay'], flush=True)


def wait_candidate(bot, kind, *, keep=False):
    deadline = time.monotonic()+8
    while True:
        time.sleep(.15)
        row = cage(bot, POINT, type=kind)
        if row['order'] != '-':
            break
        check(time.monotonic() < deadline, 'no event', kind, row)
    check(row['order']=='SC' and row['valid']==str(keep).lower(), 'candidate lifecycle', kind, row)
    check(500 < int(row['delay']) < 800, 'reset', kind, row)
    print('PASS spawn' if keep else 'PASS veto', kind, flush=True)
    return row


def main(args):
    out = stage(args, 'cage-types', ADMIN)
    compile_plugin(out, Path(__file__).with_name('placed-spawner-plugin'), 'PlacedSpawnerProbe')
    results = {}
    with server(out, args, 'types', ADMIN) as (admin, _):
        wait_initial_sync(admin)
        command(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        command(admin, '/gamemode creative', 'Creative')
        command(admin, '/difficulty normal', 'difficulty')
        command(admin, '/time set noon', 'Set the time')
        visit(admin, 'overworld', POINT, restart=True)
        surface(admin, 'stone')
        cage(admin, POINT, 'setup', type='null', marker='world')
        blocked(admin, 'PIG')
        blocked(admin, 'ZOMBIE')
        command(admin, '/gamerule spawn_monsters false', 'is now set to: false')
        blocked(admin, 'BLAZE', paused=True)
        command(admin, '/gamerule spawn_monsters true', 'is now set to: true')
        results['enabled'] = wait_candidate(admin, 'BLAZE')
        for kind in ('BLAZE', 'SILVERFISH', 'ZOMBIFIED_PIGLIN'):
            arm(admin, kind)
            results[kind] = wait_candidate(admin, kind)
        surface(admin, 'grass_block')
        for kind in ANIMALS:
            arm(admin, kind)
            results[kind] = wait_candidate(admin, kind)
        command(admin, '/difficulty peaceful', 'difficulty')
        blocked(admin, 'SKELETON', paused=True)
        arm(admin, 'COW', 'spawn')
        results['peaceful'] = wait_candidate(admin, 'COW', keep=True)
        command(admin, '/difficulty normal', 'difficulty')
        surface(admin, 'stone', ceiling=True)
        blocked(admin, 'CHICKEN')
        surface(admin, 'glowstone')
        blocked(admin, 'CAVE_SPIDER')
        # A ready, blocked cage should retry when the light is removed, without a new edit.
        surface(admin, 'stone')
        results['relit'] = wait_candidate(admin, 'CAVE_SPIDER')
        for kind in HOSTILES:
            arm(admin, kind)
            results[kind] = wait_candidate(admin, kind)
        arm(admin, 'SKELETON', 'spawn')
        results['dark'] = wait_candidate(admin, 'SKELETON', keep=True)
        arm(admin, 'ZOMBIE', 'type')
        for dimension, marker in (('the_nether','world_nether'), ('the_end','world_the_end')):
            visit(admin, dimension, POINT)
            surface(admin, 'glowstone')
            cage(admin, POINT, 'setup', type='null', marker=marker)
            blocked(admin, 'ZOMBIE')
            surface(admin, 'stone')
            results[dimension] = wait_candidate(admin, 'ZOMBIE')
            cage(admin, POINT, 'empty', type='null', marker=marker)
        visit(admin, 'overworld', POINT)
        cage(admin, POINT, type='ZOMBIE', marker='world')
        command(admin, '/save-all flush', 'Saved')
    with server(out, args, 'restored', ADMIN) as (admin, _):
        wait_initial_sync(admin)
        visit(admin, 'overworld', POINT, restart=True)
        saved = cage(admin, POINT, type='ZOMBIE', marker='world', active='true')
        check(9000 < int(saved['delay']) <= 10000, 'restored timer', saved)
        results['restored'] = saved
        cage(admin, POINT, 'empty', type='null', marker='world')
    path = out/'result.json'
    path.write_text(json.dumps(results, indent=2)+'\n', encoding='utf8')
    print('PASS', path, flush=True)


if __name__ == '__main__':
    main(arguments(__doc__).parse_args())
