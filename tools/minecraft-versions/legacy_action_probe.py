#!/usr/bin/env python3
"""Check 1.17 and 1.18 positional break replies in a disposable, real Paper plugin session."""
from contextlib import ExitStack
import gzip
from pathlib import Path
import socket
import struct
import sys
import time

from release_chunks import boolean, read_chunk, require
from release_gameplay import packed_position, place_stone
from release_wire import RecordedWire, login, read_join, read_position, settings, system_text, teleport_ack
from run_native773 import RELEASE_PROTOCOL, TABLES, TARGET, profile_for
from run_play393_dual import sha256_file, write_json
from verify_native773 import official
from viaproxy import LOOPBACK, check_java, encode_string

BENCH = Path(__file__).resolve().parents[1] / 'server-bench'
sys.path.insert(0, str(BENCH))
from paper_probe_host import arguments, command, compile_plugin, server, stage
from placement_receipt_checks import ADMIN, RUNNER, SITE, report, tp
import functional_probe as fp

# The 1.17.x / 1.18.x reports give the block state IDs, not item IDs.
TABLE = 3413
CHEST = 2091
BOX = (25, 90, -41)
FAR = (31, 90, -43)
FLOOR = (31, 89, -43)
WORKSITE = (23.5, 90., -40.5)


class Builder:
    def __init__(self, stack, admin, profile, path):
        self.p = profile.protocol
        self.cb, self.sb = profile.cb, profile.sb
        self.pos = self.entity = None
        self.states, self.results, self.lines = [], [], []
        self.terrain = set()
        stream = stack.enter_context(gzip.open(path, 'xb'))
        sock = stack.enter_context(socket.create_connection((LOOPBACK, admin.port), timeout=8))
        self.wire = RecordedWire(sock, time.monotonic() + 25, stream)
        self.uid = login(self.wire, admin.port, profile, RUNNER)
        self.send('CLIENT_INFORMATION', settings(self.p))
        self.wait(lambda: self.entity and self.pos and len(self.terrain) >= 9, 'initial chunks')

    def send(self, name, body):
        self.wire.send(self.sb[name], body)

    def next(self):
        kind, data = self.wire.receive()
        if kind == self.cb['DISCONNECT']:
            raise ValueError(data.string())
        if kind == self.cb['LOGIN']:
            self.entity = read_join(data, self.p)['entity_id']
        elif kind == self.cb['LEVEL_CHUNK' if self.p <= 756 else 'LEVEL_CHUNK_WITH_LIGHT']:
            chunk = read_chunk(data, self.p)
            if chunk['full']:
                self.terrain.add((chunk['x'], chunk['z']))
        elif kind == self.cb['PLAYER_POSITION']:
            self.pos, token = read_position(data, self.p, self.pos)
            self.send('ACCEPT_TELEPORTATION', teleport_ack(self.p, token, self.pos))
        elif kind in (self.cb['KEEP_ALIVE'], self.cb['PING']):
            keep = kind == self.cb['KEEP_ALIVE']
            self.send('KEEP_ALIVE' if keep else 'PONG', bytes(data.read(8 if keep else 4)))
            data.finish()
        elif kind == self.cb['CHAT']:
            self.lines.append(system_text(data, self.p))
        elif kind in (self.cb['BLOCK_UPDATE'], self.cb['BLOCK_BREAK_ACK']):
            pos = bytes(data.read(8))
            state = data.varint()
            if kind == self.cb['BLOCK_BREAK_ACK']:
                self.results.append((pos, state, data.varint(), boolean(data)))
            else:
                self.states.append((pos, state))
            data.finish()

    def wait(self, predicate, reason):
        self.wire.deadline = time.monotonic() + 12
        try:
            for _ in range(8192):
                if predicate():
                    return
                self.next()
        except Exception as error:
            raise RuntimeError((reason, self.pos, self.states[-4:], self.results[-4:], self.lines[-2:])) from error
        raise AssertionError(reason)

    def fence(self):
        # A command reply fences this connection without relying on timing.
        offset = len(self.lines)
        self.send('CHAT', encode_string('/list'))
        self.wait(lambda: any(RUNNER in text and ADMIN in text for text in self.lines[offset:]), 'command fence')

    def select(self, index):
        self.send('SET_CARRIED_ITEM', struct.pack('>h', index))
        self.fence()

    def position(self, admin):
        command(admin, '/tp ' + RUNNER + ' ' + ' '.join(map(str, WORKSITE)), 'Teleported')
        self.wait(lambda: self.pos[:3] == list(WORKSITE) and (1, -3) in self.terrain, 'worksite')
        self.send('MOVE_PLAYER_POS_ROT', struct.pack('>dddffB', *self.pos, 1))
        self.fence()

    def update(self, offset, point, state):
        key = packed_position(self.p, point)
        self.wait(lambda: (key, state) in self.states[offset:], f'block {point} -> {state}')

    def place(self, point, state):
        before = len(self.states)
        self.send('USE_ITEM_ON', place_stone(self.p, point))
        self.update(before, point, state)
        return before

    def dig(self, action, point, state, accepted):
        offset = len(self.results)
        key = packed_position(self.p, point)
        start = time.monotonic()
        self.send('PLAYER_ACTION', bytes([action]) + key + b'\x01')
        self.wait(lambda: len(self.results) > offset, f'break {action} at {point}')
        expected = (key, state, action, accepted)
        require(self.results[offset] == expected, f'wrong break result {self.results[offset]} != {expected}')
        return int((time.monotonic() - start) * 1000)


def settle(admin, count):
    limit = time.monotonic() + 10
    while time.monotonic() < limit:
        row = report(admin)
        if row['break'] == count and row['now'] - row['last'] >= 5:
            return row
        time.sleep(.05)
    raise AssertionError(('unsettled plugin action', row))


def trials(admin, bot):
    command(admin, '/gamerule doTileDrops false', 'is now set to: false')
    command(admin, '/gamemode creative ' + ADMIN, 'Creative')
    tp(admin, admin, (26.5, 90., -42.5), ADMIN)
    command(admin, '/fill 20 89 -46 31 89 -39 stone', 'Successfully filled')
    command(admin, '/gamemode survival ' + RUNNER, 'Survival')
    bot.position(admin)
    rows = {}
    expected = 0
    for mode in ('slowcancel', 'suppressedrestore', 'suppressrepeat'):
        bot.select(8)
        amount = 2 if mode == 'suppressrepeat' else 1
        armed = report(admin, f'arm {mode} {amount}')
        require(armed['total'] == amount and armed['block'] == 'AIR', 'unclear worksite')
        if mode == 'slowcancel':
            # Too far to modify, but already loaded and visible. 1.17 / 1.18
            # requires refreshing the support block and the predicted cell.
            before = bot.place(FAR, 0)
            bot.update(before, FLOOR, 1)
            bot.dig(0, FLOOR, 1, False)
            expected += 1
            rejected = report(admin)
            require(rejected['total'] == amount and rejected['place'] == 0, 'rejected placement debited')
        trace = []
        for turn in range(2):
            if not turn or mode == 'suppressrepeat':
                bot.select(8)
                bot.place(SITE, TABLE)
                amount -= 1
            bot.select(7)
            if not turn:
                bot.dig(0, SITE, TABLE, True)
                bot.dig(1, SITE, TABLE, True)
                bot.dig(2, SITE, TABLE, False)
                expected += 3
                require(report(admin)['break'] == 0, 'aborted dig delivered a break event')
            bot.dig(0, SITE, TABLE, True)
            time.sleep(.8)
            offset = len(bot.states)
            state = TABLE if not turn and mode != 'suppressrepeat' else 0
            veto = not turn and mode == 'slowcancel'
            elapsed = bot.dig(2, SITE, state, not veto)
            expected += 2
            bot.update(offset, SITE, state)
            row = settle(admin, turn + 1)
            require(row['block'] == ('CRAFTING_TABLE' if state else 'AIR') and row['count'] == amount and
                    row['veto'] == int(mode == 'slowcancel') and row['nodrop'] == int(mode != 'slowcancel') and
                    row['wear'] == turn + int(mode != 'slowcancel'), f'wrong plugin decision {row}')
            if veto:
                require(elapsed >= 700 and row['slow'] >= 700, 'STOP acknowledged before the veto')
            trace.append(dict(plugin=row, elapsed_ms=elapsed))
        rows[mode] = trace
        print('PASS', mode, 'two breaks, authoritative state and separate plugin outcome', flush=True)
    for mode in ('queued', 'queuedcancel'):
        bot.select(8)
        require(report(admin, f'arm {mode} 4')['count'] == 4, 'queue setup failed')
        start = time.monotonic()
        offset = bot.place(SITE, TABLE)
        admin.player_action(0, *SITE, 1, 101 + len(rows))
        elapsed = int((time.monotonic() - start) * 1000)
        rollback = int(mode == 'queuedcancel')
        bot.update(offset, SITE, 0)
        row = settle(admin, 1 - rollback)
        require(elapsed < row['slow'] and row['slow'] >= 700 and row['block'] == 'AIR' and
                row['place'] == row['interact'] == 1 and row['veto'] == rollback and
                row['total'] == 3 + rollback, f'overlapping cross-version action {row}')
        rows[mode] = dict(plugin=row, elapsed_ms=elapsed)
        print('PASS', mode, elapsed, 'ms overlap', row['slow'], 'ms callback', flush=True)
    # Creative START can dispatch a different, block-entity-backed action.
    # It has no STOP, but must still report the final cell exactly once.
    bot.select(7)
    command(admin, '/gamemode creative ' + RUNNER, 'Creative')
    coords = ' '.join(map(str, BOX))
    before = len(bot.states)
    command(admin, '/setblock ' + coords + ' chest', 'Changed the block')
    bot.update(before, BOX, CHEST)
    before = len(bot.states)
    elapsed = bot.dig(0, BOX, 0, True)
    expected += 1
    bot.update(before, BOX, 0)
    command(admin, '/execute if block ' + coords + ' air', 'Test passed')
    rows['creative_chest'] = dict(elapsed_ms=elapsed, state_before=CHEST, state_after=0)
    print('PASS creative block entity break on START', flush=True)
    bot.fence()
    require(len(bot.results) == expected, 'missing or duplicate position acknowledgements')
    return dict(cases=rows, replies=len(bot.results), player=bot.uid)


def main():
    parser = arguments(__doc__)
    parser.add_argument('--tables', required=True, type=Path, help='parent of the native protocol table directories')
    parser.add_argument('--protocol', type=int, choices=(755, 756, 757, 758), default=758)
    parser.add_argument('--release', choices=('1.17', '1.17.1', '1.18', '1.18.1', '1.18.2'))
    parser.add_argument('--references', type=Path, required=True)
    parser.add_argument('--java', type=Path, required=True)
    args = parser.parse_args()
    java, _ = check_java(args.java)
    p = args.protocol
    tables = args.tables / f'native{p}-tables'
    filename, digest = TABLES[p]
    require(sha256_file(tables / filename) == digest, 'unverified protocol data')
    release = args.release or TARGET[p]
    require(RELEASE_PROTOCOL[release] == p, 'release mismatch')
    desc = profile_for(tables, release)
    out = stage(args, 'legacy-actions', ADMIN)
    compile_plugin(out, BENCH / 'placement-receipt-plugin', 'PlacementReceiptProbe')
    capture = out / (RUNNER + '.bin.gz')
    with server(out, args, 'legacy', ADMIN, compatibility={p: tables}, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        with ExitStack() as stack:
            result = trials(admin, Builder(stack, admin, desc, capture))
    result.update(protocol=p, release=release)
    result['wire_sha256'] = sha256_file(capture)
    result['stock'] = official(java, args.references, desc.release, [capture], out, expected=(1, 0, 1))
    write_json(out / 'report.json', result)
    print('PASS', p, result['replies'], 'break replies,', result['stock']['frames'], 'stock frames', flush=True)


if __name__ == '__main__':
    main()
