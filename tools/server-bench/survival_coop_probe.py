#!/usr/bin/env python3
"""Two unprivileged survival players share resources in a fresh world, then rejoin."""
from __future__ import annotations

from contextlib import contextmanager
import json
from pathlib import Path
import struct
import tempfile
from types import SimpleNamespace

from mob_probe import parse_add_entity
from survival_route_probe import (
    CACHE, EMPTY, OVEN, PLAYER, SEED, SURVIVAL_PACKETS, TABLE, Route, Survivor,
    arguments, check, content, fp, generation_protocol, item, login, profile, result, terrain, world,
)
from survival_stronghold import hashes, record_hash, runtime_hashes, saved_inventory


MINER = 'TrailMiner'
USERS = (PLAYER, MINER)


class MixedHost:
    """Start the 774 host with one compatibility table and two separate raw captures."""

    def __init__(self, tables, protocol):
        from survival_route_compat import Adapter
        from survival_route_legacy import LegacyAdapter
        self.builder = Adapter(tables, 774)
        self.miner = (LegacyAdapter if protocol <= 760 else Adapter)(tables, protocol)
        self.protocol, self.folder = protocol, self.miner.folder

    def create(self, port, out):
        return self.builder.create(port, out)

    def create_miner(self, port, directory, previous):
        from survival_route_legacy import LegacyClient, boolean

        class PairedClient(LegacyClient):
            def old_profile(self, data):
                # The old solo adapter rejects any UUID but its own. In this
                # session the server also lists the existing, non-op builder.
                if bytes(data.data[2:18]) != fp.offline_uuid(PLAYER):
                    return super().old_profile(data)
                check(data.varint() == 0 and data.varint() == 1 and
                      bytes(data.read(16)) == fp.offline_uuid(PLAYER) and
                      data.string() == PLAYER and data.varint() == 0 and data.varint() == 0,
                      'unexpected peer profile')
                data.varint()  # latency
                check(not boolean(data) and (self.protocol < 759 or not boolean(data)),
                      'unexpected peer display or signature')
                data.finish()
                return None

        directory.mkdir()
        peer = (PairedClient(self.miner, port, directory) if self.protocol <= 760
                else self.miner.create(port, directory))
        peer.name = MINER
        peer.generation = generation_protocol(self.protocol)
        peer.prepare_stage('coop', previous)
        return peer


def traces(out, players):
    for r, root in zip(players, (out, out / MINER)):
        if hasattr(r.bot, 'evidence'):
            wire = r.bot.evidence()
            metadata = dict(name=r.bot.name, wire=wire)
            (root / 'results.json').write_text(json.dumps(metadata, indent=2), encoding='utf8')


class Handoff:
    """Check both players saw each physical pickup from the original packet bodies."""

    def __init__(self, profile):
        self.profile = profile
        self.entity = None
        self.drops = 0
        self.receipts = []

    def sent(self, pid, body):
        if pid == self.profile.sb['PLAYER_ACTION']:
            action, after = fp.read_vi(body)
            check(action != 4, 'unexpected single-item drop')
            if action == 3:
                check(body[after:after + 9] == bytes(9), 'bad stack-drop position')
                self.drops += 1

    def received(self, pid, body):
        if pid == self.profile.cb['LOGIN']:
            self.entity, = struct.unpack_from('>i', body)
        if pid == self.profile.cb['TAKE_ITEM_ENTITY']:
            entity, offset = fp.read_vi(body)
            recipient, offset = fp.read_vi(body, offset)
            count, offset = fp.read_vi(body, offset)
            check(offset == len(body) and entity and recipient and count, 'malformed item pickup')
            self.receipts.append((entity, recipient, count))

    @staticmethod
    def compare(actors, transfers):
        builder, miner = actors
        check(builder.entity and miner.entity and builder.entity != miner.entity, 'invalid player pair')
        check(builder.drops == len(transfers) and miner.drops == 0, 'unexpected stack drops')
        if transfers:
            check(len(transfers) == len(set(transfers)) == 2, 'expected two distinct thrown items')
            expected = [(transfers[0], miner.entity, 1), (transfers[1], miner.entity, 2)]
            for actor in actors:
                check([r for r in actor.receipts if r[0] in transfers] == expected,
                      'unconfirmed transfers or unexpected recipient', actor.receipts[:6], expected)
        else:
            check(not any(actor.receipts for actor in actors), 'unexpected pickup on restart')


def audit_inventory(report, source):
    check([row['name'] for row in report['players']] == list(USERS), 'incorrect player identities')
    for saved in report['players']:
        name = saved['name']
        data = profile(source, name)
        slots = [(count, code, {int(key): val for key, val in patch.items()})
                 for count, code, patch in saved['slots']]
        player = SimpleNamespace(pocket=SimpleNamespace(slots=slots, refresh=lambda: None, cursor=EMPTY))
        actual, wear = saved_inventory(player, data)
        expected = ({'OAK_PLANKS': 6} if name == PLAYER else
                    {'WOODEN_PICKAXE': 1, 'STONE_PICKAXE': 1, 'IRON_INGOT': 1, 'DIRT': 7})
        damage = {} if name == PLAYER else {'WOODEN_PICKAXE': 12, 'STONE_PICKAXE': 1}
        check(actual == saved['items'] == expected and wear == saved['wear'] == damage
              and tuple(data['Pos']) == tuple(saved['position']), 'inconsistent profile', name, actual, wear)


def readback(args):
    from survival_route_compat import Adapter, check_trace
    from verify_native773 import official
    from viaproxy import check_java
    root = args.replay.resolve(strict=True)
    report = json.loads((root / 'results.json').read_text(encoding='utf8'))
    path = Path(tempfile.mkdtemp(prefix='coop-readback-', dir=args.out.resolve()))
    print('Independent decoder output', path, flush=True)
    check(len(report['protocols']) == 2 and report['protocols'][0] == 774
          and report['seed'] == SEED, 'unsupported world or recorder')
    jdk21 = check_java(args.java)[0]
    jdk25 = check_java(args.java25)[0] if args.java25 else None
    check(report['protocols'][1] < 775 or jdk25, 'missing --java25 for 26.x')
    rows = []
    for stage in ('start', 'resume'):
        source = root / stage
        check(record_hash(hashes(source / 'world')) == report['saves'][stage], 'changed world', stage)
        audit_inventory(report, source)
        actors = []
        for who, directory, protocol in zip(USERS, (source, source / MINER), report['protocols']):
            metadata = json.loads((directory / 'results.json').read_text(encoding='utf8'))
            wire = metadata['wire']
            if 'generation_protocol' in wire:
                check(wire['generation_protocol'] == generation_protocol(report['protocols'][1]),
                      'cooperative generation settings disagree', who, stage)
            check(metadata['name'] == who and wire['protocol'] == protocol
                  and wire['stage'] == 'coop' and wire['source_stage'] == ('coop' if stage == 'resume' else None)
                  and record_hash(wire) == report['wire'][stage][who], 'changed wire record', who, stage)
            adapter = Adapter(args.tables, protocol, release=wire['release'])
            actors.append(Handoff(adapter.profile))
            trace = check_trace(directory, wire, profile=adapter.profile, identity=who, observer=actors[-1])
            output = path / f'{stage}-{who}'
            output.mkdir()
            moved = sum(wire['outbound'].get(key, 0) for key in ('MOVE_PLAYER_POS', 'MOVE_PLAYER_POS_ROT'))
            stock = official(jdk25 if protocol >= 775 else jdk21, args.references, wire['release'], [trace], output,
                             expected=(1, 0, moved), terrain=wire['terrain'])
            check_trace(directory, wire, profile=adapter.profile, identity=who, expected_frames=stock['frames'])
            rows.append(dict(stage=stage, who=who, wire=wire['trace_sha256'], codec=stock))
            result(f"{stage} {who} {wire['release']} stock readback {stock['frames']} frames")
        Handoff.compare(actors, report['transfers'] if stage == 'start' else [])
    (path / 'readback.json').write_text(json.dumps(rows, indent=2), encoding='utf8')
    result(f"both players, both sessions, {sum(row['codec']['frames'] for row in rows)} frames")


@contextmanager
def partner(args, out, first, previous=None):
    second = (args.compatibility.create_miner(first.port, out / MINER, previous / MINER if previous else None)
              if args.compatibility else Survivor(first.port, MINER))
    try:
        login(second)
        check(first.entity_id != second.entity_id, 'duplicate player id', first.entity_id)
        yield second
    finally:
        second.close()
        check(not second.is_alive(), 'second survivor is still online')


def give_stack(builder, miner, kind, count):
    """Drop the selected stack in front of the miner. Require one pickup on both clients."""
    builder.select(kind)
    actors = [builder.bot, miner.bot]
    starts = [len(bot.packets) for bot in actors]
    check(builder.pocket.total(kind) == count and miner.pocket.total(kind) == 0,
          'unexpected handoff inventory', kind)
    builder.bot.send(0x1f, struct.pack('>ffB', -90., 30., 1))
    builder.bot.player_action(3, 0, 0, 0, 0, builder.next_seq())
    builder.wait_for(kind, 0)
    miner.wait_for(kind, count)
    wires = []
    for bot, start in zip(actors, starts):
        frame = bot.wait_packet(lambda p: p[0] == 0x7a, 5, start)
        raw = check(frame, 'missing pickup animation', bot.name)[1]
        entity, off = fp.read_vi(raw)
        check(raw == fp.vi(entity) + fp.vi(miner.bot.entity_id) + fp.vi(count),
              'wrong picker or count', bot.name, raw)
        check(any(pid == 1 and fp.read_vi(body)[0] == entity and parse_add_entity(body)['type'] == 71
                  for pid, body, _ in bot.packets[start:]), 'pickup without a visible item', bot.name, entity)
        wires.append(entity)
    check(wires[0] == wires[1], 'different item ids on the two clients', wires)
    result(f'{builder.bot.name} threw {count} {kind} to {miner.bot.name}, both saw pickup {wires[0]}')
    return wires[0]


def observe(menu, since, storage, timeout=12):
    """Wait for the server to notify this viewer, without sending an extra click."""
    def matches(frame):
        pid, raw, _ = frame
        if pid != 0x12 or fp.read_vi(raw)[0] != menu.window:
            return False
        _, _, slots, _ = content(raw)
        return slots[:3] == storage

    packet = menu.bot.wait_packet(matches, timeout, since)
    check(packet, 'missing shared furnace update', menu.bot.name, storage, menu.window)
    _, menu.state, menu.slots, menu.cursor = content(packet[1])
    check(menu.cursor == EMPTY, 'ghost cursor on shared menu', menu.bot.name, menu.cursor)


def smelt(builder, miner):
    """One player supplies the ore and takes the output. The other pays the fuel."""
    fuel = builder.open(OVEN)
    ore = miner.open(OVEN)
    empty = [EMPTY] * 3
    check(fuel.slots[:3] == ore.slots[:3] == empty, 'furnace was not empty')
    first = len(builder.bot.packets)
    ore.click(ore.slot('RAW_IRON'), mode=1)
    input_stack = [(1, item('RAW_IRON'), {}), EMPTY, EMPTY]
    check(ore.slots[:3] == input_stack and not ore.total('RAW_IRON'), 'input not committed')
    observe(fuel, first, input_stack)
    slot = fuel.slot('OAK_PLANKS')
    fuel.click(slot)
    check(fuel.cursor == (7, item('OAK_PLANKS'), {}), 'missing planks')
    points = [len(m.bot.packets) for m in (fuel, ore)]
    fuel.click(1, button=1)
    check(fuel.cursor == (6, item('OAK_PLANKS'), {}), 'failed to split one plank', fuel.cursor)
    fuel.click(slot)
    check(fuel.total('OAK_PLANKS') == 6 and fuel.cursor == EMPTY, 'wrong fuel payment', fuel.cursor)
    for menu, start in zip((fuel, ore), points):
        observe(menu, start, [EMPTY, EMPTY, (1, item('IRON_INGOT'), {})], 35)
        progress = []
        for pid, raw, _ in menu.bot.packets[start:]:
            if pid == 0x13:
                window, offset = fp.read_vi(raw)
                if window == menu.window:
                    progress.append(struct.unpack_from('>hh', raw, offset))
        check(any(k == 0 and v > 0 for k, v in progress) and
              any(k == 2 and 0 < v < 200 for k, v in progress),
              'missing burn/cook updates', menu.bot.name, progress[:5])
    first = len(builder.bot.packets)
    ore.click(2, mode=1)
    check(ore.slots[:3] == empty and ore.total('IRON_INGOT') == 1, 'miner missed output', ore.slots)
    observe(fuel, first, empty)
    check(not fuel.total('IRON_INGOT'), 'builder also received the same output')
    fuel.close()
    ore.close()
    miner.wait_for('IRON_INGOT', 1)
    builder.wait_for('IRON_INGOT', 0)
    result('both players observed the same input, burn, cook progress, output and removal')


def snapshot(route):
    route.check_alive()
    route.check_session(0)
    route.pocket.refresh()
    check(route.pocket.cursor == EMPTY, 'cursor left occupied')
    check(set(route.bot.sent) <= SURVIVAL_PACKETS, 'unexpected survivor action')
    return {'name': route.bot.name, 'position': route.pos, 'slots': list(route.pocket.slots),
            'sent': {hex(kind): count for kind, count in route.bot.sent.items()}}


def play(args, registry, out):
    with world(args, out) as first:
        builder = Route(first, registry)
        builder.start()
        with partner(args, out, first) as second:
            miner = Route(second, registry)
            check(miner.block(TABLE) == 'crafting_table', 'miner cannot see placed workbench')
            miner.step(39, 67, -14)
            miner.step(40, 66, -14)
            transfers = [give_stack(builder, miner, 'WOODEN_PICKAXE', 1),
                         give_stack(builder, miner, 'STICK', 2)]
            check(transfers[0] != transfers[1], 'item id reused', transfers)
            builder.step(*CACHE)
            miner.step(39, 67, -14)
            miner.step(*OVEN)
            miner.mine()
            check(builder.block(OVEN) == 'furnace', 'builder missed furnace placement')
            smelt(builder, miner)
            players = [builder, miner]
            states = [snapshot(r) for r in players]
    traces(out, players)
    return verify(out, players, states), transfers


def verify(out, players, states):
    for route, data in zip(players, states):
        disk = profile(out, route.bot.name)
        check(tuple(disk['Pos']) == data['position'], 'position changed on disk', route.bot.name)
        counts, wear = saved_inventory(route, disk)
        if route.bot.name == PLAYER:
            check(counts == {'OAK_PLANKS': 6} and not wear, 'builder conservation', counts, wear)
        else:
            expected = {'WOODEN_PICKAXE': 1, 'STONE_PICKAXE': 1, 'IRON_INGOT': 1,
                        'DIRT': route.breaks['dirt'] + route.breaks['grass_block'] - 1}
            check(counts == expected and wear == {'WOODEN_PICKAXE': 12, 'STONE_PICKAXE': 1},
                  'miner conservation', counts, expected, wear)
        data.update(items=counts, wear=wear)
    return states


def reload(args, registry, original, out, states):
    with world(args, out, original) as first, partner(args, out, first, original) as second:
        players = []
        for bot, state in zip((first, second), states):
            def restore(r):
                check(r.pos == state['position'] and r.pocket.slots == state['slots'],
                      'different inventory or position after reload', r.bot.name, r.pos, r.pocket.slots)
                saved_inventory(r, profile(original, r.bot.name))

            player = Route(bot, registry, resume=SimpleNamespace(restore=restore))
            check(player.block(OVEN) == 'furnace' and player.block(TABLE) == 'crafting_table',
                  'shared workstation did not persist', bot.name)
            players.append(player)
        menus = [r.open(OVEN) for r in players]
        for menu in menus:
            check(menu.slots[:3] == [EMPTY] * 3 and not menu.total('RAW_IRON'),
                  'cooked input or output came back', menu.bot.name)
            menu.close()
        for r, state in zip(players, states):
            check(snapshot(r)['slots'] == state['slots'], 'reopen changed player inventory')
    traces(out, players)
    for r, previous in zip(players, states):
        counts, damage = saved_inventory(r, profile(out, r.bot.name))
        check(counts == previous['items'] and damage == previous['wear'],
              'second shutdown changed inventory', counts, damage)
    result('two distinct profiles, exact slots, positions and tool wear persisted across a host restart')


def main():
    parser = arguments(__doc__)
    parser.add_argument('--metrics', action='store_true', help='Measure host CPU and native tick work')
    parser.add_argument('--tables', type=Path, help='Record both clients using the specified release tables')
    parser.add_argument('--partner-protocol', type=int, choices=range(755, 779), default=774)
    parser.add_argument('--replay', type=Path, help='Replay both pairs of raw captures without launching a host')
    parser.add_argument('--references', type=Path, help='Directory of verified Mojang JARs for --replay')
    parser.add_argument('--java', type=Path, help='JDK 21 executable for --replay')
    parser.add_argument('--java25', type=Path, help='Additional JDK 25 executable for 26.x --replay')
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    if args.replay:
        if not (args.references and args.java and args.tables):
            parser.error('--replay requires --tables, --references and --java')
        return readback(args)
    if args.partner_protocol != 774 and not args.tables:
        parser.error('a non-774 partner requires --tables')
    args.compatibility = MixedHost(args.tables, args.partner_protocol) if args.tables else None
    args.attempt = SimpleNamespace(leg={'stage': 'coop'})
    args.blaze = args.pearls = False
    out = Path(tempfile.mkdtemp(prefix='survival-coop-', dir=args.out.resolve()))
    print('Isolated cooperative worlds', out, flush=True)
    runtime = runtime_hashes(args)
    registry = terrain.Bridge(args.host.resolve().with_name('mcchajian_bridge.dll'))
    first, second = out / 'start', out / 'resume'
    states, transfers = play(args, registry, first)
    frozen = hashes(first / 'world')
    reload(args, registry, first, second, states)
    check(frozen == hashes(first / 'world'), 'the first save changed during verification')
    wire = {}
    if args.compatibility:
        for stage in (first, second):
            wire[stage.name] = {who: record_hash(json.loads((path / 'results.json').read_text('utf8'))['wire'])
                                for who, path in zip(USERS, (stage, stage / MINER))}
    evidence = dict(seed=SEED, protocols=[774, args.partner_protocol], runtime=runtime, wire=wire,
                    saves=dict(start=record_hash(frozen), resume=record_hash(hashes(second / 'world'))),
                    transfers=transfers, players=states)
    (out / 'results.json').write_text(json.dumps(evidence, indent=2), encoding='utf8')
    result(f'cooperative survival completed in {out}')


if __name__ == '__main__':
    main()
