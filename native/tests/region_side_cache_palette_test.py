"""Windows protocol-774 wire and retention regression for oversized region side data.

Run with Python 3.12+: python -B region_side_cache_palette_test.py OLD_DLL NEW_DLL NEW_OUTPUT_DIR
The MCA and NBT layouts are synthetic. Windows process I/O includes cached reads,
and is used to distinguish rereading a chunk record from serving retained side data.
"""

import ctypes as c
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import zlib

from region_packet_route_bench import LARGE_SECTOR, SECTOR, bind, process_read_counter, sha, string, tag

POINTS = ((30, 0), (31, 0), (32, 0), (33, 0))
PAYLOAD_SIZES = (0, 40000, 40000, 80000)
NAMES = tuple('minecraft:' + name for name in (
    'badlands', 'bamboo_jungle', 'basalt_deltas', 'beach', 'birch_forest',
    'cherry_grove', 'cold_ocean', 'crimson_forest', 'dark_forest',
))
HIGHEST = 'minecraft:wooded_badlands'
PLAINS = 'minecraft:plains'
# Each tuple is saved palette, packed bit width, stored pattern, expected wire pattern.
CASES = (
    ((HIGHEST,), 0, (0,), (64,)),
    ((NAMES[0], HIGHEST), 1, (0, 1), (0, 64)),
    ((NAMES[0], HIGHEST, PLAINS, 'astrium:unknown_test_biome'), 2, (0, 1, 2, 3), (0, 64, 40, 40)),
    ((*NAMES[:7], HIGHEST), 3, tuple(range(8)), (*range(7), 64)),
    ((*NAMES, PLAINS, HIGHEST), 7, (*range(9), 40, 64), (*range(9), 40, 64)),
)
TRACE = (
    ('admit_hot', 0), ('admit_medium', 1), ('promote_hot', 0),
    ('bypass_large', 3), ('bypass_large_again', 3),
    ('hot_after_bypass', 0), ('medium_after_bypass', 1), ('promote_hot_again', 0),
    ('admit_second_medium', 2), ('hot_after_eviction', 0),
    ('second_medium_after_eviction', 2), ('read_evicted_medium', 1),
)
HITS = {'promote_hot', 'hot_after_bypass', 'medium_after_bypass', 'promote_hot_again',
        'hot_after_eviction', 'second_medium_after_eviction'}


def cells(pattern):
    return tuple(pattern[i % len(pattern)] for i in range(64))


def pack_words(pattern, bits):
    values = cells(pattern)
    step = 64 // bits
    return tuple(sum(value << (bits * i) for i, value in enumerate(values[start:start + step]))
                 for start in range(0, len(values), step))


def entity_text(index, part):
    return chr(ord('a') + index * 4 + part) * 20000


def make_record(index):
    x, z = POINTS[index]
    sections = bytearray()
    for y, (names, bits, pattern, _) in enumerate(CASES):
        biomes = tag(9, 'palette', struct.pack('>BI', 8, len(names)) + b''.join(map(string, names)))
        if bits:
            words = pack_words(pattern, bits)
            biomes += tag(12, 'data', struct.pack('>I' + 'Q' * len(words), len(words), *words))
        stone = tag(9, 'palette', struct.pack('>BI', 10, 1) + tag(8, 'Name', string('minecraft:stone')) + b'\0')
        sections.extend(tag(1, 'Y', bytes([y])) + tag(10, 'block_states', stone + b'\0') +
                        tag(10, 'biomes', biomes + b'\0') + b'\0')
    parts = PAYLOAD_SIZES[index] // 20000
    entities = bytearray()
    for part in range(parts):
        entities.extend(tag(8, 'id', string('minecraft:chest')) +
                        tag(3, 'x', struct.pack('>i', x * 16 + part)) + tag(3, 'y', struct.pack('>i', 1)) +
                        tag(3, 'z', struct.pack('>i', z * 16)) +
                        tag(8, 'AstriumTestPadding', string(entity_text(index, part))) + b'\0')
    body = tag(9, 'sections', struct.pack('>BI', 10, len(CASES)) + sections)
    body += tag(9, 'block_entities', struct.pack('>BI', 10, parts) + entities)
    packed = zlib.compress(tag(10, '', body + b'\0'))
    record = struct.pack('>IB', len(packed) + 1, 2) + packed
    assert len(record) <= SECTOR
    return record.ljust(SECTOR, b'\0')


def fixture(world):
    world.mkdir()
    for rx in (0, 1):
        header = bytearray(2 * SECTOR)
        records = []
        for index, (x, z) in enumerate(POINTS):
            if x >> 5 == rx:
                slot = (z & 31) * 32 + (x & 31)
                struct.pack_into('>I', header, slot * 4, ((LARGE_SECTOR + len(records)) << 8) | 1)
                records.append(make_record(index))
        with (world / f'r.{rx}.0.mca').open('xb') as dest:
            dest.write(header)
            dest.seek(LARGE_SECTOR * SECTOR)
            dest.write(b''.join(records))


class Cursor:
    def __init__(self, data, offset=0):
        self.data, self.offset = data, offset

    def take(self, n):
        start = self.offset
        self.offset += n
        assert self.offset <= len(self.data)
        return self.data[start:self.offset]

    def u8(self):
        return self.take(1)[0]

    def varint(self):
        result = 0
        for shift in range(0, 35, 7):
            byte = self.u8()
            result |= (byte & 127) << shift
            if byte < 128:
                return result
        raise AssertionError('invalid VarInt')


def word_count(bits, count):
    step = 64 // bits
    return (count + step - 1) // step


def decode_biomes(frame, index):
    assert struct.unpack_from('>ii', frame) == POINTS[index]
    reader = Cursor(frame, 8)
    heightmaps = reader.varint()
    assert heightmaps == 3
    for _ in range(heightmaps):
        reader.varint()
        reader.take(reader.varint() * 8)
    data_size = reader.varint()
    data = Cursor(reader.take(data_size))
    widths = []
    for section in range(24):
        data.take(2)  # non-air block count
        bits = data.u8()
        if bits == 0:
            data.varint()
        else:
            if bits <= 8:
                for _ in range(data.varint()):
                    data.varint()
            data.take(word_count(bits, 4096) * 8)
        bits = data.u8()
        widths.append(bits)
        if bits == 0:
            values = (data.varint(),) * 64
        else:
            assert bits in (1, 2, 3, 7)
            palette = tuple(data.varint() for _ in range(data.varint())) if bits != 7 else None
            step = 64 // bits
            unpacked = []
            for _ in range(word_count(bits, 64)):
                word = int.from_bytes(data.take(8), 'big')
                for i in range(min(step, 64 - len(unpacked))):
                    value = (word >> (i * bits)) & ((1 << bits) - 1)
                    unpacked.append(value if palette is None else palette[value])
            values = tuple(unpacked)
        expected = cells(CASES[section - 4][3]) if 4 <= section < 4 + len(CASES) else (40,) * 64
        assert values == expected, (index, section, values, expected)
    assert data.offset == data_size
    assert widths[4:9] == [0, 1, 2, 3, 7]
    parts = PAYLOAD_SIZES[index] // 20000
    assert reader.varint() == parts
    for part in range(parts):
        assert entity_text(index, part).encode('ascii') in frame[reader.offset:]
    return widths


def sample(dll_path, world, out):
    read = process_read_counter()
    assert read is not None, 'the I/O admission checks require Windows'
    dll = c.CDLL(str(dll_path))
    create = bind(dll, 'mc_store_create', c.c_void_p)
    destroy = bind(dll, 'mc_store_destroy', None, c.c_void_p)
    load = bind(dll, 'mc_store_load_region', c.c_int, c.c_void_p, c.c_char_p,
                c.c_int, c.c_int, c.c_int, c.c_int, c.c_void_p)
    encode = bind(dll, 'mc_net_encode_chunk_data', c.c_int, c.c_void_p, c.c_int, c.c_int,
                  c.c_void_p, c.c_size_t, c.POINTER(c.c_size_t))
    buffer, size = c.create_string_buffer(393216), c.c_size_t()
    target = c.byref(size)
    store = create()
    assert store
    try:
        assert load(store, os.fsencode(world), 30, 0, 34, 1, None) == 0
        out.mkdir()
        trace, frames = {}, {}
        for label, index in TRACE:
            begin_ops, begin_bytes = read()
            rc = encode(store, *POINTS[index], buffer, len(buffer), target)
            end_ops, end_bytes = read()
            assert rc == 0 and 8 <= size.value <= len(buffer), (label, rc, size.value)
            wire = buffer[:size.value]
            widths = decode_biomes(wire, index)
            if index in frames:
                assert wire == frames[index], label
            else:
                frames[index] = wire
                (out / f'chunk-{index}.bin').write_bytes(wire)
            assert end_ops >= begin_ops and end_bytes >= begin_bytes
            trace[label] = dict(point=POINTS[index], read_operations=end_ops - begin_ops,
                                read_transfer_bytes=end_bytes - begin_bytes, biome_bits=widths)
        return trace
    finally:
        destroy(store)


def main(old, new, out):
    out.mkdir()
    world = out / 'region'
    fixture(world)
    world_hashes = {p.name: sha(p) for p in world.glob('*.mca')}
    binaries, traces = {}, {}
    for label, dll in (('old', old), ('new', new)):
        binaries[label] = sha(dll)
        case = out / label
        child = [sys.executable, '-B', __file__, '--sample', str(dll), str(world), str(case)]
        traces[label] = json.loads(subprocess.check_output(child, text=True, timeout=45))
        assert sha(dll) == binaries[label]
    for label, counter in traces['new'].items():
        assert (counter['read_operations'] == 0) == (label in HITS), (label, counter)
        assert (counter['read_transfer_bytes'] == 0) == (label in HITS), (label, counter)
    wire_hashes = {}
    for i in range(len(POINTS)):
        a, b = (out / kind / f'chunk-{i}.bin' for kind in ('old', 'new'))
        assert a.read_bytes() == b.read_bytes(), POINTS[i]
        wire_hashes[str(POINTS[i])] = sha(b)
    assert world_hashes == {p.name: sha(p) for p in world.glob('*.mca')}
    evidence = dict(passed=True, dll_sha256=binaries, unchanged_world_sha256=world_hashes,
                    wire_sha256=wire_hashes, per_side_frame_checks=len(TRACE),
                    per_side_decoded_biome_values=len(TRACE) * 24 * 64, traces=traces,
                    saved_nbt_padding_bytes_by_chunk=dict(zip(map(str, POINTS), PAYLOAD_SIZES, strict=True)))
    (out / 'summary.json').write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    print('PASS: exact 774 biome frames, checked 8-bit IDs and 64 KiB cache admission/eviction')


if __name__ == '__main__':
    args = sys.argv[1:]
    if len(args) == 4 and args[0] == '--sample':
        print(json.dumps(sample(*(Path(p).resolve() for p in args[1:]))))
    elif len(args) == 3:
        main(*(Path(p).resolve() for p in args))
    else:
        raise SystemExit(__doc__)
