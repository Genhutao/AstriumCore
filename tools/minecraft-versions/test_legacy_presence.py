"""Reject malformed mixed-room rosters, player motion, and literal text without starting a listener."""
import struct
import unittest

from legacy_presence import LAYOUT, Observer, client_information
from release_wire import modified_utf, offline_id, settings
from run_legacy_build import raw_slot
from run_legacy_shared import RELEASES
from run_preview_navigation import Pose
from viaproxy import Payload, encode_string, encode_varint


def listing(protocol, name='Visitor'):
    body = bytes((13 if protocol >= 761 else 0, 1)) + offline_id(name).bytes + encode_string(name) + b'\0\1'
    return body + (b'\1' if protocol >= 761 else bytes(2 + (protocol >= 759)))


def spawn(protocol, name='Visitor'):
    body = b'\x02' + offline_id(name).bytes
    xyz = struct.pack('>ddd', -2.5, 4., -3.5)
    if protocol < 764:
        return body + xyz + b'\0\0' + (b'\xff' if protocol < 573 else b'')
    body += encode_varint(LAYOUT[protocol].player_type) + xyz
    return body + (bytes(5) if protocol >= 773 else bytes(10))


class PresenceChecks(unittest.TestCase):
    def test_equipment_and_gestures(self):
        for protocol, ids in LAYOUT.items():
            with self.subTest(protocol=protocol):
                viewer = Observer(protocol, 'Host')
                viewer.receive(ids.info, Payload(listing(protocol)))
                main, other = (7, 3), (2, 63)
                a = raw_slot(protocol, 0, main)[2:]
                b = raw_slot(protocol, 0, other)[2:]
                change = lambda raw: viewer.receive(ids.equipment, Payload(b'\x02' + raw))
                swing = lambda raw: viewer.receive(ids.animation, Payload(b'\x02' + raw))
                self.assertRaises(ValueError, change, b'\0' + a)
                self.assertRaises(ValueError, swing, b'\0')
                viewer.receive(ids.spawn, Payload(spawn(protocol)))
                self.assertRaises(ValueError, change, b'\2' + a)
                if protocol < 735:
                    self.assertRaises(ValueError, change, b'\x80' + a + b'\1' + b)
                    change(b'\0' + a)
                    change(b'\1' + b)
                else:
                    change(b'\x80' + a + b'\1' + b)
                self.assertEqual(viewer.active()['Visitor'].held, [main, other])
                self.assertRaises(ValueError, change, b'\1' + b)
                self.assertEqual(ids.swing < 0, protocol >= 777)
                self.assertRaises(ValueError, swing, b'\2')
                if protocol >= 777:
                    self.assertRaises(ValueError, swing, b'\1\0\6')
                    self.assertRaises(ValueError, swing, b'\1\1\0')
                swing(b'\1\1\6' if protocol >= 777 else b'\3')
                self.assertEqual(viewer.events[-1], ('swing', 'Visitor', 2, 1))

    def test_forty_one_player_layouts(self):
        self.assertEqual(set(LAYOUT), set(RELEASES.values()))
        for protocol, ids in LAYOUT.items():
            with self.subTest(protocol=protocol):
                viewer = Observer(protocol, 'Host')
                self.assertRaises(ValueError, viewer.receive, ids.spawn, Payload(spawn(protocol)))
                self.assertTrue(viewer.receive(ids.info, Payload(listing(protocol))))
                self.assertRaises(ValueError, viewer.receive, ids.info, Payload(listing(protocol)))
                self.assertTrue(viewer.receive(ids.spawn, Payload(spawn(protocol))))
                actor = viewer.active()['Visitor']
                self.assertTrue(actor.matches(Pose(-2.5, 4., -3.5, 0., 0.)))
                self.assertRaises(ValueError, viewer.receive, ids.spawn, Payload(spawn(protocol)))
                relative = b'\x02' + (b'\0' if protocol >= 777 else b'')
                relative += struct.pack('>hhhBB', 2048, 1024, -2048, 64, 224)
                self.assertTrue(viewer.receive(ids.relative, Payload(relative + bytes(protocol < 777))))
                self.assertFalse(actor.matches(Pose(-2., 4.25, -4., 90., -45.)))
                self.assertTrue(viewer.receive(ids.head, Payload(b'\x02\x40')))
                self.assertTrue(actor.matches(Pose(-2., 4.25, -4., 90., -45.)))
                absolute = b'\x02' + bytes(protocol >= 777) + struct.pack('>ddd', 17., 5., 8.)
                if protocol >= 768:
                    absolute += bytes(24 if protocol < 777 else 0) + struct.pack('>ff', 90., 0.)
                    if protocol >= 778:
                        absolute += struct.pack('>f', 90.)
                else:
                    absolute += b'\x40\0'
                self.assertTrue(viewer.receive(ids.absolute, Payload(absolute + b'\0')))
                self.assertTrue(actor.matches(Pose(17., 5., 8., 90., 0.)))
                self.assertTrue(viewer.receive(ids.remove, Payload((b'' if protocol == 755 else b'\1') + b'\2')))
                uid = offline_id('Visitor').bytes
                self.assertTrue(viewer.receive(ids.unlist or ids.info,
                                               Payload((b'' if protocol >= 761 else b'\4') + b'\1' + uid)))
                self.assertFalse(viewer.names or viewer.entities or viewer.listed)

    def test_privacy_fields_are_independent(self):
        for protocol in LAYOUT:
            if protocol < 757:
                self.assertRaises(ValueError, client_information, protocol, False)
                continue
            _, listed = client_information(protocol, True)
            self.assertEqual(listed, settings(protocol, view=2))
            for update, offset in (({'listed': False}, -2 if protocol >= 768 else -1),
                                   ({'filtered': True}, -3 if protocol >= 768 else -2), ({'visibility': 1}, 7)):
                _, changed = client_information(protocol, **({'listed': True} | update))
                reference = bytearray(listed)
                reference[offset] ^= 1
                self.assertEqual(changed, bytes(reference))

    def test_modified_utf(self):
        self.assertEqual(modified_utf(b'\xc0\x80\xed\xa0\xbe\xed\xb7\xb1'), '\0🧱')
        self.assertEqual(modified_utf('一起建设'.encode()), '一起建设')
        for raw in (b'\x00', '🧱'.encode(), b'\xed\xa0\xbe', b'\xc1\xbf', b'\xed\xb7\xb1'):
            self.assertRaises(ValueError, modified_utf, raw)


if __name__ == '__main__':
    unittest.main()
