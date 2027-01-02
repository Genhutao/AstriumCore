"""Live menu transaction controls for survival expedition reordering."""
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from survival_route_probe import EMPTY, Menu


class InventorySwapTest(unittest.TestCase):
    left = (64, 34, b'')
    right = (1, 801, b'\x01\x00\x03\x1b')

    def menu(self, *outcomes, revision=17):
        menu = Menu.__new__(Menu)
        menu.slots = [EMPTY] * 46
        menu.slots[16], menu.slots[44] = self.left, self.right
        menu.window, menu.cursor, menu.state = 0, EMPTY, revision
        actions = iter(outcomes)

        def wait(accepts, timeout, start):
            menu.state, pair, menu.cursor, pid = next(actions)
            menu.slots[16], menu.slots[44] = pair
            packet = (pid, b'\0', None)
            self.assertTrue(accepts(packet))
            return packet
        menu.bot = SimpleNamespace(packets=[], wait_packet=wait)
        menu.refresh = lambda: None
        return menu

    @patch('survival_route_probe.click_raw')
    def test_newer_correction_and_equal_inputs_allow_one_retry(self, send):
        menu = self.menu((19, (self.left, self.right), EMPTY, 0x12),
                         (20, (self.right, self.left), EMPTY, 0x5e))
        menu.swap_hotbar(16, 8)
        self.assertEqual([a.args[2:] for a in send.call_args_list], [(17, 16, 8, 2), (19, 16, 8, 2)])

    @patch('survival_route_probe.click_raw')
    def test_wrap_and_full_success_are_not_reversed(self, send):
        menu = self.menu((0, (self.left, self.right), EMPTY, 0x12),
                         (1, (self.right, self.left), EMPTY, 0x12), revision=32767)
        menu.swap_hotbar(16, 8)
        self.assertEqual(send.call_count, 2)

    @patch('survival_route_probe.click_raw')
    def test_no_retry_on_ambiguous_state(self, send):
        original = self.left, self.right
        for outcome in ((17, original, EMPTY, 0x12), (16, original, EMPTY, 0x12),
                        (18, original, EMPTY, 0x5e), (18, original, self.left, 0x12),
                        (18, (self.left, (1, 801, b'\x01\x00\x03\x1c')), EMPTY, 0x12)):
            with self.subTest(outcome=outcome):
                send.reset_mock()
                with self.assertRaisesRegex(AssertionError, 'hotbar swap'):
                    self.menu(outcome).swap_hotbar(16, 8)
                self.assertEqual(send.call_count, 1)

    @patch('survival_route_probe.click_raw')
    def test_repeated_corrections_remain_bounded(self, send):
        with self.assertRaisesRegex(AssertionError, 'hotbar swap'):
            self.menu(*[(n, (self.left, self.right), EMPTY, 0x12)
                        for n in (18, 19, 20)]).swap_hotbar(16, 8)
        self.assertEqual(send.call_count, 3)


if __name__ == '__main__':
    unittest.main()
