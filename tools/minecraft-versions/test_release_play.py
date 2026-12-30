"""Offline checks for cross-generation PLAY shapes and failure conditions."""
import gzip
from dataclasses import replace
import io
from pathlib import Path
import struct
import tempfile
import unittest

from native_config_views import footprint, view_evidence
from release_chunks import bitset, chunk_lighting, palette_values, read_chunk
from release_packets import Profile, profile_for
from release_wire import (ReplayWire, configure, is_list_response, login, offline_id, play,
                          read_join, read_position, settings, system_text, teleport_ack)
from run_release_play import saved_position
from test_play393 import Transcript, chunk_packet, join_packet, position_packet
from viaproxy import Payload, encode_string as string, encode_varint as varint


def early_profile():
    return Profile('1.13.1', 401, {}, {
        'LOGIN': 0x25, 'LEVEL_CHUNK': 0x22, 'PLAYER_POSITION': 0x32, 'KEEP_ALIVE': 0x21,
        'DISCONNECT': 0x1b, 'CHAT': 0x0e,
    }, {'ACCEPT_TELEPORTATION': 0, 'CLIENT_INFORMATION': 4, 'KEEP_ALIVE': 14,
        'MOVE_PLAYER_POS_ROT': 17, 'CHAT': 2}, {}, {})


def modern_profile():
    return Profile('1.21.11', 774, {}, {}, {},
                   {'FINISH_CONFIGURATION': 3, 'KEEP_ALIVE': 4, 'REGISTRY_DATA': 7,
                    'SELECT_KNOWN_PACKS': 14, 'DISCONNECT': 2},
                   {'CLIENT_INFORMATION': 0, 'FINISH_CONFIGURATION': 3, 'KEEP_ALIVE': 4,
                    'SELECT_KNOWN_PACKS': 7})


def modern_chunk(protocol, *, bits=0, declared=4096, state=7, fluid=0, light=None):
    single = bytes((bits, state)) + (b'\0' if protocol < 770 else b'')
    section = struct.pack('>H', declared) + (struct.pack('>H', fluid) if protocol >= 775 else b'')
    section += single + single
    blocks = section * 24
    if protocol < 764:
        heights = bytes((10, 0, 0, 0))
    elif protocol < 770:
        heights = bytes((10, 0))
    else:
        heights = b'\x01\x01\x25' + bytes(37 * 8)
    if light is None:
        light = bytes(7 if protocol < 763 else 6)
    return struct.pack('>ii', -1, 4) + heights + varint(len(blocks)) + blocks + b'\0' + light


def movement_packets(name):
    packets = [(0x25, join_packet()), (0x32, position_packet())]
    packets.extend((0x22, chunk_packet(x=x, z=z)) for x in [-1, 0, 1] for z in [-1, 0, 1])
    packets += [(0x21, struct.pack('>q', 1)), (0x21, struct.pack('>q', 2)),
                (0x0e, string('{"text":"There are 1 of a max of 1 players online: ' + name +
                              '"}') + b'\x01')]
    return packets


class ReleasePlayTests(unittest.TestCase):
    def test_enum_boundaries_are_directional_and_numeric(self):
        profile = early_profile()
        tables = {('play', 'Clientbound'): {'1.9': {}, '1.13': profile.cb, '1.13.2': {}},
                  ('play', 'Serverbound'): {'1.12.2': profile.sb, '1.14': {}}}
        selected = profile_for('1.13.1', 401, tables)
        self.assertEqual(selected.cb, profile.cb)
        self.assertEqual(selected.sb, profile.sb)
        with self.assertRaisesRegex(ValueError, 'missing play'):
            profile_for('1.13.2', 404, tables)

    def test_protocol_handshake_is_the_actual_offered_number(self):
        profile = early_profile()
        wire = Transcript([(2, string(str(offline_id('Tester'))) + string('Tester'))])
        login(wire, 59171, profile, 'Tester')
        self.assertEqual(Payload(wire.sent[0][1]).varint(), 401)
        self.assertEqual(wire.sent[1][1], string('Tester'))

    def test_login_rejects_duplicate_compression_and_wrong_player(self):
        for packets in ([(3, b'\x01'), (3, b'\x01')],
                        [(2, string(str(offline_id('Other'))) + string('Tester'))],
                        [(2, string(str(offline_id('Tester'))) + string('Other'))]):
            with self.assertRaises(ValueError):
                login(Transcript(packets), 59171, early_profile(), 'Tester')

    def test_binary_uuid_and_configuration_ack(self):
        profile = modern_profile()
        identifier = offline_id('Mx')
        wire = Transcript([(2, identifier.bytes + string('Mx') + b'\0')])
        self.assertEqual(login(wire, 59172, profile, 'Mx'), str(identifier))
        self.assertEqual(wire.sent[1][1], string('Mx') + identifier.bytes)
        self.assertEqual(wire.sent[2], (3, b''))

    def test_26_4_compression_activates_after_ack(self):
        class CheckFraming(Transcript):
            def send(self, kind, body=b''):
                self.sent.append((kind, self.threshold))

        profile = replace(modern_profile(), release='26.4', protocol=778)
        player = offline_id('Tester')
        finished = player.bytes + string('Tester') + b'\0' + bytes(16)
        for packets, acks in (
                ([(2, finished + b'\x02')], [(3, None)]),
                ([(6, b'\x02'), (2, finished + b'\x00')], [(5, None), (3, 256)])):
            wire = CheckFraming([(3, varint(256)), *packets])
            self.assertEqual(login(wire, 51234, profile, 'Tester'), str(player))
            self.assertEqual(wire.sent[2:], acks)
            self.assertEqual(wire.threshold, 256)
        for packets in ([(2, finished + b'\x02')], [(3, varint(256)), (6, b'\x01')],
                        [(3, varint(256)), (6, b'\x02'), (2, finished + b'\x02')]):
            with self.assertRaises(ValueError):
                login(Transcript(packets), 51234, profile, 'Tester')

    def test_config_requests_complete_packs_and_acks(self):
        profile = modern_profile()
        reg = b'\x01' + string('minecraft:plains') + b'\x01\x0a\x00'
        wire = Transcript([(14, b'\x01' + string('minecraft') + string('core') + string('1.21.11')),
                           (7, string('minecraft:worldgen/biome') + reg),
                           (7, string('minecraft:dimension_type') + reg),
                           (4, struct.pack('>q', 12)), (3, b'')])
        evidence = configure(wire, profile)
        self.assertEqual(evidence['registries']['minecraft:dimension_type'], 1)
        self.assertEqual(wire.sent, [(0, settings(774)), (7, b'\0'),
                                     (4, struct.pack('>q', 12)), (3, b'')])

    def test_26_3_noncompound_registry_and_late_client_settings(self):
        profile = replace(modern_profile(), release='26.3', protocol=777)
        reg = b'\x01' + string('minecraft:fixture') + b'\x01'
        packets = [(14, b'\x00'),
                   (7, string('minecraft:worldgen/biome') + reg + b'\x0a\x00'),
                   (7, string('minecraft:dimension_type') + reg + b'\x0a\x00'),
                   (7, string('minecraft:block_transformer') + reg + b'\x09\x03' +
                    struct.pack('>ii', 1, 0)),
                   (3, b'')]
        wire = Transcript(packets)
        late = settings(777, 2, 'fr_fr')
        result = configure(wire, profile, initial_info=b'', late_info=late)
        self.assertEqual(result['registries']['minecraft:block_transformer'], 1)
        self.assertEqual(wire.sent, [(7, b'\x00'), (0, late), (3, b'')])
        for invalid in (packets[:3] + [packets[2], packets[-1]],
                        packets[:3] + [(7, packets[3][1][:-1]), packets[-1]]):
            with self.assertRaises(ValueError):
                configure(Transcript(invalid), profile)

    def test_finish_without_registries_rejected(self):
        with self.assertRaisesRegex(ValueError, 'missing registries'):
            configure(Transcript([(3, b'')]), modern_profile())

    def test_join_rejects_non_overworld(self):
        with self.assertRaisesRegex(ValueError, 'overworld'):
            read_join(Payload(join_packet(-1)), 404)

    def test_position_generation_and_bounds(self):
        body = varint(123) + struct.pack('>ddddddffI', 1, -2, 3, 0, 0, 0, 25, 0, 1)
        position, tid = read_position(Payload(body), 774, (4, 2, 0, 0, 0))
        self.assertEqual((position, tid), ([5, -2, 3, 25, 0], 123))
        for y in (-1, 256, float('nan')):
            with self.assertRaises(ValueError):
                read_position(Payload(position_packet(y=y)), 404, None)
        self.assertEqual(read_position(Payload(position_packet(y=-1) + b'\x00'), 755, None)[0][1], -1)

    def test_26_3_teleport_acknowledges_applied_pose(self):
        pose = [8.5, 5.0, 8.5, -17.5, 3.0]
        for protocol in (340, 393, 774, 776):
            self.assertEqual(teleport_ack(protocol, 212, pose), varint(212))
        for protocol in (777, 778):
            self.assertEqual(teleport_ack(protocol, 212, pose),
                             varint(212) + struct.pack('>dddff', *pose))

    def test_only_literal_list_reply_for_this_user_counts(self):
        reply = 'There are 1 of a max of 1 players online: Beta'
        field = b'\x08\x00\x04text' + struct.pack('>H', len(reply)) + reply.encode()
        body = b'\x0a' + field + b'\x00\x00'
        text = system_text(Payload(body), 774)
        self.assertTrue(is_list_response(text, 'Beta'))
        self.assertFalse(is_list_response(text, 'Bet'))
        self.assertEqual(system_text(Payload(body.replace(b'text', b'info')), 774), '')
        with self.assertRaises(ValueError):
            system_text(Payload(b'\x0a' + field + field + b'\x00\x00'), 774)
        self.assertEqual(system_text(Payload(string('{"extra":["' + reply + '"]}') + b'\0'),
                                     764), '')

    def test_full_play_requires_movement_response_and_fresh_keepalive(self):
        good = movement_packets('Alpha')
        wire = Transcript(good)
        report = {}
        play(wire, early_profile(), 'Alpha', 0, report)
        self.assertTrue(report['populated_3x3'])
        self.assertEqual(report['post_move_keepalive'], 2)
        self.assertEqual(report['movement'][0], .75)
        self.assertEqual([k for k, _ in wire.sent], [4, 0, 14, 17, 14, 2])
        for failed in (good[:-1], good[:-2] + [good[-3], good[-1]], good[:-2] + [good[-1]],
                       good[:-2] + [good[-1], good[-2]],
                       good[:2] + good[3:], movement_packets('Beta')):
            with self.assertRaises(EOFError):
                play(Transcript(failed), early_profile(), 'Alpha', 0, {})

    def test_reset_position_after_move_fails(self):
        packets = movement_packets('Alpha')
        packets.insert(-1, packets[1])
        with self.assertRaisesRegex(ValueError, 'reset position'):
            play(Transcript(packets), early_profile(), 'Alpha', 0, {})

    def test_valid_flat_sections_all_modern_families(self):
        for protocol in (757, 762, 763, 764, 769, 770, 774, 775, 777, 778):
            with self.subTest(protocol=protocol):
                chunk = read_chunk(Payload(modern_chunk(protocol)), protocol)
                self.assertEqual(chunk['nonzero_blocks'], 24 * 4096)
                self.assertEqual(chunk['biome_entries'], 24 * (4096 if protocol == 778 else 64))
                self.assertEqual(chunk['state_ids'], [7])

    def test_chunk_rejects_corrupt_sections_and_trailing_light(self):
        for protocol, options in [(757, {'declared': 0}), (770, {'bits': 2}),
                                  (775, {'fluid': 4097}), (778, {'light': b'\0' * 7})]:
            with self.subTest(protocol=protocol), self.assertRaises(ValueError):
                read_chunk(Payload(modern_chunk(protocol, **options)), protocol)

    def test_palettes_reject_wrong_sizes_and_indexes(self):
        for body, protocol in [(b'\x00\x01\x01', 757), (b'\x04\0', 770),
                               (b'\x04\x01\0' + bytes([255]) * (256 * 8), 775),
                               (b'\x05\x01\0' + varint(320), 735)]:
            with self.assertRaises(ValueError):
                palette_values(Payload(body), protocol)

    def test_1_16_padded_entries_start_on_word_boundaries(self):
        body = b'\x05\x02\0\x05' + varint(342) + struct.pack('>QQ', 0, 1) + bytes(340 * 8)
        self.assertEqual(palette_values(Payload(body), 735), ({0, 5}, 1))

    def test_light_masks_match_payload(self):
        mask = b'\x01' + struct.pack('>Q', 1)
        valid = mask + bytes(3) + b'\x01' + varint(2048) + bytes(2048) + b'\0'
        self.assertEqual(chunk_lighting(Payload(valid), 774, 24), (1, 0))
        for invalid in (mask + bytes(5), mask + b'\0' + mask + bytes(3), valid[:-1]):
            with self.assertRaises(ValueError):
                chunk_lighting(Payload(invalid), 774, 24)

    def test_26_3_bitset_is_little_endian_and_bounded(self):
        self.assertEqual(bitset(Payload(b'\x02\x02\x01'), 12, byte_array=True), 258)
        for body in (b'\x03\x00\x00\x00', b'\x02\x00\x10', b'\x02\x01'):
            with self.assertRaises(ValueError):
                bitset(Payload(body), 12, byte_array=True)

    def test_saved_position_must_be_unique_root_double_list(self):
        root = b'\x0a\x00\x00'
        values = [8.75, 5.0, 8.5]
        pos = b'\x09\x00\x03Pos\x06' + struct.pack('>iddd', 3, *values)
        nested = b'\x0a\x00\x05other' + pos + b'\x00'
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / 'player.dat'
            file.write_bytes(gzip.compress(root + nested + pos + b'\0'))
            self.assertEqual(saved_position(file), values)
            for payload in (root + nested + b'\0', root + pos + pos + b'\0',
                            root + pos, root + pos + b'\0\0', root + pos[:-1]):
                file.write_bytes(gzip.compress(payload))
                with self.assertRaises(ValueError):
                    saved_position(file)

    def test_view_window_is_centered_and_has_exact_difference(self):
        center = (-12, 29)
        small = footprint(center, 2)
        large = footprint(center, 4)
        self.assertEqual((len(small), len(large), len(large - small)), (49, 117, 68))
        self.assertLess(small, large)
        self.assertIn((-17, 29), large)
        self.assertNotIn((-17, 34), large)
        with self.assertRaisesRegex(ValueError, 'expected one native session'):
            view_evidence('', 'Beta', (2, None, 2, []), {}, None)

    def test_replay_validates_both_directions(self):
        record = struct.pack('>cII', b'S', 2, 1) + b'\x01'
        ReplayWire(io.BytesIO(record)).send(2, b'\x01')
        with self.assertRaisesRegex(ValueError, 'send mismatch'):
            ReplayWire(io.BytesIO(record)).send(2, b'\x00')
        with self.assertRaisesRegex(ValueError, 'direction'):
            ReplayWire(io.BytesIO(record)).receive()
        with self.assertRaisesRegex(ValueError, 'truncated'):
            ReplayWire(io.BytesIO(record[:-1])).send(2, b'\x01')


if __name__ == '__main__':
    unittest.main()
