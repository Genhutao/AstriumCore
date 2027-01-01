"""Optional survival climb and melee destruction of the eastern End crystal."""
from __future__ import annotations

import math
import struct
import time

import functional_probe as fp
from mob_probe import parse_add_entity, parse_remove
from survival_route_probe import AIR, check, item, result
from survival_stronghold import drop_to, health


def jump_place(r, material):
    x, y, z = map(math.floor, r.pos)
    column = [r.block((x, h, z)) for h in range(y - 1, y + 4)]
    check(column[0] not in AIR and all(kind in AIR for kind in column[1:]),
          'obstructed climb', r.pos, column)
    key = material.upper()
    r.pocket.refresh()
    if r.pocket.slots[36 + r.hot][1] != item(key):
        r.select(key)
    before = r.pocket.total(key)
    mark = len(r.bot.packets)
    r.bot.send(0x1f, struct.pack('>ffB', 90., 90., 1))
    for offset in (.42, .753, 1.001, 1.166, 1.2, 1.2, 1.176, 1.024, 1.0):
        r.bot.send(0x1d, struct.pack('>dddB', x + .5, y + offset, z + .5, offset == 1.))
        if offset == 1.166:
            r.bot.use_item_on(x, y - 1, z, 1, r.next_seq())
        time.sleep(.05)
    r.update(mark, (x, y, z), (material,))
    r.wait_for(key, before - 1)
    check(not any(pid in (0x42, 0x46, 0x50) for pid, _, _ in r.bot.packets[mark:]),
          'failed to jump onto the placed block', r.pos)
    r.pos = x + .5, y + 1., z + .5


def eastern(r):
    check(r.dimension == 2 and r.pos == (68.5, 57., .5), 'not on the End island', r.pos)
    r.bot.send(0x1f, struct.pack('>ffB', 90., 65., 1))
    for x in range(67, 46, -1):
        y = int(r.pos[1])
        floor = y if r.block((x, y, 0)) == 'end_stone' else y - 1
        check(r.block((x, floor, 0)) == 'end_stone', 'unexpected spike approach', x, floor)
        r.step(x, floor + 1, 0)
    check(r.pos == (47.5, 63., .5) and r.block((42, 94, 0)) == 'bedrock' and
          r.block((46, 93, 0)) == 'obsidian', 'wrong spike geometry', r.pos)
    crystals = [row for pid, data, _ in r.bot.packets if pid == 1 and
                (row := parse_add_entity(data))['type'] == 45 and
                (row['x'], row['y'], row['z']) == (42.5, 95., .5)]
    check(len(crystals) == 1, 'missing eastern crystal', crystals)
    target = crystals[0]['id']
    result(f'reached the eastern obsidian pillar and saw crystal {target}')
    # Reserve enough space on both picks for the descent. Use only blocks
    # already acquired during the main-world descent to the stronghold.
    dirt = min(r.pocket.total('DIRT'), 31)
    r.select('DIRT' if dirt else 'COBBLESTONE')
    for i in range(31):
        jump_place(r, 'dirt' if i < dirt else 'cobblestone')
    r.step(46, 94, 0)
    r.place((45, 94, 0), 'cobblestone')
    result(f'climbed 31 cells and placed blast cover at {r.pos}')
    r.select()
    r.bot.send(0x2a, b'\x20')
    r.bot.send(0x1f, struct.pack('>ffB', 90., 0., 1))
    time.sleep(.32)
    mark = len(r.bot.packets)
    # Its two-block-wide hitbox begins at x=43.5, exactly three blocks
    # from the player's eye. A horizontal ray passes above the parapet.
    check(r.block((45, 95, 0)) in AIR and r.block((44, 95, 0)) in AIR,
          'obstructed crystal')
    r.bot.send(0x19, fp.vi(target) + fp.vi(1) + b'\0')
    check(r.bot.wait_packet(lambda p: p[0] == 0x4b and target in parse_remove(p[1]), 4, mark),
          'crystal was not removed')
    check(any(p == 0x24 for p, _, _ in r.bot.packets[mark:]) and r.block((42, 94, 0)) == 'bedrock',
          'missing blast or changed bedrock')
    time.sleep(.55)
    r.bot.send(0x2a, b'\0')
    check(health(r)[0] > 0 and not any(p == 0x42 for p, _, _ in r.bot.packets[mark:]),
          'fatal crystal explosion', health(r))
    result(f'destroyed the crystal behind cobblestone cover, health and food {health(r)}')
    top = next((y for y in range(93, 91, -1) if r.block((47, y, 0)) not in AIR), None)
    check(top, 'blast damaged the descent pillar', r.pos)
    r.step(47, top + 1, 0)
    for y in range(top, 62, -1):
        key = r.block((47, y, 0))
        check(key in ('dirt', 'cobblestone'), 'missing descent surface', y, key)
        if key == 'cobblestone':
            r.pocket.refresh()
            pick = r.pocket.slot('STONE_PICKAXE')
            held = r.pocket.slots[36 + r.hot]
            if r.pocket.slots[pick][2].get(3, 0) < 130:
                if held[1] != item('STONE_PICKAXE') or held[2].get(3, 0) >= 130:
                    r.select('STONE_PICKAXE')
                ticks = 15
            else:
                if held[1] != item('WOODEN_PICKAXE'):
                    r.select('WOODEN_PICKAXE')
                ticks = 30
            tool = r.pocket.slots[36 + r.hot]
            wear = tool[2].get(3, 0)
            check(wear < (130 if ticks == 15 else 58), 'no pick durability for descent', tool)
        else:
            if r.pocket.slots[36 + r.hot][0]:
                r.select()
            ticks = 15
        r.dig((47, y, 0), key, ticks)
        drop_to(r, y)
        if key == 'cobblestone':
            r.pocket.refresh()
            now = r.pocket.slots[36 + r.hot]
            check(now[:2] == tool[:2] and now[2].get(3, 0) == wear + 1,
                  'descent tool wear', y, tool, now)
    check(r.pos == (47.5, 63., .5), 'failed to descend', r.pos)
    r.stops.append(('crystal', (42, 94, 0)))
    result('dug down the temporary column and returned to the island surface')
