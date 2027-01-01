#!/usr/bin/env python3
"""Check the operator command tree, suggestions and writes on an isolated 774 host.

--tables is the directory containing nativeNNN-tables. Use --replay to check
existing captures, optionally with --stock-out, --references, --java and --java25.
"""
from collections import Counter
import json
from pathlib import Path
import secrets

from release_chunks import require
from release_gameplay import connection_id, packed_position
from release_wire import list_command, offline_id, probe, replay, unsigned_command
from run_native773 import TABLES, TARGET, parser, profile_for
from run_play393_dual import sha256_file, stop_process, tree_snapshot, write_json
from run_release_play import check_status, free_ports, stage, start_backend, stop_host, wait_log
from viaproxy import check_java, encode_string, encode_varint

RELEASES = TARGET | {774: '1.21.11'}
SUGGESTIONS = (('/xp q', ['query']), ('/whitelist re', ['reload', 'remove']),
               ('/gamerule advance_time t', ['true']))


def suggestions(protocol):
    # 1.18–1.19.2 use a single word plus server completion for game modes.
    return SUGGESTIONS + (('/gamemode sur', ['survival']),) if protocol <= 760 else SUGGESTIONS


def read_tree(data, protocol):
    # Independent of the translation tables. Values come from each vanilla
    # server's command_argument_type report and the active parser classes.
    if protocol >= 778:
        ids = (12, 1, 61, 47, 19, 58, 43, 24)
    elif protocol >= 771:
        ids = (6, 8, 10, 29, 42, 43, 47, 3)
    elif protocol >= 766:
        ids = (6, 8, 10, 28, 41, 42, 46, 3)
    elif protocol == 765:
        ids = (6, 8, 10, 28, 40, 41, 45, 3)
    elif protocol <= 758:
        ids = ('minecraft:entity', 'minecraft:block_pos', 'minecraft:vec3', 'minecraft:rotation',
               'brigadier:string', 'minecraft:time', 'minecraft:resource_location', 'brigadier:integer')
    elif protocol <= 760:
        ids = (6, 8, 10, 27, 5, 42, 33, 3)
    else:
        ids = (6, 8, 10, 27, 39, 40, 44, 3)
    entity, block, vec, rotation, mode, time, key, integer = ids
    strings = (62, 42, 20) if protocol >= 778 else ('brigadier:string',) if protocol <= 758 else (5,)
    count = data.varint()
    require(0 < count < 8192, 'unreasonable command node count')
    nodes, arguments, providers = [], Counter(), []
    for i in range(count):
        flags = data.read(1)[0]
        kind = flags & 3
        require(kind != 3 and (kind == 0) == (i == 0), 'invalid node type')
        size = data.varint()
        require(0 <= size <= count, 'invalid children count')
        children = [data.varint() for _ in range(size)]
        require(len(set(children)) == size and all(0 <= c < count for c in children), 'invalid child')
        if flags & 8:
            require(0 <= data.varint() < count, 'invalid redirect')
        name = data.string() if kind else None
        nodes.append((name, children))
        if kind == 2:
            typ = data.string() if protocol <= 758 else data.varint()
            arguments[typ] += 1
            if typ in strings:
                if protocol < 778:
                    string_mode = data.varint()
                    require(string_mode in (0, 1, 2), 'unknown Brigadier string mode')
                    if protocol <= 760 and name == 'gamemode':
                        require(string_mode == 0 and flags & 16, 'expected mode word and server suggestions')
            elif typ == entity:
                require(data.read(1)[0] <= 3, 'invalid entity parser flags')
            elif typ == vec and protocol >= 778:
                require(data.read(1)[0] == 1, 'missing Vec3 centerCorrect')
            elif typ == key:
                if protocol <= 760:
                    require(name == 'advancement' and flags & 16, 'wrong resource location')
                else:
                    require(data.string() == 'minecraft:advancement', 'wrong resource registry')
            elif typ == time:
                if protocol >= 778:
                    require(data.read(1)[0] == 1, 'wrong time MinMaxBounds flags')
                if protocol >= 762:
                    require(data.unpack('>i')[0] == 0, 'wrong time minimum')
            elif typ == integer:
                bounds = data.read(1)[0]
                require(bounds <= 3, 'invalid integer parser flags')
                for _ in range(bounds.bit_count()):
                    data.unpack('>i')
            else:
                require(typ in (vec, block, rotation, mode), f'unknown argument type {typ}')
        if flags & 16:
            provider = data.varint() if protocol >= 778 else data.string()
            require(kind == 2 and provider == (0 if protocol >= 778 else 'minecraft:ask_server'),
                    f'unexpected provider {provider!r}')
            providers.append(name)
    require(data.varint() == 0, 'root index')
    data.finish()
    roots = {nodes[child][0] for child in nodes[0][1]}
    require({'advancement', 'gamemode', 'setblock', 'teleport', 'time', 'xp', 'whitelist'} <= roots,
            'missing operator-only root commands')
    require(all(arguments[k] for k in ids) and any(arguments[k] for k in strings)
            and providers.count('criterion') == 2, 'missing argument types or custom suggestions')
    if protocol <= 760:
        require(providers.count('gamemode') >= 2 and providers.count('advancement') == 8,
                'missing legacy argument providers')
    return {'nodes': count, 'roots': len(roots), 'providers': providers,
            'arguments': {str(k): value for k, value in arguments.items()}}


class Operator:
    target = (7, 5, 8)

    def __init__(self, desc):
        self.desc = desc
        self.awaiting_list = self.pending = False
        self.request = self.writes = 0

    def observe(self, kind, data, row):
        cb, p = self.desc.cb, self.desc.protocol
        if kind == cb['COMMANDS']:
            row.setdefault('trees', []).append(read_tree(data, p))
        if not self.pending:
            return
        if kind == cb['COMMAND_SUGGESTIONS']:
            text, expected = suggestions(p)[self.request - 1]
            start = text.rindex(' ') + 1
            got = tuple(data.varint() for _ in range(4))
            require(got == (self.request, start, len(text) - start, len(expected)),
                    f'wrong suggestion range or count for {text!r}: {got!r}')
            values = []
            for _ in expected:
                values.append(data.string())
                require(data.read(1)[0] == 0, 'unexpected suggestion tooltip')
            data.finish()
            require(sorted(values) == expected, f'wrong suggestions {values!r}')
            row.setdefault('suggestions', {})[text] = values
        elif kind == cb['BLOCK_UPDATE']:
            if not self.writes or bytes(data.read(8)) != packed_position(p, self.target):
                return
            state = data.varint()
            data.finish()
            require(state == 2 - self.writes, f'wrong setblock state {state}')
            row.setdefault('states', []).append(state)
        else:
            return
        self.pending = False

    def step(self, wire, chunk, row, timestamp):
        if self.pending or self.awaiting_list or row['unique_chunks'] < 9 or not row.get('trees'):
            return
        require(row['position'][:3] == [8.5, 5., 8.5] and chunk['sample_state'] == 0,
                'wrong starting point or non-empty test block')
        probes = suggestions(self.desc.protocol)
        if self.request < len(probes):
            text = probes[self.request][0]
            self.request += 1
            wire.send(self.desc.sb['COMMAND_SUGGESTION'], encode_varint(self.request) + encode_string(text))
        elif self.writes < 2:
            material = ('stone', 'air')[self.writes]
            self.writes += 1
            wire.send(*unsigned_command(self.desc, timestamp, 'setblock 7 5 8 ' + material))
        else:
            wire.send(*list_command(self.desc, timestamp))
            self.awaiting_list = True
            return
        self.pending = True


def profile(args, protocol):
    tables = args.tables / f'native{773 if protocol == 774 else protocol}-tables'
    return profile_for(tables, RELEASES[protocol])


def recheck(args, report):
    require([row['protocol'] for row in report['sessions']] == report['protocols'], 'incomplete run')
    for row in report['sessions']:
        p = row['protocol']
        desc = profile(args, p)
        trace = args.out / row['trace']
        require(row['wire_pass'] and row['release'] == desc.release and sha256_file(trace) == row['digest'],
                'invalid trace identity')
        same = replay(trace, desc, row, game=Operator(desc))
        require(all(row.get(k) == value for k, value in same.items()) and same.get('states') == [1, 0]
                and len(same['suggestions']) == len(suggestions(p)), 'live and replay disagree')


def run(args):
    out = args.out.resolve()
    for source in (args.world, args.classes, args.demo, args.tables, args.host.parent):
        require(not out.is_relative_to(source.resolve(strict=True)), 'output inside inputs')
    out.mkdir(parents=True)
    tables = {p: args.tables / f'native{p}-tables' for p in args.protocols if p in TABLES}
    for p, base in tables.items():
        require(sha256_file(base / TABLES[p][0]) == TABLES[p][1], f'unverified table for {p}')
    before = tree_snapshot(args.world)
    nonce = secrets.token_hex(3)
    ctl, motd, port = 'Ctl' + nonce, 'Operators' + nonce, free_ports()[0]
    users = {p: f'Op{p}{nonce}' for p in args.protocols}
    server = stage(args, out, ctl, port, motd)
    ops = [{'name': name, 'uuid': str(offline_id(name)), 'level': 4, 'bypassesPlayerLimit': False}
           for name in (ctl, *users.values())]
    (server / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
    require(before['sha256_manifest'] == tree_snapshot(server / 'world')['sha256_manifest'], 'world copy mismatch')
    report = {'source': before, 'protocols': args.protocols, 'sessions': [], 'pass': False,
              'bridge': sha256_file(args.host.with_name('mcchajian_bridge.dll'))}
    log = out / 'host.log'
    host = None
    try:
        host = start_backend(args, server, port, log, len(users) + 1, compatibility=tables)
        wait_log(log, '[host] holding for ', host, args.startup_timeout)
        for p, name in users.items():
            desc = profile(args, p)
            check_status(port, p, motd)
            trace = out / (name + '.bin.gz')
            row = probe(port, desc, name, args.timeout, trace, game=Operator(desc))
            row.update(digest=sha256_file(trace))
            report['sessions'].append(row)
            require(row['wire_pass'], f'{p} {name} failed: {row.get("error")}')
            logged = wait_log(log, f'unregister player "{name}"', host, 12)
            conn = connection_id(logged, row)
            wait_log(log, f'[net] close conn={conn}\n', host, 12)
            print('PASS operator', desc.release, row['trees'][0]['nodes'], 'nodes', flush=True)
        stop_host(host, port, motd, ctl, profile(args, 774))
        report['shutdown'] = stop_process(host, 'Astrium')
        host = None
        recheck(args, report)
        report['pass'] = True
    finally:
        if host is not None:
            report['cleanup'] = stop_process(host, 'Astrium')
        report['source_unchanged'] = before == tree_snapshot(args.world)
        report['pass'] &= report['source_unchanged']
        write_json(out / 'report.json', report)
    require(report['pass'], 'source changed')
    return report


def main():
    ap = parser()
    ap.description = __doc__
    ap.add_argument('--protocols', nargs='+', type=int, choices=sorted(RELEASES), default=sorted(RELEASES))
    ap.add_argument('--replay', action='store_true')
    ap.add_argument('--stock-out', type=Path)
    ap.add_argument('--references', type=Path)
    ap.add_argument('--java', type=Path)
    ap.add_argument('--java25', type=Path)
    args = ap.parse_args()
    require(len(set(args.protocols)) == len(args.protocols), 'duplicate protocol')
    if args.replay:
        report = json.loads((args.out / 'report.json').read_text('utf8'))
        require(report['pass'] and report['source_unchanged'], 'invalid capture')
        recheck(args, report)
    else:
        report = run(args)
    print('PASS replay', len(report['sessions']), 'operator sessions', flush=True)
    if args.stock_out:
        from verify_native773 import official
        target = args.stock_out.resolve()
        for source in (args.out, args.tables, args.references):
            require(not target.is_relative_to(source.resolve(strict=True)), 'output inside input')
        target.mkdir(parents=True)
        java = [check_java(runtime)[0] for runtime in (args.java, args.java25)]
        records = {}
        for row in report['sessions']:
            release = row['release']
            traces = [args.out.resolve() / row['trace']]
            records[release] = official(java[row['protocol'] >= 775], args.references, release, traces,
                                        target, expected=(1, 0, 0))
            print('PASS stock', release, records[release]['frames'], flush=True)
        write_json(target / 'report.json', records)


if __name__ == '__main__':
    main()
