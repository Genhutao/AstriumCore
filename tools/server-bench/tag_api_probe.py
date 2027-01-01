#!/usr/bin/env python3
"""Paper API and command tag views on a real protocol 774 server with two players."""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path

from command_probe import Probe, fp
from isolated_command_probe import boot, compile_plugin, prepare_world


def fixture(world):
    pack = world / 'datapacks' / 'tagcheck'
    pack.mkdir(parents=True)
    (pack / 'pack.mcmeta').write_text(json.dumps({'pack': {
        'pack_format': 94, 'description': 'tag membership probe'}}), encoding='utf8')

    def write(directory, name, values, *, namespace='tagcheck', replace=False):
        path = pack / 'data' / namespace / 'tags' / directory / (name + '.json')
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps({'replace': replace, 'values': values}), encoding='utf8')
        return path

    loot = pack / 'data' / 'tagcheck' / 'loot_table'
    loot.mkdir(parents=True)
    (loot / 'simple.json').write_text(json.dumps({'pools': [{'rolls': 1, 'bonus_rolls': 2, 'entries': [
        {'type': 'minecraft:item', 'name': 'minecraft:apple', 'weight': 1, 'quality': -2},
        {'type': 'minecraft:item', 'name': 'minecraft:diamond', 'weight': 0, 'quality': 1}]}]}), encoding='utf8')
    (loot / 'seeded.json').write_text(json.dumps({'pools': [{'rolls': 5, 'entries': [
        {'type': 'minecraft:item', 'name': 'minecraft:carrot', 'functions': [
            {'function': 'minecraft:set_count', 'count': {'type': 'minecraft:uniform', 'min': 2, 'max': 12}}]}]}]}),
        encoding='utf8')
    write('block', 'oak_logs', ['birch_log'], namespace='minecraft', replace=True)
    write('block', 'mixed', ['#minecraft:oak_logs', 'spruce_log'])
    write('item', 'mixed', ['#minecraft:coals', 'diamond'])
    write('block', 'cycle', ['#tagcheck:cycle'])
    write('item', 'cycle', ['#tagcheck:cycle'])
    write('entity_type', 'watched', ['#tagcheck:actors'])
    write('entity_type', 'cycle', ['#tagcheck:cycle'])
    write('entity_type', 'invalid', ['minecraft:not_registered'])
    return write('entity_type', 'actors', ['player', {'id': 'minecraft:unknown', 'required': False}])


def run(p, args):
    world = prepare_world(p.out, args.world_dir.resolve())
    actors = fixture(world)

    def phase(expect, bot):
        other = p.run_bot('ProbeB', 2, timeout=90, deadline_s=240)
        try:
            fp.wait_initial_sync(other, timeout=120)
            p.check('second.joined', other.entity_id is not None)
            expect('api.active', '/tagcheck active', 'TAGCHECK PASS active')
            expect('entity.all', '/execute if entity @e[type=#tagcheck:watched]', 'Test passed, count: 2')
            expect('entity.spaces', '/execute if entity @a[ type = #tagcheck:watched , name = ! ProbeA ]',
                   'Test passed, count: 1')
            expect('entity.invert', '/execute unless entity @a[type=!#tagcheck:watched]', 'Test passed, count: 1')
            expect('entity.cycle', '/execute if entity @e[type=#tagcheck:cycle]', 'Cyclic entity_type tag')
            expect('entity.invalid', '/execute if entity @e[type=#tagcheck:invalid]', 'Unknown entity_type member')
            expect('entity.unknown', '/execute if entity @e[type=#tagcheck:absent]', 'Unknown entity type tag')
            expect('entity.fork', '/execute as @e[ type = #tagcheck:watched ] if dimension overworld',
                   'Test passed, count: 2')
            expect('entity.nested', '/execute as @e[ type = #tagcheck:watched , name = ProbeA ] '
                   'if entity @s[ name = ProbeA ]', 'Test passed, count: 1')
            # The selected executor owns subsequent permission checks, including selectors.
            expect('entity.nonop', '/execute as @e[ type = #tagcheck:watched , name = ProbeB ] '
                   'if entity @s[ name = ProbeB ]', 'do not have permission to use entity selectors')
            p.expect('tags.nonop.direct', other, '/execute if entity @a[type=#tagcheck:watched]',
                     'do not have permission')

            expect('blocks.setup', '/fill 15 161 7 17 161 7 oak_log', 'Successfully filled 3 block(s)')
            expect('blocks.birch', '/setblock 16 161 7 birch_log[axis=x]', 'Changed the block')
            expect('blocks.spruce', '/setblock 17 161 7 spruce_log[axis=y]', 'Changed the block')
            expect('blocks.override', '/execute if block 16 161 7 #oak_logs', 'Test passed, count: 1')
            expect('blocks.not_original', '/execute unless block 15 161 7 #oak_logs', 'Test passed, count: 1')
            expect('blocks.mix', '/execute if block 16 161 7 #tagcheck:mixed[axis=x]', 'Test passed, count: 1')
            expect('blocks.copy', '/clone 15 161 7 17 161 7 15 161 8 filtered #tagcheck:mixed normal',
                   'Successfully cloned 2 block(s)')
            expect('blocks.replace', '/fill 15 161 8 17 161 8 diamond_block replace #tagcheck:mixed[axis=y]',
                   'Successfully filled 1 block(s)')
            expect('blocks.cycle', '/fill 15 161 8 17 161 8 emerald_block replace #tagcheck:cycle',
                   'Cyclic block tag')
            expect('blocks.unchanged', '/execute if block 16 161 8 birch_log[axis=x]', 'Test passed, count: 1')
            expect('blocks.changed', '/execute if block 17 161 8 diamond_block', 'Test passed, count: 1')
            expect('blocks.skipped', '/execute if block 15 161 8 air', 'Test passed, count: 1')
            expect('items.coal', '/give @s charcoal 3', 'Gave')
            expect('items.diamond', '/give @s diamond 2', 'Gave')
            expect('items.mix', '/execute if items entity @s container.* #tagcheck:mixed', 'Test passed, count: 5')
            expect('items.count', '/clear @s #tagcheck:mixed 0', 'Found 5 matching item(s)')
            expect('items.cycle', '/clear @s #tagcheck:cycle', 'Cyclic item tag')
            expect('items.unchanged', '/execute if items entity @s container.* #tagcheck:mixed', 'Test passed, count: 5')
            expect('loot.api', '/tagcheck loot', 'TAGCHECK PASS loot', 60)
            expect('loot.fill', '/tagcheck loot-fill', 'TAGCHECK PASS loot-fill')
            expect('pack.disable', '/datapack disable tagcheck', 'Disabled data pack tagcheck')
            expect('loot.disabled', '/tagcheck loot-off', 'TAGCHECK PASS loot-off')
            expect('api.disabled', '/tagcheck disabled', 'TAGCHECK PASS disabled')
            expect('entity.disabled', '/execute if entity @a[type=#tagcheck:watched]', 'Unknown entity type tag')
            expect('blocks.restored', '/execute if block 15 161 7 #oak_logs', 'Test passed, count: 1')
            expect('blocks.removed', '/execute if block 16 161 7 #tagcheck:mixed', 'Unknown block tag')
            expect('items.removed', '/execute unless items entity @s container.* #tagcheck:mixed',
                   'Test passed, count: 1')
            expect('pack.enable', '/datapack enable tagcheck first', 'Enabled data pack tagcheck')
            expect('api.enabled', '/tagcheck enabled', 'TAGCHECK PASS enabled')
            expect('loot.enabled', '/tagcheck loot-on', 'TAGCHECK PASS loot-on')
            expect('entity.enabled', '/execute if entity @a[type=#tagcheck:watched]', 'Test passed, count: 2')
            expect('blocks.enabled', '/execute if block 16 161 7 #tagcheck:mixed', 'Test passed, count: 1')
            expect('items.enabled', '/execute if items entity @s container.* #tagcheck:mixed', 'Test passed, count: 5')
            expect('nbt.mark', '/tag ProbeB add tagged', "Added tag 'tagged' to ProbeB")
            expect('nbt.tags', '/execute if entity @a[ type = #tagcheck:watched , nbt = { Tags: [ "tagged" ] } ]',
                   'Test passed, count: 1')
            expect('nbt.invert', '/execute if entity @a[nbt=!{Tags:["tagged"]}, nbt={playerGameType:1}]',
                   'Test passed, count: 1')
            expect('nbt.give', '/item replace entity @s mainhand with apple[custom_data={v:5,notes:["a,]","b"]}] 2',
                   'Replaced mainhand of ProbeA with 2 apple')
            expect('nbt.held', '/data get entity @s SelectedItem.components."minecraft:custom_data".v',
                   'following entity data: 5')
            expect('nbt.inventory', '/data get entity @s Inventory[{Slot:0b}].components."minecraft:custom_data".notes[0]',
                   'following entity data: "a,]"')
            expect('nbt.match', '/execute if entity @a[nbt={Inventory:[{Slot:0b, components:'
                   '{"minecraft:custom_data":{notes:["b","a,]"]}}}]},nbt={SelectedItem:{count:2}}]',
                   'Test passed, count: 1')
            expect('nbt.strict', '/execute unless entity @a[nbt={Inventory:[{Slot:0}]}]', 'Test passed, count: 1')
            expect('nbt.selected', '/execute if entity @s[nbt={SelectedItem:{id:"minecraft:apple"}}]',
                   'Test passed, count: 1')
            expect('nbt.invalid', '/item clear @a[nbt=!{Unsupported:2}] mainhand', 'Unsupported entity NBT field')
            expect('nbt.readback', '/data get entity @s SelectedItem.count', 'following entity data: 2')
            expect('nbt.write', '/item replace entity @a[nbt={Tags:["tagged"]}] mainhand with stick 4',
                   'Replaced mainhand of ProbeB with 4 stick')
            expect('nbt.verify', '/data get entity ProbeB SelectedItem.id', 'following entity data: "minecraft:stick"')
            expect('nbt.others', '/data get entity @s SelectedItem.id', 'following entity data: "minecraft:apple"')
            expect('api.selectors', '/tagcheck selectors', 'TAGCHECK PASS selectors')
            expect('progress.none', '/execute if entity @a[advancements={story/mine_stone=false}]',
                   'Test passed, count: 2')
            expect('progress.grant', '/advancement grant ProbeB only minecraft:story/mine_stone get_stone',
                   'Granted criterion get_stone for minecraft:story/mine_stone to ProbeB.')
            expect('api.granted', '/tagcheck granted', 'TAGCHECK PASS granted')
            expect('progress.done', '/execute if entity @e[advancements={story/mine_stone=true}]',
                   'Test passed, count: 1')
            expect('progress.criterion', '/execute if entity @a[ advancements = { minecraft:story/mine_stone = '
                   '{ get_stone = true }, story/root = false } ]', 'Test passed, count: 1')
            expect('progress.missing', '/execute if entity @a[advancements={story/mine_stone={get_stone=false}}]',
                   'Test passed, count: 1')
            expect('progress.unknown', '/item clear @a[advancements={story/mine_stone={unknown=false}}] mainhand',
                   'unknown criterion unknown')
            expect('progress.unchanged', '/data get entity ProbeB SelectedItem.count', 'following entity data: 4')
            expect('progress.revoke', '/advancement revoke @a[advancements={story/mine_stone=true}] only '
                   'minecraft:story/mine_stone get_stone', 'Revoked criterion get_stone for minecraft:story/mine_stone')
            expect('progress.revoked', '/execute unless entity @a[advancements={story/mine_stone=true}]',
                   'Test passed, count: 1')
            expect('loot.barrel', '/setblock 14 161 11 barrel', 'Changed the block')
            expect('loot.marker', '/item replace block 14 161 11 container.0 with emerald[custom_data={flag:7}]',
                   'Replaced')
            expect('loot.original', '/execute if items block 14 161 11 container.0 emerald[custom_data~{flag:7}]',
                   'Test passed, count: 1')
            expect('loot.live', '/tagcheck loot-live', 'TAGCHECK PASS loot-live')
            expect('loot.contents', '/execute if items block 14 161 11 container.* diamond', 'Test passed, count: 5')
            expect('loot.untouched', '/execute if items block 14 161 11 container.0 emerald[custom_data~{flag:7}]',
                   'Test passed, count: 1')
            expect('loot.ender', '/execute if items entity @s enderchest.* diamond', 'Test passed, count: 5')
            expect('loot.player', '/execute if items entity @s container.* diamond', 'Test passed, count: 7')
            expect('loot.held', '/data get entity @s SelectedItem.components."minecraft:custom_data".v',
                   'following entity data: 5')
            actors.write_text(json.dumps({'values': ['#minecraft:arrows']}), encoding='utf8')
            expect('reload', '/reload', 'Reload complete.')
            expect('api.changed', '/tagcheck changed', 'TAGCHECK PASS changed')
            expect('entity.changed', '/execute unless entity @a[type=#tagcheck:watched]', 'Test passed, count: 1')
            expect('entity.changed-negative', '/execute if entity @a[type=!#tagcheck:watched]', 'Test passed, count: 2')
        finally:
            other.close()

    boot(p, args, world, 'tags', phase, with_bot=True)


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
    args.plugins = compile_plugin(out, str(out / 'classes'), root, 'tag-api-probe', 'TagApiProbe',
                                  extra_sources=('LootApiChecks.java',))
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
