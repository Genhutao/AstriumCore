"""Exercise a real player's Paper portal cooldown, isolated storage, reconnect and stale references."""
from __future__ import annotations

import gzip
import json
from pathlib import Path
import time

import functional_probe as fp
from biome_storage_probe import integer, tag, text
from dragon_battle_probe import check
from paper_probe_host import arguments, command, compile_plugin, server, stage
from persistent_api_probe import player_file, profile

ADMIN, TARGET, OTHER = 'TimerObserver', 'TimerTarget', 'TimerOther'
MAX_INT = (1 << 31) - 1
INITIAL = 12409
EXTRA = 'prior-plugin-field'


def probe(admin, op):
    data = command(admin, '/pairprobe ' + op, 'PT ').decode('utf8', 'replace')
    row = dict(entry.split('=', 1) for entry in data.split('PT ', 1)[1].split(' end', 1)[0].split())
    check(row['errors'] == '-', 'cooldown plugin', op, row)
    return row


def read(admin, player=TARGET, ticks=None, verb='cooldown'):
    suffix = '' if ticks is None else ' ' + str(ticks)
    row = probe(admin, f'{verb} {player}' + suffix)
    check(row['online'] == 'true', 'detached target', row)
    now, remaining = int(row['now']), int(row['cooldown'])
    if ticks is not None and verb != 'stale':
        check(remaining == max(0, ticks), 'wrong value immediately after set', ticks, row)
    return now, remaining


def countdown(before, after):
    elapsed = after[0] - before[0]
    expected = max(0, before[1] - elapsed)
    check(elapsed >= 0 and abs(after[1] - expected) <= 1, 'wrong tick rate', before, after, expected)


def packet_timer(bot, *, respawn=None):
    """Protocol 774 emits the cooldown before sea level and after an optional death position."""
    pid = 0x30 if respawn is None else 0x50
    packet = bot.wait_packet(lambda pkt: pkt[0] == pid, start=respawn or 0, timeout=12)
    check(packet is not None, 'missing spawn info', pid, bot.name)
    body = packet[1]

    def skip_string(pos):
        size, pos = fp.read_vi(body, pos)
        return pos + size

    pos = 0
    if respawn is None:
        dimensions, pos = fp.read_vi(body, 5)
        for _ in range(dimensions):
            pos = skip_string(pos)
        for _ in range(3):
            _, pos = fp.read_vi(body, pos)
        pos += 3
    _, pos = fp.read_vi(body, pos)
    pos = skip_string(pos) + 12
    death = body[pos]
    check(death in (0, 1), 'malformed death location', body)
    pos = skip_string(pos + 1) + 8 if death else pos + 1
    remaining, pos = fp.read_vi(body, pos)
    _, pos = fp.read_vi(body, pos)
    check(0 <= remaining <= MAX_INT and pos + 1 == len(body), 'malformed spawn info', body)
    return remaining


def saved(out, player, count=None):
    root = profile(out, player)
    raw = gzip.decompress(player_file(out, player).read_bytes())
    value = root.get('PortalCooldown', 0)
    check(0 <= value <= MAX_INT and ('PortalCooldown' not in root or
          raw.count(integer('PortalCooldown', value)) == 1), 'expected a root TAG_Int', player, value)
    if player == TARGET:
        check(root.get('opaque_timer') == EXTRA, 'lost unknown player field', root.keys())
    if count is not None:
        items = [(stack['id'], stack['count']) for stack in root['Inventory'] if stack['Slot'] == 8]
        check(items == [('minecraft:amethyst_shard', count)], 'inventory/cooldown snapshot mismatch', items, count)
    return value


def leave(admin, bot):
    bot.close()
    # Do not poll /list or sleep before flushing. This intentionally interleaves
    # the global checkpoint with the departing player's last write.
    command(admin, '/save-all flush', 'Saved the game', timeout=30)
    until = time.monotonic() + 15
    while True:
        row = probe(admin, 'read')
        if row['retained'] == row['online'] == 'false':
            return int(row['now'])
        check(time.monotonic() < until, 'disconnect incomplete', row)
        time.sleep(.05)


def seeded(out):
    fp.prepare_survival_target(out / 'world', TARGET, (.5, -59., .5))
    path = player_file(out, TARGET)
    source = gzip.decompress(path.read_bytes())
    check(source[-1] == 0 and b'PortalCooldown' not in source, 'unexpected seed')
    path.write_bytes(gzip.compress(source[:-1] + integer('PortalCooldown', INITIAL) +
                                   tag(8, 'opaque_timer', text(EXTRA)) + bytes(1)))


def run(args):
    out = stage(args, 'portal-cooldown', ADMIN)
    compile_plugin(out, Path(__file__).with_name('portal-travel-plugin'), 'PortalTravelProbe')
    seeded(out)
    rows = {}
    with server(out, args, 'portal-cooldown', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        other = join(OTHER)
        fp.wait_initial_sync(other)
        bot = join(TARGET)
        fp.wait_initial_sync(bot)
        probe(admin, 'watch ' + TARGET)
        initial = read(admin)
        check(packet_timer(bot) == INITIAL, 'wrong Join Game timer', INITIAL)
        check(packet_timer(admin) == packet_timer(other) == 0, 'new players had a timer')
        check(0 < initial[1] <= INITIAL and INITIAL - initial[1] <= initial[0] + 1, 'load remaining ticks', initial)
        check(read(admin, OTHER)[1] == read(admin, ADMIN)[1] == 0, 'players shared initial state')
        high = read(admin, TARGET, MAX_INT)
        read(admin, OTHER, 50000)
        time.sleep(.3)
        down = read(admin)
        countdown(high, down)
        check(down[1] < high[1] and 49000 < read(admin, OTHER)[1] <= 50000, 'overflow or wrong player', down)
        read(admin, TARGET, 0)
        read(admin, TARGET, -1)
        read(admin, TARGET, -2147483648)
        short = read(admin, TARGET, 8)
        deadline = time.monotonic() + 6
        while True:
            time.sleep(.07)
            after = read(admin)
            countdown(short, after)
            if after[1] == 0:
                break
            check(time.monotonic() < deadline, 'never expired', after)
        rows['api'] = dict(initial=initial, high=high, remaining=down, expired=after)
        print('PASS loaded TAG_Int, independent clocks, signed boundary and expiration', flush=True)
        for mode in ('creative', 'spectator', 'survival'):
            command(admin, f'/gamemode {mode} {TARGET}', mode.capitalize())
            before = read(admin, TARGET, 160)
            time.sleep(.35)
            after = read(admin)
            countdown(before, after)
            check(0 < after[1] < before[1], 'stopped countdown', mode, before, after)
            rows[mode] = dict(set=before, after=after)
            print('PASS', mode, 'countdown', before, after, flush=True)
        # A forced teleport emits Respawn but never passes through a portal.
        # Preserve another player's positive timer, even with a cold destination.
        command(admin, f'/gamemode creative {OTHER}', 'Creative')
        before = read(admin, OTHER)
        start = len(other.packets)
        command(admin, f'/execute in minecraft:the_nether run tp {OTHER} 0.5 91 0.5', 'Teleported')
        wire = packet_timer(other, respawn=start)
        check(other.wait_packet(lambda p: p[0] == 0x46, timeout=10, start=start), 'no arrival')
        after = read(admin, OTHER)
        # The destination chunk transfer is not a playing session. The timer
        # pauses while pending and resumes after the client is ready.
        check(after[1] <= wire <= before[1] and before[1] - after[1] <= after[0] - before[0] + 1,
              'wrong Respawn timer', before, wire, after)
        deadline = time.monotonic() + 10
        active = after
        while active[1] == after[1]:
            check(time.monotonic() < deadline, 'destination timer never resumed', after)
            time.sleep(.15)
            active = read(admin, OTHER)
        check(0 < after[1] - active[1] <= active[0] - after[0] + 1, 'timer reset on transfer', active, after)
        time.sleep(.3)
        countdown(active, read(admin, OTHER))
        rows['respawn'] = dict(before=before, wire=wire, after=after, active=active)
        print('PASS dimension transfer timer', wire, flush=True)
        for cycle in range(args.reconnects):
            count = cycle + 12
            command(admin, f'/item replace entity {TARGET} hotbar.8 with amethyst_shard {count}', 'Replaced')
            before = read(admin, TARGET, 25000 + 500 * cycle, 'retain')
            off_tick = leave(admin, bot)
            disk = saved(out, TARGET, count)
            check(0 <= before[1] - disk <= off_tick - before[0] + 1, 'wrong disconnect timer', before, disk)
            last = int(probe(admin, 'read')['now'])
            deadline = time.monotonic() + 8
            while int(probe(admin, 'read')['now']) - last < 8:
                check(time.monotonic() < deadline, 'server did not advance while player was offline')
                time.sleep(.12)
            check(saved(out, TARGET, count) == disk, 'offline clock advanced')
            at_login = int(probe(admin, 'read')['now'])
            bot = join(TARGET)
            fp.wait_initial_sync(bot)
            resumed = read(admin)
            check(packet_timer(bot) == disk, 'Join Game timer mismatch', disk, packet_timer(bot))
            check(0 <= disk - resumed[1] <= resumed[0] - at_login + 1, 'offline ticks deducted', disk, resumed)
            stale = read(admin, TARGET, 1, 'stale')
            countdown(resumed, stale)
            check(stale[1] > 1, 'stale handle overwrote new player', stale)
            rows['rejoin-' + str(cycle)] = dict(set=before, disk=disk, resumed=resumed, stale=stale)
            print('PASS rejoin', cycle, 'checkpoint', disk, 'old reference isolated', flush=True)
        # Save an active timer and a cleared one in the same checkpoint.
        last_set = read(admin, TARGET, MAX_INT)
        read(admin, OTHER, 0)
        command(admin, '/save-all flush', 'Saved the game', timeout=30)
        countdown(last_set, read(admin))
        check(saved(out, OTHER) == 0, 'expired timer restored')
        saved(out, TARGET, count)
    disk = saved(out, TARGET, count)
    check(0 < disk <= MAX_INT and saved(out, OTHER) == 0, 'shutdown save')
    with server(out, args, 'portal-cooldown-resume', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        # Invert arrival order so network IDs cannot substitute for player UUIDs.
        bot = join(TARGET)
        fp.wait_initial_sync(bot)
        resumed = read(admin)
        check(packet_timer(bot) == disk, 'restart Join Game timer mismatch', disk, packet_timer(bot))
        check(0 <= disk - resumed[1] <= resumed[0] + 1, 'restart changed remaining ticks', disk, resumed)
        other = join(OTHER)
        fp.wait_initial_sync(other)
        check(read(admin, OTHER)[1] == 0, 'freshly cleared timer reassigned')
        countdown(resumed, read(admin))
        read(admin, TARGET, 0)
        rows['restart'] = dict(saved=disk, resumed=resumed)
    check(saved(out, TARGET, count) == 0, 'stale cooldown survived an explicit reset')
    (out / 'result.json').write_text(json.dumps(rows, indent=2) + chr(10), encoding='utf8')
    print(f'PASS {len(rows)} portal cooldown cases', out / 'result.json', flush=True)
    return rows


if __name__ == '__main__':
    parser = arguments(__doc__)
    parser.add_argument('--reconnects', type=int, choices=range(1, 25), default=4)
    run(parser.parse_args())
