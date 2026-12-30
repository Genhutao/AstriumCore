"""Independent checks for untrusted build responses and persisted 26.4 edits."""
import hashlib
from pathlib import Path
import struct
import tempfile
import unittest
import uuid

from release_gameplay import packed_position
from run_preview_build import (ACK, ALICE, BLOCK, BuildWire, GROUND, HELD, INITIAL, MENU, P, Q,
                               SAVED_BAR, canonical_bar, read_response, read_store, unpack_point)
from verify_preview_build import expected_traffic


def record(point, item):
    return packed_position(778, point) + bytes([item])


def store_bytes(blocks, bars=(), *, expanded=False):
    raw = b'ASTRPRV\x01' + bytes(32) + struct.pack('>H', len(blocks)) + b''.join(blocks)
    raw += struct.pack('>H', len(bars) | (0x8000 if expanded else 0))
    for key, bar in bars:
        raw += key.bytes + b''.join(bytes(item or (0, 0)) for item in bar)
    return raw + hashlib.sha256(raw).digest()


class BuildChecks(unittest.TestCase):
    def test_extended_inventory_and_old_hotbar(self):
        key = uuid.UUID(int=1)
        slots = SAVED_BAR + [None] * 28
        full = slots.copy()
        full[9], full[35], full[36] = (1, 64), (2, 5), (7, 3)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'preview.dat'
            path.write_bytes(store_bytes([], [(key, SAVED_BAR)]))
            self.assertEqual(read_store(path, inventory=True)[2][key], slots)
            path.write_bytes(store_bytes([], [(key, full)], expanded=True))
            self.assertEqual(read_store(path, inventory=True)[2][key], full)
            for bad in (store_bytes([], expanded=True),
                        store_bytes([], [(key, slots)], expanded=True),
                        store_bytes([], [(key, full)], expanded=False),
                        store_bytes([], [(key, full[:-1] + [(1, 65)])], expanded=True),
                        store_bytes([], [(key, full[:-1] + [(2, 0)])], expanded=True)):
                path.write_bytes(bad)
                self.assertRaises(ValueError, read_store, path, inventory=True)

    def test_signed_position_boundaries_and_updates(self):
        for point in ((-33554432, -64, -33554432), (33554431, 319, 33554431), (-1, -1, -1), GROUND):
            raw = packed_position(778, point)
            self.assertEqual(unpack_point(int.from_bytes(raw, 'big')), point)
            self.assertEqual(read_response(BLOCK, raw + b'\t'), [BLOCK, list(point), 9])
        for y in (-65, 320):
            self.assertRaises(ValueError, read_response, BLOCK, record((0, y, 0), 1))

    def test_inventory_counters_and_batch_integrity(self):
        wire = BuildWire(None, ALICE, [], '00-' + ALICE)
        payload = b'\0\x01.' + bytes(36) + bytes((64, 1)) + bytes(12)
        wire.apply(MENU, payload, b'')
        self.assertEqual(wire.bar, canonical_bar(INITIAL))
        self.assertRaises(ValueError, wire.apply, MENU, payload, b'')
        self.assertRaises(ValueError, read_response, MENU, payload[:-1])
        self.assertRaises(ValueError, read_response, MENU, payload[:40] + b'\x08' + payload[41:])
        self.assertRaises(ValueError, read_response, ACK, b'\x01\0')
        self.assertRaises(ValueError, read_response, HELD, b'\x09')
        wire.inside_batch = True
        self.assertRaises(ValueError, wire.apply, BLOCK, record(P, 1), b'')

    def test_storage_checksum_order_and_limits(self):
        key = uuid.UUID(int=1)
        valid = store_bytes([record(P, 1), record(Q, 7)], [(key, SAVED_BAR)])
        invalid = [
            valid[:-2], bytes([valid[0] ^ 1]) + valid[1:], valid[:-1] + bytes([valid[-1] ^ 1]),
            store_bytes([record(P, 1), record(P, 1)]),
            store_bytes([record(Q, 7), record(P, 1)]),
            store_bytes([record((0, 320, 1), 1)]),
            store_bytes([record(Q, 8)]), store_bytes([record(Q, 0)]),
            store_bytes([], [(key, SAVED_BAR), (key, SAVED_BAR)]),
            store_bytes([], [(key, INITIAL)]),
            store_bytes([], [(key, [(7, 65)] + [None] * 8)]),
            store_bytes([], [(key, [(0, 1)] + [None] * 8)])]
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'preview.dat'
            path.write_bytes(valid)
            self.assertEqual(read_store(path), ('00' * 32, {P: 1, Q: 7}, {key: SAVED_BAR}))
            for case in invalid:
                path.write_bytes(case)
                self.assertRaises(ValueError, read_store, path)

    def test_restart_specification(self):
        case = '00-' + ALICE
        sent, received = expected_traffic('remove', case)
        self.assertEqual(len(sent), 2)
        self.assertEqual(received[1], [MENU, 1, canonical_bar(SAVED_BAR)])
        self.assertEqual(received[-1], [MENU, 3, canonical_bar(INITIAL)])
        self.assertEqual(received[2:6], [[BLOCK, list(point), state]
                                        for layer in ((1, 7), (0, 0)) for point, state in zip((P, Q), layer)])


if __name__ == '__main__':
    unittest.main()
