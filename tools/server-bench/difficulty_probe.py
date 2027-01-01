"""Check real, unarmoured survival hits, peaceful despawns and restart precedence."""
from __future__ import annotations

import json
import time

from arrow_checks import arrow_spawns, removed
from command_probe import decode_set_health, wait_until
from dragon_battle_probe import check
import functional_probe as fp
from mob_probe import parse_damage_event
from paper_probe_host import arguments, command, server, stage
from player_death_probe import orb_values

ADMIN = 'MobObserver'
TARGET = 'MobTarget'
NAMES = ('peaceful', 'easy', 'normal', 'hard')


def reported(bot, offset):
    return [(body[0], body[1]) for pid, body, _ in bot.packets[offset:] if pid == 0x0a and len(body) == 2]


def switch(admin, player, level):
    start = len(player.packets)
    command(admin, '/difficulty ' + NAMES[level], 'set to ' + NAMES[level].title())
    check(wait_until(lambda: reported(player, start), 4) and reported(player, start) == [(level, 0)],
          'difficulty broadcast', level, reported(player, start))


def hit(admin, player, mode, name, type_id, hp, loss):
    command(admin, f'/tp {TARGET} 0.5 -59 0.5', 'Teleported')
    time.sleep(.35)
    player.move(.5, -59, .5)
    start = len(player.packets)
    command(admin, f'/summon {name} 0.5 -59 1.85', 'Summoned new')
    def health():
        return [n for n in decode_set_health(player.packets, start) if n != hp]
    check(wait_until(health, 4), 'no health change', mode, name, hp)
    switch(admin, player, 0)
    mob, = arrow_spawns(player, start, type_id)
    wire = mob[0]
    check(wait_until(lambda: removed(player, start, wire), 4), 'mob remained in peaceful', name, wire)
    packets = [parse_damage_event(b) for pid, b, _ in player.packets[start:] if pid == 0x19]
    check(len(packets) == 1 and packets[0]['id'] == player.entity_id and
          packets[0]['cause'] == packets[0]['direct'] == wire, 'damage source', packets, wire)
    check(set(health()) == {hp-loss}, 'wrong health after hit', mode, name, hp, loss, health())
    check(not orb_values(player, start) and not arrow_spawns(player, start, 71),
          'despawn paid loot', name)
    print('PASS', mode, name, 'loss', loss, 'hp', hp-loss, flush=True)
    return hp-loss


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'difficulty', ADMIN)
    results = []
    def boot(label, level=None):
        props = {'difficulty': level} if level else None
        return server(out, args, label, ADMIN, properties=props, MCCHAJIAN_MOBS_DISABLE='1')
    with boot('configured', 'hard') as (admin, join):
        fp.wait_initial_sync(admin)
        check(reported(admin, 0)[-1] == (3, 0), 'configuration ignored', reported(admin, 0))
        command(admin, '/difficulty', 'difficulty is Hard')
        command(admin, '/gamerule naturalRegeneration false', 'is now set to: false')
        command(admin, '/tp 8.5 -59 8.5', 'Teleported')
        player = join(TARGET)
        fp.wait_initial_sync(player)
        command(admin, '/gamemode survival ' + TARGET, 'Survival')
        hp = 20.
        for level, name, kind, loss in ((3, 'zombie', 150, 4.5), (1, 'zombie', 150, 2.5),
                                        (2, 'zombie', 150, 3.), (2, 'blaze', 14, 6.),
                                        (1, 'spider', 124, 2.)):
            if results:
                time.sleep(.45)
                switch(admin, player, level)
            hp = hit(admin, player, NAMES[level], name, kind, hp, loss)
            results.append(dict(level=level, species=name, hp=hp, loss=loss))
        command(admin, '/gamemode creative ' + TARGET, 'Creative')
        switch(admin, player, 2)
        start = len(player.packets)
        species = [('cow', 30), ('shulker', 112), ('enderman', 41), ('ghast', 57), ('blaze', 14)]
        for i, (name, kind) in enumerate(species):
            command(admin, f'/summon {name} {i*4+.5} -59 6.5', 'Summoned new')
            check(wait_until(lambda: arrow_spawns(player, start, kind), 4), 'no spawn', name)
        switch(admin, player, 0)
        for name, kind in species:
            wire = arrow_spawns(player, start, kind)[0][0]
            if name in ('cow', 'shulker'):
                command(admin, f'/execute if entity @e[type={name}]', 'Test passed')
                check(not removed(player, start, wire), 'unexpected peaceful despawn', name)
            else:
                check(wait_until(lambda: removed(player, start, wire), 4), 'not retired', name)
                command(admin, f'/execute unless entity @e[type={name}]', 'Test passed')
        check(not arrow_spawns(player, start, 71) and not orb_values(player, start),
              'loot on peaceful switch')
        print('PASS peaceful population and no XP/items', flush=True)
    for label, level, expected in [('saved', None, 0), ('override', '2', 2)]:
        with boot(label, level) as (admin, _):
            fp.wait_initial_sync(admin)
            check(reported(admin, 0)[-1] == (expected, 0), label, reported(admin, 0))
            command(admin, '/difficulty', 'difficulty is ' + NAMES[expected].title())
            # Player sync precedes the next ten-tick activation window for
            # restored chunks. Require the wire spawns before querying rows.
            command(admin, '/tp 8.5 -59 8.5', 'Teleported')
            for name, kind in species[:2]:
                check(wait_until(lambda: arrow_spawns(admin, 0, kind), 5), 'missing saved mob', name)
            for name, _ in species:
                cond = 'if' if name in ('cow', 'shulker') else 'unless'
                command(admin, f'/execute {cond} entity @e[type={name}]', 'Test passed')
            print('PASS', label, NAMES[expected], 'saved mobs', flush=True)
    (out / 'result.json').write_text(json.dumps(dict(hits=results, boots=3), indent=2) + '\n', encoding='utf8')
    print('PASS', out / 'result.json', flush=True)


if __name__ == '__main__':
    main()
