"""Real player, real light engine, ordinary spawn cadence. Compare the same room under different rules."""
from __future__ import annotations

import json
from pathlib import Path
import time

import functional_probe as fp
from mob_probe import parse_add_entity
from nether_portal_checks import check, tp
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN = 'LightWitness'


def report(admin, mode=''):
    body = command(admin, '/naturalprobe' + (' ' + mode if mode else ''), 'NL ').decode('utf8', 'replace')
    row = dict(pair.split('=',1) for pair in body.split('NL ',1)[1].split(' end',1)[0].split())
    check(row['error'] == '-', 'spawn listener', row)
    for key in ('tick','count','accepted','rejected','first','level'):
        row[key] = int(row[key])
    return row


def fill(admin, box, name):
    command(admin, '/fill ' + box + ' ' + name, 'Successfully filled', 30)


def rule(admin, key, on):
    value = str(on).lower()
    command(admin, '/gamerule ' + key + ' ' + value, 'is now set to: ' + value)


def run(args):
    out = stage(args, 'natural-light', ADMIN)
    compile_plugin(out, Path(__file__).parent / 'natural-light-plugin', 'NaturalLightProbe')
    result = {}
    with server(out, args, 'natural', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        rule(admin, 'doMobSpawning', False)
        rule(admin, 'doDaylightCycle', False)
        command(admin, '/time set 6000', 'Set the time')
        command(admin, '/difficulty normal', 'The difficulty has been set')
        command(admin, '/weather clear', 'clear')
        tp(admin, admin, (.5, 225., .5), ADMIN)
        floor = lambda name: fill(admin, '-42 224 -42 42 224 42', name)
        roof = lambda name: fill(admin, '-42 228 -42 42 228 42', name)

        def biome(name):
            for x in range(-44,44,24):
                command(admin, f'/fillbiome {x} 220 -44 {min(x+23,43)} 231 43 {name}', 'biome', 30)

        def trial(name, expect, *, sample=None, ticks=200, accept=False):
            start = len(admin.packets)
            first = report(admin, 'admit_' + name if accept else name)
            if sample is not None:
                check(first['sample'] == sample, name, 'control light differs', first)
            rule(admin,'doMobSpawning',True)
            command(admin, f'/tick sprint {ticks}t', 'Sprinting for', 30)
            deadline = time.monotonic() + 35
            while time.monotonic() < deadline:
                row = report(admin)
                if row['tick'] - first['tick'] >= ticks:
                    break
                time.sleep(.04)
            else:
                raise AssertionError((name, 'tick timeout', first, row))
            rule(admin,'doMobSpawning',False)
            row = report(admin)
            check((row['count'] > 0) == expect, name, 'spawn outcome', row)
            check(row['count'] == row['rejected'] + int(accept), name, 'event count', row)
            if expect:
                check(float(row['closest']) > 24**2, name, 'proximity', row)
                if sample:
                    sky, block = sample.split('/')
                    check(row['sky'] == sky+'/'+sky and row['light'] == block+'/'+block,
                          name, 'callback light', row)
                if not accept:
                    check(not any(p[0]==1 and parse_add_entity(p[1])['id']==row['first']
                                  for p in admin.packets[start:]), name, 'vetoed spawn on wire', row)
                else:
                    check(admin.wait_packet(lambda p: p[0]==1 and parse_add_entity(p[1])['id']==row['accepted'],
                                            8, start), name, 'accepted spawn missing', row)
            result[name] = row
            print('PASS',name,row['sample'],row['count'],row['types'],row['closest'],flush=True)

        floor('stone')
        roof('tinted_glass')
        for box in ['-42 225 -42 42 227 -42','-42 225 42 42 227 42',
                    '-42 225 -41 -42 227 41','42 225 -41 42 227 41']:
            fill(admin,box,'tinted_glass')
        biome('plains')
        trial('closed', True, sample='0/0')
        floor('glowstone')
        trial('lit', False, sample='0/14')
        floor('stone')
        trial('dark_again', True, sample='0/0')
        rule(admin,'spawnMonsters',False)
        trial('monsters_off',False,sample='0/0')
        rule(admin,'spawnMonsters',True)
        command(admin,'/difficulty peaceful','The difficulty has been set')
        trial('peaceful',False,sample='0/0')
        command(admin,'/difficulty normal','The difficulty has been set')
        biome('deep_dark')
        trial('no_monsters_biome',False,sample='0/0')
        biome('swamp')
        for block in ('glass','oak_leaves[persistent=true]','stone_slab[type=bottom]','bedrock'):
            floor(block)
            trial(block.split('[')[0],False)
        floor('stone_slab[type=top]')
        trial('upper_slab',True,sample='0/0')
        floor('stone')
        # An eight-block grid of actual torches also exercises both sides
        # of the x=0 and z=0 signed chunk seams, not just emitting floors.
        for x in range(-40,41,8):
            for z in range(-40,41,8):
                if x or z:
                    command(admin,f'/setblock {x} 225 {z} torch','Changed the block')
        trial('torches',False,sample='0/14')
        fill(admin,'-41 225 -41 41 225 41','air')
        trial('removed_torches',True,sample='0/0')
        roof('air')
        trial('noon',False,sample='15/0')
        floor('grass_block')
        biome('plains')
        trial('pasture',True,sample='15/0',ticks=1200,accept=True)
        check(set(result['pasture']['types'].split(',')) <= {'SHEEP','COW','PIG','CHICKEN','HORSE','DONKEY'},
              'plains weights',result['pasture'])
        floor('stone')
        command(admin,'/time set 18000','Set the time')
        second = join('Nearby')
        fp.wait_initial_sync(second)
        tp(admin,second,(24.5,225.,.5),ADMIN)
        command(admin, '/setworldspawn -30 225 0', 'Set the world spawn point to')
        trial('night_pair',True,sample='15/0',ticks=500,accept=True)
        before = result['night_pair']
        check(before['farm']=='true' and before['monster']=='true','both admitted mobs',before)
        # Keep the same chunks loaded. Moving down in Y isolates the distance
        # test from horizontal chunk tracking and all chunk-unload behavior.
        tp(admin,admin,(.5,68.,.5),ADMIN)
        near = report(admin)
        check(near['monster']=='true','second player protects monster',near)
        tp(admin,second,(24.5,68.,.5),ADMIN)
        command(admin,'/tick sprint 1000t','Sprinting for',30)
        deadline = time.monotonic() + 35
        while time.monotonic() < deadline:
            far = report(admin)
            if far['tick'] - near['tick'] >= 1000:
                break
            time.sleep(.04)
        check(far['tick']-near['tick']>=1000 and far['farm']=='true' and far['monster']=='false',
              'only distant monsters may despawn',far)
        result['far_farm'] = far
        print('PASS far_farm',near['farm'],near['monster'],far['farm'],far['monster'],flush=True)
    path = out / 'result.json'
    path.write_text(json.dumps(result,indent=2) + '\n',encoding='utf8')
    print('PASS',len(result),'natural light checks',path,flush=True)


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
