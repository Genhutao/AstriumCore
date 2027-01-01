"""Optional on-foot dragon egg recovery after the first legitimate kill."""
from __future__ import annotations

import math
import struct
import time

from command_probe import decode_block_updates
from survival_hunt import path_to
from survival_route_probe import AIR, check, result
from survival_spike import jump_place
from survival_stronghold import drop_to

PEDESTAL = (0, 68, 0)
RIM = (1, 65, -3)
SIDES = ((-1, 0, 4), (1, 0, 5), (0, -1, 2), (0, 1, 3))


def walk(r, steps):
    # Watch the floor and keep off the open portal until the return leg.
    r.bot.send(0x1f, struct.pack('>ffB', 0., 66., 1))
    for step in steps:
        check(r.block(step) != 'end_portal', 'unsafe route through the exit', step)
        r.step(*step)


def take_torch(r):
    """A three-block platform keeps the loose wall torch out of the portal."""
    r.step(*RIM)
    stone = r.pocket.total('COBBLESTONE')
    torch = r.pocket.total('TORCH')
    check(stone >= 3 and r.block((0, 66, -1)) == 'wall_torch', 'no north wall torch or bridge')
    r.place((0, 65, -3), 'cobblestone')
    for z in (-3, -2):
        r.step(0, 66, z)
        r.extend_edge(0, 1, 'cobblestone')
    r.wait_for('COBBLESTONE', stone - 3)
    r.select()
    r.dig((0, 66, -1), 'wall_torch', 0, 2)
    r.step(0, 66, -1)
    r.wait_for('TORCH', torch + 1)
    r.step(0, 66, -2)
    result('spent three cobblestone and recovered a wall torch above the open portal')


def relocate(r, origin):
    """Read the chosen destination and any subsequent gravity move off the wire."""
    x, y, z = origin
    dx, dz = r.pos[0] - (x + .5), r.pos[2] - (z + .5)
    face = (4 if dx < 0 else 5) if abs(dx) > abs(dz) else (2 if dz < 0 else 3)
    r.select()
    cursor = r.interact(origin, face)
    r.update(cursor, origin, AIR)
    until = time.monotonic() + 6.
    chosen = current = None
    while time.monotonic() < until:
        end = len(r.bot.packets)
        for packet in r.bot.packets[cursor:end]:
            check(packet[0] not in (0x42, 0x46, 0x50), 'interrupted egg move', origin)
            if packet[0] not in (0x08, 0x52):
                continue
            for pos, state in decode_block_updates([packet], 0).items():
                if r.registry.block_name(state) != 'dragon_egg' or pos == origin:
                    continue
                if chosen is None:
                    check(all(abs(a-b) <= n for a, b, n in zip(pos, origin, (15, 7, 15))),
                          'egg moved beyond teleport range', origin, pos)
                    chosen = pos
                else:
                    check((pos[0], pos[2]) == (chosen[0], chosen[2]) and pos[1] <= chosen[1],
                          'unexpected egg fall', chosen, pos)
                current = pos
        cursor = end
        if current and r.block(current) == 'dragon_egg':
            below = current[0], current[1] - 1, current[2]
            if r.block(below) not in AIR:
                result(f'followed egg from {origin} through {chosen} to {current}')
                return current
        time.sleep(.04)
    raise AssertionError(('no supported egg after teleport', origin, chosen, current))


def excavation(r, egg):
    """Find a walkable side shaft away from the bedrock and portal."""
    x, y, z = egg

    def solid(a, c):
        return all(r.block((a, h, c)) == 'end_stone' for h in range(y - 3, y))

    if not solid(x, z):
        return None
    options = []
    for dx, dz, face in SIDES:
        a, c = x + dx, z + dz
        if not solid(a, c) or any(r.block((a, h, c)) not in AIR for h in range(y, y + 3)):
            continue
        steps = path_to(r, (a + .5, y, c + .5), .01)
        if steps is not None:
            options.append((len(steps), steps, face))
    return min(options) if options else None


def dislodge(r, egg, face):
    """Work beside the egg. Never mine the support until a torch is underneath."""
    a, y, c = map(math.floor, r.pos)
    x, height, z = egg
    check(y == height and (a-x, c-z, face) in SIDES and r.block(egg) == 'dragon_egg',
          'wrong side of the egg', r.pos, egg, face)
    raw = r.pocket.total('END_STONE')
    torches = r.pocket.total('TORCH')
    r.select('STONE_PICKAXE')
    wear = r.pocket.slots[36 + r.hot][2].get(3, 0)
    check(wear + 4 < 131, 'no usable stone pick', wear)
    for h in (y - 1, y - 2):
        r.dig((a, h, c), 'end_stone', 23)
        drop_to(r, h)
    r.wait_for('END_STONE', raw + 2)
    light = (x, y - 2, z)
    r.dig(light, 'end_stone', 23, face)
    r.wait_for('END_STONE', raw + 3)
    r.place(light, 'torch')
    r.select('STONE_PICKAXE', wear=wear + 3)
    mark = len(r.bot.packets)
    r.dig((x, y - 1, z), 'end_stone', 23, face)
    r.update(mark, egg, AIR)
    r.wait_for('DRAGON_EGG', 1)
    r.wait_for('END_STONE', raw + 4)
    check(r.block(light) == 'torch' and r.pocket.slots[36 + r.hot][2].get(3) == wear + 4,
          'torch lost or wrong pick damage')
    r.select()
    r.dig(light, 'torch', 0, face)
    r.wait_for('TORCH', torches)
    for _ in range(2):
        jump_place(r, 'end_stone')
    r.wait_for('END_STONE', raw + 2)
    result('dropped the unsupported egg onto the torch, picked it up and climbed out')


def collect_egg(r):
    check(r.dimension == 2 and r.pos == (.5, 65., -2.5) and r.pocket.total('DRAGON_EGG') == 0,
          'unexpected start for egg collection', r.pos)
    take_torch(r)
    egg = PEDESTAL
    for _ in range(8):
        egg = relocate(r, egg)
        plan = excavation(r, egg)
        if plan is not None:
            _, steps, face = plan
            walk(r, steps)
            dislodge(r, egg, face)
            break
        # A teleport can land back on the bedrock lip. Re-approach and use
        # a separate, ordinary interaction to move it again.
        x, y, z = egg
        steps = path_to(r, (x + .5, y, z + .5), 3.0)
        check(steps is not None, 'cannot reach egg on the rim', egg)
        walk(r, steps)
    else:
        raise AssertionError(('no safe excavation site after eight interactions', egg))
    steps = path_to(r, (1.5, 65., -2.5), .01)
    check(steps is not None, 'no safe return path to the rim')
    walk(r, steps)
    check(r.block(PEDESTAL) in AIR and r.block(egg) in AIR and r.pocket.total('DRAGON_EGG') == 1,
          'egg duplicated or lost', egg)
    r.stops.append(('egg', r.pos))
