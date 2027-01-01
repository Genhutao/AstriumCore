"""Creative placement, removal and persistent inventory on a translated flat test world.

Every test account gets its own coordinate in the actual spawn chunk. Independent
host lifetimes separate the three operations. All serverbound actions are normal
PLAY packets. No command edits a world or grants equipment to the test players.
"""
import gzip
import re
import struct

from play393 import MAX_NBT_BYTES, MAX_NBT_TAGS, _skip_nbt_payload
from release_chunks import boolean, bounded, compound, require
from release_wire import list_command, offline_id, player_loaded_marker
from viaproxy import Payload, encode_varint

ROUNDS = ('place', 'break', 'check')
# Block centres lie within four and a half blocks horizontally. Keep the
# player's own column clear and use an independent coordinate for every label.
TARGETS = [(8 + x, 5, 8 + z) for _, x, z in sorted(
    (x*x + z*z, x, z) for x in range(-4, 5) for z in range(-4, 5) if 0 < x*x + z*z <= 20)]


def alternate_profiles(profiles):
    """Match each initial player to a unique release on a different protocol.

    Prefer old-to-new pairs. Reassign a previous pair when needed, e.g. for an
    odd number of releases or several patch labels with the same protocol.
    """
    n = len(profiles)
    require(1 < n <= len(TARGETS), 'need distinct releases for a protocol switch')
    owners = {}

    def match(i, visited):
        for j in sorted(range(n), key=lambda j: abs(n - 1 - i - j)):
            if j in visited or profiles[i].protocol == profiles[j].protocol:
                continue
            visited.add(j)
            if j not in owners or match(owners[j], visited):
                owners[j] = i
                return True
        return False

    for i in range(n):
        require(match(i, set()), 'cannot pair every selected release with another protocol')
    by_owner = {i: profiles[j] for j, i in owners.items()}
    return [by_owner[i] for i in range(n)]


def packed_position(protocol, point):
    x, y, z = point
    require(-(1 << 25) <= x < 1 << 25 and -(1 << 25) <= z < 1 << 25 and
            -2048 <= y < 2048, 'action outside the packed coordinate range')
    lat = (x & 0x3ffffff) << 38
    y, z = y & 4095, z & 0x3ffffff
    return struct.pack('>Q', lat | (y << 26 | z if protocol <= 404 else z << 12 | y))


def creative_stone(protocol, count):
    """Set menu slot 36 (hotbar 0) to a plain stack of stone."""
    require(1 <= count <= 64, 'invalid stack size')
    if protocol <= 401:
        item = struct.pack('>hB', 1, count) + (b'\0\0' if protocol == 340 else b'') + b'\0'
    elif protocol < 766:
        item = bytes((1, 1, count, 0))
    else:
        item = bytes((count, 1, 0, 0))
    return struct.pack('>h', 36) + item


def place_stone(protocol, point, *, hand=0):
    require(hand in (0, 1), 'invalid hand')
    x, y, z = point
    hit = packed_position(protocol, (x, y - 1, z)) + b'\1'  # face UP
    offset = struct.pack('>fff', .5, 1., .5)
    if protocol <= 404:
        return hit + bytes((hand,)) + offset
    body = bytes((hand,)) + hit + offset + b'\0'  # not inside the block
    if protocol >= 768:
        body += b'\0'  # not against the world border
    return body + (encode_varint(1) if protocol >= 759 else b'')


def break_stone(protocol, point):
    # START_DESTROY_BLOCK is an immediate break in creative mode.
    return (b'\0' + packed_position(protocol, point) + b'\1' +
            (encode_varint(1) if protocol >= 759 else b''))


def read_stack(data, protocol, budget, *, stone_variants=False):
    """Only the two plain stacks and translation metadata used by this fixture."""
    if protocol < 766:
        if protocol <= 401:
            (item,) = data.unpack('>h')
            if item == -1:
                return None
        else:
            if not boolean(data):
                return None
            item = data.varint()
        (count,) = data.unpack('>b')
        if protocol == 340:
            damage = data.unpack('>h')[0]
            if stone_variants and item == 1:
                require(0 <= damage <= 6, 'unexpected 1.12 stone variant')
                item += damage
            else:
                require(damage == 0, 'unexpected 1.12 item damage')
        compound(data, named=protocol < 764, budget=budget, nullable=True)
    else:
        count = data.varint()
        if count == 0:
            return None
        item = data.varint()
        added = bounded(data, 1, 'stack metadata count')
        require(data.varint() == 0, 'unexpected removed stack components')
        if added:
            kind = data.varint()
            if kind == 0:
                compound(data, named=False, budget=budget)
            else:
                # Bound the extra fixed data sent by this translator to 26.4.
                require(protocol == 778 and kind == 18 and data.read(3) == b'\0\0\0',
                        'unknown translated component in fixture')
    require(1 <= count <= 64 and item > 0, 'invalid inventory stack')
    return item, count


def read_menu(data, protocol, expected_menu, expected_size, *, stone_variants=False, expected_carried=None):
    menu = data.varint() if protocol >= 768 else data.unpack('>B')[0]
    require(menu == expected_menu, f'wrong menu {menu}, expected {expected_menu}')
    state = None
    if protocol >= 756:
        state = bounded(data, 32767, 'inventory state')
        size = data.varint()
    else:
        (size,) = data.unpack('>h')
    require(size == expected_size, f'wrong inventory size {size}, expected {expected_size}')
    budget = [MAX_NBT_TAGS]
    slots = [read_stack(data, protocol, budget, stone_variants=stone_variants) for _ in range(size)]
    if protocol >= 756:
        require(read_stack(data, protocol, budget) == expected_carried, 'unexpected carried item')
    data.finish()
    return state, slots


def stone_count(stack):
    if stack is None:
        return 0
    require(stack[0] == 1, 'unexpected item in a stone slot')
    return stack[1]


def read_hotbar(data, protocol, *, allow_empty=False):
    _, slots = read_menu(data, protocol, 0, 46)
    count = stone_count(slots[36])
    require(count or allow_empty, 'missing stone in initial hotbar')
    return count


class Game:
    def __init__(self, profile, index, stage):
        require(stage in ROUNDS and 0 <= index < min(63, len(TARGETS)), 'unknown gameplay test')
        self.stage = stage
        self.index = index
        self.target = TARGETS[index]
        self.profile = profile
        self.stone = 16 if profile.protocol == 340 else 1
        first, second = index + 1, (index + 23) % 63 + 1
        self.expected = {'place': 64, 'break': first, 'check': second}[stage]
        self.written = first if stage == 'place' else second
        self.started = self.updated = self.awaiting_list = False
        for name in ('CONTAINER_SET_CONTENT', 'BLOCK_UPDATE'):
            require(name in profile.cb, f'missing {name} enum')
        for name in ('SET_CREATIVE_MODE_SLOT', 'USE_ITEM_ON', 'PLAYER_ACTION'):
            require(name in profile.sb, f'missing {name} enum')

    def backend(self, log, row, player):
        return backend_result(log, row, player, self)

    def observe(self, kind, data, row):
        protocol, cb = self.profile.protocol, self.profile.cb
        if kind == cb['CONTAINER_SET_CONTENT'] and not self.started:
            count = row['hotbar_before'] = read_hotbar(data, protocol)
            require(count == self.expected, f'unexpected initial stack {count}, expected {self.expected}')
        elif kind == cb['BLOCK_UPDATE'] and self.started:
            loc = bytes(data.read(8))
            state = bounded(data, 0x7fffffff, 'block update')
            data.finish()
            if loc == packed_position(protocol, self.target):
                row.setdefault('block_updates', []).append(state)
                expected = self.stone if self.stage == 'place' else 0
                require(self.stage != 'check' and state == expected,
                        f'wrong updated block {state} at {self.target}')
                self.updated = True

    def step(self, wire, chunk, row, timestamp):
        if not self.started:
            if 'hotbar_before' not in row:
                return
            require(row['join']['game_mode'] == 1, 'creative mode required')
            require(row['position'][:3] == [8.5, 5., 8.5], 'unexpected flat-world spawn')
            state = row['block_before'] = chunk['sample_state']
            expected = self.stone if self.stage == 'break' else 0
            require(state == expected, f'wrong saved block {state} at {self.target}, expected {expected}')
            row.update(target=list(self.target), action=self.stage, index=self.index)
            self.started = True
            if self.stage != 'check':
                protocol, sb = self.profile.protocol, self.profile.sb
                wire.send(sb['SET_CREATIVE_MODE_SLOT'], creative_stone(protocol, self.written))
                row['hotbar_written'] = self.written
                if self.stage == 'place':
                    wire.send(sb['USE_ITEM_ON'], place_stone(protocol, self.target))
                else:
                    wire.send(sb['PLAYER_ACTION'], break_stone(protocol, self.target))
        if (self.updated or self.stage == 'check') and not self.awaiting_list:
            wire.send(*list_command(self.profile, timestamp))
            self.awaiting_list = True


def field_name(data):
    return bytes(data.read(data.unpack('>H')[0]))


def read_items(data, budget, *, chest=False, components=None):
    """Decode the slot, item and count of the modern saved stack list."""
    entry, count = data.unpack('>Bi')
    require(entry == 10 and (0 if chest else 1) <= count <= (27 if chest else 46),
            'invalid inventory entries')
    slots = {}
    for _ in range(count):
        item = {}
        while kind := data.unpack('>B')[0]:
            key = field_name(data)
            require(key not in item, 'duplicate saved item field')
            if key == b'Slot':
                require(kind == 1, 'invalid saved slot type')
                item[key] = data.unpack('>b')[0]
            elif key == b'id':
                require(kind == 8, 'invalid saved item name type')
                item[key] = field_name(data)
            elif key == b'count':
                require(kind == 3, 'invalid saved item count type')
                item[key] = data.unpack('>i')[0]
            elif key == b'components' and components is not None:
                require(kind == 10, 'invalid saved component map')
                item[key] = components(data)
            else:
                _skip_nbt_payload(data, kind, 5 if chest else 3, budget)
        slot = item.get(b'Slot')
        require(slot is not None and slot not in slots, 'duplicate or missing saved slot')
        slots[slot] = item
    return slots


def saved_inventory(path, *, components=None):
    """Bounded NBT read of all unique slots in the saved player's Inventory."""
    with gzip.open(path, 'rb') as stream:
        raw = stream.read(MAX_NBT_BYTES + 1)
    require(len(raw) <= MAX_NBT_BYTES, 'oversize player file')
    data = Payload(raw)
    require(data.unpack('>B') == (10,), 'not player NBT')
    field_name(data)
    seen, slots, budget = False, {}, [MAX_NBT_TAGS]
    while tag := data.unpack('>B')[0]:
        if field_name(data) != b'Inventory':
            _skip_nbt_payload(data, tag, 1, budget)
            continue
        require(not seen and tag == 9, 'duplicate or invalid root inventory')
        seen = True
        slots = read_items(data, budget, components=components)
    data.finish()
    require(seen, 'missing saved inventory')
    return slots


def saved_hotbar(path, *, allow_empty=False, expected_item=b'minecraft:stone'):
    slots = saved_inventory(path)
    if allow_empty and 0 not in slots:
        return 0
    require(0 in slots and slots[0].get(b'id') == expected_item, f'missing saved hotbar {expected_item!r}')
    count = slots[0].get(b'count', 0)
    require(1 <= count <= 64, 'invalid saved hotbar count')
    return count


def connection_id(log, row):
    # The demo's Java logger can interleave this exact notification within
    # a native log line. Retain the complete raw file and check the entire
    # registration record after removing only this player's notification.
    log = log.replace(f'[demo] join player={row["username"]} event=PlayerJoinEvent\n', '')
    name = re.escape(row['username'])
    ids = re.findall(r'\[net\] play conn=(\d+) player registry: entity_id=\d+ name="' +
                     name + r'" onJoin=registered', log)
    require(len(ids) == 1, f'expected one session for {name}, got {ids}')
    return ids[0]


def registered_session(log, row):
    conn = connection_id(log, row)
    name = row['username']
    summary = next((line for line in log.splitlines()
                    if line.startswith(f'[net] conn={conn} play stats:')), '')
    require(player_loaded_marker(row) in summary and 'commands=1 executed=1' in summary,
            f'backend did not finish play for {name}')
    kept = re.search(r'keepalive sent=(\d+) answered=(\d+) pending=0', summary)
    require(kept and int(kept[1]) == int(kept[2]) == len(row['keepalive_ids']) >= 1,
            f'backend keepalive mismatch for {name}')
    require(row['teleport_ids'] and re.search(
        r'\[net\] play conn=' + conn + r' Accept Teleportation\(0x0\) teleport_id=\d+ ok ', log),
        f'backend did not confirm initial teleport for {name}')
    require(row['unique_chunks'] >= 9, 'incomplete gameplay terrain')
    require(row['uuid'] == str(offline_id(row['username'])) and
            f'[net] playerdata conn={conn} save uuid={row["uuid"]} name="{row["username"]}"' in log,
            'backend player identity or save mismatch')
    return conn, summary


def backend_result(log, row, player, game):
    conn, summary = registered_session(log, row)
    name = row['username']
    for action in ('place', 'break'):
        amount = int(game.stage == action)
        require(f'{action} packets={amount} applied={amount} rejected=0' in summary,
                f'wrong backend {action} stats for {name}')
    if game.stage != 'check':
        require(re.search(r'\[net\] play conn=' + conn +
                          r' Set Creative Mode Slot\(0x37\) entity_id=\d+ slot=36 \(menu\) count=' +
                          str(game.written) + r' itemId=1 -> applied', log),
                f'no backend creative inventory update for {name}')
    saved = saved_hotbar(player)
    require(saved == game.written, f'saved stack {saved} != {game.written}')
    return {'connection': int(conn), 'saved_stone': saved,
            'placed': game.stage == 'place', 'broken': game.stage == 'break'}
