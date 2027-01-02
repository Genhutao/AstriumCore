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
from survival_end import remaining_orbs
from survival_armor import expedition
from survival_cache import check_deposit, manifest
from survival_hunt import Encounter, fortress_path, next_on_trail, path_to
from survival_route_probe import EMPTY, PLAYER, SEED, SPAWN, Route
from survival_stronghold import (NATURAL_EYES, Attempt, check_history, descend, drop_to, eat,
                                 inventory_index, next_stage, received_cobble, required_frames,
                                 runtime_hashes, runtime_key, verify_attempt)
from survival_supplies import defend_path, repair_footing
from survival_trophy import excavation
from survival_wing import Guard, avoid_flank, exit_path, short_opening


class RouteTest(unittest.TestCase):
    def setUp(self):
        self.sent = []
        self.r = Route.__new__(Route)
        self.r.bot = SimpleNamespace(packets=[], send=lambda p, b: self.sent.append((p, b)),
                                     error=None, pos=None)
        self.r.pos = (.5, 67., .5)
        self.r.on_ground = True
        self.r.life_offset = 0
        self.r.chunks = {(0, 0): None}
        self.r.sword_hits = self.r.hot = self.r.entity_start = self.r.dimension = 0
        self.r.pocket = SimpleNamespace(refresh=lambda: None, slots={36: (1, 73, {3: 1})})

    def test_death_between_interactions_is_not_a_missing_block_or_drop(self):
        self.r.bot.packets.extend([(0x23, b'', 0), (0x66, b'', 0)])
        self.r.check_alive()
        self.assertEqual(self.r.life_offset, 2)
        self.r.bot.packets.append((0x42, b'', 0))
        with self.assertRaisesRegex(AssertionError, 'death before interaction'):
            self.r.dig((0, 66, 0), 'stone', 12)
        with self.assertRaisesRegex(AssertionError, 'death before interaction'):
            self.r.wait_for('COBBLESTONE', 1)

    def test_approach_preserves_actual_wing(self):
        for previous, wing in ((None, -48), (-47.5, 48), (48.5, -48)):
            self.r.pos = (-1.5, 65., 8.5)
            self.r.stops = [('blaze_rod', (previous, 65, 8))] if previous else []
            path = fortress_path(self.r)
            self.assertEqual((path[0], path[-1]), ((-2, 65, 8), (wing, 65, 8)))
            self.assertTrue(all(math.dist(a, b) == 1 for a, b in zip(path, path[1:])))
            self.r.pos = (wing + .5, 65., 8.5)
            self.assertEqual(fortress_path(self.r), path)

    def test_walk_around_a_damaged_return_step(self):
        r = self.r
        r.dimension = 1
        trail = [(2, 67, 0), (1, 67, 0), (0, 67, 0)]
        r.block = lambda p: ('lava' if p == (1, 66, 0) else 'basalt') if p[1] == 66 else 'air'
        self.assertEqual(next_on_trail(r, trail), (0, 67, 1))
        self.assertEqual(trail, [(2, 67, 0), (2, 67, 1), (1, 67, 1), (0, 67, 1), (0, 67, 0)])
        self.assertEqual(r.pos, (.5, 67., .5))
        r.block = lambda p: 'lava' if p[1] == 66 else 'air'
        with self.assertRaises(AssertionError):
            next_on_trail(r, trail)

    def test_armor_route_and_slot_mapping(self):
        data = dict(travel=[('supplies', ())], items={})
        checkpoint = SimpleNamespace(stage='reserve', data=data)
        self.assertEqual(next_stage(checkpoint), ('eye', None))
        self.assertEqual(next_stage(checkpoint, armor=True), ('iron', None))
        checkpoint.stage = 'iron'
        self.assertEqual(next_stage(checkpoint), ('armor', None))
        checkpoint.stage = 'armor'
        self.assertEqual(next_stage(checkpoint), ('eye', None))
        last = (40, 61, -19)
        for current in expedition():
            self.assertEqual(abs(current[0]-last[0])+abs(current[2]-last[2]), 1)
            self.assertLessEqual(abs(current[1]-last[1]), 1)
            last = current
        self.assertEqual(last, (40, 61, -19))
        for current in expedition(stock=True):
            self.assertEqual(abs(current[0]-last[0])+abs(current[2]-last[2]), 1)
            self.assertLessEqual(abs(current[1]-last[1]), 1)
            last = current
        self.assertEqual(last, (40, 61, -19))
        self.assertEqual(inventory_index(102, 'IRON_CHESTPLATE', 1), 6)
        self.assertEqual(inventory_index(101, 'IRON_LEGGINGS', 1), 7)
        self.assertEqual(inventory_index(0, 'STONE_PICKAXE', 1), 36)
        for args in ((102, 'IRON_LEGGINGS', 1), (101, 'IRON_LEGGINGS', 2),
                     (5, 'IRON_CHESTPLATE', 1), (100, 'COBBLESTONE', 1)):
            with self.assertRaises(AssertionError):
                inventory_index(*args)

    def test_reward_tracker_retires_only_the_visible_orb(self):
        initial = struct.pack('>ddd', 0., 88., 0.)
        moved = struct.pack('>ddd', -4.5, 64., 4.25)
        packets = [(1, vi(uid) + bytes(16) + vi(kind) + initial + bytes(5), 0)
                   for uid, kind in ((101, 49), (102, 49), (103, 71), (301, 49))]
        packets.extend(((0x7a, vi(101)+vi(1)+vi(1), 0), (0x4b, vi(1)+vi(102), 0),
                        (0x7b, vi(103)+moved+bytes(37), 0), (0x7b, vi(301)+moved+bytes(37), 0)))
        self.assertEqual(remaining_orbs(packets), {301: (-4.5, 64., 4.25)})
        packets.append((0x7b, vi(301)+initial+bytes(35)+b'\x08\x00', 0))
        with self.assertRaises(AssertionError):
            remaining_orbs(packets)

    def test_surrounded_at_the_blaze_cage(self):
        self.r.pos = (45.5, 67., 33.5)
        floor = {(46, 66, 33): 'nether_bricks', (44, 66, 33): 'nether_bricks'}
        self.r.block = lambda cell: floor.get(cell, 'air')
        mobs = {26: dict(type=14, x=45.8, y=67., z=34.7)}
        self.assertIsNone(avoid_flank(self.r, mobs))
        mobs[82] = dict(type=14, x=45.6, y=67., z=32.22)
        self.assertEqual(avoid_flank(self.r, mobs), (44, 67, 33))
        floor[(44, 67, 33)] = 'nether_brick_fence'
        self.assertEqual(avoid_flank(self.r, mobs), (46, 67, 33))
        floor[(46, 67, 33)] = 'fire'
        self.assertIsNone(avoid_flank(self.r, mobs))

    def test_opt_in_egg_and_low_food_branches(self):
        data = dict(travel=[('supplies', ()), ('farm', ())],
                    items=dict(ENDER_EYE=7, BLAZE_POWDER=2, CARROT=4))
        checkpoint = SimpleNamespace(stage='foray', data=data)
        self.assertEqual(next_stage(checkpoint), ('gather', 9))
        data['items']['CARROT'] = 3
        self.assertEqual(next_stage(checkpoint), ('harvest', None))
        data['travel'].append(('harvest', ()))
        self.assertEqual(next_stage(checkpoint), ('gather', 9))
        checkpoint.stage = 'dragon'
        self.assertEqual(next_stage(checkpoint), ('home', None))
        self.assertEqual(next_stage(checkpoint, take_egg=True), ('egg', None))
        checkpoint.stage = 'egg'
        self.assertEqual(next_stage(checkpoint), ('home', None))

    def test_resupply_uses_remaining_shield_life(self):
        data = dict(travel=[('supplies', ()), ('farm', ())],
                    items=dict(ENDER_EYE=5, BLAZE_POWDER=3, CARROT=4),
                    gear=[{'id': 'minecraft:shield', 'components': {'minecraft:damage': n}}
                          for n in (330, 316)])
        checkpoint = SimpleNamespace(stage='foray', data=data)
        self.assertEqual(next_stage(checkpoint), ('stock', None))
        data['gear'] += [{'id': 'minecraft:shield'}] * 3
        self.assertEqual(next_stage(checkpoint), ('gather', 7))
        data['gear'].clear()
        data['travel'].append(('stock', ()))
        checkpoint.stage = 'stock'
        self.assertEqual(next_stage(checkpoint), ('shields', None))
        checkpoint.stage = 'shields'
        self.assertEqual(next_stage(checkpoint), ('gather', 7))

    def test_store_surplus_before_inventory_fills(self):
        data = dict(travel=[('supplies', ()), ('farm', ())],
                    items=dict(ENDER_EYE=7, BLAZE_POWDER=2, CARROT=4))
        inventory = [{'Slot': i} for i in range(28)] + [{'Slot': 102}, {'Slot': 101}]
        checkpoint = SimpleNamespace(stage='gather', data=data, player={'Inventory': inventory})
        self.assertEqual(next_stage(checkpoint), ('gather', 9))
        inventory.append({'Slot': 28})
        self.assertEqual(next_stage(checkpoint), ('cache', None))
        inventory.pop()
        data['items']['ENDER_EYE'] = 10
        self.assertEqual(next_stage(checkpoint), ('cache', None))
        data['travel'].append(('cache', ()))
        checkpoint.stage = 'cache'
        self.assertEqual(next_stage(checkpoint), ('shaft', None))

    def test_bank_early_before_second_iron_mine_and_six_new_shields(self):
        data = dict(travel=[('supplies', ()), ('farm', ())],
                    items=dict(ENDER_EYE=3, BLAZE_POWDER=1, CARROT=6),
                    gear=[{'id': 'minecraft:shield', 'components': {'minecraft:damage': n}}
                          for n in (176, 218, 6, 158)])
        inventory = [{'Slot': i} for i in range(29)] + [{'Slot': 102}, {'Slot': 101}]
        cp = SimpleNamespace(stage='farm', data=data, player={'Inventory': inventory})
        self.assertEqual(next_stage(cp), ('cache', None))
        del inventory[25:29]
        self.assertEqual(next_stage(cp), ('cache', None))
        cp.stage = 'cache'
        data['travel'].append(('cache', ()))
        self.assertEqual(next_stage(cp), ('stock', None))
        cp.stage = 'stock'
        self.assertEqual(next_stage(cp), ('shields', None))

    def test_storage_matches_each_slot_and_worn_tool(self):
        banks = [dict(Slot=2, id='minecraft:wooden_pickaxe', count=1, components={'minecraft:damage': 14}),
                 dict(Slot=1, id='minecraft:gold_nugget', count=5),
                 dict(Slot=0, id='minecraft:quartz', count=1)]
        entries = manifest(banks)
        self.assertEqual(entries, [[0, 'QUARTZ', 1, 0], [1, 'GOLD_NUGGET', 5, 0], [2, 'WOODEN_PICKAXE', 1, 14]])
        before = dict(travel=[('farm', ())], mined=dict(oak_log=16),
                      items=dict(QUARTZ=1, GOLD_NUGGET=5, WOODEN_PICKAXE=1, OAK_PLANKS=6),
                      damage=dict(WOODEN_PICKAXE=14))
        after = dict(cache=entries, items=dict(OAK_PLANKS=22), mined=dict(oak_log=22))
        check_deposit(before, after)
        full = dict(before, items=dict(before['items'], WHEAT=3, BREAD=1))
        baked = dict(after, items=dict(after['items'], BREAD=2))
        check_deposit(full, baked)
        check_deposit(full, dict(after, items=dict(after['items'], BREAD=1), eaten=dict(BREAD=1)))
        for bad in (dict(BREAD=1), dict(BREAD=3), dict(WHEAT=1, BREAD=2)):
            with self.assertRaises(AssertionError):
                check_deposit(full, dict(after, items=dict(after['items'], **bad)))
        for bad in (dict(Slot=2), dict(Slot=27), dict(count=0), dict(count=65),
                    dict(components={'minecraft:damage': 14}), dict(id='minecraft:nether_star')):
            with self.assertRaises(AssertionError):
                manifest(banks[:-1] + [dict(banks[-1], **bad)])
        for bad in (dict(items=dict(OAK_PLANKS=22, QUARTZ=1)), dict(cache=entries[:-1]),
                    dict(cache=[[0, 'QUARTZ', 2, 0], *entries[1:]]),
                    dict(cache=entries[:-1] + [[2, 'WOODEN_PICKAXE', 1, 0]]),
                    dict(mined=dict(oak_log=21)), dict(items=dict(OAK_PLANKS=23))):
            with self.assertRaises(AssertionError):
                check_deposit(before, dict(after, **bad))

    def test_shield_stock_uses_chest_surplus_and_keeps_bench_materials(self):
        from survival_armor import check_stock_logs, stock_logs
        for cached, planks, sticks, logs, remaining in (
                (False, 6, 3, 9, 40), (False, 8, 5, 9, 44), (True, 22, 3, 5, 40),
                (True, 21, 3, 11, 63), (True, 20, 4, 5, 40), (True, 19, 4, 11, 63)):
            prior = dict(items=dict(OAK_PLANKS=planks, STICK=sticks), mined=dict(oak_log=16))
            if cached:
                prior['cache'] = [[0, 'WOODEN_PICKAXE', 1, 14]]
                prior['mined']['oak_log'] += 6
            expected = prior['mined']['oak_log'] + logs
            self.assertEqual(stock_logs(planks, sticks, cached), logs)
            self.assertGreaterEqual(remaining - 36, 4)
            items = dict(OAK_PLANKS=remaining, STICK=sticks - 2 + 4 * (sticks < 4))
            check_stock_logs(prior, dict(items=items, mined=dict(oak_log=expected)))
            for bad in (dict(items=items, mined=dict(oak_log=expected - 1)),
                        dict(items=dict(items, STICK=1), mined=dict(oak_log=expected)),
                        dict(items=dict(items, OAK_PLANKS=remaining + 1), mined=dict(oak_log=expected))):
                with self.assertRaises(AssertionError):
                    check_stock_logs(prior, bad)

    def test_release_matrix_counts_distinct_fresh_runs_on_one_build(self):
        from survival_route_matrix import RELEASES, summarize
        rows = [dict(release=r, protocol=p, run=i, trace=i, world=i, runtime='a', materials=False,
                     stock=dict(sessions=1, frames=10, chunks=5, movements=1))
                for i, (r, p) in enumerate(RELEASES.items())]
        summary = summarize(rows)
        self.assertEqual((summary['releases'], summary['protocols'], summary['totals']['frames']),
                         (35, 24, 350))
        with self.assertRaises(AssertionError):
            summarize(rows[:-1])
        for key in ('run', 'trace', 'world', 'release', 'runtime'):
            value = 'b' if key == 'runtime' else rows[-1][key]
            with self.assertRaises(AssertionError):
                summarize([dict(rows[0], **{key: value}), *rows[1:]])

    def test_survival_replay_rejects_bonus_inventory_and_operator_status(self):
        from survival_route_compat import SessionEvidence
        ids = dict(LOGIN=1, ENTITY_EVENT=2, PLAYER_COMBAT_KILL=3, CHANGE_DIFFICULTY=4, GAME_EVENT=5,
                   CONTAINER_SET_CONTENT=6, CONTAINER_SET_SLOT=7, LEVEL_CHUNK=8, LEVEL_CHUNK_WITH_LIGHT=8)
        player = struct.pack('>i', 42)
        for p in (755, 756, 764, 778):
            world = ['minecraft:overworld']
            session = SessionEvidence(SimpleNamespace(protocol=p, cb=ids))
            session.observe(1, player, world)
            initial = b'\0\0\x2e' + bytes(46) if p == 755 else b'\0\1\x2e' + bytes(47)
            with self.assertRaises(AssertionError):
                session.observe(6, initial[:-1] + b'\1', world)
            session = SessionEvidence(SimpleNamespace(protocol=p, cb=ids))
            session.observe(1, player, world)
            session.observe(6, initial, world)
            if p == 755:
                with self.assertRaises(AssertionError):
                    session.observe(7, b'\xff\xff\xff\1', world)
                session.observe(7, b'\xff\xff\xff\0', world)
            session.observe(2, player + b'\x18', world)
            session.observe(4, b'\2\0', world)
            session.observe(8, bytes(8), world)
            session.finish('O')
            for kind, body in ((2, player + b'\x19'), (3, b''), (4, b'\1\0'), (5, b'\3' + struct.pack('>f', 1))):
                with self.assertRaises(AssertionError):
                    session.observe(kind, body, world)
            with self.assertRaises(AssertionError):
                session.finish('N')

    def test_older_stack_readers_keep_damage_and_refuse_unmapped_tags(self):
        from survival_route_compat import Adapter, Payload
        reader = Adapter.__new__(Adapter)
        reader.reverse = dict(item={17: 845}, data_component_type={8: 3})
        canonical = b'\x01' + vi(845) + b'\x01\x00\x03' + vi(37)
        for version in range(755, 779):
            reader.protocol = version
            if version < 766:
                prefix = b'\1\x11\1\x0a' + (b'\0\0' if version < 764 else b'') + b'\3\0\6'
                valid = prefix + b'Damage' + struct.pack('>iB', 37, 0)
                extra = valid[:-1] + b'\3\0\6Damage' + struct.pack('>iB', 2, 0)
            else:
                valid = b'\1\x11\1\0\x08' + vi(37)
                extra = b'\1\x11\2\0\x08' + vi(37) + b'\x08' + vi(2)
            data = Payload(valid)
            self.assertEqual(reader.stack(data), canonical)
            data.finish()
            with self.assertRaises(AssertionError):
                reader.stack(Payload(extra))

    def test_teleport_reply_and_respawn_after_the_format_changes(self):
        from survival_route_compat import Client
        for version in (759, 761, 765, 766, 770, 774, 776, 777, 778):
            sent = []
            profile = SimpleNamespace(sb={'ACCEPT_TELEPORTATION': 0})
            adapter = SimpleNamespace(protocol=version, profile=profile, decode_chunk=None,
                                      serverbound={0: 'ACCEPT_TELEPORTATION'})
            client = Client(adapter, 1, Path('.'))
            client.applied_pose = (2.25, 68., -99., 90., -11.)
            client.wire = SimpleNamespace(send=lambda key, body: sent.append((key, body)))
            client.send_raw(b'\0' + vi(182))
            expected = struct.pack('>dddff', *client.applied_pose) if version >= 777 else b''
            self.assertEqual(sent, [(0, vi(182) + expected)])
            target = b'minecraft:the_nether'
            dimension = vi(len(target)) + target
            world = (dimension if version < 766 else b'\3') + dimension
            data = world + (b'\0' * 8 if version < 778 else b'')
            for mode in (0, 1, 3):
                self.assertEqual(client.read_respawn(data + bytes([mode])), (target.decode(), mode))

    def test_noise_dimension_settings_on_join_and_both_crossings(self):
        from functional_probe import mcstr
        from survival_route_compat import check_dimension
        nbt = b'\x0a\0\0\0'
        for p in range(755, 779):
            for join, nether in ((True, False), (False, True), (False, False)):
                world = 'minecraft:the_nether' if nether else 'minecraft:overworld'
                with self.subTest(version=p, join=join, world=world):
                    start = b''
                    if join:
                        start = bytes(5) + (b'\0\xff' if p < 764 else b'')
                        start += b'\1' + mcstr('minecraft:overworld')
                        start += nbt if p < 764 else b'\x14\4\4\0\1\0'
                    start += nbt if p <= 758 else mcstr(world) if p < 766 else vi(3 if nether else 0)
                    start += mcstr(world) + (bytes(8) if p < 778 else b'')
                    if join and p < 764:
                        start += b'\x14\4' + (b'\4' if p >= 757 else b'') + b'\0\1'
                    else:
                        start += b'\0\xff' if p < 777 else b'\0\1'
                    if p < 778:
                        start += b'\0'
                    middle = b'' if join or p >= 764 else b'\3' if p >= 761 else b'\1'
                    middle += b'\0' * ((p >= 759) + (p >= 763))
                    sea = vi(32 if nether else 63) if p >= 768 else b''
                    tail = (bytes((p >= 766) + (p >= 776)) if join else
                            b'\3' if p >= 764 else b'')
                    packet = start + b'\0' + middle + sea + tail
                    self.assertEqual(check_dimension(p, packet, join=join), world)
                    with self.assertRaisesRegex(AssertionError, 'advertised as flat'):
                        check_dimension(p, start + b'\1' + middle + sea + tail, join=join)
                    if sea:
                        for wrong in (-63, 63 if nether else 32):
                            with self.assertRaisesRegex(AssertionError, 'incorrect sea level'):
                                check_dimension(p, start + b'\0' + middle + vi(wrong) + tail, join=join)

    def test_trophy_uses_a_clear_shaft_and_keeps_off_the_exit(self):
        self.r.dimension = 2
        terrain = {(x, y, 0): 'end_stone' for x in range(6) for y in range(64, 67)}
        egg = 5, 67, 0
        terrain[egg] = 'dragon_egg'
        self.r.block = lambda cell: terrain.get(cell, 'air')
        cost, steps, face = excavation(self.r, egg)
        self.assertEqual((cost, steps[-1], face), (4, (4, 67, 0), 4))
        for cell, kind in (((5, 66, 0), 'bedrock'), ((4, 65, 0), 'cave_air'),
                           ((3, 67, 0), 'end_portal'), ((4, 69, 0), 'end_stone')):
            with patch.dict(terrain, {cell: kind}):
                self.assertIsNone(excavation(self.r, egg))

    def test_trophy_cannot_appear_on_the_return_leg(self):
        frames = [['frame', list(p)] for p in required_frames().values() if p not in NATURAL_EYES]
        row = dict(stage='dragon', account=PLAYER, permission_level=0, seed=SEED, difficulty=2, spawn=SPAWN,
                   travel=frames, items={'COBBLESTONE': 3}, mined={}, health=20, food=20,
                   blaze_kills=0, enderman_kills=0, elapsed_seconds=1., outgoing_play={'0x1d': 1})
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            past = root / 'history'
            past.mkdir()
            (past / '1.json').write_text(json.dumps(row), encoding='utf8')
            collected = dict(row, stage='egg', elapsed_seconds=2., items={'DRAGON_EGG': 1, 'TORCH': 1, 'END_STONE': 2},
                             mined={'wall_torch': 1, 'torch': 1, 'end_stone': 4},
                             travel=frames+[['egg', [1.5, 65, -2.5]]])
            home = dict(collected, stage='home', elapsed_seconds=3.)
            with self.assertRaises(AssertionError):
                check_history(root, home)
            self.assertEqual(check_history(root, collected), 2)
            with self.assertRaises(AssertionError):
                check_history(root, dict(collected, mined={'end_stone': 4}))
            with self.assertRaises(AssertionError):
                check_history(root, dict(collected, items=dict(collected['items'], COBBLESTONE=1)))
            (past / '2.json').write_text(json.dumps(collected), encoding='utf8')
            self.assertEqual(check_history(root, home), 3)
            with self.assertRaises(AssertionError):
                check_history(root, dict(home, items={}))

    def test_planner_requires_a_block_for_each_rise_and_jump_headroom(self):
        terrain = {(0, 66, 0): 'stone', (1, 69, 0): 'dirt', (2, 71, 0): 'grass_block'}
        self.r.block = lambda p: terrain.get(p, 'air')
        goal = (2.5, 72., .5)
        self.assertIsNone(path_to(self.r, goal, .01))
        self.assertIsNone(path_to(self.r, goal, .01, climb=2))
        self.assertEqual(path_to(self.r, goal, .01, climb=3), [(1, 70, 0), (2, 72, 0)])
        for obstruction in ('spruce_leaves', 'water'):
            terrain[0, 71, 0] = obstruction
            self.assertIsNone(path_to(self.r, goal, .01, climb=5))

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

    def test_staggered_blaze_volleys_leave_short_grounded_windows(self):
        fight = Encounter(self.r)
        x, y, z = self.r.pos
        fight.actors = {20: dict(type=14, x=x + 2, y=y, z=z, charged=3.)}
        self.assertFalse(short_opening(fight, 6.))
        self.assertTrue(short_opening(fight, 7.))
        ball = fight.actors[31] = dict(type=118, x=x + 2, y=y + 1, z=z)
        self.assertFalse(short_opening(fight, 7.))
        ball['velocity'] = (-.28, 0., 0.)
        self.assertFalse(short_opening(fight, 7.))
        ball['velocity'] = (.28, 0., 0.)
        self.assertTrue(short_opening(fight, 7.))

    def test_fortress_exit_avoids_a_burning_aisle_and_melee(self):
        self.r.pos = (.5, 67., 3.5)
        self.r.chunks = {(0, 0): None}
        tiles = {(x, 66, z): 'nether_bricks' for x in range(8) for z in range(7)}
        self.r.block = lambda cell: tiles.get(cell, 'air')
        target = (7, 67, 3)
        fast = exit_path(self.r, {}, target)
        self.assertEqual(len(fast), 7)
        self.assertEqual(fast[-1], target)
        tiles[3, 67, 3] = 'fire'
        tiles[3, 67, 2] = 'spawner'
        tiles[3, 66, 4] = 'soul_sand'
        safer = exit_path(self.r, {1: dict(type=14, x=3.5, y=67., z=3.5)}, target)
        self.assertEqual(safer[-1], target)
        for x, y, z in safer:
            self.assertEqual(tiles[x, y - 1, z], 'nether_bricks')
            self.assertGreaterEqual(math.hypot(x - 3, z - 3), 2)
        for z in range(7):
            tiles[4, 68, z] = 'nether_bricks'
        self.assertIsNone(exit_path(self.r, {}, target))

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

    @patch('survival_hunt.time.monotonic')
    def test_enderman_counterattack_window(self, clock):
        clock.return_value = 10.
        fight = Encounter(self.r)
        fight.actors[37] = dict(type=41, x=.5, y=67., z=2.)
        wear = 24
        guard = SimpleNamespace(target=37, active=True, damage=lambda: wear)
        self.assertFalse(fight.counter_opening(37, guard))
        wear += 8
        clock.return_value += .05
        self.assertTrue(fight.counter_opening(37, guard))
        self.assertFalse(fight.counter_opening(37, guard))
        wear += 8
        clock.return_value += .11
        self.assertFalse(fight.counter_opening(37, guard))
        fight.actors[38] = dict(type=41, x=3., y=67., z=2.)
        wear += 8
        clock.return_value += .04
        self.assertFalse(fight.counter_opening(37, guard))

    def test_nearby_blazes_take_priority_over_distant_observers(self):
        fight = Encounter(self.r)
        guard = SimpleNamespace(r=self.r, encounter=fight, species=14, target=None,
                                other_threats=(), active=True, yaw=180.)
        fight.actors[1] = dict(type=14, x=.5, y=67., z=1.5)
        fight.actors[2] = dict(type=14, x=2., y=67., z=.5)
        fight.actors[3] = dict(type=14, x=-7., y=67., z=-4.5)
        Guard.face(guard, .5, .5)
        self.assertAlmostEqual(guard.yaw, -45.)
        self.r.on_ground = False
        fight.actors[4] = dict(type=118, x=.5, y=68., z=-2.)
        Guard.face(guard, .5, .5)
        self.assertAlmostEqual(abs(guard.yaw), 180.)
        self.assertEqual(self.sent[-1][1][-1], 0)

    @patch('survival_wing.time.monotonic')
    def test_return_to_portal_keeps_shield_available_for_late_volleys(self, clock):
        clock.return_value = 200.
        r = self.r
        guard = Guard.__new__(Guard)
        guard.r, guard.encounter = r, Encounter(r)
        raised = []
        guard.raise_shield = lambda: raised.append(True)
        guard.release = lambda: raised.append(False)
        r.block = lambda _: 'air'
        steps = []
        r.step = lambda *p, guarded=None: steps.append((p, guarded))
        guard.retreat(0, 67, 1)
        self.assertEqual(steps[-1][1], None)
        # A second blaze behind us charges as we retreat down the lane.
        guard.encounter.actors[9] = dict(type=14, x=-23., y=67., z=.5)
        r.bot.packets.append((0x61, vi(9) + b'\x10\0\x01\xff', 0))
        guard.retreat(0, 67, 2)
        clock.return_value += 2.01
        guard.retreat(0, 67, 3)
        self.assertEqual(steps[-1][1], guard.face)
        r.bot.packets.append((0x61, vi(9) + b'\x10\0\0\xff', 0))
        guard.retreat(0, 67, 4)
        self.assertEqual(raised, [False, False, True, False])
        guard.encounter.actors[17] = dict(type=118, x=-8., y=67., z=.5)
        r.descend_bridge(guard)
        lane = steps[4:]
        self.assertTrue(all(cb == guard.face for _, cb in lane))
        self.assertEqual((len(lane), lane[0][0], lane[-1][0]), (36, (-2, 65, 7), (0, 40, -18)))

    def test_enderman_lure_requires_unobstructed_view_and_both_flags(self):
        for blocked, stared in ((True, True), (False, False), (False, True)):
            self.sent.clear()
            self.r.bot.packets.clear()
            self.r.chunks[0, 1] = None
            self.r.block = lambda pos: 'stone' if blocked and pos[2] == 7 else 'air'
            fight = Encounter(self.r)
            fight.actors[31] = dict(type=41, x=.5, y=67., z=22.5)
            guard = SimpleNamespace(raise_shield=lambda: None, release=lambda: None,
                                    face=lambda x, z: fight.scan())

            def tick(_):
                if len(self.sent) == 5 and not self.r.bot.packets:
                    body = vi(31) + bytes((17, 8, 1, 18, 8, int(stared), 255))
                    self.r.bot.packets.append((0x61, body, 0))
                    body = vi(31) + struct.pack('>ddddddffB', .5, 67., 2.5, 0, 0, 0, 0., 0., 0)
                    self.r.bot.packets.append((0x23, body, 0))

            with patch('time.sleep', side_effect=tick):
                self.assertEqual(fight.lure(31, guard), not blocked and stared)
            self.assertEqual(len(self.sent), 0 if blocked else 5)
            for pid, body in self.sent:
                yaw, pitch, ground = struct.unpack('>ffB', body)
                self.assertEqual((pid, yaw, ground), (0x1f, 0., 1))
                self.assertAlmostEqual(pitch, -math.degrees(math.atan2(.93, 22)), 5)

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

    def test_runtime_digest_changes_with_content_and_relative_path(self):
        with tempfile.TemporaryDirectory() as tmp:
            def fixture(parent):
                classes, demo = parent / 'rt', parent / 'demo'
                classes.mkdir(parents=True)
                demo.mkdir()
                exe = parent / 'host.exe'
                exe.write_bytes(b'host')
                (parent / 'mcchajian_bridge.dll').write_bytes(b'bridge')
                (classes / 'block.bin').write_bytes(b'registry')
                (demo / 'Demo.class').write_bytes(b'fixture')
                return SimpleNamespace(host=exe, classes=classes, demo=demo)

            a, b = (fixture(Path(tmp) / x) for x in ('a', 'b'))
            original = runtime_hashes(a)
            self.assertEqual(runtime_hashes(b), original)
            self.assertIsNone(runtime_key({}))
            self.assertEqual(len(runtime_key(dict(runtime=original))), 64)
            b.host.write_bytes(b'host2')
            self.assertNotEqual(runtime_hashes(b)['host'], original['host'])
            (b.classes / 'block.bin').rename(b.classes / 'renamed.bin')
            self.assertNotEqual(runtime_hashes(b)['classes'], original['classes'])
            with self.assertRaises(AssertionError):
                runtime_key(dict(runtime=dict(original, demo='not-a-hash')))

    def test_attempts_do_not_relabel_restarts(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            args = SimpleNamespace(out=root, resume=None, journey=True, via_crystal=True)
            runtime = {group: 'a' * 64 for group in ('host', 'bridge', 'classes', 'demo')}
            run = Attempt(args, runtime=runtime)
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
            with self.assertRaisesRegex(AssertionError, 'runtime changed'):
                check_history(root, dict(other, runtime=dict(runtime, classes='b' * 64)))
            for key, value in (('leg', 3), ('previous', None), ('id', '0'*32), ('origin', 'resume')):
                with self.assertRaises(AssertionError):
                    check_history(root, dict(other, attempt=dict(other['attempt'], **{key: value})))
            args.resume = past
            continuation = Attempt(args, runtime=dict(runtime, host='b' * 64))
            continuation.begin(root, 'eye', checkpoint)
            continuation.write(root, other)
            continuation.report('failed', reason='test')
            self.assertEqual(check_history(root, other), 2)
            self.assertEqual(other['attempt']['origin'], 'resume')
            self.assertNotEqual(runtime_key(row), runtime_key(other))
            self.assertNotEqual(run.path, continuation.path)
            for attempt, end in ((run, 'complete'), (continuation, 'failed')):
                lines = attempt.path.read_text(encoding='utf8').splitlines()
                self.assertEqual(json.loads(lines[-1])['event'], end)

    @patch('survival_stronghold.verify')
    def test_attempt_journal_is_distinct_from_the_last_saved_leg(self, verify):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory).resolve()
            out = base / 'survival-reserve-check'
            out.mkdir()
            args = SimpleNamespace(out=base, resume=None, journey=False, via_crystal=False)
            log = Attempt(args)
            log.begin(out, 'reserve')
            self.assertEqual(verify_attempt(log.path), 4)
            verify.assert_not_called()
            row = dict(stage='reserve', health=20., food=20, items={}, saved_pos=list(SPAWN))
            log.write(out, row)
            verify.return_value = row
            self.assertEqual(verify_attempt(log.path), 4)
            verify.assert_called_once_with(out, quiet=True)
            log.report('complete')
            self.assertEqual(verify_attempt(log.path), 0)
            events = [json.loads(line) for line in log.path.read_text(encoding='utf8').splitlines()]

            def replay(*rows):
                log.path.write_text(''.join(json.dumps(r) + '\n' for r in rows), encoding='utf8')
                return verify_attempt(log.path)

            start, begin, saved, complete = events
            runtime = {name: '1' * 64 for name in ('host', 'bridge', 'classes', 'demo')}
            with self.assertRaisesRegex(AssertionError, 'journal runtime differs'):
                replay(dict(start, runtime=runtime), begin, saved, complete)
            failed = dict(complete, event='failed', reason='AssertionError', detail='defeated')
            self.assertEqual(replay(start, begin, failed), 3)
            for bad in ((start, begin, complete), (start, begin, saved, failed, complete),
                        (start, dict(begin, eyes=1), saved, complete),
                        (start, begin, dict(saved, digest='a' * 64), complete),
                        (start, begin, dict(saved, health=19), complete),
                        (dict(start, journey=True), begin, saved, complete),
                        (start, dict(begin, directory='../other'), dict(saved, directory='../other'))):
                with self.assertRaises(AssertionError):
                    replay(*bad)

    @patch('survival_stronghold.SHAFT', (22, -27, -43))
    @patch('survival_stronghold.time.sleep', return_value=None)
    @patch('survival_supplies.clear_worksite')
    def test_shaft_reuses_a_mined_bridge_over_an_open_crater(self, defend, _):
        r = self.r
        r.pos, r.stops = (22.5, -27., -42.5), []
        column = {-28: 'cobblestone', -31: 'dirt', -32: 'chiseled_stone_bricks', -36: 'stone_bricks'}
        r.block = lambda cell: column.get(cell[1], 'air') if cell[0] == 22 else 'stone'
        inventory = dict(COBBLESTONE=8, COBBLED_DEEPSLATE=0, SHIELD=1, DIRT=2)
        r.pocket.total = inventory.__getitem__
        r.pocket.slots[36][2][3] = 0
        def pick_slot(key, wear):
            self.assertEqual((key, wear), ('STONE_PICKAXE', r.pocket.slots[36][2][3]))
            return 36

        r.pocket.slot = pick_slot
        r.select = lambda key=None: setattr(r, 'hot', 1 if key else 2)
        r.interact = lambda support, face: (support, face)
        r.wait_for = lambda key, n: self.assertEqual(inventory[key], n)

        def dig(cell, name, ticks):
            self.assertEqual(column.pop(cell[1]), name)
            self.assertEqual(r.hot == 0, name != 'dirt')
            if r.hot == 0:
                r.pocket.slots[36][2][3] += 1
            if name == 'cobblestone':
                inventory['COBBLESTONE'] += 1
            if name == 'dirt':
                inventory['DIRT'] += 1

        def seal(_, roof, blocks):
            column[roof[1]] = blocks[0]
            inventory['DIRT'] -= 1

        visits = []
        defend.side_effect = lambda route, minimum: visits.append(route.pos[1])
        r.dig, r.update = dig, seal
        descend(r)
        self.assertEqual(visits, [-27., -30.])
        self.assertEqual((column[-28], inventory['COBBLESTONE']), ('dirt', 9))
        self.assertEqual((r.pos[1], r.pocket.slots[36][2][3]), (-35., 2))

    @patch('survival_stronghold.item', return_value=35)
    def test_shaft_salvage_requires_real_pickups(self, _):
        bot = self.r.bot
        bot.entity_id = 1
        for uid, material in ((123, 35), (124, 28), (128, 35)):
            bot.packets.extend(((1, vi(uid) + bytes(16) + vi(71), 0),
                                (0x61, vi(uid) + bytes([8, 7, 3, material, 0, 0, 255]), 0)))
        for uid, who in ((123, 1), (124, 1), (128, 2), (123, 1)):
            bot.packets.append((0x7a, vi(uid) + vi(who) + vi(1), 0))
        self.assertEqual(received_cobble(bot, 0), 2)
        self.assertEqual(received_cobble(bot, 7), 1)
        bot.packets.append((0x7a, vi(123) + vi(1) + vi(3), 0))
        with self.assertRaises(AssertionError):
            received_cobble(bot, 0)

    @patch('survival_stronghold.health', return_value=(20., 19))
    def test_save_food_when_uninjured(self, _):
        self.r.pocket.total = lambda _: 4
        eat(self.r, target=19)
        self.assertEqual(self.sent, [])


if __name__ == '__main__':
    unittest.main()
