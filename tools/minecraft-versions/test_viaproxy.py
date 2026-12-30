import json
from pathlib import Path
import struct
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from collections import deque
import zlib

import viaproxy as via


def chunk_packet(bits, cell, value, *, x=-1, z=0, full=True):
    longs = [0] * (4096 * bits // 64)
    mask = (1 << 64) - 1
    word, shift = divmod(cell * bits, 64)
    longs[word] = (value << shift) & mask
    if shift + bits > 64:
        longs[word + 1] = value >> (64 - shift)
    palette = bytes((0,)) if bits == 13 else bytes((4, 0, 16, 32, 48))
    data = (bytes((bits,)) + palette + via.encode_varint(len(longs)) +
            struct.pack(f'>{len(longs)}Q', *longs) + bytes(4096) + bytes(256 * full))
    return (struct.pack('>ii?', x, z, full) + b'\x10' + via.encode_varint(len(data)) +
            data + b'\x00')


class Transcript:
    def __init__(self, packets):
        self.packets = deque(packets)
        self.sent = []
        self.threshold = None

    def receive(self):
        if not self.packets:
            raise EOFError('transcript ended')
        kind, data = self.packets.popleft()
        return kind, via.Payload(data)

    def send(self, kind, body):
        self.sent.append((kind, body))


class OfflineProbeTest(unittest.TestCase):
    def test_release_metadata_exact_pin(self):
        upstream = {'tag_name': via.TAG, 'draft': False, 'prerelease': False, 'assets': [{
            'name': via.ASSET, 'size': via.SIZE, 'digest': f'sha256:{via.SHA256}',
            'browser_download_url': via.ASSET_URL}]}
        via.verify_release(upstream)
        for key, value in [('prerelease', True), ('tag_name', 'latest'), ('assets', [])]:
            with self.subTest(key=key), self.assertRaises(ValueError):
                via.verify_release({**upstream, key: value})

    def test_command_pins_loopback_and_routing_options(self):
        command = via.proxy_command(Path('java'), Path('pin.jar'), 25576, 25575)
        self.assertEqual('cli', command[6])
        flags = dict(zip(command[7::2], command[8::2], strict=True))
        self.assertEqual(flags['--bind-address'], '127.0.0.1:25576')
        self.assertEqual(flags['--backend-address'], '127.0.0.1:25575')
        self.assertEqual(flags['--backend-version'], '1.21.11')
        self.assertEqual(flags['--auth-method'], 'none')
        self.assertEqual(flags['--wildcard-domain-handling'], 'none')
        self.assertTrue(all(flags[f'--{option}'] == 'false' for option in (
            'frontend-online-mode', 'bungeecord-player-info-passthrough',
            'frontend-haproxy', 'backend-haproxy', 'rewrite-transfer-packets')))
        with self.assertRaises(ValueError):
            via.require_distinct_ports(25575, 25576, 25575)

    def test_isolated_proxy_uses_loopback_hosts_without_overwriting(self):
        with tempfile.TemporaryDirectory() as root:
            directory = Path(root)
            command = via.local_proxy_command(directory, 'java', 'pin.jar', 25576, 25575)
            hosts = directory / 'loopback.hosts'
            self.assertIn(f'-Djdk.net.hosts.file={hosts.resolve()}', command)
            self.assertEqual(hosts.read_text(), '127.0.0.1 localhost\n')
            with self.assertRaises(FileExistsError):
                via.local_proxy_command(directory, 'java', 'pin.jar', 25576, 25575)

    def test_stage_commits_only_a_complete_plan(self):
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            args = SimpleNamespace(output=root, java=Path('java'), mojang_frontend=25576,
                                   mojang_backend=25575, astrium_frontend=25578,
                                   astrium_backend=25577)
            directory = root / via.TAG / via.BACKEND_VERSION
            with patch.object(via, 'check_java', return_value=(args.java, 'Java 21')):
                with patch.object(via, 'download_proxy', side_effect=OSError('network')):
                    with self.assertRaisesRegex(OSError, 'network'):
                        via.stage(args)
                self.assertEqual(list(directory.parent.iterdir()), [])
                with patch.object(via, 'download_proxy', side_effect=lambda target: target.touch()):
                    plan = via.stage(args)
                    self.assertTrue(Path(plan['jar']).is_file())
                    self.assertTrue(all(Path(case['cwd']).is_dir() for case in plan['cases'].values()))
                    self.assertEqual(json.loads((directory / 'launch-plan.json').read_text()), plan)
                    with self.assertRaises(FileExistsError):
                        via.stage(args)

    def test_decodes_used_indices_across_long_boundaries(self):
        for bits, cell, value, expected in ((5, 12, 3, 48), (13, 4, 560, 560)):
            with self.subTest(bits=bits):
                packet = via.Payload(chunk_packet(bits, cell, value))
                coords, chunk = via.legacy_chunk(packet, 0)
                self.assertEqual(coords, (-1, 0))
                self.assertEqual(chunk['non_air_state_ids'], [expected])

    def test_rejects_chunk_truncation_and_unused_palette_evidence(self):
        blank = chunk_packet(4, 0, 0)
        self.assertEqual(via.legacy_chunk(via.Payload(blank), 0)[1]['non_air_state_ids'], [])
        with self.assertRaises(ValueError):
            via.legacy_chunk(via.Payload(blank[:-8]), 0)

    def test_play_requires_nonempty_nearby_chunk_and_roundtrip_responses(self):
        transcript = Transcript([
            (0x18, via.encode_string('MC|Brand') + via.encode_string('ViaProxy')),
            (0x23, struct.pack('>iBiBB', 7, 0, 0, 2, 20) + via.encode_string('flat') + b'\x00'),
            (0x20, chunk_packet(5, 12, 3, x=10)),
            (0x20, chunk_packet(5, 12, 3)),
            (0x2f, struct.pack('>dddffB', -0.5, 64, 0.5, 0, 0, 0) + b'\x05'),
            (0x1f, struct.pack('>q', -(1 << 60))),
        ])
        data = via.legacy_play(transcript)
        self.assertEqual(data['spawn_chunk']['chunk_x'], -1)
        self.assertEqual(data['spawn_chunk']['non_air_state_ids'], [48])
        self.assertEqual([kind for kind, _ in transcript.sent], [0x04, 0x00, 0x0e, 0x0b])
        self.assertEqual(transcript.sent[-1][1], struct.pack('>q', -(1 << 60)))

    def test_legacy_login_uses_string_uuid_and_reports_disconnect(self):
        uuid = '01234567-89ab-cdef-1234-fedcba987654'
        wire = Transcript([(3, via.encode_varint(256)), (2, via.encode_string(uuid) +
                           via.encode_string('ViaAstrium'))])
        self.assertEqual(via.legacy_login(wire, 25578, 'ViaAstrium'), uuid)
        self.assertEqual(wire.threshold, 256)
        self.assertEqual(wire.sent[1], (0, via.encode_string('ViaAstrium')))
        payload = via.encode_string(json.dumps({'text': 'Requires 1.21.11'}))
        with self.assertRaisesRegex(ValueError, 'Login Disconnect.*Requires 1.21.11'):
            via.legacy_login(Transcript([(0, payload)]), 25578, 'ViaAstrium')

    def test_compressed_frame_size_is_enforced(self):
        raw = b'\x1f' + struct.pack('>q', 42)
        for size in (len(raw), len(raw) - 1):
            compressed = via.encode_varint(size) + zlib.compress(raw)
            incoming = via.Payload(via.encode_varint(len(compressed)) + compressed)
            wire = via.Wire(None, None)
            wire.read = incoming.read
            wire.threshold = 1
            if size == len(raw):
                kind, payload = wire.receive()
                self.assertEqual((kind, payload.unpack('>q')), (0x1f, (42,)))
            else:
                with self.assertRaisesRegex(ValueError, 'declared size'):
                    wire.receive()


if __name__ == '__main__':
    unittest.main()
