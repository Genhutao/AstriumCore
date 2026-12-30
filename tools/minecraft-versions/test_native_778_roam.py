"""Loopback protocol-778 regression for bounded native roaming and batch backpressure."""

import argparse
from contextlib import contextmanager
from dataclasses import dataclass
import hashlib
import io
import json
import math
import os
from pathlib import Path
import socket
import struct
import subprocess
import sys
import tempfile
import time
import uuid

sys.dont_write_bytecode = True
from test_native_778 import (  # noqa: E402
    BUNDLE_FILES, BUNDLE_SHA256, CORE_PACK, ROOT, TERRAIN_FILE, TERRAIN_SHA256,
    digest, refusal, require, signed32, status,
)
from test_native_protocol_gate import frame, read_varint, string, varint  # noqa: E402

VERSIONS = ROOT / 'build/tmp/minecraft-versions'
STOCK_TESTS = ROOT / 'native/tests'
BATCH_FINISH, BATCH_START, FORGET, CHUNK, CORRECTION, CENTER = 0x0C, 0x0D, 0x27, 0x2F, 0x4A, 0x61
BATCH_ACK, MOVE_POS, MOVE_POS_ROT = 0x0B, 0x1E, 0x1F
KEEPALIVE, KEEPALIVE_REPLY = 0x2E, 0x1C
WINDOW_RADIUS, ROAM_RADIUS = 2, 5


def window(center):
    x, z = center
    r = WINDOW_RADIUS
    return {(x + dx, z + dz) for dx in range(-r, r + 1) for dz in range(-r, r + 1)}


def file_hash(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def snapshot(root):
    return {p.relative_to(root).as_posix(): file_hash(p) for p in sorted(root.rglob('*')) if p.is_file()}


class Wire:
    """Keep buffered frame bytes across short read deadlines used by silence assertions."""
    protocol = 778

    def __init__(self, sock):
        self.sock = sock
        self.buf = bytearray()
        self.keepalives = []

    def send(self, *packets):
        self.sock.settimeout(5)
        self.sock.sendall(b''.join(frame(p) for p in packets))

    def fill(self, count, deadline):
        while len(self.buf) < count:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError('frame deadline')
            self.sock.settimeout(remaining)
            data = self.sock.recv(65536)
            if not data:
                raise EOFError('unexpected connection EOF')
            self.buf.extend(data)

    def raw(self, deadline):
        for end in range(1, 4):
            self.fill(end, deadline)
            if self.buf[end - 1] < 128:
                break
        else:
            raise ValueError('unterminated 21-bit frame length')
        prefix = bytes(self.buf[:end])
        size = read_varint(io.BytesIO(prefix))
        require(1 <= size < 2**21 and prefix == varint(size), f'noncanonical frame length {size}')
        self.fill(end + size, deadline)
        raw = bytes(self.buf[:end + size])
        del self.buf[:end + size]
        body = io.BytesIO(raw[end:])
        packet_id = read_varint(body)
        require(packet_id <= 0x7FFFFFFF and varint(packet_id) == raw[end:end + body.tell()], 'bad packet ID')
        return packet_id, body.read(), raw

    def recv(self, deadline, play):
        while True:
            pid, payload, raw = self.raw(deadline)
            # Dispatch the optional 26.3 terrain view through this probe's
            # 26.4 PLAY handlers. Raw bytes and recorded IDs remain untouched.
            if play and self.protocol == 777 and pid >= 2:
                pid += 1
            if not play or pid != KEEPALIVE:
                return pid, payload, raw
            require(len(payload) == 8, 'malformed KeepAlive')
            self.send(bytes([KEEPALIVE_REPLY]) + payload)
            self.keepalives.append(struct.unpack('>q', payload)[0])

    def expect(self, expected, *, play=False):
        pid, payload, raw = self.recv(time.monotonic() + 5, play)
        require(pid == expected, f'expected 0x{expected:02x}, got 0x{pid:02x} ({payload[:96].hex()})')
        return payload, raw

    def quiet(self, seconds, label):
        try:
            pid, payload, _ = self.recv(time.monotonic() + seconds, play=True)
        except TimeoutError:
            require(not self.buf, f'{label}: got a partial unexpected frame')
        else:
            raise ValueError(f'{label}: expected no PLAY update, got 0x{pid:02x} ({payload[:32].hex()})')

    def close_gracefully(self):
        require(not self.buf, 'unexpected buffered bytes on close')
        self.sock.shutdown(socket.SHUT_WR)
        self.sock.settimeout(5)
        require(not self.sock.recv(1), 'preview did not close cleanly after client EOF')


@dataclass(frozen=True)
class Pose:
    x: float
    y: float
    z: float
    yaw: float
    pitch: float

    @property
    def center(self):
        return math.floor(self.x / 16), math.floor(self.z / 16)

    def move(self):
        return bytes([MOVE_POS_ROT]) + struct.pack('>dddffB', self.x, self.y, self.z, self.yaw, self.pitch, 0)

    def ack(self, teleport_id):
        return b'\x00' + varint(teleport_id) + struct.pack('>dddff', self.x, self.y, self.z, self.yaw, self.pitch)


def teleport(wire):
    payload, raw = wire.expect(CORRECTION, play=True)
    stream = io.BytesIO(payload)
    ident = read_varint(stream)
    x, y, z, dx, dy, dz, yaw, pitch, flags = struct.unpack('>ddddddffi', stream.read())
    require((dx, dy, dz, flags) == (0., 0., 0., 0), 'teleport is not absolute with zero velocity')
    return ident, Pose(x, y, z, yaw, pitch), raw.hex()


def cache_center(wire, expected):
    payload, raw = wire.expect(CENTER, play=True)
    stream = io.BytesIO(payload)
    coords = signed32(read_varint(stream)), signed32(read_varint(stream))
    require(coords == expected and payload == varint(coords[0]) + varint(coords[1]),
            f'cache center expected canonical signed VarInt X,Z {expected}, got {payload.hex()} {coords}')
    return raw.hex()


class Probe:
    game_mode = 3

    def __init__(self, wire, port, events, chunks, captures, name, silence):
        self.wire, self.port, self.events = wire, port, events
        self.chunks, self.captures = chunks, captures
        self.name, self.silence = name, silence
        self.view = set()
        self.batch_open = False

    def record(self, check, **evidence):
        self.events.append({'session': self.name, 'check': check, **evidence})

    def receive_batch(self, target, entered):
        payload, start = self.wire.expect(BATCH_START, play=True)
        require(not payload, 'Batch Start has unexpected bytes')
        received = {}
        for _ in range(len(entered)):
            chunk, raw = self.wire.expect(CHUNK, play=True)
            require(len(chunk) > 8, 'missing ChunkWithLight content')
            coord = struct.unpack_from('>ii', chunk)
            require(coord in entered and coord not in received,
                    f'batch at {target} sent unexpected or duplicate chunk {coord}; expected {sorted(entered)}')
            filename = f'chunk.{coord[0]}.{coord[1]}.bin'
            actual = digest(raw)
            previous = self.chunks.get(filename)
            if previous is None:
                self.chunks[filename] = {'sha256': actual, 'bytes': len(raw), 'receipts': 1}
                (self.captures / filename).write_bytes(raw)
            else:
                require(actual == previous['sha256'] and raw == (self.captures / filename).read_bytes(),
                        f'{filename} changed bytes between deliveries')
                previous['receipts'] += 1
            received[coord] = {'file': filename, 'repeated': previous is not None}
        payload, finish = self.wire.expect(BATCH_FINISH, play=True)
        require(payload == varint(len(entered)) and set(received) == entered,
                f'bad batch finish or entering chunk coverage at {target}')
        self.batch_open = True
        return {'start_frame': start.hex(), 'chunks': list(received.values()), 'finish_frame': finish.hex()}

    def send_login_start(self):
        self.wire.send(b'\x00' + varint(self.wire.protocol) + string('127.0.0.1') + struct.pack('>HB', self.port, 2),
                       b'\x00' + string(self.name) + bytes(16))

    def check_login_success(self, login, raw):
        self.login_frame = raw
        self.profile = uuid.UUID(bytes=hashlib.md5(f'OfflinePlayer:{self.name}'.encode('ascii'),
                                                   usedforsecurity=False).digest(), version=3)
        prefix = self.profile.bytes + string(self.name) + b'\x00'
        options = b'\0' if self.wire.protocol == 778 else b''
        require(login.startswith(prefix) and len(login) == len(prefix) + 16 + len(options) and login.endswith(options),
                'invalid Login Success')
        self.session_id = uuid.UUID(bytes=login[len(prefix):len(prefix) + 16])
        require(self.session_id.version == 4, 'invalid login session UUID')
        return self.session_id

    def begin_login(self):
        self.send_login_start()
        return self.check_login_success(*self.wire.expect(2))

    def core_pack(self):
        return CORE_PACK if self.wire.protocol == 778 else string('minecraft') + string('core') + string('26.3')

    def begin_config(self):
        self.wire.send(b'\x03')
        flags, flags_frame = self.wire.expect(0x0D)
        offer, offer_frame = self.wire.expect(0x0F)
        require(flags == b'\x01' + string('minecraft:vanilla'), 'bad feature flags')
        require(offer == b'\x01' + self.core_pack(), 'bad known-pack offer')
        return flags_frame, offer_frame

    def finish_config_offer(self, pack, bundle):
        self.wire.send(b'\x07' + pack)
        deadline = time.monotonic() + 5
        self.wire.fill(len(bundle), deadline)
        require(self.wire.buf[:len(bundle)] == bundle, 'registry bytes differ from pinned reference')
        del self.wire.buf[:len(bundle)]
        payload, finish = self.wire.expect(3)
        require(not payload, 'unexpected Finish Configuration payload')
        return finish

    def enter_play(self, bundle):
        self.wire.send(b'\x03')
        play_login, self.play_login_frame = self.wire.expect(0x33, play=True)
        require(struct.unpack_from('>i', play_login)[0] == 1, 'bad PLAY Login entity ID')
        flags = 15 if self.game_mode == 1 else 7
        require(self.wire.expect(0x42, play=True)[0] == struct.pack('>Bff', flags, .05, .1), 'bad preview abilities')
        expected_info = b'\x05\x01' + self.profile.bytes + string(self.name) + bytes((0, self.game_mode))
        require(self.wire.expect(0x48, play=True)[0] == expected_info, 'bad local preview Player Info')
        self.teleport_id, self.spawn, position_frame = teleport(self.wire)
        require(self.teleport_id == 1, f'expected initial teleport ID 1, got {self.teleport_id}')
        self.pose = self.spawn
        self.center = self.spawn.center
        default_spawn, _ = self.wire.expect(0x64, play=True)
        require(default_spawn.startswith(string('minecraft:overworld')), 'bad default spawn dimension')
        require(self.wire.expect(0x28, play=True)[0] == b'\x0d\x00\x00\x00\x00', 'bad start loading event')
        center = cache_center(self.wire, self.center)
        require(self.wire.expect(0x62, play=True)[0] == b'\x02', 'bad cache radius')
        if self.game_mode == 1:
            self.enter_creative(play_login)
        self.view = window(self.center)
        batch = self.receive_batch(self.center, self.view)
        require(batch['chunks'][0]['file'] == f'chunk.{self.center[0]}.{self.center[1]}.bin', 'spawn not sent first')
        self.wire.send(self.spawn.ack(self.teleport_id), b'\x2c')
        self.record('initial', center=self.center, position=self.spawn.__dict__, teleport_frame=position_frame,
                    center_frame=center, registry_bytes=len(bundle), session_id=str(self.session_id), **batch)

    def initial(self, pack, bundle):
        session_id = self.begin_login()
        self.begin_config()
        status(self.port, 0)
        refusal(self.port, 778, 'The 26.4 preview already has a connection.')
        self.finish_config_offer(pack, bundle)
        self.enter_play(bundle)
        status(self.port, 1)
        return session_id

    def aim(self, dx, dz, *, y=None, ox=.5, oz=.5, yaw=31.25, pitch=-17.5):
        sx, sz = self.spawn.center
        return Pose(16 * (sx + dx) + ox, self.spawn.y if y is None else y,
                    16 * (sz + dz) + oz, yaw, pitch)

    def move(self, pose, label, *, pos_only=False):
        packet = bytes([MOVE_POS]) + struct.pack('>dddB', pose.x, pose.y, pose.z, 0) if pos_only else pose.move()
        self.wire.send(packet)
        self.record('move_sent', label=label, pose=pose.__dict__, position_only=pos_only,
                    frame=frame(packet).hex())

    def quiet(self, label):
        self.wire.quiet(self.silence, label)
        self.record('no_play_update', label=label, duration_seconds=self.silence)

    def ack(self, label):
        require(self.batch_open, f'probe error: no batch to acknowledge ({label})')
        self.wire.send(bytes([BATCH_ACK]) + struct.pack('>f', 20.0))
        self.batch_open = False
        self.record('batch_ack', label=label, visible_center=self.center)

    def update(self, pose, label, *, navigation=False):
        target = pose.center
        require(not self.batch_open and target != self.center, f'probe error: invalid update at {target}')
        dx, dz = abs(target[0] - self.center[0]), abs(target[1] - self.center[1])
        require(navigation or max(dx, dz) == 1, 'probe error: crossing must be adjacent')
        new = window(target)
        departed, entered = self.view - new, new - self.view
        count = 25 - max(5 - dx, 0) * max(5 - dz, 0) if navigation else (9 if dx and dz else 5)
        require(len(departed) == len(entered) == count, 'incorrect test-side delta calculation')
        center_frame = cache_center(self.wire, target)
        forgotten = {}
        for _ in range(count):
            payload, raw = self.wire.expect(FORGET, play=True)
            z, x = struct.unpack('>ii', payload)  # stock FriendlyByteBuf.writeChunkPos: packed BE long
            require((x, z) in departed and (x, z) not in forgotten,
                    f'cache center {target}: unexpected/duplicate forget {(x, z)}; expected {sorted(departed)}')
            forgotten[(x, z)] = raw.hex()
        require(set(forgotten) == departed, f'wrong departed coverage at {target}')
        batch = self.receive_batch(target, entered)
        self.record('window_delta', label=label, old_center=self.center, center=target, center_frame=center_frame,
                    forget_frames=[{'coord': coord, 'frame': raw} for coord, raw in forgotten.items()], **batch)
        self.pose, self.center, self.view = pose, target, (self.view - set(forgotten)) | entered
        require(self.view == new and len(self.view) == 25, 'modeled cache is not an exact 5x5 window')

    def step(self, pose, label):
        self.move(pose, label)
        self.update(pose, label)
        self.ack(label)

    def correct(self, invalid, label):
        self.move(invalid, label)
        ident, pose, raw = teleport(self.wire)
        require(ident == self.teleport_id + 1 and pose == self.pose,
                f'{label}: expected correction to {self.pose} with ID {self.teleport_id + 1}, got {pose} ID {ident}')
        self.teleport_id = ident
        self.wire.send(pose.ack(ident))
        self.record('correction', label=label, target=invalid.__dict__, restored=pose.__dict__, frame=raw)
        self.quiet(label)


@contextmanager
def login(port, name, pack, bundle, evidence, args):
    with socket.create_connection(('127.0.0.1', port), timeout=5) as sock:
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        probe = Probe(Wire(sock), port, evidence['events'], evidence['chunks'], args.output / 'frames',
                      name, args.silence)
        ident = probe.initial(pack, bundle)
        yield probe, ident
        probe.wire.close_gracefully()
        probe.record('closed', keepalives=probe.wire.keepalives, batch_in_flight=probe.batch_open)


@contextmanager
def host(args, port, log_name, seconds, roam):
    argv = [str(args.host), '--modern-world', str(args.world), '--modern-registry', str(args.registry),
            '--bind-ip', '127.0.0.1', '--net-port', str(port), '--hold-seconds', str(seconds)]
    if roam:
        argv += ['--modern-roam-radius', str(ROAM_RADIUS)]
    log = args.output / log_name
    with log.open('xb') as output:
        server = subprocess.Popen(argv, cwd=ROOT, stdout=output, stderr=subprocess.STDOUT)
        try:
            marker = f'[778] ready 127.0.0.1:{port} '.encode()
            until = time.monotonic() + 45
            while marker not in log.read_bytes():
                require(server.poll() is None and time.monotonic() < until, f'host startup failed: {log}')
                time.sleep(.05)
            yield argv
            require(server.wait(timeout=seconds + 10) == 0, f'unclean host shutdown: {log}')
        finally:
            if server.poll() is None:
                server.terminate()
                try:
                    server.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    server.kill()
                    server.wait(timeout=5)


def roam(p):
    # The first movement never gets sent. The last one is released by the *initial* batch's ACK.
    p.move(p.aim(1, 0), 'initial-pending-first')
    p.quiet('initial batch blocks first move')
    last = p.aim(0, -1)
    p.move(last, 'initial-pending-last')
    p.quiet('initial batch blocks last move')
    p.ack('spawn batch')
    p.update(last, 'spawn ACK releases last legal move')

    # Both are adjacent to the current accepted center, but not to each other.
    p.move(p.aim(1, -2), 'dynamic-pending-first')
    p.quiet('dynamic batch blocks first move')
    last = p.aim(-1, -2, yaw=-38.5, pitch=11.25)
    p.move(last, 'dynamic-pending-last')
    p.quiet('dynamic batch blocks last move')
    p.ack('first dynamic batch')
    p.update(last, 'one ACK releases one last legal diagonal move')
    followup = p.aim(-2, -3)
    p.move(followup, 'move immediately after ACK released another batch')
    p.quiet('released batch is itself in flight until a fresh ACK')
    p.ack('second dynamic batch')
    p.update(followup, 'fresh ACK releases the next move')
    p.ack('third dynamic batch')
    p.quiet('no stale pending movement or duplicate batch after ACK')

    # A skip is invalid even though every destination chunk is in the saved envelope.
    p.correct(p.aim(0, -3), 'skip two centers while inside cap')
    for dx, dz in ((-3, -4), (-4, -5), (-5, -5)):
        p.step(p.aim(dx, dz), 'walk to negative cap')
    p.correct(p.aim(-6, -5), 'one step beyond negative X cap')
    p.correct(p.aim(-5, -6), 'one step beyond negative Z cap')
    for i in range(-4, 1):
        p.step(p.aim(i, i), 'return from negative cap')

    # Exact block boundaries including negative fractions; truncation toward zero must fail.
    p.step(p.aim(0, 0, ox=-.125, oz=0.), 'negative fraction crosses X=0')
    p.step(p.aim(0, 0, ox=0., oz=0.), 'exact X=0 returns to spawn center')
    p.step(p.aim(0, 0, ox=0., oz=-.125), 'negative fraction crosses Z=0')
    p.step(p.aim(0, 0, ox=0., oz=0.), 'exact Z=0 returns to spawn center')
    inside = p.aim(0, 0, y=-64., ox=15.875, oz=15.875, yaw=p.pose.yaw, pitch=p.pose.pitch)
    p.move(inside, 'same-center move at lower inclusive Y bound', pos_only=True)
    p.pose = inside
    p.quiet('same-center move emits no terrain')
    p.correct(p.aim(0, 0, y=-64.125), 'below minimum height')
    p.correct(p.aim(0, 0, y=320.), 'at upper exclusive height')
    p.step(p.aim(0, 0, ox=16., oz=16.), 'exact positive corner crosses both axes')

    for i in range(2, 6):
        p.step(p.aim(i, i), 'walk to positive cap')
    p.correct(p.aim(6, 5), 'one step beyond positive X cap')
    p.correct(p.aim(5, 6), 'one step beyond positive Z cap')
    for dx, dz in ((5, 4), (4, 4), (3, 3), (2, 2), (1, 1), (0, 0)):
        p.step(p.aim(dx, dz), 'return from positive cap')
    require(p.view == window(p.spawn.center), 'failed to return to the original view')
    p.quiet('final roaming view is stable')


# The existing verifier's CLI enumerates the original 25 coordinates. This adapter
# calls its unchanged per-frame stock codec/save comparison on all captured coordinates.
STOCK_ADAPTER = r'''
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.nio.file.*;
import java.util.regex.Pattern;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.PalettedContainerFactory;

final class VerifyRoamFrames extends Varint21LengthFieldPrepender {
    private String encodeFrame(ProtocolInfo<ClientGamePacketListener> protocol,
            Packet<ClientGamePacketListener> packet) {
        var body = Unpooled.buffer();
        var wire = Unpooled.buffer();
        try {
            protocol.codec().encode(body, packet);
            encode(null, body, wire);
            return ByteBufUtil.hexDump(wire);
        } finally {
            wire.release();
            body.release();
        }
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        if (Runtime.version().feature() != 25 || SharedConstants.getProtocolVersion() != 778)
            throw new AssertionError("expected Java 25 and stock 26.4 protocol 778");
        Bootstrap.bootStrap();
        var probe = Modern778NaturalMojang.class;
        var load = probe.getDeclaredMethod("loadVanilla");
        var verify = probe.getDeclaredMethod("verifyFrame", Path.class, Path.class, int.class,
                int.class, RegistryAccess.class, PalettedContainerFactory.class);
        load.setAccessible(true);
        verify.setAccessible(true);
        var report = verify.getReturnType().getDeclaredMethod("report", String.class);
        report.setAccessible(true);
        var ctor = verify.getReturnType().getDeclaredConstructor();
        ctor.setAccessible(true);
        var total = ctor.newInstance();
        var add = verify.getReturnType().getDeclaredMethod("add", verify.getReturnType());
        add.setAccessible(true);
        try (var loaded = (AutoCloseable) load.invoke(null);
             var paths = Files.list(Path.of(args[1]))) {
            var layers = loaded.getClass().getDeclaredMethod("registries");
            layers.setAccessible(true);
            var registries = ((LayeredRegistryAccess<?>) layers.invoke(loaded)).compositeAccess();
            var writer = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries));
            var encoder = new VerifyRoamFrames();
            int controlFrames = 0;
            for (var line : Files.readAllLines(Path.of(args[2]))) {
                var columns = line.split(" ");
                int x = Integer.parseInt(columns[1]), z = Integer.parseInt(columns[2]);
                Packet<ClientGamePacketListener> packet = switch (columns[0]) {
                    case "forget" -> new ClientboundForgetLevelChunkPacket(new ChunkPos(x, z));
                    case "center" -> new ClientboundSetChunkCacheCenterPacket(x, z);
                    default -> throw new AssertionError("unknown packet kind: " + line);
                };
                var encoded = encoder.encodeFrame(writer, packet);
                if (!encoded.equals(columns[3]))
                    throw new AssertionError("stock bytes " + encoded + " differ from " + line);
                controlFrames++;
            }
            System.out.println("PASS stock CacheCenter/Forget encode control_frames=" + controlFrames);
            var factory = PalettedContainerFactory.create(registries);
            var pattern = Pattern.compile("chunk\\.(-?\\d+)\\.(-?\\d+)\\.bin");
            for (var path : paths.sorted().toList()) {
                var name = path.getFileName().toString();
                var m = pattern.matcher(name);
                if (!m.matches()) throw new AssertionError("unexpected file " + name);
                try {
                    var counts = verify.invoke(null, path, Path.of(args[0]), Integer.parseInt(m.group(1)),
                            Integer.parseInt(m.group(2)), registries, factory);
                    report.invoke(counts, name);
                    add.invoke(total, counts);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    throw new AssertionError(name, e.getCause());
                }
            }
        }
        report.invoke(total, "PASS stock Mojang 26.4 roaming chunks");
    }
}
'''


def control_rows(events):
    for event in events:
        if event['check'] in ('initial', 'window_delta'):
            x, z = event['center']
            yield f'center {x} {z} {event["center_frame"]}\n'
        if event['check'] == 'window_delta':
            for item in event['forget_frames']:
                x, z = item['coord']
                yield f'forget {x} {z} {item["frame"]}\n'


def stock_compare(args, count, controls):
    sys.path.insert(0, str(STOCK_TESTS))
    from modern778_registry_generate import INNER_SHA256, classpath, extract_classpath, verify_digest
    from modern778_world_verify import SERVER_BUNDLE

    verify_digest(file_hash(args.server_jar), SERVER_BUNDLE, args.server_jar)
    suffix = '.exe' if os.name == 'nt' else ''
    java, javac = (args.jdk / 'bin' / f'{tool}{suffix}' for tool in ('java', 'javac'))
    log = args.output / 'stock-comparison.log'
    control_path = args.output / 'chunk-control-frames.txt'
    control_path.write_text(''.join(controls), encoding='ascii')
    with tempfile.TemporaryDirectory(prefix='stock-', dir=args.output) as tmp, log.open('xb') as out:
        work = Path(tmp)
        inner, libs = extract_classpath(args.server_jar, work)
        source = work / 'VerifyRoamFrames.java'
        source.write_text(STOCK_ADAPTER, encoding='utf-8')
        classes = work / 'classes'
        cp = classpath(classes, inner, *libs)
        region = args.world / 'dimensions/minecraft/overworld/region'
        require(region.is_dir(), 'missing versioned overworld region directory')
        out.write(f'Stock outer SHA-256: {SERVER_BUNDLE}\nStock inner SHA-256: {INNER_SHA256}\n'.encode())
        out.flush()
        for argv in ((javac, '--release', '25', '-encoding', 'UTF-8', '-cp', cp, '-d', classes,
                      STOCK_TESTS / 'modern778_natural_mojang.java', source),
                     (java, '-Djava.awt.headless=true', '-cp', cp, 'VerifyRoamFrames', region,
                      args.output / 'frames', control_path)):
            result = subprocess.run(argv, cwd=work, stdout=out, stderr=subprocess.STDOUT, timeout=180)
            require(result.returncode == 0, f'stock semantic comparison failed: {log}')
    lines = log.read_bytes().splitlines()
    control_marker = f'PASS stock CacheCenter/Forget encode control_frames={len(controls)}'.encode()
    require(any(line.endswith(control_marker) for line in lines), f'wrong stock control frame count: {log}')
    marker = f'PASS stock Mojang 26.4 roaming chunks frames={count} '.encode()
    summary = next((line.decode('utf-8') for line in lines if line.startswith(marker)), None)
    require(summary is not None, f'wrong stock frame count: {log}')
    return summary


def run(args):
    args.output.mkdir()
    (args.output / 'frames').mkdir()
    before = snapshot(args.world)
    evidence = {'passed': False, 'world_files_before': before, 'events': [], 'chunks': {},
                'host_sha256': file_hash(args.host), 'world': str(args.world), 'registry': str(args.registry)}
    bridge = args.host.with_name('mcchajian_bridge.dll')
    if bridge.is_file():
        evidence['bridge_sha256'] = file_hash(bridge)
    try:
        require(before, 'no world fixture files')
        bundles = [(args.registry / name).read_bytes() for name in BUNDLE_FILES]
        require(tuple(map(digest, bundles)) == BUNDLE_SHA256, 'wrong pinned CONFIG bundle hashes')
        require(file_hash(args.registry / TERRAIN_FILE) == TERRAIN_SHA256, 'wrong pinned terrain table hash')
        matching, full = b'\x01' + CORE_PACK, b'\x01' + string('minecraft') + string('core') + string('26.3')
        with host(args, args.port, 'host.log', args.hold_seconds, roam=True) as argv:
            evidence['roam_argv'] = argv
            evidence['idle_status'] = status(args.port, 0)
            error = 'This AstriumCore listener requires Minecraft 26.4 (protocol 778).'
            evidence['protocol_refusals'] = {protocol: refusal(args.port, protocol, error) for protocol in (340, 774)}
            evidence['invalid_name_refusal'] = refusal(args.port, 778, 'Invalid 26.4 preview username or Login Start', 'Bad Name')
            with login(args.port, 'RoamWire', matching, bundles[0], evidence, args) as (probe, first_uuid):
                roam(probe)
                last = probe.aim(0, -1)
                probe.move(last, 'open a batch before leaving')
                probe.update(last, 'leave this batch unacknowledged')
                probe.move(probe.aim(-1, -2), 'leave a queued crossing')
                probe.quiet('queued crossing still blocked before disconnect')
            status(args.port, 0)
            counts = {name: item['receipts'] for name, item in evidence['chunks'].items()}
            with login(args.port, 'RoamWire', full, bundles[1], evidence, args) as (probe, second_uuid):
                require(first_uuid != second_uuid, 'rejoin reused session UUID')
                first_session = next(event for event in evidence['events'] if event['check'] == 'initial')
                require(probe.spawn.__dict__ == first_session['position'], 'rejoin rebuilt a non-spawn pose')
                probe.ack('fresh spawn batch after disconnect')
                probe.quiet('rejoin got no pending movement from the last connection')
                probe.step(probe.aim(0, -1), 'repeat an earlier entering stripe after reconnect')
                probe.quiet('fresh session received only its own traffic')
            require(counts.keys() == evidence['chunks'].keys()
                    and sum(item['receipts'] - counts[name] for name, item in evidence['chunks'].items()) == 30,
                    'rejoin did not re-deliver the same 25 spawn chunks and 5 entering chunks')
            status(args.port, 0)
        evidence['roam_host_exit'] = 0

        with host(args, args.fixed_port, 'host-fixed.log', 6, roam=False) as argv:
            evidence['fixed_argv'] = argv
            with login(args.fixed_port, 'FixedWire', matching, bundles[0], evidence, args) as (probe, _):
                probe.ack('fixed spawn batch')
                probe.pose = probe.aim(1, 0)
                probe.move(probe.pose, 'default fixed preview can move within its original window')
                probe.quiet('default preview does not recenter or send dynamic chunks')
                probe.correct(probe.aim(3, 0), 'default fixed preview corrects outside original window')
            status(args.fixed_port, 0)
        evidence['fixed_host_exit'] = 0
        controls = list(control_rows(evidence['events']))
        evidence['stock_control_frames'] = len(controls)
        evidence['stock_comparison'] = stock_compare(args, len(evidence['chunks']), controls)
        evidence['passed'] = True
    except Exception as error:
        evidence['error'] = str(error)
        raise
    finally:
        after = snapshot(args.world)
        evidence['world_unchanged'] = before == after
        evidence['changed_world_files'] = sorted(name for name in before.keys() | after.keys()
                                                 if before.get(name) != after.get(name))
        evidence['passed'] = evidence['passed'] and evidence['world_unchanged']
        (args.output / 'result.json').write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
        require(evidence['world_unchanged'], f'source world changed: {evidence["changed_world_files"]}')
    print(evidence['stock_comparison'])
    updates = sum(event['check'] == 'window_delta' for event in evidence['events'])
    print(f'PASS 778 wire: {updates} exact window transitions, {len(before)} unchanged world files; {args.output}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, default=ROOT / 'build/native/msvc-x64-rel/mcchajian_host.exe')
    parser.add_argument('--world', type=Path, default=VERSIONS / 'official-26-4-natural-04/server/world')
    parser.add_argument('--registry', type=Path, default=VERSIONS / 'native-778-natural-wire-01/registry')
    parser.add_argument('--server-jar', type=Path, default=VERSIONS / 'references/26.4/server.jar')
    parser.add_argument('--jdk', type=Path, default=VERSIONS / 'runtime-25')
    parser.add_argument('--output', type=Path, required=True, help='new evidence directory')
    parser.add_argument('--port', type=int, required=True, help='loopback port for the roaming host')
    parser.add_argument('--fixed-port', type=int, help='loopback port for default-mode regression (default: port + 1)')
    parser.add_argument('--silence', type=float, default=.25, help='seconds per no-update assertion')
    parser.add_argument('--hold-seconds', type=int, default=20, help='roaming host graceful stop timer')
    args = parser.parse_args()
    for field in ('host', 'world', 'registry', 'server_jar', 'jdk', 'output'):
        setattr(args, field, getattr(args, field).resolve())
    args.fixed_port = args.port + 1 if args.fixed_port is None else args.fixed_port
    require(0 < args.port <= 65535 and 0 < args.fixed_port <= 65535 and args.port != args.fixed_port,
            'both ports must be valid and distinct')
    require(0 < args.silence <= 2 and args.hold_seconds >= 10, 'invalid silence/hold interval')
    require(not args.output.is_relative_to(args.world) and not args.output.is_relative_to(args.registry),
            'evidence must be outside the source world and registry')
    run(args)


if __name__ == '__main__':
    main()
