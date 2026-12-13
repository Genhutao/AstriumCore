"""Fast offline checks for fail-closed scripted 26.4 GUI acceptance evidence."""

from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import native_778_scripted as scripted


class ScriptedRoamTests(unittest.TestCase):
    spawn = (0.5, 71.0, 0.5, 0.0, 0.0)
    track = [spawn, (0.5, 71.0, 52.05, 0.0, 0.0), (0.5, 71.0, 9.8, 0.0, 0.0)]
    trace = ('OUTBOUND_START 0.500000000 0 0\nOUTBOUND_STOP 52.050000000 85 22\n'
             'RETURN_START 53.000000000 0 0\nRETURN_STOP 9.800000000 70 24\nQUIT 8.500000000 0 0\n')

    def audit(self, text=None, *, track=None, accepted=None):
        track = self.track if track is None else track
        accepted = [p[:3] for p in self.track] if accepted is None else accepted
        with TemporaryDirectory() as temp:
            control = Path(temp)
            (control / 'input.txt').write_text(self.trace if text is None else text, encoding='ascii')
            return scripted.audit_input(control, track, accepted, spawn=self.spawn, outbound_z=52, return_z=10,
                                        tolerance=0.000001)

    def test_mouse_marker_raw_or_mojang_log(self):
        raw = scripted.APPLIED + '\n'
        wrapped = f'    <log4j:Message><![CDATA[[STDOUT]: {scripted.APPLIED}]]></log4j:Message>\n'
        for positive in (raw, wrapped):
            scripted.require_mouse_applied(positive)
        for negative in (raw + wrapped, '', raw + scripted.REFUSED + 'wrong path\n',
                         raw + scripted.PREFIX + 'scripted drive failed\n', raw.replace('26.4', '26.4.1')):
            with self.subTest(negative=negative), self.assertRaises(ValueError):
                scripted.require_mouse_applied(negative)

    def test_both_legs_and_quit_are_witnessed(self):
        events = self.audit()
        self.assertEqual([e['event'] for e in events], list(scripted.STAGES))
        self.assertEqual(events[1]['unfocused_ticks'], 22)
        self.assertEqual(events[3]['z'], 9.8)

    def test_partial_or_invalid_script_does_not_pass(self):
        for defective in (self.trace.rstrip('\n'), self.trace.replace('RETURN_START', 'OUTBOUND_START'),
                          self.trace.replace('52.050000000', 'nan'), self.trace.replace('85 22', '0 0'),
                          self.trace.replace('9.800000000', '10.1'), self.trace.replace('QUIT 8.500000000', 'QUIT 16'),
                          self.trace + 'QUIT 8.500000000 0 0\n'):
            with self.subTest(defective=defective), self.assertRaises(ValueError):
                self.audit(defective)

    def test_thresholds_must_be_real_ordered_stock_and_host_moves(self):
        moves = [p[:3] for p in self.track]
        for bad in (moves[:2], [moves[0], moves[2], moves[1]], [moves[0], (0.5, 71.0, 52.1), (0.5, 71.0, 52.0)],
                    [moves[0], (0.5, 71.0, 52.1)]):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                self.audit(accepted=bad)
        for bad in (self.track[:2], [self.spawn, (0.6, 71.0, 52.05, 0.0, 0.0), self.track[-1]],
                    [self.spawn, self.track[1], (0.5, 71.0, 9.8, 1.0, 0.0)]):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                self.audit(track=bad)

    def test_markers_are_created_once(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            scripted.issue(root, 'forward')
            self.assertEqual((root / 'forward').read_bytes(), b'')
            with self.assertRaises(FileExistsError):
                scripted.issue(root, 'forward')


if __name__ == '__main__':
    unittest.main()
