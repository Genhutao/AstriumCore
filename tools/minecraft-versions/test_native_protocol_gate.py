"""Verify status and version-mismatch login behavior of a running AstriumCore."""

import argparse
import json
from pathlib import Path
import socket
import struct
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'server-bench'))
from probe import query


def varint(value):
    value &= 0xFFFFFFFF
    data = bytearray()
    while value >= 128:
        data.append(128 | (value & 127))
        value >>= 7
    data.append(value)
    return bytes(data)


def string(value):
    data = value.encode('utf-8')
    return varint(len(data)) + data


def frame(payload):
    return varint(len(payload)) + payload


def take(stream, n):
    value = stream.read(n)
    if len(value) != n:
        raise ValueError(f'truncated frame, expected {n} bytes')
    return value


def read_varint(stream):
    result = 0
    for offset in range(0, 35, 7):
        byte = take(stream, 1)[0]
        result |= (byte & 127) << offset
        if byte < 128:
            return result
    raise ValueError('oversized VarInt')


def probe_refusal(port, version):
    with socket.create_connection(('127.0.0.1', port), timeout=5) as session, session.makefile('rb') as stream:
        hello = b'\x00' + varint(version) + string('127.0.0.1') + struct.pack('>H', port) + b'\x02'
        username = b'\x00' + string('VersionProbe')
        if version >= 764:
            username += bytes(16)
        session.sendall(frame(hello) + frame(username))
        length = read_varint(stream)
        packet_id = read_varint(stream)
        text_length = read_varint(stream)
        text = take(stream, text_length)
        expected_version = 'AstriumCore requires Minecraft 1.21.11 (protocol 774).'
        if length != 1 + len(varint(text_length)) + text_length or packet_id != 0:
            raise ValueError(f'expected a version disconnect frame for protocol {version}')
        reason = json.loads(text)
        if reason != {'text': expected_version} or stream.read(1):
            raise ValueError(f'unexpected refusal or remaining output for protocol {version}: {reason!r}')
        return {'offered_protocol': version, 'id': packet_id, 'reason': reason, 'closed': True}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', type=int, required=True)
    parser.add_argument('--max-players', type=int, default=10)
    args = parser.parse_args()
    result = {'status': query(args.port, 5, 0, args.max_players),
              'refusals': [probe_refusal(args.port, version) for version in (340, 778)]}
    print(json.dumps(result, indent=2))


if __name__ == '__main__':
    main()
