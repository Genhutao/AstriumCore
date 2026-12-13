"""Offline checks for planning, staging, wire parsing and host counters."""

import contextlib
import gzip
import io
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import bench
import probe
from process_metrics import metrics_for


def test_level(path, seed, packs):
    def text(value):
        data = value.encode('ascii')
        return struct.pack('>H', len(data)) + data

    def item(kind, name, data):
        return bytes([kind]) + text(name) + data

    def compound(name, *items):
        return item(10, name, b''.join(items) + b'\x00')

    root = compound('', compound('Data',
        item(3, 'DataVersion', struct.pack('>i', 4671)),
        compound('Version', item(8, 'Name', text('1.21.11'))),
        item(1, 'initialized', b'\x01'),
        compound('WorldGenSettings', item(4, 'seed', struct.pack('>q', seed)),
            compound('dimensions', compound('minecraft:overworld',
                item(8, 'type', text('minecraft:overworld')),
                compound('generator', item(8, 'type', text('minecraft:flat')))))),
        compound('DataPacks', item(9, 'Enabled', b'\x08' + struct.pack('>i', len(packs)) + b''.join(map(text, packs)))),
        compound('game_rules', item(1, 'minecraft:spawn_mobs', b'\x00')),
    ))
    path.write_bytes(gzip.compress(root, mtime=0))


class BaselineTests(unittest.TestCase):
    def test_offline_plan_and_byte_identical_staging(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            world = root / 'world'
            (world / 'region').mkdir(parents=True)
            (world / 'region/r.0.0.mca').write_bytes(b'opaque region fixture')
            test_level(world / 'level.dat', 1234567890, ['vanilla'])
            jar = root / 'server.jar'
            with zipfile.ZipFile(jar, 'w') as archive:
                archive.writestr('version.json', json.dumps({'id': '1.21.11', 'protocol_version': 774}))
            jdk = root / 'jdk'
            java = jdk / ('bin/java.exe' if os.name == 'nt' else 'bin/java')
            jvm = jdk / ('bin/server/jvm.dll' if os.name == 'nt' else 'lib/server/libjvm.so')
            host = root / 'mcchajian_host.exe'
            bridge = root / ('mcchajian_bridge.dll' if os.name == 'nt' else 'libmcchajian_bridge.so')
            library = root / 'app.jar'
            rt = root / 'rt'
            demo = root / 'demo'
            for path in (java, jvm, host, bridge, rt / 'Runtime.class', demo / 'Plugin.class', library):
                path.parent.mkdir(exist_ok=True, parents=True)
                path.write_bytes(path.name.encode('ascii'))
            (jdk / 'release').write_text('JAVA_VERSION="21.0.3"\nJAVA_RUNTIME_VERSION="21.0.3+9-LTS"\n')
            cp = root / 'deps-cp.txt'
            cp.write_text('app.jar')
            args = bench.parse_args(['plan', '--repo', str(root), '--world', str(world), '--out', str(root / 'output'),
                                     '--jdk', str(jdk), '--server-jar', str(jar), '--astrium-host', str(host),
                                     '--bridge', str(bridge), '--rt-classes', str(rt), '--demo-classes', str(demo),
                                     '--deps', str(cp), '--repetitions', '2'])
            with patch.object(bench, 'MOJANG_SHA256', bench.digest(jar)):
                plan = bench.prepare(args)
                self.assertFalse(args.out.exists())
                capture = io.StringIO()
                with patch('sys.argv', ['bench.py', 'plan', '--repo', str(root), '--world', str(world), '--out',
                                        str(args.out), '--jdk', str(jdk), '--server-jar', str(jar), '--astrium-host',
                                        str(host), '--bridge', str(bridge), '--rt-classes', str(rt), '--demo-classes',
                                        str(demo), '--deps', str(cp), '--repetitions', '2']), contextlib.redirect_stdout(capture):
                    self.assertEqual(bench.main(), 0)
                self.assertEqual(json.loads(capture.getvalue()), plan)
                self.assertFalse(args.out.exists())
            self.assertEqual([run['endpoint'] for run in plan['runs'][:4]], ['astrium', 'mojang', 'mojang', 'astrium'])
            self.assertEqual(len({run['port'] for run in plan['runs']}), 8)
            for run in plan['runs'][:2]:
                staged = bench.stage(args, run, plan)
                self.assertEqual(bench.scan_tree(staged / 'world'), plan['world_files'])
                self.assertIn(f"server-port={run['port']}\n", (staged / 'server.properties').read_text())
                self.assertIn('pause-when-empty-seconds=-1', (staged / 'server.properties').read_text())
            self.assertEqual(bench.scan_tree(world), plan['world_files'])
            with self.assertRaisesRegex(ValueError, 'expected world seed'):
                bench.validate_world(world, 1)
            test_level(world / 'level.dat', 1234567890, ['vanilla', 'file/bukkit'])
            with self.assertRaisesRegex(ValueError, 'only the vanilla datapack'):
                bench.validate_world(world, 1234567890)
            (world / 'session.lock').touch()
            with self.assertRaisesRegex(ValueError, 'session.lock'):
                bench.validate_world(world, 1234567890)

    def test_status_frames_without_opening_sockets(self):
        handshake, ping = probe.request(25585, b'12345678')
        self.assertEqual(handshake, b'\x10\x00\x86\x06\x09' + b'127.0.0.1' + b'\x63\xf1\x01\x01\x00')
        self.assertEqual(ping, b'\x09\x0112345678')
        status = {'version': {'name': '1.21.11', 'protocol': 774}, 'players': {'online': 0, 'max': 10}}
        encoded = json.dumps(status).encode()
        inner = b'\x00' + probe.varint(len(encoded)) + encoded
        body = probe.frame(inner)
        self.assertEqual(probe.response(io.BytesIO(body).read), (inner, len(body)))
        self.assertEqual(probe.parse_status(inner, 10), status)
        with self.assertRaisesRegex(ValueError, 'player counts'):
            probe.parse_status(inner, 9)
        with self.assertRaisesRegex(ValueError, 'invalid VarInt'):
            probe.read_varint(io.BytesIO(b'\x81\x00').read)
        with self.assertRaisesRegex(ValueError, 'unexpected status'):
            probe.parse_status(b'\x01', 10)

    def test_own_pid_counters_and_trace_template(self):
        metrics = metrics_for(os.getpid())
        try:
            counters = metrics.sample()
            self.assertGreater(counters['rss_bytes'], 0)
            self.assertGreater(counters['system_commit_bytes'], 0)
            if os.name == 'nt':
                self.assertGreater(counters['private_bytes'], 0)
                self.assertGreater(counters['process_commit_bytes'], 0)
            else:
                self.assertIsNone(counters['private_bytes'])
        finally:
            metrics.close()
        self.assertEqual(bench.trace_template('["collector", "{pid}"]'), ['collector', '{pid}'])
        with self.assertRaisesRegex(ValueError, 'contain'):
            bench.trace_template('["collector"]')
        self.assertEqual(bench.distribution([10, 20, 30])['median'], 20)
        self.assertEqual(bench.distribution([10, 20, 30])['p99'], 30)

    def test_incomplete_pair_is_excluded(self):
        result = {'workload': 'idle', 'repetition': 1, 'endpoint': 'astrium', 'valid': True}
        self.assertEqual(bench.paired_summaries([result])['idle']['invalid_pairs'], [1])


if __name__ == '__main__':
    unittest.main()
