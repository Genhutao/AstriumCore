"""The live fault-injection helper must leave its input untouched on all paths."""
from pathlib import Path
import tempfile
import unittest

from run_legacy_frozen import replace_slot
from run_preview_navigation import stored_legacy_chunks


class FrozenChecks(unittest.TestCase):
    def test_negative_address_and_restore_on_exception(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            world, source = root / 'work', root / 'input'
            point = (-4, -3)
            path = Path('region/r.-1.-1.mca')
            slot = 4 * (29 * 32 + 28)
            data = bytes(slot) + bytes((0, 0, 2, 1)) + bytes(4096 - slot - 4)
            for parent in (world, source):
                (parent / path.parent).mkdir(parents=True)
                (parent / path).write_bytes(data)
            self.assertEqual(stored_legacy_chunks(world), {point})
            with self.assertRaises(RuntimeError):
                with replace_slot(world, source, point, 0):
                    self.assertEqual(stored_legacy_chunks(world), set())
                    self.assertEqual((source / path).read_bytes(), data)
                    raise RuntimeError('stage failed')
            self.assertEqual((world / path).read_bytes(), data)
            with self.assertRaises(ValueError):
                with replace_slot(source, source, point, 0):
                    self.fail('mutated the input')
            self.assertEqual((source / path).read_bytes(), data)


if __name__ == '__main__':
    unittest.main()
