#!/usr/bin/env python3
"""Use older versions or 26.x directly on the same writable 1.21.11 server.

All packets come from verified local reports and all sockets use loopback.
Three host lifetimes separate the writes from both cross-version reads.
"""
import argparse
from datetime import datetime, timezone
import gzip
import json
from pathlib import Path
import re
import secrets
import shutil
import socket
import struct
import time

from generate_native773 import DIGESTS, NAMED_RECIPES, PACKET_DIGESTS, PATCHES, PER_VERSION, VERSIONS
from generate_native778 import PROFILES
from release_chest_storage import REGION, read_origin, saved_chests
from release_chunks import bounded, compound, require
from release_containers import CHESTS, ChestSetup, chest_click, read_open
from release_gameplay import Game, connection_id, place_stone, read_menu, registered_session, saved_hotbar
from release_packets import Profile
from release_wire import list_command, login_start, probe, replay
from run_play393_dual import bounded_int, sha256_file, stop_process, tree_snapshot, write_json
from run_release_play import ROOT, check_status, free_ports, host_evidence, stage, start_backend, stop_host, wait_log
from viaproxy import LOOPBACK, MAX_FRAME, Payload, Wire, encode_string, encode_varint

STARS = {755: 959, 756: 959, 757: 959, 758: 959, 759: 1002, 760: 1002, 761: 1036, 762: 1060, 763: 1064, 764: 1064, 765: 1103, 766: 1110, 767: 1110, 768: 1152, 769: 1161,
         770: 1172, 771: 1190, 772: 1190, 773: 1236, 774: 1240,
         775: 1241, 776: 1270, 777: 1391, 778: 1416}  # minecraft:nether_star
STAR_NAME = b'minecraft:nether_star'
# The 256-high 1.16 profile has an exclusive listener and its own world.
# Keep it out of both the tall-world matrix and the mixed-version hosts.
TABLES = ({p: (f'protocol-{p}.bin', digest) for p, digest in DIGESTS.items() if p >= 755} |
          {p: (v.filename, v.digest) for p, v in PROFILES.items()})
TARGET = {p: versions[-1] for p, versions in PATCHES.items() if p in TABLES} | {p: v.version for p, v in PROFILES.items()}
RELEASE_PROTOCOL = {v: p for v, p in PER_VERSION.items() if p >= 755} | {'26.1': 775, '26.1.1': 775} | {v: p for p, v in TARGET.items()}
EXTRA_RELEASES = {p: names[:-1] for p, names in PATCHES.items() if p >= 755 and p != 773} | {775: ('26.1', '26.1.1')}
NEIGHBOURS = {755: (754, 756, 773), 756: (755, 757, 773), 757: (756, 758, 773), 758: (757, 759, 773), 759: (758, 760, 773), 760: (759, 761, 773), 761: (760, 762, 773), 762: (761, 763, 773), 763: (762, 764, 773),
              764: (763, 765, 773), 765: (764, 766, 773),
              766: (765, 767, 773), 767: (766, 768, 773),
              768: (767, 769, 773), 769: (768, 770, 773),
              770: (769, 771, 773), 771: (770, 772, 773),
              772: (770, 771, 773), 773: (772, 775),
              775: (773, 776, 777), 776: (773, 775, 777),
              777: (773, 776, 778), 778: (773, 777, 779)}


def roles_for(protocol, index):
    native = '1.21.11'
    if protocol != 773:
        build = chest = (TARGET[protocol], native, TARGET[protocol])[index]
    else:
        build, chest = VERSIONS[index], VERSIONS[(index + 1) % len(VERSIONS)]
    # Every patch release with a different core pack must receive full NBT.
    extra = [('Move' + chr(ord('A') + i), version)
             for i, version in enumerate(EXTRA_RELEASES.get(protocol, ())) if index == 0]
    return ([('Fixture', native)] if index == 0 else []) + extra + [
        ('Build', build), ('Storage', chest), ('Move' + str(index), build)]


def pack_for(profile, role, index):
    if profile.protocol < 766:
        return None
    if profile.protocol in TABLES and profile.protocol != 773:
        return profile.release if index == 2 else None
    return profile.release if profile.release == '1.21.10' and role != 'Build' else None


def profile_for(directory, release):
    protocol = RELEASE_PROTOCOL.get(release, PER_VERSION.get(release))
    require(protocol is not None, 'unsupported test version')
    path = directory / f'packets-{protocol}.json'
    digest = PROFILES[protocol].packets if protocol in PROFILES else PACKET_DIGESTS[protocol]
    require(sha256_file(path) == digest, f'unverified packet table for {release}')
    report = json.loads(path.read_text('utf-8'))

    def table(state, direction):
        if state == 'configuration' and protocol < 764:
            require('configuration' not in report, 'unexpected configuration state')
            return {}
        return {key.removeprefix('minecraft:').upper(): value['protocol_id']
                for key, value in report[state][direction].items()}

    return Profile(release, protocol, {'source': 'official server report', 'sha256': digest},
                   *(table(state, direction) for state in ('play', 'configuration')
                     for direction in ('clientbound', 'serverbound')))


def rejected(port, protocol):
    """Check an immediate LOGIN disconnect, before compression or an allocated PLAY slot."""
    with socket.create_connection((LOOPBACK, port), timeout=6) as sock:
        wire = Wire(sock, time.monotonic() + 6)
        wire.send(0, encode_varint(protocol) + encode_string(LOOPBACK) + struct.pack('>HB', port, 2))
        wire.send(0, login_start(protocol, 'GateCheck'))
        kind, data = wire.receive()
        require(kind == 0, f'protocol {protocol} unexpectedly entered login')
        reason = data.string()
        data.finish()
        require('774' in reason, f'unexpected rejection for protocol {protocol}: {reason}')
        return reason


def config_sections(binary, protocol=773):
    require(sha256_file(binary) == TABLES[protocol][1], 'unverified compatibility data')
    data = Payload(binary.read_bytes())
    require(data.read(8) == f'ASTR{protocol}\x01'.encode('ascii'), 'wrong adapter format')
    for _ in range(8 if protocol == 773 else 19):
        old, _new = data.unpack('>HH')
        data.read(old * 2)
    if protocol in PROFILES:
        data.read(PROFILES[protocol].states)  # Air/fluid flags, one per client block state.
    if protocol <= 765:
        items = {755: 1100, 756: 1100, 757: 1101, 758: 1101, 759: 1152, 760: 1152, 761: 1186, 762: 1228, 763: 1255, 764: 1255, 765: 1312}[protocol]
        data.read(items)  # default Damage slots by client item ID
        sizes = (items, 32 if protocol <= 758 else 33, 38 if protocol <= 758 else 39, 13 if protocol < 764 else 14)
        for size in (sizes + (34,) if protocol <= 756 else sizes):
            require(data.unpack('>H')[0] == size, f'wrong {protocol} resource table')
            values = [data.string() for _ in range(size)]
            require(len(set(values)) == size and all(k.startswith('minecraft:') for k in values),
                    f'bad {protocol} resource keys')
    overworld = b''
    if protocol <= 758:
        arguments = [data.string() for _ in range(data.unpack('>H')[0])]
        require(len(arguments) == (44 if protocol <= 757 else 46) and arguments == sorted(set(arguments)), 'invalid command argument list')
        require(set(data.read(113)) == {0, 1}, 'invalid entity kinds')
        holders = [bytes(data.read(data.unpack('>H')[0])) for _ in range(3)]
        require(all(h.startswith(b'\x0a\x00\x00') and h.endswith(b'\0') for h in holders)
                and len(set(holders)) == 3, 'invalid legacy dimension holders')
        overworld = holders[0]
    full = bytes(data.read(data.unpack('>I')[0])) + overworld
    known = bytes(data.read(data.unpack('>I')[0])) if protocol >= 766 else None
    tags = bytes(data.read(data.unpack('>I')[0])) if protocol <= 773 else b''
    if protocol in NAMED_RECIPES:
        original, mapped = NAMED_RECIPES[protocol]
        recipes = Payload(data.read(data.unpack('>I')[0]))
        require(recipes.varint() == original, 'missing old recipe catalog')
        names = {data.unpack('>H')[0]: data.string() for _ in range(data.unpack('>H')[0])}
        require(len(names) == len(set(names.values())) == mapped and names[838] == 'minecraft:oak_planks',
                f'incorrect {protocol} recipe bindings')
    data.finish()
    return {False: full + tags, True: known + tags} if known else {False: full + tags}


def captured_config(path, protocol=773):
    """Collect registry and tag bytes, including named Join NBT on pre-CONFIG clients."""
    config = False
    features = False
    frames = bytearray()
    with gzip.open(path, 'rb') as trace:
        for _ in range(1024):
            header = trace.read(9)
            require(len(header) == 9, 'missing or truncated configuration trace')
            direction, packet, size = struct.unpack('>cII', header)
            require(size <= MAX_FRAME, 'oversized trace packet')
            body = trace.read(size)
            require(len(body) == size, 'short trace packet')
            if protocol < 764:
                if direction != b'C':
                    continue
                if not config:
                    require(packet in (2, 3), 'unexpected login response before Join Game')
                    config = packet == 2
                elif not frames:
                    require(packet == {755: 0x26, 756: 0x26, 757: 0x26, 758: 0x26, 759: 0x23, 760: 0x25, 761: 0x24}.get(protocol, 0x28),
                            'Login Success not followed by Join Game')
                    join = Payload(body)
                    join.read(7)
                    for _ in range(bounded(join, 1024, 'dimensions')):
                        join.string()
                    start = join.offset
                    compound(join, named=True)
                    if protocol <= 758:
                        compound(join, named=True)
                    frames += body[start:join.offset]
                elif protocol >= 761 and packet == (0x67 if protocol == 761 else 0x6b):
                    require(not features and body == b'\x01' + encode_string('minecraft:vanilla'),
                            'unexpected enabled features')
                    features = True
                elif packet == {755: 0x66, 756: 0x66, 757: 0x67, 758: 0x67, 759: 0x68, 760: 0x6b, 761: 0x6a}.get(protocol, 0x6e):
                    require(features == (protocol >= 761), 'wrong feature state before tags')
                    return bytes(frames) + encode_varint(1 + size) + bytes((packet,)) + body
                elif protocol <= 760:
                    raise ValueError('expected Update Tags immediately after early Join Game')
                continue
            if direction == b'S' and config and packet == (2 if protocol < 766 else 3):
                return bytes(frames)
            if direction == b'S' and not config and packet == 3:
                config = True
            selected = (5, 8 if protocol == 764 else 9) if protocol < 766 else (7, 14 if protocol >= 777 else 13)
            if direction == b'C' and config and packet in selected:
                frames += encode_varint(1 + size) + bytes((packet,)) + body
    raise ValueError('missing configuration acknowledgement')


def core_offer(protocol):
    return [['minecraft', 'core', TARGET[protocol]]] if protocol >= 766 else None


def plain_stack(item, count, protocol):
    if protocol < 766:
        return b'\1' + encode_varint(item) + bytes((count, 0))
    return encode_varint(count) + encode_varint(item) + b'\0\0'


def predicted_stack(stack, protocol):
    if not stack:
        return b'\0'
    item, count = stack
    if protocol < 770:
        return plain_stack(item, count, protocol)
    return b'\1' + encode_varint(item) + encode_varint(count) + b'\0\0'


class MappedChest:
    """Send a renamed numeric item ID through a real menu and verify the unchanged item key."""
    def __init__(self, profile, action):
        self.profile = profile
        self.action = action
        self.target = CHESTS[0]
        self.stack = (STARS[profile.protocol], 1)
        self.menu = self.state = None
        self.sent = self.before = self.clicked = self.updated = self.awaiting_list = False

    def observe(self, kind, data, row):
        cb = self.profile.cb
        protocol = self.profile.protocol
        if kind == cb['OPEN_SCREEN']:
            require(self.sent and self.menu is None, 'unexpected menu open')
            self.menu = row['menu'] = read_open(data, protocol)
        if kind != cb['CONTAINER_SET_CONTENT'] or self.awaiting_list:
            return
        if not self.sent:
            _, slots = read_menu(data, protocol, 0, 46)
            before = slots[36]
            expected = {'deposit': (1, 64), 'withdraw': None, 'check': self.stack}[self.action]
            require(before == expected, f'wrong initial stack {before} != {expected}')
            row['hotbar_before'] = before and list(before)
        elif self.menu is not None:
            state, slots = read_menu(data, protocol, self.menu, 63)
            if self.state is not None:
                require(self.clicked and state != self.state, 'stale or duplicate chest revision')
            in_chest = (self.action == 'deposit' and self.clicked) or (self.action == 'withdraw' and not self.clicked)
            top, hand = (self.stack, None) if in_chest else (None, self.stack)
            require(slots[:27] == [top] + [None] * 26 and slots[54] == hand,
                    f'wrong chest or player contents: {slots[:27]} {slots[54]}')
            row['after' if self.clicked else 'before'] = {
                'state': state, 'chest': top and list(top), 'hand': hand and list(hand)}
            self.state = state
            self.before = True
            self.updated = self.clicked

    def step(self, wire, chunk, row, timestamp):
        if self.awaiting_list:
            return
        sb = self.profile.sb
        if not self.sent:
            if 'hotbar_before' not in row:
                return
            require(row['join']['game_mode'] == 1 and chunk['sample_state'] > 0, 'missing creative test chest')
            row.update(action=self.action, target=list(self.target), item_id=self.stack[0])
            if self.action == 'deposit':
                wire.send(sb['SET_CREATIVE_MODE_SLOT'], struct.pack('>h', 36) +
                          plain_stack(self.stack[0], 1, self.profile.protocol))
            x, y, z = self.target
            wire.send(sb['USE_ITEM_ON'], place_stone(self.profile.protocol, (x, y + 1, z)))
            self.sent = True
        elif self.before and not self.clicked and self.action != 'check':
            base = chest_click(self.profile.protocol, self.menu, self.state, 0)
            require(base.endswith(b'\x02\0\0'), 'unexpected swap format')
            # Include predictions with the *client* item registry and an empty cursor.
            top, hand = (self.stack, None) if self.action == 'deposit' else (None, self.stack)
            predicted = (b'\2\0\0' + predicted_stack(top, self.profile.protocol) + b'\0\x36' +
                         predicted_stack(hand, self.profile.protocol) + b'\0')
            wire.send(sb['CONTAINER_CLICK'], base[:-2] + predicted)
            self.clicked = True
        elif self.updated or (self.before and self.action == 'check'):
            wire.send(sb['CONTAINER_CLOSE'], encode_varint(self.menu))
            wire.send(*list_command(self.profile, timestamp))
            self.awaiting_list = True

    def backend(self, log, row, player):
        conn, _ = registered_session(log, row)
        local = log[log.index(f'[net] play conn={conn} player registry:'):]
        local = local[:local.index(f'[net] conn={conn} play stats:')]
        clicks = re.findall(r'container click committed: window=(\d+) slot=0 mode=2 changes=2 cursor_after=0', local)
        require(clicks == ([] if self.action == 'check' else [str(self.menu)]) and
                'container click rejected:' not in local and 'container click NOT committed:' not in local,
                'wrong authoritative container transaction')
        if self.action == 'deposit':
            require('slot=36 (menu) count=1 itemId=1240 -> applied' in local, 'missing backend item conversion')
        saved = saved_hotbar(player, expected_item=STAR_NAME, allow_empty=True)
        require(saved == int(self.action != 'deposit'), 'wrong saved nether star count')
        return {'connection': int(conn), 'swaps': len(clicks), 'saved_nether_stars': saved}


def run(args):
    before = tree_snapshot(args.world)
    out = args.out.resolve()
    for source in (args.world, args.classes, args.demo, args.tables, args.host.parent):
        require(not out.is_relative_to(source.resolve(strict=True)), 'output inside inputs')
    protocol = args.protocol
    filename, digest = TABLES[protocol]
    sections = config_sections(args.tables / filename, protocol)
    native = profile_for(args.tables, '1.21.11')
    out.mkdir(parents=True)
    nonce = secrets.token_hex(3)
    admin, motd, port = 'Ctl' + nonce, f'Native{protocol}-' + nonce, free_ports()[0]
    server = stage(args, out, admin, port, motd)
    world = server / 'world'
    report = {'schema': f'astrium.direct-{protocol}.v1', 'started': datetime.now(timezone.utc).isoformat(),
              'scope': 'direct writable 774 server, loopback only', 'source': before, 'host': sha256_file(args.host),
              'bridge': sha256_file(args.host.with_name('mcchajian_bridge.dll')), 'tables': digest,
              'classes': tree_snapshot(server / 'rt'), 'demo': tree_snapshot(server / 'demo'),
              'rounds': [], 'pass': False}
    require(tree_snapshot(world)['sha256_manifest'] == before['sha256_manifest'], 'world copy mismatch')
    host = None
    try:
        for index, (mode, build) in enumerate(zip(('deposit', 'withdraw', 'check'),
                                                 ('place', 'break', 'check'))):
            folder = out / mode
            folder.mkdir()
            log_path = folder / 'host.log'
            part = {'action': mode, 'sessions': []}
            report['rounds'].append(part)
            host = start_backend(args, server, port, log_path, 5, compatibility={protocol: args.tables})
            wait_log(log_path, '[host] holding for ', host, args.startup_timeout)
            if index == 0:
                part['rejected'] = {str(p): rejected(port, p) for p in NEIGHBOURS[protocol]}

            def session(profile, role, make_game=None):
                player = role + nonce
                path = folder / (role + '.bin.gz')
                print(f'{mode} {role} {profile.release}', flush=True)
                status = check_status(port, profile.protocol, motd)
                pack = pack_for(profile, role, index)
                game = make_game() if make_game else None
                row = probe(port, profile, player, args.timeout, path, game=game, known_core=pack)
                row.update(status=status, core=pack, trace_sha256=sha256_file(path))
                part['sessions'].append(row)
                require(row['wire_pass'], f'{mode}/{role}: {row.get("phase")} {row.get("error")}')
                if profile.protocol == protocol:
                    require(captured_config(path, protocol) == sections[bool(pack)], 'different registry/tag payloads')
                    if protocol < 764:
                        require('config' not in row, 'unexpected CONFIG phase')
                    else:
                        require(row['config']['known_pack_offer'] == core_offer(protocol), 'wrong core offer')
                log = wait_log(log_path, f'unregister player "{player}"', host, 12)
                # `unregister` precedes the final play stats. A partial read
                # can otherwise report a missing command or missing movement.
                conn = connection_id(log, row)
                log = wait_log(log_path, f'[net] close conn={conn}\n', host, 12)
                player_file = world / 'playerdata' / (row['uuid'] + '.dat')
                evidence = replay(path, profile, row, game=make_game() if make_game else None, known_core=pack)
                require(all(row.get(k) == val for k, val in evidence.items()), 'wire replay differs from live run')
                row['backend'] = (game.backend(log, row, player_file) if game else host_evidence(log, row, world))
                row['player_sha256'] = sha256_file(player_file)
                shutil.copy2(player_file, folder / (role + '.dat'))
                row['pass'] = True

            for role, release in roles_for(protocol, index):
                profile = profile_for(args.tables, release)
                factory = {'Fixture': lambda: ChestSetup(profile, 1), 'Build': lambda: Game(profile, 0, build),
                           'Storage': lambda: MappedChest(profile, mode)}.get(role)
                session(profile, role, factory)
            stop_host(host, port, motd, admin, native)
            part['shutdown'] = stop_process(host, 'Astrium')
            host = None
            region = folder / REGION
            shutil.copy2(world / 'region' / REGION, region)
            part['chests'] = saved_chests(read_origin(region), 1, mode, expected_item=STAR_NAME)
            part['region_sha256'] = sha256_file(region)
            write_json(folder / 'result.json', part)
        for role in ('Build', 'Storage'):
            ids = [r['uuid'] for part in report['rounds'] for r in part['sessions'] if r['username'] == role + nonce]
            require(len(ids) == 3 and len(set(ids)) == 1, 'account identity did not survive restart')
        report['pass'] = True
    except Exception as error:
        report.update(error=f'{type(error).__name__}: {error}')
    finally:
        if host is not None:
            report['cleanup'] = stop_process(host, 'Astrium')
        report['source_unchanged'] = tree_snapshot(args.world) == before
        report['pass'] &= report['source_unchanged']
        report['finished'] = datetime.now(timezone.utc).isoformat()
        write_json(out / 'report.json', report)
    print(json.dumps({key: report.get(key) for key in ('pass', 'source_unchanged', 'error')}), flush=True)
    return 0 if report['pass'] else 1


def parser():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--protocol', type=int, choices=tuple(TABLES), default=773)
    p.add_argument('--tables', type=Path, required=True, help='output from the matching generate_native script')
    p.add_argument('--world', type=Path, required=True, help='unmodified flat 774 test world to copy')
    p.add_argument('--out', type=Path, required=True, help='new disposable run folder')
    p.add_argument('--host', type=Path, required=True)
    p.add_argument('--classes', type=Path, required=True)
    p.add_argument('--demo', type=Path, required=True)
    p.add_argument('--deps-cp', type=Path, default=ROOT / 'tools/codegen/deps-cp.txt')
    p.add_argument('--timeout', type=bounded_int(15, 180), default=40)
    p.add_argument('--startup-timeout', type=bounded_int(30, 300), default=120)
    return p


if __name__ == '__main__':
    raise SystemExit(run(parser().parse_args()))
