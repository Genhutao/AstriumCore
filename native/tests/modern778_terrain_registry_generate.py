"""Generate and verify the offline Mojang 26.4 terrain table for protocol 778."""

import argparse
from collections import Counter
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

# This build is scoped to OUTPUT, including when invoked without Python's -B flag.
sys.dont_write_bytecode = True
from modern778_registry_generate import (  # noqa: E402
    CLIENT_SHA1,
    INNER_SHA256,
    REFERENCE_SHA256,
    SERVER_SHA1,
    SOURCES,
    VERSIONS,
    classpath,
    extract_classpath,
    file_digest,
    run,
    verify_digest,
)

OUTPUT = VERSIONS / 'terrain-registry-778'
NAME = r'[a-z0-9_.-]+:[a-z0-9_./-]+'
PROPERTY = r'[a-z0-9_]+=[a-z0-9_-]+'
STATE = re.compile(rf'({NAME})(?:\[({PROPERTY}(?:,{PROPERTY})*)\])?')
MAX_TABLE_BYTES = 8 * 1024 * 1024
TABLE_SHA256 = '613ff53e6e6e9478e30e3b9c3c26b7e67840acb1cd85179891b06fb9ae7b694f'
PROOF_LABELS = ('Canonical proof:', 'Compact disk example:', 'Stock biome configuration packet order',
                'Palette proof:', 'Section count proof:', 'Disk palette proof:')


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def validate_table(data, manifest):
    require(0 < len(data) <= MAX_TABLE_BYTES and data.endswith(b'\n') and b'\r' not in data,
            'Table must be bounded ASCII with LF line endings, including a final LF')
    rows = data.decode('ascii')[:-1].split('\n')
    require(rows[0] == 'ASTRIUM-778-TERRAIN-1', 'Wrong terrain table magic')
    block_count = int(rows[1].removeprefix('blocks\t'))
    require(rows[1] == f'blocks\t{block_count}' and 0 < block_count <= 65536, 'Wrong block count')
    ids = {}
    flags = Counter()
    blocks = set()
    defaults = set()
    for state_id in range(block_count):
        text, bits = rows[state_id + 2].split('\t')
        match = STATE.fullmatch(text)
        require(match is not None and text not in ids, f'Malformed or duplicate state {text}')
        require(bits in '01234567' and len(bits) == 1, f'Bad flags for state {text}')
        bit_mask = int(bits)
        require(bit_mask & 3 != 3, f'Air with fluid: {text}')
        block, properties = match.groups()
        keys = [prop.split('=', 1)[0] for prop in properties.split(',')] if properties else []
        require(keys == sorted(set(keys)), f'Unsorted or duplicate property in {text}')
        blocks.add(block)
        if bit_mask & 4:
            require(block not in defaults, f'Duplicate default state for {block}')
            defaults.add(block)
        ids[text] = (state_id, bit_mask)
        flags[bit_mask] += 1
    require(defaults == blocks, 'Each block must have exactly one default-state alias')
    require({text for text, (_, mask) in ids.items() if mask & 1} == {
        'minecraft:air', 'minecraft:cave_air', 'minecraft:void_air',
    }, 'Unexpected stock air states')
    require(ids['minecraft:water[level=0]'][1] == 6 and ids['minecraft:lava[level=0]'][1] == 6,
            'The default water and lava states must set the fluid and default flags')

    biome_header = block_count + 2
    biome_count = int(rows[biome_header].removeprefix('biomes\t'))
    biomes = rows[biome_header + 1:]
    require(rows[biome_header] == f'biomes\t{biome_count}' and 0 < biome_count <= 4096
            and biome_count == len(biomes) == len(set(biomes))
            and all(re.fullmatch(NAME, biome) for biome in biomes), 'Malformed biome table')
    expected_biomes, = (registry['entries'] for registry in manifest['registries']
                       if registry['identifier'] == 'minecraft:worldgen/biome')
    require(biomes == [entry['identifier'] for entry in expected_biomes], 'Biome ID mismatch vs. pinned manifest')
    for state, expected_id in manifest['ids']['blockStates'].items():
        require(ids[state][0] == expected_id, f'State ID mismatch vs. pinned manifest: {state}')
    for biome, expected_id in manifest['ids']['biomes'].items():
        require(biomes[expected_id] == biome, f'Biome ID mismatch vs. pinned manifest: {biome}')
    key_states = (*manifest['ids']['blockStates'], 'minecraft:water[level=0]', 'minecraft:lava[level=0]',
                  'minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=true]')
    keys = [f'{text}={ids[text][0]} (flags {ids[text][1]})' for text in key_states]
    keys.extend(f'{biomes[i]}={i}' for i in (0, biomes.index('minecraft:plains'), len(biomes) - 1))
    summary = (f'{block_count} block states, {len(defaults)} default aliases, {biome_count} biomes; '
               f'flags 0 through 7: {[flags[i] for i in range(8)]}')
    return summary, keys


def generate(java, javac, server, manifest):
    with tempfile.TemporaryDirectory(prefix='work-', dir=OUTPUT) as scratch:
        work = Path(scratch)
        inner, libraries = extract_classpath(server, work)
        classes = work / 'classes'
        cp = classpath(classes, inner, *libraries)
        run(javac, '-cp', cp, '-d', classes, SOURCES / 'modern778_terrain_registry_mojang.java', work=work)
        table = work / 'terrain-778.tsv'
        probe = subprocess.run([str(java), '-cp', cp, 'Modern778TerrainRegistryMojang', str(table)],
                               cwd=work, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                               check=False, text=True, encoding='utf-8', errors='replace')
        print(probe.stdout, end='', flush=True)
        probe.check_returncode()
        require(table.stat().st_size <= MAX_TABLE_BYTES, 'Generated terrain table exceeds byte limit')
        data = table.read_bytes()
        summary, keys = validate_table(data, manifest)
        digest = file_digest(table, 'sha256')
        verify_digest(digest, TABLE_SHA256, table.name)
    proof = [line for line in probe.stdout.splitlines() if line.startswith(PROOF_LABELS)]
    require(len(proof) == len(PROOF_LABELS), 'Mojang palette and registry proof is incomplete')
    return data, digest, summary, keys, proof


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--server-jar', type=Path, default=VERSIONS / 'references/26.4/server.jar')
    parser.add_argument('--client-jar', type=Path, default=VERSIONS / 'references/26.4/client.jar')
    parser.add_argument('--jdk', type=Path, default=VERSIONS / 'runtime-25', help='JDK 25 directory')
    parser.add_argument('--manifest', type=Path, default=VERSIONS / 'registry-778/manifest.json',
                        help='Pinned independent configuration registry manifest')
    parser.add_argument('--runs', type=int, choices=(1, 2), default=2,
                        help='Number of independent fresh extraction/compile/JVM runs (default: 2)')
    args = parser.parse_args()
    server, client, manifest_path = (path.resolve() for path in (args.server_jar, args.client_jar, args.manifest))
    suffix = '.exe' if os.name == 'nt' else ''
    java, javac = (args.jdk.resolve() / 'bin' / (tool + suffix) for tool in ('java', 'javac'))
    verify_digest(file_digest(client, 'sha1'), CLIENT_SHA1, client)
    manifest_pin = REFERENCE_SHA256['manifest.json']
    verify_digest(file_digest(manifest_path, 'sha256'), manifest_pin, manifest_path)
    manifest = json.loads(manifest_path.read_text(encoding='utf-8'))
    require(manifest['version'] == '26.4' and manifest['protocol'] == 778, 'Wrong manifest version')
    jdk_version = subprocess.check_output([str(java), '-version'], stderr=subprocess.STDOUT, text=True).splitlines()[0]
    proof = [jdk_version, f'Server SHA-1: {SERVER_SHA1}', f'Server SHA-256: {file_digest(server, "sha256")}',
             f'Server inner SHA-256: {INNER_SHA256}', f'Client SHA-1: {CLIENT_SHA1}',
             f'Client SHA-256: {file_digest(client, "sha256")}', f'Configuration manifest SHA-256: {manifest_pin}']
    OUTPUT.mkdir(parents=True, exist_ok=True)
    first_data = None
    for index in range(1, args.runs + 1):
        data, digest, summary, keys, checks = generate(java, javac, server, manifest)
        require(first_data is None or data == first_data, 'Independent outputs are not byte-identical')
        if first_data is None:
            first_data = data
        result = f'Run {index}: {digest}  terrain-778.tsv ({len(data)} bytes); {summary}'
        print(result, flush=True)
        proof.extend((result, *checks))
    if args.runs == 2:
        proof.append('Independent extraction, compilation and JVM runs yielded byte-identical output.')
    proof.extend(('Key IDs in the verified table:', *keys))
    (OUTPUT / 'terrain-778.tsv').write_bytes(first_data)
    (OUTPUT / 'terrain-778.proof.txt').write_text('\n'.join(proof) + '\n', encoding='utf-8', newline='\n')


if __name__ == '__main__':
    main()
