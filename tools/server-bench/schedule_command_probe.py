#!/usr/bin/env python3
"""Run four server boots against the same throwaway world to verify /schedule durability."""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import shutil
import time

from command_probe import Probe
from isolated_command_probe import boot, prepare_world


def prepare(out, source):
    world = prepare_world(out, source)
    root = world / 'datapacks' / 'timers'
    files = root / 'data' / 'schedprobe'
    functions = files / 'function'
    tags = files / 'tags' / 'function'
    functions.mkdir(parents=True)
    tags.mkdir(parents=True)
    (root / 'pack.mcmeta').write_text(json.dumps({'pack': {
        'description': 'schedule integration checks', 'pack_format': 94}}), encoding='utf8')
    for name, number in [('first', 1), ('second', 2), ('cancelled', 9)]:
        (functions / (name + '.mcfunction')).write_text(
            f'data modify storage schedprobe:state events append value {number}\n'
            f'return {number}\n', encoding='utf8')
    (functions / 'health.mcfunction').write_text('return 3\n', encoding='utf8')
    (functions / 'value.mcfunction').write_text('$return $(count)\n', encoding='utf8')
    (functions / 'health_value.mcfunction').write_text('$return $(Health)\n', encoding='utf8')
    (functions / 'forward.mcfunction').write_text(
        '$return run function schedprobe:value \\\n   {count:$(amount)}\n', encoding='utf8')
    # A scheduled call has the server as its sender, even if a player queued it.
    (functions / 'positioned.mcfunction').write_text(
        'execute positioned 21.5 169 21.5 rotated 0 0 store result storage schedprobe:state '
        'amount int 1 run function schedprobe:relative\n', encoding='utf8')
    (functions / 'relative.mcfunction').write_text(
        'setblock ~ ~ ~ barrel\n'
        'item replace block ~ ~ ~ container.0 with apple 9\n'
        'execute run setblock ^ ^ ^1 emerald_block\n'
        'execute if entity @s run data modify storage schedprobe:state inherited set value 1\n'
        'return run function schedprobe:value with block ~ ~ ~ Items[0]\n', encoding='utf8')
    (functions / 'refresh.mcfunction').write_text(
        'data modify storage schedprobe:state refreshed set value 1\n', encoding='utf8')
    (tags / 'preflight.json').write_text(json.dumps({'values': [
        'schedprobe:cancelled', 'schedprobe:value']}), encoding='utf8')
    (tags / 'inner.json').write_text(json.dumps({'values': [
        'schedprobe:first', {'id': 'schedprobe:missing', 'required': False}]}), encoding='utf8')
    (tags / 'steps.json').write_text(json.dumps({'values': [
        '#schedprobe:inner', 'schedprobe:second', 'schedprobe:first']}), encoding='utf8')
    (tags / 'loop.json').write_text(json.dumps({'values': ['#schedprobe:loop']}), encoding='utf8')
    return world


def macros(expect, world):
    call = '/function schedprobe:value'
    expect('missing', call, "Missing macro argument 'count'")
    expect('inline', call + ' {count:-5s}', 'returned -5')
    expect('linebreak', call + " {count:'2\\nreturn 9'}", 'invalid control character')
    expect('nested', '/function schedprobe:forward {amount:7b}', 'returned 7 (2 commands, 1 nested')
    expect('no_schedule', '/schedule function schedprobe:value 1t', "Missing macro argument 'count'")
    expect('no_timer', '/schedule clear schedprobe:value', 'No scheduled function')
    expect('tag_missing', '/function #schedprobe:preflight {value:1}', "Missing macro argument 'count'")
    expect('tag_unchanged', '/data get storage schedprobe:state events', 'contents: [1,2,1,2]')
    expect('parameters', '/data merge storage schedprobe:state {args:[{count:51},{count:12}]}',
           'Modified storage schedprobe:state')
    expect('storage', call + ' with storage schedprobe:state args[-1]', 'returned 12')
    expect('storage_filter', call + ' with storage schedprobe:state args[{count:51}]', 'returned 51')
    expect('storage_multi', call + ' with storage schedprobe:state args[]', 'accepts a single NBT value')
    expect('storage_wrong', call + ' with storage schedprobe:state args[1].count', 'Expected a compound tag')
    expect('chest', '/setblock 20 167 20 chest', 'Changed the block')
    expect('put', '/item replace block 20 167 20 container.11 with apple 23', 'with 23 apple')
    expect('container', call + ' with block 20 167 20 Items[{Slot:11b}]', 'returned 23')
    expect('relative', '/execute positioned 20 167 20 run function schedprobe:value with block ~ ~ ~ Items[0]',
           'returned 23')
    expect('missing_container', call + ' with block 21 167 20', 'The target block is not a block entity')
    expect('equip', '/item replace entity ProbeA mainhand with bread 8', 'with 8 bread')
    expect('entity', call + ' with entity @s SelectedItem', 'returned 8')
    expect('entity_root', '/function schedprobe:health_value with entity @s', 'returned 20')
    expect('value_store', '/execute store result storage schedprobe:state check int 2 run '
           'function schedprobe:value with entity @s SelectedItem', 'returned 8')
    expect('value_read', '/data get storage schedprobe:state check', 'contents: 16')
    expect('empty_path', call + ' with entity @s Inventory[{Slot:34b}]', "tag doesn't exist")
    expect('clear_chest', '/setblock 20 167 20 air', 'Changed the block')
    # Add a real load tag after startup. Only a successful reload should activate it.
    tags = world / 'datapacks' / 'timers' / 'data' / 'minecraft' / 'tags' / 'function'
    tags.mkdir(parents=True)
    (tags / 'load.json').write_text(json.dumps({'values': ['schedprobe:refresh']}), encoding='utf8')
    expect('before_reload', '/data get storage schedprobe:state refreshed', "tag doesn't exist")
    expect('reload', '/reload', 'Reload complete.')
    time.sleep(.5)
    expect('after_reload', '/data get storage schedprobe:state refreshed', 'contents: 1')


def run(p, args):
    world = prepare(p.out, args.world_dir.resolve())
    journal = world / 'data' / 'astrium_scheduled_functions.tsv'
    events = '/data get storage schedprobe:state events'

    def first(expect):
        expect('init', '/data modify storage schedprobe:state events set value []',
               'Modified storage schedprobe:state')
        expect('freeze', '/tick freeze', 'Froze the game')
        expect('zero', '/schedule function schedprobe:cancelled 0t', 'Cannot schedule a function')
        expect('cycle', '/schedule function #schedprobe:loop 1t', 'Cyclic function tag')
        expect('replace', '/schedule function schedprobe:cancelled 3t', '3 ticks (replace')
        expect('replace_prior', '/schedule function schedprobe:cancelled 4t replace', '4 ticks (replace')
        expect('append', '/schedule function schedprobe:cancelled 5 append', '5 ticks (append')
        expect('score', '/scoreboard objectives add schtest dummy', "Added objective 'schtest'")
        expect('clear', '/execute store result score ProbeA schtest run schedule clear schedprobe:cancelled',
               'Cleared 2 scheduled function(s)')
        expect('clear_result', '/scoreboard players get ProbeA schtest', "Score for ProbeA on 'schtest' is 2")
        reply = expect('tag', '/execute store result score ProbeA schtest run schedule function '
                       '#schedprobe:steps 0.5s', '10 ticks (replace')
        match = re.search(r'at tick (\d+)', reply)
        if match:
            expected = int(match.group(1)) % 2147483647
            expect('time_result', '/scoreboard players get ProbeA schtest',
                   f"Score for ProbeA on 'schtest' is {expected}")
        else:
            p.check('first.time_result', False, reply)
        expect('same_tick', '/schedule function #schedprobe:steps 10t append', '10 ticks (append')
        expect('server_context', '/execute positioned 1 2 3 run schedule function schedprobe:positioned 10t',
               '10 ticks (replace')
        time.sleep(0.8)
        expect('frozen_not_run', events, 'contents: []')
        expect('frozen_no_position', '/data get storage schedprobe:state amount', "tag doesn't exist")
        expect('score_cleanup', '/scoreboard objectives remove schtest', "Removed objective 'schtest'")

    boot(p, args, world, 'first', first)
    p.check('first.persisted', journal.is_file())
    if not journal.is_file():
        raise RuntimeError('schedule journal missing at ' + str(journal))
    text = journal.read_text(encoding='ascii')
    p.check('first.single_tag_deadline', text.count('#schedprobe:steps') == 1, text[:300])

    def second(expect):
        time.sleep(1)
        expect('restored_order_once', events, 'contents: [1,2]')
        expect('server_cursor', '/data get storage schedprobe:state amount', 'contents: 9')
        expect('server_identity', '/data get storage schedprobe:state inherited', "tag doesn't exist")
        expect('server_coordinates', '/execute if block 21 169 21 barrel if block 21 169 22 emerald_block',
               'Test passed')
        expect('server_contents', '/execute if items block 21 169 21 container.0 apple', 'Test passed, count: 9')
        expect('server_consumed', '/schedule clear schedprobe:positioned', 'No scheduled function')
        expect('consumed', '/schedule clear #schedprobe:steps', 'No scheduled function')
        expect('cleared_before_restart', '/schedule clear schedprobe:cancelled', 'No scheduled function')
        expect('direct_tag', '/function #schedprobe:steps', 'Function #schedprobe:steps returned 3')
        expect('direct_once', events, 'contents: [1,2,1,2]')
        macros(expect, world)

    boot(p, args, world, 'second', second)

    def third(expect):
        expect('no_replay', events, 'contents: [1,2,1,2]')
        expect('saved_coordinates', '/execute if block 21 169 21 barrel if block 21 169 22 emerald_block',
               'Test passed')
        expect('saved_contents', '/execute if items block 21 169 21 container.0 apple', 'Test passed, count: 9')
        expect('long_deadline', '/schedule function schedprobe:cancelled 1d', '24000 ticks (replace')

    boot(p, args, world, 'third', third)
    bad = journal.read_bytes() + b'A\t0\tdamaged-tail'
    journal.write_bytes(bad)

    def corrupt(expect):
        expect('still_healthy', '/function schedprobe:health', 'returned 3')
        expect('read_only', '/schedule function schedprobe:first 1t', 'scheduling disabled')
        expect('cannot_clear', '/schedule clear schedprobe:cancelled', 'scheduling disabled')
        expect('unchanged', events, 'contents: [1,2,1,2]')

    boot(p, args, world, 'corrupt', corrupt)
    p.check('corrupt.original_bytes_preserved', journal.read_bytes() == bad)


def main():
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--world-dir', type=Path, required=True)
    parser.add_argument('--classes', default=f'{root}/java/rt/build/classes;{root}/java/demo/build/classes')
    parser.add_argument('--plugins', type=Path)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    out = args.out.resolve()
    if (out / 'world').exists():
        parser.error('use a fresh --out location')
    deps = out / 'tools' / 'codegen'
    deps.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(root / 'tools' / 'codegen' / 'deps-cp.txt', deps / 'deps-cp.txt')
    if args.plugins:
        plugins = out / 'plugins'
        plugins.mkdir(exist_ok=True)
        for jar in args.plugins.glob('*.jar'):
            shutil.copyfile(jar, plugins / jar.name)
    p = Probe(out, 0)
    try:
        run(p, args)
    except Exception as exc:
        import traceback
        traceback.print_exc()
        p.check('completed', False, repr(exc))
    p.result.update({'failed': p.failed, 'pass': not p.failed, 'checks_count': len(p.result['checks'])})
    (out / 'result.json').write_text(json.dumps(p.result, ensure_ascii=False, indent=2), encoding='utf8')
    print(json.dumps({'pass': not p.failed, 'checks': len(p.result['checks']), 'failed': p.failed}))
    return int(bool(p.failed))


if __name__ == '__main__':
    raise SystemExit(main())
