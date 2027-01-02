#!/usr/bin/env python3
"""Isolated workstation test with supplied ingredients. No survival journey or world is imported."""
import json
from pathlib import Path

import craft_batch_probe as batch
from craft_batch_probe import OWNER, EMPTY, Table, check, seed, stack, verify_disk
from paper_probe_host import arguments, command, compile_plugin, server, stage


def craft(out, bot):
    # Only the raw ingredients come from the test fixture. Every output is taken from the workbench.
    seed(bot, '0=OAK_PLANKS:8', '1=SHULKER_SHELL:2')
    table = Table(bot, 1)
    table.click(37)
    for place in (1, 2, 3, 4, 6, 7, 8, 9):
        table.click(place, 1)
    check(table.cursor == EMPTY and table.slots[0] == stack('CHEST'), 'chest preview', table.slots)
    table.click(0)
    check(table.slots[:10] == [EMPTY] * 10 and table.cursor == stack('CHEST'), 'crafted chest')
    table.click(5)
    table.click(38)
    table.click(4, 1)
    check(table.slots[0] == EMPTY, 'single shell produced an item')
    table.click(6)
    check(table.cursor == EMPTY and table.slots[0] == EMPTY, 'horizontal recipe', table.slots)
    table.unchanged(0, mode=1)

    table.click(4)
    table.click(2)
    table.click(6)
    old = table.state
    table.click(8)
    check(table.slots[0] == stack('SHULKER_BOX') and table.cursor == EMPTY, 'vertical preview', table.slots)
    table.unchanged(0, mode=1, state=old)
    table.click(0, mode=1)
    check(table.slots[:10] == [EMPTY] * 10 and table.cursor == EMPTY
          and [s for s in table.slots[10:] if s != EMPTY] == [stack('SHULKER_BOX')],
          'expected one box from eight planks and two shells', table.slots)
    table.unchanged(0, mode=1)
    table.close()
    verify_disk(out, bot, {'shulker_box': 1})


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'shulker-craft', OWNER)
    compile_plugin(out, Path(__file__).parent / 'craft-batch-plugin', 'CraftProbe')
    with server(out, args, 'craft', OWNER) as (bot, _):
        batch.fp.wait_initial_sync(bot)
        command(bot, f'/tp {OWNER} 4.5 221 4.5', 'Teleported')
        command(bot, '/setblock 2 221 2 crafting_table', 'Changed the block')
        craft(out, bot)
    report = dict(passed=True, checks=batch.checks, fixture={'oak_planks': 8, 'shulker_shell': 2},
                  saved={'shulker_box': 1})
    (out / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print('PASS isolated crafting table', out, report)


if __name__ == '__main__':
    main()
