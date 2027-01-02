#!/usr/bin/env python3
"""Run the empty-handed first Nether expedition with a translated PLAY protocol.

Only the TrailWalker client changes version. It never sends commands. A separate
774 connection joins only after TrailWalker has disconnected, solely to stop
the host. All TrailWalker frames are recorded prior to local normalization.
"""
from __future__ import annotations

from collections import Counter
from contextlib import suppress
import gzip
import hashlib
import json
from pathlib import Path
import socket
import struct
import sys
import threading
import time

import functional_probe as fp
import worldgen_probe as terrain
from paper_probe_host import ROOT, arguments
from survival_route_probe import PLAYER, Survivor, check, launch, result

sys.path.insert(0, str(ROOT / 'tools' / 'minecraft-versions'))
from generate_native773 import KEYS
from release_chunks import bounded, chunk_lighting, compound, palette_values
from release_wire import RecordedWire, configure, login, login_start, read_join, read_position, teleport_ack
from run_native773 import PACKET_DIGESTS, RELEASE_PROTOCOL, TABLES, TARGET, profile_for
from viaproxy import MAX_FRAME, Payload

TRACE = 'survival-trace.bin.gz'
VERSIONS = range(761, 779)
ROUTE_PACKETS = frozenset((0x04, 0x08, 0x0a, 0x0b, 0x12, 0x13, 0x14, 0x20, 0x22, 0x2b,
                           0x2c, 0x30, 0x39, 0x42, 0x44, 0x46, 0x50, 0x52, 0x5e, 0x66,
                           0x67, 0x6a))
ROUTE_ACTIONS = frozenset(('ACCEPT_TELEPORTATION', 'CHUNK_BATCH_RECEIVED', 'CONTAINER_CLICK',
                           'CONTAINER_CLOSE', 'INTERACT', 'KEEP_ALIVE', 'MOVE_PLAYER_POS',
                           'MOVE_PLAYER_POS_ROT', 'MOVE_PLAYER_ROT', 'PLAYER_ACTION', 'PLAYER_INPUT',
                           'PLAYER_COMMAND', 'SET_CARRIED_ITEM', 'USE_ITEM', 'USE_ITEM_ON'))


def check_trace(root, evidence):
    trace = root / TRACE
    protocol = evidence['protocol']
    check(755 <= protocol <= 778 and RELEASE_PROTOCOL.get(evidence['release']) == protocol
          and evidence['table_sha256'] == (PACKET_DIGESTS[774] if protocol == 774 else TABLES[protocol][1]),
          'unexpected protocol or conversion table')
    with trace.open('rb') as stream:
        check(hashlib.file_digest(stream, 'sha256').hexdigest() == evidence['trace_sha256'],
              'wire recording was modified')
    with gzip.open(trace, 'rb') as stream:
        direction, pid, length = struct.unpack('>cII', stream.read(9))
        check(direction == b'S' and pid == 0 and 0 < length < 512, 'invalid handshake record')
        data = Payload(stream.read(length))
        check(data.varint() == protocol and data.string() == '127.0.0.1'
              and data.unpack('>H')[0] and data.varint() == 2, 'handshake contradicts report')
        data.finish()
        direction, pid, length = struct.unpack('>cII', stream.read(9))
        check(direction == b'S' and pid == 0 and 0 < length < 512
              and stream.read(length) == login_start(protocol, PLAYER), 'unexpected survival identity')
        sent = []
        frame_count = 2
        total = 0
        while header := stream.read(9):
            direction, pid, length = struct.unpack('>cII', header)
            frame_count += 1
            total += length
            check(direction in (b'S', b'C') and frame_count <= 262144 and length <= 2 << 20
                  and total <= 256 << 20 and len(stream.read(length)) == length, 'invalid capture frame')
            if direction == b'S':
                sent.append(pid)
    counts = evidence['outbound']
    check(set(counts) <= ROUTE_ACTIONS and all(type(v) is int and v > 0 for v in counts.values()),
          'unexpected PLAY actions', counts)
    if 'outbound_ids' in evidence:
        ids = evidence['outbound_ids']
        skip = evidence['preplay_sent'] - 2
        check(0 <= skip <= 64 and set(ids) == set(counts) and len(set(ids.values())) == len(ids)
              and Counter(sent[skip:]) == {ids[key]: n for key, n in counts.items()},
              'recorded PLAY actions differ from report')
    check(evidence['terrain'].startswith('O') and 'N' in evidence['terrain']
          and evidence['terrain'].endswith('O') and counts['ACCEPT_TELEPORTATION'] == 3
          and all(counts[key] > 0 for key in ('PLAYER_ACTION', 'CONTAINER_CLICK', 'USE_ITEM_ON')),
          'incomplete survival route trace')
    return trace


class TraceWire(RecordedWire):
    """Serialize the receiver's control replies with game actions and trace writes."""
    def __init__(self, sock, deadline, trace):
        super().__init__(sock, deadline, trace)
        self.lock = threading.RLock()
        self.sent_frames = 0

    def record(self, direction, packet_id, body):
        with self.lock:
            super().record(direction, packet_id, body)

    def send(self, packet_id, body=b''):
        with self.lock:
            super().send(packet_id, body)
            self.sent_frames += 1


class Adapter:
    def __init__(self, directory, protocol, *, release=None):
        self.protocol = protocol
        release = release or ('1.21.11' if protocol == 774 else TARGET[protocol])
        check(RELEASE_PROTOCOL.get(release) == protocol, 'release and wire protocol disagree')
        # Native 774 needs only its signed packet reference. Every generated
        # folder contains that same reference, including single-version builds.
        root = directory.resolve()
        self.folder = (next(root.glob('native*-tables/packets-774.json')).parent
                       if protocol == 774 else root / f'native{protocol}-tables')
        self.profile = profile_for(self.folder, release)
        self.core = profile_for(self.folder, '1.21.11')
        self.clientbound = {value: name for name, value in self.profile.cb.items()}
        self.serverbound = {value: name for name, value in self.core.sb.items()}
        if protocol == 774:
            self.sha = PACKET_DIGESTS[774]
            self.reverse = dict(item=range(1505), block_state=range(29671), block_entity_type=range(49),
                                menu=range(25), data_component_type=range(104))
            return
        filename, self.sha = TABLES[protocol]
        raw = (self.folder / filename).read_bytes()
        check(hashlib.sha256(raw).hexdigest() == self.sha and raw[:8] == f'ASTR{protocol}\x01'.encode(),
              'invalid registry table', filename)
        self.reverse = {}
        data = Payload(raw[8:])
        # generate_native773.assemble checks these three registries for
        # equality in 1.21.9/10 and 1.21.11. Its eight encoded tables already
        # map *to* 774, opposite to the later assemble_earlier format.
        if protocol == 773:
            self.reverse.update(block_state=range(29671), block_entity_type=range(49), menu=range(25))
        for key in KEYS[:8 if protocol == 773 else 12]:
            src, dst = data.unpack('>HH')
            values = data.unpack(f'>{src}H')
            if key not in ('item', 'block_state', 'block_entity_type', 'menu', 'data_component_type'):
                continue
            entries = {v: i for i, v in enumerate(values) if v != 65535}
            check(len(entries) == len(values) - values.count(65535) and max(entries, default=-1) < dst,
                  'ambiguous registry conversion', key)
            self.reverse[key] = values if protocol == 773 else entries

    def create(self, port, out):
        return Client(self, port, out)

    def decode_chunk(self, body, *, section_count, known_entities):
        # Read the real target-version layout. No terrain lookups on disk.
        data = Payload(body)
        cx, cz = data.unpack('>ii')
        if self.protocol >= 770:
            maps = set()
            per = 64 // (section_count * 16).bit_length()
            for _ in range(bounded(data, 16, 'heightmaps')):
                kind = bounded(data, 15, 'heightmap id')
                n = data.varint()
                check(kind not in maps and n == (256 + per - 1) // per, 'heightmap length', kind, n)
                maps.add(kind)
                data.read(8 * n)
        else:
            compound(data, named=self.protocol < 764)
        sections = Payload(data.read(bounded(data, MAX_FRAME, 'sections')))
        states = self.reverse['block_state']
        output = []
        for _ in range(section_count):
            count, = sections.unpack('>H')
            if self.protocol >= 775:
                check(sections.unpack('>H')[0] <= 4096, 'bad fluid count')
            bits, = sections.unpack('>B')
            global_bits = 16 if self.protocol >= 777 else 15
            check(count <= 4096 and (not bits or 4 <= bits <= 8 or bits == global_bits),
                  'invalid block palette', count, bits)
            uniform = values = None
            if not bits:
                uniform = states[sections.varint()]
                if self.protocol < 770:
                    check(sections.varint() == 0, 'unexpected single state words')
            else:
                palette = None
                if bits <= 8:
                    n = bounded(sections, 1 << bits, 'palette size')
                    check(n, 'empty block palette')
                    palette = [states[sections.varint()] for _ in range(n)]
                per = 64 // bits
                words = (4096 + per - 1) // per
                if self.protocol < 770:
                    check(sections.varint() == words, 'wrong block word count')
                values = terrain.decode_indices(sections.unpack(f'>{words}Q'), bits, per, 4096, palette)
                if palette is None:
                    values = [states[v] for v in values]
            palette_values(sections, self.protocol, biomes=True)
            output.append({'uniform': uniform, 'states': values})
        sections.finish()
        entities = {}
        for _ in range(bounded(data, 65536, 'block entities')):
            packed, y = data.unpack('>Bh')
            pos = (cx * 16 + (packed >> 4), y, cz * 16 + (packed & 15))
            kind = self.reverse['block_entity_type'][data.varint()]
            check(pos not in entities and (kind == 9 or (known_entities or {}).get(pos) == kind),
                  'unknown block entity', pos, kind)
            entities[pos] = kind
            compound(data, named=self.protocol < 764, nullable=True)
        chunk_lighting(data, self.protocol, section_count)
        data.finish()
        return {'sections': output}

    def stack(self, data):
        if self.protocol < 766:
            # Old slot format. A vanilla tool always carries a Damage int,
            # even at zero wear. Refuse extra tags instead of discarding them.
            present, = data.unpack('>B')
            if not present:
                return b'\0'
            key = self.reverse['item'][data.varint()]
            count, tag = data.unpack('>BB')
            check(present == 1 and key and 1 <= count <= 99 and tag in (0, 10), 'unexpected legacy stack')
            wear = 0
            if tag:
                if self.protocol < 764:
                    check(data.unpack('>H')[0] == 0, 'named tool root')
                check(data.read(9) == b'\x03\x00\x06Damage', 'unrecognized tool tag')
                wear, end = data.unpack('>iB')
                check(wear >= 0 and not end, 'bad tool wear or trailing component')
            return fp.vi(count) + fp.vi(key) + (b'\x01\0\x03' + fp.vi(wear) if wear else b'\0\0')
        count = bounded(data, 99, 'stack size')
        if not count:
            return b'\0'
        key = self.reverse['item'][data.varint()]
        adds, removes = data.varint(), data.varint()
        check(key and adds in (0, 1) and not removes, 'unexpected item patch', key, adds, removes)
        out = fp.vi(count) + fp.vi(key) + fp.vi(adds) + b'\0'
        if adds:
            component = self.reverse['data_component_type'][data.varint()]
            check(component == 3, 'unsupported component in a natural route stack', key, component)
            out += fp.vi(component) + fp.vi(bounded(data, 0x7fffffff, 'damage'))
        return out

    def inventory(self, pid, data):
        if pid == 0x12:
            window, state, count = data.varint(), data.varint(), bounded(data, 256, 'slot count')
            body = (fp.vi(window) + fp.vi(state) + fp.vi(count)
                    + b''.join(self.stack(data) for _ in range(count + 1)))
        elif pid == 0x14:
            window = data.varint() if self.protocol >= 768 else data.unpack('>b')[0]
            state = data.varint()
            slot, = data.unpack('>h')
            if window == -1:
                pid, body = 0x5e, self.stack(data)
            elif window == -2:
                pid, body = 0x6a, fp.vi(slot) + self.stack(data)
            else:
                check(window >= 0, 'unknown window', window)
                body = fp.vi(window) + fp.vi(state) + struct.pack('>h', slot) + self.stack(data)
        else:
            body = (fp.vi(data.varint()) if pid == 0x6a else b'') + self.stack(data)
        data.finish()
        return pid, body


class Client(Survivor):
    def __init__(self, adapter, port, out):
        super().__init__(port)
        self.adapter = adapter
        self.protocol = adapter.protocol
        self.profile = adapter.profile
        self.decode_chunk = adapter.decode_chunk
        self.path = out / TRACE
        self.outbound = Counter()
        self.terrain = []
        self.dimension = 'O'
        self.applied_pose = None

    def send_raw(self, payload):
        pid, start = fp.read_vi(payload)
        name = self.adapter.serverbound[pid]
        body = payload[start:]
        if name == 'ACCEPT_TELEPORTATION' and self.protocol >= 777:
            token = Payload(body)
            body = teleport_ack(self.protocol, token.varint(), self.applied_pose)
            token.finish()
        elif name == 'USE_ITEM_ON' and self.protocol < 768:
            # The pre-1.21.2 hit vector has no world-border flag.
            data = Payload(body)
            data.varint()
            data.read(8)
            data.varint()
            data.read(13)
            check(body[data.offset] == 0, 'unexpected border hit')
            body = body[:data.offset] + body[data.offset + 1:]
        elif name == 'USE_ITEM' and self.protocol < 767:
            body = body[:-8]
        elif name == 'PLAYER_INPUT' and self.protocol < 768:
            check(body in (b'\x20', b'\0'), 'unexpected player input')
            name = 'PLAYER_COMMAND'
            body = fp.vi(self.entity_id) + fp.vi(int(body != b'\x20')) + b'\0'
        elif name in ('CONTAINER_CLICK', 'CONTAINER_CLOSE') and self.protocol < 768:
            check(body and body[0] < 128, 'invalid one-byte window')
        self.wire.send(self.profile.sb[name], body)
        self.outbound[name] += 1

    def read_respawn(self, body):
        data = Payload(body)
        if self.protocol <= 758:
            compound(data, named=True)
        elif self.protocol < 766:
            data.string()
        else:
            data.varint()
        target = data.string()
        if self.protocol < 778:
            data.read(8)
        return target, data.varint() if self.protocol >= 777 else data.unpack('>B')[0]

    def translate(self, pid, body):
        name = self.adapter.clientbound.get(pid)
        if name == 'SET_CARRIED_ITEM':
            name = 'SET_HELD_SLOT'
        target = self.adapter.core.cb.get(name)
        if target not in ROUTE_PACKETS:
            return None
        data = Payload(body)
        if target in (0x12, 0x14, 0x5e, 0x6a):
            target, body = self.adapter.inventory(target, data)
        elif target == 0x39:
            body = (fp.vi(data.varint()) + fp.vi(self.adapter.reverse['menu'][data.varint()])
                    + body[data.offset:])
        elif target == 0x08:
            data.read(8)
            body = body[:8] + fp.vi(self.adapter.reverse['block_state'][data.varint()])
            data.finish()
        elif target == 0x52:
            data.read(8)
            if self.protocol < 763:
                check(data.unpack('>B')[0] in (0, 1), 'bad suppress light flag')
            count = bounded(data, 4096, 'section updates')
            entries = bytearray(body[:8] + fp.vi(count))
            for _ in range(count):
                packed = data.varint()
                state = self.adapter.reverse['block_state'][packed >> 12]
                entries.extend(fp.vi(state << 12 | (packed & 4095)))
            data.finish()
            body = bytes(entries)
        elif target == 0x30:
            info = read_join(data, self.protocol)
            self.initial_mode = info['game_mode']
            check(info['game_mode'] == 0 and info['dimension'] == 'minecraft:overworld',
                  'unexpected Join Game mode or dimension', info)
        elif target == 0x46:
            pose, token = read_position(data, self.protocol, self.applied_pose)
            self.applied_pose = pose
            if self.protocol < 768:
                body = fp.vi(token) + struct.pack('>ddddddffI', *pose[:3], 0., 0., 0., *pose[3:], 0)
        elif target == 0x50:
            dimension, mode = self.read_respawn(body)
            self.dimension = {'minecraft:overworld': 'O', 'minecraft:the_nether': 'N'}[dimension]
            check(mode == 0, 'game mode changed on crossing')
        elif target == 0x2c:
            self.terrain.append(self.dimension)
        return fp.vi(target) + body

    def handshake(self):
        login(self.wire, self.port, self.profile, self.name)
        if self.protocol >= 764:
            configure(self.wire, self.profile)

    def run(self):
        try:
            with gzip.open(self.path, 'xb', compresslevel=1) as trace, socket.create_connection(
                    ('127.0.0.1', self.port), timeout=30) as sock:
                self.sock = sock
                sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                self.wire = TraceWire(sock, time.monotonic() + 30, trace)
                self.handshake()
                self.preplay_sent = self.wire.sent_frames
                self.state = 'play'
                self.wire.deadline = time.monotonic() + 1200
                while not self.stop_evt.is_set():
                    pid, data = self.wire.receive()
                    frame = self.translate(pid, bytes(data.data[data.offset:]))
                    if frame is not None:
                        self.handle_frame(frame)
        except Exception as exc:
            if not self.stop_evt.is_set():
                import traceback
                self.error = repr(exc)
                traceback.print_exc()
                self.ready.set()

    def close(self):
        self.stop_evt.set()
        if self.sock:
            with suppress(OSError):
                self.sock.shutdown(socket.SHUT_RDWR)
        super().close()

    def evidence(self):
        check(not self.error and not self.kicked and not self.is_alive(), 'connection error', self.error)
        with self.path.open('rb') as stream:
            digest = hashlib.file_digest(stream, 'sha256').hexdigest()
        data = dict(protocol=self.protocol, release=self.profile.release, trace_sha256=digest,
                    table_sha256=self.adapter.sha, outbound=dict(self.outbound), terrain=''.join(self.terrain),
                    outbound_ids={name: self.profile.sb[name] for name in self.outbound},
                    preplay_sent=self.preplay_sent)
        if self.protocol < 767:
            data['structure_protocol'] = self.protocol
        check_trace(self.path.parent, data)
        result(f"{self.profile.release} full wire capture, {len(self.terrain)} chunks, "
               f"{sum(self.outbound.values())} PLAY actions and replies")
        return data


def replay(root, directory, java, out, *, release=None):
    from verify_native773 import official
    from viaproxy import check_java
    from survival_stronghold import verify
    data = verify(root)
    wire = data['wire']
    release = release or wire['release']
    check(RELEASE_PROTOCOL.get(release) == wire['protocol'], 'replay requires the same protocol')
    path = check_trace(root, wire)
    moves = sum(wire['outbound'].get(key, 0) for key in ('MOVE_PLAYER_POS', 'MOVE_PLAYER_POS_ROT'))
    out.mkdir(parents=True, exist_ok=True)
    checked = official(check_java(java)[0], directory, release, [path], out,
                       expected=(1, 0, moves), terrain=wire['terrain'])
    report = dict(trace=wire['trace_sha256'], protocol=wire['protocol'], recorded_as=wire['release'],
                  read_as=release, official=checked)
    (out / 'readback.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    result(f"{release} original codec readback including all {moves} movements")


def main(adapter=Adapter, versions=VERSIONS, default=770):
    parser = arguments(__doc__)
    parser.add_argument('--protocol', choices=versions, type=int, default=default)
    parser.add_argument('--release', choices=[r for r, p in RELEASE_PROTOCOL.items() if p in versions],
                        help='Patch release sharing the same protocol for capture or readback')
    parser.add_argument('--tables', type=Path, help='Parent of the native<protocol>-tables folders')
    parser.add_argument('--input-first', action='store_true')
    parser.add_argument('--materials', action='store_true')
    parser.add_argument('--fortress', action='store_true')
    parser.add_argument('--bundle', action='store_true')
    parser.add_argument('--readback', type=Path, help='Completed trial folder containing results.json and raw trace')
    parser.add_argument('--references', type=Path, help='Parent of verified <release>/server.jar folders')
    parser.add_argument('--java', type=Path, help='Java 21 executable for 1.19–1.21, Java 25 for 26.x')
    parser.set_defaults(stage=None, journey=False, armor=False, via_crystal=False, take_egg=False,
                        eye=False, blaze=False, pearls=False, resume=None)
    args = parser.parse_args()
    if args.readback:
        if not (args.references and args.java) or any((args.tables, args.materials, args.fortress,
                                                       args.input_first, args.bundle)):
            parser.error('--readback requires --references and --java only, plus optional --out')
        replay(args.readback.resolve(), args.references.resolve(), args.java, args.out.resolve(), release=args.release)
        return
    if not args.tables or args.references or args.java:
        parser.error('a live run needs --tables only, use --references and --java with --readback')
    if args.release and RELEASE_PROTOCOL[args.release] != args.protocol:
        parser.error('--release must match --protocol')
    args.compatibility = adapter(args.tables, args.protocol, release=args.release)
    launch(args)


if __name__ == '__main__':
    main()
