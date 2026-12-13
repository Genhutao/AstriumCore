"""Wire regression for the isolated native 26.4 listener and its pinned inputs."""

import argparse
import hashlib
import io
import json
from pathlib import Path
import socket
import struct
import subprocess
import time
import uuid
from contextlib import contextmanager

from test_native_protocol_gate import frame, read_varint, string, take, varint

ROOT = Path(__file__).resolve().parents[2]
CORE_PACK = string('minecraft') + string('core') + string('26.4')
BUNDLE_FILES = ('registry-778-matching-core.bin', 'registry-778-full-nbt.bin')
BUNDLE_SHA256 = (
    '4614eaa46e5d89d4f1b0e8542f94f12ca65ac7cf4d362d0d383725c19652c7b6',
    'af9f0394d592c68631cc20e35b3e78d1e17f40722e19762b9c13d1f2693062f2',
)
TERRAIN_FILE = 'terrain-778.tsv'
TERRAIN_SHA256 = '613ff53e6e6e9478e30e3b9c3c26b7e67840acb1cd85179891b06fb9ae7b694f'


def require(condition, why):
    if not condition:
        raise ValueError(why)


def digest(blob):
    return hashlib.sha256(blob).hexdigest()


def packet(stream, expected, *, encoded=False):
    prefix = bytearray()
    for _ in range(3):
        prefix.extend(take(stream, 1))
        if prefix[-1] < 128:
            break
    else:
        raise ValueError('unterminated 21-bit frame length')
    size = read_varint(io.BytesIO(prefix))
    require(1 <= size < 2 * 1024 * 1024 and prefix == varint(size), f'bad frame length: {size}')
    raw = take(stream, size)
    body = io.BytesIO(raw)
    packet_id = read_varint(body)
    require(packet_id == expected, f'expected packet 0x{expected:02x}, got 0x{packet_id:02x}')
    return bytes(prefix) + raw if encoded else body.read()


@contextmanager
def connection(port, intent, protocol=778):
    with socket.create_connection(('127.0.0.1', port), timeout=5) as sock, sock.makefile('rb') as stream:
        hello = b'\x00' + varint(protocol) + string('127.0.0.1') + struct.pack('>HB', port, intent)
        sock.sendall(frame(hello))
        yield sock, stream


def status(port, online):
    with connection(port, 1, protocol=774) as (sock, stream):
        sock.sendall(frame(b'\x00'))
        body = io.BytesIO(packet(stream, 0))
        result = json.loads(take(body, read_varint(body)))
        require(not body.read(), 'extra status bytes')
        require(result['version'] == {'name': '26.4', 'protocol': 778}, result)
        require(result['players']['max'] == 1 and result['players']['online'] == online, result)
        nonce = struct.pack('>q', -9134)
        sock.sendall(frame(b'\x01' + nonce))
        require(packet(stream, 1) == nonce and not stream.read(1), 'bad status pong or missing EOF')
        return result


def login_start(sock, name, protocol=778):
    sock.sendall(frame(b'\x00' + string(name) + (bytes(16) if protocol >= 764 else b'')))


def refusal(port, protocol, text, name='WireProbe'):
    with connection(port, 2, protocol) as (sock, stream):
        login_start(sock, name, protocol)
        body = io.BytesIO(packet(stream, 0))
        result = json.loads(take(body, read_varint(body)))
        require(result == {'text': text} and not body.read() and not stream.read(1), result)
        return result['text']


def signed32(value):
    return value - (1 << 32) if value >= (1 << 31) else value


def play(port, pack, bundle, name, verify_reserved, capture=None):
    with connection(port, 2) as (sock, stream):
        login_start(sock, name)
        profile = uuid.UUID(bytes=hashlib.md5(f'OfflinePlayer:{name}'.encode('ascii'),
                                              usedforsecurity=False).digest(), version=3)
        login = packet(stream, 2)
        prefix = profile.bytes + string(name) + b'\x00'
        require(login.startswith(prefix) and len(login) == len(prefix) + 17 and login[-1] == 0,
                'bad Login Success profile, session UUID or connection options')
        session_id = uuid.UUID(bytes=login[len(prefix):-1])
        require(session_id.version == 4, 'bad Login Success session UUID')
        sock.sendall(frame(b'\x03'))
        require(packet(stream, 0x0D) == b'\x01' + string('minecraft:vanilla'), 'bad feature flags')
        require(packet(stream, 0x0F) == b'\x01' + CORE_PACK, 'bad known-pack offer')
        if verify_reserved:
            refusal(port, 778, 'The 26.4 preview already has a connection.')
            status(port, 0)

        sock.sendall(frame(b'\x07' + pack))
        require(take(stream, len(bundle)) == bundle, 'registry data differs from pinned reference')
        require(packet(stream, 3) == b'', 'bad Finish Configuration')
        sock.sendall(frame(b'\x03'))
        require(struct.unpack_from('>i', packet(stream, 0x33))[0] == 1, 'bad PLAY Login entity ID')
        require(packet(stream, 0x42) == struct.pack('>Bff', 7, .05, .1), 'bad spectator abilities')
        expected_info = b'\x05\x01' + profile.bytes + string(name) + b'\x00\x03'
        require(packet(stream, 0x48) == expected_info, 'missing/mismatched local spectator Player Info')
        pos = io.BytesIO(packet(stream, 0x4A))
        teleport_id = read_varint(pos)
        x, y, z, _, _, _, yaw, pitch, flags = struct.unpack('>ddddddffi', pos.read())
        require(teleport_id == 1 and flags == 0, 'bad absolute initial position')
        default_spawn = packet(stream, 0x64)
        require(default_spawn.startswith(string('minecraft:overworld')), 'bad default spawn dimension')
        require(packet(stream, 0x28) == b'\x0d\x00\x00\x00\x00', 'bad start loading chunks event')
        center = io.BytesIO(packet(stream, 0x61))
        cx, cz = signed32(read_varint(center)), signed32(read_varint(center))
        require(not center.read() and packet(stream, 0x62) == b'\x02', 'bad cache center/radius')
        require(packet(stream, 0x0D) == b'', 'bad chunk batch start')
        coords = []
        chunk_hashes = {}
        for _ in range(25):
            wire = packet(stream, 0x2F, encoded=True)
            header = io.BytesIO(wire)
            read_varint(header)  # frame length, already checked by packet()
            read_varint(header)  # packet id
            coord = struct.unpack('>ii', take(header, 8))
            coords.append(coord)
            basename = f'chunk.{coord[0]}.{coord[1]}.bin'
            require(basename not in chunk_hashes, f'duplicate {basename}')
            chunk_hashes[basename] = digest(wire)
            if capture is not None:
                with (capture / basename).open('xb') as target:
                    target.write(wire)
        expected = {(cx + dx, cz + dz) for dx in range(-2, 3) for dz in range(-2, 3)}
        require(coords[0] == (cx, cz) and set(coords) == expected, 'bad 5x5 saved chunk coverage/order')
        require(packet(stream, 0x0C) == b'\x19', 'bad chunk batch finish')
        ack = b'\x00' + varint(teleport_id) + struct.pack('>dddff', x, y, z, yaw, pitch)
        sock.sendall(frame(ack) + frame(b'\x0b' + struct.pack('>f', 20.0)) + frame(b'\x2c'))
        status(port, 1)
        sock.shutdown(socket.SHUT_WR)
        require(not stream.read(1), 'preview did not close after client EOF')
        return {'registry_bytes': len(bundle), 'registry_sha256': digest(bundle),
                'login_uuid': str(profile), 'session_uuid': str(session_id),
                'spawn': [x, y, z], 'chunk_coordinates': coords, 'chunk_sha256': chunk_hashes}


def run(args):
    args.output.mkdir()
    fixtures = [(args.registry / name).read_bytes() for name in BUNDLE_FILES]
    require(tuple(map(digest, fixtures)) == BUNDLE_SHA256, 'wrong reference bundle hashes')
    registry = args.registry
    if args.terrain_table is not None:
        terrain = args.terrain_table.read_bytes()
        require(digest(terrain) == TERRAIN_SHA256, 'wrong stock terrain table hash')
        registry = args.output / 'registry'
        registry.mkdir()
        for name, blob in zip(BUNDLE_FILES, fixtures, strict=True):
            (registry / name).write_bytes(blob)
        (registry / TERRAIN_FILE).write_bytes(terrain)
    argv = [str(args.host), '--modern-world', str(args.world), '--modern-registry', str(registry),
            '--net-port', str(args.port), '--hold-seconds', '25']
    bad = args.output / 'bad-registry'
    bad.mkdir()
    damaged = bytearray(fixtures[0])
    damaged[-1] ^= 1
    (bad / BUNDLE_FILES[0]).write_bytes(damaged)
    (bad / BUNDLE_FILES[1]).write_bytes(fixtures[1])
    online = args.output / 'online.properties'
    online.write_text('online-mode=true\n', encoding='ascii')
    errors = {}
    cases = [
        ('conflicting_bind', argv + ['--bind-ip', '0.0.0.0'], 'loopback offline'),
        ('conflicting_online_mode', argv + ['--server-properties', str(online)], 'loopback offline'),
        ('conflicting_world_write', argv + ['--region-write', str(args.output / 'unexpected')], 'read-only listener'),
        ('same_size_registry_corruption', argv[:4] + [str(bad)] + argv[5:], 'bundle SHA-256 mismatch'),
    ]
    if args.terrain_table is not None:
        missing = args.output / 'missing-terrain'
        bad_terrain = args.output / 'bad-terrain'
        for target in (missing, bad_terrain):
            target.mkdir()
            for name, blob in zip(BUNDLE_FILES, fixtures, strict=True):
                (target / name).write_bytes(blob)
        corrupted = bytearray(terrain)
        corrupted[-1] ^= 1
        (bad_terrain / TERRAIN_FILE).write_bytes(corrupted)
        cases.extend((
            ('missing_terrain_table', argv[:4] + [str(missing)] + argv[5:],
             'terrain table is unreadable or has the wrong size'),
            ('same_size_terrain_corruption', argv[:4] + [str(bad_terrain)] + argv[5:],
             'terrain table SHA-256 or format mismatch'),
        ))
    for name, command, expected in cases:
        result = subprocess.run(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=8)
        (args.output / f'{name}.log').write_bytes(result.stdout)
        require(result.returncode == 1 and expected.encode() in result.stdout and b'listening on' not in result.stdout,
                f'{name} did not fail before listen; inspect its log')
        errors[name] = expected
    log = args.output / 'host.log'
    with log.open('xb') as out:
        server = subprocess.Popen(argv, cwd=ROOT, stdout=out, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 8
            marker = f'[778] ready 127.0.0.1:{args.port} chunks=25'.encode()
            while marker not in log.read_bytes():
                require(server.poll() is None and time.monotonic() < deadline, f'preview startup failed: {log}')
                time.sleep(.05)
            idle = status(args.port, 0)
            incompatible = {p: refusal(args.port, p, 'This AstriumCore listener requires Minecraft 26.4 (protocol 778).')
                            for p in (340, 774)}
            bad_login = refusal(args.port, 778, 'Invalid 26.4 preview username or Login Start', 'Bad Name')
            capture = args.output / 'frames' if args.capture_chunks else None
            if capture is not None:
                capture.mkdir()
            first = play(args.port, b'\x01' + CORE_PACK, fixtures[0], 'WireCore', verify_reserved=True,
                         capture=capture)
            status(args.port, 0)
            second = play(args.port, b'\x01' + string('minecraft') + string('core') + string('26.3'),
                          fixtures[1], 'WireFallback', verify_reserved=False)
            status(args.port, 0)
            require(first['session_uuid'] != second['session_uuid'], 'session UUID was reused')
            require(first['chunk_sha256'] == second['chunk_sha256'], 'terrain changed with registration mode')
            require(server.wait(timeout=28) == 0, 'preview failed clean shutdown')
        finally:
            if server.poll() is None:
                server.terminate()
                server.wait(timeout=8)
    report = {'startup_rejections': errors, 'idle_status': idle, 'wrong_protocol_disconnects': incompatible,
              'malformed_login_disconnect': bad_login, 'core_match': first, 'core_mismatch': second,
              'login_slot_released': True, 'host_exit_code': 0,
              'host_sha256': digest(args.host.read_bytes()),
              'bridge_sha256': digest(args.host.with_name('mcchajian_bridge.dll').read_bytes())}
    (args.output / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(f'PASS 778 native wire, both registry paths and rejection gates: {args.output}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--world', type=Path, required=True)
    parser.add_argument('--registry', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--port', type=int, required=True)
    parser.add_argument('--terrain-table', type=Path, help='pinned 26.4 terrain table for ordinary worlds')
    parser.add_argument('--capture-chunks', action='store_true', help='retain exact first-session ChunkWithLight frames')
    args = parser.parse_args()
    for field in ('host', 'world', 'registry', 'output', 'terrain_table'):
        value = getattr(args, field)
        if value is not None:
            setattr(args, field, value.resolve())
    require(1 <= args.port <= 65535, 'invalid TCP port')
    require(not args.output.is_relative_to(args.world) and not args.output.is_relative_to(args.registry),
            'output must be outside the original fixtures')
    run(args)


if __name__ == '__main__':
    main()
