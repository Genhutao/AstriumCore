#!/usr/bin/env python3
"""Build Bukkit block data dispatch and regression checks from BlockDataApiFixture output."""
from __future__ import annotations

import argparse
import base64
import collections
import json
from pathlib import Path
import re
import textwrap
import zlib


ROOT = Path(__file__).resolve().parents[2]
TYPES = ROOT / 'java/rt/src/com/mcchajian/rt/bukkit/BlockDataTypes.java'
FLAGS = TYPES.with_name('BlockDataFlags.java')
METADATA = TYPES.with_name('BlockDataMetadata.java')
FACES = TYPES.with_name('BlockDataFaces.java')
CHECKS = ROOT / 'tools/server-bench/blockdata-probe/expected.json'
BASE = 'org.bukkit.block.data.BlockData'
WINDOW = 256


def window_checks(rows):
    for start in range(0, len(rows), WINDOW):
        group = rows[start:start + WINDOW]
        yield f"{zlib.crc32((''.join(row + chr(10) for row in group)).encode('utf8')):08x}"


def render_flags(palette, behavior):
    """Group identical material metadata, retaining state-dependent random ticks."""
    if len(behavior) != len(palette):
        raise ValueError('Expected one behavior row per state')
    flags = collections.defaultdict(set)
    ticks = collections.defaultdict(dict)
    tested = set()
    reactions = {'BREAK': 'PISTON_BREAK', 'BLOCK': 'PISTON_BLOCK', 'PUSH_ONLY': 'PISTON_PUSH_ONLY'}
    for index, (source, line) in enumerate(zip(palette, behavior)):
        block = source.split('\t')[1]
        fields = line.split('\t')
        if (len(fields) != 24 or int(fields[0]) != index
                or not all(0 <= int(v) < len(palette) for v in fields[1:6])
                or not 0 <= int(fields[6]) <= 15
                or not all(v in ('true', 'false') for v in fields[7:11])
                or fields[11] not in {'MOVE', *reactions}):
            raise ValueError(f'Invalid behavior at state {index}')
        tools = fields[23].split()
        if len(tools) != (0 if block in tested else 40) or any(
                not re.fullmatch(r'[01]:[0-9.E]+:[0-9.E]+', result) for result in tools):
            raise ValueError('Invalid or missing tool checks for ' + block)
        tested.add(block)
        setters = fields[12].split()
        if any(not re.fullmatch(r'set[A-Z][A-Za-z0-9]*=[0-9]+', item)
               or int(item.split('=')[1]) >= len(palette) for item in setters):
            raise ValueError(f'Invalid setter result at state {index}')
        _, occluding, tool, tick, _, piston = fields[6:12]
        flags[block].add((occluding, tool, piston))
        ticks[block][index] = tick == 'true'
    groups = collections.defaultdict(list)
    exceptions = []
    for block, values in flags.items():
        if len(values) != 1:
            raise ValueError('Unexpected nonconstant material property for ' + block)
        occluding, tool, piston = next(iter(values))
        enabled = []
        if occluding == 'true':
            enabled.append('OCCLUDING')
        if tool == 'true':
            enabled.append('REQUIRES_TOOL')
        if piston != 'MOVE':
            enabled.append(reactions[piston])
        # Only store the minority of states for materials with different tick behavior.
        states = ticks[block]
        default = sum(states.values()) > len(states) // 2
        if default:
            enabled.append('RANDOM_TICK')
        different = [state for state, active in states.items() if active != default]
        if different:
            enabled.append('VARIABLE_TICK')
            exceptions.append((block, different))
        groups[' | '.join(enabled) or '0'].append(block.upper())
    code = [
        'package com.mcchajian.rt.bukkit;',
        '',
        'import org.bukkit.Material;',
        '',
        '/** Generated from observable protocol 774 BlockData attributes by tools/codegen/block_data_types.py. */',
        'public final class BlockDataFlags {',
        '    private BlockDataFlags() {}',
        '',
        '    static final int OCCLUDING = 1;',
        '    static final int REQUIRES_TOOL = 2;',
        '    static final int PISTON_BREAK = 4;',
        '    static final int PISTON_BLOCK = 8;',
        '    static final int PISTON_PUSH_ONLY = 16;',
        '    static final int RANDOM_TICK = 32;',
        '    static final int VARIABLE_TICK = 64;',
        '',
        '    public static boolean isOccluding(Material material) {',
        '        return (of(material) & OCCLUDING) != 0;',
        '    }',
        '',
        '    static int of(Material material) {',
        '        return switch (material) {',
    ]
    for expr, names in sorted(groups.items()):
        if expr != '0':
            case = 'case ' + ', '.join(sorted(names)) + ' -> ' + expr + ';'
            code += textwrap.wrap(case, width=116, initial_indent=' ' * 12, subsequent_indent=' ' * 20,
                                  break_long_words=False, break_on_hyphens=False)
    code += ['            default -> 0;', '        };', '    }', '',
             '    static boolean randomlyTicked(Material material, int state) {',
             '        int flags = of(material);',
             '        boolean active = (flags & RANDOM_TICK) != 0;',
             '        if ((flags & VARIABLE_TICK) == 0) return active;',
             '        return switch (state) {']
    for name, ids in exceptions:
        code.append('            case ' + ', '.join(map(str, ids)) + ' -> !active; // ' + name)
    code += ['            default -> active;', '        };', '    }', '}', '']
    return '\n'.join(code)


def render_metadata(palette, behavior):
    # State exceptions are sparse. Keep the common values grouped by material, with
    # the uncommon IDs in a separate switch so callers never need to parse strings.
    material_values = collections.defaultdict(dict)
    placement = {}
    profiles = {}
    for i, (source, facts) in enumerate(zip(palette, behavior)):
        block = source.split('\t')[1].upper()
        color, item, volume, pitch, *sounds = facts.split('\t')[13:22]
        if (not 0 <= int(color) <= 0xffffff or not re.fullmatch(r'[a-z0-9_]+', item)
                or not all(re.fullmatch(r'[0-9]+\.[0-9]+', v) for v in (volume, pitch))
                or len(sounds) != 5 or not all(re.fullmatch(r'[a-z0-9_.]+', snd) for snd in sounds)):
            raise ValueError(f'Invalid block metadata at state {i}')
        if placement.setdefault(block, item.upper()) != item.upper():
            raise ValueError('Multiple placement materials for ' + block)
        profile = (volume, pitch, *sounds)
        index = profiles.setdefault(profile, len(profiles))
        if index > 255:
            raise ValueError('More than 256 block sound groups')
        material_values[block][i] = index << 24 | int(color)
    by_value = collections.defaultdict(list)
    exceptions = collections.defaultdict(list)
    alternate = collections.defaultdict(list)
    for name, states in material_values.items():
        default = collections.Counter(states.values()).most_common(1)[0][0]
        by_value[default].append(name)
        for state, value in states.items():
            if value != default:
                exceptions[value].append(str(state))
        if name != placement[name]:
            alternate[placement[name]].append(name)
    code = [
        'package com.mcchajian.rt.bukkit;',
        '',
        'import org.bukkit.Material;',
        'import org.bukkit.Sound;',
        '',
        '/** Generated from the 1.21.11 public BlockData API by tools/codegen/block_data_types.py. */',
        'final class BlockDataMetadata {',
        '    private BlockDataMetadata() {}',
        '',
        '    static Material placement(Material type) {',
        '        return switch (type) {',
    ]

    def cases(mapping, expression, depth):
        for value, labels in sorted(mapping.items()):
            case = 'case ' + ', '.join(labels) + ' -> ' + expression(value) + ';'
            code.extend(textwrap.wrap(case, width=116, initial_indent=' ' * depth, subsequent_indent=' ' * (depth + 8),
                                      break_long_words=False, break_on_hyphens=False))

    cases(alternate, lambda name: 'Material.' + name, 12)
    code += ['            default -> type;', '        };', '    }', '',
             '    static int mapColor(Material type, int state) {',
             '        return packed(type, state) & 0xffffff;',
             '    }', '',
             '    static BlockSoundProfile sound(Material type, int state) {',
             '        return Sounds.GROUPS[packed(type, state) >>> 24];',
             '    }', '',
             '    // Upper byte indexes the sound profile, low 24 bits are the map RGB.',
             '    private static int packed(Material type, int state) {',
             '        return switch (state) {']
    cases(exceptions, lambda raw: f'0x{raw:08x}', 12)
    code.append('            default -> switch (type) {')
    cases(by_value, lambda raw: f'0x{raw:08x}', 16)
    code += ['                default -> throw new IllegalArgumentException("Not a block material: " + type);',
             '            };', '        };', '    }', '',
             '    private static final class Sounds {',
             '        static final BlockSoundProfile[] GROUPS = {']
    for (volume, pitch, *sounds), index in profiles.items():
        code.append(f'            new BlockSoundProfile({volume}f, {pitch}f, // {index}')
        args = ', '.join('Sound.' + key.upper().replace('.', '_') for key in sounds) + '),'
        code += textwrap.wrap(args, width=116, initial_indent=' ' * 20, subsequent_indent=' ' * 20,
                              break_long_words=False, break_on_hyphens=False)
    code += ['        };', '    }', '}', '']
    return '\n'.join(code)


def render_faces(behavior):
    # Six directions by three support types are reduced to one byte per state.
    masks = {}
    indices = bytearray()
    for row in behavior:
        flags = int(row.split('\t')[22])
        if not 0 <= flags < (1 << 18):
            raise ValueError('Invalid block support mask')
        indices.append(masks.setdefault(flags, len(masks)))
    if len(masks) > 256:
        raise ValueError('More than 256 face support masks')
    packed = base64.b64encode(indices).decode('ascii')
    output = [
        'package com.mcchajian.rt.bukkit;',
        '',
        'import java.util.Base64;',
        'import org.bukkit.block.BlockFace;',
        'import org.bukkit.block.BlockSupport;',
        '',
        '/** Generated by tools/codegen/block_data_types.py from six faces and three support types per state. */',
        'final class BlockDataFaces {',
        '    private BlockDataFaces() {}',
        '',
        '    static boolean sturdy(int state, BlockFace face, BlockSupport support) {',
        '        if (face == null || support == null) throw new IllegalArgumentException("Face and support are required");',
        '        int shift = switch (face) {',
        '            case DOWN -> 0;',
        '            case UP -> 3;',
        '            case NORTH -> 6;',
        '            case SOUTH -> 9;',
        '            case WEST -> 12;',
        '            case EAST -> 15;',
        '            default -> throw new NullPointerException("No axial direction for " + face);',
        '        };',
        '        int bit = switch (support) { case FULL -> 1; case CENTER -> 2; case RIGID -> 4; };',
        '        return (MASKS[STATES[state] & 255] & (bit << shift)) != 0;',
        '    }',
        '',
        '    private static final int[] MASKS = {',
    ]
    output += textwrap.wrap(', '.join(f'0x{flags:05x}' for flags in masks), width=116,
                            initial_indent=' ' * 12, subsequent_indent=' ' * 12)
    output += ['    };', '', '    private static final byte[] STATES = Base64.getDecoder().decode(']
    output += ['            "' + packed[i:i + 96] + ('" +' if i + 96 < len(packed) else '");')
               for i in range(0, len(packed), 96)]
    output += ['}', '']
    return '\n'.join(output)


def render(reference, behavior_reference):
    blocks = {}
    rows = reference.read_text(encoding='utf8').splitlines()
    behavior = behavior_reference.read_text(encoding='utf8').splitlines()
    for index, row in enumerate(rows):
        state, block, api, canonical, _ = row.split('\t')
        if (int(state) != index or not re.fullmatch(r'[a-z0-9_]+', block)
                or not re.fullmatch(r'org\.bukkit\.block\.data\.(type\.)?[A-Za-z0-9]+', api)
                or not canonical.partition('[')[0] == 'minecraft:' + block):
            raise ValueError(f'Unexpected registry row {index}')
        if blocks.setdefault(block, api) != api:
            raise ValueError(f'One material has multiple data interfaces: {block}')
    by_type = collections.defaultdict(list)
    for key, name in blocks.items():
        by_type[name].append(key.upper())
    if (len(rows), len(blocks), len(by_type)) != (29671, 1166, 114):
        raise ValueError('Expected the complete protocol 774 block registry')
    output = [
        'package com.mcchajian.rt.bukkit;',
        '',
        'import org.bukkit.Material;',
        '',
        '/** Generated by tools/codegen/block_data_types.py from the public 1.21.11 API types. */',
        'final class BlockDataTypes {',
        '    private BlockDataTypes() {}',
        '',
    ]
    def symbol(type_name):
        return 'TYPE_' + re.sub(r'([a-z])([A-Z])', r'\1_\2', type_name.split('.')[-1]).upper()
    for name in sorted(by_type):
        output.append('    private static final Class<?>[] ' + symbol(name) + ' = {' + name + '.class};')
    output += ['', '    static Class<?>[] interfaces(Material type) {', '        return switch (type) {']
    for name, materials in sorted(by_type.items()):
        if name == BASE:
            continue
        case = 'case ' + ', '.join(sorted(materials)) + ' -> ' + symbol(name) + ';'
        output += textwrap.wrap(case, width=116, initial_indent=' ' * 12, subsequent_indent=' ' * 20,
                                break_long_words=False, break_on_hyphens=False)
    output += ['            default -> ' + symbol(BASE) + ';', '        };', '    }', '}', '']
    info = {'protocol': 774, 'states': len(rows), 'blocks': len(blocks), 'data_types': len(by_type),
            'window': WINDOW, 'crc32': list(window_checks(rows)),
            'setter_checks': sum(len(row.split('\t')[12].split()) for row in behavior),
            'sound_groups': len({tuple(row.split('\t')[15:22]) for row in behavior}),
            'support_profiles': len({row.split('\t')[22] for row in behavior}),
            'tool_checks': sum(len(row.split('\t')[23].split()) for row in behavior),
            'behavior_crc32': list(window_checks(behavior))}
    return {TYPES: '\n'.join(output), FLAGS: render_flags(rows, behavior),
            METADATA: render_metadata(rows, behavior), FACES: render_faces(behavior),
            CHECKS: json.dumps(info, indent=2) + '\n'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reference', type=Path, help='TSV emitted by tools/server-bench/BlockDataApiFixture.java')
    parser.add_argument('behavior_reference', type=Path, help='Behavior TSV emitted by the same fixture')
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    for path, content in render(args.reference, args.behavior_reference).items():
        if args.check:
            if not path.is_file() or path.read_text(encoding='utf8') != content:
                raise SystemExit('Stale output: ' + str(path))
        else:
            path.write_text(content, encoding='utf8', newline='\n')
    print('1166 blocks, 29671 states, 114 Bukkit interfaces')


if __name__ == '__main__':
    main()
