"""Fortress monster mix, headroom, skull drops and melee in a non-operator survival session."""
from __future__ import annotations

import json
import os
import subprocess
from pathlib import Path
import time

import functional_probe as fp
from arrow_checks import arrow_spawns, removed
from command_probe import wait_until
from dimension_probe import parse_sync_pos
from dragon_battle_probe import attack, check
from heavy_join_probe import parse_item_entity_data
from natural_dimension_probe import enter, fill, rule
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN, HUNTER='FortressWitness','FortressHunter'


def paper(admin, operation='state', **expected):
    raw=command(admin, '/fortressprobe '+operation, 'FT ').decode('utf8','replace')
    row=dict(pair.split('=',1) for pair in raw.split('FT ',1)[1].split(' end',1)[0].split())
    expected.update(errors='-',op='false')
    for key,value in expected.items():
        check(row.get(key)==str(value),operation,key,value,row)
    return row


def poll(admin, predicate, timeout=12):
    limit=time.monotonic()+timeout
    while True:
        row=paper(admin)
        if predicate(row):
            return row
        check(time.monotonic()<limit,'unsettled',row)
        time.sleep(.12)


def goto(admin, bot, point):
    start=len(bot.packets)
    command(admin,'/execute in the_nether run tp '+bot.name+' '+' '.join(map(str,point)),'Teleported')
    check(bot.wait_packet(lambda p:p[0]==0x46 and parse_sync_pos(p[1])[1:]==point,15,start),
          'position',point,bot.error)
    bot.move(*point)
    command(bot,'/list',ADMIN)


def heads(bot,start):
    return [item for pid,body,_ in bot.packets[start:] if pid==0x61 and
            (item:=parse_item_entity_data(body)) and item['item_id']==1234]


def sample(admin,bot,mode):
    low=mode=='low'
    fill(admin,'NETHER','2 97 2 14 97 14','bedrock' if low else 'air')
    paper(admin,mode)
    start=len(bot.packets)
    rule(admin,'doMobSpawning',True)
    poll(admin,lambda r:int(r['total'])>=30 and int(r['kinds'])>=(4 if low else 5),25)
    rule(admin,'doMobSpawning',False)
    row=paper(admin,kinds=4 if low else 5)
    for key in ('blaze','piglin','skeleton','magma'):
        check(int(row[key])>0,'missing species',key,row)
    check((int(row['swords'])==0)==low,'two-block clearance',row)
    check(not arrow_spawns(bot,start,146),'cancelled candidate reached network')
    print('PASS',mode,row['total'],flush=True)
    return row


def hunt(admin,bot,mode):
    paper(admin,'admit')
    start=len(bot.packets)
    before=len(admin.packets)
    rule(admin,'doMobSpawning',True)
    row=poll(admin,lambda r:int(r['id'])>0)
    rule(admin,'doMobSpawning',False)
    wire=int(row['id'])
    paper(admin,weapon='STONE_SWORD')
    sword=fp.vi(wire)+bytes((0,1))+fp.vi(921)+bytes(2)
    check(wait_until(lambda:any(pid==0x64 and bytes(body)==sword for pid,body,_ in bot.packets[start:]),4),
          'stone sword',wire)
    check([x[0] for x in arrow_spawns(bot,start,146)]==[wire] and not arrow_spawns(admin,before,146),
          'actor visibility',row)
    if mode=='veto':
        paper(admin,'contact')
        poll(admin,lambda r:int(r['hits'])>=2)
        paper(admin,hits=2,effects=1,hp=19.,left=0)
        poll(admin,lambda r:int(r['effects'])==2)
        confirmed=paper(admin,raw=8.,hits=3,effects=2,applied=200)
        check(0<int(confirmed['left'])<=200,'Wither I duration',confirmed)
        poll(admin,lambda r:int(r['decay'])>0)
    pos=poll(admin,lambda r:(float(r['x'])-8.5)**2+(float(r['z'])-8.5)**2<5.)
    if mode=='norule':
        rule(admin,'doMobLoot',False)
    paper(admin,mode)
    if mode=='veto':
        attack(bot,wire)
        first=poll(admin,lambda r:r['deaths']=='1')
        paper(admin,id=wire,skulls=1,xp=5,ground=0)
        check(not heads(bot,start) and not removed(bot,start,wire),'veto emitted a head',first)
        paper(admin,'kill')
        poll(admin,lambda r:int(r['tick'])>=int(first['tick'])+20)
    attack(bot,wire)
    poll(admin,lambda r:r['id']=='0' and int(r['deaths'])>0)
    dropped=mode=='veto'
    skulls=int(mode in ('veto','edit'))
    result=paper(admin,skulls=skulls,xp=0 if mode=='norule' else 5,
                 deaths=1+int(dropped),ground=int(dropped))
    check(wait_until(lambda:removed(bot,start,wire),5),'missing removal',result)
    if dropped:
        check(wait_until(lambda:heads(bot,start),5),'missing skull',result)
        drops=heads(bot,start)
        check(len(drops)==1 and drops[0]['count']==1,'wrong skull count',drops)
        goto(admin,bot,(float(pos['x']),95.,float(pos['z'])))
        paper(admin,'pickup')
        poll(admin,lambda r:r['bag']=='1' and r['ground']=='0')
        check(not heads(admin,before),'other dimension received skull')
    else:
        check(not heads(bot,start),'vetoed drop published',mode,heads(bot,start))
    if mode=='norule':
        rule(admin,'doMobLoot',True)
    print('PASS',mode,flush=True)
    return result


def session(out,args,report,custom=False):
    name='custom' if custom else 'natural'
    with server(out,args,name,ADMIN,properties={'difficulty':'normal'},
                MCCHAJIAN_MOBS_DISABLE='1', MCCHAJIAN_MOBS_SPAWN_FAST='1') as (admin,join):
        fp.wait_initial_sync(admin)
        rule(admin,'doMobSpawning',False)
        bot=join(HUNTER)
        fp.wait_initial_sync(bot)
        if not custom:
            enter(admin,bot,'NETHER')
            fill(admin,'NETHER','2 94 2 14 94 14','nether_bricks')
            for mode in ('low','pool'):
                report[mode]=sample(admin,bot,mode)
        command(admin,'/gamemode survival '+HUNTER,'Survival')
        if custom:
            paper(admin,bag=1)
        for mode in (('custom',) if custom else ('norule','edit','veto')):
            goto(admin,bot,(8.5,95.,8.5))
            report[mode]=hunt(admin,bot,mode)


def run(args):
    out=stage(args,'wither-fortress',ADMIN)
    plugin=Path(__file__).with_name('wither-fortress-plugin')
    _,dependencies=compile_plugin(out,plugin,'WitherFortressProbe')
    classes=out/'loot-check'
    cp=os.pathsep.join((str(args.classes.resolve()),dependencies))
    subprocess.run(['javac','--release','21','-encoding','UTF-8','-proc:none','-cp',cp,'-d',str(classes),
                    str(plugin/'WitherLootCheck.java')],check=True)
    subprocess.run(['java','-XX:ActiveProcessorCount=2','-Xmx160m','-cp',os.pathsep.join((str(classes),cp)),
                    'com.mcchajian.rt.bukkit.WitherLootCheck'],cwd=out,check=True)
    report={}
    session(out,args,report)
    # A supplied empty loot table disables the built-in fallback even with
    # enough Looting to guarantee a skull in the previous unmodified world.
    table=out/'world/datapacks/no-head/data/minecraft/loot_table/entities/wither_skeleton.json'
    table.parent.mkdir(parents=True,exist_ok=True)
    table.write_text('{"type":"minecraft:entity","pools":[]}',encoding='utf8')
    session(out,args,report,True)
    path=out/'result.json'
    path.write_text(json.dumps(report,indent=2)+'\n',encoding='utf8')
    print('PASS',len(report),'fortress checks',path,flush=True)
    return report


if __name__=='__main__':
    run(arguments(__doc__).parse_args())
