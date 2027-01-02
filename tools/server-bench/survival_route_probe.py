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
from importlib import import_module
import json
import math
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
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
CACHE = (38, 67, -13)
FARM_OVEN = (11, 89, -13)
AIR = ('air', 'cave_air', 'void_air')
UNSUPPORTED = AIR + ('short_grass', 'water')
item = lru_cache(maxsize=None)(fp.item_id)


def check(value, *detail):
    if not value:
        raise AssertionError(detail)
    return value


class FootingLost(AssertionError):
    """A surface changed after planning and before the first movement packet."""


def result(message):
    print('PASS', message, flush=True)


SURVIVAL_PACKETS = frozenset((0, 0x0a, 0x11, 0x12, 0x19, 0x1b, 0x1d, 0x1e, 0x1f, 0x28, 0x2a, 0x34, 0x3f, 0x40))


class Survivor(fp.Bot):
    def __init__(self, port, name=PLAYER):
        super().__init__(port, 1, name, [])
        self.sent = Counter()

    def send(self, pid, body=b''):
        if self.state == 'play':
            glide = (pid == 0x29 and getattr(self, 'stage', None) == 'glide'
                     and body == fp.vi(self.entity_id) + b'\x06\x00')
            check(pid in SURVIVAL_PACKETS or glide, 'unexpected outbound PLAY packet', hex(pid))
            self.sent[pid] += 1
        super().send(pid, body)


def login(bot):
    bot.start()
    check(bot.ready.wait(30), 'login', bot.error, bot.kicked)
    fp.wait_initial_sync(bot, 30)
    return bot


def normal_difficulty(bot):
    frame = check(bot.wait_packet(lambda p: p[0] == 0x0a, 15, start=0),
                  'missing difficulty packet')
    check(len(frame[1]) == 2 and frame[1][0] == 2, 'expected Normal difficulty on wire', frame[1])
    return frame[1][0]


def generation_protocol(protocol):
    # The same explicit minimum controls new structure placement before
    # 767 and the natural spawn species pool for older clients through 773.
    return protocol if 755 <= protocol < 774 else None


@contextmanager
def world(args, out, resume=None):
    fresh = out / 'world'
    if resume is None:
        # Only the initial generator, seed and spawn are configured before the host starts.
        (fresh / 'region').mkdir(parents=True)
        shutil.copyfile(args.world_dir.resolve() / 'level.dat', fresh / 'level.dat')
        terrain.patch_leveldat(fresh, noise=True, spawn=SPAWN)
        check(not any((fresh / 'region').iterdir()) and not (fresh / 'playerdata').exists(),
              'survival route requires a blank world')
    else:
        # A replay always forks the whole save and leaves the original evidence untouched.
        check(not fresh.is_relative_to(resume / 'world'), 'output within source world')
        shutil.copytree(resume / 'world', fresh)
    check(terrain.leveldat_seed(fresh) == SEED, 'fixture seed changed', terrain.leveldat_seed(fresh))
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
    env.update(ASTRIUM_LITE='0', MCCHAJIAN_OPS_JSON=str(out / 'ops.json'))
    cp = os.pathsep.join(map(str, (args.classes.resolve(), args.demo.resolve())))
    cmd = [str(args.host.resolve()), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(fresh / 'region'), '--store-area', '4',
           '--hold-seconds', '1200', '--classes', cp,
           '--plugins', str(out / 'plugins'), '--server-properties', str(config)]
    if resume is None:
        cmd.extend(['--world-time', '6000'])
    compatibility = getattr(args, 'compatibility', None)
    generation = generation_protocol(compatibility.protocol if compatibility else 774)
    if compatibility is not None and compatibility.protocol != 774:
        cmd.extend([f'--compat-{compatibility.protocol}', str(compatibility.folder)])
    if generation is not None:
        env['MCCHAJIAN_WORLDGEN_STRUCTURE_PROTOCOL'] = str(generation)
    metrics = None
    if getattr(args, 'metrics', False):
        from survival_route_metrics import ExpeditionMetrics
        metrics = ExpeditionMetrics(out, env)
    log = out / 'host.log'
    with log.open('wb') as stream:
        proc = subprocess.Popen(cmd, cwd=out, env=env, stdout=stream, stderr=subprocess.STDOUT)
        bot = Survivor(port) if compatibility is None else compatibility.create(port, out)
        try:
            if compatibility is not None:
                bot.generation = generation
                bot.prepare_stage(args.attempt.leg['stage'], resume, combat=args.blaze or args.pearls)
            wait_for_host(proc, log, args.startup_timeout)
            if metrics:
                metrics.begin(proc.pid)
            yield login(bot)
            bot.close()
            check(not bot.is_alive(), 'survivor is still online')
            if metrics:
                metrics.end(proc.pid)
            shutdown = fp.Bot(port, 2, SHUTDOWN, [])
            try:
                login(shutdown).command('/stop')
                check(proc.wait(timeout=45) == 0, 'host shutdown')
            finally:
                shutdown.close()
            if metrics:
                metrics.save()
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
        self.storage = {None: 9, 2: 27, 12: 10, 14: 3}[kind]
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

    def swap_hotbar(self, source, button):
        # Normal inventory swaps emit 0x14 deltas followed by 0x5e. Keep
        # accepting a full correction but require a real two-way exchange.
        dest = 36 + button
        check(not self.window and self.cursor == EMPTY and 9 <= source < 36 and 36 <= dest < 45,
              'unexpected swap', self.window, source, button)
        left, right = self.slots[source], self.slots[dest]
        for attempt in range(3):
            start, sent = len(self.bot.packets), self.state
            click_raw(self.bot, 0, sent, source, button, 2)
            reply = self.bot.wait_packet(lambda p: p[0] == 0x5e or
                                         (p[0] == 0x12 and fp.read_vi(p[1])[0] == 0), 6, start)
            check(reply and (reply[0] == 0x12 or reply[1] == b'\0'), 'missing inventory swap', reply)
            self.refresh()
            now = self.slots[source], self.slots[dest]
            if now == (right, left) and self.cursor == EMPTY:
                return
            # An unrelated pickup may invalidate this exact click. A swap is
            # its own inverse, so never retry without a newer full correction
            # certifying that neither input moved, including its components.
            if (reply[0] != 0x12 or now != (left, right) or self.cursor != EMPTY or
                    not 0 < ((self.state - sent) & 0x7fff) < 0x4000 or attempt == 2):
                break
        check(False, 'hotbar swap', source, left, right, self.slots, sent, self.state)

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
                    check(len(slots) in (39, 46, 63), 'unexpected open menu', window, len(slots))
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

    def slot(self, key, wear=None):
        candidates = (i for i in range(self.storage, self.hotbar + 9)
                      if self.slots[i][1] == item(key) and
                      (wear is None or self.slots[i][2].get(3, 0) == wear))
        idx = min(candidates, key=lambda i: self.slots[i][2].get(3, 0), default=None)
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
    def __init__(self, bot, registry, blaze=False, pearls=False, resume=None):
        self.bot = bot
        self.registry = registry
        self.difficulty = normal_difficulty(bot)
        self.pos = bot.pos
        self.on_ground = True
        self.seq = 0
        self.life_offset = 0
        self.hot = 0
        self.dimension = 0
        self.stops = []
        self.breaks = Counter()
        self.nether_loot = Counter()
        self.harvest = Counter()
        self.eaten = Counter()
        self.repairs = 0
        self.shield_uses = []
        self.stone_wear = 1
        self.blaze, self.pearls, self.armed = blaze, pearls, blaze or pearls
        self.sword_hits = self.blaze_kills = self.enderman_kills = 0
        self.chunks, self.changes = {}, {}
        self.offset = 0
        self.entity_start = 0
        self.pocket = Menu(bot)
        check(bot.wait_packet(lambda p: p[:2] == (0x22, struct.pack('>iB', bot.entity_id, 24)), 15),
              'server did not confirm permission level zero')
        mode = bot.initial_mode if hasattr(bot, 'initial_mode') else fp.join_game_mode(bot)
        check(mode == 0, 'unexpected game mode', mode)
        if resume is not None:
            self.pocket.refresh()
            resume.restore(self)
            return
        check(self.pos == (38.5, 67., -13.5), 'unexpected initial spawn', self.pos)
        check(self.pocket.slots == [EMPTY] * 46 and self.pocket.cursor == EMPTY, 'initial inventory',
              [(i, slot) for i, slot in enumerate(self.pocket.slots) if slot != EMPTY])
        result(f'{bot.name} spawned non-OP in survival with 46 empty slots at {self.pos}, seed {SEED}')

    def block_state(self, xyz):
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
                decode = getattr(self.bot, 'decode_chunk', terrain.parse_chunk_payload)
                self.chunks[column] = decode(
                    self.chunks[column], section_count=16 if self.dimension else 24,
                    known_entities=None if self.dimension else {OVEN: 0, FARM_OVEN: 0, CACHE: 1})
            section = (y + (0 if self.dimension else 64)) >> 4
            state = terrain.section_state(self.chunks[column], section, y & 15, z & 15, x & 15)
        return state

    def block(self, xyz):
        return self.registry.block_name(self.block_state(xyz))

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
        self.check_alive()
        def matches(p):
            check(p[0] != 0x42, 'player died while interacting with a block', pos)
            state = decode_block_updates([p], 0).get(pos)
            return state is not None and self.registry.block_name(state) in allowed
        frame = self.bot.wait_packet(matches, 8, start)
        check(frame, 'missing block update', pos, allowed, self.block(pos),
              Counter(hex(pid) for pid, _, _ in self.bot.packets[start:]),
              decode_block_updates(self.bot.packets, start).get(pos))
        check(self.block(pos) in allowed, 'rollback', pos, self.block(pos))

    def check_alive(self):
        check(not getattr(self.bot, 'error', None), 'lost connection', getattr(self.bot, 'error', None))
        # Death may arrive between the preceding action and this one's
        # start offset. Never misreport that as a rejected break or pickup.
        stop = len(self.bot.packets)
        check(not any(pid == 0x42 for pid, _, _ in self.bot.packets[self.life_offset:stop]),
              'death before interaction', self.pos)
        self.life_offset = stop

    def dig(self, pos, kind, ticks, face=1, *, after_stop=None):
        self.check_alive()
        check(self.block(pos) == kind, 'terrain mismatch', pos, kind, self.block(pos))
        self.aim(pos, face)
        start = len(self.bot.packets)
        self.bot.player_action(0, *pos, face, self.next_seq())
        time.sleep((ticks + 2) / 20)
        # Instant breaks (crops, torches and fire) complete on START. A
        # delayed plugin callback can leave the old block visible for two
        # ticks. Never send a redundant STOP while it is still outstanding.
        if ticks:
            self.bot.player_action(2, *pos, face, self.next_seq())
            if after_stop:
                after_stop()
        self.update(start, pos, AIR)
        self.breaks[kind] += 1

    def wait_for(self, key, count, timeout=6, *, offhand=None):
        until = time.monotonic() + timeout
        while time.monotonic() < until:
            self.check_alive()
            self.pocket.refresh()
            # The held slot and the offhand travel in separate frames.
            # A count in the 36 storage slots alone cannot confirm both.
            if (self.pocket.total(key) == count and
                    (offhand is None or self.pocket.slots[45] == offhand)):
                return
            time.sleep(.04)
        raise AssertionError(('inventory count', key, count, self.pocket.slots, self.pos))

    def select(self, key=None, *, wear=None):
        self.pocket.refresh()
        if key is None:
            target = next((i for i in range(36, 45) if self.pocket.slots[i] == EMPTY), None)
            if target is None:
                free = next((i for i in range(9, 36) if self.pocket.slots[i] == EMPTY), None)
                check(free is not None, 'no slot available for an empty hand')
                self.pocket.swap_hotbar(free, 8)
                target = 44
        else:
            target = self.pocket.slot(key, self.sword_hits if key == 'STONE_SWORD' else wear)
            if target < 36:
                self.pocket.swap_hotbar(target, 8)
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

    def place(self, pos, kind, *, replace=AIR):
        check(self.block(pos) in replace and self.block((pos[0], pos[1] - 1, pos[2])) not in UNSUPPORTED,
              'not a free, supported placement', pos)
        self.select(kind.upper())
        before = self.pocket.total(kind.upper())
        x, y, z = pos
        self.update(self.interact((x, y - 1, z)), pos, (kind,))
        self.wait_for(kind.upper(), before - 1)

    def open(self, pos):
        self.select()
        kind = {'crafting_table': 12, 'furnace': 14, 'chest': 2}[self.block(pos)]
        return Menu(self.bot, self.interact(pos), kind)

    def clear_fire(self, x, y, z):
        # A missed small fireball can ignite the bridge behind the player.
        # Extinguish the exact burning cell and wait for the block update.
        cell = x, y, z
        if self.block(cell) not in ('fire', 'soul_fire'):
            return
        self.pocket.refresh()
        sword = self.pocket.slots[36 + self.hot][1] == item('STONE_SWORD')
        self.select()
        self.dig(cell, self.block(cell), 0)
        if sword:
            self.select('STONE_SWORD')
        result(f'extinguished a fire blocking the path at {cell}')

    def step(self, x, y, z, guarded=False):
        a, b, c = self.pos
        entering_end = self.dimension in (0, 2) and self.block((x, y, z)) == 'end_portal'
        floor = self.block((x, y - 1, z))
        surface = y - {'farmland': 1 / 16, 'soul_sand': 1 / 8}.get(floor, 0)
        dx, dy, dz = x + .5 - a, surface - b, z + .5 - c
        check(abs(dx) + abs(dz) == 1 and dy in (-1, -1 / 8, -1 / 16, 0, 1 / 16, 1 / 8, 1),
              'unreachable step', self.pos, x, y, z)
        for height in (y, y + 1):
            cell = (x, height, z)
            if not guarded and self.dimension == 1:
                self.clear_fire(*cell)
            check(self.block(cell) in AIR + ('short_grass', 'nether_portal', 'water', 'nether_wart',
                                            'torch', 'wall_torch') or
                  height == y and entering_end,
                  'blocked path', cell, self.block(cell))
        current = self.block((x, y - 1, z))
        if floor in UNSUPPORTED or current in UNSUPPORTED:
            raise FootingLost('no support', (x, y - 1, z), floor, current)
        # Walk at most .20 blocks per 50 ms. Jump into the next cell only
        # after clearing its upper edge. On a descent, walk off before falling.
        if guarded:
            if dy == 1:
                # Approach the face slowly, jump, and only cross the edge of
                # the collision box after clearing the ledge.
                heights = (0., 0., 0., 0., .42, .753, 1.001, 1.166, 1.20, 1.20, 1.176, 1.024)
                frames = [(i / 31, heights[i - 1] if i <= len(heights) else 1.) for i in range(1, 32)]
            elif dy == -1:
                # Feet leave the high step when less than 0.3 m overlaps.
                frames = [(i / 25, 0.) for i in range(1, 21)]
                frames += [((20 + i) / 25, h) for i, h in enumerate(
                    (-.0784, -.234, -.464, -.768, -1.), 1)]
            else:
                length = 60 if floor == 'soul_sand' or b % 1 == .875 else 24
                frames = [(step / length, dy if step / length >= (.2 if dy > 0 else .8) else 0)
                          for step in range(1, length + 1)]
        elif abs(dy) == 1 / 16:
            frames = [(t, dy if t >= (.2 if dy > 0 else .8) else 0) for t in (.2, .4, .6, .8, 1)]
        elif dy == 1:
            frames = [(0, .42), (.06, .753), (.13, 1.001), (.30, 1.166),
                      (.48, 1.20), (.66, 1.20), (.84, 1.176), (1, 1.024), (1, 1)]
        else:
            frames = [(.2, 0), (.4, 0), (.6, 0), (.8, 0), (1, 0)]
            if dy == -1:
                frames += [(1, -.0784), (1, -.234), (1, -.464), (1, -.768), (1, -1)]
        start = len(self.bot.packets)
        for i, (t, h) in enumerate(frames):
            ground = abs(dy) <= .125 or h == dy or h == 0 and (dy == 1 or t < .8)
            if guarded:
                guarded(a + t * dx, c + t * dz)
            self.bot.send(0x1d, struct.pack('>dddB', a + t * dx, b + h, c + t * dz, ground))
            self.on_ground = ground
            time.sleep(.05)
            if entering_end and any(pid == 0x50 for pid, _, _ in self.bot.packets[start:]):
                # Stop sending movement in the old coordinate system immediately.
                return
        self.pos = (x + .5, float(surface), z + .5)
        check(not any(pid == 0x42 for pid, _, _ in self.bot.packets[start:]),
              'died during the walk', self.pos)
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
        if self.armed:
            self.dig((41, 61, -21), 'stone', 23, face=4)
            self.step(41, 61, -21)
            self.dig((42, 62, -21), 'stone', 23, face=4)
        stone = 13 if self.armed else 11
        self.wait_for('COBBLESTONE', stone)
        if self.armed:
            self.step(40, 61, -21)
        # The last dirt step is cleared with the pick still equipped.
        check(self.tool_wear('WOODEN_PICKAXE') == stone + 1, 'wooden pick wear')
        result(f'walked down a mined staircase and collected {stone} cobblestone with the wooden pickaxe')
        self.step(40, 61, -20)
        self.step(40, 61, -19)
        self.ascend()
        bench = self.open(TABLE)
        bench.craft('STONE_PICKAXE', 1, COBBLESTONE=[1, 2, 3], STICK=[5, 8])
        bench.craft('FURNACE', 1, COBBLESTONE=[1, 2, 3, 4, 6, 7, 8, 9])
        if self.armed:
            bench.craft('STICK', 4, OAK_PLANKS=[1, 4])
            bench.craft('STONE_SWORD', 1, COBBLESTONE=[1, 4], STICK=[7])
            result('crafted a stone sword from two additional mined blocks and a stick')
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

    def smelt(self, input_first=False, extra=False):
        furnace = self.open(OVEN)
        already = furnace.total('IRON_INGOT')
        check(furnace.slots[:3] == [EMPTY] * 3 and (extra or not already), 'furnace contents')
        # The alternate order lets ignition land between splitting off the
        # first plank and returning the other six to player storage.
        if not extra:
            self.input_first = input_first
        if input_first:
            furnace.click(furnace.slot('RAW_IRON'), mode=1)
        remaining = furnace.total('OAK_PLANKS') - 1
        check(extra or remaining == (4 if self.armed else 6), 'initial fuel count', remaining)
        planks = furnace.slot('OAK_PLANKS')
        furnace.click(planks)
        start = len(self.bot.packets)
        furnace.click(1, button=1)
        check(furnace.cursor[:2] == (remaining, item('OAK_PLANKS')), 'single fuel', furnace.slots, furnace.cursor)
        furnace.click(planks)
        check(furnace.total('OAK_PLANKS') == remaining and furnace.cursor == EMPTY, 'fuel consumption')
        if not input_first:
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
        check(furnace.slots[:3] == [EMPTY] * 3 and furnace.total('IRON_INGOT') == already + 1,
              'furnace output', furnace.slots)
        furnace.close()
        self.wait_for('IRON_INGOT', already + 1)
        order = 'input first' if input_first else 'fuel first'
        result(f'smelted raw iron with one plank ({order}) and took the iron ingot from the output slot')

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
        slot = self.pocket.slot(key, self.sword_hits if key == 'STONE_SWORD' else None)
        damage = self.pocket.slots[slot][2].get(3, 0)
        print('TOOL', key, 'damage', damage, flush=True)
        return damage

    def check_loot(self, player, saved, damage, reserve=False):
        expected = Counter(DIRT=7, STONE_PICKAXE=1, WOODEN_PICKAXE=1, OAK_PLANKS=6)
        expected['IRON_INGOT' if reserve else 'FLINT_AND_STEEL'] = 1
        expected += self.nether_loot
        expected += self.harvest
        expected -= self.eaten
        wear = dict(WOODEN_PICKAXE=12, STONE_PICKAXE=self.stone_wear)
        if not reserve:
            wear['FLINT_AND_STEEL'] = 1
        if self.armed:
            expected.update(STONE_SWORD=1, STICK=3)
            expected['OAK_PLANKS'] -= 2
            wear['WOODEN_PICKAXE'] = 14
            if self.sword_hits:
                wear['STONE_SWORD'] = self.sword_hits
        if self.blaze:
            expected.update(COBBLESTONE=8 - self.repairs, OAK_PLANKS=1)
            expected['DIRT'] -= 1
            supplied = any(place == 'supplies' for place, _ in self.stops)
            if supplied:
                # Ten logs, 31 stone, four ore. Spend three planks as fuel
                # and make four shields, four sticks and two stone swords.
                expected.update(COBBLESTONE=27, OAK_PLANKS=11, STICK=2, STONE_SWORD=2)
            if any(place == 'armor' for place, _ in self.stops):
                # Mined 115 stone, used three for the pick which succeeded
                # the broken original. Armor NBT and wire slots are checked
                # individually before totals, including their wear.
                expected.update(COBBLESTONE=112, STICK=-2, IRON_CHESTPLATE=1, IRON_LEGGINGS=1)
                for piece in ('IRON_CHESTPLATE', 'IRON_LEGGINGS'):
                    if damage.get(piece):
                        wear[piece] = damage[piece]
            shields = Counter({0: 5 if supplied else 1})
            for before, after in self.shield_uses:
                check(shields[before] > 0, 'unaccounted shield', before, after, shields)
                shields[before] -= 1
                if after is not None:
                    shields[after] += 1
            actual = Counter(row.get('components', {}).get('minecraft:damage', 0)
                             for row in player['Inventory'] if row['id'] == 'minecraft:shield')
            check(actual == +shields, 'unexpected shield wear', actual, shields)
            expected['SHIELD'] = sum(shields.values())
            if max(actual, default=0):
                wear.update(SHIELD=max(actual))
        check(saved == expected and damage == wear,
              'saved totals', saved, damage, expected, wear)

    def audit(self, out, elapsed, reserve, attempt):
        """Read-only check of the normal disconnect save, with no save command."""
        player = profile(out, PLAYER)
        check(player.get('Dimension') == 'minecraft:overworld' and player.get('playerGameType') == 0
              and tuple(player['Pos']) == self.pos and player.get('Health', 0) > 0,
              'incorrect player save', player.get('Dimension'), player.get('Pos'), self.pos)
        from survival_stronghold import gear, saved_inventory
        saved, damage = saved_inventory(self, player)
        self.check_loot(player, saved, damage, reserve)
        self.check_session(0 if reserve else 2)
        summary = dict(seed=SEED, spawn=SPAWN, account=PLAYER, permission_level=0, input_first=self.input_first,
                       difficulty=self.difficulty,
                       elapsed_seconds=round(elapsed, 2), travel=self.stops, saved_pos=self.pos,
                       health=player['Health'], food=player['foodLevel'], items=saved, damage=damage,
                       mined=self.breaks, harvested=self.harvest, eaten=self.eaten, gear=gear(player['Inventory']),
                       blaze_kills=self.blaze_kills, enderman_kills=self.enderman_kills,
                       outgoing_play={hex(pid): n for pid, n in sorted(self.bot.sent.items())})
        if reserve:
            summary['stage'] = 'reserve'
        if hasattr(self.bot, 'evidence'):
            summary['wire'] = self.bot.evidence()
        attempt.write(out, summary)
        result('wire inventory, tool wear, survival mode, dimension and position match disconnect save')

    def check_session(self, crossings):
        check(not any(pid == 0x42 for pid, _, _ in self.bot.packets), 'survivor died during the route')
        check(not any(pid == 0x22 and body[:4] == struct.pack('>i', self.bot.entity_id)
                      and 24 < body[4] <= 28 for pid, body, _ in self.bot.packets), 'permission escalation')
        check(all(body[0] == self.difficulty for pid, body, _ in self.bot.packets if pid == 0x0a),
              'difficulty changed during the route')
        check(sum(pid == 0x50 for pid, _, _ in self.bot.packets) == crossings and
              sum(pid == 0x46 for pid, _, _ in self.bot.packets) == 1 + crossings,
              'unaccounted death or teleport')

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

    def cross(self, travel, dimension, *, end_exit=False):
        target = ('minecraft:overworld', 'minecraft:the_nether', 'minecraft:the_end')[dimension]
        reset = check(self.bot.wait_packet(lambda p: p[0] in (0x50, 0x42), 30, travel),
                      'no dimension change', target, self.bot.pos)
        check(reset[0] != 0x42, 'death while entering portal', target, self.pos)
        boundary = self.bot.packets.index(reset, travel) + 1
        respawn = reset[1]
        if hasattr(self.bot, 'read_respawn'):
            destination, mode = self.bot.read_respawn(respawn)
        else:
            _, off = fp.read_vi(respawn)
            size, off = fp.read_vi(respawn, off)
            destination, mode = respawn[off:off+size].decode('utf8'), respawn[off+size+8]
        check(destination == target and mode == 0, 'destination and survival mode', respawn)
        sync = check(self.bot.wait_packet(lambda p: p[0] == 0x46, 15, boundary), 'missing arrival')[1]
        _, off = fp.read_vi(sync)
        self.pos = struct.unpack_from('>ddd', sync, off)
        self.stops.append((target, self.pos))
        self.dimension, self.offset = dimension, boundary
        self.entity_start = boundary
        self.chunks.clear()
        self.changes.clear()
        x, y, z = map(math.floor, self.pos)
        if end_exit:
            floor, feet, head = (self.block((x, h, z)) for h in (y - 1, y, y + 1))
            check(dimension == 0 and math.dist((x, y, z), SPAWN) <= 3 and
                  self.pos == (x + .5, y, z + .5) and
                  floor in ('grass_block', 'dirt', 'stone', 'crafting_table', 'furnace', 'cobblestone')
                  and feet in AIR and head in AIR, 'unsafe return from End', self.pos, floor, feet, head)
            result(f'returned alive to the overworld spawn at {self.pos}')
            return
        if dimension == 2:
            check(self.pos == (100.5, 50., .5), 'incorrect End arrival', self.pos)
            check(all(self.block((xx, y - 1, zz)) == 'obsidian'
                      and all(self.block((xx, yy, zz)) in AIR for yy in range(y, y + 3))
                      for xx in range(x - 2, x + 3) for zz in range(z - 2, z + 3)),
                  'unsafe obsidian platform')
            check(not self.bot.error and not self.bot.kicked, 'disconnected', self.bot.error)
            result(f'entered {target} in survival at {self.pos} on a clear 5 by 5 platform')
            return
        check(self.pos == (x + .5, y, z + .5) and self.block((x, y, z)) == 'nether_portal'
              and self.block((x, y - 1, z)) == 'obsidian', 'expected portal at floor level', self.pos)
        check(not self.bot.error and not self.bot.kicked, 'disconnected', self.bot.error)
        result(f'entered {target} in survival at {self.pos} with a supported portal')

    def nether_mine(self, fortress):
        # Descend a three-block-high staircase and follow a level gallery
        # underneath it. Every mined cell is checked against received terrain.
        steps = [(0, 40, -18), (0, 39, -19), (0, 38, -20), (-1, 37, -20),
                 (-2, 36, -20), (-3, 35, -20), (-3, 35, -19), (-2, 35, -19),
                 (-1, 35, -19), (0, 35, -19), (1, 35, -19)]
        check(self.pos == (.5, 40., -17.5), 'Nether route start', self.pos)
        if fortress:
            # An additional 19 two-high cells supply the staircase blocks.
            steps.extend((1, 35, z) for z in range(-20, -30, -1))
            steps.extend((x, 35, -29) for x in range(2, 6))
            steps.extend((5, 35, z) for z in range(-28, -23))
        self.select('STONE_PICKAXE')
        times = {'netherrack': 3, 'basalt': 10, 'blackstone': 12,
                 'nether_quartz_ore': 23, 'nether_gold_ore': 23}
        for x, y, z in steps[1:]:
            a, b, c = map(math.floor, self.pos)
            face = {(0, -1): 3, (0, 1): 2, (1, 0): 4, (-1, 0): 5}[x - a, z - c]
            for height in range(b + 1, y - 1, -1):
                pos = (x, height, z)
                kind = self.block(pos)
                if kind in AIR:
                    continue
                check(kind in times, 'unexpected Nether vein', pos, kind)
                self.dig(pos, kind, times[kind], 1 if height < b else face)
                self.stone_wear += 1
            self.step(x, y, z)
        # Nether gold ore drops 2-6 nuggets, unlike ordinary gold ore.
        for kind in ('basalt', 'blackstone', 'netherrack'):
            self.nether_loot[kind.upper()] = check(self.breaks[kind], 'no mined', kind)
        self.nether_loot['QUARTZ'] = check(self.breaks['nether_quartz_ore'], 'no quartz ore')
        for key, count in self.nether_loot.items():
            self.wait_for(key, count)
        until = time.monotonic() + 5
        while self.pocket.total('GOLD_NUGGET') < 2 and time.monotonic() < until:
            time.sleep(.05)
            self.pocket.refresh()
        gold = self.pocket.total('GOLD_NUGGET')
        check(self.breaks['nether_gold_ore'] == 1 and 2 <= gold <= 6, 'gold nugget yield', gold)
        self.nether_loot['GOLD_NUGGET'] = gold
        check(self.tool_wear('STONE_PICKAXE') == self.stone_wear, 'Nether mining durability')
        for cell in reversed(steps[:-1]):
            self.step(*cell)
        result(f'mined and collected Nether materials on foot: {dict(self.nether_loot)}')

    def extend_edge(self, dx=0, dz=1, kind='netherrack', *, replace=AIR):
        # Sneak with the player's feet still supported by 0.2m of the
        # block. Look back at the exposed side face to extend the floor.
        x, y, z = map(math.floor, self.pos)
        face = {(0, -1): 2, (0, 1): 3, (-1, 0): 4, (1, 0): 5}[dx, dz]
        target = (x + dx, y - 1, z + dz)
        floor = self.block((x, y - 1, z))
        check(self.block(target) in replace and floor not in UNSUPPORTED and
              (kind != 'netherrack' or floor == kind), 'bridge edge', self.pos, self.block(target), floor)
        before = self.pocket.total(kind.upper())
        self.bot.send(0x2a, b'\x20')

        def sneak(i):
            self.bot.send(0x1d, struct.pack('>dddB', x + .5 + i * .06 * dx, y,
                                           z + .5 + i * .06 * dz, 1))
            time.sleep(.05)

        for i in range(1, 11):
            sneak(i)
        pitch = math.degrees(math.atan2(1.27 + .5, .1))
        self.bot.send(0x1f, struct.pack('>ffB', math.degrees(math.atan2(dx, -dz)), pitch, 1))
        start = len(self.bot.packets)
        self.bot.send(0x3f, fp.vi(0) + struct.pack('>q', fp.pack_block_pos(x, y - 1, z)) + fp.vi(face)
                      + struct.pack('>fff', .5 + .5 * dx, .5, .5 + .5 * dz) + b'\0\0' + fp.vi(self.next_seq()))
        self.update(start, target, (kind,))
        self.wait_for(kind.upper(), before - 1)
        for i in range(9, -1, -1):
            sneak(i)
        self.bot.send(0x2a, b'\0')
        time.sleep(.1)

    def fortress(self):
        for cell in [(-1, 40, -18), (-2, 40, -18), (-2, 40, -19), (-2, 40, -20)]:
            self.step(*cell)
        check(self.pocket.total('NETHERRACK') == 50, 'Nether building materials')
        from survival_hunt import Encounter
        watch = Encounter(self) if self.blaze else None
        for step in range(25):
            if watch:
                watch.defend_bridge()
            if step:
                self.extend_edge()
                if watch:
                    watch.defend_bridge()
            self.place((-2, 40 + step, -19 + step), 'netherrack')
            if watch:
                watch.defend_bridge()
            self.step(-2, 41 + step, -19 + step)
            if (step + 1) % 5 == 0:
                result(f'ascended {step + 1} built steps to {self.pos}')
        self.nether_loot['NETHERRACK'] -= 49
        self.wait_for('NETHERRACK', 1)
        self.select('STONE_PICKAXE')
        self.dig((-2, 65, 6), 'nether_brick_fence', 15, 2)
        self.stone_wear += 1
        for z in (6, 7, 8):
            check(self.block((-2, 64, z)) == 'nether_bricks', 'fortress deck', z)
            self.step(-2, 65, z)
            if z == 6:
                self.wait_for('NETHER_BRICK_FENCE', 1)
        self.nether_loot['NETHER_BRICK_FENCE'] = 1
        self.stops.append(('fortress', self.pos))
        result('walked onto the Nether fortress and collected a nether brick fence')
        if self.blaze:
            from survival_hunt import hunt
            from survival_stronghold import eat
            eat(self, target=19)
            hunt(self)
        else:
            self.descend_bridge()

    def descend_bridge(self, guard=None):
        walk = guard.retreat if guard else self.step
        for z in (7, 6, 5):
            walk(-2, 65, z)
        for step in reversed(range(25)):
            walk(-2, 40 + step, -20 + step)
        for cell in [(-2, 41, -21), (-1, 40, -21), (0, 40, -21), (1, 40, -21),
                     (1, 40, -20), (1, 40, -19), (1, 40, -18), (0, 40, -18)]:
            walk(*cell)

    def return_home(self, materials=False, fortress=False):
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
        earliest = time.monotonic() + 10.25
        result(f'walked out of arrival portal onto safe terrain at {self.pos}')
        if materials or fortress or self.pearls:
            self.nether_mine(fortress)
        if self.pearls:
            from survival_hunt import pearls
            pearls(self)
        if fortress:
            self.fortress()
        if self.blaze and self.pearls:
            self.pocket.craft('ENDER_EYE', 1, ENDER_PEARL=[1], BLAZE_POWDER=[2])
            self.pocket.close()
            self.nether_loot['ENDER_PEARL'] -= 1
            self.nether_loot['BLAZE_POWDER'] -= 1
            self.nether_loot['ENDER_EYE'] += 1
            result('combined a hunted ender pearl and blaze powder into an eye of ender')
        self.cross_back((x, y, z), first, earliest)

    def cross_back(self, portal, first, earliest):
        # Rest on the sheltered side. A dangerous surface portal is a poor
        # place to lower the shield with only a fraction of a heart left.
        from survival_stronghold import eat, health
        if health(self)[0] < 13:
            eat(self, target=17)
        # Stay outside the frame until the cooldown has elapsed. The margin
        # also covers earlier hosts that kept 200 rather than 10 player ticks.
        check(not self.bot.wait_packet(lambda p: p[0] in (0x42, 0x46, 0x50),
                                       max(.1, earliest - time.monotonic()), first),
              'unexpected death or teleport away from portal')
        travel = len(self.bot.packets)
        self.step(*portal)
        self.cross(travel, 0)
        a, b, c = map(math.floor, self.pos)
        check(a in range(35, 38) and (b, c) == (78, -28),
              'returned to a different portal', self.pos)
        # Creepers can remove the approach during the survival portal delay.
        # Rebuild a foothold from an adjacent solid face, using actual stone
        # kept from the mine. The player is still standing on the frame.
        for x in sorted({a, 35, 36}, key=lambda xx: abs(xx - a)):
            foot = x, b - 2, c + 1
            if self.block(foot) not in AIR:
                continue
            self.select('COBBLESTONE')
            source = self.pocket.total('COBBLESTONE')
            for dx, dy, dz, face in ((0, -1, 0, 1), (0, 0, -1, 3), (1, 0, 0, 4),
                                     (-1, 0, 0, 5), (0, 0, 1, 2)):
                block = x + dx, b - 2 + dy, c + 1 + dz
                if self.block(block) in AIR + ('water', 'lava', 'fire', 'nether_portal'):
                    continue
                self.update(self.interact(block, face), foot, ('cobblestone',))
                self.wait_for('COBBLESTONE', source - 1)
                self.repairs += 1
                result(f'rebuilt the damaged approach at {foot} using mined cobblestone')
                break
            check(self.block(foot) not in AIR, 'no adjacent support for a repair', foot)
        self.step(a, b - 1, c + 1)
        result('returned through the original activated frame onto a supported approach')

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


def route_arguments(description):
    parser = arguments(description)
    parser.add_argument('--metrics', action='store_true', help='Capture host CPU and native hold tick durations')
    parser.add_argument('--input-first', action='store_true',
                        help='Insert the raw iron before the fuel and verify cursor return across ignition.')
    parser.add_argument('--materials', action='store_true',
                        help='Mine quartz, gold nuggets, basalt, blackstone and netherrack before returning.')
    parser.add_argument('--fortress', action='store_true',
                        help='Also build an ascending bridge and visit the Nether fortress on foot.')
    parser.add_argument('--blaze', action='store_true',
                        help='Continue from the fortress to hunt blazes and craft blaze powder.')
    parser.add_argument('--pearls', action='store_true',
                        help='Hunt naturally spawned Nether endermen before returning.')
    parser.add_argument('--eye', action='store_true',
                        help='Hunt both species and craft an eye of ender.')
    parser.add_argument('--journey', action='store_true',
                        help='Play from fresh or a verified save to the dragon and back. Stop on failure.')
    parser.add_argument('--via-crystal', action='store_true',
                        help='Add a survival pillar climb and crystal detonation to --journey.')
    parser.add_argument('--take-egg', action='store_true',
                        help='Collect the first dragon egg with a real torch before returning in --journey.')
    parser.add_argument('--armor', action='store_true',
                        help='Mine and smelt fifteen more ore for iron armor before the Nether in --journey.')
    parser.add_argument('--stage', choices=('reserve', 'iron', 'armor', 'eye', 'village', 'equipped', 'mine', 'supplies',
                                            'wing', 'foray', 'gather', 'stock', 'shields', 'cache',
                                            'farm', 'harvest', 'shaft', 'room', 'frame', 'end', 'island', 'crystal', 'perch',
                                            'dragon', 'egg', 'home'),
                        help='Prepare extra gear, hunt, or continue through the stronghold and End.')
    parser.add_argument('--rapid-pick-switch', action='store_true',
                        help='In a stock leg, switch hotbar slots immediately on the 118 to 119 pick hit.')
    parser.add_argument('--eyes', type=int, choices=range(2, 11),
                        help='Total number of eyes to craft in a gather stage using existing powder.')
    parser.add_argument('--resume', type=Path,
                        help='Continue from a previous Normal run directory without modifying it.')
    parser.add_argument('--verify', type=Path,
                        help='Read an unpacked checkpoint and check its history, save and inventories offline.')
    parser.add_argument('--verify-attempt', type=Path,
                        help='Check a local JSONL attempt and all its saves offline. Exit 3 if failed, 4 if open.')
    parser.add_argument('--bundle', action='store_true',
                        help='Pack the final world and results into a verified ZIP beside the run.')
    return parser


def main():
    parser = route_arguments(__doc__)
    run_arguments(parser, parser.parse_args())


def run_arguments(parser, args):
    if args.rapid_pick_switch and args.stage != 'stock':
        parser.error('--rapid-pick-switch requires --stage stock')
    if args.verify or args.verify_attempt:
        if any((args.verify and args.verify_attempt, args.resume, args.stage, args.bundle, args.journey,
                args.eyes, args.via_crystal, args.take_egg, args.armor, args.materials, args.blaze, args.pearls, args.eye,
                args.fortress, args.input_first, args.metrics)):
            parser.error('choose one read-only check without any stages')
        from survival_stronghold import verify, verify_attempt
        if args.verify_attempt:
            raise SystemExit(verify_attempt(args.verify_attempt.resolve()))
        verify(args.verify.resolve())
        return
    if args.journey and (args.stage or args.eyes):
        parser.error('--journey chooses its own stages and eye counts')
    if args.via_crystal and not args.journey:
        parser.error('--via-crystal applies to --journey')
    if args.take_egg and not args.journey:
        parser.error('--take-egg applies to --journey')
    if args.armor and not args.journey:
        parser.error('--armor applies to --journey')
    if args.eyes and args.stage != 'gather':
        parser.error('--eyes applies to --stage gather')
    if args.stage == 'reserve' and args.resume:
        parser.error('--stage reserve starts in a fresh world')
    if args.stage in ('iron', 'armor') and not args.resume:
        parser.error('iron and armor require --resume from the preceding supplies stage')
    if args.stage in ('stock', 'shields', 'cache') and not args.resume:
        parser.error('stock, shields and cache require an existing post-farm checkpoint')
    if args.stage == 'eye' and not args.resume:
        parser.error('--stage eye continues a reserve checkpoint. Use --eye to start fresh.')
    if args.stage == 'end' and not args.resume:
        parser.error('--stage end requires --resume with all ten collected eyes')
    if args.stage in ('island', 'crystal', 'perch', 'dragon', 'egg', 'home') and not args.resume:
        parser.error('End stages require --resume from the preceding stage')
    if args.resume and not args.stage and not args.journey:
        parser.error('--resume requires --stage or --journey')
    if args.resume and args.out.resolve().is_relative_to((args.resume / 'world').resolve()):
        parser.error('--out must be outside the original world')
    launch(args)


def launch(args):
    args.out.mkdir(parents=True, exist_ok=True)
    from survival_stronghold import Attempt, runtime_hashes, runtime_key
    runtime = runtime_hashes(args)
    args.attempt = Attempt(args, runtime=runtime)
    print('RUNTIME', runtime_key({'runtime': runtime}), flush=True)
    try:
        run(args)
        check(runtime_hashes(args) == runtime, 'runtime inputs changed during the attempt')
    except BaseException as error:
        args.attempt.report('failed', reason=type(error).__name__, detail=str(error)[:2000])
        raise
    args.attempt.report('complete')


def run(args):
    if args.journey:
        # Load the whole client before joining. A long run can outlive a local
        # edit, which must not silently switch a later leg to another revision.
        for module in ('survival_end', 'survival_spike', 'survival_supplies', 'survival_wing',
                       'survival_armor', 'survival_cache'):
            import_module(module)
        if args.take_egg:
            import_module('survival_trophy')
    registry = terrain.Bridge(args.host.resolve().with_name('mcchajian_bridge.dll'))
    if args.resume or args.stage or args.bundle or args.journey:
        from survival_stronghold import bundle, continue_route, journey
    if args.resume:
        out = (journey if args.journey else continue_route)(args, registry, args.resume)
        if args.bundle:
            bundle(out)
        return
    if args.stage or args.journey:
        args.eye = True
    reserve = args.journey or args.stage == 'reserve'
    out = Path(tempfile.mkdtemp(prefix='survival-route-', dir=args.out.resolve()))
    args.attempt.begin(out, 'reserve' if reserve else 'eye' if args.eye else 'route')
    print('Isolated survival host', out, flush=True)
    started = time.monotonic()
    with world(args, out) as bot:
        route = Route(bot, registry, args.blaze or args.eye, args.pearls or args.eye)
        route.start()
        route.mine()
        route.smelt(args.input_first)
        if route.blaze:
            from survival_wing import equip
            equip(route)
        if route.armed:
            from survival_stronghold import village, walk
            village(route)
            walk(route, (39, 67, -14))
        if reserve:
            # A first pearl can require several fights. Prepare spare shields
            # before facing the spawner using the same mine and workbench.
            from survival_supplies import branch, fell, forge
            fell(route)
            branch(route)
            forge(route)
            route.wait_for('IRON_INGOT', 1)
        else:
            route.gravel()
            route.portal()
            route.return_home(args.materials, args.fortress or route.blaze)
    result('clean shutdown after disconnect')
    from survival_stronghold import hashes
    (out / 'sha256.json').write_text(json.dumps(hashes(out / 'world'), indent=2) + '\n', encoding='utf8')
    route.audit(out, time.monotonic() - started, reserve, args.attempt)
    if args.journey or (args.stage and not reserve):
        out = (journey if args.journey else continue_route)(args, registry, out)
    if args.bundle:
        bundle(out)


if __name__ == '__main__':
    # Helpers import Route and FootingLost by module name. Use the same class
    # objects as the CLI even when this file is the interpreter's entry point.
    sys.modules.setdefault('survival_route_probe', sys.modules[__name__])
    main()
