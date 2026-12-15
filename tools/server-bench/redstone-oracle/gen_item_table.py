#!/usr/bin/env python3
"""Non-64 max-stack items from reference/mcdata/items.json -> compact hash table for
comparator container analogue signal (getRedstoneSignalFromContainer)."""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
ITEMS = Path("J:/MC-chajian/reference/mcdata/items.json")
OUT = ROOT / "build/redstone-oracle/item_table.inc"


def fnv64(s: str) -> int:
    h = 0xCBF29CE484222325
    for ch in s.encode("utf-8"):
        h = ((h ^ ch) * 0x100000001B3) & 0xFFFFFFFFFFFFFFFF
    return h


def main():
    items = json.loads(ITEMS.read_text(encoding="utf-8"))
    rows = []
    for it in items:
        if it["stackSize"] != 64:
            rows.append((fnv64(it["name"]), it["stackSize"], it["name"]))
    rows.sort()
    hashes = ", ".join("0x%016XULL" % r[0] for r in rows)
    sizes = ", ".join(str(r[1]) for r in rows)
    lines = [
        "// ---- generated from reference/mcdata/items.json (non-64 max stack sizes, FNV-1a64 of item name) ----",
        "constexpr uint32_t kItemNon64Count = %du;" % len(rows),
        "constexpr uint64_t kItemNon64Hash[%d] = {%s};" % (len(rows), hashes),
        "constexpr uint8_t kItemNon64Size[%d] = {%s};" % (len(rows), sizes),
        "// ---- end generated item table ----",
    ]
    OUT.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("wrote", OUT, "rows", len(rows))


if __name__ == "__main__":
    main()
