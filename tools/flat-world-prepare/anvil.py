"""Strict, read-only NBT decoding and append-only staging for Anvil regions."""

import io
import re
import struct
import zlib
from pathlib import Path

SECTOR = 4096
MAX_NBT = 32 * 1024 * 1024
REGION_NAME = re.compile(r"r\.(-?\d+)\.(-?\d+)\.mca")


class InvalidWorld(ValueError):
    pass


def require(condition, message):
    if not condition:
        raise InvalidWorld(message)


def inflate(payload, bits):
    decoder = zlib.decompressobj(bits)
    try:
        result = decoder.decompress(payload, MAX_NBT + 1)
    except zlib.error as error:
        raise InvalidWorld("invalid compressed NBT") from error
    require(len(result) <= MAX_NBT and decoder.eof and not decoder.unused_data,
            "invalid or oversized compressed NBT")
    return result


class Tag:
    """Tag equality preserves types, array bytes and list element types."""

    def __init__(self, kind, value):
        self.kind = kind
        self.value = value

    def __eq__(self, other):
        return isinstance(other, Tag) and (self.kind, self.value) == (other.kind, other.value)

    def __getitem__(self, key):
        require(self.kind == 10 and key in self.value, f"missing NBT field {key}")
        return self.value[key]

    def get(self, key):
        require(self.kind == 10, f"expected a compound for {key}")
        return self.value.get(key)

    def as_kind(self, kind):
        require(self.kind == kind, f"expected NBT tag type {kind}, got {self.kind}")
        return self.value


def nbt(raw):
    stream = io.BytesIO(raw)

    def read(size):
        require(0 <= size <= len(raw) - stream.tell(), "truncated or invalid NBT payload")
        return stream.read(size)

    def number(kind):
        return struct.unpack('>' + kind, read(struct.calcsize(kind)))[0]

    def text():
        raw_text = read(number('H'))
        # Java writes modified UTF-8 with an encoded NUL and surrogate pairs.
        require(b'\0' not in raw_text, "invalid NUL byte in an NBT string")
        return raw_text.replace(b'\xc0\x80', b'\x00').decode('utf-8', 'surrogatepass')

    def tag(kind, depth):
        require(depth <= 128, "NBT nesting exceeds the supported limit")
        if kind in (1, 2, 3, 4):
            value = number('bhiq'[kind - 1])
        elif kind in (5, 6):
            value = read(4 if kind == 5 else 8)
        elif kind in (7, 11, 12):
            value = read(number('i') * {7: 1, 11: 4, 12: 8}[kind])
        elif kind == 8:
            value = text()
        elif kind == 9:
            child, count = number('B'), number('i')
            require(0 <= count <= len(raw) - stream.tell() and
                    (1 <= child <= 12 or (child == 0 and count == 0)), "invalid NBT list")
            value = (child, tuple(tag(child, depth + 1) for _ in range(count)))
        elif kind == 10:
            value = {}
            while child := number('B'):
                name = text()
                require(name not in value, f"duplicate NBT key {name!r}")
                value[name] = tag(child, depth + 1)
        else:
            raise InvalidWorld(f"unknown NBT tag {kind}")
        return Tag(kind, value)

    require(number('B') == 10, "expected an NBT compound root")
    text()
    root = tag(10, 0)
    require(stream.tell() == len(raw), "trailing bytes in NBT payload")
    return root


def level_data(world):
    return nbt(inflate((world / 'level.dat').read_bytes(), 31))['Data']


def region_name(coordinate):
    x, z = coordinate
    return f'r.{x >> 5}.{z >> 5}.mca'


def slot_index(coordinate):
    x, z = coordinate
    return (z & 31) * 32 + (x & 31)


class Region:
    def __init__(self, path):
        self.path = path
        # Vanilla may create an empty region before saving its first slot.
        self.raw = (path.read_bytes() if path.exists() else b'') or b'\0' * (2 * SECTOR)
        require(len(self.raw) >= 2 * SECTOR and len(self.raw) % SECTOR == 0,
                f"invalid Anvil file length at {path}")
        self.slots = {}
        allocated = []
        for index, location in enumerate(struct.unpack_from('>1024I', self.raw)):
            if location == 0:
                continue
            offset, count = location >> 8, location & 255
            start, end = offset * SECTOR, (offset + count) * SECTOR
            require(offset >= 2 and count and end <= len(self.raw), f"invalid slot {index} at {path}")
            length = struct.unpack_from('>I', self.raw, start)[0]
            require(1 <= length <= end - start - 4, f"invalid record length in slot {index} at {path}")
            self.slots[index] = (start, start + 4 + length)
            allocated.append((start, end))
        allocated.sort()
        require(all(end <= following for (_, end), (following, _) in zip(allocated, allocated[1:])),
                f"overlapping sector allocations at {path}")

    def record(self, coordinate):
        index = slot_index(coordinate)
        if index not in self.slots:
            return None
        start, end = self.slots[index]
        return self.raw[start:end]

    def read(self, coordinate):
        record = self.record(coordinate)
        if record is None:
            return None
        compression, payload = record[4], record[5:]
        if compression == 1:
            return nbt(inflate(payload, 31))
        if compression == 2:
            return nbt(inflate(payload, 15))
        if compression == 3 and len(payload) <= MAX_NBT:
            return nbt(payload)
        raise InvalidWorld(f"unsupported compression or external record at {coordinate} in {self.path}")

    def append(self, destination, replacements):
        """Retain original sectors and every unselected header entry verbatim."""
        destination.parent.mkdir(parents=True, exist_ok=True)
        raw = bytearray(self.raw)
        for coordinate, donor in sorted(replacements.items()):
            record = donor.record(coordinate)
            require(record is not None and 1 <= record[4] <= 3, f"unimportable record at {coordinate}")
            sectors = (len(record) + SECTOR - 1) // SECTOR
            offset = len(raw) // SECTOR
            require(sectors <= 255 and offset <= 0xffffff, f"Anvil address capacity exceeded at {destination}")
            index = slot_index(coordinate)
            struct.pack_into('>I', raw, 4 * index, (offset << 8) | sectors)
            timestamp = struct.unpack_from('>I', donor.raw, SECTOR + 4 * index)[0]
            struct.pack_into('>I', raw, SECTOR + 4 * index, timestamp)
            raw.extend(record)
            raw.extend(b'\0' * (sectors * SECTOR - len(record)))
        destination.write_bytes(raw)


class World:
    def __init__(self, path):
        self.path = Path(path)
        self.regions = {}

    def region(self, coordinate, directory='region'):
        key = directory, region_name(coordinate)
        if key not in self.regions:
            self.regions[key] = Region(self.path.joinpath(*key))
        return self.regions[key]

    def read(self, coordinate, directory='region'):
        return self.region(coordinate, directory).read(coordinate)
