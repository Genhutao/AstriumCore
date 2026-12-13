#!/usr/bin/env python3
"""Opt-in official generation and selective import for offline 1.21.11 flat worlds."""

import argparse
import ctypes
import hashlib
import json
import math
import os
import re
import shutil
import struct
import sys
import tempfile
import time
from collections import defaultdict
from pathlib import Path

sys.dont_write_bytecode = True

from anvil import REGION_NAME, SECTOR, InvalidWorld, Region, World, level_data, region_name, require, slot_index
from official import (BUKKIT_METADATA, DATA_VERSION, JAR_SHA256, JAR_URL, VERSION, manifest,
                      resolve_java, sha256, vanilla, world_path)

DIMENSION = 'minecraft:overworld'
FULL = 'minecraft:full'
PARTIAL_STATUSES = {
    f'minecraft:{name}' for name in ('empty', 'structure_starts', 'structure_references', 'biomes', 'noise',
                                   'surface', 'carvers')
}
PARTIAL_FIELDS = {'DataVersion', 'xPos', 'yPos', 'zPos', 'Status', 'InhabitedTime', 'LastUpdate', 'sections',
                  'Heightmaps', 'PostProcessing', 'entities', 'block_entities', 'block_ticks', 'fluid_ticks',
                  'structures'}
COMPANIONS = ('entities', 'poi')
HEX = re.compile(r'[a-f0-9]{64}')
MAX_TARGETS = 256
MIN_CHUNK, MAX_CHUNK = -1875000, 1874999
RUN_MANIFEST = 'flat-world-prepare-run.json'
BUILTIN_PACKS = {'vanilla', 'minecart_improvements', 'redstone_experiments', 'trade_rebalance'}
# Fingerprints of the complete audited R2 source manifest and the exact typed
# structure villager NBT apart from its independently generated UUID.
R2_PRISTINE = '26a739e34d0e437d7c28c18705413651a287e524f462b547f660ee18dbccd45b'
R2_VILLAGER = '492d5736fde928512a930193797fd9af888cad79df2d89e1de4647b4d7b6a431'
R2_VILLAGER_CHUNK = (5, 3)
R2_GENERATION_NEIGHBOR = (5, 2)
R2_VILLAGE_ROOT = (6, 7)
R2_VILLAGE = 'minecraft:village_plains'
ENTITY_ID = re.compile(r'[a-z0-9_.-]+:[a-z0-9_./-]+')


def no_duplicate_keys(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, f"duplicate JSON key {key!r}")
        result[key] = value
    return result


def read_json(path):
    return json.loads(path.read_text(encoding='utf-8'), object_pairs_hook=no_duplicate_keys)


def write_json(path, data):
    path.write_text(json.dumps(data, indent=2, sort_keys=True) + '\n', encoding='utf-8')


def read_hashes(path):
    result = read_json(path)
    require(isinstance(result, dict) and result and
            all(isinstance(value, str) and HEX.fullmatch(value) for value in result.values()),
            f"expected a mapping of relative file paths to lowercase SHA-256 at {path}")
    return result


def fingerprint(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':')).encode('ascii')).hexdigest()


def verify_hashes(path, expected):
    actual = manifest(path)
    differences = sorted(key for key in actual.keys() | expected.keys() if actual.get(key) != expected.get(key))
    require(not differences, f"source hash mismatch at {path}: {', '.join(differences[:8])}")


def reject_lock(world):
    require(not os.path.lexists(world / 'session.lock'),
            f"session.lock present at {world}; supply a separate offline snapshot with no session.lock")


def tagged_list(tag, kind):
    actual, items = tag.as_kind(9)
    require(actual == kind or (actual == 0 and not items), f"expected an NBT list of type {kind}")
    return [item.value for item in items]


def empty_list(tag):
    return not tag.as_kind(9)[1]


class Settings:
    def __init__(self, world):
        self.data = level_data(world)
        require(self.data['DataVersion'].as_kind(3) == DATA_VERSION and
                self.data['Version']['Name'].as_kind(8) == VERSION, f"expected a Minecraft {VERSION} world")
        require(self.data['initialized'].as_kind(1) == 1, "level.dat must describe an initialized world")
        self.worldgen = self.data['WorldGenSettings']
        self.seed = self.worldgen['seed'].as_kind(4)
        overworld = self.worldgen['dimensions'][DIMENSION]
        generator = overworld['generator']
        require(overworld['type'].as_kind(8) == DIMENSION and generator['type'].as_kind(8) == 'minecraft:flat',
                "only the standard-height flat overworld is supported")
        flat = generator['settings']
        for option in ('features', 'lakes'):
            value = flat.get(option)
            require(value is None or value.as_kind(1) == 0, f"flat {option} can affect neighbors and are unsupported")
        self.packs = self.data['DataPacks']
        self.enabled = tagged_list(self.packs['Enabled'], 8)
        self.disabled = tagged_list(self.packs['Disabled'], 8)
        self.features = self.data.get('enabled_features')

    def validate_packs(self, world, paper_compat):
        enabled = set(self.enabled)
        allowed = BUILTIN_PACKS | ({'paper', 'file/bukkit'} if paper_compat else set())
        require('vanilla' in enabled and len(enabled) == len(self.enabled) and enabled <= allowed,
                f"unsupported enabled datapacks {sorted(enabled - allowed)}; Paper compatibility is explicit")
        require(len(set(self.disabled)) == len(self.disabled) and not enabled.intersection(self.disabled),
                "duplicate or overlapping datapack selections")
        folder = world / 'datapacks'
        entries = {path.name for path in folder.iterdir()} if folder.exists() else set()
        require(not entries or (entries == {'bukkit'} and 'file/bukkit' in enabled),
                "only the metadata-only file/bukkit datapack is supported")
        if entries:
            pack = folder / 'bukkit'
            require(pack.is_dir() and {p.name for p in pack.iterdir()} == {'pack.mcmeta'} and
                    read_json(pack / 'pack.mcmeta') == json.loads(BUKKIT_METADATA),
                    "file/bukkit datapack must match the known metadata-only pack")
        return 'file/bukkit' in enabled and not entries

    def verify_official(self, donor, paper_compat):
        other = Settings(donor)
        require(self.worldgen == other.worldgen and self.features == other.features,
                "official WorldGenSettings or enabled features differ from source")
        expected = [pack for pack in self.enabled if not (paper_compat and pack == 'paper')]
        require(other.enabled == expected and other.disabled == self.disabled, "official datapack selection differs from source")
        require(not other.validate_packs(donor, paper_compat), "missing official datapack contents")


def parse_targets(args):
    statuses = {}
    if args.targets:
        rows = read_json(args.targets)
        require(isinstance(rows, list) and 0 < len(rows) <= MAX_TARGETS,
                f"target file must contain 1 to {MAX_TARGETS} coordinate rows")
    else:
        x1, z1, x2, z2 = args.chunk_range
        area = (x2 - x1 + 1) * (z2 - z1 + 1)
        require(MIN_CHUNK <= x1 <= x2 <= MAX_CHUNK and MIN_CHUNK <= z1 <= z2 <= MAX_CHUNK and area <= MAX_TARGETS,
                f"invalid inclusive chunk range or more than {MAX_TARGETS} chunks")
        rows = [[x, z] for x in range(x1, x2 + 1) for z in range(z1, z2 + 1)]
    for row in rows:
        require(isinstance(row, list) and len(row) in (2, 3) and
                all(type(v) is int and MIN_CHUNK <= v <= MAX_CHUNK for v in row[:2]), f"invalid target row {row!r}")
        coordinate = tuple(row[:2])
        expected = row[2] if len(row) == 3 else None
        require(len(row) == 2 or (isinstance(expected, str) and expected in PARTIAL_STATUSES | {FULL, 'missing'}),
                f"invalid expected source status at {coordinate}")
        require(coordinate not in statuses, f"duplicate target {coordinate}")
        statuses[coordinate] = expected
    return dict(sorted(statuses.items()))


def signed32(number):
    return (number + 2**31) % 2**32 - 2**31


def structures(chunk):
    data = chunk['structures']
    require(set(data.as_kind(10)) == {'References', 'starts'}, "unknown structure storage fields")
    return data['References'].as_kind(10), data['starts'].as_kind(10)


def check_structure_links(source, donor, previous, chunk, coordinate):
    references, starts = structures(chunk)
    for key, start in starts.items():
        if start['id'].as_kind(8) == 'INVALID':
            continue
        require(previous is not None and structures(previous)[1].get(key) == start,
                f"new or changed structure start {key} at {coordinate}; footprint requires a wider import policy")
    for key, packed in references.items():
        for number, in struct.iter_unpack('>q', packed.as_kind(12)):
            other = (signed32(number), signed32(number >> 32))
            require(max(abs(a - b) for a, b in zip(other, coordinate)) <= 8,
                    f"out-of-range structure reference to {other} at {coordinate}")
            root = check_chunk(source.read(other), other)
            official_root = check_chunk(donor.read(other), other)
            old_start = structures(root)[1].get(key)
            require(old_start is not None and old_start['id'].as_kind(8) == key and
                    structures(official_root)[1].get(key) == old_start,
                    f"unproven structure reference {key} from {coordinate} to {other}")


def check_chunk(chunk, coordinate):
    require(chunk is not None, f"missing chunk at {coordinate}")
    require(chunk['DataVersion'].as_kind(3) == DATA_VERSION and
            (chunk['xPos'].as_kind(3), chunk['zPos'].as_kind(3)) == coordinate,
            f"incompatible DataVersion or coordinates at {coordinate}")
    return chunk


def check_partial(chunk, coordinate):
    require(set(chunk.as_kind(10)) <= PARTIAL_FIELDS and
            chunk['LastUpdate'].as_kind(4) == 0 and chunk['InhabitedTime'].as_kind(4) == 0,
            f"partial chunk has edited or unknown lineage at {coordinate}")
    for name in ('entities', 'block_entities', 'block_ticks', 'fluid_ticks'):
        tag = chunk.get(name)
        require(tag is None or empty_list(tag), f"partial chunk contains {name} at {coordinate}")
    post = chunk.get('PostProcessing')
    require(post is None or all(not value[1] for value in tagged_list(post, 9)),
            f"partial chunk contains post-processing work at {coordinate}")
    for section in tagged_list(chunk['sections'], 10):
        require(set(section) <= {'Y', 'block_states', 'biomes'}, f"partial chunk has unexpected section fields at {coordinate}")
    structures(chunk)


def check_palette(storage, entries, palette_kind, minimum_bits, coordinate):
    palette = tagged_list(storage['palette'], palette_kind)
    require(0 < len(palette) <= entries, f"invalid official palette size at {coordinate}")
    data = storage.get('data')
    if len(palette) == 1:
        require(data is None or data.as_kind(12) == b'', f"unexpected single-value palette data at {coordinate}")
        return
    bits = max(minimum_bits, (len(palette) - 1).bit_length())
    per_word = 64 // bits
    words = data.as_kind(12) if data is not None else b''
    require(len(words) == 8 * ((entries + per_word - 1) // per_word),
            f"invalid official packed palette length at {coordinate}")
    if len(palette) < (1 << bits):
        mask = (1 << bits) - 1
        for index, (word,) in enumerate(struct.iter_unpack('>Q', words)):
            count = min(per_word, entries - index * per_word)
            require(all(((word >> (bits * cell)) & mask) < len(palette) for cell in range(count)),
                    f"out-of-range official packed palette index at {coordinate}")


def check_full(chunk, coordinate):
    check_chunk(chunk, coordinate)
    require(chunk['Status'].as_kind(8) == FULL and chunk['yPos'].as_kind(3) == -4,
            f"official target is not a full standard-height chunk at {coordinate}")
    sections = tagged_list(chunk['sections'], 10)
    ys = [section['Y'].as_kind(1) for section in sections]
    require(ys == sorted(set(ys)) and set(range(-4, 20)) <= set(ys), f"incomplete official sections at {coordinate}")
    for section in sections:
        if -4 <= section['Y'].value < 20:
            check_palette(section['block_states'], 4096, 10, 4, coordinate)
            check_palette(section['biomes'], 64, 8, 1, coordinate)
        for light in ('BlockLight', 'SkyLight'):
            tag = section.get(light)
            require(tag is None or len(tag.as_kind(7)) == 2048, f"invalid official {light} at {coordinate}")
    chunk['Heightmaps'].as_kind(10)
    for key in ('block_entities', 'block_ticks', 'fluid_ticks', 'PostProcessing'):
        chunk[key].as_kind(9)
    return chunk


def entity_record(record, coordinate):
    require(set(record.as_kind(10)) == {'DataVersion', 'Position', 'Entities'} and
            record['DataVersion'].as_kind(3) == DATA_VERSION,
            f"unsupported entity record fields or DataVersion at {coordinate}")
    require(record['Position'].as_kind(11) == struct.pack('>ii', *coordinate),
            f"entity record has wrong coordinate at {coordinate}")
    return tagged_list(record['Entities'], 10)


def entity_uuid(entity):
    require(ENTITY_ID.fullmatch(entity['id'].as_kind(8)) and
            entity.get('UUIDMost') is None and entity.get('UUIDLeast') is None,
            "unsupported entity ID or legacy UUID fields")
    uid = entity['UUID'].as_kind(11)
    require(len(uid) == 16 and any(uid), "invalid entity UUID")
    return uid


def entity_inventory(world, files):
    """Index entity identities across all saved dimensions and both storage formats."""
    found = {}
    for name in sorted(files):
        file = Path(name)
        # A player save may embed a vehicle and its passengers outside region storage.
        require(file.parent.name.lower() not in {'playerdata', 'players'},
                f"unsupported player storage in entity inventory at {file}")
        if file.parent.name.lower() not in {'region', 'entities'}:
            continue
        match = REGION_NAME.fullmatch(file.name)
        require(match is not None and file.parent.name in {'region', 'entities'},
                f"unsupported file in entity inventory at {file}")
        x, z = (32 * int(value) for value in match.groups())
        require(file.name == region_name((x, z)), f"noncanonical region filename at {file}")
        region = Region(world / file)
        for index in region.slots:
            coordinate = (x + index % 32, z + index // 32)
            require(all(MIN_CHUNK <= value <= MAX_CHUNK for value in coordinate),
                    f"out-of-range entity inventory slot at {file} {coordinate}")
            record = region.read(coordinate)
            if file.parent.name == 'entities':
                entities = entity_record(record, coordinate)
            else:
                check_chunk(record, coordinate)
                require(record.get('Level') is None and record.get('Entities') is None,
                        f"unsupported terrain entity storage at {file} {coordinate}")
                embedded = record.get('entities')
                entities = tagged_list(embedded, 10) if embedded is not None else []
            while entities:
                entity = entities.pop()
                uid = entity_uuid(entity)
                require(uid not in found, f"duplicate saved entity UUID {uid.hex()} at {file} {coordinate}")
                found[uid] = (file, coordinate)
                passengers = entity.get('Passengers')
                require(entity.get('Riding') is None, f"unsupported legacy entity ride at {file} {coordinate}")
                if passengers is not None:
                    entities.extend(tagged_list(passengers, 10))
    return found


def canonical_tag(tag):
    # Match typed values independently of NBT compound member order.
    value = tag.value
    if tag.kind == 10:
        value = {key: canonical_tag(child) for key, child in value.items()}
    elif tag.kind == 9:
        value = [value[0], [canonical_tag(child) for child in value[1]]]
    elif isinstance(value, bytes):
        value = value.hex()
    return [tag.kind, value]


def check_r2_villager(previous, chunk, source, official, record, coordinate):
    require(coordinate == R2_VILLAGER_CHUNK and previous is not None and
            previous['Status'].as_kind(8) == 'minecraft:carvers',
            f"nonempty official entity record has unproven lineage at {coordinate}")
    reference = struct.pack('>q', (R2_VILLAGE_ROOT[1] << 32) | R2_VILLAGE_ROOT[0])
    for terrain in (previous, chunk):
        refs, _ = structures(terrain)
        require(R2_VILLAGE in refs and refs[R2_VILLAGE].as_kind(12) == reference,
                f"missing exact R2 village reference at {coordinate}")
    start = structures(check_chunk(source.read(R2_VILLAGE_ROOT), R2_VILLAGE_ROOT))[1][R2_VILLAGE]
    official_start = structures(check_chunk(official.read(R2_VILLAGE_ROOT), R2_VILLAGE_ROOT))[1][R2_VILLAGE]
    require(start == official_start and start['id'].as_kind(8) == R2_VILLAGE,
            "R2 village start changed during generation")
    origin = (87, -58, 55)
    children = [child for child in tagged_list(start['Children'], 10)
                if child['id'].as_kind(8) == 'minecraft:jigsaw' and
                tuple(child['Pos' + axis].as_kind(3) for axis in ('X', 'Y', 'Z')) == origin]
    require(len(children) == 1, "missing unique R2 villager jigsaw child")
    child = children[0]
    element = child['pool_element']
    require(child['rotation'].as_kind(8) == 'CLOCKWISE_90' and
            child['BB'].as_kind(11) == struct.pack('>6i', *origin, 87, -56, 55) and
            element['projection'].as_kind(8) == 'rigid' and
            element['element_type'].as_kind(8) == 'minecraft:legacy_single_pool_element' and
            element['location'].as_kind(8) == 'minecraft:village/plains/villagers/unemployed',
            "unexpected R2 villager jigsaw metadata")
    entities = entity_record(record, coordinate)
    require(len(entities) == 1, "expected exactly one official R2 structure villager")
    entity = entities[0]
    uid = entity_uuid(entity)
    # The template transform (1 - z, y, x) gives this exact world position.
    position = [struct.unpack('>d', value)[0] for value in tagged_list(entity['Pos'], 6)]
    require(position == [87.36854471010184, -57.0, 55.72049861908559],
            "unexpected official R2 structure villager position")
    actual = fingerprint({key: canonical_tag(tag) for key, tag in entity.items() if key != 'UUID'})
    require(actual == R2_VILLAGER, "unexpected official R2 structure villager NBT")
    return uid


def check_companion(record, directory, coordinate):
    require(record['DataVersion'].as_kind(3) == DATA_VERSION,
            f"official {directory} record has incompatible DataVersion at {coordinate}")
    if directory == 'entities':
        require(record['Position'].as_kind(11) == struct.pack('>ii', *coordinate),
                f"official entity record has wrong coordinate at {coordinate}")
        require(not tagged_list(record['Entities'], 10),
                f"nonempty official entity record has unproven lineage at {coordinate}")
        return
    for section, data in record['Sections'].as_kind(10).items():
        require(re.fullmatch(r'-?\d{1,2}', section) and -4 <= int(section) < 20,
                f"invalid official POI section at {coordinate}")
        for poi in tagged_list(data['Records'], 10):
            position = poi['pos'].as_kind(11)
            require(len(position) == 12, f"invalid official POI position at {coordinate}")
            x, y, z = struct.unpack('>iii', position)
            require((x >> 4, z >> 4) == coordinate and y >> 4 == int(section),
                    f"official POI has wrong coordinate at {coordinate}")


class Selection:
    def __init__(self, args):
        self.root = world_path(args.source)
        reject_lock(self.root)
        self.hashes = read_hashes(args.source_manifest)
        verify_hashes(self.root, self.hashes)
        self.source = World(self.root)
        self.settings = Settings(self.root)
        self.paper_compat = args.paper_compat
        self.add_bukkit = self.settings.validate_packs(self.root, args.paper_compat)
        self.targets = parse_targets(args)
        self.pristine = read_hashes(args.pristine_manifest) if args.pristine_manifest else None
        self.allow_r2_villager = args.allow_r2_structure_villager
        if self.allow_r2_villager:
            require(self.pristine == self.hashes and fingerprint(self.hashes) == R2_PRISTINE,
                    "--allow-r2-structure-villager requires the audited R2 pristine snapshot")
        self.pending = {}
        self.skipped = []
        for coordinate, expected in self.targets.items():
            chunk = self.source.read(coordinate)
            status = check_chunk(chunk, coordinate)['Status'].as_kind(8) if chunk else 'missing'
            require(expected is None or status == expected, f"expected target status {expected} at {coordinate}, got {status}")
            if status == FULL:
                self.skipped.append(list(coordinate))
                continue
            require(status == 'missing' or status in PARTIAL_STATUSES, f"unsupported partial status {status} at {coordinate}")
            require(not any(f'{directory}/c.{coordinate[0]}.{coordinate[1]}.mcc' in self.hashes
                            for directory in ('region', *COMPANIONS)), f"orphan or external record at {coordinate}")
            for directory in COMPANIONS:
                require(self.source.region(coordinate, directory).record(coordinate) is None,
                        f"source {directory} record already exists at {coordinate}")
            if chunk:
                require(self.pristine == self.hashes, f"partial target {coordinate} requires a matching trusted --pristine-manifest")
                check_partial(chunk, coordinate)
            self.pending[coordinate] = status
        self.direct_targets = list(self.pending)
        self.neighbor_targets = []
        if self.allow_r2_villager and R2_VILLAGER_CHUNK in self.pending:
            require(R2_GENERATION_NEIGHBOR in self.pending,
                    f"select {R2_GENERATION_NEIGHBOR} to generate {R2_VILLAGER_CHUNK} without ticking its entities")
            # A level-31 forceload ticket permits entity ticks only at its center.
            # One chunk away, the propagated level-32 ticket completes terrain
            # and permits block ticks while the structure villager stays at spawn.
            self.direct_targets.remove(R2_VILLAGER_CHUNK)
            self.neighbor_targets.append(R2_VILLAGER_CHUNK)

    def recheck(self):
        reject_lock(self.root)
        verify_hashes(self.root, self.hashes)

    def binding(self):
        binding = {'format': 1, 'jar_sha256': JAR_SHA256, 'world_snapshot_sha256': fingerprint(self.hashes),
                   'pristine_snapshot_sha256': fingerprint(self.pristine) if self.pristine is not None else None,
                   'paper_compat': self.paper_compat, 'targets': [[*coordinate, self.pending.get(coordinate, FULL)]
                                                                  for coordinate in self.targets]}
        if self.allow_r2_villager:
            binding['allow_r2_structure_villager'] = True
            binding['neighbor_generated_targets'] = [list(coordinate) for coordinate in self.neighbor_targets]
        return binding

    def donor_records(self, path):
        self.settings.verify_official(path, self.paper_compat)
        official = World(path)
        groups = defaultdict(dict)
        villager_uid = None
        for coordinate in self.pending:
            x, z = coordinate
            require(not (path / 'region' / f'c.{x}.{z}.mcc').exists(),
                    f"official terrain external or orphan record at {coordinate}")
            chunk = check_full(official.read(coordinate), coordinate)
            if self.allow_r2_villager:
                embedded = chunk.get('entities')
                require(embedded is None or not tagged_list(embedded, 10),
                        f"official full terrain contains embedded entities at {coordinate}")
            old = self.source.read(coordinate)
            if old:
                before_refs, before_starts = structures(old)
                after_refs, after_starts = structures(chunk)
                require(all(after_refs.get(key) == value for key, value in before_refs.items()) and
                        all(after_starts.get(key) == value for key, value in before_starts.items()),
                        f"official generation changed source structure data at {coordinate}")
            check_structure_links(self.source, official, old, chunk, coordinate)
            groups['region', region_name(coordinate)][coordinate] = official.region(coordinate)
            for directory in COMPANIONS:
                require(not (path / directory / f'c.{x}.{z}.mcc').exists(),
                        f"official {directory} external or orphan companion at {coordinate}")
                side = official.read(coordinate, directory)
                if side is None:
                    continue
                if self.allow_r2_villager and directory == 'entities' and coordinate == R2_VILLAGER_CHUNK:
                    villager_uid = check_r2_villager(old, chunk, self.source, official, side, coordinate)
                else:
                    check_companion(side, directory, coordinate)
                groups[directory, region_name(coordinate)][coordinate] = official.region(coordinate, directory)
        if self.allow_r2_villager and R2_VILLAGER_CHUNK in self.pending:
            require(villager_uid is not None, "missing official R2 structure villager companion")
            poi = official.read(R2_VILLAGER_CHUNK, 'poi')
            require(poi is not None, "missing official R2 structure villager POI companion")
            below_ground = poi['Sections'].get('-4')
            home = struct.pack('>iii', 86, -58, 56)
            require(below_ground is not None and
                    sum(record['pos'].as_kind(11) == home and
                        record['type'].as_kind(8) == 'minecraft:home' and record['free_tickets'].as_kind(3) == 1
                        for record in tagged_list(below_ground['Records'], 10)) == 1,
                    "missing exact official R2 home POI")
            original = entity_inventory(self.root, self.hashes)
            require(villager_uid not in original,
                    f"official R2 villager UUID {villager_uid.hex()} already exists in the source")
            generated = entity_inventory(path, manifest(path))
            location = Path('entities') / region_name(R2_VILLAGER_CHUNK), R2_VILLAGER_CHUNK
            require(generated.get(villager_uid) == location, "official R2 villager UUID has unexpected storage")
        return groups


def validate_destination(path, inputs):
    path = path.absolute()
    require(path.name and path.name not in {'.', '..'} and path.parent.is_dir(), "output parent must already exist")
    output = path.parent.resolve(strict=True) / path.name
    require(not os.path.lexists(output), f"output already exists: {output}")
    require(not any(output.is_relative_to(root) or root.is_relative_to(output) for root in inputs),
            f"output must be separate from input directories: {output}")
    return output


def publish(stage, output):
    """Same-filesystem atomic rename with kernel-enforced no replacement."""
    if os.name == 'nt':
        stage.rename(output)
        return
    lib = ctypes.CDLL(None, use_errno=True)
    if sys.platform.startswith('linux') and hasattr(lib, 'renameat2'):
        rename = lib.renameat2
        rename.argtypes = [ctypes.c_int, ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_uint]
        rc = rename(-100, os.fsencode(stage), -100, os.fsencode(output), 1)  # AT_FDCWD, RENAME_NOREPLACE
    elif sys.platform == 'darwin' and hasattr(lib, 'renamex_np'):
        rename = lib.renamex_np
        rename.argtypes = [ctypes.c_char_p, ctypes.c_char_p, ctypes.c_uint]
        rc = rename(os.fsencode(stage), os.fsencode(output), 4)  # RENAME_EXCL
    else:
        raise InvalidWorld("atomic no-replace directory publication is unavailable on this system")
    if rc != 0:
        error = ctypes.get_errno()
        raise OSError(error, os.strerror(error), str(output))


def generate(selection, args, run):
    require(args.accept_eula, "official generation requires --accept-eula")
    require(math.isfinite(args.settle_seconds) and 0 < args.settle_seconds <= 180,
            "normal tick settle time must be between 0 and 180 seconds")
    java = resolve_java(args.java)
    t = time.perf_counter()
    staged_jar = run / 'official-server.jar'
    shutil.copyfile(args.jar, staged_jar)
    require(sha256(staged_jar) == JAR_SHA256, f"official jar SHA-256 mismatch; expected {JAR_SHA256} from {JAR_URL}")
    donor = run / 'world'
    shutil.copytree(selection.root, donor)
    verify_hashes(donor, selection.hashes)
    selection.recheck()
    if selection.add_bukkit:
        bukkit = donor / 'datapacks' / 'bukkit'
        bukkit.mkdir(parents=True, exist_ok=False)
        (bukkit / 'pack.mcmeta').write_bytes(BUKKIT_METADATA)
    clone_seconds = time.perf_counter() - t
    if selection.pending:
        metrics = vanilla(run, staged_jar, java, selection.direct_targets, selection.settings.seed,
                          args.settle_seconds, DIMENSION, 'paper' in selection.settings.enabled)
        if selection.neighbor_targets:
            metrics['neighbor_generated_targets'] = [list(coordinate) for coordinate in selection.neighbor_targets]
    else:
        metrics = {'exit_code': 0, 'acknowledgments': [], 'jar_sha256': JAR_SHA256, 'version': VERSION}
    metrics['clone_and_jar_verification_seconds'] = clone_seconds
    staged_jar.unlink()
    # A no-op target set never starts vanilla or changes level.dat pack selection.
    if selection.pending:
        selection.donor_records(donor)
    run_manifest = {'binding': selection.binding(), 'metrics': metrics, 'files': manifest(run)}
    write_json(run / RUN_MANIFEST, run_manifest)
    selection.recheck()
    return metrics, sha256(run / RUN_MANIFEST)


def verify_run(selection, run, expected_hash):
    run_file = run / RUN_MANIFEST
    require(isinstance(expected_hash, str) and HEX.fullmatch(expected_hash) and sha256(run_file) == expected_hash,
            "official run manifest SHA-256 mismatch")
    data = read_json(run_file)
    require(data['binding'] == selection.binding(), "run manifest does not match source, targets, mode, or jar")
    metrics = data['metrics']
    require(metrics['jar_sha256'] == JAR_SHA256 and metrics['exit_code'] == 0 and
            metrics['acknowledgments'] == [list(coordinate) for coordinate in selection.direct_targets] and
            metrics.get('neighbor_generated_targets', []) == [list(coordinate) for coordinate in selection.neighbor_targets],
            "official run did not acknowledge every direct target, bind neighbor targets and exit cleanly")
    actual = manifest(run)
    require(actual.pop(RUN_MANIFEST) == expected_hash and actual == data['files'], "official run files changed")
    return metrics


def preview_regions(selection, groups, stage):
    for key, replacements in groups.items():
        original = selection.source.region(next(iter(replacements)), key[0])
        original.append(stage.joinpath(*key), replacements)


def verify_output(selection, groups, output):
    actual = manifest(output)
    changed = {f'{directory}/{name}' for directory, name in groups}
    expected_paths = selection.hashes.keys() | changed
    mismatches = sorted((actual.keys() ^ expected_paths) | {
        key for key in selection.hashes.keys() - changed if actual.get(key) != selection.hashes[key]
    })
    require(not mismatches, f"output differs from selective import: {', '.join(mismatches[:8])}")
    for key, replacements in groups.items():
        before = selection.source.region(next(iter(replacements)), key[0])
        after = Region(output.joinpath(*key))
        indices = {slot_index(coordinate) for coordinate in replacements}
        require(before.slots.keys() | indices == after.slots.keys(), f"output slot set differs at {after.path}")
        require(after.raw[2 * SECTOR:len(before.raw)] == before.raw[2 * SECTOR:],
                f"output original sectors changed at {after.path}")
        for index in range(1024):
            if index not in indices:
                for header in (0, SECTOR):
                    start = header + 4 * index
                    require(after.raw[start:start + 4] == before.raw[start:start + 4],
                            f"output unselected slot {index} changed at {after.path}")
        offset = len(before.raw)
        for coordinate, donor in sorted(replacements.items()):
            index = slot_index(coordinate)
            record = donor.record(coordinate)
            require(after.record(coordinate) == record, f"output target {coordinate} differs from official at {after.path}")
            sectors = (len(record) + SECTOR - 1) // SECTOR
            location = ((offset // SECTOR) << 8) | sectors
            require(struct.unpack_from('>I', after.raw, 4 * index)[0] == location,
                    f"output target {coordinate} has an unexpected sector location at {after.path}")
            timestamp = SECTOR + 4 * index
            require(after.raw[timestamp:timestamp + 4] == donor.raw[timestamp:timestamp + 4],
                    f"output target {coordinate} timestamp differs from official at {after.path}")
            next_offset = offset + sectors * SECTOR
            require(not any(after.raw[offset + len(record):next_offset]),
                    f"output target {coordinate} has unexpected sector padding at {after.path}")
            offset = next_offset
        require(offset == len(after.raw), f"output has extra sectors at {after.path}")
    selection.recheck()
    return {'files_verified': len(expected_paths), 'region_files_changed': len(groups),
            'targets_imported': len(selection.pending), 'completed_preserved': selection.skipped}


def import_world(selection, run, expected_hash, stage):
    groups = selection.donor_records(run / 'world') if selection.pending else {}
    shutil.copytree(selection.root, stage)
    verify_hashes(stage, selection.hashes)
    preview_regions(selection, groups, stage)
    summary = verify_output(selection, groups, stage)
    verify_run(selection, run, expected_hash)
    selection.recheck()
    return summary


def raw_changes(selection, run):
    donor = run / 'world'
    regions = {name for name in manifest(donor) | selection.hashes
               if Path(name).parent == Path('region') and name.endswith('.mca')}
    selected_by_region = defaultdict(set)
    for coordinate in selection.pending:
        selected_by_region[region_name(coordinate)].add(slot_index(coordinate))
    counts = {'official_created_slots': 0, 'official_changed_unselected_slots': 0, 'official_removed_slots': 0}
    for path in regions:
        filename = Path(path).name
        match = REGION_NAME.fullmatch(filename)
        require(match is not None, f"invalid region filename {path}")
        x, z = (32 * int(value) for value in match.groups())
        old = Region(selection.root / path)
        new = Region(donor / path)
        counts['official_created_slots'] += len(new.slots.keys() - old.slots.keys())
        counts['official_removed_slots'] += len(old.slots.keys() - new.slots.keys())
        for index in (old.slots.keys() & new.slots.keys()) - selected_by_region[filename]:
            coordinate = (x + index % 32, z + index // 32)
            counts['official_changed_unselected_slots'] += int(old.record(coordinate) != new.record(coordinate))
    return counts


def parser():
    cli = argparse.ArgumentParser(description=__doc__)
    commands = cli.add_subparsers(dest='command', required=True)
    snap = commands.add_parser('snapshot', help='print the offline source file SHA-256 manifest')
    snap.add_argument('--source', type=Path, required=True)
    for name, help_text in {
        'generate': 'publish a reviewable vanilla run and print the run manifest digest',
        'prepare': 'generate and selectively import into a new output world',
        'import': 'selectively import from a previously verified vanilla run',
        'verify': 'verify an output world against the exact source and vanilla run',
        'benchmark': 'time vanilla and the selective import on disposable world copies',
    }.items():
        command = commands.add_parser(name, help=help_text)
        command.add_argument('--source', type=Path, required=True)
        command.add_argument('--source-manifest', type=Path, required=True)
        command.add_argument('--pristine-manifest', type=Path,
                             help='trusted pristine snapshot manifest, required for existing partial targets')
        command.add_argument('--paper-compat', action='store_true', help='allow Paper chat-only and metadata-only Bukkit pack compatibility')
        command.add_argument('--allow-r2-structure-villager', action='store_true',
                             help='require and import the proven village spawn at (5,3) in the audited R2 snapshot')
        coordinates = command.add_mutually_exclusive_group(required=True)
        coordinates.add_argument('--targets', type=Path, help='JSON array of [x,z] or [x,z,expected_status] chunk coordinates')
        coordinates.add_argument('--chunk-range', nargs=4, type=int, metavar=('MIN_X', 'MIN_Z', 'MAX_X', 'MAX_Z'))
        if name != 'benchmark':
            command.add_argument('--output', type=Path, required=True)
        if name in {'generate', 'prepare', 'benchmark'}:
            command.add_argument('--jar', type=Path, required=True, help=f'official Minecraft {VERSION} bundler')
            command.add_argument('--java', help='Java executable (defaults to JAVA_HOME or PATH)')
            command.add_argument('--accept-eula', action='store_true', help='agree to https://aka.ms/MinecraftEULA for the offline run')
            command.add_argument('--settle-seconds', type=float, default=5.0, help='normal ticking after forceload acknowledgments')
        else:
            command.add_argument('--official-run', type=Path, required=True)
            command.add_argument('--run-manifest-sha256', required=True)
    return cli


def run(args):
    if args.command == 'snapshot':
        source = world_path(args.source)
        reject_lock(source)
        hashes = manifest(source)
        verify_hashes(source, hashes)
        reject_lock(source)
        return hashes
    source = Selection(args)
    start = time.perf_counter()
    run_path = None
    run_hash = None
    if args.command in {'import', 'verify'}:
        run_path, run_hash = world_path(args.official_run), args.run_manifest_sha256
        require(not run_path.is_relative_to(source.root) and not source.root.is_relative_to(run_path),
                "official run and source must be separate directories")
        metrics = verify_run(source, run_path, run_hash)
    else:
        metrics = {}
    inputs = (source.root, run_path) if run_path else (source.root,)
    output = None
    if args.command == 'verify':
        output = world_path(args.output)
        require(not any(output.is_relative_to(root) or root.is_relative_to(output) for root in inputs),
                "verify output must be separate from source and official run")
    elif args.command != 'benchmark':
        output = validate_destination(args.output, inputs)
    if args.command == 'verify':
        groups = source.donor_records(run_path / 'world') if source.pending else {}
        result = verify_output(source, groups, output)
        verify_run(source, run_path, run_hash)
        return result | {'output': str(output), 'verify_seconds': time.perf_counter() - start}
    parent = output.parent if output is not None else None
    with tempfile.TemporaryDirectory(prefix='.flat-world-prepare-', dir=parent) as work:
        work = Path(work)
        if run_path is None:
            run_path = work / 'run'
            run_path.mkdir()
            metrics, run_hash = generate(source, args, run_path)
        if args.command == 'generate':
            publish(run_path, output)
            return {'run': str(output), 'run_manifest_sha256': run_hash, 'official': metrics}
        t = time.perf_counter()
        stage = work / 'world'
        result = import_world(source, run_path, run_hash, stage)
        result['import_verify_seconds'] = time.perf_counter() - t
        result['total_seconds'] = time.perf_counter() - start
        if args.command == 'benchmark':
            return result | {'official': metrics, 'official_raw_region_changes': raw_changes(source, run_path)}
        publish(stage, output)
        return result | {'output': str(output), 'official': metrics}


def main():
    cli = parser()
    try:
        result = run(cli.parse_args())
    except (OSError, ValueError, KeyError, TypeError) as error:
        cli.exit(1, f'flat-world-prepare: {error}\n')
    print(json.dumps(result, sort_keys=True, indent=2))


if __name__ == '__main__':
    main()
