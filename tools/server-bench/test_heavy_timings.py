"""Deterministic packet timing regressions for heavy_join_probe.py."""
import struct
import unittest
from unittest.mock import patch

import heavy_join_probe as probe


class Clock:
    def __init__(self, schedule):
        self.now = 0.
        self.schedule = list(schedule)
        self.packets = []
        self.commands = []

    def monotonic(self):
        return self.now

    def sleep(self, seconds):
        self.now += seconds
        while self.schedule and self.schedule[0][0] <= self.now:
            self.packets.append(self.schedule.pop(0)[1])

    def command(self, name):
        self.commands.append(name)


def air(x=0):
    packed = probe.fp.pack_block_pos(x, -59, 0)
    return 0x08, struct.pack('>Q', packed & ((1 << 64) - 1)) + b'\x00', 0


def sync(item, count):
    return 0x6A, b'\x03' + probe.fp.vi(count) + probe.fp.vi(item) + b'\0\0', 0


def matches(row):
    return row['item_id'] == 1517 and row['count'] == 5 and row['slot'] == 3


class HeavyTimings(unittest.TestCase):
    def block_drop(self, *, entity=32, count=3, x=0.5, confirm=True):
        add = probe.fp.vi(32) + bytes(16) + probe.fp.vi(71) + struct.pack('>ddd', x, -58.54, 0.5)
        meta = probe.fp.vi(entity) + bytes([8, 7, count]) + probe.fp.vi(1589)
        clock = Clock([(0.1, air(0 if confirm else 1)), (2.2, (0x01, add, 0)), (3.4, (0x61, meta, 0))])
        with patch.object(probe, 'time', clock):
            return probe.wait_block_drop(clock, 0, (0, -59, 0), 1589, 3)

    def test_delayed_block_drop(self):
        nearby, metadata, ok, ms = self.block_drop()
        self.assertTrue(ok)
        self.assertEqual(nearby[0]['id'], metadata[0]['id'])
        self.assertTrue(3400 <= ms < 3500)

    def test_batched_air_before_metadata(self):
        # (0,-59,0) lies in section -4 at local Y 5. State zero denotes air.
        section = struct.pack('>Q', (-4) & 0xfffff)
        update = (0x52, section + bytes([1, 5]), 0)
        with patch(__name__ + '.air', return_value=update):
            _, _, ok, _ = self.block_drop()
        self.assertTrue(ok)

    def test_unrelated_or_incomplete_block_drop(self):
        for args in ({'entity': 33}, {'count': 1}, {'x': 5.5}, {'confirm': False}):
            with self.subTest(args=args):
                _, _, ok, ms = self.block_drop(**args)
                self.assertFalse(ok)
                self.assertTrue(12000 <= ms < 12100)

    def pickup(self, schedule, require_drop=False):
        clock = Clock(schedule)
        with patch.object(probe, 'time', clock):
            return probe.wait_hand_pickup(clock, 0, (0, -59, 0), matches, require_drop=require_drop)

    def test_late_pickup(self):
        air_update, _, seen, ok, elapsed = self.pickup(
            [(0.1, air()), (0.5, sync(1517, 4)), (2.4, sync(1518, 5)), (3.8, sync(1517, 5))])
        self.assertEqual(air_update['state'], 0)
        self.assertTrue(ok)
        self.assertEqual(len(seen), 3)
        self.assertTrue(3800 <= elapsed < 4000)

    def test_missing_pickup(self):
        sample = (0x6F, bytes(17), 0)
        _, _, _, ok, elapsed = self.pickup([(0.1, air()), (0.9, sync(1518, 5)), (1.0, sample),
                                            (2.0, sample), (12.5, sync(1517, 5))])
        self.assertFalse(ok)
        self.assertGreaterEqual(elapsed, 12000)

    def test_stalled_ticks(self):
        _, _, _, ok, elapsed = self.pickup([(0.1, air()), (13.5, sync(1517, 5))])
        self.assertTrue(ok)
        self.assertTrue(13500 <= elapsed < 13700)

    def test_stall_has_a_hard_limit(self):
        _, _, _, ok, elapsed = self.pickup([(0.1, air()), (37., sync(1517, 5))])
        self.assertFalse(ok)
        self.assertTrue(36000 <= elapsed < 36200)

    def test_unrelated_break(self):
        broken, _, _, _, elapsed = self.pickup([(0.1, air(1)), (0.5, sync(1517, 5))])
        self.assertFalse(broken)
        self.assertGreaterEqual(elapsed, 12000)

    def test_need_entity(self):
        _, drops, _, _, elapsed = self.pickup([(0.1, air()), (0.5, sync(1517, 5))], True)
        self.assertFalse(drops)
        self.assertGreaterEqual(elapsed, 12000)

    def command(self, schedule):
        bot = Clock([(t, (0x77, s, 0)) for t, s in schedule])
        with patch.object(probe, 'time', bot), patch.object(
                probe, 'texts_since', lambda b, start: ' | '.join(p[1] for p in b.packets[start:])):
            result = probe.run_cmd(bot, '/test', 'OK', timeout=5.0)
        self.assertEqual(result['attempts'], len(bot.commands))
        return result

    def test_late_command(self):
        result = self.command([(6.53, 'OK')])
        self.assertEqual(result['attempts'], 1)
        self.assertEqual(result['reply'], 'OK')

    def test_empty_is_never_replayed(self):
        result = self.command([])
        self.assertEqual(result['attempts'], 1)
        self.assertFalse(result['reply'])

    def test_not_executed(self):
        result = self.command([(3.1, 'NOT EXECUTED'), (11.1, 'OK')])
        self.assertEqual(result['attempts'], 2)
        self.assertEqual(result['reply'], 'OK')

    def test_pending_result(self):
        result = self.command([(9.0, 'Command result pending. Check its effect before retrying.')])
        self.assertEqual(result['attempts'], 1)
        self.assertIn('pending', result['reply'])


if __name__ == '__main__':
    unittest.main()
