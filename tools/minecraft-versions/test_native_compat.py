"""Pure offline checks for the writable compatibility runners and their evidence."""
import gzip
import json
from pathlib import Path
import struct
import tempfile
import unittest

from generate_native773 import (DIGESTS, KEYS, NAMED_RECIPES, PATCHES, RECIPE_PACKET, SOURCE, SOURCE_767, canonical_tags, named_recipes,
                                pairing, stock_source)
from native_stations import CHEST, chest_contents, click as menu_click
from release_wire import player_loaded_marker
from run_native773 import (EXTRA_RELEASES, NEIGHBOURS, RELEASE_PROTOCOL, STARS, TABLES, TARGET,
                           captured_config, predicted_stack, roles_for)
from run_native_matrix import check_stock, pairs, profiles
from run_native_mixed import GOLD_ITEM, GOLD_STATE, PLAYER, connection, read_posture
from run_native_pocket import ITEMS, MUSHROOM_STEW, STEW_IDS, VERSIONS, click, variants, versions_for
from run_play393_dual import sha256_file
from run_release_play import net_log
from viaproxy import Payload, encode_string, encode_varint


class NativeProfiles(unittest.TestCase):
    def test_legacy_effect_display_fields(self):
        from effect_compat_probe import check_update

        for p in range(755, 779):
            with self.subTest(protocol=p):
                raw = b'\xff' if p < 766 else encode_varint(255)
                ticks = 32767 if p <= 758 else 80_000
                flags = b'\x06' if p <= 765 else b'\x0e'
                trailer = b'\0' if 759 <= p <= 765 else b''
                correct = raw + encode_varint(ticks) + flags + trailer
                self.assertEqual(check_update(Payload(correct), p, 'haste')['level'], 255)
                end = 32767 if p <= 758 else 2147483647 if p < 762 else 0xffffffff
                infinite = b'\x7f' + encode_varint(end) + flags + trailer
                self.assertEqual(check_update(Payload(infinite), p, 'night_vision')['duration'], end)
                for invalid in (correct[:-1], correct + b'\0', raw + encode_varint(ticks) + b'\x07' + trailer,
                                raw + encode_varint(10) + flags + trailer, b'\x00' + correct[1:]):
                    self.assertRaises(ValueError, check_update, Payload(invalid), p, 'haste')

    def test_mixed_posture_serializer_per_observer(self):
        # Shared flags + Pose, excluding the entity id. These are the
        # distinct metadata layouts captured on the 765 and 766 clients.
        ordinary = bytes.fromhex('00 00 02 06 14 05 ff')
        shifted = bytes.fromhex('00 00 02 06 15 05 ff')
        expected = {755: bytes.fromhex('00 00 02 06 12 05 ff'), 756: bytes.fromhex('00 00 02 06 12 05 ff'),
                    757: bytes.fromhex('00 00 02 06 12 05 ff'), 758: bytes.fromhex('00 00 02 06 12 05 ff'),
                    759: bytes.fromhex('00 00 02 06 12 05 ff'), 760: bytes.fromhex('00 00 02 06 12 05 ff'),
                    761: bytes.fromhex('00 00 02 06 13 05 ff'),
                    762: ordinary, 763: ordinary, 764: ordinary, 765: ordinary, 766: shifted, 767: shifted,
                    768: shifted, 769: shifted, 770: shifted, 771: shifted,
                    772: shifted, 773: ordinary, 774: ordinary, 775: ordinary,
                    776: ordinary, 777: ordinary, 778: ordinary}
        self.assertEqual(set(expected), set(RELEASE_PROTOCOL.values()))
        for protocol, data in expected.items():
            with self.subTest(protocol=protocol):
                self.assertEqual(read_posture(protocol, data), (2, 5))
                self.assertEqual(read_posture(protocol, data[:2] + b'\x08' + data[3:5] + b'\0\xff'), (8, 0))
                for other in set(expected.values()) - {data}:
                    self.assertRaisesRegex(ValueError, 'Pose serializer', read_posture, protocol, other)
                for bad in (data[:-1], data + b'\0', data[:5] + b'\x80\xff', data[:3] + b'\x07' + data[4:]):
                    self.assertRaises(ValueError, read_posture, protocol, bad)

    def test_join_registry_before_configuration(self):
        def packet(pid, body=b''):
            return struct.pack('>cII', b'C', pid, len(body)) + body

        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'wire.gz'
            prefix = packet(3, encode_varint(256)) + packet(2)
            world = bytes(7) + b'\1' + encode_string('minecraft:overworld')
            registry = bytes.fromhex('0a0000030001610000000700')
            join = packet(0x28, world + registry)
            flags = packet(0x6b, b'\1' + encode_string('minecraft:vanilla'))
            tags = packet(0x6e, b'\0')
            path.write_bytes(gzip.compress(prefix + join + flags + tags))
            self.assertEqual(captured_config(path, 763), registry + b'\x02\x6e\0')
            self.assertRaises(ValueError, captured_config, path, 761)
            old = packet(0x24, world + registry) + packet(0x67, b'\1' + encode_string('minecraft:vanilla'))
            path.write_bytes(gzip.compress(prefix + old + packet(0x6a, b'\0')))
            self.assertEqual(captured_config(path, 761), registry + b'\x02\x6a\0')
            self.assertRaises(ValueError, captured_config, path, 762)
            older = packet(0x25, world + registry) + packet(0x6b, b'\0')
            path.write_bytes(gzip.compress(prefix + older))
            self.assertEqual(captured_config(path, 760), registry + b'\x02\x6b\0')
            self.assertRaises(ValueError, captured_config, path, 761)
            path.write_bytes(gzip.compress(prefix + old + packet(0x6b, b'\0')))
            self.assertRaises(ValueError, captured_config, path, 760)
            first = packet(0x25, world + registry)
            for unexpected in (packet(0x67, b'\1' + encode_string('minecraft:vanilla')), packet(0x6a, b'\0')):
                path.write_bytes(gzip.compress(prefix + first + unexpected + packet(0x6b, b'\0')))
                self.assertRaisesRegex(ValueError, 'immediately', captured_config, path, 760)
            first = packet(0x23, world + registry)
            path.write_bytes(gzip.compress(prefix + first + packet(0x68, b'\0')))
            self.assertEqual(captured_config(path, 759), registry + b'\x02\x68\0')
            self.assertRaises(ValueError, captured_config, path, 760)
            path.write_bytes(gzip.compress(prefix + first + packet(0x6b, b'\0')))
            self.assertRaisesRegex(ValueError, 'immediately', captured_config, path, 759)
            holder = bytes.fromhex('0a0000010007736b796c6974650100')
            tags118 = packet(0x67, b'\0')
            old = packet(0x26, world + registry + holder)
            path.write_bytes(gzip.compress(prefix + old + tags118))
            for p in (757, 758):
                self.assertEqual(captured_config(path, p), registry + holder + b'\x02\x67\0')
            self.assertRaises(ValueError, captured_config, path, 759)
            for p in (755, 756):
                path.write_bytes(gzip.compress(prefix + old + tags118))
                self.assertRaises(ValueError, captured_config, path, p)
                path.write_bytes(gzip.compress(prefix + old + packet(0x66, b'\0')))
                self.assertEqual(captured_config(path, p), registry + holder + b'\x02\x66\0')
            for missing in (b'', holder[3:], holder[:-1]):
                path.write_bytes(gzip.compress(prefix + packet(0x26, world + registry + missing) + tags118))
                for p in (757, 758):
                    self.assertRaises(ValueError, captured_config, path, p)
            for bad in (flags + join + tags, join + tags, join + flags + flags + tags,
                        packet(0x28, world + b'\x0a\0') + flags + tags,
                        join + packet(0x6b, b'\0') + tags):
                path.write_bytes(gzip.compress(prefix + bad))
                self.assertRaises(ValueError, captured_config, path, 763)

    def test_version_grid(self):
        self.assertEqual(len(KEYS), 19)
        self.assertEqual(set(PATCHES), set(DIGESTS))
        self.assertEqual(set(NEIGHBOURS), set(TABLES))
        self.assertEqual(set(VERSIONS), set(RELEASE_PROTOCOL))
        for mapping in [GOLD_ITEM, GOLD_STATE, PLAYER, ITEMS, STEW_IDS, MUSHROOM_STEW, STARS, CHEST]:
            self.assertEqual(set(mapping), set(TABLES) | {774})
        for p, target in TARGET.items():
            self.assertEqual(RELEASE_PROTOCOL[target], p)
            self.assertNotIn(p, NEIGHBOURS[p])
            observed = {v for i in range(3) for _, v in roles_for(p, i)}
            expected = {v for v in VERSIONS if RELEASE_PROTOCOL[v] in (774, p)}
            self.assertEqual(observed, expected)
            for v in EXTRA_RELEASES.get(p, ()):
                self.assertEqual(sum(name == v for i in range(3) for _, name in roles_for(p, i)), 1)

    def test_restarts_switch_protocol_and_cover_each_patch(self):
        for minimum in PATCHES:
            tables = profiles(minimum, Path('offline'))
            versions = versions_for(tables)
            first, second = (dict(variants(i, versions)) for i in (0, 1))
            self.assertEqual(set(first.values()), set(versions))
            self.assertEqual(set(second.values()), set(versions))
            self.assertEqual(first.keys(), second.keys())
            self.assertTrue(all(RELEASE_PROTOCOL[first[k]] != RELEASE_PROTOCOL[second[k]] for k in first))
            mixed = pairs(tables)
            self.assertEqual(len(mixed), len(set(mixed)))
            self.assertTrue(all(a < 774 < b for a, b in mixed))
            self.assertEqual(set(tables), {p for pair in mixed for p in pair})

    def test_pre_hash_and_modern_click_order(self):
        self.assertEqual(predicted_stack((1161, 6), 769), b'\6' + encode_varint(1161) + b'\0\0')
        self.assertEqual(predicted_stack((1172, 6), 770), b'\1' + encode_varint(1172) + b'\6\0\0')
        self.assertEqual(predicted_stack((1103, 6), 765), b'\1' + encode_varint(1103) + b'\6\0')
        for p in range(755, 779):
            self.assertEqual(predicted_stack(None, p), b'\0')
            self.assertEqual(click(p, 1, 42, 1, 2, carried=(1, 12), changed=[(36, None)]),
                             (b'\0' if p == 755 else b'\0\1') + b'\0\x2a\1\2\1\0\x24\0' + predicted_stack((1, 12), p))

    def test_shared_chest_preserves_every_neighbour_across_release_switches(self):
        phases = [list(variants(step, VERSIONS)) for step in (0, 1)]
        count = len(VERSIONS)
        actual = {}
        for step, roles in enumerate(phases):
            for owner, (_, release) in enumerate(roles):
                protocol = RELEASE_PROTOCOL[release]
                for after in (False, True):
                    if after:
                        if step:
                            self.assertEqual(actual.pop(owner), owner + 1)
                        else:
                            actual[owner] = owner + 1
                    want = {slot % 27: (STARS[protocol], amount) for slot, amount in actual.items()
                            if slot // 27 == owner // 27}
                    self.assertEqual(chest_contents(protocol, owner, count, step, after), want)
        self.assertEqual(actual, {})
        for owner, players in [(-1, 1), (0, 0), (1, 1), (0, 55)]:
            self.assertRaises(ValueError, chest_contents, 774, owner, players, 0, True)

    def test_station_slot_predictions_and_header_bounds(self):
        for p in STARS:
            item = STARS[p], 4
            data = menu_click(p, 2, 1, 3, 1, 2, changed=[(3, item), (55, None)])
            header = b'\2' if p == 755 else b'\2\1'
            self.assertEqual(data, header + b'\0\3\1\2\2\0\3' + predicted_stack(item, p) + b'\0\x37\0\0')
        for window, state in [(-1, 1), (128, 2), (0, -1), (1, 32768)]:
            self.assertRaises(ValueError, menu_click, 774, window, state, 1)

    def test_old_chunk_identity_includes_y_and_sparse_biomes(self):
        from protocol756 import chunk_entities

        def entity(x=-1, y=-64, z=34):
            return (b'\x0a\0\0\x08\0\x02id\0\x0eminecraft:sign' +
                    b''.join(struct.pack('>BHci', 3, 1, k, val) for k, val in
                             ((b'x', x), (b'y', y), (b'z', z))) + b'\1\0\1A\1\0')

        def body(*tags, biome=175, bits=1):
            return (struct.pack('>iiBQ', -1, 2, 1, bits) + b'\x0a\0\0\0' + encode_varint(1536) +
                    encode_varint(biome) * 1536 + b'\0' + encode_varint(len(tags)) + b''.join(tags))

        self.assertEqual(chunk_entities(body(entity()), 24),
                         {(-1, -64, 34): ('minecraft:sign', b'\x0a\0\0\1\0\1A\1\0')})
        for bad in (body(entity(x=0)), body(entity(y=-65)), body(entity(z=-1)), body(entity(), entity()),
                    body(entity(), bits=2), body(entity(), biome=128), body(entity(), biome=176),
                    body(entity()) + b'\0', body(entity()[:-1]), body(entity().replace(b'id', b'xx'))):
            self.assertRaises(ValueError, chunk_entities, bad, 24)

    def test_player_loaded_is_required_only_on_the_wire_that_has_it(self):
        direct = {'enums': {'source': 'official server report'}}
        self.assertEqual(player_loaded_marker(dict(direct, protocol=766)), 'player_loaded=no')
        self.assertEqual(player_loaded_marker(dict(direct, protocol=767)), 'player_loaded=no')
        self.assertEqual(player_loaded_marker(dict(direct, protocol=768)), 'player_loaded=no')
        self.assertEqual(player_loaded_marker(dict(direct, protocol=769)), 'player_loaded=yes')
        self.assertEqual(player_loaded_marker({'protocol': 768}), 'player_loaded=yes')  # ViaProxy backend

    def test_classic_protocols_cannot_identify_as_one_another_or_join_tall_maps(self):
        classic = {735: ('1.16',), 736: ('1.16.1',), 751: ('1.16.2',), 753: ('1.16.3',), 754: ('1.16.4', '1.16.5')}
        self.assertEqual(len({DIGESTS[p] for p in classic}), len(classic))
        self.assertNotIn(752, PATCHES)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for protocol, names in classic.items():
                self.assertEqual(PATCHES[protocol], names)
                self.assertNotIn(protocol, TABLES)
                self.assertNotIn(protocol, TARGET)
                self.assertEqual(RECIPE_PACKET[protocol], 0x5a)
                for release in (v for group in classic.values() for v in group):
                    self.assertNotIn(release, RELEASE_PROTOCOL)
                    for path in SOURCE, SOURCE.with_name('protocol765_mojang.java'):
                        if release not in names:
                            self.assertRaises(ValueError, stock_source, path, protocol, root, release)
                        else:
                            rendered = stock_source(path, protocol, root, release).read_text('utf8')
                            symbol = 'o' if protocol <= 736 else 'w'
                            version = 'w.b()' if protocol == 754 else f'{symbol}.a().getProtocolVersion()'
                            self.assertIn(f'{version} == {protocol}', rendered)
                            self.assertIn(f'{symbol}.a().getName()', rendered)

    def test_early_1_16_wire_does_not_alias_newer_names(self):
        import protocol735
        import protocol754
        from protocol765 import packet_report

        self.assertEqual(len(protocol735.WIRE_KEYS), 139)
        self.assertEqual(protocol735.WIRE_KEYS['ob'], 'section_blocks_update')
        self.assertEqual(protocol735.WIRE_KEYS['sb'], 'recipe_book')
        self.assertEqual(protocol754.WIRE_KEYS['sb'], 'accept_teleportation')
        self.assertNotIn('recipe_book_change_settings', protocol735.WIRE_KEYS.values())
        self.assertEqual(protocol735.state('minecraft:iron_chain', (('waterlogged', 'true'),)),
                         ('minecraft:iron_chain', (('axis', 'y'), ('waterlogged', 'true'))))
        self.assertEqual(protocol735.state('minecraft:lantern', (('hanging', 'false'),)),
                         ('minecraft:lantern', (('hanging', 'false'), ('waterlogged', 'false'))))
        self.assertRaises(ValueError, protocol735.state, 'minecraft:iron_chain', (('axis', 'x'),))
        self.assertRaises(ValueError, protocol735.state, 'minecraft:soul_lantern', (('waterlogged', 'true'),))
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / 'classes.txt'
            path.write_text('PLAY SERVERBOUND 0 ra\n', 'ascii')
            self.assertRaises(ValueError, packet_report, path, 735)
            path.write_text('PLAY SERVERBOUND 0 ra\nPLAY SERVERBOUND 1 ra\n', 'ascii')
            self.assertRaises(ValueError, packet_report, path, 736)

    def test_stock_source_uses_actual_patch(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for version, player in [('1.20.5', 'dct'), ('1.20.6', 'dcu')]:
                source = stock_source(SOURCE, 766, root, version).read_text('utf8')
                self.assertIn('Registry766Catalog.write(output, layers)', source)
                self.assertIn(player + '.c.b()', source)
                verifier = stock_source(SOURCE.with_name('protocol773_mojang.java'), 766, root, version)
                self.assertIn('roundTrip(ajj.a, id, body', verifier.read_text('utf8'))
            self.assertRaises(ValueError, stock_source, SOURCE, 766, root, '1.20.4')
            for version in ('1.21', '1.21.1'):
                self.assertEqual(stock_source(SOURCE, 767, root, version), SOURCE_767)
            self.assertRaises(ValueError, stock_source, SOURCE, 767, root, '1.21.2')
            self.assertIn('die.c, false', stock_source(SOURCE, 768, root, '1.21.2').read_text('utf8'))
            self.assertIn('dif.c, false', stock_source(SOURCE, 768, root, '1.21.3').read_text('utf8'))
            self.assertRaises(ValueError, stock_source, SOURCE, 768, root, '1.21.4')

    def test_unrepresentable_ids_are_explicit(self):
        raw, info = pairing(['one', 'two', 'three'], ['three', 'one'])
        self.assertEqual(raw, b'\0\3\0\2\0\1\xff\xff\0\0')
        self.assertEqual(info['unsupported'], ['two'])
        raw, info = pairing(['one', 'two'], ['two', 'one'], {'one'})
        self.assertEqual(raw, b'\0\2\0\2\xff\xff\0\0')
        self.assertEqual(info['unsupported'], ['one'])
        self.assertRaises(ValueError, pairing, ['one', 'two'], ['one', 'one'])

    def test_named_catalog_rejects_missing_or_duplicate_keys(self):
        for protocol, (count, _) in NAMED_RECIPES.items():
            with self.subTest(protocol=protocol):
                self.rejected_catalog(protocol, count)

    def rejected_catalog(self, protocol, count):
        with tempfile.TemporaryDirectory() as directory:
            versions = [Path(directory) / v for v in PATCHES[protocol]]
            for version in versions:
                folder = version / 'registry'
                folder.mkdir(parents=True)
                kind = encode_varint(RECIPE_PACKET[protocol])
                (folder / 'recipes.bin').write_bytes(kind + encode_varint(count))
                (folder / 'recipes.txt').write_text('minecraft:chain\n' * count, encoding='ascii')
            self.assertRaisesRegex(ValueError, f'invalid {protocol} recipe catalog', named_recipes, versions, protocol)
            (versions[0] / 'registry/recipes.bin').write_bytes(kind + encode_varint(count - 1))
            error = 'patch release recipes.bin mismatch' if len(versions) > 1 else f'invalid {protocol} recipe catalog'
            self.assertRaisesRegex(ValueError, error, named_recipes, versions, protocol)

    def test_canonical_tags_preserve_ordered_values(self):
        def encode(pairs):
            body = b'\r\1' + encode_string('minecraft:item') + encode_varint(len(pairs))
            for name, members in pairs:
                body += encode_string(name) + encode_varint(len(members)) + bytes(members)
            return encode_varint(len(body)) + body
        sequence = [('b', [1, 3]), ('a', [3])]
        canonical, counts = canonical_tags(encode(sequence))
        self.assertEqual(counts, [1, 2, 3])
        self.assertEqual(canonical, encode(list(reversed(sequence))))
        self.assertNotEqual(canonical, canonical_tags(encode([('b', [3, 1]), ('a', [3])]))[0])
        self.assertRaises(ValueError, canonical_tags, encode(sequence * 2))


class NativeEvidence(unittest.TestCase):
    def test_precise_repair_of_interrupted_records(self):
        row = {'username': 'Old7', 'join': {'entity_id': 4}}
        original = ('[net] play conn=6 player registry: entity_id=4 name="Old7" onJoin=registered '
                    '(per-connection McPlayer + isolated inventory)')
        demo = '[demo] join player=Op123 event=PlayerJoinEvent\n'
        broken = original.replace('entity_id=', 'entity_' + demo + 'id=')
        self.assertEqual(net_log(broken), demo + original)
        self.assertEqual(connection(broken, row), '6')
        self.assertEqual(net_log('[net] ' + original), original)
        self.assertEqual(net_log('chat: [net] [net] not a record'), 'chat: [net] [net] not a record')
        for invalid in (broken.replace('JoinEvent', 'OtherEvent'), broken.replace('Old7', 'Old8'),
                        broken + '\n' + original):
            self.assertRaises(ValueError, connection, invalid, row)

    def test_stock_summary_binds_sessions_to_the_live_report(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source, proof = root / 'live.json', root / 'stock.json'
            source.write_bytes(b'{}')
            row = dict(sessions=2, frames=16, chunks=9, sections=216, inventories=2)
            data = {'pass': True, 'stock': {'1.21.4': row}, 'source': sha256_file(source)}
            proof.write_text(json.dumps(data), encoding='utf8')
            self.assertEqual(check_stock(proof, source, ['1.21.4']), row)
            self.assertRaises(ValueError, check_stock, proof, source, ['1.21.5'])
            source.write_bytes(b'{ }')
            self.assertRaises(ValueError, check_stock, proof, source, ['1.21.4'])
            data['source'] = sha256_file(source)
            row['sections'] -= 1
            proof.write_text(json.dumps(data), encoding='utf8')
            self.assertRaises(ValueError, check_stock, proof, source, ['1.21.4'])


if __name__ == '__main__':
    unittest.main()
