"""The city route must account for each shell before crafting a box."""
import struct
from types import SimpleNamespace
import unittest

from city_shell_route import Proof, fp, item


def spawn(wire, kind, x=103.5, y=69., z=105.5):
    return (fp.vi(wire) + wire.to_bytes(16, 'big') + fp.vi(kind) +
            struct.pack('>ddd', x, y, z) + bytes(5))


def shell(wire, count=1, patch=b'\0\0'):
    return fp.vi(wire) + b'\x08\x07' + fp.vi(count) + fp.vi(item('SHULKER_SHELL')) + patch + b'\xff'


def take(wire, hero=33, count=1):
    return fp.vi(wire) + fp.vi(hero) + fp.vi(count)


def menu(result, inside):
    def stack(kind):
        return b'\x01' + fp.vi(item(kind)) + b'\0\0' if kind else b'\0'
    slots = [result, *inside]
    return b'\x01\x05\x2e' + b''.join(stack(k) for k in slots) + bytes(37)


PLANKS = ['OAK_PLANKS'] * 4 + [None] + ['OAK_PLANKS'] * 4
BOX = [None, 'SHULKER_SHELL', None, None, 'CHEST', None, None, 'SHULKER_SHELL', None]


class ShellProofTest(unittest.TestCase):
    def setUp(self):
        self.p = Proof(SimpleNamespace(cb={'LOGIN': 0x30}, sb={'INTERACT': 0x19}))
        self.p.received(0x30, struct.pack('>i', 33))
        self.p.received(1, spawn(42, 112))

    def kill(self, wire=42, x=103.5):
        if wire != 42:
            self.p.received(1, spawn(wire, 112, x=x))
        for _ in range(6):
            self.p.sent(0x19, fp.vi(wire) + b'\x01\0')
        self.p.received(0x22, struct.pack('>iB', wire, 3))

    def drop(self, wire=43, x=103.5):
        self.p.received(1, spawn(wire, 71, x=x))
        self.p.received(0x61, shell(wire))

    def test_two_residents_each_paid_once(self):
        for mob, x in ((42, 103.5), (44, 105.5)):
            self.kill(mob, x)
            self.drop(mob + 1, x + .12)
            self.p.received(0x61, shell(mob + 1))  # benign repeat before pickup
            self.p.received(0x7a, take(mob + 1))
        self.p.verify({'kills': [dict(wire=i, floor=69, blows=6) for i in (42, 44)], 'shells': 2})

    def test_neither_unknown_swing_nor_an_unearned_death(self):
        with self.assertRaises(AssertionError):
            self.p.sent(0x19, fp.vi(12) + b'\x01\0')
        with self.assertRaises(AssertionError):
            self.p.received(0x22, struct.pack('>iB', 42, 3))
        self.kill()
        with self.assertRaises(AssertionError):
            self.p.sent(0x19, fp.vi(42) + b'\x01\0')

    def test_item_spawn_precedes_death(self):
        self.p.received(1, spawn(43, 71))
        self.kill()
        with self.assertRaises(AssertionError):
            self.p.received(0x61, shell(43))

    def test_unrelated_or_duplicate_shell(self):
        self.kill()
        with self.assertRaises(AssertionError):
            self.drop(44, 105.5)
        self.drop()
        with self.assertRaises(AssertionError):
            self.drop(45)

    def test_reject_components_and_overfull_drop(self):
        self.kill()
        self.p.received(1, spawn(43, 71))
        for body in (shell(43, count=2), shell(43, patch=b'\x01\0\x16')):
            with self.assertRaises(AssertionError):
                self.p.received(0x61, body)

    def test_recipient_count_and_no_duplicate_take(self):
        self.kill()
        self.drop()
        for body in (take(43, hero=2), take(43, count=2), take(43) + b'\0'):
            with self.assertRaises(AssertionError):
                self.p.received(0x7a, body)
            self.assertEqual(self.p.taken, 0)
        self.p.received(0x7a, take(43))
        with self.assertRaises(AssertionError):
            self.p.received(0x7a, take(43))

    def test_pending_shell_requires_visible_pickup(self):
        self.kill()
        self.drop()
        with self.assertRaises(AssertionError):
            self.p.verify(dict(kills=[dict(wire=42, floor=69, blows=6)], shells=1))

    def test_chest_must_precede_box_and_match_recipe(self):
        with self.assertRaises(AssertionError):
            self.p.received(0x12, menu('SHULKER_BOX', BOX))
        with self.assertRaises(AssertionError):
            self.p.received(0x12, menu('CHEST', [None] + PLANKS[1:]))
        self.p.received(0x12, menu('CHEST', PLANKS))
        with self.assertRaises(AssertionError):
            self.p.received(0x12, menu('SHULKER_BOX', [None, None] + BOX[2:]))
        self.p.received(0x12, menu('SHULKER_BOX', BOX))
        self.assertTrue(self.p.box)


if __name__ == '__main__':
    unittest.main()
