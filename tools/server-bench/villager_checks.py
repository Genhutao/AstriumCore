"""Protocol 774 villager identity, workstation, spawn and persistence probes."""
from __future__ import annotations

import copy
import json
import shutil
import tempfile
from pathlib import Path
import time
import uuid

import functional_probe as fp
import worldgen_probe as terrain
from arrow_checks import arrow_spawns, meta
from command_probe import wait_until
from dragon_battle_probe import check
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from potion_checks import expect

ADMIN, WITNESS = 'VillageAdmin', 'VillageWitness'
KINDS = 'DESERT JUNGLE PLAINS SAVANNA SNOW SWAMP TAIGA'.split()
JOBS = ('NONE ARMORER BUTCHER CARTOGRAPHER CLERIC FARMER FISHERMAN FLETCHER LEATHERWORKER '
        'LIBRARIAN MASON NITWIT SHEPHERD TOOLSMITH WEAPONSMITH').split()


def paper(bot, op='state', **expected):
    data = command(bot,'/villageprobe '+op,'VP ').decode('utf8','replace')
    row = dict(token.split('=',1) for token in data.split('VP ',1)[1].split(' end',1)[0].split())
    return expect(row,error='-',**expected)


def until(bot, predicate, timeout=7):
    end = time.monotonic()+timeout
    while True:
        row = paper(bot)
        if predicate(row):
            return row
        check(time.monotonic()<end,'waiting for resident',row)
        time.sleep(.1)


def check_wire(viewer, start, row, *, first=False, shaken=False):
    wire = int(row['wire'])
    if first:
        def matching():
            spawns=arrow_spawns(viewer,start,139)
            return [entry for entry in spawns if entry[0]==wire and entry[1]==row['uuid']]
        check(wait_until(matching,4), 'resident UUID',row,arrow_spawns(viewer,start,139))
    expect_job=bytes([18,18,KINDS.index(row['kind']),JOBS.index(row['job']),int(row['level']),255])
    def seen():
        return any(part.endswith(expect_job) and (not shaken or
                   part[:2]==bytes([17,1]) and 0<part[2]<=40) for part in meta(viewer,start,wire))
    check(wait_until(seen,4),'villager metadata',row,meta(viewer,start,wire))


def controls(args,rows):
    out=stage(args,'villager',ADMIN)
    compile_plugin(out,Path(__file__).with_name('villager-plugin'),'VillagerProbe')
    with server(out,args,'state',ADMIN,MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        fp.wait_initial_sync(admin)
        watcher=join(WITNESS)
        fp.wait_initial_sync(watcher)
        rows['registries']=paper(admin,'registries')
        command(admin,'/fill -6 150 -6 6 150 6 stone','Successfully filled')
        command(admin,'/fill -2 150 -2 2 154 2 glass hollow','Successfully filled')
        tp(admin,admin,(3.5,151.,.5),ADMIN)
        tp(admin,watcher,(4.5,151.,1.5),ADMIN)
        paper(admin,'mode reject')
        starts=[(b,len(b.packets)) for b in (admin,watcher)]
        command(admin,'/summon villager .5 151 .5','cancelled by CreatureSpawnEvent')
        rows['veto']=paper(admin,count=0,wire='-',veto=1,reason='COMMAND')
        time.sleep(.24)
        check(not any(arrow_spawns(b,s,139) for b,s in starts),'cancelled resident visible')
        paper(admin,'mode pending')
        command(admin,'/summon villager .5 151 .5','Summoned new')
        row=paper(admin,count=1,kind='TAIGA',job='ARMORER',level=4,xp=0,origin='COMMAND')
        rows['spawn']=row
        check(uuid.UUID(row['uuid']).version==4,'bad UUID',row)
        for b,s in starts:
            check_wire(b,s,row,first=True)
        rows['invalid']=paper(admin,'invalid',job='ARMORER',level=4,xp=0)
        for i,job in enumerate(JOBS):
            kind=KINDS[i%len(KINDS)]
            level=i%5+1
            starts=[(b,len(b.packets)) for b in (admin,watcher)]
            row=paper(admin,f'set {kind} {job} {level} 7 1',kind=kind,job=job,level=level,xp=7,stocks=1)
            rows['set_'+job]=row
            for b,s in starts:
                check_wire(b,s,row)
        before=len(admin.packets)
        rows['shake']=paper(admin,'shake')
        check_wire(admin,before,row,shaken=True)
        rows['book']=paper(admin,'book',level=4,xp=78,stocks=1)
        row=rows['book']
        late=join('LateWitness')
        fp.wait_initial_sync(late)
        tp(admin,late,(3.5,151.,1.5),ADMIN)
        check_wire(late,0,row,first=True)
    path=out/'world/mobs.dat'
    check(path.read_bytes()[:8]==b'MCMOB15\n' and path.stat().st_size>262144,'missing villager storage')
    with server(out,args,'reload',ADMIN,MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        fp.wait_initial_sync(admin)
        tp(admin,admin,(3.5,151.,.5),ADMIN)
        old=row['uuid']
        row=until(admin,lambda v:v.get('uuid')==old)
        rows['reload']=expect(row,job='WEAPONSMITH',kind='DESERT',xp=78,level=4,stocks=1,origin='COMMAND')
        check_wire(admin,0,row,first=True)
        rows['verify']=paper(admin,'verify',uuid=old)
        command(admin,'/summon villager -1 151 .5','Summoned new')
        rows['second']=paper(admin,'pick '+old,uuid=old,count=2)
        uidset={x[1] for x in arrow_spawns(admin,0,139)}
        check(wait_until(lambda:len({x[1] for x in arrow_spawns(admin,0,139)})==2,4),'duplicate village IDs',uidset)
    return out


def village(args, rows):
    args.out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.out) as fresh:
        fixture = copy.copy(args)
        fixture.world_dir = Path(fresh)
        (fixture.world_dir / 'region').mkdir()
        shutil.copyfile(args.world_dir/'level.dat',fixture.world_dir/'level.dat')
        terrain.patch_leveldat(fixture.world_dir,noise=True,spawn=(7,89,-13))
        check(terrain.leveldat_seed(fixture.world_dir)==2357701890557313181,'wrong fixture seed')
        out = stage(fixture,'village',ADMIN)
    compile_plugin(out,Path(__file__).with_name('villager-plugin'),'VillagerProbe')
    (out/'veto-first.flag').touch()
    with server(out,args,'first',ADMIN) as (admin,join):
        fp.wait_initial_sync(admin)
        tp(admin,admin,(7.5,89.,-12.5),ADMIN)
        rows['farm']=paper(admin,'farm')
        row=until(admin,lambda v:int(v['births'])>=4)
        rows['cancel-generation']=expect(row,births=4,count=3,veto=1,origin='CHUNK_GEN',reason='CHUNK_GEN')
        occupants=dict(v.split('~') for v in row['residents'].split(','))
        check(sorted(occupants.values())==['ARMORER','FARMER','TOOLSMITH'],'two houses',row)
        for uid,job in occupants.items():
            actor=paper(admin,'pick '+uid,origin='CHUNK_GEN',job=job,level=1,xp=0)
            check_wire(admin,0,actor,first=True)
            rows['generated_'+job]=actor
        sites={k:(v['home'],v['site']) for k,v in rows.items() if k.startswith('generated_')}
        check(len(sites)==3 and len(set(sites.values()))==3 and all('-' not in pair for pair in sites.values()),
              'generated points of interest',sites)
    check((out/'world/mobs.dat').read_bytes()[:8]==b'MCMOB15\n','ledger format')
    with server(out,args,'reload',ADMIN) as (admin,join):
        fp.wait_initial_sync(admin)
        tp(admin,admin,(7.5,89.,-12.5),ADMIN)
        until(admin,lambda v:v['count']=='3')
        time.sleep(1.0)
        row=paper(admin,'farm',count=3,origin='CHUNK_GEN',births=0,veto=0)
        check(dict(v.split('~') for v in row['residents'].split(','))==occupants,'duplicate resident',row)
        for uid,job in occupants.items():
            home,site=sites['generated_'+job]
            actor=paper(admin,'pick '+uid,origin='CHUNK_GEN',job=job,home=home,site=site)
            check_wire(admin,0,actor,first=True)
        rows['generation-ledger']=row
    return out


STATIONS=dict(zip((job for job in JOBS if job not in ('NONE','NITWIT')),
                  ('blast_furnace smoker cartography_table brewing_stand composter barrel fletching_table '
                   'cauldron lectern stonecutter loom smithing_table grindstone').split(),strict=True))


def work(args,rows):
    out=stage(args,'careers',ADMIN)
    compile_plugin(out,Path(__file__).with_name('villager-plugin'),'VillagerProbe')
    with server(out,args,'careers',ADMIN,MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        fp.wait_initial_sync(admin)
        command(admin,'/gamerule advance_time false','set to: false')
        command(admin,'/time set 3000','Set the time')
        command(admin,'/fill -14 150 -14 14 150 14 stone','Successfully filled')
        tp(admin,admin,(3.5,151.,3.5),ADMIN)
        command(admin,'/summon villager .5 151 .5','Summoned new')
        actor=paper(admin,job='NONE',count=1)

        def set_block(block):
            command(admin,'/setblock 1 151 0 '+block,'Changed the block')

        def career(job):
            return until(admin,lambda v:v['job']==job)

        def event():
            return until(admin,lambda v:v['careers']!='0')

        paper(admin,'mode cancel')
        set_block('composter')
        rows['career-veto']=expect(event(),job='NONE',reason='EMPLOYED')
        paper(admin,'mode changed')
        rows['stale-entity']=expect(event(),job='NONE',xp=31,reason='EMPLOYED')
        paper(admin,'set PLAINS NONE 1 0 0')
        paper(admin,'mode remove')
        rows['stale-site']=expect(event(),job='NONE',xp=0,reason='EMPLOYED')
        paper(admin,'mode replace')
        set_block('composter')
        rows['career-amended']=expect(career('BUTCHER'),reason='EMPLOYED')
        set_block('air')
        paper(admin,'mode normal')
        paper(admin,'set PLAINS NONE 1 0 0')
        for job,station in STATIONS.items():
            before=len(admin.packets)
            set_block(station)
            row=expect(career(job),reason='EMPLOYED')
            check_wire(admin,before,row)
            rows['site_'+job]=row
            if job=='LIBRARIAN':
                paper(admin,'mode cancel')
                set_block('air')
                rows['loss-veto']=expect(event(),job=job,reason='LOSING_JOB')
                paper(admin,'mode normal')
            else:
                set_block('air')
            rows['loss_'+job]=expect(career('NONE'),reason='LOSING_JOB')
        paper(admin,'set PLAINS NITWIT 1 0 0')
        set_block('composter')
        time.sleep(2.3)
        rows['nitwit']=paper(admin,job='NITWIT')
        paper(admin,'set PLAINS NONE 1 0 0')
        career('FARMER')
        paper(admin,'set PLAINS FARMER 1 8 2')
        set_block('air')
        time.sleep(.25)
        rows['trade-lock']=paper(admin,job='FARMER',xp=8,stocks=2)
        command(admin,'/time add 24000','Added 24000')
        rows['daily-reset']=expect(until(admin,lambda r:r['stocks']=='0'),xp=8,job='FARMER')
        paper(admin,'set PLAINS FARMER 1 8 2')
        command(admin,'/time set 3000','Set the time')
        rows['day-rewind']=expect(until(admin,lambda r:r['stocks']=='0'),xp=8,job='FARMER')

        # A three-high obstacle requires navigation around it; a trading
        # resident must remain in place and must not claim a workstation.
        paper(admin,'set PLAINS NONE 1 0 0')
        paper(admin,'mode normal')
        paper(admin,'trading true')
        command(admin,'/fill 3 151 -2 3 153 2 stone','Successfully filled')
        command(admin,'/setblock 7 151 0 composter','Changed the block')
        time.sleep(.7)
        rows['trading']=paper(admin,job='NONE',x=actor['x'],z=actor['z'],careers=0)
        paper(admin,'trading false')
        row=career('FARMER')
        check(float(row['x'])>5.5 and abs(float(row['z'])-.5)<2.,'navigation',row)
        rows['work-path']=row
        command(admin,'/summon villager 6.5 151 1.5','Summoned new')
        time.sleep(2.35)
        second=paper(admin,count=2)
        names=[x.split('~')[-1] for x in second['residents'].split(',')]
        check(sorted(names)==['FARMER','NONE'],'duplicate workstation',second)
        rows['exclusive']=second
        command(admin,'/time set 17000','Set the time')
        command(admin,'/setblock 8 151 1 lectern','Changed the block')
        time.sleep(2.3)
        second=paper(admin,count=2)
        names=[x.split('~')[-1] for x in second['residents'].split(',')]
        check(sorted(names)==['FARMER','NONE'],'working at night',second)
        rows['night']=second
        command(admin,'/time set 3000','Set the time')
        rows['second-worker']=until(admin,lambda r:'~LIBRARIAN' in r['residents'])
    return out


def restock(args,rows):
    out=stage(args,'villager-trade-day',ADMIN)
    compile_plugin(out,Path(__file__).with_name('villager-plugin'),'VillagerProbe')
    with server(out,args,'first',ADMIN,MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        fp.wait_initial_sync(admin)
        command(admin,'/gamerule advance_time false','set to: false')
        command(admin,'/time set 3000','Set the time')
        command(admin,'/fill -6 150 -6 6 150 6 stone','Successfully filled')
        tp(admin,admin,(3.5,151.,3.5),ADMIN)
        command(admin,'/setblock 1 151 0 composter','Changed the block')
        command(admin,'/summon villager .5 151 .5','Summoned new')
        worker=until(admin,lambda r:r['job']=='FARMER')
        uid=worker['uuid']
        rows['catalog']=paper(admin,'trades',stocks=0,uses=0)
        time.sleep(.2)
        paper(admin,'mode deny')
        paper(admin,'use',uses=1)
        rows['deny']=expect(until(admin,lambda r:int(r['refills'])>=1),uses=1,stocks=0)
        paper(admin,'mode normal')
        rows['first']=expect(until(admin,lambda r:int(r['refills'])>=1),uses=0,stocks=1)
        paper(admin,'use',uses=1)
        command(admin,'/time set 5399','Set the time')
        time.sleep(.5)
        rows['cooldown']=paper(admin,uses=1,stocks=1,refills=1)
        command(admin,'/time set 5400','Set the time')
        rows['second']=expect(until(admin,lambda r:int(r['refills'])==2),uses=0,stocks=2)
        paper(admin,'use',uses=1)
        command(admin,'/time set 8400','Set the time')
        time.sleep(.5)
        rows['daily-cap']=paper(admin,uses=1,stocks=2,refills=2)
    with server(out,args,'reload',ADMIN,MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        fp.wait_initial_sync(admin)
        tp(admin,admin,(3.5,151.,3.5),ADMIN)
        until(admin,lambda r:r.get('uuid')==uid)
        rows['persisted-cap']=paper(admin,'trades',uses=1,stocks=2,refills=0)
        command(admin,'/time set 17000','Set the time')
        command(admin,'/time add 24000','Added 24000')
        rows['night']=expect(until(admin,lambda r:r['stocks']=='0'),uses=1,refills=0)
        command(admin,'/time set 27000','Set the time')
        rows['next-day']=expect(until(admin,lambda r:r['refills']=='1'),uses=0,stocks=1)
        paper(admin,'set PLAINS FARMER 1 8 1')
        command(admin,'/setblock 1 151 0 air','Changed the block')
        paper(admin,'use',uses=1)
        command(admin,'/time set 30000','Set the time')
        time.sleep(.4)
        rows['no-station']=paper(admin,job='FARMER',uses=1,stocks=1,refills=1)
        command(admin,'/setblock 1 151 0 composter','Changed the block')
        rows['reclaimed']=expect(until(admin,lambda r:r['refills']=='2'),uses=0,stocks=2)
    return out


def memory(args,rows):
    out=stage(args,'villager-home',ADMIN)
    compile_plugin(out,Path(__file__).with_name('villager-plugin'),'VillagerProbe')
    with server(out,args,'first',ADMIN,MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        fp.wait_initial_sync(admin)
        command(admin,'/gamerule advance_time false','set to: false')
        command(admin,'/time set 3000','Set the time')
        command(admin,'/fill -8 150 -6 8 150 6 stone','Successfully filled')
        tp(admin,admin,(3.5,151.,3.5),ADMIN)
        command(admin,'/setblock -5 151 -3 red_bed[part=head,facing=west]','Changed')
        command(admin,'/setblock -4 151 -3 red_bed[part=foot,facing=west]','Changed')
        command(admin,'/setblock 2 151 0 composter','Changed')
        command(admin,'/summon villager .5 151 .5','Summoned new')
        home='-5,151,-3'
        station='2,151,0'
        actor=until(admin,lambda r:r['job']=='FARMER' and r['home']==home)
        rows['assigned']=expect(actor,site=station,pending='-')
        uid=actor['uuid']
        rows['invalid']=paper(admin,'badsite',home=home,site=station)
        rows['remember']=paper(admin,'trust 17',trust=17,prices=2)
        rows['clear-home']=paper(admin,'home',home='-',site=station)
        rows['set-home']=paper(admin,'home -4.9 151.2 -2.9',home=home)
        rows['clear-site']=paper(admin,'jobsite',site='-',job='FARMER')
        rows['set-site']=paper(admin,'jobsite 2 151 0',site=station,job='FARMER')
        command(admin,'/time set 17000','Set the time')
        def here(r):
            return (float(r['x'])+4.5)**2+(float(r['z'])+2.5)**2<1.5
        rows['night-walk']=until(admin,here)
        rows['trust-manual']=paper(admin,'set PLAINS LIBRARIAN 1 0 0',trust=17,prices=2,site='-')
        rows['trust-unemployed']=paper(admin,'set PLAINS NONE 1 0 0',trust=17,prices=0)
        rows['clear-candidate']=paper(admin,'candidate',pending='-')
        rows['set-candidate']=paper(admin,'candidate 2 151 0',pending=station)
        command(admin,'/time set 3000','Set the time')
        rows['trust-auto']=expect(until(admin,lambda r:r['job']=='FARMER'),trust=17,prices=2,site=station)
        command(admin,'/setblock 2 151 0 air','Changed')
        rows['trust-loss']=expect(until(admin,lambda r:r['job']=='NONE'),trust=17,prices=0,site='-')
    with server(out,args,'reload',ADMIN,MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        fp.wait_initial_sync(admin)
        tp(admin,admin,(3.5,151.,3.5),ADMIN)
        until(admin,lambda r:r.get('uuid')==uid)
        rows['trust-reload']=paper(admin,'trust',trust=17,prices=0,home=home)
        command(admin,'/setblock -4 151 -3 air','Changed')
        rows['bed-removed']=until(admin,lambda r:r['home']=='-')
        command(admin,'/setblock -4 151 -3 blue_bed[part=foot,facing=west]','Changed')
        time.sleep(2.4)
        rows['mixed-bed']=paper(admin,home='-')
        command(admin,'/setblock -4 151 -3 red_bed[part=foot,facing=west]','Changed')
        rows['bed-rebuilt']=until(admin,lambda r:r['home']==home)
    return out


SUITES={'controls':controls,'village':village,'work':work,'restock':restock,'memory':memory}


def run(args):
    total=0
    for name in args.suites:
        rows={}
        out=SUITES[name](args,rows)
        (out/'result.json').write_text(json.dumps(rows,indent=2)+'\n',encoding='utf8')
        print('PASS',len(rows),name,'checks',out/'result.json',flush=True)
        total+=len(rows)
    print('PASS',total,'villager checks',flush=True)


if __name__=='__main__':
    parser=arguments(__doc__)
    parser.add_argument('--suites',nargs='+',choices=SUITES,default=list(SUITES))
    run(parser.parse_args())
