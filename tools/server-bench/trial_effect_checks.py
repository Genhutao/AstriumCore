"""Protocol 774 and Paper regression for on-hit and on-death trial effects."""
from __future__ import annotations

import json
import struct
from pathlib import Path
import time

import functional_probe as fp
from arrow_checks import arrow_spawns, meta
from command_probe import wait_until
from dragon_battle_probe import check
from mob_effect_checks import ADMIN, RUNNER, scene, give
from nether_portal_checks import tp
from player_death_probe import orb_values, respawn
from paper_probe_host import arguments, command, compile_plugin, server, stage
from potion_checks import expect


def paper(admin, action='state', **expected):
    text = command(admin, '/trialprobe ' + action, 'TE ').decode('utf8', 'replace')
    row = dict(piece.split('=', 1) for piece in text.split('TE ', 1)[1].split(' end', 1)[0].split())
    return expect(row, errors='-', **expected)


def await_state(admin, test, timeout=5):
    until = time.monotonic() + timeout
    while True:
        row = paper(admin)
        if test(row):
            return row
        check(time.monotonic() < until, 'waiting for', row)
        time.sleep(.1)


def cow(admin, x, dim=''):
    prefix = f'/execute in {dim} run ' if dim else '/'
    command(admin, prefix + f'fill {x-1} 151 -1 {x+1} 157 1 glass hollow', 'Successfully filled')
    command(admin, prefix + f'summon cow {x+.5} 152 0.5', 'Summoned new')
    return f'@e[type=cow,x={x+.5},y=152,z=0.5,distance=..2,limit=1]'


def slime_packets(markers, row):
    expected = set() if row['ids'] == '-' else set(map(int,row['ids'].split(',')))
    for bot, start in markers:
        def matched():
            entries = arrow_spawns(bot,start,117)
            return {e[0] for e in entries} == expected and all(
                bytes((16,1,2,255)) in meta(bot,start,wire) for wire in expected)
        if not expected:
            time.sleep(.3)
        check(wait_until(matched, 4 if expected else .2), 'slime wire', row,
              arrow_spawns(bot,start,117), [meta(bot,start,w) for w in expected])


def oozing(admin, runner, rows):
    victim = cow(admin,2)
    give(admin,victim,'oozing 60')
    for mode in ('revive','veto'):
        paper(admin,'mode ' + mode)
        starts = [(b,len(b.packets)) for b in (runner,admin)]
        give(admin,victim,'instant_damage 1 2')
        row = await_state(admin, lambda v:v['deaths'] == '1')
        count = 2 if mode == 'veto' else 0
        rows[mode] = expect(row,slimes=count,vetoed=count,alive=0)
        slime_packets(starts,row)
        time.sleep(.6)
    for x, mode, count in [(6,'first',1),(10,'reward',3)]:
        victim = cow(admin,x)
        give(admin,victim,'oozing 60 5')
        paper(admin,'mode ' + mode)
        starts = [(b,len(b.packets)) for b in (runner,admin)]
        give(admin,victim,'instant_damage 1 2')
        row = await_state(admin,lambda v:v['deaths'] == '1')
        rows[mode] = expect(row,slimes=2,vetoed=1 if mode=='first' else 0,alive=count,y=152.5,origin='NORMAL')
        slime_packets(starts,row)


def infest_player(admin, runner, rows):
    give(admin,RUNNER,'infested infinite 2')
    for mode in ('shield','veto','allow'):
        paper(admin,'mode ' + mode)
        starts = [(b,len(b.packets)) for b in (admin,runner)]
        row = paper(admin,'hurt 200')
        check(int(row['attempts']) == int(row['hits']), 'event count', row)
        rows['infest_' + mode] = row
        if mode == 'shield':
            expect(row,attempts=200,moving=0,fish=0,hp=20.)
        else:
            check(1 <= int(row['fish']) <= 2 and float(row['hp']) < 20, 'offspring', row)
            expect(row,vetoed=0 if mode=='allow' else row['fish'],moving=row['fish'] if mode=='allow' else 0)
        for viewer, start in starts:
            if mode == 'allow':
                check(wait_until(lambda:len(arrow_spawns(viewer,start,114)) == int(row['fish']),4), 'fish', row)
            else:
                check(not arrow_spawns(viewer,start,114),'veto leak',row)
    command(admin, '/effect clear ' + RUNNER,'Removed every effect')


def limits(admin,runner,rows):
    command(admin,'/gamerule max_entity_cramming','currently set to: 24')
    command(admin,'/gamerule max_entity_cramming -1','expected an integer >= 0')
    command(admin,'/gamerule minecraft:max_entity_cramming 2147483647','now set to: 2147483647')
    paper(admin,'limit 1')
    command(admin,'/gamerule maxEntityCramming','currently set to: 1')
    start=paper(admin)
    for label,amount in [('limited',1),('full',0),('unlimited',2)]:
        if label=='limited':
            victim=cow(admin,14)
        else:
            if label=='unlimited':
                command(admin,'/gamerule max_entity_cramming 0','now set to: 0')
            command(admin,'/summon cow 14.5 152 0.5','Summoned new')
        give(admin,victim,'oozing 30')
        paper(admin,'mode '+label)
        starts=[(b,len(b.packets)) for b in (admin,runner)]
        give(admin,victim,'instant_damage 1 4')
        row=await_state(admin,lambda v:v['deaths']=='1')
        rows[label]=expect(row,slimes=amount,alive=int(start['alive'])+amount)
        slime_packets(starts,row)
        start=row
    paper(admin,'limit 9')


def wind_frame(bot,start):
    current=lambda:[data for pid,data,_ in bot.packets[start:] if pid==0x24]
    check(wait_until(lambda:bool(current()),3),'missing burst',start)
    frames=current()
    check(len(frames)==1,'duplicated burst',len(frames))
    body=frames[0]
    x,y,z,radius,blocks,push=struct.unpack_from('>dddfiB',body)
    impulse=struct.unpack_from('>ddd',body,33) if push else None
    particle,off=fp.read_vi(body,57 if push else 33)
    sound,off=fp.read_vi(body,off)
    check(3<=radius<=5 and blocks>=0 and particle==26 and sound==211 and body[off:]==bytes([0]),
          'burst shape',body.hex(),x,y,z,radius,blocks,push,particle,sound)
    return (x,y,z),radius,blocks,impulse


def wind(admin,runner,rows):
    def clear():
        command(admin,'/setblock -3 155 -4 stone','Changed the block')
        command(admin,'/fill -3 151 -4 3 155 2 air','Successfully filled')
    tp(admin,runner,(2.5,151.,.5),ADMIN)
    for mode in ('normal','windcancel','windedit','trim','overwrite','duplicate','cancelblast','wall','pig'):
        clear()
        if mode=='pig':
            command(admin,'/summon pig 3.5 151 .5','Summoned new')
        if mode=='duplicate':
            command(admin,'/setblock 13 151 0 lever[face=floor]','Changed the block')
        if mode=='wall':
            command(admin,'/fill 1 151 -2 1 155 2 stone','Successfully filled')
        else:
            command(admin,'/setblock 1 151 -1 iron_trapdoor','Changed the block')
        for item in ['-1 151 0 lever[face=floor]','0 151 -1 stone_button[face=floor]',
                     '0 151 1 oak_door[half=lower]','0 152 1 oak_door[half=upper]',
                     '-1 151 -1 candle[lit=true]']:
            command(admin,'/setblock '+item,'Changed the block')
        paper(admin,'mode '+mode)
        # Make the offset observed on a moving cow deterministic in one case.
        origin = '.84 151 .62' if mode == 'windedit' else '.5 151 .5'
        command(admin, '/summon cow ' + origin, 'Summoned new')
        target='@e[type=cow,x=.5,y=151,z=.5,distance=..2,limit=1]'
        give(admin,target,'wind_charged 60')
        rs,ad=len(runner.packets),len(admin.packets)
        give(admin,target,'instant_damage 1 3')
        row=await_state(admin,lambda v:v['deaths']=='1')
        result=wind_frame(runner,rs)
        point,radius,blocks,push=result
        other=wind_frame(admin,ad)
        # The cow is free to move between summon and damage. Measure from
        # its position at death, including both horizontal axes and half-height.
        x, y, z = map(float, row['point'].split(','))
        check(other[:3] == result[:3] and abs(point[0]-x) < 1e-6 and abs(point[2]-z) < 1e-6
              and abs(point[1]-(y+.7)) < 1e-6, 'burst', point, other, row['point'])
        count=int(mode!='wall')
        expect(row,blasts=1,impact='COW',hits=1,knocks=count,bukkit=count,levers=1,direct=count,pushed=count)
        if mode=='pig':
            expect(row,targets=1)
            row=await_state(admin,lambda v:v['moved']=='true',2)
        if mode in ('windcancel','wall'):
            check(push is None,'unexpected impulse',mode,push)
        elif mode=='windedit':
            check(push and all(abs(x-y)<1e-6 for x,y in zip(push,(.2,.35,-.15))),'edit',push)
        else:
            check(push and push[0]>.04 and push[1]>0,'missing impulse',mode,push)
        toggled='off' if mode=='cancelblast' else 'on'
        lever={'trim':'off','overwrite':'GOLD_BLOCK'}.get(mode,toggled)
        expect(row,lever=lever,button=toggled,door=toggled,upper=toggled,
               candle='on' if mode=='cancelblast' else 'off',iron='STONE' if mode=='wall' else 'off')
        if mode=='normal':
            await_state(admin,lambda v:v['button']=='off',3)
        if mode=='duplicate':
            expect(row,remoteLever='off')
        if mode=='cancelblast':
            check(blocks==0,'block cancellation ignored',blocks)
        rows['wind_'+mode]=dict(row,burst=result)
    clear()
    command(admin,'/setblock 13 151 0 air','Changed the block')
    tp(admin,runner,(.5,151.,.5),ADMIN)


def dimensions(admin,runner,rows):
    before=len(runner.packets)
    command(admin,'/gamemode creative '+RUNNER,'Creative')
    command(admin,f'/execute in the_nether run tp {RUNNER} .5 152 .5','Teleported')
    for pid in (0x50,0x46,0x2c):
        check(runner.wait_packet(lambda p:p[0]==pid,start=before,timeout=15),'switch',pid)
    runner.move(.5,152.,.5)
    command(runner,'/list',ADMIN)
    before=paper(admin,'mode remote')
    victim=cow(admin,10,'the_nether')
    prefix='/execute in the_nether run effect give ' + victim
    command(admin,prefix+' oozing 30','Applied effect')
    command(admin,prefix+' wind_charged 30','Applied effect')
    starts=[(b,len(b.packets)) for b in (admin,runner)]
    command(admin,prefix+' instant_damage 1 4','Applied effect')
    row=await_state(admin,lambda v:v['deaths']=='1')
    rows['dimension']=expect(row,slimes=2,alive=before['alive'],remote=2,origin='NETHER')
    slime_packets(starts[1:],row)
    check(not arrow_spawns(admin,starts[0][1],117),'cross-world leak',row)
    rows['dimension_wind']=wind_frame(runner,starts[1][1])
    check(not any(pid==0x24 for pid,_,_ in admin.packets[starts[0][1]:]),'cross-world burst',row)


def swarm(admin, runner, rows):
    command(admin, '/fill 10 151 -5 12 157 -3 glass hollow', 'Successfully filled')
    paper(admin, 'mode swarm')
    paper(admin, 'swarm')
    targets = '@e[type=cow,x=11.5,y=152,z=-3.5,distance=..2]'
    give(admin, targets, 'infested 30 2')
    starts = [(b,len(b.packets)) for b in (admin,runner)]
    give(admin, targets, 'instant_damage 1 2')
    row = await_state(admin,lambda v: int(v['deaths']) == 160)
    rows['swarm'] = expect(row,hits=160,origin='NORMAL')
    amount = int(row['fish'])
    check(1 <= amount <= 320, 'no on-hit proc in 160 independent rolls',row)
    for viewer,start in starts:
        check(wait_until(lambda:len(arrow_spawns(viewer,start,114)) == amount,5),
              'swarm client visibility',row,len(arrow_spawns(viewer,start,114)))


def web_events(bot,start):
    return [body for pid,body,_ in bot.packets[start:] if pid==0x2d and int.from_bytes(body[:4],'big')==3018]


def weave(admin, runner, rows):
    target='@e[type=cow,x=.5,y=151,z=-3.5,distance=..2,limit=1]'
    for mode in ('griefing','webveto','swap','web'):
        if mode in ('griefing','webveto'):
            enabled='false' if mode=='griefing' else 'true'
            command(admin,'/gamerule mob_griefing '+enabled,'is now set to: '+enabled)
        for attempt in range(5):
            # Weaving samples only 15 random cube offsets. In the rare case all
            # miss the supporting plane, repeat the death, not the assertion.
            command(admin,'/setblock -3 155 -6 stone','Changed the block')
            command(admin,'/fill -3 151 -6 3 155 -2 air','Successfully filled')
            command(admin,'/summon cow .5 151 -3.5','Summoned new')
            give(admin,target,'weaving 60')
            paper(admin,'mode '+mode)
            starts=[(b,len(b.packets)) for b in (admin,runner)]
            give(admin,target,'instant_damage 1 2')
            row=await_state(admin,lambda v:v['deaths']=='1')
            count=int(row['changes'])
            if count or mode=='griefing':
                break
        check(count==0 if mode=='griefing' else 1<=count<=3,'web count',row)
        rows[mode]=expect(row,actor='COW' if count else '-',web=count if mode=='web' else 0,
                          gold=count if mode=='swap' else 0)
        time.sleep(.2)
        for viewer,start in starts:
            check(len(web_events(viewer,start))==(count if mode=='web' else 0),'web fx',row,web_events(viewer,start))


def melee(admin, runner, rows):
    tp(admin,runner,(.5,151.,2.5),ADMIN)
    give(admin,RUNNER,'strength 60 20')
    marker=len(runner.packets)
    command(admin,'/summon cow .5 151 4.5','Summoned new')
    give(admin,'@e[type=cow,x=.5,y=151,z=4.5,distance=..2,limit=1]','oozing 60')
    paper(admin,'mode reward')
    check(wait_until(lambda:arrow_spawns(runner,marker,30),4),'missing cow')
    wire=arrow_spawns(runner,marker,30)[0][0]
    starts=[(b,len(b.packets)) for b in (admin,runner)]
    runner.send(0x19,fp.vi(wire)+fp.vi(1)+bytes(1))
    row=await_state(admin,lambda v:v['deaths']=='1')
    rows['melee']=expect(row,killer=RUNNER,slimes=2)
    slime_packets(starts,row)
    for viewer,start in starts:
        check(wait_until(lambda:bool(orb_values(viewer,start)),3),'missing XP',row)
        check(sum(n for _,n in orb_values(viewer,start))==7,'wrong XP',orb_values(viewer,start))
        items=arrow_spawns(viewer,start,71)
        expected=bytes((8,7,2))+fp.vi(fp.item_id('EMERALD'))+bytes((0,0,255))
        check(len(items)==1 and expected in meta(viewer,start,items[0][0]), 'wrong drop',items)


def player_death(admin,runner,rows):
    command(admin,'/gamerule mob_griefing false','is now set to: false')
    tp(admin,runner,(.5,151.,3.5),ADMIN)
    give(admin,RUNNER,'oozing 60')
    give(admin,RUNNER,'weaving 60')
    give(admin,RUNNER,'wind_charged 60')
    for mode in ('revive','death'):
        paper(admin,'mode '+mode)
        starts=[(b,len(b.packets)) for b in (admin,runner)]
        command(admin,'/kill '+RUNNER,'Killed '+RUNNER)
        row=await_state(admin,lambda v:v['deaths']=='1')
        rows['player_'+mode]=expect(row,slimes=0 if mode=='revive' else 2)
        if mode=='revive':
            expect(row,web=0,changes=0,blasts=0)
            slime_packets(starts,row)
        else:
            check(int(row['changes'])==int(row['web']) and int(row['web'])<=3,'player griefing',row)
            expect(row,impact='PLAYER',blasts=1)
            rows['player_wind']=wind_frame(admin,starts[0][1])
            slime_packets(starts[:1],row)
            respawn(runner)
            command(runner,'/list',ADMIN)
        time.sleep(.65)


def reload(out, args, rows):
    path = out / 'world/mobs.dat'
    check(path.read_bytes()[:8] == b'MCMOB14\n', 'missing origin7 file')
    with server(out,args,'reload',ADMIN,MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        scene(admin,join,False)
        rows['loaded'] = await_state(admin,lambda row: int(row['alive']) >= 3)
        if 'limits' in args.suites:
            command(admin,'/gamerule max_entity_cramming','currently set to: 9')
            rows['saved_limit'] = paper(admin,'limit 24')


def run(args):
    out = stage(args,'trial-fx',ADMIN)
    compile_plugin(out,Path(__file__).with_name('trial-effect-plugin'),'TrialEffectProbe')
    rows = {}
    with server(out,args,'trials',ADMIN,MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        runner = scene(admin,join)
        if 'wind' in args.suites:
            wind(admin,runner,rows)
        if 'oozing' in args.suites:
            oozing(admin,runner,rows)
        if 'limits' in args.suites:
            limits(admin,runner,rows)
        if 'infested' in args.suites:
            infest_player(admin,runner,rows)
        if 'swarm' in args.suites:
            swarm(admin,runner,rows)
        if 'weaving' in args.suites:
            weave(admin,runner,rows)
        if 'melee' in args.suites:
            melee(admin,runner,rows)
        if 'player' in args.suites:
            player_death(admin,runner,rows)
        if 'dimensions' in args.suites:
            dimensions(admin,runner,rows)
    if 'oozing' in args.suites or 'limits' in args.suites:
        reload(out,args,rows)
    (out / 'result.json').write_text(json.dumps(rows,indent=2) + '\n',encoding='utf8')
    print('PASS',len(rows),'trial effects',out / 'result.json',flush=True)


if __name__ == '__main__':
    parser=arguments(__doc__)
    suites=('wind','oozing','limits','infested','swarm','weaving','melee','player','dimensions')
    parser.add_argument('--suites',choices=suites,nargs='+',default=suites)
    run(parser.parse_args())
