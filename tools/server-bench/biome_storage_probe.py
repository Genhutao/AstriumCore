"""Round-trip generated biome palettes through actual region writes and 774 packets."""

import ctypes as ct
import hashlib
import os
import struct
import zlib


def read_generated_chunk(region, cx, cz):
    from worldgen_probe import nbt_decode
    raw = (region / f'r.{cx >> 5}.{cz >> 5}.mca').read_bytes()
    slot = ((cx & 31) + 32 * (cz & 31)) * 4
    sector = int.from_bytes(raw[slot:slot + 3], 'big')
    assert sector >= 2
    offset = 4096 * sector
    length, codec = struct.unpack_from('>IB', raw, offset)
    assert codec == 2 and length > 1
    return nbt_decode(zlib.decompress(raw[offset + 5:offset + length + 4]))


def decode_cells(nbt, lib):
    cells = bytearray(b'\xff' * 1536)
    for section in nbt['sections']:
        start = (section['Y'] + 4) * 64
        assert 0 <= start < len(cells)
        biomes = section['biomes']
        palette = [lib.mc_worldgen_biome_wire_id(key.encode()) for key in biomes['palette']]
        assert 1 <= len(palette) <= 64 and min(palette) >= 0
        if len(palette) == 1:
            cells[start:start + 64] = bytes(palette * 64)
            continue
        bits = (len(palette) - 1).bit_length()
        per = 64 // bits
        assert len(biomes['data']) == (64 + per - 1) // per
        for i in range(64):
            packed = biomes['data'][i // per]
            index = (packed >> (bits * (i % per))) & ((1 << bits) - 1)
            cells[start + i] = palette[index]
    return bytes(cells)


def block_hash(lib, store, cx, cz):
    digest = hashlib.sha256()
    for sy in range(24):
        ptr = lib.mc_store_section_ptr(store, cx, cz, sy)
        digest.update(ct.string_at(ptr, 8192) if ptr else bytes(8192))
    return digest.hexdigest()


def text(s):
    data = s.encode()
    return struct.pack('>H', len(data)) + data


def tag(kind, name, data):
    return bytes([kind]) + text(name) + data


def compound(name, data):
    return tag(10, name, data + b'\0')


def listing(name, kind, entries):
    return tag(9, name, struct.pack('>Bi', kind, len(entries)) + b''.join(entries))


def integer(name, value):
    return tag(3, name, struct.pack('>i', value))


def write_palette_fixture(region, keys, count=13, *, cx=0, cz=0, section_data=b'', root_data=b''):
    """Create a single saved record with independently packed palette data."""
    palette = keys[:count]
    indices = [(7 * i + 3) % count for i in range(64)]
    assert len(set(indices)) == count
    bits = (count - 1).bit_length()
    step = 64 // max(bits, 1)
    words = [sum(v << (bits * j) for j, v in enumerate(indices[start:start + step]))
             for start in range(0, 64, step)]
    data = tag(12, 'data', struct.pack('>i' + 'Q' * len(words), len(words), *words)) if bits else b''
    biome = compound('biomes', listing('palette', 8, [text(k) for k in palette]) + data)
    states = compound('block_states', listing('palette', 10,
                      [tag(8, 'Name', text('minecraft:stone')) + b'\0']))
    section = tag(1, 'Y', b'\0') + states + biome + section_data + b'\0'
    nbt = compound('', integer('DataVersion', 4671) + integer('xPos', cx) + integer('zPos', cz)
                   + integer('yPos', -4) + tag(8, 'Status', text('minecraft:full'))
                   + listing('sections', 10, [section]) + root_data)
    compressed = zlib.compress(nbt)
    record = struct.pack('>IB', len(compressed) + 1, 2) + compressed
    assert len(record) <= 4096
    header = bytearray(8192)
    index = (cx & 31) + 32 * (cz & 31)
    struct.pack_into('>I', header, index * 4, 513)
    (region / f'r.{cx >> 5}.{cz >> 5}.mca').write_bytes(header + record.ljust(4096, b'\0'))
    return [palette[i] for i in indices]


def check_distant_chorus(bridge, store, checks, result):
    # Squaring X as int32 overflows beyond 46340, which previously let the
    # central island decoration code put plants into the distant void.
    plants, unsupported = 0, []
    for cx in [*range(3125, 3141), *range(-3141, -3125)]:
        assert bridge.load_chunk(store, cx, 0)[0] == 0
        for sy in (7, 8):
            blocks = bridge.lib.mc_store_section_ptr(store, cx, 0, sy)
            if not blocks:
                continue
            for i, state in enumerate(blocks[:4096]):
                if not state or bridge.block_name(state) not in ('chorus_plant', 'chorus_flower'):
                    continue
                plants += 1
                x, y, z = cx * 16 + (i & 15), (sy - 4) * 16 + (i >> 8), (i >> 4) & 15
                below = bridge.block_name(bridge.get(store, x, y - 1, z))
                if below not in ('end_stone', 'chorus_plant'):
                    unsupported.append((x, y, z, below))
    result['distant_chorus'] = dict(plants=plants, unsupported=len(unsupported))
    checks.check('storage.end_chorus_supported', plants > 0 and not unsupported,
                 f'blocks={plants} floating={len(unsupported)} samples={unsupported[:3]}')


def check_storage(bridge, fixture, out, checks, result):
    from worldgen_probe import stage_world, parse_chunk_payload
    lib = bridge.lib
    pointer, integer = ct.c_void_p, ct.c_int
    for name, ret, args in (
            ('mc_world_save_chunk', integer, [pointer, ct.c_char_p, integer, integer, integer, pointer]),
            ('mc_store_chunk_source', integer, [pointer, integer, integer]),
            ('mc_worldgen_biome_at_store', integer, [pointer, integer, integer, integer]),
            ('mc_worldgen_biome_key', ct.c_char_p, [integer])):
        fn = getattr(lib, name)
        fn.restype, fn.argtypes = ret, args

    world = stage_world(out / 'storage', fixture, region_files=set(), patch_noise=True)
    rows = []
    for dim, rel in enumerate(('region', 'DIM-1/region', 'DIM1/region')):
        region = world / rel
        region.mkdir(parents=True, exist_ok=True)
        original = {}
        try:
            store = bridge.new_store(region, 0, 0, 1, 1, dimension=dim)
            coordinates = [(0, 0), (1, 0), (-1, -1), (-2, -1)]
            void = None
            if dim == 2:
                # An End void column is a valid generated chunk. Check the
                # store, the generated 0x2C packet and the reopened save.
                for cx in range(40, 104):
                    assert bridge.load_chunk(store, cx, -16)[0] == 0
                    if all(not lib.mc_store_section_ptr(store, cx, -16, i) for i in range(24)):
                        void = cx, -16
                        coordinates.append(void)
                        break
                checks.check('storage.end_void_exists', void is not None, str(void))
                check_distant_chorus(bridge, store, checks, result)
            for cx, cz in coordinates:
                assert bridge.load_chunk(store, cx, cz)[0] == 0
                assert lib.mc_store_chunk_source(store, cx, cz) == 2
                base = bridge.store_biome_cells(store, cx, cz)
                assert base is not None
                original[cx, cz] = (base, block_hash(lib, store, cx, cz))
                if dim == 2:
                    checks.check(f'storage.end_height_{cx}_{cz}',
                                 all(not lib.mc_store_section_ptr(store, cx, cz, i)
                                     for i in [*range(4), *range(20, 24)]))
                if void == (cx, cz):
                    rc, packet = bridge.encode(store, cx, cz)
                    assert rc == 0
                    parsed = parse_chunk_payload(packet, decode_blocks=True, section_count=16)
                    checks.check('storage.end_void_0x2c',
                                 all(section['block_count'] == 0 and
                                     (section['uniform'] == 0 or (section['states'] is not None and
                                                                  not any(section['states'])))
                                     for section in parsed['sections']))
                rc = lib.mc_world_save_chunk(store, os.fsencode(region), cx, cz, 2, None)
                checks.check(f'storage.d{dim}_save_{cx}_{cz}', rc == 0, f'rc={rc}')
            # Reopen the region, ensuring the second write did not damage the first slot.
            bridge.close_stores()
            loaded = bridge.new_store(region, 0, 0, 1, 1, dimension=dim)
            for (cx, cz), (base, digest) in original.items():
                if bridge.load_chunk(loaded, cx, cz)[0] != 0:
                    checks.check(f'storage.d{dim}_load_{cx}_{cz}', False, 'chunk failed to load')
                    continue
                source = lib.mc_store_chunk_source(loaded, cx, cz)
                disk = decode_cells(read_generated_chunk(region, cx, cz), lib)
                rc, packet = bridge.encode(loaded, cx, cz)
                assert rc == 0
                parsed = parse_chunk_payload(packet, decode_blocks=False, section_count=16 if dim else 24)
                wire = bytes(v for s in parsed['sections'] for v in s['biomes'])
                expected = base[256:1280] if dim else base
                matched = block_hash(lib, loaded, cx, cz) == digest
                rows.append(dict(dim=dim, cx=cx, cz=cz, saved=source == 1, blocks=matched,
                                 nbt=disk == base, wire=wire == expected, ids=sorted(set(base))))
                checks.check(f'storage.d{dim}_reload_{cx}_{cz}',
                             source == 1 and matched and disk == base and wire == expected,
                             str(rows[-1]))
        finally:
            bridge.close_stores()
    result['biome_storage_roundtrip'] = rows

    # 9..64 entries exercise the NBT / network packing boundary, including 5
    # and 6 bit entries that do not evenly divide a 64-bit word.
    keys = [lib.mc_worldgen_biome_key(i).decode() for i in range(65)]
    for count in (2, 5, 9, 13, 18, 33, 64):
        staged = stage_world(out / f'palette-{count}', fixture, region_files=set(), patch_noise=True)
        region = staged / 'region'
        names = write_palette_fixture(region, keys, count)
        ids = [keys.index(name) for name in names]
        try:
            store = bridge.new_store(region, 0, 0, 1, 1)
            rc, packet = bridge.encode(store, 0, 0)
            assert rc == 0
            wire = parse_chunk_payload(packet, decode_blocks=False)['sections'][4]['biomes']
            assert lib.mc_attrs_load(store, os.fsencode(region), None) == 0
            attrs, effective = [], []
            for i in range(64):
                x, y, z = (i & 3) * 4, (i >> 4) * 4, (i & 12)
                local = lib.mc_attrs_biome(store, x, y, z)
                attrs.append(lib.mc_attrs_biome_name(local))
                effective.append(lib.mc_worldgen_biome_at_store(store, x, y, z))
            checks.check(f'storage.palette_{count}', list(wire) == ids and effective == ids
                         and attrs == [name.encode() for name in names],
                         f'cells={len(wire)} wire={wire[:5]} attrs={attrs[:3]}')
        finally:
            bridge.close_stores()
