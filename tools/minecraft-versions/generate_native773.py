#!/usr/bin/env python3
"""Generate the optional 1.21.9/10 direct PLAY tables from three local official server JARs."""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import subprocess
import tempfile

from release_chunks import bounded, require
from run_play393_dual import sha256_file, write_json
from verify_legacy_preview import BUILD_STOCK, stock_classpath
from viaproxy import Payload, check_java, encode_string, encode_varint, loopback_java_hosts

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'native/tests/registry_773_mojang.java'
VERSIONS = ('1.21.9', '1.21.10', '1.21.11')
OLD = VERSIONS[:2]
TABLES = ('item', 'entity_type', 'sound_event', 'data_component_type', 'custom_stat', 'mob_effect',
          'damage_type', 'enchantment')
FILENAME = 'protocol-773.bin'
DIGEST = 'accb5feb99b4b87977848dbc4046bc86e127c18c1dd9560c883736b4336840a5'
PACKET_DIGESTS = {
    773: '27c63f68e35f7a2662fd633b7f50ae7d321824f64d07f4fb2b2b7e1d3c63cbf8',
    774: '53db6f160d5546bf7dd7a2a121ed21cbf56164665d01353789c670b9e974baf3',
}


def export(java, version, directory, references):
    bundle = references / version / 'server.jar'
    with bundle.open('rb') as src:
        require((bundle.stat().st_size, hashlib.file_digest(src, 'sha1').hexdigest()) == BUILD_STOCK[version],
                f'wrong pinned {version} server JAR')
    directory.mkdir()
    prefix = [str(java), '-XX:ActiveProcessorCount=1', '-XX:+UseSerialGC', '-Xmx240m', '-Djava.awt.headless=true',
              loopback_java_hosts(directory)]
    with tempfile.TemporaryDirectory(dir=directory) as work, (directory / 'export.log').open('xb') as log:
        cmd = prefix + ['--class-path', stock_classpath(bundle, version, 773 if version in OLD else 774, Path(work))]
        subprocess.run(cmd + ['net.minecraft.data.Main', '--reports', '--output', 'dump'], cwd=directory,
                       stdout=log, stderr=subprocess.STDOUT, timeout=240, check=True)
        if version in OLD:
            registry = directory / 'registry'
            registry.mkdir()
            subprocess.run(cmd + [str(SOURCE), str(registry), version], cwd=directory,
                           stdout=log, stderr=subprocess.STDOUT, timeout=240, check=True)
    return {'server_sha1': BUILD_STOCK[version][1], 'log': sha256_file(directory / 'export.log')}


def dynamic_ids(encoded):
    frames, result = Payload(encoded), {}
    while frames.offset != len(frames.data):
        packet = Payload(frames.read(bounded(frames, 1 << 20, 'registry packet length')))
        require(packet.varint() == 7, 'wrong registry packet id')
        name = packet.string()
        entries = []
        for _ in range(bounded(packet, 4096, 'dynamic registry size')):
            entries.append(packet.string())
            require(packet.read(1) == b'\0', 'unexpected NBT in known pack path')
        require(name not in result and len(entries) == len(set(entries)), 'duplicate registry or key')
        packet.finish()
        result[name] = entries
    return result


def canonical_tags(encoded):
    """Vanilla's registry and tag maps have no iteration order. Keep member lists exactly as encoded."""
    frames = Payload(encoded)
    packet = Payload(frames.read(bounded(frames, 1 << 20, 'tags packet length')))
    frames.finish()
    require(packet.varint() == 13, 'expected Update Tags')
    tables = {}
    total = members = 0
    for _ in range(bounded(packet, 128, 'tag registries')):
        key = packet.string()
        require(key not in tables, 'duplicate tag registry')
        tags = tables[key] = {}
        for _ in range(bounded(packet, 4096, 'tags')):
            name = packet.string()
            require(name not in tags, 'duplicate tag')
            array = [bounded(packet, 65535, 'tag entry') for _ in range(bounded(packet, 65535, 'tag entries'))]
            members += len(array)
            tags[name] = encode_varint(len(array)) + b''.join(encode_varint(n) for n in array)
        total += len(tags)
    packet.finish()
    payload = bytearray(b'\x0d' + encode_varint(len(tables)))
    for key, tags in sorted(tables.items()):
        payload += encode_string(key) + encode_varint(len(tags))
        for name, array in sorted(tags.items()):
            payload += encode_string(name) + array
    return encode_varint(len(payload)) + payload, [len(tables), total, members]


def states(blocks):
    result = {}
    for name, block in blocks.items():
        for state in block['states']:
            key = name, tuple(sorted(state.get('properties', {}).items()))
            require(key not in result, 'duplicate block state')
            result[key] = state['id']
    require(sorted(result.values()) == list(range(29671)), 'incomplete block state coverage')
    return result


def static_ids(registry):
    ids = sorted((value['protocol_id'], name) for name, value in registry['entries'].items())
    require([i for i, _ in ids] == list(range(len(ids))), 'sparse registry')
    return [name for _, name in ids]


def table(old, new):
    lookup = {name: i for i, name in enumerate(new)}
    require(len(lookup) == len(new) and len(old) == len(set(old)) and set(old) <= lookup.keys(),
            'duplicate entry or no backend equivalent')
    mapped = [lookup[key] for key in old]
    raw = struct.pack('>HH', len(old), len(new)) + struct.pack('>' + 'H' * len(mapped), *mapped)
    return raw, {'source': len(old), 'backend': len(new), 'changed': sum(n != i for i, n in enumerate(mapped)),
                 'missing': sorted(set(new) - set(old))}


def assemble(directories):
    old, next_patch, current = [d / 'dump/reports' for d in directories]
    old_configs = [d / 'registry' for d in directories[:2]]
    payloads = []
    for name in ('full', 'known', 'tags'):
        values = [(d / (name + '.bin')).read_bytes() for d in old_configs]
        if name == 'tags':
            normalized = list(map(canonical_tags, values))
            require(normalized[0] == normalized[1], 'old release tags differ')
            values = [n[0] for n in normalized]
            tag_counts = normalized[0][1]
        require(values[0] == values[1], 'registry frames differ between old patch releases')
        payloads.append(values[0])
    earlier = dynamic_ids(payloads[1])
    source = ROOT / 'tools/codegen/gen-tags/data/registries_774.json'
    existing = {t['key']: t['entries'] for t in json.loads(source.read_text('utf8'))['core_registries']}
    require(len(earlier) == 21 and sum(map(len, earlier.values())) == 363 and
            set(existing) - set(earlier) == {'minecraft:timeline', 'minecraft:zombie_nautilus_variant'},
            'wrong synchronized registry names or size')
    for key, names in earlier.items():
        if key not in ('minecraft:enchantment', 'minecraft:damage_type'):
            require(existing[key] == names, f'changed dynamic ID in {key}')

    def compare(name):
        filename = name + '.json'
        require(sha256_file(old / filename) == sha256_file(next_patch / filename),
                f'{name} differ between 1.21.9 and 1.21.10')
        return (json.loads((d / filename).read_text('utf8')) for d in (old, current))

    before, after = compare('blocks')
    block_states = states(before)
    require(block_states == states(after), 'different block state IDs or properties')
    a, b = compare('packets')
    menus = a['play']['clientbound']
    menus['minecraft:mount_screen_open'] = menus.pop('minecraft:horse_screen_open')
    require(a == b, 'unexpected protocol ID changes')
    x, y = compare('registries')
    for key in ('block', 'block_entity_type', 'particle_type', 'attribute', 'menu', 'command_argument_type',
                'slot_display', 'recipe_display', 'recipe_book_category', 'potion'):
        name = 'minecraft:' + key
        require(x[name]['entries'] == y[name]['entries'], f'unexpected static ID change in {key}')
    binary = bytearray(b'ASTR773\x01')
    details = {}
    for name in TABLES:
        key = 'minecraft:' + name
        left, right = (earlier[key], existing[key]) if key in earlier else (static_ids(x[key]), static_ids(y[key]))
        raw, details[name] = table(left, right)
        binary.extend(raw)
    for raw in payloads:
        binary.extend(struct.pack('>I', len(raw)))
        binary.extend(raw)
    return bytes(binary), {'registries': details, 'tag_counts': tag_counts, 'block_states': len(block_states),
                           'dynamic_registries': len(earlier), 'dynamic_entries': sum(map(len, earlier.values()))}


def generate(args):
    java, version = check_java(args.java)
    references = args.references.resolve(strict=True)
    out = args.out.resolve()
    require(not out.is_relative_to(references), 'output inside reference folder')
    out.mkdir(parents=True)
    with tempfile.TemporaryDirectory(dir=out) as scratch:
        sources = {}
        for release in VERSIONS:
            sources[release] = export(java, release, Path(scratch) / release, references)
            print('PASS', release, 'official reports', flush=True)
        data, report = assemble([Path(scratch) / v for v in VERSIONS])
        digest = hashlib.sha256(data).hexdigest()
        require(digest == DIGEST, f'wrong 773 table digest {digest}')
        for release, protocol in [('1.21.10', 773), ('1.21.11', 774)]:
            packets = Path(scratch) / release / 'dump/reports/packets.json'
            require(sha256_file(packets) == PACKET_DIGESTS[protocol], 'wrong packet table digest')
            (out / f'packets-{protocol}.json').write_bytes(packets.read_bytes())
        for release in VERSIONS:
            (out / (release + '.log')).write_bytes((Path(scratch) / release / 'export.log').read_bytes())
    (out / FILENAME).write_bytes(data)
    report.update(sha256=digest, inputs=sources, java=version, generator=sha256_file(SOURCE))
    write_json(out / 'manifest.json', report)
    print('PASS', FILENAME, len(data), digest)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java', type=Path, required=True, help='JDK 21 java executable')
    parser.add_argument('--references', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    generate(parser.parse_args())
