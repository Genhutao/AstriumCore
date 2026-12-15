#!/usr/bin/env python3
"""Turn build/redstone-oracle/block_meta.txt (Paper meta dump) into a compact C++ table.

Output: build/redstone-oracle/meta_table.inc, spliced into native/src/world/redstone.cpp
between markers. Registry block order = names sorted (tools/regigen/gen_registry.py);
a FNV-1a32 digest over sorted names is emitted and verified at install time.
"""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
META = ROOT / "build/redstone-oracle/block_meta.txt"
OUT = ROOT / "build/redstone-oracle/meta_table.inc"
BLOCKS = Path("J:/MC-chajian/reference/mcdata/blocks.json")

REACT = {"MOVE": 0, "BREAK": 1, "BLOCK": 2, "PUSH_ONLY": 3, "IGNORE": 4}


def main():
    rows = {}
    for line in META.read_text(encoding="utf-8").splitlines():
        f = line.split("|")
        name, reaction, be, full, center = f[0], f[2], f[4], f[5], f[6]
        rows[name] = (REACT.get(reaction, 0), int(be), int(full), int(center))
    blocks = json.loads(BLOCKS.read_text(encoding="utf-8"))
    names = sorted(b["name"] for b in blocks)
    assert len(names) == 1166, len(names)
    full, center, react, be = [], [], [], []
    for n in names:
        r, b, fm, cm = rows.get(n, (0, 0, 0, 0))
        full.append(fm & 63)
        center.append(cm & 63)
        react.append(r & 7)
        be.append(b & 1)
    be_pad = be + [0] * ((8 - len(be) % 8) % 8)
    be_bytes = [sum(be_pad[i + k] << k for k in range(8)) for i in range(0, len(be_pad), 8)]
    # FNV-1a 32 over NUL-terminated names in registry order.
    h = 0x811C9DC5
    for n in names:
        for ch in n.encode("utf-8") + b"\x00":
            h = ((h ^ ch) * 0x01000193) & 0xFFFFFFFF
    def cstr(bs):
        return '"' + "".join("\\x%02x" % b for b in bs) + '"'
    lines = [
        "// ---- generated from build/redstone-oracle/block_meta.txt (Paper 1.21.11 meta probe) ----",
        "// Registry order = sorted block names (1166); FNV-1a32 of names (NUL-terminated) = 0x%08Xu." % h,
        "constexpr uint32_t kMetaNameHash = 0x%08Xu;" % h,
        "constexpr uint32_t kMetaBlocks = %du;" % len(names),
        "// PistonMoveReaction: 0=MOVE 1=BREAK 2=BLOCK 3=PUSH_ONLY 4=IGNORE",
        "inline constexpr char kMetaReact[] = %s;" % cstr(react),
        "inline constexpr char kMetaBe[] = %s;" % cstr(be_bytes),
        "inline constexpr char kMetaFull[] = %s;" % cstr(full),
        "inline constexpr char kMetaCenter[] = %s;" % cstr(center),
        "// ---- end generated meta ----",
    ]
    OUT.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("wrote", OUT, "names", len(names), "hash 0x%08X" % h, "nonmove", sum(1 for r in react if r), "be", sum(be))


if __name__ == "__main__":
    main()
