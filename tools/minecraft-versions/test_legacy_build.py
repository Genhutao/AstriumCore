"""Golden layouts and restart invariants for the direct 1.12.2 creative projection."""
import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import Mock

from release_gameplay import packed_position, read_menu
from release_wire import offline_id
from run_legacy_build import (Builder, CATALOG, CREATOR, InventoryBuilder, OBSERVER, P, Q, RELEASES, VERSIONS,
                              accepted_store, checked_layouts, hotbar, material, raw_slot, state_id)
from test_preview_build import record, store_bytes
from viaproxy import Payload


class LegacyBuildChecks(unittest.TestCase):
    def test_swap_selected_hand_and_decline_drop(self):
        wires = checked_layouts(json.loads(CATALOG.read_text('utf8')))
        for protocol, wire in wires.items():
            with self.subTest(protocol=protocol):
                player = InventoryBuilder.__new__(InventoryBuilder)
                player.layout, player.profile, player.wire = wire, Mock(protocol=protocol), Mock()
                player.selection, player.items, player.changes = 8, [None] * 37, []
                player.items[8], player.items[36] = (1, 2), (3, 4)
                player.take, player.inventory = Mock(), Mock()
                player.hand_action(swap=True)
                expected = {777: 7, 778: 8}.get(protocol, 6)
                player.wire.send.assert_called_with(wire.dig, bytes([expected]) + bytes(9 + (protocol >= 759)))
                player.hand_action(swap=False)
                drop = 4 if protocol in (777, 778) else 3
                player.wire.send.assert_called_with(wire.dig, bytes([drop]) + bytes(9 + (protocol >= 759)))
                self.assertEqual([player.items[i] for i in (0, 8, 36)], [None, (3, 4), (1, 2)])

    def test_pinned_catalog_and_acknowledgements(self):
        rows = json.loads(CATALOG.read_text('utf8'))
        wires = checked_layouts(rows)
        self.assertEqual((len(RELEASES), len(wires)), (53, 41))
        self.assertEqual(set(wires), set(VERSIONS))
        for protocol, wire in wires.items():
            self.assertEqual(wire.ack is not None, protocol >= 498)
            self.assertEqual(len({wire.dig, wire.creative, wire.use, wire.select}), 4)
        rows['340'][0] += 1
        self.assertRaises(ValueError, checked_layouts, rows)
        del rows['340']
        self.assertRaises(ValueError, checked_layouts, rows)

    def test_hotbar_variants_and_stacking(self):
        for protocol in VERSIONS:
            empty = b'\xff\xff' if protocol <= 401 else b'\0'
            for item in range(1, 8):
                with self.subTest(protocol=protocol, item=item):
                    stack = (item, 64 - item)
                    slot = raw_slot(protocol, 8, stack)
                    self.assertEqual(slot[:2], b'\0,')
                    header = b'\0\x01.' if protocol >= 756 else b'\0\0.'
                    payload = header + empty * 44 + slot[2:] + empty * (1 + int(protocol >= 756))
                    state, cells = read_menu(Payload(payload), protocol, 0, 46, stone_variants=True)
                    self.assertEqual(state, 1 if protocol >= 756 else None)
                    self.assertEqual(cells, [None] * 44 + [stack, None])
                    if protocol == 340 and item != 1:
                        self.assertRaises(ValueError, read_menu, Payload(payload), protocol, 0, 46)
                    self.assertEqual(state_id(protocol, item), item + (15 if protocol == 340 else 0))
        for index, stack in [(9, (1, 1)), (-1, (1, 1)), (0, (8, 1)), (0, (1, 0)), (0, (1, 65))]:
            self.assertRaises(ValueError, raw_slot, 340, index, stack)
        damage = Payload(b'\0\0\1\0\1\1\0\7\0')
        self.assertRaises(ValueError, read_menu, damage, 340, 0, 1, stone_variants=True)

    def test_legacy_position_and_block_ack(self):
        x, y, z = P
        self.assertEqual(packed_position(404, P),
                         struct.pack('>Q', ((1 << 26) + x) << 38 | y << 26 | ((1 << 26) + z)))
        self.assertNotEqual(packed_position(404, P), packed_position(477, P))
        wires = checked_layouts(json.loads(CATALOG.read_text('utf8')))
        for protocol in VERSIONS:
            player = Builder.__new__(Builder)
            player.layout = wires[protocol]
            player.profile = Mock(protocol=protocol)
            player.decisions = []
            player.wire = Mock()
            point = packed_position(protocol, P)
            observation = [(player.layout.update, Payload(point + b'\0'))]
            if player.layout.ack:
                reply = b'\1' if protocol >= 759 else point + b'\0\0\1'
                observation.append((player.layout.ack, Payload(reply)))
            player.wire.receive.side_effect = observation
            player.action(False, P, 0)
            self.assertEqual(player.wire.receive.call_count, len(observation))
            self.assertEqual(player.wire.send.call_args.args,
                             (player.layout.dig, b'\0' + point + b'\1' + (b'\1' if protocol >= 759 else b'')))
        player.wire.receive.side_effect = [(player.layout.update, Payload(point + b'\0')),
                                           (player.layout.ack, Payload(b'\1'))]
        self.assertRaises(ValueError, player.action, False, P, 0)  # sequence 2 expected

    def test_store_fingerprint_identity_and_nondefault_bar(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'preview.dat'
            path.write_bytes(store_bytes([]))
            fingerprint = accepted_store(path, None, None)
            for i in range(len(RELEASES)):
                stack = material(i)
                path.write_bytes(store_bytes([record(P, stack[0])], [(offline_id(CREATOR), hotbar(stack))]))
                self.assertEqual(accepted_store(path, stack, fingerprint), fingerprint)
                self.assertRaises(ValueError, accepted_store, path, material(i+1), fingerprint)
            self.assertRaises(ValueError, accepted_store, path, stack, '1' * 64)
            for pos, name in [(P, OBSERVER), (Q, CREATOR)]:
                path.write_bytes(store_bytes([record(pos, stack[0])], [(offline_id(name), hotbar(stack))]))
                self.assertRaises(ValueError, accepted_store, path, stack, fingerprint)


if __name__ == '__main__':
    unittest.main()
