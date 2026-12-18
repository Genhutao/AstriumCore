#!/usr/bin/env python3
"""Build the bundled vanilla data zip (java/rt/resources/vanilla-data.zip).

Only vanilla loot tables (`data/minecraft/loot_table/**`, 1324 files from the real
1.21.11 Paper server jar) are bundled: the runtime has no client resource pack, so
without them hand-break / `/loot` for vanilla blocks and entities fell back to the
block's own item or failed (stone dropped stone, diamond_ore dropped diamond_ore).
Resource lookup order in CommandFunctions.readResource: world datapacks -> mod jars
-> this bundled zip (so datapacks/mods still override vanilla).

Deterministic zip: sorted entries, fixed timestamp, deflate level 9; re-running on
the same input jar reproduces the identical file (sha256 printed).
"""
from __future__ import annotations

import argparse
import hashlib
import zipfile
from pathlib import Path

FIXED = (2020, 1, 1, 0, 0, 0)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--jar', type=Path,
                    default=Path('J:/MC-chajian/_testserver/versions/1.21.11/paper-1.21.11.jar'))
    ap.add_argument('--out', type=Path, default=Path('java/rt/resources/vanilla-data.zip'))
    ap.add_argument('--prefix', default='data/minecraft/loot_table/')
    args = ap.parse_args()
    src = zipfile.ZipFile(args.jar)
    names = sorted(n for n in src.namelist()
                   if n.startswith(args.prefix) and n.endswith('.json'))
    args.out.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(args.out, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for name in names:
            zi = zipfile.ZipInfo(name, date_time=FIXED)
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = 0o644 << 16
            z.writestr(zi, src.read(name))
    data = args.out.read_bytes()
    print(f'files={len(names)} bytes={len(data)} sha256={hashlib.sha256(data).hexdigest()}')


if __name__ == '__main__':
    main()
