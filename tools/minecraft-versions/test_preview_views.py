"""Offline checks of the packet and window oracle for native spectator views."""
import unittest
import struct
from types import SimpleNamespace

from run_preview_navigation import Legacy, Pose, VERSIONS, legacy_profile, legacy_window
from run_preview_views import check_reconnect, ids
from viaproxy import Payload, encode_varint


class ViewChecks(unittest.TestCase):
    def test_settings_packets_by_generation(self):
        self.assertEqual(len(VERSIONS), 40)
        for protocol in VERSIONS:
            with self.subTest(protocol=protocol):
                info, disconnect = ids(protocol)
                p = legacy_profile(protocol)
                self.assertNotIn(info, (0, p.move, p.reply, getattr(p, 'batch_reply', None)))
                self.assertNotIn(disconnect, (*p.controls, p.chunk, p.position, p.chat))
        self.assertEqual([ids(p)[0] for p in (759, 760, 761, 762)], [7, 8, 7, 8])
        self.assertRaises(ValueError, ids, 778)

    def test_sparse_negative_windows(self):
        stored = {(-6, -5), (-5, -5), (-4, -5), (-2, -3), (-1, -3), (1, -3), (2, 1)}
        center = (-2, -3)
        self.assertEqual(legacy_window(center, stored, 1), {center, (-1, -3)})
        self.assertEqual(legacy_window(center, stored), {center, (-1, -3), (-4, -5)})
        self.assertEqual(legacy_window(center, stored, 3), stored - {(-6, -5), (2, 1)})
        self.assertEqual(legacy_window(center, stored, 4), stored)

    def test_reconnect_keeps_world_and_identity_but_changes_session(self):
        first = {'uuid': 'same', 'session_id': 'one', 'chunk_hashes': {'a': '1', 'b': '2'}}
        second = {'uuid': 'same', 'session_id': 'two', 'chunk_hashes': {'a': '1'}}
        check_reconnect(first, second, 777)
        for changed in ({'uuid': 'other'}, {'session_id': 'one'}, {'chunk_hashes': {'a': '2'}},
                        {'chunk_hashes': {'c': '3'}}):
            self.assertRaises(ValueError, check_reconnect, first, second | changed, 777)

    @staticmethod
    def shrink(protocol, frames):
        # Start from a sparse view with one allocated chunk outside the new window.
        old = {(-2, -3), (-5, -4)}
        wire = iter(frames)
        client = SimpleNamespace(
            profile=legacy_profile(protocol), game_mode=3, pose=Pose(-23.5, 4, -39.5, 0, 0),
            radius=3, view=set(old), stored=old, center=(-2, -3), tid=1,
            wire=SimpleNamespace(receive=lambda: next(wire)), events=[], join={'game_mode': 3})
        Legacy.receive(client, radius=2)
        return client

    @staticmethod
    def forget(protocol, point=(-5, -4)):
        pair = point if protocol < 764 else point[::-1]
        return legacy_profile(protocol).forget, Payload(struct.pack('>ii', *pair))

    @staticmethod
    def radius(protocol, target=2):
        return legacy_profile(protocol).controls[4], Payload(encode_varint(target))

    def test_radius_oracle_requires_exact_unloads_and_packet_order(self):
        for protocol in VERSIONS:
            with self.subTest(protocol=protocol):
                frames = [self.forget(protocol)]
                if protocol >= 477:
                    frames.insert(0, self.radius(protocol))
                client = self.shrink(protocol, frames)
                self.assertEqual(client.view, {(-2, -3)})
                self.assertEqual(client.radius, 2)
                self.assertEqual(client.events[-1]['removed'], [(-5, -4)])
                self.assertEqual(client.events[-1]['added'], [])
        for frames in ([self.forget(777)],
                       [self.radius(777, 3)],
                       [self.radius(777), self.radius(777)],
                       [self.radius(777), self.forget(777, (-2, -3))],
                       [self.radius(777), self.forget(777, (-4, -5))]):
            with self.assertRaises(ValueError):
                self.shrink(777, frames)


if __name__ == '__main__':
    unittest.main()
