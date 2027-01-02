"""Bounded overworld chunk decoding for the translated flat-world PLAY probe.

The fixed reference world spans section masks (1.12.2–1.17.1), explicit 24
section packets, and the newer implicit packed lengths and block-scale biomes.
Everything except unused NBT is decoded independently of Via's Java codecs.
"""
from collections import Counter

from play393 import MAX_NBT_TAGS, _skip_nbt_payload, read_named_compound
from viaproxy import MAX_FRAME, Payload


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def bounded(data, maximum, field):
    value = data.varint()
    require(value <= maximum, f'invalid {field}: {value}')
    return value


def boolean(data):
    (value,) = data.unpack('>B')
    require(value <= 1, f'invalid boolean {value}')
    return bool(value)


def compound(data, *, named, budget=None, nullable=False):
    budget = budget if budget is not None else [MAX_NBT_TAGS]
    if named:
        present = read_named_compound(data, budget)
    else:
        (tag,) = data.unpack('>B')
        require(tag in (0, 10), f'invalid network compound type {tag}')
        present = tag == 10
        if present:
            _skip_nbt_payload(data, 10, 0, budget)
    require(present or nullable, 'missing compound')


def palette_values(data, protocol, *, biomes=False, sample=None):
    """Return (distinct values, nonzero count) after validating every index."""
    count = 64 if biomes and protocol < 778 else 4096
    max_local = 3 if biomes and protocol < 778 else 8
    (bits,) = data.unpack('>B')
    if not bits and protocol >= 757:
        value = bounded(data, 0x7fffffff, 'single state')
        if protocol < 770:
            require(data.varint() == 0, 'singleton palette contains packed data')
        if sample is not None:
            sample['state'] = value
        return {value}, count if value else 0

    minimum = 1 if biomes else 4
    require(minimum <= bits <= 31, f'invalid palette width {bits}')
    palette = None
    if bits <= max_local:
        size = bounded(data, 1 << bits, 'palette length')
        require(size > 0, 'empty local palette')
        palette = [bounded(data, 0x7fffffff, 'palette state') for _ in range(size)]
    elif protocol == 340:
        require(bits == 13 and data.varint() == 0, 'invalid 1.12.2 global palette')

    # Through 1.15.2, entries can straddle two words. From 1.16 onward
    # every word starts at an entry boundary. 1.21.5 removed the word count.
    packed = protocol < 735
    per_word = 64 // bits
    length = ((count * bits + 63) // 64 if packed else
              (count + per_word - 1) // per_word)
    if protocol < 770:
        require(data.varint() == length, 'wrong packed word count')
    words = data.unpack(f'>{length}Q')
    mask, nonzero, used = (1 << bits) - 1, 0, set()
    if palette is not None and 64 % bits == 0 and count % per_word == 0:
        # These widths have identical complete words on both sides of the
        # 1.16 packing change. Validate each distinct word once and count its
        # repetitions. Flat terrain is mostly a few repeated 4-bit patterns.
        for word, repetitions in Counter(words).items():
            for _ in range(per_word):
                index = word & mask
                require(index < len(palette), 'palette index outside table')
                value = palette[index]
                used.add(value)
                if value:
                    nonzero += repetitions
                word >>= bits
        if sample is not None:
            index, slot = divmod(sample['index'], per_word)
            sample['state'] = palette[(words[index] >> (slot * bits)) & mask]
        return used, nonzero
    for i in range(count):
        if packed:
            index, shift = divmod(i * bits, 64)
            value = words[index] >> shift
            if shift + bits > 64:
                value |= words[index + 1] << (64 - shift)
        else:
            index, slot = divmod(i, per_word)
            value = words[index] >> (slot * bits)
        value &= mask
        if palette is not None:
            require(value < len(palette), 'palette index outside table')
            value = palette[value]
        used.add(value)
        nonzero += value != 0
        if sample is not None and i == sample['index']:
            sample['state'] = value
    return used, nonzero


def bitset(data, bits, *, byte_array=False):
    if byte_array:  # 26.3+ light masks use BitSet.toByteArray (little-endian).
        count = bounded(data, (bits + 7) // 8, 'bitset bytes')
        value = int.from_bytes(data.read(count), 'little')
    else:
        count = bounded(data, (bits + 63) // 64, 'bitset size')
        value = sum(word << (64 * i) for i, word in enumerate(data.unpack(f'>{count}Q')))
    require(value.bit_length() <= bits, 'bitset outside dimension')
    return value


def chunk_lighting(data, protocol, sections):
    if protocol < 763:
        boolean(data)  # trust edges
    sky, block, empty_sky, empty_block = (
        bitset(data, sections + 2, byte_array=protocol >= 777) for _ in range(4))
    require(not (sky & empty_sky or block & empty_block), 'contradictory light masks')
    for mask in (sky, block):
        count = data.varint()
        require(count == mask.bit_count(), 'light array count does not match mask')
        for _ in range(count):
            require(data.varint() == 2048, 'invalid light section length')
            data.read(2048)
    return sky.bit_count(), block.bit_count()


def read_chunk(data, protocol, *, section_count=None, sample_at=None, on_tile=None):
    """Validate the full packet. An optional consumer gets only bounded, validated tile bytes."""
    x, z = data.unpack('>ii')
    full = boolean(data) if protocol < 755 else True
    if 735 <= protocol < 751:
        boolean(data)  # ignore old data
    # The translated 774 Overworld is 384 blocks high. A native 1.17 preview
    # advertises its actual 256-block saved Overworld in the dimension codec.
    total = 24 if protocol >= 755 else 16
    if section_count is not None:
        require(protocol >= 755 and 1 <= section_count <= 256, 'invalid dimension section count')
        total = section_count
    selected, sample = None, None
    if sample_at is not None and (sample_at[0] // 16, sample_at[2] // 16) == (x, z):
        sx, sy, sz = sample_at
        # ViaVersion crops this fixture below 1.17. The default 1.17+ path
        # retains all 24 sections, while native previews override the height.
        selected = sy // 16 + (4 if total == 24 else 0)
        require(0 <= selected < total, 'sample outside the dimension')
        sample = {'index': (sy & 15) * 256 + (sz & 15) * 16 + (sx & 15)}
    if protocol < 755:
        mask = bounded(data, 0xffff, 'section mask')
    elif protocol < 757:
        mask = bitset(data, total)
    else:
        mask = (1 << total) - 1

    if 477 <= protocol < 770:
        compound(data, named=protocol < 764)
    elif protocol >= 770:
        maps = set()
        per_word = 64 // (total * 16).bit_length()
        words = (256 + per_word - 1) // per_word
        for _ in range(bounded(data, 16, 'heightmap count')):
            kind = bounded(data, 15, 'heightmap type')
            require(kind not in maps, 'duplicate heightmap')
            maps.add(kind)
            count = bounded(data, 256, 'heightmap words')
            require(count == words, f'invalid {total * 16}-high heightmap')
            data.read(count * 8)

    biome_count = 0
    if full and 573 <= protocol < 751:
        biome_count = 1024
        require(min(data.unpack('>1024i')) >= 0, 'negative biome id')
    elif full and 751 <= protocol < 757:
        biome_count = bounded(data, total * 64, 'biome array size')
        require(biome_count == total * 64, 'unexpected vertical biome coverage')
        for _ in range(biome_count):
            bounded(data, 0x7fffffff, 'biome id')

    sections = Payload(data.read(bounded(data, MAX_FRAME, 'section byte length')))
    states, nonzero = set(), 0
    for sy in range(total):
        if not mask & (1 << sy):
            if sy == selected and full:
                sample['state'] = 0
            continue
        if protocol >= 477:
            (declared,) = sections.unpack('>H')
            require(declared <= 4096, 'invalid non-air count')
        if protocol >= 775:
            (fluids,) = sections.unpack('>H')
            require(fluids <= 4096, 'invalid fluid count')
        used, populated = palette_values(sections, protocol, sample=sample if sy == selected else None)
        if protocol >= 477:
            # The flat test input contains no cave_air or void_air.
            require(declared == populated, f'non-air mismatch at section {sy}: {declared}/{populated}')
        states.update(used)
        nonzero += populated
        if protocol <= 404:
            sections.read(4096)  # block and overworld sky light
        if protocol >= 757:
            palette_values(sections, protocol, biomes=True)
            biome_count += 64 if protocol < 778 else 4096
    if full and protocol < 573:
        biome_count = 256
        if protocol == 340:
            sections.read(256)
        else:
            require(min(sections.unpack('>256i')) >= 0, 'negative biome id')
    sections.finish()

    entities = bounded(data, 65536, 'block entity count')
    budget = [MAX_NBT_TAGS]
    for _ in range(entities):
        position = kind = None
        if protocol >= 757:
            offset, y = data.unpack('>Bh')
            kind = bounded(data, 0x7fffffff, 'block entity type')
            if on_tile is not None:
                position = (16*x + (offset >> 4), y, 16*z + (offset & 15))
        start = data.offset
        compound(data, named=protocol < 764, budget=budget, nullable=protocol >= 757)
        if on_tile is not None:
            on_tile(position, kind, bytes(data.data[start:data.offset]))
    light = chunk_lighting(data, protocol, total) if protocol >= 757 else None
    data.finish()
    states.discard(0)
    return {**({'sample_state': sample['state']} if sample and full else {}),
            'x': x, 'z': z, 'full': full, 'sections': mask.bit_count(),
            'section_mask': mask, 'nonzero_blocks': nonzero,
            'state_ids': sorted(states)[:32], 'biome_entries': biome_count,
            'block_entities': entities, 'light_sections': light}
