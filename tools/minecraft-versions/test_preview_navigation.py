"""Offline invariants of the native preview evidence readers."""

import hashlib
import os
import struct
import tempfile
from pathlib import Path
import unittest
import zipfile

from release_chunks import read_chunk
from run_preview_navigation import (RELEASES, VERSIONS, check_flat, check_light, legacy_profile,
                                    legacy_window, preview_registry, stored_legacy_chunks)
from verify_legacy_preview import STOCK, stock_classpath
from viaproxy import Payload, encode_varint


def classic_flat(protocol):
    states = (0, 112, 48, 32) if protocol == 340 else (0, 33, 10, 9)
    if protocol >= 759:
        states = (0, {759: 74, 760: 74, 761: 76}.get(protocol, 79 if protocol < 768 else 85), 10, 9)
    if protocol >= 777:
        states = (0, 88, 10, 9)
    data = b'\x04\x04' + bytes(states) + (encode_varint(256) if protocol < 770 else b'')
    data += b''.join(bytes([17 * value]) * 128 for value in [1, 2, 2, 3] + [0] * 12)
    prefix = struct.pack('>ii', -2, -3)
    if 755 <= protocol < 757:
        prefix += struct.pack('>BQ', 1, 1)
    elif protocol < 755:
        prefix += b'\x01\x01' + (b'\x01' if 735 <= protocol < 751 else b'')
    if protocol >= 477:
        if protocol >= 735:
            words = [sum(4 << (9 * i) for i in range(min(7, 256 - offset)))
                     for offset in range(0, 256, 7)]
        else:
            heights = sum(4 << (9 * column) for column in range(256))
            words = [heights >> (64 * i) & ((1 << 64) - 1) for i in range(36)]
        if protocol >= 770:
            prefix += b'\x03'
            for kind in (1, 4, 5):
                prefix += struct.pack('>BB37Q', kind, 37, *words)
        else:
            prefix += b'\x0a\0\0' if protocol < 764 else b'\x0a'
            for name in (b'MOTION_BLOCKING', b'WORLD_SURFACE'):
                prefix += b'\x0c' + struct.pack('>H', len(name)) + name
                prefix += struct.pack(f'>I{len(words)}Q', len(words), *words)
            prefix += b'\0'
        data = struct.pack('>H', 1024) + (bytes(2) if protocol >= 775 else b'') + data
    else:
        data += bytes(2560) + b'\xff' * 1536
    if protocol >= 757:
        plains = bytes(2 if protocol >= 770 else 3) if protocol >= 766 else b'\0\x01\0'
        data += plains + (bytes(6 if protocol >= 775 else 4 if protocol >= 770 else 5) + plains) * 15
        masks = b''.join(struct.pack('>BQ', 1, n) if n else b'\0'
                         for n in (0x3fffe, 0, 1, 0x3ffff))
        if protocol >= 777:
            masks = bytes.fromhex('03 fe ff 03 00 01 01 03 ff ff 03')
        light = (b'\x01' if protocol < 763 else b'') + masks + b'\x11'
        light += encode_varint(2048) + bytes(512) + b'\xff' * 1536
        light += (encode_varint(2048) + b'\xff' * 2048) * 16 + b'\0'
        return prefix + encode_varint(len(data)) + data + b'\0' + light
    if protocol >= 751:
        prefix += encode_varint(1024) + b'\x01' * 1024
    elif protocol >= 573:
        prefix += bytes.fromhex('00000001') * 1024
    else:
        data += (b'\x01' if protocol == 340 else bytes.fromhex('00000001')) * 256
    return prefix + encode_varint(len(data)) + data + b'\x00'


class PreviewNavigationTests(unittest.TestCase):
    def test_each_selected_protocol_is_independent(self):
        self.assertEqual(STOCK.keys(), RELEASES.keys())
        self.assertEqual(RELEASES['1.16.4'], RELEASES['1.16.5'])
        self.assertNotEqual(STOCK['1.16.4'], STOCK['1.16.5'])
        self.assertEqual(RELEASES['1.18'], RELEASES['1.18.1'])
        self.assertNotEqual(STOCK['1.18'], STOCK['1.18.1'])
        for left, right in (('1.19.1', '1.19.2'), ('1.20', '1.20.1'), ('1.20.3', '1.20.4'),
                            ('1.20.5', '1.20.6'), ('1.21', '1.21.1'), ('1.21.2', '1.21.3'),
                            ('1.21.7', '1.21.8'), ('1.21.9', '1.21.10'),
                            ('26.1', '26.1.1'), ('26.1.1', '26.1.2')):
            self.assertEqual(RELEASES[left], RELEASES[right])
            self.assertNotEqual(STOCK[left], STOCK[right])
        for protocol in VERSIONS:
            profile = legacy_profile(protocol)
            self.assertEqual(profile.protocol, protocol)
            if protocol == 340:
                expected = 0x20, 0x0e
            elif protocol <= 404:
                expected = 0x22, 0x11
            elif protocol < 735:
                expected = 0x21 if protocol <= 498 else 0x22, 0x12
            elif protocol < 755:
                expected = 0x21 if protocol < 751 else 0x20, 0x13
            elif protocol < 759:
                expected = 0x22, 0x12
            elif protocol < 764:
                expected = {759: (0x1f, 0x14), 760: (0x21, 0x15), 761: (0x20, 0x14),
                            762: (0x24, 0x15), 763: (0x24, 0x15)}[protocol]
            elif protocol < 766:
                expected = 0x25, 0x17 if protocol == 764 else 0x18
            elif protocol < 768:
                expected = 0x27, 0x1b
            elif protocol < 770:
                expected = 0x28, 0x1d
            elif protocol < 773:
                expected = 0x27, 0x1d if protocol == 770 else 0x1e
            elif protocol < 775:
                expected = 0x2c, 0x1e
            else:
                expected = 0x2e if protocol >= 777 else 0x2d, 0x1f
            self.assertEqual((profile.chunk, profile.move), expected)
        for protocol in (392, 402, 734, 737, 752, 778, 779):
            with self.assertRaises(ValueError):
                legacy_profile(protocol)

    def test_flat_layer_values_and_biome_width(self):
        for protocol in VERSIONS:
            with self.subTest(protocol=protocol):
                body = classic_flat(protocol)
                check_flat(body, protocol)
                row = read_chunk(Payload(body), protocol,
                                 section_count=16 if protocol >= 755 else None)
                if protocol >= 755:
                    with self.assertRaises(ValueError):
                        read_chunk(Payload(body), protocol, section_count=24)
                self.assertEqual(row['nonzero_blocks'], 1024)
                self.assertEqual(row['biome_entries'], 1024 if protocol >= 573 else 256)
                if protocol >= 757:
                    self.assertEqual(row['light_sections'], (17, 0))
                    self.assertEqual(row['sections'], 16)
                bedrock = 79 if protocol >= 762 else 76 if protocol == 761 else 74 if protocol >= 759 else 33
                if protocol >= 768:
                    bedrock = 88 if protocol >= 777 else 85
                self.assertEqual(row['state_ids'], [32, 48, 112] if protocol == 340 else [9, 10, bedrock])
                for index in (15, 30, 61, 638, -2, -1):
                    changed = bytearray(body)
                    changed[index] ^= 1
                    with self.assertRaises(ValueError):
                        check_flat(changed, protocol)
                with self.assertRaises(ValueError):
                    check_flat(body, 393 if protocol == 340 else 340)

    def test_bundle_digest_and_isolated_filenames(self):
        with tempfile.TemporaryDirectory() as base:
            root = Path(base)
            jar = root / 'bundle.jar'
            payload = b'only a fixture'
            digest = hashlib.sha256(payload).hexdigest()
            with zipfile.ZipFile(jar, 'w') as z:
                for folder, label in (('versions', '26.1'), ('libraries', 'test-library')):
                    z.writestr(f'META-INF/{folder}.list', f'{digest}\t{label}\t../external.jar\n')
                    z.writestr(f'META-INF/{folder}/../external.jar', payload)
            with tempfile.TemporaryDirectory(dir=root) as scratch:
                paths = stock_classpath(jar, '26.1', 775, Path(scratch)).split(os.pathsep)
                self.assertEqual(list(map(Path, paths)), [Path(scratch) / f'{i:03}.jar' for i in range(2)])
                self.assertFalse((root / 'external.jar').exists())
            with self.assertRaisesRegex(ValueError, 'wrong nested server release'):
                stock_classpath(jar, '26.2', 776, root)
            with zipfile.ZipFile(jar, 'w') as z:
                z.writestr('META-INF/versions.list', f'{digest}\t26.1\tone.jar\n')
                z.writestr('META-INF/versions/one.jar', payload + b'changed')
            with self.assertRaisesRegex(ValueError, 'wrong bundled digest'):
                stock_classpath(jar, '26.1', 775, root)

    def test_26_3_rejects_stale_palette_fluids_and_light_mask_format(self):
        original = classic_flat(777)
        sections = Payload(original)
        sections.read(8 + 895)
        sections.varint()
        start = sections.offset
        for offset, value in ((start + 3, 1), (start + 7, 85)):
            corrupted = bytearray(original)
            corrupted[offset] = value
            with self.assertRaises(ValueError):
                check_flat(corrupted, 777)
        with self.assertRaises(ValueError):
            read_chunk(Payload(original), 776, section_count=16)
        with self.assertRaises(ValueError):
            read_chunk(Payload(classic_flat(776)), 777, section_count=16)

    def test_separate_light_validates_coordinates_masks_arrays_and_exhaustion(self):
        point = (-2, -3)
        prefix = b''.join(encode_varint(n & 0xffffffff)
                          for n in (*point, 0x3fffe, 0, 1, 0x3ffff))
        sky = b'\xff' * 2048
        body = (prefix + encode_varint(2048) + bytes(512) + sky[512:] +
                (encode_varint(2048) + sky) * 16)
        check_light(Payload(body), point)
        coords = len(encode_varint(point[0] & 0xffffffff) + encode_varint(point[1] & 0xffffffff))
        check_light(Payload(body[:coords] + b'\x01' + body[coords:]), point, 735)
        masks = b''.join(struct.pack('>BQ', 1, n) if n else b'\0'
                         for n in (0x3fffe, 0, 1, 0x3ffff))
        header = body[:coords] + b'\x01' + masks
        arrays = body[len(prefix):] + b'\0'
        check_light(Payload(header + b'\x11' + arrays), point, 755)
        for invalid in (header + b'\x10' + arrays, header + b'\x11' + arrays[:-1] + b'\x01'):
            with self.assertRaises(ValueError):
                check_light(Payload(invalid), point, 755)
        with self.assertRaises(ValueError):
            check_light(Payload(body), point, 735)
        for offset in (0, 5, 10, 14, len(prefix), len(prefix) + 2, len(prefix) + 514, -1):
            corrupted = bytearray(body)
            corrupted[offset] ^= 1
            with self.assertRaises(ValueError):
                check_light(Payload(corrupted), point)
        for bad in (body + b'\0', body[:-1]):
            with self.assertRaises(ValueError):
                check_light(Payload(bad), point)

    def test_preview_registry_rejects_duplicate_or_unbounded_entries(self):
        root = b'\x0a\0\0'
        entry = b'\x01\0\x01a\x01'
        self.assertEqual(preview_registry(Payload(root + entry + b'\0')), {'a': 1})
        for bad in (entry + entry, b'\x0a\0\x01a' * 8, b'\x09\0\x01a\x0a\x7f\xff\xff\xff',
                    b'\x08\0\x01a\xff\xff', b'\x0b\0\x01a'):
            with self.assertRaises(ValueError):
                preview_registry(Payload(root + bad + b'\0'))

    def test_legacy_region_entries_are_signed_and_sparse(self):
        with tempfile.TemporaryDirectory() as base:
            root = Path(base)
            directory = root / 'region'
            directory.mkdir()
            offsets = [0] * 1024
            for index in (0, 1, 32, 1023):
                offsets[index] = 0x201
            (directory / 'r.-1.-2.mca').write_bytes(struct.pack('>1024I', *offsets))
            positions = stored_legacy_chunks(root)
            self.assertEqual(positions, {(-32, -64), (-31, -64), (-32, -63), (-1, -33)})
            self.assertEqual(legacy_window((-32, -64), positions),
                             {(-32, -64), (-31, -64), (-32, -63)})


if __name__ == '__main__':
    unittest.main()
