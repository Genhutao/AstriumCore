"""Flight rockets crafted in real player grids and used during an elytra flight."""
import json
from pathlib import Path
import struct
import time
from command_probe import wait_until
from enchanting_probe import click_raw
from mob_probe import parse_add_entity, parse_remove
from player_death_probe import player_poses

from craft_batch_probe import OWNER, PlayerMenu, Table, check, seed, stack, verify_disk
from grindstone_probe import EMPTY, content
import functional_probe as fp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from persistent_api_probe import profile


def rocket(count, power):
    return stack('FIREWORK_ROCKET', count, {67:power} if power != 1 else {})


def craft(out, bot):
    command(bot, f'/tp {OWNER} 4.5 221 4.5', 'Teleported')
    command(bot, '/setblock 2 221 2 crafting_table', 'Changed the block')
    command(bot, '/setblock 4 220 4 stone', 'Changed the block')
    command(bot, '/gamemode survival ' + OWNER, 'Survival')
    for i, cells in enumerate([
            ('PAPER',), ('GUNPOWDER',), ('PAPER','PAPER','GUNPOWDER'),
            ('PAPER','GUNPOWDER','FIREWORK_STAR'), ('PAPER', *['GUNPOWDER']*4)], 1):
        seed(bot, *[f'{n}={kind}:1' for n,kind in enumerate(cells)])
        table = Table(bot,i)
        table.grid(*[5,1,8,2,6][:len(cells)])
        check(table.slots[0] == EMPTY, 'bad recipe', table.slots[:10])
        table.unchanged(0,0,1)
        table.close()

    for power in (1,2,3):
        seed(bot,'0=PAPER:1',*[f'{n+1}=GUNPOWDER:1' for n in range(power)])
        menu = PlayerMenu(bot)
        menu.grid(*[4,2,1,3][:power+1])
        check(menu.slots[0] == rocket(3,power),'2x2 preview',power,menu.slots)
        menu.click(0,0,1)
        check(menu.slots[:5]==[EMPTY]*5 and [s for s in menu.slots[5:] if s!=EMPTY]==[rocket(3,power)],
              '2x2 shift',power,menu.slots)
        menu.close()
    print('PASS 2x2 inventory crafting for all three flight powers',flush=True)

    powers = []
    for power in (1,2,3):
        ingredients = ['GUNPOWDER']*power
        ingredients.insert(power//2,'PAPER')
        seed(bot, *[f'{n}={kind}:2' for n,kind in enumerate(ingredients)])
        table = Table(bot,20+power)
        table.grid(*[7,3,4,1][:power+1])
        check(table.slots[0] == rocket(3,power), 'preview', power, table.slots)
        table.click(0,0,1)
        expected = [rocket(6,power)]
        check(table.slots[:10] == [EMPTY]*10 and table.cursor == EMPTY
              and [s for s in table.slots[10:] if s != EMPTY] == expected,
              'batch rocket count or power', power, table.slots)
        table.close()
        verify_disk(out,bot,{'firework_rocket':6})
        saved, = profile(out,OWNER)['Inventory']
        patch = saved.get('components',{})
        check(patch == ({} if power == 1 else {'minecraft:fireworks':{'flight_duration':power}}),
              'rocket on disk', saved)
        powers.append(power)
        print('PASS workbench flight', power, 'two crafts gave six rockets with exact components', flush=True)
    return powers


def boost(bot, join):
    def status(action, expected):
        verb = action.split()[0]
        reply = command(bot,'/wingprobe ' + action,'WING ' + verb + ' ')
        check(fp.body_has(reply,expected) and fp.body_has(reply,'thread=true'), action, expected, reply)
        return reply

    status('start','start ok')
    command(bot, f'/tp {OWNER} 4.5 221 4.5', 'Teleported')
    observer = join('WingWatch')
    fp.wait_initial_sync(observer)
    command(bot, '/tp WingWatch 6.5 221 4.5', 'Teleported')
    grid = PlayerMenu(bot)
    check(grid.slots[36] == rocket(6,3) and grid.slots[37] == stack('ELYTRA'), 'start', grid.slots)
    before = len(bot.packets)
    click_raw(bot,0,grid.state,6,1,2)
    check(bot.wait_packet(lambda p:p[0]==0x5e,start=before,timeout=5),'equip ack')
    grid = PlayerMenu(bot)
    check(grid.slots[6] == stack('ELYTRA') and grid.slots[37] == EMPTY,'equip',grid.slots)
    grid.close()
    seq = 900

    def use(hand=0):
        nonlocal seq
        seq += 1
        starts = len(bot.packets),len(observer.packets)
        bot.send(0x40, fp.vi(hand) + fp.vi(seq) + struct.pack('>ff',0.,0.))
        check(bot.wait_packet(lambda p: p[0] == 4 and fp.read_vi(p[1])[0] == seq,
                              start=starts[0],timeout=8), 'no use ACK', seq)
        return starts

    def find(viewer,start):
        return [entity for pid,b,_ in viewer.packets[start:] if pid == 1 and
                (entity := parse_add_entity(b))['type'] == 53]

    def assert_hand(n, hand=0):
        inspected = PlayerMenu(bot)
        check(inspected.slots[45 if hand else 36] == rocket(n,3), 'rocket count / patch', inspected.slots)

    def denied(mode,counts):
        status('mode ' + mode, mode + ' 0/0/0')
        a,b=use()
        status('state', mode + ' ' + counts)
        assert_hand(6)
        check(not find(bot,a) and not find(observer,b), 'veto published a rocket',mode)

    def shot(starts, power, angle=0, viewers=None):
        if viewers is None:
            viewers = (bot,observer)
        wire = None
        for viewer,start in zip(viewers,starts):
            check(wait_until(lambda: find(viewer,start),5), 'missing attached rocket', viewer.name,viewer.error)
            spawn, = find(viewer,start)
            check(spawn['data'] == bot.entity_id and spawn['uuid'].startswith('4d43524f434b')
                  and spawn['id'] not in (bot.entity_id,observer.entity_id)
                  and (wire is None or spawn['id']==wire), 'identity',spawn,wire)
            wire = spawn['id']
            patch = b'\0\0' if power == 1 else bytes([1,0,67,power,0])
            exact = (fp.vi(wire)+bytes([8,7,1])+fp.vi(fp.item_id('FIREWORK_ROCKET'))+patch+
                     bytes([9,19])+fp.vi(bot.entity_id+1)+bytes([10,8,angle,255]))
            check(viewer.wait_packet(lambda p:p[0]==0x61 and p[1]==exact,start=start,timeout=5),
                  'metadata', viewer.name, exact.hex())
        return wire

    def expired(starts,wire,burst=True):
        for viewer,start in zip((bot,observer),starts):
            check(viewer.wait_packet(lambda p:p[0]==0x4b and wire in parse_remove(p[1]),start=start,timeout=6),
                  'missing removal', viewer.name,wire)
            data = [p[1][4] for p in viewer.packets[start:] if p[0]==0x22 and p[1][:4]==struct.pack('>i',wire)]
            check(data == ([17] if burst else []),'burst',viewer.name,data)
        status('removed','id='+str(wire))

    denied('ground','0/0/0')
    before = len(bot.packets)
    bot.send(0x1d,struct.pack('>dddB',4.5,223.5,4.5,0))
    bot.send(0x29,fp.vi(bot.entity_id)+fp.vi(6)+b'\0')
    check(wait_until(lambda:(128,1) in player_poses(bot,before,bot.entity_id), 7), 'airborne pose')
    for case,counts in [('deny','1/0/0'),('launch-deny','1/1/0'),('discard','1/1/0')]:
        denied(case,counts)
    print('PASS 2x2-grid armour slot equipped, airborne elytra and all three listener vetoes',flush=True)

    for case,cost,hand,power in [('gratis',6,0,3), ('reenter',5,0,3), ('silent',4,0,3),('edit',3,1,2)]:
        if hand:
            status('swap','glide=true')
        status('mode '+case,case+' 0/0/0')
        starts = use(hand)
        wire = shot(starts,power,int(case=='edit'))
        status('views',case+' 1/1/0 '+('OFF_HAND' if hand else 'HAND')+' glide=true')
        assert_hand(cost,hand)
        if case!='reenter':
            status('expire','glide=true')
        expired(starts,wire,burst=case!='silent')
        status('state',case+' 1/1/1')
        print('PASS boost',case,'wire',wire,'remaining',cost,flush=True)
    status('swap','glide=true')
    slots = PlayerMenu(bot).slots
    check(slots[6][1] == fp.item_id('ELYTRA') and slots[6][2].get(3,0) >= 1,
          'missing gliding equipment wear', slots[6])
    for api in ('api','alias'):
        status('mode ok','ok 0/0/0')
        starts = len(bot.packets),len(observer.packets)
        status(api,'ok 0/1/0')
        wire = shot(starts,1)
        status('views','id='+str(wire))
        status('expire','glide=true')
        expired(starts,wire)
        assert_hand(3)
    print('PASS genuine wing wear, both Paper API launches, UUID/world queries and no hand consumption',flush=True)
    # Retained for late observers, dropped when out of scope or the owner is hidden.
    starts = len(bot.packets),len(observer.packets)
    status('api','glide=true')
    wire = shot(starts,1)
    status('hide','glide=true')
    check(observer.wait_packet(lambda p:p[0]==0x4b and wire in parse_remove(p[1]),start=starts[1],
                               timeout=5), 'hidden owner projectile leak')
    status('roster WingWatch false','glide=true')
    mark = len(observer.packets)
    status('show','glide=true')
    check(shot((mark,),1,viewers=(observer,))==wire,'different rocket after hide')
    status('roster WingWatch true','glide=true')
    late = join('WingLate')
    fp.wait_initial_sync(late)
    check(shot((0,),1,viewers=(late,))==wire, 'late observer')
    command(bot, '/tp WingWatch 256.5 221 4.5', 'Teleported')
    check(observer.wait_packet(lambda p:p[0]==0x4b and wire in parse_remove(p[1]),start=mark,
                               timeout=7), 'out-of-range projectile leak')
    mark = len(observer.packets)
    command(bot,'/tp WingWatch 6.5 221 4.5','Teleported')
    check(shot((mark,),1,viewers=(observer,))==wire,'different rocket on re-entry')
    status('expire','glide=true')
    expired((starts[0],mark),wire)
    print('PASS hide/show, late join and leaving / returning to view retain one identity',flush=True)

    status('mode replace','replace 0/0/0')
    starts=use()
    status('state','replace 1/0/0')
    check(PlayerMenu(bot).slots[36] == stack('APPLE') and not find(bot,starts[0])
          and not find(observer,starts[1]), 'hand replacement lost')
    print('PASS replacement in boost callback preserves the newly assigned stack',flush=True)
    starts = len(bot.packets),len(observer.packets)
    status('api','glide=true')
    wire = shot(starts,1)
    command(bot,'/execute in the_nether run tp @s 4.5 221 4.5','Teleported')
    check(bot.wait_packet(lambda p:p[0]==0x50,start=starts[0],timeout=8),'transfer')
    expired(starts,wire,burst=False)
    print('PASS dimension transfer removes attached entities from both clients without bursting',flush=True)


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args,'rocket-flight',OWNER)
    compile_plugin(out, Path(__file__).parent / 'craft-batch-plugin','CraftProbe')
    compile_plugin(out, Path(__file__).parent / 'rocket-flight-plugin','RocketFlightProbe')
    with server(out,args,'grid',OWNER) as (bot,_):
        fp.wait_initial_sync(bot)
        command(bot,'/wingprobe components','WING components')
        powers = craft(out, bot)
    with server(out,args,'again',OWNER) as (bot,join):
        fp.wait_initial_sync(bot)
        initial = bot.wait_packet(lambda p: p[0] == 0x12 and p[1][:1] == b'\0', start=0,timeout=10)
        check(initial and rocket(6,3) in content(initial[1])[2], 'power on restart')
        print('PASS six power-three rockets survived restart', flush=True)
        boost(bot,join)
    (out/'results.json').write_text(json.dumps(dict(workbench=powers,inventory=powers,restart=True,boost=True,viewers=3),indent=2),encoding='utf8')


if __name__ == '__main__':
    main()
