"""Exercise Bukkit player saves, synchronous reload and disconnect conflict handling."""
import gzip
import json
import os
from pathlib import Path

import functional_probe as fp
from biome_storage_probe import integer
from managed_dimension_probe import check, travel
from dimension_probe import parse_join_dim, parse_sync_pos
from biome_storage_probe import compound, tag, text
from paper_probe_host import arguments, command, compile_plugin, server, stage
from persistent_api_probe import player_file, profile, request

ADMIN = 'DataSave'
GUEST = 'DataPeer'


def label(out, player):
    return profile(out, player)['BukkitValues']['probe:label']


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'checkpoint', ADMIN)
    compile_plugin(out, Path(__file__).parent / 'persistent-api-plugin', 'DataProbe')
    path = player_file(out, ADMIN)
    with server(out, args, 'checkpoint', ADMIN) as (bot, join):
        fp.wait_initial_sync(bot)
        fp.wait_initial_sync(join(GUEST))
        check(not path.exists(), 'unexpected first save')
        count = request(bot, ADMIN, 'new')
        first = profile(out, ADMIN)
        check(first['SelectedItemSlot'] == 4 and len(first['Inventory']) == 2, 'held/inventory', first)
        check(first['XpTotal'] == 71 and first['XpP'] == .25, 'xp')
        check(first['Health'] == 16 and first['foodLevel'] == 15, 'stats')
        check(label(out, ADMIN) == ADMIN, 'initial label')
        check(not player_file(out, GUEST).exists(), 'cross-save')
        # A checkpoint must not seal the session's recipe book.
        command(bot, '/recipe give DataSave minecraft:melon', 'Unlocked 1 recipe(s) for DataSave')
        start = len(bot.packets)
        count += request(bot, ADMIN, 'restore')
        for packet_id in (0x46, 0x65, 0x66, 0x67, 0x12, 0x48):
            check(bot.wait_packet(lambda p: p[0] == packet_id, start=start, timeout=10),
                  'no sync packet', hex(packet_id))
        command(bot, '/recipe give DataSave minecraft:melon', 'Unlocked 1 recipe(s) for DataSave')
        original = path.read_bytes()
        raw = gzip.decompress(original)
        path.write_bytes(original[:17])
        count += request(bot, ADMIN, 'corrupt')
        check(path.read_bytes() == original[:17], 'corruption overwritten')
        foreign = integer('external_marker', 36)
        check(raw.count(b'probe:label' + b'\x00\x08DataSave') == 1, 'bad initial tag')
        external = raw.replace(b'probe:label\x00\x08DataSave', b'probe:label\x00\x08External')
        path.write_bytes(gzip.compress(external[:-1] + foreign + b'\x00'))
        count += request(bot, ADMIN, 'conflict')
        check(label(out, ADMIN) == 'External', 'external data lost')
        count += request(bot, ADMIN, 'external')
        check(label(out, ADMIN) == ADMIN and profile(out, ADMIN)['external_marker'] == 36, 'accepted file')
        count += request(bot, GUEST, 'write')
        count += request(bot, ADMIN, 'all')
        check(label(out, ADMIN) == 'savePlayers' and label(out, GUEST) == GUEST, 'savePlayers')
        count += request(bot, ADMIN, 'write')
        command(bot, '/recipe give DataSave minecraft:melon', 'Unlocked 1 recipe(s) for DataSave')
        command(bot, '/save-all flush', 'Saved the game', timeout=30)
        check(label(out, ADMIN) == ADMIN, 'save-all')
        check('minecraft:melon' in profile(out, ADMIN)['recipeBook']['recipes'], 'saved book')
        check(first['bukkit']['firstPlayed'] == profile(out, ADMIN)['bukkit']['firstPlayed'], 'lost first login')
        count += request(bot, GUEST, 'back')
    check(profile(out, ADMIN)['external_marker'] == 36, 'lost marker on shutdown')
    check(profile(out, GUEST)['BukkitValues'] == {'probe:exit': 1}, 'reverted player')
    with server(out, args, 'cold', ADMIN) as (bot, join):
        fp.wait_initial_sync(bot)
        count += request(bot, ADMIN, 'verify')
        command(bot, '/recipe take DataSave minecraft:melon', 'Took 1 recipe(s) from DataSave')
        count += request(bot, ADMIN, 'back')
        fp.wait_initial_sync(join(GUEST))
        # A valid edit outside the server must survive both a failed manual
        # checkpoint and final disconnect, even with unchanged file timestamps.
        guest_file = player_file(out, GUEST)
        mtime = guest_file.stat().st_mtime_ns
        guest_data = gzip.decompress(guest_file.read_bytes())
        other = gzip.compress(guest_data[:-1] + integer('external_exit', 177) + b'\x00')
        guest_file.write_bytes(other)
        os.utime(guest_file, ns=(mtime, mtime))
        command(bot, '/save-all', 'Player save failed', timeout=30)
        check(guest_file.read_bytes() == other, 'save-all clobbered a foreign file')
    check(guest_file.read_bytes() == other, 'shutdown clobbered a foreign file')
    final = profile(out, ADMIN)
    check('BukkitValues' not in final and not final['Inventory'], 'reverted values/inventory')
    check('LastDeathLocation' not in final and 'respawn' not in final, 'stale points')
    check('minecraft:melon' not in final['recipeBook']['recipes'], 'stale recipe')
    check(final['external_marker'] == 36, 'unknown tag')
    # The player has an existing file. Exercise variable-length Dimension
    # replacements in both directions and observe the next Join Game / position.
    with server(out, args, 'travel', ADMIN) as (bot, _):
        fp.wait_initial_sync(bot)
        travel(bot, 1)
        command(bot, '/save-all', 'Saved the game', timeout=30)
        root = profile(out, ADMIN)
        check(root['Dimension'] == 'minecraft:the_nether', 'stale saved Nether', root['Dimension'])
        check(root['Pos'] == [4.5, 221.0, 4.5] and root['external_marker'] == 36, 'wrong Nether position')
        travel(bot, 2, 7.5)
    check(profile(out, ADMIN)['Dimension'] == 'minecraft:the_end', 'lost on quit')
    with server(out, args, 'end', ADMIN) as (bot, join):
        fp.wait_initial_sync(bot)
        game = check(bot.wait_packet(lambda p: p[0] == 0x30), 'no Join Game')
        check(parse_join_dim(game[1]) == (2, 'minecraft:the_end'), 'wrong world after reboot')
        pos = check(bot.wait_packet(lambda p: p[0] == 0x46), 'no position')
        check(parse_sync_pos(pos[1])[1:] == (7.5, 221.0, 4.5), 'wrong End position')
        command(bot, '/execute in minecraft:overworld run tp @s 8.5 222 3.5', 'Teleported')
        command(bot, '/execute if dimension minecraft:overworld', 'Test passed')
        # A sparse imported file can lack position, game mode and login times.
        legacy = 'DataLegacy'
        old = compound('bukkit', tag(8, 'lastKnownName', text('Old')) + integer('foreign', 62))
        paper = compound('Paper', integer('foreign', 61))
        player_file(out, legacy).write_bytes(gzip.compress(compound('', old + paper + foreign)))
        fp.wait_initial_sync(join(legacy))
        command(bot, '/save-all', 'Saved the game', timeout=30)
        migrated = profile(out, legacy)
        check(migrated['bukkit']['lastKnownName'] == legacy and migrated['bukkit']['firstPlayed'] > 0,
              'wrong legacy name/timestamps')
        check(migrated['bukkit']['foreign'] == 62 and migrated['Paper']['foreign'] == 61 and
              migrated['Paper']['LastLogin'] > 0 and migrated['external_marker'] == 36, 'nested foreign tags')
        check('Pos' in migrated and 'playerGameType' in migrated and
              migrated['Dimension'] == 'minecraft:overworld', 'sparse profile')
    check(profile(out, ADMIN)['Dimension'] == 'minecraft:overworld', 'lost Overworld')
    result = {'pass': True, 'checks': count, 'packets': 6, 'worlds': 3}
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', result)


if __name__ == '__main__':
    main()
