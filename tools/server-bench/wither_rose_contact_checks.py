"""Protocol 774 live flower contact and saved-section regression, including Paper callbacks."""
from __future__ import annotations
import json
from pathlib import Path
import time

from dragon_battle_probe import check
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from wither_checks import ADMIN, BUILDER, prepare

REST=(-19.5,-59.,-19.5)
CENTER=(-15.5,-59.,-15.5)
EDGE=(-16.29,-59.,-16.29)
WIDE=(-16.52,-59.,-16.52)


def state(admin, operation='state', **expected):
    reply=command(admin,'/touchrose '+operation,'RC ').decode('utf8','replace')
    row=dict(pair.split('=',1) for pair in reply.split('RC ',1)[1].split(' end',1)[0].split())
    expected['errors']='-'
    for key,value in expected.items():
        check(row.get(key)==str(value),operation,key,value,row)
    return row


def wait(admin,predicate,seconds=9.):
    deadline=time.monotonic()+seconds
    while True:
        row=state(admin)
        if predicate(row):
            return row
        check(time.monotonic()<deadline,'timeout',row)
        time.sleep(.08)


def after(admin,ticks):
    then=int(state(admin)['tick'])+ticks
    return wait(admin,lambda r:int(r['tick'])>=then,max(ticks*.14,8))


def contact(admin,runner,case):
    tp(admin,runner,REST,ADMIN)
    if case in ('creative','spectator'):
        command(admin,'/gamemode '+case+' '+BUILDER,case.title())
    if case=='peaceful':
        command(admin,'/difficulty peaceful','The difficulty has been set to')
    state(admin,case,mode=case,block='AIR' if case=='off' else 'WITHER_ROSE')
    tp(admin,runner,WIDE if case in ('outside','wide') else EDGE if case=='edge' else CENTER,ADMIN)
    if case in ('strong','outside','clear','remove','off','deny','reject','peaceful','creative','spectator'):
        row=after(admin,9)
        check((int(row['in'])>0)==(case not in ('outside','off','spectator')),'contact',case,row)
        check((int(row['effects'])>0)==(case in ('reject','remove')),'potion count',case,row)
        if case=='strong':
            check(int(row['left'])>40 and row['level']=='2','strong lost',row)
        else:
            check(int(row['left'])==0 and float(row['hp'])==20,'unexpected damage',row)
        if case in ('clear','remove'):
            check(row['block']=='AIR' and int(row['in'])==1,'reentrant remove',row)
        if case in ('creative','spectator'):
            tp(admin,runner,REST,ADMIN)
            command(admin,'/gamemode survival '+BUILDER,'Survival')
        if case=='peaceful':
            tp(admin,runner,REST,ADMIN)
            command(admin,'/difficulty normal','The difficulty has been set to')
        return row
    row=wait(admin,lambda r:int(r['hits'])>=(3 if case in ('veto','center') else 1))
    if case=='center':
        check(int(row['minGap'])>=10,'rose reset damage bypassed cooldown',row)
    if case=='veto':
        check(0<int(row['minGap'])<10,'cancelled hit armed cooldown',row)
    check(row['level']=='0' and 0<int(row['left'])<=41 and row['grant']=='40' and int(row['effects'])>=1,
          'incorrect wither I',case,row)
    check((float(row['hp'])==20)==(case=='veto'),'health',row)
    if case=='edge':
        removed=state(admin,'uproot',block='AIR')
        detached=wait(admin,lambda r:int(r['left'])==0)
        check(removed['in']==detached['in'],'callbacks after removal',removed,detached)
        row['expired']=detached['tick']
        command(admin,'/setblock -16 -59 -16 minecraft:wither_rose','Changed the block')
        again=wait(admin,lambda r:int(r['in'])>int(detached['in']) and int(r['left'])>0)
        command(admin,'/setblock -16 -59 -16 minecraft:air','Changed the block')
        row['reindexed']=again['tick']
    return row


def run(args):
    out=stage(args,'wither-rose-contact',ADMIN)
    compile_plugin(out,Path(__file__).with_name('wither-rose-contact-plugin'),'WitherRoseContactProbe')
    report={}
    for label in ('initial','restored'):
        with server(out,args,label,ADMIN,properties={'difficulty':'normal'},MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
            runner=prepare(admin,join)
            if label=='initial':
                modes=('off','outside','deny','reject','clear','remove','peaceful','creative','spectator',
                       'strong','veto','edge','wide','center')
            else:
                modes=('persist',)
            for case in modes:
                row=report[case]=contact(admin,runner,case)
                print('PASS',case,row['in'],row['effects'],row['hits'],row['hp'],flush=True)
            tp(admin,runner,REST,ADMIN)
            if label=='initial':
                command(admin,'/save-all flush','Saved')
                continue
            for kind,id in (('cow','cow'),('immune','wither_skeleton')):
                state(admin,kind)
                command(admin,'/summon '+id+' -15.5 -59 -15.5','Summoned new')
                row=wait(admin,lambda r:int(r['in'])>=1 and (kind=='immune' or int(r['hits'])>0))
                if kind=='immune':
                    check(int(row['effects'])==int(row['left'])==0,'immune',row)
                else:
                    check(row['level']=='0' and float(row['hp'])<10.,'cow health',row)
                report[kind]=row
                print('PASS',kind,row['in'],row['hits'],row['hp'],flush=True)
    path=out/'result.json'
    path.write_text(json.dumps(report,indent=2)+'\n',encoding='utf8')
    print('PASS',len(report),'rose contact checks',path,flush=True)


if __name__=='__main__':
    run(arguments(__doc__).parse_args())
