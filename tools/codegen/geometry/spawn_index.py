"""Build the protocol 774 spawn predicates, pack sizes and biome weights.

Run with JDK 21 and --libs pointing to the local 1.21.11 release reports
libraries. The verification fixture is optional and never shipped.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import zipfile

from blast_index import JAR_HASH, ROOT
from collision_index import pages

OUTPUT = ROOT / 'native/gen/spawn_rules.gen.h'
ORACLE_HASH = '2e96bc0242c5d4808d512982e1895d9bd90add2619f9a9f007e432216681f595'
CATEGORIES = ('monster', 'creature')


def registry(libs):
    jars = sorted(p.resolve() for p in libs.glob('*.jar'))
    release = [p for p in jars if p.stat().st_size == 19781420
               and hashlib.sha256(p.read_bytes()).hexdigest() == JAR_HASH]
    if len(release) != 1:
        raise ValueError(f'Expected one unmodified 1.21.11 inner server jar in {libs}')
    with zipfile.ZipFile(release[0]) as jar:
        biomes = {Path(key).stem: json.loads(jar.read(key))['spawners'] for key in jar.namelist()
                  if key.startswith('data/minecraft/worldgen/biome/') and key.endswith('.json')}
        tags = {key[26:-5]: json.loads(jar.read(key))['values'] for key in jar.namelist()
                if key.startswith('data/minecraft/tags/block/') and key.endswith('.json')}
    if len(biomes) != 65 or 'animals_spawnable_on' not in tags:
        raise ValueError('Missing biome or tag data')
    names = sorted({row['type'].removeprefix('minecraft:') for biome in biomes.values()
                    for cat in CATEGORIES for row in biome[cat]} | {'blaze'})
    return [release[0], *(p for p in jars if p != release[0])], biomes, tags, names


def inspect(jars, names):
    with tempfile.TemporaryDirectory(prefix='astrium-spawn-') as directory:
        work = Path(directory)
        cp = os.pathsep.join(map(str, [work, *jars]))
        (work / 'cp.args').write_text('-classpath "' + cp.replace('\\', '/') + '"\n', encoding='utf8')
        source = Path(__file__).resolve().with_name('SpawnProbe.java')
        subprocess.run(['javac', '-J-XX:ActiveProcessorCount=2', '--release', '21', '-encoding', 'UTF-8',
                        '-proc:none', '-d', '.', str(source)], cwd=work, check=True)
        subprocess.run(['java', '-XX:ActiveProcessorCount=2', '-Xmx640m', '@cp.args',
                        'probe.SpawnProbe', 'oracle.bin', *names], cwd=work, check=True)
        return (work / 'oracle.bin').read_bytes()


def rows(raw, names):
    buf = io.BytesIO(raw)
    count, species = struct.unpack('>II', buf.read(8))
    if count != 29671 or species != len(names) or species > 64:
        raise ValueError('Unexpected registry shape')
    for _ in range(count):
        size, = struct.unpack('>H', buf.read(2))
        yield (buf.read(size).decode('ascii'), *struct.unpack('>QQ', buf.read(16)))
    if buf.read(1):
        raise ValueError('Trailing data')


def render(raw, biomes, tags, names, fixture=None):
    if hashlib.sha256(raw).hexdigest() != ORACLE_HASH:
        raise ValueError('Unexpected ground or clearance data')

    def tag(key):
        blocks = set()
        for value in tags[key]:
            if value.startswith('#minecraft:'):
                blocks.update(tag(value[11:]))
            else:
                blocks.add(value.removeprefix('minecraft:'))
        return blocks

    special = {'armadillo': 'armadillo', 'mooshroom': 'mooshrooms', 'goat': 'goats',
               'camel': 'camels', 'fox': 'foxes', 'frog': 'frogs', 'parrot': 'parrots',
               'rabbit': 'rabbits', 'wolf': 'wolves'}
    passive = {row['type'][10:] for biome in biomes.values() for row in biome['creature']}
    substrates = {}
    for index, name in enumerate(names):
        if name not in passive or name == 'strider':
            continue
        blocks = tag(special.get(name, 'animals') + '_spawnable_on')
        if name == 'turtle':
            blocks = {'sand', 'red_sand'}
        if name == 'polar_bear':
            blocks |= tag('polar_bears_spawnable_on_alternate')
        for key in blocks:
            substrates[key] = substrates.get(key, 0) | (1 << index)

    # Bootstrap alone has not bound the datapack tags. Provide the two spawn
    # exclusions explicitly. Heat, damaging plants and portals are unsafe.
    excluded = tag('invalid_spawn_inside') | tag('prevent_mob_spawning_inside') | tag('fire') | {
        'nether_portal', 'wither_rose', 'sweet_berry_bush', 'powder_snow', 'cactus', 'pointed_dripstone'}
    profiles, ids = {}, []
    for key, support, clear in rows(raw, names):
        mask = (support, 0 if key in excluded else clear, substrates.get(key, 0))
        ids.append(profiles.setdefault(mask, len(profiles)))
        if fixture:
            fixture.write(struct.pack('<QQQ', *mask))
    tables = [pages(ids, shift) for shift in range(2, 9)]
    page, codes, shift = min((t for t in tables if max(t[0]) < 256), key=lambda t: len(t[0]) + len(t[1]))
    if len(profiles) > 256:
        raise ValueError('Profile IDs overflow')
    weights = []
    pools = {}

    def pool(entries):
        group = tuple((names.index(row['type'][10:]), row['weight'], row['minCount'], row['maxCount'])
                      for row in entries)
        if group not in pools:
            start = len(weights)
            total = 0
            for species, weight, low, high in group:
                total += weight
                if not (weight > 0 and total <= 65535 and 0 < low <= high < 256):
                    raise ValueError(group)
                weights.append((total, species, low, high))
            pools[group] = '{%d,%d,%d}' % (start, len(group), total)
        return pools[group]

    groups = [(name, *(pool(biomes[name][category]) for category in CATEGORIES)) for name in sorted(biomes)]
    lines = ['// Generated by tools/codegen/geometry/spawn_index.py from the 1.21.11 server.',
             '#pragma once', '#include <cstdint>', '#include <string_view>', '',
             'namespace mc::spawning::index {',
             f'inline constexpr unsigned states={len(ids)}, shift={shift};',
             'struct Profile { std::uint64_t support, clear, pasture; };',
             'inline constexpr Profile profiles[]{']
    for mask in profiles:
        lines.append('    {' + ','.join(f'0x{v:x}ULL' for v in mask) + '},')
    lines.append('};')
    for label, values in [('pages', page), ('lookup', codes)]:
        lines.append('inline constexpr std::uint8_t ' + label + '[]{')
        for first in range(0, len(values), 32):
            lines.append('    ' + ','.join(map(str, values[first:first+32])) + ',')
        lines.append('};')
    lines.append('inline constexpr const char* names[]{')
    lines.extend(f'    "{name}",' for name in names)
    lines.extend(['};', 'struct Entry { std::uint16_t cumulative; std::uint8_t species, low, high; };',
                  'struct Pool { std::uint16_t start,count,total; };',
                  'struct Biome { std::string_view key; Pool monsters, creatures; };',
                  'inline constexpr Entry entries[]{'])
    lines.extend('    {%d,%d,%d,%d},' % row for row in weights)
    lines.extend(['};', 'inline constexpr Biome biomes[]{'])
    lines.extend('    {"minecraft:%s",%s,%s},' % row for row in groups)
    lines.extend(['};', '} // namespace mc::spawning::index', ''])
    print(f'states={len(ids)} profiles={len(profiles)} entities={len(names)} biomes={len(groups)} '
          f'entries={len(weights)} tables={len(page)+len(codes)} bytes')
    return '\n'.join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--libs', type=Path, required=True)
    parser.add_argument('--output', type=Path, default=OUTPUT)
    parser.add_argument('--check', action='store_true')
    parser.add_argument('--oracle', type=Path, help='Keep per-state masks for independent C++ parity checks')
    args = parser.parse_args()
    jars, biomes, tags, names = registry(args.libs)
    raw = inspect(jars, names)
    fixture = io.BytesIO() if args.oracle else None
    data = render(raw, biomes, tags, names, fixture)
    if args.check:
        if args.output.read_text(encoding='ascii') != data:
            raise SystemExit('Stale spawn table')
    else:
        args.output.write_bytes(data.encode('ascii'))
    if fixture:
        args.oracle.write_bytes(fixture.getvalue())


if __name__ == '__main__':
    main()
