#!/usr/bin/env python3
"""Generate a checked 26.3 registry and a one-way map from the pinned 26.4 state IDs."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile

from release_chunks import require
from run_play393_dual import sha256_file, write_json
from verify_legacy_preview import BUILD_STOCK, stock_classpath
from viaproxy import loopback_java_hosts

SOURCES = Path(__file__).resolve().parents[2] / 'native/tests'
CLIENT = (41483720, 'e877b6a07acd633fb3bb475002175cec036e7b87')
CLIENT_778 = (42626456, '4c2bf9e253762186ec9d85a4583ace96caa2a82e')
CLIENTS = {
    775: ('26.1.2', (38113927, '4e618f09a0c649dde3fdf829df443ce0b8831e65'), 28, 382),
    776: ('26.2', (39193383, '2dc72797acbc1b63fc16a11c4ac393605f453754'), 29, 397),
    777: ('26.3', CLIENT, 32, 432),
    778: ('26.4', CLIENT_778, 34, 601),
}
TERRAIN = '613ff53e6e6e9478e30e3b9c3c26b7e67840acb1cd85179891b06fb9ae7b694f'
ARTIFACTS = {
    'registry-777-full-nbt.bin': '95e04a7ed6cc3002f1f057e3ef53a52bff366694aaf7693b6c0b85e8c93369b0',
    'registry-777-matching-core.bin': '27497a4c2dff22ca25ea5f866c7655d9c359e66d9c4c3e3172e5879dbc951dae',
    'projection-778-777.bin': '988dd903c540d50443c3d44e754bbf095e9f93ad3ab14edc4f5daeecb1818374',
    'terrain-777.tsv': '73aa927a99dfff96924c9d919a7c2f3d00e26ae0219b879c02eaeabf86285c3a',
}
EXPORTS = {'full-nbt.hex', 'matching-core.hex', 'full-nbt-sorted.hex', 'matching-core-sorted.hex',
           'manifest.json', 'tags.json', 'terrain-777.tsv'}
SCRIPTS = {'Modern778RegistryMojang': 'modern778_registry_mojang',
           'Modern778RegistryClient': 'modern778_registry_client',
           'Modern777ProjectionMojang': 'modern777_projection_mojang'}


def stock_paths(references, protocol=777):
    version, client_pin, _, _ = CLIENTS[protocol]
    release = references / version
    server, client = release / 'server.jar', release / 'client.jar'
    for jar, key in ((server, BUILD_STOCK[version]), (client, client_pin)):
        with jar.open('rb') as stream:
            require((jar.stat().st_size, hashlib.file_digest(stream, 'sha1').hexdigest()) == key,
                    f'wrong {version} artifact {jar.name}')
    return server, client


def stock_runner(java, refs, work, protocol=777):
    server, client = stock_paths(refs, protocol)
    cp = stock_classpath(server, CLIENTS[protocol][0], protocol, work)
    client_cp = os.pathsep.join([str(client), *cp.split(os.pathsep)[1:]])
    log = work / 'console.xml'
    log.write_text('<Configuration><Appenders><Console name="Evidence" target="SYSTEM_ERR">'
                   '<PatternLayout pattern="[%level] %msg%n"/></Console></Appenders>'
                   '<Loggers><Root level="warn"><AppenderRef ref="Evidence"/>'
                   '</Root></Loggers></Configuration>', encoding='ascii')
    jvm = [str(java), '-Xmx320m', '-XX:ActiveProcessorCount=1', '-XX:+UseSerialGC', '-Djava.awt.headless=true',
           '-Dfile.encoding=UTF-8', f'-Dlog4j.configurationFile={log.as_uri()}', loopback_java_hosts(work)]

    def launch(source, *args, use_client=False):
        cmd = [*jvm, '-cp', client_cp if use_client else cp, str(work / (source + '.java')), *map(str, args)]
        result = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=300, cwd=work)
        if result.returncode:
            raise ValueError(source + ': ' + result.stdout[-2600:].decode('utf8', 'replace'))
        return result.stdout.splitlines()
    return launch


def table(file, protocol, blocks, biomes):
    lines = file.read_text('ascii').splitlines()
    require(len(lines) == 3 + blocks + biomes and lines[:2] == [f'ASTRIUM-{protocol}-TERRAIN-1', f'blocks\t{blocks}']
            and lines[2+blocks] == f'biomes\t{biomes}', 'wrong stock terrain table shape')
    states = []
    for entry in lines[2:2+blocks]:
        name, flags = entry.split('\t')
        require(name.startswith('minecraft:') and 0 <= int(flags) < 8, 'invalid terrain state')
        states.append((name, int(flags)))
    names = lines[3+blocks:]
    require(len(set(names)) == biomes and len({k for k, _ in states}) == blocks, 'duplicate terrain keys')
    return states, names


def mapping(source, target):
    states, biomes = source
    other, biome_names = target
    # Canonical keys include every block property. Default flags can change only
    # once the source state is known. Air and fluid classifications must agree.
    ids = {(name, flags & 3): i for i, (name, flags) in enumerate(other)}
    blocks = [ids.get((name, flags & 3), 65535) for name, flags in states]
    samples = [biome_names.index(key) if key in biome_names else 65535 for key in biomes]
    data = b'ASTR263\x01' + struct.pack('>HH', len(other), len(biome_names))
    data += b''.join(struct.pack('>H', value) for value in blocks + samples)
    return data, blocks.count(65535), samples.count(65535)


def stock_fixtures(java, refs, work, protocol):
    """Produce the synchronized packets and validate both stock client reconstruction paths."""
    require(protocol in CLIENTS, 'expected a supported 26.x protocol')
    version, _, registries, entries = CLIENTS[protocol]
    expected = {name.replace('777', str(protocol)) for name in EXPORTS}
    launch = stock_runner(java, refs, work, protocol)
    for name, file in SCRIPTS.items():
        shutil.copyfile(SOURCES / (file + '.java'), work / (name + '.java'))
    observed = set()
    for line in launch('Modern777ProjectionMojang', '-', protocol):
        if b'ASTRIUM_FILE ' in line:
            filename, data = line.split(b'ASTRIUM_FILE ', 1)[1].split()
            key = filename.decode('ascii')
            require(key in expected and key not in observed, 'unknown or duplicate export')
            (work / key).write_bytes(base64.b64decode(data, validate=True))
            observed.add(key)
        elif f'PASS stock {version} registry'.encode('ascii') in line:
            print(line.decode('utf8'))
    require(observed == expected, f'missing {version} exports {sorted(expected - observed)}')
    lines = launch('Modern778RegistryClient', work, protocol, use_client=True)
    passed = f'Stock client reconstructed {registries} registries and {entries} entries in both modes'
    require(any(passed.encode('ascii') in line for line in lines), f'{version} stock client rebuild not verified')
    for mode in ('full-nbt', 'matching-core'):
        path = work / f'registry-{protocol}-{mode}.bin'
        with path.open('xb') as out:
            for entry in (work / (mode + '-sorted.hex')).read_text('ascii').splitlines():
                direction, key, raw = entry.split(' ')
                if direction == 'S>C' and (key.startswith('registry_data/') or key == 'update_tags'):
                    out.write(bytes.fromhex(raw))
    return passed


def generate(args):
    java, refs = args.java.resolve(strict=True), args.references.resolve(strict=True)
    root = args.out.resolve()
    source = (args.registry / 'terrain-778.tsv').resolve(strict=True)
    require(not root.is_relative_to(refs) and not root.is_relative_to(source.parent), 'output inside input')
    require(sha256_file(source) == TERRAIN, 'expected pinned 26.4 table')
    root.mkdir(parents=True)
    with tempfile.TemporaryDirectory(dir=root) as scratch:
        work = Path(scratch)
        passed = stock_fixtures(java, refs, work, 777)
        require(sha256_file(work / 'terrain-777.tsv') == ARTIFACTS['terrain-777.tsv'], 'changed 26.3 terrain table')
        result, unknown, unmatched = mapping(table(source, 778, 37840, 68), table(work / 'terrain-777.tsv', 777, 35723, 67))
        (work / 'projection-778-777.bin').write_bytes(result)
        digests = {name: sha256_file(work / name) for name in ARTIFACTS}
        require(digests == ARTIFACTS, f'unexpected 26.3 artifacts {digests}')
        for name in (*ARTIFACTS, 'manifest.json'):
            shutil.copyfile(work / name, root / name)
    report = {'passed': True, 'client': passed, 'server_sha1': BUILD_STOCK['26.3'][1], 'client_sha1': CLIENT[1],
              'source_sha256': TERRAIN, 'sha256': digests, 'unknown_states': unknown, 'unknown_biomes': unmatched}
    write_json(root / 'result.json', report)
    print(json.dumps(report))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--references', type=Path, required=True)
    parser.add_argument('--registry', type=Path, required=True, help='pinned 26.4 terrain registry directory')
    parser.add_argument('--java', type=Path, required=True, help='JDK 25 java executable')
    parser.add_argument('--out', type=Path, required=True, help='fresh directory for the 26.3 files')
    generate(parser.parse_args())
