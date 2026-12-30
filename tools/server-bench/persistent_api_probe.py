"""Verify named world plugin data, field ownership, rollback and cold recovery."""
from __future__ import annotations

import gzip
import json
from pathlib import Path
import re
import time
import uuid

import functional_probe as fp
from biome_storage_probe import compound, integer, tag, text
from chunk_api_probe import WORLDS
from managed_dimension_probe import check
from paper_probe_host import arguments, command, compile_plugin, server, stage
from worldgen_probe import leveldat_raw, nbt_decode

ADMIN = 'DataReader'
GUEST = 'DataGuest'
BROKEN = 'DataBroken'
KEYS = ('BukkitValues', 'AstriumNetherBukkitValues', 'AstriumEndBukkitValues')
EXTRA = tag(8, 'plugin_unknown', text('retained'))
BASE = integer('other:prior', 391)


def request(bot, target, action):
    name = target + ' ' + action
    reply = command(bot, '/dataprobe ' + name, 'DATA ' + name + ' ok', timeout=30)
    count = int(check(re.search(rb' ok (\d+)', reply), 'no assertion count', reply)[1])
    check(count > 0, 'empty check', name)
    print('PASS', name, count, flush=True)
    return count


def validate(world, saved):
    data = nbt_decode(leveldat_raw(world))['Data']
    check(data['plugin_unknown'] == 'retained', 'unrelated field')
    for i, key in enumerate(KEYS):
        expected = {'other:prior': 391} if i == 0 else {}
        if i in saved:
            expected.update({'probe:label': WORLDS[i], 'probe:bytes': bytes((1, 243, 22)),
                             'probe:nested': {'probe:list': [12345, -(1 << 63)]}})
        check(data.get(key, {}) == expected, 'level.dat mismatch', key, data.get(key))
        check(expected or key not in data, 'empty compound left behind', key)
    print('PASS disk', sorted(saved), flush=True)


def player_file(out, name):
    return out / 'world/playerdata' / (str(uuid.UUID(bytes=fp.offline_uuid(name))) + '.dat')


def profile(out, name):
    return nbt_decode(gzip.decompress(player_file(out, name).read_bytes()))


def wait_saved(out, name, leaves=1):
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        # The session flush precedes deregistration. Waiting for the file alone
        # can still observe a live player on the same server tick.
        marker = ('unregister player "' + name + '"').encode()
        if player_file(out, name).is_file() and (out / 'write.log').read_bytes().count(marker) >= leaves:
            if profile(out, name).get('BukkitValues', {}).get('probe:exit') == 1:
                return
        time.sleep(.05)
    raise AssertionError(('player not saved', name))


def validate_players(out, saved):
    for name in (ADMIN, GUEST):
        root = profile(out, name)
        expected = {'other:prior': 391} if name == ADMIN else {}
        if saved:
            expected.update({'probe:label': name, 'probe:exit': 1, 'probe:bytes': bytes((1, 243, 22)),
                             'probe:nested': {'probe:list': [12345, -(1 << 63)]}})
        check(root.get('BukkitValues', {}) == expected, 'player mismatch', name, root.get('BukkitValues'))
        check(expected or 'BukkitValues' not in root, 'empty player compound')
        if name == ADMIN:
            check(root['plugin_unknown'] == 'retained', 'player field')
    check(profile(out, BROKEN).get('BukkitValues') == 891, 'wrong type not preserved')
    print('PASS player files', saved, flush=True)


def main():
    parser = arguments(__doc__)
    parser.add_argument('--reconnects', type=int, default=3)
    args = parser.parse_args()
    if not 1 <= args.reconnects <= 256:
        parser.error('--reconnects must be between 1 and 256')
    out = stage(args, 'persistent', ADMIN)
    compile_plugin(out, Path(__file__).parent / 'persistent-api-plugin', 'DataProbe')
    world = out / 'world'
    path = world / 'level.dat'
    raw = leveldat_raw(world)
    start = b'\x0a\x00\x04Data'
    check(raw.count(start) == 1, 'ambiguous Data root')
    first = compound(KEYS[0], BASE)
    check(first not in raw, 'fixture collision')
    malformed = integer(KEYS[1], 7)
    path.write_bytes(gzip.compress(raw.replace(start, start + EXTRA + first + malformed)))
    with server(out, args, 'bad', ADMIN) as (bot, _):
        fp.wait_initial_sync(bot)
        count = request(bot, WORLDS[1], 'invalid')
        count += request(bot, WORLDS[0], 'empty')
    raw = leveldat_raw(world)
    check(malformed in raw, 'wrong type overwritten')
    path.write_bytes(gzip.compress(raw.replace(malformed, b'')))
    baseline = gzip.decompress(player_file(out, ADMIN).read_bytes())
    check(baseline.endswith(b'\x00') and 'BukkitValues' not in nbt_decode(baseline), 'invalid new profile')
    player_file(out, ADMIN).write_bytes(gzip.compress(baseline[:-1] + EXTRA + first + baseline[-1:]))
    player_file(out, BROKEN).write_bytes(gzip.compress(compound('', integer(KEYS[0], 891))))
    with server(out, args, 'write', ADMIN) as (bot, join):
        fp.wait_initial_sync(bot)
        guest = join(GUEST)
        fp.wait_initial_sync(guest)
        count += request(bot, ADMIN, 'write')
        count += request(bot, GUEST, 'write')
        for leaves in range(1, args.reconnects + 1):
            guest.close()
            wait_saved(out, GUEST, leaves)
            count += request(bot, GUEST, 'offline')
            guest = join(GUEST)
            fp.wait_initial_sync(guest)
            # Both the reconnecting player and a peer can be the first
            # sender. Do not sleep or retry around the lifecycle assertion.
            count += request(bot if leaves % 2 else guest, GUEST, 'read')
        broken = join(BROKEN)
        fp.wait_initial_sync(broken)
        count += request(bot, BROKEN, 'invalid')
        for w in WORLDS:
            count += request(bot, w, 'init')
        validate(world, set())
        count += request(bot, WORLDS[1], 'save')
        validate(world, {1})
        # Simulate another writer. A failed save must keep both the pending
        # plugin values and the foreign payload until the conflict is resolved.
        raw = leveldat_raw(world)
        check(raw.count(first) == 1, 'initial owner missing')
        foreign = compound(KEYS[0], BASE + integer('other:later', 52))
        modified = gzip.compress(raw.replace(first, foreign))
        path.write_bytes(modified)
        count += request(bot, WORLDS[0], 'conflict')
        check(path.read_bytes() == modified, 'conflicting save modified file')
        path.write_bytes(gzip.compress(raw))
        count += request(bot, WORLDS[0], 'save')
        validate(world, {0, 1})
        check(gzip.decompress(path.with_suffix('.dat.bak').read_bytes()) == raw, 'wrong backup')
        for w in WORLDS:
            count += request(bot, w, 'read')
    validate(world, {0, 1, 2})
    validate_players(out, True)
    with server(out, args, 'clear', ADMIN) as (bot, join):
        fp.wait_initial_sync(bot)
        fp.wait_initial_sync(join(GUEST))
        for user in (ADMIN, GUEST):
            count += request(bot, user, 'read')
            count += request(bot, user, 'remove')
        for i, name in enumerate(WORLDS):
            count += request(bot, name, 'clear')
            validate(world, set(range(i + 1, 3)))
    validate(world, set())
    validate_players(out, False)
    with server(out, args, 'reload', ADMIN) as (bot, join):
        fp.wait_initial_sync(bot)
        fp.wait_initial_sync(join(GUEST))
        for user in (ADMIN, GUEST):
            count += request(bot, user, 'clean')
        for w in WORLDS:
            count += request(bot, w, 'empty')
    result = {'pass': True, 'checks': count, 'reconnects': args.reconnects}
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', result, out / 'result.json')


if __name__ == '__main__':
    main()
