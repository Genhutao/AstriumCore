"""Negative controls for the two-client handoff and stock trace checks."""
from types import SimpleNamespace
import unittest

from functional_probe import vi
from survival_coop_probe import Handoff
from survival_route_probe import generation_protocol


class CoopEvidenceTest(unittest.TestCase):
    def setUp(self):
        profile = SimpleNamespace(sb={'PLAYER_ACTION': 0x1e}, cb={'LOGIN': 1, 'TAKE_ITEM_ENTITY': 2})
        self.clients = [Handoff(profile), Handoff(profile)]
        for index, client in enumerate(self.clients, 1):
            client.received(1, (index * 100).to_bytes(4, 'big') + b'\0')
        self.ids = [129, 130]

    def exchange(self):
        for sequence, entity in enumerate(self.ids, 1):
            self.clients[0].sent(0x1e, b'\3' + bytes(9) + vi(sequence))
            for viewer in self.clients:
                viewer.received(2, vi(entity) + vi(200) + vi(sequence))
        # The miner may also pick up genuine materials after the handoff.
        self.clients[1].received(2, vi(131) + vi(200) + vi(1))

    def test_generation_minimum_includes_new_species_before_774(self):
        for protocol in range(755, 774):
            self.assertEqual(generation_protocol(protocol), protocol)
        for protocol in range(774, 779):
            self.assertIsNone(generation_protocol(protocol))

    def test_both_viewers_must_agree_on_the_recipient_and_count(self):
        self.exchange()
        Handoff.compare(self.clients, self.ids)
        for invalid in ((129, 100, 1), (129, 200, 2), (130, 200, 1), (131, 200, 1)):
            self.clients[0].receipts[0] = invalid
            with self.subTest(item=invalid), self.assertRaises(AssertionError):
                Handoff.compare(self.clients, self.ids)

    def test_doubled_pickup_or_one_sided_replay_is_invalid(self):
        self.exchange()
        for viewer in self.clients:
            viewer.receipts.append((130, 200, 2))
            with self.assertRaises(AssertionError):
                Handoff.compare(self.clients, self.ids)
            viewer.receipts.pop()
            first = viewer.receipts.pop(0)
            with self.assertRaises(AssertionError):
                Handoff.compare(self.clients, self.ids)
            viewer.receipts.insert(0, first)

    def test_no_transfer_after_reload(self):
        Handoff.compare(self.clients, [])
        self.clients[1].received(2, vi(129) + vi(200) + b'\1')
        with self.assertRaises(AssertionError):
            Handoff.compare(self.clients, [])

    def test_malformed_receipts_and_drops_fail(self):
        sender = self.clients[0]
        with self.assertRaises(AssertionError):
            sender.sent(0x1e, b'\4' + bytes(9))
        with self.assertRaises(AssertionError):
            sender.sent(0x1e, b'\3' + bytes(8) + b'\1')
        for invalid in (b'\1\0\2', b'\1\1\0', b'\1\2\1\0'):
            with self.subTest(raw=invalid), self.assertRaises(AssertionError):
                sender.received(2, invalid)

    def test_must_prove_distinct_players_distinct_drops_and_correct_sender(self):
        self.exchange()
        with self.assertRaises(AssertionError):
            Handoff.compare(self.clients, [129, 129])
        with self.assertRaises(AssertionError):
            Handoff.compare(self.clients[::-1], self.ids)
        self.clients[0].entity = 200
        with self.assertRaises(AssertionError):
            Handoff.compare(self.clients, self.ids)


if __name__ == '__main__':
    unittest.main()
