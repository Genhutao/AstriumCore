#!/usr/bin/env python3
"""Exercise bidirectional raw-frame capture on an isolated loopback connection."""
import asyncio
import hashlib
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
import zlib

from traffic_capture import RAW_FRAME_FILE, validate_capture

HERE = Path(__file__).resolve().parent
PROXY = HERE.parents[1] / 'build/tmp/traffic-harness/mcproxy.py'
SPEC = importlib.util.spec_from_file_location('mcproxy', PROXY)
mcproxy = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(mcproxy)


def varint(number):
    output = bytearray()
    while number > 127:
        output.append((number & 127) | 128)
        number >>= 7
    return bytes(output) + bytes([number])


def packet_frame(data):
    return varint(len(data)) + data


class FixtureDecoder:
    def decode(self, state, direction, payload, enc, prefix):
        if payload[:1] == b'\xff':
            raise mcproxy.DecodeError('fixture decode failure')
        name, fields = 'fixture', {}
        if payload == b'\x00hello':
            name, fields = 'set_protocol', {'nextState': 2}
        if payload == b'\x03\x10':
            name, fields = 'compress', {'threshold': 16}
        return {'id': payload[0], 'name': name, 'fields': fields,
                'decoded': True, 'consumed': len(payload), 'leftover': 0}


class RawCaptureTests(unittest.TestCase):
    def test_loopback_preserves_forwarded_frames_and_payloads(self):
        with TemporaryDirectory(prefix='traffic-capture-') as temp:
            directory = Path(temp)
            asyncio.run(asyncio.wait_for(self.exchange(directory), timeout=10))
            self.assertEqual(validate_capture(directory), 4)
            raw_path = directory / RAW_FRAME_FILE
            original = raw_path.read_bytes()
            corrupt = original[:-1] + bytes([original[-1] ^ 1])
            for changed, message in ((corrupt, 'checksum mismatch'), (original[:-1], 'truncated'),
                                     (original + b'x', 'unindexed bytes')):
                with self.subTest(message=message):
                    raw_path.write_bytes(changed)
                    with self.assertRaisesRegex(ValueError, message):
                        validate_capture(directory)
            raw_path.write_bytes(original)
            records_path = directory / 'capture.jsonl'
            original_records = records_path.read_text(encoding='utf-8')
            records = [json.loads(line) for line in original_records.splitlines()]
            for field in ('raw_frame_off', 'raw_frame_len', 'raw_frame_sha256'):
                with self.subTest(field=field):
                    changed = records[0].copy()
                    del changed[field]
                    records_path.write_text('\n'.join(json.dumps(row) for row in [changed, *records[1:]]) + '\n',
                                            encoding='utf-8')
                    with self.assertRaises(ValueError):
                        validate_capture(directory)
            records_path.write_text(original_records, encoding='utf-8')
            wire_path = directory / 'wire.bin'
            original_wire = wire_path.read_bytes()
            wire_path.write_bytes(b'x' + original_wire[1:])
            with self.assertRaisesRegex(ValueError, 'payload differs'):
                validate_capture(directory)
            wire_path.write_bytes(original_wire)
            meta_path = directory / 'meta.json'
            original_meta = meta_path.read_text(encoding='utf-8')
            meta = json.loads(original_meta)
            meta['errors'] = ['fixture incomplete TCP frame']
            meta_path.write_text(json.dumps(meta), encoding='utf-8')
            with self.assertRaisesRegex(ValueError, 'without errors'):
                validate_capture(directory)
            meta_path.write_text(original_meta, encoding='utf-8')
            result = subprocess.run([sys.executable, '-B', str(HERE / 'traffic_capture.py'), str(directory)],
                                    capture_output=True, text=True, timeout=10)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn('PASS (4 frames)', result.stdout)

    async def exchange(self, directory):
        payloads = [b'\x00hello', b'\x03\x10', b'\x04ok', b'\xff' + bytes(range(200))]
        frames = [packet_frame(payloads[0]), packet_frame(payloads[1]),
                  packet_frame(b'\x00' + payloads[2]),
                  packet_frame(varint(len(payloads[3])) + zlib.compress(payloads[3]))]
        upstream_done = asyncio.get_running_loop().create_future()
        proxy_done = asyncio.get_running_loop().create_future()

        async def upstream(reader, writer):
            try:
                self.assertEqual(await reader.readexactly(len(frames[0])), frames[0])
                writer.write(frames[1])
                await writer.drain()
                self.assertEqual(await reader.readexactly(len(frames[2])), frames[2])
                # The compressed frame spans multiple writes, including its length prefix.
                for data in (frames[3][:1], frames[3][1:7], frames[3][7:]):
                    writer.write(data)
                    await writer.drain()
            except Exception as exc:
                upstream_done.set_exception(exc)
            else:
                upstream_done.set_result(None)
            finally:
                writer.close()
                await writer.wait_closed()

        async with await asyncio.start_server(upstream, '127.0.0.1', 0) as server:
            upstream_port = server.sockets[0].getsockname()[1]

            async def proxy(reader, writer):
                try:
                    await mcproxy.serve_client(FixtureDecoder(), str(directory), reader, writer,
                                               '127.0.0.1', upstream_port, 1)
                except Exception as exc:
                    proxy_done.set_exception(exc)
                else:
                    proxy_done.set_result(None)

            async with await asyncio.start_server(proxy, '127.0.0.1', 0) as proxy_server:
                reader, writer = await asyncio.open_connection('127.0.0.1', proxy_server.sockets[0].getsockname()[1])
                try:
                    writer.write(frames[0])
                    await writer.drain()
                    self.assertEqual(await reader.readexactly(len(frames[1])), frames[1])
                    writer.write(frames[2])
                    await writer.drain()
                    self.assertEqual(await reader.readexactly(len(frames[3])), frames[3])
                    self.assertEqual(await reader.read(), b'')
                finally:
                    writer.close()
                    await writer.wait_closed()
                await asyncio.gather(upstream_done, proxy_done)

        self.assertEqual((directory / RAW_FRAME_FILE).read_bytes(), b''.join(frames))
        self.assertEqual((directory / 'wire.bin').read_bytes(), b''.join(payloads))
        rows = [json.loads(line) for line in (directory / 'capture.jsonl').read_text(encoding='utf-8').splitlines()]
        self.assertEqual([row['dir'] for row in rows], ['C2S', 'S2C', 'C2S', 'S2C'])
        self.assertEqual([row['data_len'] for row in rows], [None, None, 0, len(payloads[3])])
        self.assertEqual([row['decoded'] for row in rows], [True, True, True, False])
        self.assertEqual([row['raw_frame_sha256'] for row in rows],
                         [hashlib.sha256(frame).hexdigest() for frame in frames])

    def test_proxy_cli_rejects_non_loopback_addresses(self):
        for flag, address in (('--listen', '0.0.0.0'), ('--listen', '::'),
                              ('--upstream-host', '192.0.2.1')):
            with self.subTest(flag=flag, address=address):
                completed = subprocess.run([sys.executable, '-B', str(PROXY), '--listen-port', '0',
                                            '--upstream-port', '1', '--out', '.', flag, address],
                                           capture_output=True, text=True, timeout=10)
                self.assertEqual(completed.returncode, 2, completed.stderr)
                self.assertIn(f'{flag} must be a loopback address', completed.stderr)


if __name__ == '__main__':
    unittest.main(verbosity=2)
