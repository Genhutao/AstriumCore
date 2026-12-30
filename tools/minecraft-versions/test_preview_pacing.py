"""Guard against timing probes that count replay speed or ignore malformed batches."""
import unittest

from run_preview_navigation import legacy_profile
from run_preview_pacing import metrics


class PacingChecks(unittest.TestCase):
    def setUp(self):
        profile = legacy_profile(777)
        self.session = {'chunks': 12, 'batches': [9, 1, 1, 1], 'timed_out': False}
        self.records = [('C', profile.chunk, 0)] * 9 + [
            ('C', 0x0b, 1), ('S', profile.batch_reply, 2),
            ('C', profile.chunk, 100_000_000), ('C', 0x0b, 101_000_000),
            ('S', profile.batch_reply, 501_000_000),
            ('C', profile.chunk, 502_000_000), ('C', 0x0b, 503_000_000),
            ('S', profile.batch_reply, 504_000_000),
            ('C', profile.chunk, 602_000_000), ('C', 0x0b, 603_000_000),
            ('S', profile.batch_reply, 604_000_000)]

    def test_captured_clock_and_ack_delay(self):
        result = metrics(self.records, self.session, 777, True)
        self.assertEqual(result['first_ring_to_full_ms'], 602.0)
        self.assertEqual(result['max_followup_batch'], 1)
        self.assertEqual(result['second_ack_delay_ms'], 400.0)
        self.assertRaises(ValueError, metrics, self.records[:-1], self.session, 777, True)
        early = self.records.copy()
        early[13] = ('S', 0x0b, 102_000_000)
        self.assertRaises(ValueError, metrics, early, self.session, 777, True)

    def test_baseline_is_exempt_only_from_rate_checks(self):
        old = self.records[:14] + self.records[14:15] + self.records[17:]
        session = self.session | {'batches': [9, 1, 2]}
        self.assertEqual(metrics(old, session, 777, False)['max_followup_batch'], 2)
        self.assertRaises(ValueError, metrics, old, session, 777, True)
        self.assertRaises(ValueError, metrics, old[:-1], session, 777, False)

    def test_missing_ack_deadline_after_last_batch(self):
        session = self.session | {'timed_out': True}
        last = self.records[:-1] + [('C', 0x20, 30_603_000_000)]
        self.assertEqual(metrics(last, session, 777, True)['timeout_seconds'], 30.0)
        last[-1] = ('C', 0x20, 10_603_000_000)
        self.assertRaises(ValueError, metrics, last, session, 777, True)


if __name__ == '__main__':
    unittest.main()
