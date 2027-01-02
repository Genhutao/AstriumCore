"""Equip the elytra from city_wing_route and glide down from the original furnace."""
import json
import math
from pathlib import Path
import struct
import tempfile
import time
from types import SimpleNamespace

from city_wing_route import (Proof, ShipProof, check_frame, inspect_source, items, raid_result,
                             report, wear)
from command_probe import wait_until
from enchanting_probe import click_raw
import functional_probe as fp
from grindstone_probe import EMPTY
from player_death_probe import player_poses
from survival_route_compat import check_trace, replay_wire
from survival_route_probe import AIR, OVEN, PLAYER, Route, arguments, check, item, profile, result, terrain, world
from survival_stronghold import hashes, record_hash, runtime_hashes, saved_inventory

START = (38.5, 68., -13.5)


def source(args):
    # Follow the original dragon, shell, frame and box evidence. No new
    # character, pre-equipped chestplate replacement or fixture inventory.
    _, _, prior, before = inspect_source(args)
    for name in ('ship', 'home'):
        root = args.wings / name
        leg, state = report(root), profile(root, PLAYER)
        check_frame(root)
        check(leg['stage'] == name and leg['source'] == record_hash(prior) and
              leg['save'] == record_hash(hashes(root/'world')) and items(state) == leg['items'] and
              state['Health'] == leg['hp'] > 0 and state['playerGameType'] == 0 and state['XpTotal'] == leg['xp'],
              'unexpected source manifest', name)
        proof = (ShipProof if name == 'ship' else Proof)(args.compatibility.profile)
        check_trace(root, leg['wire'], profile=args.compatibility.profile, observer=proof)
        if name == 'ship':
            raid_result(before,state)
            proof.verify()
            runtime = leg['runtime']
        else:
            want = items(before)
            want.update(SHULKER_SHELL=-2, OAK_PLANKS=-8, SHULKER_BOX=1)
            check(proof.box and want == items(state) and state['Dimension']=='minecraft:overworld'
                  and before['XpTotal'] == state['XpTotal'], 'unverified return from the ship')
        prior,before = leg,state
    check(tuple(state['Pos'])==START and not wear(state,'elytra') and
          all(items(state)[key] == 1 for key in ('ELYTRA','DRAGON_EGG','SHULKER_BOX','ITEM_FRAME')),
          'expected unused ship wings at home')
    args.attempt.leg['stage'] = 'glide'
    return leg,state,runtime


def path():
    # The client walks east during a jump. Once descending, look straight
    # east. The horizontal case of LivingEntity's 1.21.11 fall-flying step
    # has no turn, no pitch-up term and no boost. The sand shelf is y=64.
    x,y,z = START
    vx,vy = .12,.42
    for _ in range(7):
        x,y = x + vx,y + vy
        vy = (vy-.08)*.98
        yield x,y,z,False
    for _ in range(38):
        vy -= .08 * .25
        lift = -vy * .1
        vx = (vx + lift * .9) * .99
        vy = (vy + lift) * .98
        x,y = x + vx,y + vy
        yield x,max(y,65.),z,y <= 65.
        if y <= 65.:
            return
    raise AssertionError('landing outside the sand shelf')


def swap(r, hot):
    menu = r.pocket
    menu.refresh()
    belt = hot + 36
    before = menu.slots[6],menu.slots[belt]
    mark = len(r.bot.packets)
    click_raw(r.bot,0,menu.state,6,hot,2)
    packet = r.bot.wait_packet(lambda p:p[0]==0x5e or p[0]==0x12 and fp.read_vi(p[1])[0]==0,
                               start=mark,timeout=6)
    menu.refresh()
    check(packet and menu.cursor == EMPTY and before == (menu.slots[belt],menu.slots[6]),
          'the exact armor and belt stacks were not exchanged', before, menu.slots)


def fly(r):
    bot = r.bot
    check(r.pos == START and r.block(OVEN)=='furnace', 'wrong ledge',r.pos)
    r.select('ELYTRA')
    hot = r.hot
    swap(r,hot)
    check(r.pocket.slots[6] == (1,item('ELYTRA'),{}), 'not wearing unworn wings')
    mark = len(bot.packets)
    bot.send(0x1f,struct.pack('>ffB',-90.,0.,1))
    for tick, (x,y,z,ground) in enumerate(path()):
        for col in range(math.floor(x-.3),math.floor(x+.3)+1):
            for row in range(math.floor(y), math.floor(y+(1.8 if tick<7 or ground else .6))+1):
                check(r.block((col,row,-14)) in AIR,'obstructed flight',col,row)
            if ground:
                check(r.block((col,64,-14)) == 'sand','wrong runway',col)
        if tick == 7:
            bot.send(0x29,fp.vi(bot.entity_id) + b'\6\0')
        bot.send(0x1d,struct.pack('>dddB',x,y,z,ground))
        time.sleep(.05)
        if tick == 10:
            check(wait_until(lambda:(128,1) in player_poses(bot,mark,bot.entity_id),3), 'missing glide pose')
        r.pos = x,y,z
    check(wait_until(lambda:(0,0) in player_poses(bot,mark,bot.entity_id),4), 'landing pose')
    check(ground and 47 < r.pos[0] < 49 and player_poses(bot,mark,bot.entity_id)==[(128,1),(0,0)]
          and not any(pid in (0x42,0x46,0x50) for pid,_,_ in bot.packets[mark:]),
          'teleport, respawn or invalid landing',r.pos)
    r.pocket.refresh()
    amount,kind,patch = r.pocket.slots[6]
    check(amount==1 and kind==item('ELYTRA') and patch=={3:1},'expected one gliding wear', r.pocket.slots[6])
    swap(r,hot)
    check(r.pocket.slots[6][1]==item('IRON_CHESTPLATE'), 'armor missing after landing')
    result(f'35 moves from the furnace to sand at {r.pos}, ship wings 0 -> 1 durability used')


def verify_save(old, state):
    stop = list(path())[-1][:3]
    def stacks(data):
        return sorted(json.dumps({k:v for k,v in row.items() if k!='Slot'}, sort_keys=True)
                      for row in data['Inventory'] if row['id']!='minecraft:elytra')
    check(items(old)==items(state) and stacks(old)==stacks(state) and wear(state,'elytra')==1
          and tuple(state['Pos'])==stop and state['playerGameType']==0
          and state['Dimension']=='minecraft:overworld' and old['XpTotal']==state['XpTotal']
          and old['Health']==state['Health'], 'lost items, changed mode, damage or wrong landing',
          state['Pos'],state['Health'],wear(state,'elytra'))


class GlideProof:
    def __init__(self):
        self.hero = None
        self.moves = []
        self.request = False
        self.poses = []
        self.facing = 0
        self.swaps = []

    def sent(self,pid,body):
        if pid==0x1f:
            check(body == struct.pack('>ffB',-90.,0.,1) and not self.moves,'wrong flight heading')
            self.facing += 1
        if pid==0x1d:
            check(body[-1] in (0,1),'unexpected flight flags')
            self.moves.append(struct.unpack('>ddd?',body))
        if pid==0x29:
            check(not self.request and len(self.moves)==7 and body==fp.vi(self.hero)+b'\6\0',
                  'invalid fall-flying request')
            self.request=True
        if pid==0x11:
            window, offset = fp.read_vi(body)
            _, offset = fp.read_vi(body,offset)
            slot, hot, mode = struct.unpack_from('>hBB',body,offset)
            if slot==6:
                check(window==0 and hot<9 and mode==2,'wrong armor click')
                self.swaps.append((hot,len(self.moves)))

    def received(self,pid,body):
        if pid==0x30:
            self.hero, = struct.unpack_from('>i',body)
        if pid==0x61 and self.request:
            wire, off = fp.read_vi(body)
            if wire==self.hero and body[off:off+2]==b'\0\0':
                self.poses.append((body[off:],len(self.moves)))

    def verify(self):
        check(self.hero and self.facing==1 and self.moves==list(path()) and len(self.swaps)==2 and
              self.swaps==[(self.swaps[0][0],0),(self.swaps[0][0],len(self.moves))] and
              [body for body,_ in self.poses] == [b'\0\0\x80\x06\x14\x01\xff',b'\0\0\0\x06\x14\0\xff']
              and self.poses[0][1]<=11 and self.poses[1][1]==len(self.moves), 'flight proof',self.poses,self.swaps)


def main():
    parser = arguments(__doc__)
    for flag in ('resume','city','tower','wings','tables'):
        parser.add_argument('--'+flag,type=Path,required=True)
    parser.add_argument('--readback',type=Path)
    parser.add_argument('--java',type=Path)
    parser.add_argument('--references',type=Path)
    parser.add_argument('--upgrade',action='store_true')
    args = parser.parse_args()
    if ((args.readback and (not args.java or not args.references or args.upgrade)) or
            (not args.readback and (args.java or args.references))):
        parser.error('use --readback with --java and --references, without --upgrade')
    previous, before, prior_runtime = source(args)
    args.out.mkdir(parents=True,exist_ok=True)
    root = Path(tempfile.mkdtemp(prefix='city-glide-',dir=args.out.resolve()))
    print('Glide evidence',root,flush=True)
    checked = None
    trace = args.readback or root/'flight'
    if args.readback:
        record = report(trace)
        digest = record['runtime']
        checked = replay_wire(trace,record['wire'],args.references,args.java,root/'audit',tables=args.tables)
    else:
        digest = runtime_hashes(args)
        check(prior_runtime==digest or args.upgrade,'use --upgrade when changing hosts')
        registry = terrain.Bridge(args.host.resolve().with_name('mcchajian_bridge.dll'))
        with world(args,trace,args.wings/'home') as bot:
            r = Route(bot,registry,resume=SimpleNamespace(restore=lambda route:saved_inventory(route,before)))
            fly(r)
        check(digest==runtime_hashes(args), 'changed runtime')
        saved_inventory(r,profile(trace,PLAYER))
        record = dict(stage='glide',source=record_hash(previous),runtime=digest,upgraded=digest!=prior_runtime,
                      save=record_hash(hashes(trace/'world')),wire=bot.evidence())
    verify_save(before,profile(trace,PLAYER))
    check(record['stage']=='glide' and record['source']==record_hash(previous)
          and record['save']==record_hash(hashes(trace/'world')) and (digest!=prior_runtime)==record['upgraded']
          and record_hash(hashes(args.wings/'home'/'world'))==previous['save']
          and (record['wire']['stage'],record['wire']['source_stage'])==('glide','home'), 'flight chain')
    allowed = {'ACCEPT_TELEPORTATION','CHUNK_BATCH_RECEIVED','KEEP_ALIVE','MOVE_PLAYER_POS',
               'MOVE_PLAYER_ROT','PLAYER_COMMAND','CONTAINER_CLICK','SET_CARRIED_ITEM'}
    check(set(record['wire']['outbound']) <= allowed,'unexpected gameplay during glide')
    proof = GlideProof()
    check_trace(trace,record['wire'],profile=args.compatibility.profile,observer=proof,
                expected_frames=checked['official']['frames'] if checked else None)
    proof.verify()
    target = root/'verified.json' if checked else trace/'results.json'
    target.write_text(json.dumps(checked or record,indent=2),encoding='utf8')
    result('verified original wings, unchanged armor and inventory, preserved XP and HP after landing')


if __name__ == '__main__':
    main()
