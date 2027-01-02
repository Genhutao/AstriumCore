"""Flight rockets crafted in real player grids and used during an elytra flight."""
import json
from pathlib import Path
import struct
import time

from craft_batch_probe import OWNER, Table, check, seed, stack, verify_disk
from grindstone_probe import EMPTY, content
import functional_probe as fp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from persistent_api_probe import profile


def rocket(count, power):
    return stack('FIREWORK_ROCKET', count, {67:power} if power != 1 else {})


def craft(out, bot):
    command(bot, f'/tp {OWNER} 4.5 221 4.5', 'Teleported')
    command(bot, '/setblock 2 221 2 crafting_table', 'Changed the block')
    command(bot, '/setblock 4 220 4 stone', 'Changed the block')
    command(bot, '/gamemode survival ' + OWNER, 'Survival')
    for i, cells in enumerate([
            ('PAPER',), ('GUNPOWDER',), ('PAPER','PAPER','GUNPOWDER'),
            ('PAPER','GUNPOWDER','FIREWORK_STAR'), ('PAPER', *['GUNPOWDER']*4)], 1):
        seed(bot, *[f'{n}={kind}:1' for n,kind in enumerate(cells)])
        table = Table(bot,i)
        table.grid(*[5,1,8,2,6][:len(cells)])
        check(table.slots[0] == EMPTY, 'bad recipe', table.slots[:10])
        table.unchanged(0,0,1)
        table.close()

    powers = []
    for power in (1,2,3):
        ingredients = ['GUNPOWDER']*power
        ingredients.insert(power//2,'PAPER')
        seed(bot, *[f'{n}={kind}:2' for n,kind in enumerate(ingredients)])
        table = Table(bot,20+power)
        table.grid(*[7,3,4,1][:power+1])
        check(table.slots[0] == rocket(3,power), 'preview', power, table.slots)
        table.click(0,0,1)
        expected = [rocket(6,power)]
        check(table.slots[:10] == [EMPTY]*10 and table.cursor == EMPTY
              and [s for s in table.slots[10:] if s != EMPTY] == expected,
              'batch rocket count or power', power, table.slots)
        table.close()
        verify_disk(out,bot,{'firework_rocket':6})
        saved, = profile(out,OWNER)['Inventory']
        patch = saved.get('components',{})
        check(patch == ({} if power == 1 else {'minecraft:fireworks':{'flight_duration':power}}),
              'rocket on disk', saved)
        powers.append(power)
        print('PASS workbench flight', power, 'two crafts gave six rockets with exact components', flush=True)
    return powers


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args,'rocket-flight',OWNER)
    compile_plugin(out, Path(__file__).parent / 'craft-batch-plugin','CraftProbe')
    with server(out,args,'grid',OWNER) as (bot,_):
        fp.wait_initial_sync(bot)
        powers = craft(out, bot)
    with server(out,args,'again',OWNER) as (bot,_):
        fp.wait_initial_sync(bot)
        initial = bot.wait_packet(lambda p: p[0] == 0x12 and p[1][:1] == b'\0', start=0,timeout=10)
        check(initial and rocket(6,3) in content(initial[1])[2], 'power on restart')
        print('PASS six power-three rockets survived restart', flush=True)
    (out/'results.json').write_text(json.dumps(dict(workbench=powers),indent=2),encoding='utf8')


if __name__ == '__main__':
    main()
