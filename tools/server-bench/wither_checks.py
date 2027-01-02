"""Protocol 774 wither: player-built rituals, atomic callbacks, native AI, metadata and lifecycle."""
from __future__ import annotations
import json
import re
from pathlib import Path
import struct
import time
import functional_probe as fp
from arrow_checks import arrow_spawns, meta, removed
from command_probe import wait_until
from dragon_battle_probe import check, attack
from heavy_join_probe import parse_item_entity_data
from player_death_probe import orb_values
from nether_portal_checks import tp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from placement_receipt_checks import ack

ADMIN, BUILDER = 'WitherWitness', 'WitherBuilder'
EMPTY = 'aaa/aaa/aaa'
FULL = 'asa/sss/hhh'


def paper(admin, operation='state', **expected):
    raw = command(admin, '/witherprobe '+operation, 'WB ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in raw.split('WB ', 1)[1].split(' end', 1)[0].split())
    expected.update(errors='-')
    for key, val in expected.items():
        want = str(val).lower() if isinstance(val, bool) else str(val)
        check(row.get(key) == want, operation, key, val, row)
    return row


def await_state(admin, condition, timeout=6):
    deadline = time.monotonic()+timeout
    while True:
        row = paper(admin)
        if condition(row):
            return row
        check(time.monotonic()<deadline, 'unsettled', row)
        time.sleep(.07)


def prepare(admin, join):
    fp.wait_initial_sync(admin)
    runner = join(BUILDER)
    fp.wait_initial_sync(runner)
    command(admin, '/gamemode creative '+ADMIN, 'Creative')
    command(admin, '/gamemode survival '+BUILDER, 'Survival')
    tp(admin, admin, (11.5, -59., 7.5), ADMIN)
    return runner


def purge(admin):
    command(admin, '/difficulty peaceful', 'The difficulty has been set to')
    await_state(admin, lambda row: row['bosses'] == '0')
    command(admin, '/difficulty normal', 'The difficulty has been set to')


def ritual(admin, runner, mode, axis, wall, seq, order=(-1, 1, 0)):
    x, z, dx, dz = (16, 3, 1, 0) if axis == 'x' else (3, 16, 0, 1)
    tp(admin, runner, (x+.5-3*dz, -59., z+.5-3*dx), ADMIN)
    paper(admin, 'setup '+mode+' '+axis+(' wall' if wall else ''), altar='asa/sss/aaa', held=6, bosses=0)
    start = len(runner.packets)
    for n, i in enumerate(order):
        if wall:
            runner.use_item_on(x+i*dx+dz, -57, z+i*dz+dx, 2 if dx else 4, seq+n)
        else:
            runner.use_item_on(x+i*dx, -58, z+i*dz, 1, seq+n)
        ack(runner, start, seq+n)
        if n < 2:
            await_state(admin, lambda row: int(row['placed']) == n+1)
            paper(admin, held=5-n, attempts=0)
    row = await_state(admin, lambda r: r['placed']=='3' and
                      (r['held']=='4' if mode=='placecancel' else mode=='peaceful' or int(r['attempts'])>0))
    expects = dict(veto=FULL, edit='ast/sss/hhh', replace='aoa/sss/hhh', peaceful=FULL,
                   placecancel='asa/sss/hah')
    success = mode not in expects
    expected = {'bosses': int(success), 'valid': success, 'altar': expects.get(mode, EMPTY),
                'held': 4 if mode=='placecancel' else 3,
                'last': 'WITHER_SKELETON_WALL_SKULL' if wall else 'WITHER_SKELETON_SKULL',
                'attempts': int(mode not in ('placecancel','peaceful'))}
    if expected['attempts']:
        expected.update(origin='BUILD_WITHER', base=100, init=220)
    if success:
        await_state(admin, lambda r: r['viewers']=='2')
        expected.update(source='BUILD_WITHER')
    else:
        await_state(admin, lambda r: int(r['tick'])-int(row['tick'])>=4)
    row = paper(admin, **expected)
    spawns = arrow_spawns(runner, start, 145)
    check(len(spawns) == int(success), 'spawn count', mode, spawns, row)
    if success:
        check(spawns[0][2] == (x+.5, -58.45, z+.5), 'position', spawns)
        check(spawns[0][0] == int(row['id']), 'native wire', row, spawns)
    return row, start


def co_build(admin, runner, join):
    helper = join('WitherHelper')
    fp.wait_initial_sync(helper)
    command(admin, '/gamemode survival WitherHelper', 'Survival')
    tp(admin, helper, (17.5,-59.,.5), ADMIN)
    tp(admin, runner, (15.5,-59.,.5), ADMIN)
    histories=[]
    for n,mode in enumerate(('veto','edit','together','veto','together')):
        paper(admin,'setup '+mode+' x',altar='asa/sss/aaa',held=6)
        paper(admin,'arm',helper=6)
        start=len(runner.packets)
        other=len(helper.packets)
        seq=750+3*n
        runner.use_item_on(16,-58,3,1,seq)
        await_state(admin,lambda r:r['placed']=='1')
        # Publish both outer heads without waiting for either event or receipt.
        runner.use_item_on(15,-58,3,1,seq+1)
        helper.use_item_on(17,-58,3,1,seq+2)
        ack(runner,start,seq+1)
        ack(helper,other,seq+2)
        ok=mode=='together'
        state=await_state(admin,lambda r:int(r['attempts'])>=1 and (not ok or r['viewers']=='3'))
        await_state(admin,lambda r:int(r['tick'])>=int(state['tick'])+3)
        row=paper(admin,attempts=1,bosses=int(ok),placed=3,held=4,helper=5,
                  altar=EMPTY if ok else 'ast/sss/hhh' if mode=='edit' else FULL)
        for client,offset in ((runner,start),(helper,other)):
            check(len(arrow_spawns(client,offset,145))==int(ok),'duplicate boss',row)
        histories.append(row)
        if ok:
            purge(admin)
    helper.close()
    await_state(admin,lambda r:r['helper']=='-1')
    return histories


def bar_state(bot, start, *, gone=False):
    title=b'entity.minecraft.wither'
    nbt=b'\x0a\x08\x00\x09translate'+struct.pack('>H',len(title))+title+b'\0'
    identity=None
    steps=[]
    deleted=False
    for pid,body,_ in bot.packets[start:]:
        if pid!=9:
            continue
        ident,op,data=body[:16],body[16],body[17:]
        check(not deleted,'post-remove boss update',body.hex())
        if op==0:
            check(identity is None and ident!=bytes(16) and data[:-7]==nbt and data[-3:]==bytes((5,0,1)),
                  'boss title and flags',body.hex())
            identity=ident
            value=struct.unpack('>f',data[-7:-3])[0]
        else:
            check(identity==ident and op in (1,2),'bar UUID or operation',op,body.hex())
            if op==1:
                deleted=True
                continue
            value=struct.unpack('>f',data)[0]
        check(0<=value<=1 and (not steps or steps[-1]!=value),'progress',steps[-3:],value)
        steps.append(value)
    check(identity is not None and bool(steps) and deleted==gone,'boss lifetime',identity,len(steps),deleted)
    return {'id':identity.hex(),'first':steps[0],'last':steps[-1],'steps':len(steps)}


def boss_meta(bot,start,wire):
    result=[]
    for data in meta(bot,start,wire):
        if not data.startswith(b'\x09\x03') or len(data)<15:
            continue
        hp=struct.unpack_from('>f',data,2)[0]
        off=6
        fields=[]
        for idx in range(16,20):
            check(data[off:off+2]==bytes((idx,1)),'head field',data.hex())
            value,off=fp.read_vi(data,off+2)
            fields.append(value)
        check(data[off:]==b'\xff','metadata suffix',data.hex())
        result.append((hp,*fields))
    return result


def persist(admin,runner):
    row,start=ritual(admin,runner,'save','x',False,680)
    wire=int(row['id'])
    check(boss_meta(runner,start,wire)[0]==(100.,0,0,0,219),'initial metadata',boss_meta(runner,start,wire)[:2])
    first=bar_state(runner,start)
    check(abs(first['first']-1/220)<.00001,'initial progress',first)
    attack(runner,wire)
    until=int(row['tick'])+7
    await_state(admin,lambda r:int(r['tick'])>=until)
    paper(admin,hits=0)
    paper(admin,'portal true',portal=True)
    paper(admin,'ticks 900')
    return paper(admin,portal=True,hits=0,held=3,source='BUILD_WITHER')


def star_clock(admin):
    result=paper(admin,'star')
    response=command(admin,'/data get entity @e[type=item,nbt={Item:{id:"minecraft:nether_star"}},limit=1] Age',
                     'has the following entity data: ').decode('utf8','replace')
    match=re.search(r'has the following entity data: (-?\d+)',response)
    check(match,'star age',response)
    lived=int(result['elapsed'])
    age=int(match.group(1))
    check(0<=lived<6000 and lived-6000<=age<0 and age-lived<=-5900,'extended reward',result,age)
    return dict(result,despawnAge=age)


def star_reload(out,args,first):
    with server(out,args,'star',ADMIN,properties={'difficulty':'normal'},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        runner=prepare(admin,join)
        row=star_clock(admin)
        check(row['despawnAge']>=first['despawnAge'],'reset reward lifetime',row,first)
        wire=int(row['wire'])
        check(wait_until(lambda:any(pid==0x61 and (item:=parse_item_entity_data(body)) and
              item['item_id']==1240 and item['count']==1 for pid,body,_ in runner.packets),5),'missing restored star')
        start=len(runner.packets)
        paper(admin,'expire',elapsed=5997)
        check(wait_until(lambda:removed(runner,start,wire),5),'plugin age override did not expire',row)
        return row


def resume(out,args,last):
    with server(out,args,'resume',ADMIN,properties={'difficulty':'normal'},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        runner=prepare(admin,join)
        tp(admin, runner, (16.5,-59.,.5), ADMIN)
        check(wait_until(lambda:arrow_spawns(runner,0,145),5),'missing restored boss')
        row=paper(admin,'watch',portal=True,held=3,source='BUILD_WITHER',bosses=1,altar=EMPTY)
        wire=int(row['id'])
        check(0<int(row['ticks'])<int(last['ticks']) and float(row['hp'])>=float(last['hp']),'resume',last,row)
        paper(admin,'portal false',portal=False)
        paper(admin,'phase',hp=100.0,charged=True)
        command(admin,'/gamerule mobGriefing false','is now set to: false')
        paper(admin,'ticks 25')
        await_state(admin,lambda r:r['prime']=='1')
        row=paper(admin,prime=1,blasts=0,ticks=0)
        paper(admin,'duel')
        attack(runner,wire)
        await_state(admin,lambda r:r['dead']=='1')
        veto=paper(admin,dead=1,hits=1,valid=True,bosses=1,stars=1,xp=50,charged=True)
        check(not orb_values(runner,0) and not removed(runner,0,wire),'veto emitted loot or removal')
        await_state(admin,lambda r:int(r['tick'])-int(veto['tick'])>=21)
        mark=len(runner.packets)
        attack(runner,wire)
        await_state(admin,lambda r:r['dead']=='2')
        check(wait_until(lambda:removed(runner,mark,wire) and orb_values(runner,mark),5),'no kill confirmation')
        final=paper(admin,dead=2,hits=2,valid=False,bosses=0,xp=50,stars=1)
        check(sum(value for _,value in orb_values(runner,mark))==50,'XP',orb_values(runner,mark))
        items=[item for pid,body,_ in runner.packets if pid==0x61 and
               (item:=parse_item_entity_data(body)) and item['item_id']==1240]
        check(len(items)==1 and items[0]['count']==1,'star',items)
        bar=bar_state(runner,0,gone=True)
        witness=bar_state(admin,0,gone=True)
        check(witness['id']==bar['id'],'inconsistent boss UUID',witness,bar)
        return {'resume':row,'veto':veto,'death':final,'bar':bar,'items':items,'reward':star_clock(admin)}


def natural(admin,runner):
    row,start=ritual(admin,runner,'natural','x',False,640)
    wire=int(row['id'])
    command(admin,'/gamerule mobGriefing true','is now set to: true')
    await_state(admin,lambda r:r['prime']=='1',timeout=24)
    final=paper(admin,valid=True,bosses=1,regen=20,prime=1,blasts=1,blastHits=1,
                hp=300.0,charged=False,ticks=0)
    frames=boss_meta(runner,start,wire)
    charges=[state[4] for state in frames]
    # Acquisition can publish another full frame (including ticks=0)
    # before the probe receives its reply. Verify every charging tick,
    # then require any extra frames to represent a real head change.
    check(charges[:220]==list(range(219,-1,-1)),'warmup metadata',charges)
    for previous,current in zip(frames[219:],frames[220:]):
        check(current[4]==0 and current[1:4]!=previous[1:4], 'idle metadata', previous, current)
    check(frames[-1][0]==300.,'full boss health',frames[-1])
    before=bar_state(runner,start)
    check(before['steps']==220 and before['last']==1.,'charge progress',before)
    purge(admin)
    check(wait_until(lambda:removed(runner,start,wire),5),'bar owner removed')
    after=bar_state(runner,start,gone=True)
    check(after==before,'changed bar on despawn')
    return final


def run(args):
    out = stage(args,'wither',ADMIN)
    compile_plugin(out, Path(__file__).with_name('wither-plugin'), 'WitherProbe')
    report = {}
    with server(out,args,'ritual',ADMIN,properties={'difficulty':'normal'},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin,join):
        runner = prepare(admin,join)
        for i,mode in enumerate(('placecancel','veto','edit','replace','peaceful','standing','short','wall')):
            if mode=='peaceful':
                command(admin, '/difficulty peaceful', 'The difficulty has been set to')
            wall = mode in ('wall','edit')
            axis = 'z' if mode in ('wall','replace','standing') else 'x'
            row,start=ritual(admin,runner,mode,axis,wall,400+10*i,
                             (0,1,-1) if mode=='standing' else (-1,0,1) if mode=='wall' else (-1,1,0))
            report[mode]=row
            print('PASS',mode,flush=True)
            if mode=='short':
                await_state(admin,lambda r:r['prime']=='1')
                report['short']=paper(admin,regen=2,blasts=0,prime=1,hp=102.0)
            if row['valid']=='true':
                paper(admin,'api')
                purge(admin)
            if mode=='peaceful':
                command(admin, '/difficulty normal', 'The difficulty has been set to')
        report['together']=co_build(admin,runner,join)
        report['natural']=natural(admin,runner)
        report['saved']=persist(admin,runner)
    report.update(resume(out,args,report['saved']))
    report['rewardReload']=star_reload(out,args,report['reward'])
    path=out/'result.json'
    path.write_text(json.dumps(report,indent=2)+'\n',encoding='utf8')
    print('PASS',len(report),'wither checks',path,flush=True)
    return report


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
