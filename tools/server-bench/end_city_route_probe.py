#!/usr/bin/env python3
"""Walk from the earned dragon egg to the End city and back across a player-built bridge."""
from __future__ import annotations

from collections import Counter, deque
import json
from pathlib import Path
import struct
import tempfile
from types import SimpleNamespace

from survival_end import return_home
from survival_route_probe import AIR, PLAYER, Route, arguments, check, item, profile, result, terrain, world
from survival_stronghold import Checkpoint, hashes, record_hash, runtime_hashes, saved_inventory

RIM = (1, 65, -3)
ANCHOR = (43, 43)
CITY = (104, 69, 104)


def footholds(r):
    """Find a route between the pillars using only the initial visible island terrain."""
    queue = deque([RIM])
    parents = {RIM: None}
    while queue:
        x, y, z = here = queue.popleft()
        if (x, z) == ANCHOR:
            trail = []
            while here is not None:
                trail.append(here)
                here = parents[here]
            return trail[::-1]
        for a, c in ((x + 1, z), (x, z + 1), (x - 1, z), (x, z - 1)):
            if not (-5 <= a <= 46 and -6 <= c <= 46):
                continue
            for b in (y, y + 1, y - 1):
                step = (a, b, c)
                if (step in parents or r.block((a, b - 1, c)) not in ('end_stone', 'bedrock')
                        or any(r.block((a, k, c)) not in AIR for k in (b, b + 1))
                        or (b > y and r.block((x, y + 2, z)) not in AIR)
                        or (b < y and r.block((a, y + 1, c)) not in AIR)):
                    continue
                parents[step] = here
                queue.append(step)
                break
    raise AssertionError('no safe route between the obsidian pillars')


def step(r, dest):
    r.bot.send(0x1f, struct.pack('>ffB', 0., 68., 1))
    r.step(*dest)


def bridge(r, trail):
    """Raise a staircase above the outer islands, then extend its floor to the north wall."""
    start = r.pocket.total('COBBLESTONE')
    spent = 0
    x, y, z = trail[-1]
    check((x, z) == ANCHOR and 55 <= y <= 65, 'unexpected island edge', r.pos)
    turns = [(1, 0)] * (CITY[0] - x) + [(0, 1)] * (CITY[2] - 3 - z)
    check(start >= len(turns) + (CITY[1] - y), 'need more mined stone', start)

    def select():
        if r.pocket.slots[36 + r.hot][1] != item('COBBLESTONE'):
            r.select('COBBLESTONE')

    for index, (dx, dz) in enumerate(turns, 1):
        x, z = x + dx, z + dz
        under = (x, y - 1, z)
        if r.block(under) in AIR:
            select()
            r.extend_edge(dx, dz, 'cobblestone')
            spent += 1
        else:
            check(r.block(under) == 'end_stone', 'unsupported bridge foundation', under, r.block(under))
        if y < CITY[1]:
            if r.block((x, y, z)) in AIR:
                select()
                r.place((x, y, z), 'cobblestone')
                spent += 1
            else:
                check(r.block((x, y, z)) == 'end_stone', 'unexpected staircase obstacle', x, y, z)
            y += 1
        step(r, (x, y, z))
        trail.append((x, y, z))
        if index % 24 == 0:
            result(f'crossed {index} bridge cells at {r.pos} using {spent} cobblestone')
    r.wait_for('COBBLESTONE', start - spent)
    check(r.pos == (104.5, 69., 101.5), 'wrong approach to city', r.pos)
    return spent


def tool_life(data):
    return sum(131 - stack.get('components', {}).get('minecraft:damage', 0)
               for stack in data['Inventory'] if stack['id'] == 'minecraft:stone_pickaxe')


def expected(city, source, state):
    actual, _ = saved_inventory(city, state)
    previous = Counter(source.data['items'])
    previous.update(COBBLESTONE=-city.spent, PURPUR_BLOCK=2)
    check(previous == actual, 'unexplained change to supplies', previous, actual)
    check(tool_life(state) + 2 == tool_life(source.player), 'doorway did not cost two tool uses')
    check(state['XpTotal'] == source.player['XpTotal'] and state['Health'] > 0
          and state['playerGameType'] == 0 and tuple(state['Pos']) == city.pos,
          'unexpected game mode, health, XP or position')
    return actual


def tower(r):
    for x, y, z, material in (
            (104, 68, 104, 'purpur_block'), (104, 74, 104, 'purpur_block'),
            (102, 72, 104, 'end_rod'), (106, 72, 104, 'end_rod'),
            (120, 64, 104, 'purpur_block'), (120, 72, 104, 'end_rod'),
            (118, 69, 104, 'white_wool'), (119, 67, 109, 'end_stone_bricks')):
        check(r.block((x, y, z)) == material, 'tower or ship landmark', x, y, z, material, r.block((x, y, z)))
    result('verified the purpur tower, paired end rods and adjacent ship with wool sails')


def outbound(r):
    r.check_alive()
    check(r.dimension == 2 and r.pos == (1.5, 65., -2.5), 'must start on the exit rim')
    trail = footholds(r)
    for cell in trail[1:]:
        step(r, cell)
    result(f'walked {len(trail) - 1} cells between the pillars to {r.pos}')
    spent = bridge(r, trail)
    tower(r)
    r.select('STONE_PICKAXE')
    check(r.pocket.slots[36 + r.hot][2].get(3, 0) <= 128, 'insufficient pick durability for doorway')
    for h in (70, 69):
        r.dig((104, h, 102), 'purpur_block', 15, 2)
    for z in (102, 103, 104):
        step(r, (104, 69, z))
        trail.append((104, 69, z))
    r.wait_for('PURPUR_BLOCK', 2)
    r.check_session(0)
    result(f'entered the city and retrieved two purpur blocks, bridge cost {spent} cobblestone')
    return trail, spent


def expedition(args):
    from survival_route_compat import Adapter
    args.compatibility = Adapter(args.tables, 774) if args.tables else None
    args.blaze = args.pearls = False
    args.attempt = SimpleNamespace(leg={'stage': 'city'})
    source = Checkpoint(args.resume, args.compatibility)
    check(source.stage == 'egg' and source.data['items'].get('DRAGON_EGG') == 1
          and source.player['XpTotal'] == source.data['xp_before_dragon'] + 12000,
          'supply an earned egg-stage checkpoint with the full dragon reward')
    runtime = runtime_hashes(args)
    check(source.data['runtime'] == runtime or args.upgrade,
          'use the original build or explicitly enable a test of an upgraded copy')
    registry = terrain.Bridge(args.host.resolve().with_name('mcchajian_bridge.dll'))
    args.out.mkdir(parents=True, exist_ok=True)
    root = Path(tempfile.mkdtemp(prefix='end-city-route-', dir=args.out.resolve()))
    print('End city expedition', root, flush=True)
    out, back = root / 'city', root / 'return'
    with world(args, out, source.root) as bot:
        city = Route(bot, registry, resume=source)
        trail, city.spent = outbound(city)
    first = profile(out, PLAYER)
    check(first['Dimension'] == 'minecraft:the_end', 'not saved in the city')
    counts = expected(city, source, first)
    frozen = hashes(out / 'world')
    report = dict(source=record_hash(source.data), runtime=runtime, upgraded=runtime != source.data['runtime'],
                  stage='city', trail=trail, spent=city.spent, inventory=counts, save=record_hash(frozen))
    if args.compatibility:
        report['wire'] = bot.evidence()
    (out / 'results.json').write_text(json.dumps(report, indent=2), encoding='utf8')

    def restore(r):
        check(tuple(first['Pos']) == r.pos and r.pos == (104.5, 69., 104.5), 'incorrect city rejoin')
        r.dimension = 2
        r.spent = city.spent
        expected(r, source, first)

    args.attempt.leg['stage'] = 'home'
    with world(args, back, out) as bot:
        survivor = Route(bot, registry, resume=SimpleNamespace(restore=restore))
        tower(survivor)
        check(all(survivor.block((104, y, 102)) in AIR for y in (69, 70)), 'doorway refilled')
        for cell in reversed(trail[:-1]):
            step(survivor, cell)
        result('retraced the saved bridge from the city to the portal')
        return_home(survivor, source)
        survivor.check_session(1)
    final = profile(back, PLAYER)
    check(final['Dimension'] == 'minecraft:overworld', 'missing portal homecoming')
    expected(survivor, source, final)
    check(runtime_hashes(args) == runtime, 'runtime changed during the expedition')
    check(hashes(out / 'world') == frozen and hashes(source.root / 'world') == source.before,
          'earlier world changed')
    summary = dict(city=record_hash(report), xp=final['XpTotal'], items=counts,
                   stage='home', save=record_hash(hashes(back / 'world')))
    if args.compatibility:
        summary['wire'] = bot.evidence()
    (back / 'results.json').write_text(json.dumps(summary, indent=2), encoding='utf8')
    result(f'egg, XP, two purpur blocks and all remaining supplies accounted for in {root}')


def replay(args):
    from survival_route_compat import Adapter, check_trace, replay_wire
    root = args.readback.resolve(strict=True)
    source = Checkpoint(args.resume, Adapter(args.tables, 774))
    check(source.stage == 'egg' and source.player['XpTotal'] == source.data['xp_before_dragon'] + 12000,
          'not a first-kill egg save')
    args.out.mkdir(parents=True, exist_ok=True)
    audit = Path(tempfile.mkdtemp(prefix='city-readback-', dir=args.out.resolve()))
    print('Independent decoder output', audit, flush=True)
    prior = record_hash(source.data)
    records = []
    for name, stage, link, previous in (('city', 'city', 'source', 'egg'), ('return', 'home', 'city', 'city')):
        folder = root / name
        report = json.loads((folder / 'results.json').read_text(encoding='utf8'))
        check(prior == report[link] and report['save'] == record_hash(hashes(folder / 'world')),
              'changed stage link or saved world', stage)
        prior = record_hash(report)
        state = profile(folder, PLAYER)
        wire = report['wire']
        check(report['stage'] == wire['stage'] == stage and wire['source_stage'] == previous
              and wire['protocol'] == 774 and wire['release'] == '1.21.11', 'wrong wire session', stage)
        check(state['playerGameType'] == 0 and state['Health'] > 0 and
              state['XpTotal'] == source.player['XpTotal'] and
              state['Dimension'] == ('minecraft:the_end' if stage == 'city' else 'minecraft:overworld'),
              'incorrect player state', stage)
        actual = Counter()
        for row in state['Inventory']:
            actual[row['id'].removeprefix('minecraft:').upper()] += row['count']
        if stage == 'city':
            trail = [tuple(cell) for cell in report['trail']]
            check(tuple(state['Pos']) == tuple(a + b for a, b in zip(CITY, (.5, 0., .5))) and
                  trail[0] == RIM and trail[-1] == CITY and
                  all(abs(x-u)+abs(z-w) == 1 and abs(y-v) <= 1
                      for (x, y, z), (u, v, w) in zip(trail, trail[1:])), 'discontinuous route')
            check(report['upgraded'] == (report['runtime'] != source.data['runtime']), 'upgrade flag')
            expected_items = Counter(source.data['items'])
            expected_items.update(COBBLESTONE=-report['spent'], PURPUR_BLOCK=2)
            check(expected_items == report['inventory'] and report['spent'] > 0, 'bridge cost')
        else:
            check(actual == report['items'] and state['XpTotal'] == report['xp'], 'home inventory or XP')
        check(actual == expected_items and actual['DRAGON_EGG'] == 1 and
              tool_life(state) + 2 == tool_life(source.player), 'supplies changed', stage)
        info = replay_wire(folder, wire, args.references, args.java, audit / name, tables=args.tables)
        check_trace(folder, wire, profile=Adapter(args.tables, 774).profile,
                    expected_frames=info['official']['frames'])
        records.append(info)
    (audit / 'readback.json').write_text(json.dumps(records, indent=2), encoding='utf8')
    result(f"verified two city saves and {sum(row['official']['frames'] for row in records)} frames")


def main():
    parser = arguments(__doc__)
    parser.add_argument('--resume', type=Path, required=True, help='A verified first dragon egg stage')
    parser.add_argument('--upgrade', action='store_true', help='Test the original world on another runtime')
    parser.add_argument('--metrics', action='store_true')
    parser.add_argument('--tables', type=Path, help='Required only with a protocol 774 recorded source')
    parser.add_argument('--readback', type=Path, help='Expedition root containing city/ and return/')
    parser.add_argument('--java', type=Path)
    parser.add_argument('--references', type=Path)
    args = parser.parse_args()
    if args.readback:
        if not (args.tables and args.java and args.references) or args.upgrade or args.metrics:
            parser.error('supply --resume, --tables, --java and --references for offline replay')
        replay(args)
    else:
        if args.java or args.references:
            parser.error('--java and --references require --readback')
        expedition(args)


if __name__ == '__main__':
    main()
