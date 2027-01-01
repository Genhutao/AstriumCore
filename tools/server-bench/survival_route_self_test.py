#!/usr/bin/env python3
"""Offline checks for route planning, protocol decisions and attempt records.

Only synthetic packets and JSON records. No world, host or player is started.
"""
from __future__ import annotations

import json
import math
from pathlib import Path
import struct
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from functional_probe import vi
from survival_hunt import Encounter, fortress_path
from survival_route_probe import EMPTY, PLAYER, SEED, SPAWN, Route
from survival_stronghold import Attempt, check_history, drop_to
from survival_supplies import defend_path, repair_footing
from survival_wing import Guard


class RouteTest(unittest.TestCase):
    def setUp(self):
        self.sent = []
        self.r = Route.__new__(Route)
        self.r.bot = SimpleNamespace(packets=[], send=lambda p, b: self.sent.append((p, b)),
                                     error=None, pos=None)
        self.r.pos = (.5, 67., .5)
        self.r.chunks = {(0, 0): None}
        self.r.sword_hits = self.r.hot = self.r.entity_start = self.r.dimension = 0
        self.r.pocket = SimpleNamespace(refresh=lambda: None, slots={36: (1, 73, {3: 1})})

    def test_approach_preserves_actual_wing(self):
        for previous, wing in ((None, -48), (-47.5, 48), (48.5, -48)):
            self.r.pos = (-1.5, 65., 8.5)
            self.r.stops = [('blaze_rod', (previous, 65, 8))] if previous else []
            path = fortress_path(self.r)
            self.assertEqual((path[0], path[-1]), ((-2, 65, 8), (wing, 65, 8)))
            self.assertTrue(all(math.dist(a, b) == 1 for a, b in zip(path, path[1:])))
            self.r.pos = (wing + .5, 65., 8.5)
            self.assertEqual(fortress_path(self.r), path)

    @patch('time.sleep')
    def test_jump_and_low_ceiling(self, _):
        self.r.bot.wait_packet = lambda *args: (0x22, struct.pack('>iB', 28, 2), None)
        guard = SimpleNamespace(release=lambda: self.sent.append((0x28, b'')))
        for roof in (False, True):
            self.sent.clear()
            self.r.sword_hits = 0
            self.r.block = lambda pos: 'nether_bricks' if roof else 'air'
            fight = Encounter(self.r)
            fight.actors[28] = dict(type=14, x=.5, y=67., z=-2.)
            self.assertFalse(fight.swing(28, 1.55, jump_guard=guard))
            self.assertEqual(self.r.sword_hits, 1)
            packets = [p for p, _ in self.sent]
            if roof:
                self.assertEqual(packets, [0x28, 0x1f, 0x19])
                continue
            self.assertEqual(packets, [0x1e]*10 + [0x28, 0x19, 0x1d, 0x1d])
            pos = [(struct.unpack_from('>ddd', body), body[-1]) for p, body in self.sent if p in (0x1d, 0x1e)]
            self.assertEqual(pos[-1], (self.r.pos, 1))
            self.assertTrue(all(not flag for _, flag in pos[:-1]))
            self.assertTrue(all(a[0][1] > b[0][1] for a, b in zip(pos[5:], pos[6:])))
            self.assertAlmostEqual(max(p[1] for p, _ in pos), 68.252203, places=5)

    def test_incoming_fireballs(self):
        packets = self.r.bot.packets
        fight = Encounter(self.r)

        def ball(uid, distance, velocity, dy=0.):
            xyz = .5, 68.12 + dy, .5 + distance
            if uid not in fight.actors:
                packets.append((1, vi(uid) + bytes(16) + vi(52) + struct.pack('>ddd', *xyz) + bytes(5), 0))
            body = struct.pack('>ddddddffB', *xyz, 0, 0, velocity, 0., 0., 0)
            packets.append((0x23, vi(uid) + body, 0))
            fight.scan()

        ball(401, 10., -1.4, 8.)
        ball(402, 3., .3)
        ball(403, 4.5, 0.)
        self.assertEqual(fight.incoming(), (15., None))
        ball(401, 10., -1.4)
        ball(403, 4.5, -1.)
        self.assertEqual(fight.incoming(), (4.5, 403))
        guard = SimpleNamespace(r=self.r, encounter=fight, species=41, target=8,
                                other_threats=(), active=True, yaw=180.)
        fight.actors[8] = dict(x=.5, y=67., z=-1.5, type=41)
        Guard.face(guard, .5, .5)
        self.assertEqual(self.sent[-1][0], 0x1f)
        self.assertAlmostEqual(guard.yaw, 0.)
        ball(403, -2., -1.3)
        self.assertEqual(fight.incoming(), (10., 401))
        packets.append((0x4b, vi(1) + vi(401), 0))
        fight.scan()
        self.assertEqual(fight.incoming(), (15., None))

    @patch('time.sleep')
    @patch('survival_wing.Guard')
    def test_replan_before_crossing_changed_floor(self, guard, _):
        guard.return_value.active = False
        for obstacle in ('air', 'short_grass', 'water'):
            self.r.pos = (.5, 67., .5)
            self.sent.clear()
            self.r.block = lambda cell: (obstacle if cell == (1, 66, 0) else
                                         'stone' if cell[1] == 66 else 'air')
            self.assertEqual(defend_path(self.r, [(1, 67, 0), (2, 67, 0)]), 4)
            self.assertEqual(self.r.pos, (2.5, 67., .5))
            for _, body in self.sent:
                x, _, z = struct.unpack_from('>ddd', body)
                self.assertNotEqual((int(x), int(z)), (1, 0))

    @patch('time.sleep')
    def test_real_fall_after_crater(self, _):
        self.r.pos = (9.5, 89., -12.5)
        self.r.block = lambda p: 'stone' if p[1] == 82 else 'air'
        with self.assertRaises(AssertionError):
            drop_to(self.r, 83)
        self.assertFalse(self.sent)
        drop_to(self.r, 83, limit=12)
        self.assertEqual(self.r.pos, (9.5, 83., -12.5))
        y, velocity = 89., 0.
        for pid, body in self.sent:
            self.assertEqual(pid, 0x1d)
            x, feet, z, ground = struct.unpack('>dddB', body)
            velocity = (velocity + .08) * .98
            y = max(83., y - velocity)
            self.assertEqual((x, feet, z, ground), (9.5, y, -12.5, int(y == 83.)))

    def test_repair_consumes_each_step(self):
        blocks = {(0, 66, 0): 'stone', (1, 66, 0): 'water', (1, 67, 0): 'water'}
        self.r.block = lambda cell: blocks.get(cell, 'air')
        self.r.select = lambda _: None
        self.r.pocket.total = lambda _: 3 - sum(v == 'cobblestone' for v in blocks.values())
        self.r.wait_for = lambda key, count: self.assertEqual(self.r.pocket.total(key), count)

        def place(cell, kind, *, replace):
            self.assertIn(self.r.block(cell), replace)
            self.assertEqual(kind, 'cobblestone')
            blocks[cell] = kind

        def extend(dx, dz, kind, *, replace):
            x, y, z = map(math.floor, self.r.pos)
            place((x + dx, y - 1, z + dz), kind, replace=replace)

        self.r.place = place
        self.r.extend_edge = extend
        guard = SimpleNamespace(release=lambda: None)
        self.assertEqual(repair_footing(self.r, guard, (1, 68, 0)), (1, 68, 0))
        self.assertEqual(self.r.pocket.total('COBBLESTONE'), 1)
        self.r.pos = (1.5, 68., .5)
        self.assertEqual(repair_footing(self.r, guard, (2, 67, 0)), (2, 68, 0))
        self.assertEqual(self.r.pocket.total('COBBLESTONE'), 0)
        self.r.pos = (2.5, 68., .5)
        with self.assertRaises(AssertionError):
            repair_footing(self.r, guard, (3, 68, 0))

    def test_broken_shield_requires_real_inventory_decrement(self):
        guard = Guard.__new__(Guard)
        guard.r = self.r
        guard.active = True
        guard.wear = 300
        guard.shields = 2
        self.r.shield_uses = []
        self.r.pocket.slots = {45: EMPTY}
        self.r.pocket.total = lambda _: 2
        with self.assertRaises(AssertionError):
            guard.retire_if_broken()
        self.assertEqual(self.r.shield_uses, [])
        self.r.pocket.total = lambda _: 1
        guard.remove()
        self.assertFalse(guard.active)
        self.assertEqual(self.r.shield_uses, [(300, None)])
        self.assertEqual(self.sent, [])

    def test_attempts_do_not_relabel_restarts(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            args = SimpleNamespace(out=root, resume=None, journey=True, via_crystal=True)
            run = Attempt(args)
            row = dict(account=PLAYER, permission_level=0, seed=SEED, difficulty=2, spawn=SPAWN,
                       travel=[], saved_pos=SPAWN, items={}, mined={}, health=20, food=20,
                       blaze_kills=0, enderman_kills=0, elapsed_seconds=1., outgoing_play={'0x1d': 1})
            run.begin(root, 'reserve')
            run.write(root, row)
            past = root / 'history'
            past.mkdir()
            (root / 'results.json').rename(past / '1.json')
            checkpoint = SimpleNamespace(data=row)
            other = dict(row, elapsed_seconds=2.)
            run.begin(root, 'eye', checkpoint)
            run.write(root, other)
            run.report('complete')
            self.assertEqual(check_history(root, other), 2)
            for key, value in (('leg', 3), ('previous', None), ('id', '0'*32), ('origin', 'resume')):
                with self.assertRaises(AssertionError):
                    check_history(root, dict(other, attempt=dict(other['attempt'], **{key: value})))
            args.resume = past
            continuation = Attempt(args)
            continuation.begin(root, 'eye', checkpoint)
            continuation.write(root, other)
            continuation.report('failed', reason='test')
            self.assertEqual(check_history(root, other), 2)
            self.assertEqual(other['attempt']['origin'], 'resume')
            self.assertNotEqual(run.path, continuation.path)
            for attempt, end in ((run, 'complete'), (continuation, 'failed')):
                lines = attempt.path.read_text(encoding='utf8').splitlines()
                self.assertEqual(json.loads(lines[-1])['event'], end)


if __name__ == '__main__':
    unittest.main()
