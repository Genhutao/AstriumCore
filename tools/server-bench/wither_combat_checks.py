"""Protocol 774 Wither combat: AI, skull packets, Paper events, damage, effects and block changes."""
from __future__ import annotations
import json
import math
from pathlib import Path
import time
from arrow_checks import arrow_spawns, meta, removed
from command_probe import wait_until
from dragon_battle_probe import check, attack
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from wither_checks import ADMIN, boss_meta, prepare


def paper(admin, operation='state', **wanted):
    response = command(admin, '/withercombat '+operation, 'WC ').decode('utf8', 'replace')
    row = dict(pair.split('=',1) for pair in response.split('WC ',1)[1].split(' end',1)[0].split())
    wanted.update(errors='-')
    for key, value in wanted.items():
        expect = str(value).lower() if isinstance(value,bool) else str(value)
        check(row.get(key)==expect,operation,key,value,row)
    return row


def poll(admin, predicate, timeout=7):
    end = time.monotonic()+timeout
    while True:
        row=paper(admin)
        if predicate(row):
            return row
        check(time.monotonic()<end,'unsettled',row)
        time.sleep(.09)


def variants(bot, start, wire):
    return [body[2] for body in meta(bot,start,wire) if len(body)==4 and body[:2]==b'\x08\x08' and body[3]==255]


def trial(admin, bot, mode):
    difficulty=mode if mode in ('easy','hard') else 'normal'
    command(admin,'/difficulty '+difficulty,'The difficulty has been set to')
    grief = 'false' if mode in ('bodynogrief', 'bluenogriefwall') else 'true'
    command(admin,'/gamerule mobGriefing '+grief,'is now set to: '+grief)
    tp(admin, bot, (.5,-59.,.5), ADMIN)
    row=paper(admin,'begin '+mode,hp=20.0,left=0)
    start, watch=len(bot.packets), len(admin.packets)
    near=mode.startswith('body')
    command(admin, '/summon wither 0.5 -59 '+('3.5' if near else '9.5'), 'Summoned new')
    row=poll(admin,lambda row:int(row['id'])>0 and int(row['acquired'])>0)
    wire=int(row['id'])
    if near:
        attack(bot,wire)
        lock=poll(admin,lambda r:r['bodies']=='1')
        poll(admin,lambda r:int(r['tick'])>=int(lock['tick'])+25)
        if grief=='true':
            result=paper(admin,changes=3,protected=1,blocks='STONE/DIAMOND_BLOCK/AIR/BEDROCK')
        else:
            result=paper(admin,changes=0,protected=0,blocks='STONE/GOLD_BLOCK/OBSIDIAN/BEDROCK')
        return result
    if mode=='targetcancel':
        poll(admin,lambda r:int(r['acquired'])>=4)
        check(not arrow_spawns(bot,start,147),'cancelled acquisition still fired')
        return paper(admin,target=0,launched=0,y=-59.,z=9.5)
    poll(admin,lambda r:int(r['launched'])>=1)
    state=paper(admin,target=bot.entity_id)
    check(float(state['z'])<9.5 and float(state['y'])>-59,'missing pursuit',state)
    if mode=='launchcancel':
        poll(admin,lambda r:int(r['launched'])>=3)
        check(not arrow_spawns(bot,start,147),'cancelled launch leaked')
        return paper(admin,wire=0,hits=0,prime=0)
    projectile=int(state['wire'])
    charged=mode.startswith('blue') or mode=='flip'
    for observer,offset in ((bot,start),(admin,watch)):
        check(wait_until(lambda:variants(observer,offset,projectile),3),'skull metadata',mode,observer.name,state)
        shots=arrow_spawns(observer,offset,147)
        check(len(shots)==1 and shots[0][0]==projectile and shots[0][1].startswith('4d434649-5245') and
              shots[0][5]==wire,'identity',observer.name,shots,wire)
        check(variants(observer,offset,projectile)==[int(charged)],'charged flag',mode,observer.name,
              variants(observer,offset,projectile))
        if not mode.endswith('wall') and mode!='flip':
            check(abs(math.dist((0.,0.,0.),shots[0][3])-.1)<.001,'initial velocity',shots[0])
        frames=boss_meta(observer,offset,wire)
        check(any(f[1]==bot.entity_id and bot.entity_id in f[2:4] for f in frames),'heads',frames)
    if mode=='flip':
        command(admin,'/data get entity @e[type=wither_skull,limit=1] dangerous','1')
        paper(admin,'flip')
        for observer,offset in ((bot,start),(admin,watch)):
            check(wait_until(lambda:variants(observer,offset,projectile)==[1,0],3),'toggle',observer.name)
        command(admin,'/data get entity @e[type=wither_skull,limit=1] dangerous','0')
        paper(admin,'remove')
    poll(admin,lambda r:r['dead']=='true')
    for observer,offset in ((bot,start),(admin,watch)):
        check(wait_until(lambda:removed(observer,offset,projectile),3),'missing remove',observer.name)
    if mode=='flip':
        return paper(admin,hits=0,prime=0,dead=True)
    if mode.endswith('wall'):
        return paper(admin,hits=1,direct=0,prime=1,blast=int(grief=='true'),last='OBSIDIAN',
                     wall='AIR' if mode=='bluewall' else 'OBSIDIAN')
    if mode=='hitcancel':
        return paper(admin,hits=1,direct=0,prime=0,applied=0,hp=20.)
    raw={'hard':12.,'easy':5.}.get(mode,8.)
    row=paper(admin,hits=1,direct=1,prime=1,blast=0,raw=raw)
    if mode=='damagecancel':
        return paper(admin,hp=20.,applied=0,left=0)
    check(float(row['hp'])<=20.-raw,'direct damage',row)
    if mode=='easy':
        return paper(admin,applied=0,left=0)
    ticks=800 if mode=='hard' else 200
    row=paper(admin,applied=1,onset=ticks,level=1)
    if mode=='effectcancel':
        check(row['left']=='0','cancelled effect',row)
    else:
        check(0<int(row['left'])<=ticks,'missing effect',row)
    if mode=='normal':
        row=poll(admin,lambda r:int(r['decay'])>0)
        check(math.isclose(float(row['hp']),20.-raw-int(row['decay'])),'wither pulse damage',row)
    return row


def run(args):
    out=stage(args,'wither-combat',ADMIN)
    compile_plugin(out,Path(__file__).with_name('wither-combat-plugin'),'WitherCombatProbe')
    report={}
    modes=('targetcancel','launchcancel','flip','hitcancel','damagecancel','effectcancel',
           'normal','easy','hard','wall','bluecancelwall','bluenogriefwall','bluewall','bodynogrief','body')
    with server(out,args,'combat',ADMIN,properties={'difficulty':'peaceful'},MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        runner=prepare(admin,join)
        # Repeated trials can enter a fresh saturation-healing interval. Keep
        # skull damage and the first Wither pulse independently measurable.
        command(admin, '/gamerule naturalRegeneration false', 'is now set to: false')
        for mode in args.cases.split(',') if args.cases else modes:
            report[mode]=trial(admin,runner,mode)
            print('PASS',mode,flush=True)
            command(admin,'/difficulty peaceful','The difficulty has been set to')
            poll(admin,lambda row:row['id']=='0')
    path=out/'result.json'
    path.write_text(json.dumps(report,indent=2)+'\n',encoding='utf8')
    print('PASS',len(report),'wither combat checks',path,flush=True)
    return report


if __name__=='__main__':
    parser=arguments(__doc__)
    parser.add_argument('--cases',help='Comma-separated scenario names for targeted retries')
    run(parser.parse_args())
