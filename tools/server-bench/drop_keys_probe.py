"""Live drop persistence across changed/missing runtime item IDs and invalid world data."""
import struct
import uuid
import zlib
from pathlib import Path

from paper_probe_host import arguments, command, compile_plugin, server, stage

OWNER = 'DropTester'
KEY = b'example:items/sky_shard'


def rows(data):
    version, protocol, count, checksum = struct.unpack_from('>BIII', data, 7)
    assert data[:7] == b'ASTDROP' and protocol == 774
    assert zlib.crc32(data[20:]) == checksum
    offset = 20
    result = {}
    for _ in range(count):
        start = offset
        dim, item, amount, _, _, flags, _, size = struct.unpack_from('>8I', data, offset)
        offset += 96
        owner = None
        if version >= 2 and flags >> 31:
            owner = uuid.UUID(bytes=data[offset:offset+16])
            offset += 16
        if item == 0:
            assert version == 3 and size == 0 and amount == 11 and dim == 0
            length, = struct.unpack_from('>H', data, offset)
            offset += 2
            item = data[offset:offset+length]
            offset += length
            assert str(owner) == '0825459b-76c5-483d-9152-50f20cab68a2'
        offset += size
        result[item] = data[start:offset]
    assert offset == len(data) and len(result) == count
    return result


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'drop-keys', OWNER)
    compile_plugin(out, Path(__file__).with_name('drop-key-plugin'), 'DropKeys')
    file = out / 'world/item-drops.dat'

    def run(name, mode, action, expected):
        with server(out, args, name, OWNER, DROP_PROBE_MODE=mode) as (bot, _):
            command(bot, '/dropkeys ' + action, 'KEYS ' + expected)
        return file.read_bytes()

    original = run('seed', 'first', 'seed', '1505 [apple=5,example:items/sky_shard=11@1505]')
    assert original[7] == 3
    saved = rows(original)
    assert len(saved) == 2 and KEY in saved
    print('PASS runtime key saved with owner and no process-local id', flush=True)
    missing = run('missing', 'missing', 'read', '0 [apple=5]')
    assert rows(missing)[KEY] == saved[KEY]
    print('PASS unavailable mod retained byte for byte alongside live vanilla drop', flush=True)
    remapped = run('remapped', 'reordered', 'read', '1506 [apple=5,example:items/sky_shard=11@1506]')
    assert KEY in rows(remapped)
    print('PASS restored with a different runtime ID and original owner', flush=True)
    vanilla = run('remove', 'reordered', 'remove', '1506 [apple=5,example:items/sky_shard=11@1506]')
    assert vanilla[7] == 2 and len(rows(vanilla)) == 1
    file.write_bytes(vanilla[:7] + b'\x01' + vanilla[8:])
    legacy = run('legacy', 'first', 'read', '1505 [apple=5]')
    assert legacy[7] == 2 and len(rows(legacy)) == 1
    print('PASS versions 1 and 2 stay readable, no named rows after removal', flush=True)
    for n, bad in enumerate((original.replace(KEY, KEY.upper()), original[:-1],
                             original.replace(KEY, b'minecraft:' + b'x' * (len(KEY) - 10)))):
        # Valid CRC deliberately exercises row-level rejection after part of the file decoded.
        bad = bad[:16] + struct.pack('>I', zlib.crc32(bad[20:])) + bad[20:]
        file.write_bytes(bad)
        after = run('invalid-' + str(n), 'first', 'read', '1505 []')
        assert bad == after
    print('PASS malformed key, truncated row and namespace collision leave the entire file intact')


if __name__ == '__main__':
    main()
