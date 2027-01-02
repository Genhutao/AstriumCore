"""Protocol 774 obsidian frame ignition, atomic payment and Paper event checks."""
from __future__ import annotations

import json
from pathlib import Path
import struct

import functional_probe as fp
from command_probe import decode_block_updates, wait_until
from dimension_probe import parse_sync_pos
from paper_probe_host import arguments, command, compile_plugin, server, stage
from smithing_probe import Reader
from world_region_scan import _read_nbt

ADMIN = 'PortalWitness'
RUNNER = 'PortalRunner'
TOOL, CHARGE, FOOD = [fp.item_id(name) for name in ('FLINT_AND_STEEL', 'FIRE_CHARGE', 'CARROT')]


def check(value, *where):
    if not value:
        raise AssertionError(where)
    return value


def install(out):
    return compile_plugin(out, Path(__file__).with_name('nether-portal-plugin'), 'NetherPortalProbe')


def paper(admin, operation='read', **expected):
    reply = command(admin, '/portalprobe ' + operation, 'NP ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in reply.split('NP ', 1)[1].split(' end', 1)[0].split())
    expected['errors'] = '-'
    for key, value in expected.items():
        check(row.get(key) == str(value), 'portal event', operation, key, value, row)
    return row


def stack(reader):
    count = reader.vi()
    if not count:
        return 0, 0, {}
    item, added, removed = reader.vi(), reader.vi(), reader.vi()
    check(not removed, 'unexpected component removal', removed)
    patch = {}
    for _ in range(added):
        kind = reader.vi()
        check(kind not in patch, 'duplicate item component', kind)
        if kind == 3:
            patch[kind] = reader.vi()
        elif kind == 0:
            # Components carry network NBT, no root name.
            body = reader.body[reader.off:]
            tag, size = _read_nbt(body[:1] + bytes(2) + body[1:])
            reader.take(size - 2)
            patch[kind] = tag
        elif kind == 4:
            patch[kind] = True
        elif kind in (13, 41):  # enchantments and stored enchantments
            size = reader.vi()
            check(0 <= size <= 256, 'invalid enchantment count', size)
            patch[kind] = {reader.vi(): reader.vi() for _ in range(size)}
            check(len(patch[kind]) == size, 'duplicate enchantment')
        elif kind == 49:  # plain potion, including a water bottle from fishing
            check(reader.take(1) == b'\x01', 'missing base potion')
            patch[kind] = reader.vi()
            check(reader.take(3) == bytes(3), 'unexpected potion color, effects or key')
        else:
            raise AssertionError(('unexpected component', kind, item))
    return count, item, patch


def inventory_contents(bot, start):
    for pid, body, _ in reversed(bot.packets[start:]):
        if pid != 0x12:
            continue
        reader = Reader(body)
        if reader.vi() != 0:
            continue
        reader.vi()
        slots = [stack(reader) for _ in range(reader.vi())]
        stack(reader)
        reader.end()
        check(len(slots) == 46, 'invalid player inventory size', len(slots))
        return slots
    return None


def hands(bot, start):
    slots = inventory_contents(bot, start)
    return (slots[36], slots[45]) if slots else None


def click(bot, at, face, hand, sequence):
    start = len(bot.packets)
    cursor = (1., .5, .5) if face == 5 else (.5, .5, 1.) if face == 3 else (.5, 1., .5)
    body = fp.vi(hand) + struct.pack('>q', fp.pack_block_pos(*at)) + fp.vi(face)
    bot.send(0x3f, body + struct.pack('>fff', *cursor) + bytes(2) + fp.vi(sequence))
    check(bot.wait_packet(lambda packet: packet[0] == 4 and fp.read_vi(packet[1])[0] == sequence,
                          12, start), 'no use acknowledgement', at, sequence, bot.error)
    return start


def tp(admin, bot, position, witness=ADMIN):
    mark = len(bot.packets)
    command(admin, '/tp ' + bot.name + ' ' + ' '.join(map(str, position)), 'Teleported')
    check(bot.wait_packet(lambda packet: packet[0] == 0x46 and parse_sync_pos(packet[1])[1:] == position,
                          12, mark), 'position', bot.name, position, bot.error)
    bot.move(*position)
    command(bot, '/list', witness)


def frame(admin, axis='x', width=2, height=3, fire=None):
    def point(i, j):
        return (15+i, -59+j, 5) if axis == 'x' else (5, -59+j, 15+i)

    def fill(low, high, block):
        command(admin, '/fill ' + ' '.join(map(str, (*low, *high))) + ' ' + block, 'Successfully filled')

    fill(point(-1, -1), point(width, height), 'obsidian')
    fill(point(0, 0), point(width-1, height-1), 'air')
    if fire is not None:
        command(admin, '/setblock ' + ' '.join(map(str, point(1, 0))) + ' ' + fire, 'Changed the block')
    return point(-1, 0), [point(i, j) for j in range(height) for i in range(width)]


def destroy(admin, bot, border, cells):
    start = len(bot.packets)
    command(admin, '/setblock ' + ' '.join(map(str, border)) + ' air', 'Changed the block')
    check(wait_until(lambda: all(decode_block_updates(bot.packets, start).get(p) == 0 for p in cells), 6),
          'portal did not collapse', border, decode_block_updates(bot.packets, start))
    command(admin, '/execute if block ' + ' '.join(map(str, cells[-1])) + ' air', 'Test passed')


def run(args):
    out = stage(args, 'nether-portal', ADMIN)
    install(out)
    report = {}
    with server(out, args, 'portal', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        bot = join(RUNNER)
        fp.wait_initial_sync(bot)
        command(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        command(admin, '/gamemode survival ' + RUNNER, 'Survival')
        tp(admin, bot, (15.5, -59., 7.5))
        tp(admin, admin, (17.5, -59., 8.5))
        border, cells = frame(admin)
        sequence = 0

        def test(name, mode, order, *, hand=0, tool=True, count=None, damage=5, remaining=None,
                 final_damage=None, success=False, swapped=False, face=5, axis='x', sides=10):
            nonlocal sequence
            count = (1 if tool else 4) if count is None else count
            remaining = count if remaining is None else remaining
            final_damage = damage if final_damage is None else final_damage
            paper(admin, f"{mode} {'off' if hand else 'main'} {'tool' if tool else 'charge'} {count} {damage}",
                  main=7 if hand else count, off=count if hand else 7, damage=damage if tool else -1,
                  mark='paid', clicks=0)
            sequence += 1
            viewed = len(admin.packets)
            start = click(bot, border, face, hand, sequence)
            main = remaining if (hand ^ int(swapped)) == 0 else 7
            off = 7 if (hand ^ int(swapped)) == 0 else remaining
            row = paper(admin, order=order, clicks=1, ignitions=int('F' in order), creates=int('P' in order),
                        wear=int('W' in order), broken=int('B' in order), main=main, off=off,
                        damage=final_damage if tool and remaining and not swapped else -1,
                        mark='paid' if remaining and not swapped else '-', hand='OFF_HAND' if hand else 'HAND',
                        frame=sides if 'P' in order else 0, interior=len(cells) if 'P' in order else 0,
                        target=','.join(map(str, cells[0])) if 'F' in order else '-')
            check(wait_until(lambda: hands(bot, start) is not None, 4), 'missing hand correction', name)
            pair = hands(bot, start)
            left, right = pair[hand ^ int(swapped)], pair[1 ^ hand ^ int(swapped)]
            check(right[:2] == (7, FOOD), 'other hand changed', name, pair)
            check(left[:2] == (remaining, (TOOL if tool else CHARGE) if remaining else 0),
                  'payment stack', name, pair)
            if tool and remaining:
                check(left[2].get(3, 0) == final_damage, 'wire durability', name, pair, final_damage)
            position = ' '.join(map(str, cells[0]))
            if success:
                command(admin, f'/execute if block {position} nether_portal[axis={axis}]', 'Test passed')
                for peer, mark in ((admin, viewed), (bot, start)):
                    def published():
                        updates = decode_block_updates(peer.packets, mark)
                        return all(updates.get(p, 0) > 0 for p in cells)
                    check(wait_until(published, 5), 'missing portal broadcast', name, peer.name,
                          decode_block_updates(peer.packets, mark))
            else:
                command(admin, f'/execute if block {position} air', 'Test passed')
                check(not any(p in cells and state for p, state in decode_block_updates(admin.packets, viewed).items()),
                      'cancelled creation leaked', name)
            report[name] = row
            print('PASS', name, row['order'], main, off, row['damage'], flush=True)

        test('wrong-face', 'allow', 'I', face=1)
        test('interact-veto', 'deny', 'I')
        test('ignite-veto', 'ignitecancel', 'IF', tool=False, hand=1)
        test('swap-charge', 'swap', 'IF', tool=False, swapped=True)
        test('create-veto', 'portalcancel', 'IFP', hand=1)
        test('incomplete-proposal', 'truncate', 'IFP', tool=False)
        test('swap-wear', 'wearswap', 'IFPW', hand=1, swapped=True)
        test('stale-frame', 'replace', 'IFP', tool=False)
        test('missing-side', 'allow', 'I')
        border, cells = frame(admin)
        test('main-tool', 'allow', 'IFPW', final_damage=6, success=True)
        destroy(admin, bot, border, cells)
        border, cells = frame(admin, fire='fire')
        test('off-tool-double', 'double', 'IFPW', hand=1, final_damage=7, success=True)
        destroy(admin, bot, border, cells)
        border, cells = frame(admin, fire='soul_fire')
        test('main-charge', 'allow', 'IFP', tool=False, remaining=3, success=True)
        destroy(admin, bot, border, cells)
        for mode, options in (
                ('wearcancel', {}), ('unbreakable', {}),
                ('allow', {'damage': 63, 'remaining': 0})):
            border, cells = frame(admin)
            test('break' if mode == 'allow' else mode, mode,
                 {'wearcancel': 'IFPW', 'unbreakable': 'IFP', 'allow': 'IFPWB'}[mode],
                 success=True, **options)
            destroy(admin, bot, border, cells)
        tp(admin, bot, (7.5, -59., 15.5))
        tp(admin, admin, (8.5, -59., 17.5))
        border, cells = frame(admin, axis='z', width=3, height=4)
        test('large-off-charge', 'allow', 'IFP', hand=1, tool=False, count=1, remaining=0,
             success=True, axis='z', face=3, sides=14)
        destroy(admin, bot, border, cells)
        command(admin, '/gamemode creative ' + RUNNER, 'Creative')
        for tool in (False, True):
            border, cells = frame(admin, axis='z')
            test('creative-tool' if tool else 'creative-charge', 'allow', 'IFP', tool=tool, hand=int(tool),
                 success=True, axis='z', face=3)
            destroy(admin, bot, border, cells)
    path = out / 'result.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print(f'PASS {len(report)} portal transactions', path, flush=True)
    return report


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
