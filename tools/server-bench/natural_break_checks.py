"""Exercise Paper Block and BlockState drop APIs on an isolated live server."""
from __future__ import annotations

import json
from pathlib import Path
import re
import time
import struct
import zlib
from collections import Counter

import functional_probe as fp
from command_probe import decode_block_updates, wait_until
from end_crystal_probe import level_events
from harvest_probe import _collect_drops
from player_death_probe import orb_values, saved_drops, saved_orbs
from bottle_checks import occupied
from managed_dimension_probe import travel
from nether_portal_checks import check, tp
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN = 'NaturalWitness'
POINT = (15, -59, 5)
XYZ = ' '.join(map(str, POINT))


def item_drops(bot, start):
    spawned, meta = _collect_drops(bot, start, POINT[0], POINT[2])
    identifiers = {row['id'] for row in spawned}
    actual = Counter()
    for stack in meta:
        if stack['id'] in identifiers:
            actual[stack['item_id']] += stack['count']
    return actual


def run(args):
    out = stage(args, 'natural-break', ADMIN)
    compile_plugin(out, Path(__file__).with_name('natural-break-plugin'), 'NaturalBreakProbe')
    report = {}
    with server(out, args, 'break', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        command(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        tp(admin, admin, (15.5, -59., 15.5), ADMIN)
        command(admin, f'/setblock {XYZ} stone', 'Changed the block')
        raw = command(admin, '/breakprobe inspect', 'NB inspect ok').decode('utf8', 'replace')
        count = int(re.search(r'checks=(\d+) state=DIAMOND_ORE', raw)[1])
        check(count > 160, 'inspect assertions', count)
        command(admin, f'/execute if block {XYZ} diamond_ore', 'Test passed')
        report['inspect'] = count
        print('PASS', count, 'tool, entity, state and neighbor assertions', flush=True)
        witness = join('NaturalView')
        fp.wait_initial_sync(witness)
        tp(admin, witness, (15.5, -59., 17.5), ADMIN)
        qty = 0

        def trial(name, block, variant='tool', item='diamond', ok=True, after='air',
                  drops=None, effect=0, xp=None, *, chest=False):
            nonlocal qty
            if block is not None:
                command(admin, f'/setblock {XYZ} {block}', 'Changed the block')
            if chest:
                command(admin, '/breakprobe fill', 'NB fill ok')
            clients = (admin, witness)
            marks = [len(bot.packets) for bot in clients]
            raw = command(admin, f'/breakprobe act {variant} {item} {str(ok).lower()}', 'NB act ok')
            check((' state=' + after.split('[')[0].upper()).encode() in raw, 'new state', name, raw)
            command(admin, f'/execute if block {XYZ} {after}', 'Test passed')
            expected = Counter({fp.item_id(k.upper()): v for k, v in (drops or {}).items()})
            if expected or xp:
                check(wait_until(lambda: all(item_drops(bot, start) == expected and
                            (not xp or orb_values(bot, start)) for bot, start in zip(clients, marks)), 5),
                      name, 'published loot', expected, [item_drops(b, i) for b, i in zip(clients, marks)])
            time.sleep(.18)
            awards = []
            for bot, start in zip(clients, marks):
                state = decode_block_updates(bot.packets, start).get(POINT)
                if name == 'empty':
                    check(state is None, 'empty edit', state)
                else:
                    check(state is not None and (state == 0) == (after == 'air'), 'block sync', name, state)
                check(item_drops(bot, start) == expected, name, 'later drops', item_drops(bot, start))
                events = [(code, data) for code in (1009, 2001) for pos, data, wide in
                          level_events(bot, start, code) if tuple(pos) == POINT and not wide]
                check((not events if not effect else len(events) == 1 and events[0][0] == effect and
                       (events[0][1] > 0) == (effect == 2001)), name, 'event', events)
                total = sum(v for _, v in orb_values(bot, start))
                check((not total if not xp else xp[0] <= total <= xp[1]), name, 'XP', total)
                awards.append(total)
            check(awards[0] == awards[1], 'observer disagreement', awards)
            qty += awards[0]
            report[name] = dict(effect=effect, drops=drops, result=ok, state=after, xp=awards[0])
            print('PASS', name, report[name], flush=True)

        trial('default', None, 'default', drops={'diamond': 1})
        trial('empty', None, 'force', ok=False)
        trial('wrong', 'diamond_ore', 'toolXP', 'wood', False)
        trial('forced', 'diamond_ore', 'force', 'axe', False, effect=2001)
        trial('silk', 'diamond_ore', 'toolXP', 'silk', drops={'diamond_ore': 1}, effect=2001)
        trial('silent-xp', 'emerald_ore', 'defaultXP', drops={'emerald': 1}, xp=(3, 7))
        trial('shards', 'lapis_ore', 'toolXP', 'silk', drops={'lapis_ore': 1}, effect=2001)
        trial('xp', 'nether_quartz_ore', 'toolXP', 'iron', drops={'quartz': 1}, effect=2001, xp=(2, 5))
        trial('glass', 'glass', 'defaultEffect', effect=2001)
        trial('shears', 'oak_leaves', 'toolEffect', 'shears', drops={'oak_leaves': 1}, effect=2001)
        trial('waterlogged', 'oak_slab[type=bottom,waterlogged=true]', after='water', drops={'oak_slab': 1})
        trial('ice', 'ice', after='water')
        trial('silk-ice', 'ice', item='silk', drops={'ice': 1})
        trial('egg', 'turtle_egg[eggs=3,hatch=1]', item='silk', after='turtle_egg[eggs=2,hatch=1]',
              drops={'turtle_egg': 1})
        trial('fire', 'fire', 'defaultEffect', effect=1009)
        command(admin, '/setblock 15 -58 5 oak_door[half=upper]', 'Changed the block')
        trial('door', 'oak_door[half=lower]', drops={'oak_door': 1})
        command(admin, '/execute if block 15 -58 5 air', 'Test passed')
        command(admin, '/setblock 16 -59 5 red_bed[part=head,facing=east]', 'Changed the block')
        trial('bed', 'red_bed[part=foot,facing=east]', drops={'red_bed': 1})
        command(admin, '/execute if block 16 -59 5 air', 'Test passed')
        command(admin, '/setblock 16 -59 5 red_bed[part=head,facing=north]', 'Changed the block')
        trial('unrelated-bed', 'red_bed[part=foot,facing=east]')
        command(admin, '/execute if block 16 -59 5 red_bed[part=head,facing=north]', 'Test passed')
        command(admin, '/setblock 15 -58 5 tall_seagrass[half=upper]', 'Changed the block')
        trial('seagrass', 'tall_seagrass[half=lower]', item='shears', after='water', drops={'seagrass': 2})
        command(admin, '/execute if block 15 -58 5 water', 'Test passed')
        command(admin, '/gamerule doTileDrops false', 'is now set to: false')
        trial('rule', 'diamond_ore', 'toolXP', 'iron', effect=2001)
        command(admin, '/gamerule doTileDrops true', 'is now set to: true')
        trial('container', 'chest', 'toolEffect', 'axe', drops={'chest': 1, 'apple': 7, 'iron_sword': 1},
              effect=2001, chest=True)
        command(admin, '/breakprobe blade', 'NB blade ok')
    items = saved_drops((out / 'world/item-drops.dat').read_bytes())
    swords = [r for r in items if r[1] == fp.item_id('IRON_SWORD')]
    check(len(swords) == 1 and len(swords[0][3]) > 3, 'saved enchanted blade', swords)
    rows = saved_orbs((out / 'world/experience-orbs.dat').read_bytes())
    check(sum(r[1] * r[2] for r in rows) == qty and all(r[4] == bytes(16) and r[5] == bytes(16)
          and r[-1] == 7 for r in rows), 'unowned block orbs', rows)
    with server(out, args, 'break-restart', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        command(admin, f'/execute if block {XYZ} air', 'Test passed')
        check(wait_until(lambda: sum(v for _, v in orb_values(admin, 0)) == qty, 5), 'restart XP', qty)
        command(admin, '/breakprobe blade', 'NB blade ok')
        report['restart'] = qty
        print('PASS restart', qty, 'XP', flush=True)
    for dim in (1, 2):
        with server(out, args, f'break-{dim}', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
            fp.wait_initial_sync(admin)
            witness = join('OverworldWatch')
            fp.wait_initial_sync(witness)
            tp(admin, witness, (15.5, -59., 17.5), ADMIN)
            travel(admin, dim)
            command(admin, '/setblock 15 220 5 stone', 'Changed the block')
            command(admin, '/setblock 15 221 5 chest', 'Changed the block')
            command(admin, '/breakprobe fill', 'NB fill ok')
            start, remote = len(admin.packets), len(witness.packets)
            command(admin, '/breakprobe act toolEffect axe true', 'NB act ok')
            expected = Counter({fp.item_id(k): v for k, v in [('APPLE', 7), ('IRON_SWORD', 1), ('CHEST', 1)]})
            check(wait_until(lambda: item_drops(admin, start) == expected, 5), 'other dimension', dim,
                  item_drops(admin, start))
            check(not level_events(witness, remote, 2001) and not item_drops(witness, remote) and
                  (15, 221, 5) not in decode_block_updates(witness.packets, remote), 'dimension leak', dim)
            check(len(level_events(admin, start, 2001)) == 1, 'local effect', dim)
            command(admin, '/breakprobe blade', 'NB blade ok')
            command(admin, '/setblock 15 221 5 ice', 'Changed the block')
            command(admin, '/execute if block 15 221 5 ice', 'Test passed')
            command(admin, '/breakprobe act tool diamond true', 'NB act ok')
            ice = 'air' if dim == 1 else 'water'
            command(admin, f'/execute if block 15 221 5 {ice}', 'Test passed')
            report[f'dimension-{dim}'] = ice
        saved = saved_drops((out / 'world/item-drops.dat').read_bytes())
        check(any(row[0] == dim and row[1] == fp.item_id('IRON_SWORD') and row[3] for row in saved),
              'missing saved dim', dim)
        print('PASS dimension', dim, 'packet isolation, container and ice', flush=True)

    # Independent fixture with one free item row and no free XP rows. A
    # failed reservation must leave no entities, visual effects or edits.
    tight = stage(args, 'break-capacity', ADMIN)
    compile_plugin(tight, Path(__file__).with_name('natural-break-plugin'), 'NaturalBreakProbe')
    occupied(tight / 'world/experience-orbs.dat', 4096)
    items = tight / 'world/item-drops.dat'
    data = b''.join(struct.pack('>8I8d', 0, fp.item_id('STONE'), 64, 0, 0, 1, 0, 0,
                                10000.5 + i * 2, -59, .5, 5., 0., 0., 0., 0.) for i in range(4095))
    items.write_bytes(b'ASTDROP' + struct.pack('>III', 774, 4095, zlib.crc32(data)) + data)
    with server(tight, args, 'capacity', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        command(admin, f'/setblock {XYZ} diamond_ore', 'Changed the block')
        start = len(admin.packets)
        command(admin, '/breakprobe act toolXP diamond false', 'NB act ok')
        command(admin, f'/execute if block {XYZ} diamond_ore', 'Test passed')
        command(admin, f'/setblock {XYZ} chest', 'Changed the block')
        command(admin, '/breakprobe fill', 'NB fill ok')
        command(admin, '/breakprobe act toolEffect axe false', 'NB act ok')
        command(admin, '/breakprobe intact', 'NB intact ok')
        command(admin, f'/execute if block {XYZ} chest', 'Test passed')
        time.sleep(.25)
        check(not item_drops(admin, start) and not orb_values(admin, start) and not level_events(admin, start, 2001),
              'failed break leaked rewards')
        # A subsequent one-stack break still fits. Both failed transactions
        # released the last row before returning control to the plugin.
        command(admin, '/setblock 16 -59 5 stone', 'Changed the block')
        last = len(admin.packets)
        command(admin, '/breakprobe act tool diamond true next', 'NB act ok')
        check(wait_until(lambda: item_drops(admin, last) == Counter({fp.item_id('COBBLESTONE'): 1}), 5),
              'last available item row', item_drops(admin, last))
    remaining = saved_drops(items.read_bytes())
    check(len(remaining) == 4096 and sum(r[1] == fp.item_id('COBBLESTONE') for r in remaining) == 1,
          'item reservation leak')
    with server(tight, args, 'capacity-restart', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        command(admin, '/breakprobe intact', 'NB intact ok')
    report['capacity'] = {'items': 4095, 'xp': 4096, 'last_slot_reused': True}
    print('PASS full XP and nearly full item pools preserve blocks and contents', flush=True)
    path = out / 'result.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print('PASS', len(report), 'natural break cases', path, flush=True)


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
