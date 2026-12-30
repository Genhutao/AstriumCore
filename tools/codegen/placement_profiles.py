#!/usr/bin/env python3
"""Compress 1.21.11 placement observations into indexed, allocation-free native lookups."""
from __future__ import annotations

import argparse
from base64 import b64decode
from itertools import groupby
from pathlib import Path

COUNT = 29671
OUTPUT = Path(__file__).resolve().parents[2] / 'native/gen/placement_profiles.gen.h'
REFUSED = -128


def offsets(values, base, step):
    # Dry equals flowing water and the exact middle equals the lower half for every exported item.
    rows = []
    for pos in range(0, len(values), step * 3):
        low, middle, high = (values[pos + step * i:pos + step * (i + 1)] for i in range(3))
        if low != middle:
            raise ValueError(f'Center click requires a separate row for {base}')
        rows.extend(low + high)
    if step == 24:
        if rows[:48] != rows[96:]:
            raise ValueError(f'Flowing water requires a separate row for {base}')
        rows = rows[:96]
    if any(value != -1 and not (0 < value < COUNT and -127 <= value - base <= 127) for value in rows):
        raise ValueError(f'Invalid state or unsupported delta at {base}')
    return tuple(REFUSED if value == -1 else value - base for value in rows)


def profiles(path):
    sources = None
    shapes, stacks, items = {}, {}, {}
    order = {}
    for raw in path.read_text(encoding='ascii').splitlines():
        kind, name, *fields = raw.split('\t')
        if kind == 'sources' and sources is None:
            sources = b64decode(name, validate=True)
            continue
        if kind == 'place' and name not in items:
            family, packed, *states = fields
            base, values = int(packed), list(map(int, states))
            if len(values) != 216 or not 0 < base < COUNT or base in order:
                raise ValueError(f'Invalid placement profile {name}')
            index = shapes.setdefault(offsets(values, base, 24), len(shapes))
            items[name] = (family, base, index, {}, values)
            order[base] = name
        elif kind == 'stack':
            before, *values = map(int, fields)
            dictionary = items[name][3]
            if len(values) != 72 or not 0 < before < COUNT or before in dictionary:
                raise ValueError(f'Invalid stack profile {name}/{before}')
            dictionary[before] = (stacks.setdefault(offsets(values, before, 6), len(stacks)), values)
        else:
            raise ValueError(f'Unexpected or duplicate row {kind}/{name}')
    if sources is None or len(sources) != (COUNT + 7) // 8 or len(items) != 320:
        raise ValueError('Expected the protocol 774 source mask and 320 items')
    models, indices, sequences, slots = {}, [], {}, []
    for base, name in sorted(order.items()):
        family, _, index, variants, _ = items[name]
        low = min(variants, default=base)
        ids = tuple(variants[state][0] for state in range(low, low + len(variants)))
        if variants and (base not in variants or not -127 <= low - base <= 0):
            raise ValueError(f'Unsupported stack range {name}')
        if ids not in sequences:
            sequences[ids] = len(slots)
            slots.extend(ids)
        model = (index, low - base, len(ids), sequences[ids])
        indices.append((base, models.setdefault(model, len(models) + 1)))
    if max(map(len, (models, shapes, stacks, slots))) > 255:
        raise ValueError('Placement index exceeds one byte')
    check(items, indices, list(models), list(shapes), list(stacks), slots)
    return sources, shapes, stacks, indices, models, slots


def check(items, indices, models, shapes, stacks, slots):
    """Reconstruct every raw result through the compressed indices, including failures."""
    lookup = dict(indices)
    placements = merges = 0
    for family, base, _, variants, values in items.values():
        row, first, _, start = models[lookup[base] - 1]
        for sample, expected in enumerate(values):
            fluid, portion = divmod(sample, 72)
            height, side = divmod(portion, 24)
            delta = shapes[row][(fluid == 1) * 48 + (height == 2) * 24 + side]
            if expected != (-1 if delta == REFUSED else base + delta):
                raise ValueError((base, family, sample))
            placements += 1
        for previous, (_, answers) in variants.items():
            table = stacks[slots[start + previous - base - first]]
            for sample, expected in enumerate(answers):
                mode, portion = divmod(sample, 18)
                height, side = divmod(portion, 6)
                delta = table[mode * 12 + (height == 2) * 6 + side]
                if expected != (-1 if delta == REFUSED else previous + delta):
                    raise ValueError((base, family, previous, sample))
                merges += 1
    print(f'{len(items)} materials, {len(models)} models, {placements} placements, {merges} stack cases')


def chunks(values, width, indent='    '):
    values = list(map(str, values))
    return ''.join(indent + ', '.join(values[first:first + width]) + ',\n'
                   for first in range(0, len(values), width))


def emit(source):
    sources, shapes, stacks, indices, models, slots = profiles(source)
    result = '''#pragma once

#include <array>
#include <cstdint>

// Generated by tools/codegen/placement_profiles.py from independent 774 observations.
namespace mc::net::placement::detail {

struct Model {
    std::uint8_t shape;
    std::int8_t first;
    std::uint8_t count;
    std::uint8_t slot;
};

inline constexpr Model models[] = {
    {0, 0, 0, 0},
'''
    for row in models:
        result += '    {' + ', '.join(map(str, row)) + '},\n'
    result += '};\ninline constexpr std::uint8_t slots[] = {\n' + chunks(slots, 18) + '};\n'
    result += 'inline constexpr std::array<std::uint8_t, 29671> by_default = [] {\n'
    result += '    std::array<std::uint8_t, 29671> table{};\n'
    for code, pairs in groupby(sorted(indices, key=lambda entry: entry[1]), key=lambda entry: entry[1]):
        result += '    for (int id : {\n' + chunks((item[0] for item in pairs), 12, '            ')
        result += '    }) table[static_cast<std::size_t>(id)] = ' + str(code) + ';\n'
    result += '    return table;\n}();\n'
    for name, table, size in [('shapes', shapes, 96), ('merges', stacks, 48)]:
        result += f'inline constexpr std::int8_t {name}[][{size}] = {{\n'
        for row in table:
            result += '    {\n' + chunks(row, 16, '        ') + '    },\n'
        result += '};\n'
    words = [int.from_bytes(sources[i:i + 8], 'little') for i in range(0, len(sources), 8)]
    result += 'inline constexpr std::uint64_t water[] = {\n'
    result += chunks((f'0x{value:016x}ULL' for value in words), 4)
    return result + '};\n\n} // namespace mc::net::placement::detail\n'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('observed', type=Path)
    parser.add_argument('--output', type=Path, default=OUTPUT)
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    text = emit(args.observed)
    if args.check:
        if not args.output.is_file() or args.output.read_text(encoding='ascii') != text:
            raise SystemExit(f'Stale profile data in {args.output}')
    else:
        args.output.write_text(text, encoding='ascii', newline='\n')


if __name__ == '__main__':
    main()
