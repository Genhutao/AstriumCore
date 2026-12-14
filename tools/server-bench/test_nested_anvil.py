"""Check that a nested read leaves the outer callback data intact."""
import ctypes
import os
from pathlib import Path
import sys
import tempfile

from bench_arena import make_inputs
from bench_palette import callback_digest


def main():
    lib = ctypes.CDLL(str(Path(sys.argv[1]).resolve(strict=True)))
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        make_inputs(root)
        small, large = [os.fsencode(root / key) for key in ('small', 'large')]
        expected = callback_digest(lib, small)
        for outer, inner in [(small, large), (large, small)]:
            if callback_digest(lib, outer, inner) != expected:
                raise RuntimeError('Nested read changed the outer stream')
        print('Nested read passed both directions:', expected[:2])


if __name__ == '__main__':
    main()
