"""Keep the projection guard's mutations inside the intended disposable chunk."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import zlib

from run_projection_guards import VARIANTS, chunk_zero, replace_palette


def record(uncompressed, tail=b''):
    body = zlib.compress(uncompressed) + tail
    return ((len(body) + 1).to_bytes(4, 'big') + b'\x02' + body).ljust(4096, b'\0')


class ProjectionGuardChecks(unittest.TestCase):
    def test_only_first_palette_key_is_replaced(self):
        for variant, (prefix, old, new) in VARIANTS.items():
            before = prefix + len(old).to_bytes(2, 'big') + old
            after = prefix + len(new).to_bytes(2, 'big') + new
            source = record(old + before + before)
            target = replace_palette(source, variant)
            self.assertEqual(len(target), len(source))
            self.assertEqual(zlib.decompress(target[5:]), old + after + before)
            for bad in [record(old), record(before + new), record(before, b'\x01'),
                        record(bytes(4 << 20) + before), source[:4] + b'\x82' + source[5:]]:
                self.assertRaises(ValueError, replace_palette, bad, variant)

    def test_region_overlap_and_truncation(self):
        with TemporaryDirectory() as directory:
            file = Path(directory) / 'r.0.0.mca'
            region = b'\0\0\2\1\0\0\3\1' + bytes(8184) + b'a' * 4096 + b'b' * 4096
            file.write_bytes(region)
            self.assertEqual(chunk_zero(file), (8192, b'a' * 4096))
            for malformed in (region[:16], region[:12287], b'\0\0\1\1' + region[4:],
                              region[:4] + region[:4] + region[8:]):
                file.write_bytes(malformed)
                self.assertRaises(ValueError, chunk_zero, file)


if __name__ == '__main__':
    unittest.main()
