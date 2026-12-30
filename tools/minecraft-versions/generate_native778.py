#!/usr/bin/env python3
"""Build optional 26.x wire mappings from verified local game reports."""
import argparse
import base64
from dataclasses import dataclass
import gzip
import hashlib
import json
from pathlib import Path
import struct
import subprocess
import tempfile

from generate_native773 import KEYS, ROOT, export, pairing, static_ids
from generate_modern777 import CLIENTS, stock_fixtures
from release_chunks import bounded, require
from run_play393_dual import sha256_file, write_json
from verify_legacy_preview import BUILD_STOCK, stock_classpath
from viaproxy import Payload, check_java, loopback_java_hosts

SOURCE = ROOT / 'native/tests/protocol778_reports.java'
FILENAME = 'protocol-778.bin'
DIGEST = '19ddc1c98a18ca1adcd5a9befce85a725aa66024505a33498ed28024b27c8233'
PACKETS = '299c0c398becf1978978e3a4d8a364a0a6fd01809d44e08cc67788b5214cd321'
INPUTS = {
    'registry-778-full-nbt.bin': 'af9f0394d592c68631cc20e35b3e78d1e17f40722e19762b9c13d1f2693062f2',
    'registry-778-matching-core.bin': '4614eaa46e5d89d4f1b0e8542f94f12ca65ac7cf4d362d0d383725c19652c7b6',
    'terrain-778.tsv': '613ff53e6e6e9478e30e3b9c3c26b7e67840acb1cd85179891b06fb9ae7b694f',
}


@dataclass(frozen=True)
class Profile:
    protocol: int
    version: str
    states: int
    registries: int
    entries: int
    packets: str
    digest: str
    inputs: dict

    @property
    def filename(self):
        return f'protocol-{self.protocol}.bin'


PROFILES = {
    775: Profile(775, '26.1.2', 29873, 28, 382,
                 'e0d71bfe49f970f55a59c7d740747ac034920082a228e8f73347c6b5cf243d16',
                 '9816b547f92bb55be7e87b7a72b77a022b4456659f19688e7dbc6885a84efd85', {
                     'registry-775-full-nbt.bin': 'e970521eaeaf0a64b15aff0d0eef8b59335fa6b04bed8e187801f0b136002937',
                     'registry-775-matching-core.bin': '812fba8cc24255b735b68a78344d2f44cd2eac11e5abcd32e6e4865af7bc499c',
                     'terrain-775.tsv': '42f4ecf7fd47afa1a01602ae2ae82fc33dcf32c2b7e9285986daf9ac6bde2fc6',
                 }),
    776: Profile(776, '26.2', 32366, 29, 397,
                 '02ab88951f242b28cc91e77c9f05815982b155ce8ab8b93af54aab48f4d4cb57',
                 '47255d31d681d3ab4ab56cac740efe89d73367623f6ee44208f15a63b03fd8d2', {
                     'registry-776-full-nbt.bin': 'ab40489b600082e3ab26634b201ec869232a7ea2790dd6b91a65ff5ce7e8026a',
                     'registry-776-matching-core.bin': '785952a2b94fcc5da02d7486190ced6dbd5785c4360422d545eb2a8a20a7ad5d',
                     'terrain-776.tsv': '0a4391f89ad66c763377a8458f3be123050c43f5cec28ba1d8cf2286684df9c7',
                 }),
    777: Profile(777, '26.3', 35723, 32, 432,
                 '2f0486311f18b7d3ec232028f3bff82c657d2f0240d2d65a3df40408db926886',
                 '41ec7c0dbb66d3c6911c84cdad47e9e9f7a97a871e0a5bc529bbcab9d4f174ee', {
                     'registry-777-full-nbt.bin': '95e04a7ed6cc3002f1f057e3ef53a52bff366694aaf7693b6c0b85e8c93369b0',
                     'registry-777-matching-core.bin': '27497a4c2dff22ca25ea5f866c7655d9c359e66d9c4c3e3172e5879dbc951dae',
                     'terrain-777.tsv': '73aa927a99dfff96924c9d919a7c2f3d00e26ae0219b879c02eaeabf86285c3a',
                 }),
    778: Profile(778, '26.4', 37840, 34, 601, PACKETS, DIGEST, INPUTS),
}


def export_modern(java, refs, folder, profile=PROFILES[778]):
    jar = refs / profile.version / 'server.jar'
    with jar.open('rb') as source:
        sha1 = hashlib.file_digest(source, 'sha1').hexdigest()
    require((jar.stat().st_size, sha1) == BUILD_STOCK[profile.version], 'unknown modern server bundle')
    folder.mkdir()
    classpath = stock_classpath(jar, profile.version, profile.protocol, folder)
    cmd = [str(java), '-XX:ActiveProcessorCount=1', '-XX:+UseSerialGC', '-Xmx240m',
           '-Djava.awt.headless=true', loopback_java_hosts(folder), '--class-path', classpath, str(SOURCE),
           str(profile.protocol)]
    result = subprocess.run(cmd, cwd=folder, capture_output=True, timeout=240)
    expected = {'registries.json', 'blocks.json', 'packets.json'}
    for line in result.stdout.splitlines():
        if line.startswith(b'REPORT '):
            _, filename, encoded = line.split(b' ')
            name = filename.decode('ascii')
            require(name in expected, 'unknown or duplicate report')
            expected.remove(name)
            raw = gzip.decompress(base64.b64decode(encoded, validate=True))
            (folder / name).write_bytes(raw)
    require(not expected and result.returncode == 0, f'{profile.version} report generation failed: ' +
            (result.stderr + result.stdout)[-650:].decode('utf-8', errors='replace'))
    require(sha256_file(folder / 'packets.json') == profile.packets, 'unexpected modern packet IDs')
    return sha1


def modern_registry(known, profile=PROFILES[778]):
    stream, dynamic, tags = Payload(known), {}, 0
    while stream.offset < len(stream.data):
        packet = Payload(stream.read(bounded(stream, 1 << 20, 'registry frame length')))
        kind = packet.varint()
        if kind == (14 if profile.protocol >= 777 else 13):
            require(stream.offset == len(stream.data), 'tags out of order')
            tags += 1
            continue
        require(kind == 7, 'unknown modern configuration frame')
        key, entries = packet.string(), []
        for _ in range(bounded(packet, 4096, 'registry size')):
            entries.append(packet.string())
            require(packet.read(1) == b'\0', 'unexpected known-pack NBT')
        require(key not in dynamic and len(set(entries)) == len(entries), 'duplicate registry entry')
        packet.finish()
        dynamic[key] = entries
    require(tags == 1 and len(dynamic) == profile.registries and sum(map(len, dynamic.values())) == profile.entries,
            'incorrect dynamic registry totals')
    return dynamic


def state_names(blocks, size, playlist=True):
    # 26.4 adds playlist_mode to the jukebox. The wire view uses only
    # false, the documented stock default. The underlying state stays 774.
    names = [None] * size
    for block, definition in blocks.items():
        for state in definition['states']:
            props = dict(state.get('properties', {}))
            if playlist and block == 'minecraft:jukebox':
                if size == 29671:
                    require('playlist_mode' not in props, 'unexpected legacy jukebox')
                    props['playlist_mode'] = 'false'
                elif state.get('default'):
                    require(props['playlist_mode'] == 'false', 'unexpected modern jukebox default')
            index = state['id']
            require(0 <= index < size and names[index] is None, 'ambiguous block state ID')
            names[index] = (block, tuple(sorted(props.items())))
    require(None not in names, 'incomplete block state table')
    return names


def assemble(old, modern, registry, profile=PROFILES[778]):
    protocol = profile.protocol
    for name, digest in profile.inputs.items():
        require(sha256_file(registry / name) == digest, 'unknown modern fixture ' + name)
    full = (registry / f'registry-{protocol}-full-nbt.bin').read_bytes()
    known = (registry / f'registry-{protocol}-matching-core.bin').read_bytes()
    modern_dynamic = modern_registry(known, profile)
    source = ROOT / 'tools/codegen/gen-tags/data/registries_774.json'
    old_dynamic = {t['key']: t['entries'] for t in json.loads(source.read_text('utf8'))['core_registries']}
    for key in ('dimension_type', 'enchantment', 'trim_pattern', 'trim_material', 'chat_type'):
        name = 'minecraft:' + key
        require(old_dynamic[name] == modern_dynamic[name], f'changed dynamic wire IDs for {key}')
    data = bytearray(f'ASTR{protocol}\x01', 'ascii')

    def docs(name):
        return [json.loads((folder / (name + '.json')).read_text('utf8')) for folder in (old, modern)]

    a, b = docs('registries')
    packets = docs('packets')
    details = {}
    for table in KEYS:
        key = 'minecraft:' + table
        if table == 'block_state':
            x, y = docs('blocks')
            left, right = state_names(x, 29671, protocol == 778), state_names(y, profile.states, protocol == 778)
        elif table in ('clientbound', 'serverbound'):
            left, right = [static_ids({'entries': p['play'][table]}) for p in packets]
        elif key in old_dynamic:
            left, right = old_dynamic[key], modern_dynamic[key]
        else:
            left, right = static_ids(a[key]), static_ids(b[key])
            if table == 'command_argument_type' and protocol == 778:
                left = [s.replace('brigadier:', 'minecraft:') for s in left]
        raw, info = pairing(left, right)
        if table in ('block_state', 'block', 'item', 'entity_type', 'worldgen/biome', 'clientbound'):
            require(not info['unsupported'], f'incomplete mapping for {table}')
        data.extend(raw)
        details[table] = info

    terrain = (registry / f'terrain-{protocol}.tsv').read_text('utf8').splitlines()
    require(terrain[:2] == [f'ASTRIUM-{protocol}-TERRAIN-1', f'blocks\t{profile.states}'], 'wrong terrain header')
    flags = bytes(int(line.rsplit('\t', 1)[1]) for line in terrain[2:2 + profile.states])
    require(len(flags) == profile.states and all(0 <= f < 8 and f & 3 != 3 for f in flags), 'bad air/fluid flags')
    data.extend(flags)
    for frames in (full, known):
        data.extend(struct.pack('>I', len(frames)))
        data.extend(frames)
    return bytes(data), details


def generate(args):
    profile = PROFILES[args.protocol]
    out = args.out.resolve()
    refs = args.references.resolve(strict=True)
    inputs = args.registry.resolve(strict=True) if args.registry else None
    require(not out.is_relative_to(refs) and (not inputs or not out.is_relative_to(inputs)), 'output inside inputs')
    out.mkdir(parents=True)
    java, v21 = check_java(args.java)
    java25, v25 = check_java(args.java25)
    with tempfile.TemporaryDirectory(dir=out) as temp:
        scratch = Path(temp)
        backend = export(java, '1.21.11', scratch / '774', refs)
        modern = export_modern(java25, refs, scratch / 'client', profile)
        verification = {}
        if not inputs:
            inputs = scratch / 'registry'
            inputs.mkdir()
            verified = stock_fixtures(java25, refs, inputs, profile.protocol)
            verification = {'client_jar_sha1': CLIENTS[profile.protocol][1][1], 'verified_by_client': verified}
        data, tables = assemble(scratch / '774/dump/reports', scratch / 'client', inputs, profile)
        digest = hashlib.sha256(data).hexdigest()
        require(digest == profile.digest, f'wrong {profile.protocol} mapping digest {digest}')
        for name, directory in [('774', '774/dump/reports'), (str(profile.protocol), 'client')]:
            (out / f'packets-{name}.json').write_bytes((scratch / directory / 'packets.json').read_bytes())
    (out / profile.filename).write_bytes(data)
    write_json(out / 'manifest.json', {'sha256': digest, 'registries': tables, 'inputs': profile.inputs,
               'backend_jar_sha1': backend['server_sha1'], 'client_release_server_sha1': modern,
               'generator': sha256_file(SOURCE), 'java21': v21, 'java25': v25, **verification})
    print('PASS', profile.filename, len(data), digest)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--protocol', type=int, choices=tuple(PROFILES), default=778)
    parser.add_argument('--java', type=Path, required=True)
    parser.add_argument('--java25', type=Path, required=True)
    parser.add_argument('--references', type=Path, required=True)
    parser.add_argument('--registry', type=Path,
                        help='verified registry + terrain fixtures (otherwise rebuilt with local stock client/server)')
    parser.add_argument('--out', type=Path, required=True)
    generate(parser.parse_args())
