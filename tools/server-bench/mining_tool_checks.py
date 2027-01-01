"""Protocol 774 real digging, Paper listener edits, wear and the final tool-assisted drop."""
from __future__ import annotations

import json
from pathlib import Path
import time

import functional_probe as fp
from command_probe import decode_block_updates, wait_until
from harvest_probe import _collect_drops
from nether_portal_checks import check, hands, tp
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN, RUNNER = 'MineWitness', 'MinerRunner'
POINT = (15, -59, 5)
XYZ = ' '.join(map(str, POINT))


def paper(admin, operation='read', **expected):
    reply = command(admin, '/mineprobe ' + operation, 'MT ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in reply.split('MT ', 1)[1].split(' end', 1)[0].split())
    expected['errors'] = '-'
    for key, value in expected.items():
        check(row.get(key) == str(value), 'mining event', operation, key, value, row)
    return row


def run(args):
    out = stage(args, 'mining-tool', ADMIN)
    compile_plugin(out, Path(__file__).with_name('mining-tool-plugin'), 'MiningToolProbe')
    report = {}
    with server(out, args, 'mining', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        miner = join(RUNNER)
        fp.wait_initial_sync(miner)
        command(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        command(admin, '/gamemode survival ' + RUNNER, 'Survival')
        tp(admin, miner, (15.5, -59., 8.5), ADMIN)
        tp(admin, admin, (17.5, -59., 8.5), ADMIN)
        sequence = 0

        def equip(mode, tool, initial):
            start = len(miner.packets)
            paper(admin, f'{mode} {tool} {initial}', slot=0, damage=initial, spare=initial, order='-', mark='dig')
            check(wait_until(lambda: hands(miner, start) is not None, 4), 'no equip sync', mode, tool)
            pair = hands(miner, start)
            check(pair[0][:2] == (1, fp.item_id(tool)) and pair[0][2].get(3, 0) == initial and
                  pair[1][:2] == (7, fp.item_id('CARROT')), 'wrong initial contents', pair, tool)

        def dig(block, duration, *, cancelled=False, creative=False):
            nonlocal sequence
            command(admin, f'/setblock {XYZ} {block}', 'Changed the block')
            start = len(miner.packets)
            sequence += 1
            miner.player_action(0, *POINT, 1, sequence)
            if not creative and block != "short_grass":
                time.sleep(duration)
                sequence += 1
                miner.player_action(2, *POINT, 1, sequence)
            check(miner.wait_packet(lambda packet: packet[0] == 4 and fp.read_vi(packet[1])[0] == sequence,
                                    12, start), 'no dig acknowledgement', sequence, miner.error)
            if not cancelled:
                check(wait_until(lambda: decode_block_updates(miner.packets, start).get(POINT) == 0, 5),
                      'no air', block, decode_block_updates(miner.packets, start), miner.error)
            else:
                time.sleep(.2)
            command(admin, f"/execute if block {XYZ} {block if cancelled else 'air'}", 'Test passed')
            if cancelled:
                command(admin, f'/setblock {XYZ} air', 'Changed the block')
            return start

        def test(name, mode='allow', order='IMW', tool='DIAMOND_SHOVEL', block='dirt',
                 duration=.26, initial=4, wear=1, *, cancelled=False, creative=False, drop=None,
                 amount=None):
            equip(mode, tool, initial)
            start = dig(block, duration, cancelled=cancelled, creative=creative)
            value = -1 if 'B' in order else initial + wear
            amount = int('W' in order) if amount is None else amount
            row = paper(admin, order=order, clicks=1, breaks=int('M' in order), broken=int('B' in order),
                        wear=int('W' in order), amount=amount, requested=amount, damage=value, spare=initial,
                        slot=int(mode == 'slot'), block=block.split('[')[0].upper() if 'M' in order else '-',
                        mark='dig' if value >= 0 else '-')
            if 'W' in order or mode in ('slot', 'swap', 'clickswap'):
                def matches():
                    pair = hands(miner, start)
                    if not pair or pair[1][:2] != (7, fp.item_id('CARROT')):
                        return False
                    return (pair[0][0] == 0 if value < 0 else
                            pair[0][:2] == (1, fp.item_id(tool)) and pair[0][2].get(3, 0) == value and
                            0 in pair[0][2])

                check(wait_until(matches, 4), 'wire durability', name, value, hands(miner, start))
            if drop is not None:
                def dropped():
                    return any(d.get('item_id') == fp.item_id(drop)
                               for d in _collect_drops(miner, start, POINT[0], POINT[2])[1])
                if mode == 'suppress':
                    time.sleep(1.1)
                    check(not dropped(), 'unexpected drop', name, drop)
                else:
                    check(wait_until(dropped, 4), 'missing final drop', name, drop,
                          _collect_drops(miner, start, POINT[0], POINT[2]))
                row['drop'] = 'suppressed' if mode == 'suppress' else drop
            report[name] = row
            print('PASS', name, row, flush=True)

        def rejected(name, actions):
            nonlocal sequence
            equip('allow', 'WOODEN_PICKAXE', 7)
            command(admin, f'/setblock {XYZ} stone', 'Changed the block')
            start = len(miner.packets)
            for action in actions:
                sequence += 1
                miner.player_action(action, *POINT, 1, sequence)
            check(miner.wait_packet(lambda packet: packet[0] == 4 and fp.read_vi(packet[1])[0] == sequence,
                                    12, start), 'missing rejection acknowledgement', name)
            command(admin, f'/execute if block {XYZ} stone', 'Test passed')
            row = paper(admin, order='-', clicks=0, breaks=0, wear=0, broken=0, damage=7, spare=7)
            report[name] = row
            command(admin, f'/setblock {XYZ} air', 'Changed the block')
            print('PASS', name, row, flush=True)

        rejected('stop-only', [2])
        rejected('early-stop', [0, 2])
        rejected('aborted', [0, 1, 2])
        for mode in ('adventure', 'spectator'):
            command(admin, f'/gamemode {mode} {RUNNER}', mode.title())
            rejected(mode, [0, 2])
        command(admin, '/gamemode survival ' + RUNNER, 'Survival')
        test('wooden-last', order='IMWB', tool='WOODEN_PICKAXE', block='stone', initial=58,
             duration=1.45, drop='COBBLESTONE')
        test('silk-last', 'silk', 'IMWB', 'IRON_PICKAXE', 'stone', .65, initial=249, drop='STONE')
        test('suppress-drops', 'suppress', drop='DIRT')
        test('interact-veto', 'deny', 'I', cancelled=True, wear=0)
        test('break-veto', 'cancel', 'IM', cancelled=True, wear=0)
        for mode in ('clickswap', 'swap', 'slot'):
            test(mode, mode, 'IM', wear=0)
        for mode in ('wearcancel', 'wearswap', 'zero'):
            test(mode, mode, wear=0)
        test('edited', 'double', wear=2)
        test('unbreakable', 'unbreakable', 'IM', wear=0)
        test('sword', tool='IRON_SWORD', duration=.99, wear=2, amount=2)
        test('zero-hardness', order='IM', block='short_grass', wear=0)
        test('shears-grass', tool='SHEARS', block='short_grass')
        test('not-a-tool', order='IM', tool='BOW', duration=.99, wear=0)
        test('managed-chest', tool='DIAMOND_AXE', block='chest', duration=.71)
        test('managed-veto', 'cancel', 'IM', 'DIAMOND_AXE', 'chest', .71, cancelled=True, wear=0)
        test('managed-slot', 'slot', 'IM', 'DIAMOND_AXE', 'chest', .71, wear=0)

        # Level I is an independent 50% chance per attempt. Verify that the
        # event count, final damage and wire all agree, without a fixed RNG seed.
        equip('unbreaking', 'SHEARS', 2)
        first = len(miner.packets)
        for _ in range(32):
            dig('short_grass', .1)
        row = paper(admin, clicks=32, breaks=32, broken=0, spare=2)
        accepted = int(row['wear'])
        check(0 < accepted < 32 and int(row['damage']) == accepted + 2 and
              int(row['amount']) == int(row['requested']) == accepted, 'unbreaking', row)
        check(wait_until(lambda: hands(miner, first) and hands(miner, first)[0][2].get(3) == accepted + 2, 4),
              'unbreaking wire', hands(miner, first))
        report['unbreaking'] = row
        print('PASS unbreaking', row, flush=True)
        command(admin, '/gamemode creative ' + RUNNER, 'Creative')
        test('creative', order='IM', wear=0, creative=True)
    path = out / 'result.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print(f'PASS {len(report)} mining cases', path, flush=True)
    return report


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
