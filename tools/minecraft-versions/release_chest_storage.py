"""Verify the saved origin chunk independently of gameplay replies.

Only the disposable, flat 774 fixture is supported. Every test chest occupies
chunk (0,0) and only its Anvil region can change during the test.
"""
import hashlib
import shutil
import zlib

from play393 import MAX_NBT_BYTES, MAX_NBT_TAGS, _skip_nbt_payload
from release_chunks import require
from release_containers import CHESTS, ROUNDS
from release_gameplay import field_name, read_items
from run_play393_dual import sha256_file
from viaproxy import Payload

REGION = 'r.0.0.mca'


def read_origin(path):
    size = path.stat().st_size
    with path.open('rb') as f:
        location = f.read(4)
        require(len(location) == 4, 'truncated region location')
        offset = int.from_bytes(location[:3], 'big') * 4096
        allocation = location[3] * 4096
        require(offset >= 8192 and allocation >= 4096 and offset + allocation <= size,
                'invalid region allocation')
        f.seek(offset)
        length = int.from_bytes(f.read(4), 'big')
        require(1 < length <= allocation - 4 and f.read(1) == b'\2', 'invalid zlib chunk')
        payload = f.read(length - 1)
    require(len(payload) == length - 1, 'truncated compressed chunk')
    stream = zlib.decompressobj()
    raw = stream.decompress(payload, MAX_NBT_BYTES + 1)
    require(len(raw) <= MAX_NBT_BYTES and stream.eof and not stream.unused_data and
            not stream.unconsumed_tail, 'invalid compressed origin chunk')
    return Payload(raw)


def read_block_entities(data, budget, *, expected_item=b'minecraft:stone'):
    kind, length = data.unpack('>Bi')
    require(kind == 10 and 1 <= length <= len(CHESTS), 'unexpected test block entities')
    chests = {}
    for _ in range(length):
        fields = {}
        while tag := data.unpack('>B')[0]:
            name = field_name(data)
            require(name not in fields, 'duplicate test chest field')
            if name == b'id' and tag == 8:
                fields[name] = field_name(data)
            elif name in (b'x', b'y', b'z') and tag == 3:
                fields[name] = data.unpack('>i')[0]
            elif name == b'Items' and tag == 9:
                fields[name] = read_items(data, budget, chest=True)
            else:
                _skip_nbt_payload(data, tag, 3, budget)
        pos = tuple(fields.get(key) for key in (b'x', b'y', b'z'))
        require(pos in CHESTS and pos not in chests and fields.get(b'id') == b'minecraft:chest'
                and b'Items' in fields, 'missing or duplicate physical chest')
        stacks = chests[pos] = [0] * 27
        for slot, item in fields[b'Items'].items():
            require(0 <= slot < 27 and item.get(b'id') == expected_item
                    and 1 <= item.get(b'count', 0) <= 64, 'invalid physical chest stack')
            stacks[slot] = item[b'count']
    return chests


def saved_chests(data, players, action, *, expected_item=b'minecraft:stone'):
    require(1 <= players <= 63 and action in ROUNDS, 'unexpected chest test round')
    require(data.unpack('>B') == (10,), 'not chunk NBT')
    field_name(data)
    fields, budget = {}, [MAX_NBT_TAGS]
    while tag := data.unpack('>B')[0]:
        name = field_name(data)
        require(name not in fields, 'duplicate origin field')
        if name in (b'xPos', b'zPos') and tag == 3:
            fields[name] = data.unpack('>i')[0]
        elif name == b'block_entities' and tag == 9:
            fields[name] = read_block_entities(data, budget, expected_item=expected_item)
        else:
            _skip_nbt_payload(data, tag, 1, budget)
    data.finish()
    require(fields.get(b'xPos') == 0 and fields.get(b'zPos') == 0, 'wrong origin chunk')
    actual = fields.get(b'block_entities')
    expected = {pos: [0] * 27 for pos in CHESTS[:(players + 26) // 27]}
    if action == 'deposit':
        for i in range(players):
            expected[CHESTS[i // 27]][i % 27] = i + 1
    require(actual == expected, f'saved chest contents differ after {action}')
    return [{'pos': list(pos), 'slots': actual[pos]} for pos in expected]


def verify_region(region, folder, part, players, *, capture=False):
    """Rebuild the observed region manifest with that round's origin file."""
    local = folder / REGION
    if capture:
        with (region / REGION).open('rb') as source, local.open('xb') as destination:
            shutil.copyfileobj(source, destination)
    digest = hashlib.sha256()
    files = total = 0
    for path in sorted(f for f in region.rglob('*') if f.is_file()):
        relative = path.relative_to(region).as_posix()
        use = local if relative == REGION else path
        digest.update(relative.encode() + b'\0' + sha256_file(use).encode('ascii') + b'\n')
        files += 1
        total += use.stat().st_size
    summary = part['region_after']
    require((files, total, digest.hexdigest()) ==
            (summary['file_count'], summary['total_bytes'], summary['sha256_manifest']),
            'region snapshot does not match the post-shutdown manifest')
    chests = saved_chests(read_origin(local), players, part['action'])
    return {'action': part['action'], 'origin_sha256': sha256_file(local), 'chests': chests,
            'total_stone': sum(sum(row['slots']) for row in chests)}
