"""Coverage and receipt requirements for pre-state-ID native clients."""
import unittest

from compat_chest import OLD, plain, stack, stock_counts, transaction
from legacy_chest import LAYOUT
from run_legacy_shared import RELEASES, plan
from viaproxy import Payload


class HandoffChecks(unittest.TestCase):
    def test_complete_mixed_rounds(self):
        groups = plan(RELEASES, chest_guards=True)
        self.assertEqual(set(OLD) | set(LAYOUT), set(RELEASES.values()))
        self.assertFalse(set(OLD) & set(LAYOUT))
        self.assertEqual(groups[0], ['26.4', '1.12.2', '26.3'])
        self.assertEqual(groups[-1], ['1.16.5', '1.17'])
        self.assertEqual([sum(RELEASES[v] in OLD for v in g) for g in groups], [1] * 17 + [2])
        self.assertCountEqual(RELEASES, (v for group in groups for v in group))

    def test_material_variants_and_legacy_empty(self):
        for p in OLD:
            for item in [None, (1, 64), (7, 1), (3, 15)]:
                data = Payload(plain(p, item))
                self.assertEqual(stack(data, p), item)
                data.finish()
        self.assertEqual(plain(340, (7, 9)), b'\0\1\t\0\6\0')
        self.assertEqual(plain(401, None), b'\xff\xff')
        self.assertEqual(plain(404, None), b'\0')
        self.assertRaises(ValueError, stack, Payload(b'\0\1\x10\0\7\0'), 340)

    def test_exact_click_wire_boundary(self):
        head = b'\x02\x00\x36\x00'
        for p in OLD:
            before, predicted = (2, 55), {54: None, 0: (2, 55)}
            packet = transaction(p, 2, 135, 54, 1, 0, before, None, predicted)
            if p == 755:
                self.assertEqual(packet, head + b'\x01\x02\0\x36\0\0\0\1\2\x37\0\0')
            else:
                self.assertEqual(packet, head + b'\0\x87\1' + plain(p, before))

    def test_receipts_reject_reordered_nonmap_packets(self):
        old = [{'compat': [['click', 0]] * 5 + [['click', 1]]}]
        receipt = 'verified chest pickups=5 quickMoves=1 hotkeySwaps=0 reorderedMaps='
        self.assertEqual(stock_counts(340, old, [receipt + '0'])['chest_clicks'], 6)
        self.assertRaises(ValueError, stock_counts, 340, old, [receipt + '1'])
        self.assertEqual(stock_counts(755, old, [receipt + '1'])['reordered_click_maps'], 1)
        self.assertRaises(ValueError, stock_counts, 755, old, [receipt + '2'])
        self.assertRaises(ValueError, stock_counts, 755, old, [receipt + '0'] * 2)
        self.assertRaises(ValueError, stock_counts, 755, old, [])
        self.assertRaises(ValueError, stock_counts, 755, old, [receipt.replace('5', '6') + '0'])


if __name__ == '__main__':
    unittest.main()
