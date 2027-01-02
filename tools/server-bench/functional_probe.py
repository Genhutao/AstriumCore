#!/usr/bin/env python3
"""Headless protocol-774 functional probe for vanilla/plugin/basic-command behavior.

No Minecraft GUI client is launched.  A minimal pure-Python Play client speaks the
same offline login/config/play handshake as tools/server-bench/mixed_observer.py,
then exercises: STATUS, JOIN/chunks/keepalive, two-player visibility, public/private
chat, built-in commands, plugin commands + permissions, block place/break, and
creative-slot inventory sync.  Results are written as JSON for audit evidence.
"""
from __future__ import annotations

import argparse
import collections
import gzip
import hashlib
import io
import json
import math
import os
import queue
import re
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time
import uuid
import zlib
from pathlib import Path

PROTOCOL = 774


def vi(n: int) -> bytes:
    n &= 0xFFFFFFFF
    out = bytearray()
    while n >= 128:
        out.append(128 | (n & 127))
        n >>= 7
    out.append(n)
    return bytes(out)


def read_vi(data: bytes, off: int = 0):
    value = 0
    for shift in range(0, 35, 7):
        if off >= len(data):
            raise EOFError('varint')
        b = data[off]
        off += 1
        value |= (b & 127) << shift
        if b < 128:
            return value, off
    raise ValueError('bad varint')


def parse_sync_pos(body: bytes):
    """Protocol 774 encodes the teleport sequence as a VarInt before the three doubles."""
    sequence, offset = read_vi(body)
    return sequence, *struct.unpack_from('>ddd', body, offset)


def mcstr(s: str) -> bytes:
    b = s.encode('utf8')
    return vi(len(b)) + b


def pack_block_pos(x: int, y: int, z: int) -> int:
    # 26-bit signed x/z + 12-bit signed y, packed into a signed i64 (negative coords OK).
    v = (((x & 0x3FFFFFF) << 38) | ((z & 0x3FFFFFF) << 12) | (y & 0xFFF)) & 0xFFFFFFFFFFFFFFFF
    return v - (1 << 64) if v >= (1 << 63) else v


def unpack_block_pos(packed: int):
    u = packed & 0xFFFFFFFFFFFFFFFF
    x = u >> 38
    if x >= (1 << 25):
        x -= 1 << 26
    z = ((u << 26) & 0xFFFFFFFFFFFFFFFF) >> 38
    if z >= (1 << 25):
        z -= 1 << 26
    y = ((u << 52) & 0xFFFFFFFFFFFFFFFF) >> 52
    if y >= (1 << 11):
        y -= 1 << 12
    return x, y, z


def offline_uuid(name: str) -> bytes:
    d = bytearray(hashlib.md5(('OfflinePlayer:' + name).encode('utf8')).digest())
    d[6] = (d[6] & 0x0F) | 0x30
    d[8] = (d[8] & 0x3F) | 0x80
    return bytes(d)


def nbt_texts(body: bytes):
    """Best-effort extract of NBT/string text from a 0x77 payload."""
    out = []
    i = 0
    while True:
        j = body.find(b'text', i)
        if j < 0:
            break
        k = j + 4
        if k + 2 <= len(body):
            n = struct.unpack('>H', body[k:k + 2])[0]
            if 0 < n <= 4096 and k + 2 + n <= len(body):
                try:
                    out.append(body[k + 2:k + 2 + n].decode('utf8'))
                except UnicodeDecodeError:
                    pass
                i = k + 2 + n
                continue
        i = j + 1
    # Also keep a printable fallback so raw UTF-8 payloads remain observable.
    s = body.decode('utf8', errors='ignore')
    if s and s not in out:
        out.append(s)
    return out


def body_has(body: bytes, text: str) -> bool:
    return text.encode('utf8') in body


class Bot(threading.Thread):
    # A load driver may consume a run of complete, fixed-size frames directly.
    # All other probes still see individual frames, including partial TCP reads.
    frame_batch = None

    def __init__(self, port: int, index: int, name: str, log: list):
        super().__init__(daemon=True)
        self.port = port
        self.index = index
        self.name = name
        self.log = log
        self.packets = []
        self.inbox = queue.Queue()
        self.sock = None
        self.send_lock = threading.Lock()
        self.threshold = None
        self.state = 'login'
        self.pos = None
        self.entity_id = None
        self.chunks = 0
        self.error = None
        self.ready = threading.Event()
        self.stop_evt = threading.Event()
        self.kicked = False
        self.trace = []
        self.capture = None  # Optional full phase trace for stock codec tests.

    def send_raw(self, payload: bytes):
        frame = payload
        if self.threshold is not None:
            frame = (vi(len(payload)) + zlib.compress(payload, 6)
                     if len(payload) >= self.threshold else b'\0' + payload)
        with self.send_lock:
            if self.capture is not None:
                self.capture(b'S', payload)
            self.sock.sendall(vi(len(frame)) + frame)

    def send(self, pid: int, body: bytes = b''):
        self.send_raw(vi(pid) + body)

    def open_session(self):
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            try:
                self.sock = socket.create_connection(('127.0.0.1', self.port), timeout=1)
                break
            except (ConnectionRefusedError, TimeoutError):
                time.sleep(0.05)
        else:
            raise RuntimeError('host not ready')
        self.sock.settimeout(0.2)
        name = self.name.encode()
        self.send(0, vi(PROTOCOL) + mcstr('localhost') + struct.pack('>HB', self.port, 2))
        self.send(0, vi(len(name)) + name + offline_uuid(self.name))

    def consume_buffer(self, buf):
        # Received batches can contain hundreds of entity frames. Keep
        # the unread suffix once per recv, not once per decoded packet.
        consumed = 0
        while consumed < len(buf):
            if self.frame_batch is not None:
                end = self.frame_batch(buf, consumed)
                if end > consumed:
                    consumed = end
                    continue
            try:
                size, off = read_vi(buf, consumed)
            except EOFError:
                break  # incomplete outer VarInt
            if size <= 0 or size > 8 * 1024 * 1024:
                raise ValueError('frame size')
            if len(buf) < off + size:
                break  # incomplete frame body
            consumed = off + size
            self.handle_frame(buf[off:consumed])
            if self.stop_evt.is_set():
                break
        return buf[consumed:]

    def run(self):
        try:
            self.open_session()
            buf = b''
            while not self.stop_evt.is_set():
                try:
                    chunk = self.sock.recv(65536)
                except (TimeoutError, socket.timeout):
                    continue
                if not chunk:
                    break
                buf = self.consume_buffer(buf + chunk)
        except Exception as exc:  # noqa: BLE001 - reported through JSON
            self.error = repr(exc)
            self.ready.set()

    def handle_frame(self, raw: bytes):
        declared = 0
        off = 0
        if self.threshold is not None:
            declared, off = read_vi(raw)
        if declared:
            data = zlib.decompress(raw[off:])
            if len(data) != declared:
                raise ValueError('compressed length')
            payload = data
        else:
            payload = raw[off:] if self.threshold is not None else raw
        pid, poff = read_vi(payload)
        body = payload[poff:]
        if self.capture is not None:
            self.capture(b'C', payload)
        self.trace.append((self.state, pid, len(body)))
        if self.state == 'login':
            if pid == 3:
                self.threshold, _ = read_vi(body)
            elif pid == 2:
                self.send(3)
                self.state = 'config'
            elif pid == 0:
                self.error = 'login disconnect: ' + body[:120].decode('utf8', errors='replace')
                self.stop_evt.set()
            return
        if self.state == 'config':
            if pid == 0x0E:
                self.send(0x07, b'\0')
            elif pid == 3:
                self.send(3)
                self.state = 'play'
            elif pid == 4:
                self.send(4, body)
            return

        # PLAY: only Sync Position starts with the teleport-id VarInt.  Chunk Data
        # starts with raw big-endian chunk coordinates, so never parse it as VarInt.
        sync = parse_sync_pos(body) if pid == 0x46 else None
        rid = sync[0] if sync else -1
        self.packets.append((pid, body, rid))
        if pid == 0x46:  # Synchronize Player Position
            self.send(0, vi(rid))
            self.pos = sync[1:]
            self.ready.set()
        elif pid == 0x2B:  # Keep Alive
            self.send(0x1B, body)
        elif pid == 0x0B:  # Chunk Batch Finished
            self.send(0x0A, struct.pack('>f', 10.0))
        elif pid == 0x30:  # Join Game
            self.entity_id = struct.unpack('>i', body[:4])[0]
        elif pid == 0x2C:
            self.chunks += 1
        elif pid == 0x20:  # Clientbound Disconnect (play) — a real client closes the socket
            self.kicked = True
            self.stop_evt.set()
            try:
                self.sock.close()
            except OSError:
                pass

    def wait_packet(self, pred, timeout=4.0, start=0):
        deadline = time.monotonic() + timeout
        # Always inspect the final batch after being scheduled again. A reader
        # can append the awaited packet while this thread is asleep at expiry.
        while True:
            end = len(self.packets)
            for packet in self.packets[start:end]:
                if pred(packet):
                    return packet
            start = max(start, end)
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                return None
            time.sleep(min(0.02, remaining))

    def wait_text(self, text, timeout=4.0, start=0):
        return self.wait_packet(lambda p: p[0] in (0x77, 0x3F, 0x21) and body_has(p[1], text),
                                timeout=timeout, start=start)

    # ---- serverbound helpers ----
    def command(self, cmd: str):
        self.send(0x06, mcstr(cmd))

    def chat(self, text: str):
        # 774 Chat: String + i64 timestamp + i64 salt + bool hasSignature +
        # LastSeenMessages.Update(offset VarInt, 3-byte fixed bitset, u8 checksum)
        self.send(0x08, mcstr(text) + struct.pack('>qq', 0, 0) + b'\0' +
                  vi(0) + b'\0\0\0' + b'\0')

    def move(self, x: float, y: float, z: float):
        self.send(0x1D, struct.pack('>dddB', x, y, z, 1))

    def creative_slot(self, slot: int, count: int, item_id: int):
        body = struct.pack('>h', slot) + vi(count)
        if count > 0:
            body += vi(item_id) + vi(0) + vi(0)
        self.send(0x37, body)

    def use_item_on(self, x: int, y: int, z: int, face: int, seq: int):
        body = (vi(0) + struct.pack('>q', pack_block_pos(x, y, z)) + vi(face) +
                struct.pack('>fff', 0.5, 1.0, 0.5) + b'\0\0' + vi(seq))
        self.send(0x3F, body)

    def player_action(self, action: int, x: int, y: int, z: int, face: int, seq: int):
        body = vi(action) + struct.pack('>q', pack_block_pos(x, y, z)) + bytes([face]) + vi(seq)
        self.send(0x28, body)

    def window_click(self, window: int, state: int, slot: int, button: int, mode: int, seq: int):
        # Serverbound Container Click 0x11: window u8? check parser when used.
        self.send(0x11, bytes([window]) + vi(state) + struct.pack('>h', slot) +
                  bytes([button]) + vi(mode) + vi(0) + b'\0' + vi(seq))

    def container_close(self, window_id: int):
        self.send(0x12, vi(window_id))

    def close(self):
        self.stop_evt.set()
        try:
            if self.sock:
                self.sock.close()
        except OSError:
            pass
        self.join(timeout=2)


def wait_initial_sync(bot, timeout=60.0):
    """Wait for the local inventory and player list entry, even with empty equipment."""
    deadline = time.monotonic() + timeout
    offset = 0
    inventory = listed = False
    identity = offline_uuid(bot.name)
    while time.monotonic() < deadline:
        if bot.error or bot.kicked or not bot.is_alive():
            raise RuntimeError(('disconnect during initial sync', bot.name, bot.state, bot.error, bot.kicked))
        end = len(bot.packets)
        for pid, body, _ in bot.packets[offset:end]:
            if pid == 0x12 and read_vi(body)[0] == 0:
                inventory = True
            if pid == 0x44 and body and body[0] & 1:
                # This host emits one profile per ADD_PLAYER update.
                count, pos = read_vi(body, 1)
                if count == 1 and body[pos:pos + 16] == identity:
                    listed = True
        offset = end
        if inventory and listed:
            return
        time.sleep(.025)
    raise TimeoutError(('initial sync', bot.name, bot.state, bot.entity_id, inventory, listed, bot.trace[-6:]))


def prepare_survival_target(world, name, origin):
    """Write only this disposable world's target player, leaving the issuer's creative tests intact."""
    def tag(kind, key, data):
        return struct.pack('>BH', kind, len(key)) + key.encode('ascii') + data

    x, y, z = origin
    player = (b'\x0a\0\0' +
              tag(3, 'DataVersion', struct.pack('>i', 4671)) +
              tag(3, 'playerGameType', struct.pack('>i', 0)) +
              tag(9, 'Pos', struct.pack('>Biddd', 6, 3, x, y, z + 2)) +
              tag(9, 'Rotation', struct.pack('>Biff', 5, 2, 180, 0)) +
              tag(5, 'Health', struct.pack('>f', 20)) +
              tag(3, 'foodLevel', struct.pack('>i', 20)) +
              tag(5, 'foodSaturationLevel', struct.pack('>f', 5)) +
              tag(9, 'Inventory', struct.pack('>Bi', 10, 0)) +
              tag(8, 'Dimension', b'\0\x13minecraft:overworld') + b'\0')
    directory = world / 'playerdata'
    directory.mkdir(exist_ok=True)
    (directory / (str(uuid.UUID(bytes=offline_uuid(name))) + '.dat')).write_bytes(gzip.compress(player))


def wait_player_pair(viewer, other, timeout=10):
    """Require this player's profile and actual Add Entity in order, not a mob or the viewer itself."""
    identity = offline_uuid(other.name)
    offset = 0
    listed = False
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if viewer.error or viewer.kicked or not viewer.is_alive():
            raise RuntimeError(('disconnect while pairing', viewer.name, viewer.error, viewer.kicked))
        end = len(viewer.packets)
        for pid, body, _ in viewer.packets[offset:end]:
            if pid == 0x44 and body and body[0] & 1:
                count, pos = read_vi(body, 1)
                if count == 1 and body[pos:pos + 16] == identity:
                    size, pos = read_vi(body, pos + 16)
                    listed = body[pos:pos + size] == other.name.encode('utf8')
            elif pid == 0x01:
                entity, pos = read_vi(body)
                if entity != other.entity_id or body[pos:pos + 16] != identity:
                    continue
                kind, pos = read_vi(body, pos + 16)
                if not listed or kind != 155:
                    raise AssertionError(('unexpected peer', viewer.name, other.name, listed, kind))
                return struct.unpack_from('>ddd', body, pos)
        offset = end
        time.sleep(.02)
    raise TimeoutError(('player pairing', viewer.name, other.name, other.entity_id, listed))


def join_game_mode(bot):
    """Read the authoritative initial mode from protocol 774's Join Game."""
    body = next(data for pid, data, _ in bot.packets if pid == 0x30)
    count, pos = read_vi(body, 5)  # entity ID, hardcore, dimension list
    for _ in range(count):
        size, pos = read_vi(body, pos)
        pos += size
    for _ in range(3):  # maximum players, view distance, simulation distance
        _, pos = read_vi(body, pos)
    _, pos = read_vi(body, pos + 3)  # three option flags and dimension type
    size, pos = read_vi(body, pos)
    return body[pos + size + 8]  # current dimension and hashed seed


def combat_probe(a, b, result):
    checks = result['checks']
    b_seen = wait_player_pair(a, b)
    a_seen = wait_player_pair(b, a)
    checks['player_info_b'] = a_seen == a.pos
    checks['player_info_a'] = b_seen == b.pos
    checks['add_entity_seen'] = checks['player_info_a'] and checks['player_info_b']
    distance = math.dist(a_seen, b_seen)
    checks['combat_in_range'] = 0 < distance <= 3.0
    ability = b.wait_packet(lambda p: p[0] == 0x3e)
    initial = b.wait_packet(lambda p: p[0] == 0x66)
    mode = join_game_mode(b)
    checks['combat_survival_target'] = mode == 0 and bool(ability and ability[1][0] == 0)
    health_before = struct.unpack_from('>f', initial[1])[0] if initial else None
    st_a, st_b = len(a.packets), len(b.packets)
    a.send(0x19, vi(b.entity_id) + vi(1) + b'\x00')

    def from_attacker(packet):
        pid, body, _ = packet
        if pid != 0x19:
            return False
        target, pos = read_vi(body)
        _, pos = read_vi(body, pos)
        cause, pos = read_vi(body, pos)
        direct, _ = read_vi(body, pos)
        return target == b.entity_id and cause == direct == a.entity_id + 1

    # Settlement and the victim-only health sync may cross frame boundaries.
    # Observe both from the same start rather than cutting the second timeout
    # to 250 ms when the first read falls behind a busy host.
    event = sync = None

    def collect_damage(packet):
        nonlocal event, sync
        if from_attacker(packet):
            event = packet
        if (packet[0] == 0x66 and health_before is not None
                and 0 < struct.unpack_from('>f', packet[1])[0] < health_before):
            sync = packet
        return event is not None and sync is not None

    b.wait_packet(collect_damage, start=st_b, timeout=12)
    health_after = struct.unpack_from('>f', sync[1])[0] if sync else None
    result['combat'] = dict(attacker=a.entity_id, target=b.entity_id, attacker_xyz=a_seen, target_xyz=b_seen,
                            target_mode=mode, distance=distance, health_before=health_before,
                            health_after=health_after)
    result['combat_pids_b'] = [p[0] for p in b.packets[st_b:]]
    result['combat_pids_a'] = [p[0] for p in a.packets[st_a:]]
    checks['combat_hurt_or_damage'] = event is not None
    checks['combat_health_sync'] = sync is not None


def status_query(port: int):
    with socket.create_connection(('127.0.0.1', port), timeout=3) as s:
        host = '127.0.0.1'
        hs = b'\x00' + vi(PROTOCOL) + mcstr(host) + struct.pack('>HB', port, 1)
        s.sendall(vi(len(hs)) + hs + vi(1) + b'\x00')
        f = s.makefile('rb')

        def rv():
            val = 0
            for shift in range(0, 35, 7):
                b = f.read(1)[0]
                val |= (b & 127) << shift
                if b < 128:
                    return val
            raise ValueError
        n = rv()
        raw = f.read(n)
        pid, off = read_vi(raw)
        ln, off2 = read_vi(raw, off)
        return json.loads(raw[off2:off2 + ln].decode('utf8'))


def item_id(name: str) -> int:
    """Resolve an item registry id from the generated Java table (single source)."""
    src = Path(__file__).resolve().parents[2] / 'java/rt/src/com/mcchajian/rt/inventory/ItemRegistryIds.java'
    text = src.read_text('utf8')
    names = re.findall(r'"([A-Z0-9_]+)"', re.search(r'NAMES = \{(.*?)\};', text, re.S).group(1))
    ids = [int(x) for x in re.findall(r'-?\d+', re.search(r'IDS = \{(.*?)\};', text, re.S).group(1))]
    return ids[names.index(name)]


def free_port() -> int:
    s = socket.socket()
    s.bind(('127.0.0.1', 0))
    p = s.getsockname()[1]
    s.close()
    return p


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, required=True)
    ap.add_argument('--classes', type=Path, help='Optional isolated runtime classes')
    ap.add_argument('--demo', type=Path, help='Optional isolated demonstration classes')
    ap.add_argument('--region', type=Path, required=True)
    ap.add_argument('--plugins', type=Path)
    ap.add_argument('--out', type=Path, required=True)
    ap.add_argument('--mode', choices=['nonop', 'op'], default='op')
    ap.add_argument('--seconds', type=int, default=20)
    args = ap.parse_args()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    root = Path(__file__).resolve().parents[2]
    classes = os.pathsep.join(str(path.resolve()) for path in
                              (args.classes or root / 'java/rt/build/classes',
                               args.demo or root / 'java/demo/build/classes'))
    port = free_port()
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env['ASTRIUM_LITE'] = '0'
    deps_dir = out / 'tools/codegen'
    deps_dir.mkdir(parents=True, exist_ok=True)
    (deps_dir / 'deps-cp.txt').write_bytes((root / 'tools/codegen/deps-cp.txt').read_bytes())
    if args.plugins:
        shutil_dir = out / 'plugins'
        shutil_dir.mkdir(exist_ok=True)
        for jar in args.plugins.glob('*.jar'):
            (shutil_dir / jar.name).write_bytes(jar.read_bytes())
    # Always run on a disposable copy: the host writes level.dat/region on shutdown.
    world = out / 'world'
    if world.exists():
        shutil.rmtree(world)
    (world / 'region').parent.mkdir(parents=True, exist_ok=True)
    shutil.copytree(args.region, world / 'region')
    fixture_root = args.region.parent
    for name in ('level.dat', 'data'):
        src = fixture_root / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.exists():
            (world / name).write_bytes(src.read_bytes())
    cmd = [str(args.host), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(world / 'region'),
           '--store-area', '4', '--hold-seconds', str(args.seconds),
           '--classes', classes, '--max-players', '8', '--motd', 'ProbeMOTD',
           '--world-time', '6000']
    if args.plugins:
        cmd += ['--plugins', str(out / 'plugins')]
    # ops.json for both probe identities (or intentionally empty for nonop).
    ops = []
    if args.mode == 'op':
        for name in ('ProbeA', 'ProbeB'):
            ops.append({'uuid': str(uuid.UUID(bytes=offline_uuid(name))), 'name': name,
                        'level': 4, 'bypassesPlayerLimit': False})
    (out / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
    env['MCCHAJIAN_OPS_JSON'] = str(out / 'ops.json')
    log_path = out / 'host.log'
    with log_path.open('wb') as log:
        proc = subprocess.Popen(cmd, cwd=out, env=env, stdout=log, stderr=subprocess.STDOUT)
    result = {'mode': args.mode, 'checks': {}, 'host_exit': None}
    failed = []
    try:
        from host_readiness import wait_for_host
        wait_for_host(proc, log_path, 180)
        # STATUS probe (wait for listener startup)
        st = None
        for _ in range(150):
            try:
                st = status_query(port)
                break
            except OSError:
                time.sleep(0.05)
        if st is None:
            raise RuntimeError('host listener did not start')
        result['status'] = st
        result['checks']['status_protocol_774'] = st.get('version', {}).get('protocol') == 774
        result['checks']['status_motd'] = 'ProbeMOTD' in json.dumps(st.get('description'), ensure_ascii=False)
        result['checks']['status_max_players'] = st.get('players', {}).get('max') == 8

        a = Bot(port, 1, 'ProbeA', result)
        a.start()
        wait_initial_sync(a)
        result['checks']['join'] = a.entity_id is not None and a.pos is not None
        result['checks']['chunks_received'] = a.chunks >= 16
        result['entity_id'] = a.entity_id
        result['chunks'] = a.chunks

        prepare_survival_target(world, 'ProbeB', a.pos)
        b = Bot(port, 2, 'ProbeB', result)
        b.start()
        wait_initial_sync(b)

        combat_probe(a, b, result)

        # Public chat
        start = len(b.packets)
        a.chat('functional-probe-public-chat')
        got = b.wait_text('functional-probe-public-chat', 4.0, start)
        result['checks']['public_chat_delivered'] = got is not None
        result['public_chat_packet'] = got[0] if got else None

        # Private message
        start_b = len(b.packets)
        a.command('msg ProbeB functional-probe-private')
        got_priv = b.wait_text('functional-probe-private', 4.0, start_b)
        result['checks']['private_msg_delivered'] = got_priv is not None

        # Built-in commands
        is_op = args.mode == 'op'
        cmd_results = {}
        for label, cmdline, expect in [
            ('help', 'help', 'Available commands'),
            ('list', 'list', 'ProbeA'),
            ('seed', 'seed', 'Seed: [' if is_op else 'permission'),
            ('time', 'time set day', 'Set the time to 1000' if is_op else 'permission'),
            ('gamemode_survival', 'gamemode survival', 'Survival' if is_op else 'permission'),
            ('gamemode_creative', 'gamemode creative', 'Creative' if is_op else 'permission'),
            ('tp', 'tp 8.5 100 8.5', 'Teleported' if is_op else 'permission'),
            ('unknown', 'definitely-not-a-command', 'Unknown command'),
        ]:
            st = len(a.packets)
            if label == 'tp':
                teleport_start = st
            a.command(cmdline)
            # 第 145 轮（round 108）：命令回执改轮询（并发/高负载下固定 0.35s 可能不够；
            # 正常路径首个回执即返回，最多等 2.5s）。
            joined = ''
            cmd_deadline = time.time() + 2.5
            while time.time() < cmd_deadline:
                texts = []
                for p in a.packets[st:]:
                    if p[0] in (0x77, 0x3F, 0x21):
                        texts.extend(nbt_texts(p[1]))
                joined = ' | '.join(texts)
                if expect is None:
                    if joined:
                        break
                elif expect in joined:
                    break
                time.sleep(0.05)
            ok = (expect in joined) if expect else bool(joined)
            cmd_results[label] = {'ok': ok, 'text': joined[:400]}
            result['checks']['cmd_' + label] = ok
        result['commands'] = cmd_results
        result['checks']['time_packet_6f'] = any(p[0] == 0x6F for p in a.packets)
        # The command reply and the synchronization frame have different producers.
        if is_op:
            a.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == (8.5, 100., 8.5),
                          5, teleport_start)
        tp_sync = [p for p in a.packets if p[0] == 0x46]
        result['tp_sync_positions'] = [list(parse_sync_pos(p[1])[1:]) for p in tp_sync]
        if is_op:
            result['checks']['tp_sync_position'] = any(
                abs(x - 8.5) < 0.01 and abs(y - 100.0) < 0.01 and abs(z - 8.5) < 0.01
                for x, y, z in result['tp_sync_positions'])
        else:
            result['checks']['tp_denied_nonop'] = not any(
                abs(x - 8.5) < 0.01 and abs(y - 100.0) < 0.01 and abs(z - 8.5) < 0.01
                for x, y, z in result['tp_sync_positions'])

        # Plugin commands (when plugins supplied)
        if args.plugins:
            plugin_cmds = [
                ('plugin_demo', 'demo-plugin', 'DemoPlugin'),
                ('plugin_demo_reload', 'demo-plugin reload',
                 '配置已重载' if is_op else '权限'),
                ('plugin_gradle', 'demo-gradle', 'DemoGradle'),
            ]
            if (out / 'plugins' / 'ListenerProbe.jar').exists():
                plugin_cmds.append(('plugin_listener', 'lp-probe', 'LP_CMD'))
            for label, cmdline, expect in plugin_cmds:
                st = len(a.packets)
                a.command(cmdline)
                a.wait_text(expect, timeout=6, start=st)
                texts = []
                for p in a.packets[st:]:
                    if p[0] in (0x77, 0x3F, 0x21):
                        texts.extend(nbt_texts(p[1]))
                joined = ' | '.join(texts)
                result['checks']['cmd_' + label] = expect in joined
                result['commands'][label] = {'ok': expect in joined, 'text': joined[:400]}

        # Block place + break (creative).
        # OP mode: /tp moved A to (8.5,100,8.5); a follow-up Move Player Pos confirms
        # the server-side position (vanilla client does this on the next tick).
        # Non-OP: /tp is denied, so place onto the ground near spawn at (0,-59,0).
        if is_op:
            a.move(8.5, 100.0, 8.5)
            time.sleep(0.35)
            place_hit = (8, 100, 8)
            place_expect = (8, 101, 8)
        else:
            place_hit = (0, -60, 0)
            place_expect = (0, -59, 0)
        def equip(item_name):
            start = len(a.packets)
            a.creative_slot(36, 1, item_id(item_name))
            replies = (0x12, 0x14, 0x6A, 0x67, 0x64)
            a.wait_packet(lambda p: p[0] in replies, timeout=6, start=start)
            return [p[0] for p in a.packets[start:] if p[0] in replies]

        def block_update(start, *, air):
            def matches(packet):
                pid, body, _ = packet
                if pid != 0x08 or len(body) <= 8:
                    return False
                at = unpack_block_pos(struct.unpack_from('>q', body)[0])
                return at == place_expect and (read_vi(body, 8)[0] == 0) == air
            return a.wait_packet(matches, start=start, timeout=8)

        def remove_block(seq):
            start = len(a.packets)
            a.player_action(0, *place_expect, 1, seq)  # START_DESTROY_BLOCK (creative)
            cleared = block_update(start, air=True)
            ack = a.wait_packet(lambda p: p[0] == 0x04 and read_vi(p[1])[0] == seq,
                                start=start, timeout=5 if cleared else 0)
            return start, cleared, ack

        creative_resp = equip('STONE')
        result['checks']['creative_slot_sync'] = bool(creative_resp)
        result['creative_response_pids'] = creative_resp

        st = len(a.packets)
        a.use_item_on(*place_hit, 1, 1)  # face UP
        placed = block_update(st, air=False)
        result['place_responses'] = [(p[0], p[1].hex()) for p in a.packets[st:] if p[0] in (0x08, 0x52)]
        result['checks']['place_block_update'] = placed is not None
        if placed is not None:
            body = placed[1]
            x, y, z = unpack_block_pos(struct.unpack('>q', body[:8])[0])
            state, _ = read_vi(body, 8)
            result['placed_at'] = [x, y, z, state]
            result['checks']['placed_at_expected'] = (x, y, z) == place_expect and state != 0
            st, cleared, ack = remove_block(2)
            result['break_responses'] = [(p[0], p[1].hex()) for p in a.packets[st:] if p[0] in (0x04, 0x08, 0x52)]
            result['checks']['break_block_update'] = cleared is not None
            result['checks']['break_ack'] = ack is not None
            if cleared is not None:
                body = cleared[1]
                bx, by, bz = unpack_block_pos(struct.unpack('>q', body[:8])[0])
                bstate, _ = read_vi(body, 8)
                result['broken_at'] = [bx, by, bz, bstate]
                result['checks']['broken_at_expected_air'] = (bx, by, bz) == place_expect and bstate == 0

        # Each round waits for the actual target block and matching menu ID.
        def container_round(label, item_name, place_seq, open_seq, expect_type, expect_slots, expect_title):
            result['checks']['equip_' + label] = bool(equip(item_name))
            st = len(a.packets)
            a.use_item_on(*place_hit, 1, place_seq)
            placed = block_update(st, air=False)
            st = len(a.packets)
            a.use_item_on(*place_expect, 1, open_seq)
            opened = a.wait_packet(lambda p: p[0] == 0x39, start=st, timeout=6)
            openp = opened[1] if opened else None
            contentp = None
            info = {'placed': bool(placed)}
            if openp is not None:
                wid, off = read_vi(openp)
                wtype, off = read_vi(openp, off)
                # The window title is an unnamed network NBT component.
                title = ''
                for marker in (b'\x08\x00\x09translate', b'\x08\x00\x04text'):
                    where = openp.find(marker, off)
                    if where < 0:
                        continue
                    size_at = where + len(marker)
                    size = struct.unpack_from('>H', openp, size_at)[0]
                    title = openp[size_at + 2:size_at + 2 + size].decode('utf8', errors='replace')
                    break
                received = a.wait_packet(lambda p: p[0] == 0x12 and read_vi(p[1])[0] == wid,
                                         start=st, timeout=6)
                contentp = received[1] if received else None
                info.update(window_id=wid, type=wtype, title=title)
                if label == 'chest' and contentp is not None:
                    # Click hotbar slot 0 (network slot 54): PICKUP, cursor predicted empty.
                    cstate = read_vi(contentp, read_vi(contentp)[1])[0]
                    st_click = len(a.packets)
                    a.send(0x11, vi(wid) + vi(cstate) + struct.pack('>h', 54) + b'\x00'
                           + vi(0) + vi(0) + b'\x00')
                    a.wait_packet(lambda p: p[0] in (0x14, 0x12) and read_vi(p[1])[0] == wid,
                                  start=st_click, timeout=6)
                    info['click_pids'] = [p[0] for p in a.packets[st_click:]]
                    result['checks']['chest_click_responded'] = any(
                        p[0] in (0x14, 0x12) and read_vi(p[1])[0] == wid for p in a.packets[st_click:])
                a.container_close(wid)
                time.sleep(0.25)
            if contentp is not None:
                wid, off = read_vi(contentp)
                state, off = read_vi(contentp, off)
                count, off = read_vi(contentp, off)
                info.update(content_window=wid, state=state, slots=count)
            info['type_ok'] = info.get('type') == expect_type
            info['slots_ok'] = info.get('slots') == expect_slots
            info['title_ok'] = expect_title in info.get('title', '')
            result['checks']['gui_' + label] = (info['placed'] and info.get('type_ok', False)
                                                and info.get('slots_ok', False))
            result[label] = info
            # Break the placed container so the next round starts from air.
            if placed:
                _, cleared, ack = remove_block(place_seq + 50)
                result['checks']['cleanup_' + label] = cleared is not None and ack is not None

        container_round('chest', 'CHEST', 10, 11, 2, 63, 'container.chest')
        container_round('crafting_table', 'CRAFTING_TABLE', 20, 21, 12, 46, 'container.crafting')
        container_round('furnace', 'FURNACE', 30, 31, 14, 39, 'container.furnace')

        # Additional built-in commands and explicit unimplemented-rule behavior (OP only).
        if is_op:
            for label, cmdline, expect in [
                ('weather', 'weather clear', 'Set the weather to clear'),
                ('difficulty_hard', 'difficulty hard', 'set to Hard'),
                ('difficulty_normal', 'difficulty normal', 'set to Normal'),
                ('gamerule_advance_time', 'gamerule advance_time true',
                 'Gamerule advance_time is now set to: true'),
                ('gamerule_keepinventory', 'gamerule keepInventory true',
                 'Gamerule keepInventory is now set to: true'),
                ('worldborder_get', 'worldborder get', 'The world border is currently'),
                ('give_b', 'give ProbeB stone 1', 'Gave 1 stone to ProbeB'),
                ('clear_b', 'clear ProbeB', 'Cleared the inventory of ProbeB'),
                ('kill_b', 'kill ProbeB', 'Killed ProbeB'),
            ]:
                st = len(a.packets)
                a.command(cmdline)
                a.wait_text(expect, timeout=4, start=st)
                texts = []
                for p in a.packets[st:]:
                    if p[0] in (0x77, 0x3F, 0x21):
                        texts.extend(nbt_texts(p[1]))
                joined = ' | '.join(texts)
                print('CMD', label, 'expect=', expect, 'got=', joined[:180])
                ok = expect in joined
                result['checks']['cmd_' + label] = ok
                result['commands'][label] = {'ok': ok, 'text': joined[:400]}

        result['keepalive_answered'] = sum(1 for p in a.packets if p[0] == 0x2B)
        result['bot_errors'] = {'a': a.error, 'b': b.error}
        result['pid_counts_a'] = dict(collections.Counter(p[0] for p in a.packets))
        result['pid_counts_b'] = dict(collections.Counter(p[0] for p in b.packets))
    finally:
        try:
            if 'a' in locals():
                a.close()
            if 'b' in locals():
                b.close()
        except Exception:
            pass
        if args.seconds:
            try:
                proc.wait(timeout=args.seconds + 15)
            except subprocess.TimeoutExpired:
                proc.kill()
        result['host_exit'] = proc.returncode
    result['checks']['host_shutdown'] = result['host_exit'] == 0
    failed = [k for k, v in result['checks'].items() if not v]
    result['failed'] = failed
    result['pass'] = not failed
    (out / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf8')
    print(json.dumps({k: v for k, v in result.items() if k != 'commands'}, ensure_ascii=False))
    return 0 if not failed else 1


if __name__ == '__main__':
    sys.exit(main())
