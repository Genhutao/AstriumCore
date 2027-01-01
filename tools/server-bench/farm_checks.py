"""Public Bukkit spawn callbacks, with real dimension tracking and checked reloads."""
import time

from player_death_probe import VICTIM, change_dimension, expect, fp, server, wait_until


def read(admin, operation='state', **wanted):
    body = expect(admin, '/farmprobe ' + operation, 'FR ')
    row = dict(x.split('=',1) for x in body.split('FR ',1)[1].split(' end',1)[0].split() if '=' in x)
    assert row.get('fault') == '-', (operation,row)
    for key,value in wanted.items():
        assert row[key] == value, (operation,key,value,row)
    return row


def actors(row):
    return {int(k): (dim,kind,reason) for k,dim,kind,reason in
            (actor.split('/') for actor in row['actors'].split(',') if actor)}


def additions(bot,start):
    return [fp.read_vi(body)[0] for pid,body,_ in bot.packets[start:] if pid == 1]


def check_farm(out,args):
    with server(out,args,'farm') as (admin,join):
        observer = join(VICTIM)
        expect(admin,'/gamerule doMobSpawning false','is now set to: false')
        expect(admin,'/gamemode creative','Creative')
        expect(admin,'/gamemode creative '+observer.name,'Creative')
        a,v = len(admin.packets),len(observer.packets)
        read(admin,'mode deny',actors='')
        expect(admin,'/summon cow 2.5 -59 1.5','cancelled by CreatureSpawnEvent')
        read(admin,'mode nested',actors='',commands='1',seen='1',allowed='0')
        expect(admin,'/summon cow 2.5 -59 1.5','cancelled by CreatureSpawnEvent')
        row = read(admin,'mode allow',commands='3',seen='3',allowed='1')
        pig = int(row['accepted'])
        assert actors(row) == {pig:('NORMAL','PIG','COMMAND')}, row
        assert wait_until(lambda: pig in additions(admin,a) and pig in additions(observer,v))
        assert additions(admin,a).count(pig) == additions(observer,v).count(pig) == 1
        rejected = set(map(int,row['rejected'].split(',')))
        assert len(rejected) == 2 and rejected.isdisjoint(additions(admin,a)+additions(observer,v))
        print('PASS command spawn denial, nested commit and failed outer rollback, inherited and ignoreCancelled listeners')

        change_dimension(admin,observer,'the_nether',130)
        mark = len(observer.packets)
        expect(admin,'/execute in minecraft:the_nether run summon chicken 2.5 130 2.5','Summoned new')
        row = read(admin,commands='4',seen='4',allowed='2')
        chicken = int(row['accepted'])
        assert actors(row)[chicken] == ('NETHER','CHICKEN','COMMAND')
        assert wait_until(lambda: chicken in additions(observer,mark))
        assert chicken not in additions(admin,a)
        print('PASS explicit Nether summon reaches the correct public World, event and observer')

        read(admin,'mode natural')
        expect(admin,'/gamerule doMobSpawning true','is now set to: true')
        deadline = time.monotonic()+10
        while (row := read(admin))['auto'] == '0':
            assert time.monotonic()<deadline, row
            time.sleep(.08)
        expect(admin,'/gamerule doMobSpawning false','is now set to: false')
        row = read(admin,allowed='3')
        automatic = int(row['auto'])
        assert int(row['natural'])>=3 and int(row['seen']) == 4+int(row['natural']), row
        assert actors(row)[automatic][2] == 'NATURAL' and len(actors(row)) == 3, row
        assert wait_until(lambda: automatic in additions(admin,a))
        assert set(map(int,row['rejected'].split(','))).isdisjoint(additions(admin,a)+additions(observer,v))
        assert automatic not in additions(observer,mark)
        expected = sorted(actors(row).values())
        print('PASS natural spawn veto and later admission, private candidates never reach observers')

    with server(out,args,'farm-reload') as (admin,join):
        join(VICTIM)
        deadline = time.monotonic()+8
        while len(actors(row := read(admin,seen='0',commands='0',natural='0'))) != len(expected):
            assert time.monotonic()<deadline, (row,expected)
            time.sleep(.09)
        assert sorted(actors(row).values()) == expected
        print('PASS saved origins across dimensions, restoring existing mobs does not emit fresh spawn events')
