#!/usr/bin/env python3
"""Protocol 774 solo survival route from an empty player and a freshly generated world.

No fixture chunks, plugins, creative slots or commands for the survivor. The
shutdown account is only connected after the survivor's connection has closed.
All resource and inventory assertions are made from server packets.
"""
from __future__ import annotations

from collections import Counter
from contextlib import contextmanager
from functools import lru_cache
import json
import math
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import time
import uuid

import functional_probe as fp
import worldgen_probe as terrain
from command_probe import decode_block_updates
from enchanting_probe import click_raw
from grindstone_probe import content, EMPTY
from host_readiness import wait_for_host
from paper_probe_host import arguments, ROOT
from persistent_api_probe import profile

PLAYER, SHUTDOWN = 'TrailWalker', 'RouteShutdown'
SEED = 2357701890557313181
SPAWN = (38, 67, -14)
TABLE = (39, 67, -15)
OVEN = (38, 67, -14)
AIR = ('air', 'cave_air', 'void_air')
item = lru_cache(maxsize=None)(fp.item_id)


def check(value, *detail):
    if not value:
        raise AssertionError(detail)
    return value


def result(message):
    print('PASS', message, flush=True)


class Survivor(fp.Bot):
    def __init__(self, port):
        super().__init__(port, 1, PLAYER, [])
        self.sent = Counter()

    def send(self, pid, body=b''):
        if self.state == 'play':
            check(pid in {0, 0x0a, 0x11, 0x12, 0x1b, 0x1d, 0x1e, 0x1f, 0x28, 0x34,
                          0x3f}, 'unexpected outbound PLAY packet', hex(pid))
            self.sent[pid] += 1
        super().send(pid, body)


def login(bot):
    bot.start()
    check(bot.ready.wait(30), 'login', bot.error, bot.kicked)
    fp.wait_initial_sync(bot, 30)
    return bot


@contextmanager
def world(args, out):
    # Only the initial generator, seed and spawn are configured before the host starts.
    source = args.world_dir.resolve()
    fresh = out / 'world'
    (fresh / 'region').mkdir(parents=True)
    shutil.copyfile(source / 'level.dat', fresh / 'level.dat')
    terrain.patch_leveldat(fresh, noise=True, spawn=SPAWN)
    check(terrain.leveldat_seed(fresh) == SEED, 'fixture seed changed', terrain.leveldat_seed(fresh))
    check(not any((fresh / 'region').iterdir()) and not (fresh / 'playerdata').exists(),
          'survival route requires a blank world')
    (out / 'tools/codegen').mkdir(parents=True)
    shutil.copyfile(ROOT / 'tools/codegen/deps-cp.txt', out / 'tools/codegen/deps-cp.txt')
    (out / 'plugins').mkdir()
    ops = [{'name': SHUTDOWN, 'uuid': str(uuid.UUID(bytes=fp.offline_uuid(SHUTDOWN))),
            'level': 4, 'bypassesPlayerLimit': False}]
    (out / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
    config = out / 'server.properties'
    config.write_text('gamemode=survival\ndifficulty=normal\nonline-mode=false\n'
                      'spawn-protection=0\n', encoding='utf8')
    port = fp.free_port()
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env.update(ASTRIUM_LITE='0', MCCHAJIAN_INVENTORY_DEFAULT='empty',
               MCCHAJIAN_OPS_JSON=str(out / 'ops.json'))
    cp = os.pathsep.join(map(str, (args.classes.resolve(), args.demo.resolve())))
    cmd = [str(args.host.resolve()), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(fresh / 'region'), '--store-area', '4',
           '--hold-seconds', '600', '--classes', cp, '--world-time', '6000',
           '--plugins', str(out / 'plugins'), '--server-properties', str(config)]
    log = out / 'host.log'
    with log.open('wb') as stream:
        proc = subprocess.Popen(cmd, cwd=out, env=env, stdout=stream, stderr=subprocess.STDOUT)
        bot = Survivor(port)
        try:
            wait_for_host(proc, log, args.startup_timeout)
            yield login(bot)
            bot.close()
            check(not bot.is_alive(), 'survivor is still online')
            shutdown = fp.Bot(port, 2, SHUTDOWN, [])
            try:
                login(shutdown).command('/stop')
                check(proc.wait(timeout=45) == 0, 'host shutdown')
            finally:
                shutdown.close()
        finally:
            if bot.is_alive():
                bot.close()
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=20)


class Menu:
    def __init__(self, bot, start=0, kind=None):
        self.bot = bot
        self.window = 0
        if kind is not None:
            reply = bot.wait_packet(lambda p: p[0] == 0x39, 10, start)
            body = check(reply, 'open menu', kind, bot.error)[1]
            self.window, off = fp.read_vi(body)
            check(self.window and fp.read_vi(body, off)[0] == kind, 'wrong menu', body)
        self.kind = kind
        self.storage = {None: 9, 12: 10, 14: 3}[kind]
        self.hotbar = self.storage + 27
        self.offset = start
        self.sync(start)

    def sync(self, start):
        frame = self.bot.wait_packet(lambda p: p[0] == 0x12 and
                                     fp.read_vi(p[1])[0] == self.window, 8, start)
        _, self.state, self.slots, self.cursor = content(check(
            frame, 'menu sync', self.window, self.bot.error, self.bot.trace[-6:])[1])
        check(len(self.slots) == self.hotbar + (9 if self.window else 10),
              'unexpected menu size', self.kind, len(self.slots))

    def click(self, slot, button=0, mode=0):
        start = len(self.bot.packets)
        click_raw(self.bot, self.window, self.state, slot, button, mode)
        self.sync(start)

    def refresh(self):
        """Apply real server deltas and full menus to the same 36 storage slots."""
        check(self.window == 0, 'refresh expects the player inventory')
        end = len(self.bot.packets)
        for pid, body, _ in self.bot.packets[self.offset:end]:
            if pid == 0x12:
                window, state, slots, cursor = content(body)
                if window == 0:
                    check(len(slots) == 46, 'inventory layout', len(slots))
                    self.state, self.slots, self.cursor = state, slots, cursor
                else:
                    check(len(slots) in (39, 46), 'unexpected open menu', window, len(slots))
                    self.slots[9:45] = slots[-36:]
            elif pid in (0x14, 0x6a):
                idx, off = fp.read_vi(body)
                if pid == 0x14:
                    if idx:
                        continue
                    self.state, off = fp.read_vi(body, off)
                    idx = struct.unpack_from('>h', body, off)[0]
                    off += 2
                elif idx < 9:
                    idx += 36
                elif idx >= 36:
                    idx = 45 if idx == 40 else 44 - idx
                check(0 <= idx < 46, 'inventory slot', pid, idx)
                self.slots[idx] = content(b'\0\0\1' + body[off:] + b'\0')[2][0]
        self.offset = end

    def close(self):
        check(self.cursor == EMPTY, 'cannot leave items on cursor')
        self.bot.container_close(self.window)

    def total(self, key):
        return sum(n for n, k, _ in self.slots[self.storage:self.hotbar + 9] if k == item(key))

    def slot(self, key):
        idx = next((i for i in range(self.storage, self.hotbar + 9) if self.slots[i][1] == item(key)), None)
        check(idx is not None, 'missing stack', key, self.slots)
        return idx

    def distribute(self, key, slots):
        src = self.slot(key)
        self.click(src)
        check(self.cursor[1] == item(key) and self.cursor[0] >= len(slots),
              'pick up stack', key, self.cursor, self.slots)
        for dest in slots:
            self.click(dest, 1)
            check(self.slots[dest][:2] == (1, item(key)), 'place one', key, dest, self.slots)
        if self.cursor != EMPTY:
            self.click(src)
        check(self.cursor == EMPTY, 'return leftovers', key)

    def craft(self, key, count, **recipe):
        check(self.kind in (None, 12) and self.slots[:5] == [EMPTY] * 5, 'unexpected craft grid')
        before = self.total(key)
        for ingredient, slots in recipe.items():
            self.distribute(ingredient, slots)
        check(self.slots[0][:2] == (count, item(key)), 'result mismatch', key, self.slots)
        self.click(0, 0, 1)
        check(self.total(key) == before + count and self.cursor == EMPTY and
              self.slots[:5 if self.kind is None else 10] == [EMPTY] * (5 if self.kind is None else 10),
              'craft not committed', key, self.slots)


class Route:
    def __init__(self, bot, registry):
        self.bot = bot
        self.registry = registry
        self.pos = bot.pos
        self.seq = 0
        self.hot = 0
        self.dimension = 0
        self.stops = []
        self.breaks = Counter()
        self.chunks, self.changes = {}, {}
        self.offset = 0
        self.pocket = Menu(bot)
        check(bot.wait_packet(lambda p: p[:2] == (0x22, struct.pack('>iB', bot.entity_id, 24)), 15),
              'server did not confirm permission level zero')
        check(fp.join_game_mode(bot) == 0 and self.pos == (38.5, 67., -13.5),
              'unexpected player mode or spawn', fp.join_game_mode(bot), self.pos)
        check(self.pocket.slots == [EMPTY] * 46 and self.pocket.cursor == EMPTY, 'initial inventory',
              [(i, slot) for i, slot in enumerate(self.pocket.slots) if slot != EMPTY])
        result(f'{PLAYER} spawned non-OP in survival with 46 empty slots at {self.pos}, seed {SEED}')

    def block(self, xyz):
        x, y, z = xyz
        column = x >> 4, z >> 4
        end = len(self.bot.packets)
        for pid, body, _ in self.bot.packets[self.offset:end]:
            if pid == 0x2c:
                location = struct.unpack_from('>ii', body)
                self.chunks[location] = body
                for cell in tuple(self.changes):
                    if (cell[0] >> 4, cell[2] >> 4) == location:
                        del self.changes[cell]
            elif pid in (0x08, 0x52):
                self.changes.update(decode_block_updates([(pid, body, 0)], 0))
        self.offset = end
        state = self.changes.get(xyz)
        if state is None:
            if column not in self.chunks:
                frame = self.bot.wait_packet(lambda p: p[0] == 0x2c and
                    struct.unpack_from('>ii', p[1]) == column, 15, end)
                self.chunks[column] = check(frame, 'missing chunk', column)[1]
            if isinstance(self.chunks[column], bytes):
                self.chunks[column] = terrain.parse_chunk_payload(
                    self.chunks[column], section_count=16 if self.dimension else 24)
            section = (y + (0 if self.dimension else 64)) >> 4
            state = terrain.section_state(self.chunks[column], section, y & 15, z & 15, x & 15)
        return self.registry.block_name(state)

    def next_seq(self):
        self.seq += 1
        return self.seq

    def aim(self, xyz, face):
        dx, dy, dz = [(0, -1, 0), (0, 1, 0), (0, 0, -1), (0, 0, 1), (-1, 0, 0), (1, 0, 0)][face]
        x, y, z = (target + .5 + delta * .5 - origin
                   for target, delta, origin in zip(xyz, (dx, dy, dz), self.pos))
        y -= 1.62
        check(math.hypot(x, y, z) < 4.5, 'out of reach', xyz, self.pos)
        self.bot.send(0x1f, struct.pack('>ffB', math.degrees(math.atan2(-x, z)),
                                       math.degrees(math.atan2(-y, math.hypot(x, z))), 1))

    def update(self, start, pos, allowed):
        def matches(p):
            state = decode_block_updates([p], 0).get(pos)
            return state is not None and self.registry.block_name(state) in allowed
        frame = self.bot.wait_packet(matches, 8, start)
        check(frame, 'missing block update', pos, allowed, self.block(pos),
              Counter(hex(pid) for pid, _, _ in self.bot.packets[start:]),
              decode_block_updates(self.bot.packets, start).get(pos))
        check(self.block(pos) in allowed, 'rollback', pos, self.block(pos))

    def dig(self, pos, kind, ticks, face=1):
        check(self.block(pos) == kind, 'terrain mismatch', pos, kind, self.block(pos))
        self.aim(pos, face)
        start = len(self.bot.packets)
        self.bot.player_action(0, *pos, face, self.next_seq())
        time.sleep((ticks + 2) / 20)
        self.bot.player_action(2, *pos, face, self.next_seq())
        self.update(start, pos, AIR)
        self.breaks[kind] += 1

    def wait_for(self, key, count, timeout=6):
        until = time.monotonic() + timeout
        while time.monotonic() < until:
            self.pocket.refresh()
            if self.pocket.total(key) == count:
                return
            time.sleep(.04)
        raise AssertionError(('inventory count', key, count, self.pocket.slots, self.pos))

    def select(self, key=None):
        self.pocket.refresh()
        if key is None:
            target = next(i for i in range(36, 45) if self.pocket.slots[i] == EMPTY)
        else:
            target = self.pocket.slot(key)
            if target < 36:
                self.pocket.click(target, 8, 2)
                target = 44
                check(self.pocket.slots[target][1] == item(key), 'hotbar swap', key)
        self.hot = target - 36
        self.bot.send(0x34, struct.pack('>h', self.hot))
        time.sleep(.075)

    def interact(self, pos, face=1):
        self.aim(pos, face)
        start = len(self.bot.packets)
        self.bot.use_item_on(*pos, face, self.next_seq())
        return start

    def place(self, pos, kind):
        check(self.block(pos) in AIR and self.block((pos[0], pos[1] - 1, pos[2])) not in AIR,
              'not a free, supported placement', pos)
        self.select(kind.upper())
        before = self.pocket.total(kind.upper())
        x, y, z = pos
        self.update(self.interact((x, y - 1, z)), pos, (kind,))
        self.wait_for(kind.upper(), before - 1)

    def open(self, pos):
        self.select()
        return Menu(self.bot, self.interact(pos), 12 if pos == TABLE else 14)

    def step(self, x, y, z):
        a, b, c = self.pos
        dx, dy, dz = x + .5 - a, y - b, z + .5 - c
        check(abs(dx) + abs(dz) == 1 and dy in (-1, 0, 1), 'unreachable step', self.pos, x, y, z)
        for height in (y, y + 1):
            cell = (x, height, z)
            check(self.block(cell) in AIR + ('short_grass', 'nether_portal', 'water'),
                  'blocked path', cell, self.block(cell))
        check(self.block((x, y - 1, z)) not in AIR + ('short_grass', 'water'),
              'no support', (x, y - 1, z))
        # Walk at most .20 blocks per 50 ms. Jump into the next cell only
        # after clearing its upper edge. On a descent, walk off before falling.
        if dy == 1:
            frames = [(0, .42), (.06, .753), (.13, 1.001), (.30, 1.166),
                      (.48, 1.20), (.66, 1.20), (.84, 1.176), (1, 1.024), (1, 1)]
        else:
            frames = [(.2, 0), (.4, 0), (.6, 0), (.8, 0), (1, 0)]
            if dy == -1:
                frames += [(1, -.0784), (1, -.234), (1, -.464), (1, -.768), (1, -1)]
        start = len(self.bot.packets)
        for t, h in frames:
            ground = h == dy or dy == -1 and h == 0 and t < .8
            self.bot.send(0x1d, struct.pack('>dddB', a + t * dx, b + h, c + t * dz, ground))
            time.sleep(.05)
        self.pos = (x + .5, float(y), z + .5)
        check(not any(pid == 0x46 for pid, _, _ in self.bot.packets[start:]),
              'unexpected movement correction', self.pos, self.bot.pos)

    def descend(self):
        self.step(40, 66, -14)
        for z in range(-15, -20, -1):
            self.step(40, 80 + z, z)

    def ascend(self):
        for z in range(-18, -13):
            self.step(40, 80 + z, z)
        self.step(39, 67, -14)

    def mine(self):
        self.step(39, 67, -14)
        self.step(40, 66, -14)
        self.select()
        # A three-block-high staircase leaves enough headroom to walk back up.
        for z in range(-15, -20, -1):
            target_y = 80 + z
            for y in range(min(66, target_y + 2), target_y - 1, -1):
                xyz = 40, y, z
                block = self.block(xyz)
                ticks = {'grass_block': 18, 'dirt': 15, 'stone': 23}[block]
                if block == 'stone' and not self.breaks['stone']:
                    self.select('WOODEN_PICKAXE')
                self.dig(xyz, block, ticks, face=3 if y > target_y else 1)
            self.step(40, target_y, z)
        for z in (-20, -21):
            for y in (62, 61):
                self.dig((40, y, z), 'stone', 23, face=3)
            self.step(40, 61, z)
        self.dig((41, 62, -21), 'stone', 23, face=4)
        self.wait_for('COBBLESTONE', 11)
        # The last dirt step is cleared with the pick still equipped.
        check(self.tool_wear('WOODEN_PICKAXE') == 12, 'eleven stone and one dirt')
        result('walked down a mined staircase and collected eleven cobblestone with the wooden pickaxe')
        self.step(40, 61, -20)
        self.step(40, 61, -19)
        self.ascend()
        bench = self.open(TABLE)
        bench.craft('STONE_PICKAXE', 1, COBBLESTONE=[1, 2, 3], STICK=[5, 8])
        bench.craft('FURNACE', 1, COBBLESTONE=[1, 2, 3, 4, 6, 7, 8, 9])
        bench.close()
        self.place(OVEN, 'furnace')
        result('crafted stone pickaxe and furnace and placed the furnace')
        self.select('STONE_PICKAXE')
        self.descend()
        self.step(40, 61, -20)
        self.dig((40, 60, -19), 'iron_ore', 23)
        self.wait_for('RAW_IRON', 1)
        check(self.tool_wear('STONE_PICKAXE') == 1, 'one iron ore')
        self.place((40, 60, -19), 'dirt')
        self.step(40, 61, -19)
        self.ascend()
        result('mined iron ore with a stone pickaxe, collected raw iron and walked back to the furnace')

    def smelt(self):
        furnace = self.open(OVEN)
        check(furnace.slots[:3] == [EMPTY] * 3 and not furnace.total('IRON_INGOT'), 'furnace contents')
        # Stage fuel first so the first burn tick cannot race the click
        # returning the other six planks to player storage.
        planks = furnace.slot('OAK_PLANKS')
        furnace.click(planks)
        start = len(self.bot.packets)
        furnace.click(1, button=1)
        check(furnace.cursor[:2] == (6, item('OAK_PLANKS')), 'single fuel', furnace.slots, furnace.cursor)
        furnace.click(planks)
        check(furnace.total('OAK_PLANKS') == 6 and furnace.cursor == EMPTY, 'fuel consumption')
        furnace.click(furnace.slot('RAW_IRON'), mode=1)
        check(furnace.slots[0][:2] == (1, item('RAW_IRON')), 'furnace input', furnace.slots)

        def finished(packet):
            pid, body, _ = packet
            return pid == 0x12 and fp.read_vi(body)[0] == furnace.window and (
                content(body)[2][:3] == [EMPTY, EMPTY, (1, item('IRON_INGOT'), {})])
        frame = self.bot.wait_packet(finished, 35, start)
        check(frame, 'furnace never produced iron')
        _, furnace.state, furnace.slots, furnace.cursor = content(frame[1])
        progress = []
        for pid, body, _ in self.bot.packets[start:]:
            if pid == 0x13:
                target, off = fp.read_vi(body)
                if target == furnace.window:
                    progress.append(struct.unpack_from('>hh', body, off))
        check(any(k == 0 and v > 0 for k, v in progress) and
              any(k == 2 and 0 < v < 200 for k, v in progress), 'burn and cook progress', progress[:8])
        furnace.click(2, mode=1)
        check(furnace.slots[:3] == [EMPTY] * 3 and furnace.total('IRON_INGOT') == 1,
              'furnace output', furnace.slots)
        furnace.close()
        self.wait_for('IRON_INGOT', 1)
        result('smelted raw iron with one plank and took the iron ingot from the output slot')

    def gravel(self):
        self.step(40, 66, -14)
        self.step(41, 66, -14)
        for z in range(-13, -6):
            self.step(41, 65, z)
        for x in range(42, 45):
            self.step(x, 64, -7)
        self.step(44, 64, -8)
        self.step(45, 63, -8)
        self.select()
        for attempt in range(1, 129):
            pos = (45, 62, -7) if attempt == 1 else (43, 64, -7)
            if attempt > 1:
                self.place(pos, 'gravel')
                self.select()
            self.dig(pos, 'gravel', 18)
            until = time.monotonic() + 5
            while True:
                self.pocket.refresh()
                if self.pocket.total('FLINT') + self.pocket.total('GRAVEL') == 1:
                    break
                check(time.monotonic() < until, 'lost gravel drop', attempt, self.pocket.slots)
                time.sleep(.2)
            if attempt == 1:
                self.step(44, 64, -8)
                self.step(44, 64, -7)
            if self.pocket.total('FLINT'):
                break
        check(self.pocket.total('FLINT') == 1, 'gravel gave no flint', attempt)
        self.pocket.craft('FLINT_AND_STEEL', 1, IRON_INGOT=[1], FLINT=[4])
        self.pocket.close()
        self.select('FLINT_AND_STEEL')
        result(f'collected flint after {attempt} gravel breaks, crafted and equipped flint and steel')

    def tool_wear(self, key):
        self.pocket.refresh()
        damage = self.pocket.slots[self.pocket.slot(key)][2].get(3, 0)
        print('TOOL', key, 'damage', damage, flush=True)
        return damage

    def audit(self, out, elapsed):
        """Read-only check of the normal disconnect save, with no save command."""
        player = profile(out, PLAYER)
        check(player.get('Dimension') == 'minecraft:overworld' and player.get('playerGameType') == 0
              and tuple(player['Pos']) == self.pos and player.get('Health', 0) > 0,
              'incorrect player save', player.get('Dimension'), player.get('Pos'), self.pos)
        saved = Counter()
        damage = {}
        seen = set()
        for row in player['Inventory']:
            check(row['Slot'] not in seen and row['count'] > 0, 'illegal item row', row)
            seen.add(row['Slot'])
            key = row['id'].removeprefix('minecraft:').upper()
            saved[key] += row['count']
            amount = row.get('components', {}).get('minecraft:damage', 0)
            if amount:
                damage[key] = amount
        expected = Counter(DIRT=7, STONE_PICKAXE=1, WOODEN_PICKAXE=1, OAK_PLANKS=6, FLINT_AND_STEEL=1)
        check(saved == expected and damage == dict(WOODEN_PICKAXE=12, STONE_PICKAXE=1, FLINT_AND_STEEL=1),
              'saved totals', saved, damage)
        self.pocket.refresh()
        for key, count in saved.items():
            check(self.pocket.total(key) == count and
                  self.pocket.slots[self.pocket.slot(key)][2].get(3, 0) == damage.get(key, 0),
                  'final wire vs disk', key, self.pocket.slots, damage)
        check(not any(pid == 0x22 and body[:4] == struct.pack('>i', self.bot.entity_id)
                      and 24 < body[4] <= 28 for pid, body, _ in self.bot.packets), 'permission escalation')
        check(sum(pid == 0x50 for pid, _, _ in self.bot.packets) == 2 and
              sum(pid == 0x46 for pid, _, _ in self.bot.packets) == 3,
              'unaccounted death or teleport')
        summary = dict(seed=SEED, spawn=SPAWN, account=PLAYER, permission_level=0,
                       elapsed_seconds=round(elapsed, 2), travel=self.stops, saved_pos=self.pos,
                       health=player['Health'], items=saved, damage=damage, mined=self.breaks,
                       outgoing_play={hex(pid): n for pid, n in sorted(self.bot.sent.items())})
        (out / 'results.json').write_text(json.dumps(summary, indent=2) + '\n', encoding='utf8')
        result('wire inventory, tool wear, survival mode, dimension and position match disconnect save')

    def portal(self):
        # The terrain generator already places a complete 5x5 obsidian ring here.
        # The path goes around the overhang and ascends from its west side.
        for cell in [
                (44,64,-8), (44,64,-9), (44,64,-10), (44,64,-11), (44,64,-12),
                (44,65,-13), (44,65,-14), (44,65,-15), (44,66,-16), (43,66,-16),
                (43,67,-17), (43,67,-18), (43,68,-19), (42,68,-19), (41,68,-19),
                (40,69,-19), (40,69,-20), (39,70,-20), (38,70,-20), (37,71,-20),
                (37,71,-21), (37,72,-22), (37,72,-23), (36,73,-23), (36,73,-24),
                (36,74,-25), (35,74,-25), (34,75,-25), (33,75,-25), (33,76,-26),
                (33,76,-27), (34,77,-27), (35,77,-27), (36,77,-27)]:
            self.step(*cell)
        inside = {(x, y, -28) for x in range(35, 38) for y in range(78, 81)}
        for x in range(34, 39):
            for y in range(77, 82):
                pos = x, y, -28
                check(self.block(pos) == ('air' if pos in inside else 'obsidian'),
                      'expected intact unlit generated frame', pos, self.block(pos))
        start = self.interact((36, 77, -28))
        for pos in inside:
            self.update(start, pos, ('nether_portal',))
        until = time.monotonic() + 6
        while time.monotonic() < until:
            self.pocket.refresh()
            if self.pocket.slots[self.pocket.slot('FLINT_AND_STEEL')][2].get(3) == 1:
                break
            time.sleep(.04)
        check(self.pocket.slots[self.pocket.slot('FLINT_AND_STEEL')][2].get(3) == 1,
              'ignition did not damage flint and steel', self.pocket.slots)
        result('ignited all nine interior blocks of the generated portal, paid one durability')
        check(sum(pid == 0x46 for pid, _, _ in self.bot.packets) == 1 and
              not any(pid in (0x42, 0x50) for pid, _, _ in self.bot.packets),
              'unexpected teleport, death or respawn on the walk to the portal')
        start = time.monotonic()
        travel = len(self.bot.packets)
        self.step(36, 78, -28)
        self.cross(travel, 1)
        check(time.monotonic() - start >= 3.6, 'survival portal delay skipped')

    def cross(self, travel, dimension):
        target = 'minecraft:the_nether' if dimension else 'minecraft:overworld'
        reset = check(self.bot.wait_packet(lambda p: p[0] == 0x50, 30, travel),
                      'no dimension change', target, self.bot.pos)
        boundary = self.bot.packets.index(reset, travel) + 1
        respawn = reset[1]
        _, off = fp.read_vi(respawn)
        size, off = fp.read_vi(respawn, off)
        check(respawn[off:off+size].decode('utf8') == target and respawn[off+size+8] == 0,
              'destination and survival mode', respawn)
        sync = check(self.bot.wait_packet(lambda p: p[0] == 0x46, 15, boundary), 'missing arrival')[1]
        _, off = fp.read_vi(sync)
        self.pos = struct.unpack_from('>ddd', sync, off)
        self.stops.append((target, self.pos))
        self.dimension, self.offset = dimension, boundary
        self.chunks.clear()
        self.changes.clear()
        x, y, z = map(math.floor, self.pos)
        check(self.pos == (x + .5, y, z + .5) and self.block((x, y, z)) == 'nether_portal'
              and self.block((x, y - 1, z)) == 'obsidian', 'expected portal at floor level', self.pos)
        check(not self.bot.error and not self.bot.kicked, 'disconnected', self.bot.error)
        result(f'entered {target} in survival at {self.pos} with a supported portal')

    def return_home(self):
        x, y, z = map(math.floor, self.pos)
        solid = {'netherrack', 'basalt', 'blackstone', 'nether_bricks', 'obsidian',
                 'soul_sand', 'soul_soil', 'crimson_nylium', 'warped_nylium', 'gravel',
                 'nether_quartz_ore', 'nether_gold_ore'}
        exits = []
        for dx, dz in [(0, -1), (0, 1), (1, 0), (-1, 0)]:
            for h in (y, y + 1, y - 1):
                if self.block((x + dx, h - 1, z + dz)) in solid and all(
                        self.block((x + dx, b, z + dz)) in AIR for b in range(h, max(y, h) + 2)):
                    exits.append((x + dx, h, z + dz))
        check(exits, 'arrival trapped by walls, thin air, fire or lava', self.pos)
        self.step(*exits[0])
        first = len(self.bot.packets)
        result(f'walked out of arrival portal onto safe terrain at {self.pos}')
        # Server portal cooldown is 200 live ticks. Remain outside the frame
        # until the cooldown has passed, then use the ordinary survival delay.
        check(not self.bot.wait_packet(lambda p: p[0] in (0x42, 0x46, 0x50), 10.25, first),
              'unexpected death or teleport away from portal')
        travel = len(self.bot.packets)
        self.step(x, y, z)
        self.cross(travel, 0)
        a, b, c = map(math.floor, self.pos)
        check(a in range(35, 38) and (b, c) == (78, -28),
              'returned to a different portal', self.pos)
        self.step(a, b - 1, c + 1)
        result('returned through the original activated frame and walked out onto netherrack')

    def start(self):
        for height in (68, 67):
            self.dig((39, height, -14), 'oak_log', 60, face=4)
        self.step(39, 67, -14)
        for height in (69, 70):
            self.dig((39, height, -14), 'oak_log', 60, face=0)
        self.step(38, 67, -14)
        self.wait_for('OAK_LOG', 4)
        result('harvested and collected four oak logs by hand')
        for _ in range(4):
            self.pocket.craft('OAK_PLANKS', 4, OAK_LOG=[1])
        self.pocket.craft('CRAFTING_TABLE', 1, OAK_PLANKS=[1, 2, 3, 4])
        self.pocket.craft('STICK', 4, OAK_PLANKS=[1, 3])
        self.pocket.close()
        result('personal grid produced planks, crafting table and sticks')
        self.place(TABLE, 'crafting_table')
        bench = self.open(TABLE)
        bench.craft('WOODEN_PICKAXE', 1, OAK_PLANKS=[1, 2, 3], STICK=[5, 8])
        bench.close()
        self.select('WOODEN_PICKAXE')
        check(self.pocket.total('OAK_PLANKS') == 7 and self.pocket.total('STICK') == 2,
              'materials not conserved', self.pocket.slots)
        result('placed and opened crafting table and equipped first wooden pickaxe')


def main():
    args = arguments(__doc__).parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix='survival-route-', dir=args.out.resolve()))
    print('Isolated survival host', out, flush=True)
    registry = terrain.Bridge(args.host.resolve().with_name('mcchajian_bridge.dll'))
    started = time.monotonic()
    with world(args, out) as bot:
        route = Route(bot, registry)
        route.start()
        route.mine()
        route.smelt()
        route.gravel()
        route.portal()
        route.return_home()
    result('clean shutdown after disconnect')
    route.audit(out, time.monotonic() - started)


if __name__ == '__main__':
    main()
