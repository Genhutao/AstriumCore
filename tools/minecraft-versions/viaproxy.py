#!/usr/bin/env python3
"""Stage two loopback ViaProxy test cases, or probe their running 1.12.2 frontends."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import math
import os
from pathlib import Path
import re
import socket
import struct
import subprocess
import tempfile
import time
from urllib.parse import urlsplit
from urllib.request import Request, urlopen
import zlib


TAG = 'v3.5.0'
ASSET = 'ViaProxy-3.5.0.jar'
SIZE = 52_556_877
SHA256 = '41ca52f09358684ba4d32d91cf8e18ff336e0888085f3aac22f453eb17c27ce3'
RELEASE_URL = f'https://api.github.com/repos/ViaVersion/ViaProxy/releases/tags/{TAG}'
ASSET_URL = f'https://github.com/ViaVersion/ViaProxy/releases/download/{TAG}/{ASSET}'
BACKEND_VERSION = '1.21.11'
LOOPBACK = '127.0.0.1'
JDK21_WINDOWS = Path('F:/JDK21/jdk-21.0.3+9/bin/java.exe')
PROTOCOL = 340
MAX_FRAME = 2 << 20


def verify_release(metadata):
    if (metadata.get('tag_name') != TAG or metadata.get('draft') or
            metadata.get('prerelease')):
        raise ValueError('GitHub metadata did not identify the pinned stable release')
    expected = (ASSET, SIZE, f'sha256:{SHA256}', ASSET_URL)
    assets = [(asset.get('name'), asset.get('size'), asset.get('digest'),
               asset.get('browser_download_url')) for asset in metadata['assets']]
    if assets.count(expected) != 1:
        raise ValueError('GitHub metadata did not match the pinned ViaProxy asset')


def download_proxy(target):
    release_request = Request(RELEASE_URL, headers={'Accept': 'application/vnd.github+json'})
    with urlopen(release_request, timeout=30) as response:
        if response.url != RELEASE_URL:
            raise ValueError('unexpected GitHub release metadata URL')
        verify_release(json.loads(response.read(1 << 20)))
    with tempfile.NamedTemporaryFile(dir=target.parent, delete=False) as output:
        temporary = Path(output.name)
        try:
            digest = hashlib.sha256()
            size = 0
            with urlopen(ASSET_URL, timeout=60) as response:
                redirect = urlsplit(response.url)
                if redirect.scheme != 'https' or redirect.netloc not in {
                        'github.com', 'release-assets.githubusercontent.com'}:
                    raise ValueError('unexpected GitHub release asset URL')
                while block := response.read(1 << 20):
                    size += len(block)
                    if size > SIZE:
                        raise ValueError('oversize ViaProxy asset')
                    digest.update(block)
                    output.write(block)
            if size != SIZE or digest.hexdigest() != SHA256:
                raise ValueError('ViaProxy asset size or SHA-256 mismatch')
            output.close()
            temporary.replace(target)
        finally:
            output.close()
            temporary.unlink(missing_ok=True)


def check_java(path):
    path = path.resolve(strict=True)
    if not path.is_file():
        raise ValueError(f'expected Java executable, got {path}')
    result = subprocess.run([str(path), '-version'], check=True, capture_output=True,
                            text=True, errors='replace', timeout=60)
    version = (result.stderr + result.stdout).strip()
    match = re.search(r'\bversion "(\d+)', version)
    if match is None or int(match[1]) < 17:
        raise ValueError('ViaProxy requires Java 17 or newer')
    return path, version


def loopback_port(value):
    port = int(value)
    if not 1024 <= port <= 65535:
        raise argparse.ArgumentTypeError('use an unprivileged TCP port (1024–65535)')
    return port


def require_distinct_ports(*ports):
    if len(set(ports)) != len(ports):
        raise ValueError('loopback ports must be distinct')


def proxy_command(java, jar, frontend, backend, *, heap_mib=512):
    return [str(java), '-Djava.awt.headless=true', '-DskipUpdateCheck=true', f'-Xmx{heap_mib}M',
            '-jar', str(jar), 'cli',
            '--bind-address', f'{LOOPBACK}:{frontend}',
            '--backend-address', f'{LOOPBACK}:{backend}',
            '--backend-version', BACKEND_VERSION,
            '--frontend-online-mode', 'false', '--auth-method', 'none',
            '--wildcard-domain-handling', 'none', '--rewrite-transfer-packets', 'false',
            '--bungeecord-player-info-passthrough', 'false',
            '--frontend-haproxy', 'false', '--backend-haproxy', 'false']


def loopback_java_hosts(directory):
    """Make a fresh JVM hosts file containing only the test endpoint."""
    hosts = directory / 'loopback.hosts'
    with hosts.open('x', encoding='ascii') as stream:
        stream.write('127.0.0.1 localhost\n')
    return f'-Djdk.net.hosts.file={hosts.resolve()}'


def local_proxy_command(proxy, java, jar, frontend, backend):
    """Build a one-off loopback proxy without external update lookups."""
    # skipUpdateCheck only controls ViaProxy. Its embedded ViaVersion may
    # still try to look up updates, so restrict the JVM to a local hosts file.
    # The loopback matrix has only one connection at a time. Bound Netty's
    # default event loops and allocator arenas on high-core build machines.
    command = proxy_command(java, jar, frontend, backend, heap_mib=320)
    command[1:1] = [loopback_java_hosts(proxy), '-XX:ActiveProcessorCount=2', '-XX:+UseSerialGC']
    return command


def stage(args):
    targets = {'mojang_control': (args.mojang_frontend, args.mojang_backend),
               'astrium': (args.astrium_frontend, args.astrium_backend)}
    require_distinct_ports(*(port for pair in targets.values() for port in pair))
    java, java_version = check_java(args.java)
    directory = (args.output / TAG / BACKEND_VERSION).resolve()
    directory.parent.mkdir(parents=True, exist_ok=True)
    if directory.exists():
        raise FileExistsError(f'launch-plan directory already exists: {directory}')
    jar = directory / ASSET
    cases = {}
    for name, (frontend, backend) in targets.items():
        runtime = directory / name
        cases[name] = {'cwd': str(runtime), 'env': {'VP_RUN_DIR': str(runtime)},
                       'argv': proxy_command(java, jar, frontend, backend),
                       'frontend_port': frontend, 'backend_port': backend}
    plan = {'via_release': TAG, 'jar': str(jar), 'sha256': SHA256, 'java': java_version,
            'backend_version': BACKEND_VERSION, 'backend_protocol': 774,
            'backend_requires_offline_mode': True, 'probe_protocol': PROTOCOL, 'cases': cases}
    with tempfile.TemporaryDirectory(dir=directory.parent) as temporary:
        staging = Path(temporary)
        download_proxy(staging / ASSET)
        for name in cases:
            (staging / name).mkdir()
        (staging / 'launch-plan.json').write_text(json.dumps(plan, indent=2) + '\n', encoding='utf-8')
        staging.rename(directory)
    return plan


def encode_varint(value):
    out = bytearray()
    while value > 0x7f:
        out.append((value & 0x7f) | 0x80)
        value >>= 7
    out.append(value)
    return bytes(out)


def read_varint(read):
    result = 0
    for shift in range(0, 35, 7):
        byte = read(1)[0]
        result |= (byte & 0x7f) << shift
        if byte < 0x80 and result <= 0xffffffff:
            return result
    raise ValueError('invalid VarInt')


class Payload:
    def __init__(self, data):
        self.data = memoryview(data)
        self.offset = 0

    def read(self, size):
        end = self.offset + size
        if end > len(self.data):
            raise ValueError('truncated packet field')
        result = self.data[self.offset:end]
        self.offset = end
        return result

    def unpack(self, fmt):
        return struct.unpack(fmt, self.read(struct.calcsize(fmt)))

    def varint(self):
        return read_varint(self.read)

    def string(self):
        return bytes(self.read(self.varint())).decode('utf-8')

    def finish(self):
        if self.offset != len(self.data):
            raise ValueError('unexpected bytes at end of packet')


def encode_string(value):
    value = value.encode('utf-8')
    return encode_varint(len(value)) + value


class Wire:
    def __init__(self, sock, deadline):
        self.sock = sock
        self.deadline = deadline
        self.threshold = None

    def set_timeout(self):
        remaining = self.deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError('probe deadline exceeded')
        self.sock.settimeout(remaining)

    def read(self, size):
        out = bytearray()
        while len(out) < size:
            self.set_timeout()
            part = self.sock.recv(size - len(out))
            if not part:
                raise EOFError('peer closed the probe connection')
            out.extend(part)
        return out

    def send(self, packet_id, body=b''):
        raw = encode_varint(packet_id) + body
        if self.threshold is not None:
            if len(raw) >= self.threshold:
                raw = encode_varint(len(raw)) + zlib.compress(raw)
            else:
                raw = b'\x00' + raw
        self.set_timeout()
        self.sock.sendall(encode_varint(len(raw)) + raw)

    def receive(self):
        size = read_varint(self.read)
        if not 0 < size <= MAX_FRAME:
            raise ValueError(f'invalid packet frame size {size}')
        data = Payload(self.read(size))
        if self.threshold is not None:
            expanded = data.varint()
            if expanded:
                if expanded < self.threshold or expanded > MAX_FRAME:
                    raise ValueError('unexpected declared compressed packet size')
                inflater = zlib.decompressobj()
                raw = inflater.decompress(data.data[data.offset:], expanded + 1)
                if len(raw) != expanded or not inflater.eof or inflater.unused_data:
                    raise ValueError('compressed frame does not match declared size')
                data = Payload(raw)
        return data.varint(), data


def section_has_blocks(data, bits, palette_size):
    packed = data.read(data.varint() * 8)
    if len(packed) != ((4096 * bits + 63) // 64) * 8:
        raise ValueError('invalid 1.12.2 palette data length')
    longs = [word for (word,) in struct.iter_unpack('>Q', packed)]
    mask = (1 << bits) - 1
    used_indices = set()
    for index in range(4096):
        word, shift = divmod(index * bits, 64)
        value = longs[word] >> shift
        if shift + bits > 64:
            value |= longs[word + 1] << (64 - shift)
        used_indices.add(value & mask)
    if palette_size and max(used_indices) >= palette_size:
        raise ValueError('1.12.2 paletted block index out of range')
    return used_indices


def legacy_chunk(payload, dimension):
    x, z, full = payload.unpack('>ii?')
    section_mask = payload.varint()
    if section_mask > 0xffff:
        raise ValueError('invalid 1.12.2 chunk section mask')
    data = Payload(payload.read(payload.varint()))
    non_air = set()
    for section in range(16):
        if not section_mask & (1 << section):
            continue
        (bits,) = data.unpack('>B')
        if bits not in (4, 5, 6, 7, 8, 13):
            raise ValueError(f'invalid 1.12.2 palette bit width {bits}')
        palette_size = data.varint()
        if (bits < 13 and not 0 < palette_size <= (1 << bits)) or (bits == 13 and palette_size):
            raise ValueError('invalid 1.12.2 palette size')
        palette = [data.varint() for _ in range(palette_size)]
        used = section_has_blocks(data, bits, palette_size)
        non_air.update((palette[index] if palette else index) for index in used)
        data.read(4096 if dimension == 0 else 2048)  # block light plus overworld sky light
    if full:
        data.read(256)  # one biome byte per column
    data.finish()
    block_entities = payload.varint()
    if not block_entities:
        payload.finish()
    if block_entities > 65536 or (block_entities and payload.offset == len(payload.data)):
        raise ValueError('invalid block entity count or missing NBT payload')
    non_air.discard(0)
    return (x, z), {'full': full, 'section_mask': section_mask,
                    'non_air_state_ids': sorted(non_air), 'block_entities': block_entities}


def legacy_login(wire, port, name):
    wire.send(0, encode_varint(PROTOCOL) + encode_string(LOOPBACK) + struct.pack('>HB', port, 2))
    wire.send(0, encode_string(name))
    for _ in range(3):
        kind, payload = wire.receive()
        if kind == 0:
            raise ValueError(f'Login Disconnect: {payload.string()}')
        if kind == 1:
            raise ValueError('unexpected online-mode encryption request in local offline probe')
        if kind == 3 and wire.threshold is None:
            wire.threshold = payload.varint()
            payload.finish()
            if not 0 <= wire.threshold <= MAX_FRAME:
                raise ValueError('invalid compression threshold')
            continue
        if kind != 2:
            raise ValueError(f'unexpected LOGIN packet {kind:#x}')
        uuid, username = payload.string(), payload.string()
        payload.finish()
        if not re.fullmatch(r'[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}', uuid):
            raise ValueError('Login Success UUID is not a 1.12.2 UUID string')
        if username != name:
            raise ValueError(f'Login Success returned unexpected username {username!r}')
        return uuid
    raise ValueError('missing 1.12.2 Login Success')


def legacy_play(wire):
    for _ in range(16):
        kind, payload = wire.receive()
        if kind != 0x18:  # Proxy can send its brand Plugin Message before Join Game.
            break
        payload.string()  # channel name
    else:
        raise ValueError('too many Plugin Messages before Join Game')
    if kind == 0x1a:
        raise ValueError(f'Play Disconnect: {payload.string()}')
    if kind != 0x23:
        raise ValueError(f'expected 1.12.2 Join Game, received {kind:#x}')
    entity, mode, dimension, difficulty, maximum = payload.unpack('>iBiBB')
    level_type = payload.string()
    (reduced_debug,) = payload.unpack('>?')
    payload.finish()
    join = {'entity_id': entity, 'game_mode': mode, 'dimension': dimension,
            'difficulty': difficulty, 'max_players': maximum,
            'level_type': level_type, 'reduced_debug': reduced_debug}
    if dimension != 0:
        raise ValueError('the acceptance probe requires an overworld test spawn')
    wire.send(0x04, encode_string('en_us') + bytes((4, 0, 1, 0x7f, 1)))
    position = None
    populated = {}
    keep_alive = None
    nearby = None
    missing = 'position, populated spawn chunk, and keepalive'
    for _ in range(4096):
        try:
            kind, payload = wire.receive()
        except (TimeoutError, EOFError) as error:
            raise ValueError(f'{error}, waiting for {missing}') from error
        if kind == 0x1a:
            raise ValueError(f'Play Disconnect: {payload.string()}')
        if kind == 0x2f:
            x, y, z, yaw, pitch, flags = payload.unpack('>dddffB')
            teleport_id = payload.varint()
            payload.finish()
            if not all(map(math.isfinite, (x, y, z, yaw, pitch))) or flags & ~0x1f:
                raise ValueError('invalid spawn position')
            previous = position or (0, 0, 0, 0, 0)
            position = tuple(value + previous[index] if flags & (1 << index) else value
                             for index, value in enumerate((x, y, z, yaw, pitch)))
            wire.send(0x00, encode_varint(teleport_id))
            wire.send(0x0e, struct.pack('>dddff?', *position, False))
        elif kind == 0x20:
            coordinates, chunk = legacy_chunk(payload, dimension)
            if chunk['full'] and chunk['non_air_state_ids']:
                populated[coordinates] = chunk
        elif kind == 0x1f:
            (keep_alive,) = payload.unpack('>q')
            payload.finish()
            wire.send(0x0b, struct.pack('>q', keep_alive))
        if position is not None:
            cx, cz = math.floor(position[0] / 16), math.floor(position[2] / 16)
            nearby = next((coords for coords in populated if abs(coords[0] - cx) <= 1 and
                           abs(coords[1] - cz) <= 1), None)
        missing = ', '.join(label for label, value in [('position', position),
                            ('populated spawn chunk', nearby), ('keepalive', keep_alive)]
                            if value is None)
        if not missing:
            if not 0 <= position[1] < 256:
                raise ValueError(f'projected spawn is outside the 1.12.2 world height: {position[1]}')
            return {'join_game': join, 'position': position, 'spawn_chunk': {
                    'chunk_x': nearby[0], 'chunk_z': nearby[1], **populated[nearby]},
                    'echoed_keep_alive': keep_alive}
    raise ValueError(f'packet budget exhausted while waiting for {missing}')


def probe(port, name, timeout):
    deadline = time.monotonic() + timeout
    result = {'endpoint': f'{LOOPBACK}:{port}', 'protocol': PROTOCOL, 'username': name}
    try:
        with socket.create_connection((LOOPBACK, port), timeout) as sock:
            wire = Wire(sock, deadline)
            result['login_uuid'] = legacy_login(wire, port, name)
            result['compression_threshold'] = wire.threshold
            result.update(legacy_play(wire))
        result['pass'] = True
    except (ValueError, OSError, EOFError, zlib.error) as error:
        result.update({'pass': False, 'error': str(error)})
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='action', required=True)
    prepare = commands.add_parser('stage', help='download the pinned jar and write a launch plan')
    prepare.add_argument('--output', type=Path, required=True)
    prepare.add_argument('--java', type=Path, default=JDK21_WINDOWS if os.name == 'nt' else None,
                         required=os.name != 'nt')
    for command in (prepare, commands.add_parser('probe', help='test two already-running proxies')):
        command.add_argument('--mojang-frontend', type=loopback_port, required=True)
        command.add_argument('--astrium-frontend', type=loopback_port, required=True)
    prepare.add_argument('--mojang-backend', type=loopback_port, required=True)
    prepare.add_argument('--astrium-backend', type=loopback_port, required=True)
    commands.choices['probe'].add_argument('--timeout', type=int, choices=range(20, 121),
                                           metavar='SECONDS (20–120)', default=45)
    args = parser.parse_args()
    try:
        if args.action == 'stage':
            print(json.dumps(stage(args), indent=2))
            return 0
        require_distinct_ports(args.mojang_frontend, args.astrium_frontend)
        with ThreadPoolExecutor(max_workers=2) as executor:
            control = executor.submit(probe, args.mojang_frontend, 'ViaControl', args.timeout)
            astrium = executor.submit(probe, args.astrium_frontend, 'ViaAstrium', args.timeout)
            report = {'mojang_control': control.result(), 'astrium': astrium.result()}
        print(json.dumps(report, indent=2))
        return 0 if all(result['pass'] for result in report.values()) else 1
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        parser.exit(1, f'{error}\n')


if __name__ == '__main__':
    raise SystemExit(main())
