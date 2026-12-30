#!/usr/bin/env python3
"""Generate optional 1.21.6–1.21.10 direct PLAY tables from pinned local stock JARs."""
import argparse
import hashlib
import json
from pathlib import Path
import re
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
    770: 'a46ac447c660cbe21d1b81ed8d846fe8093e8a0f4560b7853d2e87015122cf6c',
    771: '01223d1b4f304458e9f8570e0701e8de630a20fd8b64a81b246cedffaf9e2427',
    772: '01223d1b4f304458e9f8570e0701e8de630a20fd8b64a81b246cedffaf9e2427',
    773: '27c63f68e35f7a2662fd633b7f50ae7d321824f64d07f4fb2b2b7e1d3c63cbf8',
    774: '53db6f160d5546bf7dd7a2a121ed21cbf56164665d01353789c670b9e974baf3',
}
PATCHES = {770: ('1.21.5',), 771: ('1.21.6',), 772: ('1.21.7', '1.21.8'), 773: OLD}
PER_VERSION = {release: p for p, group in PATCHES.items() for release in group} | {'1.21.11': 774}
DIGESTS = {
    770: '768a2f7888481a792a2214566d3f449593817791d3705124be0681de87219211',
    771: 'c64670b472960ca13ad7ca57434570c00aef3797801a7772d5589789456cabb6',
    772: 'bd910058a0ecea4814e7c183e9c58656a9c27e43f880572e0d49fb37855db6c4',
    773: DIGEST,
}
KEYS = (*TABLES, 'block', 'block_state', 'block_entity_type', 'menu', 'attribute', 'particle_type',
        'slot_display', 'command_argument_type', 'worldgen/biome', 'clientbound', 'serverbound')
UNAVAILABLE = 0xffff
# Official 1.21.9/10 -> 1.21.5/6/7/8 obfuscated class names. Only identifiers
# in our two verifier source files are changed, never the official classes.
CLASS_770 = {
    'aei': 'adr', 'elw': 'edy',
    'up': 'ua', 'uv': 'ug', 'vd': 'uo', 'vp': 'va', 'wn': 'vy', 'xa': 'wk', 'xd': 'wm', 'xg': 'wp', 'xo': 'wx',
    'aao': 'zo', 'abj': 'aah', 'abx': 'abn', 'aca': 'abp', 'acf': 'abu', 'acr': 'acf', 'ahq': 'agz',
    'ahr': 'aha', 'akb': 'ajj', 'akl': 'ajt',
    'ame': 'alm', 'ami': 'alq', 'aml': 'alt', 'ams': 'ama', 'anh': 'amp', 'azw': 'auu', 'bad': 'avc', 'bas': 'avr',
    'bdk': 'ayd', 'bdl': 'aye', 'dso': 'dlh', 'jr': 'jn', 'jx': 'jt', 'jy': 'ju', 'kb': 'jx',
}
CLASS_772 = {
    'aei': 'aec', 'elw': 'egj',
    'up': 'ui', 'uv': 'uo', 'vd': 'uw', 'vp': 'vi', 'wn': 'wg', 'xa': 'ws', 'xd': 'wu', 'xg': 'wx', 'xo': 'xf',
    'aao': 'zw', 'abj': 'aar', 'abx': 'aby', 'acr': 'acq', 'ahq': 'ahl', 'ahr': 'ahm', 'akb': 'ajw', 'akl': 'akg',
    'ame': 'alz', 'ami': 'amd', 'aml': 'amg', 'ams': 'amn', 'anh': 'anc', 'azw': 'awv', 'bad': 'axc', 'bas': 'axr',
    'bdk': 'baf', 'bdl': 'bag', 'dso': 'dns', 'jr': 'js', 'jx': 'jy', 'jy': 'jz', 'kb': 'kc',
}


def stock_source(path, protocol, work):
    if protocol not in (770, 771, 772):
        return path
    require(path.name in ('registry_773_mojang.java', 'protocol773_mojang.java'), 'unexpected old stock source')
    classes = CLASS_770 if protocol == 770 else CLASS_772
    names = re.compile(r'\b(?:' + '|'.join(classes) + r')\b')
    destination = work / path.name
    rendered = names.sub(lambda m: classes[m[0]], path.read_text('utf8'))
    if path.name == 'protocol773_mojang.java':
        # Before 1.21.9 LevelChunkSection takes the biome registry
        # directly, instead of the newer PalettedContainerFactory.
        require(rendered.count('eme.a(registries)') == 1, 'unexpected section factory call')
        biome = 'mi.aG' if protocol == 770 else 'mn.aK'
        rendered = rendered.replace('eme.a(registries)', f'registries.f({biome})')
    destination.write_text(rendered, encoding='utf8')
    return destination


def export(java, version, directory, references):
    bundle = references / version / 'server.jar'
    with bundle.open('rb') as src:
        require((bundle.stat().st_size, hashlib.file_digest(src, 'sha1').hexdigest()) == BUILD_STOCK[version],
                f'wrong pinned {version} server JAR')
    directory.mkdir()
    prefix = [str(java), '-XX:ActiveProcessorCount=1', '-XX:+UseSerialGC', '-Xmx240m', '-Djava.awt.headless=true',
              loopback_java_hosts(directory)]
    with tempfile.TemporaryDirectory(dir=directory) as work, (directory / 'export.log').open('xb') as log:
        protocol = PER_VERSION[version]
        cmd = prefix + ['--class-path', stock_classpath(bundle, version, protocol, Path(work))]
        subprocess.run(cmd + ['net.minecraft.data.Main', '--reports', '--output', 'dump'], cwd=directory,
                       stdout=log, stderr=subprocess.STDOUT, timeout=240, check=True)
        if protocol in PATCHES:
            registry = directory / 'registry'
            registry.mkdir()
            helper = stock_source(SOURCE, protocol, Path(work))
            subprocess.run(cmd + [str(helper), str(registry), version], cwd=directory,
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


def states(blocks, count=29671):
    result = {}
    for name, block in blocks.items():
        for state in block['states']:
            key = name, tuple(sorted(state.get('properties', {}).items()))
            require(key not in result, 'duplicate block state')
            result[key] = state['id']
    require(sorted(result.values()) == list(range(count)), 'incomplete block state coverage')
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


def pairing(left, right):
    dest = {key: i for i, key in enumerate(right)}
    require(len(dest) == len(right) < UNAVAILABLE and len(set(left)) == len(left) < UNAVAILABLE,
            'ambiguous or oversized registry')
    mapped = [dest.get(key, UNAVAILABLE) for key in left]
    missing = [key for i, key in enumerate(left) if mapped[i] == UNAVAILABLE]
    return struct.pack('>HH' + 'H' * len(mapped), len(left), len(right), *mapped), {
        'backend': len(left), 'client': len(right), 'unsupported': missing,
        'shifted': sum(i != value and value != UNAVAILABLE for i, value in enumerate(mapped))}


def assemble_earlier(directories, protocol):
    """Complete backend-to-wire tables. Missing IDs stay unrepresentable."""
    require(protocol in (770, 771, 772) and len(directories) == len(PATCHES[protocol]) + 1, 'wrong source group')
    old, new = directories[0] / 'dump/reports', directories[-1] / 'dump/reports'
    payloads = []
    for name in ('full', 'known', 'tags'):
        blobs = [(d / 'registry' / (name + '.bin')).read_bytes() for d in directories[:-1]]
        if name == 'tags':
            normalized = list(map(canonical_tags, blobs))
            blobs = [value[0] for value in normalized]
            tag_counts = normalized[0][1]
        require(all(b == blobs[0] for b in blobs), f'patch release {name} registry mismatch')
        payloads.append(blobs[0])
    for report in ('packets.json', 'blocks.json', 'registries.json'):
        require(all(sha256_file(d / 'dump/reports' / report) == sha256_file(old / report)
                    for d in directories[1:-1]), f'patch release {report} mismatch')
    earlier = dynamic_ids(payloads[1])
    source = ROOT / 'tools/codegen/gen-tags/data/registries_774.json'
    backend = {t['key']: t['entries'] for t in json.loads(source.read_text('utf8'))['core_registries']}
    entries = sum(map(len, earlier.values()))
    expected = {770: (20, 357), 771: (21, 361), 772: (21, 363)}
    require((len(earlier), entries) == expected[protocol], 'wrong registry count')
    for name, names in earlier.items():
        if name in ('minecraft:damage_type', 'minecraft:enchantment'):
            continue  # dedicated numeric ID tables below
        if protocol <= 771 and name in ('minecraft:painting_variant', 'minecraft:jukebox_song'):
            missing = {'minecraft:dennis'} if name.endswith('variant') else {'minecraft:lava_chicken'}
            if protocol == 770 and name.endswith('song'):
                missing.add('minecraft:tears')
            require(names == [key for key in backend[name] if key not in missing], 'unexpected variant changes')
        else:
            require(names == backend[name], f'changed registry {name}')

    def docs(filename):
        return [json.loads((d / filename).read_text('utf8')) for d in (new, old)]

    a, b = docs('registries.json')
    packets = docs('packets.json')
    for key in ('recipe_book_category', 'recipe_display', 'potion'):
        require(a['minecraft:' + key]['entries'] == b['minecraft:' + key]['entries'],
                f'unexpected {key} changes')
    result = bytearray(f'ASTR{protocol}\x01', 'ascii')
    state_count = 27914 if protocol == 770 else 27946
    details = {}
    for table_name in KEYS:
        key = 'minecraft:' + table_name
        if table_name == 'block_state':
            baseline, client = docs('blocks.json')
            left, right = [sorted(values, key=values.get) for values in
                           (states(baseline), states(client, state_count))]
            # The iron chain was renamed when the copper chain was added.
            # Retain its exact axis and waterlogged properties, never a copper chain.
            right = [('minecraft:iron_chain' if k == 'minecraft:chain' else k, props) for k, props in right]
        elif table_name in ('clientbound', 'serverbound'):
            left, right = [static_ids({'entries': p['play'][table_name]}) for p in packets]
            if table_name == 'clientbound':
                right[right.index('minecraft:horse_screen_open')] = 'minecraft:mount_screen_open'
        elif key in earlier:
            left, right = backend[key], earlier[key]
        else:
            left, right = static_ids(a[key]), static_ids(b[key])
            if table_name in ('item', 'block'):
                right[right.index('minecraft:chain')] = 'minecraft:iron_chain'
        missing = {'minecraft:debug_sample_subscription'} if table_name == 'serverbound' else set()
        if protocol == 770 and table_name == 'sound_event':
            # Earlier sounds with no matching 774 key stay unrepresentable.
            missing = {'minecraft:block.sand.wind', 'minecraft:entity.leash_knot.break',
                       'minecraft:entity.leash_knot.place', 'minecraft:entity.puffer_fish.ambient'}
        require(set(right) - set(left) == missing, f'unrepresentable {table_name} in an older client')
        raw, info = pairing(left, right)
        if table_name == 'block_state':
            info['unsupported_states'] = len(info['unsupported'])
            info['unsupported'] = sorted({key for key, _ in info['unsupported']})
        details[table_name] = info
        result.extend(raw)
    for payload in payloads:
        result.extend(struct.pack('>I', len(payload)))
        result.extend(payload)
    return bytes(result), {'registries': details, 'tag_counts': tag_counts, 'block_states': state_count,
                           'dynamic_registries': len(earlier), 'dynamic_entries': entries}


def generate(args):
    target = args.protocol
    versions = PATCHES[target] + ('1.21.11',)
    java, version = check_java(args.java)
    references = args.references.resolve(strict=True)
    out = args.out.resolve()
    require(not out.is_relative_to(references), 'output inside reference folder')
    out.mkdir(parents=True)
    with tempfile.TemporaryDirectory(dir=out) as scratch:
        sources = {}
        for release in versions:
            sources[release] = export(java, release, Path(scratch) / release, references)
            print('PASS', release, 'official reports', flush=True)
        dirs = [Path(scratch) / v for v in versions]
        data, report = assemble(dirs) if target == 773 else assemble_earlier(dirs, target)
        digest = hashlib.sha256(data).hexdigest()
        require(digest == DIGESTS[target], f'wrong {target} table digest {digest}')
        for release, protocol in [(PATCHES[target][-1], target), ('1.21.11', 774)]:
            packets = Path(scratch) / release / 'dump/reports/packets.json'
            require(sha256_file(packets) == PACKET_DIGESTS[protocol], 'wrong packet table digest')
            (out / f'packets-{protocol}.json').write_bytes(packets.read_bytes())
        for release in versions:
            (out / (release + '.log')).write_bytes((Path(scratch) / release / 'export.log').read_bytes())
    filename = f'protocol-{target}.bin'
    (out / filename).write_bytes(data)
    report.update(sha256=digest, inputs=sources, java=version, generator=sha256_file(SOURCE))
    write_json(out / 'manifest.json', report)
    print('PASS', filename, len(data), digest)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--protocol', type=int, choices=tuple(PATCHES), default=773)
    parser.add_argument('--java', type=Path, required=True, help='JDK 21 java executable')
    parser.add_argument('--references', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    generate(parser.parse_args())
