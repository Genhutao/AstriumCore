"""Real 774 player casts, fishing line replication, Paper callbacks, payment and loot."""
from __future__ import annotations

import itertools
import json
from pathlib import Path
import struct
import time

import functional_probe as fp
from arrow_checks import arrow_spawns, meta, removed
from command_probe import wait_until
from dragon_battle_probe import check
from entity_exposure_checks import weather
from nether_portal_checks import hands, inventory_contents, tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from player_death_probe import experience, orb_values

WATCH, ACTOR = 'FishWatcher', 'FishActor'
OWNER, OBSERVER = (.5, 152., .5), (3.5, 152., .5)
SEQUENCE = itertools.count(401)


def paper(admin, op='state', **expected):
    data = command(admin, '/fishprobe ' + op, 'FH ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in data.split('FH ', 1)[1].split(' end', 1)[0].split())
    assert_row(row, errors='-', **expected)
    return row


def assert_row(row, **expected):
    for key, value in expected.items():
        text = str(value).lower() if isinstance(value, bool) else str(value)
        check(row.get(key) == text, key, text, row)
    return row


def await_state(admin, test, timeout=4):
    end = time.monotonic() + timeout
    while True:
        row = paper(admin)
        if test(row):
            return row
        check(time.monotonic() < end, 'timed out', row)
        time.sleep(.07)


def use(player, off=False, pitch=23.):
    start = len(player.packets)
    player.send(0x40, fp.vi(int(off)) + fp.vi(next(SEQUENCE)) + struct.pack('>ff', 0., pitch))
    return start


def cast(admin, player, mode, *, off=False, pitch=23., veto=False):
    setup = len(player.packets)
    paper(admin, 'setup ' + mode + (' off' if off else ''), bobber=False, rod='FISHING_ROD')
    if mode == 'creative':
        expected = [(1, fp.item_id('ENCHANTED_BOOK'), {41: {23: 1}}), (1, fp.item_id('POTION'), {49: 0})]
        check(wait_until(lambda: (inventory_contents(player, setup) or [])[9:11] == expected, 4),
              'missing stored enchantments or water', inventory_contents(player, setup))
    start = len(admin.packets)
    before = use(player, off, pitch)
    if veto:
        row = await_state(admin, lambda r: int(r['clicks']) > 0)
        time.sleep(.12)
        check(not arrow_spawns(admin, start, 156) and not arrow_spawns(player, before, 156), 'veto leaked', row)
        return assert_row(row, bobber=False, wear=0)
    check(wait_until(lambda: arrow_spawns(player, before, 156), 4), 'owner missing cast', mode, paper(admin))
    check(wait_until(lambda: arrow_spawns(admin, start, 156), 4), 'observer missing cast', mode, paper(admin))
    own, = arrow_spawns(player, before, 156)
    peer, = arrow_spawns(admin, start, 156)
    wire, uid, _, _, _, owner = own
    check(peer == own and owner == player.entity_id, 'casting player', own, peer, player.entity_id)
    row = paper(
        admin, wire=wire, uuid=uid, hand='OFF_HAND' if off else 'HAND', launch=1, casts=1, clicks=1,
        other='APPLE', amount=4 if off else 3, bobber=True, viewers=2)
    check(row['order'].startswith('FP'), 'cast event order', row)
    return wire, start, before


def finish(admin, player, wire, start, before, *, off=False, wear=1, **expected):
    use(player, off)
    check(wait_until(lambda: removed(player, before, wire) and removed(admin, start, wire), 4),
          'missing removal', wire, paper(admin))
    return paper(admin, dead=True, bobber=False, wear=wear, **expected)


def pond(admin, player):
    command(admin, '/gamerule advance_weather false', 'is now set to: false')
    command(admin, '/weather clear 600s', 'Set the weather to')
    command(admin, '/fill -6 148 -5 8 151 14 stone', 'Successfully filled')
    command(admin, '/fill -5 149 2 7 151 13 water', 'Successfully filled')
    command(admin, '/fillbiome -8 144 -8 12 164 16 minecraft:plains', 'biome')
    tp(admin, player, OWNER, WATCH)
    tp(admin, admin, OBSERVER, WATCH)
    command(admin, '/gamemode survival ' + ACTOR, 'Survival')


def bite(admin, player, mode, off=False):
    wire, start, before = cast(admin, player, mode, off=off)
    flag = b'\x08\x01\x00\x09\x08\x01\xff'
    check(wait_until(lambda: flag in meta(player, before, wire) and flag in meta(admin, start, wire), 5),
          'no bite', mode, meta(player, before, wire), paper(admin))
    row = paper(admin, state='BOBBING', open=True, openAtBite=True, bobbing=1)
    if mode not in ('forced', 'lurecancel', 'bitecancel'):
        check(int(row['bite']) - int(row['lured']) == 5, 'approach duration', row)
    return wire, start, before


def rod_wire(player, before, off, wear, broken=False):
    held = wait_until(lambda: hands(player, before))
    check(held, 'no inventory refresh')
    rod, fruit = held[::-1] if off else held
    check(fruit == (4 if off else 3, fp.item_id('APPLE'), {}), 'wrong hand', held)
    if broken:
        check(rod == (0, 0, {}), 'broken rod not removed', held)
    else:
        check(rod[:2] == (1, fp.item_id('FISHING_ROD')) and rod[2].get(3, 0) == wear, 'wear', held, wear)


def catch(admin, player, mode, *, off=False):
    wire, start, before = bite(admin, player, mode, off=off)
    if mode in ('catchswap', 'wearswap', 'wearremove', 'catchcancel'):
        mark = use(player, off)
        row = await_state(admin, lambda r: int(r['clicks']) >= 2)
        time.sleep(.1)
        check(not arrow_spawns(player, mark, 71) and not orb_values(player, mark), 'veto published a reward', row)
        assert_row(row, wear=0)
        if mode == 'wearremove':
            assert_row(row, damage=1, bobber=True)
            paper(admin, 'remove')
            return row
        if mode != 'catchcancel':
            assert_row(row, rod='GOLD_INGOT' if mode == 'wearswap' else 'POTATO')
            check(wait_until(lambda: removed(player, before, wire)), 'swapped rod retained hook')
            return row
        assert_row(row, damage=0, bobber=True)
    if mode == 'miss':
        row = await_state(admin, lambda r: r['missed'] != '0')
        check(20 <= int(row['missed']) - int(row['bite']) <= 40, 'missing bite timeout', row)
        check(not orb_values(player, before), 'xp on timeout')
        paper(admin, 'remove')
        return row
    creative = mode == 'creative'
    broken = mode == 'break'
    wear = 0 if broken or mode == 'wearcancel' or creative else 1
    row = finish(admin, player, wire, start, before, off=off, damage=int(not creative), paid=int(not creative),
                 wear=wear, breaks=int(broken), rod='AIR' if broken else 'FISHING_ROD')
    if mode in ('normal', 'rewrite', 'lure', 'break', 'wearcancel', 'creative'):
        rod_wire(player, before, off, wear, broken)
    check(wait_until(lambda: orb_values(player, before), 4), 'xp', row)
    check(sum(val for _, val in orb_values(player, before)) == int(row['xp']), 'XP amount',
          orb_values(player, before), row, experience(player, before))
    if mode in ('rewrite', 'catchcancel'):
        assert_row(row, xp=11, order='FPLBCC' if mode == 'catchcancel' else 'FPLBC')
        history = []
        def incoming():
            state = paper(admin)
            history.append((state.get('drop'), state.get('velocity'), state.get('stack')))
            return state['diamonds'] == '2'
        check(wait_until(incoming, 2), 'catch not collected', row, history[:7], history[-1])
    if mode == 'treasure':
        check(row['caught'] in ('ENCHANTED_BOOK', 'BOW', 'NAME_TAG', 'FISHING_ROD', 'NAUTILUS_SHELL', 'SADDLE'),
              'guaranteed treasure missing', row)
    if mode in ('bitecancel', 'lurecancel'):
        assert_row(row, order='FPLBLBC' if mode == 'bitecancel' else 'FPLLBC')
    return row


def line_checks(admin, player, rows):
    wire, start, before = cast(admin, player, 'ground')
    row = await_state(admin, lambda r: r['ground'] == 'true')
    assert_row(row, hits=1, state='UNHOOKED')
    rows['ground'] = finish(admin, player, wire, start, before, wear=2, paid=2, order='FPG')
    wire, start, before = cast(admin, player, 'empty')
    rows['reel'] = finish(admin, player, wire, start, before, wear=0, damage=0, order='FPR')
    wire, start, before = cast(admin, player, 'reelcancel', pitch=0)
    use(player)
    assert_row(await_state(admin, lambda r: r['clicks'] == '2'), bobber=True, order='FPR', wear=0)
    rows['reelcancel'] = finish(admin, player, wire, start, before, wear=0, damage=0, order='FPRR')
    wire, start, before = cast(admin, player, 'ground')
    await_state(admin, lambda r: r['ground'] == 'true')
    rows['api'] = paper(admin, 'retrieve', api=2, dead=True, wear=0, damage=0, order='FPG')
    check(wait_until(lambda: removed(player, before, wire)), 'API removal')
    print('PASS reel, veto, block and API retrieval', flush=True)


def catches(admin, player, rows):
    for mode in ('interact', 'cancel', 'launchcancel', 'swap', 'remove'):
        rows[mode] = cast(admin, player, mode, veto=True)
        order = {'interact': '-', 'launchcancel': 'FP'}.get(mode, 'F')
        assert_row(rows[mode], order=order, rod='CARROT' if mode == 'swap' else 'FISHING_ROD')
        print('PASS', mode, order, flush=True)
    for mode in ('rewrite', 'normal', 'forced', 'lure', 'miss', 'lurecancel', 'bitecancel',
                 'catchcancel', 'catchswap', 'wearswap', 'wearremove', 'wearcancel', 'break', 'treasure', 'creative'):
        if mode == 'creative':
            command(admin, '/gamemode creative ' + ACTOR, 'Creative')
        rows[mode] = catch(admin, player, mode, off=mode == 'rewrite')
        print('PASS', mode, rows[mode]['caught'], rows[mode]['xp'], flush=True)
    command(admin, '/gamemode survival ' + ACTOR, 'Survival')


def velocities(bot, start, entity):
    out = []
    for pid, body, _ in bot.packets[start:]:
        if pid != 0x63:
            continue
        target, offset = fp.read_vi(body)
        if target != entity:
            continue
        raw = body[offset:]
        if raw == b'\0':
            out.append((0, 0, 0))
            continue
        bits = int.from_bytes(raw[:2], 'little') | int.from_bytes(raw[2:6], 'big') << 16
        scale = bits & 3
        if bits & 4:
            high, _ = fp.read_vi(raw, 6)
            scale |= high << 2
        out.append(tuple((((bits >> n) & 32767) / 16383 - 1) * scale for n in (3, 18, 33)))
    return out


def target_flag(entity):
    return bytes((8, 1)) + fp.vi(entity + 1 if entity else 0) + bytes((9, 8, 0, 255))


def entities(admin, player, rows):
    command(admin, '/setblock 0 151 3 stone', 'Changed the block')
    tp(admin, admin, (.5, 152., 3.5), WATCH)
    for mode in ('entity', 'entitycancel', 'manual', 'hitcancel'):
        wire, start, before = cast(admin, player, mode, pitch=0)
        row = await_state(admin, lambda r: int(r['hits']) > 0)
        if mode == 'hitcancel':
            time.sleep(.12)
            row = paper(admin, target=0, attached=0, wear=0)
            check(target_flag(admin.entity_id) not in meta(player, before, wire), 'veto leaked hooked target')
            paper(admin, 'remove')
        else:
            for client, mark in ((admin, start), (player, before)):
                check(wait_until(lambda: target_flag(admin.entity_id) in meta(client, mark, wire), 2),
                      'target metadata', meta(client, mark, wire), row)
            paper(admin, state='HOOKED_ENTITY', target=admin.entity_id, attached=1, hits=1)
            if mode == 'entitycancel':
                use(player)
                row = await_state(admin, lambda r: r['clicks'] == '2')
                assert_row(row, order='FPE', bobber=True, wear=0, damage=0)
            impact = len(admin.packets)
            if mode == 'manual':
                paper(admin, 'pull', api=1)
                paper(admin, 'pull', api=0)
            row = finish(admin, player, wire, start, before, wear=5, paid=5, caught='PLAYER',
                         order='FPEE' if mode == 'entitycancel' else 'FPE')
            check(wait_until(lambda: any(v[2] < -.2 for v in velocities(admin, impact, admin.entity_id)), 4),
                  'no pull on target', velocities(admin, impact, admin.entity_id), row)
            tp(admin, admin, (.5, 152., 3.5), WATCH)
        rows[mode] = row
        print('PASS', mode, flush=True)
    tp(admin, admin, OBSERVER, WATCH)
    command(admin, '/setblock 0 152 3 stone', 'Changed the block')
    drop = paper(admin, 'drop')
    item = int(drop['dropId'])
    check(item and wait_until(lambda: any(e[0] == item for e in arrow_spawns(player, 0, 71))), 'item visible', drop)
    wire, start, before = cast(admin, player, 'entity', pitch=0)
    check(wait_until(lambda: target_flag(item) in meta(player, before, wire)), 'item metadata', paper(admin))
    rows['item'] = finish(admin, player, wire, start, before, wear=3, paid=3, caught='ITEM', order='FPE')
    drift = await_state(admin, lambda r: float(r['dropZ']) < 3.)
    check(float(drift['dropZ']) < 3., 'hooked item has not moved', drift)
    paper(admin, 'cleanup')
    command(admin, '/fill 0 152 3 0 152 3 air', 'Successfully filled')
    print('PASS item pull and 3 durability', flush=True)
    start = len(player.packets)
    command(admin, '/summon cow 0.5 152 3.5', 'Summoned new')
    check(wait_until(lambda: arrow_spawns(player, start, 30)), 'missing cow')
    cow = arrow_spawns(player, start, 30)[0][0]
    wire, start, before = cast(admin, player, 'cow', pitch=0)
    check(wait_until(lambda: target_flag(cow) in meta(player, before, wire)), 'cow metadata', paper(admin))
    rows['cow'] = finish(admin, player, wire, start, before, wear=5, paid=5, caught='COW')
    print('PASS live mob hooked', flush=True)


def change_world(admin, player, world):
    start = len(player.packets)
    command(admin, f'/execute in {world} run tp {ACTOR} .5 152 .5', 'Teleported')
    for pid in (0x50, 0x46, 0x2c):
        check(player.wait_packet(lambda p: p[0] == pid, start=start, timeout=12), 'world switch', world, pid)
    player.move(*OWNER)
    command(player, '/list', WATCH)


def visibility(admin, player, join, rows):
    command(admin, '/gamemode creative ' + WATCH, 'Creative')
    wire, start, before = cast(admin, player, 'hold')
    row = await_state(admin, lambda r: r.get('state') == 'BOBBING')
    command(admin, '/execute if entity @e[type=minecraft:fishing_bobber]', 'Test passed')
    owner = '[I;' + ','.join(map(str, struct.unpack('>iiii', fp.offline_uuid(ACTOR)))) + ']'
    command(admin, '/data get entity ' + row['uuid'] + ' Owner', owner)
    paper(admin, 'hide')
    check(wait_until(lambda: removed(admin, start, wire)), 'hidden player line still visible')
    check(not removed(player, before, wire), 'hide removed line from owner')
    rows['hide'] = paper(admin, bobber=True, wire=wire, viewers=1)
    again = len(admin.packets)
    paper(admin, 'show')
    check(wait_until(lambda: arrow_spawns(admin, again, 156)), 'show did not republish')
    check(arrow_spawns(admin, again, 156)[0][:2] == (wire, row['uuid']), 'show changed ID')
    rows['show'] = paper(admin, bobber=True, viewers=2)
    print('PASS hidden and restored line including UUID and Owner', flush=True)
    tp(admin, admin, (320.5, 152., .5), WATCH)
    check(wait_until(lambda: removed(admin, again, wire), 7), 'line outside tracking radius')
    check(not removed(player, before, wire), 'distant observer removed owner line')
    rows['far'] = paper(admin, bobber=True, wire=wire, viewers=1)
    again = len(admin.packets)
    tp(admin, admin, OBSERVER, WATCH)
    check(wait_until(lambda: arrow_spawns(admin, again, 156), 7), 'did not resync line')
    check(arrow_spawns(admin, again, 156)[0][:2] == (wire, row['uuid']), 'range crossing changed ID')
    rows['back'] = paper(admin, bobber=True, wire=wire, viewers=2)
    print('PASS observer range and re-entry', flush=True)
    player.send(0x34, struct.pack('>h', 1))
    check(wait_until(lambda: removed(admin, again, wire) and removed(player, before, wire)), 'no rod cleanup')
    rows['drop_rod'] = paper(admin, dead=True, bobber=False)
    wire, start, before = cast(admin, player, 'hold', off=True)
    player.send(0x34, struct.pack('>h', 1))
    time.sleep(.2)
    rows['offhand_selected'] = paper(admin, bobber=True, wire=wire)
    paper(admin, 'clear')
    check(wait_until(lambda: removed(admin, start, wire) and removed(player, before, wire)), 'both hands clear')
    command(admin, '/gamemode creative ' + ACTOR, 'Creative')
    wire, start, before = cast(admin, player, 'hold')
    tp(admin, player, (38.5, 152., .5), WATCH)
    check(wait_until(lambda: removed(admin, start, wire) and removed(player, before, wire)), 'too long line')
    rows['tether'] = paper(admin, dead=True, bobber=False)
    tp(admin, player, OWNER, WATCH)
    wire, start, before = cast(admin, player, 'hold')
    change_world(admin, player, 'the_nether')
    check(wait_until(lambda: removed(admin, start, wire)), 'line visible in old dimension')
    rows['dimension'] = paper(admin, dead=True, bobber=False)
    change_world(admin, player, 'overworld')
    check(not arrow_spawns(player, before, 156)[1:], 'stale line reappeared')
    print('PASS both hands, 32-block tether and dimension change', flush=True)
    wire, start, before = cast(admin, player, 'hold')
    player.close()
    check(wait_until(lambda: removed(admin, start, wire), 8), 'disconnected owner retained line')
    rows['disconnect'] = paper(admin, 'gone', dead=True, online=False, left=True)
    replacement = join(ACTOR)
    fp.wait_initial_sync(replacement)
    check(not arrow_spawns(replacement, 0, 156), 'stale hook after login')
    rows['reconnect'] = paper(admin, dead=True, bobber=False)
    print('PASS disconnect, stale reference and rejoin', flush=True)


def conditions(admin, player, rows):
    wire, start, before = cast(admin, player, 'weather')
    settled = await_state(admin, lambda r: r.get('state') == 'BOBBING' and int(r['wait']) < 1191)
    assert_row(settled, open=True, wet=True)
    x, y, z = [int(float(settled[axis]) // 1) for axis in ('x', 'y', 'z')]
    check(y == 151, 'surface height', settled)

    def edit(dx, dy, dz, material, expected):
        command(admin, f'/setblock {x + dx} {y + dy} {z + dz} {material}', 'Changed the block')
        return paper(admin, open=expected, bobber=True, state='BOBBING', wire=wire)

    rows['lower_blocked'] = edit(1, -1, 0, 'stone', False)
    edit(1, -1, 0, 'water', True)
    rows['upper_blocked'] = edit(1, 2, 1, 'stone', False)
    edit(1, 2, 1, 'air', True)
    rows['lily'] = edit(-1, 1, 0, 'lily_pad', True)
    edit(-1, 1, 0, 'air', True)
    rows['outside'] = edit(3, 1, 0, 'stone', True)
    edit(3, 1, 0, 'air', True)

    def speed(label, rain=False, shade=False):
        first = paper(admin, state='BOBBING', open=True)
        check(abs(float(first['chance']) - 1.0 / (300 if rain else 500)) < 1.e-9, 'bite API', first)
        # An exact chance is not required. Observe enough real ticks to see the 25% rain speedup
        # and 50% roof slowdown separately; the unmodified dry case is deterministic.
        ticks = 80 if rain or shade else 12
        time.sleep(ticks * .05)
        last = await_state(admin, lambda r: int(r['now']) - int(first['now']) >= ticks)
        elapsed = int(last['now']) - int(first['now'])
        advanced = int(first['wait']) - int(last['wait'])
        if rain:
            check(elapsed < advanced <= 2 * elapsed, 'unaccelerated rain', first, last)
        elif shade:
            check(0 < advanced < elapsed, 'no sky penalty', first, last)
        else:
            check(advanced == elapsed, 'clear daylight timing', first, last)
        rows[label] = {'advanced': advanced, 'ticks': elapsed}
        print('PASS', label, advanced, '/', elapsed, flush=True)

    speed('daylight')
    weather(admin, 'rain')
    speed('rain', rain=True)
    command(admin, '/fill -4 156 2 6 156 12 stone', 'Successfully filled')
    speed('roof', shade=True)
    command(admin, '/fill -4 156 2 6 156 12 air', 'Successfully filled')
    paper(admin, 'remove')
    check(wait_until(lambda: removed(admin, start, wire) and removed(player, before, wire)), 'removed hook')
    command(admin, '/weather clear 600s', 'Set the weather to')
    # Change only one source block as a fish approaches. Even if the pond is
    # restored later, the current attempt must not qualify for treasure.
    wire, start, before = cast(admin, player, 'history')
    during = await_state(admin, lambda r: int(r.get('eta', '0')) > 10)
    x, y, z = [int(float(during[axis]) // 1) for axis in ('x', 'y', 'z')]
    edit(1, -1, 0, 'stone', False)
    edit(1, -1, 0, 'water', True)
    await_state(admin, lambda r: r['bite'] != '0')
    # With Luck of the Sea 100 all non-treasure weights are zero. The same
    # unimpeded rod in the loot suite receives a treasure every time.
    rows['history'] = finish(admin, player, wire, start, before, order='FPLB', caught='-', openAtBite=True)
    check(not orb_values(player, before), 'interrupted approach gave XP')
    print('PASS open water layers, lily, outer edge and treasure history', flush=True)


def run(args):
    out = stage(args, 'fishing', WATCH)
    compile_plugin(out, Path(__file__).with_name('fishing-plugin'), 'FishingProbe')
    rows = {}
    with server(out, args, 'fishing', WATCH) as (admin, join):
        fp.wait_initial_sync(admin)
        player = join(ACTOR)
        fp.wait_initial_sync(player)
        pond(admin, player)
        if 'loot' in args.suites:
            catches(admin, player, rows)
        if 'line' in args.suites:
            line_checks(admin, player, rows)
        if 'water' in args.suites:
            conditions(admin, player, rows)
        if 'actors' in args.suites:
            entities(admin, player, rows)
        if 'views' in args.suites:
            # An earlier pull leaves a live cow swimming across the casting line.
            # Keep the observer suite independent of its subsequent motion.
            if 'actors' in args.suites:
                command(admin, '/fill -20 148 -5 -8 151 14 stone', 'Successfully filled')
                command(admin, '/fill -19 149 2 -9 151 13 water', 'Successfully filled')
                tp(admin, player, (-13.5, 152., .5), WATCH)
            visibility(admin, player, join, rows)
    (out / 'result.json').write_text(json.dumps(rows, indent=2) + chr(10), encoding='utf8')
    print('PASS', len(rows), 'fishing checks', out / 'result.json', flush=True)


if __name__ == '__main__':
    parser = arguments(__doc__)
    suites = ('loot', 'line', 'water', 'actors', 'views')
    parser.add_argument('--suites', choices=suites, nargs='+', default=suites)
    run(parser.parse_args())
