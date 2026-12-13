"""Verify an untouched, cleanly stopped stock 26.4 ordinary Overworld fixture."""

import argparse
from collections import Counter, defaultdict
import json
from pathlib import Path
import struct
import sys

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'flat-world-prepare'))
from anvil import World, inflate, level_data, nbt, require  # noqa: E402
from official import manifest, world_path  # noqa: E402

DATA_VERSION = 5136
SEED = 1234567890
OVERWORLD = 'minecraft:overworld'
TERRAIN_PATH = Path('dimensions/minecraft/overworld')
GEN_SETTINGS_PATH = Path('data/minecraft/world_gen_settings.dat')
TERRAIN_Y = range(-4, 20)
LIGHT_Y = range(-5, 21)
LIGHT_TAGS = ('SkyLight', 'BlockLight')


def kinds(compound):
    return {key: tag.kind for key, tag in compound.as_kind(10).items()}


def values(tag):
    """Plain JSON plus descriptors for big arrays; raw tag IDs are reported separately."""
    if tag.kind == 10:
        return {key: values(value) for key, value in tag.value.items()}
    if tag.kind == 9:
        return {'element_tag': tag.value[0], 'entries': [values(value) for value in tag.value[1]]}
    if tag.kind in (5, 6):
        return struct.unpack('>f' if tag.kind == 5 else '>d', tag.value)[0]
    if tag.kind == 11 and len(tag.value) <= 12:
        return [item for (item,) in struct.iter_unpack('>i', tag.value)]
    if tag.kind in (7, 11, 12):
        return {'array_tag': tag.kind, 'bytes': len(tag.value)}
    return tag.value


def unpack_padded(raw, entries, bits):
    words = [word for (word,) in struct.iter_unpack('>Q', raw)]
    per_word = 64 // bits
    require(len(words) == (entries + per_word - 1) // per_word,
            f'incorrect padded shape: {len(words)} words for {entries} times {bits} bits')
    mask = (1 << bits) - 1
    return [(words[i // per_word] >> (bits * (i % per_word))) & mask for i in range(entries)]


def decode_palette(container, minimum_bits):
    list_kind, palette = container['palette'].as_kind(9)
    require(bool(palette), 'empty palette')
    data = container.get('data')
    if len(palette) == 1:
        require(data is None, 'singleton palette has an unexpected data array')
        return list_kind, palette, [0] * 4096, 0, 0
    bits = max(minimum_bits, (len(palette) - 1).bit_length())
    raw = data.as_kind(12)
    indexes = unpack_padded(raw, 4096, bits)
    require(max(indexes) < len(palette), 'invalid palette index')
    return list_kind, palette, indexes, bits, len(raw) // 8


def block_entry(tag):
    if tag.kind == 8:
        return 'string', {'id': tag.value}
    fields = tag.as_kind(10)
    if fields.keys() == {''}:
        return 'empty_name_wrapper_string', {'id': tag[''].as_kind(8)}
    require(fields.keys() == {'id', 'properties'}, f'unexpected palette entry shape {list(fields)}')
    properties = tag['properties'].as_kind(10)
    return 'id_string_properties_compound', {'id': tag['id'].as_kind(8),
                                             'properties': {k: p.as_kind(8) for k, p in properties.items()}}


def xyz_from_index(chunk, sy, index):
    cx, cz = chunk
    return [16 * cx + (index & 15), 16 * sy + (index >> 8), 16 * cz + ((index >> 4) & 15)]


def index_from_xyz(x, y, z):
    return ((y & 15) << 8) | ((z & 15) << 4) | (x & 15)


def nibble(data, index):
    return (data[index >> 1] >> (4 * (index & 1))) & 15


def light_layer(raw):
    require(len(raw) == 2048, 'unexpected light array size')
    histogram = Counter()
    for byte, count in Counter(raw).items():
        histogram[byte & 15] += count
        histogram[byte >> 4] += count
    return {'bytes': len(raw), 'min': min(histogram), 'max': max(histogram),
            'zero': histogram[0], 'nonzero': 4096 - histogram[0]}


def metadata(world):
    level = level_data(world)
    spawn = level['spawn']
    x, y, z = struct.unpack('>3i', spawn['pos'].as_kind(11))
    require(spawn['dimension'].as_kind(8) == OVERWORLD, 'spawn is not in the Overworld')
    require(level['DataVersion'].as_kind(3) == DATA_VERSION, 'unexpected level.dat DataVersion')
    settings = nbt(inflate((world / GEN_SETTINGS_PATH).read_bytes(), 31))
    require(settings['DataVersion'].as_kind(3) == DATA_VERSION, 'unexpected generation DataVersion')
    data = settings['data']
    generator = data['dimensions'][OVERWORLD]['generator']
    expect_generator = {'type': 'minecraft:noise', 'settings': OVERWORLD,
                        'biome_source': {'type': 'minecraft:multi_noise', 'preset': OVERWORLD}}
    require(values(generator) == expect_generator, 'not a stock ordinary Overworld generator')
    require(data['seed'].as_kind(4) == SEED, 'wrong seed')
    require(data['generate_structures'].as_kind(1) == 0, 'structures were not disabled')
    packs = values(level['DataPacks'])
    require(packs['Enabled']['entries'] == ['vanilla'], 'expected only the vanilla data pack')
    return (x, y, z), {'data_version': DATA_VERSION, 'level_dat_fields': kinds(level),
                       'spawn': values(spawn), 'spawn_tag_kinds': kinds(spawn), 'packs': packs,
                       'world_gen_settings_path': GEN_SETTINGS_PATH.as_posix(),
                       'world_gen_settings_root_tag_kinds': kinds(settings),
                       'world_gen_settings_data_tag_kinds': kinds(data),
                       'world_gen_settings': values(settings)}


class Observations:
    def __init__(self):
        self.summary = defaultdict(Counter)
        self.light_by_y = {tag: defaultdict(Counter) for tag in LIGHT_TAGS}
        self.chunks = []
        self.entity_examples = {}
        self.mixed_biomes_5x5 = []
        self.block_palette_examples = {}
        self.sparse_sky_examples = {}
        self.block_light_examples = {}
        self.points = {}

    def increment(self, family, value):
        self.summary[family][value] += 1

    def inspect_section(self, sec, cx, cz, sy, inner):
        section = {'Y': sy, 'tag_kinds': kinds(sec)}
        self.increment('section_tag_shapes', ','.join(sorted(section['tag_kinds'])))
        if sy not in TERRAIN_Y:
            require(sec.get('block_states') is None and sec.get('biomes') is None,
                    'terrain palette outside world build height')
            return section, None, None
        pk, palette, bi, bits, words = decode_palette(sec['block_states'], 4)
        block_states = []
        for entry in palette:
            form, state = block_entry(entry)
            self.increment('block_palette_entry_forms', form)
            block_states.append(state)
            if inner and form not in self.block_palette_examples:
                self.block_palette_examples[form] = {
                    'section': [cx, sy, cz], 'list_element_tag': pk, 'entry': values(entry),
                    'entry_tag_kinds': kinds(entry) if entry.kind == 10 else None,
                    'properties_tag_kinds': kinds(entry['properties']) if form.endswith('compound') else None,
                }
        section['block_states'] = {'size': len(palette), 'list_element_tag': pk, 'bits': bits, 'longs': words}
        self.increment('block_palette_sizes', len(palette))
        self.increment('block_palette_data_longs', words)
        self.increment('block_palette_list_element_tags', pk)
        require(pk in (8, 10), 'unexpected block palette list type')
        bk, palette, pi, bits, words = decode_palette(sec['biomes'], 1)
        require(bk == 8, 'unexpected biome palette list type')
        names = [entry.as_kind(8) for entry in palette]
        section['biomes'] = {'size': len(palette), 'list_element_tag': bk, 'bits': bits, 'longs': words,
                             'palette': names}
        self.increment('biome_palette_sizes', len(palette))
        self.increment('biome_palette_data_longs', words)
        for name in names:
            self.increment('biome_names', name)
        if inner and len(names) > 1:
            places = {}
            for index, entry in enumerate(pi):
                name = names[entry]
                places.setdefault(name, xyz_from_index((cx, cz), sy, index))
                if len(places) == len(names):
                    break
            self.mixed_biomes_5x5.append({'section': [cx, sy, cz], 'storage': section['biomes'],
                                         'first_block_position': places})
        if (cx, cz, sy) == (0, 0, 4):
            for index, entry in enumerate(bi):
                if block_states[entry] == {'id': 'minecraft:oak_log', 'properties': {'axis': 'x'}}:
                    self.points['property_bearing_oak_log'] = {
                        'pos': xyz_from_index((cx, cz), sy, index), 'block': block_states[entry],
                        'biome': names[pi[index]],
                    }
                    break
        return section, (block_states, bi), (names, pi)

    def inspect_lights(self, coords, sections, full_sections, inner):
        chunks = {}
        for tag in LIGHT_TAGS:
            arrays = {sy: sec[tag].as_kind(7) for sy, sec in full_sections.items() if sec.get(tag) is not None}
            top = max(arrays, default=None)
            bottom = min(arrays, default=None)
            if arrays:
                self.increment(f'{tag}_first_stored_section_y', bottom)
                self.increment(f'{tag}_last_stored_section_y', top)
            chunks[tag] = {'stored_section_y': sorted(arrays), 'light_only_section_y': sorted(set(arrays) - set(TERRAIN_Y)),
                           'absent_section_y': sorted(set(LIGHT_Y) - set(arrays))}
            if tag == 'SkyLight':
                chunks[tag]['interior_gap_section_y'] = ([sy for sy in range(bottom, top) if sy not in arrays]
                                                         if arrays else [])
            for sy in LIGHT_Y:
                raw = arrays.get(sy)
                if raw is None:
                    self.light_by_y[tag][sy]['absent'] += 1
                    if inner and tag == 'SkyLight':
                        upper = next((i for i in sorted(arrays) if i > sy), None)
                        group = ('above_data' if upper is None else 'below_data' if upper == bottom
                                 else 'interior_gap')
                        if upper is None:
                            name = 'above_data_returns_15'
                            self.sparse_sky_examples.setdefault(name, {'chunk': coords, 'absent_section_y': sy,
                                'pos': xyz_from_index(coords, sy, 0), 'above_stored_section': top, 'inferred': 15})
                        else:
                            row = arrays[upper]
                            nibbles = [nibble(row, index) for index in range(256)]
                            for name, predicate in (('zero', lambda value: value == 0),
                                                     ('nonzero', lambda value: value > 0)):
                                first = next((i for i, value in enumerate(nibbles) if predicate(value)), None)
                                if first is not None:
                                    self.sparse_sky_examples.setdefault(group + '_' + name,
                                        {'chunk': coords, 'absent_section_y': sy,
                                         'pos': xyz_from_index(coords, sy, first),
                                         'source_pos': xyz_from_index(coords, upper, first),
                                         'source_section_y': upper, 'inferred': nibbles[first]})
                    continue
                stats = light_layer(raw)
                self.increment(f'{tag}_array_bytes', len(raw))
                self.light_by_y[tag][sy]['stored_all_zero' if not stats['nonzero'] else 'stored_nonzero'] += 1
                sections[sy][tag] = stats
                if inner and tag == 'BlockLight' and stats['nonzero']:
                    first = next(i for i in range(4096) if nibble(raw, i))
                    self.block_light_examples.setdefault('stored_nonzero', {'pos': xyz_from_index(coords, sy, first),
                                                                            'value': nibble(raw, first)})
            if inner and tag == 'BlockLight' and 4 not in arrays:
                self.block_light_examples.setdefault('absent_layer', {'pos': xyz_from_index(coords, 4, 0),
                                                                      'inferred': 0})
        return chunks

    def inspect_chunk(self, terrain, cx, cz, center, sample_points):
        coords = (cx, cz)
        inner = max(abs(cx - center[0]), abs(cz - center[1])) <= 2
        root = terrain.read(coords)
        require(root is not None, f'missing chunk {coords}')
        require(root['status'].as_kind(8) == 'minecraft:full', f'incomplete chunk {coords}')
        require(root['isLightOn'].as_kind(1) == 1, f'unlit chunk {coords}')
        require(root['DataVersion'].as_kind(3) == DATA_VERSION, f'data version mismatch in chunk {coords}')
        require((root['xPos'].as_kind(3), root['zPos'].as_kind(3)) == coords, f'coordinate mismatch {coords}')
        require(root['yPos'].as_kind(3) == TERRAIN_Y.start, f'world minimum section mismatch {coords}')
        record = terrain.region(coords).record(coords)
        self.increment('region_compression_ids', record[4])
        self.increment('chunk_tag_shapes', ','.join(sorted(kinds(root))))
        if inner:
            self.increment('5x5', 'full_and_lit')
        self.increment('15x15', 'full_and_lit')

        section_kind, sec_tags = root['sections'].as_kind(9)
        require(section_kind == 10, 'invalid section list element type')
        raw_sections = {tag['Y'].as_kind(1): tag for tag in sec_tags}
        require(len(raw_sections) == len(sec_tags), f'duplicate section heights in {coords}')
        require(set(TERRAIN_Y).issubset(raw_sections), f'missing terrain section(s) in {coords}')
        require(set(raw_sections).issubset(LIGHT_Y), f'unexpected section height in {coords}')
        self.increment('section_counts', len(sec_tags))
        sections = {}
        for sy, sec in sorted(raw_sections.items()):
            section, blocks, biomes = self.inspect_section(sec, cx, cz, sy, inner)
            sections[sy] = section
            for label, xyz in sample_points.items():
                x, y, z = xyz
                if (x >> 4, y >> 4, z >> 4) == (cx, sy, cz):
                    i = index_from_xyz(x, y, z)
                    self.points[label] = {'pos': xyz, 'block': blocks[0][blocks[1][i]], 'biome': biomes[0][biomes[1][i]]}
        lights = self.inspect_lights(coords, sections, raw_sections, inner)

        heightmaps = root['Heightmaps'].as_kind(10)
        heights = {}
        for name, hm in heightmaps.items():
            raw = hm.as_kind(12)
            data = unpack_padded(raw, 256, 9)
            require(max(data) <= 384, f'heightmap above build limit in {coords}')
            heights[name] = {'longs': len(raw) // 8, 'first_free_y_min': min(data) - 64,
                             'first_free_y_max': max(data) - 64}
            self.increment(f'heightmap_{name}_longs', len(raw) // 8)
        require(heightmaps.keys() == {'WORLD_SURFACE', 'OCEAN_FLOOR', 'MOTION_BLOCKING',
                                      'MOTION_BLOCKING_NO_LEAVES'}, f'incomplete heightmaps in {coords}')

        block_entities = root['block_entities'].as_kind(9)[1]
        self.increment('block_entities_per_chunk', len(block_entities))
        for entry in block_entities:
            key = entry['id'].as_kind(8)
            self.increment('block_entity_ids_15x15', key)
            if inner:
                self.increment('block_entity_ids_5x5', key)
            self.entity_examples.setdefault(key, {'chunk': coords, 'inside_5x5': inner,
                                                   'nbt': values(entry), 'tag_kinds': kinds(entry)})

        companion = terrain.read(coords, 'entities')
        separate = 0
        if companion is not None:
            self.increment('companion_entity_chunks', 'present')
            items = (companion.get('Entities') or companion.get('entities')).as_kind(9)[1]
            separate = len(items)
            for entity in items:
                self.increment('companion_entity_ids', entity['id'].as_kind(8))
        self.increment('companion_entities_per_chunk', separate)
        self.chunks.append({'chunk': coords, 'chunk_tag_kinds': kinds(root), 'inside_5x5': inner,
                            'light': lights, 'heightmaps': heights, 'sections': list(sections.values()),
                            'block_entity_count': len(block_entities), 'companion_entity_count': separate})


def scan(world):
    spawn, meta = metadata(world)
    x, y, z = spawn
    cx, cz = center = (x >> 4, z >> 4)
    terrain = World(world / TERRAIN_PATH)
    samples = {'spawn': spawn, 'spawn_underfoot': [x, y-1, z], 'surface': [x, 64, z],
               'spawn_column_bedrock': [x, -64, z], 'spawn_column_air': [x, 140, z],
               'jungle_at_mixed_boundary': [-32, 16, -32], 'lush_caves_at_mixed_boundary': [-28, 16, -32],
               'natural_mob_spawner': [19, 42, -27], 'natural_loot_chest': [17, 42, -27],
               'halo_terrain': [16 * (cx - 6), 48, 16 * (cz + 6)]}
    obs = Observations()
    for bz in range(cz - 7, cz + 8):
        for bx in range(cx - 7, cx + 8):
            obs.inspect_chunk(terrain, bx, bz, center, samples)
    require(obs.summary['5x5']['full_and_lit'] == 25, 'incomplete 5x5')
    require(obs.summary['15x15']['full_and_lit'] == 225, 'incomplete 15x15')
    require(set(samples).issubset(obs.points), 'missing acceptance sample points')
    return {'metadata': meta, 'spawn_chunk': center, 'terrain_directory': TERRAIN_PATH.as_posix(),
            'storage': {'terrain_section_y': list(TERRAIN_Y), 'valid_light_section_y': list(LIGHT_Y),
                        'stock_palette_storage': '4096 (16x16x16) blocks and persisted biomes per section; '
                          'index (y<<8)|(z<<4)|x, padded longs, minimum 4 block/1 biome bits when non-singleton',
                        'light_note': 'Fields marked inferred apply stock sparse-light lookup to saved arrays; '
                          'they are not stored nibble values for the absent section and were not wire-captured'},
            'counts': dict(obs.summary), 'light_by_section_y': obs.light_by_y,
            'sparse_sky_examples': obs.sparse_sky_examples, 'block_light_examples': obs.block_light_examples,
            'block_palette_examples': obs.block_palette_examples, 'block_entity_examples': obs.entity_examples,
            'samples': obs.points, 'mixed_biomes_5x5': obs.mixed_biomes_5x5, 'chunks': obs.chunks}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('world', type=Path)
    parser.add_argument('output', type=Path, help='existing report directory outside the save')
    args = parser.parse_args()
    world = world_path(args.world)
    output = args.output.resolve(strict=True)
    require(output.is_dir() and not output.is_relative_to(world), 'reports must be outside the save')
    require(not any((output / name).exists() for name in ('nbt-observations.json', 'world-sha256.json')),
            'select a report directory that does not contain these evidence files yet')
    world_hashes = manifest(world)
    report = scan(world)
    require(manifest(world) == world_hashes, 'world files changed during read-only validation')
    total_bytes = sum((world / path).stat().st_size for path in world_hashes)
    with (output / 'world-sha256.json').open('x', encoding='utf-8') as out:
        json.dump({'algorithm': 'sha256', 'root': str(world), 'file_count': len(world_hashes),
                   'total_bytes': total_bytes, 'files': dict(sorted(world_hashes.items()))}, out, indent=2)
        out.write('\n')
    report['world'] = str(world)
    report['world_file_count'] = len(world_hashes)
    report['world_total_bytes'] = total_bytes
    with (output / 'nbt-observations.json').open('x', encoding='utf-8') as out:
        json.dump(report, out, indent=2)
        out.write('\n')
    summary = {k: v for k, v in report.items() if k in {'spawn_chunk', 'samples', 'world_file_count',
                    'world_total_bytes', 'sparse_sky_examples', 'block_light_examples', 'counts'}}
    print(json.dumps(summary, indent=2))


if __name__ == '__main__':
    main()
