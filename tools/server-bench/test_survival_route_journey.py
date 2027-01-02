"""Offline tests for multi-session survival. No stock JAR, host or world needed."""

import json
from pathlib import Path
import struct
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from dragon_battle_probe import TITLE, TITLE_NBT
from functional_probe import pack_block_pos, vi
from mob_probe import parse_add_entity, parse_remove, parse_sync_position
from survival_armor import guard_mine, starting_wear
from survival_end import orb_route, remaining_orbs
from survival_hunt import Encounter
from survival_route_compat import Adapter, itinerary
from survival_route_entities import EntityPackets
from survival_route_legacy import LegacyAdapter, LegacyClient
from survival_route_metrics import REPORT, TICKS, tick_summary, validate
from survival_route_probe import Route
from survival_route_report import CombatEvidence, PickEvidence, audit, check_link
from survival_supplies import worksite_targets
from survival_wing import Guard, hall_targets, lane_targets, lane_hunt
from viaproxy import encode_string


def codec(p):
    a = Adapter.__new__(Adapter)
    a.protocol = p
    a.reverse = {'item': {15: 28}, 'entity_type': {11: 43}}
    a.core = SimpleNamespace(cb={'BOSS_EVENT': 9})
    return EntityPackets(a)


class JourneyPackets(unittest.TestCase):
    def test_first_leg_and_returns(self):
        self.assertEqual(itinerary('reserve', None), 'O')
        self.assertEqual(itinerary('wing', 'eye'), 'ON')
        self.assertEqual(itinerary('foray', 'wing'), 'NO')
        self.assertEqual(itinerary('foray', 'stock'), 'ONO')
        self.assertEqual(itinerary('end', 'frame'), 'OE')
        self.assertEqual(itinerary('dragon', 'perch'), 'E')
        self.assertEqual(itinerary('home', 'egg'), 'EO')
        with self.assertRaises(AssertionError):
            itinerary('unknown', 'reserve')

    def test_linked_journals_require_exact_runtime_objectives_and_last_save(self):
        start = dict(journey=True, via_crystal=True, armor=True, take_egg=True, input_first=True,
                     runtime={k: 'a' * 64 for k in ('host', 'bridge', 'classes', 'demo')})
        state = dict(pos=[11, 64, -9], health=15., food=17, eyes=3)
        last = dict(state, directory='survival-cache-123', digest='0' * 64)
        resumed = dict(start, origin='resume', source=last['directory'], input_first=False)
        first = dict(state, event='begin', previous=last['digest'])
        check_link(last, [resumed, first], start)
        for change in ({'source': 'unrelated'}, {'armor': False},
                       {'runtime': dict(start['runtime'], host='f' * 64)}):
            with self.assertRaises(AssertionError):
                check_link(last, [dict(resumed, **change), first], start)
        for change in ({'previous': 'f' * 64}, {'eyes': 5}, {'health': 20.}):
            with self.assertRaises(AssertionError):
                check_link(last, [resumed, dict(first, **change)], start)

    def test_interrupted_requires_explicit_permission_and_unfinished_leg(self):
        with tempfile.TemporaryDirectory() as folder, patch('survival_route_report.verify_attempt') as verify:
            root = Path(folder)
            first, resumed = root / 'one.jsonl', root / 'two.jsonl'
            start = dict(event='start', origin='fresh', id='one', source=None, journey=True,
                         runtime={k: 'a' * 64 for k in ('host', 'bridge', 'classes', 'demo')})
            state = dict(pos=[39.5, 67, -13.5], health=20., food=19, eyes=5)
            save = dict(state, event='saved', directory='supply', stage='stock', digest='b' * 64)
            begin = dict(state, event='begin', stage='shields', previous=save['digest'], leg=2)
            (root / 'supply').mkdir()
            data = dict(items={'ENDER_EYE': 5}, blaze_kills=4, enderman_kills=10, health=20.)
            (root / 'supply' / 'results.json').write_text(json.dumps(data), encoding='utf8')
            next_start = dict(start, id='two', origin='resume', source='supply')
            resumed.write_text('\n'.join(map(json.dumps, (next_start, dict(begin, leg=1)))), encoding='utf8')
            original = '\n'.join(map(json.dumps, (start, save, begin)))
            first.write_text(original, encoding='utf8')
            verify.return_value = 4
            with self.assertRaises(AssertionError):
                audit(resumed, previous=[first])
            with self.assertRaises(AssertionError):
                audit(resumed, allow_interrupted=True)
            report, status = audit(resumed, previous=[first], allow_interrupted=True)
            self.assertEqual(status, 4)
            self.assertEqual(report['origin'], 'resume')
            self.assertEqual(report['stages'], ['stock'])
            self.assertEqual(report['attempts'][0]['unfinished']['stage'], 'shields')
            self.assertEqual(report['attempts'][0]['status'], 'open')
            self.assertEqual(first.read_text(encoding='utf8'), original)
            with patch('survival_route_report.summarize_cpu',
                       side_effect=lambda _: first.write_text(original + '\n', encoding='utf8')):
                with self.assertRaisesRegex(AssertionError, 'earlier journal changed'):
                    audit(resumed, previous=[first], allow_interrupted=True)
            first.write_text('\n'.join(map(json.dumps, (start, save))), encoding='utf8')
            for prior in (0, 4):
                verify.side_effect = [prior, 4]
                with self.assertRaisesRegex(AssertionError, 'expected a failed attempt'):
                    audit(resumed, previous=[first], allow_interrupted=True)

    def test_furnace_high_ground_blocks_melee_but_permits_shielding_archer(self):
        encounter = Encounter.__new__(Encounter)
        encounter.r = SimpleNamespace(pos=(39.5, 67., -13.5))
        encounter.actors = {17: dict(type=115, x=28.55, y=74., z=-11.09),
                            4: dict(type=150, x=37., y=70., z=-14.)}
        melee, block = worksite_targets(encounter)
        self.assertIsNone(melee[1])
        self.assertEqual(block[1], 17)
        encounter.actors[4]['y'] = 67.
        self.assertEqual([uid for _, uid in worksite_targets(encounter)], [4, 4])
        encounter.actors[7] = dict(type=32, x=38., y=69., z=-12.)
        self.assertEqual([uid for _, uid in worksite_targets(encounter)], [7, 7])

    def test_recorded_attack_needs_death_and_removal_in_one_spawn_lifetime(self):
        a = codec(755).adapter
        a.reverse['entity_type'][8] = 41
        a.profile = SimpleNamespace(sb={'INTERACT': 17})
        a.clientbound = {1: 'ADD_MOB', 2: 'ENTITY_EVENT', 3: 'REMOVE_ENTITY', 4: 'RESPAWN'}
        opening = vi(129) + bytes(16) + vi(8) + bytes(33)
        confirmed = {'blaze_kills': 5, 'enderman_kills': 3, 'stage': 'gather'}
        prior = dict(confirmed, enderman_kills=2)
        for interruption in ('hurt', 'spawn', 'dimension', 'absent', 'none'):
            proof = CombatEvidence(a)
            proof.received(1, opening)
            proof.sent(17, vi(129) + b'\1\0')
            if interruption == 'hurt':
                proof.received(2, struct.pack('>iB', 129, 2))
            elif interruption == 'spawn':
                proof.received(1, opening)
            elif interruption == 'dimension':
                proof.received(4, b'')
            proof.received(2, struct.pack('>iB', 129, 3))
            if interruption != 'absent':
                proof.received(3, vi(129))
            if interruption == 'none':
                self.assertEqual(proof.finish(confirmed, prior)['kills'], {'enderman': 1})
            else:
                with self.assertRaisesRegex(AssertionError, 'kill counter'):
                    proof.finish(confirmed, prior)

    def test_replay_requires_a_velocity_pair_and_valid_interactions(self):
        a = codec(778).adapter
        a.profile = SimpleNamespace(sb={'ATTACK': 17})
        a.clientbound = {2: 'ENTITY_POSITION_SYNC', 3: 'SET_ENTITY_MOTION'}
        proof = CombatEvidence(a)
        data = dict(blaze_kills=0, enderman_kills=0, stage='armor')
        proof.received(2, vi(200) + vi(0) + bytes(37))
        with self.assertRaisesRegex(AssertionError, 'matching velocity'):
            proof.finish(data, {})
        proof.received(3, vi(200) + b'\0')
        self.assertEqual(proof.finish(data, {})['attacks'], {})
        a.profile.sb = {'INTERACT': 12}
        with self.assertRaisesRegex(AssertionError, 'interaction mode'):
            CombatEvidence(a).sent(12, vi(200) + b'\0\0')

    def test_boss_bar_and_real_head_mapping_in_both_directions(self):
        for protocol in (767, 778):
            a = codec(protocol).adapter
            legacy = protocol == 767
            a.profile = SimpleNamespace(sb={('INTERACT' if legacy else 'ATTACK'): 17})
            a.clientbound = {1: 'ADD_ENTITY', 2: 'SET_ENTITY_DATA', 3: 'BOSS_EVENT'}
            proof = CombatEvidence(a)
            root = vi(191)
            proof.received(1, root + bytes(16) + vi(11) + bytes(24 + (10 if legacy else 5)))
            proof.received(2, root + b'\x09\x03' + struct.pack('>f', 200.) + b'\xff')
            bar = bytes(range(16))
            proof.received(3, bar + b'\0' + TITLE_NBT + struct.pack('>fBBB', 1., 0, 0, 6))
            proof.sent(17, root + b'\1\0' if legacy else vi(192))
            proof.received(2, root + b'\x09\x03' + struct.pack('>f', 0.) + b'\xff')
            proof.received(3, bar + b'\1')
            data = dict(stage='dragon', blaze_kills=0, enderman_kills=0,
                        battle=dict(hits=1, damage=200., healed=0.))
            self.assertEqual(proof.finish(data, {})['health'], [200., 0.])
            data['battle']['hits'] += 1
            with self.assertRaisesRegex(AssertionError, 'dragon hits'):
                proof.finish(data, {})

    def test_ghast_approaching_the_tenth_step_gets_one_reachable_attack(self):
        # Recorded approach on a 774 staircase. No long-range swings or
        # duplicated attacks if the same pose spans several polling intervals.
        fight = Encounter.__new__(Encounter)
        fight.r = SimpleNamespace(pos=(-1.5, 50., -9.5))
        sent = []
        fight.bot = SimpleNamespace(send=lambda pid, body: sent.append((pid, body)))
        samples = iter([(-30.7, 50.45, -2.18), (-5.29, 51.02, -9.),
                        (-3.85, 51.05, -9.39), (-3.85, 51.05, -9.39)])
        ball = dict(type=52, velocity=(1.45, .03, -.39))
        fight.actors = {129: ball}
        def scan():
            frame = next(samples, None)
            if not frame:
                fight.actors.clear()
                return
            self.assertFalse(sent and frame[0] < -4.)
            ball.update(zip(('x', 'y', 'z'), frame))
        fight.scan = scan
        with patch('survival_hunt.time.sleep'):
            fight.defend_bridge()
        self.assertEqual([p for p, _ in sent], [0x1f, 0x19])
        self.assertEqual(sent[-1][1], vi(129) + b'\1\0')
        fight.actors = {130: dict(ball, type=118, attempted=False)}
        fight.strike_fireball(130, 1.)
        self.assertEqual(len(sent), 2)

    def test_ghast_attack_uses_hitbox_reach_and_releases_in_the_same_tick(self):
        fight = Encounter.__new__(Encounter)
        sent = []
        fight.r = SimpleNamespace(pos=(.5, 65., .5), next_seq=lambda: 9)
        fight.r.bot = fight.bot = SimpleNamespace(
            player_action=lambda *args: sent.append(('release', args)),
            send=lambda pid, body: sent.append((pid, body)))
        guard = Guard.__new__(Guard)
        guard.active, guard.r = True, fight.r
        ball = dict(type=52, x=4.001, y=66.12, z=.5)
        fight.actors = {62: ball}
        with patch('survival_wing.time.sleep', side_effect=AssertionError('late swing')):
            fight.strike_fireball(62, 3.501, guard)
            self.assertTrue(guard.active)
            self.assertFalse(sent)
            ball['x'] = 3.99
            fight.strike_fireball(62, 3.49, guard)
            fight.strike_fireball(62, 3.49, guard)
        self.assertFalse(guard.active)
        self.assertEqual([event for event, _ in sent], ['release', 0x1f, 0x19])
        self.assertEqual(sent[0][1], (5, 0, 0, 0, 0, 9))

    def test_guard_covers_two_blaze_balls_in_the_same_tick(self):
        # 774 foray hit with projectiles at bearings -177 and +87.
        # Facing the nearest alone exposed the player to the second one.
        import math
        fire = Encounter.__new__(Encounter)
        sent = []
        fire.r = SimpleNamespace(pos=(49.5, 67., 30.5), on_ground=True,
                                 bot=SimpleNamespace(send=lambda *packet: sent.append(packet)))
        fire.scan = lambda: None
        fire.actors = {}
        for uid, degrees, distance in ((46, -177, 1.), (45, 87, 1.2), (50, 78, 2.2)):
            x, z = -math.sin(math.radians(degrees)), math.cos(math.radians(degrees))
            fire.actors[uid] = dict(x=49.5 + x*distance, z=30.5 + z*distance, y=68.5,
                                    type=118, velocity=(-x, 0., -z))
        guard = SimpleNamespace(r=fire.r, encounter=fire, species=14, target=None,
                                active=True, yaw=-177., other_threats=())
        Guard.face(guard, 49.5, 30.5)
        self.assertEqual([packet for packet, body in sent], [0x1f])
        for angle in (-177, 87, 78):
            self.assertLess(abs(math.remainder(guard.yaw - angle, 360.)), 55.)

    def test_blaze_volleys_during_ender_pearl_hunt(self):
        fight = Encounter.__new__(Encounter)
        fight.r = SimpleNamespace(pos=(-19.5, 38., -18.5))
        fight.actors = {7: dict(type=14, x=-13., y=38., z=-18., charged=100.)}
        fight.last_volley = 0.
        with patch('survival_hunt.time.monotonic', return_value=101.):
            self.assertIsNone(fight.blaze_threat())
            self.assertEqual(fight.blaze_threat(eating=True), 7)
        with patch('survival_hunt.time.monotonic', return_value=102.5):
            self.assertEqual(fight.blaze_threat(), 7)
        with patch('survival_hunt.time.monotonic', return_value=104.):
            self.assertIsNone(fight.blaze_threat())
            ball = dict(type=118, x=-13., y=39., z=-18., velocity=(-1., 0., 0.))
            fight.actors[18] = ball
            self.assertEqual(fight.blaze_threat(), 18)
            ball['velocity'] = (1., 0., 0.)
            self.assertIsNone(fight.blaze_threat())

    def test_head_over_a_two_block_ledge_requires_no_second_threat(self):
        guard = SimpleNamespace(active=True, target=39)
        fight = Encounter(SimpleNamespace(bot=None, entity_start=0, pos=(13.5, 33., -16.5)))
        fight.actors[39] = dict(type=41, x=13.57, y=35., z=-17.49)
        self.assertTrue(fight.ledge_opening(39, guard))
        fight.actors[40] = dict(type=41, x=14., y=33., z=-17.)
        self.assertFalse(fight.ledge_opening(39, guard))
        fight.actors[40].update(type=52, x=15., y=34., z=-16.5, velocity=(-.4, 0., 0.))
        self.assertFalse(fight.ledge_opening(39, guard))
        del fight.actors[40]
        for y in (34., 36.):
            fight.actors[39]['y'] = y
            self.assertFalse(fight.ledge_opening(39, guard))

    def test_instant_break_never_sends_stop_during_delayed_acknowledgement(self):
        for block in ('fire', 'wheat', 'torch', 'wall_torch', 'stone'):
            actions = []
            r = Route.__new__(Route)
            r.bot = SimpleNamespace(packets=[], player_action=lambda action, *_: actions.append(action))
            r.block = lambda _: block
            r.aim = lambda *_: None
            r.check_alive = lambda: None
            r.breaks = {block: 0}
            r.seq = 0
            # Model an update arriving after the initial two-tick sleep.
            observations = []
            r.update = lambda _, pos, allowed: observations.append((pos, 'air' in allowed))
            with patch('survival_route_probe.time.sleep'):
                r.dig((-10, 65, 8), block, 15 if block == 'stone' else 0)
            self.assertEqual(actions, [0, 2] if block == 'stone' else [0])
            self.assertEqual(observations, [((-10, 65, 8), True)])
            self.assertEqual(r.breaks[block], 1)

    def test_stop_then_switch_sends_both_before_observing_an_update(self):
        route = Route.__new__(Route)
        log = []
        route.seq = 1
        route.bot = SimpleNamespace(packets=[], player_action=lambda op, *_: log.append(op))
        route.check_alive = lambda: None
        route.block = lambda *_: 'stone'
        route.aim = lambda *_: None
        route.breaks = {'stone': 0}
        route.update = lambda *_: log.append('block')
        with patch('survival_route_probe.time.sleep'):
            route.dig((39, 59, -24), 'stone', 12, after_stop=lambda: log.append('slot'))
        self.assertEqual(log, [0, 2, 'slot', 'block'])

    def test_stock_pick_receipts_from_legacy_slots(self):
        adapter = Adapter.__new__(Adapter)
        adapter.protocol = 755
        adapter.profile = SimpleNamespace(sb={'SET_CARRIED_ITEM': 1, 'PLAYER_ACTION': 2})
        adapter.reverse = {'item': {11: 921, 12: 923}}
        record = dict(original=8, selected=3, before=118, after=119, block=(39, 59, -24))
        pos = struct.pack('>q', pack_block_pos(*record['block']))

        def stack(key, wear):
            return b'\1' + vi(key) + b'\1\x0a\0\0\x03\0\x06Damage' + struct.pack('>iB', wear, 0)

        def start():
            tracker = PickEvidence(adapter, record)
            tracker.received('CONTAINER_SET_SLOT', b'\0\0\x27' + stack(11, 26))
            tracker.received('CONTAINER_SET_SLOT', b'\0\0\x2c' + stack(12, 118))
            tracker.sent(1, b'\0\10')
            tracker.sent(2, b'\2' + pos + b'\3')
            return tracker

        with patch('survival_route_report.item', side_effect={'STONE_PICKAXE': 923, 'SHIELD': 1295,
                                                              'STONE_SWORD': 921}.__getitem__):
            tracker = start()
            tracker.sent(1, b'\0\3')
            tracker.received('BLOCK_UPDATE', pos + b'\0')
            tracker.received('CONTAINER_SET_SLOT', b'\xfe\0\10' + stack(12, 119))
            tracker.sent(1, b'\0\10')
            self.assertEqual(tracker.finish()['after'], 119)
            record['server_held_updates'] = [8]
            tracker = start()
            tracker.sent(1, b'\0\3')
            tracker.received('SET_CARRIED_ITEM', b'\10')
            tracker.received('CONTAINER_SET_SLOT', b'\xfe\0\10' + stack(12, 119))
            tracker.sent(1, b'\0\10')
            with self.assertRaisesRegex(AssertionError, 'stale held slot'):
                tracker.finish()
            with self.assertRaisesRegex(AssertionError, 'already received'):
                start().received('BLOCK_UPDATE', pos + b'\0')
            with self.assertRaisesRegex(AssertionError, 'immediately followed'):
                start().sent(1, b'\0\4')
            tracker = start()
            tracker.sent(1, b'\0\3')
            tracker.received('CONTAINER_SET_SLOT', b'\0\0\x2c' + stack(12, 118))
            with self.assertRaisesRegex(AssertionError, 'missing rapid pick'):
                tracker.finish()
            tracker.received('CONTAINER_SET_SLOT', b'\0\0\x27' + stack(11, 27))
            with self.assertRaisesRegex(AssertionError, 'wear transferred'):
                tracker.received('CONTAINER_SET_SLOT', b'\0\0\x2c' + stack(12, 119))

    def test_mine_holds_previous_pick_until_damage_is_observed(self):
        slots = [(0, 0, {})] * 46
        slots[44] = (1, 923, {3: 118})
        mark = []
        def refresh():
            mark.append('check')
            if len(mark) == 2:
                slots[44] = (1, 923, {3: 119})
        frame = (0x66, struct.pack('>fB', 18., 17), 0)
        r = SimpleNamespace(bot=SimpleNamespace(packets=[frame]), pos=(39.5, 58., -22.5),
                            stone_wear=119, pocket=SimpleNamespace(refresh=refresh, slots=slots),
                            check_alive=lambda: None, select=lambda key, wear: mark.append((key, wear)))
        with patch('survival_armor.item', return_value=923), patch('survival_armor.time.sleep'), \
                patch('survival_supplies.clear_worksite', side_effect=lambda *_a, **_kw: mark.append('shield')):
            self.assertEqual(guard_mine(r, 0, 20.), (1, 18.))
            self.assertEqual(mark, ['check', 'check', 'shield', ('STONE_PICKAXE', 119)])
            r.stone_wear = 120
            with patch('survival_armor.time.monotonic', side_effect=[0., 3.]):
                with self.assertRaisesRegex(AssertionError, 'unsettled pick'):
                    guard_mine(r, 0, 20.)
        self.assertEqual(mark.count('shield'), 1)

    def test_shield_mine_wear_counts_dismantled_cobblestone_cover(self):
        mined = dict(blackstone=5, basalt=3, netherrack=50, nether_quartz_ore=1,
                     nether_gold_ore=1, nether_brick_fence=1, gravel=21, fire=1)
        self.assertEqual(starting_wear([], mined), 106)
        stops = [('armor', None)]
        self.assertEqual(starting_wear(stops, mined), 107)
        self.assertEqual(starting_wear(stops, dict(mined, cobblestone=2)), 109)
        self.assertEqual(starting_wear(stops, dict(mined, cobblestone=4)), 111)

    def test_hand_actions_have_no_legacy_dig_ack(self):
        a = LegacyAdapter.__new__(LegacyAdapter)
        a.protocol, a.serverbound = 755, {1: 'PLAYER_ACTION'}
        a.profile = SimpleNamespace(sb={'PLAYER_ACTION': 6})
        sent = []
        c = LegacyClient(a, 0, Path('.'))
        c.wire = SimpleNamespace(send=lambda pid, body: sent.append(body))
        for op in (5, 6):
            c.send_raw(bytes((1, op)) + bytes(9) + vi(125))
        self.assertEqual(sent, [bytes([op]) + bytes(9) for op in (5, 6)])
        self.assertFalse(c.pending)
        self.assertEqual(c.hand_actions, 2)
        with self.assertRaises(AssertionError):
            c.send_raw(b'\1\6\1' + bytes(9))

    def test_disconnect_waits_for_each_split_message(self):
        a = LegacyAdapter.__new__(LegacyAdapter)
        a.protocol, a.profile = 755, SimpleNamespace()
        c = LegacyClient(a, 0, Path('.'))
        c.entities = codec(755)
        self.assertTrue(c.at_boundary())
        c.entities.translate('TELEPORT_ENTITY', vi(117) + bytes(27))
        self.assertFalse(c.at_boundary())
        c.entities.translate('SET_ENTITY_MOTION', vi(117) + bytes(6))
        self.assertTrue(c.at_boundary())
        c.menu = bytes(3)
        self.assertFalse(c.at_boundary())
        c.menu, c.chunk = None, bytes(2)
        self.assertFalse(c.at_boundary())
        c.chunk = None
        c.pending.append((bytes(8), 0))
        self.assertFalse(c.at_boundary())
        c.pending.clear()
        self.assertTrue(c.at_boundary())

    def test_metadata_for_legacy_shield_and_modern_prediction_ack(self):
        for protocol in (755, 758, 759, 778):
            guard = Guard.__new__(Guard)
            guard.retire_if_broken = lambda: False
            guard.face = lambda *args: None
            guard.active, guard.yaw, guard.species = False, 0., 14
            seq, player = 412, 291
            if protocol < 759:
                raw = codec(protocol).translate('SET_ENTITY_DATA', vi(player) + b'\x08\0\3\xff')
                packet = raw[0], raw[1:], 0
            else:
                packet = 4, vi(seq), 0
            bot = SimpleNamespace(packets=[], protocol=protocol, entity_id=player, error=None,
                                  send=lambda *a: None, wait_packet=lambda test, *_: test(packet))
            guard.r = SimpleNamespace(pos=(0., 0., 0.), bot=bot, next_seq=lambda: seq)
            guard.raise_shield()
            guard.active = False
            packet = 0x61, vi(player+1) + b'\x08\0\3\xff', 0
            with self.assertRaises(AssertionError):
                guard.raise_shield()

    def test_shield_waits_for_both_inventory_updates(self):
        r = Route.__new__(Route)
        seen = []
        shield = (1, 1295, {3: 4})
        r.check_alive = lambda: None
        r.pocket = SimpleNamespace(total=lambda _: 2, slots={45: (0, 0, {})})
        def refresh():
            seen.append(1)
            if len(seen) == 2:
                r.pocket.slots[45] = shield
        r.pocket.refresh = refresh
        with patch('survival_route_probe.time.sleep'):
            r.wait_for('SHIELD', 2, offhand=shield)
        self.assertEqual(len(seen), 2)

    def test_spawn_rotation_and_head_hit_by_protocol(self):
        identity = bytes(range(16))
        raw = vi(346) + identity + vi(11) + struct.pack('>ddd', 20., 67., 4.)
        for protocol in (755, 758, 759, 763, 764, 768, 769, 772, 773, 774, 775, 778):
            e = codec(protocol)
            if protocol <= 758:
                spawn = e.translate('ADD_MOB', raw + bytes([1, 2, 3]) + bytes(6))
            elif protocol <= 772:
                spawn = e.translate('ADD_ENTITY', raw + bytes([2, 1, 3, 0]) + bytes(6))
            else:
                spawn = e.translate('ADD_ENTITY', raw + bytes([0, 2, 1, 3, 0]))
            actor = parse_add_entity(spawn[1:])
            self.assertEqual((actor['type'], actor['yaw'], actor['pitch'], actor['id'], actor['uuid']),
                             (43, 1, 2, 346, identity.hex()))
            action, body = e.attack(vi(347) + b'\1\0')
            self.assertEqual(action, 'ATTACK' if protocol >= 775 else 'INTERACT')
            self.assertEqual(body, vi(346 if 764 <= protocol < 769 else 347)
                             + (b'' if protocol >= 775 else b'\1\0'))
            with self.assertRaises(AssertionError):
                e.attack(vi(347) + b'\0\0')

    def test_old_orb_never_takes_an_adjacent_actors_velocity(self):
        e = codec(755)
        xyz = struct.pack('>ddd', 2., 65., 9.)
        spawn = e.translate('ADD_EXPERIENCE_ORB', vi(339) + xyz + b'\0\7')
        where = struct.pack('>dddbbB', .5, 64., .5, -10, 0, 0)
        self.assertIsNone(e.translate('TELEPORT_ENTITY', vi(339) + where))
        with self.assertRaisesRegex(AssertionError, 'unpaired velocity'):
            e.translate('SET_ENTITY_MOTION', vi(338) + bytes(6))
        motion = e.translate('SET_ENTITY_MOTION', vi(339) + struct.pack('>hhh', 4000, 0, -8000))
        self.assertEqual(struct.unpack_from('>ddd', motion, 1+len(vi(339))+24), (.5, 0., -1.))
        packets = [(m[0], m[1:], 0) for m in (spawn, motion)]
        self.assertEqual(remaining_orbs(packets), {339: (.5, 64., .5)})
        gone = e.translate('REMOVE_ENTITY', vi(339))
        self.assertEqual(parse_remove(gone[1:]), [339])
        self.assertEqual(remaining_orbs(packets + [(gone[0], gone[1:], 0)]), {})
        self.assertNotIn(339, e.types)

    def test_linear_path_and_velocity_are_paired(self):
        for p in (777, 778):
            e = codec(p)
            raw = vi(150) + b'\0' + struct.pack('>dddff', -4., 72., 9., 180., 0.)
            raw += (struct.pack('>f', 172.) if p == 778 else b'') + b'\1'
            self.assertIsNone(e.translate('ENTITY_POSITION_SYNC', raw))
            sync = e.translate('SET_ENTITY_MOTION', vi(150) + b'\0')
            self.assertEqual(sync[0], 0x23)
            self.assertEqual(parse_sync_position(sync[1:]), {'id': 150, 'x': -4., 'y': 72., 'z': 9.})
            with self.assertRaises(AssertionError):
                e.translate('ENTITY_POSITION_SYNC', vi(150) + b'\1' + raw[len(vi(150)) + 1:])

    def test_pre_long_metadata_and_old_drop(self):
        e = codec(755)
        e.types = {2: 43, 3: 41, 4: 71}
        translate = lambda raw: e.translate('SET_ENTITY_DATA', raw)
        hp = struct.pack('>f', 200.)
        self.assertEqual(translate(b'\2\11\2' + hp + b'\20\1\6\xff'),
                         b'\x61\2\11\3' + hp + b'\20\1\6\xff')
        self.assertEqual(translate(b'\3\21\7\1\22\7\0\xff'), b'\x61\3\21\10\1\22\10\0\xff')
        self.assertEqual(translate(b'\4\10\6\1\17\3\0\xff'), b'\x61\4\10\7\3\34\0\0\xff')
        with self.assertRaises(AssertionError):
            translate(b'\2\11\3' + hp + b'\xff')
        with self.assertRaises(AssertionError):
            translate(b'\2\20\1\6\20\1\6\xff')

    def test_boss_name_cannot_be_swapped(self):
        e = codec(755)
        prefix = bytes(range(16)) + b'\0'
        suffix = struct.pack('>fBBB', 1., 0, 0, 6)
        def boss(name):
            return e.translate('BOSS_EVENT', prefix + encode_string(json.dumps({'translate': name})) + suffix)
        self.assertEqual(boss(TITLE.decode()), b'\11' + prefix + TITLE_NBT + suffix)
        with self.assertRaises(AssertionError):
            boss('other')


class JourneyDecisions(unittest.TestCase):
    def test_roof_blaze_cannot_pin_the_guard_outside_the_hall(self):
        for wing in (-48, 48):
            direction = 1 if wing > 0 else -1
            hero = SimpleNamespace(pos=(wing-.5, 67., 8.5 + 11*direction))
            def blaze(x, y, z):
                return dict(type=14, x=wing+x, y=y, z=8.5 + z*direction)
            actors = {110: blaze(0., 72., 11.), 115: blaze(-4., 67., 24.),
                      116: blaze(-2., 65., 0.), 121: blaze(-3.82, 66.6, 7.27)}
            self.assertEqual(list(hall_targets(hero, actors, wing)), [115])
            self.assertEqual(len(actors), 4)  # all four still affect shield aim

    def test_isolated_target_must_be_on_the_live_bridge(self):
        def mob(x, y=65, z=8.5):
            return dict(type=14, x=x, y=y, z=z)
        hero = SimpleNamespace(pos=(48.5, 65., 8.5))
        actors = {1: mob(49.5, z=11), 2: mob(48.5, y=68), 3: mob(55.5), 4: mob(39.5), 5: mob(95.)}
        self.assertEqual(lane_targets(hero, actors, 48), [(7., 3), (9., 4)])
        actors.update({6: mob(43.28, z=6.925), 7: mob(43.28, z=10.075),
                       8: mob(47.5, z=6.7), 9: mob(47.5, z=10.3)})
        self.assertEqual({uid for _, uid in lane_targets(hero, actors, 48)}, {3, 4, 6, 7})

    def test_only_an_actual_pickup_confirms_a_lane_hunt(self):
        r = SimpleNamespace(pos=(48.5, 65., 8.5), blaze_kills=1, sword_hits=4,
                            block=lambda p: 'nether_bricks' if p[1] == 64 else 'air')
        rod = {'count': 0}
        r.pocket = SimpleNamespace(total=lambda key: rod['count'])
        actor = dict(type=14, x=51.5, y=65., z=8.5)
        encounter = SimpleNamespace(actors={2: actor}, scan=lambda: None,
                                    last_hit=0., last_volley=0., incoming=lambda *a, **k: (0, None))
        def move(x, y, z):
            self.assertEqual(abs(x + .5 - r.pos[0]) + abs(z + .5 - r.pos[2]), 1.)
            r.pos = x + .5, y, z + .5
        guard = SimpleNamespace(raise_shield=lambda: None, retreat=move)
        path = [(x, 65, 8) for x in range(-2, 49)]
        def defeated(*args, **kwargs):
            encounter.actors.clear()
            rod['count'] += 1
            return True
        encounter.swing = defeated
        self.assertTrue(lane_hunt(r, encounter, guard, path, 0))
        self.assertEqual((r.blaze_kills, path[-1]), (2, (49, 65, 8)))
        self.assertFalse(lane_hunt(r, encounter, guard, path, 1))

    def test_orb_at_the_pedestal_requires_approaching_the_far_rim(self):
        # A portal floor that is passable to an orb is not safe for a player.
        def block(position):
            x, y, z = position
            d = x*x + z*z
            if y == 63:
                return 'end_stone'
            if (d == 0 and 64 <= y <= 67) or (6 < d <= 12 and y == 64):
                return 'bedrock'
            return 'end_portal' if y == 64 and d <= 6 else 'air'

        route = SimpleNamespace(pos=(.5, 65., -2.5), dimension=2, block=block,
                                chunks={(x, z) for x in (-1, 0) for z in (-1, 0)})
        path = orb_route(route, (.5063, 64., 1.02004))
        self.assertTrue(path and path[-1][2] >= 2)
        for x, y, z in path:
            self.assertEqual(block((x, y, z)), 'air')
            self.assertIn(block((x, y - 1, z)), ('end_stone', 'bedrock'))
        self.assertEqual(orb_route(route, (.5, 65., -2.5)), [])

    def test_cpu_and_native_phase_sum(self):
        header = 'tick,start_ns,deadline_ns,work_ns,store_ns,blocks_ns,flush_ns,plugins_ns,java_ns,net_ns,tail_ns\n'
        rows = '40,1,50000000,50000000,0,0,50000000,0,0,0,0\n41,2,100000000,60000000,0,0,0,0,0,60000000,0\n'
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = root / TICKS
            path.write_text(header + rows)
            hold = tick_summary(path)
            self.assertEqual((hold['count'], hold['over_50ms'], hold['max_tick']), (2, 1, 41))
            self.assertEqual(hold['max_parts_ms']['net'], 60.)
            cpu = dict(pid=9, wall_s=10., user_s=3., kernel_s=2., cores=.5)
            result = {'performance': {'hold': hold, 'cpu': cpu}}
            (root / REPORT).write_text(json.dumps(result['performance']))
            validate(root, result)
            cpu['cores'] = 1.
            (root / REPORT).write_text(json.dumps(result['performance']))
            with self.assertRaises(ValueError):
                validate(root, result)
            path.write_text(header + rows.replace('41,2', '44,2'))
            with self.assertRaises(ValueError):
                tick_summary(path)
            path.write_text(header + rows.replace('50000000,0,0,50000000', '50000000,0,0,1'))
            with self.assertRaises(ValueError):
                tick_summary(path)


if __name__ == '__main__':
    unittest.main()
