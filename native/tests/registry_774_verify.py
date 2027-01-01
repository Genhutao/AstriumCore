"""Verify native protocol 774 CONFIGURATION against the official 1.21.11 codec."""

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile


ROOT = Path(__file__).resolve().parents[2]
TESTS = ROOT / 'native/tests'
NET = ROOT / 'native/src/net'
OUTPUT = ROOT / 'build/tmp/registry-774-verify'
GENERATED = NET / 'registry_774_data.inc'
GEN_TAGS = ROOT / 'tools/codegen/gen-tags'
BUNDLE = ROOT / '_testserver/cache/mojang_1.21.11.jar'
BUNDLE_SHA256 = 'f83b8e093865806f931c7e34aae41b177d4c076335263dd124c75d6d65dd1726'
SERVER_SHA256 = 'ec47239a8de246335e1d54f6ac319bd35641778eb4b6a6da06372840d02fcebc'
FULL_SHA256 = 'c30c82636898fedb7ad3e442dd98c2fff594d23dbc829d561c9be66f2c02df30'

sys.path.insert(0, str(GEN_TAGS))
from gen_tags import FrameDecoder, render_byte_array


def check(condition, message):
    if not condition:
        raise RuntimeError(message)


def run(*args):
    subprocess.run(args, cwd=OUTPUT, check=True)


def read_frames(data):
    decoder = FrameDecoder(data)
    while decoder.remaining():
        length = decoder.varint()
        check(0 < length <= decoder.remaining(), 'Invalid frame length')
        end = decoder.pos + length
        packet = FrameDecoder(data[decoder.pos:end])
        decoder.pos = end
        yield packet.varint(), packet


def known_order(data):
    registries = []
    for packet_id, packet in read_frames(data):
        check(packet_id == 0x07, 'Expected Registry Data')
        registry = packet.identifier()
        entries = []
        for _ in range(packet.varint()):
            entries.append(packet.identifier())
            check(packet.varint() == 0, 'Known pack entry unexpectedly has NBT')
        check(packet.remaining() == 0, 'Unexpected trailing Registry Data bytes')
        registries.append({'key': registry, 'entries': entries})
    return registries


def tag_map(data):
    tags = {}
    for _ in range(data.varint()):
        key = data.identifier()
        tag_set = {}
        for _ in range(data.varint()):
            name = data.identifier()
            check(name not in tag_set, f'Duplicate tag {name}')
            tag_set[name] = [data.varint() for _ in range(data.varint())]
        check(key not in tags, f'Duplicate tag registry {key}')
        tags[key] = tag_set
    check(data.remaining() == 0, 'Unexpected trailing Update Tags bytes')
    return tags


def mojang_frames(args):
    bundle = args.server.read_bytes()
    check(hashlib.sha256(bundle).hexdigest() == BUNDLE_SHA256, 'Unrecognized Mojang server bundle')
    with zipfile.ZipFile(io.BytesIO(bundle)) as archive:
        server = archive.read('META-INF/versions/1.21.11/server-1.21.11.jar')
        check(hashlib.sha256(server).hexdigest() == SERVER_SHA256, 'Unexpected embedded server digest')
        jars = [OUTPUT / 'mojang-codec.jar']
        # The stock obfuscated classes live in Java's unnamed package. Remove
        # only scratch signature records so our helper can use the same package.
        with zipfile.ZipFile(io.BytesIO(server)) as original, zipfile.ZipFile(jars[0], 'w') as scratch:
            for entry in original.infolist():
                if entry.filename not in {'META-INF/MOJANGCS.SF', 'META-INF/MOJANGCS.RSA'}:
                    scratch.writestr(entry, original.read(entry))
        for name in archive.namelist():
            if name.startswith('META-INF/libraries/') and name.endswith('.jar'):
                path = OUTPUT / Path(name).name
                path.write_bytes(archive.read(name))
                jars.append(path)
    classpath = os.pathsep.join(str(path) for path in (OUTPUT, *jars))
    run(args.javac, '-proc:none', '-cp', classpath, '-d', OUTPUT, TESTS / 'registry_774_mojang.java')
    run(args.java, '-cp', classpath, 'Registry774Mojang', OUTPUT)
    full = (OUTPUT / 'full.bin').read_bytes()
    known = (OUTPUT / 'known.bin').read_bytes()
    tags = (OUTPUT / 'tags.bin').read_bytes()
    check(hashlib.sha256(full).hexdigest() == FULL_SHA256, 'Unexpected canonical Mojang registry frames')

    order = json.loads((GEN_TAGS / 'data/registries_774.json').read_text(encoding='utf-8'))['core_registries']
    check(known_order(known) == order, 'Mojang registry or entry order differs from the existing table')
    [(packet_id, packet)] = read_frames(tags)
    check(packet_id == 0x0D, 'Expected Mojang Update Tags frame')
    mojang_tags = tag_map(packet)

    # Reuse the full tag generation. Verify its semantic content even when the
    # running Mojang JVM picks a different registry or tag map iteration order.
    tag_source = (NET / 'tags_data.cpp').read_text(encoding='utf-8')
    tag_bytes = tag_source.split('kUpdateTagsCoreFrame[] = {', 1)[1].split('};', 1)[0]
    native_tags = bytes(int(value, 16) for value in re.findall(r'0x([A-F0-9]{2})', tag_bytes))
    [(packet_id, packet)] = read_frames(native_tags)
    check(packet_id == 0x0D and tag_map(packet) == mojang_tags,
          'Existing full Update Tags frame differs from Mojang tags')
    print('Existing order and tags match Mojang (23 dynamic registries, 14 tag registries, 602 tags, 7,264 entry IDs)',
          flush=True)
    return full, known, native_tags


def generated_source(frames):
    return ('// Generated by native/tests/registry_774_verify.py --generate.\n'
            '// Mojang 1.21.11 CONFIGURATION Registry Data frames with no known packs.\n\n'
            + '\n'.join(render_byte_array('kFullRegistryData774', frames)) + '\n')


def native_selftest(cxx):
    sources = [TESTS / 'registry_774_selftest.cpp']
    sources += [NET / name for name in ('config_state.cpp', 'tags_data.cpp', 'registry_runtime.cpp',
                                        'tags_runtime.cpp', 'registry_names.gen.cpp',
                                        'buffer.cpp', 'packet.cpp', 'varint.cpp')]
    sources.append(ROOT / 'native/gen/furnace_data.gen.cpp')
    exe = OUTPUT / ('registry_774_selftest.exe' if os.name == 'nt' else 'registry_774_selftest')
    if Path(cxx).stem.lower() in {'cl', 'clang-cl'}:
        run(cxx, '/nologo', '/std:c++20', '/utf-8', '/W4', '/WX', '/O2', '/EHsc',
            f'/I{NET}', *sources, f'/Fe:{exe}')
    else:
        run(cxx, '-std=c++20', '-Wall', '-Wextra', '-Werror', '-O2', '-I', NET, *sources, '-o', exe)
    run(exe, OUTPUT)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mojang', action='store_true', help='verify against the pinned Mojang bundle')
    parser.add_argument('--generate', action='store_true', help='regenerate the committed byte array from Mojang')
    parser.add_argument('--server', type=Path, default=BUNDLE, help='official bundled 1.21.11 server JAR')
    parser.add_argument('--java', default='java', help='Java 21 or later runtime')
    parser.add_argument('--javac', default='javac', help='Java 21 or later compiler')
    parser.add_argument('--cxx', default=os.environ.get('CXX', 'cl' if os.name == 'nt' else 'c++'))
    args = parser.parse_args()
    OUTPUT.mkdir(parents=True, exist_ok=True)
    if args.generate or args.mojang:
        full, known, tags = mojang_frames(args)
        source = generated_source(full)
        if args.generate:
            GENERATED.write_text(source, encoding='ascii', newline='\n')
        else:
            check(GENERATED.read_text(encoding='ascii') == source, 'The committed full registry frames differ from Mojang')
    if args.generate:
        return
    native_selftest(args.cxx)
    if args.mojang:
        finish = b'\x01\x03'
        check((OUTPUT / 'native-full.bin').read_bytes() == full + tags + finish,
              'Native full CONFIGURATION differs from Mojang frames')
        check((OUTPUT / 'native-known.bin').read_bytes() == known + tags + finish,
              'Native known-pack CONFIGURATION differs from Mojang frames')
        print('Both native registry streams match the Mojang codec byte for byte after canonical NBT ordering')


if __name__ == '__main__':
    main()
