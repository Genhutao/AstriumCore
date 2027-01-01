"""Verify live dragon collisions, entity explosion events and tag immunity."""
from __future__ import annotations

import json
import time

from arrow_checks import arrow_spawns
from command_probe import decode_block_updates, wait_until
from dragon_battle_probe import ADMIN, check, prepare
from fireball_checks import install, paper
from ghast_fireball_probe import poll
from paper_probe_host import arguments, command, server, stage


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'dragon-collision', ADMIN)
    install(out)
    report = {}
    with server(out, args, 'dragon', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        players = prepare(admin, join, restart=False)
        prefix = '/execute in the_end '
        materials = {(2, 68, 0): 'glass', (2, 69, 0): 'oak_planks', (-1, 68, 0): 'obsidian',
                     (-1, 69, 0): 'end_stone', (-1, 70, 0): 'iron_bars', (1, 70, 1): 'bedrock'}

        def verify():
            for (x, y, z), block in materials.items():
                command(admin, f'{prefix}if block {x} {y} {z} {block}', 'Test passed')

        command(admin, '/gamerule mobGriefing false', 'is now set to: false')
        paper(admin, 'allow')
        for (x, y, z), material in materials.items():
            command(admin, f'{prefix}run setblock {x} {y} {z} {material}', 'Changed the block')
        time.sleep(.25)
        verify()
        report['disabled'] = paper(admin, explode=0)
        paper(admin, 'blockcancel')
        command(admin, '/gamerule mobGriefing true', 'is now set to: true')
        poll(admin, lambda r: int(r['cancelled']) >= 2, 27)
        report['cancelled'] = paper(admin, blocks=2, left=2, source='ENDER_DRAGON', flags='DESTROY')
        verify()
        print('PASS mobGriefing, cancellation, obsidian, end stone, bars and bedrock', flush=True)
        starts = [len(bot.packets) for bot in players]
        paper(admin, 'filter 2 68 0')

        def broken(pos):
            for bot, start in zip(players, starts):
                check(wait_until(lambda: decode_block_updates(bot.packets, start).get(pos) == 0, 27),
                      'missing update', bot.name, pos, paper(admin))
            materials[pos] = 'air'
            verify()

        broken((2, 69, 0))
        report['filtered'] = paper(admin, source='ENDER_DRAGON', flags='DESTROY', cancelled=0)
        paper(admin, 'allow')
        broken((2, 68, 0))
        report['allowed'] = paper(admin, blocks=1, left=1, source='ENDER_DRAGON')
        for bot, start in zip(players, starts):
            check(not arrow_spawns(bot, start, 71), 'dragon default yield dropped items')
        print('PASS plugin selection, zero yield and both trackers', flush=True)
    (out / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print('PASS', out / 'result.json', flush=True)


if __name__ == '__main__':
    main()
