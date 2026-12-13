"""Minecraft status frames for the paired benchmark. This client never enters LOGIN."""

import io
import json
import socket
import struct
import time

PROTOCOL = 774
HOST = '127.0.0.1'
MAX_FRAME = 1024 * 1024


def varint(value):
    if not 0 <= value <= 0x7fff_ffff:
        raise ValueError('VarInt is outside the supported nonnegative range')
    parts = bytearray()
    while value >= 128:
        parts.append((value & 127) | 128)
        value >>= 7
    parts.append(value)
    return bytes(parts)


def read_varint(read):
    value = 0
    for offset in range(0, 35, 7):
        byte = read(1)[0]
        value |= (byte & 127) << offset
        if byte < 128:
            if value > 0x7fff_ffff or len(varint(value)) != offset // 7 + 1:
                raise ValueError('invalid VarInt')
            return value, offset // 7 + 1
    raise ValueError('unterminated VarInt')


def frame(payload):
    return varint(len(payload)) + payload


def request(port, nonce):
    name = HOST.encode('ascii')
    handshake = b'\x00' + varint(PROTOCOL) + varint(len(name)) + name + struct.pack('>HB', port, 1)
    return frame(handshake) + frame(b'\x00'), frame(b'\x01' + nonce)


def response(read):
    size, prefix = read_varint(read)
    if not 1 <= size <= MAX_FRAME:
        raise ValueError('invalid status frame size')
    return read(size), size + prefix


def parse_status(payload, max_players):
    buf = io.BytesIO(payload)

    def read(size):
        data = buf.read(size)
        if len(data) != size:
            raise ValueError('truncated status payload')
        return data

    if read_varint(read)[0] != 0:
        raise ValueError('unexpected status response packet ID')
    length = read_varint(read)[0]
    status = json.loads(read(length))
    if buf.read(1) or not isinstance(status, dict):
        raise ValueError('invalid status JSON payload')
    version = status.get('version')
    players = status.get('players')
    if (not isinstance(version, dict) or version.get('protocol') != PROTOCOL
            or not isinstance(version.get('name'), str)):
        raise ValueError('status protocol is not 774')
    if not isinstance(players, dict) or players.get('online') != 0 or players.get('max') != max_players:
        raise ValueError('status player counts differ from the benchmark profile')
    return status


def query(port, timeout, sequence, max_players):
    started = time.perf_counter()
    deadline = started + timeout
    nonce = struct.pack('>Q', sequence)
    status_request, ping_request = request(port, nonce)
    with socket.create_connection((HOST, port), timeout=timeout) as connection:
        def read(size):
            payload = bytearray()
            while len(payload) < size:
                remaining = deadline - time.perf_counter()
                if remaining <= 0:
                    raise TimeoutError('status round trip exceeded its deadline')
                connection.settimeout(remaining)
                data = connection.recv(size - len(payload))
                if not data:
                    raise ValueError('status connection closed before the full response')
                payload.extend(data)
            return bytes(payload)

        connection.sendall(status_request)
        payload, status_bytes = response(read)
        status = parse_status(payload, max_players)
        status_ms = (time.perf_counter() - started) * 1000
        remaining = deadline - time.perf_counter()
        if remaining <= 0:
            raise TimeoutError('status round trip exceeded its deadline')
        connection.settimeout(remaining)
        connection.sendall(ping_request)
        pong, pong_bytes = response(read)
        if pong != b'\x01' + nonce:
            raise ValueError('status pong did not echo the nonce')
    return {
        'status_ms': status_ms,
        'status_and_ping_ms': (time.perf_counter() - started) * 1000,
        'c2s_frame_bytes': len(status_request) + len(ping_request),
        's2c_frame_bytes': status_bytes + pong_bytes,
        'reported_version': status['version']['name'],
        'online': status['players']['online'],
    }
