"""The mixed builder covers every pinned protocol without widening the read-only gate."""
import unittest

from run_legacy_shared import ANCHOR, CAPACITY, ORIGIN, RELEASES, center_pose, plan, route
from run_preview_navigation import legacy_profile
from verify_legacy_preview import BUILD_STOCK, STOCK
from verify_legacy_shared import expected_updates


class SharedChecks(unittest.TestCase):
    def test_all_releases_cover_the_earliest_and_latest_together(self):
        groups = plan(RELEASES)
        self.assertEqual(groups[0], ['26.4', ANCHOR, '26.3'])
        self.assertEqual((len(groups), len(RELEASES)), (18, 53))
        self.assertEqual([len(row) for row in groups], [CAPACITY-1] * 17 + [2])
        self.assertEqual(set(RELEASES), {label for group in groups for label in group})
        self.assertEqual(set(RELEASES), set(BUILD_STOCK))
        self.assertNotIn('26.4', STOCK)
        self.assertEqual(expected_updates(groups), 627)
        self.assertEqual(groups, plan(list(RELEASES)[::-1]))
        self.assertEqual(expected_updates(plan([ANCHOR])), 4)
        for selection in ([], ['26.4'], [ANCHOR, '1.12.1'], [ANCHOR, ANCHOR]):
            self.assertRaises(ValueError, plan, selection)

    def test_explicit_26_4_flat_projection(self):
        self.assertRaises(ValueError, legacy_profile, 778)
        self.assertRaises(ValueError, legacy_profile, 779, building=True)
        profile = legacy_profile(778, building=True)
        self.assertEqual((profile.join, profile.heartbeat, profile.chunk), (0x33, 0x2e, 0x2f))
        self.assertEqual((profile.sb['CHAT_COMMAND'], profile.player_loaded), (7, 0x2c))

    def test_sparse_route_returns_to_origin_without_stepping_into_holes(self):
        cells = {ORIGIN, (-4, -5), (-6, -4), (-6, -2), (-6, -1), (2, 2)}
        previous = center_pose(ORIGIN)
        visited = {ORIGIN}
        for current in route(cells):
            self.assertIn(current.center, cells)
            self.assertLessEqual((current.x - previous.x)**2 + (current.z - previous.z)**2, 32**2)
            previous = current
            visited.add(current.center)
        self.assertEqual(previous, center_pose(ORIGIN))
        self.assertEqual(visited, cells - {(2, 2)})


if __name__ == '__main__':
    unittest.main()
