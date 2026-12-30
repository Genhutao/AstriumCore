"""Reject malformed native chest snapshots, menu sizes and stack layouts."""
import hashlib
from pathlib import Path
import struct
import tempfile
import unittest
import uuid

import legacy_chest
from preview_chest import click, menu
from run_preview_build import read_store
from test_native_protocol_gate import varint


def store(box, *, flag=True, player=False):
    head = b'ASTRPRV\x01' + bytes(34) + struct.pack('>H', (0x4000 if flag else 0) | (0x8001 if player else 0))
    if player:
        head += uuid.UUID(int=12).bytes + bytes(72) + b'\x02\x03'
    raw = head + box
    return raw + hashlib.sha256(raw).digest()


class ChestChecks(unittest.TestCase):
    def test_store_modes(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'preview.dat'
            path.write_bytes(store(b'', flag=False))
            self.assertEqual(read_store(path, chest=True)[3], [None] * 27)
            box = b'\x01\x40' + bytes(50) + b'\x07\x01'
            for player in (False, True):
                path.write_bytes(store(box, player=player))
                self.assertRaises(ValueError, read_store, path)
                key, edits, bags, contents = read_store(path, inventory=True, chest=True)
                self.assertEqual((key, edits), ('00' * 32, {}))
                self.assertEqual(contents, [(1, 64)] + [None] * 25 + [(7, 1)])
                self.assertEqual(bags, {uuid.UUID(int=12): [None] * 36 + [(2, 3)]} if player else {})

    def test_signed_but_invalid_chests(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'preview.dat'
            valid = b'\x01\x01' + bytes(52)
            for bad in (store(valid, flag=False), store(valid[:-1]), store(valid + b'\0'),
                        store(bytes(54)), store(b'\1\0' + bytes(52)), store(b'\0\1' + bytes(52)),
                        store(b'\x01\x41' + bytes(52)), store(b'\x08\x01' + bytes(52))):
                path.write_bytes(bad)
                self.assertRaises(ValueError, read_store, path, chest=True, inventory=True)

    def test_all_chest_protocols_and_menu_boundaries(self):
        self.assertEqual(sorted(legacy_chest.LAYOUT), list(range(756, 779)))
        header = b'\x64' + varint(32767) + b'?'
        for p in legacy_chest.LAYOUT:
            item = b'\x01\x07\x40\0' if p < 766 else b'\x40\x07\0\0'
            data = header + item + bytes(62) + item
            self.assertEqual(menu(data, p), (100, 32767, {0: (7, 64), 63: (7, 64)}))
            for body in (data[:-1], data + b'\0', b'\0' + data[1:], b'\x65' + data[1:],
                         b'\x01' + varint(32768) + b'?' + bytes(64),
                         b'\x01\0>' + bytes(64), header + b'\x01\x08\0\0' + bytes(63)):
                self.assertRaises(ValueError, menu, body, p)
        self.assertRaises(ValueError, menu, header + b'\1\1\1\x12\0\0\0\0' + bytes(63), 778)

    def test_click_layout_transition(self):
        head = b'\1\3\0\x3e\0\0\1\0\x3e\0'
        for p in legacy_chest.LAYOUT:
            item = b'\1\2\x10\0' if p < 766 else (b'\x10\2\0\0' if p < 770 else b'\1\2\x10\0\0')
            self.assertEqual(click(p, 3, 62, 0, cursor=(2, 16), changed={62: None}), head + item)


if __name__ == '__main__':
    unittest.main()
