"""Protocol 774: refund a vetoed block placement exactly once, independently of later writes."""
from __future__ import annotations

import json
from pathlib import Path
import struct
import time

import functional_probe as fp
from command_probe import decode_block_updates, wait_until
from dragon_battle_probe import check
from enchanting_probe import click_raw
from grindstone_probe import EMPTY, content
from harvest_probe import _collect_drops
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from placement_support_probe import hand_updates
from persistent_api_probe import profile

ADMIN, RUNNER = 'ReceiptReader', 'ReceiptRunner'
FLOOR, SITE = (23, 89, -43), (23, 90, -43)
TABLE_ID, TABLE_STATE = 332, 5109
BREAKS = ('slowcancel', 'suppressrepeat', 'suppressedrestore')
STORE_FAILURES = ('tagstore', 'plainstore')
LEAVE = ('tagquit', 'tagquitaccepted')
CREATIVE = ('creative', 'creativecancel', 'tagcreative', 'tagcreativecancel')
PAYLOAD = ('tagged', 'tagmerge', 'tagaccept', 'tagreplace', 'tagfull', 'tagshift',
           'plainfull', 'tagdrop', 'offcancel')
MODES = ('air', 'previous', 'later', 'grass', 'interact', 'cancel', 'both', 'mixed', 'retry',
         'menu', 'invalidated', 'breakveto', 'mirror', 'mirrorcancel', 'canbuild', 'quantity', 'menurefund',
         'queued', 'queuedcancel') + (
             PAYLOAD + CREATIVE + BREAKS + LEAVE + STORE_FAILURES)


def report(admin, args='read'):
    raw = command(admin, '/receiptprobe ' + args, 'REC ').decode('utf8', 'replace')
    row = dict(field.split('=', 1) for field in raw.split('REC ', 1)[1].split(' end', 1)[0].split())
    check(row['errors'] == '-', 'plugin', args, row)
    return {k: int(v) if v.isdigit() else v for k, v in row.items()}


def select(bot, slot):
    bot.send(0x34, struct.pack('>h', slot))
    command(bot, '/list', ADMIN)


def ack(bot, start, seq):
    packet = bot.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq, start=start, timeout=6)
    check(packet, 'missing block acknowledgment', seq, bot.error)


def check_states(players, starts, state):
    snapshots = []
    for bot, offset in zip(players, starts, strict=True):
        check(wait_until(lambda: decode_block_updates(bot.packets, offset).get(SITE) == state, 5),
              'wrong final block packet', bot.name, state, decode_block_updates(bot.packets, offset).get(SITE))
        snapshots.append(decode_block_updates(bot.packets, offset)[SITE])
    return snapshots


def verify(admin, bot, start, counts, *, expected, quiet=4):
    deadline = time.monotonic() + 8
    while True:
        row = report(admin)
        packets = [(amount, item) for amount, item, _ in hand_updates(bot, start, 8)]
        needed = [(count, TABLE_ID if count else -1) for count in counts]
        check(packets == needed[:len(packets)], 'wrong debit/refund sequence', row, packets, needed)
        if packets == needed and row['now'] - row['last'] >= quiet and all(
                row[key] == value for key, value in expected.items()):
            return row
        check(time.monotonic() < deadline, 'unsettled inventory or block', row, packets, expected)
        time.sleep(.06)


def invalidated(admin, bot, window, start):
    """Keep one item in the table and four on its cursor when the block vanishes."""
    stone = fp.item_id('COBBLESTONE')

    def snapshot(mark, current=window):
        packet = bot.wait_packet(lambda p: p[0] == 0x12 and fp.read_vi(p[1])[0] == current,
                                 timeout=8, start=mark)
        check(packet, 'missing menu inventory', current)
        _, state, slots, cursor = content(packet[1])
        check(len(slots) == 46, 'wrong crafting size', len(slots))
        return state, slots, cursor

    state, slots, cursor = snapshot(start)
    check(slots[10] == (5, stone, {}) and cursor == EMPTY, 'initial inventory', slots[10], cursor)
    mark = len(bot.packets)
    click_raw(bot, window, state, 10)
    state, slots, cursor = snapshot(mark)
    check(slots[10] == EMPTY and cursor == (5, stone, {}), 'pickup', slots[10], cursor)
    mark = len(bot.packets)
    click_raw(bot, window, state, 1, 1)
    state, slots, cursor = snapshot(mark)
    check(slots[1] == (1, stone, {}) and cursor == (4, stone, {}), 'grid split', slots[1], cursor)
    mark = len(bot.packets)
    report(admin, 'invalidate')
    check(bot.wait_packet(lambda p: p[0] == 0x11 and bytes(p[1]) == fp.vi(window),
                          timeout=8, start=mark), 'open crafting window was not invalidated')
    _, slots, cursor = snapshot(mark, 0)
    quantity = sum(count for count, item, _ in slots if item == stone)
    check(quantity == 5 and cursor == EMPTY, 'lost or duplicated supplies', quantity, cursor)
    # A late click from the invalidated window must not act on player inventory.
    click_raw(bot, window, state, 1)
    command(bot, '/list', ADMIN)
    check(report(admin)['supplies'] == 5, 'late click mutated returned items')


def payload_trial(admin, bot, mode, seq):
    select(bot, 8)
    initial = 3 if mode == 'tagmerge' else 1
    before = report(admin, f'arm {mode} {initial}')
    check(before['held'] == 8 and before['total'] == initial and before['block'] == 'AIR', mode, before)
    check(before['marked'] == (0 if mode == 'plainfull' else initial), mode, before)
    command(bot, '/list', ADMIN)
    players = admin, bot
    mark = tuple(len(player.packets) for player in players)
    if mode == 'offcancel':
        bot.send(0x3f, fp.vi(1) + struct.pack('>q', fp.pack_block_pos(*FLOOR)) + fp.vi(1) +
                 struct.pack('>fff', .5, 1, .5) + bytes(2) + fp.vi(seq))
    else:
        bot.use_item_on(*FLOOR, 1, seq)
    ack(bot, mark[1], seq)
    if mode != 'offcancel':
        check_states(players, mark, 0)
    else:
        check_states((bot,), (mark[1],), 0)
    accepted = mode == 'tagaccept'
    wanted = dict(interact=1, place=1, veto=int(not accepted), restored=int(accepted),
                  block='AIR', total=initial, marked=initial, count=initial, marker='debited', held=8,
                  overflow=0, dropped=0)
    wanted.update({
        'tagaccept': dict(total=0, marked=0, count=0, marker='-'),
        'tagreplace': dict(total=2, marked=1, marker='different', overflow=1),
        'tagfull': dict(total=65, marked=65, count=64, overflow=1),
        'tagshift': dict(held=7),
        'plainfull': dict(total=65, marked=0, count=64, marker='-', overflow=1),
        'tagdrop': dict(total=0, marked=0, count=64, marker='-', dropped=1),
        'offcancel': dict(count=3, marker='-'),
    }.get(mode, {}))

    def settled():
        deadline = time.monotonic() + 8
        while True:
            row = report(admin)
            if row['now'] - row['last'] >= 4 and all(row[k] == v for k, v in wanted.items()):
                return row
            check(time.monotonic() < deadline, 'incorrect component refund', mode, row, wanted)
            time.sleep(.06)

    trace = [settled()]
    frames = hand_updates(bot, mark[1], 8)
    if mode in ('tagged', 'tagmerge', 'tagaccept'):
        counts = [initial - 1] + ([] if accepted else [initial])
        check([amount for amount, _, _ in frames] == counts, 'unexpected debit count', mode, frames)
        for amount, item, data in frames:
            if amount:
                check(item == TABLE_ID and b'receipt:marker' in data and b'debited' in data,
                      'missing wire components', mode, item, data)
    if mode in ('tagreplace', 'tagfull', 'plainfull', 'tagdrop', 'tagshift'):
        # A single held-slot frame would leave the old contents of the other slots on screen.
        def resync(packet):
            pid, data = packet[:2]
            if pid != 0x12 or fp.read_vi(data)[0] != 0:
                return False
            if mode == 'plainfull':
                return fp.vi(64) + fp.vi(TABLE_ID) in data and fp.vi(1) + fp.vi(TABLE_ID) in data
            if mode == 'tagdrop':
                return data.count(fp.vi(64) + fp.vi(fp.item_id('STONE')) + bytes(2)) == 36
            return (data.count(b'debited') == (2 if mode == 'tagfull' else 1)
                    and data.count(b'different') == int(mode == 'tagreplace'))
        check(bot.wait_packet(resync, timeout=6, start=mark[1]), 'missing inventory resync', mode)
    if mode == 'tagdrop':
        def rich(data):
            return all(piece in data for piece in (b'receipt:marker', b'debited', b'receipt:binary',
                                                    b'receipt-bound', b'overflow-proof'))

        for player, start in zip(players, mark, strict=True):
            check(player.wait_packet(lambda p: p[0] == 0x61 and rich(p[1]), timeout=5, start=start),
                  'missing entity metadata', mode, player.name)
        mark = len(bot.packets)
        report(admin, 'space')
        wanted.update(total=1, marked=1, overflow=1, dropped=0)
        trace.append(settled())
        check(bot.wait_packet(lambda p: p[0] in (0x6a, 0x12) and rich(p[1]),
                              timeout=6, start=mark), 'missing pickup components')
    print('PASS', mode, 'inventory', trace[-1]['total'], 'drops', trace[0]['dropped'], flush=True)
    return dict(trace=trace, hand=[n for n, *_ in frames])


def trial(admin, bot, mode, seq, mirror=None):
    menu = mode in ('menu', 'invalidated')
    amount = 1 if menu or mode == 'breakveto' else 4
    select(bot, 8)
    before = report(admin, f'arm {mode} {amount}')
    original = 'SHORT_GRASS' if mode == 'grass' else 'AIR'
    check(before['count'] == amount and before['held'] == 8 and before['block'] == original, mode, before)
    command(bot, '/list', ADMIN)
    players = admin, bot
    start = tuple(len(player.packets) for player in players)
    counts = []
    decisions = {
        'interact': ('interact',), 'cancel': ('cancel',), 'canbuild': ('cancel',),
        'quantity': ('cancel',), 'both': ('cancel', 'cancel'),
        'mixed': ('restore', 'cancel'), 'retry': ('cancel', 'accepted'),
        'menu': ('accepted',), 'breakveto': ('accepted',), 'mirrorcancel': ('cancel',),
    }.get(mode, ('restore',))
    trace = []
    expected = {'place': 0, 'interact': 0, 'break': 0, 'restored': 0, 'veto': 0}
    for index, outcome in enumerate(decisions):
        marks = tuple(len(player.packets) for player in players)
        if mirror:
            mirror_mark = len(mirror.packets)
        bot.use_item_on(*FLOOR, 1, seq)
        if mirror:
            mirror.use_item_on(*FLOOR, 1, seq)
        # Both actions are in flight before waiting for a reply.
        if menu:
            bot.use_item_on(*SITE, 1, seq + 1)
        ack(bot, marks[1], seq)
        seq += 1
        if menu:
            ack(bot, marks[1], seq)
            seq += 1
            opened = bot.wait_packet(lambda p: p[0] == 0x39, timeout=6, start=marks[1])
            check(opened, 'crafting menu did not open')
            window, off = fp.read_vi(opened[1])
            kind, _ = fp.read_vi(opened[1], off)
            check(kind == 12 and b'container.crafting' in opened[1], 'wrong menu', window, kind)
            check(bot.wait_packet(lambda p: p[0] == 0x12 and fp.read_vi(p[1])[0] == window,
                                  timeout=6, start=marks[1]), 'no crafting inventory')
            if mode == 'invalidated':
                invalidated(admin, bot, window, marks[1])
                expected['supplies'] = 5
            else:
                bot.container_close(window)
        expected['interact'] += 1
        expected['place'] += outcome != 'interact'
        expected['restored'] += outcome == 'restore'
        amount -= 1
        counts.append(amount)
        if outcome in ('interact', 'cancel'):
            expected['veto'] += 1
            amount += 1
            counts.append(amount)
        expected.update(count=amount, block='CRAFTING_TABLE' if outcome == 'accepted' else original)
        state = TABLE_STATE if outcome == 'accepted' else 0
        if mirror:
            ack(mirror, mirror_mark, seq - 1)
            mirror_cancelled = mode == 'mirror'
            expected.update(other=1, otherveto=int(mirror_cancelled), otherblock='AIR',
                            othercount=4 if mirror_cancelled else 3)
            check_states((mirror,), (mirror_mark,), 0)
        if mode == 'grass':
            check(wait_until(lambda: all(decode_block_updates(who.packets, offset).get(SITE)
                                          not in (None, 0, TABLE_STATE) for who, offset in zip(players, marks)), 5),
                  'failed to restore the non-air block')
        else:
            check_states(players, marks, state)
        trace.append(verify(admin, bot, start[1], counts, expected=expected,
                            quiet=0 if index + 1 < len(decisions) or state else 4))
    if mirror:
        other = [(left, item) for left, item, _ in hand_updates(mirror, mirror_mark, 8)]
        check(other == [(3, TABLE_ID)] + ([(4, TABLE_ID)] if mirror_cancelled else []),
              'cross-dimension refund', other, trace)
    if decisions[-1] == 'accepted':
        select(bot, 7)
        for veto in ((True, False) if mode == 'breakveto' else (False,)):
            marks = tuple(len(player.packets) for player in players)
            bot.player_action(0, *SITE, 1, seq)
            # The diamond axe completes a crafting table in ten ticks. Leave
            # headroom for command and network scheduling without skipping START.
            time.sleep(.8)
            bot.player_action(2, *SITE, 1, seq + 1)
            ack(bot, marks[1], seq + 1)
            seq += 2
            expected['break'] += 1
            expected['veto'] += veto
            expected['block'] = 'CRAFTING_TABLE' if veto else 'AIR'
            check_states(players, marks, TABLE_STATE if veto else 0)
            trace.append(verify(admin, bot, start[1], counts, expected=expected))
    row = trace[-1]
    check(row['block'] == original and row['last'] - row['first'] < 100,
          'did not exercise the original five-second watch', mode, trace)
    if mode == 'grass':
        command(admin, '/setblock 23 90 -43 air', 'Changed the block')
        command(admin, '/setblock 23 89 -43 stone', 'Changed the block')
    print('PASS', mode, 'hand updates', counts, 'events', row['place'], row['break'], 'vetoes', row['veto'],
          flush=True)
    return dict(trace=trace, hand=counts)


def creative_trial(admin, bot, mode, seq):
    command(admin, '/gamemode creative ' + RUNNER, 'Creative')
    select(bot, 8)
    before = report(admin, f'arm {mode} 4')
    marked = 4 if mode.startswith('tag') else 0
    check(before['count'] == before['total'] == 4 and before['marked'] == marked, 'creative setup', mode, before)
    command(bot, '/list', ADMIN)
    players = admin, bot
    marks = tuple(len(player.packets) for player in players)
    bot.use_item_on(*FLOOR, 1, seq)
    ack(bot, marks[1], seq)
    veto = mode.endswith('cancel')
    if veto:
        check_states((bot,), (marks[1],), 0)
    else:
        check_states(players, marks, TABLE_STATE)
    deadline = time.monotonic() + 7
    while True:
        row = report(admin)
        if row['place'] == 1 and row['now'] - row['last'] >= 4:
            break
        check(time.monotonic() < deadline, mode, row)
        time.sleep(.08)
    check(row['interact'] == 1 and row['veto'] == int(veto) and row['count'] == row['total'] == 4 and
          row['marked'] == marked and row['block'] == ('AIR' if veto else 'CRAFTING_TABLE'), mode, row)
    for amount, item, patch in hand_updates(bot, marks[1], 8):
        check(amount == 4 and item == TABLE_ID and (b'debited' in patch) == bool(marked),
              'creative hand changed', mode, amount, item, patch)
    if not veto:
        command(admin, '/setblock 23 90 -43 air', 'Changed the block')
    command(admin, '/gamemode survival ' + RUNNER, 'Survival')
    after = report(admin)
    check(after['total'] == 4 and after['marked'] == marked and after['block'] == 'AIR', mode, after)
    print('PASS', mode, 'unchanged hand, plugin veto', int(veto), flush=True)
    return dict(trace=[row, after])


def queued_break(admin, bot, mode, seq):
    """The second client acts before the first placement callback has returned."""
    select(bot, 8)
    arm = report(admin, f'arm {mode} 4')
    check(arm['count'] == 4 and arm['block'] == 'AIR', mode, arm)
    start = len(bot.packets)
    stamp = time.monotonic()
    bot.use_item_on(*FLOOR, 1, seq)
    ack(bot, start, seq)
    mark = len(admin.packets)
    admin.player_action(0, *SITE, 1, seq + 1)
    elapsed = int((time.monotonic() - stamp) * 1000)
    ack(admin, mark, seq + 1)
    veto = int(mode == 'queuedcancel')
    row = verify(admin, bot, start, [3, 4] if veto else [3],
                 expected=dict(place=1, interact=1, veto=veto, total=3+veto,
                               block='AIR', **{'break': 1-veto}))
    check(elapsed < row['slow'] and row['slow'] >= 700, 'no overlap', mode, elapsed, row)
    check_states([bot], [start], 0)
    print('PASS', mode, 'second client acted at', elapsed, 'ms during', row['slow'], 'ms callback', flush=True)
    return dict(trace=[row], elapsed=elapsed)


def menu_refund(admin, bot, seq):
    """A different table stays open while a delayed veto moves the owed item to slot zero."""
    select(bot, 8)
    check(report(admin, 'arm menurefund 1')['supplies'] == 5, 'menu setup')
    command(bot, '/list', ADMIN)
    start = len(bot.packets)
    bot.use_item_on(*FLOOR, 1, seq)
    bot.use_item_on(SITE[0] + 1, SITE[1], SITE[2], 1, seq + 1)
    ack(bot, start, seq)
    ack(bot, start, seq + 1)
    opened = bot.wait_packet(lambda p: p[0] == 0x39, timeout=6, start=start)
    check(opened, 'adjacent crafting menu did not open')
    window, off = fp.read_vi(opened[1])
    check(fp.read_vi(opened[1], off)[0] == 12, 'non-crafting adjacent menu')

    def frames(begin, code=window):
        return [content(body) for pid, body, _ in bot.packets[begin:]
                if pid == 0x12 and fp.read_vi(body)[0] == code]

    def current(begin, cursor):
        check(wait_until(lambda: frames(begin) and frames(begin)[-1][3] == cursor, 6),
              'missing crafting update', cursor, frames(begin)[-1:])
        return frames(begin)[-1]

    stone = fp.item_id('COBBLESTONE')
    _, state, slots, _ = current(start, EMPTY)
    check(slots[10] == (5, stone, {}), 'initial table inventory', slots[10])
    mark = len(bot.packets)
    click_raw(bot, window, state, 10)
    _, state, slots, _ = current(mark, (5, stone, {}))
    mark = len(bot.packets)
    click_raw(bot, window, state, 1, 1)
    _, state, slots, _ = current(mark, (4, stone, {}))
    check(slots[1] == (1, stone, {}), 'grid before refund', slots[1])
    check_states((bot,), (start,), 0)
    row = report(admin)
    check(row['total'] == 1 and row['overflow'] == 1 and row['count'] == 7 and row['veto'] == 1
          and row['slow'] >= 700, 'wrong inventory during active menu', row)

    def updated():
        _, _, slots, cursor = frames(start)[-1]
        return (slots[1] == (1, stone, {}) and slots[37] == (1, TABLE_ID, {}) and
                slots[45] == (7, fp.item_id('STONE'), {}) and cursor == (4, stone, {}))

    check(wait_until(updated, 5), 'active window missing refund or carried items',
          [(w, rev, items[1], items[37], items[45], carried) for w, rev, items, carried in frames(start)],
          [(rev, items[36], items[44], carried) for _, rev, items, carried in frames(start, 0)])
    check(not any(pid == 0x11 and packet == fp.vi(window) for pid, packet, _ in bot.packets[start:]),
          'unrelated menu invalidated')
    bot.container_close(window)
    command(bot, '/list', ADMIN)
    after = report(admin, 'removeother')
    check(after['total'] == 1 and after['supplies'] == 5 and after['block'] == 'AIR',
          'wrong contents on menu close', after)
    print('PASS menurefund 0x12 inventory and cursor preserved', flush=True)
    return dict(trace=[row, after])


def break_trial(admin, bot, mode, seq):
    """Break twice at the same site. Only the second event may yield an item."""
    command(admin, '/gamerule doTileDrops true', 'is now set to: true')
    select(bot, 8)
    amount = 2 if mode == 'suppressrepeat' else 1
    before = report(admin, f'arm {mode} {amount}')
    check(before['total'] == amount and before['wear'] == 0 and before['block'] == 'AIR', mode, before)
    players = admin, bot
    marks = tuple(len(player.packets) for player in players)
    trace = []
    for index in range(2):
        if index == 0 or mode == 'suppressrepeat':
            select(bot, 8)
            offsets = tuple(len(player.packets) for player in players)
            bot.use_item_on(*FLOOR, 1, seq)
            ack(bot, offsets[1], seq)
            seq += 1
            check_states(players, offsets, TABLE_STATE)
            amount -= 1
            select(bot, 7)
        offsets = tuple(len(player.packets) for player in players)
        bot.player_action(0, *SITE, 1, seq)
        time.sleep(.8)
        bot.player_action(2, *SITE, 1, seq + 1)
        ack(bot, offsets[1], seq + 1)
        seq += 2
        expected = TABLE_STATE if index == 0 and mode != 'suppressrepeat' else 0
        check_states(players, offsets, expected)
        # Wait for the real tick to settle, independent of whether STOP came before the handler returned.
        deadline = time.monotonic() + 8
        while True:
            row = report(admin)
            if row['break'] == index + 1 and row['now'] - row['last'] >= 5:
                break
            check(time.monotonic() < deadline, 'missing break event', mode, row)
            time.sleep(.08)
        check(row['block'] == ('CRAFTING_TABLE' if expected else 'AIR') and
              row['veto'] == int(mode == 'slowcancel') and row['nodrop'] == int(mode != 'slowcancel') and
              row['wear'] == index + int(mode != 'slowcancel') and row['count'] == amount and
              row['place'] == 1 + int(mode == 'suppressrepeat' and index == 1), 'break state', mode, row)
        if mode == 'slowcancel':
            check(row['slow'] >= 700, 'handler did not exceed old watch timeout', row)
        trace.append(row)
        if index == 0:
            for player, start in zip(players, marks, strict=True):
                drops, meta = _collect_drops(player, start, SITE[0], SITE[2])
                check(not drops and all(m['item_id'] != TABLE_ID for m in meta), 'premature drop', mode, drops)
    for player, start in zip(players, marks, strict=True):
        def confirmed():
            drops, meta = _collect_drops(player, start, SITE[0], SITE[2])
            return (len(drops) == 1 and any(m['id'] == drops[0]['id'] and m['count'] == 1 and
                                           m['item_id'] == TABLE_ID for m in meta))
        check(wait_until(confirmed, 6), 'exactly one second drop', player.name, mode,
              _collect_drops(player, start, SITE[0], SITE[2]))
    tp(admin, bot, (23.5, 90., -42.5), ADMIN)
    check(wait_until(lambda: report(admin)['total'] == 1, 5), 'one table collected', mode)
    tp(admin, bot, (23.5, 90., -40.5), ADMIN)
    command(admin, '/gamerule doTileDrops false', 'is now set to: false')
    trace.append(report(admin))
    check(trace[-1]['total'] == 1, 'unexpected late drop', mode, trace)
    print('PASS', mode, 'breaks', trace[-1]['break'], 'drops 1', 'wear', trace[-1]['wear'], flush=True)
    return dict(trace=trace)


def disconnect_trial(admin, bot, mode, seq, join, out):
    """Leave while the listener is still blocked. Observe the actual player file before rejoining."""
    select(bot, 8)
    original = report(admin, f'arm {mode} 1')
    check(original['marked'] == 1 and original['count'] == 1, mode, original)
    command(bot, '/list', ADMIN)
    log = out / 'receipts.log'
    marker = ('unregister player "' + RUNNER + '"').encode()
    leaves = log.read_bytes().count(marker)
    mark = len(bot.packets)
    start = time.monotonic()
    bot.use_item_on(*FLOOR, 1, seq)
    ack(bot, mark, seq)
    bot.close()
    elapsed = int((time.monotonic() - start) * 1000)
    # Deliberately collide a global save with the pending event and the same session's logout.
    command(admin, '/save-all flush', 'Saved the game', timeout=30)
    check(wait_until(lambda: log.read_bytes().count(marker) > leaves, 12), 'disconnect timed out', mode)
    inventory = profile(out, RUNNER)['Inventory']
    tables = [entry for entry in inventory if entry['id'] == 'minecraft:crafting_table']
    expected = int(mode == 'tagquit')
    check(len(tables) == expected, 'wrong saved number of tables', mode, inventory)
    if tables:
        values = tables[0].get('components', {}).get('minecraft:custom_data', {}).get('PublicBukkitValues', {})
        check(tables[0]['Slot'] == 8 and tables[0]['count'] == 1 and values.get('receipt:marker') == 'debited',
              'wrong saved table or component', tables)
    current = join(RUNNER)
    fp.wait_initial_sync(current)
    row = report(admin, 'rejoin')
    check(row['count'] == row['marked'] == row['total'] == row['veto'] == expected and
          row['interact'] == row['place'] == 1 and row['restored'] == 1 - expected and row['block'] == 'AIR',
          'pending receipt lost at disconnect', mode, row)
    check(row['slow'] >= 700 and elapsed < row['slow'], 'logout did not race callback', mode, elapsed, row)
    check(any(pid == 0x12 and (b'debited' in data) == bool(expected) for pid, data, _ in current.packets),
          'on-join inventory mismatch', mode)
    print('PASS', mode, 'disconnected in', elapsed, 'ms during', row['slow'], 'ms callback', flush=True)
    return current, dict(trace=[row], saved=tables, elapsed=elapsed)


def store_trial(admin, bot, mode, seq):
    """Use the existing native write-failure hook; nothing reaches the event queue."""
    select(bot, 8)
    arm = report(admin, f'arm {mode} 1')
    check(arm['block'] == 'AIR' and arm['count'] == 1, mode, arm)
    command(bot, '/list', ADMIN)
    rows = []
    for i in range(2):
        start = len(bot.packets)
        bot.use_item_on(*FLOOR, 1, seq + i)
        ack(bot, start, seq + i)
        check_states((bot,), (start,), 0)
        row = report(admin)
        tagged = mode == 'tagstore'
        check(row['count'] == 1 and row['total'] == 1 and row['marked'] == int(tagged)
              and not row['interact'] and not row['place'] and row['block'] == 'AIR', 'store failure', mode, row)
        check(wait_until(lambda: bool(hand_updates(bot, start, 8)), 5), 'no immediate refund', mode)
        updates = hand_updates(bot, start, 8)
        check(len(updates) == 1 and updates[0][:2] == (1, TABLE_ID) and
              (b'debited' in updates[0][2]) == tagged, 'incorrect write rollback', mode, updates)
        rows.append(row)
    print('PASS', mode, 'two failed writes, no lost item or events', flush=True)
    return dict(trace=rows)


def run(args):
    out = stage(args, 'receipts', ADMIN)
    compile_plugin(out, Path(__file__).with_name('placement-receipt-plugin'), 'PlacementReceiptProbe')
    rows = {}
    selected = args.only or MODES
    regular = [mode for mode in selected if mode not in STORE_FAILURES]
    failures = [mode for mode in selected if mode in STORE_FAILURES]
    if regular:
        run_regular(args, out, regular, rows)
    if failures:
        with server(out, args, 'storefail', ADMIN, MCCHAJIAN_MOBS_DISABLE='1',
                    MCCHAJIAN_TEST_PLACE_STORE_FAIL='1') as (admin, join):
            fp.wait_initial_sync(admin)
            bot = join(RUNNER)
            fp.wait_initial_sync(bot)
            tp(admin, admin, (26.5, 90., -42.5), ADMIN)
            command(admin, '/setblock 23 89 -43 gold_block', 'Changed the block')
            command(admin, '/gamemode survival ' + RUNNER, 'Survival')
            tp(admin, bot, (23.5, 90., -40.5), ADMIN)
            for i, mode in enumerate(failures):
                rows[mode] = store_trial(admin, bot, mode, 1700 + 20 * i)
    (out / 'result.json').write_text(json.dumps(rows, indent=2) + chr(10), encoding='utf8')
    print('PASS', len(rows), 'placement receipt checks', out / 'result.json', flush=True)
    return rows


def run_regular(args, out, modes, rows):
    with server(out, args, 'receipts', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        bot = join(RUNNER)
        fp.wait_initial_sync(bot)
        command(admin, '/gamerule doTileDrops false', 'is now set to: false')
        command(admin, '/gamemode creative ' + ADMIN, 'Creative')
        tp(admin, admin, (26.5, 90., -42.5), ADMIN)
        command(admin, '/fill 20 89 -46 27 89 -39 stone', 'Successfully filled')
        command(admin, '/gamemode survival ' + RUNNER, 'Survival')
        tp(admin, bot, (23.5, 90., -40.5), ADMIN)
        mirror = None
        for i, mode in enumerate(modes):
            if mode.startswith('mirror') and mirror is None:
                mirror = join('ReceiptMirror')
                fp.wait_initial_sync(mirror)
                command(admin, '/gamemode creative ReceiptMirror', 'Creative')
                mark = len(mirror.packets)
                nether = '/execute in minecraft:the_nether run '
                command(admin, nether + 'tp ReceiptMirror 23.5 90 -40.5', 'Teleported')
                check(mirror.wait_packet(lambda p: p[0] == 0x50, timeout=10, start=mark), 'no dimension switch')
                # Send while the batch is still in flight. The very first input
                # after Respawn must reach Bukkit after PlayerChangedWorldEvent.
                mirror.send(0x34, struct.pack('>h', 8))
                check(mirror.wait_packet(lambda p: p[0] == 0x2c and p[1][:8] == struct.pack('>ii', 1, -3),
                                         timeout=15, start=mark), 'no Nether worksite')
                # Force a known floor and clear work area even if terrain was solid at this seed.
                command(admin, nether + 'fill 22 89 -44 24 92 -40 gold_block', 'Successfully filled')
                command(admin, nether + 'fill 22 90 -44 24 92 -40 air', 'Successfully filled')
                mirror.move(23.5, 90., -40.5)
                # Acknowledge the end of this connection's transfer before
                # asking the independent administrator to switch its game mode.
                command(mirror, '/list', ADMIN)
                command(admin, '/gamemode survival ReceiptMirror', 'Survival')
            if mode.startswith('queued'):
                rows[mode] = queued_break(admin, bot, mode, 800 + 20 * i)
            elif mode == 'menurefund':
                rows[mode] = menu_refund(admin, bot, 800 + 20 * i)
            elif mode in CREATIVE:
                rows[mode] = creative_trial(admin, bot, mode, 800 + 20 * i)
            elif mode in LEAVE:
                bot, rows[mode] = disconnect_trial(admin, bot, mode, 800 + 20 * i, join, out)
            elif mode in BREAKS:
                rows[mode] = break_trial(admin, bot, mode, 800 + 20 * i)
            elif mode in PAYLOAD:
                rows[mode] = payload_trial(admin, bot, mode, 800 + 20 * i)
            else:
                rows[mode] = trial(admin, bot, mode, 800 + 20 * i, mirror if mode.startswith('mirror') else None)
        last = list(rows.values())[-1]['trace'][-1]
        command(admin, '/save-all flush', 'Saved the game', timeout=30)
        after = report(admin)
        check(after['count'] == last['count'] and after['block'] == 'AIR', 'late refund', after, last)


if __name__ == '__main__':
    parser = arguments(__doc__)
    parser.add_argument('--only', nargs='+', choices=MODES)
    run(parser.parse_args())
