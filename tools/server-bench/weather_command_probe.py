#!/usr/bin/env python3
"""Two real server boots for Bukkit weather events, command veto and level.dat persistence."""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path

from command_probe import Probe, wait_until
from isolated_command_probe import boot, compile_plugin, prepare_world


def predicates(world: Path):
    pack = world / 'datapacks/timers/data/schedprobe'
    tests = {
        'dry': {'condition': 'minecraft:weather_check', 'raining': False, 'thundering': False},
        'wet': {'condition': 'minecraft:inverted', 'term': {'condition': 'reference', 'name': 'schedprobe:dry'}},
        'storm': [{'condition': 'reference', 'name': 'schedprobe:wet'},
                  {'condition': 'weather_check', 'thundering': True}],
        'time': {'condition': 'time_check', 'period': 24000, 'value': {'min': 502, 'max': 505}},
        'log': {'condition': 'location_check', 'offsetX': -1, 'predicate': {
            'dimension': 'minecraft:overworld', 'position': {'x': 20.5, 'y': {'min': 169}, 'z': 20.5},
            'block': {'blocks': '#minecraft:logs', 'state': {'axis': 'x'}},
            'biomes': ['minecraft:desert', 'minecraft:badlands']}},
        'solid': {'condition': 'location_check', 'predicate': {'block': {'blocks': 'stone'}}},
        'player': {'condition': 'minecraft:entity_properties', 'entity': 'this', 'predicate': {
            'type': 'minecraft:player', 'location': {'dimension': 'minecraft:overworld'}}},
        'gear': {'condition': 'entity_properties', 'entity': 'this', 'predicate': {'equipment': {
            'mainhand': {'items': ['apple', 'bread'], 'count': 1},
            'offhand': {'items': '#minecraft:logs', 'predicates': {'custom_data': {'tree': 1}}}}}},
        'score': {'condition': 'minecraft:entity_scores', 'entity': 'this',
                  'scores': {'wxtest': {'min': 12, 'max': 13}}},
        'combined': {'condition': 'all_of', 'terms': [
            {'condition': 'reference', 'name': 'schedprobe:' + name}
            for name in ('time', 'log', 'dry', 'player', 'score')]},
        'cycle': {'condition': 'reference', 'name': 'schedprobe:cycle'},
    }
    (pack / 'predicate').mkdir(parents=True)
    (pack.parents[1] / 'pack.mcmeta').write_text(json.dumps({'pack': {
        'description': 'weather and predicate tests', 'pack_format': 94}}), encoding='utf8')
    for name, body in tests.items():
        (pack / 'predicate' / (name + '.json')).write_text(json.dumps(body), encoding='utf8')
    (pack / 'item_modifier').mkdir()
    modifier = {'function': 'minecraft:set_count', 'count': 1, 'add': True,
                'conditions': [{'condition': 'minecraft:reference', 'name': 'schedprobe:wet'}]}
    (pack / 'item_modifier/conditional.json').write_text(json.dumps(modifier), encoding='utf8')


def run(p, args):
    world = prepare_world(p.out, args.world_dir.resolve())
    predicates(world)
    clear = 'rain=false thunder=false clear=true ticks='
    storm = 'rain=true thunder=false clear=false ticks='
    thunder = 'rain=true thunder=true clear=false ticks='
    probe = '/weatherprobe '
    cycle = '/gamerule doWeatherCycle '

    def first(expect):
        expect('freeze', cycle + 'false', 'now set to: false')
        expect('clear', '/weather clear 700t', 'Set the weather to clear')
        expect('old', probe + 'status', clear + '700/0/0')
        expect('dry', '/execute if predicate schedprobe:dry', 'Test passed, count: 1')
        expect('not_wet', '/execute unless predicate schedprobe:wet', 'Test passed, count: 1')
        expect('modifier.setup', '/item replace entity ProbeA mainhand with apple', 'Replaced mainhand')
        expect('gear.offhand', '/item replace entity ProbeA offhand with oak_log[custom_data={tree:1,tall:1}]',
               'Replaced offhand')
        expect('gear.matches', '/execute if predicate schedprobe:gear', 'Test passed, count: 1')
        expect('gear.selector', '/execute if entity @a[predicate=schedprobe:gear]', 'Test passed, count: 1')
        expect('modifier.dry', '/item modify entity ProbeA mainhand schedprobe:conditional', 'No items were modified')
        expect('time.pause', '/gamerule advance_time false', 'now set to: false')
        expect('time.set', '/time set 24503', 'Set the time to 503')
        expect('time', '/execute if predicate schedprobe:time', 'Test passed')
        expect('block', '/setblock 20 169 20 oak_log[axis=x]', 'Changed the block')
        expect('biome', '/fillbiome 20 169 20 20 169 20 desert', '1 biome entry/entries set')
        expect('location', '/execute positioned 21.5 169.5 20.5 if predicate schedprobe:log', 'Test passed')
        expect('unloaded', '/execute positioned 32768 169 0 unless predicate schedprobe:solid', 'is not loaded')
        expect('score.setup', '/scoreboard objectives add wxtest dummy', "Added objective 'wxtest'")
        expect('score.unset', '/execute unless predicate schedprobe:score', 'Test passed')
        expect('score.value', '/scoreboard players set ProbeA wxtest 13', 'to 13')
        expect('player', '/execute if predicate schedprobe:player', 'Test passed')
        expect('selector.active', '/execute if entity @a[predicate=schedprobe:score,predicate=!schedprobe:wet]',
               'Test passed, count: 1')
        expect('selector.invalid', '/execute unless entity @a[name=Nobody,predicate=!schedprobe:cycle]',
               'Cyclic predicate reference')
        expect('combined', '/execute positioned 21.5 169.5 20.5 store result storage wx:state matched int 1'
               ' if predicate schedprobe:combined', 'Test passed, count: 1')
        expect('stored', '/data get storage wx:state matched', 'contents: 1')
        expect('score.cleanup', '/scoreboard objectives remove wxtest', "Removed objective 'wxtest'")
        expect('time.resume', '/gamerule advance_time true', 'now set to: true')
        expect('cycle', '/execute unless predicate schedprobe:cycle', 'Cyclic predicate reference')
        expect('rain.veto', probe + 'policy rain', 'policy=rain')
        expect('rain.reject', '/weather thunder 300t', 'Weather change cancelled')
        expect('rain.no_partial', probe + 'status',
               clear + '700/0/0 events=rain/COMMAND/true/false/false;')
        expect('thunder.veto', probe + 'policy thunder', 'policy=thunder')
        expect('thunder.reject', '/execute store success storage wx:state changed int 1 run weather thunder 222t',
               'Weather change cancelled')
        expect('thunder.result', '/data get storage wx:state changed', 'contents: 0')
        expect('thunder.no_partial', probe + 'status', clear + '700/0/0 events='
               'rain/COMMAND/true/false/false;thunder/COMMAND/true/false/false;')
        expect('nested', probe + 'policy nested', 'policy=nested')
        expect('nested.rain', '/weather rain 901t', 'Set the weather to rain')
        reply = expect('nested.no_recursion', probe + 'status', storm + '0/901/901 events=rain/COMMAND/true')
        # The generic chat decoder emits the text and a raw fallback for each NBT component.
        events = reply.partition(' | ')[0].partition('events=')[2]
        p.check('first.nested.once', events == 'rain/COMMAND/true/false/false;', events)
        expect('wet', '/execute if predicate schedprobe:wet unless predicate schedprobe:storm', 'Test passed')
        expect('selector.changed', '/execute unless entity @a[predicate=schedprobe:dry]', 'Test passed')
        expect('modifier.wet', '/item modify entity ProbeA mainhand schedprobe:conditional', 'Modified 1 item(s)')
        expect('gear.changed', '/execute unless predicate schedprobe:gear', 'Test passed')
        expect('modifier.value', '/execute if items entity ProbeA mainhand apple', 'Test passed, count: 2')
        expect('cmd.thunder', '/weather thunder 702t', 'Set the weather to rain & thunder')
        expect('predicate.storm', '/execute if predicate schedprobe:storm', 'Test passed')
        expect('cmd.both', probe + 'status', thunder + '0/702/702')
        expect('plugin.reject_policy', probe + 'policy rain', 'policy=rain')
        expect('plugin.reject', probe + 'rain false',
               thunder + '0/702/702 events=rain/PLUGIN/false/true/true;')
        expect('plugin.accept', probe + 'policy accept', 'policy=accept')
        expect('plugin.thunder_off', probe + 'thunder false',
               storm + '0/702/0 events=thunder/PLUGIN/false/true/true;')
        expect('plugin.force_clear', probe + 'clear_ticks 400', clear + '400/0/0')
        expect('plugin.bad_time', probe + 'rain_ticks -1', 'rejected Weather duration must not be negative')
        expect('plugin.intact', probe + 'status', clear + '400/0/0')
        expect('retime', probe + 'policy retime', 'policy=retime')
        expect('retime.reject', '/weather rain 90t', 'Weather change cancelled')
        expect('retime.preserved', probe + 'status', clear + '400/129/0')
        expect('persist.accept', probe + 'policy accept', 'policy=accept')
        expect('persist.thunder', probe + 'thunder true', thunder + '0/129/0 events=rain/PLUGIN/true/false/false;'
               'thunder/PLUGIN/true/false/false;')
        expect('persist.rain_ticks', probe + 'rain_ticks 723', thunder + '0/723/0')
        expect('persist.thunder_ticks', probe + 'thunder_ticks 241', thunder + '0/723/241')

    def second(expect):
        expect('frozen', '/gamerule doWeatherCycle', 'currently set to: false')
        expect('saved', probe + 'status', thunder + '0/723/241')
        expect('saved.predicate', '/execute if predicate schedprobe:storm', 'Test passed')
        expect('persist.clear', probe + 'clear_ticks 768', clear + '768/0/0')
        expect('persist.rain', probe + 'rain_ticks 391', clear + '768/391/0')
        expect('persist.thunder', probe + 'thunder_ticks 124', clear + '768/391/124')

    def third(expect, bot):
        def step(name, ticks, target, events):
            expect(name + '.step', f'/tick step {ticks}', f'Stepping {ticks} tick(s) while frozen')
            line = probe + 'status'
            reply = ''

            def complete():
                nonlocal reply
                text, _ = p.run(bot, line, 'WEATHER rain=', 4.0)
                reply = text.partition(' | ')[0]
                return target in reply and reply.partition(' events=')[2] == events

            key = 'third.' + name + '.observed'
            ok = wait_until(complete, 8.0)
            p.result['commands'][key] = {'cmd': line, 'ok': ok, 'text': reply[:360]}
            p.check(key, ok, reply)

        expect('frozen', '/gamerule doWeatherCycle', 'currently set to: false')
        expect('saved', probe + 'status', clear + '768/391/124')
        expect('saved.predicate', '/execute if predicate schedprobe:dry', 'Test passed')
        expect('release', probe + 'clear_ticks 0', clear + '0/391/124')
        expect('resume.clear', '/weather clear 300t', 'Set the weather to clear')
        expect('resume.rain', '/weather rain 8t', 'Set the weather to rain')
        expect('resume.frozen', probe + 'status', storm + '0/8/8')
        expect('ticks.pause', '/tick freeze', 'Froze the game')
        expect('resume.cycle', cycle + 'true', 'now set to: true')
        expect('natural.policy', probe + 'policy rain', 'policy=rain')
        step('natural.rain_veto', 8, storm + '0/12000/168000', 'rain/NATURAL/false/true/false;')
        step('natural.no_retry', 3, storm + '0/11997/167997', 'rain/NATURAL/false/true/false;')
        expect('natural.setup', '/weather thunder 15t', 'Set the weather to rain & thunder')
        expect('natural.thunder_time', probe + 'thunder_ticks 1', thunder + '0/15/1')
        expect('natural.veto', probe + 'policy thunder', 'policy=thunder')
        step('natural.thunder_veto', 1, thunder + '0/14/12000', 'thunder/NATURAL/false/true/true;')
        expect('natural.thunder_retry', probe + 'thunder_ticks 1', thunder + '0/14/1')
        expect('natural.accept', probe + 'policy accept', 'policy=accept')
        step('natural.thunder_off', 1, storm + '0/13/168000', 'thunder/NATURAL/false/true/true;')
        expect('natural.rain_time', probe + 'rain_ticks 1', storm + '0/1/168000')
        expect('natural.retime', probe + 'policy retime', 'policy=retime')
        step('natural.new_timer', 1, storm + '0/129/168000', 'rain/NATURAL/false/true/false;')
        expect('natural.rain_retry', probe + 'rain_ticks 1', storm + '0/1/168000')
        expect('natural.nested', probe + 'policy nested', 'policy=nested')
        step('natural.expired', 1, clear + '0/168000/0', 'rain/NATURAL/false/true/false;')
        expect('ticks.resume', '/tick unfreeze', 'Unfroze the game')

    boot(p, args, world, 'first', first)
    boot(p, args, world, 'second', second)
    boot(p, args, world, 'third', third, with_bot=True)


def main():
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', required=True, type=Path)
    parser.add_argument('--world-dir', required=True, type=Path)
    parser.add_argument('--classes', default=os.pathsep.join(
        str(root / 'java' / part / 'build' / 'classes') for part in ('rt', 'demo')))
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    out = args.out.resolve()
    if out.exists() and any(out.iterdir()):
        parser.error('Provide an empty --out directory')
    out.mkdir(exist_ok=True, parents=True)
    args.plugins = compile_plugin(out, args.classes, root, 'weather-probe', 'WeatherStateProbe')
    p = Probe(out, 0)
    try:
        run(p, args)
    except Exception as exc:
        import traceback
        traceback.print_exc()
        p.check('completed', False, repr(exc))
    p.result.update({'checks_count': len(p.result['checks']), 'failed': p.failed, 'pass': not p.failed})
    (out / 'result.json').write_text(json.dumps(p.result, ensure_ascii=False, indent=2), encoding='utf8')
    print(json.dumps({'pass': not p.failed, 'checks': len(p.result['checks']), 'failed': p.failed}))
    return int(bool(p.failed))


if __name__ == '__main__':
    raise SystemExit(main())
