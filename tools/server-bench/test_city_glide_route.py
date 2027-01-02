"""Real menu/pose proof mutations without a running host."""
import struct
import unittest

from city_glide_route import GlideProof, path
from functional_probe import vi
from survival_route_compat import itinerary


class FlightEvidence(unittest.TestCase):
    def proof(self, trigger=7):
        seen = GlideProof()
        seen.received(0x30,struct.pack('>i',221))
        click = vi(0)+vi(17)+struct.pack('>hBB',6,8,2)+b'\0\0'
        seen.sent(0x11,click)
        seen.sent(0x1f,struct.pack('>ffB',-90.,0.,1))
        for step,point in enumerate(path()):
            if step == trigger:
                seen.sent(0x29, vi(221)+b'\6\0')
                seen.received(0x61,vi(221)+b'\0\0\x80\6\x14\1\xff')
            seen.sent(0x1d,struct.pack('>ddd?',*point))
        seen.received(0x61,vi(221)+b'\0\0\0\6\x14\0\xff')
        seen.sent(0x11,click)
        return seen

    def test_trajectory(self):
        seen = self.proof()
        seen.verify()
        self.assertEqual(len(seen.moves),35)
        self.assertAlmostEqual(seen.moves[-1][0],47.90750479111)
        self.assertEqual(seen.moves[-1][1:],(65.,-13.5,True))
        self.assertEqual(itinerary('glide','home'),'O')
        with self.assertRaises(AssertionError):
            itinerary('glide','tower')

    def test_missing_or_early_request(self):
        for trigger in (1,6,12,60):
            with self.assertRaises(AssertionError):
                self.proof(trigger).verify()

    def test_reject_forged_landing(self):
        for key in ('poses','moves','swaps'):
            seen = self.proof()
            getattr(seen,key).pop()
            with self.assertRaises(AssertionError):
                seen.verify()
        seen = self.proof()
        seen.swaps[-1]=(3,35)
        with self.assertRaises(AssertionError):
            seen.verify()


if __name__ == '__main__':
    unittest.main()
