"""Run real CLI integration tests using disposable outputs and the pinned vanilla jar."""

import gzip
import json
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
import zlib
from pathlib import Path

sys.dont_write_bytecode = True
TOOL = Path(__file__).resolve().parents[1]
ROOT = TOOL.parents[1]
sys.path.insert(0, str(TOOL))
from anvil import SECTOR, InvalidWorld, Tag, World, region_name, slot_index
from flat_world_prepare import check_companion, entity_inventory, publish
from official import manifest, sha256

FIXTURE = ROOT / 'fixtures' / 'world-20261209'
TRUSTED = Path(__file__).with_name('r2-source-hashes.json')
TARGETS = Path(__file__).with_name('r2-targets.json')
LIGHT_TARGETS = Path(__file__).with_name('r2-light-source-targets.json')
VILLAGER = (5, 3)
JAR = Path(os.environ.get('FLAT_WORLD_TEST_JAR', ROOT / '_testserver' / 'cache' / 'mojang_1.21.11.jar'))


def cli(*args):
    return subprocess.run([sys.executable, '-B', str(TOOL / 'flat_world_prepare.py'), *map(str, args)],
                          text=True, capture_output=True, timeout=350)


def write_json(path, value):
    path.write_text(json.dumps(value), encoding='utf-8')
    return path


class CliTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if not (TRUSTED.is_file() and TARGETS.is_file() and JAR.is_file()):
            raise unittest.SkipTest('verified PoC target/hash manifests and official jar are required')
        cls.directory = tempfile.TemporaryDirectory(prefix='flat-world-cli-tests-')
        cls.addClassCleanup(cls.directory.cleanup)
        cls.temp = Path(cls.directory.name)
        cls.selected = {tuple(row[:2]) for row in json.loads(TARGETS.read_text(encoding='utf-8'))}
        cls.before = manifest(FIXTURE)
        cls.official = cls.temp / 'official'
        cls.output = cls.temp / 'imported-world'
        cls.options = ('--source', FIXTURE, '--source-manifest', TRUSTED, '--pristine-manifest', TRUSTED,
                       '--paper-compat')
        override_run = os.environ.get('FLAT_WORLD_TEST_RUN')
        if override_run:
            cls.official = Path(override_run).resolve(strict=True)
            run_hash = os.environ['FLAT_WORLD_TEST_RUN_SHA256']
        else:
            generation = cli('generate', *cls.options, '--targets', TARGETS, '--jar', JAR, '--accept-eula',
                             '--output', cls.official)
            if generation.returncode:
                raise AssertionError(generation.stderr)
            run_hash = json.loads(generation.stdout)['run_manifest_sha256']
        cls.donor_options = ('--official-run', cls.official, '--run-manifest-sha256', run_hash)
        imported = cli('import', *cls.options, '--targets', TARGETS, *cls.donor_options, '--output', cls.output)
        if imported.returncode:
            raise AssertionError(imported.stderr)
        cls.import_result = json.loads(imported.stdout)

    def reject(self, expected, *args, output=None):
        result = cli(*args, '--output', output) if output is not None else cli(*args)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn(expected, result.stderr)
        if output is not None:
            self.assertFalse(output.exists())

    def test_real_import_and_read_only_verification(self):
        verified = cli('verify', *self.options, '--targets', TARGETS, *self.donor_options, '--output', self.output)
        self.assertEqual(verified.returncode, 0, verified.stderr)
        self.assertEqual(json.loads(verified.stdout)['targets_imported'], len(self.selected))
        self.assertEqual(self.import_result['targets_imported'], len(self.selected))
        self.assertEqual(self.before, manifest(FIXTURE))
        donor, prepared = World(self.official / 'world'), World(self.output)
        for coordinate in self.selected:
            self.assertEqual(prepared.read(coordinate)['Status'].value, 'minecraft:full')
            for directory in ('region', 'entities', 'poi'):
                self.assertEqual(prepared.region(coordinate, directory).record(coordinate),
                                 donor.region(coordinate, directory).record(coordinate))
        for source_file in (FIXTURE / 'region').glob('*.mca'):
            previous = source_file.read_bytes()
            output = (self.output / 'region' / source_file.name).read_bytes()
            only = {slot_index(c) for c in self.selected if region_name(c) == source_file.name}
            self.assertEqual(previous[2 * SECTOR:], output[2 * SECTOR:len(previous)])
            for index in set(range(1024)) - only:
                for position in (index * 4, SECTOR + index * 4):
                    self.assertEqual(previous[position:position + 4], output[position:position + 4])
        self.assertEqual((FIXTURE / 'level.dat').read_bytes(), (self.output / 'level.dat').read_bytes())

    def test_reject_untrusted_partial_and_wrong_jar(self):
        output = self.temp / 'must-not-publish'
        args = ('prepare', '--source', FIXTURE, '--source-manifest', TRUSTED, '--targets', TARGETS,
                '--paper-compat', '--jar', JAR, '--accept-eula')
        self.reject('requires a matching trusted --pristine-manifest', *args, output=output)
        wrong_jar = self.temp / 'bad.jar'
        wrong_jar.write_bytes(b'wrong jar')
        self.reject('official jar SHA-256 mismatch', 'prepare', *self.options, '--targets', TARGETS,
                    '--jar', wrong_jar, '--accept-eula', output=output)
        self.assertEqual(self.before, manifest(FIXTURE))

    def test_reject_hash_path_and_invalid_selection(self):
        output = self.temp / 'must-not-publish'
        hashes = self.before | {'level.dat': '0' * 64}
        bad = write_json(self.temp / 'bad-source.json', hashes)
        self.reject('source hash mismatch', 'import', '--source', FIXTURE, '--source-manifest', bad,
                    '--targets', TARGETS, *self.donor_options, output=output)
        self.reject('invalid inclusive chunk range', 'import', *self.options, '--chunk-range', 0, 0, 256, 0,
                    *self.donor_options, output=output)
        self.reject('invalid inclusive chunk range', 'import', *self.options, '--chunk-range', 2, 0, 1, 0,
                    *self.donor_options, output=output)
        rows = json.loads(TARGETS.read_text(encoding='utf-8'))
        duplicated = write_json(self.temp / 'duplicate-target.json', [rows[0], rows[0]])
        self.reject('duplicate target', 'import', *self.options, '--targets', duplicated, *self.donor_options, output=output)
        existing = self.temp / 'untouched-existing'
        existing.mkdir()
        marker = existing / 'sentinel'
        marker.write_bytes(b'existing output')
        result = cli('import', *self.options, '--targets', TARGETS, *self.donor_options, '--output', existing)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn('output already exists', result.stderr)
        self.assertEqual(marker.read_bytes(), b'existing output')
        self.reject('output must be separate from input directories', 'import', *self.options,
                    '--targets', TARGETS, *self.donor_options, output=FIXTURE / self.temp.name)

    def test_reject_edited_partial_and_source_companions(self):
        coordinate = min(self.selected)
        for kind in ('edited', 'entities', 'poi', 'lock'):
            world = self.temp / f'negative-{kind}'
            shutil.copytree(FIXTURE, world)
            x, z = coordinate
            name = region_name(coordinate)
            if kind == 'edited':
                region = world / 'region' / name
                record = World(world).region(coordinate).record(coordinate)
                self.assertEqual(record[4], 2)
                raw = zlib.decompress(record[5:])
                marker = b'\x04\x00\x0aLastUpdate' + struct.pack('>q', 0)
                self.assertEqual(raw.count(marker), 1)
                altered = b'\x02' + zlib.compress(raw.replace(marker, marker[:-1] + b'\x01'))
                region_bytes = bytearray(region.read_bytes())
                offset = struct.unpack_from('>I', region_bytes, slot_index(coordinate) * 4)[0] >> 8
                start = offset * SECTOR
                region_bytes[start:start + len(altered) + 4] = struct.pack('>I', len(altered)) + altered
                region.write_bytes(region_bytes)
                message = 'edited or unknown lineage'
            elif kind == 'lock':
                (world / 'session.lock').write_bytes(b'locked')
                message = 'session.lock present'
            else:
                # A populated slot in either companion file must be refused
                # before attempting to decode or overwrite the source data.
                destination = world / kind
                destination.mkdir()
                shutil.copyfile(world / 'region' / name, destination / name)
                message = f'source {kind} record already exists'
            hashes = write_json(self.temp / f'{kind}.json', manifest(world))
            self.reject(message, 'prepare', '--source', world, '--source-manifest', hashes,
                        '--pristine-manifest', hashes, '--paper-compat', '--chunk-range', x, z, x, z,
                        '--jar', JAR, '--accept-eula', output=self.temp / 'must-not-publish')

    def test_reject_donor_and_output_tampering(self):
        self.reject('official run manifest SHA-256 mismatch', 'import', *self.options, '--targets', TARGETS,
                    '--official-run', self.official, '--run-manifest-sha256', '0' * 64,
                    output=self.temp / 'must-not-publish')
        donor = self.temp / 'altered-donor'
        shutil.copytree(self.official, donor)
        level = donor / 'world' / 'level.dat'
        raw = gzip.decompress(level.read_bytes())
        key = b'\x04\x00\x04seed'
        offset = raw.index(key) + len(key)
        raw = raw[:offset] + struct.pack('>q', -7) + raw[offset + 8:]
        level.write_bytes(gzip.compress(raw))
        self.reject('official run files changed', 'import', *self.options, '--targets', TARGETS,
                    '--official-run', donor, '--run-manifest-sha256', self.donor_options[-1],
                    output=self.temp / 'must-not-publish')
        # Rebind the synthetic manifest solely to exercise semantic validation.
        record = donor / 'flat-world-prepare-run.json'
        data = json.loads(record.read_text(encoding='utf-8'))
        data['files']['world/level.dat'] = sha256(level)
        write_json(record, data)
        self.reject('official WorldGenSettings', 'import', *self.options, '--targets', TARGETS,
                    '--official-run', donor, '--run-manifest-sha256', sha256(record),
                    output=self.temp / 'must-not-publish')
        output = self.temp / 'altered-output'
        shutil.copytree(self.output, output)
        (output / 'level.dat').write_bytes(b'changed')
        result = cli('verify', *self.options, '--targets', TARGETS, *self.donor_options, '--output', output)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn('output differs from selective import', result.stderr)

    def test_combined_prepare_of_missing_chunk_range(self):
        world = self.temp / 'missing-range-source'
        shutil.copytree(FIXTURE, world)
        level = world / 'level.dat'
        raw = gzip.decompress(level.read_bytes())
        flag = b'\x01\x00\x11generate_features\x01'
        self.assertEqual(1, raw.count(flag))
        level.write_bytes(gzip.compress(raw.replace(flag, flag[:-1] + b'\x00')))
        baseline = manifest(world)
        path = write_json(self.temp / 'missing-range-source.json', baseline)
        output = self.temp / 'missing-range-output'
        x, z = 61, -62
        self.assertIsNone(World(world).read((x, z)))
        result = cli('prepare', '--source', world, '--source-manifest', path, '--paper-compat',
                     '--chunk-range', x, z, x, z + 1, '--output', output, '--jar', JAR, '--accept-eula')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout)['targets_imported'], 2)
        self.assertEqual(baseline, manifest(world))
        self.assertEqual(level.read_bytes(), (output / 'level.dat').read_bytes())
        prepared = World(output)
        for coordinate in ((x, z), (x, z + 1)):
            self.assertEqual(prepared.read(coordinate)['Status'].value, 'minecraft:full')
        self.assertIsNone(prepared.read((x, z + 2)))

    def test_preserves_already_full_target(self):
        coordinate = min(self.selected)
        target = write_json(self.temp / 'already-full.json', [[*coordinate, 'minecraft:full']])
        baseline = manifest(self.output)
        path = write_json(self.temp / 'already-full-source.json', baseline)
        output = self.temp / 'already-full-copy'
        result = cli('prepare', '--source', self.output, '--source-manifest', path, '--paper-compat',
                     '--targets', target, '--output', output, '--jar', JAR, '--accept-eula')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout)['completed_preserved'], [list(coordinate)])
        self.assertEqual(baseline, manifest(output))


class StructureVillagerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if not (TRUSTED.is_file() and LIGHT_TARGETS.is_file() and JAR.is_file()):
            raise unittest.SkipTest('audited R2 snapshot, light targets and official jar are required')
        directory = tempfile.TemporaryDirectory(prefix='flat-world-villager-tests-')
        cls.addClassCleanup(directory.cleanup)
        cls.temp = Path(directory.name)
        cls.options = ('--source', FIXTURE, '--source-manifest', TRUSTED, '--pristine-manifest', TRUSTED,
                       '--paper-compat', '--targets', LIGHT_TARGETS)
        cls.opt_in = ('--allow-r2-structure-villager',)
        if override := os.environ.get('FLAT_WORLD_TEST_VILLAGER_RUN'):
            cls.donor = Path(override).resolve(strict=True)
            cls.run_hash = os.environ['FLAT_WORLD_TEST_VILLAGER_RUN_SHA256']
        else:
            cls.donor = cls.temp / 'official'
            generated = cli('generate', *cls.options, *cls.opt_in, '--jar', JAR, '--accept-eula',
                            '--settle-seconds', 12, '--output', cls.donor)
            if generated.returncode:
                raise AssertionError(generated.stderr)
            cls.run_hash = json.loads(generated.stdout)['run_manifest_sha256']
        cls.run_options = ('--official-run', cls.donor, '--run-manifest-sha256', cls.run_hash)

    def assert_rejected(self, expected, *args, output):
        result = cli(*args, '--output', output)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn(expected, result.stderr)
        self.assertFalse(output.exists())

    def test_audited_import_preserves_complete_records_and_unselected_entities(self):
        before = manifest(FIXTURE)
        run = json.loads((self.donor / 'flat-world-prepare-run.json').read_text(encoding='utf-8'))
        self.assertEqual(run['metrics']['neighbor_generated_targets'], [list(VILLAGER)])
        self.assertNotIn(list(VILLAGER), run['metrics']['acknowledgments'])
        self.assertIn([5, 2], run['metrics']['acknowledgments'])
        output = self.temp / 'prepared'
        for command in ('import', 'verify'):
            result = cli(command, *self.options, *self.opt_in, *self.run_options, '--output', output)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(json.loads(result.stdout)['targets_imported'], 26)
        self.assertEqual(manifest(FIXTURE), before)
        source, donor, prepared = World(FIXTURE), World(self.donor / 'world'), World(output)
        for coordinate in ((5, 2), VILLAGER):
            for directory in ('region', 'poi', 'entities'):
                self.assertEqual(prepared.region(coordinate, directory).record(coordinate),
                                 donor.region(coordinate, directory).record(coordinate))
        for coordinate in ((4, 3), (4, 4)):
            self.assertEqual(prepared.region(coordinate).record(coordinate), source.region(coordinate).record(coordinate))
            self.assertIsNone(prepared.read(coordinate, 'entities'))
        entity, = prepared.read(VILLAGER, 'entities')['Entities'].value[1]
        self.assertEqual(entity['id'].value, 'minecraft:villager')
        self.assertEqual(prepared.read(VILLAGER)['Status'].value, 'minecraft:full')

    def test_requires_explicit_mode_and_trusted_source(self):
        output = self.temp / 'forbidden-mode'
        self.assert_rejected('run manifest does not match', 'import', *self.options, *self.run_options, output=output)
        weak = ('--source', FIXTURE, '--source-manifest', TRUSTED, '--paper-compat', '--targets', LIGHT_TARGETS)
        self.assert_rejected('requires the audited R2 pristine snapshot', 'import', *weak, *self.opt_in,
                             *self.run_options, output=output)
        target = self.temp / 'villager-alone.json'
        write_json(target, [[*VILLAGER, 'minecraft:carvers']])
        self.assert_rejected('to generate (5, 3) without ticking its entities', 'import', *self.options[:-2],
                             '--targets', target, *self.opt_in, *self.run_options, output=output)

    def test_rejects_reused_source_uuid_and_modified_villager_nbt(self):
        output = self.temp / 'forbidden-entity'
        source_uuid = World(FIXTURE).read((4, 4))['entities'].value[1][0]['UUID'].value
        for case, message in (('source UUID', 'already exists in the source'),
                              ('modified profession', 'unexpected official R2 structure villager NBT')):
            with self.subTest(case=case):
                run = self.temp / case
                shutil.copytree(self.donor, run)
                relative = Path('entities') / region_name(VILLAGER)
                path = run / 'world' / relative
                world = World(run / 'world')
                record = world.region(VILLAGER, 'entities').record(VILLAGER)
                self.assertEqual(record[4], 2)
                raw = zlib.decompress(record[5:])
                if case == 'source UUID':
                    uid = world.read(VILLAGER, 'entities')['Entities'].value[1][0]['UUID'].value
                    raw = raw.replace(uid, source_uuid)
                else:
                    raw = raw.replace(b'minecraft:none', b'minecraft:fake')
                self.replace_anvil_record(path, VILLAGER, b'\x02' + zlib.compress(raw))
                run_manifest = run / 'flat-world-prepare-run.json'
                data = json.loads(run_manifest.read_text(encoding='utf-8'))
                data['files'][f'world/{relative.as_posix()}'] = sha256(path)
                write_json(run_manifest, data)
                self.assert_rejected(message, 'import', *self.options, *self.opt_in, '--official-run', run,
                                     '--run-manifest-sha256', sha256(run_manifest), output=output)

    @staticmethod
    def replace_anvil_record(path, coordinate, payload):
        raw = bytearray(path.read_bytes())
        header = slot_index(coordinate) * 4
        location = struct.unpack_from('>I', raw, header)[0]
        offset = (location >> 8) * SECTOR
        capacity = (location & 255) * SECTOR
        if len(payload) + 4 > capacity:
            raise AssertionError('fixture record does not fit its allocated sector')
        raw[offset:offset + capacity] = (struct.pack('>I', len(payload)) + payload).ljust(capacity, b'\0')
        path.write_bytes(raw)


class GuardTest(unittest.TestCase):
    def test_inventory_includes_passengers_and_rejects_unreadable_records(self):
        def field(kind, name, payload):
            return struct.pack('>BH', kind, len(name)) + name + payload

        def entity(uid):
            return field(8, b'id', b'\x00\x0dminecraft:cat') + field(11, b'UUID', struct.pack('>i', 4) + uid)

        def write_region(path, parent, passenger, compression=3):
            root = (b'\x0a\x00\x00' + field(3, b'DataVersion', struct.pack('>i', 4671)) +
                    field(11, b'Position', struct.pack('>iii', 2, 0, 0)) +
                    field(9, b'Entities', b'\x0a\x00\x00\x00\x01' + entity(parent) +
                          field(9, b'Passengers', b'\x0a\x00\x00\x00\x01' + entity(passenger) + b'\x00') + b'\x00') +
                    b'\x00')
            region = bytearray(3 * SECTOR)
            struct.pack_into('>I', region, 0, 0x201)
            struct.pack_into('>IB', region, 2 * SECTOR, len(root) + 1, compression)
            region[2 * SECTOR + 5:2 * SECTOR + 5 + len(root)] = root
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(region)

        with tempfile.TemporaryDirectory() as directory:
            world = Path(directory)
            entity_file = world / 'entities' / 'r.0.0.mca'
            parent, passenger = bytes(range(16)), bytes(range(16, 32))
            write_region(entity_file, parent, passenger)
            self.assertEqual(entity_inventory(world, manifest(world)),
                             {uid: (Path('entities/r.0.0.mca'), (0, 0)) for uid in (parent, passenger)})
            write_region(world / 'DIM-1' / 'entities' / 'r.0.0.mca', passenger, bytes(range(32, 48)))
            with self.assertRaisesRegex(InvalidWorld, 'duplicate saved entity UUID'):
                entity_inventory(world, manifest(world))
            write_region(entity_file, parent, passenger, compression=130)
            with self.assertRaisesRegex(InvalidWorld, 'unsupported compression or external record'):
                entity_inventory(world, manifest(world))
            write_region(entity_file, parent, passenger, compression=2)
            with self.assertRaisesRegex(InvalidWorld, 'invalid compressed NBT'):
                entity_inventory(world, manifest(world))
            with self.assertRaisesRegex(InvalidWorld, 'unsupported player storage'):
                entity_inventory(world, {'playerdata/test.dat': ''})

    def test_atomic_publish_refuses_existing_empty_directory(self):
        with tempfile.TemporaryDirectory() as root:
            stage, output = Path(root) / 'staged', Path(root) / 'existing'
            stage.mkdir()
            (stage / 'sentinel').write_bytes(b'pending')
            output.mkdir()
            with self.assertRaises(FileExistsError):
                publish(stage, output)
            self.assertTrue((stage / 'sentinel').is_file())
            self.assertEqual(list(output.iterdir()), [])

    def test_companion_coordinate_and_entity_lineage(self):
        coordinate = (-2, 3)
        position = Tag(11, struct.pack('>ii', *coordinate))
        data_version = Tag(3, 4671)
        entities = Tag(10, {'Position': position, 'DataVersion': data_version, 'Entities': Tag(9, (10, ()))})
        check_companion(entities, 'entities', coordinate)
        entities.value['Entities'] = Tag(9, (10, (Tag(10, {}),)))
        with self.assertRaisesRegex(InvalidWorld, 'unproven lineage'):
            check_companion(entities, 'entities', coordinate)
        poi_position = Tag(11, struct.pack('>iii', -32, -64, 48))
        poi = Tag(10, {'pos': poi_position})
        section = Tag(10, {'Records': Tag(9, (10, (poi,)))})
        pois = Tag(10, {'DataVersion': data_version, 'Sections': Tag(10, {'-4': section})})
        check_companion(pois, 'poi', coordinate)
        with self.assertRaisesRegex(InvalidWorld, 'wrong coordinate'):
            check_companion(pois, 'poi', (2, 3))


if __name__ == '__main__':
    unittest.main(verbosity=2)
