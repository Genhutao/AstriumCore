#!/usr/bin/env python3
"""Real standing/wall sign placement, competing editors and reconnect safety.

Use the same private flat world and table parent as sign_compat_probe.py.
"""
from contextlib import ExitStack
import json
from pathlib import Path
import secrets
import struct
import time

from play393 import MAX_NBT_TAGS
from release_chunks import require
from release_chest_storage import REGION
from release_gameplay import packed_position, place_stone, read_stack, saved_hotbar
from run_native773 import TABLES, TARGET, parser, profile_for
from run_native_mixed import Player, Room, creative
from run_play393_dual import sha256_file, stop_process, tree_snapshot, write_json
from run_release_play import free_ports, stage, start_backend, stop_host, wait_log
from sign_compat_probe import disk_signs, read_sign
from viaproxy import Payload, check_java, encode_string, encode_varint

POST = (8, 5, 10)
WALL = (10, 6, 8)
SUPPORT = (11, 6, 8)
BLANK = ['', '', '', '']
A = ['星辰', 'Front', '🌍', '']
B = ['背面', 'Back', '', '🛰️']
C = ['Wall', '接手', '🔭', '']
BAD = ['forged edit', '', '', '']
OAK_SIGN = 988  # 1.21.11 item


class Editor(Player):
    sequence = consumed = opens = 0

    def receive(self):
        kind, raw = super().receive()
        data, p, cb = Payload(raw.data[raw.offset:]), self.protocol, self.cb
        if kind in (cb['BLOCK_ENTITY_DATA'], cb['OPEN_SIGN_EDITOR'], cb['BLOCK_UPDATE']):
            loc = bytes(data.read(8))
            point = next((pos for pos in (POST, WALL, SUPPORT) if loc == packed_position(p, pos)), None)
            if point:
                if kind == cb['BLOCK_ENTITY_DATA']:
                    self.row.setdefault('texts', []).append([list(point), read_sign(data, p)])
                elif kind == cb['OPEN_SIGN_EDITOR']:
                    face = data.varint() if p >= 763 else 1
                    data.finish()
                    self.row.setdefault('editors', []).append([list(point), face])
                else:
                    self.row.setdefault('cells', []).append([list(point), data.varint()])
                    data.finish()
        elif kind == cb['GAME_EVENT']:
            event, value = data.unpack('>Bf')
            if event == 3:
                self.row.setdefault('modes', []).append(value)
        elif p == 774 and kind in (cb['CONTAINER_SET_SLOT'], cb['SET_PLAYER_INVENTORY']):
            if kind == cb['CONTAINER_SET_SLOT']:
                window, _ = data.varint(), data.varint()
                held = data.unpack('>h')[0] == 36 and window == 0
            else:
                held = data.varint() == 0
            if held:
                item = read_stack(data, p, [MAX_NBT_TAGS])
                data.finish()
                if item and item[0] == OAK_SIGN:
                    self.row.setdefault('remaining', []).append(item[1])
        return kind, raw

    def expect(self, pos, front, back):
        self.wait(lambda: len(self.row.get('texts', [])) > self.consumed, f'sign projection {pos}')
        actual = self.row['texts'][self.consumed]
        expected = [list(pos), [front] if self.protocol < 763 else [front, back]]
        require(actual == expected, f'{self.role}: {actual} != {expected}')
        self.consumed += 1

    def opened(self, pos, front):
        self.wait(lambda: len(self.row.get('editors', [])) > self.opens, f'editor {pos}')
        actual = self.row['editors'][self.opens]
        require(actual == [list(pos), int(front)], f'{self.role}: wrong editor {actual}')
        self.opens += 1

    def edit(self, pos, front, lines):
        side = bytes((int(front),))
        body = packed_position(self.protocol, pos)
        if 763 <= self.protocol < 777:
            body += side
        body += b''.join(encode_string(line) for line in lines)
        self.send('SIGN_UPDATE', body + (side if self.protocol >= 777 else b''))

    def use(self, pos, face=1):
        self.sequence += 1
        x, y, z = pos
        if face == 1:
            body = place_stone(self.protocol, (x, y + 1, z))[:-1]
        else:
            require(self.protocol == 774 and face == 4, 'unsupported placement face')
            body = b'\0' + packed_position(self.protocol, pos) + b'\4' + struct.pack('>fffBB', 0., .5, .5, 0, 0)
        self.send('USE_ITEM_ON', body + encode_varint(self.sequence))

    def barrier(self):
        n = len(self.row['messages'])
        self.command('list')
        self.wait(lambda: any('players online' in msg and self.name in msg
                              for msg in self.row['messages'][n:]), 'post-action /list')

    def check_idle(self):
        self.barrier()
        require(len(self.row.get('editors', [])) == self.opens and len(self.row.get('texts', [])) == self.consumed,
                f'unexpected sign broadcast or editor for {self.role}')


def exercise(room):
    admin = Editor(room, 'Witness', 'Op' + room.nonce, TARGET[778]).ready()
    old = Editor(room, 'Old', 'Legacy' + room.nonce, TARGET[room.old]).ready()
    actor = Editor(room, 'Actor', 'Writer' + room.nonce, '1.21.11').ready()
    people = (admin, old, actor)
    for player in people:
        player.wait(lambda: all(other.name in player.row['listed'] for other in people), 'three players')
    actor.send('SET_CREATIVE_MODE_SLOT', creative(OAK_SIGN, 3))
    actor.barrier()
    admin.command('gamemode survival ' + actor.name)
    actor.wait(lambda: 0. in actor.row.get('modes', []), 'switch writer to survival')
    actor.use((8, 4, 10))
    actor.opened(POST, True)
    actor.wait(lambda: 2 in actor.row.get('remaining', []), 'one sign consumed')
    print('PASS survival placement opened front editor', flush=True)
    # No grant. A second user also cannot open the first user's current sign.
    old.edit(POST, True, BAD)
    old.expect(POST, BLANK, BLANK)
    old.use(POST)
    old.expect(POST, BLANK, BLANK)
    old.check_idle()
    actor.edit(POST, True, A)
    for peer in people:
        peer.expect(POST, A, BLANK)
    actor.edit(POST, True, BAD)  # duplicate, ticket consumed by the preceding edit
    actor.expect(POST, A, BLANK)
    actor.use(POST)
    actor.opened(POST, True)
    actor.edit(POST, False, BAD)  # unsolicited change to the opposite face
    actor.expect(POST, A, BLANK)
    for peer in people:
        peer.check_idle()
    print('PASS exclusive editor, duplicate and wrong side corrections', flush=True)
    # The newest protocol writes the back of the same physical sign.
    admin.send('MOVE_PLAYER_POS_ROT', struct.pack('>dddffB', 8.5, 5., 12.5, 180., 0., 1))
    admin.barrier()
    admin.use(POST)
    admin.opened(POST, False)
    admin.edit(POST, False, B)
    for peer in people:
        peer.expect(POST, A, B)
    print('PASS two-sided text and old front-only observer', flush=True)

    def set_block(pos, block, *, air=False):
        start = len(admin.row.get('cells', []))
        admin.command('setblock ' + ' '.join(map(str, pos)) + ' ' + block)
        admin.wait(lambda: any(loc == list(pos) and (value == 0) == air
                               for loc, value in admin.row.get('cells', [])[start:]), 'setblock ' + block)

    set_block(SUPPORT, 'stone')
    actor.use(SUPPORT, 4)
    actor.opened(WALL, True)
    actor.wait(lambda: 1 in actor.row.get('remaining', []), 'one wall sign consumed')
    set_block(WALL, 'air', air=True)
    set_block(WALL, 'oak_wall_sign[facing=west]')
    actor.edit(WALL, True, BAD)  # original grant, same block state, different sign entity
    actor.expect(WALL, BLANK, BLANK)
    actor.use(WALL)
    actor.opened(WALL, True)
    actor.check_idle()
    actor.close()  # leave while the editor is open
    old.wait(lambda: actor.name in old.row['unlisted'], 'writer left')
    old.use(WALL)
    old.opened(WALL, True)
    old.edit(WALL, True, C)
    for peer in (admin, old):
        peer.expect(WALL, C, BLANK)
        peer.check_idle()
    old.close()
    admin.close()
    print('PASS survival wall placement, stale edit and disconnect cleanup', flush=True)
    return {player.role: player.row for player in people}


def main():
    ap = parser()
    ap.description = __doc__
    ap.add_argument('--replay', action='store_true')
    ap.add_argument('--java', type=Path)
    ap.add_argument('--java25', type=Path)
    ap.add_argument('--references', type=Path)
    ap.add_argument('--stock-out', type=Path)
    args = ap.parse_args()
    args.old_protocol, args.modern_protocol = 762, 778
    args.old_tables, args.modern_tables = (args.tables / f'native{p}-tables' for p in (762, 778))
    out = args.out.resolve()
    if not args.replay:
        for source in (args.world, args.classes, args.demo, args.tables, args.host.parent):
            require(not out.is_relative_to(source.resolve(strict=True)), 'output inside inputs')
        out.mkdir(parents=True)
        nonce, port = secrets.token_hex(3), free_ports()[0]
        admin, motd = 'Op' + nonce, 'SignRoom' + nonce
        before = tree_snapshot(args.world)
        server = stage(args, out, admin, port, motd, max_players=3)
        require(tree_snapshot(server / 'world')['sha256_manifest'] == before['sha256_manifest'], 'copy mismatch')
        report = {'source': before, 'pass': False, 'nonce': nonce, 'port': port, 'motd': motd,
                  'timestamp': time.time_ns() // 1000000, 'tables': {str(p): TABLES[p][1] for p in (762, 778)},
                  'bridge': sha256_file(args.host.with_name('mcchajian_bridge.dll'))}
        host, log = None, out / 'host.log'
        try:
            host = start_backend(args, server, port, log, 5,
                                 compatibility={762: args.old_tables, 778: args.modern_tables})
            wait_log(log, '[host] holding for ', host, args.startup_timeout)
            with ExitStack() as stack:
                report['sessions'] = exercise(Room(args, stack, out, report, host=host))
            stop_host(host, port, motd, admin, profile_for(args.old_tables, '1.21.11'))
            report['shutdown'] = stop_process(host, 'Astrium')
            host = None
            report['pass'] = True
        finally:
            if host is not None:
                report['cleanup'] = stop_process(host, 'Astrium')
            report['source_unchanged'] = tree_snapshot(args.world) == before
            report['pass'] &= report['source_unchanged']
            write_json(out / 'report.json', report)
    else:
        report = json.loads((out / 'report.json').read_text('utf8'))
    require(report['pass'], 'incomplete live evidence')
    with ExitStack() as stack:
        require(exercise(Room(args, stack, out, report)) == report['sessions'], 'changed replay')
    require(saved_hotbar(out / 'Actor.dat', expected_item=b'minecraft:oak_sign') == 1, 'wrong survival debit')
    saved = disk_signs(out / 'server/world/region' / REGION)
    require(saved == {POST: [A, B], WALL: [C, BLANK]}, f'wrong saved signs {saved}')
    if args.stock_out:
        from verify_native773 import official
        target = args.stock_out.resolve()
        for folder in (args.out, args.tables, args.references):
            require(not target.is_relative_to(folder.resolve(strict=True)), 'output inside input')
        target.mkdir(parents=True)
        java = [check_java(runtime)[0] for runtime in (args.java, args.java25)]
        stock = {}
        for name, row in report['sessions'].items():
            stock[name] = official(java[row['protocol'] >= 775], args.references, row['release'],
                                   [out / row['trace']], target, expected=(1, 0, int(name == 'Witness')))
        write_json(target / 'report.json', stock)
    print('PASS multiplayer signs, individual replays, survival inventory and region', flush=True)


if __name__ == '__main__':
    main()
