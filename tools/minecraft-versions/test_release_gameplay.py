import gzip
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest
import zlib

from release_chest_storage import read_origin, saved_chests
from release_chunks import palette_values
from release_containers import ChestGame, chest_click, expected_contents, pickup, read_open
from release_gameplay import (Game, TARGETS, alternate_profiles, break_stone, creative_stone, packed_position,
                              place_stone, read_hotbar, saved_hotbar)
from release_packets import Profile
from viaproxy import Payload, encode_varint


def content(protocol, count):
    empty = b'\xff\xff' if protocol <= 401 else b'\0'
    size = b'\x01\x2e' if protocol >= 756 else b'\x00\x2e'
    items = empty * 36 + creative_stone(protocol, count)[2:] + empty * 9
    return b'\0' + size + items + (empty if protocol >= 756 else b'')


def named(value):
    return struct.pack('>H', len(value)) + value


def inventory(stacks):
    inner = b''
    for slot, item, count in stacks:
        inner += (b'\1' + named(b'Slot') + struct.pack('>b', slot) +
                  b'\x08' + named(b'id') + named(item) +
                  b'\3' + named(b'count') + struct.pack('>i', count) + b'\0')
    return b'\x09' + named(b'Inventory') + b'\x0a' + struct.pack('>i', len(stacks)) + inner


class GameplayTests(unittest.TestCase):
    def test_independent_anvil_chest_has_the_exact_stack(self):
        def integer(name, value):
            return b'\x03' + named(name) + struct.pack('>i', value)

        def chunk(stacks):
            items = inventory(stacks).replace(named(b'Inventory'), named(b'Items'), 1)
            chest = (b'\x08' + named(b'id') + named(b'minecraft:chest') + integer(b'x', 10) +
                     integer(b'y', 5) + integer(b'z', 8) + items + b'\0')
            return (b'\x0a\0\0' + integer(b'xPos', 0) + integer(b'zPos', 0) +
                    b'\x09' + named(b'block_entities') + b'\x0a\0\0\0\1' + chest + b'\0')

        stone = (0, b'minecraft:stone', 1)
        with TemporaryDirectory() as scratch:
            path = Path(scratch) / 'r.0.0.mca'
            body = zlib.compress(chunk([stone]))
            header = b'\0\0\2\1' + bytes(8188)
            path.write_bytes(header + (struct.pack('>iB', len(body) + 1, 2) + body).ljust(4096, b'\0'))
            self.assertEqual(saved_chests(read_origin(path), 1, 'deposit')[0]['slots'], [1] + [0] * 26)
            with self.assertRaises(ValueError):
                saved_chests(read_origin(path), 1, 'withdraw')
            path.write_bytes(header + (struct.pack('>iB', len(body) + 2, 2) + body).ljust(4096, b'\0'))
            with self.assertRaises(ValueError):
                read_origin(path)
        for invalid in ([], [stone, stone], [(1, b'minecraft:stone', 1)], [(0, b'minecraft:dirt', 1)]):
            with self.assertRaises(ValueError):
                saved_chests(Payload(chunk(invalid)), 1, 'deposit')

    def test_protocol_pairing_is_one_to_one(self):
        def profiles(protocols):
            return [Profile(str(i), p, {}, {}, {}, {}, {}) for i, p in enumerate(protocols)]
        for protocols in ((340, 778), (340, 755, 778), (340, 404, 404, 765, 774, 774, 778)):
            start = profiles(protocols)
            other = alternate_profiles(start)
            self.assertCountEqual([p.release for p in start], [p.release for p in other])
            self.assertTrue(all(a.protocol != b.protocol for a, b in zip(start, other, strict=True)))
        with self.assertRaises(ValueError):
            alternate_profiles(profiles((340, 340, 778)))

    def test_chest_schedules_keep_every_stack(self):
        for size in (1, 2, 26, 27, 28, 53, 63):
            tops = [[0] * 27 for _ in range((size + 26) // 27)]
            for action, order in (('deposit', reversed(range(size))), ('withdraw', range(size))):
                for i in order:
                    top = tops[i // 27]
                    self.assertEqual(top, expected_contents(i, size, action, after=False))
                    top[i % 27] = i + 1 if action == 'deposit' else 0
                    self.assertEqual(top, expected_contents(i, size, action, after=True))
            self.assertFalse(any(any(top) for top in tops))

    def test_chest_click_eras(self):
        self.assertEqual(chest_click(756, 1, 1, 3), bytes.fromhex('0101000300020000'))
        self.assertEqual(chest_click(755, 1, None, 3), bytes.fromhex('01000300020000'))
        self.assertEqual(chest_click(340, 1, None, 3), bytes.fromhex('01000300000102ffff'))
        self.assertEqual(pickup(340, 1, 54, 7), bytes.fromhex('01003600000100000107000000'))
        self.assertEqual(pickup(754, 1, 3, 0), bytes.fromhex('0100030000020000'))
        with self.assertRaises(ValueError):
            chest_click(756, 1, None, 3)
        with self.assertRaises(ValueError):
            pickup(754, 1, 53, 1)
        self.assertEqual(read_open(Payload(b'\x01\x02\x02{}'), 477), 1)
        with self.assertRaises(ValueError):
            read_open(Payload(b'\x01\x05\x02{}'), 477)

    def test_rejected_click_needs_an_unchanged_menu_before_retry(self):
        profile = Profile('1.21.11', 774, {}, {'OPEN_SCREEN': 1, 'CONTAINER_SET_CONTENT': 2},
                          {'CONTAINER_CLICK': 3, 'CONTAINER_CLOSE': 4,
                           'SET_CREATIVE_MODE_SLOT': 5, 'USE_ITEM_ON': 6}, {}, {})
        def menu(state, slot):
            items = [b'\0'] * 63
            items[slot] = bytes((1, 1, 0, 0))
            return Payload(bytes((1, state, 63)) + b''.join(items) + b'\0')
        class Sender:
            def __init__(self):
                self.sent = []
            def send(self, kind, body):
                self.sent.append((kind, body))
        wire, row = Sender(), {}
        game = ChestGame(profile, 0, 'deposit', 1, reject_stale=True)
        game.started, game.menu = True, 1
        game.observe(2, menu(1, 54), row)
        game.step(wire, {}, row, 0)
        self.assertEqual(wire.sent, [(3, chest_click(774, 1, 0, 0))])
        game.step(wire, {}, row, 0)
        self.assertEqual(len(wire.sent), 1)
        with self.assertRaises(ValueError):
            game.observe(2, menu(2, 0), row)
        self.assertFalse(game.stale_confirmed)
        game.observe(2, menu(2, 54), row)
        game.step(wire, {}, row, 0)
        self.assertEqual(wire.sent[-1], (3, chest_click(774, 1, 2, 0)))
        game.observe(2, menu(3, 0), row)
        self.assertTrue(game.after)

    def test_translated_inventory_boundaries(self):
        for p in (340, 393, 401, 404, 755, 756, 763, 764, 765, 766, 768, 770, 777, 778):
            with self.subTest(protocol=p):
                data = content(p, 17)
                self.assertEqual(read_hotbar(Payload(data), p), 17)
                for body in (data[:-1], data + b'\0', b'\x01' + data[1:]):
                    with self.assertRaises((ValueError, EOFError)):
                        read_hotbar(Payload(body), p)

    def test_inventory_rejects_unsafe_counts_and_metadata(self):
        for count in (0, 65):
            with self.assertRaises(ValueError):
                creative_stone(774, count)
        corrupt = bytearray(content(778, 1))
        corrupt[41] = 2
        with self.assertRaises(ValueError):
            read_hotbar(Payload(corrupt), 778)

    def test_root_inventory_and_actual_slot(self):
        stone = (0, b'minecraft:stone', 9)
        other = (1, b'minecraft:dirt', 2)
        root = b'\x0a\0\0'
        with TemporaryDirectory() as scratch:
            path = Path(scratch) / 'player.dat'
            def put(body):
                path.write_bytes(gzip.compress(root + body + b'\0'))
            put(inventory([other, stone]))
            self.assertEqual(saved_hotbar(path), 9)
            put(inventory([other]))
            self.assertEqual(saved_hotbar(path, allow_empty=True), 0)
            put(b'')
            with self.assertRaises(ValueError):
                saved_hotbar(path, allow_empty=True)
            for invalid in (inventory([other]), inventory([stone, stone]),
                            inventory([stone]) * 2, inventory([(0, b'minecraft:dirt', 9)]),
                            inventory([(0, b'minecraft:stone', 65)]),
                            b'\x0a' + named(b'nested') + inventory([stone]) + b'\0'):
                put(invalid)
                with self.assertRaises(ValueError):
                    saved_hotbar(path)

    def test_action_packet_layouts(self):
        p = (1, 5, -2)
        self.assertEqual(packed_position(404, p), struct.pack('>Q', (1 << 38) + (6 << 26) - 2))
        self.assertEqual(packed_position(477, p), struct.pack('>Q', (2 << 38) - 8192 + 5))
        self.assertEqual(place_stone(393, p)[:10], packed_position(393, (1, 4, -2)) + b'\1\0')
        self.assertEqual(place_stone(477, p)[:10], b'\0' + packed_position(477, (1, 4, -2)) + b'\1')
        self.assertEqual(place_stone(759, p), place_stone(758, p) + b'\1')
        self.assertEqual(place_stone(768, p), place_stone(767, p)[:-1] + b'\0\1')
        self.assertEqual(break_stone(759, p), break_stone(758, p) + b'\1')

    def test_coordinates_are_independent_and_inventory_changes(self):
        self.assertEqual(len(set(TARGETS)), len(TARGETS))
        self.assertGreaterEqual(len(TARGETS), 53)
        profile = Profile('1.21.11', 774, {}, {'BLOCK_UPDATE': 1, 'CONTAINER_SET_CONTENT': 2},
                          {'SET_CREATIVE_MODE_SLOT': 3, 'USE_ITEM_ON': 4, 'PLAYER_ACTION': 5}, {}, {})
        for i in range(53):
            place, remove, check = (Game(profile, i, step) for step in ('place', 'break', 'check'))
            self.assertNotEqual(place.expected, place.written)
            self.assertEqual(place.written, remove.expected)
            self.assertNotEqual(remove.expected, remove.written)
            self.assertEqual(remove.written, check.expected)
            self.assertEqual(place.target, remove.target)
            self.assertEqual(remove.target, check.target)

    def test_target_requires_correct_state_and_position(self):
        profile = Profile('1.21.11', 774, {}, {'BLOCK_UPDATE': 1, 'CONTAINER_SET_CONTENT': 2},
                          {'SET_CREATIVE_MODE_SLOT': 3, 'USE_ITEM_ON': 4, 'PLAYER_ACTION': 5}, {}, {})
        g, row = Game(profile, 0, 'place'), {}
        g.started = True
        g.observe(1, Payload(packed_position(774, TARGETS[1]) + b'\1'), row)
        self.assertFalse(g.updated)
        with self.assertRaises(ValueError):
            g.observe(1, Payload(packed_position(774, TARGETS[0]) + b'\0'), row)
        self.assertFalse(g.updated)
        g.observe(1, Payload(packed_position(774, TARGETS[0]) + b'\1'), row)
        self.assertTrue(g.updated)

    def test_sample_crosses_packed_words(self):
        for protocol in (404, 735, 770):
            width = 5
            index = 12
            word_count = 320 if protocol == 404 else 342
            words = [0] * word_count
            if protocol == 404:
                words[0] = 1 << 60
                words[1] = 1
            else:
                words[1] = 17
            header = bytes([width, 18, *range(18)])
            length = encode_varint(word_count) if protocol < 770 else b''
            sample = {'index': index}
            data = Payload(header + length + struct.pack(f'>{word_count}Q', *words))
            used, blocks = palette_values(data, protocol, sample=sample)
            self.assertEqual((used, blocks, sample['state']), ({0, 17}, 1, 17))
            data.finish()

    def test_repeated_words_are_counted_and_validated(self):
        # Nonzero raw index 1 maps to air. Every repeated entry matters.
        header = bytes((4, 3, 8, 0, 19)) + encode_varint(256)
        body = b'\x11' * 8 * 253 + b'\x00' * 8 * 2 + b'\x22' * 8
        for p in (340, 404, 735, 756):
            sample = {'index': 4095}
            used, count = palette_values(Payload(header + body), p, sample=sample)
            self.assertEqual((used, count, sample['state']), ({0, 8, 19}, 48, 19))
            with self.assertRaises(ValueError):
                palette_values(Payload(header + body[:-1] + b'\x23'), p)


if __name__ == '__main__':
    unittest.main()
