"""Packet invariants for the 1.17–1.19.2 survival probe. No live host or tables needed."""
from pathlib import Path
from types import SimpleNamespace
import unittest

from survival_route_legacy import LegacyAdapter, LegacyClient
from viaproxy import encode_string


class LegacyRouteTest(unittest.TestCase):
    def setUp(self):
        adapter = LegacyAdapter.__new__(LegacyAdapter)
        adapter.protocol = 755
        adapter.serverbound = {1: 'PLAYER_ACTION', 2: 'CONTAINER_CLICK'}
        adapter.clientbound = {3: 'BLOCK_BREAK_ACK', 4: 'CONTAINER_SET_CONTENT',
                               5: 'CONTAINER_SET_SLOT', 6: 'LEVEL_CHUNK', 7: 'LIGHT_UPDATE'}
        adapter.profile = SimpleNamespace(sb={'PLAYER_ACTION': 8, 'CONTAINER_CLICK': 9})
        adapter.reverse = {'item': {2: 14, 4: 28}, 'block_state': {0: 0, 5: 37}}
        self.client = LegacyClient(adapter, 0, Path('.'))
        self.sent = []
        self.client.wire = SimpleNamespace(send=lambda pid, body: self.sent.append((pid, body)))

    def test_ack_correlates_action_and_block_across_delayed_completion(self):
        a, b = b'a' * 8, b'b' * 8
        self.client.send_raw(b'\1\2' + a + b'\4\xac\2')
        self.client.send_raw(b'\1\0' + b + b'\4\xad\2')
        self.assertEqual(self.sent, [(8, b'\2' + a + b'\4'), (8, b'\0' + b + b'\4')])
        self.assertIsNone(self.client.translate(3, b + b'\5\0\1'))
        self.assertIsNone(self.client.translate(3, a + b'\0\2\1'))
        self.assertFalse(self.client.pending)
        self.assertEqual(self.client.replies, 2)
        with self.assertRaises(AssertionError):
            self.client.translate(3, a + b'\0\2\1')

    def test_invalid_stop_never_counts_as_a_success(self):
        p = b'a' * 8
        for body in (p + b'\0\2\0', p + b'\5\2\1', p + b'\0\0\1', b'b' * 8 + b'\0\2\1'):
            with self.subTest(packet=body):
                self.client.pending.clear()
                self.client.send_raw(b'\1\2' + p + b'\4\1')
                with self.assertRaises(AssertionError):
                    self.client.translate(3, body)
                self.assertEqual(self.client.replies, 0)

    def test_cursor_and_content_must_be_paired(self):
        slots = b'\1\0\1\1\2\3\0'
        self.assertIsNone(self.client.translate(4, slots))
        self.assertEqual(self.client.translate(5, b'\xff\xff\xff\1\4\2\0'),
                         b'\x12\1\0\1\3\x0e\0\0\2\x1c\0\0')
        self.assertEqual(self.client.cursors, 1)
        self.assertIsNone(self.client.translate(4, slots))
        with self.assertRaises(AssertionError):
            self.client.translate(5, b'\1\0\0\0')

    def test_local_revision_is_never_sent(self):
        click = b'\0\1\0\0\0\0'
        self.client.send_raw(b'\2\1\0' + click)
        self.assertEqual(self.sent, [(9, b'\1' + click)])
        with self.assertRaises(AssertionError):
            self.client.send_raw(b'\2\1\1' + click)

    def test_split_light_must_match_chunk(self):
        self.assertIsNone(self.client.translate(6, bytes(8)))
        with self.assertRaisesRegex(AssertionError, 'wrong light coordinates'):
            self.client.translate(7, b'\0\1')

    def test_transfer_identifies_holder_and_noise_flags(self):
        self.client.protocol = 760
        key = encode_string('minecraft:the_nether')
        suffix = bytes(8) + b'\0\xff\0\0\1\0'
        self.assertEqual(self.client.read_respawn(key + key + suffix), ('minecraft:the_nether', 0))
        for body in (encode_string('minecraft:overworld') + key + suffix,
                     key + key + suffix[:-3] + b'\1\1\0'):
            with self.assertRaises(AssertionError):
                self.client.read_respawn(body)


if __name__ == '__main__':
    unittest.main()
