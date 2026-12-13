"""Offline CLI regression fixtures. Creates captures only in a temporary directory."""
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

HERE = Path(__file__).resolve().parent
COMPARE = HERE / 'compare_traffic.py'
LEGACY = HERE.parents[1] / 'build/tmp/traffic-harness/compare_traffic.py'
ENDPOINTS = ('paper', 'ours', 'bukkit')


def row(seq, name='packet', state='play', direction='C2S', **overrides):
    return dict(seq=seq, name=name, state=state, dir=direction, id='0x00',
                len=3, t=seq / 1000, decoded=True, fields={}, enc=None,
                compressed=False, data_len=None, frame_len=4) | overrides


class CompareTrafficTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory(prefix='traffic-gates-')
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def write_capture(self, endpoint, rows, conn=None, extra=b''):
        directory = self.root / endpoint
        if conn:
            directory /= Path('capture') / conn
        directory.mkdir(parents=True, exist_ok=True)
        data = ''.join(json.dumps(r) + '\n' for r in rows).encode('utf-8')
        (directory / 'capture.jsonl').write_bytes(data + extra)
        meta = {'packets': {'C2S': sum(r['dir'] == 'C2S' for r in rows),
                            'S2C': sum(r['dir'] == 'S2C' for r in rows),
                            'decode_fail': sum(not r['decoded'] for r in rows)}}
        (directory / 'meta.json').write_text(json.dumps(meta), encoding='utf-8')
        return directory

    def compare(self, exit_code, *, strict=False, bukkit=True, legacy=False, options=()):
        out = self.root / 'out'
        args = [sys.executable, '-B', str(LEGACY if legacy else COMPARE), '--out', str(out)]
        for endpoint in ENDPOINTS if bukkit else ENDPOINTS[:2]:
            args.extend(('--' + endpoint, str(self.root / endpoint)))
        if strict:
            args.append('--strict')
        completed = subprocess.run(args + list(options), capture_output=True, encoding='utf-8', errors='replace')
        self.assertEqual(completed.returncode, exit_code, completed.stdout + completed.stderr)
        result = out / ('strict-acceptance.json' if strict else 'diff-paper-ours.json')
        return json.loads(result.read_text(encoding='utf-8'))

    def seed_strict(self):
        for endpoint in ENDPOINTS:
            self.write_capture(endpoint, self.play_rows(), 'conn01')
            self.write_capture(endpoint, self.status_rows(), 'conn02')

    @staticmethod
    def play_rows():
        return [row(0), row(1, direction='S2C'), row(2, direction='S2C')]

    @staticmethod
    def status_rows(**last):
        return [row(0, name='ping', state='status'),
                row(1, name='pong', state='status', direction='S2C', **last)]

    def test_diagnostics_keeps_two_endpoint_main_connection(self):
        self.write_capture('paper', self.play_rows(), 'conn01', extra=b'{broken\n')
        self.write_capture('ours', self.play_rows()[:-1] + [row(2, decoded=False)], 'conn01')
        self.write_capture('paper', self.status_rows(), 'conn02')
        self.write_capture('ours', self.status_rows(fields={'changed': True}), 'conn02')
        for bukkit in (False, True):
            with self.subTest(bukkit=bukkit):
                report = self.compare(0, bukkit=bukkit)
                self.assertEqual(report['targets']['paper']['malformed_rows'], 1)
                self.assertEqual(report['targets']['paper']['other_connections'], ['conn02'])
                self.assertEqual(report['undecoded']['ours']['count'], 1)
                self.assertNotIn('status', json.dumps(report['packet_set']))
                self.assertFalse((self.root / 'out/diff-bukkit-ours.json').exists())

    def test_report_counts_all_changed_packets(self):
        for endpoint, value in (('paper', 0), ('ours', 1)):
            self.write_capture(endpoint, [row(i, fields={'value': value}) for i in range(401)])
        fields = self.compare(0, bukkit=False)['fields']
        self.assertEqual((fields['field_diff_total'], fields['packets_with_diff'], len(fields['samples'])),
                         (401, 401, 400))

    def test_counts_fields_under_old_array_and_depth_caps(self):
        def nested(value):
            for _ in range(60):
                value = {'child': value}
            return value
        self.write_capture('paper', [row(0, fields={'items': [0] * 704, 'nested': nested(0)}, enc={'only': 1})])
        self.write_capture('ours', [row(0, fields={'items': [1] * 701 + [0] * 3, 'nested': nested(1)})])
        fields = self.compare(0, bukkit=False)['fields']
        self.assertEqual(fields['field_diff_total'], 702)
        self.assertEqual(len(fields['samples'][0]['diffs']), 600)
        self.assertEqual(fields['encoding_diff_total'], 1)

    def test_strict_accepts_three_matching_endpoints_with_all_connections(self):
        self.seed_strict()
        report = self.compare(0, strict=True)
        self.assertEqual(report['status'], 'PASS')
        self.assertEqual(report['issue_counts'], {})
        for peer in ('paper', 'bukkit'):
            self.assertEqual(list(report['comparisons_against_ours'][peer]), ['conn01', 'conn02'])

    def test_strict_rejects_missing_endpoint_malformed_undecoded_and_unpaired(self):
        self.write_capture('paper', self.play_rows(), 'conn01', extra=b'{broken\n\xff\nnull\n')
        self.write_capture('ours', self.play_rows(), 'conn01')
        self.write_capture('ours', self.status_rows(decoded=False), 'conn02')
        report = self.compare(1, strict=True, bukkit=False)
        self.assertEqual(report['status'], 'FAIL')
        for key, count in {'missing_endpoint': 1, 'malformed_row': 3, 'undecoded_packet': 1,
                           'unpaired_connection': 3}.items():
            self.assertEqual(report['issue_counts'][key], count)
        report = self.compare(1, strict=True)
        self.assertEqual(report['issue_counts']['missing_endpoint'], 1)

    def test_strict_rejects_secondary_and_bukkit_differences(self):
        self.seed_strict()
        self.write_capture('paper', self.status_rows(fields={'value': 1}), 'conn02')
        self.write_capture('bukkit', self.status_rows(enc={'only': 1}, frame_len=6, t=4), 'conn02')
        report = self.compare(1, strict=True)
        self.assertEqual(report['issue_counts'], {'connection_differences': 2})
        comparisons = report['comparisons_against_ours']
        self.assertEqual(comparisons['paper']['conn02']['fields']['field_diff_total'], 1)
        stats = comparisons['bukkit']['conn02']
        self.assertEqual((stats['fields']['encoding_diff_total'], stats['packet_metadata_diffs'],
                          stats['timing_violations']), (1, 1, 1))

    def test_strict_rejects_empty_unidirectional_gapped_or_unfinished_captures(self):
        self.seed_strict()
        self.write_capture('paper', [], 'conn02')
        parent = self.write_capture('ours', [row(0), row(2)], 'conn02')
        (parent / 'meta.json').unlink()
        (self.root / 'bukkit/capture/conn03').mkdir()
        report = self.compare(1, strict=True)
        for key, count in {'empty_capture': 2, 'missing_direction': 1, 'sequence_gap': 1,
                           'missing_metadata': 2, 'unreadable_capture': 1}.items():
            self.assertEqual(report['issue_counts'][key], count)

    def test_strict_checks_capture_metadata_and_frame_evidence(self):
        self.seed_strict()
        directory = self.write_capture('paper', self.status_rows(frame_len=None), 'conn02')
        meta_path = directory / 'meta.json'
        meta = json.loads(meta_path.read_text(encoding='utf-8'))
        meta['errors'] = ['capture stopped unexpectedly']
        meta_path.write_text(json.dumps(meta), encoding='utf-8')
        counts = self.compare(1, strict=True)['issue_counts']
        for kind in ('malformed_row', 'metadata_count_mismatch', 'capture_errors'):
            self.assertEqual(counts[kind], 1)

    def test_strict_enforces_order_with_equal_packet_sets(self):
        for endpoint in ENDPOINTS:
            names = ('join', 'spawn') if endpoint != 'ours' else ('spawn', 'join')
            self.write_capture(endpoint, [row(0), row(1, name=names[0], direction='S2C'),
                                          row(2, name=names[1], direction='S2C')])
        report = self.compare(1, strict=True)
        result = report['comparisons_against_ours']['bukkit']['<direct>']
        self.assertEqual(result['packet_set']['count_diff'], {})
        self.assertEqual(result['order_mismatches'], 2)

    @unittest.skipUnless(LEGACY.is_file(), 'legacy runner is not present in this checkout')
    def test_legacy_entrypoint_forwards_strict(self):
        self.seed_strict()
        self.assertEqual(self.compare(0, strict=True, legacy=True)['status'], 'PASS')


if __name__ == '__main__':
    unittest.main(verbosity=2)
