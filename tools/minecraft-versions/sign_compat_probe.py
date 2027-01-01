#!/usr/bin/env python3
"""Edit ordinary signs in a private 774 world and replay each release's actual frames.

--tables is the parent of nativeNNN-tables. All inputs are copied before use.
--replay rechecks the traces in --out without starting a host. Add --stock-out
with --references, --java and --java25 to invoke each release's original codec.
"""
import json
from pathlib import Path
import re
import secrets

from release_chunks import require
from release_gameplay import connection_id, packed_position
from release_wire import list_command, modified_utf, probe, replay, unsigned_command
from run_native773 import TABLES, TARGET, parser, profile_for
from run_play393_dual import sha256_file, stop_process, tree_snapshot, write_json
from run_release_play import check_status, free_ports, stage, start_backend, stop_host, wait_log
from viaproxy import check_java, encode_string, encode_varint

RELEASES = TARGET | {774: '1.21.11'}
POINTS = ((8, 5, 6), (8, 5, 10))
LINES = (('星辰中文', '🌍', 'A"\\B', ''), ('背面', '', '🚀🎆', '"\\'))
# Reader.read_string rejects invalid UTF-8 at the framing layer, before the
# Update Sign parser checks embedded control characters in a valid string.
INVALID = ((b'a\0b', ': text contains control character (U+0)'), (b'\xc0\x80', ' truncated/oversized'),
           (b'\xed\xa0\xbc', ' truncated/oversized'), (b'\xe2\x82', ' truncated/oversized'))


def read_sign(data, protocol):
    """Validate the actual tag names, face layout and 4×StringTag component encoding."""
    def string():
        return modified_utf(bytes(data.read(data.unpack('>H')[0])))

    def tag(t, expected=None):
        require(data.unpack('>B')[0] == t, f'wrong sign tag type for {expected}')
        if expected is not None:
            require(string() == expected, f'wrong sign field, expected {expected}')

    def line():
        value = string()
        if protocol < 770:
            value = json.loads(value)
            if protocol < 765:
                require(isinstance(value, dict) and list(value) == ['text'], 'expected literal text object')
                value = value['text']
        require(isinstance(value, str), 'expected plain text component')
        return value

    require(data.varint() == 7, 'wrong sign block entity type')
    tag(10, '' if protocol < 764 else None)
    sides = []
    if protocol < 763:
        lines = []
        for i in range(1, 5):
            tag(8, f'Text{i}')
            lines.append(line())
        sides.append(lines)
        tag(8, 'Color')
        require(string() == 'black', 'wrong classic colour')
        tag(1, 'GlowingText')
        tag(0)
    else:
        for key in ('front_text', 'back_text'):
            tag(10, key)
            tag(1, 'has_glowing_text')
            tag(0)
            tag(8, 'color')
            require(string() == 'black', 'wrong sign colour')
            tag(9, 'messages')
            require(data.unpack('>Bi') == (8, 4), 'sign must contain four StringTags')
            sides.append([line() for _ in range(4)])
            tag(0)
            if key == 'front_text':
                tag(1, 'is_waxed')
                tag(0)
    tag(0)
    data.finish()
    return sides


class Editing:
    target = POINTS[0]

    def __init__(self, profile, *, setup=False, invalid=None):
        self.profile, self.setup, self.invalid = profile, setup, invalid
        self.needed = 1 if profile.protocol < 763 or invalid is not None else 2
        self.pending = self.awaiting_list = False
        self.side = 0

    def observe(self, kind, data, row):
        p, cb = self.profile.protocol, self.profile.cb
        if not self.pending:
            return
        if self.setup and kind == cb['BLOCK_UPDATE']:
            if bytes(data.read(8)) != packed_position(p, POINTS[self.side]):
                return
            state = data.varint()
            data.finish()
            require(state > 0, 'fixture sign placement refused')
            row.setdefault('fixtures', []).append(state)
        elif not self.setup and kind == cb['BLOCK_ENTITY_DATA']:
            require(bytes(data.read(8)) == packed_position(p, POINTS[self.side]), 'wrong sign position')
            value = read_sign(data, p)
            expected = [[''] * 4 for _ in range(self.needed)]
            expected[self.side] = list(LINES[self.side])
            require(self.invalid is None and value == expected, f'wrong sign text {value!r}')
            row.setdefault('signs', []).append(value)
        else:
            return
        self.pending = False
        self.side += 1

    def step(self, wire, chunk, row, timestamp):
        if self.pending or self.awaiting_list or row['unique_chunks'] < 9:
            return
        require(row['position'][:3] == [8.5, 5., 8.5], 'wrong flat world spawn')
        p = self.profile.protocol
        if self.side == self.needed:
            wire.send(*list_command(self.profile, timestamp))
            self.awaiting_list = True
            return
        point = POINTS[self.side]
        self.pending = True
        if self.setup:
            x, y, z = point
            wire.send(*unsigned_command(self.profile, timestamp, f'setblock {x} {y} {z} oak_sign'))
            return
        require(chunk['sample_state'] != 0, 'fixture sign missing')
        slot = bytes([1 - self.side])
        body = packed_position(p, point) + (slot if 763 <= p < 777 else b'')
        if self.invalid is None:
            body += b''.join(encode_string(line) for line in LINES[self.side])
        else:
            body += encode_varint(len(self.invalid)) + self.invalid + bytes(3)
        wire.send(self.profile.sb['SIGN_UPDATE'], body + (slot if p >= 777 else b''))


def profile(args, protocol):
    tables = args.tables / f'native{773 if protocol == 774 else protocol}-tables'
    return profile_for(tables, RELEASES[protocol])


def recheck(args, report):
    for row in report['sessions']:
        p = row['protocol']
        desc = profile(args, p)
        trace = args.out / row['trace']
        require(row['wire_pass'] and row['release'] == desc.release and
                sha256_file(trace) == row['digest'], 'invalid trace identity')
        same = replay(trace, desc, row, game=Editing(desc, setup=row['setup']))
        require(all(row.get(k) == value for k, value in same.items()), 'live and replay disagree')


def run(args):
    out = args.out.resolve()
    for source in (args.world, args.classes, args.demo, args.tables, args.host.parent):
        require(not out.is_relative_to(source.resolve(strict=True)), 'output inside inputs')
    out.mkdir(parents=True)
    entries = [p for p in args.protocols if p in TABLES]
    tables = {p: args.tables / f'native{p}-tables' for p in entries}
    for p, base in tables.items():
        require(sha256_file(base / TABLES[p][0]) == TABLES[p][1], f'unverified table for {p}')
    native = profile(args, 774)
    before = tree_snapshot(args.world)
    nonce = secrets.token_hex(3)
    op, motd, port = 'Ctl' + nonce, 'Signs' + nonce, free_ports()[0]
    server = stage(args, out, op, port, motd)
    require(before['sha256_manifest'] == tree_snapshot(server / 'world')['sha256_manifest'], 'world copy mismatch')
    report = {'source': before, 'sessions': [], 'refused': [], 'pass': False,
              'bridge': sha256_file(args.host.with_name('mcchajian_bridge.dll'))}
    log = out / 'host.log'
    host = None
    try:
        guard = [p for p in args.protocols if p in (762, 774, 778)]
        host = start_backend(args, server, port, log, len(args.protocols) + 2 + len(guard) * len(INVALID),
                             compatibility=tables)
        wait_log(log, '[host] holding for ', host, args.startup_timeout)

        def attempt(p, setup=False, invalid=None, reason=None):
            desc = profile(args, p)
            name = op if setup else ('Sign' + str(p) + nonce if invalid is None
                                     else 'Bad' + str(len(report['refused'])) + nonce)
            check_status(port, p, motd)
            trace = out / (name + '.bin.gz')
            game = Editing(desc, setup=setup, invalid=invalid)
            row = probe(port, desc, name, args.timeout, trace, game=game)
            row.update(setup=setup, digest=sha256_file(trace))
            report['sessions' if invalid is None else 'refused'].append(row)
            if invalid is None:
                require(row['wire_pass'] and game.side == game.needed,
                        f'{p} {name} sign failed: {row.get("error")}')
            else:
                require(not row['wire_pass'] and game.pending and not row.get('signs'), 'invalid sign accepted')
            logged = wait_log(log, f'unregister player "{name}"', host, 12)
            conn = connection_id(logged, row)
            logged = wait_log(log, f'[net] close conn={conn}\n', host, 12)
            local = logged[logged.index(f'[net] play conn={conn} player registry:'):]
            updates = re.findall(rf'play conn={conn} Update Sign\(0x3B\) pos=\(8,5,(6|10)\) front=(\d)', local)
            if invalid is not None:
                require(f'conn={conn} protocol error: update_sign: text1{reason}, closing' in local and not updates,
                        f'wrong malformed sign handling {row.get("error")}')
            elif not setup:
                require(updates == [('6', '1'), ('10', '0')][:game.needed], 'wrong server edit count / side')
                print('PASS sign', desc.release, game.needed, 'faces', flush=True)

        attempt(774, setup=True)
        for p in args.protocols:
            attempt(p)
        for p in guard:
            for raw, why in INVALID:
                attempt(p, invalid=raw, reason=why)
        stop_host(host, port, motd, op, native)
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
    print('PASS replay', len(report['sessions']), 'sessions,', len(report['refused']), 'invalid cases', flush=True)
    if args.stock_out:
        from verify_native773 import official
        target = args.stock_out.resolve()
        for source in (args.out, args.tables, args.references):
            require(not target.is_relative_to(source.resolve(strict=True)), 'output inside input')
        target.mkdir(parents=True)
        java = [check_java(runtime)[0] for runtime in (args.java, args.java25)]
        records = {}
        for row in report['sessions']:
            if row['setup']:
                continue
            trace = args.out.resolve() / row['trace']
            release = row['release']
            records[release] = official(java[row['protocol'] >= 775], args.references, release, [trace],
                                        target, expected=(1, 0, 0))
            print('PASS stock', release, records[release]['frames'], flush=True)
        write_json(target / 'report.json', records)


if __name__ == '__main__':
    main()
