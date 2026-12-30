"""Exercise the independent spectator parser, including stale entities and malformed frame boundaries."""
import struct
from pathlib import Path
import gzip
import tempfile
import unittest

from release_wire import offline_id
from run_preview_presence import ADD, INFO, REMOVE, SYNC, UNLIST, PeerWire, information, packed
from test_native_protocol_gate import frame, string, varint
from verify_preview_presence import frames


class PresenceChecks(unittest.TestCase):
    def setUp(self):
        self.observer = PeerWire(None, 'Alice', [], '01-Alice')
        self.bob = offline_id('Bob').bytes
        self.info = b'\r\x01' + self.bob + string('Bob') + b'\0\x03\x01'
        self.spawn = (b'\x02' + self.bob + varint(161) +
                      struct.pack('>dddBBBBB', -32., 64., .5, 0, 255, 64, 64, 0))
        self.sync = b'\x02\0' + struct.pack('>dddfffB', -32., 65., .5, 45., 12., 45., 0)

    def apply(self, kind, body):
        self.observer.apply(kind, body, frame(varint(kind) + body))

    def test_spawn_move_leave(self):
        self.apply(INFO, self.info)
        self.apply(ADD, self.spawn)
        self.assertEqual(self.observer.positions['Bob'], (2, (-32., 64., .5), (64, 255), True))
        self.apply(SYNC, self.sync)
        self.assertEqual(self.observer.positions['Bob'], (2, (-32., 65., .5), (45., 12.), False))
        self.apply(REMOVE, b'\x01\x02')
        self.assertFalse(self.observer.positions)
        self.apply(UNLIST, b'\x01' + self.bob)
        self.assertFalse(self.observer.names)
        self.assertRaises(ValueError, self.apply, SYNC, self.sync)
        self.assertRaises(ValueError, self.apply, REMOVE, b'\x01\x02')

    def test_duplicate_wrong_type_hidden_and_out_of_order(self):
        self.assertRaises(ValueError, self.apply, ADD, self.spawn)
        self.assertRaises(ValueError, self.apply, INFO, self.info[:-1] + b'\0')
        self.apply(INFO, self.info)
        self.assertRaises(ValueError, self.apply, INFO, self.info)
        self.assertRaises(ValueError, self.apply, ADD, self.spawn[:17] + varint(160) + self.spawn[19:])
        self.apply(ADD, self.spawn)
        self.assertRaises(ValueError, self.apply, ADD, self.spawn)
        self.assertRaises(ValueError, self.apply, UNLIST, b'\x01' + self.bob)
        self.assertRaises(ValueError, self.apply, SYNC, self.sync[:-1] + b'\x01')
        self.observer.inside_batch = True
        self.assertRaises(ValueError, self.apply, SYNC, self.sync)

    def test_local_consent_and_angles(self):
        self.assertEqual((information(False)[-2], information(True)[-2]), (0, 1))
        body = b'\x08\x01' + self.observer.profile.bytes + b'\x01'
        self.apply(INFO, body)
        self.assertTrue(self.observer.listed)
        self.assertRaises(ValueError, self.apply, INFO, body)
        self.apply(INFO, body[:-1] + b'\0')
        self.assertFalse(self.observer.listed)
        self.assertEqual([packed(x) for x in (-360., -90., -1., 0., 90., 450.)], [0, 192, 255, 0, 64, 64])

    def test_transport_rejects_malformed_or_noncanonical_lengths(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'capture.gz'
            for raw in (b'\x81\0\x01', b'\x02\x81\0', b'\x02\x01', b'\0'):
                path.write_bytes(gzip.compress(raw))
                with self.assertRaises(ValueError):
                    list(frames(path))
            valid = frame(b'\x01' + self.spawn)
            path.write_bytes(gzip.compress(valid))
            self.assertEqual(list(frames(path)), [(1, self.spawn, valid)])


if __name__ == '__main__':
    unittest.main()
