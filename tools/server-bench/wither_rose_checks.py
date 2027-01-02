"""Wither roses from committed skull kills, with cancelled growth and unpublished items."""
from __future__ import annotations
import json
from pathlib import Path
import time
import functional_probe as fp
from dragon_battle_probe import check
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from wither_checks import ADMIN, BUILDER

CASES=('dirt','noloot','sand','soil','nether','edit','commit','cancel','stone','occupied',
       'nogrief','interfere','support','veto','replace','blast','playerrevive','player','revive')


def state(admin, operation='state', **expected):
    reply=command(admin,'/roseprobe '+operation,'WR ').decode('utf8','replace')
    row=dict(pair.split('=',1) for pair in reply.split('WR ',1)[1].split(' end',1)[0].split())
    expected['errors']='-'
    for key,value in expected.items():
        text=str(value).lower() if isinstance(value,bool) else str(value)
        check(row.get(key)==text,operation,key,text,row)
    return row


def wait(admin, predicate, timeout=9.):
    deadline=time.monotonic()+timeout
    while True:
        row=state(admin)
        if predicate(row):
            return row
        check(time.monotonic()<deadline,'unsettled',row)
        time.sleep(.085)


def trial(admin,join,runner,case):
    if case.startswith('player') and runner is None:
        runner=join(BUILDER)
        fp.wait_initial_sync(runner)
        command(admin,'/gamemode survival '+BUILDER,'Survival')
        tp(admin,runner,(.5,-59.,.5),ADMIN)
    grief='false' if case=='nogrief' else 'true'
    command(admin,'/gamerule mobGriefing '+grief,'is now set to: '+grief)
    if case=='noloot':
        command(admin,'/gamerule doMobLoot false','is now set to: false')
    command(admin,'/difficulty normal','The difficulty has been set to')
    state(admin,case,mode=case,boss=False,hits=0,deaths=0,forms=0,drops=0)
    if not case.startswith('player'):
        command(admin,'/summon cow .5 -59 .5','Summoned new')
    command(admin,'/summon wither .5 -59 9.5','Summoned new')
    locked=wait(admin,lambda r:int(r['deaths'])>=1)
    wait(admin,lambda r:int(r['tick'])>=int(locked['tick'])+5)
    revived=case.endswith('revive')
    form=not revived and case not in ('stone','occupied','nogrief')
    item=not revived and (not form or case in ('cancel','support','interfere','veto','replace'))
    published=item and case!='veto'
    expected={'occupied':'SHORT_GRASS','interfere':'GOLD_BLOCK','edit':'POPPY'}.get(
            case,'AIR' if item or revived else 'WITHER_ROSE')
    floor={'sand':'SOUL_SAND','soil':'SOUL_SOIL','stone':'STONE','nether':'NETHERRACK','support':'STONE'}.get(case,'DIRT')
    row=state(admin,mode=case,dead=not revived,hits=1,deaths=1,forms=int(form),general=int(form),
              drops=int(item),order='-D'+'F'*int(form)+'I'*int(item),tile=expected,floor=floor,
              roses=int(published and case!='replace'),public=published,
              item='DIAMOND' if case=='replace' else ('WITHER_ROSE' if published else '-'),
              count=2 if case=='replace' else int(published))
    command(admin,'/difficulty peaceful','The difficulty has been set to')
    wait(admin,lambda r:r['boss']=='false')
    if case=='noloot':
        command(admin,'/gamerule doMobLoot true','is now set to: true')
    return row,runner


def run(args):
    out=stage(args,'wither-rose',ADMIN)
    compile_plugin(out,Path(__file__).with_name('wither-rose-plugin'),'WitherRoseProbe')
    report={}
    with server(out,args,'roses',ADMIN,properties={'difficulty':'peaceful'},MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        fp.wait_initial_sync(admin)
        command(admin,'/gamemode creative '+ADMIN,'Creative')
        tp(admin,admin,(11.5,-59.,7.5),ADMIN)
        runner=None
        for case in (args.cases.split(',') if args.cases else CASES):
            report[case],runner=trial(admin,join,runner,case)
            print('PASS',case,report[case]['order'],report[case]['tile'],report[case]['item'],flush=True)
    path=out/'result.json'
    path.write_text(json.dumps(report,indent=2)+'\n',encoding='utf8')
    print('PASS',len(report),'wither rose checks',path,flush=True)


if __name__=='__main__':
    parser=arguments(__doc__)
    parser.add_argument('--cases',help='Comma-separated scenario names for targeted retries')
    run(parser.parse_args())
