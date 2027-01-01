"""Protocol 774 right clicks and independently compiled Paper breeding listeners."""
from pathlib import Path
import time

from paper_probe_host import arguments, compile_plugin, server, stage
from player_death_probe import decode_add_entities, expect, fp, orb_values, wait_until

ADMIN = 'AnimalKeeper'


def state(bot, operation='read'):
    text = expect(bot, '/breedprobe ' + operation, 'BREED ')
    row = dict(field.split('=', 1) for field in text.split('BREED ', 1)[1].split(' end')[0].split())
    assert row.get('errors') == '-', row
    return row


def poll(bot, **wanted):
    last = {}

    def match():
        last.update(state(bot))
        return all(last[k] == str(v) for k, v in wanted.items())

    assert wait_until(match, 6), (wanted, last)
    return last


def click(bot, target, hand=0):
    # The 774 client tests the model, then interacts with the animal.
    bot.send(0x19, fp.vi(target) + fp.vi(2) + bytes(12) + fp.vi(hand) + b'\0')
    bot.send(0x19, fp.vi(target) + fp.vi(0) + fp.vi(hand) + b'\0')


def run(args):
    out = stage(args, 'breed', ADMIN)
    compile_plugin(out, Path(__file__).with_name('breeding-plugin'), 'BreedingProbe')
    with server(out, args, 'breed', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (bot, join):
        expect(bot, '/gamemode survival', 'Survival')
        expect(bot, '/gamerule doMobLoot true', 'is now set to: true')
        for i, mode in enumerate(args.cases):
            if mode == 'creative':
                expect(bot, '/gamemode creative', 'Creative')
            expect(bot, f'/tp {ADMIN} {i*12 + .5} -59 0.5', 'Teleported')
            time.sleep(.2)
            start = len(bot.packets)
            setup = state(bot, 'setup')
            a, b = int(setup['a']), int(setup['b'])

            def visible(target):
                return sum(1 for eid, *_ in decode_add_entities(bot.packets, start) if eid == target)

            assert a != b and wait_until(lambda: visible(a) and visible(b)), setup
            if mode == 'creative':
                click(bot, a)
                row = poll(bot, love=1, causes=1, held=16)
                expect(bot, '/gamemode survival', 'Survival')
                print('PASS', mode, row, flush=True)
                continue
            state(bot, mode)
            if mode == 'offhand':
                click(bot, a)  # Wrong food in the main hand must leave both stacks intact.
                click(bot, a, 1)
                row = poll(bot, love=1, causes=1, item='CARROT', held=7, off=8, offitem='WHEAT')
                print('PASS', mode, row, flush=True)
                continue
            click(bot, a)
            if mode in ('cancel_love', 'swap'):
                row = poll(bot, love=1, causes=0, held=16 if mode == 'cancel_love' else 7)
                assert row['item'] == ('WHEAT' if mode == 'cancel_love' else 'CARROT'), row
                assert row['ticksA'] == '0', row
            else:
                click(bot, b)
                poll(bot, love=2, causes=2, held=14)
                veto = mode.startswith('cancel')
                row = poll(bot, breed=1, spawn=int(mode != 'cancel_breed'), causes=0, held=14,
                           live='false' if veto else 'true')
                child = int(row['child'])
                assert child > 0 and row['owner'] == row['breeder'], row
                if veto:
                    assert row['ageA'] == row['ageB'] == '0' and not visible(child), row
                else:
                    assert wait_until(lambda: visible(child) == 1), row
                    assert all(0 < int(row[k]) <= 6000 for k in ('ageA', 'ageB')), row
                    assert -24000 <= int(row['ageChild']) < 0, row
                    if mode == 'allow':
                        assert wait_until(lambda: sum(v for _, v in orb_values(bot, start)) == 5), row
                    click(bot, child)
                    grown = poll(bot, held=13, love=2)
                    assert int(grown['ageChild']) - int(row['ageChild']) >= 2200, grown
                if mode != 'allow':
                    assert not orb_values(bot, start), row
            print('PASS', mode, row, flush=True)


if __name__ == '__main__':
    parser = arguments(__doc__)
    parser.add_argument('--cases', nargs='+', default=['allow', 'cancel_love', 'swap', 'cancel_breed',
                                                        'cancel_spawn', 'zero_xp', 'offhand', 'creative'])
    run(parser.parse_args())
