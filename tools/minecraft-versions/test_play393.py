import struct
import unittest
import zlib
from collections import deque

import play393 as probe
import viaproxy as via


class Transcript:
    def __init__(self, packets):
        self.packets = deque(packets)
        self.sent = []
        self.threshold = None

    def receive(self):
        if not self.packets:
            raise EOFError('transcript ended')
        packet_id, body = self.packets.popleft()
        return packet_id, via.Payload(body)

    def send(self, packet_id, body=b''):
        self.sent.append((packet_id, body))


def compact_values(bits, values):
    words = [0] * ((4096 * bits + 63) // 64)
    mask = (1 << bits) - 1
    for index, value in values.items():
        bit = index * bits
        start, shift = divmod(bit, 64)
        words[start] |= (value & mask) << shift & ((1 << 64) - 1)
        if shift + bits > 64:
            words[start + 1] |= (value & mask) >> (64 - shift)
    signed = [word if word < (1 << 63) else word - (1 << 64) for word in words]
    return struct.pack(f'>{len(signed)}q', *signed)


def section(bits=5, non_air_index=12, state=1, *, global_palette=False, sky=True):
    if global_palette:
        bits = 14
        palette_bytes = b''
        long_data = compact_values(bits, {non_air_index: state})
    else:
        palette = [0, 5]
        palette_bytes = via.encode_varint(len(palette)) + b''.join(map(via.encode_varint, palette))
        long_data = compact_values(bits, {non_air_index: state})
    data = bytes((bits,)) + palette_bytes + via.encode_varint(len(long_data) // 8) + long_data
    data += bytes(2048)  # block light
    if sky:
        data += bytes(2048)
    return data


def chunk_packet(*, x=0, z=0, full=True, section_data=None, block_entities=b'\x00', sky=True):
    if section_data is None:
        section_data = section(sky=sky)
    if full:
        section_data += struct.pack('>256i', *([1] * 256))
    return (struct.pack('>ii?', x, z, full) + via.encode_varint(1) +
            via.encode_varint(len(section_data)) + section_data + block_entities)


def position_packet(x=0.5, y=64.0, z=0.5, teleport_id=17, flags=0):
    return struct.pack('>dddffb', x, y, z, 0.0, 0.0, flags) + via.encode_varint(teleport_id)


def join_packet(dimension=0):
    return (struct.pack('>iBiBB', 9, 0, dimension, 2, 20) +
            via.encode_string('default') + b'\x00')


class Protocol393Test(unittest.TestCase):
    def test_packet_ids_are_scoped_to_protocol_393(self):
        self.assertEqual((probe.PROTOCOL_393, probe.CB_JOIN_GAME, probe.CB_CHUNK_DATA,
                          probe.CB_PLAYER_POSITION_LOOK, probe.CB_KEEP_ALIVE),
                         (393, 0x25, 0x22, 0x32, 0x21))
        self.assertEqual((probe.SB_TELEPORT_CONFIRM, probe.SB_CLIENT_SETTINGS,
                          probe.SB_KEEP_ALIVE, probe.SB_PLAYER_POSITION_LOOK),
                         (0x00, 0x04, 0x0e, 0x11))

    def test_play_disconnect_is_1b_not_named_sound_1a(self):
        packet = (0x1b, via.encode_string('server stopped'))
        with self.assertRaisesRegex(ValueError, 'Play Disconnect: server stopped'):
            probe.play_393(Transcript([(0x1a, b''), packet]))

    def test_login_393_uses_protocol_393_and_string_uuid(self):
        uuid = '01234567-89ab-cdef-1234-fedcba987654'
        wire = Transcript([(2, via.encode_string(uuid) + via.encode_string('Probe393'))])
        self.assertEqual(probe.login_393(wire, 25570, 'Probe393'), uuid)
        self.assertEqual([packet_id for packet_id, _ in wire.sent], [0, 0])
        handshake = via.Payload(wire.sent[0][1])
        self.assertEqual(handshake.varint(), 393)
        self.assertEqual(handshake.string(), '127.0.0.1')
        self.assertEqual(handshake.unpack('>HB'), (25570, 2))
        handshake.finish()
        self.assertEqual(wire.sent[1], (0, via.encode_string('Probe393')))

    def test_shared_wire_accepts_compressed_393_frames(self):
        raw = via.encode_varint(probe.CB_KEEP_ALIVE) + struct.pack('>q', 991)
        framed = via.encode_varint(len(raw)) + zlib.compress(raw)
        incoming = via.Payload(via.encode_varint(len(framed)) + framed)
        wire = via.Wire(None, None)
        wire.read = incoming.read
        wire.threshold = 1
        packet_id, payload = wire.receive()
        self.assertEqual(packet_id, probe.CB_KEEP_ALIVE)
        self.assertEqual(payload.unpack('>q'), (991,))
        payload.finish()

    def test_login_plugin_request_gets_negative_response(self):
        uuid = '01234567-89ab-cdef-1234-fedcba987654'
        req = via.encode_varint(7) + via.encode_string('minecraft:brand') + b'opaque'
        wire = Transcript([(4, req), (2, via.encode_string(uuid) + via.encode_string('Probe393'))])
        self.assertEqual(probe.login_393(wire, 25570, 'Probe393'), uuid)
        self.assertEqual(wire.sent[-1], (2, via.encode_varint(7) + b'\x00'))

    def test_login_compression_threshold_is_enabled_before_success(self):
        uuid = '01234567-89ab-cdef-1234-fedcba987654'
        wire = Transcript([(3, via.encode_varint(64)),
                           (2, via.encode_string(uuid) + via.encode_string('Probe393'))])
        self.assertEqual(probe.login_393(wire, 25570, 'Probe393'), uuid)
        self.assertEqual(wire.threshold, 64)

    def test_chunk_393_decodes_cross_long_boundary_palette_entry(self):
        result = probe.parse_chunk_393(via.Payload(chunk_packet()))
        self.assertEqual((result['chunk_x'], result['chunk_z']), (0, 0))
        self.assertTrue(result['full'])
        self.assertEqual(result['sections_present'], 1)
        self.assertEqual(result['non_air_state_ids_sample'], [5])
        self.assertEqual(result['biome_count'], 256)
        self.assertEqual(result['block_entity_count'], 0)

    def test_position_rejects_packet_before_join_game(self):
        with self.assertRaisesRegex(ValueError, 'before Join Game'):
            probe.play_393(Transcript([(probe.CB_PLAYER_POSITION_LOOK, position_packet())]))

    def test_chunk_rejects_section_mask_beyond_393_world_height(self):
        section_data = section() + struct.pack('>256i', *([0] * 256))
        body = (struct.pack('>ii?', 0, 0, True) + via.encode_varint(1 << 16) +
                via.encode_varint(len(section_data)) + section_data + b'\\x00')
        with self.assertRaisesRegex(ValueError, 'section mask'):
            probe.parse_chunk_393(via.Payload(body))

    def test_chunk_without_sky_light_uses_non_overworld_section_length(self):
        packet = via.Payload(chunk_packet(full=True, section_data=section(sky=False), sky=False))
        result = probe.parse_chunk_393(packet, dimension=-1)
        self.assertEqual(result['non_air_state_ids_sample'], [5])
        self.assertEqual(result['biome_count'], 256)

    def test_chunk_global_palette_and_nbt_block_entity(self):
        named_compound = b'\x0a\x00\x00\x00'  # named root, empty name, TAG_End
        payload = via.Payload(chunk_packet(section_data=section(global_palette=True, state=42),
                                           block_entities=via.encode_varint(1) + named_compound))
        result = probe.parse_chunk_393(payload)
        self.assertEqual(result['non_air_state_ids_sample'], [42])
        self.assertEqual(result['nonnull_block_entity_count'], 1)

    def test_rejects_truncated_section_biomes_and_bad_palette_index(self):
        good = chunk_packet()
        with self.assertRaisesRegex(ValueError, 'truncated'):
            probe.parse_chunk_393(via.Payload(good[:-1025]))
        bad_section = bytearray(section())
        # 5-bit palette index 3, but the palette contains only two entries.
        long_start = 1 + len(via.encode_varint(2)) + 2 + len(via.encode_varint(320))
        bad_section[long_start:long_start + 320 * 8] = compact_values(5, {12: 3})
        with self.assertRaisesRegex(ValueError, 'palette index'):
            probe.parse_chunk_393(via.Payload(chunk_packet(section_data=bytes(bad_section) +
                                                            struct.pack('>256i', *([0] * 256)))))

    def test_play_requires_join_position_non_air_chunk_keepalive_and_post_move(self):
        transcript = Transcript([
            (probe.CB_JOIN_GAME, join_packet()),
            (probe.CB_PLAYER_POSITION_LOOK, position_packet()),
            (probe.CB_CHUNK_DATA, chunk_packet(x=0, z=0)),
            (probe.CB_KEEP_ALIVE, struct.pack('>q', -1234567890123)),
            (probe.CB_KEEP_ALIVE, struct.pack('>q', 9876543210123)),
        ])
        result = probe.play_393(transcript)
        self.assertEqual(result['join_game']['dimension'], 0)
        self.assertEqual(result['teleport_confirm_ids'], [17])
        self.assertEqual(result['spawn_chunk']['non_air_state_ids_sample'], [5])
        self.assertEqual(result['echoed_keep_alive_values'], [-1234567890123, 9876543210123])
        self.assertEqual(result['post_movement_keep_alive'], 9876543210123)
        sent_ids = [packet_id for packet_id, _ in transcript.sent]
        self.assertEqual(sent_ids, [probe.SB_CLIENT_SETTINGS, probe.SB_TELEPORT_CONFIRM,
                                    probe.SB_KEEP_ALIVE, probe.SB_PLAYER_POSITION_LOOK,
                                    probe.SB_KEEP_ALIVE])
        self.assertIn('not independently observable', result['movement_evidence'])

    def test_chunk_rejects_malformed_block_entity_nbt(self):
        payload = via.Payload(chunk_packet(block_entities=via.encode_varint(1) + b'\\x01'))
        with self.assertRaisesRegex(ValueError, 'root NBT type'):
            probe.parse_chunk_393(payload)

    def test_play_rejects_unaccepted_dimension(self):
        transcript = Transcript([(probe.CB_JOIN_GAME, join_packet(dimension=-1))])
        with self.assertRaisesRegex(ValueError, 'requires an overworld'):
            probe.play_393(transcript)


if __name__ == '__main__':
    unittest.main()
